package io.ominicat.server;

import static io.ominicat.server.VoiceFixtures.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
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
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Exercise the low-latency example, including a burst behind unfinished synthesis. */
@Timeout(50)
class StreamingVoiceTest {
    private static final boolean EXAMPLE_TIMEOUT = Boolean.getBoolean("ominicat.testVoiceExampleTimeout");
    private static final int QUEUE_MILLIS = EXAMPLE_TIMEOUT ? 30_000 : 1000;
    private static final int CHAT_MILLIS = EXAMPLE_TIMEOUT ? 10_000 : 1200;
    private static final int PCM_MILLIS = EXAMPLE_TIMEOUT ? 12_000 : 1200;
    private enum Mode { PLAY, RESET, QUEUE, CHAT, PCM }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final byte[] HEAD = new byte[960];
    private static final byte[] TAIL = {7, 8};
    private static final byte[] REPLY = {1, 2, 3, 4};
    private Mode mode;
    private final CountDownLatch followUp = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final ConcurrentLinkedQueue<String> speech = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<String> prompts = new ConcurrentLinkedQueue<>();
    private final AtomicInteger requests = new AtomicInteger();

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void followUpWhileSpeechIsOpenDrainsOrIsFencedByReset(boolean reset) throws Exception {
        exercise(reset ? Mode.RESET : Mode.PLAY, server -> {
            try (var client = connect(server)) {
                send(client, 0);
                expect(client, CODEC.encode(new Frame.Text("first")));
                expect(client, audio(HEAD, 0));
                send(client, 1);
                assertTrue(followUp.await(5, SECONDS), "second reply must start before first speech EOF");
                if (reset) {
                    client.text(INTERRUPT);
                    send(client, 2);
                    expect(client, INTERRUPT);
                    expect(client, CODEC.encode(new Frame.Text("replacement")));
                } else {
                    release.countDown();
                    expect(client, audio(TAIL, 480));
                    expect(client, BOUNDARY);
                    expect(client, BOUNDARY);
                    expectBurst(client);
                }
                expect(client, audio(REPLY, reset ? 480 : 481));
                if (reset) {
                    expect(client, BOUNDARY);
                    expect(client, BOUNDARY);
                    // Old alarms must not retire the replacement generation.
                    Thread.sleep(QUEUE_MILLIS + 100L);
                    send(client, 3);
                    expect(client, CODEC.encode(new Frame.Text("replacement")));
                    expect(client, audio(REPLY, 482));
                }
                finish(client);
            }
            awaitEmpty(server);
            assertEquals(reset ? 4 : 2, requests.get());
            assertEquals(reset ? List.of("first", "replacement", "replacement") : List.of("first", "x".repeat(256)),
                    List.copyOf(speech));
            var submitted = List.copyOf(prompts);
            assertEquals(requests.get(), submitted.size());
            assertTrue(submitted.get(1).contains("user: question 0\nuser: question 1"));
            if (reset) {
                assertEquals(1, release.getCount());
                assertFalse(submitted.get(2).contains("question 0"));
                assertFalse(submitted.get(2).contains("question 1"));
                assertTrue(submitted.get(2).contains("user: question 2"));
                assertTrue(submitted.get(3).contains("user: question 2\nuser: question 3"));
            }
        });
    }

    @Test
    void expiredSpeechQueueFreesTheOnlySlotBeforeTheOldResponseEnds() throws Exception {
        exercise(Mode.QUEUE, server -> {
            try (var client = connect(server)) {
                long start = System.nanoTime();
                send(client, 0);
                expect(client, CODEC.encode(new Frame.Text("first")));
                // The second boundary waits behind the first synthesis. For a
                // full budget keep receiving PCM so no body idle limit can win.
                for (int i = 0; i < (EXAMPLE_TIMEOUT ? 5 : 1); i++) expect(client, audio(HEAD, i * 480L));
                verifyExpiry(client, start, QUEUE_MILLIS, 34_000);
            }
            recover(server);
            assertEquals(List.of("first", "x".repeat(256)), List.copyOf(speech));
        });
    }

