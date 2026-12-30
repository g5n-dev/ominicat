package io.ominicat.providers;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** One track's pending PCM. The adapter enforces the byte budget across tracks before appending. */
final class PcmUtterance {
    private static final int BLOCK_BYTES = 512;
    private static final int WAV_HEADER_BYTES = 44;
    private static final byte[] RIFF = "RIFF".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] FORMAT = "WAVEfmt ".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DATA = "data".getBytes(StandardCharsets.US_ASCII);
    private List<ByteBuffer> blocks = new ArrayList<>();
    private byte[] tail;
    private int used;
    private int size;

    int size() { return size; }

    /** Borrow an immutable frame view without changing its position or limit. */
    void append(ByteBuffer samples) {
        int start = samples.position();
        int length = samples.remaining();
        size += length;
        if (tail != null) {
            int count = Math.min(BLOCK_BYTES - used, length);
            samples.get(start, tail, used, count);
            used += count;
            start += count;
            length -= count;
            if (used == BLOCK_BYTES) {
                blocks.add(ByteBuffer.wrap(tail));
                tail = null;
                used = 0;
            }
        }
        // Bound metadata even for two-byte inputs. Each saved view accounts for
        // at least one full block, with at most one partial block per track.
        if (length >= BLOCK_BYTES) blocks.add(samples.slice(start, length));
        else if (length > 0) {
            tail = new byte[BLOCK_BYTES];
            samples.get(start, tail, 0, length);
            used = length;
        }
    }

    /** Consume this utterance into the one array handed to the HTTP client. */
    byte[] drainMultipart(String model, String boundary, int rate, int channels) {
        byte[] prefix = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n" + model + "\r\n"
                + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"utterance.wav\"\r\n"
                + "Content-Type: audio/wav\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] suffix = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        int length = Math.addExact(Math.addExact(prefix.length, suffix.length), WAV_HEADER_BYTES + size);
        ByteBuffer request = ByteBuffer.allocate(length);
        request.put(prefix);
        writeWavTo(request, rate, channels);
        request.put(suffix);
        clear();
        return request.array();
    }

    void clear() {
        if (size == 0) return;
        blocks = new ArrayList<>();
        tail = null;
        used = 0;
        size = 0;
    }

    private void writeWavTo(ByteBuffer out, int rate, int channels) {
        out.order(ByteOrder.LITTLE_ENDIAN).put(RIFF).putInt(36 + size)
                .put(FORMAT).putInt(16).putShort((short) 1)
                .putShort((short) channels).putInt(rate).putInt(rate * channels * 2)
                .putShort((short) (channels * 2)).putShort((short) 16)
                .put(DATA).putInt(size);
        for (ByteBuffer block : blocks) out.put(block);
        if (tail != null) out.put(tail, 0, used);
    }
}
