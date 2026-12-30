package io.ominicat.server;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.net.Socket;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class InboundIdleTest {
    private static final OminiCatServer.Resources EMPTY = new OminiCatServer.Resources(0, 0, 0, 0, 0);
    private static final String END = "{\"type\":\"end\"}";

    @Test void eachInboundHeartbeatRenewsTheBudgetThenThePeerGetsOneClose() throws Exception {
        try (var server = ServerAdversarialTest.server(1, 4096, 1, () -> (in, out) -> out.accept(in)).start()) {
            try (var socket = new RawWebSocketClient(server.port())) {
                assertEquals(101, socket.status);
                long start = System.nanoTime();
                int pings = 0;
                do {
                    Thread.sleep(150);
                    byte[] payload = {(byte) pings++};
                    socket.frame(9, payload);
                    var pong = socket.read();
                    assertEquals(10, pong.opcode());
                    assertArrayEquals(payload, pong.payload());
                } while (System.nanoTime() - start < MILLISECONDS.toNanos(1350));
                assertIdleClose(socket.read());
                assertEquals(-1, socket.socket.getInputStream().read());
            }
            awaitRelease(server);
            try (var replacement = new RawWebSocketClient(server.port())) {
                assertEquals(101, replacement.status);
                replacement.text(END);
                assertEquals(END, replacement.read().text());
                assertEquals(1000, replacement.read().closeCode());
            }
            awaitRelease(server);
            assertFailures(server, 1);
        }
    }

    @Test void outboundProgressAloneDoesNotExtendTheInboundBudget() throws Exception {
        var cancelled = new CountDownLatch(1);
        try (var server = ServerAdversarialTest.server(1, 4096, 1, () -> (in, out) -> {
            try {
                for (int i = 0; i < 30; i++) {
                    out.accept(in);
                    Thread.sleep(150);
                }
            } finally { cancelled.countDown(); }
        }).start()) {
            try (var socket = new RawWebSocketClient(server.port())) {
                String text = "{\"type\":\"text\",\"text\":\"progress\"}";
                socket.text(text);
                int received = 0;
                var message = socket.read();
                while (message.opcode() == 1) {
                    assertEquals(text, message.text());
                    received++;
                    message = socket.read();
                }
                assertTrue(received > 0 && received < 30, "output kept the idle session alive");
                assertIdleClose(message);
                assertTrue(cancelled.await(3, SECONDS));
            }
            awaitRelease(server);
            assertFailures(server, 1);
        }
    }

    @Test void theHttpListenerStillClosesIdleConnectionsBeforeUpgrade() throws Exception {
        try (var server = ServerAdversarialTest.server(1, 4096, 1, () -> (in, out) -> out.accept(in)).start()) {
            try (var socket = new Socket("127.0.0.1", server.port())) {
                socket.setSoTimeout(5000);
                assertEquals(-1, socket.getInputStream().read());
            }
            awaitRelease(server);
            assertFailures(server, 0);
        }
    }

    private static void assertIdleClose(RawWebSocketClient.Message message) {
        assertEquals(8, message.opcode());
        assertEquals(1009, message.closeCode());
        assertTrue(message.text().toLowerCase(java.util.Locale.ROOT).contains("idle"));
    }

    private static void awaitRelease(OminiCatServer server) throws InterruptedException {
        long start = System.nanoTime();
        while (!EMPTY.equals(server.resources()) && System.nanoTime() - start < SECONDS.toNanos(3)) Thread.sleep(5);
        assertEquals(EMPTY, server.resources());
    }

    private static void assertFailures(OminiCatServer server, int count) throws Exception {
        try (var peer = TestHttpClient.create()) {
            var uri = URI.create("http://127.0.0.1:" + server.port() + "/metrics");
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(3)).GET().build();
            var response = peer.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertTrue(response.body().lines().anyMatch(line -> line.equals("ominicat_session_failures_total " + count)));
        }
    }
}
