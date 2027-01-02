package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(12)
class CancellationBatchTest {
    @Test void anotherInterruptDuringReleaseCannotReorderOrRepeatTheBatch() throws Exception {
        int size = 512;
        var registered = new CountDownLatch(size);
        var first = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var callbacks = new ArrayList<AsyncEmitter>();
        var resets = new AtomicInteger();
        var released = new AtomicInteger();
        var old = new Frame.Text("old");
        var fresh = new Frame.Text("fresh");
        var output = new ArrayList<Frame>();
        var stage = new AsyncProcessor() {
            @Override public void processAsync(Frame frame, AsyncEmitter emitter) {
                if (frame == fresh) {
                    assertEquals(1, resets.get());
                    assertTrue(emitter.tryEmit(frame));
                    emitter.complete();
                    return;
                }
                Thread worker = Thread.currentThread();
                int index = callbacks.size();
                callbacks.add(emitter);
                emitter.onCancel(() -> {
                    assertSame(worker, Thread.currentThread());
                    assertFalse(worker.isInterrupted());
                    assertEquals(index, released.getAndIncrement());
                    if (index == 0) {
                        first.countDown();
                        assertTrue(proceed.await(5, SECONDS));
                    }
                    // Each action and the reset must start without a stale interrupt.
                    worker.interrupt();
                });
                registered.countDown();
            }

            @Override public void onInterrupt() {
                assertFalse(Thread.currentThread().isInterrupted());
                assertEquals(size, released.get());
                resets.incrementAndGet();
            }
        };
        try (var session = Pipeline.builder().add(stage).build().openSession(new SessionOptions(size), output::add)) {
            for (int i = 0; i < size; i++) assertTrue(session.trySubmit(old));
            assertTrue(registered.await(3, SECONDS));
            session.interrupt();
            try {
                assertTrue(first.await(3, SECONDS));
                assertTrue(callbacks.stream().allMatch(AsyncEmitter::isCancelled));
                for (int i = 0; i < 12; i++) session.interrupt();
                assertTrue(session.trySubmit(fresh));
                session.finish();
            } finally { proceed.countDown(); }
            session.completion().get(3, SECONDS);
            assertEquals(1, resets.get());
            assertEquals(size, released.get());
            assertEquals(List.of(fresh), output);
        } finally { proceed.countDown(); }
    }

    @Test void failureKeepsReleaseOrderSkipsCompletedCallsAndStillClosesTheProcessor() throws Exception {
        var first = new IOException("first");
        var other = new IOException("other");
        var cleanup = new IOException("cleanup");
        var actions = new ArrayList<Integer>();
        var ready = new CountDownLatch(5);
        var stage = new AsyncProcessor() {
            private int next;

            @Override public void processAsync(Frame frame, AsyncEmitter emitter) {
                int index = next++;
                emitter.onCancel(() -> {
                    actions.add(index);
                    if (index == 0 || index == 2) throw first;
                    if (index == 3) throw other;
                });
                if (index == 1) emitter.complete();
                ready.countDown();
            }

            @Override public void onInterrupt() { fail("a failed release cannot start the next turn"); }
            @Override public void close() throws IOException { actions.add(5); throw cleanup; }
        };
        try (var session = Pipeline.builder().add(stage).build().openSession(new SessionOptions(5),
                ignored -> fail("no output expected"))) {
            for (int i = 0; i < 5; i++) assertTrue(session.trySubmit(new Frame.Text("hold")));
            assertTrue(ready.await(3, SECONDS));
            session.interrupt();
            var error = assertThrows(ExecutionException.class, () -> session.completion().get(3, SECONDS));
            assertSame(first, error.getCause());
            assertArrayEquals(new Throwable[]{other, cleanup}, first.getSuppressed());
            assertEquals(List.of(0, 2, 3, 4, 5), actions);
        }
    }
}
