<!-- ominicat-language-nav -->
[简体中文](zh-CN/studio.md) · **English**
<!-- /ominicat-language-nav -->

# OminiCat Studio

Studio is the runtime's bundled, same-origin browser console. Its operation overview and pipeline debugger are separate views. The page and its assets ship inside the Java 17 server JAR; using it requires no frontend build or external service.

```sh
./mvnw -B verify
java -jar ominicat-server/target/ominicat-server.jar --config config/studio.yaml
```

Open `http://127.0.0.1:8080/`. The [offline Studio configuration](../config/studio.yaml) runs three real processors: RMS energy detection, transcript revision gating and multimodal echo. It needs no provider credentials. The regular [demo](../config/demo.yaml) remains a single echo stage. A model/voice configuration uses its own configured processors and credentials.

## Explore the task board

The default `#overview` view arranges observed work in columns: incoming content, each actual configured processor and emitted outputs. Task cards show bounded content previews and stage invocations show observed input/output. Click a task, invocation or output to inspect its retained journal, frame references and handoffs. JVM resources stay in a compact secondary strip.

Studio groups a task by server-owned WebSocket session plus the caller's correlation ID. This is an observation group, not a kernel task lifecycle or a universal agent abstraction. Raw frames without a correlation remain unassigned. The server exposes one configured pipeline; the board does not invent planners, workers or model stages.

Activity tokens replay actual retained events across curved links. Replay intentionally slows down fast local processing and is labelled separately from real execution times. Journal sequence is insertion order, not a causal total order: concurrent output acceptance and downstream entry can arrive in a different order. Frame IDs, causation references and invocation IDs preserve their distinct meanings. A synchronous return, asynchronous completion or Netty write is not a committed business result.

Drag a module header to rearrange its display position. This does not edit execution order. Main arcs connect configured module ports; task handoffs connect visible cards through ports outside the module, clear of scrollbars. Use the wheel or grab the visible scrollbar inside a task column to scroll that column. Empty-space dragging pans the canvas; zoom and **Reset layout** are separate controls. Reset restores module positions and column scroll positions without deleting activity. Hidden cards have no dangling handoff links.

Choose **Prepare offline example** to prefill synthetic text and enter the separate `#debug` view, only when all configured processors are in the local example allowlist. Connect explicitly, then send the sample. Other configurations can be inspected by opening the debugger and starting a session. Opening a view or a detail panel never starts a WebSocket or provider call. Reduced-motion and pause controls stop visual playback.

## Operate a session

In the debugger, connect to create a WebSocket session, then send text, a final transcript, an image or a bounded microphone utterance. Transcript speaker/role and media positions are frame data; a transcript input does not perform speech recognition. Microphone capture requires localhost or HTTPS and browser permission. Interruption stops local capture/playback and asks the runtime to fence the current generation. Manual disconnect releases the browser session and local media resources. Leaving the debugger also cancels local capture/playback and invalidates unfinished media reads.

Studio allows 15 s for a WebSocket handshake. On expiry the client closes that attempt and resets the connection controls. A manual retry starts its own deadline. This limit stops at open and never interrupts an established session or its final drain.

After sending `end`, Studio waits up to 120 s for the socket to close. If the current runtime snapshot advertises a longer budget including grace, Studio uses `drainTimeoutSeconds` plus 15 s instead. A missing snapshot or a disabled server drain timer leaves the browser limit at 120 s. Traffic and later snapshots cannot restart that clock. An explicit rejection of `end` restores the controls for a manual retry. On timeout Studio closes the connection and releases local media without replay. Check the result before sending again. A disconnect does not prove that remote work was rolled back.

