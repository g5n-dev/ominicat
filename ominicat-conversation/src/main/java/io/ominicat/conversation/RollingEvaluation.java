package io.ominicat.conversation;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * Session-local projection of committed turns for repeated built-in policy evaluations.
 * The window owns validation, deduplication and turn order. The index tracks rule
 * progress and remembers the turn due to expire on the next commit.
 */
final class RollingEvaluation {
    // At most 129 cursors (the two 64-phrase configuration limits and one ratio).
    // Java callers may supply more rules. They keep the full evaluation contract.
    private static final int MAX_INDEXED_RULES = 129;
    private static final int MIN_PHRASES = 16;
    private static final int MIN_TURNS = 32;
    private final String target;
    private final ConversationWindow window;
    private final int capacity;
    private Turn expiring;
    private final Matches[] rules;
    private int removed;
    private int pending;
    private int selected;
    private int inversions;
    private OrderedIntervals intervals;

    static boolean supports(List<PolicyRule> rules) {
        if (rules.isEmpty() || rules.size() > MAX_INDEXED_RULES) return false;
        for (PolicyRule rule : rules) {
            if (!(rule instanceof PolicyRules.Indexed)) return false;
        }
        return true;
    }

    static boolean useForSingleReport(List<PolicyRule> rules, int turns) {
        if (turns < MIN_TURNS || rules.size() < MIN_PHRASES || !supports(rules)) return false;
        int eligible = 0;
        for (PolicyRule rule : rules) {
            if (TurnCandidates.supports(((PolicyRules.Indexed) rule).literal())) eligible++;
            if (eligible == MIN_PHRASES) return true;
        }
        return false;
    }

    RollingEvaluation(String target, List<PolicyRule> rules, ConversationWindow window) {
        this.target = target;
        this.window = window;
        this.capacity = window.capacity();
        this.rules = new Matches[rules.size()];
        for (int i = 0; i < rules.size(); i++) this.rules[i] = new Matches((PolicyRules.Indexed) rules.get(i));
        if (window.size() > 0) intervals = new OrderedIntervals();
        for (int i = 0; i < window.size(); i++) include(i);
        pending = window.size();
        if (this.rules.length >= MIN_PHRASES && selected >= MIN_TURNS) seedPhrases();
        if (window.size() == capacity) expiring = window.turn(0);
    }

    // The index covers just one block at a time. Live reports and small
    // residual rule sets keep the ordinary per-rule search cursor.
    private void seedPhrases() {
        record Query(Matches state, ToIntFunction<String> scan) { }
        var prefix = TurnCandidates.sharedPrefix(window, target, PolicyRules.MAX_EVIDENCE);
        var queries = new Query[rules.length];
        int active = 0;
        for (Matches state : rules) {
            if (state.countAll || !TurnCandidates.supports(state.rule.literal())) continue;
            var scan = state.rule.scanner();
            if (prefix != null && state.seedPrefix(prefix, scan)) continue;
            queries[active++] = new Query(state, scan);
        }
        if (active < MIN_PHRASES) return;
        var filter = new TurnCandidates();
        int base = 0;
        while (base < window.size() && active >= MIN_PHRASES) {
            int end = filter.collect(window, target, base);
            for (int i = active - 1; i >= 0; i--) {
                Query query = queries[i];
                long candidates = filter.candidates(query.state.rule.literal());
                if (query.state.seed(base, candidates, query.scan)) queries[i] = queries[--active];
            }
            base = end;
        }
        for (int i = 0; i < active; i++) queries[i].state.searched = base;
    }

