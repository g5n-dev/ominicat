package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(12)
class CancellationResetTest {
    private static final Frame.Text FIRST = new Frame.Text("first");
    private static final Frame.Text REPLACEMENT = new Frame.Text("replacement");

    @Test void aSecondTurnInterruptCannotAbortTheOnlyReleaseOfTheFirstHandle() throws Exception {
        var events = new CopyOnWriteArrayList<String>();
        var gate = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        var registered = new CountDownLatch(1);
        var old = new AtomicReference<AsyncEmitter>();
        AsyncProcessor stage = new AsyncProcessor() {
            @Override public void processAsync(Frame frame, AsyncEmitter emitter) {
                if (frame == FIRST) {
                    old.set(emitter);
                    emitter.onCancel(() -> {
                        Thread.interrupted(); // Isolate a second interrupt from the initial wakeup.
                        entered.countDown();
                        assertTrue(gate.await(4, SECONDS));
                        events.add("released");
                    });
                    registered.countDown();
                } else {
                    assertSame(REPLACEMENT, frame);
                    events.add("replacement");
                    emitter.complete();
                }
            }
            @Override public void onInterrupt() { events.add("reset"); }
            @Override public void close() { events.add("closed"); }
        };
        try (var session = open(stage)) {
            try {
                assertTrue(session.trySubmit(FIRST));
                assertTrue(registered.await(3, SECONDS));
                session.interrupt();
                assertTrue(entered.await(3, SECONDS));
                assertTrue(session.trySubmit(new Frame.Text("superseded")));
                session.interrupt();
                assertTrue(session.trySubmit(REPLACEMENT));
                assertTrue(old.get().isCancelled());
                assertFalse(old.get().tryEmit(FIRST));
                session.finish();
            } finally { gate.countDown(); }
            session.completion().get(3, SECONDS);
            assertEquals(List.of("released", "reset", "replacement", "closed"), events);
        }
    }

    @Test void anInterruptLeftByOneReleaseCannotPoisonTheNextReleaseOrReset() throws Exception {
        var registered = new CountDownLatch(2);
        var calls = new AtomicInteger();
        var resets = new AtomicInteger();
        AsyncProcessor stage = new AsyncProcessor() {
            @Override public void processAsync(Frame frame, AsyncEmitter emitter) {
                emitter.onCancel(() -> {
                    assertFalse(Thread.currentThread().isInterrupted(), "stale interrupt in cancellation");
                    calls.incrementAndGet();
                    Thread.currentThread().interrupt();
                });
                registered.countDown();
            }
            @Override public void onInterrupt() {
                assertFalse(Thread.currentThread().isInterrupted(), "stale interrupt in reset");
                resets.incrementAndGet();
            }
        };
        try (var session = open(stage)) {
            assertTrue(session.trySubmit(FIRST));
            assertTrue(session.trySubmit(REPLACEMENT));
            assertTrue(registered.await(3, SECONDS));
            session.interrupt();
            session.finish();
            session.completion().get(3, SECONDS);
            assertEquals(2, calls.get());
            assertEquals(1, resets.get());
        }
    }

    @Test void aReleaseFailureCannotBeHiddenByANewerTurn() throws Exception {
        checkFailure(false);
    }

    @Test void aCloseThatWinsKeepsTheCancellationErrorAndTheStageError() throws Exception {
        checkFailure(true);
    }

    private static void checkFailure(boolean close) throws Exception {
        var fault = new IOException("failed release");
        var teardown = new IOException("failed teardown");
        var registered = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        var gate = new CountDownLatch(1);
        var cancels = new AtomicInteger();
        var resets = new AtomicInteger();
        var starts = new AtomicInteger();
        AsyncProcessor stage = new AsyncProcessor() {
            @Override public void processAsync(Frame frame, AsyncEmitter emitter) {
                if (starts.incrementAndGet() > 1) {
                    emitter.complete();
                    return;
                }
                emitter.onCancel(() -> {
                    cancels.incrementAndGet();
                    Thread.interrupted(); // Isolate the race with close or the next turn.
                    entered.countDown();
                    try { assertTrue(gate.await(4, SECONDS)); }
                    catch (InterruptedException ignored) { /* A resource close can also fail after interruption. */ }
                    throw fault;
                });
                registered.countDown();
            }
            @Override public void onInterrupt() { resets.incrementAndGet(); }
            @Override public void close() throws IOException { throw teardown; }
        };
        try (var session = open(stage)) {
            try {
                assertTrue(session.trySubmit(FIRST));
                assertTrue(registered.await(3, SECONDS));
                session.interrupt();
                assertTrue(entered.await(3, SECONDS));
                if (close) session.close();
                else {
                    session.interrupt();
                    assertTrue(session.trySubmit(REPLACEMENT));
                    session.finish();
                }
            } finally { gate.countDown(); }
            var failure = assertThrows(ExecutionException.class, () -> session.completion().get(3, SECONDS)).getCause();
            if (close) {
                assertInstanceOf(CancellationException.class, failure);
                assertArrayEquals(new Throwable[]{fault, teardown}, failure.getSuppressed());
            } else {
                assertSame(fault, failure);
                assertArrayEquals(new Throwable[]{teardown}, failure.getSuppressed());
            }
            assertEquals(1, starts.get());
            assertEquals(1, cancels.get());
            assertEquals(0, resets.get());
        }
    }

    private static PipelineSession open(AsyncProcessor stage) {
        return Pipeline.builder().add(stage).build().openSession(new SessionOptions(2), frame -> fail());
    }
}
