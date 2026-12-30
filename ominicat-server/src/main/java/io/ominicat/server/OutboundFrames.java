package io.ominicat.server;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameEnvelope;
import java.nio.charset.StandardCharsets;

/** Prepare a single owned wire frame. A null result indicates the exact wire limit cannot be met. */
final class OutboundFrames {
    private OutboundFrames() { }

    static TextWebSocketFrame encode(FrameCodec codec, Frame frame, int limit) throws JsonProcessingException {
        Frame payload = frame instanceof FrameEnvelope envelope ? envelope.frame() : frame;
        // A UTF-16 code unit needs at least one byte on this JSON path, even
        // for escaped or paired characters. This is only a lower bound.
        if (payload instanceof Frame.Text text && text.text().length() > limit
                || payload instanceof Frame.Transcript transcript && transcript.text().length() > limit) return null;
        int binary = payload instanceof Frame.Audio audio ? audio.data().remaining()
                : payload instanceof Frame.Image image ? image.data().remaining() : 0;
        if (binary == 0) return text(codec.encode(frame), limit);
        // The base64 alone cannot fit. Do not allocate or serialize an oversized payload.
        if (((binary + 2L) / 3) * 4 > limit) return null;
        // Use the same UTF-8 conversion for text and media metadata with surrogate code units.
        if (payload instanceof Frame.Audio audio && surrogate(audio.streamId())
                || frame instanceof FrameEnvelope e && (surrogate(e.id()) || surrogate(e.sessionId())
                || surrogate(e.turnId()) || surrogate(e.correlationId()) || surrogate(e.causationId()))) {
            return text(codec.encode(frame), limit);
        }
        byte[] utf8 = codec.encodeUtf8(frame);
        return utf8.length > limit ? null : new TextWebSocketFrame(Unpooled.wrappedBuffer(utf8));
    }

    private static boolean surrogate(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isSurrogate(text.charAt(i))) return true;
        }
        return false;
    }

    static TextWebSocketFrame text(String message, int limit) {
        // ASCII already fits in one byte per UTF-16 unit. Each valid
        // surrogate pair needs two additional bytes across its two units.
        int bytes = message.length();
        if (bytes > limit) return null;
        for (int i = 0; i < message.length(); i++) {
            char unit = message.charAt(i);
            if (unit < 0x80) continue;
            if (Character.isSurrogate(unit)) {
                if (!Character.isHighSurrogate(unit) || i + 1 == message.length()
                        || !Character.isLowSurrogate(message.charAt(i + 1))) {
                    return withReplacement(message, limit);
                }
                i++;
            }
            int extra = unit < 0x800 ? 1 : 2;
            if (extra > limit - bytes) return null;
            bytes += extra;
        }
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