    @Test
    void incompleteSamplesCannotKeepTheSpeechResponseAlive() throws Exception {
        exercise(Mode.PCM, server -> {
            try (var client = connect(server)) {
                long start = System.nanoTime();
                send(client, 0);
                expect(client, CODEC.encode(new Frame.Text("first")));
                // The third full packet arrives after the first progress deadline.
                for (int i = 0; i < 3; i++) expect(client, audio(HEAD, i * 480L));
                verifyExpiry(client, start, 2 * PCM_MILLIS, 29_000);
            }
            recover(server);
            assertEquals(List.of("first", "x".repeat(256)), List.copyOf(speech));
        });
    }

    @Test
    void textRenewsTheProgressBudgetButLaterCommentsCannotDoSo() throws Exception {
        exercise(Mode.CHAT, server -> {
            try (var client = connect(server)) {
                long start = System.nanoTime();
                send(client, 0);
                // The third delta arrives after the original progress deadline.
                for (int i = 0; i < 3; i++) expect(client, CODEC.encode(new Frame.Text("first")));
                verifyExpiry(client, start, 2 * CHAT_MILLIS, 27_000);
            }
            recover(server);
            assertEquals(List.of("x".repeat(256)), List.copyOf(speech));
        });
    }

    private void verifyExpiry(RawWebSocketClient client, long start, int minimum, int upper) throws IOException {
        var close = client.read();
        long millis = (System.nanoTime() - start) / 1_000_000L;
        assertEquals(8, close.opcode());
        assertEquals(1011, close.closeCode());
        assertTrue(millis >= minimum, "deadline fired early at " + millis);
        if (EXAMPLE_TIMEOUT) {
            System.out.println("Interactive timeout " + mode + " " + millis + " ms");
            assertTrue(millis < upper, "a later HTTP limit may have fired");
        }
    }

    private void recover(OminiCatServer server) throws Exception {
        awaitEmpty(server);
        try (var client = connect(server)) {
            send(client, 0);
            expectBurst(client);
            expect(client, audio(REPLY, 0));
            finish(client);
        }
        awaitEmpty(server);
        assertEquals(1, release.getCount());
        assertFalse(List.copyOf(prompts).get(1).contains("question 0"));
        TimeoutMetrics.assertProviders(server, 1, mode == Mode.QUEUE ? "queue" : "content_idle");
    }

    private static void expectBurst(RawWebSocketClient client) throws Exception {
        var value = CODEC.encode(new Frame.Text("x"));
        for (int i = 0; i < 256; i++) expect(client, value);
    }

    private static RawWebSocketClient connect(OminiCatServer server) throws IOException {
        var client = new RawWebSocketClient(server.port());
        client.socket.setSoTimeout(EXAMPLE_TIMEOUT ? 40_000 : 5000);
        return client;
    }

    private interface Scenario {
        void run(OminiCatServer server) throws Exception;
    }

    private void exercise(Mode mode, Scenario scenario) throws Exception {
        this.mode = mode;
        var example = RuntimeConfig.load(Path.of("..", "config", "voice-streaming.yaml"));
        assertEquals(512, example.queueCapacity());
        assertEquals(10, example.initializationTimeoutSeconds());
        assertEquals(10, example.resetTimeoutSeconds());
        assertEquals(10, example.writeTimeoutSeconds());
        assertEquals(90, example.drainTimeoutSeconds());
        var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        try (var workers = WorkerThreads.executor("voice-streaming-test-", 4)) {
            http.setExecutor(workers);
            http.createContext("/v1/audio/transcriptions", this::transcribe);
            http.createContext("/v1/chat/completions", this::answer);
            http.createContext("/v1/audio/speech", this::synthesize);
            http.start();
            try {
                var config = VoiceFixtures.loopback(example, 1, (type, options) -> {
                    assertEquals("OPENAI_API_KEY", options.get("apiKeyEnv"));
                    assertEquals("30", options.get("timeoutSeconds"));
                    assertEquals("10000", options.get("bodyIdleTimeoutMillis"));
                    assertEquals("30000", options.get("providerQueueTimeoutMillis"));
                    assertEquals(type.equals("openai-speech") ? "320" : "64", options.get("providerQueueCapacity"));
                    if (type.equals("openai-chat")) {
                        assertEquals("10000", options.get("contentIdleTimeoutMillis"));
                        if (!EXAMPLE_TIMEOUT && mode == Mode.CHAT) {
                            options.put("contentIdleTimeoutMillis", Integer.toString(CHAT_MILLIS));
                        }
                    }
                    if (type.equals("openai-speech")) {
                        assertEquals("20", options.get("pcmChunkMillis"));
                        assertEquals("12000", options.get("contentIdleTimeoutMillis"));
                        if (!EXAMPLE_TIMEOUT && mode == Mode.PCM) {
                            options.put("contentIdleTimeoutMillis", Integer.toString(PCM_MILLIS));
                        }
                        assertNull(options.get("firstSpeechDelimiter"));
                        if (!EXAMPLE_TIMEOUT && (mode == Mode.QUEUE || mode == Mode.RESET)) {
                            options.put("providerQueueTimeoutMillis", Integer.toString(QUEUE_MILLIS));
                        }
                    }
                    options.put("baseUrl", "http://127.0.0.1:" + http.getAddress().getPort() + "/v1");
                    options.put("model", "fixture");
                });
                try (var server = new OminiCatServer(config, new PluginRegistry()).start()) {
                    scenario.run(server);
                }
            } finally {
                release.countDown();
                http.stop(0);
            }
        }
    }

