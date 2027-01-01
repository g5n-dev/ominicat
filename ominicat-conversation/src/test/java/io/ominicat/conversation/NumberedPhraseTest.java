package io.ominicat.conversation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class NumberedPhraseTest {
    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    @Test void overlappingCandidatesAndNonAsciiFoldsKeepTheFirstOffset() {
        for (String literal : List.of("i11", "s212s", "K--S", "k12I", "取消SKU-482961", "s22订单",
                "订货Ii", "s-S", "S-2", "订单 #1", "code 0", "123", "A11a", "订单S号", "A.\\E$")) {
            var scanner = new LiteralSearch(literal).scanner();
            var oracle = Pattern.compile(Pattern.quote(literal), FLAGS).matcher("");
            String alternative = literal.toLowerCase(Locale.ROOT)
                    .replace('i', 'İ').replace('k', 'K').replace('s', 'ſ');
            for (String line : List.of("111i11111", "22221212ſ212s", "--K----s", "AA11A", "0111a11a",
                    "A11A11a", "订单ſ号订单S号", "😀订货ıİ", "\ud800" + alternative, "甲" + alternative,
                    "İ11", "中ſ22订单", "K12ı" + "\udc00", "K--ſ", "", "z".repeat(90))) {
                for (String suffix : List.of("", literal, "-" + literal.toUpperCase(Locale.ROOT))) {
                    String text = line + suffix;
                    assertEquals(oracle.reset(text).find() ? oracle.start() : -1, scanner.applyAsInt(text),
                            () -> literal + " in " + text);
                }
            }
        }
    }

    @Test void frequentAndOverlappingFixedPartsKeepTheFirstMatchAfterAMiss() {
        String repeated = "21".repeat(140);
        assertEquals(274, new LiteralSearch("212121k").scanner().applyAsInt(repeated + "K212121k"));
        assertEquals(280, new LiteralSearch("x212121").scanner().applyAsInt(repeated + "X212121"));
        assertEquals(9, new LiteralSearch("x" + repeated).scanner().applyAsInt("x21212121X" + repeated));
        assertEquals(-1, new LiteralSearch("x" + repeated).scanner().applyAsInt("X" + repeated.substring(2) + "22"));
        for (int length : List.of(2, 7, 16, 17, 32, 200)) {
            String digits = "7".repeat(length);
            String noise = "7".repeat(300);
            var leading = new LiteralSearch("x" + digits).scanner();
            assertEquals(-1, leading.applyAsInt(noise));
            assertEquals(noise.length(), leading.applyAsInt(noise + "X" + digits));
            var trailing = new LiteralSearch(digits + "k").scanner();
            assertEquals(noise.length() - length, trailing.applyAsInt(noise + "K" + digits + "k"));
            var middle = new LiteralSearch("s" + digits + "i").scanner();
            assertEquals(-1, middle.applyAsInt(noise));
            assertEquals(noise.length(), middle.applyAsInt(noise + "ſ" + digits + "ıS" + digits + "i"));
            assertEquals(-1, middle.applyAsInt("s" + digits.substring(1) + "8i"));
        }
    }

    @Test void fixedRunsAtEveryPositionAgreeWithLiteralRegexAcrossRepeatedUse() {
        var random = new Random(19865);
        String[] parts = {"", "A", "i", "uS", "ak", "xY", "订单", "取消", "一", "鿿", "2", "--", "21",
                "123", ".", "?", "\u0000", "a", "上", "中", "=", " ", "\\E", "\n", "#", "7", "b"};
        String[] text = {"", "a", "1", "2", "订单", "ſ", "K", "İ", "ı", "ſKİ", "😀", "Ｘ", "é", "\udc00",
                "\ud800", "21", ".", "?", "----", "𐐨", "上", "#", " A ", "22", "22", "123"};
        for (int i = 0; i < 512; i++) {
            StringBuilder literal = new StringBuilder();
            for (int j = 0; j < 8; j++) literal.append(parts[random.nextInt(parts.length)]);
            if (literal.isEmpty()) continue;
            String phrase = literal.toString();
            var scanner = new LiteralSearch(phrase).scanner();
            var oracle = Pattern.compile(Pattern.quote(phrase), FLAGS).matcher("");
            for (int j = 0; j < 96; j++) {
                var input = new StringBuilder();
                for (int k = 0; k < 24; k++) input.append(text[random.nextInt(text.length)]);
                int split = random.nextInt(phrase.length());
                input.append(phrase, 0, split).append(phrase, split + 1, phrase.length());
                if (j % 3 != 0) {
                    input.append(phrase.toLowerCase(Locale.ROOT).replace('i', 'ı').replace('s', 'ſ').replace('k', 'K'));
                }
                if (j % 4 == 0) input.append(phrase);
                String body = input.toString();
                assertEquals(oracle.reset(body).find() ? oracle.start() : -1, scanner.applyAsInt(body),
                        () -> phrase + " in " + body);
            }
        }
    }
}
