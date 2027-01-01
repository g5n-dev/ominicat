package io.ominicat.server;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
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
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshaker;
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshakerFactory;
import io.netty.handler.timeout.ReadTimeoutException;
import io.netty.handler.timeout.ReadTimeoutHandler;
import io.netty.util.concurrent.GlobalEventExecutor;
import io.ominicat.core.spi.PluginRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.TimeUnit;

/**
 * Embedded, configurable WebSocket container. Netty owns socket I/O; each accepted session
 * owns its own microkernel pipeline and worker. Instances are single-use.
 */
public final class OminiCatServer implements AutoCloseable {
    private final RuntimeConfig config;
    private final PipelineAssembly pipelines;
    private final byte[] token;
    private final WebSocketEndpoint webSockets;
    private final RuntimeSnapshot runtimeSnapshot;
    private final ActivityJournal activityJournal = new ActivityJournal();
    private final NioEventLoopGroup acceptors;
    private final NioEventLoopGroup ioWorkers;
    private final ChannelGroup connections = new DefaultChannelGroup(GlobalEventExecutor.INSTANCE, true);
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ServerCapacity capacity;
    private final ServerMetrics metrics = new ServerMetrics();
    private volatile Channel listener;

    public OminiCatServer(RuntimeConfig config, PluginRegistry plugins) {
        this.config = Objects.requireNonNull(config, "config");
        capacity = new ServerCapacity(config.maxConnections(), config.maxSessions(), 4L * config.maxFrameBytes());
        pipelines = new PipelineAssembly(config.stages(), plugins);
        webSockets = new WebSocketEndpoint(config, pipelines, metrics);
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
                            if (closed.get() || !capacity.tryConnect()) {
                                metrics.rejected();
                                channel.close();
                                return;
                            }
                            channel.closeFuture().addListener(ignored -> capacity.disconnect());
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
        return capacity.snapshot();
    }

    /** Counts owned resources, including workers whose socket closed before processor cleanup finished. */
    public record Resources(int connections, int activeSessions, int admittedSessions,
                            int pipelineWorkers, long pendingOutputBytes) { }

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
        acceptors.shutdownGracefully(0, 5, TimeUnit.SECONDS).awaitUninterruptibly();
        ioWorkers.shutdownGracefully(0, 5, TimeUnit.SECONDS).awaitUninterruptibly();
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
                metrics.rejected();
                respond(context, HttpResponseStatus.FORBIDDEN, "text/plain", "Host is not allowed for this loopback listener");
                return;
            }
            String path = new QueryStringDecoder(request.uri()).path();
            if (!request.method().name().equals("GET")) { respond(context, HttpResponseStatus.METHOD_NOT_ALLOWED, "text/plain", "GET required"); return; }
            switch (path) {
                case "/health" -> respond(context, HttpResponseStatus.OK, "application/json", "{\"status\":\"up\"}");
                case "/metrics" -> {
                    if (!authorized(request)) { unauthorized(context); return; }
                    respond(context, HttpResponseStatus.OK, "text/plain; version=0.0.4", metrics.prometheus(resources()));
                }
                case "/api/runtime" -> {
                    if (!authorized(request)) { unauthorized(context); return; }
                    if (!sameOrigin(request)) {
                        respond(context, HttpResponseStatus.FORBIDDEN, "text/plain", "Cross-origin runtime access denied");
                        return;
                    }
                    try {
                        respond(context, HttpResponseStatus.OK, "application/json", runtimeSnapshot.json(resources(), metrics.snapshot()));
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
                case "/" -> resource(context, StudioAsset.INDEX);
                case "/console.css" -> resource(context, StudioAsset.STYLE);
                case "/console.js" -> resource(context, StudioAsset.SCRIPT);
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
            var admission = capacity.tryUpgrade();
            if (admission == null) {
                metrics.rejected();
                respond(context, HttpResponseStatus.SERVICE_UNAVAILABLE, "text/plain", "Session capacity reached"); return;
            }
            webSockets.upgrade(context, request, handshaker, admission,
                    observation != null && observation.get(0).equals("1") ? activityJournal.openSession() : null);
        }

        @Override public void exceptionCaught(ChannelHandlerContext context, Throwable cause) { context.close(); }
    }

    private static void resource(ChannelHandlerContext context, StudioAsset asset) {
        try {
            context.writeAndFlush(response(HttpResponseStatus.OK, asset.contentType(), asset.body()))
                    .addListener(ChannelFutureListener.CLOSE);
        } catch (IOException failure) {
            respond(context, HttpResponseStatus.INTERNAL_SERVER_ERROR, "text/plain", "Console asset unavailable");
        }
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
        return response(status, contentType, Unpooled.copiedBuffer(body, StandardCharsets.UTF_8));
    }

    private static DefaultFullHttpResponse response(HttpResponseStatus status, String contentType, ByteBuf content) {
        var response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, content);
        response.headers().set(HttpHeaderNames.CONTENT_TYPE, contentType);
        response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
        response.headers().set("X-Content-Type-Options", "nosniff");
        HttpUtil.setContentLength(response, content.readableBytes());
        HttpUtil.setKeepAlive(response, false);
        return response;
    }
}
