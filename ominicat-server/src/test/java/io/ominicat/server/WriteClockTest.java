package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.ref.WeakReference;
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

    @Test void completedAndFailedWritesDoNotRetireAnUnfinishedSibling() {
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

    @Test void eachFlushWithPendingWritesNeedsOnlyOneAlarm() throws Exception {
        channel.freezeTime();
        var pending = new ChannelPromise[512];
        for (int i = 0; i < pending.length; i++) {
            pending[i] = channel.newPromise();
            channel.write("part-" + i, pending[i]);
            if ((i + 1) % 8 == 0) channel.flush();
        }
        assertEquals(64, NettyQueueProbe.scheduled(channel.eventLoop()));
        for (int i = pending.length - 1; i >= 0; i--) {
            if ((i % 8) == 0) continue;
            if ((i % 8) == 1) pending[i].setFailure(new IllegalStateException("failed write"));
            else if ((i % 8) == 2) assertTrue(pending[i].cancel(false));
            else pending[i].setSuccess();
        }
        assertEquals(64, NettyQueueProbe.scheduled(channel.eventLoop()));
        advance(999);
        for (int i = 0; i < pending.length; i += 8) pending[i].setSuccess();
        assertEquals(0, NettyQueueProbe.scheduled(channel.eventLoop()));
        advance(5000);
        assertEquals(0, expirations.get());
    }

    @Test void aLateGroupCanExpireOnlyOnceEvenIfSeveralWritesWereStillPending() throws Exception {
        channel.freezeTime();
        var first = channel.newPromise();
        var second = channel.newPromise();
        var third = channel.newPromise();
        channel.write("first", first);
        channel.write("second", second);
        channel.writeAndFlush("third", third);
        channel.advanceTimeBy(1001, TimeUnit.MILLISECONDS);
        second.setSuccess();
        assertEquals(1, expirations.get(), "one late completion is already enough");
        first.setSuccess();
        third.setSuccess();
        advance(2000);
        assertEquals(1, expirations.get());
        assertEquals(0, NettyQueueProbe.scheduled(channel.eventLoop()));
    }

    @Test void aLaterFlushCannotCancelTheAlarmOfAPartlyCompletedEarlierGroup() throws Exception {
        channel.freezeTime();
        var first = channel.newPromise();
        var second = channel.newPromise();
        var third = channel.newPromise();
        channel.write("first", first);
        channel.write("second", second);
        channel.writeAndFlush("third", third);
        advance(900);
        first.setSuccess();
        var later = channel.newPromise();
        var last = channel.newPromise();
        channel.write("later", later);
        channel.writeAndFlush("last", last);
        assertEquals(2, NettyQueueProbe.scheduled(channel.eventLoop()));
        later.setSuccess();
        last.setSuccess();
        advance(99);
        assertEquals(0, expirations.get());
        advance(1);
        assertEquals(1, expirations.get());
        third.setSuccess();
        second.setSuccess();
        advance(1000);
        assertEquals(1, expirations.get());
    }

    @Test void finishingOneWriteReleasesItsPromiseWhileOthersStillWait() throws Exception {
        channel.freezeTime();
        var held = channel.newPromise();
        var finished = completeSibling(held);
        for (int attempt = 0; attempt < 80 && !finished.refersTo(null); attempt++) {
            System.gc();
            Thread.sleep(25);
        }
        assertTrue(finished.refersTo(null), "shared alarm retained a completed write");
        assertEquals(1, NettyQueueProbe.scheduled(channel.eventLoop()));
        assertFalse(held.isDone());
        held.setSuccess();
        assertEquals(0, NettyQueueProbe.scheduled(channel.eventLoop()));
    }

    private WeakReference<ChannelPromise> completeSibling(ChannelPromise held) {
        var finished = channel.newPromise();
        channel.write("held", held);
        channel.writeAndFlush("finished", finished);
        finished.setSuccess();
        return new WeakReference<>(finished);
    }

    private void advance(int millis) {
        channel.advanceTimeBy(millis, TimeUnit.MILLISECONDS);
        channel.runScheduledPendingTasks();
        channel.runPendingTasks();
    }
}
