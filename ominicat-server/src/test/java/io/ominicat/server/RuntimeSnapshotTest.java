package io.ominicat.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class RuntimeSnapshotTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void concurrentReadersShareOnlyStaticStageMetadata() throws Exception {
        var first = view("echo", true);
        var second = view("text-output", false);
        var readers = Executors.newFixedThreadPool(4);
        var ready = new CountDownLatch(4);
        try {
            var results = new java.util.ArrayList<Future<Void>>();
            for (int worker = 0; worker < 4; worker++) {
                int id = worker;
                results.add(readers.submit(() -> {
                    ready.countDown();
                    assertTrue(ready.await(5, TimeUnit.SECONDS));
                    for (int index = 1; index <= 128; index++) {
                        int value = 1000 * id + index;
                        boolean secured = (index & 3) != 0;
                        var view = secured ? first : second;
                        var resources = new OminiCatServer.Resources(3, 1, 1, 1, value);
                        var counters = new RuntimeSnapshot.Counters(value, value + 1, 2, 3, 4, value + 2);
                        String payload = view.json(resources, counters);
                        assertFalse(payload.contains("unpublished"));
                        var snapshot = JSON.readTree(payload);
                        assertEquals(23, snapshot.at("/config/resetTimeoutSeconds").asInt(-1));
                        assertEquals(37, snapshot.at("/config/writeTimeoutSeconds").asInt(-1));
                        assertEquals(secured, snapshot.at("/security/bearerRequired").asBoolean(!secured));
                        var stage = snapshot.at("/pipeline/stages/0");
                        assertEquals(3, stage.size());
                        assertEquals(secured ? "echo" : "text-output", stage.path("type").textValue());
                        var metrics = snapshot.path("metrics");
                        assertEquals(value, metrics.path("pendingOutputBytes").asInt());
                        assertEquals(value, metrics.path("sessionsTotal").asInt());
                        assertEquals(value + 1, metrics.path("framesInTotal").asInt());
                        assertEquals(value + 2, metrics.path("bytesOutTotal").asInt());
                        assertTrue(snapshot.at("/runtime/uptimeMillis").asLong() > 0);
                    }
                    return null;
                }));
            }
            for (var result : results) result.get();
        } finally {
            readers.shutdownNow();
            assertTrue(readers.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private RuntimeSnapshot view(String name, boolean secured) {
        var stage = new RuntimeConfig.Stage(name, Map.of("model", "unpublished"));
        return new RuntimeSnapshot(new RuntimeConfig("127.0.0.1", 0, 64, 12, 4096, 60, null, List.of(stage), 48, 0, 0, 23, 37), secured);
    }
}
