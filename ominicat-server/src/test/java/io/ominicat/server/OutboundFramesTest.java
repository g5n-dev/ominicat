package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameEnvelope;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class OutboundFramesTest {
    private final FrameCodec codec = new FrameCodec();

    @Test void publicEncoderRetainsExactAlphabetPaddingFieldOrderAndReadOnlyOwnership() throws Exception {
        var random = new Random(293);
        for (int length : new int[] {1, 2, 3, 4, 640, 2047, 2048, 2049, 16383, 16384, 65536}) {
            byte[] bytes = new byte[length];
            random.nextBytes(bytes);
            String expected = Base64.getEncoder().encodeToString(bytes);
            var original = ByteBuffer.allocateDirect(length + 2);
            original.position(1).put(bytes).flip().position(1);
            var image = new Frame.Image(original, "image/png");
            original.put(1, (byte) (bytes[0] ^ 1));
            assertEquals("{\"type\":\"image\",\"data\":\"" + expected + "\",\"mimeType\":\"image/png\"}", codec.encode(image));
            check(image);
            check(new FrameEnvelope(image, "id", "session", "turn", "correlation", "", 1, 2, 3));
            assertEquals(ByteBuffer.wrap(bytes), image.data());
        }
    }

    @Test void exactNettyBytesAndOneByteRejectionIncludeMetadataAndEscapes() throws Exception {
        for (String id : List.of("default", "中文☕", "emoji😀", "control\b\n\t/\\\"", "isolated\ud800", "\udc00X",
                "a".repeat(7999) + "🎯")) {
            var audio = new Frame.Audio(ByteBuffer.wrap(new byte[]{-1, 1}), 16000, 1, id, 42);
            check(audio);
            check(new FrameEnvelope(audio, "🌏", "测试", "turn", "id", "", 1, 2, 3));
            check(new Frame.Text(id));
            check(new Frame.Transcript(id, "agent", 0, 1, true, 1.0));
        }
        check(new Frame.Control(Frame.Signal.INTERRUPT));
        check(new Frame.Transcript("hi!", "role", 0, 1, true, 0.75));
    }

    @Test void impossibleBase64LengthCanBeRejectedBeforeMaterializingTheMessage() throws Exception {
        var large = new Frame.Image(ByteBuffer.allocate(1024 * 1024), "image/webp");
        assertNull(OutboundFrames.encode(codec, large, 1024));
        assertNull(OutboundFrames.encode(codec, new FrameEnvelope(large, "1", "2", "3", "4", "", 1, 2, 3), 1024));
        assertEquals(1024 * 1024, large.data().remaining());
    }

    @Test void exactMessageLimitsApplyOnTheSocketAndBothClosePathsReleaseTheReservation() throws Exception {
        byte[] bytes = new byte[65536];
        new Random(91).nextBytes(bytes);
        for (Frame output : List.of(new Frame.Text("s".repeat(65536)),
                new Frame.Transcript("界😀".repeat(1024), "agent", 0, 1, true, 1.0),
                new Frame.Image(ByteBuffer.wrap(bytes), "image/webp"),
                new Frame.Audio(ByteBuffer.wrap(bytes), 16000, 1, "呼叫", 168),
                new FrameEnvelope(new Frame.Audio(ByteBuffer.wrap(bytes), 48000, 2),
                        "id", "session", "turn", "correlation", "source", 1, 2, 3))) {
            byte[] expected = codec.encode(output).getBytes(StandardCharsets.UTF_8);
            for (int limit : new int[] {expected.length, expected.length - 1, 1024}) {
                try (var server = ServerAdversarialTest.server(1, limit, 10,
                        () -> (frame, next) -> next.accept(frame instanceof Frame.Text ? output : frame)).start()) {
                    try (var socket = new RawWebSocketClient(server.port())) {
                        assertEquals(101, socket.status);
                        socket.text(codec.encode(new Frame.Text("send")));
                        if (limit == expected.length) {
                            var message = socket.read();
                            assertEquals(1, message.opcode());
                            assertArrayEquals(expected, message.payload());
                            String end = codec.encode(new Frame.Control(Frame.Signal.END));
                            socket.text(end);
                            assertEquals(end, socket.read().text());
                        }
                        var close = socket.read();
                        assertEquals(8, close.opcode());
                        assertEquals(limit == expected.length ? 1000 : 1013, close.closeCode());
                    }
                    var empty = new OminiCatServer.Resources(0, 0, 0, 0, 0);
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                    while (!empty.equals(server.resources()) && System.nanoTime() < deadline) Thread.sleep(5);
                    assertEquals(empty, server.resources());
                }
            }
        }
    }

    @Test void exactAllocationPreservesUtf8AcrossAllSurrogateBoundariesAndLargePayloads() {
        // First check the sizing invariant, including malformed pairs.
        for (int i = 0; i <= Character.MAX_VALUE; i++) {
            String value = "a\ud800" + (char) i + "\udfff" + (char) i;
            checkText(value);
        }
        for (String value : List.of("OK", "abc".repeat(10_001), "文字".repeat(9000),
                "🙂".repeat(4096), "中 A \u0000 \udfff".repeat(8193))) checkText(value);
    }

    private static void checkText(String message) {
        byte[] expected = message.getBytes(StandardCharsets.UTF_8);
        int size = expected.length;
        var reference = new TextWebSocketFrame(message);
        try {
            // Netty sizing remains a lower bound for lone surrogate cases.
            assertEquals(reference.content().readableBytes(), io.netty.buffer.ByteBufUtil.utf8Bytes(message));
            assertTrue(reference.content().readableBytes() <= size);
            assertNull(OutboundFrames.text(message, size - 1));
            var exact = OutboundFrames.text(message, size);
            assertNotNull(exact);
            try {
                assertArrayEquals(expected, io.netty.buffer.ByteBufUtil.getBytes(exact.content()));
                assertEquals(size, exact.content().capacity());
                assertEquals(size, exact.content().maxCapacity());
            } finally { assertTrue(exact.release()); }
        } finally { assertTrue(reference.release()); }
    }

    private void check(Frame frame) throws Exception {
        var expected = new TextWebSocketFrame(codec.encode(frame));
        try {
            int size = expected.content().readableBytes();
            assertNull(OutboundFrames.encode(codec, frame, size - 1));
            var actual = OutboundFrames.encode(codec, frame, size);
            assertNotNull(actual);
            try {
                assertEquals(expected.content(), actual.content());
                assertEquals(1, actual.refCnt());
            } finally { assertTrue(actual.release()); }
        } finally { assertTrue(expected.release()); }
    }
}
