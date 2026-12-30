package io.ominicat.benchmarks;

import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.Pipeline;
import io.ominicat.core.PipelineSession;
import io.ominicat.core.SessionOptions;
import java.util.concurrent.Semaphore;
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

/** One complete interrupt and reset of a persistent session, including callback setup and checks. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class ResetCycleProbe {
    private static final Frame.Text INPUT = new Frame.Text("turn");
    @Param({"0", "1", "4", "64"}) public int handles;
    private final Semaphore ready = new Semaphore(0);
    private final Semaphore reset = new Semaphore(0);
    private PipelineSession session;
    private long cycles, releases, resets;
    private AsyncEmitter last;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(ResetCycleProbe.class, PipelineSession.class);
        AsyncProcessor stage = new AsyncProcessor() {
            @Override public void processAsync(Frame frame, AsyncEmitter emitter) {
                if (frame != INPUT) throw new IllegalStateException("wrong input");
                emitter.onCancel(() -> releases++);
                last = emitter;
                ready.release();
            }
            @Override public void onInterrupt() {
                resets++;
                reset.release();
            }
        };
        session = Pipeline.builder().add(stage).build().openSession(new SessionOptions(Math.max(1, handles)),
                frame -> { throw new IllegalStateException("cancelled output escaped"); });
    }

    @Benchmark public long cycle() throws InterruptedException {
        for (int i = 0; i < handles; i++) {
            if (!session.trySubmit(INPUT)) throw new IllegalStateException("unexpected rejection");
        }
        if (handles != 0 && !ready.tryAcquire(handles, 5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("registration did not complete");
        }
        session.interrupt();
        if (!reset.tryAcquire(5, TimeUnit.SECONDS) || ++cycles != resets || releases != handles * cycles
                || handles != 0 && (!last.isCancelled() || last.tryEmit(INPUT))) {
            throw new IllegalStateException("reset lost a handle or accepted stale output");
        }
        return cycles;
    }

    @TearDown(Level.Trial) public void finish() throws Exception {
        try {
            session.finish();
            session.completion().get(5, TimeUnit.SECONDS);
            var metrics = session.metrics();
            if (cycles == 0 || metrics.accepted() != handles * cycles || metrics.failed() != 0
                    || metrics.accepted() != metrics.processed() + metrics.cancelled()) {
                throw new IllegalStateException("incomplete input accounting");
            }
        } finally { session.close(); }
    }
}
