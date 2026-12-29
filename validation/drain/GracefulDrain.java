package io.ominicat.server;

import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.PluginRegistry;
import io.ominicat.core.spi.ProcessorFactory;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/** One loopback session at a time. A pong proves END returned to the event loop before the branch finishes. */
public final class GracefulDrain implements ProcessorFactory {
    private static final String END = "{\"type\":\"end\"}";
    private static final OminiCatServer.Resources EMPTY = new OminiCatServer.Resources(0, 0, 0, 0, 0);
    private volatile CountDownLatch gate;

    @Override public String type() { return "drain-probe"; }

    @Override public Processor create(Map<String, String> options) {
        CountDownLatch release = gate;
        return (frame, sink) -> {
            if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("peer failed to release END");
            sink.accept(frame);
        };
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("config warmup samples");
        var config = RuntimeConfig.load(Path.of(args[0]));
        if (!config.host().equals("127.0.0.1") || config.port() != 0 || config.stages().size() != 1
                || !config.stages().get(0).type().equals("drain-probe")) throw new IllegalArgumentException("bad fixture");
        int warmup = Integer.parseInt(args[1]), samples = Integer.parseInt(args[2]);
        var bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        var os = (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        var allocated = ThreadMXBean.class.getMethod("getTotalThreadAllocatedBytes");
        if ((long) allocated.invoke(bean) < 0) throw new IllegalStateException("allocation counter unavailable");
        long[] elapsed = new long[samples];
        var fixture = new GracefulDrain();
        var registry = new PluginRegistry().register(fixture);
        try (var server = new OminiCatServer(config, registry).start()) {
            for (int i = 0; i < warmup; i++) fixture.session(server);
            long before = (long) allocated.invoke(bean);
            long cpuBefore = os.getProcessCpuTime();
            long start = System.nanoTime();
            for (int i = 0; i < samples; i++) elapsed[i] = fixture.session(server);
            long total = System.nanoTime() - start;
            long cpu = os.getProcessCpuTime() - cpuBefore;
            long bytes = (long) allocated.invoke(bean) - before;
            Arrays.sort(elapsed);
            if (elapsed[0] <= 0 || cpu <= 0 || bytes <= 0) throw new IllegalStateException("invalid sample");
            System.out.printf("""
                    {"warmup":%d,"samples":%d,"elapsedNs":%d,"cpuNs":%d,"allocatedBytes":%d,"endP50Ns":%d,"endP99Ns":%d}
                    """, warmup, samples, total, cpu, bytes, elapsed[(samples - 1) / 2], elapsed[(int) Math.ceil(samples * 0.99) - 1]);
        }
    }

    private long session(OminiCatServer server) throws Exception {
        gate = new CountDownLatch(1);
        long latency;
        try (var socket = new RawWebSocketClient(server.port())) {
            if (socket.status != 101) throw new IllegalStateException("upgrade failed");
            long start = System.nanoTime();
            socket.text(END);
            socket.frame(9, new byte[] {42});
            var reply = socket.read();
            if (reply.opcode() != 10 || !Arrays.equals(reply.payload(), new byte[] {42})) {
                throw new IllegalStateException("missing pong");
            }
            gate.countDown();
            var echoed = socket.read();
            var close = socket.read();
            if (echoed.opcode() != 1 || !END.equals(echoed.text()) || close.opcode() != 8 || close.closeCode() != 1000) {
                throw new IllegalStateException("incomplete or reordered END");
            }
            latency = System.nanoTime() - start;
        } finally { gate.countDown(); }
        long start = System.nanoTime();
        while (!server.resources().equals(EMPTY)) {
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(3)) throw new IllegalStateException("session leak");
            LockSupport.parkNanos(10_000);
        }
        return latency;
    }
}
