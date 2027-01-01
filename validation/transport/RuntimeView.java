package io.ominicat.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.ominicat.core.spi.PluginRegistry;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.net.URL;
import java.util.Collections;
import java.util.Map;

/** Fresh telemetry and unchanged stage metadata. No provider or credential. */
public final class RuntimeView {
    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        String scenario = args[0];
        int count = Integer.parseInt(scenario.substring(scenario.indexOf('-') + 1));
        var stage = new RuntimeConfig.Stage("echo", Map.of());
        RuntimeConfig config = new RuntimeConfig("127.0.0.1", 0, 16, 1, 65536, 30, null,
                Collections.nCopies(count, stage), 128, 17);
        if (scenario.startsWith("http-")) {
            try (var server = new OminiCatServer(config, new PluginRegistry()).start()) {
                URL url = URI.create("http://127.0.0.1:" + server.port() + "/api/runtime").toURL();
                TransportTrial.run(scenario, 1, 256, 512, index -> {
                    fetch(url, count);
                    return System.nanoTime();
                });
                TransportTrial.awaitRelease(server);
            }
            return;
        }
        var view = new RuntimeSnapshot(config, true);
        var resources = new OminiCatServer.Resources(7, 1, 1, 1, 0);
        TransportTrial.run(scenario, 1, 4096, 8192, index -> {
            String json = view.json(resources, new RuntimeSnapshot.Counters(index, index, index, 0, 0, index));
            if (!json.contains("\"framesInTotal\":" + index + ",")) throw new AssertionError("stale counter");
            if ((index & 1023) == 0) verify(JSON.readTree(json), count, index, true);
            return System.nanoTime();
        });
    }

    private static void fetch(URL url, int count) throws IOException {
        var http = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
        http.setUseCaches(false);
        http.setConnectTimeout(3000);
        http.setReadTimeout(5000);
        try {
            if (http.getResponseCode() != 200
                    || !"application/json".equals(http.getContentType())
                    || !"no-store".equals(http.getHeaderField("Cache-Control"))
                    || !"nosniff".equals(http.getHeaderField("X-Content-Type-Options"))) {
                throw new IOException("changed snapshot headers");
            }
            try (var input = http.getInputStream()) {
                byte[] data = input.readAllBytes();
                if (http.getContentLengthLong() != data.length) throw new IOException("wrong response length");
                verify(JSON.readTree(data), count, 0, false);
            }
        } finally { http.disconnect(); }
    }

    private static void verify(JsonNode view, int count, int frames, boolean auth) {
        var stages = view.path("pipeline").path("stages");
        if (stages.size() != count || !"running".equals(view.path("status").asText())
                || view.at("/security/bearerRequired").asBoolean(!auth) != auth
                || view.at("/config/drainTimeoutSeconds").asInt() != 17
                || view.at("/metrics/framesInTotal").asLong(-1) != frames
                || view.at("/memory/heapUsedBytes").asLong() <= 0 || view.at("/threads/live").asInt() <= 0) {
            throw new AssertionError("wrong runtime view");
        }
        for (int i = 0; i < count; i++) {
            var stage = stages.get(i);
            if (!stage.path("type").asText().equals("echo") || !stage.path("id").asText().equals("stage-" + i)
                    || stage.path("index").asInt(-1) != i || stage.size() != 3) throw new AssertionError("stage changed");
        }
    }
}
