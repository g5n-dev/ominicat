package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class PlainTextTest {
    private final FrameCodec codec = new FrameCodec();

    @Test void bothDirectionsMatchThePublicCodecAndNettyAtTheExactLimit() throws Exception {
        for (String value : List.of("", "你好", "🌍", "中\n\"\\", "\ud800", "\udfff", "\udfff\ud800",
                "x".repeat(65536), "🎉".repeat(32768), "a".repeat(512) + "\\")) check(value);
        for (int c = 0; c < 256; c++) check("a" + (char) c + "b");
        var random = new Random(30183194L);
        for (int trial = 0; trial < 1000; trial++) {
            var value = new StringBuilder();
            for (int i = random.nextInt(500); i > 0; i--) {
                int c = random.nextInt(0x110000);
                if ((trial & 1) == 0 && c >= 0xd800 && c <= 0xdfff) c = 0x1f600;
                value.appendCodePoint(c);
            }
            check(value.toString());
        }
    }

    private void check(String value) throws Exception {
        var frame = new Frame.Text(value);
        var reference = new TextWebSocketFrame(Unpooled.wrappedBuffer(
                codec.encode(frame).getBytes(StandardCharsets.UTF_8)));
        try {
            int bytes = reference.content().readableBytes();
            assertNull(OutboundFrames.encode(codec, frame, bytes - 1));
            var encoded = OutboundFrames.encode(codec, frame, bytes);
            try {
                assertEquals(reference.content(), encoded.content());
                assertEquals(codec.decode(reference.text()), InboundFrames.decode(codec, encoded));
                assertEquals(1, encoded.refCnt());
            } finally { assertTrue(encoded.release()); }
        } finally { assertTrue(reference.release()); }
    }

    @Test void jsonBodyAndWireLengthsAgreeWithUtf8AcrossTheCharacterRange() throws Exception {
        int overhead = codec.encode(new Frame.Text("")).getBytes(StandardCharsets.UTF_8).length;
        assertEquals(JsonBytes.OVERSIZE, JsonBytes.wireBytes("x", Integer.MIN_VALUE));
        assertEquals(JsonBytes.OVERSIZE, PlainText.bodyBytes("x", Integer.MIN_VALUE));
        for (int unit = 0; unit <= Character.MAX_VALUE; unit++) {
            String value = Character.toString((char) unit);
            if (Character.isSurrogate((char) unit)) {
                assertEquals(JsonBytes.FALLBACK, JsonBytes.wireBytes(value, 4));
                assertEquals(JsonBytes.FALLBACK, PlainText.bodyBytes(value, overhead + 4));
            } else if (unit < 32 || unit == '"' || unit == '\\') {
                assertEquals(1, JsonBytes.wireBytes(value, 1));
                assertEquals(JsonBytes.FALLBACK, PlainText.bodyBytes(value, overhead + 1));
            } else {
                checkSize(value, overhead);
            }
        }

        // Check all supplementary characters in groups, including the exact
        // last pair of a full buffer and a limit one byte too small.
        for (int high = Character.MIN_HIGH_SURROGATE; high <= Character.MAX_HIGH_SURROGATE; high++) {
            var block = new StringBuilder(2048);
            for (int low = Character.MIN_LOW_SURROGATE; low <= Character.MAX_LOW_SURROGATE; low++) {
                block.append((char) high).append((char) low);
            }
            checkSize(block.toString(), overhead);
        }
    }

    private static void checkSize(String value, int overhead) {
        int bytes = value.getBytes(StandardCharsets.UTF_8).length;
        assertEquals(bytes, JsonBytes.wireBytes(value, bytes));
        assertEquals(bytes, PlainText.bodyBytes(value, overhead + bytes));
        assertEquals(JsonBytes.OVERSIZE, JsonBytes.wireBytes(value, bytes - 1));
        assertEquals(JsonBytes.OVERSIZE, PlainText.bodyBytes(value, overhead + bytes - 1));
    }

    @Test void everyAdjacentBytePairAtEveryLaneMatchesScalarJsonRules() throws Exception {
        byte[] wire = codec.encode(new Frame.Text("a".repeat(17))).getBytes(StandardCharsets.UTF_8);
        int body = wire.length - 2 - 17;
        int split = body + 4;
        var input = Unpooled.wrappedBuffer(Unpooled.wrappedBuffer(wire, 0, split),
                Unpooled.wrappedBuffer(wire, split, wire.length - split));
        try {
            // Include an unaligned long spanning the component boundary and a pair
            // straddling two longs. Byte acceptance is separate from UTF-8 decoding.
            for (int offset = 0; offset < 8; offset++) {
                for (int pair = 0; pair <= 0xffff; pair++) {
                    input.setShort(body + offset, pair);
                    boolean plain = literalByte(pair >>> 8) && literalByte(pair & 255);
                    if (plain != (PlainText.decode(input) != null)) {
                        fail("Unexpected JSON classification at " + offset + " for " + pair);
                    }
                }
                input.setShort(body + offset, 0x6161);
            }
            assertEquals(0, input.readerIndex());
            assertEquals(wire.length, input.readableBytes());
        } finally { assertTrue(input.release()); }
    }

    private static boolean literalByte(int value) {
        return value >= 0x20 && value != 0x22 && value != 0x5c;
    }

    @Test void alternateSpellingsAndMalformedObjectsStayWithJackson() throws Exception {
        for (String json : List.of("{\"type\":\"text\",\"text\":\"x\",\"text\":\"y\"}",
                "{\"type\":\"text\",\"text\":\"a\"}{\"type\":\"text\",\"text\":\"b\"}",
                "{\"type\":\"text\",\"text\":\"x\",\"type\":\"image\"}",
                "{\"type\":\"text\",\"text\":\"\\n\"}", "{\"type\":\"text\",\"text\":\"\\u0041\"}",
                "{\"text\":\"v\",\"type\":\"text\"}", "{\"type\":\"text\",\"text\":\"x\",\"extra\":\"\"}",
                "{\"type\":\"text\",\"text\":\"\"} ", "{\"type\":\"text\",\"text\":\"x\"y\"}",
                "{\"type\":\"text\",\"text\":\"}")) {
            compareParser(json);
        }
        for (int c = 0; c < 32; c++) compareParser("{\"type\":\"text\",\"text\":\"a" + (char) c + "b\"}");
    }

    private void compareParser(String json) throws Exception {
        var message = new TextWebSocketFrame(json);
        try {
            assertNull(PlainText.decode(message.content()));
            Frame expected;
            try { expected = codec.decode(json); }
            catch (IOException | IllegalArgumentException invalid) {
                assertThrows(invalid.getClass(), () -> InboundFrames.decode(codec, message));
                return;
            }
            assertEquals(expected, InboundFrames.decode(codec, message));
        } finally { assertTrue(message.release()); }
    }

    @Test void directCompositeInputBorrowsOnlyItsReadableRange() throws Exception {
        String value = "☺️🚀".repeat(2048);
        var expected = new Frame.Text(value);
        byte[] bytes = codec.encode(expected).getBytes(StandardCharsets.UTF_8);
        for (int split : new int[]{1, 22, 25, bytes.length - 1}) {
            var first = Unpooled.directBuffer().writeZero(7).writeBytes(bytes, 0, split);
            var last = Unpooled.wrappedBuffer(bytes, split, bytes.length - split);
            var input = Unpooled.wrappedBuffer(first, last).skipBytes(7);
            try {
                assertEquals(expected, PlainText.decode(input));
                assertEquals(7, input.readerIndex());
                assertEquals(1, input.refCnt());
            } finally { assertTrue(input.release()); }
            assertEquals(0, first.refCnt());
            assertEquals(0, last.refCnt());
        }
    }
}
