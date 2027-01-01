package io.ominicat.server;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class RuntimeConfigTest {
    @TempDir Path temporary;

    @Test void stagesUseTheSameIdentifiersAsThePluginRegistry() {
        for (String valid : List.of("a", "foo.bar_8-v1", "z".repeat(64))) {
            assertEquals(valid, new RuntimeConfig.Stage(valid, null).type());
        }
        for (String invalid : List.of("", "8", "Foo", "föo", "a ".repeat(2), "a".repeat(65))) {
            assertThrows(IllegalArgumentException.class, () -> new RuntimeConfig.Stage(invalid, null));
        }
        assertThrows(IllegalArgumentException.class, () -> new RuntimeConfig.Stage(null, null));
    }

    @Test void omittedSettingsUseDefaults() throws Exception {
        var config = load("port: 0\n");
        assertEquals(0, config.port());
        assertEquals("127.0.0.1", config.host());
        assertEquals(256, config.queueCapacity());
        assertEquals(512, config.maxConnections());
        assertEquals("echo", config.stages().get(0).type());
    }

    @Test void initializationBudgetIsIndependentAndDefaultsToDisabled() throws Exception {
        assertEquals(0, RuntimeConfig.defaults().initializationTimeoutSeconds());
        assertEquals(0, load("port: 0\n").initializationTimeoutSeconds());
        assertEquals(0, load("initializationTimeoutSeconds: 0\n").initializationTimeoutSeconds());
        assertEquals(86400, load("initializationTimeoutSeconds: 86400\n").initializationTimeoutSeconds());
        assertThrows(IllegalArgumentException.class, () -> load("initializationTimeoutSeconds: -1\n"));
        assertThrows(IllegalArgumentException.class, () -> load("initializationTimeoutSeconds: 86401\n"));
    }

    @Test void resetBudgetIsIndependentAndDefaultsToDisabled() throws Exception {
        assertEquals(0, RuntimeConfig.defaults().resetTimeoutSeconds());
        assertEquals(0, load("port: 0\n").resetTimeoutSeconds());
        assertEquals(0, load("resetTimeoutSeconds: 0\n").resetTimeoutSeconds());
        assertEquals(86400, load("resetTimeoutSeconds: 86400\n").resetTimeoutSeconds());
        assertThrows(IllegalArgumentException.class, () -> load("resetTimeoutSeconds: -1\n"));
        assertThrows(IllegalArgumentException.class, () -> load("resetTimeoutSeconds: 86401\n"));
    }

    @Test void writeBudgetIsIndependentAndDefaultsToDisabled() throws Exception {
        assertEquals(0, RuntimeConfig.defaults().writeTimeoutSeconds());
        assertEquals(0, load("port: 0\n").writeTimeoutSeconds());
        assertEquals(0, load("writeTimeoutSeconds: 0\n").writeTimeoutSeconds());
        assertEquals(86400, load("writeTimeoutSeconds: 86400\n").writeTimeoutSeconds());
        assertThrows(IllegalArgumentException.class, () -> load("writeTimeoutSeconds: -1\n"));
        assertThrows(IllegalArgumentException.class, () -> load("writeTimeoutSeconds: 86401\n"));
    }

    @Test void drainBudgetIsIndependentAndDefaultsToDisabled() throws Exception {
        assertEquals(0, RuntimeConfig.defaults().drainTimeoutSeconds());
        assertEquals(0, load("port: 0\n").drainTimeoutSeconds());
        assertEquals(0, load("drainTimeoutSeconds: 0\n").drainTimeoutSeconds());
        assertEquals(86400, load("drainTimeoutSeconds: 86400\n").drainTimeoutSeconds());
        assertThrows(IllegalArgumentException.class, () -> load("drainTimeoutSeconds: -1\n"));
        assertThrows(IllegalArgumentException.class, () -> load("drainTimeoutSeconds: 86401\n"));
    }

    @Test void yamlAssemblesOrderedPluginStagesAndOptions() throws Exception {
        var config = load("""
                host: 127.0.0.1
                port: 9090
                queueCapacity: 32
                maxSessions: 10
                maxFrameBytes: 2048
                idleTimeoutSeconds: 120
                tokenEnv: OMINICAT_TOKEN
                stages:
                  - type: echo
                    options: {prefix: 'hello '}
                  - type: custom
                """);
        assertEquals(9090, config.port());
        assertEquals(32, config.queueCapacity());
        assertEquals("OMINICAT_TOKEN", config.tokenEnv());
        assertEquals("hello ", config.stages().get(0).options().get("prefix"));
        assertEquals(Map.of(), config.stages().get(1).options());
    }

    @Test void unknownPropertiesFailEarly() {
        assertThrows(Exception.class, () -> load("queueCapcity: 10\n"));
        assertThrows(Exception.class, () -> load("stages:\n  - type: echo\n    typo: true\n"));
        assertThrows(Exception.class, () -> load("port: 0\n---\nport: 8080\n"));
    }

    @Test void explicitInvalidZeroIsNotReplacedByDefault() {
        assertThrows(IllegalArgumentException.class, () -> load("queueCapacity: 0\n"));
        assertThrows(IllegalArgumentException.class, () -> load("maxSessions: 0\n"));
        assertThrows(IllegalArgumentException.class, () -> load("maxConnections: 0\n"));
        assertThrows(IllegalArgumentException.class, () -> load("maxFrameBytes: 0\n"));
        assertThrows(IllegalArgumentException.class, () -> load("idleTimeoutSeconds: 0\n"));
    }

    @Test void rejectsInvalidBoundsAndEmptyPipelines() {
        assertThrows(IllegalArgumentException.class, () -> load("port: 65536\n"));
        assertThrows(IllegalArgumentException.class, () -> load("maxFrameBytes: 99999999\n"));
        assertThrows(IllegalArgumentException.class, () -> load("stages: []\n"));
        assertThrows(IllegalArgumentException.class, () -> new RuntimeConfig.Stage(" ", Map.of()));
    }

    @Test void secretsAreEnvironmentReferences() {
        assertThrows(IllegalArgumentException.class, () -> load("tokenEnv: 'literal secret'\n"));
    }

    @Test void collectionsAreImmutable() {
        var options = new java.util.HashMap<>(Map.of("a", "b"));
        var stages = new java.util.ArrayList<>(List.of(new RuntimeConfig.Stage("echo", options)));
        var config = new RuntimeConfig("127.0.0.1", 0, 1, 1, 1024, 1, null, stages);
        options.put("a", "changed"); stages.clear();
        assertEquals("b", config.stages().get(0).options().get("a"));
        assertThrows(UnsupportedOperationException.class, () -> config.stages().clear());
    }

    private RuntimeConfig load(String yaml) throws Exception {
        Path path = temporary.resolve("runtime.yaml");
        Files.writeString(path, yaml);
        return RuntimeConfig.load(path);
    }
}
