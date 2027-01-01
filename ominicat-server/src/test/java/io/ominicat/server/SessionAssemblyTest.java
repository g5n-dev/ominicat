package io.ominicat.server;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import io.ominicat.core.WorkerThreads;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class SessionAssemblyTest {
    private static final String END = "{\"type\":\"end\"}";
    private static final String INTERRUPT = "{\"type\":\"interrupt\"}";
    private static final String OLD = "{\"type\":\"text\",\"text\":\"old\"}";
    private static final String NEW = "{\"type\":\"text\",\"text\":\"new\"}";
    private static final OminiCatServer.Resources EMPTY = new OminiCatServer.Resources(0, 0, 0, 0, 0);

    @Test void idleTimeoutClosesTheSocketWithoutHidingAnUnfinishedFactory() throws Exception {
        var factory = new BlockedFactory();
        try (var server = server(factory, 1, 0)) {
            try (var socket = factory.open(server)) {
                var close = socket.read();
                assertEquals(8, close.opcode());
                assertEquals(1009, close.closeCode());
                await(() -> server.resources().activeSessions() == 0);
                assertHeld(server, factory);
                try (var another = new RawWebSocketClient(server.port())) { assertEquals(503, another.status); }
            } finally { factory.release.countDown(); }
            assertReleased(server, factory);
        }
    }

    @Test void acceptedEndCanExpireDuringAssemblyEvenWithAHeartbeat() throws Exception {
        var factory = new BlockedFactory();
        try (var server = server(factory, 10, 1)) {
            try (var socket = factory.open(server)) {
                socket.text(END);
                heartbeat(socket);
                var close = socket.read();
                assertEquals(8, close.opcode());
                assertEquals(1011, close.closeCode());
                assertTrue(close.text().contains("Pipeline drain timed out"));
                assertHeld(server, factory);
            } finally { factory.release.countDown(); }
            assertReleased(server, factory);
            assertTrue(factory.seen.isEmpty());
        }
    }

    @Test void startupSharesFifoCapacityAndResetsBeforeDispatchingTheReplacementTurn() throws Exception {
        var factory = new BlockedFactory();
        try (var server = server(factory, 10, 0)) {
            try (var socket = factory.open(server)) {
                socket.text(OLD);
                socket.text(OLD);
                assertTrue(socket.read().text().contains("overloaded"));
                socket.text(INTERRUPT);
                assertEquals(INTERRUPT, socket.read().text());
                socket.text(NEW);
                heartbeat(socket);
                assertEquals(0, factory.interrupts.get());
                factory.release.countDown();
                assertEquals(NEW, socket.read().text());
                socket.text(END);
                assertEquals(END, socket.read().text());
                assertEquals(1000, socket.read().closeCode());
            } finally { factory.release.countDown(); }
            assertReleased(server, factory);
            assertEquals(List.of("reset", "new", "end"), factory.seen);
            assertSame(factory.creator.get(), factory.owner.get());
        }
    }

    @Test void serverShutdownDoesNotWaitForConstructionToCooperate() throws Exception {
        var factory = new BlockedFactory();
        var server = server(factory, 10, 0);
        var stopped = new CountDownLatch(1);
        try (var socket = factory.open(server)) {
            Thread shutdown = WorkerThreads.start("assembly-shutdown-", () -> {
                server.close();
                stopped.countDown();
            });
            try {
                assertTrue(stopped.await(3, SECONDS), "plugin creation blocked transport shutdown");
                assertHeld(server, factory);
            } finally {
                factory.release.countDown();
                shutdown.join(3000);
            }
            assertReleased(server, factory);
        } finally { factory.release.countDown(); server.close(); }
    }

    @Test void aClosedWaiterReleasesAdmissionWithoutEnteringTheBusyLegacyFactory() throws Exception {
        var factory = new BlockedFactory();
        var stage = new RuntimeConfig.Stage("adversarial-test", Map.of());
        var config = new RuntimeConfig("127.0.0.1", 0, 1, 2, 4096, 10, null, List.of(stage));
        try (var server = ServerAdversarialTest.server(config, factory).start()) {
            try (var first = factory.open(server)) {
                try (var second = new RawWebSocketClient(server.port())) {
                    assertEquals(101, second.status);
                    heartbeat(second);
                    assertEquals(2, server.resources().pipelineWorkers());
                    second.frame(8, new byte[]{3, (byte) 232});
                    assertEquals(1000, second.read().closeCode());
                }
                await(() -> server.resources().admittedSessions() == 1);
                assertEquals(1, server.resources().pipelineWorkers());
                assertEquals(2, factory.calls.get()); // Preflight and the first connection.
                heartbeat(first);
            } finally { factory.release.countDown(); }
            assertReleased(server, factory);
            assertEquals(2, factory.calls.get());
        }
    }

    @Test void closingBetweenStagesReleasesThePartialChainAndSkipsTheNextFactory() throws Exception {
        var factory = new BlockedFactory();
        var stage = new RuntimeConfig.Stage("adversarial-test", Map.of());
        var config = new RuntimeConfig("127.0.0.1", 0, 1, 1, 4096, 10, null, List.of(stage, stage));
        factory.preflight = 2;
        try (var server = ServerAdversarialTest.server(config, factory).start()) {
            try (var socket = factory.open(server)) {
                socket.frame(8, new byte[]{3, (byte) 232});
                assertEquals(1000, socket.read().closeCode());
                assertHeld(server, factory);
            } finally { factory.release.countDown(); }
            assertReleased(server, factory);
            assertEquals(3, factory.calls.get());
        }
    }

    @Test void failedConstructionClosesCompletedStagesInReverseWithoutPublishingTheFailure() throws Exception {
        var seen = new CopyOnWriteArrayList<Integer>();
        var invocation = new AtomicInteger();
        RuntimeConfig.Stage stage = new RuntimeConfig.Stage("adversarial-test", Map.of());
        var config = new RuntimeConfig("127.0.0.1", 0, 4, 1, 4096, 10, null, List.of(stage, stage, stage));
        try (var server = ServerAdversarialTest.server(config, () -> {
            int id = invocation.incrementAndGet();
            if (id == 6) throw new IllegalArgumentException("private input");
            return new Processor() {
                @Override public void process(Frame frame, FrameSink next) { fail(); }
                @Override public void close() { seen.add(id); }
            };
        }).start(); var socket = new RawWebSocketClient(server.port())) {
            var close = socket.read();
            assertEquals(1011, close.closeCode());
            assertTrue(close.text().endsWith("Pipeline initialization failed"));
            assertFalse(close.text().contains("private input"));
            await(() -> server.resources().equals(EMPTY));
            assertEquals(List.of(3, 2, 1, 5, 4), seen);
            TimeoutMetrics.assertTotals(server, 1);
        }
    }

    @Test void startupDeadlineIsIndependentOfPingsAndTurnResets() throws Exception {
        var factory = new BlockedFactory();
        try (var server = server(factory, 10, 0, 1)) {
            try (var socket = factory.open(server)) {
                socket.text(OLD);
                socket.text(INTERRUPT);
                assertEquals(INTERRUPT, socket.read().text());
                socket.text(NEW);
                Thread pinger = WorkerThreads.start("startup-heartbeat-", () -> {
                    try {
                        while (!Thread.currentThread().isInterrupted()) {
                            socket.frame(9, new byte[]{7});
                            socket.text(INTERRUPT);
                            Thread.sleep(100);
                        }
                    } catch (IOException | InterruptedException stopped) { /* socket or test ended */ }
                });
                try {
                    int pongs = 0;
                    long started = System.nanoTime();
                    while (true) {
                        var message = socket.read();
                        if (message.opcode() == 8) {
                            assertEquals(1011, message.closeCode());
                            assertTrue(message.text().endsWith("Pipeline initialization timed out"));
                            break;
                        }
                        if (message.opcode() == 10) pongs++;
                        else assertEquals(INTERRUPT, message.text());
                        if (System.nanoTime() - started > SECONDS.toNanos(3)) fail("heartbeat extended initialization");
                    }
                    assertTrue(pongs > 0);
                } finally {
                    pinger.interrupt();
                    pinger.join(2000);
                }
                assertHeld(server, factory);
                try (var busy = new RawWebSocketClient(server.port())) { assertEquals(503, busy.status); }
            } finally { factory.release.countDown(); }
            assertReleased(server, factory);
            assertTrue(factory.seen.isEmpty());
            try (var replacement = new RawWebSocketClient(server.port())) {
                assertEquals(101, replacement.status);
                replacement.text(NEW);
                assertEquals(NEW, replacement.read().text());
                // The previous timer and this session's startup timer must both be disarmed.
                Thread.sleep(1200);
                replacement.text(END);
                assertEquals(END, replacement.read().text());
                assertEquals(1000, replacement.read().closeCode());
            }
            await(() -> server.resources().equals(EMPTY));
            assertEquals(2, factory.closed.get());
            TimeoutMetrics.assertTotals(server, 1, "initialization");
            try (var http = TestHttpClient.create()) {
                var url = URI.create("http://127.0.0.1:" + server.port() + "/api/runtime");
                var request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(3)).GET().build();
                var response = http.send(request, HttpResponse.BodyHandlers.ofString());
                assertEquals(200, response.statusCode());
                var view = new ObjectMapper().readTree(response.body());
                assertEquals(1, view.at("/config/initializationTimeoutSeconds").asInt(-1));
                assertEquals(1, view.at("/metrics/failuresTotal").asInt(-1));
                assertEquals(0, view.at("/metrics/admittedSessions").asInt(-1));
            }
        }
    }

    @Test void overlappingBudgetsCountOnlyThePhaseThatClosedTheSocket() throws Exception {
        var factory = new BlockedFactory();
        var config = new RuntimeConfig("127.0.0.1", 0, 1, 1, 4096, 1, null,
                List.of(new RuntimeConfig.Stage("adversarial-test", Map.of())), 8, 1, 1, 1);
        try (var server = ServerAdversarialTest.server(config, factory).start()) {
            String winner;
            try (var socket = factory.open(server)) {
                socket.text(INTERRUPT);
                assertEquals(INTERRUPT, socket.read().text());
                socket.text(END);
                var close = socket.read();
                assertEquals(8, close.opcode());
                if (close.text().endsWith("Idle connection")) {
                    assertEquals(1009, close.closeCode());
                    winner = "idle";
                } else {
                    assertEquals(1011, close.closeCode());
                    if (close.text().endsWith("Pipeline initialization timed out")) winner = "initialization";
                    else if (close.text().endsWith("Pipeline reset timed out")) winner = "reset";
                    else {
                        assertTrue(close.text().endsWith("Pipeline drain timed out"));
                        winner = "drain";
                    }
                }
                assertHeld(server, factory);
            } finally { factory.release.countDown(); }
            assertReleased(server, factory);
            TimeoutMetrics.assertTotals(server, 1, winner);
        }
    }

    @Test void shorterDrainCanStillWinWhenTheFactoryHasNotReturned() throws Exception {
        var factory = new BlockedFactory();
        try (var server = server(factory, 10, 1, 10)) {
            try (var socket = factory.open(server)) {
                socket.text(END);
                var message = socket.read();
                assertEquals(1011, message.closeCode());
                assertTrue(message.text().endsWith("Pipeline drain timed out"));
                assertHeld(server, factory);
            } finally { factory.release.countDown(); }
            assertReleased(server, factory);
            TimeoutMetrics.assertTotals(server, 1, "drain");
        }
    }

    @Test void startingToDrainDoesNotExtendAnEarlierStartupDeadline() throws Exception {
        var factory = new BlockedFactory();
        try (var server = server(factory, 10, 10, 1)) {
            try (var socket = factory.open(server)) {
                socket.text(END);
                var message = socket.read();
                assertEquals(1011, message.closeCode());
                assertTrue(message.text().endsWith("Pipeline initialization timed out"));
                assertHeld(server, factory);
            } finally { factory.release.countDown(); }
            assertReleased(server, factory);
            TimeoutMetrics.assertTotals(server, 1, "initialization");
        }
    }

    @Test void omittedStartupBudgetPreservesStartupAcrossIdleRenewals() throws Exception {
        var factory = new BlockedFactory();
        try (var server = server(factory, 1, 0)) {
            try (var socket = factory.open(server)) {
                for (int i = 0; i < 7; i++) {
                    heartbeat(socket);
                    Thread.sleep(175);
                }
                assertEquals(0, factory.interrupts.get());
                factory.release.countDown();
                socket.text(END);
                assertEquals(END, socket.read().text());
                assertEquals(1000, socket.read().closeCode());
            } finally { factory.release.countDown(); }
            assertReleased(server, factory);
            TimeoutMetrics.assertTotals(server, 0);
        }
    }

    private static OminiCatServer server(BlockedFactory factory, int idle, int drain, int startup)
            throws InterruptedException {
        var config = new RuntimeConfig("127.0.0.1", 0, 1, 1, 4096, idle, null,
                List.of(new RuntimeConfig.Stage("adversarial-test", Map.of())), 8, drain, startup);
        return ServerAdversarialTest.server(config, factory).start();
    }

    private static OminiCatServer server(BlockedFactory factory, int idle, int drain) throws InterruptedException {
        var config = new RuntimeConfig("127.0.0.1", 0, 1, 1, 4096, idle, null,
                List.of(new RuntimeConfig.Stage("adversarial-test", Map.of())), 8, drain);
        return ServerAdversarialTest.server(config, factory).start();
    }

    private static void heartbeat(RawWebSocketClient socket) throws Exception {
        socket.frame(9, new byte[]{7});
        var pong = socket.read();
        assertEquals(10, pong.opcode());
        assertArrayEquals(new byte[]{7}, pong.payload());
    }

    private static void assertHeld(OminiCatServer server, BlockedFactory factory) throws InterruptedException {
        await(() -> server.resources().connections() == 0 && server.resources().activeSessions() == 0);
        assertEquals(1, server.resources().admittedSessions());
        assertEquals(1, server.resources().pipelineWorkers());
        await(() -> factory.interrupts.get() > 0);
        assertEquals(0, factory.closed.get());
    }

    private static void assertReleased(OminiCatServer server, BlockedFactory factory) throws InterruptedException {
        await(() -> server.resources().equals(EMPTY));
        assertEquals(1, factory.closed.get());
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long started = System.nanoTime();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - started > SECONDS.toNanos(3)) fail("resource did not settle");
            Thread.sleep(5);
        }
    }

    private static final class BlockedFactory implements Supplier<Processor> {
        private int preflight = 1;
        private final AtomicInteger calls = new AtomicInteger(), interrupts = new AtomicInteger(), closed = new AtomicInteger();
        private final AtomicReference<Thread> creator = new AtomicReference<>(), owner = new AtomicReference<>();
        private final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        private final List<String> seen = new CopyOnWriteArrayList<>();

        RawWebSocketClient open(OminiCatServer server) throws Exception {
            var socket = new RawWebSocketClient(server.port());
            try {
                assertEquals(101, socket.status);
                assertTrue(entered.await(3, SECONDS));
                return socket;
            } catch (Throwable failure) {
                socket.close();
                throw failure;
            }
        }

        @Override public Processor get() {
            if (calls.incrementAndGet() <= preflight) return (input, next) -> next.accept(input);
            creator.set(Thread.currentThread());
            entered.countDown();
            while (release.getCount() != 0) {
                try { release.await(); }
                catch (InterruptedException ignored) { interrupts.incrementAndGet(); }
            }
            return new Processor() {
                @Override public void onInterrupt() { seen.add("reset"); }
                @Override public void process(Frame input, FrameSink next) throws Exception {
                    owner.set(Thread.currentThread());
                    seen.add(input instanceof Frame.Text text ? text.text() : "end");
                    next.accept(input);
                }
                @Override public void close() { closed.incrementAndGet(); }
            };
        }
    }
}
