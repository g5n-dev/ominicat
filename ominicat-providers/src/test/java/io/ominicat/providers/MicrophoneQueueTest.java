package io.ominicat.providers;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.AsyncEmitter;
import io.ominicat.core.AsyncProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.Pipeline;
import io.ominicat.core.SessionOptions;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class MicrophoneQueueTest extends ProviderHttpTestSupport {
    private static final Frame.Control BOUNDARY = new Frame.Control(Frame.Signal.TURN_END);

    private static byte[] packet(int sequence) {
        var samples = ByteBuffer.allocate(640).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 320; i++) samples.putShort((short) (sequence * 320 + i));
        return samples.array();
    }

    private static Frame.Audio audio(int sequence) {
        return new Frame.Audio(ByteBuffer.wrap(packet(sequence)), 16000, 1, "mic", sequence * 320L);
    }

    private AsyncProcessor stage(int limit) {
        return (AsyncProcessor) new TranscriptionFactory().create(options("providerQueueCapacity", "1",
                "providerQueueTimeoutMillis", "5000", "maxAudioBytes", Integer.toString(limit),
                "timeoutSeconds", "8"));
    }

    private static void checkUpload(byte[] body, int start, int count) {
        int riff = new String(body, StandardCharsets.ISO_8859_1).indexOf("RIFF");
        assertTrue(riff > 0);
        assertEquals(640 * count, ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).getInt(riff + 40));
        for (int i = 0; i < count; i++) {
            int offset = riff + 44 + i * 640;
            assertArrayEquals(packet(start + i), Arrays.copyOfRange(body, offset, offset + 640));
        }
    }

    @Test void tenSecondsInOneBurstUseOnlyOneProviderRequest() throws Exception {
        var calls = new AtomicInteger();
        route("/audio/transcriptions", exchange -> {
            assertEquals(1, calls.incrementAndGet());
            checkUpload(exchange.getRequestBody().readAllBytes(), 0, 500);
            respond(exchange, 200, "application/json", "{\"text\":\"all samples\"}");
        });
        var output = new ArrayList<Frame>();
        var pipeline = Pipeline.builder().add(stage(320000)).build();
        try (var session = pipeline.openSession(new SessionOptions(512), output::add)) {
            for (int i = 0; i < 500; i++) assertTrue(session.trySubmit(audio(i)));
            assertTrue(session.trySubmit(BOUNDARY));
            session.finish();
            session.completion().get(10, SECONDS);
        }
        assertEquals(1, calls.get());
        assertEquals(2, output.size());
        var transcript = assertInstanceOf(Frame.Transcript.class, output.get(0));
        assertEquals("all samples", transcript.text());
        assertEquals(0, transcript.startMillis());
        assertEquals(10000, transcript.endMillis());
        assertSame(BOUNDARY, output.get(1));
    }

    @Test void idleAudioFinishesLocallyAndStillEnforcesTheByteLimit() throws Exception {
        try (var processor = stage(640)) {
            var first = new Call();
            processor.processAsync(audio(0), first);
            assertNull(first.cancel);
            assertSame(Thread.currentThread(), first.done.get(2, SECONDS));
            var overflow = new Call();
            processor.processAsync(audio(1), overflow);
            var failure = assertThrows(ExecutionException.class, () -> overflow.done.get(2, SECONDS));
            assertInstanceOf(IllegalArgumentException.class, failure.getCause());
            assertTrue(failure.getCause().getMessage().contains("maxAudioBytes"));
        }
    }

    @Test void audioBehindAnUploadStillWaitsInTheBoundedFifo() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        route("/audio/transcriptions", exchange -> {
            int number = calls.getAndIncrement();
            checkUpload(exchange.getRequestBody().readAllBytes(), number, 1);
            if (number == 0) {
                entered.countDown();
                try { assertTrue(release.await(5, SECONDS)); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
            }
            respond(exchange, 200, "application/json", "{\"text\":\"ok\"}");
        });
        try (var processor = stage(640)) {
            var upload = new Call();
            var pending = new Call();
            try {
                processor.processAsync(audio(0), new Call());
                processor.processAsync(BOUNDARY, upload);
                assertTrue(entered.await(3, SECONDS));
                processor.processAsync(audio(1), pending);
                assertNotNull(pending.cancel);
                assertFalse(pending.done.isDone());
                assertThrows(RejectedExecutionException.class, () -> processor.processAsync(audio(2), new Call()));
            } finally { release.countDown(); }
            assertSame(upload.done.get(3, SECONDS), pending.done.get(3, SECONDS));
            var next = new Call();
            processor.processAsync(BOUNDARY, next);
            next.done.get(3, SECONDS);
            assertEquals(2, calls.get());
            var transcript = assertInstanceOf(Frame.Transcript.class, next.results.get(0));
            assertEquals(20, transcript.startMillis());
            assertEquals(40, transcript.endMillis());
            assertEquals(List.of(transcript, BOUNDARY), next.results);
        }
    }

    @Test void resetJoinsTheWorkerAndRestoresLocalProcessingAfterCancellation() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var processor = stage(640)) {
            var hold = new Call() {
                @Override public boolean tryEmit(Frame frame) {
                    entered.countDown();
                    try { return release.await(5, SECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
                }
            };
            try {
                processor.processAsync(new Frame.Text("hold"), hold);
                assertTrue(entered.await(3, SECONDS));
                var pending = new Call();
                processor.processAsync(audio(0), pending);
                pending.cancel.close();
                hold.cancel.close();
                processor.onInterrupt();
                assertFalse(pending.done.isDone());
            } finally { release.countDown(); }
            var fresh = new Call();
            processor.processAsync(audio(0), fresh);
            assertNull(fresh.cancel);
            assertSame(Thread.currentThread(), fresh.done.get(2, SECONDS));
        }
    }

    private static class Call implements AsyncEmitter {
        final CompletableFuture<Thread> done = new CompletableFuture<>();
        final List<Frame> results = new ArrayList<>();
        AutoCloseable cancel;

        @Override public void onCancel(AutoCloseable action) { cancel = action; }
        @Override public boolean isCancelled() { return false; }
        @Override public boolean tryEmit(Frame frame) { return results.add(frame); }
        @Override public void complete() { done.complete(Thread.currentThread()); }
        @Override public void fail(Throwable failure) { done.completeExceptionally(failure); }
    }
}
