package io.ominicat.server;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.ominicat.conversation.ConversationMetrics;
import io.ominicat.conversation.EvaluationFrame;
import io.ominicat.conversation.Evidence;
import io.ominicat.conversation.RuleResult;
import io.ominicat.conversation.flow.StepFlowProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameEnvelope;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class DirectResultEncodingTest {
    private final FrameCodec legacy = new FrameCodec();
    private final FrameCodec direct = BundledFrames.codec();

    @Test void bundledResultsHaveIdenticalTextAndWireBytesInBothEnvelopes() throws Exception {
        for (String text : List.of("agent", "中文😀", "\n\r\t\b\"\\", "isolated\udc00x", "split\ud800且", "\ud800", "a".repeat(8192))) {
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
        // Netty can consume the character after a lone high surrogate. Use
        // an independent reference even when the character falls on a buffer boundary.
        byte[] bytes = expected.getBytes(UTF_8);
        assertNull(OutboundFrames.encode(direct, input, bytes.length - 1));
        var actual = OutboundFrames.encode(direct, input, bytes.length);
        assertNotNull(actual);
        try { assertArrayEquals(bytes, ByteBufUtil.getBytes(actual.content())); }
        finally { assertTrue(actual.release()); }
    }

    @Test void ruleSizingIsConservativeAndCannotRejectAValidReport() throws Exception {
        var empty = new Evidence(null, 0, 0, null, null, null);
        var over = new Evidence("a", 0, 1, "a".repeat(2048) + "字" + "b".repeat(2048), "id", "role");
        var under = new Evidence("a", 0, 1, "字".repeat(2048) + "a" + "字".repeat(2048), "id", "role");
        var large = new Evidence("短", 1, 1, "字\t\"😀".repeat(8192), "id", "role");
        var metrics = new ConversationMetrics(1, 1, 0, Map.of("short", 1L));
        for (var evidence : List.of(List.of(empty), List.of(empty, large), List.of(over), List.of(under),
                java.util.Collections.nCopies(1024, empty))) {
            var rule = new RuleResult("a", RuleResult.Status.PASS, 1.0, "ok", evidence);
            var report = new EvaluationFrame("short", 1.0, List.of(rule), metrics, 1, 0);
            check(report);
            check(new FrameEnvelope(report, "id", "s", "t", "r", "", 0, 0, 0));
            assertNull(OutboundFrames.encode(direct, report, 1));
            assertEquals(JsonBytes.OVERSIZE, direct.resultCapacity(report, 1));
            assertEquals(JsonBytes.FALLBACK, legacy.resultCapacity(report, 1));
            if (evidence.contains(large)) assertEquals(JsonBytes.OVERSIZE, direct.resultCapacity(report, 1024));
        }
        check(new StepFlowProcessor.StepEvent(null, null, 0, false));
    }

    @Test void repetitionDependsOnTheWholeArrayAndNeverCrossesMessages() throws Exception {
        record PluginOutput(List<RuleResult> rules, BigDecimal amount) implements Frame { }
        var metrics = new ConversationMetrics(0, 0, 0, Map.of());
        for (String body : List.of("中文🎙️", "\ud800且\n", "\udc00", "x".repeat(8192), "\u0000\"\\\n")) {
            var a = new Evidence("speaker", 3, 7, body, "Aa", null);
            // Same Java hash, different segment id.
            var b = new Evidence("speaker", 3, 7, body, "BB", null);
            assertEquals(a.hashCode(), b.hashCode());
            var copied = new Evidence("speaker", 3, 7, new String(body), "Aa", null);
            var items = List.of(a, b, a, b);
            var equal = List.of(copied, b, copied, b);
            var other = List.of(a, b, a, a);
            var rows = List.of(items, equal, List.<Evidence>of(), items, other, other, other,
                    List.of(b, a, b, a), equal, items, equal);
            var results = new ArrayList<RuleResult>();
            for (var row : rows) {
                results.add(new RuleResult("r-" + results.size(), RuleResult.Status.FAIL, 0.0, body, row));
            }
            var report = new EvaluationFrame("speaker", 0.0, results, metrics, 0, 0);
            check(report);
            check(new FrameEnvelope(report, "i", "s", "t", "r", "", 1, 2, 3));
            check(report);
            check(new PluginOutput(results, new BigDecimal("2.3400")));
            // Force reallocation during a repeat, then fail inside the copied value.
            byte[] expected = legacy.encode(report).getBytes(UTF_8);
            for (boolean heap : new boolean[]{true, false}) {
                for (int cap : new int[]{expected.length - 256, expected.length}) {
                    var target = heap ? Unpooled.buffer(1, cap) : Unpooled.directBuffer(1, cap);
                    var message = ResultOutput.encode(direct, report, target);
                    if (cap < expected.length) {
                        assertNull(message);
                        assertEquals(0, target.refCnt());
                    } else {
                        assertNotNull(message);
                        try { assertArrayEquals(expected, ByteBufUtil.getBytes(message.content())); }
                        finally { assertTrue(message.release()); }
                    }
                }
            }
        }
    }

    @Test void mixedRuleReportsMatchThePublicCodecAtTheByteLimit() throws Exception {
        var random = new Random(541890);
        String[] labels = {null, "", "台词🧭", "\0", "\ud800", "\udc00", "\ud800且", "A\n\"\\B"};
        int cases = Integer.getInteger("ominicat.results.cases", 96);
        assertTrue(cases > 0);
        for (int i = 0; i < cases; i++) {
            var results = new ArrayList<RuleResult>();
            var items = new ArrayList<Evidence>();
            int count = 6 + random.nextInt(24);
            for (int j = 0; j < count; j++) {
                if (j == 0 || random.nextInt(4) == 0) {
                    items.clear();
                    int size = random.nextInt(9);
                    for (int k = 0; k < size; k++) {
                        items.add(new Evidence(labels[random.nextInt(labels.length)],
                                random.nextLong(), random.nextLong(), labels[random.nextInt(labels.length)],
                                "seg-" + k, labels[random.nextInt(labels.length)]));
                    }
                }
                results.add(new RuleResult("r-" + j, RuleResult.Status.PASS, 1.0, "detail " + j, items));
            }
            var report = new EvaluationFrame("agent", 1.0, results, new ConversationMetrics(0, 0, 0, Map.of()), 0, 0);
            check(random.nextBoolean() ? report : new FrameEnvelope(report, "id", "s", "t", "c", "", 1, 2, 3));
        }
    }

    @Test void reusedArraysAndSlicesHonorOffsetCapacityAndSurrogateState() throws Exception {
        String[] pieces = {"first", "写入", "abc\ud83d", "\ude03尾", "\ud800", "x", "。".repeat(750),
                "x".repeat(512), "y".repeat(513), "end\ud800"};
        var mapper = new ObjectMapper();
        var prefix = List.of(new Evidence("speaker", 0, 1, "evidence", "s", "role"));
        byte[] expected = (mapper.writeValueAsString(prefix) + String.join("", pieces)).getBytes(UTF_8);
        for (boolean heap : new boolean[]{true, false}) {
            for (boolean grow : new boolean[]{true, false}) {
                int size = expected.length + 12;
                var owner = heap ? Unpooled.buffer(grow ? 1 : size, size)
                        : Unpooled.directBuffer(grow ? 1 : size, size);
                try {
                    // Keep a prefix in the readable range. A fixed slice has a
                    // different storage offset as well as a nonzero writer index.
                    var target = grow ? owner : owner.writeZero(size).slice(5, size - 10).clear();
                    target.writeShort(0x1234);
                    try (var output = new ResultOutput(target); var json = mapper.createGenerator(output)) {
                        new ResultOutput.RepeatedItems().serialize(prefix, json, mapper.getSerializerProviderInstance());
                        json.flush();
                        var source = new char[1024];
                        for (int i = 0; i < pieces.length; i++) {
                            if (i == 5) source = new char[1024];
                            String text = pieces[i];
                            int offset = i % 2 == 0 ? 3 : 31;
                            text.getChars(0, text.length(), source, offset);
                            output.write(source, offset, text.length());
                            output.flush();
                            java.util.Arrays.fill(source, '!');
                        }
                    }
                    assertEquals(0x1234, target.readUnsignedShort());
                    assertArrayEquals(expected, ByteBufUtil.getBytes(target));
                    if (!grow) {
                        assertEquals(0, owner.getByte(4));
                        assertEquals(0, owner.getByte(size - 5));
                    }
                } finally { assertTrue(owner.release()); }
            }
        }
    }

    @Test void aSplitSurrogateCombinesOnlyWithALowSurrogateEvenAfterFlush() throws Exception {
        for (String sample : List.of("a😀z", "\ud800且", "\ud800\ud801\udc00", "中\ud800", "\udc00x", "\ud800\n")) {
            byte[] expected = sample.getBytes(UTF_8);
            for (int split = 0; split <= sample.length(); split++) {
                var target = Unpooled.buffer(1, expected.length);
                try {
                    try (var output = new ResultOutput(target)) {
                        output.write(sample.toCharArray(), 0, split);
                        output.flush();
                        output.write("");
                        output.write(sample, split, sample.length() - split);
                    }
                    assertArrayEquals(expected, ByteBufUtil.getBytes(target));
                } finally { assertTrue(target.release()); }
            }
        }
    }

    @Test void capacityFailureOrSerializerFailureReleasesThePartialMessage() throws Exception {
        var step = new StepFlowProcessor.StepEvent("v1", "消息\n\ud800且😀".repeat(4096), 1, true);
        byte[] expected = legacy.encode(step).getBytes(UTF_8);
        for (int limit : List.of(1, 1024, 4096, 4097, expected.length - 1)) {
            var target = Unpooled.buffer(1, limit);
            assertNull(ResultOutput.encode(direct, step, target));
            assertEquals(0, target.refCnt());
        }
        record Broken(String value) implements Frame {
            @Override public String value() { throw new IllegalStateException("failed value"); }
        }
        var failed = Unpooled.buffer(1, 1024);
        assertThrows(IllegalArgumentException.class, () -> ResultOutput.encode(direct, new Broken("x"), failed));
        assertEquals(0, failed.refCnt());

        var target = Unpooled.buffer(1, expected.length);
        var message = ResultOutput.encode(direct, step, target);
        assertNotNull(message);
        try {
            assertSame(target, message.content());
            assertArrayEquals(expected, ByteBufUtil.getBytes(message.content()));
        } finally { assertTrue(message.release()); }
    }

    private static class Foreign {
        private record EvaluationFrame(BigDecimal price) implements Frame {}
    }
}
