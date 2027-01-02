package io.ominicat.providers;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import java.nio.ByteBuffer;

/** Per-processor synthesized PCM. Unpublished bytes live only for one response. */
final class SpeechPcm {
    private static final int RATE = 24_000;
    private final int chunkBytes;
    private long nextSample;

    SpeechPcm(int millis) {
        if (millis != 0 && (millis < 10 || millis > 1000)) {
            throw new IllegalArgumentException("pcmChunkMillis must be 0 or in 10..1000");
        }
        chunkBytes = millis * (RATE / 1000) * Short.BYTES;
    }

    void emit(CompatibleClient.Response response, FrameSink next) throws Exception {
        if (chunkBytes == 0) {
            byte[] bytes = response.bytes();
            validate(bytes.length);
            var frame = new Frame.Audio(ByteBuffer.wrap(bytes), RATE, 1);
            response.checkActive();
            next.accept(frame);
            return;
        }
        byte[] chunk = new byte[chunkBytes];
        boolean started = false;
        while (true) {
            int size = response.stream().readNBytes(chunk, 0, chunk.length);
            response.checkActive();
            if (size == 0 && started) return;
            validate(size);
            // Audio takes a snapshot. Reserve its position before handing control
            // downstream, even when a sink fails after observing this chunk.
            var frame = new Frame.Audio(ByteBuffer.wrap(chunk, 0, size), RATE, 1, "speech", nextSample);
            response.checkActive();
            nextSample = Math.addExact(nextSample, size / Short.BYTES);
            next.accept(frame);
            if (size < chunk.length) return;
            // A partial read is byte activity. Only a delivered packet starts
            // a new wait for another complete packet or end of stream.
            response.budget().progress();
            started = true;
        }
    }

    private static void validate(int size) {
        if (size == 0 || size % Short.BYTES != 0) throw new ProviderException("provider returned invalid PCM", 502);
    }
}
