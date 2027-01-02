package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Future;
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

    @Test void appendedStagesCannotChangeEarlierSnapshotsDuringConcurrentFirstUse() throws Exception {
        var builder = Pipeline.builder();
        var snapshots = new ArrayList<Pipeline>();
        for (int i = 0; i <= 65; i++) {
            snapshots.add(builder.build());
            int index = i;
            builder.add((input, next) -> {
                assertEquals(Integer.toString(index), ((Frame.Text) input).text());
                next.accept(new Frame.Text(Integer.toString(index + 1)));
            });
        }
        builder.add((AsyncProcessor) (input, next) -> next.complete());
        assertThrows(IllegalStateException.class, () -> builder.build().process(INPUT, ignored -> fail()));

        // Cross both exact and partial array sizes. Use only stateless stages.
        var together = new CyclicBarrier(4);
        try (var pool = WorkerThreads.executor("builder-read-", 4)) {
            var checks = new ArrayList<Future<?>>();
            for (int caller = 0; caller < 4; caller++) {
                checks.add(pool.submit(() -> {
                    for (int size = 0; size < snapshots.size(); size++) {
                        var values = new ArrayList<Frame>();
                        together.await(5, SECONDS);
                        snapshots.get(size).process(new Frame.Text("0"), values::add);
                        assertEquals(List.of(new Frame.Text(Integer.toString(size))), values);
                    }
                    return null;
                }));
            }
            for (var check : checks) check.get(7, SECONDS);
        }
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
