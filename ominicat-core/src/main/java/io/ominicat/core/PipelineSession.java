package io.ominicat.core;

import io.ominicat.core.SessionQueue.Dispatch;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * A bounded FIFO and one runtime-selected worker (virtual on Java 21+, daemon platform on Java 17). The worker serializes all stage
 * callbacks. Cancellation is cooperative: stages must honor interruption for prompt
 * shutdown, and a callback already entered cannot have its external effects revoked.
 * Completion is published after reverse-order cleanup and logical termination;
 * synchronous completion callbacks may still execute on the worker.
 */
public final class PipelineSession implements AutoCloseable {
    private enum State { OPEN, DRAINING, CANCELLED, FAILED, TERMINATED }

    // Set only for deferred construction. Protected by lock after worker startup.
    private Supplier<Pipeline> initializer;
    private final ReentrantLock lock = new ReentrantLock();
    private boolean waitingForWork;
    private Condition workerHandoff;
    // Includes producers signalled for space until they reacquire this lock.
    private int waitingForCapacity;
    private final Condition capacityAvailable = lock.newCondition();
    private final SessionQueue queue;
    // Created on the first async registration. Accessed under the session lock.
    private AsyncHandles operations;
    private final CompletableFuture<Void> completion = new CompletableFuture<>();
    private final Thread worker;
    // Only the worker reads and writes this dispatch scope.
    private Dispatch activeDispatch;
    private State state = State.OPEN;
    private boolean interruptPending;
    // At most one observer, for the most recent interrupt still awaiting reset.
    private Runnable resetObserver;
    private boolean runningCancellation;
    private long accepted;
    private long processed;
    // A lock timeout must return and count the rejection without reacquiring the lock.
    private final AtomicLong rejected = new AtomicLong();
    private long failed;
    private long cancelled;
    private long totalProcessingNanos;
    private Throwable terminalFailure;

    PipelineSession(Pipeline pipeline, SessionOptions options, FrameSink output) {
        this(options, output, pipeline, null);
    }

    /**
     * Construct a fresh pipeline on its owning worker. The bounded intake is usable
     * immediately. A turn interrupt during initialization drops old input and
     * schedules a reset before dispatch. Closing also interrupts the factory.
     * A failed factory owns any partially created stages and reports failure through
     * {@link #completion()}. A returned pipeline is claimed and closed by this session.
     */
    public static PipelineSession openOnWorker(Supplier<Pipeline> factory, SessionOptions options, FrameSink output) {
        Objects.requireNonNull(factory, "factory");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(output, "output");
        return new PipelineSession(options, output, null, factory);
    }

    private PipelineSession(SessionOptions options, FrameSink output, Pipeline claimed, Supplier<Pipeline> factory) {
        queue = new SessionQueue(options.queueCapacity());
        initializer = factory;
        worker = WorkerThreads.unstarted("ominicat-session-", new Launch(this, claimed, output));
        worker.start();
    }

    // A terminated virtual thread can still reference its initial Runnable.
    // Transfer all three references to the worker stack exactly once. A caller
    // may retain either the session for metrics or the thread for diagnostics.
    private static final class Launch implements Runnable {
        private PipelineSession owner;
        private Pipeline pipeline;
        private FrameSink output;

        Launch(PipelineSession owner, Pipeline pipeline, FrameSink output) {
            this.owner = owner;
            this.pipeline = pipeline;
            this.output = output;
        }

        @Override public void run() {
            var session = owner;
            var claimed = pipeline;
            var sink = output;
            owner = null;
            pipeline = null;
            output = null;
            session.run(claimed, sink);
        }
    }

    private Pipeline initialize() {
        Supplier<Pipeline> factory;
        lock.lock();
        try {
            factory = initializer;
            if (state == State.CANCELLED) {
                initializer = null;
                return null;
            }
        } finally { lock.unlock(); }
        try {
            return Objects.requireNonNull(factory.get(), "factory returned null pipeline").claim();
        } finally {
            lock.lock();
            try { initializer = null; }
            finally { lock.unlock(); }
        }
    }

