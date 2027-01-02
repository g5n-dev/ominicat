package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class InlineMediaTest {
    private final FrameCodec codec = new FrameCodec();

    @Test void codecAndStudioFieldOrdersProduceIndependentImmutableFrames() throws Exception {
        Random random = new Random(8182);
        for (int size : new int[] {96, 384, 386, 388, 640, 3840, 8192, 48000, 65536, 524288}) {
            byte[] content = new byte[size];
            random.nextBytes(content);
            var audio = new Frame.Audio(ByteBuffer.wrap(content), 16000, 1, "麦克风🌐", 9);
            var image = new Frame.Image(ByteBuffer.wrap(content), "image/webp");
            String base64 = Base64.getEncoder().encodeToString(content);
            for (String document : List.of(codec.encode(audio), codec.encode(image),
                    "{\"type\":\"image\",\"mimeType\":\"image/webp\",\"data\":\"" + base64 + "\"}")) {
                Frame expected = codec.decode(document);
                byte[] wire = document.getBytes(StandardCharsets.UTF_8);
                var direct = Unpooled.directBuffer(wire.length + 11).writeZero(11).writeBytes(wire).skipBytes(11);
                assertEquals(expected, decode(direct));
                int cut = wire.length / 2;
                var composite = Unpooled.wrappedBuffer(Unpooled.wrappedBuffer(wire, 0, cut),
                        Unpooled.wrappedBuffer(wire, cut, wire.length - cut));
                Frame split = decode(composite);
                Frame heap = decode(Unpooled.wrappedBuffer(wire));
                Arrays.fill(wire, (byte) 0);
                assertEquals(expected, heap);
                assertEquals(expected, split);
            }
        }
    }

    @Test void everyByteInsideTheDataStringAgreesWithTheFullJsonAndBase64Decoders() throws Exception {
        byte[] wire = ("{\"type\":\"image\",\"data\":\"" + "A".repeat(8192) + "\",\"mimeType\":\"image/png\"}")
                .getBytes(StandardCharsets.UTF_8);
        for (int index = 4312; index < 4320; index++) {
            for (int value = 0; value < 256; value++) {
                wire[index] = (byte) value;
                compare(wire);
            }
            wire[index] = 'A';
        }
    }

    @Test void anOptimizedPayloadCannotHideInvalidMetadataEscapesOrAdditionalDocuments() throws Exception {
        String data = "x".repeat(8192);
        String prefix = "{\"type\":\"image\",\"data\":\"";
        String suffix = "\",\"mimeType\":\"image/png\"}";
        for (String part : List.of("", "=", "==", "x", "xxx", "AA==", "AB=", "/", "\\/", "\\u002F",
                "\\uZZZZ", "\\\"", "\\\\", " ", "\r", "\u0000", "Ā", "🚀", "\t", "====", "AA==ABCD")) {
            compare((prefix + data + part + suffix).getBytes(StandardCharsets.UTF_8));
        }
        for (String rest : List.of("", "\"", "\"}", "\",", suffix, suffix + "[]", suffix + " false",
                "\",\"mimeType\":\"image/png\",\"type\":\"image\"}",
                "\",\"mimeType\":\"image/png\",\"data\":\"AQ==\"}", "\",\"data\":\"AAAA" + suffix,
                "\",\"extra\":{\"x\":0,\"x\":1},\"mimeType\":\"image/png\"}",
                "\",\"extra\":" + "1".repeat(25) + ",\"mimeType\":\"image/png\"}",
                "\",\"extra\":" + "[".repeat(16) + "]".repeat(16) + ",\"mimeType\":\"image/png\"}",
                "\",\"extra\":\"" + "b".repeat(5000) + suffix)) {
            compare((prefix + data + rest).getBytes(StandardCharsets.UTF_8));
        }
        for (String mime : List.of("image/png", "image\\/png", "image/png\\\"", "text/plain",
                "image/jpg\",\"data\":\"AA==", "image/png\",\"other\":\"x")) {
            String document = "{\"type\":\"image\",\"mimeType\":\"" + mime + "\",\"data\":\"" + data + "\"}";
            compare(document.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test void longFieldsAndDuplicateKeysCannotMoveTheEndOfThePayload() throws Exception {
        String data = "ABCD".repeat(8192);
        String image = "{\"type\":\"image\",\"data\":\"" + data + "\"";
        String mime = ",\"mimeType\":\"image/png\"";
        String studio = "{\"type\":\"image\",\"mimeType\":\"image/png\",\"data\":\"" + data + "\"";
        String audio = "{\"type\":\"audio\",\"data\":\"" + data + "\"";
        String rate = ",\"sampleRate\":16000,\"channels\":1,\"streamId\":\"mic\",\"startSample\":320";
        for (int width : new int[] {128, 4095, 4096, 4097, 5000, 5001}) {
            String other = ",\"note\":\"" + "v".repeat(width) + "\"";
            for (String object : List.of(image + other + mime, image + mime + other,
                    studio + other, audio + other + rate, audio + rate + other)) {
                for (String tail : List.of("}", "}[]", ",\"data\":\"AAAA\"}", ",\"escape\":\"\\u0041\"}")) {
                    compare((object + tail).getBytes(StandardCharsets.UTF_8));
                }
            }
        }
    }

    @Test void adjacentBytesCannotHideAQuoteOrEscapeInAnyLane() {
        String prefix = "{\"type\":\"image\",\"data\":\"";
        byte[] wire = (prefix + "A".repeat(32) + "\"}").getBytes(StandardCharsets.US_ASCII);
        ByteBuf input = Unpooled.wrappedBuffer(wire);
        try {
            for (int lane = 0; lane < Long.BYTES; lane++) {
                int at = prefix.length() + 8 + lane;
                for (int pair = 0; pair <= 0xffff; pair++) {
                    wire[at] = (byte) (pair >>> 8);
                    wire[at + 1] = (byte) pair;
                    // A scalar oracle checks byte order, including the boundary
                    // between two words and borrows from neighboring bytes.
                    int end = at;
                    while (wire[end] != '"' && wire[end] != '\\') end++;
                    var media = InlineMedia.locate(input);
                    if (wire[end] == '\\') assertNull(media);
                    else assertEquals(end, media.end());
                }
                wire[at] = wire[at + 1] = 'A';
            }
        } finally {
            assertTrue(input.release());
        }
    }

    @Test void theFirstEscapeOrQuoteWinsAtEveryWordOffset() throws Exception {
        String prefix = "{\"type\":\"image\",\"data\":\"";
        String suffix = "\",\"mimeType\":\"image/png\"}";
        // Values with high bytes, quotes and escapes in the same word must
        // never cause the scanner to skip an earlier delimiter.
        for (int lane = 0; lane < Long.BYTES; lane++) {
            for (String value : List.of("\"", "\\u0041", "\\/", "\\\"", "\\uZ001", "中\"", "\"\\", "\t", "=")) {
                String json = prefix + "A".repeat(512 + lane) + value + "A".repeat(1024 - lane) + suffix;
                compare(json.getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    @Test void mixedBuffersAndVariableMetadataMatchTheFullCodec() throws Exception {
        Random random = new Random(910763);
        int iterations = Integer.getInteger("ominicat.inline.cases", 384);
        assertTrue(iterations >= 1);
        String[] tokens = {"", "A", "\"", "}", "=", "\\u0041", "\u0001", "三", "\\\\", "\",\"data\":\"",
                "\",\"mimeType\":\"", "\",\"sampleRate\":", "\",\"x\":\"", "\",\"x\":\"" + "t".repeat(4097)};
        for (int i = 0; i < iterations; i++) {
            int size = switch (random.nextInt(5)) {
                case 0 -> 384 + random.nextInt(80) - 64;
                case 3 -> 6144 + random.nextInt(96) - 80;
                case 1 -> 3072 + random.nextInt(96) - 80;
                case 2 -> 49152 + random.nextInt(96) - 80;
                default -> random.nextInt(8192) + 640;
            };
            byte[] bytes = new byte[size & ~1];
            random.nextBytes(bytes);
            String data = Base64.getEncoder().encodeToString(bytes);
            String extra = "\",\"other\":\"" + "v".repeat(random.nextInt(192) + (random.nextBoolean() ? 3968 : 0));
            String prefix;
            String suffix;
            switch (random.nextInt(3)) {
                case 0 -> {
                    prefix = "{\"type\":\"audio\",\"data\":\"";
                    suffix = "\",\"sampleRate\":16000,\"channels\":1,\"streamId\":\"stream\",\"startSample\":0}";
                }
                case 1 -> {
                    prefix = "{\"type\":\"image\",\"data\":\"";
                    suffix = "\",\"mimeType\":\"image/png\"}";
                }
                default -> {
                    prefix = "{\"type\":\"image\",\"mimeType\":\"image/png\",\"data\":\"";
                    suffix = "\"}";
                }
            }
            String json = prefix + data + (random.nextBoolean() ? extra : "") + suffix;
            if (random.nextInt(4) != 0) {
                int at = switch (random.nextInt(4)) {
                    case 0 -> json.length() - 4096 + random.nextInt(16) - 8;
                    case 1 -> prefix.length() + data.length() + random.nextInt(16) - 8;
                    default -> random.nextInt(json.length());
                };
                at = Math.max(0, Math.min(at, json.length()));
                json = json.substring(0, at) + tokens[random.nextInt(tokens.length)]
                        + json.substring(Math.min(json.length(), at + random.nextInt(3)));
            }

            byte[] wire = json.getBytes(StandardCharsets.UTF_8);
            int cut = Math.max(1, (random.nextBoolean() ? wire.length - 4096 : prefix.length() + data.length())
                    + random.nextInt(16) - 8);
            cut = Math.min(wire.length - 1, cut);
            ByteBuf buffer = switch (i % 3) {
                case 0 -> Unpooled.wrappedBuffer(wire);
                case 1 -> Unpooled.directBuffer(wire.length + 7).writeZero(7).writeBytes(wire).skipBytes(7);
                default -> Unpooled.wrappedBuffer(Unpooled.wrappedBuffer(wire, 0, cut),
                        Unpooled.wrappedBuffer(wire, cut, wire.length - cut));
            };
            compare(json, buffer);
        }
    }

    private void compare(byte[] bytes) throws Exception {
        compare(new String(bytes, StandardCharsets.UTF_8), Unpooled.wrappedBuffer(bytes));
    }

    private void compare(String json, ByteBuf input) throws Exception {
        Frame expected;
        try {
            expected = codec.decode(json);
        } catch (IOException | IllegalArgumentException invalid) {
            try {
                decode(input);
                fail("invalid document accepted");
            } catch (IOException | IllegalArgumentException rejected) { /* same rejection */ }
            return;
        }
        assertEquals(expected, decode(input));
    }

    private Frame decode(ByteBuf input) throws IOException {
        int index = input.readerIndex();
        var message = new TextWebSocketFrame(input);
        try { return InboundFrames.decode(codec, message); }
        finally {
            assertEquals(index, input.readerIndex());
            assertTrue(message.release());
        }
    }
}
