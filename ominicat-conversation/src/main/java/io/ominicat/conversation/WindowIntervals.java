package io.ominicat.conversation;

import java.util.ArrayList;
import java.util.Comparator;

/** The window owns arrival order. This projection computes durations in timestamp order. */
final class WindowIntervals {
    private static final int MIN_REORDERED_SIZE = 64;
    private static final int BACKFILL_STEPS = 32;
    private static final int INITIAL_SCANS = 8;

    private final ConversationWindow window;
    private int inversions;
    private OrderedIntervals ordered;
    private UnorderedIntervals unordered;
    private int covered;
    private int reorderedReports;
    private Scan scan;

    WindowIntervals(ConversationWindow window) {
        this.window = window;
        if (window.size() > 0) ordered = new OrderedIntervals();
    }

    /** The oldest turn has already left the ring when its replacement arrives. */
    void include(int index, Turn turn, Turn expired) {
        if (index > 0 && !OrderedIntervals.follows(window.turn(index - 1), turn)) {
            inversions++;
            ordered = null;
        } else if (ordered != null) {
            if (expired != null) ordered.remove(expired);
            ordered.add(turn);
            return;
        }
        if (expired != null && index > 0 && !OrderedIntervals.follows(expired, window.turn(0))) inversions--;
        if (inversions == 0) {
            reorderedReports = covered = 0;
            unordered = null;
            scan = null;
            return;
        }
        if (scan != null && !scan.update(expired, turn)) scan = null;
        if (unordered == null) return;
        // The partially built index covers a suffix. Only a complete one
        // contains the oldest turn when a full window evicts it.
        if (expired != null && covered == window.size()) {
            unordered.replace(expired, turn);
        } else {
            unordered.add(turn);
            covered++;
        }
    }

    ConversationMetrics metrics() {
        int size = window.size();
        if (inversions > 0) return reordered(size);
        if (size == 0) return window.snapshot().metrics();
        if (ordered == null) {
            ordered = new OrderedIntervals();
            for (int i = 0; i < size; i++) ordered.add(window.turn(i));
        }
        return ordered.metrics(window.turn(0).startMillis());
    }

    private ConversationMetrics reordered(int size) {
        if (unordered == null) {
            if (size < MIN_REORDERED_SIZE) return window.snapshot().metrics();
            if (++reorderedReports <= INITIAL_SCANS) return scanWindow();
            unordered = new UnorderedIntervals();
        }
        if (covered < size) {
            int quota = (size + BACKFILL_STEPS - 1) / BACKFILL_STEPS;
            int target = Math.min(size, covered + quota);
            while (covered < target) {
                unordered.add(window.turn(size - covered - 1));
                covered++;
            }
            if (covered < size) return scanWindow();
        }
        scan = null;
        return unordered.metrics();
    }

    private ConversationMetrics scanWindow() {
        if (scan == null) {
            var fresh = new Scan(window);
            if (reorderedReports == 1) {
                var merged = ConversationMetrics.mergeTracks(fresh.turns);
                if (merged != null) return merged;
            }
            fresh.turns.sort(Scan.ORDER);
            scan = fresh;
        }
        return scan.metrics();
    }

    /** Reuse timestamp order only between consecutive reports during backfill. */
    private static final class Scan {
        private static final Comparator<Turn> ORDER = Comparator.comparingLong(Turn::startMillis);
        private final ArrayList<Turn> turns;
        private int changes;

        Scan(ConversationWindow window) {
            turns = new ArrayList<>(window.size());
            for (int i = 0; i < window.size(); i++) turns.add(window.turn(i));
        }

        boolean update(Turn expired, Turn added) {
            // Drop this view on the seventeenth commit without a report so that
            // a long burst cannot shift an entire list on every input.
            if (++changes > 16) return false;
            if (expired != null) turns.remove(position(expired.startMillis(), false));
            turns.add(position(added.startMillis(), true), added);
            return true;
        }

        // Stable sort preserves arrival order for tied starts. Evict the
        // first equal item and insert the newest at the end of the group.
        private int position(long start, boolean afterTies) {
            int left = 0;
            int right = turns.size();
            while (left < right) {
                int middle = (left + right) >>> 1;
                long current = turns.get(middle).startMillis();
                if (current < start || current == start && afterTies) left = middle + 1;
                else right = middle;
            }
            return left;
        }

        ConversationMetrics metrics() {
            changes = 0;
            return ConversationMetrics.ordered(turns);
        }
    }
}
