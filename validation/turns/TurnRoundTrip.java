package io.ominicat.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.management.ThreadMXBean;
import io.ominicat.conversation.ConversationMetrics;
import io.ominicat.conversation.EvaluationFrame;
import io.ominicat.conversation.Evidence;
import io.ominicat.conversation.RuleResult;
import io.ominicat.core.Frame;
import io.ominicat.core.spi.PluginRegistry;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Real loopback upgrades, moving transcript window and a complete report at each boundary. */
public final class TurnRoundTrip {
    private static final String BOUNDARY = "{\"type\":\"turn_end\"}";
    private static final String END = "{\"type\":\"end\"}";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> PROHIBITED = List.of("guaranteed", "gift card", "instant refund", "cash bonus",
            "premium upgrade", "automatic renewal", "processing fee", "final sale",
            "cash advance", "no receipt needed", "unlimited returns", "permanent credit",
            "absolutely free", "exclusive reward", "immediate transfer", "mandatory survey",
            "fixed discount", "lifetime warranty", "credit card number", "debit card number",
            "personal identification", "private contact", "full address", "date of birth",
            "registration fee", "one time fee", "restocking fee", "termination fee",
            "no conditions", "lowest price", "tax exemption", "no questions asked",
            "share your account", "send the code", "sign immediately", "confirm your password",
            "initial deposit", "surcharge applies", "cash payment only", "offer expires",
            "wire payment", "priority access", "free shipping", "express shipping",
            "trial expires", "opt out service", "promotional offer", "reward points",
            "privacy waiver", "unconditional refund", "no exceptions", "full compensation",
            "dividend payment", "service upgrade", "limited availability", "rush delivery",
            "annual plan", "premium plan", "expedited handling", "price protection",
            "return shipping", "service cancellation", "billing adjustment", "price adjustment",
            "final notice", "rewards club", "payment in advance", "same day delivery");
    private final FrameCodec codec = new FrameCodec();
    private final int capacity;
    private final int prohibited;

    private TurnRoundTrip(int capacity, int prohibited) {
        if (capacity < 32 || capacity > 10000 || capacity % 4 != 0 || prohibited < 1 || prohibited > PROHIBITED.size()) {
            throw new IllegalArgumentException("invalid fixture");
        }
        this.capacity = capacity;
        this.prohibited = prohibited;
    }

    public static void main(String[] args) throws Exception {
        new TurnRoundTrip(Integer.parseInt(args[0]), Integer.parseInt(args[1])).exercise();
    }

