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
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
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

/** Prebuilt immutable frames. Separate interrupted buffering and actual loopback multipart upload. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class TranscriptionUploadProbe implements FrameSink {
    private static final Frame END = new Frame.Control(Frame.Signal.TURN_END);
    private static final byte[] REPLY = "{\"text\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
    @Param({"append-tiny", "append-320", "append-640", "append-mixed", "append-large", "post-short", "post-long", "post-limit"})
    public String scenario;
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<Throwable> failed = new AtomicReference<>();
    private HttpServer fixture;
    private Processor processor;
    private Frame.Audio[] frames;
    private byte[] expected, received;
    private boolean post;
    private int consumed;
    private long turns, uploads;

    @Setup(Level.Trial) public void open() throws Exception {
        int size = switch (scenario) {
            case "append-tiny" -> 2;
            case "append-320", "append-mixed" -> 320;
            case "append-large", "post-limit" -> 65536;
            default -> 640;
        };
        int count = switch (scenario) {
            case "append-tiny" -> 16000;
            case "append-mixed" -> 1000;
            case "append-large", "post-limit" -> 256;
            case "post-short" -> 50;
            default -> 500;
        };
        post = scenario.startsWith("post-");
        frames = new Frame.Audio[count];
        expected = new byte[size * count];
        received = new byte[expected.length + 4096];
        new Random(0x1a432L).nextBytes(expected);
        int[] sizes = scenario.equals("append-mixed") ? new int[]{2, 318, 640, 320} : new int[]{size};
        int offset = 0;
        for (int i = 0; i < count; i++) {
            int bytes = sizes[i % sizes.length];
            frames[i] = new Frame.Audio(ByteBuffer.wrap(expected, offset, bytes), 16000, 1);
            offset += bytes;
        }
        if (offset != expected.length) throw new AssertionError("incorrect frame layout");
        fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        fixture.createContext("/v1/audio/transcriptions", this::receive);
        fixture.start();
        try {
            processor = new PluginRegistry().create("openai-transcribe", Map.of(
                    "baseUrl", "http://127.0.0.1:" + fixture.getAddress().getPort() + "/v1",
                    "apiKeyEnv", "", "model", "test", "maxAudioBytes", Integer.toString(expected.length)));
            DeploymentProbe.verify(TranscriptionUploadProbe.class, processor.getClass());
            // Validate the interrupt path and its advancing cursor before warmup.
            if (!post) {
                append();
                processor.onInterrupt();
                append();
                upload();
            }
        } catch (Exception | Error error) {
            fixture.stop(0);
            throw error;
        }
    }

    @Benchmark public long submit() throws Exception {
        append();
        if (post) upload();
        else processor.onInterrupt();
        return turns;
    }

    private void append() throws Exception {
        consumed = 0;
        for (Frame.Audio input : frames) processor.process(input, this);
        if (consumed != 0) throw new IllegalStateException("premature output");
        turns++;
    }

    private void upload() throws Exception {
        uploads++;
        processor.process(END, this);
        if (consumed != 2 || requests.get() != uploads || failed.get() != null) {
            throw new IllegalStateException("incorrect upload", failed.get());
        }
    }

    @Override public void accept(Frame frame) {
        if (consumed == 0 && frame instanceof Frame.Transcript result && result.finalResult()
                && result.text().equals("ok") && result.segmentId().equals("default:" + uploads)
                && result.startMillis() == (turns - 1) * expected.length / 32
                && result.endMillis() == turns * expected.length / 32) {
            consumed++;
        } else if (consumed == 1 && frame == END) consumed++;
        else throw new IllegalStateException("incorrect result or sample timeline");
    }

    private void receive(HttpExchange exchange) throws IOException {
        try (exchange) {
            String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            String prefix = "multipart/form-data; boundary=";
            if (!contentType.startsWith(prefix + "ominicat-")) throw new IllegalStateException("content type");
            String boundary = contentType.substring(prefix.length());
            byte[] header = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\ntest\r\n"
                    + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"utterance.wav\"\r\n"
                    + "Content-Type: audio/wav\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
            byte[] footer = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII);
            int data = header.length + 44;
            int length = data + expected.length + footer.length;
            if (!Integer.toString(length).equals(exchange.getRequestHeaders().getFirst("Content-Length"))
                    || exchange.getRequestBody().readNBytes(received, 0, length) != length
                    || exchange.getRequestBody().read() != -1
                    || !Arrays.equals(header, 0, header.length, received, 0, header.length)
                    || !Arrays.equals(expected, 0, expected.length, received, data, data + expected.length)
                    || !Arrays.equals(footer, 0, footer.length, received, data + expected.length, length)) {
                throw new IllegalStateException("mismatched multipart");
            }
            var wav = ByteBuffer.wrap(received, header.length, 44).order(ByteOrder.LITTLE_ENDIAN);
            if (wav.getInt() != 0x46464952 || wav.getInt() != 36 + expected.length || wav.getInt() != 0x45564157
                    || wav.getInt() != 0x20746d66 || wav.getInt() != 16 || wav.getShort() != 1
                    || wav.getShort() != 1 || wav.getInt() != 16000 || wav.getInt() != 32000
                    || wav.getShort() != 2 || wav.getShort() != 16 || wav.getInt() != 0x61746164
                    || wav.getInt() != expected.length) throw new IllegalStateException("incorrect WAV");
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, REPLY.length);
            exchange.getResponseBody().write(REPLY);
        } catch (Throwable failure) {
            failed.compareAndSet(null, failure);
            throw failure;
        }
    }

    @TearDown(Level.Trial) public void close() throws Exception {
        try {
            if (requests.get() != uploads || failed.get() != null || !post && uploads != 1) {
                throw new IllegalStateException("unexpected upload", failed.get());
            }
        } finally {
            try { processor.close(); }
            finally { fixture.stop(0); }
        }
    }
}
