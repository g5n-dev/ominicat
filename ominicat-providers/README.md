<!-- ominicat-language-nav -->
[简体中文](../docs/zh-CN/ominicat-providers/README.md) · **English**
<!-- /ominicat-language-nav -->

# Processing adapters

See [adversarial verification](DEEP_VERIFICATION.md) for the fault matrix, deterministic seeds, reproduced defects and isolated-build commands.

This module registers optional `ProcessorFactory` implementations through Java `ServiceLoader`. Every factory creates independent session state. HTTP adapters use the JDK connection pool; the kernel remains independent of HTTP clients, JSON libraries and model vendors.

| Type | Consumes | Produces |
| --- | --- | --- |
| `echo` | Any frame | The same frame |
| `audio-channel-split` | Interleaved PCM | Separate identified mono streams |
| `rms-vad` | PCM from one logical stream | Speech transition controls and unchanged PCM |
| `transcript-gate` | Transcript revisions | One committed final per retained segment; optional partial revisions |
| `openai-transcribe` | PCM, then a boundary control | Final attributed transcripts, then the boundary |
| `openai-chat` | Text, final transcript or image | Streamed text chunks, then `TURN_END` |
| `openai-speech` | Text chunks, then a boundary | Original text; synthesized PCM before the boundary |

Compatible API support means the corresponding Chat Completions, audio transcription or speech endpoint accepts these request formats. It does not imply that every provider supports every endpoint or parameter. Cloud credentials and network access are optional; `echo`, channel splitting, the transcript gate and energy detection work locally.

## HTTP settings

All three HTTP factories accept the following options. A model name is always explicit.

| Option | Default | Bounds or behavior |
| --- | --- | --- |
| `model` | Required | Nonblank provider model identifier |
| `baseUrl` | `https://api.openai.com/v1` | HTTPS; loopback HTTP allowed for local services |
| `apiKeyEnv` | `OPENAI_API_KEY` | Environment variable name; empty allowed only with loopback URL |
| `timeoutSeconds` | `30` | 1–300; request timeout and a finite response-body deadline |
| `bodyIdleTimeoutMillis` | `0` | 0–300000 ms. Zero disables the idle limit. A positive value bounds the wait for bytes during one body read. |
| `maxResponseBytes` | `8388608` | 1024–67108864; raw response byte budget, including SSE |

URLs containing credentials, query strings or fragments are rejected. Redirects are disabled. Non-success HTTP responses expose the status code without including response bodies or credentials. `ProviderException.retryable()` identifies 429 and 5xx statuses; adapters do not retry automatically.

For streaming chat with `timeoutSeconds: "30"` and `bodyIdleTimeoutMillis: "5000"`, each read that delivers bytes gives the next read a fresh 5 s budget. Even SSE comments count as byte progress. Empty batches and spurious wakeups consume the current budget. Parsing and downstream work do not consume the next read's idle budget. The independent 30 s body deadline after headers continues to run throughout. Idle expiry cancels the subscription and raises `HttpTimeoutException`. Already emitted text remains visible. A failed request emits no successful `TURN_END`. The same option applies to transcription and speech.

All three HTTP adapters check interruption and the same body deadline after decoding a result and before starting downstream delivery. This covers transcript JSON parsing and the immutable PCM copy as well as streamed text. Expiry prevents a late result and a successful boundary. It cannot retract an output already handed to a sink or preempt a blocking callback. The next request owns a fresh deadline. An interrupt observed during a body read, between buffered reads or before delivery keeps the thread flag set and reports an `InterruptedIOException` with an `InterruptedException` cause. A body timeout alone does not set that flag.

