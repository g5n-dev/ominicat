package io.ominicat.server;

import static io.ominicat.server.VoiceFixtures.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.ominicat.core.Frame;
import io.ominicat.core.WorkerThreads;
import io.ominicat.core.spi.PluginRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Concurrent turns share HTTP clients and alarms. Each must keep its own reset, text and sample origin. */
@Timeout(25)
final class SimultaneousRecoveryTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int ASR = 1, CHAT = 2, SPEECH = 3, EXPIRE = 4;
    private final CountDownLatch entered = new CountDownLatch(4);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicBoolean premature = new AtomicBoolean();
    private final ConcurrentLinkedQueue<Integer> speechInputs = new ConcurrentLinkedQueue<>();

    @Test void threeInterruptsAndOneExpiredQueueReleaseOnlyTheirOwnWork() throws Exception {
        var example = RuntimeConfig.load(Path.of("..", "config", "voice-streaming.yaml"));
        var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 32);
        try (var threads = WorkerThreads.executor("voice-recovery-", 12, 64)) {
            http.setExecutor(threads);
            http.createContext("/v1/audio/transcriptions", this::transcribe);
            http.createContext("/v1/chat/completions", this::chat);
            http.createContext("/v1/audio/speech", this::speech);
            http.start();
            try {
                var config = loopback(example, 4, (type, options) -> {
                    options.put("baseUrl", "http://127.0.0.1:" + http.getAddress().getPort() + "/v1");
                    options.put("model", "fixture");
                    if (type.equals("openai-speech")) options.put("providerQueueTimeoutMillis", "2500");
                });
                try (var server = new OminiCatServer(config, new PluginRegistry()).start()) {
                    exercise(server);
                    awaitEmpty(server);
                    TimeoutMetrics.assertProviders(server, 1, "queue");
                    assertFalse(premature.get());
                    assertEquals(List.of(3, 4, 11, 12, 13, 15), speechInputs.stream().sorted().toList());
                }
            } finally {
                release.countDown();
                http.stop(0);
            }
        }
    }

    private void exercise(OminiCatServer server) throws Exception {
        int port = server.port();
        try (var asr = new RawWebSocketClient(port); var chat = new RawWebSocketClient(port);
             var speech = new RawWebSocketClient(port); var expiring = new RawWebSocketClient(port)) {
            var clients = List.of(asr, chat, speech, expiring);
            for (int i = 0; i < clients.size(); i++) {
                var client = clients.get(i);
                client.socket.setSoTimeout(8000);
                sendTurn(client, samples(i + 1, 640), 0);
            }
            assertTrue(entered.await(5, SECONDS), "four distinct suspended requests");
            expect(chat, reply(CHAT));
            verify(speech, SPEECH, 0);
            verify(expiring, EXPIRE, 0);
            try (var unavailable = new RawWebSocketClient(port)) { assertEquals(503, unavailable.status); }

            // Send replacement input before reading any acknowledgement.
            for (int i = 0; i < 3; i++) {
                clients.get(i).text(INTERRUPT);
                sendTurn(clients.get(i), samples(11 + i, 640), 320);
            }
            for (int i = 0; i < 3; i++) {
                expect(clients.get(i), INTERRUPT);
                verify(clients.get(i), 11 + i, clients.get(i) == speech ? 480 : 0);
            }
            var close = expiring.read();
            assertEquals(8, close.opcode());
            assertEquals(1011, close.closeCode());
            ServerAdversarialTest.await(() -> server.resources().admittedSessions() == 3, Duration.ofSeconds(3));
            // The other three sockets and all four previous HTTP handlers are still open.
            try (var fresh = new RawWebSocketClient(port)) {
                sendTurn(fresh, samples(15, 640), 0);
                verify(fresh, 15, 0);
                finish(fresh);
            }
            for (var client : List.of(asr, chat, speech)) finish(client);
        }
    }

    private static byte[] samples(int tag, int size) {
        byte[] pcm = new byte[size];
        Arrays.fill(pcm, (byte) tag);
        return pcm;
    }

    private static String reply(int tag) throws Exception { return CODEC.encode(new Frame.Text("reply-" + tag)); }

    private static void verify(RawWebSocketClient peer, int tag, long origin) throws Exception {
        expect(peer, reply(tag));
        expect(peer, CODEC.encode(new Frame.Audio(ByteBuffer.wrap(samples(tag, 960)), 24000, 1, "speech", origin)));
    }

    private void hold() throws IOException {
        entered.countDown();
        try {
            if (!release.await(16, SECONDS)) premature.set(true);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IOException(failure);
        }
    }

    private void transcribe(HttpExchange exchange) throws IOException {
        try (exchange) {
            byte[] body = exchange.getRequestBody().readAllBytes();
            int start = new String(body, StandardCharsets.ISO_8859_1).indexOf("RIFF") + 44;
            if (start < 44 || start + 640 > body.length) throw new IOException("missing WAV");
            int tag = body[start];
            if (tag == ASR) { hold(); return; }
            write(exchange, "application/json", ("{\"text\":\"question-" + tag + "\"}").getBytes(UTF_8));
        }
    }

    private void chat(HttpExchange exchange) throws IOException {
        try (exchange) {
            String prompt = JSON.readTree(exchange.getRequestBody()).path("messages").path(1).path("content").asText();
            var questions = prompt.lines().filter(line -> line.startsWith("user: ")).toList();
            if (questions.size() != 1) throw new IOException("history survived reset");
            int tag = Integer.parseInt(questions.get(0).substring("user: question-".length()));
            String delta = "data: {\"choices\":[{\"delta\":{\"content\":\"reply-" + tag + "\"}}]}\n\n";
            write(exchange, "text/event-stream", (delta + (tag == CHAT ? "" : "data: [DONE]\n\n")).getBytes(UTF_8));
            if (tag == CHAT) hold();
        }
    }

    private void speech(HttpExchange exchange) throws IOException {
        try (exchange) {
            String text = JSON.readTree(exchange.getRequestBody()).path("input").asText();
            int tag = Integer.parseInt(text.substring("reply-".length()));
            speechInputs.add(tag);
            write(exchange, "audio/pcm", samples(tag, 960));
            if (tag == SPEECH || tag == EXPIRE) hold();
        }
    }

    private static void write(HttpExchange exchange, String type, byte[] bytes) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(200, 0);
        exchange.getResponseBody().write(bytes);
        exchange.getResponseBody().flush();
    }
}
