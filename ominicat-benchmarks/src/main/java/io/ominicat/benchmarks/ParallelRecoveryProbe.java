package io.ominicat.benchmarks;

import io.ominicat.core.FallbackProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.ParallelProcessor;
import io.ominicat.core.Processor;
import java.net.SocketTimeoutException;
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

/** One secondary response and the next successful primary, or just the successful call. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class ParallelRecoveryProbe implements FrameSink {
    private static final Frame FAIL = new Frame.Text("failed");
    private static final Frame REQUEST = new Frame.Text("request");
    private static final Frame SECONDARY = new Frame.Text("secondary");
    @Param({"success-1", "success-4", "recover-1", "recover-4", "recover-16"})
    public String scenario;
    @Param({"original", "reset"}) public String mode;
    private FallbackProcessor pipeline;
    private boolean fail;
    private Frame[] ordered;
    private long[] resets;
    private long expected, failures;
    private int received;
    private long injected;

    @Setup(Level.Trial) public void setup() throws Exception {
        DeploymentProbe.verify(ParallelRecoveryProbe.class, ParallelProcessor.class);
        fail = scenario.startsWith("recover-");
        int size = Integer.parseInt(scenario.substring(scenario.indexOf('-') + 1));
        ordered = new Frame[size];
        resets = new long[size];
        var branches = new ArrayList<ParallelProcessor.Branch>();
        for (int i = 0; i < size; i++) {
            int at = i;
            String name = "branch" + i;
            ordered[i] = new Frame.Text(name);
            branches.add(new ParallelProcessor.Branch(name, new Processor() {
                @Override public void process(Frame input, FrameSink next) throws Exception {
                    if (input == FAIL && at == 0) {
                        injected++;
                        throw new SocketTimeoutException("simulated provider timeout");
                    }
                    next.accept(ordered[at]);
                }
                @Override public void onInterrupt() { resets[at]++; }
            }));
        }
        pipeline = new FallbackProcessor(new ParallelProcessor(branches, Duration.ofSeconds(5), 1),
                (input, next) -> {
                    if (input != FAIL) throw new AssertionError("unexpected failure");
                    next.accept(SECONDARY);
                });
        call();
    }

    @Benchmark public int call() throws Exception {
        if (fail) {
            received = -1;
            pipeline.process(FAIL, this);
            if (received != 0 || injected != ++failures) throw new IllegalStateException("missing failover");
            if (mode.equals("reset")) expected++;
        }
        received = 0;
        pipeline.process(REQUEST, this);
        if (received != ordered.length) throw new IllegalStateException("incomplete join");
        for (long count : resets) {
            if (count != expected) throw new IllegalStateException("incorrect recovery count");
        }
        return received;
    }

    @Override public void accept(Frame frame) {
        if (received < 0 ? frame != SECONDARY : frame != ordered[received]) {
            throw new IllegalStateException("partial response or wrong join order");
        }
        received++;
    }

    @TearDown(Level.Trial) public void close() throws Exception { pipeline.close(); }
}
