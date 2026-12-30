import com.sun.management.ThreadMXBean;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Pipeline;
import io.ominicat.core.Processor;
import io.ominicat.core.SessionOptions;
import java.lang.management.ManagementFactory;
import java.util.concurrent.TimeUnit;

/** One synchronous fan-out inside an actual session. No producer or acknowledgement inside timing. */
public final class SessionBurst {
    private static final int COUNT = 524288;
    private static final int WARMUP = 6;
    private static final int SAMPLES = 5;
    private static final ThreadMXBean BEAN = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private static final Frame START = new Frame.Text("start");
    private static final Frame[] INPUTS = new Frame[256];

    private final int depth;
    private final long[][] measurements = new long[SAMPLES][3];
    private int position;
    private int emitted;
    private int closed;
    private Thread worker;

    private SessionBurst(int depth) { this.depth = depth; }

    private final class Stage implements Processor {
        private final int index;
        private Stage(int index) { this.index = index; }

        @Override public void process(Frame frame, FrameSink next) throws Exception {
            if (position++ != index) throw new AssertionError("stage order");
            next.accept(frame);
        }

        @Override public void close() {
            if (index != depth - 1 - closed++ || worker != Thread.currentThread()) throw new AssertionError("close");
        }
    }

    private void fanOut(Frame input, FrameSink next) throws Exception {
        if (worker != null || input != START) throw new AssertionError("trigger");
        worker = Thread.currentThread();
        for (int n = -WARMUP; n < SAMPLES; n++) {
            emitted = 0;
            long memory = BEAN.getCurrentThreadAllocatedBytes();
            long cpu = BEAN.getCurrentThreadCpuTime();
            long start = System.nanoTime();
            for (int i = 0; i < COUNT; i++) next.accept(INPUTS[i & 255]);
            long elapsed = System.nanoTime() - start;
            cpu = BEAN.getCurrentThreadCpuTime() - cpu;
            memory = BEAN.getCurrentThreadAllocatedBytes() - memory;
            if (position != 0 || emitted != COUNT || elapsed <= 0 || cpu <= 0 || memory < 0) {
                throw new AssertionError("incomplete burst");
            }
            if (n >= 0) {
                measurements[n][0] = elapsed;
                measurements[n][1] = cpu;
                measurements[n][2] = memory;
            }
        }
    }

    private void output(Frame frame) {
        if (position != depth || worker != Thread.currentThread() || frame != INPUTS[emitted++ & 255]) {
            throw new AssertionError("output");
        }
        position = 0;
    }

    private void run() throws Exception {
        var builder = Pipeline.builder().add(this::fanOut);
        for (int i = 0; i < depth; i++) builder.add(new Stage(i));
        try (var session = builder.build().openSession(new SessionOptions(1), this::output)) {
            if (!session.trySubmit(START)) throw new AssertionError("admission");
            session.finish();
            session.completion().get(60, TimeUnit.SECONDS);
            var metrics = session.metrics();
            if (worker == Thread.currentThread() || closed != depth || metrics.accepted() != 1
                    || metrics.processed() != 1 || metrics.rejected() != 0 || metrics.failed() != 0
                    || metrics.cancelled() != 0 || metrics.queueDepth() != 0) throw new AssertionError("unfinished");
        }
        worker.join(10000);
        if (worker.isAlive()) throw new AssertionError("worker exit");
        for (var row : measurements) {
            System.out.printf("{\"depth\":%d,\"count\":%d,\"elapsed\":%d,\"cpu\":%d,\"bytes\":%d}%n",
                    depth, COUNT, row[0], row[1], row[2]);
        }
    }

    public static void main(String[] args) throws Exception {
        if (BEAN == null || !BEAN.isThreadAllocatedMemorySupported() || !BEAN.isThreadAllocatedMemoryEnabled()
                || !BEAN.isCurrentThreadCpuTimeSupported() || !BEAN.isThreadCpuTimeEnabled()) {
            throw new AssertionError("thread accounting required");
        }
        for (int i = 0; i < INPUTS.length; i++) INPUTS[i] = new Frame.Text("i" + i);
        new SessionBurst(Integer.parseInt(args[0])).run();
    }
}
