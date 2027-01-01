package io.ominicat.conversation;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.util.ArrayDeque;
import java.util.List;
import org.junit.jupiter.api.Test;

class TurnOrderTest {
    @Test void chronologicalReadsAndSnapshotsMatchAnIndependentFifoThroughWrapAndRestore() {
        for (int capacity : new int[] {1, 2, 9, 31, 256, 10000}) {
            var window = new ConversationWindow(capacity);
            var fifo = new ArrayDeque<Turn>();
            ConversationSnapshot prior = null;
            for (int i = 0; i < capacity * 3 + 17; i++) {
                var frame = transcript(i);
                if (fifo.size() == capacity) fifo.removeFirst();
                fifo.addLast(Turn.from(frame));
                assertTrue(window.add(frame));
                assertFalse(window.add(frame));
                assertEquals(fifo.size(), window.size());
                assertEquals(fifo.getFirst(), window.turn(0));
                assertEquals(fifo.getLast(), window.turn(window.size() - 1));
                assertEquals(Math.max(0, i + 1 - capacity), window.evictedTurns());
                if (i == capacity - 1) prior = window.snapshot();
                if (i == capacity + 1 || i == capacity * 2 + 5) {
                    var snapshot = window.snapshot();
                    assertEquals(List.copyOf(fifo), snapshot.turns());
                    window.restore(snapshot);
                    assertEquals(snapshot, window.snapshot());
                }
            }
            assertEquals(List.copyOf(fifo), window.retainedTurns());
            int index = 0;
            for (Turn turn : fifo) assertEquals(turn, window.turn(index++));
            assertNotNull(prior);
            assertEquals(Turn.from(transcript(0)), prior.turns().get(0));
            window.restore(prior);
            assertEquals(prior.turns(), window.retainedTurns());
            window.reset();
            assertTrue(window.retainedTurns().isEmpty());
            assertTrue(window.add(transcript(0)));
            assertEquals(Turn.from(transcript(0)), window.turn(0));
        }
    }

    @Test void evictionOverflowLeavesOrderingAndDeduplicationUntouched() {
        var window = new ConversationWindow(3);
        for (int i = 0; i < 5; i++) window.add(transcript(i));
        var snapshot = window.snapshot();
        var full = new ConversationSnapshot(snapshot.turns(), Long.MAX_VALUE, snapshot.metrics());
        window.restore(full);
        assertThrows(ArithmeticException.class, () -> window.add(transcript(5)));
        assertEquals(full, window.snapshot());
        assertEquals(full.turns(), window.retainedTurns());
        assertFalse(window.add(transcript(2)));
    }

    @Test void restoreReusesImmutableTurnsButRevalidatesLimitsIdentityAndMetricsBeforePublishing() {
        var window = new ConversationWindow(4, 6);
        window.add(transcript(0));
        var before = window.snapshot();
        var one = Turn.from(transcript(1));
        var two = Turn.from(transcript(2));
        var longText = new Turn("toolong", "a", 2, 4, 1, "text", 0, "r");
        var longSpeaker = new Turn("text", "a".repeat(129), 2, 4, 1, "name", 0, "r");
        var conflict = new Turn("other", "actor", 2, 3, 1, one.segmentId(), 0, "user");
        for (var list : List.of(List.of(one, longText), List.of(two, longSpeaker), List.of(one, two, one),
                List.of(one, conflict), List.of(one, two, one, two, one))) {
            var invalid = new ConversationSnapshot(list, 1, ConversationMetrics.from(list));
            assertThrows(IllegalArgumentException.class, () -> window.restore(invalid));
            assertSame(before, window.snapshot());
            assertFalse(window.add(transcript(0)));
        }
        var both = List.of(one, two);
        assertThrows(IllegalArgumentException.class,
                () -> window.restore(new ConversationSnapshot(both, 7, before.metrics())));
        assertSame(before, window.snapshot());
        var snapshot = new ConversationSnapshot(both, 7, ConversationMetrics.from(both));
        window.restore(snapshot);
        assertSame(one, window.turn(0));
        assertSame(two, window.turn(1));
        assertEquals(snapshot, window.snapshot());
        assertFalse(window.add(transcript(1)));
        assertTrue(window.add(transcript(3)));
        assertEquals(both, snapshot.turns());
        window.restore(new ConversationWindow(1).snapshot());
        assertTrue(window.retainedTurns().isEmpty());
        assertTrue(window.add(transcript(1)));
    }

    private static Frame.Transcript transcript(int n) {
        return new Frame.Transcript("text " + n, "actor", n * 2L, n * 2L + 1, true, -1, "key" + n, 0, "user");
    }
}
