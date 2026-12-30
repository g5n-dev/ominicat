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
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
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

/** Complete loopback uploads with alternating payloads and an independently checked wire oracle. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class ChatUploadProbe implements FrameSink {
    private static final String SYSTEM = "Use \"short\" answers.\n中文";
    private static final String PROMPT = "look\\here\n🚀";
    private static final Frame.Text REPLY = new Frame.Text("ok");
    private static final Frame.Control END = new Frame.Control(Frame.Signal.TURN_END);
    private static final byte[] SSE = ("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\n"
            + "data: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);

    @Param({"text", "first", "text-64k", "text-cjk", "image-96", "image-64k", "image-1m"})
    public String scenario;

    private final Frame[] inputs = new Frame[2];
    private final Object[] expected = new Object[2];
    private final byte[][] bodies = new byte[2][];
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<Throwable> fault = new AtomicReference<>();
    private byte[] scratch;
    private final PluginRegistry registry = new PluginRegistry();
    private Processor processor;
    private Map<String, String> options;
    private boolean first;
    private HttpServer server;
    private int exchanges, outputs;

    @Setup(Level.Trial) public void open() throws Exception {
        first = scenario.equals("first");
        for (int i = 0; i < inputs.length; i++) {
            if (scenario.startsWith("image-")) {
                byte[] bytes = new byte[switch (scenario) {
                    case "image-96" -> 96;
                    case "image-64k" -> 65536;
                    case "image-1m" -> 1048576;
                    default -> throw new IllegalArgumentException(scenario);
                }];
                new Random(7185L + i).nextBytes(bytes);
                inputs[i] = new Frame.Image(ByteBuffer.wrap(bytes), "image/png");
                String url = "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes);
                expected[i] = List.of(Map.of("type", "text", "text", PROMPT),
                        Map.of("type", "image_url", "image_url", Map.of("url", url)));
            } else {
                String text = switch (scenario) {
                    case "text", "first" -> "prompt " + i;
                    case "text-64k" -> "a".repeat(65535) + i;
                    case "text-cjk" -> "示例🚀\n".repeat(8192) + i;
                    default -> throw new IllegalArgumentException(scenario);
                };
                inputs[i] = new Frame.Text(text);
                expected[i] = text;
            }
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        server.createContext("/v1/chat/completions", this::serve);
        server.start();
        try {
            options = Map.of(
                    "baseUrl", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                    "model", "test", "apiKeyEnv", "", "timeoutSeconds", "10",
                    "systemPrompt", SYSTEM, "imagePrompt", PROMPT, "maxOutputTokens", "77");
            processor = registry.create("openai-chat", options);
            DeploymentProbe.verify(ChatUploadProbe.class, processor.getClass());
            exchange();
            exchange();
        } catch (Exception | Error failure) {
            server.stop(0);
            throw failure;
        }
    }

    private void verifyBody(byte[] request, int i) throws ReflectiveOperationException {
        // Only the server distribution supplies Jackson. Resolve it outside measured iterations.
        Class<?> type = Class.forName("com.fasterxml.jackson.databind.ObjectMapper");
        Object mapper = type.getConstructor().newInstance();
        Object parsed = type.getMethod("readValue", byte[].class, Class.class).invoke(mapper, request, Map.class);
        check(Map.of("model", "test", "stream", true, "max_completion_tokens", 77,
                "messages", List.of(Map.of("role", "system", "content", SYSTEM),
                Map.of("role", "user", "content", expected[i]))).equals(parsed));
    }

    private void serve(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            check(exchange.getRequestMethod().equals("POST") && "application/json".equals(headers.getFirst("Content-Type")));
            int size = Integer.parseInt(headers.getFirst("Content-Length"));
            int i = requests.getAndIncrement() & 1;
            var body = exchange.getRequestBody();
            if (bodies[i] == null) {
                bodies[i] = body.readAllBytes();
                check(bodies[i].length == size);
                verifyBody(bodies[i], i);
                if (scratch == null || scratch.length < size) scratch = new byte[size];
            } else {
                check(size == bodies[i].length && body.readNBytes(scratch, 0, size) == size && body.read() == -1);
                check(Arrays.equals(bodies[i], 0, size, scratch, 0, size));
            }
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(SSE);
        } catch (ReflectiveOperationException | IOException | RuntimeException | Error failure) {
            fault.compareAndSet(null, failure);
            throw new IOException(failure);
        }
    }

    @Benchmark public int exchange() throws Exception {
        outputs = 0;
        if (first) {
            try (var fresh = registry.create("openai-chat", options)) {
                fresh.process(inputs[exchanges & 1], this);
            }
        } else processor.process(inputs[exchanges & 1], this);
        check(outputs == 2 && requests.get() == ++exchanges);
        return outputs;
    }

    @Override public void accept(Frame frame) {
        check(outputs == 0 ? REPLY.equals(frame) : outputs == 1 && END.equals(frame));
        outputs++;
    }

    private static void check(boolean valid) {
        if (!valid) throw new IllegalStateException("chat upload or response differs");
    }

    @TearDown(Level.Trial) public void close() throws Exception {
        try { processor.close(); }
        finally { server.stop(0); }
        if (fault.get() != null) throw new IllegalStateException(fault.get());
        check(exchanges > 2 && exchanges == requests.get());
    }
}
