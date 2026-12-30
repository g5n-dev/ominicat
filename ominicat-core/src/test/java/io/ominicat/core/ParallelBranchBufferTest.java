package io.ominicat.core;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ParallelBranchBufferTest {
    @Test void largeLimitDoesNotReserveTheLimitAndEachInvocationKeepsItsOwnContents() throws Exception {
        var captured = new AtomicReference<FrameSink>();
        var frame = new Frame.Text("request");
        List<Frame> expected = new ArrayList<>();
        Processor producer = (input, next) -> {
            captured.set(next);
            for (Frame output : expected) next.accept(output);
        };
        try (var fork = single(producer, 1_000_000)) {
            for (int count : new int[] {0, 1, 2, 3, 4, 5, 11, 17, 4096, 3001, 9, 1, 0}) {
                expected.clear();
                for (int index = 0; index < count; index++) expected.add(new Frame.Text("frame-" + index));
                var actual = new ArrayList<Frame>();
                fork.process(frame, actual::add);
                assertEquals(expected.size(), actual.size());
                for (int index = 0; index < count; index++) assertSame(expected.get(index), actual.get(index));
                assertThrows(IllegalStateException.class, () -> captured.get().accept(frame));
            }
        }
    }

    @Test void caughtNullAndOverflowDoNotLeaveHolesOrExtraItems() throws Exception {
        var frame = new Frame.Text("valid");
        for (int limit : new int[] {1, 3, 4, 13, 33, 1023}) {
            Processor producer = (input, next) -> {
                for (int index = 0; index < limit; index++) {
                    assertThrows(NullPointerException.class, () -> next.accept(null));
                    next.accept(input);
                }
                assertThrows(IllegalStateException.class, () -> next.accept(input));
            };
            try (var fork = single(producer, limit)) {
                var output = new ArrayList<Frame>();
                fork.process(frame, output::add);
                assertEquals(limit, output.size());
                for (Frame item : output) assertSame(frame, item);
            }
        }
    }

    private static ParallelProcessor single(Processor producer, int limit) {
        return new ParallelProcessor(List.of(new ParallelProcessor.Branch("producer", producer)),
                Duration.ofSeconds(5), limit);
    }
}
