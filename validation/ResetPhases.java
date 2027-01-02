import com.sun.management.ThreadMXBean;
import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.Pipeline;
import io.ominicat.core.SessionOptions;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Locates time in an interrupt cycle. Only the final registration wakes the caller. */
public final class ResetPhases implements AsyncProcessor {
    private static final Frame INPUT = new Frame.Text("turn");
    private static final int WARMUP = 512;
    private static final int SAMPLES = 1536;
    private static final ThreadMXBean BEAN = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);

    private final Semaphore ready = new Semaphore(0);
    private final Semaphore reset = new Semaphore(0);
    private final int count;
    private int registered, released;
    private long first, last, hook;
    private AsyncEmitter tail;

    private ResetPhases(int count) { this.count = count; }

    @Override public void processAsync(Frame frame, AsyncEmitter emitter) {
        if (frame != INPUT) throw new AssertionError("wrong frame");
        int index = registered++;
        emitter.onCancel(() -> {
            if (index != released++) throw new AssertionError("release order");
            if (index == 0) first = System.nanoTime();
            if (index == count - 1) last = System.nanoTime();
        });
        if (index == count - 1) {
            tail = emitter;
            ready.release();
        }
    }

    @Override public void onInterrupt() {
        hook = System.nanoTime();
        if (released != count || registered != count || !tail.isCancelled()) {
            throw new AssertionError("incomplete cancellation");
        }
        registered = released = 0;
        reset.release();
    }

    private static long allocated() throws ReflectiveOperationException {
        return (long) ThreadMXBean.class.getMethod("getTotalThreadAllocatedBytes").invoke(BEAN);
    }

    private void measure() throws Exception {
        long[][] times = new long[4][SAMPLES];
        var pipeline = Pipeline.builder().add(this).build();
        try (var session = pipeline.openSession(new SessionOptions(count), f -> { throw new AssertionError(f); })) {
            long before = 0;
            for (int i = -WARMUP; i < SAMPLES; i++) {
                if (i == 0) before = allocated();
                long start = System.nanoTime();
                for (int n = 0; n < count; n++) {
                    if (!session.trySubmit(INPUT)) throw new AssertionError("unexpected rejection");
                }
                if (!ready.tryAcquire(5, TimeUnit.SECONDS)) throw new AssertionError("registration");
                long interrupt = System.nanoTime();
                session.interrupt();
                if (!reset.tryAcquire(5, TimeUnit.SECONDS)) throw new AssertionError("reset");
                long end = System.nanoTime();
                if (i >= 0) {
                    times[0][i] = interrupt - start;
                    times[1][i] = last - first;
                    times[2][i] = hook - interrupt;
                    times[3][i] = end - start;
                }
            }
            long bytes = allocated() - before;
            session.finish();
            session.completion().get(5, TimeUnit.SECONDS);
            var metrics = session.metrics();
            if (metrics.accepted() != (long) (WARMUP + SAMPLES) * count || metrics.failed() != 0
                    || metrics.accepted() != metrics.processed() + metrics.cancelled() || bytes <= 0) {
                throw new AssertionError(metrics);
            }
            System.out.printf(Locale.ROOT, "%d,%d", count, bytes / SAMPLES);
            for (long[] sample : times) {
                Arrays.sort(sample);
                System.out.printf(Locale.ROOT, ",%.0f,%d,%d", Arrays.stream(sample).average().orElseThrow(),
                        sample[SAMPLES / 2], sample[SAMPLES * 99 / 100]);
            }
            System.out.println();
        }
    }

    public static void main(String[] args) throws Exception {
        for (int count : new int[]{64, 512, 1024}) new ResetPhases(count).measure();
    }
}
