package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class JsonBytesTest {
    private int measure(String text, int limit) {
        var fields = new JsonBytes.Fields(limit);
        fields.add(text);
        return fields.measured();
    }

    @Test void onlyUnescapedLongFieldsMayReuseTheirCheckedLengths() {
        for (int i = 0; i <= Character.MAX_VALUE; i++) {
            char unit = (char) i;
            String value = "字".repeat(127) + unit;
            var fields = new JsonBytes.Fields(400);
            fields.add(value);
            if (Character.isSurrogate(unit)) {
                assertEquals(JsonBytes.FALLBACK, fields.measured());
                assertEquals(JsonBytes.FALLBACK, fields.literalBytes(value));
            } else {
                int bytes = value.getBytes(StandardCharsets.UTF_8).length;
                assertEquals(bytes, fields.measured());
                boolean quoted = unit < 32 || unit == '"' || unit == '\\';
                assertEquals(quoted ? JsonBytes.FALLBACK : bytes, fields.literalBytes(value));
            }
        }
    }

    @Test void aDirectFieldCanContainACompletePairButCannotHideABrokenOne() {
        String text = "字".repeat(128) + "😀";
        var fields = new JsonBytes.Fields(388);
        fields.add(text);
        assertEquals(388, fields.measured());
        assertEquals(388, fields.literalBytes(text));
        assertEquals(JsonBytes.OVERSIZE, measure(text, 387));
        assertEquals(JsonBytes.FALLBACK, measure(text.substring(0, text.length() - 1), 388));
        assertEquals(JsonBytes.FALLBACK, measure(text + "\n", 400));
    }

    @Test void oneFieldCannotSpendAnotherFieldsBudget() {
        String body = "字".repeat(128);
        String id = "x".repeat(128);
        var fields = new JsonBytes.Fields(512);
        fields.add(body);
        fields.add(id);
        assertEquals(512, fields.measured());
        assertEquals(384, fields.literalBytes(body));
        assertEquals(JsonBytes.FALLBACK, fields.literalBytes(id));
        fields.add("x");
        fields.add("");
        assertEquals(JsonBytes.OVERSIZE, fields.measured());

        var surrogate = new JsonBytes.Fields(512);
        surrogate.add("😀");
        surrogate.add(id);
        assertEquals(JsonBytes.FALLBACK, surrogate.measured());
    }

    @Test void shortFieldsCountBeforeEscapingAndRouteEverySurrogateToTheStringCodec() {
        for (int i = 0; i <= Character.MAX_VALUE; i++) {
            String value = "a" + (char) i + "z";
            if (Character.isSurrogate((char) i)) {
                assertEquals(JsonBytes.FALLBACK, measure(value, 20));
            } else {
                int bytes = value.getBytes(StandardCharsets.UTF_8).length;
                assertEquals(bytes, measure(value, bytes));
                assertEquals(JsonBytes.OVERSIZE, measure(value, bytes - 1));
            }
        }
        assertEquals(JsonBytes.FALLBACK, measure("a😀z", 6));
        assertEquals(6, JsonBytes.plainBytes("a😀z", 6));
        assertEquals(6, JsonBytes.wireBytes("a😀z", 6));
        assertEquals(0, measure("", 0));
        assertEquals(JsonBytes.OVERSIZE, measure("", -1));
        assertEquals(JsonBytes.OVERSIZE, measure("x", Integer.MIN_VALUE));
        assertEquals(3, measure("\n\\\"", 3));
        assertEquals(JsonBytes.FALLBACK, JsonBytes.plainBytes("\n\\\"", 3));
    }
}
