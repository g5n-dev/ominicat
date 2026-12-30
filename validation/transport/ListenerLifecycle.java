package io.ominicat.server;

import io.ominicat.core.spi.PluginRegistry;
import java.util.List;
import java.util.Map;

/** Two startup milestones, with no HTTP requests, client sessions or model services. */
public final class ListenerLifecycle {
    private ListenerLifecycle() {}

    public static void main(String[] args) throws Exception {
        String host = switch (args[0]) {
            case "loopback" -> "127.0.0.1";
            case "wildcard" -> "0.0.0.0";
            default -> throw new IllegalArgumentException("unknown listener");
        };
        var config = new RuntimeConfig(host, 0, 8, 1, 4096, 60, null,
                List.of(new RuntimeConfig.Stage("echo", Map.of())));
        var registry = new PluginRegistry();
        TransportTrial.run(args[0], 2, 64, 192, index -> {
            long ready;
            var server = new OminiCatServer(config, registry);
            try (server) {
                server.start();
                if (server.port() <= 0) throw new AssertionError("missing listener port");
                ready = System.nanoTime();
            }
            TransportTrial.awaitRelease(server);
            return ready;
        });
    }
}
