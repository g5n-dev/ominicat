package io.ominicat.conversation;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.EnvelopeProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameEnvelope;
import io.ominicat.core.Pipeline;
import io.ominicat.core.Processor;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PromptResetTest {
    private static final Frame.Control INTERRUPT = new Frame.Control(Frame.Signal.INTERRUPT);
    private static final Frame.Control BOUNDARY = new Frame.Control(Frame.Signal.TURN_END);
    private static final Frame.Transcript PREVIOUS = new Frame.Transcript("previous", "user", 0, 10, true, 1);

    private static Processor prompt() {
        return new PromptTemplateFactory().create(Map.of("template", "{{history}}"));
    }

    @Test void directInterruptRetiresHistoryAndAllowsTheSameIdToBeReused() throws Exception {
        var output = new ArrayList<Frame>();
        try (var stage = prompt()) {
            var pipeline = Pipeline.builder().add(stage).build();
            pipeline.process(PREVIOUS, output::add);
            pipeline.process(BOUNDARY, output::add);
            pipeline.process(PREVIOUS, output::add); // Ordinary boundaries retain deduplication.
            pipeline.process(INTERRUPT, output::add);
            pipeline.process(INTERRUPT, output::add);
            pipeline.process(new Frame.Transcript("replacement", "user", 0, 10, true, 1), output::add);
            assertEquals(List.of(new Frame.Text("user: previous"), BOUNDARY, INTERRUPT, INTERRUPT,
                    new Frame.Text("user: replacement")), output);
        }
    }

    @Test void wrappedInterruptPreservesCausationAndDropsAllSpeakers() throws Exception {
        var output = new ArrayList<Frame>();
        try (var stage = EnvelopeProcessor.wrap(prompt(), () -> "out", () -> 25L)) {
            stage.process(new Frame.Transcript("private", "agent", 0, 3, true, 1), ignored -> {});
            var control = new FrameEnvelope(INTERRUPT, "in", "session", "turn", "correlation", "", 1, 2);
            stage.process(control, output::add);
            stage.process(PREVIOUS, output::add);
            assertEquals(List.of(control.derive(INTERRUPT, "out", 25), new Frame.Text("user: previous")), output);
        }
    }

    @Test void aDownstreamFailureCannotRollBackTheReset() throws Exception {
        try (var stage = prompt()) {
            stage.process(PREVIOUS, ignored -> {});
            var rejection = new IOException("rejected control");
            assertSame(rejection, assertThrows(IOException.class, () -> stage.process(INTERRUPT, frame -> {
                assertSame(INTERRUPT, frame);
                throw rejection;
            })));
            var output = new ArrayList<Frame>();
            stage.process(PREVIOUS, output::add);
            assertEquals(List.of(new Frame.Text("user: previous")), output);
        }
    }

    @Test void directAndWorkerInterruptionLeaveEvaluatorCommitsIntact() throws Exception {
        try (var stage = new ConversationEvaluatorProcessor("user", List.of(), 32)) {
            stage.process(PREVIOUS, ignored -> {});
            var before = stage.snapshot();
            stage.process(INTERRUPT, frame -> assertSame(INTERRUPT, frame));
            stage.onInterrupt();
            assertEquals(before, stage.snapshot());
        }
    }

    @Test void closingARetainedPromptStageReleasesTurnContentAndCachedSnapshot() throws Exception {
        Processor stage = prompt();
        var field = PromptTemplateProcessor.class.getDeclaredField("window");
        assertTrue(field.trySetAccessible());
        var window = (ConversationWindow) field.get(stage);
        stage.process(PREVIOUS, ignored -> {});
        assertEquals(1, window.snapshot().turns().size());
        stage.close();
        stage.close();
        assertTrue(window.snapshot().turns().isEmpty());
        assertTrue(window.add(PREVIOUS));
    }
}
