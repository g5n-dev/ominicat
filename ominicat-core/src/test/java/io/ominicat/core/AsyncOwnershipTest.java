package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(20)
class AsyncOwnershipTest {
    private static final Frame.Text INPUT = new Frame.Text("message");

    @Test void outOfOrderCompletionsFreeSlotsAndPreserveRegistrationOrderForTheRest() throws Exception {
        var stage = new Stage();
        var random = new Random(318952L);
        try (var session = open(stage, 64)) {
            List<Integer> expectedReleases = new ArrayList<>();
            for (int round = 0; round < 24; round++) {
                var callbacks = new ArrayList<AsyncEmitter>();
                var indices = new ArrayList<Integer>();
                for (int i = 0; i < 64; i++) {
                    callbacks.add(stage.register(session));
                    indices.add(i);
                }
                Collections.shuffle(indices, random);
                var completed = indices.subList(0, 32);
                for (int i : completed) {
                    callbacks.get(i).complete();
                    callbacks.get(i).complete();
                }
                for (int i = 0; i < 32; i++) callbacks.add(stage.register(session));
                session.interrupt();
                assertTrue(stage.reset.tryAcquire(3, SECONDS));
                for (int i = 0; i < callbacks.size(); i++) {
                    if (!completed.contains(i)) expectedReleases.add(round * 96 + i);
                    var callback = callbacks.get(i);
                    assertEquals(!completed.contains(i), callback.isCancelled());
                    assertFalse(callback.tryEmit(INPUT));
                    callback.complete();
                    assertDetached(callback);
                }
                assertEquals(expectedReleases, stage.releases);
            }
            session.finish();
            session.completion().get(3, SECONDS);
        }
    }

    @Test void callbacksKeepOnlyTheWeakOwnerAfterTheirGenerationIsDetached() throws Exception {
        var first = new Stage();
        var second = new Stage();
        try (var left = open(first, 2); var right = open(second, 2)) {
            var a = first.register(left);
            var b = first.register(left);
            var c = second.register(right);
            assertSame(owner(a), owner(b));
            assertNotSame(owner(a), owner(c));
            a.complete();
            assertDetached(a);
            assertSame(left, owner(b).get());
            left.interrupt();
            assertTrue(first.reset.tryAcquire(3, SECONDS));
            assertSame(left, owner(first.register(left)).get());
            assertFalse(c.isCancelled());
            assertSame(right, owner(c).get());
            c.complete();
            right.finish();
            right.completion().get(3, SECONDS);
            left.interrupt();
            assertTrue(first.reset.tryAcquire(3, SECONDS));
            left.finish();
            left.completion().get(3, SECONDS);
            assertEquals(List.of(1, 2), first.releases);
            assertTrue(second.releases.isEmpty());
        }
    }

    @Test void cancellationChecksAndRetiredCallbacksDoNotWaitForAnUnrelatedLockHolder() throws Exception {
        var stage = new Stage();
        try (var session = open(stage, 2); var caller = WorkerThreads.executor("late-callback-", 1)) {
            var completed = stage.register(session);
            var cancelled = stage.register(session);
            completed.complete();
            session.interrupt();
            assertTrue(stage.reset.tryAcquire(3, SECONDS));
            var current = stage.register(session);
            var lock = sessionLock(session);
            lock.lock();
            try {
                caller.submit(() -> {
                    assertFalse(completed.isCancelled());
                    assertTrue(cancelled.isCancelled());
                    assertFalse(current.isCancelled());
                    for (var handle : List.of(completed, cancelled, current)) {
                        assertThrows(IllegalStateException.class, () -> handle.onCancel(() -> fail()));
                    }
                    for (var old : List.of(completed, cancelled)) {
                        assertFalse(old.tryEmit(INPUT));
                        old.complete();
                        old.fail(new IllegalStateException("late"));
                    }
                }).get(2, SECONDS);
            } finally { lock.unlock(); }
            assertEquals(2, session.metrics().rejected());
            assertFalse(current.isCancelled());
            current.complete();
            session.finish();
            session.completion().get(3, SECONDS);
            assertEquals(List.of(1), stage.releases);
        }
    }

    private static ReentrantLock sessionLock(PipelineSession session) throws Exception {
        var field = PipelineSession.class.getDeclaredField("lock");
        assertTrue(field.trySetAccessible());
        return (ReentrantLock) field.get(session);
    }

    enum Registration { BEFORE_CALLBACK, AFTER_ACTION }

