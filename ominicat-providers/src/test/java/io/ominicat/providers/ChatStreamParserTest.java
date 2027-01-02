package io.ominicat.providers;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ChatStreamParserTest {
    private static final String GOOD = "{\"choices\":[{\"delta\":{\"content\":\"yes\"}}]}";

    private static String read(ChatDelta parser, String value) throws IOException {
        return parser.read((value + "bad suffix").toCharArray(), value.length());
    }

    @Test void adjacentEventsShareNoValuesOrTrailingInput() throws Exception {
        var random = new Random(76421);
        try (var parser = new ChatDelta()) {
            for (int i = 0; i < 2000; i++) {
                String label = "回答😺" + i + "\n\t";
                String key = CompatibleClient.JSON.writeValueAsString(label);
                String event = switch (random.nextInt(9)) {
                    case 0 -> key;
                    case 1 -> "null";
                    case 2 -> "[true, " + GOOD + "]";
                    case 3 -> "-321.999e+3";
                    case 4 -> "true";
                    case 5 -> "{\"choices\":[{\"delta\":{\"content\":15}}]}";
                    case 6 -> GOOD;
                    default -> "{\"choices\":[{\"delta\":{\"content\":\"old\",\"content\":" + key + "}}]}";
                };
                String padded = (i & 1) == 0 ? event : " ".repeat(random.nextInt(4)) + event + "\t\r\n ".repeat(random.nextInt(5));
                var expected = CompatibleClient.JSON.readTree(padded).path("choices").path(0).path("delta").path("content");
                assertEquals(expected.textValue(), read(parser, padded), event);
            }
        }
    }

    @Test void rejectExtraDataAcrossSmallAndLargeEventBoundaries() throws Exception {
        var sizes = List.of(0, 1, 2000, 2047, 2048, 2049, 4000, 8192, 65_400);
        for (int size : sizes) {
            String valid = GOOD + " ".repeat(size);
            try (var parser = new ChatDelta()) {
                assertEquals("yes", read(parser, valid));
                assertNull(read(parser, "[]"));
                assertEquals("yes", read(parser, GOOD));
            }
            for (String tail : List.of("0", "{}", "true", "{", "\u0000", "\u000b", "\u00a0", "]", GOOD)) {
                try (var parser = new ChatDelta()) {
                    assertEquals("yes", read(parser, GOOD));
                    assertThrows(IOException.class, () -> read(parser, valid + tail));
                }
            }
        }
    }

    @Test void truncatedIgnoredDataFailsInItsOwnEvent() throws Exception {
        String big = "\"" + "a".repeat(50_000);
        for (String broken : List.of(big, GOOD + "1", GOOD.substring(0, GOOD.length() - 1) + ",\"tag\":" + big,
                "1e", "nul", "false [", "{\"extra\":[true}", "{\"error\":null} {}")) {
            try (var parser = new ChatDelta()) {
                assertEquals("yes", read(parser, GOOD));
                assertThrows(IOException.class, () -> read(parser, broken));
            }
        }
    }

    @Test void compareMutatedObjectBoundariesWithAnIndependentTreeRead() throws Exception {
        var random = new Random(45991);
        String symbols = "{}[]{}: \r\t\n,0\\\"好";
        String root = GOOD.substring(0, GOOD.length() - 1) + ",\"extra\":[true,{},[1]]}";
        for (int i = 0; i < 2000; i++) {
            var buffer = new StringBuilder(root);
            int at = random.nextInt(1, root.length() - 1);
            char c = symbols.charAt(random.nextInt(symbols.length()));
            switch (i % 4) {
                case 0 -> buffer.insert(at, c);
                case 1 -> buffer.setCharAt(at, c);
                case 2 -> buffer.deleteCharAt(at);
                default -> buffer.insert(at, GOOD);
            }
            String mutated = buffer.toString();
            try (var parser = new ChatDelta()) {
                assertEquals("yes", read(parser, GOOD));
                String expected;
                try {
                    expected = CompatibleClient.JSON.readTree(mutated)
                            .path("choices").path(0).path("delta").path("content").textValue();
                } catch (IOException invalid) {
                    assertThrows(IOException.class, () -> read(parser, mutated));
                    continue;
                }
                assertEquals(expected, read(parser, mutated));
                assertEquals("yes", read(parser, GOOD));
            }
        }
    }
}
