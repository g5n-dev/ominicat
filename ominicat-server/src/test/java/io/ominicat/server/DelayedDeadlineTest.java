package io.ominicat.server;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.netty.channel.group.ChannelGroup;
import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Let the worker settle overlapping operations while the transport cannot run any alarms. */
@Timeout(15)
class DelayedDeadlineTest {
    private static final String INTERRUPT = "{\"type\":\"interrupt\"}";
    private static final String END = "{\"type\":\"end\"}";
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch paused = new CountDownLatch(1);
    private final CountDownLatch resume = new CountDownLatch(1);
    private Thread worker;
    private AsyncEmitter callback;
    private int lateCalls;
    private boolean returnNormally;
    private boolean interruptDuringStartup;

    @Test void aLateFactoryFailureStillTimesOut() throws Exception {
        check(true, 1, 0, 1200, "initialization");
    }

    @Test void aLateResetFailureStillTimesOut() throws Exception {
        check(false, 1, 0, 1200, "reset");
    }

    @Test void anEarlierResetDeadlineSurvivesAnAcceptedEnd() throws Exception {
        check(false, 1, 1, 1200, "reset");
    }

    @Test void aShorterDrainDeadlineCanWinDuringInitialization() throws Exception {
        check(true, 2, 1, 2200, "drain");
    }

    @Test void aLateSuccessfulResetCannotHideAShorterDrain() throws Exception {
        returnNormally = true;
        check(false, 2, 1, 2200, "drain");
    }

    @Test void aFactoryWithinItsOwnBudgetCannotAdmitQueuedWorkAfterDrainExpiry() throws Exception {
        returnNormally = true;
        check(true, 10, 1, 1200, "drain");
    }

    @Test void aResetWithinItsOwnBudgetCannotAdmitQueuedWorkAfterDrainExpiry() throws Exception {
        returnNormally = true;
        check(false, 10, 1, 1200, "drain");
    }

    @Test void aDisabledResetTimerStillHonorsTheAcceptedDrain() throws Exception {
        returnNormally = true;
        check(false, 0, 1, 1200, "drain");
    }

    @Test void resetExpiryDuringAssemblyStopsBeforeCallingTheHook() throws Exception {
        returnNormally = true;
        interruptDuringStartup = true;
        check(true, 10, 0, 1200, "reset");
    }

    @Test void aTimelyFactoryFailureKeepsItsReason() throws Exception {
        check(true, 10, 0, 0, null);
    }

    @Test void aTimelyResetFailureRemainsAProcessorFailure() throws Exception {
        check(false, 10, 0, 0, null);
    }

    private void check(boolean startup, int budget, int drain, int delay, String expected) throws Exception {
        int stages = interruptDuringStartup ? 2 : 1;
        int reset = interruptDuringStartup ? 1 : (startup ? 0 : budget);
        var config = new RuntimeConfig("127.0.0.1", 0, 4, 1, 4096, 10, null,
                Collections.nCopies(stages, new RuntimeConfig.Stage("adversarial-test", Map.of())), 8, drain,
                startup ? budget : 0, reset);
        var creations = new AtomicInteger();
        var closed = new AtomicInteger();
        var processed = new AtomicInteger();
        try (var server = ServerAdversarialTest.server(config, () -> {
            // Preflight and a replacement connection both use a working stage.
            if (creations.incrementAndGet() != stages + 1) return (frame, next) -> next.accept(frame);
            if (startup) holdOperation();
            return new Processor() {
                @Override public void close() { closed.incrementAndGet(); }
                @Override public void process(Frame frame, FrameSink next) { processed.incrementAndGet(); }
                @Override public void onInterrupt() {
                    if (startup) processed.incrementAndGet();
                    else holdOperation();
                }
            };
        }).start()) {
            try (var socket = new RawWebSocketClient(server.port())) {
                try {
                    if (!startup) {
                        socket.text(INTERRUPT);
                        assertEquals(INTERRUPT, socket.read().text());
                    }
                    assertTrue(entered.await(3, SECONDS));
                    if (interruptDuringStartup) {
                        socket.text(INTERRUPT);
                        assertEquals(INTERRUPT, socket.read().text());
                    }
                    socket.text("{\"type\":\"text\",\"text\":\"queued\"}");
                    if (drain > 0) socket.text(END);
                    socket.frame(9, new byte[]{41});
                    assertEquals(10, socket.read().opcode());
                    pauseLoop(server);
                    if (delay > 0) Thread.sleep(delay);
                    release.countDown();
                    worker.join(SECONDS.toMillis(3));
                    assertFalse(worker.isAlive());
                    assertEquals(0, processed.get());
                    assertEquals(stages + 1, creations.get(), "another factory started after expiry");
                    assertEquals(startup && !returnNormally ? 0 : 1, closed.get());
                } finally {
                    release.countDown();
                    resume.countDown();
                }
                var close = socket.read();
                assertEquals(1011, close.closeCode());
                String failure = startup ? "Pipeline initialization failed" : "Processor failed";
                String reason = expected == null ? failure : "Pipeline " + expected + " timed out";
                assertTrue(close.text().endsWith(reason), close::text);
            }
            verifyRecovery(server, expected);
        } finally {
            release.countDown();
            resume.countDown();
        }
    }

