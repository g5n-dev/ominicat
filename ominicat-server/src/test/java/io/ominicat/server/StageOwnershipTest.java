package io.ominicat.server;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.PluginRegistry;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(20)
class StageOwnershipTest {
    private static final String END = "{\"type\":\"end\"}";
    private static final String INTERRUPT = "{\"type\":\"interrupt\"}";
    private static final String OLD = "{\"type\":\"text\",\"text\":\"old\"}";
    private static final String NEW = "{\"type\":\"text\",\"text\":\"new\"}";
    private static final OminiCatServer.Resources EMPTY = new OminiCatServer.Resources(0, 0, 0, 0, 0);

    @Test void theSameEchoConfigurationCanFillEveryStageAndReopenAfterReset() throws Exception {
        var stage = new RuntimeConfig.Stage("echo", Map.of());
        var config = new RuntimeConfig("127.0.0.1", 0, 16, 1, 4096, 60, null,
                Collections.nCopies(64, stage), 8, 10, 10, 10, 10);
        try (var server = new OminiCatServer(config, new PluginRegistry()).start()) {
            for (int i = 0; i < 32; i++) {
                try (var socket = new RawWebSocketClient(server.port())) {
                    assertEquals(101, socket.status);
                    for (var message : List.of(OLD, INTERRUPT, NEW, END)) {
                        socket.text(message);
                        var reply = socket.read();
                        assertEquals(1, reply.opcode());
                        assertEquals(message, reply.text());
                    }
                    assertEquals(1000, socket.read().closeCode());
                }
                assertReleased(server);
            }
            TimeoutMetrics.assertTotals(server, 0);
        }
    }

    private static void assertReleased(OminiCatServer server) throws InterruptedException {
        ServerAdversarialTest.await(() -> server.resources().equals(EMPTY), Duration.ofSeconds(3));
    }

    private static RuntimeConfig threeStages() {
        var stage = new RuntimeConfig.Stage("adversarial-test", Map.of("label", "private input"));
        return new RuntimeConfig("127.0.0.1", 0, 8, 1, 4096, 10, null, List.of(stage, stage, stage),
                8, 5, 5, 5);
    }

    @Test void preflightRejectsSharedIdentityAndClosesOnlyOnceInReverse() {
        var factory = new ReusingFactory(3);
        try (var server = ServerAdversarialTest.server(threeStages(), factory)) {
            var error = assertThrows(IllegalArgumentException.class, server::start);
            assertTrue(error.getMessage().contains("stage #3"));
            assertTrue(error.getMessage().contains("reused the processor from stage #1"));
            assertTrue(error.getMessage().contains("fresh instance"));
            assertFalse(error.getMessage().contains("private input"));
            assertNull(error.getCause());
        }
        assertEquals(List.of(2, 1), factory.closed);
    }

    @Test void wrappersCannotHideReusedProcessorsAndTheOnlySlotRecovers() throws Exception {
        // Three independent preflight stages. The sixth creation repeats the fourth.
        var factory = new ReusingFactory(6);
        try (var server = ServerAdversarialTest.server(threeStages(), factory).start()) {
            try (var socket = new RawWebSocketClient(server.port())) {
                var close = socket.read();
                assertEquals(1011, close.closeCode());
                assertTrue(close.text().endsWith("Pipeline initialization failed"));
            }
            assertReleased(server);
            assertEquals(List.of(3, 2, 1, 5, 4), factory.closed);
            try (var socket = new RawWebSocketClient(server.port())) {
                socket.text(NEW);
                assertEquals(NEW, socket.read().text());
                socket.text(END);
                assertEquals(END, socket.read().text());
                assertEquals(1000, socket.read().closeCode());
            }
            assertReleased(server);
            assertEquals(List.of(3, 2, 1, 5, 4, 9, 8, 7), factory.closed);
            TimeoutMetrics.assertTotals(server, 1);
        }
    }

    private static final class ReusingFactory implements Supplier<Processor> {
        final List<Integer> closed = new CopyOnWriteArrayList<>();
        private final int duplicateAt;
        private Processor first;
        private int calls;

        ReusingFactory(int duplicateAt) { this.duplicateAt = duplicateAt; }

        @Override public Processor get() {
            int id = ++calls;
            if (id == duplicateAt) return first;
            var stage = new Processor() {
                @Override public void process(Frame frame, FrameSink next) throws Exception { next.accept(frame); }
                @Override public void close() { closed.add(id); }
                // Ownership checks must never call plugin equality code.
                @Override public int hashCode() { throw new AssertionError("plugin hash"); }
                @Override public boolean equals(Object other) { throw new AssertionError("plugin equality"); }
            };
            if (id == duplicateAt - 2) first = stage;
            return stage;
        }
    }
}
