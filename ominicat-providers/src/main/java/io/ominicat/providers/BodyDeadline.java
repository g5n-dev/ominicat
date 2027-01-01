package io.ominicat.providers;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/** A fixed body deadline and an optional renewable progress deadline, both starting at headers. */
final class BodyDeadline implements ResponseBudget {
    private final long started = System.nanoTime();
    private final long budgetNanos;
    private final long progressNanos;
    // Only the synchronous reader inspects or renews progress. The scheduled
    // close uses the fixed budget and never observes this field.
    private long lastProgress = started;

    BodyDeadline(Duration timeout, int progressMillis) {
        budgetNanos = timeout.toNanos();
        progressNanos = TimeUnit.MILLISECONDS.toNanos(progressMillis);
    }

    long hardRemaining(long now) { return budgetNanos - (now - started); }

    long remaining(long now) {
        long hard = hardRemaining(now);
        return progressNanos == 0 ? hard : Math.min(hard, progressNanos - (now - lastProgress));
    }

    @Override public boolean timedOut() { return remaining(System.nanoTime()) <= 0; }

    @Override public void progress() {
        if (progressNanos != 0) lastProgress = System.nanoTime();
    }

    @Override public IOException timeoutFailure() {
        // Classify by the earlier expiry, even if the reader resumed after both.
        if (progressNanos != 0 && progressNanos < hardRemaining(lastProgress)) {
            return new HttpTimeoutException("provider response progress timeout");
        }
        return ResponseBudget.super.timeoutFailure();
    }
}
