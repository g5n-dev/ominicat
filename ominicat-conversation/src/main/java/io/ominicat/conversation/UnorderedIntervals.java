package io.ominicat.conversation;

import java.util.HashMap;
import java.util.Map;

final class UnorderedIntervals {
    private final IntervalCoverage all = new IntervalCoverage();
    private final Map<String, IntervalCoverage> speakers = new HashMap<>();

    void add(Turn turn) {
        all.add(turn);
        speakers.computeIfAbsent(turn.speaker(), ignored -> new IntervalCoverage()).add(turn);
    }

    void remove(Turn turn) {
        all.remove(turn);
        var own = speakers.get(turn.speaker());
        own.remove(turn);
        if (own.isEmpty()) speakers.remove(turn.speaker());
    }

    ConversationMetrics metrics() {
        return ConversationMetrics.totals(all.duration(), all.speech(), speakers, IntervalCoverage::speech);
    }
}
