package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@Timeout(20)
final class RetiredSessionStorageTest {
    enum Stop { DRAIN, CLOSE, FAIL }

    @ParameterizedTest @EnumSource(Stop.class)
    void completionReleasesPagesWhileMetricsAndRetiredHandlesRemainUsable(Stop stop) throws Exception {
        int capacity = 65537;
        Frame start = new Frame.Text("start");
        Frame next = new Frame.Text("pending");
        var handle = new AtomicReference<AsyncEmitter>();
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var full = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var outputs = new AtomicInteger();
        AsyncProcessor stage = (frame, callback) -> {
            if (frame == start) {
                handle.set(callback);
                entered.countDown();
                assertTrue(resume.await(5, SECONDS));
                for (int i = 1; i < capacity; i++) assertTrue(callback.tryEmit(next));
                full.countDown();
                assertTrue(finish.await(5, SECONDS));
            }
            callback.complete();
        };
        try (var session = Pipeline.builder().add(stage).build().openSession(
                new SessionOptions(capacity), frame -> { assertSame(next, frame); outputs.incrementAndGet(); })) {
            assertTrue(session.trySubmit(start));
            assertTrue(entered.await(5, SECONDS));
            assertTrue(session.trySubmit(next));
            resume.countDown();
            assertTrue(full.await(5, SECONDS));
            assertEquals(capacity, session.metrics().queueDepth());
            var queue = field(session, "queue");
            assertEquals(65536, ((Frame[]) field(queue, "frames")).length);
            assertEquals(65536, ((int[]) field(queue, "stages")).length);
            var pages = (Object[]) field(queue, "overflow");
            assertEquals(1, pages.length);
            assertEquals(1, ((Frame[]) field(pages[0], "frames")).length);
            assertEquals(1, ((int[]) field(pages[0], "stages")).length);
            var callback = handle.get();
            var released = session.completion().handle((ignored, cause) -> {
                assertReleased(session);
                return true;
            });
            var failure = new IllegalArgumentException("expected");
            switch (stop) {
                case DRAIN -> {
                    session.finish();
                    finish.countDown();
                    session.completion().get(5, SECONDS);
                }
                case CLOSE -> {
                    session.close();
                    var closed = assertThrows(ExecutionException.class, () -> session.completion().get(5, SECONDS));
                    assertInstanceOf(CancellationException.class, closed.getCause());
                }
                case FAIL -> {
                    callback.fail(failure);
                    assertSame(failure, assertThrows(ExecutionException.class,
                            () -> session.completion().get(5, SECONDS)).getCause());
                }
            }
            assertTrue(released.get(5, SECONDS));
            assertEquals(stop == Stop.DRAIN ? capacity - 1 : 0, outputs.get());
            assertEquals(stop != Stop.DRAIN, callback.isCancelled());
            assertFalse(callback.tryEmit(next));
            callback.fail(failure);
            callback.complete();
            session.close();
            session.interrupt();
            assertFalse(session.trySubmit(next));
            var stats = session.metrics();
            assertEquals(0, stats.queueDepth());
            assertEquals(2, stats.rejected());
            assertEquals(capacity + 1, stats.accepted());
            assertEquals(stats.accepted(), stats.processed() + stats.cancelled() + stats.failed());
        } finally {
            resume.countDown();
            finish.countDown();
        }
    }

    @Test void cleanupReleasesTheCallbackBatchEvenIfAReleaseFails() throws Exception {
        var registered = new CountDownLatch(1);
        var released = new AtomicInteger();
        var failure = new IllegalStateException("expected");
        AsyncProcessor stage = (frame, callback) -> {
            callback.onCancel(() -> { released.incrementAndGet(); throw failure; });
            registered.countDown();
        };
        try (var session = Pipeline.builder().add(stage).build().openSession(
                new SessionOptions(1), frame -> fail("unexpected reply"))) {
            assertTrue(session.trySubmit(new Frame.Text("work")));
            assertTrue(registered.await(5, SECONDS));
            session.interrupt();
            var result = assertThrows(ExecutionException.class, () -> session.completion().get(5, SECONDS));
            assertSame(failure, result.getCause());
            assertEquals(1, released.get());
            assertReleased(session);
        }
    }

    private static void assertReleased(PipelineSession session) {
        var queue = field(session, "queue");
        assertEquals(0, ((Frame[]) field(queue, "frames")).length);
        assertNull(field(queue, "stages"));
        assertNull(field(queue, "overflow"));
        assertNull(field(session, "operations"));
    }

    private static Object field(Object owner, String name) {
        return assertDoesNotThrow(() -> {
            var field = owner.getClass().getDeclaredField(name);
            assertTrue(field.trySetAccessible());
            return field.get(owner);
        });
    }
}
