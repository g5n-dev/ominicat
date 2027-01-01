package io.ominicat.benchmarks;

import io.ominicat.conversation.ConversationEvaluatorProcessor;
import io.ominicat.conversation.ConversationSnapshot;
import io.ominicat.conversation.EvaluationFrame;
import io.ominicat.conversation.PolicyRule;
import io.ominicat.conversation.PolicyRules;
import io.ominicat.conversation.RuleResult;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import java.util.ArrayList;
import java.util.HashMap;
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
import org.openjdk.jmh.annotations.TearDown;

/** Frozen-snapshot controls plus real changing and repeated turn boundaries. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class EvaluationProbe implements FrameSink {
    private static final Frame.Control END = new Frame.Control(Frame.Signal.TURN_END);
    private static final String QUESTION = "Hello, can I check the order and confirm pickup today?";
    private static final String STATEMENT = "Hello, I can check the order and confirm pickup today.";
    private static final String OTHER = "This is a secret customer request.";
    @Param({"early", "late", "absent", "missing", "ratio", "turn-256", "turn-10000", "dense-10000", "repeat-10000",
            "wide-256", "wide-10000", "repeat-wide-256", "repeat-wide-10000", "dense-256",
            "excerpt-256", "excerpt-10000",
            "one-live-256", "one-turn-256", "one-turn-10000", "one-dense-10000", "one-wide-10000", "one-excerpt-10000",
            "two-live-256", "two-turn-256", "two-turn-10000", "two-dense-10000", "two-wide-10000", "two-excerpt-10000"})
    public String scenario;

    private ConversationEvaluatorProcessor processor;
    private ConversationSnapshot snapshot;
    private PolicyRule rule;
    private static final List<String> LIVE_ORDER = List.of("order", "secret", "questions");
    private List<PolicyRule> configuration;
    private int initialReports;
    private boolean live;
    private Frame.Transcript[] ring;
    private long next;
    private boolean dense, repeat, late, missing;
    private String[] wideRuleIds;
    private final Map<String, List<String>> expectedExcerpts = new HashMap<>();
    private String question = QUESTION, statement = STATEMENT;
    private Frame expected;
    private EvaluationFrame evaluation;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(EvaluationProbe.class, ConversationEvaluatorProcessor.class);
        int n = scenario.endsWith("-256") ? 256 : 10_000;
        ring = new Frame.Transcript[n];
        if (scenario.startsWith("one-")) initialReports = 1;
        else if (scenario.startsWith("two-")) initialReports = 2;
        live = scenario.contains("-live-");
        boolean excerpt = scenario.contains("excerpt-");
        dense = scenario.contains("dense-") || excerpt;
        if (excerpt) {
            String padding = "x".repeat(4096);
            question = padding + QUESTION;
            statement = padding + STATEMENT;
            expect("order");
        }
        late = scenario.equals("late");
        missing = scenario.equals("missing");
        repeat = scenario.startsWith("repeat-");
        List<PolicyRule> rules = new ArrayList<>();
        rules.add(PolicyRules.requiredPhrase("order", "ORDER"));
        if (dense) {
            for (String word : List.of("hello", "check", "confirm", "pickup", "today", "the", "and")) {
                rules.add(PolicyRules.requiredPhrase(word, word));
                if (excerpt) expect(word);
            }
        } else {
            if (scenario.contains("wide-")) {
                wideRuleIds = new String[66];
                wideRuleIds[0] = "order";
                for (int i = 1; i <= 64; i++) {
                    wideRuleIds[i] = "secret-" + i;
                    rules.add(PolicyRules.prohibitedPhrase(wideRuleIds[i], "absent-" + i));
                }
                wideRuleIds[65] = "questions";
            } else rules.add(PolicyRules.prohibitedPhrase("secret", "secret"));
            rules.add(PolicyRules.minimumQuestionRatio("questions", 0.5));
        }
        rule = switch (scenario) {
            case "early", "late", "missing" -> rules.get(0);
            case "absent" -> rules.get(1);
            case "ratio" -> rules.get(2);
            default -> null;
        };
        configuration = List.copyOf(rules);
        if (initialReports > 0) return;
        begin();
        for (int i = 0; i < ring.length; i++) append();
        if (rule != null) snapshot = processor.snapshot();
    }

    // Each hit is near the end, with a 60-character lead-in and a short suffix.
    private void expect(String word) {
        String literal = word.equals("hello") ? "Hello" : word;
        int q = QUESTION.indexOf(literal);
        int s = STATEMENT.indexOf(literal);
        if (q < 0 || s < 0) throw new IllegalStateException("missing word");
        expectedExcerpts.put(word, List.of("…" + "x".repeat(60 - q) + QUESTION,
                "…" + "x".repeat(60 - s) + STATEMENT));
    }

    private void begin() {
        processor = new ConversationEvaluatorProcessor("agent", configuration, ring.length,
                expectedExcerpts.isEmpty() ? 512 : 8192, true, "test");
        next = 0;
    }

    private void append() throws Exception {
        long i = next++;
        boolean target = (i & 1) == 0;
        String line = !target ? OTHER : late && i < ring.length - 2 ? "Waiting for service."
                : (i & 3) == 0 ? question : statement;
        var turn = new Frame.Transcript(line, target ? "agent" : "caller", i * 10, i * 10 + 8, true,
                1, "s-" + i, 0, target ? "support" : "customer");
        ring[(int) (i % ring.length)] = turn;
        expected = turn;
        processor.process(turn, this);
        if (expected != null) throw new IllegalStateException("missing input");
    }

    @Benchmark public Object evaluate() throws Exception {
        if (rule != null) {
            RuleResult result = rule.evaluate(snapshot, missing ? "unavailable" : "agent");
            if (missing) {
                if (result.status() != RuleResult.Status.NOT_APPLICABLE || result.score() != null
                        || !result.evidence().isEmpty()) throw new IllegalStateException("missing speaker");
            } else check(result);
            return result;
        }
        if (initialReports == 0) return boundary();
        // Time construction and all commits. A second boundary always has
        // a new transcript and a real eviction. A warmed JVM runs each trial.
        begin();
        try {
            if (!live) {
                for (int i = 0; i < ring.length; i++) append();
            }
            if (initialReports == 2) boundary();
            return boundary();
        } finally { processor.close(); }
    }

    private EvaluationFrame boundary() throws Exception {
        if (!repeat) append();
        expected = END;
        evaluation = null;
        processor.process(END, this);
        if (live) {
            checkLive();
            return evaluation;
        }
        if (evaluation == null || expected != null || evaluation.score() != 1.0
                || evaluation.results().size() != (dense ? 8 : wideRuleIds == null ? 3 : wideRuleIds.length)
                || evaluation.retainedTurns() != ring.length || evaluation.evictedTurns() != next - ring.length) {
            throw new IllegalStateException("wrong boundary result");
        }
        var metrics = evaluation.metrics();
        if (metrics.durationMillis() != ring.length * 10L - 2 || metrics.speechMillis() != ring.length * 8L
                || metrics.silenceMillis() != ring.length * 2L - 2 || metrics.speakerSpeechMillis().size() != 2
                || metrics.speakerSpeechMillis().get("agent") != ring.length * 4L
                || metrics.speakerSpeechMillis().get("caller") != ring.length * 4L) {
            throw new IllegalStateException("incorrect intervals");
        }
        int index = 0;
        for (RuleResult result : evaluation.results()) {
            if (wideRuleIds != null && !wideRuleIds[index++].equals(result.ruleId())) {
                throw new IllegalStateException("incorrect policy order");
            }
            check(result);
        }
        return evaluation;
    }

    // A fresh 256-turn processor receives only one or two transcripts.
    private void checkLive() {
        if (evaluation == null || expected != null || evaluation.score() != 1.0
                || evaluation.results().size() != 3 || evaluation.retainedTurns() != next
                || evaluation.evictedTurns() != 0) throw new IllegalStateException("fresh session");
        var metrics = evaluation.metrics();
        if (metrics.durationMillis() != next * 10 - 2 || metrics.speechMillis() != next * 8
                || metrics.silenceMillis() != next * 2 - 2 || metrics.speakerSpeechMillis().size() != next
                || metrics.speakerSpeechMillis().get("agent") != 8
                || next == 2 && metrics.speakerSpeechMillis().get("caller") != 8) {
            throw new IllegalStateException("fresh intervals");
        }
        int index = 0;
        for (RuleResult result : evaluation.results()) {
            if (!LIVE_ORDER.get(index++).equals(result.ruleId())) {
                throw new IllegalStateException("wrong order");
            }
            check(result);
        }
    }

    private void check(RuleResult result) {
        int count = result.ruleId().startsWith("secret") ? 0 : late || live ? 1 : 8;
        if (result.status() != RuleResult.Status.PASS || result.score() != 1.0 || result.evidence().size() != count) {
            throw new IllegalStateException("wrong rule outcome");
        }
        int stride = result.ruleId().equals("questions") ? 4 : 2;
        long oldest = live ? 0 : next - ring.length;
        long first = late ? ring.length - 2 : ((oldest + stride - 1) / stride) * stride;
        for (int i = 0; i < count; i++) {
            var source = ring[(int) ((first + (long) i * stride) % ring.length)];
            var cited = result.evidence().get(i);
            String excerpt = expectedExcerpts.isEmpty() ? source.text()
                    : expectedExcerpts.get(result.ruleId()).get((source.startMillis() / 10 & 3) == 0 ? 0 : 1);
            if (!cited.segmentId().equals(source.segmentId()) || !cited.excerpt().equals(excerpt)
                    || !cited.speaker().equals("agent") || !cited.role().equals("support")
                    || cited.startMillis() != source.startMillis() || cited.endMillis() != source.endMillis()) {
                throw new IllegalStateException("incorrect evidence");
            }
        }
    }

    @Override public void accept(Frame output) {
        if (output instanceof EvaluationFrame result && expected == END && evaluation == null) evaluation = result;
        else if (output == expected && (output != END || evaluation != null)) expected = null;
        else throw new IllegalStateException("unexpected output order");
    }

    @TearDown(Level.Trial) public void close() throws Exception { if (initialReports == 0) processor.close(); }
}
