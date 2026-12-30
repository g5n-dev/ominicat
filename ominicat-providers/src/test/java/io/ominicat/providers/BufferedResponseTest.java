package io.ominicat.providers;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.FallbackProcessor;
import io.ominicat.core.Frame;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class BufferedResponseTest extends ProviderHttpTestSupport {
    @Test void fixedAndChunkedBodiesUseTheSameBudgetAndVerifyActualEnd() throws Exception {
        byte[] bytes = new byte[131_070];
        new Random(91).nextBytes(bytes);
        route("/fixed", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "application/octet-stream", bytes);
        });
        route("/chunked", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) {
                for (int i = 0; i < bytes.length; i += 257) {
                    output.write(bytes, i, Math.min(257, bytes.length - i));
                }
            }
        });
        var exact = new CompatibleClient(options("maxResponseBytes", String.valueOf(bytes.length)));
        var small = new CompatibleClient(options("maxResponseBytes", String.valueOf(bytes.length - 1)));
        for (String path : new String[]{"/fixed", "/chunked"}) {
            try (var response = exact.post(path, Map.of())) {
                assertEquals(path.equals("/fixed") ? bytes.length : -1, response.lengthHint());
                assertArrayEquals(bytes, response.bytes());
                assertEquals(-1, response.stream().read());
            }
            try (var response = small.post(path, Map.of())) {
                assertEquals(-1, response.lengthHint());
                assertThrows(IOException.class, response::bytes);
            }
        }
    }

    @Test void hintsCannotTruncatePadOrReserveMoreThanOneInitialBlock() throws Exception {
        var executor = new ScheduledThreadPoolExecutor(1);
        var random = new Random(781);
        try {
            for (int n : new int[]{0, 1, 511, 512, 513, 1024, 8192, 65535, 65536, 65537, 183113}) {
                byte[] bytes = new byte[n];
                random.nextBytes(bytes);
                for (int hint : new int[]{-1, 0, 1, n - 1, n, n + 1, Integer.MAX_VALUE}) {
                    var input = new ByteArrayInputStream(bytes) {
                        private boolean first = true;
                        @Override public int read(byte[] body, int off, int len) {
                            if (first) assertTrue(body.length <= 65536);
                            first = false;
                            return super.read(body, off, Math.min(257, len));
                        }
                    };
                    var deadline = executor.schedule(() -> {}, 1, TimeUnit.DAYS);
                    try (var response = new CompatibleClient.Response(input, deadline, 1 << 20, new AtomicBoolean(), hint)) {
                        assertArrayEquals(bytes, response.bytes());
                        assertEquals(-1, input.read());
                    }
                    assertTrue(deadline.isCancelled());
                }
            }
        } finally { executor.shutdownNow(); }
    }

    @Test void interruptionBeforeReadingCannotConsumeOrDeliverTheBody() throws Exception {
        var input = new ByteArrayInputStream(new byte[100]);
        var executor = new ScheduledThreadPoolExecutor(1);
        var deadline = executor.schedule(() -> {}, 1, TimeUnit.DAYS);
        try (var response = new CompatibleClient.Response(input, deadline, 1024)) {
            Thread.currentThread().interrupt();
            try {
                assertInterrupted(response);
            } finally { Thread.interrupted(); }
            assertEquals(100, input.available());
        } finally { executor.shutdownNow(); }
        assertTrue(deadline.isCancelled());
    }

    @Test void interruptionOrDeadlineRacingWithEofCannotPublishBufferedBytes() throws Exception {
        var executor = new ScheduledThreadPoolExecutor(1);
        try {
            for (int hint : new int[]{-1, 32}) {
                for (boolean interrupt : new boolean[]{true, false}) {
                    var expired = new AtomicBoolean();
                    var input = new ByteArrayInputStream(new byte[32]) {
                        private int signal(int count) {
                            if (count == -1) {
                                if (interrupt) Thread.currentThread().interrupt();
                                else expired.set(true);
                            }
                            return count;
                        }
                        @Override public int read() { return signal(super.read()); }
                        @Override public int read(byte[] bytes, int offset, int length) {
                            return signal(super.read(bytes, offset, length));
                        }
                    };
                    var deadline = executor.schedule(() -> {}, 1, TimeUnit.DAYS);
                    try (var response = new CompatibleClient.Response(input, deadline, 1024, expired, hint)) {
                        IOException failure = assertThrows(IOException.class, response::bytes);
                        if (interrupt) {
                            assertInstanceOf(InterruptedIOException.class, failure);
                            assertInstanceOf(InterruptedException.class, failure.getCause());
                        } else assertFalse(failure instanceof InterruptedIOException);
                        assertTrue(failure.getMessage().contains(interrupt ? "interrupted" : "deadline"));
                        assertEquals(interrupt, Thread.currentThread().isInterrupted());
                    } finally { Thread.interrupted(); }
                    assertTrue(deadline.isCancelled());
                }
            }
        } finally { executor.shutdownNow(); }
    }

    @Test void interruptBetweenReadsCannotBeReportedAsAnOrdinaryIoFailure() throws Exception {
        var executor = new ScheduledThreadPoolExecutor(1);
        var deadline = executor.schedule(() -> {}, 1, TimeUnit.DAYS);
        var input = new ByteArrayInputStream(new byte[16]) {
            @Override public int read(byte[] body, int offset, int length) {
                int read = super.read(body, offset, Math.min(2, length));
                Thread.currentThread().interrupt();
                return read;
            }
        };
        try (var response = new CompatibleClient.Response(input, deadline, 1024)) {
            try { assertInterrupted(response); }
            finally { Thread.interrupted(); }
            assertEquals(14, input.available());
        } finally { executor.shutdownNow(); }
        assertTrue(deadline.isCancelled());
    }

    @Test void interruptDuringBufferedSseParsingHasTheSameTypeAsABlockedRead() throws Exception {
        var executor = new ScheduledThreadPoolExecutor(1);
        var deadline = executor.schedule(() -> {}, 1, TimeUnit.DAYS);
        var input = new ByteArrayInputStream("data: [DONE]\n\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            @Override public int read(byte[] body, int offset, int length) {
                int read = super.read(body, offset, length);
                Thread.currentThread().interrupt();
                return read;
            }
        };
        try (var response = new CompatibleClient.Response(input, deadline, 1024)) {
            try {
                var failure = assertThrows(InterruptedIOException.class,
                        () -> ChatFactory.readStream(response, ignored -> fail("unexpected SSE output")));
                assertInstanceOf(InterruptedException.class, failure.getCause());
                assertTrue(Thread.currentThread().isInterrupted());
            } finally { Thread.interrupted(); }
        } finally { executor.shutdownNow(); }
        assertTrue(deadline.isCancelled());
    }

    @Test void clearingTheFlagInCleanupCannotTurnCancellationIntoAReplacementRequest() throws Exception {
        var executor = new ScheduledThreadPoolExecutor(1);
        var deadline = executor.schedule(() -> {}, 1, TimeUnit.DAYS);
        var fallback = new AtomicBoolean();
        try (var response = new CompatibleClient.Response(new ByteArrayInputStream(new byte[4]), deadline, 1024);
             var processor = new FallbackProcessor((frame, next) -> {
                 Thread.currentThread().interrupt();
                 try { response.bytes(); }
                 finally { Thread.interrupted(); }
             }, (frame, next) -> fallback.set(true))) {
            var failure = assertThrows(InterruptedIOException.class,
                    () -> processor.process(new Frame.Text("old"), ignored -> fail("unexpected output")));
            assertFalse(fallback.get());
            assertFalse(Thread.currentThread().isInterrupted());
            assertInstanceOf(InterruptedException.class, failure.getCause());
        } finally { executor.shutdownNow(); }
        assertTrue(deadline.isCancelled());
    }

    private static void assertInterrupted(CompatibleClient.Response response) {
        var failure = assertThrows(InterruptedIOException.class, response::bytes);
        assertInstanceOf(InterruptedException.class, failure.getCause());
        assertTrue(Thread.currentThread().isInterrupted());
    }
}
