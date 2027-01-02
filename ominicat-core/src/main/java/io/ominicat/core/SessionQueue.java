package io.ominicat.core;

import java.util.Arrays;

/**
 * One generation of bounded session inputs. The session holds its lock for all
 * operations except reading the generation fence. A reset, cancellation or failure
 * discards the entire queue, so individual entries never need generation stamps.
 */
final class SessionQueue {
    private final int capacity;
    private Frame[] frames;
    // A single stage serves runs of input or continuations. Allocate per-slot
    // indices only if different stages are actually in the FIFO together.
    private int uniformStage;
    private int[] stages;
    private int head;
    private int tail;
    private int size;
    private volatile long generation;

    SessionQueue(int capacity) {
        this.capacity = capacity;
        frames = new Frame[Math.min(16, capacity)];
    }

    long generation() { return generation; }
    int capacity() { return capacity; }
    int size() { return size; }
    boolean isFull() { return size == capacity; }
    boolean isEmpty() { return size == 0; }

    int advance() {
        generation++;
        int discarded = size;
        int right = Math.min(size, frames.length - head);
        Arrays.fill(frames, head, head + right, null);
        if (right < size) Arrays.fill(frames, 0, size - right, null);
        // Every subsequent add overwrites its stage. Only references need clearing.
        head = tail = size = 0;
        return discarded;
    }

    void add(Frame frame, int stage) {
        if (size == frames.length) grow();
        int index = tail;
        if (stages != null) stages[index] = stage;
        else if (size == 0) uniformStage = stage;
        else if (stage != uniformStage) mix(index, stage);
        frames[index] = frame;
        if (++tail == frames.length) tail = 0;
        size++;
    }

    private void mix(int index, int stage) {
        stages = new int[frames.length];
        if (uniformStage != 0) Arrays.fill(stages, uniformStage);
        stages[index] = stage;
    }

    private void grow() {
        if (size >= capacity) throw new IllegalStateException("queue full");
        // Growth only happens on a full ring. SessionOptions caps capacity at one million.
        int length = Math.min(capacity, size * 2);
        Frame[] larger = new Frame[length];
        System.arraycopy(frames, head, larger, 0, size - head);
        System.arraycopy(frames, 0, larger, size - head, head);
        if (stages != null) {
            int[] cursors = new int[length];
            System.arraycopy(stages, head, cursors, 0, size - head);
            System.arraycopy(stages, 0, cursors, size - head, head);
            stages = cursors;
        }
        head = 0;
        tail = size;
        frames = larger;
    }

    void remove(Dispatch next) {
        if (size == 0) throw new IllegalStateException("queue empty");
        next.select(frames[head], stages == null ? uniformStage : stages[head], generation);
        frames[head] = null;
        if (++head == frames.length) head = 0;
        size--;
    }

    /** Worker-local selection, never exposed to a processor or an async handle. */
    static final class Dispatch {
        private Frame frame;
        private int nextStage;
        private long generation;

        Frame frame() { return frame; }
        int nextStage() { return nextStage; }
        long generation() { return generation; }

        private void select(Frame frame, int nextStage, long generation) {
            this.frame = frame;
            this.nextStage = nextStage;
            this.generation = generation;
        }

        void reset(long generation) { select(null, 0, generation); }
        void release() { frame = null; }
    }
}
