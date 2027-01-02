package io.ominicat.benchmarks;

import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Pipeline;
import io.ominicat.core.PipelineSession;
import io.ominicat.core.Processor;
import io.ominicat.core.SessionOptions;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Interrupt a full session with its active frame held, then check the first replacement output. */
public final class ResetBacklogProbe implements Processor {
    private static final Frame ACTIVE = new Frame.Text("active");
    private static final Frame QUEUED = new Frame.Text("queued");
    private static final Frame NEXT = new Frame.Text("next");
    private final Semaphore entered = new Semaphore(0);
    private final Semaphore resume = new Semaphore(0);
    private final Semaphore delivered = new Semaphore(0);
    private int resets;
    private int replies;

    @Override public void process(Frame frame, FrameSink next) throws Exception {
        if (frame == ACTIVE) {
            entered.release();
            // Deliberately hold the old call until replacement input is queued.
            resume.acquireUninterruptibly();
            next.accept(QUEUED);
        } else if (frame == NEXT) {
            next.accept(frame);
        } else throw new AssertionError("stale queue entry");
    }

    @Override public void onInterrupt() { resets++; }

    private void output(Frame frame) {
        if (frame != NEXT || resets != replies + 1) throw new AssertionError("output escaped its reset");
        replies++;
        delivered.release();
    }

    private static void submit(PipelineSession session, Frame frame) {
        if (!session.trySubmit(frame)) throw new AssertionError("rejected bounded input");
    }

    private static void await(Semaphore mark) throws InterruptedException {
        if (!mark.tryAcquire(10, TimeUnit.SECONDS)) throw new AssertionError("stalled reset");
    }

    private static long percentile(long[] numbers, double fraction) {
        return numbers[(int) Math.ceil(fraction * numbers.length) - 1];
    }

    private void run(int capacity, int warmup, int count) throws Exception {
        var bean = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        var os = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);
        var allocation = ThreadMXBean.class.getMethod("getTotalThreadAllocatedBytes");
        if ((long) allocation.invoke(bean) < 0) throw new IllegalStateException("allocation counter unavailable");
        long[] fence = new long[count], replacement = new long[count], cycle = new long[count];
        long cpu = 0, bytes = 0;
        var pipeline = Pipeline.builder().add(this).build();
        try (var session = pipeline.openSession(new SessionOptions(capacity), this::output)) {
            for (int i = -warmup; i < count; i++) {
                if (i == 0) {
                    bytes = (long) allocation.invoke(bean);
                    cpu = os.getProcessCpuTime();
                }
                long start = System.nanoTime();
                submit(session, ACTIVE);
                long interrupt, returned;
                try {
                    await(entered);
                    for (int pending = 0; pending < capacity; pending++) submit(session, QUEUED);
                    interrupt = System.nanoTime();
                    session.interrupt();
                    returned = System.nanoTime();
                    submit(session, NEXT);
                } finally { resume.release(); }
                await(delivered);
                long end = System.nanoTime();
                if (i >= 0) {
                    fence[i] = returned - interrupt;
                    replacement[i] = end - interrupt;
                    cycle[i] = end - start;
                }
            }
            cpu = os.getProcessCpuTime() - cpu;
            bytes = (long) allocation.invoke(bean) - bytes;
            session.finish();
            session.completion().get(10, TimeUnit.SECONDS);
            var metrics = session.metrics();
            if (resets != warmup + count || replies != resets || metrics.failed() != 0 || metrics.rejected() != 0
                    || metrics.processed() != resets || metrics.cancelled() != (capacity + 1L) * resets
                    || metrics.accepted() != (capacity + 2L) * resets) {
                throw new AssertionError("missing reset or input " + metrics);
            }
        }
        Arrays.sort(fence);
        Arrays.sort(replacement);
        Arrays.sort(cycle);
        System.out.printf(Locale.ROOT,
                "{\"capacity\":%d,\"warmup\":%d,\"count\":%d,\"fenceNs\":%d,\"fenceP99Ns\":%d,"
                + "\"replacementNs\":%d,\"replacementP99Ns\":%d,\"cycleNs\":%d,\"cycleP99Ns\":%d,"
                + "\"cpuNs\":%d,\"allocatedBytes\":%d}%n", capacity, warmup, count,
                percentile(fence, .5), percentile(fence, .99), percentile(replacement, .5), percentile(replacement, .99),
                percentile(cycle, .5), percentile(cycle, .99), cpu, bytes);
    }

    public static void main(String[] args) throws Exception {
        if (!DirectStateProbe.jarOrigin(ResetBacklogProbe.class).equals(DirectStateProbe.jarOrigin(DirectStateProbe.class))) {
            throw new IllegalStateException("different probe origins");
        }
        int feature = Integer.parseInt(System.getProperty("ominicat.admission.java", "17"));
        if (feature != 17 && feature != 21 && feature != 25) throw new IllegalArgumentException("unsupported JVM");
        DirectStateProbe.verifyConfiguredOrigins(feature);
        new ResetBacklogProbe().run(Integer.parseInt(args[0]), Integer.parseInt(args[1]), Integer.parseInt(args[2]));
    }
}
