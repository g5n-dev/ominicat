package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class TimedHandoffTest {
    private record Item(int writer, int number) implements Frame {}

    @Test void sustainedContentionCanReturnToIdleAndHandleANewTurn() throws Exception {
        int writers = 16;
        int items = 256;
        var received = new int[writers];
        var full = new CountDownLatch(1);
        var start = new CountDownLatch(1);
        var finished = new CountDownLatch(writers * items);
        var boundary = new ArrayBlockingQueue<Frame>(2);
        Frame initiate = new Frame.Text("start");
        Frame replacement = new Frame.Text("new");
        Frame reset = new Frame.Control(Frame.Signal.INTERRUPT);
        var stage = new Processor() {
            @Override public void process(Frame frame, FrameSink next) throws Exception {
                if (frame == initiate) {
                    full.countDown();
                    assertTrue(start.await(5, SECONDS));
                } else next.accept(frame);
            }

            @Override public void onInterrupt() { boundary.add(reset); }
        };
        try (var tasks = WorkerThreads.executor("handoff-test-", writers);
             var session = Pipeline.builder().add(stage).build().openSession(new SessionOptions(1), frame -> {
                 assertFalse(Thread.currentThread().isInterrupted());
                 if (frame instanceof Item item) {
                     assertEquals(received[item.writer()]++, item.number());
                     finished.countDown();
                 } else boundary.add(frame);
             })) {
            assertTrue(session.trySubmit(initiate));
            assertTrue(full.await(5, SECONDS));
            // Force at least one timed wait on a full queue before releasing the worker.
            assertTrue(session.trySubmit(initiate));
            assertFalse(session.submit(replacement, Duration.ofMillis(10)));
            var sends = new ArrayList<Future<?>>();
            for (int i = 0; i < writers; i++) {
                int writer = i;
                sends.add(tasks.submit(() -> {
                    for (int n = 0; n < items; n++) {
                        assertTrue(session.submit(new Item(writer, n), Duration.ofSeconds(5)));
                    }
                    return null;
                }));
            }
            start.countDown();
            for (var send : sends) send.get(10, SECONDS);
            assertTrue(finished.await(5, SECONDS));
            session.interrupt();
            assertTrue(session.submit(replacement, Duration.ofSeconds(5)));
            assertSame(reset, boundary.poll(5, SECONDS));
            assertSame(replacement, boundary.poll(5, SECONDS));
            session.finish();
            session.completion().get(5, SECONDS);
            for (int count : received) assertEquals(items, count);
            var metrics = session.metrics();
            assertEquals(1, metrics.rejected());
            assertEquals(writers * items + 3, metrics.accepted());
            // The last output can race the reset before the worker accounts for it.
            assertEquals(metrics.accepted(), metrics.processed() + metrics.cancelled());
            assertEquals(0, metrics.queueDepth());
        } finally { start.countDown(); }
    }
}
