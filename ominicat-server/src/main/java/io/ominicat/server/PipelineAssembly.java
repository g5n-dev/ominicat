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
        List<Processor> processors = new ArrayList<>(stages.size());
        try {
            var builder = Pipeline.builder();
            for (int index = 0; index < stages.size(); index++) {
                if (stopped.getAsBoolean()) throw new CancellationException("session closed during initialization");
                if (startup != null) startup.check();
                RuntimeConfig.Stage stage = stages.get(index);
                Processor processor = plugins.createInterruptibly(stage.type(), stage.options());
                processors.add(processor);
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
            for (int index = processors.size() - 1; index >= 0; index--) {
                Processor processor = processors.get(index);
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

    void preflight() {
        List<Processor> instances = new ArrayList<>();
        List<Throwable> problems = new ArrayList<>();
        int rejectedStage = -1;
        int stageIndex = 0;
        try {
            for (RuntimeConfig.Stage stage : stages) {
                instances.add(plugins.create(stage.type(), stage.options()));
                stageIndex++;
            }
        } catch (Throwable rejected) {
            problems.add(rejected);
            rejectedStage = stageIndex;
        } finally {
            for (int index = instances.size() - 1; index >= 0; index--) {
                try { instances.get(index).close(); }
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
        if (!problems.isEmpty()) throw configurationError(rejectedStage);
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
