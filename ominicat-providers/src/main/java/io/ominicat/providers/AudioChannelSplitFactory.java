package io.ominicat.providers;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.ConcurrentProcessorFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Map;

/** Deinterleaves PCM channels into independently identified mono streams. */
public final class AudioChannelSplitFactory implements ConcurrentProcessorFactory {
    @Override public String type() { return "audio-channel-split"; }
    @Override public Processor create(Map<String, String> options) {
        Options.allowed(options, "streamIds");
        String[] names = options.getOrDefault("streamIds", "").isBlank() ? new String[0]
                : options.get("streamIds").split(",", -1);
        if (Arrays.stream(names).anyMatch(String::isBlank) || Arrays.stream(names).distinct().count() != names.length) {
            throw new IllegalArgumentException("streamIds must be nonblank and unique");
        }
        return (frame, next) -> {
            if (!(frame instanceof Frame.Audio audio)) { next.accept(frame); return; }
            if (names.length != 0 && names.length != audio.channels()) throw new IllegalArgumentException("streamIds count must match channel count");
            split(audio, names, next);
        };
    }

    private static void split(Frame.Audio audio, String[] names, FrameSink next) throws Exception {
        int channels = audio.channels();
        if (channels == 1) {
            String id = streamId(audio, names, 0);
            next.accept(id.equals(audio.streamId()) ? audio
                    : new Frame.Audio(audio.data(), audio.sampleRate(), 1, id, audio.startSample()));
            return;
        }
        ByteBuffer source = audio.data();
        int samples = source.remaining() / (2 * channels);
        // Audio takes an immutable snapshot. Reuse only this call's scratch space.
        ByteBuffer mono = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int channel = 0; channel < channels; channel++) {
            int offset = channel * 2;
            for (int dest = 0; dest < samples * 2; dest += 2) {
                mono.putShort(dest, source.getShort(offset));
                offset += channels * 2;
            }
            next.accept(new Frame.Audio(mono, audio.sampleRate(), 1,
                    streamId(audio, names, channel), audio.startSample()));
        }
    }

    private static String streamId(Frame.Audio audio, String[] names, int channel) {
        return names.length == 0 ? audio.streamId() + "/ch-" + channel : names[channel];
    }
}
