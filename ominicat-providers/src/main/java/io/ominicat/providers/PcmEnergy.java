package io.ominicat.providers;

import java.nio.ByteBuffer;

/** RMS over interleaved signed PCM16. Every subsequent square is nonnegative. */
final class PcmEnergy {
    private static final int FIRST_BATCH = 8;
    private static final int BATCH = 64;
    private static final int MAX_EXACT_SAMPLES = 1 << 23;
    private static final double NORMALIZE_SQUARED = 0x1.0p-30;

    private PcmEnergy() { }

    static boolean active(ByteBuffer pcm, double threshold) {
        int samples = pcm.remaining() / 2;
        // Up to 2^23 samples the sum is at most 2^53 and is exact even when
        // all samples are -32768. Above that limit preserve the original rounding.
        if (samples > MAX_EXACT_SAMPLES) return largeFrame(pcm, samples, threshold);
        double hint = threshold * threshold * samples / NORMALIZE_SQUARED;
        long sum = 0;
        // A short first check catches strong onsets. Larger later blocks reduce
        // the number of comparisons for quiet frames and delayed activity.
        int batch = FIRST_BATCH;
        for (int offset = pcm.position(); offset < pcm.limit();) {
            int end = offset + Math.min(batch * 2, pcm.limit() - offset);
            batch = BATCH;
            // Read four signed samples at once. Widen each square before adding.
            while (end - offset >= Long.BYTES) {
                long packed = pcm.getLong(offset);
                sum += square((short) packed) + square((short) (packed >>> 16))
                        + square((short) (packed >>> 32)) + square((short) (packed >>> 48));
                offset += Long.BYTES;
            }
            while (offset < end) {
                sum += square(pcm.getShort(offset));
                offset += 2;
            }
            // The squared threshold only hints when to test. Keep the same
            // denominator, rounding and inclusive comparison even on a partial sum.
            if (sum > hint && rms(sum, samples) >= threshold) return true;
        }
        return rms(sum, samples) >= threshold;
    }

    private static long square(short sample) { return sample * sample; }

    private static double rms(long sum, int samples) {
        return Math.sqrt((sum * NORMALIZE_SQUARED) / samples);
    }

    private static boolean largeFrame(ByteBuffer pcm, int samples, double threshold) {
        double energy = 0;
        for (int offset = pcm.position(); offset < pcm.limit(); offset += 2) {
            double value = pcm.getShort(offset) / 32768.0;
            energy += value * value;
        }
        return Math.sqrt(energy / samples) >= threshold;
    }
}
