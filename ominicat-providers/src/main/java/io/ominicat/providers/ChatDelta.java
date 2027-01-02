package io.ominicat.providers;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;

/** Validate complete chat events, retaining only choices[0].delta.content. */
final class ChatDelta implements AutoCloseable {
    // A reader reuses parsing contexts but copies input. Keep large values on
    // the direct char-array path where strings can be read in one contiguous span.
    private static final int REUSE_LIMIT = 2048;
    private final EventInput input = new EventInput();
    private JsonParser parser;

    @Override public void close() throws IOException {
        if (parser != null) parser.close();
    }

    String read(char[] event, int length) throws IOException {
        // For an unpadded object its closing brace is a complete boundary.
        // Other roots, padded objects and long events get an independent EOF.
        if (length < 2 || length > REUSE_LIMIT || event[0] != '{' || event[length - 1] != '}') {
            try (JsonParser single = CompatibleClient.JSON.createParser(event, 0, length)) {
                return project(single, null);
            }
        }
        input.begin(event, length);
        if (parser == null) parser = CompatibleClient.JSON.createParser(input);
        return project(parser, input);
    }

    private static String project(JsonParser json, EventInput input) throws IOException {
        String text = null;
        boolean error = false;
        if (json.nextToken() == JsonToken.START_OBJECT) {
            while (json.nextValue() != JsonToken.END_OBJECT) {
                if ("choices".equals(json.currentName())) text = choices(json);
                else {
                    if ("error".equals(json.currentName())) error = true;
                    json.skipChildren();
                }
            }
        } else json.skipChildren();
        // Reject a second root or a malformed suffix before emitting content.
        if (input == null ? json.nextToken() != null : !input.consumed(json)) {
            throw new IOException("provider stream event has trailing data");
        }
        if (error) throw new ProviderException("provider reported a stream error", 502);
        return text;
    }

    /** Supplies just the current object. It never reads another line or waits on the network. */
    private static final class EventInput extends Reader {
        private static final Writer DISCARD = Writer.nullWriter();
        private char[] data;
        private int length, cursor;

        void begin(char[] event, int size) {
            data = event;
            length = size;
            cursor = 0;
        }

        @Override public int read(char[] out, int offset, int count) {
            if (count == 0) return 0;
            if (cursor == length) return -1;
            int copied = Math.min(count, length - cursor);
            System.arraycopy(data, cursor, out, offset, copied);
            cursor += copied;
            return copied;
        }

        boolean consumed(JsonParser json) throws IOException {
            // Any remaining suffix includes a closing brace, even if the parser
            // already copied it into its own buffer. Check both locations.
            return cursor == length && json.releaseBuffered(DISCARD) == 0;
        }

        @Override public void close() { data = null; }
    }

    private static String choices(JsonParser json) throws IOException {
        if (!json.isExpectedStartArrayToken()) {
            json.skipChildren();
            return null;
        }
        if (json.nextToken() == JsonToken.END_ARRAY) return null;
        String text = null;
        if (json.isExpectedStartObjectToken()) {
            while (json.nextValue() != JsonToken.END_OBJECT) {
                if ("delta".equals(json.currentName())) text = delta(json);
                else json.skipChildren();
            }
        } else json.skipChildren();
        while (json.nextToken() != JsonToken.END_ARRAY) json.skipChildren();
        return text;
    }

    private static String delta(JsonParser json) throws IOException {
        if (!json.isExpectedStartObjectToken()) {
            json.skipChildren();
            return null;
        }
        String text = null;
        while (json.nextValue() != JsonToken.END_OBJECT) {
            // Match the tree reader's last-value semantics, including null or non-text replacements.
            if ("content".equals(json.currentName())) {
                text = json.hasToken(JsonToken.VALUE_STRING) ? json.getText() : null;
            }
            json.skipChildren();
        }
        return text;
    }
}
