package io.ominicat.conversation.flow;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class StepSnapshotTest {
    private static final Frame.Control START = new Frame.Control(Frame.Signal.START);

    @Test void cacheTracksAcceptanceWithoutTransitionsAndPreservesSnapshotsAcrossEviction() throws Exception {
        var stage = stage();
        var initial = stage.snapshot();
        assertFalse(initial.started());
        assertSame(initial, stage.snapshot());
        stage.process(START, frame -> assertTrue(stage.snapshot().started()));
        var started = stage.snapshot();
        assertTrue(started.started());
        assertNotSame(initial, started);
        stage.process(START, frame -> fail());
        assertSame(started, stage.snapshot());
        stage.process(input("one", "stay"), frame -> fail());
        var first = stage.snapshot();
        assertEquals(new StepFlowProcessor.Snapshot("v1", "a", 0, true, List.of("one")), first);
        stage.process(input("one", "go"), frame -> fail());
        assertSame(first, stage.snapshot());
        stage.onInterrupt();
        assertSame(first, stage.snapshot());
        stage.process(input("two", "stay"), frame -> fail());
        AtomicReference<StepFlowProcessor.Snapshot> atOutput = new AtomicReference<>();
        stage.process(input("three", "go"), frame -> atOutput.set(stage.snapshot()));
        assertEquals(new StepFlowProcessor.Snapshot("v1", "b", 1, true, List.of("two", "three")), atOutput.get());
        assertSame(atOutput.get(), stage.snapshot());
        assertEquals(List.of("one"), first.committedSegmentIds());
        assertThrows(UnsupportedOperationException.class, () -> first.committedSegmentIds().clear());
        assertFalse(initial.started());
    }

    @Test void validatedRestoreReplacesTheCacheAndRejectedChangesKeepIt() throws Exception {
        var stage = stage();
        var ids = new ArrayList<>(List.of("u", "v"));
        var restored = new StepFlowProcessor.Snapshot("v1", "a", 0, true, ids);
        ids.clear();
        stage.restore(restored);
        assertEquals(List.of("u", "v"), stage.snapshot().committedSegmentIds());
        var before = stage.snapshot();
        var bad = new StepFlowProcessor.Snapshot("v1", "a", 1, true, List.of("x", "x"));
        assertThrows(IllegalArgumentException.class, () -> stage.restore(bad));
        assertThrows(IllegalArgumentException.class, () -> stage.process(input("next", "reject"), ignored -> {}));
        assertSame(before, stage.snapshot());
        stage.process(input("w", "stay"), ignored -> fail());
        assertEquals(List.of("v", "w"), stage.snapshot().committedSegmentIds());
        assertEquals(List.of("u", "v"), before.committedSegmentIds());
        var full = new StepFlowProcessor.Snapshot("v1", "a", Long.MAX_VALUE, true, List.of("w"));
        stage.restore(full);
        assertThrows(ArithmeticException.class, () -> stage.process(input("never", "go"), ignored -> fail()));
        assertEquals(full, stage.snapshot());
    }

    @Test void orderedIndexMatchesTheOriginalSetAcrossWrapRestoreAndReplay() throws Exception {
        var random = new java.util.Random(124081);
        var step = new StepFlowProcessor.Step("only", "", List.of());
        for (int limit : new int[]{1, 2, 17, 31, 1024, 10000}) {
            var flow = new StepFlowProcessor("v1", "only", "user", List.of(step), limit);
            flow.process(START, ignored -> {});
            var expected = new java.util.LinkedHashSet<String>();
            for (int i = 0; i < limit * 3 + 800; i++) {
                String value = (random.nextBoolean() ? "Aa" : "BB") + random.nextInt(limit + 5);
                if (expected.add(value) && expected.size() > limit) expected.remove(expected.iterator().next());
                flow.process(input(value, "text"), ignored -> fail());
                if (i % 131 == 0) {
                    var saved = flow.snapshot();
                    assertEquals(List.copyOf(expected), saved.committedSegmentIds());
                    flow.restore(saved);
                    if (!expected.isEmpty()) {
                        flow.process(input(expected.iterator().next(), "duplicate"), ignored -> fail());
                        assertSame(saved, flow.snapshot());
                    }
                }
            }
            assertEquals(List.copyOf(expected), flow.snapshot().committedSegmentIds());
        }
    }

    private static StepFlowProcessor stage() {
        var transition = new StepFlowProcessor.Transition("b", text -> {
            if (text.text().equals("reject")) throw new IllegalArgumentException("rejected");
            return text.text().equals("go");
        });
        return new StepFlowProcessor("v1", "a", "user", List.of(
                new StepFlowProcessor.Step("a", "", List.of(transition)),
                new StepFlowProcessor.Step("b", "", List.of())), 2);
    }

    private static Frame.Transcript input(String id, String text) {
        return new Frame.Transcript(text, "caller", 0, 1, true, 1, id, 0, "user");
    }
}
