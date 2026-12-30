package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class PipelineBuilderTest {
    private static final Frame INPUT = new Frame.Text("frame");

    @Test void stageIdentityAndOrderAreFrozenAtBuildTime() throws Exception {
        var order = new ArrayList<Integer>();
        record Stage(int id, List<Integer> order) implements Processor {
            @Override public void process(Frame input, FrameSink output) throws Exception {
                order.add(id);
                output.accept(input);
            }
            @Override public boolean equals(Object other) { throw new AssertionError("identity only"); }
            @Override public int hashCode() { throw new AssertionError("identity only"); }
        }
        var first = new Stage(0, order);
        var chain = Pipeline.builder().add(first);
        var one = chain.build();
        for (int i = 1; i < 64; i++) chain.add(new Stage(i, order));
        assertThrows(IllegalArgumentException.class, () -> chain.add(first));
        var all = chain.build();
        one.process(INPUT, frame -> assertSame(INPUT, frame));
        assertEquals(List.of(0), order);
        order.clear();
        var values = new ArrayList<Frame>();
        all.process(INPUT, values::add);
        assertEquals(64, order.size());
        for (int i = 0; i < order.size(); i++) assertEquals(i, order.get(i));
        assertEquals(List.of(INPUT), values);
    }

    @Test void appendingAnAsyncStageChangesOnlySubsequentBuilds() throws Exception {
        var calls = new AtomicInteger();
        var builder = Pipeline.builder().add((frame, next) -> {
            calls.incrementAndGet();
            next.accept(frame);
        });
        var direct = builder.build();
        AsyncProcessor operation = (frame, emitter) -> {
            assertTrue(emitter.tryEmit(frame));
            emitter.complete();
        };
        builder.add(operation);
        assertThrows(IllegalArgumentException.class, () -> builder.add(operation));
        var mixed = builder.add((frame, next) -> next.accept(new Frame.Text("resumed"))).build();
        var values = new ArrayList<Frame>();
        assertThrows(IllegalStateException.class, () -> mixed.process(INPUT, values::add));
        assertEquals(0, calls.get());
        direct.process(INPUT, values::add);
        try (var session = mixed.openSession(new SessionOptions(4), values::add)) {
            assertTrue(session.trySubmit(INPUT));
            session.finish();
            session.completion().toCompletableFuture().get(3, SECONDS);
        }
        assertEquals(2, calls.get());
        assertEquals(List.of(INPUT, new Frame.Text("resumed")), values);
    }
}
