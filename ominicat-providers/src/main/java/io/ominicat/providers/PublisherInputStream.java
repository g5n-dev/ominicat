package io.ominicat.providers;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * One reader, one demanded batch and a separate terminal signal. Buffered bytes
 * precede EOF or failure. Request and cancellation never hold the state lock.
 */
final class PublisherInputStream extends InputStream implements Flow.Subscriber<List<ByteBuffer>> {
    private final ReentrantLock stateLock = new ReentrantLock();
    private final Condition readable = stateLock.newCondition();
    private final long idleNanos;
    private final BodyDeadline deadline;
    private Flow.Subscription subscription;
    private boolean outstanding, terminal, closed, deadlineClosed;
    private List<ByteBuffer> pending;
    private Iterator<ByteBuffer> remaining;
    private ByteBuffer current;
    private IOException failure;

    PublisherInputStream(int idleMillis) { this(idleMillis, null); }

    PublisherInputStream(int idleMillis, BodyDeadline deadline) {
        this.deadline = deadline;
        idleNanos = TimeUnit.MILLISECONDS.toNanos(idleMillis);
    }

    @Override public void onSubscribe(Flow.Subscription incoming) {
        Objects.requireNonNull(incoming, "subscription");
        boolean accepted;
        stateLock.lock();
        try {
            accepted = subscription == null && !closed && !terminal;
            if (accepted) { subscription = incoming; outstanding = true; }
        } finally { stateLock.unlock(); }
        if (accepted) request(incoming);
        else incoming.cancel();
    }

    @Override public void onNext(List<ByteBuffer> buffers) {
        Flow.Subscription cancel = null;
        stateLock.lock();
        try {
            if (closed || terminal) return;
            if (!outstanding || buffers == null) {
                cancel = subscription;
                finishLocked(new IOException("provider published a body batch without demand"));
            } else {
                outstanding = false;
                pending = buffers;
                readable.signal();
            }
        } finally { stateLock.unlock(); }
        if (cancel != null) cancel.cancel();
    }

    @Override public void onError(Throwable error) {
        Objects.requireNonNull(error, "failure");
        finish(error instanceof IOException io ? io : new IOException("provider response failed", error));
    }

    @Override public void onComplete() { finish(null); }

    private void finish(IOException error) {
        stateLock.lock();
        try {
            if (!closed && !terminal) finishLocked(error);
        } finally { stateLock.unlock(); }
    }

    private void finishLocked(IOException error) {
        terminal = true;
        failure = error;
        outstanding = false;
        subscription = null;
        readable.signalAll();
    }

    private void request(Flow.Subscription active) {
        try { active.request(1); }
        catch (RuntimeException error) {
            stateLock.lock();
            try {
                if (closed || terminal) return;
                finishLocked(new IOException("provider body demand failed", error));
            } finally { stateLock.unlock(); }
            active.cancel();
        }
    }

    @Override public int read() throws IOException {
        return readBody(null, 0, 1);
    }

    @Override public int read(byte[] bytes, int offset, int length) throws IOException {
        Objects.checkFromIndexSize(offset, length, bytes.length);
        return length == 0 ? 0 : readBody(bytes, offset, length);
    }

    // Body deadlines run even over buffered bytes and EOF. The read-idle clock
    // starts only on an unmet read and survives empty batches and wakeups.
    private int readBody(byte[] bytes, int offset, int length) throws IOException {
        long started = 0;
        boolean waiting = false;
        boolean bodyExpired;
        try {
            while (true) {
                Flow.Subscription active;
                stateLock.lockInterruptibly();
                try {
                    // The fixed alarm can close the subscription while the
                    // consumer is busy. Preserve the earliest applicable clock.
                    if (closed && !deadlineClosed) throw new IOException("provider response closed");
                    if (Thread.interrupted()) throw new InterruptedException();
                    long now = waiting || deadline != null ? System.nanoTime() : 0;
                    long bodyLeft = deadline == null ? Long.MAX_VALUE : deadline.remaining(now);
                    long idleLeft = idleNanos == 0 ? Long.MAX_VALUE : idleNanos - (waiting ? now - started : 0);
                    long budget = Math.min(bodyLeft, idleLeft);
                    if (closed || budget <= 0) {
                        bodyExpired = bodyLeft <= idleLeft;
                        break;
                    }
                    if (advance()) return copy(bytes, offset, length);
                    if (terminal) {
                        if (failure != null) throw failure;
                        return -1;
                    }
                    if (idleNanos != 0 && !waiting) {
                        started = deadline == null ? System.nanoTime() : now;
                        waiting = true;
                    }
                    if (subscription == null || outstanding) {
                        if (budget == Long.MAX_VALUE) readable.await();
                        else readable.awaitNanos(budget);
                        continue;
                    }
                    active = subscription;
                    outstanding = true;
                } finally { stateLock.unlock(); }
                request(active);
            }
        } catch (InterruptedException cause) {
            try { throw abort(interrupted(cause)); }
            finally { Thread.currentThread().interrupt(); }
        }
        if (bodyExpired) throw abort(deadline.timeoutFailure());
        throw abort(new HttpTimeoutException("provider response body idle timeout"));
    }

    // A null target is the single-byte read, including unsigned conversion.
    private int copy(byte[] bytes, int offset, int length) {
        int result;
        if (bytes == null) result = current.get() & 0xff;
        else {
            result = Math.min(length, current.remaining());
            current.get(bytes, offset, result);
        }
        if (!current.hasRemaining()) {
            current = null;
            if (remaining != null && !remaining.hasNext()) remaining = null;
        }
        return result;
    }

    private boolean advance() {
        if (pending != null) {
            if (pending.size() == 1) current = Objects.requireNonNull(pending.get(0), "provider body buffer");
            else remaining = pending.iterator();
            pending = null;
        }
        while (current == null || !current.hasRemaining()) {
            current = null;
            if (remaining == null || !remaining.hasNext()) {
                remaining = null;
                return false;
            }
            current = Objects.requireNonNull(remaining.next(), "provider body buffer");
        }
        return true;
    }

    // An interrupt can arrive after a successful read, before the next wait.
    // Preserve the flag and report the same cause as an interrupted condition.
    static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw interrupted(new InterruptedException());
    }

    private static InterruptedIOException interrupted(InterruptedException cause) {
        var failure = new InterruptedIOException("provider response interrupted");
        failure.initCause(cause);
        return failure;
    }

    private IOException abort(IOException reason) {
        try { close(); }
        catch (IOException cleanup) { reason.addSuppressed(cleanup); }
        return reason;
    }

    /** Only the fixed body timer uses this path. Reader clocks remain reader-owned. */
    void expire() throws IOException { close(true); }

    @Override public void close() throws IOException { close(false); }

    private void close(boolean expired) throws IOException {
        Flow.Subscription cancel;
        stateLock.lock();
        try {
            if (closed) return;
            closed = true;
            deadlineClosed = expired;
            outstanding = false;
            cancel = subscription;
            subscription = null;
            pending = null;
            remaining = null;
            current = null;
            failure = null;
            readable.signalAll();
        } finally { stateLock.unlock(); }
        if (cancel != null) {
            try { cancel.cancel(); }
            catch (RuntimeException error) { throw new IOException("provider body cancellation failed", error); }
        }
    }
}
