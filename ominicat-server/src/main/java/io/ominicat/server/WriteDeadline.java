package io.ominicat.server;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/** Event-loop confined. Only writes still pending after a flush need a timer. */
final class WriteDeadline extends ChannelOutboundHandlerAdapter {
    private final int seconds;
    private final Runnable expire;
    private ChannelPromise awaitingFlush;
    private ChannelPromise[] earlier;
    private int count;

    WriteDeadline(int seconds, Runnable expire) {
        this.seconds = seconds;
        this.expire = expire;
    }

    @Override public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
        if (message instanceof CloseWebSocketFrame) {
            // A terminal close already has its own forced-disconnect timer.
            context.write(message, promise);
            return;
        }
        var pending = promise.unvoid();
        if (awaitingFlush != null) {
            // The usual single write needs no array. Keep bounded storage for
            // a group. Extra unflushed writes start individual clocks directly.
            if (earlier == null) earlier = new ChannelPromise[WebSocketWrites.FLUSH_INTERVAL - 1];
            if (count < earlier.length) earlier[count++] = awaitingFlush;
            else watch(context, awaitingFlush);
        }
        awaitingFlush = pending;
        context.write(message, pending);
    }

    @Override public void flush(ChannelHandlerContext context) {
        var pending = awaitingFlush;
        awaitingFlush = null;
        // A synchronous completion can start another write. Detach this
        // group before passing the flush to the next handler.
        var group = earlier;
        int size = count;
        if (size > 0) {
            earlier = null;
            count = 0;
        }
        context.flush();
        for (int i = 0; i < size; i++) {
            watch(context, group[i]);
            group[i] = null;
        }
        if (earlier == null) earlier = group;
        if (pending != null) watch(context, pending);
    }

    private void watch(ChannelHandlerContext context, ChannelPromise pending) {
        if (pending.isDone()) return;
        try {
            var timer = context.executor().schedule(() -> {
                if (!pending.isDone()) expire.run();
            }, seconds, TimeUnit.SECONDS);
            pending.addListener(done -> {
                // The event loop can finish a write before dispatching an
                // already-due alarm. Read the same clock before cancellation.
                boolean due = timer.getDelay(TimeUnit.NANOSECONDS) <= 0;
                if (timer.cancel(false) && due) expire.run();
            });
        } catch (RejectedExecutionException stopping) {
            context.close();
        }
    }
}
