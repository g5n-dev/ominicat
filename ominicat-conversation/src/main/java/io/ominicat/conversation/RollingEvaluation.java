package io.ominicat.conversation;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * Session-local projection of committed turns for repeated built-in policy evaluations.
 * The window owns validation, deduplication and turn order. The index tracks rule
 * membership independently and remembers only the turn due to expire on the next commit.
 */
final class RollingEvaluation {
    // At most 129 bit sets (the two 64-phrase configuration limits and one ratio).
    // Java callers may supply more rules. They keep the full evaluation contract.
    private static final int MAX_INDEXED_RULES = 129;
    private final String target;
    private final ConversationWindow window;
    private final int capacity;
    private Turn expiring;
    private final List<Matches> rules;
    private int head;
    private int pending;
    private int selected;
    private int inversions;
    private OrderedIntervals intervals;

    static boolean supports(List<PolicyRule> rules) {
        return !rules.isEmpty() && rules.size() <= MAX_INDEXED_RULES
                && rules.stream().allMatch(PolicyRules.Indexed.class::isInstance);
    }

    RollingEvaluation(String target, List<PolicyRule> rules, ConversationWindow window) {
        this.target = target;
        this.window = window;
        this.capacity = window.capacity();
        this.rules = rules.stream().map(rule -> new Matches((PolicyRules.Indexed) rule)).toList();
        for (int i = 0; i < window.size(); i++) include(i);
        pending = window.size();
        if (window.size() == capacity) expiring = window.turn(0);
    }

    /** The processor calls this exactly once after a successful new commit. */
    void advance() {
        if (expiring != null) {
            if (expiring.speaker().equals(target)) {
                selected--;
                for (Matches matches : rules) matches.expire(expiring.segmentId());
            }
            if (window.size() > 1 && !OrderedIntervals.follows(expiring, window.turn(0))) inversions--;
            if (intervals != null) intervals.remove(expiring);
            if (++head == capacity) head = 0;
        }
        include(window.size() - 1);
        if (window.size() == capacity) expiring = window.turn(0);
        pending = Math.min(window.size(), pending + 1);
    }

    private void include(int index) {
        Turn turn = window.turn(index);
        if (index > 0 && !OrderedIntervals.follows(window.turn(index - 1), turn)) {
            inversions++;
            intervals = null;
        }
        if (intervals != null) intervals.add(turn);
        if (turn.speaker().equals(target)) selected++;
    }

    List<RuleResult> evaluate() {
        List<RuleResult> results = new ArrayList<>(rules.size());
        for (Matches matches : rules) results.add(matches.evaluate());
        pending = 0;
        return results;
    }

    ConversationMetrics metrics() {
        int size = window.size();
        // Out-of-order starts require the full union until every inversion leaves.
        if (inversions > 0 || size == 0) return window.snapshot().metrics();
        if (intervals == null) {
            intervals = new OrderedIntervals();
            for (int i = 0; i < size; i++) intervals.add(window.turn(i));
        }
        return intervals.metrics(window.turn(0).startMillis());
    }

    // Only bit positions rotate here. Logical turn indices always start at zero.
    private int slot(int relative) {
        int slot = head + relative;
        return slot < capacity ? slot : slot - capacity;
    }

    private final class Matches {
        private final PolicyRules.Indexed rule;
        private final BitSet hits = new BitSet();
        private List<Evidence> excerpts;
        private int lastCited;
        private int lastSelected;
        private int lastCount;
        private RuleResult cached;

        private Matches(PolicyRules.Indexed rule) { this.rule = rule; }

        private RuleResult evaluate() {
            ToIntFunction<String> scan = rule.scanner();
            int size = window.size();
            // Unobserved appends can wrap more than once. Refresh only surviving slots.
            for (int i = size - pending; i < size; i++) {
                int slot = slot(i);
                Turn turn = window.turn(i);
                hits.set(slot, turn.speaker().equals(target) && scan.applyAsInt(turn.text()) >= 0);
            }
            if (!hits.isEmpty()) fill(scan);
            List<Evidence> evidence = excerpts == null ? List.of() : excerpts;
            int count = rule.needsAllMatches() ? hits.cardinality() : evidence.size();
            if (cached == null || lastSelected != selected || lastCount != count) {
                cached = rule.result(selected, count, evidence);
                lastSelected = selected;
                lastCount = count;
            }
            return cached;
        }

        // Evidence is always a prefix of the matches in commit order. Only its
        // first item can leave on a single eviction. Drop it even between reports.
        private void expire(String segmentId) {
            if (excerpts != null && !excerpts.isEmpty() && excerpts.get(0).segmentId().equals(segmentId)) {
                excerpts.remove(0);
                cached = null;
            }
        }

        private void fill(ToIntFunction<String> scan) {
            if (excerpts == null) excerpts = new ArrayList<>(PolicyRules.MAX_EVIDENCE);
            if (excerpts.size() == PolicyRules.MAX_EVIDENCE) return;
            // Continue after the last surviving excerpt. A wrapped second range
            // before head contains the newest commits, in ascending slot order.
            boolean first = excerpts.isEmpty();
            int start = first ? head : lastCited + 1;
            if (first || lastCited >= head) {
                collect(start, capacity, scan);
                start = 0;
            }
            collect(start, head, scan);
        }

        private void collect(int start, int end, ToIntFunction<String> scan) {
            if (start == end || excerpts.size() == PolicyRules.MAX_EVIDENCE) return;
            for (int i = hits.nextSetBit(start); i >= 0 && i < end; i = hits.nextSetBit(i + 1)) {
                Turn turn = window.turn(i >= head ? i - head : i + capacity - head);
                excerpts.add(Evidence.around(turn, scan.applyAsInt(turn.text())));
                lastCited = i;
                cached = null;
                if (excerpts.size() == PolicyRules.MAX_EVIDENCE) return;
            }
        }
    }
}
