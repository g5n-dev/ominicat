package io.ominicat.conversation;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RepeatedEvaluationTest {
    private static final List<PolicyRule> RULES = List.of(
            PolicyRules.requiredPhrase("required", "yes"),
            PolicyRules.prohibitedPhrase("prohibited", "never"),
            PolicyRules.minimumQuestionRatio("ratio", 0.5));

    @Test void successfulCommitsAndValidatedRestoreInvalidateTheOnlyReusableReport() throws Exception {
        var stage = evaluator(RULES, true);
        var blank = stage.snapshot();
        var first = stage.evaluate();
        assertNull(first.score());
        assertSame(first, stage.evaluate());
        var yes = input("1", "agent", "yes?", true);
        stage.process(yes, ignored -> {});
        var full = stage.evaluate();
        assertEquals(1, full.score());
        assertNotSame(first, full);
        stage.process(yes, ignored -> {});
        stage.process(input("2", "caller", "no", false), ignored -> {});
        assertThrows(IllegalArgumentException.class,
                () -> stage.process(input("1", "agent", "no", true), ignored -> {}));
        var turn = stage.snapshot().turns().get(0);
        var duplicate = new ConversationSnapshot(List.of(turn, turn), 0, stage.snapshot().metrics());
        assertThrows(IllegalArgumentException.class, () -> stage.restore(duplicate));
        assertSame(full, stage.evaluate());
        var out = new ArrayList<Frame>();
        var end = new Frame.Control(Frame.Signal.END);
        stage.process(end, out::add);
        assertEquals(List.of(full, end), out);
        assertSame(full, out.get(0));
        stage.restore(blank);
        assertEquals(first, stage.evaluate());
        assertNotSame(first, stage.evaluate());
        var retained = stage.evaluate();
        stage.close();
        assertNotSame(retained, stage.evaluate());
        assertEquals(retained, stage.evaluate());
    }

    @Test void newTurnsCanReuseOnlyEvidenceFreeResultsWithTheSameInputs() throws Exception {
        var fast = evaluator(RULES, true);
        var reference = evaluator(RULES, false);
        RuleResult previous = null;
        for (int i = 0; i < 300; i++) {
            String speaker = i % 19 < 4 || (i & 1) == 0 ? "agent" : "caller";
            String text = i % 17 == 5 ? "yes? NEVER" : "no";
            var turn = input("id-" + i, speaker, text, true);
            fast.process(turn, ignored -> {});
            reference.process(turn, ignored -> {});
            var report = fast.evaluate();
            assertEquals(reference.evaluate(), report);
            assertSame(report, fast.evaluate());
            RuleResult miss = report.results().get(1);
            if (i == 2) assertSame(previous, miss);
            previous = miss;
        }
    }

    @Test void applicationRulesAndFullSnapshotProfilesNeverSkipAnEvaluation() throws Exception {
        var calls = new AtomicInteger();
        PolicyRule rule = (snapshot, name) -> new RuleResult("custom", RuleResult.Status.PASS, 1.0,
                "call " + calls.incrementAndGet(), List.of());
        var custom = evaluator(List.of(RULES.get(0), rule), true);
        assertNotEquals(custom.evaluate(), custom.evaluate());
        assertEquals(2, calls.get());
        var once = evaluator(RULES, false);
        assertNotSame(once.evaluate(), once.evaluate());
        var many = evaluator(Collections.nCopies(130, RULES.get(0)), true);
        assertNotSame(many.evaluate(), many.evaluate());
    }

    private static ConversationEvaluatorProcessor evaluator(List<PolicyRule> rules, boolean onTurn) {
        return new ConversationEvaluatorProcessor("agent", rules, 2, 100, onTurn);
    }

    private static Frame.Transcript input(String id, String speaker, String text, boolean committed) {
        return new Frame.Transcript(text, speaker, 0, 1, committed, -1, id, 0, "participant");
    }
}
