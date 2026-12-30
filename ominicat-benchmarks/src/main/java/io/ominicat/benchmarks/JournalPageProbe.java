package io.ominicat.benchmarks;

import io.ominicat.core.Frame;
import io.ominicat.core.WorkerThreads;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.concurrent.Phaser;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;

/** Real observed sessions and cursor reads without sockets, browser pacing or live data. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class JournalPageProbe {
    private static final Frame INPUT = new Frame.Text("sample 😀 " + "a".repeat(200));
    private static final Pattern SEQUENCE = Pattern.compile("\"seq\":([0-9]+),\"timeNanos\":\"-?[0-9]+\"");
    private static final int WRITERS = 4;
    private static final int BATCH = 16;
    @Param({"append", "idle", "repeat", "alternating", "rolling", "concurrent"})
    public String scenario;

    private MethodHandle render, append;
    private long latest, after;
    private String page;
    private Phaser rounds;
    private final Thread[] writers = new Thread[WRITERS];
    private final AtomicReference<Throwable> failed = new AtomicReference<>();

    @Setup(Level.Trial) public void open() throws Throwable {
        Class<?> type = Class.forName("io.ominicat.server.ActivityJournal");
        DeploymentProbe.verify(JournalPageProbe.class, type);
        var constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object journal = constructor.newInstance();
        render = bind(journal, "json", long.class);
        MethodHandle session = bind(journal, "openSession");
        append = recorder(session.invoke());
        for (int i = 0; i < 1024; i++) append.invokeExact(INPUT);
        latest = 1024;
        after = 0;
        page = (String) render.invokeExact(after);
        verify(page, after, 128);
        if (scenario.equals("concurrent")) {
            rounds = new Phaser(WRITERS + 1);
            for (int i = 0; i < writers.length; i++) {
                var record = recorder(session.invoke());
                writers[i] = WorkerThreads.start("probe-journal-", () -> writeBatches(record));
            }
        }
    }

    private static MethodHandle recorder(Object session) throws Exception {
        var record = bind(session, "record", String.class, Frame.class, String.class);
        return MethodHandles.insertArguments(record.bindTo("output"), 1, "offered");
    }

    private static MethodHandle bind(Object target, String name, Class<?>... types) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        return MethodHandles.lookup().unreflect(method).bindTo(target);
    }

    private void writeBatches(MethodHandle record) {
        try {
            while (rounds.arriveAndAwaitAdvance() >= 0) {
                for (int i = 0; i < BATCH; i++) record.invokeExact(INPUT);
                if (rounds.arriveAndAwaitAdvance() < 0) break;
            }
        } catch (Throwable failure) {
            failed.compareAndSet(null, failure);
            rounds.forceTermination();
        }
    }

    @Benchmark public String page() throws Throwable {
        switch (scenario) {
            case "append" -> {
                append.invokeExact(INPUT);
                latest++;
                return null;
            }
            case "idle" -> after = latest;
            case "repeat" -> after = 0;
            case "alternating" -> after = 128 - after;
            case "rolling" -> {
                append.invokeExact(INPUT);
                after = ++latest - 128;
            }
            case "concurrent" -> {
                after = latest - 128;
                barrier();
            }
            default -> throw new IllegalArgumentException(scenario);
        }
        page = (String) render.invokeExact(after);
        if (rounds != null) {
            barrier();
            latest += WRITERS * BATCH;
        }
        if (!page.startsWith("{\"schemaVersion\":1,") || !page.endsWith("]}")
                || (page.length() < 1024) != scenario.equals("idle")) throw new IllegalStateException("wrong page shape");
        return page;
    }

    private void barrier() throws Exception {
        if (rounds.awaitAdvanceInterruptibly(rounds.arrive(), 5, TimeUnit.SECONDS) < 0) {
            throw new IllegalStateException("writer failed", failed.get());
        }
    }

    @TearDown(Level.Iteration) public void checkPage() throws Throwable {
        if (!scenario.equals("append")) verify(page, after, scenario.equals("idle") ? 0 : 128);
        long cursor = latest - 128;
        String tail = (String) render.invokeExact(cursor);
        verify(tail, cursor, 128);
        if (!tail.contains("\"latestSeq\":" + latest + ",")) throw new IllegalStateException("lost updates");
    }

    private static void verify(String page, long cursor, int expected) {
        int count = 0;
        var matcher = SEQUENCE.matcher(page);
        while (matcher.find()) {
            if (Long.parseLong(matcher.group(1)) != cursor + ++count) throw new IllegalStateException("event order");
        }
        if (count != expected || !page.contains("\"nextCursor\":" + (cursor + expected) + ",\"gap\":false,")) {
            throw new IllegalStateException("cursor mismatch");
        }
    }

    @TearDown(Level.Trial) public void close() throws Exception {
        if (rounds == null) return;
        rounds.forceTermination();
        for (Thread writer : writers) {
            writer.join(3000);
            if (writer.isAlive()) throw new IllegalStateException("writer did not stop");
        }
        if (failed.get() != null) throw new IllegalStateException(failed.get());
    }
}
