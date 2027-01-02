package io.ominicat.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Random;
import org.junit.jupiter.api.Test;

class CancellationActionsTest {
    @Test void registrationOrderSurvivesGrowthReuseAndArbitraryCompletion() {
        var random = new Random(761008192L);
        for (int capacity : new int[]{1, 2, 3, 15, 16, 17, 128, 257}) {
            var actions = new CancellationActions(capacity);
            var expected = new LinkedHashMap<Integer, AutoCloseable>();
            var live = new ArrayList<Integer>();
            for (int batch = 0; batch < 48; batch++) {
                for (int i = 0; i < capacity * 5; i++) {
                    if (live.size() == capacity || (!live.isEmpty() && random.nextInt(8) < 3)) {
                        int slot = live.remove(random.nextInt(live.size()));
                        actions.remove(slot);
                        assertNotNull(expected.remove(slot));
                    } else {
                        int index = i;
                        AutoCloseable action = () -> fail("unexpected action " + index);
                        int slot = actions.add(action);
                        assertTrue(slot >= 0 && slot < capacity);
                        live.add(slot);
                        assertNull(expected.put(slot, action));
                    }
                    assertEquals(live.isEmpty(), actions.isEmpty());
                }
                for (var action : expected.values()) assertSame(action, actions.pollFirst());
                assertNull(actions.pollFirst());
                assertTrue(actions.isEmpty());
                expected.clear();
                live.clear();
            }
        }
    }

    @Test void completionClearsTheActionAndDoesNotConsumeCapacity() throws Exception {
        var actions = new CancellationActions(17);
        int first = actions.add(() -> fail("retired first"));
        int second = actions.add(() -> fail("retired second"));
        var field = CancellationActions.class.getDeclaredField("actions");
        assertTrue(field.trySetAccessible());
        actions.remove(first);
        assertNull(((Object[]) field.get(actions))[first]);
        actions.remove(second);
        assertNull(((Object[]) field.get(actions))[second]);
        for (int i = 0; i < 17; i++) actions.add(() -> { });
        assertThrows(IllegalStateException.class, () -> actions.add(() -> { }));
        for (int i = 0; i < 17; i++) assertNotNull(actions.pollFirst());
        assertTrue(actions.isEmpty());
        assertArrayEquals(new Object[17], (Object[]) field.get(actions));
    }

    @Test void reuseAcrossPageBoundariesKeepsTheOriginalOrder() {
        int capacity = 65537;
        var actions = new CancellationActions(capacity);
        var expected = new LinkedHashMap<Integer, AutoCloseable>();
        var random = new Random(28412);
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < capacity; i++) {
                int index = i;
                AutoCloseable action = () -> fail("original action " + index);
                assertNull(expected.put(actions.add(action), action));
            }
            for (var slot : new ArrayList<>(expected.keySet())) {
                if (slot % 1024 < 2 || slot % 1024 == 1023 || random.nextBoolean()) {
                    actions.remove(slot);
                    expected.remove(slot);
                }
            }
            int missing = capacity - expected.size();
            for (int i = 0; i < missing; i++) {
                int index = i;
                AutoCloseable action = () -> fail("replacement action " + index);
                assertNull(expected.put(actions.add(action), action));
            }
            for (var action : expected.values()) assertSame(action, actions.pollFirst());
            assertTrue(actions.isEmpty());
            assertNull(actions.pollFirst());
            expected.clear();
        }
    }

    @Test void growthHintIsBoundedAndExpiresAfterOneBatch() {
        for (boolean small : new boolean[]{false, true}) {
            var actions = new CancellationActions(65536);
            for (int i = 0; i < 65536; i++) actions.add(() -> { });
            for (int i = 0; i < 65536; i++) assertNotNull(actions.pollFirst());
            if (small) actions.remove(actions.add(() -> { }));
            for (int i = 0; i < 8192; i++) actions.add(() -> { });
            assertEquals(8192, actions.slots());
            actions.add(() -> { });
            assertEquals(small ? 16384 : 65536, actions.slots());
        }
    }

    @Test void aPeakDoesNotLeaveLargeArraysForTheNextBatch() {
        for (int limit : new int[]{8192, 8193, 65536}) {
            var actions = new CancellationActions(limit);
            assertEquals(16, actions.slots());
            for (int i = 0; i < limit; i++) actions.add(() -> { });
            assertEquals(limit, actions.slots());
            for (int i = 0; i < limit; i++) assertNotNull(actions.pollFirst());
            assertTrue(actions.isEmpty());
            assertEquals(limit <= 8192 ? limit : 0, actions.slots());
            int slot = actions.add(() -> { });
            assertEquals(limit <= 8192 ? limit : 16, actions.slots());
            actions.remove(slot);
            assertTrue(actions.isEmpty());
        }
    }
}
