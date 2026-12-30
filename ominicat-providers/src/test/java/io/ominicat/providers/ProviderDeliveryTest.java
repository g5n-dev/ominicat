package io.ominicat.providers;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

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

    @Test void expiryDuringThePcmSnapshotCannotStartOutput() throws Exception {
        try (var stale = body(new byte[80], expiresAfterRead())) {
            var error = assertThrows(IOException.class, () -> SpeechFactory.readAudio(stale));
            assertEquals("provider response deadline exceeded", error.getMessage());
        }
        try (var fresh = body(new byte[80], () -> false)) {
            assertEquals(80, SpeechFactory.readAudio(fresh).data().remaining());
        }
    }
}
