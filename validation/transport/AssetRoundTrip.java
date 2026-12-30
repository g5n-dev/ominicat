package io.ominicat.server;

import io.ominicat.core.spi.PluginRegistry;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.net.URL;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Loopback HTTP with one connection per GET and exact header and body checks. */
public final class AssetRoundTrip {
    private record Request(URL url, String type, byte[] expected) {
        void fetch(byte[] buffer) throws IOException {
            var http = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
            http.setUseCaches(false);
            http.setConnectTimeout(3000);
            http.setReadTimeout(5000);
            try {
                if (http.getResponseCode() != 200 || !type.equals(http.getContentType())
                        || !"no-store".equals(http.getHeaderField("Cache-Control"))
                        || !"nosniff".equals(http.getHeaderField("X-Content-Type-Options"))
                        || http.getContentLengthLong() != expected.length) throw new IOException("asset headers changed");
                try (var input = http.getInputStream()) {
                    int count = input.readNBytes(buffer, 0, expected.length);
                    if (count != expected.length || input.read() != -1
                            || !Arrays.equals(expected, 0, expected.length, buffer, 0, count)) {
                        throw new IOException("asset content changed");
                    }
                }
            } finally { http.disconnect(); }
        }
    }

    public static void main(String[] args) throws Exception {
        var stage = new RuntimeConfig.Stage("echo", Map.of());
        var config = new RuntimeConfig("127.0.0.1", 0, 64, 1, 65536, 30, null, List.of(stage));
        try (var server = new OminiCatServer(config, new PluginRegistry()).start()) {
            var base = "http://127.0.0.1:" + server.port();
            var index = request(base, "/index.html", "text/html");
            var style = request(base, "/console.css", "text/css");
            var script = request(base, "/console.js", "application/javascript");
            var requests = switch (args[0]) {
                case "index" -> new Request[]{index};
                case "style" -> new Request[]{style};
                case "script" -> new Request[]{script};
                case "page" -> new Request[]{index, style, script};
                default -> throw new IllegalArgumentException("unknown scenario");
            };
            var buffer = new byte[Arrays.stream(requests).mapToInt(r -> r.expected.length).max().orElseThrow()];
            TransportTrial.run(args[0], requests.length, 256, 512, ignored -> {
                requests[0].fetch(buffer);
                long first = System.nanoTime();
                for (int i = 1; i < requests.length; i++) requests[i].fetch(buffer);
                return first;
            });
            TransportTrial.awaitRelease(server);
        }
    }

    private static Request request(String base, String path, String type) throws IOException {
        try (var stream = OminiCatServer.class.getResourceAsStream("/web" + path)) {
            if (stream == null) throw new IOException("missing fixture");
            return new Request(URI.create(base + (path.equals("/index.html") ? "/" : path)).toURL(),
                    type + "; charset=utf-8", stream.readAllBytes());
        }
    }
}
