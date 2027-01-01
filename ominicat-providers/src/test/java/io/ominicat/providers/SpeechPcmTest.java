package io.ominicat.providers;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import io.ominicat.core.Processor;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class SpeechPcmTest extends ProviderHttpTestSupport {
    private static final String PATH = "/audio/speech";
    private static final Frame END = new Frame.Control(Frame.Signal.END);
    private static final Frame BOUNDARY = new Frame.Control(Frame.Signal.TURN_END);

    private Processor processor(String... settings) {
        var config = options(settings);
        config.putIfAbsent("pcmChunkMillis", "20");
        return new SpeechFactory().create(config);
    }

    private static byte[] samples(int bytes) {
        byte[] data = new byte[bytes];
        new Random(47L * bytes).nextBytes(data);
        return data;
    }

    private static void feed(Processor processor, String message) throws Exception {
        processor.process(new Frame.Text(message), frame -> assertEquals(new Frame.Text(message), frame));
    }

    private static void audio(Frame actual, byte[] expected, long first) {
        var frame = assertInstanceOf(Frame.Audio.class, actual);
        assertEquals(24000, frame.sampleRate());
        assertEquals(1, frame.channels());
        assertEquals("speech", frame.streamId());
        assertEquals(first, frame.startSample());
        assertTrue(frame.data().isReadOnly());
        assertEquals(ByteBuffer.wrap(expected), frame.data());
    }

    @Test void fullChunkBeforeEofWithOneByteSplitAndACompleteShortTail() throws Exception {
        var first = new CountDownLatch(1);
        byte[] all = samples(1926);
        route(PATH, exchange -> {
            var body = CompatibleClient.JSON.readTree(exchange.getRequestBody());
            assertEquals("a sentence", body.path("input").asText());
            exchange.sendResponseHeaders(200, 0);
            try (var stream = exchange.getResponseBody()) {
                stream.write(all, 0, 959);
                stream.flush();
                stream.write(all, 959, 2);
                stream.flush();
                await(first);
                stream.write(all, 961, all.length - 961);
            }
        });
        var stage = processor();
        feed(stage, "a ");
        feed(stage, "sentence");
        var seen = new ArrayList<Frame>();
        stage.process(BOUNDARY, frame -> {
            seen.add(frame);
            if (seen.size() == 1) first.countDown();
        });
        assertEquals(4, seen.size());
        audio(seen.get(0), Arrays.copyOfRange(all, 0, 960), 0);
        audio(seen.get(1), Arrays.copyOfRange(all, 960, 1920), 480);
        audio(seen.get(2), Arrays.copyOfRange(all, 1920, 1926), 960);
        assertEquals(BOUNDARY, seen.get(3));
    }

    @Test void successfulChunksRespectTheConfiguredDurationAndOffsetAcrossTurns() throws Exception {
        int[] sizes = {2, 478, 480, 482, 960, 4098, 16382, 48000, 96002};
        var index = new AtomicInteger();
        route(PATH, exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "application/octet-stream", samples(sizes[index.getAndIncrement() % sizes.length]));
        });
        for (int millis : new int[]{10, 47, 1000}) {
            var stage = processor("pcmChunkMillis", Integer.toString(millis));
            long start = 0;
            for (int size : sizes) {
                var output = new ArrayList<Frame>();
                feed(stage, "another");
                stage.process(BOUNDARY, output::add);
                byte[] all = samples(size);
                int n = 0;
                for (int i = 0; i < size; i += millis * 48) {
                    int end = Math.min(i + millis * 48, size);
                    audio(output.get(n++), Arrays.copyOfRange(all, i, end), start + i / 2);
                }
                assertEquals(BOUNDARY, output.get(n));
                assertEquals(n + 1, output.size());
                start += size / 2;
                stage.process(new Frame.Control(Frame.Signal.INTERRUPT), ignored -> {});
            }
        }
        assertEquals(3 * sizes.length, index.get());
    }

    @Test void zeroKeepsWholeTurnIdentityAndOnlySpeechAcceptsTheOption() throws Exception {
        byte[] bytes = samples(3842);
        route(PATH, exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "application/octet-stream", bytes);
        });
        for (String invalid : List.of("-1", "1", "9", "1001", "none")) {
            assertThrows(IllegalArgumentException.class, () -> processor("pcmChunkMillis", invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> new ChatFactory().create(options("pcmChunkMillis", "20")));
        var output = new ArrayList<Frame>();
        var stage = processor("pcmChunkMillis", "0");
        feed(stage, "buffered");
        stage.process(END, output::add);
        assertEquals(List.of(new Frame.Audio(ByteBuffer.wrap(bytes), 24000, 1), END), output);
    }

    @Test void invalidOrOversizedTailsCannotDeliverABoundaryOrReplayAcceptedChunks() throws Exception {
        int[] sizes = {0, 1, 959, 961, 1025, 1024};
        var index = new AtomicInteger();
        route(PATH, exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "application/octet-stream", samples(sizes[index.getAndIncrement()]));
        });
        var stage = processor("maxResponseBytes", "1024");
        for (int size : sizes) {
            var seen = new ArrayList<Frame>();
            feed(stage, "test");
            if (size == 1024) {
                stage.process(END, seen::add);
                assertEquals(3, seen.size());
                audio(seen.get(0), Arrays.copyOf(samples(size), 960), 960);
                audio(seen.get(1), Arrays.copyOfRange(samples(size), 960, 1024), 1440);
                assertEquals(END, seen.get(2));
            } else {
                if (size > 1024) assertThrows(IOException.class, () -> stage.process(BOUNDARY, seen::add));
                else assertThrows(ProviderException.class, () -> stage.process(BOUNDARY, seen::add));
                assertEquals(size < 960 ? 0 : 1, seen.size());
                if (size > 960) audio(seen.get(0), Arrays.copyOf(samples(size), 960), size == 961 ? 0 : 480);
            }
        }
    }

    @Test void stalledPartialSampleExpiresAndANewTurnUsesFreshBytesAndDeadline() throws Exception {
        var release = new CountDownLatch(1);
        var count = new AtomicInteger();
        route(PATH, exchange -> {
            var input = CompatibleClient.JSON.readTree(exchange.getRequestBody()).path("input").asText();
            if (count.incrementAndGet() == 1) {
                exchange.sendResponseHeaders(200, 0);
                try (var out = exchange.getResponseBody()) {
                    out.write(samples(961));
                    out.flush();
                    await(release);
                }
            } else {
                assertEquals("fresh", input);
                respond(exchange, 200, "application/octet-stream", samples(42));
            }
        });
        var stage = processor("bodyIdleTimeoutMillis", "300");
        try {
            var output = new ArrayList<Frame>();
            feed(stage, "discard");
            assertThrows(HttpTimeoutException.class, () -> stage.process(BOUNDARY, output::add));
            assertEquals(1, output.size());
            audio(output.get(0), Arrays.copyOf(samples(961), 960), 0);
            stage.onInterrupt();
            feed(stage, "fresh");
            stage.process(END, output::add);
            assertEquals(3, output.size());
            audio(output.get(1), samples(42), 480);
            assertEquals(END, output.get(2));
        } finally { release.countDown(); }
    }

    @Test void aSinkFailureStopsTheRequestBeforeAnyOtherOutput() throws Exception {
        var count = new AtomicInteger();
        route(PATH, exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "application/octet-stream", samples(count.incrementAndGet() == 1 ? 3840 : 32));
        });
        var stage = processor();
        feed(stage, "first");
        var failure = new IOException("downstream unavailable");
        var output = new ArrayList<Frame>();
        assertSame(failure, assertThrows(IOException.class, () -> stage.process(BOUNDARY, frame -> {
            output.add(frame);
            throw failure;
        })));
        assertEquals(1, output.size());
        audio(output.get(0), Arrays.copyOf(samples(3840), 960), 0);
        feed(stage, "second");
        stage.process(END, output::add);
        assertEquals(3, output.size());
        audio(output.get(1), samples(32), 480);
        assertEquals(END, output.get(2));
        assertEquals(2, count.get());
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(5, SECONDS)); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new AssertionError(interrupted); }
    }
}
