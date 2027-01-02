package io.ominicat.benchmarks;

import io.ominicat.conversation.ConversationMetrics;
import io.ominicat.conversation.EvaluationFrame;
import io.ominicat.conversation.Evidence;
import io.ominicat.conversation.RuleResult;
import io.ominicat.conversation.flow.StepFlowProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameEnvelope;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/** Compare complete output JSON for bundled records and a third-party decimal control. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class ResultEncodingProbe {
    @Param({"step", "small", "wide", "wrapped", "dense", "foreign"})
    public String scenario;
    @Param({"tree", "direct"}) public String mode;
    private Frame input;
    private MethodHandle writer;
    private String expected;

    public record External(BigDecimal value) implements Frame { }

    @Setup(Level.Trial) public void open() throws Throwable {
        Class<?> codec = Class.forName("io.ominicat.server.FrameCodec");
        DeploymentProbe.verify(ResultEncodingProbe.class, codec);
        DeploymentProbe.verify(ResultEncodingProbe.class, EvaluationFrame.class);
        input = switch (scenario) {
            case "step" -> new StepFlowProcessor.StepEvent("v1", "pickup", 7, false);
            case "small" -> report(3, 2);
            case "wide" -> report(66, 2);
            case "wrapped" -> new FrameEnvelope(report(66, 2), "a", "s", "t", "r", "", 1, 2, 3);
            case "dense" -> report(129, 129);
            case "foreign" -> new External(new BigDecimal("42.300"));
            default -> throw new IllegalArgumentException(scenario);
        };
        MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(codec, MethodHandles.lookup());
        Object normal = codec.getConstructor().newInstance();
        var encode = lookup.findVirtual(codec, "encode", MethodType.methodType(String.class, Frame.class));
        expected = (String) encode.bindTo(normal).invokeExact(input);
        Object target = normal;
        if (mode.equals("direct")) {
            Class<?> bundled = Class.forName("io.ominicat.server.BundledFrames");
            DeploymentProbe.verify(ResultEncodingProbe.class, bundled);
            var factory = MethodHandles.privateLookupIn(bundled, MethodHandles.lookup())
                    .findStatic(bundled, "codec", MethodType.methodType(codec));
            target = factory.invoke();
        }
        writer = encode.bindTo(target);
    }

    private static EvaluationFrame report(int count, int matching) {
        return report(count, matching, "Please check the order. 今天可以取件吗？🎵");
    }

    static Frame wireFixture(String name) {
        String simple = "A short phrase including the support policy.";
        String chinese = "订单信息可以查询，明天中午想送过去，您看可以吗？".repeat(7);
        return switch (name) {
            case "step" -> new StepFlowProcessor.StepEvent("v1", "pickup", 7, false);
            case "small" -> report(3, 2, simple);
            case "sparse" -> report(66, 0, simple);
            case "wide" -> report(66, 2, simple);
            case "wrapped" -> new FrameEnvelope(report(66, 2, simple), "a", "s", "t", "r", "", 1, 2, 3);
            case "chinese" -> report(66, 2, chinese);
            case "equal", "pairs", "near", "distinct", "tight-distinct" -> evidenceRows(name, chinese);
            case "mixed" -> report(129, 129, "Please check the order. 今天可以取件吗？🎵".repeat(5));
            case "emoji" -> report(66, 2, chinese + "🧭");
            case "dense", "reject" -> report(129, 129, simple);
            case "dense-zh", "reject-zh", "tight-zh" -> report(129, 129, chinese);
            case "foreign" -> new External(new BigDecimal("42.300"));
            case "text" -> new Frame.Text("Ready");
            case "speech" -> new Frame.Audio(java.nio.ByteBuffer.allocate(960), 24000, 1, "speech", 240);
            default -> throw new IllegalArgumentException(name);
        };
    }

    /** Separate equal records from equal references, near misses and unrelated arrays. */
    private static EvaluationFrame evidenceRows(String mode, String text) {
        var results = new ArrayList<RuleResult>();
        for (int i = 0; i < 129; i++) {
            var items = new ArrayList<Evidence>();
            for (int j = 0; j < 8; j++) {
                int group = switch (mode) {
                    case "equal" -> 0;
                    case "pairs" -> i / 2;
                    case "near" -> j == 7 ? i : 0;
                    case "distinct", "tight-distinct" -> i;
                    default -> throw new IllegalArgumentException("unknown evidence layout");
                };
                long start = 100L * group + 10L * j;
                items.add(new Evidence("agent", start, start + 8, text + " " + group,
                        "s-" + group + "-" + j, "support"));
            }
            results.add(new RuleResult("r-" + i, RuleResult.Status.PASS, 1.0, "Policy check " + i, items));
        }
        return new EvaluationFrame("agent", 1.0, results,
                new ConversationMetrics(20000, 16000, 4000, Map.of("agent", 16000L)), 2000, 0);
    }

    private static EvaluationFrame report(int count, int matching, String excerpt) {
        List<Evidence> evidence = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            evidence.add(new Evidence("agent", 10L * i, 10L * i + 8,
                    excerpt, "s-" + i, "support"));
        }
        List<RuleResult> rules = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            rules.add(new RuleResult("r-" + i, RuleResult.Status.PASS, 1.0, "Policy check " + i,
                    i < matching ? evidence : List.of()));
        }
        var metrics = new ConversationMetrics(99998, 80000, 19998, Map.of("agent", 40000L, "caller", 40000L));
        return new EvaluationFrame("agent", 1.0, rules, metrics, 10000, 7);
    }

    @Benchmark public String encode() throws Throwable {
        String json = (String) writer.invokeExact(input);
        if (!expected.equals(json)) throw new IllegalStateException("wire output changed");
        return json;
    }
}
