package io.ominicat.server;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelOption;
import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.channels.SocketChannel;

/** Choose a listener address once at startup, before exposing the selected port. */
final class ListenerBinding {
    private static final int MAX_ATTEMPTS = 32;

    private ListenerBinding() {}

    static Channel bind(ServerBootstrap server, InetSocketAddress address) throws IOException, InterruptedException {
        if (address.getPort() != 0 || address.isUnresolved() || !address.getAddress().isAnyLocalAddress()) {
            return server.bind(address).sync().channel();
        }

        // On macOS, binding a wildcard to port zero can choose a port already
        // served on loopback, even with address reuse off. An explicit bind
        // with reuse disabled rejects that overlap. Only the final bind owns
        // the port, so a competing listener can still win the race.
        server.option(ChannelOption.SO_REUSEADDR, false);
        for (int attempt = 1; ; attempt++) {
            var candidate = new InetSocketAddress(address.getAddress(), candidatePort());
            var result = server.bind(candidate).await();
            if (attempt == MAX_ATTEMPTS || !(result.cause() instanceof BindException)) {
                return result.sync().channel();
            }
        }
    }

    // Ask the OS for a candidate without opening a second listener or connecting.
    private static int candidatePort() throws IOException {
        try (var socket = SocketChannel.open()) {
            socket.setOption(StandardSocketOptions.SO_REUSEADDR, false);
            socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            return ((InetSocketAddress) socket.getLocalAddress()).getPort();
        }
    }
}
