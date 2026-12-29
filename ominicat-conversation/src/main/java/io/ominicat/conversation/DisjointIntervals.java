package io.ominicat.conversation;

import java.util.HashMap;
import java.util.Map;

/** Additive durations only for disjoint turns. Keep speakers with zero-duration turns. */
final class DisjointIntervals {
    private static final class Total {
        int count;
        long millis;
    }

    private final Map<String, Total> speakers = new HashMap<>();
    private long speech;

    void add(Turn turn) {
        Total total = speakers.computeIfAbsent(turn.speaker(), ignored -> new Total());
        total.count++;
        long duration = turn.endMillis() - turn.startMillis();
        total.millis += duration;
        speech += duration;
    }

    void remove(Turn turn) {
        Total total = speakers.get(turn.speaker());
        long duration = turn.endMillis() - turn.startMillis();
        speech -= duration;
        total.millis -= duration;
        if (--total.count == 0) speakers.remove(turn.speaker());
    }

    ConversationMetrics metrics(long duration) {
        Map<String, Long> bySpeaker = new HashMap<>();
        speakers.forEach((speaker, total) -> bySpeaker.put(speaker, total.millis));
        return new ConversationMetrics(duration, speech, duration - speech, bySpeaker);
    }
}
