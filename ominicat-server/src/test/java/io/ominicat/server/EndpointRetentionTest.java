package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.channel.ChannelHandler;
import io.netty.channel.group.ChannelGroup;
import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(12)
class EndpointRetentionTest {
    private record Stopped(ChannelHandler handler, WeakReference<OminiCatServer> owner, Thread worker) { }
    private record Joined(Thread worker, WeakReference<ChannelHandler> handler) { }

    @Test void keepingAJoinedWorkerDoesNotRetainTheClosedWebSocket() throws Exception {
        var joined = retainWorker();
        try {
            for (int attempt = 0; attempt < 80 && !joined.handler().refersTo(null); attempt++) {
                System.gc();
                Thread.sleep(25);
            }
            assertTrue(joined.handler().refersTo(null), "closed WebSocket retained by joined session worker");
        } finally {
            Reference.reachabilityFence(joined.worker());
        }
    }

    private static Joined retainWorker() throws Exception {
        var stopped = stopAfterRealExchange();
        return new Joined(stopped.worker(), new WeakReference<>(stopped.handler()));
    }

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

    private record Cached(AsyncEmitter callback, WeakReference<ChannelHandler> session) { }

    @Test void cachingTheCompletedEmitterDoesNotKeepTheTimedSessionAlive() throws Exception {
        var cached = completeInTimedSession();
        for (int attempt = 0; attempt < 80 && !cached.session().refersTo(null); attempt++) {
            System.gc();
            Thread.sleep(25);
        }
        assertTrue(cached.session().refersTo(null), "completed callback retains the timed session");
        assertFalse(cached.callback().isCancelled());
        assertFalse(cached.callback().tryEmit(new Frame.Text("late")));
    }

    private static Cached completeInTimedSession() throws Exception {
        var config = new RuntimeConfig("127.0.0.1", 0, 16, 1, 4096, 10, null,
                List.of(new RuntimeConfig.Stage("adversarial-test", Map.of())), 8, 5);
        var saved = new AtomicReference<AsyncEmitter>();
        try (var server = ServerAdversarialTest.server(config, () -> (AsyncProcessor) (frame, emitter) -> {
            saved.set(emitter);
            assertTrue(emitter.tryEmit(frame));
            emitter.complete();
        }).start(); var peer = new RawWebSocketClient(server.port())) {
            var session = sessionHandler(server);
            peer.text("{\"type\":\"end\"}");
            assertEquals("{\"type\":\"end\"}", peer.read().text());
            assertEquals(1000, peer.read().closeCode());
            return new Cached(saved.get(), new WeakReference<>(session));
        }
    }

    private static ChannelHandler sessionHandler(OminiCatServer server) throws ReflectiveOperationException {
        var field = OminiCatServer.class.getDeclaredField("connections");
        field.setAccessible(true);
        var group = (ChannelGroup) field.get(server);
        var session = group.iterator().next().pipeline().get("websocket-session");
        assertNotNull(session);
        return session;
    }

    private static Stopped stopAfterRealExchange() throws Exception {
        var recorded = new AtomicReference<Thread>();
        try (var server = ServerAdversarialTest.server(1, 4096, 60, () -> (frame, sink) -> {
            recorded.compareAndSet(null, Thread.currentThread());
            assertSame(recorded.get(), Thread.currentThread());
            sink.accept(frame);
        }).start();
             var peer = new RawWebSocketClient(server.port())) {
            assertEquals(101, peer.status);
            String message = "{\"type\":\"text\",\"text\":\"echo\"}";
            peer.text(message);
            assertEquals(message, peer.read().text());
            var session = sessionHandler(server);
            peer.text("{\"type\":\"end\"}");
            assertEquals("{\"type\":\"end\"}", peer.read().text());
            assertEquals(1000, peer.read().closeCode());
            var worker = recorded.get();
            worker.join(5000);
            assertFalse(worker.isAlive());
            return new Stopped(session, new WeakReference<>(server), worker);
        }
    }
}
