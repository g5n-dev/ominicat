package io.ominicat.server;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameEnvelope;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;

/** Explicit wire protocol: no Java class names or polymorphic deserialization from clients. */
public final class FrameCodec {
    static final int MAX_STRING_LENGTH = 16 * 1024 * 1024;
    private final ObjectMapper mapper = new ObjectMapper(JsonFactory.builder()
            // NUL bytes in a text frame must not opt a message into UTF-16 or UTF-32.
            .disable(JsonFactory.Feature.CHARSET_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(16).maxStringLength(MAX_STRING_LENGTH).maxNumberLength(24).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    @FunctionalInterface
    interface ResultSize {
        /** Initial buffer capacity, or OVERSIZE only when even a lower bound exceeds the limit. */
        int estimate(Frame payload, int limit);
    }

    private final Map<Class<? extends Frame>, ResultSize> directResults;

    /** Keep the public codec independent of installed plugins. */
    public FrameCodec() { this(Map.of(), Map.of()); }

    FrameCodec(Map<Class<? extends Frame>, ResultSize> directResults, Map<Class<?>, Class<?>> mixins) {
        if (!mixins.isEmpty()) mapper.setMixIns(mixins);
        this.directResults = Map.copyOf(directResults);
    }

    int resultCapacity(Frame payload, int limit) {
        ResultSize size = directResults.get(payload.getClass());
        return size == null ? JsonBytes.FALLBACK : size.estimate(payload, limit);
    }

    public Frame decode(String json) throws JsonProcessingException {
        JsonNode node = mapper.readTree(json);
        return decode(node, true);
    }

    Frame decodeAscii(InputStream input) throws IOException {
        return decode(mapper.readTree(input), true);
    }

    Frame decodeAscii(InputStream input, UnaryOperator<JsonParser> decorate) throws IOException {
        try (var parser = mapper.createParser(input)) {
            return decode(mapper.readTree(decorate.apply(parser)), true);
        }
    }

    private Frame decode(JsonNode node, boolean allowEnvelope) {
        if (node == null || !node.isObject()) throw new IllegalArgumentException("frame must be an object");
        String type = text(node, "type");
        return switch (type) {
            case "text" -> new Frame.Text(text(node, "text"));
            case "audio", "image" -> media(type, node, bytes(node));
            case "transcript" -> transcript(node);
            case "envelope" -> {
                if (!allowEnvelope) throw new IllegalArgumentException("nested envelopes are not supported");
                long ingest = longValue(node, "ingestTimeNanos");
                yield new FrameEnvelope(decode(node.get("frame"), false), text(node, "id"), text(node, "sessionId"),
                        text(node, "turnId"), text(node, "correlationId"), optionalText(node, "causationId", ""),
                        longValue(node, "originTimeNanos"), ingest, optionalLong(node, "emitTimeNanos", ingest));
            }
            case "failure" -> new Frame.Failure(text(node, "code"), bool(node, "retryable"), text(node, "scope"),
                    text(node, "nodeId"), text(node, "message"));
            case "cancel" -> new Frame.Cancel(text(node, "reason"),
                    Frame.CancelScope.valueOf(text(node, "scope").toUpperCase(Locale.ROOT)), text(node, "targetId"));
            case "interrupt" -> new Frame.Control(Frame.Signal.INTERRUPT);
            case "start" -> new Frame.Control(Frame.Signal.START);
            case "end" -> new Frame.Control(Frame.Signal.END);
            case "turn_end" -> new Frame.Control(Frame.Signal.TURN_END);
            default -> throw new IllegalArgumentException("unknown frame type");
        };
    }

    public String encode(Frame frame) throws JsonProcessingException {
        return mapper.writeValueAsString(outbound(frame));
    }

    void writeResult(Writer output, Frame frame) throws IOException {
        mapper.writeValue(output, outbound(frame));
    }

    void writeUtf8(OutputStream output, Frame frame) throws IOException {
        mapper.writeValue(output, outbound(frame));
    }

    // Keep a single property order for the public String API and the wire writer.
    // The buffer is a fresh read-only view owned by one serialization.
    @JsonPropertyOrder({"type", "data", "sampleRate", "channels", "streamId", "startSample"})
    private record Audio(String type, @JsonSerialize(using = MediaBytes.class) ByteBuffer data,
                         int sampleRate, int channels, String streamId, long startSample) { }

    @JsonPropertyOrder({"type", "data", "mimeType"})
    private record Image(String type, @JsonSerialize(using = MediaBytes.class) ByteBuffer data, String mimeType) { }

    @JsonPropertyOrder({"type", "id", "sessionId", "turnId", "correlationId", "causationId",
            "originTimeNanos", "ingestTimeNanos", "emitTimeNanos", "frame"})
    private record Envelope(String type, String id, String sessionId, String turnId, String correlationId,
                            String causationId, long originTimeNanos, long ingestTimeNanos, long emitTimeNanos,
                            Object frame) { }

    @JsonPropertyOrder({"type", "text", "speaker", "startMillis", "endMillis", "finalResult", "confidence",
            "segmentId", "revision", "role"})
    private record Transcript(String type,
                              @JsonSerialize(using = MediaOutput.StringField.class) String text,
                              @JsonSerialize(using = MediaOutput.StringField.class) String speaker,
                              long startMillis, long endMillis, boolean finalResult, double confidence,
                              @JsonSerialize(using = MediaOutput.StringField.class) String segmentId,
                              long revision,
                              @JsonSerialize(using = MediaOutput.StringField.class) String role) { }

    @JsonPropertyOrder({"type", "data"})
    private record Result(String type, Frame data) { }

    private Object outbound(Frame frame) {
        if (frame instanceof Frame.Transcript t) {
            return new Transcript("transcript", t.text(), t.speaker(), t.startMillis(), t.endMillis(),
                    t.finalResult(), t.confidence(), t.segmentId(), t.revision(), t.role());
        }
        if (frame instanceof Frame.Audio value) {
            return new Audio("audio", value.data(), value.sampleRate(), value.channels(),
                    value.streamId(), value.startSample());
        }
        if (frame instanceof Frame.Image image) return new Image("image", image.data(), image.mimeType());
        if (frame instanceof FrameEnvelope e) {
            return new Envelope("envelope", e.id(), e.sessionId(), e.turnId(), e.correlationId(), e.causationId(),
                    e.originTimeNanos(), e.ingestTimeNanos(), e.emitTimeNanos(), outbound(e.frame()));
        }
        // Generic plugins can depend on tree normalization, including decimal scale.
        if (directResults.containsKey(frame.getClass())) return new Result(frame.getClass().getSimpleName(), frame);
        ObjectNode node = mapper.createObjectNode();
        if (frame instanceof Frame.Text value) {
            node.put("type", "text").put("text", value.text());
        } else if (frame instanceof Frame.Control value) {
            node.put("type", value.signal().name().toLowerCase(Locale.ROOT));
        } else if (frame instanceof Frame.Failure value) {
            node.put("type", "failure").put("code", value.code()).put("retryable", value.retryable())
                    .put("scope", value.scope()).put("nodeId", value.nodeId()).put("message", value.message());
        } else if (frame instanceof Frame.Cancel value) {
            node.put("type", "cancel").put("reason", value.reason())
                    .put("scope", value.scope().name().toLowerCase(Locale.ROOT)).put("targetId", value.targetId());
        } else {
            node.put("type", frame.getClass().getSimpleName());
            node.set("data", mapper.valueToTree(frame));
        }
        return node;
    }

    public String error(String code, String message) {
        ObjectNode node = mapper.createObjectNode().put("type", "error").put("code", code).put("message", message);
        return node.toString();
    }

    private static String text(JsonNode node, String name) {
        JsonNode value = node.get(name);
        if (value == null || !value.isTextual()) throw new IllegalArgumentException(name + " must be a string");
        return value.textValue();
    }

    private static Frame.Transcript transcript(JsonNode node) {
        String speaker = text(node, "speaker");
        long start = longValue(node, "startMillis"), end = longValue(node, "endMillis");
        return new Frame.Transcript(text(node, "text"), speaker, start, end, bool(node, "finalResult"), number(node, "confidence"),
                optionalText(node, "segmentId", speaker + ":" + start + "-" + end), optionalLong(node, "revision", 0), optionalText(node, "role", speaker));
    }

    private static String optionalText(JsonNode node, String name, String fallback) {
        return node.has(name) ? text(node, name) : fallback;
    }

    private static long optionalLong(JsonNode node, String name, long fallback) {
        return node.has(name) ? longValue(node, name) : fallback;
    }

    private static long longValue(JsonNode node, String name) {
        JsonNode value = node.get(name);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) throw new IllegalArgumentException(name + " must be an integer");
        return value.longValue();
    }

    private static int integer(JsonNode node, String name) {
        long value = longValue(node, name);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) throw new IllegalArgumentException(name + " is out of range");
        return (int) value;
    }

