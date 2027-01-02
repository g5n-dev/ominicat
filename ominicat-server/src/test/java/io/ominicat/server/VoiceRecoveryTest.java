package io.ominicat.server;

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
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Keep one response open across recovery, with the five stages from each voice example. */
@Timeout(30)
class VoiceRecoveryTest {
    private static final boolean EXAMPLE_TIMEOUT = Boolean.getBoolean("ominicat.testVoiceExampleTimeout");
    private static final int IDLE_MILLIS = EXAMPLE_TIMEOUT ? 10_000 : 500;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final FrameCodec CODEC = new FrameCodec();
    private static final String INTERRUPT = "{\"type\":\"interrupt\"}";
    private static final String BOUNDARY = "{\"type\":\"turn_end\"}";
    private static final String END = "{\"type\":\"end\"}";
    private static final byte[] OLD = samples(320, (byte) 11);
    private static final byte[] NEW = samples(160, (byte) 22);
    private static final byte[] REPLY = samples(240, (byte) 33);

    private static final byte[] HEAD = samples(240, (byte) 44);

    enum Stage { ASR, CHAT, SPEECH }

    static Stream<Path> examples() {
        return Stream.of(Path.of("..", "config", "voice.yaml"),
                Path.of("..", "deploy", "voice-assistant", "runtime.yaml"));
    }

    static Stream<Arguments> stalls() {
        return examples().flatMap(path -> Arrays.stream(Stage.values()).map(stage -> Arguments.of(path, stage)));
    }

    @ParameterizedTest @MethodSource("stalls")
    void interruptStartsCleanOnTheSameSocket(Path path, Stage stalled) throws Exception {
        interrupt(path, stalled, false, false);
    }

    @ParameterizedTest @MethodSource("examples")
    void interruptAfterTheFirstPcmChunkKeepsItsPublishedPosition(Path path) throws Exception {
        interrupt(path, Stage.SPEECH, true, false);
    }

    @ParameterizedTest @MethodSource("examples")
    void queuedInterruptionRetiresTheHeldSpeechBeforeReusingTheSession(Path path) throws Exception {
        interrupt(path, Stage.SPEECH, true, true);
    }

    @ParameterizedTest @MethodSource("examples")
    void queuedSpeechStillHonorsIdleExpiryAndReleasesTheWorker(Path path) throws Exception {
        expire(path, Stage.SPEECH, true, true);
    }

    @ParameterizedTest @MethodSource("examples")
    void nextRecognitionAndChatCanStartWithoutOvertakingTheFirstSpeech(Path path) throws Exception {
        try (var peer = new Peer(Stage.SPEECH, true);
             var server = new OminiCatServer(peer.config(path, false, true), new PluginRegistry()).start();
             var socket = new RawWebSocketClient(server.port())) {
            peer.startHeldTurn(socket);
            sendTurn(socket, NEW, OLD.length / 2);
            assertTrue(peer.nextChat.await(3, SECONDS), "next turn blocked by speech");
            assertEquals(List.of(Stage.ASR, Stage.CHAT, Stage.SPEECH, Stage.ASR, Stage.CHAT),
                    peer.requests.stream().map(Request::stage).toList());
            peer.finishSample = true;
            peer.release.countDown();
            expect(socket, CODEC.encode(new Frame.Audio(ByteBuffer.wrap(new byte[2]), 24000, 1,
                    "speech", HEAD.length / 2)));
            expect(socket, BOUNDARY);
            expect(socket, BOUNDARY);
            verifyReplacement(socket, true, HEAD.length / 2 + 1);
            awaitEmpty(server);
            peer.verifyRequests();
        }
    }

    static Stream<Arguments> upstream() {
        return examples().flatMap(path -> Stream.of(Stage.ASR, Stage.CHAT).map(stage -> Arguments.of(path, stage)));
    }

