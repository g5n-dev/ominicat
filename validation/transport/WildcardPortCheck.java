package io.ominicat.server;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import java.net.InetSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Optional OS comparison. Only compare ports allocated here. Do not connect to any listener. */
public final class WildcardPortCheck {
    private static final int HELD = 48;
    private static final int TRIALS = 20_000;

    private WildcardPortCheck() {}

    public static void main(String[] args) throws Exception {
        Map<Integer, ServerSocketChannel> held = new HashMap<>();
        var group = new NioEventLoopGroup(1);
        try {
            for (int i = 0; i < HELD; i++) {
                var socket = ServerSocketChannel.open();
                try {
                    socket.bind(new InetSocketAddress("127.0.0.1", 0));
                    held.put(((InetSocketAddress) socket.getLocalAddress()).getPort(), socket);
                } catch (Throwable failure) {
                    socket.close();
                    throw failure;
                }
            }
            for (boolean explicit : new boolean[]{false, true}) {
                int collisions = 0;
                var wildcard = new InetSocketAddress("0.0.0.0", 0);
                var bootstrap = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                        .childHandler(new ChannelInitializer<>() {
                            @Override protected void initChannel(Channel channel) { channel.close(); }
                        });
                for (int i = 0; i < TRIALS; i++) {
                    var channel = explicit ? ListenerBinding.bind(bootstrap, wildcard)
                            : bootstrap.bind(wildcard).sync().channel();
                    try {
                        int port = ((InetSocketAddress) channel.localAddress()).getPort();
                        if (held.containsKey(port)) collisions++;
                    } finally { channel.close().sync(); }
                }
                System.out.printf("explicit=%s held=%d trials=%d overlaps=%d%n", explicit, HELD, TRIALS, collisions);
                if (explicit && collisions != 0) throw new AssertionError("loopback overlap");
            }
        } finally {
            for (var socket : held.values()) socket.close();
            group.shutdownGracefully(0, 3, TimeUnit.SECONDS).sync();
        }
    }
}
