package io.ominicat.conversation;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RollingEvaluationTest {
    private static final Frame TURN = new Frame.Control(Frame.Signal.TURN_END);
    private static final List<PolicyRule> RULES = List.of(
            PolicyRules.requiredPhrase("required", "CASE"),
            PolicyRules.requiredPhrase("unicode", "𐐀"),
            PolicyRules.prohibitedPhrase("literal", "[x].*"),
            PolicyRules.minimumQuestionRatio("ratio", 0.7),
            PolicyRules.minimumQuestionRatio("zero", 0));

    @Test void changingAndRepeatedBoundariesAgreeWithIndependentFullWindowEvaluation() throws Exception {
        for (int capacity : new int[] {1, 2, 7, 8, 9, 63, 64, 65, 256, 10000}) {
            Random random = new Random(12345L + capacity);
            var indexed = evaluator(RULES, capacity, true);
            var full = evaluator(RULES, capacity, false);
            long id = 0;
            for (int batch = 0; batch < 180; batch++) {
                int appended = batch == 3 ? capacity * 2 + 1 : random.nextInt(12);
                for (int n = 0; n < appended; n++) {
                    String text = switch (random.nextInt(6)) {
                        case 0 -> "case ?";
                        case 1 -> "[x].* 是吗？";
                        case 2 -> "𐐨".repeat(120) + "CaSe";
                        case 3 -> "? " + "a".repeat(230) + "？";
                        default -> "neutral";
                    };
                    String speaker = random.nextBoolean() ? "agent" : "other-" + random.nextInt(4);
                    long start = id++ * 10;
                    if (batch % 40 == 6) start = random.nextInt(600);
                    Frame t = new Frame.Transcript(text, speaker, start, start + random.nextInt(11), true,
                            1, "s-" + id, 0, "role");
                    submit(indexed, t);
                    submit(full, t);
                    if ((n & 7) == 0) submit(indexed, t);
                }
                if (batch % 37 == 0) {
                    var snapshot = full.snapshot();
                    indexed.restore(snapshot);
                    assertEquals(snapshot, indexed.snapshot());
                }
                var output = new ArrayList<Frame>();
                indexed.process(TURN, output::add);
                var expected = full.evaluate();
                assertEquals(List.of(expected, TURN), output, "capacity=" + capacity + " batch=" + batch);
                if ((batch & 3) == 0) assertEquals(expected, indexed.evaluate());
                if ((batch & 7) == 0) assertEquals(full.snapshot(), indexed.snapshot());
            }
        }
    }

    @Test void evictionCanRestoreDisjointIntervalsAndMustRemoveZeroLengthSpeakers() throws Exception {
        var indexed = evaluator(RULES, 3, true);
        var reference = evaluator(RULES, 3, false);
        indexed.evaluate();
        indexed.evaluate();
        long end = Long.MAX_VALUE;
        for (var frame : List.of(
                new Frame.Transcript("case", "agent", 1, end, true, -1),
                new Frame.Transcript("zero", "other", 4, 4, true, -1),
                new Frame.Transcript("same", "agent", 0, end, true, -1),
                new Frame.Transcript("late", "late", end, end, true, -1),
                new Frame.Transcript("again", "agent", 3, 5, true, -1),
                new Frame.Transcript("clean", "agent", 7, 9, true, -1),
                new Frame.Transcript("last", "agent", 9, 10, true, -1))) {
            submit(indexed, frame);
            submit(reference, frame);
            assertEquals(reference.evaluate(), indexed.evaluate());
        }
        assertEquals(Map.of("agent", 5L), indexed.evaluate().metrics().speakerSpeechMillis());
    }

    @Test void failedRestoreAndFailedCommitPreserveIndexedStateAndSuccessfulRestoreDiscardsOldHits() throws Exception {
        var stage = evaluator(RULES, 2, true);
        var empty = stage.snapshot();
        var first = new Frame.Transcript("case?", "agent", 1, 2, true, 1);
        submit(stage, first);
        var initial = stage.evaluate();
        assertEquals(initial, stage.evaluate());
        assertThrows(IllegalArgumentException.class, () -> submit(stage,
                new Frame.Transcript("conflict", "agent", 1, 2, true, 1)));
        var invalid = new ConversationSnapshot(stage.snapshot().turns(), 0, empty.metrics());
        assertThrows(IllegalArgumentException.class, () -> stage.restore(invalid));
        submit(stage, new Frame.Transcript("partial", "agent", 2, 3, false, 1));
        assertEquals(initial, stage.evaluate());
        stage.restore(empty);
        assertEquals(0, stage.evaluate().retainedTurns());
        assertNull(stage.evaluate().score());
        submit(stage, first);
        assertEquals(initial, stage.evaluate());
    }

    @Test void limitOnIndexedRulesPreservesLargerJavaRuleSets() throws Exception {
        var rules = java.util.Collections.nCopies(130, RULES.get(0));
        assertTrue(RollingEvaluation.supports(rules.subList(0, 129)));
        assertFalse(RollingEvaluation.supports(rules));
        var stage = evaluator(rules, 4, true);
        var expected = stage.evaluate();
        assertEquals(130, expected.results().size());
        assertEquals(expected, stage.evaluate());
    }

    @Test void mixedRulesKeepApplicationCallsAndFailureOrder() throws Exception {
        var calls = new AtomicInteger();
        var mixed = new ArrayList<>(RULES);
        mixed.add((snapshot, speaker) -> {
            if (calls.incrementAndGet() == 3) throw new Exception("stop");
            return RULES.get(0).evaluate(snapshot, speaker);
        });
        var stage = evaluator(mixed, 4, true);
        stage.evaluate();
        stage.evaluate();
        assertEquals("stop", assertThrows(Exception.class, stage::evaluate).getMessage());
        stage.evaluate();
        assertEquals(4, calls.get());

        mixed.add(0, (snapshot, speaker) -> null);
        assertThrows(NullPointerException.class, () -> evaluator(mixed, 4, true).evaluate());
        assertEquals(4, calls.get(), "invalid results stop evaluation immediately");
    }

    private static ConversationEvaluatorProcessor evaluator(List<PolicyRule> rules, int capacity, boolean recurring) {
        return new ConversationEvaluatorProcessor("agent", rules, capacity, 1024, recurring);
    }

    private static void submit(ConversationEvaluatorProcessor stage, Frame frame) throws Exception {
        stage.process(frame, output -> assertSame(frame, output));
    }
}
