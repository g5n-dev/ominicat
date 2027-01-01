package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/** Rebind a published five-stage example to local peers, keeping every transport deadline. */
final class VoiceFixtures {
    private VoiceFixtures() {}

    static RuntimeConfig loopback(RuntimeConfig example, int sessions,
                                  BiConsumer<String, Map<String, String>> bindProvider) {
        assertEquals(List.of("openai-transcribe", "transcript-gate", "prompt-template", "openai-chat", "openai-speech"),
                example.stages().stream().map(RuntimeConfig.Stage::type).toList());
        var stages = new ArrayList<RuntimeConfig.Stage>();
        for (var stage : example.stages()) {
            if (!stage.type().startsWith("openai-")) {
                stages.add(stage);
                continue;
            }
            var options = new HashMap<>(stage.options());
            bindProvider.accept(stage.type(), options);
            URI endpoint = URI.create(options.get("baseUrl"));
            assertEquals("http", endpoint.getScheme());
            assertEquals("127.0.0.1", endpoint.getHost());
            assertTrue(endpoint.getPort() > 0);
            options.put("apiKeyEnv", "");
            stages.add(new RuntimeConfig.Stage(stage.type(), options));
        }
        return new RuntimeConfig("127.0.0.1", 0, example.queueCapacity(), sessions, example.maxFrameBytes(),
                example.idleTimeoutSeconds(), null, stages, example.maxConnections(), example.drainTimeoutSeconds(),
                example.initializationTimeoutSeconds(), example.resetTimeoutSeconds(), example.writeTimeoutSeconds());
    }
}
