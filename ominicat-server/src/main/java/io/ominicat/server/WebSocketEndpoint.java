package io.ominicat.server;

import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PingWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PongWebSocketFrame;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrameAggregator;
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshaker;
import io.netty.handler.timeout.ReadTimeoutException;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameEnvelope;
import io.ominicat.core.PipelineSession;
import io.ominicat.core.SessionOptions;
import java.io.IOException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** WebSocket upgrade and per-channel lifecycle. No listener, HTTP routes or bearer credentials. */
final class WebSocketEndpoint {
    private static final int CLOSE_TIMEOUT_SECONDS = 2;

    private final RuntimeConfig config;
    private final PipelineAssembly pipelines;
    private final ServerMetrics metrics;
    private final FrameCodec codec = BundledFrames.codec();

    WebSocketEndpoint(RuntimeConfig config, PipelineAssembly pipelines, ServerMetrics metrics) {
        this.config = config;
        this.pipelines = pipelines;
        this.metrics = metrics;
    }

    /** From here, channel inactivity and worker settlement own the admission slot. */
    void upgrade(ChannelHandlerContext context, FullHttpRequest request, WebSocketServerHandshaker handshaker,
                 ServerCapacity.Session admission, ActivitySession activity) {
        WsHandler socket = new WsHandler(admission, activity);
        context.pipeline().addLast("websocket-aggregate", new WebSocketFrameAggregator(config.maxFrameBytes()));
        context.pipeline().addLast("websocket-session", socket);
        handshaker.handshake(context.channel(), request).addListener(future -> {
            if (!future.isSuccess()) { context.close(); return; }
            context.pipeline().remove(context.handler());
            metrics.opened();
            socket.open(context.channel());
        });
    }

    private enum OutputKind { CONTROL, PIPELINE, INTERRUPT_ACK }

    private final class WsHandler extends SimpleChannelInboundHandler<WebSocketFrame> {
        private final ActivitySession activity;
        private final ServerCapacity.Session admission;
        private final AtomicBoolean terminating = new AtomicBoolean();
        private final Object outputLock = new Object();
        private volatile PipelineSession pipeline;
        private volatile Channel channel;
        private volatile ScheduledFuture<?> closeDeadline;
        // The output lock orders each interrupt, its acknowledgment and reset completion.
        private PendingReset pendingReset;
        private volatile SessionDeadline startup;
        // The event loop arms it. The worker also checks elapsed time before
        // submitting output and when cleanup finishes, even on a busy loop.
        private volatile SessionDeadline drainDeadline;
        private volatile boolean initialized;
        private volatile boolean endAccepted;
        private volatile boolean cancellationRequested;

        private WsHandler(ServerCapacity.Session admission, ActivitySession activity) {
            this.admission = admission;
            this.activity = activity;
        }

        private void open(Channel connection) {
            channel = connection;
            if (terminating.get() || !connection.isActive() || !admission.startWorker()) return;
            try {
                if (config.writeTimeoutSeconds() > 0) {
                    connection.pipeline().addBefore("websocket-session", "write-timeout",
                            new WriteDeadline(config.writeTimeoutSeconds(), () -> expire(ServerMetrics.Timeout.WRITE)));
                }
                if (config.initializationTimeoutSeconds() > 0) {
                    startup = new SessionDeadline(connection.eventLoop(), config.initializationTimeoutSeconds(),
                            this::checkWorkerDeadlines);
                }
                pipeline = PipelineSession.openOnWorker(() -> {
                    var chain = pipelines.create(activity, this::stopConstruction, startup);
                    startup = null;
                    initialized = true;
                    return chain;
                }, new SessionOptions(config.queueCapacity()), this::sendOutput);
            } catch (Throwable failure) {
                settled(failure);
                return;
            }
            pipeline.completion().whenComplete((ignored, failure) -> settled(failure));
        }

        // An interrupt or accepted end can acquire an earlier deadline while
        // a factory is running. Check before the next stage and before dispatch.
        private boolean stopConstruction() {
            if (terminating.get()) return true;
            if (config.resetTimeoutSeconds() > 0 || pastDrainDeadline()) checkWorkerDeadlines();
            return terminating.get();
        }

        private void cancelStartup() {
            var deadline = startup;
            if (deadline != null) {
                deadline.cancel();
                startup = null;
            }
        }

