package io.ominicat.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * An ordered chain of processor instances. A session claims exclusive lifetime
 * ownership of the chain; build a new pipeline for each session. No START/END frames
 * are injected, and control frames alone do not start, finish, or interrupt a session.
 */
public final class Pipeline {
    private final Processor[] processors;
    private final boolean hasAsync;
    private final DirectStage[] directStages;
    private final AtomicBoolean claimed = new AtomicBoolean();

    private Pipeline(List<Processor> processors, boolean hasAsync) {
        this.processors = processors.toArray(Processor[]::new);
        this.hasAsync = hasAsync;
        // Prebind only immutable topology; request state always belongs to a fresh invocation.
        this.directStages = hasAsync ? null : new DirectStage[this.processors.length];
        if (directStages != null) {
            DirectStage next = null;
            for (int index = this.processors.length - 1; index >= 0; index--) {
                next = new DirectStage(this.processors[index], next);
                directStages[index] = next;
            }
        }
    }

    /** Begin building a processor chain. An empty chain passes frames through unchanged. */
    public static Builder builder() { return new Builder(); }

    /**
     * Dispatch synchronously, without scheduling or queue overhead. The caller owns
     * cleanup and must serialize access to stateful processors. Not available once a
     * session has claimed this pipeline.
     */
    public void process(Frame frame, FrameSink output) throws Exception {
        if (claimed.get()) throw new IllegalStateException("pipeline is owned by a session");
        if (hasAsync) throw new IllegalStateException("AsyncProcessor requires Pipeline.openSession");
        dispatch(0, Objects.requireNonNull(frame, "frame"), Objects.requireNonNull(output, "output"));
    }

    /** Open the only session this pipeline can own; the session closes all stages. */
    public PipelineSession openSession(SessionOptions options, FrameSink output) {
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(output, "output");
        return new PipelineSession(claim(), options, output);
    }

    Pipeline claim() {
        if (!claimed.compareAndSet(false, true)) {
            throw new IllegalStateException("pipeline already has a session; create fresh processor instances");
        }
        return this;
    }

    void dispatch(int index, Frame frame, FrameSink output) throws Exception {
        if (index == processors.length) output.accept(frame);
        else directStages[index].invoke(frame, output);
    }

    /** Privately owned topology, shared without storing any per-call cursor, output or thread. */
    private static final class DirectStage {
        private final Processor processor;
        private final DirectStage next;

        DirectStage(Processor processor, DirectStage next) {
            this.processor = processor;
            this.next = next;
        }

        void invoke(Frame frame, FrameSink output) throws Exception {
            DirectInvocation invocation = new DirectInvocation(next, output);
            try { processor.process(frame, invocation); }
            finally { invocation.retire(); }
        }
    }

    /** One direct invocation owns both the synchronous boundary and its continuation. */
    private static final class DirectInvocation implements FrameSink {
        private Thread owner = Thread.currentThread();
        private DirectStage nextStage;
        private FrameSink output;

        DirectInvocation(DirectStage nextStage, FrameSink output) {
            this.nextStage = nextStage;
            this.output = output;
        }

        @Override public void accept(Frame frame) throws Exception {
            SynchronousSink.requireOwner(owner);
            dispatchNext(frame);
        }

        private void dispatchNext(Frame frame) throws Exception {
            Frame emitted = Objects.requireNonNull(frame, "emitted frame");
            DirectStage next = nextStage;
            if (next == null) output.accept(emitted);
            else next.invoke(emitted, output);
        }

        void retire() {
            // A plugin may retain this handle permanently. Detach every owned graph.
            owner = null;
            nextStage = null;
            output = null;
        }
    }

    @FunctionalInterface interface AsyncDispatch {
        void start(AsyncProcessor processor, Frame frame, int nextStage) throws Exception;
    }

    SessionDispatch bindSession(FrameSink output, BooleanSupplier valid, AsyncDispatch async) {
        return new SessionDispatch(processors, output, valid, hasAsync ? async : null);
    }

    /** Session-long routing state. Only its worker invokes it, with a dispatch generation in scope. */
    static final class SessionDispatch {
        private final Thread owner = Thread.currentThread();
        private final Processor[] processors;
        private final FrameSink output;
        private final BooleanSupplier valid;
        private final AsyncDispatch async;

        private SessionDispatch(Processor[] processors, FrameSink output, BooleanSupplier valid, AsyncDispatch async) {
            this.processors = processors;
            this.output = output;
            this.valid = valid;
            this.async = async;
        }

        void invoke(int index, Frame frame) throws Exception {
            if (!valid.getAsBoolean()) throw StaleFrameException.INSTANCE;
            if (index == processors.length) {
                output.accept(frame);
                return;
            }
            Processor next = processors[index];
            if (async != null && next instanceof AsyncProcessor processor) {
                async.start(processor, frame, index + 1);
                return;
            }
            var invocation = new SessionInvocation(this, index + 1);
            try { next.process(frame, invocation); }
            finally { invocation.retire(); }
        }
    }

    /** One fresh synchronous boundary per call. A retained sink cannot keep the session alive. */
    private static final class SessionInvocation implements FrameSink {
        private SessionDispatch dispatch;
        private final int nextIndex;

        SessionInvocation(SessionDispatch dispatch, int nextIndex) {
            this.dispatch = dispatch;
            this.nextIndex = nextIndex;
        }

        @Override public void accept(Frame frame) throws Exception {
            SessionDispatch current = dispatch;
            SynchronousSink.requireOwner(current == null ? null : current.owner);
            current.invoke(nextIndex, Objects.requireNonNull(frame, "emitted frame"));
        }

        void retire() {
            dispatch = null;
        }
    }

    private static final class StaleFrameException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private static final StaleFrameException INSTANCE = new StaleFrameException();
        private StaleFrameException() { super("frame was interrupted", null, false, false); }
    }

    void interruptProcessors() throws Exception {
        for (Processor processor : processors) processor.onInterrupt();
    }

    void closeProcessors() throws Throwable {
        Throwable failure = null;
        for (int i = processors.length - 1; i >= 0; i--) {
            try { processors[i].close(); }
            catch (Throwable error) {
                if (failure == null) failure = error;
                else if (failure != error) failure.addSuppressed(error);
            }
        }
        if (failure != null) throw failure;
    }

    /** Mutable builder; each build takes a snapshot of the current stage list. */
    public static final class Builder {
        private final List<Processor> processors = new ArrayList<>();
        private boolean hasAsync;
        private Builder() { }
        /** Append a privately owned processor; duplicate identities in a chain are rejected. */
        public Builder add(Processor processor) {
            Objects.requireNonNull(processor, "processor");
            for (int i = 0; i < processors.size(); i++) {
                if (processors.get(i) == processor) {
                    throw new IllegalArgumentException("each pipeline stage must own a distinct processor instance");
                }
            }
            processors.add(processor);
            if (processor instanceof AsyncProcessor) hasAsync = true;
            return this;
        }
        /** Construct the chain. */
        public Pipeline build() { return new Pipeline(processors, hasAsync); }
    }
}
