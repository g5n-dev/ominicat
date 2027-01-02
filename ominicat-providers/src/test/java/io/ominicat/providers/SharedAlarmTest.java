package io.ominicat.providers;

import static io.ominicat.providers.ProviderHttpTestSupport.scheduler;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import io.ominicat.core.Pipeline;
import io.ominicat.core.PipelineSession;
import io.ominicat.core.Processor;
import io.ominicat.core.SessionOptions;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class SharedAlarmTest {
    private static final Frame ACTIVE = new Frame.Text("held");
    private static final Frame FRESH = new Frame.Text("replacement");
    private static final Frame MARK = new Frame.Text("marker");
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch blocked = new CountDownLatch(1);
    private final CountDownLatch queued = new CountDownLatch(1);
    private final List<Frame> started = new CopyOnWriteArrayList<>();
    private final List<Frame> delivered = new CopyOnWriteArrayList<>();

    @AfterEach void idle() throws Exception {
        release.countDown();
        blocked.countDown();
        scheduler().submit(() -> {}).get(2, SECONDS);
        assertTrue(scheduler().getQueue().isEmpty());
    }

    private PipelineSession start(int millis) throws Exception {
        Processor target = (frame, output) -> {
            started.add(frame);
            if (frame == ACTIVE) {
                entered.countDown();
                assertTrue(release.await(8, SECONDS));
            } else if (frame != FRESH) {
                assertTrue(blocked.await(8, SECONDS));
            }
            output.accept(frame);
        };
        Processor barrier = (frame, output) -> {
            if (frame == MARK) queued.countDown();
            else output.accept(frame);
        };
        var stage = new QueuedProvider(target, 512, millis);
        var session = Pipeline.builder().add(barrier).add(stage).build()
                .openSession(new SessionOptions(1024), delivered::add);
        assertTrue(session.trySubmit(ACTIVE));
        assertTrue(entered.await(3, SECONDS));
        return session;
    }

    @Test void aBurstHasOnePendingAlarmAndResetRetiresItBeforeReplacement() throws Exception {
        try (var session = start(300_000)) {
            for (int i = 0; i < 512; i++) assertTrue(session.trySubmit(new Frame.Text("part-" + i)));
            assertTrue(session.trySubmit(MARK));
            assertTrue(queued.await(3, SECONDS));
            var events = scheduler().getQueue();
            assertEquals(1, events.size());
            var alarm = assertInstanceOf(ScheduledFuture.class, events.peek());
            session.interrupt();
            assertTrue(session.trySubmit(FRESH));
            session.finish();
            session.completion().get(4, SECONDS);
            assertTrue(alarm.isCancelled());
            assertEquals(List.of(ACTIVE, FRESH), started);
            assertEquals(List.of(FRESH), delivered);
        }
    }

    @Test void aWakeupForAnEarlierFrameCannotShortenOrRestartTheNextBudget() throws Exception {
        int wait = 1200;
        try (var session = start(wait)) {
            var next = new Frame.Text("next");
            assertTrue(session.trySubmit(next));
            var events = scheduler().getQueue();
            long until = System.nanoTime() + SECONDS.toNanos(2);
            while (events.peek() == null && System.nanoTime() - until < 0) MILLISECONDS.sleep(1);
            var alarm = assertInstanceOf(ScheduledFuture.class, events.peek());
            while (alarm.getDelay(MILLISECONDS) > wait / 2) MILLISECONDS.sleep(2);
            long sent = System.nanoTime();
            assertTrue(session.trySubmit(new Frame.Text("last")));
            assertTrue(session.trySubmit(MARK));
            assertTrue(queued.await(2, SECONDS));
            release.countDown();
            session.finish();
            var failure = assertThrows(ExecutionException.class, () -> session.completion().get(4, SECONDS));
            assertInstanceOf(TimeoutException.class, failure.getCause());
            assertTrue(System.nanoTime() - sent >= MILLISECONDS.toNanos(wait));
            assertEquals(List.of(ACTIVE, next), started);
            assertEquals(List.of(ACTIVE), delivered);
        }
    }
}
