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
        var previous = awaitingFlush;
        awaitingFlush = promise.unvoid();
        context.write(message, awaitingFlush);
        // The endpoint uses writeAndFlush. If multiple messages are ever
        // queued before a flush, start the earlier clock without extending it.
        if (previous != null) watch(context, previous);
    }

    @Override public void flush(ChannelHandlerContext context) {
        var pending = awaitingFlush;
        awaitingFlush = null;
        context.flush();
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
