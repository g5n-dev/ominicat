package io.ominicat.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import io.ominicat.core.Frame;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

/** Paced or immediate synthetic PCM with independent byte and position checks on the receiving side. */
final class SynthesisPeer {
    private static final String TURN_END = "{\"type\":\"turn_end\"}";
    private static final int PART = 960; // 20 ms at 24 kHz.
    private static final ObjectMapper JSON = new ObjectMapper();
    private final FrameCodec codec = new FrameCodec();
    private final AtomicInteger requests = new AtomicInteger();
    private final byte[][] audio;
    private final boolean paced;
    private final CountDownLatch[] secondRequests;
    private final int chunkBytes;

    SynthesisPeer(int size, boolean paced, int millis) {
        this(size, paced, millis, null);
    }

    SynthesisPeer(int size, boolean paced, int millis, CountDownLatch[] secondRequests) {
        this.secondRequests = secondRequests;
        this.paced = paced;
        chunkBytes = millis * 48;
        audio = new byte[4][size];
        var random = new Random(8024);
        for (byte[] bytes : audio) random.nextBytes(bytes);
    }

    void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            int index = requests.getAndIncrement();
            var body = JSON.readTree(exchange.getRequestBody());
            if (!body.path("input").asText().equals("turn " + index)
                    || !body.path("response_format").asText().equals("pcm")) throw new IOException("wrong request");
            byte[] bytes = audio[index % audio.length];
            exchange.sendResponseHeaders(200, bytes.length);
            var stream = exchange.getResponseBody();
            if (!paced) {
                stream.write(bytes);
                return;
            }
            long due = System.nanoTime();
            for (int i = 0; i < bytes.length; i += PART) {
                due += 20_000_000;
                long left;
                while ((left = due - System.nanoTime()) > 0) {
                    LockSupport.parkNanos(left);
                    if (Thread.interrupted()) throw new IOException("peer interrupted");
                }
                stream.write(bytes, i, PART);
                stream.flush();
                if (i == 0 && secondRequests != null && index % 2 == 0) {
                    // The second PCM packet may leave only after the target
                    // peer has validated the next utterance or chat request.
                    try {
                        if (!secondRequests[index / 2].await(5, TimeUnit.SECONDS)) {
                            throw new IOException("second request did not arrive");
                        }
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        throw new IOException("peer interrupted", stopped);
                    }
                    due = System.nanoTime();
                }
            }
        }
    }

    int requests() { return requests.get(); }

    int frames() { return chunkBytes == 0 ? 1 : (audio[0].length + chunkBytes - 1) / chunkBytes; }

    long receive(RawWebSocketClient client, int index) throws Exception {
        return receive(client, index, null);
    }

    long receive(RawWebSocketClient client, int index, Callable<Void> afterFirst) throws Exception {
        byte[] expected = audio[index % audio.length];
        long first = 0;
        for (int offset = 0; offset < expected.length; ) {
            int size = chunkBytes == 0 ? expected.length : Math.min(chunkBytes, expected.length - offset);
            var message = client.read();
            if (message.opcode() != 1 || !(codec.decode(message.text()) instanceof Frame.Audio received)
                    || received.sampleRate() != 24000 || received.channels() != 1
                    || !received.streamId().equals(chunkBytes == 0 ? "default" : "speech")
                    || received.startSample() != (chunkBytes == 0 ? -1 : ((long) index * expected.length + offset) / 2)
                    || !received.data().equals(ByteBuffer.wrap(expected, offset, size))) {
                throw new AssertionError("incorrect samples, format or clock");
            }
            if (offset == 0) {
                first = System.nanoTime();
                if (afterFirst != null) afterFirst.call();
            }
            // For the held-response comparison, the first milestone is the
            // second packet of the first reply. Validate all bytes either way.
            if (secondRequests != null && index % 2 == 0 && offset == PART) first = System.nanoTime();
            offset += size;
        }
        if (!client.read().text().equals(TURN_END)) throw new AssertionError("missing boundary");
        return first;
    }
}
