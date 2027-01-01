package io.ominicat.providers;

import java.io.IOException;

/** Reader-side checks for buffered responses and streaming events. */
@FunctionalInterface
interface ResponseBudget {
    boolean timedOut();

    default void progress() { }

    default IOException timeoutFailure() {
        return new IOException("provider response deadline exceeded");
    }
}
