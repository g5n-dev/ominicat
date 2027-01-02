package io.ominicat.server;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.netty.buffer.ByteBuf;
import io.ominicat.core.Frame;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Read inline base64 separately from JSON metadata for the codec and Studio media layouts. */
final class InlineMedia {
    private static final String AUDIO = "{\"type\":\"audio\",\"data\":\"";
    private static final String IMAGE = "{\"type\":\"image\",\"data\":\"";
    private static final String MIME = "{\"type\":\"image\",\"mimeType\":\"";
    private static final String DATA = "\",\"data\":\"";
    private static final String SAMPLE = ",\"startSample\":";
    private static final String METADATA = "\",\"sampleRate\":";

    private InlineMedia() {}

    /** The caller has already excluded backslashes in the message. */
    static Frame decode(FrameCodec codec, ByteBuf input) throws JsonProcessingException {
        int first = input.readerIndex();
        int start;
        boolean audio = matches(input, first, AUDIO);
        if (audio) start = first + AUDIO.length();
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

        // A strict base64 decode also rules out JSON controls, escapes,
        // delimiters and non-ASCII values inside the skipped field.
        ByteBuffer encoded = input.nioBuffer(start, end - start);
        String suffix = input.toString(end, tail, StandardCharsets.UTF_8);
        if (audio) {
            Frame.Audio packet = audio(suffix, encoded);
            if (packet != null) return packet;
        }
        // Retain both quotes. Jackson checks the entire remaining object.
        String prefix = audio ? AUDIO : input.toString(first, start - first, StandardCharsets.UTF_8);
        return codec.decodeMedia(prefix + suffix, encoded);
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
