package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.lang.management.ManagementFactory;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(12)
class WorkerAdvanceTest {
    @Test void parkedWorkerDoesNotPinTheLastProcessedInput() throws Exception {
        assumeFalse(ManagementFactory.getRuntimeMXBean().getInputArguments().contains("-XX:+DisableExplicitGC"));
        var pipeline = Pipeline.builder().add((frame, output) -> output.accept(frame)).build();
        try (var session = pipeline.openSession(new SessionOptions(1), ignored -> {})) {
            var ref = submitDistinct(session);
            long start = System.nanoTime();
            while (session.metrics().processed() != 1) {
                if (System.nanoTime() - start > SECONDS.toNanos(3)) fail("worker did not settle");
                Thread.sleep(1);
            }
            for (int i = 0; i < 40 && ref.get() != null; i++) {
                System.gc();
                Thread.sleep(15);
            }
            assertNull(ref.get(), "an idle session retained the previous frame");
            assertTrue(session.trySubmit(new Frame.Text("next")));
            session.finish();
            session.completion().get(3, SECONDS);
            assertEquals(2, session.metrics().processed());
        }
    }

    private static WeakReference<Frame> submitDistinct(PipelineSession session) {
        Frame frame = new Frame.Text("idle-release");
        assertTrue(session.trySubmit(frame));
        return new WeakReference<>(frame);
    }

    @Test void aReplacementDiscardsTheBusyFrameAndQueueBeforeReset() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var resets = new AtomicInteger();
        var delivered = new ArrayList<Frame>();
        var old = new Frame.Text("busy");
        var waiting = new Frame.Text("waiting");
        var next = new Frame.Text("replacement");
        var chain = Pipeline.builder().add(new Processor() {
            @Override public void process(Frame frame, FrameSink output) throws Exception {
                if (frame == old) {
                    entered.countDown();
                    while (release.getCount() != 0) {
                        try { release.await(); }
                        catch (InterruptedException ignored) { /* finish the prior dispatch after replacement */ }
                    }
                } else {
                    assertSame(next, frame);
                    assertEquals(1, resets.get());
                    assertFalse(Thread.currentThread().isInterrupted());
                }
                output.accept(frame);
            }
            @Override public void onInterrupt() {
                assertFalse(Thread.currentThread().isInterrupted());
                resets.incrementAndGet();
                Thread.currentThread().interrupt();
            }
        }).build();
        try (var session = chain.openSession(new SessionOptions(1), delivered::add)) {
            try {
                assertTrue(session.trySubmit(old));
                assertTrue(entered.await(3, SECONDS));
                assertTrue(session.trySubmit(waiting));
                session.interrupt();
                assertTrue(session.trySubmit(next));
                session.finish();
            } finally { release.countDown(); }
            session.completion().get(3, SECONDS);
            assertEquals(List.of(next), delivered);
            var metrics = session.metrics();
            assertEquals(3, metrics.accepted());
            assertEquals(1, metrics.processed());
            assertEquals(2, metrics.cancelled());
            assertEquals(0, metrics.queueDepth());
        }
    }
}
