package io.ominicat.benchmarks;

import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;
import io.ominicat.core.Frame;
import io.ominicat.core.Pipeline;
import io.ominicat.core.PipelineSession;
import io.ominicat.core.SessionOptions;
import io.ominicat.core.WorkerThreads;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Fixed work from multiple timed submitters to one bounded session. All writers
 * participate in both phases. Time starts at release of the warmed writers and
 * ends after their return and the last checked output. Each sample includes
 * admission, FIFO wait and four transforms. No provider or network traffic.
 */
public final class SessionAdmissionProbe {
    private static final Duration TIMEOUT = Duration.ofSeconds(60);
    private record Token(int writer, int sequence, long sent, int value) implements Frame { }

    private SessionAdmissionProbe() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 4) throw new IllegalArgumentException("writers capacity warmupPerWriter measuredPerWriter");
        var harness = DirectStateProbe.jarOrigin(SessionAdmissionProbe.class);
        if (!harness.equals(DirectStateProbe.jarOrigin(DirectStateProbe.class))
                || !harness.equals(DirectStateProbe.jarOrigin(Token.class))) {
            throw new IllegalStateException("mismatched admission probe classes");
        }
        int feature = Integer.parseInt(System.getProperty("ominicat.admission.java", "17"));
        if (feature != 17 && feature != 21 && feature != 25) throw new IllegalArgumentException("unsupported runtime");
        DirectStateProbe.verifyConfiguredOrigins(feature);
        if (!DirectStateProbe.jarOrigin(WorkerThreads.class).equals(DirectStateProbe.jarOrigin(PipelineSession.class))) {
            throw new IllegalStateException("worker factory must come from the runtime being measured");
        }
        int writers = Integer.parseInt(args[0]), capacity = Integer.parseInt(args[1]);
        int warmup = Integer.parseInt(args[2]), count = Integer.parseInt(args[3]);
        if (writers < 1 || writers > 512 || warmup <= 0 || count <= 0
                || (warmup + (long) count) * writers > 10_000_000) throw new IllegalArgumentException("invalid workload");
        ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        OperatingSystemMXBean os = (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        if (!bean.isThreadAllocatedMemoryEnabled()) throw new IllegalStateException("allocation accounting unavailable");
        // Some Java 17 updates expose this counter at runtime, but later compilers'
        // --release 17 API signatures omit it. Require the same counter on both sides.
        var allocated = ThreadMXBean.class.getMethod("getTotalThreadAllocatedBytes");
        if ((long) allocated.invoke(bean) < 0) throw new IllegalStateException("total allocation counter unavailable");
        long[] latencies = new long[writers * count];
        int[] nextSequence = new int[writers];
        CountDownLatch warmed = new CountDownLatch(writers), start = new CountDownLatch(1), done = new CountDownLatch(writers);
        Pipeline.Builder builder = Pipeline.builder();
        for (int i = 1; i <= 4; i++) {
            int delta = i;
            builder.add((frame, next) -> {
                Token token = (Token) frame;
                next.accept(new Token(token.writer, token.sequence, token.sent, token.value + delta));
            });
        }
        long elapsed, bytes, cpu;
        try (var executor = WorkerThreads.executor("timed-writer-", writers);
             var session = builder.build().openSession(new SessionOptions(capacity), frame -> {
                 Token token = (Token) frame;
                 if (token.sequence == 0) requireWorker(feature);
                 if (token.sequence != nextSequence[token.writer]++ || token.value != token.sequence + 10) {
                     throw new IllegalStateException("missing, duplicated, reordered or corrupt output");
                 }
                 if (token.sequence >= warmup) {
                     latencies[token.writer * count + token.sequence - warmup] = System.nanoTime() - token.sent;
                 }
                 if (token.sequence == warmup - 1) warmed.countDown();
                 if (token.sequence == warmup + count - 1) done.countDown();
             })) {
            var tasks = new ArrayList<Future<?>>();
            try {
                for (int i = 0; i < writers; i++) {
                    int writer = i;
                    tasks.add(executor.submit(() -> {
                        requireWorker(feature);
                        submit(session, writer, 0, warmup);
                        await(start);
                        submit(session, writer, warmup, warmup + count);
                        return null;
                    }));
                }
                await(warmed);
                long before = (long) allocated.invoke(bean);
                long cpuBefore = os.getProcessCpuTime();
                long begin = System.nanoTime();
                start.countDown();
                for (Future<?> task : tasks) task.get(120, TimeUnit.SECONDS);
                await(done);
                elapsed = System.nanoTime() - begin;
                cpu = os.getProcessCpuTime() - cpuBefore;
                bytes = (long) allocated.invoke(bean) - before;
                session.finish();
                session.completion().get(10, TimeUnit.SECONDS);
                var metrics = session.metrics();
                long expected = writers * (warmup + count);
                if (metrics.accepted() != expected || metrics.processed() != expected || metrics.rejected() != 0
                        || metrics.cancelled() != 0 || metrics.failed() != 0 || metrics.queueDepth() != 0
                        || bytes <= 0 || elapsed <= 0 || cpu <= 0) throw new IllegalStateException("incomplete run: " + metrics);
            } finally {
                start.countDown();
                for (Future<?> task : tasks) task.cancel(true);
            }
        }
        Arrays.sort(latencies);
        if (latencies[0] <= 0) throw new IllegalStateException("missing latency");
        System.out.printf(Locale.ROOT, """
                {"writers":%d,"capacity":%d,"warmup":%d,"frames":%d,"elapsedNs":%d,"processCpuNs":%d,"allocatedBytes":%d,"p50Ns":%d,"p99Ns":%d}
                """, writers, capacity, warmup * writers, latencies.length, elapsed, cpu, bytes,
                latencies[(latencies.length - 1) / 2], latencies[(int) Math.ceil(latencies.length * 0.99) - 1]);
    }

    // Verify both the submitting tasks and the output worker during warmup.
    private static void requireWorker(int feature) {
        if (WorkerThreads.isVirtual(Thread.currentThread()) != (feature >= 21)) {
            throw new IllegalStateException("unexpected worker type on Java " + feature);
        }
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        if (!latch.await(120, TimeUnit.SECONDS)) throw new IllegalStateException("phase timed out");
    }

    private static void submit(PipelineSession session, int writer, int from, int to) throws InterruptedException {
        for (int i = from; i < to; i++) {
            if (!session.submit(new Token(writer, i, System.nanoTime(), i), TIMEOUT)) {
                throw new IllegalStateException("timed submission rejected");
            }
        }
    }
}
