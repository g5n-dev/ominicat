package io.ominicat.providers;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import io.ominicat.core.Processor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class VadSilenceResetTest {
    private static final Frame.Control START = new Frame.Control(Frame.Signal.SPEECH_STARTED);
    private static final Frame.Control STOP = new Frame.Control(Frame.Signal.SPEECH_STOPPED);
    private static final Frame.Control END = new Frame.Control(Frame.Signal.END);
    private static final Frame.Control INTERRUPT = new Frame.Control(Frame.Signal.INTERRUPT);

    @ParameterizedTest
    @CsvSource({"48000,320,9,60,1", "44100,147,30,100,2", "24000,64,15,40,4", "11025,49,9,40,1"})
    void exactSampleThresholdIsIndependentOfFrameSplits(int rate, int samples, int n,
                                                         int limit, int channels) throws Exception {
        try (var vad = stage(limit)) {
            var active = pcm(rate, channels, samples, true);
            var quiet = pcm(rate, channels, samples, false);
            List<Frame> out = new ArrayList<>();
            assertEquals((long) limit * rate, (long) samples * n * 1000);
            vad.process(active, out::add);
            assertEquals(List.of(START, active), out);
            for (int i = 1; i <= n; i++) {
                out.clear();
                vad.process(quiet, out::add);
                assertEquals(i == n ? List.of(STOP, quiet) : List.of(quiet), out, "frame " + i);
            }
            out.clear();
            vad.process(END, out::add);
            assertEquals(List.of(END), out);
        }
    }

    @Test void directInterruptClearsActivityAndPartialSilenceBeforeTheNextTurn() throws Exception {
        try (var vad = stage(50)) {
            var active = pcm(16000, 2, 320, true);
            var quiet = pcm(16000, 2, 480, false);
            List<Frame> out = new ArrayList<>();
            for (Frame frame : List.of(active, quiet, INTERRUPT, quiet, active, quiet, active, quiet, END)) {
                vad.process(frame, out::add);
            }
            assertEquals(List.of(START, active, quiet, INTERRUPT, quiet, START, active, quiet, active, quiet, STOP, END), out);
        }
    }

    @Test void failedStopDeliveryDoesNotKeepTheCompletedTurnSpeaking() throws Exception {
        try (var vad = stage(20)) {
            var active = pcm(16000, 1, 320, true);
            var error = new IOException("stop rejected");
            vad.process(active, ignored -> {});
            assertSame(error, assertThrows(IOException.class, () -> vad.process(END, frame -> {
                assertEquals(STOP, frame);
                throw error;
            })));
            List<Frame> out = new ArrayList<>();
            vad.process(END, out::add);
            vad.process(active, out::add);
            assertEquals(List.of(END, START, active), out);
        }
    }

    @Test void rateChangesRetainFractionsAndInterruptionClearsThem() throws Exception {
        try (var vad = stage(20)) {
            var active = pcm(48000, 2, 32, true);
            var first = pcm(8000, 1, 81, false);   // 10.125 ms
            var almost = pcm(16000, 2, 157, false);
            var last = pcm(16000, 2, 1, false);
            for (int i = 0; i < 2; i++) {
                List<Frame> out = new ArrayList<>();
                vad.process(active, out::add);
                vad.process(first, out::add);
                vad.process(almost, out::add);
                assertEquals(List.of(START, active, first, almost), out);
                if (i == 1) {
                    vad.process(last, out::add);
                    assertEquals(List.of(START, active, first, almost, STOP, last), out);
                }
                vad.onInterrupt();
            }
        }
    }

    @Test void alternatingRatesHonorTheSamePhysicalSilence() throws Exception {
        try (var vad = stage(60)) {
            List<Frame> out = new ArrayList<>();
            vad.process(pcm(16000, 1, 160, true), out::add);
            for (int i = 1; i <= 9; i++) {
                int rate = (i & 1) == 0 ? 24000 : 48000;
                var quiet = pcm(rate, 1, rate / 150, false);
                out.clear();
                vad.process(quiet, out::add);
                assertEquals(i == 9 ? List.of(STOP, quiet) : List.of(quiet), out);
            }
        }
    }

    private static Processor stage(int millis) {
        return new RmsVadFactory().create(Map.of("silenceMillis", String.valueOf(millis)));
    }

    private static Frame.Audio pcm(int rate, int channels, int samples, boolean active) {
        var buffer = ByteBuffer.allocate(samples * channels * 2).order(ByteOrder.LITTLE_ENDIAN);
        if (active) while (buffer.hasRemaining()) buffer.putShort((short) -16000);
        buffer.rewind();
        return new Frame.Audio(buffer, rate, channels);
    }
}
