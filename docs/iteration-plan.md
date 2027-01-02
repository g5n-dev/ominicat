<!-- ominicat-language-nav -->
[简体中文](zh-CN/iteration-plan.md) · **English**
<!-- /ominicat-language-nav -->

# Iteration plan

This is a living queue for small, evidence-led improvements to OminiCat's high-performance Java 17+ multimodal microkernel. Completed work links to its pull request and validation. A new failure can take priority over the queue. Reassess assumptions at the start of each increment rather than treating proposals as confirmed defects. Use the [practical interaction coverage](scenario-coverage.md) to assess the user journey and technical mechanisms together before selecting the next optional capability.

## Execution loop

1. Read repository instructions, current source, open pull requests and recent CI results. Resume matching unfinished work and avoid modifying another task's files.
2. Select one ready item; state its trigger, bounded scope and acceptance criteria before implementation. If every item needs missing external information, record the exact dependency and stop without speculative changes.
3. Implement and verify the increment. Use local synthetic protocol fixtures by default. Preserve diagnostic evidence and failure output; incomplete measurements must fail rather than produce a successful report.
4. Update this queue with evidence and the next useful action, then open or update a focused pull request containing the implementation and plan changes. Let all five required checks pass at its current head, resolve conversations and merge through protected `main`. Do not weaken the gates to complete a run.
5. Confirm the merged result and carry remaining work into the next increment. For experimental optimization, a measured negative result is a valid outcome; retain the conclusion without shipping a worse runtime.

Performance collection is now on demand: all five benchmark/profile workflows use manual dispatch only. There is no daily iteration or weekly profile schedule, and documentation commits do not launch fresh performance matrices. Standard PR CI retains all five protected-main checks; concurrency cancels obsolete runs, and merging does not duplicate the full build on a main push. Reuse source-bound archives until a relevant source/workload change needs new measurements. Optional diagnostic artifacts remain available for 30 days; required verification artifacts are retained for 7 days and each standard job has a 15-minute timeout; CI runner variation must not update headline claims automatically. See [performance methodology](performance.md).

## One-time source review — 2026-11-01

This pass inspected kernel lifecycle and plugin creation, conversation policies and snapshots, HTTP/audio providers, server observation and codecs, browser event consumption, current checks and open maintenance pull requests. The selected repair is a reproduced Unicode integrity failure in evidence excerpts: a valid supplementary character crossing either UTF-16 crop boundary became an isolated surrogate and failed strict UTF-8 encoding. Keep the original 180-unit content window and at most two ellipses; move only split-pair boundaries inward. Preserve rule outcomes, attribution, original transcripts and wire shape.

| Finding | Status and next acceptance |
| --- | --- |
| Evidence excerpt boundaries | Selected repair. Fixed leading/trailing examples, complete-pair and ASCII compatibility, an independent code-point-window oracle, strict UTF-8 and evaluation-to-JSON checks must pass with the normal Java 17/21/25 gates. This is a correctness repair, with no speedup claim. |
| Activity journal encoding under its append monitor | Performance candidate. Freeze cursor metadata and at most 128 immutable event references under the lock before encoding outside it; first establish concurrent append/page evidence and snapshot-overwrite regressions. |
| Phrase rules scan after collecting eight evidence items | Performance candidate. Measure early/late/missing matches and mixed or absent target speakers with exact-result oracles before removing scans or temporary speaker lists. |
| Media/request copies, codec representations and unchanged browser-page rerenders | Independent candidates. Require payload/byte-limit and cancellation fixtures or browser state/focus/scroll checks, plus measurements for each workload. |
| Factory creation lock and kernel invocation allocation | Deferred experiments. Preserve old-factory serialization and lifecycle fences; first clarify the concurrency contract and collect the relevant async/envelope/media baselines. |
| Open dependency and generated-image updates | Separate maintenance. Revalidate against current main; preserve archived report bytes and generated-image source bindings. A version upgrade alone is not evidence of a current vulnerability. |

