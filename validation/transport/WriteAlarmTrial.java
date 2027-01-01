package io.ominicat.server;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.concurrent.TimeUnit;

/** Netty outbound handler only. Freeze the channel clock while measuring registration and release. */
public final class WriteAlarmTrial {
    private static final int GROUP = 8;

    public static void main(String[] args) throws Exception {
        String scenario = args[0];
        int count = switch (scenario) {
            case "single-8", "pending-8", "ready-8" -> 8;
            case "pending-256", "ready-256", "single-256", "mixed-256" -> 256;
            case "pending-512" -> 512;
            default -> throw new IllegalArgumentException("unknown scenario");
        };
        int warmup = count == 8 ? 524_288 : 16_384;
        int samples = count == 8 ? 1_048_576 : 32_768;
        boolean ready = scenario.startsWith("ready");
        boolean mixed = scenario.startsWith("mixed");
        int interval = scenario.startsWith("single") ? 1 : GROUP;
        var pending = new ChannelPromise[count];
        var output = new ChannelOutboundHandlerAdapter() {
            int index;
            @Override public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
                if (ready || (mixed && (index & 1) != 0)) promise.setSuccess();
                index++;
            }
        };
        int[] expired = {0};
        var channel = new EmbeddedChannel(output, new WriteDeadline(10, () -> expired[0]++));
        try {
            channel.freezeTime();
            // Two measurement boundaries per cycle, after submission and after all releases.
            TransportTrial.run(scenario, 2, warmup, samples, iteration -> {
                for (int i = 0; i < count; i++) {
                    var promise = channel.newPromise();
                    pending[i] = promise;
                    if (i + 1 == count || (i + 1) % interval == 0) channel.writeAndFlush("held", promise);
                    else channel.write("held", promise);
                }
                long submitted = System.nanoTime();
                for (int i = count - 1; i >= 0; i--) {
                    var promise = pending[i];
                    if (promise.isDone() != (ready || (mixed && (i & 1) != 0))) throw new AssertionError("write state");
                    if (!promise.isDone()) promise.setSuccess();
                    if (!promise.isSuccess()) throw new AssertionError("failed completion");
                    pending[i] = null;
                }
                channel.runPendingTasks();
                if (expired[0] != 0) throw new AssertionError("unexpected timeout");
                return submitted;
            });
            channel.advanceTimeBy(11, TimeUnit.SECONDS);
            channel.runScheduledPendingTasks();
            channel.checkException();
            if (expired[0] != 0) throw new AssertionError("late timeout");
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}
