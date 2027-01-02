package io.ominicat.providers;

import java.io.IOException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.Optional;
import java.util.concurrent.TimeoutException;

/** Failure phases for the bundled HTTP stages. Cancellation and status codes have no phase. */
public enum ProviderTimeout {
    REQUEST, BODY, BODY_IDLE, CONTENT_IDLE, QUEUE;

    /** Only the direct failure counts. A suppressed timeout may belong to a recovered attempt. */
    public static Optional<ProviderTimeout> from(Throwable failure) {
        if (failure instanceof HttpExpiry expiry) return Optional.of(expiry.phase);
        if (failure instanceof ConnectExpiry) return Optional.of(REQUEST);
        if (failure instanceof BodyExpiry) return Optional.of(BODY);
        if (failure instanceof QueueExpiry) return Optional.of(QUEUE);
        return Optional.empty();
    }

    static HttpTimeoutException request(HttpTimeoutException cause) {
        // Preserve the ability to catch a connection timeout separately.
        HttpTimeoutException failure = cause instanceof HttpConnectTimeoutException
                ? new ConnectExpiry(cause.getMessage()) : new HttpExpiry(REQUEST, cause.getMessage());
        failure.initCause(cause);
        return failure;
    }

    static IOException body() { return new BodyExpiry(); }

    static HttpTimeoutException idle() {
        return new HttpExpiry(BODY_IDLE, "provider response body idle timeout");
    }

    static HttpTimeoutException content() {
        return new HttpExpiry(CONTENT_IDLE, "provider response progress timeout");
    }

    static TimeoutException queue() { return new QueueExpiry(); }

    private static final class ConnectExpiry extends HttpConnectTimeoutException {
        private static final long serialVersionUID = 1L;
        private ConnectExpiry(String message) { super(message); }
    }

    private static final class HttpExpiry extends HttpTimeoutException {
        private static final long serialVersionUID = 1L;
        private final ProviderTimeout phase;

        private HttpExpiry(ProviderTimeout phase, String message) {
            super(message);
            this.phase = phase;
        }
    }

    private static final class BodyExpiry extends IOException {
        private static final long serialVersionUID = 1L;
        private BodyExpiry() { super("provider response deadline exceeded"); }
    }

    private static final class QueueExpiry extends TimeoutException {
        private static final long serialVersionUID = 1L;
        private QueueExpiry() { super("provider queue wait timed out"); }
    }
}
