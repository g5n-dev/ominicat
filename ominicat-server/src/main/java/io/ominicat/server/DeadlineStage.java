package io.ominicat.server;

import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import java.lang.ref.WeakReference;

/** Guard entry into configured stages without changing async dispatch, cancellation or reverse cleanup. */
sealed interface DeadlineStage extends Processor {
    interface Check {
        void beforeDispatch();
        void beforeResetHook();
        boolean stopForExpiredDrain();
    }

    static Processor wrap(Processor stage, Check check) {
        if (check == null) return stage;
        return stage instanceof AsyncProcessor async ? new Async(async, check, new WeakReference<>(check)) : new Sync(stage, check);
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

    record Async(AsyncProcessor delegate, Check check, WeakReference<Check> owner)
            implements DeadlineStage, AsyncProcessor {
        @Override public void processAsync(Frame frame, AsyncEmitter emitter) throws Exception {
            check.beforeDispatch();
            delegate.processAsync(frame, new Pending(emitter, owner));
        }
    }

    // A queued adapter checks cancellation again when it takes the request.
    // Its handle can outlive both the session and the channel.
    record Pending(AsyncEmitter emitter, WeakReference<Check> owner) implements AsyncEmitter {
        @Override public boolean isCancelled() {
            if (emitter.isCancelled()) return true;
            Check check = owner.get();
            // Expiry cancels all live handles. Re-read the actual outcome so
            // an earlier normal completion still reports false.
            return check != null && check.stopForExpiredDrain() && emitter.isCancelled();
        }

        @Override public boolean tryEmit(Frame frame) { return emitter.tryEmit(frame); }
        @Override public void complete() { emitter.complete(); }
        @Override public void fail(Throwable failure) { emitter.fail(failure); }
        @Override public void onCancel(AutoCloseable action) { emitter.onCancel(action); }
    }
}
