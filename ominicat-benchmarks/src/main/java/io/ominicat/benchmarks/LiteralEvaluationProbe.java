package io.ominicat.benchmarks;

import io.ominicat.conversation.ConversationEvaluatorProcessor;
import io.ominicat.conversation.ConversationMetrics;
import io.ominicat.conversation.ConversationSnapshot;
import io.ominicat.conversation.ConversationWindow;
import io.ominicat.conversation.EvaluationFrame;
import io.ominicat.conversation.Evidence;
import io.ominicat.conversation.PolicyRule;
import io.ominicat.conversation.PolicyRules;
import io.ominicat.conversation.RuleResult;
import io.ominicat.core.Frame;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/** Standalone literal rules and the first two evaluations of a restored transcript window. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class LiteralEvaluationProbe {
    @Param({"ascii", "han", "mixed", "early", "late", "restore-256", "restore-10000", "han-10000", "mixed-10000"})
    public String scenario;
    private int count;
    private String line;
    private String required;
    private List<String> prohibited;
    private ConversationSnapshot snapshot;
    private ConversationEvaluatorProcessor processor;
    private Frame.Transcript append;
    private EvaluationFrame first, second;
    private PolicyRule single;
    private RuleResult expected;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(LiteralEvaluationProbe.class, PolicyRules.class);
        boolean han = scenario.startsWith("han");
        boolean mixed = scenario.startsWith("mixed");
        count = scenario.endsWith("-256") ? 256 : 10000;
        line = han ? "请让我核对一下订单并确认明天上午能否上门取件，稍后给您发送具体安排。"
                : (mixed ? "您好😀 " : "") + "I can check the order and confirm the pickup window for item ";
        required = han ? "订单" : "ORDER";
        prohibited = han ? List.of("保证退款", "礼品卡", "立即退款", "现金奖励", "免费升级", "自动续费", "手续费", "不可退换")
                : List.of("guaranteed", "gift card", "instant refund", "cash bonus", "premium upgrade",
                          "automatic renewal", "processing fee", "final sale");
        var rules = new ArrayList<PolicyRule>();
        rules.add(PolicyRules.requiredPhrase("required", required));
        for (String phrase : prohibited) rules.add(PolicyRules.prohibitedPhrase(phrase, phrase));
        var window = new ConversationWindow(count);
        for (int i = 0; i < count; i++) {
            if (!window.add(turn(i))) throw new IllegalStateException("missing input");
        }
        snapshot = window.snapshot();
        append = turn(count);
        first = report(0);
        if (scenario.contains("-")) {
            processor = new ConversationEvaluatorProcessor("agent", rules, count, 512, true);
            second = report(1);
        } else {
            int rule = scenario.equals("early") || scenario.equals("late") ? 0 : 1;
            single = rules.get(rule);
            expected = first.results().get(rule);
        }
        evaluate();
    }

    private Frame.Transcript turn(int index) {
        boolean agent = index % 2 == 0;
        String content = !agent ? prohibited.get(0) : scenario.equals("late") && index < count - 2 ? "Please wait " : line;
        return new Frame.Transcript(content + index, agent ? "agent" : "caller", 10L * index, 10L * index + 8,
                true, 1, "s-" + index, 0, "support");
    }

    private EvaluationFrame report(int evicted) {
        var hits = new ArrayList<Evidence>();
        for (int i = scenario.equals("late") ? count - 2 : evicted * 2; i < count && hits.size() < 8; i += 2) {
            hits.add(new Evidence("agent", 10L * i, 10L * i + 8, line + i, "s-" + i, "support"));
        }
        var results = new ArrayList<RuleResult>();
        results.add(new RuleResult("required", RuleResult.Status.PASS, 1.0,
                "Required phrase was found in retained turns: " + required, hits));
        for (String phrase : prohibited) {
            results.add(new RuleResult(phrase, RuleResult.Status.PASS, 1.0,
                    "Prohibited phrase was not found in retained turns: " + phrase, List.of()));
        }
        var metrics = new ConversationMetrics(10L * count - 2, 8L * count, 2L * count - 2,
                Map.of("agent", 4L * count, "caller", 4L * count));
        return new EvaluationFrame("agent", 1.0, results, metrics, count, evicted);
    }

    @Benchmark public Object evaluate() throws Exception {
        if (single != null) {
            var actual = single.evaluate(snapshot, "agent");
            if (!expected.equals(actual)) throw new IllegalStateException("wrong rule result");
            return actual;
        }
        processor.restore(snapshot);
        if (!first.equals(processor.evaluate())) throw new IllegalStateException("wrong initial evaluation");
        processor.process(append, frame -> {
            if (frame != append) throw new IllegalStateException("wrong echo");
        });
        var actual = processor.evaluate();
        if (!second.equals(actual)) throw new IllegalStateException("wrong second evaluation");
        return actual;
    }
}
