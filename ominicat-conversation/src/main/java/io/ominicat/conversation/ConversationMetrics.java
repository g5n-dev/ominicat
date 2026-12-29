package io.ominicat.conversation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Interval-derived metrics over the retained window; these are not acoustic measurements. */
public record ConversationMetrics(long durationMillis, long speechMillis, long silenceMillis,
                                  Map<String, Long> speakerSpeechMillis) {
    public ConversationMetrics {
        speakerSpeechMillis = Map.copyOf(speakerSpeechMillis);
    }

    static ConversationMetrics from(List<Turn> turns) {
        if (turns.isEmpty()) {
            return new ConversationMetrics(0, 0, 0, Map.of());
        }
        List<Turn> ordered = chronological(turns);
        var all = new IntervalUnion();
        Map<String, IntervalUnion> bySpeaker = new LinkedHashMap<>();
        for (Turn turn : ordered) {
            all.include(turn);
            bySpeaker.computeIfAbsent(turn.speaker(), ignored -> new IntervalUnion()).include(turn);
        }
        long duration = all.end - ordered.get(0).startMillis();
        Map<String, Long> perSpeaker = new LinkedHashMap<>();
        bySpeaker.forEach((speaker, union) -> perSpeaker.put(speaker, union.duration));
        return new ConversationMetrics(duration, all.duration, duration - all.duration, perSpeaker);
    }

    private static List<Turn> chronological(List<Turn> turns) {
        long start = 0;
        for (Turn turn : turns) {
            if (turn.startMillis() < start) {
                var copy = new ArrayList<>(turns);
                copy.sort(Comparator.comparingLong(Turn::startMillis));
                return copy;
            }
            start = turn.startMillis();
        }
        return turns;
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
