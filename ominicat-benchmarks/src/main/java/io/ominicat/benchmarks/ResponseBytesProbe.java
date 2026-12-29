package io.ominicat.benchmarks;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/** Materialize exactly one provider response with or without a length hint. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class ResponseBytesProbe {
    @Param({"fixed-96", "fixed-640", "fixed-48000", "fixed-1048576", "chunked-96",
            "chunked-48000", "chunked-1048576", "fragmented-8192"})
    public String scenario;
    @Param({"legacy", "sized"}) public String mode;
    private ScheduledFuture<?> deadline;
    private MethodHandle open, read;
    private byte[] expected;
    private int fragment;

    @Setup(Level.Trial) public void setup() throws Exception {
        Class<?> response = Class.forName("io.ominicat.providers.CompatibleClient$Response");
        DeploymentProbe.verify(ResponseBytesProbe.class, response);
        int bytes = Integer.parseInt(scenario.substring(scenario.indexOf('-') + 1));
        expected = new byte[bytes];
        new Random(797).nextBytes(expected);
        fragment = scenario.startsWith("fragmented") ? 7 : scenario.startsWith("chunked") ? 4096 : Integer.MAX_VALUE;
        var lookup = MethodHandles.privateLookupIn(response, MethodHandles.lookup());
        var signature = MethodType.methodType(void.class, InputStream.class, ScheduledFuture.class,
                int.class, AtomicBoolean.class);
        if (mode.equals("sized")) {
            var constructor = lookup.findConstructor(response, signature.appendParameterTypes(int.class));
            open = MethodHandles.insertArguments(constructor, 4, scenario.startsWith("fixed") ? bytes : -1);
        } else open = lookup.findConstructor(response, signature);
        open = open.asType(signature.changeReturnType(AutoCloseable.class));
        read = lookup.findVirtual(response, "bytes", MethodType.methodType(byte[].class))
                .asType(MethodType.methodType(byte[].class, AutoCloseable.class));
        // Deadline scheduling and HTTP headers are outside this body-only measurement.
        var tasks = new ScheduledThreadPoolExecutor(1);
        try {
            deadline = tasks.schedule(() -> {}, 1, TimeUnit.DAYS);
            deadline.cancel(false);
        } finally { tasks.shutdownNow(); }
        if (!tasks.awaitTermination(5, TimeUnit.SECONDS)) throw new IllegalStateException("fixture thread did not exit");
    }

    @Benchmark public byte[] materialize() throws Throwable {
        InputStream input = new ByteArrayInputStream(expected) {
            @Override public synchronized int read(byte[] bytes, int offset, int length) {
                return super.read(bytes, offset, Math.min(length, fragment));
            }
        };
        try (AutoCloseable response = (AutoCloseable) open.invokeExact(input, deadline, 8 << 20, new AtomicBoolean())) {
            byte[] body = (byte[]) read.invokeExact(response);
            if (body == expected || !Arrays.equals(expected, body) || input.read() != -1) {
                throw new IllegalStateException("incorrect response content");
            }
            return body;
        }
    }
}