Streaming chat also applies conservative character budgets: total line characters may not exceed one quarter of `maxResponseBytes`, and each line/event is limited to 65536 characters. Raw bytes are counted before decoding, including ignored fields and carriage returns. Invalid UTF-8 fails instead of altering text. LF, CRLF and CR line endings and an initial UTF-8 BOM are supported. This bounds decoded UTF-8 memory as well as response data. After headers, the reader and SSE parser share one monotonic deadline. A blocked read waits for the earlier of idle and total expiry. Already buffered data and completion events are checked against the total deadline, even when the scheduled close runs late. The scheduled task still releases the exchange during downstream work. Completed requests remove cancelled tasks immediately. A session interruption cancels cooperative HTTP work and fences stale downstream emissions.

The stream reader scans blocks of at most 8192 UTF-16 code units. A CR ends the current line immediately. A subsequent LF is consumed once, even when it arrives in a separate read. Both line and combined event limits apply independently of the transport chunk boundaries.

### Ordered provider queues

Each of `openai-transcribe`, `openai-chat` and `openai-speech` supports `providerQueueCapacity` independently. At `0` (default) the session worker calls that processor directly. At `1`–`1024` a dedicated serial worker may run one call and queue up to that many additional frames. Boundaries, text deltas and passthrough data always take this route. One [input optimization](../docs/performance-audit.md#buffering-microphone-packets) applies to `openai-transcribe`. With no earlier calls running or waiting, the session worker can append a PCM packet to the bounded utterance directly. This step makes no HTTP request and emits no output. Behind a prior call each packet still uses a queue slot and its own wait deadline. Stream, format, offset and byte limits apply to both paths. Use a session for queued stages. Direct dispatch requires the synchronous setting.

With only [speech](#ordered-background-speech) queued, the next recognition can start early. A slow recognition or chat call can still prevent the session worker from delivering earlier PCM. Queue the blocking stage as well if that matters. For example, the paired test sets `providerQueueCapacity: "64"` separately on recognition and chat, and `providerQueueCapacity: "16"` with `pcmChunkMillis: "20"` on speech. All three workers can then run at once. Each processor still handles frames in order.

Each queued frame holds an async handle until delivery finishes. Outputs rejoin the bounded session FIFO. Multiple stages share that FIFO and its separate handle limit. Account for the largest burst of microphone packets, text fragments and PCM chunks, including work in progress. A full queue or exhausted handle budget fails the session. Interruption cancels old work and waits for each worker to stop before resetting its processor. Graceful finish drains accepted work. HTTP timeouts apply to the calls and response reads, excluding prior queue time.

#### Waiting for a worker

`providerQueueTimeoutMillis` is a per-frame wait budget. It defaults to `0` (disabled). Values `1`–`300000` require a positive `providerQueueCapacity` on the same HTTP stage. For example, this fragment limits how long a frame can wait for a busy synthesizer.

```yaml
options:
  providerQueueCapacity: "16"
  providerQueueTimeoutMillis: "5000"
  pcmChunkMillis: "20"
```

The clock starts at dispatch to the provider queue and stops when that worker takes the frame. Input waiting in the session FIFO is outside this budget. The active request keeps its separate HTTP timeouts. Additional frames, response bytes and heartbeats cannot extend an existing wait. A queued boundary can time out while the previous request still produces audio. Choose a budget above the longest backlog you intend to drain, including the duration of earlier spoken replies. Expiry fails the session and closes a live WebSocket with `1011`. Interrupt cancels previous waits and each new frame gets a fresh budget. Each stage [shares one alarm](../docs/performance-audit.md#one-alarm-per-provider-queue) across pending frames. A delayed wakeup cannot authorize a late start. `config/voice.yaml` and `deploy/voice-assistant/runtime.yaml` leave queues and wait deadlines off.

## Separate audio streams

```yaml
stages:
  - type: audio-channel-split
    options:
      streamIds: "left,right"
  - type: openai-transcribe
    options:
      model: "your-transcription-model"
      speakers: "left=person-a,right=person-b"
      roles: "left=participant,right=assistant"
      maxStreams: "8"
      maxAudioBytes: "4194304"
  - type: transcript-gate
    options:
      maxSegments: "256"
```

Input `Audio` is signed 16-bit little-endian PCM, interleaved by channel. `audio-channel-split` emits one mono frame per channel in channel order. It preserves the sample rate and per-channel `startSample`, and assigns the configured unique stream names. Without `streamIds`, names are `<input streamId>/ch-0`, `<input streamId>/ch-1`, and so on. Configured name count must match the input channel count. This stage separates existing channels; it does not identify or separate speakers from a mixed mono recording.

`openai-transcribe` buffers each stream independently and makes one multipart WAV request per nonempty stream at `TURN_END`, `SPEECH_STOPPED` or `END`. Flush order is the order streams were first encountered. Audio frames are consumed; boundary controls pass through after generated transcripts. Partial cloud transcription is not implemented by this file-based adapter.

| Option | Default | Behavior |
| --- | --- | --- |
| `maxAudioBytes` | `4194304` | Total pending PCM bytes across all streams; 2–16777216 |
| `maxStreams` | `8` | Maximum distinct stream identities for the session; 1–32 |
| `speaker` | `user` | Fallback speaker identity |
| `speakers` | Empty | Comma-separated `stream=speaker` mappings |
| `roles` | Empty | Comma-separated `stream=role` mappings; fallback is attributed speaker |

Stream, speaker and role labels are limited to 128 characters. Mapping entries must be unique and nonblank. Commas and equals signs are delimiters in mapping configuration.

Each stream has its own cumulative sample cursor. A known first `startSample` anchors its timeline; unknown positions use the cursor. Known offsets must be ordered and exactly contiguous inside an utterance. Forward gaps are allowed between utterances; backward offsets are rejected. Sample rate and channel count remain fixed for a stream throughout the session. Timestamps are derived from sample offsets and rounded down only at output, so short utterances do not accumulate per-utterance rounding drift. These are media positions, rather than wall-clock timestamps.

Each emitted transcript has a deterministic session-local segment ID `<streamId>:<utterance sequence>`, revision zero, a distinct speaker/role attribution, and confidence `-1` to indicate that confidence is unavailable. Sequence numbers are allocated before the request; failed or interrupted requests can leave sequence gaps. Interruption discards buffered PCM while preserving accepted sample cursors, stream formats and sequence counters. Discarded accepted media therefore still advances the timeline. Pending audio references are released at flush/interruption, and no track's audio is mixed into another track.

One boundary covers every track. A timeout, provider error or downstream failure during the flush discards pending audio on all tracks and releases the pending byte budget. A direct caller can start a new utterance without an extra interrupt. Accepted sample cursors and formats survive. Only attempted uploads consume sequence numbers. Earlier transcripts remain delivered, and the failed boundary is not forwarded. Sessions still fail on an unhandled processor error.

The transcriber keeps private read-only views of immutable audio frames. It combines small fragments into 512-byte blocks and writes the WAV header and PCM into the final multipart body at flush. The pending byte limit counts PCM, excluding buffer descriptors, multipart headers and HTTP client storage. Each stream has at most one partially filled block. See [upload measurements](../docs/performance-audit.md#transcription-buffering-and-upload).

## Transcript revisions

Place `transcript-gate` before processors that trigger external work from transcripts. It defaults to `maxSegments: "256"`, `maxTextChars: "65536"`, and `passPartials: "false"`.

The gate tracks stable segment IDs and monotonic revisions. Older uncommitted revisions are ignored; conflicting facts at the same revision are rejected. A partial can become final at the same revision when its text and interval are unchanged. Speaker and role remain stable across revisions. Final speaker, role, text and interval are immutable: identical repeated finals emit nothing, while conflicting finals are rejected. Changing confidence or revision metadata does not replace an already committed final.

Setting `passPartials: "true"` forwards each accepted partial revision once. It does not create final transcripts from partials. An interruption removes uncommitted partial state and retains committed final identities. Retention is bounded by `maxSegments` (1–10000); oldest segment identities are evicted first, and replay after eviction may emit again. This is bounded session deduplication, with no durable delivery guarantee.

The gate indexes unfinished IDs and drops them on commit or eviction. The index covers 32 simultaneous tracks. For windows above 1024 it grows with the integer square root of `maxSegments`, up to 100 IDs. Above that count it discards the index. An interruption then clears a wholly unfinished window or scans a mixed window to preserve final transcripts. Indexing resumes once no unfinished IDs remain. Only `maxSegments` determines total retention.

## Text and images

`openai-chat` sends each input as an independent request: one system message plus one user message. It consumes `Text`, final `Transcript` and `Image` inputs. Partial transcripts and other frame types pass through. Use `prompt-template` for explicit retained conversation context and `transcript-gate` to suppress duplicate input finals. The template retains only incoming transcripts; it does not automatically retain downstream model replies. The default voice pipeline therefore does not maintain a complete user/assistant message history.

Only a nonempty text value in `choices[0].delta.content` emits a text frame. Extra fields and later choices still have to be valid JSON. An `error` field or a malformed suffix fails the event before any of its text is delivered.

For `openai-chat`, `contentIdleTimeoutMillis` limits the wait for a nonempty `choices[0].delta.content` value or `[DONE]`. Choose `0..300000` ms. The default `0` disables it. Set `contentIdleTimeoutMillis: "8000"` to allow eight seconds from response headers until the first value or completion. After each successful text delivery, the next wait starts when the sink returns. A space is text. Heartbeats, partial lines, role changes and empty strings leave this clock running.

Java callers can use `ProviderTimeout.from(failure)` on a direct provider exception to distinguish request, fixed body, read idle, content progress and queue wait timeouts. If the body timer closes the stream between reads, the reader reports the earliest applicable deadline. A normal close stays closed even if the budget later expires. The classifier ignores causes and suppressed errors so a backup failure is never attributed to the original timeout.

The reader checks the shortest remaining budget while waiting for bytes and checks the response clocks again on buffered events. No extra timer or thread is created. The fixed `timeoutSeconds` budget includes downstream work and always applies. A content timeout raises `HttpTimeoutException` and skips `TURN_END`. Already delivered text remains visible. Each request has its own clocks.

Additional options are `systemPrompt` (default `Be concise and helpful.`), `imagePrompt` (default `Describe this image.`), `maxOutputTokens` (default 1024, range 1–16384), and `maxInputChars` (default 65536, range 1–1000000). Requests use `max_completion_tokens`. Images are sent as inline data URLs and must fit the response-byte budget used by the adapter. SSE comments and multiline events are accepted. A missing `[DONE]` marker is a failed response, so truncated output never emits a successful turn boundary.

## Speech synthesis

By default, `openai-speech` passes through original text and accumulates it until `TURN_END` or `END`. It makes one request per nonblank turn. Interruption clears pending text. `voice` defaults to `alloy`. `maxTextChars` defaults to 4096 and accepts 1–4096. The output is 24 kHz mono signed 16-bit little-endian PCM.

| `pcmChunkMillis` | Delivery before the boundary |
| --- | --- |
| `0` (default) | Validate the complete body, then emit one audio frame with the default track and unknown start. |
| `10`–`1000` | Emit each full block as it arrives. Keep up to 48 bytes per configured millisecond in a local buffer. Emit a short, sample-aligned last block only at EOF. |

For example, `pcmChunkMillis: "200"` delivers 9600 bytes per full block regardless of HTTP fragmentation. Reserve the `speech` track for these frames. Its `startSample` begins at 0 per processor, advances by the samples handed downstream and survives a turn interrupt. Failed delivery can leave a gap. A new session has a fresh cursor. These positions count synthesized samples, independent of playback time.

With chunking enabled, `contentIdleTimeoutMillis` bounds the time from headers to a full PCM packet or EOF. It accepts `0..300000` ms, default `0` (off). A positive limit requires a positive `pcmChunkMillis`. The next wait starts only after a full packet reaches the downstream sink and the call returns successfully. Partial samples and incomplete packets do not renew it. EOF still permits a final short packet containing whole samples. The fixed body and byte idle limits remain in force. An expired packet wait is reported as `CONTENT_IDLE`. A new request starts a fresh clock. See [packet timeout checks](../docs/performance-audit.md#waiting-for-a-complete-speech-packet).

The read idle limit renews on byte progress. Chunks share the hard body deadline and `maxResponseBytes`. Empty audio, odd final bytes, overflow, interruption and failed writes end that request without a successful boundary. Earlier output may already have been consumed. No audio is replayed. Use whole-response delivery when validation must precede every audible sample.

By default the session worker sends each immutable chunk synchronously. A slow sink delays further reads. Chunk size alone introduces no request concurrency.

### One early speech request

Omit `firstSpeechDelimiter` or set it to an empty string for ordinary turn buffering. A nonempty literal of up to 16 valid UTF-16 units enables at most one early request. For example, set `firstSpeechDelimiter: "。"` on `openai-speech`. On the first match, including a match across several input frames, the stage forwards the original text frame once and synthesizes the accumulated prefix through that delimiter. At `TURN_END` or `END` it synthesizes any nonblank remainder and forwards the boundary once. Blank inputs skip synthesis. With no match the whole input remains buffered. Matching is literal, with no sentence detection or language model. Choose a marker safe to speak at, including when it occurs in names or numbers.

For delivery during an open chat stream, queue chat so that speech can process deltas, and queue speech so that the session can deliver the audio. The [timing fixture](../docs/performance-audit.md#speech-before-the-final-chat-delta) uses `providerQueueCapacity: "16"` on each and `pcmChunkMillis: "20"` on speech. Adjust both queue capacities and their wait budgets for the longest expected backlog. Use the default when the entire chat response must succeed before any speech.

`maxTextChars` counts the **whole turn**, including the prefix. Each HTTP call has separate byte limits, deadlines and potential provider charges. Two calls can change prosody, cost and completion time. A later chat failure cannot retract earlier audio. Interruption clears pending text and re-arms the first match. The published sample cursor survives. Failure while forwarding any text delta or synthesizing a prefix clears pending text before propagating the original failure. A rejected over-limit append leaves the previously accepted text unchanged.

### Ordered background speech

The [provider queue](#ordered-provider-queues) runs the existing synthesis implementation on one worker. Put speech last to preserve its output order. Later text cannot overtake earlier audio. `pcmChunkMillis` changes how a response is delivered. Only `firstSpeechDelimiter` starts synthesis before the final text boundary. Interruption clears the old text after the previous worker exits. Delivered samples keep their positions.

## Energy transitions

`rms-vad` compares normalized PCM RMS against `threshold` (default `0.02`, range greater than zero through one). It emits `SPEECH_STARTED` before the first active frame, and `SPEECH_STOPPED` after `silenceMillis` of inactive samples (default 300, range 1–60000). Sample duration accounts for sample rate and channel count. `END` emits a pending stop transition and resets state; interruption resets state.

The detector counts silent sample frames per channel at a fixed rate, so a change in packet size cannot move an exact threshold. A rate change carries the preceding duration in fractional milliseconds. Active audio clears accumulated silence. A direct `INTERRUPT` control and the session reset hook both clear speaking and elapsed silence without emitting a stop. `END` clears state before sending a pending stop, even if the consumer then rejects it.

The energy detector has one logical speaking state per stage. Feed one logical stream to it; do not combine independent tracks into that state. It is a deterministic energy threshold, without neural voice classification, automatic utterance semantics or speaker identification.

HTTP response consumption uses public JDK Flow backpressure with one demanded data batch and a terminal slot. Blocked reads cancel their subscription and preserve thread interruption on Java 17+, without polling or an extra per-response reader thread. A batch may contain multiple byte buffers; the configured raw response-byte budget remains a separate limit. See the [cancellation verification](../reports/java17/http-cancellation/README.md).
