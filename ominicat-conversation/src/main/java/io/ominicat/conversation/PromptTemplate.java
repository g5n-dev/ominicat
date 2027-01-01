package io.ominicat.conversation;

import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Compiled once per processor. Dynamic text is always appended literally. */
final class PromptTemplate {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([A-Za-z][A-Za-z0-9_]*)}}");
    private record Slot(String prefix, boolean history) {
        private static final Slot HISTORY = new Slot("", true);
        private static final Slot TRANSCRIPT = new Slot("", false);

        static Slot after(StringBuilder prefix, boolean history) {
            if (prefix.isEmpty()) return history ? HISTORY : TRANSCRIPT;
            return new Slot(prefix.toString(), history);
        }
    }

    private final Slot[] slots;
    private final String suffix;
    private final long fixedLength;
    private final int transcriptUses;
    private final int historyUses;
    private final int limit;

    PromptTemplate(String source, String speaker, String role, String context, String instruction, int limit) {
        var compiled = new ArrayList<Slot>();
        var prefix = new StringBuilder();
        this.limit = limit;
        Matcher matcher = PLACEHOLDER.matcher(source);
        int cursor = 0;
        int histories = 0;
        long fixed = 0;
        while (matcher.find()) {
            fixed += matcher.start() - cursor;
            if (fixed <= limit) prefix.append(source, cursor, matcher.start());
            String name = matcher.group(1);
            switch (name) {
                case "history", "transcript" -> {
                    boolean history = name.equals("history");
                    if (history) histories++;
                    if (fixed <= limit) compiled.add(Slot.after(prefix, history));
                    prefix.setLength(0);
                }
                default -> {
                    String value = switch (name) {
                        case "role" -> role;
                        case "context" -> context;
                        case "instruction" -> instruction;
                        case "speaker" -> speaker;
                        default -> throw new IllegalArgumentException("unknown template variable: " + name);
                    };
                    fixed += value.length();
                    if (fixed <= limit) prefix.append(value);
                }
            }
            cursor = matcher.end();
        }
        fixedLength = fixed + source.length() - cursor;
        if (fixedLength > limit) {
            slots = new Slot[0];
            suffix = "";
            historyUses = 0;
            transcriptUses = 0;
        } else {
            slots = compiled.toArray(Slot[]::new);
            suffix = prefix.append(source, cursor, source.length()).toString();
            historyUses = histories;
            transcriptUses = slots.length - histories;
        }
    }

    String render(String text, ConversationWindow window) {
        // Reject oversize expansions before allocating any expanded text.
        long base = fixedLength + (long) transcriptUses * text.length();
        if (base > limit) throw new IllegalArgumentException("prompt exceeds maxPromptChars even without history");
        if (slots.length == 0) return suffix;
        if (historyUses == 0 && transcriptUses == 1) {
            return fixedLength == 0 ? text : slots[0].prefix + text + suffix;
        }
        int length = (int) base;
        int first = window.size();
        if (historyUses != 0) {
            int budget = (limit - length) / historyUses;
            int used = 0;
            while (first > 0) {
                Turn turn = window.turn(first - 1);
                long candidate = (long) used + turn.speaker().length() + 2 + turn.text().length()
                        + (used == 0 ? 0 : 1);
                if (candidate > budget) {
                    if (used == 0) throw new IllegalArgumentException("latest turn exceeds maxPromptChars");
                    break;
                }
                used = (int) candidate;
                first--;
            }
            length += used * historyUses;
            // Reuse one history string within this render. Avoid allocating
            // join storage proportional to a long run of empty substitutions.
            if (historyUses > 1 && slots.length <= length) {
                var history = new StringBuilder(used);
                appendHistory(history, window, first);
                return join(text, history.toString());
            }
        }
        if (transcriptUses == 0 && historyUses == 1 && first == window.size() - 1) {
            Turn turn = window.turn(first);
            return slots[0].prefix + turn.speaker() + ": " + turn.text() + suffix;
        }
        return expand(text, window, first, length);
    }

    private String expand(String text, ConversationWindow window, int first, int length) {
        StringBuilder result = new StringBuilder(length);
        for (Slot slot : slots) {
            result.append(slot.prefix);
            if (slot.history) appendHistory(result, window, first);
            else result.append(text);
        }
        return result.append(suffix).toString();
    }

    private String join(String text, String history) {
        String[] parts = new String[slots.length * 2 + 1];
        int offset = 0;
        for (Slot slot : slots) {
            parts[offset++] = slot.prefix;
            parts[offset++] = slot.history ? history : text;
        }
        parts[offset] = suffix;
        return String.join("", parts);
    }

    private static void appendHistory(StringBuilder result, ConversationWindow window, int first) {
        for (int i = first; i < window.size(); i++) {
            if (i > first) result.append('\n');
            Turn turn = window.turn(i);
            result.append(turn.speaker()).append(": ").append(turn.text());
        }
    }
}
