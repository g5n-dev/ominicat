package io.ominicat.providers;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ChatDeltaTest {
    private static final String GOOD = "{\"delta\":{\"content\":\"你好😀\\nline\"}}";

    @Test void projectionMatchesTheTreeForRepeatedNamesAndArbitraryValueShapes() throws Exception {
        var random = new Random(36512);
        for (int n = 0; n < 5000; n++) {
            String delta = fields(random, "content", "\"你好😀\\nline\"");
            String choice = fields(random, "delta", delta);
            String data = fields(random, "choices", "[" + choice + "," + GOOD + "]");
            reference(data);
        }
        for (String json : List.of("true", "null", "[]", "{}", "1", "\"hi\"", "[" + GOOD + "]",
                "{\"choices\":[" + GOOD + "],\"choices\":[]}",
                "{\"choices\":[null," + GOOD + "]}",
                "{\"choices\":[" + GOOD + "],\"error\":null}",
                "{\"error\":{\"message\":\"private\"},\"choices\":[" + GOOD + "]}",
                "{\"choices\":[{\"delta\":{\"content\":\"old\",\"content\":null}}]}",
                "{\"cho\\u0069ces\":[{\"delta\":{\"content\":\"x\",\"content\":\"new\"}}]}",
                "{\"choices\":[{\"delta\":{\"content\":\"old\"},\"delta\":true}]}")) {
            reference(json);
        }
    }

    @Test void trailingTokensAndMalformedIgnoredFieldsCannotReleaseEarlierContent() throws Exception {
        String root = "{\"choices\":[" + GOOD + ",{\"other\":[42]}],\"unknown\":{\"a\":[true,\"]\"]}}";
        assertEquals("你好😀\nline", read(root));
        for (int cut = 1; cut < root.length(); cut++) {
            String prefix = root.substring(0, cut);
            assertThrows(IOException.class, () -> read(prefix));
        }
        for (String invalid : List.of(root + " {}", root + " 0", root + "!", root.replace("42", "\"\\q\""),
                root.replace("42", "1e"), root.replace("true", "nul"), root.replace("true", "0 0"),
                root.replace("42", "[".repeat(1500) + "0" + "]".repeat(1500)))) {
            assertThrows(IOException.class, () -> CompatibleClient.JSON.readTree(invalid));
            assertThrows(IOException.class, () -> read(invalid));
        }
    }

    private static String fields(Random random, String key, String value) {
        String[] values = {value, value, value, "null", "true", "1.25", "\"\"", "[]", "{}",
                "[{},[1,2,3]]", "{\"error\":true,\"content\":{\"choices\":[]}}"};
        StringBuilder json = new StringBuilder("{\"ignored\":[{\"content\":\"other\"}]");
        for (int i = random.nextInt(1, 5); i > 0; i--) {
            json.append(",\"").append(key).append("\":").append(values[random.nextInt(values.length)]);
        }
        return json.append(",\"other\":123}").toString();
    }

    private static String read(String text) throws IOException {
        try (var deltas = new ChatDelta()) {
            return deltas.read((text + " trailing").toCharArray(), text.length());
        }
    }

    private static void reference(String input) throws IOException {
        var root = CompatibleClient.JSON.readTree(input);
        if (root.has("error")) {
            var failure = assertThrows(ProviderException.class, () -> read(input));
            assertEquals(502, failure.status());
            assertFalse(failure.getMessage().contains("private"));
        } else {
            var value = root.path("choices").path(0).path("delta").path("content");
            assertEquals(value.isTextual() ? value.textValue() : null, read(input), input);
        }
    }
}
