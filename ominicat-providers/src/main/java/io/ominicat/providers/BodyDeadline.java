package io.ominicat.providers;

import java.time.Duration;
import java.util.function.BooleanSupplier;

/** One monotonic budget shared by transport waits and already buffered events. */
final class BodyDeadline implements BooleanSupplier {
    private final long started = System.nanoTime();
    private final long budgetNanos;

    BodyDeadline(Duration timeout) { budgetNanos = timeout.toNanos(); }

    long remaining(long now) { return budgetNanos - (now - started); }

    @Override public boolean getAsBoolean() { return remaining(System.nanoTime()) <= 0; }
}
