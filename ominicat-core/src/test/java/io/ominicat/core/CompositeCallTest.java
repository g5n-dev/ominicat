package io.ominicat.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class CompositeCallTest {
    private static final Frame INPUT = new Frame.Text("input");

    @Test void theFailedPrimaryIsAlreadyRetiredWhenTheBackupRuns() throws Exception {
        var primary = new AtomicReference<FrameSink>();
        var backup = new AtomicReference<FrameSink>();
        var delivered = new ArrayList<Frame>();
        var processor = new FallbackProcessor((frame, sink) -> {
            primary.set(sink);
            throw new TimeoutException();
        }, (frame, sink) -> {
            assertThrows(IllegalStateException.class, () -> primary.get().accept(frame));
            assertNotSame(primary.get(), sink);
            backup.set(sink);
            sink.accept(frame);
        });
        processor.process(INPUT, delivered::add);
        assertThrows(IllegalStateException.class, () -> backup.get().accept(INPUT));
        assertEquals(List.of(INPUT), delivered);
    }

    @Test void onlyTheCallingThreadCanStartOutputBeforeADeadline() throws Exception {
        var delivered = new ArrayList<Frame>();
        try (var pool = WorkerThreads.executor("wrong-owner-", 1, 1)) {
            var processor = new FallbackProcessor((frame, sink) -> {
                pool.submit(() -> {
                    assertThrows(IllegalStateException.class, () -> sink.accept(frame));
                }).get(3, TimeUnit.SECONDS);
                throw new TimeoutException();
            }, (frame, sink) -> sink.accept(frame));
            processor.process(INPUT, delivered::add);
        }
        assertEquals(List.of(INPUT), delivered);
    }

    @Test void aCaughtDownstreamFailureStillBlocksReplayAndTheNextCallHasItsOwnScope() throws Exception {
        var events = new ArrayList<String>();
        var timeout = new TimeoutException();
        var processor = new FallbackProcessor((frame, sink) -> {
            if (frame == INPUT) assertThrows(IOException.class, () -> sink.accept(frame));
            throw timeout;
        }, (frame, sink) -> {
            events.add("fallback");
            sink.accept(frame);
        });
        assertSame(timeout, assertThrows(TimeoutException.class, () -> processor.process(INPUT, frame -> {
            events.add("write");
            throw new IOException();
        })));
        processor.process(new Frame.Text("next"), frame -> events.add(((Frame.Text) frame).text()));
        assertEquals(List.of("write", "fallback", "next"), events);
    }

    @Test void nestingAnInvocationCannotMarkTheOuterAttempt() throws Exception {
        var inner = new Frame.Text("nested");
        var deliveries = new ArrayList<Frame>();
        var owner = new AtomicReference<Processor>();
        owner.set(new FallbackProcessor((frame, sink) -> {
            if (frame == INPUT) {
                owner.get().process(inner, deliveries::add);
                throw new TimeoutException();
            }
            sink.accept(frame);
        }, (frame, sink) -> sink.accept(frame)));
        owner.get().process(INPUT, deliveries::add);
        assertEquals(List.of(inner, INPUT), deliveries);
    }
}
