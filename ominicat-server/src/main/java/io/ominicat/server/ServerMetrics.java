package io.ominicat.server;

import java.util.EnumMap;
import java.util.concurrent.atomic.LongAdder;

/** Process-local totals for one listener. No peer IDs, failure messages or per-session history. */
final class ServerMetrics {
    enum Timeout {
        INITIALIZATION("initialization"), IDLE("idle"), RESET("reset"), DRAIN("drain"), WRITE("write");

        private final String sample;

        Timeout(String phase) {
            sample = "ominicat_websocket_timeouts_total{phase=\"" + phase + "\"} ";
        }
    }

    private final LongAdder sessions = new LongAdder();
    private final LongAdder framesIn = new LongAdder();
    private final LongAdder framesOut = new LongAdder();
    private final LongAdder rejected = new LongAdder();
    private final LongAdder failures = new LongAdder();
    private final LongAdder bytesOut = new LongAdder();
    private final EnumMap<Timeout, LongAdder> timeouts = new EnumMap<>(Timeout.class);

    ServerMetrics() {
        for (Timeout phase : Timeout.values()) timeouts.put(phase, new LongAdder());
    }

    void opened() { sessions.increment(); }
    void received() { framesIn.increment(); }
    void rejected() { rejected.increment(); }
    void failed() { failures.increment(); }

    void submitted(int size) {
        framesOut.increment();
        bytesOut.add(size);
    }

    /** Only the close that won termination reports a timeout. */
    void timedOut(Timeout phase) {
        failed();
        timeouts.get(phase).increment();
    }

    RuntimeSnapshot.Counters snapshot() {
        return new RuntimeSnapshot.Counters(sessions.sum(), framesIn.sum(), framesOut.sum(),
                rejected.sum(), failures.sum(), bytesOut.sum());
    }

    String prometheus(OminiCatServer.Resources resources) {
        StringBuilder text = new StringBuilder(1280);
        text.append("# HELP ominicat_active_sessions Current WebSocket sessions.\n");
        sample(text, "active_sessions", "gauge", resources.activeSessions());
        sample(text, "sessions_total", "counter", sessions.sum());
        sample(text, "admitted_sessions", "gauge", resources.admittedSessions());
        sample(text, "connections", "gauge", resources.connections());
        sample(text, "live_pipeline_workers", "gauge", resources.pipelineWorkers());
        sample(text, "pending_output_bytes", "gauge", resources.pendingOutputBytes());
        sample(text, "frames_in_total", "counter", framesIn.sum());
        sample(text, "frames_out_total", "counter", framesOut.sum());
        sample(text, "frames_rejected_total", "counter", rejected.sum());
        sample(text, "session_failures_total", "counter", failures.sum());
        sample(text, "bytes_out_total", "counter", bytesOut.sum());
        text.append("# HELP ominicat_websocket_timeouts_total WebSocket sessions closed by a transport timeout.\n")
                .append("# TYPE ominicat_websocket_timeouts_total counter\n");
        timeouts.forEach((phase, count) -> text.append(phase.sample).append(count.sum()).append('\n'));
        return text.toString();
    }

    private static void sample(StringBuilder text, String name, String type, long value) {
        text.append("# TYPE ominicat_").append(name).append(' ').append(type)
                .append("\nominicat_").append(name).append(' ').append(value).append('\n');
    }
}
