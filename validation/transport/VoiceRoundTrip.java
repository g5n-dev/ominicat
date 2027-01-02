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
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.StringJoiner;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.BiFunction;

/** Real five-stage voice configuration with local ASR, SSE and PCM fixtures. */
public final class VoiceRoundTrip {
    private static final String END = "{\"type\":\"end\"}";
    private static final String BOUNDARY = "{\"type\":\"turn_end\"}";
    private static final String PREFIX = "{\"type\":\"text\",\"text\":\"turn \"}";
    private static final int BYTES = 640;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final byte[][] pcm;
    private final String[][] inputs;
    private final AtomicLongArray validated;
    private final AtomicInteger asr = new AtomicInteger();
    private final AtomicInteger chat = new AtomicInteger();
    private final boolean delayed;
    private final boolean holdChat;
    private final int holdMillis;
    private final CountDownLatch[] secondRequests;
    private final SynthesisPeer speech;

    private VoiceRoundTrip(int count, int size, int millis, boolean paced, boolean delayed,
                           String scenario) throws Exception {
        this.delayed = delayed;
        holdChat = scenario.endsWith("-chat");
        holdMillis = switch (scenario) {
            case "gap-500-asr", "gap-500-chat" -> 500;
            case "gap-5000-asr", "gap-5000-chat" -> 5000;
            case "gap-0-asr" -> 0;
            default -> -1;
        };
        if (holdMillis >= 0) {
            secondRequests = new CountDownLatch[count / 2];
            for (int i = 0; i < secondRequests.length; i++) secondRequests[i] = new CountDownLatch(1);
        } else secondRequests = null;
        speech = new SynthesisPeer(size, paced, millis, secondRequests);
        validated = new AtomicLongArray(count);
        int packets = switch (scenario) {
            case "mic-100" -> 100;
            case "mic-500" -> 500;
            default -> 25;
        };
        pcm = new byte[count][packets * BYTES];
        inputs = new String[count][packets];
        var codec = new FrameCodec();
        var random = new Random(3496738);
        for (int turn = 0; turn < count; turn++) {
            random.nextBytes(pcm[turn]);
            for (int part = 0; part < packets; part++) {
                long sample = ((long) turn * packets + part) * (BYTES / 2);
                inputs[turn][part] = codec.encode(new Frame.Audio(
                        ByteBuffer.wrap(pcm[turn], part * BYTES, BYTES), 16000, 1, "mic", sample));
            }
        }
    }

    private static RuntimeConfig configuration(Path file, int port, int millis, boolean queued, boolean upstream,
                                                 boolean timed, boolean published,
                                                 boolean wide) throws IOException {
        String url = "http://127.0.0.1:" + port + "/v1";
        String example = Files.readString(file).replace("\nport: 8080\n", "\nport: 0\n")
                .replace("apiKeyEnv: OPENAI_API_KEY", "apiKeyEnv: \"\"\n      baseUrl: " + url)
                .replaceAll("(?m)^      model: .+$", "      model: synthetic");
        if (!published) example = customize(example, millis, queued, upstream, timed);
        // Keep the 500-packet control inside the waiting bound on both builds.
        if (wide) example = example.replaceFirst("providerQueueCapacity: \"64\"", "providerQueueCapacity: \"512\"");
        Path temporary = Files.createTempFile("ominicat-voice-", ".yaml");
        RuntimeConfig config;
        try {
            Files.writeString(temporary, example);
            config = RuntimeConfig.load(temporary);
        } finally { Files.deleteIfExists(temporary); }
        if (!"127.0.0.1".equals(config.host()) || config.port() != 0 || config.tokenEnv() != null
                || !config.stages().stream().map(RuntimeConfig.Stage::type).toList().equals(
                List.of("openai-transcribe", "transcript-gate", "prompt-template", "openai-chat", "openai-speech"))) {
            throw new AssertionError("unexpected voice example");
        }
        if (published && config.queueCapacity() != (millis == 0 ? 128 : 512)) {
            throw new AssertionError("unexpected session capacity");
        }
        for (var stage : config.stages()) {
            var options = stage.options();
            if (stage.type().startsWith("openai-") && (!url.equals(options.get("baseUrl"))
                    || !"".equals(options.get("apiKeyEnv")) || !"synthetic".equals(options.get("model")))) {
                throw new AssertionError("synthetic endpoints required");
            }
            if (published) {
                checkPublished(stage, millis, wide);
                continue;
            }
            if (stage.type().startsWith("openai-")) {
                String expected = stage.type().equals("openai-speech")
                        ? (queued ? "16" : null) : (upstream ? "64" : null);
                if (!java.util.Objects.equals(expected, options.get("providerQueueCapacity"))
                        || !java.util.Objects.equals(timed ? "5000" : null, options.get("providerQueueTimeoutMillis"))) {
                    throw new AssertionError("unexpected provider queue setting");
                }
            }
        }
        return config;
    }

