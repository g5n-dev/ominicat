package io.ominicat.server;

import io.ominicat.providers.ProviderTimeout;
import java.util.EnumMap;
import java.util.Locale;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.LongAdder;

/** Process-local totals for one listener. No peer IDs, failure messages or per-session history. */
final class ServerMetrics {
    enum Timeout { INITIALIZATION, IDLE, RESET, DRAIN, WRITE }

    private final LongAdder sessions = new LongAdder();
    private final LongAdder framesIn = new LongAdder();
    private final LongAdder framesOut = new LongAdder();
    private final LongAdder rejected = new LongAdder();
    private final LongAdder failures = new LongAdder();
    private final LongAdder bytesOut = new LongAdder();
    private final EnumMap<Timeout, Phase> timeouts = phases(Timeout.class, "websocket");
    private final EnumMap<ProviderTimeout, Phase> providerTimeouts = phases(ProviderTimeout.class, "provider");

    /** Each metric label comes from a finite enum and is rendered once per listener. */
    private record Phase(String label, LongAdder count) {
        void appendTo(StringBuilder text) { text.append(label).append(count.sum()).append('\n'); }
    }

    private static <P extends Enum<P>> EnumMap<P, Phase> phases(Class<P> type, String family) {
        var series = new EnumMap<P, Phase>(type);
        String prefix = "ominicat_" + family + "_timeouts_total{phase=\"";
        for (P phase : type.getEnumConstants()) {
            String label = prefix + phase.name().toLowerCase(Locale.ROOT) + "\"} ";
            series.put(phase, new Phase(label, new LongAdder()));
        }
        return series;
    }

    void opened() { sessions.increment(); }
    void received() { framesIn.increment(); }
    void rejected() { rejected.increment(); }
    void failed() { failures.increment(); }

    /** The completion copy wraps an exceptional result exactly once. Ignore nested and suppressed failures. */
    void pipelineFailed(Throwable failure) {
        failed();
        Throwable direct = failure.getClass() == CompletionException.class ? failure.getCause() : failure;
        ProviderTimeout.from(direct).ifPresent(phase -> providerTimeouts.get(phase).count().increment());
    }

    void submitted(int size) {
        framesOut.increment();
        bytesOut.add(size);
    }

    /** Only the close that won termination reports a timeout. */
    void timedOut(Timeout phase) {
        failed();
        timeouts.get(phase).count().increment();
    }

    RuntimeSnapshot.Counters snapshot() {
        return new RuntimeSnapshot.Counters(sessions.sum(), framesIn.sum(), framesOut.sum(),
                rejected.sum(), failures.sum(), bytesOut.sum());
    }

    String prometheus(OminiCatServer.Resources resources) {
        StringBuilder text = new StringBuilder(2048);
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
        timeouts.forEach((phase, series) -> series.appendTo(text));
        text.append("# HELP ominicat_provider_timeouts_total Sessions closed by a bundled HTTP provider timeout.\n")
                .append("# TYPE ominicat_provider_timeouts_total counter\n");
        providerTimeouts.forEach((phase, series) -> series.appendTo(text));
        return text.toString();
    }

    private static void sample(StringBuilder text, String name, String type, long value) {
        text.append("# TYPE ominicat_").append(name).append(' ').append(type)
                .append("\nominicat_").append(name).append(' ').append(value).append('\n');
    }
}
