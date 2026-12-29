package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The provider may complete on another thread while the worker is still obtaining its cancellation action. */
@Timeout(10)
class AsyncRegistrationRaceTest {
    enum Stop { INTERRUPT, CLOSE, SIBLING_FAILURE }

    @ParameterizedTest @EnumSource(Stop.class)
    void normalCompletionBeforeInvalidationSuppressesCancellation(Stop stop) throws Exception {
        exercise(stop, true);
    }

    @ParameterizedTest @EnumSource(Stop.class)
    void invalidationBeforeCompletionRunsCancellationExactlyOnceBeforeCleanup(Stop stop) throws Exception {
        exercise(stop, false);
    }

    private static void exercise(Stop stop, boolean completesFirst) throws Exception {
        var callbacks = new ArrayBlockingQueue<AsyncEmitter>(2);
        var register = new CompletableFuture<Void>();
        var registrations = new AtomicInteger();
        var events = new CopyOnWriteArrayList<String>();
        var failure = new IllegalStateException("synthetic sibling failure");
        var stage = new AsyncProcessor() {
            @Override public void processAsync(Frame frame, AsyncEmitter emitter) {
                callbacks.add(emitter);
                if (frame.equals(new Frame.Text("sibling"))) return;
                register.join(); // Preserve worker interruption until the registration window closes.
                emitter.onCancel(() -> events.add("cancel"));
                registrations.incrementAndGet();
            }
            @Override public void onInterrupt() { events.add("reset"); }
            @Override public void close() { events.add("close"); }
        };
        try (var session = Pipeline.builder().add(stage).build().openSession(new SessionOptions(2), frame -> fail())) {
            AsyncEmitter target;
            try {
                assertTrue(session.trySubmit(new Frame.Text("sibling")));
                var sibling = callbacks.poll(3, SECONDS);
                assertNotNull(sibling);
                assertTrue(session.trySubmit(new Frame.Text("target")));
                target = callbacks.poll(3, SECONDS);
                assertNotNull(target);
                if (completesFirst) target.complete();
                switch (stop) {
                    case INTERRUPT -> { session.interrupt(); session.finish(); }
                    case CLOSE -> session.close();
                    case SIBLING_FAILURE -> sibling.fail(failure);
                }
                target.complete();
                assertEquals(!completesFirst, target.isCancelled());
                assertFalse(target.tryEmit(new Frame.Text("late")));
            } finally {
                register.complete(null);
            }

            if (stop == Stop.INTERRUPT) session.completion().get(3, SECONDS);
            else {
                var cause = assertThrows(ExecutionException.class, () -> session.completion().get(3, SECONDS)).getCause();
                if (stop == Stop.CLOSE) assertInstanceOf(CancellationException.class, cause);
                else assertSame(failure, cause);
            }
            assertEquals(1, registrations.get());
            assertEquals(!completesFirst, target.isCancelled());
            List<String> expected = new java.util.ArrayList<>();
            if (!completesFirst) expected.add("cancel");
            if (stop == Stop.INTERRUPT) expected.add("reset");
            expected.add("close");
            assertEquals(expected, events);
        }
    }
}