    /** The processor calls this exactly once after a successful new commit. */
    void advance() {
        if (expiring != null) {
            if (expiring.speaker().equals(target)) {
                selected--;
                for (Matches matches : rules) matches.expire(expiring);
            }
            if (window.size() > 1 && !OrderedIntervals.follows(expiring, window.turn(0))) inversions--;
            if (intervals != null) intervals.remove(expiring);
            removed = Math.min(capacity, removed + 1);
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
        List<RuleResult> results = new ArrayList<>(rules.length);
        for (Matches matches : rules) results.add(matches.evaluate());
        pending = 0;
        removed = 0;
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

    private final class Matches {
        private final PolicyRules.Indexed rule;
        private final boolean countAll;
        private List<Evidence> excerpts;
        // The length of the prefix searched for evidence at the last evaluation.
        // It stops at the eighth hit even when the window has thousands of turns.
        private int searched;
        private int hits;
        private int lastSelected;
        private int lastCount;
        private RuleResult cached;

        private Matches(PolicyRules.Indexed rule) {
            this.rule = rule;
            countAll = rule.needsAllMatches();
        }

        private boolean seedPrefix(TurnCandidates.Prefix prefix, ToIntFunction<String> scan) {
            // Avoid creating Unicode matchers on obvious misses. A miss still
            // takes the normal search path. An earlier case variant must win.
            if (!prefix.text().contains(rule.literal())) return false;
            int position = scan.applyAsInt(prefix.text());
            if (position < 0) return false;
            for (long turns = prefix.turns(); turns != 0; turns &= turns - 1) {
                int index = Long.numberOfTrailingZeros(turns);
                add(window.turn(index), position);
                searched = index + 1;
            }
            return true;
        }

        // Verify in increasing turn order. On the eighth hit store the exact
        // cursor so the next eviction can resume inside the same block.
        private boolean seed(int base, long candidates, ToIntFunction<String> scan) {
            while (candidates != 0) {
                int index = base + Long.numberOfTrailingZeros(candidates);
                candidates &= candidates - 1;
                Turn turn = window.turn(index);
                int position = scan.applyAsInt(turn.text());
                if (position < 0) continue;
                add(turn, position);
                if (excerpts.size() == PolicyRules.MAX_EVIDENCE) {
                    searched = index + 1;
                    return true;
                }
            }
            return false;
        }

        private void add(Turn turn, int position) {
            if (excerpts == null) excerpts = new ArrayList<>(PolicyRules.MAX_EVIDENCE);
            excerpts.add(Evidence.around(turn, position));
            cached = null;
        }

        private RuleResult evaluate() {
            ToIntFunction<String> scan = rule.scanner();
            int size = window.size();
            searched = Math.max(0, searched - removed);
            int firstNew = size - pending;
            while (searched < size && (excerpts == null || excerpts.size() < PolicyRules.MAX_EVIDENCE)) {
                Turn turn = window.turn(searched++);
                if (!turn.speaker().equals(target)) continue;
                int position = scan.applyAsInt(turn.text());
                if (position < 0) continue;
                if (countAll && searched > firstNew) hits++;
                add(turn, position);
            }
            // Questions beyond the evidence limit still affect the ratio.
            // The loop above already counted new turns before the cursor.
            if (countAll) {
                for (int i = Math.max(searched, firstNew); i < size; i++) {
                    Turn turn = window.turn(i);
                    if (turn.speaker().equals(target) && scan.applyAsInt(turn.text()) >= 0) hits++;
                }
            }
            List<Evidence> evidence = excerpts == null ? List.of() : excerpts;
            int count = countAll ? hits : evidence.size();
            if (cached == null || lastSelected != selected || lastCount != count) {
                cached = rule.result(selected, count, evidence);
                lastSelected = selected;
                lastCount = count;
            }
            return cached;
        }

        // Once the entire window is pending, even the oldest turn is uncounted.
        // Drop expired excerpts immediately even if no new report is requested.
        private void expire(Turn turn) {
            if (countAll && pending < capacity && hits > 0 && rule.scanner().applyAsInt(turn.text()) >= 0) hits--;
            if (excerpts != null && !excerpts.isEmpty() && excerpts.get(0).segmentId().equals(turn.segmentId())) {
                excerpts.remove(0);
                cached = null;
            }
        }
    }
}
