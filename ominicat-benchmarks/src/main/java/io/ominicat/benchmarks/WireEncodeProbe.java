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
            "mixed-64k", "emoji-64k", "escape-last", "audio-960",
            "audio-480", "audio-1920", "audio-3840", "audio-4800", "audio-7680", "image-studio", "envelope-960",
            "escaped-stream", "reject-stream", "reject-role", "reject-mime", "reject-expanded", "reject-both",
            "start", "turn-end", "end", "interrupt", "interrupt-envelope", "speech-started",
            "transcript-mixed", "transcript-envelope", "transcript-cjk", "transcript-ascii", "transcript-escape",
            "transcript-emoji", "reject-transcript", "transcript-long-id", "transcript-260", "transcript-2080",
            "transcript-digits", "transcript-last", "transcript-tail-emoji", "transcript-cjk-exact",
            "result-step", "result-small", "result-sparse", "result-wide", "result-wrapped", "result-chinese",
            "result-emoji", "result-dense", "result-dense-zh", "result-reject", "result-reject-zh", "result-tight-zh",
            "result-equal", "result-pairs", "result-near", "result-distinct", "result-tight-distinct",
            "result-mixed", "result-foreign", "result-text", "result-speech"})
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
        boolean result = scenario.startsWith("result-");
        if (!legacy) {
            if (result) {
                // Leave the reference bound to the public codec, including plugin number normalization.
                Class<?> bundled = Class.forName("io.ominicat.server.BundledFrames");
                DeploymentProbe.verify(WireEncodeProbe.class, bundled);
                DeploymentProbe.verify(WireEncodeProbe.class, io.ominicat.conversation.EvaluationFrame.class);
                instance = MethodHandles.privateLookupIn(bundled, MethodHandles.lookup())
                        .findStatic(bundled, "codec", MethodType.methodType(codec)).invoke();
            }
            Class<?> encoder = Class.forName("io.ominicat.server.OutboundFrames");
            DeploymentProbe.verify(WireEncodeProbe.class, encoder);
            encode = MethodHandles.privateLookupIn(encoder, MethodHandles.lookup())
                    .findStatic(encoder, "encode", MethodType.methodType(websocket, codec, Frame.class, int.class))
                    .bindTo(instance).asType(MethodType.methodType(Object.class, Frame.class, int.class));
        }
        frame = result ? ResultEncodingProbe.wireFixture(scenario.substring("result-".length())) : switch (scenario) {
            case "transcript" -> new Frame.Transcript("A short message", "agent", 0, 1, true, 1.0);
            case "transcript-mixed" -> transcript("请问这台充电器什么时候到货？今天是6月1号。");
            case "transcript-envelope" -> new FrameEnvelope(transcript("A short message"),
                    "message", "session", "turn", "correlation", "", 11, 22, 33);
            case "transcript-260" -> transcript("您好，物流订单还在运输中。".repeat(20));
            case "transcript-2080" -> transcript("您好，物流订单还在运输中。".repeat(160));
            case "transcript-cjk" -> transcript("您好，物流订单还在运输中。".repeat(1600));
            case "transcript-digits" -> transcript("您好，物流订单12还在运输中。".repeat(1600));
            case "transcript-last" -> transcript("您好，物流订单还在运输中。".repeat(1600) + "x");
            case "transcript-tail-emoji" -> transcript("您好，物流订单还在运输中。".repeat(1600) + "👌");
            case "transcript-cjk-exact" -> transcript("您好，物流订单还在运输中。".repeat(1600));
            case "transcript-ascii" -> transcript("package is in transit. ".repeat(2950));
            case "transcript-escape" -> transcript("a\n\\\"".repeat(1800));
            case "transcript-emoji" -> transcript("我能帮你什么？👌");
            case "reject-transcript" -> transcript("雨".repeat(640));
            case "transcript-long-id" -> new Frame.Transcript("ok", "speaker", 0, 9, true,
                    Math.nextDown(1.0), "段".repeat(8000), Long.MAX_VALUE, "user");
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
            case "audio-480" -> new Frame.Audio(payload(480), 24000, 1, "speech", 240);
            case "audio-1920" -> new Frame.Audio(payload(1920), 24000, 1, "speech", 240);
            case "audio-3840" -> new Frame.Audio(payload(3840), 24000, 1, "speech", 240);
            case "audio-4800" -> new Frame.Audio(payload(4800), 24000, 1, "speech", 240);
            case "audio-7680" -> new Frame.Audio(payload(7680), 24000, 1, "speech", 240);
            case "audio-960" -> speech("speech");
            case "envelope-960" -> new FrameEnvelope(speech("speech"), "message", "s", "turn", "c", "cause", 10, 15, 20);
            case "escaped-stream" -> speech("左右\n\\\"".repeat(200));
            case "image-studio" -> new Frame.Image(payload(600_000), "image/jpeg");
            case "reject-stream" -> new Frame.Audio(payload(640), 16000, 1, "s".repeat(65_536), 0);
            case "reject-mime" -> new Frame.Image(payload(640), "image/" + "i".repeat(65_536));
            case "reject-role" -> new Frame.Transcript("ok", "s", 10, 11, true, 0.8, "segment", 3, "a".repeat(65_536));
            case "reject-expanded" -> new Frame.Audio(payload(640), 16000, 1, "声".repeat(130), 20);
            case "reject-both" -> new Frame.Audio(payload(640), 16000, 1, "s".repeat(200), 0);
            case "start" -> new Frame.Control(Frame.Signal.START);
            case "turn-end" -> new Frame.Control(Frame.Signal.TURN_END);
            case "end" -> new Frame.Control(Frame.Signal.END);
            case "interrupt-envelope" -> new FrameEnvelope(new Frame.Control(Frame.Signal.INTERRUPT),
                    "a", "s", "t", "c", "", 1, 2, 3);
            case "interrupt" -> new Frame.Control(Frame.Signal.INTERRUPT);
            case "speech-started" -> new Frame.Control(Frame.Signal.SPEECH_STARTED);
            case "audio-640" -> new Frame.Audio(payload(640), 16000, 1);
            case "audio-32k" -> new Frame.Audio(payload(32768), 48000, 2, "track", 128);
            case "image-64k", "reject-64k" -> new Frame.Image(payload(65536), "image/png");
            case "envelope" -> new FrameEnvelope(new Frame.Audio(payload(640), 16000, 1), "a", "s", "t", "c", "", 1, 2, 3);
            default -> throw new IllegalArgumentException("unknown scenario");
        };
        String baseline = (String) asString.invokeExact(frame);
        int size = (int) bytes.invokeExact((CharSequence) baseline);
        limit = switch (scenario) {
            case "audio-960", "audio-480", "audio-1920", "audio-3840", "audio-4800", "audio-7680",
                    "envelope-960", "image-studio", "escaped-stream" -> 1_048_576;
            case "transcript-mixed", "transcript-envelope", "transcript-cjk", "transcript-ascii",
                    "transcript-escape", "transcript-emoji", "transcript-long-id", "transcript-260",
                    "transcript-2080", "transcript-digits", "transcript-last", "transcript-tail-emoji" -> 1_048_576;
            case "result-tight-zh", "result-tight-distinct" -> size - 1;
            case "result-reject", "result-reject-zh" -> 1024;
            default -> result ? 1_048_576 : scenario.startsWith("reject-") ? 1024 : size;
        };
        expected = size > limit ? null : (Object) create.invokeExact(baseline);
        message();
    }

    private static Frame.Transcript transcript(String text) {
        return new Frame.Transcript(text, "外呼", 1203, 4982, true, 0.75, "segment", 3, "坐席");
    }

    private static Frame.Audio speech(String id) {
        return new Frame.Audio(payload(960), 24000, 1, id, 240);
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
