package io.ominicat.conversation;

import java.util.Arrays;

/**
 * Temporary two-character index for a block of up to 64 turns. An exact
 * match must contain every adjacent pair in the supported prefix. Collisions
 * and out-of-order pairs only add candidates for the original scanner.
 */
final class TurnCandidates {
    private static final int MASK = (1 << 10) - 1;
    private final long[] postings = new long[MASK + 1];

    static boolean supports(String literal) {
        return literal.length() >= 2 && supported(literal.charAt(0)) && supported(literal.charAt(1));
    }

    private static boolean supported(char value) {
        return value < 128 || value >= 0x4e00 && value <= 0x9fff;
    }

    int collect(ConversationWindow window, String speaker, int base) {
        Arrays.fill(postings, 0L);
        int end = Math.min(window.size(), base + Long.SIZE);
        for (int i = base; i < end; i++) {
            Turn turn = window.turn(i);
            if (turn.speaker().equals(speaker)) add(1L << (i - base), turn.text());
        }
        return end;
    }

    private void add(long bit, String text) {
        if (text.length() < 2) return;
        int pair = code(text.charAt(0));
        for (int i = 1; i < text.length(); i++) {
            pair = next(pair, text.charAt(i));
            postings[pair] |= bit;
        }
    }

    long candidates(String literal) {
        long possible = -1L;
        int pair = code(literal.charAt(0));
        int limit = Math.min(literal.length(), 16);
        for (int i = 1; i < limit && possible != 0 && supported(literal.charAt(i)); i++) {
            pair = next(pair, literal.charAt(i));
            possible &= postings[pair];
        }
        return possible;
    }

    private static int next(int previous, char value) {
        return ((previous << 5) | code(value)) & MASK;
    }

    // Low five bits ignore ASCII case. Preserve the simple Unicode folds
    // that can match an ASCII letter. Basic ideographs have no case pairs.
    private static int code(char value) {
        if (!supported(value)) value = Character.toLowerCase(Character.toUpperCase(value));
        return value & 31;
    }
}
