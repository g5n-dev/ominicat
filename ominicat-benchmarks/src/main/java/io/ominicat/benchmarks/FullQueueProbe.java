package io.ominicat.benchmarks;

import io.ominicat.core.WorkerThreads;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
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

/** Control for the cost of rejecting work when all queued jobs are live. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class FullQueueProbe {
    @Param({"1", "64", "65536"}) public int capacity;
    private final CountDownLatch release = new CountDownLatch(1);
    private WorkerThreads.TaskExecutor pool;
    private int processed;
    private final Callable<Integer> task = () -> ++processed;

    @Setup(Level.Trial) public void fill() throws Exception {
        DeploymentProbe.verify(FullQueueProbe.class, WorkerThreads.class);
        pool = WorkerThreads.executor("full-probe-", 1, capacity);
        var running = new CountDownLatch(1);
        try {
            pool.submit(() -> { running.countDown(); release.await(); return 0; });
            if (!running.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("worker unavailable");
            for (int i = 0; i < capacity; i++) pool.submit(task);
        } catch (Throwable failure) {
            release.countDown();
            pool.close();
            throw failure;
        }
    }

    @Benchmark public RejectedExecutionException reject() {
        try { pool.submit(task); }
        catch (RejectedExecutionException expected) { return expected; }
        throw new IllegalStateException("admitted beyond capacity");
    }

    @TearDown(Level.Trial) public void close() {
        release.countDown();
        pool.close();
        if (processed != capacity) throw new IllegalStateException("lost accepted work");
    }
}
