package io.ominicat.benchmarks;

import io.ominicat.conversation.ConversationSnapshot;
import io.ominicat.conversation.ConversationWindow;
import io.ominicat.conversation.Evidence;
import io.ominicat.conversation.PolicyRule;
import io.ominicat.conversation.PolicyRules;
import io.ominicat.conversation.RuleResult;
import io.ominicat.core.Frame;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/** Standalone phrase rules over a frozen 256-turn window with matching text on the other track. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class NumberedPhraseProbe {
    @Param({"digits", "status", "item", "common", "chinese", "sku", "sku-late", "sku-early",
            "ascii", "han", "accent", "short", "symbol", "repeated"})
    public String scenario;

    private ConversationSnapshot snapshot;
    private PolicyRule rule;
    private RuleResult expected;

    @Setup public void open() throws Exception {
        DeploymentProbe.verify(NumberedPhraseProbe.class, PolicyRules.class);
        String phrase = switch (scenario) {
            case "digits" -> "482961";
            case "status" -> "Status #482961";
            case "item" -> "Item 482961.";
            case "common" -> "Service #0000";
            case "chinese" -> "订单 #482961";
            case "sku", "sku-late", "sku-early" -> "取消SKU-482961";
            case "ascii" -> "refund pending";
            case "han" -> "取消订单";
            case "accent" -> "école-482961";
            case "short" -> "S-2";
            case "symbol" -> "US$ 14.22";
            case "repeated" -> "x7777777";
            default -> throw new IllegalArgumentException(scenario);
        };
        rule = PolicyRules.requiredPhrase("lookup", phrase);
        var reference = Pattern.compile(Pattern.quote(phrase), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher("");
        var window = new ConversationWindow(256);
        var evidence = new ArrayList<Evidence>();
        for (int i = 0; i < 256; i++) {
            boolean target = (i & 1) == 0;
            String speaker = target ? "agent" : "caller";
            String id = "s" + i;
            String line = target ? switch (scenario) {
                case "digits", "status" -> "Status #482910: delivered. Please refer to Status #482969 or #482960. " + i;
                case "item" -> "Item 482939. Item 482960. Item 482914. Item 482966. Item " + i;
                case "common" -> "Status #0000. Sales #0000. Region #0000. Address #0000. " + i;
                case "short" -> "S-1 " + i;
                case "symbol" -> "US$ 14.20, US$ 14.24 or US$ 14.25? " + i;
                case "repeated" -> "7".repeat(160);
                case "ascii" -> "We received your request to review the return for order " + i;
                default -> "您好，请核对订单 #482960，确认订单 #482966。取消SKU-482916 需要用户确认。编号 " + i;
            } : phrase;
            if (target && (scenario.equals("sku-early") || scenario.equals("sku-late") && i == 254)) {
                // The first valid fold is over 60 units before the exact spelling.
                line = "取消ſKu-482961 " + "请核对".repeat(28) + " " + phrase + " " + i;
            }
            if (line.length() > 180) throw new IllegalStateException("invalid reference length");
            window.add(new Frame.Transcript(line, speaker, i, i + 1, true, 1, id, 0, "support"));
            if (target && evidence.size() < 8 && reference.reset(line).find()) {
                int start = Math.max(0, reference.start() - 60);
                String excerpt = start == 0 ? line : "…" + line.substring(start);
                evidence.add(new Evidence(speaker, i, i + 1, excerpt, id, "support"));
            }
        }
        snapshot = window.snapshot();
        boolean hit = !evidence.isEmpty();
        expected = new RuleResult("lookup", hit ? RuleResult.Status.PASS : RuleResult.Status.FAIL,
                hit ? 1.0 : 0.0, "Required phrase was " + (hit ? "" : "not ") + "found in retained turns: " + phrase,
                evidence);
        evaluate();
    }

    @Benchmark public RuleResult evaluate() throws Exception {
        var actual = rule.evaluate(snapshot, "agent");
        if (!expected.equals(actual)) throw new IllegalStateException("evidence mismatch");
        return actual;
    }
}
