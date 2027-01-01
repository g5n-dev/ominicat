package io.ominicat.conversation;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.util.List;
import org.junit.jupiter.api.Test;

class FirstBoundaryTest {
    private static final List<PolicyRule> RULES = List.of(PolicyRules.requiredPhrase("request", "next"),
            PolicyRules.prohibitedPhrase("risk", "late"), PolicyRules.minimumQuestionRatio("all", 1.0),
            PolicyRules.minimumQuestionRatio("some", 0.75));

    @Test void aFullPrefixCanStopBeforeARareMatchAndResumeAfterManyEvictions() throws Exception {
        var index = evaluator(true);
        var full = evaluator(false);
        // Fill eight excerpts. The next match is behind caller-only and silent turns.
        // Cycle far enough to drop hits that have never appeared in any report.
        for (int i = 0; i < 320; i++) {
            int part = i % 32;
            var turn = input(i, part < 8 ? "next?" : part == 29 ? "next late？" : part % 3 == 1 ? "?" : "silence",
                    part >= 8 && part < 24 ? "caller" : "agent");
            append(index, turn);
            append(full, turn);
            if (i == 31 || i == 32 || i == 33 || i == 40 || i == 58 || i == 59 || i == 60
                    || i == 65 || i == 97 || i == 130 || i >= 220) {
                assertEquals(full.evaluate(), index.evaluate(), "through turn " + i);
            }
        }
    }

    @Test void nearTheEvictionCounterLimitRestoreStillUsesWindowRelativePositions() throws Exception {
        var index = evaluator(true);
        var full = evaluator(false);
        for (int i = 0; i < 32; i++) append(full, input(i, "next?", "agent"));
        var snapshot = full.snapshot();
        var restored = new ConversationSnapshot(snapshot.turns(), Long.MAX_VALUE - 2, snapshot.metrics());
        index.restore(restored);
        full.restore(restored);
        var first = index.evaluate();
        assertEquals(full.evaluate(), first);
        for (int i = 32; i < 34; i++) {
            var turn = input(i, "late", "agent");
            append(index, turn);
            append(full, turn);
            assertEquals(full.evaluate(), index.evaluate());
        }
        assertEquals(Long.MAX_VALUE, index.evaluate().evictedTurns());
        assertThrows(ArithmeticException.class, () -> append(index, input(34, "next?", "agent")));
        assertEquals(full.evaluate(), index.evaluate());
        assertEquals("s0", first.results().get(0).evidence().get(0).segmentId());
    }

    private static ConversationEvaluatorProcessor evaluator(boolean rolling) {
        return new ConversationEvaluatorProcessor("agent", RULES, 32, 512, rolling, "test");
    }

    private static Frame.Transcript input(int id, String text, String speaker) {
        return new Frame.Transcript(text, speaker, id, id + 1, true, 1, "s" + id, 0, "test");
    }

    private static void append(ConversationEvaluatorProcessor evaluator, Frame.Transcript input) throws Exception {
        evaluator.process(input, output -> assertSame(input, output));
    }
}
