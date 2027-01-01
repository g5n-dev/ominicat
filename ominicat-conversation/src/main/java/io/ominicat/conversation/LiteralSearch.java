package io.ominicat.conversation;

import java.util.Locale;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Stateless fast paths can be shared. A Unicode matcher belongs to one evaluation. */
final class LiteralSearch {
    private final ToIntFunction<String> direct;
    private final Pattern pattern;

    LiteralSearch(String literal) {
        direct = compile(literal);
        pattern = direct == null
                ? Pattern.compile(Pattern.quote(literal), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                : null;
    }

    static boolean supportsUnit(char value) {
        return value < 128 || value >= 0x4e00 && value <= 0x9fff;
    }

    private static ToIntFunction<String> compile(String literal) {
        // ASCII letters have one-unit simple folds. ASCII non-letters and
        // basic ideographs can only match themselves, including under Unicode folding.
        int offset = 0;
        int length = 0;
        int run = 0;
        for (int i = 0; i < literal.length(); i++) {
            char c = literal.charAt(i);
            if (!supportsUnit(c)) return null;
            if (c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z') run = 0;
            else if (++run > length) {
                length = run;
                offset = i + 1 - run;
            }
        }
        if (length == literal.length()) return text -> text.indexOf(literal);
        String lower = literal.toLowerCase(Locale.ROOT);
        // A run of just one repeated unit can occur at every offset.
        // Bound the substring and start with two distinct units.
        int end = offset + Math.min(length, 16);
        while (offset + 1 < end && literal.charAt(offset) == literal.charAt(offset + 1)) offset++;
        String part = end - offset < 2 ? null : literal.substring(offset, end);
        return new Folded(lower, part, offset, Character.toUpperCase(lower.charAt(0)));
    }

    ToIntFunction<String> scanner() {
        if (direct != null) return direct;
        return new ToIntFunction<>() {
            private Matcher matcher;

            @Override public int applyAsInt(String text) {
                if (matcher == null) matcher = pattern.matcher(text);
                else matcher.reset(text);
                return matcher.find() ? matcher.start() : -1;
            }
        };
    }

    private record Folded(String lower, String part, int offset, char firstUpper) implements ToIntFunction<String> {
        @Override public int applyAsInt(String text) {
            if (part == null) return find(text, 0);
            int start = text.indexOf(part, offset) - offset;
            if (start < 0 || start > text.length() - lower.length()) return -1;
            if (matchesRest(text, start)) return start;
            // All earlier starts are impossible. Probe only once, since the
            // same part may occur repeatedly at overlapping offsets.
            return find(text, start + 1);
        }

        // Check outward from the exact match. The fixed part is already verified.
        private boolean matchesRest(String text, int start) {
            for (int i = offset - 1; i >= 0; i--) {
                if (!matches(text.charAt(start + i), lower.charAt(i))) return false;
            }
            return suffix(text, start, offset + part.length());
        }

        private int find(String text, int from) {
            int end = text.length() - lower.length();
            char a = lower.charAt(0);
            char b = firstUpper;
            if (a == 'i' || a == 'k' || a == 's') return findUnicodeStart(text, from, end, a);
            if (end < 16) {
                for (int i = from; i <= end; i++) {
                    char c = text.charAt(i);
                    if ((c == a || c == b) && suffix(text, i, 1)) return i;
                }
                return -1;
            }
            // Search the two streams of possible starts only once each.
            int left = text.indexOf(a, from);
            int right = a == b ? -1 : text.indexOf(b, from);
            while (left >= 0 || right >= 0) {
                boolean useLeft = right < 0 || left >= 0 && left < right;
                int index = useLeft ? left : right;
                if (index > end) break;
                if (text.startsWith(lower, index) || suffix(text, index, 1)) return index;
                int next = text.indexOf(useLeft ? a : b, index + 1);
                if (useLeft) left = next;
                else right = next;
            }
            return -1;
        }

        // FoldTest checks the complete set of extra Unicode equivalents
        // on each supported JDK. Bit 0x20 maps ASCII capitals to lowercase.
        private int findUnicodeStart(String text, int from, int end, char a) {
            char alternate = switch (a) {
                case 's' -> '\u017f';
                case 'k' -> '\u212a';
                default -> '\u0130';
            };
            char other = a == 'i' ? '\u0131' : alternate;
            for (int i = from; i <= end; i++) {
                char c = text.charAt(i);
                if (((c | 0x20) == a || c == alternate || c == other) && suffix(text, i, 1)) return i;
            }
            return -1;
        }

        private boolean suffix(String text, int start, int from) {
            for (int j = from; j < lower.length(); j++) {
                if (!matches(text.charAt(start + j), lower.charAt(j))) return false;
            }
            return true;
        }
    }

    private static boolean matches(char value, char lower) {
        if (value == lower) return true;
        if (value < 128) return value >= 'A' && value <= 'Z' && value + 0x20 == lower;
        return Character.toLowerCase(Character.toUpperCase(value)) == lower;
    }
}
