package io.ominicat.server;

import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;

/** Guard entry into configured stages without changing async dispatch, cancellation or reverse cleanup. */
sealed interface DeadlineStage extends Processor {
    interface Check {
        void beforeDispatch();
        void beforeResetHook();
    }

    static Processor wrap(Processor stage, Check check) {
        if (check == null) return stage;
        return stage instanceof AsyncProcessor async ? new Async(async, check) : new Sync(stage, check);
    }

    Processor delegate();
    Check check();

    @Override default void onInterrupt() throws Exception {
        check().beforeResetHook();
        delegate().onInterrupt();
    }

    @Override default void close() throws Exception { delegate().close(); }

    record Sync(Processor delegate, Check check) implements DeadlineStage {
        @Override public void process(Frame frame, FrameSink next) throws Exception {
            check.beforeDispatch();
            delegate.process(frame, next);
        }
    }

    record Async(AsyncProcessor delegate, Check check) implements DeadlineStage, AsyncProcessor {
        @Override public void processAsync(Frame frame, AsyncEmitter emitter) throws Exception {
            check.beforeDispatch();
            delegate.processAsync(frame, emitter);
        }
    }
}
