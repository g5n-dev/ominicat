package io.ominicat.benchmarks;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.PluginRegistry;
import java.nio.ByteBuffer;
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

/** Split synthetic PCM16, checking every output against independently generated mono bytes. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class ChannelSplitProbe implements FrameSink {
    @Param({"1-320", "same-320", "2-320", "6-320", "32-320", "2-16001", "6-16000", "2-64000"})
    public String scenario;

    private Processor processor;
    private Frame.Audio input;
    private ByteBuffer[] expected;
    private String[] names;
    private int outputs;

    @Setup(Level.Trial) public void open() throws Exception {
        boolean same = scenario.startsWith("same-");
        processor = new PluginRegistry().create("audio-channel-split", same ? Map.of("streamIds", "mic") : Map.of());
        DeploymentProbe.verify(ChannelSplitProbe.class, processor.getClass());
        int split = scenario.indexOf('-');
        int channels = same ? 1 : Integer.parseInt(scenario.substring(0, split));
        int samples = Integer.parseInt(scenario.substring(split + 1));
        var random = new Random(419259);
        expected = new ByteBuffer[channels];
        names = new String[channels];
        for (int i = 0; i < channels; i++) {
            byte[] data = new byte[samples * 2];
            random.nextBytes(data);
            expected[i] = ByteBuffer.wrap(data).asReadOnlyBuffer();
            names[i] = same ? "mic" : "mic/ch-" + i;
        }
        ByteBuffer pcm = ByteBuffer.allocate(samples * channels * 2);
        for (int sample = 0; sample < samples; sample++) {
            for (ByteBuffer mono : expected) pcm.putShort(mono.getShort(sample * 2));
        }
        input = new Frame.Audio(pcm.flip(), 16000, channels, "mic", 31027);
    }

    @Benchmark public int split() throws Exception {
        outputs = 0;
        processor.process(input, this);
        if (outputs != expected.length) throw new IllegalStateException("incorrect channel count");
        return outputs;
    }

    @Override public void accept(Frame frame) {
        if (!(frame instanceof Frame.Audio audio) || outputs >= expected.length
                || audio.channels() != 1 || audio.startSample() != 31027 || audio.sampleRate() != 16000
                || !names[outputs].equals(audio.streamId()) || !expected[outputs].equals(audio.data())) {
            throw new IllegalStateException("incorrect output at channel " + outputs);
        }
        outputs++;
    }

    @TearDown(Level.Trial) public void close() throws Exception { processor.close(); }
}
