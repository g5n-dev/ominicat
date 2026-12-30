package io.ominicat.providers;

import static org.junit.jupiter.api.Assertions.*;

import io.ominicat.core.Frame;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class TranscriptGateOracleTest {
    @Test void shuffledPartialRevisionsNeverProduceDuplicateCommittedFinals() throws Exception {
        for (long seed = 0x6a7e; seed < 0x6a7e + 32; seed++) {
            Random random = new Random(seed);
            var gate = new TranscriptGateFactory().create(Map.of("maxSegments", "2048"));
            List<Frame> output = new ArrayList<>();
            for (int id = 0; id < 1000; id++) {
                List<Integer> revisions = new ArrayList<>(List.of(0, 1, 2, 3, 4, 5));
                Collections.shuffle(revisions, random);
                for (int revision : revisions) gate.process(turn(id, revision, "partial-" + revision, false), output::add);
                Frame.Transcript committed = turn(id, 6, "final-" + id, true);
                gate.process(committed, output::add);
                gate.process(committed, output::add);
                gate.process(turn(id, 2, "partial-2", false), output::add);
                assertThrows(IllegalArgumentException.class, () -> gate.process(new Frame.Transcript("conflict", committed.speaker(),
                        0, 1, true, -1, committed.segmentId(), 7, "user"), output::add));
                gate.process(committed, output::add);
            }
            assertEquals(1000, output.size(), "seed=" + seed);
            for (int i = 0; i < 1000; i++) assertEquals("final-" + i, ((Frame.Transcript) output.get(i)).text());
        }
    }

    @Test void retainedIdBoundHasObservableFifoEviction() throws Exception {
        var gate = new TranscriptGateFactory().create(Map.of("maxSegments", "7"));
        List<Frame> output = new ArrayList<>();
        for (int id = 0; id < 10000; id++) gate.process(turn(id, 0, "final", true), output::add);
        for (int id = 9993; id < 10000; id++) gate.process(turn(id, 0, "final", true), output::add);
        assertEquals(10000, output.size());
        for (int id = 0; id < 10; id++) gate.process(turn(id, 0, "final", true), output::add);
        assertEquals(10010, output.size());
    }

    @Test void interruptsKeepFifoPositionOfEveryCommittedSegmentAfterOverlappingRevisions() throws Exception {
        var control = new Frame.Control(Frame.Signal.INTERRUPT);
        for (int capacity : List.of(1, 2, 7, 64)) {
            for (boolean forward : List.of(false, true)) {
                Random random = new Random(0x778acL + capacity);
                try (var gate = new TranscriptGateFactory().create(Map.of("maxSegments", Integer.toString(capacity),
                        "passPartials", Boolean.toString(forward)))) {
                    var model = new ArrayList<Frame.Transcript>();
                    List<Frame> output = new ArrayList<>();
                    for (int i = 0; i < 10_000; i++) {
                        output.clear();
                        if (random.nextInt(9) == 0) {
                            model.removeIf(entry -> !entry.finalResult());
                            if (random.nextBoolean()) {
                                gate.process(control, output::add);
                                assertEquals(List.of(control), output);
                            } else gate.onInterrupt();
                            continue;
                        }
                        int id = random.nextInt(capacity + 3);
                        int revision = random.nextInt(5);
                        boolean commit = random.nextBoolean();
                        Frame.Transcript change = turn(id, revision, "text-" + revision, commit);
                        int index = -1;
                        for (int j = 0; j < model.size(); j++) {
                            if (model.get(j).segmentId().equals(change.segmentId())) { index = j; break; }
                        }
                        Frame.Transcript prior = index < 0 ? null : model.get(index);
                        boolean conflict = prior != null && prior.finalResult()
                                && (commit ? revision != prior.revision() : revision > prior.revision());
                        if (conflict) {
                            assertThrows(IllegalArgumentException.class, () -> gate.process(change, output::add));
                            assertTrue(output.isEmpty());
                            continue;
                        }
                        boolean accept = prior == null || !prior.finalResult()
                                && (revision > prior.revision() || commit && revision == prior.revision());
                        if (accept) {
                            if (index >= 0) model.set(index, change);
                            else {
                                if (model.size() == capacity) model.remove(0);
                                model.add(change);
                            }
                        }
                        gate.process(change, output::add);
                        assertEquals(accept && (commit || forward) ? List.of(change) : List.of(), output,
                                "capacity=" + capacity + " step=" + i);
                    }
                }
            }
        }
    }

    @Test void fifoEvictionAndCommitBothRemoveAnyResetClaimOnAReusedId() throws Exception {
        var partial = turn(1, 1, "one", false);
        var finalOne = turn(1, 1, "one", true);
        var finalTwo = turn(2, 1, "two", true);
        var finalThree = turn(3, 1, "three", true);
        List<Frame> output = new ArrayList<>();
        try (var gate = new TranscriptGateFactory().create(Map.of("maxSegments", "2"))) {
            gate.process(partial, output::add);
            gate.process(turn(2, 0, "two", false), output::add);
            gate.process(finalTwo, output::add);
            gate.process(finalThree, output::add);
            gate.process(finalOne, output::add);
            gate.onInterrupt();
            gate.onInterrupt();
            gate.process(finalOne, output::add);
            gate.process(finalThree, output::add);
            assertEquals(List.of(finalTwo, finalThree, finalOne), output);
        }
    }

    @Test void indexBoundaryAndOverflowAlwaysLeaveOnlyCommittedSegments() throws Exception {
        for (int count : List.of(31, 32, 33, 96, 99, 100, 101, 300)) {
            String capacity = count <= 96 ? "128" : "10000";
            try (var gate = new TranscriptGateFactory().create(Map.of("maxSegments", capacity, "passPartials", "true"))) {
                List<Frame> output = new ArrayList<>();
                for (int id = 0; id < count; id++) {
                    gate.process(turn(id, 1, "partial", false), output::add);
                    gate.process(turn(id, 2, "newer", false), output::add);
                }
                for (int id = 0; id < count; id += 2) gate.process(turn(id, 3, "final", true), output::add);
                output.clear();
                gate.onInterrupt();
                var control = new Frame.Control(Frame.Signal.INTERRUPT);
                gate.process(control, output::add);
                assertEquals(List.of(control), output);
                output.clear();
                var expected = new ArrayList<Frame>();
                for (int id = 0; id < count; id++) {
                    var frame = id % 2 == 0 ? turn(id, 3, "final", true) : turn(id, 0, "new", false);
                    gate.process(frame, output::add);
                    if (!frame.finalResult()) expected.add(frame);
                }
                assertEquals(expected, output, "unfinished count=" + count);
                // The fallback must also return to sparse operation after clearing a dense turn.
                gate.onInterrupt();
                gate.process(turn(1, 0, "fresh", false), output::add);
                gate.onInterrupt();
                gate.process(turn(1, 0, "again", false), output::add);
                assertEquals(expected.size() + 2, output.size());
            }
        }
    }

    @Test void denseOverflowCanClearOrDrainThroughEvictionAndCommit() throws Exception {
        try (var gate = new TranscriptGateFactory().create(Map.of("maxSegments", "40", "passPartials", "true"))) {
            List<Frame> output = new ArrayList<>();
            for (int generation = 0; generation < 2; generation++) {
                for (int id = 0; id < 40; id++) gate.process(turn(id, 0, "partial", false), output::add);
                assertEquals(40, output.size());
                output.clear();
                if (generation == 0) gate.onInterrupt();
            }
            // Commit the newest half, then evict every remaining partial.
            for (int id = 20; id < 60; id++) gate.process(turn(id, 1, "final", true), output::add);
            assertEquals(40, output.size());
            output.clear();
            gate.onInterrupt();
            for (int id = 20; id < 60; id++) gate.process(turn(id, 1, "final", true), output::add);
            assertTrue(output.isEmpty());
            gate.process(turn(0, 0, "new", false), output::add);
            gate.onInterrupt();
            gate.process(turn(0, 0, "after reset", false), output::add);
            assertEquals(2, output.size());
        }
    }

    private static Frame.Transcript turn(int id, long revision, String text, boolean finalResult) {
        return new Frame.Transcript(text, "person", 0, 1, finalResult, -1, "segment-" + id, revision, "user");
    }
}
