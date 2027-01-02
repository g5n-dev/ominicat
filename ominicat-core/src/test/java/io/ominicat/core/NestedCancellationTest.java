package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** A synchronous upstream sink can still be in scope when the async processor calls it again. */
@Timeout(15)
class NestedCancellationTest {
    enum Parent {
        EARLY("outer", "inner"),
        AFTER_CHILD("outer", "inner"),
        AFTER_INTERRUPT("inner", "outer"),
        NO_ACTION("inner"),
        COMPLETE_FIRST("inner"),
        COMPLETE_AFTER("inner"),
        CHILD_COMPLETE("outer");

        final List<String> expected;

        Parent(String... expected) { this.expected = List.of(expected); }
    }

    private final List<String> released = new ArrayList<>();
    private final CountDownLatch registered = new CountDownLatch(1);
    private FrameSink forwarding;
    private PipelineSession live;

    private void forward(Frame frame, FrameSink sink) throws Exception {
        forwarding = sink;
        try { sink.accept(frame); }
        finally { forwarding = null; }
    }

    @ParameterizedTest @EnumSource(Parent.class)
    void nestedCallbacksKeepHandleOrderAndAppendLateActions(Parent variant) throws Exception {
        AsyncProcessor processor = (frame, emitter) -> {
            String name = ((Frame.Text) frame).text();
            AutoCloseable action = () -> released.add(name);
            if (name.equals("inner")) {
                emitter.onCancel(action);
                if (variant == Parent.CHILD_COMPLETE) emitter.complete();
                return;
            }
            if (variant == Parent.EARLY) emitter.onCancel(action);
            forwarding.accept(new Frame.Text("inner"));
            if (variant == Parent.AFTER_INTERRUPT) live.interrupt();
            if (variant == Parent.COMPLETE_FIRST) emitter.complete();
            if (variant != Parent.EARLY && variant != Parent.NO_ACTION) emitter.onCancel(action);
            if (variant == Parent.COMPLETE_AFTER) emitter.complete();
            registered.countDown();
        };
        var pipeline = Pipeline.builder().add(this::forward).add(processor).build();
        try (var session = pipeline.openSession(new SessionOptions(2), out -> fail())) {
            live = session;
            assertTrue(session.trySubmit(new Frame.Text("outer")));
            assertTrue(registered.await(3, SECONDS));
            if (variant != Parent.AFTER_INTERRUPT) session.interrupt();
            session.finish();
            session.completion().get(3, SECONDS);
            assertEquals(variant.expected, released);
        }
    }
}
