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
    private Links[] pages;
    private int first = -1;
    private int last = -1;
    private int free = -1;
    private int size;

    private static final class Links {
        private final int[] previous;
        private final int[] next;

        Links(int length) {
            previous = new int[length];
            next = new int[length];
        }
    }

    CancellationActions(int capacity) {
        this.capacity = capacity;
        actions = new AutoCloseable[Math.min(INITIAL_SLOTS, capacity)];
    }

    boolean isEmpty() { return size == 0; }
    int slots() { return actions.length; }

    private void resetStorage() {
        first = last = free = -1;
        previousPeak = 0;
        if (actions.length > RETAINED_SLOTS) {
            // Keep one size hint for the next burst, never the large arrays.
            previousPeak = actions.length;
            actions = EMPTY;
            pages = null;
        }
    }

    int add(AutoCloseable action) {
        int slot = free;
        if (slot < 0) {
            if (size == capacity) throw new IllegalStateException("cancellation limit reached");
            if (size == actions.length) grow();
            slot = size;
        } else {
            free = pages[slot / PAGE].next[slot % PAGE];
        }
        actions[slot] = action;
        join(last, slot);
        last = slot;
        size++;
        return slot;
    }

    /** Fill the place reserved for an enclosing async call. */
    void fill(int slot, AutoCloseable action) {
        actions[slot] = action;
    }

    private void grow() {
        int length = size == 0 ? INITIAL_SLOTS : Math.min(capacity, size * 2);
        // Never reserve a past peak for an unrelated small batch.
        if (previousPeak <= size * 8) length = Math.max(length, previousPeak);
        actions = Arrays.copyOf(actions, length);
    }

    // Zero denotes the original adjacent slot. The first out-of-order
    // completion allocates links only for the pages it actually changes.
    private Links links(int slot) {
        int index = slot / PAGE;
        if (pages[index] == null) pages[index] = new Links(Math.min(capacity, PAGE));
        return pages[index];
    }

    private void join(int before, int after) {
        if (before < 0) first = after;
        if (after < 0) last = before;
        if (pages == null || before < 0 || after < 0) return;
        links(before).next[before % PAGE] = after + 1;
        links(after).previous[after % PAGE] = before + 1;
    }

    private int predecessor(int slot, Links page) {
        if (slot == first) return -1;
        int link = page.previous[slot % PAGE];
        return link == 0 ? slot - 1 : link - 1;
    }

    private int successor(int slot) {
        if (slot == last) return -1;
        Links page = pages == null ? null : pages[slot / PAGE];
        int link = page == null ? 0 : page.next[slot % PAGE];
        return link == 0 ? slot + 1 : link - 1;
    }

    void remove(int slot) {
        actions[slot] = null;
        if (--size == 0) {
            resetStorage();
            return;
        }
        if (pages == null && slot == last) {
            last--;
            return;
        }
        if (pages == null) pages = new Links[(capacity + PAGE - 1) / PAGE];
        Links page = links(slot);
        join(predecessor(slot, page), successor(slot));
        // Free slots store the next free index directly.
        page.next[slot % PAGE] = free;
        free = slot;
    }

    /** Worker only after invalidation. No new registrations until empty. */
    AutoCloseable pollFirst() {
        if (first < 0) return null;
        AutoCloseable action = actions[first];
        actions[first] = null;
        first = successor(first);
        if (--size == 0) resetStorage();
        return action;
    }
}
