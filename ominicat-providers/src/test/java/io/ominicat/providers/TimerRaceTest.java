package io.ominicat.providers;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The scheduled close can win while a downstream consumer is between reads. */
@Timeout(10)
class TimerRaceTest extends ProviderHttpTestSupport {
    @Test void aLaterAlarmCannotOverrideAnExplicitClose() throws Exception {
        var budget = new BodyDeadline(Duration.ofMillis(2), 0);
        var stream = new PublisherInputStream(0, budget);
        stream.close();
        Thread.sleep(10);
        assertTrue(budget.timedOut());
        assertEquals("provider response closed", assertThrows(IOException.class, stream::read).getMessage());
    }

    @Test void theTimerMustNotHideTheFirstExpiryBehindAnOrdinaryClose() throws Exception {
        route("/body", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "text/plain", "buffered");
        });
        var client = new CompatibleClient(options("timeoutSeconds", "1"));
        try (var hard = client.post("/body", BodyPublishers.noBody(), "text/plain");
             var progress = client.post("/body", BodyPublishers.noBody(), "text/plain", 200)) {
            hard.deadline().get(3, SECONDS);
            progress.deadline().get(3, SECONDS);
            assertTrue(hard.timedOut());
            assertTrue(progress.timedOut());
            assertAll(
                    () -> assertEquals(hard.budget().timeoutFailure().getMessage(),
                            assertThrows(IOException.class, hard.stream()::read).getMessage()),
                    () -> assertThrows(HttpTimeoutException.class, progress.stream()::read));
        }
        try (var next = client.post("/body", BodyPublishers.noBody(), "text/plain")) {
            assertEquals('b', next.stream().read());
            assertFalse(next.timedOut());
        }
    }
}
