package io.ominicat.server;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(8)
class SessionDeadlineTest {
    @Test void overdueStageAndLateFinalResultFailEvenIfTheTimerThreadIsOccupied() throws Exception {
        var loop = new ScheduledThreadPoolExecutor(1);
        loop.setRemoveOnCancelPolicy(true);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try {
            loop.execute(() -> {
                entered.countDown();
                try { release.await(); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            });
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            var timeouts = new AtomicInteger();
            var between = new SessionDeadline(loop, 1, timeouts::incrementAndGet);
            var last = new SessionDeadline(loop, 1, timeouts::incrementAndGet);
            var success = new SessionDeadline(loop, 1, timeouts::incrementAndGet);
            success.check();
            success.complete();
            assertEquals(2, loop.getQueue().size());
            Thread.sleep(1100);
            assertEquals(0, timeouts.get());
            assertNull(SessionDeadline.firstExpired(success, null, null));
            assertSame(between, SessionDeadline.firstExpired(last, success, between));
            assertThrows(CancellationException.class, between::check);
            assertThrows(CancellationException.class, last::complete);
            assertEquals(2, timeouts.get());
            between.cancel();
            assertSame(last, SessionDeadline.firstExpired(between, last, success));
            last.cancel();
            assertNull(SessionDeadline.firstExpired(success, between, last));
            assertTrue(loop.getQueue().isEmpty());
        } finally {
            release.countDown();
            loop.shutdownNow();
            assertTrue(loop.awaitTermination(3, TimeUnit.SECONDS));
        }
    }
}
