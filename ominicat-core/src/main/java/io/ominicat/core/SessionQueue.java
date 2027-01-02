package io.ominicat.core;

import java.util.Arrays;

/**
 * One generation of bounded session inputs. The session holds its lock for all
 * operations except reading the generation fence. A reset, cancellation or failure
 * discards the entire queue, so individual entries never need generation stamps.
 */
final class SessionQueue {
    private static final int INITIAL_SLOTS = 16;
    // Keep even the largest legal backlog in bounded arrays. Most sessions
    // use only the first ring and never allocate a page table.
    private static final int PAGE_SIZE = 65_536;
    private static final int RETAINED_SLOTS = 8192;
    private static final Frame[] EMPTY = new Frame[0];
    private final int capacity;
    private Frame[] frames;
    // Most bursts in the first ring share a single stage. Split out per-slot
    // indices only when inputs and continuations actually mix.
    private int uniformStage;
    private int[] stages;
    private Page[] overflow;
    // The ring wraps at this index. After the first page fills it may
    // address the whole capacity, with additional pages acquired lazily.
    private int limit;
    private int previousBacklog;
    private int head;
    private int tail;
    private int size;
    private volatile long generation;

    SessionQueue(int capacity) {
        this.capacity = capacity;
        frames = new Frame[Math.min(INITIAL_SLOTS, capacity)];
        limit = frames.length;
    }

    long generation() { return generation; }
    int capacity() { return capacity; }
    int size() { return size; }
    boolean isFull() { return size == capacity; }
    boolean isEmpty() { return size == 0; }

    int advance() {
        generation++;
        int discarded = size;
        previousBacklog = Math.min(PAGE_SIZE, discarded);
        if (frames.length > RETAINED_SLOTS) {
            // No frame from this generation can be reused. Bound the work
            // under the session lock and release peak storage even if idle.
            releaseStorage();
        } else {
            int right = Math.min(size, frames.length - head);
            Arrays.fill(frames, head, head + right, null);
            if (right < size) Arrays.fill(frames, 0, size - right, null);
            // Every subsequent add overwrites its stage.
            head = tail = size = 0;
        }
        return discarded;
    }

    /** Drop the backing arrays after invalidation or final worker cleanup. */
    void releaseStorage() {
        overflow = null;
        limit = 0;
        frames = EMPTY;
        stages = null;
        head = tail = size = 0;
    }

    void add(Frame frame, int stage) {
        if (size == limit) grow();
        int index = tail;
        if (index < PAGE_SIZE) {
            if (stages != null) stages[index] = stage;
            else if (size == 0) uniformStage = stage;
            else if (stage != uniformStage) mix(index, stage);
            frames[index] = frame;
        } else {
            int number = index / PAGE_SIZE - 1;
            Page page = overflow[number];
            if (page == null) {
                page = acquire(number);
                overflow[number] = page;
            }
            page.put(index % PAGE_SIZE, frame, stage);
        }
        if (++tail == limit) tail = 0;
        size++;
    }

    private void mix(int index, int stage) {
        stages = new int[frames.length];
        if (uniformStage != 0) Arrays.fill(stages, uniformStage);
        stages[index] = stage;
    }

    private void grow() {
        if (size >= capacity) throw new IllegalStateException("queue full");
        if (size == 0) {
            // Restart at ordinary capacity after releasing the arrays.
            frames = new Frame[Math.min(INITIAL_SLOTS, capacity)];
            limit = frames.length;
            return;
        }
        if (size == PAGE_SIZE) {
            // A wrapped prefix belongs before the first new page. Restore
            // FIFO order once before changing the ring modulus.
            if (head != 0) resize(PAGE_SIZE);
            overflow = new Page[(capacity - 1) / PAGE_SIZE];
            tail = size;
            limit = capacity;
            return;
        }
        // At most one recent backlog can influence growth of the first page.
        // Do not jump to a previous peak when the new queue is still small.
        int length = Math.min(Math.min(PAGE_SIZE, capacity), size * 2);
        if (previousBacklog > RETAINED_SLOTS && previousBacklog <= size * 8) {
            length = Math.max(length, previousBacklog);
        }
        resize(length);
        limit = length;
    }

    private void resize(int length) {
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
        if (head < PAGE_SIZE) {
            next.select(frames[head], stages == null ? uniformStage : stages[head], generation);
            frames[head] = null;
        } else overflow[head / PAGE_SIZE - 1].take(head % PAGE_SIZE, next, generation);
        if (++head == limit) head = 0;
        size--;
    }

    // A moving backlog must not eventually allocate the entire configured
    // capacity. Reuse idle pages first, including after a partial drain.
    // SessionOptions permits at most 15 pages beyond the initial ring.
    private Page acquire(int index) {
        int length = Math.min(PAGE_SIZE, capacity - (index + 1) * PAGE_SIZE);
        for (int i = 0; i < overflow.length; i++) {
            Page page = overflow[i];
            if (page != null && page.frames.length == length && idle(i, length)) {
                overflow[i] = null;
                return page;
            }
        }
        return new Page(length);
    }

    // A free page lies entirely outside [head, tail), accounting for wrap.
    private boolean idle(int page, int length) {
        int start = (page + 1) * PAGE_SIZE;
        int end = start + length;
        if (size == 0) return true;
        if (head < tail) return end <= head || start >= tail;
        return end <= head && start >= tail;
    }

    private static final class Page {
        private final Frame[] frames;
        private int[] stages;

        Page(int length) { frames = new Frame[length]; }

        void put(int slot, Frame frame, int stage) {
            // Zero is the input stage. Only continuations require an index array.
            if (stage != 0 && stages == null) stages = new int[frames.length];
            if (stages != null) stages[slot] = stage;
            frames[slot] = frame;
        }

        void take(int slot, Dispatch next, long generation) {
            next.select(frames[slot], stages == null ? 0 : stages[slot], generation);
            frames[slot] = null;
        }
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
