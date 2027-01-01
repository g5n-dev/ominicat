package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.channel.ChannelHandler;
import io.netty.channel.group.ChannelGroup;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(12)
class EndpointRetentionTest {
    private record Stopped(ChannelHandler handler, WeakReference<OminiCatServer> owner) { }

    @Test void aRetiredSessionDoesNotKeepTheClosedHttpListenerAlive() throws Exception {
        var stopped = stopAfterRealExchange();
        try {
            for (int attempt = 0; attempt < 80 && !stopped.owner().refersTo(null); attempt++) {
                System.gc();
                Thread.sleep(25);
            }
            assertTrue(stopped.owner().refersTo(null), "closed listener retained by retired session");
        } finally {
            Reference.reachabilityFence(stopped.handler());
        }
    }

    private static Stopped stopAfterRealExchange() throws Exception {
        try (var server = ServerAdversarialTest.server(1, 4096, 60, () -> (frame, sink) -> sink.accept(frame)).start();
             var peer = new RawWebSocketClient(server.port())) {
            assertEquals(101, peer.status);
            String message = "{\"type\":\"text\",\"text\":\"echo\"}";
            peer.text(message);
            assertEquals(message, peer.read().text());
            var field = OminiCatServer.class.getDeclaredField("connections");
            field.setAccessible(true);
            var group = (ChannelGroup) field.get(server);
            var session = group.iterator().next().pipeline().get("websocket-session");
            assertNotNull(session);
            peer.text("{\"type\":\"end\"}");
            assertEquals("{\"type\":\"end\"}", peer.read().text());
            assertEquals(1000, peer.read().closeCode());
            return new Stopped(session, new WeakReference<>(server));
        }
    }
}
