package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(15)
class SessionDispatchScopeTest {
    private static final Frame FIRST = new Frame.Text("first");
    private static final Frame SECOND = new Frame.Text("second");

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anOldSinkCannotBorrowTheSameWorkersNextDispatch(boolean async) throws Exception {
        var expired = new AtomicReference<FrameSink>();
        var outputs = new ArrayList<Frame>();
        var pipeline = Pipeline.builder();
        if (async) pipeline.add((AsyncProcessor) (frame, emitter) -> {
            assertTrue(emitter.tryEmit(frame));
            emitter.complete();
        });
        pipeline.add((frame, next) -> {
            FrameSink previous = expired.getAndSet(next);
            if (previous != null) {
                assertNotSame(previous, next);
                assertThrows(IllegalStateException.class, () -> previous.accept(FIRST));
            }
            next.accept(frame);
            next.accept(frame);
        });
        try (var session = pipeline.build().openSession(new SessionOptions(4), outputs::add)) {
            assertTrue(session.trySubmit(FIRST));
            assertTrue(session.trySubmit(SECOND));
            session.finish();
            session.completion().get(3, SECONDS);
            assertEquals(List.of(FIRST, FIRST, SECOND, SECOND), outputs);
            assertThrows(IllegalStateException.class, () -> expired.get().accept(SECOND));
        }
    }

    @Test void anInterruptedDispatchCannotRegisterAnAsyncStageForTheNewTurn() throws Exception {
        var callbacks = new ArrayBlockingQueue<AsyncEmitter>(2);
        var entered = new CountDownLatch(1);
        var stale = new AtomicReference<Throwable>();
        var outputs = new ArrayList<Frame>();
        var pipeline = Pipeline.builder().add((frame, next) -> {
            if (frame == FIRST) {
                entered.countDown();
                try { new CountDownLatch(1).await(); }
                catch (InterruptedException interrupted) {
                    try { next.accept(frame); }
                    catch (Exception rejected) { stale.set(rejected); }
                }
            } else next.accept(frame);
        }).add((AsyncProcessor) (frame, emitter) -> {
            assertSame(SECOND, frame);
            callbacks.add(emitter);
        }).add((frame, next) -> next.accept(frame)).build();
        try (var session = pipeline.openSession(new SessionOptions(2), outputs::add)) {
            assertTrue(session.trySubmit(FIRST));
            assertTrue(entered.await(3, SECONDS));
            session.interrupt();
            assertTrue(session.trySubmit(SECOND));
            var callback = callbacks.poll(3, SECONDS);
            assertNotNull(callback);
            assertNotNull(stale.get());
            session.finish();
            assertTrue(callback.tryEmit(SECOND));
            callback.complete();
            session.completion().get(3, SECONDS);
            assertEquals(List.of(SECOND), outputs);
            assertTrue(callbacks.isEmpty());
            assertEquals(1, session.metrics().cancelled());
        }
    }
}
