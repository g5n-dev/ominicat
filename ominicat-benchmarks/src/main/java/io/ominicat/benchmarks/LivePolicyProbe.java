package io.ominicat.benchmarks;

import io.ominicat.conversation.ConversationEvaluatorProcessor;
import io.ominicat.conversation.EvaluationFrame;
import io.ominicat.conversation.PolicyRule;
import io.ominicat.conversation.PolicyRules;
import io.ominicat.conversation.RuleResult;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import java.util.ArrayList;
import java.util.List;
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
import org.openjdk.jmh.annotations.TearDown;

/** Grow a live conversation from zero or replace one turn in a full window. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class LivePolicyProbe implements FrameSink {
    @Param({"1-3", "1-64", "8-3", "8-64", "64-3", "64-64", "256-3", "256-64",
            "uneven-3", "uneven-64", "even-3", "even-64", "mono-64", "none-64", "dense-8", "mixed-64"})
    public String scenario;

    private static final int CAPACITY = 256;
    private static final Frame.Control TURN_END = new Frame.Control(Frame.Signal.TURN_END);
    private ConversationEvaluatorProcessor processor;
    private List<PolicyRule> rules;
    private int reports;
    private boolean example;
    private boolean dense;
    private boolean mixed;
    private String[] ids;
    private int period;
    private int targets;
    private long next;
    private Frame sent;
    private EvaluationFrame report;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(LivePolicyProbe.class, ConversationEvaluatorProcessor.class);
        String[] options = scenario.split("-");
        dense = options[0].equals("dense");
        mixed = options[0].equals("mixed");
        int phrases = Integer.parseInt(options[1]);
        reports = Character.isDigit(options[0].charAt(0)) ? Integer.parseInt(options[0]) : 0;
        period = switch (options[0]) {
            case "none", "mono" -> 1;
            case "even" -> 2;
            default -> 3;
        };
        targets = options[0].equals("none") ? 0 : period == 1 ? 1 : period - 1;
        rules = new ArrayList<>();
        example = phrases == 3;
        ids = new String[phrases + (mixed ? 1 : 0)];
        if (example) {
            ids[0] = "required-phrase-1";
            ids[1] = "required-phrase-2";
            ids[2] = "prohibited-phrase-1";
            rules.add(PolicyRules.requiredPhrase(ids[0], "hello"));
            rules.add(PolicyRules.requiredPhrase(ids[1], "thank you"));
            rules.add(PolicyRules.prohibitedPhrase(ids[2], "guaranteed"));
        } else {
            for (int i = 0; i < phrases; i++) {
                ids[i] = "phrase-" + i;
                rules.add(dense ? PolicyRules.requiredPhrase(ids[i], "available")
                        : PolicyRules.prohibitedPhrase(ids[i], "missing-" + i));
            }
        }
        if (mixed) {
            ids[phrases] = "questions";
            rules.add(PolicyRules.minimumQuestionRatio(ids[phrases], 0.5));
        }
        if (reports == 0) {
            start();
            for (int i = 0; i < CAPACITY; i++) step();
        }
    }

    private void start() {
        processor = new ConversationEvaluatorProcessor("agent", rules, CAPACITY, 8192, true, "example-v1");
        next = 0;
    }

    @Benchmark public EvaluationFrame evaluate() throws Exception {
        if (reports == 0) return step();
        start();
        try {
            for (int i = 1; i < reports; i++) step();
            return step();
        } finally { close(); }
    }

    private long selected(long n) {
        return n / period * targets + Math.min(n % period, targets);
    }

    private EvaluationFrame step() throws Exception {
        long i = next++;
        String speaker = i % period < targets ? "agent" : "caller";
        String text = example && i == 0 ? "Hello, thank you!" : "Is this available?";
        sent = new Frame.Transcript(text, speaker, i * 10, i * 10 + 8, true, -1,
                "s" + i, 0, "speaker");
        processor.process(sent, this);
        if (sent != null) throw new IllegalStateException("missing transcript");
        sent = TURN_END;
        report = null;
        processor.process(sent, this);
        int n = (int) Math.min(next, CAPACITY);
        long from = next - n;
        long count = selected(next) - selected(from);
        boolean greeted = example && from == 0;
        double expectedScore = example && !greeted ? 1.0 / 3 : 1.0;
        if (sent != null || report == null || report.retainedTurns() != n || report.evictedTurns() != from
                || report.results().size() != ids.length || report.metrics().durationMillis() != 10L * n - 2
                || report.metrics().speechMillis() != 8L * n || report.metrics().silenceMillis() != 2L * n - 2
                || report.metrics().speakerSpeechMillis().getOrDefault("agent", 0L) != 8 * count
                || report.metrics().speakerSpeechMillis().getOrDefault("caller", 0L) != 8 * (n - count)
                || (count == 0 ? report.score() != null : report.score() != expectedScore)) {
            throw new IllegalStateException("wrong boundary or speaker totals");
        }
        var status = count == 0 ? RuleResult.Status.NOT_APPLICABLE : RuleResult.Status.PASS;
        for (int j = 0; j < ids.length; j++) {
            var result = report.results().get(j);
            boolean hit = dense || mixed && j == ids.length - 1;
            boolean failed = example && j < 2 && !greeted;
            int citations = hit ? (int) Math.min(count, 8) : greeted && j < 2 ? 1 : 0;
            if (result.status() != (failed ? RuleResult.Status.FAIL : status) || !result.ruleId().equals(ids[j]) || result.evidence().size() != citations
                    || (count == 0 ? result.score() != null : result.score() != (failed ? 0.0 : 1.0))) {
                throw new IllegalStateException("wrong phrase result");
            }
            long cursor = from;
            for (int k = 0; k < citations; k++) {
                var evidence = result.evidence().get(k);
                while (cursor % period >= targets) cursor++;
                if (evidence.startMillis() != 10 * cursor++ || !evidence.speaker().equals("agent")) {
                    throw new IllegalStateException("wrong evidence order");
                }
            }
        }
        return report;
    }

    @Override public void accept(Frame frame) {
        if (frame instanceof EvaluationFrame value && sent == TURN_END && report == null) report = value;
        else if (frame == sent && (frame != TURN_END || report != null)) sent = null;
        else throw new IllegalStateException("incorrect downstream order");
    }

    @TearDown(Level.Trial) public void close() {
        if (processor != null) processor.close();
        processor = null;
    }
}
