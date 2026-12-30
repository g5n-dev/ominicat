package io.ominicat.core;

import java.util.ArrayDeque;

/**
 * One generation of bounded session inputs. The session holds its lock for all
 * operations except reading the generation fence. A reset, cancellation or failure
 * discards the entire queue, so individual entries never need generation stamps.
 */
final class SessionQueue {
    private final ArrayDeque<Frame> frames = new ArrayDeque<>();
    // Submitters take a ticket before lock contention. The worker checks the same fence during dispatch.
    private volatile long generation;

    long generation() { return generation; }
    int size() { return frames.size(); }
    boolean isEmpty() { return frames.isEmpty(); }

    int advance() {
        generation++;
        int discarded = size();
        frames.clear();
        return discarded;
    }

    // An ordinary submission starts at stage zero. Only internal resumptions need a cursor.
    private record Resume(Frame frame, int stage) implements Frame { }

    void add(Frame frame, int stage) {
        frames.addLast(stage == 0 ? frame : new Resume(frame, stage));
    }

    void remove(Dispatch next) {
        Frame input = frames.removeFirst();
        if (input instanceof Resume resume) next.select(resume.frame(), resume.stage(), generation);
        else next.select(input, 0, generation);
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
