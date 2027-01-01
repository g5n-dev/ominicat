package io.ominicat.conversation;

import java.util.Arrays;

/**
 * Duration covered by unordered intervals, including nested turns. A start contributes
 * +1 to the sweep depth, an end -1. In a complete union a depth of zero means silence.
 * Each subtree caches the length at its minimum prefix depth, relative to zero at entry.
 * Sorted leaves split on the highest differing bit of nonnegative millisecond timestamps,
 * so any path has at most 63 branches, even for adversarial insertion order.
 */
final class IntervalCoverage {
    private Node root;

    // Keep the immutable first turn until a second one requires a tree.
    private Turn single;

    void add(Turn turn) {
        if (root == null) {
            if (single == null) {
                single = turn;
                return;
            }
            change(single, 1);
            single = null;
        }
        change(turn, 1);
    }

    void remove(Turn turn) {
        if (single != null) single = null;
        else change(turn, -1);
    }

    private void change(Turn turn, int direction) {
        root = update(root, turn.startMillis(), direction, direction);
        root = update(root, turn.endMillis(), -direction, direction);
    }

    boolean isEmpty() { return root == null && single == null; }
    long duration() {
        if (single != null) return single.endMillis() - single.startMillis();
        return root == null ? 0 : root.last - root.first;
    }
    long speech() { return root == null ? duration() : duration() - root.minimumMillis; }

    private static Node update(Node node, long time, int delta, int references) {
        if (node == null) return new Leaf().update(time, delta, references);
        if (node instanceof Leaf leaf) return leaf.update(time, delta, references);
        Branch branch = (Branch) node;
        long bit = Long.highestOneBit(node.first ^ time);
        if (bit > branch.bit) {
            var added = new Leaf().update(time, delta, references);
            return time < node.first ? new Branch(bit, added, node) : new Branch(bit, node, added);
        }
        if ((time & branch.bit) == 0) {
            branch.left = update(branch.left, time, delta, references);
            if (branch.left == null) return branch.right;
        } else {
            branch.right = update(branch.right, time, delta, references);
            if (branch.right == null) return branch.left;
        }
        // Merge at half capacity to avoid split/merge churn on adjacent evictions.
        if (references < 0 && branch.left instanceof Leaf l && branch.right instanceof Leaf r
                && l.size + r.size <= Leaf.CAPACITY / 2) {
            r.copy(0, l, l.size, r.size);
            l.size += r.size;
            l.refresh();
            return l;
        }
        branch.combine();
        return branch;
    }

    private abstract static class Node {
        long first;
        long last;
        int sum;
        int minimum;
        long minimumMillis;
    }

    private static final class Branch extends Node {
        final long bit;
        Node left;
        Node right;

        Branch(long bit, Node left, Node right) {
            this.bit = bit;
            this.left = left;
            this.right = right;
            combine();
        }

        void combine() {
            first = left.first;
            last = right.last;
            sum = left.sum + right.sum;
            // A right prefix starts at the depth left over from the left child.
            // Count the intervening gap at that same depth exactly once.
            int rightMinimum = left.sum + right.minimum;
            minimum = Math.min(left.minimum, rightMinimum);
            minimumMillis = (left.minimum == minimum ? left.minimumMillis : 0)
                    + (left.sum == minimum ? right.first - left.last : 0)
                    + (rightMinimum == minimum ? right.minimumMillis : 0);
        }
    }

    private static final class Leaf extends Node {
        static final int CAPACITY = 16;
        int size;
        final long[] times = new long[CAPACITY + 1];
        // Each timestamp has a depth delta and a reference count. Even if
        // the entire window has a single timestamp, both fit in signed shorts.
        final short[] sweep = new short[2 * (CAPACITY + 1)];

        Node update(long time, int delta, int references) {
            int i = Arrays.binarySearch(times, 0, size, time);
            if (i < 0) {
                i = ~i;
                copy(i, this, i + 1, size - i);
                size++;
                times[i] = time;
                sweep[2 * i] = (short) delta;
                sweep[2 * i + 1] = (short) references;
            } else {
                sweep[2 * i] += delta;
                // Net zero does not imply absence. A tie or a zero-length turn
                // can still set the first or last endpoint of the window.
                sweep[2 * i + 1] += references;
                if (sweep[2 * i + 1] == 0) {
                    if (--size == 0) return null;
                    copy(i + 1, this, i, size - i);
                }
            }
            if (size <= CAPACITY) {
                refresh();
                return this;
            }
            long bit = Long.highestOneBit(times[0] ^ times[size - 1]);
            int middle = 1;
            while ((times[middle] & bit) == 0) middle++;
            Leaf right = new Leaf();
            right.size = size - middle;
            copy(middle, right, 0, right.size);
            size = middle;
            refresh();
            right.refresh();
            return new Branch(bit, this, right);
        }

        void copy(int from, Leaf other, int to, int length) {
            if (length == 0) return;
            System.arraycopy(times, from, other.times, to, length);
            System.arraycopy(sweep, 2 * from, other.sweep, 2 * to, 2 * length);
        }

        void refresh() {
            first = times[0];
            last = times[size - 1];
            minimumMillis = minimum = sum = 0;
            for (int i = 0; i < size; i++) {
                if (i > 0 && sum == minimum) minimumMillis += times[i] - times[i - 1];
                sum += sweep[2 * i];
                if (sum < minimum) {
                    minimum = sum;
                    minimumMillis = 0;
                }
            }
        }
    }
}
