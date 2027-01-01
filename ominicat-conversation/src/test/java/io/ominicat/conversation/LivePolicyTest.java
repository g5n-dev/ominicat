package io.ominicat.conversation;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.util.List;
import org.junit.jupiter.api.Test;

class LivePolicyTest {
    private static final List<PolicyRule> RULES = List.of(
            PolicyRules.requiredPhrase("opening", "hello"),
            PolicyRules.prohibitedPhrase("promise", "guaranteed"),
            PolicyRules.minimumQuestionRatio("questions", .75));

    @Test void changingTheNumberOfSelectedTurnsKeepsPhraseEvidenceButRecomputesRatios() throws Exception {
        var processor = evaluator(3, true);
        processor.process(input(0, true, "Hello?"), ignored -> {});
        var first = processor.evaluate();
        processor.process(input(1, true, "Looking it up."), ignored -> {});
        var second = processor.evaluate();
        assertNotSame(first, second);
        assertEquals(1, first.retainedTurns());
        assertEquals(2, second.retainedTurns());
        assertSame(first.results().get(0), second.results().get(0));
        assertSame(first.results().get(1), second.results().get(1));
        assertEquals(1.0, first.results().get(2).score());
        assertEquals(2.0 / 3, second.results().get(2).score());
        processor.process(input(2, false, "guaranteed"), ignored -> {});
        var third = processor.evaluate();
        assertEquals(second.results(), third.results());
        assertNotEquals(second.metrics(), third.metrics());
        processor.process(input(3, false, "hello"), ignored -> {});
        var lost = processor.evaluate();
        assertEquals(RuleResult.Status.FAIL, lost.results().get(0).status());
        assertTrue(lost.results().get(0).evidence().isEmpty());
        assertEquals(0.0, lost.results().get(2).score());
        processor.process(input(4, false, "hello?"), ignored -> {});
        var absent = processor.evaluate();
        assertNull(absent.score());
        for (var rule : absent.results()) assertEquals(RuleResult.Status.NOT_APPLICABLE, rule.status());
        processor.process(input(5, true, "guaranteed"), ignored -> {});
        var present = processor.evaluate();
        assertEquals(RuleResult.Status.FAIL, present.results().get(1).status());
        assertEquals("s5", present.results().get(1).evidence().get(0).segmentId());
        assertEquals("s0", first.results().get(0).evidence().get(0).segmentId());
    }

    @Test void runsOfOtherSpeakersMoveTimeAndExpiryEvenWithoutNewTargetSpeech() throws Exception {
        for (int capacity : List.of(1, 7, 64, 256)) {
            var fast = evaluator(capacity, true);
            var full = evaluator(capacity, false);
            for (int i = 0; i < 3050; i++) {
                boolean agent = i % 613 < 200 || i % 613 == 580;
                String text = i % 19 == 0 ? "hello?" : i % 23 == 0 ? "guaranteed" : i % 3 == 0 ? "why？" : "ok";
                var turn = input(i, agent, text);
                fast.process(turn, ignored -> {});
                full.process(turn, ignored -> {});
                if (i % 107 == 0) fast.process(turn, ignored -> {});
                if (i % 389 == 11) fast.restore(full.snapshot());
                if (i % 110 > 81) continue;
                var actual = fast.evaluate();
                assertEquals(full.evaluate(), actual, "capacity " + capacity + " step " + i);
                assertSame(actual, fast.evaluate());
            }
            assertEquals(full.snapshot(), fast.snapshot());
            full.close();
            fast.close();
        }
    }

    private static ConversationEvaluatorProcessor evaluator(int capacity, boolean live) {
        return new ConversationEvaluatorProcessor("agent", RULES, capacity, 128, live);
    }

    private static Frame.Transcript input(int i, boolean agent, String text) {
        return new Frame.Transcript(text, agent ? "agent" : "caller", i * 7L, i * 7L + 9,
                true, -1, "s" + i, 0, "participant");
    }
}
