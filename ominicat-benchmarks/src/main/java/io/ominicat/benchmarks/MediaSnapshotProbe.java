package io.ominicat.benchmarks;

import io.ominicat.core.Frame;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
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

/** Verify all payload bytes and snapshot isolation without a timed exception on every operation. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class MediaSnapshotProbe {
    @Param({"pcm-640", "pcm-3840", "direct-640", "image-96", "image-64k", "image-1m",
            "decode-pcm", "decode-thumbnail", "decode-image"})
    public String scenario;

    private boolean audio;
    private ByteBuffer storage, input;
    private int last;
    private MethodHandle decode;
    private String json;

    @Setup(Level.Trial) public void setup() throws Throwable {
        DeploymentProbe.verify(MediaSnapshotProbe.class, Frame.class);
        int bytes = switch (scenario) {
            case "pcm-640", "direct-640", "decode-pcm" -> 640;
            case "pcm-3840" -> 3840;
            case "image-96", "decode-thumbnail" -> 96;
            case "image-64k", "decode-image" -> 65536;
            case "image-1m" -> 1048576;
            default -> throw new IllegalArgumentException(scenario);
        };
        audio = scenario.contains("pcm") || scenario.startsWith("direct");
        byte[] source = new byte[bytes + 5];
        new Random(4421).nextBytes(source);
        storage = scenario.startsWith("direct") ? ByteBuffer.allocateDirect(source.length) : ByteBuffer.allocate(source.length);
        storage.put(source).flip().position(3).limit(3 + bytes);
        input = storage.isDirect() ? storage.asReadOnlyBuffer() : storage;
        last = input.limit() - 1;
        if (scenario.startsWith("decode")) {
            Class<?> type = Class.forName("io.ominicat.server.FrameCodec");
            DeploymentProbe.verify(MediaSnapshotProbe.class, type);
            Object codec = type.getConstructor().newInstance();
            var lookup = MethodHandles.publicLookup();
            var encode = lookup.findVirtual(type, "encode", MethodType.methodType(String.class, Frame.class));
            json = (String) encode.bindTo(codec).invokeExact(construct());
            decode = lookup.findVirtual(type, "decode", MethodType.methodType(Frame.class, String.class)).bindTo(codec);
        }
    }

    private Frame construct() {
        return audio ? new Frame.Audio(input, 16000, 1, "track", 7) : new Frame.Image(input, "image/png");
    }

    @Benchmark public Frame snapshot() throws Throwable {
        Frame frame = decode == null ? construct() : (Frame) decode.invokeExact(json);
        ByteBuffer result;
        if (audio) {
            Frame.Audio pcm = (Frame.Audio) frame;
            result = pcm.data();
            if (pcm.sampleRate() != 16000 || pcm.channels() != 1 || pcm.startSample() != 7
                    || !"track".equals(pcm.streamId()) || result.order() != ByteOrder.LITTLE_ENDIAN) {
                throw new IllegalStateException("PCM metadata changed");
            }
        } else {
            Frame.Image image = (Frame.Image) frame;
            result = image.data();
            if (!"image/png".equals(image.mimeType())) throw new IllegalStateException("image type changed");
        }
        if (input.position() != 3 || result.position() != 0 || !result.isReadOnly() || result.mismatch(input) != -1) {
            throw new IllegalStateException("media snapshot mismatch");
        }
        if (decode == null) {
            byte expected = storage.get(last);
            storage.put(last, (byte) ~expected);
            if (result.get(result.limit() - 1) != expected) throw new IllegalStateException("source leaked");
        }
        return frame;
    }
}
