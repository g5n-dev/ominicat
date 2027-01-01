package io.ominicat.server;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.ominicat.core.spi.ProcessorFactory;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Validated, declarative server and per-connection pipeline configuration. */
public record RuntimeConfig(
        String host, int port, int queueCapacity, int maxSessions, int maxFrameBytes,
        int idleTimeoutSeconds, String tokenEnv, List<Stage> stages, int maxConnections, int drainTimeoutSeconds,
        int initializationTimeoutSeconds, int resetTimeoutSeconds, int writeTimeoutSeconds) {

    /** Previously configured sessions have no individual write deadline. */
    public RuntimeConfig(String host, int port, int queueCapacity, int maxSessions, int maxFrameBytes,
                         int idleTimeoutSeconds, String tokenEnv, List<Stage> stages, int maxConnections,
                         int drainTimeoutSeconds, int initializationTimeoutSeconds, int resetTimeoutSeconds) {
        this(host, port, queueCapacity, maxSessions, maxFrameBytes, idleTimeoutSeconds, tokenEnv, stages,
                maxConnections, drainTimeoutSeconds, initializationTimeoutSeconds, resetTimeoutSeconds, 0);
    }


    public RuntimeConfig(String host, int port, int queueCapacity, int maxSessions, int maxFrameBytes,
                         int idleTimeoutSeconds, String tokenEnv, List<Stage> stages, int maxConnections,
                         int drainTimeoutSeconds, int initializationTimeoutSeconds) {
        this(host, port, queueCapacity, maxSessions, maxFrameBytes, idleTimeoutSeconds, tokenEnv, stages,
                maxConnections, drainTimeoutSeconds, initializationTimeoutSeconds, 0);
    }
    /** Retain the original construction policy for the existing drain-aware constructor. */
    public RuntimeConfig(String host, int port, int queueCapacity, int maxSessions, int maxFrameBytes,
                         int idleTimeoutSeconds, String tokenEnv, List<Stage> stages, int maxConnections,
                         int drainTimeoutSeconds) {
        this(host, port, queueCapacity, maxSessions, maxFrameBytes, idleTimeoutSeconds, tokenEnv, stages,
                maxConnections, drainTimeoutSeconds, 0);
    }

    /** Preserve the existing transport limits and unlimited graceful drain by default. */
    public RuntimeConfig(String host, int port, int queueCapacity, int maxSessions, int maxFrameBytes,
                         int idleTimeoutSeconds, String tokenEnv, List<Stage> stages, int maxConnections) {
        this(host, port, queueCapacity, maxSessions, maxFrameBytes, idleTimeoutSeconds, tokenEnv,
                stages, maxConnections, 0);
    }

    /** Source-compatible constructor with finite transport admission derived from session capacity. */
    public RuntimeConfig(String host, int port, int queueCapacity, int maxSessions, int maxFrameBytes,
                         int idleTimeoutSeconds, String tokenEnv, List<Stage> stages) {
        this(host, port, queueCapacity, maxSessions, maxFrameBytes, idleTimeoutSeconds, tokenEnv,
                stages, defaultConnections(maxSessions));
    }

    private static int defaultConnections(int sessions) {
        return (int) Math.max(32, Math.min(1_000_000L, 2L * sessions));
    }
    public RuntimeConfig {
        Objects.requireNonNull(host, "host");
        if (host.isBlank()) throw new IllegalArgumentException("host must not be blank");
        if (port < 0 || port > 65535) throw new IllegalArgumentException("port must be 0..65535");
        if (queueCapacity < 1 || queueCapacity > 65_536) throw new IllegalArgumentException("queueCapacity must be 1..65536");
        if (maxSessions < 1 || maxSessions > 100_000) throw new IllegalArgumentException("maxSessions must be 1..100000");
        if (maxConnections < 1 || maxConnections > 1_000_000) throw new IllegalArgumentException("maxConnections must be 1..1000000");
        if (maxFrameBytes < 1024 || maxFrameBytes > 16 * 1024 * 1024) throw new IllegalArgumentException("maxFrameBytes must be 1024..16777216");
        requireSeconds("idleTimeoutSeconds", idleTimeoutSeconds, 1);
        requireSeconds("drainTimeoutSeconds", drainTimeoutSeconds, 0);
        requireSeconds("initializationTimeoutSeconds", initializationTimeoutSeconds, 0);
        requireSeconds("resetTimeoutSeconds", resetTimeoutSeconds, 0);
        requireSeconds("writeTimeoutSeconds", writeTimeoutSeconds, 0);
        if (tokenEnv != null && !tokenEnv.matches("[A-Za-z_][A-Za-z0-9_]*")) throw new IllegalArgumentException("tokenEnv must name an environment variable");
        stages = List.copyOf(Objects.requireNonNull(stages, "stages"));
        if (stages.isEmpty() || stages.size() > 64) throw new IllegalArgumentException("stages must contain 1..64 processors");
    }

    private static void requireSeconds(String field, int value, int minimum) {
        if (value < minimum || value > 86400) {
            throw new IllegalArgumentException(field + " must be " + minimum + "..86400");
        }
    }

    /** Port zero asks the operating system to select an available port. */
    public static RuntimeConfig defaults() {
        return new RuntimeConfig("127.0.0.1", 8080, 256, 256, 1_048_576, 60, null,
                List.of(new Stage("echo", Map.of())));
    }

    /** Loads YAML, rejects unknown properties, and applies defaults for omitted settings. */
    public static RuntimeConfig load(Path path) throws IOException {
        Document document = Document.READER.readValue(path.toFile());
        if (document == null) throw new IllegalArgumentException("Configuration must be a YAML object");
        RuntimeConfig defaults = defaults();
        int sessions = document.maxSessions == null ? defaults.maxSessions : document.maxSessions;
        return new RuntimeConfig(
                document.host == null ? defaults.host : document.host,
                document.port == null ? defaults.port : document.port,
                document.queueCapacity == null ? defaults.queueCapacity : document.queueCapacity,
                sessions,
                document.maxFrameBytes == null ? defaults.maxFrameBytes : document.maxFrameBytes,
                document.idleTimeoutSeconds == null ? defaults.idleTimeoutSeconds : document.idleTimeoutSeconds,
                document.tokenEnv,
                document.stages == null ? defaults.stages : document.stages,
                document.maxConnections == null ? defaultConnections(sessions) : document.maxConnections,
                document.drainTimeoutSeconds == null ? defaults.drainTimeoutSeconds : document.drainTimeoutSeconds,
                document.initializationTimeoutSeconds == null
                        ? defaults.initializationTimeoutSeconds : document.initializationTimeoutSeconds,
                document.resetTimeoutSeconds == null ? defaults.resetTimeoutSeconds : document.resetTimeoutSeconds,
                document.writeTimeoutSeconds == null ? defaults.writeTimeoutSeconds : document.writeTimeoutSeconds);
    }

    /** A plugin type and its own validated, string-valued options. */
    public record Stage(String type, Map<String, String> options) {
        public Stage {
            if (!ProcessorFactory.isValidType(type)) throw new IllegalArgumentException("stage type must be a valid plugin identifier");
            options = options == null ? Map.of() : Map.copyOf(options);
        }
    }

    /** Jackson input DTO keeps missing values distinct from invalid explicit zero values. */
    public static final class Document {
        // Initialized only on YAML input. The reader is immutable and each read creates a new document.
        private static final ObjectReader READER = reader();

        private static ObjectReader reader() {
            var mapper = new ObjectMapper(new YAMLFactory());
            mapper.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            mapper.enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
            mapper.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
            // Truncating a fractional timeout to zero silently disables the deadline.
            mapper.disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
            mapper.configOverride(Integer.class).setSetterInfo(JsonSetter.Value.forValueNulls(Nulls.FAIL));
            return mapper.readerFor(Document.class);
        }

        public String host;
        public Integer port;
        public Integer queueCapacity;
        public Integer maxSessions;
        public Integer maxConnections;
        public Integer maxFrameBytes;
        public Integer idleTimeoutSeconds;
        public Integer drainTimeoutSeconds;
        public Integer initializationTimeoutSeconds;
        public Integer resetTimeoutSeconds;
        public Integer writeTimeoutSeconds;
        public String tokenEnv;
        public List<Stage> stages;
    }
}