        private void settled(Throwable failure) {
            // Failure can bypass startup.complete() or the reset observer. Check
            // outstanding clocks before retiring them, even with a busy event loop.
            admission.workerSettled();
            if (failure != null || pastDrainDeadline()) checkWorkerDeadlines();
            cancelStartup();
            if (activity != null) {
                String outcome;
                if (!initialized && !cancellationRequested) outcome = "initialization_failed";
                else if (failure != null && !(cancellationRequested && cancellationOnly(failure))) outcome = "failed";
                else outcome = endAccepted && !cancellationRequested ? "drained" : "closed_or_cancelled";
                activity.record("session_settled", outcome);
            }
            if (terminating.get()) return;
            if (failure != null) failPipeline(initialized ? "Processor failed" : "Pipeline initialization failed");
            else terminate(1000, "Pipeline complete");
        }

        @Override protected void channelRead0(ChannelHandlerContext context, WebSocketFrame incoming) {
            if (incoming instanceof CloseWebSocketFrame close) {
                beginClose(close.retain());
            } else if (incoming instanceof PingWebSocketFrame ping) {
                sendFrame(new PongWebSocketFrame(ping.content().retain()), ping.content().readableBytes(), null, OutputKind.CONTROL);
            } else if (incoming instanceof PongWebSocketFrame) {
                // ReadTimeoutHandler already records this activity.
            } else if (incoming instanceof TextWebSocketFrame text) {
                if (pipeline == null || terminating.get()) return;
                try {
                    Frame frame = InboundFrames.decode(codec, text);
                    metrics.received();
                    Frame payload = frame instanceof FrameEnvelope envelope ? envelope.frame() : frame;
                    if (payload instanceof Frame.Control control && control.signal() == Frame.Signal.INTERRUPT) {
                        interrupt(frame);
                    } else if (payload instanceof Frame.Control control && control.signal() == Frame.Signal.END) {
                        if (submit(frame)) finishInput();
                        else {
                            metrics.rejected();
                            send(codec.error("overloaded", "Session input queue is full or closed; retry end after draining"));
                        }
                    } else if (!submit(frame)) {
                        metrics.rejected();
                        send(codec.error("overloaded", "Session input queue is full or closed"));
                    }
                } catch (IllegalArgumentException | IOException invalid) {
                    metrics.rejected();
                    send(codec.error("invalid_frame", "Invalid frame fields or encoding"));
                }
            } else {
                terminate(1003, "JSON text frames required");
            }
        }

        private void finishInput() {
            endAccepted = true;
            int seconds = config.drainTimeoutSeconds();
            if (seconds > 0 && !admission.settled() && !terminating.get()) {
                try {
                    drainDeadline = new SessionDeadline(channel.eventLoop(), seconds, () -> {
                        if (!admission.settled()) checkWorkerDeadlines();
                    });
                } catch (RejectedExecutionException stopping) { channel.close(); }
            }
            // Publish the deadline before the worker can complete a graceful drain.
            pipeline.finish();
        }

        private boolean pastDrainDeadline() {
            var deadline = drainDeadline;
            return deadline != null && deadline.expired();
        }

        // An accepted end can overlap construction and a pending interrupt. The
        // earliest outstanding operation wins even if several alarms are overdue.
        private void checkWorkerDeadlines() {
            synchronized (outputLock) {
                if (terminating.get()) return;
                var init = startup;
                var reset = pendingReset == null ? null : pendingReset.deadline;
                var first = SessionDeadline.firstExpired(init, reset, drainDeadline);
                if (first == null) return;
                if (first == init) expire(ServerMetrics.Timeout.INITIALIZATION);
                else if (first == reset) expire(ServerMetrics.Timeout.RESET);
                else expire(ServerMetrics.Timeout.DRAIN);
            }
        }

        private void expire(ServerMetrics.Timeout phase) {
            CloseWebSocketFrame close = switch (phase) {
                case INITIALIZATION -> new CloseWebSocketFrame(1011, "Pipeline initialization timed out");
                case IDLE -> new CloseWebSocketFrame(1009, "Idle connection");
                case RESET -> new CloseWebSocketFrame(1011, "Pipeline reset timed out");
                case WRITE -> new CloseWebSocketFrame(1011, "WebSocket write timed out");
                case DRAIN -> new CloseWebSocketFrame(1011, "Pipeline drain timed out");
            };
            if (beginClose(close)) metrics.timedOut(phase);
        }

        private void cancelDrainDeadline() {
            if (drainDeadline != null) {
                drainDeadline.cancel();
                drainDeadline = null;
            }
        }

