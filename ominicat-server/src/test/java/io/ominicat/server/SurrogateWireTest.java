package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameEnvelope;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class SurrogateWireTest {
    private final FrameCodec codec = new FrameCodec();

    @Test void loneHalvesNeverConsumeTheFollowingCharacterOrCorruptJson() throws Exception {
        for (String value : List.of("\ud800且", "\ud800丠", "\ud800丢", "\ud800中", "\ud800🙂",
                "\ud800\udfff", "\udfff中", "🌏\ud800", "🚀\ud800\ud800🙂\\\t", "\ud800\uffff")) {
            String normalized = new String(value.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
            check(new Frame.Text(value), new Frame.Text(normalized));
            check(new Frame.Transcript(value, value, 1, 2, true, 1.0),
                    new Frame.Transcript(normalized, normalized, 1, 2, true, 1.0));
            var audio = new Frame.Audio(ByteBuffer.wrap(new byte[]{1, 2}), 16000, 1, value, 0);
            check(audio, new Frame.Audio(audio.data(), 16000, 1, normalized, 0));
            check(new FrameEnvelope(new Frame.Text("ok"), "i", "s", "t", value, "", 1, 2, 3),
                    new FrameEnvelope(new Frame.Text("ok"), "i", "s", "t", normalized, "", 1, 2, 3));
        }
    }

    private void check(Frame input, Frame expected) throws Exception {
        byte[] bytes = codec.encode(expected).getBytes(StandardCharsets.UTF_8);
        assertNull(OutboundFrames.encode(codec, input, bytes.length - 1));
        var actual = OutboundFrames.encode(codec, input, bytes.length);
        assertNotNull(actual);
        try {
            assertEquals(bytes.length, actual.content().readableBytes());
            String valid = StandardCharsets.UTF_8.newDecoder().decode(actual.content().nioBuffer()).toString();
            assertEquals(codec.encode(expected), valid);
            assertEquals(expected, codec.decode(valid));
        } finally { assertTrue(actual.release()); }
    }

    @Test void escapedLoneHalfOnTheSocketLeavesTheNextTurnIntact() throws Exception {
        try (var server = ServerAdversarialTest.server(1, 4096, 10, () -> (frame, next) -> next.accept(frame)).start();
             var socket = new RawWebSocketClient(server.port())) {
            assertEquals(101, socket.status);
            socket.text("{\"type\":\"text\",\"text\":\"\\uD800且\"}");
            var response = socket.read();
            assertEquals(1, response.opcode());
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(response.payload())).toString();
            assertEquals(new Frame.Text("?且"), codec.decode(json));
            String next = codec.encode(new Frame.Text("继续 🚀"));
            socket.text(next);
            assertEquals(next, socket.read().text());
            String end = codec.encode(new Frame.Control(Frame.Signal.END));
            socket.text(end);
            assertEquals(end, socket.read().text());
            assertEquals(1000, socket.read().closeCode());
        }
    }
}
