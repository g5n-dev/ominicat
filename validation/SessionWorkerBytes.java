import com.sun.management.ThreadMXBean;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Pipeline;
import io.ominicat.core.PipelineSession;
import io.ominicat.core.Processor;
import io.ominicat.core.SessionOptions;
import java.lang.management.ManagementFactory;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Allocation on the session owner from factory return to the final stage close. */
public final class SessionWorkerBytes implements FrameSink {
    private static final ThreadMXBean BEAN = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private static final SessionOptions OPTIONS = new SessionOptions(16);
    private static final Frame[] INPUTS = new Frame[16];

    private int entered;
    private int emitted;
    private int closed;
    private Thread worker;
    private long before;
    private long after;

    private final class Stage implements Processor {
        private final int index;
        Stage(int index) { this.index = index; }

        @Override public void process(Frame frame, FrameSink next) throws Exception {
            if (entered++ != index || frame != INPUTS[emitted]) throw new AssertionError("stage order");
            next.accept(frame);
        }

        @Override public void close() {
            if (index != 3 - closed++ || Thread.currentThread() != worker) throw new AssertionError("close");
            if (index == 0) after = BEAN.getCurrentThreadAllocatedBytes();
        }
    }

    @Override public void accept(Frame output) {
        if (entered != 4 || output != INPUTS[emitted++] || Thread.currentThread() != worker) {
            throw new AssertionError("output");
        }
        entered = 0;
    }

    private long run(int count) throws Exception {
        var gate = new CountDownLatch(1);
        var builder = Pipeline.builder();
        for (int i = 0; i < 4; i++) builder.add(new Stage(i));
        Pipeline chain = builder.build();
        try (var session = PipelineSession.openOnWorker(() -> {
            try {
                if (!gate.await(10, TimeUnit.SECONDS)) throw new AssertionError("input gate");
            } catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
            worker = Thread.currentThread();
            before = BEAN.getCurrentThreadAllocatedBytes();
            return chain;
        }, OPTIONS, this)) {
            // No admission races, caller work or waiting on an empty queue in the measured interval.
            for (int i = 0; i < count; i++) {
                if (!session.trySubmit(INPUTS[i])) throw new AssertionError("admission");
            }
            session.finish();
            gate.countDown();
            session.completion().get(10, TimeUnit.SECONDS);
            var metrics = session.metrics();
            if (worker == Thread.currentThread() || emitted != count || closed != 4 || entered != 0
                    || metrics.accepted() != count || metrics.processed() != count || metrics.cancelled() != 0
                    || metrics.failed() != 0 || metrics.rejected() != 0 || metrics.queueDepth() != 0) {
                throw new AssertionError("incomplete session");
            }
        } finally { gate.countDown(); }
        worker.join(10000);
        if (worker.isAlive() || before < 0 || after < before) throw new AssertionError("owner accounting");
        return after - before;
    }

    private static long group(int frames, int sessions) throws Exception {
        long bytes = 0;
        for (int i = 0; i < sessions; i++) bytes += new SessionWorkerBytes().run(frames);
        return bytes;
    }

    public static void main(String[] args) throws Exception {
        if (BEAN == null || !BEAN.isThreadAllocatedMemorySupported() || !BEAN.isThreadAllocatedMemoryEnabled()) {
            throw new AssertionError("thread allocation counters required");
        }
        for (int i = 0; i < INPUTS.length; i++) INPUTS[i] = new Frame.Text("item" + i);
        for (int frames : new int[] {0, 1, 16}) {
            group(frames, 300);
            for (int i = 0; i < 5; i++) {
                System.out.printf(java.util.Locale.ROOT, "{\"frames\":%d,\"sessions\":100,\"bytes\":%d}%n", frames, group(frames, 100));
            }
        }
    }
}
