package io.ominicat.benchmarks;

import io.ominicat.conversation.ConversationEvaluatorProcessor;
import io.ominicat.conversation.ConversationMetrics;
import io.ominicat.conversation.ConversationSnapshot;
import io.ominicat.conversation.ConversationWindow;
import io.ominicat.conversation.EvaluationFrame;
import io.ominicat.conversation.PolicyRules;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

/** Independent speaker tracks, then shuffled turns with more than two speakers. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class ReorderedDurationProbe implements FrameSink {
    @Param({"skew-256", "skew-10000", "ties-256", "ties-10000", "1-256", "8-256", "32-256", "64-256",
            "1-10000", "8-10000", "32-10000", "64-10000", "256-10000",
            "mixed-256", "mixed-10000", "mixed8-10000", "mixed32-10000", "mixed256-10000",
            "mixed1-10000", "mixed2-10000", "mixed4-10000", "mixed16-10000", "mixed64-10000",
            "mixed8-256", "mixed32-256", "batch8-10000", "batch32-10000", "batch64-10000",
            "batch256-10000", "many-256", "many-10000", "many64-10000"})
    public String scenario;

    private ConversationMetrics[] expected;
    private boolean shuffled;
    private boolean batch;
    private boolean many;
    private ConversationSnapshot initial;
    private ConversationEvaluatorProcessor evaluator;
    private int series;
    private int capacity;
    private int offset;
    private long next;
    private Frame sent;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(ReorderedDurationProbe.class, ConversationEvaluatorProcessor.class);
        String[] parts = scenario.split("-");
        batch = parts[0].startsWith("batch");
        shuffled = batch || parts[0].startsWith("mixed");
        many = parts[0].startsWith("many");
        String count = shuffled ? parts[0].substring(5) : many ? parts[0].substring(4) : parts[0];
        series = !count.isEmpty() && Character.isDigit(count.charAt(0)) ? Integer.parseInt(count) : 0;
        offset = parts[0].equals("ties") ? 30 : 253;
        capacity = Integer.parseInt(parts[1]);
        var window = new ConversationWindow(capacity);
        for (int i = 0; i < capacity; i++) window.add(input(i));
        initial = window.snapshot();
        // Each phase repeats by translation. Outside the measured loop,
        // check each against an occupancy or closed-form oracle independent of the unions.
        expected = new ConversationMetrics[shuffled ? 16 : 2];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = coverage(i + 1);
        }
        if (series == 0) {
            start();
            for (int i = 0; i < 64; i++) step();
        }
    }

    private ConversationMetrics coverage(int from) {
        if (many) {
            // One 8 ms turn per speaker, spaced 10 ms apart. Swapping adjacent
            // pairs changes only the outer bounds of odd-starting windows.
            var durations = new HashMap<String, Long>();
            for (int i = 0; i < capacity; i++) durations.put(i == 0 ? "a" : "s" + i, 8L);
            long duration = 10L * capacity + (from % 2 == 0 ? -2 : 18);
            return new ConversationMetrics(duration, 8L * capacity, duration - 8L * capacity, durations);
        }
        BitSet all = new BitSet();
        var own = new HashMap<String, BitSet>();
        int first = Integer.MAX_VALUE;
        int last = 0;
        for (int i = from; i < from + capacity; i++) {
            var turn = input(i);
            int begin = Math.toIntExact(turn.startMillis());
            int end = Math.toIntExact(turn.endMillis());
            first = Math.min(first, begin);
            last = Math.max(last, end);
            all.set(begin, end);
            own.computeIfAbsent(turn.speaker(), name -> new BitSet()).set(begin, end);
        }
        Map<String, Long> speakers = new HashMap<>();
        own.forEach((name, set) -> speakers.put(name, (long) set.cardinality()));
        long duration = last - first;
        return new ConversationMetrics(duration, all.cardinality(), duration - all.cardinality(), speakers);
    }

    private void start() {
        evaluator = new ConversationEvaluatorProcessor("a", List.of(
                PolicyRules.prohibitedPhrase("miss", "impossible")), capacity, 64, true);
        evaluator.restore(initial);
        next = capacity;
    }

    private Frame.Transcript input(long i) {
        if (many) {
            long start = 10 * (i ^ 1);
            long slot = i % capacity;
            return new Frame.Transcript("ok", slot == 0 ? "a" : "s" + slot, start, start + 8, true, -1,
                    "id-" + i, 0, "speaker");
        }
        if (shuffled) {
            long slot = (i & ~15L) + ((7 * i) & 15);
            long start = 10 * slot;
            String speaker = (i & 1) == 0 ? "a" : (i & 2) == 0 ? "b" : "c";
            return new Frame.Transcript("ok", speaker, start, start + ((i * 27) & 15) * 4, true, -1,
                    "id-" + i, 0, "speaker");
        }
        boolean a = (i & 1) == 0;
        long start = i * 10 + (a ? offset : 0);
        return new Frame.Transcript("ok", a ? "a" : "b", start, start + (a ? 44 : 8), true, -1,
                "id-" + i, 0, "speaker");
    }

    @Benchmark public EvaluationFrame evaluate() throws Exception {
        if (series == 0) return step();
        start();
        try {
            for (int i = 1; i < series; i++) step();
            return step();
        } finally { close(); }
    }

    private void commit() throws Exception {
        sent = input(next++);
        evaluator.process(sent, this);
        if (sent != null) throw new IllegalStateException("input was not forwarded");
    }

    private EvaluationFrame step() throws Exception {
        if (batch) {
            // Evaluate every eighth commit to exercise gaps between reports.
            for (int i = 1; i < 8; i++) commit();
        }
        var metrics = expected[(int) (next % expected.length)];
        commit();
        var result = evaluator.evaluate();
        if (result.retainedTurns() != capacity || result.evictedTurns() != next - capacity
                || result.score() != 1.0 || result.results().size() != 1 || !result.results().get(0).evidence().isEmpty()
                || !metrics.equals(result.metrics())) {
            throw new IllegalStateException("incorrect duration or policy output");
        }
        return result;
    }

    @Override public void accept(Frame frame) {
        if (frame != sent) throw new IllegalStateException("unexpected output");
        sent = null;
    }

    @TearDown(Level.Trial) public void close() {
        if (evaluator != null) evaluator.close();
        evaluator = null;
    }
}
