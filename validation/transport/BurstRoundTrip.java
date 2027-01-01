package io.ominicat.server;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.group.ChannelGroup;
import io.netty.handler.flush.FlushConsolidationHandler;
import io.netty.handler.timeout.WriteTimeoutHandler;
import io.ominicat.core.Frame;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.PluginRegistry;
import io.ominicat.core.spi.ProcessorFactory;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** One unique input and its entire ordered response per round trip over a real WebSocket. */
public final class BurstRoundTrip implements ProcessorFactory {
    private static final int WARMUP = 768;
    private static final int SAMPLES = 2048;
    private final FrameCodec codec = new FrameCodec();
    private final Frame[] replies;
    private final boolean timeFirstPcm;
    private final byte[][] expected;
    private final byte[] buffer = new byte[4096];

    private BurstRoundTrip(String scenario) throws Exception {
        timeFirstPcm = scenario.startsWith("pcm-");
        int count = switch (scenario) {
            case "one" -> 0;
            case "four" -> 3;
            case "sixteen" -> 15;
            case "sixty-four" -> 63;
            case "text-32" -> 31;
            case "text-96" -> 95;
            case "text-128" -> 127;
            case "text-256" -> 255;
            case "pcm-1" -> 1;
            case "pcm-4" -> 4;
            case "audio", "pcm-16k", "pcm-16" -> 16;
            case "pcm-32" -> 32;
            default -> throw new IllegalArgumentException("unknown scenario");
        };
        int rate = switch (scenario) {
            case "audio", "pcm-16k" -> 16000;
            default -> timeFirstPcm ? 24000 : 0;
        };
        int samples = rate / 50;
        replies = new Frame[count];
        expected = new byte[count][];
        for (int i = 0; i < count; i++) {
            replies[i] = rate > 0
                    ? new Frame.Audio(ByteBuffer.allocate(2 * samples), rate, 1, "synthetic", (long) samples * i)
                    : new Frame.Text("fixture output " + i);
            expected[i] = codec.encode(replies[i]).getBytes(StandardCharsets.UTF_8);
        }
    }

    @Override public String type() { return "burst-probe"; }

    @Override public Processor create(Map<String, String> options) {
        return (frame, sink) -> {
            sink.accept(frame);
            if (frame instanceof Frame.Text) {
                for (var reply : replies) sink.accept(reply);
            }
        };
    }

    public static void main(String[] args) throws Exception {
        boolean writes = args.length == 3 && "writes".equals(args[1]);
        if (!writes && args.length != 2) throw new IllegalArgumentException("unknown experiment");
        new BurstRoundTrip(args[0]).exercise(args[0], args[writes ? 2 : 1], writes);
    }

    // Validation only. Attach the treatment on the channel thread after a real upgrade.
    // All variants use one deployed artifact and the same setup barrier.
    private static void install(OminiCatServer server, String mode, boolean writes) throws Exception {
        var connections = OminiCatServer.class.getDeclaredField("connections");
        connections.setAccessible(true);
        var group = (ChannelGroup) connections.get(server);
        if (group.size() != 1) throw new IllegalStateException("expected one connection");
        Channel channel = group.iterator().next();
        channel.eventLoop().submit(() -> {
            if (channel.pipeline().get("websocket-session") == null) throw new IllegalStateException("upgrade missing");
            if (writes) {
                boolean enabled = channel.pipeline().get(WriteDeadline.class) != null;
                if (enabled != mode.equals("C")) throw new IllegalStateException("wrong write policy");
                switch (mode) {
                    case "A", "C" -> { }
                    case "B" -> channel.pipeline().addBefore("websocket-session", "eager", new WriteTimeoutHandler(10));
                    default -> throw new IllegalArgumentException("unknown write policy");
                }
                return;
            }
            switch (mode) {
                case "A" -> { }
                case "B" -> channel.pipeline().addFirst("combined", new FlushConsolidationHandler(16, true));
                case "C" -> channel.pipeline().addFirst("leading", new LeadingFlush());
                default -> throw new IllegalArgumentException("unknown policy");
            }
        }).get(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    private static final class LeadingFlush extends FlushConsolidationHandler {
        private boolean leading = true;
        private final Runnable reset = () -> leading = true;

        LeadingFlush() {
            super(16, true);
        }

        @Override public void flush(ChannelHandlerContext context) throws Exception {
            if (leading) {
                leading = false;
                context.flush();
                context.executor().execute(reset);
            } else {
                super.flush(context);
            }
        }
    }

    private void exercise(String scenario, String mode, boolean writes) throws Exception {
        var stage = new RuntimeConfig.Stage(type(), Map.of());
        var config = new RuntimeConfig("127.0.0.1", 0, 64, 1, 65536, 30, null, List.of(stage),
                32, 0, 0, 0, writes && mode.equals("C") ? 10 : 0);
        var requests = new String[WARMUP + SAMPLES];
        var echoes = new byte[requests.length][];
        for (int i = 0; i < requests.length; i++) {
            requests[i] = codec.encode(new Frame.Text("request " + i));
            echoes[i] = requests[i].getBytes(StandardCharsets.UTF_8);
        }
        try (var server = new OminiCatServer(config, new PluginRegistry().register(this)).start()) {
            try (var peer = new RawWebSocketClient(server.port())) {
                if (peer.status != 101) throw new IllegalStateException("upgrade failed");
                install(server, mode, writes);
                peer.socket.setReceiveBufferSize(65536);
                peer.socket.setSoTimeout(10_000);
                var input = new BufferedInputStream(peer.socket.getInputStream(), 65536);
                TransportTrial.run(scenario, expected.length + 1, WARMUP, SAMPLES, i -> {
                    peer.text(requests[i]);
                    check(input, echoes[i]);
                    // The legacy audio case timed the echo. PCM cases also require the
                    // first positioned audio frame to match in full before stopping.
                    int next = 0;
                    if (timeFirstPcm) check(input, expected[next++]);
                    long first = System.nanoTime();
                    while (next < expected.length) check(input, expected[next++]);
                    return first;
                });
                String end = "{\"type\":\"end\"}";
                peer.text(end);
                check(input, end.getBytes(StandardCharsets.UTF_8));
                if (input.read() != 0x88) throw new IOException("missing final close");
                int length = input.read();
                if (length < 2 || length > 125 || input.read() != 3 || input.read() != 232) {
                    throw new IOException("expected close code 1000");
                }
                input.skipNBytes(length - 2L);
            }
            TransportTrial.awaitRelease(server);
        }
    }

    // Read through one buffered stream so client syscalls do not dominate large replies.
    private void check(InputStream input, byte[] expected) throws IOException {
        if (input.read() != 0x81) throw new IOException("expected final, uncompressed text frame");
        int length = input.read();
        if (length == 126) length = input.read() * 256 + input.read();
        if (length != expected.length || input.readNBytes(buffer, 0, length) != length
                || !Arrays.equals(expected, 0, length, buffer, 0, length)) throw new IOException("wrong reply");
    }
}
