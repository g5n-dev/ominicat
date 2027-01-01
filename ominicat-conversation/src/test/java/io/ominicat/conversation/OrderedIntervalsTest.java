package io.ominicat.conversation;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class OrderedIntervalsTest {
    @Test void aGapDoesNotConsumeTheNextOverlapAndNestingCannotStealASuccessor() {
        var index = new OrderedIntervals();
        var retained = new ArrayDeque<Turn>();
        int i = 0;
        for (int[] span : List.of(new int[]{0, 2}, new int[]{2, 2}, new int[]{4, 12},
                new int[]{4, 12}, new int[]{8, 32}, new int[]{8, 14}, new int[]{10, 17},
                new int[]{14, 20}, new int[]{21, 22}, new int[]{30, 37}, new int[]{32, 37},
                new int[]{37, 40}, new int[]{39, 39}, new int[]{39, 44})) {
            var next = turn(i, span[0], span[1], i % 3 == 0 ? "a" : "b");
            i++;
            retained.addLast(next);
            index.add(next);
            check(index, retained);
        }
        while (!retained.isEmpty()) {
            index.remove(retained.removeFirst());
            check(index, retained);
        }
    }

    @Test void mixedGapsOverlapsAndTiesMatchMillisecondCoverageAtEveryEviction() {
        var random = new Random(0x2e9df32);
        for (int capacity : List.of(1, 2, 3, 17, 128)) {
            var intervals = new OrderedIntervals();
            var retained = new ArrayDeque<Turn>();
            long start = 0;
            long end = 0;
            for (int i = 0; i < 3000; i++) {
                if (retained.size() == capacity) intervals.remove(retained.removeFirst());
                start += random.nextInt(8);
                end = i % 97 == 0 ? start + 500 : start + random.nextInt(30);
                if (i % 3 == 0 && !retained.isEmpty()) end = Math.max(end, retained.getLast().endMillis());
                Turn turn = turn(i, start, end, "speaker-" + random.nextInt(4));
                if (!retained.isEmpty()) assertTrue(OrderedIntervals.follows(retained.getLast(), turn));
                intervals.add(turn);
                retained.addLast(turn);
                check(intervals, retained);
            }
            while (!retained.isEmpty()) {
                intervals.remove(retained.removeFirst());
                check(intervals, retained);
            }
        }
    }

    private static void check(OrderedIntervals intervals, ArrayDeque<Turn> retained) {
        BitSet all = new BitSet();
        Map<String, BitSet> speakers = new HashMap<>();
        long origin = retained.isEmpty() ? 0 : retained.getFirst().startMillis();
        long duration = 0;
        for (Turn turn : retained) {
            int begin = Math.toIntExact(turn.startMillis() - origin);
            int end = Math.toIntExact(turn.endMillis() - origin);
            duration = Math.max(duration, end);
            all.set(begin, end);
            speakers.computeIfAbsent(turn.speaker(), ignored -> new BitSet()).set(begin, end);
        }
        Map<String, Long> speech = new HashMap<>();
        speakers.forEach((name, times) -> speech.put(name, (long) times.cardinality()));
        assertEquals(new ConversationMetrics(duration, all.cardinality(), duration - all.cardinality(), speech),
                intervals.metrics(origin));
    }

    @Test void nestedIntervalsAndReorderedStartsMatchFullUnionThroughEvictionAndRestore() throws Exception {
        for (int capacity : List.of(1, 2, 5, 32)) {
            var rules = List.of(PolicyRules.requiredPhrase("yes", "yes"), PolicyRules.minimumQuestionRatio("q", .5));
            var stage = new ConversationEvaluatorProcessor("a", rules, capacity, 80, true);
            var reference = new ConversationEvaluatorProcessor("a", rules, capacity, 80, false);
            var random = new Random(8495);
            for (int i = 0; i < 1000; i++) {
                long start = i % 41 == 7 ? 0 : i * 3L;
                long end = i % 43 == 9 ? Long.MAX_VALUE : start + 16;
                var input = new Frame.Transcript("yes?", random.nextBoolean() ? "a" : "b",
                        start, end, true, -1, "id-" + i, 0, "participant");
                stage.process(input, ignored -> {});
                reference.process(input, ignored -> {});
                if (i % 127 == 33) stage.restore(reference.snapshot());
                if (i % 3 != 2) assertEquals(reference.evaluate(), stage.evaluate());
            }
        }
    }

    @Test void longEndpointsAndZeroLengthSpeakersStayExact() {
        var a = turn(1, 0, Long.MAX_VALUE, "a");
        var b = turn(2, 0, Long.MAX_VALUE, "a");
        var c = turn(3, Long.MAX_VALUE, Long.MAX_VALUE, "b");
        assertTrue(OrderedIntervals.follows(a, turn(4, 1, 5, "b")));
        assertFalse(OrderedIntervals.follows(c, a));
        var intervals = new OrderedIntervals();
        intervals.add(a);
        intervals.add(b);
        intervals.add(c);
        for (Turn turn : List.of(a, b)) {
            assertEquals(new ConversationMetrics(Long.MAX_VALUE, Long.MAX_VALUE, 0,
                    Map.of("a", Long.MAX_VALUE, "b", 0L)), intervals.metrics(0));
            intervals.remove(turn);
        }
        assertEquals(new ConversationMetrics(0, 0, 0, Map.of("b", 0L)), intervals.metrics(Long.MAX_VALUE));
        intervals.remove(c);
        assertEquals(new ConversationMetrics(0, 0, 0, Map.of()), intervals.metrics(0));
    }

    @Test void manyShortTurnsInsideOneUtteranceRevealDisjointGapsWhenItLeaves() {
        var intervals = new OrderedIntervals();
        var retained = new ArrayDeque<Turn>();
        int i = 0;
        for (int end : List.of(80, 60, 4, 9, 40, 18, 30, 24, 50, 52, 72, 74)) {
            Turn turn = turn(i, 2L * i, end, "agent");
            intervals.add(turn);
            retained.add(turn);
            check(intervals, retained);
            i++;
        }
        while (!retained.isEmpty()) {
            intervals.remove(retained.removeFirst());
            check(intervals, retained);
        }
    }

    @Test void aSingleSuccessorCanCloseTheWholeBoundedNestingStack() {
        var intervals = new OrderedIntervals();
        var retained = new ArrayDeque<Turn>();
        for (int i = 0; i < 9999; i++) {
            var t = turn(i, i, 20000 - i, "a");
            intervals.add(t);
            retained.add(t);
        }
        var last = turn(9999, 9999, 20000, "a");
        intervals.add(last);
        retained.add(last);
        while (!retained.isEmpty()) {
            long origin = retained.getFirst().startMillis();
            long span = 20000 - origin;
            assertEquals(new ConversationMetrics(span, span, 0, Map.of("a", span)), intervals.metrics(origin));
            intervals.remove(retained.removeFirst());
        }
    }

    @Test void speakerTotalsAreOwnedByTheReportAcrossEvictionAndNameReuse() {
        var intervals = new OrderedIntervals();
        var names = List.of("Aa", "BB", "AaAa", "BBBB", "Bb", "c", "d", "e", "f");
        var retained = new ArrayDeque<Turn>();
        var snapshots = new java.util.ArrayList<ConversationMetrics>();
        var expected = new HashMap<String, Long>();
        int i = 0;
        for (String name : names) {
            Turn item = turn(++i, i * 1000L, i * 1000L + 220 + i, name);
            retained.addLast(item);
            intervals.add(item);
            expected.put(name, 220L + i);
            var metrics = intervals.metrics(1000);
            assertEquals(expected, metrics.speakerSpeechMillis());
            assertThrows(UnsupportedOperationException.class, () -> metrics.speakerSpeechMillis().clear());
            snapshots.add(metrics);
        }
        while (!retained.isEmpty()) {
            intervals.remove(retained.removeFirst());
            check(intervals, retained);
        }
        intervals.add(turn(++i, 0, 0, names.get(0)));
        assertEquals(Map.of("Aa", 0L), intervals.metrics(0).speakerSpeechMillis());
        for (int j = 0; j < names.size(); j++) {
            var old = snapshots.get(j).speakerSpeechMillis();
            assertEquals(j + 1, old.size());
            for (int k = 0; k <= j; k++) assertEquals(221L + k, old.get(names.get(k)));
        }
    }

    private static Turn turn(int id, long start, long end, String speaker) {
        return new Turn("yes?", speaker, start, end, -1, "id-" + id, 0, "participant");
    }
}
