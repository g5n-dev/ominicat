package io.ominicat.server;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Live reservations of one listener, independent of its cumulative metrics and transport callbacks. */
final class ServerCapacity {
    private final int maxConnections;
    private final int maxSessions;
    private final long outputLimit;
    private final AtomicInteger connections = new AtomicInteger();
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger admitted = new AtomicInteger();
    private final AtomicInteger workers = new AtomicInteger();
    private final AtomicLong pending = new AtomicLong();

    ServerCapacity(int maxConnections, int maxSessions, long outputLimit) {
        this.maxConnections = maxConnections;
        this.maxSessions = maxSessions;
        this.outputLimit = outputLimit;
    }

    boolean tryConnect() { return reserve(connections, maxConnections); }

    /** Called once by the close future of each accepted TCP connection. */
    void disconnect() { connections.decrementAndGet(); }

    Session tryUpgrade() {
        if (!reserve(admitted, maxSessions)) return null;
        active.incrementAndGet();
        return new Session();
    }

    private static boolean reserve(AtomicInteger count, int limit) {
        while (true) {
            int current = count.get();
            if (current >= limit) return false;
            if (count.compareAndSet(current, current + 1)) return true;
        }
    }

    OminiCatServer.Resources snapshot() {
        return new OminiCatServer.Resources(connections.get(), active.get(), admitted.get(), workers.get(), pending.get());
    }

    /**
     * The last of socket shutdown and worker cleanup returns the slot.
     * A failed handshake never starts a worker. No call out to a worker,
     * channel or timer is made under this per-session monitor.
     */
    final class Session {
        private boolean inactive;
        private boolean started;
        private boolean settled;
        private long outstanding;

        private Session() { }

        synchronized boolean startWorker() {
            if (inactive || started) return false;
            started = true;
            workers.incrementAndGet();
            return true;
        }

        synchronized void workerSettled() {
            if (!started || settled) return;
            settled = true;
            workers.decrementAndGet();
            if (inactive) admitted.decrementAndGet();
        }

        synchronized void socketClosed() {
            if (inactive) return;
            inactive = true;
            active.decrementAndGet();
            if (!started || settled) admitted.decrementAndGet();
        }

        synchronized boolean inactive() { return inactive; }
        synchronized boolean settled() { return settled; }

        synchronized boolean reserveOutput(int size) {
            if (inactive || size < 0 || size > outputLimit - outstanding) return false;
            outstanding += size;
            pending.addAndGet(size);
            return true;
        }

        /** A submitted write may resolve even after the socket and worker have both finished. */
        synchronized void releaseOutput(int size) {
            if (size < 0 || size > outstanding) throw new IllegalArgumentException("invalid output release");
            outstanding -= size;
            pending.addAndGet(-size);
        }
    }
}
