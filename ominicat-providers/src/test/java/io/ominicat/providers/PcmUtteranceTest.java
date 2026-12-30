package io.ominicat.providers;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

class PcmUtteranceTest {
    @Test void arbitrarySplitsProduceOneExactMultipartWithIsolatedStorage() {
        Random random = new Random(0x711abc);
        var audio = new PcmUtterance();
        for (int n = 0; n < 200; n++) {
            int[] pieces = {2, 4, 510, 512, 514, 640, 1024, 4096};
            byte[] expected = new byte[2 + 2 * random.nextInt(20_000)];
            random.nextBytes(expected);
            for (int offset = 0; offset < expected.length;) {
                int length = Math.min(pieces[random.nextInt(pieces.length)], expected.length - offset);
                ByteBuffer source = ByteBuffer.allocateDirect(length + 7);
                source.position(3).put(expected, offset, length).flip().position(3);
                var frame = new Frame.Audio(source, 16000, 1);
                source.put(3, (byte) (source.get(3) ^ 1));
                audio.append(frame.data());
                assertEquals(0, frame.data().position());
                assertEquals(length, frame.data().remaining());
                offset += length;
                assertEquals(offset, audio.size());
            }
            byte[] actual = audio.drainMultipart("模型", "fixture", 16000, 1);
            assertEquals(0, audio.size());
            check(expected, actual);
        }
    }

    @Test void resetDiscardsBothCoalescedSmallFramesAndLargeViews() {
        var audio = new PcmUtterance();
        var tiny = new Frame.Audio(ByteBuffer.wrap(new byte[] {9, 7}), 16000, 1);
        for (int i = 0; i < 50_000; i++) audio.append(tiny.data());
        assertEquals(100_000, audio.size());
        audio.append(ByteBuffer.allocate(65_536).asReadOnlyBuffer());
        audio.clear();
        audio.clear();
        assertEquals(0, audio.size());
        audio.append(tiny.data());
        check(new byte[] {9, 7}, audio.drainMultipart("模型", "fixture", 16000, 1));
    }

    @Test void nonzeroSourcePositionsSurvivePartialAndFullBlocks() {
        var audio = new PcmUtterance();
        byte[] expected = new byte[3076];
        new Random(17).nextBytes(expected);
        int offset = 0;
        for (int count : new int[] {2, 1280, 126, 1024, 644}) {
            var direct = ByteBuffer.allocateDirect(count + 13);
            direct.position(7).put(expected, offset, count).flip().position(7);
            var view = direct.asReadOnlyBuffer();
            audio.append(view);
            assertEquals(7, view.position());
            assertEquals(7 + count, view.limit());
            offset += count;
        }
        assertEquals(expected.length, offset);
        check(expected, audio.drainMultipart("模型", "fixture", 16000, 1));
    }

    @Test void configuredMaximumRetainsEveryByteAcrossBlockBoundaries() {
        var audio = new PcmUtterance();
        byte[] expected = new byte[16 * 1024 * 1024];
        new Random(0x4422).nextBytes(expected);
        for (int offset = 0; offset < expected.length; offset += 65536) {
            var frame = new Frame.Audio(ByteBuffer.wrap(expected, offset, 65536), 16000, 1);
            audio.append(frame.data());
        }
        check(expected, audio.drainMultipart("模型", "fixture", 16000, 1));
        assertEquals(0, audio.size());
    }

    private static void check(byte[] pcm, byte[] message) {
        byte[] prefix = ("--fixture\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n模型\r\n"
                + "--fixture\r\nContent-Disposition: form-data; name=\"file\"; filename=\"utterance.wav\"\r\n"
                + "Content-Type: audio/wav\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] suffix = "\r\n--fixture--\r\n".getBytes(StandardCharsets.US_ASCII);
        assertEquals(prefix.length + 44 + pcm.length + suffix.length, message.length);
        assertArrayEquals(prefix, Arrays.copyOf(message, prefix.length));
        assertArrayEquals(suffix, Arrays.copyOfRange(message, message.length - suffix.length, message.length));
        ByteBuffer wav = ByteBuffer.wrap(message, prefix.length, 44).slice().order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0x46464952, wav.getInt()); // RIFF
        assertEquals(36 + pcm.length, wav.getInt());
        assertEquals(0x45564157, wav.getInt()); // WAVE
        assertEquals(0x20746d66, wav.getInt()); // fmt
        assertEquals(16, wav.getInt());
        assertEquals(1, wav.getShort());
        assertEquals(1, wav.getShort());
        assertEquals(16000, wav.getInt());
        assertEquals(32000, wav.getInt());
        assertEquals(2, wav.getShort());
        assertEquals(16, wav.getShort());
        assertEquals(0x61746164, wav.getInt()); // data
        assertEquals(pcm.length, wav.getInt());
        int offset = prefix.length + 44;
        assertEquals(-1, Arrays.mismatch(pcm, 0, pcm.length, message, offset, offset + pcm.length));
    }
}