        private boolean submit(Frame frame) {
            boolean accepted = pipeline.trySubmit(frame);
            if (activity != null) activity.record(accepted ? "ingress_accepted" : "ingress_rejected", frame,
                    accepted ? "accepted" : "rejected");
            return accepted;
        }

        private void interrupt(Frame frame) throws IOException {
            synchronized (outputLock) {
                if (endAccepted || (config.resetTimeoutSeconds() == 0 && config.drainTimeoutSeconds() == 0)) {
                    pipeline.interrupt();
                } else if (config.resetTimeoutSeconds() == 0) {
                    // An end accepted during this reset can still time out.
                    pipeline.interruptWithResetObserver(this::stopForExpiredDrain);
                } else if (pendingReset != null && pendingReset.deadline.expired()) {
                    checkWorkerDeadlines();
                    return;
                } else {
                    pendingReset = new PendingReset(pendingReset);
                    if (!pipeline.interruptWithResetObserver(pendingReset)) cancelResetDeadline();
                }
                if (activity != null) activity.record("interrupt", frame, "requested");
                sendOutput(frame, OutputKind.INTERRUPT_ACK);
            }
        }

        private boolean stopForExpiredDrain() {
            if (!pastDrainDeadline()) return false;
            checkWorkerDeadlines();
            return true;
        }

        private void cancelResetDeadline() {
            if (pendingReset == null) return;
            pendingReset.deadline.cancel();
            pendingReset = null;
        }

        // Repeated interrupts replace the completion token but keep the original clock.
        private final class PendingReset implements Runnable {
            private final SessionDeadline deadline;

            PendingReset(PendingReset previous) {
                deadline = previous == null
                        ? new SessionDeadline(channel.eventLoop(), config.resetTimeoutSeconds(), WsHandler.this::checkWorkerDeadlines)
                        : previous.deadline;
            }

            @Override public void run() {
                synchronized (outputLock) {
                    if (terminating.get()) {
                        // Close can win on the loop just before it reaches the worker.
                        // Fence replacement input before returning from this observer.
                        pipeline.close();
                        return;
                    }
                    if (pendingReset != this || stopForExpiredDrain()) return;
                    // The worker must not start replacement work after expiry,
                    // even when the event loop has yet to run its timer.
                    deadline.complete();
                    pendingReset = null;
                }
            }
        }

        private void sendOutput(Frame frame) throws IOException {
            sendOutput(frame, OutputKind.PIPELINE);
        }

        private void sendOutput(Frame frame, OutputKind kind) throws IOException {
            ActivityJournal.Description description = activity == null ? null : ActivityJournal.describe(frame);
            if (terminating.get()) {
                recordOutputFailure(description, "closed");
                return;
            }
            send(OutboundFrames.encode(codec, frame, config.maxFrameBytes()), description, kind);
        }

        private void send(String message) {
            if (!terminating.get()) send(OutboundFrames.text(message, config.maxFrameBytes()), null, OutputKind.CONTROL);
        }

        private void send(TextWebSocketFrame message, ActivityJournal.Description description, OutputKind kind) {
            if (message == null) {
                synchronized (outputLock) {
                    if (canSubmitOutput(kind, description)) rejectOutputCapacity(description);
                }
                return;
            }
            sendFrame(message, message.content().readableBytes(), description, kind);
        }

        // Called under outputLock, which also orders WebSocket interrupt commands.
        private boolean canSubmitOutput(OutputKind kind, ActivityJournal.Description description) {
            if (channel == null || terminating.get() || !channel.isActive()) {
                recordOutputFailure(description, "closed");
                return false;
            }
            if (kind == OutputKind.PIPELINE && pastDrainDeadline()) {
                recordOutputFailure(description, "closed");
                checkWorkerDeadlines();
                return false;
            }
            if (kind == OutputKind.PIPELINE && !pipeline.isCurrentOutput()) {
                recordOutputFailure(description, "stale_generation");
                return false;
            }
            return true;
        }

