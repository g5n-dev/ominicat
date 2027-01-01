package io.ominicat.providers;

import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.Processor;
import io.ominicat.core.WorkerThreads;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;

/**
 * One serial worker for one configured HTTP stage. All frames, including boundaries and
 * passthrough data, take the same route so they cannot overtake an HTTP response.
 */
final class QueuedProvider implements AsyncProcessor {
    private final Processor provider;
    private final int capacity;
    // Only the session worker creates or retires the queue. A reset joins
    // the old worker before touching provider state or starting another.
    private WorkerThreads.TaskExecutor requests;
    private boolean closed;

    static Processor wrap(Processor provider, Map<String, String> options) {
        int capacity = Options.integer(options, "providerQueueCapacity", 0, 0, 1024);
        return capacity == 0 ? provider : new QueuedProvider(provider, capacity);
    }

    QueuedProvider(Processor provider, int capacity) {
        this.provider = provider;
        this.capacity = capacity;
    }

    @Override public void processAsync(Frame frame, AsyncEmitter output) {
        if (closed) throw new IllegalStateException("provider processor is closed");
        if (requests == null) requests = WorkerThreads.executor("ominicat-provider-", 1, capacity);
        var task = new FutureTask<Void>(() -> deliver(frame, output), null);
        output.onCancel(() -> task.cancel(true));
        if (!output.isCancelled()) requests.execute(task);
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
