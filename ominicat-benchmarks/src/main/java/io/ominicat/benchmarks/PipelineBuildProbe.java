package io.ominicat.benchmarks;

import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Pipeline;
import io.ominicat.core.Processor;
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

/** Reuse stateless stage instances. Every build starts with an empty builder. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class PipelineBuildProbe implements FrameSink {
    @Param({"build-1", "build-4", "build-16", "build-64", "mixed-4", "mixed-64", "first-4", "first-64",
            "steady-1", "steady-4", "steady-16", "build-0", "build-3", "build-5", "build-9", "build-33",
            "build-63", "mixed-5", "first-0", "first-1", "first-5", "steady-0", "steady-5"})
    public String scenario;

    private final Frame source = new Frame.Text("synthetic-build");
    private Processor[] stages;
    private boolean mixed;
    private boolean dispatch;
    private boolean steady;
    private Pipeline last;
    private int entered;
    private int emitted;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(PipelineBuildProbe.class, Pipeline.class);
        int split = scenario.indexOf('-');
        String mode = scenario.substring(0, split);
        stages = new Processor[Integer.parseInt(scenario.substring(split + 1))];
        mixed = mode.equals("mixed");
        steady = mode.equals("steady");
        dispatch = steady || mode.equals("first");
        if (!mixed && !dispatch && !mode.equals("build")) throw new IllegalArgumentException(scenario);
        for (int i = 0; i < stages.length; i++) {
            int index = i;
            stages[i] = (frame, next) -> {
                if (frame != source || entered++ != index) throw new AssertionError("stage order");
                next.accept(frame);
            };
        }
        if (mixed) stages[stages.length - 1] = (AsyncProcessor) (frame, out) -> {
            throw new AssertionError("asynchronous stage on direct path");
        };
        last = build();
        checkLast();
    }

    private Pipeline build() {
        var builder = Pipeline.builder();
        for (Processor stage : stages) builder.add(stage);
        return builder.build();
    }

    @Benchmark public Pipeline invoke() throws Exception {
        if (!steady) last = build();
        if (dispatch) verifyDispatch();
        return last;
    }

    @Override public void accept(Frame frame) {
        if (frame != source || ++emitted != 1 || entered != stages.length) throw new AssertionError("terminal");
    }

    private void verifyDispatch() throws Exception {
        entered = emitted = 0;
        last.process(source, this);
        if (emitted != 1 || entered != stages.length) throw new AssertionError("incomplete dispatch");
    }

    @TearDown(Level.Trial) public void checkLast() throws Exception {
        if (!mixed) {
            verifyDispatch();
            return;
        }
        try {
            last.process(source, this);
            throw new AssertionError("mixed pipeline accepted a direct call");
        } catch (IllegalStateException expected) {
            if (entered != 0 || emitted != 0) throw new AssertionError("partial call before rejection");
        }
    }
}
