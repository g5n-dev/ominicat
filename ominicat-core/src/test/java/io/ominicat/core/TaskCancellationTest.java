package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(15)
class TaskCancellationTest {
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void cancellationAfterTimeoutReturnsOneSlotAndPreservesQueueOrder(boolean interrupt) throws Exception {
        var completed = new ArrayBlockingQueue<Integer>(3);
        try (var pool = WorkerThreads.executor("retry-", 1, 3)) {
            var release = occupy(pool);
            try {
                var first = pool.submit(() -> completed.add(1));
                var cancelled = pool.submit(() -> completed.add(2), 2);
                var third = pool.submit(() -> completed.add(3));
                assertThrows(TimeoutException.class, () -> cancelled.get(1, TimeUnit.MILLISECONDS));
                assertThrows(RejectedExecutionException.class, () -> pool.submit(() -> completed.add(-1)));
                assertTrue(cancelled.cancel(interrupt));
                assertFalse(cancelled.cancel(interrupt));
                var replacement = pool.submit(() -> completed.add(4));
                assertThrows(RejectedExecutionException.class, () -> pool.submit(() -> completed.add(5)));
                release.countDown();
                for (var accepted : List.of(first, third, replacement)) assertTrue(accepted.get(3, SECONDS));
                assertEquals(List.of(1, 3, 4), List.copyOf(completed));
            } finally { release.countDown(); }
        }
    }

    @Test void timedInvokeAllReleasesItsCancelledSlotsBeforeReturning() throws Exception {
        var ran = new AtomicInteger();
        try (var pool = WorkerThreads.executor("invoke-all-", 1, 4)) {
            var release = occupy(pool);
            try {
                Callable<Integer> job = ran::incrementAndGet;
                var results = pool.invokeAll(List.of(job, job, job, job), 50, TimeUnit.MILLISECONDS);
                assertEquals(4, results.size());
                for (var result : results) assertTrue(result.isCancelled());
                for (int i = 0; i < 1024; i++) assertTrue(pool.submit(job).cancel(false));
                var next = pool.submit(job);
                release.countDown();
                assertEquals(1, next.get(3, SECONDS));
                assertEquals(1, ran.get());
            } finally { release.countDown(); }
        }
    }

    @ParameterizedTest @ValueSource(ints = {1, 64, 128, 129, 1024, 65_536})
    void aFullQueueRecoversMultipleTimesWithoutDroppingLiveWork(int slots) throws Exception {
        var count = new AtomicInteger();
        try (var pool = WorkerThreads.executor("pressure-", 1, slots)) {
            var release = occupy(pool);
            try {
                for (int i = 1; i < slots; i++) pool.submit(count::incrementAndGet);
                for (int round = 0; round < 3; round++) {
                    var last = pool.submit(count::incrementAndGet);
                    assertThrows(RejectedExecutionException.class, () -> pool.submit(count::incrementAndGet));
                    assertTrue(last.cancel(false));
                }
                var replacement = pool.submit(count::incrementAndGet);
                release.countDown();
                assertEquals(slots, replacement.get(5, SECONDS));
                assertEquals(slots, count.get());
            } finally { release.countDown(); }
        }
    }

    @Test void cancellingTheInnerFutureDoesNotRemoveAnExternalCompletionWrapper() throws Exception {
        try (var pool = WorkerThreads.executor("external-", 1, 1)) {
            var release = occupy(pool);
            try {
                var completions = new ExecutorCompletionService<Integer>(pool);
                var inner = completions.submit(() -> 123);
                assertTrue(inner.cancel(false));
                assertNull(completions.poll());
                assertThrows(RejectedExecutionException.class, () -> pool.submit(() -> 456));
                release.countDown();
                assertSame(inner, completions.poll(3, SECONDS));
                assertNull(completions.poll());
            } finally { release.countDown(); }
        }
    }

    /** Hold the only worker until the test explicitly allows the queue to drain. */
    private static CountDownLatch occupy(WorkerThreads.TaskExecutor pool) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        pool.submit(() -> {
            entered.countDown();
            if (!release.await(10, SECONDS)) throw new TimeoutException("test did not release worker");
            return null;
        });
        assertTrue(entered.await(3, SECONDS));
        return release;
    }
}
