package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.conversation.ConversationMetrics;
import io.ominicat.conversation.EvaluationFrame;
import io.ominicat.conversation.Evidence;
import io.ominicat.conversation.RuleResult;
import io.ominicat.conversation.flow.StepFlowProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameEnvelope;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DirectResultEncodingTest {
    private final FrameCodec legacy = new FrameCodec();
    private final FrameCodec direct = BundledFrames.codec();

    @Test void bundledResultsHaveIdenticalTextAndWireBytesInBothEnvelopes() throws Exception {
        for (String text : List.of("agent", "中文😀", "\n\r\t\b\"\\", "isolated\udc00x", "\ud800", "a".repeat(8192))) {
            var evidence = new Evidence(text, 0, Long.MAX_VALUE, text, "id", "speaker");
            var rules = List.of(
                    new RuleResult("a", RuleResult.Status.PASS, 1.0, text, List.of(evidence)),
                    new RuleResult("b", RuleResult.Status.FAIL, 0.001, text, List.of(evidence, evidence)),
                    new RuleResult("c", RuleResult.Status.NOT_APPLICABLE, null, text, List.of()));
            var metrics = new ConversationMetrics(Long.MAX_VALUE, Long.MAX_VALUE, 0, Map.of(text, 123L, "other", 0L));
            var report = new EvaluationFrame("v1", text, 0.5005, rules, metrics, 8, Long.MAX_VALUE);
            check(report);
            check(new FrameEnvelope(report, "abc", text.length() > 256 ? "short" : text, "t", "c", "", 1, 2, 3));
            check(new StepFlowProcessor.StepEvent("v1", text, 42, true));
        }
        check(new EvaluationFrame("agent", null, List.of(), new ConversationMetrics(0, 0, 0, Map.of()), 0, 0));
    }

    @Test void pluginWithTheSameNameRetainsDecimalNormalization() throws Exception {
        var plugin = new Foreign.EvaluationFrame(new BigDecimal("3.14000"));
        check(plugin);
        check(new FrameEnvelope(plugin, "id", "s", "turn", "trace", "", 0, 0, 0));
        // Using the simple name to select direct serialization would preserve the trailing zeros.
        assertTrue(direct.encode(plugin).contains("\"price\":3.14}"));
    }

    private void check(Frame input) throws Exception {
        String expected = legacy.encode(input);
        assertEquals(expected, direct.encode(input));
        var reference = new TextWebSocketFrame(expected);
        try {
            int size = reference.content().readableBytes();
            assertNull(OutboundFrames.encode(direct, input, size - 1));
            var actual = OutboundFrames.encode(direct, input, size);
            assertNotNull(actual);
            try { assertEquals(reference.content(), actual.content()); }
            finally { assertTrue(actual.release()); }
        } finally { assertTrue(reference.release()); }
    }

    private static class Foreign {
        private record EvaluationFrame(BigDecimal price) implements Frame {}
    }
}
