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
    private volatile boolean finished;

    SessionDeadline(ScheduledExecutorService loop, int seconds, Runnable expire) {
        this.expire = expire;
        expires = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        alarm = loop.schedule(expire, seconds, TimeUnit.SECONDS);
    }

    boolean expired() { return System.nanoTime() - expires >= 0; }

    // Use elapsed nanoTime differences across clock wraparound. Every configured
    // interval is at most one day, far below half the range of a signed long.
    static SessionDeadline firstExpired(SessionDeadline startup, SessionDeadline reset, SessionDeadline drain) {
        long now = System.nanoTime();
        var first = earlier(null, startup, now);
        first = earlier(first, reset, now);
        return earlier(first, drain, now);
    }

    private static SessionDeadline earlier(SessionDeadline first, SessionDeadline candidate, long now) {
        if (candidate == null || candidate.finished || now - candidate.expires < 0) return first;
        return first == null || candidate.expires - first.expires < 0 ? candidate : first;
    }

    /** A delayed event loop cannot grant another stage or admit a late result. */
    void check() {
        if (expired()) abort();
    }

    void complete() {
        if (!alarm.cancel(false)) abort();
        check();
        finished = true;
    }

    void cancel() {
        finished = true;
        alarm.cancel(false);
    }

    private void abort() {
        // A timer may already be running. The connection accepts a single terminal transition.
        expire.run();
        throw new CancellationException("session deadline expired");
    }
}
