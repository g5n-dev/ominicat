package io.ominicat.conversation;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Collects final transcripts and emits a policy evaluation before an END boundary. */
public final class ConversationEvaluatorProcessor implements Processor {
    private final ConversationWindow window;
    private final String targetSpeaker;
    private final List<PolicyRule> rules;
    private final boolean evaluateOnTurnEnd;
    private final String policyVersion;
    private final boolean indexable;
    private RollingEvaluation rolling;
    private EvaluationFrame cachedReport;

    public ConversationEvaluatorProcessor(String targetSpeaker, List<PolicyRule> rules, int maxTurns,
                                           int maxTextChars, boolean evaluateOnTurnEnd, String policyVersion) {
        if (targetSpeaker == null || targetSpeaker.isBlank()) {
            throw new IllegalArgumentException("targetSpeaker must not be blank");
        }
        if (policyVersion == null || policyVersion.isBlank() || policyVersion.length() > 128) {
            throw new IllegalArgumentException("policyVersion must contain 1..128 characters");
        }
        this.targetSpeaker = targetSpeaker;
        this.rules = List.copyOf(rules);
        this.window = new ConversationWindow(maxTurns, maxTextChars);
        this.evaluateOnTurnEnd = evaluateOnTurnEnd;
        this.policyVersion = policyVersion;
        indexable = evaluateOnTurnEnd && RollingEvaluation.supports(this.rules);
    }

    public ConversationEvaluatorProcessor(String targetSpeaker, List<PolicyRule> rules, int maxTurns,
                                           int maxTextChars, boolean evaluateOnTurnEnd) {
        this(targetSpeaker, rules, maxTurns, maxTextChars, evaluateOnTurnEnd, "1");
    }

    public ConversationEvaluatorProcessor(String targetSpeaker, List<PolicyRule> rules, int maxTurns) {
        this(targetSpeaker, rules, maxTurns, ConversationWindow.DEFAULT_MAX_TEXT_CHARS, false);
    }

    @Override
    public void process(Frame frame, FrameSink next) throws Exception {
        if (frame instanceof Frame.Transcript transcript) {
            if (window.add(transcript)) {
                cachedReport = null;
                if (rolling != null) rolling.advance();
            }
        } else if (frame instanceof Frame.Control control
                && (control.signal() == Frame.Signal.END
                || evaluateOnTurnEnd && control.signal() == Frame.Signal.TURN_END)) {
            next.accept(evaluate());
        }
        next.accept(frame);
    }

    public EvaluationFrame evaluate() throws Exception {
        // Only the bounded, pure built-ins can share an immutable report. A custom
        // rule still runs on every request, including two identical boundaries.
        if (cachedReport != null) return cachedReport;
        if (indexable || RollingEvaluation.useForSingleReport(rules, window.size())) {
            var current = rolling == null ? new RollingEvaluation(targetSpeaker, rules, window) : rolling;
            // END-only processing borrows the same scan without retaining any projection.
            if (indexable) rolling = current;
            return report(current.evaluate(), current.metrics(), window.size(), window.evictedTurns());
        }
        ConversationSnapshot snapshot = window.snapshot();
        List<RuleResult> results = new ArrayList<>(rules.size());
        for (PolicyRule rule : rules) {
            results.add(Objects.requireNonNull(rule.evaluate(snapshot, targetSpeaker), "null rule result"));
        }
        return report(results, snapshot.metrics(), snapshot.turns().size(), snapshot.evictedTurns());
    }

    private EvaluationFrame report(List<RuleResult> results, ConversationMetrics metrics, int retained, long evicted) {
        double scoreSum = 0;
        int applicable = 0;
        for (RuleResult result : results) {
            if (result.score() != null) {
                scoreSum += result.score();
                applicable++;
            }
        }
        var frame = new EvaluationFrame(policyVersion, targetSpeaker, applicable == 0 ? null : scoreSum / applicable,
                results, metrics, retained, evicted);
        if (indexable) cachedReport = frame;
        return frame;
    }

    public ConversationSnapshot snapshot() {
        return window.snapshot();
    }

    /** Restore a snapshot before processing resumes; callers must serialize access. */
    public void restore(ConversationSnapshot snapshot) {
        window.restore(snapshot);
        discardIndex();
    }

    @Override public void close() { discardIndex(); }

    private void discardIndex() {
        cachedReport = null;
        rolling = null;
    }
}
