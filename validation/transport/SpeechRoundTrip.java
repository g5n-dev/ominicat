package io.ominicat.server;

import com.sun.net.httpserver.HttpServer;
import io.ominicat.core.Frame;
import io.ominicat.core.spi.PluginRegistry;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;

/** One local WebSocket caller, the configured speech stage and a deterministic loopback PCM source. */
public final class SpeechRoundTrip {
    private static final String TURN_END = "{\"type\":\"turn_end\"}";
    private static final String END = "{\"type\":\"end\"}";
    private final FrameCodec codec = new FrameCodec();

    private long exchange(SynthesisPeer speech, RawWebSocketClient client, int index) throws Exception {
        String text = codec.encode(new Frame.Text("turn " + index));
        client.text(text);
        client.text(TURN_END);
        if (!client.read().text().equals(text)) throw new AssertionError("text echo");
        return speech.receive(client, index);
    }

    public static void main(String[] args) throws Exception {
        String scenario = args[0];
        int millis = switch (args[1]) {
            case "A" -> 0;
            case "B" -> 20;
            case "C" -> 200;
            default -> throw new IllegalArgumentException(args[1]);
        };
        boolean paced = scenario.startsWith("paced-");
        int size = switch (scenario) {
            case "short" -> 640;
            case "one-second", "paced-1s" -> 48000;
            case "three-seconds", "paced-3s" -> 144000;
            case "paced-5s" -> 240000;
            default -> throw new IllegalArgumentException(scenario);
        };
        int warmup = paced ? 2 : 64, samples = paced ? 5 : 128;
        var trial = new SpeechRoundTrip();
        var speech = new SynthesisPeer(size, paced, millis);
        HttpServer peer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        peer.createContext("/v1/audio/speech", speech::respond);
        peer.start();
        try {
            var stage = new RuntimeConfig.Stage("openai-speech", Map.of(
                    "baseUrl", "http://127.0.0.1:" + peer.getAddress().getPort() + "/v1",
                    "apiKeyEnv", "", "model", "synthetic", "pcmChunkMillis", Integer.toString(millis),
                    "timeoutSeconds", "10", "bodyIdleTimeoutMillis", "2000"));
            var config = new RuntimeConfig("127.0.0.1", 0, 8, 1, 1 << 20, 15, null, List.of(stage));
            try (var server = new OminiCatServer(config, new PluginRegistry()).start()) {
                try (var client = new RawWebSocketClient(server.port())) {
                    if (client.status != 101) throw new AssertionError("upgrade");
                    client.socket.setSoTimeout(8000);
                    client.socket.setReceiveBufferSize(1 << 20);
                    TransportTrial.run(scenario, speech.frames() + 2, warmup, samples,
                            index -> trial.exchange(speech, client, index));
                    client.text(END);
                    if (!client.read().text().equals(END) || client.read().closeCode() != 1000) {
                        throw new AssertionError("end or close");
                    }
                }
                TransportTrial.awaitRelease(server);
                if (speech.requests() != warmup + samples) throw new AssertionError("request count");
            }
        } finally { peer.stop(0); }
    }
}
