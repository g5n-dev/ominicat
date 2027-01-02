package io.ominicat.benchmarks;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Pipeline;
import io.ominicat.core.PipelineSession;
import io.ominicat.core.Processor;
import io.ominicat.core.SessionOptions;
import java.lang.management.ManagementFactory;
import java.util.concurrent.TimeUnit;

/** Measure opening a session on the caller separately from the steady worker allocation probe. */
public final class SessionSetupProbe implements FrameSink {
    private static final Frame INPUT = new Frame.Text("first");
    private static final SessionOptions OPTIONS = new SessionOptions(1);
    private int calls;
    private int outputs;
    private int closed;
    private Thread worker;

    @Override public void accept(Frame output) {
        if (output != INPUT || calls != 4 || outputs++ != 0) throw new IllegalStateException("unexpected first output");
        worker = Thread.currentThread();
    }

    private final class Stage implements Processor {
        private final int index;
        Stage(int index) { this.index = index; }
        @Override public void process(Frame input, FrameSink next) throws Exception {
            if (index != calls++) throw new IllegalStateException("call order");
            next.accept(input);
        }
        @Override public void close() {
            if (index != 3 - closed++) throw new IllegalStateException("cleanup order");
        }
    }

    private Pipeline build() {
        var builder = Pipeline.builder();
        for (int j = 0; j < 4; j++) builder.add(new Stage(j));
        return builder.build();
    }

    private static void group(com.sun.management.ThreadMXBean bean, int count, boolean report,
                              boolean includeBuild, boolean deferred) throws Exception {
        long opened = 0, bytes = 0, joined = 0;
        for (int i = 0; i < count; i++) {
            var probe = new SessionSetupProbe();
            Pipeline pipeline = includeBuild ? null : probe.build();
            long before = bean.getCurrentThreadAllocatedBytes();
            long started = System.nanoTime();
            if (includeBuild && !deferred) pipeline = probe.build();
            try (PipelineSession session = deferred ? PipelineSession.openOnWorker(probe::build, OPTIONS, probe)
                    : pipeline.openSession(OPTIONS, probe)) {
                opened += System.nanoTime() - started;
                long after = bean.getCurrentThreadAllocatedBytes();
                if (before < 0 || after <= before) throw new IllegalStateException("caller allocation unavailable");
                bytes += after - before;
                if (!session.trySubmit(INPUT)) throw new IllegalStateException("first request rejected");
                session.finish();
                session.completion().get(10, TimeUnit.SECONDS);
                var metrics = session.metrics();
                if (probe.outputs != 1 || probe.closed != 4 || metrics.accepted() != 1 || metrics.processed() != 1
                        || metrics.rejected() != 0 || metrics.cancelled() != 0 || metrics.failed() != 0
                        || metrics.queueDepth() != 0 || probe.worker == Thread.currentThread()) {
                    throw new IllegalStateException("incomplete session");
                }
            }
            probe.worker.join(10000);
            if (probe.worker.isAlive()) throw new IllegalStateException("worker still alive");
            joined += System.nanoTime() - started;
        }
        if (report) {
            System.out.println("{\"sessions\":" + count + ",\"openNs\":" + opened
                    + ",\"callerBytes\":" + bytes + ",\"joinedNs\":" + joined + "}");
        }
    }

    public static void main(String[] args) throws Exception {
        DeploymentProbe.verify(SessionSetupProbe.class, Pipeline.class);
        DeploymentProbe.verify(SessionSetupProbe.class, PipelineSession.class);
        var bean = ManagementFactory.getPlatformMXBean(com.sun.management.ThreadMXBean.class);
        if (bean == null || !bean.isThreadAllocatedMemorySupported() || !bean.isThreadAllocatedMemoryEnabled()) {
            throw new IllegalStateException("caller allocation counter required");
        }
        boolean extended = args.length == 2 && "extended".equals(args[1]);
        boolean deferred = extended && "deferred".equals(args[0]);
        boolean includeBuild = deferred || (args.length > 0 && "build".equals(args[0]));
        if (args.length > (extended ? 2 : 1) || (!includeBuild && args.length != 0)) {
            throw new IllegalArgumentException("expected [build] or (build|deferred) extended");
        }
        group(bean, extended ? 2048 : 300, false, includeBuild, deferred);
        for (int i = 0; i < 5; i++) group(bean, extended ? 1024 : 100, true, includeBuild, deferred);
    }
}
