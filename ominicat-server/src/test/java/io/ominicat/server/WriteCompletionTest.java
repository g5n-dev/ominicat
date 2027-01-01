package io.ominicat.server;

import static io.ominicat.server.WebSocketWrites.OutputKind.*;
import static org.junit.jupiter.api.Assertions.*;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import java.io.IOException;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class WriteCompletionTest {
    @Test void eachCompletionRetiresOnlyItsOwnReservationEvenAcrossReconnect() {
        var capacity = new ServerCapacity(1, 1, 16);
        var session = capacity.tryUpgrade();
        assertNotNull(session);
        // The payload size identifies a reservation independently of completion order.
        var completions = new HashMap<Integer, ChannelPromise>();
        var failures = new AtomicInteger();
        var channel = new EmbeddedChannel(new ChannelOutboundHandlerAdapter() {
            @Override public void write(ChannelHandlerContext ctx, Object frame, ChannelPromise promise) {
                var text = (TextWebSocketFrame) frame;
                completions.put(text.content().readableBytes(), promise);
                if (text.content().readableBytes() == 2) promise.setSuccess();
                text.release();
            }
        });
        try {
            var writes = new WebSocketWrites(channel, session, null, failures::incrementAndGet);
            for (int size = 1; size <= 4; size++) {
                assertTrue(session.reserveOutput(size));
                var frame = new TextWebSocketFrame("x".repeat(size));
                writes.submit(frame, size, null, size == 4 ? INTERRUPT_ACK : PIPELINE);
            }
            channel.runPendingTasks();
            assertEquals(4, completions.size());
            assertEquals(8, capacity.snapshot().pendingOutputBytes());
            completions.get(3).setFailure(new IOException("broken write"));
            assertFalse(completions.get(3).trySuccess());
            assertEquals(1, failures.get());
            assertEquals(5, capacity.snapshot().pendingOutputBytes());
            session.socketClosed();
            var replacement = capacity.tryUpgrade();
            assertNotNull(replacement);
            assertTrue(replacement.reserveOutput(16));
            completions.get(4).setSuccess();
            assertEquals(17, capacity.snapshot().pendingOutputBytes());
            assertTrue(completions.get(1).cancel(false));
            assertFalse(completions.get(1).tryFailure(new IOException("late")));
            assertEquals(2, failures.get());
            assertEquals(16, capacity.snapshot().pendingOutputBytes());
            assertFalse(replacement.reserveOutput(1));
            replacement.releaseOutput(16);
            replacement.socketClosed();
            assertEquals(new OminiCatServer.Resources(0, 0, 0, 0, 0), capacity.snapshot());
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}
