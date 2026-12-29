package io.ominicat.conversation;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * Session-local projection of committed turns for repeated built-in policy evaluations.
 * The window owns validation and deduplication. This index retains only bounded references
 * to the same immutable turns and one membership bit per rule and slot.
 */
final class RollingEvaluation {
    // At most 129 bit sets (the two 64-phrase configuration limits and one ratio).
    // Java callers may supply more rules. They keep the full evaluation contract.
    private static final int MAX_INDEXED_RULES = 129;
    private final String target;
    private final Turn[] turns;
    private final List<Matches> rules;
    private int head;
    private int size;
    private int pending;
    private int selected;
    private int overlaps;
    private DisjointIntervals intervals;

    static boolean supports(List<PolicyRule> rules) {
        return !rules.isEmpty() && rules.size() <= MAX_INDEXED_RULES
                && rules.stream().allMatch(PolicyRules.Indexed.class::isInstance);
    }

    RollingEvaluation(String target, int capacity, List<PolicyRule> rules, List<Turn> retained) {
        this.target = target;
        turns = new Turn[capacity];
        this.rules = rules.stream().map(rule -> new Matches((PolicyRules.Indexed) rule)).toList();
        retained.forEach(this::append);
    }

    void append(Turn turn) {
        if (size == turns.length) {
            Turn expired = turns[head];
            head = slot(1);
            size--;
            if (expired.speaker().equals(target)) selected--;
            if (size > 0 && expired.endMillis() > turns[head].startMillis()) overlaps--;
            if (intervals != null) intervals.remove(expired);
        }
        if (size > 0 && turns[slot(size - 1)].endMillis() > turn.startMillis()) {
            overlaps++;
            intervals = null;
        }
        if (intervals != null) intervals.add(turn);
        if (turn.speaker().equals(target)) selected++;
        turns[slot(size)] = turn;
        size++;
        pending = Math.min(size, pending + 1);
    }

    int size() { return size; }

    List<RuleResult> evaluate() {
        List<RuleResult> results = new ArrayList<>(rules.size());
        for (Matches matches : rules) results.add(matches.evaluate());
        pending = 0;
        return results;
    }

    ConversationMetrics metrics(ConversationWindow window) {
        // Only disjoint, time-ordered intervals admit simple addition/subtraction.
        if (overlaps > 0 || size == 0) return window.snapshot().metrics();
        if (intervals == null) {
            intervals = new DisjointIntervals();
            for (int i = 0; i < size; i++) intervals.add(turns[slot(i)]);
        }
        long duration = turns[slot(size - 1)].endMillis() - turns[head].startMillis();
        return intervals.metrics(duration);
    }

    private int slot(int relative) { return (head + relative) % turns.length; }

    private final class Matches {
        private final PolicyRules.Indexed rule;
        private final BitSet hits = new BitSet();

        private Matches(PolicyRules.Indexed rule) { this.rule = rule; }

        private RuleResult evaluate() {
            ToIntFunction<String> scan = rule.scanner();
            // Unobserved appends can wrap more than once. Refresh only surviving slots.
            for (int i = size - pending; i < size; i++) {
                int slot = slot(i);
                Turn turn = turns[slot];
                hits.set(slot, turn.speaker().equals(target) && scan.applyAsInt(turn.text()) >= 0);
            }
            List<Evidence> evidence = new ArrayList<>();
            collect(head, turns.length, scan, evidence);
            collect(0, head, scan, evidence);
            return rule.result(selected, hits.cardinality(), evidence);
        }

        private void collect(int start, int end, ToIntFunction<String> scan, List<Evidence> evidence) {
            if (start == end || evidence.size() == PolicyRules.MAX_EVIDENCE) return;
            for (int i = hits.nextSetBit(start); i >= 0 && i < end; i = hits.nextSetBit(i + 1)) {
                Turn turn = turns[i];
                evidence.add(Evidence.around(turn, scan.applyAsInt(turn.text())));
                if (evidence.size() == PolicyRules.MAX_EVIDENCE) return;
            }
        }
    }
}
