package io.ominicat.benchmarks;

import io.ominicat.conversation.ConversationEvaluatorProcessor;
import io.ominicat.conversation.EvaluationFrame;
import io.ominicat.conversation.PolicyRules;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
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

/** Change the duration of the replacement at each commit and check all speaker totals. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class SpeakerTotalsProbe implements FrameSink {
    @Param({"1-256", "2-256", "8-256", "64-256", "1-10000", "2-10000", "16-10000"})
    public String scenario;
    private ConversationEvaluatorProcessor processor;
    private int capacity;
    private long next;
    private long speech;
    private String[] names;
    private long[] millis;
    private Frame expected;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(SpeakerTotalsProbe.class, ConversationEvaluatorProcessor.class);
        int split = scenario.indexOf('-');
        int speakers = Integer.parseInt(scenario.substring(0, split));
        capacity = Integer.parseInt(scenario.substring(split + 1));
        if (capacity % speakers != 0) throw new IllegalArgumentException(scenario);
        names = new String[speakers];
        for (int i = 0; i < speakers; i++) names[i] = "speaker-" + i;
        millis = new long[speakers];
        processor = new ConversationEvaluatorProcessor(names[0],
                List.of(PolicyRules.prohibitedPhrase("miss", "impossible")), capacity, 64, true);
        for (int i = 0; i < capacity; i++) append();
        evaluate();
        evaluate();
    }

    private long append() throws Exception {
        long index = next++;
        int speaker = (int) (index % names.length);
        long begin = 10 * index;
        long length = 1 + (index / capacity + speaker) % 8;
        long evicted = index < capacity ? 0 : length == 1 ? 8 : length - 1;
        speech += length - evicted;
        millis[speaker] += length - evicted;
        expected = new Frame.Transcript("ok", names[speaker], begin, begin + length, true, -1,
                "s-" + index, 0, "party");
        processor.process(expected, this);
        if (expected != null) throw new IllegalStateException("missing transcript");
        return length;
    }

    @Benchmark public EvaluationFrame evaluate() throws Exception {
        long duration = 10L * (capacity - 1) + append();
        EvaluationFrame result = processor.evaluate();
        var metrics = result.metrics();
        var totals = metrics.speakerSpeechMillis();
        if (result.retainedTurns() != capacity || result.evictedTurns() != next - capacity
                || result.score() != 1.0 || metrics.durationMillis() != duration
                || metrics.speechMillis() != speech || metrics.silenceMillis() != duration - speech
                || totals.size() != names.length) {
            throw new IllegalStateException("wrong duration or policy report");
        }
        for (int i = 0; i < names.length; i++) {
            if (totals.get(names[i]) != millis[i]) throw new IllegalStateException("wrong speaker total");
        }
        return result;
    }

    @Override public void accept(Frame frame) {
        if (frame != expected) throw new IllegalStateException("unexpected output");
        expected = null;
    }

    @TearDown(Level.Trial) public void close() throws Exception { processor.close(); }
}
