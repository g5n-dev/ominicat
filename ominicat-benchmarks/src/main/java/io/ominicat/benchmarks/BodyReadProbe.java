package io.ominicat.benchmarks;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Flow;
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

/**
 * One response-body demand and read, using the deployed classes and a synchronous
 * synthetic publisher. Reuse the payload to isolate the cost of the handoff.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class BodyReadProbe implements Flow.Subscription {
    @Param({"64", "4096"}) public int bytes;
    @Param({"legacy", "default", "idle"}) public String mode;
    private Flow.Subscriber<List<ByteBuffer>> subscriber;
    private InputStream input;
    private ByteBuffer source;
    private List<ByteBuffer> batch;
    private byte[] target;
    private long requests, reads;
    private int cancellations;

    @Setup(Level.Trial)
    @SuppressWarnings("unchecked")
    public void open() throws Exception {
        boolean legacy = mode.equals("legacy");
        String name = "io.ominicat.providers." + (legacy ? "CompatibleClient$" : "") + "PublisherInputStream";
        Class<?> type = Class.forName(name);
        DeploymentProbe.verify(BodyReadProbe.class, type);
        var constructor = legacy ? type.getDeclaredConstructor() : type.getDeclaredConstructor(int.class);
        constructor.setAccessible(true);
        input = (InputStream) (legacy ? constructor.newInstance() : constructor.newInstance(mode.equals("idle") ? 1000 : 0));
        source = ByteBuffer.allocate(bytes);
        batch = List.of(source);
        target = new byte[bytes];
        subscriber = (Flow.Subscriber<List<ByteBuffer>>) input;
        subscriber.onSubscribe(this);
    }

    @Override public void request(long count) {
        if (count != 1 || requests != reads || cancellations != 0) throw new IllegalStateException("incorrect demand");
        source.clear().putLong(0, ++requests);
        subscriber.onNext(batch);
    }

    @Override public void cancel() { cancellations++; }

    @Benchmark public long readBatch() throws Exception {
        int count = input.read(target);
        if (count != bytes || ++reads != requests || !Arrays.equals(source.array(), target)) {
            throw new IllegalStateException("incorrect read");
        }
        return reads;
    }

    @TearDown(Level.Trial)
    public void close() throws Exception {
        subscriber.onComplete();
        if (input.read() != -1 || reads == 0 || requests != reads) throw new IllegalStateException("incorrect completion");
        input.close();
        if (cancellations != 0) throw new IllegalStateException("cancelled a completed subscription");
    }
}
