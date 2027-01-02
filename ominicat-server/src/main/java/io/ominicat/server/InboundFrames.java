package io.ominicat.server;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.util.JsonParserDelegate;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufInputStream;
import io.netty.buffer.ByteBufUtil;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Decode synchronously while the channel handler owns the original message. */
final class InboundFrames {
    private InboundFrames() {}

    static Frame decode(FrameCodec codec, TextWebSocketFrame message) throws IOException {
        ByteBuf bytes = message.content();
        Frame.Control control = ControlFrames.decode(bytes);
        if (control != null) return control;
        boolean large = bytes.readableBytes() >= LARGE;
        InlineMedia media = bytes.readableBytes() >= 512 ? InlineMedia.locate(bytes) : null;
        // A located payload has already ruled out escapes through its closing
        // quote, including when long metadata requires the full JSON parser.
        boolean escaped = (large || media != null)
                && hasEscape(bytes, media == null ? bytes.readerIndex() : media.end());
        if (!escaped) {
            Frame frame = media == null ? PlainText.decode(bytes) : media.decode(codec, bytes);
            if (frame != null) return frame;
        }
        // Keep small controls and Netty's established UTF-8 replacement semantics.
        if (bytes.readableBytes() < 512
                || !ByteBufUtil.isText(bytes, bytes.readerIndex(), bytes.readableBytes(), StandardCharsets.US_ASCII)) {
            String json = message.text();
            Frame.Transcript transcript = PlainTranscript.decode(json);
            return transcript == null ? codec.decode(json) : transcript;
        }
        // No retained reference, no changes to the frame's reader index. Jackson
        // consumes the full document and the returned media owns its own bytes.
        try (var input = new ByteBufInputStream(bytes.slice())) {
            if (!large || escaped) {
                return codec.decodeAscii(input);
            }
            return codec.decodeAscii(input, parser -> new PlainStrings(parser, bytes));
        }
    }

    private static boolean hasEscape(ByteBuf input, int start) {
        return input.indexOf(start, input.writerIndex(), (byte) '\\') >= 0;
    }

    // Below this size Jackson already reuses its character segments efficiently.
    private static final int LARGE = 65_536;

    /** Only used with unescaped ASCII input. Jackson remains responsible for scanning every
     * token, validating escapes and controls, and enforcing the document limits. */
    private static final class PlainStrings extends JsonParserDelegate {
        private final ByteBuf input;

        PlainStrings(JsonParser parser, ByteBuf input) {
            super(parser);
            this.input = input;
        }

        @Override public String getText() throws IOException {
            if (currentToken() == JsonToken.VALUE_STRING
                    && ("data".equals(currentName()) || "text".equals(currentName()))) {
                long offset = currentTokenLocation().getByteOffset();
                if (offset >= 0 && offset < input.readableBytes()) {
                    int start = input.readerIndex() + (int) offset + 1;
                    int end = input.indexOf(start, input.writerIndex(), (byte) '"');
                    int length = end - start;
                    if (length >= LARGE && length <= streamReadConstraints().getMaxStringLength()) {
                        // The next token still consumes and validates this value.
                        // The returned string owns its bytes when the frame is released.
                        return input.toString(start, length, StandardCharsets.US_ASCII);
                    }
                }
            }
            return super.getText();
        }
    }
}
