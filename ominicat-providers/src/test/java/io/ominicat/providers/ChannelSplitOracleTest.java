package io.ominicat.providers;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ReadOnlyBufferException;
import java.util.ArrayList;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ChannelSplitOracleTest {
    @Test void everySupportedChannelCountPreservesSamplesWithoutSharingMutableStorage() throws Exception {
        var random = new Random(41298L);
        for (int channels = 1; channels <= 32; channels++) {
            String names = IntStream.range(0, channels).mapToObj(i -> "s" + i).collect(Collectors.joining(","));
            for (boolean named : new boolean[]{false, true}) {
                var split = new AudioChannelSplitFactory().create(named ? Map.of("streamIds", names) : Map.of());
                for (int samples : new int[]{1, 2, 3, 7, 8, 9, 320, 321, 1025}) {
                    byte[] raw = new byte[channels * samples * 2];
                    random.nextBytes(raw);
                    long start = named ? 724813L : -1;
                    var input = new Frame.Audio(ByteBuffer.wrap(raw), 44100, channels, "s0", start);
                    var outputs = new ArrayList<Frame.Audio>();
                    split.process(input, frame -> outputs.add((Frame.Audio) frame));
                    assertEquals(channels, outputs.size());
                    // Read after every channel and a later invocation have completed.
                    split.process(new Frame.Audio(ByteBuffer.allocate(raw.length), 44100, channels), ignored -> {});
                    for (int channel = 0; channel < channels; channel++) {
                        var mono = outputs.get(channel);
                        assertEquals(1, mono.channels());
                        assertEquals(44100, mono.sampleRate());
                        assertEquals(start, mono.startSample());
                        assertEquals(named ? "s" + channel : "s0/ch-" + channel, mono.streamId());
                        ByteBuffer data = mono.data();
                        assertEquals(ByteOrder.LITTLE_ENDIAN, data.order());
                        assertThrows(ReadOnlyBufferException.class, () -> data.put(0, (byte) 0));
                        assertEquals(samples * 2, data.remaining());
                        for (int i = channel * 2; i < raw.length; i += channels * 2) {
                            assertEquals(raw[i], data.get());
                            assertEquals(raw[i + 1], data.get());
                        }
                        assertFalse(data.hasRemaining());
                    }
                    assertEquals(ByteBuffer.wrap(raw), input.data());
                }
            }
        }
    }

    @Test void aFailedSinkStopsRemainingChannelsAndDoesNotContaminateTheNextFrame() throws Exception {
        var split = new AudioChannelSplitFactory().create(Map.of());
        var input = new Frame.Audio(ByteBuffer.wrap(new byte[]{1, 2, 3, 4, 5, 6}), 16000, 3);
        var output = new ArrayList<Frame.Audio>();
        var failure = new IOException("sink");
        assertSame(failure, assertThrows(IOException.class, () -> split.process(input, frame -> {
            output.add((Frame.Audio) frame);
            throw failure;
        })));
        assertEquals(1, output.size());
        split.process(new Frame.Audio(ByteBuffer.wrap(new byte[12]), 16000, 3), f -> output.add((Frame.Audio) f));
        assertEquals(4, output.size());
        assertEquals(ByteBuffer.wrap(new byte[]{1, 2}), output.get(0).data());
        for (var mono : output.subList(1, 4)) assertEquals(ByteBuffer.allocate(4), mono.data());
    }
}
