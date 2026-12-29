package io.ominicat.benchmarks;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.PluginRegistry;
import java.util.Map;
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

/** Replay the same partials after every reset and check a retained final for deduplication. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class TranscriptResetProbe implements FrameSink {
    @Param({"256-0", "256-1", "10000-0", "10000-1", "10000-8", "10000-33",
            "10000-100", "10000-101", "10000-2048", "256-256", "commit"})
    public String scenario;
    private Processor gate;
    private Frame.Transcript retained;
    private Frame.Transcript[] partials, finals;
    private Frame expected;
    private int cursor;

    @Setup(Level.Trial) public void setup() throws Exception {
        boolean commit = scenario.equals("commit");
        String[] sizes = scenario.split("-");
        int capacity = commit ? 256 : Integer.parseInt(sizes[0]);
        int changes = commit ? 512 : Integer.parseInt(sizes[1]);
        gate = new PluginRegistry().create("transcript-gate",
                Map.of("maxSegments", Integer.toString(capacity), "passPartials", "true"));
        DeploymentProbe.verify(TranscriptResetProbe.class, gate.getClass());
        partials = new Frame.Transcript[changes];
        if (commit) finals = new Frame.Transcript[changes];
        else if (changes < capacity) {
            for (int i = 0; i < capacity - changes; i++) process(transcript(i, true), true);
            retained = transcript(0, true);
        }
        for (int i = 0; i < changes; i++) {
            int id = capacity + i;
            partials[i] = transcript(id, false);
            if (commit) finals[i] = transcript(id, true);
            else process(partials[i], true);
        }
    }

    private static Frame.Transcript transcript(int id, boolean committed) {
        return new Frame.Transcript(committed ? "final" : "partial", "speaker", id, id + 1,
                committed, -1, "segment-" + id, committed ? 1 : 0, "user");
    }

    @Benchmark public void exercise() throws Exception {
        if (finals != null) {
            // Twice as many keys as slots. Reuse an ID only after FIFO eviction.
            process(partials[cursor], true);
            process(finals[cursor], true);
            process(finals[cursor], false);
            if (++cursor == finals.length) cursor = 0;
        } else {
            gate.onInterrupt();
            for (Frame.Transcript partial : partials) process(partial, true);
            if (retained != null) process(retained, false);
        }
    }

    private void process(Frame.Transcript frame, boolean emit) throws Exception {
        expected = emit ? frame : null;
        gate.process(frame, this);
        if (expected != null) throw new IllegalStateException("missing output");
    }

    @Override public void accept(Frame output) {
        if (expected == null || output != expected) throw new IllegalStateException("unexpected output");
        expected = null;
    }

    @TearDown(Level.Trial) public void close() throws Exception { gate.close(); }
}
