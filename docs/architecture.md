<!-- ominicat-language-nav -->
[简体中文](zh-CN/architecture.md) · **English**
<!-- /ominicat-language-nav -->

# Runtime architecture

OminiCat is a Java 17+ microkernel for multimodal conversations. The kernel provides scheduling and lifecycle mechanisms; plugins provide media processing, model calls and application policy. A new provider does not require a kernel change.

[![OminiCat module boundaries and assembly](assets/previews/architecture-overview.png)](assets/architecture-overview.svg)

The diagram separates dependencies and assembly from frame flow. The kernel can be used directly from Java. Server YAML and factory discovery add a configurable container experience; providers and conversation state depend on the core contract rather than becoming kernel policy. Factories are discovered at startup and configured processors are created for each WebSocket session.

| Module | Responsibility | Production dependencies |
|---|---|---|
| `ominicat-core` | Frames, envelopes, processor SPI, lifecycle, bounded queues, composition | JDK only |
| `ominicat-conversation` | Final transcript windows, policy evaluation, prompt composition, step flows | Core |
| `ominicat-providers` | PCM utilities, transcript gate, compatible HTTP model adapters | Core, Jackson |
| `ominicat-server` | Netty WebSocket/HTTP, YAML assembly, authentication, metrics, playground | Core, plugins, Netty, Jackson |
| `ominicat-benchmarks` | JMH, allocation and bounded load measurement | Core, Conversation, JMH |

## Two execution paths

[![Direct calls, session ownership and async re-entry](assets/previews/execution-path.png)](assets/execution-path.svg)

| Entry | Execution and ownership | Cost boundary |
| --- | --- | --- |
| `Pipeline.process(frame, sink)` | Synchronous processor calls on the caller thread. The caller serializes stateful processors and owns cleanup. A session-claimed pipeline or one containing `AsyncProcessor` rejects direct use. | A prebound `DirectStage` plan supplies successors; each processor call creates a fresh scoped `DirectInvocation`. No session FIFO or inter-stage codec is introduced. |
| `openSession(...).trySubmit(frame)` | A bounded FIFO feeds one owner worker. `SessionQueue` holds external frames directly. Accepted callbacks add a private `Resume` with the frame and next stage to the same FIFO. | Synchronous calls use `SessionInvocation` to hold their continuation and enforce thread ownership. Queue locking, generation checks and worker handoffs remain part of execution. Accepted enqueue order governs continuation order. |

[![Prebound direct-stage topology and fresh invocation state](assets/previews/direct-state-final-structure.png)](../reports/performance-audit/direct-state-2026-11-02/structure.svg)

