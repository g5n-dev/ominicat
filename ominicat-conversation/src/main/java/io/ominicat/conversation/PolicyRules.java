package io.ominicat.conversation;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/** Small, deterministic policies. Literal matching is case-insensitive and speaker-specific. */
public final class PolicyRules {
    static final int MAX_EVIDENCE = 8;

    private PolicyRules() {}

    public static PolicyRule requiredPhrase(String ruleId, String phrase) {
        return phraseRule(ruleId, phrase, true);
    }

    public static PolicyRule prohibitedPhrase(String ruleId, String phrase) {
        return phraseRule(ruleId, phrase, false);
    }

    private static PolicyRule phraseRule(String ruleId, String phrase, boolean required) {
        validateId(ruleId);
        if (phrase == null || phrase.isBlank()) {
            throw new IllegalArgumentException("phrase must not be blank");
        }
        return new Phrase(ruleId, phrase, required);
    }

    /** Counts turns containing '?' or '？'. This is a textual heuristic. */
    public static PolicyRule minimumQuestionRatio(String ruleId, double minimumRatio) {
        validateId(ruleId);
        if (!Double.isFinite(minimumRatio) || minimumRatio < 0 || minimumRatio > 1) {
            throw new IllegalArgumentException("minimumRatio must be between 0 and 1");
        }
        return new Questions(ruleId, minimumRatio);
    }

    /** Only these built-ins can be reduced to per-turn membership. Application rules always see the full snapshot. */
    sealed interface Indexed extends PolicyRule permits Phrase, Questions {
        // A fresh scanner belongs to one evaluation, even when sessions share a rule.
        ToIntFunction<String> scanner();
        boolean needsAllMatches();
        // Selection can change a result even when the hits and excerpts are unchanged.
        default int selectionKey(int selected) { return selected; }
        // Only a known literal can eliminate turns before an exact scan.
        default String literal() { return ""; }
        RuleResult result(int selected, int hits, List<Evidence> evidence);

        @Override default RuleResult evaluate(ConversationSnapshot snapshot, String speaker) {
            ToIntFunction<String> scan = null;
            List<Evidence> evidence = new ArrayList<>();
            int selected = 0;
            int hits = 0;
            for (Turn turn : snapshot.turns()) {
                if (!turn.speaker().equals(speaker)) continue;
                selected++;
                if (scan == null) scan = scanner();
                int position = scan.applyAsInt(turn.text());
                if (position < 0) continue;
                hits++;
                if (hits <= MAX_EVIDENCE) evidence.add(Evidence.around(turn, position));
                if (hits == MAX_EVIDENCE && !needsAllMatches()) break;
            }
            return result(selected, hits, evidence);
        }
    }

    private static final class Phrase implements Indexed {
        private final String ruleId;
        private final String phrase;
        private final boolean required;
        private final LiteralSearch search;

        private Phrase(String ruleId, String phrase, boolean required) {
            this.ruleId = ruleId;
            this.phrase = phrase;
            this.required = required;
            search = new LiteralSearch(phrase);
        }

        @Override public ToIntFunction<String> scanner() { return search.scanner(); }

        @Override public String literal() { return phrase; }

        @Override public boolean needsAllMatches() { return false; }

        // A phrase distinguishes a missing speaker from any positive number of turns.
        @Override public int selectionKey(int selected) { return selected == 0 ? 0 : 1; }

        @Override public RuleResult result(int selected, int hits, List<Evidence> evidence) {
            if (selected == 0) return notApplicable(ruleId);
            boolean found = hits > 0;
            boolean passed = required == found;
            String explanation = (required ? "Required" : "Prohibited") + " phrase "
                    + (found ? "was found" : "was not found") + " in retained turns: " + phrase;
            return new RuleResult(ruleId, passed ? RuleResult.Status.PASS : RuleResult.Status.FAIL,
                    passed ? 1.0 : 0.0, explanation, evidence);
        }
    }

    private static final class Questions implements Indexed {
        private final String ruleId;
        private final double minimumRatio;

        private Questions(String ruleId, double minimumRatio) {
            this.ruleId = ruleId;
            this.minimumRatio = minimumRatio;
        }

        private static int question(String text) {
            return Math.max(text.indexOf('?'), text.indexOf('？'));
        }

        @Override public ToIntFunction<String> scanner() { return Questions::question; }

        @Override public boolean needsAllMatches() { return true; }

        @Override public RuleResult result(int selected, int hits, List<Evidence> evidence) {
            if (selected == 0) return notApplicable(ruleId);
            double ratio = (double) hits / selected;
            boolean passed = ratio >= minimumRatio;
            return new RuleResult(ruleId, passed ? RuleResult.Status.PASS : RuleResult.Status.FAIL,
                    minimumRatio == 0 ? 1.0 : Math.min(1.0, ratio / minimumRatio),
                    "Question-mark turn ratio " + ratio + "; minimum " + minimumRatio, evidence);
        }
    }

    private static RuleResult notApplicable(String ruleId) {
        return new RuleResult(ruleId, RuleResult.Status.NOT_APPLICABLE, null,
                "No retained turns for the target speaker", List.of());
    }

    private static void validateId(String ruleId) {
        if (ruleId == null || ruleId.isBlank()) {
            throw new IllegalArgumentException("ruleId must not be blank");
        }
    }
}
