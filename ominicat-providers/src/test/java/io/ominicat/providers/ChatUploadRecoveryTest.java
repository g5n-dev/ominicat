package io.ominicat.providers;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import io.ominicat.core.Pipeline;
import io.ominicat.core.SessionOptions;
import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(25)
class ChatUploadRecoveryTest extends ProviderHttpTestSupport {
    @Test void aNewTurnCompletesWhileThePreviousPeerStillHoldsAnImageRequest() throws Exception {
        var requests = new AtomicInteger();
        var partial = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var retired = new CountDownLatch(1);
        route("/chat/completions", exchange -> {
            int index = requests.incrementAndGet();
            long length = Long.parseLong(exchange.getRequestHeaders().getFirst("Content-Length"));
            if (index == 1) {
                try {
                    assertTrue(length > 4 * 1024 * 1024);
                    assertEquals(32768, exchange.getRequestBody().readNBytes(32768).length);
                    partial.countDown();
                    assertTrue(release.await(15, SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                } finally {
                    exchange.close();
                    retired.countDown();
                }
                return;
            }
            assertEquals(2, index);
            assertTrue(length < 4096);
            byte[] bytes = exchange.getRequestBody().readAllBytes();
            assertEquals(length, bytes.length);
            var messages = CompatibleClient.JSON.readTree(bytes).get("messages");
            assertEquals("replacement", messages.get(1).get("content").textValue());
            respond(exchange, 200, "text/event-stream", event("fresh") + "data: [DONE]\n\n");
        });

        var chat = new ChatFactory().create(options("timeoutSeconds", "30"));
        var replies = new ArrayBlockingQueue<Frame>(4);
        try (var session = Pipeline.builder().add(chat).build()
                .openSession(new SessionOptions(2), replies::add)) {
            var image = new Frame.Image(ByteBuffer.allocate(4 * 1024 * 1024), "image/png");
            assertTrue(session.trySubmit(image));
            assertTrue(partial.await(5, SECONDS));
            session.interrupt();
            assertTrue(session.trySubmit(new Frame.Text("replacement")));
            assertEquals(new Frame.Text("fresh"), replies.poll(5, SECONDS));
            assertEquals(new Frame.Control(Frame.Signal.TURN_END), replies.poll(2, SECONDS));
            assertEquals(1, retired.getCount());
            release.countDown();
            assertTrue(retired.await(5, SECONDS));
            session.finish();
            session.completion().get(3, SECONDS);
            assertTrue(replies.isEmpty());
            assertEquals(2, requests.get());
            assertEquals(1, session.metrics().cancelled());
            assertEquals(1, session.metrics().processed());
            assertEquals(0, session.metrics().failed());
        } finally { release.countDown(); }
    }
}
