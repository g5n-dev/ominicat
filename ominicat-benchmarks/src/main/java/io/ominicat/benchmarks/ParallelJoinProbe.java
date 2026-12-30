package io.ominicat.benchmarks;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.ParallelProcessor;
import java.time.Duration;
import java.util.ArrayList;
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

/** Private outputs, one outstanding request and exact identity checks on every ordered join. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class ParallelJoinProbe implements FrameSink {
    private static final Frame REQUEST = new Frame.Text("request");
    @Param({"1-0", "1-1", "4-1", "8-4", "4-256", "2-4096", "1-1-wide", "4-11-wide", "2-3001-wide"})
    public String scenario;
    private ParallelProcessor parallel;
    private Frame[] ordered;
    private int consumed;

    @Setup(Level.Trial) public void setup() throws Exception {
        DeploymentProbe.verify(ParallelJoinProbe.class, ParallelProcessor.class);
        String[] limits = scenario.split("-");
        int workers = Integer.parseInt(limits[0]);
        int perBranch = Integer.parseInt(limits[1]);
        ordered = new Frame[workers * perBranch];
        for (int i = 0; i < ordered.length; i++) ordered[i] = new Frame.Text("output-" + i);
        var branches = new ArrayList<ParallelProcessor.Branch>();
        for (int i = 0; i < workers; i++) {
            int start = i * perBranch;
            branches.add(new ParallelProcessor.Branch("branch-" + i, (frame, next) -> {
                if (frame != REQUEST) throw new IllegalStateException("wrong request");
                for (int j = start; j < start + perBranch; j++) next.accept(ordered[j]);
            }));
        }
        int limit = limits.length == 3 ? 1_000_000 : Math.max(1, perBranch);
        parallel = new ParallelProcessor(branches, Duration.ofSeconds(5), limit);
    }

    @Benchmark public int join() throws Exception {
        consumed = 0;
        parallel.process(REQUEST, this);
        if (consumed != ordered.length) throw new IllegalStateException("missing output");
        return consumed;
    }

    @Override public void accept(Frame frame) {
        if (consumed >= ordered.length || ordered[consumed++] != frame) {
            throw new IllegalStateException("wrong join order");
        }
    }

    @TearDown(Level.Trial) public void close() throws Exception { parallel.close(); }
}
