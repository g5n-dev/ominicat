package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RuntimeConfigNumbersTest {
    private static final List<String> TIMEOUTS = List.of("idleTimeoutSeconds", "initializationTimeoutSeconds",
            "resetTimeoutSeconds", "drainTimeoutSeconds", "writeTimeoutSeconds");

    @TempDir Path temporary;

    @Test void partialSecondsCannotTruncateADeadlineOrSilentlyDisableIt() {
        for (String name : TIMEOUTS) {
            for (String seconds : List.of("0.8", "-0.1", "5.9", "86400.1", "1.0", "1e1")) {
                reject(name + ": " + seconds);
            }
        }
    }

    @Test void explicitEmptyOrNullSettingsCannotFallBackToTheDefault() {
        for (String name : TIMEOUTS) {
            for (String value : List.of("", "null", "~", "''", "' '", "'null'")) {
                reject(name + ": " + value);
            }
        }
    }

    @Test void duplicateKeysCannotReplaceDeadlinesOrStageOptions() {
        for (String name : TIMEOUTS) reject(name + ": 30\n" + name + ": 1");
        reject("stages:\n  - type: echo\n    options: {timeoutSeconds: '30', timeoutSeconds: '5'}");
        reject("stages:\n  - type: echo\n    type: echo");
    }

    @Test void capacityAndPortAlsoRequireWholeNumbers() {
        for (String name : List.of("port", "queueCapacity", "maxSessions", "maxConnections", "maxFrameBytes")) {
            reject(name + ": 2048.5");
            reject(name + ": null");
        }
    }

    @Test void omissionZeroAndQuotedIntegersKeepTheirMeaningAndPluginsOwnTheirOptions() throws IOException {
        var cfg = load("""
                port: 0
                maxSessions: "26"
                resetTimeoutSeconds: "05"
                writeTimeoutSeconds: 0
                drainTimeoutSeconds: 86400
                stages:
                  - type: echo
                    options: {value: "0.8"}
                  - type: echo
                    options: {value: "0.2"}
                """);
        assertEquals(0, cfg.port());
        assertEquals(52, cfg.maxConnections());
        assertEquals(5, cfg.resetTimeoutSeconds());
        assertEquals(0, cfg.writeTimeoutSeconds());
        assertEquals(86400, cfg.drainTimeoutSeconds());
        assertEquals(0, cfg.initializationTimeoutSeconds());
        assertEquals(60, cfg.idleTimeoutSeconds());
        assertEquals("0.8", cfg.stages().get(0).options().get("value"));
        assertEquals("0.2", cfg.stages().get(1).options().get("value"));
    }

    @Test void concurrentReadersKeepDefaultsAndOverridesInSeparateDocuments() throws Exception {
        var defaults = Files.writeString(temporary.resolve("defaults.yaml"), "port: 0\n");
        var custom = Files.writeString(temporary.resolve("custom.yaml"), "port: 8000\nresetTimeoutSeconds: 45\n");
        var pool = Executors.newFixedThreadPool(4);
        try {
            var reads = new ArrayList<Future<RuntimeConfig>>();
            for (int i = 0; i < 64; i++) {
                var path = i % 2 == 0 ? defaults : custom;
                reads.add(pool.submit(() -> RuntimeConfig.load(path)));
            }
            for (int i = 0; i < reads.size(); i++) {
                var config = reads.get(i).get(5, TimeUnit.SECONDS);
                assertEquals(i % 2 == 0 ? 0 : 8000, config.port());
                assertEquals(i % 2 == 0 ? 0 : 45, config.resetTimeoutSeconds());
            }
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private RuntimeConfig load(String yaml) throws IOException {
        return RuntimeConfig.load(Files.writeString(temporary.resolve("runtime.yaml"), yaml));
    }

    private void reject(String yaml) {
        assertThrows(IOException.class, () -> load(yaml), yaml);
    }
}
