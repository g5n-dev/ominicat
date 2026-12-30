package io.ominicat.server;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.Processor;
import io.ominicat.core.WorkerThreads;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class DrainDeadlineTest {
    private static final String END = "{\"type\":\"end\"}";
    private static final String INTERRUPT = "{\"type\":\"interrupt\"}";
    private static final String REQUEST = "{\"type\":\"text\",\"text\":\"request\"}";

    @Test void heartbeatsAndRepeatedCommandsDoNotProlongAnAcceptedDrain() throws Exception {
        var active = new AtomicReference<AsyncEmitter>();
        var cancellations = new AtomicInteger();
        var started = new CountDownLatch(1);
        try (var server = server(4, 1, () -> (AsyncProcessor) (frame, emitter) -> {
            if (frame instanceof Frame.Text) {
                emitter.onCancel(cancellations::incrementAndGet);
                active.set(emitter);
                started.countDown();
            } else {
                assertTrue(emitter.tryEmit(frame));
                emitter.complete();
            }
        }); var socket = new RawWebSocketClient(server.port())) {
            socket.text(REQUEST);
            assertTrue(started.await(3, SECONDS));
            socket.text(END);
            assertEquals(END, socket.read().text());
            socket.text(END);
            assertTrue(socket.read().text().contains("overloaded"));
            socket.text(INTERRUPT);
            assertEquals(INTERRUPT, socket.read().text());
            var stop = new CountDownLatch(1);
            Thread pinger = WorkerThreads.start("drain-heartbeat-", () -> {
                try {
                    while (stop.getCount() != 0) {
                        socket.frame(9, new byte[] {42});
                        socket.text(INTERRUPT);
                        socket.text(END);
                        Thread.sleep(100);
                    }
                } catch (InterruptedException | IOException stopped) { /* peer closed or test ended */ }
            });
            try {
                int pongs = 0;
                long start = System.nanoTime();
                while (true) {
                    var message = socket.read();
                    if (message.opcode() == 8) {
                        assertEquals(1011, message.closeCode());
                        break;
                    }
                    if (message.opcode() == 10) pongs++;
                    else {
                        assertEquals(1, message.opcode());
                        assertTrue(message.text().equals(INTERRUPT) || message.text().contains("overloaded"));
                    }
                    if (System.nanoTime() - start > SECONDS.toNanos(4)) fail("heartbeats extended drain");
                }
                assertTrue(pongs > 0);
            } finally {
                stop.countDown();
                pinger.interrupt();
                pinger.join(2000);
            }
            await(() -> server.resources().admittedSessions() == 0);
            assertTrue(active.get().isCancelled());
            assertFalse(active.get().tryEmit(new Frame.Text("late")));
            assertEquals(1, cancellations.get());
            assertEquals(0, server.resources().pipelineWorkers());
            assertFailureCount(server, 1);
            try (var recovered = new RawWebSocketClient(server.port())) {
                assertEquals(101, recovered.status);
                recovered.text(END);
                assertEquals(END, recovered.read().text());
                assertEquals(1000, recovered.read().closeCode());
            }
            assertFailureCount(server, 1);
        }
    }

    @Test void rejectedEndDoesNotArmATimerAndAnAcceptedRetryCanDrain() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var server = server(1, 1, () -> (frame, next) -> {
            entered.countDown();
            release.await();
            next.accept(frame);
        }); var socket = new RawWebSocketClient(server.port())) {
            socket.text(REQUEST);
            assertTrue(entered.await(3, SECONDS));
            socket.text(REQUEST);
            socket.text(END);
            assertTrue(socket.read().text().contains("retry end"));
            Thread.sleep(1200);
            socket.frame(9, new byte[0]);
            assertEquals(10, socket.read().opcode());
            release.countDown();
            assertEquals(REQUEST, socket.read().text());
            assertEquals(REQUEST, socket.read().text());
            socket.text(END);
            assertEquals(END, socket.read().text());
            assertEquals(1000, socket.read().closeCode());
            assertFailureCount(server, 0);
        } finally { release.countDown(); }
    }

    @Test void noncooperativeCleanupKeepsAdmissionAfterTimeout() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var server = server(4, 1, () -> (frame, next) -> {
            entered.countDown();
            while (release.getCount() > 0) {
                try { release.await(); }
                catch (InterruptedException ignored) { }
            }
        }); var socket = new RawWebSocketClient(server.port())) {
            socket.text(END);
            assertTrue(entered.await(3, SECONDS));
            assertEquals(1011, socket.read().closeCode());
            await(() -> server.resources().activeSessions() == 0);
            assertEquals(1, server.resources().admittedSessions());
            assertEquals(1, server.resources().pipelineWorkers());
            try (var blocked = new RawWebSocketClient(server.port())) { assertEquals(503, blocked.status); }
            release.countDown();
            await(() -> server.resources().admittedSessions() == 0);
        } finally { release.countDown(); }
    }

    @Test void disabledDeadlineLeavesSlowGracefulCompletionIntact() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var server = server(4, 0, () -> (frame, next) -> {
            started.countDown();
            release.await();
            next.accept(frame);
        }); var socket = new RawWebSocketClient(server.port())) {
            socket.text(END);
            assertTrue(started.await(3, SECONDS));
            Thread.sleep(1200);
            release.countDown();
            assertEquals(END, socket.read().text());
            assertEquals(1000, socket.read().closeCode());
            assertFailureCount(server, 0);
        } finally { release.countDown(); }
    }

    private static void assertFailureCount(OminiCatServer server, int expected) throws Exception {
        try (var peer = TestHttpClient.create()) {
            var uri = URI.create("http://127.0.0.1:" + server.port() + "/metrics");
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(3)).GET().build();
            var metrics = peer.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, metrics.statusCode());
            assertTrue(metrics.body().lines().anyMatch(line -> line.equals("ominicat_session_failures_total " + expected)));
        }
    }

    private static OminiCatServer server(int queue, int drain, Supplier<Processor> factory) throws InterruptedException {
        var config = new RuntimeConfig("127.0.0.1", 0, queue, 1, 4096, 10, null,
                List.of(new RuntimeConfig.Stage("adversarial-test", Map.of())), 8, drain);
        return ServerAdversarialTest.server(config, factory).start();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long since = System.nanoTime();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - since > SECONDS.toNanos(3)) fail("resource did not settle");
            Thread.sleep(5);
        }
    }
}
