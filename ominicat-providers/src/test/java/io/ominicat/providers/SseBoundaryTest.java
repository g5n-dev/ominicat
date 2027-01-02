package io.ominicat.providers;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Delayed;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class SseBoundaryTest {
    @Test void reusedEventChecksSeparatorsAndNeverParsesTheOldSuffix() throws Exception {
        var event = new SseLines.Event();
        char[] large = "x".repeat(65_535).toCharArray();
        event.append(large, 0, large.length);
        event.append(large, 0, 0);
        assertEquals(65_536, event.length());
        assertThrows(IOException.class, () -> event.append(large, 0, 0));
        assertEquals(65_536, event.length());
        event.clear();
        event.append("[DONE]".toCharArray(), 0, 6);
        assertTrue(event.matches("[DONE]"));
        event.clear();
        event.append("[DONE]".toCharArray(), 0, 5);
        assertFalse(event.matches("[DONE]"));
        event.clear();
        event.append("{}".toCharArray(), 0, 2);
        try (var deltas = new ChatDelta()) {
            assertNull(deltas.read(event.data(), event.length()));
        }
    }

    @Test void fragmentedFieldsMatchStringParsingAcrossReusedBuffers() throws Exception {
        var random = new java.util.Random(0x55e);
        String[] fields = {": ignored", "event: x", "da", "datA:", "data", "data:  ", "data: \u2003",
                "data: \ttext-α", "data:🎵", "data: :", "data: data:"};
        String[] delimiters = {"\n", "\r", "\r\n"};
        for (int fragment : List.of(1, 3, 17, 8192, 65536)) {
            var expected = new ArrayList<String>();
            var wire = new StringBuilder("\ufeff");
            for (int i = 0; i < 250; i++) {
                String line = fields[random.nextInt(fields.length)] + "x".repeat(i % 37 == 0 ? 17000 : random.nextInt(50));
                expected.add(line);
                wire.append(line);
                if (i < 249) wire.append(delimiters[random.nextInt(delimiters.length)]);
            }
            try (var response = response(wire.toString().getBytes(StandardCharsets.UTF_8), fragment)) {
                var reader = new SseLines(response.stream());
                for (String line : expected) {
                    assertEquals(line.length(), reader.readLine());
                    var event = new SseLines.Event();
                    event.append("existing".toCharArray(), 0, 8);
                    reader.appendData(event);
                    String suffix = line.startsWith("data:") ? "\n" + line.substring(5).stripLeading() : "";
                    assertEquals("existing" + suffix, new String(event.data(), 0, event.length()));
                }
                assertEquals(-1, reader.readLine());
            }
        }
    }

    @Test void ignoredCommentStillConsumesCharacterBudget() throws Exception {
        byte[] stream = (":" + "x".repeat(9000) + "\r\ndata: [DONE]\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        try (var response = new CompatibleClient.Response(new ByteArrayInputStream(stream), new NeverDeadline(), 35000)) {
            var failure = assertThrows(IOException.class, () -> ChatFactory.readStream(response, ignored -> fail()));
            assertTrue(failure.getMessage().contains("character budget"));
        }
    }

    @Test void allLegalLineEndingsAndFragmentSizesHaveIdenticalOutput() throws Exception {
        for (String ending : List.of("\n", "\r\n", "\r")) {
          for (String bom : List.of("", "\ufeff")) {
            String stream = ": comment\n\n" + ProviderHttpTestSupport.event("你好🎵")
                    + ProviderHttpTestSupport.event(" second") + "data: [DONE]\n\n";
            byte[] bytes = (bom + stream.replace("\n", ending)).getBytes(StandardCharsets.UTF_8);
            for (int fragment : List.of(1, 2, 3, 5, 7, 13, 64)) {
                List<Frame> output = new ArrayList<>();
                try (var response = response(bytes, fragment)) {
                    ChatFactory.readStream(response, output::add);
                }
                assertEquals(List.of(new Frame.Text("你好🎵"), new Frame.Text(" second")), output,
                        "line ending=" + ending.replace("\r", "CR").replace("\n", "LF") + ", fragment=" + fragment);
            }
          }
        }
    }

    @Test void malformedUtf8FailsRatherThanChangingTranscriptContent() throws Exception {
        byte[] prefix = "data: {\"choices\":[{\"delta\":{\"content\":\"".getBytes(StandardCharsets.UTF_8);
        byte[] suffix = "\"}}]}\n\ndata: [DONE]\n\n".getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[prefix.length + 1 + suffix.length];
        System.arraycopy(prefix, 0, bytes, 0, prefix.length);
        bytes[prefix.length] = (byte) 0xff;
        System.arraycopy(suffix, 0, bytes, prefix.length + 1, suffix.length);
        try (var response = response(bytes, 1)) {
            assertThrows(IOException.class, () -> ChatFactory.readStream(response, ignored -> {}));
        }
    }

    @Test void everyPrematureCutBeforeDoneFails() throws Exception {
        String prefix = ProviderHttpTestSupport.event("unicode: 你好🎵");
        byte[] complete = (prefix + "data: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
        int done = prefix.getBytes(StandardCharsets.UTF_8).length;
        // UTF-8 byte boundaries, including cuts inside a code point and between event delimiters.
        for (int cut = 0; cut < done; cut++) {
            try (var response = response(java.util.Arrays.copyOf(complete, cut), 3)) {
                assertThrows(IOException.class, () -> ChatFactory.readStream(response, ignored -> {}), "cut=" + cut);
            }
        }
    }

    @Test void rawByteBudgetCountsIgnoredCarriageReturns() throws Exception {
        try (var response = new CompatibleClient.Response(new ByteArrayInputStream("\r".repeat(2000).getBytes(StandardCharsets.UTF_8)), new NeverDeadline(), 1024)) {
            assertThrows(IOException.class, () -> response.stream().readAllBytes());
        }
    }

    @Test void separatorsAndSupplementaryCharactersMayStraddleTheDecoderBuffer() throws Exception {
        for (int delta = -4; delta <= 4; delta++) {
            String prefix = ":" + "a".repeat(8190 + delta);
            for (String ending : List.of("\r", "\n", "\r\n")) {
                String wire = prefix + ending + ending + "data: {\"choices\":[" + ending
                        + "data:  {\"delta\":{\"content\":\"跨😀行\"}}]}" + ending + ending + "data: [DONE]" + ending + ending;
                byte[] bytes = wire.getBytes(StandardCharsets.UTF_8);
                for (int fragment : List.of(3, 8191, 8192, 16384)) {
                    List<Frame> output = new ArrayList<>();
                    try (var response = response(bytes, fragment)) { ChatFactory.readStream(response, output::add); }
                    assertEquals(List.of(new Frame.Text("跨😀行")), output);
                }
            }
        }
    }

    @Test void exactLineAndCombinedEventLimitsAreIndependent() throws Exception {
        String done = "\n\ndata: [DONE]\n\n";
        for (int fragment : List.of(7, 8192, 65536)) {
            for (int excess : List.of(0, 1)) {
                String comment = ":" + "a".repeat(65_535 + excess);
                // Two JSON whitespace-terminated lines contributing exactly 65536 or 65537 chars.
                String data = "data: {" + " ".repeat(32_766) + "\ndata: }" + " ".repeat(32_767 + excess);
                for (String field : List.of(comment, data)) {
                    try (var response = response((field + done).getBytes(StandardCharsets.UTF_8), fragment)) {
                        if (excess == 0) ChatFactory.readStream(response, frame -> fail());
                        else {
                            var failure = assertThrows(IOException.class, () -> ChatFactory.readStream(response, frame -> fail()));
                            assertEquals(field.startsWith(":") ? "provider SSE line too large" : "provider SSE event too large",
                                    failure.getMessage());
                        }
                    }
                }
            }
        }
    }

    private static CompatibleClient.Response response(byte[] bytes, int fragment) {
        InputStream stream = new ByteArrayInputStream(bytes) {
            @Override public synchronized int read(byte[] buffer, int offset, int length) {
                return super.read(buffer, offset, Math.min(length, fragment));
            }
        };
        return new CompatibleClient.Response(stream, new NeverDeadline(), 8 * 1024 * 1024);
    }

    private static final class NeverDeadline implements ScheduledFuture<Object> {
        @Override public long getDelay(TimeUnit unit) { return unit.convert(1, TimeUnit.HOURS); }
        @Override public int compareTo(Delayed other) { return 0; }
        @Override public boolean cancel(boolean interrupt) { return true; }
        @Override public boolean isCancelled() { return false; }
        @Override public boolean isDone() { return false; }
        @Override public Object get() { return null; }
        @Override public Object get(long timeout, TimeUnit unit) { return null; }
    }
}
