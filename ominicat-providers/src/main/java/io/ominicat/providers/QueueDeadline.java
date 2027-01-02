package io.ominicat.providers;

import io.ominicat.core.AsyncEmitter;
import java.util.ArrayDeque;
import java.util.concurrent.ScheduledFuture;

/** One alarm for a stage's FIFO. Every waiting request keeps its own monotonic deadline. */
final class QueueDeadline {
    private final long waitNanos;
    private final ArrayDeque<Pending> waiting = new ArrayDeque<>();
    private Alarm alarm;

    QueueDeadline(long waitNanos) {
        this.waitNanos = waitNanos;
    }

    synchronized Pending register(AsyncEmitter output) {
        var pending = new Pending(output);
        if (alarm == null) alarm = new Alarm(pending.expires);
        waiting.addLast(pending);
        return pending;
    }

    private synchronized boolean remove(Pending pending) {
        if (!pending.live) return false;
        pending.live = false;
        // Starts and session cancellation retire the head. Rejection retires the tail.
        if (waiting.peekLast() == pending) waiting.removeLast();
        else if (waiting.peekFirst() == pending) waiting.removeFirst();
        else waiting.removeFirstOccurrence(pending);
        // An earlier wakeup is harmless. Keep it for the next waiter until empty.
        if (waiting.isEmpty()) {
            alarm.timer.cancel(false);
            alarm = null;
        }
        return true;
    }

    final class Pending {
        private boolean live = true;
        private final long expires = System.nanoTime() + waitNanos;
        private final AsyncEmitter output;

        private Pending(AsyncEmitter output) { this.output = output; }

        boolean begin() {
            if (!remove(this)) return false;
            // A delayed alarm cannot authorize a late start.
            if (System.nanoTime() - expires < 0) return true;
            expire();
            return false;
        }

        void cancel() { remove(this); }

        private void expire() { output.fail(ProviderTimeout.queue()); }
    }

    private final class Alarm implements Runnable {
        private final ScheduledFuture<?> timer;

        Alarm(long expires) {
            timer = ProviderTimers.schedule(this, expires - System.nanoTime());
        }

        @Override public void run() {
            Pending due = null;
            synchronized (QueueDeadline.this) {
                // A cancelled task already running may belong to an earlier turn.
                if (alarm != this) return;
                if (System.nanoTime() - waiting.getFirst().expires >= 0) {
                    due = waiting.removeFirst();
                    due.live = false;
                }
                alarm = waiting.isEmpty() ? null : new Alarm(waiting.getFirst().expires);
            }
            // Never invoke the session while holding the queue monitor.
            if (due != null) due.expire();
        }
    }
}
