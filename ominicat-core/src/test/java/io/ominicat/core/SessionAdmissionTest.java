package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(15)
class SessionAdmissionTest {
    private static final Frame OLD = new Frame.Text("old");
    private static final Frame NEW = new Frame.Text("new");

    @ParameterizedTest
    @ValueSource(strings = {"finish", "interrupt", "close", "failure"})
    void workerChecksPublishedGenerationWithoutWaitingForTheAdmissionLock(String transition) throws Exception {
        var sessionRef = new AtomicReference<PipelineSession>();
        var active = new AtomicReference<AsyncEmitter>();
        var current = new AtomicReference<Boolean>();
        var entered = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var checked = new CountDownLatch(1);
        List<Frame> output = new ArrayList<>();
        AsyncProcessor source = (frame, emitter) -> {
            active.set(emitter);
            if (!emitter.tryEmit(frame)) throw new AssertionError("missing continuation");
        };
        Processor stage = (frame, next) -> {
            entered.countDown();
            // Even a callback that ignores cancellation must encounter the generation fence.
            while (proceed.getCount() != 0) {
                try { proceed.await(); }
                catch (InterruptedException ignored) { }
            }
            try {
                current.set(sessionRef.get().isCurrentOutput());
                next.accept(frame);
            } finally { checked.countDown(); }
        };
        try (var session = Pipeline.builder().add(source).add(stage).build().openSession(new SessionOptions(1), output::add)) {
            sessionRef.set(session);
            assertTrue(session.trySubmit(OLD));
            assertTrue(entered.await(3, SECONDS));
            ReentrantLock lock = lockOf(session);
            lock.lock();
            try {
                switch (transition) {
                    case "finish" -> session.finish();
                    case "interrupt" -> session.interrupt();
                    case "close" -> session.close();
                    case "failure" -> active.get().fail(new IllegalStateException("async failure"));
                    default -> fail();
                }
                proceed.countDown();
                assertTrue(checked.await(3, SECONDS), "generation read waited for the admission lock");
                assertEquals(transition.equals("finish"), current.get());
                assertEquals(transition.equals("finish") ? List.of(OLD) : List.of(), output);
            } finally { lock.unlock(); }
            active.get().complete();
            session.finish();
            if (transition.equals("close") || transition.equals("failure")) {
                assertThrows(java.util.concurrent.ExecutionException.class, () -> session.completion().get(3, SECONDS));
            } else session.completion().get(3, SECONDS);
        } finally { proceed.countDown(); }
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 25})
    void timeoutIncludesLockContentionAndCountsRejectionBeforeLockRelease(long millis) throws Exception {
        List<Frame> output = new ArrayList<>();
        try (var session = Pipeline.builder().build().openSession(new SessionOptions(1), output::add);
             var executor = WorkerThreads.executor("submit-", 1)) {
            ReentrantLock lock = lockOf(session);
            lock.lock();
            try {
                var result = executor.submit(() -> session.submit(OLD, Duration.ofMillis(millis)));
                assertFalse(result.get(2, SECONDS));
                assertEquals(1, session.metrics().rejected());
                assertEquals(0, session.metrics().accepted());
            } finally { lock.unlock(); }
            assertTrue(session.submit(NEW, Duration.ofSeconds(Long.MAX_VALUE)));
            session.finish();
            session.completion().get(3, SECONDS);
            assertEquals(List.of(NEW), output);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sessionInterruptAlsoFencesSubmittersBlockedOnInitialLockAcquisition(boolean timed) throws Exception {
        List<Frame> output = new ArrayList<>();
        try (var session = Pipeline.builder().build().openSession(new SessionOptions(1), output::add);
             var executor = WorkerThreads.executor("submit-", 1)) {
            var caller = new AtomicReference<Thread>();
            ReentrantLock lock = lockOf(session);
            Future<Boolean> attempt;
            lock.lock();
            try {
                attempt = executor.submit(() -> {
                    caller.set(Thread.currentThread());
                    return timed ? session.submit(OLD, Duration.ofSeconds(10)) : session.trySubmit(OLD);
                });
                long start = System.nanoTime();
                while (caller.get() == null || !lock.hasQueuedThread(caller.get())) {
                    if (System.nanoTime() - start > SECONDS.toNanos(3)) fail("submitter did not contend");
                    Thread.sleep(1);
                }
                session.interrupt();
            } finally { lock.unlock(); }
            assertFalse(attempt.get(3, SECONDS));
            assertTrue(session.trySubmit(NEW));
            session.finish();
            session.completion().get(3, SECONDS);
            assertEquals(List.of(NEW), output);
            assertEquals(1, session.metrics().rejected());
        }
    }

    @Test void capacityTimeoutLeavesTheQueueIntactAndAPreInterruptedCallerNeverSubmits() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        List<Frame> output = new ArrayList<>();
        Processor blocked = (frame, next) -> {
            started.countDown();
            release.await();
            next.accept(frame);
        };
        try (var session = Pipeline.builder().add(blocked).build().openSession(new SessionOptions(1), output::add)) {
            Thread.currentThread().interrupt();
            try { assertThrows(InterruptedException.class, () -> session.submit(OLD, Duration.ZERO)); }
            finally { Thread.interrupted(); }
            assertTrue(session.trySubmit(OLD));
            assertTrue(started.await(3, SECONDS));
            assertTrue(session.trySubmit(OLD));
            assertFalse(session.submit(NEW, Duration.ofMillis(25)));
            assertEquals(1, session.metrics().queueDepth());
            assertEquals(1, session.metrics().rejected());
            release.countDown();
            session.finish();
            session.completion().get(3, SECONDS);
            assertEquals(List.of(OLD, OLD), output);
        } finally { release.countDown(); }
    }

    @Test void interruptRejectsAllOldWaitersBeforeOpeningCapacityForTheNewTurn() throws Exception {
        int count = 8;
        var started = new CountDownLatch(1);
        List<Frame> output = new ArrayList<>();
        Processor blocked = (frame, next) -> {
            if (frame == OLD) {
                started.countDown();
                new CountDownLatch(1).await();
            }
            next.accept(frame);
        };
        try (var executor = WorkerThreads.executor("submit-", count);
             var session = Pipeline.builder().add(blocked).build().openSession(new SessionOptions(1), output::add)) {
            assertTrue(session.trySubmit(OLD));
            assertTrue(started.await(3, SECONDS));
            assertTrue(session.trySubmit(OLD));
            List<Future<Boolean>> waiters = new ArrayList<>();
            for (int i = 0; i < count; i++) waiters.add(parkProducer(session, executor, new AtomicReference<>()));
            session.interrupt();
            for (var waiter : waiters) assertFalse(waiter.get(3, SECONDS));
            assertTrue(session.submit(NEW, Duration.ofSeconds(1)));
            session.finish();
            session.completion().get(3, SECONDS);
            assertEquals(List.of(NEW), output);
            assertEquals(count, session.metrics().rejected());
            assertEquals(2, session.metrics().cancelled());
            assertEquals(1, session.metrics().processed());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"finish", "close", "failure"})
    void closingIntakeWakesEveryProducer(String action) throws Exception {
        int count = 8;
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Processor blocked = (frame, next) -> {
            started.countDown();
            release.await();
            if (action.equals("failure")) throw new IllegalStateException("broken stage");
        };
        try (var executor = WorkerThreads.executor("submit-", count);
             var session = Pipeline.builder().add(blocked).build().openSession(new SessionOptions(1), f -> {})) {
            assertTrue(session.trySubmit(OLD));
            assertTrue(started.await(3, SECONDS));
            assertTrue(session.trySubmit(OLD));
            List<Future<Boolean>> waiters = new ArrayList<>();
            for (int i = 0; i < count; i++) waiters.add(parkProducer(session, executor, new AtomicReference<>()));
            switch (action) {
                case "finish" -> session.finish();
                case "close" -> session.close();
                case "failure" -> release.countDown();
                default -> fail();
            }
            for (var waiter : waiters) assertFalse(waiter.get(3, SECONDS));
            assertEquals(count, session.metrics().rejected());
            release.countDown();
            if (action.equals("finish")) session.completion().get(3, SECONDS);
            else assertThrows(java.util.concurrent.ExecutionException.class, () -> session.completion().get(3, SECONDS));
        } finally { release.countDown(); }
    }

    @Test void callerInterruptionAfterSignalWinsDuringLockReacquisition() throws Exception {
        var started = new CountDownLatch(1);
        Processor blocked = (frame, next) -> {
            started.countDown();
            new CountDownLatch(1).await();
        };
        try (var executor = WorkerThreads.executor("submit-", 1);
             var session = Pipeline.builder().add(blocked).build().openSession(new SessionOptions(1), f -> {})) {
            assertTrue(session.trySubmit(OLD));
            assertTrue(started.await(3, SECONDS));
            assertTrue(session.trySubmit(OLD));
            var caller = new AtomicReference<Thread>();
            var waiter = parkProducer(session, executor, caller);
            ReentrantLock lock = lockOf(session);
            lock.lock();
            try {
                session.interrupt();
                assertTrue(lock.hasQueuedThread(caller.get()));
                caller.get().interrupt();
            } finally { lock.unlock(); }
            var error = assertThrows(java.util.concurrent.ExecutionException.class, () -> waiter.get(3, SECONDS));
            assertInstanceOf(InterruptedException.class, error.getCause());
            assertEquals(2, session.metrics().accepted());
            assertEquals(0, session.metrics().rejected());
            session.finish();
            session.completion().get(3, SECONDS);
        }
    }

    private static Future<Boolean> parkProducer(PipelineSession session, WorkerThreads.TaskExecutor executor,
                                                 AtomicReference<Thread> thread) throws Exception {
        var result = executor.submit(() -> {
            thread.set(Thread.currentThread());
            return session.submit(OLD, Duration.ofHours(1));
        });
        long started = System.nanoTime();
        while (thread.get() == null || thread.get().getState() != Thread.State.TIMED_WAITING) {
            if (result.isDone() || System.nanoTime() - started > SECONDS.toNanos(3)) fail("producer did not park");
            Thread.sleep(1);
        }
        return result;
    }

    private static ReentrantLock lockOf(PipelineSession session) throws Exception {
        var field = PipelineSession.class.getDeclaredField("lock");
        field.setAccessible(true);
        return (ReentrantLock) field.get(session);
    }
}
