package io.ominicat.providers;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import java.io.IOException;

/** Validate one complete JSON event, retaining only choices[0].delta.content. */
final class ChatDelta {
    private ChatDelta() { }

    static String read(char[] event, int length) throws IOException {
        try (JsonParser json = CompatibleClient.JSON.createParser(event, 0, length)) {
            String text = null;
            boolean error = false;
            if (json.nextToken() == JsonToken.START_OBJECT) {
                while (json.nextValue() != JsonToken.END_OBJECT) {
                    if ("choices".equals(json.currentName())) text = choices(json);
                    else {
                        if ("error".equals(json.currentName())) error = true;
                        json.skipChildren();
                    }
                }
            } else json.skipChildren();
            // Validate ignored fields and trailing input before the caller emits any text.
            if (json.nextToken() != null) throw new IOException("provider stream event has trailing data");
            if (error) throw new ProviderException("provider reported a stream error", 502);
            return text;
        }
    }

    private static String choices(JsonParser json) throws IOException {
        if (!json.isExpectedStartArrayToken()) {
            json.skipChildren();
            return null;
        }
        if (json.nextToken() == JsonToken.END_ARRAY) return null;
        String text = null;
        if (json.isExpectedStartObjectToken()) {
            while (json.nextValue() != JsonToken.END_OBJECT) {
                if ("delta".equals(json.currentName())) text = delta(json);
                else json.skipChildren();
            }
        } else json.skipChildren();
        while (json.nextToken() != JsonToken.END_ARRAY) json.skipChildren();
        return text;
    }

    private static String delta(JsonParser json) throws IOException {
        if (!json.isExpectedStartObjectToken()) {
            json.skipChildren();
            return null;
        }
        String text = null;
        while (json.nextValue() != JsonToken.END_OBJECT) {
            // Match the tree reader's last-value semantics, including null or non-text replacements.
            if ("content".equals(json.currentName())) {
                text = json.hasToken(JsonToken.VALUE_STRING) ? json.getText() : null;
            }
            json.skipChildren();
        }
        return text;
    }
}
