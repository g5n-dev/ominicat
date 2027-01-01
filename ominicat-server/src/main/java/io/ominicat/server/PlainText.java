package io.ominicat.server;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import java.nio.charset.StandardCharsets;

/** A single unescaped text field in the exact object emitted by the public codec. */
final class PlainText {
    private static final byte[] PREFIX = "{\"type\":\"text\",\"text\":\"".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SUFFIX = {'"', '}'};
    private static final int OVERHEAD = PREFIX.length + SUFFIX.length;
    private static final long HIGH_BITS = 0x8080808080808080L;
    private static final long ONES = 0x0101010101010101L;

    private PlainText() {}

    // The parser must see every other spelling, including escapes and extra fields.
    static Frame.Text decode(ByteBuf input) {
        int length = input.readableBytes() - OVERHEAD;
        if (length < 0 || length > FrameCodec.MAX_STRING_LENGTH) return null;
        int start = input.readerIndex();
        int end = start + PREFIX.length + length;
        if (input.getByte(end) != SUFFIX[0] || input.getByte(end + 1) != SUFFIX[1]) return null;
        // Most other frames share the opening type key.
        for (int i = PREFIX.length - 1; i >= 0; i--) {
            if (input.getByte(start + i) != PREFIX[i]) return null;
        }
        start += PREFIX.length;
        if (!plain(input, start, end)) return null;
        return new Frame.Text(input.toString(start, length, StandardCharsets.UTF_8));
    }

    // Subtraction sets a high bit in a byte below the threshold. A borrow can
    // affect an adjacent byte only when one already matched. Test for any hit.
    private static boolean below(long word, long threshold) {
        return ((word - threshold) & ~word & HIGH_BITS) != 0;
    }

    private static boolean plain(ByteBuf input, int start, int end) {
        while (start <= end - Long.BYTES) {
            long word = input.getLong(start);
            if (below(word, 32 * ONES) || below(word ^ ('"' * ONES), ONES)
                    || below(word ^ ('\\' * ONES), ONES)) return false;
            start += Long.BYTES;
        }
        while (start < end) {
            if (!JsonBytes.plain(input.getUnsignedByte(start++))) return false;
        }
        return true;
    }

    static int bodyBytes(String value, int limit) {
        if (limit < OVERHEAD) return JsonBytes.OVERSIZE;
        return JsonBytes.plainBytes(value, limit - OVERHEAD);
    }

    static TextWebSocketFrame encode(String value, int bytes) {
        int size = OVERHEAD + bytes;
        var buffer = Unpooled.buffer(size, size);
        try {
            buffer.writeBytes(PREFIX);
            ByteBufUtil.reserveAndWriteUtf8(buffer, value, bytes);
            return new TextWebSocketFrame(buffer.writeBytes(SUFFIX));
        } catch (RuntimeException | Error failure) {
            buffer.release();
            throw failure;
        }
    }
}
