package io.ominicat.benchmarks;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameEnvelope;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.ByteBuffer;
import java.util.Random;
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
import org.openjdk.jmh.annotations.TearDown;

/** Same server-first class path on both sides. Include wire limits, Netty creation, byte comparison and release. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class WireEncodeProbe {
    @Param({"text", "bilingual", "unicode", "audio-640", "audio-32k", "image-64k", "envelope", "reject-64k", "transcript", "reject-text",
            "ascii-64k", "cjk-64k", "text-envelope", "reject-utf8", "prose-64k", "capital-64k", "latin-64k",
            "mixed-64k", "emoji-64k", "escape-last"})
    public String scenario;
    @Param({"legacy", "encoded"}) public String mode;
    private Frame frame;
    private int limit;
    private MethodHandle asString, bytes, create, encode, release, content;
    private Object expected;
    private boolean legacy;

    @Setup(Level.Trial) public void setup() throws Throwable {
        Class<?> codec = Class.forName("io.ominicat.server.FrameCodec");
        Class<?> websocket = Class.forName("io.netty.handler.codec.http.websocketx.TextWebSocketFrame");
        Class<?> buffer = Class.forName("io.netty.buffer.ByteBuf");
        Class<?> utility = Class.forName("io.netty.buffer.ByteBufUtil");
        DeploymentProbe.verify(WireEncodeProbe.class, codec);
        var lookup = MethodHandles.publicLookup();
        Object instance = codec.getConstructor().newInstance();
        asString = lookup.findVirtual(codec, "encode", MethodType.methodType(String.class, Frame.class)).bindTo(instance);
        bytes = lookup.findStatic(utility, "utf8Bytes", MethodType.methodType(int.class, CharSequence.class));
        create = lookup.findConstructor(websocket, MethodType.methodType(void.class, String.class))
                .asType(MethodType.methodType(Object.class, String.class));
        release = lookup.findVirtual(websocket, "release", MethodType.methodType(boolean.class))
                .asType(MethodType.methodType(boolean.class, Object.class));
        content = lookup.findVirtual(websocket, "content", MethodType.methodType(buffer))
                .asType(MethodType.methodType(Object.class, Object.class));
        legacy = mode.equals("legacy");
        if (!legacy) {
            Class<?> encoder = Class.forName("io.ominicat.server.OutboundFrames");
            DeploymentProbe.verify(WireEncodeProbe.class, encoder);
            encode = MethodHandles.privateLookupIn(encoder, MethodHandles.lookup())
                    .findStatic(encoder, "encode", MethodType.methodType(websocket, codec, Frame.class, int.class))
                    .bindTo(instance).asType(MethodType.methodType(Object.class, Frame.class, int.class));
        }
        frame = switch (scenario) {
            case "transcript" -> new Frame.Transcript("A short message", "agent", 0, 1, true, 1.0);
            case "reject-text" -> new Frame.Text("x".repeat(65536));
            case "ascii-64k" -> new Frame.Text("x".repeat(65_536));
            case "cjk-64k" -> new Frame.Text("中文".repeat(10_922));
            case "prose-64k" -> new Frame.Text("Your order 274 is ready. We can arrange pickup tomorrow at 9:15. ".repeat(1024));
            case "capital-64k" -> new Frame.Text("ABC12345".repeat(8192));
            case "latin-64k" -> new Frame.Text("café naïf ".repeat(5461));
            case "mixed-64k" -> new Frame.Text("Order 274 已签收。🧾 ".repeat(2340));
            case "emoji-64k" -> new Frame.Text("🧾".repeat(16_384));
            case "escape-last" -> new Frame.Text("a".repeat(65_535) + "\n");
            case "text-envelope" -> new FrameEnvelope(new Frame.Text("turn-1"), "a", "s", "t", "c", "", 1, 2, 3);
            case "reject-utf8" -> new Frame.Text("语言".repeat(256));
            case "bilingual" -> new Frame.Text("Ready 准备好了 🌏");
            case "text" -> new Frame.Text("A short message");
            case "unicode" -> new Frame.Text("混合 😀\n café \"".repeat(64));
            case "audio-640" -> new Frame.Audio(payload(640), 16000, 1);
            case "audio-32k" -> new Frame.Audio(payload(32768), 48000, 2, "track", 128);
            case "image-64k", "reject-64k" -> new Frame.Image(payload(65536), "image/png");
            case "envelope" -> new FrameEnvelope(new Frame.Audio(payload(640), 16000, 1), "a", "s", "t", "c", "", 1, 2, 3);
            default -> throw new IllegalArgumentException("unknown scenario");
        };
        String baseline = (String) asString.invokeExact(frame);
        int size = (int) bytes.invokeExact((CharSequence) baseline);
        limit = scenario.startsWith("reject-") ? 1024 : size;
        expected = size > limit ? null : (Object) create.invokeExact(baseline);
        message();
    }

    private static ByteBuffer payload(int size) {
        byte[] bytes = new byte[size];
        new Random(12345).nextBytes(bytes);
        return ByteBuffer.wrap(bytes);
    }

    @Benchmark public boolean message() throws Throwable {
        Object actual;
        if (legacy) {
            String message = (String) asString.invokeExact(frame);
            actual = (int) bytes.invokeExact((CharSequence) message) > limit ? null : (Object) create.invokeExact(message);
        } else actual = (Object) encode.invokeExact(frame, limit);
        if (actual == null && expected == null) return false;
        if (actual == null) throw new IllegalStateException("false rejection");
        try {
            if (expected == null || !content.invokeExact(expected).equals(content.invokeExact(actual))) {
                throw new IllegalStateException("wire bytes changed");
            }
            return true;
        } finally {
            if (!(boolean) release.invokeExact(actual)) throw new IllegalStateException("message not released");
        }
    }

    @TearDown(Level.Trial) public void close() throws Throwable {
        if (expected != null && !(boolean) release.invokeExact(expected)) throw new IllegalStateException("reference leak");
    }
}
