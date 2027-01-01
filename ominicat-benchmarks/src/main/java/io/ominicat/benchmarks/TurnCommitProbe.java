package io.ominicat.benchmarks;

import io.ominicat.conversation.ConversationWindow;
import io.ominicat.conversation.Turn;
import io.ominicat.core.Frame;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;

/** Isolate commit and replay costs with immutable inputs prepared outside the measurement. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class TurnCommitProbe {
    @Param({"fill-1", "fill-8", "fill-256", "fill-10000", "cycle-256", "cycle-10000",
            "duplicate-8", "duplicate-256", "duplicate-10000", "revised-256", "revised-10000",
            "paired-256", "paired-10000", "equalhash-256", "equalhash-10000", "reset-256", "reset-10000"})
    public String scenario;

    private boolean fill;
    private boolean reset;
    private boolean replay;
    private int capacity;
    private Frame.Transcript[] turns;
    private Frame.Transcript[] revisions;
    private boolean paired;
    private int cursor;
    private long evictions;
    private ConversationWindow window;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(TurnCommitProbe.class, ConversationWindow.class);
        int limit = Integer.parseInt(scenario.substring(scenario.indexOf('-') + 1));
        fill = scenario.startsWith("fill-");
        reset = scenario.startsWith("reset-");
        boolean revised = scenario.startsWith("revised-");
        replay = scenario.startsWith("duplicate-") || revised;
        paired = scenario.startsWith("paired-");
        boolean colliding = scenario.startsWith("equalhash-");
        capacity = Math.max(256, limit);
        turns = new Frame.Transcript[fill || reset || replay ? limit : limit * 2];
        if (revised || paired) revisions = new Frame.Transcript[turns.length];
        for (int i = 0; i < turns.length; i++) {
            String id = colliding ? sameHash(i) : "segment-" + i;
            turns[i] = new Frame.Transcript("Ready", "agent", i, i + 1, true, 1, id, 0, "support");
            if (revisions != null) {
                // Distinct objects with updated confidence and revision preserve committed facts.
                revisions[i] = new Frame.Transcript(new String("Ready"), new String("agent"), i, i + 1,
                        true, 0.5, new String(id), 1, new String("support"));
            }
            if (colliding && id.hashCode() != turns[0].segmentId().hashCode()) throw new IllegalStateException(id);
        }
        if (!fill) {
            window = new ConversationWindow(capacity);
            for (int i = 0; i < Math.min(capacity, turns.length); i++) insert(i);
            cursor = replay ? 0 : capacity;
        }
    }

    private static String sameHash(int i) {
        var s = new StringBuilder(30);
        for (int bit = 0; bit < 15; bit++) s.append((i & (1 << bit)) == 0 ? "Aa" : "BB");
        return s.toString();
    }

    @Benchmark public ConversationWindow commit() {
        if (fill || reset) {
            if (fill) window = new ConversationWindow(capacity);
            else window.reset();
            for (int i = 0; i < turns.length; i++) insert(i);
        } else {
            var input = replay && revisions != null ? revisions[cursor] : turns[cursor];
            if (window.add(input) == replay) throw new IllegalStateException("unexpected replay state");
            if (paired && window.add(revisions[cursor])) throw new IllegalStateException("changed revision");
            if (!replay) evictions++;
            if (++cursor == turns.length) cursor = 0;
        }
        return window;
    }

    private void insert(int i) {
        if (!window.add(turns[i])) throw new IllegalStateException("lost committed turn");
    }

    @TearDown(Level.Trial) public void close() {
        var state = window.snapshot();
        int size = Math.min(turns.length, capacity);
        if (state.evictedTurns() != evictions || state.turns().size() != size) {
            throw new IllegalStateException("eviction mismatch");
        }
        int first = fill || replay || reset ? 0 : (cursor + turns.length - capacity) % turns.length;
        for (int i = 0; i < size; i++) {
            var expected = turns[(first + i) % turns.length];
            if (!Turn.from(expected).equals(state.turns().get(i)) || window.add(expected)) {
                throw new IllegalStateException("FIFO or identity mismatch at " + i);
            }
        }
    }
}
