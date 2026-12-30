package io.ominicat.conversation;

import static io.ominicat.conversation.RuleResult.Status.*;
import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import io.ominicat.core.WorkerThreads;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class PolicyScanTest {
    @Test void speakerAndLiteralEvidenceAgreeWithAFullScanInArrivalOrder() throws Exception {
        Random random = new Random(0x542eed);
        for (String phrase : List.of("hello", "a.*b", "X\\E[y]", "K", "𐐀", "请确认")) {
            PolicyRule required = PolicyRules.requiredPhrase("required", phrase);
            PolicyRule prohibited = PolicyRules.prohibitedPhrase("prohibited", phrase);
            Pattern literal = Pattern.compile(phrase, Pattern.LITERAL | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            for (int sample = 0; sample < 48; sample++) {
                var turns = new ArrayList<Turn>();
                int n = random.nextInt(200);
                for (int i = 0; i < n; i++) {
                    String speaker = random.nextBoolean() ? "caller" : "agent";
                    String word = switch (random.nextInt(5)) {
                        case 0 -> phrase;
                        case 1 -> phrase.toLowerCase(java.util.Locale.ROOT);
                        case 2 -> "HELLO aZZb K 𐐨";
                        default -> "无";
                    };
                    long start = random.nextInt(1000);
                    turns.add(new Turn("x".repeat(random.nextInt(250)) + word + "😀".repeat(i % 70),
                            speaker, start, start + 8, 1, "s-" + i, 0, "role-" + (i % 3)));
                }
                var snapshot = new ConversationSnapshot(turns, 4, ConversationMetrics.from(turns));
                for (String speaker : List.of("agent", "caller", "missing")) {
                    List<Turn> selected = snapshot.turnsBySpeaker(speaker);
                    List<Evidence> matches = new ArrayList<>();
                    for (Turn turn : selected) {
                        var matcher = literal.matcher(turn.text());
                        if (matcher.find()) matches.add(Evidence.around(turn, matcher.start()));
                    }
                    List<Evidence> first = matches.subList(0, Math.min(matches.size(), 8));
                    for (boolean mustFind : List.of(true, false)) {
                        RuleResult actual = (mustFind ? required : prohibited).evaluate(snapshot, speaker);
                        assertEquals(first, actual.evidence());
                        boolean pass = mustFind == !matches.isEmpty();
                        assertEquals(selected.isEmpty() ? NOT_APPLICABLE : pass ? PASS : FAIL, actual.status());
                        assertEquals(selected.isEmpty() ? null : pass ? 1.0 : 0.0, actual.score());
                    }
                }
            }
        }
    }

    @Test void sharedRuleUsesIndependentMatcherStateAcrossSessions() throws Exception {
        PolicyRule shared = PolicyRules.requiredPhrase("shared", "case");
        var start = new CountDownLatch(1);
        try (var workers = WorkerThreads.executor("policy-test-", 4)) {
            var tasks = new ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 4; i++) {
                int id = i;
                tasks.add(workers.submit(() -> {
                    var window = new ConversationWindow(32);
                    for (int n = 0; n < 32; n++) {
                        window.add(turn(n, n == 31 ? "case-" + id : "wait"));
                    }
                    var snapshot = window.snapshot();
                    assertTrue(start.await(3, TimeUnit.SECONDS));
                    for (int n = 0; n < 1000; n++) {
                        var result = shared.evaluate(snapshot, "agent");
                        assertEquals("case-" + id, result.evidence().get(0).excerpt());
                    }
                    return null;
                }));
            }
            start.countDown();
            for (var task : tasks) task.get(5, TimeUnit.SECONDS);
        }
    }

    @Test void ratioMustScanPastEightExamplesAndKeepTheEstablishedExcerptPosition() throws Exception {
        var window = new ConversationWindow(100);
        for (int i = 0; i < 20; i++) {
            String text = i < 9 ? "? " + "a".repeat(220) + "？" : "statement";
            window.add(turn(i, text));
        }
        var snapshot = window.snapshot();
        RuleResult result = PolicyRules.minimumQuestionRatio("questions", 0.5).evaluate(snapshot, "agent");
        assertEquals(FAIL, result.status());
        assertEquals(0.9, result.score());
        assertEquals(8, result.evidence().size());
        for (int i = 0; i < 8; i++) {
            assertEquals(Evidence.around(snapshot.turns().get(i), 222), result.evidence().get(i));
        }
        assertEquals(PASS, PolicyRules.minimumQuestionRatio("questions", 0.45).evaluate(snapshot, "agent").status());
        assertEquals(NOT_APPLICABLE, PolicyRules.minimumQuestionRatio("questions", 0)
                .evaluate(snapshot, "other").status());
    }

    @Test void metricsHandleZeroLengthsEqualStartsAndTheLongBoundaryWithoutReorderingEvidence() {
        long end = Long.MAX_VALUE;
        var turns = List.of(new Turn("last", "a", end - 4, end, -1),
                new Turn("point", "b", 0, 0, -1), new Turn("outer", "a", 1, end - 2, -1),
                new Turn("overlap", "c", 1, 10, -1), new Turn("inner", "a", 2, 10, -1));
        var snapshot = new ConversationSnapshot(turns, 0, ConversationMetrics.from(turns));
        assertEquals(new ConversationMetrics(end, end - 1, 1, Map.of("a", end - 1, "b", 0L, "c", 9L)),
                snapshot.metrics());
        assertEquals("last", snapshot.turns().get(0).text());
        assertEquals(snapshot, new ConversationWindow(5, 16, snapshot).snapshot());
    }

    @Test void snapshotIsSharedOnlyWhileFactsAndEvictionCountAreUnchanged() {
        var window = new ConversationWindow(1);
        var empty = window.snapshot();
        window.add(turn(1, "one"));
        var first = window.snapshot();
        assertNotSame(empty, first);
        assertFalse(window.add(turn(1, "one")));
        assertFalse(window.add(new Frame.Transcript("ignored", "agent", 2, 3, false, -1)));
        assertThrows(IllegalArgumentException.class, () -> window.add(turn(1, "conflict")));
        assertSame(first, window.snapshot());
        assertThrows(UnsupportedOperationException.class, () -> first.turns().clear());
        assertThrows(UnsupportedOperationException.class, () -> first.metrics().speakerSpeechMillis().clear());
        window.add(turn(2, "two"));
        var second = window.snapshot();
        assertEquals(1, second.evictedTurns());
        assertEquals("one", first.turns().get(0).text());
        assertEquals("two", second.turns().get(0).text());
        assertThrows(IllegalArgumentException.class, () ->
                window.restore(new ConversationSnapshot(first.turns(), 7, empty.metrics())));
        assertSame(second, window.snapshot());
        window.reset();
        assertEquals(empty, window.snapshot());
        window.restore(second);
        assertEquals(second, window.snapshot());
        assertFalse(window.add(turn(2, "two")));
        assertTrue(window.add(turn(1, "one")));
        assertEquals(2, window.snapshot().evictedTurns());
    }

    @Test void customRulesStillRunAtEveryBoundaryIncludingAfterFailure() throws Exception {
        List<ConversationSnapshot> inputs = new ArrayList<>();
        PolicyRule rule = (snapshot, speaker) -> {
            inputs.add(snapshot);
            if (inputs.size() == 2) throw new IllegalStateException("retry");
            return new RuleResult("external", PASS, 1.0, "call " + inputs.size(), List.of());
        };
        var evaluator = new ConversationEvaluatorProcessor("agent", List.of(rule), 1);
        evaluator.process(turn(1, "hello"), ignored -> { });
        assertEquals("call 1", evaluator.evaluate().results().get(0).explanation());
        assertThrows(IllegalStateException.class, evaluator::evaluate);
        assertEquals("call 3", evaluator.evaluate().results().get(0).explanation());
        assertSame(inputs.get(0), inputs.get(2));
    }

    private static Frame.Transcript turn(int id, String text) {
        return new Frame.Transcript(text, "agent", id, id + 1, true, -1, "s-" + id, 0, "staff");
    }
}
