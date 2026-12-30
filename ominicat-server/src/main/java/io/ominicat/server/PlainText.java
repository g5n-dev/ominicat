package io.ominicat.server;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import java.nio.charset.StandardCharsets;

/** A single unescaped text field in the exact object emitted by the public codec. */
final class PlainText {
    // A non-negative result is the exact length. An unpaired surrogate
    // or a character requiring a JSON escape needs the regular codec.
    static final int FALLBACK = -1;
    static final int OVERSIZE = -2;

    private static final byte[] PREFIX = "{\"type\":\"text\",\"text\":\"".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SUFFIX = {'"', '}'};
    private static final int OVERHEAD = PREFIX.length + SUFFIX.length;
    private static final long HIGH_BITS = 0x8080808080808080L;
    private static final long ONES = 0x0101010101010101L;

    private static final boolean[] PLAIN_ASCII = new boolean[128];
    static {
        for (int i = 0; i < PLAIN_ASCII.length; i++) PLAIN_ASCII[i] = plain(i);
    }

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
            if (!plain(input.getUnsignedByte(start++))) return false;
        }
        return true;
    }

    private static boolean plain(int value) {
        return value >= 32 && value != '"' && value != '\\';
    }

    // Count and validate in the same pass. Only a body written directly
    // between quotes needs the additional JSON check.
    private static int utf8Length(String value, int limit, boolean body) {
        // Reserve one byte for each UTF-16 unit and charge only the extra bytes below.
        if (value.length() > limit) return OVERSIZE;
        int remaining = limit - value.length();
        for (int i = 0; i < value.length(); i++) {
            char unit = value.charAt(i);
            if (unit < 0x80) {
                if (body && !PLAIN_ASCII[unit]) return FALLBACK;
                continue;
            }
            if (Character.isSurrogate(unit)) {
                if (!Character.isHighSurrogate(unit) || ++i == value.length()
                        || !Character.isLowSurrogate(value.charAt(i))) return FALLBACK;
            }
            // A pair adds two bytes to its two UTF-16 units.
            remaining -= unit < 0x800 ? 1 : 2;
            if (remaining < 0) return OVERSIZE;
        }
        return limit - remaining;
    }

    static int wireBytes(String json, int limit) {
        return utf8Length(json, limit, false);
    }

    static int bodyBytes(String value, int limit) {
        if (limit < OVERHEAD) return OVERSIZE;
        return utf8Length(value, limit - OVERHEAD, true);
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
