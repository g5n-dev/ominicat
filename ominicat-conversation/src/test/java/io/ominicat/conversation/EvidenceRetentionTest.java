package io.ominicat.conversation;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.List;
import org.junit.jupiter.api.Test;

class EvidenceRetentionTest {
    private static final List<PolicyRule> RULES = List.of(
            PolicyRules.requiredPhrase("required", "check"),
            PolicyRules.prohibitedPhrase("prohibited", "SECRET"),
            PolicyRules.minimumQuestionRatio("questions", 0.5));

    @Test void excerptsMoveWithTheirSourcesEvenAsSegmentIdsAreReused() throws Exception {
        for (int capacity : new int[]{1, 2, 7, 8, 9, 17, 65}) {
            var rolling = stage(capacity, true);
            var full = stage(capacity, false);
            for (int i = 0; i < 500; i++) {
                String id = "s" + i % (capacity + 1);
                String text = "😀".repeat(i % 137) + i + switch (i % 7) {
                    case 0, 1 -> " CHECK secret?";
                    case 2, 3, 4 -> " check";
                    case 5 -> " secret？";
                    default -> " other";
                };
                var frame = new Frame.Transcript(text, i % 11 == 0 ? "caller" : "agent",
                        i, i + 1, true, 1, id, 0, "speaker");
                rolling.process(frame, ignored -> {});
                full.process(frame, ignored -> {});
                if (i % 41 < 20 || i % 41 == 40) assertEquals(full.evaluate(), rolling.evaluate());
            }
        }
    }

    @Test void aMovingWindowReusesSurvivingEvidenceWithoutMutatingEarlierReports() throws Exception {
        var processor = stage(12, true);
        processor.evaluate();
        for (int i = 0; i < 12; i++) append(processor, i);
        var first = processor.evaluate();
        var original = first.results().get(0).evidence();
        append(processor, 12);
        var second = processor.evaluate().results().get(0).evidence();
        for (int i = 0; i < 7; i++) assertSame(original.get(i + 1), second.get(i));
        assertEquals("s0", original.get(0).segmentId());
        assertEquals("s8", second.get(7).segmentId());
        assertThrows(UnsupportedOperationException.class, original::clear);
        for (int i = 13; i < 128; i++) append(processor, i);
        assertEquals("s116", processor.evaluate().results().get(0).evidence().get(0).segmentId());
        assertEquals("s0", original.get(0).segmentId());
    }

    @Test void anExpiredExcerptIsCollectibleBeforeTheNextEvaluation() throws Exception {
        var processor = stage(16, true);
        var old = prime(processor);
        append(processor, 16);
        for (int i = 0; i < 60 && !old.refersTo(null); i++) {
            System.gc();
            Thread.sleep(10);
        }
        assertTrue(old.refersTo(null), "a moving index retained an expired excerpt");
        Reference.reachabilityFence(processor);
    }

    private static WeakReference<Evidence> prime(ConversationEvaluatorProcessor processor) throws Exception {
        processor.evaluate();
        for (int i = 0; i < 16; i++) append(processor, i);
        return new WeakReference<>(processor.evaluate().results().get(0).evidence().get(0));
    }

    private static void append(ConversationEvaluatorProcessor processor, int i) throws Exception {
        processor.process(new Frame.Transcript("check " + i, "agent", i, i + 1, true,
                1, "s" + i, 0, "support"), ignored -> {});
    }

    private static ConversationEvaluatorProcessor stage(int capacity, boolean rolling) {
        return new ConversationEvaluatorProcessor("agent", RULES, capacity, 512, rolling, "evidence");
    }
}
