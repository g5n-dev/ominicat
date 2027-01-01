package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(18)
class WriteDeadlineTest {
    private static final String SLOW = "{\"type\":\"text\",\"text\":\"slow\"}";
    private static final String BURST = "{\"type\":\"text\",\"text\":\"burst\"}";
    private static final String FAST = "{\"type\":\"text\",\"text\":\"ready\"}";
    private static final OminiCatServer.Resources EMPTY = new OminiCatServer.Resources(0, 0, 0, 0, 0);

    @Test void inboundActivityCannotRetainOneStalledWriteOrItsAdmissionSlot() throws Exception {
        stalled(SLOW);
    }

    @Test void aBurstOfSmallWritesStillExpiresBelowTheOutputBudget() throws Exception {
        stalled(BURST);
    }

    private void stalled(String request) throws Exception {
        try (var server = start(1); var peer = new RawWebSocketClient(server.port())) {
            assertEquals(101, peer.status);
            peer.text(request);
            await(() -> server.resources().pendingOutputBytes() > 0);
            // All scheduled data fits below the byte cap. No further replies,
            // no end and no silence on the inbound side to trigger other limits.
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
            while (!server.resources().equals(EMPTY) && System.nanoTime() < until) {
                try { peer.frame(10, new byte[0]); }
                catch (IOException disconnected) { await(() -> server.resources().equals(EMPTY)); break; }
                Thread.sleep(80);
            }
            assertEquals(EMPTY, server.resources());
            TimeoutMetrics.assertTotals(server, 1, "write");
            try (var replacement = new RawWebSocketClient(server.port())) {
                assertEquals(101, replacement.status);
                replacement.text(FAST);
                assertEquals(FAST, replacement.read().text());
            }
        }
    }

    @Test void completedWritesCannotExpireLaterOrShortenTheNextDeadline() throws Exception {
        try (var server = start(1); var peer = new RawWebSocketClient(server.port())) {
            assertEquals(101, peer.status);
            for (int index = 0; index < 4; index++) {
                peer.text(FAST);
                assertEquals(FAST, peer.read().text());
                peer.frame(9, new byte[] {1});
                assertEquals(10, peer.read().opcode());
                Thread.sleep(350);
            }
            peer.text("{\"type\":\"end\"}");
            assertTrue(peer.read().text().contains("end"));
            assertEquals(1000, peer.read().closeCode());
            await(() -> server.resources().equals(EMPTY));
            TimeoutMetrics.assertTotals(server, 0);
        }
    }

    @Test void disabledWriteClockKeepsTheExistingByteAndInboundLimits() throws Exception {
        try (var server = start(0)) {
            try (var peer = new RawWebSocketClient(server.port())) {
                peer.text(SLOW);
                await(() -> server.resources().pendingOutputBytes() > 0);
                for (int index = 0; index < 15; index++) {
                    Thread.sleep(100);
                    peer.frame(10, new byte[0]);
                }
                assertTrue(server.resources().pendingOutputBytes() > 0);
                assertEquals(1, server.resources().admittedSessions());
                // Closing a socket with unread bytes can independently reset the connection.
                TimeoutMetrics.assertTotals(server, 0);
            }
            await(() -> server.resources().equals(EMPTY));
        }
    }

    private static OminiCatServer start(int seconds) throws InterruptedException {
        var stage = new RuntimeConfig.Stage("adversarial-test", Map.of());
        var config = new RuntimeConfig("127.0.0.1", 0, 8, 1, 16 * 1024 * 1024, 3, null,
                List.of(stage), 32, 0, 0, 0, seconds);
        return ServerAdversarialTest.server(config, () -> (frame, next) -> {
            if (frame instanceof Frame.Text text && text.text().equals("slow")) {
                next.accept(new Frame.Text("x".repeat(8 * 1024 * 1024)));
            } else if (frame instanceof Frame.Text input && input.text().equals("burst")) {
                var part = new Frame.Text("x".repeat(2048));
                for (int i = 0; i < 4096; i++) next.accept(part);
            } else next.accept(frame);
        }).start();
    }

    private static void await(BooleanSupplier done) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!done.getAsBoolean() && System.nanoTime() < until) Thread.sleep(10);
        assertTrue(done.getAsBoolean());
    }
}
