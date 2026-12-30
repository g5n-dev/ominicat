package io.ominicat.core;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ParallelDeadlineResetTest {
    private static final Frame OLD = new Frame.Text("old");
    private static final Frame NEW = new Frame.Text("replacement");

    @Test void fallbackDoesNotCarryTheTimedOutTurnThroughEitherBranch() throws Exception {
        var fast = new Remembering(false);
        var slow = new Remembering(true);
        var fork = new ParallelProcessor(List.of(new ParallelProcessor.Branch("fast", fast),
                new ParallelProcessor.Branch("slow", slow)), Duration.ofMillis(500), 2);
        List<Frame> outputs = new ArrayList<>();
        try (var fallback = new FallbackProcessor(fork, (frame, next) -> next.accept(new Frame.Text("backup")))) {
            fallback.process(OLD, outputs::add);
            assertEquals(0, fast.active.getCount());
            assertEquals(0, slow.active.getCount());
            assertEquals(List.of(new Frame.Text("backup")), outputs);
            fallback.process(NEW, outputs::add);
            assertEquals(List.of(new Frame.Text("backup"), NEW, NEW), outputs);
            assertEquals(1, fast.resets);
            assertEquals(1, slow.resets);
        }
    }

    @Test void delayedCleanupCannotWriteAfterTheResetOrHoldTheCallerPastTheDeadline() throws Exception {
        var release = new CountDownLatch(1);
        var slow = new Remembering(false) {
            @Override public void process(Frame frame, FrameSink next) throws Exception {
                super.process(frame, next);
                if (!OLD.equals(frame)) return;
                while (release.getCount() != 0) {
                    try { release.await(); }
                    catch (InterruptedException ignored) { }
                }
                pending = "late:";
            }
        };
        try (var fork = single(slow)) {
            try {
                assertThrows(TimeoutException.class, () -> fork.process(OLD, f -> fail("partial output")));
                assertEquals(0, slow.active.getCount());
                assertEquals(0, slow.resets);
                assertThrows(TimeoutException.class, () -> fork.process(NEW, f -> fail("overlap")));
                assertEquals(0, slow.resets);
            } finally { release.countDown(); }
            var result = new ArrayList<Frame>();
            fork.process(NEW, result::add);
            assertEquals(List.of(NEW), result);
            assertEquals(1, slow.resets, "coalesce pending resets");
        } finally { release.countDown(); }
    }

    @Test void failedResetPreventsThatBranchFromReadingTheReplacementAndRemainsPending() throws Exception {
        var first = new IOException("reset failed");
        var probed = new Remembering(true) {
            @Override public void onInterrupt() throws Exception {
                if (attempts.incrementAndGet() == 1) throw first;
                super.onInterrupt();
            }
        };
        try (var fork = single(probed)) {
            assertThrows(TimeoutException.class, () -> fork.process(OLD, f -> fail("partial output")));
            assertEquals(0, probed.active.getCount());
            var result = new ArrayList<Frame>();
            var failure = assertThrows(Exception.class, () -> fork.process(NEW, result::add));
            assertSame(first, failure.getCause());
            assertTrue(result.isEmpty());
            assertEquals(1, probed.calls);
            fork.process(NEW, result::add);
            assertEquals(List.of(NEW), result);
            assertEquals(2, probed.attempts.get());
        }
    }

    @Test void timeSpentInARecoveryHookConsumesTheNextForkBudget() throws Exception {
        var cancelled = new CountDownLatch(1);
        var slow = new Remembering(true) {
            @Override public void onInterrupt() throws Exception {
                if (attempts.incrementAndGet() == 1) {
                    try { new CountDownLatch(1).await(); }
                    finally { cancelled.countDown(); }
                }
                super.onInterrupt();
            }
        };
        try (var fork = single(slow)) {
            assertThrows(TimeoutException.class, () -> fork.process(OLD, f -> fail("partial output")));
            assertEquals(0, slow.active.getCount());
            var result = new ArrayList<Frame>();
            assertThrows(TimeoutException.class, () -> fork.process(NEW, result::add));
            assertTrue(cancelled.await(3, TimeUnit.SECONDS));
            assertEquals(1, slow.calls);
            fork.process(NEW, result::add);
            assertEquals(List.of(NEW), result);
            assertEquals(2, slow.attempts.get());
        }
    }

    @Test void explicitInterruptConsumesThePendingResetAndDeliveryTimeoutDoesNotArmIt() throws Exception {
        var slow = new Remembering(true);
        try (var fork = single(slow)) {
            assertThrows(TimeoutException.class, () -> fork.process(OLD, f -> fail("partial output")));
            assertEquals(0, slow.active.getCount());
            fork.onInterrupt();
            assertEquals(1, slow.resets);
            var downstream = new TimeoutException("delivery");
            assertSame(downstream, assertThrows(TimeoutException.class,
                    () -> fork.process(NEW, f -> { throw downstream; })));
            var result = new ArrayList<Frame>();
            fork.process(NEW, result::add);
            assertEquals(1, slow.resets);
            assertEquals(List.of(NEW), result);
        }
    }

    @Test void aFailedRecoveryHookStopsEveryBranchBeforeTheNewInput() throws Exception {
        var fast = new Remembering(false);
        var failing = new Remembering(true) {
            @Override public void onInterrupt() throws Exception {
                if (attempts.incrementAndGet() == 1) throw new IOException("cannot reset");
                super.onInterrupt();
            }
        };
        try (var fork = new ParallelProcessor(List.of(new ParallelProcessor.Branch("fast", fast),
                new ParallelProcessor.Branch("slow", failing)), Duration.ofMillis(500), 2)) {
            var output = new ArrayList<Frame>();
            assertThrows(TimeoutException.class, () -> fork.process(OLD, output::add));
            assertEquals(0, fast.active.getCount());
            assertEquals(0, failing.active.getCount());
            assertThrows(Exception.class, () -> fork.process(NEW, output::add));
            assertEquals(1, fast.calls);
            assertEquals(1, failing.calls);
            assertTrue(output.isEmpty());
            fork.process(NEW, output::add);
            assertEquals(List.of(NEW, NEW), output);
        }
    }

    @Test void shutdownNeverRunsPendingResetsOnClosedProcessors() throws Exception {
        var child = new Remembering(true);
        var fork = single(child);
        try (fork) {
            assertThrows(TimeoutException.class, () -> fork.process(OLD, f -> fail("partial output")));
            assertEquals(0, child.active.getCount());
        }
        fork.onInterrupt();
        assertEquals(0, child.resets);
        assertThrows(IllegalStateException.class, () -> fork.process(NEW, f -> fail("closed")));
    }

    private static ParallelProcessor single(Processor child) {
        return new ParallelProcessor(List.of(new ParallelProcessor.Branch("child", child)), Duration.ofMillis(500), 2);
    }

    private static class Remembering implements Processor {
        final CountDownLatch active = new CountDownLatch(1);
        final AtomicInteger attempts = new AtomicInteger();
        private final boolean block;
        String pending = "";
        int resets;
        int calls;

        Remembering(boolean block) { this.block = block; }

        @Override public void process(Frame frame, FrameSink next) throws Exception {
            calls++;
            if (OLD.equals(frame)) {
                pending = "old:";
                active.countDown();
                if (block) new CountDownLatch(1).await();
            }
            next.accept(new Frame.Text(pending + ((Frame.Text) frame).text()));
        }

        @Override public void onInterrupt() throws Exception {
            pending = "";
            resets++;
        }
    }
}
