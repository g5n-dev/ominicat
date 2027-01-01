import com.sun.management.HotSpotDiagnosticMXBean;
import io.ominicat.conversation.ConversationEvaluatorProcessor;
import io.ominicat.conversation.ConversationSnapshot;
import io.ominicat.conversation.ConversationWindow;
import io.ominicat.conversation.PolicyRules;
import io.ominicat.core.Frame;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.ref.Reference;
import java.util.List;

/** Estimate the extra heap for evaluation and the portion released by close. */
public record DurationFootprint(int span) {
    private static final MemoryMXBean MEMORY = ManagementFactory.getMemoryMXBean();

    private static long live() {
        MEMORY.gc();
        return MEMORY.getHeapMemoryUsage().getUsed();
    }

    private Frame.Transcript input(int i, int speakers) {
        long start = 10L * (span == 0 ? i ^ 1 : i);
        return new Frame.Transcript("ok", "s" + (i % speakers), start, start + (span == 0 ? 8 : span),
                true, -1, "id-" + i, 0, "party");
    }

    private ConversationEvaluatorProcessor[] batch(ConversationSnapshot snapshot, int size, int speakers,
                                                    int reports, boolean evaluate) throws Exception {
        var sessions = new ConversationEvaluatorProcessor[size == 256 ? 64 : 4];
        for (int j = 0; j < sessions.length; j++) {
            var current = new ConversationEvaluatorProcessor("s0", List.of(
                    PolicyRules.prohibitedPhrase("miss", "impossible")), size, 64, true);
            sessions[j] = current;
            current.restore(snapshot);
            for (int k = 0; k < reports; k++) {
                current.process(input(size + k, speakers), ignored -> {});
                if (!evaluate) continue;
                var result = current.evaluate();
                var stats = result.metrics();
                long duration = span == 0 ? 10L * size + (k % 2 == 0 ? 18 : -2) : 10L * (size - 1) + span;
                long speech = span == 0 ? 8L * size : Math.min(duration, (long) span * size);
                long own = span == 0 ? speech / speakers
                        : Math.min(10L * (size - speakers) + span, (long) span * size / speakers);
                if (result.retainedTurns() != size || result.evictedTurns() != k + 1
                        || result.score() != 1.0 || stats.speechMillis() != speech
                        || stats.durationMillis() != duration
                        || stats.speakerSpeechMillis().size() != speakers
                        || stats.speakerSpeechMillis().get("s0") != own) {
                    throw new AssertionError("invalid evaluation");
                }
            }
        }
        return sessions;
    }

    private long withoutEvaluation(ConversationSnapshot snapshot, int size, int speakers, int reports)
            throws Exception {
        var sessions = batch(snapshot, size, speakers, reports, false);
        long bytes = live();
        for (var session : sessions) session.close();
        return bytes;
    }

    private void measure(int size, int speakers, int reports, boolean print) throws Exception {
        var window = new ConversationWindow(size);
        for (int i = 0; i < size; i++) window.add(input(i, speakers));
        var snapshot = window.snapshot();
        long inputs = withoutEvaluation(snapshot, size, speakers, reports);
        var sessions = batch(snapshot, size, speakers, reports, true);
        long before = live();
        for (var session : sessions) session.close();
        long after = live();
        Reference.reachabilityFence(sessions);
        Reference.reachabilityFence(snapshot);
        Reference.reachabilityFence(window);
        if (print) {
            if (span != 0) System.out.print(span + " ");
            System.out.printf("%d %d %d %d %d%n", size, speakers, reports,
                    (before - inputs) / sessions.length, (before - after) / sessions.length);
        }
    }

    public static void main(String[] args) throws Exception {
        // Serial GC can keep holes between objects until a later full collection.
        // Comparing those different phases misattributes earlier garbage to close.
        var vm = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
        if (!vm.getVMOption("UseSerialGC").getValue().equals("true")
                || !vm.getVMOption("MarkSweepAlwaysCompactCount").getValue().equals("1")
                || vm.getVMOption("DisableExplicitGC").getValue().equals("true")) {
            throw new IllegalArgumentException("Use -XX:+UseSerialGC -XX:MarkSweepAlwaysCompactCount=1 with explicit GC");
        }
        if (args.length == 1 && args[0].equals("--ordered")) {
            for (int span : new int[]{8, 16, 26}) {
                var probe = new DurationFootprint(span);
                for (int size : new int[]{256, 10000}) {
                    probe.measure(size, 2, 64, false);
                    probe.measure(size, 2, 64, true);
                }
            }
            return;
        }
        if (args.length != 0) throw new IllegalArgumentException("Expected no arguments or --ordered");
        var probe = new DurationFootprint(0);
        for (int size : new int[]{256, 10000}) {
            for (int speakers : new int[]{2, size}) {
                for (int reports : new int[]{1, 64}) {
                    probe.measure(size, speakers, reports, false);
                    probe.measure(size, speakers, reports, true);
                }
            }
        }
    }
}
