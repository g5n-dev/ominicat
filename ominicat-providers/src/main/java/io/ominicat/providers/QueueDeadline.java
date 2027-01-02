package io.ominicat.providers;

import io.ominicat.core.AsyncEmitter;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Race the start of one queued frame against its own monotonic deadline. */
final class QueueDeadline {
    private final AtomicBoolean waiting = new AtomicBoolean(true);
    private final AsyncEmitter output;
    private final long expires;
    private final ScheduledFuture<?> alarm;

    QueueDeadline(AsyncEmitter output, long nanos) {
        this.output = output;
        expires = System.nanoTime() + nanos;
        alarm = ProviderTimers.schedule(() -> {
            if (waiting.compareAndSet(true, false)) expire();
        }, expires - System.nanoTime());
    }

    // The timer may be busy cancelling another request. The worker cannot
    // start a late frame even when the scheduled action has yet to run.
    boolean begin() {
        if (!waiting.compareAndSet(true, false)) return false;
        alarm.cancel(false);
        if (System.nanoTime() - expires < 0) return true;
        expire();
        return false;
    }

    void cancel() {
        waiting.set(false);
        alarm.cancel(false);
    }

    private void expire() {
        output.fail(new TimeoutException("provider queue wait timed out"));
    }
}
