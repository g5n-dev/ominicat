package io.ominicat.providers;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import io.ominicat.core.Frame;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpResponse.BodySubscribers;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ChatRequestTest {
    private static final String MODEL = "模型\"\\\n" + (char) 0;
    private static final String SYSTEM = "read \\\"user\\\" 🚀";
    private static final String PROMPT = "inspect\r\n\t\"}],\"wrong\":true";
    private final ChatRequest request = new ChatRequest(MODEL, 77, SYSTEM, PROMPT);

    @Test void independentlyDecodesEscapedConfigurationAndArbitraryTurnStrings() throws Exception {
        verify("", request.text(""));
        verify(PROMPT, request.text(PROMPT));
        var random = new Random(643912);
        for (int trial = 0; trial < 512; trial++) {
            var text = new StringBuilder();
            for (int i = 0; i < trial; i++) {
                int bound = i % 3 == 0 ? 128 : Character.MAX_VALUE + 1;
                text.append((char) random.nextInt(bound));
            }
            verify(text.toString(), request.text(text.toString()));
        }
    }

    @Test void largeTextRequestsDoNotShareStorageOrPublishCapacityBeyondTheEncodedEnd() throws Exception {
        for (String value : List.of("a".repeat(65536), "示例🚀\n".repeat(8192), "\0".repeat(65536),
                "z".repeat(65535) + '\ud800' + '\\' + "后")) {
            var original = request.text(value);
            byte[] bytes = collect(original);
            verify(value, bytes);
            verify("next", request.text("next"));
            assertArrayEquals(bytes, collect(original));
        }
    }


    @Test void dataUrlsMatchTheJdkAcrossPaddingBoundariesAndPositionedInput() throws Exception {
        var random = new Random(53188);
        for (int size : new int[]{1, 2, 3, 4, 7, 63, 64, 65, 8191, 8192, 8193, 65536, 1048576}) {
            byte[] bytes = new byte[size];
            random.nextBytes(bytes);
            var source = ByteBuffer.allocateDirect(size + 8).position(3).put(bytes).flip().position(3);
            var frame = new Frame.Image(source, "image/x-AZ.0+v");
            source.put(3, (byte) ~bytes[0]);
            var publisher = request.image(frame);
            byte[] body = collect(publisher);
            String url = "data:image/x-AZ.0+v;base64," + Base64.getEncoder().encodeToString(bytes);
            var expected = List.of(Map.of("type", "text", "text", PROMPT),
                    Map.of("type", "image_url", "image_url", Map.of("url", url)));
            verify(expected, body);
            Arrays.fill(body, (byte) 0);
            verify(expected, publisher);
            verify(expected, request.image(frame));
            verify("next", request.text("next"));
        }
    }

    @Test void cancellingAfterOneChunkDoesNotConsumeSubsequentRequests() throws Exception {
        byte[] bytes = new byte[131072];
        new Random(46).nextBytes(bytes);
        var image = new Frame.Image(ByteBuffer.wrap(bytes), "image/png");
        var publisher = request.image(image);
        var expected = collect(publisher);
        var stopped = new CompletableFuture<Integer>();
        publisher.subscribe(new Flow.Subscriber<>() {
            Flow.Subscription subscription;
            @Override public void onSubscribe(Flow.Subscription value) {
                subscription = value;
                value.request(1);
            }
            @Override public void onNext(ByteBuffer buffer) {
                subscription.cancel();
                stopped.complete(buffer.remaining());
            }
            @Override public void onError(Throwable error) { stopped.completeExceptionally(error); }
            @Override public void onComplete() { stopped.complete(0); }
        });
        int first = stopped.get(5, TimeUnit.SECONDS);
        assertTrue(first > 0 && first < expected.length);
        assertArrayEquals(expected, collect(publisher));
        assertArrayEquals(expected, collect(request.image(image)));
        verify("new turn", request.text("new turn"));
    }

    private static byte[] collect(BodyPublisher publisher) throws Exception {
        var sink = BodySubscribers.ofByteArray();
        publisher.subscribe(new Flow.Subscriber<>() {
            @Override public void onSubscribe(Flow.Subscription subscription) { sink.onSubscribe(subscription); }
            @Override public void onNext(ByteBuffer buffer) { sink.onNext(List.of(buffer)); }
            @Override public void onError(Throwable error) { sink.onError(error); }
            @Override public void onComplete() { sink.onComplete(); }
        });
        byte[] wire = sink.getBody().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(wire.length, publisher.contentLength());
        return wire;
    }

    private void verify(Object content, BodyPublisher publisher) throws Exception {
        verify(content, collect(publisher));
    }

    private void verify(Object content, byte[] wire) throws Exception {
        var reference = Map.of("model", MODEL, "stream", true, "max_completion_tokens", 77,
                "messages", List.of(Map.of("role", "system", "content", SYSTEM),
                        Map.of("role", "user", "content", content)));
        JsonNode expected = CompatibleClient.JSON.valueToTree(reference);
        try (var parser = CompatibleClient.JSON.createParser(wire)) {
            parser.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            assertEquals(expected, CompatibleClient.JSON.readTree(parser));
            assertNull(parser.nextToken());
        }
    }
}
