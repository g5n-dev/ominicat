package io.ominicat.server;

import io.ominicat.conversation.EvaluationFrame;
import io.ominicat.conversation.flow.StepFlowProcessor;
import java.util.Set;

/** The application binds only the bundled results tested for byte-equivalent encoding. */
final class BundledFrames {
    private BundledFrames() {}

    static FrameCodec codec() {
        return new FrameCodec(Set.of(EvaluationFrame.class, StepFlowProcessor.StepEvent.class));
    }
}
