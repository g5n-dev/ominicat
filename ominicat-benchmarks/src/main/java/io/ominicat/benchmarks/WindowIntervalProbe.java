package io.ominicat.benchmarks;

import io.ominicat.conversation.ConversationEvaluatorProcessor;
import io.ominicat.conversation.EvaluationFrame;
import io.ominicat.conversation.PolicyRules;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import java.util.BitSet;
import java.util.List;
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

/** One moving two-speaker evaluation with independently derived global and per-speaker coverage. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class WindowIntervalProbe implements FrameSink {
    @Param({"reversed-256", "gap-256", "overlap-256", "shared-256", "nested-256",
            "reversed-10000", "gap-10000", "overlap-10000", "shared-10000", "nested-10000",
            "varied-256", "varied-10000"})
    public String scenario;

    // A period coprime to both capacities changes which speaker the new turn replaces.
    private static final int[] LENGTHS = {0, 15, 8, 51, 2, 16, 16, 5, 25, 40, 4, 6, 12, 8, 19, 24, 2};
    private record Totals(long duration, long speech, long a, long b) {}
    private Totals[] varied;
    private ConversationEvaluatorProcessor processor;
    private int capacity;
    private int span;
    private long next;
    private Frame expected;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(WindowIntervalProbe.class, ConversationEvaluatorProcessor.class);
        int separator = scenario.indexOf('-');
        capacity = Integer.parseInt(scenario.substring(separator + 1));
        span = switch (scenario.substring(0, separator)) {
            case "gap" -> 8;
            case "overlap" -> 16;
            case "shared" -> 26;
            case "nested" -> 0;
            case "reversed" -> -1;
            case "varied" -> {
                varied = new Totals[LENGTHS.length];
                for (int i = 0; i < varied.length; i++) varied[i] = coverage(i);
                yield 0;
            }
            default -> throw new IllegalArgumentException(scenario);
        };
        processor = new ConversationEvaluatorProcessor("a",
                List.of(PolicyRules.prohibitedPhrase("miss", "impossible")), capacity, 64, true);
        for (int i = 0; i < capacity; i++) append();
        evaluate();
        evaluate();
    }

    private static boolean speakerA(int phase) { return phase % 3 != 1; }

    private Totals coverage(int from) {
        BitSet a = new BitSet();
        BitSet b = new BitSet();
        int duration = 0;
        for (int i = 0; i < capacity; i++) {
            int phase = (from + i) % LENGTHS.length;
            int end = i * 10 + LENGTHS[phase];
            duration = Math.max(duration, end);
            (speakerA(phase) ? a : b).set(i * 10, end);
        }
        int speechA = a.cardinality();
        a.or(b);
        return new Totals(duration, a.cardinality(), speechA, b.cardinality());
    }

    private void append() throws Exception {
        long index = next++;
        boolean a = (index & 1) == 0;
        long begin = 10 * (span < 0 ? index ^ 1L : index);
        long end;
        if (varied != null) {
            int phase = (int) (index % LENGTHS.length);
            a = speakerA(phase);
            end = begin + LENGTHS[phase];
        } else {
            end = begin + (span < 0 ? 8 : span != 0 ? span : a ? 36 : 4);
        }
        expected = new Frame.Transcript("ok", a ? "a" : "b", begin, end, true, -1, "s-" + index, 0, "party");
        processor.process(expected, this);
        if (expected != null) throw new IllegalStateException("missing transcript");
    }

    @Benchmark public EvaluationFrame evaluate() throws Exception {
        append();
        EvaluationFrame result = processor.evaluate();
        long duration, speech, a, b;
        if (varied != null) {
            var totals = varied[(int) ((next - capacity) % LENGTHS.length)];
            duration = totals.duration();
            speech = totals.speech();
            a = totals.a();
            b = totals.b();
        } else if (span < 0) {
            // Swap each adjacent pair. Starting on B adds two positions to the range.
            duration = 10L * (capacity - 1 + ((next - capacity) % 2 == 0 ? 0 : 2)) + 8;
            speech = 8L * capacity;
            a = b = speech / 2;
        } else if (span == 0) {
            // Each long A turn encloses the next B. Only a leading B adds speech outside A.
            boolean firstB = ((next - capacity) & 1) != 0;
            a = 10L * (capacity - 2) + 36;
            b = 2L * capacity;
            duration = a + (firstB ? 10 : 0);
            speech = a + (firstB ? 4 : 0);
        } else {
            duration = 10L * (capacity - 1) + span;
            speech = Math.min(duration, (long) capacity * span);
            a = b = Math.min(10L * (capacity - 2) + span, (long) capacity / 2 * span);
        }
        var metrics = result.metrics();
        if (result.retainedTurns() != capacity || result.evictedTurns() != next - capacity
                || result.score() != 1.0 || result.results().size() != 1 || !result.results().get(0).evidence().isEmpty()
                || metrics.durationMillis() != duration || metrics.speechMillis() != speech
                || metrics.silenceMillis() != duration - speech || metrics.speakerSpeechMillis().size() != 2
                || metrics.speakerSpeechMillis().get("a") != a || metrics.speakerSpeechMillis().get("b") != b) {
            throw new IllegalStateException("wrong moving interval union or policy result");
        }
        return result;
    }

    @Override public void accept(Frame frame) {
        if (frame != expected) throw new IllegalStateException("unexpected output");
        expected = null;
    }

    @TearDown(Level.Trial) public void close() throws Exception { processor.close(); }
}