Only the excerpt repair is selected in this pass. Other candidates remain unimplemented; the live-provider trial still requires the explicit service configuration listed below. Before the repair, four of six initial unit tests and both positive wire tests failed. Java 17 coverage/SBOM verification then passed 350 tests with no failures, errors or skips, plus 512 runtime stress seeds; the final suite includes 12 new regression tests and 512 synthetic Unicode examples. See [PR #34](https://github.com/g5n-dev/ominicat/pull/34); all protected-main checks remain required at its current head.

## WebSocket interruption ordering

On `553ceb1`, a worker could pass the generation guard and enter JSON encoding before interruption, then submit the old output after acknowledgment. The loopback regression reproduced both a stale frame and a stale oversized output closing the socket with `1013` in observed and unobserved sessions. A separate event-loop fixture holds a previously submitted worker write and confirms acknowledgment follows it. The fix checks the active dispatch generation under the connection output monitor before budget rejection or write submission. The acknowledgment queues behind earlier writes on the Netty event loop. Previously queued acknowledgments also precede the close frame in normal drain and peer-close tests. Accepted `END` continues draining.

Java 17 coverage/SBOM verification passed 434 tests and 512 stress seeds, including the worker scope and continuation fixtures. A same-host loopback smoke alternated baseline and candidate JARs in four fresh JVMs and validated 514,848 echo responses and resource drain. The candidate echo rate was lower and one fork had a higher p99. See the exact per-fork observations in the pull request. These local observations cover echo transport and guide regression checking. Linux archive results retain their original scope. See the [protocol](protocol.md#controls-cancellation-and-failure-events) and [WebSocket regressions](../ominicat-server/src/test/java/io/ominicat/server/OminiCatServerTest.java).

For full-duplex voice, validate a bounded provider continuation adapter while another input remains admissible, then use a chunked PCM fixture to measure first audio, cancellation and resource release. A single ordered FIFO remains appropriate for this repair. Changes to scheduling priority need a workload that exhibits starvation and an ordering policy that preserves drain and capacity.

## Session sink reference release

The reference-release regression on `a187dac` reproduced retained processor and session references in both a synchronous session and a mixed session. The mixed fixture saves the synchronous sinks before the async stage and after continuation, joins the worker after logical completion, and holds the expired sinks strongly while checking weak reachability of the session, chain, stage state, output state, input and owner thread. A separate field check catches retained references independently of GC. The four regression cases fail on the baseline and pass when `finally` detaches the invocation graph. Java 17 coverage/SBOM verification passes 438 tests and 512 stress seeds. [Regression fixture](../ominicat-core/src/test/java/io/ominicat/core/SessionSinkRetentionTest.java)

The local Java 17 check reused the same probe JAR with the two core JARs in 32 fresh JVMs. In that check, raw four-stage session allocation went from 448 to 528 B/op, raw continuation allocation went from 664 to 704 B/op, and envelope continuation allocation went from 1448 to 1488 B/op. The envelope session stayed at 1320 B/op. The patch prioritizes releasing the terminated graph and records the measured per-operation cost. A later allocation optimization must keep both reference-release oracles. This local result is scoped to synthetic single-outstanding work. The Linux archive predates the fix.

## Session admission deadlines and contention

On `fbfa5b0`, lock contention could block zero and timed submissions, a waiting frame could cross a session interruption, and caller interruption after a signal could still result in admission. The [admission regressions](../ominicat-core/src/test/java/io/ominicat/core/SessionAdmissionTest.java) cover all three cases, slot handoff after expiry, and generation checks under drain, close and async failure. Now `submit` has one monotonic budget for lock and capacity waits. Each free slot signals one producer. Lifecycle changes still wake all waiters.

Java 17 coverage and SBOM verification passed 454 tests and 512 stress seeds. In [72 paired JVM forks](performance-audit.md#session-admission-under-contention), 384 writers sharing 1 slot averaged 109.61× with a range of 96.24–124.18×. Single-writer cases averaged 1.12–1.35×. Track the higher multi-writer P50 and allocation costs at greater capacity. The Java 25 build exposed a probe dependency on a counter available in specific Java 17 updates. The probe now checks the counter at runtime. The kernel matches the measured revision. The HTTP adapter owns the independent read-idle and whole-body policies described below.

## HTTP body idle deadlines and reset

Chat, transcription and speech share optional `bodyIdleTimeoutMillis`, disabled by default at `0`. Timing starts on an unmet read. Each positive byte read renews the next read's budget. Empty batches never renew it and chunks require no new timer task. The existing `timeoutSeconds` limits still apply separately to the request and whole body. WebSocket inbound idle time follows incoming connection activity only. See the [configuration](configuration.md) and [regressions](../ominicat-providers/src/test/java/io/ominicat/providers/ResponseIdleTimeoutTest.java).

Java 17 coverage and SBOM verification passed 468 tests and 512 stress seeds. Loopback checks cover byte progress, stall, hard expiry, recovery after idle expiry, same-socket reuse after interruption, heartbeat renewal and admission release after silence. A separate sustained run checked 6000 CR-delimited SSE events in order before EOF. The [paired deployment probes](performance-audit.md#http-body-reads-and-idle-expiry) observed about 56 B less allocation per synthetic single-buffer handoff. Measure asynchronous handoff and SSE decoding separately in future work. External provider latency remains unmeasured.

## Transcript reset and partial revisions

The gate keeps one FIFO and a secondary index of unfinished IDs. The index covers up to 32 IDs at default capacity and up to 100 at the largest capacity. Overflow falls back to a scan for a mixed window. A wholly unfinished overflow window clears directly. Commit, eviction and interruption release the corresponding IDs. No kernel or wire changes.

Java 17 coverage/SBOM verification passed 472 tests and 512 stress seeds. A separate ordered-list model checks 80000 steps and boundary tests cover 31, 32, 33, 99, 100 and 101 unfinished IDs, overflow, reuse and consecutive resets. The [paired probes](performance-audit.md#transcript-reset-and-partial-revisions) isolate the gate from transport. At 10000 slots, one unfinished segment improved 957.02× across blocks. At the default 256 slots it improved 15.79×. Dense and commit results need a quieter host before interpreting small differences.

## Parallel cancellation and ordered join

Before this change, a slow first branch and two subsequent waits produced a queue rejection on the third call. A queued caller also stayed asleep when shutdown discarded its task. Both failures reproduced in the [recovery tests](../ominicat-core/src/test/java/io/ominicat/core/ParallelRecoveryTest.java). Timeout now removes an unstarted task, and close wakes its parent. One budget bounds submission, branch lock acquisition and waiting for results. Cleanup still serializes with branch execution.

Java 17 coverage and SBOM verification passed 476 tests with 512 stress seeds. Java 21 passed 28 targeted tests. The [paired measurements](performance-audit.md#parallel-cancellation-and-ordered-join) check order and allocation across six workloads. All six allocated less, including 2027 → 1297 B/op at four branches with one frame each. Timing varied substantially.

## WebSocket drain deadline

After accepted `end`, an unfinished asynchronous callback could hold a session indefinitely while pings renewed the idle deadline. An optional `drainTimeoutSeconds` now requests cancellation once and closes with `1011`. Default `0` preserves existing behavior. Rejected commands start no deadline. Later messages cannot renew it. Both existing Java constructors remain available. Record patterns that enumerate components must account for the additional field.

Java 17 coverage and SBOM verification passed 481 tests with 512 stress seeds. Java 21 passed 32 focused tests. Real socket cases cover a stalled emitter, repeated controls and pings, a rejected command and retry, disabled timeout, failure counts and admission held during noncooperative cleanup. The [loopback control](performance-audit.md#websocket-drain-deadline) covers 4608 successful measured drains. A timeout starts cancellation. A processor that ignores interruption can still delay cleanup and slot release.

## Conversation rules and interval metrics

The [paired evaluation matrix](performance-audit.md#conversation-rules-and-interval-metrics) addresses the phrase-scan candidate in the November review. Early matches averaged 524.54× [289.38–688.39]. The mixed-rule boundary averaged 1.30× at 256 turns and 1.47× at 10000 turns. Repeated full-window work on moving conversations remains a candidate for a separate bounded index.

Java 17 coverage and SBOM verification passed 487 tests with 512 stress seeds. Java 21 passed 43 focused tests. Full-scan and interval oracles cover cross-session rule sharing, supplementary text, regex metacharacters, overlapping and out-of-order intervals, long boundaries, eviction, rejected restores, snapshot invalidation and user-rule failures.

## Rolling conversation evaluation

The [rolling evaluation and WebSocket probes](performance-audit.md#rolling-conversation-evaluation) compare both the preceding scan optimization and the initial server before either evaluation change. The moving three-rule workload at 10000 turns gave 622.64× [351.92–896.10] relative to the preceding optimization. Loopback against the original server gave 1.48× and 2.68× at 256 turns with one and eight prohibited phrases. At 10000 turns and 64 prohibited phrases, mean round trip changed from 189.79 to 1.06 ms. The mean block ratio was 192.05× [116.57–261.25]. Revisit the second boundary, which took 372.89 ms during index construction against 250.31 ms previously. These results cover steady evaluation after seeding and warmup. They exclude external providers and cannot predict model latency.

Java 17 coverage and SBOM passed 492 tests and 512 stress seeds. Java 21 passed 48 targeted tests. Differential tests cover ten capacities from 1 to 10000, repeated wraps, multiple pending additions, interval overlap and recovery, zero durations, large timestamps, failed restores and mixed user rules.

## Cancellation registration after normal completion

A completed async handle could receive a cancellation action when an interrupt, close or sibling failure advanced the session generation before `onCancel` registration returned. The observed path could then log both completion and cancellation. The handle now uses its own cancellation state under the existing lock. The session still fences stale emissions and cancels handles that were live at invalidation.

On the preceding runtime, three [ordering tests](../ominicat-core/src/test/java/io/ominicat/core/AsyncRegistrationRaceTest.java) and the [activity regression](../ominicat-server/src/test/java/io/ominicat/server/ActivitySessionTest.java) failed. Both event orders now pass for all three transitions, including exact cleanup order. Java 17 coverage and SBOM passed 499 tests and 512 stress seeds. Java 21 passed 50 focused tests. This is a lifecycle correction with no performance claim.

## Cancelled executor submissions

The [bounded executor retry](performance-audit.md#cancelled-executor-submissions) originally rejected a replacement after explicit cancellation of timed-out queued work. Three deterministic regressions now pass. A timeout while waiting on a future alone leaves work live. Cancelling one, 64 and 1024 queued tasks gave block means of 1.72×, 1.62× and 1.29×. Short queues kept the existing single-task allocation, with a 0.42 µs rise in mean time. Large queues still pay for a flag reference per future.

Java 17 coverage and SBOM passed 509 tests and 512 stress seeds. Java 21 passed 47 targeted tests. Controls cover queue capacities 1, 64, 128, 129, 1024 and 65536, external completion wrappers, both cancellation modes, timed batches, FIFO order, queue limits, interruption and shutdown.

## Literal search and index construction

[Literal search](performance-audit.md#literal-search-and-index-construction) targets first-use costs observed in the preceding WebSocket comparison. Across two reports at 10000 turns, the English, Chinese and mixed fixtures measured 2.34×, 7.27× and 1.06×. In the 10000-turn WebSocket comparison with 64 prohibited phrases the first exchange measured 239.77 → 101.36 ms and the second 233.43 → 87.72 ms, together 2.50× [2.27–2.63]. The 256-turn one-phrase pair measured 0.98× [0.94–0.99]. These are independent comparisons against the rolling evaluator.

Java 17 coverage and SBOM passed 512 tests and 512 stress seeds. Java 21 passed 51 focused tests. Independent comparisons with the JDK literal matcher cover 50000 seeded texts, Unicode case equivalents, malformed surrogate inputs and first-match offsets. An exhaustive mapping test checks the unified ideograph range on each supported JDK.

## Studio observer deadlines and recovery

Nine regressions failed against the previous page. An aborted JSON read could retain ownership, apply late data or block refresh. A missing first snapshot could permanently suppress activity after a token change. [Studio](studio.md#read-only-runtime-api) now gives each endpoint one owned deadline, aborts stale reads and schedules retries independently. Task history is retired on authorization loss, including previously hidden details. Endpoints, media and WebSocket session lifetimes are unchanged.

All 21 tests in `node --test scripts/test_console.cjs` passed using synthetic DOM, clock, HTTP and page lifecycle events. Checks include a delayed timer, deferred response JSON, cursor continuity, malformed pagination, transient errors, authorization recovery, visibility and BFCache. Java 17 coverage and SBOM passed 512 tests and 512 stress seeds. Separately measure how empty activity pages and frame metrics affect task cards in a real browser.

## Studio task board updates

[Studio task board updates](performance-audit.md#studio-task-board-updates) separate metrics, replay, projection, details and geometry. The board retains unchanged stage cards, updates only the ends of the selected timeline and reads card geometry before inserting SVG links. Removing global motion selectors preserves both pause controls. After closing a task, focus returns to its attached card.

Across 36 isolated Chrome processes the 4-stage and 24-stage metadata ratios were 285.55× and 1655.22×. Appending one input measured 38.24× and 122.16×. These are synchronous browser costs with synthetic inputs. Network and paint remain unmeasured. All 25 Node tests passed. Java 17 coverage and SBOM passed 512 tests and 512 stress seeds.

## Studio connection and media setup deadlines

Nine new tests reproduced pending controls, late handshakes or delayed media on the preceding page. The WebSocket handshake has a 15 s deadline and checks the clock again at open. [Microphone and image setup](studio.md#operate-a-session) now retire their own handlers after 30 s. One pending capture owns permission, worklet and resume. The 15 s recording limit starts only after setup. A replacement in the same session has distinct ownership. Timeout, interrupt and navigation release resources even when a native promise is still pending. Browser permission prompts cannot be dismissed by the page.

All 35 tests in `node --test scripts/test_console.cjs` passed with synthetic permissions, tracks, worklets, file bytes and clocks. Java 17 coverage and SBOM passed 512 tests and 512 stress seeds. Real permission UI and device-specific audio behavior remain outside this deterministic suite.

## Compiled prompt templates

[Compiled prompt templates](performance-audit.md#compiled-prompt-templates) preserve literal substitutions, UTF-16 limits and committed segment IDs on failed rendering. Across 108 JMH forks, trimming to 256 characters at 10000 turns measured 80.63× and reduced allocation by 98.9%. Rendering all retained turns measured 4.90× at the same size.

Java 17 coverage and SBOM passed 515 tests and 512 stress seeds. Java 21 passed 36 focused tests. Tests include wraparound, malformed placeholders, reset and a nominal 4 Gi-character expansion rejected before materialization.

## Activity journal pages

[Activity journal pages](performance-audit.md#activity-journal-pages) separate bounded snapshots from encoding. A paused encoder allows the entire ring to be overwritten without corrupting its original page or publishing stale cached data. The final layout also reuses frame descriptions. Across 72 final JMH forks, changing pages measured 1.47× and concurrent batches 1.33×. Isolated append took 37.63 → 35.81 ns/op with 128 → 104 B/op. An unchanged page reuses the last encoded string. These are internal journal timings.

Java 17 coverage and SBOM passed 519 tests and 512 stress seeds. Java 21 passed 21 focused tests, including two readers with four writers, wraparound, lost counts and cursor resets.

## Bounded SSE line parsing

[SSE line parsing](performance-audit.md#bounded-sse-line-parsing) scans contiguous input and retains split CRLF, BOM and strict UTF-8 behavior. Across 84 JMH forks, one delta measured 1.64×, 128 Unicode CR deltas 2.48× and seven-byte fragments 2.19×. Both revisions also delivered all 6000 Unicode deltas before each following write in the held-open HTTP test.

Java 17 coverage and SBOM passed 523 tests and 512 stress seeds. Java 21 passed 39 focused tests. Edge fixtures cover split code points, delimiter offsets, exactly 65536 UTF-16 units and one over the limit for both lines and events.

## Multi-track recovery after a failed boundary

Six failing cases in `TranscriptionRecoveryTest` reproduced stale audio, retained byte charges and unintended uploads both during direct reuse and after successful failover in a session. When an upload or its downstream consumer fails, the transcriber now clears unsent tracks before propagating the original failure. It keeps accepted timelines, attempted sequence numbers and already delivered transcripts. A failed session still terminates. This change introduces no automatic retry.

Java 17 coverage and SBOM passed 529 tests and 512 stress seeds. Java 21 passed 34 focused tests. Local HTTP fixtures hold a timed-out response open during the next turn, compare exact WAV payloads and timestamps, inject a second-track 503 at each of `TURN_END`, `SPEECH_STOPPED` and `END`, and fail a downstream sink. No external service was called.

## Sample-accurate silence and detector reset

Seven failures in `VadSilenceResetTest` reproduced late stop events at 11025, 24000, 44100 and 48000 Hz, retained state after a direct interrupt and a duplicated stop after downstream failure. The detector now counts per-channel silent samples until the rate changes and clears state before delivering an end-of-input stop. Activity, control interrupts and session resets discard the elapsed silence. Changing the sample rate carries fractional milliseconds using compensated summation. A separate test caught drift in the first revision when the rate alternated every packet.

Java 17 coverage and SBOM passed 537 tests and 512 stress seeds. Java 21 passed 25 focused tests with mono, stereo and four-channel input, exact and one-sample-short boundaries, rate changes and output failure. RMS calculation and the configured defaults remain unchanged in this increment.

## Whole-frame PCM energy decisions

[Whole-frame PCM energy decisions](performance-audit.md#whole-frame-pcm-energy-decisions) separate the energy scan from silence timing, transitions and reset. In 120 JMH forks, 20 ms active and quiet frames measured 39.19× and 1.73×. A 1000 ms active frame measured 411.16× and a near-threshold frame of the same size 2.25×. Frame duration, capture and model latency remain separate costs.

Java 17 coverage and SBOM passed 539 tests and 512 stress seeds. Java 21 passed 20 focused tests. The oracle covers 3500 seeded input slices, adjacent thresholds, quiet frames, leading and trailing impulses, signed extrema, unchanged views and rounding at and beyond 8388608 samples.

## First response expiry in Studio

When metadata polling paused or repeatedly failed, a silent WebSocket could leave pending response counts on screen indefinitely. A manual disconnect also left an old count visible. [Studio](studio.md) now expires each of up to 64 measurements after 60 seconds using one timer, clears outstanding measurements on interruption or disconnect and checks the deadline on message delivery. Late frames remain visible. Expiry sends no server command.

Six new cases failed against the previous browser script. All 41 Node tests passed using the shipped script with controlled clocks, sockets and fetches. They cover the exact cutoff, FIFO eviction, stale callbacks, manual disconnect, interruption, reconnect and pagehide. Java 17 coverage and SBOM passed 539 tests and 512 stress seeds.

## Buffered provider responses

[Buffered response reads](performance-audit.md#buffered-provider-responses) now fill the result array directly, with one bounded capacity hint and independent EOF and budget checks. Across 96 JMH forks, a fixed 48000-byte response measured 3.49× with 179328 → 48128 B/op. The 1 MiB response without a length hint measured 1.46×.

Java 17 coverage and SBOM passed 543 tests with 512 stress seeds. Java 21 passed 65 focused tests. Local HTTP checks cover exact and one-byte-over limits, chunked and fixed responses. Two isolated streams reproduced consumption of all 100 bytes after prior interruption and successful delivery on interruption at EOF. Direct tests also vary length hints, binary content and growth. No external providers were contacted.

## Session construction and transport timers

[Session construction and transport timers](performance-audit.md#session-construction-and-transport-timers) moves processor creation off the Netty loop. Early input uses the session FIFO. Turn interruption fences old input, then resets before replacement work. Closing interrupts initialization and retains admission through cleanup. A noncooperative factory can still hold its slot and delay other factories through registry serialization.

Four reproduced failures now pass. Java 17 coverage and SBOM passed 556 tests and 512 stress seeds. Java 21 passed 113 focused tests. Across 48 independent JVMs the delay fixture measured 6.96× through the first pong and 0.99× through complete cleanup. The delay still applies to actual processing.

## Plugin creation under contention

[Plugin creation under contention](performance-audit.md#plugin-creation-under-contention) moves all callbacks outside the private map monitor. Blanket parallel construction would change the behavior of old plugin binaries. With a blocked legacy factory, a second disconnected session used to hold admission while waiting for the registry monitor. The server now waits interruptibly. A two-socket regression verifies independent release and no later creation for the cancelled waiter. Only [concurrent factories](plugins.md#factory-concurrency) opt in. Across 72 JMH forks for the final variant, eight workers creating 32-phrase evaluators measured 3.90×. The corresponding legacy and echo cases measured 2.16× and 4.61×.

Java 17 coverage and SBOM passed 565 tests and 512 stress seeds. Java 21 passed 60 focused tests. Tests cover legacy binary discovery, concurrent creation, reentry, duplicate names, independent options, metadata and exception cleanup.

## Cancellation during repeated turn interrupts

[Cancellation during repeated turn interrupts](performance-audit.md#cancellation-during-repeated-turn-interrupts) protects a running cancellation action from later turn interrupts while still invalidating queued input. A release failure cannot be retried in a newer turn. It stops the session or remains attached to the winning terminal close. Reset hooks run only for a current generation. Four regression cases now pass, including an interrupted release followed by replacement work. Across 48 JMH forks the 1-handle and 64-handle controls measured 1.00× and 1.00×.

Java 17 coverage and SBOM passed 569 tests and 512 stress seeds. Java 21 passed 80 focused tests.

## Response deadlines during delayed cancellation

[Response deadlines during delayed cancellation](performance-audit.md#response-deadlines-during-delayed-cancellation) enforces the hard body limit independently of the scheduled close. All four previously failing loopback cases now pass. No timeout setting or retry policy changed. Across 72 JMH forks, normal loopback exchanges with 128 chat deltas or 48000 speech bytes measured 0.97× and 1.00×.

Java 17 coverage and SBOM passed 573 tests and 512 stress seeds. Java 21 passed 72 focused tests.

## Explicit prompt interruption

A Java pipeline that sent an `INTERRUPT` frame directly could retain stale prompt history, reject a replacement segment as conflicting or suppress a retried final. Reset now precedes control forwarding, even through an envelope or when downstream rejects the control. Closing releases retained prompt content. The evaluator and step flow still keep committed progress. This does not change scheduling or make direct calls concurrent.

Java 17 coverage and SBOM passed 578 tests and 512 stress seeds. Java 21 passed 73 focused tests. [Prompt reset checks](../ominicat-conversation/src/test/java/io/ominicat/conversation/PromptResetTest.java) exercise all speakers, repeated controls, causation, duplicate IDs, downstream failure, evaluator state and closure.

## Asynchronous handle ownership

[Asynchronous handle ownership](performance-audit.md#asynchronous-handle-ownership) replaces per-handle weak references and set entries with one weak owner per session and an ordered list of live handles. Random removal, capacity refill, release order, peer isolation, retired calls during contention and retained references are checked alongside the existing races. Across 96 JMH forks, 512 random completions measured 1.79× with 98435 → 65814 B/op. Resetting 64 operations measured 1.46× with 13506 → 8356 B/op. A single reset took 4.6% longer on average. Recheck this case when changing session dispatch.

Java 17 coverage and SBOM passed 581 tests and 512 stress seeds. Java 21 passed 78 focused tests.

## Interruptions across adapter boundaries

[Fallback tests](../ominicat-core/src/test/java/io/ominicat/core/FallbackInterruptionTest.java) reproduced an extra backup call after interruption even when the session correctly discarded its output. Wrapping the interrupted wait had cleared the thread flag and hidden the signal from `FallbackProcessor`. The original exception now propagates without a second call. The worker resets and accepts replacement input. Checks cover nested causes, interruptible channels, cause cycles, suppressed cleanup errors and ordinary timeouts before first output. The framework cannot infer interruption when an adapter strips both the flag and cause.

Java 17 coverage and SBOM passed 584 tests with 512 stress seeds. Java 21 passed 76 focused tests.

## Reading chat deltas without a JSON tree

[Reading chat deltas without a JSON tree](performance-audit.md#reading-chat-deltas-without-a-json-tree) uses a reusable event buffer and validates full JSON before publishing a delta. Checks cover 5000 generated comparisons with the tree reader, malformed ignored fields, duplicate names, truncation, buffer reuse and a late timer. Across 156 JMH forks, Unicode parsing measured 1.37× with 264985 → 127648 B/op. Including both deadline and parser changes, 128-delta HTTP measured 1.15× with 328134 → 191642 B/op against the original baseline. The short speech control measured 0.98× [0.91–1.08], then 1.00× [0.97–1.05] when repeated alone in another 12 forks.

Java 17 coverage and SBOM passed 587 tests and 512 stress seeds. Java 21 passed 71 focused tests.

## Sustained load acceptance

The [soak analyzer](../validation/summarize.py) marked four 4-client, 2-second warmup runs as passing a 64-client, 10-second warmup profile after matching only the duration requirement. Replay now rejects all four on population and warmup, and accepts them at their actual settings. The [driver](../validation/Soak.java) counts each validated exchange once across all final totals. The checks cover per-client progress, separate persistent and churn histograms, observed resource counters, unique zero gauges and leak warnings. The analysis consumes the server log locally.

A [Java 17 run](../validation/README.md#sustained-mixed-media-probe) used server `cb01924`, SHA-256 `9cfac5c4e4b3135304593c3501ea6d7a9cd13cf906ff7f8d26cfc5b509118989`, Apple M2 Pro, macOS 26.3 arm64 and Homebrew Java 17.0.21.1. A separate 4-client smoke preceded 10 s of warmup and 120.040 measured seconds with 64 persistent and 4 churn clients, 256 MiB heap, 128 MiB direct-memory limit and paranoid Netty leak detection. 139306 frames and 4399 new connections, at least 2103 frames per persistent client, zero failures and zero logged leak warnings. P99 bucket upper bounds were 4375 µs persistent and 2659 µs churn. All four drain gauges reached zero. Post-GC deltas in bytes were -6206864 heap and 0 Netty direct. Descriptor and platform thread deltas were -65 and -64. One paced run checks correctness and release under load. It gives no saturation estimate.

## Voice example deadlines

[Voice example deadlines](configuration.md#voice-example-deadlines) are enabled only in the sample. [Six recovery checks](../ominicat-server/src/test/java/io/ominicat/server/VoiceRecoveryTest.java) hold each of three local HTTP stages open and verify both same-socket interruption and reconnection after idle expiry. All three cases release the sole admission slot before the held provider finishes. Deployment settings and runtime defaults are unchanged. The [full 10 s example](scenario-coverage.md) on Java 17 closed after 10012 ms at transcription, 10016 ms at chat and 10013 ms at speech, measured from turn submission and including preceding stages. These are single local observations.

Java 17 coverage and SBOM passed 593 tests and 512 stress seeds. Java 21 passed 50 focused tests. Real-provider timeout distributions still require configured endpoints, models and credentials.

## Bounded Studio playback startup

A suspended audio context could retain scheduled replies indefinitely. [Studio](studio.md#operate-a-session) now owns one pending resume, a 30 s monotonic deadline and the same 32 chunk and 15 s caps across waiting and scheduled audio. Late promises cannot start discarded audio or stop a replacement. Suspension after the last chunk starts recovery. Local barge-in detection needs scheduled sources and a running audio context.

Six cases failed against the preceding page. Two additional checks caught missing recovery after a mid-reply suspension. All 49 tests in `node --test scripts/test_console.cjs` passed including delayed timers and rejection. Headless Chrome 159.0.8154.113 loaded the page with a synthetic socket and controlled resume. Two stereo chunks shared one resume and started at 0 and 10 ms with exact sample values in Web Audio offline buffers. Interrupt closed the context. Device permissions, speaker output and real provider timing remain unmeasured. Java 17 coverage and SBOM passed 593 tests with 512 stress seeds. Java 21 passed 69 selected tests.

## Transcription buffering and upload

[Transcription buffering and upload](performance-audit.md#transcription-buffering-and-upload) use immutable frame views and assemble the WAV in the final request. Interrupt drops pending storage while preserving accepted sample cursors and sequence numbers. The 72-fork trial exposed a two-byte allocation increase. Across the final 96 JMH forks the two-byte workload measured 449709 → 37683 B/op. Appending 500 prebuilt frames of 640 bytes each and interrupting measured 5.88× [5.80–5.93], and the corresponding local HTTP upload measured 1.62× [1.56–1.67].

Java 17 coverage and SBOM passed 597 tests and 512 stress seeds. Java 21 passed 34 focused tests. Oracles include 200 seeded fragmentation patterns, mutated sources, reset between utterances and a 16 MiB HTTP request payload. No external model was called.

## Outbound media encoding

[Outbound media encoding](performance-audit.md#outbound-media-encoding) rejects payloads whose base64 or text alone is too large. The complete JSON byte limit and the final generation check still apply. Across 108 JMH forks, an accepted 64 KiB image measured 1.52× with 1132 → 157 KiB/op. Rejecting that image at a 1024-byte limit measured 24331.92× before the network write.

Java 17 coverage and SBOM passed 601 tests and 512 stress seeds. Java 21 passed 86 focused tests. Actual TCP checks cover exact and exceeded limits, audio, images, envelopes, close codes and release. Independent alphabet, padding and byte checks include supplementary and isolated surrogates.

## Reusing a parallel processor after timeout

[Parallel deadline recovery](performance-audit.md#reusing-a-parallel-processor-after-timeout) protects a reused fork. The original code discarded buffered outputs but could carry processor state into the next turn. A completed sibling and a late writer both reproduced stale text. Recovery runs on next use and has to finish for every branch before processing starts. Explicit resets satisfy the request. 6 controls failed before the fix. Java 17 coverage and SBOM passed 610 tests and 512 stress seeds. Java 21 passed 82 focused tests. The 72-fork trial found a large-join slowdown. Across 108 final JVMs, four single-emission branches measured 1.04× [1.01–1.09]. Two branches emitting 4096 frames each measured 1.27× [1.23–1.30] with 133925 → 66485 B/op.

## Session initialization deadline

The [session initialization deadline](performance-audit.md#session-initialization-deadline) covers post-upgrade factory work, even during heartbeats or an early drain. Success disarms it. The voice example sets 10 s and the default is disabled. Java constructors remain available. The public configuration record gains a component. A non-cooperating factory keeps admission until cleanup.

Java 17 coverage and SBOM passed 616 tests with 512 stress seeds. Java 21 passed 97 focused tests. Studio draft tests cover older servers. Across 48 JVMs, complete sessions with one and sixteen stages measured 0.96× and 0.98× with the new timer enabled.

## Drain completion on a busy event loop

Two socket regressions reproduced late output and a false graceful close with a delayed event-loop timer. The [worker checks](performance-audit.md#drain-completion-on-a-busy-event-loop) use the same monotonic deadline at submission and settlement. A third test preserves timely output with delayed transport. Java 17 passed 619 tests including coverage and SBOM with 512 stress seeds. Java 21 passed 100 focused tests. Complete one-stage and sixteen-stage calls measured 1.00× and 1.01× across a 48-JVM matrix. The sixteen-stage P99 changed from 1406.36 → 1785.01 µs on the first run and 1679.80 → 1676.24 µs on an independent repeat.

## Exact UTF-8 output buffers

[Exact UTF-8 output buffers](performance-audit.md#exact-utf-8-output-buffers) reuse the byte count for admission and encoding. Tests vary all 65536 UTF-16 code units adjacent to surrogate halves, check Netty reference bytes, exact capacity, one-byte rejection and release. Java 17 coverage and SBOM passed 620 tests and 512 stress seeds. Java 21 passed 87 focused tests. Across 96 JMH forks, mixed Unicode measured 1.33× [1.28–1.39]. Long ASCII text measured 1.17× [1.17–1.17], allocating 577 → 321 KiB/op.

## Bundled result encoding

[Bundled result encoding](performance-audit.md#bundled-result-encoding) selects two exact record types at the codec boundary. Plugin names never select the optimization. Across 72 JMH forks the 66-rule report measured 2.91× with 86 → 27 KiB/op. The independent plugin control measured 0.99× [0.97–1.00].

Java 17 coverage and SBOM passed 622 tests and 512 stress seeds. Java 21 passed 68 focused tests. Byte comparisons cover Unicode, malformed surrogate pairs, escaping, nullable scores, extreme times, envelopes, same-named third-party results, exact limits and one-byte overflow.

## Closing an idle WebSocket

Three [idle-close regressions](performance-audit.md#closing-an-idle-websocket) showed TCP EOF before `1009`. The read timer reports once and protocol handlers own shutdown. Tests cover heartbeat renewal, outbound-only traffic, delayed initialization, failure counts, reconnect and release. Java 17 passed 625 tests, coverage, SBOM and 512 stress seeds. Java 21 passed 103 focused tests. Normal traffic used two sets of 48 JVMs plus two longer comparisons of sixteen stages in 24 more JVMs. The two full-session P99 measurements were 567.36 → 567.33 µs and 571.78 → 594.69 µs. Results for the earlier event-based alternative are archived separately. In the shorter sixteen-stage checks P99 was 1377.86 → 1920.50 µs and 1786.03 → 1690.87 µs.

## Session routing and invocation scope

[Session routing and invocation scope](performance-audit.md#session-routing-and-invocation-scope) keeps routing state in the session and removes per-dispatch callback captures. Each invocation still enforces thread ownership, retirement and generation validity. The worker moves from a direct permit to a condition on the first producer wait for capacity. Accounting and selecting the next frame use a single lock acquisition. Across 108 JMH forks the four-stage raw session measured 1.02× [1.00–1.04] with 528 → 352 B/op (33.33% less allocation). External asynchronous callbacks measured 1.01× raw and 1.03× with envelopes. Twelve additional JVMs measured session setup and release. A separate worker allocation control (12 JVMs) covers zero, one and 16 inputs per session. With 36 further JVMs and longer warmup, the 16-stage case measured 0.98× [0.98–0.98]. The 72-JVM [queue comparison](performance-audit.md#queued-work-and-waiting-producers) measured 1.22× for 16 producers with 64 slots, and 1.04× with 384 producers sharing one slot. The largest increase in the mean P99 was 2.5% at 16 writers and capacity 1. The [longer comparison](performance-audit.md#longer-queues-under-contention) repeated the two highest writer counts in 48 JVMs. With 384 writers, P99 went from 6.11 to 10.25 ms with an eager wake. The selected handoff measured 6.03 → 6.89 ms.

The cumulative [reset comparison](performance-audit.md#rechecking-single-operation-reset) against `d930174` measured 0.91× for one operation and 1.58× for 64. A single reset still took longer in the mean.

Java 17 coverage and SBOM passed 634 tests with 512 stress seeds. Java 21 passed 86 focused tests. Checks include retained invalid handles, asynchronous reentry, interrupt during dispatch, close, stale output and weak references. Java 17 also passed `-Xint` checks for reset priority, spurious wakes, final callback release, sink retirement and idle frame collection.

## Worker waits across runtimes

[Worker waits across runtimes](performance-audit.md#worker-waits-across-runtimes) checks the runtime version, worker types and artifacts on both sides. With 16 producers and 64 slots, Java 17 measured 1.19× [1.18–1.22] and Java 21 measured 1.12× [1.10–1.15]. With one slot, Java 21 throughput fell to 0.94× [0.91–0.97]. Recheck that case when changing queue storage. The longer Java 17 run did not reproduce the earlier P99 increase with 384 writers.

Java 17 coverage and SBOM passed 634 tests and 512 stress seeds. Java 21 passed 61 targeted tests. Replays check matching runtime flags, artifacts and all 192 forks.

## Pipeline construction

[Pipeline construction](performance-audit.md#pipeline-construction) removes repeated stream creation and the extra scan for asynchronous stages. Public entry points, independent builder snapshots and per-invocation sink retirement stay intact. Across 132 JMH forks, four-stage construction measured 2.22× [2.21–2.22] with 944 → 288 B/op. A steady four-stage direct call measured 1.00× [1.00–1.01].

In [36 more JVMs](performance-audit.md#direct-calls-after-construction) the steady one-stage control with longer warmup measured 4.90 → 5.84 ns. The change in direction between blocks makes the timing inconclusive.

Java 17 coverage and SBOM passed 636 tests and 512 stress seeds. Java 21 passed 82 focused tests. Tests cover identity without equality or hashing, builder reuse across asynchronous boundaries, worker cleanup and stale sinks.

## One generation per session queue

[Queue generation and selection](performance-audit.md#one-generation-per-session-queue) move the generation stamp to worker selection and remove the pending record for ordinary submissions. In 72 fixed-work forks, one and sixteen timed producers with capacity 64 measured 0.96× [0.92–0.98] and 0.99× [0.90–1.04]. With 384 writers and capacity one the ratio was 0.99× [0.99–1.00]. The 84-JVM low-load control measured 1.00× [0.99–1.02] for a four-stage session at 312 → 296 B/op.

The [Java 21 recheck](performance-audit.md#virtual-thread-queue-and-routing-costs) used another 144 JVMs. With 16 writers and one slot the queue alone measured 1.01× [0.99–1.02]. Compared directly with `186a586`, both changes measured 0.95× [0.93–0.96], with P99 344.47 → 375.95 µs.

Java 17 coverage and SBOM passed 638 tests and 512 stress seeds. Java 21 passed 88 focused tests. The queue and parked-worker tests also passed under the Java 17 interpreter.

## Recovery after a failed join

[Recovery after a failed join](performance-audit.md#recovery-after-a-failed-join) covers adapter timeouts, other branch failures, overflow and failed explicit resets. All siblings must finish recovery under the next shared deadline before any branch reads new input. Downstream delivery failures leave a successful join intact. Across 60 JVMs the four-branch success control measured 0.99× [0.94–1.03]. A four-branch failure and retry pair took 22.21 → 31.90 µs including the new recovery pass in B.

Three core regressions reproduced against the parent. A fourth [loopback HTTP test](../ominicat-providers/src/test/java/io/ominicat/providers/ResponseIdleTimeoutTest.java) stalls chat while its sibling buffers speech text. The baseline sent the earlier chunks with the replacement. The next speech request now contains only the replacement. Java 17 coverage and SBOM passed 644 tests and 512 stress seeds. Java 21 passed 111 targeted tests.

## Cancellation registration and release

[Cancellation registration and release](performance-audit.md#cancellation-registration-and-release) tests expired registrations, repeated interruption, an interruptible first release during close and ordered failures. Across 132 fresh JVMs, resetting one operation measured 13.46 → 13.44 µs against the immediate parent and 12.36 → 13.37 µs against `d930174`. Resetting 64 measured 1.04× and 1.60× respectively. The largest increase in mean time was 0.6% for `raw-async-4`.

Java 17 coverage and SBOM passed 647 tests and 512 stress seeds. Java 21 passed 97 focused tests.

## Worker handoff under backpressure

[Worker handoff under backpressure](performance-audit.md#worker-handoff-under-backpressure) compares the same candidate in 288 JVMs. The 16-writer single-slot run on Java 21 measured 1.06× versus the parent and 1.00× versus the earlier routing baseline. P99 against the latter was 340.46 → 311.16 µs. Java 17 with 384 writers improved 1.11× in the longer run while P99 rose from 5.65 to 6.32 ms. Retain both tail and CPU controls.

The [contention test](../ominicat-core/src/test/java/io/ominicat/core/TimedHandoffTest.java) checks ordered delivery, an idle reset and replacement input after a timed capacity rejection. Java 17 coverage and SBOM passed 648 tests with 512 stress seeds. Java 21 passed 101 targeted tests. Java 17 also passed 23 tests in interpreted mode.

## UTF-8 at surrogate boundaries

[UTF-8 at surrogate boundaries](performance-audit.md#utf-8-at-surrogate-boundaries) covers a confirmed JSON failure on a real WebSocket. The tests compare 65536 adjacent code units with the JDK, check full wire limits, audio metadata, transcripts, envelope fields and the following turn. Java 17 coverage and SBOM passed 650 tests with 512 seeds. Java 21 passed 74 targeted tests. Across 96 JMH forks, mixed Unicode measured 1.10× [1.06–1.14]. Long ASCII text measured 1.00× [1.00–1.01], allocating 321 → 321 KiB/op. The largest mean increase was 14.7% for `cjk-64k`.

## Turn reset deadline

The [turn reset deadline](performance-audit.md#turn-reset-deadline) covers old work, cancellation and reset hooks. The default stays disabled. The voice example sets 10 seconds. The kernel provides a single optional `interruptWithResetObserver` notification, preserving method references to `interrupt`. Tests reproduce three failures, verify expiry before new work on a delayed event loop, hold admission through cleanup, and check that disconnect removes a long timer. All previous configuration constructors remain, with one additional record component.

Java 17 coverage and SBOM passed 663 tests with 512 stress seeds. Java 21 passed 161 targeted tests and interpreted Java 17 passed 25. Across 60 transport and 48 JMH processes the timed one-stage cycle measured 1.00×, asynchronous cancellation 1.00×, and one action without a timer 1.00× [1.00–1.01].

## Scoped calls to synchronous children

[Scoped calls to synchronous children](performance-audit.md#scoped-calls-to-synchronous-children) share the call and retirement logic across three composites. Tests cover nesting, wrong-thread attempts, primary retirement before fallback and failures after delivery starts. Across 132 fresh JMH forks, retaining the last primary sink measured 1.77× [1.76–1.79] and 72 → 24 B/op. Failover with a new timeout exception measured 0.99× [0.98–1.01]. The largest mean increase was 4.0% for `raw`.

Java 17 coverage and SBOM passed 667 tests and 512 stress seeds. Java 21 passed 55 focused tests.

## Chat request encoding

[Chat request encoding](performance-audit.md#chat-request-encoding) keeps configuration reusable and turn bytes local to the call. Text and image inputs use separate serialization paths. Across 84 JMH forks, a loopback 1 MiB image request including response measured 1.76× [1.74–1.77] with 9478765 → 3939500 B/op. A short prompt measured 1.01× [1.00–1.04] with reuse or 0.98× [0.97–0.99] including processor construction.

Java 17 coverage and SBOM passed 672 tests with 512 stress seeds. Java 21 passed 55 targeted tests. The request oracle checks escaped configuration, 512 randomized strings, long escaped and multilingual inputs, positioned image inputs and all Base64 padding lengths through 1 MiB. It cancels after one chunk and verifies both replay and replacement.

## Immutable media construction

[Immutable media construction](performance-audit.md#immutable-media-construction) measures constructor work separately from decoding and from dispatch of prebuilt frames. In 108 JMH forks, constructing a 96-byte image measured 7.53× with 2004 → 192 B/op, while the 64 KiB image measured 1.05×. Decoding JSON for the 96-byte image measured 1.38×.

Java 17 coverage and SBOM passed 674 tests and 512 stress seeds. Java 21 passed 44 focused tests. Tests compare the accepted image type grammar with the original pattern at every UTF-16 code unit and check 600 heap and direct buffer slices, mutation, mark, position, byte order and read-only isolation. Paired Linux collection remains separate.

## Ephemeral wildcard listeners

[Ephemeral wildcard listeners](performance-audit.md#ephemeral-wildcard-listeners) now use explicit exclusive binds on OS-selected candidates. While 48 loopback sockets were listening, the former wildcard bind had 48 overlaps in 20000 attempts per JVM version and the new path had zero on this macOS host. Startup to readiness took 324.72 → 337.50 µs. Fixed-port and interface-specific listeners keep one bind. Java 17 coverage and SBOM passed 678 tests and 512 stress seeds. Java 21 passed 80 focused tests. The optional OS check ran on both versions. Port assignment remains platform-dependent.

## Decoding inbound WebSocket frames

[Inbound decoding](performance-audit.md#decoding-inbound-websocket-frames) borrows the readable slice without retaining the network buffer. Charset detection is disabled to keep UTF-16 and UTF-32 out of the ASCII path. Across 108 JMH forks the 64 KiB image measured 2.34× [2.32–2.36] with 685 → 514 KiB/op. Long ASCII text measured 2.10× [2.06–2.12] with 193 → 257 KiB/op.

Java 17 coverage and SBOM passed 682 tests and 512 stress seeds. Java 21 passed 78 focused tests. Checks include 1000 seeded cases, composite and direct slices, malformed documents, escaped duplicates, limits and a 64 KiB image echoed after an invalid message on the same socket.

## Large unescaped ASCII fields

[Large unescaped ASCII fields](performance-audit.md#large-unescaped-ascii-fields) can skip intermediate character arrays. Tests cover lengths around 65536, escaped names and values, sliced, direct and composite buffers, every ASCII control, missing terminators and trailing documents. Java 17 coverage and SBOM passed 684 tests with 512 stress seeds. Java 21 passed 80 focused tests. Across 108 JVMs the 64 KiB image measured 1.42× [1.41–1.43] and allocated 514 → 386 KiB/op. The long plain text measured 1.58× [1.54–1.60] with 257 → 129 KiB/op.

## Canonical plain text frames

[Canonical plain text frames](performance-audit.md#canonical-plain-text-frames) use an exact spelling check shared by the transport adapters. Tests compare byte limits and round trips for every low byte and 1000 generated strings. A separate scalar oracle checks all 65536 adjacent byte pairs at each of eight offsets, including a split buffer and a pair across words. Other checks cover composite buffers, invalid controls, trailing values and duplicate keys. Across 216 JVMs, short bilingual reads measured 1.97× [1.84–2.18] and writes 3.55× [3.44–3.64]. A final escape on a large input measured 1.00× [0.99–1.01]. The largest mean increase was 5.8% for `escaped`. The largest mean increase was 1.6% for `audio-640`.

Java 17 coverage and SBOM passed 688 tests and 512 stress seeds. Java 21 passed 84 focused tests.

## Inline audio and image data

[Inline audio and image data](performance-audit.md#inline-audio-and-image-data) can bypass the intermediate base64 string. Tests compare every possible byte in a data field against the public codec, exercise malformed and repeated metadata, and verify independent snapshots for heap, direct and split buffers. Java 17 coverage and SBOM passed 691 tests with 512 stress seeds. Java 21 passed 87 targeted tests. Across 144 JVMs, short PCM measured 1.46× [1.43–1.51]. The two image sizes measured 2.90× [2.89–2.91] and 3.24× [3.22–3.25], with 3075 → 1709 KiB/op at 512 KiB.

## Provider deadlines at delivery

[Provider deadlines at delivery](performance-audit.md#provider-deadlines-at-delivery) check the original body deadline after transcript parsing and PCM copying. Two late-result cases, four interruption cases and a fallback case failed before the fix. A blocked or buffered response now preserves the interruption flag and cause. In 72 fresh JMH forks the 48000-byte speech case with an idle limit measured 1.01× [1.00–1.03], and a short transcription upload measured 1.02× [1.01–1.03]. The largest mean time increase was 0.0% in `post-long`.

Java 17 coverage and SBOM passed 696 tests and 512 stress seeds. Java 21 passed 88 focused tests.

## Counting text output bytes

[Counting text output bytes](performance-audit.md#counting-text-output-bytes) separates JSON escape checks from multibyte counting. Tests compare the exact and one-byte-short UTF-8 limits across the entire character range, including all paired surrogates in groups and each unpaired code unit. Java 17 coverage and SBOM passed 697 tests with 512 stress seeds. Java 21 passed 90 targeted tests. Across 180 JMH forks the Chinese body measured 1.27× [1.27–1.27] (47.83 → 37.67 µs), English prose 1.15× [1.15–1.16] and a rejected UTF-8 value 2.01× [2.00–2.01]. The largest increase was 0.8% for `audio-640`.

## Studio playback during interruption

[Studio](studio.md) stops local playback immediately and drops in-flight PCM through the last ordered interrupt reply. Repeated interrupts share one 15-second wait. A missing reply or rejected send closes the socket. Automatic barge-in keeps recording on a successful request. The server reset deadline remains independent.

In Google Chrome 159.0.8154.113 on macOS arm64 the echo server delivered an old audio frame to a browser listener just before the page handled that message. The listener pressed Interrupt twice. In raw and envelope modes the earlier page scheduled both old and new audio. The revised page scheduled only the replacement after two replies. This checks actual loopback WebSockets and native audio scheduling in muted browser profiles with synthetic samples. It does not measure audible latency. The old page failed 7 Node checks. All 55 pass now, including delayed timers and reconnect. Java 17 coverage and SBOM passed 697 tests with 512 stress seeds. Java 21 passed 77 targeted tests.

```sh
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
node --test scripts/test_console.cjs
python3 scripts/verify_interrupt.py /path/to/chromium
```

## Splitting PCM channels

[Splitting PCM channels](performance-audit.md#splitting-pcm-channels) avoids deinterleaving mono audio and reuses scratch space within each multi-channel call. A byte oracle covers 1 through 32 channels, odd and even sample counts, named and generated streams, retained output after another input, and recovery after sink failure. Across 96 JMH forks, splitting 320 samples per channel measured 1.36× for stereo and 1.28× for 32 channels. The latter allocated 45488 → 25199 B/op.

Java 17 coverage and SBOM passed 699 tests and 512 stress seeds. Java 21 passed 55 focused tests.

## Studio turn submission

[Studio](studio.md) checks space for the payload and `turn_end` before the first send. A one-byte shortage used to leave the first frame on the wire and clear the editor. An unexpected failure between writes now closes the partial session without replay. Server queue admission remains per frame.

In Google Chrome 159.0.8154.113 on macOS arm64 the check used a real local echo WebSocket. An offset modeled existing queued traffic. The native `bufferedAmount` increase for a 40-byte multilingual text body and 19-byte boundary was 40 bytes before the fix when one byte short. It is now 0, and 59 bytes with an exact fit. The old page failed 5 Node checks. All 60 now pass across raw and enveloped text, transcripts, recordings, images and socket faults. Both Chromium interrupt checks also passed. Java 17 coverage and SBOM passed 699 tests with 512 stress seeds. Java 21 passed 77 targeted tests.

```sh
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
node --test scripts/test_console.cjs
python3 scripts/verify_turn.py /path/to/chromium
python3 scripts/verify_interrupt.py /path/to/chromium
```

## Serving packaged Studio assets

[Serving packaged Studio assets](performance-audit.md#serving-packaged-studio-assets) isolates loading from the HTTP handler, shares immutable content and keeps response lifetimes independent. Across 48 fresh JVMs, the script GET measured 2.30× and the three sequential GETs together measured 2.25×, using 93.1% fewer allocated bytes per transaction. The three payloads retain 185659 bytes per class loader after first access. Dynamic API responses are outside this cache.

Java 17 coverage and SBOM passed 701 tests and 512 stress seeds. Java 21 passed 42 focused tests. Concurrent reads, independent release and identical response bytes are checked.

## Studio final drain and reconnection

[Studio](studio.md) previously remained in its final wait indefinitely when a peer never closed. Handshake, interrupt acknowledgment and final drain now use the same monotonic timer implementation with separate lifetimes. Check both sends and incoming frames when the browser delays a callback.

A real loopback WebSocket in Google Chrome 159.0.8154.113 on macOS arm64 reached close after 120.011 s from sending `end`. A synthetic HTTP peer held its SSE response open longer than the browser limit. All active, admitted, worker and pending byte gauges returned to zero before an explicit reconnection reused the single slot. Only one chat request reached the peer. Six new Node tests failed before the change. All 67 now pass, including late events, grace, explicit rejection, media release and stale timers. Java 17 coverage and SBOM verification ran 701 tests and the Java 21 selection ran 78. Browser interrupt and complete-turn checks passed. Server deadlines remain independent.

```sh
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
node --test scripts/test_console.cjs
python3 scripts/verify_drain.py /path/to/chromium
```

## WebSocket flush tradeoffs

[WebSocket flush tradeoffs](performance-audit.md#websocket-flush-tradeoffs) cover 90 fresh JVMs and five local TCP scenarios with identical payloads. Consolidation improved the average completion time of 64 text replies by 1.68× but increased the wait for the first reply and both P99 values. Keep the current runtime policy. Future candidates need a stalled-reader and cancellation comparison with outstanding byte reservations.

## Buffered speech compatibility

With the new option omitted, 36 JMH forks checked [buffered delivery](performance-audit.md#buffered-speech-compatibility). The 48000 byte exchange measured 1.03× [1.00–1.06].

## Speech before response completion

[Speech before response completion](performance-audit.md#speech-before-response-completion) compares whole responses with 20 ms and 200 ms chunks in 108 independent JVMs. For 5 s of paced synthetic PCM, whole versus 20 ms measured 5012.91 → 29.92 ms to first audio (167.76× [160.79–176.12]) and 5012.99 → 5008.54 ms through the turn boundary. Chunk delivery uses more frames and CPU to make audio available earlier. Allocation fell for the long response and rose slightly at 1 s. It cannot shorten a provider wait for the first bytes.

Java 17 coverage and SBOM passed 713 tests with 512 stress seeds. Java 21 passed 57 focused tests. The voice example still defaults to whole responses. Checks cover delayed timers, idle expiry, exact limits, odd tails, a failed sink, interruption after first audio and reconnect before the old HTTP peer closes.

## Contiguous PCM playback

[Studio PCM scheduling](performance-audit.md#contiguous-pcm-playback) now keeps all 150 positioned 20 ms messages of a 3-second burst in 19 scheduled sources with a running clock, preserving the 32-buffer and 15-second limits. All 73 Node checks and six Chromium cases passed. Java 17 coverage and SBOM passed 713 tests with 512 stress seeds. Java 21 passed 51 focused tests.

## Studio media encoding

[Studio media encoding](performance-audit.md#studio-media-encoding) uses the native byte array method when available. Node tests force both code paths through the image handler, including padding and the 600000-byte cap. In 12 Chrome processes, the largest file action through both local submissions measured 6.94×. All 75 Node checks and six playback checks passed. Java 17 coverage and SBOM passed 713 tests with 512 stress seeds. Java 21 passed 51 targeted tests.

## Bounded microphone capture

[Microphone capture](performance-audit.md#bounded-microphone-capture) enforces the 15-second sample budget at both ends of the worklet port. With fourteen seconds at 48000 Hz, the main thread measured 2.14× across the full input and 2.58× for the stop action. Explicit array bytes changed from 5824000 → 1012492. 87 Node checks passed, plus two native offline worklet renders and six playback checks. Java 17 coverage and SBOM passed 713 tests with 512 stress seeds. Java 21 passed 51 targeted tests.

## Timeouts in the deployed voice configuration

The [Compose runtime](voice-service-deployment.md#timeout-and-recovery-boundaries) omitted all four optional deadlines and the routing fixture used a constructor that dropped the session settings. Both published examples now opt into startup and reset limits of 10 s, a shared drain budget of 90 s and 10 s body waits within each independent 30 s body deadline. The gateway retains 150 s read and send limits. The defaults for other applications are unchanged.

Eight deployment cases failed on the original configuration. The same 16 recovery cases now pass across both files. They interrupt or let each provider stall and also hold a response after one timed PCM chunk. The first HTTP peer remains open across replacement or reconnect. All checks use loopback with synthetic bytes. A separate Java 17 run with `-Dominicat.testVoiceExampleTimeout=true` used the configured 10 s waits. The eight stalled turns took 10005–10081 ms from submission to `1011`. Java 17 coverage and SBOM passed 721 tests with 512 stress seeds. Java 21 passed 81 focused tests. Compose configuration passed quiet validation. External model timing and proxy behavior under real traffic remain unmeasured.

## Runtime status snapshots

[Runtime status snapshots](performance-audit.md#runtime-status-snapshots) reuse the stage description and JVM management handles. Resource gauges and counters stay live. Across 60 fresh JVMs, rendering one and 64 stages measured 1.92× and 3.40×. The 64-stage case allocated 32.02 → 7.25 KiB/op. Complete loopback GETs measured 1.12× and 1.13× respectively.

Java 17 coverage and SBOM passed 722 tests with 512 stress seeds. Java 21 passed 49 focused tests including simultaneous reads, the metadata allowlist, changing counters and connection release.

## WebSocket timeout counters

[WebSocket timeout counters](performance-audit.md#websocket-timeout-counters) distinguish initialization, idle, reset and drain expiry. Only the winning close records an expiry. The listener counters share a single owner across Prometheus and Studio. The 48 JVM control measured 0.99× and 0.99× for one and sixteen stages with a sixteen-stage P99 of 1830.47 → 1516.06 µs. Java 17 coverage and SBOM passed 723 tests with 512 stress seeds. Java 21 passed 128 targeted tests.

## WebSocket capacity ownership

[WebSocket capacity ownership](performance-audit.md#websocket-capacity-ownership) keeps TCP, upgrade, worker and write accounting in `ServerCapacity`. One session slot is released after socket shutdown and cleanup, including abandoned handshakes. The 48 JVM control measured 0.98× and 0.99× for one and sixteen stages with a sixteen-stage P99 of 1542.85 → 1911.81 µs. Java 17 coverage and SBOM passed 727 tests with 512 stress seeds. Java 21 passed 132 targeted tests.

The 48-JVM repeat and 12-JVM extended check used identical builds. With 4096 samples per process, sixteen-stage P99 measured 570.77 → 640.92 µs and total time measured 0.99×.

Across all three extended runs (36 JVMs, nine paired blocks), mean time was 333.38 → 334.77 µs, P99 569.22 → 597.37 µs. The short tail regression remains recorded.


## Pending WebSocket writes

[Pending WebSocket writes](performance-audit.md#pending-websocket-writes) can time out independently of incoming heartbeats. A single 8 MiB reply held admission past six seconds on the baseline. A one-second deadline now frees the slot after close and cleanup and permits a new echo. An embedded event loop also verifies a late completion arriving ahead of the timer callback, and a timely completion with delayed timer dispatch. The default is disabled. Both voice examples set ten seconds. Across 90 JVMs the one and sixty-four frame controls measured 1.00× and 0.97×. Java 17 coverage and SBOM passed 736 tests and 512 stress seeds. Java 21 passed 115 targeted tests and Node passed 87 checks.

## Integer settings and YAML loading

[Integer settings and YAML loading](performance-audit.md#integer-settings-and-yaml-loading) rejects silent truncation, null numeric overrides and repeated keys. Four negative tests failed on the baseline. Java 17 coverage and SBOM now pass 742 tests and 512 stress seeds. Java 21 passes 79 targeted tests. Voice configuration first read measured 102.64 → 105.14 ms, repeated reads 1.69×.

## Processor type validation

[Processor type validation](performance-audit.md#processor-type-validation) shares one allocation-free ASCII check across stage configuration, declaration and registration. Across 72 JMH forks the 64-stage batch measured 9.78× and the 64-factory registration measured 5.26×. This affects setup.

Java 17 coverage and SBOM passed 745 tests and 512 stress seeds. Java 21 passed 73 focused tests. The original regular expression independently checks every UTF-16 unit in both leading and subsequent positions, plus randomized lengths and mutations. Legacy plugin binaries remain covered.

## WebSocket endpoint lifetime

[WebSocket endpoint lifetime](performance-audit.md#websocket-endpoint-lifetime) confines upgraded channel callbacks to `WebSocketEndpoint`. A retired handler no longer keeps the closed HTTP listener alive in a weak-reference test. The 48 JVM control measured 0.96× and 1.00× for one and sixteen stages with a sixteen-stage P99 of 1464.11 → 1914.68 µs. Java 17 coverage and SBOM passed 746 tests with 512 stress seeds. Java 21 passed 138 targeted tests. The extended check over 49152 measured sessions recorded 325.20 → 327.17 µs on average and 572.01 → 591.70 µs at P99. Combining both orders gives 584.93 → 587.99 µs for the extended P99.

## Bounded media output

[Bounded media output](performance-audit.md#bounded-media-output) checks stream, MIME and transcript metadata before allocating payloads. Netty owns successful frames. The encoder releases partial buffers after overflow or failure. Across 264 JMH forks a 600000-byte image measured 4.15× [4.13–4.18] with 1455 → 783 KiB/op, and a 960-byte speech packet measured 2.43× [2.37–2.51]. The very large ratios for preflight rejection apply only to invalid output.

Java 17 coverage and SBOM passed 750 tests with 512 stress seeds. Java 21 passed 100 focused tests. Controls cover exact and one-byte-short limits, block and padding edges, surrogate fallback, escaped labels, read-only snapshots, envelope order and socket cleanup.

## Standalone WebSocket controls

[Standalone WebSocket controls](performance-audit.md#standalone-websocket-controls) preserve the four allowed inputs and output-only voice events. Tests change each byte independently, split inputs at every offset and check ownership, exact limits, alternate forms, duplicates and trailing JSON. Across 192 JMH forks `interrupt` reads measured 9.01× [8.95–9.04] and writes 5.75× [5.68–5.78]. Across 60 loopback JVMs and 245760 measured exchanges the single-stage reset through echo measured 66.09 → 59.71 µs. Four interrupts measured 102.04 → 92.97 µs and 10.82 → 3.44 KiB/op. Java 17 coverage and SBOM passed 754 tests with 512 stress seeds. Java 21 passed 127 focused tests.

## Chat content idle timeout

[Chat content idle timeout](performance-audit.md#chat-content-idle-timeout) adds `contentIdleTimeoutMillis` for `openai-chat` only. It defaults to `0`. A nonempty delta can renew this wait. Byte idle and fixed body deadlines remain independent. Heartbeat stalls close with `1011` and the only session slot can be reused. Java 17 coverage and SBOM passed 764 tests with 512 stress seeds. Java 21 passed 122 focused tests. In 108 JMH forks the disabled/enabled ratios were 1.01 [0.99–1.02] on 128 text events and 1.02 [1.00–1.05] with comments and empty deltas.

## Transcript encoding and Unicode budgets

[Transcript encoding and Unicode budgets](performance-audit.md#transcript-encoding-and-unicode-budgets) share the capped output buffer with audio and images. An independent tree checks the complete field order, numeric boundaries, mixed text, metadata, envelopes, surrogate replacement, exact limits and one-byte rejection. A scalar UTF-8 reference covers all 65536 code units. Across 228 JMH forks a short transcript measured 1.67× [1.64–1.70] and 1720 → 816 B/op. The long Chinese body measured 1.17× [1.17–1.18] with 124 → 62 KiB/op.

Java 17 coverage and SBOM passed 773 tests with 512 stress seeds. Java 21 passed 113 focused tests.

## Step flow checkpoints

[Step flow checkpoints](performance-audit.md#step-flow-checkpoints) invalidate on every new committed ID, including commits without a transition. Interrupt preserves committed progress. In 144 JMH forks the default 1024-ID window measured 739.95× on unchanged reads, 7.76× on commit plus read and 2.77× on restore plus read.

Java 17 coverage and SBOM passed 776 tests with 512 stress seeds. Java 21 passed 12 focused tests. Checks cover reentrant reads from output callbacks, replay, eviction, restore validation, throwing predicates and revision overflow.

## ASCII phrases in mixed text

The [ASCII phrase scanner](performance-audit.md#ascii-phrases-in-mixed-text) avoids unconditional regex compilation and the full matcher fallback for ASCII phrases. Across 132 JMH forks, single evaluator creation measured 2.51×, a mixed miss 11.07×, and two mixed 10000-turn reports 4.68×. The early-hit control measured 1.11×.

Java 17 coverage and SBOM passed 779 tests and 512 stress seeds. Java 21 passed 43 focused tests. The Unicode sweep checks all code points and tests first-match offsets for each simple fold into ASCII. The seeded matcher oracle remains active.

## Shared turn order

[Shared turn order](performance-audit.md#shared-turn-order) removes a second array of turn references in the rolling evaluator and the temporary suffix list in the prompt. Full rendering at 10000 turns measured 1.20× [1.19–1.21] with 927 → 762 KiB/op. Moving evaluation at the same size measured 1.14× [1.10–1.18]. The 204 JMH forks reuse the same artifacts across all three matrices.

Java 17 coverage and SBOM passed 782 tests and 512 stress seeds. Java 21 passed 51 focused tests. Independent FIFO checks cover repeated wraparound, duplicate identity, eviction overflow, rejected and successful restore and reset.

## Rolling speech duration with overlaps

[Rolling interval totals](performance-audit.md#rolling-speech-duration-with-overlaps) now handle overlap and nesting when starts are nondecreasing. Reordered starts retain full interval unions. Across 120 JMH forks the 10000-turn case with overlap across and within speakers measured 377.09× and 81405 → 1112 B/op. The nested case measured 359.61×.

Java 17 coverage and SBOM passed 787 tests with 512 stress seeds. Java 21 passed 37 focused tests. Independent millisecond coverage, full-report comparisons, interleaved restore, ties, zero-duration speakers and `Long.MAX_VALUE` cover incremental and fallback paths.

## Immutable speaker totals

[Immutable speaker totals](performance-audit.md#immutable-speaker-totals) cover changing durations in 84 forks and a direct comparison against the earlier disjoint baseline in another 120. At 256 turns with changing durations, two speakers measured 1.21× [1.17–1.24] with 1043 → 744 B/op, and 64 speakers measured 1.42× [1.33–1.47]. Relative to the disjoint-only baseline, the 10000-turn gap control measured 1.25× [1.23–1.27] with 1048 → 744 B/op, and nested turns measured 471.91× [463.47–477.42].

Java 17 coverage and SBOM passed 788 tests and 512 stress seeds. Java 21 passed 41 focused tests. The oracles cover immutable historical reports, colliding labels, speaker removal, re-entry and nested intervals.

## Repeated evaluation reports

[Repeated evaluation reports](performance-audit.md#repeated-evaluation-reports) share immutable output only for eligible built-in rules. New commits, successful restore and close release cached output. In 96 JMH forks, 66 rules at 10000 turns measured 1.57× with a new transcript and 7.01× on the same input. The moving case allocated 14641 → 2889 B/op.

Java 17 coverage and SBOM passed 791 tests with 512 stress seeds. Java 21 passed 32 focused tests. Checks include repeated boundaries, changed counts, duplicate and contradictory transcripts, rejected restore, close, custom callbacks and rule sets above the index limit.

## Evidence in a moving window

[Evidence in a moving window](performance-audit.md#evidence-in-a-moving-window) reuses surviving excerpts across reports. Regression tests compare against full evaluation over 3500 commits, sparse evaluation boundaries, reused IDs, wraparound and supplementary characters. A separate retention test checks collection of an expired excerpt before the next report. Across 108 JMH forks, eight matching phrases at 256 turns measured 2.45× [2.44–2.47] with 6484 → 1952 B/op. With long excerpts at 10000 turns the result was 6.09× [6.03–6.12] with 29138 → 3360 B/op. The largest mean increase was 0.4% for `repeat-wide-256`.

Java 17 coverage and SBOM passed 794 tests with 512 seeds. Java 21 passed 35 targeted tests.

## First and later policy evaluations

[First and later policy evaluations](performance-audit.md#first-and-later-policy-evaluations) replace per-slot membership bits with a cursor for each rule. Tests compare independent full reports through unseen evictions, restore close to the maximum eviction counter and rejected overflow. Across 252 JMH forks the first two reports including 10000 long turns measured 22.96× [20.06–25.84]. A single fresh turn measured 1.06× [1.03–1.09]. Steady evaluation at 256 turns measured 1.12× [1.08–1.15]. The largest mean increase was 12.8% in `one-excerpt-10000`. The largest mean increase was 0.1% in `repeat-wide-256`.

Java 17 coverage and SBOM passed 796 tests and 512 stress seeds. Java 21 passed 43 focused tests.

## First reports with many phrases

[First reports with many phrases](performance-audit.md#first-reports-with-many-phrases) use bounded candidate masks and exact scans. In 264 JMH forks, 64 sparse phrases with 10000 turns measured 16.93× [16.84–17.06] including all commits. A live one-turn control measured 1.02× [1.00–1.05]. Tests cover prefix collisions, non-ASCII equivalents, cursor offsets at block boundaries, a ninth hit, interruptions in reporting, restore and repeated eviction.

Java 17 coverage and SBOM passed 799 tests and 512 stress seeds. Java 21 passed 46 focused tests.

## Body timer and reader ordering

[Body timer and reader ordering](performance-audit.md#body-timer-and-reader-ordering) preserves deadline classification when the scheduled close precedes the next read. The original version reported an ordinary close in both the hard deadline and earlier progress cases. Across 72 JMH forks, 128 chat deltas with comments measured 1.00× [0.99–1.02] on successful calls.

Java 17 coverage and SBOM passed 801 tests and 512 stress seeds. Java 21 passed 108 targeted tests, including buffered PCM and text, held body reads, close, replacement and fresh requests.

## Committing final transcripts

[Committing final transcripts](performance-audit.md#committing-final-transcripts) checks ID conflicts and replays through growth, wraparound, reset, restore and counter exhaustion. Across 396 JMH forks, filling 10000 turns measured 1.10× [1.04–1.19]. Against `0c4c6f4`, the first report over long transcripts measured 1.12× [1.07–1.21] and the wide policy 8.37× [8.30–8.42]. A fresh turn measured 1.06× [0.97–1.12].

Java 17 coverage and SBOM passed 804 tests and 512 stress seeds. Java 21 passed 65 focused tests.

## Shared prefixes in phrase evidence

[Shared prefixes in phrase evidence](performance-audit.md#shared-prefixes-in-phrase-evidence) cover exact positions, speaker selection, bit 63, the ninth match after eviction, restoration and surrogate boundaries. Across 360 JMH forks, comparison with `a697f22` at 10000 turns measured 1.28× [1.23–1.36] with the repeated script and 17.37× [16.96–17.61] for sparse phrases. Unique starts measured 1.01× [0.97–1.07] and an exception at the eighth turn 1.09× [1.06–1.12].

Java 17 coverage and SBOM passed 807 tests and 512 stress seeds. Java 21 passed 52 focused tests.

## Order numbers and mixed-language phrases

[Order numbers and mixed-language phrases](performance-audit.md#order-numbers-and-mixed-language-phrases) preserve the first JDK literal match across Unicode folds, overlapping starts, malformed surrogates and speaker changes. Across 324 JMH forks the Chinese order number measured 13.89× [13.63–14.10], the mixed SKU 11.52× [11.46–11.60] and the common suffix 1.26× [1.25–1.26]. Full reports with distinct openings measured 1.16× [1.16–1.16], single creation 1.14× [1.10–1.17] and parallel creation 1.04× [1.04–1.05].

Java 17 coverage and SBOM passed 810 tests and 512 stress seeds. Java 21 passed 134 focused tests.

## Compiled prompt literals

[Compiled prompt literals](performance-audit.md#compiled-prompt-literals) keep fixed text out of the per-turn substitution loop. A single substitution measured 1.83× [1.82–1.85] with 880 → 456 B/op, and a moving 16-turn voice prompt measured 1.15× [1.07–1.21]. The comparison includes 204 JMH forks.

Java 17 coverage and SBOM passed 814 tests with 512 stress seeds. Java 21 passed 46 focused tests. Tests cover empty edges, unknown variables following oversized fixed values, first and trimmed history lines, exact limits, reset and repeated placeholders.

## Capped result frames

[Capped result frames](performance-audit.md#capped-result-frames) write bundled step and evaluation results directly to the WebSocket buffer. Across 192 JMH forks a small report measured 1.38× [1.36–1.39] with 7 → 4 KiB/op. A dense Chinese report measured 1.08× [1.07–1.09] with 2826 → 664 KiB/op. Under a 1024-byte limit rejecting the latter measured 16704.60× [16147.55–17260.33].

Java 17 coverage and SBOM passed 817 tests and 512 stress seeds. Java 21 passed 94 focused tests. Coverage includes every split of valid and malformed surrogate examples, null evidence fields, exact and short limits, class-name collisions, serializer failure and buffer ownership.

## Deadlines when a worker fails

[Overdue worker failures](performance-audit.md#deadlines-when-a-worker-fails) now preserve the earliest outstanding timeout. A busy event loop previously hid a late initialization or reset failure. Tests check the close reason, phase counter, replacement fence, reconnect and timely failures. Java 17 coverage and SBOM passed 824 tests with 512 stress seeds. Java 21 passed 189 focused tests.

Across 60 JVMs and 245760 measured WebSocket exchanges, the first acknowledgement took 47.12 → 47.48 µs. Including the echo, a single interrupt took 61.43 → 61.58 µs, cancellation took 62.99 → 63.19 µs and four interrupts took 93.09 → 93.73 µs with P99 of 166.99 → 165.11 µs. Total time for ordinary timed resets was nearly flat. Their P99 rose from 118.85 to 124.00 µs. A slow baseline fork inflates the disabled control. The CPU recordings are too sparse to rank methods reliably.

## Deadline checks before resuming queued work

[Resumption checks](performance-audit.md#deadline-checks-before-resuming-queued-work) stop construction and queued dispatch at expired worker boundaries. Four new failure cases cover the delayed event loop, partial cleanup and reuse. Java 17 coverage and SBOM passed 828 tests with 512 stress seeds. Java 21 passed 187 focused tests.

In the first 108 JVMs, 9216 new connections and 245760 interrupt exchanges, a single-stage session took 751.56 → 758.77 µs, a reset with only a drain budget 59.66 → 58.84 µs and a reset with both 61.23 → 60.41 µs. A repeat of all 108 JVMs reversed the P99 change for new sixteen-stage sessions. Four-interrupt P99 increased in both series. Medians of the six per-process P99 values were 160.38 → 161.40 and 159.44 → 161.58 µs. The repeat also had a sixteen-stage interrupt fork with a 407 µs P99. Its row averaged 59.98 → 66.18 µs. Enabling only drain added about 0.02 KiB per interrupt. The evidence supports the lifecycle fix without establishing a latency improvement.

## Out-of-order speech durations

[Out-of-order speech durations](performance-audit.md#out-of-order-speech-durations) now use a separate window projection with an incremental endpoint sweep during persistent disorder. Adjacent inversions measured 7.93× [7.71–8.16] at 256 turns and 208.78× [203.30–216.40] at 10000 with 162343 → 727 B/op in the larger window. At 10000 turns the 253 ms skew measured 278.17× [271.68–289.26] when warm. With construction included, one report measured 1.70× [1.66–1.74], 32 measured 1.75× [1.69–1.82] and 256 measured 10.35× [9.98–10.56].

Java 17 coverage and SBOM passed 833 tests with 512 stress seeds. Java 21 passed 57 focused tests. Checks cover independent millisecond occupancy, arbitrary removals, maximum timestamps, empty intervals, restore, ring wraps, partial backfill, tied starts, skipped reports and recovery of chronological order.

## Space used by the duration index

[Compact endpoint storage](performance-audit.md#space-used-by-the-duration-index) delays allocation for single-turn speakers and stores both counts together. After 64 reports on 10000 turns, extra live heap measured 1426584 → 1126416 B (−21.0%) for two speakers and 5338824 → 1348784 B (−74.7%) for one per turn. Moving evaluation in the latter measured 1.00× [0.94–1.04] with 521134 → 520734 B/op.

Java 17 coverage and SBOM passed 835 tests and 512 stress seeds. Java 21 passed 59 focused tests. The maximum-size fixture puts all endpoints at the largest timestamp and removes them one by one. It also bounds both short fields against the configured window limit.

## Reading an unchanged speaker table

[Unchanged speaker tables](performance-audit.md#reading-an-unchanged-speaker-table) can be shared if replacement preserves the same speaker union. The steady lookup measured 13.94× [13.92–13.97] at 256 and 692.58× [632.99–732.80] at 10000, with 520816 → 576 B/op at the larger size. Reading and verifying the entire 10000-entry map measured 3.70× [3.63–3.74]. Including setup for 64 full reports measured 1.31× [1.30–1.32]. At 10000 turns the rare changes, every change and replacement cases measured 30.86× [29.99–31.58], 0.98× [0.97–1.00] and 1.02× [0.98–1.04]. The ordinary two-track skew with 256 retained turns measured 1.04× [1.02–1.06]. The largest increase was 2.2% for `mixed256-10000`.

Java 17 coverage and SBOM passed 838 tests with 512 stress seeds. Java 21 passed 62 focused tests. Independent checks cover changes in global overlap, equal-length replacements that change one speaker total, retained snapshots, delayed reports and speaker rotation.

## Retaining the successor for ordered overlap

[Simple ordered overlap](performance-audit.md#retaining-the-successor-for-ordered-overlap) now needs only a successor reference. With 10000 turns of 26 ms, the additional heap over input alone measured 749104 → 109200 B (−85.4%) and the moving case measured 1.04× [1.02–1.06] with 648 → 584 B/op. A second matrix of 144 JVMs measured 1.04× [1.04–1.05] on the same artifacts.

Java 17 coverage and SBOM passed 839 tests with 512 stress seeds. Java 21 passed 63 focused tests. A dedicated eviction sequence interleaves gaps, ties, partial overlaps, nesting and zero-length turns across two speakers.

## Comparing start times during setup

[Comparing start times during setup](performance-audit.md#comparing-start-times-during-setup) uses one comparator for both validations and moving scans. For the first three-speaker report at 10000 turns, including restore, time changed from 529.40 to 498.18 µs, 1.06× [1.06–1.07] with 538 → 538 KiB/op. Two reports measured 1.06× [1.04–1.07] and eight 1.03× [1.02–1.03].

Java 17 coverage and SBOM passed 840 tests with 512 stress seeds. Java 21 passed 64 focused tests. Checks include ties, third-speaker fallback, linked lists, immutable lists, preservation of caller order, zero duration and `Long.MAX_VALUE`.

## Evaluating as a conversation grows

[Evaluating as a conversation grows](performance-audit.md#evaluating-as-a-conversation-grows) separates speaker presence from the denominator needed for a ratio. Across 192 JMH forks, growing to 256 reports measured 1.42× [1.39–1.45] with the three example phrases and 1.63× [1.61–1.67] with 64 phrases. The one-turn cases measured 1.01× [0.99–1.02] and 1.01× [0.99–1.02].

Java 17 coverage and SBOM passed 842 tests with 512 stress seeds. Java 21 passed 63 focused tests. Differential checks cover four capacities, repeated IDs, skipped reports, restore and loss and return of the target speaker.

## Ordered WebSocket write groups

[Ordered WebSocket writes](performance-audit.md#ordered-websocket-write-groups) keep a separate reservation per frame and seal the previous group before an interrupt acknowledgement or direct large frame. With the write deadline enabled, 64-reply completion measured 192.86 → 127.30 µs, first P99 97.12 → 106.84 µs, single-frame P99 122.48 → 122.68 µs. Four consecutive interrupts measured 95.05 → 94.17 µs through the final echo. See all 180 JVMs for the other costs.

The first Java 25 CI run exhausted a shared 20 s test timeout as the third listener started. The six scenarios now have independent time limits. Only peers that need to drain the ordered replies receive a larger socket window. The stopped-reader tests and server limits are unchanged. The rebuilt server JAR matched the measured artifact byte for byte. Java 17 coverage and SBOM passed 850 tests with 512 stress seeds. Java 21 and 25 passed 126 and 34 targeted tests respectively. The socket, ordering and clock cases include stopped readers, lost peers, byte release and reconnection.

A second Java 25 run passed all six ordering cases and exposed a reconnect race in a capacity test. Holding processor cleanup reproduced HTTP 503 after the close handshake. The test now requires 503 during cleanup, then a successful first upgrade after the admission gauge reaches zero. It passed 150 repetitions and a 40-test server subset on each of Java 17, 21 and 25.

## A single completion per WebSocket frame

[One completion per frame](performance-audit.md#a-single-completion-per-websocket-frame) keeps the reservation and Netty write result together. In timed bursts of 64 replies the incremental allocation was 14872.55 → 13563.44 B. From the original direct writes, completion measured 192.61 → 127.45 µs and first P99 measured 100.76 → 114.88 µs. The 300-process study also measures single frames, audio and interrupts.

Java 17 coverage and SBOM passed 851 tests with 512 stress seeds. Java 21 passed 138 focused tests. `WriteCompletionTest` resolves promises out of order across a reconnect with synchronous success, failure, cancellation and duplicate notifications.

## Studio socket deadlines across delayed events

A late close could hide a [Studio](studio.md) timeout. If both a pending interrupt and an `end` were overdue, a message could also report the later drain timeout. The earliest outstanding deadline now governs timers, close, error, delivery and each send. The client keeps no automatic retry queue.

The Chromium check used Google Chrome 159.0.8154.113 on macOS 26.3 arm64, Java 17.0.21.1 and a real loopback echo socket. A temporary page driver delayed the timer callback, held the outbound `end` for 15.2 s and withheld the two control messages from the UI. Both sockets closed with 1000. A at `9b5336f` reported a normal close after 15.207 s. B reported the expired interrupt after 15.207 s. Overlapping waits armed two timers in A and one in B. Normal controls and manual reconnect completed on both. Each is a single functional run with a fresh browser, without warmup or a throughput claim. The separate silent HTTP fixture reached its unmodified 120 s drain in 120.013 s and recovered the sole session slot.

Four Node tests failed before the change. All 92 now pass. Java 17 coverage and SBOM passed 851 tests with 512 stress seeds. Java 21 passed 105 focused tests. The SHA-256 of `validation/studio/waits.js`, `scripts/verify_waits.py` and `scripts/studio_browser.py` concatenated in that order is `3046285970692c7ca0ed21976861ed79554d02b04d197483bdca6d77a5d27307`.

| Side | `console.js` SHA-256 | Server JAR SHA-256 |
| --- | --- | --- |
| A | `94a805991b41557796af3b030f665a13934a31d1ad04e27defc420f0dcb68ba2` | `093ad27e466e8275daaa6fb9c67bb6e4ff4ad052763387813d2f706cc161e6c3` |
| B | `0345d0577a7ad7323dcedf6d429402e503816e14fe5cba8053351557308cc8e4` | `e560945be202d37c2f2d23885b6106e14256bf78c7ef5e4515170b7de7b3f4d9` |

```sh
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
node --test scripts/test_console.cjs
python3 scripts/verify_waits.py /path/to/chromium
python3 scripts/verify_interrupt.py /path/to/chromium
python3 scripts/verify_turn.py /path/to/chromium
python3 scripts/verify_drain.py /path/to/chromium
```

## First verified PCM frame in a burst

[First verified PCM](performance-audit.md#first-verified-pcm-frame-in-a-burst) corrects two interpretations of the original text echo and measures through the actual audio frame. The 16 kHz burst with a 10 s write budget measured 59.33 → 64.08 µs through the first PCM frame and 106.95 → 87.73 µs through the last. The 180-JVM comparison covers both write policies and text bursts up to 256 replies. It validates 368640 measured exchanges without a provider.

## Sharing a channel thread during long bursts

[Channel thread sharing](performance-audit.md#sharing-a-channel-thread-during-long-bursts) keeps the 32-frame task boundary and 16 KiB handoff limit while allowing up to eight tasks. `BurstOrderTest` interleaves markers between groups, verifies the fallback past 256, then interrupt, replacement, disconnect, reservation release and reconnect. The old implementation flushed individually after 32. Across 324 Java 17 JVMs and 786432 measured exchanges, completion for 256 text frames was 638.01 → 256.20 µs and a short request sharing that loop took 492.92 → 187.01 µs. The comparison includes stalled readers, independent loops, PCM and reset. A further 204 JVMs repeat all text and competing socket cases. Java 17 coverage and SBOM verification passed 853 tests and Java 21 passed 140 targeted tests. Recheck tail costs under the deployment mix.

## Socket timing at comparable request rates

[Socket request rate](performance-audit.md#socket-timing-at-comparable-request-rates) compares two send policies across 168 fresh JVMs and 344064 measured exchanges, holding both server artifacts fixed. With 128 replies on another loop, short P99 was 104.90 → 155.72 µs with no pacing and 468.60 → 463.91 µs with at least 1.5 ms between starts. Compare tails at the intended rate, including a stopped reader.

## Socket timing at 500 scheduled starts per second

[Scheduled starts](performance-audit.md#socket-timing-at-500-scheduled-starts-per-second) compare the same two builds over 172032 measured WebSocket exchanges. With 256 replies on another event loop, the observed rate was 500.09 → 500.21 pairs/s, with 1 → 0 skipped starts. Short P99 was 149.36 → 136.59 µs. With a shared loop it was 681.21 → 249.50 µs. Keep the rate and the client waiting policy with these results. The active wait is only in the measurement client.

## Deadlines between processor calls

[Checks between stages](performance-audit.md#deadlines-between-processor-calls) stop the next processor or hook after drain or reset expiry even with a delayed timer. Five regressions now cover stage entry, callbacks and reconnect. Java 17 coverage and SBOM passed 858 tests with 512 stress seeds. Java 21 passed 195 focused tests. Across 180 fresh JVMs, 18432 new connections, 245760 interrupt exchanges and 49152 text bursts, sixteen-stage reset completion took 61.08 → 61.21 µs. This cannot revoke plugin work that already started.

## One alarm per pending flush

[Write alarms](performance-audit.md#one-alarm-per-pending-flush) share one timer among pending writes from the same flush. A stopped reader with a 1 MiB write and 256 queued replies held 42 scheduled tasks instead of 258. Only the idle timer remained after reading. In 300 fresh Java 17 JVMs, the synthetic 512-write cycle used 81920.01 → 33792.01 B. Check the separate TCP controls for latency costs. Java 17 coverage and SBOM passed 863 tests, Java 21 passed 150 focused tests. The write limit and force-close interval are unchanged.

## Ownership before decoration

[Processor ownership](performance-audit.md#ownership-before-decoration) now covers repeated echo stages, preflight and session assembly. Duplicate raw instances fail before wrapping and close once. Java 17 coverage and SBOM passed 867 tests with 512 stress seeds. Java 21 passed 164 focused tests and Java 25 passed 13. The comparison used 192 fresh JVMs. After 512 warmups, sixteen-stage loopback setup took 315.65 → 313.58 µs. The server does not track instances across sessions.

## Offline examples over WebSocket

The [offline WebSocket matrix](performance-audit.md#offline-examples-over-websocket) compares unchanged example YAML files across 120 fresh JVMs and 466,944 measured exchanges. Image turnaround improved 2.22×. In the longer run, interruption through replacement PCM improved 1.08× and 256-turn evaluation improved 2.03×. The first transcript was 4.31 µs slower and evaluation used 12% more combined CPU. Isolate first-reply scheduling separately.

## When the transcript reply arrives

The [transcript timing check](performance-audit.md#when-the-transcript-reply-arrives) repeats the same three replies over 983,040 exchanges. With 4096 warmups, sending both messages before reading adds 4.78 µs to the first response in B compared with A. Waiting for the transcript first gives parity. With 16384 warmups both first replies improve 3% and full turnaround improves 2.27× and 1.80× respectively. Session CPU drops across all four comparisons. Keep process CPU and compilation time separate.

## Voice from microphone packets to synthesized PCM

The [five-stage microphone-to-PCM check](performance-audit.md#voice-from-microphone-packets-to-synthesized-pcm) uses 60 Java 17 JVMs, two real server revisions and local synthetic HTTP peers. With 5 s of paced audio the optional 20 ms frames improve time to first verified PCM 131.43× on the same build, with similar total duration and 86% higher combined CPU. Adding 120 ms and 180 ms upstream waits lowers that ratio to 14.93×. Check recording stop and playback separately.

## Processing the next utterance during speech synthesis

With [ordered speech](performance-audit.md#processing-the-next-utterance-during-speech-synthesis), the second utterance can reach ASR during a held first synthesis. Reset joins the old worker, saturation fails explicitly and both example configurations pass the cancellation and recovery cases. Across 84 fresh JVMs the five-second pair improves time to second upload validation 122.53× on one build. End-to-end completion of both replies remains near 10 s. Check packet gaps during upstream calls next. Java 17 coverage and SBOM passed 878 tests with 512 stress seeds. Java 21 passed 120 targeted tests.

## Audio delivery during the next provider request

[Audio delivery during the next provider request](performance-audit.md#audio-delivery-during-the-next-provider-request) adds separate optional queues for recognition and chat. Four timeout reproductions cover both voice configurations. A delayed drain check also prevents the next queued HTTP request after expiry. In 96 fresh JVMs a delayed second request moved the previous reply’s second audio packet from roughly 5.06 s to 69–72 ms. Both replies still took 6.07 s. Immediate replies averaged 2.63 ms with either queue choice. Java 17 coverage and SBOM passed 892 tests with 512 stress seeds. Java 21 and 25 passed 191 and 65 targeted tests.

## Waiting for a provider worker

[Waiting for a provider worker](performance-audit.md#waiting-for-a-provider-worker) adds optional `providerQueueTimeoutMillis` for ordered HTTP queues. In both voice examples the blocked boundary can expire and the session slot can be reused while the old peer is still held. Delayed timers, the failure notification race, cancellation and rejection are covered. In 60 JVMs a successful burst went from 2.59 to 2.61 ms with the clock enabled. Java 17 coverage and SBOM passed 902 tests with 512 stress seeds. Java 21 passed 180 targeted tests.

## Playing the last reply after END

[Final reply playback](performance-audit.md#playing-the-last-reply-after-end) fixes four early stops. All 12 Chrome checks on Java 17, 21 and 25 verified the last 120000 samples and bounded cleanup. Normal completion, lost events, reconnect and explicit cancellation are covered by the 97 page tests. Java 17 coverage and SBOM passed 902 tests with 512 stress seeds. Java 21 passed 129 targeted tests.

## Speech before the final chat delta

[Speech before the final chat delta](performance-audit.md#speech-before-the-final-chat-delta) optionally splits off one literal prefix per turn. The default waits for the boundary. A rejected text delivery now clears unspoken data even on direct processor reuse. Interruptions retain the PCM cursor. In 84 fresh JVMs the first packet arrived 848.14× earlier with a synthetic five-second pause, while a 120 ms cost per request with no pause raised completion from 139.82 to 272.77 ms. Java 17 coverage and SBOM passed 913 tests with 512 stress seeds. Java 21 passed 191 targeted tests.

## Choosing a voice example

Added an optional interactive voice example and exercised backlog, interrupt, timeout and recovery over a real socket. The [configuration comparison](performance-audit.md#choosing-a-voice-example) measures 5022.31 → 37.00 ms to first PCM during a five-second stream and 5025.42 → 42.56 ms to receipt of the second upload. Budget for the extra CPU and outstanding frames. Timing a browser and a provider that withholds PCM remain separate checks. Java 17 coverage and SBOM passed 917 tests with 512 stress seeds. Java 21 passed 156 targeted tests.

## Distinguishing provider timeouts

[Distinguishing provider timeouts](performance-audit.md#distinguishing-provider-timeouts) preserves the earlier expiry even when the fixed body timer has already closed the stream. The public scrape separates five transport phases from five provider phases without inspecting text. Across 96 JMH forks, 128 chat deltas with comments measured 1.01× [1.00–1.02] on successful calls. The largest increase in mean time was 3.0% for `chat-1024`.

Java 17 coverage and SBOM passed 921 tests with 512 stress seeds. Java 21 passed 138 targeted tests, including interrupted requests, ordinary close, status codes, stalled peers and readmission.

## One alarm per provider queue

[One alarm per provider queue](performance-audit.md#one-alarm-per-provider-queue) reduces 512 pending timers to one in a held session while preserving independent start deadlines. Across 108 JMH forks, delivery of 1024 queued frames measured 1.79× [1.77–1.82], allocating 305 → 177 KiB/op.

Java 17 coverage and SBOM passed 925 tests with 512 stress seeds. Java 21 passed 128 focused tests. All four streaming scenarios also passed on Java 17 with the example timeouts.

## Waiting for a complete speech packet

[Speech packet timeout](performance-audit.md#waiting-for-a-complete-speech-packet) extends `contentIdleTimeoutMillis` to chunked `openai-speech`. The default remains `0`. The streaming example uses 12000 ms. Full packets renew this wait. Partial bytes do not. Java 17 coverage and SBOM passed 932 tests with 512 stress seeds. Java 21 passed 172 focused tests and Java 25 passed 36. The full example timers ran on Java 17 and 25. The disabled/enabled ratios in 108 JMH forks were 1.00 [0.99–1.00] at 48000 bytes and 0.98 [0.96–1.00] at 240002 bytes with byte idle enabled.

## Parsing short chat events within one response

[Short chat event parsing](performance-audit.md#parsing-short-chat-events-within-one-response) reuses parser state within a single HTTP response. With 128 deltas, 1.17× in the decoder became 1.04× over loopback HTTP, with 47.2% less allocation on the latter path. One-delta requests and large events saw no consistent speedup. Java 25 passed 139 focused tests. Checks cover 2000 adjacent events, 2000 mutated objects, truncated fields, duplicate keys and a peer holding the connection open.

Java 17 CI exposed a test ordering race in `QueueDeadlineTest`. Its blocker could still be queued during the assertion that the first active call had no waiting alarm. Submitting the blocker after that assertion preserves the entire delayed-start test. Holding the timer thread through the first check reproduced the original failure. The same local delay passed 20 times on each of Java 17, 21 and 25 after the change.

Java 17 coverage and SBOM passed 936 tests and 512 stress seeds. Java 21 passed 139 focused tests.

## Studio voice through the browser

[Studio browser voice](performance-audit.md#studio-voice-through-the-browser) separates delivery mode from browser scheduling. For paced five-second synthetic speech the delay between first audio arrival and scheduling averaged 8.12 → 0.16 ms with the same 20 ms chunks. Both new layout and row-retention tests failed before the change. All 99 Node checks passed, along with the interrupt, turn, playback and capture browser checks. Java 17 coverage and SBOM verification ran 936 tests and Java 21 ran 114 selected tests.

## Following a burst in the Studio log

[Studio log scrolling](performance-audit.md#following-a-burst-in-the-studio-log) during a 250-message PCM burst went from 256.00 to 4.00 height reads on average. From clicking stop to checking the log tail, the three paired block ratios averaged 2.17 [2.15–2.19]×. Include paced delivery as a control and keep rows and counters synchronous. All 101 Node checks and the Chromium playback, interrupt, capture and paired-send checks passed. Java 17 coverage and SBOM verification ran 936 tests. Java 21 ran 114 targeted checks.

## Initial playback lead for timed turns

[Timed playback](performance-audit.md#initial-playback-lead-for-timed-turns) traded a fixed 8 ms of initial lead for fewer scheduling gaps in paced local trials. Turns with a gap changed from 10/12 to 2/12. See the planned starts and completion times alongside this result. The browser checks cover the 15 s boundary, interruption, suspended contexts, unpositioned input and already queued turns. All 104 Node checks and the Chromium playback, interrupt, capture and paired-send checks passed. Java 17 coverage and SBOM verification ran 936 tests. Java 21 ran 114 targeted checks.

## Decoding PCM for Studio playback

The [playback decoder](performance-audit.md#decoding-pcm-for-studio-playback) retains decoded parts within the existing bounds and writes each sample once. Paired Chromium trials measured 2.27× for one 20 ms packet and 2.24× for a five-second burst. With native decoding hidden, the same cases measured 1.44× and 1.34×. The full paced trial showed little start time difference. The previous version failed two checks for native decoding. All 107 Node tests and the browser playback, capture, interrupt and send checks passed. Java 17 coverage and SBOM verification passed 936 tests and 512 stress seeds. Java 21 passed 114 targeted checks.

## From recording stop to playback

[Chrome playback timing](performance-audit.md#from-recording-stop-to-playback) compares both examples end to end with synthetic HTTP peers and a muted browser. On one Studio build from `7aedcfd`, the first native scheduling call moved from 5028.41 to 41.22 ms. Estimated first playback including the scheduled lead moved from 5028.41 to 49.22 ms. The last buffer ended after 10029.40 and 5047.01 ms. In the interactive example 1 of 12 measured turns had a positive gap in the scheduled timeline. With the five-second wait before any PCM, estimated starts were 5037.25 and 5033.27 ms. Five Python checks for the voice fixture passed with 107 Studio tests. Saved comparisons were validated again.

## HTTP delivery and speech packet duration

[PCM timing](performance-audit.md#http-delivery-and-speech-packet-duration) covers 36 fresh browser and server pairs. Going from 20 ms to 10 ms advanced planned playback by 10.51 ms with 10 ms HTTP writes and had no consistent benefit with 40 ms writes. The shorter setting doubles the WebSocket message count. Keep 20 ms in the interactive example and check the target service before tuning. All 7 browser fixture checks and 107 Node tests passed. All four clean close checks played 120000 samples. Earlier browser results were validated again.

## Buffering microphone packets

[Buffering microphone packets](performance-audit.md#buffering-microphone-packets) on the session worker when recognition is idle allows 500 packets through a one-slot provider queue. An active or waiting call retains FIFO order and its original deadline. Across 84 JMH JVMs the 500-packet timed batch measured 2.11× [2.09–2.14]. Across 36 socket JVMs the 500-packet turn measured 0.94×, allocating 5842.52 → 5715.65 KiB per turn. With 512 waiting slots on both sides, 24 additional loopback JVMs measured 0.95× with six writes per frame and 1.02× with one buffered write.

Java 17 passed 941 tests with coverage, SBOM and 512 stress seeds. Java 21 and 25 passed 127 and 84 focused tests.

## Cancelling a batch of asynchronous operations

[Cancelling a batch of asynchronous operations](performance-audit.md#cancelling-a-batch-of-asynchronous-operations) now takes the session lock twice per nonempty batch during release. Across 72 JMH forks the complete cycle with 512 and 1024 live handles measured 1.00× [1.00–1.01] and 1.09× [1.05–1.13]. Mean time increased most with 64 live handles, by 5.2%.

Java 17 passed 943 tests with coverage, SBOM and 512 stress seeds. Java 21 and 25 passed 177 and 105 focused tests.

## Storing session continuations

[Continuation storage](performance-audit.md#storing-session-continuations) removes a wrapper per continuation. At 512 outputs per async call the worker burst used 12388.4 → 104.4 B/op (118.7×), with a time ratio of 1.06× [1.05–1.06]. The initial mixed-burst regression of 15.3% fell to 0.1% in a full rerun using separate read and write positions. A single worker emission remained 1.2% slower. With 384 timed writers throughput ratios were 1.01×, 1.00× and 1.02× on the three JDKs. Java 17 coverage and SBOM passed 945 tests with 512 stress seeds. Java 21 and 25 passed 181 and 181 focused checks. The comparison includes 108 JMH forks and 216 admission JVMs.

## Reading short transcripts

[Short transcripts](performance-audit.md#reading-short-transcripts) use three exact layouts with full codec fallback. In 144 JMH forks the five matching cases were 3.12–4.60× faster. Checking the final field reduced the extra-field penalty from 22.8% to 3.4%. Across 983040 local socket exchanges, allocation fell by about 2 KiB each. The long back-to-back run rose from 60.77 to 61.61 µs per exchange. Keep both socket schedules and monitor the first-reply P99 when sharing these checks with audio. Java 17 coverage and SBOM passed 951 tests with 512 stress seeds. Java 21 and 25 passed 167 and 38 focused tests.

## Checking a live callback for cancellation

[Live cancellation checks](performance-audit.md#checking-a-live-callback-for-cancellation) reuse the generation fence. For 512 frames checked before each emission, the session worker measured 1.18× [1.17–1.19] and the external caller 1.50× [1.40–1.66]. The largest increase in mean time was 0.4% for callback-512.

Java 17 coverage and SBOM verification passed 951 tests with 512 stress seeds. Java 21 and 25 passed 181 and 181 targeted checks. With `-Dominicat.stress.seeds=32768`, `AsyncRaceStressTest` also exercised 33554432 operations per runtime across bare and enveloped input.

## Keeping a parked session alive

[Active callbacks](performance-audit.md#keeping-a-parked-session-alive) now retain their session until completion or invalidation. The regression test with thread tracking disabled failed on both Java 21 and 25 before the fix. Both now deliver all 64 replies and release the sessions while the callbacks remain reachable. In 132 fresh JVMs, both 512-callback completion orders changed by less than 0.5%. Checked external emission of 512 frames took 46.89 → 43.02 µs.

Java 17 coverage and SBOM passed 952 tests with 512 stress seeds. Java 21 and 25 passed 182 and 182 focused checks. Each of the three runtimes also passed 32768 seeds with 33554432 callback and lifecycle operations.

## Reading PCM metadata

[Reading PCM metadata](performance-audit.md#reading-pcm-metadata) shares a bounded field reader between the two supported short layouts. A 640-byte positioned packet measured 2.07× [2.03–2.09] and 4512 → 2656 B/op. Full 500-packet turns measured 1.00× with 5718.48 → 4856.34 KiB for all peers combined. A second full run saved about 858 KiB at 500 packets and took 1.5% longer. Check timing with the actual packet mix.

Java 17 passed 956 tests with coverage, SBOM and 512 stress seeds. Java 21 and 25 passed 178 and 89 focused tests. All 156 JMH forks and 216 socket processes checked their outputs.

## Resetting a full session queue

[Resetting a full session queue](performance-audit.md#resetting-a-full-session-queue) bounds clearing work and releases oversized backing arrays. At one million pending frames versus `fbfa5b0`, interrupt return measured 148.42×, 136.68× and 124.02× on Java 17, 21 and 25. Replacement delivery measured 34.30×, 22.82× and 27.45×. At 256 frames delivery measured 1.06–1.16×. See whole-cycle regressions and the rejected contiguous implementation before changing capacity. Java 17 passed 961 tests with coverage, SBOM and 512 stress seeds. Java 21 and 25 passed 187 and 187 focused tests. The archive covers 144 JMH forks and 648 reset processes including the rejected alternative.

## Storage after session completion

[Session storage](performance-audit.md#storage-after-session-completion) now returns frame and stage storage to zero slots before notifying the caller. `RetiredSessionStorageTest` checks this in the completion callback. All 288 lifetime processes confirmed the expected slot counts, including one million reference and one million stage slots after graceful drain. See the [worker launch checks](#releasing-the-worker-launch-arguments) for virtual thread reachability. Java 17 coverage and SBOM passed 965 tests with 512 stress seeds. Java 21 and 25 passed 191 and 191 focused checks.

## Releasing the worker launch arguments

[Worker launch](performance-audit.md#releasing-the-worker-launch-arguments) releases the startup references held by terminated virtual threads. `SessionLaunchRetentionTest` checked both roots across 60 groups of 64. `EndpointRetentionTest` reproduced retention of a real closed handler on Java 21 before the fix. In 72 JVMs the change in caller allocation was under 3 B per open for both launch modes. Java 17 coverage and SBOM passed 967 tests with 512 stress seeds. Java 21 and 25 passed 204 and 204 focused checks.

## Cancelling a generation of callbacks

[Cancelling a generation of callbacks](performance-audit.md#cancelling-a-generation-of-callbacks) removes the per-handle walk from the interrupt caller. Ordered cleanup still runs before the worker can start replacement work. One million callbacks with actions yield incremental speedups of 598.94–671.06× for the interrupt caller and 3.02–3.28× for receipt of the next reply across Java 17, 21 and 25. Against `fbfa5b0` these ranges are 992.07–1030.91× and 7.40–7.76×. Completing the first non-tail action in the table can cost more, including FIFO completion. Measure the index allocation, the first hole and steady retirement separately.

Java 17 coverage and SBOM passed 987 tests and 512 stress seeds. Java 21 and 25 passed 218 and 218 focused tests respectively. Each JDK also passed 32768 callback stress seeds and 33554432 operations. The first draft failed the nested order test. The corrected implementation also covers publication during concurrent completion, registration after invalidation, repeated interruption, slot reuse, release failures, retirement after GC and parked virtual workers with thread tracking disabled.

## Reusing callback slots in registration order

[Reusing callback slots in registration order](performance-audit.md#reusing-callback-slots-in-registration-order) covers growth after a wrap, middle removals, slot reuse and interrupted recovery. At 65536 callbacks with half replaced, Java 17 loopback replies improved 1.25×. Acknowledgement P99 rose 282.81 → 311.29 µs. At 1000000 pending callbacks the incremental median reply was nearly unchanged across three JDKs. A single early completion and its subsequent recovery both improved. The long Java 25 control at 256 callbacks shows a slower reply. Measure both milestones under the intended callback mix.

Java 17 passed 991 tests under coverage and SBOM with 512 seeds. Java 21 and 25 passed 222 and 222 targeted tests. Each JDK also passed 32768 seeds with 33554432 callback operations.

## Locating the end of inline media

[Inline media](performance-audit.md#locating-the-end-of-inline-media) checks escapes and the closing quote together on contiguous buffers. Across 204 JVMs both 640-byte PCM layouts reached 1.15× and 64 KiB images reached 1.30×. Two runs with 786432 verified WebSocket exchanges put images at 1.03× on average and short audio near parity. Watch the extra 32–41 B on small packets before adding more per-frame state. Java 17 passed 995 coverage and SBOM tests with 512 stress seeds. Java 21 and 25 passed 185 and 185 focused checks. Each runtime also ran 65536 seeded codec comparisons.

## Repeated evidence in one report

[Repeated evidence](performance-audit.md#repeated-evidence-in-one-report) is scoped to one output message. The one-byte Chinese overrun measured 10.84×. Across 172032 WebSocket exchanges, 64 overlapping rules measured 2.17× through the returned boundary. Separate matches measured 1.03× [0.97–1.09]. A final-item mismatch was 1.5% slower to encode. Late rejection still reserves the destination buffer. Java 17 passed 998 tests under coverage and SBOM with 512 seeds. Java 21 and 25 passed 202 and 202 targeted tests. Each JDK checked 32768 seeded reports at the exact byte limit and one byte below.

## The entry to a direct pipeline

[Direct entry](performance-audit.md#the-entry-to-a-direct-pipeline) defers binding until a nonempty pipeline receives a direct call. Four-stage construction measured 1.37× [1.31–1.44] at 288 → 128 B/op. Building and dispatching once measured 1.19× [1.11–1.34]. Opening a session saved 176 bytes on the caller, with no clear change through worker exit. Java 17 passed 999 tests with coverage, SBOM and 512 seeds. Java 21 and 25 passed 220 and 220 focused tests.

## Ready queue

### Temporal and annotation semantics

The [temporal contract proposal](temporal-annotations.md) defines optional behavior profiles. Minimal T1a source/range/version references and its immutable import/export fixture are now [implemented](media-references.md); the following profiles remain planned capabilities. Choose work from the concrete integration being enabled; existing raw-frame pipelines need none of these profiles. I1 remains independently executable, and basic subject-only T2 is the next small temporal-data increment when required.

| Profile | Increment | Acceptance boundary |
| --- | --- | --- |
| T2 basic | Independent, versioned annotation data | Subject-only annotations need no media timeline; range targets use only the required T1a subset. Test dimensions/values, scoped targets, schema and payload limits. Grouped ranges and mutation are separately declared behaviors, not baseline prerequisites. |
| T1b editing | Optional local segment changes | Requires the reference subset used by its edit fixture. Test bounded atomic range adjustment/split/merge and exact expected revisions; reject conflicts before state changes. Read-only annotation import must not wait for this reducer. |
| T3 projection | Optional evidence dependencies and result lifecycle | Use only adapter-owned bounded dependencies and explicit impact policy. Keep current pointer, validity and evidence availability separate. No invalidation from cache eviction, global graph, automatic scheduler or rollback claim for external effects. |

Establish the smallest in-process fixture first. These profiles are not one compulsory dependency chain: I1 is independent, subject-only T2 bypasses temporal profiles, and read-only range T2 does not require T1b/T3. The shipped T1a binary adapter is separate from the proposed I2 OminiCat wire profile; other project/file codecs remain independent. Add I3 resume binding to the versions actually used. A behavior probe certifies only the advertised profile. Match quality metrics to the algorithm's declared claims and measure optional representation/reducer costs separately from kernel dispatch.

### Integration compatibility

The [cross-project contract proposal](integration-contracts.md) defines supporting integration increments and three fixture families. I1a bounded capability declarations, configuration-specific lookup and explicit requirement checks are implemented; see the [capability guide](plugin-capabilities.md). Remaining I1, I2/I3 and the three broader fixture families are still planned. Prioritize one bounded item at a time; retain Java 17 and the existing default API/protocol behavior.

| Order | Increment | Acceptance boundary |
| --- | --- | --- |
| I1a | Optional declarations and explicit requirement checks, implemented slice | Preserve old plugin binaries; query without calling `ProcessorFactory.create`; built-in descriptions do not resolve credentials or use the network. Keep immutable, bounded, configuration-specific declarations; reject unknown and unsupported separately and distinguish utterance finals from pre-boundary partials. No default configuration, wire or Studio changes. |
| Remaining I1 | Rich descriptions and broader compatibility fixtures | Option schemas, formats, media/time contracts and streaming/replay/aggregation baselines remain planned. Test declarations against local behavior probes; I2/I3 extend them as their contracts ship. |
| I2 | Opt-in namespaced result schemas and provenance | Preserve default wire fixtures; distinguish same-named frame classes; reject duplicate/unsupported schema registrations; retain evidence time units, causal IDs and window scope. Explicit subject mapping must distinguish equal local keys across applications. Measure codec cost separately. |
| I3 | External run manifest and checkpoint binding | Reject mismatched input/definition contents on resume before state changes; allow new-policy reevaluation as a new run. Sink failure must not advance the cursor. Storage and durable effects remain external. |

### Performance evidence

The [controlled Java mechanism experiments](../comparison/mechanism-protocol.md) now have [Ubuntu / Java 17 evidence](../reports/mechanisms/java17-2026-11-02/README.md): four fixed-stage public-API/handoff cells and two standalone Exchange-copy cells, without changing production scheduling. Exact result/thread/failure oracles, twelve fresh benchmark JVMs and five separate allowlisted JFR diagnostics establish the declared scope. Component costs must not be summed into an attribution of the earlier SEDA gap; 1/16-stage, saturated-load and media experiments remain separate work.

The [direct-invocation state experiment](../comparison/direct-state-protocol.md) now has [complete Ubuntu / Java 17 evidence](../reports/performance-audit/direct-state-2026-11-02/README.md). After two retained attempts missed or did not consistently meet the preregistered targets, the accepted prototype prebinds immutable successors at pipeline assembly and retains only three references per direct invocation. Over 84 fresh benchmark JVMs, the four-stage raw case reduced allocation from 352 to 256 B/op (27.27%) and time by 20.09% using the mean of three paired block ratios; the envelope case reduced allocation/time by 8.39%/3.57%. Every changed direct case met the original block-level targets. Separate warmed-JVM construction probes expose approximately +136 B per pipeline and +32 B for construction plus its first direct call. Session/async dispatch and media constructors remain unchanged; non-async session-only pipelines still pay plan setup. This direct-only result does not complete the broader session/async prerequisites below. Nine lifecycle regressions pass on both core revisions; full Java 17 verification passes 390 tests and 512 stress seeds. Publication still requires the current PR's normal protected-main gates.

The [deep performance audit](performance-audit.md) verified a bounded prompt metrics/history optimization with paired Ubuntu measurements. Exact outputs and runtime origins passed the complete omitted/full/truncated history matrix. Other source-confirmed candidates remain hypotheses requiring their own workloads.

Continue these measurement increments alongside the integration work when their workload is needed to assess a change. Allocation experiments depend on the relevant baselines rather than preceding them.

| Order | Increment | Evidence and scope | Acceptance |
| --- | --- | --- | --- |
| 1 | Async continuation and envelope cost | **Implemented as [`AsyncContinuationProbe`](../ominicat-benchmarks/src/main/java/io/ominicat/benchmarks/AsyncContinuationProbe.java)**: bounded external-callback scenarios `raw-async-4` / `envelope-async-4` over a real capacity-one session, one request outstanding, exact nonce/causation/timing oracles, drained executor/session accounting (an async re-emission settles two accepted/processed items) and worker-join teardown. Runtime contracts unchanged. Remaining work: paired Linux collection with GC/B/op evidence. | Oracle, single-in-flight and resource-drain checks are enforced in [probe tests](../ominicat-benchmarks/src/test/java/io/ominicat/benchmarks/AsyncContinuationProbeTest.java); smoke timings on one macOS JVM (not evidence): raw ≈8.3 µs, envelope ≈9.2 µs. Publish Java 17 paired measurements with ≥2 forks, source hashes and timer boundaries before drawing conclusions. |
| 2 | Media snapshot and dispatch cost | **Implemented as [`MediaCostProbe`](../ominicat-benchmarks/src/main/java/io/ominicat/benchmarks/MediaCostProbe.java)**: construction (defensive snapshot) measured separately from four-stage pass-through dispatch of prebuilt immutable frames; pcm-640, pcm-3840, image-64k, image-1m payloads with reused mutated sources against constant folding and exact snapshot/read-only oracles inside timing. Remaining work: paired Linux collection. | Snapshot semantics, source-mutation isolation and dispatch identity are enforced in [probe tests](../ominicat-benchmarks/src/test/java/io/ominicat/benchmarks/MediaCostProbeTest.java); smoke on one macOS JVM (not evidence): construct 0.8–40 µs scaling with payload, dispatch 0.02–0.04 µs. Publish exact payload-bound time/throughput, B/op and GC from Java 17 paired runs; no codec/model/real-time capacity claim. |
| 3 | Reduce synchronous invocation allocation, if justified | **Prototype implemented**: `SessionInvocation` merges the per-stage `SynchronousSink` plus captured lambda into one object on both session dispatch paths, keeping thread guards, retirement, generation fences and terminal checks. Local macOS smoke (not evidence): raw-session-4 487.9 → 343.8 B/op (−29.5%), stages 1/16 also reduced; 419 tests and 512 seeds pass. Paired Linux evidence: [Ubuntu run 44932115058](../reports/performance-audit/session-state-2026-11-22/README.md) observed **uncertain** — every session allocation/time target met in every block (primary raw-session-4 allocation 0.7027/0.7027/0.7568, −27.9% mean), while two unchanged direct controls showed single-block time spikes (≤1.107) on ~29 ns measurements with allocation ratio exactly 1.000000, i.e. shared-runner noise on byte-identical code. Complete archive with all 84 raw cells is preserved; a quieter-host re-run may upgrade the decision. | Target at least 10% less allocation, with no throughput or mean round-trip regression exceeding 5% and measurement uncertainty on a controlled host. Pass 17/21/25 verification and 512 stress seeds, including stale sink, wrong thread, close and reference-release tests. No sink pooling/reactivation or public API changes. If the target is missed, publish the experiment conclusion and keep the runtime unchanged. |

## Conditional queue

| Item | Dependency | Acceptance |
| --- | --- | --- |
| Live compatible-provider trial | Explicit endpoint, selected model and credential environment-variable name supplied by the operator. Local protocol fixtures are already available and do not satisfy this dependency. | Bounded opt-in calls; verify streamed content, cancellation before peer EOF/deadline, error handling and slot/resource drain. Publish only sanitized evidence with service/runtime/source context. Record actual failures and supported capabilities. |
| Further transport or provider optimization | A reproducible regression, profile hotspot or workload gap in current evidence. | Define workload, resource budget and failure injection before changing runtime behavior. Re-run relevant integration tests and attach evidence tied to the changed artifact. |
| Resource-budget consolidation | Evidence that the documented per-layer limits cannot express a required integration budget. Parameter duplication alone is insufficient. | Model media copies, queues/branches/outlets, native/JVM overhead and plugin limits; validate contradictions and drain with a defined workload. Keep identity, tenant quotas, billing and distributed admission in applications/edge services. |
| Provider-independent audio preprocessing | A representative target corpus and explicit quality/latency goals for a reusable media plugin. RMS energy detection alone does not satisfy noise suppression. | Declare PCM formats, per-track continuity/state, streaming scope, reset/cancellation and CPU/buffer limits. Evaluate filtering/suppression and downstream recognition quality separately from kernel throughput; do not infer attribution from energy alone. |
| Transport-neutral operation-event adapter | Repeated need to instrument embedded, worker and transport-driven operations through one reusable adapter. | Bound versioned event payloads and delivery, preserve causation/target references and test failure at the declared commit point. Avoid coupling the common event contract to an HTTP-controller interceptor; authorization, retention and durable audit guarantees stay with the application/store. |

## Completed increments

| Increment | Result | Evidence |
| --- | --- | --- |
| Voice-service deployment YAML | A concrete gateway/conversation Compose topology and runtime pipeline wire separate operator-supplied ASR, LLM and TTS endpoints, models, credentials and limits. Bilingual README excerpts and a service guide map processing responsibilities to those files. Production TLS/identity, actual provider compatibility, capacity and recovery remain operator/application work. | [Service guide](voice-service-deployment.md), [published YAML](../deploy/voice-assistant/runtime.yaml), [three-service WebSocket fixture](../ominicat-server/src/test/java/io/ominicat/server/VoiceServiceDeploymentTest.java), [gateway probe](../scripts/check_voice_gateway.py). Java 17 coverage/SBOM verification passes 391 tests and 512 stress seeds; Compose configuration is validated and the required container job checks gateway startup, authentication and WebSocket upgrade. Fixtures make no live-provider claim. |
| README deployment architecture | Documents embedded, single-instance and multi-instance deployment with a bilingual static topology and container commands. Source review confirms process-local sessions and Studio views, shared-token/proxy boundaries, liveness-only health, application-owned persistence/recovery and cooperative shutdown. Target-workload sizing, application readiness and recovery remain deployment-specific work. | [Deployment guide](../README.md#deployment-architecture), [diagram source](../scripts/render_architecture.py); Java 17 coverage/SBOM verification passes 390 tests and 512 stress seeds. Packaged-server probes verify public health and authenticated metrics/runtime/activity. Documentation freshness, links and previews are checked; all five protected-main checks remain required at the PR head. |
| Direct-invocation topology and lifetime state | Immutable prebound successors and fresh three-reference invocation guards reduce measured direct-path allocation while retaining terminal, failure, thread, retirement and graph-release behavior. Seven paired scenarios, separate construction probes and CPU/allocation/GC diagnostics preserve both earlier unsuccessful attempts and the setup tradeoff. | [PR #38](https://github.com/g5n-dev/ominicat/pull/38), [results and immutable evidence](../reports/performance-audit/direct-state-2026-11-02/README.md), [preregistered protocol](../comparison/direct-state-protocol.md), [lifecycle regressions](../ominicat-core/src/test/java/io/ominicat/core/DirectInvocationLifecycleTest.java) |
| Controlled Java mechanism verification | Runnable real-API, common-handoff and prepared correlated-copy probes; two fresh forks per cell, complete time/allocation/process-CPU observations and separate CPU/allocation/GC profiles on Ubuntu. Preserved earlier complete measurements and diagnostic failure/cancellation history; no production runtime change or additive SEDA attribution. | [PR #37](https://github.com/g5n-dev/ominicat/pull/37), [results and immutable evidence](../reports/mechanisms/java17-2026-11-02/README.md), [protocol](../comparison/mechanism-protocol.md), [failure controls](../comparison/mechanisms/src/test/java/io/ominicat/mechanisms/PathHarnessTest.java) |
| Locking and lifecycle architecture | English/Chinese lock-scope tables, actual session state transitions, callback/reference ownership, HTTP response cleanup and the separate server admission gate. Two localized SVG plates with static previews expose the boundaries; generated-source freshness is checked in CI. Runtime behavior and recorded performance evidence are unchanged. | [PR #35](https://github.com/g5n-dev/ominicat/pull/35), [lock and lifecycle guide](architecture.md#locking-and-callback-boundaries), [source and executable evidence](architecture.md#source-and-executable-evidence), [deterministic renderer](../scripts/render_architecture.py) |
| Unicode-safe evidence excerpts | Cropping no longer splits a valid supplementary character at either edge. Content remains within the original 180 UTF-16 units plus at most two ellipses; metadata, rule results and default wire shape remain intact. | [PR #34](https://github.com/g5n-dev/ominicat/pull/34), [boundary and independent-oracle regressions](../ominicat-conversation/src/test/java/io/ominicat/conversation/EvidenceUnicodeTest.java), [evaluation / strict UTF-8 / JSON regressions](../ominicat-server/src/test/java/io/ominicat/server/EvidenceUnicodeWireTest.java) |
| I1a optional plugin capability declarations | Bounded immutable descriptions, configuration-specific lookup and explicit capability requirements; old factory methods and default creation remain intact. Built-in transcription separately declares utterance-final support and pre-boundary-partial non-support; declarations remain separate from behavior evidence, without a verified flag. Broader I1/I2/I3 remain planned. | [PR #33](https://github.com/g5n-dev/ominicat/pull/33), [API, runnable checks and acceptance](plugin-capabilities.md), [integration boundary](integration-contracts.md) |
| Bounded prompt construction and deep performance audit | Prompt rendering skips unused evaluation metrics and excess history materialization. Paired Ubuntu/Java 17 measurements cover nine window/history cases with exact output and runtime-origin oracles; a separate full Linux kernel profile identifies the next allocation hypotheses. Public API and lifecycle behavior remain stable. | [PR #32](https://github.com/g5n-dev/ominicat/pull/32), [audit and complete results](performance-audit.md), [paired raw evidence](../reports/performance-audit/prompt-render-2026-11-01/manifest.json), [independent prompt regressions](../ominicat-conversation/src/test/java/io/ominicat/conversation/PromptTemplateOracleTest.java) |
| Complete Chinese documentation graph | All project guides, protocol, configuration/deployment, module guides and report narratives have Chinese views. Internal page and heading links stay in Chinese; all published figures have localized labels and source-bound PNG previews. Source freshness, executable examples, API literals, table numbers and navigation are checked in CI; original measurement archives remain unchanged. | [PR #31](https://github.com/g5n-dev/ominicat/pull/31), [Chinese catalog](zh-CN/index.md), [page bindings](i18n/pages.json), [figure bindings](i18n/figures.json), [navigation and evidence controls](../scripts/test_chinese_docs.py) |
| Discoverable English / Simplified Chinese READMEs | Language switching appears before the hero. The Chinese edition includes embedding, plugin packaging and lifecycle examples, with localized hero, composition and peer-path figures. Both editions retain the same Linux evidence; translation freshness and source-bound PNG checks run in CI. | [PR #30](https://github.com/g5n-dev/ominicat/pull/30), [English](../README.md), [简体中文](../README.zh-CN.md), [translation catalog](i18n/zh-CN.json), [figure localization check](../scripts/localize_readme.py) |
| Performance principles and peer execution paths | Source-backed OminiCat, Pipecat and Camel paths explain synchronous handoffs, retained lifecycle costs and native acknowledgment. A stage-count CPU figure and six ratio comparisons are derived from all 90 validated Linux processes; README explanations expose memory tradeoffs and overlapping fork ranges. No runtime or recorded benchmark numbers changed. | [PR #29](https://github.com/g5n-dev/ominicat/pull/29), [mechanisms, pinned sources and complete comparisons](performance.md#why-the-measured-paths-differ), [reproducible derivation and raw-evidence check](../scripts/render_performance_explainer.py), [derived data](assets/framework-costs.json) |
| Static documentation image previews | Both READMEs and the architecture/performance guides embed 11 shared 2× PNG previews, with links to editable SVG originals. Readers need no client-side diagram engine or SVG embedding support; Linux measurement archives remain unchanged. | [PR #27](https://github.com/g5n-dev/ominicat/pull/27), [preview exporter and source/hash/dimension/link check](../scripts/render_doc_previews.py), [regeneration guide](architecture.md#performance-evidence-and-diagram-source), required source-hygiene CI |
| HTTP/1.1 response close signaling | Responses that close their TCP connection explicitly declare `Connection: close`, including unsupported WebSocket versions. Native-socket regressions check complete response bodies and EOF; successful WebSocket upgrades retain their independent handshake path. | [PR #28](https://github.com/g5n-dev/ominicat/pull/28), [HTTP response boundary tests](../ominicat-server/src/test/java/io/ominicat/server/HttpResponseBoundaryTest.java), [shared-client runtime API checks](../ominicat-server/src/test/java/io/ominicat/server/RuntimeApiTest.java) |
| Linux-first README and architecture explanation | Both front pages present only Ubuntu/CentOS performance and Linux diagnostics. Three source-checked SVG plates explain composition, execution and independent resource limits; a deterministic generator and cost-boundary guide keep the diagrams reviewable. Numeric measurement archives are unchanged. | [PR #26](https://github.com/g5n-dev/ominicat/pull/26), [architecture](architecture.md), [performance guide](performance.md), [SVG generator](../scripts/render_architecture.py) |
| Java 17 baseline and interruptible HTTP response-body reads | Java 17 minimum with 17/21/25 verification; cancellation releases blocked local HTTP reads without waiting for peer EOF. | [PR #12](https://github.com/g5n-dev/ominicat/pull/12), [PR #14](https://github.com/g5n-dev/ominicat/pull/14), [current Java 17 validation](../reports/java17/http-cancellation/README.md) |
| Performance and profile documentation | README exposes measured throughput, allocation, CPU stacks, GC and resource drain with distinct workload scopes. | [PR #13](https://github.com/g5n-dev/ominicat/pull/13), [PR #15](https://github.com/g5n-dev/ominicat/pull/15), [kernel profiles](../reports/java17/kernel/profiles.md) |
| Complete profile export and readable figures | Explicit 64-frame capture/export, complete supplied-stack rendering, conserved hotspot summaries and GC pause timeline. Restored deeper stacks from the original Java 17 recording without replacing measurement results. Successful collection generates all figures before moving local raw exports. | [Generator regressions](../scripts/test_summarize_profiles.py), [packaging controls](../scripts/test_package_profiles.py), [restored profiles](../reports/java17/kernel/profiles.md) |
| Repeatable planning and evidence collection | A durable acceptance queue, on-demand profiling, complete-result validation, allowlisted/checksummed diagnostics and privacy-checked failure output. | [Workflow](../.github/workflows/performance.yml), [report validation](../scripts/test_report.py), [packaging controls](../scripts/test_package_profiles.py), [failure controls](../scripts/test_profile_failure.py) |
| Cross-project contract review | Source-backed separation of existing mechanisms, proposed compatibility contracts and external responsibilities, with explicit negative acceptance cases. The I1a declaration slice is implemented; remaining I1 and I2/I3 stay queued. | [Design and acceptance plan](integration-contracts.md) |
| Temporal/annotation coverage review | Separates partial transcript revision from general segment changes, rule results from independent annotations, and local reduction from external publication guarantees. Optional profile implementations remain queued. | [Semantics and acceptance plan](temporal-annotations.md) |
| Minimal-profile architecture review | Removes compulsory editing/media dependencies, qualifies cross-producer references and separates cache availability from result validity. Metrics and conformance follow the profile actually claimed. | [Optional profiles](temporal-annotations.md), repository architecture-review instructions |
| T1a immutable media references | Optional source/producer/segment-version values, explicit range/point/unknown positions, PCM per-channel units, exact supplied frame boundaries and bounded binary import/export. Twenty new tests; Java 17 full verification totals 276 tests with 512 stress seeds. No kernel source or dependency changes. | [API guide](media-references.md), [value/mapping tests](../ominicat-conversation/src/test/java/io/ominicat/conversation/reference/MediaReferenceTest.java), [I/O fixture](../ominicat-conversation/src/test/java/io/ominicat/conversation/reference/MediaReferenceIOTest.java), [verification](../reports/verification.md) |
| Studio task board and separate pipeline debugger | Task/content columns, observed stage invocations, output cards and bounded activity replay with detail drilldown; independent multimodal debugger. Connection-opt-in server observation, cursor gaps and sanitized previews; unchanged frame payloads and kernel dispatch. HTTP/WS, async cancellation, journal bounds and browser lifecycle fixtures plus resource-drain evidence. Native scroll/drag audit, visible module ports and independent column scrolling. | [Studio guide](studio.md), [runtime API tests](../ominicat-server/src/test/java/io/ominicat/server/RuntimeApiTest.java), [browser controls](../scripts/test_console.cjs), [verification](../reports/studio/README.md) |
| Reproducible cross-framework queued comparison | Same-host Java 17 / CPython 3.12 native queued W=1 paths, Pipecat 1.15.0 and Camel 4.22.2 LTS; 45 fresh processes across 1/4/16 stages, exact output/lifecycle validation, source/dependency hashes and readable throughput/latency/RSS figures. Separate instrumentation stays outside headline timings. | [PR #24](https://github.com/g5n-dev/ominicat/pull/24), [Protocol](../comparison/protocol.md), [results](../reports/comparison/java17-2026-10-31/README.md), [failure controls](../comparison/tests/test_evidence.py) |
| Automatic Linux framework performance evidence | Ubuntu 24.04 native and digest-pinned CentOS Stream 9 user space each passed 45 fresh processes plus separate JFR/cProfile diagnostics; 17,406,385 measured outputs validated. Checked distribution/source/kernel/architecture binding, CPU/libc/resource scope, real plot-export controls and immutable CI artifacts. Collection is now manually dispatched to control CI cost; five protected-main PR checks remain required. | [PR #25](https://github.com/g5n-dev/ominicat/pull/25), [successful Linux run](https://github.com/g5n-dev/ominicat/actions/runs/41222330745), [figures and source/archive provenance](../reports/comparison/README.md), [Linux failure controls](../comparison/tests/test_linux_evidence.py) |

This queue proposes work; it does not assert that an unimplemented optimization is correct or faster. Recorded headline results remain tied to their original source, workload and host until a reviewed replacement measurement exists.
