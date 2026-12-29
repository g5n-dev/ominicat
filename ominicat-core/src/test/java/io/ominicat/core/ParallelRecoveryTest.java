package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class ParallelRecoveryTest {
    private static final Frame REQUEST = new Frame.Text("request");

    @Test void expiredQueuedTaskFreesTheSlotBeforeTheNextAttempt() throws Exception {
        var slow = new SlowFirstCall();
        var parallel = single(slow, Duration.ofMillis(250));
        try {
            var output = new ArrayList<Frame>();
            for (int attempt = 0; attempt < 3; attempt++) {
                assertThrows(TimeoutException.class, () -> parallel.process(REQUEST, output::add));
                assertEquals(0, slow.entered.getCount());
                assertTrue(output.isEmpty());
            }
            slow.release.countDown();
            parallel.onInterrupt();
            parallel.process(REQUEST, output::add);
            assertEquals(2, slow.calls.get());
            assertEquals(1, slow.resets);
            assertEquals(List.of(REQUEST), output);
        } finally {
            slow.release.countDown();
            parallel.close();
        }
    }

    @Test void closeReleasesQueuedCallerEvenWhileActiveBranchIsSlowToStop() throws Exception {
        var slow = new SlowFirstCall();
        var parallel = single(slow, Duration.ofSeconds(60));
        var first = call(parallel);
        var second = call(parallel);
        var closing = new FutureTask<Void>(() -> { parallel.close(); return null; });
        Thread running = WorkerThreads.start("first-caller-", first);
        Thread waiting = WorkerThreads.unstarted("queued-caller-", second);
        try {
            assertTrue(slow.entered.await(3, SECONDS));
            running.interrupt();
            assertInstanceOf(InterruptedException.class, first.get(3, SECONDS));
            waiting.start();
            awaitCompletionWait(waiting);
            WorkerThreads.start("close-parallel-", closing);
            assertInstanceOf(CancellationException.class, second.get(2, SECONDS));
            assertFalse(closing.isDone(), "cleanup cannot overlap a running branch");
            slow.release.countDown();
            closing.get(3, SECONDS);
            assertEquals(1, slow.calls.get());
        } finally {
            slow.release.countDown();
            running.interrupt();
            waiting.interrupt();
            parallel.close();
            running.join(2000);
            waiting.join(2000);
        }
    }

    @Test void interruptionBeforeSubmissionHasNoBranchSideEffects() throws Exception {
        var calls = new AtomicInteger();
        try (var parallel = single((frame, next) -> calls.incrementAndGet(), Duration.ofSeconds(1))) {
            Thread.currentThread().interrupt();
            try {
                assertThrows(InterruptedException.class, () -> parallel.process(REQUEST, f -> fail()));
            } finally { Thread.interrupted(); }
            parallel.process(REQUEST, f -> fail());
        }
        assertEquals(1, calls.get());
    }

    @Test void noOutputFromExpiredOrInterruptedBranchesLeaksIntoTheNextRound() throws Exception {
        var calls = new AtomicInteger();
        var active = new CountDownLatch(1);
        var ended = new CountDownLatch(1);
        var parallel = single((frame, next) -> {
            if (calls.incrementAndGet() == 1) {
                next.accept(new Frame.Text("expired"));
                active.countDown();
                try { new CountDownLatch(1).await(); }
                finally { ended.countDown(); }
            } else next.accept(frame);
        }, Duration.ofSeconds(60));
        var first = call(parallel);
        Thread caller = WorkerThreads.start("cancel-caller-", first);
        try {
            assertTrue(active.await(3, SECONDS));
            caller.interrupt();
            assertInstanceOf(InterruptedException.class, first.get(3, SECONDS));
            assertTrue(ended.await(3, SECONDS));
            var out = new ArrayList<Frame>();
            parallel.process(REQUEST, out::add);
            assertEquals(List.of(REQUEST), out);
        } finally {
            caller.interrupt();
            parallel.close();
        }
    }

    private static FutureTask<Exception> call(ParallelProcessor parallel) {
        return new FutureTask<>(() -> {
            try { parallel.process(REQUEST, frame -> fail("unexpected join")); return null; }
            catch (Exception failure) { return failure; }
        });
    }

    private static void awaitCompletionWait(Thread caller) throws InterruptedException {
        long start = System.nanoTime();
        while (caller.getState() != Thread.State.TIMED_WAITING) {
            assertTrue(caller.isAlive());
            if (System.nanoTime() - start >= SECONDS.toNanos(3)) fail("caller did not wait for completion");
            TimeUnit.MILLISECONDS.sleep(1);
        }
    }

    private static ParallelProcessor single(Processor branch, Duration timeout) {
        return new ParallelProcessor(List.of(new ParallelProcessor.Branch("single", branch)), timeout, 1);
    }

    private static final class SlowFirstCall implements Processor {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger calls = new AtomicInteger();
        private int resets;

        @Override public void process(Frame frame, FrameSink next) throws Exception {
            if (calls.incrementAndGet() == 1) {
                entered.countDown();
                while (release.getCount() > 0) {
                    try { release.await(); }
                    catch (InterruptedException ignored) { }
                }
            }
            next.accept(frame);
        }

        @Override public void onInterrupt() {
            assertEquals(0, release.getCount());
            resets++;
        }
    }
}