    @Test void aStalledProcessorCannotStartAnotherQueuedInputOrEndAfterExpiry() throws Exception {
        resumeAfterExpiry((frame, next) -> {
            if (frame instanceof Frame.Text text && text.text().equals("hold")) holdOperation();
            else lateCalls++;
        }, (frame, next) -> fail("no downstream output"), false, false);
    }

    @Test void aLateSynchronousEmissionCannotStartAnAsynchronousStage() throws Exception {
        resumeAfterExpiry((frame, next) -> {
            if (frame instanceof Frame.Text text && text.text().equals("hold")) {
                holdOperation();
                next.accept(frame);
            }
        }, (AsyncProcessor) (frame, emitter) -> {
            lateCalls++;
            emitter.complete();
        }, false, false);
    }

    @Test void aCallbackQueuedAfterDrainExpiryCannotStartTheNextStage() throws Exception {
        resumeAfterExpiry((AsyncProcessor) (frame, emitter) -> {
            if (frame instanceof Frame.Text text && text.text().equals("hold")) {
                worker = Thread.currentThread();
                callback = emitter;
                entered.countDown();
            } else emitter.complete();
        }, (frame, next) -> lateCalls++, false, false);
    }

    @Test void aLateResetHookCannotStartAnotherHook() throws Exception {
        lateHook(true);
    }

    @Test void aDrainExpiringDuringResetAlsoStopsTheNextHook() throws Exception {
        lateHook(false);
    }

    private void lateHook(boolean useResetBudget) throws Exception {
        resumeAfterExpiry(new Processor() {
            @Override public void process(Frame frame, FrameSink next) { lateCalls++; }
            @Override public void onInterrupt() { holdOperation(); }
        }, new Processor() {
            @Override public void process(Frame frame, FrameSink next) { lateCalls++; }
            @Override public void onInterrupt() { lateCalls++; }
        }, true, useResetBudget);
    }

    private void resumeAfterExpiry(Processor first, Processor second, boolean resetting, boolean resetBudget)
            throws Exception {
        returnNormally = true;
        String phase = resetBudget ? "reset" : "drain";
        var config = new RuntimeConfig("127.0.0.1", 0, 8, 1, 4096, 10, null,
                Collections.nCopies(2, new RuntimeConfig.Stage("adversarial-test", Map.of())),
                8, resetBudget ? 0 : 1, 0, resetBudget ? 1 : 0);
        var creations = new AtomicInteger();
        try (var server = ServerAdversarialTest.server(config, () -> switch (creations.incrementAndGet()) {
            // The first two stages are preflight. Reconnect with a normal pipeline.
            case 3 -> first;
            case 4 -> second;
            default -> (frame, next) -> next.accept(frame);
        }).start()) {
            try (var socket = new RawWebSocketClient(server.port())) {
                try {
                    socket.text(resetting ? INTERRUPT : "{\"type\":\"text\",\"text\":\"hold\"}");
                    if (resetting) assertEquals(INTERRUPT, socket.read().text());
                    assertTrue(entered.await(3, SECONDS));
                    socket.text("{\"type\":\"text\",\"text\":\"queued\"}");
                    if (!resetBudget) socket.text(END);
                    socket.frame(9, new byte[]{42});
                    assertEquals(10, socket.read().opcode());
                    pauseLoop(server);
                    Thread.sleep(1200);
                    release.countDown();
                    if (callback != null) {
                        assertTrue(callback.tryEmit(new Frame.Text("late")));
                        callback.complete();
                    }
                    worker.join(SECONDS.toMillis(3));
                    assertFalse(worker.isAlive());
                    assertEquals(0, lateCalls, "processor or hook entered after " + phase + " expiry");
                } finally {
                    release.countDown();
                    resume.countDown();
                }
                var close = socket.read();
                assertEquals(1011, close.closeCode());
                assertTrue(close.text().endsWith("Pipeline " + phase + " timed out"), close::text);
            }
            verifyRecovery(server, phase);
        }
    }

    private static void verifyRecovery(OminiCatServer server, String expected) throws Exception {
        await(() -> server.resources().admittedSessions() == 0);
        try (var fresh = new RawWebSocketClient(server.port())) {
            fresh.text(END);
            assertEquals(END, fresh.read().text());
            assertEquals(1000, fresh.read().closeCode());
        }
        await(() -> server.resources().admittedSessions() == 0);
        TimeoutMetrics.assertTotals(server, 1, expected == null ? new String[0] : new String[]{expected});
    }

    private void holdOperation() {
        worker = Thread.currentThread();
        entered.countDown();
        try { assertTrue(release.await(7, SECONDS)); }
        catch (InterruptedException e) { throw new AssertionError(e); }
        if (!returnNormally) throw new IllegalStateException("synthetic failure");
    }

    private void pauseLoop(OminiCatServer server) throws Exception {
        var field = OminiCatServer.class.getDeclaredField("connections");
        field.setAccessible(true);
        var clients = (ChannelGroup) field.get(server);
        assertEquals(1, clients.size());
        clients.iterator().next().eventLoop().execute(() -> {
            paused.countDown();
            try { resume.await(8, SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        assertTrue(paused.await(3, SECONDS));
    }

    private static void await(BooleanSupplier done) throws Exception {
        long start = System.nanoTime();
        while (!done.getAsBoolean() && System.nanoTime() - start < SECONDS.toNanos(3)) Thread.sleep(10);
        assertTrue(done.getAsBoolean());
    }
}
