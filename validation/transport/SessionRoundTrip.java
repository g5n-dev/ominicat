package io.ominicat.server;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.PluginRegistry;
import io.ominicat.core.spi.ProcessorFactory;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** One new loopback connection per operation, from TCP connect through cleanup. */
public final class SessionRoundTrip {
    private static final int WARMUP = 64;
    private static final int SAMPLES = 192;
    private static final String END = "{\"type\":\"end\"}";

    private SessionRoundTrip() { }

    public static void main(String[] args) throws Exception {
        String scenario = args[0];
        int stages = switch (scenario) {
            case "one", "delay" -> 1;
            case "four" -> 4;
            case "sixteen" -> 16;
            default -> throw new IllegalArgumentException(scenario);
        };
        var stage = new RuntimeConfig.Stage("test-echo", Map.of());
        var config = new RuntimeConfig("127.0.0.1", 0, 4, 1, 4096, 15, null, Collections.nCopies(stages, stage));
        String profile = args.length == 2 ? args[1] : "";
        boolean extended = profile.equals("drain-tail") || profile.equals("overlap-tail");
        if (profile.equals("drain") || profile.equals("drain-tail")) {
            config = new RuntimeConfig(config.host(), config.port(), config.queueCapacity(), config.maxSessions(),
                    config.maxFrameBytes(), config.idleTimeoutSeconds(), null, config.stages(),
                    config.maxConnections(), 10);
            check(config.drainTimeoutSeconds() == 10 && config.initializationTimeoutSeconds() == 0);
        } else if (profile.equals("overlap") || profile.equals("overlap-tail")) {
            config = new RuntimeConfig(config.host(), config.port(), config.queueCapacity(), config.maxSessions(),
                    config.maxFrameBytes(), config.idleTimeoutSeconds(), null, config.stages(),
                    config.maxConnections(), 10, 10, 10);
            check(config.initializationTimeoutSeconds() == 10 && config.resetTimeoutSeconds() == 10
                    && config.drainTimeoutSeconds() == 10);
        } else if (args.length > 1) {
            check(profile.equals("deadline"));
            config = new RuntimeConfig(config.host(), config.port(), config.queueCapacity(), config.maxSessions(),
                    config.maxFrameBytes(), config.idleTimeoutSeconds(), null, config.stages(),
                    config.maxConnections(), config.drainTimeoutSeconds(), 10);
            check(config.initializationTimeoutSeconds() == 10);
        }
        var factory = new CountingFactory(scenario.equals("delay"));
        var plugins = new PluginRegistry();
        plugins.register(factory);
        try (var server = new OminiCatServer(config, plugins).start()) {
            TransportTrial.run(scenario, 4, extended ? 512 : WARMUP, extended ? 4096 : SAMPLES, index -> {
                long first;
                try (var socket = new RawWebSocketClient(server.port())) {
                    check(socket.status == 101);
                    String text = "{\"type\":\"text\",\"text\":\"" + index + "\"}";
                    socket.frame(9, new byte[]{(byte) index});
                    var pong = socket.read();
                    check(pong.opcode() == 10 && pong.payload().length == 1 && pong.payload()[0] == (byte) index);
                    first = System.nanoTime();
                    socket.text(text);
                    socket.text(END);
                    var reply = socket.read();
                    check(reply.opcode() == 1 && reply.text().equals(text));
                    var end = socket.read();
                    check(end.opcode() == 1 && end.text().equals(END));
                    var close = socket.read();
                    check(close.opcode() == 8 && close.closeCode() == 1000);
                }
                TransportTrial.awaitRelease(server);
                // One preflight, then an independent instance per stage of every session.
                int expected = (index + 2) * stages;
                check(factory.created.get() == expected && factory.closed.get() == expected);
                return first;
            });
        }
    }

    private static void check(boolean condition) {
        if (!condition) throw new IllegalStateException("unexpected session result");
    }

    private static final class CountingFactory implements ProcessorFactory {
        private final boolean delayed;
        private final AtomicInteger created = new AtomicInteger();
        private final AtomicInteger closed = new AtomicInteger();

        CountingFactory(boolean delayed) { this.delayed = delayed; }

        @Override public String type() { return "test-echo"; }

        @Override public Processor create(Map<String, String> options) {
            if (delayed) {
                try { Thread.sleep(5); }
                catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
            }
            created.incrementAndGet();
            return new Processor() {
                private boolean released;

                @Override public void process(Frame frame, FrameSink next) throws Exception {
                    check(!released);
                    next.accept(frame);
                }

                @Override public void close() {
                    check(!released);
                    released = true;
                    closed.incrementAndGet();
                }
            };
        }
    }
}
