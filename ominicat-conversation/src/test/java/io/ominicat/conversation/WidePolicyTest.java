package io.ominicat.conversation;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class WidePolicyTest {
    private static final String LONG = "abCDefg-hiJKLM-0123456789";
    private static final String DECORATION = "中😀".repeat(70);

    @Test void everySimpleFoldToAsciiIsStillACandidateInTheSignBit() {
        assertFalse(TurnCandidates.supports(""));
        assertFalse(TurnCandidates.supports("a"));
        assertFalse(TurnCandidates.supports("x😀"));
        assertTrue(TurnCandidates.supports("中A😀"));
        var input = new StringBuilder();
        var literals = new ArrayList<String>();
        for (int code = 0; code <= Character.MAX_VALUE; code++) {
            char folded = Character.toLowerCase(Character.toUpperCase((char) code));
            if (folded < 128) {
                input.append('中').append((char) code).append('x');
                literals.add("中" + folded + "x");
            }
        }
        var window = new ConversationWindow(65);
        for (int i = 0; i < 65; i++) {
            String text = i == 64 ? "other" : input.toString();
            var turn = new Frame.Transcript(text, i < 63 ? "other" : "agent", i, i + 1, true, 1, "t" + i, 0, "test");
            assertTrue(window.add(turn));
        }
        var filter = new TurnCandidates();
        assertEquals(64, filter.collect(window, "agent", 0));
        for (String literal : literals) assertEquals(Long.MIN_VALUE, filter.candidates(literal));
        assertEquals(65, filter.collect(window, "agent", 64));
        assertEquals(1, filter.candidates("other"));
        for (String literal : literals) assertEquals(0, filter.candidates(literal) & Long.MIN_VALUE);
    }

    @Test void everyBlockBoundaryAndNinthHitSurviveEvictionAndRestore() throws Exception {
        var policies = rules(129);
        var indexed = evaluator(policies, 193, true);
        var reference = reference(policies, 193);
        for (int i = 0; i < 650; i++) {
            int position = i % 193;
            // The initial eight hits span three blocks. The ninth must appear
            // when turn zero expires, even if no new turn matches.
            String value = switch (position) {
                case 0, 7, 62, 63, 64, 65, 127, 128, 192 -> DECORATION + "ſİK?" + DECORATION + "sik";
                case 1 -> "Sik";
                case 2 -> LONG.toLowerCase(java.util.Locale.ROOT);
                case 3 -> LONG.substring(0, 16) + "mismatch";
                case 4 -> "sıK 确认订单";
                default -> "neutral tick " + i;
            };
            String speaker = position == 1 || position == 4 ? "other" : "agent";
            append(indexed, reference, i, speaker, value);
            if (i < 192 || i > 389 && i < 621) continue;
            EvaluationFrame actual = indexed.evaluate();
            assertEquals(reference.evaluate(), actual, "turn " + i);
            if (i == 193) {
                List<Evidence> hits = actual.results().get(0).evidence();
                assertEquals("t7", hits.get(0).segmentId());
                assertEquals("t192", hits.get(7).segmentId());
            }
            if (i == 201 || i == 389) indexed.restore(reference.snapshot());
        }
    }

    @Test void aFullScanResolvesFoldEquivalentsPrefixCollisionsAndOverlappingLiterals() throws Exception {
        var random = new Random(0x87B2);
        String[] tokens = {"", "ab", "foo", "foofoo", "FOO", "foo!".repeat(8), "确认订单", "\ud800", "\udc00", "订单 #1",
                "sIk", "SıK", "ſİK", "法语École", "?", "？", LONG, LONG.substring(0, 16), "aB!", "中AſiK", "ab😀"};
        for (int size : new int[]{31, 32, 63, 64, 65, 129, 256}) {
            for (boolean moving : List.of(false, true)) {
                var policies = rules(70);
                var actual = evaluator(policies, size, moving);
                var expected = reference(policies, size);
                for (int i = 0; i < size * 3; i++) {
                    StringBuilder text = new StringBuilder();
                    for (int j = 0; j < 5; j++) text.append(tokens[random.nextInt(tokens.length)]);
                    append(actual, expected, i, random.nextInt(4) == 0 ? "other" : "agent", text.toString());
                    if (i < size - 1 || i != size - 1 && i % 41 != 0) continue;
                    assertEquals(expected.evaluate(), actual.evaluate(), "size " + size + " turn " + i);
                    if (i % 2 == 0) actual.restore(expected.snapshot());
                    assertEquals(expected.evaluate(), actual.evaluate());
                }
            }
        }
    }

    @Test void sharedStartsKeepEachTurnAndResumeAfterTheEighthSelectedSpeaker() throws Exception {
        for (boolean moving : List.of(true, false)) {
            var policies = rules(70);
            var actual = evaluator(policies, 128, moving);
            var expected = reference(policies, 128);
            for (int i = 0; i < 150; i++) {
                // Eighth target at bit 63, ninth at the start of the next block.
                String speaker = i >= 7 && i < 63 ? "other" : "agent";
                String text = "ſİK " + DECORATION + "sik 确认订单 #1 ab😀 " + i + (i % 3 == 0 ? "?" : "");
                append(actual, expected, i, speaker, text);
                if (i < 127) continue;
                var report = actual.evaluate();
                assertEquals(expected.evaluate(), report, "turn " + i);
                var hits = report.results().get(0).evidence();
                assertEquals(8, hits.size());
                assertTrue(hits.get(0).excerpt().startsWith("ſİK"));
                if (i == 127) assertEquals("t63", hits.get(7).segmentId());
                if (i == 128) assertEquals("t64", hits.get(7).segmentId());
                if (i == 130) actual.restore(expected.snapshot());
            }
        }
    }

    @Test void truncationOrDifferentLowSurrogatesCannotCreateAnIsolatedHighSurrogateHit() throws Exception {
        var policies = rules(32);
        policies.add(PolicyRules.prohibitedPhrase("unpaired", "ab\ud83d"));
        for (int padding : List.of(0, 1021, 1022)) {
            var actual = evaluator(policies, 64, true);
            var expected = reference(policies, 64);
            for (int i = 0; i < 64; i++) {
                String suffix = i == 10 ? "\ud83d" : (i % 2 == 0 ? "😀" : "😁");
                append(actual, expected, i, "agent", "x".repeat(padding) + "ab" + suffix);
            }
            assertEquals(expected.evaluate(), actual.evaluate());
            assertEquals(List.of("t10"), actual.evaluate().results().get(32).evidence().stream()
                    .map(Evidence::segmentId).toList());
        }
    }

    @Test void sharingNeedsAllEightTargetsAndNeverCrossesTheFirstBlock() {
        var window = new ConversationWindow(80);
        String start = "a".repeat(1021) + "ab";
        for (int i = 0; i < 65; i++) {
            String speaker = i < 7 || i == 64 ? "agent" : "other";
            window.add(new Frame.Transcript(start + "😀", speaker, i, i + 1, true, 1));
        }
        assertNull(TurnCandidates.sharedPrefix(window, "agent", 8));
        var prefix = TurnCandidates.sharedPrefix(window, "other", 8);
        assertEquals(start, prefix.text());
        assertEquals(0xffL << 7, prefix.turns());
    }

    private static List<PolicyRule> rules(int count) {
        var list = new ArrayList<PolicyRule>();
        list.add(PolicyRules.requiredPhrase("fold", "sik"));
        list.add(PolicyRules.prohibitedPhrase("unicode", "École"));
        list.add(PolicyRules.requiredPhrase("order", "确认订单"));
        list.add(PolicyRules.prohibitedPhrase("mixed", "订单 #1"));
        list.add(PolicyRules.requiredPhrase("mixed-fold", "中aSİk"));
        list.add(PolicyRules.requiredPhrase("mixed-emoji", "ab😀"));
        list.add(PolicyRules.requiredPhrase("short", "ab"));
        list.add(PolicyRules.requiredPhrase("long", LONG));
        list.add(PolicyRules.prohibitedPhrase("punctuation", "ab!"));
        list.add(PolicyRules.minimumQuestionRatio("questions", 0.5));
        while (list.size() < count) {
            int i = list.size();
            String phrase = switch (i % 8) {
                case 0 -> "Foofoo";
                case 1 -> "tick " + i;
                case 2 -> "foo!";
                default -> "missing-" + i;
            };
            list.add(PolicyRules.prohibitedPhrase("p" + i, phrase));
        }
        return list;
    }

    private static ConversationEvaluatorProcessor evaluator(List<PolicyRule> rules, int size, boolean moving) {
        return new ConversationEvaluatorProcessor("agent", rules, size, 8192, moving);
    }

    private static ConversationEvaluatorProcessor reference(List<PolicyRule> policies, int size) {
        // Wrappers call each standalone rule on the immutable snapshot.
        return evaluator(policies.stream().map(rule -> (PolicyRule) rule::evaluate).toList(), size, true);
    }

    private static void append(ConversationEvaluatorProcessor actual, ConversationEvaluatorProcessor expected,
                               int i, String speaker, String value) throws Exception {
        var input = new Frame.Transcript(value, speaker, i * 5L, i * 5L + 8, true, 1, "t" + i, 0, "speaker");
        actual.process(input, output -> assertSame(input, output));
        expected.process(input, output -> assertSame(input, output));
    }
}
