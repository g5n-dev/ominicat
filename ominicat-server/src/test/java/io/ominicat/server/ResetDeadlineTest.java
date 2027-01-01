package io.ominicat.server;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.netty.channel.group.ChannelGroup;
import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import io.ominicat.core.WorkerThreads;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(20)
class ResetDeadlineTest {
    private static final String END = "{\"type\":\"end\"}";
    private static final String INTERRUPT = "{\"type\":\"interrupt\"}";
    private static final String NEW = "{\"type\":\"text\",\"text\":\"new\"}";

    @Test void aStuckOldTurnCannotKeepTheSocketAliveWithPingsAndRepeatedInterrupts() throws Exception {
        var inside = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var server = server(1, () -> (frame, next) -> {
            if (frame.equals(new Frame.Text("old"))) {
                inside.countDown();
                hold(release);
            }
            next.accept(frame);
        }); var socket = new RawWebSocketClient(server.port())) {
            socket.text("{\"type\":\"text\",\"text\":\"old\"}");
            assertTrue(inside.await(3, SECONDS));
            socket.text(INTERRUPT);
            assertEquals(INTERRUPT, socket.read().text());
            var stop = new CountDownLatch(1);
            var traffic = WorkerThreads.start("reset-traffic-", () -> {
                try {
                    while (stop.getCount() != 0) {
                        socket.frame(9, new byte[]{42});
                        socket.text(INTERRUPT);
                        Thread.sleep(100);
                    }
                } catch (IOException | InterruptedException done) { /* The connection or test stopped. */ }
            });
            try {
                int pongs = 0;
                long start = System.nanoTime();
                while (true) {
                    var reply = socket.read();
                    if (reply.opcode() == 8) {
                        timedOut(reply);
                        break;
                    }
                    if (reply.opcode() == 10) pongs++;
                    else assertEquals(INTERRUPT, reply.text());
                    assertTrue(System.nanoTime() - start < SECONDS.toNanos(3), "repeated interrupts renewed the deadline");
                }
                assertTrue(pongs > 0);
                await(() -> server.resources().activeSessions() == 0);
                assertEquals(1, server.resources().pipelineWorkers());
                assertEquals(1, server.resources().admittedSessions());
                try (var blocked = new RawWebSocketClient(server.port())) { assertEquals(503, blocked.status); }
            } finally {
                stop.countDown();
                traffic.interrupt();
                traffic.join(2000);
                release.countDown();
            }
            await(() -> server.resources().admittedSessions() == 0);
            try (var next = new RawWebSocketClient(server.port())) {
                next.text(NEW);
                assertEquals(NEW, next.read().text());
                finish(next);
            }
            await(() -> server.resources().admittedSessions() == 0);
            assertEquals(0, server.resources().pendingOutputBytes());
            TimeoutMetrics.assertTotals(server, 1, "reset");
        } finally { release.countDown(); }
    }

    @Test void aStalledCancellationReceivesOneTerminalInterruptEvenAfterEnd() throws Exception {
        var registered = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        var attempts = new AtomicInteger();
        try (var server = server(1, () -> (AsyncProcessor) (frame, emitter) -> {
            emitter.onCancel(() -> {
                attempts.incrementAndGet();
                entered.countDown();
                try { release.await(6, SECONDS); }
                catch (InterruptedException terminal) { stopped.countDown(); }
            });
            registered.countDown();
        }); var socket = new RawWebSocketClient(server.port())) {
            socket.text(NEW);
            assertTrue(registered.await(3, SECONDS));
            socket.text(INTERRUPT);
            assertEquals(INTERRUPT, socket.read().text());
            assertTrue(entered.await(3, SECONDS));
            socket.text(END);
            socket.text(INTERRUPT);
            assertEquals(INTERRUPT, socket.read().text());
            timedOut(socket.read());
            assertTrue(stopped.await(3, SECONDS));
            await(() -> server.resources().admittedSessions() == 0);
            assertEquals(1, attempts.get());
            TimeoutMetrics.assertTotals(server, 1, "reset");
        } finally { release.countDown(); }
    }

    @Test void aLateResetFencesReplacementWorkEvenWhenTheEventLoopIsDelayed() throws Exception {
        crossDeadline(true);
    }

    @Test void aTimelyResetCancelsTheAlarmBeforeTheEventLoopResumes() throws Exception {
        crossDeadline(false);
    }

    private static void crossDeadline(boolean late) throws Exception {
        var inside = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var paused = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var processed = new CountDownLatch(1);
        try (var server = server(1, () -> new Processor() {
            @Override public void process(Frame frame, FrameSink next) throws Exception {
                processed.countDown();
                next.accept(frame);
            }
            @Override public void onInterrupt() throws InterruptedException {
                inside.countDown();
                release.await();
            }
        }); var socket = new RawWebSocketClient(server.port())) {
            try {
                socket.text(INTERRUPT);
                assertEquals(INTERRUPT, socket.read().text());
                assertTrue(inside.await(3, SECONDS));
                socket.text(NEW);
                socket.frame(9, new byte[]{37});
                assertEquals(10, socket.read().opcode());
                var field = OminiCatServer.class.getDeclaredField("connections");
                field.setAccessible(true);
                var clients = (ChannelGroup) field.get(server);
                assertEquals(1, clients.size());
                clients.iterator().next().eventLoop().execute(() -> {
                    paused.countDown();
                    try { resume.await(6, SECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                });
                assertTrue(paused.await(3, SECONDS));
                if (late) Thread.sleep(1200);
                release.countDown();
                if (late) {
                    await(() -> server.resources().pipelineWorkers() == 0 || processed.getCount() == 0);
                    assertEquals(1, processed.getCount(), "late reset dispatched the replacement turn");
                } else {
                    assertTrue(processed.await(3, SECONDS));
                    Thread.sleep(1200);
                }
            } finally {
                resume.countDown();
                release.countDown();
            }
            if (late) timedOut(socket.read());
            else {
                assertEquals(NEW, socket.read().text());
                finish(socket);
            }
            await(() -> server.resources().admittedSessions() == 0);
            if (late) TimeoutMetrics.assertTotals(server, 1, "reset");
            else TimeoutMetrics.assertTotals(server, 0);
        }
    }

    @Test void successfulResetsGetIndependentBudgetsAndOldAlarmsDoNotCloseTheSession() throws Exception {
        var resets = new AtomicInteger();
        try (var server = server(1, () -> new Processor() {
            @Override public void process(Frame frame, FrameSink next) throws Exception { next.accept(frame); }
            @Override public void onInterrupt() { resets.incrementAndGet(); }
        }); var socket = new RawWebSocketClient(server.port())) {
            for (int i = 1; i <= 2; i++) {
                socket.text(INTERRUPT);
                assertEquals(INTERRUPT, socket.read().text());
                socket.text(NEW);
                assertEquals(NEW, socket.read().text());
                assertEquals(i, resets.get());
            }
            Thread.sleep(1200);
            finish(socket);
        }
    }

    @Test void aDisabledResetLimitLeavesASlowButCooperativeHookAlone() throws Exception {
        try (var server = server(0, () -> new Processor() {
            @Override public void process(Frame frame, FrameSink next) throws Exception { next.accept(frame); }
            @Override public void onInterrupt() throws InterruptedException { Thread.sleep(1200); }
        }); var socket = new RawWebSocketClient(server.port())) {
            socket.text(INTERRUPT);
            assertEquals(INTERRUPT, socket.read().text());
            socket.text(NEW);
            assertEquals(NEW, socket.read().text());
            finish(socket);
        }
    }

    @Test void disconnectClearsAPendingLongAlarmAndReleasesTheWorker() throws Exception {
        var started = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var server = server(86400, () -> new Processor() {
            @Override public void process(Frame frame, FrameSink next) { fail(); }
            @Override public void onInterrupt() throws InterruptedException {
                started.countDown();
                try { release.await(6, SECONDS); }
                catch (InterruptedException closed) { stopped.countDown(); }
            }
        })) {
            try (var socket = new RawWebSocketClient(server.port())) {
                socket.text(INTERRUPT);
                assertEquals(INTERRUPT, socket.read().text());
                assertTrue(started.await(3, SECONDS));
            }
            assertTrue(stopped.await(3, SECONDS));
            await(() -> server.resources().admittedSessions() == 0 && server.resources().connections() == 0);
            assertEquals(0, NettyQueueProbe.sample(server).scheduledTasks());
            TimeoutMetrics.assertTotals(server, 0);
        } finally { release.countDown(); }
    }

    private static OminiCatServer server(int timeout, Supplier<Processor> factory) throws InterruptedException {
        var config = new RuntimeConfig("127.0.0.1", 0, 4, 1, 4096, 10, null,
                List.of(new RuntimeConfig.Stage("adversarial-test", Map.of())), 8, 0, 0, timeout);
        return ServerAdversarialTest.server(config, factory).start();
    }

    private static void finish(RawWebSocketClient socket) throws IOException {
        socket.text(END);
        assertEquals(END, socket.read().text());
        assertEquals(1000, socket.read().closeCode());
    }

    private static void timedOut(RawWebSocketClient.Message close) {
        assertEquals(8, close.opcode());
        assertEquals(1011, close.closeCode());
        assertTrue(close.text().endsWith("Pipeline reset timed out"));
    }

    private static void hold(CountDownLatch release) {
        while (true) {
            try { assertTrue(release.await(10, SECONDS)); return; }
            catch (InterruptedException ignored) { /* Simulate a blocking call that ignores cancellation. */ }
        }
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long since = System.nanoTime();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - since > SECONDS.toNanos(3)) fail("resource did not settle");
            Thread.sleep(5);
        }
    }
}