    private static void send(RawWebSocketClient client, int turn) throws Exception {
        sendTurn(client, new byte[640], 320L * turn);
    }

    private static String audio(byte[] bytes, long start) throws Exception {
        return CODEC.encode(new Frame.Audio(ByteBuffer.wrap(bytes), 24000, 1, "speech", start));
    }

    private void transcribe(HttpExchange exchange) throws IOException {
        try (exchange) {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, "application/json", "{\"text\":\"question " + requests.getAndIncrement() + "\"}");
        }
    }

    private void answer(HttpExchange exchange) throws IOException {
        try (exchange) {
            var body = JSON.readTree(exchange.getRequestBody());
            int index = prompts.size();
            prompts.add(body.path("messages").path(1).path("content").asText());
            String text = index == 0 ? "first" : index == 1 ? "x" : "replacement";
            String delta = "data: {\"choices\":[{\"delta\":{\"content\":\"" + text + "\"}}]}\n\n";
            if (mode == Mode.CHAT && index == 0) {
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, 0);
                var output = exchange.getResponseBody();
                for (int i = 0; i < 18; i++) {
                    output.write((i == 0 || i == 3 || i == 6 ? delta : ": alive\n\n").getBytes(UTF_8));
                    output.flush();
                    if (released(CHAT_MILLIS / 5)) return;
                }
                return;
            }
            respond(exchange, "text/event-stream", delta.repeat(index == 1 ? 256 : 1) + "data: [DONE]\n\n");
            if (index == 1) followUp.countDown();
        }
    }

    private static void respond(HttpExchange exchange, String contentType, String value) throws IOException {
        byte[] bytes = value.getBytes(UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private boolean released(long millis) throws IOException {
        try { return release.await(millis, MILLISECONDS); }
        catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IOException(failure);
        }
    }

    private void synthesize(HttpExchange exchange) throws IOException {
        try (exchange) {
            String input = JSON.readTree(exchange.getRequestBody()).path("input").asText();
            speech.add(input);
            // Start the body budget five seconds after the queue wait. The
            // queue limit must win while the peer still sends timely packets.
            boolean slow = EXAMPLE_TIMEOUT && mode == Mode.QUEUE && input.equals("first");
            if (slow && released(5000)) return;
            exchange.getResponseHeaders().set("Content-Type", "audio/pcm");
            exchange.sendResponseHeaders(200, 0);
            var output = exchange.getResponseBody();
            if (input.equals("first") && mode == Mode.PCM) {
                for (int i = 0; i < 3; i++) {
                    if (i > 0 && released(PCM_MILLIS * 3L / 5)) return;
                    output.write(HEAD);
                    output.flush();
                }
                // Continue sending bytes well within the read timeout but
                // never complete another 20 ms packet before the deadline.
                for (int i = 0; i < 10; i++) {
                    output.write(i);
                    output.flush();
                    if (released(PCM_MILLIS / 5)) return;
                }
                released(40_000);
            } else if (input.equals("first")) {
                for (int i = 0; i < (slow ? 5 : 1); i++) {
                    if (i > 0 && released(5500)) return;
                    output.write(HEAD);
                    output.flush();
                }
                if (!released(45_000)) throw new IOException("test did not release HTTP peer");
                output.write(TAIL);
            } else {
                output.write(REPLY);
            }
        }
    }
}
