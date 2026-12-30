package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import java.nio.ReadOnlyBufferException;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class StudioAssetTest {
    @Test void responseBuffersShareNoCursorOrLifetime() throws Exception {
        for (var asset : StudioAsset.values()) {
            var first = asset.body();
            var second = asset.body();
            try {
                var content = ByteBufUtil.getBytes(first);
                assertTrue(first.isReadOnly());
                assertThrows(ReadOnlyBufferException.class, () -> first.setByte(0, 0));
                first.skipBytes(first.readableBytes());
                assertTrue(first.release());
                assertEquals(1, second.refCnt());
                assertEquals(0, second.readerIndex());
                assertArrayEquals(content, ByteBufUtil.getBytes(second));
            } finally {
                if (first.refCnt() > 0) first.release();
                second.release();
            }
        }
    }

    @Test void concurrentReadersSeeTheExactShippedFiles() throws Exception {
        var workers = Executors.newFixedThreadPool(4);
        try {
            var paths = Map.of(StudioAsset.INDEX, "/web/index.html",
                    StudioAsset.STYLE, "/web/console.css", StudioAsset.SCRIPT, "/web/console.js");
            for (var asset : StudioAsset.values()) {
                byte[] file;
                try (var stream = getClass().getResourceAsStream(paths.get(asset))) {
                    assertNotNull(stream);
                    file = stream.readAllBytes();
                }
                Callable<Void> read = () -> {
                    ByteBuf body = asset.body();
                    try {
                        assertEquals(file.length, body.readableBytes());
                        byte[] bytes = new byte[file.length];
                        body.readBytes(bytes);
                        assertArrayEquals(file, bytes);
                    } finally { assertTrue(body.release()); }
                    return null;
                };
                for (var request : workers.invokeAll(Collections.nCopies(32, read))) {
                    request.get(3, TimeUnit.SECONDS);
                }
            }
        } finally {
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(3, TimeUnit.SECONDS));
        }
    }
}
