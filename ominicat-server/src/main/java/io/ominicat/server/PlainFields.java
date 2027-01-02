package io.ominicat.server;

/**
 * Literal and value checks shared by short, unescaped wire layouts. An
 * unsupported form leaves validation of the entire message to the codec.
 */
final class PlainFields {
    private final String input;
    private int pos;

    // The caller verifies the prefix and its own layout suffix before allocation.
    PlainFields(String input, String prefix) {
        this.input = input;
        this.pos = prefix.length();
    }

    static boolean matches(String input, String prefix) {
        return input.length() <= 512 && input.startsWith(prefix) && input.indexOf('\\') < 0;
    }

    boolean atObjectEnd() { return pos == input.length() - 1 && input.charAt(pos) == '}'; }

    boolean take(String literal) {
        if (!input.startsWith(literal, pos)) return false;
        pos += literal.length();
        return true;
    }

    String string() {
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
    long number() {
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
    double unitDecimal() {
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
