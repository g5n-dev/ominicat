package io.ominicat.server;

import java.nio.file.Path;

/** Parse shipped files without plugin instantiation, provider calls or a listener. */
public final class ConfigurationLoad {
    public static void main(String[] args) throws Exception {
        boolean voice = switch (args[0]) {
            case "demo" -> false;
            case "voice" -> true;
            default -> throw new IllegalArgumentException("unknown configuration");
        };
        var path = Path.of("config", args[0] + ".yaml");
        TransportTrial.run(args[0], 1, 128, 512, index -> {
            RuntimeConfig config = RuntimeConfig.load(path);
            if (voice) {
                check(config.maxSessions() == 32 && config.maxConnections() == 64);
                check(config.idleTimeoutSeconds() == 120 && config.initializationTimeoutSeconds() == 10
                        && config.resetTimeoutSeconds() == 10 && config.writeTimeoutSeconds() == 10
                        && config.drainTimeoutSeconds() == 90);
                check(config.stages().size() == 5 && config.stages().get(4).type().equals("openai-speech"));
                check("10000".equals(config.stages().get(0).options().get("bodyIdleTimeoutMillis")));
            } else {
                check(config.maxSessions() == 256 && config.maxConnections() == 512);
                check(config.idleTimeoutSeconds() == 60 && config.resetTimeoutSeconds() == 0);
                check(config.stages().size() == 1 && config.stages().get(0).type().equals("echo"));
            }
            return System.nanoTime();
        });
    }

    private static void check(boolean value) {
        if (!value) throw new IllegalStateException("unexpected configuration");
    }
}