    private static void checkPublished(RuntimeConfig.Stage stage, int millis, boolean wide) {
        if (!stage.type().startsWith("openai-")) return;
        boolean speech = stage.type().equals("openai-speech");
        boolean chat = stage.type().equals("openai-chat");
        boolean stream = millis != 0;
        String queue = speech ? "320" : wide && !chat ? "512" : "64";
        String content = stream && chat ? "10000" : stream && speech ? "12000" : null;
        var options = stage.options();
        if (!"30".equals(options.get("timeoutSeconds")) || !"10000".equals(options.get("bodyIdleTimeoutMillis"))
                || !java.util.Objects.equals(stream ? queue : null, options.get("providerQueueCapacity"))
                || !java.util.Objects.equals(stream ? "30000" : null, options.get("providerQueueTimeoutMillis"))
                || !java.util.Objects.equals(content, options.get("contentIdleTimeoutMillis"))
                || !java.util.Objects.equals(stream && speech ? "20" : null, options.get("pcmChunkMillis"))
                || options.containsKey("firstSpeechDelimiter")) {
            throw new AssertionError("unexpected voice example settings");
        }
    }

    private static String customize(String example, int millis, boolean queued, boolean upstream, boolean timed) {
        if (millis > 0) example = example.replace("voice: alloy", "voice: alloy\n      pcmChunkMillis: \"" + millis + "\"");
        if (queued) example = example.replace("voice: alloy", "voice: alloy\n      providerQueueCapacity: \"16\"");
        if (upstream) {
            example = example.replace("maxAudioBytes:", "providerQueueCapacity: \"64\"\n      maxAudioBytes:")
                    .replace("maxOutputTokens:", "providerQueueCapacity: \"64\"\n      maxOutputTokens:");
        }
        if (timed) example = example.replace("providerQueueCapacity:",
                "providerQueueTimeoutMillis: \"5000\"\n      providerQueueCapacity:");
        return example;
    }

    private static void respond(HttpExchange exchange, String type, String value, int delay) throws IOException {
        if (delay > 0) {
            try { Thread.sleep(delay); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("fixture interrupted", interrupted);
            }
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private int delay(int index, boolean chat) {
        if (secondRequests != null && index % 2 == 1 && holdChat == chat) {
            secondRequests[index / 2].countDown();
            return holdMillis;
        }
        return delayed ? (chat ? 180 : 120) : 0;
    }

    private void transcribe(HttpExchange exchange) throws IOException {
        try (exchange) {
            int index = asr.getAndIncrement();
            byte[] bytes = exchange.getRequestBody().readAllBytes();
            int header = new String(bytes, StandardCharsets.ISO_8859_1).indexOf("RIFF");
            var wav = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            if (header < 0 || wav.getInt(header + 24) != 16000 || wav.getShort(header + 22) != 1
                    || wav.getShort(header + 34) != 16 || wav.getInt(header + 40) != pcm[index].length
                    || !ByteBuffer.wrap(bytes, header + 44, pcm[index].length).equals(ByteBuffer.wrap(pcm[index]))) {
                throw new IOException("unexpected microphone audio");
            }
            validated.set(index, System.nanoTime());
            respond(exchange, "application/json", "{\"text\":\"question " + index + "\"}", delay(index, false));
        }
    }

    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            int index = chat.getAndIncrement();
            var history = new StringJoiner("\n");
            for (int i = Math.max(0, index - 15); i <= index; i++) history.add("user: question " + i);
            String prompt = "Role: assistant\nContext: \nInstruction: Give a concise response to the latest turn.\n"
                    + "Conversation transcript (speaker: text):\n" + history
                    + "\nContinue the conversation after the latest user turn.\n";
            var body = JSON.readTree(exchange.getRequestBody());
            if (!body.path("stream").asBoolean()
                    || !prompt.equals(body.path("messages").path(1).path("content").textValue())) {
                throw new IOException("unexpected prompt history");
            }
            String data = "data: {\"choices\":[{\"delta\":{\"content\":\"turn \"}}]}\n\n"
                    + "data: {\"choices\":[{\"delta\":{\"content\":\"" + index + "\"}}]}\n\ndata: [DONE]\n\n";
            respond(exchange, "text/event-stream", data, delay(index, true));
        }
    }

    private static void expect(RawWebSocketClient peer, String expected) throws IOException {
        var message = peer.read();
        if (message.opcode() != 1 || !expected.equals(message.text())) throw new AssertionError("wrong voice output");
    }

    long validatedAt(int index) { return validated.get(index); }

    void send(RawWebSocketClient peer, int index) throws IOException {
        for (String input : inputs[index]) peer.text(input);
        peer.text(BOUNDARY);
    }

