package io.ominicat.benchmarks;

import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.Pipeline;
import io.ominicat.core.PipelineSession;
import io.ominicat.core.SessionOptions;
import java.util.Random;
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

/** Register a full batch and complete on the calling thread in a predetermined order. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class HandleRetirementProbe {
    @Param({"random-1", "random-64", "random-512", "reverse-512", "fifo-2", "fifo-3", "fifo-256", "fifo-8192",
            "fifo-8193", "fifo-8194", "fifo-65536", "random-65536", "reverse-65536"}) public String scenario;
    private final Semaphore ready = new Semaphore(0);
    private PipelineSession session;
    private Frame.Text[] inputs;
    private AsyncEmitter[] callbacks;
    private int[] order;
    private int cursor;
    private long batches;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(HandleRetirementProbe.class, PipelineSession.class);
        int count = Integer.parseInt(scenario.substring(scenario.indexOf('-') + 1));
        inputs = new Frame.Text[count];
        callbacks = new AsyncEmitter[count];
        order = new int[count];
        boolean fifo = scenario.startsWith("fifo-");
        for (int i = 0; i < count; i++) {
            inputs[i] = new Frame.Text("operation-" + i);
            order[i] = fifo ? i : count - 1 - i;
        }
        if (scenario.startsWith("random")) {
            var random = new Random(426513);
            for (int i = count - 1; i > 0; i--) {
                int other = random.nextInt(i + 1);
                int old = order[other];
                order[other] = order[i];
                order[i] = old;
            }
        }
        AsyncProcessor stage = (frame, emitter) -> {
            if (frame != inputs[cursor]) throw new IllegalStateException("unexpected input order");
            emitter.onCancel(() -> { throw new IllegalStateException("completed operation cancelled"); });
            callbacks[cursor] = emitter;
            if (++cursor == count) cursor = 0;
            ready.release();
        };
        session = Pipeline.builder().add(stage).build().openSession(new SessionOptions(count),
                frame -> { throw new IllegalStateException("retired output escaped"); });
    }

    @Benchmark public long retire() throws InterruptedException {
        for (Frame frame : inputs) {
            if (!session.trySubmit(frame)) throw new IllegalStateException("capacity was not recovered");
        }
        if (!ready.tryAcquire(inputs.length, 5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("incomplete registration");
        }
        for (int i : order) callbacks[i].complete();
        if (callbacks[0].isCancelled() || callbacks[0].tryEmit(inputs[0])) {
            throw new IllegalStateException("incorrect callback retirement");
        }
        return ++batches;
    }

    @TearDown(Level.Trial) public void finish() throws Exception {
        try {
            session.finish();
            session.completion().get(5, TimeUnit.SECONDS);
            var m = session.metrics();
            if (batches == 0 || m.accepted() != batches * inputs.length || m.accepted() != m.processed()
                    || m.rejected() != batches || m.cancelled() != 0 || m.failed() != 0) {
                throw new IllegalStateException("incorrect terminal accounting");
            }
        } finally { session.close(); }
    }
}
