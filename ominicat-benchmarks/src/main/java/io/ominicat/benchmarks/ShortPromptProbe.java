package io.ominicat.benchmarks;

import io.ominicat.conversation.PromptTemplateProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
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
import org.openjdk.jmh.annotations.TearDown;

/** Prompt construction and moving short windows. The text contains a literal placeholder. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class ShortPromptProbe implements FrameSink {
    private static final String TEXT = "订单 #18 可以查吗？📦 $1 {{history}}";
    private static final String INSTRUCTION = "Give a concise response to the latest turn.";
    private static final String LINE = "user: " + TEXT;
    private static final String ROLE = "assistant";
    private static final int LIMIT = 16;

    @Param({"fresh-voice", "fresh-latest", "fresh-multiple", "voice", "latest", "multiple", "eight", "transcript"})
    public String scenario;
    private PromptTemplateProcessor processor;
    private boolean fresh;
    private String template;
    private String expected;
    private Frame received;
    private long sequence;

    @Setup(Level.Trial) public void setup() throws Exception {
        DeploymentProbe.verify(ShortPromptProbe.class, PromptTemplateProcessor.class);
        fresh = scenario.startsWith("fresh-");
        String history = LINE + ("\n" + LINE).repeat(fresh ? 0 : LIMIT - 1);
        switch (scenario) {
            case "voice", "fresh-voice" -> {
                template = PromptTemplateProcessor.DEFAULT_TEMPLATE;
                expected = "Role: assistant\nContext: \nInstruction: " + INSTRUCTION
                        + "\nConversation transcript (speaker: text):\n" + history
                        + "\nContinue the conversation after the latest user turn.\n";
            }
            case "latest", "fresh-latest" -> {
                template = "{{role}}/{{context}}/{{speaker}} {{transcript}} [{{instruction}}]";
                expected = "assistant//user " + TEXT + " [" + INSTRUCTION + "]";
            }
            case "eight" -> {
                template = "[{{history}}]".repeat(8);
                expected = ("[" + history + "]").repeat(8);
            }
            case "fresh-multiple", "multiple" -> {
                template = "{{transcript}}/{{speaker}}/{{history}}\n{{history}}/{{transcript}}";
                expected = TEXT + "/user/" + history + "\n" + history + "/" + TEXT;
            }
            case "transcript" -> {
                template = "{{transcript}}";
                expected = TEXT;
            }
            default -> throw new IllegalArgumentException(scenario);
        }
        if (!fresh) {
            processor = create();
            for (int i = 0; i < LIMIT; i++) processor.process(input(), ignored -> { });
        }
        render();
    }

    private PromptTemplateProcessor create() {
        return new PromptTemplateProcessor("user", template, ROLE, "", INSTRUCTION, LIMIT, 8192, 65_536);
    }

    private Frame input() {
        long index = sequence++;
        return new Frame.Transcript(TEXT, "user", index, index + 1, true, 1.0, "segment-" + index, 0, "user");
    }

    @Benchmark public Frame render() throws Exception {
        received = null;
        if (fresh) {
            try (var stage = create()) { stage.process(input(), this); }
        } else {
            processor.process(input(), this);
        }
        if (received == null) throw new IllegalStateException("missing prompt");
        return received;
    }

    @Override public void accept(Frame frame) {
        if (received != null || !(frame instanceof Frame.Text text) || !expected.equals(text.text())) {
            throw new IllegalStateException("unexpected prompt");
        }
        received = frame;
    }

    @TearDown(Level.Trial) public void close() {
        if (processor != null) processor.close();
    }
}
