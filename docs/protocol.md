<!-- ominicat-language-nav -->
[简体中文](zh-CN/protocol.md) · **English**
<!-- /ominicat-language-nav -->

# Frame protocol

The standalone transport accepts JSON **text** messages on `GET /ws`. Each JSON object represents one frame. WebSocket fragmentation is supported within the configured aggregate message limit; binary WebSocket messages are rejected. There is no polymorphic Java-class deserialization.

The default pipeline echoes frames. Other stages may consume, transform, or expand them. Per-session processing is ordered unless a configured composition explicitly changes that behavior. Client-provided identities and timestamps are data; they are not authorization boundaries or server-issued credentials.

## Content frames

### Text

```json
{"type":"text","text":"Hello, OminiCat."}
```

Each text frame is a chunk. Empty text is valid. Streaming chat emits multiple text frames followed by `turn_end`.

### Audio

```json
{"type":"audio","data":"AAA=","sampleRate":16000,"channels":1,"streamId":"microphone-1","startSample":0}
```

`data` is base64 of interleaved **signed PCM16 little-endian**, without a WAV header. Payloads must be nonempty and contain complete sample frames: byte length must be divisible by `2 * channels`. `sampleRate` is `1..384000` Hz; `channels` is `1..32`. Plugins can impose narrower format requirements.

`streamId` is a nonblank logical track identifier, defaulting to `default`. `startSample` is the per-channel offset within that track; `-1` means unknown and is the default. It is not a byte offset. The kernel does not reorder, resample, mix or synchronize tracks automatically.

The browser playground sends individual mono 16 kHz utterances, not a continuously streamed microphone track. The built-in speech output is mono 24 kHz PCM.

### Image

```json
{"type":"image","data":"iVBORw0KGgo=","mimeType":"image/png"}
```

Use base64 of an actual encoded image; the abbreviated sample above only illustrates the envelope. Payloads must be nonempty, and `mimeType` must be an `image/*` media type. The frame constructor does not verify file signatures or decode pixels. Provider and application adapters own image validation and their supported formats.

### Transcript

```json
{"type":"transcript","text":"Hello there","speaker":"speaker-1","startMillis":0,"endMillis":700,"finalResult":true,"confidence":0.98,"segmentId":"segment-7","revision":2,"role":"user"}
```

Speaker identity and application role are separate. `speaker` and `role` are nonblank. Timestamps satisfy `0 <= startMillis <= endMillis`. `confidence` is `0..1`, or `-1` when unavailable. `finalResult` distinguishes partial and final text. `segmentId` stays stable across revisions; `revision` is nonnegative.

For older clients, `segmentId` defaults to `speaker:startMillis-endMillis`, `revision` to zero, and `role` to `speaker`. Adapters handling revisable ASR segments should supply explicit IDs. The kernel carries revisions; conversation plugins define commitment, deduplication and conflict behavior. It does not perform acoustic speaker diarization.

## Correlation envelope

Any supported frame may be wrapped once:

```json
{"type":"envelope","id":"event-1","sessionId":"session-1","turnId":"turn-1","correlationId":"trace-1","causationId":"","originTimeNanos":100,"ingestTimeNanos":110,"emitTimeNanos":120,"frame":{"type":"text","text":"Hello"}}
```

Identifiers contain `1..256` characters; `causationId` may be empty and defaults to empty. `emitTimeNanos` defaults to `ingestTimeNanos`. The ordering invariant is `originTimeNanos <= ingestTimeNanos <= emitTimeNanos`. Nested envelopes are rejected. JSON parsing rejects duplicate property names, nesting beyond 16 levels and excessively long numeric literals.

Configured server processors are wrapped to preserve envelope metadata. Each emitted frame receives a fresh event ID, links its `causationId` to that stage's input ID, and retains session, turn, correlation and original timing values. Raw input stays raw. An interruption acknowledgement preserves the submitted envelope directly because it does not traverse stages.

Nanosecond values describe a monotonic clock domain, not Unix timestamps. Client and server clocks are not synchronized by this protocol. Do not subtract timestamps from independent clocks to claim end-to-end latency. For cross-system tracing, use caller-owned correlation identifiers and a tracing system that handles clock domains explicitly.

