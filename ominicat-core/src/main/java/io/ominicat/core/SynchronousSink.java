package io.ominicat.core;

/** Internal invocation boundary; asynchronous extensions must use AsyncEmitter. */
final class SynchronousSink implements FrameSink {
    private FrameSink delegate;
    private Thread owner = Thread.currentThread();
    private boolean outputAttempted;

    SynchronousSink(FrameSink delegate) { this.delegate = delegate; }

    @Override public void accept(Frame frame) throws Exception {
        requireOwner(owner);
        // Only the invocation thread reaches this point, so it also serializes invalidation.
        // Downstream can have side effects even if it throws.
        outputAttempted = true;
        delegate.accept(frame);
    }

    static void requireOwner(Thread invocationOwner) {
        if (invocationOwner == null) {
            throw new IllegalStateException("synchronous sink is no longer valid after process returns");
        }
        if (Thread.currentThread() != invocationOwner) {
            throw new IllegalStateException("synchronous sink may only emit on its invocation thread; use AsyncProcessor for callbacks");
        }
    }

    boolean outputAttempted() { return outputAttempted; }

    void invoke(Processor processor, Frame frame) throws Exception {
        try { processor.process(frame, this); }
        finally {
            // Detach both references before a fallback or another branch can run.
            owner = null;
            delegate = null;
        }
    }
}
