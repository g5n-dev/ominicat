package io.ominicat.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class SessionOutputScopeTest {
    @Test void emptyAndSynchronousPipelinesExposeScopeOnlyOnTheDispatchWorker() throws Exception {
        for (boolean withStage : new boolean[]{false, true}) {
            AtomicReference<PipelineSession> owner = new AtomicReference<>();
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicInteger closes = new AtomicInteger();
            Pipeline.Builder builder = Pipeline.builder();
            if (withStage) builder.add(new Processor() {
                @Override public void process(Frame frame, FrameSink next) throws Exception {
                    assertTrue(owner.get().isCurrentOutput());
                    next.accept(frame);
                }
                @Override public void close() {
                    assertFalse(owner.get().isCurrentOutput());
                    closes.incrementAndGet();
                }
            });
            Frame input = new Frame.Text("request");
            PipelineSession session = builder.build().openSession(new SessionOptions(2), frame -> {
                assertSame(input, frame);
                assertTrue(owner.get().isCurrentOutput());
                entered.countDown();
                assertTrue(release.await(3, TimeUnit.SECONDS));
                assertTrue(owner.get().isCurrentOutput());
            });
            owner.set(session);
            var callback = session.completion().thenRun(() -> assertFalse(session.isCurrentOutput()));
            try {
                assertFalse(session.isCurrentOutput());
                assertTrue(session.trySubmit(input));
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertFalse(session.isCurrentOutput(), "a different thread must not borrow the active worker scope");
                session.finish();
                release.countDown();
                callback.get(3, TimeUnit.SECONDS);
                assertFalse(session.isCurrentOutput());
                assertEquals(withStage ? 1 : 0, closes.get());
            } finally {
                release.countDown();
                session.close();
            }
        }
    }

    @Test void asyncContinuationsCarryTheirGenerationIntoOutputAndResetHasNoDispatchScope() throws Exception {
        AtomicReference<PipelineSession> owner = new AtomicReference<>();
        ArrayBlockingQueue<AsyncEmitter> callbacks = new ArrayBlockingQueue<>(2);
        CountDownLatch oldOutputEntered = new CountDownLatch(1);
        CountDownLatch releaseOldOutput = new CountDownLatch(1);
        AtomicReference<Boolean> oldScopeAfterInterrupt = new AtomicReference<>();
        AtomicInteger resets = new AtomicInteger();
        AtomicInteger cancellations = new AtomicInteger();
        List<Frame> delivered = new ArrayList<>();
        AsyncProcessor source = new AsyncProcessor() {
            @Override public void processAsync(Frame frame, AsyncEmitter emitter) {
                assertTrue(owner.get().isCurrentOutput());
                if (frame.equals(new Frame.Text("new-request"))) assertEquals(1, resets.get());
                emitter.onCancel(() -> {
                    assertFalse(owner.get().isCurrentOutput());
                    cancellations.incrementAndGet();
                });
                callbacks.add(emitter);
            }
            @Override public void onInterrupt() {
                assertFalse(owner.get().isCurrentOutput());
                resets.incrementAndGet();
            }
            @Override public void close() { assertFalse(owner.get().isCurrentOutput()); }
        };
        PipelineSession session = Pipeline.builder().add(source).add((frame, next) -> {
            assertTrue(owner.get().isCurrentOutput());
            next.accept(frame);
        }).build().openSession(new SessionOptions(4), frame -> {
            assertTrue(owner.get().isCurrentOutput());
            if (frame.equals(new Frame.Text("old-output"))) {
                oldOutputEntered.countDown();
                awaitIgnoringInterrupt(releaseOldOutput);
                // Old-generation processor errors are intentionally ignored by the runtime;
                // publish this observation so the test thread independently checks it.
                oldScopeAfterInterrupt.set(owner.get().isCurrentOutput());
            } else delivered.add(frame);
        });
        owner.set(session);
        var completionCallback = session.completion().thenRun(() -> assertFalse(session.isCurrentOutput()));
        try {
            assertTrue(session.trySubmit(new Frame.Text("old-request")));
            AsyncEmitter old = callbacks.poll(3, TimeUnit.SECONDS);
            assertNotNull(old);
            assertFalse(session.isCurrentOutput(), "provider callbacks are not worker dispatch");
            assertTrue(old.tryEmit(new Frame.Text("old-output")));
            assertTrue(oldOutputEntered.await(3, TimeUnit.SECONDS));
            session.interrupt();
            assertFalse(old.tryEmit(new Frame.Text("stale-output")));
            assertTrue(session.trySubmit(new Frame.Text("new-request")));
            releaseOldOutput.countDown();
            AsyncEmitter current = callbacks.poll(3, TimeUnit.SECONDS);
            assertNotNull(current);
            assertEquals(Boolean.FALSE, oldScopeAfterInterrupt.get(),
                    "an entered old-generation callback is no longer current");
            assertFalse(session.isCurrentOutput());
            assertTrue(current.tryEmit(new Frame.Text("fresh-output")));
            current.complete();
            old.complete();
            session.finish();
            completionCallback.get(3, TimeUnit.SECONDS);
            assertEquals(List.of(new Frame.Text("fresh-output")), delivered);
            assertEquals(1, cancellations.get());
            assertEquals(1, resets.get());
            assertFalse(session.isCurrentOutput());
            assertFalse(current.tryEmit(new Frame.Text("after-completion")));
        } finally {
            releaseOldOutput.countDown();
            session.close();
        }
    }

    @Test void outputFailureClearsScopeBeforeCleanupAndExceptionalCompletion() throws Exception {
        AtomicReference<PipelineSession> owner = new AtomicReference<>();
        AtomicInteger closes = new AtomicInteger();
        IOException failure = new IOException("synthetic output failure");
        PipelineSession session = Pipeline.builder().add(new Processor() {
            @Override public void process(Frame frame, FrameSink next) throws Exception { next.accept(frame); }
            @Override public void close() {
                assertFalse(owner.get().isCurrentOutput());
                closes.incrementAndGet();
            }
        }).build().openSession(new SessionOptions(1), frame -> {
            assertTrue(owner.get().isCurrentOutput());
            throw failure;
        });
        owner.set(session);
        var callback = session.completion().handle((ignored, error) -> {
            assertFalse(session.isCurrentOutput());
            return error;
        });
        try {
            assertTrue(session.trySubmit(new Frame.Text("request")));
            ExecutionException error = assertThrows(ExecutionException.class,
                    () -> session.completion().get(3, TimeUnit.SECONDS));
            assertSame(failure, error.getCause());
            assertNotNull(callback.get(3, TimeUnit.SECONDS));
            assertEquals(1, closes.get());
            assertFalse(session.isCurrentOutput());
        } finally { session.close(); }
    }

    private static void awaitIgnoringInterrupt(CountDownLatch latch) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        boolean interrupted = false;
        try {
            while (true) {
                long remaining = deadline - System.nanoTime();
                assertTrue(remaining > 0, "test callback was not released");
                try {
                    assertTrue(latch.await(remaining, TimeUnit.NANOSECONDS));
                    return;
                } catch (InterruptedException expected) { interrupted = true; }
            }
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
}
