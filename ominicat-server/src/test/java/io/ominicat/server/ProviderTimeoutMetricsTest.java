package io.ominicat.server;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.ominicat.core.WorkerThreads;
import io.ominicat.core.spi.PluginRegistry;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(20)
class ProviderTimeoutMetricsTest {
    @Test void aMissingHeaderAndAStalledBodyAreDistinctAndAnHttp504IsNeither() throws Exception {
        var requests = new AtomicInteger();
        var release = new CountDownLatch(1);
        var peer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try (var handlers = WorkerThreads.executor("timeout-metrics-test-", 3)) {
            peer.setExecutor(handlers);
            peer.createContext("/v1/chat/completions", exchange -> {
                try (exchange) {
                    exchange.getRequestBody().readAllBytes();
                    int request = requests.incrementAndGet();
                    if (request == 3) {
                        exchange.sendResponseHeaders(504, -1);
                        return;
                    }
                    if (request == 2) {
                        exchange.sendResponseHeaders(200, 0);
                        exchange.getResponseBody().write(':');
                        exchange.getResponseBody().flush();
                    }
                    release.await(15, SECONDS);
                } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            });
            peer.start();
            var stage = new RuntimeConfig.Stage("openai-chat", Map.of("apiKeyEnv", "", "model", "local",
                    "baseUrl", "http://127.0.0.1:" + peer.getAddress().getPort() + "/v1", "timeoutSeconds", "1"));
            var config = new RuntimeConfig("127.0.0.1", 0, 8, 1, 4096, 10, null, List.of(stage));
            try (var server = new OminiCatServer(config, new PluginRegistry()).start()) {
                for (int i = 1; i <= 3; i++) {
                    try (var socket = new RawWebSocketClient(server.port())) {
                        socket.socket.setSoTimeout(4500);
                        socket.text("{\"type\":\"text\",\"text\":\"synthetic\"}");
                        var close = socket.read();
                        assertEquals(8, close.opcode());
                        assertEquals(1011, close.closeCode());
                    }
                    long until = System.nanoTime() + SECONDS.toNanos(2);
                    while (server.resources().admittedSessions() != 0 && System.nanoTime() < until) Thread.sleep(5);
                    assertEquals(0, server.resources().admittedSessions());
                    assertEquals(i, requests.get());
                    assertEquals(1, release.getCount());
                    if (i == 1) TimeoutMetrics.assertProviders(server, i, "request");
                    else TimeoutMetrics.assertProviders(server, i, "request", "body");
                }
            } finally {
                release.countDown();
                peer.stop(0);
            }
        }
    }
}
