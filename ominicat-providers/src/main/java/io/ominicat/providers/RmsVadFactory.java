package io.ominicat.providers;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.ProcessorFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;

/** Deterministic energy detector; intentionally not a neural voice activity detector. */
public final class RmsVadFactory implements ProcessorFactory {
    @Override public String type() { return "rms-vad"; }
    @Override public Processor create(Map<String, String> options) {
        Options.allowed(options, "threshold", "silenceMillis");
        double threshold = Double.parseDouble(options.getOrDefault("threshold", "0.02"));
        if (!Double.isFinite(threshold) || threshold <= 0 || threshold > 1) {
            throw new IllegalArgumentException("threshold must be in (0,1]");
        }
        int silenceMillis = Options.integer(options, "silenceMillis", 300, 1, 60_000);
        return new Detector(threshold, silenceMillis);
    }

    private static final class Detector implements Processor {
        private final double threshold;
        private final int silenceMillis;
        private boolean speaking;
        private long silentSamples;
        private int silenceRate;
        private double previousMillis;
        private double carryError;

        Detector(double threshold, int silenceMillis) {
            this.threshold = threshold;
            this.silenceMillis = silenceMillis;
        }

        @Override public void process(Frame frame, FrameSink next) throws Exception {
            if (frame instanceof Frame.Audio audio) {
                ByteBuffer pcm = audio.data().order(ByteOrder.LITTLE_ENDIAN);
                int samples = pcm.remaining() / 2;
                double energy = 0;
                while (pcm.hasRemaining()) {
                    double value = pcm.getShort() / 32768.0;
                    energy += value * value;
                }
                boolean active = Math.sqrt(energy / samples) >= threshold;
                if (active) {
                    clearSilence();
                    if (!speaking) {
                        speaking = true;
                        next.accept(new Frame.Control(Frame.Signal.SPEECH_STARTED));
                    }
                } else if (speaking && reachedSilenceLimit(samples / audio.channels(), audio.sampleRate())) {
                    reset();
                    next.accept(new Frame.Control(Frame.Signal.SPEECH_STOPPED));
                }
            } else if (frame instanceof Frame.Control control
                    && (control.signal() == Frame.Signal.INTERRUPT || control.signal() == Frame.Signal.END)) {
                boolean stop = speaking && control.signal() == Frame.Signal.END;
                reset();
                if (stop) next.accept(new Frame.Control(Frame.Signal.SPEECH_STOPPED));
            }
            next.accept(frame);
        }

        private boolean reachedSilenceLimit(int samples, int rate) {
            // Sum per-channel samples exactly within each rate. A format change
            // carries the preceding duration, including fractional milliseconds.
            if (silenceRate != rate) {
                if (silenceRate != 0) {
                    // Compensate rounding across repeated rate switches.
                    double increment = silentSamples * 1000.0 / silenceRate - carryError;
                    double total = previousMillis + increment;
                    carryError = (total - previousMillis) - increment;
                    previousMillis = total;
                }
                silentSamples = 0;
                silenceRate = rate;
            }
            silentSamples += samples;
            return previousMillis + (silentSamples * 1000.0 / rate - carryError) >= silenceMillis;
        }

        private void clearSilence() {
            silentSamples = 0;
            silenceRate = 0;
            previousMillis = 0;
            carryError = 0;
        }

        private void reset() { speaking = false; clearSilence(); }
        @Override public void onInterrupt() { reset(); }
    }
}
