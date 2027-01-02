package io.ominicat.server;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/** Shared protocol checks for published voice examples connected to local peers. */
final class VoiceFixtures {
    static final FrameCodec CODEC = new FrameCodec();
    static final String INTERRUPT = "{\"type\":\"interrupt\"}";
    static final String BOUNDARY = "{\"type\":\"turn_end\"}";
    static final String END = "{\"type\":\"end\"}";

    private VoiceFixtures() {}

    static void sendTurn(RawWebSocketClient socket, byte[] pcm, long offset) throws Exception {
        assertEquals(101, socket.status);
        socket.text(CODEC.encode(new Frame.Audio(ByteBuffer.wrap(pcm), 16000, 1, "mic", offset)));
        socket.text(BOUNDARY);
    }

    static void expect(RawWebSocketClient socket, String json) throws IOException {
        var message = socket.read();
        assertEquals(1, message.opcode());
        assertEquals(json, message.text());
    }

    static void finish(RawWebSocketClient socket) throws IOException {
        expect(socket, BOUNDARY); // Chat completion.
        expect(socket, BOUNDARY); // Upstream boundary with an empty speech buffer.
        socket.text(END);
        expect(socket, END);
        assertEquals(1000, socket.read().closeCode());
    }

    static void awaitEmpty(OminiCatServer server) throws InterruptedException {
        long start = System.nanoTime();
        var empty = new OminiCatServer.Resources(0, 0, 0, 0, 0);
        while (!server.resources().equals(empty) && System.nanoTime() - start < SECONDS.toNanos(3)) Thread.sleep(5);
        assertEquals(empty, server.resources());
    }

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
