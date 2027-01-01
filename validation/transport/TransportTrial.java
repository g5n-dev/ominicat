package io.ominicat.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Shared measurement boundaries for one outstanding loopback exchange. */
final class TransportTrial {
    @FunctionalInterface interface Exchange {
        /** Optional setup before each timed exchange. Included in process CPU and allocation. */
        default void prepare(int index) throws Exception { }

        /** Optional diagnostics. Sample only at the edges of the measured window. */
        default void beforeSamples() { }
        default Map<String, Long> counters() { return Map.of(); }

        /** Number of scheduled starts skipped in the measured window, excluding warmup. */
        default long skippedSlots() { return 0; }

        /** Return the nanoTime when the first response was verified, after verifying all responses. */
        long run(int index) throws Exception;
    }

    private TransportTrial() { }

    static void run(String scenario, int responses, int warmup, int samples, Exchange exchange) throws Exception {
        var bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        var os = (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        var allocation = ThreadMXBean.class.getMethod("getTotalThreadAllocatedBytes");
        if ((long) allocation.invoke(bean) < 0) throw new IllegalStateException("allocation counter unavailable");
        long[] first = new long[samples], complete = new long[samples];
        exchange.prepare(0);
        long cold = System.nanoTime();
        exchange.run(0);
        cold = System.nanoTime() - cold;
        for (int i = 1; i < warmup; i++) {
            exchange.prepare(i);
            exchange.run(i);
        }
        exchange.beforeSamples();
        long bytes = (long) allocation.invoke(bean);
        long cpu = os.getProcessCpuTime();
        long wall = System.nanoTime();
        for (int i = 0; i < samples; i++) {
            exchange.prepare(warmup + i);
            long start = System.nanoTime();
            first[i] = exchange.run(warmup + i) - start;
            complete[i] = responses == 1 ? first[i] : System.nanoTime() - start;
            if (first[i] > complete[i]) throw new IllegalStateException("invalid measurement boundary");
        }
        wall = System.nanoTime() - wall;
        cpu = os.getProcessCpuTime() - cpu;
        bytes = (long) allocation.invoke(bean) - bytes;
        if (bytes <= 0 || cpu <= 0) throw new IllegalStateException("missing counters");
        Map<String, Long> counters = exchange.counters();
        var result = new LinkedHashMap<String, Object>(Map.ofEntries(
                Map.entry("scenario", scenario), Map.entry("warmup", warmup), Map.entry("samples", samples),
                Map.entry("responses", responses), Map.entry("first", stats(first)), Map.entry("complete", stats(complete)),
                Map.entry("cpuNs", cpu), Map.entry("allocatedBytes", bytes), Map.entry("coldNs", cold),
                Map.entry("elapsedNs", wall), Map.entry("skippedSlots", exchange.skippedSlots())));
        if (!counters.isEmpty()) result.put("counters", counters);
        System.out.println(new ObjectMapper().writeValueAsString(result));
    }

    private static Map<String, Long> stats(long[] values) {
        Arrays.sort(values);
        if (values[0] <= 0) throw new IllegalStateException("invalid timing");
        return Map.of("totalNs", Arrays.stream(values).sum(), "p50Ns", values[(values.length - 1) / 2],
                "p99Ns", values[(int) Math.ceil(0.99 * values.length) - 1], "maxNs", values[values.length - 1]);
    }

    static void awaitRelease(OminiCatServer server) throws InterruptedException {
        long start = System.nanoTime();
        var empty = new OminiCatServer.Resources(0, 0, 0, 0, 0);
        while (!server.resources().equals(empty)) {
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(3)) throw new IllegalStateException("server leak");
            java.util.concurrent.locks.LockSupport.parkNanos(25_000L);
            if (Thread.interrupted()) throw new InterruptedException();
        }
    }
}
