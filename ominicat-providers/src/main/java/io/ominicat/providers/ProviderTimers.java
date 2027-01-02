package io.ominicat.providers;

import io.ominicat.core.WorkerThreads;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One daemon for HTTP stages. Completed alarms must release their closures promptly. */
final class ProviderTimers {
    private static final ScheduledThreadPoolExecutor DEADLINES = new ScheduledThreadPoolExecutor(1,
            WorkerThreads.platformFactory("ominicat-http-deadlines"));
    static { DEADLINES.setRemoveOnCancelPolicy(true); }

    private ProviderTimers() { }

    static ScheduledFuture<?> schedule(Runnable action, long delayNanos) {
        return DEADLINES.schedule(action, delayNanos, TimeUnit.NANOSECONDS);
    }
}
