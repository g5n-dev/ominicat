package io.ominicat.providers;

import static io.ominicat.providers.ProviderHttpTestSupport.scheduler;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.Frame;
import io.ominicat.core.Pipeline;
import io.ominicat.core.PipelineSession;
import io.ominicat.core.Processor;
import io.ominicat.core.SessionOptions;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class QueueDeadlineTest {
    private static final Frame FIRST = new Frame.Text("active");
    private static final Frame SECOND = new Frame.Text("waiting");
    private static final Frame THIRD = new Frame.Text("fresh");
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final List<Frame> started = new CopyOnWriteArrayList<>();
    private final List<Frame> delivered = new CopyOnWriteArrayList<>();

    @AfterEach void noTimersLeft() throws Exception {
        release.countDown();
        scheduler().submit(() -> {}).get(2, SECONDS);
        assertTrue(scheduler().getQueue().isEmpty());
    }

    @Test void waitRequiresAnExplicitQueueAndAValidMillisecondBudget() throws Exception {
        for (var factory : List.of(new SpeechFactory(), new ChatFactory(), new TranscriptionFactory())) {
            var options = new HashMap<>(Map.of("apiKeyEnv", "", "baseUrl", "http://127.0.0.1", "model", "test",
                    "providerQueueTimeoutMillis", "0"));
            try (var stage = factory.create(options)) {
                assertFalse(stage instanceof QueuedProvider);
            }
            options.put("providerQueueTimeoutMillis", "1");
            assertThrows(IllegalArgumentException.class, () -> factory.create(options));
            options.put("providerQueueCapacity", "1");
            for (String value : List.of("0", "1", "300000")) {
                options.put("providerQueueTimeoutMillis", value);
                try (var stage = factory.create(options)) {
                    assertInstanceOf(QueuedProvider.class, stage);
                }
            }
            for (String value : List.of("-1", "0.1", "300001")) {
                options.put("providerQueueTimeoutMillis", value);
                assertThrows(IllegalArgumentException.class, () -> factory.create(options));
            }
        }
    }

    private PipelineSession start(int millis) throws Exception {
        Processor task = (frame, output) -> {
            started.add(frame);
            if (frame.equals(FIRST)) {
                entered.countDown();
                assertTrue(release.await(5, SECONDS));
            }
            output.accept(frame);
        };
        var stage = new QueuedProvider(task, 1, millis);
        var session = Pipeline.builder().add(stage).build().openSession(new SessionOptions(8), delivered::add);
        try {
            assertTrue(session.trySubmit(FIRST));
            assertTrue(entered.await(3, SECONDS));
            assertTrue(scheduler().getQueue().isEmpty(), "the active call uses its own HTTP deadlines");
            return session;
        } catch (Exception | Error failure) {
            session.close();
            throw failure;
        }
    }

    private ScheduledFuture<?> enqueue(PipelineSession session) throws Exception {
        assertTrue(session.trySubmit(SECOND));
        var events = scheduler().getQueue();
        long until = System.nanoTime() + SECONDS.toNanos(2);
        while (events.peek() == null && System.nanoTime() - until < 0) MILLISECONDS.sleep(1);
        return assertInstanceOf(ScheduledFuture.class, events.peek());
    }

    @Test void localInputBehindARunningCallRetainsItsWaitDeadline() throws Exception {
        Processor task = (frame, ignored) -> {
            started.add(frame);
            entered.countDown();
            assertTrue(release.await(5, SECONDS));
        };
        var stage = QueuedProvider.wrap(task,
                Map.of("providerQueueCapacity", "1", "providerQueueTimeoutMillis", "350"), Frame.Audio.class);
        var pipeline = Pipeline.builder().add(stage).build();
        try (var session = pipeline.openSession(new SessionOptions(8), delivered::add)) {
            assertTrue(session.trySubmit(FIRST));
            assertTrue(entered.await(2, SECONDS));
            assertTrue(session.trySubmit(new Frame.Audio(java.nio.ByteBuffer.allocate(640), 16000, 1)));
            session.finish();
            var failure = assertThrows(ExecutionException.class, () -> session.completion().get(3, SECONDS));
            assertInstanceOf(TimeoutException.class, failure.getCause());
            assertEquals(List.of(FIRST), started);
            assertTrue(delivered.isEmpty());
        } finally { release.countDown(); }
    }

    @Test void activeWorkCanOutlastItsQueueBudgetAndTheNextFrameGetsANewClock() throws Exception {
        try (var session = start(300)) {
            scheduler().schedule(() -> {}, 320, MILLISECONDS).get(2, SECONDS);
            var pending = enqueue(session);
            release.countDown();
            session.finish();
            session.completion().get(3, SECONDS);
            assertTrue(pending.isCancelled());
            assertEquals(List.of(FIRST, SECOND), delivered);
        }
    }

    @Test void expirationWhileDrainingCancelsTheActiveCallAndDiscardsWaitingWork() throws Exception {
        try (var session = start(350)) {
            enqueue(session);
            session.finish();
            var error = assertThrows(ExecutionException.class, () -> session.completion().get(3, SECONDS));
            assertInstanceOf(TimeoutException.class, error.getCause());
            assertEquals(List.of(FIRST), started);
            assertTrue(delivered.isEmpty());
        }
    }

    @Test void lateTimerCannotAuthorizeAStartAfterTheDeadline() throws Exception {
        var held = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        try (var session = start(350)) {
            // The blocker itself can sit in the timer queue until the daemon
            // runs it. Submit it only after checking the active call's alarm.
            scheduler().execute(() -> {
                held.countDown();
                try { resume.await(6, SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            assertTrue(held.await(2, SECONDS));
            var event = enqueue(session);
            while (event.getDelay(MILLISECONDS) >= 0) MILLISECONDS.sleep(1);
            assertFalse(event.isDone());
            release.countDown();
            var error = assertThrows(ExecutionException.class, () -> session.completion().get(3, SECONDS));
            assertInstanceOf(TimeoutException.class, error.getCause());
            assertEquals(List.of(FIRST), started);
            assertTrue(event.isCancelled());
        } finally { resume.countDown(); }
    }

    @Test void interruptRemovesTheAlarmBeforeRunningReplacementWork() throws Exception {
        try (var session = start(300_000)) {
            var alarm = enqueue(session);
            session.interrupt();
            assertTrue(session.trySubmit(THIRD));
            session.finish();
            session.completion().get(3, SECONDS);
            assertTrue(alarm.isCancelled());
            assertEquals(List.of(FIRST, THIRD), started);
            assertEquals(List.of(THIRD), delivered);
        }
    }

    @Test void fullQueueReleasesBothWaitingAndRejectedTimers() throws Exception {
        try (var session = start(300_000)) {
            var alarm = enqueue(session);
            assertTrue(session.trySubmit(THIRD));
            var error = assertThrows(ExecutionException.class, () -> session.completion().get(3, SECONDS));
            assertInstanceOf(RejectedExecutionException.class, error.getCause());
            assertEquals(List.of(FIRST), started);
            assertTrue(alarm.isCancelled());
        }
    }

    @Test void noRequestCanOvertakeAnExpiredTurnWhileItsFailureIsBeingReported() throws Exception {
        var reporting = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var failures = new CopyOnWriteArrayList<Throwable>();
        var output = new AsyncEmitter() {
            @Override public void onCancel(AutoCloseable action) { }
            @Override public boolean tryEmit(Frame frame) { delivered.add(frame); return true; }
            @Override public void complete() { }
            @Override public boolean isCancelled() { return false; }
            @Override public void fail(Throwable failure) {
                failures.add(failure);
                reporting.countDown();
                try { finish.await(5, SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        };
        Processor provider = (frame, sink) -> {
            started.add(frame);
            if (frame.equals(FIRST)) {
                entered.countDown();
                assertTrue(release.await(5, SECONDS));
            }
            sink.accept(frame);
        };
        try (var stage = new QueuedProvider(provider, 2, 500)) {
            stage.processAsync(FIRST, output);
            assertTrue(entered.await(2, SECONDS));
            stage.processAsync(SECOND, output);
            // Hold the callback between the timer winning and the session
            // invalidating the other handles. The next frame still has time.
            assertTrue(reporting.await(2, SECONDS));
            stage.processAsync(THIRD, output);
            release.countDown();
            stage.onInterrupt(); // Drain the worker before inspecting the calls.
            assertEquals(List.of(FIRST), started);
            assertEquals(List.of(FIRST), delivered);
            finish.countDown();
            scheduler().submit(() -> {}).get(2, SECONDS);
            assertEquals(1, failures.size());
            assertInstanceOf(TimeoutException.class, failures.get(0));
            stage.processAsync(THIRD, output);
        } finally {
            release.countDown();
            finish.countDown();
        }
        assertEquals(List.of(FIRST, THIRD), started);
        assertEquals(List.of(FIRST, THIRD), delivered);
    }

    @Test void aRegistrationFailureCannotLeaveAnAlarmOrStartTheRequest() throws Exception {
        var output = new AsyncEmitter() {
            @Override public void onCancel(AutoCloseable action) { throw new IllegalStateException("closed"); }
            @Override public boolean tryEmit(Frame frame) { return org.junit.jupiter.api.Assertions.fail(); }
            @Override public boolean isCancelled() { return false; }
            @Override public void fail(Throwable failure) { org.junit.jupiter.api.Assertions.fail(failure); }
            @Override public void complete() { org.junit.jupiter.api.Assertions.fail(); }
        };
        try (var stage = new QueuedProvider((input, sink) -> started.add(input), 1, 300_000)) {
            assertThrows(IllegalStateException.class, () -> stage.processAsync(FIRST, output));
        }
        assertTrue(started.isEmpty());
    }
}