    private static boolean bool(JsonNode node, String name) {
        JsonNode value = node.get(name);
        if (value == null || !value.isBoolean()) throw new IllegalArgumentException(name + " must be a boolean");
        return value.booleanValue();
    }

    private static double number(JsonNode node, String name) {
        JsonNode value = node.get(name);
        if (value == null || !value.isNumber()) throw new IllegalArgumentException(name + " must be a number");
        return value.doubleValue();
    }

    /** The transport has separated a complete, unescaped data field from the object. */
    Frame decodeMedia(String metadata, ByteBuffer encoded) throws JsonProcessingException {
        JsonNode node = mapper.readTree(metadata);
        return media(text(node, "type"), node, Base64.getDecoder().decode(encoded));
    }

    private static Frame media(String type, JsonNode node, ByteBuffer decoded) {
        return switch (type) {
            case "audio" -> new Frame.Audio(decoded, integer(node, "sampleRate"), integer(node, "channels"),
                    optionalText(node, "streamId", "default"), optionalLong(node, "startSample", -1));
            case "image" -> new Frame.Image(decoded, text(node, "mimeType"));
            default -> throw new IllegalArgumentException("expected audio or image");
        };
    }

    private static ByteBuffer bytes(JsonNode node) {
        return ByteBuffer.wrap(Base64.getDecoder().decode(text(node, "data")));
    }
}