    @ParameterizedTest @MethodSource("upstream")
    void previousSpeechCanFinishDuringTheNextProviderCall(Path path, Stage stage) throws Exception {
        try (var peer = new Peer(Stage.SPEECH, true)) {
            peer.holdNext = stage;
            try (var server = new OminiCatServer(peer.config(path, false, true), new PluginRegistry()).start();
                 var socket = new RawWebSocketClient(server.port())) {
                peer.startHeldTurn(socket);
                sendTurn(socket, NEW, OLD.length / 2);
                assertTrue(peer.blocked.await(3, SECONDS));
                // Return the last byte of the previous sample. The next HTTP
                // request must still be held when the entire first turn drains.
                peer.finishSample = true;
                peer.release.countDown();
                socket.socket.setSoTimeout(2500);
                try {
                    expect(socket, CODEC.encode(new Frame.Audio(ByteBuffer.wrap(new byte[2]),
                            24000, 1, "speech", HEAD.length / 2)));
                    expect(socket, BOUNDARY);
                    expect(socket, BOUNDARY);
                    assertEquals(1, peer.proceed.getCount());
                } finally { peer.proceed.countDown(); }
                verifyReplacement(socket, true, HEAD.length / 2 + 1);
                awaitEmpty(server);
                peer.verifyRequests();
            }
        }
    }

    @ParameterizedTest @MethodSource("upstream")
    void queuedProviderCancellationAllowsTheNextTurnBeforeHttpEof(Path path, Stage stage) throws Exception {
        interrupt(path, stage, false, true);
    }

    @ParameterizedTest @MethodSource("upstream")
    void queuedProviderIdleExpiryStillReleasesTheOnlySlot(Path path, Stage stage) throws Exception {
        expire(path, stage, false, true);
    }

    @ParameterizedTest @MethodSource("examples")
    void interruptAfterEarlySpeechRetiresTheSseRequestAndKeepsTheSampleCursor(Path path) throws Exception {
        try (var peer = new Peer(Stage.CHAT, true)) {
            peer.firstPhrase = true;
            try (var server = new OminiCatServer(peer.config(path, false, true), new PluginRegistry()).start();
                 var socket = new RawWebSocketClient(server.port())) {
                socket.socket.setSoTimeout(2800);
                peer.startHeldTurn(socket);
                assertEquals(1, peer.finished.getCount());
                socket.text(INTERRUPT);
                sendTurn(socket, NEW, OLD.length / 2);
                expect(socket, INTERRUPT);
                verifyReplacement(socket, true, REPLY.length / 2);
                awaitEmpty(server);
                peer.verifyRequests();
            }
        }
    }

    @ParameterizedTest @MethodSource("examples")
    void chatExpiryAfterACompletedPrefixSendsNoBoundaryAndReleasesTheSlot(Path path) throws Exception {
        try (var peer = new Peer(Stage.CHAT, true)) {
            peer.firstPhrase = true;
            try (var server = new OminiCatServer(peer.config(path, true, true), new PluginRegistry()).start()) {
                try (var first = new RawWebSocketClient(server.port())) {
                    first.socket.setSoTimeout(IDLE_MILLIS + 3000);
                    peer.startHeldTurn(first);
                    assertEquals(1011, first.read().closeCode());
                }
                awaitEmpty(server);
                try (var second = new RawWebSocketClient(server.port())) {
                    sendTurn(second, NEW, 0);
                    verifyReplacement(second, true, 0);
                }
                awaitEmpty(server);
                TimeoutMetrics.assertTotals(server, 1);
                peer.verifyRequests();
            }
        }
    }

    private static void interrupt(Path path, Stage stalled, boolean chunks, boolean queued) throws Exception {
        try (var peer = new Peer(stalled, chunks);
             var server = new OminiCatServer(peer.config(path, false, queued), new PluginRegistry()).start();
             var socket = new RawWebSocketClient(server.port())) {
            peer.startHeldTurn(socket);
            socket.text(INTERRUPT);
            sendTurn(socket, NEW, OLD.length / 2);
            expect(socket, INTERRUPT);
            verifyReplacement(socket, chunks, HEAD.length / 2);
            awaitEmpty(server);
            peer.verifyRequests();
        }
    }

