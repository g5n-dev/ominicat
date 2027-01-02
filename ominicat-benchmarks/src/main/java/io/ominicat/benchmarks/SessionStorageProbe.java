package io.ominicat.benchmarks;

import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;
import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.Pipeline;
import io.ominicat.core.PipelineSession;
import io.ominicat.core.SessionOptions;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/** Hold the completed session and a retired callback after filling a mixed FIFO. */
public final class SessionStorageProbe implements AsyncProcessor {
    private enum Stop { DRAIN, CLOSE, FAIL }
    private static final Frame START = new Frame.Text("start");
    private static final Frame INPUT = new Frame.Text("input");
    private static final Frame REPLY = new Frame.Text("reply");
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch fill = new CountDownLatch(1);
    private final CountDownLatch full = new CountDownLatch(1);
    private final CountDownLatch drain = new CountDownLatch(1);
    private final int capacity;
    private AsyncEmitter handle;
    private int replies;

    private SessionStorageProbe(int capacity) { this.capacity = capacity; }

    private static void await(CountDownLatch mark) throws InterruptedException {
        if (!mark.await(10, TimeUnit.SECONDS)) throw new AssertionError("session stalled");
    }

    @Override public void processAsync(Frame frame, AsyncEmitter emitter) throws Exception {
        if (frame == START) {
            handle = emitter;
            entered.countDown();
            await(fill);
            for (int i = 1; i < capacity; i++) {
                if (!emitter.tryEmit(REPLY)) throw new AssertionError("continuation rejected");
            }
            full.countDown();
            await(drain);
        } else if (frame != INPUT) throw new AssertionError("continuation reentered the stage");
        emitter.complete();
    }

    private void output(Frame frame) {
        if (frame != REPLY) throw new AssertionError("unexpected output");
        replies++;
    }

    private PipelineSession run(Stop stop, boolean inspectPeak) throws Exception {
        var pipeline = Pipeline.builder().add(this).build();
        try (var session = pipeline.openSession(new SessionOptions(capacity), this::output)) {
            if (!session.trySubmit(START)) throw new AssertionError("start rejected");
            await(entered);
            if (!session.trySubmit(INPUT)) throw new AssertionError("input rejected");
            fill.countDown();
            await(full);
            if (session.metrics().queueDepth() != capacity) throw new AssertionError("wrong backlog");
            if (inspectPeak && !slots(session).equals(new Slots(capacity, capacity, true))) {
                throw new AssertionError("missing mixed storage");
            }
            var failure = stop == Stop.FAIL ? new IllegalArgumentException("expected") : null;
            switch (stop) {
                case DRAIN -> { session.finish(); drain.countDown(); }
                case CLOSE -> session.close();
                case FAIL -> handle.fail(failure);
            }
            try {
                session.completion().get(10, TimeUnit.SECONDS);
                if (stop != Stop.DRAIN) throw new AssertionError("missing failure");
            } catch (ExecutionException e) {
                if (stop == Stop.CLOSE ? !(e.getCause() instanceof CancellationException)
                        : stop != Stop.FAIL || e.getCause() != failure) throw e;
            }
            if (replies != (stop == Stop.DRAIN ? capacity - 1 : 0) || handle.isCancelled() == (stop == Stop.DRAIN)
                    || handle.tryEmit(REPLY) || session.trySubmit(INPUT)) throw new AssertionError("late work");
            var m = session.metrics();
            if (m.accepted() != capacity + 1L || m.queueDepth() != 0 || m.rejected() != 2
                    || m.accepted() != m.processed() + m.cancelled() + m.failed()) throw new AssertionError(m);
            return session;
        } finally {
            fill.countDown();
            drain.countDown();
        }
    }

    private record Slots(int frames, int stages, boolean operations) { }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name);
        if (!field.trySetAccessible()) throw new IllegalStateException(name);
        return field.get(owner);
    }

    private static Slots slots(PipelineSession session) throws ReflectiveOperationException {
        var queue = field(session, "queue");
        var frames = (Frame[]) field(queue, "frames");
        var stages = (int[]) field(queue, "stages");
        int frameSlots = frames.length;
        int stageSlots = stages == null ? 0 : stages.length;
        var pages = (Object[]) field(queue, "overflow");
        if (pages != null) {
            if (frames.length == 0) throw new AssertionError("retained page table");
            for (var page : pages) {
                if (page == null) continue;
                frameSlots += ((Frame[]) field(page, "frames")).length;
                int[] positions = (int[]) field(page, "stages");
                if (positions != null) stageSlots += positions.length;
            }
        }
        return new Slots(frameSlots, stageSlots, field(session, "operations") != null);
    }

    public static void main(String[] args) throws Exception {
        if (!DirectStateProbe.jarOrigin(SessionStorageProbe.class).equals(DirectStateProbe.jarOrigin(DirectStateProbe.class))) {
            throw new IllegalStateException("different probe origins");
        }
        int feature = Integer.parseInt(System.getProperty("ominicat.admission.java", "17"));
        if (feature != 17 && feature != 21 && feature != 25) throw new IllegalArgumentException("unsupported JVM");
        DirectStateProbe.verifyConfiguredOrigins(feature);
        var stop = Stop.valueOf(args[0]);
        int capacity = Integer.parseInt(args[1]);
        int warmup = Integer.parseInt(args[2]);
        int count = Integer.parseInt(args[3]);
        if (capacity < 2 || warmup < 1 || count < 1) throw new IllegalArgumentException("invalid sample");
        var os = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);
        var bean = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        var allocation = ThreadMXBean.class.getMethod("getTotalThreadAllocatedBytes");
        if ((long) allocation.invoke(bean) < 0) throw new IllegalStateException("allocation counter unavailable");
        var expected = slots(new SessionStorageProbe(capacity).run(stop, true));
        for (int i = 1; i < warmup; i++) new SessionStorageProbe(capacity).run(stop, false);
        long[] cycles = new long[count];
        long bytes = (long) allocation.invoke(bean);
        long cpu = os.getProcessCpuTime();
        for (int i = 0; i < count; i++) {
            long start = System.nanoTime();
            var session = new SessionStorageProbe(capacity).run(stop, false);
            cycles[i] = System.nanoTime() - start;
            if (!slots(session).equals(expected)) throw new AssertionError("inconsistent retained storage");
        }
        cpu = os.getProcessCpuTime() - cpu;
        bytes = (long) allocation.invoke(bean) - bytes;
        Arrays.sort(cycles);
        System.out.printf(Locale.ROOT, "{\"stop\":\"%s\",\"capacity\":%d,\"warmup\":%d,\"count\":%d,"
                + "\"frameSlots\":%d,\"stageSlots\":%d,\"operations\":%b,"
                + "\"cycleNs\":%d,\"cycleP99Ns\":%d,\"cpuNs\":%d,\"allocatedBytes\":%d}%n",
                stop, capacity, warmup, count, expected.frames(), expected.stages(), expected.operations(),
                cycles[(count - 1) / 2], cycles[(int) Math.ceil(count * .99) - 1], cpu, bytes);
    }
}
