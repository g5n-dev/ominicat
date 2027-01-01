package io.ominicat.server;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.std.ByteBufferSerializer;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Base64;

/** Writes one Base64 string. Only audio and image wire records opt into this serializer. */
final class MediaBytes extends ByteBufferSerializer {
    private static final long serialVersionUID = 1L;
    // Keep scratch arrays small for short PCM packets. Both sizes consume whole triples.
    private static final int PACKET_BLOCK = 96;
    private static final int BULK_BLOCK = 384;

    @Override public void serialize(ByteBuffer data, JsonGenerator json, SerializerProvider serializers)
            throws IOException {
        // The public String encoder and short packets keep the normal Jackson path.
        if (data.remaining() < PACKET_BLOCK || !(json.getOutputTarget() instanceof OutputStream output)) {
            super.serialize(data, json, serializers);
            return;
        }
        // FrameCodec owns this UTF-8 stream. Enter one JSON value, flush all
        // preceding bytes, then write only the standard (JSON-safe) Base64
        // alphabet. A multiple of three keeps padding exclusive to the tail.
        json.writeRawValue("\"");
        json.flush();
        var encoder = Base64.getEncoder();
        int block = data.remaining() < 1536 ? PACKET_BLOCK : BULK_BLOCK;
        byte[] source = new byte[block];
        byte[] encoded = new byte[block / 3 * 4];
        while (data.remaining() >= block) {
            data.get(source);
            output.write(encoded, 0, encoder.encode(source, encoded));
        }
        if (data.hasRemaining()) {
            var tail = new byte[data.remaining()];
            data.get(tail);
            output.write(encoded, 0, encoder.encode(tail, encoded));
        }
        json.writeRaw('"');
    }
}
