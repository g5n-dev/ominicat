package io.ominicat.providers;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;
import org.junit.jupiter.api.Test;

class PcmEnergyTest {
    @Test void splitBatchesAndOffsetViewsMatchTheOriginalSumAtAdjacentThresholds() {
        var random = new Random(0x524d53);
        for (int i = 1; i <= 3500; i++) {
            int count = i < 512 ? i : 1 + random.nextInt(4096);
            var buffer = (i % 100 == 0 ? ByteBuffer.allocateDirect(2 * count + 5)
                    : ByteBuffer.allocate(2 * count + 5)).order(ByteOrder.LITTLE_ENDIAN);
            buffer.position(3);
            for (int j = 0; j < count; j++) {
                buffer.putShort((short) switch (i % 7) {
                    case 0 -> Short.MIN_VALUE;
                    case 1 -> 0;
                    case 2 -> j == 0 ? Short.MAX_VALUE : 0;
                    case 3 -> j == count - 1 ? Short.MIN_VALUE : 0;
                    default -> random.nextInt();
                });
            }
            buffer.flip().position(3);
            check(buffer.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN));
        }
    }

    @Test void largeFramesRetainSequentialRoundingPastTheExactDoubleRange() {
        int count = (1 << 23) + 513;
        ByteBuffer pcm = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 1 << 23; i++) pcm.putShort(Short.MIN_VALUE);
        check(pcm.duplicate().flip().order(ByteOrder.LITTLE_ENDIAN));
        while (pcm.hasRemaining()) pcm.putShort((short) 1);
        check(pcm.flip());
    }

    private static void check(ByteBuffer pcm) {
        int position = pcm.position();
        int limit = pcm.limit();
        double energy = 0;
        for (int i = position; i < limit; i += 2) {
            double sample = pcm.getShort(i) / 32768.0;
            energy += sample * sample;
        }
        double rms = Math.sqrt(energy / (pcm.remaining() / 2));
        for (double threshold : new double[]{Double.MIN_VALUE, 0.02, 1, Math.nextDown(rms), rms, Math.nextUp(rms)}) {
            if (threshold > 0 && threshold <= 1) {
                assertEquals(rms >= threshold, PcmEnergy.active(pcm, threshold));
            }
        }
        assertEquals(position, pcm.position());
        assertEquals(limit, pcm.limit());
    }
}
