package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import io.ominicat.core.Frame.Signal;
import io.ominicat.core.FrameEnvelope;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class ControlFramesTest {
    private final FrameCodec codec = new FrameCodec();

    @Test void exactInputSurvivesEverySplitWithoutTakingOwnership() throws Exception {
        for (Signal signal : List.of(Signal.START, Signal.END, Signal.TURN_END, Signal.INTERRUPT)) {
            var control = new Frame.Control(signal);
            byte[] bytes = codec.encode(control).getBytes(StandardCharsets.UTF_8);
            for (int split = 0; split <= bytes.length; split++) {
                var parts = Unpooled.wrappedBuffer(
                        Unpooled.directBuffer(split + 1).writeByte(1).writeBytes(bytes, 0, split),
                        Unpooled.wrappedBuffer(Arrays.copyOfRange(bytes, split, bytes.length)));
                var wire = new TextWebSocketFrame(parts.skipBytes(1));
                try {
                    assertEquals(control, ControlFrames.decode(parts));
                    assertEquals(control, InboundFrames.decode(codec, wire));
                    assertEquals(1, parts.readerIndex());
                    assertEquals(1, parts.refCnt());
                } finally { assertTrue(wire.release()); }
            }
        }
    }

    @Test void noSingleByteChangeCanBecomeAControlByPrefixOrLength() throws Exception {
        for (Signal signal : List.of(Signal.START, Signal.END, Signal.TURN_END, Signal.INTERRUPT)) {
            var message = new TextWebSocketFrame(codec.encode(new Frame.Control(signal)));
            try {
                var bytes = message.content();
                for (int i = 0; i < bytes.readableBytes(); i++) {
                    int original = bytes.getUnsignedByte(i);
                    for (int value = 0; value < 256; value++) {
                        if (value != original) assertNull(ControlFrames.decode(bytes.setByte(i, value)));
                    }
                    bytes.setByte(i, original);
                }
                assertEquals(new Frame.Control(signal), ControlFrames.decode(bytes));
            } finally { assertTrue(message.release()); }
        }
    }

    @Test void alternateSpellingsAndEnvelopesKeepTheirFullMeaning() throws Exception {
        var control = new Frame.Control(Signal.INTERRUPT);
        var envelope = new FrameEnvelope(control, "id", "s", "t", "c", "", 1, 2, 3);
        for (String json : List.of("{ \"type\": \"interrupt\" }", "{\"type\":\"\\u0065nd\"}",
                "{\"extra\":1,\"type\":\"start\"}", codec.encode(envelope))) {
            assertEquals(codec.decode(json), regular(json));
        }
        for (String json : List.of("{\"type\":\"end\"}{}", "{\"type\":\"start\",\"type\":\"end\"}")) {
            assertThrows(IOException.class, () -> regular(json));
        }
        for (Signal signal : List.of(Signal.SPEECH_STARTED, Signal.SPEECH_STOPPED)) {
            String json = codec.encode(new Frame.Control(signal));
            assertThrows(IllegalArgumentException.class, () -> regular(json));
        }
        String expected = codec.encode(envelope);
        var actual = OutboundFrames.encode(codec, envelope, expected.length());
        assertNotNull(actual);
        try { assertEquals(expected, actual.text()); }
        finally { assertTrue(actual.release()); }
    }

    @Test void everyOutputHasExactLimitsAndPrivateWritableBytes() throws Exception {
        for (Signal signal : Signal.values()) {
            var control = new Frame.Control(signal);
            String json = codec.encode(control);
            assertNull(OutboundFrames.encode(codec, control, json.length() - 1));
            for (int repetition = 0; repetition < 2; repetition++) {
                var wire = OutboundFrames.encode(codec, control, json.length());
                assertNotNull(wire);
                try {
                    assertEquals(json, wire.text());
                    assertEquals(json.length(), wire.content().capacity());
                    wire.content().setByte(0, 0);
                } finally { assertTrue(wire.release()); }
            }
        }
    }

    private Frame regular(String json) throws IOException {
        var wire = new TextWebSocketFrame(json);
        try {
            assertNull(ControlFrames.decode(wire.content()));
            return InboundFrames.decode(codec, wire);
        } finally { assertTrue(wire.release()); }
    }
}
