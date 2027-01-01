package io.ominicat.conversation;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.util.ArrayDeque;
import java.util.List;
import org.junit.jupiter.api.Test;

class TurnCollisionTest {
    @Test void equalHashesSurviveGrowthAndHolesWithoutMaskingDuplicates() {
        for (int capacity : new int[] {1, 3, 16, 17, 29, 256, 607}) {
            var window = new ConversationWindow(capacity);
            var retained = new ArrayDeque<Frame.Transcript>();
            for (int i = 0; i < 5 * capacity + 128; i++) {
                // Equal hashes share one bucket. Interleave ordinary IDs after
                // the first wrap to leave holes while older collisions remain.
                int key = i % (capacity + 17);
                String id = i > capacity && key % 5 == 0 ? "ordinary-" + key : sameHash(key);
                var input = transcript(i, id);
                assertTrue(window.add(input));
                if (retained.size() == capacity) retained.removeFirst();
                retained.addLast(input);
                assertFalse(window.add(input));
                assertFalse(window.add(retained.getFirst()));
                if (i % 31 != 0 && i != capacity + 1) continue;
                var snapshot = window.snapshot();
                assertEquals(retained.stream().map(Turn::from).toList(), snapshot.turns());
                for (var previous : retained) assertFalse(window.add(previous));
                var conflict = transcript(i + 1, retained.getFirst().segmentId());
                assertThrows(IllegalArgumentException.class, () -> window.add(conflict));
                assertSame(snapshot, window.snapshot());
                if (i % 93 == 0) window.restore(snapshot);
            }
            window.reset();
            for (var input : retained) assertTrue(window.add(input));
            assertEquals(retained.stream().map(Turn::from).toList(), window.retainedTurns());
            assertEquals(0, window.evictedTurns());
        }
    }

    @Test void consecutiveAndAlternatingRetriesCheckAllFactsWithoutReplacingTheOriginal() {
        var window = new ConversationWindow(3);
        var first = new Frame.Transcript("ready", "agent", 1, 5, true, -1, "id", 0, "support");
        var replay = new Frame.Transcript("ready", "agent", 1, 5, true, .9, "id", 2, "support");
        assertTrue(window.add(first));
        for (var conflict : List.of(
                new Frame.Transcript("other", "agent", 1, 5, true, .9, "id", 2, "support"),
                new Frame.Transcript("ready", "user", 1, 5, true, .9, "id", 2, "support"),
                new Frame.Transcript("ready", "agent", 0, 5, true, .9, "id", 2, "support"),
                new Frame.Transcript("ready", "agent", 1, 6, true, .9, "id", 2, "support"),
                new Frame.Transcript("ready", "agent", 1, 5, true, .9, "id", 2, "caller"))) {
            var before = window.snapshot();
            assertFalse(window.add(replay));
            assertThrows(IllegalArgumentException.class, () -> window.add(conflict));
            assertSame(before, window.snapshot());
            window.restore(before);
            assertThrows(IllegalArgumentException.class, () -> window.add(conflict));
            assertFalse(window.add(replay));
        }
        assertTrue(window.add(transcript(6, "second")));
        assertFalse(window.add(replay));
        assertTrue(window.add(transcript(7, "third")));
        assertFalse(window.add(replay));
        assertEquals(Turn.from(first), window.retainedTurns().get(0));
        assertTrue(window.add(transcript(8, "fourth")));
        assertTrue(window.add(replay), "the original ID left the window");
        assertEquals(Turn.from(replay), window.retainedTurns().get(2));
    }

    @Test void fullCounterRejectsOnlyNewIdsEvenForRepeatedFailedInsertions() {
        var window = new ConversationWindow(64);
        for (int i = 0; i < 64; i++) assertTrue(window.add(transcript(i, sameHash(i))));
        var before = window.snapshot();
        window.restore(new ConversationSnapshot(before.turns(), Long.MAX_VALUE, before.metrics()));
        var restored = window.snapshot();
        for (String id : List.of(sameHash(65), "different", sameHash(65), "different")) {
            assertThrows(ArithmeticException.class, () -> window.add(transcript(64, id)));
            assertSame(restored, window.snapshot());
            assertFalse(window.add(transcript(0, sameHash(0))));
            assertFalse(window.add(transcript(62, sameHash(62))));
            assertThrows(IllegalArgumentException.class, () -> window.add(transcript(64, sameHash(63))));
        }
        window.restore(before);
        assertTrue(window.add(transcript(64, sameHash(65))));
        assertTrue(window.add(transcript(65, sameHash(0))));
        assertEquals(2, window.evictedTurns());
    }

    private static String sameHash(int key) {
        var id = new StringBuilder();
        for (int bit = 0; bit < 10; bit++) id.append((key & (1 << bit)) == 0 ? "Aa" : "BB");
        String value = id.toString();
        assertEquals("Aa".repeat(10).hashCode(), value.hashCode());
        return value;
    }

    private static Frame.Transcript transcript(int i, String id) {
        return new Frame.Transcript("words-" + i, "agent", i, i + 1, true, 1, id, 0, "agent");
    }
}
