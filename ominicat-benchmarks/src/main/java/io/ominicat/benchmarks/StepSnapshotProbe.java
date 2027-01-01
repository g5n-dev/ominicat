package io.ominicat.benchmarks;

import io.ominicat.conversation.flow.StepFlowProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import java.util.Arrays;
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

/** Bounded deduplication checkpoints, including commits without a step transition. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class StepSnapshotProbe {
    @Param({"read-32", "read-1024", "read-10000", "commit-32", "commit-1024", "commit-10000",
            "write-32", "write-1024", "write-10000", "restore-32", "restore-1024", "restore-10000"})
    public String scenario;

    private static final FrameSink NO_OUTPUT = frame -> { throw new IllegalStateException("unexpected step output"); };
    private StepFlowProcessor flow;
    private Frame.Transcript[] input;
    private int capacity, first;
    private boolean commit, restore, writeOnly;
    private StepFlowProcessor.Snapshot left, right;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(StepSnapshotProbe.class, StepFlowProcessor.class);
        capacity = Integer.parseInt(scenario.substring(scenario.indexOf('-') + 1));
        writeOnly = scenario.startsWith("write");
        commit = writeOnly || scenario.startsWith("commit");
        restore = scenario.startsWith("restore");
        var step = new StepFlowProcessor.Step("check", "", List.of());
        flow = new StepFlowProcessor("v1", "check", "user", List.of(step), capacity);
        flow.process(new Frame.Control(Frame.Signal.START), ignored -> {});
        input = new Frame.Transcript[capacity + 1];
        for (int i = 0; i <= capacity; i++) {
            input[i] = new Frame.Transcript("ok", "caller", i, i + 1L, true, 1, "id-" + i, 0, "user");
            if (i < capacity) flow.process(input[i], NO_OUTPUT);
        }
        left = flow.snapshot();
        right = new StepFlowProcessor.Snapshot("v1", "check", 0, true,
                Arrays.stream(input, 1, input.length).map(Frame.Transcript::segmentId).toList());
        verifyAll();
    }

    @Benchmark public StepFlowProcessor.Snapshot checkpoint() throws Exception {
        if (commit) {
            int next = first == 0 ? capacity : first - 1;
            flow.process(input[next], NO_OUTPUT);
            if (++first == input.length) first = 0;
            if (writeOnly) return null;
        } else if (restore) {
            first = 1 - first;
            flow.restore(first == 0 ? left : right);
        }
        var snapshot = flow.snapshot();
        if (!snapshot.started() || snapshot.revision() != 0 || !snapshot.currentStep().equals("check")
                || !snapshot.definitionVersion().equals("v1") || snapshot.committedSegmentIds().size() != capacity) {
            throw new IllegalStateException("invalid step state");
        }
        check(snapshot, 0);
        check(snapshot, capacity / 2);
        check(snapshot, capacity - 1);
        return snapshot;
    }

    private void check(StepFlowProcessor.Snapshot snapshot, int index) {
        String expected = input[(first + index) % input.length].segmentId();
        if (!snapshot.committedSegmentIds().get(index).equals(expected)) throw new IllegalStateException("wrong ID order");
    }

    private void verifyAll() {
        var snapshot = flow.snapshot();
        for (int i = 0; i < capacity; i++) check(snapshot, i);
    }

    @TearDown(Level.Trial) public void close() throws Exception {
        verifyAll();
        flow.close();
    }
}
