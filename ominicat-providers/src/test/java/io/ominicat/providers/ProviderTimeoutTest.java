package io.ominicat.providers;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class ProviderTimeoutTest extends ProviderHttpTestSupport {
    @Test void classificationsRequireTheOriginalTypedFailure() {
        var connect = new HttpConnectTimeoutException("connection stalled");
        var typed = ProviderTimeout.request(connect);
        assertInstanceOf(HttpConnectTimeoutException.class, typed);
        assertSame(connect, typed.getCause());
        assertEquals(ProviderTimeout.REQUEST, ProviderTimeout.from(typed).orElseThrow());
        assertEquals(ProviderTimeout.BODY, ProviderTimeout.from(ProviderTimeout.body()).orElseThrow());
        assertEquals(ProviderTimeout.BODY_IDLE, ProviderTimeout.from(ProviderTimeout.idle()).orElseThrow());
        assertEquals(ProviderTimeout.CONTENT_IDLE, ProviderTimeout.from(ProviderTimeout.content()).orElseThrow());
        assertEquals(ProviderTimeout.QUEUE, ProviderTimeout.from(ProviderTimeout.queue()).orElseThrow());
        assertTrue(ProviderTimeout.from(new HttpTimeoutException(typed.getMessage())).isEmpty());
        assertTrue(ProviderTimeout.from(new TimeoutException(ProviderTimeout.queue().getMessage())).isEmpty());
        var other = new IOException("unrelated", typed);
        other.addSuppressed(ProviderTimeout.idle());
        assertTrue(ProviderTimeout.from(other).isEmpty());
    }

    @Test void aHeaderTimeoutPreservesTheJdkFailure() throws Exception {
        var release = new CountDownLatch(1);
        route("/wait", exchange -> {
            exchange.getRequestBody().readAllBytes();
            try { release.await(6, SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        var client = new CompatibleClient(options("timeoutSeconds", "1"));
        try {
            var request = assertThrows(HttpTimeoutException.class,
                    () -> client.post("/wait", BodyPublishers.noBody(), "text/plain"));
            assertEquals(ProviderTimeout.REQUEST, ProviderTimeout.from(request).orElseThrow());
            assertInstanceOf(HttpTimeoutException.class, request.getCause());
        } finally { release.countDown(); }
    }

    @Test void anExplicitCloseDoesNotBecomeATimeoutLater() throws Exception {
        var budget = new BodyDeadline(Duration.ofMillis(4), 0);
        var stream = new PublisherInputStream(0, budget);
        stream.close();
        Thread.sleep(10);
        assertTrue(budget.timedOut());
        var failure = assertThrows(IOException.class, stream::read);
        assertTrue(ProviderTimeout.from(failure).isEmpty());
    }
}
