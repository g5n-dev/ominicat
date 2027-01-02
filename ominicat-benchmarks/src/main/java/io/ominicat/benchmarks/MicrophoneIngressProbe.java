package io.ominicat.benchmarks;

import io.ominicat.core.Frame;
import io.ominicat.core.Pipeline;
import io.ominicat.core.Processor;
import io.ominicat.core.SessionOptions;
import io.ominicat.core.spi.PluginRegistry;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/** One new session per batch. A passthrough marker exercises the queue after the PCM, without HTTP. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class MicrophoneIngressProbe {
    @Param({"timed-1", "timed-25", "timed-256", "timed-500", "queued-500", "sync-25", "sync-500"})
    public String scenario;

    private final Frame marker = new Frame.Text("buffered");
    private final PluginRegistry registry = new PluginRegistry();
    private final SessionOptions sessionOptions = new SessionOptions(512);
    private Frame[] pcm;
    private Map<String, String> options;
    private int expected;

    @Setup public void setup() throws Exception { prepare(1024); }

    private void prepare(int capacity) throws Exception {
        var args = scenario.split("-");
        boolean sync = args[0].equals("sync");
        pcm = new Frame[Integer.parseInt(args[1])];
        for (int i = 0; i < pcm.length; i++) {
            var data = ByteBuffer.allocate(640).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            for (int j = 0; j < 320; j++) data.putShort((short) (320 * i + j));
            pcm[i] = new Frame.Audio(data.flip(), 16000, 1, "mic", 320L * i);
        }
        options = Map.of("model", "synthetic", "apiKeyEnv", "", "baseUrl", "http://127.0.0.1",
                "providerQueueCapacity", sync ? "0" : Integer.toString(capacity),
                "providerQueueTimeoutMillis", args[0].equals("timed") ? "30000" : "0");
        // Async passthrough re-enters the session once, after the original input.
        expected = pcm.length + (sync ? 1 : 2);
        try (var processor = stage()) {
            DeploymentProbe.verify(MicrophoneIngressProbe.class, processor.getClass());
        }
    }

    private Processor stage() { return registry.create("openai-transcribe", options); }

    @Benchmark public long submit() throws Exception {
        var received = new ArrayList<Frame>(1);
        try (var session = Pipeline.builder().add(stage()).build().openSession(sessionOptions, received::add)) {
            for (var packet : pcm) {
                if (!session.trySubmit(packet)) break;
            }
            session.trySubmit(marker);
            session.finish();
            session.completion().get(5, TimeUnit.SECONDS);
            var stats = session.metrics();
            if (!List.of(marker).equals(received) || stats.processed() != expected
                    || stats.accepted() != expected || stats.failed() != 0) {
                throw new IllegalStateException("incomplete microphone batch " + stats);
            }
            return stats.processed();
        }
    }

    /** Count overloads separately. Never include a rejected session in a timing comparison. */
    public static void main(String[] args) throws Exception {
        var probe = new MicrophoneIngressProbe();
        probe.scenario = "timed-500";
        probe.prepare(64);
        int completed = 0;
        for (int i = -48; i < 160; i++) {
            try {
                probe.submit();
                if (i >= 0) completed++;
            } catch (ExecutionException failure) {
                if (!(failure.getCause() instanceof RejectedExecutionException)) throw failure;
            }
        }
        System.out.println("completed=" + completed + " rejected=" + (160 - completed));
    }
}
