package io.ominicat.providers;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.ominicat.core.Frame;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/** Immutable configuration for stateless Chat Completions requests. No turn data is retained. */
final class ChatRequest {
    private static final byte[] BASE64 = utf8(";base64,");
    private static final byte[] IMAGE_END = utf8("\"}}]}]}");
    private final String model;
    private final int maxTokens;
    private final Map<String, String> systemMessage;
    private final byte[] imagePrefix;

    ChatRequest(String model, int maxTokens, String system, String prompt) {
        this.model = model;
        this.maxTokens = maxTokens;
        this.systemMessage = Map.of("role", "system", "content", system);
        imagePrefix = utf8("{\"model\":" + quoted(model) + ",\"stream\":true,\"max_completion_tokens\":" + maxTokens
                + ",\"messages\":[{\"role\":\"system\",\"content\":" + quoted(system)
                + "},{\"role\":\"user\",\"content\":["
                + "{\"type\":\"text\",\"text\":" + quoted(prompt)
                + "},{\"type\":\"image_url\",\"image_url\":{\"url\":\"data:");
    }

    BodyPublisher text(String text) throws JsonProcessingException {
        // A single Jackson pass avoids copying long or heavily escaped text
        // into a second body buffer.
        var messages = List.of(systemMessage, Map.of("role", "user", "content", text));
        var body = Map.of("model", model, "stream", true, "max_completion_tokens", maxTokens, "messages", messages);
        return BodyPublishers.ofByteArray(CompatibleClient.JSON.writeValueAsBytes(body));
    }

    BodyPublisher image(Frame.Image image) {
        // Frame.Image permits only an ASCII media type with no JSON escapes.
        // Basic Base64 has no line breaks. Copy its bytes directly to the wire.
        byte[] mime = utf8(image.mimeType());
        ByteBuffer pixels = image.data();
        byte[] data = new byte[pixels.remaining()];
        pixels.get(data);
        int size = Math.toIntExact((long) imagePrefix.length + mime.length + BASE64.length);
        byte[] prefix = ByteBuffer.allocate(size)
                .put(imagePrefix).put(mime).put(BASE64).array();
        return BodyPublishers.concat(BodyPublishers.ofByteArray(prefix),
                BodyPublishers.ofByteArray(Base64.getEncoder().encode(data)),
                BodyPublishers.ofByteArray(IMAGE_END));
    }

    private static byte[] utf8(String value) { return value.getBytes(StandardCharsets.UTF_8); }

    private static String quoted(String value) {
        try {
            // Use the same UTF-8 writer as dynamic input, including escaped surrogate pairs.
            return new String(CompatibleClient.JSON.writeValueAsBytes(value), StandardCharsets.UTF_8);
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("cannot encode chat configuration", invalid);
        }
    }
}
