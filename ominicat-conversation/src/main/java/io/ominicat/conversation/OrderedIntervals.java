package io.ominicat.conversation;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/** FIFO union for turns with nondecreasing starts, including nested intervals. */
final class OrderedIntervals {
    private final Total speech = new Total();
    private final Map<String, Total> speakers = new HashMap<>();

    static boolean follows(Turn previous, Turn next) {
        return previous.startMillis() <= next.startMillis();
    }

    void add(Turn turn) {
        speech.add(turn);
        speakers.computeIfAbsent(turn.speaker(), ignored -> new Total()).add(turn);
    }

    /** Remove the same immutable turn that entered first. */
    void remove(Turn turn) {
        speech.remove(turn);
        Total speaker = speakers.get(turn.speaker());
        speaker.remove(turn);
        if (speaker.count == 0) speakers.remove(turn.speaker());
    }

    ConversationMetrics metrics(long firstStart) {
        long duration = speech.end - firstStart;
        Map<String, Long> bySpeaker = new HashMap<>();
        speakers.forEach((speaker, total) -> bySpeaker.put(speaker, total.millis));
        return new ConversationMetrics(duration, speech.millis, duration - speech.millis, bySpeaker);
    }

    private static final class Total {
        private int count;
        private Turn last;
        private long end;
        private long millis;
        private ArrayDeque<Overlap> overlaps;
        private ArrayDeque<Overlap> open;

        void add(Turn turn) {
            // Pending enclosing intervals have strictly decreasing ends. Once
            // one still contains this turn, every outer interval already
            // counted it as part of that inner interval. Each is popped once.
            if (open != null) {
                while (!open.isEmpty() && open.getLast().include(turn)) open.removeLast();
            }
            if (last != null && turn.startMillis() < last.endMillis()) {
                var overlap = new Overlap(last);
                if (overlaps == null) overlaps = new ArrayDeque<>();
                overlaps.addLast(overlap);
                if (!overlap.include(turn)) {
                    if (open == null) open = new ArrayDeque<>();
                    open.addLast(overlap);
                }
            }
            millis += Math.max(0, turn.endMillis() - Math.max(end, turn.startMillis()));
            end = Math.max(end, turn.endMillis());
            last = turn;
            count++;
        }

        void remove(Turn turn) {
            long lost = turn.endMillis() - turn.startMillis();
            if (overlaps != null && !overlaps.isEmpty() && overlaps.getFirst().owner == turn) {
                var overlap = overlaps.removeFirst();
                lost -= overlap.covered;
                // If no later turn reached this end, the greatest remaining
                // end is the furthest one seen inside the expiring interval.
                if (open != null && open.peekFirst() == overlap) end = open.removeFirst().reach;
            }
            millis -= lost;
            if (--count == 0) {
                end = 0;
                last = null;
            }
        }
    }

    /** Union of subsequent turns clipped to one earlier turn. */
    private static final class Overlap {
        private final Turn owner;
        private long reach;
        private long covered;

        Overlap(Turn owner) { this.owner = owner; }

        boolean include(Turn turn) {
            long stop = Math.min(owner.endMillis(), turn.endMillis());
            covered += Math.max(0, stop - Math.max(reach, turn.startMillis()));
            reach = Math.max(reach, stop);
            return reach == owner.endMillis();
        }
    }
}
