<!-- ominicat-language-nav -->
[简体中文](zh-CN/performance-audit.md) · **English**
<!-- /ominicat-language-nav -->

# Performance audit

This audit examines local framework work, excluding model and network latency. It separates source-confirmed work from measured optimization benefits. Existing numeric-frame framework comparisons do not measure prompt construction, media codecs, asynchronous providers or Studio observation.

## Verified prompt rendering increment

The original prompt path called `ConversationWindow.snapshot()` only to obtain turns. That also recomputed interval unions and per-speaker statistics. It assembled every retained history line before discarding old lines, even when a template omitted history. These costs are unnecessary for producing the same prompt.

The optimized path reads an immutable turn-only snapshot, caches the number of history placeholders, and constructs only the complete history suffix that fits the configured character budget. A template without history returns after its base-prompt limit check. Transcript retention, deduplication, error messages, interruption, UTF-16 budgets and single-pass substitution retain their existing behavior. Public evaluation snapshots still calculate their full metrics.

The [paired Linux workflow](../.github/workflows/prompt-cost.yml) uses the same [JMH probe](../ominicat-benchmarks/src/main/java/io/ominicat/benchmarks/PromptCostProbe.java) with baseline and candidate runtime JARs. Nine cases cover 32, 256 and 10,000 retained turns with omitted, full or truncated history. Setup seeds a full window outside timing; every measured operation creates a new final transcript, updates the real window, renders and checks the exact expected output. The full-string oracle is included in both timings. This is a prompt-stage cost, not kernel dispatch or end-to-end conversation latency.

One Ubuntu 24.04 / Java 17 job executes baseline → candidate → candidate → baseline sequentially: two independent JVM forks per side and case, with three one-second warmups and five one-second measurements in each fork. Every fork verifies the actual core, conversation and probe JAR hashes. The [collector](../scripts/prompt_cost.py) rejects incomplete matrices, changed raw data, mixed runtimes and settings. Hosted-runner noise remains; observed ranges are not confidence intervals or a production capacity estimate.

## Paired Linux results

