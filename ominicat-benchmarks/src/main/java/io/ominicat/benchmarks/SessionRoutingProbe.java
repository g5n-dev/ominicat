package io.ominicat.benchmarks;

import io.ominicat.core.Frame;
import io.ominicat.core.Pipeline;
import io.ominicat.core.PipelineSession;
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

/** Earlier operation oracles on a single server-first class path, including provider-thread handoffs. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class SessionRoutingProbe {
    @Param({"raw-direct-4", "raw-session-1", "raw-session-4", "raw-session-16", "envelope-session-4",
            "raw-async-4", "envelope-async-4", "audio-direct-4", "image-direct-4"})
    public String scenario;
    private DirectStateProbe.Harness pipeline;
    private AsyncContinuationProbe.Harness callback;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(SessionRoutingProbe.class, Pipeline.class);
        DeploymentProbe.verify(DirectStateProbe.Harness.class, PipelineSession.class);
        DeploymentProbe.verify(AsyncContinuationProbe.Harness.class, Frame.class);
        long timeout = TimeUnit.SECONDS.toNanos(10);
        if (scenario.endsWith("-async-4")) {
            callback = new AsyncContinuationProbe.Harness(scenario.startsWith("envelope-"), timeout);
        } else {
            pipeline = new DirectStateProbe.Harness(scenario, DirectStateProbe.Fault.NONE, timeout);
        }
        try {
            invoke();
            drained();
        } catch (Throwable failure) {
            try { release(); } catch (Throwable cleanup) {
                if (failure != cleanup) failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    @Benchmark public Frame invoke() throws Exception {
        return callback == null ? pipeline.invoke() : callback.invoke();
    }

    private void drained() throws Exception {
        if (callback == null) pipeline.assertDrained();
        else callback.assertDrained();
    }

    private void release() throws Exception {
        if (callback == null) pipeline.close();
        else callback.close();
    }

    @TearDown(Level.Trial) public void close() throws Exception {
        try { drained(); }
        finally { release(); }
    }
}
