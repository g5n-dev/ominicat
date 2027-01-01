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
        boolean ascii = true;
        boolean ideographs = true;
        for (int i = 0; i < literal.length(); i++) {
            char c = literal.charAt(i);
            ascii &= c < 128;
            ideographs &= c >= 0x4e00 && c <= 0x9fff;
            if (!ascii && !ideographs) break;
        }
        if (ideographs) direct = text -> text.indexOf(literal);
        else if (ascii) direct = new Ascii(literal.toLowerCase(Locale.ROOT), literal.toUpperCase(Locale.ROOT));
        else direct = null;
        pattern = direct == null
                ? Pattern.compile(Pattern.quote(literal), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                : null;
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

    private record Ascii(String lower, String upper) implements ToIntFunction<String> {
        @Override public int applyAsInt(String text) {
            int length = lower.length();
            int end = text.length() - length;
            char a = lower.charAt(0);
            char b = upper.charAt(0);
            // i, k and s are the only ASCII folds with non-ASCII equivalents.
            if (a == 'i' || a == 'k' || a == 's' || end < 16) {
                for (int i = 0; i <= end; i++) {
                    if (matches(text.charAt(i), a, b) && suffix(text, i)) return i;
                }
                return -1;
            }
            // Search the two streams of possible starts only once each.
            int left = text.indexOf(a);
            int right = a == b ? -1 : text.indexOf(b);
            while (left >= 0 || right >= 0) {
                boolean useLeft = right < 0 || left >= 0 && left < right;
                int index = useLeft ? left : right;
                if (index > end) break;
                if (text.startsWith(lower, index) || suffix(text, index)) return index;
                int next = text.indexOf(useLeft ? a : b, index + 1);
                if (useLeft) left = next;
                else right = next;
            }
            return -1;
        }

        private boolean suffix(String text, int start) {
            for (int j = 1; j < lower.length(); j++) {
                if (!matches(text.charAt(start + j), lower.charAt(j), upper.charAt(j))) return false;
            }
            return true;
        }

        private static boolean matches(char value, char lower, char upper) {
            // No supplementary code point folds to ASCII. The simple Unicode
            // fold preserves offsets, including a non-ASCII hit before an ASCII one.
            return value == lower || value == upper
                    || value >= 128 && Character.toLowerCase(Character.toUpperCase(value)) == lower;
        }
    }
}