Sending `end` stops input capture and lets replies play during drain. After a clean requested close (`1000`) with no outstanding interrupt, an already running player can [finish the last reply](performance-audit.md#playing-the-last-reply-after-end). It closes after the last source ends. A timer uses the remaining scheduled duration plus 1 s in case an end event never arrives. Reconnecting, muting, hiding the page or leaving the debugger discards the remaining sound. After close, a suspended player is discarded immediately and cannot resume later.

Handshake, interrupt acknowledgement and final drain each have their own absolute deadline. One timer follows the earliest. Acknowledging an interrupt during drain never extends the drain deadline. A delayed message, error or close cannot replace a timeout with a later result. Studio rechecks before writing each part of a turn. If the deadline passes after sending the payload, the server may already have handled it. Check the outcome before trying again.

Before sending text, a transcript, an image or a recording, Studio checks the UTF-8 byte size of each frame and local buffer space for both the payload and `turn_end`. If they do not fit, neither frame is sent. Typed input remains available. If the boundary fails after the first send, Studio disconnects that session and does not retry. The first frame may already have had an effect. Check the outcome before submitting again.

Manual interruption and energy barge-in immediately stop local playback. Studio still logs messages already on the wire. It discards their audio before decoding it until the last interrupt is acknowledged. Each enveloped acknowledgment echoes the original `id`. For raw interruptions Studio counts ordered raw replies. Use envelopes if a custom stage emits its own `interrupt` controls, as a raw reply has no identifier.

Studio waits up to 15 seconds from the first outstanding interrupt. Activity and later interrupts cannot renew this budget. If a local send fails or the acknowledgment is missing or late, Studio disconnects and clears local media. You can start a new session explicitly. Nothing is replayed automatically. A successful acknowledgment does not wait for worker cleanup. The optional server `resetTimeoutSeconds` still governs that work.

Studio allows 30 s in total for microphone permission, loading the audio worklet and resuming the audio context. Once recording starts it has its own 15 s limit. Reading a selected image has a separate 30 s deadline. If setup times out, Studio resets the affected control and sends no partial input. Leaving an input mode cancels its pending media setup. Retry explicitly. The browser may still display its native permission prompt. Studio stops any late audio tracks and discards late file bytes.

The [microphone worklet](performance-audit.md#bounded-microphone-capture) caps input samples at 15 seconds even if the main thread stalls. The page downsamples or upsamples into 16 kHz mono PCM16 as blocks arrive. Transmission still waits for manual stop or the capture limit. Interrupting discards unsent recording data. Automatic energy barge-in keeps recording the new turn.

If the browser suspends playback, Studio waits up to 30 s for the audio context to resume. Incoming chunks share that deadline. A later suspension with queued sources starts a new 30 s recovery, even after the final chunk. The queue includes both waiting and scheduled audio and holds at most 32 playback buffers or 15 s, whichever comes first. A failed or late resume, overflow, mute, interrupt or disconnect discards queued sound and closes the playback context. The WebSocket can stay open after a playback error. Enable sound again if browser permissions require a gesture.

Studio [decodes incoming PCM](performance-audit.md#decoding-pcm-for-studio-playback) with `Uint8Array.fromBase64` if available. Older browsers still use `atob`. For [positioned PCM](performance-audit.md#contiguous-pcm-playback), the browser can combine adjacent unscheduled frames. Eligibility requires a nonblank `streamId` up to 128 characters, consecutive safe integer sample positions, equal rates and equal channel counts. A merged buffer holds at most 100 frames, one second and 1 MiB. Unpositioned frames keep their own buffers.

Studio schedules the first positioned buffer immediately but requests a playback time 8 ms ahead of the audio clock on an idle track. A buffer already scheduled at a turn boundary takes precedence. Within a turn, late packets cannot add another lead. Untimed audio keeps immediate playback. The extra time is silence and the existing 15 s budget still counts PCM only. With at least 16 sources scheduled and at least 100 ms of sound ahead, Studio can hold the last run until the next source ends. A `turn_end` or `end` also flushes that run. While waiting for permission these boundaries separate runs without starting playback or renewing the deadline. Grouping affects local playback only. WebSocket traffic, activity records and the 15 s limit still cover the original audio.

The graph shows the configured stage order. Its flow animation is driven by this browser's actual send/receive events and illustrates direction; it does not certify that every stage handled a particular frame. The aggregate API declares `nodeTracing: false`: ordinary connections are not traced. Optional activity recording adds stage event observations, but stage queue depths and individual node CPU usage remain unavailable. Client response timing uses one browser clock and an explicitly correlated first output, rather than subtracting client and server timestamps. An output is not necessarily a completed model response or final result.

Studio tracks up to 64 unanswered correlated requests. One timer follows the oldest entry. Each measurement ends at the first matching reply or after 60 s on the browser clock, including when runtime polling is unavailable. A reply at or beyond the deadline still appears in the log and cannot update the timing. Interruption and disconnect clear outstanding measurements. Expiry affects only local measurements and sends no cancellation.

Runtime counters cover all connections, while the local frame stream describes this browser. The runtime snapshot is a collection of concurrent aggregate gauges, not an atomic checkpoint. HTTP observation requests themselves count as TCP connections. Zero pending output is not by itself proof that every session has drained; admission and pipeline-worker gauges remain relevant.

### Playing interactive voice

Start the server with the [interactive voice configuration](configuration.md#interactive-voice) to let Studio play earlier chunks while later PCM is still arriving. Use the normal recording controls. Studio submits one utterance when you stop recording. Playback can start once synthesis has delivered a complete chunk. The audio service must send PCM progressively for this to help. See the [browser measurements](performance-audit.md#from-recording-stop-to-playback) for scheduled starts and observed gaps.

## Resource meanings

| View | Meaning |
| --- | --- |
| Heap | JVM used, committed and maximum heap from `MemoryMXBean` |
| Direct buffers | JDK direct buffer pool usage/capacity; not total native memory, RSS or Netty's pooled reservation |
| Platform threads | `ThreadMXBean` live/daemon/peak counts; excludes virtual threads on newer JDKs |
| Uptime | JVM uptime, which can predate an embedded server instance |
| Capacity | Configured per-session input, session/connection and message/output limits |

An unavailable JVM gauge is represented by a negative value and displayed as unknown. Small samples and manual browser traffic do not establish production capacity. CPU, allocation and GC profiling remains a separate [reproducible workflow](performance.md).

## Configuration boundary

The running configuration is read at startup. Studio does not remotely replace it or mutate a live session's graph. A local YAML draft/export is separate from the running graph; complete required plugin options, save the file and restart the runtime to use it.

Runtime metadata deliberately omits plugin options, model names, prompts, endpoint URLs, credential references and the configured token environment-variable name. A draft built from that metadata is not a complete backup of the original YAML. Restore required options and authentication explicitly; never copy the browser bearer token into an exported file.

## Read-only runtime API

The server reuses the public stage description across polls. It samples counters and JVM gauges anew for each request. The response keeps `Cache-Control: no-store`. See [runtime status snapshots](performance-audit.md#runtime-status-snapshots).

`GET /api/runtime` returns schema version 1:

| Field | Contents |
| --- | --- |
| `pipeline` | Ordered stage IDs, indexes and plugin types; `editable: false`, `nodeTracing: false` |
| `config` | An allowlist of capacities and idle, drain, message and output limits |
| `security` | Whether bearer authentication is required, without its value or environment reference |
| `activity` | Whether connection-opt-in activity recording is supported |
| `runtime` | Java version, worker backend, processor count and JVM uptime |
| `metrics` | Aggregate frame, connection, admission, worker, rejection, failure and output-byte counters/gauges |
| `memory`, `threads` | The resource measurements defined above |

The endpoint uses the existing bearer authentication, loopback Host validation and same-origin browser checks. Non-GET requests fail. Responses use `Cache-Control: no-store`; no conversation content or per-session identifiers are returned. Health and the fixed console assets remain public. Provider credentials stay on the server. See [configuration](configuration.md) for authentication and deployment.

Snapshots are generated only on HTTP requests. Ordinary WebSocket connections have no activity processor wrappers or per-stage observation clocks. Browser observation and rendering have their own costs and are outside the recorded numeric-frame kernel benchmark.

Studio gives each metadata and activity request its own 5 s deadline covering both response headers and JSON. Refreshing, hiding or leaving the page retires pending reads immediately. Late responses cannot change the display, move an activity cursor or start another retry. Restoring the page resumes observation without reconnecting the WebSocket or starting capture.

Metadata retries after 1 s. Advertised activity polls after 700 ms, immediately follows pages that advance the cursor and retries failed reads, 408, 429 and server errors after 2 s at the last accepted cursor. Other 4xx responses pause the activity reader until explicit activity refresh or a token change. A token change or 401/403 on either endpoint clears task previews and resets the cursor. After a token change, Studio waits for a new snapshot advertising activity support.

## Optional activity API

Connect to `/ws?observe=1` to record that connection. `/ws` and `/ws?observe=0` generate no activity events. Studio's **Record task activity** checkbox chooses this for the next connection. Recording is optional and implemented in the server adapter; it does not add a kernel domain contract or change frame payloads.

`GET /api/activity?after=N` returns at most 128 events from a process-local 1,024-event ring. The response includes `streamId`, `oldestSeq`, `latestSeq`, `nextCursor`, `gap`, `lost`, `reset` and `incomplete`. A restart or overwritten history must remain visibly incomplete. Nanosecond event times are decimal strings so JavaScript does not lose integer precision. Time differences are meaningful only inside this server clock domain.

The server captures a consistent page before encoding. It can reuse one response body for the same cursor until the next append. This in-memory optimization leaves HTTP caching disabled. A concurrent reader can finish an earlier snapshot. Use its returned cursor to continue.

Events include server session, caller session/correlation, frame/causation and invocation references, configured stage, phase, outcome and preview. Known text/transcripts retain at most 240 characters; audio/images retain metadata rather than media bytes. Unknown frame types are not reflected or stringified. Exception messages and plugin options are excluded. **Text previews are content**: authorized API readers can see previews from other opted-in connections in this process. This is a runtime-wide operator view, not a tenant-isolated or durable audit store. Use synthetic content when demonstrating it.

The activity endpoint has the same authentication, Host/origin, GET-only and `no-store` boundaries as the runtime endpoint. This opt-in observer has allocation and synchronization costs. It is intended for bounded inspection, not as evidence that traced workloads equal the unobserved kernel benchmark. The browser also bounds retained events, task groups, cards and flight tokens and labels missing/evicted history.

| Browser window | Bound |
| --- | ---: |
| Global retained activity events / correlation groups | 512 / 48 |
| Retained events per group / queued replay events | 64 / 48 |
| Visible input / per-stage / output cards | 6 / 4 / 4 |
| Visual particles / flying tokens | 32 / 8 |
| Client frame log / aggregate samples | 80 / 60 |

These are local observation windows; reaching a display limit does not cancel server processing or establish business completion.
