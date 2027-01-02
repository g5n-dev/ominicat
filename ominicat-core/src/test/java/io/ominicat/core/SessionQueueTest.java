package io.ominicat.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayDeque;
import java.util.Random;
import org.junit.jupiter.api.Test;

class SessionQueueTest {
    private record Entry(Frame frame, long generation, int stage) { }

    @Test void selectedFramesKeepTheirOldFenceWhileQueuedResumptionsAreDiscarded() {
        int capacity = 4;
        var queue = new SessionQueue(capacity);
        var dispatch = new SessionQueue.Dispatch();
        Frame frame = new Frame.Text("old");
        queue.add(frame, 3);
        queue.add(frame, 2);
        queue.add(frame, 0);
        queue.remove(dispatch);
        assertEquals(2, queue.advance());
        assertEquals(1, queue.generation());
        assertEquals(0, dispatch.generation());
        assertSame(frame, dispatch.frame());
        assertEquals(3, dispatch.nextStage());
        assertTrue(queue.isEmpty());
        dispatch.release();
        assertNull(dispatch.frame());

        dispatch.reset(queue.generation());
        assertNull(dispatch.frame());
        assertEquals(1, dispatch.generation());
        assertEquals(0, dispatch.nextStage());
        queue.add(frame, 0);
        queue.remove(dispatch);
        assertSame(frame, dispatch.frame());
        assertEquals(1, dispatch.generation());
        assertEquals(0, dispatch.nextStage());
    }

    @Test void mixedInputsAndResumptionsMatchAStampedFifoThroughGrowthAndResets() {
        var random = new Random(50713);
        var repeated = new Frame.Text("repeat");
        for (int capacity : new int[] {1, 2, 15, 16, 17, 65, 255, 1025}) {
            var queue = new SessionQueue(capacity);
            var dispatch = new SessionQueue.Dispatch();
            var expected = new ArrayDeque<Entry>();
            long generation = 0;
            for (int i = 0; i < 20000; i++) {
                if (i % 3011 == 0) {
                    assertEquals(expected.size(), queue.advance());
                    generation++;
                    expected.clear();
                } else if (expected.isEmpty() || (expected.size() < capacity && random.nextInt(3) > 0)) {
                    Frame frame = random.nextBoolean() ? repeated : new Frame.Text("v" + i);
                    int stage = random.nextBoolean() ? 0 : 1 + random.nextInt(1000000);
                    expected.addLast(new Entry(frame, generation, stage));
                    queue.add(frame, stage);
                } else {
                    Entry entry = expected.removeFirst();
                    queue.remove(dispatch);
                    assertSame(entry.frame(), dispatch.frame());
                    assertEquals(entry.generation(), dispatch.generation());
                    assertEquals(entry.stage(), dispatch.nextStage());
                    dispatch.release();
                    assertNull(dispatch.frame());
                }
                assertEquals(generation, queue.generation());
                assertEquals(expected.size(), queue.size());
                assertEquals(expected.isEmpty(), queue.isEmpty());
            }
        }
    }

    @Test void growthWithWrappedSlotsPreservesEveryFrameAndItsOwnStage() {
        for (int leading : new int[] {0, 19}) {
            var queue = new SessionQueue(37);
            var next = new SessionQueue.Dispatch();
            var expected = new ArrayDeque<Entry>();
            assertThrows(IllegalStateException.class, () -> queue.remove(next));
            for (int i = 0; i < 60; i++) {
                if ((i >= 16 && i < 26) || (i >= 42 && i < 55)) {
                    Entry entry = expected.removeFirst();
                    queue.remove(next);
                    assertSame(entry.frame(), next.frame());
                    assertEquals(entry.stage(), next.nextStage());
                    next.release();
                }
                // Fill and wrap a uniform prefix, then grow before and after
                // the first mixed-stage batch. Use stages beyond the byte range.
                int stage = i < 29 ? leading : i % 2 == 0 ? 0 : 1000 + i;
                Frame frame = new Frame.Text("slot " + i);
                queue.add(frame, stage);
                expected.addLast(new Entry(frame, 0, stage));
                assertEquals(expected.size(), queue.size());
            }
            assertTrue(queue.isFull());
            assertThrows(IllegalStateException.class, () -> queue.add(new Frame.Text("extra"), 1));
            while (!expected.isEmpty()) {
                Entry entry = expected.removeFirst();
                queue.remove(next);
                assertSame(entry.frame(), next.frame());
                assertEquals(entry.stage(), next.nextStage());
                assertEquals(entry.generation(), next.generation());
                next.release();
            }
            assertTrue(queue.isEmpty());
        }
    }

