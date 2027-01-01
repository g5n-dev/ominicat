package io.ominicat.benchmarks;

import io.ominicat.conversation.ConversationEvaluatorProcessor;
import io.ominicat.conversation.EvaluationFrame;
import io.ominicat.conversation.PolicyRule;
import io.ominicat.conversation.PolicyRules;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/** Time the first report including the entire prefill. Every report must equal the independent per-rule scan. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class WidePolicyProbe implements FrameSink {
    private static final List<String> VERBS = List.of("guarantee", "waive", "override", "offer", "confirm", "rescind", "change", "issue");
    private static final List<String> TERMS = List.of("a refund", "priority", "payment", "delivery", "a discount", "insurance", "a transfer", "credit");

    @Param({"sparse-8-256", "sparse-16-256", "sparse-64-256", "sparse-64-10000", "rare-64-10000", "dense-64-10000",
            "short-64-10000", "cjk-64-10000", "mixed-64-10000", "long-64-256", "twice-64-10000",
            "pairs-64-10000", "numbered-64-10000", "frequent-64-10000",
            "end-64-256", "end-64-10000", "dense-64-256", "distinct-64-10000",
            "split-64-10000", "repeat-64-10000", "shared-64-10000"})
    public String scenario;

    private List<PolicyRule> rules;
    private Frame.Transcript[] inputs;
    private Frame.Control boundary;
    private Frame expected;
    private EvaluationFrame report;
    private boolean turnEnd;
    private int size;
    private EvaluationFrame first, second;

    @Setup public void setup() throws Exception {
        DeploymentProbe.verify(WidePolicyProbe.class, ConversationEvaluatorProcessor.class);
        String[] parameters = scenario.split("-");
        String kind = parameters[0];
        int width = Integer.parseInt(parameters[1]);
        size = Integer.parseInt(parameters[2]);
        turnEnd = !kind.equals("end");
        boundary = new Frame.Control(turnEnd ? Frame.Signal.TURN_END : Frame.Signal.END);
        List<PolicyRule> policies = new ArrayList<>();
        policies.add(PolicyRules.requiredPhrase("order", "order"));
        for (int i = 0; i < width; i++) {
            String literal = switch (kind) {
                case "dense", "distinct", "split" -> "item " + i + ".";
                case "short" -> "z" + i % 10;
                case "cjk" -> "优惠" + "方案".repeat(1 + i % 8);
                case "pairs" -> "" + "保银退违提促收代".charAt(i / 8) + "付费准金扣款换单".charAt(i % 8);
                case "numbered" -> "额外优惠-" + i;
                case "frequent", "repeat" -> "订单";
                default -> phrase(i);
            };
            policies.add(PolicyRules.prohibitedPhrase("policy-" + i, literal));
        }
        policies.add(PolicyRules.minimumQuestionRatio("questions", 0.5));
        rules = List.copyOf(policies);
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < width; i++) all.append("item ").append(i).append(". ");
        var random = new Random(12_315);
        boolean moving = kind.equals("twice") || kind.equals("repeat");
        inputs = new Frame.Transcript[size + (moving ? 1 : 0)];
        for (int i = 0; i < inputs.length; i++) {
            boolean target = (i & 1) == 0;
            String text = "I can check the current order and confirm the pickup window for item " + i
                    + ((i & 3) == 0 ? ". Is tomorrow morning convenient for you?" : ". I will send an update this afternoon.");
            if (!target) text = "Can you " + phrase(i % width) + "?";
            else text = switch (kind) {
                case "rare" -> text + (i % 26 == 0 ? " Please " + phrase(random.nextInt(width)) + "." : "");
                case "dense" -> all + text;
                case "distinct" -> i + " " + all + text;
                case "split" -> i == 14 ? text : all + text;
                case "repeat" -> "请核对订单号。明天上午可以取件吗？";
                case "shared" -> "Before I " + phrase(0) + ", can we " + phrase(1) + "? " + text;
                case "cjk", "pairs", "numbered", "frequent" -> "请核对订单号。明天上午可以取件吗？" + i;
                case "mixed" -> text + " 请核对订单号，确认送货时间。" + Long.toString(random.nextLong(), 36);
                case "long" -> "x".repeat(8000) + text;
                default -> text;
            };
            inputs[i] = new Frame.Transcript(text, target ? "agent" : "caller", i * 10L, i * 10L + 8, true,
                    1, "turn-" + i, 0, target ? "support" : "customer");
        }
        // Method-reference wrappers force the public custom-rule contract over a frozen snapshot.
        List<PolicyRule> reference = rules.stream().map(rule -> (PolicyRule) rule::evaluate).toList();
        try (var processor = create(reference)) {
            first = initial(processor);
            if (size < inputs.length) second = advance(processor);
        }
        evaluate();
    }

    private static String phrase(int index) {
        return VERBS.get(index / 8) + " " + TERMS.get(index % 8);
    }

    private ConversationEvaluatorProcessor create(List<PolicyRule> policies) {
        return new ConversationEvaluatorProcessor("agent", policies, size, 8192, turnEnd, "v1");
    }

    @Benchmark public EvaluationFrame evaluate() throws Exception {
        try (var processor = create(rules)) {
            if (!first.equals(initial(processor))) throw new IllegalStateException("incorrect initial report");
            if (second != null && !second.equals(advance(processor))) throw new IllegalStateException("incorrect eviction");
            return report;
        }
    }

    private EvaluationFrame initial(ConversationEvaluatorProcessor processor) throws Exception {
        for (int i = 0; i < size; i++) send(processor, inputs[i]);
        return finish(processor);
    }

    private EvaluationFrame advance(ConversationEvaluatorProcessor processor) throws Exception {
        send(processor, inputs[size]);
        return finish(processor);
    }

    private EvaluationFrame finish(ConversationEvaluatorProcessor processor) throws Exception {
        report = null;
        send(processor, boundary);
        if (report == null) throw new IllegalStateException("missing report");
        return report;
    }

    private void send(ConversationEvaluatorProcessor processor, Frame frame) throws Exception {
        expected = frame;
        processor.process(frame, this);
        if (expected != null) throw new IllegalStateException("missing frame");
    }

    @Override public void accept(Frame frame) {
        if (frame == expected) expected = null;
        else if (frame instanceof EvaluationFrame value && expected == boundary && report == null) report = value;
        else throw new IllegalStateException("unexpected frame");
    }
}
