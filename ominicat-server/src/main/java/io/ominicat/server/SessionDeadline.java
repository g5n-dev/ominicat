package io.ominicat.server;

import java.util.concurrent.CancellationException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** One monotonic operation deadline and its event-loop timer. The owner arbitrates racing close reasons. */
final class SessionDeadline {
    private final long expires;
    private final Runnable expire;
    private final ScheduledFuture<?> alarm;

    SessionDeadline(ScheduledExecutorService loop, int seconds, Runnable expire) {
        this.expire = expire;
        expires = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        alarm = loop.schedule(expire, seconds, TimeUnit.SECONDS);
    }

    boolean expired() { return System.nanoTime() - expires >= 0; }

    /** A delayed event loop cannot grant another stage or admit a late result. */
    void check() {
        if (expired()) abort();
    }

    void complete() {
        if (!alarm.cancel(false)) abort();
        check();
    }

    void cancel() { alarm.cancel(false); }

    private void abort() {
        // A timer may already be running. The connection accepts a single terminal transition.
        expire.run();
        throw new CancellationException("session deadline expired");
    }
}
