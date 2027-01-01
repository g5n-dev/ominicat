package io.ominicat.conversation;

import io.ominicat.core.Frame;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Session-confined, bounded final-transcript state. Deduplication covers the retained window. */
public final class ConversationWindow {
    public static final int DEFAULT_MAX_TURNS = 256;
    public static final int DEFAULT_MAX_TEXT_CHARS = 8192;

    private final int maxTurns;
    private final int maxTextChars;
    // Grow on demand. Once full, overwrite the oldest position without shifting all turns.
    private Turn[] turns;
    private int first;
    private int size;
    private Map<String, Turn> segments = new HashMap<>();
    private long evictedTurns;
    private ConversationSnapshot cachedSnapshot;

    public ConversationWindow(int maxTurns, int maxTextChars) {
        if (maxTurns < 1 || maxTurns > 10_000) {
            throw new IllegalArgumentException("maxTurns must be between 1 and 10000");
        }
        if (maxTextChars < 1 || maxTextChars > 1_048_576) {
            throw new IllegalArgumentException("maxTextChars must be between 1 and 1048576");
        }
        this.maxTurns = maxTurns;
        turns = new Turn[Math.min(16, maxTurns)];
        this.maxTextChars = maxTextChars;
    }

    public ConversationWindow(int maxTurns) {
        this(maxTurns, DEFAULT_MAX_TEXT_CHARS);
    }

    /** Restore externally retained state; no storage or checkpoint I/O is performed. */
    public ConversationWindow(int maxTurns, int maxTextChars, ConversationSnapshot snapshot) {
        this(maxTurns, maxTextChars);
        restore(snapshot);
    }

    /** Returns true only when a new final turn was retained. */
    public boolean add(Frame.Transcript transcript) {
        if (!transcript.finalResult()) {
            return false;
        }
        checkLimits(transcript.text(), transcript.speaker());
        Turn turn = Turn.from(transcript);
        Turn committed = segments.get(turn.segmentId());
        if (committed != null) {
            checkReplay(committed, turn);
            return false;
        }
        if (size == maxTurns) {
            long nextEvictedTurns = Math.incrementExact(evictedTurns);
            segments.remove(turns[first].segmentId());
            turns[first] = turn;
            if (++first == maxTurns) first = 0;
            evictedTurns = nextEvictedTurns;
        } else {
            if (size == turns.length) turns = Arrays.copyOf(turns, Math.min(maxTurns, size * 2));
            turns[size++] = turn;
        }
        cachedSnapshot = null;
        segments.put(turn.segmentId(), turn);
        return true;
    }

    int capacity() { return maxTurns; }
    int size() { return size; }

    /** Read only within this serialized operation. Index zero is always the oldest retained turn. */
    Turn turn(int index) {
        Objects.checkIndex(index, size);
        int slot = first + index;
        return turns[slot < maxTurns ? slot : slot - maxTurns];
    }

    long evictedTurns() { return evictedTurns; }

    public ConversationSnapshot snapshot() {
        if (cachedSnapshot == null) {
            List<Turn> retained = retainedTurns();
            cachedSnapshot = new ConversationSnapshot(retained, evictedTurns, ConversationMetrics.from(retained));
        }
        return cachedSnapshot;
    }

    /** Immutable retained data for consumers that do not need interval metrics. */
    List<Turn> retainedTurns() {
        if (first == 0 && size == turns.length) return List.of(turns);
        Turn[] ordered = new Turn[size];
        int tail = size - first;
        System.arraycopy(turns, first, ordered, 0, tail);
        if (first != 0) System.arraycopy(turns, 0, ordered, tail, first);
        return List.of(ordered);
    }

    /** Drops retained state and resets the eviction count for a new conversation segment. */
    public void reset() {
        Arrays.fill(turns, 0, size, null);
        size = 0;
        first = 0;
        segments.clear();
        evictedTurns = 0;
        cachedSnapshot = null;
    }

    /** Replace state atomically after fully validating a snapshot against this window's limits. */
    public void restore(ConversationSnapshot snapshot) {
        if (snapshot.turns().size() > maxTurns) {
            throw new IllegalArgumentException("snapshot exceeds maxTurns=" + maxTurns);
        }
        // Turn already validates the immutable transcript facts. Only the
        // destination limits, uniqueness and derived metrics remain to check.
        List<Turn> retained = snapshot.turns();
        var index = new HashMap<String, Turn>(Math.max(16, retained.size() * 4 / 3 + 1));
        for (Turn turn : retained) {
            checkLimits(turn.text(), turn.speaker());
            Turn previous = index.putIfAbsent(turn.segmentId(), turn);
            if (previous != null) {
                checkReplay(previous, turn);
                throw new IllegalArgumentException("snapshot contains duplicate segmentId=" + turn.segmentId());
            }
        }
        var metrics = ConversationMetrics.from(retained);
        if (!metrics.equals(snapshot.metrics())) {
            throw new IllegalArgumentException("snapshot metrics do not match retained turns");
        }
        var verified = new ConversationSnapshot(retained, snapshot.evictedTurns(), metrics);
        turns = retained.toArray(new Turn[Math.max(retained.size(), Math.min(16, maxTurns))]);
        first = 0;
        size = retained.size();
        segments = index;
        evictedTurns = verified.evictedTurns();
        cachedSnapshot = verified;
    }

    private void checkLimits(String text, String speaker) {
        if (text.length() > maxTextChars) {
            throw new IllegalArgumentException("transcript exceeds maxTextChars=" + maxTextChars);
        }
        if (speaker.length() > 128) {
            throw new IllegalArgumentException("speaker must not exceed 128 characters");
        }
    }

    private static void checkReplay(Turn committed, Turn turn) {
        if (!sameCommittedFacts(committed, turn)) {
            throw new IllegalArgumentException("conflicting final transcript for segmentId=" + turn.segmentId());
        }
    }

    private static boolean sameCommittedFacts(Turn first, Turn second) {
        return first.speaker().equals(second.speaker()) && first.text().equals(second.text())
                && first.startMillis() == second.startMillis() && first.endMillis() == second.endMillis()
                && first.role().equals(second.role());
    }
}
