package io.ominicat.server;

import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.PluginRegistry;
import io.ominicat.core.spi.ProcessorFactory;
import java.util.List;
import java.util.Map;

/** Time a loopback interrupt ACK and a new echo with known asynchronous work outstanding. */
public final class CallbackReset implements TransportTrial.Exchange, ProcessorFactory {
    private static final String END = "{\"type\":\"end\"}";
    private static final String INTERRUPT = "{\"type\":\"interrupt\"}";
    private final int count;
    private final int stride;
    private final AsyncEmitter[] rotate;
    private RawWebSocketClient client;
    private volatile int resets;

    private CallbackReset(int count, int stride, boolean rolling) {
        this.count = count;
        this.stride = stride;
        if (rolling && stride != 1) throw new IllegalArgumentException("rotation registers every release");
        rotate = new AsyncEmitter[rolling ? count / 2 : 0];
    }

    @Override public String type() { return "callback-reset"; }

    private static boolean setup(Frame frame) {
        return frame instanceof Frame.Text text && text.text().startsWith("register-");
    }

    @Override public Processor create(Map<String, String> options) {
        if (options.containsKey("expand")) return (frame, sink) -> {
            int copies = setup(frame) ? count + rotate.length : 1;
            for (int i = 0; i < copies; i++) sink.accept(frame);
        };
        return new AsyncProcessor() {
            private int registered;
            private int released;
            private AsyncEmitter last;

            @Override public void processAsync(Frame frame, AsyncEmitter emitter) {
                if (!setup(frame)) {
                    check(registered == 0 && released == 0);
                    check(emitter.tryEmit(frame));
                    emitter.complete();
                    return;
                }
                int index = registered++;
                if (stride > 0 && index % stride == 0) {
                    emitter.onCancel(() -> check(rotate.length + released++ * stride == index));
                }
                if (index < rotate.length) rotate[index] = emitter;
                if (registered == count && rotate.length > 0) {
                    // Complete the oldest callbacks and refill those slots before interruption.
                    for (int i = 0; i < rotate.length; i++) {
                        rotate[i].complete();
                        check(!rotate[i].isCancelled());
                        rotate[i] = null;
                    }
                }
                if (registered == count + rotate.length) {
                    last = emitter;
                    // The preparation echo follows the last registration.
                    check(emitter.tryEmit(frame));
                }
            }

            @Override public void onInterrupt() {
                check(registered == count + rotate.length);
                check(released == (stride == 0 ? 0 : 1 + (count - 1) / stride));
                check(last.isCancelled() && !last.tryEmit(new Frame.Text("late")));
                last.complete();
                last = null;
                registered = released = 0;
                resets++;
            }
        };
    }

    @Override public void prepare(int index) throws Exception {
        check(resets == index);
        String request = "{\"type\":\"text\",\"text\":\"register-" + index + "\"}";
        client.text(request);
        expect(request);
    }

    @Override public long run(int index) throws Exception {
        String replacement = "{\"type\":\"text\",\"text\":\"replacement-" + index + "\"}";
        client.text(INTERRUPT);
        client.text(replacement);
        expect(INTERRUPT);
        long ack = System.nanoTime();
        expect(replacement);
        check(resets == index + 1);
        return ack;
    }

    private void expect(String expected) throws Exception {
        var frame = client.read();
        check(frame.opcode() == 1 && frame.text().equals(expected));
    }

    private static void check(boolean condition) {
        if (!condition) throw new IllegalStateException("wrong reset, echo or release order");
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("expected one callback scenario");
        String scenario = args[0];
        String[] parts = scenario.split("-", -1);
        boolean rolling = parts.length == 3 && parts[2].equals("rolling");
        if (!rolling && parts.length != 2) throw new IllegalArgumentException("expected count-stride[-rolling]");
        int count = Integer.parseInt(parts[0]);
        int stride = Integer.parseInt(parts[1]);
        int warmup = count <= 1024 ? 1024 : count <= 8193 ? 256 : 48;
        int samples = count <= 1024 ? 4096 : count <= 8193 ? 1024 : 192;
        var probe = new CallbackReset(count, stride, rolling);
        var plugins = new PluginRegistry();
        plugins.register(probe);
        var stages = List.of(new RuntimeConfig.Stage(probe.type(), Map.of("expand", "yes")),
                new RuntimeConfig.Stage(probe.type(), Map.of()));
        var config = new RuntimeConfig("127.0.0.1", 0, count, 1, 4096, 15, null, stages, 2);
        try (var server = new OminiCatServer(config, plugins).start()) {
            try (var peer = new RawWebSocketClient(server.port())) {
                check(peer.status == 101);
                probe.client = peer;
                TransportTrial.run(scenario, 2, warmup, samples, probe);
                peer.text(END);
                probe.expect(END);
                var close = peer.read();
                check(close.opcode() == 8 && close.closeCode() == 1000);
            }
            TransportTrial.awaitRelease(server);
        }
    }
}
