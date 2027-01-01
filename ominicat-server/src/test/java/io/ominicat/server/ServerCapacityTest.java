package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class ServerCapacityTest {
    private final ServerCapacity capacity = new ServerCapacity(2, 1, 4096);

    private void expect(int active, int admitted, int workers, long pending) {
        assertEquals(new OminiCatServer.Resources(0, active, admitted, workers, pending), capacity.snapshot());
    }

    @Test void failedUpgradeReleasesOnceAndALateSuccessCannotStartAWorker() {
        assertTrue(capacity.tryConnect());
        assertTrue(capacity.tryConnect());
        assertFalse(capacity.tryConnect());
        var failed = capacity.tryUpgrade();
        assertNotNull(failed);
        assertNull(capacity.tryUpgrade());
        assertEquals(new OminiCatServer.Resources(2, 1, 1, 0, 0), capacity.snapshot());
        failed.socketClosed();
        assertFalse(failed.startWorker());
        failed.socketClosed();
        failed.workerSettled();
        capacity.disconnect();
        capacity.disconnect();
        expect(0, 0, 0, 0);
    }

    @Test void theSecondPartyReleasesTheSlotInEitherOrder() {
        for (boolean socketFirst : new boolean[]{true, false}) {
            var session = capacity.tryUpgrade();
            assertNotNull(session);
            assertTrue(session.startWorker());
            assertFalse(session.startWorker());
            expect(1, 1, 1, 0);
            if (socketFirst) {
                session.socketClosed();
                session.socketClosed();
                expect(0, 1, 1, 0);
            } else {
                session.workerSettled();
                session.workerSettled();
                expect(1, 1, 0, 0);
            }
            assertNull(capacity.tryUpgrade());
            session.workerSettled();
            session.socketClosed();
            expect(0, 0, 0, 0);
        }
    }

    @Test void lateWriteCompletionsCannotConsumeOrReturnAReplacementSessionsBudget() {
        var first = capacity.tryUpgrade();
        assertTrue(first.startWorker());
        assertTrue(first.reserveOutput(3072));
        assertTrue(first.reserveOutput(1024));
        assertFalse(first.reserveOutput(1));
        first.releaseOutput(1024);
        assertFalse(first.reserveOutput(1025));
        first.socketClosed();
        assertFalse(first.reserveOutput(1));
        first.workerSettled();
        expect(0, 0, 0, 3072);
        var replacement = capacity.tryUpgrade();
        assertTrue(replacement.startWorker());
        assertTrue(replacement.reserveOutput(4096));
        expect(1, 1, 1, 7168);
        first.releaseOutput(3072);
        assertThrows(IllegalArgumentException.class, () -> first.releaseOutput(1));
        assertFalse(replacement.reserveOutput(1));
        expect(1, 1, 1, 4096);
        replacement.releaseOutput(4096);
        replacement.workerSettled();
        replacement.socketClosed();
        expect(0, 0, 0, 0);
    }

    @Test void simultaneousSettlementAndDisconnectCannotLeakOrDoubleRelease() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            var start = new CyclicBarrier(2);
            for (int i = 0; i < 512; i++) {
                var session = capacity.tryUpgrade();
                assertTrue(session.startWorker());
                var socket = pool.submit(() -> { start.await(); session.socketClosed(); return null; });
                var worker = pool.submit(() -> { start.await(); session.workerSettled(); return null; });
                socket.get(3, TimeUnit.SECONDS);
                worker.get(3, TimeUnit.SECONDS);
                expect(0, 0, 0, 0);
            }
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(3, TimeUnit.SECONDS));
        }
    }
}
