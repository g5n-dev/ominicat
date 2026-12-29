package io.ominicat.conversation;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Compiled once per processor. Dynamic text is always appended literally. */
final class PromptTemplate {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([A-Za-z][A-Za-z0-9_]*)}}");
    private enum Kind { LITERAL, TRANSCRIPT, HISTORY }
    private record Part(Kind kind, String literal) {
        static final Part TRANSCRIPT = new Part(Kind.TRANSCRIPT, "");
        static final Part HISTORY = new Part(Kind.HISTORY, "");
        static Part literal(String value) { return new Part(Kind.LITERAL, value); }
    }

    private final Part[] parts;
    private final long fixedLength;
    private final int transcriptUses;
    private final int historyUses;
    private final int limit;

    PromptTemplate(String source, String speaker, String role, String context, String instruction, int limit) {
        var parsed = new ArrayList<Part>();
        Matcher matcher = PLACEHOLDER.matcher(source);
        int cursor = 0;
        while (matcher.find()) {
            if (cursor < matcher.start()) parsed.add(Part.literal(source.substring(cursor, matcher.start())));
            String name = matcher.group(1);
            parsed.add(switch (name) {
                case "role" -> Part.literal(role);
                case "context" -> Part.literal(context);
                case "instruction" -> Part.literal(instruction);
                case "speaker" -> Part.literal(speaker);
                case "transcript" -> Part.TRANSCRIPT;
                case "history" -> Part.HISTORY;
                default -> throw new IllegalArgumentException("unknown template variable: " + name);
            });
            cursor = matcher.end();
        }
        if (cursor < source.length()) parsed.add(Part.literal(source.substring(cursor)));
        parts = parsed.toArray(Part[]::new);
        long fixed = 0;
        int texts = 0;
        int histories = 0;
        for (Part part : parts) {
            switch (part.kind) {
                case LITERAL -> fixed += part.literal.length();
                case TRANSCRIPT -> texts++;
                case HISTORY -> histories++;
            }
        }
        this.limit = limit;
        fixedLength = fixed;
        transcriptUses = texts;
        historyUses = histories;
    }

    String render(String text, ConversationWindow window) {
        // Reject oversize expansions before allocating any expanded text.
        long base = fixedLength + (long) transcriptUses * text.length();
        if (base > limit) throw new IllegalArgumentException("prompt exceeds maxPromptChars even without history");
        int length = (int) base;
        History history = null;
        if (historyUses != 0) {
            history = new History((limit - length) / historyUses);
            window.visitNewestFirst(history::include);
            length += history.length * historyUses;
        }
        StringBuilder result = new StringBuilder(length);
        for (Part part : parts) {
            switch (part.kind) {
                case LITERAL -> result.append(part.literal);
                case TRANSCRIPT -> result.append(text);
                case HISTORY -> history.appendTo(result);
            }
        }
        return result.toString();
    }

    /** Only complete lines from the newest suffix can contribute to this prompt. */
    private static final class History {
        private final int budget;
        private final List<Turn> newest = new ArrayList<>();
        private int length;

        History(int budget) { this.budget = budget; }

        boolean include(Turn turn) {
            long candidate = (long) length + turn.speaker().length() + 2 + turn.text().length()
                    + (newest.isEmpty() ? 0 : 1);
            if (candidate > budget) {
                if (newest.isEmpty()) throw new IllegalArgumentException("latest turn exceeds maxPromptChars");
                return false;
            }
            newest.add(turn);
            length = (int) candidate;
            return true;
        }

        void appendTo(StringBuilder result) {
            for (int i = newest.size() - 1; i >= 0; i--) {
                if (i < newest.size() - 1) result.append('\n');
                Turn turn = newest.get(i);
                result.append(turn.speaker()).append(": ").append(turn.text());
            }
        }
    }
}
