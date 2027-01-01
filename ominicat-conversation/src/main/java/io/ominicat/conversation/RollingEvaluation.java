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
    private int overlaps;
    private DisjointIntervals intervals;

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
            if (expiring.speaker().equals(target)) selected--;
            if (window.size() > 1 && expiring.endMillis() > window.turn(0).startMillis()) overlaps--;
            if (intervals != null) intervals.remove(expiring);
            if (++head == capacity) head = 0;
        }
        include(window.size() - 1);
        if (window.size() == capacity) expiring = window.turn(0);
        pending = Math.min(window.size(), pending + 1);
    }

    private void include(int index) {
        Turn turn = window.turn(index);
        if (index > 0 && window.turn(index - 1).endMillis() > turn.startMillis()) {
            overlaps++;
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
        // Only disjoint, time-ordered intervals admit simple addition/subtraction.
        if (overlaps > 0 || size == 0) return window.snapshot().metrics();
        if (intervals == null) {
            intervals = new DisjointIntervals();
            for (int i = 0; i < size; i++) intervals.add(window.turn(i));
        }
        long duration = window.turn(size - 1).endMillis() - window.turn(0).startMillis();
        return intervals.metrics(duration);
    }

    // Only bit positions rotate here. Logical turn indices always start at zero.
    private int slot(int relative) {
        int slot = head + relative;
        return slot < capacity ? slot : slot - capacity;
    }

    private final class Matches {
        private final PolicyRules.Indexed rule;
        private final BitSet hits = new BitSet();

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
            if (hits.isEmpty()) return rule.result(selected, 0, List.of());
            List<Evidence> evidence = new ArrayList<>(PolicyRules.MAX_EVIDENCE);
            collect(head, capacity, scan, evidence);
            collect(0, head, scan, evidence);
            int count = rule.needsAllMatches() ? hits.cardinality() : evidence.size();
            return rule.result(selected, count, evidence);
        }

        private void collect(int start, int end, ToIntFunction<String> scan, List<Evidence> evidence) {
            if (start == end || evidence.size() == PolicyRules.MAX_EVIDENCE) return;
            for (int i = hits.nextSetBit(start); i >= 0 && i < end; i = hits.nextSetBit(i + 1)) {
                Turn turn = window.turn(i >= head ? i - head : i + capacity - head);
                evidence.add(Evidence.around(turn, scan.applyAsInt(turn.text())));
                if (evidence.size() == PolicyRules.MAX_EVIDENCE) return;
            }
        }
    }
}
