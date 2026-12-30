package io.ominicat.providers;

import io.ominicat.core.Frame;
import io.ominicat.core.FrameSink;
import io.ominicat.core.Processor;
import io.ominicat.core.spi.ConcurrentProcessorFactory;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** Bounded ASR revision gate. Commits each retained segment at most once. */
public final class TranscriptGateFactory implements ConcurrentProcessorFactory {
    @Override public String type() { return "transcript-gate"; }

    @Override public Processor create(Map<String, String> options) {
        Options.allowed(options, "maxSegments", "maxTextChars", "passPartials");
        int maxSegments = Options.integer(options, "maxSegments", 256, 1, 10_000);
        int maxTextChars = Options.integer(options, "maxTextChars", 65_536, 1, 1_000_000);
        String partialOption = options.getOrDefault("passPartials", "false");
        if (!partialOption.equals("true") && !partialOption.equals("false")) {
            throw new IllegalArgumentException("passPartials must be true or false");
        }
        boolean passPartials = Boolean.parseBoolean(partialOption);
        return new Processor() {
            private final Segments segments = new Segments(maxSegments);

            @Override public void process(Frame frame, FrameSink next) throws Exception {
                if (frame instanceof Frame.Transcript transcript) {
                    if (transcript.text().length() > maxTextChars || transcript.segmentId().length() > 256
                            || transcript.speaker().length() > 128 || transcript.role().length() > 128) {
                        throw new IllegalArgumentException("transcript exceeds gate text or identity limits");
                    }
                    if (!segments.record(transcript)) return;
                    if (!transcript.finalResult() && !passPartials) return;
                } else if (frame instanceof Frame.Control control && control.signal() == Frame.Signal.INTERRUPT) {
                    onInterrupt();
                }
                next.accept(frame);
            }

            @Override public void onInterrupt() { segments.dropPartials(); }
            @Override public void close() { segments.clear(); }
        };
    }

    /** Keep a small index for sparse revisions. The FIFO remains authoritative on overflow. */
    private static final class Segments {
        private final int limit;
        private final int indexLimit;
        private final LinkedHashMap<String, Frame.Transcript> retained = new LinkedHashMap<>();
        private final ArrayList<String> partials = new ArrayList<>();
        private int pending;

        Segments(int limit) {
            this.limit = limit;
            // Cover 32 built-in tracks. For large windows, clearing k indexed
            // IDs by successive linear removals costs at most k² <= limit.
            indexLimit = Math.max(32, (int) Math.sqrt(limit));
        }

        boolean record(Frame.Transcript update) {
            String id = update.segmentId();
            Frame.Transcript previous = retained.get(id);
            if (previous == null) {
                if (retained.size() == limit) evictOldest();
                if (!update.finalResult()) indexPartial(id);
            } else {
                if (!advances(previous, update)) return false;
                if (update.finalResult()) forgetPartial(id);
            }
            retained.put(id, update);
            return true;
        }

        private void evictOldest() {
            var oldest = retained.entrySet().iterator();
            var evicted = oldest.next();
            if (!evicted.getValue().finalResult()) forgetPartial(evicted.getKey());
            oldest.remove();
        }

        private void indexPartial(String id) {
            // The index is either complete or empty. Resume when no partials remain.
            if (pending == partials.size()) {
                if (pending == indexLimit) partials.clear();
                else partials.add(id);
            }
            pending++;
        }

        private void forgetPartial(String id) {
            if (--pending == 0) partials.clear();
            else partials.remove(id);
        }

        void dropPartials() {
            if (pending == 0) return;
            if (!partials.isEmpty()) {
                for (int i = 0; i < partials.size(); i++) retained.remove(partials.get(i));
            } else if (pending == retained.size()) {
                retained.clear();
            } else {
                retained.values().removeIf(transcript -> !transcript.finalResult());
            }
            pending = 0;
            partials.clear();
        }

        void clear() {
            retained.clear();
            partials.clear();
            pending = 0;
        }
    }

    private static boolean advances(Frame.Transcript previous, Frame.Transcript update) {
        if (!previous.speaker().equals(update.speaker()) || !previous.role().equals(update.role())) {
            throw new IllegalArgumentException("segment speaker and role must remain stable");
        }
        if (previous.finalResult()) {
            if (update.finalResult() && !sameFacts(previous, update)) {
                throw new IllegalArgumentException("conflicting final transcript for retained segment");
            }
            if (!update.finalResult() && update.revision() > previous.revision()) {
                throw new IllegalArgumentException("committed final transcript cannot be revised");
            }
            return false;
        }
        if (update.revision() != previous.revision()) return update.revision() > previous.revision();
        if (!sameFacts(previous, update)) {
            throw new IllegalArgumentException("conflicting transcript facts at same revision");
        }
        return update.finalResult();
    }

    private static boolean sameFacts(Frame.Transcript first, Frame.Transcript second) {
        return first.text().equals(second.text()) && first.startMillis() == second.startMillis()
                && first.endMillis() == second.endMillis();
    }
}
