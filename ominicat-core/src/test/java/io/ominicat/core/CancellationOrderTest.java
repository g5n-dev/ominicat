package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class CancellationOrderTest {
    @Test void registrationCannotCrossWorkerCallsOrReopenInsideACancellation() throws Exception {
        var ready = new ArrayBlockingQueue<AsyncEmitter>(2);
        var calls = new AtomicInteger();
        var released = new AtomicInteger();
        var stage = new AsyncProcessor() {
            private AsyncEmitter previous;

            @Override public void processAsync(Frame input, AsyncEmitter current) {
                if (calls.getAndIncrement() == 0) {
                    previous = current;
                } else {
                    assertThrows(IllegalStateException.class, () -> previous.onCancel(() -> fail()));
                    current.onCancel(() -> {
                        assertThrows(IllegalStateException.class, () -> previous.onCancel(() -> fail()));
                        released.incrementAndGet();
                    });
                }
                ready.add(current);
            }
        };
        try (var session = Pipeline.builder().add(stage).build().openSession(new SessionOptions(2), out -> fail())) {
            assertTrue(session.trySubmit(new Frame.Text("first")));
            var first = ready.poll(3, SECONDS);
            assertNotNull(first);
            assertTrue(session.trySubmit(new Frame.Text("second")));
            var second = ready.poll(3, SECONDS);
            assertNotNull(second);
            session.interrupt();
            session.finish();
            session.completion().get(3, SECONDS);
            assertTrue(first.isCancelled());
            assertTrue(second.isCancelled());
            assertEquals(1, released.get());
        }
    }

    @Test void repeatedInterruptDuringFirstReleasePreservesTheRestAndRunsOneReset() throws Exception {
        var registered = new CountDownLatch(3);
        var first = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var events = new ArrayList<String>();
        var stage = new AsyncProcessor() {
            @Override public void processAsync(Frame input, AsyncEmitter emitter) {
                String id = ((Frame.Text) input).text();
                if ("replacement".equals(id)) {
                    events.add(id);
                    emitter.complete();
                    return;
                }
                emitter.onCancel(() -> {
                    assertFalse(Thread.currentThread().isInterrupted());
                    if ("a".equals(id)) {
                        first.countDown();
                        assertTrue(resume.await(3, SECONDS));
                    }
                    events.add(id);
                    Thread.currentThread().interrupt();
                });
                registered.countDown();
            }

            @Override public void onInterrupt() {
                assertFalse(Thread.currentThread().isInterrupted());
                events.add("reset");
            }
        };
        try (var session = Pipeline.builder().add(stage).build().openSession(new SessionOptions(3), out -> fail())) {
            try {
                for (String id : List.of("a", "b", "c")) assertTrue(session.trySubmit(new Frame.Text(id)));
                assertTrue(registered.await(3, SECONDS));
                session.interrupt();
                assertTrue(first.await(3, SECONDS));
                session.interrupt();
                session.interrupt();
                assertTrue(session.trySubmit(new Frame.Text("replacement")));
                session.finish();
            } finally { resume.countDown(); }
            session.completion().get(3, SECONDS);
            assertEquals(List.of("a", "b", "c", "reset", "replacement"), events);
        }
    }

    @Test void everyActionRunsAndFailureOrderSurvivesConcurrentClose() throws Exception {
        var registered = new CountDownLatch(3);
        var first = new CountDownLatch(1);
        var firstError = new IOException("one");
        var secondError = new IOException("two");
        var events = new ArrayList<String>();
        var stage = new AsyncProcessor() {
            @Override public void processAsync(Frame input, AsyncEmitter emitter) {
                String id = ((Frame.Text) input).text();
                emitter.onCancel(() -> {
                    assertFalse(Thread.currentThread().isInterrupted());
                    events.add(id);
                    if ("a".equals(id)) {
                        first.countDown();
                        assertThrows(InterruptedException.class, () -> new CountDownLatch(1).await(3, SECONDS));
                        Thread.currentThread().interrupt();
                        throw firstError;
                    }
                    if ("b".equals(id)) throw secondError;
                });
                registered.countDown();
            }

            @Override public void close() {
                assertFalse(Thread.currentThread().isInterrupted());
                events.add("close");
            }
        };
        try (var session = Pipeline.builder().add(stage).build().openSession(new SessionOptions(3), out -> fail())) {
            for (String id : List.of("a", "b", "c")) assertTrue(session.trySubmit(new Frame.Text(id)));
            assertTrue(registered.await(3, SECONDS));
            session.interrupt();
            assertTrue(first.await(3, SECONDS));
            session.close();
            var result = assertThrows(ExecutionException.class, () -> session.completion().get(3, SECONDS));
            assertInstanceOf(java.util.concurrent.CancellationException.class, result.getCause());
            assertArrayEquals(new Throwable[]{firstError}, result.getCause().getSuppressed());
            assertArrayEquals(new Throwable[]{secondError}, firstError.getSuppressed());
            assertEquals(List.of("a", "b", "c", "close"), events);
        }
    }
}
