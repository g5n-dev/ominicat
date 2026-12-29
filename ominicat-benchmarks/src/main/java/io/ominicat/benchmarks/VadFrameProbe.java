package io.ominicat.benchmarks;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.PluginRegistry;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;

/** Prebuilt, synthetic mono PCM16. Check a fresh onset decision, order and audio identity. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class VadFrameProbe implements FrameSink {
    @Param({"quiet-640", "active-640", "tail-640", "quiet-3840", "active-3840", "tail-3840",
            "quiet-32000", "active-32000", "tail-32000", "near-32000"})
    public String scenario;

    private Processor processor;
    private Frame.Audio audio;
    private boolean active;
    private int outputs;

    @Setup(Level.Trial) public void open() throws Exception {
        processor = new PluginRegistry().create("rms-vad", Map.of());
        DeploymentProbe.verify(VadFrameProbe.class, processor.getClass());
        int bytes = Integer.parseInt(scenario.substring(scenario.indexOf('-') + 1));
        ByteBuffer pcm = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN);
        var random = new Random(912357);
        double energy = 0;
        while (pcm.hasRemaining()) {
            boolean loud = scenario.startsWith("active") || scenario.startsWith("tail") && pcm.remaining() <= bytes / 10;
            int magnitude = scenario.startsWith("near") ? 656 : loud ? 4096 + random.nextInt(16384) : random.nextInt(64);
            short value = (short) (random.nextBoolean() ? magnitude : -magnitude);
            pcm.putShort(value);
            double normalized = value / 32768.0;
            energy += normalized * normalized;
        }
        active = Math.sqrt(energy / (bytes / 2)) >= 0.02;
        if (active == scenario.startsWith("quiet")) throw new IllegalStateException("fixture energy mismatch");
        audio = new Frame.Audio(pcm.flip(), 16000, 1);
    }

    @Benchmark public int detect() throws Exception {
        outputs = 0;
        processor.onInterrupt();
        processor.process(audio, this);
        if (outputs != (active ? 2 : 1)) throw new IllegalStateException("incorrect activity");
        return outputs;
    }

    @Override public void accept(Frame frame) {
        if (active && outputs == 0) {
            if (!(frame instanceof Frame.Control c) || c.signal() != Frame.Signal.SPEECH_STARTED) {
                throw new IllegalStateException("missing onset");
            }
        } else if (frame != audio) throw new IllegalStateException("unexpected frame");
        outputs++;
    }

    @TearDown(Level.Trial) public void close() throws Exception { processor.close(); }
}