At source level, construction of a non-async pipeline with N stages creates N private immutable `DirectStage` nodes and one N-reference array. This describes the topology, not an exact physical heap-object count. Each node holds final `processor` and `next` references; the plan stores no per-call frame, owner thread or output. Direct calls reuse this topology while keeping invocation state separate. A pipeline containing `AsyncProcessor` skips the plan; a non-async pipeline used only through sessions still pays its assembly cost. The direct plan is independent of [session routing](performance-audit.md#session-routing-and-invocation-scope).

The [paired structural report](../reports/performance-audit/direct-state-2026-11-02/README.md) records this tradeoff. In its four-stage construction fixture, using prebuilt processor stubs, pipeline build allocation increased by approximately **136 B/op**; building a pipeline and making its first direct call together increased by approximately **32 B/op**. These are new-pipeline measurements in warmed JVMs, not JVM cold-start latency or retained-heap accounting. The extra assembly work must be considered alongside the measured steady-state direct-dispatch gains. The different fixtures do not yield an exact break-even call count, and direct-path gains do not establish a speedup for default session execution.

Netty NIO event loops handle connection setup, frame decoding and transport timers. After upgrade the server uses `PipelineSession.openOnWorker` to create the configured processors, dispatch frames, encode output and run cleanup on the same session worker. `PipelineAssembly` owns partial construction and closes completed stages in reverse order on failure. A successful handoff gives the session exclusive ownership. Direct Java callers may still pass an already constructed pipeline to `openSession`.

Source: [Pipeline](../ominicat-core/src/main/java/io/ominicat/core/Pipeline.java), [SynchronousSink](../ominicat-core/src/main/java/io/ominicat/core/SynchronousSink.java), [PipelineSession](../ominicat-core/src/main/java/io/ominicat/core/PipelineSession.java), [server callbacks and output](../ominicat-server/src/main/java/io/ominicat/server/WebSocketEndpoint.java).

## Contracts

`Frame` is open. Extensions can introduce events without editing a central subtype list. Built-in media frames snapshot input bytes and return independent read-only buffers. Audio is interleaved signed PCM16 little endian; `streamId` identifies a track and `startSample` identifies its per-channel sample position (`-1` means unavailable).

`Transcript` separates speaker identity from application role. A source supplies a stable `segmentId`, nonnegative revision, time range, final flag and confidence (`-1` means unavailable). Explicit IDs are required when an ASR source revises a segment's time range. The six-argument convenience constructor derives an ID from speaker/time range for simple immutable segments.

`transcript-gate` makes partial replacement and final commit explicit: revisions replace earlier partials; identical committed finals are suppressed; contradictory committed facts fail. Deduplication is bounded to retained IDs. The conversation window evaluates committed finals and exposes eviction counts; it never labels a retained window as a complete session.

`FrameEnvelope` is a first-class frame. `EnvelopeProcessor.wrap` preserves session, turn and correlation IDs while deriving new IDs and causation links for emitted frames, including asynchronous emissions. Inject IDs and a monotonic clock for replay. Raw frames remain available for simple local pipelines and low-overhead kernels. Nanosecond fields share one local monotonic clock domain; remote capture clocks must be normalized by the driver before comparison. These caller-owned IDs are correlation data, not authentication identities.

`Failure` and scoped `Cancel` are typed application events. A current-generation processor exception fails its session. The generic transport passes scoped cancellation events to application logic; the explicit `interrupt` command interrupts the current session generation. An application that owns request IDs must implement request-specific cancellation rather than treating a request as an entire session.

## Scheduling and ownership

The same Java 17 bytecode runs on Java 17, 21 and 25. `WorkerThreads` uses named daemon platform threads on Java 17 and discovers virtual-thread factories through the public JDK API on Java 21+. Worker capability discovery occurs during initialization, outside frame dispatch. Branch executors have explicit concurrency and queue bounds on both backends. See [Java compatibility](java-compatibility.md).

`WorkerThreads.TaskExecutor` has a bounded FIFO queue. A timeout from `Future.get` leaves the task active. Explicit cancellation of a queued `submit` future or a timed `invokeAll` marks it for removal. Before rejecting work on a full queue, a submitter can reclaim cancelled direct submissions in one scan. Capacities through 128 use a bounded scan on pressure. Larger queues share a cancellation flag to skip scans when every entry is live. A running task still occupies its worker until it exits. A wrapper enqueued by `ExecutorCompletionService` must run to publish its inner completion.

Each session exclusively owns a fresh pipeline and its processor instances. Synchronous processor invocations, reset hooks and cleanup run serially on one session worker. A processor may emit zero, one or many frames synchronously. It must not retain a synchronous `FrameSink` for later use.

`PipelineAssembly` checks identities before decoration. The server compares references against the acquired prefix of at most 64 stages. This avoids calling plugin equality code or retaining a global registry of live processors. The same check protects preflight and worker initialization even though the latter adds session-specific wrappers.

`AsyncProcessor` is the separate callback contract. Its emitter queues continuations at the next stage, with the originating cancellation generation. Callback threads never enter downstream processors directly. Continuations share the bounded session queue; live asynchronous invocations have their own count limit. A successful `tryEmit` means queue acceptance, not downstream execution or delivery. Producers must handle rejection and eventually call `complete()` or `fail()`.

## Locking and callback boundaries

[![Lock responsibilities, callback handoff and HTTP body ownership](assets/previews/locking-boundaries.png)](assets/locking-boundaries.svg)

One session worker serializes processor state. A `ReentrantLock` coordinates intake, callbacks, queue operations and lifecycle changes. The worker checks a volatile generation at each synchronous stage and output boundary without reacquiring the lock. Interrupt, failure and cancellation publish a new generation under the lock. Draining keeps the current generation valid. Termination follows the last dispatch. Async admission still checks generation and capacity under the same lock as the enqueue.

The single worker records its wait under the session lock. Initially it parks directly with `LockSupport`. A signal before parking leaves a permit. When a timed producer first has to wait for space, the FIFO is full and any direct wait has already been signalled. From then on the worker waits on its own `Condition` so that it can rejoin the lock queue behind producers without first waking under contention. After every wakeup the worker reacquires the lock and checks the state again, with resets ahead of frames. It normally selects the next item under the same lock used to account for the previous one. If the queue is empty under backpressure, the worker may release the lock and call `Thread.yield()` once before parking. After reacquisition it checks interruption, termination and queued work again. Correctness does not depend on the scheduler honoring that hint. Stage calls run outside the lock. Producers wait on a separate capacity condition. Each dequeue signals one waiting producer. A producer that wakes too late or is interrupted during reacquisition passes on an unused slot. Intake closure and generation changes wake every waiter. FIFO order starts at admission. The session makes no fairness guarantee among callers competing for space.

`submit(frame, timeout)` uses a single monotonic budget for lock contention and capacity waits. A zero duration makes one immediate attempt. The caller can return later than its budget because of scheduling and condition-lock reacquisition, but an expired wait cannot admit a frame. Both `submit` and `trySubmit` reject submissions that cross a session interruption while waiting. Those frames count as rejected. Only previously accepted work can count as cancelled. Caller thread interruption during timed waiting throws without admission or rejection accounting.

| Guard | Protected responsibility | Boundary while held |
| --- | --- | --- |
| Session `ReentrantLock` and `Condition` | Intake state, generation updates, FIFO, live handles, cancellation queue and metrics | Lock timeouts update the atomic rejection count directly. Processor calls, cancellation actions, reset hooks and reverse cleanup run outside this lock. |
| Envelope and optional observation wrapper monitors | Callback terminal state, metadata and delegated handle references | An emission can enter the core session lock while a wrapper monitor remains held. Provider cancellation actions run after the wrapper releases its own monitor. |
| Explicit parallel branch locks | Each branch's process, reset and close ownership | Branch code runs while its own lock is held. This differs from the session lock, which is released before processor calls. |
| HTTP body `stateLock` | Subscription and demand, byte buffers and terminal state | The condition releases the lock during waits. `Subscription.request(1)` and `Subscription.cancel()` run outside the lock. |
| Server `outputLock` | WebSocket interrupt, output generation check, writability, byte reservation and write submission | The server holds this monitor while it invalidates a generation or submits output. The worker compares its active dispatch generation with the published generation. Write completion releases the reservation. |
| `PluginRegistry` private map monitor | Insertion, listing and a second lookup on misses | Installed types are permanent. A successful lookup uses the concurrent map directly. No plugin callback runs under this monitor. |
| Legacy factory lock | Serializes `type` and `create` across legacy factories within one registry | Reentrant on the same thread. An explicit `ConcurrentProcessorFactory` bypasses this lock. The independent `describe` callback never takes it. |
| Optional `ActivityJournal` monitor | Ring insertion, session numbering, cursor facts, event references and one encoded page | `json` copies at most 128 immutable event references while locked. Encoding runs outside the monitor. The result can be reused only while the cursor and journal revision match. |

For an enveloped, observed asynchronous emission, the wrapper nesting is envelope monitor → observation monitor → session lock. The core releases its lock before the observation wrapper appends a journal event, although wrapper monitors can still be held. This is the implemented nesting, not a promise that arbitrary plugin calls are lock-free or always outside every lock. Studio observation is opt-in; its sequence numbers record journal insertion order, not a global causal order.

The direct path's fresh `DirectInvocation` holds only `owner`, `nextStage` and `output` references. It accepts emissions only on its invocation thread. When the processor returns or throws, `finally` calls `retire()` and clears all three references. `owner == null` marks retirement; `nextStage == null` with a live owner is a valid terminal invocation that forwards to the output. Handles are never pooled or reactivated. Stateless direct calls can overlap without sharing an invocation owner, output or mutable cursor; callers still serialize stateful processors.

A session binds its processor array, terminal sink, generation check and optional async callback in one `SessionDispatch`. A single generation covers all queued work. While holding the session lock, each turn interrupt, cancellation or failure advances the fence and clears the queue in one operation. The worker copies the current generation into its private `Dispatch` when it selects a frame. This value stays fixed across later interrupts. The worker clears the frame reference in `finally` before accounting or parking. This binding holds the owning worker. Each synchronous call gets a fresh `SessionInvocation` with the next index and one reference to that binding. The call clears this reference in `finally`. A plugin can retain the expired sink. The sink releases its references when the stage exits and rejects any subsequent call. Composition wrappers using `SynchronousSink` clear both the owner thread and downstream delegate in `finally`. An asynchronous core handle instead keeps a weak reference to its owning session. The session holds live handles strongly and removes that membership when each operation terminates; completed handles drop their cancellation reference. Envelope wrappers also detach their emitter, metadata, ID supplier and clock at termination. A plugin or SDK that independently captures media or application objects still owns those references.

## Lifecycle, cancellation and release

[![Session states, generation fencing and resource release](assets/previews/session-lifecycle.png)](assets/session-lifecycle.svg)

| Operation | State and accepted work | Completion boundary |
| --- | --- | --- |
| Ordinary `Frame.Control(END)` | An application payload with no hidden kernel state change. The server separately calls `finish()` after accepting an END command. | The marker can pass downstream before an earlier asynchronous invocation emits its final continuation. It is not a drain barrier. |
| `finish()` | `OPEN` → `DRAINING`. External intake closes; live emitters may still enqueue continuations within capacity. | The worker waits for both an empty FIFO and no live handles, then performs cleanup. A callback that never terminates can prevent this drain; plugins need finite deadlines. |
| `interrupt()` | Only effective in `OPEN`: advance generation, clear queued work, invalidate handles and interrupt processing. During construction only the reset is queued. Intake stays open. | The worker runs cancellation actions, then stage-order `onInterrupt()` resets, before resuming work. A cancellation failure or current-generation reset failure enters `FAILED` and cleanup. Reset stops at the first throwing hook. Repeated requests can coalesce into one reset; there is no per-request hook count guarantee. |
| `close()` | `OPEN` or `DRAINING` → `CANCELLED`: close intake, clear queued work, invalidate handles and interrupt the worker. | Returns without waiting for cooperative cleanup. The completion future reports cancellation and any retained cleanup errors. |
| Current-generation processor exception or active `AsyncEmitter.fail()` | The session enters `FAILED`, advances generation and cancels pending/active work. | Cancellation actions and reverse-order stage cleanup run before exceptional completion; cleanup errors remain attached. |

The worker removes cancellation actions from the queue under the session lock and invokes them after unlocking. During finalization it drains remaining cancellation actions, closes processors in reverse order, publishes logical `TERMINATED` and completes the future. `completion()` is this cleanup barrier. The future is completed on the worker, so synchronous completion callbacks may run there before the thread returns; it is not a physical `Thread.join()` guarantee.

Under the session lock, live async handles form a doubly linked list. The list and its single weak owner reference are allocated on the first registration. Retirement clears both neighbour links and the action in constant time, then publishes a volatile terminal outcome. Late callbacks can observe this outcome without taking the lock. Active callbacks still recheck membership under the lock. Cancellation visits the remaining handles in registration order, detaches the actions and runs them on the worker outside the lock.

Only the session worker may read or close the cancellation registration scope on each handle. Checking the thread first keeps that flag worker-local. Publishing the action to a live handle or deferring it after cancellation still takes the session lock.

`complete()` retires one asynchronous invocation; it does not acknowledge consumption of its already queued outputs. Normal completion clears the registered cancellation action without invoking it, so the plugin must release normal-path provider resources itself. Cancellation registration is allowed once, on the session worker, during `processAsync`. When invalidation precedes registration, the worker still runs the action exactly once if that handle was live at invalidation. A provider that already called `complete()` successfully keeps ownership of normal cleanup. A handle that completed normally remains normally completed even if its session is later interrupted; its queued outputs can still be discarded by that later interruption.

Generation checks reject stale continuation admission and gate downstream entry. The WebSocket sink encodes processor output before taking `outputLock`. Under that lock, `PipelineSession.isCurrentOutput()` checks the worker's active dispatch generation before reserving bytes or submitting the write. The interrupt handler takes the same lock, invalidates the generation and queues the acknowledgment on the Netty event loop behind writes already submitted by the worker. The close frame also queues behind writes and acknowledgments already submitted. Codec and processor code run outside the session lock.

An accepted `END` keeps its drain behavior. In that state an interrupt acknowledgment confirms receipt. Open-session acknowledgment confirms logical invalidation, while worker reset, provider cleanup and client playout have their own completion boundaries. See the [WebSocket protocol](protocol.md#controls-cancellation-and-failure-events).

An optional `initializationTimeoutSeconds` deadline belongs to WebSocket session assembly. The event loop schedules cancellation before starting the worker. The worker checks elapsed time between factories and before publishing the completed pipeline. If a factory ignores cancellation, admission stays reserved until the worker releases its partial or complete chain. The timer stops at successful assembly, independently of drain and socket idle limits.

`PipelineSession.interruptWithResetObserver(Runnable)` accepts one optional observer of successful reset. The kernel drops a pending observer on supersession or termination. Selection happens under the session lock, execution on the worker outside it, before replacement dispatch. The WebSocket adapter orders each new token and acknowledgment under the output lock. An older observer already selected cannot disarm a newer token. With `resetTimeoutSeconds` enabled the tokens share one monotonic deadline until a reset succeeds. Both the event loop timer and the worker enforce it. The transport owns timeout policy and close ordering.

The WebSocket handler may arm a single `drainTimeoutSeconds` deadline after accepting `END`. This is connection policy. The timer belongs to the channel event loop. Processor completion and timeout compete for one terminal close. A deadline initiates cancellation, while admission waits for both channel inactivity and processing cleanup. The kernel keeps its ordinary `finish()` behavior.

When either worker deadline for reset or drain is configured, `PipelineAssembly` wraps each configured stage in `DeadlineStage` outside envelope handling and activity recording. The wrapper preserves the distinction between `Processor` and `AsyncProcessor`. It asks `WebSocketEndpoint` to check the drain before a new call and both deadlines before a reset hook. This prevents an expired invocation from starting the next stage while the channel thread is busy. For asynchronous stages a cancellation check through `AsyncEmitter.isCancelled()` rechecks the drain. In particular, a queued provider polls it when taking a request, even if the session worker and event loop are both busy. The query releases the session lock before checking the clock. On expiry the callback can enter `outputLock` and initiate cancellation. Cancellation actions run separately on the session worker. A weak reference keeps a cached callback from retaining the connection. Already running requests require cooperative cancellation. Cleanup always delegates to the underlying stage. The kernel owns execution order and cancellation, while the server selects the clocks and the close reason.

The worker checks the same monotonic drain deadline before reserving processor output and when cleanup completes. This keeps a busy event loop from admitting expired results. The timer still requests cancellation if no worker progress is possible.

Transport lifetime is separate. A raw TCP connection slot returns on channel close. An admitted WebSocket session slot returns once, only after both socket inactivity and worker cleanup have been reported. Closing a socket alone does not free that session capacity. A Netty write future returning payload-byte reservations also does not prove that the peer consumed the message.

`OminiCatServer` owns the listening socket, HTTP routes, bearer check and upgrade policy. After admission it hands the handshake, the session slot and optional activity recorder to `WebSocketEndpoint`. The endpoint shares the validated configuration, processor assembly, frame codec and aggregate counters across sessions. Each channel owns its own worker, deadlines and output ordering lock. Session callbacks have no enclosing reference to the HTTP server or its resolved token.

`ServerCapacity` holds the live connection, worker and write reservations separately from cumulative metrics. A failed upgrade can release its session on disconnect without waiting for a worker that never started. The per-session monitor only updates ownership and counts. Timers, processor callbacks and network writes stay outside it. A late write completion returns bytes to its own session even after another session has taken the slot.

`WebSocketWrites` hands reserved replies to the channel loop in FIFO order. Its monitor protects the current append point and the 256-frame, 16 KiB limits. A task handles at most 32 frames. Once the task detaches, it calls Netty outside the monitor. Interrupt acknowledgements seal the handoff, so a newer turn cannot slip into an earlier task.

`WriteDeadline` runs on the channel loop. Each flush can leave up to eight grouped promises waiting on one alarm. It checks the timer on every completion and the promises when the alarm fires. A completion clears only its own reference, and the last one cancels the alarm. Each delivery still owns its own success, failure and release of bytes. See [slow reader checks](performance-audit.md#one-alarm-per-pending-flush).

### HTTP adapters and response ownership

By default the built-in `openai-chat`, `openai-transcribe` and `openai-speech` factories create synchronous `Processor` instances. The session worker performs the HTTP request and reads the response. JDK Flow callbacks deliver one demanded `List<ByteBuffer>` batch to [PublisherInputStream](../ominicat-providers/src/main/java/io/ominicat/providers/PublisherInputStream.java). Terminal state is independent so earlier bytes precede EOF or failure. Callbacks do not use `AsyncEmitter` or execute downstream stages. The batch and terminal state share one lock without per-batch queue entries or a dedicated reader thread. The raw response-byte budget applies separately.

With `providerQueueCapacity` enabled, an [ordered adapter](../ominicat-providers/README.md#ordered-provider-queues) moves one configured HTTP processor and its mutable state to a dedicated worker. It registers cancellation before enqueue. Its `AsyncEmitter` resumes at the next stage through the session FIFO. Each worker is joined before reset or close. Giving recognition and chat their own queues leaves the session worker available for earlier speech callbacks. This changes the number of workers and live handles without changing session admission or introducing another kernel scheduling mode.

`ChatFactory` decides what counts as progress for `contentIdleTimeoutMillis`. Only successful delivery of a nonempty content delta starts the next wait. `BodyDeadline` applies the earlier of the renewable deadline and the fixed response deadline. Both transport waits and buffered event checks share that clock. The HTTP reader has no knowledge of SSE syntax.

The independent whole-body deadline starts after headers. Reads and buffered SSE events enforce it using elapsed time, independently of the scheduled transport close. Optional `bodyIdleTimeoutMillis` gives each nonzero read one monotonic budget. Empty batches consume that budget and byte progress never extends the whole-body deadline. The condition waits for the remaining time without scheduling a task per chunk. Idle expiry raises `HttpTimeoutException`. Interrupted reads restore the interrupt flag and raise `InterruptedIOException`. Both close the stream, clear buffers and subscription references, wake the reader and cancel any active subscription outside the lock. Late data is ignored. Each adapter closes its `Response` and cancels the deadline task even if parsing or downstream code throws. The shared HTTP pool and daemon scheduler remain process-scoped.

Chat can already have emitted text when a later provider error occurs; it emits no successful `TURN_END` without `[DONE]`. By default speech validates the complete PCM response before delivery. With `pcmChunkMillis` enabled it can deliver full chunks during the same HTTP request. Each chunk is an immutable snapshot and a later failure cannot retract it. Transcription and speech consume their buffered input before the request, so a failure does not automatically requeue it or retry the remote operation. Transcription interruption drops pending PCM while preserving its accepted sample timeline. None of these local cleanup steps rolls back a remote request already received by a provider.

### Source and executable evidence

| Contract | Implementation | Local executable evidence |
| --- | --- | --- |
| Bounded callback → FIFO → worker continuation; END versus drain | [PipelineSession](../ominicat-core/src/main/java/io/ominicat/core/PipelineSession.java), [AsyncEmitter](../ominicat-core/src/main/java/io/ominicat/core/AsyncEmitter.java) | [AsyncSessionTest](../ominicat-core/src/test/java/io/ominicat/core/AsyncSessionTest.java), [AsyncRaceStressTest](../ominicat-core/src/test/java/io/ominicat/core/AsyncRaceStressTest.java) |
| Direct/session invocation lifetime and callback reference release | [Pipeline](../ominicat-core/src/main/java/io/ominicat/core/Pipeline.java), [SynchronousSink](../ominicat-core/src/main/java/io/ominicat/core/SynchronousSink.java), [EnvelopeProcessor](../ominicat-core/src/main/java/io/ominicat/core/EnvelopeProcessor.java) | [DirectInvocationLifecycleTest](../ominicat-core/src/test/java/io/ominicat/core/DirectInvocationLifecycleTest.java), [SinkLifetimeTest](../ominicat-core/src/test/java/io/ominicat/core/SinkLifetimeTest.java), [RetiredCallbackRetentionTest](../ominicat-core/src/test/java/io/ominicat/core/RetiredCallbackRetentionTest.java), [SessionSinkRetentionTest](../ominicat-core/src/test/java/io/ominicat/core/SessionSinkRetentionTest.java) |
| Parallel branch process/reset/close serialization | [ParallelProcessor](../ominicat-core/src/main/java/io/ominicat/core/ParallelProcessor.java) | [CompositeLifetimeTest](../ominicat-core/src/test/java/io/ominicat/core/CompositeLifetimeTest.java) |
| HTTP demand, terminal ordering, cancellation and deadlines | [CompatibleClient](../ominicat-providers/src/main/java/io/ominicat/providers/CompatibleClient.java) | [PublisherInputStreamTest](../ominicat-providers/src/test/java/io/ominicat/providers/PublisherInputStreamTest.java), [ProviderFaultMatrixTest](../ominicat-providers/src/test/java/io/ominicat/providers/ProviderFaultMatrixTest.java) |
| Held-open provider body: disconnect release and same-socket interruption recovery | [ChatFactory](../ominicat-providers/src/main/java/io/ominicat/providers/ChatFactory.java), [session lifecycle](../ominicat-server/src/main/java/io/ominicat/server/WebSocketEndpoint.java) | [HttpBodyCancellationTest](../ominicat-server/src/test/java/io/ominicat/server/HttpBodyCancellationTest.java), [SpeechFactoryTest](../ominicat-providers/src/test/java/io/ominicat/providers/SpeechFactoryTest.java) |
| Declaration versus factory creation; optional activity ordering and bounds | [PluginRegistry](../ominicat-core/src/main/java/io/ominicat/core/spi/PluginRegistry.java), [ActivityJournal](../ominicat-server/src/main/java/io/ominicat/server/ActivityJournal.java) | [PluginCapabilityTest](../ominicat-core/src/test/java/io/ominicat/core/spi/PluginCapabilityTest.java), [ActivityJournalTest](../ominicat-server/src/test/java/io/ominicat/server/ActivityJournalTest.java), [ActivitySessionTest](../ominicat-server/src/test/java/io/ominicat/server/ActivitySessionTest.java) |

These fixtures exercise local scheduling, protocol and cleanup behavior. They do not establish remote service availability, model quality, a universal memory bound or production shutdown latency.

## Independent resource limits

[![Queue, async, branch and transport boundaries](assets/previews/bounded-runtime.png)](assets/bounded-runtime.svg)

| Boundary | Implemented limit | Unit and important scope |
| --- | --- | --- |
| Pending session work | `queue.size() <= C`, using `ReentrantLock` and `ArrayDeque` | Queue entries, including accepted asynchronous continuations; the currently executing frame is not a pending queue entry. |
| Live asynchronous invocations | `asyncHandles.size() <= C` | A separate count limit with the same configured `SessionOptions.queueCapacity`; it is not a shared queue-plus-in-flight budget. |
| Explicit parallel branches | `P` workers, a `P`-slot executor task queue and at most `B` buffered output frame references per branch | Branch scheduling/wait uses a shared deadline. Joined delivery can run longer; counts do not bound payload bytes or total RSS. |
| Network output | Pending encoded payload bytes at most `4 * maxFrameBytes`, plus channel writability checks | Reservation is released on write-future completion. This does not bound every Netty task or native allocation, and completion is not client consumption. |
| Server admission | Configured connection/session capacity | TCP slots return on channel close. WebSocket session slots additionally wait for worker cleanup, so slow cleanup retains session capacity. |

These limits apply to different ownership boundaries. A queue or handle count does not bound all payload bytes, native allocations or memory retained by a third-party plugin.

Source: [session intake, handles and generation checks](../ominicat-core/src/main/java/io/ominicat/core/PipelineSession.java), [parallel composition](../ominicat-core/src/main/java/io/ominicat/core/ParallelProcessor.java), [bounded worker executors](../ominicat-core/src/main/java/io/ominicat/core/WorkerThreads.java), [session output](../ominicat-server/src/main/java/io/ominicat/server/WebSocketEndpoint.java), [listener admission](../ominicat-server/src/main/java/io/ominicat/server/OminiCatServer.java), [reservations](../ominicat-server/src/main/java/io/ominicat/server/ServerCapacity.java).

## Composition and failure

`ParallelProcessor` owns named, distinct branch instances, bounds each branch's buffered frames, applies one deadline and emits joined results in declaration order only after every branch succeeds. A failure, timeout or parent interruption cancels siblings. It is an explicit fork/join node, not an arbitrary YAML DAG scheduler.

Each parallel task owns one completion signal. Cancellation removes unstarted tasks from the bounded executor queue. Shutdown cancels discarded tasks so parents waiting on those completions can exit immediately. Branch lock acquisition, scheduling and completion waits share one monotonic budget. A successfully joined batch uses private, exact-length arrays and remains in declaration order. The deadline excludes downstream delivery. Running processor code still has to cooperate with interruption.

A direct caller or fallback may reuse a parallel processor after an unsuccessful join. A missed deadline, branch exception (including an adapter timeout), interruption or output overflow leaves a reset pending. An unsuccessful explicit reset also requires recovery. Before any branch reads the next frame, all branches must finish `onInterrupt()` under their own locks, including siblings that already returned successfully. This recovery pass uses the existing worker pool and shares the next fork deadline with processing. A failed or expired reset blocks replacement processing and leaves recovery pending. An explicit successful reset also satisfies the pending recovery. Closing discards pending work. A timeout in a downstream sink after a successful join belongs to that sink.

`FallbackProcessor` uses a secondary only if the primary fails before any output. It never replays a partially delivered stream or falls back on interruption. Adapter deadlines remain explicit. `AsyncOutlet` separates slow delivery from the session worker using a bounded queue; saturation, sink failures and drain completion are observable. It does not supply durable retries or exactly-once delivery.

An adapter may wrap `InterruptedException` after a blocking wait has cleared the interrupt flag. The fallback decision checks the current flag and follows the direct cause chain for `InterruptedException` or `ClosedByInterruptException`. A cycle terminates the search. Suppressed cleanup errors are outside that chain. A timeout such as `SocketTimeoutException` alone can still trigger failover before any output.

The server bounds sessions, frame bytes, ingress capacity and pending outbound bytes. Overload is explicit rather than a silent loss of control frames. Client code must react to errors/closure and stop sending. Global quotas and multi-node admission control belong in an edge service or application plugin.

## State and integration boundaries

Conversation and step-flow snapshots are validated runtime state. Applications choose a durable store, commit point, access controls and reconnection identity. Restore does not replay completed external effects. The runtime does not claim crash recovery, durable message delivery, a media echo canceller, WebRTC transport, distributed orchestration, or live provider-specific ASR implementations.

Stateful plugins can be composed in-process. External model services, message queues and stores can scale separately. Keep credentials in environment variables or a deployment secret manager; include only environment variable names in YAML. The process loads plugins from its classpath at startup; runtime bundle hot-unload is not provided.

## Performance evidence and diagram source

The [Linux performance guide](performance.md) connects these implementation mechanisms to explicit workload and diagnostic scopes. The [Ubuntu and CentOS framework comparisons](../reports/comparison/README.md) measure their declared complete paths. The separate [paired direct-state experiment](../reports/performance-audit/direct-state-2026-11-02/README.md) tests one controlled representation change within OminiCat; it does not explain a percentage of the earlier cross-framework difference.

The six architecture and deployment diagrams have editable SVG originals with accessible titles/descriptions and no external assets. Documentation embeds pre-rendered PNGs so readers do not need Mermaid or SVG support; click a diagram to open its vector original. Regenerate these SVGs with `python3 scripts/render_architecture.py`; the separate source-bound direct-state figure uses [its experiment renderer](../comparison/render_direct_state.py). Update the Chinese entry figures with `python3 scripts/localize_readme.py`, then refresh the 2× PNG previews with `python3 scripts/render_doc_previews.py` (requires librsvg and a Chinese font for localized previews). Shared figures are reused across the READMEs and this guide; Chinese variants follow the same source geometry and translation catalog. CI checks translation freshness, source/preview hashes and image links. [Diagram source](../scripts/render_architecture.py) · [Preview exporter](../scripts/render_doc_previews.py) · [Translation maintenance](i18n/README.md).