## Controls, cancellation and failure events

```json
{"type":"turn_end"}
{"type":"start"}
{"type":"interrupt"}
{"type":"end"}
{"type":"cancel","reason":"user_requested","scope":"turn","targetId":"turn-1"}
{"type":"failure","code":"provider_timeout","retryable":true,"scope":"request","nodeId":"speech-1","message":"Provider timed out"}
```

| Input | Transport behavior |
| --- | --- |
| `turn_end` | Queued as a normal `Control(TURN_END)`; the browser sends it after a form submission or recording |
| `start` | Queued as an explicit `Control(START)`; the browser sends it once on connection |
| `interrupt` | In an open session, drop pending work, fence the old generation at output submission, interrupt blocking stage I/O and acknowledge with `interrupt`. After accepted `end`, the same acknowledgment confirms receipt while draining continues. |
| `end` | Queue `Control(END)`, stop input, drain accepted work, clean up processors, then close normally |
| `cancel` | Forward an application cancellation event; the application/driver owns scope and target matching |
| `failure` | Forward a classified application event; it does not automatically trigger retries or terminate the session |

The transport does not synthesize a `turn_end`. Send needed application boundaries explicitly. An accepted `end` traverses the stages, allowing report emission or buffered output to flush before cleanup. If its input queue is full, the server returns `overloaded` and keeps intake open; retry `end` after reading pending output. No accepted frame is displaced to make room for it.

Studio checks its local 2 MiB send budget for a complete turn. This cannot make two socket writes atomic. Server admission is independent for each frame. After an `overloaded` error, check whether the turn needs to be interrupted or a new session started before sending more buffered media.

An `end` signal is not a barrier for independent asynchronous provider callbacks: it may reach a downstream stage before a delayed callback result. Graceful session completion waits for accepted asynchronous operations and their queued continuations. A stage requiring a complete-turn aggregate must coordinate its own operation completion before emitting a boundary; the transport cannot infer that relationship.

After upgrade an optional `initializationTimeoutSeconds` budget covers processor creation. The default is `0` (disabled). Heartbeats, queued frames and `interrupt` do not restart it. Expiry requests a `1011` close. A client must reconnect and decide explicitly whether to send new work.

An operation that throws can bypass its success callback. The server checks outstanding initialization, reset and drain deadlines again when the worker fails. If multiple operations are overdue, the earliest outstanding deadline determines the close reason and the timeout counter. A failure before expiry keeps its normal failure reason. Idle and write timers remain independent.

The worker checks outstanding operation deadlines between factories and before starting the assembled pipeline. After a turn reset it checks an accepted drain again before resuming input, including when `resetTimeoutSeconds` is disabled. This prevents a delayed event loop from letting queued work cross either boundary after expiry. An already running factory or hook must still cooperate with cancellation.

Before calling the next processing stage, the worker checks for an expired drain. This covers ordinary inputs, `end`, synchronous emissions and asynchronous continuations. Before each reset hook it checks both the reset clock and any accepted drain. On expiry, no further processor or reset hook starts at these boundaries. Reverse cleanup still runs. These checks cannot stop an invocation already in progress, revoke accepted external work or interrupt a plugin's private queue directly.

With `resetTimeoutSeconds` enabled, the first `interrupt` while open starts a clock that ends only after successful worker reset. An acknowledgment still confirms invalidation only. Repeated interrupts replace the pending turn without extending the clock. If it expires, expect a `1011` close with reason `Pipeline reset timed out`. Replacement input queued behind a late reset cannot start. Reconnect to continue.

