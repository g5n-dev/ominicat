package io.ominicat.providers;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class SpeechTurnTest extends ProviderHttpTestSupport {
    private static final Frame TURN = new Frame.Control(Frame.Signal.TURN_END);
    private static final Frame END = new Frame.Control(Frame.Signal.END);
    private static final Frame INTERRUPT = new Frame.Control(Frame.Signal.INTERRUPT);
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<Frame> delivered = new ArrayList<>();

    private Processor stage(String delimiter, int max) {
        return new SpeechFactory().create(options("pcmChunkMillis", "20", "maxTextChars", Integer.toString(max),
                "firstSpeechDelimiter", delimiter));
    }

    private void serve(boolean failFirst) {
        route("/audio/speech", exchange -> {
            var json = CompatibleClient.JSON.readTree(exchange.getRequestBody());
            requests.add(json.path("input").textValue());
            int n = requests.size();
            respond(exchange, failFirst && n == 1 ? 503 : 200, "application/octet-stream", new byte[]{(byte)n, 0});
        });
    }

    @Test void wholeTurnReferenceMatchesEverySplitIncludingTheMiddleOfASurrogatePair() {
        String text = "收到。A😀B。C😀B。D";
        for (String delimiter : List.of("。", "😀", "A😀B。", "B。D", "absent", "")) {
            int split = delimiter.isEmpty() ? -1 : text.indexOf(delimiter);
            if (split >= 0) split += delimiter.length();
            for (int i = 0; i <= text.length(); ++i) {
                for (int j = i; j <= text.length(); ++j) {
                    var buffer = new SpeechTurn(text.length(), delimiter);
                    var heads = new ArrayList<String>();
                    for (String piece : List.of(text.substring(0, i), text.substring(i, j), text.substring(j))) {
                        String head = buffer.append(piece);
                        if (head != null) heads.add(head);
                    }
                    assertEquals(split < 0 ? List.of() : List.of(text.substring(0, split)), heads);
                    assertEquals(text.substring(Math.max(0, split)), buffer.finish());
                    assertEquals("", buffer.finish());
                }
            }
        }
    }

    @Test void delimiterIsLiteralBoundedAndCannotLeaveHalfAPair() {
        for (String key : List.of("\ud800", "\udc01", "a\ud800.", "a".repeat(17))) {
            assertThrows(IllegalArgumentException.class, () -> stage(key, 400));
        }
        assertDoesNotThrow(() -> stage("😀".repeat(8), 400).close());
        var turn = new SpeechTurn(64, ".*");
        assertNull(turn.append("hello."));
        assertEquals("hello.*", turn.append("*rest"));
        assertEquals("rest", turn.finish());
    }

    @Test void onePrefixPreservesTextOrderAndThePerTurnLimitIncludesAlreadySpokenInput() throws Exception {
        serve(false);
        try (var speech = stage("。", 8)) {
            var text = new Frame.Text("一。二。三。");
            speech.process(text, delivered::add);
            assertEquals(List.of("一。"), requests);
            assertSame(text, delivered.get(0));
            assertEquals(0, assertInstanceOf(Frame.Audio.class, delivered.get(1)).startSample());
            var suffix = new Frame.Text("四。");
            speech.process(suffix, delivered::add);
            assertThrows(IllegalArgumentException.class,
                    () -> speech.process(new Frame.Text("五"), delivered::add));
            speech.process(TURN, delivered::add);
            assertSame(suffix, delivered.get(2));
            assertEquals(1, assertInstanceOf(Frame.Audio.class, delivered.get(3)).startSample());
            assertSame(TURN, delivered.get(4));
            speech.process(END, delivered::add);
            assertEquals(List.of("一。", "二。三。四。"), requests);
            assertSame(END, delivered.get(5));
        }
    }

    @Test void interruptAndEmptyBoundariesForgetTheOldSuffixAndRetainPositions() throws Exception {
        serve(false);
        try (var speech = stage(". ", 8)) {
            speech.process(new Frame.Text("a. old"), delivered::add);
            speech.process(INTERRUPT, delivered::add);
            speech.process(TURN, delivered::add);
            speech.process(new Frame.Text("b. "), delivered::add);
            speech.onInterrupt();
            speech.process(new Frame.Text("fulltext"), delivered::add);
            speech.process(END, delivered::add);
            assertEquals(List.of("a. ", "b. ", "fulltext"), requests);
            assertEquals(List.of(0L, 1L, 2L), delivered.stream().filter(Frame.Audio.class::isInstance)
                    .map(Frame.Audio.class::cast).map(Frame.Audio::startSample).toList());
        }
    }

    @Test void rejectedTextBeforeThePrefixCannotBeSpokenOnTheNextBoundary() throws Exception {
        serve(false);
        for (String delimiter : List.of("", "。")) {
            try (var speech = stage(delimiter, 8)) {
                speech.process(new Frame.Text("old"), delivered::add);
                var failure = new IOException("downstream");
                assertSame(failure, assertThrows(IOException.class,
                        () -> speech.process(new Frame.Text("tail"), f -> { throw failure; })));
                speech.process(TURN, delivered::add);
                speech.process(new Frame.Text("new"), delivered::add);
                speech.process(END, delivered::add);
            }
        }
        assertEquals(List.of("new", "new"), requests);
    }

    @Test void rejectedLaterTextDiscardsTheSuffixAndKeepsTheSpokenPosition() throws Exception {
        serve(false);
        try (var speech = stage("。", 8)) {
            speech.process(new Frame.Text("旧。尾"), delivered::add);
            assertThrows(IOException.class,
                    () -> speech.process(new Frame.Text("bad"), f -> { throw new IOException("sink"); }));
            speech.process(TURN, delivered::add);
            speech.process(new Frame.Text("新。"), delivered::add);
            speech.process(END, delivered::add);
            assertEquals(List.of("旧。", "新。"), requests);
            assertEquals(List.of(0L, 1L), delivered.stream().filter(Frame.Audio.class::isInstance)
                    .map(Frame.Audio.class::cast).map(Frame.Audio::startSample).toList());
        }
    }

    @Test void failedPrefixOrSinkCannotReplayTheTailOnDirectReuse() throws Exception {
        serve(true);
        try (var speech = stage("。", 8)) {
            var old = new Frame.Text("旧。尾");
            assertThrows(ProviderException.class, () -> speech.process(old, delivered::add));
            speech.process(TURN, delivered::add);
            FrameSink broken = frame -> { throw new IOException("sink"); };
            assertThrows(IOException.class, () -> speech.process(old, broken));
            speech.process(TURN, delivered::add);
            speech.process(new Frame.Text("新。"), delivered::add);
            speech.process(END, delivered::add);
            assertEquals(List.of("旧。", "新。"), requests);
        }
    }
}
