package io.ominicat.server;

import io.ominicat.conversation.ConversationMetrics;
import io.ominicat.conversation.EvaluationFrame;
import io.ominicat.conversation.Evidence;
import io.ominicat.conversation.RuleResult;
import io.ominicat.core.Frame;
import io.ominicat.core.spi.PluginRegistry;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Compare repeated boundaries on one real window with shared, distinct or absent evidence. */
public final class ReportRoundTrip {
    private static final String PREFIX = "订单配送信息核对地址，物流签收时间，门店电话，快递编号，商品规格，费用明细，售后回访记录";
    private static final String BOUNDARY = "{\"type\":\"turn_end\"}";
    private static final String END = "{\"type\":\"end\"}";

    private ReportRoundTrip() { }

    private static List<String> phrases(String scenario) {
        var words = List.of("订单", "配送", "地址", "物流", "签收", "门店", "商品", "售后");
        if ("three".equals(scenario)) return words.subList(0, 3);
        if ("eight".equals(scenario)) return words;
        var values = new LinkedHashSet<String>();
        switch (scenario) {
            case "overlap" -> {
                for (int size = 2; size <= 3; size++) {
                    for (int i = 0; i + size <= PREFIX.length(); i++) values.add(PREFIX.substring(i, i + size));
                }
            }
            case "separate", "absent" -> {
                for (int i = 0; i < 64; i++) values.add("#" + i + "#");
            }
            default -> throw new IllegalArgumentException("unknown scenario");
        }
        return List.copyOf(values).subList(0, 64);
    }

    private static Frame.Transcript turn(int id, boolean separate) {
        String text = (separate ? "#" + id / 8 + "#" : "") + PREFIX
                + "。可以按照您提供的信息核对订单，请确认是否需要更改收货地址。".repeat(4) + id;
        if (text.length() > 180) throw new AssertionError("fixture must fit in one excerpt");
        return new Frame.Transcript(text, "agent", 10L * id, 10L * id + 8, true, 1, "s-" + id, 0, "agent");
    }

    private static EvaluationFrame report(List<String> words, boolean separate, boolean absent, int count) {
        var rules = new ArrayList<RuleResult>();
        for (int i = 0; i < words.size(); i++) {
            var items = new ArrayList<Evidence>();
            if (!absent) {
                for (int j = 0; j < 8; j++) {
                    var t = turn(separate ? i * 8 + j : j, separate);
                    items.add(new Evidence(t.speaker(), t.startMillis(), t.endMillis(), t.text(), t.segmentId(), t.role()));
                }
            }
            String id = absent ? "prohibited-phrase-" : "required-phrase-";
            String description = absent ? "Prohibited phrase was not found" : "Required phrase was found";
            rules.add(new RuleResult(id + (i + 1), RuleResult.Status.PASS, 1.0,
                    description + " in retained turns: " + words.get(i), items));
        }
        var metrics = new ConversationMetrics(count * 10L - 2, count * 8L, count * 2L - 2,
                Map.of("agent", count * 8L));
        return new EvaluationFrame("agent", 1.0, rules, metrics, count, 0);
    }

    private static void expect(RawWebSocketClient peer, byte[] expected) throws Exception {
        var message = peer.read();
        if (message.opcode() != 1 || !Arrays.equals(expected, message.payload())) {
            throw new IllegalStateException("wrong response or report bytes");
        }
    }

    public static void main(String[] args) throws Exception {
        String scenario = args[0];
        var words = phrases(scenario);
        boolean separate = "separate".equals(scenario);
        boolean absent = "absent".equals(scenario);
        int count = separate ? 8 * words.size() : 8;
        var codec = new FrameCodec();
        byte[] expected = codec.encode(report(words, separate, absent, count)).getBytes(StandardCharsets.UTF_8);
        byte[] boundary = BOUNDARY.getBytes(StandardCharsets.UTF_8);
        var stage = new RuntimeConfig.Stage("conversation-evaluator", Map.of("evaluateOnTurnEnd", "true",
                "maxTurns", Integer.toString(count), absent ? "prohibitedPhrases" : "requiredPhrases",
                String.join(",", words)));
        var config = new RuntimeConfig("127.0.0.1", 0, 256, 1, 1_048_576, 15, null, List.of(stage), 2);
        try (var server = new OminiCatServer(config, new PluginRegistry()).start()) {
            try (var peer = new RawWebSocketClient(server.port())) {
                if (peer.status != 101) throw new IllegalStateException("upgrade failed");
                peer.socket.setReceiveBufferSize(524288);
                peer.socket.setSoTimeout(10_000);
                for (int id = 0; id < count; id++) {
                    String text = codec.encode(turn(id, separate));
                    peer.text(text);
                    expect(peer, text.getBytes(StandardCharsets.UTF_8));
                }
                boolean large = separate || "overlap".equals(scenario);
                TransportTrial.run(scenario, 2, large ? 256 : 512, large ? 1024 : 4096, i -> {
                    peer.text(BOUNDARY);
                    expect(peer, expected);
                    long first = System.nanoTime();
                    expect(peer, boundary);
                    return first;
                });
                peer.text(END);
                expect(peer, expected);
                expect(peer, END.getBytes(StandardCharsets.UTF_8));
                var close = peer.read();
                if (close.opcode() != 8 || close.closeCode() != 1000) throw new IllegalStateException("drain failed");
            }
            TransportTrial.awaitRelease(server);
        }
    }
}
