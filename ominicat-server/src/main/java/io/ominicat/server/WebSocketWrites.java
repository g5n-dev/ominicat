package io.ominicat.server;

import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.DefaultChannelPromise;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import java.util.concurrent.RejectedExecutionException;

/** Hand off reserved frames to the channel thread. Submissions are ordered by the session output lock. */
final class WebSocketWrites {
    enum OutputKind { CONTROL, PIPELINE, INTERRUPT_ACK }

    private static final int MAX_FRAMES = 256;
    private static final int GROUP_SIZE = 32;
    private static final int MAX_BYTES = 16 * 1024;
    static final int FLUSH_INTERVAL = 8;

    private final Channel channel;
    private final ServerCapacity.Session admission;
    private final ActivitySession activity;
    private final Runnable failed;
    private Delivery latestGroup, last;
    private int reserved;
    private int size;

    WebSocketWrites(Channel channel, ServerCapacity.Session admission, ActivitySession activity, Runnable failed) {
        this.channel = channel;
        this.admission = admission;
        this.activity = activity;
        this.failed = failed;
    }

    void submit(WebSocketFrame frame, int bytes, ActivityJournal.Description description, OutputKind kind) {
        var delivery = new Delivery(frame, bytes, description);
        try {
            if (kind == OutputKind.PIPELINE && offer(delivery)) return;
            if (kind == OutputKind.INTERRUPT_ACK) {
                // Never let a replacement join an earlier group. Enqueue the
                // acknowledgment after every worker task already submitted.
                seal();
                channel.eventLoop().execute(delivery::acknowledge);
                return;
            }
        } catch (RejectedExecutionException stopping) {
            delivery.discard("write_failed");
            channel.close();
            return;
        }
        delivery.write(true);
    }

    private synchronized boolean offer(Delivery delivery) {
        // Bound the entire handoff, including all tasks already enqueued.
        // Use the normal Netty queue and watermarks after reaching either cap.
        if (size == MAX_FRAMES) return false;
        if (delivery.bytes > MAX_BYTES - reserved) {
            // A large frame follows the group through the normal Netty path.
            // Later small frames must not join the group ahead of it.
            seal();
            return false;
        }
        if (size % GROUP_SIZE == 0) {
            channel.eventLoop().execute(delivery);
            latestGroup = delivery;
        } else last.next = delivery;
        last = delivery;
        reserved += delivery.bytes;
        size++;
        return true;
    }

    private synchronized void seal() {
        if (latestGroup != null) size = MAX_FRAMES;
    }

    private void drain(Delivery delivery) {
        synchronized (this) {
            // The task queue is FIFO. Earlier groups are sealed and count
            // against both limits until the last submitted group detaches.
            if (latestGroup == delivery) {
                latestGroup = last = null;
                size = 0;
                reserved = 0;
            }
        }
        // No callback while holding the handoff monitor. Flush the leading
        // frame immediately, then every eight frames and the tail. Never wait
        // for another submission to flush a partial group.
        int remaining = 1;
        while (delivery != null) {
            Delivery next = delivery.next;
            delivery.next = null;
            boolean flush = --remaining == 0 || next == null;
            delivery.write(flush);
            if (flush) remaining = FLUSH_INTERVAL;
            delivery = next;
        }
    }

    /**
     * A delivery is its own Netty write promise. Register the release before
     * submitting so even a synchronous completion retires exactly this frame.
     */
    private final class Delivery extends DefaultChannelPromise implements ChannelFutureListener, Runnable {
        private WebSocketFrame frame;
        private final int bytes;
        private final ActivityJournal.Description description;
        private Delivery next;

        Delivery(WebSocketFrame frame, int bytes, ActivityJournal.Description description) {
            super(WebSocketWrites.this.channel);
            this.frame = frame;
            this.bytes = bytes;
            this.description = description;
        }

        @Override public void run() { drain(this); }

        void acknowledge() {
            if (channel.isActive()) write(true);
            else discard("closed");
        }

        void write(boolean flush) {
            var message = frame;
            frame = null;
            addListener(this);
            if (flush) channel.writeAndFlush(message, this);
            else channel.write(message, this);
        }

        void discard(String reason) {
            frame.release();
            frame = null;
            admission.releaseOutput(bytes);
            if (description != null) activity.transport("transport_output_failed", description, reason);
        }

        @Override public void operationComplete(ChannelFuture result) {
            admission.releaseOutput(bytes);
            if (result.isSuccess()) {
                if (description != null) activity.transport("transport_output_written", description, "netty_write");
            } else {
                if (description != null) activity.transport("transport_output_failed", description, "write_failed");
                failed.run();
            }
        }
    }
}
