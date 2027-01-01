package io.ominicat.providers;

import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import io.ominicat.core.WorkerThreads;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A delayed cancellation task must not extend the body budget. */
@Timeout(12)
class ResponseDeadlineTest extends ProviderHttpTestSupport {
    private final CountDownLatch resume = new CountDownLatch(1);
    private ScheduledThreadPoolExecutor scheduler;

    @BeforeEach void holdTimer() throws Exception {
        var field = CompatibleClient.class.getDeclaredField("DEADLINES");
        assertTrue(field.trySetAccessible());
        scheduler = (ScheduledThreadPoolExecutor) field.get(null);
        var started = new CountDownLatch(1);
        scheduler.execute(() -> {
            started.countDown();
            try { resume.await(9, SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        });
        assertTrue(started.await(2, SECONDS));
    }

    @AfterEach void resumeTimer() throws Exception {
        resume.countDown();
        scheduler.submit(() -> {}).get(2, SECONDS);
        assertTrue(scheduler.getQueue().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "5000"})
    void stalledReadHonorsTheHardDeadlineAndTheNextRequestGetsAFreshBudget(String idle) throws Exception {
        var release = new CountDownLatch(1);
        route("/held", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                out.write(1);
                out.flush();
                release.await(8, SECONDS);
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        });
        route("/ok", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "application/json", "{}");
        });
        var client = new CompatibleClient(options("timeoutSeconds", "1", "bodyIdleTimeoutMillis", idle));
        try (var worker = WorkerThreads.executor("deadline-test-", 1)) {
            try (var response = client.post("/held", Map.of())) {
                var result = worker.submit(() -> assertThrows(IOException.class, response::bytes));
                var error = result.get(3, SECONDS);
                assertFalse(error instanceof HttpTimeoutException, "idle timeout was later or disabled");
                assertTrue(response.timedOut());
                assertFalse(response.deadline().isDone());
            } finally { release.countDown(); }
            try (var next = client.post("/ok", Map.of())) {
                assertArrayEquals(new byte[]{123, 125}, worker.submit(next::bytes).get(2, SECONDS));
                assertFalse(next.timedOut());
            }
        }
    }

    @Test void bufferedBytesCannotBeAcceptedAfterTheDeadline() throws Exception {
        route("/fixed", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "application/json", "{}");
        });
        var client = new CompatibleClient(options("timeoutSeconds", "1"));
        try (var response = client.post("/fixed", Map.of())) {
            expire(response.deadline());
            assertThrows(IOException.class, response::bytes);
            assertTrue(response.timedOut());
        }
    }

    @Test void bufferedSseCannotEmitLateTextOrSuccessfulTurnEnd() throws Exception {
        route("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "text/event-stream", event("first") + event("late") + "data: [DONE]\n\n");
        });
        var chat = new ChatFactory().create(options("timeoutSeconds", "1"));
        var output = new ArrayList<Frame>();
        assertThrows(IOException.class, () -> chat.process(new Frame.Text("start"), frame -> {
            output.add(frame);
            if (output.size() == 1) expire((ScheduledFuture<?>) scheduler.getQueue().element());
        }));
        assertEquals(List.of(new Frame.Text("first")), output);
    }

    @Test void theNextBufferedPcmChunkAndTurnBoundaryCannotPassTheDeadline() throws Exception {
        route("/audio/speech", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "application/octet-stream", new byte[1920]);
        });
        var speech = new SpeechFactory().create(options("timeoutSeconds", "1", "pcmChunkMillis", "20"));
        var output = new ArrayList<Frame>();
        speech.process(new Frame.Text("synthesize"), ignored -> {});
        assertThrows(IOException.class, () -> speech.process(new Frame.Control(Frame.Signal.TURN_END), frame -> {
            output.add(frame);
            if (output.size() == 1) expire((ScheduledFuture<?>) scheduler.getQueue().element());
        }));
        assertEquals(1, output.size());
        assertEquals(960, assertInstanceOf(Frame.Audio.class, output.get(0)).data().remaining());
    }

    private static void expire(ScheduledFuture<?> deadline) throws InterruptedException {
        while (deadline.getDelay(NANOSECONDS) > 0) NANOSECONDS.sleep(deadline.getDelay(NANOSECONDS));
        assertFalse(deadline.isDone());
    }
}
