package io.ominicat.benchmarks;

import io.ominicat.core.Processor;
import io.ominicat.core.spi.PluginRegistry;
import io.ominicat.core.spi.ProcessorDescription;
import io.ominicat.core.spi.ProcessorFactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/** Real SPI and configuration entry points, with no service discovery or processor creation. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class PluginTypeProbe {
    private record Factory(String type) implements ProcessorFactory {
        @Override public Processor create(Map<String, String> options) { throw new AssertionError(); }
    }

    @Param({"short", "ordinary", "limit", "stages", "descriptions", "registration"})
    public String scenario;
    private final Factory[] factories = new Factory[64];
    private final ClassLoader empty = new ClassLoader(null) { };
    private final Map<String, String> options = Map.of();
    private MethodHandle stage;
    private String name;

    @Setup public void open() throws Throwable {
        var type = Class.forName("io.ominicat.server.RuntimeConfig$Stage");
        DeploymentProbe.verify(PluginTypeProbe.class, type);
        DeploymentProbe.verify(PluginTypeProbe.class, ProcessorFactory.class);
        var lookup = MethodHandles.publicLookup();
        stage = lookup.findConstructor(type, MethodType.methodType(void.class, String.class, Map.class))
                .asType(MethodType.methodType(Object.class, String.class, Map.class));
        name = switch (scenario) {
            case "short" -> "echo";
            case "ordinary" -> "conversation-evaluator";
            case "limit" -> "s".repeat(64);
            default -> null;
        };
        for (int i = 0; i < factories.length; i++) factories[i] = new Factory("namespace.stage_" + i + "-v1");
        Object result = construct();
        if (name != null) {
            if (!type.getMethod("type").invoke(result).equals(name)) throw new IllegalStateException("wrong stage");
        } else if (result instanceof PluginRegistry registry) {
            if (registry.types().size() != 64) throw new IllegalStateException("incomplete registry");
            for (Factory factory : factories) {
                if (!registry.types().contains(factory.type())) throw new IllegalStateException("missing type");
            }
        } else {
            var batch = (Object[]) result;
            for (int i = 0; i < batch.length; i++) {
                if (!batch[i].getClass().getMethod("type").invoke(batch[i]).equals(factories[i].type())) {
                    throw new IllegalStateException("wrong type");
                }
            }
        }
    }

    @Benchmark public Object construct() throws Throwable {
        if (name != null) return (Object) stage.invokeExact(name, options);
        if (scenario.equals("registration")) {
            var registry = new PluginRegistry(empty);
            for (Factory factory : factories) registry.register(factory);
            return registry;
        }
        var result = new Object[factories.length];
        for (int i = 0; i < result.length; i++) {
            String id = factories[i].type();
            result[i] = switch (scenario) {
                case "descriptions" -> new ProcessorDescription(id, Optional.empty(), Map.of());
                case "stages" -> (Object) stage.invokeExact(id, options);
                default -> throw new IllegalStateException("unknown scenario");
            };
        }
        return result;
    }
}
