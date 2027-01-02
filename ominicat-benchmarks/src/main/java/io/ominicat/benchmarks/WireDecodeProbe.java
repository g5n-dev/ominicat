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

/** Server-first, non-owning decode from a direct Netty buffer with a nonzero reader index. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class WireDecodeProbe {
    @Param({"text", "bilingual", "escaped", "transcript", "audio-640", "audio-3840", "audio-48k", "image-64k", "image-512k", "text-64k", "utf8-64k",
            "image-envelope", "image-studio", "image-escaped", "escape-64k", "many-values",
            "start", "turn-end", "end", "interrupt", "interrupt-envelope", "spaced",
            "transcript-short", "transcript-studio", "transcript-legacy", "transcript-caption",
            "transcript-escape", "transcript-large", "transcript-extra", "transcript-envelope",
            "audio-positioned", "audio-extra", "audio-escaped", "audio-track", "image-unicode", "image-extra",
            "image-studio-extra", "image-studio-note", "image-moved"})
    public String scenario;
    @Param({"legacy", "inbound"}) public String mode;
    private Object wire, content;
    private MethodHandle decode, release, index;
    private Frame expected;

    @Setup(Level.Trial) public void setup() throws Throwable {
        Class<?> codec = Class.forName("io.ominicat.server.FrameCodec");
        Class<?> websocket = Class.forName("io.netty.handler.codec.http.websocketx.TextWebSocketFrame");
        Class<?> buffer = Class.forName("io.netty.buffer.ByteBuf");
        Class<?> factory = Class.forName("io.netty.buffer.Unpooled");
        DeploymentProbe.verify(WireDecodeProbe.class, codec);
        Object instance = codec.getConstructor().newInstance();
        var lookup = MethodHandles.publicLookup();
        MethodHandle handle;
        if ("legacy".equals(mode)) {
            var read = lookup.findVirtual(codec, "decode", MethodType.methodType(Frame.class, String.class)).bindTo(instance);
            var text = lookup.findVirtual(websocket, "text", MethodType.methodType(String.class));
            handle = MethodHandles.filterArguments(read, 0, text);
        } else {
            Class<?> adapter = Class.forName("io.ominicat.server.InboundFrames");
            DeploymentProbe.verify(WireDecodeProbe.class, adapter);
            handle = MethodHandles.privateLookupIn(adapter, MethodHandles.lookup())
                    .findStatic(adapter, "decode", MethodType.methodType(Frame.class, codec, websocket)).bindTo(instance);
        }
        decode = handle.asType(MethodType.methodType(Frame.class, Object.class));
        release = lookup.findVirtual(websocket, "release", MethodType.methodType(boolean.class))
                .asType(MethodType.methodType(boolean.class, Object.class));
        index = lookup.findVirtual(buffer, "readerIndex", MethodType.methodType(int.class))
                .asType(MethodType.methodType(int.class, Object.class));
        expected = switch (scenario) {
            case "escaped" -> new Frame.Text("Quote \"x\"\n");
            case "bilingual" -> new Frame.Text("Ready 准备好了 🌏");
            case "text" -> new Frame.Text("short message");
            case "transcript" -> new Frame.Transcript("你好，测试", "agent", 0, 1, true, 0.75);
            case "transcript-short" -> new Frame.Transcript("Order 123 was received.", "agent",
                    400, 990, true, 1, "seg-821", 3, "assistant");
            case "transcript-studio" -> new Frame.Transcript("收到，请稍等。", "customer",
                    10, 45, true, -1, "s1", 0, "user");
            case "transcript-legacy", "transcript-extra" -> new Frame.Transcript("short", "user", 2, 4, false, 0.5);
            case "transcript-caption" -> new Frame.Transcript("text 17 ".repeat(38), "agent", 0, 1, true, 0.75);
            case "transcript-large" -> new Frame.Transcript("text 17 ".repeat(8192), "agent", 0, 1, true, 0.75);
            case "transcript-escape" -> new Frame.Transcript("note:\n\"test\"", "agent", 0, 1, true, 0.75);
            case "transcript-envelope" -> new FrameEnvelope(new Frame.Transcript("hi", "agent", 2, 5, true, 0.5),
                    "a", "s", "t", "c", "", 1, 2, 3);
            case "start" -> new Frame.Control(Frame.Signal.START);
            case "turn-end" -> new Frame.Control(Frame.Signal.TURN_END);
            case "end" -> new Frame.Control(Frame.Signal.END);
            case "interrupt-envelope" -> new FrameEnvelope(new Frame.Control(Frame.Signal.INTERRUPT),
                    "a", "s", "t", "c", "", 1, 2, 3);
            case "interrupt", "spaced" -> new Frame.Control(Frame.Signal.INTERRUPT);
            case "audio-positioned", "audio-extra" -> new Frame.Audio(payload(640), 16000, 1, "mic", 137600);
            case "audio-escaped" -> new Frame.Audio(payload(640), 16000, 1, "a\"b", -1);
            case "audio-track" -> new Frame.Audio(payload(640), 16000, 1, "麦克风🌐", 0);
            case "audio-640" -> new Frame.Audio(payload(640), 16000, 1);
            case "audio-3840" -> new Frame.Audio(payload(3840), 16000, 1);
            case "audio-48k" -> new Frame.Audio(payload(48000), 24000, 1);
            case "image-64k", "image-studio", "image-escaped", "image-unicode", "image-extra",
                    "image-studio-extra", "image-studio-note", "image-moved" -> new Frame.Image(payload(65536), "image/png");
            case "image-512k" -> new Frame.Image(payload(524288), "image/jpeg");
            case "image-envelope" -> new FrameEnvelope(new Frame.Image(payload(65536), "image/png"),
                    "a", "session", "t", "c", "", 1, 2, 3);
            case "escape-64k" -> new Frame.Text("abcdefZ ".repeat(8192) + "\n");
            case "many-values" -> new Frame.Text("end");
            case "text-64k" -> new Frame.Text("abcdefZ ".repeat(8192));
            case "utf8-64k" -> new Frame.Text("你好🙂 x".repeat(5400));
            default -> throw new IllegalArgumentException("unknown scenario");
        };
        String json = (String) codec.getMethod("encode", Frame.class).invoke(instance, expected);
        if ("transcript-studio".equals(scenario)) {
            json = "{\"type\":\"transcript\",\"text\":\"收到，请稍等。\",\"speaker\":\"customer\",\"role\":\"user\","
                    + "\"startMillis\":10,\"endMillis\":45,\"finalResult\":true,\"confidence\":-1,"
                    + "\"segmentId\":\"s1\",\"revision\":0}";
        }
        if ("transcript-legacy".equals(scenario)) json = json.substring(0, json.indexOf(",\"segmentId\"")) + "}";
        if ("transcript-extra".equals(scenario)) json = json.substring(0, json.length() - 1) + ",\"extra\":null}";
        if ("audio-extra".equals(scenario)) json = json.substring(0, json.length() - 1) + ",\"extra\":true}";
        if ("spaced".equals(scenario)) json = "{ \"type\": \"interrupt\" }";
        if (scenario.startsWith("image-studio")) {
            var image = (Frame.Image) expected;
            var data = new byte[image.data().remaining()];
            image.data().get(data);
            json = "{\"type\":\"image\",\"mimeType\":\"image/png\",\"data\":\""
                    + java.util.Base64.getEncoder().encodeToString(data) + "\"}";
        }
        if ("image-escaped".equals(scenario)) json = json.replace("image/png", "image\\/png");
        if ("image-unicode".equals(scenario)) {
            int at = json.indexOf("\"data\":\"") + 16;
            String code = String.format(java.util.Locale.ROOT, "\\u%04x", (int) json.charAt(at));
            json = json.substring(0, at) + code + json.substring(at + 1);
        }
        if ("image-moved".equals(scenario)) {
            int at = json.indexOf(",\"mimeType\"");
            json = json.substring(0, at) + ",\"extra\":\"" + "q".repeat(5001) + "\"" + json.substring(at);
        }
        if ("image-extra".equals(scenario) || "image-studio-extra".equals(scenario)
                || "image-studio-note".equals(scenario)) {
            int width = "image-studio-note".equals(scenario) ? 5001 : 5000;
            json = json.substring(0, json.length() - 1) + ",\"extra\":\"" + "q".repeat(width) + "\"}";
        }
        if ("many-values".equals(scenario)) {
            json = "{\"extra\":[" + "\"v\",".repeat(16_384) + "null]," + json.substring(1);
        }
        byte[] utf8 = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        content = factory.getMethod("directBuffer", int.class).invoke(null, utf8.length + 7);
        buffer.getMethod("writeZero", int.class).invoke(content, 7);
        buffer.getMethod("writeBytes", byte[].class).invoke(content, utf8);
        buffer.getMethod("skipBytes", int.class).invoke(content, 7);
        wire = websocket.getConstructor(buffer).newInstance(content);
        verify();
    }

    private ByteBuffer payload(int length) {
        byte[] bytes = new byte[length];
        new Random(107).nextBytes(bytes);
        return ByteBuffer.wrap(bytes);
    }

    @Benchmark public Frame read() throws Throwable { return (Frame) decode.invokeExact(wire); }

    private void verify() throws Throwable {
        if (!expected.equals(read()) || (int) index.invokeExact(content) != 7) throw new AssertionError("wire changed");
    }

    @TearDown(Level.Trial) public void finish() throws Throwable {
        try { verify(); }
        finally { if (!(boolean) release.invokeExact(wire)) throw new AssertionError("retained wire"); }
    }
}
