package io.ominicat.providers;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ProviderDeliveryTest {
    private final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1);

    @AfterEach void release() { executor.shutdownNow(); }

    private CompatibleClient.Response body(byte[] data, BooleanSupplier expired) {
        var timer = executor.schedule(() -> { }, 1, TimeUnit.DAYS);
        return new CompatibleClient.Response(new ByteArrayInputStream(data), timer, 4096, expired, data.length);
    }

    // The body read finishes in time. By the next observation the monotonic clock has expired.
    private static BooleanSupplier expiresAfterRead() {
        var observations = new AtomicInteger();
        return () -> observations.incrementAndGet() > 1;
    }

    @Test void transcriptionChecksTheBudgetAfterParsingAndReusesNoPreviousDeadline() throws Exception {
        byte[] bytes = "{\"text\":\"late\"}".getBytes(StandardCharsets.UTF_8);
        try (var stale = body(bytes, expiresAfterRead())) {
            var error = assertThrows(IOException.class, () -> TranscriptionFactory.readTranscript(stale));
            assertEquals("provider response deadline exceeded", error.getMessage());
        }
        try (var fresh = body("{\"text\":\"fresh\"}".getBytes(StandardCharsets.UTF_8), () -> false)) {
            assertEquals("fresh", TranscriptionFactory.readTranscript(fresh));
        }
    }

    @ParameterizedTest @ValueSource(ints = {0, 10})
    void expiryDuringThePcmSnapshotCannotConsumeAPositionOrStartOutput(int millis) throws Exception {
        var pcm = new SpeechPcm(millis);
        var delivered = new ArrayList<Frame>();
        try (var stale = body(new byte[80], expiresAfterRead())) {
            var error = assertThrows(IOException.class, () -> pcm.emit(stale, delivered::add));
            assertEquals("provider response deadline exceeded", error.getMessage());
        }
        assertTrue(delivered.isEmpty());
        try (var fresh = body(new byte[80], () -> false)) {
            pcm.emit(fresh, delivered::add);
        }
        assertEquals(1, delivered.size());
        assertEquals(millis == 0 ? -1 : 0, assertInstanceOf(Frame.Audio.class, delivered.get(0)).startSample());
    }

    @Test void onlyDeliveredSamplesCountAfterALaterChunkExpires() throws Exception {
        var pcm = new SpeechPcm(10);
        var delivered = new ArrayList<Frame>();
        var afterFirst = new AtomicInteger();
        try (var response = body(new byte[560], () -> !delivered.isEmpty() && afterFirst.incrementAndGet() > 1)) {
            assertThrows(IOException.class, () -> pcm.emit(response, delivered::add));
        }
        assertEquals(1, delivered.size());
        var first = assertInstanceOf(Frame.Audio.class, delivered.get(0));
        assertEquals(480, first.data().remaining());
        try (var fresh = body(new byte[80], () -> false)) {
            pcm.emit(fresh, delivered::add);
        }
        assertEquals(2, delivered.size());
        assertEquals(240, assertInstanceOf(Frame.Audio.class, delivered.get(1)).startSample());
    }
}
