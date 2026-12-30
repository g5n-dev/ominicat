package io.ominicat.core.spi;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import io.ominicat.core.Processor;
import io.ominicat.core.WorkerThreads;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class FactoryConcurrencyTest {
    private final PluginRegistry registry = new PluginRegistry();

    @Test void callbacksRunOutsideTheRegistryMonitorAndLegacyCallsCanReenter() {
        registry.register(new ProcessorFactory() {
            @Override public String type() {
                assertFalse(Thread.holdsLock(registry));
                return "outer";
            }
            @Override public Processor create(Map<String, String> options) {
                assertFalse(Thread.holdsLock(registry));
                registry.register(legacy("inner", FactoryConcurrencyTest::echo));
                return registry.create("inner", options);
            }
        });
        assertNotNull(registry.create("outer", Map.of()));
    }

    @Test void aLegacyConstructorAllowsLookupAndOptedInCreationButSerializesOtherLegacyFactories() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        registry.register(legacy("slow", () -> {
            if (calls.incrementAndGet() == 1) {
                entered.countDown();
                await(release);
            }
            return echo();
        }));
        var otherCalls = new AtomicInteger();
        registry.register(legacy("other", () -> {
            otherCalls.incrementAndGet();
            return echo();
        }));
        try (var pool = WorkerThreads.executor("factory-test-", 4)) {
            var slow = pool.submit(() -> registry.create("slow", Map.of()));
            try {
                assertTrue(entered.await(3, SECONDS));
                var attempted = new CountDownLatch(2);
                Future<Processor> same = pool.submit(() -> {
                    attempted.countDown();
                    return registry.create("slow", Map.of());
                });
                Future<Processor> other = pool.submit(() -> {
                    attempted.countDown();
                    return registry.create("other", Map.of());
                });
                assertTrue(attempted.await(3, SECONDS));
                var fast = pool.submit(() -> {
                    registry.register(concurrent("fast", FactoryConcurrencyTest::echo));
                    assertTrue(registry.types().contains("slow"));
                    assertTrue(registry.describe("other", Map.of()).isEmpty());
                    assertThrows(IllegalArgumentException.class, () -> registry.create("missing", Map.of()));
                    return registry.create("fast", Map.of());
                });
                assertNotNull(fast.get(3, SECONDS));
                assertThrows(TimeoutException.class, () -> same.get(100, java.util.concurrent.TimeUnit.MILLISECONDS));
                assertThrows(TimeoutException.class, () -> other.get(100, java.util.concurrent.TimeUnit.MILLISECONDS));
                assertEquals(1, calls.get());
                assertEquals(0, otherCalls.get());
                release.countDown();
                assertNotNull(same.get(3, SECONDS));
                assertNotNull(other.get(3, SECONDS));
            } finally { release.countDown(); }
            assertNotNull(slow.get(3, SECONDS));
            assertEquals(2, calls.get());
            assertEquals(1, otherCalls.get());
        }
    }

    @Test void aRegistryMonitorHeldByACallerCannotBlockNestedLookupFromALegacyCallback() throws Exception {
        var started = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        registry.register(legacy("outer", () -> {
            started.countDown();
            await(proceed);
            assertTrue(registry.types().contains("outer"));
            return registry.create("safe", Map.of());
        }));
        registry.register(concurrent("safe", FactoryConcurrencyTest::echo));
        try (var executor = WorkerThreads.executor("factory-map-", 1)) {
            var result = executor.submit(() -> registry.create("outer", Map.of()));
            assertTrue(started.await(3, SECONDS));
            synchronized (registry) {
                proceed.countDown();
                assertNotNull(result.get(3, SECONDS));
            }
        } finally { proceed.countDown(); }
    }

    @Test void optInAllowsConcurrentCallsOnTheSameInstanceWithIndependentImmutableOptions() throws Exception {
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        registry.register(new ConcurrentProcessorFactory() {
            @Override public String type() { return "safe"; }
            @Override public Processor create(Map<String, String> options) {
                assertFalse(Thread.holdsLock(registry));
                entered.countDown();
                await(release);
                assertThrows(UnsupportedOperationException.class, () -> options.put("key", "mutated"));
                return (frame, next) -> next.accept(new Frame.Text(options.get("key")));
            }
        });
        var first = new HashMap<>(Map.of("key", "first"));
        var second = new HashMap<>(Map.of("key", "second"));
        try (var pool = WorkerThreads.executor("factory-shared-", 2)) {
            var a = pool.submit(() -> registry.create("safe", first));
            var b = pool.submit(() -> registry.create("safe", second));
            try {
                assertTrue(entered.await(3, SECONDS));
                first.clear();
                second.clear();
            } finally { release.countDown(); }
            try (var left = a.get(3, SECONDS); var right = b.get(3, SECONDS)) {
                assertNotSame(left, right);
                var input = new Frame.Text("ignored");
                var output = new java.util.ArrayList<Frame>();
                left.process(input, output::add);
                right.process(input, output::add);
                assertEquals(java.util.List.of(new Frame.Text("first"), new Frame.Text("second")), output);
            }
        }
    }

    @Test void concurrentRegistrationPublishesOneStableWinnerAndLeavesOldListingsUnchanged() throws Exception {
        var before = registry.types();
        var started = new CountDownLatch(8);
        var release = new CountDownLatch(1);
        var winner = new AtomicInteger(-1);
        try (var pool = WorkerThreads.executor("register-", 8)) {
            var results = new java.util.ArrayList<Future<String>>();
            for (int id = 0; id < 8; id++) {
                int owner = id;
                results.add(pool.submit(() -> {
                    started.countDown();
                    await(release);
                    try {
                        registry.register(concurrent("contested", () ->
                                (frame, next) -> next.accept(new Frame.Text(Integer.toString(owner)))));
                        assertTrue(winner.compareAndSet(-1, owner));
                    } catch (IllegalArgumentException duplicate) {
                        assertEquals("duplicate processor type: contested", duplicate.getMessage());
                    }
                    var output = new java.util.ArrayList<Frame>();
                    try (var stage = registry.createInterruptibly("contested", Map.of())) {
                        stage.process(new Frame.Text("input"), output::add);
                    }
                    assertEquals(1, output.size());
                    return ((Frame.Text) output.get(0)).text();
                }));
            }
            try { assertTrue(started.await(3, SECONDS)); }
            finally { release.countDown(); }
            String first = results.get(0).get(3, SECONDS);
            for (var result : results) assertEquals(first, result.get(3, SECONDS));
            assertNotEquals(-1, winner.get());
            assertEquals(Integer.toString(winner.get()), first);
        } finally { release.countDown(); }
        assertFalse(before.contains("contested"));
        assertTrue(registry.types().contains("contested"));
        assertThrows(UnsupportedOperationException.class, () -> before.add("later"));
    }

    @Test void preInterruptedCreationSkipsBothKindsOfCallbackWithoutChangingOrdinaryCreation() throws Exception {
        registry.register(legacy("legacy", FactoryConcurrencyTest::echo));
        registry.register(concurrent("opted", FactoryConcurrencyTest::echo));
        for (String type : java.util.List.of("legacy", "opted")) {
            try {
                Thread.currentThread().interrupt();
                assertThrows(InterruptedException.class, () -> registry.createInterruptibly(type, Map.of()));
                assertFalse(Thread.currentThread().isInterrupted());
                Thread.currentThread().interrupt();
                assertNotNull(registry.create(type, Map.of()));
                assertTrue(Thread.currentThread().isInterrupted());
            } finally { Thread.interrupted(); }
            assertNotNull(registry.createInterruptibly(type, Map.of()));
        }
    }

    @Test void interruptingAWaiterNeverStartsItsFactoryAndLeavesTheOwnerAlone() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var wait = new CountDownLatch(1);
        var calls = new AtomicInteger();
        registry.register(legacy("owner", () -> {
            entered.countDown();
            await(release);
            return echo();
        }));
        registry.register(legacy("queued", () -> {
            calls.incrementAndGet();
            return echo();
        }));
        try (var pool = WorkerThreads.executor("factory-interrupt-", 2)) {
            var first = pool.submit(() -> registry.create("owner", Map.of()));
            try {
                assertTrue(entered.await(3, SECONDS));
                var thread = new java.util.concurrent.atomic.AtomicReference<Thread>();
                var second = pool.submit(() -> {
                    thread.set(Thread.currentThread());
                    wait.countDown();
                    return registry.createInterruptibly("queued", Map.of());
                });
                assertTrue(wait.await(3, SECONDS));
                assertThrows(TimeoutException.class, () -> second.get(100, java.util.concurrent.TimeUnit.MILLISECONDS));
                thread.get().interrupt();
                var error = assertThrows(java.util.concurrent.ExecutionException.class, () -> second.get(3, SECONDS));
                assertInstanceOf(InterruptedException.class, error.getCause());
                assertFalse(first.isDone());
                assertEquals(0, calls.get());
                assertTrue(registry.types().contains("queued"));
            } finally { release.countDown(); }
            assertNotNull(first.get(3, SECONDS));
            assertNotNull(registry.createInterruptibly("queued", Map.of()));
            assertEquals(1, calls.get());
        }
    }

    @Test void aThrowingLegacyCallbackReleasesTheLockAndKeepsUnknownTypePrecedence() throws Exception {
        var fault = new IllegalStateException("synthetic");
        registry.register(legacy("fails", () -> { throw fault; }));
        assertSame(fault, assertThrows(IllegalStateException.class, () -> registry.create("fails", Map.of())));
        try (var pool = WorkerThreads.executor("factory-retry-", 1)) {
            assertNotNull(pool.submit(() -> registry.register(legacy("after", FactoryConcurrencyTest::echo))
                    .create("after", Map.of())).get(3, SECONDS));
        }
        assertThrows(IllegalArgumentException.class, () -> registry.create("unknown", null));
        assertThrows(NullPointerException.class, () -> registry.create("after", null));
    }

    private static void await(CountDownLatch gate) {
        try { assertTrue(gate.await(8, SECONDS)); }
        catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
    }

    private static Processor echo() { return (frame, next) -> next.accept(frame); }

    private static ProcessorFactory legacy(String type, Supplier<Processor> create) {
        return new ProcessorFactory() {
            @Override public String type() { return type; }
            @Override public Processor create(Map<String, String> options) { return create.get(); }
        };
    }

    private static ConcurrentProcessorFactory concurrent(String type, Supplier<Processor> create) {
        return new ConcurrentProcessorFactory() {
            @Override public String type() { return type; }
            @Override public Processor create(Map<String, String> options) { return create.get(); }
        };
    }
}
