package io.ominicat.server;

import io.ominicat.core.Frame;

/**
 * Recognize three short, unescaped transcript layouts. Any deviation goes
 * through the regular codec, including extra fields, escapes and other numbers.
 */
final class PlainTranscript {
    private static final String PREFIX = "{\"type\":\"transcript\",\"text\":\"";
    private static final String ROLE = ",\"role\":\"";
    private static final String REVISION = ",\"revision\":";
    private static final String CONFIDENCE = ",\"confidence\":";

    // Test only the last field name here. The full reader still checks
    // its value and every delimiter. An unfamiliar suffix uses the codec.
    private static boolean hasKnownTail(String input) {
        int end = input.length() - 2;
        if (input.charAt(end + 1) != '}') return false;
        if (input.charAt(end) == '"') {
            int start = input.lastIndexOf('"', end - 1);
            return input.startsWith(ROLE, start + 1 - ROLE.length());
        }
        if (input.charAt(end) < '0' || input.charAt(end) > '9') return false;
        int last = input.lastIndexOf(',');
        return input.startsWith(REVISION, last) || input.startsWith(CONFIDENCE, last);
    }

    private PlainTranscript() {}

    static Frame.Transcript decode(String input) {
        if (!PlainFields.matches(input, PREFIX) || !hasKnownTail(input)) return null;
        var fields = new PlainFields(input, PREFIX);
        String text = fields.string();
        if (text == null || !fields.take(",\"speaker\":\"")) return null;
        String speaker = fields.string();
        if (speaker == null) return null;
        // Studio writes role here. The public codec writes it last.
        String role = null;
        if (fields.take(ROLE)) {
            role = fields.string();
            if (role == null) return null;
        }
        if (!fields.take(",\"startMillis\":")) return null;
        long start = fields.number();
        if (start < 0 || !fields.take(",\"endMillis\":")) return null;
        long end = fields.number();
        if (end < 0 || !fields.take(",\"finalResult\":")) return null;
        boolean complete = fields.take("true");
        if (!complete && !fields.take("false")) return null;
        if (!fields.take(CONFIDENCE)) return null;
        double confidence = fields.unitDecimal();
        if (Double.isNaN(confidence)) return null;
        // The original six-field format derives identity and role in Frame.
        if (role == null && fields.atObjectEnd()) {
            return new Frame.Transcript(text, speaker, start, end, complete, confidence);
        }
        if (!fields.take(",\"segmentId\":\"")) return null;
        String id = fields.string();
        if (id == null || !fields.take(REVISION)) return null;
        long revision = fields.number();
        if (role == null && fields.take(ROLE)) role = fields.string();
        if (role == null || revision < 0 || !fields.atObjectEnd()) return null;
        return new Frame.Transcript(text, speaker, start, end, complete, confidence, id, revision, role);
    }
}
