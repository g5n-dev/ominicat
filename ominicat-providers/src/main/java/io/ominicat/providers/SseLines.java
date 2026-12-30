package io.ominicat.providers;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Bounded SSE lexer. Line views are internal and valid only until the next read. */
final class SseLines {
    private static final int LINE_LIMIT = 65_536;
    private static final int EVENT_LIMIT = 65_536;
    private final Reader input;
    private final char[] buffer = new char[8192];
    private int cursor, end;
    private boolean first = true;
    private boolean skipLf;

    private char[] split;
    private char[] line;
    private int offset, length;

    SseLines(InputStream stream) {
        input = new InputStreamReader(stream, StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT));
    }

    /** Return the length before field parsing, including ignored comments, or -1 at EOF. */
    int readLine() throws IOException {
        length = 0;
        line = null;
        while (true) {
            if (cursor == end) {
                int count = input.read(buffer);
                if (count < 0) return length == 0 ? -1 : length;
                cursor = 0;
                end = count;
                if (first) {
                    first = false;
                    if (buffer[0] == '\ufeff') cursor++;
                    if (cursor == end) continue;
                }
                if (skipLf) {
                    skipLf = false;
                    if (buffer[cursor] == '\n') cursor++;
                    if (cursor == end) continue;
                }
            }
            int start = cursor;
            while (cursor < end && buffer[cursor] != '\r' && buffer[cursor] != '\n') cursor++;
            if (cursor > start) take(start, cursor - start);
            if (cursor == end) continue;
            // CR is a delimiter on its own, even while the producer keeps the connection open.
            if (buffer[cursor++] == '\r') {
                if (cursor == end) skipLf = true;
                else if (buffer[cursor] == '\n') cursor++;
            }
            return length;
        }
    }

    private void take(int start, int count) throws IOException {
        int size = length + count;
        if (size > LINE_LIMIT) throw new IOException("provider SSE line too large");
        boolean comment = length == 0 ? buffer[start] == ':' : line == null;
        if (!comment) {
            if (length == 0 && cursor < end) {
                line = buffer;
                offset = start;
            } else {
                // Keep just one scratch array for lines spanning two or more reads.
                if (split == null) split = new char[Math.max(128, size)];
                else if (split.length < size) {
                    split = Arrays.copyOf(split, Math.min(LINE_LIMIT, Math.max(size, split.length * 2)));
                }
                System.arraycopy(buffer, start, split, length, count);
                line = split;
                offset = 0;
            }
        }
        length = size;
    }

    void appendData(Event event) throws IOException {
        if (line == null || length < 5 || line[offset] != 'd' || line[offset + 1] != 'a'
                || line[offset + 2] != 't' || line[offset + 3] != 'a' || line[offset + 4] != ':') return;
        int start = offset + 5;
        int limit = offset + length;
        while (start < limit && Character.isWhitespace(line[start])) start++;
        event.append(line, start, limit - start);
    }

    /** One bounded reusable sequence of data fields. Only the live prefix belongs to the current event. */
    static final class Event {
        private char[] data = new char[128];
        private int length;

        void append(char[] line, int start, int count) throws IOException {
            int size = length + (length == 0 ? 0 : 1) + count;
            if (size > EVENT_LIMIT) throw new IOException("provider SSE event too large");
            if (size > data.length) data = Arrays.copyOf(data, Math.min(EVENT_LIMIT, Math.max(size, data.length * 2)));
            if (length != 0) data[length++] = '\n';
            System.arraycopy(line, start, data, length, count);
            length = size;
        }

        char[] data() { return data; }
        int length() { return length; }
        void clear() { length = 0; }

        boolean matches(String expected) {
            if (length != expected.length()) return false;
            for (int i = 0; i < length; i++) if (data[i] != expected.charAt(i)) return false;
            return true;
        }
    }
}
