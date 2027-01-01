package io.ominicat.server;

import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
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
            if (earlier == null) earlier = new ChannelPromise[WebSocketWrites.FLUSH_INTERVAL];
            if (count < earlier.length - 1) earlier[count++] = awaitingFlush;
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
        if (size == 0) {
            if (pending != null) watch(context, pending);
            return;
        }
        // Keep only unfinished writes from this flush. The final slot in
        // the array belongs to the frame that requested the flush.
        group[size++] = pending;
        int live = 0;
        for (int i = 0; i < size; i++) {
            var child = group[i];
            group[i] = null;
            if (!child.isDone()) group[live++] = child;
        }
        if (live > 1) {
            new FlushAlarm(group, live).start(context);
            return;
        }
        if (live == 1) {
            var child = group[0];
            group[0] = null;
            watch(context, child);
        }
        if (earlier == null) earlier = group;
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

    /** One alarm for a flush with several outstanding writes. */
    private final class FlushAlarm implements Runnable, ChannelFutureListener {
        private final ChannelPromise[] group;
        private ScheduledFuture<?> timer;
        private int remaining;

        FlushAlarm(ChannelPromise[] group, int size) {
            this.group = group;
            remaining = size;
        }

        void start(ChannelHandlerContext context) {
            try {
                timer = context.executor().schedule(this, seconds, TimeUnit.SECONDS);
                // Listeners can run immediately and decrement remaining.
                int size = remaining;
                for (int i = 0; i < size; i++) group[i].addListener(this);
            } catch (RejectedExecutionException stopping) {
                context.close();
            }
        }

        @Override public void run() {
            // A promise may have finished before its listener was dispatched.
            for (var write : group) {
                if (write != null && !write.isDone()) {
                    expire.run();
                    return;
                }
            }
        }

        @Override public void operationComplete(ChannelFuture result) {
            for (int i = 0; i < group.length; i++) {
                if (group[i] == result) {
                    group[i] = null;
                    break;
                }
            }
            // A busy loop can observe a late completion before the alarm runs.
            // Only the first such observer should request a close.
            remaining--;
            if (timer.getDelay(TimeUnit.NANOSECONDS) <= 0) {
                if (timer.cancel(false)) expire.run();
            } else if (remaining == 0) timer.cancel(false);
        }
    }
}
