package io.ominicat.conversation;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class PromptTemplateOracleTest {
    private static final String ROLE = "$role\\{{history}}🙂";
    private static final String CONTEXT = "context {{transcript}}\\$";
    private static final String INSTRUCTION = "literal $1\\ and {{role}}";
    private static final Pattern VARIABLE = Pattern.compile("\\{\\{([A-Za-z][A-Za-z0-9_]*)}}");

    @Test
    void seededPromptsMatchExhaustiveFullSuffixOracle() throws Exception {
        String[] templates = {
                "{{history}}",
                "{{history}}|{{history}}|{{transcript}}",
                "{{role}}|{{context}}|{{instruction}}|{{history}}|{{speaker}}={{transcript}}",
                "{{role}}|{{transcript}}|{{speaker}}",
                "constant prompt",
                "literal {{history} :: {{transcript}}"
        };
        String[] fragments = {"abc", "🙂", "汉字", "\n", "$1", "\\", "{{role}}", "{{history}}", ""};
        for (long seed = 0x70a1; seed < 0x70a1 + 64; seed++) {
            Random random = new Random(seed);
            int capacity = 1 + random.nextInt(24);
            int budget = 1 + random.nextInt(512);
            String template = templates[random.nextInt(templates.length)];
            PromptTemplateProcessor processor = processor(template, capacity, 256, budget);
            List<Frame.Transcript> retained = new ArrayList<>();
            for (int event = 0; event < 80; event++) {
                StringBuilder text = new StringBuilder();
                for (int count = 1 + random.nextInt(12); count > 0; count--) {
                    text.append(fragments[random.nextInt(fragments.length)]);
                }
                String speaker = random.nextInt(3) == 0 ? "other🙂" : "user";
                boolean complete = random.nextInt(5) != 0;
                long start = random.nextInt(1000);
                Frame.Transcript input = new Frame.Transcript(text.toString(), speaker, start,
                        start + random.nextInt(50), complete, -1, seed + ":" + event, 0, "participant");
                List<Frame> output = new ArrayList<>();
                if (!complete) {
                    processor.process(input, output::add);
                    assertEquals(List.of(input), output);
                    continue;
                }
                retained.add(input);
                if (retained.size() > capacity) retained.remove(0);
                if (!speaker.equals("user")) {
                    processor.process(input, output::add);
                    assertEquals(List.of(input), output);
                } else {
                    assertMatchesOracle(processor, template, retained, input, budget,
                            "seed=" + seed + ", event=" + event);
                }
            }
        }
    }

    @Test
    void everyBudgetPreservesWholeTurnsAndUtf16BoundariesWithRepeatedHistory() throws Exception {
        List<Frame.Transcript> turns = List.of(
                transcript("old🙂\n$1\\{{history}}", "other", "old"),
                transcript("", "other🙂", "middle"),
                transcript("新🙂\\$1{{role}}", "user", "latest"));
        String template = "{{role}}|{{history}}|{{history}}|{{transcript}}";
        for (int budget = 1; budget <= 180; budget++) {
            PromptTemplateProcessor processor = processor(template, 8, 256, budget);
            processor.process(turns.get(0), ignored -> {});
            processor.process(turns.get(1), ignored -> {});
            assertMatchesOracle(processor, template, turns, turns.get(2), budget, "budget=" + budget);
        }
    }

    @Test
    void noHistoryTemplateDoesNotBudgetRetainedTextOrRecursivelyExpandVariables() throws Exception {
        PromptTemplateProcessor processor = processor("{{role}}", 10_000, 256, ROLE.length());
        for (int index = 0; index < 10_000; index++) {
            processor.process(transcript("x".repeat(128), "other", "old-" + index), ignored -> {});
        }
        List<Frame> output = new ArrayList<>();
        processor.process(transcript("y".repeat(256), "user", "latest"), output::add);
        assertEquals(List.of(new Frame.Text(ROLE)), output);
    }

    @Test
    void tinyHistoryBudgetKeepsOnlyTheLatestCompleteTurnFromLargeWindow() throws Exception {
        PromptTemplateProcessor processor = processor("{{history}}", 10_000, 256, 8);
        for (int index = 0; index < 10_000; index++) {
            processor.process(transcript("x".repeat(128), "other", "old-" + index), ignored -> {});
        }
        List<Frame> output = new ArrayList<>();
        processor.process(transcript("ok", "user", "latest"), output::add);
        assertEquals(List.of(new Frame.Text("user: ok")), output);
    }

    @Test
    void renderingFailureStillCommitsFinalAndInterruptResetsDeduplication() throws Exception {
        for (String template : List.of("{{history}}", "{{transcript}}")) {
            PromptTemplateProcessor processor = processor(template, 2, 256, 3);
            Frame.Transcript input = transcript("long", "user", "same");
            String expected = template.equals("{{history}}") ? "latest turn exceeds maxPromptChars"
                    : "prompt exceeds maxPromptChars even without history";
            List<Frame> output = new ArrayList<>();
            assertEquals(expected, assertThrows(IllegalArgumentException.class,
                    () -> processor.process(input, output::add)).getMessage());
            processor.process(input, output::add);
            assertTrue(output.isEmpty(), "a committed duplicate must not render or fail again");
            processor.onInterrupt();
            assertEquals(expected, assertThrows(IllegalArgumentException.class,
                    () -> processor.process(input, output::add)).getMessage());
        }
    }

    @Test
    void omittedHistoryStillHonorsTextLimitFinalConflictsEvictionAndInterruption() throws Exception {
        PromptTemplateProcessor processor = processor("ok", 1, 3, 2);
        List<Frame> output = new ArrayList<>();
        Frame.Transcript first = transcript("one", "user", "first");
        processor.process(first, output::add);
        processor.process(first, output::add);
        assertEquals(1, output.size());
        assertThrows(IllegalArgumentException.class,
                () -> processor.process(transcript("two", "user", "first"), output::add));
        assertThrows(IllegalArgumentException.class,
                () -> processor.process(transcript("long", "user", "oversized"), output::add));
        processor.process(transcript("two", "user", "second"), output::add);
        processor.process(first, output::add);
        assertEquals(3, output.size(), "an evicted ID may be retained again");
        processor.onInterrupt();
        processor.process(first, output::add);
        assertEquals(List.of(new Frame.Text("ok"), new Frame.Text("ok"),
                new Frame.Text("ok"), new Frame.Text("ok")), output);
    }

    @Test
    void retainedTurnViewIsImmutableIndependentAndLeavesSnapshotMetricsIntact() {
        ConversationWindow window = new ConversationWindow(2);
        window.add(new Frame.Transcript("a", "a", 0, 100, true, -1));
        List<Turn> retained = window.retainedTurns();
        assertThrows(UnsupportedOperationException.class, retained::clear);
        window.add(new Frame.Transcript("b", "b", 50, 150, true, -1));
        assertEquals(1, retained.size());
        assertEquals(window.retainedTurns(), window.snapshot().turns());
        assertEquals(new ConversationMetrics(150, 150, 0, Map.of("a", 100L, "b", 100L)),
                window.snapshot().metrics());
        window.reset();
        assertEquals(1, retained.size());
        assertTrue(window.retainedTurns().isEmpty());
    }

    @Test
    void repeatedExpansionsBeyondIntegerRangeFailBeforeMaterializationAndStillCommit() throws Exception {
        String megabyte = "a".repeat(1_048_576);
        for (String token : List.of("{{role}}", "{{transcript}}")) {
            var processor = new PromptTemplateProcessor("user", token.repeat(4096), megabyte,
                    "", "", 2, megabyte.length(), 1024);
            var input = transcript(megabyte, "user", "too-large");
            assertEquals("prompt exceeds maxPromptChars even without history",
                    assertThrows(IllegalArgumentException.class, () -> processor.process(input, f -> fail())).getMessage());
            processor.process(input, f -> fail("duplicate must not render"));
            processor.onInterrupt();
            assertThrows(IllegalArgumentException.class, () -> processor.process(input, f -> fail()));
        }
    }

    @Test
    void suffixReadsRemainChronologicalAcrossWraparoundAndReset() {
        var window = new ConversationWindow(40);
        for (int i = 0; i < 1003; i++) window.add(transcript("x", "user", "id-" + i));
        List<String> ids = new ArrayList<>();
        for (int i = 1; i <= 3; i++) ids.add(window.turn(window.size() - i).segmentId());
        assertEquals(List.of("id-1002", "id-1001", "id-1000"), ids);
        assertEquals(40, window.snapshot().turns().size());
        assertThrows(IndexOutOfBoundsException.class, () -> window.turn(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> window.turn(40));
        window.reset();
        assertEquals(0, window.size());
        assertThrows(IndexOutOfBoundsException.class, () -> window.turn(0));
    }

    @Test
    void literalSlotsNeverReparseDollarBackslashUserTextOrMalformedPlaceholders() throws Exception {
        String role = "$9\\{{context}}";
        String speaker = "$0\\{{role}}";
        String text = "{{history}}😀";
        var processor = new PromptTemplateProcessor(speaker,
                "{{role}}{{speaker}} {{1bad}} {{x-y}} {{transcript}}{{history}}",
                role, "ignored", "", 2, 32, 256);
        List<Frame> out = new ArrayList<>();
        processor.process(transcript(text, speaker, "same"), out::add);
        assertEquals(List.of(new Frame.Text(role + speaker + " {{1bad}} {{x-y}} " + text
                + speaker + ": " + text)), out);
    }

    @Test
    void staticAndSingleVariableTemplatesPreserveEmptyEdgesAndExactLimits() {
        var window = new ConversationWindow(2);
        String data = "{{history}}💬$1\\中";
        for (String pattern : List.of("{{transcript}}", "{{instruction}}{{transcript}}",
                "{{transcript}}{{role}}", "{{role}}{{context}}{{transcript}}{{speaker}}{{instruction}}",
                "{{role}}{{context}}", "{{transcript}}{{transcript}}", "{{context}}")) {
            String exact = pattern.replace("{{transcript}}", data).replace("{{role}}", "R")
                    .replace("{{speaker}}", "user").replace("{{instruction}}", "I").replace("{{context}}", "");
            var compiled = new PromptTemplate(pattern, "user", "R", "", "I", Math.max(1, exact.length()));
            assertEquals(exact, compiled.render(data, window));
            if (exact.length() > 1) {
                var shortByOne = new PromptTemplate(pattern, "user", "R", "", "I", exact.length() - 1);
                assertThrows(IllegalArgumentException.class, () -> shortByOne.render(data, window));
            }
        }
        var excessive = new PromptTemplate("{{role}}{{role}}{{transcript}}", "user", "R", "", "", 1);
        assertThrows(IllegalArgumentException.class, () -> excessive.render("", window));
        assertThrows(IllegalArgumentException.class, () ->
                new PromptTemplate("{{role}}{{role}}{{unsupported}}", "user", "R", "", "", 1));
    }

    @Test
    void oneFittingHistoryLineIsIndependentOfWhetherOlderLinesWereTrimmed() {
        String item = "{{role}}😀";
        String expected = "R<user: " + item + ">x";
        var template = new PromptTemplate("{{role}}<{{history}}>{{context}}", "user", "R", "x", "",
                expected.length());
        var window = new ConversationWindow(4);
        assertEquals("R<>x", template.render("unused", window));
        window.add(transcript(item, "user", "one"));
        assertEquals(expected, template.render("unused", window));
        window.add(transcript(item, "user", "two"));
        assertEquals(expected, template.render("unused", window));
        window.add(transcript(item + "x", "user", "three"));
        assertThrows(IllegalArgumentException.class, () -> template.render("unused", window));
    }

    @Test
    void emptyReferencesDoNotRequireASeparateHistoryOrBypassTheOutputLimit() {
        String pattern = "{{history}}" + "{{transcript}}".repeat(4096) + "{{history}}";
        var compiled = new PromptTemplate(pattern, "user", "R", "", "", 1);
        var window = new ConversationWindow(1);
        assertEquals("", compiled.render("", window));
        assertThrows(IllegalArgumentException.class, () -> compiled.render("x", window));
    }

    @Test
    void repeatedReferencesShareOnlyTheFittingHistoryOfThisRender() {
        var window = new ConversationWindow(4);
        String pattern = "{{role}}<{{history}}>{{transcript}}".repeat(8);
        String suffix = "👋{{history}}";
        String line = "user: " + suffix;
        String expected = ("R<" + line + ">" + suffix).repeat(8);
        var compiled = new PromptTemplate(pattern, "user", "R", "", "", expected.length());
        assertEquals("R<>".repeat(8), compiled.render("", window));
        window.add(transcript("old", "user", "old"));
        window.add(transcript(suffix, "user", "new"));
        assertEquals(expected, compiled.render(suffix, window));
        assertThrows(IllegalArgumentException.class, () -> compiled.render(suffix + "!", window));
        window.add(transcript("X", "user", "last"));
        assertEquals(("R<user: X>" + suffix).repeat(8), compiled.render(suffix, window));
    }

    private static PromptTemplateProcessor processor(String template, int capacity, int maxText, int budget) {
        return new PromptTemplateProcessor("user", template, ROLE, CONTEXT, INSTRUCTION,
                capacity, maxText, budget);
    }

    private static Frame.Transcript transcript(String text, String speaker, String id) {
        return new Frame.Transcript(text, speaker, 0, 1, true, -1, id, 0, "participant");
    }

    private static void assertMatchesOracle(PromptTemplateProcessor processor, String template,
                                           List<Frame.Transcript> retained, Frame.Transcript input,
                                           int budget, String context) throws Exception {
        String expected = null;
        IllegalArgumentException failure = null;
        try { expected = oracle(template, retained, input, budget); }
        catch (IllegalArgumentException invalid) { failure = invalid; }
        List<Frame> output = new ArrayList<>();
        if (failure != null) {
            assertEquals(failure.getMessage(), assertThrows(IllegalArgumentException.class,
                    () -> processor.process(input, output::add), context).getMessage(), context);
            assertTrue(output.isEmpty(), context);
        } else {
            processor.process(input, output::add);
            assertEquals(List.of(new Frame.Text(expected)), output, context);
            assertTrue(expected.length() <= budget, context);
        }
    }

    /** Exhaustively render complete suffixes; no production length formula or reverse scan. */
    private static String oracle(String template, List<Frame.Transcript> retained,
                                 Frame.Transcript latest, int budget) {
        if (expand(template, latest, "").length() > budget) {
            throw new IllegalArgumentException("prompt exceeds maxPromptChars even without history");
        }
        for (int first = 0; first < retained.size(); first++) {
            List<String> lines = new ArrayList<>();
            for (Frame.Transcript turn : retained.subList(first, retained.size())) {
                lines.add(turn.speaker() + ": " + turn.text());
            }
            String candidate = expand(template, latest, String.join("\n", lines));
            if (candidate.length() <= budget) return candidate;
        }
        throw new IllegalArgumentException("latest turn exceeds maxPromptChars");
    }

    /** Append literal replacement values rather than using regex replacement semantics. */
    private static String expand(String template, Frame.Transcript latest, String history) {
        Map<String, String> values = Map.of("role", ROLE, "context", CONTEXT, "instruction", INSTRUCTION,
                "speaker", latest.speaker(), "transcript", latest.text(), "history", history);
        StringBuilder result = new StringBuilder();
        Matcher matcher = VARIABLE.matcher(template);
        int cursor = 0;
        while (matcher.find()) {
            result.append(template, cursor, matcher.start());
            result.append(values.get(matcher.group(1)));
            cursor = matcher.end();
        }
        return result.append(template, cursor, template.length()).toString();
    }
}