    @ParameterizedTest @MethodSource("stalls")
    void idleExpiryReleasesTheOnlySlotForANewSessionWithoutPeerEof(Path path, Stage stalled) throws Exception {
        expire(path, stalled, false, false);
    }

    @ParameterizedTest @MethodSource("examples")
    void expiryAfterTheFirstPcmChunkStartsANewTrackOnReconnect(Path path) throws Exception {
        expire(path, Stage.SPEECH, true, false);
    }

    @ParameterizedTest @MethodSource("examples")
    void queuedBoundaryCannotWaitForTheWholeSpeechBodyTimeout(Path path) throws Exception {
        try (var peer = new Peer(Stage.SPEECH, true);
             var server = new OminiCatServer(peer.config(path, false, true, 650), new PluginRegistry()).start()) {
            try (var first = new RawWebSocketClient(server.port())) {
                first.socket.setSoTimeout(3500);
                long sent = System.nanoTime();
                // Chat and transcription each forward a boundary. The second
                // waits in the speech queue while the first streams PCM.
                peer.startHeldTurn(first);
                var close = first.read();
                assertEquals(8, close.opcode());
                assertEquals(1011, close.closeCode());
                assertTrue(System.nanoTime() - sent >= java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(650));
            }
            awaitEmpty(server);
            try (var second = new RawWebSocketClient(server.port())) {
                sendTurn(second, NEW, 0);
                verifyReplacement(second, true, 0);
            }
            awaitEmpty(server);
            TimeoutMetrics.assertTotals(server, 1);
            peer.verifyRequests();
        }
    }

