package io.ominicat.server;

import io.ominicat.core.Frame;

/**
 * Recognize three short, unescaped transcript layouts. Any deviation goes
 * through the regular codec, including extra fields, escapes and other numbers.
 */
final class PlainTranscript {
    private static final String PREFIX = "{\"type\":\"transcript\",\"text\":\"";
    private static final String ROLE = ",\"role\":\"";
    private static final String REVISION = ",\"revision\":";
    private static final String CONFIDENCE = ",\"confidence\":";
    private final String input;
    private int pos = PREFIX.length();

    private PlainTranscript(String input) { this.input = input; }

    static Frame.Transcript decode(String input) {
        if (input.length() > 512 || !input.startsWith(PREFIX) || input.indexOf('\\') >= 0) return null;
        if (!hasKnownTail(input)) return null;
        return new PlainTranscript(input).read();
    }

    // Test only the last field name here. The full reader still checks
    // its value and every delimiter. An unfamiliar suffix uses the codec.
    private static boolean hasKnownTail(String input) {
        int end = input.length() - 2;
        if (input.charAt(end + 1) != '}') return false;
        if (input.charAt(end) == '"') {
            int start = input.lastIndexOf('"', end - 1);
            return input.startsWith(ROLE, start + 1 - ROLE.length());
        }
        int last = input.lastIndexOf(',');
        return input.startsWith(REVISION, last) || input.startsWith(CONFIDENCE, last);
    }

    private Frame.Transcript read() {
        String text = string();
        if (text == null || !take(",\"speaker\":\"")) return null;
        String speaker = string();
        if (speaker == null) return null;
        // Studio writes role here. The public codec writes it last.
        String role = null;
        if (take(ROLE)) {
            role = string();
            if (role == null) return null;
        }
        if (!take(",\"startMillis\":")) return null;
        long start = number();
        if (start < 0 || !take(",\"endMillis\":")) return null;
        long end = number();
        if (end < 0 || !take(",\"finalResult\":")) return null;
        boolean complete = take("true");
        if (!complete && !take("false")) return null;
        if (!take(CONFIDENCE)) return null;
        double confidence = confidence();
        if (Double.isNaN(confidence)) return null;
        // The original six-field format derives identity and role in Frame.
        if (role == null && pos == input.length() - 1 && take("}")) {
            return new Frame.Transcript(text, speaker, start, end, complete, confidence);
        }
        if (!take(",\"segmentId\":\"")) return null;
        String id = string();
        if (id == null || !take(REVISION)) return null;
        long revision = number();
        if (role == null && take(ROLE)) role = string();
        if (role == null || revision < 0 || !take("}") || pos != input.length()) return null;
        return new Frame.Transcript(text, speaker, start, end, complete, confidence, id, revision, role);
    }

    private boolean take(String literal) {
        if (!input.startsWith(literal, pos)) return false;
        pos += literal.length();
        return true;
    }

    private String string() {
        int end = input.indexOf('"', pos);
        if (end < 0) return null;
        for (int i = pos; i < end; i++) if (input.charAt(i) < 32) return null;
        String value = input.substring(pos, end);
        pos = end + 1;
        return value;
    }

    private boolean digit() {
        if (pos >= input.length()) return false;
        char c = input.charAt(pos);
        return c >= '0' && c <= '9';
    }

    // Eighteen decimal digits always fit in a long. Reject leading zeroes
    // by consuming a single zero and requiring the next literal immediately.
    private long number() {
        if (!digit()) return -1;
        int first = pos;
        long value = input.charAt(pos++) - '0';
        if (value == 0) return 0;
        while (digit()) {
            if (pos - first >= 18) return -1;
            value = value * 10 + (input.charAt(pos++) - '0');
        }
        return value;
    }

    // Both the significand and scale through nine decimal places are
    // exactly representable. One division gives the correctly rounded double.
    private double confidence() {
        int start = pos;
        if (!take("-1") && !take("0") && !take("1")) return Double.NaN;
        int whole = input.charAt(start) == '-' ? -1 : input.charAt(start) - '0';
        if (!take(".")) return whole;
        if (!digit()) return Double.NaN;
        int value = Math.abs(whole);
        int scale = 1;
        while (digit() && scale < 1_000_000_000) {
            value = value * 10 + (input.charAt(pos++) - '0');
            scale *= 10;
        }
        if (!digit()) return (whole < 0 ? -value : value) / (double) scale;
        // Delegate higher precision to the standard conversion.
        while (digit()) pos++;
        return pos - start <= 20 ? Double.parseDouble(input.substring(start, pos)) : Double.NaN;
    }
}
