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
        assertTotals(server, failures, List.of(timeouts), List.of());
    }

    static void assertProviders(OminiCatServer server, int failures, String... timeouts) throws Exception {
        assertTotals(server, failures, List.of(), List.of(timeouts));
    }

    private static void assertTotals(OminiCatServer server, int failures, List<String> socket,
                                     List<String> provider) throws Exception {
        try (var peer = TestHttpClient.create()) {
            var uri = URI.create("http://127.0.0.1:" + server.port() + "/metrics");
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(3)).GET().build();
            var response = peer.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            var lines = response.body().lines().toList();
            assertEquals(1, Collections.frequency(lines, "ominicat_session_failures_total " + failures));
            assertPhases(lines, "ominicat_websocket_timeouts_total", socket,
                    List.of("initialization", "idle", "reset", "drain", "write"));
            assertPhases(lines, "ominicat_provider_timeouts_total", provider,
                    List.of("request", "body", "body_idle", "content_idle", "queue"));
        }
    }

    private static void assertPhases(List<String> lines, String prefix, List<String> expected, List<String> phases) {
        assertEquals(phases.size(), lines.stream().filter(line -> line.startsWith(prefix)).count(), prefix);
        for (String phase : phases) {
            String label = prefix + "{phase=\"" + phase + "\"} ";
            assertEquals(1, Collections.frequency(lines, label + Collections.frequency(expected, phase)), phase);
        }
    }
}
