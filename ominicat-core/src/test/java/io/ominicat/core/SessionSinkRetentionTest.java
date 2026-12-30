package io.ominicat.core;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.lang.management.ManagementFactory;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Retaining a retired synchronous session sink must not retain the session's owned graph. */
@Timeout(20)
class SessionSinkRetentionTest {
    private record Referent(String label, WeakReference<?> reference) { }
    private record Retired(List<FrameSink> handles, List<Referent> references) { }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sessionSinksDetachAllReferenceFieldsAfterReturn(boolean mixed) throws Exception {
        Retired retired = terminatedSession(mixed);
        for (FrameSink handle : retired.handles()) {
            assertRetired(handle);
            // Deterministic ownership oracle complements the GC probe below.
            int referenceFields = 0;
            for (Field field : handle.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                referenceFields++;
                assertTrue(field.trySetAccessible());
                assertNull(field.get(handle), "retired session sink still owns " + field.getName());
            }
            assertTrue(referenceFields > 0, "fixture did not retain an invocation boundary");
        }
        Reference.reachabilityFence(retired.handles());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void retainedSessionSinksDoNotPinTerminatedGraphs(boolean mixed) throws Exception {
        assumeFalse(ManagementFactory.getRuntimeMXBean().getInputArguments().contains("-XX:+DisableExplicitGC"));
        Retired retired = terminatedSession(mixed);
        for (int attempt = 0; attempt < 40 && hasLiveReferent(retired); attempt++) {
            System.gc();
            Thread.sleep(15);
        }
        for (Referent referent : retired.references()) {
            assertNull(referent.reference().get(), referent.label() + " retained by a retired sink");
        }
        for (FrameSink handle : retired.handles()) assertRetired(handle);
        Reference.reachabilityFence(retired.handles());
    }

    private static Retired terminatedSession(boolean mixed) throws Exception {
        Object firstState = new byte[1024 * 1024];
        Object downstreamState = new byte[1024 * 1024];
        Object asyncState = new byte[1024 * 1024];
        Object outputState = new byte[1024 * 1024];
        List<FrameSink> captured = new ArrayList<>();
        AtomicReference<Thread> worker = new AtomicReference<>();
        AtomicInteger outputs = new AtomicInteger();
        Processor first = (frame, next) -> {
            Reference.reachabilityFence(firstState);
            worker.set(Thread.currentThread());
            captured.add(next);
            next.accept(frame);
        };
        Processor downstream = (frame, next) -> {
            Reference.reachabilityFence(downstreamState);
            captured.add(next);
            next.accept(frame);
        };
        AsyncProcessor async = (frame, emitter) -> {
            Reference.reachabilityFence(asyncState);
            assertTrue(emitter.tryEmit(frame));
            emitter.complete();
        };
        Pipeline.Builder builder = Pipeline.builder().add(first);
        if (mixed) builder.add(async);
        Pipeline pipeline = builder.add(downstream).build();
        FrameSink output = frame -> {
            Reference.reachabilityFence(outputState);
            outputs.incrementAndGet();
        };
        Frame input = new Frame.Audio(ByteBuffer.allocate(1024 * 1024), 16_000, 1);
        PipelineSession session = pipeline.openSession(new SessionOptions(4), output);
        try {
            assertTrue(session.trySubmit(input));
            session.finish();
            session.completion().get(3, TimeUnit.SECONDS);
        } finally { session.close(); }
        assertEquals(1, outputs.get());
        assertEquals(2, captured.size(), "retain both ingress and post-async continuation invocation sinks");
        Thread owner = worker.getAndSet(null);
        assertNotNull(owner);
        // completion is a logical cleanup barrier, so independently join the owned worker
        // before checking its reachability instead of assuming completion implies thread exit.
        owner.join(2_000);
        assertFalse(owner.isAlive());
        List<Referent> references = new ArrayList<>(List.of(
                new Referent("session", new WeakReference<>(session)),
                new Referent("pipeline", new WeakReference<>(pipeline)),
                new Referent("first processor", new WeakReference<>(first)),
                new Referent("first processor state", new WeakReference<>(firstState)),
                new Referent("downstream processor", new WeakReference<>(downstream)),
                new Referent("downstream processor state", new WeakReference<>(downstreamState)),
                new Referent("output sink", new WeakReference<>(output)),
                new Referent("output state", new WeakReference<>(outputState)),
                new Referent("input media frame", new WeakReference<>(input)),
                new Referent("owner thread", new WeakReference<>(owner))));
        if (mixed) {
            references.add(new Referent("async processor", new WeakReference<>(async)));
            references.add(new Referent("async processor state", new WeakReference<>(asyncState)));
        }
        return new Retired(List.copyOf(captured), List.copyOf(references));
    }

    private static boolean hasLiveReferent(Retired retired) {
        return retired.references().stream().anyMatch(referent -> referent.reference().get() != null);
    }

    private static void assertRetired(FrameSink handle) {
        for (Frame frame : new Frame[]{new Frame.Text("late"), null}) {
            IllegalStateException error = assertThrows(IllegalStateException.class, () -> handle.accept(frame));
            assertEquals("synchronous sink is no longer valid after process returns", error.getMessage());
        }
    }
}
