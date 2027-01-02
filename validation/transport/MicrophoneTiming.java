package io.ominicat.server;

import java.util.Map;

/** Measure client writes and WAV verification within the full voice exchange. */
public final class MicrophoneTiming implements TransportTrial.Exchange {
    private final VoiceRoundTrip trial;
    private final RawWebSocketClient peer;
    private long writes;
    private long uploads;

    private MicrophoneTiming(VoiceRoundTrip trial, RawWebSocketClient peer) {
        this.trial = trial;
        this.peer = peer;
    }

    public static void main(String[] args) throws Exception {
        VoiceRoundTrip.run(args, MicrophoneTiming::new);
    }

    @Override public long run(int index) throws Exception {
        long start = System.nanoTime();
        trial.send(peer, index);
        long sent = System.nanoTime();
        long first = trial.receive(peer, index, false);
        long uploaded = trial.validatedAt(index);
        if (sent <= start || uploaded <= start || first < uploaded) throw new AssertionError("bad voice clocks");
        // The peer can validate the WAV while the writer returns from the final flush.
        writes += sent - start;
        uploads += uploaded - start;
        return first;
    }

    @Override public void beforeSamples() { writes = uploads = 0; }

    @Override public Map<String, Long> counters() {
        return Map.of("sendNs", writes, "uploadNs", uploads);
    }
}
