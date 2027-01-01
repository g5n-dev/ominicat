package io.ominicat.server;

import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.ominicat.core.Frame;
import java.io.IOException;
import java.io.Writer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Encode a single JSON character stream with the same replacement policy as String.getBytes(UTF_8). */
final class ResultOutput extends Writer {
    private final CharsetEncoder encoder = StandardCharsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.REPLACE);
    private final ByteBuf content;
    private char pending;

    ResultOutput(ByteBuf content) { this.content = content; }

    /** Own the capped buffer until a complete frame takes it, including on serializer failure. */
    static TextWebSocketFrame encode(FrameCodec codec, Frame frame, ByteBuf content) throws IOException {
        boolean transferred = false;
        try {
            codec.writeResult(new ResultOutput(content), frame);
            var message = new TextWebSocketFrame(content);
            transferred = true;
            return message;
        } catch (Oversize rejected) {
            return null;
        } finally {
            if (!transferred) content.release();
        }
    }

    @Override public void write(char[] text, int offset, int length) throws IOException {
        if (length > 0) writeChars(CharBuffer.wrap(text, offset, length));
    }

    @Override public void write(String text, int offset, int length) throws IOException {
        if (length > 0) writeChars(CharBuffer.wrap(text, offset, offset + length));
    }

    private void writeChars(CharBuffer chars) throws IOException {
        // Jackson may split a valid pair across two writes. The encoder leaves
        // one trailing high surrogate unread until the next character arrives.
        if (pending != 0) {
            char high = pending;
            pending = 0;
            if (Character.isLowSurrogate(chars.charAt(0))) {
                append(CharBuffer.wrap(new char[] {high, chars.get()}));
            } else {
                replacement();
            }
        }
        append(chars);
    }

    private void append(CharBuffer chars) throws IOException {
        while (chars.hasRemaining()) {
            if (chars.remaining() > content.maxWritableBytes()) throw new Oversize();
            content.ensureWritable(chars.remaining());
            var bytes = content.nioBuffer(content.writerIndex(), content.writableBytes());
            var result = encoder.encode(chars, bytes, false);
            content.writerIndex(content.writerIndex() + bytes.position());
            if (result.isError()) result.throwException();
            if (result.isUnderflow()) {
                if (chars.hasRemaining()) pending = chars.get();
                return;
            }
            if (content.capacity() == content.maxCapacity()) throw new Oversize();
            content.ensureWritable(content.writableBytes() + 1);
        }
    }

    private void replacement() throws Oversize {
        if (content.maxWritableBytes() == 0) throw new Oversize();
        content.writeByte('?');
    }

    @Override public void flush() { }

    @Override public void close() throws IOException {
        if (pending != 0) {
            pending = 0;
            replacement();
        }
    }

    /** Abort serialization immediately, including when the remaining fields are large. */
    private static final class Oversize extends IOException {
        @Override public synchronized Throwable fillInStackTrace() { return this; }
    }
}
