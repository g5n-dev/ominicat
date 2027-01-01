package io.ominicat.server;

/** Byte budgets for complete JSON, directly quoted text and fields still awaiting escaping. */
final class JsonBytes {
    static final int FALLBACK = -1;
    static final int OVERSIZE = -2;
    private enum Kind { WIRE, PLAIN, FIELD }

    private JsonBytes() { }

    private static final boolean[] PLAIN_ASCII = new boolean[128];
    static {
        for (int i = 0; i < PLAIN_ASCII.length; i++) PLAIN_ASCII[i] = plain(i);
    }

    static boolean plain(int value) {
        return value >= 32 && value != '"' && value != '\\';
    }

    // Count and validate in the same pass. Only a body written directly
    // between quotes needs the additional JSON check.
    private static int utf8Length(String value, int limit, Kind kind) {
        // Reserve one byte for each UTF-16 unit and charge only the extra bytes below.
        if (value.length() > limit) return OVERSIZE;
        int remaining = limit - value.length();
        for (int i = 0; i < value.length(); i++) {
            char unit = value.charAt(i);
            if (unit < 0x80) {
                if (kind == Kind.PLAIN && !PLAIN_ASCII[unit]) return FALLBACK;
                continue;
            }
            if (Character.isSurrogate(unit)) {
                if (kind == Kind.FIELD || !Character.isHighSurrogate(unit) || ++i == value.length()
                        || !Character.isLowSurrogate(value.charAt(i))) return FALLBACK;
            }
            // A pair adds two bytes to its two UTF-16 units.
            remaining -= unit < 0x800 ? 1 : 2;
            if (remaining < 0) return OVERSIZE;
        }
        return limit - remaining;
    }

    static int plainBytes(String value, int limit) {
        return utf8Length(value, limit, Kind.PLAIN);
    }

    // Each field spends only the remaining bytes. Keep at most one checked
    // immutable string for the direct writer, without retaining offsets or
    // allocating buffers per field. Short values stay in the JSON generator.
    static final class Fields {
        private final int limit;
        private int remaining;
        private String literal;
        private int bytes;

        Fields(int limit) {
            this.limit = limit;
            this.remaining = limit < 0 ? OVERSIZE : limit;
        }

        void add(String value) {
            if (remaining < 0) return;
            int cost = FALLBACK;
            if (literal == null && value.length() >= 128) {
                cost = plainBytes(value, remaining);
                if (cost >= 0) {
                    literal = value;
                    bytes = cost;
                }
            }
            // For other fields this is a lower bound before escaping. The
            // UTF-8 generator represents surrogate pairs differently from
            // the public String encoder, so those take the String path.
            if (cost == FALLBACK) cost = utf8Length(value, remaining, Kind.FIELD);
            remaining = cost < 0 ? cost : remaining - cost;
        }

        int measured() { return remaining < 0 ? remaining : limit - remaining; }

        int literalBytes(String value) { return value == literal ? bytes : FALLBACK; }
    }

    static int wireBytes(String json, int limit) {
        return utf8Length(json, limit, Kind.WIRE);
    }
}
