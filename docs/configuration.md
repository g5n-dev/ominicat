<!-- ominicat-language-nav -->
[简体中文](zh-CN/configuration.md) · **English**
<!-- /ominicat-language-nav -->

# Configuration

OminiCat reads YAML once at startup. Restart the runtime to apply a changed configuration. Unknown server properties fail early; each plugin owns validation of its string-valued options. Factories are created and closed during a startup preflight before the listener binds, then created afresh for each accepted session. Factory construction must not start external requests or long-running work.

```sh
java -jar ominicat-server/target/ominicat-server.jar --config config/demo.yaml
```

Running without `--config` uses the same loopback echo defaults. Invalid command-line arguments exit with code 2.

## Server settings

Each mapping key must be unique, including keys within a stage or its options. Supply whole numbers for server ports, capacities, byte limits and timeout seconds. Omit a field to use its default. An explicit `null`, blank, fraction or floating-point value fails at startup. For example, `resetTimeoutSeconds: 0.8` previously truncated to `0` and disabled the deadline. Use `resetTimeoutSeconds: 1` for one second. Quoted integer values remain supported. Each plugin still validates its own string options.

```yaml
host: 127.0.0.1
port: 8080
queueCapacity: 256
maxSessions: 256
maxConnections: 512
maxFrameBytes: 1048576
idleTimeoutSeconds: 60
# tokenEnv: OMINICAT_TOKEN
stages:
  - type: echo
    options: {}
```

| Setting | Default | Meaning / bounds |
| --- | --- | --- |
| `host` | `127.0.0.1` | Bind address; nonblank |
| `port` | `8080` | `0..65535`; zero selects an available port |
| `queueCapacity` | `256` | `1..65536` pending input frames per session, plus active work |
| `maxSessions` | `256` | `1..100000` admitted WebSocket sessions; admission remains occupied until socket closure and worker cleanup both complete |
| `maxConnections` | `max(32, 2 * maxSessions)` | `1..1000000` accepted TCP connections, including incomplete HTTP/WebSocket handshakes |
| `maxFrameBytes` | `1048576` | `1024..16777216` bytes per complete WebSocket JSON message |
| `idleTimeoutSeconds` | `60` | `1..86400` seconds without incoming socket activity |
| `initializationTimeoutSeconds` | `0` | `0..86400` seconds to finish building a session after WebSocket upgrade. Zero disables this deadline. |
| `resetTimeoutSeconds` | `0` | `0..86400` seconds to finish a turn reset. Zero disables this deadline. |
| `writeTimeoutSeconds` | `0` | `0..86400` seconds per outstanding WebSocket write after flush. Zero disables this deadline. |
| `drainTimeoutSeconds` | `0` | `0..86400` seconds after accepted `end` to complete processing and cleanup. Zero disables this deadline. |
| `tokenEnv` | absent | Name of a required bearer-token environment variable |
| `stages` | one `echo` stage | Ordered list of `1..64` plugin definitions |