    /** Skip capacity waiting. Reject full, closed or interrupted intake. */
    public boolean trySubmit(Frame frame) {
        Objects.requireNonNull(frame, "frame");
        long expectedGeneration = queue.generation();
        lock.lock();
        try {
            if (state != State.OPEN || queue.generation() != expectedGeneration || queue.isFull()) return reject();
            enqueue(frame, 0);
            return true;
        } finally { lock.unlock(); }
    }

    /**
     * Wait up to {@code timeout} for admission, including lock contention. A zero
     * timeout makes one immediate attempt. Closed intake, expiry or a session
     * interruption while waiting returns false. A waiting caller interrupted by
     * its own thread cancellation throws without submitting the frame.
     */
    public boolean submit(Frame frame, Duration timeout) throws InterruptedException {
        Objects.requireNonNull(frame, "frame");
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative()) throw new IllegalArgumentException("timeout must not be negative");
        long budget;
        try { budget = timeout.toNanos(); }
        catch (ArithmeticException overflow) { budget = Long.MAX_VALUE; }

        long expectedGeneration = queue.generation();
        // Keep an interruptible, clock-free attempt for the uncontended path.
        boolean immediate = lock.tryLock(0, TimeUnit.NANOSECONDS);
        long started = immediate ? 0 : System.nanoTime();
        if (!immediate && (budget == 0 || !lock.tryLock(budget, TimeUnit.NANOSECONDS))) return reject();
        try {
            if (immediate && !queue.isFull()) {
                if (state != State.OPEN || queue.generation() != expectedGeneration) return reject();
            } else if (!awaitCapacity(expectedGeneration, immediate ? System.nanoTime() : started, budget)) {
                return reject();
            }
            enqueue(frame, 0);
            return true;
        } finally { lock.unlock(); }
    }

    private boolean awaitCapacity(long expectedGeneration, long started, long budget) throws InterruptedException {
        while (true) {
            // A signal can win the condition race, leaving the caller interrupted
            // while reacquiring the lock. Pass an unused slot on to another waiter.
            if (Thread.interrupted()) {
                if (!queue.isFull()) capacityAvailable.signal();
                throw new InterruptedException();
            }
            if (state != State.OPEN || queue.generation() != expectedGeneration) return false;
            long remaining = budget - (System.nanoTime() - started);
            if (remaining <= 0) {
                if (!queue.isFull()) capacityAvailable.signal();
                return false;
            }
            if (!queue.isFull()) return true;
            // The queue is full, so its first enqueue already signalled any
            // direct wait. From now on, let the worker rejoin the lock queue
            // instead of waking it while a producer still holds the lock.
            if (workerHandoff == null) workerHandoff = lock.newCondition();
            waitingForCapacity++;
            try { capacityAvailable.awaitNanos(remaining); }
            finally { waitingForCapacity--; }
        }
    }

    private boolean reject() {
        rejected.incrementAndGet();
        return false;
    }

    private void enqueue(Frame frame, int nextStage) {
        queue.add(frame, nextStage);
        accepted++;
        if (queue.size() == 1) wakeWorker();
    }

    // Exactly one worker. The lock protects both its wait marker and the
    // predicates in takeLocked(). In direct mode, a signal before park leaves a permit.
    private void wakeWorker() {
        if (waitingForWork) {
            waitingForWork = false;
            if (workerHandoff == null) LockSupport.unpark(worker);
            else workerHandoff.signal();
        }
    }

    private void awaitWork() {
        // Nothing that might consume the permit may run between unlock and park.
        // The caller checks all predicates again, including after spurious returns.
        waitingForWork = true;
        try {
            if (workerHandoff == null) {
                lock.unlock();
                try { LockSupport.park(this); }
                finally { lock.lock(); }
            } else {
                workerHandoff.awaitUninterruptibly();
            }
        } finally {
            waitingForWork = false;
            Thread.interrupted();
        }
    }

    private void wakeAll() {
        wakeWorker();
        capacityAvailable.signalAll();
    }

    /**
     * Drop pending frames, fence emissions from the active frame, and interrupt
     * blocking stage I/O. Intake remains open, so a new turn can be submitted.
     */
    public void interrupt() { requestInterrupt(null); }

    /**
     * Interrupt and run a short observer on the worker after the cancellation
     * actions and all reset hooks succeed, before dispatching replacement input.
     * Returns false if intake is no longer open. A newer interrupt, close or
     * failure drops an observer that has not been selected. An already selected
     * observer may still run, so callers ordering external effects must also
     * check that the notification is current. Throwing fails the current reset.
     */
    public boolean interruptWithResetObserver(Runnable afterReset) {
        return requestInterrupt(Objects.requireNonNull(afterReset, "afterReset"));
    }

    private boolean requestInterrupt(Runnable afterReset) {
        lock.lock();
        try {
            if (state != State.OPEN) return false;
            invalidateLocked();
            interruptPending = true;
            resetObserver = afterReset;
            // Session setup and once-only cancellation actions must survive a
            // later turn interrupt. A terminal close can still interrupt either.
            if (initializer == null && !runningCancellation && !waitingForWork) worker.interrupt();
            wakeAll();
            return true;
        } finally { lock.unlock(); }
    }

    /**
     * Stop external intake and drain accepted work before closing stages. Streaming
     * continuations remain accepted until their AsyncEmitters complete or fail.
     */
    public void finish() {
        lock.lock();
        try {
            if (state == State.OPEN) { state = State.DRAINING; wakeAll(); }
        } finally { lock.unlock(); }
    }

    /** A cleanup-completion future; publication on the worker is not a physical thread-join guarantee. */
    public CompletableFuture<Void> completion() { return completion.copy(); }

    /** Return an internally consistent metrics snapshot. */
    public SessionMetrics metrics() {
        lock.lock();
        try {
            return new SessionMetrics(accepted, processed, rejected.get(), failed, cancelled,
                    queue.size(), totalProcessingNanos);
        } finally { lock.unlock(); }
    }

    /**
     * Cancel intake, pending work, and active output immediately. Returns without
     * waiting for cooperative worker shutdown; await {@link #completion()} to join.
     */
    @Override public void close() {
        lock.lock();
        try {
            if (state == State.CANCELLED || state == State.FAILED || state == State.TERMINATED) return;
            state = State.CANCELLED;
            terminalFailure = new CancellationException("session closed");
            invalidateLocked();
            worker.interrupt();
            wakeAll();
        } finally { lock.unlock(); }
    }

    /**
     * Checks the originating generation during a synchronous output sink call on
     * this session's worker. Other threads and code outside frame dispatch get false.
     * A transport that needs to order a write against its interruption command must
     * serialize the check and write submission with that command.
     */
    public boolean isCurrentOutput() {
        return Thread.currentThread() == worker && currentDispatch();
    }

    // Only read the non-volatile dispatch after the worker check or a synchronous sink owner check.
    private boolean currentDispatch() {
        // Draining preserves the generation. Interrupt, cancellation and failure advance it.
        Dispatch current = activeDispatch;
        return current != null && queue.generation() == current.generation();
    }

    // Registration can contend with a producer filling the FIFO. Give
    // the producer one chance to continue before joining the lock queue.
    // Correctness does not depend on the scheduler taking the hint.
    private void lockRegistration() {
        if (lock.tryLock()) return;
        Thread.yield();
        lock.lock();
    }

    // SessionDispatch calls this only on the worker. Recheck under the lock before registration.
    private void startAsync(AsyncProcessor processor, Frame frame, int nextStage) throws Exception {
        long frameGeneration = activeDispatch.generation();
        Handle handle;
        lockRegistration();
        try {
            if (frameGeneration != queue.generation() || state == State.CANCELLED || state == State.FAILED) return;
            if (operations == null) operations = new AsyncHandles(this);
            handle = operations.register(frameGeneration, nextStage);
        } finally { lock.unlock(); }
        try { processor.processAsync(frame, handle); }
        finally { handle.registrationOpen = false; }
    }

    private boolean hasOperationsLocked() {
        return operations != null && !operations.isEmpty();
    }

    private void invalidateLocked() {
        resetObserver = null;
        cancelled += queue.advance();
        cancelHandlesLocked();
    }

    private void notifyReset(long generation) {
        Runnable observer;
        lock.lock();
        try {
            if (generation != queue.generation()) return;
            observer = resetObserver;
            resetObserver = null;
        } finally { lock.unlock(); }
        if (observer != null) observer.run();
    }

    private void cancelHandlesLocked() {
        if (operations != null) operations.cancelAll();
    }

    private void failLocked(Throwable failure) {
        state = State.FAILED;
        terminalFailure = failure;
        invalidateLocked();
        wakeAll();
        worker.interrupt();
    }

    private void drainCancellations() throws Throwable {
        CancellationActions batch;
        lock.lock();
        try {
            Thread.interrupted();
            batch = operations == null ? null : operations.pendingReleases();
            if (batch == null) return;
            runningCancellation = true;
        } finally { lock.unlock(); }
        try { releaseAll(batch); }
        finally {
            lock.lock();
            try {
                runningCancellation = false;
                Thread.interrupted();
            } finally { lock.unlock(); }
        }
    }

    // Invalidation detached every handle. Only this worker can register
    // another action, and no new processor runs until the whole batch ends.
    private static void releaseAll(CancellationActions batch) throws Throwable {
        Throwable failure = null;
        AutoCloseable action;
        while ((action = batch.pollFirst()) != null) {
            try { action.close(); }
            catch (Throwable error) {
                if (failure == null) failure = error;
                else if (failure != error) failure.addSuppressed(error);
            }
            // Do not pass an interrupt raised by one action to the next.
            Thread.interrupted();
        }
        if (failure != null) throw failure;
    }

    private void recordCleanupFailure(Throwable failure) {
        lock.lock();
        try {
            if (terminalFailure == null) terminalFailure = failure;
            else if (terminalFailure != failure) terminalFailure.addSuppressed(failure);
        } finally { lock.unlock(); }
    }

    /**
     * All live callbacks in one generation share this strong reference. No
     * actions or neighbouring handles are reachable through a detached owner.
     */
    private static final class Generation {
        private final long number;
        private volatile PipelineSession session;

        Generation(PipelineSession session, long number) {
            this.session = session;
            this.number = number;
        }
    }

    /**
     * The session lock protects membership, registration order and slot reuse.
     * Only the worker offers an action for the latest handle. Normal completion
     * can race that publication and clears the volatile action under the lock.
     */
    private static final class AsyncHandles {
        // A nested operation may finish without its enclosing call ever registering an action.
        private static final AutoCloseable RESERVED = () -> { };
        private final WeakReference<PipelineSession> owner;
        private final int capacity;
        private Generation current;
        private Handle latest;
        private volatile AutoCloseable latestAction;
        private CancellationActions releases;
        private int size;

        AsyncHandles(PipelineSession session) {
            owner = new WeakReference<>(session);
            capacity = session.queue.capacity();
        }

        Handle register(long generation, int nextStage) {
            if (size == capacity) {
                throw new RejectedExecutionException("maximum live async operations reached: " + capacity);
            }
            if (current == null) current = new Generation(Objects.requireNonNull(owner.get()), generation);
            publishLatest();
            latest = new Handle(owner, current, nextStage);
            size++;
            return latest;
        }

        boolean isEmpty() { return size == 0; }

        // Worker only. The most recently registered handle has no slot
        // until the worker registers a successor or starts releasing actions.
        void offer(Handle handle, AutoCloseable action) {
            latestAction = action;
            // Completion clears active first. Either this read sees completion
            // or the completing thread clears our volatile write.
            if (handle.active == null) latestAction = null;
        }

        // Worker under the lock. A completed handle has already been removed.
        private void publishLatest() {
            if (latest == null) return;
            AutoCloseable action = latestAction;
            if (action != null) {
                append(latest, action);
                latestAction = null;
            } else if (latest.registrationOpen) {
                // Nested synchronous emission can start another async call
                // before the enclosing call supplies its action.
                append(latest, RESERVED);
            }
            latest = null;
        }

        private void append(Handle handle, AutoCloseable action) {
            if (releases == null) releases = new CancellationActions(capacity);
            handle.slot = releases.add(action);
        }

        void fillReservation(Handle handle, AutoCloseable action) {
            if (handle.active.session != null) {
                releases.fill(handle.slot, action);
                return;
            }
            // Registration after cancellation belongs after every action
            // already owed at the instant of invalidation.
            publishLatest();
            releases.remove(handle.slot);
            append(handle, action);
        }

        void complete(Handle handle) {
            if (handle.slot >= 0) releases.remove(handle.slot);
            size--;
            handle.active = null;
            if (handle == latest) {
                latest = null;
                latestAction = null;
            }
        }

        void cancelAll() {
            if (current == null) return;
            current.session = null;
            current = null;
            size = 0;
        }

        // No completion can reach the batch after invalidation. The worker
        // finishes the last registration before draining outside the lock.
        CancellationActions pendingReleases() {
            publishLatest();
            return releases == null || releases.isEmpty() ? null : releases;
        }
    }

    private static final class Handle implements AsyncEmitter {
        private final WeakReference<PipelineSession> owner;
        private final int nextStage;
        // Normal completion clears this link. Cancellation clears the shared
        // session link instead, leaving only the outcome and generation number.
        private volatile Generation active;
        private int slot = -1;
        // Read and written only on the session worker.
        private boolean registrationOpen = true;
        private boolean cancellationRegistered;

        private Handle(WeakReference<PipelineSession> owner, Generation active, int nextStage) {
            this.owner = owner;
            this.active = active;
            this.nextStage = nextStage;
        }

        private PipelineSession activeSession() {
            var generation = active;
            return generation == null ? null : generation.session;
        }

        @Override public boolean tryEmit(Frame frame) {
            Objects.requireNonNull(frame, "frame");
            PipelineSession session = activeSession();
            if (session == null) {
                PipelineSession retired = owner.get();
                if (retired != null) retired.reject();
                return false;
            }
            session.lock.lock();
            try {
                if (activeSession() == null || (session.state != State.OPEN && session.state != State.DRAINING)
                        || session.queue.isFull()) return session.reject();
                session.enqueue(frame, nextStage);
                return true;
            } finally { session.lock.unlock(); }
        }

        @Override public void complete() {
            PipelineSession session = activeSession();
            if (session == null) return;
            session.lock.lock();
            try {
                if (activeSession() == null) return;
                session.operations.complete(this);
                if (session.state == State.DRAINING && session.operations.isEmpty()) session.wakeWorker();
            } finally { session.lock.unlock(); }
        }

        @Override public void fail(Throwable failure) {
            Objects.requireNonNull(failure, "failure");
            PipelineSession session = activeSession();
            if (session == null) return;
            session.lock.lock();
            try {
                if (activeSession() == null || (session.state != State.OPEN && session.state != State.DRAINING)) return;
                session.failLocked(failure);
            } finally { session.lock.unlock(); }
        }

        @Override public void onCancel(AutoCloseable action) {
            Objects.requireNonNull(action, "cancellation");
            PipelineSession session = owner.get();
            if (session == null) throw new IllegalStateException("async operation no longer has a session");
            if (Thread.currentThread() != session.worker || !registrationOpen) {
                throw new IllegalStateException("register cancellation during processAsync on the session worker");
            }
            if (cancellationRegistered) throw new IllegalStateException("cancellation already registered");
            cancellationRegistered = true;
            if (active == null) return;
            if (slot < 0) {
                session.operations.offer(this, action);
                return;
            }
            // Only a reentrant processor can already have a reserved slot.
            session.lock.lock();
            try {
                if (active != null) session.operations.fillReservation(this, action);
            } finally { session.lock.unlock(); }
        }

        @Override public boolean isCancelled() {
            Generation observed = active;
            if (observed == null) return false;
            PipelineSession session = observed.session;
            // Completion can win before cancellation detaches the generation.
            // Recheck this handle after observing the shared cancellation.
            if (session == null) return active == observed;
            if (session.queue.generation() == observed.number) return false;
            session.lock.lock();
            try { return active == observed && observed.session == null; }
            finally { session.lock.unlock(); }
        }
    }

    // Give a producer one chance to refill the empty queue before parking.
    // Yield is only a hint. The normal locked checks and wait still follow it.
    private void yieldToProducer() {
        lock.unlock();
        try { Thread.yield(); }
        finally { lock.lock(); }
    }

    private boolean takeLocked(Dispatch input) {
        while (queue.isEmpty() && !interruptPending
                && (state == State.OPEN || (state == State.DRAINING && hasOperationsLocked()))) {
            awaitWork();
        }
        Thread.interrupted();
        if (state == State.CANCELLED || state == State.FAILED) return false;
        if (interruptPending) {
            interruptPending = false;
            input.reset(queue.generation());
            return true;
        }
        if (queue.isEmpty()) return false;
        queue.remove(input);
        if (waitingForCapacity != 0) capacityAvailable.signal();
        return true;
    }

    private void run(Pipeline pipeline, FrameSink output) {
        try {
            if (pipeline == null) {
                pipeline = initialize();
                if (pipeline == null) return;
            }
            var dispatch = pipeline.bindSession(output, this::currentDispatch, this::startAsync);
            var pending = new Dispatch();
            boolean ready;
            lock.lock();
            try { ready = takeLocked(pending); }
            finally { lock.unlock(); }
            while (ready) {
                Throwable error = null;
                long started = System.nanoTime();
                // A one-shot release cannot be retried in a newer generation.
                // Propagate its failure to terminal handling even if a reset was superseded.
                boolean reset = pending.frame() == null;
                if (reset) drainCancellations();
                try {
                    if (reset) {
                        if (queue.generation() == pending.generation()) {
                            pipeline.interruptProcessors();
                            notifyReset(pending.generation());
                        }
                    } else {
                        activeDispatch = pending;
                        dispatch.invoke(pending.nextStage(), pending.frame());
                    }
                } catch (Throwable failure) { error = failure; }
                finally {
                    activeDispatch = null;
                    pending.release();
                    Thread.interrupted();
                }
                lock.lock();
                try {
                    totalProcessingNanos += System.nanoTime() - started;
                    if (pending.generation() != queue.generation() || state == State.CANCELLED) {
                        if (!reset) cancelled++;
                    } else if (error != null) {
                        if (!reset) failed++;
                        failLocked(error);
                        break;
                    } else if (!reset) processed++;
                    // Take the next item under the accounting lock, but never
                    // retain its failure across an idle wait.
                    error = null;
                    if (waitingForCapacity > 0 && queue.isEmpty() && !interruptPending && state == State.OPEN) {
                        yieldToProducer();
                    }
                    ready = takeLocked(pending);
                } finally { lock.unlock(); }
            }
        } catch (Throwable failure) {
            lock.lock();
            try {
                if (terminalFailure == null) failLocked(failure);
                else if (failure != terminalFailure && (pipeline != null
                        || !(failure instanceof CancellationException) || failure.getSuppressed().length > 0)) {
                    // Closing won. Preserve failures from construction and cancellation cleanup.
                    terminalFailure.addSuppressed(failure);
                }
            } finally { lock.unlock(); }
        } finally {
            // Clear the cancellation interrupt before closing clients that may perform I/O.
            Thread.interrupted();
            lock.lock();
            try {
                resetObserver = null;
                cancelHandlesLocked();
            }
            finally { lock.unlock(); }
            try { drainCancellations(); }
            catch (Throwable cancellationFailure) { recordCleanupFailure(cancellationFailure); }
            try { if (pipeline != null) pipeline.closeProcessors(); }
            catch (Throwable cleanupFailure) {
                recordCleanupFailure(cleanupFailure);
            }
            Throwable result;
            lock.lock();
            try {
                // A caller may keep the session to read metrics. All handles
                // have final outcomes and no queue storage is needed now.
                queue.releaseStorage();
                operations = null;
                state = State.TERMINATED;
                result = terminalFailure;
                wakeAll();
            } finally { lock.unlock(); }
            if (result == null) completion.complete(null);
            else completion.completeExceptionally(result);
        }
    }
}