    private void exercise() throws Exception {
        var stage = new RuntimeConfig.Stage("conversation-evaluator", Map.of("speaker", "agent",
                "requiredPhrases", "order", "prohibitedPhrases", String.join(",", PROHIBITED.subList(0, prohibited)),
                "minimumQuestionRatio", "0.5", "maxTurns", String.valueOf(capacity), "evaluateOnTurnEnd", "true"));
        var config = new RuntimeConfig("127.0.0.1", 0, 64, 1, 65536, 30, null, List.of(stage));
        var bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        var allocation = ThreadMXBean.class.getMethod("getTotalThreadAllocatedBytes");
        if ((long) allocation.invoke(bean) < 0) throw new IllegalStateException("allocation counter unavailable");
        try (var server = new OminiCatServer(config, new PluginRegistry()).start()) {
            long[] latency = new long[160];
            int warmup = 48;
            long bytes;
            long first, second;
            try (var peer = new RawWebSocketClient(server.port())) {
                if (peer.status != 101) throw new IllegalStateException("upgrade failed");
                // The adversarial client otherwise requests a tiny buffer for slow-reader tests.
                peer.socket.setReceiveBufferSize(65536);
                peer.socket.setSoTimeout(15_000);
                for (int i = 0; i < capacity; i++) {
                    String wire = codec.encode(turn(i));
                    peer.text(wire);
                    expect(peer.read(), wire);
                }
                first = exchange(peer, 0);
                second = exchange(peer, 1);
                for (int i = 2; i < warmup; i++) exchange(peer, i);
                long before = (long) allocation.invoke(bean);
                for (int i = 0; i < latency.length; i++) latency[i] = exchange(peer, warmup + i);
                bytes = (long) allocation.invoke(bean) - before;
                peer.text(END);
                check(peer.read(), warmup + latency.length);
                expect(peer.read(), END);
                var close = peer.read();
                if (close.opcode() != 8 || close.closeCode() != 1000) throw new IllegalStateException("drain failed");
            }
            long start = System.nanoTime();
            var empty = new OminiCatServer.Resources(0, 0, 0, 0, 0);
            while (!server.resources().equals(empty)) {
                if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(3)) throw new IllegalStateException("session leak");
                Thread.sleep(1);
            }
            Arrays.sort(latency);
            if (bytes <= 0 || latency[0] <= 0) throw new IllegalStateException("invalid sample");
            System.out.println(JSON.writeValueAsString(Map.of("capacity", capacity, "prohibited", prohibited,
                    "warmup", warmup, "firstNs", first, "secondNs", second,
                    "latencyNs", latency, "allocatedBytes", bytes)));
        }
    }

    private long exchange(RawWebSocketClient peer, int i) throws Exception {
        String input = codec.encode(turn(capacity + i));
        long start = System.nanoTime();
        peer.text(input);
        peer.text(BOUNDARY);
        var echo = peer.read();
        var report = peer.read();
        var boundary = peer.read();
        long elapsed = System.nanoTime() - start;
        expect(echo, input);
        check(report, i + 1);
        expect(boundary, BOUNDARY);
        return elapsed;
    }

    private static Frame.Transcript turn(int i) {
        String speaker = i % 2 == 0 ? "agent" : "caller";
        String text = i % 2 != 0 ? "The previous note mentioned a guaranteed refund. Is that correct?"
                : "I can check the current order and confirm the scheduled pickup window for item " + i
                + (i % 4 == 0 ? ". Would tomorrow morning be convenient for you?" : ". I will send an update this afternoon.");
        return new Frame.Transcript(text, speaker, i * 10L, i * 10L + 8, true, 1, "s-" + i, 0, speaker);
    }

    private static void expect(RawWebSocketClient.Message message, String expected) {
        if (message.opcode() != 1 || !message.text().equals(expected)) throw new IllegalStateException("unexpected frame");
    }

    private void check(RawWebSocketClient.Message message, int evicted) throws Exception {
        var root = JSON.readTree(message.text());
        if (message.opcode() != 1 || !root.path("type").asText().equals("EvaluationFrame")) {
            throw new IllegalStateException("missing evaluation");
        }
        var actual = JSON.treeToValue(root.get("data"), EvaluationFrame.class);
        var results = new ArrayList<RuleResult>();
        results.add(new RuleResult("required-phrase-1", RuleResult.Status.PASS, 1.0,
                "Required phrase was found in retained turns: order", evidence(evicted, 2)));
        for (int i = 0; i < prohibited; i++) {
            results.add(new RuleResult("prohibited-phrase-" + (i + 1), RuleResult.Status.PASS, 1.0,
                    "Prohibited phrase was not found in retained turns: " + PROHIBITED.get(i), List.of()));
        }
        results.add(new RuleResult("minimum-question-ratio", RuleResult.Status.PASS, 1.0,
                "Question-mark turn ratio 0.5; minimum 0.5", evidence(evicted, 4)));
        var metrics = new ConversationMetrics(capacity * 10L - 2, capacity * 8L, capacity * 2L - 2,
                Map.of("agent", capacity * 4L, "caller", capacity * 4L));
        if (!actual.equals(new EvaluationFrame("agent", 1.0, results, metrics, capacity, evicted))) {
            throw new IllegalStateException("report mismatch after " + evicted + " evictions");
        }
    }

    private static List<Evidence> evidence(int evicted, int step) {
        int first = (evicted + step - 1) / step * step;
        List<Evidence> result = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            var source = turn(first + i * step);
            int position = step == 2 ? source.text().indexOf("order") : source.text().indexOf('?');
            int from = Math.max(0, position - 60);
            String excerpt = (from == 0 ? "" : "…") + source.text().substring(from);
            result.add(new Evidence("agent", source.startMillis(), source.endMillis(), excerpt, source.segmentId(), "agent"));
        }
        return result;
    }
}
