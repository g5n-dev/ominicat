package io.ominicat.benchmarks;

import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.spi.PluginRegistry;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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

/** Exercise the discovered speech queue with passthrough frames and no HTTP calls. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class QueueAlarmProbe {
    @Param({"live-1", "live-16", "live-256", "live-1024", "held-1", "held-16", "held-256", "held-1024",
            "disabled-256"})
    public String scenario;

    private AsyncProcessor stage;
    private Frame[] inputs;
    private boolean held;

    @Setup(Level.Trial) public void open() throws Exception {
        var args = scenario.split("-");
        held = !args[0].equals("live");
        int size = Integer.parseInt(args[1]);
        inputs = new Frame[size + (held ? 1 : 0)];
        for (int i = 0; i < inputs.length; i++) inputs[i] = new Frame.Transcript("ready", "user", i, i + 1, true, 1);
        stage = (AsyncProcessor) new PluginRegistry().create("openai-speech", Map.of(
                "model", "synthetic", "apiKeyEnv", "", "baseUrl", "http://127.0.0.1",
                "providerQueueCapacity", "1024", "providerQueueTimeoutMillis", args[0].equals("disabled") ? "0" : "5000"));
        DeploymentProbe.verify(QueueAlarmProbe.class, stage.getClass());
    }

    @Benchmark public int submit() throws Exception {
        var batch = new Batch();
        try {
            for (int i = 0; i < inputs.length; i++) {
                stage.processAsync(inputs[i], batch.new Call(i));
                if (i == 0 && held && !batch.entered.await(3, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("missing initial output");
                }
            }
        } finally {
            if (held) batch.release.countDown();
        }
        if (!batch.finished.await(6, TimeUnit.SECONDS)) throw new IllegalStateException("incomplete callbacks");
        if (batch.failure.get() != null || batch.next != inputs.length) {
            throw new IllegalStateException("wrong callback sequence", batch.failure.get());
        }
        return batch.next;
    }

    private final class Batch {
        private final CountDownLatch entered = held ? new CountDownLatch(1) : null;
        private final CountDownLatch release = held ? new CountDownLatch(1) : null;
        private final CountDownLatch finished = new CountDownLatch(inputs.length);
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        // Only the serial provider worker advances the count.
        private int next;

        private final class Call implements AsyncEmitter {
            private final int id;
            private AutoCloseable cancellation;
            private boolean emitted;

            Call(int id) { this.id = id; }

            @Override public boolean tryEmit(Frame frame) {
                if (frame != inputs[id] || id != next || emitted || cancellation == null) {
                    throw new IllegalStateException("wrong frame or order");
                }
                if (held && id == 0) {
                    entered.countDown();
                    try {
                        if (!release.await(4, TimeUnit.SECONDS)) throw new IllegalStateException("missing release");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                }
                emitted = true;
                return true;
            }

            @Override public void complete() {
                if (!emitted || id != next) throw new IllegalStateException("wrong completion");
                cancellation = null;
                next++;
                finished.countDown();
            }

            @Override public void fail(Throwable problem) {
                failure.compareAndSet(null, problem);
                finished.countDown();
            }

            @Override public boolean isCancelled() { return false; }

            @Override public void onCancel(AutoCloseable action) {
                if (cancellation != null) throw new IllegalStateException("duplicate registration");
                cancellation = action;
            }
        }
    }

    @TearDown(Level.Trial) public void close() throws Exception { stage.close(); }
}
