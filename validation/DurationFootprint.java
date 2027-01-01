import io.ominicat.conversation.ConversationEvaluatorProcessor;
import io.ominicat.conversation.ConversationSnapshot;
import io.ominicat.conversation.ConversationWindow;
import io.ominicat.conversation.PolicyRules;
import io.ominicat.core.Frame;
import com.sun.management.HotSpotDiagnosticMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.ref.Reference;
import java.util.List;

/** Estimate the extra heap for evaluation and the portion released by close. */
public final class DurationFootprint {
    private static final MemoryMXBean MEMORY = ManagementFactory.getMemoryMXBean();

    private static long live() {
        MEMORY.gc();
        return MEMORY.getHeapMemoryUsage().getUsed();
    }

    private static Frame.Transcript input(int i, int speakers) {
        long start = 10L * (i ^ 1);
        return new Frame.Transcript("ok", "s" + (i % speakers), start, start + 8,
                true, -1, "id-" + i, 0, "party");
    }

    private static ConversationEvaluatorProcessor[] batch(ConversationSnapshot snapshot, int size, int speakers,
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
                if (result.retainedTurns() != size || result.evictedTurns() != k + 1
                        || result.score() != 1.0 || stats.speechMillis() != 8L * size
                        || stats.durationMillis() != 10L * size + (k % 2 == 0 ? 18 : -2)
                        || stats.speakerSpeechMillis().size() != speakers
                        || stats.speakerSpeechMillis().get("s0") != 8L * size / speakers) {
                    throw new AssertionError("invalid evaluation");
                }
            }
        }
        return sessions;
    }

    private static long withoutEvaluation(ConversationSnapshot snapshot, int size, int speakers, int reports)
            throws Exception {
        var sessions = batch(snapshot, size, speakers, reports, false);
        long bytes = live();
        for (var session : sessions) session.close();
        return bytes;
    }

    private static void measure(int size, int speakers, int reports, boolean print) throws Exception {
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
        for (int size : new int[]{256, 10000}) {
            for (int speakers : new int[]{2, size}) {
                for (int reports : new int[]{1, 64}) {
                    measure(size, speakers, reports, false);
                    measure(size, speakers, reports, true);
                }
            }
        }
    }
}
