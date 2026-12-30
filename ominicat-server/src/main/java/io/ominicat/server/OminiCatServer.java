package io.ominicat.server;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.channel.group.ChannelGroup;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.QueryStringDecoder;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PingWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PongWebSocketFrame;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrameAggregator;
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshaker;
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshakerFactory;
import io.netty.handler.timeout.ReadTimeoutException;
import io.netty.handler.timeout.ReadTimeoutHandler;
import io.netty.util.concurrent.GlobalEventExecutor;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameEnvelope;
import io.ominicat.core.PipelineSession;
import io.ominicat.core.SessionOptions;
import io.ominicat.core.spi.PluginRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Embedded, configurable WebSocket container. Netty owns socket I/O; each accepted session
 * owns its own microkernel pipeline and worker. Instances are single-use.
 */
public final class OminiCatServer implements AutoCloseable {
    private static final int CLOSE_TIMEOUT_SECONDS = 2;
    private final RuntimeConfig config;
    private final PipelineAssembly pipelines;
    private final byte[] token;
    private final FrameCodec codec = BundledFrames.codec();
    private final RuntimeSnapshot runtimeSnapshot;
    private final ActivityJournal activityJournal = new ActivityJournal();
    private final NioEventLoopGroup acceptors;
    private final NioEventLoopGroup ioWorkers;
    private final ChannelGroup connections = new DefaultChannelGroup(GlobalEventExecutor.INSTANCE, true);
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicInteger activeSessions = new AtomicInteger();
    private final AtomicInteger admittedSessions = new AtomicInteger();
    private final AtomicInteger pipelineWorkers = new AtomicInteger();
    private final AtomicInteger openConnections = new AtomicInteger();
    private final AtomicLong pendingOutputBytes = new AtomicLong();
    private final LongAdder sessionsTotal = new LongAdder();
    private final LongAdder framesIn = new LongAdder();
    private final LongAdder framesOut = new LongAdder();
    private final LongAdder rejected = new LongAdder();
    private final LongAdder failures = new LongAdder();
    private final LongAdder bytesOut = new LongAdder();
    private volatile Channel listener;

    public OminiCatServer(RuntimeConfig config, PluginRegistry plugins) {
        this.config = Objects.requireNonNull(config, "config");
        pipelines = new PipelineAssembly(config.stages(), plugins);
        if (config.tokenEnv() == null) {
            token = null;
        } else {
            String secret = System.getenv(config.tokenEnv());
            if (secret == null || secret.isBlank()) throw new IllegalArgumentException("Required bearer-token environment variable is missing: " + config.tokenEnv());
            token = secret.getBytes(StandardCharsets.UTF_8);
        }
        runtimeSnapshot = new RuntimeSnapshot(config, token != null);
        acceptors = new NioEventLoopGroup(1);
        ioWorkers = new NioEventLoopGroup(Math.min(4, Math.max(1, Runtime.getRuntime().availableProcessors())));
    }

