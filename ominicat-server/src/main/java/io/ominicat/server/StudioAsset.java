package io.ominicat.server;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.io.IOException;

/** Only fixed, packaged Studio files can be served. Request data never selects a classpath path. */
enum StudioAsset {
    INDEX("/web/index.html", "text/html; charset=utf-8"),
    STYLE("/web/console.css", "text/css; charset=utf-8"),
    SCRIPT("/web/console.js", "application/javascript; charset=utf-8");

    private final String path;
    private final String contentType;
    private volatile byte[] content;

    StudioAsset(String path, String contentType) {
        this.path = path;
        this.contentType = contentType;
    }

    String contentType() { return contentType; }

    /** Each response owns its indices and reference count. Only the packaged bytes are shared. */
    ByteBuf body() throws IOException {
        byte[] bytes = content;
        if (bytes == null) {
            // Concurrent cold loads may read the same immutable resource. Never hold a lock
            // across class-loader I/O and never remember a failed read.
            try (var input = StudioAsset.class.getResourceAsStream(path)) {
                if (input == null) throw new IOException("Missing web resource");
                bytes = input.readAllBytes();
            }
            content = bytes;
        }
        return Unpooled.wrappedBuffer(bytes).asReadOnly();
    }
}
