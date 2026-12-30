package io.ominicat.providers;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.FallbackProcessor;
import io.ominicat.core.Frame;
import io.ominicat.core.Pipeline;
import io.ominicat.core.SessionOptions;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@Timeout(15)
class TranscriptionRecoveryTest extends ProviderHttpTestSupport {
    private static final Frame.Control END = new Frame.Control(Frame.Signal.TURN_END);

    @Test void timeoutOnOneTrackCannotCarryAnotherTracksAudioIntoANewTurn() throws Exception {
        List<byte[]> requests = new CopyOnWriteArrayList<>();
        var release = new CountDownLatch(1);
        route("/audio/transcriptions", exchange -> {
            requests.add(samples(exchange.getRequestBody().readAllBytes()));
            if (requests.size() > 1) {
                respond(exchange, 200, "application/json", "{\"text\":\"new\"}");
                return;
            }
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write('{');
            exchange.getResponseBody().flush();
            try { release.await(8, TimeUnit.SECONDS); }
            catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        List<Frame> output = new ArrayList<>();
        try (var stage = new TranscriptionFactory().create(options("bodyIdleTimeoutMillis", "500",
                "timeoutSeconds", "5", "maxAudioBytes", "640"))) {
            stage.process(audio("a", 1), output::add);
            stage.process(audio("b", 2), output::add);
            assertThrows(HttpTimeoutException.class, () -> stage.process(END, output::add));
            assertTrue(output.isEmpty());
            assertEquals(1, requests.size());
            assertArrayEquals(pcm(1), requests.get(0));
            // Reuse the processor before the old response finishes. No explicit interrupt is needed.
            stage.process(audio("b", 3), output::add);
            stage.process(END, output::add);
            assertEquals(2, requests.size());
            assertArrayEquals(pcm(3), requests.get(1));
            verifyTurn(output, "b:1");
            output.clear();
            stage.process(audio("a", 4), output::add);
            stage.process(END, output::add);
            assertEquals(3, requests.size());
            assertArrayEquals(pcm(4), requests.get(2));
            verifyTurn(output, "a:2");
        } finally { release.countDown(); }
    }

    @Test void successfulFallbackKeepsTheSessionButCannotResubmitAStaleTrack() throws Exception {
        List<byte[]> requests = new CopyOnWriteArrayList<>();
        route("/audio/transcriptions", exchange -> {
            requests.add(samples(exchange.getRequestBody().readAllBytes()));
            respond(exchange, requests.size() == 1 ? 503 : 200, "application/json", "{\"text\":\"new\"}");
        });
        var backup = new Frame.Text("transcription unavailable");
        var stage = new FallbackProcessor(new TranscriptionFactory().create(options()),
                (frame, next) -> next.accept(backup));
        List<Frame> output = new CopyOnWriteArrayList<>();
        try (var session = Pipeline.builder().add(stage).build().openSession(SessionOptions.defaults(), output::add)) {
            for (Frame frame : List.of(audio("a", 1), audio("b", 2), END, audio("b", 3), END)) {
                assertTrue(session.trySubmit(frame));
            }
            session.finish();
            session.completion().get(8, TimeUnit.SECONDS);
            assertEquals(2, requests.size());
            assertArrayEquals(pcm(3), requests.get(1));
            assertEquals(3, output.size());
            assertSame(backup, output.get(0));
            verifyTurn(output.subList(1, 3), "b:1");
        }
    }

    @ParameterizedTest
    @EnumSource(value = Frame.Signal.class, names = {"TURN_END", "SPEECH_STOPPED", "END"})
    void failedBoundaryDropsOnlyPendingAudioAndReturnsTheWholeBudget(Frame.Signal signal) throws Exception {
        var requests = new AtomicInteger();
        route("/audio/transcriptions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, requests.incrementAndGet() == 2 ? 503 : 200, "application/json", "{\"text\":\"ok\"}");
        });
        try (var stage = new TranscriptionFactory().create(options("maxAudioBytes", "960"))) {
            List<Frame> output = new ArrayList<>();
            for (String track : List.of("a", "b", "c")) stage.process(audio(track, 1), output::add);
            assertThrows(ProviderException.class, () -> stage.process(new Frame.Control(signal), output::add));
            assertEquals(2, requests.get());
            assertEquals(1, output.size());
            assertEquals("a:1", assertInstanceOf(Frame.Transcript.class, output.get(0)).segmentId());
            output.clear();
            // Configured formats and accepted cursors still apply even to the unsent track.
            assertThrows(IllegalArgumentException.class, () -> stage.process(
                    new Frame.Audio(ByteBuffer.wrap(pcm(2)), 8000, 1, "c", -1), output::add));
            assertThrows(IllegalArgumentException.class, () -> stage.process(
                    new Frame.Audio(ByteBuffer.wrap(pcm(2)), 16000, 1, "c", 0), output::add));
            for (String track : List.of("a", "b", "c")) stage.process(audio(track, 3), output::add);
            stage.process(END, output::add);
            assertEquals(5, requests.get());
            assertEquals(4, output.size());
            assertEquals(List.of("a:2", "b:2", "c:1"), output.subList(0, 3).stream()
                    .map(Frame.Transcript.class::cast).map(Frame.Transcript::segmentId).toList());
            assertSame(END, output.get(3));
        }
    }

    @Test void downstreamFailureDoesNotReplayUnsentTracksOnEmptyBoundary() throws Exception {
        var requests = new AtomicInteger();
        route("/audio/transcriptions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            requests.incrementAndGet();
            respond(exchange, 200, "application/json", "{\"text\":\"ok\"}");
        });
        try (var stage = new TranscriptionFactory().create(options())) {
            List<Frame> output = new ArrayList<>();
            stage.process(audio("a", 1), output::add);
            stage.process(audio("b", 2), output::add);
            IOException stopped = new IOException("consumer stopped");
            assertSame(stopped, assertThrows(IOException.class,
                    () -> stage.process(END, frame -> { throw stopped; })));
            stage.process(END, output::add);
            assertEquals(1, requests.get());
            assertEquals(List.of(END), output);
        }
    }

    private static void verifyTurn(List<Frame> output, String segment) {
        assertEquals(2, output.size());
        var text = assertInstanceOf(Frame.Transcript.class, output.get(0));
        assertEquals(segment, text.segmentId());
        assertEquals(10, text.startMillis());
        assertEquals(20, text.endMillis());
        assertEquals("new", text.text());
        assertSame(END, output.get(1));
    }

    private static Frame.Audio audio(String track, int value) {
        return new Frame.Audio(ByteBuffer.wrap(pcm(value)), 16000, 1, track, -1);
    }

    private static byte[] pcm(int value) {
        byte[] bytes = new byte[320];
        Arrays.fill(bytes, (byte) value);
        return bytes;
    }

    private static byte[] samples(byte[] body) {
        int offset = new String(body, StandardCharsets.ISO_8859_1).indexOf("RIFF");
        assertTrue(offset > 0);
        int length = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).getInt(offset + 40);
        return Arrays.copyOfRange(body, offset + 44, offset + 44 + length);
    }
}
