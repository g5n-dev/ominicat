package io.ominicat.providers;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.ConcurrentProcessorFactory;
import java.io.IOException;
import java.net.http.HttpRequest.BodyPublisher;
import java.util.Map;

/** Streaming compatible Chat Completions adapter. Each input is a stateless request. */
public final class ChatFactory implements ConcurrentProcessorFactory {
    @Override public String type() { return "openai-chat"; }
    @Override public Processor create(Map<String, String> options) {
        Options.allowedHttp(options, "systemPrompt", "imagePrompt", "maxOutputTokens", "maxInputChars",
                "contentIdleTimeoutMillis");
        CompatibleClient client = new CompatibleClient(options);
        int contentIdle = Options.integer(options, "contentIdleTimeoutMillis", 0, 0, 300_000);
        int maxTokens = Options.integer(options, "maxOutputTokens", 1024, 1, 16384);
        int maxInputChars = Options.integer(options, "maxInputChars", 65536, 1, 1_000_000);
        ChatRequest request = new ChatRequest(client.model, maxTokens,
                options.getOrDefault("systemPrompt", "Be concise and helpful."),
                options.getOrDefault("imagePrompt", "Describe this image."));
        Processor chat = (frame, next) -> {
            BodyPublisher body;
            if (frame instanceof Frame.Text text) {
                if (text.text().length() > maxInputChars) throw new IllegalArgumentException("text exceeds maxInputChars");
                body = request.text(text.text());
            } else if (frame instanceof Frame.Transcript transcript) {
                if (!transcript.finalResult()) { next.accept(frame); return; }
                if (transcript.text().length() > maxInputChars) throw new IllegalArgumentException("transcript exceeds maxInputChars");
                body = request.text(transcript.text());
            } else if (frame instanceof Frame.Image image) {
                if (image.data().remaining() > client.maxBytes) throw new IllegalArgumentException("image exceeds byte budget");
                body = request.image(image);
            } else { next.accept(frame); return; }
            try (var response = client.post("/chat/completions", body, "application/json", contentIdle)) {
                readStream(response, next);
            }
            next.accept(new Frame.Control(Frame.Signal.TURN_END));
        };
        return QueuedProvider.wrap(chat, options);
    }

    static void readStream(CompatibleClient.Response response, FrameSink next) throws Exception {
        try (var deltas = new ChatDelta()) {
            readEvents(response, next, deltas);
        }
    }

    private static void readEvents(CompatibleClient.Response response, FrameSink next, ChatDelta deltas) throws Exception {
        SseLines lines = new SseLines(response.stream());
        var event = new SseLines.Event();
        int consumed = 0;
        while (true) {
            int length = lines.readLine();
            if (length < 0) throw new IOException("provider stream ended before DONE");
            consumed += length + 1;
            if (consumed > response.maxBytes() / 4) throw new IOException("provider stream exceeded character budget");
            response.checkActive();
            if (length == 0) {
                if (event.length() == 0) continue;
                if (event.matches("[DONE]")) return;
                String content = deltas.read(event.data(), event.length());
                event.clear();
                if (content != null && !content.isEmpty()) {
                    response.checkActive();
                    next.accept(new Frame.Text(content));
                    // Only nonempty content is progress. The next wait starts after delivery.
                    response.budget().progress();
                }
            } else {
                lines.appendData(event);
            }
        }
    }
}
