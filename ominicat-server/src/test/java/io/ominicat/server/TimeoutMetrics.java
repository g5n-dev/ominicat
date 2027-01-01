package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collections;
import java.util.List;

/** Read the public scrape after socket release to check the winning close reason. */
final class TimeoutMetrics {
    private TimeoutMetrics() { }

    static void assertTotals(OminiCatServer server, int failures, String... timeouts) throws Exception {
        try (var peer = TestHttpClient.create()) {
            var uri = URI.create("http://127.0.0.1:" + server.port() + "/metrics");
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(3)).GET().build();
            var response = peer.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            String prefix = "ominicat_websocket_timeouts_total";
            var lines = response.body().lines().toList();
            assertEquals(1, Collections.frequency(lines, "ominicat_session_failures_total " + failures));
            assertEquals(5, lines.stream().filter(line -> line.startsWith(prefix)).count());
            var expected = List.of(timeouts);
            for (String phase : List.of("initialization", "idle", "reset", "drain", "write")) {
                String label = prefix + "{phase=\"" + phase + "\"} ";
                assertEquals(1, Collections.frequency(lines, label + Collections.frequency(expected, phase)), phase);
            }
        }
    }
}
