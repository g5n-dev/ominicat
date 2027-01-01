package io.ominicat.server;

import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.PluginRegistry;
import io.ominicat.core.spi.ProcessorFactory;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Interrupt a real connection and verify reset before the next unique echo. */
public final class ResetRoundTrip implements ProcessorFactory {
    private static final String END = "{\"type\":\"end\"}";
    private static final String INTERRUPT = "{\"type\":\"interrupt\"}";
    private static final int WARMUP = 1024;
    private static final int SAMPLES = 4096;
    private final AtomicInteger released = new AtomicInteger();
    private final AtomicInteger resets = new AtomicInteger();
    private final boolean asynchronous;

    private ResetRoundTrip(boolean asynchronous) { this.asynchronous = asynchronous; }

    @Override public String type() { return "reset-echo"; }

    @Override public Processor create(Map<String, String> options) {
        if (asynchronous) return new AsyncProcessor() {
            @Override public void processAsync(Frame frame, AsyncEmitter emitter) {
                if (frame instanceof Frame.Text) emitter.onCancel(released::incrementAndGet);
                check(emitter.tryEmit(frame));
                if (!(frame instanceof Frame.Text)) emitter.complete();
            }
            @Override public void onInterrupt() { resets.incrementAndGet(); }
        };
        return new Processor() {
            @Override public void process(Frame frame, FrameSink next) throws Exception { next.accept(frame); }
            @Override public void onInterrupt() { resets.incrementAndGet(); }
        };
    }

    public static void main(String[] args) throws Exception {
        String scenario = args[0];
        int stages = switch (scenario) {
            case "disabled", "one", "cancel", "repeated" -> 1;
            case "sixteen" -> 16;
            default -> throw new IllegalArgumentException(scenario);
        };
        var factory = new ResetRoundTrip(scenario.equals("cancel"));
        var plugins = new PluginRegistry();
        plugins.register(factory);
        var stage = new RuntimeConfig.Stage(factory.type(), Map.of());
        var config = new RuntimeConfig("127.0.0.1", 0, 8, 1, 4096, 15, null, Collections.nCopies(stages, stage));
        if (args.length > 1) {
            boolean overlap = args.length == 2 && args[1].equals("overlap");
            check(overlap || args.length == 2 && args[1].equals("deadline"));
            int drain = overlap ? 10 : 0;
            int seconds = scenario.equals("disabled") ? 0 : 10;
            config = new RuntimeConfig(config.host(), config.port(), config.queueCapacity(), config.maxSessions(),
                    config.maxFrameBytes(), config.idleTimeoutSeconds(), null, config.stages(), config.maxConnections(),
                    drain, 0, seconds);
            check(config.resetTimeoutSeconds() == seconds && config.drainTimeoutSeconds() == drain);
        }
        int commands = scenario.equals("repeated") ? 4 : 1;
        try (var server = new OminiCatServer(config, plugins).start()) {
            try (var socket = new RawWebSocketClient(server.port())) {
                check(socket.status == 101);
                String first = "{\"type\":\"text\",\"text\":\"start\"}";
                socket.text(first);
                expect(socket, first);
                TransportTrial.run(scenario, commands + 1, WARMUP, SAMPLES, index -> {
                    int previous = factory.resets.get();
                    String text = "{\"type\":\"text\",\"text\":\"" + index + "\"}";
                    for (int j = 0; j < commands; j++) socket.text(INTERRUPT);
                    socket.text(text);
                    expect(socket, INTERRUPT);
                    long ack = System.nanoTime();
                    for (int j = 1; j < commands; j++) expect(socket, INTERRUPT);
                    expect(socket, text);
                    int delta = factory.resets.get() - previous;
                    check(delta >= stages && delta <= commands * stages);
                    check(factory.released.get() == (factory.asynchronous ? index + 1 : 0));
                    return ack;
                });
                // Retire the last open continuation before draining.
                socket.text(INTERRUPT);
                expect(socket, INTERRUPT);
                socket.text(END);
                expect(socket, END);
                var close = socket.read();
                check(close.opcode() == 8 && close.closeCode() == 1000);
                check(factory.released.get() == (factory.asynchronous ? WARMUP + SAMPLES + 1 : 0));
            }
            TransportTrial.awaitRelease(server);
        }
    }

    private static void expect(RawWebSocketClient socket, String text) throws Exception {
        var message = socket.read();
        check(message.opcode() == 1 && message.text().equals(text));
    }

    private static void check(boolean condition) {
        if (!condition) throw new IllegalStateException("reset, reply or release mismatch");
    }
}
