package io.ominicat.server;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelPromise;
import io.netty.channel.EventLoop;
import io.netty.channel.group.ChannelGroup;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(20)
class BurstOrderTest {
    private static final String RESET = "{\"type\":\"interrupt\"}";
    private static final String END = "{\"type\":\"end\"}";
    private static final OminiCatServer.Resources EMPTY = new OminiCatServer.Resources(0, 0, 0, 0, 0);

    @ParameterizedTest @ValueSource(ints = {5, 7, 96, 264})
    void orderedAckSeparatesTwoBurstsBeforeTheLoopCanWrite(int count) throws Exception {
        exercise(count, false);
    }

    @ParameterizedTest @ValueSource(ints = {5, 7, 96, 264})
    void socketLossBeforeTheFirstWriteReleasesEveryReservation(int count) throws Exception {
        exercise(count, true);
    }

    private static void exercise(int count, boolean disconnect) throws Exception {
        var stage = new RuntimeConfig.Stage("adversarial-test", Map.of());
        var config = new RuntimeConfig("127.0.0.1", 0, 16, 1, 65536, 30, null, List.of(stage), 32, 5, 0, 5, 5);
        var old = new CountDownLatch(1);
        var fresh = new CountDownLatch(1);
        var end = new CountDownLatch(1);
        var flushed = new CopyOnWriteArrayList<Integer>();
        var markers = new CopyOnWriteArrayList<Integer>();
        var loop = new CompletableFuture<EventLoop>();
        var expected = new ArrayList<String>();
        for (int i = 0; i < count; i++) expected.add(text(value("old", i, count)));
        expected.add(RESET);
        for (int i = 0; i < count; i++) expected.add(text(value("新", i, count)));
        expected.add(END);
        try (var server = ServerAdversarialTest.server(config, () -> (frame, next) -> {
            if (frame instanceof Frame.Text input) {
                for (int i = 0; i < count; i++) {
                    next.accept(new Frame.Text(value(input.text(), i, count)));
                    if (count == 264 && input.text().equals("old") && (i + 1) % 32 == 0) {
                        // A queued task must keep its place between successive groups.
                        loop.join().execute(() -> markers.add(flushed.stream().mapToInt(Integer::intValue).sum()));
                    }
                }
                (input.text().equals("old") ? old : fresh).countDown();
            } else {
                next.accept(frame);
                end.countDown();
            }
        }).start()) {
            var pending = new CompletableFuture<Long>();
            try (var client = new RawWebSocketClient(server.port())) {
                assertEquals(101, client.status);
                // The raw peer defaults to a 1 KiB window for deliberate stalls.
                // The ordering case must drain both large replies promptly.
                if (!disconnect) client.socket.setReceiveBufferSize(65536);
                Channel connection = channel(server);
                loop.complete(connection.eventLoop());
                connection.eventLoop().submit(() -> connection.pipeline().addBefore("websocket-session", "gate",
                        new ChannelDuplexHandler() {
                            private final ArrayDeque<TextWebSocketFrame> inputs = new ArrayDeque<>();

                            private int writes;

                            @Override public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
                                if (message instanceof TextWebSocketFrame) writes++;
                                ctx.write(message, promise);
                            }

                            @Override public void flush(ChannelHandlerContext ctx) {
                                if (writes > 0) flushed.add(writes);
                                writes = 0;
                                ctx.flush();
                            }

                            @Override public void channelRead(ChannelHandlerContext ctx, Object message) {
                                if (!(message instanceof TextWebSocketFrame input)) {
                                    ctx.fireChannelRead(message);
                                    return;
                                }
                                // Deliver four real inbound messages in a single event-loop turn.
                                // All output must be reserved before any queued writes can run.
                                inputs.addLast(input);
                                if (inputs.size() != 4) return;
                                try {
                                    ctx.fireChannelRead(inputs.removeFirst());
                                    assertTrue(old.await(2, SECONDS));
                                    ctx.fireChannelRead(inputs.removeFirst());
                                    ctx.fireChannelRead(inputs.removeFirst());
                                    assertTrue(fresh.await(2, SECONDS));
                                    ctx.fireChannelRead(inputs.removeFirst());
                                    assertTrue(end.await(2, SECONDS));
                                    pending.complete(server.resources().pendingOutputBytes());
                                    if (disconnect) ctx.close();
                                } catch (Throwable failure) {
                                    pending.completeExceptionally(failure);
                                    ctx.close();
                                }
                            }

                            @Override public void handlerRemoved(ChannelHandlerContext ctx) {
                                while (!inputs.isEmpty()) inputs.removeFirst().release();
                            }
                        })).get(3, SECONDS);
                client.text(text("old"));
                client.text(RESET);
                client.text(text("新"));
                client.text(END);
                long bytes = expected.stream().mapToLong(s -> s.getBytes(StandardCharsets.UTF_8).length).sum();
                assertEquals(bytes, pending.get(7, SECONDS));
                if (!disconnect) {
                    for (String item : expected) assertEquals(item, client.read().text());
                    assertEquals(1000, client.read().closeCode());
                    // Leading frame, bounded groups, then the incomplete tail.
                    var prefix = switch (count) {
                        case 5 -> List.of(1, 4);
                        case 7 -> List.of(1, 2, 1);
                        case 96, 264 -> List.of(1, 8, 8, 8, 7, 1);
                        default -> throw new AssertionError(count);
                    };
                    assertEquals(prefix, flushed.subList(0, prefix.size()));
                    assertEquals(expected.size(), flushed.stream().mapToInt(Integer::intValue).sum());
                    if (count == 264) {
                        assertEquals(List.of(32, 64, 96, 128, 160, 192, 224, 256), markers);
                        for (int n = 0; n < 40; n += 5) {
                            assertEquals(List.of(1, 8, 8, 8, 7), flushed.subList(n, n + 5));
                        }
                        // After eight groups the final eight take the usual Netty path.
                        assertEquals(Collections.nCopies(8, 1), flushed.subList(40, 48));
                    }
                }
            }
            long until = System.nanoTime() + SECONDS.toNanos(3);
            while (!EMPTY.equals(server.resources()) && System.nanoTime() - until < 0) Thread.sleep(2);
            assertEquals(EMPTY, server.resources());
            try (var again = new RawWebSocketClient(server.port())) {
                assertEquals(101, again.status);
                again.text(END);
                assertEquals(END, again.read().text());
                assertEquals(1000, again.read().closeCode());
            }
        }
    }

    // Seven replies include a direct write larger than the handoff byte cap.
    // Subsequent small frames must stay behind that write.
    private static String value(String label, int index, int count) {
        return label + "-" + index + (count == 7 && index == 3 ? "x".repeat(17 * 1024) : "");
    }

    private static String text(String value) {
        return "{\"type\":\"text\",\"text\":\"" + value + "\"}";
    }

    private static Channel channel(OminiCatServer server) throws ReflectiveOperationException {
        var field = OminiCatServer.class.getDeclaredField("connections");
        field.setAccessible(true);
        var group = (ChannelGroup) field.get(server);
        assertEquals(1, group.size());
        return group.iterator().next();
    }
}
