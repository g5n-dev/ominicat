package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(20)
class WorkerWakeTest {
    @Test void idleResetAndInputWakeTheSameWorkerWithNoLeakedInterrupt() throws Exception {
        var owner = new AtomicReference<Thread>();
        var observed = new ArrayBlockingQueue<Frame>(1);
        var resets = new AtomicInteger();
        var first = new CountDownLatch(1);
        var processor = new Processor() {
            @Override public void process(Frame frame, FrameSink next) throws Exception {
                assertSame(owner.get(), Thread.currentThread());
                assertFalse(Thread.currentThread().isInterrupted());
                next.accept(frame);
            }

            @Override public void onInterrupt() {
                assertSame(owner.get(), Thread.currentThread());
                assertFalse(Thread.currentThread().isInterrupted());
                resets.incrementAndGet();
            }
        };
        try (var session = PipelineSession.openOnWorker(() -> {
            owner.set(Thread.currentThread());
            first.countDown();
            return Pipeline.builder().add(processor).build();
        }, new SessionOptions(1), observed::add)) {
            assertTrue(first.await(3, SECONDS));
            for (int i = 1; i <= 64; i++) {
                awaitIdle(owner.get());
                session.interrupt();
                Frame frame = new Frame.Text("turn-" + i);
                assertTrue(session.trySubmit(frame));
                assertSame(frame, observed.poll(3, SECONDS));
                assertEquals(i, resets.get());
            }
            awaitIdle(owner.get());
            session.finish();
            session.completion().get(3, SECONDS);
            assertEquals(64, session.metrics().processed());
            assertEquals(0, session.metrics().cancelled());
            assertEquals(0, session.metrics().failed());
        }
    }

    @Test void spuriousWakeupsDoNotConsumeInputOrStrandTheNextNotification() throws Exception {
        var owner = new AtomicReference<Thread>();
        var ready = new CountDownLatch(1);
        var replies = new ArrayBlockingQueue<Frame>(1);
        try (var session = PipelineSession.openOnWorker(() -> {
            owner.set(Thread.currentThread());
            ready.countDown();
            return Pipeline.builder().build();
        }, new SessionOptions(1), replies::add)) {
            assertTrue(ready.await(3, SECONDS));
            awaitIdle(owner.get());
            for (int i = 0; i < 512; i++) {
                Frame frame = new Frame.Text("wake-" + i);
                LockSupport.unpark(owner.get());
                assertTrue(session.trySubmit(frame));
                if ((i & 1) == 0) LockSupport.unpark(owner.get());
                assertSame(frame, replies.poll(3, SECONDS));
            }
            session.finish();
            session.completion().get(3, SECONDS);
            assertTrue(replies.isEmpty());
            assertEquals(512, session.metrics().processed());
            assertEquals(0, session.metrics().rejected());
        }
    }

    @Test void theLastCallbackEndsAnIdleDrainWithoutAnotherFrame() throws Exception {
        var owner = new AtomicReference<Thread>();
        var registered = new ArrayBlockingQueue<AsyncEmitter>(1);
        var closed = new AtomicInteger();
        var async = new AsyncProcessor() {
            @Override public void processAsync(Frame input, AsyncEmitter next) {
                owner.set(Thread.currentThread());
                registered.add(next);
            }

            @Override public void close() { closed.incrementAndGet(); }
        };
        var pipeline = Pipeline.builder().add(async).build();
        try (var session = pipeline.openSession(new SessionOptions(1), ignored -> fail("unexpected output"))) {
            assertTrue(session.trySubmit(new Frame.Text("start")));
            AsyncEmitter handle = registered.poll(3, SECONDS);
            assertNotNull(handle);
            session.finish();
            awaitIdle(owner.get());
            assertFalse(session.completion().isDone());
            handle.complete();
            session.completion().get(3, SECONDS);
            assertEquals(1, closed.get());
            assertEquals(1, session.metrics().processed());
            assertEquals(0, session.metrics().failed());
        }
    }

    @Test void workerReceivesWorkAndResetAfterAProducerHadToWaitForSpace() throws Exception {
        var owner = new AtomicReference<Thread>();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var replies = new ArrayBlockingQueue<Frame>(4);
        var resets = new AtomicInteger();
        Frame a = new Frame.Text("a"), b = new Frame.Text("b"), c = new Frame.Text("c");
        var stage = new Processor() {
            @Override public void process(Frame frame, FrameSink output) throws Exception {
                if (frame == a) {
                    owner.set(Thread.currentThread());
                    started.countDown();
                    assertTrue(release.await(5, SECONDS));
                }
                assertFalse(Thread.currentThread().isInterrupted());
                output.accept(frame);
            }

            @Override public void onInterrupt() { resets.incrementAndGet(); }
        };
        try (var session = Pipeline.builder().add(stage).build().openSession(new SessionOptions(1), replies::add)) {
            var third = new FutureTask<>(() -> session.submit(c, Duration.ofSeconds(5)));
            var producer = new Thread(third, "waiting-producer");
            try {
                assertTrue(session.trySubmit(a));
                assertTrue(started.await(3, SECONDS));
                assertTrue(session.trySubmit(b));
                producer.start();
                awaitState(producer, Thread.State.TIMED_WAITING);
            } finally { release.countDown(); }
            assertTrue(third.get(3, SECONDS));
            assertSame(a, replies.poll(3, SECONDS));
            assertSame(b, replies.poll(3, SECONDS));
            assertSame(c, replies.poll(3, SECONDS));
            awaitIdle(owner.get());
            session.interrupt();
            assertTrue(session.trySubmit(a));
            assertSame(a, replies.poll(3, SECONDS));
            assertEquals(1, resets.get());
            awaitIdle(owner.get());
            session.finish();
            session.completion().get(3, SECONDS);
            assertEquals(4, session.metrics().processed());
            assertEquals(0, session.metrics().rejected());
        }
    }


    private static void awaitIdle(Thread owner) throws InterruptedException {
        awaitState(owner, Thread.State.WAITING);
    }

    private static void awaitState(Thread owner, Thread.State expected) throws InterruptedException {
        long started = System.nanoTime();
        while (owner.getState() != expected) {
            if (!owner.isAlive() || System.nanoTime() - started > SECONDS.toNanos(3)) {
                fail("thread did not reach " + expected);
            }
            Thread.sleep(1);
        }
    }
}
