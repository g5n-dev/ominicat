package io.ominicat.providers;

import java.util.Map;
import java.util.Set;

final class Options {
    private static final Set<String> HTTP = Set.of("baseUrl", "model", "apiKeyEnv", "timeoutSeconds",
            "bodyIdleTimeoutMillis", "maxResponseBytes", "providerQueueCapacity", "providerQueueTimeoutMillis");

    private Options() { }

    static void allowedHttp(Map<String, String> options, String... extra) {
        checkKeys(options, HTTP, Set.of(extra));
    }

    static void allowed(Map<String, String> options, String... names) {
        checkKeys(options, Set.of(), Set.of(names));
    }

    private static void checkKeys(Map<String, String> options, Set<String> shared, Set<String> specific) {
        for (String name : options.keySet()) {
            if (!shared.contains(name) && !specific.contains(name)) throw new IllegalArgumentException("unknown option: " + name);
        }
    }

    static int integer(Map<String, String> options, String name, int fallback, int min, int max) {
        int value = Integer.parseInt(options.getOrDefault(name, Integer.toString(fallback)));
        if (value < min || value > max) throw new IllegalArgumentException(name + " must be in " + min + ".." + max);
        return value;
    }
}
