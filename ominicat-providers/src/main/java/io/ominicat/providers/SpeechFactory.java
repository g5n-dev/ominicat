package io.ominicat.providers;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.ConcurrentProcessorFactory;
import java.util.Map;

/** Turn-buffered 24 kHz mono PCM with one optional prefix before turn completion. */
public final class SpeechFactory implements ConcurrentProcessorFactory {
    @Override public String type() { return "openai-speech"; }
    @Override public Processor create(Map<String, String> options) {
        Options.allowedHttp(options, "voice", "maxTextChars", "pcmChunkMillis", "firstSpeechDelimiter",
                "contentIdleTimeoutMillis");
        CompatibleClient client = new CompatibleClient(options);
        int maxChars = Options.integer(options, "maxTextChars", 4096, 1, 4096);
        String voice = options.getOrDefault("voice", "alloy");
        if (voice.isBlank()) throw new IllegalArgumentException("voice must not be blank");
        int chunkMillis = Options.integer(options, "pcmChunkMillis", 0, 0, 1000);
        int contentIdle = Options.integer(options, "contentIdleTimeoutMillis", 0, 0, 300_000);
        if (contentIdle > 0 && chunkMillis == 0) {
            throw new IllegalArgumentException("speech contentIdleTimeoutMillis requires a positive pcmChunkMillis");
        }
        var pcm = new SpeechPcm(chunkMillis);
        var turn = new SpeechTurn(maxChars, options.getOrDefault("firstSpeechDelimiter", ""));
        Processor speech = new Processor() {
            @Override public void process(Frame frame, FrameSink next) throws Exception {
                if (frame instanceof Frame.Text chunk) {
                    String prefix = turn.append(chunk.text());
                    // Keep text visible before its audio. If the sink rejects
                    // any delta, no text from that partial turn may be replayed.
                    try {
                        next.accept(frame);
                        if (prefix != null) synthesize(prefix, next);
                    } catch (Exception | Error failure) {
                        turn.reset();
                        throw failure;
                    }
                    return;
                }
                if (frame instanceof Frame.Control control) {
                    switch (control.signal()) {
                        case INTERRUPT -> onInterrupt();
                        case TURN_END, END -> synthesize(turn.finish(), next);
                        default -> { }
                    }
                }
                next.accept(frame);
            }

            private void synthesize(String input, FrameSink next) throws Exception {
                if (input.isBlank()) return;
                var request = Map.of("model", client.model, "input", input, "voice", voice, "response_format", "pcm");
                try (var response = client.post("/audio/speech", request, contentIdle)) {
                    pcm.emit(response, next);
                }
            }

            @Override public void onInterrupt() { turn.reset(); }
        };
        return QueuedProvider.wrap(speech, options);
    }
}
