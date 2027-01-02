package io.ominicat.server;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.netty.buffer.ByteBuf;
import io.ominicat.core.Frame;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Read inline base64 separately from JSON metadata for the codec and Studio media layouts. */
final class InlineMedia {
    private static final int METADATA_LIMIT = 4096;
    private static final long REPEAT_BYTE = 0x0101010101010101L;
    private static final String AUDIO = "{\"type\":\"audio\",\"data\":\"";
    private static final String IMAGE = "{\"type\":\"image\",\"data\":\"";
    private static final String MIME = "{\"type\":\"image\",\"mimeType\":\"";
    private static final String DATA = "\",\"data\":\"";
    private static final String SAMPLE = ",\"startSample\":";
    private static final String METADATA = "\",\"sampleRate\":";

    private final boolean audio;
    private final int start;
    private final int end;
    private final ByteBuffer view;

    private InlineMedia(boolean audio, int start, int end, ByteBuffer view) {
        this.audio = audio;
        this.start = start;
        this.end = end;
        this.view = view;
    }

    int end() { return end; }

    /** Locate an unescaped field while the caller still owns the message. */
    static InlineMedia locate(ByteBuf input) {
        int first = input.readerIndex();
        int start;
        boolean audio = matches(input, first, AUDIO);
        if (audio) start = first + AUDIO.length();
        else if (matches(input, first, IMAGE)) start = first + IMAGE.length();
        else if (matches(input, first, MIME)) {
            int limit = first + Math.min(input.readableBytes(), METADATA_LIMIT);
            int mimeEnd = input.indexOf(first + MIME.length(), limit, (byte) '"');
            if (mimeEnd < 0 || !matches(input, mimeEnd, DATA)
                    || input.indexOf(first, mimeEnd, (byte) '\\') >= 0) return null;
            start = mimeEnd + DATA.length();
        } else return null;

        if (input.nioBufferCount() != 1) {
            // Locate the range before asking a composite for a contiguous copy.
            int end = input.indexOf(start, input.writerIndex(), (byte) '"');
            if (end <= start || input.indexOf(start, end, (byte) '\\') >= 0) return null;
            return new InlineMedia(audio, start, end, null);
        }
        ByteBuffer view = input.nioBuffer(start, input.writerIndex() - start);
        int quote = closingQuote(view);
        if (quote <= view.position()) return null;
        int length = quote - view.position();
        view.limit(quote);
        return new InlineMedia(audio, start, start + length, view);
    }

    Frame decode(FrameCodec codec, ByteBuf input) throws JsonProcessingException {
        int first = input.readerIndex();
        int tail = input.writerIndex() - end;
        if (end - start > FrameCodec.MAX_STRING_LENGTH || start - first + tail > METADATA_LIMIT) return null;

        // The strict Base64 decoder validates the full value.
        ByteBuffer encoded = view == null ? input.nioBuffer(start, end - start) : view;
        String suffix = input.toString(end, tail, StandardCharsets.UTF_8);
        if (audio) {
            Frame.Audio packet = audio(suffix, encoded);
            if (packet != null) return packet;
        }
        // Retain both quotes. Jackson checks the entire remaining object.
        String prefix = audio ? AUDIO : input.toString(first, start - first, StandardCharsets.UTF_8);
        return codec.decodeMedia(prefix + suffix, encoded);
    }

    private static int closingQuote(ByteBuffer input) {
        int pos = input.position();
        int limit = input.limit();
        while (pos <= limit - Long.BYTES) {
            if (mayContainDelimiter(input.getLong(pos))) break;
            pos += Long.BYTES;
        }
        while (pos < limit) {
            byte c = input.get(pos);
            if (c == '"') return pos;
            if (c == '\\') break;
            pos++;
        }
        return -1;
    }

    private static boolean mayContainDelimiter(long word) {
        // After folding ASCII case, all Base64 characters and padding are
        // in '+'..'z'. A quote falls below it and a backslash folds above.
        // In either subtraction the first out-of-range byte sets a high
        // bit. Inspect the word in wire order to identify the actual byte.
        long folded = word | (0x20 * REPEAT_BYTE);
        long below = folded - ('+' * REPEAT_BYTE);
        long above = ('z' * REPEAT_BYTE) - folded;
        return ((below | above) & 0x8080808080808080L) != 0;
    }

    private static boolean hasPosition(String suffix) {
        return suffix.endsWith("}") && suffix.startsWith(SAMPLE, suffix.lastIndexOf(','));
    }

    /** Studio and the public codec use this field order for PCM packets. */
    static Frame.Audio audio(String suffix, ByteBuffer encoded) {
        if (!PlainFields.matches(suffix, METADATA) || !hasPosition(suffix)) return null;
        var fields = new PlainFields(suffix, METADATA);
        long rate = fields.number();
        if (rate < 0 || rate > Integer.MAX_VALUE || !fields.take(",\"channels\":")) return null;
        long channels = fields.number();
        if (channels < 0 || channels > Integer.MAX_VALUE || !fields.take(",\"streamId\":\"")) return null;
        String stream = fields.string();
        if (stream == null || !fields.take(SAMPLE)) return null;
        long sample = -1;
        if (!fields.take("-1")) {
            sample = fields.number();
            if (sample < 0) return null;
        }
        if (!fields.atObjectEnd()) return null;
        return new Frame.Audio(Base64.getDecoder().decode(encoded), (int) rate, (int) channels, stream, sample);
    }

    private static boolean matches(ByteBuf input, int start, String literal) {
        if (input.writerIndex() - start < literal.length()) return false;
        for (int i = literal.length() - 1; i >= 0; i--) {
            if (input.getByte(start + i) != literal.charAt(i)) return false;
        }
        return true;
    }
}
