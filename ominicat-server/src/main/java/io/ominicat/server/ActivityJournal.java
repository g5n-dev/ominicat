package io.ominicat.server;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Objects;
import io.ominicat.core.Frame;
import io.ominicat.core.FrameEnvelope;
import java.util.UUID;

/** Bounded, process-local projection of explicitly observed connections. Never owns a frame or media buffer. */
final class ActivityJournal {
    static final int CAPACITY = 1024;
    static final int PAGE_SIZE = 128;
    private final ObjectMapper mapper;
    private final String streamId = UUID.randomUUID().toString();
    private final Event[] ring = new Event[CAPACITY];
    private long latest;
    private long sessions;
    private Encoded cached;

    ActivityJournal() { this(new ObjectMapper()); }

    ActivityJournal(ObjectMapper mapper) { this.mapper = Objects.requireNonNull(mapper); }

    synchronized ActivitySession openSession() { return new ActivitySession(this, "ws-" + streamId + "-" + ++sessions); }

    synchronized void append(String session, long invocation, int stage, String stageType, String phase,
                             Description frame, String outcome) {
        cached = null;
        long seq = ++latest;
        String run = frame.correlationId().isEmpty() ? "" : session + ":correlation:" + frame.correlationId();
        ring[(int) ((seq - 1) % CAPACITY)] = new Event(seq, System.nanoTime(), session, frame, run,
                invocation == 0 ? "" : session + ":invocation:" + invocation,
                stage < 0 ? "transport" : "stage-" + stage, stage, stageType, phase, outcome);
    }

    String json(long after) throws JsonProcessingException {
        Page page;
        synchronized (this) {
            if (cached != null && cached.after == after) return cached.json;
            page = capture(after);
        }
        String json = mapper.writeValueAsString(page);
        synchronized (this) {
            // Never publish a page that a concurrent writer has already superseded.
            if (latest == page.latestSeq) cached = new Encoded(after, json);
        }
        return json;
    }

    /** Caller holds the journal monitor. Copy references only, including across ring wrap. */
    private Page capture(long after) {
        long oldest = latest == 0 ? 0 : Math.max(1, latest - CAPACITY + 1);
        boolean reset = after > latest;
        long cursor = reset ? 0 : after;
        long lost = oldest == 0 ? 0 : Math.max(0, oldest - cursor - 1);
        long first = Math.max(cursor + 1, oldest);
        long last = Math.min(latest, first + PAGE_SIZE - 1);
        int count = (int) Math.max(0, last - first + 1);
        Event[] events = new Event[count];
        if (count > 0) {
            int start = (int) ((first - 1) % CAPACITY);
            int contiguous = Math.min(count, CAPACITY - start);
            System.arraycopy(ring, start, events, 0, contiguous);
            if (contiguous < count) System.arraycopy(ring, 0, events, contiguous, count - contiguous);
        }
        return new Page(1, streamId, CAPACITY, PAGE_SIZE, oldest, latest, count > 0 ? last : cursor,
                lost > 0, lost, reset, reset || lost > 0, events);
    }

    private record Encoded(long after, String json) { }

    // Private wire records keep the schema explicit. The array never escapes the encoder.
    private record Page(int schemaVersion, String streamId, int capacity, int pageSize, long oldestSeq,
                        long latestSeq, long nextCursor, boolean gap, long lost, boolean reset,
                        boolean incomplete, Event[] events) { }

    /** Only small immutable descriptions cross the observation boundary. No arbitrary serialization/toString. */
    static Description describe(Frame input) {
        String session = "", correlation = "", id = "", cause = "";
        Frame frame = input;
        if (input instanceof FrameEnvelope envelope) {
            session = envelope.sessionId(); correlation = envelope.correlationId(); id = envelope.id(); cause = envelope.causationId();
            frame = envelope.frame();
        }
        String type;
        String preview = "";
        if (frame instanceof Frame.Text value) { type = "text"; preview = clip(value.text(), 240); }
        else if (frame instanceof Frame.Transcript value) { type = "transcript"; preview = clip(value.text(), 240); }
        else if (frame instanceof Frame.Audio value) {
            type = "audio"; preview = "PCM16 " + value.sampleRate() + " Hz, " + value.channels() + " channel(s), "
                    + value.data().remaining() + " bytes, stream=" + clip(value.streamId(), 64);
        } else if (frame instanceof Frame.Image value) {
            type = "image"; preview = clip(value.mimeType(), 64) + ", " + value.data().remaining() + " bytes";
        } else if (frame instanceof Frame.Control value) { type = value.signal().name().toLowerCase(java.util.Locale.ROOT); }
        else if (frame instanceof Frame.Failure) { type = "failure"; }
        else if (frame instanceof Frame.Cancel) { type = "cancel"; }
        else { type = clip(frame.getClass().getSimpleName(), 64); }
        return new Description(session, correlation, id, cause, type, clip(preview, 240));
    }

    static String clip(String text, int limit) {
        if (text.length() <= limit) return text;
        int end = Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit;
        return text.substring(0, end);
    }

    record Description(String clientSessionId, String correlationId, String frameId, String causationId,
                       String frameType, String preview) {
        static final Description NONE = new Description("", "", "", "", "", "");
    }

    private record Event(long seq, @JsonFormat(shape = JsonFormat.Shape.STRING) long timeNanos,
                         String sessionId, @JsonUnwrapped Description frame, String runId,
                         String invocationId, String stageId, int stageIndex, String stageType,
                         String phase, String outcome) { }
}
