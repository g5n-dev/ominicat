package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class WorkerInitializationTest {
    private static final SessionOptions LIMIT = new SessionOptions(1);
    private static final Frame.Text TEXT = new Frame.Text("new");

    @Test void aTurnResetRetiresQueuedWorkWithoutAbortingSessionConstruction() throws Exception {
        var events = new CopyOnWriteArrayList<String>();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var owner = new AtomicReference<Thread>();
        var processor = new Processor() {
            @Override public void process(Frame frame, FrameSink next) throws Exception {
                assertSame(owner.get(), Thread.currentThread());
                events.add(((Frame.Text) frame).text());
                next.accept(frame);
            }
            @Override public void onInterrupt() { events.add("reset"); }
            @Override public void close() { events.add("close"); }
        };
        try (var session = PipelineSession.openOnWorker(() -> {
            owner.set(Thread.currentThread());
            entered.countDown();
            await(release);
            return Pipeline.builder().add(processor).build();
        }, LIMIT, frame -> events.add("output"))) {
            try {
                assertTrue(entered.await(3, SECONDS));
                assertNotSame(Thread.currentThread(), owner.get());
                assertTrue(session.trySubmit(new Frame.Text("old")));
                assertFalse(session.trySubmit(TEXT));
                session.interrupt();
                assertTrue(session.trySubmit(TEXT));
                session.finish();
                assertFalse(session.trySubmit(TEXT));
            } finally { release.countDown(); }
            session.completion().get(3, SECONDS);
            assertEquals(List.of("reset", "new", "output", "close"), events);
            var metrics = session.metrics();
            assertEquals(2, metrics.accepted());
            assertEquals(2, metrics.rejected());
            assertEquals(1, metrics.cancelled());
            assertEquals(1, metrics.processed());
        }
    }

    @Test void cancellationInterruptsTheFactoryAndClosesItsLateResultWithoutDispatch() throws Exception {
        var entered = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closes = new AtomicInteger();
        var session = PipelineSession.openOnWorker(() -> {
            entered.countDown();
            try { release.await(); }
            catch (InterruptedException expected) { stopped.countDown(); await(release); }
            return Pipeline.builder().add(new Processor() {
                @Override public void process(Frame frame, FrameSink next) { fail(); }
                @Override public void close() { closes.incrementAndGet(); }
            }).build();
        }, LIMIT, frame -> fail());
        try {
            assertTrue(entered.await(3, SECONDS));
            assertTrue(session.trySubmit(TEXT));
            session.close();
            assertTrue(stopped.await(3, SECONDS));
            assertFalse(session.completion().isDone());
            assertEquals(0, closes.get());
        } finally { release.countDown(); session.close(); }
        var failure = assertThrows(ExecutionException.class, () -> session.completion().get(3, SECONDS));
        assertInstanceOf(CancellationException.class, failure.getCause());
        assertEquals(1, closes.get());
        assertEquals(1, session.metrics().cancelled());
        assertEquals(0, session.metrics().processed());
    }

    @Test void factoryFailureCancelsEveryAcceptedFrameAndPublishesTheOriginalError() throws Exception {
        var expected = new IllegalStateException("fixture");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var session = PipelineSession.openOnWorker(() -> {
            entered.countDown();
            await(release);
            throw expected;
        }, LIMIT, frame -> fail())) {
            try {
                assertTrue(entered.await(3, SECONDS));
                assertTrue(session.trySubmit(TEXT));
                session.finish();
            } finally { release.countDown(); }
            assertSame(expected, assertThrows(ExecutionException.class, () -> session.completion().get(3, SECONDS)).getCause());
            assertEquals(1, session.metrics().cancelled());
            assertFalse(session.trySubmit(TEXT));
        }
    }

    @Test void cancelledAssemblyKeepsTheCleanupFailureOfAPartialPipeline() throws Exception {
        var entered = new CountDownLatch(1);
        var cancellation = new CancellationException("partial assembly");
        var cleanup = new IllegalStateException("close failed");
        try (var session = PipelineSession.openOnWorker(() -> {
            entered.countDown();
            try { new CountDownLatch(1).await(5, SECONDS); }
            catch (InterruptedException interrupted) {
                cancellation.addSuppressed(cleanup);
                throw cancellation;
            }
            throw new AssertionError("close never interrupted construction");
        }, LIMIT, frame -> fail())) {
            assertTrue(entered.await(3, SECONDS));
            session.close();
            var failure = assertThrows(ExecutionException.class, () -> session.completion().get(3, SECONDS)).getCause();
            assertInstanceOf(CancellationException.class, failure);
            assertArrayEquals(new Throwable[]{cancellation}, failure.getSuppressed());
            assertArrayEquals(new Throwable[]{cleanup}, cancellation.getSuppressed());
        }
    }

    @Test void rejectedOwnershipCannotCloseOrMutateAnotherSession() throws Exception {
        var received = new CopyOnWriteArrayList<Frame>();
        var shared = Pipeline.builder().build();
        try (var active = shared.openSession(LIMIT, received::add);
             var other = PipelineSession.openOnWorker(() -> shared, LIMIT, frame -> fail())) {
            assertInstanceOf(IllegalStateException.class,
                    assertThrows(ExecutionException.class, () -> other.completion().get(3, SECONDS)).getCause());
            assertTrue(active.trySubmit(TEXT));
            active.finish();
            active.completion().get(3, SECONDS);
            assertEquals(List.of(TEXT), received);
        }
    }

    @Test void initializerIsReleasedBeforeTheFirstAsynchronousDispatch() throws Exception {
        var current = new AtomicReference<PipelineSession>();
        var release = new CountDownLatch(1);
        var output = new CopyOnWriteArrayList<Frame>();
        AsyncProcessor async = (frame, emitter) -> {
            var field = PipelineSession.class.getDeclaredField("initializer");
            assertTrue(field.trySetAccessible());
            assertNull(field.get(current.get()));
            assertTrue(emitter.tryEmit(frame));
            emitter.complete();
        };
        try (var session = PipelineSession.openOnWorker(() -> {
            await(release);
            return Pipeline.builder().add(async).build();
        }, LIMIT, output::add)) {
            current.set(session);
            assertTrue(session.trySubmit(TEXT));
            session.finish();
            release.countDown();
            session.completion().get(3, SECONDS);
            assertEquals(List.of(TEXT), output);
        } finally { release.countDown(); }
    }

    @Test void parametersAreValidatedBeforeStartingAndNullResultsFailCompletion() throws Exception {
        Supplier<Pipeline> unused = () -> fail();
        assertThrows(NullPointerException.class, () -> PipelineSession.openOnWorker(null, LIMIT, frame -> {}));
        assertThrows(NullPointerException.class, () -> PipelineSession.openOnWorker(unused, null, frame -> {}));
        assertThrows(NullPointerException.class, () -> PipelineSession.openOnWorker(unused, LIMIT, null));
        try (var session = PipelineSession.openOnWorker(() -> null, LIMIT, frame -> fail())) {
            assertInstanceOf(NullPointerException.class, assertThrows(ExecutionException.class,
                    () -> session.completion().get(3, SECONDS)).getCause());
        }
    }

    private static void await(CountDownLatch release) {
        try { assertTrue(release.await(5, SECONDS)); }
        catch (InterruptedException failure) { throw new AssertionError("unexpected interruption", failure); }
    }
}
