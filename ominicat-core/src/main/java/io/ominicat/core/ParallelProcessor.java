package io.ominicat.core;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Run named branches concurrently and join in declaration order. No branch output
 * is emitted until all branches succeed; each branch has a strict frame-buffer
 * bound. A branch failure or deadline cancels sibling tasks. Cancellation remains
 * cooperative, so stages must honor interruption. Per-branch locks serialize
 * process, interruption reset, and cleanup even when a stage stops slowly. Branches
 * reset before reuse after an unsuccessful fork or reset. Recovery and processing
 * share the next call's deadline. Branches use the synchronous Processor contract.
 * Callback-based AsyncProcessor branches need independent sessions.
 */
public final class ParallelProcessor implements Processor {
    /** A named, privately owned processor instance. */
    public record Branch(String name, Processor processor) {
        public Branch {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(processor, "processor");
            if (!name.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
                throw new IllegalArgumentException("invalid branch name: " + name);
            }
        }
    }
    private static final Frame[] EMPTY = new Frame[0];
    private record Owned(Branch branch, ReentrantLock lock) { }

    private final List<Owned> branches;
    private final long timeoutNanos;
    private final int maximumFrames;
    private final WorkerThreads.TaskExecutor executor;
    private final AtomicBoolean closed = new AtomicBoolean();
    // A reset that began earlier must never acknowledge a later failure.
    private final AtomicReference<Object> pendingReset = new AtomicReference<>();

    /**
     * @param branches ordered branches (1..64); names and processor identities must be unique
     * @param timeout one shared deadline for the entire fork, including scheduling
     * @param maxBufferedFramesPerBranch maximum emitted frames retained from each branch
     */
    public ParallelProcessor(List<Branch> branches, Duration timeout, int maxBufferedFramesPerBranch) {
        Objects.requireNonNull(branches, "branches");
        Objects.requireNonNull(timeout, "timeout");
        if (branches.isEmpty() || branches.size() > 64) throw new IllegalArgumentException("branch count must be in 1..64");
        if (timeout.isNegative() || timeout.isZero()) throw new IllegalArgumentException("timeout must be positive");
        if (maxBufferedFramesPerBranch < 1 || maxBufferedFramesPerBranch > 1_000_000) {
            throw new IllegalArgumentException("maxBufferedFramesPerBranch must be in 1..1000000");
        }
        long nanos;
        try { nanos = timeout.toNanos(); }
        catch (ArithmeticException overflow) { nanos = Long.MAX_VALUE; }
        timeoutNanos = nanos;
        maximumFrames = maxBufferedFramesPerBranch;
        var names = new HashSet<String>();
        var identities = new IdentityHashMap<Processor, Boolean>();
        var owned = new ArrayList<Owned>();
        for (Branch branch : branches) {
            Objects.requireNonNull(branch, "branch");
            if (branch.processor() instanceof AsyncProcessor) {
                throw new IllegalArgumentException("parallel branches require synchronous processors; use independent sessions for AsyncProcessor");
            }
            if (!names.add(branch.name())) throw new IllegalArgumentException("duplicate branch name: " + branch.name());
            if (identities.put(branch.processor(), Boolean.TRUE) != null) {
                throw new IllegalArgumentException("branches must own distinct processor instances");
            }
            owned.add(new Owned(branch, new ReentrantLock()));
        }
        this.branches = List.copyOf(owned);
        executor = WorkerThreads.executor("ominicat-branch-", branches.size());
    }

    @Override public void process(Frame frame, FrameSink next) throws Exception {
        Objects.requireNonNull(frame, "frame");
        Objects.requireNonNull(next, "next");
        if (closed.get()) throw new IllegalStateException("parallel processor is closed");
        long started = System.nanoTime();
        Object reset = pendingReset.get();
        List<BranchTask> tasks;
        try {
            if (reset != null) {
                // The expired caller never waits for cleanup. Finish every reset
                // before any sibling can consume a frame from the replacement turn.
                fork(null, started);
                pendingReset.compareAndSet(reset, null);
            }
            tasks = fork(frame, started);
        } catch (Exception | Error failure) {
            // A sibling may have advanced its state before the join failed.
            // Include adapter-specific failures without inspecting their types.
            pendingReset.set(new Object());
            throw failure;
        }
        // Downstream waits have their own policy and cannot invalidate a successful fork.
        for (BranchTask task : tasks) deliver(task.get(), next);
    }

    private void deliver(Frame[] output, FrameSink next) throws Exception {
        Thread caller = Thread.currentThread();
        for (Frame frame : output) {
            if (closed.get()) throw new CancellationException("parallel processor closed during join");
            if (caller.isInterrupted()) throw new InterruptedException("parallel join interrupted");
            next.accept(frame);
        }
    }

