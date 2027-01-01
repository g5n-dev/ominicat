package io.ominicat.server;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import io.ominicat.core.Frame.Signal;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Exact, unwrapped control messages. The public codec handles every other spelling. */
final class ControlFrames {
    // The VAD signals are output-only. Never infer input support from the enum.
    private static final Signal[] INPUT = {Signal.INTERRUPT, Signal.TURN_END, Signal.START, Signal.END};
    private static final byte[][] JSON = messages();

    private ControlFrames() { }

    private static byte[][] messages() {
        Signal[] signals = Signal.values();
        byte[][] messages = new byte[signals.length][];
        for (Signal signal : signals) {
            String type = signal.name().toLowerCase(Locale.ROOT);
            messages[signal.ordinal()] = ("{\"type\":\"" + type + "\"}").getBytes(StandardCharsets.US_ASCII);
        }
        return messages;
    }

    static Frame.Control decode(ByteBuf input) {
        int length = input.readableBytes();
        if (length > JSON[Signal.INTERRUPT.ordinal()].length) return null;
        for (Signal signal : INPUT) {
            byte[] message = JSON[signal.ordinal()];
            if (length == message.length && matches(input, message)) return new Frame.Control(signal);
        }
        return null;
    }

    private static boolean matches(ByteBuf input, byte[] message) {
        int start = input.readerIndex();
        for (int i = 0; i < message.length; i++) {
            if (input.getByte(start + i) != message[i]) return false;
        }
        return true;
    }

    static TextWebSocketFrame encode(Frame.Control control, int limit) {
        byte[] message = JSON[control.signal().ordinal()];
        // The caller may mutate and release the buffer. Keep the template private.
        return message.length > limit ? null : new TextWebSocketFrame(Unpooled.wrappedBuffer(message.clone()));
    }
}