    long receive(RawWebSocketClient peer, int index, boolean overlap) throws Exception {
        expect(peer, PREFIX);
        expect(peer, "{\"type\":\"text\",\"text\":\"" + index + "\"}");
        long first = speech.receive(peer, index, overlap ? () -> {
            send(peer, index + 1);
            return null;
        } : null);
        expect(peer, BOUNDARY);
        return first;
    }

    private long exchange(RawWebSocketClient peer, int sample, boolean pair) throws Exception {
        int index = pair ? sample * 2 : sample;
        send(peer, index);
        long first = receive(peer, index, pair);
        if (!pair) return first;
        receive(peer, index + 1, false);
        // For a pair, measure until the ASR peer has validated the SECOND
        // upload. Neither the first audio nor that upload completes the pair.
        return secondRequests == null ? validated.get(index + 1) : first;
    }

    public static void main(String[] args) throws Exception { run(args, null); }

    static void run(String[] args, BiFunction<VoiceRoundTrip, RawWebSocketClient, TransportTrial.Exchange> timing)
            throws Exception {
        boolean published = args[0].startsWith("example-");
        String scenario = published ? args[0].substring("example-".length()) : args[0];
        boolean buffered = false;
        if (timing != null) {
            if (!published || !args[1].equals("B")) throw new IllegalArgumentException("interactive example required");
            buffered = switch (scenario) {
                case "writes-500" -> false;
                case "buffered-500" -> true;
                default -> throw new IllegalArgumentException(scenario);
            };
            scenario = "mic-500";
        }
        boolean waitTrial = scenario.startsWith("wait-");
        boolean gap = scenario.startsWith("gap-") || waitTrial && !scenario.equals("wait-burst");
        boolean offloadTrial = gap || waitTrial || scenario.equals("upstream-burst");
        boolean pair = gap || scenario.startsWith("pair-");
        boolean queueTrial = pair || offloadTrial || scenario.startsWith("single-");
        int millis = switch (args[1]) {
            case "A" -> !published && queueTrial ? 20 : 0;
            case "B" -> 20;
            default -> throw new IllegalArgumentException(args[1]);
        };
        String workload = queueTrial ? scenario.substring(scenario.indexOf('-') + 1) : scenario;
        boolean queued = offloadTrial || queueTrial && args[1].equals("B");
        boolean upstream = waitTrial || offloadTrial && args[1].equals("B");
        boolean timed = waitTrial && args[1].equals("B");
        if (workload.equals("mic-100") || workload.equals("mic-500")) workload = "burst";
        boolean paced = !workload.equals("burst");
        int size = switch (workload) {
            case "burst", "paced-1s", "0-asr", "500-asr", "500-chat", "5000-asr", "5000-chat" -> 48000;
            case "paced-5s", "delayed-5s" -> 240000;
            default -> throw new IllegalArgumentException(scenario);
        };
        int warmup = paced ? 2 : 48, samples = paced ? 5 : 128;
        int turns = (warmup + samples) * (pair ? 2 : 1);
        var trial = new VoiceRoundTrip(turns, size, millis, paced, workload.equals("delayed-5s"),
                waitTrial ? "gap-" + workload : scenario);
        var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        http.createContext("/v1/audio/transcriptions", trial::transcribe);
        http.createContext("/v1/chat/completions", trial::reply);
        http.createContext("/v1/audio/speech", trial.speech::respond);
        // A held speech response must not occupy the only HTTP server worker.
        var pool = pair ? WorkerThreads.executor("synthetic-voice-", 3) : null;
        if (pair) http.setExecutor(pool);
        http.start();
        try {
            RuntimeConfig config = configuration(Path.of(args[2]), http.getAddress().getPort(),
                    millis, queued, upstream, timed, published, timing != null);
            try (var server = new OminiCatServer(config, new PluginRegistry()).start()) {
                try (var client = new RawWebSocketClient(server.port(), "", buffered)) {
                    if (client.status != 101) throw new AssertionError("upgrade");
                    client.socket.setSoTimeout(10000);
                    client.socket.setReceiveBufferSize(1 << 20);
                    TransportTrial.run(args[0], (trial.speech.frames() + 4) * (pair ? 2 : 1), warmup, samples,
                            timing == null ? index -> trial.exchange(client, index, pair) : timing.apply(trial, client));
                    client.text(END);
                    expect(client, END);
                    if (client.read().closeCode() != 1000) throw new AssertionError("voice close");
                }
                TransportTrial.awaitRelease(server);
                if (trial.asr.get() != turns || trial.chat.get() != trial.asr.get()
                        || trial.speech.requests() != trial.asr.get()) throw new AssertionError("provider counts");
            }
        } finally {
            http.stop(0);
            if (pool != null) pool.close();
        }
    }
}
