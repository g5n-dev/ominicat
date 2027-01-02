package io.ominicat.server;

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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

/** Same text and PCM in both modes. Only the SSE tail or the speech response is paced. */
public final class FirstSpeechTrial {
    private static final String END = "{\"type\":\"end\"}";
    private static final String TURN = "{\"type\":\"turn_end\"}";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int CHUNK = 960;
    private final byte[][] pcm = new byte[4][CHUNK * 4];
    private final FrameCodec codec = new FrameCodec();
    private final AtomicInteger chats = new AtomicInteger();
    private final AtomicInteger voices = new AtomicInteger();
    private final int delay;
    private final int synthesis;
    private final boolean match;
    private final boolean split;

    private FirstSpeechTrial(String scenario, boolean enabled) {
        delay = switch (scenario) {
            case "burst", "miss", "cost" -> 0;
            case "tail-500", "tail-cost" -> 500;
            case "tail-5000" -> 5000;
            default -> throw new IllegalArgumentException(scenario);
        };
        synthesis = scenario.endsWith("cost") ? 120 : 0;
        match = !scenario.equals("miss");
        split = match && enabled;
        var random = new Random(90102);
        for (byte[] bytes : pcm) random.nextBytes(bytes);
    }

    private String prefix(int index) { return "已收到第" + index + "个请求" + (match ? "。" : "，"); }
    private static String tail(int index) { return "进度" + index + "请稍后查看"; }

    private static byte[] event(String text) {
        return ("data: {\"choices\":[{\"delta\":{\"content\":\"" + text + "\"}}]}\n\n")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static void pause(int millis) throws IOException {
        if (millis == 0) return;
        try { Thread.sleep(millis); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    private void chat(HttpExchange exchange) throws IOException {
        try (exchange) {
            int index = chats.getAndIncrement();
            var request = JSON.readTree(exchange.getRequestBody());
            if (!request.path("stream").asBoolean()
                    || !request.path("messages").path(1).path("content").asText().equals("question " + index)) {
                throw new IOException("wrong chat input");
            }
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            var out = exchange.getResponseBody();
            out.write(event(prefix(index)));
            out.flush();
            pause(delay);
            out.write(event(tail(index)));
            out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
        }
    }

    private void speech(HttpExchange exchange) throws IOException {
        try (exchange) {
            int n = voices.getAndIncrement();
            int index = split ? n / 2 : n;
            boolean suffix = split && n % 2 != 0;
            String text = !split ? prefix(index) + tail(index) : suffix ? tail(index) : prefix(index);
            var request = JSON.readTree(exchange.getRequestBody());
            if (!request.path("input").asText().equals(text) || !request.path("response_format").asText().equals("pcm")) {
                throw new IOException("wrong speech input");
            }
            byte[] audio = pcm[index % pcm.length];
            int count = split ? audio.length / 2 : audio.length;
            pause(synthesis);
            exchange.sendResponseHeaders(200, count);
            exchange.getResponseBody().write(audio, suffix ? count : 0, count);
        }
    }

    private long exchange(RawWebSocketClient client, int index) throws Exception {
        client.text(codec.encode(new Frame.Text("question " + index)));
        byte[] audio = pcm[index % pcm.length];
        int offset = 0, texts = 0;
        long first = 0;
        for (int n = 0; n < 7; n++) {
            var message = client.read();
            if (message.opcode() != 1) throw new AssertionError("expected text message");
            if (n == 6) {
                if (texts != 2 || offset != audio.length || !message.text().equals(TURN)) {
                    throw new AssertionError("bad turn boundary");
                }
                continue;
            }
            Frame received = codec.decode(message.text());
            if (received instanceof Frame.Text text) {
                if (offset != (texts == 0 || !split ? 0 : audio.length / 2)
                        || !text.text().equals(texts == 0 ? prefix(index) : tail(index))) {
                    throw new AssertionError("unexpected text or order");
                }
                texts++;
            } else {
                if (!(received instanceof Frame.Audio frame)
                        || texts != (split && offset < audio.length / 2 ? 1 : 2)
                        || !frame.streamId().equals("speech") || frame.sampleRate() != 24000 || frame.channels() != 1
                        || frame.startSample() != ((long)index * audio.length + offset) / 2
                        || !frame.data().equals(ByteBuffer.wrap(audio, offset, CHUNK))) {
                    throw new AssertionError("incorrect PCM, position or order");
                }
                if (offset == 0) first = System.nanoTime();
                offset += CHUNK;
            }
        }
        return first;
    }

    public static void main(String[] args) throws Exception {
        String scenario = args[0];
        if (!List.of("A", "B").contains(args[1])) throw new IllegalArgumentException(args[1]);
        boolean enabled = args[1].equals("B");
        var trial = new FirstSpeechTrial(scenario, enabled);
        boolean slow = trial.delay > 0 || trial.synthesis > 0;
        int warmup = slow ? 2 : 48, samples = slow ? 5 : 128;
        var peer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        peer.createContext("/v1/audio/speech", trial::speech);
        peer.createContext("/v1/chat/completions", trial::chat);
        try (var pool = WorkerThreads.executor("speech-peer-", 2)) {
            peer.setExecutor(pool);
            peer.start();
            try {
                var chat = Map.of("apiKeyEnv", "", "model", "local", "providerQueueCapacity", "16",
                        "baseUrl", "http://127.0.0.1:" + peer.getAddress().getPort() + "/v1",
                        "timeoutSeconds", "15", "bodyIdleTimeoutMillis", "10000");
                var voice = new HashMap<>(chat);
                voice.put("pcmChunkMillis", "20");
                if (enabled) voice.put("firstSpeechDelimiter", "。");
                var config = new RuntimeConfig("127.0.0.1", 0, 64, 1, 1 << 20, 20, null, List.of(
                        new RuntimeConfig.Stage("openai-chat", chat), new RuntimeConfig.Stage("openai-speech", voice)));
                try (var server = new OminiCatServer(config, new PluginRegistry()).start()) {
                    try (var client = new RawWebSocketClient(server.port())) {
                        if (client.status != 101) throw new AssertionError("upgrade");
                        client.socket.setSoTimeout(10000);
                        TransportTrial.run(scenario, 7, warmup, samples, index -> trial.exchange(client, index));
                        client.text(END);
                        if (!client.read().text().equals(END) || client.read().closeCode() != 1000) {
                            throw new AssertionError("end or close");
                        }
                    }
                    TransportTrial.awaitRelease(server);
                    if (trial.chats.get() != warmup + samples
                            || trial.voices.get() != (trial.split ? 2 : 1) * trial.chats.get()) {
                        throw new AssertionError("wrong provider counts");
                    }
                }
            } finally { peer.stop(0); }
        }
    }
}
