package io.ominicat.server;

import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import java.io.IOException;
import java.io.OutputStream;

/** Jackson output for one WebSocket frame. Owns its bytes until a complete frame takes them. */
final class MediaOutput extends OutputStream {
    private final ByteBuf content;
    private boolean exceeded;

    private MediaOutput(ByteBuf content) { this.content = content; }

    /** Takes ownership of an empty buffer with the wire limit as its maximum capacity. */
    static TextWebSocketFrame encode(FrameCodec codec, Frame frame, ByteBuf content) throws IOException {
        boolean transferred = false;
        try {
            var output = new MediaOutput(content);
            codec.writeUtf8(output, frame);
            if (output.exceeded) return null;
            var message = new TextWebSocketFrame(content);
            transferred = true;
            return message;
        } finally {
            if (!transferred) content.release();
        }
    }

    // The lower bound on input size is checked before encoding. Escapes may
    // still exceed the wire limit. Never retain a partial frame or grow past it.
    @Override public void write(byte[] data, int offset, int length) {
        if (length > content.maxWritableBytes()) exceeded = true;
        else if (!exceeded) content.writeBytes(data, offset, length);
    }

    @Override public void write(int value) {
        if (content.maxWritableBytes() == 0) exceeded = true;
        else if (!exceeded) content.writeByte(value);
    }
}
