package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.ominicat.core.Frame;
import io.ominicat.core.spi.PluginRegistry;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class SpeechFrameLimitTest {
    private static final FrameCodec CODEC = new FrameCodec();
    private static final String BOUNDARY = "{\"type\":\"turn_end\"}";
    private static final String END = "{\"type\":\"end\"}";

    @Test void theSameResponseCanSpanMessagesWithinTheVoiceExampleFrameLimit() throws Exception {
        var example = RuntimeConfig.load(Path.of("..", "config", "voice.yaml"));
        var stage = example.stages().stream().filter(s -> s.type().equals("openai-speech")).findFirst().orElseThrow();
        // 18 s at 24 kHz mono PCM16. Even Base64 alone exceeds the message budget.
        byte[] reply = new byte[18 * 24_000 * 2];
        new Random(1873).nextBytes(reply);
        assertTrue(reply.length * 4 / 3 > example.maxFrameBytes());
        var requests = new AtomicInteger();
        var peer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1);
        peer.createContext("/v1/audio/speech", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                requests.incrementAndGet();
                exchange.sendResponseHeaders(200, reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        peer.start();
        try {
            var options = new HashMap<>(stage.options());
            options.put("baseUrl", "http://127.0.0.1:" + peer.getAddress().getPort() + "/v1");
            options.put("apiKeyEnv", "");
            options.put("model", "fixture");
            for (boolean chunked : List.of(false, true)) {
                if (chunked) options.put("pcmChunkMillis", "20");
                var config = new RuntimeConfig("127.0.0.1", 0, 8, 1, example.maxFrameBytes(), 60,
                        null, List.of(new RuntimeConfig.Stage(stage.type(), options)));
                try (var server = new OminiCatServer(config, new PluginRegistry()).start()) {
                    try (var client = new RawWebSocketClient(server.port())) {
                        assertEquals(101, client.status);
                        client.socket.setReceiveBufferSize(65536);
                        String text = CODEC.encode(new Frame.Text("Read this"));
                        client.text(text);
                        assertEquals(text, client.read().text());
                        client.text(BOUNDARY);
                        if (chunked) receive(client, reply);
                        var close = client.read();
                        assertEquals(8, close.opcode());
                        assertEquals(chunked ? 1000 : 1013, close.closeCode());
                    }
                    var idle = new OminiCatServer.Resources(0, 0, 0, 0, 0);
                    long start = System.nanoTime();
                    while (!server.resources().equals(idle) && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3)) {
                        Thread.sleep(5);
                    }
                    assertEquals(idle, server.resources());
                }
            }
            assertEquals(2, requests.get());
        } finally { peer.stop(0); }
    }

    private static void receive(RawWebSocketClient client, byte[] reply) throws Exception {
        int bytes = 20 * 48;
        for (int offset = 0; offset < reply.length; offset += bytes) {
            var message = client.read();
            assertEquals(1, message.opcode());
            var audio = assertInstanceOf(Frame.Audio.class, CODEC.decode(message.text()));
            assertEquals(24_000, audio.sampleRate());
            assertEquals(1, audio.channels());
            assertEquals("speech", audio.streamId());
            assertEquals(offset / 2, audio.startSample());
            assertEquals(ByteBuffer.wrap(reply, offset, bytes), audio.data());
        }
        assertEquals(BOUNDARY, client.read().text());
        client.text(END);
        assertEquals(END, client.read().text());
    }
}
