package io.ominicat.benchmarks;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Delayed;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/** Exact deltas through the deployed response budget, UTF-8 decoder, SSE framing and JSON parser. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class SseStreamProbe implements FrameSink {
    @Param({"one", "ascii", "unicode-cr", "fragmented", "multiline", "comment-32k", "payload-16k",
            "metadata", "mixed", "padded"})
    public String scenario;
    private static final ScheduledFuture<?> NEVER = new NeverDeadline();
    private MethodHandle open, read;
    private int fragment, outputs;
    private byte[] body;
    private String[] expected;

    @Setup(Level.Trial) public void setup() throws Exception {
        Class<?> chat = Class.forName("io.ominicat.providers.ChatFactory");
        Class<?> response = Class.forName("io.ominicat.providers.CompatibleClient$Response");
        DeploymentProbe.verify(SseStreamProbe.class, chat);
        DeploymentProbe.verify(SseStreamProbe.class, response);
        var constructor = response.getDeclaredConstructor(InputStream.class, ScheduledFuture.class, int.class);
        constructor.setAccessible(true);
        var decoder = chat.getDeclaredMethod("readStream", response, FrameSink.class);
        decoder.setAccessible(true);
        open = MethodHandles.lookup().unreflectConstructor(constructor).asType(MethodType.methodType(
                AutoCloseable.class, InputStream.class, ScheduledFuture.class, int.class));
        read = MethodHandles.lookup().unreflect(decoder).asType(MethodType.methodType(
                void.class, AutoCloseable.class, FrameSink.class));

        int n = scenario.equals("one") ? 1 : scenario.endsWith("k") ? 8 : 128;
        fragment = scenario.equals("fragmented") ? 7 : Integer.MAX_VALUE;
        String newline = scenario.equals("unicode-cr") ? "\r" : scenario.equals("fragmented") ? "\r\n" : "\n";
        StringBuilder stream = new StringBuilder();
        expected = new String[n];
        for (int i = 0; i < n; i++) {
            expected[i] = switch (scenario) {
                case "unicode-cr", "fragmented" -> "你好😀-" + i;
                case "payload-16k" -> "x".repeat(16384) + i;
                case "metadata" -> "line \"" + i + "\"\n你好";
                case "mixed" -> "x".repeat(i % 16 == 0 ? 4096 : 8) + i;
                default -> "item-" + i;
            };
            if (scenario.equals("comment-32k")) stream.append(':').append("c".repeat(32768)).append(newline);
            if (scenario.equals("metadata")) {
                stream.append("data: {\"id\":\"request-").append(i)
                        .append("\",\"object\":\"chat.completion.chunk\",\"created\":1234,\"model\":\"local\",")
                        .append("\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"line \\\"")
                        .append(i).append("\\\"\\n你好\"},\"finish_reason\":null}],\"usage\":null}")
                        .append(newline).append(newline);
                continue;
            }
            stream.append("data: {\"choices\":[");
            if (scenario.equals("multiline")) stream.append(newline).append("data:  ");
            stream.append("{\"delta\":{\"content\":\"").append(expected[i]).append("\"}}]}")
                    .append(scenario.equals("padded") ? "  " : "").append(newline).append(newline);
        }
        body = stream.append("data: [DONE]").append(newline).append(newline).toString().getBytes(StandardCharsets.UTF_8);
    }

    @Benchmark public int stream() throws Throwable {
        outputs = 0;
        InputStream bytes = new ByteArrayInputStream(body) {
            @Override public synchronized int read(byte[] data, int offset, int length) {
                return super.read(data, offset, Math.min(fragment, length));
            }
        };
        try (AutoCloseable response = (AutoCloseable) open.invokeExact(bytes, NEVER, 8 * 1024 * 1024)) {
            read.invokeExact(response, (FrameSink) this);
        }
        if (outputs != expected.length) throw new IllegalStateException("missing delta");
        return outputs;
    }

    @Override public void accept(Frame frame) {
        if (!(frame instanceof Frame.Text delta) || outputs >= expected.length || !expected[outputs++].equals(delta.text())) {
            throw new IllegalStateException("unexpected delta");
        }
    }

    private static final class NeverDeadline implements ScheduledFuture<Object> {
        @Override public long getDelay(TimeUnit unit) { return unit.convert(1, TimeUnit.HOURS); }
        @Override public int compareTo(Delayed other) { return 0; }
        @Override public boolean cancel(boolean interrupt) { return true; }
        @Override public boolean isCancelled() { return false; }
        @Override public boolean isDone() { return false; }
        @Override public Object get() { return null; }
        @Override public Object get(long timeout, TimeUnit unit) { return null; }
    }
}
