package io.ominicat.server;

import io.ominicat.core.spi.PluginRegistry;
import java.util.Collections;
import java.util.Map;

/** The server validates all stages and retains their identities until reverse cleanup. */
public final class EchoPreflight {
    private static final int CHECKS = 32;

    public static void main(String[] args) throws Exception {
        String scenario = args[0];
        int count = switch (scenario) {
            case "one" -> 1;
            case "sixteen" -> 16;
            case "sixty-four" -> 64;
            default -> throw new IllegalArgumentException("unknown stage count");
        };
        var echo = new RuntimeConfig.Stage("echo", Map.of());
        var registry = new PluginRegistry();
        var assembly = new PipelineAssembly(Collections.nCopies(count, echo), registry);
        // Ensure the probe observes the error path as well as the successful fast path.
        try {
            var invalid = new RuntimeConfig.Stage("echo", Map.of("unexpected", "value"));
            new PipelineAssembly(Collections.singletonList(invalid), registry).preflight();
            throw new AssertionError("invalid echo configuration accepted");
        } catch (IllegalArgumentException expected) {
            if (!expected.getMessage().contains("stage #1")) throw expected;
        }
        TransportTrial.run(scenario, 1, 4096, 8192, index -> {
            for (int i = 0; i < CHECKS; i++) assembly.preflight();
            return System.nanoTime();
        });
    }
}
