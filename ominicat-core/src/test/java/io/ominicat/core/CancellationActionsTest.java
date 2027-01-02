package io.ominicat.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Random;
import org.junit.jupiter.api.Test;

class CancellationActionsTest {
    @Test void completingFromEitherEndDoesNotNeedSparseLinks() throws Exception {
        var links = CancellationActions.class.getDeclaredField("pages");
        assertTrue(links.trySetAccessible());
        for (int capacity : new int[]{3, 16, 17, 256, 8193, 1_000_000}) {
            var table = new CancellationActions(capacity);
            int width = Math.min(capacity, 8193);
            var entries = new java.util.ArrayDeque<Integer>();
            for (int i = 0; i < width; i++) entries.add(table.add(() -> { }));
            for (int i = 0; i < 4 * width; i++) {
                int slot = i % 4 == 0 ? entries.removeLast() : entries.removeFirst();
                table.remove(slot);
                entries.addLast(table.add(() -> { }));
            }
            assertNull(links.get(table));
            for (int i = 0; i < width; i++) assertNotNull(table.pollFirst());
            assertNull(table.pollFirst());
        }
    }

    @Test void aWrappedBatchCanGrowAndRetireMiddleSlotsWithoutRenumbering() {
        for (int limit : new int[]{17, 32, 33, 65, 1025, 8193, 65537}) {
            for (boolean hole : new boolean[]{false, true}) {
                var table = new CancellationActions(limit);
                var order = new LinkedHashMap<Integer, AutoCloseable>();
                for (int i = 0; i < 16; i++) append(table, order, i);
                for (int i = 0; i < 9; i++) {
                    int first = order.keySet().iterator().next();
                    table.remove(first);
                    order.remove(first);
                    append(table, order, i + 16);
                }
                // The original slot numbers now run from 9 to 15 and then 0 to 8.
                if (hole) {
                    table.remove(0);
                    assertNotNull(order.remove(0));
                    append(table, order, 25);
                }
                for (int i = 16; i < limit; i++) append(table, order, i + 10);
                for (int slot : new int[]{9, 15, 0, 8, 16}) {
                    assertNotNull(order.remove(slot));
                    table.remove(slot);
                }
                for (int i = 0; i < 5; i++) append(table, order, i + limit + 10);
                for (var action : order.values()) assertSame(action, table.pollFirst());
                assertTrue(table.isEmpty());
            }
        }
    }

    private static void append(CancellationActions table, LinkedHashMap<Integer, AutoCloseable> order, int id) {
        AutoCloseable action = () -> fail("unexpected release " + id);
        assertNull(order.put(table.add(action), action));
    }

    @Test void oneInteriorCompletionCanBeSkippedWithoutAllocatingLinks() throws Exception {
        var pages = CancellationActions.class.getDeclaredField("pages");
        assertTrue(pages.trySetAccessible());
        for (int offset : new int[]{0, 1, 7, 15}) {
            for (int index = 1; index < 15; index++) {
                var actions = new CancellationActions(1_000_000);
                var expected = new LinkedHashMap<Integer, AutoCloseable>();
                for (int id = 0; id < 16; id++) append(actions, expected, id);
                for (int step = 0; step < offset; step++) {
                    int first = expected.keySet().iterator().next();
                    actions.remove(first);
                    expected.remove(first);
                    append(actions, expected, 16 + step);
                }
                int hole = (index + offset) % 16;
                actions.remove(hole);
                assertNotNull(expected.remove(hole));
                assertNull(pages.get(actions));
                for (var action : expected.values()) assertSame(action, actions.pollFirst());
                assertNull(actions.pollFirst());
                assertTrue(actions.isEmpty());
            }
        }
    }

    @Test void publishingTheLatestActionAfterOneCompletionStillNeedsNoLinks() throws Exception {
        var pages = CancellationActions.class.getDeclaredField("pages");
        assertTrue(pages.trySetAccessible());
        for (int width : new int[]{16, 256, 8194, 65536}) {
            var actions = new CancellationActions(width);
            var expected = new LinkedHashMap<Integer, AutoCloseable>();
            for (int id = 0; id < width - 1; id++) append(actions, expected, id);
            for (int step = 0; step < 3; step++) {
                int first = expected.keySet().iterator().next();
                actions.remove(first);
                expected.remove(first);
                append(actions, expected, width + step);
            }
            int hole = width / 2;
            actions.remove(hole);
            assertNotNull(expected.remove(hole));
            append(actions, expected, width + 3);
            assertNull(pages.get(actions));
            for (var action : expected.values()) assertSame(action, actions.pollFirst());
            assertNull(actions.pollFirst());
        }
    }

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
