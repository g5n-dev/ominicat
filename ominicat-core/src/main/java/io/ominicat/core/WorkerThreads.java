package io.ominicat.core;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RunnableFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Java 17-compatible worker creation. Java 21+ automatically uses the public
 * virtual-thread factory when available; Java 17 uses named daemon platform
 * threads. Reflection is confined to capability discovery, not frame dispatch.
 */
public final class WorkerThreads {
    private static final AtomicLong THREAD_IDS = new AtomicLong();
    private static final VirtualSupport VIRTUAL = discoverVirtualSupport();
    private WorkerThreads() { }

    /** Create named workers using the available runtime's preferred thread backend. */
    public static ThreadFactory factory(String prefix) {
        String checked = prefix(prefix);
        if (VIRTUAL == null) return platformFactory(checked);
        return task -> {
            Thread thread = VIRTUAL.factory().newThread(Objects.requireNonNull(task, "task"));
            thread.setName(checked + THREAD_IDS.getAndIncrement());
            return thread;
        };
    }

    /** Create named daemon platform threads, including on virtual-thread-capable runtimes. */
    public static ThreadFactory platformFactory(String prefix) {
        String checked = prefix(prefix);
        return task -> {
            Thread thread = new Thread(Objects.requireNonNull(task, "task"), checked + THREAD_IDS.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
    }

    /** Create an unstarted preferred-backend worker. */
    public static Thread unstarted(String prefix, Runnable task) { return factory(prefix).newThread(task); }

    /** Create and start a preferred-backend worker. */
    public static Thread start(String prefix, Runnable task) {
        Thread thread = unstarted(prefix, task);
        thread.start();
        return thread;
    }

    /** Whether Java 21's non-preview public virtual-thread factory is available. */
    public static boolean virtualThreadsAvailable() { return VIRTUAL != null; }

    /** Inspect a thread without statically linking to Java 21's Thread API. */
    public static boolean isVirtual(Thread thread) {
        Objects.requireNonNull(thread, "thread");
        if (VIRTUAL == null) return false;
        try { return (Boolean) VIRTUAL.isVirtual().invoke(thread); }
        catch (ReflectiveOperationException failure) { throw reflectionFailure("inspect worker thread", failure); }
    }

    /** Create a closeable bounded executor with a queue equal to the parallelism limit. */
    public static TaskExecutor executor(String prefix, int parallelism) {
        return executor(prefix, parallelism, parallelism);
    }

    /**
     * Create a fixed-parallelism, bounded-queue executor. Saturation rejects with
     * RejectedExecutionException. Limits apply on both platform and virtual backends.
     * Cancelled direct submissions are reclaimed before rejecting a full queue.
     * A timed Future.get alone does not cancel work. External wrappers retain their
     * own delivery semantics.
     */
    public static TaskExecutor executor(String prefix, int parallelism, int queueCapacity) {
        if (parallelism < 1) throw new IllegalArgumentException("parallelism must be positive");
        if (queueCapacity < 1) throw new IllegalArgumentException("queueCapacity must be positive");
        return new TaskExecutor(parallelism, queueCapacity, factory(prefix));
    }

    /**
     * ExecutorService with a Java 17 try-with-resources boundary. Close drains accepted
     * tasks; interruption cancels outstanding tasks, waits for cooperative termination,
     * and restores the closing thread's interrupt status. Uncooperative tasks can delay close.
     */
    public static final class TaskExecutor extends AbstractExecutorService implements AutoCloseable {
        private final ThreadPoolExecutor delegate;
        private final SubmissionQueue queue;
        private TaskExecutor(int parallelism, int queueCapacity, ThreadFactory factory) {
            queue = new SubmissionQueue(queueCapacity);
            delegate = new ThreadPoolExecutor(parallelism, parallelism, 0L, TimeUnit.MILLISECONDS,
                    queue, factory, new ThreadPoolExecutor.AbortPolicy());
        }
        @Override protected <T> RunnableFuture<T> newTaskFor(Callable<T> task) {
            return queue.future(task);
        }
        @Override protected <T> RunnableFuture<T> newTaskFor(Runnable task, T value) {
            return queue.future(Executors.callable(task, value));
        }
        @Override public void execute(Runnable task) { delegate.execute(task); }
        // For owned execute() tasks that must relinquish their bounded slots on cancellation.
        void removeQueued(Runnable task) { delegate.remove(task); }
        @Override public void shutdown() { delegate.shutdown(); }
        @Override public List<Runnable> shutdownNow() {
            List<Runnable> discarded = delegate.shutdownNow();
            // Cancel only our directly submitted tasks. Cancelling an external
            // ExecutorCompletionService wrapper would report its unrun inner task
            // as completed, violating that service's completion-queue contract.
            for (Runnable task : discarded) if (task instanceof SubmittedTask<?> submitted) submitted.cancel(false);
            return discarded;
        }
        @Override public boolean isShutdown() { return delegate.isShutdown(); }
        @Override public boolean isTerminated() { return delegate.isTerminated(); }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
            return delegate.awaitTermination(timeout, unit);
        }
        @Override public void close() {
            shutdown();
            boolean interrupted = false;
            try {
                while (!isTerminated()) {
                    try { awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS); }
                    catch (InterruptedException interruption) { interrupted = true; shutdownNow(); }
                }
            } finally { if (interrupted) Thread.currentThread().interrupt(); }
        }
    }