When a wildcard listener (`0.0.0.0` or `::`) requests port `0`, startup asks the OS for a candidate using a temporary unconnected socket. It then binds the requested wildcard explicitly with address reuse off. Up to 32 attempts handle bind conflicts. A fixed port or a specific interface keeps the single bind. This avoids an observed case on macOS where a loopback service already served the chosen port. See [binding checks](performance-audit.md#ephemeral-wildcard-listeners).

Limits are per session and do not establish a machine-wide memory budget. Media frames contain payload bytes; JSON/base64 adds overhead. A queue with 256 large frames consumes much more memory than 256 small text frames. Size limits, session admission and queue capacity should be tuned together for the workload. Output has its own finite pending-byte budget, and nonwritable connections are closed under pressure. Details are in the [protocol](protocol.md).

Pong and data output share that finite budget. Output pressure cancels processing immediately, and a socket with an unflushable close frame is forcibly closed after two seconds. A plugin that ignores interruption keeps its admission slot until cleanup completes, so reconnecting cannot create unlimited orphan workers. Transport shutdown cannot forcibly kill arbitrary Java code; retained worker/admission gauges remain visible.

`idleTimeoutSeconds` measures inbound activity. Each ping restarts the clock. Outbound traffic alone does not extend the deadline. For long-running requests, send periodic WebSocket pings or increase the timeout. On expiry before upgrade the listener closes TCP. After upgrade the server requests an ordered `1009` close and retains the two-second force-close limit for a stalled peer.

Set `initializationTimeoutSeconds` to limit how long a new WebSocket can wait for its processors, including waits for a legacy factory. The timer spans all stages and stops once assembly succeeds. Renewing socket activity or interrupting a turn leaves this deadline unchanged. If `end` is accepted during setup, the drain deadline can also expire. The first expiry requests cancellation and a `1011` close. Startup preflight before binding is independent. The existing Java constructors still default to disabled. Code using record patterns must account for the new component.

`resetTimeoutSeconds` starts when an open session receives an `interrupt`. It covers the wait for old work to return, cancellation actions and processor reset hooks. During initialization it also includes any remaining construction time. A successful reset disarms the timer before processing the replacement. Repeated interrupts share the pending timer. An accepted `end` keeps an existing timer but subsequent interrupts during drain start none. On expiry the server requests a `1011` close and retains admission until both the connection and worker have stopped. Reconnect explicitly. No input is replayed.

`writeTimeoutSeconds` limits the time an individual WebSocket write may remain pending after flush on the channel event loop. Each completion retires only its timer and checks whether its deadline has already passed. A slow reader can keep sending heartbeats and stay below the output byte limit. Neither extends this deadline. A timeout requests cancellation and close code `1011`. A blocked connection can disconnect without delivering the close frame. This is a local transport signal. Bytes accepted by the socket can still wait in the network or at the peer.

An optional `drainTimeoutSeconds` deadline starts once the server accepts `end`. A rejected request starts no timer. Pings renew the inbound idle timeout only. Further frames, including `interrupt` during drain, cannot extend the drain deadline. On expiry the server cancels the pipeline and requests a `1011` close. A slow or blocked processor still holds its admission slot through cleanup. The deadline applies to WebSocket sessions. Direct kernel callers still control their own cancellation.

The deadline covers processing and cleanup. Output submitted before expiry remains ordered ahead of close. The time until the peer receives it is outside this budget.

## Plugin options

```yaml
stages:
  - type: openai-chat
    options:
      model: "your-chat-model"
      apiKeyEnv: OPENAI_API_KEY
      baseUrl: https://api.openai.com/v1
      timeoutSeconds: "30"
      bodyIdleTimeoutMillis: "5000"
      maxOutputTokens: "1024"
      systemPrompt: "Respond concisely."
```

The `type` is an installed `ProcessorFactory.type()`. Plugin options use strings, including numeric and boolean settings. `apiKeyEnv` is the **name** of an environment variable, not its secret value. Model names are selected by the caller; availability and modality support depend on the chosen provider. The compatible HTTP client requires HTTPS, except for loopback endpoints used for local development and tests. HTTP redirects are not followed.

The example opts into a 5000 ms body read-idle limit for chat. The range for `bodyIdleTimeoutMillis` is `0..300000` and it defaults to `0` (disabled). Each successful byte read renews the next read's budget. The separate request and whole-body limits from `timeoutSeconds` still apply. WebSocket pings refresh the connection's `idleTimeoutSeconds` only. See the [HTTP settings](../ominicat-providers/README.md#http-settings).

If a chat service keeps sending heartbeats without text, set `contentIdleTimeoutMillis: "8000"` on `openai-chat` to allow eight seconds for the first nonempty text or `[DONE]` after headers. The clock restarts after each successful text delivery. Comments, empty deltas and partial bytes can satisfy `bodyIdleTimeoutMillis` but never renew this wait. The range is `0..300000` ms and the default `0` disables it. Allow for model startup and long pauses when choosing this value.

For chunked `openai-speech`, set `contentIdleTimeoutMillis: "12000"` to allow twelve seconds for one complete PCM packet or EOF. Use a positive `pcmChunkMillis`. The same `0..300000` ms range applies, with `0` disabling this clock. Only a full packet delivered downstream renews the wait. If `bodyIdleTimeoutMillis` is shorter, silence can time out first. Set both values with the expected synthesis startup time and packet size in mind.

The body deadline uses elapsed time from the response headers. Reading bytes renews only the idle limit. A request that fails after partial text emits no successful `TURN_END`. The next request receives fresh budgets.

The built-in factories are `echo`, `rms-vad`, `audio-channel-split`, `transcript-gate`, `openai-transcribe`, `openai-chat`, `openai-speech`, `conversation-evaluator`, `prompt-template`, and `step-flow`. Refer to [plugin documentation](plugins.md) and [conversation primitives](../ominicat-conversation/README.md) for individual options and frame behavior. Different provider stages can use different endpoints, models and credential environment variables.

For a clip-based voice path, order stages as transcription → chat → speech. Send PCM chunks followed by `turn_end` to flush buffered transcription streams. Chat emits a `TURN_END` when its SSE response completes; speech buffers text until that boundary. This does not turn the HTTP transcription adapter into continuous streaming ASR. An RMS stage detects energy events; those events do not automatically interrupt playback.

Ordinary configuration failures identify the stage and option keys while suppressing the original factory exception, which may contain sensitive values. Fatal errors propagate after all earlier owned resources have been offered cleanup. Inspect the named stage's documented requirements, numeric bounds and referenced environment variables. A successfully validated factory can still fail during actual provider I/O; that failure closes its session without sending provider details to the client.

## Voice example deadlines

The [voice example](../config/voice.yaml) sets separate 10 s session initialization, turn reset and pending write deadlines, a 10 s read idle limit at all three HTTP stages and a 90 s drain limit. These are example settings. Measure the longest healthy pauses from your services before selecting deployment budgets. Each optional limit defaults to disabled.

| Timer in the example | Starts or resets | What cannot extend it |
| --- | --- | --- |
| `idleTimeoutSeconds: 120` | Inbound socket activity, including ping | Local work and outbound messages |
| `initializationTimeoutSeconds: 10` | Once after upgrade, before session construction | Pings, input or turn resets |
| `resetTimeoutSeconds: 10` | First `interrupt` in an open session since the last completed reset | Repeated interrupts, pings and queued input |
| `writeTimeoutSeconds: 10` | An individual frame still pending after flush | Peer heartbeats and other writes |
| `timeoutSeconds: "30"` | A new HTTP request, then a separate 30 s body budget after headers | Bytes, comments and WebSocket traffic |
| `bodyIdleTimeoutMillis: "10000"` | Each unsatisfied read gets a fresh budget after byte progress | Empty batches, wakeups and WebSocket pings |
| `drainTimeoutSeconds: 90` | Once when `end` is accepted | Pings, later input and interruption during drain |

Two further [provider options](../ominicat-providers/README.md#ordered-provider-queues) are off in this example. Both accept `0` (disabled) or `1`–`300000` ms.

| Optional limit | Starts or resets | What cannot extend it |
| --- | --- | --- |
| `providerQueueTimeoutMillis` | Per frame dispatched to an enabled provider queue, until that worker starts the frame | More frames, heartbeat traffic or an earlier response making progress |
| `contentIdleTimeoutMillis` on `openai-chat` | Response headers, then after each nonempty text delta returns from the sink, until the next delta or `[DONE]` | SSE comments, partial lines, role changes or empty deltas |
| `contentIdleTimeoutMillis` on chunked `openai-speech` | Response headers, then after each full PCM packet reaches the sink, until the next packet or EOF | Incomplete packets or updates at other stages |

In this chain a user `interrupt` clears in-progress audio, prompt history and pending speech text. Send the replacement on the same connection. An unhandled provider timeout fails the session and requests a `1011` close. Reconnect for a new turn. No request or partially delivered output is replayed automatically.

### Interactive voice

Choose [the interactive example](../config/voice-streaming.yaml) for a client that can schedule several positioned PCM frames per reply, such as Studio. Build the server, set `OPENAI_API_KEY` in its environment for an account with access to the configured models, and start it with the following command. Live turns can incur provider charges.

```sh
java -jar ominicat-server/target/ominicat-server.jar --config config/voice-streaming.yaml
```

Send microphone PCM and then `turn_end` for each utterance. Recognition still uploads one completed utterance. The next upload and chat can progress while the previous synthesis is active. Speech stays in order, with one synthesis per nonempty reply. Each full audio frame has 480 mono samples at 24 kHz. A final frame may be shorter. The first packet still depends on the provider sending bytes before EOF. Clients that need a whole reply in one message can keep `config/voice.yaml`.

The above session, write and HTTP budgets still apply. The three providers each use a separate ordered worker per active session. Recognition and chat each allow 64 waiting frames. Speech allows 320 so the next text burst and turn boundaries can wait behind an unfinished reply. The session also limits pending work and live asynchronous operations separately to 512 each. Each wait is capped at 30000 ms. Chat also requires text progress within 10000 ms. Speech allows 12000 ms for the next complete packet or end of stream. This increases peak worker and queue use. Pace microphone frames and allow for boundaries and unrelated frames when sizing queues. If a queue fills or a timeout fails this pipeline, reconnect and avoid replaying a partially delivered turn. Use `interrupt` on a live session to discard pending work immediately. Only the next reset after completion starts another reset timer.

Use the [PCM timing](performance-audit.md#http-delivery-and-speech-packet-duration) to choose `pcmChunkMillis`. A 10 ms packet needs 480 bytes at 24 kHz mono. A 20 ms packet needs 960 bytes. If the HTTP peer waits 40 ms before sending either amount, both settings must wait for that first write. Smaller packets increase the number of WebSocket messages.

## Authentication and browser origins

```yaml
tokenEnv: OMINICAT_TOKEN
```

Set `OMINICAT_TOKEN` in the runtime's environment. If the configured variable is missing or blank, startup fails. `/ws`, `/metrics`, `/api/runtime` and `/api/activity` then require `Authorization: Bearer <token>`. `/`, `/console.css`, `/console.js` and `/health` remain public. The [Studio guide](studio.md) describes its separate overview/debugger views and metadata allowlist.

An unauthenticated listener bound to loopback also validates `Host` before routing: `localhost`, canonical `127/8` IPv4 literals and bracketed `::1` are allowed. A `Host` outside this allowlist is rejected even if its `Origin` matches; no DNS lookup is performed. This server-side check complements browser local-network restrictions. Configure `tokenEnv` for a reverse proxy or external hostname; wildcard/public listeners still require explicit deployment authentication and quotas.

Native browser WebSockets cannot set an arbitrary authorization header. The bundled playground offers subprotocols `ominicat` and `bearer.<base64url-encoded UTF-8 token>`. The server selects `ominicat` and checks the bearer value. Tokens are not stored by the playground or put in URLs. A reverse proxy must preserve the subprotocol header and avoid logging credential-bearing headers.

Browser `Origin` must match the request `Host`; unrelated browser sites cannot connect to an unauthenticated loopback runtime. Non-browser clients may omit `Origin` and use the bearer header. No cross-origin exception list is included. Serve the playground and WebSocket endpoint on the same origin, or provide an application-specific authenticated transport.

## Deployment and embedding

The standalone transport is HTTP/WebSocket. Place it behind an HTTPS/WSS reverse proxy when exposing it beyond localhost, preserve WebSocket upgrade headers and the external `Host`, and configure proxy timeouts for the expected session duration. The runtime does not provide TLS termination, user accounts, tenant routing, persistence or cluster coordination.

```java
import io.ominicat.core.spi.PluginRegistry;
import io.ominicat.server.OminiCatServer;
import io.ominicat.server.RuntimeConfig;
import java.nio.file.Path;

var config = RuntimeConfig.load(Path.of("config/demo.yaml"));
var plugins = new PluginRegistry();
try (var server = new OminiCatServer(config, plugins).start()) {
    server.awaitTermination();
}
```

Register in-process factories before startup, or place plugin JARs on the application classpath with their `ServiceLoader` descriptor. The packaged server merges bundled service descriptors. An external plugin can be launched with a classpath, for example `java -cp 'ominicat-server.jar:plugins/*' io.ominicat.server.OminiCat --config runtime.yaml` on Unix-like systems. Use the platform's classpath separator on Windows.

A server instance is single-use. `close()` stops admission, closes sockets, cancels pipeline workers and releases Netty event loops. Processor cancellation is cooperative; custom implementations must honor interruption and release resources. Kernel sessions expose `completion()` for callers that need to await all stage cleanup.
