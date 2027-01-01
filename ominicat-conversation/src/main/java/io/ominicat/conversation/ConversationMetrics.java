package io.ominicat.conversation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToLongFunction;

/** Interval-derived metrics over the retained window; these are not acoustic measurements. */
public record ConversationMetrics(long durationMillis, long speechMillis, long silenceMillis,
                                  Map<String, Long> speakerSpeechMillis) {
    static final Comparator<Turn> BY_START = (a, b) -> Long.compare(a.startMillis(), b.startMillis());

    public ConversationMetrics {
        speakerSpeechMillis = Map.copyOf(speakerSpeechMillis);
    }

    static ConversationMetrics from(List<Turn> turns) {
        if (turns.isEmpty()) {
            return new ConversationMetrics(0, 0, 0, Map.of());
        }
        List<Turn> ordered = turns;
        if (!chronological(turns)) {
            if (turns instanceof java.util.RandomAccess) {
                var merged = mergeTracks(turns);
                if (merged != null) return merged;
            }
            ordered = new ArrayList<>(turns);
            ordered.sort(BY_START);
        }
        return ordered(ordered);
    }

    /** Read a nonempty sequence in nondecreasing start order without copying it. */
    static ConversationMetrics ordered(List<Turn> ordered) {
        var all = new IntervalUnion();
        Map<String, IntervalUnion> bySpeaker = new LinkedHashMap<>();
        for (Turn turn : ordered) {
            all.include(turn);
            bySpeaker.computeIfAbsent(turn.speaker(), ignored -> new IntervalUnion()).include(turn);
        }
        long duration = all.end - ordered.get(0).startMillis();
        return totals(duration, all.duration, bySpeaker, union -> union.duration);
    }

    /** Freeze the current counters without building a second mutable map. */
    static <T> ConversationMetrics totals(long duration, long speech, Map<String, T> counters,
                                         ToLongFunction<T> millis) {
        return new ConversationMetrics(duration, speech, duration - speech, freeze(counters, millis));
    }

    private static <T> Map<String, Long> freeze(Map<String, T> counters, ToLongFunction<T> millis) {
        // Most sessions have one or two speakers. Neither needs an entry array.
        if (counters.size() == 1) {
            var only = counters.entrySet().iterator().next();
            return Map.of(only.getKey(), millis.applyAsLong(only.getValue()));
        }
        if (counters.size() == 2) {
            var pair = counters.entrySet().iterator();
            var a = pair.next();
            var b = pair.next();
            return Map.of(a.getKey(), millis.applyAsLong(a.getValue()), b.getKey(), millis.applyAsLong(b.getValue()));
        }
        // The local array receives only immutable String/Long entries.
        @SuppressWarnings("unchecked")
        Map.Entry<String, Long>[] entries = (Map.Entry<String, Long>[]) new Map.Entry<?, ?>[counters.size()];
        int i = 0;
        for (var counter : counters.entrySet()) {
            entries[i++] = Map.entry(counter.getKey(), millis.applyAsLong(counter.getValue()));
        }
        return Map.ofEntries(entries);
    }

    private static boolean chronological(List<Turn> turns) {
        long start = 0;
        for (Turn turn : turns) {
            if (turn.startMillis() < start) return false;
            start = turn.startMillis();
        }
        return true;
    }

    /**
     * Try a linear merge before sorting interleaved speaker timestamps. The two
     * cursors partition all turns by speaker. If there is a third speaker or a
     * timestamp goes backwards, discard the partial result and use a full sort.
     */
    static ConversationMetrics mergeTracks(List<Turn> turns) {
        int n = turns.size();
        String left = turns.get(0).speaker();
        int a = 0;
        int b = 1;
        while (b < n && turns.get(b).speaker().equals(left)) b++;
        if (b == n) return null;
        String right = turns.get(b).speaker();
        var all = new IntervalUnion();
        var first = new IntervalUnion();
        var second = new IntervalUnion();
        long origin = Math.min(turns.get(0).startMillis(), turns.get(b).startMillis());
        long previous = origin;
        while (a < n || b < n) {
            Turn next;
            if (b == n || a < n && turns.get(a).startMillis() <= turns.get(b).startMillis()) {
                next = turns.get(a++);
                first.include(next);
                while (a < n && !turns.get(a).speaker().equals(left)) a++;
            } else {
                next = turns.get(b++);
                if (!next.speaker().equals(right)) return null;
                second.include(next);
                while (b < n && turns.get(b).speaker().equals(left)) b++;
            }
            if (next.startMillis() < previous) return null;
            all.include(next);
            previous = next.startMillis();
        }
        long duration = all.end - origin;
        return new ConversationMetrics(duration, all.duration, duration - all.duration,
                Map.of(left, first.duration, right, second.duration));
    }

    /** Start times are nondecreasing, including within any speaker's subsequence. */
    private static final class IntervalUnion {
        private long end;
        private long duration;

        void include(Turn turn) {
            if (turn.endMillis() <= end) return;
            duration += turn.endMillis() - Math.max(end, turn.startMillis());
            end = turn.endMillis();
        }
    }
}
