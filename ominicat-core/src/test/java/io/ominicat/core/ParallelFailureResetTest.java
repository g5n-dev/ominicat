package io.ominicat.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ParallelFailureResetTest {
    private static final Frame OLD = new Frame.Text("old");
    private static final Frame NEW = new Frame.Text("new");
    private static final Frame ALTERNATE = new Frame.Text("secondary");

    @Test void socketTimeoutHandledByFallbackCannotLeakTheSuccessfulSiblingIntoTheNextTurn() throws Exception {
        var stored = new CountDownLatch(1);
        var resets = new AtomicInteger();
        var recorder = new Processor() {
            private Frame pending;

            @Override public void process(Frame frame, FrameSink next) throws Exception {
                if (pending != null) next.accept(pending);
                pending = frame;
                next.accept(frame);
                stored.countDown();
            }

            @Override public void onInterrupt() {
                pending = null;
                resets.incrementAndGet();
            }
        };
        var provider = new Processor() {
            @Override public void process(Frame frame, FrameSink next) throws Exception {
                if (frame == OLD) {
                    assertTrue(stored.await(3, TimeUnit.SECONDS));
                    throw new SocketTimeoutException("provider stalled");
                }
                next.accept(frame);
            }

            @Override public void onInterrupt() { resets.incrementAndGet(); }
        };
        var output = new ArrayList<Frame>();
        try (var pipeline = new FallbackProcessor(fork(recorder, provider), (frame, next) -> {
            assertSame(OLD, frame);
            next.accept(ALTERNATE);
        })) {
            pipeline.process(OLD, output::add);
            assertEquals(List.of(ALTERNATE), output);
            assertEquals(0, resets.get());
            pipeline.process(NEW, output::add);
            assertEquals(List.of(ALTERNATE, NEW, NEW), output);
            assertEquals(2, resets.get());
        }
    }

    @Test void aWrappedCauseSurvivesAndAnExplicitResetSatisfiesRecovery() throws Exception {
        var error = new IOException("provider failed", new SocketTimeoutException());
        var source = new FailingStage(error);
        var result = new ArrayList<Frame>();
        try (var fork = fork(source, (frame, next) -> next.accept(frame))) {
            assertSame(error, assertThrows(Exception.class, () -> fork.process(OLD, result::add)).getCause());
            fork.onInterrupt();
            fork.process(NEW, result::add);
            assertEquals(1, source.resets);
            assertEquals(List.of(NEW, NEW), result);
        }
    }

    @Test void downstreamFailureDoesNotUndoACompletedFork() throws Exception {
        var source = new FailingStage(new IOException());
        var error = new SocketTimeoutException("downstream stalled");
        try (var fork = fork(source, (frame, next) -> {})) {
            assertSame(error, assertThrows(SocketTimeoutException.class,
                    () -> fork.process(NEW, f -> { throw error; })));
            fork.process(NEW, f -> assertSame(NEW, f));
            assertEquals(0, source.resets);
        }
    }

    @Test void anUnsuccessfulInterruptCannotAcknowledgeAReset() throws Exception {
        var failure = new IOException("reset failed");
        var child = new FailingStage(failure) {
            @Override public void onInterrupt() throws Exception {
                super.onInterrupt();
                if (resets == 1) throw failure;
            }
        };
        try (var fork = fork(child, (frame, next) -> {})) {
            assertSame(failure, assertThrows(IOException.class, fork::onInterrupt));
            fork.process(NEW, f -> assertEquals(2, child.resets));
            assertEquals(2, child.resets);
        }
    }

    @Test void ordinaryBranchFailureAndFrameOverflowBothRequireRecovery() throws Exception {
        var failure = new IOException("bad response");
        var child = new FailingStage(failure);
        try (var fork = fork(child, (frame, next) -> {
            if (frame == ALTERNATE) for (int i = 0; i < 3; i++) next.accept(frame);
        })) {
            var results = new ArrayList<Frame>();
            assertSame(failure, assertThrows(Exception.class, () -> fork.process(OLD, results::add)).getCause());
            var overflow = assertThrows(Exception.class, () -> fork.process(ALTERNATE, results::add));
            assertInstanceOf(IllegalStateException.class, overflow.getCause());
            assertTrue(results.isEmpty());
            fork.process(NEW, results::add);
            assertEquals(List.of(NEW), results);
            assertEquals(2, child.resets);
        }
    }

    private static ParallelProcessor fork(Processor first, Processor second) {
        return new ParallelProcessor(List.of(new ParallelProcessor.Branch("first", first),
                new ParallelProcessor.Branch("second", second)), Duration.ofSeconds(5), 2);
    }

    private static class FailingStage implements Processor {
        final IOException failure;
        int resets;

        FailingStage(IOException failure) { this.failure = failure; }

        @Override public void process(Frame frame, FrameSink next) throws Exception {
            if (frame == OLD) throw failure;
            next.accept(frame);
        }

        @Override public void onInterrupt() throws Exception { resets++; }
    }
}
