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

final class PlainTranscriptTest {
    private static final FrameCodec CODEC = new FrameCodec();
    private static final String HEAD = "{\"type\":\"transcript\",\"text\":\"测试🙂\",\"speaker\":\"customer\",";
    private static final String RANGE = "\"startMillis\":10,\"endMillis\":45,\"finalResult\":true,\"confidence\":0.95";
    private static final String SEGMENT = ",\"segmentId\":\"s1\",\"revision\":1";
    private static final String ROLE = "\"role\":\"user\"";
    private static final String CLASSIC = HEAD + RANGE + "}";
    private static final String STANDARD = HEAD + RANGE + SEGMENT + "," + ROLE + "}";
    private static final String STUDIO = HEAD + ROLE + "," + RANGE + SEGMENT + "}";

    @Test void threeUnescapedLayoutsPreserveAllFieldsAndBufferOwnership() throws Exception {
        for (String source : List.of(CLASSIC, STANDARD, STUDIO)) {
            for (String value : List.of("0", "-1", "-1.0", "0.0", "0.00001", "0.99999999999999999", "1", "1.0")) {
                for (boolean last : List.of(true, false)) {
                    String json = source.replace("0.95", value).replace("true", Boolean.toString(last));
                    Frame expected = CODEC.decode(json);
                    assertEquals(expected, PlainTranscript.decode(json));
                    assertEquals(expected, receive(json));
                }
            }
        }
        String edge = STANDARD.replace("s1", "x".repeat(514 - STANDARD.length()));
        assertEquals(512, edge.length());
        assertEquals(CODEC.decode(edge), PlainTranscript.decode(edge));
        assertFallback(edge.replace("user", "users"));
    }

    @Test void decimalConfidenceRoundsExactlyLikeThePublicCodec() throws Exception {
        var random = new Random(8264);
        for (int digits = 1; digits <= 18; digits++) {
            for (int sample = 0; sample < 500; sample++) {
                var value = new StringBuilder("0.");
                for (int i = 0; i < digits; i++) value.append(random.nextInt(10));
                String json = CLASSIC.replace("0.95", value);
                Frame.Transcript actual = PlainTranscript.decode(json);
                assertEquals(CODEC.decode(json), actual, json);
                assertEquals(Double.doubleToLongBits(Double.parseDouble(value.toString())),
                        Double.doubleToLongBits(actual.confidence()), json);
            }
        }
        for (String value : List.of("0.999999999", "1.000000000", "-1.000000000", "0.0000000001")) {
            String json = STANDARD.replace("0.95", value);
            assertEquals(CODEC.decode(json), PlainTranscript.decode(json));
        }
        for (String value : List.of("1.999999999", "-1.999999999")) {
            String json = STANDARD.replace("0.95", value);
            assertRejected(() -> PlainTranscript.decode(json));
            assertRejected(() -> CODEC.decode(json));
        }
    }

    @Test void suffixFilterDistinguishesRoleContentFromUnknownFields() throws Exception {
        for (String role : List.of(":", ",", "🙂", "a,role:", "用户,")) {
            String json = STANDARD.replace("user", role);
            assertEquals(CODEC.decode(json), PlainTranscript.decode(json));
        }
        for (String extra : List.of("5", "\"speaker\"", "null", "{\"role\":\"guest\"}", "[]")) {
            for (String input : List.of(CLASSIC, STANDARD, STUDIO)) {
                assertFallback(input.substring(0, input.length() - 1) + ",\"other\":" + extra + "}");
            }
        }
    }

    @Test void optionalFieldsAndOtherValidEncodingsRemainAvailable() throws Exception {
        for (String json : List.of(
                STANDARD.replace("测试🙂", "line\\n2\\\""),
                STANDARD.replace("s1", "line\\u0041"),
                STANDARD.replace("0.95", "9.5e-1"),
                STANDARD.replace("0.95", "-0.0"),
                STANDARD.replace("\"revision\":1", "\"revision\":" + Long.MAX_VALUE),
                STANDARD.replace(SEGMENT, ""),
                STANDARD.replace("," + ROLE, ""),
                STANDARD.replace(",\"revision\":1", ""),
                STANDARD.replace(",\"revision\":1", ",\"other\":{},\"revision\":1"),
                STANDARD.replace("true", " true "),
                STANDARD + " ", STUDIO.replace(HEAD, HEAD + "\"more\":null,"))) {
            assertFallback(json);
        }
    }

    @Test void malformedPrefixesCannotBypassTreeValidation() {
        for (String json : List.of(
                STANDARD.replace("s1", "s\t1"),
                STUDIO.replace("customer", "x\n"),
                STANDARD.replace("0.95", "0.95}"),
                STANDARD.replace("0.95", "0.3,\"confidence\":0.99"),
                STANDARD.replace("0.95", "0."),
                STANDARD.replace("0.95", "00.9"),
                STANDARD.replace("0.95", "1" + "0".repeat(25)),
                STANDARD.replace("true", "truee"),
                STANDARD.replace(":10,", ":010,"),
                STANDARD.replace(":10,", ":１２,"),
                STANDARD.replace(":10,", ":10.0,"),
                STANDARD.replace(":10,", ":9223372036854775808,"),
                STUDIO.replace("\"revision\":1", "\"revision\":1," + ROLE),
                STANDARD + CLASSIC, CLASSIC + "null")) {
            assertNull(PlainTranscript.decode(json), json);
            assertRejected(() -> CODEC.decode(json));
            assertRejected(() -> receive(json));
        }
    }

    @Test void everyRecognizedMutationAgreesWithThePublicDecoder() throws Exception {
        var random = new Random(902711);
        var tokens = List.of("", "}", ",", "\"", "0", ".0", ":", "\\", "-1", " ", "😺", "e3", "01", ROLE);
        for (String original : List.of(STANDARD, STUDIO, CLASSIC)) {
            for (int i = 0; i < original.length(); i++) assertNull(PlainTranscript.decode(original.substring(0, i)));
            for (int i = 0; i < 5000; i++) {
                int start = random.nextInt(original.length() + 1);
                int end = Math.min(original.length(), start + random.nextInt(4));
                String mixed = original.substring(0, start) + tokens.get(random.nextInt(tokens.size()))
                        + original.substring(end);
                Frame value;
                try { value = PlainTranscript.decode(mixed); }
                catch (IllegalArgumentException invalid) {
                    assertRejected(() -> CODEC.decode(mixed));
                    continue;
                }
                if (value != null) assertEquals(CODEC.decode(mixed), value, mixed);
            }
        }
    }

    private static void assertRejected(org.junit.jupiter.api.function.Executable action) {
        Exception failure = assertThrows(Exception.class, action);
        assertTrue(failure instanceof IOException || failure instanceof IllegalArgumentException, failure::toString);
    }

    private static void assertFallback(String json) throws Exception {
        assertNull(PlainTranscript.decode(json));
        assertEquals(CODEC.decode(json), receive(json));
    }

    private static Frame receive(String json) throws IOException {
        var bytes = Unpooled.directBuffer();
        bytes.writeInt(17);
        bytes.writeCharSequence(json, StandardCharsets.UTF_8);
        bytes.skipBytes(4);
        var wire = new TextWebSocketFrame(bytes);
        try { return InboundFrames.decode(CODEC, wire); }
        finally {
            assertEquals(4, bytes.readerIndex());
            assertEquals(1, bytes.refCnt());
            assertTrue(wire.release());
        }
    }
}
