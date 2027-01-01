package io.ominicat.core.spi;

import io.ominicat.core.Processor;
import java.util.Map;

/**
 * Java ServiceLoader extension point. A provider JAR registers its implementation in
 * META-INF/services/io.ominicat.core.spi.ProcessorFactory. Factories must create a
 * fresh processor for every call; configuration values must not contain resolved secrets.
 */
public interface ProcessorFactory {
    /** Stable configuration type, such as {@code echo} or {@code acme-inspection}. */
    String type();

    /** Check the ASCII type syntax shared by registration, declarations and stage configuration. */
    static boolean isValidType(String value) {
        if (value == null || value.isEmpty() || value.length() > 64) return false;
        char first = value.charAt(0);
        if (first < 'a' || first > 'z') return false;
        for (int i = 1; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '.' || c == '_' || c == '-') continue;
            return false;
        }
        return true;
    }

    /** Create a new stage from an immutable options snapshot. */
    Processor create(Map<String, String> options);
}
