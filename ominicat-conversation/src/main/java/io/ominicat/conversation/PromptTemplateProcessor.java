package io.ominicat.conversation;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;

/** Converts final input-speaker transcripts into bounded, configurable model prompts. */
public final class PromptTemplateProcessor implements Processor {
    public static final String DEFAULT_TEMPLATE = """
            Role: {{role}}
            Context: {{context}}
            Instruction: {{instruction}}
            Conversation transcript (speaker: text):
            {{history}}
            Continue the conversation after the latest {{speaker}} turn.
            """;

    private final ConversationWindow window;
    private final String inputSpeaker;
    private final PromptTemplate template;

    public PromptTemplateProcessor(String inputSpeaker, String template, String role, String context,
                                   String instruction, int maxTurns, int maxTextChars, int maxPromptChars) {
        if (inputSpeaker == null || inputSpeaker.isBlank()) {
            throw new IllegalArgumentException("inputSpeaker must not be blank");
        }
        if (template == null || template.isBlank()) {
            throw new IllegalArgumentException("template must not be blank");
        }
        if (maxPromptChars < 1 || maxPromptChars > 1_048_576) {
            throw new IllegalArgumentException("maxPromptChars must be between 1 and 1048576");
        }
        if (role == null || context == null || instruction == null) {
            throw new IllegalArgumentException("role, context and instruction must not be null");
        }
        this.template = new PromptTemplate(template, inputSpeaker, role, context, instruction, maxPromptChars);
        this.window = new ConversationWindow(maxTurns, maxTextChars);
        this.inputSpeaker = inputSpeaker;
    }

    @Override
    public void process(Frame frame, FrameSink next) throws Exception {
        if (frame instanceof Frame.Transcript transcript) {
            boolean added = window.add(transcript);
            if (transcript.finalResult() && transcript.speaker().equals(inputSpeaker)) {
                if (added) {
                    next.accept(new Frame.Text(template.render(transcript.text(), window)));
                }
                return;
            }
        } else if (frame instanceof Frame.Control control && control.signal() == Frame.Signal.INTERRUPT) {
            onInterrupt();
        }
        next.accept(frame);
    }

    /** Shared by explicit control frames and the serialized session reset hook. */
    @Override
    public void onInterrupt() {
        window.reset();
    }

    @Override
    public void close() {
        window.reset();
    }
}
