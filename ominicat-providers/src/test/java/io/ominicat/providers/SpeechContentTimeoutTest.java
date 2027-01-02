package io.ominicat.providers;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(12)
class SpeechContentTimeoutTest extends ProviderHttpTestSupport {
    private static final String CONTENT = "contentIdleTimeoutMillis";
    private static final Frame.Text INPUT = new Frame.Text("test");
    private static final Frame.Control END = new Frame.Control(Frame.Signal.TURN_END);

    @ParameterizedTest @ValueSource(ints = {0, 1})
    void aTrickleCannotRenewTheFirstOrLaterPacketBudgetAndTheNextResponseStartsFresh(int complete)
            throws Exception {
        var calls = new AtomicInteger();
        var fragments = new AtomicInteger();
        var stop = new CountDownLatch(1);
        byte[] fresh = {1, 2, 3, 4};
        route("/audio/speech", exchange -> {
            exchange.getRequestBody().readAllBytes();
            if (calls.incrementAndGet() > 1) {
                respond(exchange, 200, "audio/pcm", fresh);
                return;
            }
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                if (complete != 0) out.write(new byte[960]);
                for (int i = 0; i < 40; i++) {
                    out.write(i);
                    out.flush();
                    fragments.incrementAndGet();
                    if (stop.await(100, MILLISECONDS)) return;
                }
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        var frames = new ArrayList<Frame>();
        try (var speech = new SpeechFactory().create(options("pcmChunkMillis", "20", CONTENT, "650",
                "bodyIdleTimeoutMillis", "4000", "timeoutSeconds", "7"))) {
            speech.process(INPUT, ignored -> {});
            var expired = assertThrows(HttpTimeoutException.class, () -> speech.process(END, frames::add));
            assertEquals(ProviderTimeout.CONTENT_IDLE, ProviderTimeout.from(expired).orElseThrow());
            assertTrue(fragments.get() >= 2);
            assertEquals(complete, frames.size());
            if (complete > 0) {
                var packet = assertInstanceOf(Frame.Audio.class, frames.get(0));
                assertEquals(0, packet.startSample());
                assertEquals(960, packet.data().remaining());
            }
            frames.clear();
            speech.process(INPUT, ignored -> {});
            speech.process(END, frames::add);
            assertEquals(2, calls.get());
            var reply = assertInstanceOf(Frame.Audio.class, frames.get(0));
            assertEquals(ByteBuffer.wrap(fresh), reply.data());
            assertEquals(complete * 480L, reply.startSample());
            assertEquals(List.of(reply, END), frames);
        } finally { stop.countDown(); }
    }

    @Test void onlySuccessfullyDeliveredFullPacketsRenewTheWait() throws Exception {
        var progress = new AtomicInteger();
        var budget = new ResponseBudget() {
            @Override public boolean timedOut() { return false; }
            @Override public void progress() { progress.incrementAndGet(); }
        };
        var failure = new IOException("sink");
        var timer = scheduler().schedule(() -> {}, 8, SECONDS);
        try (var response = new CompatibleClient.Response(new ByteArrayInputStream(new byte[1920]),
                timer, 4096, budget, 1920)) {
            assertSame(failure, assertThrows(IOException.class, () -> new SpeechPcm(20).emit(response, frame -> {
                var pcm = assertInstanceOf(Frame.Audio.class, frame);
                assertEquals(pcm.startSample() / 480, progress.get());
                if (pcm.startSample() > 0) throw failure;
            })));
            assertEquals(1, progress.get());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void theFixedBudgetAndByteIdleLimitCanStillWin(boolean active) throws Exception {
        var stop = new CountDownLatch(1);
        route("/audio/speech", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                do {
                    out.write(new byte[active ? 960 : 1]);
                    out.flush();
                } while (!stop.await(active ? 100 : 5000, MILLISECONDS));
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        var packets = new AtomicInteger();
        try (var speech = new SpeechFactory().create(options("pcmChunkMillis", "20", CONTENT, "3000",
                "bodyIdleTimeoutMillis", active ? "4000" : "400", "timeoutSeconds", active ? "1" : "7"))) {
            speech.process(INPUT, ignored -> {});
            var expired = assertThrows(IOException.class, () -> speech.process(END, frame -> {
                assertInstanceOf(Frame.Audio.class, frame);
                packets.incrementAndGet();
            }));
            assertEquals(active ? ProviderTimeout.BODY : ProviderTimeout.BODY_IDLE,
                    ProviderTimeout.from(expired).orElseThrow());
            assertEquals(active, packets.get() > 0);
        } finally { stop.countDown(); }
    }

    @Test void aPositivePacketWaitRequiresChunkedSpeech() throws Exception {
        var speech = new SpeechFactory();
        for (String value : List.of("-1", "300001", "1.2", "")) {
            assertThrows(IllegalArgumentException.class,
                    () -> speech.create(options("pcmChunkMillis", "20", CONTENT, value)));
        }
        assertThrows(IllegalArgumentException.class, () -> speech.create(options(CONTENT, "1")));
        speech.create(options(CONTENT, "0")).close();
        speech.create(options("pcmChunkMillis", "20", CONTENT, "300000")).close();
    }
}