    private static void expire(Path path, Stage stalled, boolean chunks, boolean queued) throws Exception {
        try (var peer = new Peer(stalled, chunks);
             var server = new OminiCatServer(peer.config(path, true, queued), new PluginRegistry()).start()) {
            try (var first = new RawWebSocketClient(server.port())) {
                first.socket.setSoTimeout(IDLE_MILLIS + 3000);
                long sent = System.nanoTime();
                peer.startHeldTurn(first);
                var close = first.read();
                assertEquals(8, close.opcode());
                assertEquals(1011, close.closeCode());
                long elapsed = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - sent);
                assertTrue(elapsed >= IDLE_MILLIS, "socket closed before the idle budget");
                if (EXAMPLE_TIMEOUT) {
                    System.out.printf("%s %s chunks=%s turn submission to close: %d ms%n", path, stalled, chunks, elapsed);
                }
            }
            awaitEmpty(server);
            try (var second = new RawWebSocketClient(server.port())) {
                sendTurn(second, NEW, 0);
                verifyReplacement(second, chunks, 0);
            }
            awaitEmpty(server);
            // A provider stalled. No WebSocket timer fired on either connection.
            TimeoutMetrics.assertTotals(server, 1);
            peer.verifyRequests();
        }
    }

    private static byte[] samples(int count, byte value) {
        var bytes = new byte[count * 2];
        Arrays.fill(bytes, value);
        return bytes;
    }

    private static void sendTurn(RawWebSocketClient socket, byte[] pcm, long offset) throws Exception {
        assertEquals(101, socket.status);
        socket.text(CODEC.encode(new Frame.Audio(ByteBuffer.wrap(pcm), 16000, 1, "mic", offset)));
        socket.text(BOUNDARY);
    }

    private static void expect(RawWebSocketClient socket, String json) throws IOException {
        var message = socket.read();
        assertEquals(1, message.opcode());
        assertEquals(json, message.text());
    }

    private static void verifyReplacement(RawWebSocketClient socket, boolean chunks, long start) throws Exception {
        expect(socket, CODEC.encode(new Frame.Text("new reply")));
        expect(socket, CODEC.encode(chunks
                ? new Frame.Audio(ByteBuffer.wrap(REPLY), 24000, 1, "speech", start)
                : new Frame.Audio(ByteBuffer.wrap(REPLY), 24000, 1)));
        expect(socket, BOUNDARY); // Chat completion.
        expect(socket, BOUNDARY); // Upstream boundary with an empty speech buffer.
        socket.text(END);
        expect(socket, END);
        assertEquals(1000, socket.read().closeCode());
    }

    private static void awaitEmpty(OminiCatServer server) throws InterruptedException {
        long start = System.nanoTime();
        var empty = new OminiCatServer.Resources(0, 0, 0, 0, 0);
        while (!server.resources().equals(empty) && System.nanoTime() - start < SECONDS.toNanos(3)) Thread.sleep(5);
        assertEquals(empty, server.resources());
    }

    private record Request(Stage stage, int turn, byte[] body) { }

    private static final class Peer implements AutoCloseable {
        private final HttpServer http;
        private final WorkerThreads.TaskExecutor executor = WorkerThreads.executor("voice-recovery-", 4);
        private final CountDownLatch held = new CountDownLatch(1);
        private volatile Stage holdNext;
        private final CountDownLatch blocked = new CountDownLatch(1);
        private final CountDownLatch proceed = new CountDownLatch(1);
        private final CountDownLatch nextChat = new CountDownLatch(1);
        private boolean firstPhrase;
        private volatile boolean finishSample;
        private final CountDownLatch release = new CountDownLatch(1);
        private final CountDownLatch finished = new CountDownLatch(1);
        private final ConcurrentLinkedQueue<Request> requests = new ConcurrentLinkedQueue<>();
        private final AtomicInteger turn = new AtomicInteger();
        private final Stage stalled;
        private final boolean chunks;

        Peer(Stage stalled, boolean chunks) throws IOException {
            this.stalled = stalled;
            this.chunks = chunks;
            http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
            http.setExecutor(executor);
            http.createContext("/v1/audio/transcriptions", exchange -> serve(exchange, Stage.ASR));
            http.createContext("/v1/chat/completions", exchange -> serve(exchange, Stage.CHAT));
            http.createContext("/v1/audio/speech", exchange -> serve(exchange, Stage.SPEECH));
            http.start();
        }

        RuntimeConfig config(Path path, boolean expire, boolean queued) throws IOException {
            return config(path, expire, queued, 0);
        }

        RuntimeConfig config(Path path, boolean expire, boolean queued, int speechWait) throws IOException {
            var example = RuntimeConfig.load(path);
            assertEquals(120, example.idleTimeoutSeconds());
            assertEquals(10, example.initializationTimeoutSeconds());
            assertEquals(10, example.resetTimeoutSeconds());
            assertEquals(10, example.writeTimeoutSeconds());
            assertEquals(90, example.drainTimeoutSeconds());
            return VoiceFixtures.loopback(example, 1, (type, options) -> {
                assertEquals("10000", options.get("bodyIdleTimeoutMillis"));
                assertEquals("30", options.get("timeoutSeconds"));
                options.put("baseUrl", "http://127.0.0.1:" + http.getAddress().getPort() + "/v1");
                options.put("model", "local-fixture");
                if (queued && (type.equals("openai-transcribe") || type.equals("openai-chat"))) {
                    options.put("providerQueueCapacity", "64");
                }
                if (type.equals("openai-speech")) {
                    if (chunks) options.put("pcmChunkMillis", "10");
                    if (queued) options.put("providerQueueCapacity", "16");
                    if (firstPhrase) options.put("firstSpeechDelimiter", "。");
                    if (speechWait > 0) options.put("providerQueueTimeoutMillis", Integer.toString(speechWait));
                }
                if (expire && !EXAMPLE_TIMEOUT) options.put("bodyIdleTimeoutMillis", Integer.toString(IDLE_MILLIS));
            });
        }

        void startHeldTurn(RawWebSocketClient socket) throws Exception {
            sendTurn(socket, OLD, 0);
            assertTrue(held.await(4, SECONDS));
            if (stalled != Stage.ASR) expect(socket, CODEC.encode(new Frame.Text(firstPhrase ? "old reply。pending" : "old reply")));
            if (chunks) expect(socket, CODEC.encode(new Frame.Audio(ByteBuffer.wrap(firstPhrase ? REPLY : HEAD),
                    24000, 1, "speech", 0)));
        }

        private void serve(HttpExchange exchange, Stage stage) throws IOException {
            try (exchange) {
                int n = stage == Stage.ASR ? turn.incrementAndGet() : turn.get();
                requests.add(new Request(stage, n, exchange.getRequestBody().readAllBytes()));
                if (n == 2 && stage == holdNext) {
                    blocked.countDown();
                    try {
                        if (!proceed.await(12, SECONDS)) throw new IOException("fixture never released");
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        throw new IOException("fixture interrupted", stopped);
                    }
                }
                if (n == 2 && stage == Stage.CHAT) nextChat.countDown();
                boolean hold = n == 1 && stage == stalled;
                String tag = n == 1 ? "old" : "new";
                String delta = "data: {\"choices\":[{\"delta\":{\"content\":\"" + tag
                        + (firstPhrase && n == 1 ? " reply。pending" : " reply") + "\"}}]}\n\n";
                byte[] response = switch (stage) {
                    case ASR -> (hold ? "{\"text\":" : "{\"text\":\"" + tag + " question\"}").getBytes(StandardCharsets.UTF_8);
                    case CHAT -> (hold ? delta : delta + "data: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
                    case SPEECH -> {
                        if (!hold) yield REPLY;
                        // Leave one byte of the next sample in the interrupted response.
                        yield chunks ? Arrays.copyOf(HEAD, HEAD.length + 1) : new byte[]{9, 9};
                    }
                };
                exchange.sendResponseHeaders(200, hold ? 0 : response.length);
                var out = exchange.getResponseBody();
                out.write(response);
                out.flush();
                if (hold) {
                    held.countDown();
                    try {
                        if (release.await(24, SECONDS) && finishSample) out.write(0);
                    }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    finally { finished.countDown(); }
                }
            }
        }

        void verifyRequests() throws IOException {
            if (!finishSample) assertEquals(1, finished.getCount(), "old peer reached EOF before recovery");
            var actual = List.copyOf(requests);
            var expected = new ArrayList<>(List.of(Stage.values()).subList(0, stalled.ordinal() + 1));
            if (firstPhrase) expected.add(Stage.SPEECH);
            expected.addAll(List.of(Stage.values()));
            assertEquals(expected, actual.stream().map(Request::stage).toList());
            for (var request : actual) {
                boolean old = request.turn() == 1;
                var bytes = request.body();
                switch (request.stage()) {
                    case ASR -> {
                        int header = new String(bytes, StandardCharsets.ISO_8859_1).indexOf("RIFF");
                        assertTrue(header >= 0);
                        int length = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(header + 40);
                        byte[] pcm = old ? OLD : NEW;
                        assertEquals(pcm.length, length);
                        assertArrayEquals(pcm, Arrays.copyOfRange(bytes, header + 44, header + 44 + length));
                    }
                    case CHAT -> {
                        String prompt = JSON.readTree(bytes).path("messages").path(1).path("content").asText();
                        assertTrue(prompt.contains(old ? "old question" : "new question"));
                        if (!old) assertEquals(finishSample, prompt.contains("old question"));
                    }
                    case SPEECH -> {
                        String previous = firstPhrase ? "old reply。" : "old reply";
                        assertEquals(old ? previous : "new reply", JSON.readTree(bytes).path("input").asText());
                    }
                }
            }
        }

        @Override public void close() {
            proceed.countDown();
            release.countDown();
            http.stop(0);
            executor.close();
        }
    }
}