    @Test void resetClearsBothSidesOfAWrappedQueueAndReusesSlotsAsOrdinaryInput() throws Exception {
        var queue = new SessionQueue(17);
        var next = new SessionQueue.Dispatch();
        Frame old = new Frame.Text("old");
        for (int i = 0; i < 17; i++) queue.add(old, i + 1);
        for (int i = 0; i < 12; i++) {
            queue.remove(next);
            next.release();
            queue.add(old, i + 3);
        }
        assertEquals(17, queue.advance());
        var storage = SessionQueue.class.getDeclaredField("frames");
        assertTrue(storage.trySetAccessible());
        var slots = (Frame[]) storage.get(queue);
        for (Frame slot : slots) assertNull(slot);
        Frame fresh = new Frame.Text("fresh");
        for (int i = 0; i < 17; i++) queue.add(fresh, 0);
        for (int i = 0; i < 17; i++) {
            queue.remove(next);
            assertSame(fresh, next.frame());
            assertEquals(0, next.nextStage());
            assertEquals(1, next.generation());
            next.release();
        }
        for (Frame slot : slots) assertNull(slot);
    }

    @Test void resetDropsBothOversizedArraysAndRestartsAtOrdinaryCapacity() throws Exception {
        var queue = new SessionQueue(65535);
        var next = new SessionQueue.Dispatch();
        Frame old = new Frame.Text("old");
        for (int i = 0; i < queue.capacity(); i++) queue.add(old, i);
        for (int i = 0; i < 173; i++) {
            queue.remove(next);
            queue.add(old, 7);
        }
        assertEquals(65535, queue.advance());
        assertSame(old, next.frame());
        assertEquals(0, next.generation());
        next.release();
        assertTrue(queue.isEmpty());
        assertEquals(0, slots(queue));
        var stages = SessionQueue.class.getDeclaredField("stages");
        assertTrue(stages.trySetAccessible());
        assertNull(stages.get(queue));

        Frame fresh = new Frame.Text("fresh");
        queue.add(fresh, 73);
        assertEquals(16, slots(queue));
        for (int i = 1; i < 8192; i++) queue.add(fresh, 73);
        assertEquals(8192, slots(queue));
        assertNull(stages.get(queue));
        // A second large burst may reuse the previous count, including a
        // non-power-of-two capacity. Grow with a wrapped, mixed prefix.
        for (int i = 0; i < 41; i++) {
            queue.remove(next);
            assertEquals(73, next.nextStage());
            queue.add(fresh, 0);
        }
        for (int i = 8192; i < queue.capacity(); i++) queue.add(fresh, i);
        assertEquals(65535, slots(queue));
        assertThrows(IllegalStateException.class, () -> queue.add(old, 73));
        for (int i = 0; i < queue.capacity(); i++) {
            queue.remove(next);
            assertSame(fresh, next.frame());
            assertEquals(i < 8192 - 41 ? 73 : i < 8192 ? 0 : i, next.nextStage());
            assertEquals(1, next.generation());
            next.release();
        }
        assertEquals(0, queue.advance());
        assertEquals(0, slots(queue));
        assertNull(stages.get(queue));
    }

    @Test void largeRefillHintIsBoundedAndExpiresEvenOnAnEmptyReset() throws Exception {
        var queue = new SessionQueue(1_000_000);
        Frame same = new Frame.Text("frame");
        for (int i = 0; i < 131072; i++) queue.add(same, 0);
        assertEquals(131072, queue.advance());
        for (int i = 0; i <= 4096; i++) queue.add(same, 0);
        assertEquals(8192, slots(queue));
        queue.add(same, 1);
        for (int i = 4098; i <= 8192; i++) queue.add(same, 0);
        // The hint can skip intermediate sizes only in the first page.
        assertEquals(65536, slots(queue));
        assertEquals(8193, queue.advance());
        assertEquals(0, queue.advance());
        assertEquals(0, slots(queue));
        for (int i = 0; i <= 8192; i++) queue.add(same, 0);
        assertEquals(16384, slots(queue));
        assertEquals(8193, queue.advance());
        // The hinted ring can be one slot larger than the actual refill.
        // Drop it once, then retain an ordinary 8192-slot backing array.
        for (int i = 0; i < 8192; i++) queue.add(same, i);
        assertEquals(8193, slots(queue));
        assertEquals(8192, queue.advance());
        assertEquals(0, slots(queue));
        for (int i = 0; i < 8192; i++) queue.add(same, i);
        assertEquals(8192, queue.advance());
        assertEquals(8192, slots(queue));
    }

