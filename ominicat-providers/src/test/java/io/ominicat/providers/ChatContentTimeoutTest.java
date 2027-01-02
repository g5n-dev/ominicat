package io.ominicat.providers;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import io.ominicat.core.WorkerThreads;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(12)
class ChatContentTimeoutTest extends ProviderHttpTestSupport {
    private static final String CONTENT = "contentIdleTimeoutMillis";
    private static final String DONE = "data: [DONE]\n\n";
    private static final Frame.Text INPUT = new Frame.Text("test");
    private static final Frame.Control END = new Frame.Control(Frame.Signal.TURN_END);

    @ParameterizedTest
    @ValueSource(strings = {"heartbeat", "partial", "waiting", "fragment"})
    void onlyDeliveredContentRenewsTheWaitAndTheNextRequestStartsFresh(String mode) throws Exception {
        var calls = new AtomicInteger();
        var writes = new AtomicInteger();
        var release = new CountDownLatch(1);
        route("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            if (calls.incrementAndGet() > 1) {
                respond(exchange, 200, "text/event-stream", event("new") + DONE);
                return;
            }
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                if (mode.equals("partial")) out.write(event("partial").getBytes(StandardCharsets.UTF_8));
                // No line boundary in the fragment case. The reader itself must
                // enforce the deadline before the parser gets a complete event.
                String idle = switch (mode) {
                    case "fragment" -> ": a";
                    case "waiting" -> ": one\n\n";
                    default -> ": ping\n\ndata: {\"choices\":[{\"delta\":{\"role\":\"assistant\"}}]}\n\n" + event("");
                };
                do {
                    out.write(idle.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    writes.incrementAndGet();
                } while (!release.await(mode.equals("waiting") ? 8000 : 50, MILLISECONDS));
            } catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); }
        });
        var chat = new ChatFactory().create(options("timeoutSeconds", "9", "bodyIdleTimeoutMillis", "4500", CONTENT, "650"));
        var output = new ArrayList<Frame>();
        try (var worker = WorkerThreads.executor("content-wait-", 1)) {
            try {
                var stalled = worker.submit(() -> assertThrows(HttpTimeoutException.class,
                        () -> chat.process(INPUT, output::add)));
                assertEquals("provider response progress timeout", stalled.get(4, SECONDS).getMessage());
                assertEquals(mode.equals("partial") ? List.of(new Frame.Text("partial")) : List.of(), output);
                assertTrue(writes.get() >= (mode.equals("waiting") ? 1 : 2));
                output.clear();
                worker.submit(() -> { chat.process(INPUT, output::add); return null; }).get(4, SECONDS);
                assertEquals(List.of(new Frame.Text("new"), END), output);
            } finally { release.countDown(); }
        }
    }

    @Test void byteIdleByItselfAllowsDelayedContentDuringHeartbeats() throws Exception {
        route("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                for (int i = 0; i < 12; i++) {
                    out.write(": ping\n\n".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    Thread.sleep(100);
                }
                out.write((event("late") + DONE).getBytes(StandardCharsets.UTF_8));
            } catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); }
        });
        var chat = new ChatFactory().create(options("timeoutSeconds", "7", "bodyIdleTimeoutMillis", "900"));
        var output = new ArrayList<Frame>();
        chat.process(INPUT, output::add);
        assertEquals(List.of(new Frame.Text("late"), END), output);
    }

    @Test void repeatedContentRenewsOnlyTheProgressBudget() throws Exception {
        route("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                for (int i = 0; i < 8; i++) {
                    out.write(event(" " + i).getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    Thread.sleep(180);
                }
                out.write(DONE.getBytes(StandardCharsets.UTF_8));
            } catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); }
        });
        var chat = new ChatFactory().create(options("timeoutSeconds", "8", CONTENT, "900"));
        var output = new ArrayList<Frame>();
        chat.process(INPUT, output::add);
        assertEquals(9, output.size());
        for (int i = 0; i < 8; i++) assertEquals(new Frame.Text(" " + i), output.get(i));
        assertEquals(END, output.get(8));
    }

    @Test void slowSinkStartsTheNextWaitOnReturnButCannotExtendTheHardDeadline() throws Exception {
        route("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "text/event-stream", event("one") + event("two") + DONE);
        });
        for (String hard : List.of("9", "1")) {
            var chat = new ChatFactory().create(options("timeoutSeconds", hard, CONTENT, "600"));
            var output = new ArrayList<Frame>();
            org.junit.jupiter.api.function.Executable operation = () -> chat.process(INPUT, frame -> {
                output.add(frame);
                if (output.size() == 1) Thread.sleep(1200);
            });
            if (hard.equals("9")) {
                assertDoesNotThrow(operation);
                assertEquals(List.of(new Frame.Text("one"), new Frame.Text("two"), END), output);
            } else {
                assertFalse(assertThrows(IOException.class, operation) instanceof HttpTimeoutException);
                assertEquals(List.of(new Frame.Text("one")), output);
            }
        }
    }

    @Test void aShorterReadIdleBudgetStillWins() throws Exception {
        var release = new CountDownLatch(1);
        route("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                out.write(event("one").getBytes(StandardCharsets.UTF_8));
                out.flush();
                release.await(8, SECONDS);
            } catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); }
        });
        try {
            var chat = new ChatFactory().create(options("timeoutSeconds", "7", CONTENT, "4500", "bodyIdleTimeoutMillis", "400"));
            var output = new ArrayList<Frame>();
            var timeout = assertThrows(HttpTimeoutException.class, () -> chat.process(INPUT, output::add));
            assertEquals("provider response body idle timeout", timeout.getMessage());
            assertEquals(List.of(new Frame.Text("one")), output);
        } finally { release.countDown(); }
    }

    @Test void chatContentTimeoutRetainsWholeNumberBoundsAndEmptySuccess() throws Exception {
        for (String invalid : List.of("-1", "300001", "0.1", "")) {
            assertThrows(IllegalArgumentException.class, () -> new ChatFactory().create(options(CONTENT, invalid)));
        }
        assertThrows(IllegalArgumentException.class, () -> new SpeechFactory().create(options(CONTENT, "10")));
        assertThrows(IllegalArgumentException.class, () -> new TranscriptionFactory().create(options(CONTENT, "10")));
        route("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "text/event-stream", event("") + DONE);
        });
        for (String option : List.of("0", "300000")) {
            var output = new ArrayList<Frame>();
            new ChatFactory().create(options(CONTENT, option)).process(INPUT, output::add);
            assertEquals(List.of(END), output);
        }
    }
}
