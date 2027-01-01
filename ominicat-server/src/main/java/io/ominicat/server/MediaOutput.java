package io.ominicat.server;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import java.io.IOException;
import java.io.OutputStream;

/** Jackson output for one WebSocket frame. Owns its bytes until a complete frame takes them. */
final class MediaOutput extends OutputStream {
    private final ByteBuf content;
    private final JsonBytes.Fields fields;
    private boolean exceeded;

    private MediaOutput(ByteBuf content, JsonBytes.Fields fields) {
        this.content = content;
        this.fields = fields;
    }

    /** Only the immutable field checked during sizing may skip JSON escaping. */
    static final class StringField extends JsonSerializer<String> {
        @Override public void serialize(String value, JsonGenerator json, SerializerProvider serializers)
                throws IOException {
            if (json.getOutputTarget() instanceof MediaOutput out && out.fields != null) {
                int bytes = out.fields.literalBytes(value);
                if (bytes >= 0) {
                    // Start one JSON value and drain the prefix before writing its contents.
                    json.writeRawValue("\"");
                    json.flush();
                    out.writeLiteral(value, bytes);
                    json.writeRaw('"');
                    return;
                }
            }
            json.writeString(value);
        }
    }

    private void writeLiteral(String value, int bytes) {
        if (bytes > content.maxWritableBytes()) exceeded = true;
        else if (!exceeded) ByteBufUtil.reserveAndWriteUtf8(content, value, bytes);
    }

    /** Takes ownership of an empty buffer with the wire limit as its maximum capacity. */
    static TextWebSocketFrame encode(FrameCodec codec, Frame frame, ByteBuf content) throws IOException {
        return encode(codec, frame, content, null);
    }

    static TextWebSocketFrame encode(FrameCodec codec, Frame frame, ByteBuf content,
                                     JsonBytes.Fields fields) throws IOException {
        boolean transferred = false;
        try {
            var output = new MediaOutput(content, fields);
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
