package io.ominicat.providers;

import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.Processor;
import io.ominicat.core.WorkerThreads;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * One serial worker for one configured HTTP stage. Only a local input that can
 * neither block on a provider nor emit output may run directly while the worker is idle.
 */
final class QueuedProvider implements AsyncProcessor {
    private final Processor provider;
    private final int capacity;
    private final QueueDeadline waiting;
    private final Class<? extends Frame> local;
    // The session worker is the only submitter. The serial provider worker
    // publishes its last access to the provider before local processing resumes.
    private long sent;
    private volatile long finished;
    // Only the session worker creates or retires the queue. A reset joins
    // the old worker before touching provider state or starting another.
    private WorkerThreads.TaskExecutor requests;
    private boolean closed;
    // Used by the serial provider worker. Reset only after that worker has stopped.
    private boolean skipped;

    static Processor wrap(Processor provider, Map<String, String> options) {
        return wrap(provider, options, null);
    }

    static Processor wrap(Processor provider, Map<String, String> options, Class<? extends Frame> local) {
        int capacity = Options.integer(options, "providerQueueCapacity", 0, 0, 1024);
        int wait = Options.integer(options, "providerQueueTimeoutMillis", 0, 0, 300_000);
        if (capacity == 0 && wait > 0) {
            throw new IllegalArgumentException("providerQueueTimeoutMillis requires a positive providerQueueCapacity");
        }
        return capacity == 0 ? provider : new QueuedProvider(provider, capacity, wait, local);
    }

    QueuedProvider(Processor provider, int capacity, int waitMillis) {
        this(provider, capacity, waitMillis, null);
    }

    private QueuedProvider(Processor provider, int capacity, int waitMillis, Class<? extends Frame> local) {
        this.local = local;
        waiting = waitMillis == 0 ? null : new QueueDeadline(TimeUnit.MILLISECONDS.toNanos(waitMillis));
        this.provider = provider;
        this.capacity = capacity;
    }

    @Override public void processAsync(Frame frame, AsyncEmitter output) {
        if (closed) throw new IllegalStateException("provider processor is closed");
        if (local != null && local.isInstance(frame) && sent == finished) {
            deliver(frame, output);
            return;
        }
        if (requests == null) requests = WorkerThreads.executor("ominicat-provider-", 1, capacity);
        var deadline = waiting == null ? null : waiting.register(output);
        boolean submitted = false;
        try {
            var task = new FutureTask<Void>(() -> {
                if (deadline != null) {
                    // The timer may have claimed an earlier frame but not yet
                    // invalidated the generation. Never send around that gap.
                    if (skipped) {
                        deadline.cancel();
                        return;
                    }
                    if (!deadline.begin()) {
                        skipped = true;
                        return;
                    }
                }
                deliver(frame, output);
                if (local != null) finished++;
            }, null);
            output.onCancel(() -> {
                if (deadline != null) deadline.cancel();
                task.cancel(true);
            });
            if (!output.isCancelled()) {
                requests.execute(task);
                if (local != null) sent++;
                submitted = true;
            }
        } finally {
            // A full executor or failed cancellation registration retains no timer.
            if (!submitted && deadline != null) deadline.cancel();
        }
    }

    private void deliver(Frame frame, AsyncEmitter output) {
        if (output.isCancelled()) return;
        try {
            provider.process(frame, result -> {
                if (!output.tryEmit(result)) throw new RejectedExecutionException("provider callback rejected");
            });
            output.complete();
        } catch (Throwable failure) {
            // The session ignores failure from an already invalidated generation.
            output.fail(failure);
        }
    }

    private void join() {
        if (requests == null) return;
        // Cancellation actions have already interrupted the HTTP operation
        // and cancelled any queued tasks. Never reset a running processor.
        requests.close();
        requests = null;
        skipped = false;
        // Cancelled tasks may never have started. The old worker has joined.
        if (local != null) sent = finished = 0;
    }

    @Override public void onInterrupt() throws Exception {
        if (closed) return;
        join();
        provider.onInterrupt();
    }

    @Override public void close() throws Exception {
        if (closed) return;
        closed = true;
        join();
        provider.close();
    }
}
