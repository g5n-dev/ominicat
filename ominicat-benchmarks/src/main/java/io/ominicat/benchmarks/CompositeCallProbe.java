package io.ominicat.benchmarks;

import io.ominicat.core.EnvelopeProcessor;
import io.ominicat.core.FallbackProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameEnvelope;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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

/** Isolate synchronous child calls, including the boundary between timeout and fallback. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class CompositeCallProbe {
    @Param({"single", "multi", "silent", "captured", "timeout", "new-timeout", "envelope", "raw"})
    public String scenario;

    private final Frame payload = new Frame.Text("input");
    private final Frame recovery = new Frame.Text("recovered");
    private final TimeoutException deadline = new TimeoutException();
    private final FrameSink output = this::deliver;
    private Frame input, expected;
    private int total, delivered;
    private Processor boundary;
    private FrameSink captured;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(CompositeCallProbe.class, FallbackProcessor.class);
        Processor backup = (frame, sink) -> sink.accept(recovery);
        Processor echo = (frame, sink) -> sink.accept(frame);
        input = expected = payload;
        total = 1;
        switch (scenario) {
            case "single" -> boundary = new FallbackProcessor(echo, backup);
            case "multi" -> {
                total = 8;
                boundary = new FallbackProcessor((frame, sink) -> {
                    for (int i = 0; i < 8; i++) sink.accept(frame);
                }, backup);
            }
            case "silent" -> {
                total = 0;
                boundary = new FallbackProcessor((frame, sink) -> { }, backup);
            }
            case "captured" -> boundary = new FallbackProcessor((frame, sink) -> {
                captured = sink;
                sink.accept(frame);
            }, backup);
            case "timeout", "new-timeout" -> {
                expected = recovery;
                boolean fresh = scenario.equals("new-timeout");
                boundary = new FallbackProcessor((frame, sink) -> {
                    throw fresh ? new TimeoutException() : deadline;
                }, backup);
            }
            case "envelope", "raw" -> {
                if (scenario.equals("envelope")) {
                    var envelope = new FrameEnvelope(payload, "in", "s", "t", "c", "", 10, 15);
                    input = envelope;
                    expected = envelope.derive(payload, "out", 18);
                }
                boundary = new EnvelopeProcessor(echo, () -> "out", () -> 18);
            }
            default -> throw new IllegalArgumentException(scenario);
        }
        invoke();
    }

    private void deliver(Frame frame) {
        if (frame != expected && !(expected instanceof FrameEnvelope && expected.equals(frame))) {
            throw new IllegalStateException("unexpected output");
        }
        delivered++;
    }

    @Benchmark public int invoke() throws Exception {
        delivered = 0;
        boundary.process(input, output);
        if (delivered != total) throw new IllegalStateException("lost or replayed output");
        return delivered;
    }

    @TearDown(Level.Trial) public void close() throws Exception {
        try {
            if ("captured".equals(scenario)) {
                try { captured.accept(input); }
                catch (IllegalStateException retired) { return; }
                throw new IllegalStateException("retained sink stayed active");
            }
        } finally { boundary.close(); }
    }
}
