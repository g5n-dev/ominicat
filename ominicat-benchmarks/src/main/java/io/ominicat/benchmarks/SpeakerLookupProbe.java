package io.ominicat.benchmarks;

import io.ominicat.conversation.ConversationEvaluatorProcessor;
import io.ominicat.conversation.EvaluationFrame;
import io.ominicat.conversation.PolicyRules;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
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

/** Moving embedded report reader that looks up one speaker rather than walking the entire map. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class SpeakerLookupProbe implements FrameSink {
    @Param({"steady-256", "steady-10000", "variable-256", "variable-10000",
            "rare-256", "rare-10000", "replace-256", "replace-10000"})
    public String scenario;
    private ConversationEvaluatorProcessor processor;
    private long next;
    private long speech;
    private int capacity;
    private int varyEvery;
    private boolean rotate;
    private Frame sent;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(SpeakerLookupProbe.class, ConversationEvaluatorProcessor.class);
        String[] parts = scenario.split("-");
        capacity = Integer.parseInt(parts[1]);
        rotate = parts[0].equals("replace");
        varyEvery = switch (parts[0]) {
            case "steady", "replace" -> 0;
            case "variable" -> 1;
            case "rare" -> 32;
            default -> throw new IllegalArgumentException(scenario);
        };
        processor = new ConversationEvaluatorProcessor("a", List.of(
                PolicyRules.prohibitedPhrase("miss", "impossible")), capacity, 64, true);
        next = speech = 0;
        for (int i = 0; i < capacity; i++) append();
        for (int i = 0; i < 64; i++) evaluate();
        checkAll();
    }

    private String speaker(long i) {
        long slot = i % capacity;
        if (slot == 0) return "a";
        return "s" + (rotate ? i : slot);
    }

    private int length(long i) {
        if (varyEvery > 0 && (i % capacity) % varyEvery == 0 && (i / capacity & 1) != 0) return 6;
        return 8;
    }

    private static long start(long i) { return 10 * (i ^ 1); }

    private void append() throws Exception {
        long i = next++;
        if (i >= capacity) speech -= length(i - capacity);
        speech += length(i);
        sent = new Frame.Transcript("ok", speaker(i), start(i), start(i) + length(i),
                true, -1, "id-" + i, 0, "speaker");
        processor.process(sent, this);
        if (sent != null) throw new IllegalStateException("transcript not forwarded");
    }

    @Benchmark public EvaluationFrame evaluate() throws Exception {
        append();
        var result = processor.evaluate();
        var metrics = result.metrics();
        long first = next - capacity;
        long last = next - 1;
        long right = last & ~1L;
        long duration = start(right) + length(right) - 10 * (first & ~1L);
        if (result.retainedTurns() != capacity || result.evictedTurns() != first || result.score() != 1.0
                || result.results().size() != 1 || !result.results().get(0).evidence().isEmpty()
                || metrics.durationMillis() != duration || metrics.speechMillis() != speech
                || metrics.silenceMillis() != duration - speech || metrics.speakerSpeechMillis().size() != capacity
                || metrics.speakerSpeechMillis().get(speaker(last)) != length(last)) {
            throw new IllegalStateException("speaker duration or enclosing report mismatch");
        }
        return result;
    }

    private void checkAll() throws Exception {
        Map<String, Long> totals = processor.evaluate().metrics().speakerSpeechMillis();
        if (totals.size() != capacity) throw new IllegalStateException("wrong number of speakers");
        for (long i = next - capacity; i < next; i++) {
            if (totals.get(speaker(i)) != length(i)) throw new IllegalStateException("stale speaker");
        }
    }

    @Override public void accept(Frame frame) {
        if (frame != sent) throw new IllegalStateException("unexpected frame");
        sent = null;
    }

    @TearDown(Level.Trial) public void close() throws Exception {
        try { checkAll(); }
        finally { processor.close(); }
    }
}
