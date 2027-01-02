package io.ominicat.server;

import io.ominicat.conversation.ConversationMetrics;
import io.ominicat.conversation.EvaluationFrame;
import io.ominicat.conversation.Evidence;
import io.ominicat.conversation.RuleResult;
import io.ominicat.core.Frame;
import io.ominicat.core.spi.PluginRegistry;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/** Exercise packaged offline stage lists. Only the port changes, to use a private loopback listener. */
public final class ConfiguredRoundTrip {
    private static final int WINDOW = 256;
    private static final String BOUNDARY = "{\"type\":\"turn_end\"}";
    private static final String CUT = "{\"type\":\"interrupt\"}";
    private static final String STARTED = "{\"type\":\"speech_started\"}";
    private static final String STOPPED = "{\"type\":\"speech_stopped\"}";
    private static final String END = "{\"type\":\"end\"}";
    private final FrameCodec codec = new FrameCodec();

    public static void main(String[] args) throws Exception {
        boolean longer = args.length == 2 && args[1].equals("long");
        if (!longer && args.length != 1) throw new IllegalArgumentException("expected scenario [long]");
        new ConfiguredRoundTrip().run(args[0], args[0], longer ? 4096 : 512, longer ? 8192 : 1024,
                false, UnaryOperator.identity());
    }

    void run(String scenario, String label, int warmup, int samples, boolean waitForTranscript,
             UnaryOperator<TransportTrial.Exchange> instrument) throws Exception {
        String name = switch (scenario) {
            case "text" -> "demo";
            case "quiet", "voice", "interrupt", "image" -> "studio";
            case "conversation", "conversation-extra" -> "conversation";
            default -> throw new IllegalArgumentException("unknown scenario");
        };
        RuntimeConfig source = RuntimeConfig.load(Path.of("config", name + ".yaml"));
        if (!source.host().equals("127.0.0.1") || source.tokenEnv() != null) throw new IllegalArgumentException();
        RuntimeConfig config = new RuntimeConfig(source.host(), 0, source.queueCapacity(), source.maxSessions(),
                source.maxFrameBytes(), source.idleTimeoutSeconds(), null, source.stages(), source.maxConnections());
        boolean evaluation = name.equals("conversation");
        boolean extended = scenario.equals("conversation-extra");
        boolean cut = scenario.equals("interrupt");
        boolean active = cut || scenario.equals("voice");
        int count = warmup + samples;
        String[] inputs = new String[count];
        String[] requests = extended ? new String[count] : inputs;
        String[] reports = evaluation ? new String[count] : null;
        for (int i = 0; i < count; i++) {
            inputs[i] = switch (scenario) {
                case "text" -> codec.encode(new Frame.Text("Order " + i + " 已收到。"));
                case "image" -> i < 32 ? image(i) : inputs[i % 32];
                case "conversation", "conversation-extra" -> codec.encode(transcript(WINDOW + i));
                default -> pcm(i, active);
            };
            // Prepare the extension outside the timed exchange. Echoes must
            // still match the original transcript and the same evaluation.
            if (extended) {
                requests[i] = inputs[i].substring(0, inputs[i].length() - 1) + ",\"extra\":null}";
            }
            if (evaluation) reports[i] = report(i + 1);
        }
        try (var server = new OminiCatServer(config, new PluginRegistry()).start()) {
            try (var peer = new RawWebSocketClient(server.port())) {
                if (peer.status != 101) throw new IllegalStateException("upgrade failed");
                peer.socket.setReceiveBufferSize(262144);
                peer.socket.setSoTimeout(10_000);
                if (evaluation || cut) {
                    for (int i = 0; i < WINDOW; i++) echo(peer, codec.encode(transcript(i)));
                }
                if (active) {
                    String initial = pcm(-1, true);
                    peer.text(initial);
                    expect(peer, STARTED);
                    expect(peer, initial);
                }
                TransportTrial.Exchange exchange = i -> {
                    if (cut) peer.text(CUT);
                    peer.text(requests[i]);
                    if (evaluation && !waitForTranscript) peer.text(BOUNDARY);
                    expect(peer, cut ? CUT : inputs[i]);
                    long first = System.nanoTime();
                    if (evaluation) {
                        if (waitForTranscript) peer.text(BOUNDARY);
                        expect(peer, reports[i]);
                        expect(peer, BOUNDARY);
                    } else if (cut) {
                        expect(peer, STARTED);
                        expect(peer, inputs[i]);
                    }
                    return first;
                };
                TransportTrial.run(label, evaluation || cut ? 3 : 1, warmup, samples, instrument.apply(exchange));
                peer.text(END);
                if (active) expect(peer, STOPPED);
                if (evaluation) expect(peer, reports[count - 1]);
                expect(peer, END);
                var close = peer.read();
                if (close.opcode() != 8 || close.closeCode() != 1000) throw new IllegalStateException("drain failed");
            }
            TransportTrial.awaitRelease(server);
        }
    }

    private static void echo(RawWebSocketClient peer, String request) throws Exception {
        peer.text(request);
        expect(peer, request);
    }

    private static void expect(RawWebSocketClient peer, String expected) throws Exception {
        var message = peer.read();
        if (message.opcode() != 1 || !message.text().equals(expected)) {
            throw new IllegalStateException("unexpected response, opcode " + message.opcode());
        }
    }

    private String pcm(int i, boolean active) throws Exception {
        byte[] bytes = new byte[640];
        if (active) Arrays.fill(bytes, (byte) 0x40);
        return codec.encode(new Frame.Audio(ByteBuffer.wrap(bytes), 16_000, 1, "mic", (i + 1) * 320L));
    }

    private String image(int i) throws Exception {
        byte[] bytes = new byte[65_536];
        for (int j = 0; j < bytes.length; j++) bytes[j] = (byte) (i + 31 * j);
        return codec.encode(new Frame.Image(ByteBuffer.wrap(bytes), "image/png"));
    }

    private static Frame.Transcript transcript(int i) {
        String speaker = i % 2 == 0 ? "agent" : "caller";
        String text = i % 2 != 0 ? "Is the delivery guaranteed?" : i % 4 == 0
                ? "Hello. Your pickup window is confirmed for order " + i
                : "Thank you for calling about order " + i;
        return new Frame.Transcript(text, speaker, 10L * i, 10L * i + 8, true, 1, "seg-" + i, 0, speaker);
    }

    private String report(int evicted) throws Exception {
        var results = new ArrayList<RuleResult>();
        for (int rule = 0; rule < 2; rule++) {
            String phrase = rule == 0 ? "hello" : "thank you";
            var evidence = new ArrayList<Evidence>();
            int first = evicted + Math.floorMod(2 * rule - evicted, 4);
            for (int j = 0; j < 8; j++) {
                var turn = transcript(first + j * 4);
                evidence.add(new Evidence("agent", turn.startMillis(), turn.endMillis(),
                        turn.text(), turn.segmentId(), "agent"));
            }
            results.add(new RuleResult("required-phrase-" + (rule + 1), RuleResult.Status.PASS, 1.0,
                    "Required phrase was found in retained turns: " + phrase, evidence));
        }
        results.add(new RuleResult("prohibited-phrase-1", RuleResult.Status.PASS, 1.0,
                "Prohibited phrase was not found in retained turns: guaranteed", List.of()));
        var metrics = new ConversationMetrics(WINDOW * 10L - 2, WINDOW * 8L, WINDOW * 2L - 2,
                Map.of("agent", WINDOW * 4L, "caller", WINDOW * 4L));
        return codec.encode(new EvaluationFrame("example-v1", "agent", 1.0, results, metrics, WINDOW, evicted));
    }
}
