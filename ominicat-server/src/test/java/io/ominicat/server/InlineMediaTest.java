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
        for (int size : new int[] {96, 384, 640, 3840, 8192, 48000, 65536, 524288}) {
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
        for (int value = 0; value < 256; value++) {
            wire[4312] = (byte) value;
            compare(wire);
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

    private void compare(byte[] bytes) throws Exception {
        Frame expected;
        try {
            expected = codec.decode(new String(bytes, StandardCharsets.UTF_8));
        } catch (IOException | IllegalArgumentException invalid) {
            try {
                decode(Unpooled.wrappedBuffer(bytes));
                fail("invalid document accepted");
            } catch (IOException | IllegalArgumentException rejected) { /* same rejection */ }
            return;
        }
        assertEquals(expected, decode(Unpooled.wrappedBuffer(bytes)));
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
