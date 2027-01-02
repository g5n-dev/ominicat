package io.ominicat.providers;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Pipeline;
import io.ominicat.core.PipelineSession;
import io.ominicat.core.Processor;
import io.ominicat.core.SessionOptions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class QueuedProviderTest {
    private static final Frame FIRST = new Frame.Text("first");
    private static final Frame SECOND = new Frame.Text("second");
    private static final Frame THIRD = new Frame.Text("third");

    private static PipelineSession session(QueuedProvider speech, int capacity, FrameSink output) {
        return Pipeline.builder().add(speech).build().openSession(new SessionOptions(capacity), output);
    }

    @Test void allHttpFactoriesRemainSynchronousUnlessExplicitlyQueued() throws Exception {
        var base = Map.of("apiKeyEnv", "", "baseUrl", "http://127.0.0.1", "model", "test");
        for (var factory : List.of(new SpeechFactory(), new TranscriptionFactory(), new ChatFactory())) {
            var options = new java.util.HashMap<>(base);
            for (String n : List.of("", "0", "1", "1024")) {
                if (!n.isEmpty()) options.put("providerQueueCapacity", n);
                try (var stage = factory.create(Map.copyOf(options))) {
                    assertEquals(n.equals("1") || n.equals("1024"), stage instanceof AsyncProcessor);
                }
            }
            for (String n : List.of("-1", "1025", "1.5")) {
                options.put("providerQueueCapacity", n);
                assertThrows(IllegalArgumentException.class, () -> factory.create(options));
            }
        }
    }

    @Test void oneRunningAndOneWaitingRejectTheThirdWithoutStartingDiscardedWork() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var inputs = new CopyOnWriteArrayList<Frame>();
        var task = new QueuedProvider((frame, output) -> {
            inputs.add(frame);
            started.countDown();
            try { new CountDownLatch(1).await(); }
            catch (InterruptedException stop) { interrupted.countDown(); throw stop; }
        }, 1, 0);
        try (var session = session(task, 8, ignored -> fail("no emission"))) {
            assertTrue(session.trySubmit(FIRST));
            assertTrue(started.await(3, SECONDS));
            assertTrue(session.trySubmit(SECOND));
            assertTrue(session.trySubmit(THIRD));
            var failure = assertThrows(ExecutionException.class, () -> session.completion().get(3, SECONDS));
            assertInstanceOf(RejectedExecutionException.class, failure.getCause());
            assertEquals(0, interrupted.getCount());
            assertEquals(List.of(FIRST), inputs);
        }
    }

    @Test void aFullContinuationQueueFailsInsteadOfLosingSamplesOrWaitingOnTheSessionWorker() throws Exception {
        var firstDelivered = new CountDownLatch(1);
        var task = new QueuedProvider((frame, output) -> {
            output.accept(frame);
            assertTrue(firstDelivered.await(3, SECONDS));
            output.accept(SECOND);
            output.accept(THIRD);
        }, 1, 0);
        var delivered = new CopyOnWriteArrayList<Frame>();
        try (var session = session(task, 1, frame -> {
            delivered.add(frame);
            firstDelivered.countDown();
            new CountDownLatch(1).await();
        })) {
            assertTrue(session.trySubmit(FIRST));
            var failure = assertThrows(ExecutionException.class, () -> session.completion().get(3, SECONDS));
            assertInstanceOf(RejectedExecutionException.class, failure.getCause());
            assertEquals(List.of(FIRST), delivered);
        }
    }

    @Test void resetJoinsTheOldCallBeforeClearingTextOrRunningReplacementWork() throws Exception {
        var started = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var reset = new AtomicBoolean();
        var returned = new AtomicBoolean();
        var old = new AtomicReference<Thread>();
        var latest = new AtomicReference<Thread>();
        var stage = new Processor() {
            @Override public void process(Frame input, FrameSink output) throws Exception {
                if (input.equals(FIRST)) {
                    old.set(Thread.currentThread());
                    started.countDown();
                    try { new CountDownLatch(1).await(); }
                    catch (InterruptedException expected) {
                        cancelled.countDown();
                        assertTrue(release.await(3, SECONDS));
                        output.accept(FIRST);
                    } finally { returned.set(true); }
                } else {
                    assertTrue(reset.get());
                    latest.set(Thread.currentThread());
                    output.accept(input);
                }
            }

            @Override public void onInterrupt() {
                assertTrue(returned.get());
                reset.set(true);
            }
        };
        var delivered = new CopyOnWriteArrayList<Frame>();
        try (var session = session(new QueuedProvider(stage, 4, 0), 8, delivered::add)) {
            assertTrue(session.trySubmit(FIRST));
            assertTrue(started.await(3, SECONDS));
            session.interrupt();
            assertTrue(session.trySubmit(SECOND));
            assertTrue(cancelled.await(3, SECONDS));
            assertFalse(reset.get());
            assertNull(latest.get());
            release.countDown();
            session.finish();
            session.completion().get(4, SECONDS);
            assertTrue(reset.get());
            assertNotSame(old.get(), latest.get());
            assertEquals(List.of(SECOND), delivered);
        } finally { release.countDown(); }
    }

    @Test void gracefulDrainWaitsForOrderedSpeechAndAnUpstreamMarker() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var finished = new AtomicBoolean();
        var stage = new Processor() {
            @Override public void process(Frame input, FrameSink output) throws Exception {
                started.countDown();
                assertTrue(release.await(3, SECONDS));
                output.accept(input);
            }
            @Override public void close() { finished.set(true); }
        };
        var delivered = new CopyOnWriteArrayList<Frame>();
        var end = new Frame.Control(Frame.Signal.END);
        try (var session = session(new QueuedProvider(stage, 4, 0), 8, delivered::add)) {
            assertTrue(session.trySubmit(FIRST));
            assertTrue(started.await(3, SECONDS));
            assertTrue(session.trySubmit(SECOND));
            assertTrue(session.trySubmit(end));
            session.finish();
            assertFalse(session.completion().isDone());
            release.countDown();
            session.completion().get(3, SECONDS);
            assertEquals(List.of(FIRST, SECOND, end), delivered);
            assertTrue(finished.get());
        } finally { release.countDown(); }
    }
}
