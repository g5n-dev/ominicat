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
}
