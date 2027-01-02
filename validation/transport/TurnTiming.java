package io.ominicat.server;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.Map;

/** Compare when the client sends turn_end, using the same transcript and evaluation checks. */
public final class TurnTiming implements TransportTrial.Exchange {
    private final TransportTrial.Exchange exchange;
    private final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
    private long[] ids;
    private long[] initial;
    private ThreadInfo[] info;
    private long compilation;

    private TurnTiming(TransportTrial.Exchange exchange) {
        this.exchange = exchange;
    }

    public static void main(String[] args) throws Exception {
        String scenario = args[0];
        boolean wait = switch (scenario) {
            case "together", "together-long", "together-extra-long" -> false;
            case "wait", "wait-long", "wait-extra-long" -> true;
            default -> throw new IllegalArgumentException("unknown schedule");
        };
        boolean longer = scenario.endsWith("-long");
        String profile = scenario.endsWith("-extra-long") ? "conversation-extra" : "conversation";
        new ConfiguredRoundTrip().run(profile, scenario, longer ? 16384 : 4096, longer ? 32768 : 8192,
                wait, TurnTiming::new);
    }

    @Override public long run(int index) throws Exception {
        return exchange.run(index);
    }

    @Override public void beforeSamples() {
        if (!threads.isThreadCpuTimeEnabled()) throw new IllegalStateException("thread counters unavailable");
        ids = threads.getAllThreadIds();
        info = threads.getThreadInfo(ids);
        initial = new long[ids.length];
        for (int i = 0; i < ids.length; i++) initial[i] = threads.getThreadCpuTime(ids[i]);
        compilation = ManagementFactory.getCompilationMXBean().getTotalCompilationTime();
    }

    // All three roles run on persistent platform threads in this Java 17 fixture.
    // Never record names, IDs or stacks. Compilation time is a separate MXBean clock.
    @Override public Map<String, Long> counters() {
        long compiled = ManagementFactory.getCompilationMXBean().getTotalCompilationTime() - compilation;
        long client = 0, network = 0, worker = 0;
        for (int i = 0; i < ids.length; i++) {
            if (info[i] == null || initial[i] < 0) continue;
            long elapsed = threads.getThreadCpuTime(ids[i]) - initial[i];
            if (elapsed < 0) continue;
            if (ids[i] == Thread.currentThread().getId()) client = elapsed;
            else if (info[i].getThreadName().startsWith("nioEventLoopGroup-")) network += elapsed;
            else if (info[i].getThreadName().startsWith("ominicat-session-")) worker += elapsed;
        }
        if (client <= 0 || network <= 0 || worker <= 0 || compiled < 0) {
            throw new IllegalStateException("incomplete turn timing");
        }
        return Map.of("clientNs", client, "networkNs", network, "workerNs", worker, "compilationMs", compiled);
    }
}
