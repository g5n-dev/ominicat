package io.ominicat.conversation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Random;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class LiteralSearchTest {
    private static final int FLAGS = Pattern.LITERAL | Pattern.UNICODE_CASE | Pattern.CASE_INSENSITIVE;
    private static final List<String> PARTS = List.of("a", "b", "A", "B", "i", "K", "s", " ", ".", "\\E",
            "K", "İ", "ı", "ſ", "σ", "ς", "Σ", "你", "好", "😀", "𐐨", "𐐀", "\ud800", "\udc00", "\u0000");

    @Test void firstOccurrenceAndReuseAgreeWithUnicodeLiteralMatching() {
        var random = new Random(0x1a71eL);
        for (int i = 0; i < 500; i++) {
            String phrase = word(random, 1 + random.nextInt(7), (i & 1) == 0);
            var reference = Pattern.compile(phrase, FLAGS).matcher("");
            var scan = new LiteralSearch(phrase).scanner();
            for (int j = 0; j < 100; j++) {
                String prefix = word(random, random.nextInt(45), (j & 1) == 0);
                String middle = switch (j % 4) {
                    case 1 -> phrase;
                    case 2 -> phrase.toUpperCase(java.util.Locale.ROOT);
                    case 3 -> phrase.toLowerCase(java.util.Locale.ROOT);
                    default -> "";
                };
                String text = prefix + middle + word(random, random.nextInt(12), (j & 2) == 0);
                int expected = reference.reset(text).find() ? reference.start() : -1;
                assertEquals(expected, scan.applyAsInt(text),
                        () -> "phrase " + phrase + " in " + text);
            }
        }
    }

    @Test void unifiedIdeographSearchHasNoConflictingUnicodeCaseMapping() {
        for (int cp = 0; cp <= Character.MAX_CODE_POINT; cp++) {
            int folded = Character.toLowerCase(Character.toUpperCase(cp));
            if (cp >= 0x4e00 && cp <= 0x9fff || folded >= 0x4e00 && folded <= 0x9fff) {
                assertEquals(cp, folded);
            }
        }
        for (String phrase : List.of("你好", "訂單", "一", "鿿", "退款", "訂單A", "你😀")) {
            var scan = new LiteralSearch(phrase).scanner();
            var reference = Pattern.compile(phrase, FLAGS).matcher("");
            for (String text : List.of("😀你好，請確認訂單a", "退款退款", "一鿿", "你😀", "", "𐐨" + phrase)) {
                assertEquals(reference.reset(text).find() ? reference.start() : -1, scan.applyAsInt(text));
            }
        }
    }

    @Test void unicodeCaseEquivalentsCanWinBeforeAnAsciiMatch() {
        for (var phrase : List.of("s", "k", "I", "skip", "aKiS", "a\\Eb", "a|b", ".*", "not found")) {
            var scan = new LiteralSearch(phrase).scanner();
            var reference = Pattern.compile(phrase, FLAGS).matcher("");
            for (String prefix : List.of("ſKİp", "ı", "aKIſ", "a\\eb", "AAa|b", ".*", "😀", "")) {
                String text = "zz" + prefix + " " + phrase;
                assertEquals(reference.reset(text).find() ? reference.start() : -1, scan.applyAsInt(text));
            }
        }
    }

    private static String word(Random random, int length, boolean ascii) {
        var result = new StringBuilder();
        for (int i = 0; i < length; i++) result.append(PARTS.get(random.nextInt(ascii ? 10 : PARTS.size())));
        return result.toString();
    }
}