        private void sendFrame(WebSocketFrame frame, int size, ActivityJournal.Description description, OutputKind kind) {
            synchronized (outputLock) {
                if (!canSubmitOutput(kind, description)) {
                    frame.release();
                    return;
                }
                Channel connection = channel;
                if (!connection.isWritable() || !admission.reserveOutput(size)) {
                    frame.release();
                    rejectOutputCapacity(description);
                    return;
                }
                metrics.submitted(size);
                if (description != null) activity.transport("transport_output_queued", description, "queued");
                if (kind == OutputKind.INTERRUPT_ACK) {
                    // Inline event-loop writes could overtake worker writes already
                    // submitted to the loop. Enqueue the ACK in their order.
                    try {
                        connection.eventLoop().execute(() -> {
                            // Closing stops new output submissions. A previously
                            // reserved ACK still precedes the queued close frame.
                            if (!connection.isActive()) {
                                frame.release();
                                admission.releaseOutput(size);
                                recordOutputFailure(description, "closed");
                                return;
                            }
                            writeOutput(connection, frame, size, description);
                        });
                    } catch (RejectedExecutionException stopping) {
                        frame.release();
                        admission.releaseOutput(size);
                        recordOutputFailure(description, "write_failed");
                        connection.close();
                    }
                } else {
                    writeOutput(connection, frame, size, description);
                }
            }
        }

        private void writeOutput(Channel connection, WebSocketFrame frame, int size, ActivityJournal.Description description) {
            connection.writeAndFlush(frame).addListener(future -> {
                admission.releaseOutput(size);
                if (future.isSuccess()) {
                    if (description != null) activity.transport("transport_output_written", description, "netty_write");
                } else {
                    recordOutputFailure(description, "write_failed");
                    terminate(1011, "Output failed");
                }
            });
        }

        private void recordOutputFailure(ActivityJournal.Description description, String reason) {
            if (description != null) activity.transport("transport_output_failed", description, reason);
        }

        private void rejectOutputCapacity(ActivityJournal.Description description) {
            recordOutputFailure(description, "capacity_rejected");
            metrics.rejected();
            terminate(1013, "Output capacity reached");
        }

        private void failPipeline(String reason) { failConnection(1011, reason); }

        private void failConnection(int status, String reason) {
            // Completion and deadlines may race. Only the winning close is counted.
            if (beginClose(new CloseWebSocketFrame(status, reason))) metrics.failed();
        }

        private void terminate(int status, String reason) {
            beginClose(new CloseWebSocketFrame(status, reason));
        }

        private boolean beginClose(CloseWebSocketFrame close) {
            Channel connection = channel;
            if (connection == null || !terminating.compareAndSet(false, true)) {
                close.release();
                return false;
            }
            cancellationRequested = true;
            PipelineSession active = pipeline;
            if (active != null) active.close();
            synchronized (outputLock) {
                cancelResetDeadline();
                // Close follows writes and acknowledgments already submitted to the loop.
                try {
                    connection.eventLoop().execute(() -> {
                        cancelDrainDeadline();
                        connection.writeAndFlush(close).addListener(ChannelFutureListener.CLOSE);
                    });
                } catch (RejectedExecutionException stopping) {
                    close.release();
                    connection.close();
                    return true;
                }
            }
            try {
                ScheduledFuture<?> deadline = connection.eventLoop().schedule(() -> { connection.close(); },
                        CLOSE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                closeDeadline = deadline;
                if (admission.inactive()) deadline.cancel(false);
            } catch (RejectedExecutionException stopping) { connection.close(); }
            return true;
        }

        @Override public void channelInactive(ChannelHandlerContext context) {
            cancellationRequested = true;
            terminating.set(true);
            admission.socketClosed();
            if (config.resetTimeoutSeconds() > 0) {
                synchronized (outputLock) { cancelResetDeadline(); }
            }
            cancelStartup();
            cancelDrainDeadline();
            ScheduledFuture<?> deadline = closeDeadline;
            if (deadline != null) deadline.cancel(false);
            if (pipeline != null) pipeline.close();
        }

        @Override public void exceptionCaught(ChannelHandlerContext context, Throwable cause) {
            if (channel == null) {
                metrics.failed();
                context.close();
            } else if (cause instanceof ReadTimeoutException) {
                expire(ServerMetrics.Timeout.IDLE);
            } else {
                failConnection(1009, "Invalid or oversized input");
            }
        }
    }

    /** A cooperative close is not a processor failure; suppressed cleanup errors still are failures. */
    private static boolean cancellationOnly(Throwable failure) {
        Throwable current = failure;
        int depth = 0;
        while (current instanceof java.util.concurrent.CompletionException
                || current instanceof java.util.concurrent.ExecutionException) {
            if (++depth > 16 || current.getSuppressed().length != 0 || current.getCause() == null || current.getCause() == current) return false;
            current = current.getCause();
        }
        return current instanceof java.util.concurrent.CancellationException
                && current.getSuppressed().length == 0 && current.getCause() == null;
    }
}
