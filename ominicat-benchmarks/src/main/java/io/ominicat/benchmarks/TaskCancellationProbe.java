package io.ominicat.benchmarks;

import io.ominicat.core.WorkerThreads;
import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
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

/** Fixed work including queue drain on both sides. A cancellation must never run the task body. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class TaskCancellationProbe {
    @Param({"single", "batch-64", "cancel-1", "cancel-64", "reverse-1024"})
    public String scenario;
    @Param({"legacy", "reclaim"}) public String mode;
    private WorkerThreads.TaskExecutor pool;
    private int count;
    private boolean cancel;
    private boolean reverse;
    private int processed;
    private final Callable<Integer> task = () -> ++processed;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(TaskCancellationProbe.class, WorkerThreads.class);
        reverse = scenario.startsWith("reverse-");
        cancel = reverse || scenario.startsWith("cancel-");
        count = scenario.equals("single") ? 1 : Integer.parseInt(scenario.split("-")[1]);
        pool = WorkerThreads.executor("cancel-probe-", 1, count + 1);
    }

    @Benchmark public int roundTrip() throws Exception {
        processed = 0;
        if (!cancel && count == 1) {
            if (pool.submit(task).get(10, TimeUnit.SECONDS) != 1) throw new IllegalStateException("unexpected result");
            return processed;
        }
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var tasks = new ArrayList<Future<Integer>>(count);
        var blocker = pool.submit(() -> { entered.countDown(); release.await(); return 0; });
        Future<Integer> first;
        Future<Integer> replacement = null;
        try {
            if (!entered.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("worker unavailable");
            first = pool.submit(task);
            for (int i = 0; i < count; i++) tasks.add(pool.submit(task));
            if (cancel) {
                for (int i = 0; i < count; i++) {
                    if (!tasks.get(reverse ? count - 1 - i : i).cancel(false)) {
                        throw new IllegalStateException("cancelled work started");
                    }
                }
                try { replacement = pool.submit(task); }
                catch (RejectedExecutionException full) {
                    if (!mode.equals("legacy")) throw full;
                }
                if ((replacement == null) != mode.equals("legacy")) throw new IllegalStateException("admission mismatch");
            }
        } finally { release.countDown(); }
        blocker.get(10, TimeUnit.SECONDS);
        // The first live task guarantees at least one free slot for the legacy retry.
        if (first.get(10, TimeUnit.SECONDS) != 1) throw new IllegalStateException("missing first task");
        if (replacement == null) replacement = pool.submit(task);
        int result = replacement.get(10, TimeUnit.SECONDS);
        if (result != (cancel ? 2 : count + 2)) throw new IllegalStateException("wrong body count");
        for (int i = 0; i < count; i++) {
            var future = tasks.get(i);
            if (!future.isDone() || future.isCancelled() != cancel || (!cancel && future.get() != i + 2)) {
                throw new IllegalStateException("wrong completion");
            }
        }
        return result;
    }

    @TearDown(Level.Trial) public void close() { pool.close(); }
}
