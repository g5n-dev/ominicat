package io.ominicat.server;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.util.RawValue;
import io.ominicat.core.WorkerThreads;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.RuntimeMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.ThreadMXBean;

/** Read-only, aggregate console telemetry. Sampling is requested by HTTP, never by frame dispatch. */
final class RuntimeSnapshot {
    /** Resolve local JVM handles on first observation. Values are read live on every request. */
    private static final class Beans {
        static final MemoryMXBean MEMORY = ManagementFactory.getMemoryMXBean();
        static final RuntimeMXBean RUNTIME = ManagementFactory.getRuntimeMXBean();
        static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
        static final BufferPoolMXBean DIRECT = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)
                .stream().filter(pool -> pool.getName().equals("direct")).findFirst().orElse(null);
    }

    private final ObjectMapper mapper = new ObjectMapper();
    private final ObjectNode blueprint;

    RuntimeSnapshot(RuntimeConfig config, boolean bearerRequired) {
        blueprint = mapper.createObjectNode().put("schemaVersion", 1).put("status", "running");
        var pipeline = mapper.createObjectNode().put("editable", false).put("nodeTracing", false);
        var stages = pipeline.putArray("stages");
        for (int index = 0; index < config.stages().size(); index++) {
            stages.addObject().put("id", "stage-" + index).put("index", index)
                    .put("type", config.stages().get(index).type());
        }
        // Jackson writes and escapes the whole subtree. Never accept a caller-supplied JSON fragment.
        blueprint.putRawValue("pipeline", new RawValue(pipeline.toString()));
        // Explicit allowlist: never serialize RuntimeConfig, its options, or environment references.
        blueprint.putObject("config").put("queueCapacity", config.queueCapacity())
                .put("maxSessions", config.maxSessions()).put("maxConnections", config.maxConnections())
                .put("maxFrameBytes", config.maxFrameBytes()).put("idleTimeoutSeconds", config.idleTimeoutSeconds())
                .put("drainTimeoutSeconds", config.drainTimeoutSeconds())
                .put("initializationTimeoutSeconds", config.initializationTimeoutSeconds())
                .put("resetTimeoutSeconds", config.resetTimeoutSeconds())
                .put("writeTimeoutSeconds", config.writeTimeoutSeconds())
                .put("maxPendingOutputBytes", 4L * config.maxFrameBytes());
        blueprint.putObject("security").put("bearerRequired", bearerRequired);
        blueprint.putObject("activity").put("supported", true).put("mode", "connection-opt-in");
    }

    String json(OminiCatServer.Resources resources, Counters counters) throws JsonProcessingException {
        // The private allowlist is immutable after construction. Each request
        // contributes fresh top-level siblings, never edits its children.
        ObjectNode snapshot = mapper.createObjectNode().setAll(blueprint);
        snapshot.putObject("runtime").put("javaVersion", System.getProperty("java.version"))
                .put("workerBackend", WorkerThreads.virtualThreadsAvailable() ? "virtual" : "platform")
                .put("uptimeMillis", Beans.RUNTIME.getUptime())
                .put("availableProcessors", Runtime.getRuntime().availableProcessors());
        snapshot.putObject("metrics").put("connections", resources.connections())
                .put("activeSessions", resources.activeSessions()).put("admittedSessions", resources.admittedSessions())
                .put("pipelineWorkers", resources.pipelineWorkers()).put("pendingOutputBytes", resources.pendingOutputBytes())
                .put("sessionsTotal", counters.sessionsTotal()).put("framesInTotal", counters.framesInTotal())
                .put("framesOutTotal", counters.framesOutTotal()).put("rejectedTotal", counters.rejectedTotal())
                .put("failuresTotal", counters.failuresTotal()).put("bytesOutTotal", counters.bytesOutTotal());
        MemoryUsage heap = Beans.MEMORY.getHeapMemoryUsage();
        MemoryUsage nonHeap = Beans.MEMORY.getNonHeapMemoryUsage();
        var memory = snapshot.putObject("memory").put("heapUsedBytes", heap.getUsed())
                .put("heapCommittedBytes", heap.getCommitted()).put("heapMaxBytes", heap.getMax())
                .put("nonHeapUsedBytes", nonHeap.getUsed()).put("nonHeapCommittedBytes", nonHeap.getCommitted())
                .put("directUsedBytes", -1L).put("directCapacityBytes", -1L).put("directBufferCount", -1L);
        BufferPoolMXBean pool = Beans.DIRECT;
        if (pool != null) {
            // MXBean values may be -1 when unavailable. They do not describe total native memory.
            memory.put("directUsedBytes", pool.getMemoryUsed()).put("directCapacityBytes", pool.getTotalCapacity())
                    .put("directBufferCount", pool.getCount());
        }
        snapshot.putObject("threads").put("scope", "platform").put("live", Beans.THREADS.getThreadCount())
                .put("daemon", Beans.THREADS.getDaemonThreadCount()).put("peak", Beans.THREADS.getPeakThreadCount());
        return mapper.writeValueAsString(snapshot);
    }

    record Counters(long sessionsTotal, long framesInTotal, long framesOutTotal, long rejectedTotal,
                    long failuresTotal, long bytesOutTotal) { }
}
