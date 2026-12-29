package io.ominicat.conversation;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Small, deterministic policies. Literal matching is case-insensitive and speaker-specific. */
public final class PolicyRules {
    private static final int MAX_EVIDENCE = 8;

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
        Pattern pattern = Pattern.compile(Pattern.quote(phrase), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        return (snapshot, speaker) -> {
            // Keep the mutable matcher local to this evaluation. Rules can be
            // shared between sessions and must not retain the last turn's text.
            Matcher matcher = null;
            List<Evidence> matches = new ArrayList<>();
            for (Turn turn : snapshot.turns()) {
                if (!turn.speaker().equals(speaker)) continue;
                if (matcher == null) matcher = pattern.matcher(turn.text());
                else matcher.reset(turn.text());
                if (matcher.find()) {
                    matches.add(Evidence.around(turn, matcher.start()));
                    if (matches.size() == MAX_EVIDENCE) break;
                }
            }
            if (matcher == null) return notApplicable(ruleId);
            boolean found = !matches.isEmpty();
            boolean passed = required == found;
            String explanation = (required ? "Required" : "Prohibited") + " phrase "
                    + (found ? "was found" : "was not found") + " in retained turns: " + phrase;
            return new RuleResult(ruleId, passed ? RuleResult.Status.PASS : RuleResult.Status.FAIL,
                    passed ? 1.0 : 0.0, explanation, matches);
        };
    }

    /** Counts turns containing '?' or '？'; this is a textual heuristic, not semantic intent detection. */
    public static PolicyRule minimumQuestionRatio(String ruleId, double minimumRatio) {
        validateId(ruleId);
        if (!Double.isFinite(minimumRatio) || minimumRatio < 0 || minimumRatio > 1) {
            throw new IllegalArgumentException("minimumRatio must be between 0 and 1");
        }
        return (snapshot, speaker) -> {
            int turns = 0;
            int questions = 0;
            List<Evidence> evidence = new ArrayList<>();
            for (Turn turn : snapshot.turns()) {
                if (!turn.speaker().equals(speaker)) continue;
                turns++;
                int position = Math.max(turn.text().indexOf('?'), turn.text().indexOf('？'));
                if (position >= 0) {
                    questions++;
                    if (evidence.size() < MAX_EVIDENCE) evidence.add(Evidence.around(turn, position));
                }
            }
            if (turns == 0) return notApplicable(ruleId);
            double ratio = (double) questions / turns;
            boolean passed = ratio >= minimumRatio;
            return new RuleResult(ruleId, passed ? RuleResult.Status.PASS : RuleResult.Status.FAIL,
                    minimumRatio == 0 ? 1.0 : Math.min(1.0, ratio / minimumRatio),
                    "Question-mark turn ratio " + ratio + "; minimum " + minimumRatio, evidence);
        };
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
