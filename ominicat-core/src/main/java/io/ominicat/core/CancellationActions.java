package io.ominicat.core;

import java.util.Arrays;

/**
 * Registration order with stable slots for removal on normal completion.
 * Providers never retain this storage through a cancelled callback. The
 * worker drains an invalidated batch outside the session lock.
 */
final class CancellationActions {
    private static final int INITIAL_SLOTS = 16;
    private static final int RETAINED_SLOTS = 8192;
    private static final int PAGE = 1024;
    private static final AutoCloseable[] EMPTY = new AutoCloseable[0];
    private final int capacity;
    private int previousPeak;
    private AutoCloseable[] actions;
    // Each touched slot stores its two neighbours together. For a free slot
    // the successor index instead points to the next available slot.
    private int[][] pages;
    private int first = -1;
    private int last = -1;
    // One hole in ring order, or the head of the free list in linked order.
    private int free = -1;
    // First unused slot after the ring, independent of recycled slots.
    private int cursor;
    private int size;

    CancellationActions(int capacity) {
        this.capacity = capacity;
        actions = new AutoCloseable[Math.min(INITIAL_SLOTS, capacity)];
    }

    boolean isEmpty() { return size == 0; }
    int slots() { return actions.length; }

    private void resetStorage() {
        first = last = free = -1;
        cursor = 0;
        previousPeak = 0;
        if (actions.length > RETAINED_SLOTS) {
            // Keep one size hint for the next burst, never the large arrays.
            previousPeak = actions.length;
            actions = EMPTY;
            pages = null;
        }
    }

    int add(AutoCloseable action) {
        int slot;
        if (free >= 0 && (pages != null || size + 1 == actions.length)) {
            // A single deferred hole can stay open while the ring has space.
            // Only a non-adjacent insertion needs to splice it out.
            if (pages == null) startLinks();
            slot = free;
            free = pages[slot / PAGE][offset(slot) + 1];
        } else {
            if (size == actions.length) grow();
            slot = cursor;
            cursor = next(slot);
        }
        actions[slot] = action;
        if (last < 0) first = slot;
        else if (pages != null) join(last, slot);
        last = slot;
        size++;
        return slot;
    }

    private int next(int slot) {
        return slot + 1 == actions.length ? 0 : slot + 1;
    }

    /** Preserve slot numbers when a wrap or a gap can no longer stay implicit. */
    private void startLinks() {
        pages = new int[(capacity + PAGE - 1) / PAGE][];
        if (first > last) join(actions.length - 1, 0);
        if (free >= 0) {
            int hole = free;
            free = -1;
            unlink(hole);
        }
    }

    /** Fill the place reserved for an enclosing async call. */
    void fill(int slot, AutoCloseable action) {
        actions[slot] = action;
    }

    private void grow() {
        if (size == capacity) throw new IllegalStateException("cancellation limit reached");
        // Existing callback slots cannot move. Save any wrap before growing.
        if (pages == null && first > 0) startLinks();
        cursor = size;
        int length = size == 0 ? INITIAL_SLOTS : Math.min(capacity, size * 2);
        // Never reserve a past peak for an unrelated small batch.
        if (previousPeak <= size * 8) length = Math.max(length, previousPeak);
        actions = Arrays.copyOf(actions, length);
    }

    // Previous and next are one-based. Zero means the original adjacent slot.
    private static int offset(int slot) { return 2 * (slot % PAGE); }

    private int[] links(int slot) {
        int index = slot / PAGE;
        if (pages[index] == null) pages[index] = new int[2 * Math.min(capacity, PAGE)];
        return pages[index];
    }

    private void join(int before, int after) {
        if (before < 0) first = after;
        if (after < 0) last = before;
        if (before < 0 || after < 0) return;
        links(before)[offset(before) + 1] = after + 1;
        links(after)[offset(after)] = before + 1;
    }

    private int predecessor(int slot, int[] page) {
        if (slot == first) return -1;
        int link = page[offset(slot)];
        return link == 0 ? slot - 1 : link - 1;
    }

    private int successor(int slot) {
        if (slot == last) return -1;
        int[] page = pages[slot / PAGE];
        int link = page == null ? 0 : page[offset(slot) + 1];
        return link == 0 ? slot + 1 : link - 1;
    }

    void remove(int slot) {
        actions[slot] = null;
        if (--size == 0) {
            resetStorage();
            return;
        }
        if (pages != null) {
            unlink(slot);
            return;
        }
        if (free < 0) {
            if (slot == first) {
                first = next(first);
                return;
            }
            if (slot == last) {
                cursor = last;
                last = slot == 0 ? actions.length - 1 : slot - 1;
                return;
            }
            // Remember one interior hole directly. A cancellation can now
            // skip it without allocating links or changing any other slot.
            free = slot;
            return;
        }
        startLinks();
        unlink(slot);
    }

    private void unlink(int slot) {
        int[] page = links(slot);
        join(predecessor(slot, page), successor(slot));
        // Free slots store the next free index directly.
        page[offset(slot) + 1] = free;
        free = slot;
    }

    /** Worker only after invalidation. No new registrations until empty. */
    AutoCloseable pollFirst() {
        if (first < 0) return null;
        int slot = first;
        if (pages == null) {
            if (slot == free) slot = next(slot);
            first = next(slot);
        } else {
            first = successor(slot);
        }
        AutoCloseable action = actions[slot];
        actions[slot] = null;
        if (--size == 0) resetStorage();
        return action;
    }
}
