package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

final class AudioFieldsTest {
    private static final FrameCodec CODEC = new FrameCodec();
    private static final String DATA = Base64.getEncoder().encodeToString(new byte[640]);
    private static final String START = "{\"type\":\"audio\",\"data\":\"" + DATA;
    private static final String FIELDS = "\",\"sampleRate\":16000,\"channels\":1,\"streamId\":\"mic\",\"startSample\":";

    @Test void positionedPacketsAndStudioRecordingUseTheSameFormat() throws Exception {
        for (String id : List.of("mic", "麦克风🙂", " A ", "a,b", "{t}")) {
            for (String offset : List.of("-1", "0", "320", "999999999999999999")) {
                String suffix = FIELDS.replace("mic", id) + offset + "}";
                Frame expected = CODEC.decode(START + suffix);
                assertEquals(expected, exact(suffix));
                assertEquals(expected, receive(suffix));
            }
        }
        String end = FIELDS + "0}";
        String edge = end.replace("mic", "m".repeat(515 - end.length()));
        assertEquals(512, edge.length());
        assertEquals(CODEC.decode(START + edge), exact(edge));
        assertFallback(edge.replaceFirst("m{2}", "mmm"));
    }

    @Test void validDeviationsRemainAvailableThroughTheCodec() throws Exception {
        String end = FIELDS + "0}";
        for (String suffix : List.of(
                FIELDS + Long.MAX_VALUE + "}", end.replace("mic", "line\\n2"),
                end.replace("mic", "line\\u0041"), end.replace("mic", "a\\\"b"),
                FIELDS + "0,\"extra\":true}", FIELDS + "0,\"extra\":123}", FIELDS + "0,\"extra\":null}",
                FIELDS + "0,\"extra\":\"test\"}", FIELDS + "0,\"extra\":{}}", end + " ", end.replace("16000", " 16000"),
                end.replace(",\"startSample\":0", ""),
                "\",\"channels\":1,\"sampleRate\":16000}", "\",\"sampleRate\":16000,\"channels\":1}")) {
            assertFallback(suffix);
        }
    }

    @Test void malformedNumbersAndAdditionalFieldsCannotBypassTheCodec() {
        String end = FIELDS + "0}";
        for (String bad : List.of(
                FIELDS + "-2}", FIELDS + "-10}", FIELDS + "012}", FIELDS + "0.0}", FIELDS + "３}",
                FIELDS + "9223372036854775808}", FIELDS + "0,\"sampleRate\":1}", FIELDS + "1,\"data\":\"AQI=\"}",
                FIELDS + "0,\"x\":{\"x\":1,\"x\":0}}", end + "{}", end.replace("mic", "a\tb"),
                end.replace("16000", "4294983296"), end.replace("channels\":1", "channels\":4294967297"))) {
            assertNull(exact(bad));
            assertRejected(() -> CODEC.decode(START + bad));
            assertRejected(() -> receive(bad));
        }
        for (String invalid : List.of(end.replace("mic", " "), end.replace("16000", "0"),
                end.replace("channels\":1", "channels\":3"))) {
            assertRejected(() -> exact(invalid));
            assertRejected(() -> CODEC.decode(START + invalid));
            assertRejected(() -> receive(invalid));
        }
    }

    @Test void recognizedMutationsAgreeWithThePublicDecoder() throws Exception {
        var random = new Random(4800960);
        var tokens = List.of("", "}", ",", "\"", "0", ".0", ":", "\\", "-1", " ", "😺", "e3", "01", "3");
        for (String original : List.of(FIELDS + "-1}", FIELDS + "134400}")) {
            for (int end = 0; end < original.length(); end++) assertNull(exact(original.substring(0, end)));
            for (int i = 0; i < 5000; i++) {
                int start = random.nextInt(original.length() + 1);
                int stop = Math.min(original.length(), start + random.nextInt(4));
                String mixed = original.substring(0, start) + tokens.get(random.nextInt(tokens.size()))
                        + original.substring(stop);
                Frame frame;
                try { frame = exact(mixed); }
                catch (IllegalArgumentException failure) {
                    assertRejected(() -> CODEC.decode(START + mixed));
                    continue;
                }
                if (frame != null) assertEquals(CODEC.decode(START + mixed), frame);
            }
        }
    }

    private static Frame exact(String suffix) {
        var data = ByteBuffer.wrap(DATA.getBytes(StandardCharsets.US_ASCII));
        var frame = InlineMedia.audio(suffix, data);
        if (frame == null) assertEquals(0, data.position());
        return frame;
    }

    private static void assertRejected(org.junit.jupiter.api.function.Executable action) {
        Exception failure = assertThrows(Exception.class, action);
        assertTrue(failure instanceof IOException || failure instanceof IllegalArgumentException, failure::toString);
    }

    private static void assertFallback(String suffix) throws Exception {
        assertNull(exact(suffix));
        assertEquals(CODEC.decode(START + suffix), receive(suffix));
    }

    private static Frame receive(String suffix) throws IOException {
        var bytes = Unpooled.directBuffer();
        bytes.writeInt(17);
        bytes.writeCharSequence(START + suffix, StandardCharsets.UTF_8);
        bytes.skipBytes(4);
        var wire = new TextWebSocketFrame(bytes);
        try { return InboundFrames.decode(CODEC, wire); }
        finally {
            assertEquals(4, bytes.readerIndex());
            assertTrue(wire.release());
        }
    }
}
