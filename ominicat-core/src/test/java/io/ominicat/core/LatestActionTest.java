package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class LatestActionTest {
    private static final Frame INPUT = new Frame.Text("start");

    @Test void latestActionDoesNotNeedTheAdmissionLockToBePublished() throws Exception {
        var callbacks = new ArrayBlockingQueue<AsyncEmitter>(1);
        var register = new CompletableFuture<Void>();
        var published = new Semaphore(0);
        var releases = new AtomicInteger();
        AsyncProcessor stage = (frame, emitter) -> {
            callbacks.add(emitter);
            register.join();
            emitter.onCancel(releases::incrementAndGet);
            published.release();
        };
        try (var session = open(stage)) {
            assertTrue(session.trySubmit(INPUT));
            var handle = callbacks.poll(3, SECONDS);
            assertNotNull(handle);
            var field = PipelineSession.class.getDeclaredField("lock");
            assertTrue(field.trySetAccessible());
            var lock = (ReentrantLock) field.get(session);
            lock.lock();
            try {
                register.complete(null);
                assertTrue(published.tryAcquire(3, SECONDS), "registration waited for the admission lock");
                session.interrupt();
            } finally { lock.unlock(); }
            session.finish();
            session.completion().get(3, SECONDS);
            assertTrue(handle.isCancelled());
            assertEquals(1, releases.get());
        } finally { register.complete(null); }
    }

    @Test void completionRacingPublicationDoesNotLeaveAnActionForTheNextOperation() throws Exception {
        var callbacks = new ArrayBlockingQueue<AsyncEmitter>(1);
        var race = new CyclicBarrier(2);
        var published = new Semaphore(0);
        var releases = new AtomicInteger();
        AsyncProcessor stage = (frame, emitter) -> {
            callbacks.add(emitter);
            race.await(3, SECONDS);
            emitter.onCancel(releases::incrementAndGet);
            published.release();
        };
        try (var session = open(stage)) {
            var owner = PipelineSession.class.getDeclaredField("operations");
            assertTrue(owner.trySetAccessible());
            var action = owner.getType().getDeclaredField("latestAction");
            assertTrue(action.trySetAccessible());
            for (int i = 0; i < 1024; i++) {
                assertTrue(session.trySubmit(INPUT));
                var handle = callbacks.poll(3, SECONDS);
                assertNotNull(handle);
                race.await(3, SECONDS);
                handle.complete();
                assertTrue(published.tryAcquire(3, SECONDS));
                assertFalse(handle.isCancelled());
                assertNull(action.get(owner.get(session)), "completed callback retained an action");
            }
            session.interrupt();
            session.finish();
            session.completion().get(3, SECONDS);
            assertEquals(0, releases.get());
        }
    }

    private static PipelineSession open(AsyncProcessor stage) {
        return Pipeline.builder().add(stage).build().openSession(new SessionOptions(1), output -> fail());
    }
}
