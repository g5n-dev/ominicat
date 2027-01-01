package io.ominicat.server;

import io.ominicat.core.EnvelopeProcessor;
import io.ominicat.core.Pipeline;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.PluginRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Validates configured stages and owns partial construction until a complete chain is returned. */
final class PipelineAssembly {
    private final List<RuntimeConfig.Stage> stages;
    private final PluginRegistry plugins;

    PipelineAssembly(List<RuntimeConfig.Stage> stages, PluginRegistry plugins) {
        this.stages = List.copyOf(stages);
        this.plugins = Objects.requireNonNull(plugins, "plugins");
        var installed = plugins.types();
        for (RuntimeConfig.Stage stage : this.stages) {
            if (!installed.contains(stage.type())) {
                throw new IllegalArgumentException("Unknown processor type '" + stage.type() + "'; installed: " + installed);
            }
        }
    }

    Pipeline create(ActivitySession activity, BooleanSupplier stopped, SessionDeadline startup,
                    DeadlineStage.Check check) {
        Processor[] processors = new Processor[stages.size()];
        try {
            var builder = Pipeline.builder();
            for (int index = 0; index < stages.size(); index++) {
                if (stopped.getAsBoolean()) throw new CancellationException("session closed during initialization");
                if (startup != null) startup.check();
                RuntimeConfig.Stage stage = stages.get(index);
                Processor processor = plugins.createInterruptibly(stage.type(), stage.options());
                claim(processors, index, processor);
                Processor decorated = EnvelopeProcessor.wrap(processor);
                if (activity != null) decorated = activity.wrap(decorated, index, stage.type());
                builder.add(DeadlineStage.wrap(decorated, check));
            }
            var pipeline = builder.build();
            if (stopped.getAsBoolean()) throw new CancellationException("session closed during initialization");
            if (startup != null) startup.complete();
            return pipeline;
        } catch (Throwable failure) {
            // Partial construction can also stop because close() interrupted a factory.
            boolean interrupted = Thread.interrupted();
            if (failure instanceof InterruptedException) {
                interrupted = true;
                failure = new CancellationException("interrupted during initialization").initCause(failure);
            }
            for (int index = processors.length - 1; index >= 0; index--) {
                Processor processor = processors[index];
                if (processor == null) continue;
                try { processor.close(); }
                catch (Throwable cleanup) {
                    if (cleanup instanceof InterruptedException) interrupted = true;
                    if (cleanup != failure) failure.addSuppressed(cleanup);
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
            if (failure instanceof Error error) throw error;
            if (failure instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException("Processor initialization failed", failure);
        }
    }

    // A fresh decorator would hide a duplicate from Pipeline.Builder. Claim
    // each raw identity once, before wrapping or taking cleanup responsibility.
    private static void claim(Processor[] owned, int index, Processor processor) {
        // RuntimeConfig limits a chain to 64 stages. Never call plugin equals or hashCode.
        // The new slot ends the scan. Remove it on a match so only the first owner closes it.
        owned[index] = processor;
        int first = 0;
        while (owned[first] != processor) first++;
        if (first < index) {
            owned[index] = null;
            throw new ReusedProcessorException(index, first);
        }
    }

    private static final class ReusedProcessorException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        ReusedProcessorException(int index, int previous) {
            super("Configuration rejected by stage #" + (index + 1) + " because its factory reused the processor"
                    + " from stage #" + (previous + 1) + ". Return a fresh instance for each stage.");
        }
    }

    void preflight() {
        Processor[] instances = new Processor[stages.size()];
        List<Throwable> problems = new ArrayList<>();
        int rejectedStage = -1;
        int stageIndex = 0;
        try {
            for (RuntimeConfig.Stage stage : stages) {
                claim(instances, stageIndex, plugins.create(stage.type(), stage.options()));
                stageIndex++;
            }
        } catch (Throwable rejected) {
            problems.add(rejected);
            rejectedStage = stageIndex;
        } finally {
            for (int index = stageIndex - 1; index >= 0; index--) {
                try { instances[index].close(); }
                catch (Throwable cleanupFailure) {
                    if (cleanupFailure instanceof InterruptedException) Thread.currentThread().interrupt();
                    problems.add(cleanupFailure);
                    if (rejectedStage < 0) rejectedStage = index;
                }
            }
        }
        for (Throwable problem : problems) {
            if (problem instanceof Error fatal) {
                for (Throwable other : problems) if (other != fatal) fatal.addSuppressed(other);
                throw fatal;
            }
        }
        if (problems.isEmpty()) return;
        // Report the two indices without attaching plugin or cleanup exceptions.
        if (problems.get(0) instanceof ReusedProcessorException duplicate) {
            throw new IllegalArgumentException(duplicate.getMessage());
        }
        throw configurationError(rejectedStage);
    }

    private IllegalArgumentException configurationError(int index) {
        RuntimeConfig.Stage stage = stages.get(index);
        List<String> keys = stage.options().keySet().stream()
                .filter(key -> key.matches("[A-Za-z][A-Za-z0-9._-]{0,127}")).sorted().toList();
        // Factory exceptions can contain option or credential values; do not attach their causes.
        return new IllegalArgumentException("Configuration rejected by stage #" + (index + 1)
                + " ('" + stage.type() + "'); option keys: " + keys
                + ". Check required options, numeric limits and referenced environment variables.");
    }
}
