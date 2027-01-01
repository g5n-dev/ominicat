package io.ominicat.conversation;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class UnorderedIntervalsTest {
    @Test void additionsAndArbitraryDeletionsMatchIndependentMillisecondCoverage() {
        var rand = new Random(521037);
        for (long origin : List.of(0L, Long.MAX_VALUE - 1024)) {
            var index = new UnorderedIntervals();
            var retained = new ArrayList<Turn>();
            for (int i = 0; i < 4000; i++) {
                long start = origin + rand.nextInt(1025);
                long end = start + rand.nextInt(1 + (int) (origin + 1024 - start));
                if (i % 5 == 0) end = start;
                var turn = turn(i, "speaker-" + rand.nextInt(8), start, end);
                index.add(turn);
                retained.add(turn);
                check(index.metrics(), retained, origin);
                if (retained.size() == 129) {
                    index.remove(retained.remove(rand.nextInt(retained.size())));
                    check(index.metrics(), retained, origin);
                }
            }
            while (!retained.isEmpty()) {
                index.remove(retained.remove(rand.nextInt(retained.size())));
                check(index.metrics(), retained, origin);
            }
        }
    }

    private static void check(ConversationMetrics actual, List<Turn> retained, long origin) {
        BitSet all = new BitSet();
        Map<String, BitSet> own = new HashMap<>();
        long first = Long.MAX_VALUE;
        long last = 0;
        for (Turn turn : retained) {
            first = Math.min(first, turn.startMillis());
            last = Math.max(last, turn.endMillis());
            int a = (int) (turn.startMillis() - origin);
            int b = (int) (turn.endMillis() - origin);
            all.set(a, b);
            own.computeIfAbsent(turn.speaker(), key -> new BitSet()).set(a, b);
        }
        long duration = retained.isEmpty() ? 0 : last - first;
        Map<String, Long> speakers = new HashMap<>();
        own.forEach((name, bits) -> speakers.put(name, (long) bits.cardinality()));
        assertEquals(new ConversationMetrics(duration, all.cardinality(), duration - all.cardinality(), speakers), actual);
    }

    @Test void twoTracksEitherMergeInTimeOrderOrFallBackToAnIndependentFullSort() {
        var random = new Random(187334);
        for (int iteration = 0; iteration < 512; iteration++) {
            var turns = new ArrayList<Turn>();
            long origin = iteration % 2 == 0 ? 0 : Long.MAX_VALUE - 4096;
            long a = origin;
            long b = origin;
            for (int i = 0; i < 100; i++) {
                boolean left = random.nextBoolean();
                long start = left ? (a += random.nextInt(10)) : (b += random.nextInt(15));
                turns.add(turn(i, left ? "Aa" : "BB", start, start + random.nextInt(74)));
            }
            switch (iteration % 5) {
                case 0 -> turns.add(turn(100, "new", a + 500, a + 501));
                case 1 -> turns.add(turn(100, "Aa", origin, origin));
                case 2 -> turns.add(turn(100, "BB", origin, Long.MAX_VALUE));
                case 3 -> Collections.reverse(turns);
                default -> { }
            }
            var sorted = new ArrayList<>(turns);
            sorted.sort(java.util.Comparator.comparingLong(Turn::startMillis));
            var expected = ConversationMetrics.from(sorted);
            assertEquals(expected, ConversationMetrics.from(List.copyOf(turns)));
            assertEquals(expected, ConversationMetrics.from(new java.util.LinkedList<>(turns)));
        }
        var mono = List.of(turn(1, "a", 5, 10), turn(2, "a", 0, 8));
        assertEquals(new ConversationMetrics(10, 10, 0, Map.of("a", 10L)), ConversationMetrics.from(mono));
    }

    @Test void everySplitBitSharedEndpointsAndZeroDurationRetainTheExactOuterBounds() {
        var index = new UnorderedIntervals();
        var history = new ArrayList<Turn>();
        var random = new Random(41277);
        for (int i = 0; i < 63; i++) {
            long time = 1L << i;
            history.add(turn(3 * i, "a", 0, time));
            history.add(turn(3 * i + 1, "a", time, Long.MAX_VALUE));
            history.add(turn(3 * i + 2, "b", time, time));
        }
        history.add(turn(200, "b", Long.MAX_VALUE, Long.MAX_VALUE));
        history.forEach(index::add);
        var original = index.metrics();
        Collections.shuffle(history, random);
        while (!history.isEmpty()) {
            index.remove(history.remove(history.size() - 1));
            assertEquals(ConversationMetrics.from(history), index.metrics());
        }
        assertEquals(new ConversationMetrics(Long.MAX_VALUE, Long.MAX_VALUE, 0,
                Map.of("a", Long.MAX_VALUE, "b", 0L)), original);
    }

    @Test void tiedStartsEvictByArrivalAndBatchesCanSkipIntermediateReports() throws Exception {
        for (int capacity : List.of(64, 97, 256)) {
            var turns = new ArrayList<Turn>();
            var rule = PolicyRules.prohibitedPhrase("policy", "absent");
            var processor = new ConversationEvaluatorProcessor("caller", List.of(rule), capacity, 64, true);
            long origin = Long.MAX_VALUE - 1024;
            for (int i = 0; i < capacity * 4; i++) {
                // Equal timestamps have distinct speakers. Dropping any turn
                // other than the oldest is visible even when the union is unchanged.
                long start = origin + (i * 7 % 11);
                String id = "id" + (i % (capacity + 1));
                var frame = new Frame.Transcript("ok", "speaker" + i, start, start + (i * 13 % 51),
                        true, -1, id, 0, "party");
                processor.process(frame, ignored -> {});
                if (turns.size() == capacity) turns.remove(0);
                turns.add(Turn.from(frame));
                if (i < capacity - 3 || i % 6 == 2 || i % 23 >= 19 || (i >= capacity + 9 && i < capacity + 32)) continue;
                var result = processor.evaluate();
                check(result.metrics(), turns, origin);
                assertEquals(turns.size(), result.retainedTurns());
                assertSame(result, processor.evaluate());
                if (i == capacity + 3) processor.restore(processor.snapshot());
            }
            check(processor.evaluate().metrics(), turns, origin);
            processor.close();
        }
    }

    @Test void backfillWhileGrowingEvictingAndReturningToOrderedSpeechMatchesFullEvaluation() throws Exception {
        var rules = List.of(PolicyRules.requiredPhrase("hello", "hello"), PolicyRules.minimumQuestionRatio("q", .5));
        for (int capacity : List.of(63, 64, 65, 256)) {
            var index = new ConversationEvaluatorProcessor("a", rules, capacity, 80, true);
            var reference = new ConversationEvaluatorProcessor("a", rules, capacity, 80, false);
            for (int i = 0; i < 2304; i++) {
                // Disordered starts, complete recovery, a single late turn, then
                // prolonged disorder. A long gap between reports wraps the ring.
                long start = i < 480 || i >= 1400 ? 10L * (i ^ 5) : 10L * i;
                if (i == 860) start = 1;
                long end = i % 157 == 3 ? Long.MAX_VALUE : start + (i * 37 % 121);
                var input = new Frame.Transcript(i % 7 == 0 ? "hello?" : "no",
                        i % 2 == 0 ? "a" : "b", start, end, true, -1, "id-" + i, 0, "party");
                index.process(input, ignored -> {});
                reference.process(input, ignored -> {});
                if (i == 310 || i == 865 || i == 1501) index.restore(reference.snapshot());
                if (i >= 1620 && i < 2100) continue;
                var report = index.evaluate();
                assertEquals(reference.evaluate(), report);
                assertSame(report, index.evaluate());
            }
            assertEquals(reference.snapshot(), index.snapshot());
            index.close();
            reference.close();
        }
    }

    private static Turn turn(int id, String speaker, long start, long end) {
        return new Turn("text", speaker, start, end, -1, "s" + id, 0, "party");
    }
}
