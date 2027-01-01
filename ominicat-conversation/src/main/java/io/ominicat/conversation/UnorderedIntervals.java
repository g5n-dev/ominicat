package io.ominicat.conversation;

import java.util.HashMap;
import java.util.Map;

final class UnorderedIntervals {
    private final IntervalCoverage all = new IntervalCoverage();
    private final Map<String, IntervalCoverage> speakers = new HashMap<>();
    private Map<String, Long> previous;

    void add(Turn turn) {
        previous = null;
        all.add(turn);
        speakers.computeIfAbsent(turn.speaker(), ignored -> new IntervalCoverage()).add(turn);
    }

    void remove(Turn turn) {
        previous = null;
        all.remove(turn);
        var own = speakers.get(turn.speaker());
        own.remove(turn);
        if (own.isEmpty()) speakers.remove(turn.speaker());
    }

    void replace(Turn expired, Turn added) {
        if (!expired.speaker().equals(added.speaker())) {
            remove(expired);
            add(added);
            return;
        }
        all.remove(expired);
        all.add(added);
        var own = speakers.get(added.speaker());
        long before = own.speech();
        own.remove(expired);
        own.add(added);
        if (before != own.speech()) previous = null;
    }

    ConversationMetrics metrics() {
        // The outer range and the union across speakers can still change
        // even if a replacement leaves that speaker's duration unchanged.
        if (previous == null) {
            var measured = ConversationMetrics.totals(all.duration(), all.speech(), speakers, IntervalCoverage::speech);
            previous = measured.speakerSpeechMillis();
            return measured;
        }
        long duration = all.duration();
        long speech = all.speech();
        return new ConversationMetrics(duration, speech, duration - speech, previous);
    }
}
