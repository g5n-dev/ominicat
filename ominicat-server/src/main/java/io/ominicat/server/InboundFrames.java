package io.ominicat.server;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufInputStream;
import io.netty.buffer.ByteBufUtil;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Decode synchronously while the channel handler owns the original message. */
final class InboundFrames {
    private InboundFrames() {}

    static Frame decode(FrameCodec codec, TextWebSocketFrame message) throws IOException {
        ByteBuf bytes = message.content();
        // Keep small controls and Netty's established UTF-8 replacement semantics.
        if (bytes.readableBytes() < 512
                || !ByteBufUtil.isText(bytes, bytes.readerIndex(), bytes.readableBytes(), StandardCharsets.US_ASCII)) {
            return codec.decode(message.text());
        }
        // No retained reference, no changes to the frame's reader index. Jackson
        // consumes the full document and the returned media owns its own bytes.
        try (var input = new ByteBufInputStream(bytes.slice())) {
            return codec.decodeAscii(input);
        }
    }
}
