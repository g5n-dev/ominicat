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

/** One checked round trip of a burst through a persistent, bounded session. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class SessionQueueProbe {
    @Param({"input-1", "input-512", "worker-1", "worker-16", "worker-512", "worker-1024",
            "callback-1", "callback-512", "mixed-512",
            "checked-worker-1", "checked-worker-16", "checked-worker-512",
            "checked-callback-1", "checked-callback-512"})
    public String scenario;

    private final Frame start = new Frame.Text("start");
    private final Semaphore ready = new Semaphore(0);
    private final Semaphore delivered = new Semaphore(0);
    private Frame[] frames;
    private boolean input, worker, mixed, checked;
    private PipelineSession session;
    private AsyncEmitter callback;
    private int index;
    private long bursts;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(SessionQueueProbe.class, PipelineSession.class);
        checked = scenario.startsWith("checked-");
        String path = checked ? scenario.substring("checked-".length()) : scenario;
        frames = new Frame[Integer.parseInt(path.split("-")[1])];
        for (int i = 0; i < frames.length; i++) frames[i] = new Frame.Text("frame-" + i);
        input = scenario.startsWith("input-");
        worker = path.startsWith("worker-");
        mixed = scenario.startsWith("mixed-");
        var builder = Pipeline.builder();
        if (input) {
            builder.add((frame, next) -> next.accept(frame));
        } else {
            // External inputs in the mixed case terminate here. Every
            // continuation must bypass both stages and reach the final sink.
            builder.add((frame, next) -> {
                if (frame == start) next.accept(frame);
                else check(frame, true);
            });
            builder.add((AsyncProcessor) (frame, emitter) -> {
                if (frame != start) throw new IllegalStateException("unexpected async invocation");
                if (worker) send(emitter);
                else {
                    callback = emitter;
                    ready.release();
                }
            });
        }
        session = builder.build().openSession(new SessionOptions(frames.length), frame -> check(frame, input));
    }

    private void check(Frame frame, boolean external) {
        if (frames[index] != frame || external != (input || (mixed && (index & 1) == 0))) {
            throw new IllegalStateException("wrong frame, order or stage");
        }
        if (++index == frames.length) {
            index = 0;
            delivered.release();
        }
    }

    private void submit(Frame frame) {
        if (!session.trySubmit(frame)) throw new IllegalStateException("unexpected input rejection");
    }

    private void send(AsyncEmitter emitter) {
        for (int i = 0; i < frames.length; i++) {
            // A streaming producer may check cancellation before every frame.
            if (checked && emitter.isCancelled()) throw new IllegalStateException("premature cancellation");
            if (mixed && (i & 1) == 0) submit(frames[i]);
            else if (!emitter.tryEmit(frames[i])) throw new IllegalStateException("rejected continuation");
        }
        emitter.complete();
    }

    @Benchmark public long burst() throws InterruptedException {
        if (input) {
            for (Frame frame : frames) submit(frame);
        } else {
            submit(start);
            if (!worker) {
                if (!ready.tryAcquire(5, TimeUnit.SECONDS)) throw new IllegalStateException("no callback");
                send(callback);
                callback = null;
            }
        }
        if (!delivered.tryAcquire(5, TimeUnit.SECONDS)) throw new IllegalStateException("incomplete burst");
        return ++bursts;
    }

    @TearDown(Level.Trial) public void close() throws Exception {
        try {
            session.finish();
            session.completion().get(5, TimeUnit.SECONDS);
            var metrics = session.metrics();
            long accepted = bursts * (frames.length + (input ? 0 : 1));
            if (bursts == 0 || metrics.accepted() != accepted || metrics.processed() != accepted
                    || metrics.rejected() != 0 || metrics.cancelled() != 0 || metrics.failed() != 0
                    || metrics.queueDepth() != 0 || callback != null || index != 0
                    || ready.availablePermits() != 0 || delivered.availablePermits() != 0) {
                throw new IllegalStateException("unfinished session " + metrics);
            }
        } finally {
            session.close();
        }
    }
}
