package io.ominicat.conversation;

import java.util.Locale;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Case-insensitive literal matching. Scanner state belongs to one evaluation. */
final class LiteralSearch {
    private final Pattern pattern;
    private final String exact;
    private final String lower;
    private final String upper;

    LiteralSearch(String literal) {
        boolean ascii = true;
        boolean ideographs = true;
        for (int i = 0; i < literal.length(); i++) {
            char c = literal.charAt(i);
            ascii &= c < 128;
            ideographs &= c >= 0x4e00 && c <= 0x9fff;
            if (!ascii && !ideographs) break;
        }
        // The unified ideograph block has no Unicode case equivalents.
        // A direct search also returns the UTF-16 offset required by Evidence.
        exact = ideographs ? literal : null;
        pattern = ideographs ? null : Pattern.compile(Pattern.quote(literal), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        lower = ascii ? literal.toLowerCase(Locale.ROOT) : null;
        upper = ascii ? literal.toUpperCase(Locale.ROOT) : null;
    }

    ToIntFunction<String> scanner() {
        if (exact != null) return text -> text.indexOf(exact);
        return new Scanner();
    }

    private final class Scanner implements ToIntFunction<String> {
        private Matcher matcher;

        @Override public int applyAsInt(String text) {
            if (lower == null) return unicode(text);
            int length = lower.length();
            int end = text.length() - length;
            char a = lower.charAt(0);
            char b = upper.charAt(0);
            search: for (int i = 0; i <= end; i++) {
                char first = text.charAt(i);
                // Even an ASCII letter may match a non-ASCII character under UNICODE_CASE.
                // Delegate the whole search before ruling out such a starting position.
                if (first >= 128) return unicode(text);
                if (first != a && first != b) continue;
                for (int j = 1; j < length; j++) {
                    char next = text.charAt(i + j);
                    if (next >= 128) return unicode(text);
                    if (next != lower.charAt(j) && next != upper.charAt(j)) continue search;
                }
                return i;
            }
            return -1;
        }

        private int unicode(String text) {
            if (matcher == null) matcher = pattern.matcher(text);
            else matcher.reset(text);
            return matcher.find() ? matcher.start() : -1;
        }
    }
}