    // A null frame is an internal reset pass. Public input is always non-null.
    private List<BranchTask> fork(Frame frame, long started) throws Exception {
        var completed = new ArrayBlockingQueue<BranchTask>(branches.size());
        var tasks = new ArrayList<BranchTask>(branches.size());
        try {
            for (Owned owned : branches) {
                remaining(started);
                var task = new BranchTask(() -> runBranch(owned, frame, started), completed);
                executor.execute(task);
                tasks.add(task);
            }
            // Observe failures in completion order. Nothing escapes until every branch succeeds.
            for (int i = 0; i < tasks.size(); i++) {
                BranchTask finished = completed.poll(remaining(started), TimeUnit.NANOSECONDS);
                if (finished == null) throw expired();
                remaining(started);
                try { finished.get(); }
                catch (ExecutionException failure) { throw branchFailure(failure.getCause()); }
            }
            return tasks;
        } catch (Exception | Error failure) {
            for (BranchTask task : tasks) if (task.cancel(true)) executor.removeQueued(task);
            throw failure;
        }
    }

    private long remaining(long started) throws TimeoutException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException("parallel processing interrupted");
        long budget = timeoutNanos - (System.nanoTime() - started);
        if (budget <= 0) throw expired();
        return budget;
    }

    private static TimeoutException expired() {
        return new TimeoutException("parallel branches exceeded their shared deadline");
    }

    // Queue the same object we cancel. An outer completion-service wrapper could
    // otherwise keep a cancelled request in the executor queue after timeout.
    private static final class BranchTask extends FutureTask<Frame[]> {
        private ArrayBlockingQueue<BranchTask> completed;

        BranchTask(Callable<Frame[]> action, ArrayBlockingQueue<BranchTask> completed) {
            super(action);
            this.completed = completed;
        }

        // At most one completion per branch and exactly that many available slots.
        @Override protected void done() {
            var queue = completed;
            completed = null;
            queue.add(this);
        }
    }

    private Frame[] runBranch(Owned owned, Frame frame, long started) throws Exception {
        if (!owned.lock().tryLock(remaining(started), TimeUnit.NANOSECONDS)) throw expired();
        try {
            remaining(started);
            if (closed.get()) throw new CancellationException("parallel processor closed");
            if (frame == null) {
                owned.branch().processor().onInterrupt();
                return EMPTY;
            }
            BranchOutput output = new BranchOutput(owned.branch().name(), maximumFrames);
            SynchronousSink invocation = new SynchronousSink(output);
            try { owned.branch().processor().process(frame, invocation); }
            finally { invocation.invalidate(); }
            // No branch has access to the private result array after sink retirement.
            return output.result();
        } catch (Exception failure) {
            throw new Exception("parallel branch '" + owned.branch().name() + "' failed", failure);
        } finally { owned.lock().unlock(); }
    }

    /** One worker owns this storage until its synchronous sink is invalidated. */
    private static final class BranchOutput implements FrameSink {
        private final String name;
        private final int limit;
        private Frame[] frames = EMPTY;
        private int size;

        BranchOutput(String name, int limit) {
            this.name = name;
            this.limit = limit;
        }

        @Override public void accept(Frame frame) throws InterruptedException {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("branch interrupted");
            if (size == limit) {
                throw new IllegalStateException("branch '" + name + "' exceeded max buffered frames " + limit);
            }
            Objects.requireNonNull(frame, "branch emitted null frame");
            if (size == frames.length) grow();
            frames[size++] = frame;
        }

        private void grow() {
            // Allocate on demand. Even the last growth stays within the configured bound.
            int more = Math.min(limit - size, Math.max(4, size));
            frames = Arrays.copyOf(frames, size + more);
        }

        Frame[] result() {
            return size == frames.length ? frames : Arrays.copyOf(frames, size);
        }
    }

    private static Exception branchFailure(Throwable cause) {
        if (cause instanceof Exception exception) return exception;
        if (cause instanceof Error error) throw error;
        return new Exception("parallel branch failed", cause);
    }

    @Override public void onInterrupt() throws Exception {
        if (closed.get()) return;
        Object reset = pendingReset.get();
        try {
            resetBranches();
        } catch (Exception | Error failure) {
            pendingReset.set(new Object());
            throw failure;
        }
        if (reset != null) pendingReset.compareAndSet(reset, null);
    }

    private void resetBranches() throws Exception {
        Throwable failure = null;
        for (Owned owned : branches) {
            owned.lock().lockInterruptibly();
            try { if (!closed.get()) owned.branch().processor().onInterrupt(); }
            catch (Throwable error) {
                if (failure == null) failure = error;
                else if (failure != error) failure.addSuppressed(error);
            } finally { owned.lock().unlock(); }
        }
        if (failure != null) throw branchFailure(failure);
    }

    @Override public void close() throws Exception {
        if (!closed.compareAndSet(false, true)) return;
        // A task removed before execution must still notify its waiting parent.
        for (Runnable discarded : executor.shutdownNow()) {
            if (discarded instanceof BranchTask task) task.cancel(false);
        }
        Throwable failure = null;
        for (int index = branches.size() - 1; index >= 0; index--) {
            Owned owned = branches.get(index);
            owned.lock().lock();
            try { owned.branch().processor().close(); }
            catch (Throwable error) {
                if (failure == null) failure = error;
                else if (failure != error) failure.addSuppressed(error);
            } finally { owned.lock().unlock(); }
        }
        if (failure != null) throw branchFailure(failure);
    }
}
