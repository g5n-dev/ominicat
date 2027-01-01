package io.ominicat.server;

import io.ominicat.core.WorkerThreads;
import com.sun.net.httpserver.HttpServer;
import io.ominicat.core.spi.PluginRegistry;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class StalledProviderRecoveryTest {
    @ParameterizedTest
    @CsvSource({"1,0,0", "30,500,0", "30,4000,650"})
    void deadlineClosesStalledSseBodyAndNewSessionRecoversWithoutLeakingAdmission(
            String timeoutSeconds, String idleMillis, int contentMillis) throws Exception {
        var fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var release = new CountDownLatch(1);
        var requests = new AtomicInteger();
        var heartbeats = new AtomicInteger();
        try (var fixtureWorkers = WorkerThreads.executor("stalled-http-fixture-", 2)) {
            fixture.setExecutor(fixtureWorkers);
            fixture.createContext("/v1/chat/completions", exchange -> {
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, 0);
                try (var output = exchange.getResponseBody()) {
                    if (requests.incrementAndGet() == 1) {
                        try {
                            do {
                                output.write(": waiting\n\n".getBytes(StandardCharsets.UTF_8));
                                output.flush();
                                heartbeats.incrementAndGet();
                            } while (!release.await(contentMillis == 0 ? 8000 : 60, TimeUnit.MILLISECONDS));
                        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    } else {
                        output.write("data: {\"choices\":[{\"delta\":{\"content\":\"recovered\"}}]}\n\ndata: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
                    }
                }
            });
            fixture.start();
            var config = new RuntimeConfig("127.0.0.1", 0, 4, 1, 4096, 60, null, List.of(new RuntimeConfig.Stage("openai-chat",
                    Map.of("baseUrl", "http://127.0.0.1:" + fixture.getAddress().getPort() + "/v1", "model", "fixture",
                            "apiKeyEnv", "", "timeoutSeconds", timeoutSeconds, "bodyIdleTimeoutMillis", idleMillis,
                            "contentIdleTimeoutMillis", Integer.toString(contentMillis)))));
            try (var server = new OminiCatServer(config, new PluginRegistry()).start()) {
                long begin = System.nanoTime();
                try (var stalled = new RawWebSocketClient(server.port())) {
                    stalled.text("{\"type\":\"text\",\"text\":\"stall\"}");
                    var close = stalled.read(); assertEquals(8, close.opcode()); assertEquals(1011, close.closeCode());
                }
                long elapsed = System.nanoTime() - begin;
                assertTrue(elapsed < TimeUnit.SECONDS.toNanos(4));
                if (contentMillis != 0) {
                    assertTrue(elapsed >= TimeUnit.MILLISECONDS.toNanos(contentMillis));
                    assertTrue(heartbeats.get() >= 2);
                }
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                while (server.resources().admittedSessions() != 0 && System.nanoTime() < until) Thread.sleep(10);
                assertEquals(0, server.resources().pipelineWorkers()); assertEquals(0, server.resources().admittedSessions());
                try (var recovered = new RawWebSocketClient(server.port())) {
                    assertEquals(101, recovered.status);
                    recovered.text("{\"type\":\"text\",\"text\":\"retry\"}");
                    assertEquals("{\"type\":\"text\",\"text\":\"recovered\"}", recovered.read().text());
                    assertEquals("{\"type\":\"turn_end\"}", recovered.read().text());
                    recovered.text("{\"type\":\"end\"}");
                    assertEquals("{\"type\":\"end\"}", recovered.read().text());
                    assertEquals(1000, recovered.read().closeCode());
                }
                assertEquals(2, requests.get());
            } finally { release.countDown(); }
        } finally { release.countDown(); fixture.stop(0); }
    }
}
