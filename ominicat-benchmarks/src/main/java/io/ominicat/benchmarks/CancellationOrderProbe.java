package io.ominicat.benchmarks;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/** Include the first allocation of order metadata, even when a session could subsequently reuse it. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class CancellationOrderProbe {
    @Param({"fifo-2-wide", "fifo-256", "fifo-65536", "rolling-256", "rolling-65536", "reverse-65536",
            "middle-256", "middle-65536", "middle-1000000", "random-65536", "cancel-65536"})
    public String scenario;
    private MethodHandle create;
    private MethodHandle add;
    private MethodHandle remove;
    private MethodHandle poll;
    private int capacity;
    private int[] slots;
    private int[] order;
    private AutoCloseable[] actions;
    private int replacements;
    private int middle;

    private static final class Action implements AutoCloseable {
        @Override public void close() { throw new AssertionError("unexpected invocation in storage probe"); }
    }

    @Setup(Level.Trial) public void open() throws Throwable {
        var table = Class.forName("io.ominicat.core.CancellationActions");
        DeploymentProbe.verify(CancellationOrderProbe.class, table);
        var lookup = MethodHandles.privateLookupIn(table, MethodHandles.lookup());
        create = lookup.findConstructor(table, MethodType.methodType(void.class, int.class))
                .asType(MethodType.methodType(Object.class, int.class));
        add = lookup.findVirtual(table, "add", MethodType.methodType(int.class, AutoCloseable.class))
                .asType(MethodType.methodType(int.class, Object.class, AutoCloseable.class));
        remove = lookup.findVirtual(table, "remove", MethodType.methodType(void.class, int.class))
                .asType(MethodType.methodType(void.class, Object.class, int.class));
        poll = lookup.findVirtual(table, "pollFirst", MethodType.methodType(AutoCloseable.class))
                .asType(MethodType.methodType(AutoCloseable.class, Object.class));
        int count = Integer.parseInt(scenario.split("-")[1]);
        capacity = scenario.endsWith("-wide") ? 1_000_000 : count;
        slots = new int[count];
        replacements = scenario.startsWith("rolling-") ? count / 2 : 0;
        actions = new AutoCloseable[count + replacements];
        for (int i = 0; i < actions.length; i++) actions[i] = new Action();
        middle = scenario.startsWith("middle-") ? count / 2 : -1;
        if (middle < 0 && replacements == 0 && !scenario.startsWith("cancel-")) {
            order = new int[count];
            for (int i = 0; i < count; i++) order[i] = scenario.startsWith("reverse-") ? count - i - 1 : i;
            if (scenario.startsWith("random-")) {
                var random = new Random(981725);
                for (int i = count - 1; i > 0; i--) {
                    int j = random.nextInt(i + 1);
                    int swap = order[i];
                    order[i] = order[j];
                    order[j] = swap;
                }
            }
        }
        batch();
    }

    @Benchmark public Object batch() throws Throwable {
        Object table = (Object) create.invokeExact(capacity);
        for (int i = 0; i < slots.length; i++) slots[i] = (int) add.invokeExact(table, actions[i]);
        if (order != null) {
            for (int i : order) remove.invokeExact(table, slots[i]);
        } else {
            // Replacements have distinct identities even if they occupy the same slots.
            for (int i = 0; i < replacements; i++) {
                remove.invokeExact(table, slots[i]);
                slots[i] = (int) add.invokeExact(table, actions[slots.length + i]);
            }
            if (middle >= 0) remove.invokeExact(table, slots[middle]);
            for (int i = replacements; i < actions.length; i++) {
                if (i != middle && (AutoCloseable) poll.invokeExact(table) != actions[i]) {
                    throw new AssertionError("wrong release order");
                }
            }
        }
        if ((AutoCloseable) poll.invokeExact(table) != null) throw new AssertionError("action left behind");
        return table;
    }
}
