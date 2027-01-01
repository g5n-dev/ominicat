package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameEnvelope;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Build the reference tree independently of the transport representation. */
class TranscriptWireTest {
    private final FrameCodec codec = new FrameCodec();
    private final ObjectMapper reference = new ObjectMapper();

    @Test void transcriptAndEnvelopeRetainThePreviousFieldsOrderAndNumbers() throws Exception {
        var random = new Random(402);
        var strings = List.of("plain", "é", "混合 Java", "🌊", "c\"\t\\\b\n\u0001", "\ud800且",
                "\udc00", "b".repeat(8_000) + "😀", "张三".repeat(3_000));
        double[] confidence = {-1, 0, -0.0, 1, 0.123, Double.MIN_VALUE, Math.nextDown(1.0)};
        for (int i = 0; i < 128; i++) {
            var t = new Frame.Transcript(strings.get(i % strings.size()), strings.get(random.nextInt(strings.size())),
                    i, Long.MAX_VALUE - i, i % 2 == 0, confidence[i % confidence.length],
                    strings.get(random.nextInt(strings.size())), Long.MAX_VALUE, strings.get(random.nextInt(strings.size())));
            check(t);
        }
    }

    @Test void oneSurrogateInAnyFieldKeepsTheStringConversion() throws Exception {
        for (String value : List.of("😀", "x\ud800且", "u\udc00v")) {
            for (int i = 0; i < 4; i++) {
                var t = new Frame.Transcript(i == 0 ? value : "text", i == 1 ? value : "s",
                        0, 1, false, -1, i == 2 ? value : "id", 12, i == 3 ? value : "role");
                check(t);
            }
        }
    }

    @Test void largeAndEscapedBodiesRespectTheByteBudget() throws Exception {
        for (String body : List.of("", "a".repeat(65_536), "中文".repeat(12_000), "\n\"\\".repeat(15_000))) {
            check(new Frame.Transcript(body, "agent", 0, 1, true, 0.9));
        }
    }

    @Test void repeatedFieldsEscapesAndExactLimitsDoNotConfuseDirectWrites() throws Exception {
        for (int count : new int[]{127, 128, 129, 2_048, 20_800}) {
            String value = "中".repeat(count);
            for (String suffix : List.of("", "2件", "\n", "\"", "\\", "🧾", "\ud800且")) {
                String field = value + suffix;
                check(new Frame.Transcript(field, "agent", 1, 3, true, 1, "id", 8, "agent"));
                check(new Frame.Transcript(field, field, 1, 3, true, 1, field, 8, field));
                check(new Frame.Transcript("\n".repeat(count), field, 1, 3, true, -1, "id", 1, "agent"));
                check(new Frame.Transcript("ok", "s", 1, 3, true, -1, field, 1, "agent"));
                check(new Frame.Transcript("ok", "s", 1, 3, true, -1, "id", 1, field));
            }
        }
    }

    @Test void earlierEscapedFieldsCanConsumeTheSpaceForTheDirectValue() throws Exception {
        String speaker = "字".repeat(128);
        var input = new Frame.Transcript("\n".repeat(300), speaker, 0, 1, true, 1, "id", 0, "r");
        var fields = new JsonBytes.Fields(800);
        fields.add(input.text());
        fields.add(speaker);
        assertEquals(684, fields.measured());
        var target = io.netty.buffer.Unpooled.buffer(128, 800);
        assertNull(MediaOutput.encode(codec, input, target, fields));
        assertEquals(0, target.refCnt());
        assertNull(OutboundFrames.encode(codec, input, 800));
    }

    private void check(Frame.Transcript t) throws Exception {
        var frame = reference.createObjectNode().put("type", "transcript").put("text", t.text()).put("speaker", t.speaker())
                .put("startMillis", t.startMillis()).put("endMillis", t.endMillis())
                .put("finalResult", t.finalResult()).put("confidence", t.confidence())
                .put("segmentId", t.segmentId()).put("revision", t.revision()).put("role", t.role());
        verify(t, reference.writeValueAsString(frame));
        var wrapped = new FrameEnvelope(t, "a", "s", "t", "c", "", 1, 2, 3);
        var tree = reference.createObjectNode().put("type", "envelope").put("id", "a").put("sessionId", "s")
                .put("turnId", "t").put("correlationId", "c").put("causationId", "").put("originTimeNanos", 1)
                .put("ingestTimeNanos", 2).put("emitTimeNanos", 3);
        tree.set("frame", frame);
        verify(wrapped, reference.writeValueAsString(tree));
    }

    private void verify(Frame frame, String expected) throws Exception {
        assertEquals(expected, codec.encode(frame));
        byte[] bytes = expected.getBytes(StandardCharsets.UTF_8);
        assertNull(OutboundFrames.encode(codec, frame, bytes.length - 1));
        for (int limit : new int[]{bytes.length, 1_048_576}) {
            var wire = OutboundFrames.encode(codec, frame, limit);
            assertNotNull(wire);
            try {
                assertArrayEquals(bytes, io.netty.buffer.ByteBufUtil.getBytes(wire.content()));
                assertTrue(wire.content().capacity() <= limit);
            } finally { assertTrue(wire.release()); }
        }
    }
}
