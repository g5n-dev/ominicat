package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.buffer.Unpooled;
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
        for (int length : new int[] {1, 2, 3, 4, 95, 96, 97, 98, 191, 192, 193, 194, 383, 384, 385, 386, 640,
                1535, 1536, 1537, 1538, 2047, 2048, 2049,
                3071, 3072, 3073, 3074, 16383, 16384, 65536, 600000}) {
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

    @Test void aBoundedOutputReleasesItsBufferOnOverflowAndFailure() throws Exception {
        var image = new Frame.Image(ByteBuffer.allocate(5000), "image/png");
        var tooSmall = Unpooled.buffer(16, 4000);
        assertNull(MediaOutput.encode(codec, image, tooSmall));
        assertEquals(0, tooSmall.refCnt());

        var failed = Unpooled.buffer(16, 4000);
        record Broken(String value) implements Frame {
            @Override public String value() { throw new IllegalStateException("failed value"); }
        }
        assertThrows(IllegalArgumentException.class, () -> MediaOutput.encode(codec, new Broken("x"), failed));
        assertEquals(0, failed.refCnt());

        var target = Unpooled.buffer(16, 8000);
        var result = MediaOutput.encode(codec, image, target);
        assertNotNull(result);
        try {
            assertSame(target, result.content());
            assertEquals(codec.encode(image), result.text());
        } finally { assertTrue(result.release()); }
        assertEquals(0, target.refCnt());
    }

    @Test void oversizedFieldsAndCombinationsHonorTheSameExactWireBoundary() throws Exception {
        String large = "a".repeat(65_536);
        var bytes = ByteBuffer.allocate(640);
        for (Frame value : List.of(
                new Frame.Audio(bytes, 16_000, 1, large, 0),
                new Frame.Audio(bytes, 16_000, 1, "s".repeat(200), 0),
                new Frame.Audio(bytes, 16_000, 1, "声".repeat(130), 0),
                new Frame.Image(bytes, "image/" + large),
                new Frame.Transcript("ok", "s", 1, 2, true, 1, "id", 1, large),
                new Frame.Transcript("ok", large, 1, 2, true, 1, "id", 1, "role"),
                new Frame.Transcript("ok", "s", 1, 2, true, 1, large, 1, "role"))) {
            assertNull(OutboundFrames.encode(codec, value, 1024));
            var wrapped = new FrameEnvelope(value, "a", "b", "c", "d", "", 0, 0, 0);
            assertNull(OutboundFrames.encode(codec, wrapped, 1024));
            check(value);
            check(wrapped);
        }
    }

    @Test void escapedLabelsCanGrowPastTheInitialEstimateWithoutChangingWireBytes() throws Exception {
        String label = "左右\n\\\"\u0001".repeat(4000);
        var audio = new Frame.Audio(ByteBuffer.allocate(960), 24_000, 1, label, 240);
        for (Frame frame : List.of(audio, new FrameEnvelope(audio, "消息", "s", "t", "c", "", 1, 2, 3))) {
            check(frame);
            byte[] expected = codec.encode(frame).getBytes(StandardCharsets.UTF_8);
            var actual = OutboundFrames.encode(codec, frame, 1024 * 1024);
            assertNotNull(actual);
            try {
                assertArrayEquals(expected, io.netty.buffer.ByteBufUtil.getBytes(actual.content()));
                assertTrue(actual.content().capacity() <= 1024 * 1024);
            } finally { assertTrue(actual.release()); }
            assertEquals(0, actual.refCnt());
        }
    }

    @Test void stereoAudioAndEnvelopeHaveIndependentWireVectorsAcrossBase64Tails() throws Exception {
        var random = new Random(17);
        for (int length : new int[]{92, 96, 100, 480, 640, 960, 1536, 1920, 3072, 3076, 3080, 3840, 48000}) {
            byte[] pcm = new byte[length];
            random.nextBytes(pcm);
            var audio = new Frame.Audio(ByteBuffer.wrap(pcm), 24000, 2, "左右", 9_007_199_254_740_999L);
            var envelope = new FrameEnvelope(audio, "aa", "s", "t", "c", "cause", -1, 0, 10);
            String media = "{\"type\":\"audio\",\"data\":\"" + Base64.getEncoder().encodeToString(pcm)
                    + "\",\"sampleRate\":24000,\"channels\":2,\"streamId\":\"左右\",\"startSample\":9007199254740999}";
            String event = "{\"type\":\"envelope\",\"id\":\"aa\",\"sessionId\":\"s\",\"turnId\":\"t\","
                    + "\"correlationId\":\"c\",\"causationId\":\"cause\",\"originTimeNanos\":-1,"
                    + "\"ingestTimeNanos\":0,\"emitTimeNanos\":10,\"frame\":" + media + "}";
            assertEquals(media, codec.encode(audio));
            assertEquals(event, codec.encode(envelope));
            check(audio);
            check(envelope);
            assertEquals(ByteBuffer.wrap(pcm), audio.data());
        }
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
