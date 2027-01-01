package io.ominicat.conversation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class FoldTest {
    private static final int FLAGS = Pattern.LITERAL | Pattern.UNICODE_CASE | Pattern.CASE_INSENSITIVE;

    @Test void allNonAsciiEquivalentsAtEveryPositionUseTheJdkOffset() {
        var equivalents = new ArrayList<Integer>();
        for (int code = 128; code <= Character.MAX_CODE_POINT; code++) {
            int ascii = Character.toLowerCase(Character.toUpperCase(code));
            if (ascii >= 128) continue;
            assertTrue(Character.isBmpCodePoint(code), () -> "supplementary fold to " + ascii);
            equivalents.add(code);
            for (int variant : new int[]{ascii, Character.toUpperCase(ascii)}) {
                String letter = Character.toString(variant);
                for (String phrase : List.of(letter, letter + "a", "a" + letter, "a" + letter + "b")) {
                    var reference = Pattern.compile(phrase, FLAGS).matcher("");
                    var direct = new LiteralSearch(phrase).scanner();
                    String replacement = phrase.replace(letter, Character.toString(code));
                    for (String prefix : List.of("", "甲😀", "\ud800", "\udc00", "a")) {
                        String text = prefix + replacement + "-" + phrase;
                        assertTrue(reference.reset(text).find());
                        assertEquals(reference.start(), direct.applyAsInt(text));
                    }
                }
            }
        }
        assertEquals(List.of(0x130, 0x131, 0x17f, 0x212a), equivalents);
    }

    @Test void theEarliestMatchingStartWinsAcrossBothCasesAndTheSearchThreshold() {
        for (String literal : List.of("AaB", "aAK", "aAs", "Aai", "0Aa", "A", "K", "i", "S")) {
            var scan = new LiteralSearch(literal).scanner();
            var reference = Pattern.compile(literal, FLAGS).matcher("");
            for (String text : List.of("AaAaAb", "aAaAAb", "AaK", "aAſ", "Aaı", "İ", "0a0aA", "aa")) {
                for (int extra : new int[]{15, 16, 17, 128}) {
                    String body = text + "字".repeat(extra - text.length()) + literal;
                    assertTrue(reference.reset(body).find());
                    assertEquals(reference.start(), scan.applyAsInt(body));
                }
            }
        }
    }

    @Test void everyAsciiUnitMatchesTheJdkInsideMixedTextAndAfterFalseStarts() {
        var random = new Random(88542L);
        for (int ascii = 0; ascii < 128; ascii++) {
            String unit = Character.toString(ascii);
            String phrase = unit + "A" + unit + "end";
            var reference = Pattern.compile(phrase, FLAGS).matcher("");
            var scan = new LiteralSearch(phrase).scanner();
            for (int i = 0; i < 128; i++) {
                String middle = Character.toString(random.nextInt(128, Character.MAX_CODE_POINT + 1));
                String text = "甲" + unit + "a" + middle + "end" + unit + "A" + unit + "en"
                        + (i % 3 == 0 ? "" : i % 3 == 1 ? phrase : phrase.toUpperCase(Locale.ROOT));
                assertEquals(reference.reset(text).find() ? reference.start() : -1, scan.applyAsInt(text));
            }
        }
    }
}
