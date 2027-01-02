package io.ominicat.providers;

import static io.ominicat.providers.ProviderHttpTestSupport.scheduler;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.Frame;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class AlarmRaceTest {
    @Test void aCancelledWakeupAlreadyWaitingForTheMonitorCannotReplaceTheNewAlarm() throws Exception {
        var timers = scheduler();
        Thread timer = timers.submit(Thread::currentThread).get(2, SECONDS);
        var failure = new AtomicReference<Throwable>();
        var output = new AsyncEmitter() {
            @Override public void onCancel(AutoCloseable action) { failUnexpected(); }
            @Override public boolean tryEmit(Frame frame) { return failUnexpected(); }
            @Override public boolean isCancelled() { return false; }
            @Override public void fail(Throwable cause) { failure.set(cause); }
            @Override public void complete() { failUnexpected(); }
            private boolean failUnexpected() { throw new AssertionError("unexpected output"); }
        };
        var queue = new QueueDeadline(MILLISECONDS.toNanos(800));
        QueueDeadline.Pending next;
        ScheduledFuture<?> replacement;
        synchronized (queue) {
            var first = queue.register(output);
            try {
                // Force the real callback to start before its future is cancelled.
                long until = System.nanoTime() + SECONDS.toNanos(3);
                while (timer.getState() != Thread.State.BLOCKED && System.nanoTime() - until < 0) {
                    MILLISECONDS.sleep(1);
                }
                assertEquals(Thread.State.BLOCKED, timer.getState());
                assertTrue(timers.getQueue().isEmpty());
            } finally {
                first.cancel();
            }
            next = queue.register(output);
            replacement = assertInstanceOf(ScheduledFuture.class, timers.getQueue().peek());
        }
        try {
            // A barrier behind the cancelled callback observes any stale reschedule.
            timers.submit(() -> {}).get(2, SECONDS);
            assertEquals(1, timers.getQueue().size());
            assertSame(replacement, timers.getQueue().peek());
            assertTrue(next.begin());
            assertTrue(replacement.isCancelled());
            assertNull(failure.get());
        } finally {
            next.cancel();
        }
        assertTrue(timers.getQueue().isEmpty());
    }
}
