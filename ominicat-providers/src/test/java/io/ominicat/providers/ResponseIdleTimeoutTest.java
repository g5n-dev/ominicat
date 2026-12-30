package io.ominicat.providers;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.FallbackProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.ParallelProcessor;
import io.ominicat.core.WorkerThreads;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(15)
class ResponseIdleTimeoutTest extends ProviderHttpTestSupport {
    @Test void idleBranchCannotCarrySpeechTextAcrossFallback() throws Exception {
        var requests = new AtomicInteger();
        var release = new CountDownLatch(1);
        var speechInput = new AtomicReference<String>();
        route("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            if (requests.incrementAndGet() != 2) {
                respond(exchange, 200, "text/event-stream", event("ok") + "data: [DONE]\n\n");
                return;
            }
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(event("unfinished").getBytes(StandardCharsets.UTF_8));
            exchange.getResponseBody().flush();
            try { release.await(12, SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        route("/audio/speech", exchange -> {
            var body = CompatibleClient.JSON.readTree(exchange.getRequestBody());
            assertTrue(speechInput.compareAndSet(null, body.get("input").textValue()));
            respond(exchange, 200, "audio/pcm", new byte[]{7, 3});
        });
        var chat = new ChatFactory().create(options("timeoutSeconds", "30", "bodyIdleTimeoutMillis", "500"));
        var speech = new SpeechFactory().create(options());
        var fork = new ParallelProcessor(List.of(new ParallelProcessor.Branch("chat", chat),
                new ParallelProcessor.Branch("speech", speech)), Duration.ofSeconds(6), 3);
        var output = new ArrayList<Frame>();
        var end = new Frame.Control(Frame.Signal.TURN_END);
        try (var pipeline = new FallbackProcessor(fork, (frame, next) -> next.accept(new Frame.Text("alternate")))) {
            pipeline.process(new Frame.Text("prefix"), output::add);
            pipeline.process(new Frame.Text("stalled"), output::add);
            pipeline.process(new Frame.Text("replacement"), output::add);
            pipeline.process(end, output::add);
            assertEquals(3, requests.get());
            assertEquals("replacement", speechInput.get());
            assertEquals(List.of(new Frame.Text("ok"), end, new Frame.Text("prefix"), new Frame.Text("alternate"),
                    new Frame.Text("ok"), end, new Frame.Text("replacement"), end,
                    new Frame.Audio(ByteBuffer.wrap(new byte[]{7, 3}), 24000, 1), end), output);
        } finally { release.countDown(); }
    }

    @Test void stalledStreamFailsBeforeHardDeadlineAndNextRequestDoesNotInheritIt() throws Exception {
        var requests = new AtomicInteger();
        var release = new CountDownLatch(1);
        route("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            if (requests.incrementAndGet() > 1) {
                respond(exchange, 200, "text/event-stream", event("recovered") + "data: [DONE]\n\n");
                return;
            }
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(event("partial").getBytes(StandardCharsets.UTF_8));
            exchange.getResponseBody().flush();
            try { release.await(10, SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        var chat = new ChatFactory().create(options("timeoutSeconds", "30", "bodyIdleTimeoutMillis", "500"));
        var output = new ArrayList<Frame>();
        try (var worker = WorkerThreads.executor("idle-timeout-", 1)) {
            try {
                var stalled = worker.submit(() -> assertThrows(HttpTimeoutException.class,
                        () -> chat.process(new Frame.Text("stop"), output::add)));
                assertEquals("provider response body idle timeout", stalled.get(5, SECONDS).getMessage());
                assertEquals(List.of(new Frame.Text("partial")), output);
                worker.submit(() -> { chat.process(new Frame.Text("next"), output::add); return null; }).get(5, SECONDS);
                assertEquals(List.of(new Frame.Text("partial"), new Frame.Text("recovered"),
                        new Frame.Control(Frame.Signal.TURN_END)), output);
                assertEquals(2, requests.get());
                assertTrue(scheduler().getQueue().isEmpty());
            } finally { release.countDown(); }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void incompleteAudioResponsesAbortWithoutReplayingConsumedInput(boolean speech) throws Exception {
        var requests = new AtomicInteger();
        var release = new CountDownLatch(1);
        route(speech ? "/audio/speech" : "/audio/transcriptions", exchange -> {
            byte[] request = exchange.getRequestBody().readAllBytes();
            int number = requests.incrementAndGet();
            if (speech) {
                assertEquals(number == 1 ? "discard" : "next", CompatibleClient.JSON.readTree(request).get("input").asText());
            }
            if (number == 2) {
                if (speech) respond(exchange, 200, "audio/pcm", new byte[] {5, 6});
                else respond(exchange, 200, "application/json", "{\"text\":\"next\"}");
                return;
            }
            exchange.sendResponseHeaders(200, 0);
            try (var body = exchange.getResponseBody()) {
                body.write(speech ? new byte[] {1, 2} : new byte[] {'{'});
                body.flush();
                release.await(8, SECONDS);
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        });
        var options = options("timeoutSeconds", "30", "bodyIdleTimeoutMillis", "500");
        Frame pcm = new Frame.Audio(ByteBuffer.allocate(3200), 16000, 1);
        var end = new Frame.Control(Frame.Signal.TURN_END);
        List<Frame> output = new ArrayList<>();
        try (var adapter = speech ? new SpeechFactory().create(options) : new TranscriptionFactory().create(options)) {
            adapter.process(speech ? new Frame.Text("discard") : pcm, output::add);
            assertThrows(HttpTimeoutException.class, () -> adapter.process(end, output::add));
            // Speech passes text through immediately. Neither adapter may emit a partial
            // result or a successful turn boundary when the body stalls.
            assertEquals(speech ? List.of(new Frame.Text("discard")) : List.of(), output);
            assertTrue(scheduler().getQueue().isEmpty());
            output.clear();
            adapter.process(speech ? new Frame.Text("next") : pcm, output::add);
            adapter.process(end, output::add);
            Frame expected = speech ? new Frame.Audio(ByteBuffer.wrap(new byte[] {5, 6}), 24000, 1)
                    : new Frame.Transcript("next", "user", 100, 200, true, -1, "default:2", 0, "user");
            assertEquals(speech ? List.of(new Frame.Text("next"), expected, end) : List.of(expected, end), output);
            assertEquals(2, requests.get());
            assertTrue(scheduler().getQueue().isEmpty());
        } finally { release.countDown(); }
    }

    @Test void progressRenewsOnlyTheIdleBudgetWithoutSchedulingJobsPerChunk() throws Exception {
        var observed = new CountDownLatch[]{new CountDownLatch(1), new CountDownLatch(1),
                new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1)};
        route("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                for (int i = 0; i < observed.length; i++) {
                    out.write(event("part-" + i).getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    assertTrue(observed[i].await(3, SECONDS));
                    Thread.sleep(250);
                }
                out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        });
        var chat = new ChatFactory().create(options("timeoutSeconds", "8", "bodyIdleTimeoutMillis", "1000"));
        var scheduler = scheduler();
        var hardDeadline = new AtomicReference<Runnable>();
        var outputs = new ArrayList<Frame>();
        chat.process(new Frame.Text("start"), frame -> {
            if (frame instanceof Frame.Text) {
                assertEquals(new Frame.Text("part-" + outputs.size()), frame);
                assertEquals(1, scheduler.getQueue().size());
                if (outputs.isEmpty()) hardDeadline.set(scheduler.getQueue().element());
                assertSame(hardDeadline.get(), scheduler.getQueue().element());
                observed[outputs.size()].countDown();
            }
            outputs.add(frame);
        });
        assertEquals(6, outputs.size());
        assertEquals(new Frame.Control(Frame.Signal.TURN_END), outputs.get(5));
        assertTrue(scheduler.getQueue().isEmpty());
    }

    @Test void continuousProgressCannotExtendTheHardDeadline() throws Exception {
        var release = new CountDownLatch(1);
        route("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                for (int i = 0; i < 50; i++) {
                    out.write(event("tick").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    if (release.await(100, java.util.concurrent.TimeUnit.MILLISECONDS)) break;
                }
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        });
        var chat = new ChatFactory().create(options("timeoutSeconds", "1", "bodyIdleTimeoutMillis", "800"));
        var output = new ArrayList<Frame>();
        try (var worker = WorkerThreads.executor("hard-timeout-", 1)) {
            try {
                var result = worker.submit(() -> assertThrows(IOException.class,
                        () -> chat.process(new Frame.Text("stream"), output::add)));
                assertFalse(result.get(4, SECONDS) instanceof HttpTimeoutException);
                assertTrue(output.size() >= 2);
                assertTrue(output.stream().allMatch(frame -> frame.equals(new Frame.Text("tick"))));
            } finally { release.countDown(); }
        }
    }

    private static ScheduledThreadPoolExecutor scheduler() throws ReflectiveOperationException {
        var field = CompatibleClient.class.getDeclaredField("DEADLINES");
        field.setAccessible(true);
        return (ScheduledThreadPoolExecutor) field.get(null);
    }
}