The [successful comparison](https://github.com/g5n-dev/ominicat/actions/runs/41237981646) measured baseline 208b0c4 against candidate d0d63ff. The [complete raw evidence](../reports/performance-audit/prompt-render-2026-11-01/manifest.json) and [fork means / iteration ranges](../reports/performance-audit/prompt-render-2026-11-01/comparison.json) remain archived. Their source/artifact fingerprints identify that historical capture. The optimized prompt production sources remain unchanged; later kernel work changes the full core fingerprint, so this archive does not claim byte identity with the entire current runtime.

[![Prompt processing time and allocation](assets/previews/prompt-render-cost.png)](../reports/performance-audit/prompt-render-2026-11-01/costs.svg)

| Turns | History | Baseline µs/op | Optimized µs/op | Time reduction | Baseline B/op | Optimized B/op | Allocation reduction |
| ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 32 | full | 6.827 | 5.434 | 20.4% | 19544.0 | 14708.3 | 24.7% |
| 32 | none | 3.710 | 0.917 | 75.3% | 11824.0 | 2260.0 | 80.9% |
| 32 | trimmed | 4.000 | 2.231 | 44.2% | 11264.0 | 5420.1 | 51.9% |
| 256 | full | 35.470 | 30.412 | 14.3% | 110140.3 | 83785.7 | 23.9% |
| 256 | none | 13.364 | 0.847 | 93.7% | 52648.1 | 2248.0 | 95.7% |
| 256 | trimmed | 12.160 | 2.469 | 79.7% | 43404.1 | 7224.1 | 83.4% |
| 10000 | full | 1196.349 | 1016.495 | 15.0% | 4239049.0 | 2824799.8 | 33.4% |
| 10000 | none | 337.319 | 0.862 | 99.7% | 2278627.2 | 2248.1 | 99.9% |
| 10000 | trimmed | 331.202 | 13.939 | 95.8% | 1889355.0 | 85153.8 | 95.5% |

Every mean improved in this run; full-history time improvements are smaller than omitted/truncated-history gains. These are observed means, not guaranteed speedups. Full history still requires constructing and checking the complete output. Truncated history still takes an immutable turn-list snapshot, so its allocation grows with retained window size even when few lines fit. A future traversal optimization needs its own bounded ownership and equivalence tests.

## Historical Linux kernel baseline

The [Java 17 profile run](https://github.com/g5n-dev/ominicat/actions/runs/41237014639) recorded the kernel at revision 208b0c4 on Linux/amd64, Temurin 17.0.21 and four available processors. The [complete allowlisted archive](../reports/performance-audit/linux-java17-2026-11-01/report.md) binds sources, artifact hashes, JMH settings and CPU/allocation/GC figures. Three forks each used five two-second warmups and eight two-second measurements; the table retains JMH's 99.9% error estimate. Direct dispatch and session round trips are separate workloads. These historical values are not measurements of the later direct-path implementation.

| Mode | Stages | Score | JMH error | Unit | Allocation B/op |
| --- | ---: | ---: | ---: | --- | ---: |
| Direct dispatch | 1 | 59,090,636.005 | ± 1,174,249.131 | ops/s | 112.000 |
| Direct dispatch | 4 | 22,189,603.035 | ± 239,393.999 | ops/s | 328.000 |
| Direct dispatch | 16 | 5,514,447.752 | ± 21,234.574 | ops/s | 1192.001 |
| Session round trip | 1 | 23.226 | ± 1.595 | us/op | 248.042 |
| Session round trip | 4 | 22.363 | ± 1.472 | us/op | 488.033 |
| Session round trip | 16 | 23.365 | ± 1.441 | us/op | 1448.037 |

In that capture, overall allocation grows by about 72 B per added direct stage and 80 B per added session stage. This includes transformed numeric frames and invocation machinery, so it does not isolate the cost of the guards. Whole-recording allocation samples also show captured continuations and scoped sinks. These observations motivated the direct-path experiment below; they are not current per-operation allocation values or a promise of speedup. The archived report's generic shared-development-machine sentence is a template warning; the actual collector is the linked GitHub runner, whose other tenants are not observed.

That CPU recording contains 1,200 leaf samples, including 637 at LockSupport.unpark. Only 150 of those have session validity checks in their supplied stack; 302 come through the load driver's semaphore release and 77 through queue take. Counting every unpark sample as kernel validity cost would misattribute the harness. These counts cover warmup/load/sorting and are not time percentages.

[Open the complete CPU, allocation and GC figures](../reports/performance-audit/linux-java17-2026-11-01/profiles.md).

## Verified direct invocation state

The [direct-state report](../reports/performance-audit/direct-state-2026-11-02/README.md) records candidate f5454f4 against baseline c2def9d in [Ubuntu run 41401882524](https://github.com/g5n-dev/ominicat/actions/runs/41401882524). Only `Pipeline.java` changes among production core sources: immutable processor/successor topology is prebound per pipeline, while each direct stage invocation gets fresh state holding `owner`, `nextStage` and `output`, detached in `finally`. Shared lifecycle regressions run against both versions and retain thread/lifetime rejection, null handling, filtering/fan-out, nested calls, exception propagation and reference release.

The same probe JAR runs with each actual core JAR first on the classpath; loaded origins and source/artifact hashes are verified. Seven scenarios run as three ABBA blocks, including a reversed middle-block scenario order: 84 fresh Java 17 JVMs on the same Ubuntu 24.04 host, six forks per side/scenario, three 1-second warmups and five 1-second measurements per fork. Primary raw-direct-4 allocation falls from approximately **352 to 256 B/op**, or **27.27%**, with **20.09% less mean paired-block time**. Envelope-direct-4 records **8.39% less allocation** and **3.57% less time**. The [metric-reading guide](performance.md#reading-the-metrics) defines units, normalization, block ratios and uncertainty.

[![Paired direct-state time and allocation](assets/previews/direct-state-final-costs.png)](../reports/performance-audit/direct-state-2026-11-02/costs.svg)

All six direct cases meet the unchanged rules in every block: primary allocation ratio ≤0.90, direct time ratio ≤1.05 and direct allocation ratio ≤1.01. Point estimates use the arithmetic mean of three paired-block ratios; ranges are observations, not confidence intervals, and iterations are not independent forks. The source change, lifecycle checks and paired actual-JAR measurements support this combined direct-path effect, not a physical-object count, one isolated JIT mechanism or an explanation of the earlier Camel gap. The unchanged session control is reported without noise correction or a session-speedup claim. The first attempt's `targets-not-met` and second attempt's `uncertain` archives remain intact; different hosted jobs are not pooled.

There is a setup tradeoff. Separate eight-JVM diagnostics observe approximately **136 B/op more** for constructing a four-stage pipeline and **32 B/op more** for construction plus its first direct call. Both use warmed JVMs, not OS/JVM cold starts; synchronous session-only pipelines also pay for the prebound plan. Their two-fork ranges remain available and do not alter main acceptance. Do not subtract construction and steady-state probes to infer an exact amortization point or capacity. Main media cases use prebuilt immutable frames and do not measure snapshot construction or codecs. The verified slice is direct synchronous dispatch; broader session/async allocation and media construction remain separate work.

## Session admission under contention

The shared condition on `fbfa5b0` woke every waiting submitter when the worker freed a single slot. Enqueues and async completions could wake the same waiters again. In the updated [session](../ominicat-core/src/main/java/io/ominicat/core/PipelineSession.java), the worker waits for work separately from producers waiting for capacity. Generation changes wake all waiters, and the worker checks the published generation without contending for the queue lock. [Regression tests](../ominicat-core/src/test/java/io/ominicat/core/SessionAdmissionTest.java) exercise lock timeouts, interrupted callers, stale submissions, failure, close and drain.

The [fixed-work probe](../ominicat-benchmarks/src/main/java/io/ominicat/benchmarks/SessionAdmissionProbe.java) uses one session, four arithmetic stages and a closed set of concurrent producers calling `submit`. Each producer must deliver its entire sequence in order with the expected value. Each fork checks accepted and processed counts, empty queue, zero rejection, cancellation and failure, and successful cleanup. The timer spans release of the warmed writers through the last checked output and producer return. Latency includes time waiting for admission. Process CPU and total JVM thread allocation include the harness. These results apply to embedded producers sharing a session. The WebSocket event loop uses `trySubmit` and does not wait for capacity.

The [paired observations](../reports/performance-audit/session-admission-2026-12-29/paired.json) record the exact warmup and frame counts, environment, source and JAR hashes. A and B use the same probe JAR and different kernel JARs. Each case runs in three ABBA blocks with a reversed case order in the middle block, for six fresh JVMs per side. Speedup is the mean of baseline time divided by candidate time within each block. Ranges show all three block ratios. The other columns average the six fork measurements per side, including the per-fork percentiles. These are observations on a shared host without confidence bounds.

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 / 1 | 1.12× [1.06–1.19] | 12.11 → 10.92 | 11.46 → 10.67 | 419.32 → 418.66 | 12.38 → 11.62 | 77.51 → 62.40 |
| 1 / 64 | 1.35× [1.20–1.58] | 0.68 → 0.50 | 1.15 → 0.77 | 323.36 → 326.32 | 26.51 → 17.68 | 127.23 → 92.01 |
| 16 / 64 | 1.35× [1.18–1.64] | 2.99 → 2.24 | 3.23 → 2.47 | 330.97 → 356.78 | 150.76 → 121.38 | 1049.85 → 572.26 |
| 16 / 1 | 6.25× [5.89–6.65] | 95.66 → 15.55 | 85.75 → 13.67 | 810.40 → 419.77 | 142.88 → 194.60 | 35226.82 → 1027.56 |
| 128 / 1 | 26.54× [17.36–36.63] | 641.00 → 29.26 | 584.45 → 18.76 | 2940.38 → 398.87 | 1238.47 → 2660.30 | 1400156.22 → 18224.10 |
| 384 / 1 | 109.61× [96.24–124.18] | 2363.01 → 22.26 | 2576.10 → 26.83 | 7353.66 → 412.59 | 5442.53 → 7984.69 | 17639548.56 → 17103.91 |

The host was an Apple M2 Pro running macOS 26.3 and Homebrew Java 17.0.21.1. From `fbfa5b0` to `227f64c`, only 384 producers competing for 1 slot averaged over 100×, with one block below that target. At capacity 1 with multiple writers, P99 dropped sharply while P50 increased. At capacity 64, allocation per frame rose slightly. These runs establish neither fairness guarantees nor network or model latency.

**Normal-load controls.** In the [sequential profiles and loopback checks](../reports/performance-audit/session-admission-2026-12-29/diagnostics.json), `scripts/profile.sh quick` showed the four-stage single-outstanding round trip rising from 7.46 to 21.70 µs. The unchanged direct path fell from 54.14 to 26.92 million operations/s, indicating substantial interference in this comparison. The JFR load went from 2.25 to 2.05 million frames/s, with total GC pauses rising from 36.80 to 152.65 ms. In both recordings `LockSupport.unpark` led CPU leaf samples and `Pipeline$SessionInvocation` led sampled allocation weight. Each side had one recording including warmup and harness costs.

The [interleaved check](../reports/performance-audit/session-admission-2026-12-29/controls.json) kept the probe JAR fixed with each kernel JAR first on the classpath. Each step in `ABBABAAB` ran four-stage JMH (1 fork per case, 3 × 1 s warmup, 5 × 1 s measurement with GC profiling), then `CoreLoad` in a fresh JVM (16 sessions, at most 32 frames in flight per session, 100000 warmup and 25000000 measured frames, JFR off). The table shows means and ranges across four observations per side. The record includes arguments and individual errors.

| Metric | Baseline | Candidate |
| --- | ---: | ---: |
| Direct, million ops/s | 15.78 [13.19–17.89] | 19.20 [9.84–29.57] |
| Round trip, µs | 21.05 [17.64–23.87] | 25.34 [20.68–33.49] |
| Round trip, B/op | 422.08 [420.93–422.60] | 420.92 [418.88–422.35] |
| Bounded load, million frames/s | 2.11 [1.93–2.30] | 2.23 [1.87–2.48] |
| Bounded load P99, µs | 2154.06 [1740.21–2816.33] | 2033.66 [1745.58–2635.29] |

Four short ABBA WebSocket loopback runs validated 4335 frames without failures and drained all tracked resources. Steady-connection P99 histogram upper bounds were 2.64, 11.25, 19.39 and 16.20 ms in order. Both versions showed variable tails. These checks give no evidence of a transport latency improvement.

Use Java 17.0.21.1 and Python 3.10+ in a clean checkout. Revision `b98d2fd` includes the measured probe and archived observations. A subsequent compiler compatibility fix reads the same `getTotalThreadAllocatedBytes` counter reflectively at preflight and measurement boundaries to support newer compilers targeting `--release 17`. It produces a different probe JAR and fails before measurement if the counter is missing.  The last command recomputes the published comparison without running the workload.

```sh
git worktree add --detach reports/local/admission-base fbfa5b05087ab76dcefd14d76c42aabc631a9540
(cd reports/local/admission-base && ./mvnw -B -ntp -pl ominicat-core -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-benchmarks -am -DskipTests clean package
python3 scripts/session_admission.py reports/local/admission.json --collect reports/local/admission-base
python3 scripts/session_admission.py reports/performance-audit/session-admission-2026-12-29/paired.json
```

## HTTP body reads and idle expiry

The [body reader](../ominicat-providers/src/main/java/io/ominicat/providers/PublisherInputStream.java) replaces queue entries with one demanded batch and independent terminal state. A single-buffer batch needs no iterator. Only an unmet read with the idle limit enabled starts the clock. Each response still has a single scheduled whole-body deadline. The [loopback regressions](../ominicat-providers/src/test/java/io/ominicat/providers/ResponseIdleTimeoutTest.java) cover sustained progress, a held-open stall, the next request and the hard limit.

The [read probe](../ominicat-benchmarks/src/main/java/io/ominicat/benchmarks/BodyReadProbe.java) uses a synchronous synthetic publisher that supplies one reusable buffer per demand. It checks all bytes, counts, excess requests, EOF and cancellation. An operation includes a request, a read and the output checks. It excludes stream construction, networking, thread handoff, parsing and blocking. A runs the original reader on `efa7726`, B uses the new defaults and C enables `bodyIdleTimeoutMillis=1000`.

The [observations](../reports/performance-audit/body-read-2026-12-29/paired.json) used one probe JAR with the corresponding deployed server JAR first on the classpath on an Apple M2 Pro, macOS 26.3, Homebrew Java 17.0.21.1 and a fixed 512 MiB heap. JMH 1.37 ran 3 blocks in `ABCCBA`, `BCAACB`, `CABBAC` order for 6 fresh JVMs per variant and size. Each fork used one thread, 3 × 500 ms warmup, 5 × 500 ms measurement and GC profiling. Times show means and ranges of fork averages. Ratios show the mean and range of the within-block divisions of baseline time by variant time.

| Bytes | Variant | ns/op [range] | B/op | Relative to A [range] |
| ---: | --- | ---: | ---: | ---: |
| 64 | A | 48.12 [45.35–52.35] | 56.001 | 1.00× [1.00–1.00] |
| 64 | B | 28.50 [27.45–30.86] | 0.000 | 1.69× [1.59–1.78] |
| 64 | C | 62.99 [59.09–67.64] | 0.001 | 0.76× [0.72–0.79] |
| 4096 | A | 193.13 [180.32–205.43] | 56.002 | 1.00× [1.00–1.00] |
| 4096 | B | 174.99 [168.89–181.66] | 0.002 | 1.10× [1.07–1.16] |
| 4096 | C | 215.87 [195.47–233.71] | 0.003 | 0.89× [0.87–0.92] |

Both configurations removed about 56 B per synthetic single-buffer operation. The near-zero estimates include profiler noise. The optional idle limit adds clock reads. These shared-host timing ranges do not establish service throughput or model latency. Reproduce in a clean checkout or use the last command alone to summarize the archive.

```sh
git worktree add --detach reports/local/body-base efa7726ff8e0c213ac77fb1e1d2ad0c615ae84ca
(cd reports/local/body-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/body.json --base reports/local/body-base --collect body
python3 scripts/paired_workload.py reports/performance-audit/body-read-2026-12-29/paired.json
```

## Remaining optimization candidates

| Candidate | Confirmed work | Evidence needed before changing behavior |
| --- | --- | --- |
| Session/async invocation allocation | [Session dispatch](../ominicat-core/src/main/java/io/ominicat/core/Pipeline.java) still uses captured continuations and scoped sinks. The direct-only representation change above leaves that path unchanged; samples alone do not give allocation per operation. | Matching raw/envelope external-callback probes with bounded work, cancellation, generation fences and reference release, plus paired time/allocation evidence. Do not extend the direct result to these paths; media construction also needs a separate probe. |
| Outbound wire representations | [Frame encoding](../ominicat-server/src/main/java/io/ominicat/server/FrameCodec.java) creates a JSON tree, Base64 data and a string before the [transport](../ominicat-server/src/main/java/io/ominicat/server/OminiCatServer.java) measures UTF-8 bytes and creates the network frame. | Isolate text/audio/image encoding before trying an internal byte-oriented path. Preserve public encoding, Unicode, exact byte limits, ordering and buffer release. Keep immutable input snapshots. |
| Activity journal lock scope | [Journal reads](../ominicat-server/src/main/java/io/ominicat/server/ActivityJournal.java) serialize a whole event page while holding the same monitor used by traced writers. | Multi-session append plus concurrent pagination, exact cursor/gap checks and bounded immutable event snapshots. Measure observation-enabled workloads separately from default sessions. |
| Transcription request copies | [Transcription buffering](../ominicat-providers/src/main/java/io/ominicat/providers/TranscriptionFactory.java) copies PCM through temporary chunks, accumulation, WAV and multipart materialization. Source inspection identifies at least six payload-length copies before upload, excluding growth, immutable input construction and HTTP internals. This is a copy count, not measured allocation or RSS. | Separate append, WAV and complete request construction with exact byte oracles, stream isolation, interruption and near-limit inputs. Preserve defensive ownership. |
| SSE parsing | [Chat parsing](../ominicat-providers/src/main/java/io/ominicat/providers/ChatFactory.java) performs character scanning, line/event assembly and JSON-tree parsing for streamed text. | In-memory UTF-8 event fixtures with fragmented reads, per-event allocation and first-event delivery. Retain strict decoding, limits, cancellation, CR handling and the explicit completion marker. |
| Parallel result copies and flush batching | [Branch joining](../ominicat-core/src/main/java/io/ominicat/core/ParallelProcessor.java) copies a private reference buffer; transport flushes each output. | Measure these separately. Reference transfer can retain excess capacity; flush batching can worsen single-frame tail latency. Preserve all-success ordered joins, deadlines and per-frame transport reservations. |

## Acceptance and follow-up

Prompt regression tests compare complete outputs with an independently assembled suffix oracle, including random event sequences, repeated placeholders, Unicode, literal placeholder text, errors, deduplication and interruption. The normal Java 17/21/25 checks remain required. Runtime changes need coverage/SBOM verification and 512 stress seeds.

Direct synchronous dispatch is now a verified slice. Remaining session/async and media-construction experiments retain the [existing baseline requirements](iteration-plan.md#performance-evidence). Async weak references, generation fences, scoped sinks and immutable media snapshots carry verified lifecycle responsibilities. Source inspection identifies candidates; only matched before/after evidence can establish a benefit for another path.
