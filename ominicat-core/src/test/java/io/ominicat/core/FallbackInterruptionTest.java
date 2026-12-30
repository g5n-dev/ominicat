package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.ClosedByInterruptException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class FallbackInterruptionTest {
    @Test void anAdapterWrappingTheInterruptedWaitCannotStartAnotherRequestForTheOldTurn() throws Exception {
        var entered = new CountDownLatch(1);
        var fallbackRequests = new AtomicInteger();
        var events = new ArrayList<String>();
        var old = new Frame.Text("old");
        var replacement = new Frame.Text("replacement");
        Processor primary = new Processor() {
            @Override public void process(Frame frame, FrameSink next) throws Exception {
                if (frame == replacement) {
                    events.add("replacement");
                    next.accept(frame);
                    return;
                }
                entered.countDown();
                try {
                    if (!new CountDownLatch(1).await(5, SECONDS)) fail("missing interruption");
                } catch (InterruptedException interrupted) {
                    assertFalse(Thread.currentThread().isInterrupted());
                    throw new IOException("adapter stopped", new CompletionException(interrupted));
                }
            }

            @Override public void onInterrupt() { events.add("reset"); }
        };
        Processor backup = (frame, next) -> {
            fallbackRequests.incrementAndGet();
            next.accept(frame);
        };
        var delivered = new ArrayList<Frame>();
        try (var session = Pipeline.builder().add(new FallbackProcessor(primary, backup)).build()
                .openSession(new SessionOptions(4), delivered::add)) {
            assertTrue(session.trySubmit(old));
            assertTrue(entered.await(3, SECONDS));
            session.interrupt();
            assertTrue(session.trySubmit(replacement));
            session.finish();
            session.completion().get(3, SECONDS);
            assertEquals(List.of("reset", "replacement"), events);
            assertEquals(List.of(replacement), delivered);
            assertEquals(1, session.metrics().cancelled());
            assertEquals(0, fallbackRequests.get(), "the output fence cannot undo another remote request");
        }
    }

    @Test void adapterWrappersPreserveTheOriginalFailure() {
        for (var cause : List.of(new InterruptedException(), new ClosedByInterruptException())) {
            var wrapper = new IOException("I/O stopped", new CompletionException(cause));
            var stage = new FallbackProcessor((f, n) -> { throw wrapper; }, (f, n) -> fail("unexpected retry"));
            var observed = assertThrows(IOException.class, () -> stage.process(new Frame.Text("x"), f -> fail()));
            assertSame(wrapper, observed);
            assertSame(cause, observed.getCause().getCause());
            assertFalse(Thread.currentThread().isInterrupted());
        }
    }

    @Test void actualTimeoutsAndSuppressedCleanupInterruptsRemainEligibleForFallback() throws Exception {
        var cyclic = new IOException("wrapper");
        cyclic.initCause(new IOException("peer", cyclic));
        var suppressed = new IOException("provider");
        suppressed.addSuppressed(new InterruptedException("cleanup"));
        for (var failure : List.of(new SocketTimeoutException(), new HttpTimeoutException("body"),
                new CompletionException(new TimeoutException()), suppressed, cyclic)) {
            var stage = new FallbackProcessor((f, n) -> { throw failure; }, (f, n) -> n.accept(f));
            var output = new ArrayList<Frame>();
            var frame = new Frame.Text("x");
            stage.process(frame, output::add);
            assertEquals(List.of(frame), output);
        }
    }
}