    @Test void aRecentPeakCanSkipIntermediateCopiesOnlyAfterTheRefillGrowsEnough() throws Exception {
        var queue = new SessionQueue(65536);
        Frame frame = new Frame.Text("frame");
        for (int i = 0; i < 8193; i++) queue.add(frame, 0);
        assertEquals(8193, queue.advance());
        for (int i = 0; i < 2048; i++) queue.add(frame, 0);
        assertEquals(2048, slots(queue));
        queue.add(frame, 0);
        assertEquals(8193, slots(queue));
        assertEquals(2049, queue.advance());
        for (int i = 0; i < 2049; i++) queue.add(frame, 0);
        assertEquals(4096, slots(queue));
    }

    @Test void unevenLastPagePreservesOrderWhenGrowingAndCrossingTheRingBoundary() throws Exception {
        int capacity = 2 * 65536 + 17;
        var queue = new SessionQueue(capacity);
        var next = new SessionQueue.Dispatch();
        var frames = new Frame[197];
        for (int i = 0; i < frames.length; i++) frames[i] = new Frame.Text("frame " + i);
        int added = 0;
        int taken = 0;
        // Exhaust and wrap the first array before growing into more pages.
        for (; added < 65536; added++) queue.add(frames[added % frames.length], stage(added));
        for (; taken < 127; taken++) check(queue, next, frames, taken);
        for (; added < capacity + taken; added++) queue.add(frames[added % frames.length], stage(added));
        assertTrue(queue.isFull());
        assertThrows(IllegalStateException.class, () -> queue.add(frames[0], 0));
        for (int i = 0; i < 2 * capacity + 77; i++) {
            check(queue, next, frames, taken++);
            queue.add(frames[added % frames.length], stage(added));
            added++;
        }
        while (taken < added) check(queue, next, frames, taken++);
        assertTrue(queue.isEmpty());
        for (int i = 0; i < capacity; i++) queue.add(frames[i % frames.length], 31);
        assertEquals(capacity, queue.advance());
        assertEquals(0, slots(queue));
        assertEquals(0, queue.advance());
        queue.add(frames[0], 9);
        queue.remove(next);
        assertSame(frames[0], next.frame());
        assertEquals(2, next.generation());
        assertEquals(9, next.nextStage());
        next.release();
    }

    private static int stage(int index) {
        // Include homogeneous runs, mixed pages and a return to stage zero.
        if (index < 65536) return 17;
        if (index < 131072) return 0;
        if (index < 2 * 131072) return index % 257;
        return index % 2 == 0 ? 0 : 101;
    }

    private static void check(SessionQueue queue, SessionQueue.Dispatch next, Frame[] frames, int index) {
        queue.remove(next);
        assertSame(frames[index % frames.length], next.frame());
        assertEquals(stage(index), next.nextStage());
        assertEquals(0, next.generation());
        next.release();
    }

    @Test void partialDrainAndRefillReuseIdlePagesAcrossTheEntireCapacity() throws Exception {
        var queue = new SessionQueue(1_000_000);
        var next = new SessionQueue.Dispatch();
        var frame = new Frame.Text("move");
        int window = 257;
        int first = 65536;
        for (int i = 0; i < first + window; i++) queue.add(frame, i % 19);
        for (int i = 0; i < first; i++) {
            queue.remove(next);
            assertEquals(i % 19, next.nextStage());
        }
        assertEquals(2 * first, slots(queue));
        for (int i = first; i < first + queue.capacity(); i++) {
            queue.remove(next);
            assertSame(frame, next.frame());
            assertEquals(i % 19, next.nextStage());
            queue.add(frame, (i + window) % 19);
        }
        next.release();
        // Only two full overflow pages can hold the moving window. The
        // shorter final page is sized separately and cannot replace either.
        assertEquals(3 * first + queue.capacity() % first, slots(queue));
        assertEquals(window, queue.advance());
        assertEquals(0, slots(queue));
    }

    private static int slots(SessionQueue queue) throws ReflectiveOperationException {
        int storage = ((Frame[]) field(queue, "frames")).length;
        var pages = (Object[]) field(queue, "overflow");
        if (pages != null) {
            assertNotEquals(0, storage);
            for (var page : pages) {
                if (page != null) storage += ((Frame[]) field(page, "frames")).length;
            }
        }
        return storage;
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name);
        assertTrue(field.trySetAccessible());
        return field.get(owner);
    }
}
