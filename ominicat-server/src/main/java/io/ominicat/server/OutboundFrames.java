package io.ominicat.server;

import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameEnvelope;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Prepare a single owned wire frame. A null result indicates the exact wire limit cannot be met. */
final class OutboundFrames {
    private OutboundFrames() { }

    static TextWebSocketFrame encode(FrameCodec codec, Frame frame, int limit) throws IOException {
        if (frame instanceof Frame.Control control) return ControlFrames.encode(control, limit);
        Frame payload = frame instanceof FrameEnvelope envelope ? envelope.frame() : frame;
        // A UTF-16 code unit needs at least one byte on this JSON path, even
        // for escaped or paired characters. This is only a lower bound.
        if (payload instanceof Frame.Text text && text.text().length() > limit) return null;
        if (frame instanceof Frame.Text text) {
            int bytes = PlainText.bodyBytes(text.text(), limit);
            if (bytes == JsonBytes.OVERSIZE) return null;
            if (bytes >= 0) return PlainText.encode(text.text(), bytes);
        }
        long minimum;
        JsonBytes.Fields fields = null;
        if (payload instanceof Frame.Audio audio) {
            minimum = base64Length(audio.data().remaining()) + audio.streamId().length();
        } else if (payload instanceof Frame.Image image) {
            minimum = base64Length(image.data().remaining()) + image.mimeType().length();
        } else if (payload instanceof Frame.Transcript t) {
            if ((long) t.text().length() + t.speaker().length() + t.segmentId().length() + t.role().length() > limit) {
                return null;
            }
            fields = new JsonBytes.Fields(limit);
            fields.add(t.text());
            fields.add(t.speaker());
            fields.add(t.segmentId());
            fields.add(t.role());
            int bytes = fields.measured();
            if (bytes == JsonBytes.OVERSIZE) return null;
            if (bytes == JsonBytes.FALLBACK) return text(codec.encode(frame), limit);
            minimum = bytes;
        } else {
            int capacity = codec.resultCapacity(payload, limit);
            if (capacity == JsonBytes.OVERSIZE) return null;
            if (capacity == JsonBytes.FALLBACK) return text(codec.encode(frame), limit);
            return ResultOutput.encode(codec, frame, Unpooled.buffer(capacity, limit));
        }
        if (minimum > limit) return null;
        // Use the same UTF-8 conversion for label and envelope surrogates.
        if (payload instanceof Frame.Audio audio && surrogate(audio.streamId())
                || frame instanceof FrameEnvelope e && (surrogate(e.id()) || surrogate(e.sessionId())
                || surrogate(e.turnId()) || surrogate(e.correlationId()) || surrogate(e.causationId()))) {
            return text(codec.encode(frame), limit);
        }
        // Allow for field names, numbers and a typical envelope. Escaped
        // text and larger labels may grow only up to the exact wire cap.
        int overhead = payload instanceof Frame.Transcript ? 192 : 128;
        int expected = (int) Math.min(limit, minimum + (frame == payload ? overhead : 512));
        return MediaOutput.encode(codec, frame, Unpooled.buffer(expected, limit), fields);
    }

    private static long base64Length(int binary) { return (binary + 2L) / 3 * 4; }

    private static boolean surrogate(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isSurrogate(text.charAt(i))) return true;
        }
        return false;
    }

    static TextWebSocketFrame text(String message, int limit) {
        int bytes = JsonBytes.wireBytes(message, limit);
        if (bytes == JsonBytes.OVERSIZE) return null;
        if (bytes == JsonBytes.FALLBACK) return withReplacement(message, limit);
        // The String constructor would count again and reserve worst-case space.
        var content = Unpooled.buffer(bytes, bytes);
        try {
            ByteBufUtil.reserveAndWriteUtf8(content, message, bytes);
            return new TextWebSocketFrame(content);
        } catch (RuntimeException | Error failure) {
            content.release();
            throw failure;
        }
    }

    // Netty can consume the character after a lone high surrogate as one byte.
    // Its count is only a lower bound here. Check the final UTF-8 bytes as well.
    private static TextWebSocketFrame withReplacement(String message, int limit) {
        if (ByteBufUtil.utf8Bytes(message) > limit) return null;
        byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
        return bytes.length > limit ? null : new TextWebSocketFrame(Unpooled.wrappedBuffer(bytes));
    }
}
