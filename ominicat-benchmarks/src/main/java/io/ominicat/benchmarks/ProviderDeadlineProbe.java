package io.ominicat.benchmarks;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.PluginRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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

/** Real loopback HTTP. Each call includes serialization, request, body and exact output checks. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class ProviderDeadlineProbe implements FrameSink {
    private static final Frame.Text PROMPT = new Frame.Text("input");
    private static final Frame.Control END = new Frame.Control(Frame.Signal.TURN_END);
    @Param({"chat-1", "chat-128", "chat-128-idle", "speech-640", "speech-48000", "speech-48000-idle"})
    public String scenario;
    @Param({"disabled"}) public String mode;

    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<Throwable> fault = new AtomicReference<>();
    private HttpServer server;
    private Processor processor;
    private static final int PACKET_BYTES = 960;
    private boolean chat;
    private boolean chunked;
    private int packets;
    private byte[] payload;
    private String[] expected;
    private int emitted, exchanges;

    @Setup(Level.Trial) public void setup() throws Exception {
        chat = scenario.startsWith("chat-");
        int size = Integer.parseInt(scenario.split("-")[1]);
        String path = chat ? "/v1/chat/completions" : "/v1/audio/speech";
        if (chat) {
            expected = new String[size];
            StringBuilder body = new StringBuilder();
            for (int i = 0; i < size; i++) {
                if (scenario.endsWith("-comments")) {
                    body.append(": heartbeat\n\ndata: {\"choices\":[{\"delta\":{\"content\":\"\"}}]}\n\n");
                }
                expected[i] = "分片-" + i;
                body.append("data: {\"choices\":[{\"delta\":{\"content\":\"")
                        .append(expected[i]).append("\"}}]}\n\n");
            }
            payload = body.append("data: [DONE]\n\n").toString().getBytes(StandardCharsets.UTF_8);
        } else {
            chunked = scenario.startsWith("pcm-");
            packets = chunked ? (size + PACKET_BYTES - 1) / PACKET_BYTES : 1;
            payload = new byte[size];
            new Random(321875L).nextBytes(payload);
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        server.createContext(path, this::serve);
        server.start();
        try {
            var options = new HashMap<>(Map.of(
                    "baseUrl", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                    "model", "test", "apiKeyEnv", "", "timeoutSeconds", "10",
                    "bodyIdleTimeoutMillis", scenario.endsWith("-idle") ? "5000" : "0"));
            if (chunked) options.put("pcmChunkMillis", "20");
            if ("content".equals(mode)) {
                if (chunked) options.put("contentIdleTimeoutMillis", "12000");
                if (chat) options.put("contentIdleTimeoutMillis", "5000");
            } else if (!"disabled".equals(mode)) throw new IllegalArgumentException("unknown mode");
            processor = new PluginRegistry().create(chat ? "openai-chat" : "openai-speech", options);
            DeploymentProbe.verify(ProviderDeadlineProbe.class, processor.getClass());
        } catch (Exception | Error failure) {
            server.stop(0);
            throw failure;
        }
    }

    private void serve(HttpExchange exchange) throws IOException {
        try (exchange) {
            check(exchange.getRequestMethod().equals("POST") && exchange.getRequestBody().readAllBytes().length > 0);
            requests.incrementAndGet();
            exchange.getResponseHeaders().set("Content-Type", chat ? "text/event-stream" : "audio/pcm");
            exchange.sendResponseHeaders(200, chat ? 0 : payload.length);
            exchange.getResponseBody().write(payload);
        } catch (IOException | RuntimeException | Error error) {
            fault.compareAndSet(null, error);
            throw error;
        }
    }

    @Benchmark public int exchange() throws Exception {
        emitted = 0;
        processor.process(PROMPT, this);
        if (!chat) processor.process(END, this);
        check(emitted == (chat ? expected.length + 1 : packets + 2));
        check(requests.get() == ++exchanges);
        return emitted;
    }

    @Override public void accept(Frame frame) {
        if (chat) {
            if (emitted < expected.length) {
                check(frame instanceof Frame.Text text && text.text().equals(expected[emitted]));
            } else check(emitted == expected.length && END.equals(frame));
        } else if (emitted == 0) check(PROMPT.equals(frame));
        else if (emitted <= packets) {
            int offset = (emitted - 1) * PACKET_BYTES;
            int bytes = chunked ? Math.min(PACKET_BYTES, payload.length - offset) : payload.length;
            long sample = chunked ? ((long) exchanges * payload.length + offset) / Short.BYTES : -1;
            check(frame instanceof Frame.Audio audio && audio.sampleRate() == 24000 && audio.channels() == 1
                    && audio.startSample() == sample && audio.streamId().equals(chunked ? "speech" : "default")
                    && audio.data().isReadOnly() && audio.data().equals(ByteBuffer.wrap(payload, offset, bytes)));
        } else check(emitted == packets + 1 && END.equals(frame));
        emitted++;
    }

    private static void check(boolean valid) {
        if (!valid) throw new IllegalStateException("unexpected provider exchange");
    }

    @TearDown(Level.Trial) public void teardown() throws Exception {
        try { processor.close(); }
        finally { server.stop(0); }
        if (fault.get() != null) throw new IllegalStateException(fault.get());
        check(exchanges > 0 && requests.get() == exchanges);
    }
}
