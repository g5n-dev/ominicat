package io.ominicat.server;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.netty.buffer.ByteBuf;
import io.ominicat.core.Frame;
import java.nio.charset.StandardCharsets;

/** Read inline base64 separately from JSON metadata for the codec and Studio media layouts. */
final class InlineMedia {
    private static final String AUDIO = "{\"type\":\"audio\",\"data\":\"";
    private static final String IMAGE = "{\"type\":\"image\",\"data\":\"";
    private static final String MIME = "{\"type\":\"image\",\"mimeType\":\"";
    private static final String DATA = "\",\"data\":\"";

    private InlineMedia() {}

    /** The caller has already excluded backslashes in the message. */
    static Frame decode(FrameCodec codec, ByteBuf input) throws JsonProcessingException {
        int first = input.readerIndex();
        int start;
        if (matches(input, first, AUDIO)) start = first + AUDIO.length();
        else if (matches(input, first, IMAGE)) start = first + IMAGE.length();
        else if (matches(input, first, MIME)) {
            int mimeEnd = input.indexOf(first + MIME.length(), input.writerIndex(), (byte) '"');
            if (mimeEnd < 0 || !matches(input, mimeEnd, DATA)) return null;
            start = mimeEnd + DATA.length();
        } else return null;
        int end = input.indexOf(start, input.writerIndex(), (byte) '"');
        if (end <= start || end - start > FrameCodec.MAX_STRING_LENGTH) return null;
        int tail = input.writerIndex() - end;
        if (start - first + tail > 4096) return null;

        // A successful strict base64 decode also proves the skipped bytes have
        // no JSON controls, escapes, delimiters or non-ASCII values. Preserve
        // both quotes. Jackson still checks the whole object, including duplicates.
        String metadata = input.toString(first, start - first, StandardCharsets.UTF_8)
                + input.toString(end, tail, StandardCharsets.UTF_8);
        return codec.decodeMedia(metadata, input.nioBuffer(start, end - start));
    }

    private static boolean matches(ByteBuf input, int start, String literal) {
        if (input.writerIndex() - start < literal.length()) return false;
        for (int i = literal.length() - 1; i >= 0; i--) {
            if (input.getByte(start + i) != literal.charAt(i)) return false;
        }
        return true;
    }
}
