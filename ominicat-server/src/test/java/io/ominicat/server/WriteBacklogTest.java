package io.ominicat.server;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOption;
import io.netty.channel.group.ChannelGroup;
import io.ominicat.core.Frame;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(20)
class WriteBacklogTest {
    private static final String BLOCK = "x".repeat(1024 * 1024);
    private static final String END = "{\"type\":\"end\"}";

    @Test void aNonReadingSocketNeedsOneAlarmPerFlushAndRetiresAllWhenReadingResumes() throws Exception {
        var large = new CountDownLatch(1);
        var submitted = new CountDownLatch(1);
        var stage = new RuntimeConfig.Stage("adversarial-test", Map.of());
        var config = new RuntimeConfig("127.0.0.1", 0, 8, 1, 2 * BLOCK.length(), 30, null,
                List.of(stage), 32, 0, 0, 0, 15);
        try (var server = ServerAdversarialTest.server(config, () -> (frame, next) -> {
            if (frame instanceof Frame.Text text) {
                if (text.text().equals("fill")) {
                    next.accept(new Frame.Text(BLOCK));
                    large.countDown();
                } else {
                    for (int i = 0; i < 256; i++) next.accept(new Frame.Text("part " + i));
                    submitted.countDown();
                }
            } else next.accept(frame);
        }).start(); var peer = new RawWebSocketClient(server.port())) {
            assertEquals(101, peer.status);
            var channel = connection(server);
            assertTrue(channel.config().setOption(ChannelOption.SO_SNDBUF, 4096));
            peer.socket.setSoTimeout(10_000);
            int idle = alarms(channel);
            peer.text(text("fill"));
            assertTrue(large.await(3, SECONDS));
            assertEquals(idle + 1, alarms(channel));
            long initial = server.resources().pendingOutputBytes();
            assertTrue(initial >= BLOCK.length());

            // Queue the whole small burst while the owning loop handles the input.
            var ready = new CompletableFuture<Void>();
            channel.eventLoop().submit(() -> channel.pipeline().addBefore("websocket-session", "hold",
                    new ChannelInboundHandlerAdapter() {
                        @Override public void channelRead(ChannelHandlerContext context, Object message) throws Exception {
                            context.fireChannelRead(message);
                            if (submitted.await(3, SECONDS)) ready.complete(null);
                            else ready.completeExceptionally(new AssertionError("burst did not finish"));
                        }
                    })).get(3, SECONDS);
            peer.text(text("burst"));
            ready.get(5, SECONDS);
            // Each of eight tasks flushes 1, 8, 8, 8 and 7 messages. The
            // independent blocked write keeps every later promise pending.
            assertEquals(idle + 1 + 8 * 5, alarms(channel));
            assertTrue(server.resources().pendingOutputBytes() > initial);

            peer.socket.setReceiveBufferSize(65536);
            assertEquals(text(BLOCK), peer.read().text());
            for (int i = 0; i < 256; i++) assertEquals(text("part " + i), peer.read().text());
            assertEquals(idle, alarms(channel));
            assertEquals(0, server.resources().pendingOutputBytes());
            peer.text(END);
            assertEquals(END, peer.read().text());
            assertEquals(1000, peer.read().closeCode());
            TimeoutMetrics.assertTotals(server, 0);
        }
    }

    private static Channel connection(OminiCatServer server) throws Exception {
        var field = OminiCatServer.class.getDeclaredField("connections");
        field.setAccessible(true);
        var channels = (ChannelGroup) field.get(server);
        assertEquals(1, channels.size());
        return channels.iterator().next();
    }

    private static int alarms(Channel channel) throws Exception {
        return channel.eventLoop().submit(() -> (int) NettyQueueProbe.scheduled(channel.eventLoop()))
                .get(3, SECONDS);
    }

    private static String text(String value) { return "{\"type\":\"text\",\"text\":\"" + value + "\"}"; }
}
