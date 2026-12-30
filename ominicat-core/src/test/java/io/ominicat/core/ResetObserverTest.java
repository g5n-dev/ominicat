package io.ominicat.core;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class ResetObserverTest {
    private static final Frame OLD = new Frame.Text("old");
    private static final Frame NEW = new Frame.Text("new");

    @Test void existingExecutorMethodReferenceRemainsUnambiguous() throws Exception {
        var called = new CountDownLatch(1);
        var stage = new Processor() {
            @Override public void process(Frame frame, FrameSink next) { fail(); }
            @Override public void onInterrupt() { called.countDown(); }
        };
        try (var tasks = WorkerThreads.executor("reset-caller-", 1);
             var session = Pipeline.builder().add(stage).build().openSession(new SessionOptions(1), ignored -> fail())) {
            ExecutorService executor = tasks;
            executor.submit(session::interrupt).get(3, SECONDS);
            assertTrue(called.await(3, SECONDS));
        }
    }

    @Test void oneNotificationFollowsReleasesAndEveryHookBeforeTheNextInput() throws Exception {
        var order = new ArrayList<String>();
        var ready = new CountDownLatch(1);
        var first = new AsyncProcessor() {
            @Override public void processAsync(Frame frame, AsyncEmitter emitter) {
                if (frame == OLD) {
                    emitter.onCancel(() -> order.add("cancel"));
                    ready.countDown();
                } else {
                    order.add("replacement");
                    emitter.complete();
                }
            }
            @Override public void onInterrupt() { order.add("first"); }
        };
        var last = new Processor() {
            @Override public void process(Frame frame, FrameSink next) { fail("unexpected output"); }
            @Override public void onInterrupt() { order.add("last"); }
        };
        try (var session = Pipeline.builder().add(first).add(last).build()
                .openSession(new SessionOptions(2), ignored -> fail())) {
            assertTrue(session.trySubmit(OLD));
            assertTrue(ready.await(3, SECONDS));
            assertTrue(session.interruptWithResetObserver(() -> order.add("ready")));
            assertTrue(session.trySubmit(NEW));
            session.finish();
            assertFalse(session.interruptWithResetObserver(() -> fail("closed intake must preserve the earlier observer")));
            session.completion().get(3, SECONDS);
            assertEquals(List.of("cancel", "first", "last", "ready", "replacement"), order);
        }
    }

    @Test void supersededResetsCannotNotifyForTheReplacement() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var order = new ArrayList<String>();
        var stage = new Processor() {
            @Override public void process(Frame frame, FrameSink next) { order.add("new"); }
            @Override public void onInterrupt() {
                order.add("reset");
                entered.countDown();
                while (true) {
                    try { assertTrue(release.await(5, SECONDS)); return; }
                    catch (InterruptedException ignored) { /* This hook finishes after supersession. */ }
                }
            }
        };
        try (var session = Pipeline.builder().add(stage).build().openSession(new SessionOptions(1), ignored -> fail())) {
            assertTrue(session.interruptWithResetObserver(() -> order.add("first")));
            assertTrue(entered.await(3, SECONDS));
            for (int i = 0; i < 1000; i++) assertTrue(session.interruptWithResetObserver(() -> order.add("stale")));
            assertTrue(session.interruptWithResetObserver(() -> order.add("latest")));
            assertTrue(session.trySubmit(NEW));
            release.countDown();
            session.finish();
            session.completion().get(3, SECONDS);
            assertEquals(List.of("reset", "reset", "latest", "new"), order);
        } finally { release.countDown(); }
    }

    @Test void observerRunsOutsideTheSessionLockAndMayPreventNewDispatch() throws Exception {
        var inside = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var entered = new AtomicBoolean();
        var cause = new IllegalStateException("deadline");
        try (var session = Pipeline.builder().add((frame, next) -> entered.set(true)).build()
                .openSession(new SessionOptions(1), ignored -> fail())) {
            assertTrue(session.interruptWithResetObserver(() -> {
                inside.countDown();
                try { assertTrue(release.await(5, SECONDS)); }
                catch (InterruptedException unexpected) { throw new AssertionError(unexpected); }
                throw cause;
            }));
            assertTrue(inside.await(3, SECONDS));
            assertTrue(session.trySubmit(NEW));
            assertEquals(1, session.metrics().queueDepth());
            release.countDown();
            var failure = assertThrows(ExecutionException.class, () -> session.completion().get(3, SECONDS));
            assertSame(cause, failure.getCause());
            assertFalse(entered.get());
            assertEquals(1, session.metrics().cancelled());
        } finally { release.countDown(); }
    }

    @Test void anUnobservedInterruptSupersedesANotificationDuringInitialization() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var called = new AtomicBoolean();
        try (var session = PipelineSession.openOnWorker(() -> {
            entered.countDown();
            try { assertTrue(release.await(5, SECONDS)); }
            catch (InterruptedException unexpected) { throw new AssertionError(unexpected); }
            return Pipeline.builder().add((frame, next) -> next.accept(frame)).build();
        }, new SessionOptions(1), ignored -> {})) {
            assertTrue(entered.await(3, SECONDS));
            assertThrows(NullPointerException.class, () -> session.interruptWithResetObserver(null));
            assertTrue(session.interruptWithResetObserver(() -> called.set(true)));
            session.interrupt();
            release.countDown();
            session.finish();
            session.completion().get(3, SECONDS);
            assertFalse(called.get());
        } finally { release.countDown(); }
    }
}