Pipeline replies keep their individual WebSocket message boundaries. The channel loop can take up to 32 already reserved frames totaling up to 16 KiB [in one task](performance-audit.md#ordered-websocket-write-groups). Up to eight such tasks (256 frames and 16 KiB in total) can share a handoff before submissions use the usual Netty queue. Each task flushes the first frame immediately, then every eight and at the end of the task. It never waits for a group to fill. An interrupt acknowledgement follows all previously submitted pipeline output and stays ahead of replacement output.

`writeTimeoutSeconds` defaults to `0` (disabled). After upgrade the event loop monitors unfinished writes separately, including pongs and interrupt acknowledgements. Unfinished writes from the same flush share an alarm. A completion retires only its own write. A later flush cannot refresh an earlier alarm. If a write is still pending when its timer runs or the loop observes completion at or beyond the deadline before running its timer, the server requests `1011` with reason `WebSocket write timed out`. The close follows earlier writes. After two seconds the server forces disconnect even if the client cannot read the reason. A busy event loop can delay timer execution. Local write completion does not acknowledge delivery at the client.

The optional `drainTimeoutSeconds` applies only to an accepted `end`. Expiry requests cancellation and a WebSocket `1011` close, even when pings keep the connection active. With the default `0`, the server sets no drain timer. Idle and output limits remain independent.

Once this limit expires the server rejects new pipeline output. It preserves the order of writes already submitted before expiry. Delayed transport alone does not turn a timely completion into a drain failure.

After the WebSocket upgrade, pings and transport deadlines remain active while processors are being created. Early input uses the same bounded FIFO. A full FIFO can reject `end`, so retry after it drains. An accepted `end` starts the configured drain clock immediately, including remaining construction time. A turn `interrupt` invalidates old input while construction continues. Closing the session also interrupts the factory.

Cancellation scopes are `request`, `turn` and `session`. The linear WebSocket driver does not maintain an owned request/turn index and does not broaden a scoped `cancel` into an unconditional session interruption. Use `interrupt` for the transport's implemented interruption behavior. Identity fields do not permit cancelling a different socket's work.

For an open session, the interrupt acknowledgment follows output that was already submitted to Netty. Output still being encoded from the invalidated generation is discarded before byte reservation and write submission, including output that exceeds the configured limit. The acknowledgment confirms logical invalidation. A close frame submitted by the server follows already queued acknowledgments. Worker reset and provider cleanup proceed cooperatively, and already submitted output or external effects can still take effect. Clients manage their own playout buffers. Studio stops playback on manual or capture-energy interruption and ignores in-flight audio through the last ordered acknowledgment. Its 15-second client wait is independent of the server reset deadline. See [Studio controls](studio.md).

Control output includes lowercase `start`, `end`, `interrupt`, `turn_end`, `speech_started` and `speech_stopped`. The standalone decoder only accepts the listed client controls; voice activity signals can be produced by plugins or submitted through Java.

`Failure` fields are application-supplied classifications. `code` and `scope` contain `1..128` characters; `nodeId` contains `1..256`; `message` contains `1..2048`. `Cancel.reason` and `targetId` contain `1..256`. Emitting adapters must sanitize their own failure messages. A received failure frame is not a trusted server incident report.

## Plugin output

Custom Java `Frame` implementations use an output-only envelope:

```json
{"type":"EvaluationFrame","data":{"policyVersion":"v1","score":0.8}}
```

The example illustrates the shape; actual fields depend on the plugin. The type is the implementation's simple class name and is not a stable global schema namespace. Applications that need a versioned external contract should supply a dedicated transport codec. Custom inbound frame class names are not accepted.

The server writes the bundled `EvaluationFrame` and `StepFlowProcessor.StepEvent` values directly inside `data`. Class identity selects this path. Other plugins, including types with the same simple name, retain the default `FrameCodec` JSON tree conversion. Output shape and byte limits are unchanged.

A plain text frame in the exact form `{"type":"text","text":"hello"}` can be read and written directly. The server checks the entire prefix, body and suffix. This path excludes raw controls, backslashes, quotes in the value, extra fields and trailing data. Other spellings still use the JSON codec. For that path, the server reads ASCII messages of at least 512 bytes from the WebSocket buffer and uses Netty text conversion for the rest. The wire limits and JSON rules are unchanged. Returned media owns its bytes after the network buffer is released.

The standard unescaped audio and image messages can separate a base64 value from its JSON metadata. The type and field layout must match before the split. The strict base64 decoder checks the entire value. The JSON parser still checks the object, field types, nesting, duplicate keys and trailing input. Both the built-in encoder and the Studio image field order are covered. Clients can keep using other field orders or escaped values.

## Limits and error handling

Audio and image outputs can fail early when the base64 payload alone exceeds the message limit. Text and transcripts use the text length as a lower bound. Outputs that pass this first check must still fit with all JSON metadata and escapes. The [outbound measurements](performance-audit.md#outbound-media-encoding) include exact-limit and one-byte overflow checks.

`maxFrameBytes` applies to the full UTF-8 JSON message, including base64. A full session input queue returns an error without silently dropping accepted frames:

```json
{"type":"error","code":"overloaded","message":"Session input queue is full or closed"}
```

Invalid JSON, unknown types and invalid modality fields return `invalid_frame` with a sanitized message. Each valid decoded incoming message increments the inbound frame counter, including controls and messages rejected for queue pressure. Rejections have a separate counter.

Outgoing JSON messages are individually limited to `maxFrameBytes`. When converting a JSON string to UTF-8 for WebSocket output, the server replaces each unpaired UTF-16 surrogate with `?`. A following character, including a valid surrogate pair, is encoded separately. Pending data and Pong payloads share a budget of at most four times that configured size, in addition to Netty writability checks. Pressure cancels processing immediately and forces a stalled socket closed after a two-second deadline. This payload budget excludes frame headers and total JVM allocations. A slow consumer must read frames promptly.

| Outcome | Code / status |
| --- | --- |
| Completed pipeline or client closure | WebSocket `1000` |
| Unsupported binary input | WebSocket `1003` |
| Oversized/invalid WebSocket input or idle timeout | WebSocket `1009` |
| Processor initialization/execution failure, output failure, write timeout, reset timeout or drain timeout | WebSocket `1011` |
| Output exceeds the message/pending-byte budget or channel is nonwritable | WebSocket `1013` |
| Maximum active sessions reached | HTTP `503`, before upgrade |
| Missing/invalid configured bearer token | HTTP `401` |
| Unrelated browser origin | HTTP `403` |

An inbound ping restarts the idle clock. Output alone cannot keep a session alive. On expiry before upgrade the listener closes TCP. After upgrade the server requests an ordered `1009` close and retains the two-second force-close limit for a stalled peer.

Authentication is described in [configuration](configuration.md). `/health` returns `{"status":"up"}`. `/metrics` exports aggregate counters and gauges for raw connections, active sockets, retained admission, live pipeline workers and pending output payload bytes, without conversation content or per-session labels. The read-only [`/api/runtime`](studio.md) supplies the Studio overview/debugger with an allowlisted configuration blueprint and JVM/aggregate gauges; it introduces no new frame types. Optional `/ws?observe=1` connections expose bounded stage events through `/api/activity`; ordinary connections remain unobserved. This is an operator journal, not a task commit or durable delivery protocol. Admission is released only after the socket closes and the worker completes cleanup. There is no durable delivery, retransmission, session resumption or exactly-once guarantee in this transport.

The `ominicat_websocket_timeouts_total` counter has five fixed `phase` values. `initialization` covers processor construction, `idle` covers a WebSocket read timeout, `reset` the wait for turn reset, `write` a pending write and `drain` covers the wait after accepted `end`. Each winning timeout also increments `ominicat_session_failures_total` once. Check the phase before changing a budget. Heartbeats renew only the socket idle timer. A timer that loses a race to another close, a pre-upgrade HTTP timeout, a provider failure and an `interrupt` acknowledgment do not increment these five series.

The separate `ominicat_provider_timeouts_total` counter records a bundled HTTP timeout only when that failure closes the session. Its five `phase` values distinguish waiting for headers (including connection setup), the fixed body budget, a pending read, missing chat text or speech packets and waiting for a queued worker. These are `request`, `body`, `body_idle`, `content_idle` and `queue` respectively. Each close still contributes once to `ominicat_session_failures_total`. A provider HTTP status such as `504`, manual interruption, a recovered failure and a transport deadline do not add to this counter. No message, endpoint or session identifier becomes a metric label. See [timeout checks](performance-audit.md#distinguishing-provider-timeouts).
