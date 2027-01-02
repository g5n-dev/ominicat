package io.ominicat.benchmarks;

import com.sun.management.OperatingSystemMXBean;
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

/** Interrupt a burst with every callback still held externally, then check the replacement reply. */
public final class CancellationBurstProbe implements AsyncProcessor {
    private static final Frame INPUT = new Frame.Text("register");
    private static final Frame NEXT = new Frame.Text("replacement");
    private final Semaphore ready = new Semaphore(0);
    private final Semaphore delivered = new Semaphore(0);
    private final AsyncEmitter[] live;
    private final int stride;
    private final int actions;
    private final int early;
    private int registered;
    private int released;
    private int resets;
    private int replies;
    private long hook;

    private CancellationBurstProbe(int capacity, int stride, int early) {
        live = new AsyncEmitter[capacity];
        this.stride = stride;
        if (early != -1 && (stride != 1 || early < 0 || early >= capacity - 1)) {
            throw new IllegalArgumentException("invalid early completion");
        }
        this.early = early;
        actions = stride == 0 ? 0 : 1 + (capacity - 1) / stride - (early >= 0 ? 1 : 0);
    }

    @Override public void processAsync(Frame frame, AsyncEmitter emitter) {
        if (frame == NEXT) {
            if (registered != 0 || released != 0 || resets != replies + 1 || !emitter.tryEmit(frame)) {
                throw new AssertionError("replacement did not follow reset");
            }
            emitter.complete();
            return;
        }
        if (frame != INPUT || emitter.isCancelled()) throw new AssertionError("unexpected registration");
        int index = registered++;
        live[index] = emitter;
        if (stride > 0 && index % stride == 0) {
            emitter.onCancel(() -> {
                int expected = released++ * stride;
                if (early >= 0 && expected >= early) expected++;
                if (index != expected) throw new AssertionError("wrong release order");
            });
        }
        if (registered == live.length) ready.release();
    }

    @Override public void onInterrupt() {
        hook = System.nanoTime();
        if (registered != live.length || released != actions || !live[live.length - 1].isCancelled()) {
            throw new AssertionError("incomplete cancellation");
        }
        registered = released = 0;
        resets++;
    }

    private void output(Frame frame) {
        if (frame != NEXT || resets != replies + 1) throw new AssertionError("stale output");
        replies++;
        delivered.release();
    }

    private static void await(Semaphore mark) throws InterruptedException {
        if (!mark.tryAcquire(30, TimeUnit.SECONDS)) throw new AssertionError("stalled reset");
    }

    private static String distribution(String key, long[] times) {
        Arrays.sort(times);
        return String.format(Locale.ROOT, "\"%sNs\":%d,\"%sP99Ns\":%d,", key, times[(times.length - 1) / 2],
                key, times[(int) Math.ceil(.99 * times.length) - 1]);
    }

    private void run(int warmup, int count) throws Exception {
        var bean = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        var os = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);
        var allocation = ThreadMXBean.class.getMethod("getTotalThreadAllocatedBytes");
        if ((long) allocation.invoke(bean) < 0) throw new IllegalStateException("allocation counter unavailable");
        long[] completion = new long[count];
        long[] caller = new long[count], reset = new long[count], replacement = new long[count], cycle = new long[count];
        long cpu = 0, bytes = 0;
        var pipeline = Pipeline.builder().add(this).build();
        try (var session = pipeline.openSession(new SessionOptions(live.length), this::output)) {
            for (int i = -warmup; i < count; i++) {
                if (i == 0) {
                    bytes = (long) allocation.invoke(bean);
                    cpu = os.getProcessCpuTime();
                }
                long start = System.nanoTime();
                for (int n = 0; n < live.length; n++) {
                    if (!session.trySubmit(INPUT)) throw new AssertionError("rejected registration");
                }
                await(ready);
                if (early >= 0) {
                    long before = System.nanoTime();
                    live[early].complete();
                    long elapsed = System.nanoTime() - before;
                    if (i >= 0) completion[i] = elapsed;
                }
                long interrupt = System.nanoTime();
                session.interrupt();
                long returned = System.nanoTime();
                if (!session.trySubmit(NEXT)) throw new AssertionError("rejected replacement");
                await(delivered);
                long end = System.nanoTime();
                if (i >= 0) {
                    caller[i] = returned - interrupt;
                    reset[i] = hook - interrupt;
                    replacement[i] = end - interrupt;
                    cycle[i] = end - start;
                }
                // Keep all references through the reply, even when no release was registered.
                for (int n = 0; n < live.length; n++) {
                    if (live[n].isCancelled() != (n != early)) throw new AssertionError("wrong callback outcome");
                }
                if (live[0].tryEmit(INPUT)) throw new AssertionError("late emission");
                Arrays.fill(live, null);
            }
            cpu = os.getProcessCpuTime() - cpu;
            bytes = (long) allocation.invoke(bean) - bytes;
            session.finish();
            session.completion().get(10, TimeUnit.SECONDS);
            var metrics = session.metrics();
            if (resets != warmup + count || replies != resets || metrics.failed() != 0 || metrics.rejected() != resets
                    || metrics.accepted() != (live.length + 2L) * resets
                    || metrics.accepted() != metrics.processed() + metrics.cancelled()) {
                throw new AssertionError("missing reset or input " + metrics);
            }
        }
        System.out.printf(Locale.ROOT,
                "{\"capacity\":%d,\"stride\":%d,\"early\":%d,\"warmup\":%d,\"count\":%d,\"actions\":%d,\"replies\":%d,"
                + "%s%s%s%s%s\"cpuNs\":%d,\"allocatedBytes\":%d}%n",
                live.length, stride, early, warmup, count, actions, replies, distribution("completion", completion),
                distribution("caller", caller), distribution("reset", reset),
                distribution("replacement", replacement), distribution("cycle", cycle), cpu, bytes);
    }

    public static void main(String[] args) throws Exception {
        if (!DirectStateProbe.jarOrigin(CancellationBurstProbe.class).equals(DirectStateProbe.jarOrigin(DirectStateProbe.class))) {
            throw new IllegalStateException("different probe origins");
        }
        int feature = Integer.parseInt(System.getProperty("ominicat.admission.java", "17"));
        DirectStateProbe.verifyConfiguredOrigins(feature);
        new CancellationBurstProbe(Integer.parseInt(args[0]), Integer.parseInt(args[1]), Integer.parseInt(args[2]))
                .run(Integer.parseInt(args[3]), Integer.parseInt(args[4]));
    }
}