    @ParameterizedTest @EnumSource(Registration.class)
    void interruptAtEachRegistrationBoundaryStillFencesTheOldTurn(Registration point) throws Exception {
        var reached = new CompletableFuture<Thread>();
        var proceed = new CompletableFuture<Void>();
        Runnable pause = () -> {
            reached.complete(Thread.currentThread());
            proceed.join();
        };
        var events = new ArrayList<String>();
        Processor source = (frame, next) -> {
            if (frame == INPUT && point == Registration.BEFORE_CALLBACK) pause.run();
            next.accept(frame);
        };
        var stage = new AsyncProcessor() {
            @Override public void processAsync(Frame frame, AsyncEmitter emitter) {
                if (frame == INPUT) {
                    events.add("old");
                    if (point == Registration.AFTER_ACTION) pause.run();
                    emitter.onCancel(() -> events.add("release"));
                } else {
                    assertTrue(emitter.tryEmit(frame));
                    emitter.complete();
                }
            }
            @Override public void onInterrupt() { events.add("reset"); }
        };
        var pipeline = Pipeline.builder().add(source).add(stage).build();
        try (var session = pipeline.openSession(new SessionOptions(2), frame -> events.add(((Frame.Text) frame).text()))) {
            assertTrue(session.trySubmit(INPUT));
            var worker = reached.get(3, SECONDS);
            var lock = sessionLock(session);
            lock.lock();
            try {
                proceed.complete(null);
                // The worker waits to register a callback or to finish a dispatch
                // after publishing its action. Interrupt at that exact lock boundary.
                long started = System.nanoTime();
                while (!lock.hasQueuedThread(worker)) {
                    assertTrue(System.nanoTime() - started < SECONDS.toNanos(3), "worker missed the boundary");
                    Thread.sleep(1);
                }
                session.interrupt();
                assertTrue(session.trySubmit(new Frame.Text("next")));
            } finally { lock.unlock(); }
            session.finish();
            session.completion().get(3, SECONDS);
            assertEquals(point == Registration.BEFORE_CALLBACK ? List.of("reset", "next")
                    : List.of("old", "release", "reset", "next"), events);
        } finally { proceed.complete(null); }
    }

    @ParameterizedTest @ValueSource(ints = {8192, 8193, 8194, 65536})
    void idleOpenSessionDropsPeakActionStorageAfterCompletionOrInterrupt(int capacity) throws Exception {
        var callbacks = new AsyncEmitter[capacity];
        var ready = new Semaphore(0);
        var reset = new Semaphore(0);
        var releases = new java.util.concurrent.atomic.AtomicInteger();
        var processor = new AsyncProcessor() {
            private int index;

            @Override public void processAsync(Frame frame, AsyncEmitter emitter) {
                emitter.onCancel(releases::incrementAndGet);
                callbacks[index++] = emitter;
                if (index == capacity) {
                    index = 0;
                    ready.release();
                }
            }

            @Override public void onInterrupt() { reset.release(); }
        };
        try (var session = Pipeline.builder().add(processor).build()
                .openSession(new SessionOptions(capacity), frame -> fail())) {
            for (int round = 0; round < 2; round++) {
                for (int i = 0; i < capacity; i++) assertTrue(session.trySubmit(INPUT));
                assertTrue(ready.tryAcquire(3, SECONDS));
                if (round == 0) {
                    for (var handle : callbacks) handle.complete();
                    assertEquals(0, releases.get());
                } else {
                    session.interrupt();
                    assertTrue(reset.tryAcquire(3, SECONDS));
                    assertEquals(capacity, releases.get());
                }
                var operations = PipelineSession.class.getDeclaredField("operations");
                assertTrue(operations.trySetAccessible());
                var owner = operations.get(session);
                var actions = owner.getClass().getDeclaredField("releases");
                assertTrue(actions.trySetAccessible());
                // Normal completion retires the newest action directly. Interruption
                // first publishes it in the table so the worker can close it in order.
                int peak = round == 0 ? capacity - 1 : capacity;
                assertEquals(peak > 8192 ? 0 : 8192, ((CancellationActions) actions.get(owner)).slots());
                for (String name : List.of("latest", "latestAction")) {
                    var field = owner.getClass().getDeclaredField(name);
                    assertTrue(field.trySetAccessible());
                    assertNull(field.get(owner), name);
                }
                for (var handle : callbacks) assertEquals(round == 1, handle.isCancelled());
            }
            session.finish();
            session.completion().get(3, SECONDS);
        }
    }

    private static WeakReference<?> owner(AsyncEmitter emitter) throws Exception {
        var field = emitter.getClass().getDeclaredField("owner");
        assertTrue(field.trySetAccessible());
        return assertInstanceOf(WeakReference.class, field.get(emitter));
    }

    private static void assertDetached(AsyncEmitter emitter) throws Exception {
        for (var field : emitter.getClass().getDeclaredFields()) {
            if (field.getType().isPrimitive() || field.getType().isEnum() || field.getType() == WeakReference.class) continue;
            assertTrue(field.trySetAccessible());
            Object value = field.get(emitter);
            if (value != null && field.getName().equals("active")) {
                assertTrue(emitter.isCancelled());
                // A cancelled callback can retain its detached generation.
                // That object must have no remaining references of its own.
                for (var member : value.getClass().getDeclaredFields()) {
                    if (member.getType().isPrimitive()) continue;
                    assertTrue(member.trySetAccessible());
                    assertNull(member.get(value), member.getName());
                }
            } else assertNull(value, field.getName());
        }
    }

    private static PipelineSession open(Stage stage, int capacity) {
        return Pipeline.builder().add(stage).build().openSession(new SessionOptions(capacity),
                frame -> fail("retired output"));
    }

    private static final class Stage implements AsyncProcessor {
        private final ArrayBlockingQueue<AsyncEmitter> ready = new ArrayBlockingQueue<>(1);
        private final List<Integer> releases = new ArrayList<>();
        private final Semaphore reset = new Semaphore(0);
        private int registrations;

        @Override public void processAsync(Frame frame, AsyncEmitter emitter) {
            int index = registrations++;
            emitter.onCancel(() -> releases.add(index));
            ready.add(emitter);
        }

        @Override public void onInterrupt() { reset.release(); }

        AsyncEmitter register(PipelineSession session) throws InterruptedException {
            assertTrue(session.trySubmit(INPUT));
            var callback = ready.poll(3, SECONDS);
            assertNotNull(callback);
            return callback;
        }
    }
}
