package io.ominicat.core.spi;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Processor;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class ProcessorTypeTest {
    private static final Pattern ORIGINAL = Pattern.compile("[a-z][a-z0-9._-]{0,63}");

    @Test void agreesWithOriginalSyntaxForEveryCodeUnitAndBothLengthBoundaries() {
        assertFalse(ProcessorFactory.isValidType(null));
        for (int unit = 0; unit <= Character.MAX_VALUE; unit++) {
            String token = Character.toString((char) unit);
            compare(token);
            compare("p" + token);
        }
        var random = new Random(73);
        String allowed = "abcdefghijklmnopqrstuvwxyz0123456789._-";
        for (int i = 0; i < 4096; i++) {
            StringBuilder id = new StringBuilder();
            int length = i % 70;
            for (int j = 0; j < length; j++) id.append(allowed.charAt(random.nextInt(allowed.length())));
            compare(id.toString());
            if (length > 0) {
                id.setCharAt(random.nextInt(length), (char) random.nextInt(65536));
                compare(id.toString());
            }
        }
    }

    @Test void discoveryAndDescriptionsUseTheSameIdentifierGrammar() {
        for (String id : new String[]{"a", "foo.bar_8-v1", "a".repeat(64), "A", " a", "a ", "9a", "", "x\n",
                "é", "p:protocol", "a".repeat(65)}) {
            var registry = new PluginRegistry(new ClassLoader(null) { });
            var factory = new ProcessorFactory() {
                @Override public String type() { return id; }
                @Override public Processor create(Map<String, String> options) { throw new AssertionError(); }
            };
            if (ORIGINAL.matcher(id).matches()) {
                assertTrue(registry.register(factory).types().contains(id));
                assertEquals(id, new ProcessorDescription(id, Optional.empty(), Map.of()).type());
            } else {
                assertThrows(IllegalArgumentException.class, () -> registry.register(factory));
                assertThrows(IllegalArgumentException.class, () -> new ProcessorDescription(id, Optional.empty(), Map.of()));
            }
        }
    }

    private static void compare(String id) {
        assertEquals(ORIGINAL.matcher(id).matches(), ProcessorFactory.isValidType(id), () -> "type " + id);
    }
}
