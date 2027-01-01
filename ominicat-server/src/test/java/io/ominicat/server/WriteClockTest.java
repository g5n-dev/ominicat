package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class WriteClockTest {
    private final AtomicInteger expirations = new AtomicInteger();
    private final EmbeddedChannel channel = new EmbeddedChannel(new ChannelOutboundHandlerAdapter() {
        @Override public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
            // Deliberately leave completion to the test.
        }
    }, new WriteDeadline(1, expirations::incrementAndGet));

    @AfterEach void close() { channel.finishAndReleaseAll(); }

    @Test void laterWritesAndExtraFlushesCannotExtendTheFirstClock() {
        channel.freezeTime();
        var first = channel.newPromise();
        var second = channel.newPromise();
        channel.writeAndFlush("first", first);
        advance(700);
        channel.writeAndFlush("second", second);
        channel.flush();
        advance(299);
        assertEquals(0, expirations.get());
        advance(1);
        assertEquals(1, expirations.get());
        first.setSuccess();
        second.setSuccess();
        advance(1000);
        assertEquals(1, expirations.get());
    }

    @Test void eachPromiseCancelsOnlyItsOwnClockIncludingBatchedAndFailedWrites() {
        channel.freezeTime();
        var first = channel.newPromise();
        var second = channel.newPromise();
        var third = channel.newPromise();
        channel.write("first", first);
        channel.write("second", second);
        channel.writeAndFlush("third", third);
        advance(800);
        second.setFailure(new IllegalStateException("failed write"));
        third.setSuccess();
        advance(200);
        assertEquals(1, expirations.get());
        first.setSuccess();
        advance(1000);
        assertEquals(1, expirations.get());
    }

    @Test void theWholeWriteGroupGetsItsOwnClockAtFlush() {
        channel.freezeTime();
        var group = new ChannelPromise[8];
        for (int i = 0; i < group.length; i++) {
            group[i] = channel.newPromise();
            channel.write("part-" + i, group[i]);
        }
        advance(1500);
        assertEquals(0, expirations.get(), "an unflushed group is not waiting on the socket");
        channel.flush();
        advance(750);
        for (int i = 0; i < group.length; i++) {
            if (i != 3) group[i].setSuccess();
        }
        var later = channel.newPromise();
        var last = channel.newPromise();
        channel.write("next", later);
        channel.writeAndFlush("last", last);
        last.setSuccess();
        advance(250);
        assertEquals(1, expirations.get());
        group[3].setSuccess();
        advance(749);
        assertEquals(1, expirations.get());
        advance(1);
        assertEquals(2, expirations.get());
        later.setSuccess();
        advance(1500);
        assertEquals(2, expirations.get());
    }

    @Test void anAlreadyCompletedWriteCannotStartAnAlarm() {
        channel.freezeTime();
        var first = channel.newPromise();
        channel.write("first", first);
        first.setSuccess();
        channel.flush();
        advance(1500);
        assertEquals(0, expirations.get());
    }

    @Test void aDelayedAlarmCannotTurnALateWriteIntoATimelyOne() {
        channel.freezeTime();
        var late = channel.newPromise();
        channel.writeAndFlush("held", late);
        // Model a busy channel loop. It observes write completion before it
        // gets the chance to execute scheduled callbacks.
        channel.advanceTimeBy(1001, TimeUnit.MILLISECONDS);
        assertEquals(0, expirations.get());
        late.setSuccess();
        assertEquals(1, expirations.get());
        advance(2000);
        assertEquals(1, expirations.get());
    }

    @Test void anOnTimeWriteCannotExpireWhenTheLoopRunsTimersLater() {
        channel.freezeTime();
        var prompt = channel.newPromise();
        channel.writeAndFlush("ready", prompt);
        channel.advanceTimeBy(999, TimeUnit.MILLISECONDS);
        prompt.setSuccess();
        advance(1500);
        assertEquals(0, expirations.get());
    }

    private void advance(int millis) {
        channel.advanceTimeBy(millis, TimeUnit.MILLISECONDS);
        channel.runScheduledPendingTasks();
        channel.runPendingTasks();
    }
}
