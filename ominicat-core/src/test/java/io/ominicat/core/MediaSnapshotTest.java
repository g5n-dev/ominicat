package io.ominicat.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ReadOnlyBufferException;
import java.util.Random;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class MediaSnapshotTest {
    @Test void imageTypeRetainsTheExactAsciiGrammar() {
        var data = ByteBuffer.wrap(new byte[]{1});
        var grammar = Pattern.compile("image/[A-Za-z0-9.+-]+");
        for (int c = Character.MIN_VALUE; c <= Character.MAX_VALUE; c++) {
            String candidate = "image/a" + (char) c + "9";
            if (grammar.matcher(candidate).matches()) {
                assertEquals(candidate, new Frame.Image(data, candidate).mimeType());
            } else {
                assertThrows(IllegalArgumentException.class, () -> new Frame.Image(data, candidate));
            }
        }
        for (String invalid : new String[]{"", "image", "Image/png", "image/", "/png", "image/png\n", "image/𝟘"}) {
            assertThrows(IllegalArgumentException.class, () -> new Frame.Image(data, invalid));
        }
        for (String valid : new String[]{"image/svg+xml", "image/vnd.a-b.9", "image/.", "image/" + "A".repeat(8192)}) {
            assertEquals(valid, new Frame.Image(data, valid).mimeType());
        }
        assertThrows(NullPointerException.class, () -> new Frame.Image(data, null));
    }

    @Test void slicedDirectAndHeapBuffersPreserveCursorMarkOrderAndExclusiveOwnership() {
        var random = new Random(7391);
        for (int index = 0; index < 600; index++) {
            int size = 4 * (1 + random.nextInt(2048));
            byte[] bytes = new byte[size];
            random.nextBytes(bytes);
            ByteBuffer storage = (index & 1) == 0 ? ByteBuffer.allocate(size + 16) : ByteBuffer.allocateDirect(size + 16);
            storage.put(9, bytes);
            var view = storage.slice(2, size + 12);
            if ((index & 2) != 0) view = view.asReadOnlyBuffer();
            var order = (index & 4) == 0 ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN;
            view.order(order).position(3).mark().position(7).limit(7 + size);
            var audio = new Frame.Audio(view, 48000, 2, "side", 3);
            var image = new Frame.Image(view, "image/webp");
            assertEquals(7, view.position());
            assertEquals(7 + size, view.limit());
            assertEquals(order, view.order());
            assertEquals(3, view.reset().position());
            storage.put(9, new byte[size]);
            assertEquals(ByteOrder.LITTLE_ENDIAN, audio.data().order());
            verify(bytes, audio.data(), audio.data());
            verify(bytes, image.data(), image.data());
        }
    }

    private static void verify(byte[] expected, ByteBuffer first, ByteBuffer second) {
        assertTrue(first.isReadOnly());
        assertTrue(second.isReadOnly());
        assertFalse(first.hasArray());
        assertThrows(ReadOnlyBufferException.class, () -> second.put(0, (byte) 0));
        byte[] actual = new byte[first.remaining()];
        first.get(actual);
        assertArrayEquals(expected, actual);
        assertEquals(0, second.position());
        assertEquals(ByteBuffer.wrap(expected), second);
    }
}
