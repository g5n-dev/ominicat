package io.ominicat.server;

import io.netty.channel.Channel;
import io.netty.channel.ChannelOption;
import io.netty.channel.group.ChannelGroup;
import io.ominicat.core.Frame;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.PluginRegistry;
import io.ominicat.core.spi.ProcessorFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;

/** Time one short request immediately after a second connection receives the start of a burst. */
public final class SharedLoopRoundTrip implements ProcessorFactory {
    private static final int WARMUP = 768;
    private static final int SAMPLES = 2048;
    private static final int STALL_BYTES = 1024 * 1024;
    private final Frame.Text[] replies;
    private final long spacingNanos;
    private final FrameCodec codec = new FrameCodec();
    private final byte[] expected;
    private final byte[] buffer;

    private SharedLoopRoundTrip(int count, long spacingNanos) throws Exception {
        this.spacingNanos = spacingNanos;
        replies = new Frame.Text[count];
        var output = new ByteArrayOutputStream();
        for (int i = 0; i < count; i++) {
            replies[i] = new Frame.Text("fixture output " + i);
            byte[] bytes = codec.encode(replies[i]).getBytes(StandardCharsets.UTF_8);
            if (bytes.length >= 126) throw new IllegalArgumentException("expected short frames");
            output.write(0x81);
            output.write(bytes.length);
            output.write(bytes);
        }
        expected = output.toByteArray();
        buffer = new byte[expected.length];
    }

    @Override public String type() { return "competing-probe"; }

    @Override public Processor create(Map<String, String> options) {
        return (frame, sink) -> {
            if (frame instanceof Frame.Text text && text.text().equals("stall")) {
                sink.accept(new Frame.Text("s".repeat(STALL_BYTES)));
                return;
            }
            sink.accept(frame);
            if (frame instanceof Frame.Text text && text.text().startsWith("bulk ")) {
                for (var reply : replies) sink.accept(reply);
            }
        };
    }

    public static void main(String[] args) throws Exception {
        boolean spaced = args.length == 2 && args[1].equals("spaced");
        if (!spaced && args.length != 1) throw new IllegalArgumentException("unexpected scenario options");
        int count = switch (args[0]) {
            case "alone", "same-stalled", "other-stalled" -> 0;
            case "same-64", "other-64" -> 64;
            case "same-128", "other-128" -> 128;
            case "same-256", "other-256" -> 256;
            default -> throw new IllegalArgumentException("unknown scenario");
        };
        new SharedLoopRoundTrip(count, spaced ? 1_500_000L : 0).exercise(args[0]);
    }

    private void exercise(String scenario) throws Exception {
        var stage = new RuntimeConfig.Stage(type(), Map.of());
        var config = new RuntimeConfig("127.0.0.1", 0, 64, 8, 2 * STALL_BYTES, 30, null, List.of(stage),
                32, 0, 0, 0, 10);
        try (var server = new OminiCatServer(config, new PluginRegistry().register(this)).start()) {
            try (var bulk = new RawWebSocketClient(server.port());
                 var a = new RawWebSocketClient(server.port());
                 var b = new RawWebSocketClient(server.port());
                 var c = new RawWebSocketClient(server.port());
                 var d = new RawWebSocketClient(server.port())) {
                boolean stalled = scenario.endsWith("-stalled");
                var peers = List.of(bulk, a, b, c, d);
                for (var peer : peers) {
                    if (peer.status != 101) throw new IllegalStateException("upgrade failed");
                    if (!stalled || peer != bulk) peer.socket.setReceiveBufferSize(65536);
                    peer.socket.setSoTimeout(10_000);
                }
                var busy = connection(server, bulk);
                var loop = busy.eventLoop();
                boolean shared = !scenario.startsWith("other-");
                var shortPeer = peers.stream().skip(1)
                        .filter(p -> (connection(server, p).eventLoop() == loop) == shared)
                        .findFirst().orElseThrow(() -> new IllegalStateException("missing event loop placement"));
                if (stalled) {
                    // Make one independent socket stay backpressured throughout the short requests.
                    if (!busy.config().setOption(ChannelOption.SO_SNDBUF, 4096)) throw new IOException("send buffer");
                    bulk.text(codec.encode(new Frame.Text("stall")));
                    long start = System.nanoTime();
                    while (server.resources().pendingOutputBytes() < STALL_BYTES) {
                        if (System.nanoTime() - start > 3_000_000_000L) throw new IOException("missing stalled write");
                        Thread.sleep(1);
                    }
                }
                measure(scenario, bulk, shortPeer);
                if (stalled) {
                    if (server.resources().pendingOutputBytes() < STALL_BYTES) throw new IOException("no backpressure");
                    bulk.socket.setReceiveBufferSize(65536);
                    var reply = bulk.read();
                    if (reply.opcode() != 1 || !codec.encode(new Frame.Text("s".repeat(STALL_BYTES))).equals(reply.text())) {
                        throw new IOException("wrong stalled reply");
                    }
                }
                for (var peer : peers) {
                    echo(peer, "{\"type\":\"end\"}");
                    var close = peer.read();
                    if (close.opcode() != 8 || close.closeCode() != 1000) throw new IOException("bad close");
                }
            }
            TransportTrial.awaitRelease(server);
        }
    }

    private void measure(String scenario, RawWebSocketClient bulk, RawWebSocketClient shortPeer) throws Exception {
        var requests = new String[WARMUP + SAMPLES];
        var shortRequests = new String[requests.length];
        for (int i = 0; i < requests.length; i++) {
            requests[i] = codec.encode(new Frame.Text("bulk " + i));
            shortRequests[i] = codec.encode(new Frame.Text("short " + i));
        }
        var input = bulk.socket.getInputStream();
        TransportTrial.run(scenario, replies.length + 1, WARMUP, SAMPLES, new TransportTrial.Exchange() {
            private long lastStart;

            @Override public void prepare(int i) throws IOException, InterruptedException {
                // No catch-up bursts. A slow exchange delays the entire next pair.
                if (spacingNanos != 0) {
                    if (i > 0) {
                        long remaining;
                        while ((remaining = spacingNanos - (System.nanoTime() - lastStart)) > 0) {
                            LockSupport.parkNanos(remaining);
                            if (Thread.interrupted()) throw new InterruptedException();
                        }
                    }
                    lastStart = System.nanoTime();
                }
                if (replies.length > 0) echo(bulk, requests[i]);
            }

            @Override public long run(int i) throws IOException {
                echo(shortPeer, shortRequests[i]);
                long first = System.nanoTime();
                if (replies.length > 0 && (input.readNBytes(buffer, 0, buffer.length) != buffer.length
                        || !Arrays.equals(expected, buffer))) throw new IOException("wrong bulk reply");
                return first;
            }
        });
    }

    // No read-ahead on the busy connection. The server might already have sent some or all later frames.
    private static void echo(RawWebSocketClient peer, String request) throws IOException {
        peer.text(request);
        var message = peer.read();
        if (message.opcode() != 1 || !request.equals(message.text())) throw new IOException("wrong echo");
    }

    private static Channel connection(OminiCatServer server, RawWebSocketClient peer) {
        try {
            var field = OminiCatServer.class.getDeclaredField("connections");
            field.setAccessible(true);
            for (var ch : (ChannelGroup) field.get(server)) {
                if (((InetSocketAddress) ch.remoteAddress()).getPort() == peer.socket.getLocalPort()) {
                    return ch;
                }
            }
            throw new IllegalStateException("missing channel");
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
