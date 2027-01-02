package io.ominicat.server;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.ominicat.conversation.EvaluationFrame;
import io.ominicat.conversation.Evidence;
import io.ominicat.conversation.RuleResult;
import io.ominicat.conversation.flow.StepFlowProcessor;
import io.ominicat.core.Frame;
import java.util.List;
import java.util.Map;

/** The application binds only the bundled results tested for byte-equivalent encoding. */
final class BundledFrames {
    private BundledFrames() {}

    static FrameCodec codec() {
        return new FrameCodec(Map.of(
                EvaluationFrame.class, BundledFrames::reportCapacity,
                StepFlowProcessor.StepEvent.class, (step, limit) -> Math.min(limit, 128)),
                Map.of(RuleResult.class, EvidenceArrays.class));
    }

    // Opt this immutable list into reuse. Equal evidence records have identical wire bytes.
    private interface EvidenceArrays {
        @JsonSerialize(using = ResultOutput.RepeatedItems.class)
        List<Evidence> evidence();
    }

    private static int reportCapacity(Frame frame, int limit) {
        var report = (EvaluationFrame) frame;
        long units = 0;
        long extra = 0;
        long excerpts = 0;
        for (var rule : report.results()) {
            units += (long) rule.ruleId().length() + rule.explanation().length();
            var evidence = rule.evidence();
            excerpts += evidence.size();
            // Every included UTF-16 unit and every evidence object needs at least one byte.
            if (units + excerpts > limit) return JsonBytes.OVERSIZE;
            for (int i = 0; i < evidence.size(); i++) {
                String text = evidence.get(i).excerpt();
                if (text == null || text.isEmpty()) continue;
                int length = text.length();
                units += length;
                if (units > limit) return JsonBytes.OVERSIZE;
                // One sample avoids rescanning every excerpt just to reserve room.
                // This estimate never participates in rejection.
                char sample = text.charAt(length / 2);
                if (sample >= 0x80) extra += (sample < 0x800 ? 1L : 2L) * length;
            }
        }
        // These allowances for field names, labels and numbers only affect allocation.
        // The writer enforces the exact cap, including escapes, metadata and envelopes.
        long expected = units + extra + 320 + 96L * report.results().size() + 128 * excerpts;
        return (int) Math.min(limit, expected);
    }
}
