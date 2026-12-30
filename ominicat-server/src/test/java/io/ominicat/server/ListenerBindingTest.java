package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOption;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import java.io.IOException;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class ListenerBindingTest {
    @Test void ephemeralWildcardsRequireAnExplicitExclusivePortEvenAfterAConflict() throws Exception {
        for (String host : List.of("0.0.0.0", "::")) {
            var requested = new InetSocketAddress(host, 0);
            try (var attempts = new Attempts(2, new BindException("occupied"))) {
                assertSame(attempts.channel, ListenerBinding.bind(attempts, requested));
                assertEquals(3, attempts.addresses.size());
                for (var candidate : attempts.addresses) {
                    assertEquals(requested.getAddress(), candidate.getAddress());
                    assertTrue(candidate.getPort() > 0);
                }
                assertEquals(Boolean.FALSE, attempts.config().options().get(ChannelOption.SO_REUSEADDR));
            }
        }
    }

    @Test void fixedAndInterfaceSpecificAddressesPreserveTheOriginalBindFailure() {
        for (var address : List.of(new InetSocketAddress("127.0.0.1", 0),
                new InetSocketAddress("0.0.0.0", 8080), InetSocketAddress.createUnresolved("fixture.invalid", 0))) {
            var occupied = new BindException("occupied");
            try (var attempts = new Attempts(1, occupied)) {
                assertSame(occupied, assertThrows(BindException.class, () -> ListenerBinding.bind(attempts, address)));
                assertEquals(List.of(address), attempts.addresses);
                assertFalse(attempts.config().options().containsKey(ChannelOption.SO_REUSEADDR));
            }
        }
    }

    @Test void conflictsAreBoundedAndOtherFailuresStopImmediately() {
        var wildcard = new InetSocketAddress("0.0.0.0", 0);
        for (var failure : List.of(new BindException("occupied"), new IOException("listener failed"))) {
            try (var attempts = new Attempts(Integer.MAX_VALUE, failure)) {
                assertSame(failure, assertThrows(IOException.class, () -> ListenerBinding.bind(attempts, wildcard)));
                assertEquals(failure instanceof BindException ? 32 : 1, attempts.addresses.size());
            }
        }
    }

    @Test void theSecondRealBindUsesAnotherPortWhileLoopbackIsStillOccupied() throws Exception {
        var group = new NioEventLoopGroup(1);
        try (var occupied = ServerSocketChannel.open()) {
            occupied.bind(new InetSocketAddress("127.0.0.1", 0));
            int held = ((InetSocketAddress) occupied.getLocalAddress()).getPort();
            var server = new ServerBootstrap() {
                int attempts;
                @Override public ChannelFuture bind(SocketAddress address) {
                    // Simulate losing the first candidate after its selection.
                    if (attempts++ == 0) address = new InetSocketAddress("0.0.0.0", held);
                    return super.bind(address);
                }
            };
            server.group(group).channel(NioServerSocketChannel.class).childHandler(new ChannelInboundHandlerAdapter());
            var listener = ListenerBinding.bind(server, new InetSocketAddress("0.0.0.0", 0));
            try {
                assertTrue(server.attempts >= 2);
                assertNotEquals(held, ((InetSocketAddress) listener.localAddress()).getPort());
            } finally { listener.close().sync(); }
        } finally { group.shutdownGracefully(0, 3, TimeUnit.SECONDS).sync(); }
    }

    private static final class Attempts extends ServerBootstrap implements AutoCloseable {
        private final List<InetSocketAddress> addresses = new ArrayList<>();
        private final EmbeddedChannel channel = new EmbeddedChannel();
        private final int failures;
        private final IOException failure;

        private Attempts(int failures, IOException failure) {
            this.failures = failures;
            this.failure = failure;
        }

        @Override public ChannelFuture bind(SocketAddress address) {
            addresses.add((InetSocketAddress) address);
            return addresses.size() <= failures ? channel.newFailedFuture(failure) : channel.newSucceededFuture();
        }

        @Override public void close() { channel.finishAndReleaseAll(); }
    }
}
