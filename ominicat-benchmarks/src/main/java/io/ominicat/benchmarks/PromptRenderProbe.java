package io.ominicat.benchmarks;

import io.ominicat.conversation.PromptTemplateProcessor;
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
import org.openjdk.jmh.infra.Blackhole;

/** Run the historical insertion, eviction, output and reset oracle against a complete deployment. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class PromptRenderProbe {
    @Param({"32-none", "32-full", "32-trimmed", "256-none", "256-full", "256-trimmed",
            "10000-none", "10000-full", "10000-trimmed"})
    public String scenario;
    private final PromptCostProbe probe = new PromptCostProbe();

    @Setup(Level.Trial) public void setup() throws Exception {
        DeploymentProbe.verify(PromptRenderProbe.class, PromptTemplateProcessor.class);
        DeploymentProbe.verify(PromptCostProbe.class, PromptTemplateProcessor.class);
        String[] options = scenario.split("-");
        probe.maxTurns = Integer.parseInt(options[0]);
        probe.history = options[1];
        probe.setup();
    }

    @Benchmark public void render(Blackhole blackhole) throws Exception { probe.render(blackhole); }

    @TearDown(Level.Trial) public void close() { probe.teardown(); }
}