    /** Binds the listener. Throws on invalid configuration or bind failure. */
    public OminiCatServer start() throws InterruptedException {
        if (closed.get() || !started.compareAndSet(false, true)) throw new IllegalStateException("Server is single-use");
        try {
            pipelines.preflight();
            var server = new ServerBootstrap().group(acceptors, ioWorkers).channel(NioServerSocketChannel.class)
                    .option(ChannelOption.SO_BACKLOG, 256)
                    .childOption(ChannelOption.TCP_NODELAY, true)
                    .childOption(ChannelOption.WRITE_BUFFER_WATER_MARK,
                            new WriteBufferWaterMark(2 * config.maxFrameBytes(), 4 * config.maxFrameBytes()))
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override protected void initChannel(SocketChannel channel) {
                            if (closed.get() || !reserve(openConnections, config.maxConnections())) {
                                rejected.increment();
                                channel.close();
                                return;
                            }
                            channel.closeFuture().addListener(ignored -> openConnections.decrementAndGet());
                            connections.add(channel);
                            channel.pipeline().addLast(new InboundTimeout(config.idleTimeoutSeconds()));
                            channel.pipeline().addLast(new HttpServerCodec());
                            channel.pipeline().addLast(new HttpObjectAggregator(16_384));
                            channel.pipeline().addLast(new HttpHandler());
                        }
                    });
            listener = ListenerBinding.bind(server, new InetSocketAddress(config.host(), config.port()));
            return this;
        } catch (InterruptedException failure) {
            close();
            throw failure;
        } catch (RuntimeException failure) {
            close();
            throw failure;
        } catch (Throwable failure) {
            close();
            if (failure instanceof Error error) throw error;
            throw new IllegalStateException("Unable to start OminiCat listener", failure);
        }
    }

    public int port() {
        Channel channel = listener;
        if (channel == null) throw new IllegalStateException("Server has not started");
        return ((InetSocketAddress) channel.localAddress()).getPort();
    }

    /** Best-effort resource gauges; an abandoned noncooperative worker retains its admission slot. */
    public Resources resources() {
        return new Resources(openConnections.get(), activeSessions.get(), admittedSessions.get(),
                pipelineWorkers.get(), pendingOutputBytes.get());
    }

    /** Counts owned resources, including workers whose socket closed before processor cleanup finished. */
    public record Resources(int connections, int activeSessions, int admittedSessions,
                            int pipelineWorkers, long pendingOutputBytes) { }

    private static boolean reserve(AtomicInteger count, int limit) {
        while (true) {
            int current = count.get();
            if (current >= limit) return false;
            if (count.compareAndSet(current, current + 1)) return true;
        }
    }

    /** Waits until the listening channel closes. */
    public void awaitTermination() throws InterruptedException {
        Channel channel = listener;
        if (channel == null) throw new IllegalStateException("Server has not started");
        channel.closeFuture().sync();
    }

    /** Closes sockets, cancels session workers, then releases event loops. Safe to repeat. */
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        Channel channel = listener;
        if (channel != null) channel.close().awaitUninterruptibly();
        connections.close().awaitUninterruptibly();
        acceptors.shutdownGracefully(0, 5, java.util.concurrent.TimeUnit.SECONDS).awaitUninterruptibly();
        ioWorkers.shutdownGracefully(0, 5, java.util.concurrent.TimeUnit.SECONDS).awaitUninterruptibly();
    }

    private boolean authorized(FullHttpRequest request) {
        if (token == null) return true;
        String value = request.headers().get(HttpHeaderNames.AUTHORIZATION);
        if (value != null && value.startsWith("Bearer ")) {
            return MessageDigest.isEqual(token, value.substring(7).getBytes(StandardCharsets.UTF_8));
        }
        String protocols = request.headers().get(HttpHeaderNames.SEC_WEBSOCKET_PROTOCOL);
        if (protocols == null || protocols.length() > 8192) return false;
        for (String protocol : protocols.split(",")) {
            String candidate = protocol.trim();
            if (candidate.startsWith("bearer.")) {
                try { return MessageDigest.isEqual(token, Base64.getUrlDecoder().decode(candidate.substring(7))); }
                catch (IllegalArgumentException ignored) { return false; }
            }
        }
        return false;
    }

    private static boolean sameOrigin(FullHttpRequest request) {
        String origin = request.headers().get(HttpHeaderNames.ORIGIN);
        if (origin == null) return true; // Non-browser clients authenticate with the bearer header.
        try {
            URI parsed = URI.create(origin);
            return ("http".equals(parsed.getScheme()) || "https".equals(parsed.getScheme()))
                    && parsed.getRawUserInfo() == null && parsed.getRawQuery() == null && parsed.getRawFragment() == null
                    && (parsed.getRawPath() == null || parsed.getRawPath().isEmpty())
                    && parsed.getRawAuthority() != null
                    && parsed.getRawAuthority().equalsIgnoreCase(request.headers().get(HttpHeaderNames.HOST));
        } catch (IllegalArgumentException invalid) { return false; }
    }

    private boolean allowedHost(Channel connection, FullHttpRequest request) {
        if (token != null) return true;
        Channel listening = connection.parent() == null ? connection : connection.parent();
        if (!(listening.localAddress() instanceof InetSocketAddress address)
                || address.getAddress() == null || !address.getAddress().isLoopbackAddress()) return true;
        List<String> hosts = request.headers().getAll(HttpHeaderNames.HOST);
        if (hosts.size() != 1) return false;
        String authority = hosts.get(0);
        String host;
        String suffix;
        if (authority.startsWith("[")) {
            int end = authority.indexOf(']');
            if (end < 0 || !authority.substring(1, end).equals("::1")) return false;
            host = "::1";
            suffix = authority.substring(end + 1);
        } else {
            int colon = authority.indexOf(':');
            host = colon < 0 ? authority : authority.substring(0, colon);
            suffix = colon < 0 ? "" : authority.substring(colon);
        }
        if (!suffix.isEmpty() && (!suffix.startsWith(":") || !decimal(suffix.substring(1), 65535, false))) return false;
        if (host.equalsIgnoreCase("localhost") || host.equals("::1")) return true;
        String[] octets = host.split("\\.", -1);
        if (octets.length != 4 || !octets[0].equals("127")) return false;
        for (String octet : octets) if (!decimal(octet, 255, true)) return false;
        return true;
    }

    private static boolean decimal(String value, int maximum, boolean canonical) {
        if (value.isEmpty() || value.length() > 5 || canonical && value.length() > 1 && value.charAt(0) == '0') return false;
        int parsed = 0;
        for (int index = 0; index < value.length(); index++) {
            char digit = value.charAt(index);
            if (digit < '0' || digit > '9') return false;
            parsed = parsed * 10 + digit - '0';
        }
        return parsed <= maximum;
    }

    private String metrics() {
        return "# HELP ominicat_active_sessions Current WebSocket sessions.\n# TYPE ominicat_active_sessions gauge\nominicat_active_sessions " + activeSessions.get()
                + "\n# TYPE ominicat_sessions_total counter\nominicat_sessions_total " + sessionsTotal.sum()
                + "\n# TYPE ominicat_admitted_sessions gauge\nominicat_admitted_sessions " + admittedSessions.get()
                + "\n# TYPE ominicat_connections gauge\nominicat_connections " + openConnections.get()
                + "\n# TYPE ominicat_live_pipeline_workers gauge\nominicat_live_pipeline_workers " + pipelineWorkers.get()
                + "\n# TYPE ominicat_pending_output_bytes gauge\nominicat_pending_output_bytes " + pendingOutputBytes.get()
                + "\n# TYPE ominicat_frames_in_total counter\nominicat_frames_in_total " + framesIn.sum()
                + "\n# TYPE ominicat_frames_out_total counter\nominicat_frames_out_total " + framesOut.sum()
                + "\n# TYPE ominicat_frames_rejected_total counter\nominicat_frames_rejected_total " + rejected.sum()
                + "\n# TYPE ominicat_session_failures_total counter\nominicat_session_failures_total " + failures.sum()
                + "\n# TYPE ominicat_bytes_out_total counter\nominicat_bytes_out_total " + bytesOut.sum() + "\n";
    }

    /** Let HTTP close directly and let WebSocket flush its ordered close frame. */
    private static final class InboundTimeout extends ReadTimeoutHandler {
        private boolean reported;

        InboundTimeout(int seconds) { super(seconds); }

        @Override protected void readTimedOut(ChannelHandlerContext context) {
            if (reported) return;
            reported = true;
            context.fireExceptionCaught(ReadTimeoutException.INSTANCE);
        }
    }

    private final class HttpHandler extends SimpleChannelInboundHandler<FullHttpRequest> {
        @Override protected void channelRead0(ChannelHandlerContext context, FullHttpRequest request) {
            if (!request.decoderResult().isSuccess()) { respond(context, HttpResponseStatus.BAD_REQUEST, "text/plain", "Invalid HTTP request"); return; }
            if (!allowedHost(context.channel(), request)) {
                rejected.increment();
                respond(context, HttpResponseStatus.FORBIDDEN, "text/plain", "Host is not allowed for this loopback listener");
                return;
            }
            String path = new QueryStringDecoder(request.uri()).path();
            if (!request.method().name().equals("GET")) { respond(context, HttpResponseStatus.METHOD_NOT_ALLOWED, "text/plain", "GET required"); return; }
            switch (path) {
                case "/health" -> respond(context, HttpResponseStatus.OK, "application/json", "{\"status\":\"up\"}");
                case "/metrics" -> {
                    if (!authorized(request)) { unauthorized(context); return; }
                    respond(context, HttpResponseStatus.OK, "text/plain; version=0.0.4", metrics());
                }
                case "/api/runtime" -> {
                    if (!authorized(request)) { unauthorized(context); return; }
                    if (!sameOrigin(request)) {
                        respond(context, HttpResponseStatus.FORBIDDEN, "text/plain", "Cross-origin runtime access denied");
                        return;
                    }
                    try {
                        var counters = new RuntimeSnapshot.Counters(sessionsTotal.sum(), framesIn.sum(), framesOut.sum(),
                                rejected.sum(), failures.sum(), bytesOut.sum());
                        respond(context, HttpResponseStatus.OK, "application/json", runtimeSnapshot.json(resources(), counters));
                    } catch (IOException | RuntimeException unavailable) {
                        respond(context, HttpResponseStatus.INTERNAL_SERVER_ERROR, "text/plain", "Runtime snapshot unavailable");
                    }
                }
                case "/api/activity" -> {
                    if (!authorized(request)) { unauthorized(context); return; }
                    if (!sameOrigin(request)) {
                        respond(context, HttpResponseStatus.FORBIDDEN, "text/plain", "Cross-origin activity access denied");
                        return;
                    }
                    var values = new QueryStringDecoder(request.uri()).parameters().get("after");
                    long after = 0;
                    try {
                        if (values != null) {
                            if (values.size() != 1 || !values.get(0).matches("[0-9]{1,19}")) throw new IllegalArgumentException();
                            after = Long.parseLong(values.get(0));
                        }
                    } catch (IllegalArgumentException invalid) {
                        respond(context, HttpResponseStatus.BAD_REQUEST, "text/plain", "Invalid activity cursor");
                        return;
                    }
                    try { respond(context, HttpResponseStatus.OK, "application/json", activityJournal.json(after)); }
                    catch (IOException unavailable) {
                        respond(context, HttpResponseStatus.INTERNAL_SERVER_ERROR, "text/plain", "Activity snapshot unavailable");
                    }
                }
                case "/" -> resource(context, "/web/index.html", "text/html; charset=utf-8");
                case "/console.css" -> resource(context, "/web/console.css", "text/css; charset=utf-8");
                case "/console.js" -> resource(context, "/web/console.js", "application/javascript; charset=utf-8");
                case "/ws" -> upgrade(context, request);
                default -> respond(context, HttpResponseStatus.NOT_FOUND, "text/plain", "Not found");
            }
        }

        private void upgrade(ChannelHandlerContext context, FullHttpRequest request) {
            if (!authorized(request)) { unauthorized(context); return; }
            if (!sameOrigin(request)) { respond(context, HttpResponseStatus.FORBIDDEN, "text/plain", "Cross-origin WebSocket access denied"); return; }
            if (!"websocket".equalsIgnoreCase(request.headers().get(HttpHeaderNames.UPGRADE))) {
                respond(context, HttpResponseStatus.BAD_REQUEST, "text/plain", "WebSocket upgrade required"); return;
            }
            var observation = new QueryStringDecoder(request.uri()).parameters().get("observe");
            if (observation != null && (observation.size() != 1
                    || !(observation.get(0).equals("1") || observation.get(0).equals("0")))) {
                respond(context, HttpResponseStatus.BAD_REQUEST, "text/plain", "Invalid observation setting"); return;
            }
            var factory = new WebSocketServerHandshakerFactory("ws://localhost/ws", "ominicat", true, config.maxFrameBytes());
            WebSocketServerHandshaker handshaker = factory.newHandshaker(request);
            if (handshaker == null) {
                var response = response(HttpResponseStatus.UPGRADE_REQUIRED, "text/plain", "");
                response.headers().set(HttpHeaderNames.SEC_WEBSOCKET_VERSION, "13");
                context.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
                return;
            }
            if (!reserve(admittedSessions, config.maxSessions())) {
                rejected.increment();
                respond(context, HttpResponseStatus.SERVICE_UNAVAILABLE, "text/plain", "Session capacity reached"); return;
            }
            activeSessions.incrementAndGet();
            WsHandler socket = new WsHandler(observation != null && observation.get(0).equals("1") ? activityJournal.openSession() : null);
            context.pipeline().addLast("websocket-aggregate", new WebSocketFrameAggregator(config.maxFrameBytes()));
            context.pipeline().addLast("websocket-session", socket);
            handshaker.handshake(context.channel(), request).addListener(future -> {
                if (!future.isSuccess()) { context.close(); return; }
                context.pipeline().remove(this);
                sessionsTotal.increment();
                socket.open(context.channel());
            });
        }

        @Override public void exceptionCaught(ChannelHandlerContext context, Throwable cause) { context.close(); }
    }

    /** Only constant, explicitly routed assets are served; request paths never become resource paths. */
    private static void resource(ChannelHandlerContext context, String path, String contentType) {
        try (var input = OminiCatServer.class.getResourceAsStream(path)) {
            if (input == null) throw new IOException("Missing web resource");
            respond(context, HttpResponseStatus.OK, contentType, new String(input.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException failure) {
            respond(context, HttpResponseStatus.INTERNAL_SERVER_ERROR, "text/plain", "Console asset unavailable");
        }
    }

    private enum OutputKind { CONTROL, PIPELINE, INTERRUPT_ACK }

    private final class WsHandler extends SimpleChannelInboundHandler<WebSocketFrame> {
        private final ActivitySession activity;
        private final AtomicLong pendingBytes = new AtomicLong();
        private final AtomicBoolean terminating = new AtomicBoolean();
        private final AtomicBoolean socketInactive = new AtomicBoolean();
        private final AtomicBoolean workerComplete = new AtomicBoolean();
        private final AtomicBoolean admissionReleased = new AtomicBoolean();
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

        private WsHandler(ActivitySession activity) { this.activity = activity; }

        private void open(Channel connection) {
            channel = connection;
            if (terminating.get() || !connection.isActive()) return;
            pipelineWorkers.incrementAndGet();
            try {
                if (config.initializationTimeoutSeconds() > 0) {
                    startup = new SessionDeadline(connection.eventLoop(), config.initializationTimeoutSeconds(),
                            () -> failPipeline("Pipeline initialization timed out"));
                }
                pipeline = PipelineSession.openOnWorker(() -> {
                    var chain = pipelines.create(activity, terminating::get, startup);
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

        private void cancelStartup() {
            var deadline = startup;
            if (deadline != null) {
                deadline.cancel();
                startup = null;
            }
        }

        private void settled(Throwable failure) {
            cancelStartup();
            pipelineWorkers.decrementAndGet();
            workerComplete.set(true);
            if (pastDrainDeadline() && !terminating.get()) expireDrain();
            if (activity != null) {
                String outcome;
                if (!initialized && !cancellationRequested) outcome = "initialization_failed";
                else if (failure != null && !(cancellationRequested && cancellationOnly(failure))) outcome = "failed";
                else outcome = endAccepted && !cancellationRequested ? "drained" : "closed_or_cancelled";
                activity.record("session_settled", outcome);
            }
            releaseAdmission();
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
                    framesIn.increment();
                    Frame payload = frame instanceof FrameEnvelope envelope ? envelope.frame() : frame;
                    if (payload instanceof Frame.Control control && control.signal() == Frame.Signal.INTERRUPT) {
                        interrupt(frame);
                    } else if (payload instanceof Frame.Control control && control.signal() == Frame.Signal.END) {
                        if (submit(frame)) finishInput();
                        else {
                            rejected.increment();
                            send(codec.error("overloaded", "Session input queue is full or closed; retry end after draining"));
                        }
                    } else if (!submit(frame)) {
                        rejected.increment();
                        send(codec.error("overloaded", "Session input queue is full or closed"));
                    }
                } catch (IllegalArgumentException | IOException invalid) {
                    rejected.increment();
                    send(codec.error("invalid_frame", "Invalid frame fields or encoding"));
                }
            } else {
                terminate(1003, "JSON text frames required");
            }
        }

        private void finishInput() {
            endAccepted = true;
            int seconds = config.drainTimeoutSeconds();
            if (seconds > 0 && !workerComplete.get() && !terminating.get()) {
                try {
                    drainDeadline = new SessionDeadline(channel.eventLoop(), seconds, () -> {
                        if (!workerComplete.get()) expireDrain();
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

        private void expireDrain() { failPipeline("Pipeline drain timed out"); }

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
                if (config.resetTimeoutSeconds() == 0 || endAccepted) pipeline.interrupt();
                else if (pendingReset != null && pendingReset.deadline.expired()) {
                    expireReset();
                    return;
                } else {
                    pendingReset = new PendingReset(pendingReset);
                    if (!pipeline.interruptWithResetObserver(pendingReset)) cancelResetDeadline();
                }
                if (activity != null) activity.record("interrupt", frame, "requested");
                sendOutput(frame, OutputKind.INTERRUPT_ACK);
            }
        }

        private void expireReset() { failPipeline("Pipeline reset timed out"); }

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
                        ? new SessionDeadline(channel.eventLoop(), config.resetTimeoutSeconds(), WsHandler.this::expireReset)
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
                    if (pendingReset != this) return;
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
                expireDrain();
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
                if (pendingBytes.get() + size > 4L * config.maxFrameBytes() || !connection.isWritable()) {
                    frame.release();
                    rejectOutputCapacity(description);
                    return;
                }
                pendingBytes.addAndGet(size);
                pendingOutputBytes.addAndGet(size);
                framesOut.increment();
                bytesOut.add(size);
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
                                releaseOutputBytes(size);
                                recordOutputFailure(description, "closed");
                                return;
                            }
                            writeOutput(connection, frame, size, description);
                        });
                    } catch (RejectedExecutionException stopping) {
                        frame.release();
                        releaseOutputBytes(size);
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
                releaseOutputBytes(size);
                if (future.isSuccess()) {
                    if (description != null) activity.transport("transport_output_written", description, "netty_write");
                } else {
                    recordOutputFailure(description, "write_failed");
                    terminate(1011, "Output failed");
                }
            });
        }

        private void releaseOutputBytes(int size) {
            pendingBytes.addAndGet(-size);
            pendingOutputBytes.addAndGet(-size);
        }

        private void recordOutputFailure(ActivityJournal.Description description, String reason) {
            if (description != null) activity.transport("transport_output_failed", description, reason);
        }

        private void rejectOutputCapacity(ActivityJournal.Description description) {
            recordOutputFailure(description, "capacity_rejected");
            rejected.increment();
            terminate(1013, "Output capacity reached");
        }

        private void failPipeline(String reason) { failConnection(1011, reason); }

        private void failConnection(int status, String reason) {
            // Completion and deadlines may race. Only the winning close is counted.
            if (beginClose(new CloseWebSocketFrame(status, reason))) failures.increment();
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
                if (socketInactive.get()) deadline.cancel(false);
            } catch (RejectedExecutionException stopping) { connection.close(); }
            return true;
        }

        private void releaseAdmission() {
            if (socketInactive.get() && workerComplete.get() && admissionReleased.compareAndSet(false, true)) {
                admittedSessions.decrementAndGet();
            }
        }

        @Override public void channelInactive(ChannelHandlerContext context) {
            cancellationRequested = true;
            terminating.set(true);
            socketInactive.set(true);
            if (config.resetTimeoutSeconds() > 0) {
                synchronized (outputLock) { cancelResetDeadline(); }
            }
            cancelStartup();
            cancelDrainDeadline();
            ScheduledFuture<?> deadline = closeDeadline;
            if (deadline != null) deadline.cancel(false);
            activeSessions.decrementAndGet();
            if (pipeline != null) pipeline.close();
            else workerComplete.set(true);
            releaseAdmission();
        }

        @Override public void exceptionCaught(ChannelHandlerContext context, Throwable cause) {
            if (channel == null) {
                failures.increment();
                context.close();
            } else if (cause instanceof ReadTimeoutException) {
                failConnection(1009, "Idle connection");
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

    private static void unauthorized(ChannelHandlerContext context) {
        var response = response(HttpResponseStatus.UNAUTHORIZED, "text/plain", "Bearer token required");
        response.headers().set(HttpHeaderNames.WWW_AUTHENTICATE, "Bearer");
        context.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
    }

    private static void respond(ChannelHandlerContext context, HttpResponseStatus status, String contentType, String body) {
        context.writeAndFlush(response(status, contentType, body)).addListener(ChannelFutureListener.CLOSE);
    }

    private static DefaultFullHttpResponse response(HttpResponseStatus status, String contentType, String body) {
        var content = Unpooled.copiedBuffer(body, StandardCharsets.UTF_8);
        var response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, content);
        response.headers().set(HttpHeaderNames.CONTENT_TYPE, contentType);
        response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
        response.headers().set("X-Content-Type-Options", "nosniff");
        HttpUtil.setContentLength(response, content.readableBytes());
        HttpUtil.setKeepAlive(response, false);
        return response;
    }
}
