package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameEnvelope;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class InboundFramesTest {
    private final FrameCodec codec = new FrameCodec();

    @Test void slicedDirectHeapAndCompositeMessagesLeaveIndexesAndReferenceCountsUntouched() throws Exception {
        var random = new Random(814L);
        for (int length : new int[] {1, 2, 3, 349, 350, 351, 352, 640, 7999, 8192, 65536}) {
            byte[] bytes = new byte[length];
            random.nextBytes(bytes);
            var image = new Frame.Image(ByteBuffer.wrap(bytes), "image/png");
            for (Frame frame : List.of(image, new Frame.Audio(ByteBuffer.wrap(Arrays.copyOf(bytes, length + length % 2)),
                    16000, 1), new FrameEnvelope(image, "a", "session", "t", "c", "", 1, 2, 3))) {
                byte[] data = wire(codec.encode(frame));
                var split = Unpooled.compositeBuffer();
                split.addComponents(true, Unpooled.wrappedBuffer(data, 0, 43),
                        Unpooled.directBuffer().writeBytes(data, 43, data.length - 43));
                assertEquals(frame, decode(split));
                assertEquals(frame, decode(Unpooled.wrappedBuffer(data)));
                assertEquals(frame, direct(data));
                Arrays.fill(data, (byte) 0);
                assertEquals(ByteBuffer.wrap(bytes), image.data());
            }
        }
    }

    @Test void jsonSemanticsStayIdenticalOnEitherSideOfTheThreshold() throws Exception {
        var random = new Random(359);
        String[] tokens = {"hello", "\\u0000", "\\t", "\\\\", "a/b", "\\u2603", "\\ud83d\\ude80", "\\ud800",
                "\\udfff", "工单🎧", "\\\"", " "};
        for (int i = 0; i < 1000; i++) {
            StringBuilder value = new StringBuilder();
            for (int j = random.nextInt(60) + 1; j > 0; j--) value.append(tokens[random.nextInt(tokens.length)]);
            String json = "{\"t\\u0079pe\":\"text\",\"ignore\":{\"a\":[null, true, -2.5e3]},\"text\":\"" + value + "\"}";
            json = json + " ".repeat(Math.max(0, 510 + i % 6 - wire(json).length));
            assertEquals(codec.decode(json), direct(wire(json)));
        }
        for (int length : new int[] {511, 512, 513, 8000, 16000, 65536}) {
            String text = "{\"type\":\"text\",\"text\":\"abcd\"}";
            String padded = text + " ".repeat(length - text.length());
            assertEquals(codec.decode(padded), direct(wire(padded)));
        }
    }

    @Test void malformedOrAlternativeEncodingsCannotRelaxDocumentAndValueChecks() throws Exception {
        String valid = "{\"type\":\"text\",\"text\":\"" + "a".repeat(900) + "\"}";
        for (String suffix : List.of(" false", " there", " null", "{}", "\u0000", "\ufeff", " ]")) {
            reject(wire(valid + suffix));
        }
        for (String field : List.of("\"t\\u0065xt\":\"b\"", "\"nested\":{\"x\":1,\"x\":2}", "\"id\":" + "3".repeat(25),
                "\"bad\":\"\\uzzzz\"", "\"n\":" + "[".repeat(16) + "0" + "]".repeat(16), "\"n\":trueX")) {
            reject(wire(valid.substring(0, valid.length() - 1) + "," + field + "}"));
        }
        reject(wire("\ufeff" + valid));
        reject(valid.getBytes(StandardCharsets.UTF_16BE));
        reject(valid.getBytes(StandardCharsets.UTF_16LE));
        reject(valid.getBytes(java.nio.charset.Charset.forName("UTF-32LE")));
        reject(wire("{\"type\":\"image\",\"mimeType\":\"image/png\",\"data\":\"" + "a".repeat(8191) + "?\"}"));
        byte[] raw = wire(valid);
        raw[700] = (byte) 0xfd;
        assertEquals(codec.decode(new String(raw, StandardCharsets.UTF_8)), direct(raw));
    }

    @Test void aLargeInvalidMessageIsRejectedWithoutDisruptingTheNextExchange() throws Exception {
        String json = codec.encode(new Frame.Image(ByteBuffer.allocate(65536), "image/png"));
        try (var server = ServerAdversarialTest.server(1, json.length() + 5, 10,
                () -> (frame, next) -> next.accept(frame)).start()) {
            try (var socket = new RawWebSocketClient(server.port())) {
                assertEquals(101, socket.status);
                socket.text(json + " null");
                assertEquals(codec.error("invalid_frame", "Invalid frame fields or encoding"), socket.read().text());
                socket.text(json);
                assertEquals(json, socket.read().text());
                socket.text("{\"type\":\"end\"}");
                assertEquals("{\"type\":\"end\"}", socket.read().text());
                assertEquals(1000, socket.read().closeCode());
            }
            var empty = new OminiCatServer.Resources(0, 0, 0, 0, 0);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (!empty.equals(server.resources()) && System.nanoTime() < deadline) Thread.sleep(5);
            assertEquals(empty, server.resources());
        }
    }

    @Test void exactThresholdEscapesAndMetadataAgreeWithThePublicCodec() throws Exception {
        for (int length : new int[] {65_534, 65_535, 65_536, 65_537, 120_000}) {
            String value = "a".repeat(length);
            String plain = "{\"text\":\"" + value
                    + "\",\"metadata\":{\"data\":\"" + value + "\"},\"type\":\"text\"}";
            assertEquals(codec.decode(plain), direct(wire(plain)));
            byte[] snapshot = wire(plain);
            Frame owned = decode(Unpooled.wrappedBuffer(snapshot));
            Arrays.fill(snapshot, (byte) 0);
            assertEquals(codec.decode(plain), owned);
            for (String insert : List.of("", " ", "/", "\\n", "\\/", "\\\"", "\\\\", "\\u0000", "\\ud83d\\ude80")) {
                String json = "{\"t\\u0065xt\":\"" + value + insert
                        + "\",\"metadata\":{\"data\":\"" + value + "\"},\"type\":\"text\"}";
                Frame expected = codec.decode(json);
                byte[] data = wire(json);
                assertEquals(expected, direct(data));
                var fromHeap = decode(Unpooled.wrappedBuffer(data));
                Arrays.fill(data, (byte) 0);
                assertEquals(expected, fromHeap);
            }
        }
    }

    @Test void longTokensStillRequireValidationBeforeAFrameEscapes() throws Exception {
        String prefix = "{\"type\":\"text\",\"text\":\"" + "x".repeat(65_536);
        for (int i = 0; i < 32; i++) {
            reject(wire(prefix + (char) i + "end\"}"));
            reject(wire("{\"type\":\"text\",\"text\":\"valid\",\"extra\":{\"data\":\""
                    + "a".repeat(65_536) + (char) i + "\"}}"));
        }
        for (String suffix : List.of("", "\\", "\\a\"}", "\\uD800\\uZZZZ\"}", "\"} true", "\",\"text\":\"b\"}",
                "\",\"bad\":" + "5".repeat(25) + "}", "\",\"bad\":" + "[".repeat(16) + "0" + "]".repeat(16) + "}")) {
            reject(wire(prefix + suffix));
        }
        reject(wire("{\"type\":\"image\",\"mimeType\":\"image/png\",\"data\":\"" + "a".repeat(65_536) + "?==\"}"));
    }

    private static byte[] wire(String json) { return json.getBytes(StandardCharsets.UTF_8); }

    private void reject(byte[] bytes) {
        var old = assertThrows(Exception.class, () -> codec.decode(new String(bytes, StandardCharsets.UTF_8)));
        var actual = assertThrows(Exception.class, () -> direct(bytes));
        assertTrue(old instanceof IOException || old instanceof IllegalArgumentException);
        assertEquals(old instanceof IOException, actual instanceof IOException);
        assertEquals(old instanceof IllegalArgumentException, actual instanceof IllegalArgumentException);
    }

    private Frame direct(byte[] bytes) throws IOException {
        var input = Unpooled.directBuffer(bytes.length + 12).writeZero(7).writeBytes(bytes).writeZero(5);
        return decode(input.setIndex(7, bytes.length + 7));
    }

    private Frame decode(ByteBuf input) throws IOException {
        var frame = new TextWebSocketFrame(input);
        int start = input.readerIndex(), end = input.writerIndex();
        try { return InboundFrames.decode(codec, frame); }
        finally {
            try {
                assertEquals(start, input.readerIndex());
                assertEquals(end, input.writerIndex());
                assertEquals(1, frame.refCnt());
            } finally { assertTrue(frame.release()); }
        }
    }
}