    /**
     * Coalesce cancellations into one bounded sweep on pressure. Removing each
     * task from the array on cancellation could make a timed batch quadratic.
     */
    private static final class SubmissionQueue extends ArrayBlockingQueue<Runnable> {
        private static final long serialVersionUID = 1L;
        // For short queues, bound the scan directly and keep the normal future
        // layout. Larger queues use one shared hint to avoid scans on every rejection.
        private static final int DIRECT_SCAN_LIMIT = 128;
        private final AtomicBoolean cancelled;

        SubmissionQueue(int capacity) {
            super(capacity);
            cancelled = capacity > DIRECT_SCAN_LIMIT ? new AtomicBoolean() : null;
        }

        <T> SubmittedTask<T> future(Callable<T> task) {
            return cancelled == null ? new SubmittedTask<>(task) : new TrackedTask<>(task, cancelled);
        }

        @Override public boolean offer(Runnable next) {
            if (super.offer(next)) return true;
            // Other full-queue submitters wait for the sweep before retrying.
            synchronized (this) {
                if (cancelled == null || cancelled.getAndSet(false)) {
                    removeIf(task -> task instanceof SubmittedTask<?> submitted && submitted.isCancelled());
                }
                return super.offer(next);
            }
        }
    }

    private static class SubmittedTask<T> extends FutureTask<T> {
        SubmittedTask(Callable<T> task) { super(task); }
    }

    private static final class TrackedTask<T> extends SubmittedTask<T> {
        // A retained future can keep this small signal, never the pool or queue.
        private final AtomicBoolean cancelled;
        TrackedTask(Callable<T> task, AtomicBoolean cancelled) {
            super(task);
            this.cancelled = cancelled;
        }
        @Override protected void done() {
            if (isCancelled()) cancelled.set(true);
        }
    }

    private static String prefix(String prefix) {
        Objects.requireNonNull(prefix, "prefix");
        if (prefix.isBlank() || prefix.length() > 128) throw new IllegalArgumentException("worker prefix must contain 1..128 characters");
        return prefix;
    }

    private record VirtualSupport(ThreadFactory factory, Method isVirtual) { }
    private static VirtualSupport discoverVirtualSupport() {
        if (Runtime.version().feature() < 21) return null;
        try {
            Object builder = Thread.class.getMethod("ofVirtual").invoke(null);
            Class<?> builderType = Class.forName("java.lang.Thread$Builder");
            ThreadFactory factory = (ThreadFactory) builderType.getMethod("factory").invoke(builder);
            return new VirtualSupport(factory, Thread.class.getMethod("isVirtual"));
        } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException unavailable) {
            return null;
        } catch (InvocationTargetException failure) { throw reflectionFailure("create virtual worker factory", failure); }
    }

    private static IllegalStateException reflectionFailure(String action, ReflectiveOperationException failure) {
        Throwable cause = failure instanceof InvocationTargetException invocation ? invocation.getCause() : failure;
        if (cause instanceof Error error) throw error;
        return new IllegalStateException("Unable to " + action, cause);
    }
}
