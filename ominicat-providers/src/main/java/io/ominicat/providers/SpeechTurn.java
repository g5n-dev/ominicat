package io.ominicat.providers;

/** Holds one bounded text turn. At most one explicit prefix can leave before the boundary. */
final class SpeechTurn {
    private final int limit;
    private final String delimiter;
    private final StringBuilder pending = new StringBuilder();
    private int sent;

    SpeechTurn(int limit, String delimiter) {
        if (delimiter.length() > 16 || !delimiter.isEmpty() && delimiter.codePoints().anyMatch(
                point -> point >= Character.MIN_SURROGATE && point <= Character.MAX_SURROGATE)) {
            throw new IllegalArgumentException("firstSpeechDelimiter must contain at most 16 valid UTF-16 units");
        }
        this.limit = limit;
        this.delimiter = delimiter;
    }

    String append(String delta) {
        int previous = pending.length();
        if (delta.length() > limit - previous - sent) {
            throw new IllegalArgumentException("speech text exceeds maxTextChars");
        }
        pending.append(delta);
        if (delimiter.isEmpty() || sent != 0) return null;
        // Include the unfinished end of a possible match across delta boundaries.
        int at = pending.indexOf(delimiter, Math.max(0, previous + 1 - delimiter.length()));
        if (at < 0) return null;
        sent = at + delimiter.length();
        String prefix = pending.substring(0, sent);
        pending.delete(0, sent);
        return prefix;
    }

    String finish() {
        String tail = pending.toString();
        reset();
        return tail;
    }

    void reset() {
        pending.setLength(0);
        sent = 0;
    }
}
