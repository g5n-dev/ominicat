package io.ominicat.core;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.lang.management.ManagementFactory;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

final class SessionLaunchRetentionTest {
    private record Sample(Object held, WeakReference<?> output, WeakReference<?> stage,
                          WeakReference<?> pipeline, WeakReference<?> session) { }

    @Test void metricsAndWorkerDiagnosticsDoNotPinStartupArguments() throws Exception {
        assumeFalse(ManagementFactory.getRuntimeMXBean().getInputArguments().contains("-XX:+DisableExplicitGC"));
        var samples = new ArrayList<Sample>();
        for (boolean deferred : new boolean[]{false, true}) {
            samples.add(open(deferred, true));
            samples.add(open(deferred, false));
        }
        collect(samples);
        for (var sample : samples) {
            assertNull(sample.output.get(), "output");
            assertNull(sample.stage.get(), "processor");
            assertNull(sample.pipeline.get(), "pipeline");
            if (sample.held instanceof PipelineSession session) assertEquals(1, session.metrics().processed());
            else assertNull(sample.session.get(), "session retained by worker");
        }
        Reference.reachabilityFence(samples);
    }

    /** Count the same references on prebuilt distributions without a test runner. */
    public static void main(String[] args) throws Exception {
        // Early distributions predate openOnWorker.
        if (args.length > 1 || args.length == 1 && !args[0].equals("direct")) {
            throw new IllegalArgumentException("expected [direct]");
        }
        for (boolean deferred : new boolean[]{false, true}) {
            if (args.length == 1 && deferred) break;
            for (boolean keepSession : new boolean[]{true, false}) {
                var samples = new ArrayList<Sample>();
                for (int i = 0; i < 64; i++) samples.add(open(deferred, keepSession));
                collect(samples);
                System.out.printf("deferred=%s sessionRoot=%s output=%d stage=%d pipeline=%d session=%d%n",
                        deferred, keepSession, samples.stream().filter(s -> s.output.get() != null).count(),
                        samples.stream().filter(s -> s.stage.get() != null).count(),
                        samples.stream().filter(s -> s.pipeline.get() != null).count(),
                        samples.stream().filter(s -> s.session.get() != null).count());
                Reference.reachabilityFence(samples);
            }
        }
    }

    private static Sample open(boolean deferred, boolean keepSession) throws Exception {
        var worker = new AtomicReference<Thread>();
        var input = new Frame.Text("first");
        Processor stage = (frame, next) -> {
            if (!worker.compareAndSet(null, Thread.currentThread())) throw new AssertionError("repeat invocation");
            next.accept(frame);
        };
        FrameSink output = frame -> {
            if (input != frame) throw new AssertionError("wrong output");
        };
        Pipeline pipeline = Pipeline.builder().add(stage).build();
        Supplier<Pipeline> initializer = () -> pipeline;
        var options = new SessionOptions(1);
        var session = deferred ? PipelineSession.openOnWorker(initializer, options, output)
                : pipeline.openSession(options, output);
        try (session) {
            if (!session.trySubmit(input)) throw new AssertionError("input rejected");
            session.finish();
            session.completion().get(5, TimeUnit.SECONDS);
        }
        var thread = worker.get();
        thread.join(5000);
        if (thread.isAlive()) throw new AssertionError("join timed out");
        return new Sample(keepSession ? session : thread, new WeakReference<>(output), new WeakReference<>(stage),
                new WeakReference<>(pipeline), new WeakReference<>(session));
    }

    private static boolean reachable(Sample s) {
        return s.output.get() != null || s.stage.get() != null || s.pipeline.get() != null
                || (s.held instanceof Thread && s.session.get() != null);
    }

    private static void collect(List<Sample> samples) throws InterruptedException {
        for (int i = 0; i < 30 && samples.stream().anyMatch(SessionLaunchRetentionTest::reachable); i++) {
            System.gc();
            Thread.sleep(20);
        }
    }
}
