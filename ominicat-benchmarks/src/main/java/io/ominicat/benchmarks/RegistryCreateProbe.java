package io.ominicat.benchmarks;

import io.ominicat.core.Processor;
import io.ominicat.core.WorkerThreads;
import io.ominicat.core.spi.PluginRegistry;
import io.ominicat.core.spi.ProcessorFactory;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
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

/** Separate the cost of serial creation from fixed work submitted by eight callers. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class RegistryCreateProbe {
    @Param({"legacy", "echo", "policies", "legacy-8", "echo-8", "policies-8"})
    public String scenario;
    private final PluginRegistry registry = new PluginRegistry();
    private WorkerThreads.TaskExecutor workers;
    private String type;
    private Map<String, String> options;
    private Class<?> expected;
    private int count;

    @Setup(Level.Trial) public void open() throws Exception {
        DeploymentProbe.verify(RegistryCreateProbe.class, PluginRegistry.class);
        registry.register(new ProcessorFactory() {
            @Override public String type() { return "legacy"; }
            @Override public Processor create(Map<String, String> options) { return (frame, next) -> next.accept(frame); }
        });
        boolean batch = scenario.endsWith("-8");
        boolean policies = scenario.startsWith("policies");
        type = policies ? "conversation-evaluator" : scenario.split("-")[0];
        options = policies ? Map.of("requiredPhrases",
                IntStream.range(0, 32).mapToObj(i -> "verify order item " + i).collect(Collectors.joining(","))) : Map.of();
        count = !batch ? 1 : policies ? 8 : 256;
        try (var processor = registry.create(type, options)) { expected = processor.getClass(); }
        if (batch) workers = WorkerThreads.executor("factory-caller-", 8);
    }

    @Benchmark public int create() throws Exception {
        if (workers == null) return batch();
        var tasks = new ArrayList<Future<Integer>>(8);
        for (int i = 0; i < 8; i++) tasks.add(workers.submit(this::batch));
        int total = 0;
        for (var task : tasks) total += task.get(10, TimeUnit.SECONDS);
        if (total != count * 8) throw new IllegalStateException("incomplete batch");
        return total;
    }

    private int batch() throws Exception {
        for (int i = 0; i < count; i++) {
            try (var processor = registry.create(type, options)) {
                if (processor.getClass() != expected) throw new IllegalStateException("wrong processor");
            }
        }
        return count;
    }

    @TearDown(Level.Trial) public void close() {
        if (workers != null) workers.close();
    }
}
