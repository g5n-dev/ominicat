<!-- ominicat-language-nav -->
[简体中文](zh-CN/performance-audit.md) · **English**
<!-- /ominicat-language-nav -->

# Performance audit

This audit examines local framework work, excluding model and network latency. It separates source-confirmed work from measured optimization benefits. Existing numeric-frame framework comparisons do not measure prompt construction, media codecs, asynchronous providers or Studio observation.

## Verified prompt rendering increment

These Linux results describe a historical change. See [compiled prompt templates](#compiled-prompt-templates) for the subsequent measurement on a separate host.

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

## Transcript reset and partial revisions

`TranscriptResetProbe` fills a `transcript-gate` to capacity. A pair such as `10000-8` means 10000 retained IDs including eight unfinished ones. Each timed operation interrupts, replays all unfinished transcripts and verifies suppression of one retained final when available. Every output is checked by identity. The separate `commit` control cycles 512 IDs through 256 slots with a partial, a final and a duplicate per operation, without resetting.

Baseline `a8ea111` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/transcript-reset-2026-12-29/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `256-0` | 1259.78 [873.82–2275.95] | 21.92 [11.60–41.61] | 65.73× [44.37–84.69] | 0.01 → 0.00 |
| `256-1` | 1531.76 [708.93–3243.30] | 97.61 [47.68–175.60] | 15.79× [14.62–16.77] | 40.02 → 40.00 |
| `10000-0` | 50067.36 [32691.55–66661.66] | 35.68 [15.21–79.36] | 1973.17× [738.30–2648.48] | 0.58 → 0.00 |
| `10000-1` | 82747.16 [37594.43–124675.77] | 106.75 [48.56–288.06] | 957.02× [565.55–1393.63] | 72.95 → 40.00 |
| `10000-8` | 65269.18 [40503.03–98787.58] | 616.84 [283.40–1281.04] | 131.91× [72.65–170.23] | 320.76 → 320.01 |
| `10000-33` | 114278.89 [54835.98–215617.57] | 2537.69 [986.68–6487.01] | 50.87× [38.13–59.16] | 1321.32 → 1320.03 |
| `10000-100` | 129093.85 [69207.47–203704.61] | 6337.43 [3071.91–13996.77] | 23.73× [15.16–37.79] | 4001.48 → 4000.07 |
| `10000-101` | 146058.25 [71752.46–204343.70] | 145876.05 [50672.94–348012.88] | 1.21× [0.72–1.59] | 4041.68 → 4041.66 |
| `10000-2048` | 269814.43 [132895.30–560302.59] | 287373.85 [134502.88–607121.82] | 0.95× [0.89–1.03] | 81923.11 → 81923.33 |
| `256-256` | 11318.76 [6326.71–14298.74] | 10085.79 [4468.76–20918.80] | 1.19× [0.87–1.47] | 10240.13 → 10240.12 |
| `commit` | 156.34 [71.41–254.73] | 158.21 [95.96–269.24] | 0.96× [0.77–1.11] | 40.00 → 40.00 |

The [first fixed index](../reports/performance-audit/transcript-reset-2026-12-29/fixed-32.json) stopped at 32 IDs. Its eight-case run showed 0.83× at `10000-33`. The final bound uses the larger of 32 and the integer square root of capacity, limiting linear removal work to 100 IDs. A mixed window above the bound still needs a scan. At 10000 slots with one unfinished ID, each block exceeds 100×. With eight unfinished IDs the mean exceeds 100× but the slowest block falls below it. Default capacity improves less. The 2048-partial and ordinary commit controls have slightly slower means. All overflow and commit block ranges straddle parity. Host load varied substantially, so small ratios remain inconclusive. The probe excludes session scheduling, media and provider latency.

```sh
git worktree add --detach reports/local/reset-base a8ea1118eb5fc9167e4e8ea433a90cfac76a6222
(cd reports/local/reset-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/reset.json --base reports/local/reset-base --collect reset
python3 scripts/paired_workload.py reports/performance-audit/transcript-reset-2026-12-29/paired.json
```

## Parallel cancellation and ordered join

`ParallelJoinProbe` runs one outstanding request through the actual parallel processor and checks every output identity in declaration order. Each scenario gives branch count and frames per branch. For instance, `2-4096` joins 8192 frames. Workers, inputs and immutable outputs are created before timing. The measurement includes scheduling, synchronous sink checks, the join and output validation. It excludes networks and provider inference. A first five-iteration run was rejected because two final iterations lacked normalized allocation. For the complete rerun a sixth iteration was added to every fork. Worker shutdown overlaps this final profiler snapshot. The archive records it separately under `teardown` (null for unavailable allocation). Only the five preceding complete iterations contribute to either metric.

Baseline `3e03bf4` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/parallel-recovery-2026-12-29/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `1-0` | 46274.98 [26621.89–74165.63] | 53628.55 [29244.39–98110.42] | 0.88× [0.68–1.02] | 747.17 → 432.51 |
| `1-1` | 55677.35 [41783.16–81365.84] | 50844.55 [32548.43–94857.09] | 1.19× [0.77–1.51] | 910.37 → 536.85 |
| `4-1` | 79760.87 [48098.03–117501.54] | 78382.70 [42771.75–117228.75] | 1.16× [0.63–1.95] | 2027.43 → 1297.21 |
| `8-4` | 147112.60 [62957.55–419292.19] | 115624.34 [69833.03–219115.21] | 1.41× [0.68–2.47] | 3801.88 → 2372.81 |
| `4-256` | 127150.95 [79945.23–175747.21] | 152113.71 [84075.54–325727.10] | 0.96× [0.51–1.36] | 28025.20 → 23313.85 |
| `2-4096` | 597838.05 [267581.17–789089.01] | 531511.06 [394566.88–735501.35] | 1.14× [0.92–1.40] | 167184.93 → 133974.53 |

The processor cancels the actual enqueued task. Its completion signal no longer needs an outer task. It transfers results as exact-length private arrays, so an interrupted or failed round cannot expose a mutable buffer. All six workloads allocated less. The four-branch case with one output each moved from 2027 → 1297 B/op. The largest join used 167185 → 133975 B/op. All three-block timing ranges cross parity. One empty branch and the 4 × 256 join had slower mean times. The deployment decision relies on recovery, ordering and lower allocation.

```sh
git worktree add --detach reports/local/parallel-base 3e03bf4b43fcc21e5889c137b1a4ca3ea8782c9b
(cd reports/local/parallel-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/parallel.json --base reports/local/parallel-base --collect parallel
python3 scripts/paired_workload.py reports/performance-audit/parallel-recovery-2026-12-29/paired.json
```

## WebSocket drain deadline

Compare baseline `1c3f221` (A), the candidate with the default disabled timer (B) and the same candidate with `drainTimeoutSeconds: 5` (C). One [synthetic loopback client](../validation/drain/GracefulDrain.java) opens a real WebSocket and sends `end`. The processor waits for the client to receive a pong before it can finish. This forces the server to return from handling the accepted command with work pending. Each iteration checks the pong, exact end echo, `1000` close and zero remaining connections, sessions, reservations, workers and pending bytes.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 256 MiB heap and 128 MiB direct-memory limit. Each of 18 fresh JVMs runs 96 warmup sessions and 256 measured sessions. The [observations and SHA-256 fingerprints](../reports/performance-audit/websocket-drain-2026-12-29/paired.json) include three crossover blocks, ABCCBA, BCAACB and CABBAC. Entries are the mean and range of six fork results. Time, CPU and allocation include the client, upgrade, drain and resource checks in the same JVM. Percentiles cover the client interval from sending `end` to receiving the close. The probe measures successful drains. It does not measure provider latency or the duration of a stuck cleanup.

| Case | µs/session | CPU µs/session | B/session | End P50 µs | End P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: |
| A | 2506.11 [2203.19–2773.26] | 3077.81 [2828.32–3262.68] | 44362.33 [44321.00–44395.41] | 864.79 [790.79–940.71] | 5148.62 [3761.00–6604.75] |
| B | 2093.24 [1807.83–2535.11] | 2988.33 [2661.43–3129.32] | 44394.18 [44352.66–44427.62] | 742.24 [652.04–817.83] | 5760.30 [2633.00–16594.04] |
| C | 2383.84 [1846.54–2946.70] | 3051.88 [2868.48–3437.29] | 44453.18 [44397.69–44503.00] | 829.92 [696.83–1005.50] | 4812.65 [2272.00–9037.12] |

All 4608 measured sessions drained. The switch buys a bounded wait for cooperative shutdown. Read the spread before attributing a cost to timer management.

```sh
git worktree add --detach reports/local/drain-base 1c3f2211d82e63f2a940052f650e01285b6ed4c7
(cd reports/local/drain-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 validation/drain.py reports/local/drain.json --base reports/local/drain-base
python3 validation/drain.py reports/performance-audit/websocket-drain-2026-12-29/paired.json
```

## Conversation rules and interval metrics

`EvaluationProbe` checks literal evidence, target-speaker selection and question ratio over a frozen 10000-turn window. The first five cases cover many early matches, a single late match, an absent prohibited phrase, an absent speaker and a full ratio scan. The other cases run the factory-equivalent evaluation processor. `turn-256` and `turn-10000` each append one final turn, evict the oldest and evaluate three rules at `TURN_END`. `dense-10000` uses eight matching phrase rules. `repeat-10000` runs three rules at a boundary with no new data. Outputs, order, scores, eviction, timing unions and up to eight evidence excerpts per rule are checked inside the measurement.

Baseline `747814f` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/conversation-evaluation-2026-12-29/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `early` | 1938621.14 [491044.15–3583201.07] | 3354.73 [1665.50–5898.00] | 524.54× [289.38–688.39] | 695078.19 → 1688.04 |
| `late` | 1738500.12 [757474.79–2999355.87] | 1676929.89 [842549.02–3107693.25] | 1.01× [0.91–1.10] | 1053995.80 → 643.05 |
| `absent` | 3024358.80 [770964.80–5399838.20] | 2059326.20 [784448.54–3573980.93] | 1.37× [1.03–1.77] | 693786.16 → 423.50 |
| `missing` | 112871.40 [16208.54–229909.37] | 60897.26 [24005.17–114589.92] | 1.59× [0.68–2.19] | 361.29 → 32.70 |
| `ratio` | 275699.48 [103516.59–482810.54] | 182367.74 [75730.43–340428.73] | 1.46× [1.30–1.68] | 82539.41 → 1594.09 |
| `turn-256` | 157131.93 [56413.57–212321.26] | 118391.13 [49405.70–211005.86] | 1.30× [1.19–1.42] | 54452.71 → 6921.80 |
| `turn-10000` | 6692818.23 [2419857.50–11284843.24] | 4511796.34 [1963531.13–7623851.12] | 1.47× [1.05–2.12] | 2548021.38 → 85122.98 |
| `dense-10000` | 23870152.56 [5695478.74–41993160.87] | 589721.68 [123058.56–1135458.68] | 40.36× [35.25–46.44] | 6397275.51 → 95022.71 |
| `repeat-10000` | 8184741.71 [2096392.89–15046575.16] | 4141590.54 [1309190.96–6689311.07] | 1.77× [0.99–2.82] | 2307823.31 → 4012.66 |

Short-circuiting applies only after eight literal matches. The ratio still visits every selected turn. A chronological pass accumulates the interval unions. Out-of-order input uses one sorted copy without changing evidence order. Each unchanged window can retain one immutable snapshot with up to one reference per retained turn plus per-speaker metrics. Rule results and matcher state are never shared across evaluations. Early literal matches averaged 524.54× [289.38–688.39]. The same search with a single late match averaged 1.01×. At 10000 turns the dense eight-rule boundary averaged 40.36×, while three mixed rules on a changing window averaged 1.47× with 2488 → 83 KiB/op. Full-window scans for absent matches and question counts remain important. The host was busy and several block ranges span parity.

```sh
git worktree add --detach reports/local/evaluation-base 747814f00357e1ff1eac98c4a0992f0acc0f22dd
(cd reports/local/evaluation-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/evaluation.json --base reports/local/evaluation-base --collect evaluation
python3 scripts/paired_workload.py reports/performance-audit/conversation-evaluation-2026-12-29/paired.json
```

## Rolling conversation evaluation

The same `EvaluationProbe` runs the nine workloads above against the scan-only revision. The first five measure standalone rules. The remaining four include report generation and verification for a moving or unchanged window. Only built-in rules participate in this test. Initialization is warmed up. The socket experiment below records the first two boundaries separately.

Baseline `67d07c1` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/rolling-evaluation-2026-12-29/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `early` | 1997.40 [1194.24–2907.47] | 1451.30 [947.23–2368.65] | 1.45× [1.08–2.01] | 1692.02 → 1696.02 |
| `late` | 1119656.66 [492391.29–2153311.78] | 713291.04 [469054.89–1402246.78] | 1.78× [1.00–3.16] | 636.88 → 648.25 |
| `absent` | 1868226.01 [708486.08–4108482.91] | 980158.82 [649954.91–1377324.02] | 1.95× [1.31–2.81] | 421.30 → 427.25 |
| `missing` | 52066.42 [26177.98–115020.96] | 38115.10 [22470.72–59074.41] | 1.34× [1.03–1.75] | 32.60 → 54.68 |
| `ratio` | 91052.39 [56561.08–126311.51] | 93441.40 [62570.60–178198.81] | 1.01× [0.84–1.32] | 1593.06 → 1545.09 |
| `turn-256` | 63825.02 [38030.37–83437.88] | 4989.93 [3047.87–6682.67] | 13.40× [8.14–16.98] | 6945.30 → 4651.09 |
| `turn-10000` | 3098998.80 [1522207.96–5517833.19] | 5320.14 [3000.84–7752.51] | 622.64× [351.92–896.10] | 85107.69 → 4606.21 |
| `dense-10000` | 194250.72 [144403.72–257691.50] | 20258.43 [12364.45–31162.77] | 9.70× [8.21–10.73] | 95082.60 → 14720.03 |
| `repeat-10000` | 2162821.90 [1194745.08–3077200.17] | 3448.68 [2220.09–5895.55] | 641.33× [540.55–787.47] | 3989.82 → 4394.71 |

This section describes the index as measured here. See [shared turn order](#shared-turn-order) for the subsequent storage change.

The per-session index applies to repeated evaluations with `evaluateOnTurnEnd` and 1–129 built-in rules. It holds one extra turn reference per configured slot and up to one logical membership bit per rule and slot. Bit set storage grows in machine words and may reserve extra space when it doubles. An append overwrites any expired slot. At the next evaluation each rule refreshes its surviving new slots, counts membership and rechecks at most eight matching turns for exact excerpt positions. Disjoint durations use rolling speaker totals. Out-of-order or overlapping input falls back to full interval unions until offending pairs leave the window. Restoring a snapshot discards the index. User code continues to receive complete immutable snapshots at every boundary. The mixed moving window gave 13.40× at 256 turns and 622.64× [351.92–896.10] at 10000 turns, with 83 → 4 KiB/op in the latter case. Eight early-matching phrases gave 9.70×. An unchanged window cost about 405 additional B/op despite shorter evaluation time. Standalone rules bypass the index. Their timing spread and the wide ranges on this shared host preclude attributing their differences to incremental updates.

```sh
git worktree add --detach reports/local/rolling-base 67d07c13ac00cf7e1865ec33dc7b89aec9754c0e
(cd reports/local/rolling-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/rolling.json --base reports/local/rolling-base --collect rolling
python3 scripts/paired_workload.py reports/performance-audit/rolling-evaluation-2026-12-29/paired.json
```

### Evaluation over a real WebSocket

This comparison uses the server **before both evaluation changes** at `747814f` (A) and the current indexed implementation (B). It directly measures the combined change. The [loopback probe](../validation/turns/TurnRoundTrip.java) uses a real TCP upgrade, the configured conversation evaluator and an alternating synthetic caller and agent. Each round encodes a new final transcript, then times sending it and `turn_end` through receiving all three replies. It checks the exact echo, complete evaluation and boundary in order after timing. A unique segment slides into the window on every round. There is one required phrase, one question-ratio rule and the indicated number of absent prohibited phrases for the agent. The caller deliberately uses a prohibited word. The 64-phrase case exercises the configured limit. No provider, model or external network participates.

The [observations, class and source hashes](../reports/performance-audit/rolling-evaluation-2026-12-29/turns.json) cover 60 fresh JVMs with the same host, Java 17 and 512 MiB heap as above. Each case uses ABBA, BAAB and ABBA, with one client and one server in each process. Each fork first fills the window, then runs 48 warmup and 160 measured exchanges. This gives 9600 measured reports. The client requests a 64 KiB receive buffer. Every session checks the final report, `end` echo, `1000` close and zero outstanding resources. Time is the mean and range of six fork means. P50 and P99 average nearest-rank percentiles per fork. Allocation includes both peers, input construction, parsing and assertions. The first and second warmup exchanges include first-use costs, including index construction on the second candidate evaluation. All speedups use the three block ratios.

| Turns | Prohibited | Side | Mean µs | P50 µs | P99 µs | KiB/op | First ms | Second ms | A/B |
| ---: | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 256 | 1 | A | 3390.66 [2637.84–3887.03] | 2028.22 | 29412.83 | 193.18 | 125.74 | 14.41 | — |
| 256 | 1 | B | 2291.87 [1724.52–2663.93] | 1433.40 | 19479.94 | 126.40 | 115.92 | 26.26 | 1.48 [1.32–1.71] |
| 256 | 8 | A | 6727.81 [4938.35–10132.25] | 3558.94 | 51937.95 | 405.33 | 135.01 | 28.18 | — |
| 256 | 8 | B | 2662.51 [1696.10–4937.40] | 1507.72 | 19876.33 | 155.18 | 100.53 | 22.73 | 2.68 [2.05–3.16] |
| 10000 | 1 | A | 8998.97 [4490.03–17451.74] | 6939.74 | 41436.27 | 2492.06 | 139.75 | 32.84 | — |
| 10000 | 1 | B | 1345.00 [356.36–2865.56] | 701.69 | 12305.56 | 126.02 | 93.93 | 48.66 | 6.97 [5.79–8.60] |
| 10000 | 8 | A | 18249.56 [14919.21–23326.82] | 17268.15 | 30639.50 | 9838.47 | 98.33 | 36.50 | — |
| 10000 | 8 | B | 507.44 [246.27–1067.51] | 364.35 | 3403.62 | 154.06 | 98.90 | 61.99 | 44.87 [23.61–64.59] |
| 10000 | 64 | A | 189786.09 [136752.09–282731.93] | 168802.65 | 451886.92 | 67738.95 | 360.38 | 250.31 | — |
| 10000 | 64 | B | 1063.33 [532.52–2051.89] | 723.54 | 5858.19 | 451.68 | 363.34 | 372.89 | 192.05 [116.57–261.25] |

Short windows leave more time in framing, transport and scheduling. With eight prohibited phrases the block speedup was 2.68× at 256 turns and 44.87× at 10000. At the 64-phrase limit it was 192.05× [116.57–261.25]. The ratio of overall means is 178.48×. Only the last workload exceeded 100× over the socket. At that limit the second boundary regressed from 250.31 to 372.89 ms while constructing the index. The first two exchanges, window fill and cold starts are outside the steady-state ratio. The session must process enough subsequent boundaries to amortize initialization. These are single-client synthetic exchanges on a shared host. Ranges cover the observed runs and are not confidence intervals.

```sh
git worktree add --detach reports/local/turns-base 747814f00357e1ff1eac98c4a0992f0acc0f22dd
(cd reports/local/turns-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_turns.py reports/local/turns.json --base reports/local/turns-base
python3 scripts/paired_turns.py reports/performance-audit/rolling-evaluation-2026-12-29/turns.json
```

## Cancelled executor submissions

`TaskCancellationProbe` measures one submit and wait, a FIFO batch, and three cancellation workloads. One worker is held while the queue is filled with a live task followed by the indicated number of tasks to cancel. The last case cancels in reverse order. Both sides attempt one replacement before releasing the worker. A rejects it and retries immediately after the first live task. B accepts it on the first attempt. This difference is asserted on every operation. The caller releases the worker and verifies every future and the exact number of task bodies executed. All batch times and allocations are per complete operation. The sixth measurement includes worker teardown and is archived separately on both sides.

Baseline `0393352` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/worker-cancellation-2026-12-29/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `single` | 7447.10 [6939.21–8026.89] | 7862.58 [6689.68–11247.00] | 0.96× [0.78–1.08] | 87.99 → 87.97 |
| `batch-64` | 26398.94 [21613.89–30390.97] | 25166.62 [21773.75–31214.65] | 1.05× [1.01–1.12] | 2794.39 → 2790.38 |
| `cancel-1` | 27520.03 [24722.99–33499.04] | 16034.85 [13562.11–18400.53] | 1.72× [1.67–1.77] | 5084.27 → 503.91 |
| `cancel-64` | 28909.86 [26919.28–31574.77] | 17802.94 [16647.66–19756.29] | 1.62× [1.59–1.67] | 7306.31 → 2767.98 |
| `reverse-1024` | 63468.71 [56955.63–71334.40] | 49398.58 [43537.77–61825.87] | 1.29× [1.17–1.41] | 41880.12 → 45664.40 |

When a bounded queue is full, a submitter can reclaim cancelled direct submissions in one pass. Queue capacities through 128 use plain futures and a bounded scan. Larger queues use futures with one shared flag. The flag skips scans in the absence of cancellations and keeps no reference to the queue or pool. A batch cancelled in reverse order avoids repeated array shifts. Jobs in progress, caller-supplied wrappers and the processor-owned parallel branch tasks retain their individual lifecycle rules. Single submit and wait was 0.96× [0.78–1.08], with nearly unchanged allocation. Its overall mean rose by 0.42 µs. The ordinary 64-task batch was 1.05× [1.01–1.12]. The cancellation cases all avoided the initial rejection. Cancelling one queued job gave 1.72× [1.67–1.77] and 5084 → 504 B/op. At queue capacity 1025 the cancellation flag still adds a reference to each future. The reverse batch used about 3784 additional bytes per operation despite faster completion. These figures include the retry and synchronization costs.

```sh
git worktree add --detach reports/local/worker-base 03933525f9db5bcca7ecae67f1b7e01addb0fbc2
(cd reports/local/worker-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/worker.json --base reports/local/worker-base --collect worker
python3 scripts/paired_workload.py reports/performance-audit/worker-cancellation-2026-12-29/paired.json
```

### Fully occupied queues

The [pressure control](../reports/performance-audit/worker-pressure-2026-12-29/paired.json) uses the identical before and after server JARs and the same settings as above. The same harness runs `FullQueueProbe`. Each operation attempts one additional direct submission with the sole worker paused and a full queue of live jobs. Every attempt must reject. Each fork then releases the worker, drains and checks the original task count. Measurements exclude the sixth iteration with worker shutdown.

| Slots | A ns/op | B ns/op | A/B | B/op (A → B) |
| ---: | ---: | ---: | ---: | ---: |
| `1` | 1362.55 [1328.53–1410.59] | 1391.86 [1333.74–1456.31] | 0.98× [0.97–1.00] | 4404.41 → 4398.01 |
| `64` | 1393.08 [1366.15–1426.07] | 1450.23 [1417.96–1480.11] | 0.96× [0.95–0.97] | 4429.99 → 4459.02 |
| `65536` | 1415.17 [1391.05–1436.59] | 1415.43 [1353.93–1442.55] | 1.00× [0.98–1.03] | 4467.67 → 4463.22 |

With all slots occupied by live jobs, paired ratios in capacity order were 0.98× [0.97–1.00], 0.96× [0.95–0.97], 1.00× [0.98–1.03]. The 64-slot rejection took 57 additional ns on average. At 65536 slots the means were within 1 ns. Every attempted overflow was rejected and every queued task ran.

The [first implementation](../reports/performance-audit/worker-cancellation-2026-12-29/all-flag.json) used a cancellation flag at every capacity. Its cancellation ratios were 2.49×, 2.48×, 2.07× against the same baseline. A single ordinary submission rose from 87.98 to 95.89 B/op and time was 0.89× [0.76–1.00]. Its [saturation control](../reports/performance-audit/worker-pressure-2026-12-29/all-flag.json) used the same runtime with an expanded probe JAR. The final implementation limits per-future signalling to larger queues. The threshold bounds unconditional scans and is a tradeoff, with no claim of a universally optimal cutoff. The two campaigns were collected separately and their ratios cannot be compared directly.

```sh
python3 scripts/paired_workload.py reports/local/pressure.json --base reports/local/worker-base --collect pressure
python3 scripts/paired_workload.py reports/performance-audit/worker-pressure-2026-12-29/paired.json
```

## Literal search and index construction

`LiteralEvaluationProbe` measures standalone searches on 10000 turns and four two-report cycles. The first three standalone phrases miss for the target speaker. The next two cover early and late matches. A cycle restores an existing snapshot, runs a full evaluation with one required and eight prohibited phrases, appends one turn, builds the rolling index and evaluates again. Both reports including per-speaker totals, evidence, score, ordering and eviction counts must match independent expected values. Each timed cycle includes restoration, index construction and result checks. Rule construction and initial test data generation happen once per fork.

Baseline `6baffb5` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/literal-search-2026-12-29/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `ascii` | 581903.02 [564327.90–594747.14] | 168916.54 [165100.00–175149.23] | 3.45× [3.34–3.50] | 422.87 → 225.96 |
| `han` | 1185351.86 [1166129.25–1201943.78] | 96734.99 [94491.42–98414.03] | 12.25× [12.19–12.34] | 477.79 → 265.13 |
| `mixed` | 1360276.70 [1349349.42–1388151.51] | 1232243.34 [1208717.41–1255885.86] | 1.10× [1.09–1.12] | 431.82 → 438.32 |
| `early` | 750.52 [727.42–766.26] | 419.33 [409.69–444.74] | 1.79× [1.75–1.82] | 1760.01 → 1568.00 |
| `late` | 253558.98 [250615.17–256774.04] | 85055.02 [83754.56–86321.96] | 2.98× [2.97–2.99] | 660.74 → 465.00 |
| `restore-256` | 383421.77 [275071.31–415435.66] | 109239.72 [106068.00–117583.06] | 3.51× [3.19–3.75] | 76574.12 → 73031.95 |
| `restore-10000` | 11822986.83 [11459028.79–12148260.26] | 5061818.08 [4930306.51–5253896.81] | 2.34× [2.27–2.40] | 2441549.75 → 2437963.31 |
| `han-10000` | 24044942.65 [23423330.69–24772207.39] | 3307156.64 [3191418.64–3366002.47] | 7.27× [7.21–7.32] | 2442614.17 → 2438656.17 |
| `mixed-10000` | 24936898.90 [24564915.48–25237733.87] | 23506645.41 [22600242.77–25485449.87] | 1.06× [1.02–1.08] | 2442864.24 → 2442993.16 |

ASCII literals compare the two possible cases of each character. If the scan encounters a non-ASCII candidate it restarts the Unicode matcher on the full text, preserving earlier Unicode equivalents. A phrase consisting exclusively of unified ideographs U+4E00 through U+9FFF uses exact substring search. Other phrases use the Unicode matcher directly. No normalized transcript or cross-session matcher state is retained. The isolated misses measured 3.45× in English and 12.25× for the Chinese phrase. Across both reports, the 256-turn English case gave 3.51×. At 10000 turns English, Chinese and the mixed prefix yielded 2.34×, 7.27× and 1.06×. Mixed text starts with Chinese characters and an emoji and takes the generic path. The mixed scan allocated 6.50 B/op more and the mixed cycle about 129 B/op more. Separate JFR runs of `restore-10000` (2 × 1 s warmup and 3 × 1 s measurement in one JVM per side, including startup in the recordings) found 352 of 394 baseline CPU samples in two regex methods and 309 of 393 candidate samples in the ASCII scanner. Turn records and map entries remained leading allocation samples. GC counts were 4 and 9, with 7.37 and 19.16 ms of pauses over the recordings. The faster side completed more cycles, so use the table for per-operation allocation.

```sh
git worktree add --detach reports/local/literal-base 6baffb54e604798e615f94f6b3c0c8ba878b5ea0
(cd reports/local/literal-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/literal.json --base reports/local/literal-base --collect literal
python3 scripts/paired_workload.py reports/performance-audit/literal-search-2026-12-29/paired.json
```

### First two WebSocket evaluations

This repeats the same [real WebSocket workload](#evaluation-over-a-real-websocket) in 60 fresh JVMs using the two server JARs from the preceding table. The [complete observations](../reports/performance-audit/literal-search-2026-12-29/turns.json) use source profile `literal`. Both sides start with no index. Each first timed exchange follows the prefill. The second adds a different turn and constructs the index. These two exchanges include first-use and compilation costs, with one sample per fork. Their combined A/B ratio uses three crossover blocks. The steady measurements follow 48 warmup exchanges. P99 and KiB/op describe the 160 measured exchanges in each fork. All columns use six forks per side. Brackets show observed ranges.

| Turns | Prohibited | Side | First ms | Second ms | Combined A/B | Steady µs | P99 µs | KiB/op |
| ---: | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 256 | 1 | A | 31.33 [30.71–32.04] | 4.32 [3.83–5.60] | — | 452.41 [411.61–605.53] | 1724.69 | 126.46 |
| 256 | 1 | B | 32.45 [30.41–35.50] | 4.11 [3.51–5.04] | 0.98 [0.94–0.99] | 463.31 [430.96–513.88] | 1412.92 | 126.08 |
| 256 | 8 | A | 33.71 [32.55–34.70] | 7.00 [6.60–7.43] | — | 483.45 [374.97–638.06] | 1551.64 | 155.10 |
| 256 | 8 | B | 32.48 [31.45–34.33] | 5.64 [4.84–8.54] | 1.07 [1.02–1.12] | 444.70 [404.79–512.23] | 1028.51 | 153.56 |
| 10000 | 1 | A | 55.07 [48.04–68.68] | 23.29 [19.29–33.08] | — | 296.46 [219.08–466.57] | 779.15 | 125.98 |
| 10000 | 1 | B | 47.52 [47.03–48.52] | 20.74 [17.42–24.31] | 1.15 [1.03–1.23] | 282.74 [221.60–396.84] | 998.36 | 125.37 |
| 10000 | 8 | A | 77.07 [73.54–85.20] | 50.91 [45.42–69.09] | — | 352.86 [240.28–710.46] | 2399.62 | 154.19 |
| 10000 | 8 | B | 62.88 [60.08–66.27] | 29.46 [23.92–34.66] | 1.39 [1.29–1.52] | 282.09 [198.23–399.63] | 829.41 | 152.34 |
| 10000 | 64 | A | 239.77 [189.95–314.82] | 233.43 [225.87–240.24] | — | 462.19 [371.71–629.34] | 1422.06 | 451.81 |
| 10000 | 64 | B | 101.36 [98.13–106.96] | 87.72 [78.59–94.30] | 2.50 [2.27–2.63] | 421.57 [355.51–488.21] | 1105.37 | 439.61 |

At 10000 turns and 64 prohibited phrases the first and second exchanges together gave 2.50× [2.27–2.63]. Index construction still scans every retained turn. The shortest 256-turn case with one prohibited phrase was slower at 0.98× [0.94–0.99] for the first pair. The steady-state ratio for each row pair in table order was 0.97× [0.93–1.02], 1.09× [0.98–1.27], 1.07× [0.84–1.22], 1.25× [0.94–1.48], 1.10× [1.04–1.20]. The steady means were 462.19 → 421.57 µs for the 64-phrase case. Steady results include scheduling and loopback variance. Each change has its own baseline. Do not multiply this ratio by the preceding rolling-window comparison.

Use the two builds above to collect a fresh comparison.

```sh
python3 scripts/paired_turns.py reports/local/literal-turns.json --base reports/local/literal-base --profile literal
python3 scripts/paired_turns.py reports/performance-audit/literal-search-2026-12-29/turns.json
```

## Studio task board updates

Run the shipped HTML in Google Chrome 159.0.8154.113 on the same Apple M2 Pro, macOS 26.3 arm64. Three variants use isolated profiles. A is `3407f4b`. B changes JavaScript only. C also relies on the existing motion class on the body, removing two document-wide descendant selectors. The [observations and source hashes](../reports/performance-audit/studio-board-2026-12-29/browser.json) cover 36 fresh browser processes. Each stage count uses three balanced blocks (ABCCBA, BCAACB, CABBAC), six processes per variant. The page uses a 1440 × 900 window, six tasks, four with activity at every stage, and an open inspector. The fixture checks motion controls, visible links, a scrolled lane, expanded identity, focus, frame counts, current previews and the retained 64-event timeline.

The browser runs the actual handlers and CSS with synthetic fetch and WebSocket inputs. Each operation forces layout. `idle` reads an empty activity page at the latest cursor, `metadata` updates runtime counters, `frame` receives a text frame and `append` adds one input with a new frame ID to the inspected task. Each process runs these cases in this order, with 16 warmups per case and five timed groups of 200 idle or 12 other operations. Groups reduce the effect of timer quantization. A separate untimed exchange counts element insertions in card lists, task paths and task details using a mutation observer. This is a DOM churn measure, not heap bytes. The results cover script, style and layout. Network waits, animation frame scheduling, paint, compositing and actual user latency are outside the measurement.

Times are the mean and range of six process means in microseconds per update. Ratios show the mean and range of the three paired block ratios. B/C isolates the additional selector change.

| Stages | Update | A µs | B µs | C µs | A/C | B/C | Elements A → C |
| ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 4 | `idle` | 11189.48 [10950.40–11562.80] | 8.05 [7.80–8.30] | 7.98 [7.70–8.30] | 1401.69 [1390.36–1415.65] | 1.01 [0.99–1.02] | 473 → 0 |
| 4 | `metadata` | 35777.22 [35176.67–37188.33] | 1095.83 [1043.33–1155.00] | 125.28 [120.00–131.67] | 285.55 [282.09–291.08] | 8.75 [8.38–8.93] | 2103 → 0 |
| 4 | `frame` | 14301.11 [13978.33–15041.67] | 2069.72 [2011.67–2176.67] | 135.28 [121.67–143.33] | 105.77 [100.81–110.15] | 15.31 [14.62–15.92] | 701 → 0 |
| 4 | `append` | 21129.44 [20756.67–21966.67] | 4064.44 [3970.00–4270.00] | 552.50 [538.33–565.00] | 38.24 [37.52–39.47] | 7.36 [7.17–7.59] | 1445 → 87 |
| 24 | `idle` | 92711.15 [91852.60–94692.10] | 7.50 [7.40–7.70] | 7.85 [7.60–8.20] | 11811.91 [11675.91–12058.54] | 0.96 [0.94–0.96] | 2208 → 0 |
| 24 | `metadata` | 277169.72 [273728.33–288046.67] | 3558.06 [3530.00–3573.33] | 167.50 [163.33–173.33] | 1655.22 [1610.83–1705.53] | 21.25 [20.97–21.57] | 9828 → 0 |
| 24 | `frame` | 99955.56 [98628.33–104200.00] | 7070.56 [7021.67–7168.33] | 122.78 [121.67–125.00] | 814.18 [799.46–829.23] | 57.59 [56.89–58.32] | 3276 → 0 |
| 24 | `append` | 100545.28 [99190.00–104481.67] | 8221.94 [8080.00–8336.67] | 823.06 [805.00–845.00] | 122.16 [120.85–123.70] | 9.99 [9.97–10.01] | 2460 → 102 |

At four stages the overall ratios in table order were 1401.69×, 285.55×, 105.77×, 38.24×. At 24 stages they were 11811.91×, 1655.22×, 814.18×, 122.16×. Empty cursors skip projection, so their ratios are especially sensitive to tiny candidate times. Changed input still pays for new history, card contents and handoffs. The selected stage card and the identity section remained mounted through all four cases on B and C. Closing the drawer returned keyboard focus to the current card. A attempted to focus a detached card in every case.

Set `CHROME` to a Chrome or Chromium executable with headless support. The last command checks the saved run without starting a browser.

```sh
git worktree add --detach reports/local/board-base 3407f4b1374114ec38d0a0dfaf5deb6d8f02a701
python3 scripts/paired_studio.py reports/local/board.json --base reports/local/board-base --browser "$CHROME"
python3 scripts/paired_studio.py reports/performance-audit/studio-board-2026-12-29/browser.json
```

## Compiled prompt templates

The earlier Linux report above describes a previous revision. This comparison uses the same `PromptCostProbe` through `PromptRenderProbe`. Each operation admits one new final transcript, evicts the oldest, renders the prompt and checks the entire expected string. The input has 32 characters and a unique segment ID. The three configurations omit history, render all retained turns or fit a 256-character prompt. The teardown checks the final window, eviction count and reset. Construction and initial seeding are outside the timed operation.

Baseline `04b1ea4` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/prompt-template-2026-12-29/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `32-none` | 975.48 [969.07–989.15] | 115.96 [113.73–119.26] | 8.41× [8.23–8.54] | 2248.04 → 600.01 |
| `32-full` | 5569.79 [5479.06–5757.77] | 852.72 [841.43–871.86] | 6.53× [6.49–6.61] | 14700.26 → 3565.37 |
| `32-trimmed` | 2516.71 [2462.56–2587.81] | 178.62 [173.71–189.61] | 14.09× [13.81–14.32] | 5408.12 → 864.01 |
| `256-none` | 989.88 [975.33–1023.70] | 124.08 [120.58–130.19] | 7.98× [7.88–8.10] | 2248.05 → 600.01 |
| `256-full` | 29281.23 [28664.66–30304.85] | 5508.79 [5403.70–5785.79] | 5.32× [5.27–5.41] | 83785.38 → 25152.26 |
| `256-trimmed` | 2715.54 [2692.71–2741.77] | 186.09 [181.81–198.03] | 14.60× [14.29–14.77] | 7200.13 → 864.01 |
| `10000-none` | 1146.66 [1127.67–1168.42] | 126.99 [124.18–130.93] | 9.03× [8.89–9.20] | 2248.09 → 600.01 |
| `10000-full` | 928841.63 [920064.63–962549.22] | 189613.21 [184850.03–202000.41] | 4.90× [4.84–4.97] | 2824746.06 → 949646.50 |
| `10000-trimmed` | 15208.74 [15065.48–15427.85] | 188.61 [184.65–195.57] | 80.63× [80.04–81.08] | 85153.18 → 904.01 |

The processor owns transcript admission and interruption. Its immutable template parses placeholders once, checks the expanded fixed and transcript lengths using 64-bit arithmetic and fills one output builder. Only complete lines in the newest suffix that fits all history occurrences are collected. A full history still costs work proportional to the output. The 256-character case improved by 14.60× at 256 turns and 80.63× [80.04–81.08] at 10000 turns. In the latter case allocation fell from 85153 to 904 B/op. With all 10000 turns present in the output the ratio was 4.90× and allocation changed by 2759 → 927 KiB/op. These measurements include exact output comparison and exclude model inference.

```sh
git worktree add --detach reports/local/prompt-base 04b1ea4109c6a2c238fa4c575cf0c529adbd705d
(cd reports/local/prompt-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/prompt.json --base reports/local/prompt-base --collect prompt
python3 scripts/paired_workload.py reports/performance-audit/prompt-template-2026-12-29/paired.json
```

## Activity journal pages

`JournalPageProbe` starts with 1024 synthetic events. It measures one append, empty polling at the latest cursor, repeated first-page reads, alternating two cursors, a moving 128-event page after one append and a reader competing with four sessions that each append 16 events. The concurrent case includes two barriers and all 64 appends per operation. Page shape is checked during measurement. Each iteration verifies sequence, string timestamps, cursor, gap status and the final tail. A sixth iteration that includes teardown is archived separately. These are in-process journal calls without HTTP or browser work.

Baseline `0169a35` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/activity-journal-2026-12-29/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `append` | 37.63 [34.95–40.92] | 35.81 [33.81–38.52] | 1.05× [1.00–1.08] | 128.05 → 104.04 |
| `idle` | 487.92 [471.94–499.54] | 16.53 [15.84–18.44] | 29.54× [28.46–30.97] | 1600.68 → 0.02 |
| `repeat` | 119038.38 [116093.87–122713.74] | 15.56 [15.04–16.44] | 7655.63× [7332.32–7891.30] | 698232.69 → 0.04 |
| `alternating` | 119692.09 [110700.04–132689.12] | 87791.96 [79665.20–99274.10] | 1.37× [1.23–1.46] | 698553.47 → 556015.97 |
| `rolling` | 126848.28 [115209.42–160822.26] | 86631.52 [82280.14–93397.08] | 1.47× [1.34–1.59] | 700580.37 → 559459.23 |
| `concurrent` | 186885.15 [165730.37–205778.02] | 140548.07 [124686.53–151844.94] | 1.33× [1.24–1.45] | 710173.16 → 567211.48 |

A reader snapshots page metadata and at most 128 immutable event references under the journal monitor. The JSON encoder runs after unlocking. Ring entries retain the existing immutable frame description. The same 16 fields are serialized into each flat JSON event, with different property ordering. The journal retains at most one encoded page, invalidates it on every append and drops a superseded encoding on publication. The idle and repeat cases measure reuse. Alternating cursors and active writers pay encoding costs. Alternating cursors and a changing page measured 1.37× and 1.47×. A moving page used 684 → 546 KiB/op. The synchronized writer/reader batch measured 1.33× [1.24–1.45]. Append alone took 37.63 → 35.81 ns/op (1.05× [1.00–1.08]). Repeated requests at the same cursor return a cached string. Their 7655.63× ratio excludes copying the string to a socket. The sixth interval lacked normalized allocation in 0 of 72 forks. All five pre-teardown values were present on both sides.

The first [flat-copy version](../reports/performance-audit/activity-journal-2026-12-29/flat.json) copied six frame attributes into each event and measured 0.94× for append. Two independent 24-fork comparisons used that version as their baseline and the same `journal-write` subset with the settings above. [Checking for a non-null cache](../reports/performance-audit/activity-journal-2026-12-29/invalidate.json) before clearing it measured 0.94× for append and 0.93× for the moving page. We kept the unconditional clear. [Sharing the description](../reports/performance-audit/activity-journal-2026-12-29/description.json) measured 1.07× and 0.96× respectively. It reduces append allocation by 24 B/op while keeping one small description reachable per distinct event until eviction. The main table measures the final layout directly against A.

```sh
git worktree add --detach reports/local/journal-base 0169a354c0ce36c3d4e1d6da9b70a5432c58f68c
(cd reports/local/journal-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/journal.json --base reports/local/journal-base --collect journal
python3 scripts/paired_workload.py reports/performance-audit/activity-journal-2026-12-29/paired.json
```

## Bounded SSE line parsing

`SseStreamProbe` opens a synthetic response, decodes strict UTF-8, assembles events, parses JSON, checks every emitted delta in order and requires `[DONE]`. Each operation processes a complete response. The one-event case has a single ASCII delta. The next four cases have 128 events with ASCII, Unicode and CR, seven-byte fragments and CRLF, or two data lines per event. Each long-input case contains eight deltas and either a 32 KiB comment per event or 16 KiB of text per event. Divide B/op by each event count for amortized allocation. This benchmark excludes HTTP, provider wait and model generation.

Baseline `94d921a` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/sse-stream-2026-12-29/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `one` | 1989.23 [1942.88–2023.73] | 1212.44 [1158.91–1254.62] | 1.64× [1.57–1.72] | 27776.02 → 26877.35 |
| `ascii` | 129358.13 [125551.49–134387.35] | 47953.50 [44569.63–49014.76] | 2.70× [2.64–2.80] | 314361.53 → 246432.57 |
| `unicode-cr` | 140839.05 [127453.97–175429.03] | 56900.46 [52719.70–59079.77] | 2.48× [2.27–2.65] | 392177.66 → 265000.67 |
| `fragmented` | 156692.66 [147123.31–169008.73] | 71628.67 [67503.15–75767.60] | 2.19× [2.00–2.36] | 391145.85 → 265000.85 |
| `multiline` | 154803.27 [146267.57–165661.79] | 48701.12 [42829.48–54533.99] | 3.18× [3.06–3.28] | 347273.82 → 246456.57 |
| `comment-32k` | 3513642.91 [3147169.82–4488444.30] | 116136.83 [112211.11–126495.85] | 30.37× [25.84–34.22] | 899449.62 → 40862.70 |
| `payload-16k` | 1714932.57 [1650334.99–1807865.16] | 196700.64 [189617.26–209749.07] | 8.72× [8.42–9.12] | 1010762.94 → 433026.33 |

The reader owns delimiter state across chunks. A CR terminates the line immediately. It counts ignored comments without copying them, reads complete lines in place and reuses one bounded array for split fields. The lexer checks line and combined event limits. The chat parser retains JSON, delta emission and completion. One delta measured 1.64× [1.57–1.72]. For 128 deltas the ASCII, Unicode CR and fragmented cases measured 2.70×, 2.48× [2.27–2.65] and 2.19×. With long comments and large text the ratios were 30.37× and 8.72×. Large text used 987 → 423 KiB/op. A separate loopback run of `SseCrStreamingSoakIT` on each revision required each of 6000 Unicode deltas before the next producer write over 60 seconds, a single turn boundary, and completion before producer EOF. Both passed. These checks establish delivery and ordering. The producer controls the rate.

The [first candidate](../reports/performance-audit/sse-stream-2026-12-29/initial.json) joined split lines with a new builder for each field. It measured 13.39× for long comments but increased allocation, 878 → 1182 KiB/op. The final table compares the bounded lexer directly to the same baseline. Counting comments in place changed that result to 878 → 40 KiB/op. The two experiments used 84 fresh JVMs each.

```sh
git worktree add --detach reports/local/sse-base 94d921a70b561d84ac01f454af7c5a39eba804d3
(cd reports/local/sse-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/sse.json --base reports/local/sse-base --collect sse
python3 scripts/paired_workload.py reports/performance-audit/sse-stream-2026-12-29/paired.json
```

## Whole-frame PCM energy decisions

`VadFrameProbe` resets the detector before each prebuilt 16 kHz mono PCM16 frame. It verifies the onset decision against the original normalized sum, event order and identity of the forwarded audio. Sizes are 640, 3840 and 32000 bytes (20, 120 and 1000 ms). Quiet samples have magnitude below 64. Active samples range from 4096 to 20479 with deterministic random signs. Tail cases have active samples only in the last tenth. Near-threshold samples have magnitude 656. The threshold is 0.02. This measures synthetic frame decisions after reset. It excludes frame construction, microphone capture, transport, recognition quality and waiting for the PCM frame to arrive.

Baseline `e10c602` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/pcm-energy-2026-12-29/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `quiet-640` | 256.62 [249.39–260.77] | 147.95 [146.13–149.63] | 1.73× [1.72–1.76] | 0.00 → 0.00 |
| `active-640` | 258.88 [253.47–262.80] | 6.61 [6.52–6.78] | 39.19× [38.71–39.49] | 0.00 → 0.00 |
| `tail-640` | 257.38 [251.41–262.12] | 148.85 [146.30–154.53] | 1.73× [1.70–1.75] | 0.00 → 0.00 |
| `quiet-3840` | 1712.09 [1660.35–1753.99] | 784.94 [771.26–810.81] | 2.18× [2.16–2.20] | 56.02 → 0.01 |
| `active-3840` | 1709.39 [1672.68–1746.54] | 6.65 [6.56–6.73] | 257.17× [254.41–260.72] | 56.02 → 0.00 |
| `tail-3840` | 1719.10 [1674.91–1763.54] | 715.72 [703.10–730.18] | 2.40× [2.38–2.42] | 56.02 → 0.01 |
| `quiet-32000` | 14385.20 [14078.68–14692.24] | 6400.29 [6317.10–6485.11] | 2.25× [2.23–2.27] | 56.17 → 0.07 |
| `active-32000` | 14419.03 [14064.70–15030.72] | 35.07 [34.42–36.33] | 411.16× [401.17–417.78] | 72.17 → 0.00 |
| `tail-32000` | 14391.98 [14021.41–14688.17] | 5827.44 [5695.31–6015.84] | 2.47× [2.45–2.49] | 63.25 → 0.07 |
| `near-32000` | 14453.32 [14015.37–14864.10] | 6435.19 [6303.69–6565.29] | 2.25× [2.21–2.31] | 63.18 → 0.07 |

The squared sum of at most 8388608 PCM16 samples is at most 2 to the power of 53 and is exactly representable as a double. A packed read supplies four signed samples at a time. Each square is widened before summation. After the first 8 samples and every subsequent batch of up to 64, the detector checks partial sums against the denominator for the entire frame and confirms with the original inclusive RMS test. More samples cannot decrease the sum. Larger frames preserve sequential floating-point summation. Active frames measured 39.19× [38.71–39.49], 257.17× [254.41–260.72] and 411.16× [401.17–417.78] in increasing size order. Quiet frames at the shortest and longest sizes measured 1.73× [1.72–1.76] and 2.25× [2.23–2.27]. In the longest frame, activity confined to the tail measured 2.47× [2.45–2.49] and the near-threshold control measured 2.25× [2.21–2.31]. The largest gain requires enough early energy relative to the entire frame. The decision occurs after receipt of the full immutable frame.

The [first candidate](../reports/performance-audit/pcm-energy-2026-12-29/initial.json) checked every 32 samples. It measured 15.12× and 1.70× for active and quiet 20 ms frames, 100.08× for 120 ms active frames and 448.58× for 1000 ms active frames. The revised batches favor the shorter active inputs. The first candidate had the higher mean ratio for 1000 ms active frames. The two experiments used 120 fresh JVMs each with the same baseline and probe. The table compares the revised batching directly to that baseline.

```sh
git worktree add --detach reports/local/vad-base e10c602fcd17cfebcb5d967c4a497caaa977338d
(cd reports/local/vad-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/vad.json --base reports/local/vad-base --collect vad
python3 scripts/paired_workload.py reports/performance-audit/pcm-energy-2026-12-29/paired.json
```

## Buffered provider responses

`ResponseBytesProbe` opens a bounded synthetic response, reads the complete body, checks every byte and EOF and closes the response. The fixed cases provide an exact length to B. Chunked cases provide no length and return at most 4096 bytes per read. The fragmented case returns at most seven. Names give payload size in bytes. One 8 MiB budget applies per response. The test excludes HTTP parsing, scheduling, provider time, JSON decoding and immutable audio construction.

Baseline `264a70d` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/buffered-response-2026-12-29/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `fixed-96` | 323.71 [318.08–328.37] | 30.55 [30.08–31.22] | 10.60× [10.53–10.68] | 8592.00 → 224.00 |
| `fixed-640` | 473.55 [470.63–477.88] | 55.60 [53.75–57.64] | 8.52× [8.33–8.78] | 9680.01 → 768.00 |
| `fixed-48000` | 9387.19 [9163.55–9677.92] | 2688.35 [2605.86–2795.94] | 3.49× [3.47–3.53] | 179328.11 → 48128.03 |
| `fixed-1048576` | 175001.60 [172366.18–185788.46] | 100907.88 [100474.84–101550.16] | 1.73× [1.71–1.78] | 3146050.06 → 2031809.19 |
| `chunked-96` | 324.26 [317.09–337.60] | 65.54 [64.34–66.75] | 4.95× [4.87–4.99] | 8592.00 → 752.00 |
| `chunked-48000` | 8519.91 [8344.53–8636.54] | 7705.41 [7659.39–7763.57] | 1.11× [1.09–1.12] | 183440.10 → 178816.09 |
| `chunked-1048576` | 150477.95 [149058.32–156010.27] | 103023.95 [102443.05–103350.27] | 1.46× [1.45–1.48] | 3150161.78 → 2096945.22 |
| `fragmented-8192` | 10591.40 [10482.66–10893.22] | 7850.23 [7780.13–7943.20] | 1.35× [1.34–1.36] | 33024.12 → 16064.09 |

Only speech and transcription materialize complete responses. An initial reservation is capped at 65536 bytes and grows only after receiving further data. A length hint cannot suppress the EOF check, truncate a response or override the byte limit. Both bulk reads and the extra byte check must still pass the interruption and deadline checks after EOF. Streaming chat keeps its incremental reader. Fixed 96-byte and 48000-byte responses measured 10.60× [10.53–10.68] and 3.49× [3.47–3.53]. Allocation for the latter was 179328 → 48128 B/op. At 1 MiB, fixed and chunked cases measured 1.73× [1.71–1.78] and 1.46× [1.45–1.48]. The 96-byte chunked case measured 4.95× [4.87–4.99] and seven-byte fragments measured 1.35× [1.34–1.36].

```sh
git worktree add --detach reports/local/response-base 264a70de019a56bfd99a239c0db4dc8c490352d6
(cd reports/local/response-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/response.json --base reports/local/response-base --collect response
python3 scripts/paired_workload.py reports/performance-audit/buffered-response-2026-12-29/paired.json
```

## Session construction and transport timers

On `4a3342e` (A) factories ran on the Netty event loop after upgrade. Four of five initial socket tests failed with a blocked factory. Idle timeout, ping, drain timeout, reset during startup and transport shutdown must be able to progress. B moves construction onto the existing owner worker and uses the same bounded queue from the start. No extra executor or staging buffer is required. Both versions preflight synchronously before bind. The registry still serializes factory calls in this comparison.

The [measurements and hashes](../reports/performance-audit/session-assembly-2026-12-29/paired.json) cover the two packaged server JARs and a common `SessionRoundTrip` client. Every operation opens TCP, checks HTTP upgrade and a tagged pong, checks the precise text and `end` echoes and close `1000`, then checks all server gauges returned to zero and each created stage closed exactly once. Release polling parks for 25 µs between checks. `one`, `four` and `sixteen` count identity stages. `delay` adds one synthetic 5 ms sleep to construction of a single stage. The first table covers that entire exchange. The second stops at the verified pong, including connection setup.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap, one outstanding session. Each case uses 12 fresh JVMs (ABBA, BAAB, ABBA) with 64 warmups and 192 measured sessions each. Times and CPU are µs per exchange. A and B show the average and range of six process means. A/B shows the mean and range of three block ratios. Arrows compare averages of per-process statistics including percentiles, all-thread allocation and process CPU for both peers. The cold column gives the first warmup in ms, after server startup.

| Case | Full A µs | Full B µs | A/B | P50 µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 769.12 [753.79–785.36] | 779.94 [739.10–822.45] | 0.99 [0.95–1.04] | 735.18 → 749.24 | 1408.78 → 1416.57 | 1974.48 → 2021.11 | 46.17 → 46.18 | 53.90 → 52.70 |
| `four` | 789.23 [747.91–857.07] | 781.55 [749.19–822.74] | 1.01 [0.95–1.07] | 736.15 → 743.43 | 1993.83 → 1422.83 | 2017.15 → 1997.65 | 47.53 → 47.56 | 53.64 → 53.48 |
| `sixteen` | 766.53 [732.32–795.26] | 783.51 [745.61–814.09] | 0.98 [0.96–1.00] | 737.53 → 751.69 | 1469.71 → 1671.90 | 2174.19 → 2160.45 | 53.48 → 53.34 | 54.07 → 53.34 |
| `delay` | 8737.21 [8649.77–8840.83] | 8814.93 [8735.30–8869.66] | 0.99 [0.99–0.99] | 8827.64 → 8752.68 | 13605.13 → 12038.01 | 4631.46 → 4517.81 | 46.18 → 46.10 | 61.46 → 55.38 |

| Case | Pong A µs | Pong B µs | A/B | P99 µs |
| --- | ---: | ---: | ---: | ---: |
| `one` | 486.73 [464.96–511.21] | 498.38 [448.60–535.92] | 0.98 [0.90–1.07] | 993.31 → 955.85 |
| `four` | 499.42 [464.53–547.69] | 498.41 [463.36–543.38] | 1.00 [0.91–1.07] | 1341.71 → 972.50 |
| `sixteen` | 480.42 [450.30–517.85] | 501.44 [460.70–533.53] | 0.96 [0.91–1.00] | 1061.37 → 1199.15 |
| `delay` | 8184.89 [8070.85–8298.52] | 1177.02 [1105.88–1214.21] | 6.96 [6.82–7.09] | 12507.06 → 3546.36 |

With the synthetic delay the first heartbeat improved 6.96×. The full exchange still waits for construction and took 78 µs longer on average. For sixteen cheap stages the full mean rose 17 µs and P99 rose 202 µs. The change keeps the event loop responsive to timers and control frames. No general throughput gain follows from these results. Separate JFR runs of the entire sixteen-stage process yielded only 7 and 6 CPU samples, too few for attribution. Byte arrays led sampled allocations in both. There were 3 and 2 GC pauses totaling 14.30 and 3.48 ms, including startup.

```sh
git worktree add --detach reports/local/assembly-base 4a3342e2de3c5106be9d1d5297dfe484a9e2bfcd
(cd reports/local/assembly-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/assembly.json --base reports/local/assembly-base --collect assembly
python3 scripts/paired_transport.py reports/performance-audit/session-assembly-2026-12-29/paired.json
```

## Plugin creation under contention

`RegistryCreateProbe` calls `PluginRegistry.create`, checks the returned implementation and closes each processor. The three cases use a synthetic legacy factory, the standard echo and an evaluator with 32 required phrases. Single calls run on the benchmark thread. The corresponding `-8` cases each submit eight tasks to one shared worker pool and wait for all results. Each task creates 256 cheap processors or 8 evaluators. Batch times and allocation include scheduling and teardown of every created processor. An extra sixth measurement per fork includes worker teardown and is archived separately.

Baseline `39df0f9` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/plugin-creation-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `legacy` | 11.97 [11.75–12.08] | 10.80 [10.68–10.86] | 1.11× [1.10–1.11] | 56.00 → 0.00 |
| `echo` | 13.86 [13.64–14.05] | 8.98 [8.91–9.03] | 1.54× [1.54–1.55] | 80.00 → 40.00 |
| `policies` | 8765.12 [8647.72–8880.77] | 8819.85 [8683.22–9236.64] | 0.99× [0.98–1.00] | 48077.44 → 48032.10 |
| `legacy-8` | 141789.18 [140126.81–143847.21] | 65769.23 [64742.47–66951.80] | 2.16× [2.12–2.19] | 115613.91 → 1368.37 |
| `echo-8` | 164945.53 [159418.45–169981.40] | 35802.07 [35619.51–36451.48] | 4.61× [4.55–4.70] | 164761.75 → 82716.95 |
| `policies-8` | 746883.08 [740366.21–753287.88] | 191687.42 [187819.94–202315.99] | 3.90× [3.82–3.97] | 3079656.16 → 3076640.47 |

Successful lookups go straight to the concurrent map. Insertion, listing and a second lookup on misses use its private monitor. Legacy callbacks keep per-registry serialization. The ten bundled factories explicitly allow concurrent creation. This affects stage setup, outside frame dispatch. With one caller the legacy, echo and policy cases measured 1.11× [1.10–1.11], 1.54× [1.54–1.55] and 0.99× [0.98–1.00]. With eight workers the corresponding ratios were 2.16× [2.12–2.19], 4.61× [4.55–4.70] and 3.90× [3.82–3.97]. A shared registry still serializes legacy calls. Results depend on factory work and contention. Hits use the concurrent map directly. Separate JFR runs for `policies-8` included startup, two 1 s warmups and three 1 s measurements with the same non-forked probe. Among the leading CPU frames, `Pattern` compilation methods accounted for at least 167 and 308 samples. The two runs recorded 62 and 236 GC pauses totaling 46.97 and 154.03 ms. The faster side processed more batches in the same time.

[The first variant](../reports/performance-audit/plugin-creation-2026-12-30/monitor.json) used the same baseline, fixture sources and settings, with a monitor on every lookup. The single legacy result was 0.85× [0.84–0.85]. With eight workers, echo was 1.49× [1.47–1.50] and legacy was 1.11× [1.06–1.17]. Both experiments compare with the original registry. Their ratios do not compound. Single echo creation allocated 24 bytes in the first variant and 40 in the selected one, versus 80 at baseline. The selected version favors concurrent lookup.

```sh
git worktree add --detach reports/local/registry-base 39df0f926d23754a9f4a59b00d886fa4f5bed2bd
(cd reports/local/registry-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/registry.json --base reports/local/registry-base --collect registry
python3 scripts/paired_workload.py reports/performance-audit/plugin-creation-2026-12-30/paired.json
```

## Cancellation during repeated turn interrupts

`ResetCycleProbe` measures one completed interrupt of a persistent session with 0, 1, 4 or 64 live asynchronous handles. Registration, worker handoff, the cancellation callbacks and the processor reset are included. The caller waits for registration before interrupting and for reset before starting the next cycle. The probe checks release counts, stale rejection, exact resets and final input accounting. The sixth measurement, including teardown, is kept separately.

Baseline `6f1ddca` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/cancellation-reset-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `0` | 6605.80 [6492.61–6678.19] | 6673.11 [6337.57–6784.72] | 0.99× [0.98–1.01] | 85.68 → 85.69 |
| `1` | 12614.86 [12367.58–12779.29] | 12673.78 [12455.38–13184.51] | 1.00× [0.98–1.02] | 356.42 → 368.36 |
| `4` | 12536.48 [12273.70–12706.82] | 12429.06 [12274.55–12665.11] | 1.01× [1.00–1.02] | 976.35 → 960.34 |
| `64` | 35227.88 [34349.32–36085.03] | 35114.40 [34740.74–35880.32] | 1.00× [1.00–1.01] | 12993.92 → 13505.80 |

The paired workload runs non-overlapping cycles so the same correctness checks hold on both sides. Separate latch-controlled failures cover repeated interrupts during release, stale interrupt flags and terminal close. In increasing order of live handles, the observed ratios were 0.99× [0.98–1.01], 1.00× [0.98–1.02], 1.01× [1.00–1.02], 1.00× [1.00–1.01]. The allocation comparison with 64 handles was 12994 → 13506 B/op. The results include scheduling and synchronization on both sides.

```sh
git worktree add --detach reports/local/cancel-cycle-base 6f1ddca551cfac85b2c5a3d3ae5f93a8843867ad
(cd reports/local/cancel-cycle-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/cancel-cycle.json --base reports/local/cancel-cycle-base --collect cancel-cycle
python3 scripts/paired_workload.py reports/performance-audit/cancellation-reset-2026-12-30/paired.json
```

## Response deadlines during delayed cancellation

`ProviderDeadlineProbe` issues a fresh loopback POST through a reused processor. Chat reads a chunked response with 1 or 128 ordered Unicode deltas and a completion event. Speech reads 640 or 48000 seeded PCM bytes with a fixed length. Every exchange checks the request count, each output and its order, all PCM bytes, sample rate and channels, and the turn boundary. All cases use a 10 s body limit. The `-idle` cases also set a 5000 ms idle limit. Measurements include both HTTP peers, request serialization and all checks. Each fork includes an extra sixth measurement with worker teardown, archived separately. No live provider or model ran.

Baseline `bc073c0` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/body-deadline-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `chat-1` | 130841.76 [129687.57–132823.57] | 133719.40 [125208.56–155642.54] | 0.98× [0.92–1.02] | 82228.22 → 82065.97 |
| `chat-128` | 190446.80 [187805.64–192597.89] | 195614.26 [193002.25–198145.70] | 0.97× [0.96–0.98] | 328105.32 → 328146.68 |
| `chat-128-idle` | 191815.01 [188754.22–200242.45] | 194046.22 [190673.38–199530.90] | 0.99× [0.96–1.01] | 327945.02 → 328025.46 |
| `speech-640` | 128324.67 [123548.91–131611.21] | 127795.92 [124539.16–130685.45] | 1.00× [0.98–1.03] | 51082.34 → 51192.20 |
| `speech-48000` | 139232.34 [137329.01–141721.02] | 138923.90 [136204.50–140234.91] | 1.00× [1.00–1.00] | 194296.49 → 194112.65 |
| `speech-48000-idle` | 143506.94 [136516.61–159885.98] | 142062.34 [136628.15–150901.39] | 1.01× [0.97–1.09] | 194408.69 → 193906.40 |

A test holds the scheduled cancellation worker. On A, stalled reads with and without idle timeout were still waiting after three times the one-second body budget. Buffered bytes and late SSE output were accepted. B checks the same elapsed budget in blocking waits and before delivering buffered data or declaring success. Scheduled close remains available to release a stalled connection while the worker is busy. With one and 128 deltas, normal chat exchanges measured 0.98× [0.92–1.02] and 0.97× [0.96–0.98]. The same 128 deltas with the idle limit enabled measured 0.99× [0.96–1.01]. Speech with 640 and 48000 bytes measured 1.00× [0.98–1.03] and 1.00× [1.00–1.00], with 1.01× [0.97–1.09] for 48000 bytes with idle timing. Interpreting these as isolated clock costs would ignore HTTP scheduling and peer work.

```sh
git worktree add --detach reports/local/deadline-base bc073c0c39ef9acb0e0b813a782772422b28bf4c
(cd reports/local/deadline-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/deadline.json --base reports/local/deadline-base --collect deadline
python3 scripts/paired_workload.py reports/performance-audit/body-deadline-2026-12-30/paired.json
```

## Asynchronous handle ownership

`HandleRetirementProbe` fills a persistent session with 1, 64 or 512 live operations. The caller completes the batch in seeded random or reverse order after registration. It checks that capacity recovers, retired output is rejected and the final counts include every input. Times and bytes cover a whole batch, including worker handoff.

Baseline `d930174` (A) and candidate (B) use the same [first fixture](../reports/performance-audit/async-retirement-2026-12-30/paired.json) and [second fixture](../reports/performance-audit/async-releases-2026-12-30/paired.json) on separate server JARs. Both archives include all iterations and SHA-256 hashes for sources and artifacts. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, JMH 1.37, 512 MiB fixed heap and one caller with GC profiling. Each JVM runs 3 × 500 ms warmup, then 5 × 500 ms measurement. The sixth iteration with teardown is archived separately for fixtures that own workers. Times show the mean and range of six JVM means per side. A/B reports the mean and range of three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `random-1` | 6661.10 [6507.94–6749.39] | 6770.57 [6533.94–6916.49] | 0.98× [0.97–1.00] | 232.07 → 192.07 |
| `random-64` | 31112.31 [30207.59–32016.74] | 18683.34 [18419.75–18899.41] | 1.67× [1.63–1.71] | 12096.50 → 8257.04 |
| `random-512` | 193520.60 [192480.12–195305.11] | 107987.64 [103371.91–118363.40] | 1.79× [1.72–1.84] | 98434.73 → 65813.61 |
| `reverse-512` | 194702.33 [190892.22–197538.28] | 104786.16 [103137.16–106591.60] | 1.86× [1.84–1.87] | 98444.41 → 65689.08 |

Random completion in increasing batch sizes measured 0.98× [0.97–1.00], 1.67× [1.63–1.71] and 1.79× [1.72–1.84]. Reverse completion measured 1.86× [1.84–1.87]. Allocation for the smallest and largest random batches was 232 → 192 B/op and 98435 → 65814 B/op. One completion cost 0.11 µs more on average. The second comparison reuses `ResetCycleProbe`. It checks registration, interruption, cancellation counts, processor reset and stale rejection with 0 through 64 live operations.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `0` | 6583.35 [6424.20–6822.08] | 6590.47 [6383.62–6784.41] | 1.00× [0.98–1.02] | 69.65 → 80.32 |
| `1` | 12529.05 [12374.23–12670.94] | 13099.99 [12773.06–13453.61] | 0.96× [0.93–0.98] | 368.41 → 296.34 |
| `4` | 12401.35 [12254.66–12593.42] | 11878.39 [11801.49–11948.81] | 1.04× [1.04–1.05] | 992.38 → 736.37 |
| `64` | 35080.74 [34511.67–35400.72] | 24104.00 [23019.45–25906.14] | 1.46× [1.40–1.50] | 13505.86 → 8356.34 |

With 0, 1, 4 and 64 operations, reset ratios were 1.00× [0.98–1.02], 0.96× [0.93–0.98], 1.04× [1.04–1.05] and 1.46× [1.40–1.50]. A 64-handle reset allocated 13506 → 8356 B/op. One live operation cost 0.57 µs more in the mean with 72 fewer bytes. The control without operations had similar timing with 11 extra bytes on average. The session creates the ordered handle list only when needed. Every retirement drops both links and the action, so a cached callback cannot reach neighbouring handles. Queued releases are owned by the session. A separate test holds the session lock after replacement work starts. Late completion, failure, status and emission attempts no longer wait for that lock. The timing above measures ordinary cycles without an artificially held lock.

In separate JFR diagnostics (2 × 1 s warmup and 3 × 1 s measurement), `LockSupport.unpark` led CPU samples on both 512-operation runs. Set entries and weak references left the top three sampled allocation sites on the 64-operation reset. Full recording GC counts and summed pauses were 9 → 11 and 10.52 → 11.62 ms on random completion, 6 → 7 and 7.43 → 9.09 ms on reset. Fixed-time recordings cover different numbers of operations.

```sh
git worktree add --detach reports/local/retirement-base d930174158aeca9ff70e9af419e0c0dc0f70d2ff
(cd reports/local/retirement-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for key in retirement cancel-cycle; do
  python3 scripts/paired_workload.py "reports/local/$key.json" --base reports/local/retirement-base --collect "$key"
done
python3 scripts/paired_workload.py reports/performance-audit/async-retirement-2026-12-30/paired.json
python3 scripts/paired_workload.py reports/performance-audit/async-releases-2026-12-30/paired.json
```

## Reading chat deltas without a JSON tree

`SseStreamProbe` checks ordered text through the byte budget, UTF-8 decoder, line and event limits, JSON parser and completion marker. The synthetic stream has no network or timer. The single-event case has one delta, the large comment and payload cases have 8, and the rest have 128. B reuses a bounded character buffer and reads only `choices[0].delta.content` as text, while still validating the rest of each JSON event before delivery.

The [parser](../reports/performance-audit/chat-events-2026-12-30/paired.json) compares against `f2a647c` and the [HTTP workload](../reports/performance-audit/chat-loopback-2026-12-30/paired.json) against `bc073c0` (A). Both load the same candidate JAR (B). Both archives include all iterations and SHA-256 hashes for sources and artifacts. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, JMH 1.37, 512 MiB fixed heap and one caller with GC profiling. Each JVM runs 3 × 500 ms warmup, then 5 × 500 ms measurement. The sixth iteration with teardown is archived separately for fixtures that own workers. Times show the mean and range of six JVM means per side. A/B reports the mean and range of three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `one` | 1159.66 [1139.33–1206.62] | 966.82 [953.02–992.80] | 1.20× [1.18–1.23] | 26881.35 → 26016.01 |
| `ascii` | 47931.06 [45310.47–50679.23] | 28037.94 [27736.41–28209.06] | 1.71× [1.66–1.76] | 246416.56 → 123552.33 |
| `unicode-cr` | 52675.05 [51838.66–53301.00] | 38458.71 [38257.18–38682.46] | 1.37× [1.36–1.38] | 264984.62 → 127648.45 |
| `fragmented` | 69215.39 [68832.71–69845.79] | 53601.30 [52253.55–54808.20] | 1.29× [1.27–1.31] | 264984.82 → 127648.63 |
| `multiline` | 48351.46 [43964.77–49844.45] | 28337.65 [27918.37–28925.49] | 1.71× [1.64–1.76] | 246440.57 → 123552.33 |
| `comment-32k` | 111180.62 [110705.80–111980.48] | 109731.36 [108918.45–110689.35] | 1.01× [1.01–1.02] | 40889.31 → 33137.29 |
| `payload-16k` | 194682.97 [184839.88–201075.56] | 156913.45 [156519.13–157379.71] | 1.24× [1.21–1.26] | 433034.30 → 310961.85 |

One event measured 1.20× [1.18–1.23]. ASCII and Unicode measured 1.71× [1.66–1.76] and 1.37× [1.36–1.38], allocating 246417 → 123552 B/op and 264985 → 127648 B/op. Seven-byte fragments measured 1.29× [1.27–1.31], multiline events 1.71× [1.64–1.76], large comments 1.01× [1.01–1.02] and large payloads 1.24× [1.21–1.26]. The second table replays the [original HTTP baseline](#response-deadlines-during-delayed-cancellation) including its server JAR. This comparison includes both the independent body deadline and the new parser. Each invocation performs one loopback POST. Speech controls use the same client without SSE.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `chat-1` | 142852.29 [130127.76–156457.51] | 138022.20 [128152.19–153254.27] | 1.04× [1.01–1.07] | 82280.46 → 80913.23 |
| `chat-128` | 210343.92 [187140.12–242111.78] | 183561.30 [173447.97–190252.72] | 1.15× [1.11–1.22] | 328134.31 → 191642.19 |
| `chat-128-idle` | 198621.03 [192784.10–204680.55] | 182151.84 [174159.93–194725.14] | 1.09× [1.08–1.10] | 328210.15 → 191511.86 |
| `speech-640` | 134413.89 [126140.48–142637.88] | 137853.22 [124151.51–147916.18] | 0.98× [0.91–1.08] | 50986.24 → 51321.49 |
| `speech-48000` | 148159.98 [138488.91–158434.31] | 151021.60 [141282.78–159453.65] | 0.98× [0.94–1.02] | 194502.20 → 194405.42 |
| `speech-48000-idle` | 154167.64 [139708.65–162700.08] | 145645.13 [135107.93–162945.78] | 1.06× [1.03–1.11] | 194375.93 → 194120.22 |

At 1 and 128 deltas, HTTP exchanges measured 1.04× [1.01–1.07] and 1.15× [1.11–1.22]. The 128-delta exchange allocated 328134 → 191642 B/op. Enabling the read idle limit for the longer response measured 1.09× [1.08–1.10]. The fixture uses a local HTTP peer with synthetic responses.

Separate JFR runs (2 × 1 s warmup and 3 × 1 s measurement) showed the leading CPU sample in the Unicode case moving from UTF-8 decoding to JSON field parsing. `LinkedHashMap` entries led sampled allocation in A and `JsonReadContext` in B. The whole recordings counted 79 → 51 collections and 70.59 → 53.43 ms of summed GC pauses. In the 128-event HTTP case, byte arrays led sampled allocation on both sides, with 25 → 17 collections and 46.31 → 37.82 ms of pauses. These fixed-time observations include startup and different amounts of work.

The short speech control measured 0.98× [0.91–1.08]. This case contains no chat parsing. A separate [12-process repeat](../reports/performance-audit/speech-control-2026-12-30/paired.json) ran that case alone with the same artifacts, settings and order. It measured 1.00× [0.97–1.05], with 51121 → 51109 B/op. Speech with 48,000 bytes measured 0.98× [0.94–1.02]. The full HTTP comparison includes deadline handling and process variability. It cannot isolate the effect of a change on the speech path.

```sh
git worktree add --detach reports/local/events-base f2a647c75dda3670db83c6444fb6950487e4bf6d
git worktree add --detach reports/local/events-http-base bc073c0c39ef9acb0e0b813a782772422b28bf4c
./mvnw -B -ntp -DskipTests clean package
for key in events events-http; do
  (cd "reports/local/$key-base" && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
  python3 scripts/paired_workload.py "reports/local/$key.json" --base "reports/local/$key-base" --collect "$key"
done
python3 scripts/paired_workload.py reports/performance-audit/chat-events-2026-12-30/paired.json
python3 scripts/paired_workload.py reports/performance-audit/chat-loopback-2026-12-30/paired.json
python3 scripts/paired_workload.py reports/local/speech.json --base reports/local/events-http-base --collect speech-control
python3 scripts/paired_workload.py reports/performance-audit/speech-control-2026-12-30/paired.json
```

## Transcription buffering and upload

`TranscriptionUploadProbe` reuses seeded immutable mono PCM16 frames at 16 kHz. Each operation appends a full synthetic utterance. The append-only cases finish by interrupting the processor. Before warmup they verify that discarded samples advance the timeline and the next upload contains only the next utterance. The four sizes use 16000 × 2, 500 × 320, 500 × 640 and 256 × 65536 bytes. The mixed case repeats 2, 318, 640 and 320 bytes 250 times. The three POST cases use 50 × 640, 500 × 640 and 256 × 65536 bytes. POST includes the boundary, local HTTP exchange, byte checks, final transcript and control output. Each request must have the expected multipart length, boundaries, WAV fields and PCM content. Frame construction is outside timing. The in-process fixture performs no speech recognition.

Baseline `a8f3d0c` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/transcription-upload-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `append-tiny` | 313500.05 [308900.92–318324.87] | 201063.32 [200067.42–203765.17] | 1.56× [1.54–1.58] | 449708.89 → 37683.10 |
| `append-320` | 26445.12 [25878.00–26693.88] | 15033.24 [14728.79–15264.17] | 1.76× [1.75–1.77] | 495592.43 → 187280.24 |
| `append-640` | 43191.18 [42097.63–43787.60] | 7350.85 [7273.07–7415.78] | 5.88× [5.80–5.93] | 982952.61 → 34760.10 |
| `append-mixed` | 61170.86 [60655.38–61475.07] | 29924.89 [29679.51–30108.78] | 2.04× [2.03–2.05] | 1320648.91 → 375072.42 |
| `append-large` | 2238981.28 [2223859.45–2273744.72] | 3490.45 [3465.36–3531.17] | 641.47× [635.30–646.51] | 50270460.40 → 18880.05 |
| `post-short` | 152472.92 [144915.76–158993.48] | 138385.05 [136143.56–145833.11] | 1.10× [1.09–1.11] | 383777.63 → 111973.20 |
| `post-long` | 429576.60 [413243.97–438752.10] | 265501.73 [260592.75–271707.72] | 1.62× [1.56–1.67] | 3273410.16 → 723104.70 |
| `post-limit` | 14931314.86 [13975996.94–15221454.65] | 9114622.14 [8913555.77–9346363.56] | 1.64× [1.56–1.69] | 167982929.63 → 33842234.58 |

The [first trial](../reports/performance-audit/transcription-trial-2026-12-30/paired.json) used the same original build. It omitted the 320-byte and mixed cases. The adapter owns stream timelines, format checks, byte admission and output order. `PcmUtterance` owns pending views, small blocks and multipart encoding. Each retained full block covers at least 512 bytes. The final body is a single array, with HTTP and peer costs still present. The worker teardown protocol records a sixth iteration separately and always uses the first five. With the first implementation `ba2a23d`, two-byte fragments cost 449709 → 933740 B/op. The final version reads by absolute offset, copies only partial blocks into a byte array and keeps independent read-only slices for full blocks. The new comparison measured 1.56× [1.54–1.58] with 449709 → 37683 B/op. For 320, 640 and 65536 bytes per frame, appending and interrupting measured 1.76× [1.75–1.77], 5.88× [5.80–5.93] and 641.47× [635.30–646.51]. Mixed sizes measured 2.04× [2.03–2.05]. The 640-byte case allocated 960 → 34 KiB/op. Including the local HTTP peer the short, ordinary and maximum POSTs measured 1.10× [1.09–1.11], 1.62× [1.56–1.67] and 1.64× [1.56–1.69]. The 16 MiB upload allocated 164046 → 33049 KiB/op.

```sh
git worktree add --detach reports/local/utterance-base a8f3d0c58af5292be1397856da975d7ce4a65928
(cd reports/local/utterance-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/utterance.json --base reports/local/utterance-base --collect utterance
python3 scripts/paired_workload.py reports/performance-audit/transcription-upload-2026-12-30/paired.json
```

## Outbound media encoding

`WireEncodeProbe` builds one outbound text WebSocket frame, applies the message byte limit, compares the full Netty buffer to a reference and releases it. Each side loads its own server codec and Netty implementation through method handles. Accepted payloads use the exact encoded size as the limit. The envelope carries 640 bytes of audio. The rejected cases use a 64 KiB image or 65536 ASCII characters at a 1024-byte limit. Inputs and reference messages are prepared outside timing. These are encoding costs, excluding the socket and network.

Baseline `7c3b096` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/outbound-frames-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `text` | 201.21 [197.25–204.08] | 201.77 [198.76–203.42] | 1.00× [0.98–1.02] | 1088.00 → 1088.00 |
| `unicode` | 4539.20 [4447.54–4657.30] | 4635.62 [4313.83–4766.16] | 0.98× [0.95–1.01] | 9400.05 → 9400.05 |
| `audio-640` | 1725.37 [1693.50–1751.14] | 1202.66 [1185.07–1213.42] | 1.43× [1.42–1.46] | 9576.02 → 2104.01 |
| `audio-32k` | 70926.82 [69567.84–72542.00] | 52121.65 [51841.19–52421.93] | 1.36× [1.35–1.39] | 471112.83 → 81049.77 |
| `image-64k` | 169396.78 [167052.71–171126.53] | 111373.81 [106172.71–114701.37] | 1.52× [1.47–1.59] | 1159162.01 → 160419.58 |
| `envelope` | 2164.92 [2129.03–2185.28] | 1538.25 [1528.47–1546.95] | 1.41× [1.40–1.41] | 10688.03 → 3048.02 |
| `reject-64k` | 107751.16 [105927.46–108755.55] | 4.43 [4.42–4.44] | 24331.92× [24021.16–24538.20] | 547310.60 → 0.00 |
| `transcript` | 613.32 [591.93–633.75] | 609.44 [583.40–645.43] | 1.01× [0.98–1.03] | 2760.01 → 2760.01 |
| `reject-text` | 72883.79 [72232.01–73498.34] | 3.20 [3.16–3.24] | 22808.58× [22561.83–22991.16] | 263100.86 → 0.00 |

The codec streams immutable buffer contents to the JSON writer. The adapter first checks the minimum base64 length, then wraps the exact UTF-8 array for media. Metadata with surrogate code units keeps the original text path to preserve Netty bytes. The transport still checks generation and reserves output under its ordering lock. Plain text and Unicode controls measured 1.00× [0.98–1.02] and 0.98× [0.95–1.01]. For accepted input the 640-byte audio, 32 KiB audio, 64 KiB image and wrapped audio cases measured 1.43× [1.42–1.46], 1.36× [1.35–1.39], 1.52× [1.47–1.59] and 1.41×. Image allocation changed by 1132 → 157 KiB/op. Early image rejection measured 24331.92× [24021.16–24538.20] with 547311 → 0 B/op. Early text rejection measured 22808.58×. Neither rejection ratio measures delivery.

```sh
git worktree add --detach reports/local/wire-base 7c3b0962a114a8f836a48ce71682248325c6d4a8
(cd reports/local/wire-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/wire.json --base reports/local/wire-base --collect wire
python3 scripts/paired_workload.py reports/performance-audit/outbound-frames-2026-12-30/paired.json
```

## Reusing a parallel processor after timeout

`ParallelJoinProbe` measures the success path after adding recovery. The case names give branches and outputs per branch. Ordinary caps match the output count with a minimum of one. Three additional `wide` controls declare `1_000_000` and emit one, eleven or 3001 frames per branch. One caller checks every output by identity and declaration order. All branches are synchronous. Recovery has separate latch tests, since intentionally waiting for a timer measures the configured budget. A sixth worker-teardown iteration is recorded separately on both sides. Statistics always use the first five.

Baseline `ac6b63b` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/parallel-deadline-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `1-0` | 6795.29 [6546.78–6863.69] | 6835.83 [6785.12–6884.68] | 0.99× [0.99–1.00] | 432.78 → 417.13 |
| `1-1` | 6676.78 [6580.96–6784.64] | 6844.53 [6810.41–6903.60] | 0.98× [0.96–0.99] | 537.45 → 464.99 |
| `4-1` | 10001.22 [9727.96–11087.67] | 9618.35 [9539.85–9752.37] | 1.04× [1.01–1.09] | 1264.61 → 975.91 |
| `8-4` | 12077.06 [11809.05–12891.82] | 11895.39 [11655.18–12112.51] | 1.02× [1.00–1.03] | 2275.42 → 1698.35 |
| `4-256` | 18327.20 [18139.94–18471.29] | 17371.11 [16911.32–17917.50] | 1.06× [1.05–1.07] | 23222.13 → 9494.73 |
| `2-4096` | 54978.12 [54766.78–55143.13] | 43169.83 [42124.66–47316.28] | 1.27× [1.23–1.30] | 133924.53 → 66485.40 |
| `1-1-wide` | 6704.33 [6599.13–6835.03] | 6783.22 [6682.94–6930.78] | 0.99× [0.98–1.00] | 537.82 → 496.46 |
| `4-11-wide` | 10325.31 [9926.73–11084.03] | 10167.96 [10051.96–10264.67] | 1.02× [0.99–1.05] | 1746.86 → 1778.95 |
| `2-3001-wide` | 45323.83 [43522.33–48653.61] | 36019.58 [34351.90–37499.31] | 1.26× [1.22–1.28] | 125170.52 → 90531.99 |

[Recovery tests](../ominicat-core/src/test/java/io/ominicat/core/ParallelDeadlineResetTest.java) include pre-output fallback, a late write by a branch ignoring cancellation, a failed reset, a reset that exceeds the next budget, an explicit reset, downstream timeouts and close. The [initial reset trial](../reports/performance-audit/parallel-deadline-trial-2026-12-30/paired.json) ran the six ordinary cases against the same baseline. The first version `aa7f068` measured 0.93× [0.89–1.00] for the largest join. The final version grows a private array only on demand, never beyond the configured cap. The synchronous sink is retired before handing the result to the parent. For one and four single-emission branches the comparisons measured 0.98× [0.96–0.99] and 1.04× [1.01–1.09]. Four single-emission branches allocated 1265 → 976 B/op. The largest join measured 1.27× [1.23–1.30], allocating 133925 → 66485 B/op. With a loose cap and 3001 outputs per branch, the comparison measured 1.26× [1.22–1.28] and 125171 → 90532 B/op.

```sh
git worktree add --detach reports/local/fork-reset-base ac6b63b7e988c3e7a04512b020222f2afed2441e
(cd reports/local/fork-reset-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/fork-reset.json --base reports/local/fork-reset-base --collect fork-reset
python3 scripts/paired_workload.py reports/performance-audit/parallel-deadline-2026-12-30/paired.json
python3 scripts/paired_workload.py reports/local/fork-steady.json --base reports/local/fork-reset-base --collect fork-steady
python3 scripts/paired_workload.py reports/performance-audit/parallel-steady-2026-12-30/paired.json
```

The candidate sometimes sped up during the measured part of large joins. A [second run with longer warmup](../reports/performance-audit/parallel-steady-2026-12-30/paired.json) checks all three large cases in 36 additional JVMs with the same host, inputs, JARs, heap and measurement settings. Each fork had 16 × 500 ms of warmup. The largest join measured 1.16× [1.12–1.18]. Both measurements remain in the report. Block ranges describe observed variation.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `4-256` | 18615.50 [18310.46–19431.20] | 17520.53 [17161.85–17764.49] | 1.06× [1.05–1.07] | 23221.70 → 9492.37 |
| `2-4096` | 54917.51 [54748.51–55055.99] | 47501.19 [46585.09–51157.22] | 1.16× [1.12–1.18] | 133924.08 → 66485.48 |
| `2-3001-wide` | 45913.64 [43578.98–48340.68] | 39597.12 [38225.33–40404.53] | 1.16× [1.14–1.17] | 125170.06 → 90533.52 |

## Session initialization deadline

The [48 process summaries and artifact fingerprints](../reports/performance-audit/session-initialization-2026-12-30/paired.json) compare `2c81011` (A) with the new code running with `initializationTimeoutSeconds: 10` (B). Each `SessionRoundTrip` operation opens one TCP connection, upgrades to WebSocket, verifies a ping and pong, text echo, `end`, close code `1000`, resource counters returning to zero and exactly one close per processor. The fixture waits 25 µs between resource polls. The numbered cases count pass-through stages. In `delay`, one factory sleeps for 5 ms. The first table covers complete calls, the second stops at the first verified pong. Both clocks include connection setup.

This comparison includes the cost of arming and disarming the timer. The timer never needs to fire in these measurements. Separate tests hold a factory open, send repeated pings and interrupts, accept `end` on either side of the two configured deadline lengths, delay the timer thread and reconnect using the only admission slot. Assembly before server binding and external services are outside the workload.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap, one outstanding session. Each case uses 12 fresh JVMs (ABBA, BAAB, ABBA) with 64 warmups and 192 measured sessions each. Times and CPU are µs per exchange. A and B show the average and range of six process means. A/B shows the mean and range of three block ratios. Arrows compare averages of per-process statistics including percentiles, all-thread allocation and process CPU for both peers. The cold column gives the first warmup in ms, after server startup.

| Case | Full A µs | Full B µs | A/B | P50 µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 761.44 [738.54–792.14] | 791.69 [729.05–897.19] | 0.96 [0.94–1.00] | 730.65 → 756.10 | 1553.08 → 1809.31 | 1978.63 → 2064.40 | 45.86 → 45.97 | 52.98 → 54.19 |
| `four` | 763.97 [742.67–786.30] | 783.84 [751.01–820.68] | 0.98 [0.93–1.01] | 727.33 → 752.11 | 1437.44 → 1509.88 | 2022.63 → 2050.89 | 47.01 → 47.10 | 53.15 → 53.49 |
| `sixteen` | 769.84 [748.98–804.51] | 782.74 [731.31–824.12] | 0.98 [0.94–1.02] | 739.65 → 745.35 | 1551.53 → 1826.95 | 2126.17 → 2142.39 | 51.75 → 51.85 | 53.33 → 53.21 |
| `delay` | 8819.74 [8689.24–8893.94] | 8851.36 [8764.51–8926.29] | 1.00 [0.99–1.01] | 8716.17 → 8761.34 | 12545.58 → 11460.81 | 4717.90 → 4625.62 | 45.82 → 45.94 | 56.13 → 56.63 |

| Case | Pong A µs | Pong B µs | A/B | P99 µs |
| --- | ---: | ---: | ---: | ---: |
| `one` | 481.79 [453.55–516.88] | 505.58 [453.41–568.33] | 0.95 [0.92–0.99] | 1123.86 → 1238.91 |
| `four` | 482.74 [462.07–514.64] | 507.53 [463.68–536.16] | 0.95 [0.89–1.01] | 970.08 → 986.83 |
| `sixteen` | 485.02 [465.84–529.21] | 502.45 [456.98–548.24] | 0.97 [0.87–1.05] | 1071.58 → 1174.44 |
| `delay` | 1192.56 [1146.08–1296.72] | 1213.35 [1168.76–1275.53] | 0.98 [0.94–1.04] | 4019.29 → 3275.59 |

For one stage the mean allocation difference was +110 B/session. For sixteen stages the average of per-process P99 values was 1551.53 → 1826.95 µs. With a delayed factory the full-session ratio was 1.00×. The scope includes both local peers. The numbers do not isolate clock reads or production capacity.

```sh
git worktree add --detach reports/local/startup-base 2c8101165d27651b2c8dd97aac63d8f5e459e138
(cd reports/local/startup-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/startup.json --base reports/local/startup-base --collect startup
python3 scripts/paired_transport.py reports/performance-audit/session-initialization-2026-12-30/paired.json
```

## Drain completion on a busy event loop

The [48 process summaries and artifact fingerprints](../reports/performance-audit/drain-completion-2026-12-30/paired.json) compare `5785969` (A) with the new worker checks (B). Both run with `drainTimeoutSeconds: 10`. Each `SessionRoundTrip` operation opens one TCP connection, upgrades to WebSocket, verifies a ping and pong, text echo, `end`, close code `1000`, resource counters returning to zero and exactly one close per processor. The fixture waits 25 µs between resource polls. The numbered cases count pass-through stages. In `delay`, one factory sleeps for 5 ms. The first table covers complete calls, the second stops at the first verified pong. Both clocks include connection setup.

Both variants arm the same budget on accepted end. The fixture measures timely completion. Three separate socket tests hold the event loop across a one-second drain deadline. The previous code delivered overdue output and also reported a successful close after overdue cleanup. The new tests require no late output and a single failure with close code `1011` in each of those cases. Output submitted in time with timely cleanup must still arrive before a normal close even if the socket flush is delayed.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap, one outstanding session. Each case uses 12 fresh JVMs (ABBA, BAAB, ABBA) with 64 warmups and 192 measured sessions each. Times and CPU are µs per exchange. A and B show the average and range of six process means. A/B shows the mean and range of three block ratios. Arrows compare averages of per-process statistics including percentiles, all-thread allocation and process CPU for both peers. The cold column gives the first warmup in ms, after server drain-late.

| Case | Full A µs | Full B µs | A/B | P50 µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 804.39 [790.57–814.56] | 806.46 [784.41–821.93] | 1.00 [0.99–1.00] | 775.30 → 781.40 | 1412.13 → 1404.37 | 2032.23 → 2082.87 | 45.93 → 45.98 | 52.60 → 52.09 |
| `four` | 805.04 [788.72–815.43] | 804.62 [790.76–822.12] | 1.00 [0.98–1.02] | 773.87 → 770.90 | 1584.31 → 1543.78 | 2102.26 → 2076.69 | 47.07 → 47.11 | 54.45 → 52.51 |
| `sixteen` | 816.68 [786.41–854.95] | 806.75 [783.79–829.16] | 1.01 [0.99–1.04] | 783.02 → 788.63 | 1406.36 → 1785.01 | 2127.93 → 2208.11 | 51.83 → 51.85 | 52.62 → 52.91 |
| `delay` | 8817.17 [8617.52–8906.20] | 8750.99 [8635.49–8874.15] | 1.01 [0.99–1.02] | 8723.03 → 8701.16 | 12411.15 → 11531.40 | 4818.77 → 4728.79 | 45.90 → 45.91 | 55.20 → 55.87 |

| Case | Pong A µs | Pong B µs | A/B | P99 µs |
| --- | ---: | ---: | ---: | ---: |
| `one` | 530.76 [519.04–541.78] | 530.79 [514.02–542.75] | 1.00 [0.99–1.01] | 971.69 → 924.64 |
| `four` | 531.10 [520.24–540.64] | 529.84 [515.56–546.45] | 1.00 [0.98–1.02] | 1008.35 → 938.62 |
| `sixteen` | 536.60 [508.42–565.72] | 527.52 [509.34–550.89] | 1.02 [0.98–1.06] | 931.41 → 1307.99 |
| `delay` | 1242.74 [1217.68–1273.59] | 1229.35 [1160.95–1302.95] | 1.01 [0.99–1.02] | 4394.03 → 3334.74 |

For one stage the mean allocation difference was +53 B/session. For sixteen stages the average of per-process P99 values was 1406.36 → 1785.01 µs. With a delayed factory the full-session ratio was 1.01×. The scope includes both local peers. The numbers do not isolate clock reads or production capacity.

At sixteen stages the candidate had a higher P99 in the first run, including the pong that precedes drain. A [second full matrix](../reports/performance-audit/drain-completion-repeat-2026-12-30/paired.json) uses identical source, artifacts, host, settings and sample counts in 48 more JVMs. The mean of per-process P99 values for complete sixteen-stage sessions was 1679.80 → 1676.24 µs on repeat. Each process contributed only 192 samples. These tail estimates are sensitive to individual delays.

| Case | Full A µs | Full B µs | A/B | P50 µs | P99 µs | Pong P99 µs | CPU µs | KiB/op |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 802.08 [791.14–815.40] | 795.91 [781.67–809.40] | 1.01 [1.00–1.01] | 773.70 → 774.04 | 1442.28 → 1505.46 | 907.83 → 1045.89 | 2085.23 → 2050.50 | 45.94 → 45.96 |
| `four` | 804.13 [790.20–822.36] | 796.84 [781.59–809.19] | 1.01 [0.98–1.03] | 774.92 → 771.53 | 1464.60 → 1549.03 | 1001.31 → 956.06 | 2072.13 → 2056.74 | 47.10 → 47.11 |
| `sixteen` | 822.45 [807.03–844.93] | 812.54 [792.10–834.46] | 1.01 [1.00–1.02] | 784.78 → 779.96 | 1679.80 → 1676.24 | 1092.63 → 1276.35 | 2228.14 → 2140.75 | 51.83 → 51.82 |
| `delay` | 8830.25 [8725.10–8915.79] | 8877.72 [8778.50–9014.25] | 0.99 [0.98–1.00] | 8764.26 → 8791.81 | 12124.34 → 12146.93 | 3815.71 → 3546.27 | 4795.76 → 4886.95 | 45.87 → 45.91 |

```sh
git worktree add --detach reports/local/drain-late-base 578596958065390ff959deed96cc9b9766ecd876
(cd reports/local/drain-late-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/drain-late.json --base reports/local/drain-late-base --collect drain-late
python3 scripts/paired_transport.py reports/local/drain-repeat.json --base reports/local/drain-late-base --collect drain-late
python3 scripts/paired_transport.py reports/performance-audit/drain-completion-2026-12-30/paired.json
python3 scripts/paired_transport.py reports/performance-audit/drain-completion-repeat-2026-12-30/paired.json
```

## Exact UTF-8 output buffers

`WireEncodeProbe` uses the server adapter on both sides. The accepted cases run at the exact wire limit. Each operation encodes a WebSocket text message, compares all Netty bytes to the original string constructor and releases the frame. The Unicode case mixes supplementary characters, Chinese, control characters and quotes. The two long text inputs contain 65536 ASCII characters and 10922 Chinese pairs. The rejection has 512 Chinese characters and a limit of 1024 bytes. Audio is an independent control. No socket or external provider is timed.

Baseline `e7c3cfe` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/text-buffer-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `text` | 202.39 [200.98–203.62] | 193.50 [190.76–195.96] | 1.05× [1.04–1.05] | 1088.00 → 944.00 |
| `unicode` | 4654.40 [4322.66–4960.87] | 3490.20 [3431.35–3735.84] | 1.33× [1.28–1.39] | 9400.05 → 5288.04 |
| `transcript` | 604.89 [597.35–608.43] | 547.12 [534.49–563.19] | 1.11× [1.08–1.12] | 2760.01 → 1720.01 |
| `text-envelope` | 677.82 [668.76–701.11] | 594.90 [585.35–600.30] | 1.14× [1.12–1.16] | 3064.01 → 2024.01 |
| `ascii-64k` | 117898.49 [117352.92–118215.22] | 100879.43 [100585.05–101186.58] | 1.17× [1.17–1.17] | 590921.39 → 328777.19 |
| `cjk-64k` | 55321.85 [54964.83–56402.37] | 43207.11 [42981.79–43478.99] | 1.28× [1.28–1.29] | 263144.65 → 132056.51 |
| `reject-utf8` | 510.95 [508.23–513.70] | 510.62 [508.79–512.20] | 1.00× [1.00–1.01] | 2416.01 → 2416.01 |
| `audio-640` | 1191.72 [1129.47–1210.29] | 1221.36 [1211.35–1242.59] | 0.98× [0.95–0.99] | 2104.01 → 2104.01 |

The original Netty string constructor counted UTF-8 length again and reserved worst-case capacity after the server had already checked the exact count. The adapter now passes the checked size to `reserveAndWriteUtf8` on a buffer of exactly that size. Short text, mixed Unicode and transcripts measured 1.05× [1.04–1.05], 1.33× [1.28–1.39] and 1.11× [1.08–1.12]. Mixed Unicode allocated 9400 → 5288 B/op. Long ASCII and Chinese text measured 1.17× [1.17–1.17] and 1.28× [1.28–1.29]. The audio control measured 0.98× [0.95–0.99].

```sh
git worktree add --detach reports/local/wire-text-base e7c3cfe9cf8ea68c30ee259edd15e6ad5e258738
(cd reports/local/wire-text-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/wire-text.json --base reports/local/wire-text-base --collect wire-text
python3 scripts/paired_workload.py reports/performance-audit/text-buffer-2026-12-30/paired.json
```

## Bundled result encoding

`ResultEncodingProbe` encodes the complete output string and compares it with the public codec on each operation. The six inputs are a step event, reports with 3 and 66 rules, the same 66-rule report in an envelope, 129 rules with evidence on every rule and a separate plugin with a decimal value. The smaller reports include evidence on two rules. Each matching rule carries eight Unicode excerpts. This isolates encoding after result construction, before UTF-8 conversion, WebSocket writes and network latency.

Baseline `0f0ae94` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/result-encoding-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `step` | 400.87 [396.92–408.28] | 239.18 [221.37–258.44] | 1.68× [1.66–1.70] | 1896.00 → 928.00 |
| `small` | 8907.57 [8726.49–9241.23] | 3167.30 [3093.01–3320.91] | 2.81× [2.73–2.89] | 24760.10 → 9272.04 |
| `wide` | 32767.89 [32411.64–33004.85] | 11249.86 [10925.42–11949.72] | 2.91× [2.85–2.95] | 87984.39 → 28120.13 |
| `wrapped` | 33354.91 [33122.17–33728.59] | 11614.86 [11466.05–11711.24] | 2.87× [2.86–2.89] | 89240.39 → 29376.14 |
| `dense` | 488843.19 [481382.89–495495.19] | 208439.66 [207041.55–209816.16] | 2.35× [2.33–2.37] | 1955368.54 → 1167035.73 |
| `foreign` | 288.55 [279.17–300.31] | 291.42 [279.52–297.04] | 0.99× [0.97–1.00] | 1896.00 → 1896.00 |

The server codec can write the exact `EvaluationFrame` and `StepFlowProcessor.StepEvent` classes without first materializing their property trees. Public codec instances retain tree conversion. Third-party types keep the same conversion even if a class name matches. This preserves decimal normalization. Step events and small reports measured 1.68× [1.66–1.70] and 2.81× [2.73–2.89]. The 66-rule report measured 2.91× [2.85–2.95] with 86 → 27 KiB/op. With envelope metadata it measured 2.87× [2.86–2.89]. The dense report measured 2.35× [2.33–2.37] with 1910 → 1140 KiB/op. Third-party output measured 0.99× [0.97–1.00].

```sh
git worktree add --detach reports/local/result-codec-base 0f0ae9471bf9206f12f0176f5a22973270650e17
(cd reports/local/result-codec-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/result-codec.json --base reports/local/result-codec-base --collect result-codec
python3 scripts/paired_workload.py reports/performance-audit/result-encoding-2026-12-30/paired.json
```

## Closing an idle WebSocket

Three socket failures, including [two traffic patterns](../ominicat-server/src/test/java/io/ominicat/server/InboundIdleTest.java), exposed a race between transport shutdown and the WebSocket close frame. Missing inbound activity after a ping, continuous output alone, or a stalled factory all led to EOF before the client read `1009`. The selected `InboundTimeout` keeps the Netty read timer and reports expiry once. HTTP closes the connection. WebSocket uses its ordered close and two-second force-close timer. The tests also require one failure count, zero residual resources and successful reconnect after release.

[Normal exchanges](../reports/performance-audit/ordered-idle-2026-12-30/paired.json) compare `6823c48` with the selected handler across 48 fresh JVMs. Each session verifies upgrade, a matching pong, text echo, `end`, `1000`, one close per stage and resource release. One, four and sixteen stages pass through frames. `delay` sleeps 5 ms in a factory. Each case uses 12 JVMs, 64 warmups and 192 measured sessions per JVM. The final two rows repeat sixteen stages with 512 warmups and 4096 measured sessions per JVM in [run 1](../reports/performance-audit/ordered-idle-tail-2026-12-30/paired.json) and [run 2](../reports/performance-audit/ordered-idle-tail-repeat-2026-12-30/paired.json). All three runs use the same artifacts on Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1 and fixed 512 MiB heap, with `drainTimeoutSeconds: 10`. Time includes TCP connect. A/B gives mean and range for three paired blocks (ABBA, BAAB, ABBA). Arrows compare six-process means per side. P99 is the average of per-process percentiles. CPU and allocated bytes include both peers. Compare within a row.

| Case / run | Full A/B | Mean µs | P99 µs | Pong µs | Pong P99 µs | CPU µs | KiB/op |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 1.00 [0.98–1.02] | 809.66 → 812.00 | 1455.69 → 1633.08 | 537.61 → 539.71 | 873.85 → 977.33 | 2059.75 → 2033.32 | 45.73 → 45.78 |
| `four` | 1.01 [0.99–1.03] | 821.21 → 812.27 | 1459.61 → 1621.13 | 549.56 → 542.82 | 1094.53 → 1296.40 | 2084.08 → 2004.12 | 46.88 → 46.91 |
| `sixteen` | 0.99 [0.98–1.00] | 818.40 → 829.73 | 1377.86 → 1920.50 | 543.48 → 552.91 | 946.07 → 1514.19 | 2151.48 → 2151.36 | 51.62 → 51.66 |
| `delay` | 1.00 [0.99–1.02] | 8779.51 → 8761.57 | 11240.11 → 11878.90 | 1260.12 → 1232.39 | 3750.71 → 4259.00 | 4722.43 → 4737.85 | 45.71 → 45.71 |
| 1 | 0.99 [0.99–1.00] | 316.75 → 318.85 | 567.36 → 567.33 | 226.05 → 228.42 | 390.49 → 388.28 | 935.19 → 924.09 | 50.53 → 50.53 |
| 2 | 0.99 [0.99–0.99] | 319.32 → 321.40 | 571.78 → 594.69 | 228.36 → 229.65 | 387.33 → 400.66 | 926.17 → 918.46 | 50.51 → 50.52 |

All four short cases showed higher full-session P99 on the first pass. A [repeat with 48 more JVMs](../reports/performance-audit/ordered-idle-repeat-2026-12-30/paired.json) retained all settings and JARs. At sixteen stages the complete P99 means were 1377.86 → 1920.50 µs initially and 1786.03 → 1690.87 µs on the repeat. With 192 samples, the second slowest result determines each P99. The longer trials above describe a different warmup and sample budget.

| Case / run | Full A/B | Mean µs | P99 µs | Pong µs | Pong P99 µs | CPU µs | KiB/op |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 0.98 [0.97–0.98] | 800.33 → 819.69 | 1443.48 → 1442.70 | 530.26 → 545.32 | 891.43 → 1005.72 | 1971.01 → 2065.31 | 45.75 → 45.78 |
| `four` | 0.99 [0.96–1.02] | 816.05 → 822.31 | 1546.95 → 1519.73 | 545.28 → 547.81 | 1132.45 → 1041.65 | 2082.88 → 2042.42 | 46.86 → 46.88 |
| `sixteen` | 1.00 [0.99–1.01] | 832.81 → 828.95 | 1786.03 → 1690.87 | 554.86 → 549.12 | 1465.47 → 1082.20 | 2187.20 → 2157.73 | 51.65 → 51.63 |
| `delay` | 1.01 [1.00–1.02] | 8836.65 → 8747.97 | 12231.83 → 10712.39 | 1264.70 → 1226.43 | 3368.98 → 3087.08 | 4837.54 → 4811.56 | 45.70 → 45.71 |

The two long runs measured 567.36 → 567.33 µs and 571.78 → 594.69 µs for full P99. The second showed higher tail latency. No speedup is inferred for normal traffic. The handler restores close delivery on expiry.

```sh
git worktree add --detach reports/local/idle-base 6823c4850ef6188fb6e32abb26c623ab65b91fe7
(cd reports/local/idle-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/ordered-idle.json --base reports/local/idle-base --collect drain-late
python3 scripts/paired_transport.py reports/performance-audit/ordered-idle-2026-12-30/paired.json
python3 scripts/paired_transport.py reports/local/ordered-idle-repeat.json --base reports/local/idle-base --collect drain-late
python3 scripts/paired_transport.py reports/performance-audit/ordered-idle-repeat-2026-12-30/paired.json
python3 scripts/paired_transport.py reports/local/ordered-tail-1.json --base reports/local/idle-base --collect idle-tail
python3 scripts/paired_transport.py reports/performance-audit/ordered-idle-tail-2026-12-30/paired.json
python3 scripts/paired_transport.py reports/local/ordered-tail-2.json --base reports/local/idle-base --collect idle-tail
python3 scripts/paired_transport.py reports/performance-audit/ordered-idle-tail-repeat-2026-12-30/paired.json
```

### Earlier idle-event alternative

The first implementation handled idle events in both protocol handlers. It corrected the same failures but showed higher first-pong tails in both short matrices. Each extended run also showed a higher mean P99. The data below belong to that earlier build. To repeat, use the baseline checkout above and apply this [patch](../reports/performance-audit/inbound-idle-2026-12-30/event-trial.patch) in a separate checkout of the reporting revision. For the two short trials only, use `SessionRoundTrip.java` and `scripts/paired_transport.py` from `6823c48` to match the original fixture digests.

The [48 process summaries and artifact fingerprints](../reports/performance-audit/inbound-idle-2026-12-30/paired.json) compare `6823c48` (A) with the new inbound idle handler (B). Both run with `drainTimeoutSeconds: 10`. Each `SessionRoundTrip` operation opens one TCP connection, upgrades to WebSocket, verifies a ping and pong, text echo, `end`, close code `1000`, resource counters returning to zero and exactly one close per processor. The fixture waits 25 µs between resource polls. The numbered cases count pass-through stages. In `delay`, one factory sleeps for 5 ms. The first table covers complete calls, the second stops at the first verified pong. Both clocks include connection setup.

This measures traffic where the idle deadline never fires. Separate loopback socket tests cover a one-second budget. The original handler closed TCP immediately after signalling a timeout, before the ordered close could write its frame. Three clients saw EOF. With reader-idle events the upgraded transport owns the close. Heartbeats renew the idle budget. Outgoing data alone does not. Tests check a single `1009`, failure accounting, reconnect, worker release during delayed assembly and plain HTTP connection cleanup.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap, one outstanding session. Each case uses 12 fresh JVMs (ABBA, BAAB, ABBA) with 64 warmups and 192 measured sessions each. Times and CPU are µs per exchange. A and B show the average and range of six process means. A/B shows the mean and range of three block ratios. Arrows compare averages of per-process statistics including percentiles, all-thread allocation and process CPU for both peers. The cold column gives the first warmup in ms, after server drain-late.

| Case | Full A µs | Full B µs | A/B | P50 µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 824.86 [808.95–835.83] | 828.58 [822.34–845.32] | 1.00 [0.98–1.00] | 790.31 → 795.60 | 1519.17 → 1585.40 | 2128.87 → 2117.73 | 45.76 → 45.76 | 52.74 → 52.90 |
| `four` | 829.12 [822.33–837.21] | 814.32 [790.81–842.75] | 1.02 [1.01–1.03] | 800.72 → 786.97 | 1711.71 → 1481.97 | 2102.06 → 2041.17 | 46.89 → 46.90 | 53.24 → 52.54 |
| `sixteen` | 828.04 [816.37–839.81] | 819.37 [807.41–833.96] | 1.01 [1.00–1.02] | 805.02 → 794.35 | 1679.78 → 1701.97 | 2118.82 → 2151.30 | 51.63 → 51.63 | 52.48 → 52.22 |
| `delay` | 8745.95 [8609.71–8881.93] | 8752.41 [8609.63–8913.86] | 1.00 [0.99–1.01] | 8718.47 → 8721.75 | 11696.42 → 11523.99 | 4749.33 → 4732.77 | 45.70 → 45.72 | 55.50 → 55.81 |

| Case | Pong A µs | Pong B µs | A/B | P99 µs |
| --- | ---: | ---: | ---: | ---: |
| `one` | 550.62 [535.39–559.13] | 553.05 [546.80–563.68] | 1.00 [0.98–1.00] | 1016.22 → 1084.15 |
| `four` | 554.94 [547.76–562.95] | 540.57 [513.72–566.30] | 1.03 [1.02–1.04] | 1116.22 → 1017.08 |
| `sixteen` | 546.60 [537.51–561.88] | 542.95 [535.37–554.96] | 1.01 [1.00–1.01] | 1036.20 → 1240.92 |
| `delay` | 1229.90 [1163.08–1286.33] | 1223.46 [1168.82–1285.05] | 1.01 [0.94–1.06] | 3860.58 → 3143.59 |

Full calls measured 1.00× for one stage, 1.01× for sixteen, and 1.00× with the factory delay. At sixteen stages the mean of per-process P99 values changed from 1679.78 → 1701.97 µs. This comparison includes both peers. It does not time requests on a live network.

The sixteen-stage first pong P99 increased in the initial run (1036.20 → 1240.92 µs). A [second full run](../reports/performance-audit/inbound-idle-repeat-2026-12-30/paired.json) with the same artifacts, settings and 48 new JVMs measured 1016.32 → 1307.36 µs for that tail. A process has only 192 observations, so individual delays can move the P99. Both runs include the client and server.

| Case | Full A/B | Mean µs | P99 µs | Pong P99 µs | CPU µs | KiB/op |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 1.00 [0.99–1.03] | 811.95 → 808.52 | 1500.40 → 1446.85 | 994.03 → 1016.15 | 2056.34 → 1986.94 | 45.75 → 45.75 |
| `four` | 0.99 [0.97–1.01] | 819.92 → 827.13 | 1587.36 → 1621.93 | 1222.59 → 1177.61 | 2053.00 → 2068.49 | 46.92 → 46.91 |
| `sixteen` | 1.00 [0.98–1.01] | 826.16 → 829.80 | 1617.08 → 1737.92 | 1016.32 → 1307.36 | 2144.57 → 2170.63 | 51.64 → 51.63 |
| `delay` | 1.00 [0.99–1.00] | 8788.17 → 8804.89 | 12166.49 → 12361.06 | 3282.51 → 4064.30 | 4907.68 → 4785.43 | 45.69 → 45.70 |

In both short runs, one of six candidate forks had a first pong P99 above 2.5 ms. A [longer trial](../reports/performance-audit/inbound-idle-tail-2026-12-30/paired.json) and [its repeat](../reports/performance-audit/inbound-idle-tail-repeat-2026-12-30/paired.json) kept both server JARs and all exchange checks, with 12 new JVMs each at sixteen stages. Each process used 512 warmups and 4096 measured sessions. The mean P99 values below are means of per-process percentiles. The ranges show the six process results and three paired ratios. Compare A with B within each run. Additional warmup and measurements changed the absolute times.

| Run | Metric | A | B | A/B |
| --- | ---: | ---: | ---: | ---: |
| 1 | Pong mean µs | 227.94 [221.86–234.19] | 229.00 [224.45–240.45] | 1.00 [0.99–1.01] |
| 1 | Pong P99 µs | 386.19 [367.54–427.46] | 396.05 [364.50–458.92] | 0.98 [0.95–1.00] |
| 1 | Full mean µs | 318.74 [311.56–327.29] | 321.77 [315.44–344.79] | 0.99 [0.98–1.00] |
| 1 | Full P99 µs | 561.40 [531.88–612.67] | 583.02 [549.58–705.25] | 0.96 [0.93–0.98] |
| 1 | CPU µs | 916.11 [897.57–942.93] | 958.09 [879.91–1005.20] | 0.96 [0.93–0.98] |
| 1 | KiB/op | 50.50 [50.49–50.52] | 50.51 [50.49–50.56] | 1.00 [1.00–1.00] |
| 2 | Pong mean µs | 227.18 [223.19–231.24] | 231.75 [225.40–243.83] | 0.98 [0.96–0.99] |
| 2 | Pong P99 µs | 387.65 [374.08–404.12] | 441.17 [378.12–652.71] | 0.89 [0.75–0.97] |
| 2 | Full mean µs | 319.14 [314.96–322.25] | 324.96 [317.05–341.49] | 0.98 [0.96–0.99] |
| 2 | Full P99 µs | 573.06 [551.96–602.67] | 714.12 [571.29–1352.71] | 0.85 [0.60–0.99] |
| 2 | CPU µs | 942.05 [901.88–983.54] | 935.88 [915.52–957.02] | 1.01 [1.00–1.02] |
| 2 | KiB/op | 50.50 [50.48–50.52] | 50.51 [50.49–50.52] | 1.00 [1.00–1.00] |

```sh
git apply reports/performance-audit/inbound-idle-2026-12-30/event-trial.patch
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/idle.json --base reports/local/idle-base --collect drain-late
python3 scripts/paired_transport.py reports/performance-audit/inbound-idle-2026-12-30/paired.json
python3 scripts/paired_transport.py reports/local/idle-repeat.json --base reports/local/idle-base --collect drain-late
python3 scripts/paired_transport.py reports/performance-audit/inbound-idle-repeat-2026-12-30/paired.json
python3 scripts/paired_transport.py reports/local/idle-tail.json --base reports/local/idle-base --collect idle-tail
python3 scripts/paired_transport.py reports/performance-audit/inbound-idle-tail-2026-12-30/paired.json
python3 scripts/paired_transport.py reports/local/idle-tail-repeat.json --base reports/local/idle-base --collect idle-tail
python3 scripts/paired_transport.py reports/performance-audit/inbound-idle-tail-repeat-2026-12-30/paired.json
```

## Session routing and invocation scope

`SessionRoutingProbe` reuses `DirectStateProbe` and `AsyncContinuationProbe` with one outstanding request. The session cases include admission, dispatch, terminal acknowledgment and processed-count settlement. The async cases include one external worker callback, generation checks and reentry. Envelope cases check identities and clocks. Direct controls keep audio and image construction outside timed dispatch. A sixth interval per fork, which can include worker teardown, is kept separate. Provider simulation is local and excludes models and the network.

Baseline `186a586` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/session-routing-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `raw-direct-4` | 30.49 [30.31–30.64] | 30.60 [30.40–30.82] | 1.00× [0.99–1.00] | 256.00 → 256.00 |
| `raw-session-1` | 6826.64 [6702.53–6932.65] | 6729.03 [6410.04–6973.04] | 1.01× [1.00–1.04] | 312.11 → 216.12 |
| `raw-session-4` | 6772.41 [6627.81–6877.46] | 6653.69 [6441.68–6792.17] | 1.02× [1.00–1.04] | 528.11 → 352.11 |
| `raw-session-16` | 6332.68 [6270.11–6395.43] | 6495.12 [6399.00–6530.12] | 0.98× [0.96–0.99] | 1392.09 → 888.10 |
| `envelope-session-4` | 6251.34 [6161.66–6387.07] | 6087.81 [5904.18–6232.11] | 1.03× [1.02–1.04] | 1320.09 → 1200.10 |
| `raw-async-4` | 6544.27 [6444.04–6652.71] | 6502.89 [6275.79–6644.01] | 1.01× [0.99–1.02] | 640.10 → 392.11 |
| `envelope-async-4` | 6432.64 [6393.18–6525.09] | 6257.31 [6167.77–6368.36] | 1.03× [1.02–1.05] | 1424.09 → 1236.10 |
| `audio-direct-4` | 25.68 [25.41–25.96] | 25.54 [25.40–25.98] | 1.01× [1.00–1.01] | 96.00 → 96.00 |
| `image-direct-4` | 25.54 [25.41–26.02] | 25.53 [25.34–25.74] | 1.00× [1.00–1.00] | 96.00 → 96.00 |

`SessionDispatch` binds routing once per session. Generation validity follows the active dispatch on its worker. Every synchronous call still gets a fresh sink, checks its owner and clears references in `finally`. The direct, session and branch paths share one owner check. Before any producer waits for capacity, a single worker uses a permit to avoid allocating condition nodes. On the first full-queue wait, subsequent worker waits move to a dedicated condition on the admission lock. At that transition the FIFO is full, so the first enqueue has already signalled any prior direct wait. It records its wait under the session lock, waits, then rechecks the predicates including reset priority. It selects queued work under the same lock acquisition as accounting. Capacity waiters still use a condition and share one timeout budget across lock and queue waits. The primary four-stage raw request measured 1.02× [1.00–1.04], with 528 → 352 B/op (33.33% less allocation). At one and sixteen stages the raw cases measured 1.01× [1.00–1.04] and 0.98× [0.96–0.99]. Envelope sessions measured 1.03× [1.02–1.04]. With an external callback, raw and envelope cases measured 1.01× [0.99–1.02] and 1.03× [1.02–1.05], allocating 640 → 392 B/op and 1424 → 1236 B/op. Direct controls never create a session. The incremental targets use candidate/baseline per block. For `raw-session-4` the allocation ceiling was 0.90, with a measured mean and range of 0.667 [0.636–0.682]. Across all nine cases, the highest time ratio was 1.0364 for `raw-session-16` against a ceiling of 1.05. The highest allocation ratio was 1.0000 for `raw-direct-4` against 1.01. Every block met the targets. This comparison leaves the earlier Linux experiment on different revisions unchanged.

A separate `raw-session-4` JFR run per build includes startup, two one-second warmups and three one-second measurements in-process. CPU samples in the top 15 leaves (14 → 8) are sparse. The sampled `SessionInvocation` allocation weight was 109.6 → 28.5 MiB. GC count was 3 → 2 and sum of GC pauses 4.72 → 3.85 ms. These diagnostics include startup and do not normalize by completed requests. The JMH table above gives bytes per operation.

```sh
git worktree add --detach reports/local/routing-base 186a586a6f7422d81a8e9356ea8ce4742a098ecf
(cd reports/local/routing-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/routing.json --base reports/local/routing-base --collect routing
python3 scripts/paired_workload.py reports/performance-audit/session-routing-2026-12-30/paired.json
```

### Opening and releasing a new session

The [setup control](../reports/performance-audit/session-routing-2026-12-30/setup.json) uses the same two JARs and 12 fresh JVMs in the same order, with 300 warmups and five groups of 100 sessions per JVM. A new four-stage pipeline is built before each timer starts. `callerBytes` counts only the calling thread while opening. It excludes the routing state allocated on the worker in B. `openNs` covers the open call. `joinedNs` also includes one request, finish, exact output, close-order and counter checks, and joining the worker thread. Times are converted from ns to µs. The columns use the same six-process and three-block summaries as above.

| Metric | A | B | A/B |
| --- | ---: | ---: | ---: |
| `callerBytes` | 928.00 [928.00–928.00] | 904.00 [904.00–904.00] | 1.03 [1.03–1.03] |
| `openNs` | 28.33 [27.05–29.36] | 29.30 [28.03–29.78] | 0.97 [0.95–1.00] |
| `joinedNs` | 58.89 [57.25–60.29] | 60.53 [58.00–64.26] | 0.97 [0.94–1.00] |

```sh
python3 scripts/paired_session_setup.py reports/local/routing-setup.json --paired reports/local/routing.json --base reports/local/routing-base
python3 scripts/paired_session_setup.py reports/performance-audit/session-routing-2026-12-30/setup.json --paired reports/performance-audit/session-routing-2026-12-30/paired.json
```

### Allocation on the session worker

The [worker control](../reports/performance-audit/session-routing-2026-12-30/worker.json) measures the part missing from the caller count. In 12 more JVMs on the same builds and host, a four-stage session holds the factory until all frames and the finish signal are in place. The worker reads `ThreadMXBean` immediately before returning the pipeline and at the end of the last stage close. Each process warms up 300 sessions per frame count and measures five groups of 100. The fixture verifies identity, order, cleanup, worker exit and terminal counts. The table gives mean bytes per session and range over six processes per side. This excludes worker creation, admission and waiting for input. Binding costs 64 B with no traffic. Even one frame recovers that cost in this control. Caller and worker results use different input schedules and cannot be added.

| Frames | A (B) | B (B) | B minus A (B) |
| ---: | ---: | ---: | ---: |
| 0 | 0.00 [0.00–0.00] | 64.00 [64.00–64.00] | +64.00 |
| 1 | 184.00 [184.00–184.00] | 160.00 [160.00–160.00] | -24.00 |
| 16 | 2944.32 [2944.32–2944.32] | 206.10 [64.00–378.88] | -2738.22 |

```sh
python3 scripts/paired_session_worker.py reports/local/routing-worker.json --paired reports/local/routing.json --base reports/local/routing-base
python3 scripts/paired_session_worker.py reports/performance-audit/session-routing-2026-12-30/worker.json --paired reports/performance-audit/session-routing-2026-12-30/paired.json
```

### Session depth after longer warmup

A [second pass](../reports/performance-audit/session-warmup-2026-12-30/paired.json) repeats all three raw session depths after 16 × 500 ms of warmup in 36 fresh JVMs. The builds, host, heap and measurement intervals match the first run. For `raw-session-16` the ratio of overall mean times (B/A) was 1.0257 in the original run and 1.0188 with the longer warmup. The largest individual B/A block in this second comparison was 1.0214. These ratios use the reverse direction from the table. Both series are retained.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `raw-session-1` | 6897.59 [6848.31–6991.56] | 6623.67 [6471.92–6778.10] | 1.04× [1.03–1.06] | 312.10 → 216.12 |
| `raw-session-4` | 6779.11 [6707.94–6858.43] | 6800.52 [6646.29–6897.12] | 1.00× [0.99–1.00] | 528.10 → 320.11 |
| `raw-session-16` | 6249.59 [6182.63–6293.68] | 6367.27 [6286.34–6446.24] | 0.98× [0.98–0.98] | 1392.09 → 888.10 |

```sh
python3 scripts/paired_workload.py reports/local/routing-steady.json --base reports/local/routing-base --collect routing-steady
python3 scripts/paired_workload.py reports/performance-audit/session-warmup-2026-12-30/paired.json
```

### Continuous emissions on the worker

The [fan-out comparison](../reports/performance-audit/session-routing-2026-12-30/burst.json) separates repeated synchronous delivery from queue and acknowledgement costs. A trigger inside a real session cycles through 256 prebuilt inputs for 524288 emissions per pass through 1, 4 or 16 downstream stages on its worker. It checks stage order, output identity and owner on every emission. Close order, accounting and thread exit are checked outside timing. Each depth uses 12 fresh JVMs with the same crossover, heap, JARs and host as the single-request comparison. Each worker warms up six passes, measures five, and reads its own CPU time and allocation counters. The first two time columns give the mean and range across six process means. Ratios summarize three paired blocks. The elapsed, CPU and byte counts are per emission. This workload excludes queue wakeups between emissions and cannot predict single-request latency.

| Stages | A ns | B ns | A/B | CPU ns (A → B) | Bytes (A → B) |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 13.93 [11.61–14.47] | 6.71 [6.66–6.75] | 2.07× [1.95–2.14] | 13.92 → 6.71 | 40.00 → 0.00 |
| 4 | 34.36 [33.44–34.96] | 21.62 [21.43–21.95] | 1.59× [1.57–1.60] | 34.09 → 21.60 | 160.00 → 48.00 |
| 16 | 96.39 [78.37–114.49] | 54.51 [53.74–55.89] | 1.77× [1.75–1.79] | 95.00 → 53.85 | 640.00 → 192.00 |

```sh
python3 scripts/paired_session_worker.py reports/local/routing-burst.json --burst --paired reports/local/routing.json --base reports/local/routing-base
python3 scripts/paired_session_worker.py reports/performance-audit/session-routing-2026-12-30/burst.json --burst --paired reports/performance-audit/session-routing-2026-12-30/paired.json
```

### Rechecking single-operation reset

The [earlier retirement change](#asynchronous-handle-ownership) raised the single-operation reset mean by 4.6%. This [repeat with 48 fresh JVMs](../reports/performance-audit/session-releases-2026-12-30/paired.json) uses the same `ResetCycleProbe` source, pre-retirement baseline `d930174` and the same candidate JAR and settings as the routing table. It includes both ownership and routing changes. The ratios cannot isolate either one. A single reset still took longer in the mean. Allocation was 360 → 192 B/op for one operation and 13506 → 6241 B/op for 64.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `0` | 6662.44 [6461.11–6835.48] | 6293.25 [6056.42–6565.57] | 1.06× [1.05–1.07] | 85.61 → 64.08 |
| `1` | 12195.43 [12076.35–12467.12] | 13350.50 [13196.26–13496.00] | 0.91× [0.90–0.93] | 360.41 → 192.17 |
| `4` | 12420.77 [12267.99–12580.63] | 11910.20 [11637.36–12145.60] | 1.04× [1.02–1.06] | 976.35 → 480.19 |
| `64` | 35441.75 [35226.09–35868.33] | 22478.15 [22268.78–22806.03] | 1.58× [1.56–1.59] | 13505.89 → 6241.01 |

```sh
git worktree add --detach reports/local/release-base d930174158aeca9ff70e9af419e0c0dc0f70d2ff
(cd reports/local/release-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
python3 scripts/paired_workload.py reports/local/session-releases.json --base reports/local/release-base --collect cancel-cycle
python3 scripts/paired_workload.py reports/performance-audit/session-releases-2026-12-30/paired.json
```

### Earlier routing trial

The [first binding](../reports/performance-audit/session-routing-2026-12-30/first.json) kept a separate owner reference on every invocation. The four-stage request measured 1.01× [0.98–1.03] with 528 → 440 B/op. At sixteen stages, 0.96× [0.95–0.98] included a B/A block of 1.0511, just above the 1.05 ceiling despite a mean within the target. This was an uncertain result. With [longer warmup](../reports/performance-audit/session-warmup-2026-12-30/first.json) the same deep case measured 0.98× [0.97–0.99]. The [single-operation reset comparison](../reports/performance-audit/session-releases-2026-12-30/first.json) measured 0.96× [0.94–0.97]. The first two trials used `6823c48` for single sessions and the same `d930174` reset baseline as above. The WebSocket idle-close change affected the packaged server before the final comparison. The routing sources on the baseline side and all fixture sources were identical. Each pair used one probe JAR. Shaded runtime classes also change the probe JAR digest between designs. The final implementation keeps the worker only on the session binding. The worker cannot change between synchronous calls.

To reproduce the first variant, apply this [source patch](../reports/performance-audit/session-routing-2026-12-30/first.patch) in a separate checkout of the reporting revision, restore `OminiCatServer.java` from `6823c48` in that checkout, rebuild and repeat the three collections with new output names. Check the resulting hashes against the first-trial files.

```sh
git apply reports/performance-audit/session-routing-2026-12-30/first.patch
git restore --source=6823c48 -- ominicat-server/src/main/java/io/ominicat/server/OminiCatServer.java
python3 scripts/paired_workload.py reports/performance-audit/session-routing-2026-12-30/first.json
python3 scripts/paired_workload.py reports/performance-audit/session-warmup-2026-12-30/first.json
python3 scripts/paired_workload.py reports/performance-audit/session-releases-2026-12-30/first.json
```

### Worker ownership without the waiting change

The [intermediate build](../reports/performance-audit/session-routing-2026-12-30/owner.json) kept the worker on the binding and left waiting unchanged. It used the same controls, host, fixture and crossover settings. The primary raw result was 0.99× [0.98–1.00] at 528 → 376 B/op. The [continuous 16-stage emissions](../reports/performance-audit/session-routing-2026-12-30/owner-burst.json) used 100.39 → 54.08 ns of worker CPU per emission. For one outstanding request at that depth, the overall mean B/A time ratio was 1.0503 with a worst block of 1.0634. This missed the 1.05 target. [Longer warmup](../reports/performance-audit/session-warmup-2026-12-30/owner.json) measured 0.99× [0.95–1.04] in the opposite direction (A/B). The [single-operation reset](../reports/performance-audit/session-releases-2026-12-30/owner.json) measured 0.97× [0.96–0.99]. The [setup](../reports/performance-audit/session-routing-2026-12-30/owner-setup.json) and [worker allocation](../reports/performance-audit/session-routing-2026-12-30/owner-worker.json) controls are retained. To reconstruct this build, apply its [patch](../reports/performance-audit/session-routing-2026-12-30/owner.patch) to a fresh reporting checkout and restore the same server source as in the first variant before building.

```sh
git apply reports/performance-audit/session-routing-2026-12-30/owner.patch
git restore --source=6823c48 -- ominicat-server/src/main/java/io/ominicat/server/OminiCatServer.java
python3 scripts/paired_workload.py reports/performance-audit/session-routing-2026-12-30/owner.json
python3 scripts/paired_workload.py reports/performance-audit/session-warmup-2026-12-30/owner.json
python3 scripts/paired_workload.py reports/performance-audit/session-releases-2026-12-30/owner.json
python3 scripts/paired_session_setup.py reports/performance-audit/session-routing-2026-12-30/owner-setup.json --paired reports/performance-audit/session-routing-2026-12-30/owner.json
python3 scripts/paired_session_worker.py reports/performance-audit/session-routing-2026-12-30/owner-worker.json --paired reports/performance-audit/session-routing-2026-12-30/owner.json
python3 scripts/paired_session_worker.py reports/performance-audit/session-routing-2026-12-30/owner-burst.json --burst --paired reports/performance-audit/session-routing-2026-12-30/owner.json
```

### Queued work and waiting producers

The [fixed-work matrix](../reports/performance-audit/session-routing-2026-12-30/admission.json) uses the same host and JVM with the two core JARs and the shared probe. It repeats the [admission experiment](#session-admission-under-contention) in 72 fresh JVMs with identical warmup and sample counts per producer. Each case uses three ABBA blocks with case order reversed in the second. Elapsed time per frame is the reciprocal of total throughput. The ratio is the mean and range of A/B per block. CPU and allocated bytes are process totals per frame. P50 and P99 measure submit to output latency for each frame.

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 / 1 | 1.01× [1.00–1.03] | 5.84 → 5.76 | 7.19 → 6.69 | 408.84 → 255.83 | 8.61 → 8.46 | 18.20 → 16.38 |
| 1 / 64 | 1.22× [1.16–1.28] | 0.33 → 0.27 | 0.69 → 0.59 | 316.56 → 169.73 | 15.73 → 12.42 | 48.67 → 26.74 |
| 16 / 64 | 1.22× [1.19–1.24] | 1.49 → 1.23 | 1.89 → 1.55 | 338.52 → 173.68 | 94.33 → 64.24 | 302.90 → 186.96 |
| 16 / 1 | 1.02× [1.00–1.03] | 6.33 → 6.23 | 7.75 → 7.66 | 429.81 → 255.97 | 109.15 → 106.67 | 167.22 → 171.40 |
| 128 / 1 | 0.98× [0.94–1.01] | 8.75 → 8.91 | 11.09 → 11.50 | 430.91 → 256.46 | 1133.74 → 1123.49 | 1527.38 → 1535.08 |
| 384 / 1 | 1.04× [1.02–1.06] | 14.54 → 14.03 | 18.53 → 18.55 | 440.49 → 256.56 | 5531.98 → 5319.62 | 6383.02 → 5902.47 |

```sh
python3 scripts/session_admission.py reports/local/routing-admission.json --collect reports/local/routing-base
python3 scripts/session_admission.py reports/performance-audit/session-routing-2026-12-30/admission.json
```

With room for 64 frames, throughput measured 1.22× at one producer and 1.22× at sixteen. For 384 producers sharing one slot, throughput measured 1.04× and the mean P99 was 6.38 → 5.90 ms. The largest increase in the mean P99 was 2.5% at 16 writers and capacity 1. These are separate closed workloads. The routing allocation target covers one outstanding request.

### A wakeup that hurt the tail

The [next trial](../reports/performance-audit/session-routing-2026-12-30/eager.json) used the same worker binding and combined accounting with the next selection. It issued `LockSupport.unpark` while the submitting thread held the session lock. The four-stage request measured 1.01× [1.00–1.02] with 528 → 336 B/op. Sixteen stages measured 0.98× [0.96–1.00] and 0.98× [0.97–0.98] after [longer warmup](../reports/performance-audit/session-warmup-2026-12-30/eager.json). The [single-operation reset](../reports/performance-audit/session-releases-2026-12-30/eager.json) measured 0.94× [0.93–0.95]. Each control below uses the same protocol as the retained version, including [setup](../reports/performance-audit/session-routing-2026-12-30/eager-setup.json), [worker allocation](../reports/performance-audit/session-routing-2026-12-30/eager-worker.json) and [repeated emissions](../reports/performance-audit/session-routing-2026-12-30/eager-burst.json).

With 384 timed producers competing for one slot, [fixed-work throughput](../reports/performance-audit/session-routing-2026-12-30/eager-admission.json) measured 1.04× by total elapsed time. Yet the mean P99 rose from 6.40 to 10.41 ms. The chosen implementation measured 6.38 → 5.90 ms against a fresh baseline on the same host. This is a cross-thread timing result. Allocation alone would have missed it. Apply the [earlier implementation](../reports/performance-audit/session-routing-2026-12-30/eager.patch) to a fresh checkout of this reporting revision, rebuild and rerun the same controls to reproduce the earlier pair.

```sh
git apply reports/performance-audit/session-routing-2026-12-30/eager.patch
python3 scripts/paired_workload.py reports/performance-audit/session-routing-2026-12-30/eager.json
python3 scripts/paired_workload.py reports/performance-audit/session-warmup-2026-12-30/eager.json
python3 scripts/paired_workload.py reports/performance-audit/session-releases-2026-12-30/eager.json
python3 scripts/session_admission.py reports/performance-audit/session-routing-2026-12-30/eager-admission.json
python3 scripts/paired_session_setup.py reports/performance-audit/session-routing-2026-12-30/eager-setup.json --paired reports/performance-audit/session-routing-2026-12-30/eager.json
python3 scripts/paired_session_worker.py reports/performance-audit/session-routing-2026-12-30/eager-worker.json --paired reports/performance-audit/session-routing-2026-12-30/eager.json
python3 scripts/paired_session_worker.py reports/performance-audit/session-routing-2026-12-30/eager-burst.json --burst --paired reports/performance-audit/session-routing-2026-12-30/eager.json
```

### Longer queues under contention

A second pass sets 256 warmup and 512 measured submissions per writer at each of the two highest writer counts. Both comparisons repeat the fixed-work protocol with one slot, six processes per side per case and the same artifacts within each pair. With 384 writers the mean of P99 values was 6.11 → 10.25 ms for the [direct wake](../reports/performance-audit/session-routing-2026-12-30/eager-sustained.json), and 6.03 → 6.89 ms for the [condition handoff](../reports/performance-audit/session-routing-2026-12-30/sustained.json). Work from a timed producer waiting on a full FIFO now puts later worker waits on a condition. The first waiting producer cannot strand a previous direct wait because the first enqueue already signalled that worker under the same lock.

#### Direct wake under load

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 128 / 1 | 1.05× [1.04–1.06] | 8.87 → 8.46 | 10.20 → 10.32 | 429.70 → 224.26 | 1128.19 → 1078.81 | 1357.08 → 1462.58 |
| 384 / 1 | 1.01× [0.99–1.02] | 13.63 → 13.52 | 16.72 → 17.10 | 429.58 → 224.21 | 5211.00 → 5166.98 | 6112.86 → 10251.41 |

#### Condition handoff under load

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 128 / 1 | 1.05× [1.05–1.06] | 8.79 → 8.34 | 10.14 → 9.69 | 429.68 → 256.02 | 1117.31 → 1065.26 | 1382.80 → 1300.60 |
| 384 / 1 | 0.97× [0.97–0.98] | 13.40 → 13.75 | 16.38 → 16.85 | 440.01 → 256.02 | 5118.67 → 5212.28 | 6034.01 → 6893.45 |

```sh
python3 scripts/session_admission.py reports/local/routing-long.json --collect reports/local/routing-base --sustained
python3 scripts/session_admission.py reports/performance-audit/session-routing-2026-12-30/eager-sustained.json --sustained
python3 scripts/session_admission.py reports/performance-audit/session-routing-2026-12-30/sustained.json --sustained
```

## Worker waits across runtimes

The same two kernel JARs as in the [routing comparison](#session-routing-and-invocation-scope) ran with one updated admission probe across [Java 17](../reports/performance-audit/worker-waits-2026-12-30/java17.json) and [Java 21](../reports/performance-audit/worker-waits-2026-12-30/java21.json). During warmup it checks the actual submitting threads and the single output worker. All are platform threads on the former and virtual threads on the latter. The runtime must match the selected `--java` value, which defaults to 17. Direct dispatch benchmarks still require Java 17.

Each runtime repeats the six [admission cases](#session-admission-under-contention) in 72 fresh JVMs on the same Apple M2 Pro with a fixed 512 MiB heap. Each case uses three ABBA blocks, with scenario order reversed in block two. Warmup and frame counts per writer are identical across both runtimes. The tables give mean and range of A/B per block, mean elapsed time per frame at aggregate throughput, total CPU and allocation per frame across the process, and mean per-run submit-to-output percentiles. Compare A and B within each table. The JDK and scheduler both change between tables. The archives include Java builds, launch flags and artifact and source hashes.

### Java 17 platform threads

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 / 1 | 1.03× [1.00–1.04] | 5.91 → 5.76 | 7.24 → 6.70 | 408.78 → 255.83 | 8.72 → 8.22 | 20.34 → 17.66 |
| 1 / 64 | 1.20× [1.18–1.23] | 0.33 → 0.28 | 0.68 → 0.62 | 317.32 → 183.18 | 15.67 → 12.85 | 49.72 → 30.00 |
| 16 / 64 | 1.19× [1.18–1.22] | 1.52 → 1.28 | 1.97 → 1.64 | 349.02 → 190.70 | 95.78 → 70.68 | 411.19 → 194.97 |
| 16 / 1 | 1.02× [0.98–1.05] | 6.22 → 6.12 | 7.85 → 7.49 | 409.91 → 255.97 | 105.26 → 101.93 | 190.26 → 190.92 |
| 128 / 1 | 0.99× [0.97–1.01] | 8.90 → 8.97 | 12.31 → 11.72 | 392.46 → 256.48 | 1124.29 → 1126.27 | 1590.58 → 1497.81 |
| 384 / 1 | 1.07× [1.02–1.11] | 15.37 → 14.35 | 20.12 → 18.94 | 413.64 → 256.57 | 5778.88 → 5438.12 | 6920.88 → 6261.57 |

For the [longer run](../reports/performance-audit/worker-waits-2026-12-30/long17.json), each writer warms up with 256 frames, then sends 512 measured frames in each of 12 fresh processes per case.

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 128 / 1 | 1.03× [0.98–1.06] | 8.95 → 8.69 | 10.38 → 10.09 | 378.11 → 256.04 | 1138.57 → 1082.72 | 1411.56 → 1706.33 |
| 384 / 1 | 1.01× [1.00–1.02] | 13.73 → 13.56 | 16.76 → 16.62 | 429.56 → 256.03 | 5246.12 → 5188.99 | 6315.70 → 5917.24 |

### Java 21 virtual threads

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 / 1 | 1.05× [1.03–1.09] | 6.04 → 5.77 | 17.18 → 16.39 | 549.00 → 380.59 | 8.54 → 8.01 | 22.80 → 22.28 |
| 1 / 64 | 1.15× [1.08–1.20] | 0.38 → 0.33 | 1.21 → 1.19 | 324.19 → 185.69 | 17.18 → 13.97 | 70.85 → 44.59 |
| 16 / 64 | 1.12× [1.10–1.15] | 2.49 → 2.22 | 9.91 → 9.22 | 448.73 → 270.30 | 166.09 → 143.01 | 796.72 → 786.83 |
| 16 / 1 | 0.94× [0.91–0.97] | 6.26 → 6.65 | 22.07 → 23.38 | 676.00 → 539.50 | 100.25 → 103.51 | 362.13 → 404.44 |
| 128 / 1 | 1.01× [0.97–1.03] | 7.06 → 6.98 | 28.57 → 28.86 | 597.95 → 442.74 | 861.72 → 814.66 | 2654.40 → 2909.26 |
| 384 / 1 | 0.98× [0.94–1.00] | 6.43 → 6.58 | 24.12 → 24.38 | 648.18 → 502.81 | 2305.53 → 2302.49 | 7910.76 → 8879.78 |

For the [longer run](../reports/performance-audit/worker-waits-2026-12-30/long21.json), each writer warms up with 256 frames, then sends 512 measured frames in each of 12 fresh processes per case.

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 128 / 1 | 0.99× [0.95–1.03] | 5.58 → 5.64 | 18.57 → 19.37 | 538.42 → 417.76 | 689.33 → 689.24 | 2344.03 → 2486.27 |
| 384 / 1 | 1.02× [1.00–1.05] | 5.27 → 5.15 | 16.68 → 16.80 | 531.86 → 407.62 | 1988.62 → 1938.12 | 6467.51 → 6477.52 |

With 16 producers and 64 slots, the Java 17 and Java 21 throughput ratios were 1.19× [1.18–1.22] and 1.12× [1.10–1.15]. With just one slot the ratios were 1.02× [0.98–1.05] and 0.94× [0.91–0.97]. The latter decreased in every block, even as allocation fell from 676 to 540 B/frame. That combination needs a direct recheck when changing queue storage.

For 384 producers in the longer run the ratios were 1.01× [1.00–1.02] and 1.02× [1.00–1.05], with mean P99 values 6315.70 → 5917.24 µs and 6467.51 → 6477.52 µs. At 128 producers, mean P99 rose 20.9% and 6.1% respectively. The Java 17 tail at 384 producers moved in the opposite direction from the earlier extended run. JVM-level variation matters even on the same host. The comparison within each version measures the routing change under that runtime. Comparing the two versions also changes the JVM and scheduler.

Build both artifacts with Java 17. Set `JDK_ROOT` to the parent of the two JDK home directories named `17` and `21`.

```sh
git worktree add --detach reports/local/wait-base 186a586a6f7422d81a8e9356ea8ce4742a098ecf
(cd reports/local/wait-base && ./mvnw -B -ntp -pl ominicat-core -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for v in 17 21; do
  env PATH="$JDK_ROOT/$v/bin:$PATH" python3 scripts/session_admission.py reports/local/waits-$v.json --java "$v" --collect reports/local/wait-base
  python3 scripts/session_admission.py reports/performance-audit/worker-waits-2026-12-30/java$v.json --java "$v"
  env PATH="$JDK_ROOT/$v/bin:$PATH" python3 scripts/session_admission.py reports/local/long-$v.json --java "$v" --collect reports/local/wait-base --sustained
  python3 scripts/session_admission.py reports/performance-audit/worker-waits-2026-12-30/long$v.json --java "$v" --sustained
done
```

## Pipeline construction

`PipelineBuildProbe` reuses fixed stage instances and starts each build with an empty builder. The number is the total stage count. `build` constructs a synchronous pipeline. `mixed` ends with one asynchronous stage. The probe checks the first and last build for order, output identity or early rejection of direct calls. `first` also dispatches once per construction. `steady` reuses an already built pipeline. Both dispatch cases check exact order and one output on every invocation. Timings exclude plugin factories and threads.

Baseline `a752089` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/pipeline-build-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `build-1` | 42.16 [41.25–42.68] | 24.24 [23.82–24.85] | 1.74× [1.71–1.77] | 472.00 → 200.00 |
| `build-4` | 103.93 [103.06–105.45] | 46.91 [46.78–47.05] | 2.22× [2.21–2.22] | 944.00 → 288.00 |
| `build-16` | 490.25 [486.59–493.89] | 193.82 [190.22–196.41] | 2.53× [2.51–2.56] | 3048.01 → 856.00 |
| `build-64` | 5161.16 [5091.82–5225.34] | 933.12 [898.29–1001.20] | 5.53× [5.40–5.73] | 11424.06 → 3072.01 |
| `mixed-4` | 94.69 [93.86–95.85] | 56.45 [55.83–57.44] | 1.68× [1.66–1.70] | 840.00 → 160.00 |
| `mixed-64` | 5297.43 [5120.03–5555.14] | 739.11 [730.25–744.62] | 7.17× [7.01–7.48] | 11144.06 → 1264.01 |
| `first-4` | 122.73 [120.36–124.66] | 61.93 [59.74–71.69] | 1.99× [1.85–2.06] | 1040.00 → 384.00 |
| `first-64` | 5408.69 [5377.47–5436.51] | 1203.50 [1149.72–1217.50] | 4.50× [4.44–4.59] | 12944.07 → 4608.01 |
| `steady-1` | 4.86 [4.33–5.26] | 5.03 [4.46–6.67] | 0.98× [0.82–1.07] | 0.00 → 0.00 |
| `steady-4` | 13.18 [13.08–13.30] | 13.15 [13.03–13.26] | 1.00× [1.00–1.01] | 96.00 → 96.00 |
| `steady-16` | 52.99 [52.74–53.48] | 53.11 [52.74–53.66] | 1.00× [0.99–1.00] | 384.00 → 384.00 |

The builder checks identity without allocating a stream for each stage and records asynchronous capability at append time. Each build takes a fresh processor snapshot together with the current capability. The existing direct plan stays in place. In exploratory runs, a replacement retaining only the first link slowed a single-stage loop. Identity checks are still linear per insertion. Four-stage construction measured 2.22× [2.21–2.22] with 944 → 288 B/op. At 64 stages synchronous and mixed builds measured 5.53× [5.40–5.73] and 7.17× [7.01–7.48]. The synchronous build allocated 11424 → 3072 B/op. A four-stage build including first use measured 1.99× [1.85–2.06], and steady reuse 1.00× [1.00–1.01].

Separate `build-64` JFR runs include startup, two warmup seconds and three measured seconds in the same JVM. The leading sampled CPU leaf changed from `ReferencePipeline.forEachWithCancel` (246 samples) to `Builder.add` (165). The largest sampled allocation weight moved from the array list spliterator to `DirectStage`. The two fixed-duration recordings included 35 → 50 collections and 29.24 → 38.90 ms of summed GC pause time. The faster build also completed more work during recording. The paired table measures allocation per construction.

```sh
git worktree add --detach reports/local/builder-base a75208935740ed2d1d94ee69cbd4763a99906263
(cd reports/local/builder-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/builder.json --base reports/local/builder-base --collect builder
python3 scripts/paired_workload.py reports/performance-audit/pipeline-build-2026-12-30/paired.json
```

### Building a chain and opening its session

The [setup control](../reports/performance-audit/pipeline-build-2026-12-30/setup.json) uses the same two JARs and 12 fresh JVMs in the same order, with 300 warmups and five groups of 100 sessions per JVM. The timed operation includes constructing a new four-stage chain and opening a session. `callerBytes` counts only the calling thread through open, excluding worker allocations. `openNs` measures both steps. `joinedNs` also includes one request, finish, exact output, close-order and counter checks, and joining the worker thread. Times are converted from ns to µs. The columns use the same six-process and three-block summaries as above.

| Metric | A | B | A/B |
| --- | ---: | ---: | ---: |
| `callerBytes` | 2200.00 [2200.00–2200.00] | 1328.00 [1328.00–1328.00] | 1.66 [1.66–1.66] |
| `openNs` | 34.26 [32.94–35.55] | 31.63 [30.72–32.49] | 1.08 [1.06–1.12] |
| `joinedNs` | 64.98 [62.83–67.26] | 61.79 [60.04–63.22] | 1.05 [1.03–1.08] |

```sh
python3 scripts/paired_session_setup.py reports/local/builder-setup.json --paired reports/local/builder.json --base reports/local/builder-base
python3 scripts/paired_session_setup.py reports/performance-audit/pipeline-build-2026-12-30/setup.json --paired reports/performance-audit/pipeline-build-2026-12-30/paired.json
```

### Direct calls after construction

The first complete block of the short trial showed `steady-1` moving from 4.54 to 5.57 ns. A [separate run](../reports/performance-audit/pipeline-steady-2026-12-30/paired.json) repeated all three prebuilt cases on the same host and JARs in 36 new JVMs. Warmup was increased from 3 × 500 ms to 16 × 500 ms. The five measurements per fork remained the same length. With all short blocks the one-stage mean was 4.86 → 5.03 ns, compared to 4.90 → 5.84 ns with longer warmup. The change in direction between blocks makes the timing inconclusive. The timer for these controls excludes construction.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `steady-1` | 4.90 [4.32–5.29] | 5.84 [4.60–9.31] | 0.86× [0.70–1.07] | 0.00 → 0.00 |
| `steady-4` | 13.21 [13.16–13.25] | 13.16 [13.06–13.26] | 1.00× [1.00–1.01] | 96.00 → 96.00 |
| `steady-16` | 53.31 [52.83–53.68] | 53.29 [53.01–53.76] | 1.00× [0.99–1.01] | 384.00 → 384.00 |

```sh
python3 scripts/paired_workload.py reports/local/builder-steady.json --base reports/local/builder-base --collect builder-steady
python3 scripts/paired_workload.py reports/performance-audit/pipeline-steady-2026-12-30/paired.json
```

## One generation per session queue

All pending work becomes invalid together on an interrupt, cancellation or failure. `SessionQueue.advance` updates the fence and discards the queue while the session holds the lock. The worker stamps the selected frame, releases its reference before accounting, and never exposes its private cursor. A regular submission stores the original frame. Only an async continuation needs an extra object with its next stage. The queue still uses `ArrayDeque`. A separate ring buffer added growth and wrap logic without a consistent throughput advantage in exploratory runs.

Baseline `2488916` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/session-input-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `raw-direct-4` | 30.66 [30.47–31.08] | 30.73 [30.25–31.22] | 1.00× [1.00–1.00] | 256.00 → 256.00 |
| `raw-session-1` | 6741.09 [6576.55–6947.39] | 6783.69 [6609.54–6945.37] | 0.99× [0.99–1.01] | 216.11 → 184.12 |
| `raw-session-4` | 6735.97 [6496.12–6870.74] | 6715.20 [6654.57–6848.80] | 1.00× [0.99–1.02] | 312.11 → 296.12 |
| `raw-session-16` | 6464.35 [6374.75–6589.23] | 6491.44 [6456.32–6537.52] | 1.00× [0.99–1.00] | 888.10 → 856.11 |
| `envelope-session-4` | 6025.28 [5952.59–6205.71] | 6072.31 [5898.72–6229.44] | 0.99× [0.98–1.02] | 1200.10 → 1168.10 |
| `raw-async-4` | 6495.88 [6418.13–6569.11] | 6444.31 [6277.19–6545.35] | 1.01× [1.00–1.02] | 392.11 → 352.11 |
| `envelope-async-4` | 6299.86 [6200.96–6432.16] | 6246.32 [6177.71–6316.01] | 1.01× [0.99–1.02] | 1236.10 → 1192.10 |

[Queue tests](../ominicat-core/src/test/java/io/ominicat/core/SessionQueueTest.java) compare 160000 mixed selections, submissions and discards with an independently stamped FIFO. The first table uses `SessionRoutingProbe` with one outstanding request. The external callback cases also traverse a resumption. A sixth measurement that can overlap teardown is recorded separately. Four ordinary session stages measured 1.00× [0.99–1.02]. The corresponding callback case measured 1.01× [1.00–1.02]. Allocation was 312 → 296 B/op and 392 → 352 B/op respectively.

Allocation varied between forks. In `raw-session-4` the baseline measured about 312 B/op in all six JVMs. Four candidate JVMs measured about 280 B/op and two about 328 B/op. A separate JFR recording per side included startup and two seconds of warmup followed by three measured seconds. CPU samples were too sparse to attribute a speed change. Input values had the highest sampled allocation weight on both sides. Both recordings included two collections, with 3.13 → 3.77 ms of total GC pauses.

```sh
git worktree add --detach reports/local/inbox-base 2488916b6d51065f3945e0fcea91b790dd73bf9d
(cd reports/local/inbox-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/inbox.json --base reports/local/inbox-base --collect inbox
python3 scripts/paired_workload.py reports/performance-audit/session-input-2026-12-30/paired.json
```

### Allocation with pending input

The [fixed-work matrix](../reports/performance-audit/session-input-2026-12-30/admission.json) uses the same host and JVM with the two core JARs and the shared probe. It repeats the [admission experiment](#session-admission-under-contention) in 72 fresh JVMs with identical warmup and sample counts per producer. Each case uses three ABBA blocks with case order reversed in the second. Elapsed time per frame is the reciprocal of total throughput. The ratio is the mean and range of A/B per block. CPU and allocated bytes are process totals per frame. P50 and P99 measure submit to output latency for each frame.

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 / 1 | 1.00× [0.99–1.03] | 5.71 → 5.71 | 6.71 → 6.63 | 255.83 → 223.86 | 8.29 → 8.12 | 15.68 → 16.27 |
| 1 / 64 | 0.96× [0.92–0.98] | 0.27 → 0.28 | 0.60 → 0.66 | 184.52 → 152.33 | 12.88 → 13.14 | 26.73 → 29.35 |
| 16 / 64 | 0.99× [0.90–1.04] | 1.26 → 1.28 | 1.59 → 1.59 | 187.37 → 155.16 | 67.99 → 69.59 | 188.33 → 202.03 |
| 16 / 1 | 1.00× [0.97–1.02] | 6.13 → 6.16 | 7.53 → 7.57 | 256.00 → 223.98 | 102.57 → 102.50 | 187.74 → 194.40 |
| 128 / 1 | 1.00× [0.99–1.02] | 8.99 → 8.97 | 11.51 → 11.60 | 256.47 → 224.47 | 1129.66 → 1132.59 | 1480.31 → 1460.58 |
| 384 / 1 | 0.99× [0.99–1.00] | 14.22 → 14.32 | 18.88 → 18.79 | 256.54 → 224.57 | 5390.60 → 5431.42 | 6033.26 → 6292.29 |

```sh
python3 scripts/session_admission.py reports/local/inbox-admission.json --collect reports/local/inbox-base
python3 scripts/session_admission.py reports/performance-audit/session-input-2026-12-30/admission.json
```

### Virtual thread queue and routing costs

The [earlier Java 21 comparison](#worker-waits-across-runtimes) measured 0.94× with 16 writers and a single slot. Here the same host and Java 21 settings run the same six cases and validate the actual virtual threads in 72 fresh JVMs per comparison. The [incremental pair](../reports/performance-audit/session-input-2026-12-30/inbox21.json) isolates the queue against `2488916`. That 16-writer, one-slot case measured 1.01× [0.99–1.02].

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 / 1 | 0.98× [0.94–1.03] | 5.63 → 5.71 | 15.92 → 16.60 | 376.97 → 346.88 | 7.85 → 7.98 | 22.13 → 22.19 |
| 1 / 64 | 1.06× [1.06–1.08] | 0.32 → 0.30 | 1.12 → 1.02 | 187.03 → 140.23 | 14.18 → 13.48 | 44.21 → 39.77 |
| 16 / 64 | 1.03× [0.99–1.06] | 2.27 → 2.21 | 9.08 → 8.87 | 279.91 → 237.57 | 146.85 → 142.83 | 814.65 → 797.39 |
| 16 / 1 | 1.01× [0.99–1.02] | 6.34 → 6.29 | 22.65 → 23.17 | 549.06 → 509.62 | 99.56 → 99.15 | 387.92 → 378.33 |
| 128 / 1 | 0.98× [0.94–1.03] | 6.66 → 6.78 | 31.17 → 31.41 | 441.70 → 411.30 | 762.22 → 773.44 | 3011.85 → 3089.80 |
| 384 / 1 | 1.00× [0.98–1.02] | 6.03 → 6.05 | 22.78 → 23.03 | 490.19 → 469.59 | 2121.54 → 2123.90 | 7556.95 → 7801.97 |

The [cumulative pair](../reports/performance-audit/session-input-2026-12-30/dispatch21.json) holds the same candidate and uses `186a586`, before routing changed. With 16 writers it measured 0.95× [0.93–0.96] for one slot (P99 344.47 → 375.95 µs) and 1.14× [1.13–1.17] for 64 slots. With 384 writers sharing one slot it measured 1.02× [0.94–1.09] (P99 7576.03 → 7608.62 µs).

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 / 1 | 1.07× [1.05–1.09] | 6.02 → 5.62 | 17.19 → 16.02 | 557.26 → 345.13 | 8.47 → 7.85 | 22.82 → 22.20 |
| 1 / 64 | 1.24× [1.19–1.29] | 0.39 → 0.32 | 1.26 → 1.07 | 325.54 → 155.63 | 17.24 → 13.80 | 71.77 → 42.08 |
| 16 / 64 | 1.14× [1.13–1.17] | 2.55 → 2.24 | 9.84 → 9.27 | 451.65 → 247.99 | 172.03 → 145.33 | 826.88 → 788.03 |
| 16 / 1 | 0.95× [0.93–0.96] | 5.85 → 6.18 | 19.65 → 21.79 | 667.14 → 507.88 | 93.92 → 97.88 | 344.47 → 375.95 |
| 128 / 1 | 0.95× [0.91–0.99] | 6.43 → 6.79 | 28.83 → 30.87 | 601.87 → 410.76 | 746.08 → 767.90 | 2678.19 → 2934.41 |
| 384 / 1 | 1.02× [0.94–1.09] | 6.05 → 5.98 | 22.76 → 22.01 | 639.20 → 458.56 | 2114.58 → 2140.77 | 7576.03 → 7608.62 |

```sh
git worktree add --detach reports/local/before-routing 186a586a6f7422d81a8e9356ea8ce4742a098ecf
(cd reports/local/before-routing && ./mvnw -B -ntp -pl ominicat-core -am -DskipTests clean package)
export PATH="$JAVA_21_HOME/bin:$PATH"
python3 scripts/session_admission.py reports/local/queue-21.json --collect reports/local/inbox-base --java 21
python3 scripts/session_admission.py reports/local/combined-21.json --collect reports/local/before-routing --java 21
python3 scripts/session_admission.py reports/performance-audit/session-input-2026-12-30/inbox21.json --java 21
python3 scripts/session_admission.py reports/performance-audit/session-input-2026-12-30/dispatch21.json --java 21
```

## Recovery after a failed join

Previously a timeout raised by a branch could leave a sibling holding output state. The branch reports its cause inside a named exception, so a check for the shared deadline exception alone missed it. A [regression test](../ominicat-core/src/test/java/io/ominicat/core/ParallelFailureResetTest.java) observes a successful secondary followed by an old text frame at the next primary call. A failed fork now leaves a reset pending even when a fallback handled the error. A failed explicit reset also stays pending. Delivery after a successful join remains outside the recovery boundary.

Baseline `375da5f` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/failed-join-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `success-1` | 6772.77 [6635.67–6911.47] | 6809.70 [6697.68–6893.05] | 0.99× [0.99–1.00] | 536.42 → 536.43 |
| `success-4` | 9758.56 [9405.01–10932.12] | 9886.89 [9503.51–10899.57] | 0.99× [0.94–1.03] | 1047.94 → 1047.87 |
| `recover-1` | 17058.48 [16822.87–17248.40] | 23484.56 [23220.27–23847.93] | 0.73× [0.71–0.74] | 3422.82 → 3802.91 |
| `recover-4` | 22207.26 [21561.82–22620.01] | 31899.04 [31379.50–32250.65] | 0.70× [0.69–0.71] | 4310.11 → 4981.57 |
| `recover-16` | 35062.49 [34340.00–36032.07] | 51161.83 [49814.95–53126.48] | 0.69× [0.68–0.69] | 7689.68 → 9334.37 |

`ParallelRecoveryProbe` runs one successful call or a simulated `SocketTimeoutException`, secondary output and one successful primary call. The suffix is branch count. Each operation checks output identity, join order, injected failures and reset counts. Branches are stateless except for counters. Only B performs the extra recovery pass in the failure cases. The sixth iteration is archived separately because worker teardown can overlap it. This measures the added recovery cost without a network wait. Successful joins with one and four branches measured 0.99× [0.99–1.00] and 0.99× [0.94–1.03]. The four-branch control allocated 1048 → 1048 B/op. With an injected failure and the next call, one, four and sixteen branches measured 0.73× [0.71–0.74], 0.70× [0.69–0.71] and 0.69× [0.68–0.69]. Four branches took 22.21 → 31.90 µs per pair and allocated 4310 → 4982 B/op. Separate JFR recordings covered startup, two seconds of warmup and three seconds of measured recovery with four branches. Each yielded ten CPU samples and four collections. Object arrays carried the most sampled allocation weight on both sides. GC pauses summed to 5.58 → 5.91 ms. CPU sampling was too sparse for attribution.

```sh
git worktree add --detach reports/local/fork-failure-base 375da5f9eb918fb8d77bfcc0e0de5c624126cf4b
(cd reports/local/fork-failure-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/fork-failure.json --base reports/local/fork-failure-base --collect fork-failure
python3 scripts/paired_workload.py reports/performance-audit/failed-join-2026-12-30/paired.json
```

## Cancellation registration and release

Only the session worker may read or close the cancellation registration scope on each handle. Checking the thread first keeps that flag worker-local. Publishing the action to a live handle or deferring it after cancellation still takes the session lock.

`ResetCycleProbe` includes every submission, registration, release, reset hook and a stale callback check for nonempty cycles. The zero case interrupts an idle session. No network, retries or provider clocks enter these timings.

Baseline `d3d6d74` (A) and candidate (B) use the same [first fixture](../reports/performance-audit/release-batch-2026-12-30/paired.json) and [second fixture](../reports/performance-audit/release-callback-2026-12-30/paired.json) on separate server JARs. Both archives include all iterations and SHA-256 hashes for sources and artifacts. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, JMH 1.37, 512 MiB fixed heap and one caller with GC profiling. Each JVM runs 3 × 500 ms warmup, then 5 × 500 ms measurement. The sixth iteration with teardown is archived separately for fixtures that own workers. Times show the mean and range of six JVM means per side. A/B reports the mean and range of three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `0` | 6673.34 [6425.59–6867.01] | 6677.58 [6265.03–6893.13] | 1.00× [0.99–1.01] | 32.09 → 32.09 |
| `1` | 13460.18 [12909.26–13826.99] | 13442.69 [13020.81–13677.89] | 1.00× [0.98–1.01] | 128.17 → 128.18 |
| `4` | 12092.00 [11909.39–12282.49] | 12309.29 [12165.33–12479.39] | 0.98× [0.97–0.99] | 320.16 → 320.16 |
| `64` | 22854.18 [22584.55–23478.72] | 21991.12 [21910.99–22075.84] | 1.04× [1.03–1.05] | 4160.50 → 4160.61 |

With one registered action the complete cycle measured 13.46 → 13.44 µs (1.00× [0.98–1.01]) and 128 → 128 B/op. With 64 it measured 1.04× [1.03–1.05] and 4160 → 4161 B/op. The largest increase in mean time was 1.8% for `4`. The following `SessionRoutingProbe` comparisons keep four stages and one outstanding request. The first runs synchronously and the other two resume from a provider thread.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `raw-session-4` | 6793.35 [6539.96–6929.04] | 6770.95 [6368.80–7130.45] | 1.00× [0.96–1.04] | 296.11 → 280.12 |
| `raw-async-4` | 6499.39 [6427.31–6586.85] | 6539.77 [6483.93–6618.70] | 0.99× [0.99–1.00] | 352.11 → 352.10 |
| `envelope-async-4` | 6253.21 [6183.84–6383.18] | 6289.74 [6228.69–6418.27] | 0.99× [0.98–1.01] | 1188.10 → 1192.10 |

The callback cases measured 0.99× [0.99–1.00] raw and 0.99× [0.98–1.01] with envelopes. The largest increase in mean time was 0.6% for `raw-async-4`.

```sh
git worktree add --detach reports/local/release-base d3d6d748c7738b78e419fcee71388dfc9a381fa9
(cd reports/local/release-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for key in release callback; do
  python3 scripts/paired_workload.py "reports/local/$key.json" --base reports/local/release-base --collect "$key"
done
python3 scripts/paired_workload.py reports/performance-audit/release-batch-2026-12-30/paired.json
python3 scripts/paired_workload.py reports/performance-audit/release-callback-2026-12-30/paired.json
```

### Cumulative release cost

The [cumulative comparison](../reports/performance-audit/release-total-2026-12-30/paired.json) retains the earlier baseline `d930174` and `ResetCycleProbe` fixture from the [session routing trial](#rechecking-single-operation-reset). Both reset tables use the same candidate, host and settings. The one-operation cycle measured 0.92× [0.90–0.94] with 368 → 128 B/op, and the 64-operation cycle measured 1.60× [1.57–1.64] with 13506 → 4161 B/op. This includes handle retirement, routing, queueing and cleanup changes. The largest increase in mean time was 8.2% for `1`.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `0` | 6769.59 [6616.43–6879.83] | 6568.89 [6332.34–6768.40] | 1.03× [0.99–1.06] | 85.62 → 32.09 |
| `1` | 12361.38 [12231.19–12673.81] | 13372.13 [12747.36–13637.53] | 0.92× [0.90–0.94] | 368.36 → 128.17 |
| `4` | 12491.06 [12149.25–12844.26] | 12130.86 [11975.20–12524.95] | 1.03× [1.02–1.04] | 992.31 → 320.16 |
| `64` | 35153.71 [34436.39–35914.57] | 21916.82 [21689.34–22131.69] | 1.60× [1.57–1.64] | 13505.95 → 4160.62 |

```sh
git worktree add --detach reports/local/previous-reset d930174158aeca9ff70e9af419e0c0dc0f70d2ff
(cd reports/local/previous-reset && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
python3 scripts/paired_workload.py reports/local/release-total.json --base reports/local/previous-reset --collect cancel-cycle
python3 scripts/paired_workload.py reports/performance-audit/release-total-2026-12-30/paired.json
```

## Worker handoff under backpressure

The [earlier queue recheck](#virtual-thread-queue-and-routing-costs) reproduced a throughput and P99 regression on Java 21 with 16 timed producers sharing one slot. This comparison uses three paired ABBA blocks per scenario on the same Apple M2 Pro, macOS 26.3 arm64, fixed 512 MiB heap and Homebrew Java 17 or 21. The kernels, probe and JVM settings are pinned in the linked results. A Java 17 build produces all JARs. The Java 21 run verifies virtual workers. The candidate is held fixed in all 288 JVMs.

Each timed writer submits unique inputs through four stages. The probe checks per-writer order, terminal values and complete accounting. Each row reports the mean and range of paired elapsed-time ratios per block, mean wall and process CPU time and JVM allocation per frame, and mean of per-fork latency percentiles. The first two matrices repeat the original [warmups and counts](#session-admission-under-contention) against `5851193` (A). [Java 17](../reports/performance-audit/worker-handoff-2026-12-30/java17.json) and [Java 21](../reports/performance-audit/worker-handoff-2026-12-30/java21.json) each use 72 fresh JVMs.

**Java 17**

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 / 1 | 1.19× [1.15–1.22] | 5.78 → 4.86 | 6.82 → 6.67 | 223.85 → 218.73 | 8.40 → 6.70 | 16.26 → 16.33 |
| 1 / 64 | 0.99× [0.97–1.03] | 0.28 → 0.29 | 0.67 → 0.65 | 152.59 → 152.63 | 13.24 → 13.19 | 29.72 → 29.26 |
| 16 / 64 | 0.98× [0.96–1.01] | 1.26 → 1.29 | 1.59 → 1.73 | 152.55 → 157.83 | 67.62 → 68.54 | 190.18 → 207.79 |
| 16 / 1 | 1.25× [1.22–1.28] | 6.05 → 4.85 | 7.31 → 6.96 | 223.98 → 221.11 | 102.01 → 71.72 | 173.13 → 164.39 |
| 128 / 1 | 1.44× [1.40–1.47] | 8.97 → 6.21 | 11.68 → 11.36 | 224.50 → 219.85 | 1125.01 → 719.28 | 1544.39 → 1869.41 |
| 384 / 1 | 1.11× [1.10–1.11] | 14.01 → 12.64 | 18.61 → 18.74 | 224.57 → 198.37 | 5318.78 → 4771.72 | 5817.56 → 6180.35 |

**Java 21**

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 / 1 | 1.03× [1.01–1.06] | 5.74 → 5.55 | 16.78 → 20.09 | 345.58 → 364.16 | 7.98 → 8.45 | 22.86 → 26.34 |
| 1 / 64 | 0.96× [0.91–1.03] | 0.32 → 0.33 | 1.03 → 1.14 | 132.15 → 149.40 | 13.62 → 13.60 | 42.47 → 45.69 |
| 16 / 64 | 1.02× [1.00–1.05] | 2.21 → 2.16 | 8.92 → 8.97 | 243.68 → 214.01 | 142.79 → 140.23 | 806.17 → 778.44 |
| 16 / 1 | 1.06× [0.92–1.13] | 6.44 → 6.11 | 23.10 → 22.75 | 514.05 → 498.65 | 101.40 → 98.40 | 390.56 → 321.15 |
| 128 / 1 | 1.07× [0.99–1.14] | 6.46 → 6.04 | 27.43 → 31.09 | 410.98 → 408.18 | 734.85 → 696.67 | 2872.49 → 2273.20 |
| 384 / 1 | 1.10× [1.08–1.15] | 6.13 → 5.55 | 23.25 → 22.90 | 476.39 → 466.63 | 2165.08 → 1983.27 | 7673.46 → 6087.98 |

The longer single-slot runs use 4096 warmup and 8192 measured frames per writer at 16 writers, and 256 warmup and 512 measured per writer at 128 and 384 writers. [Java 17](../reports/performance-audit/worker-handoff-2026-12-30/long17.json) and [Java 21](../reports/performance-audit/worker-handoff-2026-12-30/long21.json) each use 36 additional JVMs.

**Java 17**

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 16 / 1 | 1.22× [1.20–1.25] | 5.64 → 4.62 | 6.58 → 6.15 | 206.53 → 192.44 | 91.56 → 70.82 | 158.87 → 156.99 |
| 128 / 1 | 1.21× [0.99–1.34] | 8.36 → 7.02 | 9.72 → 9.26 | 223.98 → 212.66 | 1051.46 → 854.53 | 1773.51 → 1646.76 |
| 384 / 1 | 1.11× [1.08–1.13] | 13.22 → 11.93 | 16.25 → 15.49 | 224.03 → 193.80 | 5076.33 → 4531.81 | 5651.36 → 6320.20 |

**Java 21**

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 16 / 1 | 1.11× [1.10–1.12] | 5.25 → 4.73 | 17.61 → 17.42 | 373.06 → 350.76 | 85.52 → 78.08 | 288.08 → 212.88 |
| 128 / 1 | 1.14× [1.12–1.18] | 5.65 → 4.94 | 19.44 → 17.76 | 397.09 → 372.11 | 689.09 → 621.74 | 2557.70 → 1654.36 |
| 384 / 1 | 1.06× [1.02–1.11] | 5.18 → 4.89 | 16.73 → 17.59 | 377.79 → 372.56 | 1944.76 → 1851.62 | 6489.73 → 5518.36 |

The final [Java 21 comparison](../reports/performance-audit/worker-handoff-2026-12-30/combined21.json) repeats the first six workloads directly against `186a586`, before worker routing changed. It uses the same probe and another 72 JVMs.

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 / 1 | 1.07× [1.05–1.08] | 5.96 → 5.60 | 16.70 → 20.16 | 558.63 → 368.42 | 8.35 → 8.53 | 22.57 → 25.75 |
| 1 / 64 | 1.27× [1.25–1.30] | 0.39 → 0.31 | 1.24 → 1.06 | 325.28 → 148.46 | 17.54 → 13.58 | 76.66 → 41.48 |
| 16 / 64 | 1.15× [1.14–1.15] | 2.53 → 2.21 | 9.99 → 9.03 | 472.44 → 229.13 | 170.77 → 144.00 | 801.00 → 792.15 |
| 16 / 1 | 1.00× [0.96–1.03] | 5.86 → 5.85 | 19.80 → 23.71 | 686.50 → 494.53 | 94.21 → 92.78 | 340.46 → 311.16 |
| 128 / 1 | 1.10× [1.06–1.13] | 6.56 → 5.99 | 29.72 → 28.98 | 612.26 → 402.87 | 750.07 → 684.40 | 2589.31 → 2233.02 |
| 384 / 1 | 1.10× [1.06–1.13] | 6.04 → 5.49 | 23.92 → 21.35 | 629.18 → 454.74 | 2129.90 → 1947.92 | 7537.52 → 5937.65 |

A writer waiting for capacity remains counted until it reacquires the lock. An open worker that has just finished processing, sees an empty queue and has such a writer can give up the lock for one scheduler hint before parking. It checks all predicates again. No spinning, timeout extension or unbounded retries are involved. With 16 writers on Java 21 the original and longer one-slot tests measured 1.06× and 1.11×, with P99 390.56 → 321.15 µs and 288.08 → 212.88 µs respectively. Relative to the earlier routing baseline the same short case measured 1.00×, with P99 340.46 → 311.16 µs.

The costs vary. In the longer Java 17 runs the 16-writer CPU time was 6.58 → 6.15 µs/frame. With 384 writers the mean improved 1.11× but P99 grew from 5.65 to 6.32 ms. For 128 writers P99 increased in the shorter run and decreased in the longer one. With 384 writers on Java 21 the longer run measured 1.06× and P99 6489.73 → 5518.36 µs. Its CPU time rose from 16.73 to 17.59 µs/frame. With one writer and one slot on Java 21, CPU also rose from 16.78 to 20.09 µs/frame and P99 rose from 22.86 to 26.34 µs. At 16 writers with 64 slots the mean ratios were 0.98× and 1.02× on Java 17 and 21. Throughput and tail latency can move in opposite directions.

Separate Java 17 JFR samples cover 16 writers, one slot, 8192 warmup and 49152 measured inputs per writer, including process startup. The leading sampled CPU leaf was `java.util.DualPivotQuicksort.sort` → `java.util.DualPivotQuicksort.sort`, and the largest sampled allocation weight was `io.ominicat.benchmarks.SessionAdmissionProbe$Token` → `io.ominicat.benchmarks.SessionAdmissionProbe$Token`. GC count was 2 → 2 and summed pauses 3.04 → 2.84 ms. These short profiles are diagnostic. The timed writers and tiny synchronous stages exercise scheduler contention, not provider latency.

```sh
git worktree add --detach reports/local/handoff-base 585119345063e8582957dfbff5dd71699eaf2a63
git worktree add --detach reports/local/before-routing 186a586a6f7422d81a8e9356ea8ce4742a098ecf
for baseline in reports/local/handoff-base reports/local/before-routing; do
  (cd "$baseline" && ./mvnw -B -ntp -pl ominicat-core -am -DskipTests clean package)
done
./mvnw -B -ntp -DskipTests clean package
for feature in 17 21; do
  if [ "$feature" = 17 ]; then home="$JAVA_17_HOME"; else home="$JAVA_21_HOME"; fi
  (
    export PATH="$home/bin:$PATH"
    python3 scripts/session_admission.py reports/local/handoff-$feature.json --collect reports/local/handoff-base --java "$feature"
    python3 scripts/session_admission.py reports/local/long-$feature.json --collect reports/local/handoff-base --java "$feature" --handoff
    python3 scripts/session_admission.py reports/performance-audit/worker-handoff-2026-12-30/java$feature.json --java "$feature"
    python3 scripts/session_admission.py reports/performance-audit/worker-handoff-2026-12-30/long$feature.json --java "$feature" --handoff
  )
done
PATH="$JAVA_21_HOME/bin:$PATH" python3 scripts/session_admission.py reports/local/recovery-21.json --collect reports/local/before-routing --java 21
python3 scripts/session_admission.py reports/performance-audit/worker-handoff-2026-12-30/combined21.json --java 21
```

## UTF-8 at surrogate boundaries

`WireEncodeProbe` uses the server adapter on both sides. The accepted cases run at the exact wire limit. Each operation encodes a WebSocket text message, compares all Netty bytes to the original string constructor and releases the frame. The Unicode case mixes supplementary characters, Chinese, control characters and quotes. The two long text inputs contain 65536 ASCII characters and 10922 Chinese pairs. The rejection has 512 Chinese characters and a limit of 1024 bytes. Audio is an independent control. No socket or external provider is timed.

Baseline `ef096af` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/unicode-wire-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `text` | 197.00 [190.33–218.90] | 191.09 [188.90–194.81] | 1.03× [1.01–1.06] | 944.00 → 944.00 |
| `unicode` | 3577.59 [3380.91–3750.17] | 3262.06 [3245.00–3269.31] | 1.10× [1.06–1.14] | 5288.04 → 5288.04 |
| `transcript` | 547.54 [519.37–558.77] | 536.29 [526.53–562.81] | 1.02× [0.99–1.04] | 1720.01 → 1720.01 |
| `text-envelope` | 593.87 [588.55–597.48] | 597.87 [592.31–601.96] | 0.99× [0.99–1.00] | 2024.01 → 2024.01 |
| `ascii-64k` | 100690.01 [98834.21–101660.52] | 100441.27 [99848.87–101373.90] | 1.00× [1.00–1.01] | 328769.18 → 328777.18 |
| `cjk-64k` | 43025.86 [42316.84–43361.50] | 49360.90 [48866.64–49732.54] | 0.87× [0.87–0.87] | 132056.51 → 132056.58 |
| `reject-utf8` | 510.22 [504.46–520.77] | 481.00 [477.92–483.65] | 1.06× [1.06–1.07] | 2416.01 → 2416.01 |
| `audio-640` | 1213.86 [1208.60–1225.97] | 1210.26 [1186.56–1228.71] | 1.00× [0.99–1.01] | 2104.01 → 2104.01 |

On the baseline a lone high surrogate before `且` produced a raw control byte in the next WebSocket reply. A client could no longer parse the JSON. The new test reads this reply with a strict UTF-8 decoder, checks both characters after replacing the lone half with `?`, then checks another turn and a normal close. The adapter validates surrogate pairs while counting UTF-8 bytes. A malformed pair uses the JDK encoder and the actual byte count. Valid input keeps the exact Netty allocation. Short text, mixed Unicode and transcripts measured 1.03× [1.01–1.06], 1.10× [1.06–1.14] and 1.02× [0.99–1.04]. Mixed Unicode allocated 5288 → 5288 B/op. Long ASCII and Chinese text measured 1.00× [1.00–1.01] and 0.87× [0.87–0.87]. The audio control measured 1.00× [0.99–1.01]. The largest mean increase was 14.7% for `cjk-64k`.

```sh
git worktree add --detach reports/local/unicode-wire-base ef096af61c5a0073648b48cadf82a53e3787f5e8
(cd reports/local/unicode-wire-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/unicode-wire.json --base reports/local/unicode-wire-base --collect unicode-wire
python3 scripts/paired_workload.py reports/performance-audit/unicode-wire-2026-12-30/paired.json
```

## Turn reset deadline

With the configuration field alone, a blocked turn kept replying to pings and repeated interrupts, a stalled cancellation never produced a close within the client timeout, and a late hook dispatched replacement work while the event loop was delayed. With `resetTimeoutSeconds` enabled these cases terminate with `1011`. The handler keeps one deadline across superseded resets and cancels it after success or socket shutdown. A noncooperative processor still occupies admission until it exits.

[60 WebSocket process summaries and fingerprints](../reports/performance-audit/reset-deadline-2026-12-30/paired.json) compare `ba75e09` (A) with the new code (B). `ResetRoundTrip` sends an interrupt and a unique replacement on one open connection. It verifies the acknowledgment, echo, reset count and release count. `disabled` and `one` use one synchronous stage. Only `disabled` leaves the new limit off on B. The other cases use 10 seconds on B. `sixteen` resets sixteen stages. `cancel` starts each cycle with one open asynchronous emitter. `repeated` sends four interrupts before the next input, checking all four acknowledgments and allowing coalesced hooks. A final reset, `end`, close code `1000` and zero resource gauges are checked after timing.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap. Each case uses 12 fresh JVMs (ABBA, BAAB, ABBA) with 1024 warmups and 4096 measured cycles per process. The two tables end at the verified replacement and first acknowledgment respectively. A and B show means and ranges across six processes, A/B the mean and range of the three block ratios. Arrows compare means of per-process statistics. CPU and allocation include both peers. Cold is the first warmup on the established connection. These timings include no deliberate stalls, remote networks or inference.

| Case | Full A µs | Full B µs | A/B | P50 µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `disabled` | 68.62 [66.30–71.00] | 69.03 [66.45–70.81] | 0.99 [0.98–1.02] | 64.46 → 64.72 | 130.12 → 134.28 | 276.05 → 277.98 | 5.10 → 5.10 | 1.57 → 1.64 |
| `one` | 68.46 [65.59–71.54] | 68.76 [65.73–73.29] | 1.00 [0.93–1.05] | 64.40 → 63.81 | 131.53 → 141.43 | 275.60 → 275.76 | 5.10 → 5.23 | 1.56 → 1.85 |
| `sixteen` | 69.01 [66.33–71.54] | 70.06 [67.83–74.88] | 0.99 [0.95–1.02] | 63.96 → 65.55 | 132.11 → 135.31 | 280.69 → 286.41 | 5.80 → 5.94 | 1.64 → 1.94 |
| `cancel` | 69.70 [68.54–72.00] | 69.56 [67.55–71.18] | 1.00 [0.99–1.02] | 65.58 → 66.33 | 131.14 → 134.95 | 278.24 → 285.38 | 5.14 → 5.27 | 1.59 → 1.92 |
| `repeated` | 100.23 [97.17–103.35] | 102.56 [100.01–104.39] | 0.98 [0.97–0.99] | 93.76 → 96.59 | 186.17 → 188.87 | 446.47 → 464.67 | 12.32 → 12.67 | 2.17 → 2.67 |

| Case | Ack A µs | Ack B µs | A/B | P99 µs |
| --- | ---: | ---: | ---: | ---: |
| `disabled` | 53.12 [52.04–54.16] | 53.54 [51.94–54.66] | 0.99 [0.98–1.01] | 98.78 → 101.85 |
| `one` | 53.11 [51.19–55.26] | 54.10 [52.09–57.38] | 0.98 [0.93–1.03] | 101.56 → 105.97 |
| `sixteen` | 53.30 [51.87–55.43] | 54.80 [53.22–57.76] | 0.97 [0.95–1.00] | 100.19 → 103.59 |
| `cancel` | 53.45 [52.39–55.49] | 54.22 [53.57–54.86] | 0.99 [0.98–0.99] | 100.83 → 102.65 |
| `repeated` | 56.16 [54.37–60.06] | 56.98 [54.91–59.12] | 0.99 [0.96–1.01] | 120.10 → 123.92 |

The disabled, one-stage and sixteen-stage cycles measured 0.99×, 1.00× and 0.99×. The one-stage allocation difference was +134 B/cycle. The asynchronous case measured 1.00× with P99 131.14 → 134.95 µs, and repeated interruption measured 0.98×. Separate JFR samples of the asynchronous case include startup and both peers. GC count was 2 → 2, with 3.6 → 3.65 ms total pauses.

[Kernel controls](../reports/performance-audit/reset-overhead-2026-12-30/paired.json) use the same server artifacts, one JMH 1.37 caller and the original `interrupt()` without an observer. Each case uses 12 new JVMs in the same block order with three 500 ms warmups and five measured 500 ms iterations. A sixth iteration with worker teardown is archived separately. `ResetCycleProbe` includes stale-callback rejection in nonempty cycles. One and 64 actions measured 1.00× [1.00–1.01] and 1.01× [1.00–1.03].

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `0` | 6354.16 [5318.19–6631.03] | 6518.43 [6384.90–6631.12] | 0.97× [0.92–1.01] | 32.09 → 32.08 |
| `1` | 13022.75 [12580.82–13595.15] | 13027.90 [12783.07–13238.96] | 1.00× [1.00–1.01] | 128.17 → 128.17 |
| `4` | 12041.16 [11858.32–12303.42] | 12000.71 [11594.45–12224.70] | 1.00× [0.99–1.02] | 320.16 → 320.15 |
| `64` | 22135.35 [21835.52–23147.81] | 21858.18 [21745.00–22001.45] | 1.01× [1.00–1.03] | 4160.58 → 4160.59 |

```sh
git worktree add --detach reports/local/reset-limit-base ba75e09b4d602c8a471cdf333ce98d654bed103c
(cd reports/local/reset-limit-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_transport.py reports/local/reset-limit.json --base reports/local/reset-limit-base --collect reset-limit
python3 scripts/paired_workload.py reports/local/reset-overhead.json --base reports/local/reset-limit-base --collect release
python3 scripts/paired_transport.py reports/performance-audit/reset-deadline-2026-12-30/paired.json
python3 scripts/paired_workload.py reports/performance-audit/reset-overhead-2026-12-30/paired.json
```

## Scoped calls to synchronous children

`SynchronousSink` now owns the call and its cleanup for fallback, envelope and parallel children. An emission attempt on the owner thread counts even when the downstream sink throws. A rejected cross-thread call does not count. Both references are cleared before fallback can run. The fallback path no longer needs a captured lambda and a one-element array to track an attempt.

Baseline `d4450a0` (A) and candidate (B) use the same [first fixture](../reports/performance-audit/composite-calls-2026-12-30/paired.json) and [second fixture](../reports/performance-audit/branch-calls-2026-12-30/paired.json) on separate server JARs. Both archives include all iterations and SHA-256 hashes for sources and artifacts. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, JMH 1.37, 512 MiB fixed heap and one caller with GC profiling. Each JVM runs 3 × 500 ms warmup, then 5 × 500 ms measurement. The sixth iteration with teardown is archived separately for fixtures that own workers. Times show the mean and range of six JVM means per side. A/B reports the mean and range of three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `single` | 4.08 [4.07–4.09] | 1.79 [1.78–1.79] | 2.28× [2.28–2.29] | 48.00 → 0.00 |
| `multi` | 4.12 [4.08–4.15] | 1.76 [1.74–1.76] | 2.35× [2.34–2.35] | 48.00 → 0.00 |
| `silent` | 2.92 [2.89–2.98] | 1.17 [1.16–1.17] | 2.50× [2.48–2.54] | 48.00 → 0.00 |
| `captured` | 7.26 [7.22–7.30] | 4.11 [4.03–4.16] | 1.77× [1.76–1.79] | 72.00 → 24.00 |
| `timeout` | 9.88 [9.80–10.07] | 8.29 [8.24–8.31] | 1.19× [1.19–1.20] | 48.00 → 0.00 |
| `new-timeout` | 656.38 [649.75–669.60] | 660.40 [651.75–678.84] | 0.99× [0.98–1.01] | 768.01 → 720.01 |
| `envelope` | 20.12 [19.42–20.41] | 17.98 [16.81–18.42] | 1.12× [1.11–1.12] | 112.00 → 88.00 |
| `raw` | 1.58 [1.57–1.58] | 1.64 [1.63–1.66] | 0.96× [0.96–0.96] | 0.00 → 0.00 |

`CompositeCallProbe` checks the output identity or full envelope and exact multiplicity on every invocation. Primary delivery of one or eight frames measured 2.28× [2.28–2.29] and 2.35× [2.34–2.35]. When the processor keeps the last sink, the result was 1.77× [1.76–1.79] and 72 → 24 B/op. A reused `TimeoutException` isolates transfer to the backup (1.19× [1.19–1.20]). Constructing a fresh exception for each attempt includes stack capture (0.99× [0.98–1.01]). Neither case waits on a clock or provider. Deriving an envelope with deterministic time and ID measured 1.12× [1.11–1.12]. The following `ParallelJoinProbe` controls include branch scheduling, joining and exact ordered outputs.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `1-0` | 6842.75 [6807.07–6881.11] | 6836.35 [6737.68–6948.04] | 1.00× [0.99–1.01] | 416.54 → 416.38 |
| `4-1` | 9696.36 [9625.17–9851.08] | 9560.15 [9385.39–9787.80] | 1.01× [1.01–1.02] | 975.99 → 879.58 |
| `2-4096` | 42324.29 [42033.92–42857.01] | 39473.88 [39281.54–39665.81] | 1.07× [1.07–1.08] | 66485.87 → 66437.60 |

Four branches with one frame each measured 1.01× [1.01–1.02]. Two branches producing 4096 frames each measured 1.07× [1.07–1.08]. The largest mean increase was 4.0% for `raw`.

```sh
git worktree add --detach reports/local/composite-base d4450a0680c03888af5e4dbc972768cf845d65ad
(cd reports/local/composite-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for key in composite branch-call; do
  python3 scripts/paired_workload.py "reports/local/$key.json" --base reports/local/composite-base --collect "$key"
done
python3 scripts/paired_workload.py reports/performance-audit/composite-calls-2026-12-30/paired.json
python3 scripts/paired_workload.py reports/performance-audit/branch-calls-2026-12-30/paired.json
```

## Chat request encoding

`ChatUploadProbe` alternates two inputs per scenario. Each direct processor call posts to a synthetic HTTP server on loopback, reads an SSE reply and checks the exact text and turn boundary. The peer decodes both initial requests as JSON against independently assembled objects outside timing. Every subsequent request must match its own validated bytes, length, method and content type. `first` includes creating and closing a fresh chat processor for each short prompt, with a shared connection pool. Other scenarios reuse a configured processor. The long inputs contain 65536 ASCII characters or 8192 repetitions of Chinese text, an emoji and a newline plus one digit. Images contain 96 bytes, 64 KiB and 1 MiB of synthetic data. Allocation includes both peers. Timing excludes session scheduling, external networks and inference.

Baseline `8a2af20` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/chat-upload-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `text` | 130423.41 [125074.78–134516.15] | 128877.74 [126680.31–131399.41] | 1.01× [1.00–1.04] | 72686.34 → 72430.02 |
| `first` | 130384.58 [126433.92–133989.11] | 132661.06 [130617.58–134200.46] | 0.98× [0.97–0.99] | 74130.62 → 77586.67 |
| `text-64k` | 204028.23 [198519.24–206425.24] | 202981.99 [200752.83–205787.61] | 1.01× [0.99–1.02] | 259016.80 → 258668.09 |
| `text-cjk` | 281551.45 [274975.67–286258.46] | 281540.47 [279157.00–285817.59] | 1.00× [0.98–1.01] | 537602.02 → 537513.50 |
| `image-96` | 128922.36 [126625.03–130485.69] | 129557.92 [124282.45–132749.01] | 1.00× [0.99–1.01] | 74618.21 → 74249.77 |
| `image-64k` | 245522.29 [241784.10–248999.82] | 167243.66 [164219.53–169724.63] | 1.47× [1.46–1.48] | 650183.71 → 315506.18 |
| `image-1m` | 2611041.88 [2583627.49–2633843.70] | 1485101.78 [1460935.87–1525772.27] | 1.76× [1.74–1.77] | 9478764.58 → 3939500.18 |

`ChatRequest` retains only immutable configuration, including the system message and a pre-encoded image prefix. Jackson writes each text request in one pass. This avoids a second copy of long escaped prompts. Jackson also quotes every configured string in the image prefix. The image data URL uses the validated ASCII media type and basic Base64 without a separate encoded string and concatenated URL. The HTTP client uses `BodyPublishers.concat` to send the prefix, encoded bytes and suffix as one request with known length. The JDK owns demand, cancellation and repeat subscriptions.

`ChatUploadRecoveryTest` uses a separate loopback HTTP peer. It pauses the upload of a 4 MiB image after reading 32 KiB of the request. A session interrupt allows a new text request to complete with its own reply and `TURN_END` before the old handler is released. Counts end at one cancellation, one processed input and zero failures. Reused and fresh short-text processors measured 1.01× [1.00–1.04] and 0.98× [0.97–0.99]. The fresh case allocated 74131 → 77587 B/op. Long ASCII and multilingual requests measured 1.01× [0.99–1.02] and 1.00× [0.98–1.01]. Images, in increasing order, measured 1.00× [0.99–1.01], 1.47× [1.46–1.48] and 1.76× [1.74–1.77]. The two larger cases allocated 650184 → 315506 B/op and 9478765 → 3939500 B/op.

```sh
git worktree add --detach reports/local/chat-upload-base 8a2af20a8a5a55a173ef97db95fabf6c834561e8
(cd reports/local/chat-upload-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/chat-upload.json --base reports/local/chat-upload-base --collect chat-upload
python3 scripts/paired_workload.py reports/performance-audit/chat-upload-2026-12-30/paired.json
```

## Immutable media construction

`MediaSnapshotProbe` builds immutable frames from positioned heap views and a direct read-only PCM view. Sizes are 640 and 3840 bytes of 16 kHz mono PCM16 and 96 bytes, 64 KiB and 1 MiB of synthetic image data. Every operation checks metadata, read-only access, position and all payload bytes. The constructor cases modify the last byte of the source and check isolation. Separate decode cases use the public JSON codec on fixed 640-byte PCM and 96-byte and 64 KiB image payloads, including Base64 conversion. Invalid writes are checked in unit tests outside timing. This excludes transport, dispatch, microphone and image file decoding.

Baseline `b9d8a05` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/media-snapshots-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `pcm-640` | 60.09 [59.44–60.57] | 58.91 [58.65–59.05] | 1.02× [1.01–1.02] | 752.00 → 752.00 |
| `pcm-3840` | 278.96 [272.30–287.83] | 275.91 [272.30–281.03] | 1.01× [1.00–1.02] | 3952.00 → 3952.00 |
| `direct-640` | 58.30 [58.18–58.67] | 58.64 [58.54–58.78] | 0.99× [0.99–1.00] | 752.00 → 752.00 |
| `image-96` | 164.11 [162.63–165.65] | 21.80 [21.73–21.94] | 7.53× [7.49–7.59] | 2004.00 → 192.00 |
| `image-64k` | 4531.68 [4508.44–4555.78] | 4317.74 [4298.80–4345.61] | 1.05× [1.05–1.05] | 67456.05 → 65632.05 |
| `image-1m` | 72757.11 [71211.84–74105.54] | 71345.37 [70763.81–71690.24] | 1.02× [1.01–1.03] | 1050496.86 → 1048728.84 |
| `decode-pcm` | 1164.85 [1157.24–1172.14] | 1150.01 [1141.98–1159.66] | 1.01× [1.01–1.02] | 4840.01 → 4784.01 |
| `decode-thumbnail` | 525.41 [505.38–548.94] | 381.05 [370.71–387.26] | 1.38× [1.34–1.43] | 3856.01 → 2000.00 |
| `decode-image` | 238575.53 [235691.99–242400.46] | 238635.03 [235209.50–243105.45] | 1.00× [0.99–1.01] | 527884.44 → 526013.76 |

Absolute reads preserve the source cursor and mark. The result owns a private copy and exposes fresh read-only views. ASCII media type validation no longer compiles a regular expression per frame. For 640-byte PCM, heap and direct cases measured 1.02× [1.01–1.02] and 0.99× [0.99–1.00]. Heap allocation per operation in the former was 752 → 752 B/op. Images in increasing size order measured 7.53× [7.49–7.59], 1.05× [1.05–1.05] and 1.02× [1.01–1.03]. The smallest image allocated 2004 → 192 B/op. Complete JSON decoding measured 1.01× [1.01–1.02] for PCM and 1.38× [1.34–1.43] and 1.00× [0.99–1.01] for the two image sizes. Large payloads still require copying and full byte comparison.

```sh
git worktree add --detach reports/local/media-base b9d8a059ddf52ba1fa5b75d8a74d98fdca83e523
(cd reports/local/media-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/media.json --base reports/local/media-base --collect media
python3 scripts/paired_workload.py reports/performance-audit/media-snapshots-2026-12-30/paired.json
```

## Ephemeral wildcard listeners

The wildcard-host integration check once received `404` for `/health` during a Java 21 run. The listener expected to handle that request returns `200` on this path. The failing socket was not traced. A local control reproduced overlapping port assignments on macOS 26.3 arm64. With 48 loopback listeners held open, 20000 wildcard binds to port zero selected a held port 48 times on each of Java 17.0.21.1 and 21.0.13.1. Asking the OS for a candidate on an unconnected socket and binding the explicit port with address reuse disabled had zero overlaps on both runs. The [optional check](../validation/transport/WildcardPortCheck.java) compares only port numbers it allocated and never sends requests. SHA-256 `6c7e9db988663af3ed68d30f0f637200b523482b42691e29a58a3a40950cf79b`. Other OS allocators may give different counts.

A conflicting bind can still race candidate selection. Only the explicit wildcard bind establishes ownership. The runtime tries at most 32 candidates on `BindException`. Fixed ports, specific interfaces and other failures keep single-attempt behavior. Tests force one real loopback conflict, exercise both wildcard families with controlled failures and check the attempt limit. Existing HTTP status and WebSocket upgrade assertions are unchanged.

[ListenerLifecycle](../reports/performance-audit/wildcard-port-2026-12-30/paired.json) compares `2078994` (A) with this change (B) on Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1 and a fixed 512 MiB heap. Each case uses 12 fresh JVMs in ABBA, BAAB, ABBA order. Each JVM warms up 64 times and measures 192 cycles. One cycle constructs the server from a prepared config and registry, starts it, checks its port, closes it and verifies resource release. The first timestamp is readiness. Complete includes shutdown. No clients connect. Means and ranges cover six JVMs per side. Readiness A/B gives the mean and range of the three block ratios. CPU and allocation cover the process during measured cycles.

| Host | Ready A µs | Ready B µs | Ready A/B | Complete µs | CPU µs | KiB/cycle |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `loopback` | 280.56 [277.17–284.70] | 278.15 [274.54–282.52] | 1.01 [1.00–1.02] | 592.69 → 590.30 | 1279.64 → 1282.24 | 120.33 → 120.30 |
| `wildcard` | 324.72 [319.12–332.29] | 337.50 [329.45–342.08] | 0.96 [0.95–0.97] | 636.39 → 650.17 | 1313.39 → 1329.90 | 120.39 → 121.00 |

```sh
git worktree add --detach reports/local/binding-base 20789942b896c8537a294ad75de7ed1517956b4f
(cd reports/local/binding-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/wildcard.json --base reports/local/binding-base --collect wildcard
python3 scripts/paired_transport.py reports/performance-audit/wildcard-port-2026-12-30/paired.json
jar=ominicat-server/target/ominicat-server.jar
classes=reports/local/port-classes
mkdir -p "$classes"
javac --release 17 -d "$classes" -cp "$jar" validation/transport/WildcardPortCheck.java
java -cp "$jar:$classes" io.ominicat.server.WildcardPortCheck
"$JAVA21_HOME/bin/java" -cp "$jar:$classes" io.ominicat.server.WildcardPortCheck
```

## Decoding inbound WebSocket frames

`WireDecodeProbe` decodes one direct Netty buffer per invocation with a seven-byte offset. Both variants borrow the same input, dispatch through one bound method handle and return an owned frame. Before and after each trial the fixture verifies complete frame equality and unchanged buffer position. Final release must reach zero. Inputs cover short text, a multilingual transcript, three PCM sizes, two image sizes and two long strings. This isolates decoding after aggregation, before submission to a session. It excludes network transfer.

Baseline `027bffa` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/inbound-frames-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `text` | 186.99 [182.05–191.25] | 187.37 [184.69–190.28] | 1.00× [0.97–1.02] | 1240.00 → 1240.00 |
| `transcript` | 722.04 [714.12–735.35] | 725.10 [723.25–727.88] | 1.00× [0.99–1.00] | 3504.01 → 3504.01 |
| `audio-640` | 1241.41 [1215.40–1255.86] | 1094.66 [1062.16–1216.75] | 1.14× [1.08–1.17] | 6744.02 → 4944.02 |
| `audio-3840` | 5061.33 [4933.31–5117.09] | 4387.93 [4225.91–5058.92] | 1.16× [1.09–1.20] | 30200.12 → 19872.09 |
| `audio-48k` | 151579.97 [150335.51–152921.87] | 59816.23 [58154.59–60422.43] | 2.53× [2.51–2.55] | 354103.00 → 225958.02 |
| `image-64k` | 244288.07 [240348.79–246980.99] | 104355.14 [102372.63–107409.67] | 2.34× [2.32–2.36] | 701021.91 → 526142.88 |
| `image-512k` | 2274100.36 [2267121.41–2282234.10] | 1097363.92 [1094697.62–1102493.65] | 2.07× [2.07–2.08] | 5861982.40 → 4460528.97 |
| `text-64k` | 144334.84 [143893.32–145199.94] | 68696.94 [66550.50–69983.32] | 2.10× [2.06–2.12] | 197868.92 → 263515.95 |
| `utf8-64k` | 73474.10 [72073.62–74811.56] | 74073.27 [72184.92–76349.13] | 0.99× [0.98–1.00] | 422581.18 → 422581.22 |

Messages of at least 512 bytes use the byte parser when the complete readable slice is ASCII. A larger text buffer inside the byte parser can raise allocation for long plain text. Smaller and non-ASCII messages use the existing string path. Both use the same JSON constraints and frame validation. PCM at 640, 3840 and 48000 bytes measured 1.14× [1.08–1.17], 1.16× [1.09–1.20] and 2.53× [2.51–2.55]. The images measured 2.34× [2.32–2.36] and 2.07× [2.07–2.08]. Allocation for the 64 KiB image was 685 → 514 KiB/op. Short text and the transcript measured 1.00× [0.97–1.02] and 1.00× [0.99–1.00]. Long ASCII text measured 2.10× [2.06–2.12] with 193 → 257 KiB/op. The long multilingual control measured 0.99× [0.98–1.00].

```sh
git worktree add --detach reports/local/inbound-base 027bffaabc416723ff140c07f4abb664651ecf80
(cd reports/local/inbound-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/inbound.json --base reports/local/inbound-base --collect inbound
python3 scripts/paired_workload.py reports/performance-audit/inbound-frames-2026-12-30/paired.json
```

## Large unescaped ASCII fields

`WireDecodeProbe` uses the inbound adapter on both versions. Its direct buffer starts at a nonzero read offset. The fixture checks the returned frame, read index and release. Images contain 64 or 512 KiB, with a second 64 KiB case in an envelope. Audio contains 640 or 48000 bytes. The long ASCII text has 65536 characters, with a second case ending in an escaped newline. The UTF-8 control mixes Chinese, emoji and ASCII. The last case carries an ignored array of 16384 small strings and a null. Timing excludes network and source generation.

Baseline `dc72879` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/plain-strings-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `audio-640` | 1114.19 [1046.65–1219.60] | 1084.88 [1051.68–1198.36] | 1.03× [1.00–1.08] | 4944.02 → 4944.01 |
| `audio-48k` | 58748.45 [56959.89–59639.75] | 59727.80 [58899.16–60201.55] | 0.98× [0.96–1.00] | 225957.95 → 225964.72 |
| `image-64k` | 104551.74 [100655.45–106537.06] | 73633.87 [73015.15–74361.44] | 1.42× [1.41–1.43] | 526142.97 → 394996.34 |
| `image-512k` | 1092849.03 [1073915.24–1106815.68] | 803901.29 [795356.00–812140.56] | 1.36× [1.36–1.36] | 4460518.62 → 3148509.82 |
| `image-envelope` | 105837.79 [104095.14–106665.45] | 74354.68 [73104.72–75120.93] | 1.42× [1.42–1.43] | 527751.28 → 396652.49 |
| `text-64k` | 68856.95 [66580.56–69829.54] | 43722.92 [43143.18–44801.28] | 1.58× [1.54–1.60] | 263511.96 → 132370.79 |
| `escape-64k` | 68810.72 [66683.13–69739.93] | 72400.68 [71009.73–74233.47] | 0.95× [0.93–0.96] | 263528.02 → 263528.54 |
| `utf8-64k` | 73138.15 [72135.32–74501.69] | 72555.69 [71141.86–74214.21] | 1.01× [1.00–1.02] | 422581.11 → 422580.97 |
| `many-values` | 321357.51 [319328.25–322483.56] | 329796.87 [327144.53–331454.69] | 0.97× [0.97–0.98] | 1303760.99 → 1303848.90 |

Jackson identifies and consumes every token. Documents containing escapes keep the normal parser path. In all other ASCII documents, for a sufficiently long `text` or `data` value with no escape and within the parser limit, the adapter creates the string directly from the input. It returns no view of the Netty buffer. Jackson still has to accept the entire document before the frame can be delivered. The smaller and larger images measured 1.42× [1.41–1.43] and 1.36× [1.36–1.36], the envelope 1.42× [1.42–1.43]. Plain text measured 1.58× [1.54–1.60] with 257 → 129 KiB/op. Escaped text and many small values measured 0.95× [0.93–0.96] and 0.97× [0.97–0.98]. The short and long audio controls measured 1.03× [1.00–1.08] and 0.98× [0.96–1.00].

In a separate local JFR recording of the 64 KiB image, 97 of 217 baseline CPU samples ended in Jackson’s string conversion. With the change, 74 of 228 ended in its token scan and 61 in the byte search. Character arrays dropped out of the top three sampled allocations. The two recordings included 74 and 76 collections with 61 and 62 ms of total pauses. These process totals cover different numbers of operations.

```sh
git worktree add --detach reports/local/plain-strings-base dc7287933f7ebb6c4c99d44a9fa478b4e98ffaf9
(cd reports/local/plain-strings-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/plain-strings.json --base reports/local/plain-strings-base --collect plain-strings
python3 scripts/paired_workload.py reports/performance-audit/plain-strings-2026-12-30/paired.json
```

## Canonical plain text frames

`PlainText` handles the exact two-field UTF-8 form emitted by `FrameCodec` when the body contains no controls, backslashes or quotes. It checks the prefix, suffix and entire body before decoding from the borrowed buffer. The body check tests eight bytes at a time and scans a shorter suffix byte by byte. Large messages share the existing backslash search with the parser path. The same helper checks UTF-16 pairing and the exact encoded byte limit before writing. All other spellings, including trailing input, escaped characters, duplicates, envelopes and extra fields, go through the existing codec. The server still validates WebSocket input and limits frame size.

Baseline `f5d83b7` (A) and candidate (B) use the same [first fixture](../reports/performance-audit/plain-text-read-2026-12-30/paired.json) and [second fixture](../reports/performance-audit/plain-text-write-2026-12-30/paired.json) on separate server JARs. Both archives include all iterations and SHA-256 hashes for sources and artifacts. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, JMH 1.37, 512 MiB fixed heap and one caller with GC profiling. Each JVM runs 3 × 500 ms warmup, then 5 × 500 ms measurement. The sixth iteration with teardown is archived separately for fixtures that own workers. Times show the mean and range of six JVM means per side. A/B reports the mean and range of three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `text` | 184.44 [179.58–187.03] | 62.34 [60.67–63.76] | 2.96× [2.92–3.04] | 1240.00 → 104.00 |
| `bilingual` | 216.80 [214.86–218.61] | 110.40 [99.75–128.43] | 1.97× [1.84–2.18] | 1512.00 → 232.00 |
| `escaped` | 199.47 [197.03–203.41] | 211.10 [208.27–214.80] | 0.94× [0.94–0.95] | 1240.00 → 1240.00 |
| `text-64k` | 44366.77 [43937.43–44702.44] | 21702.26 [21450.32–22075.40] | 2.04× [2.04–2.06] | 132370.84 → 131145.38 |
| `escape-64k` | 72200.64 [71974.17–72932.91] | 72080.65 [71352.61–73864.57] | 1.00× [0.99–1.01] | 263532.36 → 263528.35 |
| `utf8-64k` | 73839.46 [71434.04–74957.97] | 63822.11 [63436.27–64205.83] | 1.16× [1.13–1.17] | 422581.24 → 324112.95 |
| `transcript` | 725.61 [715.81–743.40] | 721.98 [711.90–734.41] | 1.01× [0.99–1.02] | 3504.01 → 3504.01 |
| `audio-640` | 1116.90 [1067.72–1208.76] | 1079.46 [1070.83–1105.27] | 1.03× [1.00–1.06] | 4944.02 → 4948.01 |
| `image-64k` | 73989.45 [73612.04–74447.43] | 73811.00 [73442.50–74372.06] | 1.00× [1.00–1.01] | 394996.44 → 394996.35 |

`WireDecodeProbe` measures a borrowed direct buffer with a seven-byte offset. Before and after timing it checks the full frame and unchanged index. Final release must succeed. Reading short ASCII and bilingual text measured 2.96× [2.92–3.04] and 1.97× [1.84–2.18], with 1512 → 232 B/op for the latter. Large ASCII measured 2.04× [2.04–2.06]. A newline escaped at the very end forces the general parser after the scan (1.00× [0.99–1.01]). The largest mean increase was 5.8% for `escaped`. The next table measures output.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `text` | 192.67 [190.59–195.06] | 54.20 [49.44–57.32] | 3.56× [3.43–3.73] | 944.00 → 128.00 |
| `bilingual` | 219.58 [212.83–231.79] | 61.93 [61.06–62.57] | 3.55× [3.44–3.64] | 1048.00 → 136.00 |
| `unicode` | 3274.54 [3261.20–3286.20] | 3284.18 [3218.21–3377.35] | 1.00× [0.99–1.00] | 5288.04 → 5288.04 |
| `ascii-64k` | 100663.31 [100229.79–101276.56] | 68488.44 [68360.06–68627.54] | 1.47× [1.47–1.47] | 328773.18 → 65656.81 |
| `cjk-64k` | 49456.47 [49381.13–49528.20] | 48356.49 [48330.99–48375.22] | 1.02× [1.02–1.02] | 132056.58 → 65648.57 |
| `reject-utf8` | 481.91 [478.09–484.22] | 241.61 [240.96–242.17] | 1.99× [1.99–2.00] | 2416.01 → 0.00 |
| `text-envelope` | 594.02 [589.40–602.04] | 594.61 [586.54–603.73] | 1.00× [1.00–1.01] | 2024.01 → 2024.01 |
| `transcript` | 536.22 [523.27–549.55] | 540.53 [527.21–556.20] | 0.99× [0.97–1.01] | 1720.01 → 1720.01 |
| `audio-640` | 1191.15 [1128.25–1224.73] | 1210.19 [1181.72–1230.03] | 0.98× [0.97–0.99] | 2104.01 → 2104.01 |

`WireEncodeProbe` includes equality with the reference bytes and release on every accepted message. Short ASCII and bilingual writes measured 3.56× [3.43–3.73] and 3.55× [3.44–3.64]. Bilingual allocation was 1048 → 136 B/op. Large ASCII measured 1.47× [1.47–1.47], and text containing quotes and newlines measured 1.00× [0.99–1.00]. The largest mean increase was 1.6% for `audio-640`. Both probes exclude the socket, application processing and peer.

```sh
git worktree add --detach reports/local/text-read-base f5d83b7a9d5ff8ddef97bf06a310527fbc7e2dfc
(cd reports/local/text-read-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for key in text-read text-write; do
  python3 scripts/paired_workload.py "reports/local/$key.json" --base reports/local/text-read-base --collect "$key"
done
python3 scripts/paired_workload.py reports/performance-audit/plain-text-read-2026-12-30/paired.json
python3 scripts/paired_workload.py reports/performance-audit/plain-text-write-2026-12-30/paired.json
```

## Inline audio and image data

`WireDecodeProbe` borrows a direct Netty buffer with a seven-byte offset. The fixture checks the entire immutable result, reader index and final release. It covers 640, 3840 and 48000 PCM bytes, 64 and 512 KiB of random image data, the Studio image field order, an envelope, an escaped slash in the MIME type and four nonmedia controls. The input is already in memory. Network delivery, image interpretation and audio processing are outside the clock.

Baseline `02a0f00` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/inline-media-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `audio-640` | 1099.12 [1053.36–1207.95] | 755.18 [749.14–768.58] | 1.46× [1.43–1.51] | 4944.02 → 4496.01 |
| `audio-3840` | 4438.40 [4226.95–5214.59] | 1968.90 [1954.31–1977.89] | 2.25× [2.17–2.41] | 19872.09 → 15160.03 |
| `audio-48k` | 60222.85 [59453.86–60681.36] | 19476.27 [19418.60–19568.44] | 3.09× [3.09–3.09] | 225958.07 → 162361.48 |
| `image-64k` | 74459.85 [73569.51–74922.85] | 25662.92 [25580.60–25756.42] | 2.90× [2.89–2.91] | 394996.48 → 220458.54 |
| `image-512k` | 814225.97 [807457.95–820606.98] | 251677.06 [250138.32–252531.19] | 3.24× [3.22–3.25] | 3148544.60 → 1749792.88 |
| `image-studio` | 74215.46 [73417.09–74873.77] | 25772.64 [25689.97–25877.66] | 2.88× [2.87–2.88] | 395000.42 → 220458.54 |
| `image-envelope` | 75020.99 [74625.28–75473.29] | 75024.01 [74500.98–75542.61] | 1.00× [1.00–1.00] | 396652.60 → 396656.65 |
| `image-escaped` | 110200.08 [109924.19–110373.38] | 110424.75 [110100.66–110643.42] | 1.00× [0.99–1.00] | 526144.17 → 526144.27 |
| `transcript` | 733.08 [723.01–745.71] | 732.29 [720.86–745.92] | 1.00× [0.98–1.03] | 3504.01 → 3504.01 |
| `text-64k` | 21771.39 [21522.31–21973.35] | 21758.17 [21676.71–21858.17] | 1.00× [1.00–1.00] | 131145.37 → 131145.40 |
| `utf8-64k` | 64128.71 [63637.00–64290.70] | 64275.48 [64092.97–64463.55] | 1.00× [1.00–1.00] | 324112.95 → 324113.00 |
| `many-values` | 331212.75 [329198.09–333492.33] | 331430.83 [328808.13–335289.76] | 1.00× [0.99–1.01] | 1303852.18 → 1303849.65 |

Starting at 512 wire bytes the transport recognizes the standard unescaped audio and image prefixes. It keeps both string delimiters and sends the metadata to Jackson. A strict JDK base64 decode validates the omitted bytes and feeds the ordinary immutable frame constructor. Other field orders, backslashes, metadata over 4096 bytes, envelopes and unrecognized spellings use the normal parser. PCM measured 1.46× [1.43–1.51], 2.25× [2.17–2.41] and 3.09× [3.09–3.09] in increasing size order. Short PCM allocated 4944 → 4496 B/op. The 64 and 512 KiB image inputs measured 2.90× [2.89–2.91] and 3.24× [3.22–3.25]. The larger case allocated 3075 → 1709 KiB/op. Studio field order measured 2.88× [2.87–2.88]. Enveloped input and escaped metadata measured 1.00× [1.00–1.00] and 1.00× [0.99–1.00]. The long text and many-value controls measured 1.00× [1.00–1.00] and 1.00× [0.99–1.01].

In separate 64 KiB image recordings, 86 of 213 baseline CPU samples ended in the JSON string scan and 61 in a byte loop. After the change 55 of 96 ended in Netty byte search. Byte arrays led sampled allocation on both sides. Counts of collections rose from 75 to 118 and total pauses from 63 to 89 ms during the fixed-time runs. The faster loop completed more work per second despite allocating fewer bytes per operation.

```sh
git worktree add --detach reports/local/inline-media-base 02a0f0055c608a60baaa51840059d2a42ac12d07
(cd reports/local/inline-media-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/inline-media.json --base reports/local/inline-media-base --collect inline-media
python3 scripts/paired_workload.py reports/performance-audit/inline-media-2026-12-30/paired.json
```

## Provider deadlines at delivery

The [Java 17 check](https://github.com/g5n-dev/ominicat/actions/runs/52754737391/attempts/1) saw a generic `IOException` during a speech interruption. The same revision passed a retry. Four deterministic tests expose the inconsistent classification before a read, after a short read, at EOF and during buffered SSE handling. All now report `InterruptedIOException` with the interrupt flag set and an `InterruptedException` cause. A plain body deadline retains its separate failure. In a supplemental check, each version passed 250 repetitions each of the original speech and chat tests on both Java 17 and 21. These ordinary repeats alone missed the race. An additional fallback test showed that clearing the flag during cleanup could otherwise start the secondary for a cancelled request.

Two deterministic tests finish the body read inside its deadline, then report expiry on the next observation. The previous transcript and PCM paths returned their result after that last read without another check. The tests isolate this interval with a supplied clock signal. `CompatibleClient.Response.checkActive()` now checks the same monotonic budget and interruption after parsing a transcript and after making the immutable audio copy. The streamed chat path uses the same guard before output. Previously delivered data remains visible. A fresh response owns a new deadline.

Baseline `06f2c7c` (A) and candidate (B) use the same [first fixture](../reports/performance-audit/body-delivery-2026-12-30/paired.json) and [second fixture](../reports/performance-audit/transcript-delivery-2026-12-30/paired.json) on separate server JARs. Both archives include all iterations and SHA-256 hashes for sources and artifacts. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, JMH 1.37, 512 MiB fixed heap and one caller with GC profiling. Each JVM runs 3 × 500 ms warmup, then 5 × 500 ms measurement. The sixth iteration with teardown is archived separately for fixtures that own workers. Times show the mean and range of six JVM means per side. A/B reports the mean and range of three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `chat-1` | 130978.62 [128675.14–133518.96] | 129770.88 [125277.78–132584.87] | 1.01× [1.01–1.01] | 80755.13 → 81059.31 |
| `chat-128-idle` | 174339.02 [173024.60–175898.96] | 174374.54 [171712.77–178262.95] | 1.00× [0.99–1.02] | 191351.50 → 191384.74 |
| `speech-640` | 127688.24 [126609.01–128965.27] | 127193.72 [123999.06–131086.54] | 1.00× [1.00–1.01] | 51134.80 → 51114.01 |
| `speech-48000-idle` | 139781.56 [137677.67–142269.96] | 138915.78 [135255.34–142563.83] | 1.01× [1.00–1.03] | 194128.76 → 194015.79 |

`ProviderDeadlineProbe` sends real loopback HTTP requests to a synthetic peer and checks every output and boundary. One text delta measured 1.01× [1.01–1.01], and 128 deltas with the idle limit enabled measured 1.00× [0.99–1.02]. The 640-byte and 48000-byte PCM responses measured 1.00× [1.00–1.01] and 1.01× [1.00–1.03]. The second table uses `TranscriptionUploadProbe` to validate the complete multipart request and returned transcript.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `post-short` | 138819.74 [137079.94–142680.68] | 136649.70 [133137.41–140020.92] | 1.02× [1.01–1.03] | 111918.31 → 111761.76 |
| `post-long` | 259169.89 [255728.43–261988.91] | 259297.53 [257468.58–260076.52] | 1.00× [0.99–1.01] | 723039.42 → 722865.28 |

The short and long uploads measured 1.02× [1.01–1.03] and 1.00× [0.99–1.01]. These are successful requests, including both peers in one JVM. They measure neither expiry latency nor model time. The largest mean time increase was 0.0% in `post-long`.

```sh
git worktree add --detach reports/local/delivery-base 06f2c7c51ed339c150ff6675fbc61f90ce911fa6
(cd reports/local/delivery-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for key in delivery delivery-asr; do
  python3 scripts/paired_workload.py "reports/local/$key.json" --base reports/local/delivery-base --collect "$key"
done
python3 scripts/paired_workload.py reports/performance-audit/body-delivery-2026-12-30/paired.json
python3 scripts/paired_workload.py reports/performance-audit/transcript-delivery-2026-12-30/paired.json
```

## Counting text output bytes

`WireEncodeProbe` prepares and releases one WebSocket output, checking every accepted message against the reference bytes. The long groups carry approximately 64 KiB each. They distinguish repeated lowercase ASCII from actual words, spaces, numbers and uppercase characters. Other controls exercise two-, three- and four-byte UTF-8, mixed text, an escape at the very end, and a value beyond the exact 1024-byte limit. No socket or user-facing latency is measured.

Baseline `832df2e` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/text-count-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `text` | 56.07 [53.43–58.39] | 52.49 [47.97–57.57] | 1.07× [1.01–1.13] | 128.00 → 128.00 |
| `bilingual` | 60.96 [60.34–61.46] | 58.48 [57.93–59.69] | 1.04× [1.03–1.05] | 136.00 → 136.00 |
| `unicode` | 3252.05 [3205.09–3345.43] | 3275.01 [3234.83–3313.92] | 0.99× [0.98–1.01] | 5288.04 → 5288.04 |
| `ascii-64k` | 67654.09 [67470.14–67905.44] | 58630.71 [58151.12–58977.11] | 1.15× [1.15–1.16] | 65656.80 → 65656.69 |
| `cjk-64k` | 47834.00 [47746.68–47933.95] | 37670.20 [37444.41–37830.58] | 1.27× [1.27–1.27] | 65648.56 → 65648.44 |
| `prose-64k` | 68784.16 [68699.44–68994.95] | 59563.52 [59100.85–60154.78] | 1.15× [1.15–1.16] | 66680.81 → 66680.70 |
| `capital-64k` | 67654.56 [67580.55–67803.05] | 58472.01 [58179.10–58707.74] | 1.16× [1.15–1.16] | 65656.80 → 65656.69 |
| `latin-64k` | 72258.39 [71097.60–74204.32] | 67399.33 [64572.74–76240.54] | 1.07× [1.03–1.12] | 65648.85 → 65648.79 |
| `mixed-64k` | 85022.41 [84412.94–85439.78] | 77648.29 [75858.71–83071.02] | 1.10× [1.06–1.11] | 63297.00 → 63296.91 |
| `emoji-64k` | 59672.19 [59393.08–59882.95] | 52529.10 [52268.17–52729.73] | 1.14× [1.13–1.14] | 65656.70 → 65656.62 |
| `escape-last` | 140016.83 [139278.17–141818.72] | 131091.37 [129912.48–132115.01] | 1.07× [1.06–1.08] | 328809.64 → 328805.54 |
| `reject-utf8` | 241.36 [240.76–241.91] | 120.31 [119.90–120.88] | 2.01× [2.00–2.01] | 0.00 → 0.00 |
| `text-envelope` | 595.21 [583.13–606.00] | 590.81 [584.85–595.32] | 1.01× [1.00–1.02] | 2024.01 → 2024.01 |
| `transcript` | 551.04 [529.21–559.33] | 539.09 [524.19–556.25] | 1.02× [0.99–1.05] | 1720.01 → 1720.01 |
| `audio-640` | 1206.54 [1194.82–1213.23] | 1216.69 [1197.43–1232.39] | 0.99× [0.99–0.99] | 2104.01 → 2104.01 |

`PlainText` checks for escapes only in the ASCII branch. The 128-entry table covers every ASCII character. A remaining byte count starts after reserving one byte per UTF-16 unit. The scan charges only the extra bytes. Paired surrogates still contribute four bytes and an unpaired surrogate still uses the replacement path. Short ASCII and bilingual text measured 1.07× [1.01–1.13] and 1.04× [1.03–1.05]. The repeated lowercase body measured 1.15× [1.15–1.16]. English prose and the uppercase and digit control measured 1.15× [1.15–1.16] and 1.16× [1.15–1.16]. Chinese text measured 1.27× [1.27–1.27] (47.83 → 37.67 µs) with 65649 → 65648 B/op. The Latin, mixed and emoji groups measured 1.07× [1.03–1.12], 1.10× [1.06–1.11] and 1.14× [1.13–1.14]. A final newline measured 1.07× [1.06–1.08]. Early rejection measured 2.01× [2.00–2.01]. The transcript control measured 1.02× [0.99–1.05]. The largest increase was 0.8% for `audio-640`. The Unicode escape control rose from 3252 to 3275 ns. Separate equal-duration JFR samples on the Chinese case put `utf8Length` at 159 of 365 CPU leaf samples before and 98 of 339 after. Byte arrays led allocation in both. GC pauses totaled 25.60 and 29.55 ms over different operation counts.

```sh
git worktree add --detach reports/local/text-count-base 832df2eb7b5e6f8a3d4cdea7da9801ed8475cb8f
(cd reports/local/text-count-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/text-count.json --base reports/local/text-count-base --collect text-count
python3 scripts/paired_workload.py reports/performance-audit/text-count-2026-12-30/paired.json
```

## Splitting PCM channels

`ChannelSplitProbe` passes a prebuilt 16 kHz interleaved PCM16 frame to the deployed processor. Each name gives the channel count and samples per channel. `same-320` keeps the configured name on a mono frame. All other cases generate new default stream identifiers. The check includes output count, order, identifiers, format, sample cursor and a comparison with every byte of the independently generated mono inputs.

Baseline `9641b45` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/channel-split-2026-12-30/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `1-320` | 300.77 [299.45–301.40] | 57.50 [57.31–57.65] | 5.23× [5.22–5.23] | 1416.00 → 760.00 |
| `same-320` | 311.84 [310.15–313.59] | 24.33 [24.30–24.36] | 12.82× [12.77–12.90] | 1368.00 → 0.00 |
| `2-320` | 603.59 [601.09–605.72] | 443.68 [441.66–448.02] | 1.36× [1.36–1.36] | 2832.01 → 2176.01 |
| `6-320` | 1794.06 [1783.95–1803.76] | 1341.10 [1337.86–1344.86] | 1.34× [1.34–1.34] | 8496.02 → 5216.02 |
| `32-320` | 9630.42 [9582.32–9668.15] | 7569.80 [6963.73–8644.37] | 1.28× [1.23–1.37] | 45488.11 → 25198.76 |
| `2-16001` | 41621.07 [41189.31–41801.56] | 28021.39 [27883.87–28151.29] | 1.49× [1.48–1.49] | 128608.49 → 96472.33 |
| `6-16000` | 125874.63 [124989.54–126468.28] | 82092.72 [81953.94–82336.05] | 1.53× [1.53–1.54] | 385505.48 → 225088.96 |
| `2-64000` | 161938.69 [160890.99–163722.94] | 108693.92 [108477.30–108954.15] | 1.49× [1.49–1.49] | 512577.90 → 384449.28 |

A mono input can keep its immutable frame when the name matches. Renaming still constructs a snapshot. For multiple channels, one scratch buffer stays local to each call and the immutable output constructor takes a snapshot before the next channel overwrites the buffer. Mono with renaming measured 5.23× [5.22–5.23], and keeping its name measured 12.82× [12.77–12.90]. At 320 samples per channel, 2, 6 and 32 channels measured 1.36× [1.36–1.36], 1.34× [1.34–1.34] and 1.28× [1.23–1.37]. For 32 channels, allocation was 45488 → 25199 B/op. The longer stereo frames with 16001 and 64000 samples measured 1.49× [1.48–1.49] and 1.49× [1.49–1.49]. The longer 6-channel frame measured 1.53× [1.53–1.54] with 385505 → 225089 B/op. Separate fixed-duration JFR runs on 16001 stereo samples still put the split loop first for CPU samples and byte arrays first for allocation. They recorded 48 and 54 collections totaling 37.37 and 41.82 ms with different operation counts.

```sh
git worktree add --detach reports/local/split-base 9641b454be1d2c88e0cfe55b3939ce4334909e22
(cd reports/local/split-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/split.json --base reports/local/split-base --collect split
python3 scripts/paired_workload.py reports/performance-audit/channel-split-2026-12-30/paired.json
```

## Serving packaged Studio assets

On `2d5312d` (A), each GET opened the packaged file and converted its UTF-8 bytes to a Java string and back. B shares only the three packaged byte sequences. Every response still owns a read-only buffer with independent read indices and reference count. A failed load is retried. The successful files occupy 185659 payload bytes per class loader after all three are accessed. HTTP responses still specify `no-store`.

The [process summaries and artifact hashes](../reports/performance-audit/studio-assets-2026-12-30/paired.json) cover two server JARs, the same files and one shared `AssetRoundTrip` fixture. Each transaction opens a loopback HTTP connection per file and verifies status, length, media type, cache policy, sniffing policy and every byte. `page` fetches HTML, CSS and JavaScript sequentially. This measures local client and server work together. It excludes browser execution, paint and public network delays.

On Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1 with a fixed 512 MiB heap, each case uses 12 fresh JVMs (ABBA, BAAB, ABBA). Each JVM runs 256 warmups and 512 measured transactions. Times and CPU are µs per transaction. A and B give the mean and range of six process means. A/B shows the mean and range of three block ratios. Arrows compare averages of per-process statistics including percentiles, all-thread allocation and process CPU. The last column shows the first warmup in ms, after loading the comparison files in the client.

| Case | Body bytes | A µs | B µs | A/B | P50 µs | P99 µs | CPU µs | KiB/op | First ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `index` | 19188 | 411.89 [403.35–415.15] | 274.66 [271.89–278.47] | 1.50 [1.47–1.51] | 400.78 → 251.25 | 592.71 → 491.33 | 1039.09 → 774.93 | 294.34 → 53.97 | 31.98 → 30.07 |
| `style` | 56050 | 465.72 [463.27–467.45] | 298.44 [293.44–309.62] | 1.56 [1.54–1.58] | 456.72 → 282.74 | 701.65 → 494.33 | 1079.79 → 822.32 | 595.98 → 54.09 | 32.99 → 30.51 |
| `script` | 110421 | 707.74 [700.73–716.25] | 307.51 [301.26–311.88] | 2.30 [2.27–2.33] | 684.33 → 289.49 | 1019.40 → 519.38 | 1313.02 → 821.76 | 1439.61 → 54.26 | 39.37 → 30.47 |
| `page` | 185659 | 1349.77 [1294.99–1370.27] | 599.96 [578.09–618.69] | 2.25 [2.22–2.30] | 1317.92 → 584.85 | 1976.19 → 872.96 | 4078.24 → 2408.19 | 2328.66 → 161.03 | 44.74 → 35.00 |

```sh
git worktree add --detach reports/local/assets-base 2d5312dab8a33d76882e23d1e4a5181c314ececa
(cd reports/local/assets-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/assets.json --base reports/local/assets-base --collect assets
python3 scripts/paired_transport.py reports/performance-audit/studio-assets-2026-12-30/paired.json
```

## WebSocket flush tradeoffs

This experiment uses the same server JAR from `38bf33d` in three modes. A uses the existing immediate flush. After WebSocket upgrade, the fixture installs Netty `FlushConsolidationHandler(16, true)` for B. C immediately forwards the first flush, allows consolidation of later flushes, then re-enables the leading flush on the event loop. This first flush is per scheduling interval, with no application message boundary. Only the fixture modifies the channel pipeline.

`BurstRoundTrip` sends a unique masked request over loopback TCP and checks the exact ordered bytes of every reply. The first four cases return 1, 4, 16 or 64 text frames including the echo. The audio case returns the echo and 16 frames of 640 PCM bytes each. Only one request is outstanding. The peer verifies `end` and close code `1000`, then the fixture checks resource release. Real slow readers, parallel streams, interruption while output is queued and wide-area latency are outside this trial.

The [process summaries and hashes](../reports/performance-audit/transport-flush-2027-01-01/paired.json) cover Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1 and a fixed 512 MiB heap. Each case runs 18 fresh JVMs in the order ABC CBA, BCA ACB, CAB BAC. Each process warms up for 768 exchanges, then measures 2,048. Triples give A / B / C averages over six processes, including the mean of per-process P99 values. Ratios show the mean and range of three block comparisons. First and complete latency run from the request to the validated echo and last reply respectively. CPU and allocation include the client and server. Cold measures the first exchange after upgrade.

| Case | First µs | Complete µs | A/B complete | A/C complete |
| --- | ---: | ---: | ---: | ---: |
| one | 57.71 / 58.31 / 57.42 | 57.71 / 58.31 / 57.42 | 0.99× [0.98–0.99] | 1.01× [1.00–1.01] |
| four | 72.92 / 76.83 / 83.13 | 86.57 / 77.70 / 93.56 | 1.09× [1.04–1.18] | 0.98× [0.83–1.06] |
| sixteen | 111.54 / 139.74 / 123.74 | 182.31 / 142.67 / 140.27 | 1.27× [1.17–1.45] | 1.33× [1.25–1.43] |
| sixty-four | 139.61 / 196.32 / 151.30 | 444.49 / 266.47 / 265.21 | 1.68× [1.53–1.88] | 1.68× [1.58–1.73] |
| audio | 129.03 / 167.66 / 177.16 | 236.09 / 210.71 / 227.79 | 1.12× [0.93–1.30] | 1.04× [0.84–1.30] |

| Case | First P99 µs | Complete P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| one | 115.54 / 116.28 / 115.43 | 115.54 / 116.28 / 115.43 | 129.16 / 130.77 / 130.30 | 0.55 / 0.58 / 0.54 | 2.57 / 2.57 / 2.44 |
| four | 216.58 / 222.34 / 231.97 | 253.16 / 223.69 / 263.70 | 192.55 / 194.74 / 205.20 | 1.17 / 1.22 / 1.21 | 3.77 / 7.14 / 3.67 |
| sixteen | 374.42 / 924.09 / 372.94 | 560.81 / 928.03 / 398.38 | 516.99 / 396.06 / 382.60 | 3.69 / 3.74 / 3.73 | 5.02 / 5.70 / 7.60 |
| sixty-four | 313.73 / 1380.24 / 512.76 | 829.34 / 1641.56 / 974.89 | 828.32 / 625.90 / 629.06 | 14.04 / 14.19 / 14.20 | 9.28 / 8.55 / 8.41 |
| audio | 594.19 / 446.59 / 1524.41 | 860.26 / 554.19 / 1659.67 | 658.10 / 666.12 / 562.12 | 35.39 / 35.57 / 35.72 | 9.31 / 8.83 / 8.78 |

This experiment retained immediate flushing. A [later comparison](#ordered-websocket-write-groups) uses only already reserved messages. In the 64-frame exchange both alternatives cut mean completion from 444 µs to about 266 µs and reduced CPU time, at slightly higher allocation. Mean time to the first reply rose by 57 µs for B and 12 µs for C. First-reply P99 increased from 314 µs to 1,380 and 513 µs. In audio, B lowered completion P99 but delayed the first reply by 39 µs on average. C had the highest audio P99. Both audio completion ratio ranges cross one. None of the three modes consistently wins across latency, tail and CPU.

```sh
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/flush.json --collect flush
python3 scripts/paired_transport.py reports/performance-audit/transport-flush-2027-01-01/paired.json
```

## Buffered speech compatibility

`ProviderDeadlineProbe` checks all PCM in a complete local HTTP exchange with `pcmChunkMillis` omitted on both builds. Limits, response timing and sample positions retain their previous semantics. For the JVM allocation counter during teardown, the same sixth interval is recorded separately for every fork, outside the five reported intervals.

Baseline `9a83285` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/synthesis-default-2027-01-01/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `speech-640` | 130021.54 [124547.86–134991.75] | 129499.06 [125166.63–144592.24] | 1.01× [0.95–1.06] | 51341.78 → 50889.97 |
| `speech-48000` | 143643.21 [136537.76–162021.28] | 139846.75 [138332.86–142039.51] | 1.03× [1.00–1.06] | 194110.72 → 193959.16 |
| `speech-48000-idle` | 145907.48 [136251.08–156978.42] | 137352.47 [136414.87–138434.55] | 1.06× [1.03–1.13] | 193946.48 → 193909.77 |

The 640 and 48000 byte responses measured 1.01× [0.95–1.06] and 1.03× [1.00–1.06]. The latter allocated 194111 → 193959 B/op. Enabling the idle budget on the same large body measured 1.06× [1.03–1.13].

```sh
git worktree add --detach reports/local/speech-default-base 9a83285752a840c989fdf35d9402b03f9c74991b
(cd reports/local/speech-default-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/speech-default.json --base reports/local/speech-default-base --collect speech-default
python3 scripts/paired_workload.py reports/performance-audit/synthesis-default-2027-01-01/paired.json
```

## Speech before response completion

One client sends a unique text frame and a turn boundary over a loopback WebSocket. A synthetic HTTP peer validates the request and returns exact PCM bytes. `SpeechRoundTrip` validates the text echo, format, track, positions, all samples, boundary, request count, close code `1000` and resource release. First audio ends after the client decodes and checks the first complete audio frame. Complete includes the final boundary. Neither clock includes speaker playback or model inference.

The same server artifact uses `pcmChunkMillis` equal to 0 (A), 20 (B) or 200 (C). The first three sources send 640, 48000 and 144000 bytes immediately. The paced peer sends 50, 150 or 250 writes of 960 bytes, targeting one write every 20 ms from the start of the response body. The 1, 3 and 5 s cases hold cadence and first-write delay constant while changing only the response length. The three modes receive identical samples for each duration. Every buffered reply contains one audio frame. The 3 s replies in B and C contain 150 and 15 respectively. A frame already handed off cannot be recalled after a later error.

[Process summaries and hashes](../reports/performance-audit/synthesis-frames-2027-01-01/paired.json) cover Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1 and a fixed 512 MiB heap. Each case uses 18 fresh JVMs in ABC CBA, BCA ACB and CAB BAC order. Each immediate case warms up 64 turns then measures 128. Each paced case warms up 2 then measures 5 per JVM. Triples show A / B / C means. Ratios give the mean and range of three paired block ratios. Process CPU and allocated bytes include the client and peer. Cold covers a separate first exchange within warmup.

| Case | First audio µs | Complete µs | A/B first | A/C first |
| --- | ---: | ---: | ---: | ---: |
| short | 864.95 / 861.67 / 889.91 | 873.32 / 870.60 / 898.39 | 1.00× [0.99–1.01] | 0.97× [0.96–0.98] |
| one-second | 1251.25 / 698.50 / 799.48 | 1259.65 / 1245.24 / 1036.98 | 1.80× [1.69–1.94] | 1.57× [1.51–1.64] |
| three-seconds | 2036.16 / 657.39 / 790.05 | 2044.62 / 1858.64 / 1454.46 | 3.10× [3.03–3.25] | 2.58× [2.55–2.61] |
| paced-1s | 1014954.82 / 31789.82 / 211834.49 | 1015039.73 / 1010138.03 / 1011633.64 | 31.95× [30.90–33.18] | 4.79× [4.78–4.80] |
| paced-3s | 3012164.96 / 29438.47 / 208123.17 | 3012232.42 / 3009864.94 / 3008914.70 | 102.81× [94.36–111.74] | 14.47× [14.41–14.57] |
| paced-5s | 5012912.13 / 29923.79 / 209087.73 | 5012993.27 / 5008535.18 / 5008771.60 | 167.76× [160.79–176.12] | 23.98× [23.77–24.23] |

| Case | A/B complete | A/C complete | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| short | 1.00× [0.99–1.01] | 0.97× [0.96–0.98] | 2417.91 / 2420.34 / 2555.16 | 63.12 / 63.53 / 71.95 | 59.55 / 60.21 / 59.54 |
| one-second | 1.01× [1.00–1.04] | 1.22× [1.18–1.26] | 2925.98 / 5854.86 / 3771.95 | 718.37 / 761.26 / 699.28 | 65.72 / 64.98 / 62.03 |
| three-seconds | 1.10× [1.07–1.15] | 1.41× [1.40–1.41] | 4622.06 / 9669.54 / 7339.61 | 2682.04 / 2165.39 / 1979.26 | 71.73 / 74.11 / 65.74 |
| paced-1s | 1.00× [1.00–1.00] | 1.00× [1.00–1.00] | 85590.17 / 165932.63 / 103931.13 | 815.96 / 826.56 / 768.89 | 1083.22 / 1052.87 / 1059.77 |
| paced-3s | 1.00× [1.00–1.00] | 1.00× [1.00–1.00] | 88786.17 / 232605.60 / 124629.33 | 2875.84 / 2379.86 / 2171.32 | 3089.06 / 3080.32 / 3060.45 |
| paced-5s | 1.00× [1.00–1.00] | 1.00× [1.00–1.00] | 144403.43 / 329630.03 / 188052.17 | 4717.12 / 3905.10 / 3556.52 | 5102.91 / 5057.90 / 5057.72 |

At 20 ms per chunk, first audio for 1 s and 5 s of paced PCM took 1014.95 → 31.79 ms and 5012.91 → 29.92 ms respectively. The paired 5 s first-audio ratio was 167.76× [160.79–176.12]. The 200 ms setting measured 5012.91 → 209.09 ms for that response. The first chunk waits for the corresponding bytes. The improvement grows with the amount of remaining audio. On the 5 s case the full exchange still took 5012.99 → 5008.54 ms at 20 ms per chunk. Process CPU measured 144.40 → 329.63 ms and allocation 4717.12 → 3905.10 KiB/op as more frames crossed the socket. Immediate 3 s responses took 2.04 → 1.86 → 1.45 ms to complete in A, B and C. The 640-byte tail took 0.87 → 0.87 → 0.90 ms and requires EOF in every mode.

Separate whole-process JFR runs of the 48000-byte default exchange on both revisions (2 × 1 s warmup, 3 × 1 s measurement in the recording JVM) put byte arrays first by sampled allocation weight. Collections measured 20 → 21 with 37.8 → 39.8 ms of total pauses. Few CPU samples landed on any one method. These recordings include startup and the HTTP peer.

In a separate WebSocket test with just the speech stage and the voice example’s 1 MiB message budget, an 18 s synthetic response (864000 PCM bytes) could not fit in one Base64-encoded message. Whole-response delivery closed with `1013`. With `pcmChunkMillis: "20"` the client checked all 900 audio frames and their sample positions, received the turn boundary and drained with `1000`. Both runs released their listener resources. This test uses a raw peer. Studio separately limits queued playback to 15 s.

```sh
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/speech-pcm.json --collect speech-pcm
python3 scripts/paired_transport.py reports/performance-audit/synthesis-frames-2027-01-01/paired.json
```

## Contiguous PCM playback

The earlier player stopped and cleared queued audio on the 33rd message of a burst. It failed 6 of the new Node checks. The revised player groups only unscheduled PCM with a continuous position on one track. The [Studio guide](studio.md) describes the bounds and flush points.

The check used Google Chrome 159.0.8154.113 on macOS arm64 with an isolated browser profile. A synthetic socket and clock fed the actual page three seconds of stereo PCM16 at 24 kHz, once with playback running and once with a held resume. Native `OfflineAudioContext` buffers were checked channel by channel, including all sample values, schedule offsets and retirement on interrupt. The running control checked that the first frame scheduled on arrival. The suspended control checked that nothing scheduled before permission. These are deterministic scheduling checks. They do not measure device latency, network delivery or audible continuity.

| Frame ms | Messages | Sources running | Sources after resume | Samples/channel |
| ---: | ---: | ---: | ---: | ---: |
| 10 | 300 | 19 | 3 | 72000 |
| 20 | 150 | 19 | 3 | 72000 |
| 200 | 15 | 15 | 3 | 72000 |

```sh
node --test scripts/test_console.cjs
python3 scripts/verify_playback.py /path/to/chromium
```

## Studio media encoding

Studio uses `Uint8Array.toBase64()` when available and retains its bounded `btoa` path on older runtimes. The microphone, image and token call sites share this encoder. The [browser measurements](../reports/performance-audit/studio-media-2027-01-01/browser.json) use only synthetic bytes. They compare `cbc19a9` (A) with B on Apple M2 Pro, macOS 26.3 arm64 and Google Chrome 159.0.8154.113. HTML and CSS were identical.

Each of 12 fresh browser processes ran all five cases in order. Each case used three warmup batches and seven timed batches. `encode` exposes the private encoder in each temporary page copy. `file` includes the file change handler, an immediately resolved buffer, serialization, size checks, DOM updates, image submission and a turn boundary on a local socket double. After timing each batch the fixture compares every encoded byte against an independent reference and checks both frames and their shared IDs. The table shows microseconds per operation, mean and range of six processes per revision, then the mean and range of three block ratios (ABBA, BAAB, ABBA). File I/O, real sockets, microphone acquisition and inference are excluded. Browser allocation was not measured.

| Operation and bytes | Operations/batch | A µs | B µs | A/B |
| --- | ---: | ---: | ---: | ---: |
| `encode-640` | 4096 | 11.636 [11.537–11.726] | 0.167 [0.164–0.174] | 69.755 [68.969–70.274] |
| `encode-480000` | 32 | 8475.893 [8426.339–8562.054] | 52.827 [51.786–53.571] | 160.459 [158.138–162.308] |
| `encode-600000` | 32 | 10577.455 [10459.821–10660.714] | 67.336 [65.179–75.446] | 157.315 [148.233–162.153] |
| `file-65536` | 20 | 1988.571 [1925.000–2012.857] | 746.429 [730.000–781.429] | 2.666 [2.559–2.749] |
| `file-600000` | 6 | 12969.048 [12769.048–13057.143] | 1871.032 [1819.048–1938.095] | 6.935 [6.688–7.073] |

At 600000 bytes the encoder measured 157.31×. The broader image action measured 6.94× and still pays for JSON, byte counts and page updates.

```sh
git worktree add --detach reports/local/studio-media-base cbc19a992a70f638b710bf2fb89d8965a93b2359
node --test scripts/test_console.cjs
python3 scripts/paired_media.py reports/local/studio-media.json --base reports/local/studio-media-base --browser /path/to/chromium
python3 scripts/paired_media.py reports/performance-audit/studio-media-2027-01-01/browser.json
```

## Bounded microphone capture

With the main thread stalled at 44100 Hz, 8000 synthetic 128-sample callbacks queued 1024000 samples on `c07d2e6` (A). The worklet now stops at 661500, transfers its own copy and leaves the Web Audio input attached. Studio keeps a bounded PCM16 buffer, small input scratch and the unconsumed tail across block boundaries. The interface clock updates once per elapsed second. Every block still participates in barge-in detection.

The Node fixture checks eight input rates from 8000 through 192000 Hz against whole-buffer averaging, plus late blocks, cancellation and the replacement timer. Two connection-order checks failed with the old setup. The microphone now connects only after successful resume. A late resolution after timeout leaves its source disconnected. A separate Chromium `OfflineAudioContext` check queues an entire render before receiving port messages. It verifies all 661500 and 720000 contiguous samples produced from 17 seconds of synthetic audio at 44100 and 48000 Hz. The fixture adds an ordered completion marker when the worklet requests retirement.

[Twelve isolated browser processes](../reports/performance-audit/studio-capture-2027-01-01/browser.json) on Apple M2 Pro, macOS 26.3 arm64 and Google Chrome 159.0.8154.113 ran ABBA, BAAB, ABBA. Each case used six warmups and fifteen timed runs. `short` is two seconds at 48000 Hz. The other rows use fourteen seconds at 44100, 48000 and 96000 Hz. Total covers the real page receiving synthetic 128-sample events without pacing, stopping manually and submitting audio and its turn boundary to a socket double. Stop is the final button action within that interval. After each run the driver verifies every PCM byte, both frames and resource cleanup. No device, network latency or inference is involved.

Times in milliseconds show the mean and range of six process means per revision. Ratios show the mean and range of three paired blocks. A separate untimed pass counts backing bytes and arrays allocated explicitly by the main-thread handler, including slices and PCM buffer growth. It excludes supplied input blocks, shared views, worklet copies, DOM nodes, strings and browser internals.

| Rate | Total A ms | Total B ms | A/B | Stop A ms | Stop B ms | A/B | Bytes | Arrays |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `short` | 1.96 [1.90–2.01] | 1.11 [1.03–1.15] | 1.77 [1.73–1.80] | 0.89 [0.85–0.94] | 0.65 [0.59–0.69] | 1.37 [1.29–1.42] | 832000 → 139276 | 752 → 5 |
| `44k` | 10.66 [10.55–10.85] | 5.34 [5.19–5.45] | 1.99 [1.98–2.01] | 3.86 [3.83–3.91] | 1.40 [1.29–1.47] | 2.77 [2.72–2.82] | 5387200 → 1012492 | 4826 → 8 |
| `48k` | 11.00 [10.58–11.48] | 5.14 [5.02–5.32] | 2.14 [2.13–2.15] | 3.72 [3.56–4.05] | 1.44 [1.32–1.58] | 2.58 [2.52–2.60] | 5824000 → 1012492 | 5252 → 8 |
| `96k` | 19.92 [19.58–20.39] | 7.57 [7.42–7.76] | 2.63 [2.59–2.69] | 4.91 [4.87–4.98] | 1.36 [1.25–1.51] | 3.62 [3.41–3.84] | 11200000 → 1012504 | 10502 → 8 |

```sh
git worktree add --detach reports/local/studio-capture-base c07d2e651d0adb45b88e1b13c26491e1bcd6c97a
node --test scripts/test_console.cjs
python3 scripts/verify_capture.py /path/to/chromium
python3 scripts/paired_media.py reports/local/studio-capture.json --profile capture --base reports/local/studio-capture-base --browser /path/to/chromium
python3 scripts/paired_media.py reports/performance-audit/studio-capture-2027-01-01/browser.json
```

## Runtime status snapshots

On `b38054c` (A) each poll cloned every stage node and looked up the management beans. B keeps a private template with the allowlisted pipeline encoded once by Jackson, and looks up JVM handles on first observation. Each poll still builds a fresh root and reads live resource, counter, thread and memory values. Options are excluded before encoding. The four-reader test interleaves snapshots from two differently configured instances and checks distinct counters on every call.

[Process summaries and artifact hashes](../reports/performance-audit/runtime-snapshot-2027-01-01/paired.json) cover two builds and a shared `RuntimeView` fixture. The number in each case counts pipeline stages. `render` varies the counters, checks the current value on every call and parses a full response every 1024 calls. `http` opens a new loopback connection for each GET, verifies status, headers and body length, parses the payload and checks every stage. The client and server share one JVM. Neither case measures browser paint or frame delivery.

On Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1 with a fixed 512 MiB heap, each case uses 12 fresh JVMs (ABBA, BAAB, ABBA). Each renderer runs 4096 warmups and 8192 measured calls. Each HTTP client runs 256 warmups and 512 measured GETs. Times and CPU are µs per operation. A and B give the mean and range of six process means. A/B shows the mean and range of three block ratios. Arrows compare averages of per-process statistics. Allocation covers all threads. First is the first warmup in ms after construction.

| Case | A µs | B µs | A/B | P50 µs | P99 µs | CPU µs | KiB/op | First ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `render-1` | 7.22 [7.04–7.54] | 3.76 [3.65–3.84] | 1.92 [1.87–1.97] | 6.86 → 3.17 | 13.01 → 8.42 | 27.40 → 14.16 | 10.95 → 4.61 | 13.65 → 8.10 |
| `render-8` | 8.37 [8.16–8.58] | 3.90 [3.85–4.00] | 2.15 [2.13–2.16] | 8.05 → 3.26 | 14.10 → 8.68 | 32.03 → 13.29 | 13.25 → 4.89 | 13.62 → 8.18 |
| `render-64` | 17.61 [17.04–18.17] | 5.19 [4.91–5.99] | 3.40 [3.16–3.54] | 17.15 → 4.02 | 29.67 → 14.69 | 46.82 → 17.82 | 32.02 → 7.25 | 14.80 → 8.77 |
| `http-1` | 404.94 [370.45–475.96] | 364.65 [323.24–418.76] | 1.12 [0.99–1.24] | 377.18 → 340.66 | 927.58 → 858.69 | 1222.72 → 1094.32 | 85.96 → 79.50 | 43.08 → 38.81 |
| `http-64` | 399.62 [392.16–405.25] | 353.07 [346.83–360.81] | 1.13 [1.13–1.14] | 392.76 → 343.36 | 618.34 → 579.05 | 1172.58 → 1124.06 | 153.74 → 129.08 | 42.09 → 37.36 |

```sh
git worktree add --detach reports/local/view-base b38054cb957daf40adeb6f3afba00043c15a2493
(cd reports/local/view-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/view.json --base reports/local/view-base --collect runtime-view
python3 scripts/paired_transport.py reports/performance-audit/runtime-snapshot-2027-01-01/paired.json
```

## WebSocket timeout counters

The [48 process summaries and artifact fingerprints](../reports/performance-audit/timeout-counts-2027-01-01/paired.json) compare `1c94885` (A) with the extracted listener counters (B). Both run with `drainTimeoutSeconds: 10`. Each `SessionRoundTrip` operation opens one TCP connection, upgrades to WebSocket, verifies a ping and pong, text echo, `end`, close code `1000`, resource counters returning to zero and exactly one close per processor. The fixture waits 25 µs between resource polls. The numbered cases count pass-through stages. In `delay`, one factory sleeps for 5 ms. The first table covers complete calls, the second stops at the first verified pong. Both clocks include connection setup.

The clocks cover normal sessions. Separate real socket tests race the four one-second deadlines and check the resulting close reason against the public metrics. Startup and drain can overlap during a slow factory. A heartbeat renews only idle. Provider stalls still contribute to the aggregate failure count and leave the four transport timeout counters alone. The endpoint emits a fixed set of four series with no connection identifiers or failure details.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap, one outstanding session. Each case uses 12 fresh JVMs (ABBA, BAAB, ABBA) with 64 warmups and 192 measured sessions each. Times and CPU are µs per exchange. A and B show the average and range of six process means. A/B shows the mean and range of three block ratios. Arrows compare averages of per-process statistics including percentiles, all-thread allocation and process CPU for both peers. The cold column gives the first warmup in ms, after server startup.

| Case | Full A µs | Full B µs | A/B | P50 µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 807.26 [786.28–825.37] | 815.02 [807.61–819.40] | 0.99 [0.99–0.99] | 780.90 → 775.53 | 1504.94 → 1449.47 | 1987.71 → 2045.01 | 43.36 → 43.37 | 47.82 → 47.46 |
| `four` | 814.83 [807.22–822.25] | 808.25 [789.92–839.29] | 1.01 [0.99–1.03] | 783.69 → 779.90 | 1662.01 → 1420.60 | 2039.78 → 2001.16 | 43.89 → 43.88 | 47.52 → 47.33 |
| `sixteen` | 813.93 [802.14–832.62] | 820.31 [814.73–830.91] | 0.99 [0.98–1.01] | 785.17 → 789.36 | 1830.47 → 1516.06 | 2051.35 → 2122.08 | 46.04 → 46.04 | 47.43 → 47.27 |
| `delay` | 8931.11 [8815.76–9074.69] | 8937.73 [8681.06–9101.33] | 1.00 [0.99–1.01] | 8738.97 → 8687.10 | 11593.01 → 12308.87 | 4887.87 → 4776.46 | 43.41 → 43.37 | 52.66 → 52.16 |

| Case | Pong A µs | Pong B µs | A/B | P99 µs |
| --- | ---: | ---: | ---: | ---: |
| `one` | 542.16 [526.40–557.68] | 550.58 [545.09–558.03] | 0.98 [0.98–0.99] | 1055.47 → 1045.99 |
| `four` | 548.92 [542.99–557.22] | 544.75 [525.85–567.31] | 1.01 [0.98–1.04] | 1032.17 → 999.02 |
| `sixteen` | 545.89 [537.31–553.91] | 555.48 [549.81–562.98] | 0.98 [0.97–1.00] | 978.37 → 1096.75 |
| `delay` | 1338.19 [1279.51–1446.59] | 1332.21 [1209.92–1411.90] | 1.01 [0.97–1.04] | 3376.28 → 3855.39 |

Full calls measured 0.99× for one stage, 0.99× for sixteen, and 1.00× with the factory delay. At sixteen stages the mean of per-process P99 values changed from 1830.47 → 1516.06 µs. This comparison includes both peers. It does not time requests on a live network.

```sh
git worktree add --detach reports/local/timeout-counts-base 1c948859b9499d581103a15c38556cdceb7dbe1c
(cd reports/local/timeout-counts-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/timeout-counts.json --base reports/local/timeout-counts-base --collect timeout-counts
python3 scripts/paired_transport.py reports/performance-audit/timeout-counts-2027-01-01/paired.json
```

## WebSocket capacity ownership

The [48 process summaries and artifact fingerprints](../reports/performance-audit/capacity-2027-01-01/paired.json) compare `f02c9b2` (A) with the extracted connection and session reservations (B). Both run with `drainTimeoutSeconds: 10`. Each `SessionRoundTrip` operation opens one TCP connection, upgrades to WebSocket, verifies a ping and pong, text echo, `end`, close code `1000`, resource counters returning to zero and exactly one close per processor. The fixture waits 25 µs between resource polls. The numbered cases count pass-through stages. In `delay`, one factory sleeps for 5 ms. The first table covers complete calls, the second stops at the first verified pong. Both clocks include connection setup.

These timings cover normal sessions. Separate tests close sockets before and after worker cleanup, race both events for 512 rounds, reject late worker starts and keep outstanding write credits separate across sessions. The reservation monitor never enters a processor, timer or transport callback.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap, one outstanding session. Each case uses 12 fresh JVMs (ABBA, BAAB, ABBA) with 64 warmups and 192 measured sessions each. Times and CPU are µs per exchange. A and B show the average and range of six process means. A/B shows the mean and range of three block ratios. Arrows compare averages of per-process statistics including percentiles, all-thread allocation and process CPU for both peers. The cold column gives the first warmup in ms, after server startup.

| Case | Full A µs | Full B µs | A/B | P50 µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 784.01 [774.92–799.16] | 802.51 [782.56–833.13] | 0.98 [0.96–0.99] | 768.31 → 770.81 | 1423.49 → 1524.17 | 1985.61 → 2028.42 | 43.38 → 43.34 | 47.31 → 46.73 |
| `four` | 797.21 [779.95–814.76] | 801.17 [786.65–818.96] | 1.00 [0.97–1.02] | 773.65 → 781.34 | 1487.83 → 1653.56 | 2038.43 → 2015.12 | 43.89 → 43.83 | 47.61 → 46.84 |
| `sixteen` | 794.55 [763.11–817.40] | 806.54 [774.75–826.77] | 0.99 [0.96–1.00] | 781.38 → 772.19 | 1542.85 → 1911.81 | 2088.52 → 2131.58 | 46.06 → 45.99 | 46.98 → 46.60 |
| `delay` | 9125.64 [8955.18–9300.85] | 9053.34 [8943.80–9128.14] | 1.01 [1.00–1.01] | 8788.83 → 8763.68 | 12280.81 → 12032.60 | 5019.45 → 5015.33 | 43.40 → 43.35 | 52.06 → 51.87 |

| Case | Pong A µs | Pong B µs | A/B | P99 µs |
| --- | ---: | ---: | ---: | ---: |
| `one` | 518.34 [507.64–532.50] | 536.60 [521.99–558.48] | 0.97 [0.95–0.98] | 934.17 → 1106.50 |
| `four` | 534.34 [520.77–551.78] | 538.66 [525.45–550.54] | 0.99 [0.97–1.01] | 1026.02 → 1289.15 |
| `sixteen` | 530.28 [506.44–548.01] | 537.17 [513.14–551.51] | 0.99 [0.95–1.01] | 1101.99 → 1104.62 |
| `delay` | 1396.26 [1303.00–1478.23] | 1387.64 [1326.42–1453.08] | 1.01 [0.99–1.02] | 4118.56 → 4300.07 |

Full calls measured 0.98× for one stage, 0.99× for sixteen, and 1.01× with the factory delay. At sixteen stages the mean of per-process P99 values changed from 1542.85 → 1911.81 µs. This comparison includes both peers. It does not time requests on a live network.

```sh
git worktree add --detach reports/local/capacity-base f02c9b24ee47f17c71ad356ddc2e97cb05cc0cf1
(cd reports/local/capacity-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/capacity.json --base reports/local/capacity-base --collect capacity
python3 scripts/paired_transport.py reports/performance-audit/capacity-2027-01-01/paired.json
```

The short sixteen-stage P99 increased in the first comparison. A [full repeat](../reports/performance-audit/capacity-repeat-2027-01-01/paired.json) kept every setting, followed by an [extended sixteen-stage run](../reports/performance-audit/capacity-tail-2027-01-01/paired.json) with 512 warmups and 4096 measured connections per JVM. The same artifacts and compiled client cover both checks. The extended workload uses the same 10 s drain clock. Only the warmup and sample counts change for the matched case. P99 values are means of per-process P99s. P99 ratios use three paired blocks.

| Check | A µs | B µs | A/B | P99 µs | P99 A/B | Pong P99 µs | CPU µs | KiB/op |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one-repeat` | 792.73 [777.70–801.48] | 796.91 [789.16–811.84] | 0.99 [0.98–1.01] | 1526.80 → 1563.62 | 0.98 [0.92–1.08] | 1026.84 → 1151.42 | 2027.09 → 2011.85 | 43.38 → 43.35 |
| `four-repeat` | 827.91 [779.14–995.29] | 796.41 [776.18–835.84] | 1.04 [0.98–1.15] | 1655.82 → 1582.55 | 1.05 [0.88–1.32] | 1059.67 → 1112.51 | 2085.73 → 2046.08 | 43.90 → 43.89 |
| `sixteen-repeat` | 781.63 [773.88–795.37] | 800.70 [781.08–819.42] | 0.98 [0.97–0.99] | 1419.58 → 1922.38 | 0.76 [0.60–0.97] | 947.31 → 1468.14 | 2038.09 → 2096.47 | 46.05 → 46.01 |
| `delay-repeat` | 9030.89 [8846.29–9240.07] | 8995.83 [8702.36–9341.30] | 1.00 [0.99–1.02] | 12101.74 → 12472.44 | 0.97 [0.95–1.00] | 3679.43 → 3958.27 | 4903.28 → 4929.79 | 43.38 → 43.35 |
| `sixteen-extended` | 326.77 [321.74–344.42] | 331.17 [313.16–373.97] | 0.99 [0.91–1.06] | 570.77 → 640.92 | 0.93 [0.68–1.15] | 379.12 → 430.94 | 991.47 → 949.06 | 45.57 → 45.51 |

The short repeat also has a higher sixteen-stage P99 at pong, before text or end is sent. With 192 observations P99 is the second slowest exchange. The extended P99 ratios span both sides of one and the mean tail cost is still higher. Allow for that cost when choosing a session budget. These results do not establish a speedup or isolate lock time. Separate JFR runs sampled fewer than ten CPU leaves per side. Byte arrays led the allocation weights and two collections per side accounted for 3.78 and 3.32 ms of pauses. Those profiles include startup and the client.

```sh
python3 scripts/paired_transport.py reports/local/capacity-repeat.json --base reports/local/capacity-base --collect capacity
python3 scripts/paired_transport.py reports/local/capacity-tail.json --base reports/local/capacity-base --collect idle-tail
python3 scripts/paired_transport.py reports/performance-audit/capacity-repeat-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/performance-audit/capacity-tail-2027-01-01/paired.json
```

Two additional runs repeated the extended workload with the same sources, client classes and server artifacts. Across all three runs (36 JVMs, 147456 measured connections) the mean time was 333.38 → 334.77 µs. Nine paired blocks gave 1.00 [0.91–1.06] for total time and 0.97 [0.68–1.22] for P99. The average of 18 process P99s per side was 569.22 → 597.37 µs. The range describes block variation. Use the extended command above with a fresh output path for each repeat.

| Run | A µs | B µs | A/B | P99 µs | P99 A/B | Pong P99 µs | CPU µs | KiB/op |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| [1](../reports/performance-audit/capacity-tail-2027-01-01/paired.json) | 326.77 [321.74–344.42] | 331.17 [313.16–373.97] | 0.99 [0.91–1.06] | 570.77 → 640.92 | 0.93 [0.68–1.15] | 379.12 → 430.94 | 991.47 → 949.06 | 45.57 → 45.51 |
| [2](../reports/performance-audit/capacity-steady2-2027-01-01/paired.json) | 331.87 [314.05–346.48] | 330.11 [323.32–337.21] | 1.01 [0.98–1.03] | 544.95 → 571.21 | 0.95 [0.93–0.97] | 372.72 → 386.15 | 943.95 → 921.99 | 45.63 → 45.57 |
| [3](../reports/performance-audit/capacity-steady3-2027-01-01/paired.json) | 341.50 [327.67–370.75] | 343.04 [323.34–363.44] | 1.00 [0.94–1.06] | 591.92 → 579.99 | 1.02 [0.88–1.22] | 394.62 → 387.10 | 857.72 → 858.24 | 45.64 → 45.59 |


## Pending WebSocket writes

A nonreading loopback peer with a small receive buffer sent one request and then unsolicited pongs every 80 ms. On `e123fe7`, the only WebSocket slot, its worker and 8,388,633 pending bytes remained occupied at six seconds. The message fit the frame and output limits. There was no `end` and inbound activity kept the socket alive. With `writeTimeoutSeconds: 1`, the test requires zero connections, sessions, workers and bytes plus a successful new echo. Closing can take an additional two seconds and the peer may miss the `1011` frame. The timeout counter reports `write` once. Separate tests control the event-loop clock, fail or finish concurrent writes, and leave the setting disabled.

The throughput comparison uses one server artifact for all three modes. A leaves the new clock disabled. B attaches Netty `WriteTimeoutHandler(10)` before normal exchanges. C enables `writeTimeoutSeconds: 10` on the server. C arms a timer only if the write is still incomplete after the synchronous flush. All modes keep the original flush schedule. The experiment compares healthy traffic. A timer observes local write completion on the event loop. It cannot guarantee the client consumed the message.

`BurstRoundTrip` sends a unique masked request over loopback TCP. It checks the exact bytes of 1, 4, 16 or 64 ordered text replies, or an echo followed by 16 frames of 640 PCM bytes each. It checks `end`, `1000` and resource release.

The [process summaries and hashes](../reports/performance-audit/write-deadline-2027-01-01/paired.json) cover Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1 and a fixed 512 MiB heap. Each case runs 18 fresh JVMs in the order ABC CBA, BCA ACB, CAB BAC. Each process warms up for 768 exchanges, then measures 2,048. Triples give A / B / C averages over six processes, including the mean of per-process P99 values. Ratios show the mean and range of three block comparisons. First and complete latency run from the request to the validated echo and last reply respectively. CPU and allocation include the client and server. Cold measures the first exchange after upgrade.

| Case | First µs | Complete µs | A/B complete | A/C complete |
| --- | ---: | ---: | ---: | ---: |
| one | 56.79 / 61.16 / 56.90 | 56.79 / 61.16 / 56.90 | 0.93× [0.89–0.97] | 1.00× [0.97–1.03] |
| four | 61.08 / 56.45 / 57.36 | 67.76 / 67.80 / 65.35 | 1.00× [0.90–1.05] | 1.04× [0.94–1.10] |
| sixteen | 56.64 / 55.71 / 55.00 | 98.59 / 99.60 / 97.18 | 0.99× [0.98–1.00] | 1.01× [0.99–1.04] |
| sixty-four | 50.85 / 50.48 / 51.53 | 198.32 / 209.99 / 204.49 | 0.94× [0.94–0.95] | 0.97× [0.93–1.00] |
| audio | 64.81 / 67.77 / 64.42 | 112.47 / 123.70 / 109.78 | 0.92× [0.79–1.00] | 1.02× [1.01–1.04] |

| Case | First P99 µs | Complete P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| one | 127.32 / 140.88 / 122.61 | 127.32 / 140.88 / 122.61 | 204.89 / 225.51 / 209.19 | 0.55 / 0.70 / 0.55 | 2.19 / 2.52 / 2.16 |
| four | 130.29 / 112.84 / 111.63 | 148.84 / 135.45 / 128.55 | 274.23 / 281.43 / 271.61 | 1.18 / 1.77 / 1.18 | 2.62 / 2.51 / 2.53 |
| sixteen | 128.79 / 124.02 / 120.08 | 203.03 / 197.15 / 194.54 | 425.50 / 429.02 / 418.99 | 3.69 / 6.07 / 3.69 | 3.36 / 3.48 / 3.30 |
| sixty-four | 100.06 / 100.19 / 108.54 | 359.71 / 370.47 / 372.01 | 492.27 / 456.28 / 523.51 | 14.04 / 23.53 / 14.04 | 6.40 / 6.86 / 6.35 |
| audio | 134.28 / 156.21 / 128.44 | 224.22 / 260.17 / 207.36 | 509.41 / 547.57 / 498.55 | 35.48 / 38.02 / 35.49 | 5.21 / 5.18 / 5.06 |

Compared with disabled timers, C measured 1.00× for one text reply, 1.01× for sixteen, 0.97× for sixty-four and 1.02× with PCM. For sixty-four frames A / B / C allocated 14.04 / 23.53 / 14.04 KiB per exchange, used 492.27 / 456.28 / 523.51 µs of process CPU and had mean process P99 of 359.71 / 370.47 / 372.01 µs. Production uses C only on opt-in. No client acknowledgement is inferred from a completed write.

The 64-frame mean rose from 198.32 to 204.49 µs with C, about 3% versus A. First-response P99 rose from 100.06 to 108.54 µs. In separate sixteen-frame JFR runs, byte arrays led allocation weights for all modes. Scheduled tasks ranked second in B. Total GC pauses were 1.09 / 4.09 / 1.14 ms including startup. The CPU samples are too sparse for method-level attribution.

```sh
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
./mvnw -B -ntp -pl ominicat-server -am -Dtest=WriteDeadlineTest,WriteClockTest -Dsurefire.failIfNoSpecifiedTests=false test
python3 scripts/paired_transport.py reports/local/write-deadline.json --collect writes
python3 scripts/paired_transport.py reports/performance-audit/write-deadline-2027-01-01/paired.json
```

## Integer settings and YAML loading

At `8adad79` (A), `resetTimeoutSeconds: 0.8` and `resetTimeoutSeconds: -0.1` both disabled the deadline by truncating it to zero. Blank or null values could restore defaults. A duplicate key could replace a limit. B rejects all three during YAML loading. Omission and valid explicit zero keep their meanings. A single lazy immutable `ObjectReader` creates a fresh document on each read. Plugins retain their own option checks.

The [24 JVM summaries and hashes](../reports/performance-audit/yaml-settings-2027-01-01/paired.json) cover `RuntimeConfig.load` of `config/demo.yaml` and `config/voice.yaml` from the local filesystem, including validation and checks of parsed settings. The CLI reads once on startup. The last two columns in milliseconds capture that first read including parser setup, after probe startup. Repeated loads apply to embedding or tooling. No listener, factory or provider ran.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, 512 MiB fixed heap, one caller. Per file, ABBA, BAAB and ABBA use 12 fresh JVMs, 128 warmups and 512 timed reads each. Brackets show the range of six processes for times and three blocks for the mean of A/B ratios. Arrows compare means of process P99s, CPU time and all-thread allocation. Separate voice JFR runs including startup observed 2 / 2 collections with 3.32 / 2.78 ms total pause for A / B.

| File | A µs | B µs | Time A/B | P99 µs | CPU µs | KiB/read | First A ms | First B ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `demo` | 242.06 [238.24–247.10] | 68.41 [67.83–68.95] | 3.54 [3.48–3.58] | 590.97 → 185.05 | 1054.27 → 318.70 | 74.63 → 28.89 | 102.40 [100.22–104.05] | 102.47 [101.84–103.49] |
| `voice` | 271.33 [265.12–275.65] | 161.76 [103.53–181.08] | 1.69 [1.52–1.91] | 622.58 → 274.66 | 1244.33 → 680.80 | 123.96 → 82.52 | 102.64 [101.38–104.61] | 105.14 [103.86–107.02] |

The first read of the voice file took 2.50 ms longer on average, with overlapping process ranges. Repeat reads measured 3.54× for demo and 1.69× for voice. Voice allocation fell from 123.96 to 82.52 KiB/read. Parser setup is shared across reads, while documents, defaults and overrides are independent. Tests also alternate two files across four threads. The eight and two CPU samples from the separate profiles cannot support a CPU breakdown.

```sh
git worktree add --detach reports/local/yaml-base 8adad7967dd5fc45a07c47933c0989133c8b5144
(cd reports/local/yaml-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/yaml.json --base reports/local/yaml-base --collect yaml
python3 scripts/paired_transport.py reports/performance-audit/yaml-settings-2027-01-01/paired.json
```

## Processor type validation

`PluginTypeProbe` constructs one real `RuntimeConfig.Stage` with four, 22 or 64 ASCII characters, or constructs 64 distinct stages, 64 descriptions with no capabilities or a registry of 64 legacy factories using a class loader with no providers. The two deployments use the same method handle for stage creation. Registration includes discovery against the empty loader. Setup verifies names, type count and artifact origins. The measured operations return the new object or batch to JMH. No processor is instantiated and no frames flow.

Baseline `61c7d66` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/plugin-types-2027-01-01/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `short` | 129.65 [123.01–134.29] | 6.33 [6.27–6.35] | 20.49× [20.21–20.85] | 1528.00 → 24.00 |
| `ordinary` | 203.26 [195.15–208.28] | 13.38 [13.20–13.53] | 15.19× [15.16–15.27] | 1528.00 → 24.00 |
| `limit` | 367.56 [355.20–374.99] | 17.87 [17.82–17.95] | 20.56× [20.20–20.93] | 1528.00 → 24.00 |
| `stages` | 13345.15 [12943.54–13845.77] | 1364.03 [1344.53–1398.12] | 9.78× [9.63–9.88] | 98064.16 → 1808.02 |
| `descriptions` | 9751.91 [8352.35–15591.45] | 1317.00 [1288.23–1334.73] | 7.41× [6.46–9.24] | 14608.11 → 1808.02 |
| `registration` | 15167.36 [14579.51–15333.07] | 2885.57 [2825.12–2924.33] | 5.26× [5.15–5.37] | 100952.18 → 4664.03 |

The same processor name previously had three validators. Stage and registry construction compiled regular expressions on each call and description construction used a precompiled pattern. All three now use `ProcessorFactory.isValidType`. The syntax remains `[a-z][a-z0-9._-]{0,63}`. One ordinary stage measured 15.19× [15.16–15.27]. The three batches measured 9.78× [9.63–9.88] for stages (98064 → 1808 B/op), 7.41× [6.46–9.24] for descriptions and 5.26× [5.15–5.37] for registration. Separate profiles of 64 stages put regular expression matching at the top of the baseline CPU stacks. Boolean, integer and regex helper arrays led allocation weights. The candidate sampled the shared character check and mainly allocated stages and their result array. The two one-second warmups and three one-second measurements plus startup recorded 115 → 21 collections and 76.42 → 20.72 ms of pauses. These fixed-duration profiles complete different numbers of batches. Use JMH for per-batch cost.

```sh
git worktree add --detach reports/local/plugin-types-base 61c7d662aa8e9990c152e2004b6f054d753e3c3f
(cd reports/local/plugin-types-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/plugin-types.json --base reports/local/plugin-types-base --collect plugin-types
python3 scripts/paired_workload.py reports/performance-audit/plugin-types-2027-01-01/paired.json
```

## WebSocket endpoint lifetime

The [48 process summaries and artifact fingerprints](../reports/performance-audit/endpoint-2027-01-01/paired.json) compare `67a8c9d` (A) with the extracted WebSocket endpoint (B). Both run with `drainTimeoutSeconds: 10`. Each `SessionRoundTrip` operation opens one TCP connection, upgrades to WebSocket, verifies a ping and pong, text echo, `end`, close code `1000`, resource counters returning to zero and exactly one close per processor. The fixture waits 25 µs between resource polls. The numbered cases count pass-through stages. In `delay`, one factory sleeps for 5 ms. The first table covers complete calls, the second stops at the first verified pong. Both clocks include connection setup.

The retention test keeps the retired Netty session handler reachable after a verified echo, end, orderly close and listener shutdown. The former inner class retained its listener. The same weak-reference check then passed with a distinct WebSocket endpoint. This artificial reference isolates the ownership edge. It does not establish that Netty normally retains closed sessions.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap, one outstanding session. Each case uses 12 fresh JVMs (ABBA, BAAB, ABBA) with 64 warmups and 192 measured sessions each. Times and CPU are µs per exchange. A and B show the average and range of six process means. A/B shows the mean and range of three block ratios. Arrows compare averages of per-process statistics including percentiles, all-thread allocation and process CPU for both peers. The cold column gives the first warmup in ms, after server startup.

| Case | Full A µs | Full B µs | A/B | P50 µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 758.34 [714.97–809.61] | 793.00 [771.81–832.15] | 0.96 [0.94–0.96] | 734.38 → 773.43 | 1485.08 → 1516.10 | 1957.22 → 1993.94 | 43.33 → 43.34 | 47.72 → 49.04 |
| `four` | 796.22 [747.27–817.62] | 780.42 [709.28–820.08] | 1.02 [0.99–1.07] | 769.93 → 761.37 | 1550.70 → 1607.27 | 2018.43 → 1987.61 | 43.86 → 43.86 | 46.99 → 47.59 |
| `sixteen` | 789.81 [772.05–800.83] | 789.52 [745.82–824.35] | 1.00 [0.96–1.02] | 774.65 → 755.83 | 1464.11 → 1914.68 | 2088.63 → 2104.20 | 45.98 → 46.00 | 47.41 → 47.55 |
| `delay` | 9034.42 [8833.73–9167.66] | 9120.60 [8892.11–9299.92] | 0.99 [0.97–1.01] | 8773.78 → 8762.82 | 11952.36 → 12006.93 | 4867.52 → 5109.64 | 43.34 → 43.36 | 53.14 → 53.96 |

| Case | Pong A µs | Pong B µs | A/B | P99 µs |
| --- | ---: | ---: | ---: | ---: |
| `one` | 493.78 [457.48–541.39] | 522.81 [508.38–544.40] | 0.94 [0.93–0.96] | 985.88 → 972.40 |
| `four` | 528.22 [482.46–547.37] | 516.71 [452.26–549.00] | 1.02 [0.98–1.09] | 1224.10 → 1190.27 |
| `sixteen` | 525.14 [507.96–539.77] | 520.44 [484.17–555.70] | 1.01 [0.95–1.05] | 994.79 → 1328.66 |
| `delay` | 1370.74 [1296.98–1470.49] | 1384.89 [1254.91–1463.96] | 0.99 [0.95–1.04] | 4572.46 → 3934.55 |

Full calls measured 0.96× for one stage, 1.00× for sixteen, and 0.99× with the factory delay. At sixteen stages the mean of per-process P99 values changed from 1464.11 → 1914.68 µs. This comparison includes both peers. It does not time requests on a live network.

The [extended sixteen-stage run](../reports/performance-audit/endpoint-tail-2027-01-01/paired.json) used the same binaries, client and settings in 12 more JVMs, with 512 warmups and 4096 measured sessions per JVM. Mean time was 325.20 → 327.17 µs with block ratios 0.99 [0.99–1.00]. Average process P99 was 572.01 → 591.70 µs with ratios 0.97 [0.97–0.97]. CPU measured 944.79 → 932.67 µs, allocation 45.49 → 45.48 KiB per session. Separate short sixteen-stage JFR runs including startup recorded 2 → 3 collections and 3.59 → 19.29 ms of total pauses.

```sh
git worktree add --detach reports/local/endpoint-base 67a8c9d5bfe2442699620dcf4d2267e1bf99e7a7
(cd reports/local/endpoint-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/endpoint.json --base reports/local/endpoint-base --collect endpoint
python3 scripts/paired_transport.py reports/performance-audit/endpoint-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/local/endpoint-tail.json --base reports/local/endpoint-base --collect idle-tail
python3 scripts/paired_transport.py reports/performance-audit/endpoint-tail-2027-01-01/paired.json
```

We reversed the deployment order in the [short](../reports/performance-audit/endpoint-reverse-drain-late-2027-01-01/paired.json) and [extended](../reports/performance-audit/endpoint-reverse-idle-tail-2027-01-01/paired.json) runs. The baseline checkout supplies the collector and receives the new build as its comparison argument. This swaps the two labels in those files. The table restores A to the original listener and B to the extracted endpoint, so the effective schedule is BAAB, ABBA, BAAB. The old collector lacks the new workload name. It uses the same drain settings, class files and deployments. Tests compare hashes in both directions.

| Case | A µs | B µs | A/B | P99 µs | P99 A/B | Pong P99 µs | CPU µs | KiB/op |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 746.28 [697.81–791.45] | 770.68 [730.01–806.29] | 0.97 [0.92–1.05] | 1405.58 → 1668.31 | 0.87 [0.69–1.10] | 1019.12 → 984.22 | 1941.94 → 1955.68 | 43.35 → 43.34 |
| `four` | 782.88 [753.89–808.92] | 802.31 [761.24–823.64] | 0.98 [0.95–0.99] | 1663.52 → 1671.58 | 1.03 [0.77–1.38] | 1051.64 → 1070.63 | 1999.00 → 2019.43 | 43.83 → 43.84 |
| `sixteen` | 786.81 [722.87–817.97] | 791.20 [733.66–817.34] | 0.99 [0.99–1.00] | 1847.83 → 1512.65 | 1.22 [1.07–1.33] | 1204.27 → 1069.78 | 2044.48 → 2073.82 | 45.99 → 46.00 |
| `delay` | 9070.28 [8867.91–9142.20] | 9043.07 [8890.04–9199.41] | 1.00 [0.99–1.02] | 12076.45 → 12607.93 | 0.96 [0.91–1.07] | 4142.58 → 4338.53 | 4881.94 → 4874.39 | 43.34 → 43.34 |
| `sixteen-extended` | 327.36 [321.36–333.31] | 327.10 [322.35–331.67] | 1.00 [1.00–1.00] | 597.86 → 584.28 | 1.02 [0.97–1.09] | 398.99 → 390.10 | 962.37 → 945.29 | 45.49 → 45.49 |

Combining both orders at sixteen stages, the mean of process P99s was 1655.97 → 1713.66 µs in the short runs and 584.93 → 587.99 µs across 98304 measured connections in the extended runs. The extended mean was 326.28 → 327.13 µs and the six P99 block ratios were 1.00 [0.97–1.09]. The short P99 direction changed with the order. Both short runs had two high sixteen-stage P99 values six process positions apart, even though the deployment at those positions changed. Keep the short tail cost visible. These data cannot assign it to the endpoint. The separate JFR runs were too short to attribute CPU cost to individual methods.

```sh
python3 reports/local/endpoint-base/scripts/paired_transport.py reports/local/endpoint-reversed.json --base . --collect drain-late
python3 reports/local/endpoint-base/scripts/paired_transport.py reports/local/endpoint-reversed-tail.json --base . --collect idle-tail
python3 scripts/paired_transport.py reports/performance-audit/endpoint-reverse-drain-late-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/performance-audit/endpoint-reverse-idle-tail-2027-01-01/paired.json
```

One-stage sessions were slower in both short runs. To check the warmup effect, the same compiled client and JARs ran the one-stage case directly with `drain-tail`, 512 warmups and 4096 samples per JVM. The six rows follow alternating ABBA and BAAB blocks. Each arrow compares averages for two JVMs per side. Across all 24 JVMs the means were 346.25 → 331.39 µs, block ratios 1.05 [0.96–1.20], mean process P99 742.24 → 608.80 µs. The medians of process means were 336.40 → 334.46 µs and maxima 450.94 → 345.71 µs. All processes are retained.

| Block | Full µs | A/B | Pong µs | P50 µs | P99 µs | CPU µs | KiB/op |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 323.32 → 319.68 | 1.01 | 227.15 → 226.49 | 296.27 → 294.12 | 589.50 → 573.29 | 905.05 → 910.33 | 43.06 → 43.08 |
| 2 | 395.03 → 327.86 | 1.20 | 269.97 → 231.89 | 338.21 → 298.88 | 1049.19 → 627.65 | 1037.78 → 941.62 | 42.98 → 43.08 |
| 3 | 336.07 → 322.53 | 1.04 | 238.14 → 225.53 | 305.62 → 292.65 | 637.31 → 617.50 | 943.48 → 908.60 | 43.07 → 43.07 |
| 4 | 328.65 → 341.04 | 0.96 | 234.16 → 241.21 | 299.48 → 311.23 | 578.27 → 635.35 | 934.99 → 953.55 | 43.06 → 43.07 |
| 5 | 347.98 → 338.62 | 1.03 | 241.18 → 237.62 | 312.90 → 309.98 | 796.67 → 603.10 | 964.98 → 983.08 | 43.06 → 43.09 |
| 6 | 346.44 → 338.60 | 1.02 | 242.96 → 241.26 | 305.08 → 305.00 | 802.50 → 595.92 | 950.31 → 972.11 | 42.98 → 43.08 |

```sh
probe=reports/local/endpoint-client
mkdir -p "$probe"
jar=ominicat-server/target/ominicat-server.jar
javac --release 17 -cp "$jar" -d "$probe" \
  validation/transport/SessionRoundTrip.java validation/transport/TransportTrial.java \
  ominicat-server/src/test/java/io/ominicat/server/RawWebSocketClient.java
for side in A B B A B A A B A B B A B A A B A B B A B A A B; do
  build=.
  if [ "$side" = A ]; then build=reports/local/endpoint-base; fi
  java -Xms512m -Xmx512m -cp "$build/$jar:$probe" io.ominicat.server.SessionRoundTrip one drain-tail
done
```

## Bounded media output

`WireEncodeProbe` calls the package encoder on immutable fixtures, compares every accepted byte with the public String representation and releases each Netty frame. The 480, 960, 1920, 3840, 4800 and 7680 byte speech packets, wrapped 960-byte packet, 600000-byte image and escape-heavy stream name have a 1 MiB budget. Other successes use the exact serialized size. Rejections use 1024 bytes. The long stream name, MIME subtype and role each contain 65536 ASCII characters. The combined-size case includes a 200-character label and 640 PCM bytes. In the expanded case a 130-character Chinese label fits the lower bound but exceeds the cap after encoding. This excludes socket writes, inference and receiver work.

Baseline `cf02514` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/media-write-2027-01-01/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `text` | 57.04 [50.27–62.41] | 57.29 [51.49–61.20] | 1.00× [0.90–1.12] | 128.00 → 128.00 |
| `transcript` | 535.13 [515.90–551.67] | 548.03 [532.79–561.84] | 0.98× [0.96–0.99] | 1720.01 → 1720.01 |
| `audio-640` | 1216.21 [1206.00–1222.33] | 508.86 [505.89–511.35] | 2.39× [2.38–2.40] | 2104.01 → 1880.01 |
| `audio-960` | 1558.84 [1505.36–1665.49] | 642.23 [639.79–644.33] | 2.43× [2.37–2.51] | 2514.68 → 2288.01 |
| `audio-480` | 967.30 [921.04–993.56] | 427.32 [418.97–446.77] | 2.26× [2.18–2.34] | 1872.01 → 1648.00 |
| `audio-1920` | 3150.98 [3119.64–3175.51] | 882.36 [875.23–902.14] | 3.57× [3.53–3.60] | 6864.04 → 4240.01 |
| `audio-3840` | 6042.29 [5993.34–6106.55] | 1542.12 [1533.06–1550.97] | 3.92× [3.91–3.93] | 11576.07 → 6800.02 |
| `audio-4800` | 7437.83 [7378.06–7522.71] | 1902.26 [1889.13–1910.66] | 3.91× [3.90–3.94] | 13098.65 → 8288.02 |
| `audio-7680` | 11824.92 [11699.52–11922.23] | 2877.14 [2840.16–2914.98] | 4.11× [4.04–4.17] | 20101.79 → 11920.03 |
| `audio-32k` | 52519.69 [52320.32–53059.69] | 11469.74 [11426.90–11544.06] | 4.58× [4.55–4.61] | 81049.93 → 45480.13 |
| `image-64k` | 115280.82 [114014.44–116111.37] | 22141.97 [22035.06–22246.53] | 5.21× [5.19–5.22] | 160419.27 → 89200.26 |
| `image-studio` | 819175.52 [814611.13–825559.95] | 197431.11 [196450.68–199349.54] | 4.15× [4.13–4.18] | 1489520.20 → 801846.97 |
| `envelope` | 1548.92 [1543.04–1553.15] | 700.11 [688.59–720.33] | 2.21× [2.20–2.23] | 3048.02 → 2160.01 |
| `text-envelope` | 598.02 [589.16–605.57] | 431.39 [430.17–435.29] | 1.39× [1.37–1.40] | 2024.01 → 1360.01 |
| `envelope-960` | 1990.15 [1873.95–2035.03] | 858.68 [853.31–868.56] | 2.32× [2.26–2.35] | 3501.36 → 2784.01 |
| `escaped-stream` | 4154.83 [4064.97–4247.96] | 2961.83 [2944.05–3002.06] | 1.40× [1.39–1.41] | 9522.72 → 7392.03 |
| `reject-64k` | 5.68 [5.62–5.78] | 5.80 [5.77–5.87] | 0.98× [0.97–0.99] | 0.00 → 0.00 |
| `reject-stream` | 48328.57 [47900.67–49628.06] | 5.65 [5.62–5.66] | 8558.35× [8477.65–8663.55] | 122292.31 → 0.00 |
| `reject-mime` | 48378.03 [48191.11–48502.18] | 5.80 [5.77–5.82] | 8343.79× [8324.17–8367.14] | 122092.38 → 0.00 |
| `reject-role` | 62643.36 [62401.36–63038.23] | 4.85 [4.80–4.89] | 12928.98× [12840.87–12998.22] | 263840.74 → 0.00 |
| `reject-both` | 1128.74 [1082.34–1186.23] | 5.65 [5.63–5.67] | 199.90× [191.89–207.03] | 2224.01 → 0.00 |
| `reject-expanded` | 1225.09 [1213.00–1249.83] | 591.11 [581.11–596.09] | 2.07× [2.05–2.09] | 2416.01 → 1928.01 |

A single wire representation serves both encoders. The byte writer keeps one capped Netty buffer. The JDK Base64 encoder takes 96-byte blocks for short packets and 384-byte blocks starting at 1536 input bytes. Only the tail may need padding. Payloads under 96 bytes keep the library serializer. A lower bound can reject oversized metadata before either path. Surrogate metadata still uses the original String conversion. The Studio-size image measured 4.15× [4.13–4.18] and 1455 → 783 KiB/op. A 960-byte speech packet measured 2.43× [2.37–2.51] and 2515 → 2288 B/op, and the 640-byte control measured 2.39× [2.38–2.40]. An escape-heavy label measured 1.40× [1.39–1.41]. The long stream and role rejections measured 8558.35× and 12928.98× because neither serializes the impossible value. The expanded label still needs the exact byte check and measured 2.07× [2.05–2.09].

An exploratory block-size sweep found that 1536-byte blocks could increase allocation for a 1920-byte packet. The chosen split reduces that case from 6864 to 4240 B/op in the paired trial. Plain text was flat, short transcripts took 2.4% longer with the same allocation and the existing 64 KiB rejection took 0.12 ns longer. JFR CPU samples moved from Jackson binary reads to the byte comparison in the probe. Byte arrays dominated sampled allocations on both sides. The faster run performed more operations during the same interval, so collection counts and pause sums are totals for different amounts of work. Full-process JFR recorded 137 → 429 collections with 60.3 → 160.6 ms of pauses. Each recording includes startup, two one-second warmups and three one-second measurements of the 600000-byte image in the recording JVM.

```sh
git worktree add --detach reports/local/media-write-base cf025143e25fa056d3d76bb1f55ca61004ec9ab2
(cd reports/local/media-write-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/media-write.json --base reports/local/media-write-base --collect media-write
python3 scripts/paired_workload.py reports/performance-audit/media-write-2027-01-01/paired.json
```

## Standalone WebSocket controls

`ControlFrames` checks every readable byte against the four standalone spellings accepted by `FrameCodec`. A mismatch, including whitespace, escapes or an envelope, keeps the full parser. Voice activity signals remain output only. Each write clones a private byte template into a separately releasable buffer. Generation changes, reset hooks and timers are unchanged.

The [read](../reports/performance-audit/control-read-2027-01-01/paired.json), [write](../reports/performance-audit/control-write-2027-01-01/paired.json) and [reset](../reports/performance-audit/control-reset-2027-01-01/paired.json) trials compare `082fa24` (A) with the same candidate (B) and include SHA-256 hashes for sources and artifacts. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1 and fixed 512 MiB heap. Each row has 12 fresh JVMs (ABBA, BAAB, ABBA). A and B show the mean and range of six process means. A/B is the mean and range of three block ratios. Arrows compare the averages of process statistics.

The first two tables use JMH 1.37, one caller and GC profiling. Each JVM warms up for 3 × 500 ms and measures 5 × 500 ms. `WireDecodeProbe` borrows a direct buffer with a seven-byte offset. Setup and teardown verify the frame and reader index, then final release must succeed.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `start` | 137.43 [135.58–140.51] | 14.52 [14.44–14.63] | 9.47× [9.36–9.64] | 1080.00 → 16.00 |
| `turn-end` | 142.55 [140.48–144.71] | 15.70 [15.66–15.73] | 9.08× [8.99–9.13] | 1096.00 → 16.00 |
| `end` | 134.67 [133.59–136.36] | 13.24 [13.21–13.29] | 10.17× [10.13–10.20] | 1080.00 → 16.00 |
| `interrupt` | 140.80 [139.57–141.98] | 15.63 [15.56–15.74] | 9.01× [8.95–9.04] | 1104.00 → 16.00 |
| `interrupt-envelope` | 738.51 [735.61–741.29] | 740.99 [728.72–761.47] | 1.00× [0.99–1.01] | 2976.01 → 2976.01 |
| `text` | 73.30 [70.21–77.65] | 72.25 [68.99–76.89] | 1.01× [1.01–1.02] | 104.00 → 104.00 |
| `transcript` | 724.70 [719.63–728.63] | 727.51 [717.43–734.98] | 1.00× [0.99–1.00] | 3504.01 → 3504.01 |
| `spaced` | 142.72 [141.66–143.62] | 142.81 [141.59–143.99] | 1.00× [0.99–1.01] | 1104.00 → 1104.00 |

`WireEncodeProbe` checks byte equality against public serialization and releases each accepted frame within the measurement. Both probes exclude socket I/O.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `start` | 152.11 [151.44–152.80] | 23.68 [23.56–23.95] | 6.42× [6.41–6.44] | 888.00 → 104.00 |
| `turn-end` | 160.08 [158.48–161.88] | 26.69 [26.47–27.03] | 6.00× [5.99–6.00] | 904.00 → 112.00 |
| `end` | 152.31 [151.30–153.70] | 28.01 [26.67–33.07] | 5.45× [5.11–5.63] | 888.00 → 104.00 |
| `interrupt` | 160.28 [158.83–162.34] | 27.88 [27.60–28.61] | 5.75× [5.68–5.78] | 912.00 → 112.00 |
| `interrupt-envelope` | 411.14 [409.86–411.98] | 411.93 [409.05–413.52] | 1.00× [1.00–1.00] | 1344.00 → 1344.00 |
| `text` | 59.25 [49.01–68.14] | 58.18 [46.97–69.47] | 1.02× [0.93–1.09] | 128.00 → 128.00 |
| `transcript` | 547.42 [532.10–560.41] | 542.16 [528.50–563.44] | 1.01× [0.97–1.05] | 1720.01 → 1720.01 |
| `speech-started` | 171.39 [168.82–173.40] | 27.07 [26.61–27.92] | 6.33× [6.22–6.41] | 928.00 → 120.00 |

Reading and writing `interrupt` measured 9.01× [8.95–9.04] with 1104 → 16 B/op and 5.75× [5.68–5.78] with 912 → 112 B/op. The next two tables include the loopback TCP connection and both WebSocket peers.

`ResetRoundTrip` sends an interrupt immediately followed by unique text without waiting for an acknowledgement. It checks every acknowledgement, the new echo, reset counts and cancellation of the previous continuation in `cancel`. Both sides have a ten-second reset deadline except in `disabled`. Cases use one stage except `sixteen`. The `repeated` case sends four interrupts before the text and permits reset coalescing. Each JVM uses one upgraded connection for 1024 warmups and 4096 measured exchanges. Close must deliver `end` and code `1000` before resource counters return to zero. Full time includes the echo and checks. First acknowledgement ends at the first verified interrupt response. CPU and allocation include both peers. The first warmup is in ms.

| Case | Full A µs | Full B µs | A/B | P50 µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `disabled` | 65.65 [64.38–67.69] | 62.03 [57.76–79.23] | 1.06 [0.96–1.13] | 61.33 → 55.51 | 133.72 → 136.75 | 267.10 → 249.38 | 3.20 → 1.36 | 3.82 → 1.23 |
| `one` | 66.09 [63.92–68.45] | 59.71 [59.26–60.31] | 1.11 [1.09–1.12] | 61.69 → 54.71 | 130.49 → 115.42 | 273.50 → 245.04 | 3.33 → 1.50 | 4.06 → 1.55 |
| `sixteen` | 65.78 [64.40–66.76] | 60.76 [58.74–65.97] | 1.08 [1.03–1.13] | 61.28 → 55.58 | 129.24 → 125.51 | 271.64 → 251.07 | 3.85 → 2.01 | 4.07 → 1.46 |
| `cancel` | 66.15 [64.84–67.75] | 62.65 [62.30–63.02] | 1.06 [1.04–1.08] | 61.51 → 57.67 | 131.66 → 118.03 | 274.83 → 252.78 | 3.37 → 1.54 | 4.13 → 1.57 |
| `repeated` | 102.04 [96.77–107.90] | 92.97 [89.11–95.23] | 1.10 [1.08–1.11] | 96.99 → 88.34 | 190.42 → 161.65 | 439.53 → 380.64 | 10.82 → 3.44 | 4.93 → 2.08 |

| Case | Ack A µs | Ack B µs | A/B | P99 µs |
| --- | ---: | ---: | ---: | ---: |
| `disabled` | 52.30 [51.59–53.02] | 47.51 [44.91–55.84] | 1.10 [1.02–1.16] | 104.38 → 99.78 |
| `one` | 52.76 [51.42–54.27] | 46.67 [45.86–47.55] | 1.13 [1.11–1.14] | 102.47 → 85.79 |
| `sixteen` | 52.58 [51.77–53.34] | 47.18 [45.56–50.51] | 1.12 [1.07–1.16] | 103.02 → 91.67 |
| `cancel` | 53.06 [51.78–54.17] | 47.80 [47.45–47.99] | 1.11 [1.09–1.14] | 103.38 → 87.59 |
| `repeated` | 58.57 [54.49–65.72] | 51.53 [48.99–52.73] | 1.14 [1.10–1.16] | 130.49 → 104.17 |

One interrupt measured 52.76 → 46.67 µs to acknowledgement and 66.09 → 59.71 µs through echo. Cancelling a continuation measured 66.15 → 62.65 µs. Four interrupts measured 102.04 → 92.97 µs and 10.82 → 3.44 KiB/op, with P99 at 190.42 → 161.65 µs. Single-stage P99 improved from 130.49 to 115.42 µs. The disabled control had a higher P99 (133.72 → 136.75 µs), and its mean-time ratio range crosses parity. JFR read samples shifted from parser construction to byte matching. In the candidate write profile the equality check had the highest sample count, and the owned Netty buffer had the largest allocation weight. The short network profiles collected only 10 and 5 CPU samples, insufficient for attribution. Byte arrays had the largest allocation weight on both sides.

Separate full-process JFR runs recorded GC count / total pause ms for reads (118 → 17 / 85.11 → 25.12), writes (88 → 61 / 65.99 → 50.72) and four-interrupt exchanges (2 → 2 / 3.64 → 3.71). Each includes startup. The two codec runs use two one-second warmups and three one-second measurements of `interrupt` in the recording JVM. The exchange uses the same warmup and sample counts as the tables.

```sh
git worktree add --detach reports/local/control-base 082fa244293df5622469540c1a90fe49120d9529
(cd reports/local/control-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for key in control-read control-write; do
  python3 scripts/paired_workload.py "reports/local/$key.json" --base reports/local/control-base --collect "$key"
done
python3 scripts/paired_transport.py reports/local/control-reset.json --base reports/local/control-base --collect control-reset
python3 scripts/paired_workload.py reports/performance-audit/control-read-2027-01-01/paired.json
python3 scripts/paired_workload.py reports/performance-audit/control-write-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/performance-audit/control-reset-2027-01-01/paired.json
```

## Chat content idle timeout

A read-idle limit lets a chat stream keep sending comments without any text. The optional `openai-chat` setting `contentIdleTimeoutMillis` starts at response headers. Nonempty text restarts the wait after downstream delivery. A complete `[DONE]` ends the stream. Comments, role-only events, empty content and partial lines leave the wait running. The reader uses the shortest active clock and checks the body deadlines again on buffered events. Only the fixed body deadline schedules a close.

The default control accepted delayed text while heartbeats satisfied a 900 ms read-idle budget. With a 650 ms content limit the client stopped even with continuous byte progress. Checks cover silence, fragmented lines, a partial reply, a fresh request before the stalled server handler is released, repeated renewal, a slow consumer and a shorter read or hard deadline. A single-slot WebSocket fixture verified `1011` while receiving heartbeats, zero workers and admissions, then a new connection with one recovered response, boundary, `end` and close code `1000`.

[Successful HTTP exchanges and SHA-256 fingerprints](../reports/performance-audit/content-timeout-2027-01-01/paired.json) compare baseline `6769e59` (A), candidate with the setting omitted (B) and the same candidate with a 5000 ms content clock (C). The speech control has no chat option. `ProviderDeadlineProbe` includes a real loopback HTTP server and client, a synthetic request, exact ordered deltas and the terminal signal. The numbered chat rows count deltas. The idle case also uses a 5000 ms read-idle clock. The comments case inserts a comment and an empty delta before each text event. These times cover successful exchanges without injected delay.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, JMH 1.37, one caller, GC profiling and 512 MiB fixed heap. Each row uses 18 fresh JVMs (ABCCBA, BCAACB, CABBAC), each with 3 × 500 ms warmup and 5 × 500 ms measurement. A sixth iteration including teardown is archived separately. Times show mean and range of six process means per variant. Ratios show the mean and range of three block ratios. Allocation covers both peers.

| Case | A µs | B µs | C µs | A/B | B/C | KiB/op (A → B → C) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `chat-1` | 132.87 [126.03–143.25] | 137.16 [128.52–151.87] | 129.39 [123.51–136.03] | 0.97 [0.93–0.99] | 1.06 [1.04–1.10] | 79.10 → 79.56 → 79.12 |
| `chat-128` | 177.89 [171.50–187.96] | 180.82 [170.25–194.08] | 179.46 [172.16–196.81] | 0.98 [0.94–1.01] | 1.01 [0.99–1.02] | 187.03 → 187.46 → 187.28 |
| `chat-128-idle` | 176.70 [170.67–180.74] | 178.96 [172.51–184.87] | 176.78 [172.71–188.17] | 0.99 [0.96–1.01] | 1.01 [0.97–1.06] | 187.14 → 187.71 → 186.95 |
| `chat-128-comments` | 225.63 [218.33–232.77] | 229.60 [219.43–241.45] | 224.74 [220.62–229.88] | 0.98 [0.94–1.01] | 1.02 [1.00–1.05] | 285.16 → 285.33 → 285.29 |
| `chat-1024` | 565.86 [559.14–573.65] | 568.60 [557.62–576.49] | 585.35 [577.72–593.38] | 1.00 [0.98–1.00] | 0.97 [0.96–0.99] | 957.15 → 956.98 → 956.95 |
| `speech-640` | 134.95 [122.70–154.62] | 134.34 [125.24–150.07] | 134.03 [124.29–149.69] | 1.01 [0.91–1.09] | 1.00 [0.93–1.05] | 50.24 → 50.35 → 50.15 |

With the setting omitted, the one-event mean increased by 3.2% relative to the baseline and the 128-event mean increased by 1.6%. Enabling renewal changed the 128-event mean from 180.82 to 179.46 µs, with a block range crossing parity. At 1024 events the cost was clearer, 568.60 → 585.35 µs (+2.9%) at nearly unchanged allocation. The one-event enabled result also varied from the disabled control. These timings cannot predict inference latency. In the comments profiles the highest CPU counts were in Jackson parsing and the largest sampled allocation weights were JSON read contexts.

Separate full-process JFR runs of `chat-128-comments` included startup, two one-second warmups and three one-second measurements in the recording JVM. They recorded 19 → 20 → 20 collections and 40.2 → 40.4 → 40.3 ms of total pauses in A, B and C order.

```sh
git worktree add --detach reports/local/content-timeout-base 6769e59e7f6225eec27bde73a0d7f766758dcd1e
(cd reports/local/content-timeout-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/content-timeout.json --collect content-timeout --base reports/local/content-timeout-base
python3 scripts/paired_workload.py reports/performance-audit/content-timeout-2027-01-01/paired.json
./mvnw -B -ntp -pl ominicat-server -am -Dtest=ChatContentTimeoutTest,StalledProviderRecoveryTest -Dsurefire.failIfNoSpecifiedTests=false test
```

## Transcript encoding and Unicode budgets

`WireEncodeProbe` compares each accepted buffer with the public encoding and releases it. The short transcript, text and interrupt use their exact encoded sizes. Larger successes and 960-byte audio have a 1 MiB cap. Rejection cases have 1024 bytes. The long ASCII and Chinese bodies repeat the same phrases 2950 and 1600 times respectively. The additional Chinese controls mix in two digits per phrase, append one ASCII letter or one emoji, or use the exact output size as the limit. One text repeats a sequence of four characters including three escapes 1800 times. A long ID contains 8000 Chinese characters. The benchmark excludes socket I/O and model calls.

Baseline `1ba8cd2` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/transcript-write-2027-01-01/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `transcript` | 533.54 [526.48–554.48] | 319.77 [317.45–323.11] | 1.67× [1.64–1.70] | 1720.01 → 816.00 |
| `transcript-mixed` | 573.47 [563.52–579.31] | 372.22 [363.99–383.80] | 1.54× [1.53–1.57] | 2176.01 → 960.00 |
| `transcript-envelope` | 880.87 [874.87–890.41] | 574.42 [561.74–588.30] | 1.53× [1.50–1.55] | 2984.01 → 1344.01 |
| `transcript-260` | 1189.31 [1165.07–1208.83] | 843.34 [841.18–845.36] | 1.41× [1.40–1.42] | 3616.01 → 1672.01 |
| `transcript-2080` | 5484.15 [5384.02–5521.80] | 4356.03 [4280.37–4392.93] | 1.26× [1.26–1.26] | 14528.06 → 7136.05 |
| `transcript-cjk` | 47861.95 [46985.98–48346.37] | 40745.38 [39951.68–41140.80] | 1.17× [1.17–1.18] | 126848.56 → 63296.48 |
| `transcript-ascii` | 208509.74 [206531.43–211052.89] | 104956.52 [104561.15–105499.14] | 1.99× [1.98–2.00] | 608717.87 → 68745.23 |
| `transcript-digits` | 52358.95 [51302.38–52960.57] | 44802.06 [44561.01–45028.86] | 1.17× [1.16–1.17] | 139648.62 → 66496.53 |
| `transcript-last` | 48287.96 [47244.33–48636.39] | 41378.74 [40983.01–41636.08] | 1.17× [1.17–1.17] | 126848.57 → 63296.49 |
| `transcript-tail-emoji` | 68469.02 [67908.58–69027.86] | 59849.42 [59597.41–60166.75] | 1.14× [1.14–1.15] | 126856.80 → 63296.70 |
| `transcript-cjk-exact` | 47830.18 [46903.99–48524.11] | 40741.97 [40069.83–41013.51] | 1.17× [1.17–1.18] | 126848.56 → 63256.48 |
| `transcript-escape` | 51139.68 [48496.68–57465.36] | 14597.86 [14380.12–15104.02] | 3.50× [3.44–3.62] | 52496.60 → 24496.17 |
| `transcript-emoji` | 717.92 [709.12–723.22] | 610.88 [598.57–646.90] | 1.18× [1.14–1.19] | 2096.01 → 1488.01 |
| `transcript-long-id` | 18872.30 [18640.36–19172.45] | 15926.84 [15682.85–16054.74] | 1.18× [1.18–1.19] | 50176.22 → 24880.19 |
| `reject-transcript` | 711.04 [708.53–716.28] | 98.65 [98.06–100.38] | 7.21× [7.13–7.26] | 3704.01 → 0.00 |
| `reject-role` | 4.88 [4.86–4.94] | 5.14 [5.12–5.15] | 0.95× [0.95–0.95] | 0.00 → 0.00 |
| `text` | 59.86 [56.21–62.10] | 61.55 [49.24–67.37] | 0.97× [0.94–1.01] | 128.00 → 128.00 |
| `audio-960` | 637.24 [628.58–646.19] | 646.30 [637.75–654.31] | 0.99× [0.98–0.99] | 2288.01 → 2288.01 |
| `interrupt` | 27.85 [27.52–28.36] | 27.93 [27.45–29.50] | 1.00× [0.97–1.01] | 112.00 → 112.00 |

`FrameCodec` shares one ordered transcript type between its public String and direct UTF-8 output. `JsonBytes` distinguishes already encoded JSON, plain text requiring no escapes and the lower bound for fields yet to be escaped. For the first unescaped field with at least 128 UTF-16 units the writer reuses the exact count and the same immutable string, including complete surrogate pairs. Other fields with surrogates and malformed strings use the public String conversion. The byte writer enforces the exact final size, including escaped characters and envelopes. The short transcript measured 1.67× [1.64–1.70] and 1720 → 816 B/op. Mixed text measured 1.54× [1.53–1.57], and the envelope measured 1.53× [1.50–1.55]. The 260 and 2080 character Chinese bodies measured 1.41× [1.40–1.42] and 1.26× [1.26–1.26]. The long Chinese body measured 1.17× [1.17–1.18] and 124 → 62 KiB/op. Long ASCII measured 1.99× [1.98–2.00] and 594 → 67 KiB/op. Rejecting 640 Chinese characters under a 1024-byte cap measured 7.21× [7.13–7.26].

The digit, suffix and exact-limit variants measured 1.14–1.17×. The escape case measured 3.50×. The already allocation-free role rejection rose from 4.88 to 5.14 ns. Plain text and 960-byte audio were 2.8% and 1.4% slower on average, with unchanged allocation. On mixed text, JFR samples shifted from the Jackson character writer to byte comparison, sizing and UTF-8 generation. Byte arrays and tree text nodes led the earlier allocation samples. The new leaders were the output wrapper and byte arrays. On long Chinese text, counting, UTF-8 writing and the probe comparison dominated the candidate CPU samples. Byte arrays led both sides, with 41 → 25 collections and 35.43 → 26.03 ms of pauses on the same recording schedule. Full-process JFR recorded 59 → 40 collections with 49.1 → 38.8 ms of pauses. Each run includes startup, two one-second warmups and three one-second measurements of the short mixed transcript in the recording JVM.

```sh
git worktree add --detach reports/local/transcript-write-base 1ba8cd2e51b4a2125a3a40503ab15a5087fad92e
(cd reports/local/transcript-write-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/transcript-write.json --base reports/local/transcript-write-base --collect transcript-write
python3 scripts/paired_workload.py reports/performance-audit/transcript-write-2027-01-01/paired.json
```

## Step flow checkpoints

`StepSnapshotProbe` starts a flow and fills its committed-ID window before timing. The four operations are reading unchanged state, committing one fresh ID with FIFO eviction, doing the same commit followed by a read, and restoring alternately from two full checkpoints followed by a read. No transition fires, so the revision stays at zero even though the retained IDs change. The probe checks version, step, revision, started status, size and three positions on each read, and all positions at trial boundaries including the write-only control. It excludes persistence, serialization, reconnect and external effects.

Baseline `6284f82` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/step-checkpoints-2027-01-01/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `read-32` | 105.93 [105.15–106.24] | 4.82 [4.80–4.85] | 21.96× [21.90–22.01] | 640.00 → 0.00 |
| `read-1024` | 3550.62 [3347.24–3928.18] | 4.80 [4.76–4.96] | 739.95× [725.51–767.95] | 16512.06 → 0.00 |
| `read-10000` | 44532.28 [39549.57–48455.09] | 4.81 [4.75–5.08] | 9265.57× [8741.81–10008.59] | 160131.34 → 0.00 |
| `write-32` | 18.17 [18.08–18.30] | 16.65 [16.51–17.06] | 1.09× [1.08–1.10] | 40.00 → 32.00 |
| `write-1024` | 23.80 [23.60–23.98] | 17.61 [17.40–17.70] | 1.35× [1.34–1.36] | 40.00 → 32.00 |
| `write-10000` | 24.78 [24.21–26.27] | 18.93 [18.71–19.12] | 1.31× [1.29–1.34] | 40.00 → 32.00 |
| `commit-32` | 125.75 [124.07–126.91] | 76.06 [74.38–77.97] | 1.65× [1.63–1.67] | 680.00 → 384.00 |
| `commit-1024` | 10156.24 [10061.18–10277.68] | 1309.47 [1280.35–1325.02] | 7.76× [7.70–7.80] | 16552.18 → 8320.02 |
| `commit-10000` | 53046.23 [52287.75–53949.86] | 13531.53 [13417.38–13738.25] | 3.92× [3.88–3.97] | 160203.96 → 80128.16 |
| `restore-32` | 671.96 [669.36–675.83] | 272.97 [270.51–274.43] | 2.46× [2.44–2.47] | 3784.01 → 1560.00 |
| `restore-1024` | 26124.46 [25864.47–26353.40] | 9482.98 [8629.18–10566.56] | 2.77× [2.47–3.02] | 115000.54 → 45208.11 |
| `restore-10000` | 279794.18 [275438.83–286950.47] | 84037.07 [79887.58–85906.36] | 3.33× [3.24–3.44] | 1091453.34 → 425688.99 |

The flow shares its latest immutable snapshot until START, a new commit or a validated restore changes state. A private ID window uses a hash set for membership and a deque for FIFO order. A successful restore adopts the validated window. The independent ordered-set test covers wraparound, colliding hashes, replay and repeated restoration. Invalid changes leave the previous view intact. The set and deque reference the same strings. The cached view holds one more bounded list of these references. Transcript content stays outside the checkpoint. At the default 1024 IDs, repeat reads measured 739.95× [725.51–767.95], commit plus read 7.76× [7.70–7.80] and restore plus read 2.77× [2.47–3.02]. With 10000 IDs the same operations measured 9265.57×, 3.92× [3.88–3.97] and 3.33× [3.24–3.44]. The last case allocated 1066 → 416 KiB/op. Only repeat reads of unchanged state avoid copying or rebuilding the ID window. With no checkpoint read, committing a new ID at 32, 1024 and 10000 entries measured 1.09× [1.08–1.10], 1.35× [1.34–1.36], 1.31× [1.29–1.34] respectively. At 10000 IDs the commit plus read allocation fell from 160204 to 80128 B/op. JFR still shows immutable list copying as the main CPU cost and object arrays as the largest sampled allocation. Rebuilding the hash index dominates the restore profile, with the highest allocation weight shifting from linked entries to hash nodes. Each recording included startup, two one-second warmups and three one-second measurements. The two sides completed different amounts of work. Commit plus read recorded 48 → 49 collections and 46.06 → 46.54 ms of pauses, restore recorded 54 → 61 collections and 50.77 → 59.28 ms of pauses. The unchanged-read ratios apply only to reusing a retained checkpoint.

```sh
git worktree add --detach reports/local/checkpoints-base 6284f82cd63d128ae75e2282379b3a27b4f11dfd
(cd reports/local/checkpoints-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/checkpoints.json --base reports/local/checkpoints-base --collect checkpoints
python3 scripts/paired_workload.py reports/performance-audit/step-checkpoints-2027-01-01/paired.json
```

## ASCII phrases in mixed text

Factory profiles showed pattern compilation even for literal ASCII phrases. B shares a stateless scanner for each such phrase. It checks both cases of the initial character in order and compares only the suffix of each candidate. It scans directly for short inputs and for the three initials whose Unicode equivalents can also start a match. Non-ASCII comparisons use the JDK simple fold. Unified ideographs still use exact search, and the remaining phrases retain separate Unicode matchers per evaluation.

The [creation data](../reports/performance-audit/phrase-setup-2027-01-01/paired.json) and [matching data](../reports/performance-audit/mixed-search-2027-01-01/paired.json) compare the same two deployed JARs, baseline `d33f43d` (A) and candidate (B). Each file includes source, artifact and fixture hashes. On Apple M2 Pro, macOS 26.3 arm64 and Homebrew Java 17.0.21.1, each case uses 12 JMH 1.37 forks, one caller, fixed 512 MiB heap, GC profiling, 3 × 500 ms warmup and 5 × 500 ms measurement. A and B show mean and range of six fork means. A/B shows the mean and range of three block ratios (ABBA, BAAB, ABBA).

`RegistryCreateProbe` checks the creation and closure of one evaluator with 32 phrases, then batches of eight workers each creating eight evaluators. Each fork archives a sixth iteration with worker teardown separately. Single creation measured 2.51× and 48024 → 12580 B/op, and a batch measured 1.92×.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `policies` | 8817.85 [8686.66–8971.26] | 3517.36 [3392.58–3774.43] | 2.51× [2.46–2.55] | 48024.10 → 12580.04 |
| `policies-8` | 190185.03 [185934.30–192649.59] | 98987.04 [97615.20–100114.50] | 1.92× [1.90–1.94] | 3075615.16 → 807690.37 |

`LiteralEvaluationProbe` verifies complete rule results and reports. Standalone cases search a 10000-turn snapshot with alternating speakers. The last four cases restore the specified window, check the first report, append one turn and check the second report. An ASCII miss measured 2.40× and a miss after Chinese text and an emoji measured 11.07×. The early-hit control measured 1.11×. The mixed 10000-turn report pair measured 4.68×.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `ascii` | 165074.07 [162753.61–167595.35] | 68749.82 [67259.83–69744.07] | 2.40× [2.37–2.45] | 225.92 → 200.80 |
| `han` | 95160.38 [94810.62–95314.76] | 90886.71 [90722.72–91217.76] | 1.05× [1.05–1.05] | 265.11 → 249.06 |
| `mixed` | 1198297.76 [1196174.69–1201488.55] | 108270.22 [108042.38–108945.10] | 11.07× [11.03–11.09] | 437.90 → 201.26 |
| `early` | 416.37 [411.99–418.79] | 375.46 [372.88–377.81] | 1.11× [1.11–1.11] | 1568.00 → 1544.00 |
| `late` | 83486.09 [82381.68–84474.76] | 70889.78 [68672.71–72408.65] | 1.18× [1.16–1.20] | 464.98 → 440.83 |
| `restore-256` | 105953.93 [105421.96–106674.40] | 78500.82 [76896.16–79906.05] | 1.35× [1.34–1.36] | 73086.58 → 72571.59 |
| `restore-10000` | 4728473.50 [4651980.75–4890641.06] | 3581963.54 [3513724.74–3696783.33] | 1.32× [1.30–1.36] | 2437949.84 → 2437475.04 |
| `han-10000` | 3110439.11 [3083219.82–3162605.78] | 3091221.77 [3066331.47–3131366.10] | 1.01× [0.99–1.01] | 2438645.91 → 2438358.90 |
| `mixed-10000` | 23162689.02 [21868110.34–24826852.78] | 4949558.13 [4839644.85–5032785.77] | 4.68× [4.45–4.95] | 2442986.58 → 2438676.88 |

The single English miss in mixed text fell from 1.198 ms to 108 µs. Restoring 10000 mixed turns, evaluating, appending and evaluating again fell from 23.16 to 4.95 ms. The corresponding Han control was near parity. The ASCII miss measured 2.40×, early success 1.11× and late success 1.18×. These times are local to the evaluator. The two reports still allocate about 2.44 MB per operation including restore.

In full-process JFR for eight callers, CPU samples shifted from regex compilation to case conversion and evaluator creation. The largest sampled allocation shifted from integer arrays to byte arrays. Collections fell from 238 to 128 and pauses from 151.8 to 85.83 ms. For the two mixed reports the CPU leader changed from Latin case conversion to candidate scanning. Hash entries, transcripts and turns remained the largest sampled allocations. Collections increased from 3 to 9 with 6.01 → 17.26 ms of pauses. Each recording includes startup, two one-second warmups and three one-second measurements. The faster build performed more evaluations in that time.

```sh
git worktree add --detach reports/local/mixed-base d33f43d0163c566123967b60adb0b8a1719370a2
(cd reports/local/mixed-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for key in phrase-setup mixed-search; do
  python3 scripts/paired_workload.py "reports/local/$key.json" --base reports/local/mixed-base --collect "$key"
  python3 scripts/paired_workload.py "reports/performance-audit/$key-2027-01-01/paired.json"
done
```

## Shared turn order

The window now owns the retained turn order. It grows on demand and replaces the oldest slot at capacity. The prompt reads a suffix without a temporary list. The policy index rotates its own membership bits and reads evidence by logical turn position. Restore reuses immutable turns and builds one private position array and ID index. It rechecks window limits, duplicate and conflicting IDs and derived metrics before replacing state. Public snapshots remain immutable.

The [prompt](../reports/performance-audit/window-prompt-2027-01-01/paired.json), [moving evaluation](../reports/performance-audit/window-eval-2027-01-01/paired.json) and [restore](../reports/performance-audit/window-restore-2027-01-01/paired.json) archives include source and artifact fingerprints and every iteration. They compare `257f163` (A) to B using the same two server JARs and the same fixture JAR throughout. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, JMH 1.37, one caller, fixed 512 MiB heap and GC profiler. The 204 fresh JVMs each ran 3 × 500 ms warmup and 5 × 500 ms measurement. Times show mean and range over six fork means per side. Ratios show mean and range of three blocks (ABBA, BAAB, ABBA).

`PromptRenderProbe` checks exact output with omitted, complete or trimmed history. `EvaluationProbe` checks moving and repeated boundaries, including chronological evidence and durations. `LiteralEvaluationProbe` restores a snapshot, checks a full report, appends one turn and checks index construction and a second report.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `32-none` | 113.80 [111.82–115.61] | 115.09 [113.19–116.57] | 0.99× [0.98–1.00] | 600.01 → 600.01 |
| `32-full` | 838.62 [824.42–848.62] | 674.76 [670.18–677.75] | 1.24× [1.23–1.25] | 3558.71 → 3112.03 |
| `32-trimmed` | 173.02 [169.77–175.08] | 161.76 [160.81–163.22] | 1.07× [1.06–1.08] | 864.01 → 760.01 |
| `256-none` | 120.77 [119.51–122.20] | 122.40 [121.58–124.23] | 0.99× [0.98–0.99] | 600.01 → 600.01 |
| `256-full` | 5233.36 [5123.89–5358.24] | 4323.26 [4304.90–4369.34] | 1.21× [1.19–1.22] | 25158.91 → 20588.20 |
| `256-trimmed` | 180.52 [178.72–182.52] | 169.74 [168.40–171.68] | 1.06× [1.06–1.07] | 864.01 → 760.01 |
| `10000-none` | 123.73 [121.42–125.98] | 127.00 [126.00–128.12] | 0.97× [0.97–0.98] | 600.01 → 600.01 |
| `10000-full` | 185942.70 [185474.05–186422.72] | 155408.71 [152980.35–156619.80] | 1.20× [1.19–1.21] | 949646.55 → 780652.06 |
| `10000-trimmed` | 181.89 [178.89–183.67] | 162.68 [162.03–163.53] | 1.12× [1.11–1.12] | 904.01 → 784.01 |
| `turn-256` | 1076.68 [1067.04–1091.89] | 1048.55 [1040.70–1056.27] | 1.03× [1.03–1.03] | 4189.35 → 4138.68 |
| `turn-10000` | 1449.48 [1435.05–1493.67] | 1267.05 [1214.48–1320.24] | 1.14× [1.10–1.18] | 4207.97 → 4138.68 |
| `dense-10000` | 4393.98 [4062.60–4680.99] | 3594.11 [3540.93–3683.52] | 1.22× [1.20–1.26] | 13002.72 → 12921.33 |
| `repeat-10000` | 1158.58 [1043.98–1255.31] | 1005.33 [982.83–1041.40] | 1.15× [1.10–1.21] | 3989.35 → 3930.68 |
| `restore-256` | 77720.74 [76522.41–81726.06] | 65669.65 [65230.14–65953.58] | 1.18× [1.17–1.20] | 72568.91 → 20763.43 |
| `restore-10000` | 3643757.76 [3508858.83–3792003.43] | 3114449.79 [3077764.64–3135633.96] | 1.17× [1.14–1.19] | 2437477.59 → 439610.58 |
| `han-10000` | 3084807.28 [3034819.01–3127504.80] | 2444980.37 [2373295.20–2501200.01] | 1.26× [1.25–1.27] | 2438352.98 → 440490.31 |
| `mixed-10000` | 5042508.46 [4982445.03–5135566.03] | 4470863.60 [4420117.04–4502787.58] | 1.13× [1.11–1.15] | 2438680.97 → 440826.85 |

At 10000 turns the complete prompt measured 1.20× [1.19–1.21] with 927 → 762 KiB/op. The trimmed prompt measured 1.12× [1.11–1.12]. Moving evaluation measured 1.03× [1.03–1.03] at 256 and 1.14× [1.10–1.18] at 10000. The unchanged window measured 1.15× [1.10–1.21]. Restoring 10000 English turns and checking both reports measured 1.17× [1.14–1.19]. The mixed-language restore at 10000 turns fell from 5.04 to 4.47 ms and from 2.44 to 0.44 MB/op. Dense moving evaluation measured 1.22× [1.20–1.26]. Skipping history cost an extra 1–3 ns across the three sizes with unchanged allocation. Separate JFR recordings include startup, two one-second warmups and three one-second measurements in each recording JVM. Array copying led CPU samples for the full prompt, with byte arrays leading sampled allocation weight. Despite less allocation per operation, that fixed-time run saw 78 → 106 collections and 71.0 → 91.5 ms of total pauses. Literal matching led CPU samples for moving evaluation and mixed restore. Moving evaluation still allocated excerpts and byte arrays, with 47 → 48 collections and 78.0 → 73.1 ms of pauses. On mixed restore the leading sampled allocation changed from transcripts to map entries. Collections fell from 9 to 3 and total pauses from 17.2 to 5.3 ms. These short recordings include different counts of operations.

```sh
git worktree add --detach reports/local/turn-order-base 257f1634d5e9d34e0a7260e0addccbd2e97c6b1e
(cd reports/local/turn-order-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for key in window-prompt window-eval window-restore; do
  python3 scripts/paired_workload.py "reports/local/$key.json" --base reports/local/turn-order-base --collect "$key"
  python3 scripts/paired_workload.py "reports/performance-audit/$key-2027-01-01/paired.json"
done
```

## Rolling speech duration with overlaps

`WindowIntervalProbe` appends one final transcript and evaluates a moving window of two alternating speakers with one prohibited phrase that never occurs. Starts normally advance by 10 ms. The reversed control swaps adjacent pairs of 8 ms turns. Gap, overlap and shared cases use 8, 16 and 26 ms durations. The last case overlaps even within a speaker. Nested input alternates 36 and 4 ms durations, so an end timestamp moves backwards. Each operation checks the score, absence of evidence, retention, evictions, speech, silence, total duration and both speaker unions against closed-form values. Initial window fill and index construction happen before timing.

Baseline `4bdd4d2` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/ordered-intervals-2027-01-01/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `gap-256` | 196.66 [189.48–203.72] | 199.18 [192.85–209.21] | 0.99× [0.98–0.99] | 1037.34 → 1042.67 |
| `overlap-256` | 2372.75 [2299.39–2542.61] | 206.50 [203.83–210.87] | 11.49× [11.33–11.81] | 3457.09 → 1069.34 |
| `shared-256` | 2301.31 [2248.12–2384.53] | 210.35 [207.77–214.32] | 10.94× [10.77–11.09] | 3454.65 → 1109.34 |
| `nested-256` | 2167.57 [2151.28–2182.55] | 212.13 [209.99–218.07] | 10.22× [10.18–10.26] | 3452.36 → 1072.00 |
| `reversed-256` | 4228.10 [3898.26–4317.46] | 4270.71 [4207.86–4302.52] | 0.99× [0.95–1.01] | 6308.03 → 6307.99 |
| `gap-10000` | 204.46 [203.47–205.24] | 212.13 [210.42–218.85] | 0.96× [0.95–0.97] | 1048.00 → 1045.34 |
| `overlap-10000` | 93997.92 [91205.17–97100.62] | 224.39 [217.90–231.66] | 418.96× [408.85–428.72] | 81404.67 → 1080.00 |
| `shared-10000` | 90202.17 [85968.77–96785.34] | 239.26 [236.81–242.64] | 377.09× [359.09–389.51] | 81404.79 → 1112.00 |
| `nested-10000` | 87736.03 [85272.03–91026.21] | 244.10 [238.58–256.80] | 359.61× [347.34–367.96] | 81404.90 → 1074.67 |
| `reversed-10000` | 160978.01 [160553.12–161399.70] | 160188.77 [156739.72–161565.90] | 1.00× [1.00–1.01] | 162791.38 → 162791.50 |

When starts are nondecreasing, each speaker subsequence has the same property. A turn adds only speech beyond the greatest end so far. For each overlapping turn a queue tracks the union of later speech inside its interval. Eviction subtracts only the uncovered time. A stack of enclosing turns has strictly decreasing ends. A new end can close several entries, but each entry is pushed and removed at most once. Both structures are bounded by the retained turn count for each union. Reordered starts restore full union calculation until the last inversion expires. Alternating overlap measured 11.49× [11.33–11.81] at 256 turns and 418.96× [408.85–428.72] at 10000. At 10000 turns, overlap within the same speaker measured 377.09× [359.09–389.51] with 81405 → 1112 B/op. Nested speech measured 359.61× [347.34–367.96] and 81405 → 1075 B/op. The disjoint and reversed controls measured 0.96× [0.95–0.97] and 1.00× [1.00–1.01]. These are processor evaluations after window fill. The disjoint control took 2.5 ns more at 256 turns and 7.7 ns more at 10000. A single append can close up to one window of nested intervals. These measurements do not bound the worst case. Separate full-process JFR recordings of the 10000-turn nested case include startup, two one-second warmups and three one-second measurements in the recording JVM. Hashing and full metric computation led the baseline CPU samples. Map lookups, evaluation and iteration led the candidate. Sampled allocation shifted from object and turn arrays to map nodes and object arrays. The faster run completed more operations in the same time. Collections rose from 15 to 65 and total pauses from 21.8 to 81.0 ms.

```sh
git worktree add --detach reports/local/intervals-base 4bdd4d2bb1208eb6d69c23a8e6f755943e5c96dd
(cd reports/local/intervals-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/intervals.json --base reports/local/intervals-base --collect intervals
python3 scripts/paired_workload.py reports/performance-audit/ordered-intervals-2027-01-01/paired.json
```

## Immutable speaker totals

Both the full union and the moving counter take an immutable snapshot of speaker durations without constructing an intermediate mutable map. The single-speaker and two-speaker cases also avoid an entry array. No earlier report holds mutable counters.

Two direct comparisons use the same candidate server JAR and JMH 1.37 probe JAR with separate baseline JARs. The archives contain source and artifact hashes and every iteration. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, one thread, 512 MiB fixed heap, GC profiler, 204 fresh JVMs with 3 × 500 ms warmup and 5 × 500 ms measurement per process. Time gives mean and range over six fork means per side. Ratios give mean and range over three blocks (ABBA, BAAB, ABBA).

[Changing durations](../reports/performance-audit/speaker-totals-2027-01-01/paired.json) compare `1c54641` (A) with B in 84 JVMs. `SpeakerTotalsProbe` appends a turn with a different duration at each eviction, checking the total and every speaker after each evaluation. Rows give speaker count and window size. Each replacement is 1 to 8 ms long. Starts are 10 ms apart.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `1-256` | 166.70 [164.36–169.04] | 131.15 [127.81–138.92] | 1.27× [1.26–1.28] | 896.00 → 640.00 |
| `2-256` | 196.34 [191.47–202.66] | 162.83 [154.19–167.48] | 1.21× [1.17–1.24] | 1042.67 → 744.00 |
| `8-256` | 331.95 [326.90–343.57] | 275.97 [274.32–277.49] | 1.20× [1.18–1.22] | 1467.59 → 1190.25 |
| `64-256` | 2056.51 [2019.13–2069.24] | 1452.55 [1368.12–1610.72] | 1.42× [1.33–1.47] | 5651.36 → 3991.96 |
| `1-10000` | 176.81 [173.48–180.22] | 134.07 [131.75–135.66] | 1.32× [1.31–1.33] | 912.00 → 640.00 |
| `2-10000` | 210.49 [208.24–212.03] | 158.76 [156.10–160.04] | 1.33× [1.32–1.34] | 1048.00 → 744.00 |
| `16-10000` | 572.07 [565.74–577.49] | 429.89 [424.75–435.30] | 1.33× [1.32–1.34] | 2368.01 → 1880.01 |

The [combined comparison](../reports/performance-audit/combined-intervals-2027-01-01/paired.json) runs `WindowIntervalProbe` on the original disjoint-only baseline `4bdd4d2` and this candidate in 120 JVMs. The fixture sources and baseline artifact match the [overlap measurements](#rolling-speech-duration-with-overlaps). Both accepted and reordered starts are included.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `gap-256` | 194.18 [190.71–199.93] | 161.05 [148.73–167.06] | 1.21× [1.19–1.23] | 1045.34 → 744.00 |
| `overlap-256` | 2335.39 [2226.49–2573.93] | 172.27 [170.68–174.52] | 13.55× [13.20–13.99] | 3451.81 → 776.00 |
| `shared-256` | 2368.67 [2285.97–2558.12] | 177.80 [175.85–180.85] | 13.32× [12.88–13.91] | 3457.08 → 808.00 |
| `nested-256` | 2177.20 [2158.63–2193.97] | 176.91 [176.21–178.67] | 12.31× [12.27–12.34] | 3457.63 → 776.00 |
| `reversed-256` | 4210.36 [4116.88–4312.19] | 4116.27 [3923.15–4236.51] | 1.02× [1.00–1.05] | 6307.99 → 6004.05 |
| `gap-10000` | 206.73 [202.57–209.89] | 165.35 [157.21–171.96] | 1.25× [1.23–1.27] | 1048.00 → 744.00 |
| `overlap-10000` | 92826.54 [86874.71–95798.89] | 162.78 [157.92–165.48] | 570.17× [557.06–579.66] | 81404.66 → 776.00 |
| `shared-10000` | 91732.11 [85710.17–99955.92] | 189.03 [183.23–200.36] | 485.55× [471.09–510.03] | 81404.74 → 808.00 |
| `nested-10000` | 88553.96 [85954.67–93587.68] | 187.66 [175.80–201.96] | 471.91× [463.47–477.42] | 81404.88 → 776.00 |
| `reversed-10000` | 160649.72 [155148.01–163920.75] | 161584.44 [159439.86–164604.39] | 0.99× [0.98–1.01] | 162791.08 → 162502.91 |

At 256 turns with changing durations, two speakers measured 1.21× [1.17–1.24] with 1043 → 744 B/op, and 64 speakers measured 1.42× [1.33–1.47]. Relative to the disjoint-only baseline, the 10000-turn gap control measured 1.25× [1.23–1.27] with 1048 → 744 B/op, and nested turns measured 471.91× [463.47–477.42].

Across all three blocks the ordered gap control recovers the earlier slowdown. Reordered input still sorts the retained turns. At 10000 turns the observed mean is 0.6% slower, with a ratio range crossing parity. These measurements cover a final transcript, its evaluation and checks in one session. They exclude transport and model work.

Separate full-process JFR runs include startup, two 1 s warmups and three 1 s measurements. In `2-10000` the hottest sampled CPU leaf was window insertion on both sides. Leading allocation weights moved from evaluation frames to object arrays. Collections went from 72 to 68 and summed pauses from 78.7 to 74.7 ms. In `gap-10000` the leading CPU leaf changed from hash iteration to list copying and leading allocations from byte arrays to object arrays. Collections went from 72 to 70 and pauses from 77.2 to 77.6 ms. These weighted samples identify where to look. The per-operation allocation comparison comes from JMH.

```sh
git worktree add --detach reports/local/speaker-base 1c54641f9339a695540556b653bae74019e00250
git worktree add --detach reports/local/disjoint-base 4bdd4d2bb1208eb6d69c23a8e6f755943e5c96dd
for w in speaker disjoint; do
  (cd "reports/local/$w-base" && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
done
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/speakers.json --base reports/local/speaker-base --collect speaker-totals
python3 scripts/paired_workload.py reports/local/combined.json --base reports/local/disjoint-base --collect intervals
for d in speaker-totals combined-intervals; do
  python3 scripts/paired_workload.py "reports/performance-audit/$d-2027-01-01/paired.json"
done
```

## Repeated evaluation reports

`EvaluationProbe` preloads alternating speakers, then either appends one new final transcript with eviction or repeats a boundary over the same input. The standard cases use three built-in rules. The dense case has eight matching phrases. The wide cases have one required phrase, 64 absent prohibited phrases and a question ratio. Every operation checks the boundary, scores, first eight evidence items per match, speaker durations, total speech and silence, window size and eviction count. The wide cases also check every rule ID in order. Results cover warmed computation including checks. They exclude encoding, transport and first index construction.

Baseline `878b6d0` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/evaluation-reports-2027-01-01/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `turn-256` | 1010.69 [977.15–1032.00] | 755.14 [726.82–834.95] | 1.34× [1.30–1.36] | 3834.68 → 2133.34 |
| `turn-10000` | 1212.06 [1187.39–1252.72] | 939.86 [869.50–987.51] | 1.29× [1.24–1.32] | 3841.35 → 2150.68 |
| `dense-10000` | 3593.73 [3446.69–3759.96] | 2849.64 [2743.66–2980.79] | 1.26× [1.22–1.28] | 12631.97 → 6488.95 |
| `repeat-10000` | 936.92 [913.32–988.21] | 67.16 [66.95–67.54] | 13.95× [13.66–14.30] | 3634.68 → 0.00 |
| `wide-256` | 3587.76 [3551.45–3632.24] | 2273.38 [2263.55–2284.75] | 1.58× [1.56–1.58] | 14640.95 → 2869.09 |
| `wide-10000` | 3802.49 [3737.42–3868.10] | 2426.75 [2397.65–2458.17] | 1.57× [1.55–1.58] | 14640.53 → 2888.70 |
| `repeat-wide-256` | 2641.66 [2526.14–3174.88] | 370.52 [367.37–375.51] | 7.13× [6.82–7.69] | 14437.36 → 0.00 |
| `repeat-wide-10000` | 2552.43 [2493.20–2753.99] | 364.33 [363.00–365.69] | 7.01× [6.89–7.22] | 14432.03 → 0.00 |

Only the bounded built-in turn evaluator shares the latest immutable report. The next new commit or successful restore invalidates it. A rule with no hits may reuse one empty-evidence result with the same selected speaker count. This holds at most one additional report plus one such result per supported rule. No history of older reports is retained. Custom rules always run. After each new transcript, three rules measured 1.34× [1.30–1.36] at 256 turns and 1.29× [1.24–1.32] at 10000. Eight dense rules measured 1.26× [1.22–1.28]. With 66 rules the moving cases measured 1.58× [1.56–1.58] and 1.57× [1.55–1.58]. Allocation for the larger one was 14641 → 2889 B/op. Without new input, three rules at 10000 turns measured 13.95× [13.66–14.30]. The 66-rule repeats measured 7.13× [6.82–7.69] and 7.01× [6.89–7.22], with 14432 → 0 B/op at 10000 turns. Repeated reports still run every correctness check in the measured loop. Their remaining normalized allocation rounds to 0.00 B/op. Separate full-process JFR runs for `wide-10000` included startup, two 1 s warmups and three 1 s measurements. The most sampled CPU leaf shifted from the ASCII scanner (123 samples) to bit set length maintenance (111). Strings and byte arrays led allocation weights in A, object arrays and immutable lists in B. GC fell from 59 to 19 collections with 84.0 → 31.9 ms of summed pauses. Profile weights include startup and depend on operations completed. Use the table for normalized allocation.

```sh
git worktree add --detach reports/local/reports-base 878b6d00a7093b6efc102490b2cd2c410409efb7
(cd reports/local/reports-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/reports.json --base reports/local/reports-base --collect reports
python3 scripts/paired_workload.py reports/performance-audit/evaluation-reports-2027-01-01/paired.json
```

## Evidence in a moving window

`EvaluationProbe` adds a final transcript to a full alternating window, evicts one turn and requests an evaluation. Each operation checks scores, speaker metrics, order, the earliest eight matching citations and their complete fields, plus the turn boundary. The ordinary cases use three built-ins. Dense cases have eight matching phrases. The excerpt cases add 4096 characters before each target sentence, requiring clipped quotes with a 60-character lead-in. The wide cases use 66 rules including 64 absent phrases. The repeat control has no input change. All comparisons exclude transport and initial indexing.

Baseline `05f3c75` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/moving-excerpts-2027-01-01/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `turn-256` | 816.47 [759.18–876.41] | 437.81 [408.48–468.08] | 1.87× [1.69–2.11] | 2144.01 → 903.34 |
| `turn-10000` | 997.72 [924.74–1063.31] | 483.82 [471.95–498.55] | 2.06× [2.03–2.10] | 2164.01 → 917.01 |
| `dense-256` | 2796.04 [2756.30–2840.65] | 1139.10 [1107.69–1176.96] | 2.45× [2.44–2.47] | 6483.77 → 1952.01 |
| `dense-10000` | 2922.09 [2852.21–2956.60] | 1149.60 [1074.51–1225.16] | 2.55× [2.44–2.63] | 6483.42 → 1969.35 |
| `wide-256` | 2409.99 [2370.39–2460.21] | 2131.35 [2111.21–2147.20] | 1.13× [1.12–1.15] | 2868.80 → 1623.65 |
| `wide-10000` | 2556.47 [2486.51–2670.16] | 2300.88 [2266.21–2331.47] | 1.11× [1.09–1.13] | 2874.97 → 1623.19 |
| `excerpt-256` | 31453.94 [31074.17–31830.48] | 5400.63 [5276.25–5552.67] | 5.82× [5.80–5.86] | 29162.91 → 3360.07 |
| `excerpt-10000` | 32611.18 [31574.48–33472.37] | 5356.22 [5224.89–5452.93] | 6.09× [6.03–6.12] | 29138.46 → 3360.06 |
| `repeat-wide-256` | 467.26 [463.56–470.09] | 469.12 [463.16–474.30] | 1.00× [0.99–1.00] | 0.01 → 0.01 |

Each indexed rule keeps at most eight immutable excerpts in commit order. When their source leaves the bounded window, the rule drops the corresponding reference immediately. It resumes after the last surviving slot when a report needs more evidence. Replacement or closure drops the index. The rule can also reuse its last immutable result if the evidence and required counts are unchanged. At 256 and 10000 turns the three-rule case measured 1.87× [1.69–2.11] and 2.06× [2.03–2.10]. Dense matches measured 2.45× [2.44–2.47] and 2.55× [2.44–2.63] with 6484 → 1952 B/op in the smaller window. Long quotes measured 5.82× [5.80–5.86] and 6.09× [6.03–6.12], allocating 29138 → 3360 B/op at 10000 turns. The wide cases measured 1.13× [1.12–1.15] and 1.11× [1.09–1.13]. The unchanged control measured 1.00× [0.99–1.00]. The largest mean increase was 0.4% for `repeat-wide-256`. Separate full-process JFR recordings for `excerpt-256` included startup, two 1 s warmups and three 1 s measurements. The ASCII suffix comparison led CPU leaf samples on both sides (331 → 247), followed by the result oracle (10 → 52). Byte arrays led allocation weights in A, strings in B. GC went from 16 collections and 18.7 ms of pauses to 11 and 13.5 ms. Use the JMH table to compare per-operation allocation because the faster fork completed more turns.

```sh
git worktree add --detach reports/local/excerpts-base 05f3c758b398f08c31d1b1bb08364fd8569cf344
(cd reports/local/excerpts-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/excerpts.json --base reports/local/excerpts-base --collect excerpts
python3 scripts/paired_workload.py reports/performance-audit/moving-excerpts-2027-01-01/paired.json
```

## First and later policy evaluations

With `evaluateOnTurnEnd` and only the supported built-in rules, the evaluator can stop each search after eight excerpts. It remembers the length of the examined prefix and moves it back by the number of evictions since the last report, capped at the window size. A separate question count covers every retained turn by the target, including matches beyond those eight. Old excerpts leave at eviction. Each rule needs fixed state plus the bounded excerpts. Eligible sessions use this path on the first report. Custom rules continue to receive full snapshots.

Baseline `0c4c6f4` (A) and candidate (B) use the same [first fixture](../reports/performance-audit/first-boundaries-2027-01-01/paired.json) and [second fixture](../reports/performance-audit/later-boundaries-2027-01-01/paired.json) on separate server JARs. Both archives include all iterations and SHA-256 hashes for sources and artifacts. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, JMH 1.37, 512 MiB fixed heap and one caller with GC profiling. Each JVM runs 3 × 500 ms warmup, then 5 × 500 ms measurement. The sixth iteration with teardown is archived separately for fixtures that own workers. Times show the mean and range of six JVM means per side. A/B reports the mean and range of three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `one-live-256` | 454.26 [446.60–460.38] | 428.72 [409.13–446.90] | 1.06× [1.03–1.09] | 2240.01 → 2160.01 |
| `one-turn-256` | 22849.02 [20354.74–32322.45] | 20742.07 [20199.70–21908.66] | 1.10× [1.00–1.28] | 64438.91 → 62464.24 |
| `one-turn-10000` | 847318.51 [822825.56–858130.54] | 855959.70 [789187.61–889601.13] | 0.99× [0.95–1.02] | 2400027.49 → 2320040.94 |
| `one-dense-10000` | 639124.60 [596010.46–728599.38] | 647173.67 [592250.04–685133.48] | 0.99× [0.92–1.06] | 2403888.42 → 2324351.41 |
| `one-wide-10000` | 7589551.96 [7558706.65–7617834.90] | 8261249.20 [8237199.94–8297335.76] | 0.92× [0.92–0.92] | 2413472.95 → 2334232.54 |
| `one-excerpt-10000` | 636620.79 [630278.91–647718.27] | 717841.31 [633895.69–854738.62] | 0.89× [0.84–0.98] | 2426543.53 → 2347016.36 |
| `two-live-256` | 1073.99 [981.39–1171.87] | 650.95 [643.04–661.65] | 1.65× [1.56–1.72] | 4589.35 → 2849.34 |
| `two-turn-256` | 33964.73 [33395.92–35072.08] | 20463.44 [20065.41–20637.92] | 1.66× [1.63–1.68] | 67960.40 → 63088.24 |
| `two-turn-10000` | 1279678.50 [1238788.83–1308783.20] | 908590.42 [843453.67–979194.08] | 1.41× [1.35–1.47] | 2411829.66 → 2320633.31 |
| `two-dense-10000` | 1779073.73 [1724299.68–1804567.75] | 642137.75 [606573.77–709245.27] | 2.77× [2.64–2.85] | 2445668.79 → 2324999.55 |
| `two-wide-10000` | 15928204.77 [15839695.13–16008589.91] | 8261319.99 [8193975.76–8322685.92] | 1.93× [1.92–1.94] | 2442561.80 → 2335680.36 |
| `two-excerpt-10000` | 16962020.86 [16676643.01–17164949.44] | 746720.66 [618535.27–856374.68] | 22.96× [20.06–25.84] | 2491424.47 → 2347666.94 |

`EvaluationProbe` runs on a warmed JVM. Each `one` or `two` operation includes a fresh evaluator, all commits, the first one or two reports with a new transcript per report, the output checks and close. Rules are prebuilt. `live` starts empty with capacity 256. Other cases also fill the entire window before adding new turns. `turn` has a required phrase, a prohibited phrase and a question ratio. `wide` has 64 absent prohibited phrases. `dense` and `excerpt` have eight frequent required phrases. The latter adds 4096 prefix characters to every target utterance. A single fresh turn measured 1.06× [1.03–1.09] with 2240 → 2160 B/op, and two measured 1.65× [1.56–1.72]. Two reports including prefill measured 1.93× [1.92–1.94] for the wide policy and 22.96× [20.06–25.84] for longer transcripts with 2433 → 2293 KiB/op. The largest mean increase was 12.8% in `one-excerpt-10000`. The next table measures steady operation after prefill.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `turn-256` | 440.91 [410.55–478.26] | 394.89 [377.42–441.29] | 1.12× [1.08–1.15] | 898.01 → 887.34 |
| `turn-10000` | 540.47 [483.13–583.39] | 464.89 [447.15–481.71] | 1.16× [1.10–1.27] | 931.01 → 914.01 |
| `dense-256` | 1172.62 [1135.00–1194.46] | 885.40 [862.96–925.94] | 1.32× [1.30–1.35] | 1973.35 → 1957.34 |
| `dense-10000` | 1155.28 [1082.51–1280.28] | 980.27 [939.02–1077.98] | 1.18× [1.10–1.25] | 1978.68 → 1962.68 |
| `wide-256` | 2245.80 [2118.40–2435.37] | 2105.69 [2027.07–2391.25] | 1.07× [1.02–1.12] | 1649.95 → 1634.44 |
| `wide-10000` | 2277.00 [2246.74–2316.75] | 2108.61 [2061.07–2224.51] | 1.08× [1.06–1.10] | 1623.25 → 1637.84 |
| `excerpt-256` | 5433.55 [5371.06–5633.95] | 3527.34 [3505.06–3554.40] | 1.54× [1.53–1.56] | 3386.39 → 3388.80 |
| `excerpt-10000` | 5591.52 [5300.43–6602.20] | 3613.98 [3575.46–3658.60] | 1.55× [1.48–1.66] | 3360.07 → 3361.35 |
| `repeat-wide-256` | 455.20 [454.32–456.17] | 455.63 [453.87–461.19] | 1.00× [0.99–1.00] | 0.01 → 0.01 |

The steady cases include one new transcript and eviction per operation except `repeat-wide-256`, which repeats an unchanged boundary. The ordinary 256-turn case measured 1.12× [1.08–1.15], the 10000-turn wide case 1.08× [1.06–1.10] and long excerpts at 10000 turns 1.55× [1.48–1.66]. The largest mean increase was 0.1% in `repeat-wide-256`. Both groups exclude WebSocket transport and model calls.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `two-excerpt-10000` | A | `LiteralSearch$Ascii.applyAsInt` (356) | `Frame$Transcript` | 4 | 6.61 |
| `two-excerpt-10000` | B | `ConversationWindow.add` (137) | `HashMap$Node` | 43 | 54.17 |
| `wide-10000` | A | `String.startsWith` (96) | `Object[]` | 13 | 23.74 |
| `wide-10000` | B | `RollingEvaluation$Matches.evaluate` (102) | `Object[]` | 13 | 24.64 |

```sh
git worktree add --detach reports/local/policy-start-base 0c4c6f448b1d5b6dcbd1b0498205c6156e930f71
(cd reports/local/policy-start-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for key in policy-start policy-next; do
  python3 scripts/paired_workload.py "reports/local/$key.json" --base reports/local/policy-start-base --collect "$key"
done
python3 scripts/paired_workload.py reports/performance-audit/first-boundaries-2027-01-01/paired.json
python3 scripts/paired_workload.py reports/performance-audit/later-boundaries-2027-01-01/paired.json
```

## First reports with many phrases

The first report can share a temporary 8 KiB table across eligible phrase rules. Each entry holds a mask over at most 64 turns of the target speaker in a block. Intersecting adjacent character pairs across up to 16 supported code units rules out impossible turns. The two leading units must be ASCII or basic Chinese ideographs. The filter preserves simple case equivalents and verifies every candidate with the original scanner, including hash collisions. It stops indexing when fewer than 16 phrase searches remain. The ordinary evidence cursor resumes after the eighth hit. The question ratio keeps its complete count. END-only evaluators keep neither the table nor a persistent index. Custom rules use the full snapshot.

Baseline `a697f22` (A) and candidate (B) use the same [first fixture](../reports/performance-audit/wide-policy-start-2027-01-01/paired.json) and [second fixture](../reports/performance-audit/wide-policy-next-2027-01-01/paired.json) on separate server JARs. Both archives include all iterations and SHA-256 hashes for sources and artifacts. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, JMH 1.37, 512 MiB fixed heap and one caller with GC profiling. Each JVM runs 3 × 500 ms warmup, then 5 × 500 ms measurement. The sixth iteration with teardown is archived separately for fixtures that own workers. Times show the mean and range of six JVM means per side. A/B reports the mean and range of three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `sparse-8-256` | 35358.58 [34958.67–35800.30] | 35543.98 [34606.33–36087.06] | 0.99× [0.98–1.01] | 37424.42 → 37424.42 |
| `sparse-16-256` | 71874.92 [69697.30–72759.50] | 27732.82 [27592.39–28070.81] | 2.59× [2.56–2.62] | 39256.84 → 47968.33 |
| `sparse-64-256` | 475328.75 [465946.94–485657.65] | 33005.74 [32482.46–34676.14] | 14.41× [14.00–14.75] | 50412.69 → 60408.39 |
| `sparse-64-10000` | 19437422.77 [19088285.18–19675473.76] | 1147781.63 [1143131.34–1155656.09] | 16.93× [16.84–17.06] | 1216935.63 → 1226613.43 |
| `rare-64-10000` | 19857272.67 [19479701.03–20259056.17] | 1301165.97 [1291210.20–1314590.85] | 15.26× [15.08–15.51] | 1364389.89 → 1374167.28 |
| `dense-64-10000` | 865959.98 [836955.49–952276.34] | 906711.04 [883664.49–922288.83] | 0.96× [0.92–1.00] | 1580242.15 → 1590290.64 |
| `short-64-10000` | 8962928.32 [8545455.28–9151782.44] | 1110394.47 [1106699.21–1117074.24] | 8.07× [7.94–8.20] | 1215809.20 → 1225645.02 |
| `cjk-64-10000` | 4317235.50 [4288055.11–4337711.59] | 751158.97 [731640.77–812370.27] | 5.75× [5.59–5.84] | 1217580.35 → 1227518.35 |
| `mixed-64-10000` | 38306423.14 [37711193.47–39909974.55] | 1829525.41 [1819066.09–1835806.08] | 20.94× [20.69–21.18] | 1219442.04 → 1228944.60 |
| `long-64-256` | 11191709.92 [10902325.52–11430021.48] | 2066483.56 [2064148.14–2068466.39] | 5.42× [5.40–5.43] | 54999.22 → 64801.52 |
| `twice-64-10000` | 19246928.97 [18807585.59–19644511.43] | 1141147.64 [1128447.10–1170744.63] | 16.87× [16.70–16.98] | 1219379.68 → 1228898.10 |
| `pairs-64-10000` | 5863125.16 [5838266.08–5900003.87] | 799394.99 [762104.04–832674.72] | 7.34× [7.06–7.65] | 1216597.79 → 1226481.17 |
| `numbered-64-10000` | 34269312.69 [33654884.92–35802789.44] | 797214.32 [750511.18–829010.46] | 43.01× [41.46–44.49] | 1231778.65 → 1230072.82 |
| `frequent-64-10000` | 559802.17 [552061.75–572090.13] | 569650.17 [564810.41–582372.19] | 0.98× [0.98–0.98] | 1252730.30 → 1262780.79 |
| `end-64-256` | 454047.74 [450067.87–457891.19] | 33371.23 [32636.56–34576.89] | 13.61× [13.51–13.74] | 50491.49 → 60408.39 |
| `end-64-10000` | 19127880.01 [18695801.87–19725421.80] | 1155572.32 [1152383.24–1160566.95] | 16.55× [16.44–16.66] | 1255988.87 → 1226613.56 |

`WidePolicyProbe` measures evaluator creation, all transcript commits, the first report and closure. `twice` adds an eviction and second report. `end` uses only the final boundary. We prebuild transcripts and rules, then check every timed report against a full snapshot with independent per-rule calls, including all excerpts. The numbers in the case name give phrase count and history length. An order check and question ratio are additional. `pairs` covers two-character Chinese literals, `numbered` mixes Chinese and ASCII, `frequent` repeatedly hits the same Chinese phrase, `long` adds 8000 leading characters, and `mixed` includes multilingual content and changing numbers. The second table uses the existing `EvaluationProbe` fixtures for new and already active sessions.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `one-live-256` | 424.61 [410.90–450.84] | 415.00 [402.51–434.94] | 1.02× [1.00–1.05] | 2160.00 → 2160.00 |
| `one-turn-256` | 20843.40 [20401.06–22188.35] | 20648.30 [20210.80–22118.01] | 1.01× [1.01–1.01] | 62464.25 → 62464.24 |
| `one-wide-10000` | 8292853.14 [8190024.30–8384458.81] | 1012846.03 [1005012.18–1017480.20] | 8.19× [8.16–8.23] | 2334232.83 → 2344099.91 |
| `two-wide-10000` | 8303606.52 [8209052.10–8339619.73] | 1106313.70 [1078420.53–1122151.96] | 7.51× [7.41–7.61] | 2335683.41 → 2345474.11 |
| `wide-256` | 2153.84 [2036.63–2400.71] | 2140.09 [2098.17–2223.20] | 1.01× [0.96–1.04] | 1639.55 → 1634.16 |
| `wide-10000` | 2117.38 [2067.02–2273.51] | 2108.20 [2090.24–2126.74] | 1.00× [0.98–1.04] | 1635.80 → 1623.90 |

With 64 sparse phrases the first 256-turn and 10000-turn reports measured 14.41× [14.00–14.75] and 16.93× [16.84–17.06]. The latter allocated 1188 → 1198 KiB/op. At 10000 turns the numbered Chinese literals measured 43.01× [41.46–44.49], the dense case 0.96× [0.92–1.00], and the end-only case 16.55× [16.44–16.66]. The moving 10000-turn case measured 1.00× [0.98–1.04]. No network or model time is included. For the first wide report including transcript construction, mean time fell from 8.293 to 1.013 ms (8.19× [8.16–8.23]). Mixed text with prebuilt transcripts measured 20.94× [20.69–21.18]. Short searches which already fill their eight excerpts pay for the filter. Dense and frequent hits took 4.7% and 1.8% more time. At 256 turns, 64 sparse phrases allocated about 10 KB more for a fresh evaluation. The eight-phrase control incurred no extra allocation. CPU samples on the numbered case shifted away from case folding toward string checks, window insertion and candidate collection. The trial holds only synthetic text.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `numbered-64-10000` | A | `CharacterData00.getProperties` (127) | `Turn` | 2 | 4.21 |
| `numbered-64-10000` | B | `String.checkIndex` (84) | `Turn` | 24 | 30.22 |
| `wide-10000` | A | `RollingEvaluation$Matches.evaluate` (108) | `Object[]` | 13 | 23.85 |
| `wide-10000` | B | `RollingEvaluation$Matches.evaluate` (101) | `Object[]` | 13 | 24.47 |

```sh
git worktree add --detach reports/local/wide-start-base a697f227b66bf0bad8d9eb9ac22bf193da8c3710
(cd reports/local/wide-start-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for key in wide-start wide-next; do
  python3 scripts/paired_workload.py "reports/local/$key.json" --base reports/local/wide-start-base --collect "$key"
done
python3 scripts/paired_workload.py reports/performance-audit/wide-policy-start-2027-01-01/paired.json
python3 scripts/paired_workload.py reports/performance-audit/wide-policy-next-2027-01-01/paired.json
```

## Body timer and reader ordering

A fixed deadline closes the subscription even if the consumer is between reads. Previously a later read could only see a closed stream. The first close now records whether the alarm fired. When it did, the reader checks its own clocks and reports the earliest applicable expiry. An ordinary close remains closed. The scheduler never reads the mutable content clock, and no extra timer is scheduled.

`TimerRaceTest` waits for two real deadlines against loopback HTTP replies. One request only has a one-second body limit. Another has a 200 ms chat content limit as well. On the baseline the former lost the deadline reason and the latter lost its `HttpTimeoutException`. Tests also check an explicit close and the first byte of the next response.

The table covers successful `ProviderDeadlineProbe` exchanges including the synthetic HTTP peer. It checks each delta, PCM and turn boundary. Chat enables a 5 s content limit. The idle case also enables a 5 s body idle limit. A sixth iteration with teardown is archived separately. These timings exclude the timeout wait, WebSocket transport and model calls.

Baseline `d985547` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/timer-close-2027-01-01/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `chat-1` | 129779.53 [124595.78–136920.79] | 128729.63 [123641.87–134691.65] | 1.01× [0.99–1.03] | 80897.76 → 80754.03 |
| `chat-128` | 177667.95 [174831.04–180841.22] | 176972.26 [170695.07–180899.39] | 1.00× [0.98–1.02] | 191522.16 → 191357.14 |
| `chat-128-idle` | 176691.88 [169515.46–179945.51] | 175876.72 [171803.45–177857.95] | 1.00× [0.99–1.01] | 191362.59 → 191484.17 |
| `chat-128-comments` | 225453.84 [222690.67–235259.59] | 225417.81 [222733.28–228970.72] | 1.00× [0.99–1.02] | 292664.26 → 292593.45 |
| `chat-1024` | 582333.24 [573869.25–592946.24] | 580510.09 [572274.66–586945.84] | 1.00× [1.00–1.01] | 979896.96 → 979872.59 |
| `speech-640` | 128949.86 [126902.64–131402.03] | 124430.35 [120587.26–129945.63] | 1.04× [1.02–1.05] | 51200.28 → 51016.32 |

With 1, 128 and 1024 deltas the ratios were 1.01× [0.99–1.03], 1.00× [0.98–1.02] and 1.00× [1.00–1.01]. Adding a heartbeat and an empty delta before each of 128 real deltas measured 1.00× [0.99–1.02], allocating 286 → 286 KiB/op. Speech at 640 bytes measured 1.04× [1.02–1.05].

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `chat-128-comments` | A | `ParserMinimalBase._updateToken` (9) | `JsonReadContext` | 20 | 39.65 |
| `chat-128-comments` | B | `UTF_8$Decoder.decodeArrayLoop` (9) | `JsonReadContext` | 19 | 40.36 |

```sh
git worktree add --detach reports/local/timer-close-base d9855471f5e39c26c0f487588c5ac1263fbf5e4e
(cd reports/local/timer-close-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/timer-close.json --base reports/local/timer-close-base --collect timer-close
python3 scripts/paired_workload.py reports/performance-audit/timer-close-2027-01-01/paired.json
```

## Committing final transcripts

`TurnCommitProbe` prepares immutable final transcripts outside measurement. Each `fill` operation creates a window and inserts the indicated number of turns. `reset` clears and refills the same full window. `cycle` times one commit and eviction, `duplicate` replays one retained ID and `equalhash` replaces one turn with distinct strings sharing one hash. `revised` uses distinct strings with revised confidence and revision. `paired` commits a new turn followed by its revised replay in one operation. Every add checks its return value. Teardown compares every retained turn in FIFO order, replays each and checks total evictions. A single `putIfAbsent` normally reserves a new ID. The first version of that change allocated an extra temporary turn on repeated submissions in a small window. After a replay, the index now checks for another before allocating. After one new commit it probes only the latest turn, covering immediate retries. An unsuccessful probe always falls back to the same ID and fact checks. The hint retains no transcript and clears on reset or restore. At the eviction counter limit, a full window still accepts a replay and rejects conflicts and new IDs before mutation.

Baseline `907c66e` (A) and candidate (B) use the same [first fixture](../reports/performance-audit/turn-commit-2027-01-01/paired.json) and [second fixture](../reports/performance-audit/turn-preload-2027-01-01/paired.json) on separate server JARs. Both archives include all iterations and SHA-256 hashes for sources and artifacts. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, JMH 1.37, 512 MiB fixed heap and one caller with GC profiling. Each JVM runs 3 × 500 ms warmup, then 5 × 500 ms measurement. The sixth iteration with teardown is archived separately for fixtures that own workers. Times show the mean and range of six JVM means per side. A/B reports the mean and range of three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `fill-1` | 25.81 [24.63–26.72] | 25.16 [24.52–26.12] | 1.03× [1.00–1.04] | 352.01 → 360.01 |
| `fill-8` | 131.85 [124.41–141.14] | 121.69 [120.28–123.35] | 1.08× [1.05–1.13] | 1024.06 → 1032.05 |
| `fill-256` | 4945.22 [4849.33–5341.44] | 4626.83 [4604.62–4681.40] | 1.07× [1.04–1.11] | 30866.21 → 30874.03 |
| `fill-10000` | 225735.09 [215476.87–242350.58] | 204949.93 [202401.91–210849.23] | 1.10× [1.04–1.19] | 1197142.84 → 1197079.90 |
| `cycle-256` | 23.05 [22.89–23.14] | 22.43 [22.27–22.76] | 1.03× [1.02–1.03] | 96.01 → 96.01 |
| `cycle-10000` | 30.84 [30.17–31.63] | 28.81 [26.11–30.38] | 1.07× [1.04–1.12] | 96.03 → 96.02 |
| `duplicate-8` | 10.13 [10.07–10.18] | 7.04 [7.03–7.05] | 1.44× [1.44–1.44] | 0.00 → 0.00 |
| `duplicate-256` | 10.45 [10.29–10.55] | 7.48 [7.31–7.52] | 1.40× [1.38–1.41] | 0.00 → 0.00 |
| `duplicate-10000` | 16.98 [16.51–17.62] | 11.17 [10.71–11.57] | 1.52× [1.48–1.58] | 64.02 → 0.01 |
| `revised-256` | 18.62 [18.19–18.90] | 14.91 [14.77–15.03] | 1.25× [1.23–1.26] | 0.01 → 0.01 |
| `revised-10000` | 24.31 [24.08–24.82] | 17.71 [17.47–17.88] | 1.37× [1.36–1.39] | 64.02 → 0.01 |
| `paired-256` | 45.30 [44.95–45.55] | 45.46 [44.70–46.36] | 1.00× [0.99–1.01] | 160.02 → 96.02 |
| `paired-10000` | 54.02 [53.22–55.03] | 52.78 [49.53–57.91] | 1.02× [0.99–1.06] | 160.05 → 96.04 |
| `equalhash-256` | 261.04 [255.99–267.27] | 183.39 [181.18–184.59] | 1.42× [1.41–1.44] | 120.12 → 120.08 |
| `equalhash-10000` | 563.93 [548.58–575.85] | 432.51 [398.44–454.53] | 1.30× [1.26–1.33] | 120.58 → 120.34 |
| `reset-256` | 4169.23 [4010.51–4403.78] | 3853.85 [3801.78–3870.46] | 1.08× [1.05–1.11] | 24577.87 → 24577.69 |
| `reset-10000` | 169730.12 [165257.43–187725.63] | 158783.68 [157323.99–161361.22] | 1.07× [1.04–1.11] | 960162.46 → 960111.77 |

One turn measured 1.03× [1.00–1.04]. Filling a window of 10000 measured 1.10× [1.04–1.19] with 1169 → 1169 KiB/op. At that capacity, reset and refill measured 1.07× [1.04–1.11], a new commit with eviction 1.07× [1.04–1.12], a duplicate 1.52× [1.48–1.58] and equal hashes 1.30× [1.26–1.33]. The next table uses `EvaluationProbe`. It measures new evaluators including transcript construction, all commits, one or two verified reports and close. `live` starts empty. Other cases fill the window before adding one new transcript for each report.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `one-live-256` | 408.46 [404.14–414.55] | 403.92 [396.52–418.14] | 1.01× [0.99–1.02] | 2160.00 → 2168.00 |
| `one-turn-256` | 20516.11 [19954.45–21868.80] | 18594.99 [18349.48–18879.57] | 1.10× [1.08–1.13] | 62464.24 → 62480.22 |
| `one-turn-10000` | 872848.75 [848628.52–895256.78] | 765311.36 [753627.60–803713.74] | 1.14× [1.11–1.18] | 2320043.31 → 2320037.94 |
| `one-excerpt-10000` | 743362.62 [633316.54–843976.57] | 583314.37 [580715.26–585326.48] | 1.27× [1.11–1.45] | 2347020.54 → 2347007.97 |
| `two-excerpt-10000` | 730186.95 [644989.87–850591.03] | 618585.26 [592946.32–679227.53] | 1.18× [1.08–1.31] | 2347665.52 → 2347661.31 |
| `one-wide-10000` | 1015554.46 [987966.38–1028349.53] | 942648.38 [909816.68–1067365.19] | 1.08× [1.02–1.12] | 2344099.96 → 2344107.10 |

Including 10000 longer transcripts the first report measured 1.27× [1.11–1.45]. To check the earlier regression directly, the [third run](../reports/performance-audit/preload-total-2027-01-01/paired.json) loads the same candidate against `0c4c6f4`, before the evidence cursor and the wide phrase scan changed. Its six cases use the same settings and fixture as the second table. All timings exclude network and provider calls.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `one-live-256` | 427.86 [403.28–457.01] | 405.21 [398.57–431.39] | 1.06× [0.97–1.12] | 2144.01 → 2168.00 |
| `one-turn-256` | 20566.52 [19439.58–21923.36] | 18634.24 [18321.64–19030.35] | 1.10× [1.09–1.13] | 64477.58 → 62472.22 |
| `one-turn-10000` | 850381.19 [834862.10–875881.35] | 765844.24 [758190.60–789272.83] | 1.11× [1.09–1.13] | 2400029.66 → 2320038.20 |
| `one-excerpt-10000` | 673675.75 [621321.51–841040.07] | 603056.74 [580370.29–652929.72] | 1.12× [1.07–1.21] | 2426546.93 → 2347009.98 |
| `two-excerpt-10000` | 17276736.58 [16981427.60–17784040.23] | 630739.19 [589789.48–679663.48] | 27.43× [26.24–29.10] | 2491434.49 → 2347663.35 |
| `one-wide-10000` | 7698918.79 [7648842.41–7774919.19] | 920241.54 [909538.68–945438.07] | 8.37× [8.30–8.42] | 2413474.38 → 2344106.83 |

The [fourth run](../reports/performance-audit/turn-shapes-2027-01-01/paired.json) compares the same candidate with `a697f22`, before the candidate filter. `WidePolicyProbe` uses prebuilt transcripts and compares every complete report with a full-snapshot reference. These are the short, sparse and two high-hit cases from the filter experiment.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `sparse-8-256` | 35560.43 [35001.56–36183.77] | 35408.55 [35005.62–36050.96] | 1.00× [1.00–1.01] | 37424.42 → 37432.42 |
| `sparse-64-10000` | 19597790.87 [19234274.99–19925306.09] | 1135092.03 [1125151.44–1155692.05] | 17.27× [17.01–17.53] | 1216936.86 → 1226621.31 |
| `dense-64-10000` | 848646.41 [838678.85–865230.05] | 882596.40 [867816.27–913810.90] | 0.96× [0.95–0.97] | 1580241.96 → 1590298.36 |
| `frequent-64-10000` | 563078.59 [556458.80–571839.76] | 548898.84 [538967.69–567553.56] | 1.03× [1.01–1.05] | 1252729.93 → 1262778.91 |

Repeated and revised replays at 10000 turns both fell from about 64 B/op to below 1 B/op. Immediate retries saved about 64 B per pair, with both timing ranges crossing parity. New windows cost another 8 B for the hint. Across the earlier changes the first long report fell from 674 to 603 µs, two reports measured 27.43× [26.24–29.10] and the wide policy measured 8.37× [8.30–8.42]. The small fresh case varied across blocks. Relative to the version before candidate filtering, frequent hits improved by 1.03× but the dense case still took 4.0% longer and allocated about 10 KiB more. The sparse case at the same size improved by 17.27×. The fill profile shifts from map lookup to insertion. Higher allocation weights and GC counts in some fixed-time profiles include additional completed work. Compare bytes per operation in the tables.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `fill-10000` | A | `HashMap.getNode` (184) | `Turn` | 71 | 66.24 |
| `fill-10000` | B | `HashMap.putVal` (197) | `Turn` | 87 | 80.70 |
| `one-excerpt-10000` | A | `ConversationWindow.add` (181) | `Turn` | 42 | 50.12 |
| `one-excerpt-10000` | B | `HashMap.putVal` (171) | `byte[]` | 61 | 67.60 |
| `one-wide-10000` | A | `PolicyRules$Indexed.evaluate` (267) | `HashMap$Node` | 6 | 10.00 |
| `one-wide-10000` | B | `TurnCandidates.add` (119) | `Frame$Transcript` | 40 | 48.45 |
| `dense-64-10000` | A | `LiteralSearch$Ascii.applyAsInt` (110) | `Turn` | 29 | 40.45 |
| `dense-64-10000` | B | `ImmutableCollections.listCopy` (119) | `Turn` | 27 | 42.55 |

```sh
git worktree add --detach reports/local/turn-commit-base 907c66e614943be159692d5468ae9273bb5154f0
(cd reports/local/turn-commit-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for key in turn-commit turn-preload; do
  python3 scripts/paired_workload.py "reports/local/$key.json" --base reports/local/turn-commit-base --collect "$key"
done
python3 scripts/paired_workload.py reports/performance-audit/turn-commit-2027-01-01/paired.json
python3 scripts/paired_workload.py reports/performance-audit/turn-preload-2027-01-01/paired.json
git worktree add --detach reports/local/preload-total-base 0c4c6f448b1d5b6dcbd1b0498205c6156e930f71
(cd reports/local/preload-total-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
python3 scripts/paired_workload.py reports/local/preload-total.json --base reports/local/preload-total-base --collect preload-total
python3 scripts/paired_workload.py reports/performance-audit/preload-total-2027-01-01/paired.json
git worktree add --detach reports/local/turn-shapes-base a697f227b66bf0bad8d9eb9ac22bf193da8c3710
(cd reports/local/turn-shapes-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
python3 scripts/paired_workload.py reports/local/turn-shapes.json --base reports/local/turn-shapes-base --collect turn-shapes
python3 scripts/paired_workload.py reports/performance-audit/turn-shapes-2027-01-01/paired.json
```

## Shared prefixes in phrase evidence

At 10000 turns the [dense first report](#committing-final-transcripts) was still 4.0% slower than before candidate filtering. The first eight target turns can share a prefix, for example an agent reading a script with different customer details. Compare at most 1024 UTF-16 units per turn within the first 64 positions and trim a trailing high surrogate. If a literal is present, the normal scanner still decides the earliest hit, including earlier case equivalents. Reuse only its position and extract evidence separately. Other rules continue from the start. The next eviction resumes after the eighth target. No transcript or prefix survives in the filter.

The [first comparison](../reports/performance-audit/first-hits-2027-01-01/paired.json) uses `86f0d6b` as the baseline (A) and the [second comparison](../reports/performance-audit/dense-combined-2027-01-01/paired.json) uses `a697f22`. Both use the same candidate JAR (B). The archives include all iterations and SHA-256 hashes for sources and artifacts. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, JMH 1.37, 512 MiB fixed heap and one caller with GC profiling. Each JVM runs 3 × 500 ms warmup, then 5 × 500 ms measurement. The sixth iteration with teardown is archived separately for fixtures that own workers. Times show the mean and range of six JVM means per side. A/B reports the mean and range of three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `sparse-8-256` | 35151.32 [34183.80–35593.07] | 35372.11 [34719.14–36022.89] | 0.99× [0.99–1.00] | 37432.41 → 37432.42 |
| `sparse-16-256` | 27255.11 [26767.69–27487.34] | 27529.06 [27149.79–27740.21] | 0.99× [0.99–0.99] | 47976.32 → 48080.32 |
| `sparse-64-256` | 32159.53 [31740.81–32542.67] | 32363.65 [32103.76–32563.84] | 0.99× [0.99–1.00] | 60416.38 → 60528.38 |
| `sparse-64-10000` | 1117694.67 [1088106.99–1138037.02] | 1108664.72 [1100501.92–1120660.85] | 1.01× [0.99–1.03] | 1226621.11 → 1226732.99 |
| `rare-64-10000` | 1267852.63 [1241155.76–1283496.89] | 1269182.95 [1242918.39–1288432.17] | 1.00× [0.99–1.02] | 1374174.89 → 1374286.89 |
| `dense-64-10000` | 874383.01 [851698.94–918688.76] | 687863.51 [665649.08–726019.57] | 1.27× [1.25–1.30] | 1590298.31 → 1581217.58 |
| `short-64-10000` | 1087213.90 [1065881.43–1094221.61] | 1084729.92 [1071918.10–1110323.83] | 1.00× [1.00–1.01] | 1225652.76 → 1225764.74 |
| `cjk-64-10000` | 759001.12 [721825.80–792194.07] | 775039.60 [718681.19–820000.35] | 0.98× [0.91–1.06] | 1227511.05 → 1227658.00 |
| `mixed-64-10000` | 1811034.18 [1767391.57–1851204.01] | 1793012.50 [1782158.88–1803070.39] | 1.01× [1.00–1.02] | 1228951.95 → 1229065.52 |
| `long-64-256` | 2076112.05 [2072088.65–2085198.58] | 2061981.76 [2040628.00–2095182.34] | 1.01× [1.00–1.01] | 64809.69 → 65871.85 |
| `twice-64-10000` | 1121839.58 [1098925.60–1138192.10] | 1125419.12 [1105394.49–1135314.59] | 1.00× [0.99–1.00] | 1228905.07 → 1229012.56 |
| `pairs-64-10000` | 770617.32 [746495.52–819133.32] | 797017.46 [747952.77–823737.59] | 0.97× [0.92–1.00] | 1226501.19 → 1226640.89 |
| `numbered-64-10000` | 769623.98 [712696.26–801827.99] | 748519.44 [721257.68–790845.35] | 1.03× [0.99–1.05] | 1230067.71 → 1230216.29 |
| `frequent-64-10000` | 550102.34 [540589.79–560905.66] | 541606.78 [534885.20–546564.20] | 1.02× [1.01–1.03] | 1262783.60 → 1253175.29 |
| `end-64-256` | 32198.66 [31957.88–32373.55] | 32474.13 [32128.18–32649.75] | 0.99× [0.99–1.00] | 60416.38 → 60528.38 |
| `end-64-10000` | 1124013.77 [1113843.52–1135648.71] | 1108805.82 [1100421.24–1130192.70] | 1.01× [1.01–1.02] | 1226621.19 → 1226733.02 |
| `dense-64-256` | 246920.82 [244703.83–249854.96] | 89390.02 [88325.61–90474.04] | 2.76× [2.76–2.77] | 424068.72 → 415033.05 |
| `distinct-64-10000` | 894865.71 [865785.93–934096.64] | 879039.16 [861050.83–894921.31] | 1.02× [1.01–1.02] | 1590298.51 → 1590298.30 |
| `split-64-10000` | 828322.95 [802899.38–855667.21] | 850982.03 [828956.02–874026.41] | 0.97× [0.94–1.00] | 1589553.71 → 1589553.99 |
| `repeat-64-10000` | 794693.08 [776720.90–816825.06] | 806188.74 [778289.90–826567.82] | 0.99× [0.97–1.01] | 1287957.73 → 1278240.61 |
| `shared-64-10000` | 2248231.84 [2213690.55–2287737.56] | 2245396.98 [2235895.74–2254963.68] | 1.00× [0.99–1.01] | 1229856.91 → 1229976.95 |

`WidePolicyProbe` includes construction, all commits, the report and equality against the full immutable snapshot scan. Transcripts and the reference result are prepared before timing. `dense` contains every numbered phrase. `distinct` adds a unique leading number. `split` removes the repeated script from the eighth target. `repeat` uses repeated Chinese turns and checks another report after eviction. `shared` repeats only two of 64 phrases. The dense 256-turn and 10000-turn cases measured 2.76× [2.76–2.77] and 1.27× [1.25–1.30] against the immediate predecessor. The latter saved about 9081 B/op. The second table compares the complete change with the version before filtering. No transport or provider calls are included.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `sparse-8-256` | 35294.87 [34855.70–35716.00] | 35477.55 [34853.34–35962.69] | 0.99× [0.99–1.00] | 37424.42 → 37432.42 |
| `sparse-64-10000` | 19236700.25 [18516414.88–19829814.11] | 1107376.38 [1098757.39–1118158.62] | 17.37× [16.96–17.61] | 1216932.23 → 1226732.97 |
| `dense-64-10000` | 866432.33 [835528.23–971520.47] | 676159.88 [668829.77–687162.43] | 1.28× [1.23–1.36] | 1580242.15 → 1581214.66 |
| `frequent-64-10000` | 555555.55 [552608.46–559784.58] | 541861.92 [536886.36–550934.25] | 1.03× [1.02–1.03] | 1252729.31 → 1253182.95 |
| `dense-64-256` | 355718.64 [349652.02–363499.10] | 89615.65 [88488.79–90779.17] | 3.97× [3.94–4.00] | 414045.62 → 415033.05 |
| `distinct-64-10000` | 895604.57 [849340.60–988451.29] | 890197.67 [868908.87–916269.45] | 1.01× [0.97–1.07] | 1580242.52 → 1590298.45 |
| `split-64-10000` | 912746.60 [853021.79–948301.78] | 836807.12 [817627.84–852411.41] | 1.09× [1.06–1.12] | 1579498.70 → 1589553.82 |
| `repeat-64-10000` | 828599.97 [818497.50–844942.28] | 782273.43 [775851.86–796173.11] | 1.06× [1.04–1.07] | 1277913.04 → 1278228.21 |
| `shared-64-10000` | 26924358.81 [26182796.67–27693055.72] | 2244702.85 [2233063.04–2253959.00] | 11.99× [11.78–12.30] | 1220290.42 → 1229976.89 |

Compared with the immediate predecessor, changing only the eighth turn added 2.7% and reporting again after eviction in the repeated Chinese case added 1.4% on average. Blocks varied in both cases. The 16-phrase sparse control cost 1.0% and the 8000-character prefix control cost about 1 KiB more. Compared directly with the pre-filter version, repeated scripts measured 3.97× at 256 turns and 1.28× at 10000, resolving the earlier regression in this case. Changing the eighth turn measured 1.09× and sharing only two phrases measured 11.99×. Unique starts varied around parity and retained the roughly 10 KiB table and query overhead. The distinct-start CPU sample still includes many suffix checks.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `dense-64-10000` | A | `ImmutableCollections.listCopy` (127) | `Turn` | 28 | 42.35 |
| `dense-64-10000` | B | `RollingEvaluation$Matches.evaluate` (130) | `Turn` | 33 | 44.56 |
| `distinct-64-10000` | A | `RollingEvaluation$Matches.evaluate` (104) | `Turn` | 28 | 41.11 |
| `distinct-64-10000` | B | `ImmutableCollections.listCopy` (107) | `Turn` | 29 | 39.76 |

```sh
git worktree add --detach reports/local/first-hits-base 86f0d6b876a2158016a28000fc58e5e78d32ab51
git worktree add --detach reports/local/dense-combined-base a697f227b66bf0bad8d9eb9ac22bf193da8c3710
./mvnw -B -ntp -DskipTests clean package
for key in first-hits dense-combined; do
  (cd "reports/local/$key-base" && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
  python3 scripts/paired_workload.py "reports/local/$key.json" --base "reports/local/$key-base" --collect "$key"
done
python3 scripts/paired_workload.py reports/performance-audit/first-hits-2027-01-01/paired.json
python3 scripts/paired_workload.py reports/performance-audit/dense-combined-2027-01-01/paired.json
```

## Order numbers and mixed-language phrases

`NumberedPhraseProbe` evaluates one required phrase on a prebuilt snapshot of 256 alternating turns. The other speaker always uses the phrase. A quoted Unicode-aware JDK pattern independently computes the expected result, including evidence identity and offsets. `sku-early` places a Unicode case equivalent before an exact spelling. `sku-late` puts that pair only on the last target. `common` has many unrelated fields with the same numeric suffix. `repeated` places a missing letter before a run of sevens in the phrase and fills the line with 160 sevens. `accent` stays on the pattern path. Network, model calls and setup are excluded.

Baseline `e7f4ce3` (A) and candidate (B) use the same [first fixture](../reports/performance-audit/numbered-phrases-2027-01-01/paired.json) and [second fixture](../reports/performance-audit/numbered-reports-2027-01-01/paired.json) on separate server JARs. Both archives include all iterations and SHA-256 hashes for sources and artifacts. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, JMH 1.37, 512 MiB fixed heap and one caller with GC profiling. Each JVM runs 3 × 500 ms warmup, then 5 × 500 ms measurement. The sixth iteration with teardown is archived separately for fixtures that own workers. Times show the mean and range of six JVM means per side. A/B reports the mean and range of three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `digits` | 5068.65 [5057.68–5094.55] | 4261.81 [4244.02–4278.21] | 1.19× [1.19–1.19] | 152.06 → 152.05 |
| `status` | 6348.83 [6333.66–6372.13] | 2114.10 [2106.22–2123.40] | 3.00× [3.00–3.01] | 160.07 → 160.02 |
| `item` | 5867.59 [5776.07–5924.26] | 2500.31 [2485.76–2515.69] | 2.35× [2.33–2.37] | 160.07 → 160.03 |
| `common` | 4170.20 [4164.48–4181.34] | 3317.05 [3309.51–3323.85] | 1.26× [1.25–1.26] | 160.05 → 160.04 |
| `chinese` | 44137.69 [43357.93–44880.79] | 3178.34 [3157.77–3196.00] | 13.89× [13.63–14.10] | 480.51 → 216.04 |
| `sku` | 34864.82 [34754.24–35011.22] | 3025.29 [3005.76–3057.12] | 11.52× [11.46–11.60] | 488.41 → 224.04 |
| `sku-late` | 32426.28 [32396.37–32522.84] | 3345.06 [3308.17–3387.05] | 9.69× [9.64–9.75] | 616.38 → 368.04 |
| `sku-early` | 584.27 [577.58–603.02] | 350.51 [349.53–352.18] | 1.67× [1.65–1.70] | 1000.01 → 776.00 |
| `ascii` | 6831.59 [6786.14–6884.30] | 6734.68 [6668.42–6824.55] | 1.01× [1.01–1.02] | 160.08 → 160.08 |
| `han` | 3293.37 [3268.80–3306.75] | 3298.97 [3279.65–3310.77] | 1.00× [0.99–1.00] | 208.04 → 208.04 |
| `accent` | 30610.12 [30321.95–30781.07] | 30604.99 [30510.33–30708.33] | 1.00× [1.00–1.00] | 424.36 → 424.36 |
| `short` | 1254.83 [1252.40–1256.86] | 944.81 [904.14–986.47] | 1.33× [1.28–1.38] | 152.01 → 152.01 |
| `symbol` | 4524.77 [4499.78–4586.97] | 2941.14 [2936.27–2947.54] | 1.54× [1.53–1.54] | 160.05 → 160.03 |
| `repeated` | 2737.21 [2725.97–2752.03] | 2867.40 [2781.75–2963.60] | 0.96× [0.93–0.98] | 160.03 → 160.03 |

The Chinese order number and the mixed SKU measured 13.89× [13.63–14.10] and 11.52× [11.46–11.60]. Allocation for the latter was 488 → 224 B/op. Late and early SKU hits measured 9.69× [9.64–9.75] and 1.67× [1.65–1.70]. A repeated numeric suffix measured 1.26× [1.25–1.26] and status codes 3.00× [3.00–3.01]. The next table includes all commits and compares the full first report to an independent snapshot scan. The repeated Chinese case also evicts a turn and checks another report.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `dense-64-256` | 89284.79 [88225.84–89823.69] | 80564.39 [79433.16–81990.22] | 1.11× [1.10–1.12] | 415033.05 → 415024.95 |
| `dense-64-10000` | 680216.81 [669252.29–686866.14] | 671101.09 [656543.92–686291.43] | 1.01× [1.00–1.02] | 1581215.56 → 1581215.86 |
| `distinct-64-10000` | 899615.51 [877927.33–920832.84] | 774882.40 [755374.82–785550.60] | 1.16× [1.16–1.16] | 1590298.55 → 1590297.60 |
| `split-64-10000` | 846905.26 [817446.65–885196.48] | 771947.63 [758566.53–780896.39] | 1.10× [1.07–1.13] | 1589553.97 → 1589552.93 |
| `repeat-64-10000` | 805505.72 [787326.34–827776.93] | 475348.21 [455236.62–502638.68] | 1.69× [1.67–1.71] | 1278239.21 → 1278112.91 |
| `shared-64-10000` | 2247324.88 [2224575.73–2279246.58] | 2217910.89 [2181485.74–2247881.99] | 1.01× [1.01–1.02] | 1229975.97 → 1229976.81 |
| `sparse-64-256` | 32378.10 [32062.17–32726.58] | 32447.48 [32064.32–32818.60] | 1.00× [0.99–1.00] | 60528.38 → 60528.38 |
| `sparse-64-10000` | 1104045.11 [1095873.57–1116009.00] | 1103499.19 [1098169.47–1108437.04] | 1.00× [1.00–1.01] | 1226732.96 → 1226732.97 |
| `numbered-64-10000` | 718064.17 [709415.03–723340.93] | 755583.21 [719068.87–791324.22] | 0.95× [0.91–0.98] | 1230223.47 → 1227147.66 |
| `mixed-64-10000` | 1798702.17 [1774114.05–1815533.93] | 1802681.24 [1775764.88–1833257.77] | 1.00× [0.99–1.01] | 1229065.38 → 1229065.32 |
| `long-64-256` | 2056827.20 [2041898.74–2082874.53] | 2063213.31 [2042929.72–2084118.89] | 1.00× [0.98–1.01] | 65872.12 → 65873.91 |

The 64-phrase policy report with distinct openings measured 1.16× [1.16–1.16], changing only the eighth target measured 1.10× [1.07–1.13], the repeated script on 256 turns 1.11× [1.10–1.12] and sparse phrases with 10000 turns 1.00× [1.00–1.01]. The [creation control](../reports/performance-audit/numbered-setup-2027-01-01/paired.json) checks construction and closure of a 32-phrase evaluator. `RegistryCreateProbe` also measures eight workers each creating eight evaluators. This control uses the same settings and archives the teardown iteration separately.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `policies` | 3413.98 [3292.19–3622.57] | 2985.27 [2956.16–3029.45] | 1.14× [1.10–1.17] | 12581.37 → 12332.04 |
| `policies-8` | 99176.09 [96860.88–99970.92] | 95400.90 [94665.90–97749.60] | 1.04× [1.04–1.05] | 807434.86 → 791050.46 |

The scanner probes one fixed substring of at most 16 units, then falls back to the initial character after a miss at a candidate. It stores the first uppercase unit without retaining an uppercase copy. FoldTest exhaustively checks the Unicode equivalents. In a separate Java 17 diagnostic run, splitting out the extra Unicode starts allowed the JVM to inline the ordinary search. The timed forks above use the standard settings. The all-sevens miss took 2.74 to 2.87 µs per snapshot (0.96×). The 64 numbered Chinese rules took 718 to 756 µs per full report (0.95×) even with about 3 KiB less allocation. The sparse and long-prefix reports barely changed. The repeated Chinese report measured 1.69× but the literal already used exact search, so this result alone does not identify the cause. The SKU profile shifted from case matching to result creation. Turns and hash nodes still dominate sampled allocation for full reports.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `sku` | A | `LiteralSearch$1.applyAsInt` (252) | `ConcurrentHashMap$Node[]` | 2 | 3.90 |
| `sku` | B | `PolicyRules$Phrase.result` (363) | `byte[]` | 3 | 4.64 |
| `distinct-64-10000` | A | `RollingEvaluation$Matches.evaluate` (112) | `Turn` | 30 | 42.17 |
| `distinct-64-10000` | B | `ImmutableCollections.listCopy` (119) | `Turn` | 30 | 41.13 |
| `policies` | A | `StringLatin1.toUpperCase` (72) | `byte[]` | 61 | 45.64 |
| `policies` | B | `LiteralSearch.compile` (78) | `byte[]` | 64 | 47.34 |

```sh
git worktree add --detach reports/local/numbered-phrases-base e7f4ce3a5882fc957a45bf9c44da48cacbe12244
(cd reports/local/numbered-phrases-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for key in numbered-phrases numbered-reports; do
  python3 scripts/paired_workload.py "reports/local/$key.json" --base reports/local/numbered-phrases-base --collect "$key"
done
python3 scripts/paired_workload.py reports/performance-audit/numbered-phrases-2027-01-01/paired.json
python3 scripts/paired_workload.py reports/performance-audit/numbered-reports-2027-01-01/paired.json
python3 scripts/paired_workload.py reports/local/numbered-setup.json --base reports/local/numbered-phrases-base --collect phrase-setup
python3 scripts/paired_workload.py reports/performance-audit/numbered-setup-2027-01-01/paired.json
```

## Compiled prompt literals

The template joins adjacent literals and fixed substitutions at construction. Only transcript and history vary by input. The compiler still validates every variable, including names after an oversized constant. Rendering checks the total fixed and transcript length before building a prompt. It only includes complete history lines.

The [short templates](../reports/performance-audit/short-templates-2027-01-01/paired.json) and [moving histories](../reports/performance-audit/template-history-2027-01-01/paired.json) include all measurements and source and artifact hashes. The two matrices compare `c50bd35` (A) to B with the same two server JARs and one JMH 1.37 probe JAR. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap, GC profiler, one caller, 204 fresh JVMs. Each used 3 × 500 ms warmup and 5 × 500 ms measurement. Time gives the mean and range of six fork means per side. Ratios show mean and range across three blocks (ABBA, BAAB, ABBA).

`ShortPromptProbe` checks complete prompts with Chinese, an emoji, a dollar sign and a literal placeholder. Fresh cases include processor creation, one committed turn and close. The remaining short cases replace one of 16 turns. Voice uses the supplied voice template settings, latest places text between fixed values, multiple repeats transcript and history twice, eight repeats the history eight times, transcript returns the latest text alone. `PromptRenderProbe` includes eviction and exact comparisons at three window sizes. No provider or network work is included.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `fresh-voice` | 1134.19 [1122.48–1155.73] | 1096.67 [1091.73–1103.45] | 1.03× [1.03–1.04] | 3224.01 → 2192.01 |
| `fresh-latest` | 667.10 [632.72–694.87] | 642.24 [626.19–660.03] | 1.04× [1.02–1.07] | 2252.01 → 1704.01 |
| `fresh-multiple` | 734.02 [693.95–748.09] | 755.91 [747.80–761.14] | 0.97× [0.95–0.98] | 2372.01 → 2096.01 |
| `voice` | 635.29 [520.57–669.82] | 550.84 [544.51–564.48] | 1.15× [1.07–1.21] | 4868.01 → 4864.01 |
| `latest` | 126.91 [126.15–128.28] | 69.20 [68.58–70.32] | 1.83× [1.82–1.85] | 880.00 → 456.00 |
| `multiple` | 929.18 [916.74–940.09] | 626.90 [622.70–629.90] | 1.48× [1.48–1.49] | 7640.01 → 6360.01 |
| `eight` | 2856.36 [2473.79–3236.02] | 1095.10 [1089.87–1101.58] | 2.61× [2.26–2.94] | 28028.03 → 13224.01 |
| `transcript` | 74.22 [71.14–77.73] | 63.53 [59.21–67.52] | 1.17× [1.15–1.19] | 512.00 → 232.00 |
| `32-none` | 118.40 [115.88–121.36] | 75.18 [73.98–76.39] | 1.58× [1.56–1.60] | 600.01 → 432.00 |
| `32-full` | 664.78 [633.15–684.58] | 624.04 [587.88–644.45] | 1.07× [1.06–1.07] | 3112.03 → 3128.03 |
| `32-trimmed` | 165.07 [163.05–167.77] | 123.74 [122.68–125.47] | 1.33× [1.32–1.35] | 760.01 → 760.01 |
| `256-none` | 126.28 [122.15–129.42] | 79.47 [77.95–80.75] | 1.59× [1.57–1.62] | 600.01 → 432.00 |
| `256-full` | 4382.64 [4276.93–4508.22] | 4076.22 [3866.48–4478.67] | 1.08× [1.05–1.12] | 20592.22 → 20592.20 |
| `256-trimmed` | 174.98 [172.26–176.04] | 132.23 [129.35–136.51] | 1.32× [1.29–1.35] | 760.01 → 760.01 |
| `10000-none` | 132.28 [130.84–133.75] | 85.74 [83.20–88.46] | 1.54× [1.52–1.56] | 600.01 → 432.01 |
| `10000-full` | 157478.84 [157027.93–157862.44] | 157386.47 [155838.75–159290.38] | 1.00× [0.99–1.01] | 780652.56 → 780652.51 |
| `10000-trimmed` | 174.74 [171.27–178.46] | 137.33 [130.54–141.79] | 1.27× [1.23–1.32] | 760.01 → 760.01 |

Fresh voice measured 1.03× [1.03–1.04] and moving voice 1.15× [1.07–1.21]. A single substitution measured 1.83× [1.82–1.85] and 880 → 456 B/op. The bare transcript measured 1.17× [1.15–1.19], and repeated substitutions 1.48× [1.48–1.49]. At 10000 turns, omitted, trimmed and full history measured 1.54× [1.52–1.56], 1.27× [1.23–1.32] and 1.00× [0.99–1.01].  Repeated references can reuse one fitting history string within the render. Eight references measured 2.61× [2.26–2.94], with 28028 → 13224 B/op. A freshly created template with two references took 734 → 756 ns despite a reduction from 2372 to 2096 B/op. The full 10000-turn output still allocates about 781 kB per call. Voice samples still spend time assembling the lines, while builder creation and ID handling remain visible for the trimmed case. The same-duration profiles include more collections on B. Their allocation samples include startup and change with the total number of completed prompts.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `voice` | A | `Arrays.copyOf` (82) | `byte[]` | 111 | 75.70 |
| `voice` | B | `PromptTemplate.appendHistory` (143) | `byte[]` | 128 | 85.41 |
| `10000-trimmed` | A | `PromptTemplate.appendHistory` (62) | `String` | 65 | 70.88 |
| `10000-trimmed` | B | `AbstractStringBuilder.<init>` (64) | `String` | 81 | 86.20 |

```sh
git worktree add --detach reports/local/prompt-parts-base c50bd3533d2a7ba7a4e2093892ae767d5044719a
(cd reports/local/prompt-parts-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for key in short-templates window-prompt; do
  python3 scripts/paired_workload.py "reports/local/$key.json" --base reports/local/prompt-parts-base --collect "$key"
done
for name in short-templates template-history; do
  python3 scripts/paired_workload.py "reports/performance-audit/$name-2027-01-01/paired.json"
done
```

## Capped result frames

`WireEncodeProbe` runs both sides with the bundled codec. The public plugin codec produces the independent reference. Each accepted frame includes a complete byte comparison and a buffer release. The small, sparse, wide and dense reports have 3, 66, 66 and 129 rules. Respectively 2, 0, 2 and 129 of those rules include eight excerpts each. The envelope uses a wide report. The dense mixed report alternates English, Chinese and emoji within the same excerpt. The Chinese and emoji cases use Chinese phrases. Remaining report excerpts are ASCII. Accepted messages have a 1 MiB cap. The two small rejection limits are 1024 bytes, and `result-tight-zh` is one byte short. Controls cover an external decimal record, plain text and 960-byte audio. Socket I/O and rule evaluation are excluded.

Baseline `7fffce5` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/result-wire-2027-01-01/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `result-step` | 343.21 [335.08–348.42] | 226.71 [212.76–235.17] | 1.51× [1.46–1.56] | 1120.00 → 858.67 |
| `result-small` | 4630.99 [4502.48–4709.78] | 3367.67 [3273.43–3567.33] | 1.38× [1.36–1.39] | 6984.05 → 4448.04 |
| `result-sparse` | 11580.22 [11334.65–11931.07] | 8759.66 [8590.00–8887.12] | 1.32× [1.31–1.33] | 15408.14 → 10541.44 |
| `result-wide` | 15204.42 [14882.08–15432.99] | 11087.68 [10920.73–11179.13] | 1.37× [1.36–1.38] | 20048.18 → 13229.46 |
| `result-wrapped` | 15744.75 [15585.18–15871.55] | 11708.81 [11369.56–12566.02] | 1.35× [1.31–1.37] | 20480.19 → 13304.14 |
| `result-chinese` | 23917.94 [23606.19–24122.11] | 21082.32 [20961.74–21255.77] | 1.13× [1.13–1.14] | 50624.28 → 20888.25 |
| `result-emoji` | 33471.04 [31684.64–36369.55] | 26790.81 [23385.23–28696.69] | 1.25× [1.19–1.33] | 50784.39 → 21008.32 |
| `result-dense` | 330945.20 [325950.99–336607.90] | 208253.21 [207238.86–209014.80] | 1.59× [1.58–1.60] | 747819.64 → 196782.19 |
| `result-dense-zh` | 729673.92 [718413.79–734481.55] | 676404.94 [671374.53–683948.31] | 1.08× [1.07–1.09] | 2894257.68 → 679853.77 |
| `result-reject` | 234418.63 [221195.98–238972.98] | 47.00 [46.88–47.15] | 4987.37× [4890.32–5047.04] | 587304.74 → 0.00 |
| `result-reject-zh` | 277122.24 [259240.67–300907.99] | 16.59 [16.40–16.99] | 16704.60× [16147.55–17260.33] | 2258952.67 → 0.00 |
| `result-tight-zh` | 437835.29 [420978.24–447545.62] | 580049.23 [570524.27–592430.73] | 0.75× [0.75–0.76] | 2258985.19 → 647552.39 |
| `result-mixed` | 834411.94 [825260.82–836982.46] | 659184.33 [652596.44–676652.29] | 1.27× [1.25–1.27] | 2654844.88 → 859493.43 |
| `result-foreign` | 326.18 [310.46–334.60] | 326.89 [315.58–336.98] | 1.00× [0.98–1.03] | 2032.00 → 2032.00 |
| `result-text` | 52.21 [51.28–53.08] | 51.54 [50.25–52.73] | 1.01× [1.00–1.03] | 120.00 → 120.00 |
| `result-speech` | 641.19 [628.88–648.69] | 643.04 [631.40–650.58] | 1.00× [0.99–1.00] | 2288.01 → 2288.01 |

`BundledFrames` registers exact output types and their size estimates. Only a proven lower bound can reject a report before serialization. `ResultOutput` encodes the Jackson character stream into one capped buffer. The final size includes escapes and metadata. High surrogates can span writes. Malformed input follows the public String conversion. Unregistered plugins keep the original tree conversion and decimal normalization. Across 192 JMH forks a small report measured 1.38× [1.36–1.39] with 7 → 4 KiB/op. A dense Chinese report measured 1.08× [1.07–1.09] with 2826 → 664 KiB/op. Under a 1024-byte limit rejecting the latter measured 16704.60× [16147.55–17260.33]. That early rejection used 2258953 → 0 B/op. The one-byte deficit measured 0.75× [0.75–0.76]. A step measured 1.51× [1.46–1.56], a wide report 1.37× [1.36–1.38] and a dense ASCII report 1.59× [1.58–1.60].

The large rejection ratios apply only when a cheap lower bound already exceeds the cap. With a one-byte deficit the original path counts a complete String and skips encoding. The capped writer encodes almost the entire report before stopping, spending 32% more time while cutting allocation from 2206 to 632 KiB. The mixed report measured 1.27×. Audio and external plugin controls remained near parity with unchanged allocation. On a dense Chinese report the leading sampled CPU leaf moved from `StringUtil.isSurrogate` (102 samples) to `UTF_8$Encoder.encodeArrayLoopSlow` (202). Estimated byte array allocation weight went from 13.97 to 4.89 GB. Full-process JFR on the dense Chinese case recorded 476 → 121 collections with 171.4 → 54.4 ms of pauses, including startup, two one-second warmups and three one-second measurements in the recording JVM.

```sh
git worktree add --detach reports/local/result-wire-base 7fffce5343a66568c1740d39a173a938f19e2d04
(cd reports/local/result-wire-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/result-wire.json --base reports/local/result-wire-base --collect result-wire
python3 scripts/paired_workload.py reports/performance-audit/result-wire-2027-01-01/paired.json
```

## Deadlines when a worker fails

An operation that throws can bypass its success callback. The server checks outstanding initialization, reset and drain deadlines again when the worker fails. If multiple operations are overdue, the earliest outstanding deadline determines the close reason and the timeout counter. A failure before expiry keeps its normal failure reason. Idle and write timers remain independent.

`DelayedDeadlineTest` pauses the event loop after a verified pong. A factory or reset hook then fails on the session worker. With a one-second budget and 1200 ms delay, revision `36bd0e2` reported an ordinary failure or the later drain timeout. With the [new checks](protocol.md#controls-cancellation-and-failure-events) the correct deadline wins, queued replacement input stays undispatched and the one-slot server can complete a new session. With a one-second drain and two seconds for startup or reset, the drain wins. In the old version a reset that succeeded after both clocks expired hid that shorter drain. A timely failure still counts once without a timeout.

The [paired exchanges](../reports/performance-audit/worker-expiry-2027-01-01/paired.json) measure normal operation and cancellation, without sleeping or injecting failures. A is `36bd0e2`, B includes the overdue worker check. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, 512 MiB fixed heap. The archive pins source, class and JAR hashes. Each row uses twelve JVMs across three blocks (ABBA, BAAB, ABBA), one loopback WebSocket per JVM, 1024 warmups and 4096 measured exchanges. Times show means and ranges over six JVMs per revision, ratios over the three blocks. CPU and allocation include both peers. Cold time is the first warmup.

`ResetRoundTrip` sends an interrupt and unique replacement text back to back. It validates every acknowledgement, the text echo, reset counts, final `end`, code `1000` and resource release. All timed cases use the same ten-second budget. `disabled` has no reset clock, `sixteen` uses sixteen stages, `cancel` retires an async operation and `repeated` sends four interrupts. Other cases use one stage and one interrupt. Full time includes checking the echo. Acknowledgement time ends at the first verified response.

| Case | Full A µs | Full B µs | A/B | P50 µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `disabled` | 65.39 [59.90–84.03] | 59.99 [58.83–61.28] | 1.09 [1.02–1.20] | 58.70 → 54.52 | 157.65 → 116.36 | 262.97 → 251.06 | 1.36 → 1.36 | 1.21 → 1.19 |
| `one` | 61.43 [58.49–63.58] | 61.58 [59.46–62.70] | 1.00 [0.96–1.03] | 56.62 → 56.19 | 118.85 → 124.00 | 251.68 → 256.09 | 1.50 → 1.50 | 1.54 → 1.53 |
| `sixteen` | 61.28 [59.69–63.26] | 61.49 [60.86–62.38] | 1.00 [0.99–1.01] | 56.40 → 56.85 | 119.49 → 116.79 | 252.27 → 252.52 | 2.01 → 2.01 | 1.53 → 1.49 |
| `cancel` | 62.99 [62.36–63.63] | 63.19 [61.93–64.31] | 1.00 [0.98–1.01] | 57.78 → 58.38 | 123.44 → 120.82 | 260.82 → 259.25 | 1.54 → 1.54 | 1.56 → 1.49 |
| `repeated` | 93.09 [90.50–95.81] | 93.73 [91.65–95.60] | 0.99 [0.98–1.02] | 87.80 → 88.55 | 166.99 → 165.11 | 385.43 → 378.98 | 3.43 → 3.45 | 1.99 → 2.15 |

| Case | Ack A µs | Ack B µs | A/B | P99 µs |
| --- | ---: | ---: | ---: | ---: |
| `disabled` | 49.34 [46.17–60.34] | 46.75 [45.73–47.42] | 1.06 [1.00–1.15] | 110.29 → 87.83 |
| `one` | 47.12 [46.14–47.68] | 47.48 [46.05–48.40] | 0.99 [0.98–1.02] | 90.65 → 91.33 |
| `sixteen` | 47.43 [46.47–48.82] | 47.21 [46.49–48.04] | 1.00 [1.00–1.02] | 89.06 → 88.63 |
| `cancel` | 47.91 [47.41–48.35] | 48.19 [47.39–48.85] | 0.99 [0.99–1.00] | 90.34 → 90.41 |
| `repeated` | 51.24 [50.24–52.83] | 51.85 [50.15–53.72] | 0.99 [0.97–1.01] | 109.24 → 110.12 |

The first acknowledgement took 47.12 → 47.48 µs. Including the echo, a single interrupt took 61.43 → 61.58 µs, cancellation took 62.99 → 63.19 µs and four interrupts took 93.09 → 93.73 µs with P99 of 166.99 → 165.11 µs. Total time for ordinary timed resets was nearly flat. Their P99 rose from 118.85 to 124.00 µs. A slow baseline fork inflates the disabled control. The CPU recordings are too sparse to rank methods reliably.

Separate full-process JFR recordings of the four-interrupt case include startup and the same warmup and measurement counts. Leading sampled CPU leaf and count `Locale.forLanguageTag` (1) → `StringLatin1.hashCode` (1), highest allocation weight `byte[]` → `byte[]`, collections 2 → 2, total pause 3.6 → 3.7 ms.

```sh
git worktree add --detach reports/local/expiry-base 36bd0e27bfcd9c79f1166b70aa8b5c18b0dbcc8d
(cd reports/local/expiry-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_transport.py reports/local/worker-expiry.json --base reports/local/expiry-base --collect worker-expiry
python3 scripts/paired_transport.py reports/performance-audit/worker-expiry-2027-01-01/paired.json
```

## Deadline checks before resuming queued work

The worker checks outstanding operation deadlines between factories and before starting the assembled pipeline. After a turn reset it checks an accepted drain again before resuming input, including when `resetTimeoutSeconds` is disabled. This prevents a delayed event loop from letting queued work cross either boundary after expiry. An already running factory or hook must still cooperate with cancellation.

`DelayedDeadlineTest` exposed four cases on `c96978f`. With a delayed event loop and an expired one-second drain, the processor received both queued input and `end` after a timely factory or reset returned. This included a disabled reset clock. When a reset expired inside a factory, a reset hook could still run. The new checks also cover a two-stage partial build. No further factory or hook starts, the first processor closes once, a single `1011` failure counts against the winning phase and another client can reuse the sole slot.

The [construction](../reports/performance-audit/assembly-drain-2027-01-01/paired.json) and [reset](../reports/performance-audit/reset-drain-2027-01-01/paired.json) archives compare `c96978f` (A) with the guarded worker (B) on loopback TCP. Each pins source, class and JAR hashes. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap. Twelve independent JVMs per row, ABBA, BAAB, ABBA. Means and ranges cover six JVMs per side, ratios cover three blocks. The other columns give A → B averages. CPU and allocation include both peers. Cold time covers the first warmup.

`SessionRoundTrip` uses 64 warmups and 192 measured connections per JVM. One, four or sixteen stages echo text. `delay` waits 5 ms in one factory. Each clock for initialization, reset and drain is set to ten seconds. First response is a verified pong. Total time runs from connect through the verified echo, `end`, close code `1000`, stage counts and resource release.

| Case | Full A µs | Full B µs | A/B | First µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 751.56 [743.98–761.34] | 758.77 [747.54–774.67] | 0.99 [0.98–1.00] | 538.74 → 545.08 | 1364.58 → 1361.85 | 1841.74 → 1857.59 | 33.23 → 33.24 | 46.49 → 45.98 |
| `four` | 752.01 [724.41–773.04] | 754.63 [734.77–778.23] | 1.00 [0.95–1.04] | 539.40 → 540.26 | 1389.72 → 1458.03 | 1849.67 → 1836.91 | 33.76 → 33.78 | 46.32 → 45.72 |
| `sixteen` | 765.65 [754.14–782.05] | 772.31 [750.25–784.55] | 0.99 [0.99–1.00] | 550.29 → 554.80 | 1483.87 → 1675.49 | 1949.55 → 1908.89 | 35.93 → 35.89 | 45.86 → 46.21 |
| `delay` | 8904.51 [8783.55–8999.30] | 8880.64 [8776.64–8976.05] | 1.00 [1.00–1.01] | 1359.90 → 1344.74 | 12273.23 → 11996.74 | 4637.10 → 4649.97 | 33.25 → 33.26 | 52.71 → 52.32 |

`ResetRoundTrip` keeps one upgraded connection through 1024 warmups and 4096 measured exchanges per JVM. The ten-second drain remains enabled even in `disabled`, which disables only the reset clock. Other rows set reset to ten seconds. First is the first interrupt acknowledgement, total includes the replacement echo. The [interrupt matrix](#deadlines-when-a-worker-fails) describes each case.

| Case | Full A µs | Full B µs | A/B | First µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `disabled` | 59.66 [58.75–60.34] | 58.84 [57.47–59.61] | 1.01 [1.00–1.03] | 46.37 → 45.84 | 116.03 → 113.76 | 245.52 → 243.87 | 1.36 → 1.38 | 1.29 → 1.26 |
| `one` | 61.23 [59.97–63.35] | 60.41 [58.43–61.96] | 1.01 [1.00–1.02] | 47.04 → 46.53 | 120.67 → 119.58 | 254.63 → 247.60 | 1.50 → 1.50 | 1.53 → 1.45 |
| `sixteen` | 61.54 [60.46–64.53] | 61.69 [59.13–67.71] | 1.00 [0.94–1.04] | 47.32 → 47.58 | 122.67 → 123.49 | 253.97 → 253.74 | 2.01 → 2.01 | 1.51 → 1.46 |
| `cancel` | 62.92 [60.98–66.06] | 62.44 [61.84–63.07] | 1.01 [1.00–1.02] | 47.84 → 47.45 | 126.31 → 121.12 | 260.11 → 257.56 | 1.53 → 1.53 | 1.58 → 1.50 |
| `repeated` | 93.72 [92.90–96.15] | 95.65 [91.77–109.98] | 0.98 [0.93–1.01] | 51.83 → 53.27 | 168.42 → 185.62 | 374.93 → 377.26 | 3.44 → 3.43 | 2.10 → 1.98 |

To check the higher P99 in the first series, we repeated the complete [assembly](../reports/performance-audit/assembly-drain-repeat-2027-01-01/paired.json) and [interrupt](../reports/performance-audit/reset-drain-repeat-2027-01-01/paired.json) trials with all hashes, JVM settings, sample counts and trial order unchanged. First four rows are new connections, next five are interrupt exchanges. P99 columns show the mean of per-process percentiles for each series. Remaining columns show means and ranges from the repeat.

| Case | Original P99 µs | Repeat P99 µs | Repeat A µs | Repeat B µs | A/B | KiB/op |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 1364.58 → 1361.85 | 1325.05 → 1432.60 | 744.11 [706.09–766.57] | 753.37 [748.50–761.62] | 0.99 [0.97–1.00] | 33.26 → 33.25 |
| `four` | 1389.72 → 1458.03 | 1538.20 → 1336.13 | 757.88 [738.60–782.57] | 763.22 [759.12–768.61] | 0.99 [0.98–1.00] | 33.76 → 33.75 |
| `sixteen` | 1483.87 → 1675.49 | 1680.76 → 1270.26 | 768.13 [754.76–785.62] | 757.69 [742.49–766.79] | 1.01 [1.01–1.02] | 35.91 → 35.91 |
| `delay` | 12273.23 → 11996.74 | 12069.10 → 12214.94 | 8864.97 [8680.33–8982.21] | 8903.09 [8834.32–8996.50] | 1.00 [0.98–1.01] | 33.26 → 33.25 |
| `disabled` | 116.03 → 113.76 | 116.76 → 113.06 | 59.21 [58.84–60.21] | 58.30 [57.24–59.75] | 1.02 [1.00–1.03] | 1.36 → 1.38 |
| `one` | 120.67 → 119.58 | 118.99 → 140.53 | 60.80 [59.62–63.11] | 62.04 [59.99–65.36] | 0.98 [0.96–0.99] | 1.50 → 1.50 |
| `sixteen` | 122.67 → 123.49 | 113.87 → 164.45 | 59.98 [58.07–61.29] | 66.18 [59.35–93.25] | 0.92 [0.78–0.99] | 2.01 → 2.01 |
| `cancel` | 126.31 → 121.12 | 119.75 → 123.08 | 62.34 [61.07–63.48] | 63.15 [61.37–65.01] | 0.99 [0.96–1.01] | 1.53 → 1.54 |
| `repeated` | 168.42 → 185.62 | 160.32 → 171.12 | 92.58 [90.96–94.23] | 93.66 [92.04–97.85] | 0.99 [0.98–1.00] | 3.43 → 3.45 |

In the first 108 JVMs, 9216 new connections and 245760 interrupt exchanges, a single-stage session took 751.56 → 758.77 µs, a reset with only a drain budget 59.66 → 58.84 µs and a reset with both 61.23 → 60.41 µs. A repeat of all 108 JVMs reversed the P99 change for new sixteen-stage sessions. Four-interrupt P99 increased in both series. Medians of the six per-process P99 values were 160.38 → 161.40 and 159.44 → 161.58 µs. The repeat also had a sixteen-stage interrupt fork with a 407 µs P99. Its row averaged 59.98 → 66.18 µs. Enabling only drain added about 0.02 KiB per interrupt. The evidence supports the lifecycle fix without establishing a latency improvement.

Separate full-process JFR recordings include startup and the same warmup and measurement counts. CPU names include the leading sample count. Allocation shows the top weighted class. Short recordings can have tied samples.

| Case | CPU | Allocation | GC count | Pause ms |
| --- | ---: | ---: | ---: | ---: |
| `sixteen` | `InvokerBytecodeGenerator.emitImplicitConversion` (1) → `CodeSource.matchCerts` (1) | `byte[]` → `byte[]` | 3 → 3 | 5.6 → 6.2 |
| `disabled` | `Frame.setInputFrameFromDescriptor` (1) → `StringLatin1.indexOf` (1) | `byte[]` → `byte[]` | 1 → 1 | 1.2 → 1.1 |

```sh
git worktree add --detach reports/local/resume-base c96978fddfd352c5482c096fd9a50ffde3e46656
(cd reports/local/resume-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for workload in assembly-drain reset-drain; do
  python3 scripts/paired_transport.py "reports/local/$workload.json" --base reports/local/resume-base --collect "$workload"
  python3 scripts/paired_transport.py "reports/performance-audit/$workload-2027-01-01/paired.json"
done
for workload in assembly-drain reset-drain; do
  python3 scripts/paired_transport.py "reports/local/$workload-repeat.json" --base reports/local/resume-base --collect "$workload"
  python3 scripts/paired_transport.py "reports/performance-audit/$workload-repeat-2027-01-01/paired.json"
done
```

## Out-of-order speech durations

The [window projection](../ominicat-conversation/README.md) separates speaker timing from rule matches. Ordered starts retain the queue and stack. After repeated evaluations on an out-of-order window of at least 64 turns, the new index adds and removes endpoint deltas. At most 63 binary splits separate any two nonnegative millisecond values. Leaves keep up to 16 distinct points each. A merge at half capacity avoids repeated splitting on an eviction. At most four endpoint references per retained turn remain across the total and per-speaker indexes. Recording starts at the newest end of the window. While the older part is being added in bounded steps, reports still compute the full union. A first report can merge two chronological speaker tracks. Otherwise a temporary list keeps stable timestamp order for up to 16 commits between reports. The first 8 scans at this size allocate no endpoint index. Subsequent scans backfill up to 1/32 of the window per report before discarding the sorted list.

The [moving comparison](../reports/performance-audit/time-order-2027-01-01/paired.json) and [finite sequences](../reports/performance-audit/time-series-2027-01-01/paired.json) share a single JMH 1.37 probe JAR and two server JARs. A is `26cb39c`. B includes the duration index. The archives pin source and artifact hashes. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, one thread, fixed 512 MiB heap, GC profiler. Each of 444 processes warms up for 3 × 500 ms and measures 5 × 500 ms. Times show means and ranges over six forks per side. A/B summarizes three blocks in ABBA, BAAB, ABBA order. No I/O or model calls.

`WindowIntervalProbe` commits a new turn and checks the reported intervals, speakers, evictions and policy on every step. `reversed` swaps adjacent starts while keeping distinct 8 ms intervals. Other rows check chronological gaps, overlap and nesting. These rows measure a warmed moving window.

| Case | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `gap-256` | 129.83 [127.20–132.67] | 128.47 [125.98–130.50] | 1.01× [0.99–1.03] | 584.00 → 584.00 |
| `overlap-256` | 136.50 [132.23–138.93] | 139.36 [137.44–140.74] | 0.98× [0.98–0.98] | 616.00 → 616.00 |
| `nested-256` | 143.65 [141.93–144.86] | 144.62 [142.11–147.15] | 0.99× [0.98–1.00] | 616.00 → 616.00 |
| `reversed-256` | 3931.16 [3805.44–4076.21] | 496.09 [490.10–504.67] | 7.93× [7.71–8.16] | 5844.23 → 726.51 |
| `gap-10000` | 137.96 [135.76–142.29] | 139.98 [137.40–142.12] | 0.99× [0.97–1.01] | 584.00 → 584.00 |
| `overlap-10000` | 139.07 [136.08–140.92] | 146.15 [143.17–149.13] | 0.95× [0.93–0.97] | 616.00 → 616.00 |
| `nested-10000` | 149.75 [146.03–152.46] | 151.08 [147.80–154.45] | 0.99× [0.99–1.00] | 616.00 → 616.00 |
| `reversed-10000` | 159890.64 [155438.34–170476.17] | 765.96 [689.69–835.65] | 208.78× [203.30–216.40] | 162342.96 → 726.51 |

`ReorderedDurationProbe` uses two speakers with 44 ms and 8 ms turns. The first speaker is offset by 253 ms (`skew`) or 30 ms (`ties`) from alternating 10 ms starts. Both tracks advance monotonically. The first four rows time one moving evaluation after 64 initial reports. For every report count, **one operation** constructs a processor, restores a full window, commits and checks that many new reports with 253 ms skew, then closes. Suffixes are window sizes. `mixed` shuffles each group of 16 turns across three speakers with varying durations including zero. A number after `mixed` is the report count, otherwise the row is steady. `batch` uses the same shuffle with eight commits per report. A separate bit set oracle checks the exact occupied milliseconds and speaker totals at every repeating phase.

| Case | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `skew-256` | 5871.78 [5851.23–5901.35] | 569.71 [553.32–587.11] | 10.31× [10.09–10.56] | 5852.01 → 726.51 |
| `skew-10000` | 227739.62 [221032.14–237658.59] | 818.71 [806.69–842.04] | 278.17× [271.68–289.26] | 162352.63 → 726.51 |
| `ties-256` | 3985.77 [3951.11–4038.61] | 548.49 [541.89–556.58] | 7.27× [7.22–7.32] | 5863.98 → 726.51 |
| `ties-10000` | 159332.19 [157094.14–163922.43] | 769.93 [747.87–809.70] | 207.00× [201.68–212.71] | 162342.10 → 726.51 |
| `1-256` | 14052.26 [13994.52–14196.24] | 8780.83 [8038.79–9310.96] | 1.60× [1.54–1.64] | 21544.19 → 14232.10 |
| `8-256` | 55322.13 [54944.45–56079.68] | 26957.43 [24674.71–27719.65] | 2.05× [1.98–2.14] | 62493.15 → 22161.15 |
| `32-256` | 195478.83 [187480.82–200298.27] | 113128.08 [107461.76–118882.26] | 1.73× [1.72–1.74] | 202834.30 → 75843.99 |
| `64-256` | 381855.28 [380408.75–385374.66] | 140431.67 [137054.19–146205.85] | 2.72× [2.64–2.78] | 391260.98 → 105137.64 |
| `1-10000` | 543168.76 [536094.51–548899.63] | 319451.57 [305754.61–329798.11] | 1.70× [1.66–1.74] | 670916.07 → 467503.68 |
| `8-10000` | 2100039.79 [2065145.60–2136061.62] | 925008.28 [897060.49–944247.01] | 2.27× [2.24–2.29] | 1807339.55 → 515420.18 |
| `32-10000` | 7653905.34 [7346442.26–8337080.31] | 4384106.12 [4350083.40–4415168.38] | 1.75× [1.69–1.82] | 5703653.47 → 1610435.28 |
| `64-10000` | 14773059.71 [14430904.50–15735930.12] | 5567128.58 [5497887.76–5623319.34] | 2.65× [2.59–2.74] | 10898769.19 → 1988938.39 |
| `256-10000` | 58742332.25 [56621711.13–60562445.36] | 5676427.54 [5610651.38–5749281.23] | 10.35× [9.98–10.56] | 42069329.10 → 2134042.58 |
| `mixed-256` | 5487.62 [5457.18–5534.97] | 720.81 [705.83–729.84] | 7.61× [7.56–7.67] | 6076.00 → 878.51 |
| `mixed-10000` | 202748.05 [197985.75–209961.40] | 939.14 [912.94–1022.15] | 216.08× [204.64–222.71] | 162567.60 → 878.51 |
| `mixed8-10000` | 1894261.33 [1881768.52–1908725.60] | 950021.42 [941999.86–973170.53] | 1.99× [1.98–2.00] | 1809341.99 → 559065.68 |
| `mixed32-10000` | 6733778.95 [6689577.27–6797772.89] | 4521554.25 [4485917.36–4561272.16] | 1.49× [1.48–1.50] | 5711279.33 → 1660372.81 |
| `mixed256-10000` | 51170210.03 [50218265.13–51570490.86] | 5774132.62 [5734429.46–5827028.65] | 8.86× [8.80–8.97] | 42126762.76 → 2218139.58 |
| `mixed1-10000` | 492826.03 [490061.26–495956.37] | 528714.72 [515057.95–546083.56] | 0.93× [0.93–0.94] | 671354.45 → 551302.79 |
| `mixed2-10000` | 698245.63 [683202.28–715605.59] | 588385.67 [576989.93–600730.59] | 1.19× [1.17–1.21] | 833922.73 → 552386.37 |
| `mixed4-10000` | 1105539.50 [1085360.31–1127304.21] | 704825.24 [701472.40–709169.56] | 1.57× [1.56–1.58] | 1159061.61 → 554625.56 |
| `mixed16-10000` | 3557402.08 [3497115.43–3691079.14] | 2148122.37 [2120306.85–2180743.96] | 1.66× [1.64–1.68] | 3109961.90 → 926843.73 |
| `mixed64-10000` | 13433444.12 [13071911.33–13873595.04] | 5656201.47 [5599792.22–5712116.35] | 2.38× [2.37–2.38] | 10913277.09 → 2043322.36 |
| `mixed8-256` | 50512.53 [48654.39–51183.21] | 26412.32 [26019.24–26607.19] | 1.91× [1.89–1.93] | 64515.75 → 26464.32 |
| `mixed32-256` | 178874.31 [172403.02–180870.82] | 108799.11 [107204.41–111321.72] | 1.64× [1.63–1.67] | 210354.10 → 84745.28 |
| `batch8-10000` | 1888111.57 [1862804.25–1908933.79] | 982452.58 [969749.98–1005147.42] | 1.92× [1.89–1.96] | 1821189.43 → 570665.01 |
| `batch32-10000` | 6589128.47 [6539993.22–6645974.46] | 4831137.07 [4733673.90–4908647.12] | 1.36× [1.35–1.38] | 5758525.63 → 1729440.38 |
| `batch64-10000` | 13069148.42 [12771337.71–13629331.05] | 5979749.17 [5917904.20–6090357.89] | 2.19× [2.17–2.21] | 11007625.07 → 2161869.99 |
| `batch256-10000` | 51054958.30 [50558990.77–51371212.48] | 7429611.17 [7228105.87–7828720.28] | 6.87× [6.74–7.03] | 42504650.97 → 2806127.09 |

Adjacent inversions measured 7.93× [7.71–8.16] at 256 turns and 208.78× [203.30–216.40] at 10000 with 162343 → 727 B/op in the larger window. At 10000 turns the 253 ms skew measured 278.17× [271.68–289.26] when warm. With construction included, one report measured 1.70× [1.66–1.74], 32 measured 1.75× [1.69–1.82] and 256 measured 10.35× [9.98–10.56].

The larger shuffled window reached 216.08× [204.64–222.71] once warm, with 162568 → 879 B/op. Counting construction and restore, the first shuffled report cost 492.83 → 528.71 µs (+7.3%) and 671354 → 551303 bytes. Two measured 1.19×, eight 1.99× and 256 measured 8.86×. With eight commits per report, 8 and 256 reports measured 1.92× and 6.87×. The three ordered controls across both sizes measured 0.95–1.01× with unchanged allocation. In particular, ordered overlap at 10000 turns took 139.07 → 146.15 ns in the moving test (+5.1%). The large steady gains require enough disordered reports to finish building the index. They exclude transport, model calls and speech recognition.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `reversed-10000` | A | `Long.compare` (74) | `Object[]` | 16 | 23.11 |
| `reversed-10000` | B | `IntervalCoverage.update` (132) | `Object[]` | 17 | 25.18 |
| `32-10000` | A | `TimSort.mergeLo` (61) | `Object[]` | 13 | 19.32 |
| `32-10000` | B | `IntervalCoverage.update` (68) | `int[]` | 7 | 11.10 |

**Heap retained between evaluations.** [DurationFootprint](https://github.com/g5n-dev/ominicat/blob/63a0fc97595a363c0973ee0395d274234c49bd19/validation/DurationFootprint.java), SHA-256 `47f99521dd05e6dbaacf13fdb9c42fe0734d551fe00fb0b9cc5353ea4709f84c`, uses the same two JARs in eight other Java 17 JVMs (ABBA, BAAB). For each row, run the entire case once for warmup, then once for measurement. Each evaluation follows an adjacent reversal of an 8 ms turn with 10 ms spacing. Speakers alternate or every retained turn has its own speaker. The driver checks the reported union, duration, speaker count, first speaker duration, score, window size and evictions. Live heap is sampled after explicit collections with Serial GC compacting on every full collection immediately before and after closing the evaluators. References to sessions and the common starting snapshot stay live across both samples. One more sample uses the same input with no evaluations. Each pair shows **additional live heap over input only / bytes released by close** per session, across four JVMs per side. Each sample includes 64 small or 4 large sessions. A keeps a cached snapshot and metrics in its window after close. This noisy diagnostic includes JVM heap variation, separate from JMH allocation per operation. It cannot size a deployment.

| Turns | Speakers | Reports | A bytes | B bytes |
| ---: | ---: | ---: | --- | --- |
| 256 | 2 | 1 | 1654/384, 1657/384, 1654/384, 1660/384 | 592/584, 594/584, 594/584, 594/584 |
| 256 | 2 | 64 | 1651/384, 1660/384, 1667/384, 1656/384 | 37160/37152, 37160/37152, 37160/37152, 37160/37152 |
| 256 | 256 | 1 | 5665/384, 5665/384, 5665/384, 5665/384 | 5689/5688, 5689/5688, 5689/5688, 5689/5688 |
| 256 | 256 | 64 | 5664/384, 5664/384, 5664/384, 5664/384 | 137584/137584, 137584/137584, 137584/137584, 137584/137584 |
| 10000 | 2 | 1 | 40624/384, 40624/384, 40624/384, 40624/384 | 584/584, 584/584, 584/584, 584/584 |
| 10000 | 2 | 64 | 40624/384, 40624/384, 40624/384, 40624/384 | 1426584/1426584, 1426584/1426584, 1426584/1426584, 1426584/1426584 |
| 10000 | 10000 | 1 | 200544/384, 200544/384, 200544/384, 200544/384 | 200568/200568, 200568/200568, 200568/200568, 200568/200568 |
| 10000 | 10000 | 64 | 200544/384, 200544/384, 200544/384, 200544/384 | 5338824/5338824, 5338824/5338824, 5338824/5338824, 5338824/5338824 |

On the two-speaker 10000-turn case, B required 584 additional bytes at the first report and 1426584 after 64. With one speaker per retained turn the latter rose to 5338824 bytes. In both cases close released those additional bytes in this diagnostic. A used 40624 and 200544 bytes after 64 respectively. Many speakers remain a memory optimization opportunity. Use the smallest sufficient window and budget for the retained state separately from per-call allocation.

```sh
git worktree add --detach reports/local/time-order-base 26cb39ca2451529b2a800f6d57c8487c61010f69
(cd reports/local/time-order-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for trial in time-order time-series; do
  python3 scripts/paired_workload.py "reports/local/$trial.json" --base reports/local/time-order-base --collect "$trial"
  python3 scripts/paired_workload.py "reports/performance-audit/$trial-2027-01-01/paired.json"
done
mkdir -p reports/local/time-order-heap
a=reports/local/time-order-base/ominicat-server/target/ominicat-server.jar
b=ominicat-server/target/ominicat-server.jar
git show 63a0fc97595a363c0973ee0395d274234c49bd19:validation/DurationFootprint.java > reports/local/time-order-heap/DurationFootprint.java
javac --release 17 -cp "$a" -d reports/local/time-order-heap reports/local/time-order-heap/DurationFootprint.java
for jar in "$a" "$b" "$b" "$a" "$b" "$a" "$a" "$b"; do
  java -XX:+UseSerialGC -XX:MarkSweepAlwaysCompactCount=1 -Xms512m -Xmx512m -cp "reports/local/time-order-heap:$jar" DurationFootprint
done
```

## Space used by the duration index

Keep just the first immutable turn for a speaker until the second arrives. Each endpoint stores a depth change and a reference count in one interleaved short array. The window holds at most 10000 turns, so even 20000 coincident endpoints fit. The aggregate sums and timestamp arithmetic retain their original widths.

The 180 Java 17 forks repeat a subset of the [out-of-order trials](#out-of-order-speech-durations) using the same moving and finite definitions. The new `many` rows assign every retained turn to a different speaker. They exchange adjacent positions of 8 ms turns spaced 10 ms apart. The independent oracle checks the entire duration map, 8 ms of speech per turn, and the alternating outer bounds. `many64` includes construction, restore, 64 reports and close. The other `many` rows measure each report after 64 steps.

Baseline `63a0fc9` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/coverage-size-2027-01-01/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `skew-256` | 580.97 [550.88–594.46] | 544.89 [533.34–554.94] | 1.07× [1.03–1.09] | 726.51 → 696.51 |
| `skew-10000` | 825.58 [789.01–873.03] | 786.55 [775.56–803.80] | 1.05× [1.02–1.07] | 726.51 → 696.51 |
| `ties-256` | 543.83 [531.41–550.91] | 524.60 [520.00–527.81] | 1.04× [1.03–1.04] | 726.51 → 696.51 |
| `ties-10000` | 759.09 [726.75–799.54] | 725.28 [716.13–732.02] | 1.05× [1.02–1.09] | 726.51 → 696.51 |
| `mixed-256` | 715.91 [700.25–727.81] | 696.92 [685.79–709.53] | 1.03× [1.02–1.03] | 878.51 → 848.51 |
| `mixed-10000` | 910.14 [894.00–924.01] | 893.16 [881.68–903.98] | 1.02× [1.00–1.03] | 878.51 → 848.51 |
| `1-10000` | 316978.62 [304710.86–331317.49] | 319040.51 [307370.18–332605.36] | 0.99× [0.97–1.04] | 467502.41 → 467502.29 |
| `8-10000` | 917215.41 [901001.01–932685.40] | 936776.25 [925436.01–972743.61] | 0.98× [0.96–0.99] | 515227.97 → 515132.60 |
| `32-10000` | 4377759.23 [4344459.27–4412487.69] | 4322376.82 [4248594.51–4449373.59] | 1.01× [1.01–1.02] | 1610435.08 → 1384282.24 |
| `256-10000` | 5687651.90 [5598705.66–5739802.36] | 5900170.21 [5725360.49–6087738.15] | 0.96× [0.95–0.97] | 2134042.66 → 1827348.88 |
| `mixed32-10000` | 4478897.61 [4400736.97–4536090.61] | 4365079.47 [4313824.29–4405217.29] | 1.03× [1.02–1.03] | 1660372.16 → 1434130.89 |
| `batch32-10000` | 4832537.85 [4714626.25–5195901.40] | 4704545.11 [4638071.74–4807519.70] | 1.03× [1.01–1.04] | 1729605.67 → 1498494.76 |
| `many-256` | 7951.95 [7581.62–8162.34] | 7895.50 [7708.20–8181.31] | 1.01× [0.98–1.02] | 14375.16 → 13976.16 |
| `many-10000` | 499161.78 [470234.47–536600.67] | 501885.25 [470964.91–514787.08] | 1.00× [0.94–1.04] | 521133.67 → 520734.14 |
| `many64-10000` | 36941273.07 [36679172.03–37937419.32] | 36302361.90 [35907565.53–36686316.06] | 1.02× [1.01–1.02] | 73696332.33 → 69696575.33 |

After 64 reports on 10000 turns, extra live heap measured 1426584 → 1126416 B (−21.0%) for two speakers and 5338824 → 1348784 B (−74.7%) for one per turn. Moving evaluation in the latter measured 1.00× [0.94–1.04] with 521134 → 520734 B/op. Including setup and close for all 64 reports gave 1.02× [1.01–1.02]. At 10000 turns, two skewed tracks measured 1.05× [1.02–1.07] and three shuffled speakers 1.02× [1.00–1.03]. With construction and 32 reports on two tracks the ratio was 1.01× [1.01–1.02] with 1573 → 1352 KiB/op. The biggest increase was 3.7% on `256-10000`.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `many-10000` | A | `StringLatin1.hashCode` (120) | `Object[]` | 17 | 32.78 |
| `many-10000` | B | `StringLatin1.hashCode` (123) | `Map$Entry[]` | 20 | 36.25 |

Repeat the [live heap diagnostic](#out-of-order-speech-durations) using `DurationFootprint` (SHA-256 `47f99521dd05e6dbaacf13fdb9c42fe0734d551fe00fb0b9cc5353ea4709f84c`) and these JARs. Each pair gives extra heap over input alone / bytes released at close per session, four JVMs per side, in ABBA and BAAB order. Run this after building the two JARs as shown below.

| Turns | Speakers | Reports | A bytes | B bytes |
| ---: | ---: | ---: | --- | --- |
| 256 | 2 | 1 | 587/584, 588/584, 588/584, 588/584 | 591/584, 592/584, 587/584, 590/584 |
| 256 | 2 | 64 | 37159/37152, 37160/37152, 37160/37152, 37160/37152 | 29504/29496, 29504/29496, 29500/29496, 29504/29496 |
| 256 | 256 | 1 | 5689/5688, 5689/5688, 5689/5688, 5689/5688 | 5689/5688, 5689/5688, 5689/5688, 5689/5688 |
| 256 | 256 | 64 | 137584/137584, 137584/137584, 137586/137584, 137584/137584 | 35448/35448, 35448/35448, 35448/35448, 35448/35448 |
| 10000 | 2 | 1 | 584/584, 584/584, 584/584, 584/584 | 584/584, 584/584, 584/584, 584/584 |
| 10000 | 2 | 64 | 1426584/1426584, 1426584/1426584, 1426584/1426584, 1426584/1426584 | 1126416/1126416, 1126416/1126416, 1126416/1126416, 1126416/1126416 |
| 10000 | 10000 | 1 | 200568/200568, 200568/200568, 200568/200568, 200568/200568 | 200568/200568, 200568/200568, 200568/200568, 200568/200568 |
| 10000 | 10000 | 64 | 5338824/5338824, 5338824/5338824, 5338824/5338824, 5338824/5338824 | 1348784/1348784, 1348784/1348784, 1348784/1348784, 1348784/1348784 |

```sh
mkdir -p reports/local/coverage-size-heap
a=reports/local/coverage-size-base/ominicat-server/target/ominicat-server.jar
b=ominicat-server/target/ominicat-server.jar
git show 63a0fc97595a363c0973ee0395d274234c49bd19:validation/DurationFootprint.java > reports/local/coverage-size-heap/DurationFootprint.java
javac --release 17 -cp "$a" -d reports/local/coverage-size-heap reports/local/coverage-size-heap/DurationFootprint.java
for jar in "$a" "$b" "$b" "$a" "$b" "$a" "$a" "$b"; do
  java -XX:+UseSerialGC -XX:MarkSweepAlwaysCompactCount=1 -Xms512m -Xmx512m -cp "reports/local/coverage-size-heap:$jar" DurationFootprint
done
```

```sh
git worktree add --detach reports/local/coverage-size-base 63a0fc97595a363c0973ee0395d274234c49bd19
(cd reports/local/coverage-size-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/coverage-size.json --base reports/local/coverage-size-base --collect coverage-size
python3 scripts/paired_workload.py reports/performance-audit/coverage-size-2027-01-01/paired.json
```

## Reading an unchanged speaker table

A full unordered index already computes exact speech per speaker. When a new turn replaces one by the same speaker, compare that union before and after replacement. Only an unchanged total permits reuse of the immutable table. Changing speakers, even at equal duration, invalidates it. Global duration and speech still depend on overlap across speakers. They can change independently of the table.

The server at `077298e` (A) and the candidate (B) use the same probe JAR on an Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. Each of 228 fresh JMH 1.37 processes uses one caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement. Times show means and ranges over six forks per side. Ratios show means and ranges of three blocks in ABBA, BAAB, ABBA order. Each archive pins the sources and artifacts. No transport, encoding or model calls.

[Full comparisons](../reports/performance-audit/speaker-union-2027-01-01/paired.json) reuse the [moving and finite tests](#space-used-by-the-duration-index). Every evaluation compares all speaker entries. In particular, `many` still reads all values, even when no entry changed.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `skew-256` | 547.26 [537.42–577.69] | 525.18 [516.29–537.08] | 1.04× [1.02–1.06] | 696.51 → 536.51 |
| `skew-10000` | 787.34 [763.83–812.02] | 749.45 [740.42–758.01] | 1.05× [1.04–1.06] | 696.51 → 536.51 |
| `ties-256` | 524.91 [521.88–529.07] | 500.88 [495.17–508.10] | 1.05× [1.04–1.05] | 696.51 → 536.51 |
| `ties-10000` | 728.64 [711.07–742.93] | 687.34 [679.91–693.97] | 1.06× [1.04–1.07] | 696.51 → 536.51 |
| `mixed-256` | 698.94 [681.14–721.21] | 680.16 [672.09–692.33] | 1.03× [1.02–1.04] | 848.51 → 770.51 |
| `mixed-10000` | 883.95 [876.26–892.14] | 853.08 [843.39–867.88] | 1.04× [1.03–1.04] | 848.51 → 770.51 |
| `many-256` | 7787.04 [7551.88–8107.11] | 2795.25 [2751.86–2831.35] | 2.79× [2.69–2.87] | 13976.15 → 528.10 |
| `many-10000` | 508747.10 [495409.96–522213.54] | 137604.46 [136261.62–138945.55] | 3.70× [3.63–3.74] | 520734.85 → 537.85 |
| `many64-10000` | 36247246.40 [35552102.79–36664867.84] | 27669033.44 [27312818.41–27895122.18] | 1.31× [1.30–1.32] | 69696593.96 → 57211727.91 |
| `256-10000` | 5772217.92 [5628451.87–5884494.97] | 5747967.48 [5536405.95–5953575.62] | 1.00× [0.99–1.03] | 1827347.37 → 1784147.25 |
| `mixed256-10000` | 5651449.20 [5586109.27–5723674.22] | 5773434.17 [5623654.85–6328913.81] | 0.98× [0.95–1.00] | 1911450.16 → 1892443.59 |

[One-speaker lookups](../reports/performance-audit/speaker-lookup-2027-01-01/paired.json) use `SpeakerLookupProbe`. Append a distinct final transcript, evaluate the moving window, read the newest speaker and check the range, speech, silence, score, evictions, retention and table size. Check every speaker after 64 setup reports and at teardown. Each retained turn has a different speaker. Adjacent start times are exchanged. A slot repeats every window and carries an 8 ms turn. Under `variable` every slot alternates between 6 and 8 ms across windows. Under `rare` only slots divisible by 32 alternate. Under `replace` every slot except the target brings a new speaker identity. Only `steady` keeps every entry unchanged. These synthetic sizes expose the cost of building the map and do not describe typical participant counts.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `steady-256` | 5164.24 [4950.78–5396.87] | 370.41 [360.32–382.64] | 13.94× [13.92–13.97] | 14023.96 → 575.88 |
| `steady-10000` | 339513.68 [302106.23–366583.84] | 490.76 [481.56–512.36] | 692.58× [632.99–732.80] | 520815.70 → 576.34 |
| `variable-256` | 5100.15 [4892.26–5475.03] | 4585.53 [4471.72–4916.25] | 1.11× [1.10–1.13] | 14023.96 → 13967.95 |
| `variable-10000` | 348539.96 [332971.47–372475.61] | 354658.26 [335859.12–370047.12] | 0.98× [0.97–1.00] | 520817.80 → 520764.43 |
| `rare-256` | 5125.70 [4949.73–5397.45] | 537.24 [520.60–543.84] | 9.54× [9.43–9.63] | 14023.96 → 994.38 |
| `rare-10000` | 355139.15 [333548.69–377701.86] | 11505.22 [11199.61–12159.56] | 30.86× [29.99–31.58] | 520818.97 → 16858.59 |
| `replace-256` | 7045.16 [6855.40–7273.14] | 6992.67 [6781.54–7303.85] | 1.01× [1.00–1.02] | 14023.99 → 13971.47 |
| `replace-10000` | 359680.06 [343293.52–376747.00] | 353876.95 [342897.29–366449.59] | 1.02× [0.98–1.04] | 520825.60 → 520748.35 |

The steady lookup measured 13.94× [13.92–13.97] at 256 and 692.58× [632.99–732.80] at 10000, with 520816 → 576 B/op at the larger size. Reading and verifying the entire 10000-entry map measured 3.70× [3.63–3.74]. Including setup for 64 full reports measured 1.31× [1.30–1.32].

At 10000 turns the rare changes, every change and replacement cases measured 30.86× [29.99–31.58], 0.98× [0.97–1.00] and 1.02× [0.98–1.04]. The ordinary two-track skew with 256 retained turns measured 1.04× [1.02–1.06]. The largest increase was 2.2% for `mixed256-10000`.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `many-10000` | A | `StringLatin1.hashCode` (99) | `HashMap$EntryIterator` | 18 | 33.16 |
| `many-10000` | B | `StringLatin1.hashCode` (199) | `HashMap$Node` | 2 | 4.13 |
| `steady-10000` | A | `ImmutableCollections$MapN.<init>` (132) | `Object[]` | 25 | 35.86 |
| `steady-10000` | B | `IntervalCoverage.update` (140) | `String` | 20 | 30.16 |

```sh
git worktree add --detach reports/local/speaker-totals-base 077298efc6f301108b9e58df57d10444761efa2a
(cd reports/local/speaker-totals-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for trial in speaker-union speaker-lookup; do
  python3 scripts/paired_workload.py "reports/local/$trial.json" --base reports/local/speaker-totals-base --collect "$trial"
  python3 scripts/paired_workload.py "reports/performance-audit/$trial-2027-01-01/paired.json"
done
```

## Retaining the successor for ordered overlap

For nondecreasing starts, when the next interval covers the previous tail, only the difference in their start times can leave the union. The queue holds the successor itself. When the next interval ends sooner, several later intervals may cover the tail. Only this case needs a coverage record. A gap before a later overlap leaves its queue entry intact. This accounting applies independently to all turns and each speaker.

Across 144 fresh JVMs, the [overlap workloads](#rolling-speech-duration-with-overlaps) check the complete moving report. The new `varied` cases change speakers unevenly and cycle through 17 durations from 0 to 51 ms. Neither capacity is a multiple of the period. The expected per-speaker and overall unions come from independent millisecond bit sets at each phase.

Baseline `91dfe2e` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/adjacent-2027-01-01/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `gap-256` | 129.46 [128.11–131.66] | 129.70 [128.00–132.30] | 1.00× [0.99–1.01] | 584.00 → 584.00 |
| `overlap-256` | 142.84 [139.26–144.59] | 137.68 [136.52–138.83] | 1.04× [1.03–1.06] | 616.00 → 584.00 |
| `shared-256` | 147.56 [146.40–148.81] | 141.87 [140.68–143.47] | 1.04× [1.04–1.05] | 648.00 → 584.00 |
| `nested-256` | 145.13 [143.69–147.33] | 142.72 [141.86–143.99] | 1.02× [1.01–1.02] | 616.00 → 600.00 |
| `varied-256` | 177.61 [171.24–182.51] | 173.18 [171.49–177.30] | 1.03× [1.02–1.04] | 725.18 → 710.12 |
| `reversed-256` | 457.37 [454.15–464.59] | 473.48 [454.70–554.88] | 0.97× [0.90–1.01] | 536.51 → 536.51 |
| `gap-10000` | 140.01 [137.91–141.42] | 140.60 [138.66–145.27] | 1.00× [0.99–1.00] | 584.00 → 584.00 |
| `overlap-10000` | 147.75 [142.02–168.97] | 145.68 [143.18–146.80] | 1.01× [0.97–1.08] | 622.67 → 584.00 |
| `shared-10000` | 160.21 [156.30–163.72] | 153.78 [150.17–156.38] | 1.04× [1.02–1.06] | 648.00 → 584.00 |
| `nested-10000` | 151.64 [149.96–153.53] | 149.94 [146.33–154.64] | 1.01× [1.01–1.01] | 616.00 → 600.00 |
| `varied-10000` | 194.55 [186.02–223.05] | 183.93 [180.25–187.13] | 1.06× [1.02–1.11] | 731.85 → 710.12 |
| `reversed-10000` | 728.54 [633.55–780.12] | 738.72 [638.70–802.36] | 0.99× [0.91–1.09] | 536.51 → 536.51 |

With 10000 turns of 26 ms, the additional heap over input alone measured 749104 → 109200 B (−85.4%) and the moving case measured 1.04× [1.02–1.06] with 648 → 584 B/op. For 16 ms turns the same window measured 1.01× [0.97–1.08] with 623 → 584 B/op and 378208 → 58240 B (−84.6%) retained. The 256-turn case measured 1.04× [1.03–1.06]. The 10000-turn gap, nested and varied controls measured 1.00× [0.99–1.00], 1.01× [1.01–1.01] and 1.06× [1.02–1.11]. The biggest increase was 3.5% on `reversed-256`.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `shared-10000` | A | `ConversationEvaluatorProcessor.report` (34) | `String` | 60 | 82.10 |
| `shared-10000` | B | `OrderedIntervals.add` (54) | `Object[]` | 57 | 67.64 |

Repeat the [live heap diagnostic](#out-of-order-speech-durations) using `DurationFootprint` (SHA-256 `248e2ebd5196753fed57f58e31588e46b255edd93e1fd6f89e35f2893a0f518e`) with `--ordered` and these JARs. Use two alternating speakers, starts spaced 10 ms apart and 64 moving reports. Each pair gives extra heap over input alone / bytes released at close per session, four JVMs per side, in ABBA and BAAB order. Run this after building the two JARs as shown below.

| Turns | Span ms | Reports | A bytes | B bytes |
| ---: | ---: | ---: | --- | --- |
| 256 | 8 | 64 | 965/960, 962/960, 962/960, 962/960 | 964/960, 962/960, 964/960, 977/960 |
| 10000 | 8 | 64 | 1090/960, 1090/960, 1024/960, 1090/960 | 1024/960, 1090/960, 1090/960, 1024/960 |
| 256 | 16 | 64 | 10656/10656, 10656/10656, 10660/10656, 10656/10656 | 2500/2496, 2496/2496, 2496/2496, 2500/2496 |
| 10000 | 16 | 64 | 378208/378208, 378208/378208, 378208/378208, 378208/378208 | 58240/58240, 58240/58240, 58240/58240, 58240/58240 |
| 256 | 26 | 64 | 20193/20192, 20193/20192, 20193/20192, 20193/20192 | 3905/3904, 3905/3904, 3905/3904, 3905/3904 |
| 10000 | 26 | 64 | 749104/749104, 749104/749104, 749104/749104, 749104/749104 | 109200/109200, 109200/109200, 109200/109200, 109200/109200 |

```sh
mkdir -p reports/local/adjacent-heap
a=reports/local/adjacent-base/ominicat-server/target/ominicat-server.jar
b=ominicat-server/target/ominicat-server.jar
javac --release 17 -cp "$a" -d reports/local/adjacent-heap validation/DurationFootprint.java
for jar in "$a" "$b" "$b" "$a" "$b" "$a" "$a" "$b"; do
  java -XX:+UseSerialGC -XX:MarkSweepAlwaysCompactCount=1 -Xms512m -Xmx512m -cp "reports/local/adjacent-heap:$jar" DurationFootprint --ordered
done
```

The reversed control uses the unordered path after its initial setup. It measured 0.97× [0.90–1.01] and 0.99× [0.91–1.09] at 256 and 10000 turns. Given this spread, a [second run](../reports/performance-audit/adjacent-repeat-2027-01-01/paired.json) repeated the entire 144-process matrix on the same artifacts and settings. The reversed cases measured 1.01× [0.98–1.07] and 0.99× [0.98–1.01]. The shared overlap case at 10000 measured 1.04× [1.04–1.05]. Both matrices are shown separately. Run the collection command again with a different output path to repeat it.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `gap-256` | 129.41 [128.67–129.86] | 129.83 [128.03–131.52] | 1.00× [0.99–1.01] | 584.00 → 584.00 |
| `overlap-256` | 141.84 [140.29–144.33] | 138.67 [137.13–140.15] | 1.02× [1.02–1.03] | 616.00 → 584.00 |
| `shared-256` | 146.60 [144.18–152.56] | 144.04 [142.74–145.79] | 1.02× [1.01–1.03] | 648.00 → 584.00 |
| `nested-256` | 145.11 [143.06–147.50] | 143.44 [141.32–145.78] | 1.01× [1.00–1.02] | 616.00 → 600.00 |
| `varied-256` | 176.62 [174.28–179.55] | 174.23 [172.89–177.07] | 1.01× [1.01–1.02] | 725.18 → 710.12 |
| `reversed-256` | 468.27 [451.84–523.40] | 464.01 [455.52–475.34] | 1.01× [0.98–1.07] | 536.51 → 536.51 |
| `gap-10000` | 139.74 [137.25–141.83] | 141.16 [137.99–143.64] | 0.99× [0.99–0.99] | 584.00 → 584.00 |
| `overlap-10000` | 143.43 [141.06–146.27] | 143.25 [139.91–147.56] | 1.00× [0.99–1.01] | 616.00 → 584.00 |
| `shared-10000` | 159.85 [156.71–166.77] | 152.99 [148.98–156.17] | 1.04× [1.04–1.05] | 648.00 → 584.00 |
| `nested-10000` | 152.69 [149.21–155.98] | 149.87 [148.68–151.15] | 1.02× [1.00–1.03] | 616.00 → 600.00 |
| `varied-10000` | 186.47 [183.31–189.40] | 184.88 [181.09–188.95] | 1.01× [1.00–1.02] | 725.18 → 710.12 |
| `reversed-10000` | 710.24 [636.63–777.72] | 717.78 [626.11–807.68] | 0.99× [0.98–1.01] | 536.51 → 536.51 |

```sh
git worktree add --detach reports/local/adjacent-base 91dfe2e8804b9762f63581e168eb725412aa5c70
(cd reports/local/adjacent-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/adjacent.json --base reports/local/adjacent-base --collect adjacent
python3 scripts/paired_workload.py reports/performance-audit/adjacent-2027-01-01/paired.json
```

## Comparing start times during setup

The first report over a restored shuffled window can sort twice. Restore validates the supplied metrics from the retained turns, then the report sorts the window after one new turn. Both phases now use the same direct `Long.compare` comparator. The order stays stable on ties.

Baseline `eff5b79` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/first-duration-2027-01-01/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `1-256` | 8888.96 [8084.78–9685.62] | 8706.84 [7996.48–9194.83] | 1.02× [1.00–1.03] | 14232.10 → 14232.10 |
| `8-256` | 27420.19 [26612.54–27872.36] | 26216.33 [24614.39–27193.13] | 1.05× [1.02–1.08] | 22141.66 → 22141.64 |
| `1-10000` | 309782.03 [297955.98–324292.39] | 309533.21 [304308.58–329525.41] | 1.00× [0.98–1.04] | 467500.23 → 467499.65 |
| `8-10000` | 904363.47 [893900.25–927087.22] | 901644.77 [895240.48–911053.61] | 1.00× [0.99–1.01] | 515515.34 → 515515.10 |
| `32-10000` | 4219731.14 [4130146.25–4296059.09] | 4202353.17 [4186242.37–4263032.31] | 1.00× [1.00–1.01] | 1384281.19 → 1384280.94 |
| `mixed1-10000` | 529404.29 [514859.99–539268.27] | 498178.03 [492829.80–516558.76] | 1.06× [1.06–1.07] | 551296.77 → 551280.25 |
| `mixed2-10000` | 593726.57 [581215.34–602360.92] | 562555.15 [557253.62–578091.95] | 1.06× [1.04–1.07] | 552387.14 → 552363.87 |
| `mixed8-10000` | 945007.49 [936941.95–965497.31] | 920844.10 [912550.21–939769.40] | 1.03× [1.02–1.03] | 559160.09 → 559108.43 |
| `mixed32-10000` | 4296280.53 [4265615.72–4331979.28] | 4306435.78 [4268577.22–4340502.16] | 1.00× [0.99–1.00] | 1434130.17 → 1434114.16 |
| `mixed8-256` | 26372.29 [26132.37–26501.53] | 26284.76 [25879.35–27122.15] | 1.00× [1.00–1.01] | 26464.43 → 26448.39 |
| `batch8-10000` | 986270.22 [953948.26–1004013.06] | 947836.91 [938817.00–960239.63] | 1.04× [1.04–1.05] | 570664.18 → 570640.26 |
| `mixed-10000` | 858.97 [841.31–869.37] | 853.98 [842.75–866.33] | 1.01× [0.99–1.03] | 770.51 → 770.51 |
| `skew-10000` | 742.06 [724.10–754.57] | 743.84 [732.27–750.85] | 1.00× [0.99–1.01] | 536.51 → 536.51 |

The 156 processes repeat the [finite, batched and moving workloads](#out-of-order-speech-durations). A numeric count includes construction, restore, every report and close in one operation. The two rows without counts are warmed moving evaluations. For the first three-speaker report at 10000 turns, including restore, time changed from 529.40 to 498.18 µs, 1.06× [1.06–1.07] with 538 → 538 KiB/op. Two reports measured 1.06× [1.04–1.07] and eight 1.03× [1.02–1.03]. For 32 reports the ratio was 1.00× [0.99–1.00]. One report on skewed tracks measured 1.00× [0.98–1.04], eight shuffled reports on 256 turns measured 1.00× [1.00–1.01] and moving evaluations on 10000 shuffled turns measured 1.01× [0.99–1.03]. The largest mean increase was 0.2% for `skew-10000`.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `mixed1-10000` | A | `TimSort.binarySort` (73) | `HashMap$Node` | 17 | 24.87 |
| `mixed1-10000` | B | `TimSort.binarySort` (46) | `HashMap$Node` | 17 | 24.42 |

```sh
git worktree add --detach reports/local/first-duration-base eff5b7983ed5c0da11c2686e5dc50664910a5d2e
(cd reports/local/first-duration-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/first-duration.json --base reports/local/first-duration-base --collect first-duration
python3 scripts/paired_workload.py reports/performance-audit/first-duration-2027-01-01/paired.json
```

## Evaluating as a conversation grows

`LivePolicyProbe` submits a different final transcript and a turn boundary per step. Numeric prefixes time a whole session of 1, 8, 64 or 256 steps, starting empty and including evaluator creation and close. Other rows time a single step in a full 256-turn window. Rules are prebuilt. The three-rule cases use the two required phrases and the prohibited phrase from `config/conversation.yaml`. Only the first turn has the greeting and thanks. The other cases use 64 absent phrases, except `dense-8` with eight matching rules. `mixed-64` adds a question ratio. Two out of every three turns are by the target except for `even` (alternating), `mono` (all) and `none` (no target). Every step checks downstream order, eviction, score, rule status and IDs, evidence counts and start times, and duration by speaker. Computation includes these checks and excludes encoding and transport.

Baseline `e8271d8` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/live-rules-2027-01-01/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `1-3` | 346.80 [340.48–353.77] | 342.46 [337.84–345.61] | 1.01× [0.99–1.02] | 2248.00 → 2200.00 |
| `1-64` | 2875.28 [2660.73–2948.99] | 2857.82 [2801.77–2901.66] | 1.01× [0.99–1.02] | 16056.03 → 15768.03 |
| `8-3` | 2873.66 [2858.49–2896.91] | 1810.37 [1750.13–1825.38] | 1.59× [1.58–1.60] | 9080.03 → 5464.02 |
| `8-64` | 20114.10 [18488.47–20753.98] | 11890.34 [11657.69–12034.71] | 1.69× [1.64–1.73] | 76328.24 → 18952.14 |
| `64-3` | 24962.24 [24602.33–25323.86] | 15997.20 [15691.94–16662.22] | 1.56× [1.54–1.59] | 67312.29 → 34672.19 |
| `64-64` | 150762.65 [149406.08–151728.03] | 94085.60 [90208.28–99307.56] | 1.60× [1.59–1.62] | 530975.10 → 46587.77 |
| `256-3` | 85410.27 [83388.88–86698.70] | 60386.26 [55292.77–61862.76] | 1.42× [1.39–1.45] | 271153.00 → 137491.37 |
| `256-64` | 531986.43 [520224.98–538872.71] | 326703.16 [312406.45–332832.39] | 1.63× [1.61–1.67] | 2105766.27 → 142662.51 |
| `uneven-3` | 361.16 [357.83–364.35] | 255.58 [239.24–268.80] | 1.41× [1.37–1.45] | 1001.20 → 484.51 |
| `uneven-64` | 2291.06 [2126.17–2406.64] | 1469.60 [1454.67–1486.71] | 1.56× [1.53–1.61] | 8170.69 → 480.02 |
| `even-3` | 329.73 [322.24–334.29] | 245.62 [240.81–247.66] | 1.34× [1.33–1.37] | 626.19 → 484.86 |
| `even-64` | 1568.38 [1401.23–1702.53] | 1161.09 [970.58–1314.87] | 1.36× [1.27–1.53] | 1344.02 → 480.01 |
| `mono-64` | 1674.92 [1648.13–1704.59] | 1565.20 [1531.95–1611.46] | 1.07× [1.04–1.09] | 1240.02 → 376.02 |
| `none-64` | 1144.45 [1130.19–1156.82] | 696.42 [680.07–714.55] | 1.64× [1.62–1.66] | 1216.01 → 352.01 |
| `dense-8` | 1253.48 [1180.32–1306.82] | 1115.75 [1101.45–1125.51] | 1.12× [1.10–1.14] | 3137.35 → 2266.68 |
| `mixed-64` | 2482.38 [2268.34–2651.20] | 1642.26 [1578.34–1845.36] | 1.52× [1.33–1.64] | 8538.70 → 1424.02 |

Built-in phrases only depend on speaker presence and the first eight excerpts. The question rule needs the exact denominator and every question. While consecutive changes leave all target turns in place, the window updates timing and defers rule work until the next target change. An immutable list can be reused until a result changes. Expired evidence is dropped on commit. For three and 64 phrases a single turn measured 1.01× [0.99–1.02] and 1.01× [0.99–1.02]. The first 256 reports measured 1.42× [1.39–1.45] with 265 → 134 KiB/op and 1.63× [1.61–1.67] with 2056 → 139 KiB/op. Once full, the uneven workloads measured 1.41× [1.37–1.45] and 1.56× [1.53–1.61]. With 64 phrases, alternating speakers measured 1.36× [1.27–1.53] and a missing target 1.64× [1.62–1.66]. Dense hits measured 1.12× [1.10–1.14]. Adding the ratio measured 1.52× [1.33–1.64].

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `256-64` | A | `RollingEvaluation$Matches.evaluate` (196) | `byte[]` | 62 | 46.90 |
| `256-64` | B | `RollingEvaluation$Matches.evaluate` (208) | `ConversationMetrics` | 9 | 10.84 |

```sh
git worktree add --detach reports/local/live-rules-base e8271d820eb7f81d7bf76a3661da0c3e47cf0a2e
(cd reports/local/live-rules-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/live-rules.json --base reports/local/live-rules-base --collect live-rules
python3 scripts/paired_workload.py reports/performance-audit/live-rules-2027-01-01/paired.json
```

## Ordered WebSocket write groups

`WebSocketWrites` accepts only already reserved pipeline output, with at most 32 frames and 16 KiB in a group. The channel thread detaches it before any write. It flushes the first frame immediately, then every eight frames and the last partial group. A full group or a large direct write closes the group to further appends. An interrupt seals the preceding group before enqueuing the acknowledgement. The channel does not wait for new data. Each frame keeps its own write completion and byte reservation.

Compare `3d0f1d1` (A) with B on Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, 512 MiB fixed heap. Run three ABBA, BAAB, ABBA blocks per case, 180 fresh JVMs in all. `BurstRoundTrip` checks every reply on one real loopback socket, including distinct audio positions. The [disabled](../reports/performance-audit/burst-writes-2027-01-01/paired.json) and [10 s write deadline](../reports/performance-audit/burst-timed-2027-01-01/paired.json) comparisons run 768 warmups and 2048 measured exchanges per JVM. The [interrupt controls](../reports/performance-audit/burst-reset-2027-01-01/paired.json) use `ResetRoundTrip` with 1024 warmups and 4096 measurements. They retain the same reset settings across revisions. Both fixtures check normal closure and final resource counts. No model or external network is involved.

Means are across six processes per side. First and complete time run from input to the verified first or last reply. P99 is the mean of process P99s. Complete ratios show the mean and range of three paired ratios. CPU and allocation include the peer. Source, fixture and JAR hashes, startup observations and per-process tails are in the archives.

| Limit / replies | First µs A → B | First P99 µs A → B | Complete µs A → B | Complete P99 µs A → B | Complete A/B [range] | CPU µs A → B | KiB A → B |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `off/one` | 56.37 → 56.64 | 132.54 → 124.30 | 56.37 → 56.64 | 132.54 → 124.30 | 1.00 [0.99–1.01] | 208.60 → 207.86 | 0.55 → 0.56 |
| `off/four` | 56.88 → 54.83 | 116.62 → 105.08 | 64.15 → 56.63 | 134.88 → 114.18 | 1.13 [1.08–1.16] | 264.11 → 229.22 | 1.18 → 1.21 |
| `off/sixteen` | 53.33 → 54.57 | 110.71 → 105.60 | 94.51 → 69.55 | 181.86 → 142.15 | 1.36 [1.29–1.43] | 411.74 → 298.18 | 3.68 → 3.82 |
| `off/sixty-four` | 49.79 → 48.50 | 100.52 → 115.33 | 192.12 → 125.02 | 368.38 → 273.55 | 1.54 [1.51–1.56] | 555.21 → 521.41 | 14.05 → 14.25 |
| `off/audio` | 57.59 → 62.00 | 131.08 → 128.94 | 106.96 → 93.14 | 226.92 → 186.61 | 1.15 [1.09–1.21] | 482.82 → 419.60 | 32.84 → 33.23 |
| `10s/one` | 55.65 → 56.03 | 122.48 → 122.68 | 55.65 → 56.03 | 122.48 → 122.68 | 0.99 [0.98–1.00] | 205.50 → 205.02 | 0.55 → 0.56 |
| `10s/four` | 56.08 → 54.42 | 110.74 → 105.60 | 63.05 → 56.50 | 129.05 → 115.35 | 1.12 [1.11–1.12] | 261.79 → 233.45 | 1.18 → 1.23 |
| `10s/sixteen` | 52.45 → 54.22 | 105.62 → 103.49 | 93.20 → 66.58 | 178.22 → 131.85 | 1.40 [1.37–1.46] | 404.74 → 283.87 | 3.69 → 3.90 |
| `10s/sixty-four` | 49.29 → 47.36 | 97.12 → 106.84 | 192.86 → 127.30 | 361.06 → 273.62 | 1.52 [1.47–1.55] | 512.98 → 518.05 | 14.04 → 14.52 |
| `10s/audio` | 59.37 → 62.96 | 120.31 → 131.91 | 109.76 → 93.16 | 204.44 → 187.70 | 1.18 [1.14–1.22] | 493.70 → 418.92 | 32.92 → 33.25 |
| `reset/disabled` | 45.72 → 45.87 | 86.65 → 84.53 | 58.31 → 59.28 | 114.38 → 113.83 | 0.98 [0.98–0.99] | 240.76 → 240.94 | 1.36 → 1.34 |
| `reset/one` | 46.64 → 46.66 | 87.96 → 86.81 | 60.30 → 60.09 | 118.34 → 116.32 | 1.00 [0.99–1.01] | 250.07 → 246.89 | 1.49 → 1.48 |
| `reset/sixteen` | 46.71 → 46.17 | 86.72 → 87.27 | 60.30 → 59.91 | 115.68 → 116.19 | 1.01 [0.99–1.03] | 246.11 → 247.00 | 2.01 → 2.00 |
| `reset/cancel` | 46.98 → 46.76 | 87.92 → 89.41 | 61.59 → 61.96 | 118.93 → 120.28 | 0.99 [0.99–1.01] | 250.28 → 247.88 | 1.53 → 1.52 |
| `reset/repeated` | 52.89 → 52.90 | 112.31 → 109.37 | 95.05 → 94.17 | 175.50 → 166.58 | 1.01 [1.01–1.01] | 379.82 → 375.75 | 3.43 → 3.35 |

Completion improved for all multi-frame bursts. With a 10 s write budget, the 64-reply mean fell 34% and complete P99 fell 24%. Mean time to the first of 64 improved slightly, but first P99 rose by 9.72 µs with the clock enabled and 14.81 µs without it. The text echo that precedes the audio cost an extra 3.59–4.41 µs on average. See [first PCM](#first-verified-pcm-frame-in-a-burst) for audio timing. The timed 16-reply case used 30% less CPU, while the timed 64-reply case used 1% more and allocated 3.5% more. Reset completion stayed within 2% of the old mean. These results favor finishing bursts and leave room to improve first-message tails.

Separate JFR recordings for the timed 64-reply case include startup, 768 warmup and 2048 measured exchanges with both peers in one process. The table lists the leading CPU leaf with its sample count, the largest allocation weight by class and the GC count and total pause. CPU sample counts are too small to rank code paths.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `sixty-four` | A | `ObjectMapper._serializerProvider` (1) | `byte[]` | 2 | 3.68 |
| `sixty-four` | B | `StringConcatHelper.newString` (1) | `byte[]` | 2 | 3.97 |

```sh
git worktree add --detach reports/local/burst-base 3d0f1d1305e9b4e68fcae04d52190ec6812224f8
(cd reports/local/burst-base && ./mvnw -B -ntp -DskipTests package)
./mvnw -B -ntp -DskipTests package
python3 scripts/paired_transport.py reports/local/burst-writes.json --base reports/local/burst-base --collect burst-writes
python3 scripts/paired_transport.py reports/performance-audit/burst-writes-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/local/burst-timed.json --base reports/local/burst-base --collect burst-timed
python3 scripts/paired_transport.py reports/performance-audit/burst-timed-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/local/burst-reset.json --base reports/local/burst-base --collect burst-reset
python3 scripts/paired_transport.py reports/performance-audit/burst-reset-2027-01-01/paired.json
```

## A single completion per WebSocket frame

The object carrying a reserved frame now serves as its Netty `DefaultChannelPromise` as well. A listener registered before the write returns the reservation once, even for a synchronous failure. Message order, group size, flush intervals, per-write clocks and interrupt handling are unchanged.

Five comparisons use the [same fixtures and parameters](#ordered-websocket-write-groups) on Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, 512 MiB heap. The first three series isolate the completion change from grouped writes at `e27cf99` (A). The last two compare the combined implementation directly with per-message flushing at `3d0f1d1` (A). Each uses the same B build. The timed series enable a 10 s write limit. Across 300 fresh JVMs, each case runs in ABBA, BAAB, ABBA order with 768 warmups and 2048 measured exchanges or 1024 and 4096 for resets. Each column averages six process observations per side. Ratios show the mean and range across the three blocks. CPU and allocation cover the loopback peer too. Source, JAR and fixture hashes and individual rows are in the following archives.

[off](../reports/performance-audit/reply-cost-2027-01-01/paired.json) · [10s](../reports/performance-audit/reply-timed-2027-01-01/paired.json) · [reset](../reports/performance-audit/reply-reset-2027-01-01/paired.json) · [combined](../reports/performance-audit/reply-combined-2027-01-01/paired.json) · [combined-10s](../reports/performance-audit/reply-both-2027-01-01/paired.json)

| Scope / replies | First µs A → B | First P99 µs A → B | Complete µs A → B | Complete P99 µs A → B | Complete A/B [range] | CPU µs A → B | B A → B |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `off/one` | 56.38 → 55.76 | 128.82 → 123.57 | 56.38 → 55.76 | 128.82 → 123.57 | 1.01 [1.00–1.03] | 200.83 → 200.64 | 572.08 → 554.31 |
| `off/four` | 56.21 → 55.28 | 112.69 → 103.74 | 58.14 → 57.01 | 125.88 → 112.74 | 1.02 [1.00–1.05] | 235.16 → 232.31 | 1239.72 → 1172.91 |
| `off/sixteen` | 54.55 → 54.21 | 105.41 → 102.67 | 69.62 → 65.74 | 140.24 → 132.29 | 1.06 [1.03–1.09] | 297.43 → 280.02 | 3911.85 → 3654.74 |
| `off/sixty-four` | 47.47 → 47.29 | 105.77 → 102.89 | 124.35 → 120.42 | 267.19 → 261.59 | 1.03 [1.02–1.05] | 485.45 → 449.22 | 14604.19 → 13572.32 |
| `off/audio` | 62.19 → 59.24 | 133.28 → 122.31 | 91.25 → 87.99 | 183.84 → 176.88 | 1.04 [0.98–1.13] | 412.28 → 397.81 | 34012.95 → 33625.97 |
| `10s/one` | 55.94 → 55.38 | 126.97 → 121.99 | 55.94 → 55.38 | 126.97 → 121.99 | 1.01 [0.99–1.02] | 206.11 → 202.01 | 575.66 → 554.56 |
| `10s/four` | 54.72 → 55.72 | 104.91 → 105.83 | 56.70 → 57.78 | 114.17 → 119.18 | 0.98 [0.95–1.01] | 233.07 → 238.12 | 1259.17 → 1176.33 |
| `10s/sixteen` | 54.34 → 54.68 | 104.08 → 111.36 | 69.60 → 68.37 | 138.10 → 140.40 | 1.02 [0.97–1.09] | 297.02 → 291.40 | 3994.51 → 3653.80 |
| `10s/sixty-four` | 47.84 → 47.37 | 108.10 → 108.14 | 127.09 → 126.54 | 270.48 → 265.51 | 1.00 [0.99–1.01] | 512.53 → 490.28 | 14872.55 → 13563.44 |
| `10s/audio` | 67.34 → 57.42 | 161.07 → 116.32 | 98.27 → 85.98 | 228.65 → 160.36 | 1.14 [1.05–1.24] | 433.60 → 390.44 | 33910.78 → 33532.29 |
| `reset/disabled` | 46.31 → 45.42 | 86.72 → 85.06 | 59.54 → 58.68 | 115.16 → 114.51 | 1.01 [1.00–1.02] | 244.27 → 238.56 | 1378.38 → 1345.84 |
| `reset/one` | 46.37 → 46.85 | 87.10 → 86.44 | 60.08 → 60.28 | 114.83 → 114.81 | 1.00 [0.99–1.00] | 241.83 → 244.29 | 1513.63 → 1483.86 |
| `reset/sixteen` | 47.23 → 46.95 | 90.36 → 91.81 | 61.18 → 60.89 | 120.29 → 125.33 | 1.01 [0.98–1.02] | 248.43 → 250.51 | 2043.77 → 2012.02 |
| `reset/cancel` | 47.14 → 47.78 | 90.22 → 91.92 | 61.51 → 63.02 | 122.90 → 123.60 | 0.98 [0.95–1.00] | 245.60 → 249.82 | 1557.28 → 1522.44 |
| `reset/repeated` | 51.71 → 52.08 | 102.55 → 107.26 | 92.97 → 93.10 | 161.44 → 163.97 | 1.00 [0.99–1.01] | 364.38 → 369.38 | 3428.02 → 3335.76 |
| `combined/one` | 56.66 → 55.54 | 130.73 → 125.64 | 56.66 → 55.54 | 130.73 → 125.64 | 1.02 [0.98–1.06] | 204.15 → 200.34 | 561.32 → 552.05 |
| `combined/four` | 54.47 → 54.34 | 105.51 → 106.65 | 60.35 → 56.02 | 119.51 → 115.81 | 1.08 [1.07–1.08] | 250.44 → 224.28 | 1208.12 → 1173.43 |
| `combined/sixteen` | 52.75 → 55.88 | 104.12 → 110.78 | 92.74 → 69.33 | 176.43 → 144.30 | 1.34 [1.25–1.44] | 404.32 → 293.93 | 3775.73 → 3661.72 |
| `combined/sixty-four` | 49.03 → 47.71 | 98.24 → 109.43 | 185.78 → 122.00 | 349.49 → 266.28 | 1.52 [1.49–1.56] | 468.62 → 480.44 | 14374.46 → 13562.47 |
| `combined/audio` | 57.65 → 58.64 | 122.54 → 117.94 | 105.88 → 86.88 | 213.47 → 167.14 | 1.22 [1.17–1.27] | 480.96 → 394.07 | 33560.25 → 33768.10 |
| `combined-10s/one` | 55.89 → 55.51 | 124.92 → 120.41 | 55.89 → 55.51 | 124.92 → 120.41 | 1.01 [0.96–1.04] | 206.15 → 202.85 | 562.39 → 551.87 |
| `combined-10s/four` | 56.10 → 54.96 | 112.80 → 106.82 | 63.57 → 56.82 | 133.50 → 117.28 | 1.12 [1.11–1.13] | 264.92 → 233.31 | 1207.21 → 1174.90 |
| `combined-10s/sixteen` | 52.86 → 55.23 | 108.03 → 108.92 | 93.23 → 69.07 | 174.54 → 141.39 | 1.35 [1.31–1.40] | 404.71 → 295.37 | 3778.29 → 3654.70 |
| `combined-10s/sixty-four` | 49.57 → 48.19 | 100.76 → 114.88 | 192.61 → 127.45 | 362.41 → 276.08 | 1.51 [1.47–1.54] | 515.65 → 533.81 | 14371.87 → 13567.27 |
| `combined-10s/audio` | 57.09 → 59.89 | 115.11 → 125.60 | 106.66 → 88.30 | 201.25 → 170.68 | 1.21 [1.19–1.23] | 484.44 → 402.80 | 33656.75 → 33732.08 |

Reusing the promise reduced allocation in all 15 incremental controls. For 64 timed replies it saved 8.8% with almost identical first P99. Four timed replies and cancellation took 1.9% and 2.5% longer. Compared directly with the original flush policy, 64 timed replies completed 1.51× faster with 5.6% less allocation. First P99 rose 14.12 µs and CPU rose 3.5%. With the timer off, first P99 also rose 11.19 µs. Timed audio completion improved 1.21×. The preceding text echo took an extra 2.80 µs and allocation grew 0.2%. See [first PCM](#first-verified-pcm-frame-in-a-burst) for audio timing. Grouping still favors completion over the tail of the first message.

Separate JFR recordings for the timed 64-reply case include startup, 768 warmup and 2048 measured exchanges with both peers in one process. The table lists the leading CPU leaf with its sample count, the largest allocation weight by class and the GC count and total pause. CPU sample counts are too small to rank code paths.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `sixty-four` | A | `LambdaFormEditor.getInCache` (1) | `byte[]` | 2 | 3.75 |
| `sixty-four` | B | `AtomicReferenceArray.getAndSet` (1) | `byte[]` | 2 | 4.19 |

```sh
git worktree add --detach reports/local/reply-base e27cf990b0cad824a28e09ae02f8833a2e903cf6
git worktree add --detach reports/local/direct-base 3d0f1d1305e9b4e68fcae04d52190ec6812224f8
(cd reports/local/reply-base && ./mvnw -B -ntp -DskipTests package)
(cd reports/local/direct-base && ./mvnw -B -ntp -DskipTests package)
./mvnw -B -ntp -DskipTests package
python3 scripts/paired_transport.py reports/local/off.json --base reports/local/reply-base --collect reply-cost
python3 scripts/paired_transport.py reports/performance-audit/reply-cost-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/local/10s.json --base reports/local/reply-base --collect reply-timed
python3 scripts/paired_transport.py reports/performance-audit/reply-timed-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/local/reset.json --base reports/local/reply-base --collect reply-reset
python3 scripts/paired_transport.py reports/performance-audit/reply-reset-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/local/combined.json --base reports/local/direct-base --collect burst-writes
python3 scripts/paired_transport.py reports/performance-audit/reply-combined-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/local/combined-10s.json --base reports/local/direct-base --collect burst-timed
python3 scripts/paired_transport.py reports/performance-audit/reply-both-2027-01-01/paired.json
```

## First verified PCM frame in a burst

For the earlier `BurstRoundTrip` scenario named `audio`, first means the initial text echo. The new PCM cases start at the same input and stop the first timer only after validating both the unique echo and the first positioned audio frame byte for byte. The complete timer includes every frame. `pcm-16k` preserves that original burst of 16 mono 640-byte frames at 16 kHz. Other PCM labels count 960-byte frames at 24 kHz. Each frame contains 20 ms of audio. The server emits each burst without pacing or synthesis. The text controls measure through the echo first and count it among all replies.

The [10 s write timeout](../reports/performance-audit/pcm-replies-2027-01-01/paired.json), [disabled timeout](../reports/performance-audit/pcm-replies-off-2027-01-01/paired.json) and [larger text bursts with a 10 s timeout](../reports/performance-audit/long-replies-2027-01-01/paired.json) compare per-message writes at `3d0f1d1` (A) with grouped writes and a single promise at `29f6198` (B). All use the same probe classes with one exchange outstanding on a real loopback WebSocket. Each process verifies ordered bytes, `end`, close code `1000` and release of all session resources.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap. Each case runs 12 fresh JVMs in ABBA, BAAB and ABBA order. Each process warms up for 768 exchanges and measures 2048. Columns show the means of six process measurements per side including the mean of their P99s, with the mean and range of three block ratios. CPU and allocation include both peers. The archives retain per-process observations and hashes.

| Write limit / replies | First µs A → B | First P99 µs A → B | First A/B [range] | Complete µs A → B | Complete P99 µs A → B | Complete A/B [range] | CPU µs A → B | B per input A → B |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `10s/pcm-16k` | 59.33 → 64.08 | 139.11 → 137.75 | 0.93 [0.90–0.96] | 106.95 → 87.73 | 213.15 → 177.06 | 1.22 [1.19–1.27] | 483.65 → 397.89 | 33507.49 → 33556.77 |
| `10s/pcm-1` | 64.09 → 63.79 | 139.20 → 133.70 | 1.00 [1.00–1.01] | 64.25 → 63.95 | 139.40 → 133.90 | 1.00 [1.00–1.01] | 269.85 → 269.54 | 3132.70 → 3115.61 |
| `10s/pcm-4` | 59.70 → 66.24 | 130.40 → 142.94 | 0.90 [0.86–0.93] | 77.78 → 76.42 | 159.75 → 156.25 | 1.02 [0.97–1.06] | 336.67 → 326.92 | 10917.04 → 10870.30 |
| `10s/pcm-16` | 60.89 → 67.73 | 145.06 → 156.76 | 0.90 [0.85–0.93] | 120.18 → 100.60 | 234.81 → 215.38 | 1.20 [1.14–1.24] | 548.53 → 458.58 | 41610.63 → 41786.13 |
| `10s/pcm-32` | 62.67 → 69.18 | 143.19 → 165.64 | 0.91 [0.85–0.99] | 174.39 → 138.43 | 305.72 → 275.24 | 1.26 [1.22–1.32] | 659.16 → 645.69 | 82131.70 → 82281.01 |
| `off/pcm-16k` | 61.05 → 64.76 | 137.70 → 147.08 | 0.94 [0.88–1.02] | 109.92 → 88.81 | 218.13 → 188.13 | 1.24 [1.15–1.36] | 497.85 → 399.98 | 33674.00 → 33629.00 |
| `off/pcm-1` | 62.40 → 61.88 | 131.63 → 125.88 | 1.01 [0.99–1.02] | 62.57 → 62.04 | 131.89 → 126.08 | 1.01 [0.99–1.02] | 260.94 → 254.57 | 3132.58 → 3118.22 |
| `off/pcm-4` | 60.05 → 64.84 | 128.47 → 138.00 | 0.93 [0.92–0.94] | 78.72 → 74.85 | 157.84 → 152.84 | 1.05 [1.03–1.07] | 341.99 → 319.88 | 10918.62 → 10869.87 |
| `off/pcm-16` | 61.43 → 67.09 | 136.95 → 142.61 | 0.92 [0.87–0.94] | 118.29 → 99.46 | 226.84 → 196.13 | 1.19 [1.15–1.21] | 539.84 → 455.84 | 41757.85 → 41900.14 |
| `off/pcm-32` | 62.91 → 67.73 | 150.41 → 159.56 | 0.93 [0.91–0.95] | 171.91 → 140.95 | 323.09 → 269.11 | 1.22 [1.20–1.24] | 670.70 → 652.37 | 82044.50 → 82174.81 |
| `10s/text-32` | 54.33 → 54.04 | 117.33 → 112.47 | 1.01 [0.93–1.12] | 132.66 → 81.05 | 248.52 → 158.98 | 1.64 [1.52–1.80] | 502.14 → 354.40 | 7357.51 → 6954.84 |
| `10s/sixty-four` | 50.05 → 48.09 | 99.71 → 109.46 | 1.04 [1.01–1.05] | 196.77 → 127.90 | 362.91 → 277.51 | 1.54 [1.52–1.57] | 491.40 → 494.32 | 14374.96 → 13573.40 |
| `10s/text-96` | 50.30 → 49.90 | 91.58 → 100.56 | 1.01 [1.00–1.02] | 282.21 → 187.16 | 473.87 → 349.08 | 1.51 [1.50–1.52] | 577.56 → 520.71 | 21388.65 → 20317.35 |
| `10s/text-128` | 52.24 → 51.10 | 92.76 → 101.05 | 1.02 [1.00–1.04] | 363.39 → 279.91 | 589.99 → 472.08 | 1.30 [1.28–1.31] | 719.12 → 583.66 | 28407.83 → 27079.75 |
| `10s/text-256` | 56.22 → 52.83 | 90.11 → 90.56 | 1.06 [1.06–1.07] | 722.04 → 646.68 | 1028.50 → 960.32 | 1.12 [1.11–1.13] | 1277.60 → 1137.75 | 56484.51 → 54094.68 |

With a 10 s budget, a single PCM reply after the echo was essentially unchanged. Four frames cost 6.54 µs more through the first frame with no clear completion improvement across blocks. At 16 and 32 frames, 24 kHz bursts completed 1.20× and 1.26× faster, although first PCM P99 rose by 11.70 and 22.45 µs. Allocation grew less than 0.5% for the larger bursts. The same tradeoff persisted without a write deadline. For text, the completion advantage narrowed from 1.64× at 32 to 1.12× at 256. Neither path tests competing clients or paced delivery.

Separate JFR recordings for the timed 16-frame 24 kHz PCM case include startup, 768 warmup and 2048 measured exchanges with both peers in one process. The table lists the leading CPU leaf with its sample count, the largest allocation weight by class and the GC count and total pause. CPU sample counts are too small to rank code paths.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `pcm-16` | A | `ReflectionFactory.newConstructorAccessor` (1) | `byte[]` | 3 | 5.41 |
| `pcm-16` | B | `DefaultAccessorNamingStrategy$Provider.<init>` (1) | `byte[]` | 3 | 6.45 |

```sh
git worktree add --detach reports/local/burst-base 3d0f1d1305e9b4e68fcae04d52190ec6812224f8
(cd reports/local/burst-base && ./mvnw -B -ntp -DskipTests package)
./mvnw -B -ntp -DskipTests package
python3 scripts/paired_transport.py reports/local/pcm-replies.json --base reports/local/burst-base --collect pcm-replies
python3 scripts/paired_transport.py reports/performance-audit/pcm-replies-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/local/pcm-replies-off.json --base reports/local/burst-base --collect pcm-replies-off
python3 scripts/paired_transport.py reports/performance-audit/pcm-replies-off-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/local/long-replies.json --base reports/local/burst-base --collect long-replies
python3 scripts/paired_transport.py reports/performance-audit/long-replies-2027-01-01/paired.json
```

## Sharing a channel thread during long bursts

At `d86f80c` (A), a worker that filled a 32-frame task before the channel thread took it had to send every additional reply individually until the task detached. B submits up to eight separate tasks of at most 32 frames each. The combined limit stays at 16 KiB. Each leading frame, every eight subsequent frames and the tail flush immediately. Large writes and interrupt acknowledgements still seal the handoff. The worker can only append to the newest task and the channel thread detaches it under the same lock. Once detached, no subsequent worker can add to it. No deadline or output capacity setting changes.

[Text](../reports/performance-audit/group-text-2027-01-01/paired.json) measures through the unique echo and then the full burst, counting the echo. [PCM](../reports/performance-audit/group-pcm-2027-01-01/paired.json) requires the first verified positioned audio frame following the echo, with the same 16 and 24 kHz formats as the preceding study. [Interrupt](../reports/performance-audit/group-reset-2027-01-01/paired.json) measures through the first acknowledgement and then the replacement with identical reset settings. All sessions use real loopback WebSockets and synthetic input.

[Competing sockets](../reports/performance-audit/shared-loop-2027-01-01/paired.json) opens five sockets and checks the actual Netty event loop identities. `alone` has no competing request. For `same` or `other`, a second client on the same or a different loop receives its unique echo without reading ahead. Only then does timing start for a short request. First measures through that short echo, complete includes reading and verifying all remaining frames on the busy connection, in order. The number is the count after the bulk echo. Some or all may already have been written when the short request reaches the server. CPU and allocation also include preparing the competing request. For `stalled`, one 1 MiB text payload stays outstanding before and after the short request series with a 4 KiB requested send buffer and a 1 KiB requested receive buffer. Afterward the client reads and verifies that message. Every connection checks `end`, close `1000` and final resource release. Text, PCM and competing tests use a 10 s write limit.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, 512 MiB fixed heap. Per case run ABBA, BAAB, ABBA with fresh JVMs, 768 warmups and 2048 measurements each (1024 and 4096 for interrupt). The tables report means of six JVMs per side including the mean of process P99s, and the mean and range of the three block ratios. CPU and allocation include clients and server. Archives include per-process results, fixture, source and JAR hashes.

| Case | First µs A → B | First P99 µs A → B | First A/B [range] | Complete µs A → B | Complete P99 µs A → B | Complete A/B [range] | CPU µs A → B | B per input A → B |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `text/one` | 55.94 → 55.71 | 127.74 → 123.35 | 1.00 [0.99–1.02] | 55.94 → 55.71 | 127.74 → 123.35 | 1.00 [0.99–1.02] | 205.93 → 203.28 | 552.77 → 558.80 |
| `text/four` | 55.37 → 54.34 | 109.91 → 106.14 | 1.02 [1.00–1.03] | 57.42 → 56.20 | 121.10 → 115.69 | 1.02 [1.00–1.04] | 236.46 → 231.94 | 1174.44 → 1194.45 |
| `text/sixteen` | 55.30 → 56.63 | 118.80 → 121.20 | 0.98 [0.92–1.01] | 68.33 → 70.59 | 150.47 → 151.18 | 0.97 [0.95–0.99] | 290.22 → 301.30 | 3652.05 → 3737.55 |
| `text/text-32` | 54.33 → 53.02 | 113.29 → 108.53 | 1.02 [1.01–1.05] | 81.70 → 79.35 | 156.49 → 158.59 | 1.03 [0.99–1.09] | 357.06 → 346.71 | 6955.08 → 7124.22 |
| `text/sixty-four` | 47.91 → 49.91 | 108.22 → 111.61 | 0.96 [0.94–0.98] | 126.69 → 102.19 | 270.14 → 181.28 | 1.24 [1.23–1.26] | 516.42 → 448.44 | 13563.51 → 13889.54 |
| `text/text-96` | 50.45 → 49.94 | 105.10 → 112.34 | 1.01 [1.00–1.02] | 189.03 → 123.02 | 370.04 → 205.92 | 1.54 [1.52–1.55] | 535.86 → 473.89 | 20319.63 → 20674.15 |
| `text/text-128` | 51.46 → 50.39 | 106.35 → 101.58 | 1.02 [1.00–1.06] | 284.44 → 146.02 | 508.14 → 235.70 | 1.95 [1.85–2.06] | 572.82 → 423.43 | 27079.27 → 27441.05 |
| `text/text-256` | 53.00 → 55.28 | 92.08 → 101.02 | 0.96 [0.94–0.97] | 638.01 → 256.20 | 951.22 → 343.67 | 2.49 [2.46–2.52] | 1135.68 → 520.87 | 54097.25 → 54574.64 |
| `pcm-16k` | 66.96 → 64.11 | 141.92 → 132.79 | 1.04 [0.99–1.08] | 93.29 → 89.82 | 185.85 → 175.74 | 1.04 [0.99–1.07] | 421.42 → 406.69 | 33648.72 → 33726.26 |
| `pcm-1` | 62.81 → 63.47 | 129.34 → 132.59 | 0.99 [0.98–1.00] | 62.97 → 63.64 | 129.53 → 132.78 | 0.99 [0.98–1.00] | 263.84 → 267.40 | 3114.49 → 3129.71 |
| `pcm-4` | 63.74 → 63.94 | 138.08 → 137.01 | 1.00 [0.99–1.01] | 73.57 → 73.61 | 156.11 → 150.30 | 1.00 [0.98–1.01] | 316.27 → 316.08 | 10879.42 → 10891.32 |
| `pcm-16` | 66.91 → 66.27 | 154.54 → 143.53 | 1.01 [0.98–1.03] | 101.36 → 100.49 | 212.20 → 201.85 | 1.01 [0.98–1.02] | 463.70 → 460.14 | 41831.56 → 41977.60 |
| `pcm-32` | 68.09 → 66.63 | 163.88 → 153.94 | 1.02 [0.97–1.10] | 139.03 → 138.36 | 276.88 → 266.19 | 1.00 [0.99–1.02] | 648.36 → 645.88 | 82248.02 → 82213.23 |
| `reset/disabled` | 46.53 → 46.65 | 89.17 → 86.40 | 1.00 [0.98–1.01] | 60.28 → 59.65 | 118.90 → 113.86 | 1.01 [0.99–1.03] | 246.15 → 240.39 | 1345.39 → 1361.07 |
| `reset/one` | 46.67 → 47.80 | 90.17 → 89.23 | 0.98 [0.97–0.98] | 60.46 → 61.51 | 117.92 → 117.57 | 0.98 [0.98–0.99] | 244.45 → 252.13 | 1482.66 → 1499.04 |
| `reset/sixteen` | 46.96 → 47.71 | 86.63 → 89.99 | 0.98 [0.97–1.00] | 60.53 → 62.10 | 114.25 → 118.44 | 0.97 [0.97–0.99] | 246.81 → 247.23 | 2012.23 → 2026.65 |
| `reset/cancel` | 47.15 → 47.96 | 87.73 → 90.28 | 0.98 [0.98–0.99] | 61.66 → 62.65 | 117.95 → 121.12 | 0.98 [0.97–1.00] | 250.08 → 249.49 | 1521.95 → 1538.86 |
| `reset/repeated` | 53.56 → 53.11 | 111.29 → 113.69 | 1.01 [0.92–1.07] | 95.01 → 94.26 | 169.97 → 172.88 | 1.01 [0.95–1.04] | 374.16 → 360.40 | 3336.06 → 3419.54 |
| `alone` | 53.44 → 54.61 | 121.25 → 132.85 | 0.98 [0.92–1.03] | 53.44 → 54.61 | 121.25 → 132.85 | 0.98 [0.92–1.03] | 201.58 → 208.01 | 757.09 → 762.63 |
| `same-64` | 89.05 → 69.28 | 185.45 → 131.46 | 1.29 [1.26–1.31] | 91.86 → 72.07 | 189.26 → 136.00 | 1.27 [1.25–1.30] | 487.18 → 451.29 | 14754.63 → 15077.09 |
| `other-64` | 55.34 → 54.65 | 127.01 → 114.33 | 1.01 [1.00–1.02] | 77.26 → 61.03 | 188.62 → 127.14 | 1.27 [1.24–1.29] | 517.52 → 464.49 | 14755.05 → 15077.23 |
| `same-128` | 184.91 → 102.29 | 284.08 → 175.55 | 1.81 [1.81–1.81] | 189.21 → 106.31 | 289.21 → 182.27 | 1.78 [1.78–1.78] | 464.52 → 417.93 | 28252.64 → 28630.43 |
| `other-128` | 56.46 → 58.88 | 107.45 → 134.15 | 0.96 [0.90–1.01] | 231.45 → 97.41 | 411.63 → 174.70 | 2.38 [2.28–2.48] | 547.38 → 438.55 | 28268.57 → 28611.36 |
| `same-256` | 492.92 → 187.01 | 619.95 → 269.74 | 2.64 [2.58–2.68] | 499.78 → 194.29 | 628.42 → 281.80 | 2.57 [2.51–2.61] | 712.65 → 469.15 | 55275.67 → 55753.79 |
| `other-256` | 60.73 → 60.97 | 120.10 → 130.19 | 1.00 [0.96–1.05] | 620.80 → 207.44 | 913.58 → 288.28 | 2.99 [2.94–3.08] | 1204.75 → 577.87 | 55265.95 → 55730.77 |
| `same-stalled` | 52.08 → 52.11 | 129.35 → 117.43 | 1.00 [0.97–1.03] | 52.08 → 52.11 | 129.35 → 117.43 | 1.00 [0.97–1.03] | 197.62 → 196.87 | 759.69 → 764.80 |
| `other-stalled` | 51.04 → 51.98 | 114.96 → 115.50 | 0.98 [0.95–1.01] | 51.04 → 51.98 | 114.96 → 115.50 | 0.98 [0.95–1.01] | 193.09 → 197.97 | 758.58 → 769.37 |

To check first-response tails, repeat all [competing sockets](../reports/performance-audit/shared-loop-repeat-2027-01-01/paired.json) and [text](../reports/performance-audit/group-text-repeat-2027-01-01/paired.json) rows in 204 additional JVMs with matching source, class, artifact, JVM and host metadata. The first two columns compare first-response P99 in the two series. Other columns refer to the repeat. P99 ratios show the range across the same three paired blocks.

| Case | Original first P99 µs | Repeat first P99 µs | P99 A/B [range] | First µs | Complete µs | Complete A/B [range] | B per input |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `alone` | 121.25 → 132.85 | 113.07 → 116.38 | 0.97 [0.92–1.00] | 52.12 → 52.73 | 52.12 → 52.73 | 0.99 [0.96–1.02] | 759.21 → 763.61 |
| `same-64` | 185.45 → 131.46 | 181.56 → 135.21 | 1.34 [1.28–1.40] | 90.64 → 70.30 | 93.48 → 73.08 | 1.28 [1.24–1.30] | 14738.76 → 15070.60 |
| `other-64` | 127.01 → 114.33 | 125.97 → 122.17 | 1.04 [0.91–1.15] | 56.32 → 58.70 | 79.44 → 66.12 | 1.21 [1.09–1.31] | 14757.55 → 15065.74 |
| `same-128` | 284.08 → 175.55 | 277.91 → 172.20 | 1.61 [1.59–1.64] | 183.06 → 102.20 | 187.42 → 106.24 | 1.76 [1.76–1.77] | 28257.64 → 28622.87 |
| `other-128` | 107.45 → 134.15 | 105.51 → 125.42 | 0.84 [0.81–0.89] | 56.46 → 57.25 | 232.68 → 95.84 | 2.43 [2.42–2.44] | 28259.91 → 28636.36 |
| `same-256` | 619.95 → 269.74 | 674.85 → 261.09 | 2.58 [2.40–2.93] | 491.14 → 186.92 | 498.27 → 193.91 | 2.57 [2.55–2.61] | 55276.42 → 55753.82 |
| `other-256` | 120.10 → 130.19 | 102.33 → 126.93 | 0.81 [0.75–0.85] | 59.64 → 60.61 | 623.57 → 206.05 | 3.03 [2.95–3.07] | 55276.50 → 55718.26 |
| `same-stalled` | 129.35 → 117.43 | 111.22 → 148.87 | 0.81 [0.53–0.96] | 51.93 → 55.05 | 51.93 → 55.05 | 0.95 [0.84–1.02] | 761.83 → 763.57 |
| `other-stalled` | 114.96 → 115.50 | 116.31 → 115.25 | 1.01 [0.98–1.05] | 51.63 → 51.93 | 51.63 → 51.93 | 0.99 [0.98–1.02] | 757.68 → 766.53 |
| `one` | 127.74 → 123.35 | 126.78 → 121.06 | 1.05 [1.00–1.11] | 55.92 → 55.96 | 55.92 → 55.96 | 1.00 [0.98–1.02] | 553.33 → 556.49 |
| `four` | 109.91 → 106.14 | 104.17 → 111.27 | 0.94 [0.88–1.01] | 55.16 → 56.03 | 56.98 → 58.04 | 0.98 [0.97–0.99] | 1173.90 → 1188.40 |
| `sixteen` | 118.80 → 121.20 | 103.43 → 114.06 | 0.91 [0.81–0.99] | 54.33 → 56.03 | 66.72 → 67.82 | 0.99 [0.95–1.04] | 3655.89 → 3738.02 |
| `text-32` | 113.29 → 108.53 | 109.47 → 109.30 | 1.00 [0.97–1.05] | 53.53 → 53.50 | 80.19 → 81.13 | 0.99 [0.96–1.03] | 6955.13 → 7121.72 |
| `sixty-four` | 108.22 → 111.61 | 107.78 → 114.53 | 0.94 [0.88–1.01] | 47.65 → 50.84 | 127.04 → 103.57 | 1.23 [1.17–1.26] | 13569.99 → 13892.81 |
| `text-96` | 105.10 → 112.34 | 98.50 → 121.13 | 0.81 [0.76–0.86] | 49.89 → 50.66 | 183.92 → 125.02 | 1.47 [1.45–1.49] | 20323.18 → 20656.22 |
| `text-128` | 106.35 → 101.58 | 98.71 → 102.75 | 0.96 [0.93–1.03] | 50.68 → 50.19 | 278.38 → 144.82 | 1.92 [1.91–1.93] | 27086.20 → 27438.32 |
| `text-256` | 92.08 → 101.02 | 89.96 → 98.47 | 0.91 [0.89–0.94] | 52.78 → 54.58 | 640.22 → 256.82 | 2.49 [2.49–2.50] | 54083.67 → 54581.13 |

The 256-frame text burst finished 2.49× faster in both series, with about 54% less process CPU in the first and about 0.9% more allocation. Its first echo P99 rose by about 9 µs each time. The one-frame mean stayed within 1%, while sixteen frames took 3.3% and 1.6% longer. PCM completion changed by less than 4%. With a single timed interrupt the replacement took an extra 1.05 µs and about 16 more bytes, including a separate acknowledgement task.

At 256 replies the short request sharing a loop took about 187 µs instead of 492 µs in both series. Its P99 fell by more than half. A short request on a different loop had nearly unchanged mean latency, but P99 rose for both 128 and 256. At 128 it rose by 26.70 and 19.91 µs. The stalled connection control on the same loop had a higher P99 only on repeat. These are closed-loop exchanges. Completing the preceding burst sooner also increases the rate of the next requests. Compare again with a fixed minimum start interval before inferring the effect at the same load.

Separate JFR recordings for the competing 256-frame case on one loop include startup, 768 warmup and 2048 measured exchanges with both peers in one process. The table lists the leading CPU leaf with its sample count, the largest allocation weight by class and the GC count and total pause. CPU sample counts are too small to rank code paths.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `same-256` | A | `VarHandleReferences$Array.getAndSet` (1) | `byte[]` | 3 | 6.04 |
| `same-256` | B | `InternalThreadLocalMap.get` (2) | `byte[]` | 3 | 6.31 |

```sh
git worktree add --detach reports/local/before-groups d86f80ce42350ebf055e35acc6729086882227c2
(cd reports/local/before-groups && ./mvnw -B -ntp -DskipTests package)
./mvnw -B -ntp -DskipTests package
python3 scripts/paired_transport.py reports/local/group-text.json --base reports/local/before-groups --collect group-text
python3 scripts/paired_transport.py reports/performance-audit/group-text-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/local/group-pcm.json --base reports/local/before-groups --collect group-pcm
python3 scripts/paired_transport.py reports/performance-audit/group-pcm-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/local/group-reset.json --base reports/local/before-groups --collect group-reset
python3 scripts/paired_transport.py reports/performance-audit/group-reset-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/local/shared-loop.json --base reports/local/before-groups --collect shared-loop
python3 scripts/paired_transport.py reports/performance-audit/shared-loop-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/local/shared-loop-repeat.json --base reports/local/before-groups --collect shared-loop
python3 scripts/paired_transport.py reports/performance-audit/shared-loop-repeat-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/local/group-text-repeat.json --base reports/local/before-groups --collect group-text
python3 scripts/paired_transport.py reports/performance-audit/group-text-repeat-2027-01-01/paired.json
```

## Socket timing at comparable request rates

A faster batch can also increase the next request rate. Reuse the exact server JARs from the [prior comparison](#sharing-a-channel-thread-during-long-bursts) at `d86f80c` (one task before fallback) and `1b0eb6b` (up to eight). Both use the same new probe classes. Change only the interval between the start of one request pair and the next. Every pair verifies the bulk echo, sends a short request on the same or a different event loop, verifies its echo and reads the remaining burst in order. `alone` and `stalled` time only the short requests, with a separate 1 MiB write held throughout the stalled series. Both check closure and release of all five connections.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap. ABBA, BAAB, ABBA per row with 768 warmups and 2048 measurements per JVM. Short time starts after the bulk echo. Complete time includes reading the rest of the burst. Both exclude the wait between pairs. Rates use the full elapsed measurement window including those waits. CPU and allocation count the whole process. Report the mean of six JVMs per side (also for P99), ranges across JVMs for rates and across three paired blocks for ratios. Each archive includes per-process results and source, fixture and artifact hashes.

[No pacing](../reports/performance-audit/free-loop-2027-01-01/paired.json) starts a new pair after all messages have been verified.

| Peer | Pairs/s A | Pairs/s B | Short µs | Short P99 µs | P99 A/B [range] | Complete µs | Complete A/B [range] | CPU µs | B per pair |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `alone` | 18851.58 [18314.87–19242.94] | 18529.21 [16673.22–19299.79] | 52.82 → 53.85 | 116.47 → 129.85 | 0.92 [0.73–1.02] | 52.82 → 53.85 | 0.98 [0.94–1.01] | 201.55 → 205.32 | 758.07 → 766.09 |
| `same-128` | 4203.23 [4094.27–4269.60] | 6365.46 [6212.09–6448.00] | 183.43 → 104.09 | 280.13 → 177.94 | 1.57 [1.54–1.60] | 187.66 → 108.10 | 1.74 [1.72–1.77] | 437.68 → 418.89 | 28247.05 → 28629.16 |
| `other-128` | 3501.10 [3413.18–3559.40] | 6235.38 [5158.87–6976.66] | 56.98 → 65.51 | 104.90 → 155.72 | 0.70 [0.52–0.85] | 235.59 → 106.38 | 2.24 [1.92–2.50] | 554.28 → 445.66 | 28249.21 → 28620.98 |
| `same-256` | 1824.44 [1813.54–1840.94] | 4025.55 [3913.88–4119.26] | 486.73 → 187.97 | 622.43 → 261.01 | 2.38 [2.38–2.39] | 493.46 → 194.89 | 2.53 [2.52–2.55] | 708.72 → 476.29 | 55276.07 → 55721.72 |
| `other-256` | 1480.16 [1431.95–1514.10] | 3853.83 [3817.42–3913.12] | 61.30 → 60.14 | 121.91 → 122.29 | 1.01 [0.80–1.32] | 622.06 → 204.55 | 3.04 [3.02–3.05] | 1196.43 → 589.47 | 55282.78 → 55775.94 |
| `same-stalled` | 19342.07 [18616.57–19788.76] | 19185.79 [19047.21–19373.67] | 51.49 → 51.90 | 114.51 → 117.26 | 0.98 [0.93–1.04] | 51.49 → 51.90 | 0.99 [0.98–1.01] | 195.76 → 197.79 | 759.93 → 764.37 |
| `other-stalled` | 19314.82 [18927.44–19810.02] | 18882.29 [17059.37–19403.34] | 51.56 → 52.84 | 115.49 → 115.51 | 1.00 [0.92–1.12] | 51.56 → 52.84 | 0.98 [0.94–1.02] | 195.41 → 201.22 | 758.98 → 766.62 |

[Minimum interval](../reports/performance-audit/rate-loop-2027-01-01/paired.json) leaves at least 1.5 ms between starts. Late starts shift later requests, with no catch-up burst. This caps the sending rate without synchronizing clocks across machines. Read the observed rates to assess how closely the loads match.

| Peer | Pairs/s A | Pairs/s B | Short µs | Short P99 µs | P99 A/B [range] | Complete µs | Complete A/B [range] | CPU µs | B per pair |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `alone` | 475.54 [474.52–476.83] | 475.11 [472.90–475.90] | 235.89 → 235.10 | 614.56 → 632.31 | 0.98 [0.84–1.18] | 235.89 → 235.10 | 1.00 [0.98–1.04] | 571.23 → 559.23 | 761.49 → 763.16 |
| `same-128` | 538.46 [529.88–547.01] | 522.31 [519.23–525.83] | 614.37 → 440.29 | 1249.94 → 849.67 | 1.47 [1.45–1.51] | 630.31 → 458.05 | 1.38 [1.35–1.41] | 1079.40 → 942.05 | 28250.11 → 28633.06 |
| `other-128` | 544.71 [541.48–548.77] | 511.15 [509.35–513.21] | 186.55 → 192.68 | 468.60 → 463.91 | 1.01 [0.89–1.19] | 657.10 → 371.28 | 1.77 [1.75–1.80] | 1449.83 → 1086.25 | 28236.53 → 28631.88 |
| `same-256` | 588.66 [587.50–590.36] | 536.17 [533.83–540.37] | 937.36 → 568.90 | 1275.38 → 1178.35 | 1.08 [1.07–1.09] | 957.32 → 593.53 | 1.61 [1.59–1.63] | 1249.06 → 1113.61 | 55280.22 → 55720.77 |
| `other-256` | 590.98 [585.41–595.77] | 531.79 [528.00–537.08] | 128.98 → 179.36 | 254.67 → 393.97 | 0.65 [0.61–0.69] | 1028.39 → 544.24 | 1.89 [1.87–1.93] | 1646.81 → 1380.74 | 55281.60 → 55758.09 |
| `same-stalled` | 474.62 [473.89–474.99] | 475.02 [472.93–475.91] | 240.70 → 229.99 | 668.25 → 609.19 | 1.10 [1.06–1.14] | 240.70 → 229.99 | 1.05 [1.02–1.06] | 570.42 → 574.52 | 759.55 → 763.11 |
| `other-stalled` | 474.95 [473.85–475.89] | 474.88 [472.54–479.01] | 229.40 → 236.02 | 587.03 → 597.85 | 0.98 [0.92–1.03] | 229.40 → 236.02 | 0.97 [0.92–1.01] | 578.07 → 586.01 | 760.67 → 767.76 |

Without pacing, the other-loop 128-reply case rose from 3501 to 6235 pairs per second and short P99 increased by 50.82 µs. The minimum interval reduced that P99 gap to −4.69 µs, with actual rates of 545 and 511. This does not isolate a rate effect. With 256 replies on another loop, short P99 increased by 139.30 µs despite 10% fewer pairs per second. On a shared loop, both the short request and complete exchange were faster under both policies. The blocked-reader controls had similar rates.

Even an isolated echo costs about 235 µs with the minimum interval and about 53 µs without it on this machine. Time waiting to start is excluded, but task scheduling and idle intervals can affect response latency. Match rates and compare within one policy. Absolute start targets with missed slots counted would test for any remaining imbalance.

Separate JFR recordings for the spaced 128-frame case on another loop include startup, 768 warmup and 2048 measured exchanges with both peers in one process. The table lists the leading CPU leaf with its sample count, the largest allocation weight by class and the GC count and total pause. CPU sample counts are too small to rank code paths.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `other-128` | A | `NioEventLoop.run` (2) | `byte[]` | 3 | 14.36 |
| `other-128` | B | `Base64Variant.<init>` (1) | `byte[]` | 2 | 4.24 |

```sh
git worktree add --detach reports/local/before-groups d86f80ce42350ebf055e35acc6729086882227c2
(cd reports/local/before-groups && ./mvnw -B -ntp -DskipTests package)
./mvnw -B -ntp -DskipTests package
for workload in free-loop rate-loop; do
  python3 scripts/paired_transport.py "reports/local/$workload.json" --base reports/local/before-groups --collect "$workload"
  python3 scripts/paired_transport.py "reports/performance-audit/$workload-2027-01-01/paired.json"
done
```

## Socket timing at 500 scheduled starts per second

With a [minimum start interval](#socket-timing-at-comparable-request-rates), different sleep durations still produced different rates. This [fixed schedule](../reports/performance-audit/fixed-loop-2027-01-01/paired.json) uses the same server artifacts, `d86f80c` (A) and `1b0eb6b` (B), in all seven cases. One validation client targets a new pair every 2 ms with `Thread.onSpinWait()`. Slow exchanges and client descheduling skip slots. No missed pair is replayed. The timer for a short request starts after the bulk echo. Complete includes verifying all remaining frames. The stopped reader withholds the same 1 MiB reply, then reads and verifies it. Every connection closes with `1000` and all reservations are released.

The active wait is confined to the probe. CPU includes spinning, so it cannot estimate server CPU. Latency excludes the wait. The client sets a new time origin at the first measured pair. Each JVM measures 2048 pairs and at least 2047 intervals, so a rate slightly over 500 is possible. The archive checks elapsed time against every interval, including skipped slots. The count of skipped slots is the sum across six JVMs per side. Report P99 as the mean of six process P99s. Rates show the mean and range across those JVMs and ratios show the mean and range across three blocks. Read other columns as A → B means.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap, ABBA, BAAB, ABBA per case. Each of the 84 fresh JVMs warms up with 768 pairs. Source, fixture, class and JAR hashes and individual results are in the archive. Compare within a sending policy because active waiting can also change scheduling and processor idle states.

| Peer | Pairs/s A | Pairs/s B | Skipped slots | Short µs | Short P99 µs | P99 A/B [range] | Complete µs | Complete A/B [range] | CPU µs | B per pair |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `alone` | 500.23 [500.22–500.23] | 500.23 [500.23–500.23] | 0 → 0 | 137.99 → 133.68 | 211.79 → 205.82 | 1.03 [0.94–1.10] | 137.99 → 133.68 | 1.03 [1.02–1.04] | 2136.51 → 2136.58 | 761.41 → 765.71 |
| `same-128` | 499.96 [499.95–499.96] | 500.13 [499.97–500.22] | 6 → 2 | 224.28 → 113.57 | 310.19 → 164.90 | 1.88 [1.85–1.94] | 230.59 → 120.05 | 1.92 [1.91–1.93] | 2064.80 → 2059.43 | 28247.21 → 28641.19 |
| `other-128` | 499.95 [499.95–499.96] | 500.17 [499.96–500.22] | 6 → 1 | 99.22 → 88.97 | 148.03 → 149.24 | 0.99 [0.94–1.09] | 281.93 → 102.87 | 2.74 [2.71–2.79] | 2148.37 → 2105.28 | 28248.50 → 28625.19 |
| `same-256` | 500.16 [500.15–500.17] | 500.20 [500.20–500.21] | 0 → 0 | 606.91 → 198.14 | 681.21 → 249.50 | 2.73 [2.64–2.82] | 617.02 → 209.32 | 2.95 [2.91–3.00] | 2081.29 → 2097.56 | 55279.79 → 55755.66 |
| `other-256` | 500.09 [499.89–500.14] | 500.21 [500.20–500.21] | 1 → 0 | 100.00 → 84.72 | 149.36 → 136.59 | 1.10 [1.00–1.24] | 807.89 → 224.21 | 3.60 [3.59–3.61] | 2310.93 → 2201.87 | 55257.23 → 55759.35 |
| `same-stalled` | 500.15 [499.74–500.23] | 500.23 [500.23–500.23] | 2 → 0 | 112.13 → 111.40 | 194.40 → 192.85 | 1.01 [0.86–1.14] | 112.13 → 111.40 | 1.01 [0.98–1.03] | 2160.49 → 2152.06 | 759.01 → 763.39 |
| `other-stalled` | 500.23 [500.23–500.23] | 500.23 [500.22–500.23] | 0 → 0 | 110.82 → 110.06 | 186.71 → 183.94 | 1.02 [0.96–1.05] | 110.82 → 110.06 | 1.01 [0.99–1.02] | 2168.21 → 2152.10 | 761.39 → 765.28 |

All 84 processes delivered 499.74 to 500.23 pairs per second. A skipped 15 slots and B skipped 3 across 86016 measured pairs per side. At 256 replies on a shared loop, short-request P99 fell from 681.21 to 249.50 µs and complete time improved 2.95×. On a separate loop, short-request P99 fell by 12.77 µs. At 128 on separate loops the difference was +1.21 µs and paired ratios spanned 1. Both stopped-reader controls had nearly unchanged mean latency. Allocation rose by about 0.9% at 256 replies.

The higher independent-loop tails seen with other sending policies did not consistently reproduce at this rate. Matching the rate also changed how the client waited. These trials cannot assign the difference to rate alone or predict latency under another scheduler.

Separate JFR recordings for the fixed 256-frame case on another loop include startup, 768 warmup and 2048 measured exchanges with both peers in one process. The table lists the leading CPU leaf with its sample count, the largest allocation weight by class and the GC count and total pause. CPU sample counts are too small to rank code paths.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `other-256` | A | `SharedLoopRoundTrip$1.prepare` (7) | `byte[]` | 3 | 6.36 |
| `other-256` | B | `SharedLoopRoundTrip$1.prepare` (13) | `byte[]` | 3 | 6.08 |

```sh
git worktree add --detach reports/local/before-groups d86f80ce42350ebf055e35acc6729086882227c2
(cd reports/local/before-groups && ./mvnw -B -ntp -DskipTests package)
./mvnw -B -ntp -DskipTests package
python3 scripts/paired_transport.py reports/local/fixed-loop.json --base reports/local/before-groups --collect fixed-loop
python3 scripts/paired_transport.py reports/performance-audit/fixed-loop-2027-01-01/paired.json
```

## Deadlines between processor calls

When an input and `end` were accepted before the drain expired, the worker could still call a new processor after expiry if the event loop was delayed. `DelayedDeadlineTest` reproduces five cases at `50f6ad1`. They cover a queued input and `end`, a synchronous emission into an async processor, a delayed callback and a second reset hook under either clock. The guard checks before calling a stage, preserves the asynchronous interface, and lets reverse cleanup run. Sessions with both clocks disabled do not install a wrapper. Already running plugins still need to cooperate with cancellation. Each test checks the winning phase, close `1011`, reuse of the only admission slot and a successful close `1000`.

The [construction](../reports/performance-audit/entry-assembly-2027-01-01/paired.json) and [reset](../reports/performance-audit/entry-reset-2027-01-01/paired.json) archives compare `50f6ad1` (A) with the guarded worker (B) on loopback TCP. Each pins source, class and JAR hashes. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap. Twelve independent JVMs per row, ABBA, BAAB, ABBA. Means and ranges cover six JVMs per side, ratios cover three blocks. The other columns give A → B averages. CPU and allocation include both peers. Cold time covers the first warmup.

`SessionRoundTrip` uses 64 warmups and 192 measured connections per JVM. One, four or sixteen stages echo text. `delay` waits 5 ms in one factory. Each clock for initialization, reset and drain is set to ten seconds. First response is a verified pong. Total time runs from connect through the verified echo, `end`, close code `1000`, stage counts and resource release.

| Case | Full A µs | Full B µs | A/B | First µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 710.80 [689.98–725.95] | 722.49 [708.08–743.02] | 0.98 [0.96–1.00] | 513.68 → 522.52 | 1222.79 → 1452.22 | 1699.25 → 1769.05 | 31.52 → 31.53 | 46.23 → 45.83 |
| `four` | 727.80 [704.29–748.50] | 725.11 [713.62–736.82] | 1.00 [1.00–1.01] | 530.27 → 525.64 | 1329.68 → 1349.28 | 1755.59 → 1754.26 | 32.04 → 32.14 | 45.55 → 46.75 |
| `sixteen` | 719.39 [690.57–731.59] | 728.62 [719.41–739.09] | 0.99 [0.97–1.00] | 519.36 → 529.79 | 1374.15 → 1391.58 | 1873.11 → 1839.00 | 34.19 → 34.58 | 45.81 → 45.88 |
| `delay` | 9039.27 [8872.72–9132.56] | 9024.65 [8798.25–9200.44] | 1.00 [0.98–1.02] | 1422.43 → 1392.83 | 12367.43 → 12443.11 | 4656.29 → 4607.46 | 31.52 → 31.55 | 52.38 → 53.25 |

The first series showed a higher P99 for one stage. A [second series](../reports/performance-audit/entry-assembly-repeat-2027-01-01/paired.json) repeats all four setup cases on the same two JARs with the same settings. Each JVM contributes only 192 connections. Its P99 is sensitive to the second slowest exchange.

| Case | Full A µs | Full B µs | A/B | First µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 708.44 [697.97–719.76] | 717.40 [690.53–738.83] | 0.99 [0.97–1.01] | 510.52 → 519.25 | 1342.17 → 1361.51 | 1707.18 → 1737.46 | 31.52 → 31.57 | 46.50 → 46.28 |
| `four` | 721.93 [712.66–731.66] | 720.73 [701.59–736.69] | 1.00 [0.99–1.01] | 524.54 → 523.92 | 1420.14 → 1470.50 | 1732.26 → 1729.64 | 32.05 → 32.12 | 46.06 → 47.21 |
| `sixteen` | 733.44 [719.51–745.96] | 722.12 [709.56–736.63] | 1.02 [1.00–1.04] | 533.45 → 525.18 | 1383.37 → 1467.47 | 1845.99 → 1790.14 | 34.21 → 34.55 | 46.64 → 46.31 |
| `delay` | 8953.95 [8851.73–9076.02] | 8972.27 [8789.29–9193.11] | 1.00 [0.99–1.00] | 1371.58 → 1389.14 | 12268.38 → 12185.31 | 4537.98 → 4619.08 | 31.52 → 31.56 | 52.31 → 52.75 |

`ResetRoundTrip` keeps one upgraded connection through 1024 warmups and 4096 measured exchanges per JVM. The ten-second drain remains enabled even in `disabled`, which disables only the reset clock. Other rows set reset to ten seconds. First is the first interrupt acknowledgement, total includes the replacement echo. The [interrupt matrix](#deadlines-when-a-worker-fails) describes each case.

| Case | Full A µs | Full B µs | A/B | First µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `disabled` | 60.12 [57.74–62.67] | 60.49 [58.00–64.17] | 0.99 [0.98–1.02] | 46.51 → 47.08 | 118.49 → 118.06 | 237.58 → 246.37 | 1.35 → 1.35 | 0.80 → 0.83 |
| `one` | 61.26 [59.49–62.91] | 61.24 [60.81–62.13] | 1.00 [1.00–1.00] | 47.26 → 47.13 | 119.92 → 118.33 | 241.75 → 251.35 | 1.46 → 1.46 | 1.05 → 0.99 |
| `sixteen` | 61.08 [60.07–62.01] | 61.21 [60.03–64.73] | 1.00 [0.98–1.02] | 47.59 → 47.24 | 116.92 → 120.21 | 247.71 → 251.47 | 1.98 → 1.98 | 1.10 → 0.95 |
| `cancel` | 62.99 [60.99–70.97] | 62.99 [61.11–65.03] | 1.00 [0.97–1.04] | 47.57 → 48.07 | 125.35 → 123.06 | 245.34 → 252.54 | 1.51 → 1.51 | 1.08 → 1.00 |
| `repeated` | 92.72 [91.54–93.90] | 93.97 [93.23–94.96] | 0.99 [0.98–0.99] | 52.02 → 52.42 | 162.35 → 163.67 | 359.81 → 362.44 | 3.33 → 3.34 | 1.49 → 1.45 |

The [disabled guard](../reports/performance-audit/entry-plain-2027-01-01/paired.json) keeps only the ten-second write clock. `BurstRoundTrip` uses 768 warmups and 2048 measured text inputs per JVM. First covers the echo, complete includes all ordered messages.

| Case | Full A µs | Full B µs | A/B | First µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 56.12 [55.24–56.94] | 56.43 [53.70–57.95] | 0.99 [0.98–1.02] | 56.12 → 56.43 | 122.80 → 123.74 | 206.55 → 210.89 | 0.55 → 0.55 | 2.30 → 2.31 |
| `sixty-four` | 101.81 [96.82–106.91] | 101.78 [96.74–106.80] | 1.00 [0.93–1.04] | 50.59 → 51.22 | 180.96 → 183.76 | 446.22 → 450.09 | 13.58 → 13.58 | 5.94 → 5.89 |

The one-stage connection averaged 1.6% and 1.3% longer. Its P99 rose 18.8% in the first series and 1.4% in the repeat. Four- and sixteen-stage P99 also rose in both series. The size of the tail cost remains uncertain. Sixteen stages added about 0.34–0.39 KiB per setup. On a reused connection, sixteen-stage reset time changed by 0.13 µs and four consecutive interrupts by 1.25 µs. The two unguarded text paths changed by less than 1% in mean time. The reason to keep the guard is to stop expired work.

Separate full-process JFR recordings include startup and the same warmup and measurement counts. CPU names include the leading sample count. Allocation shows the top weighted class. Short recordings can have tied samples.

| Case | CPU | Allocation | GC count | Pause ms |
| --- | ---: | ---: | ---: | ---: |
| `SessionRoundTrip/sixteen` | `ConcurrentHashMap.transfer` (1) → `JarEntry.<init>` (1) | `byte[]` → `byte[]` | 3 → 3 | 5.3 → 5.8 |
| `ResetRoundTrip/sixteen` | `Handler.parseURL` (1) → `InflaterInputStream.<init>` (1) | `byte[]` → `byte[]` | 1 → 1 | 1.3 → 1.1 |

```sh
git worktree add --detach reports/local/stage-entry-base 50f6ad1c29b7691652fd033f6cbce3b5aa92c62d
(cd reports/local/stage-entry-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for workload in entry-assembly entry-reset entry-plain; do
  python3 scripts/paired_transport.py "reports/local/$workload.json" --base reports/local/stage-entry-base --collect "$workload"
  python3 scripts/paired_transport.py "reports/performance-audit/$workload-2027-01-01/paired.json"
done
python3 scripts/paired_transport.py reports/local/entry-assembly-repeat.json --base reports/local/stage-entry-base --collect entry-assembly
python3 scripts/paired_transport.py reports/performance-audit/entry-assembly-repeat-2027-01-01/paired.json
```

## One alarm per pending flush

All unfinished writes in the same bounded flush begin waiting together. At `bc4ea82` (A), each scheduled a separate Netty task. B registers one shared alarm, removes each completed promise and cancels only after the last completion or an observed expiry. A late completion can trigger timeout even before the alarm runs. New flushes never reset an earlier clock. A completed write needs no timer. A pending single write uses no array.

`WriteClockTest` freezes Netty time and checks out-of-order completion, cancellation, failure, a late loop and overlapping flushes. A weak-reference check keeps one promise pending while its completed sibling is collected. Keeping the completed reference made this test fail. With 512 stalled writes in groups of eight, the scheduled count went from 512 to 64 and returned to zero. In `WriteBacklogTest`, a real socket stops reading a 1 MiB message. The worker queues 256 more replies before the channel loop resumes. Each of eight tasks flushes 1, 8, 8, 8 and 7 messages. With one idle timer and the initial blocked write included, scheduled tasks fell from 258 to 42. After reading all messages in order, the test checks the idle timer alone remains, pending bytes are zero, and close is `1000`. With the candidate handler and write deadline enabled, the isolated socket check passed 40 consecutive repetitions each on Java 17, 21 and 25.

The [Netty handler trial](../reports/performance-audit/write-clock-2027-01-01/paired.json) uses a frozen `EmbeddedChannel` clock. `pending` holds every write, `ready` completes inside the outbound handler, `mixed` completes alternate writes and `single` flushes after each write. Other cases flush at most eight at a time. Registration includes promise creation, submission and flush. Complete includes releasing the outstanding promises in reverse order and draining tasks. Any unexpected early or late timeout fails the trial. A single isolated registration sometimes took zero clock ticks, so the smallest case uses eight writes. `single-8` flushes each one separately. Eight writes use 524288 warmups and 1048576 measurements. Larger cases use 16384 and 32768.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap. Each row uses twelve fresh JVMs ordered ABBA, BAAB, ABBA. Read A → B as means across six processes per side, including P99. Ratios show the mean and range of three paired blocks. Source, fixture, class and JAR hashes and per-process measurements are in the archives.

| Writes | Registration µs | Cycle µs | Cycle A/B [range] | Cycle P99 µs | CPU µs | B per cycle |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `single-8` | 0.38 → 0.38 | 0.55 → 0.55 | 1.01 [1.00–1.02] | 0.92 → 0.94 | 0.59 → 0.59 | 1280.00 → 1280.00 |
| `pending-8` | 0.34 → 0.27 | 0.51 → 0.41 | 1.23 [1.23–1.24] | 0.95 → 1.30 | 0.54 → 0.44 | 1280.00 → 528.00 |
| `ready-8` | 0.24 → 0.24 | 0.26 → 0.26 | 1.00 [0.99–1.01] | 1.09 → 1.12 | 0.29 → 0.29 | 384.00 → 384.00 |
| `ready-256` | 7.31 → 7.33 | 7.69 → 7.71 | 1.00 [0.99–1.01] | 12.41 → 12.64 | 7.86 → 7.88 | 12288.01 → 12288.01 |
| `mixed-256` | 9.25 → 8.84 | 11.78 → 11.13 | 1.06 [1.05–1.07] | 17.31 → 16.22 | 12.07 → 11.44 | 26624.01 → 16896.01 |
| `pending-256` | 10.66 → 9.08 | 15.63 → 13.61 | 1.15 [1.11–1.19] | 23.54 → 19.26 | 16.28 → 13.90 | 40960.01 → 16896.01 |
| `pending-512` | 20.37 → 17.09 | 30.42 → 25.64 | 1.19 [1.16–1.21] | 40.65 → 34.76 | 31.57 → 26.06 | 81920.01 → 33792.01 |
| `single-256` | 11.28 → 11.50 | 16.32 → 16.53 | 0.99 [0.98–1.01] | 22.31 → 22.70 | 16.99 → 17.21 | 40960.01 → 40960.01 |

A [second series](../reports/performance-audit/write-clock-repeat-2027-01-01/paired.json) repeats the entire handler matrix with identical source, JARs and settings.

| Writes | Registration µs | Cycle µs | Cycle A/B [range] | Cycle P99 µs | CPU µs | B per cycle |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `single-8` | 0.39 → 0.38 | 0.57 → 0.56 | 1.02 [1.01–1.02] | 1.01 → 0.99 | 0.60 → 0.60 | 1280.00 → 1280.00 |
| `pending-8` | 0.34 → 0.27 | 0.51 → 0.42 | 1.22 [1.21–1.23] | 0.85 → 1.34 | 0.55 → 0.45 | 1280.00 → 528.00 |
| `ready-8` | 0.24 → 0.24 | 0.27 → 0.27 | 1.00 [0.99–1.01] | 1.10 → 1.08 | 0.29 → 0.29 | 384.00 → 384.00 |
| `ready-256` | 7.56 → 7.55 | 7.94 → 7.93 | 1.00 [1.00–1.01] | 13.12 → 12.50 | 8.10 → 8.10 | 12288.01 → 12288.01 |
| `mixed-256` | 9.49 → 9.53 | 12.08 → 11.87 | 1.02 [0.98–1.05] | 17.78 → 16.95 | 12.38 → 12.17 | 26624.01 → 16896.01 |
| `pending-256` | 10.57 → 9.07 | 15.63 → 13.70 | 1.14 [1.07–1.18] | 23.36 → 19.14 | 16.31 → 13.99 | 40960.01 → 16896.01 |
| `pending-512` | 20.41 → 17.51 | 30.56 → 26.26 | 1.16 [1.15–1.19] | 41.58 → 35.92 | 31.68 → 26.58 | 81920.01 → 33792.01 |
| `single-256` | 11.40 → 11.20 | 16.46 → 16.27 | 1.01 [0.99–1.03] | 21.81 → 22.24 | 17.11 → 16.90 | 40960.01 → 40960.01 |

[Real bursts](../reports/performance-audit/clock-burst-2027-01-01/paired.json) and [competing sockets](../reports/performance-audit/clock-socket-2027-01-01/paired.json) reuse the [socket trial](#sharing-a-channel-thread-during-long-bursts) with a 10 s write deadline and 768 warmups and 2048 measurements. First covers the echo, the first verified PCM after the echo or the short response on a second socket. CPU and allocation include both ends.

| Case | First µs | First P99 µs | Complete µs | Complete P99 µs | Complete A/B [range] | CPU µs | B per exchange |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 55.42 → 56.15 | 123.78 → 124.95 | 55.42 → 56.15 | 123.78 → 124.95 | 0.99 [0.98–1.00] | 202.63 → 201.05 | 557.66 → 559.18 |
| `four` | 55.61 → 55.64 | 107.46 → 111.67 | 57.56 → 57.74 | 117.92 → 121.87 | 1.00 [0.99–1.01] | 237.60 → 238.71 | 1190.97 → 1199.37 |
| `sixteen` | 54.40 → 53.88 | 105.78 → 105.53 | 68.94 → 68.15 | 139.24 → 138.24 | 1.01 [0.97–1.07] | 296.27 → 291.54 | 3735.44 → 3733.32 |
| `sixty-four` | 49.31 → 51.76 | 113.66 → 119.56 | 101.63 → 104.21 | 177.26 → 187.73 | 0.98 [0.93–1.03] | 440.63 → 451.16 | 13891.22 → 13894.89 |
| `text-256` | 56.52 → 54.77 | 145.75 → 101.24 | 256.47 → 257.24 | 393.98 → 346.38 | 1.00 [0.99–1.00] | 520.88 → 518.46 | 54591.27 → 54575.36 |
| `pcm-16` | 66.58 → 67.98 | 151.35 → 142.95 | 101.87 → 103.24 | 200.56 → 197.90 | 0.99 [0.95–1.02] | 466.27 → 470.77 | 41973.35 → 41960.06 |
| `same-256` | 186.27 → 188.02 | 261.02 → 263.94 | 193.41 → 195.21 | 273.66 → 274.06 | 0.99 [0.98–1.01] | 480.71 → 464.42 | 55740.89 → 55728.52 |
| `same-stalled` | 51.62 → 51.44 | 114.32 → 114.24 | 51.62 → 51.44 | 114.32 → 114.24 | 1.00 [0.99–1.02] | 197.24 → 195.56 | 763.80 → 763.03 |
| `other-stalled` | 51.47 → 51.23 | 111.56 → 111.13 | 51.47 → 51.23 | 111.56 → 111.13 | 1.00 [1.00–1.01] | 194.77 → 194.03 | 766.16 → 762.86 |

At 512 pending writes, the cycle used 58.75% less allocation, completed 1.19× and 1.16× faster in the two series, and reduced P99 both times. Eight pending writes in one flush improved mean time but increased cycle P99 from 0.95 to 1.30 µs and from 0.85 to 1.34 µs. Eight independent flushes held allocation steady and measured 1.01× and 1.02×. The socket controls show little change beside a nonreading peer. A 64-message burst took 2.5% longer with higher P99. A 256-message burst had a similar mean and lower P99. The strongest evidence for this change is lower timer count and allocation under backlog. A local promise cannot establish remote receipt.

Separate JFR recordings cover startup, 16384 warmups and 32768 measurements per process. CPU gives the leading leaf and sample count. Allocation gives the highest weighted class. Short recordings can have ties.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `pending-512` | A | `AbstractChannelHandlerContext.write` (39) | `DefaultChannelPromise` | 14 | 12.45 |
| `pending-512` | B | `AbstractChannelHandlerContext.write` (46) | `DefaultChannelPromise` | 7 | 7.26 |

A discarded version used the same object for a single promise and a group. The [first](../reports/performance-audit/write-clock-unified-2027-01-01/paired.json) and [second](../reports/performance-audit/write-clock-unified-2027-01-01/repeat.json) handler series used 192 additional JVMs with the same settings. For `single-8` the cycle took 552 → 629 ns and 561 → 628 ns, despite saving 128 B per cycle. B keeps the original single-write path. Apply the [experiment patch](../reports/performance-audit/write-clock-unified-2027-01-01/unified.patch) to this revision in a separate checkout to reproduce the discarded version.

```sh
git worktree add --detach reports/local/before-write-clocks bc4ea82d76c37dca25726774de3737a9fe7ea63f
(cd reports/local/before-write-clocks && ./mvnw -B -ntp -DskipTests package)
./mvnw -B -ntp -DskipTests package
for workload in write-clock clock-burst clock-socket; do
  python3 scripts/paired_transport.py "reports/local/$workload.json" --base reports/local/before-write-clocks --collect "$workload"
  python3 scripts/paired_transport.py "reports/performance-audit/$workload-2027-01-01/paired.json"
done
python3 scripts/paired_transport.py reports/local/write-clock-repeat.json --base reports/local/before-write-clocks --collect write-clock
python3 scripts/paired_transport.py reports/performance-audit/write-clock-repeat-2027-01-01/paired.json
```

## Ownership before decoration

The built-in `EchoFactory` returned a shared stateless lambda on the tested JVM. Adding the two results to `Pipeline.builder()` failed at `c9c7c67` (A). In the server, a new decorator for each stage concealed a duplicate returned by a custom factory. Preflight could close the same object twice. A session could acquire it for two stages after a successful preflight.

B creates a new echo for every call. `PipelineAssembly` compares raw references before adding a decorator. It compares at most 64 stages and invokes no plugin equality code. The failed third acquisition closes the first two once in reverse order. The session test checks `1011`, slot reuse, a valid three-stage echo and `1000`. A separate test interrupts and resumes a 64-stage echo pipeline. A factory must still isolate different sessions.

The [factory probe](../reports/performance-audit/echo-identity-2027-01-01/paired.json) times lookup, creation, class checks and close. `echo` runs one call. `echo-8` includes submitting and joining eight tasks with 256 calls each. JMH 1.37 uses one caller and the GC profiler. Each fork warms up for 3 × 500 ms and measures 5 × 500 ms. The sixth iteration including worker teardown is archived separately. The probe checks class and count. The direct pipeline test checks instance identity and output.

The [connection probe](../reports/performance-audit/owned-stages-2027-01-01/paired.json) uses the same before and after server JARs. It repeats the [setup comparison](#deadlines-between-processor-calls) with counting factories, 64 warmups and 192 measured loopback connections per JVM. These rows include the raw identity check, worker, client and server.

The [preflight matrix](../reports/performance-audit/echo-preflight-2027-01-01/paired.json) calls `EchoFactory` with 1, 16 and 64 stages. Each preflight retains the instances through reverse cleanup. Every JVM also checks rejection of unknown options, then warms up for 4096 batches and measures 8192 more. Each batch runs 32 preflights. The table reports time, CPU and allocation per preflight. The class-only probe above can eliminate unused objects.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap. Each row runs in 12 fresh JVMs in ABBA, BAAB, ABBA order. Times show means and ranges of six process means per side. Ratios use three paired blocks. Arrows show mean A → B. All five archives include the source and artifact hashes.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `echo` | 8.92 [8.79–9.13] | 4.34 [4.32–4.38] | 2.05× [2.04–2.07] | 40.00 → 0.00 |
| `echo-8` | 36000.26 [35841.76–36167.83] | 22750.33 [22284.29–23160.55] | 1.58× [1.57–1.61] | 82717.12 → 734.49 |

| Stages | A ns | B ns | A/B | CPU ns | Bytes per preflight |
| --- | ---: | ---: | ---: | ---: | ---: |
| `one` | 100.00 [88.83–141.92] | 38.30 [27.39–44.46] | 2.61 [2.55–2.68] | 203.55 → 77.51 | 161.99 → 69.58 |
| `sixteen` | 237.58 [236.06–239.40] | 127.10 [125.75–127.98] | 1.87 [1.86–1.88] | 241.10 → 139.32 | 672.00 → 360.00 |
| `sixty-four` | 786.67 [778.75–798.56] | 872.41 [867.81–877.31] | 0.90 [0.90–0.91] | 811.87 → 887.76 | 2504.00 → 1320.00 |

| Case | Full A µs | Full B µs | A/B | First µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 741.49 [733.92–757.77] | 733.75 [720.63–744.62] | 1.01 [1.00–1.03] | 540.50 → 535.81 | 1326.50 → 1393.76 | 1774.36 → 1719.23 | 31.56 → 31.52 | 46.17 → 46.42 |
| `four` | 741.83 [726.83–753.17] | 749.58 [721.18–805.20] | 0.99 [0.96–1.02] | 542.76 → 547.26 | 1410.51 → 1717.66 | 1763.74 → 1789.76 | 32.12 → 32.12 | 45.98 → 46.82 |
| `sixteen` | 729.17 [715.25–741.13] | 743.37 [721.76–762.70] | 0.98 [0.97–1.00] | 530.99 → 543.43 | 1270.33 → 1595.97 | 1831.53 → 1935.10 | 34.59 → 34.53 | 46.42 → 45.92 |
| `delay` | 8953.31 [8820.50–9036.28] | 8948.93 [8879.49–9008.76] | 1.00 [1.00–1.01] | 1425.23 → 1435.37 | 11994.57 → 12695.24 | 4604.45 → 4733.16 | 31.54 → 31.55 | 52.68 → 54.07 |

The [second setup run](../reports/performance-audit/owned-stages-repeat-2027-01-01/paired.json) repeats all four rows with identical sources, classes, JARs and settings. Each P99 comes from only 192 connections in one JVM. Both tables report averages of six such quantiles per side.

| Case | Full A µs | Full B µs | A/B | First µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 739.09 [732.26–750.54] | 720.83 [670.67–747.18] | 1.03 [0.99–1.07] | 537.33 → 518.67 | 1351.60 → 1552.35 | 1769.00 → 1727.32 | 31.58 → 31.51 | 46.28 → 46.27 |
| `four` | 738.82 [722.55–747.40] | 743.31 [728.37–753.79] | 0.99 [0.98–1.00] | 540.52 → 540.72 | 1300.19 → 1719.01 | 1727.87 → 1765.00 | 32.14 → 32.12 | 46.36 → 45.91 |
| `sixteen` | 739.10 [716.11–758.92] | 748.25 [736.80–763.98] | 0.99 [0.96–1.01] | 540.97 → 547.98 | 1397.95 → 1656.83 | 1854.93 → 1875.70 | 34.57 → 34.55 | 46.42 → 46.15 |
| `delay` | 8962.72 [8877.82–9067.67] | 8953.28 [8922.12–9004.12] | 1.00 [1.00–1.01] | 1455.94 → 1427.57 | 11358.75 → 11575.37 | 4745.44 → 4670.33 | 31.57 → 31.52 | 52.74 → 52.41 |

The [longer run](../reports/performance-audit/owned-tail-2027-01-01/paired.json) keeps the same JARs, 10 s deadlines, ping, text, end, close and exact creation and cleanup checks. The fixture adds `overlap-tail` to run 512 warmups and 4096 measured connections in each JVM. It covers 147456 measured connections, excluding the intentionally delayed factory. Source hashes for the fixture and runner differ from those in the short runs.

| Case | Full A µs | Full B µs | A/B | First µs | P99 µs | CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `one` | 312.32 [304.86–322.36] | 311.33 [306.72–317.61] | 1.00 [0.99–1.02] | 228.42 → 227.43 | 543.52 → 537.19 | 875.31 → 884.79 | 31.26 → 31.25 | 46.03 → 46.60 |
| `four` | 313.74 [311.65–318.27] | 316.04 [311.58–326.07] | 0.99 [0.98–1.00] | 231.12 → 231.53 | 536.47 → 553.43 | 908.22 → 918.15 | 31.76 → 31.75 | 46.32 → 46.56 |
| `sixteen` | 315.65 [312.87–317.09] | 313.58 [310.19–319.18] | 1.01 [1.00–1.01] | 231.09 → 230.38 | 554.57 → 542.15 | 927.11 → 901.04 | 34.03 → 34.00 | 48.65 → 46.16 |

Skipping option traversal for an empty map reduces allocation. Even when all instances stay live, sixteen-stage preflight is 1.87× faster. The full 64-stage scan costs 86 ns extra and saves 1184 bytes per preflight. This is a bounded cost during startup. Both short connection runs have higher four- and sixteen-stage P99. In the longer run all three means are within 1%, four-stage P99 rises 3.2% and sixteen-stage P99 falls 2.2%. Keep the two short-run regressions visible when assessing bursts of new connections.

Separate JFR runs include startup. `echo-8` profiles two 1 s warmups and three 1 s measurements. `sixteen` profiles 64 warmups and 192 connections. CPU names include leading sample count. Allocation shows the highest weighted class.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `echo-8` | A | `RegistryCreateProbe.batch` (28) | `ImmutableCollections$MapN$MapNIterator` | 42 | 32.44 |
| `echo-8` | B | `StringLatin1.hashCode` (24) | `WorkerThreads$SubmittedTask` | 2 | 3.42 |
| `sixteen` | A | `MethodHandles$Lookup.checkSecurityManager` (1) | `byte[]` | 3 | 5.92 |
| `sixteen` | B | `MacOSXSocketOptions.keepAliveOptionsSupported0` (1) | `byte[]` | 3 | 5.76 |

```sh
git worktree add --detach reports/local/ownership-base c9c7c67222e75adcbd44336bb12386ebb92513cf
(cd reports/local/ownership-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/echo.json --collect echo-identity --base reports/local/ownership-base
python3 scripts/paired_transport.py reports/local/preflight.json --collect echo-preflight --base reports/local/ownership-base
python3 scripts/paired_transport.py reports/local/owned-stages.json --collect owned-stages --base reports/local/ownership-base
python3 scripts/paired_transport.py reports/local/owned-tail.json --collect owned-tail --base reports/local/ownership-base
python3 scripts/paired_workload.py reports/performance-audit/echo-identity-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/performance-audit/echo-preflight-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/performance-audit/owned-stages-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/performance-audit/owned-stages-repeat-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/performance-audit/owned-tail-2027-01-01/paired.json
```

## Offline examples over WebSocket

The [process measurements and hashes](../reports/performance-audit/offline-configs-2027-01-01/paired.json) compare `fbfa5b0` (A) with `aad1cd1` (B). Each uses the same three shipped YAML files, changing only the listening port to an ephemeral one on loopback. A masked WebSocket client sends synthetic traffic over TCP. Only one exchange is outstanding. It verifies the exact ordered replies, final `end`, close code `1000` and resource release.

- `config/demo.yaml` echoes a short bilingual text with a changing sequence number.
- `config/studio.yaml` handles 20 ms of 16 kHz mono PCM per request. `quiet` sends silence and `voice` stays above the energy threshold. The latter checks speech start before the first warmup. `interrupt` fills the transcript gate with 256 finals, starts speech, then sends an interrupt and immediate replacement audio each time. It checks the acknowledgment, a new speech start and the new PCM, including sample position. `image` sends rotating 64 KiB synthetic payloads with image metadata. It exercises transport without decoding a picture.
- `config/conversation.yaml` fills 256 turns, then commits a new final and a `turn_end` per exchange. It checks the transcript, evaluation and boundary. Expected reports include all three rule outcomes, 16 evidence items, speaker durations and eviction count. The caller mentions the prohibited phrase and the agent alternates between the two required phrases.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap. Each case runs in 12 fresh JVMs in ABBA, BAAB, ABBA order. Each warms up for 512 exchanges and measures 1,024 more. Inputs and expected replies are prepared in advance. First and complete times include client masking, sockets, all server work and checking the first or last reply. The range after A or B covers six process means, the range after A/B covers three block ratios. Arrows show averages of process statistics including P99. CPU and allocation include both peers. Cold is the first warmup after setup. Any prefill precedes timing. This trial excludes browser rendering, remote networks and models.

| Case | First µs | A µs | B µs | A/B | KiB/op |
| --- | ---: | ---: | ---: | ---: | ---: |
| text | 91.67 → 72.81 | 91.67 [90.94–92.53] | 72.81 [70.50–75.38] | 1.26× [1.25–1.26] | 3.63 → 1.24 |
| quiet | 95.44 → 95.37 | 95.44 [92.79–98.89] | 95.37 [93.09–98.12] | 1.00× [0.99–1.01] | 19.73 → 10.67 |
| voice | 92.96 → 95.18 | 92.96 [87.98–96.19] | 95.18 [92.12–98.08] | 0.98× [0.96–0.99] | 19.73 → 10.68 |
| interrupt | 58.48 → 54.62 | 105.14 [103.02–107.20] | 97.45 [95.51–99.52] | 1.08× [1.07–1.09] | 23.87 → 11.73 |
| image | 765.41 → 344.57 | 765.41 [755.02–781.96] | 344.57 [339.55–359.44] | 2.22× [2.21–2.23] | 2246.93 → 730.72 |
| conversation | 78.24 → 82.82 | 180.65 [177.07–185.31] | 109.98 [106.15–113.42] | 1.64× [1.61–1.66] | 142.17 → 18.46 |

| Case | First P99 µs | P50 µs | P99 µs | CPU µs | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| text | 174.90 → 142.92 | 88.87 → 67.56 | 174.90 → 142.92 | 272.48 → 210.91 | 3.57 → 2.45 |
| quiet | 189.82 → 180.56 | 87.07 → 91.12 | 189.82 → 180.56 | 351.00 → 321.82 | 4.48 → 5.38 |
| voice | 181.38 → 183.62 | 82.56 → 90.47 | 181.38 → 183.62 | 342.05 → 306.31 | 0.83 → 0.74 |
| interrupt | 120.61 → 119.74 | 93.22 → 90.74 | 183.13 → 178.62 | 462.84 → 432.58 | 1.01 → 0.64 |
| image | 990.28 → 513.92 | 749.63 → 328.77 | 990.28 → 513.92 | 1422.44 → 989.10 | 15.77 → 12.51 |
| conversation | 151.10 → 173.06 | 173.21 → 101.73 | 289.92 → 225.06 | 770.02 → 504.31 | 10.90 → 8.43 |

The [longer comparison](../reports/performance-audit/offline-long-2027-01-01/paired.json) checks the small regressions in voiced PCM and the first reply during evaluation. It also includes quiet PCM and interruption as controls. Each of 48 fresh JVMs warms up for 4,096 exchanges and measures 8,192. Both deployments and YAML files match the short run byte for byte. The runner and fixture gained a duration flag between the two measurements. The rows include 393,216 measured exchanges.

| Case | First µs | A µs | B µs | A/B | KiB/op |
| --- | ---: | ---: | ---: | ---: | ---: |
| quiet | 50.25 → 47.47 | 50.25 [48.82–52.21] | 47.47 [46.50–48.38] | 1.06× [1.05–1.08] | 19.60 → 10.59 |
| voice | 50.46 → 47.92 | 50.46 [48.85–52.82] | 47.92 [47.01–48.94] | 1.05× [1.04–1.08] | 19.60 → 10.58 |
| interrupt | 43.72 → 40.32 | 69.04 [68.09–70.85] | 64.05 [63.35–64.63] | 1.08× [1.06–1.10] | 23.47 → 11.51 |
| conversation | 53.31 → 57.62 | 138.62 [127.58–144.58] | 68.19 [67.32–69.67] | 2.03× [1.97–2.11] | 150.73 → 18.08 |

| Case | First P99 µs | P50 µs | P99 µs | CPU µs | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| quiet | 96.15 → 92.35 | 47.76 → 43.97 | 96.15 → 92.35 | 159.03 → 145.58 | 4.51 → 5.44 |
| voice | 96.08 → 92.74 | 47.48 → 44.72 | 96.08 → 92.74 | 155.77 → 138.09 | 0.87 → 0.78 |
| interrupt | 79.52 → 74.38 | 65.51 → 60.17 | 116.84 → 107.62 | 164.34 → 153.91 | 1.33 → 0.69 |
| conversation | 89.53 → 99.58 | 134.35 → 63.79 | 190.91 → 123.65 | 209.52 → 235.12 | 11.09 → 8.11 |

The short run reduces allocation in all six cases. Turnaround for a 64 KiB image improves 2.22× and the short text is 1.26× faster. Voiced PCM regresses by 2.4% in that run but improves by 5% after longer warmup. Interruption to replacement PCM improves by 8% in both runs.

In the longer run, evaluation finishes 2.03× faster and allocation falls from 150.73 to 18.08 KiB. The first transcript reply slows from 53.31 to 57.62 µs, its P99 rises and combined process CPU increases by 12%. The same first-response delay also appears in the short run. This two-stage example has three rule outcomes and a 256-turn window. Its ratio cannot be inferred from a larger rule set or from a single processor benchmark.

Separate JFR recordings cover startup, 512 warmups and 1024 measurements per process. CPU gives the leading leaf and sample count. Allocation gives the highest weighted class. Short recordings can have ties.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `conversation` | A | `LocaleResources.getCalendarData` (1) | `int[]` | 4 | 8.41 |
| `conversation` | B | `String.regionMatches` (1) | `byte[]` | 2 | 3.46 |

```sh
git worktree add --detach reports/local/offline-base fbfa5b05087ab76dcefd14d76c42aabc631a9540
(cd reports/local/offline-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/offline.json --collect configured --base reports/local/offline-base
python3 scripts/paired_transport.py reports/local/offline-long.json --collect configured-long --base reports/local/offline-base
python3 scripts/paired_transport.py reports/performance-audit/offline-configs-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/performance-audit/offline-long-2027-01-01/paired.json
```

## When the transcript reply arrives

The [first comparison](#offline-examples-over-websocket) showed slower first replies even when the client got its full report sooner. This [follow-up](../reports/performance-audit/turn-timing-2027-01-01/paired.json) keeps the same two server JARs, `config/conversation.yaml`, 256 retained turns, three policy results and the checks for evidence, eviction, orderly close and release. All traffic is synthetic over loopback TCP.

With `together` the client sends both the transcript and `turn_end` before reading. With `wait` it verifies the transcript before sending `turn_end`. Both time the first reply from before the transcript send through its verification. Only the second order excludes the client writing the boundary from this interval. Full time ends after the report and the boundary reply in both cases.

Each schedule uses 12 fresh JVMs in ABBA, BAAB, ABBA order on Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap. Each JVM warms up for 4096 exchanges and measures 8192. The `-long` rows use 16384 and 32768 respectively. The 48 processes cover 983040 measured exchanges. First times show means and ranges of six process means per side. Ratios show means and ranges across three paired blocks. Arrows compare process averages A → B, including P99.

| Schedule | First A µs | First B µs | First A/B | First P99 µs | Full µs | Full A/B | Full P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `together` | 53.40 [52.69–53.77] | 58.18 [57.04–59.20] | 0.92 [0.90–0.93] | 90.81 → 110.12 | 136.18 → 69.38 | 1.96 [1.92–2.00] | 189.08 → 137.26 |
| `wait` | 42.55 [41.57–44.92] | 42.36 [42.15–42.66] | 1.00 [0.99–1.03] | 82.72 → 81.35 | 159.36 → 93.55 | 1.70 [1.61–1.77] | 236.91 → 153.85 |
| `together-long` | 51.96 [51.29–53.63] | 50.39 [50.20–50.68] | 1.03 [1.02–1.05] | 89.51 → 78.91 | 135.05 → 59.44 | 2.27 [2.27–2.28] | 184.54 → 98.04 |
| `wait-long` | 41.14 [40.92–41.41] | 39.76 [39.20–40.81] | 1.03 [1.03–1.04] | 75.81 → 71.19 | 158.37 → 87.93 | 1.80 [1.76–1.86] | 216.88 → 142.15 |

`ThreadMXBean` samples the client, Netty event loops and session platform worker at both ends of the measured window. The table shows CPU per exchange. Process CPU also includes JVM work. `CompilationMXBean` measures accumulated compilation time during the entire window in milliseconds per JVM. This is a different clock, so do not add it to thread CPU or subtract it from process CPU. Allocation includes client and server.

| Schedule | Client µs | Network µs | Session µs | Process µs | Compilation ms/JVM | KiB/exchange |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `together` | 34.31 → 33.36 | 32.84 → 34.17 | 86.35 → 16.67 | 197.77 → 236.84 | 386.17 → 1369.50 | 150.70 → 18.08 |
| `wait` | 32.38 → 32.06 | 33.64 → 33.66 | 83.06 → 17.58 | 178.69 → 194.27 | 269.83 → 979.33 | 146.31 → 18.00 |
| `together-long` | 33.96 → 31.76 | 31.03 → 27.69 | 86.88 → 12.90 | 156.67 → 74.08 | 80.83 → 45.33 | 150.89 → 18.05 |
| `wait-long` | 31.99 → 31.88 | 30.87 → 30.06 | 85.34 → 16.12 | 152.02 → 80.54 | 48.67 → 69.17 | 142.01 → 18.06 |

With the shorter warmup and both requests sent together, first verification slows by 4.78 µs and P99 rises by 19.31 µs. Waiting before the boundary brings the first comparison to parity, at the cost of slower completion. Session CPU falls in every row. The higher process CPU in both shorter runs coincides with more compilation, but these counters cannot identify how much time a particular compilation added to an exchange.

After the longer warmup the first reply improves by 3% in both orders. Sending the boundary immediately gives 2.27× faster completion, a P99 of 98.04 µs and 12.90 µs of session CPU in B. A long session cannot predict the first few replies of a new process. Keep the shorter results alongside it.

Separate JFR recordings include startup, expected report generation and the full `together-long` workload. Each row shows the leading CPU leaf and sample count, highest weighted allocation class, GC count and summed pauses.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `together-long` | A | `StringConcatHelper.prepend` (104) | `byte[]` | 32 | 65.69 |
| `together-long` | B | `WriterBasedJsonGenerator._writeString2` (15) | `byte[]` | 13 | 42.71 |

```sh
git worktree add --detach reports/local/offline-base fbfa5b05087ab76dcefd14d76c42aabc631a9540
(cd reports/local/offline-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/turn-timing.json --collect turn-timing --base reports/local/offline-base
python3 scripts/paired_transport.py reports/performance-audit/turn-timing-2027-01-01/paired.json
```

## Voice from microphone packets to synthesized PCM

`VoiceRoundTrip` loads each revision of `config/voice.yaml` with an ephemeral loopback port, a synthetic model, empty credential names and local HTTP endpoints. The five stages receive 25 consecutive 20 ms packets of prebuilt 16 kHz mono PCM16 and `turn_end`. The driver sends the packets without pacing. The first clock starts at the first packet and ends after the first synthesized PCM frame is received, decoded and checked. The second includes all audio and both turn boundaries. The client checks two text deltas, exact samples, positions, final `1000` and resource release. The fixtures check the complete WAV sample data, full prompt with up to 16 turns, synthesis input and one call per provider per turn.

- [Whole responses across revisions](../reports/performance-audit/voice-chain-2027-01-01/paired.json) compare `fbfa5b0` with `d087255` in the `revision` row. All peers reply immediately with one second of synthesized audio.
- [Frame size on one build](../reports/performance-audit/voice-chunks-2027-01-01/paired.json) uses that same new artifact for both A (whole reply) and B (20 ms frames). `burst` sends one second immediately. `paced-1s` and `paced-5s` return 960 bytes every 20 ms, including a 20 ms wait before the first packet. `delayed-5s` also inserts 120 ms before transcription and 180 ms before chat. The delays are synthetic controls.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap. Each row uses 12 independent JVMs (ABBA, BAAB, ABBA), one connection and one outstanding turn. Each immediate case warms up 48 turns and measures 128. Each paced process warms up two and measures five. Times show the mean and range of six process means per side. Ratios summarize the three paired blocks. CPU and allocation include all peers. Cold is the first turn of warmup on the open connection. Separate JFR samples of the revision control recorded 6 → 6 collections and 13.27 → 12.45 ms total pauses including startup. Microphone acquisition, speaker scheduling, model inference and external networks are excluded.

| Case | First A ms | First B ms | First A/B | Full A ms | Full B ms | Full A/B |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| revision | 2.72 [2.71–2.74] | 2.54 [2.52–2.55] | 1.07× [1.07–1.08] | 2.73 [2.72–2.75] | 2.55 [2.53–2.56] | 1.07× [1.07–1.08] |
| burst | 2.53 [2.50–2.55] | 2.18 [2.10–2.21] | 1.16× [1.15–1.18] | 2.54 [2.51–2.56] | 2.52 [2.46–2.56] | 1.01× [1.00–1.02] |
| paced-1s | 1021.86 [1020.09–1023.19] | 37.96 [37.02–38.76] | 26.92× [26.56–27.10] | 1021.97 [1020.26–1023.26] | 1017.99 [1016.61–1018.94] | 1.00× [1.00–1.00] |
| paced-5s | 5022.33 [5020.89–5023.89] | 38.24 [35.59–40.36] | 131.43× [127.69–136.28] | 5022.46 [5020.99–5024.03] | 5016.61 [5013.65–5018.25] | 1.00× [1.00–1.00] |
| delayed-5s | 5343.53 [5338.79–5347.39] | 358.01 [353.97–362.56] | 14.93× [14.78–15.03] | 5343.68 [5338.92–5347.54] | 5337.69 [5334.96–5342.73] | 1.00× [1.00–1.00] |

| Case | Process CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: |
| revision | 10979.68 → 10839.41 | 1860.30 → 1044.98 | 62.90 → 63.43 |
| burst | 10644.44 → 12358.20 | 1044.62 → 1121.02 | 63.82 → 64.19 |
| paced-1s | 118583.70 → 186609.93 | 1149.37 → 1191.85 | 1078.90 → 1058.75 |
| paced-5s | 236788.70 → 439402.53 | 4809.78 → 4208.90 | 5092.26 → 5060.03 |
| delayed-5s | 249371.53 → 455752.13 | 4807.96 → 4209.31 | 5421.07 → 5387.95 |

Changing revisions with whole replies reduces immediate turnaround by 7% and allocation from 1860.30 to 1044.98 KiB. The separate framing comparison makes the first verified samples of a five-second paced response available after 38.24 ms instead of 5022.33 ms. The mean paired ratio is 131.43× [127.69–136.28]. Full turnaround remains near five seconds. Delivering 250 PCM messages increases combined process CPU from 237 to 439 ms even though allocation falls. For an immediate one-second response, both CPU and allocation rise with chunking.

The delayed case gives 14.93× to first PCM. Chunking does not shorten the upstream providers’ work. Use the whole-response default when packet overhead matters more than early output. Additional smoke runs on Java 17, 21 and 25 verified both immediate modes and delayed chunk delivery with the same synthetic assertions.

Separate JFR recordings cover startup, 48 warmups and 128 measurements per process. CPU gives the leading leaf and sample count. Allocation gives the highest weighted class. Short recordings can have ties.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `burst` | A | `Random.nextBytes` (3) | `byte[]` | 6 | 13.27 |
| `burst` | B | `Random.nextBytes` (4) | `byte[]` | 6 | 12.45 |

```sh
git worktree add --detach reports/local/voice-base fbfa5b05087ab76dcefd14d76c42aabc631a9540
(cd reports/local/voice-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/voice-base.json --base reports/local/voice-base --collect voice-base
python3 scripts/paired_transport.py reports/local/voice-chunks.json --collect voice-chunks
python3 scripts/paired_transport.py reports/performance-audit/voice-chain-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/performance-audit/voice-chunks-2027-01-01/paired.json
```

## Processing the next utterance during speech synthesis

`VoiceRoundTrip` uses the [five-stage loopback fixture](#voice-from-microphone-packets-to-synthesized-pcm) with 20 ms speech frames throughout. The [revision control](../reports/performance-audit/speech-queue-off-2027-01-01/paired.json) keeps the speech queue off on both `4b989d9` and the candidate. All [other rows](../reports/performance-audit/speech-overlap-2027-01-01/paired.json) use one candidate artifact. A keeps existing scheduling. B opts into `providerQueueCapacity: "16"`. For single turns and the revision row, the milestone remains receipt and verification of the first audio frame. The burst fixture returns 1 second of PCM immediately.

For each pair, the client sends a second utterance as soon as it verifies the first audio from the first utterance. The milestone clock starts at the first microphone packet of the first utterance and stops when the transcription peer has verified the **entire second upload**. It measures how soon the next recognition can begin. The full interval includes validation of both replies, all PCM positions and samples, and four turn boundaries. The second reply must follow the first. The test fails on missing or extra provider calls, incorrect WAV, prompts or speech input, wrong output order, unsuccessful close or retained session resources. Three loopback HTTP workers allow concurrent requests. The synthetic speech peer sends 960 bytes every 20 ms in paced cases. Delayed trials add 120 ms before recognition and 180 ms before chat on each turn.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, fixed 512 MiB heap. Each row has 12 fresh JVMs in ABBA, BAAB and ABBA order. Each process warms up 48 immediate exchanges and measures 128, or warms up 2 paced exchanges and measures 5. Each exchange is one single or one pair. Times show means and ranges of six process means per side. Ratios use three paired blocks. Cold measures the entire first exchange on an established socket. CPU and allocation cover the whole process including peers. Separate JFR runs for the immediate pair recorded 6 → 6 collections and 17.01 → 15.5 ms of pauses. Byte arrays led sampled allocation in both.

| Case | Milestone A ms | Milestone B ms | Milestone A/B | Full A ms | Full B ms | Full A/B |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| revision | 2.20 [2.11–2.23] | 2.21 [2.16–2.28] | 0.99× [0.97–1.01] | 2.55 [2.47–2.58] | 2.57 [2.51–2.66] | 0.99× [0.97–1.01] |
| single-burst | 2.20 [2.18–2.22] | 2.24 [2.23–2.26] | 0.98× [0.97–0.99] | 2.56 [2.53–2.59] | 2.59 [2.57–2.62] | 0.99× [0.98–0.99] |
| single-paced-1s | 38.28 [36.35–40.36] | 38.03 [34.72–39.97] | 1.01× [0.99–1.03] | 1017.28 [1016.22–1019.65] | 1016.74 [1014.95–1017.98] | 1.00× [1.00–1.00] |
| pair-burst | 2.65 [2.43–3.31] | 2.63 [2.46–2.78] | 1.01× [0.91–1.15] | 4.00 [3.67–5.09] | 3.95 [3.72–4.19] | 1.02× [0.91–1.16] |
| pair-paced-1s | 1018.55 [1017.20–1020.18] | 43.82 [41.42–45.94] | 23.24× [23.17–23.32] | 2029.60 [2027.16–2030.67] | 2025.03 [2022.54–2027.54] | 1.00× [1.00–1.00] |
| pair-paced-5s | 5019.38 [5017.71–5021.34] | 40.98 [39.53–42.60] | 122.53× [120.49–126.05] | 10030.89 [10029.43–10033.15] | 10024.31 [10022.78–10025.45] | 1.00× [1.00–1.00] |
| pair-delayed-5s | 5337.95 [5331.41–5343.14] | 362.15 [357.62–365.76] | 14.74× [14.60–14.84] | 10665.80 [10657.56–10670.72] | 10343.73 [10340.41–10346.39] | 1.03× [1.03–1.03] |

| Case | Process CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: |
| revision | 12473.91 → 12574.28 | 1121.16 → 1121.27 | 64.79 → 64.03 |
| single-burst | 12517.49 → 12711.71 | 1121.09 → 1122.55 | 63.44 → 66.44 |
| single-paced-1s | 187084.67 → 190696.43 | 1189.74 → 1193.92 | 1062.40 → 1059.94 |
| pair-burst | 18720.21 → 18908.17 | 2232.43 → 2235.89 | 75.67 → 80.58 |
| pair-paced-1s | 280179.60 → 288836.73 | 2389.59 → 2427.47 | 2078.61 → 2065.06 |
| pair-paced-5s | 758247.63 → 788872.63 | 8396.93 → 8547.68 | 10076.69 → 10070.59 |
| pair-delayed-5s | 779440.93 → 813178.60 | 8399.10 → 8543.03 | 10722.90 → 10403.90 |

When each reply contains five seconds of paced PCM, the transcription peer validates the next upload after 40.98 ms with queued speech and 5019.38 ms with synchronous speech. The paired ratio is 122.53× [120.49–126.05]. Both replies still take about 10 s. Combined CPU rises 4% and allocation rises 1.8%. Simulated upstream delays reduce the milestone ratio to 14.74× and full turnaround improves 1.03×.

Keeping the queue disabled leaves the revision ratio near 1. Enabling it adds about 0.03 ms for an immediate single reply. An earlier upload does not guarantee continuous playback. Synchronous transcription and chat for the next turn can occupy the session worker that delivers previous PCM callbacks. Measure this gap before selecting a queue layout.

Separate JFR recordings cover startup, 48 warmups and 128 measurements per process. CPU gives the leading leaf and sample count. Allocation gives the highest weighted class. Short recordings can have ties.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `pair-burst` | A | `Random.nextBytes` (6) | `byte[]` | 6 | 17.01 |
| `pair-burst` | B | `Random.nextBytes` (6) | `byte[]` | 6 | 15.50 |

```sh
git worktree add --detach reports/local/queue-off 4b989d96ff30d667e98dfd7ce53fdff707b0a4b2
(cd reports/local/queue-off && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/queue-off.json --base reports/local/queue-off --collect speech-queue-off
python3 scripts/paired_transport.py reports/local/overlap.json --collect speech-overlap
python3 scripts/paired_transport.py reports/performance-audit/speech-queue-off-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/performance-audit/speech-overlap-2027-01-01/paired.json
```

## Audio delivery during the next provider request

The [speech-only queue](#processing-the-next-utterance-during-speech-synthesis) let the next recognition start earlier. Holding the next ASR or chat response also held the final PCM from the previous turn on the session worker. Four tests across the two voice examples timed out while waiting for that last sample. With the same bounded adapter on all three HTTP stages, the first sample stream and both boundaries now finish before the second response is released. Cancellation and body idle expiry also run with all three queues active.

The [revision controls](../reports/performance-audit/upstream-off-2027-01-01/paired.json) compare `6773678` with the candidate, with no queue (`revision-burst`) and with just the speech queue (`revision-upstream-burst`). The [configuration comparison](../reports/performance-audit/upstream-wait-2027-01-01/paired.json) runs one candidate artifact. A queues speech only, B also sets `providerQueueCapacity` to `64` on both recognition and chat. All queued cases use a speech queue of 16 and `pcmChunkMillis` of 20. The immediate cases send one utterance and time the first verified audio packet. Each paced case sends two utterances through the same five-stage [voice fixture](#voice-from-microphone-packets-to-synthesized-pcm). Each reply contains one second of PCM.

For each pair, the client sends the next utterance after verifying the first 20 ms packet. The speech peer waits for the next WAV or prompt to be verified before starting the second packet interval. The ASR or chat peer then delays its reply by 0, 500 or 5000 ms. The milestone measures from the first microphone packet of the first utterance through verification of the **second** PCM packet from that utterance. It includes setup of both calls. The full measurement includes all 108 replies, their exact samples, positions and four turn boundaries. Every call count is checked and the socket must close normally with zero retained resources. These are local HTTP peers with artificial delays. The comparison does not measure physical playback or a change in model execution speed.

The candidate also closes a late-start gap. `DelayedDeadlineTest` pauses the event loop, holds the session worker and releases the first HTTP response after the one-second drain deadline. The second request is already waiting. Previously the local peer received both. Rechecking the clock at `AsyncEmitter.isCancelled()` lets only the first reach it. The client receives `1011` with one drain timeout and reconnects on the same slot. `EndpointRetentionTest` keeps the completed emitter alive and verifies the channel handler can be collected. Custom asynchronous tasks must check cancellation before deferred work. An HTTP request that has already started cannot be recalled.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1 and fixed 512 MiB heap. Each row has 12 fresh JVMs in ABBA, BAAB and ABBA order. Each process warms up 48 immediate exchanges and measures 128, or warms up 2 paced pairs and measures 5. Times show means and ranges of six process means per side. Ratios use three paired blocks. Cold measures the entire first exchange on an established socket. CPU and allocation include the local peers. Separate JFR runs for `upstream-burst` recorded 5 → 5 collections with 11.17 → 11.72 ms of pauses.

| Case | Milestone A ms | Milestone B ms | Milestone A/B | Full A ms | Full B ms | Full A/B |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| revision-burst | 2.58 [2.56–2.60] | 2.57 [2.54–2.59] | 1.00× [1.00–1.01] | 2.59 [2.57–2.61] | 2.58 [2.55–2.60] | 1.00× [1.00–1.01] |
| revision-upstream-burst | 2.24 [2.22–2.28] | 2.26 [2.24–2.28] | 0.99× [0.98–1.01] | 2.59 [2.57–2.62] | 2.60 [2.57–2.62] | 1.00× [0.99–1.00] |
| upstream-burst | 2.28 [2.26–2.29] | 2.30 [2.28–2.33] | 0.99× [0.98–1.00] | 2.63 [2.62–2.65] | 2.63 [2.61–2.67] | 1.00× [0.99–1.01] |
| gap-0-asr | 68.54 [65.83–73.14] | 69.32 [65.43–72.65] | 0.99× [0.93–1.03] | 2035.07 [2033.00–2037.81] | 2036.17 [2033.35–2040.18] | 1.00× [1.00–1.00] |
| gap-500-asr | 558.73 [555.59–560.32] | 71.39 [68.67–73.61] | 7.83× [7.77–7.87] | 2038.46 [2034.59–2042.22] | 2040.58 [2039.37–2042.36] | 1.00× [1.00–1.00] |
| gap-500-chat | 558.81 [556.08–560.84] | 72.27 [67.25–74.89] | 7.74× [7.56–8.01] | 2040.24 [2037.61–2042.47] | 2038.90 [2034.23–2041.67] | 1.00× [1.00–1.00] |
| gap-5000-asr | 5060.47 [5056.43–5062.95] | 68.53 [67.18–70.09] | 73.85× [72.95–74.45] | 6067.18 [6063.29–6069.80] | 6064.60 [6062.57–6065.72] | 1.00× [1.00–1.00] |
| gap-5000-chat | 5060.36 [5058.51–5063.29] | 71.66 [66.75–74.68] | 70.70× [67.93–73.97] | 6068.77 [6065.06–6072.73] | 6066.61 [6064.14–6068.95] | 1.00× [1.00–1.00] |

| Case | Process CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: |
| revision-burst | 11025.70 → 10898.93 | 1044.82 → 1044.83 | 64.73 → 63.16 |
| revision-upstream-burst | 12759.13 → 12825.60 | 1122.64 → 1122.64 | 65.30 → 66.11 |
| upstream-burst | 12921.76 → 13078.64 | 1122.80 → 1127.27 | 67.41 → 64.78 |
| gap-0-asr | 276355.57 → 277989.20 | 2427.46 → 2438.10 | 2080.80 → 2081.64 |
| gap-500-asr | 284745.13 → 298403.10 | 2428.63 → 2433.10 | 2081.49 → 2083.80 |
| gap-500-chat | 279577.63 → 287488.17 | 2425.74 → 2433.08 | 2090.83 → 2085.52 |
| gap-5000-asr | 280558.43 → 300807.93 | 2409.31 → 2416.36 | 6114.03 → 6115.24 |
| gap-5000-chat | 270400.27 → 298197.67 | 2409.31 → 2417.63 | 6118.15 → 6115.54 |

With only speech queued, a 5000 ms delay in the next recognition or chat response postponed the second verified PCM packet of the previous reply to 5060.47 or 5060.36 ms. Queuing all three delivered it at 68.53 and 71.66 ms, near the zero-delay 69.32 ms. The two full replies still took about 6.07 s. Process CPU rose 7.2% and 10.3% respectively and allocation grew by less than 0.4%. With a 500 ms pause the milestone ratios were 7.83× and 7.74×. Immediate replies averaged 2.63 ms in both modes. Leave those queues disabled unless concurrent delivery during a provider call is worth the extra workers and handles.

Separate JFR recordings cover startup, 48 warmups and 128 measurements per process. CPU gives the leading leaf and sample count. Allocation gives the highest weighted class. Short recordings can have ties.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `upstream-burst` | A | `Base64$Decoder.decode` (2) | `byte[]` | 5 | 11.17 |
| `upstream-burst` | B | `ServerImpl$Exchange.run` (3) | `byte[]` | 5 | 11.72 |

```sh
git worktree add --detach reports/local/upstream-base 677367808f4808ac163698e9e77596fb82cb4264
(cd reports/local/upstream-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/upstream-off.json --base reports/local/upstream-base --collect upstream-off
python3 scripts/paired_transport.py reports/local/upstream-wait.json --collect upstream-wait
python3 scripts/paired_transport.py reports/performance-audit/upstream-off-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/performance-audit/upstream-wait-2027-01-01/paired.json
```

## Waiting for a provider worker

The [ordered HTTP queues](#audio-delivery-during-the-next-provider-request) can leave a frame waiting before its own HTTP timeout starts. In both voice examples the second boundary waited behind ongoing speech for the entire 3.5 s test window. With `providerQueueTimeoutMillis` set to 650 on speech, the same fixture receives its initial audio and a `1011` close. The only slot admits a new session and returns all expected samples before the held peer reaches EOF. The original 10 s body idle and 30 s HTTP timeouts remain in force. A separate test holds the shared timer past expiration to check the worker clock.

The [revision controls](../reports/performance-audit/queue-deadline-off-2027-01-01/paired.json) compare `e4c64b1` with the candidate when only the HTTP deadlines apply, first with synchronous stages and whole responses, then with all queues and 20 ms audio. The [settings comparison](../reports/performance-audit/queue-deadline-2027-01-01/paired.json) uses the same candidate, with queue waits unlimited in A and 5000 ms per frame in B. Queue capacities are 64 for recognition and chat, 16 for synthesis. The burst cases time delivery of the first verified audio message and all responses for one utterance. The other cases use two one-second replies with the next recognition or chat delaying by 0 or 500 ms. Their milestone covers the **second** audio message, as in the [delivery check](#audio-delivery-during-the-next-provider-request). All timed comparisons check exact responses, boundaries, peer calls and resource release on success. These tests quantify the cost of a limit that never fires during the measurements.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1 and fixed 512 MiB heap. Each row has 12 fresh JVMs in ABBA, BAAB and ABBA order. Each process warms up 48 immediate exchanges and measures 128, or warms up 2 paced pairs and measures 5. Times show means and ranges of six process means per side. Ratios use three paired blocks. Cold measures the entire first exchange on an established socket. CPU and allocation include the local peers. Separate JFR runs for `wait-burst` recorded 5 → 5 collections with 10.46 → 11.34 ms of pauses.

| Case | Milestone A ms | Milestone B ms | Milestone A/B | Full A ms | Full B ms | Full A/B |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| revision-burst | 2.53 [2.51–2.56] | 2.54 [2.48–2.56] | 1.00× [0.99–1.01] | 2.54 [2.52–2.57] | 2.55 [2.49–2.57] | 1.00× [0.99–1.01] |
| revision-wait-burst | 2.30 [2.27–2.37] | 2.28 [2.25–2.30] | 1.01× [1.00–1.02] | 2.65 [2.61–2.72] | 2.62 [2.57–2.64] | 1.01× [1.00–1.03] |
| wait-burst | 2.25 [2.21–2.30] | 2.28 [2.22–2.32] | 0.99× [0.98–0.99] | 2.59 [2.55–2.64] | 2.61 [2.56–2.65] | 0.99× [0.98–1.00] |
| wait-0-asr | 70.92 [65.72–73.55] | 71.68 [69.11–73.37] | 0.99× [0.98–1.00] | 2038.75 [2035.51–2040.83] | 2040.10 [2038.48–2041.44] | 1.00× [1.00–1.00] |
| wait-500-chat | 71.98 [68.23–75.55] | 73.94 [70.75–77.83] | 0.97× [0.92–1.05] | 2040.28 [2036.45–2043.82] | 2040.23 [2038.67–2041.35] | 1.00× [1.00–1.00] |

| Case | Process CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: |
| revision-burst | 10482.77 → 10878.96 | 1044.68 → 1045.14 | 63.40 → 63.00 |
| revision-wait-burst | 13154.18 → 12975.24 | 1127.68 → 1127.61 | 66.85 → 65.96 |
| wait-burst | 12909.46 → 13151.62 | 1127.65 → 1132.99 | 66.66 → 66.71 |
| wait-0-asr | 298611.87 → 309958.60 | 2440.53 → 2448.92 | 2083.01 → 2083.35 |
| wait-500-chat | 309261.30 → 306987.93 | 2435.59 → 2444.08 | 2083.82 → 2090.19 |

Enabling the per-frame wait limit moved the successful burst mean from 2.59 to 2.61 ms, CPU from 12.91 to 13.15 ms and allocation from 1127.65 to 1132.99 KiB. With the delayed chat response, the previous reply’s second packet took 71.98 and 73.94 ms with overlapping ranges. The two complete replies still took 2.04 s. No paired speedup is claimed. A positive limit buys a bound on waiting before the provider starts work. An alarm can claim a request before reporting failure. The serial worker skips later requests across that gap until it is joined for reset, so an expired turn cannot be overtaken.

Separate JFR recordings cover startup, 48 warmups and 128 measurements per process. CPU gives the leading leaf and sample count. Allocation gives the highest weighted class. Short recordings can have ties.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `wait-burst` | A | `ExchangeImpl.<init>` (5) | `byte[]` | 5 | 10.46 |
| `wait-burst` | B | `Random.nextBytes` (2) | `byte[]` | 5 | 11.34 |

```sh
git worktree add --detach reports/local/queue-wait-base e4c64b1b83c829989dd00dbbbe237678c85efa59
(cd reports/local/queue-wait-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/queue-deadline-off.json --base reports/local/queue-wait-base --collect queue-deadline-off
python3 scripts/paired_transport.py reports/local/queue-deadline.json --collect queue-deadline
python3 scripts/paired_transport.py reports/performance-audit/queue-deadline-off-2027-01-01/paired.json
python3 scripts/paired_transport.py reports/performance-audit/queue-deadline-2027-01-01/paired.json
```

## Playing the last reply after END

On `20ef637`, clicking Finish just after upload or just after playback started stopped the last source early in all four combinations of those actions and whole or 20 ms speech delivery. The browser previously cleared the player on both `end` submission and socket close. Input cancellation is now separate. A requested clean close lets a running player finish while the socket and its timers are released. A separate one-shot timer bounds cleanup even if an `ended` event is lost.

[The observations and SHA-256 fingerprints](../reports/performance-audit/complete-playback-2027-01-02/results.json) cover a muted `Google Chrome 159.0.8154.113` on Apple M2 Pro, macOS 26.3 arm64. Each case started a fresh browser and JVM with a fixed 512 MiB heap. The four baseline reproductions used Java 17. All four cases then ran once on each of Java 17.0.21.1, 21.0.13.1, 25.0.5.1. Each used two 100 ms replies, one five-second reply, then a final five-second burst. The page captured a synthetic stream through its microphone worklet. Local HTTP peers checked the WAV upload, prompt and synthesis input. Studio used `config/voice.yaml` with loopback peers and the indicated PCM setting.

Across 12 checks, the socket closed 23.1–153.1 ms after stopping capture. The final source ended at 5019.5–5034.3 ms. Each run checked all 120000 final samples, one or 250 frames, natural source completion, absence of forced stops, the `end` message, clean `1000` and player closure. This is a lifecycle check with one observation per combination. It measures neither physical speaker output nor a throughput ratio. CPU and allocation were not sampled for this check.

```sh
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
node --test scripts/test_console.cjs
python3 scripts/verify_voice_completion.py "$BROWSER"
```

## Speech before the final chat delta

By default, speech waits for the end of the text turn, even with PCM chunks enabled. Holding the chat stream after the first sentence caused both example configurations to time out in the test waiting for the first audio. With an [explicit delimiter](../ominicat-providers/README.md#one-early-speech-request) and the HTTP queues enabled, the five-stage tests receive the prefix before the chat response ends, then check interruption, continued sample offsets, idle expiration with no successful boundary and reuse of the only slot. The original input containing both the prefix and a pending suffix is forwarded unchanged. The suffix must never reappear after recovery.

The [revision control](../reports/performance-audit/first-speech-off-2027-01-02/paired.json) compares `376d271` and the candidate with early speech disabled. The [option comparison](../reports/performance-audit/first-speech-2027-01-02/paired.json) runs both modes on the same candidate. `FirstSpeechTrial` isolates the final two stages on a WebSocket. Chat and speech each have a queue of 16 frames. One text input triggers two SSE deltas and a completion marker. The speech peer serves identical samples in both modes. A makes one request. B sets `firstSpeechDelimiter` to `。` and makes two requests for a matching turn. In `miss` the delimiter is absent from both deltas. The client checks the original texts, their order relative to four 20 ms PCM packets, every sample and its position, and one successful boundary. The peers check each request and the trial requires a normal close and resource release.

`burst` and `miss` introduce no extra delays. `tail-500` and `tail-5000` pause the SSE stream for 500 and 5000 ms between deltas. `cost` adds a 120 ms delay to each synthesis request, and `tail-cost` includes that cost and the 500 ms text pause. The first milestone ends at the first verified PCM packet. The full time ends after the final boundary. These are controlled delays and synthetic audio. Real synthesis of separate phrases can change audio duration, inflection, total latency and cost.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1 and fixed 512 MiB heap. Each row has 12 fresh JVMs in ABBA, BAAB and ABBA order. Each process warms up 48 immediate exchanges and measures 128, or warms up 2 delayed exchanges and measures 5. Times show means and ranges of six process means per side. Ratios use three paired blocks. Cold measures the entire first exchange on an established socket. CPU and allocation include the local peers. Separate JFR runs for `burst` recorded 3 → 4 collections with 5.67 → 8.78 ms of pauses.

| Case | Milestone A ms | Milestone B ms | Milestone A/B | Full A ms | Full B ms | Full A/B |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| revision-burst | 1.44 [1.42–1.48] | 1.45 [1.40–1.49] | 1.00× [0.98–1.02] | 1.52 [1.51–1.55] | 1.53 [1.49–1.56] | 1.00× [0.97–1.01] |
| miss | 1.46 [1.43–1.51] | 1.46 [1.42–1.53] | 1.00× [0.96–1.03] | 1.53 [1.51–1.58] | 1.53 [1.49–1.59] | 1.00× [0.97–1.04] |
| burst | 1.44 [1.38–1.46] | 1.30 [1.28–1.33] | 1.11× [1.10–1.12] | 1.51 [1.46–1.54] | 1.84 [1.80–1.86] | 0.82× [0.82–0.83] |
| cost | 138.70 [135.88–140.29] | 139.96 [139.00–141.01] | 0.99× [0.98–1.00] | 139.82 [136.92–141.65] | 272.77 [270.75–274.17] | 0.51× [0.51–0.52] |
| tail-500 | 519.93 [518.68–521.15] | 5.32 [5.13–5.58] | 97.84× [95.85–100.35] | 520.91 [519.51–522.16] | 520.11 [519.10–521.05] | 1.00× [1.00–1.00] |
| tail-cost | 647.46 [644.51–651.01] | 139.41 [138.46–140.52] | 4.64× [4.62–4.68] | 648.69 [646.13–652.23] | 649.82 [647.54–650.83] | 1.00× [0.99–1.00] |
| tail-5000 | 5019.37 [5016.13–5021.56] | 5.93 [5.63–6.54] | 848.14× [810.59–890.52] | 5020.38 [5017.52–5022.49] | 5021.45 [5020.21–5022.50] | 1.00× [1.00–1.00] |

| Case | Process CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: |
| revision-burst | 6017.22 → 6054.66 | 193.78 → 193.97 | 60.42 → 60.91 |
| miss | 6062.47 → 5875.46 | 193.92 → 193.78 | 60.60 → 60.84 |
| burst | 6024.88 → 7684.44 | 194.54 → 241.99 | 61.92 → 59.87 |
| cost | 26203.67 → 40970.70 | 214.98 → 264.28 | 196.06 → 309.87 |
| tail-500 | 30961.30 → 36449.00 | 234.32 → 278.57 | 580.77 → 561.82 |
| tail-cost | 37313.13 → 49948.13 | 236.45 → 281.86 | 717.11 → 689.62 |
| tail-5000 | 36780.23 → 44223.63 | 240.66 → 282.69 | 5083.66 → 5061.99 |

The first verified PCM packet arrived in 5.93 ms instead of 5019.37 ms in the five-second pause case, an average 848.14× across the three blocks. Both complete responses took about 5.02 s. CPU increased 20.2% and allocation 17.5%. At 500 ms the first packet ratio was 97.84×, falling to 4.64× with a 120 ms cost per synthesis. Without a chat pause that same cost increased complete time from 139.82 to 272.77 ms with no earlier audio. Even the immediate burst cost 1.84 ms instead of 1.51 ms. A delimiter miss left completion at 1.53 ms. Enable the split only when the next text is likely to take long enough to justify another call. All data come from synthetic peers. These are delivery timings, independent of the downstream playback clock.

Separate JFR recordings cover startup, 48 warmups and 128 measurements per process. CPU gives the leading leaf and sample count. Allocation gives the highest weighted class. Short recordings can have ties.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `burst` | A | `ImageLocation.decompress` (1) | `byte[]` | 3 | 5.67 |
| `burst` | B | `ExchangeImpl.<init>` (4) | `byte[]` | 4 | 8.78 |

```sh
git worktree add --detach reports/local/first-speech-base 376d271e229f2512381a9d6899d0b8c6bcb60ead
(cd reports/local/first-speech-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
python3 scripts/paired_transport.py reports/local/first-speech-off.json --base reports/local/first-speech-base --collect first-speech-off
python3 scripts/paired_transport.py reports/local/first-speech.json --collect first-speech
python3 scripts/paired_transport.py reports/performance-audit/first-speech-off-2027-01-02/paired.json
python3 scripts/paired_transport.py reports/performance-audit/first-speech-2027-01-02/paired.json
```

## Choosing a voice example

The [two published examples](../reports/performance-audit/streaming-example-2027-01-02/paired.json) use identical server code and a real loopback WebSocket. The launcher changes only the port, provider URLs, authentication and model names to run local synthetic HTTP peers. A uses `config/voice.yaml` and returns whole speech. B uses [interactive voice](configuration.md#interactive-voice) with 20 ms frames, three ordered queues, a 30 s queue wait and a 10 s chat progress limit. Both wait for the final chat delta before synthesis. This tests the combined choice of settings. For individual changes see [chunking](#voice-from-microphone-packets-to-synthesized-pcm) and [overlap](#processing-the-next-utterance-during-speech-synthesis).

Each utterance sends 25 prerecorded 20 ms microphone frames without capture delays and a boundary. The test checks every uploaded WAV sample, the rolling 16-turn prompt, two chat deltas, all synthesized PCM and positions, both boundaries, peer counts, `1000` close and resource release. The first four milestones measure from the first microphone packet to the first verified reply audio. The one-second burst is unpaced. Paced cases send 960 bytes every 20 ms. The delayed case adds 120 ms for recognition and 180 ms for chat. For the pair, the client submits the next utterance after receiving the first audio message. Its milestone ends when the recognition peer validates the **second** complete upload. Full time includes both replies. No external models or sound devices participate.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1 and fixed 512 MiB heap. Each row has 12 fresh JVMs in ABBA, BAAB and ABBA order. Each process warms up 48 immediate exchanges and measures 128, or warms up 2 paced exchanges and measures 5. Times show means and ranges of six process means per side. Ratios use three paired blocks. Cold measures the first complete exchange after connection. CPU and allocation include the peers. The archive pins both YAML files and all fixture and runtime artifacts. Separate JFR runs for `example-burst` recorded 5 → 5 collections with 10.52 → 11.52 ms of pauses.

| Case | Milestone A ms | Milestone B ms | Milestone A/B | Full A ms | Full B ms | Full A/B |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| example-burst | 2.53 [2.49–2.57] | 2.29 [2.23–2.39] | 1.10× [1.09–1.11] | 2.54 [2.50–2.58] | 2.63 [2.57–2.74] | 0.96× [0.96–0.97] |
| example-paced-1s | 1021.58 [1016.24–1024.30] | 37.84 [32.61–41.14] | 27.02× [26.14–27.77] | 1021.71 [1016.34–1024.45] | 1017.27 [1015.09–1019.21] | 1.00× [1.00–1.01] |
| example-paced-5s | 5022.31 [5020.95–5024.26] | 37.00 [33.98–40.09] | 135.72× [134.92–136.65] | 5022.46 [5021.09–5024.39] | 5016.60 [5014.79–5019.75] | 1.00× [1.00–1.00] |
| example-delayed-5s | 5343.27 [5338.67–5347.35] | 358.16 [354.78–360.61] | 14.92× [14.84–14.99] | 5343.41 [5338.78–5347.49] | 5336.70 [5332.98–5339.18] | 1.00× [1.00–1.00] |
| example-pair-paced-5s | 5025.42 [5023.69–5027.56] | 42.56 [41.15–44.41] | 118.13× [115.26–121.64] | 10042.34 [10040.28–10044.18] | 10024.78 [10022.23–10026.74] | 1.00× [1.00–1.00] |

| Case | Process CPU µs | KiB/op | Cold ms |
| --- | ---: | ---: | ---: |
| example-burst | 10750.19 → 13253.20 | 1045.06 → 1133.13 | 63.49 → 66.54 |
| example-paced-1s | 111624.83 → 172767.27 | 1153.26 → 1205.62 | 1078.12 → 1060.61 |
| example-paced-5s | 229854.33 → 444149.40 | 4806.41 → 4226.73 | 5092.38 → 5061.68 |
| example-delayed-5s | 247663.83 → 467101.43 | 4808.16 → 4225.93 | 5425.58 → 5390.01 |
| example-pair-paced-5s | 422601.43 → 804540.33 | 9609.98 → 8567.54 | 10117.69 → 10071.09 |

The timeout trial also ran with the full published budgets. Holding a first synthesis for 5 s before headers and then sending five 20 ms frames 5.5 s apart kept body reads active. The second boundary expired behind it at 30017 ms. Three chat deltas about 6 s apart renewed the content limit twice. Continuing comments alone produced a close after 22112 ms from the initial upload. Each timeout produced `1011` and a fresh session completed on the only slot with a zero sample origin. An interrupted session also accepted another turn after the old 30 s queue alarms were due. The standard test suite uses a shortened wait for each limit under test.

Choose B when the peer supplies PCM progressively and the client plays positioned chunks. At five seconds, first PCM improves by 135.72× and the second upload reaches ASR 118.13× sooner. Completing the response still takes about five seconds per turn. The added ASR and chat waits cut the first-PCM ratio to 14.92×. On five-second replies process CPU including both peers rises from 230 to 444 ms. With an immediate response, B takes 2.63 ms to finish against A’s 2.54 ms. Keep A for a simpler one-response client. These comparisons combine settings and do not isolate queue or packet costs.

Separate JFR recordings cover startup, 48 warmups and 128 measurements per process. CPU gives the leading leaf and sample count. Allocation gives the highest weighted class. Short recordings can have ties.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `example-burst` | A | `Random.nextBytes` (4) | `byte[]` | 5 | 10.52 |
| `example-burst` | B | `ServerImpl$Exchange.run` (2) | `byte[]` | 5 | 11.52 |

```sh
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
./mvnw -B -ntp -pl ominicat-server -am -Dtest=StreamingVoiceTest -Dominicat.testVoiceExampleTimeout=true -Dsurefire.failIfNoSpecifiedTests=false test
python3 scripts/paired_transport.py reports/local/streaming-example.json --collect streaming-example
python3 scripts/paired_transport.py reports/performance-audit/streaming-example-2027-01-02/paired.json
```

## Distinguishing provider timeouts

When the hard deadline closed a subscription between reads, a later read only reported a closed stream. `TimerRaceTest` waits for the real timer and checks the original reason, including an earlier chat content limit. A normal close stays distinct. The first failure to close the session increments the failure counter once and can contribute to either the WebSocket or the provider timeout family. Synthetic peers verify all five provider phases and reconnect on one slot. An HTTP `504`, a manual interrupt and an unrelated exception with the same text do not qualify.

The table measures the successful path. `ProviderDeadlineProbe` checks chat deltas, PCM and boundaries over loopback HTTP, with a 5 s content budget on chat and a 5 s read budget in the idle cases. It includes the synthetic HTTP peer and excludes WebSocket, metrics scraping and real models. The sixth iteration with teardown is archived separately.

Baseline `e8d929e` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/timeout-phases-2027-01-02/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `chat-1` | 128480.22 [123667.07–133555.22] | 128745.39 [126450.52–136233.79] | 1.00× [0.97–1.02] | 80723.64 → 80937.98 |
| `chat-128` | 174343.49 [172118.58–175377.76] | 175116.07 [170345.79–180594.15] | 1.00× [0.98–1.02] | 191505.52 → 191341.05 |
| `chat-128-idle` | 179486.40 [175250.95–194267.57] | 177409.52 [172745.96–191743.24] | 1.01× [0.97–1.06] | 191361.69 → 191319.51 |
| `chat-128-comments` | 222771.79 [217374.36–228073.14] | 220981.65 [216708.92–223441.39] | 1.01× [1.00–1.02] | 292691.38 → 292618.93 |
| `chat-1024` | 573572.25 [562708.94–580829.70] | 591050.16 [571821.21–670861.07] | 0.97× [0.92–1.00] | 979888.32 → 980204.52 |
| `speech-640` | 126249.70 [121554.81–129535.66] | 127173.13 [123623.03–131772.68] | 0.99× [0.97–1.02] | 51004.01 → 51156.77 |
| `speech-48000` | 138289.87 [134972.05–140126.22] | 140551.39 [135296.33–144107.72] | 0.98× [0.98–0.98] | 194255.97 → 194313.65 |
| `speech-48000-idle` | 140087.24 [136993.09–148091.68] | 138809.38 [135757.22–143380.00] | 1.01× [0.99–1.04] | 194045.31 → 194042.56 |

With 1, 128 and 1024 deltas the ratios were 1.00× [0.97–1.02], 1.00× [0.98–1.02] and 0.97× [0.92–1.00]. Adding a heartbeat and an empty delta before each of 128 real deltas measured 1.01× [1.00–1.02], allocating 286 → 286 KiB/op. Speech at 640 bytes and at 48000 bytes with the idle clock measured 0.99× [0.97–1.02] and 1.01× [0.99–1.04]. The largest increase in mean time was 3.0% for `chat-1024`.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `chat-128-comments` | A | `UTF_8$Decoder.decodeArrayLoop` (9) | `JsonReadContext` | 20 | 40.56 |
| `chat-128-comments` | B | `UTF_8$Decoder.decodeArrayLoop` (8) | `JsonReadContext` | 20 | 40.30 |

```sh
git worktree add --detach reports/local/timeout-phases-base e8d929ea7cd44e671e58d6c93b6aebb01ef8a177
(cd reports/local/timeout-phases-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/timeout-phases.json --base reports/local/timeout-phases-base --collect timeout-phases
python3 scripts/paired_workload.py reports/performance-audit/timeout-phases-2027-01-02/paired.json
```

## One alarm per provider queue

With one synthesis worker held, 512 pending frames used 512 scheduled tasks. `SharedAlarmTest` checks there is now just one. Each frame still owns its original monotonic deadline. Starting the first frame allows an early wakeup to recheck the next deadline. An interrupt cancels the last alarm, the old callback cannot own a replacement queue and the worker checks the time again on entry. A staggered test keeps the second frame waiting across the original wakeup and checks that it cannot start or expire early.

`QueueAlarmProbe` discovers the actual speech plugin and passes through transcripts with no HTTP or model. One operation submits a batch to its serial worker and verifies frame identity, callback order and completion. For `live` the worker can process frames immediately. For `held` one extra output waits while the measured backlog builds. `disabled` does the same without scheduling deadlines. Otherwise the wait limit is 5000 ms. Capacity is 1024. Time and allocation are per batch, including probes and synchronization. Iteration six with worker teardown is archived separately. The separate timeout check uses loopback peers and `config/voice-streaming.yaml`.

Baseline `6ceb1ba` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/queue-alarms-2027-01-02/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `live-1` | 8944.86 [8678.64–9617.94] | 8888.59 [8721.02–9437.12] | 1.01× [0.97–1.04] | 536.50 → 528.54 |
| `live-16` | 10957.68 [10827.53–11200.77] | 9321.29 [9170.10–9526.13] | 1.18× [1.16–1.19] | 5108.62 → 3168.46 |
| `live-256` | 91321.88 [88526.97–94930.08] | 51962.48 [50963.81–54240.59] | 1.76× [1.73–1.80] | 79236.63 → 45436.94 |
| `live-1024` | 339364.10 [336297.53–345137.98] | 245123.09 [232839.96–265642.47] | 1.39× [1.33–1.44] | 315506.57 → 181155.33 |
| `held-1` | 18105.86 [17297.26–19750.68] | 17898.30 [17611.71–18650.43] | 1.01× [0.97–1.06] | 1096.94 → 1080.99 |
| `held-16` | 19793.76 [19464.66–20754.62] | 18663.21 [18521.45–18699.17] | 1.06× [1.04–1.09] | 5657.77 → 3720.49 |
| `held-256` | 59739.40 [57883.66–61906.31] | 39274.49 [38577.68–40095.16] | 1.52× [1.51–1.53] | 78642.35 → 45960.71 |
| `held-1024` | 190108.94 [186778.55–196462.18] | 106224.30 [105477.61–106995.72] | 1.79× [1.77–1.82] | 312123.28 → 181130.37 |
| `disabled-256` | 24655.68 [24541.88–24816.20] | 24644.51 [24532.35–24781.20] | 1.00× [1.00–1.01] | 37432.26 → 37432.26 |

For a free worker, 1 and 1024 frames measured 1.01× [0.97–1.04] and 1.39× [1.33–1.44]. For a held worker with 16 and 1024 frames pending the ratios were 1.06× [1.04–1.09] and 1.79× [1.77–1.82]. Allocation for the latter was 305 → 177 KiB/op. With wait timeouts disabled the 256-frame control measured 1.00× [1.00–1.01]. The deployed streaming example closed after 22105 ms when chat stalled after three deltas and 30017 ms when the second boundary waited behind continuing PCM. Both reported the expected timeout phase and admitted a new session on the same slot. A four-session test holds ASR, chat and two speech responses open. Three clients interrupt and send replacements before reading their acknowledgements. Only the fourth session times out. A fifth connection reuses its slot while all four HTTP handlers are still open. The test verifies isolated prompts, PCM positions and a single queue timeout through the metrics endpoint on Java 17, 21 and 25.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `held-1024` | A | `ScheduledThreadPoolExecutor$DelayedWorkQueue.siftDown` (92) | `Executors$RunnableAdapter` | 27 | 32.93 |
| `held-1024` | B | `LockSupport.unpark` (18) | `QueueAlarmProbe$Batch$Call` | 28 | 33.68 |

```sh
git worktree add --detach reports/local/queue-alarms-base 6ceb1ba4f1cd70fcd2b79db8ef6fa52e32b4d8fa
(cd reports/local/queue-alarms-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/queue-alarms.json --base reports/local/queue-alarms-base --collect queue-alarms
python3 scripts/paired_workload.py reports/performance-audit/queue-alarms-2027-01-02/paired.json
```

## Waiting for a complete speech packet

A speech response can keep the read clock alive with one byte at a time. With `pcmChunkMillis` enabled, `openai-speech` can now set `contentIdleTimeoutMillis` to bound the wait for a complete PCM packet or EOF. The first wait starts at headers. Each successful full packet delivery starts the next wait. The same body reader and fixed deadline serve speech and chat. No new scheduled task is needed.

For `config/voice-streaming.yaml`, the local provider flushed three 960-byte packets about 7200 ms apart, then single bytes every 2400 ms. The third full packet arrived after the initial 12000 ms limit. The 10000 ms read-idle limit was never reached. With the example timers, `StreamingVoiceTest` observed the `1011` close at 26436 ms on Java 17 and 26430 ms on Java 25 after the first microphone send, ahead of the 30000 ms fixed body budget. The test checks a single `content_idle` failure, then reuses the only session slot and receives a clean reply, sample position zero, terminal frames and `1000` before releasing the old peer. Without packet expiry, the short version of the test timed out waiting for the close. Other checks cover a stall before any packet, failure during delivery, a short final packet, the fixed limit during continuous audio and an earlier read timeout.

[Successful exchanges and SHA-256 fingerprints](../reports/performance-audit/pcm-progress-2027-01-02/paired.json) compare baseline `d4b23b5` (A), candidate without the new clock (B) and candidate with a 12000 ms packet limit (C). `ProviderDeadlineProbe` measures serialization, a real loopback HTTP call, PCM delivery and validation of every byte, position, read-only view and boundary. Numbers are payload bytes. The `pcm` cases use 20 ms packets. Two rows also enable a 5000 ms read-idle limit. The last row retains whole-response delivery in all variants. No model time or artificial pause enters the matrix.

Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, JMH 1.37, one caller, GC profiling and 512 MiB fixed heap. Each row uses 18 fresh JVMs (ABCCBA, BCAACB, CABBAC), each with 3 × 500 ms warmup and 5 × 500 ms measurement. A sixth iteration including teardown is archived separately. Times show mean and range of six process means per variant. Ratios show the mean and range of three block ratios. Allocation covers both peers.

| Case | A µs | B µs | C µs | A/B | B/C | KiB/op (A → B → C) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `pcm-640` | 129.72 [123.58–136.92] | 132.12 [124.37–138.55] | 128.39 [123.83–138.93] | 0.98 [0.96–1.00] | 1.03 [0.94–1.09] | 50.33 → 50.52 → 50.42 |
| `pcm-960` | 130.51 [123.88–137.71] | 129.32 [123.05–135.06] | 126.04 [120.88–135.72] | 1.01 [0.98–1.07] | 1.03 [0.97–1.10] | 50.91 → 50.97 → 50.83 |
| `pcm-48000` | 139.41 [136.75–144.68] | 139.69 [135.76–142.55] | 147.67 [136.56–166.25] | 1.00 [0.99–1.00] | 0.95 [0.91–0.99] | 148.97 → 149.32 → 148.91 |
| `pcm-48000-idle` | 139.71 [136.54–143.67] | 139.95 [137.43–141.98] | 140.35 [138.17–143.89] | 1.00 [0.98–1.01] | 1.00 [0.99–1.00] | 148.93 → 149.19 → 148.86 |
| `pcm-240002-idle` | 328.91 [319.32–345.72] | 325.09 [319.34–331.14] | 331.72 [325.34–346.48] | 1.01 [1.00–1.04] | 0.98 [0.96–1.00] | 554.03 → 553.48 → 553.74 |
| `speech-48000` | 140.73 [130.47–147.96] | 140.37 [134.07–146.24] | 142.62 [139.86–148.27] | 1.00 [0.98–1.03] | 0.98 [0.96–1.02] | 189.87 → 189.63 → 189.84 |

The first series was 5.7% slower with the progress clock in `pcm-48000`. A [complete repeat](../reports/performance-audit/pcm-progress-repeat-2027-01-02/paired.json) uses the same sources, JARs, JVM, settings and schedule for all six cases.

| Case | A µs | B µs | C µs | A/B | B/C | KiB/op (A → B → C) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `pcm-640` | 128.60 [125.58–134.43] | 126.30 [118.32–131.44] | 129.27 [124.91–135.65] | 1.02 [0.98–1.07] | 0.98 [0.91–1.01] | 50.44 → 50.22 → 50.19 |
| `pcm-960` | 128.75 [124.59–131.81] | 126.85 [123.01–131.08] | 128.58 [123.82–140.12] | 1.02 [1.01–1.03] | 0.99 [0.97–1.01] | 50.83 → 50.67 → 51.08 |
| `pcm-48000` | 138.95 [137.18–140.34] | 142.58 [138.07–159.46] | 139.43 [136.93–141.69] | 0.98 [0.93–1.00] | 1.02 [0.99–1.07] | 148.71 → 149.14 → 148.77 |
| `pcm-48000-idle` | 137.63 [135.73–138.65] | 139.26 [136.32–143.72] | 139.03 [135.97–140.43] | 0.99 [0.98–1.00] | 1.00 [0.99–1.02] | 148.95 → 148.86 → 148.85 |
| `pcm-240002-idle` | 330.06 [325.16–335.78] | 326.96 [321.21–332.72] | 334.43 [325.44–348.98] | 1.01 [1.00–1.02] | 0.98 [0.96–1.00] | 553.97 → 554.03 → 553.72 |
| `speech-48000` | 139.67 [136.28–146.12] | 138.42 [136.25–140.42] | 140.92 [138.01–149.27] | 1.01 [0.99–1.03] | 0.98 [0.96–1.00] | 189.53 → 189.54 → 189.57 |

The single-clock slowdown did not repeat. For `pcm-48000` the B/C ratios were 0.95 and 1.02. With both idle clocks the 48000-byte case measured 1.00 in both runs. The 240002-byte case took about 2% longer with packet checks in each run. The unchunked control, which never activates that clock, showed a similar difference. Allow for measurement noise and per-packet checks when setting a limit. The separate JFR runs were led by `Utils.checkHeader` (9 samples), `LeftOverInputStream.<init>` (4) and `Request.headers` (5). Byte arrays had the largest allocation weight in all three.

Separate full-process JFR runs of `pcm-48000-idle` included startup, two one-second warmups and three one-second measurements in the recording JVM. They recorded 17 → 17 → 16 collections and 36.8 → 37.0 → 34.1 ms of total pauses in A, B and C order.

```sh
git worktree add --detach reports/local/pcm-progress-base d4b23b585e8e3af8c88905ade889dcc724bb1136
(cd reports/local/pcm-progress-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/pcm-progress.json --collect pcm-progress --base reports/local/pcm-progress-base
python3 scripts/paired_workload.py reports/local/pcm-progress-repeat.json --collect pcm-progress --base reports/local/pcm-progress-base
python3 scripts/paired_workload.py reports/performance-audit/pcm-progress-2027-01-02/paired.json
python3 scripts/paired_workload.py reports/performance-audit/pcm-progress-repeat-2027-01-02/paired.json
./mvnw -B -ntp -pl ominicat-server -am -Dtest=SpeechContentTimeoutTest,StreamingVoiceTest -Dominicat.testVoiceExampleTimeout=true -Dsurefire.failIfNoSpecifiedTests=false test
```

## Parsing short chat events within one response

The first comparison covers UTF-8 decoding, bounded SSE framing, JSON validation and exact ordered text without HTTP. The old path (A) made one parser per event. B uses one reader per response for complete object candidates up to 2048 UTF-16 units with no surrounding whitespace. Each read exposes only one event. Both the unread input and Jackson’s buffered characters must be exhausted before emission. Long events, padded objects and other roots keep direct array parsing. A reader for every payload slowed large strings in a pilot. The threshold limits copying and leaves all existing line and event limits intact.

The single event, eight large comments and eight large payloads are controls. Other cases use 128 deltas. `metadata` adds request IDs, nested fields, escaped text and Unicode. `mixed` interleaves eight 4096-character prefixes. `padded` appends two spaces per event.

Baseline `b724f21` (A) and candidate (B) use the same [first fixture](../reports/performance-audit/event-window-2027-01-02/paired.json) and [second fixture](../reports/performance-audit/event-window-http-2027-01-02/paired.json) on separate server JARs. Both archives include all iterations and SHA-256 hashes for sources and artifacts. Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, JMH 1.37, 512 MiB fixed heap and one caller with GC profiling. Each JVM runs 3 × 500 ms warmup, then 5 × 500 ms measurement. The sixth iteration with teardown is archived separately for fixtures that own workers. Times show the mean and range of six JVM means per side. A/B reports the mean and range of three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `one` | 966.33 [953.51–991.29] | 977.74 [963.84–1005.44] | 0.99× [0.97–1.01] | 26016.01 → 26072.01 |
| `ascii` | 27771.34 [27120.49–28393.71] | 23735.57 [23251.14–24209.29] | 1.17× [1.17–1.18] | 123552.33 → 32168.28 |
| `unicode-cr` | 37999.36 [36556.86–38728.00] | 33246.46 [32131.93–34002.97] | 1.14× [1.12–1.17] | 127648.45 → 36264.39 |
| `fragmented` | 53800.30 [52703.10–54553.30] | 49224.12 [48182.08–49840.07] | 1.09× [1.08–1.10] | 127648.63 → 36264.58 |
| `multiline` | 28280.41 [27738.37–28582.71] | 23978.39 [23597.30–24185.98] | 1.18× [1.16–1.19] | 123552.34 → 32168.28 |
| `comment-32k` | 108540.53 [106248.08–110378.89] | 106280.07 [106168.72–106392.38] | 1.02× [1.02–1.03] | 33173.28 → 28173.24 |
| `payload-16k` | 154263.88 [152137.00–156033.69] | 154135.03 [152379.25–156639.07] | 1.00× [0.99–1.01] | 310961.82 → 311017.82 |
| `metadata` | 99207.01 [96720.37–104839.63] | 95565.82 [93263.37–97017.70] | 1.04× [1.02–1.07] | 131709.17 → 40305.12 |
| `mixed` | 65088.80 [64825.22–65528.53] | 61166.68 [60741.52–61486.36] | 1.06× [1.06–1.07] | 201700.77 → 116064.72 |
| `padded` | 27879.14 [27222.67–28345.66] | 27779.04 [27251.57–28522.81] | 1.00× [1.00–1.01] | 123552.33 → 123608.33 |

Reading 128 short ASCII deltas took 27.77 → 23.74 µs and allocation fell 74.0%. The Unicode and seven-byte fragment ratios were 1.14× and 1.09×. With metadata the time ratio was 1.04× and allocation fell from 131709 to 40305 B/op. A single delta measured 0.99×. Large and padded cases were near parity. Those last two controls each allocated 56 B/op more, independent of event count in these runs.

The second comparison uses local HTTP, the same server JARs and content deadlines on both sides. The comments case inserts a heartbeat and an empty update before each real delta.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `chat-1` | 128063.12 [124581.08–132919.62] | 130349.59 [126734.82–139252.02] | 0.98× [0.96–1.02] | 81095.40 → 80943.27 |
| `chat-128` | 177008.31 [175734.68–179015.29] | 169483.20 [165018.04–171704.68] | 1.04× [1.04–1.06] | 193307.62 → 102001.38 |
| `chat-128-idle` | 177854.31 [174742.77–182495.82] | 171559.37 [167884.14–179120.24] | 1.04× [1.02–1.05] | 193412.17 → 102168.99 |
| `chat-128-comments` | 227882.12 [224159.13–236632.49] | 211621.16 [210310.02–213578.54] | 1.08× [1.06–1.09] | 292706.07 → 109095.48 |
| `chat-1024` | 596740.99 [573931.24–682915.75] | 547780.75 [524485.07–633562.26] | 1.09× [1.00–1.19] | 980162.26 → 243329.84 |

The HTTP path took 177.01 → 169.48 µs for 128 deltas and 227.88 → 211.62 µs with comments. At 1024 deltas, allocation fell 75.2%, while the three time ratios ranged from 1.00× to 1.19×. One delta measured 0.98× [0.96–1.02]. Streaming helps amortize the per-response state.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `metadata` | A | `UTF_8$Decoder.decodeArrayLoop` (107) | `JsonReadContext` | 21 | 29.60 |
| `metadata` | B | `UTF_8$Decoder.decodeArrayLoop` (103) | `byte[]` | 8 | 12.56 |
| `chat-128-comments` | A | `ReaderBasedJsonParser._parseName` (12) | `ReaderBasedJsonParser` | 20 | 41.38 |
| `chat-128-comments` | B | `ReaderBasedJsonParser._parseName` (14) | `byte[]` | 9 | 20.50 |

```sh
git worktree add --detach reports/local/event-window-base b724f214d3e91beba189a9dbdb01ae8bdfb9f460
(cd reports/local/event-window-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
for key in event-window event-window-http; do
  python3 scripts/paired_workload.py "reports/local/$key.json" --base reports/local/event-window-base --collect "$key"
done
python3 scripts/paired_workload.py reports/performance-audit/event-window-2027-01-02/paired.json
python3 scripts/paired_workload.py reports/performance-audit/event-window-http-2027-01-02/paired.json
```

## Studio voice through the browser

This measures the page, Java server and three synthetic HTTP endpoints together. The driver supplies a constant signal to `getUserMedia` and presses the record button. Native audio capture runs for about 240 ms after the level rises. Time starts on the stop click. Check that the microphone track stops, that the uploaded mono PCM matches the 16 kHz WAV, and that the prompt includes prior turns. Two SSE text deltas drive a single speech request. For each measured reply the peer sends 960 bytes every 20 ms for five seconds. Check both turn boundaries, positions for chunked audio, all 120,000 samples in scheduled 24 kHz buffers, ended events and close code `1000`.

A and B use `4499498`. A uses whole responses. B enables `pcmChunkMillis: "20"`. C keeps that setting and schedules audio before the log can force layout. It also updates the two most recent event lists without rebuilding their existing rows. Each run reads the five stages from `config/voice.yaml` with ephemeral loopback addresses, synthetic models and empty credentials. The driver is identical in temporary page overlays. The [record](../reports/performance-audit/studio-voice-2027-01-02/browser.json) contains timings, counts and SHA-256 hashes of both JARs, code and fixture. It excludes audio content.

On Apple M2 Pro, macOS 26.3 arm64, Google Chrome 159.0.8154.113 and Homebrew Java 17.0.21.1 with a 512 MiB fixed heap, run 18 fresh browser and server pairs in ABC CBA, BCA ACB, CAB BAC order. Warm up with two 100 ms replies sent immediately, then time two turns per process. Each cell shows the mean and range of six process means, in ms except for the last row. Ratios below use three paired blocks. These are browser clock observations. The output is muted. Neither audibility, browser allocation, network jitter nor external inference is measured.

| Observation | A | B | C |
| --- | ---: | ---: | ---: |
| Turn submitted | 1.47 [0.95–1.70] | 0.99 [0.60–1.30] | 1.04 [0.70–1.45] |
| First text | 13.57 [10.45–15.35] | 13.45 [9.40–17.55] | 13.14 [9.15–18.20] |
| First audio message | 5027.88 [5024.75–5030.90] | 40.25 [38.05–41.60] | 41.44 [37.05–45.40] |
| First source scheduled | 5035.91 [5033.05–5038.40] | 48.37 [43.90–50.65] | 41.60 [37.20–45.55] |
| Audio arrival to scheduling | 8.03 [7.15–9.90] | 8.12 [2.35–12.60] | 0.16 [0.10–0.20] |
| Planned start | 5035.91 [5033.05–5038.40] | 48.37 [43.90–50.65] | 41.60 [37.20–45.55] |
| Second boundary arrived | 5043.78 [5039.35–5047.10] | 5037.69 [5031.35–5050.10] | 5045.32 [5035.80–5053.95] |
| Second boundary handled | 5044.52 [5040.10–5047.80] | 5038.60 [5032.25–5051.25] | 5046.17 [5036.75–5054.90] |
| Log tail verified on next frame | 5046.61 [5040.65–5052.60] | 5039.27 [5032.95–5052.00] | 5046.79 [5037.40–5055.50] |
| Final ended event | 10035.78 [10032.70–10038.70] | 5060.16 [5057.10–5067.25] | 5049.51 [5043.15–5056.75] |
| Sum of gaps in requested times | 0.00 [0.00–0.00] | 12.44 [8.67–18.67] | 4.78 [2.00–8.00] |
| Log height reads | 7.00 [7.00–7.00] | 256.00 [256.00–256.00] | 256.00 [256.00–256.00] |

For first scheduling, A/B is 104.29 [100.55–110.32]× and A/C is 121.08 [118.92–122.59]×. For the final ended event A/C is 1.99 [1.99–1.99]×. These comparisons overlap. The change to the page itself is B to C. The arrival-to-scheduling interval includes the probe reading the frame. The last log observation verifies the scroll position inside a rendering callback, before paint. Requested gaps come from the audio clock and cannot establish acoustic dropouts.

Holding 20 ms delivery constant, the interval from first audio arrival to scheduling fell from 8.12 to 0.16 ms. C preserves existing rows in each recent list and schedules PCM before updating either list. It still reads the timeline height 256 times per measured turn. Requested gaps decreased from 12.44 to 4.78 ms on average, leaving two questions for separate trials. How much layout work can be deferred to a visible frame, and how much scheduling lead is useful before the first sample?

```sh
git worktree add --detach reports/local/browser-voice-base 449949883e704b7ac61b81951b82f2687b91c9ca
(cd reports/local/browser-voice-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
node --test scripts/test_console.cjs
python3 scripts/paired_studio_voice.py reports/local/studio-voice.json --base reports/local/browser-voice-base --browser /path/to/chromium
python3 scripts/paired_studio_voice.py reports/performance-audit/studio-voice-2027-01-02/browser.json
```

## Following a burst in the Studio log

Studio appends the rows and updates counts synchronously. The visible debug timeline shares one pending rendering callback with the graph. Repeated appends no longer force a layout read per message. Hidden views defer scrolling, clearing the log cancels its pending scroll and a retired callback cannot move a replacement view.

A uses `e1b882c` and B changes the page. Both enable 20 ms chunks in the [Studio voice fixture](#studio-voice-through-the-browser). Each five-second synthetic reply has 250 audio messages. The HTTP peer sends [one burst](../reports/performance-audit/studio-feed-2027-01-02/burst.json) or [one chunk every 20 ms](../reports/performance-audit/studio-feed-2027-01-02/paced.json). A fresh Google Chrome 159.0.8154.113 process drives the real page, worklet, WebSocket, five-stage Java server and local provider fixtures. The muted player schedules all 120,000 samples and the probe checks the log tail at the next rendering callback after the last turn boundary. This check includes layout on the page. It excludes physical display and speaker latency.

Each file pins scripts, sources and JARs on Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1 with a 512 MiB fixed heap. Each profile uses 12 fresh browser and server pairs in ABBA, BAAB, ABBA order. Two immediate 100 ms warmup replies precede two measured turns. Cells give mean and range across six process means in ms from clicking stop, except the sum of requested gaps in ms and the number of log height reads. No browser allocation, user microphone or live provider measurement.

| Observation | Burst A | Burst B | Paced A | Paced B |
| --- | ---: | ---: | ---: | ---: |
| First scheduled | 24.52 [18.50–29.45] | 17.03 [16.10–17.85] | 40.94 [34.45–43.90] | 41.55 [36.95–44.25] |
| First planned | 24.52 [18.50–29.45] | 17.03 [16.10–17.85] | 40.94 [34.45–43.90] | 41.55 [36.95–44.25] |
| Last boundary arrived | 137.57 [126.35–143.55] | 61.03 [57.45–63.90] | 5040.75 [5032.25–5046.90] | 5018.88 [5014.70–5021.30] |
| Log tail verified | 138.37 [126.95–144.45] | 63.76 [62.15–66.15] | 5045.63 [5039.75–5051.30] | 5028.32 [5017.65–5035.15] |
| Final ended event | 5024.64 [5018.60–5030.65] | 5017.26 [5015.10–5019.90] | 5048.33 [5045.15–5050.65] | 5044.66 [5042.65–5047.15] |
| Gaps in schedule | 0.00 [0.00–0.00] | 0.00 [0.00–0.00] | 4.11 [0.00–8.67] | 3.22 [0.00–7.33] |
| Height reads | 256.00 [256.00–256.00] | 4.00 [3.50–4.50] | 256.00 [256.00–256.00] | 244.83 [241.50–247.50] |

In a burst, layout reads dropped from 256 to 4 per turn. The rendering callback verified the log tail after 63.76 ms instead of 138.37 ms. At real-time pace there were still 244.83 reads because most chunks arrived on separate frames. First scheduling in that control measured 40.94 → 41.55 ms. Requested gaps remained at 3.22 ms on average. Measure the audio clock independently before attributing gaps to log updates.

```sh
git worktree add --detach reports/local/feed-base e1b882c3332546639f3cccd6780ee4c3afc830c4
(cd reports/local/feed-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
node --test scripts/test_console.cjs
for p in burst paced; do
  python3 scripts/paired_studio_voice.py "reports/local/feed-$p.json" --profile "$p" --base reports/local/feed-base --browser /path/to/chromium
  python3 scripts/paired_studio_voice.py "reports/performance-audit/studio-feed-2027-01-02/$p.json"
done
```

## Initial playback lead for timed turns

Studio schedules the first positioned buffer immediately but requests a playback time 8 ms ahead of the audio clock on an idle track. A buffer already scheduled at a turn boundary takes precedence. Within a turn, late packets cannot add another lead. Untimed audio keeps immediate playback. The extra time is silence and the existing 15 s budget still counts PCM only.

A uses `9ff9b69` and B changes the page. Both enable 20 ms chunks in the [Studio voice fixture](#studio-voice-through-the-browser). Each five-second synthetic reply has 250 audio messages. The HTTP peer sends [one burst](../reports/performance-audit/studio-lead-2027-01-02/burst.json) or [one chunk every 20 ms](../reports/performance-audit/studio-lead-2027-01-02/paced.json). A fresh Google Chrome 159.0.8154.113 process drives the real page, worklet, WebSocket, five-stage Java server and local provider fixtures. The muted player schedules all 120,000 samples and the probe checks the log tail at the next rendering callback after the last turn boundary. This check includes layout on the page. It excludes physical display and speaker latency.

Each file pins scripts, sources and JARs on Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1 with a 512 MiB fixed heap. Each profile uses 12 fresh browser and server pairs in ABBA, BAAB, ABBA order. Two immediate 100 ms warmup replies precede two measured turns. Cells give mean and range across six process means in ms from clicking stop, except the sum of requested gaps in ms and the number of log height reads. No browser allocation, user microphone or live provider measurement.

| Observation | Burst A | Burst B | Paced A | Paced B |
| --- | ---: | ---: | ---: | ---: |
| First scheduled | 15.99 [14.85–16.85] | 14.89 [12.60–16.60] | 40.69 [38.45–44.35] | 41.17 [37.30–47.25] |
| First planned | 15.99 [14.85–16.85] | 22.89 [20.60–24.60] | 40.69 [38.45–44.35] | 49.17 [45.30–55.25] |
| Last boundary arrived | 56.33 [53.30–60.00] | 53.88 [49.85–56.60] | 5017.21 [5014.80–5019.85] | 5018.69 [5016.00–5025.80] |
| Log tail verified | 58.62 [55.65–61.95] | 57.14 [53.20–60.85] | 5026.77 [5020.85–5032.40] | 5027.88 [5021.50–5036.80] |
| Final ended event | 5016.42 [5015.10–5018.05] | 5019.92 [5015.90–5021.40] | 5044.24 [5041.20–5045.40] | 5047.59 [5045.25–5053.05] |
| Gaps in schedule | 0.00 [0.00–0.00] | 0.00 [0.00–0.00] | 2.89 [0.67–5.33] | 0.44 [0.00–2.00] |
| Height reads | 3.92 [3.00–4.50] | 3.75 [3.50–4.00] | 245.83 [243.50–248.00] | 246.58 [244.50–249.50] |

With paced delivery, scheduling gaps affected 10/12 baseline turns and 2/12 after adding the lead. The mean total gap per turn fell from 2.89 to 0.44 ms. The two remaining gaps lasted 4.00 and 1.33 ms. The first scheduling call took place at 40.69 and 41.17 ms. Planned start moved to 49.17 ms and the last buffer ended 3.35 ms later on average. Bursts showed no gaps even without the lead. The 8 ms setting limits the initial wait while leaving room for variation between packets. Longer stalls can still interrupt playback.

The preceding 10 ms trial used the same method with `playbackLeadMs` set to 10. In its [paced runs](../reports/performance-audit/studio-lead-2027-01-02/ten-paced.json), 9/12 turns had a scheduling gap at baseline and 1/12 with the lead. The remaining gap lasted 7.33 ms. Planned start rose from 41.25 to 51.59 ms. Its [burst runs](../reports/performance-audit/studio-lead-2027-01-02/ten-burst.json) had no gaps on either side. Each trial compares against its own baseline. There are too few observations here to rank 8 and 10 ms by reliability.

```sh
git worktree add --detach reports/local/lead-base 9ff9b6947041b6b6ff92b64bb50b8b8d65f926ed
(cd reports/local/lead-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
node --test scripts/test_console.cjs
for p in burst paced; do
  python3 scripts/paired_studio_voice.py "reports/local/lead-$p.json" --profile "$p" --base reports/local/lead-base --browser /path/to/chromium
  python3 scripts/paired_studio_voice.py "reports/performance-audit/studio-lead-2027-01-02/$p.json"
  python3 scripts/paired_studio_voice.py "reports/performance-audit/studio-lead-2027-01-02/ten-$p.json"
done
```

## Decoding PCM for Studio playback

A is `7c05b5a`. B reads signed little-endian samples through views of decoded packets. Where supported, `Uint8Array.fromBase64` supplies the bytes directly. The fallback still converts the binary string returned by `atob`. A pending run retains up to 100 views and writes them to one audio buffer without repeatedly concatenating the input. Track continuity, the one-second and 1 MiB run limits, the 15 s total and the 32 source limit still apply.

[Decoding measurements](../reports/performance-audit/studio-decoding-2027-01-02/browser.json) call the page function after JSON parsing in Google Chrome 159.0.8154.113 on an Apple M2 Pro running macOS 26.3 arm64. A test clock and audio sink retain each output channel for exact sample checks outside timing. Each operation decodes and schedules a 20 ms packet, a single five-second packet or a burst of 250 packets at 24 kHz. The fallback runs hide native decoding. The probe includes typed array creation. It excludes log rendering, real audio devices, network transport and JVM execution. Browser allocation was not measured.

The probe warms up with 3 batches and measures 7. Each comparison uses 12 fresh processes in ABBA, BAAB, ABBA order. Time cells show the mean and range of six process averages. Speedups show the mean and range over the three paired blocks. The files include code and browser fingerprints.

| Input | Operations/batch | A µs/op | B µs/op | A/B |
| --- | ---: | ---: | ---: | ---: |
| mono-20ms | 4096 | 4.12 [4.04–4.22] | 1.81 [1.74–1.88] | 2.27 [2.26–2.30] |
| mono-5s | 24 | 742.96 [732.74–751.79] | 172.22 [169.64–174.40] | 4.31 [4.29–4.35] |
| stereo-5s | 12 | 1476.39 [1463.10–1491.67] | 337.10 [325.00–351.19] | 4.38 [4.34–4.44] |
| burst-5s | 12 | 724.40 [719.05–739.29] | 324.01 [310.71–333.33] | 2.24 [2.18–2.30] |
| legacy-20ms | 4096 | 3.65 [3.49–3.73] | 2.53 [2.42–2.65] | 1.44 [1.42–1.48] |
| legacy-burst | 12 | 705.95 [695.24–715.48] | 525.00 [507.14–540.48] | 1.34 [1.34–1.35] |

In separate [burst](../reports/performance-audit/studio-decoding-2027-01-02/burst.json) and [paced](../reports/performance-audit/studio-decoding-2027-01-02/paced.json) trials, the [full Studio fixture](#studio-voice-through-the-browser) runs 12 fresh browser and server pairs per profile on the same host, using local synthetic HTTP peers and Homebrew Java 17.0.21.1 with a fixed 512 MiB heap. Both use 20 ms PCM and the 8 ms lead. Two 100 ms warmups precede two five-second replies. Each checks all 120000 samples. The table uses ms from the stop click except for summed scheduling gaps. Each file pins both server JARs.

| Observation | Burst A | Burst B | Paced A | Paced B |
| --- | ---: | ---: | ---: | ---: |
| First PCM | 16.50 [14.60–18.70] | 14.33 [12.70–17.00] | 41.23 [37.05–45.00] | 41.03 [38.40–44.50] |
| First scheduled | 16.63 [14.65–18.80] | 14.48 [12.90–17.15] | 41.39 [37.15–45.20] | 41.23 [38.60–44.80] |
| Planned start | 24.63 [22.65–26.80] | 22.48 [20.90–25.15] | 49.39 [45.15–53.20] | 49.23 [46.60–52.80] |
| Gaps | 0.00 [0.00–0.00] | 0.00 [0.00–0.00] | 0.56 [0.00–2.00] | 0.00 [0.00–0.00] |
| Final ended event | 5022.22 [5019.50–5024.10] | 5019.43 [5016.60–5021.30] | 5048.45 [5045.15–5051.30] | 5047.13 [5044.60–5051.30] |

Processing a single 20 ms packet measured 2.27× with native decoding. Reading samples directly from the binary string improved fallback packet and burst processing by 1.44× and 1.34× in the same browser. A whole five-second stereo packet saved about 1.14 ms. These savings are local to the tested operation. In the full burst test the first packet already arrived 2.17 ms earlier. With paced responses the interval from first receipt to first scheduling changed from 0.17 to 0.20 ms. The browser timings overlap substantially, so these trials give little evidence for a change to perceived latency.

```sh
git worktree add --detach reports/local/decode-base 7c05b5afb672d0e2c4be56b5d77374e327fe0cf4
(cd reports/local/decode-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
node --test scripts/test_console.cjs
python3 scripts/verify_playback.py /path/to/chromium
python3 scripts/paired_media.py reports/local/decode.json --base reports/local/decode-base --browser /path/to/chromium --profile decoding
python3 scripts/paired_media.py reports/performance-audit/studio-decoding-2027-01-02/browser.json
for p in paced burst; do
  python3 scripts/paired_studio_voice.py "reports/local/decode-$p.json" --profile "$p" --base reports/local/decode-base --browser /path/to/chromium
  python3 scripts/paired_studio_voice.py "reports/performance-audit/studio-decoding-2027-01-02/$p.json"
done
```

## From recording stop to playback

The [Chrome runs](../reports/performance-audit/studio-examples-2027-01-02/browser.json) use the same server JAR, Studio assets and local peers for both [voice examples](#choosing-a-voice-example). A loads `config/voice.yaml`. B loads `config/voice-streaming.yaml`. Only the port, provider URLs, credentials and model names are rebound to the local fixture. A real AudioWorklet captures a synthetic signal for about 240 ms before the stop click starts the clock. Each measured turn checks the WAV upload, prompt, SSE text, two boundaries, all 120000 playback samples and the final ended event. The peer sends 960 bytes every 20 ms. Both modes play five seconds of muted audio. No external service, physical microphone or acoustic latency was measured.

Google Chrome 159.0.8154.113, Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1, 512 MiB fixed heap. ABBA, BAAB, ABBA with 12 separate browser and JVM launches. Each launch has two 100 ms warmup replies followed by two 5 s replies. The table gives mean and range over six process means per side. Ratios summarize three paired blocks. Every time except `gapMs` starts at the stop click. `plannedMs` adds the remaining AudioContext delay to the native scheduling time. `gapMs` sums positive scheduling gaps between adjacent buffers. Delivery timing, CPU and allocation for the server and peers have a [separate comparison](#choosing-a-voice-example).

| Metric | A ms | B ms | A/B |
| --- | ---: | ---: | ---: |
| `sentMs` | 1.29 [0.90–1.60] | 1.03 [0.75–1.30] | — |
| `textMs` | 12.80 [10.00–14.50] | 11.55 [10.50–12.30] | — |
| `audioMs` | 5026.63 [5019.15–5031.75] | 41.05 [39.65–43.60] | — |
| `firstMs` | 5028.41 [5020.20–5033.55] | 41.22 [39.75–43.75] | 122.09 [117.43–125.34]× |
| `plannedMs` | 5028.41 [5020.20–5033.55] | 49.22 [47.75–51.75] | 102.22 [98.95–104.51]× |
| `wireMs` | 5035.15 [5024.10–5040.00] | 5019.43 [5017.50–5022.70] | — |
| `feedMs` | 5038.14 [5028.30–5047.60] | 5030.51 [5025.30–5035.75] | — |
| `endedMs` | 10029.40 [10021.15–10035.40] | 5047.01 [5045.60–5049.35] | 1.99 [1.99–1.99]× |
| `gapMs` | 0.00 [0.00–0.00] | 0.11 [0.00–0.67] | — |

On one Studio build from `7aedcfd`, the first native scheduling call moved from 5028.41 to 41.22 ms. Estimated first playback including the scheduled lead moved from 5028.41 to 49.22 ms. The last buffer ended after 10029.40 and 5047.01 ms. In the interactive example 1 of 12 measured turns had a positive gap in the scheduled timeline.

For the [delayed PCM control](../reports/performance-audit/studio-examples-2027-01-02/held.json) the same peer sends HTTP headers, holds the entire measured reply for five seconds and then writes all 240,000 bytes at once. Another 12 launches use the same schedule, warmups and validation. Both configurations must wait for the upstream audio.

| Metric | A ms | B ms | A/B |
| --- | ---: | ---: | ---: |
| `audioMs` | 5035.42 [5032.80–5037.65] | 5024.75 [5018.80–5027.80] | — |
| `firstMs` | 5037.25 [5034.60–5039.55] | 5025.27 [5019.50–5028.20] | 1.00 [1.00–1.00]× |
| `plannedMs` | 5037.25 [5034.60–5039.55] | 5033.27 [5027.50–5036.20] | 1.00 [1.00–1.00]× |
| `wireMs` | 5044.27 [5041.35–5048.80] | 5074.26 [5067.55–5081.50] | — |
| `endedMs` | 10037.98 [10033.45–10040.70] | 10030.78 [10025.30–10035.30] | 1.00 [1.00–1.00]× |
| `gapMs` | 0.00 [0.00–0.00] | 0.00 [0.00–0.00] | — |

When the peer produced PCM progressively, the paired mean for planned start reached 102.22×. Blocks ranged from 98.95 to 104.51×. One interactive reply contained a 1.33 ms gap in the requested schedule. Completion improved by 1.99× because playback overlapped delivery. The estimated start already includes the 8 ms lead. Keep the whole-response configuration if the peer withholds PCM. In that control both configurations took about five seconds to start and ten to finish. Dividing the delayed body into 250 WebSocket messages also pushed the final boundary back by 29.98 ms on average.

```sh
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
PYTHONPATH=scripts python3 -m unittest test_paired_studio_voice
python3 scripts/paired_studio_voice.py reports/local/voice-examples.json --profile examples --browser /path/to/chromium
python3 scripts/paired_studio_voice.py reports/local/voice-held.json --profile held --browser /path/to/chromium
python3 scripts/paired_studio_voice.py reports/performance-audit/studio-examples-2027-01-02/browser.json
python3 scripts/paired_studio_voice.py reports/performance-audit/studio-examples-2027-01-02/held.json
```

## HTTP delivery and speech packet duration

The [Studio fixture](#from-recording-stop-to-playback) uses `config/voice-streaming.yaml` on one browser/server build at `26760cb`. Only `pcmChunkMillis` varies within a comparison. A keeps 20 ms, B uses 10 ms and C uses 100 ms. Each five-second response contains the same 120000 PCM samples at 24 kHz. The synthetic peer writes [480 bytes every 10 ms](../reports/performance-audit/studio-cadence-2027-01-02/peer-10.json) or [1920 bytes every 40 ms](../reports/performance-audit/studio-cadence-2027-01-02/peer-40.json), starting one interval after headers. The checks require enough bytes for the first packet, the expected length, track and position of every received packet, both turn boundaries and exact playback samples. A service that withholds PCM until the end has a [separate control](#from-recording-stop-to-playback).

The archives pin both configurations, the browser driver, Java sources, JAR and environment. Each comparison uses 18 independent Google Chrome 159.0.8154.113 and Java 17 server pairs on Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1 with a fixed 512 MiB heap. Each pair plays two immediate 100 ms warmup replies followed by two measured replies. Blocks use ABCCBA, BCAACB and CABBAC. Each time cell reports the mean and range of six process averages in ms. Start and completion are relative to stopping the microphone. The ratio compares planned start in A with the indicated setting in each block. Gaps count replies with at least one positive scheduling gap. No device latency, browser allocations or remote model behavior was measured.

| HTTP ms | PCM ms | Packets | Planned start | A/setting | Last ended | Gaps |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 10 | 20 | 250 | 44.12 [41.45–46.10] | — | 5042.39 [5040.95–5044.65] | 2/12 |
| 10 | 10 | 500 | 33.62 [30.75–35.45] | 1.31 [1.29–1.34]× | 5031.86 [5030.10–5033.25] | 2/12 |
| 10 | 100 | 50 | 125.24 [122.80–127.60] | 0.35 [0.34–0.36]× | 5123.58 [5121.25–5126.65] | 2/12 |
| 40 | 20 | 250 | 69.39 [67.80–70.75] | — | 5068.21 [5065.00–5069.65] | 1/12 |
| 40 | 10 | 500 | 69.78 [65.30–72.20] | 0.99 [0.97–1.02]× | 5067.68 [5062.35–5072.05] | 0/12 |
| 40 | 100 | 50 | 150.23 [147.60–152.55] | 0.46 [0.46–0.46]× | 5148.95 [5145.90–5151.60] | 3/12 |

With 10 ms HTTP writes, halving the PCM packet duration advanced planned playback by 10.51 ms. For 40 ms writes, the same change doubled the message count with no consistent timing benefit. A 100 ms packet must wait for three 40 ms writes, so its first possible delivery is at 120 ms. The small sample does not establish a gap rate for any setting. The interactive example retains 20 ms. Check actual HTTP delivery before choosing a shorter packet.

```sh
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
PYTHONPATH=scripts python3 -m unittest test_paired_studio_voice
for p in peer-10 peer-40; do
  python3 scripts/paired_studio_voice.py "reports/local/$p.json" --profile "$p" --browser /path/to/chromium
  python3 scripts/paired_studio_voice.py "reports/performance-audit/studio-cadence-2027-01-02/$p.json"
done
```

## Buffering microphone packets

Recognition buffers PCM until a boundary. With no prior task outstanding, it can finish the bounded append on the session worker. Any earlier request, waiting packet or pending timeout prevents this shortcut. `MicrophoneQueueTest` sends 500 distinct packets through a 512-slot session with a one-slot provider queue. The loopback endpoint checks every byte of the 10 s WAV. It also holds a previous upload while another packet waits, verifies rejection at capacity and checks cancellation, reset and the byte limit. `QueueDeadlineTest` covers expiry behind active work.

`MicrophoneIngressProbe` opens a fresh one-stage session, submits 1–500 immutable 640-byte packets at 16 kHz, sends a text marker, drains and checks the output and accounting. No HTTP is issued. `timed` uses 1024 waiting slots and a 30 s budget, `queued` disables the budget and `sync` also disables the provider queue. Allocation includes the caller. The Java 17 GC profiler can miss allocations by short-lived workers. The socket measurements below count all JVM threads.

Baseline `b9860b4` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/mic-ingress-2027-01-02/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `timed-1` | 90894.14 [90150.03–91875.77] | 89720.40 [88843.11–90493.15] | 1.01× [1.01–1.02] | 10515.90 → 10409.08 |
| `timed-25` | 96042.30 [94581.68–98024.43] | 93065.64 [91443.16–96171.80] | 1.03× [1.03–1.04] | 17012.42 → 13326.72 |
| `timed-256` | 179779.49 [172118.56–190520.79] | 112920.24 [111799.76–113548.95] | 1.59× [1.57–1.61] | 90477.22 → 49633.09 |
| `timed-500` | 278963.15 [274838.79–284100.07] | 132216.17 [131015.10–133900.30] | 2.11× [2.09–2.14] | 163848.98 → 83366.86 |
| `queued-500` | 249331.03 [243549.84–254858.52] | 131749.03 [130703.21–132302.68] | 1.89× [1.86–1.92] | 147041.88 → 83070.79 |
| `sync-25` | 40806.82 [40635.23–41155.80] | 41005.08 [40582.75–41251.44] | 1.00× [0.99–1.00] | 5299.76 → 5360.13 |
| `sync-500` | 69715.59 [69046.04–70173.26] | 70650.25 [69640.84–72041.66] | 0.99× [0.97–1.00] | 56604.88 → 56636.81 |

At 25 and 500 packets the timed batch ratios were 1.03× [1.03–1.04] and 2.11× [2.09–2.14]. Allocation for 500 packets was 160 → 81 KiB/op. Without queue deadlines it measured 1.89× [1.86–1.92]. The synchronous 500-packet control measured 0.99× [0.97–1.00].

A separate overload check uses the same JARs, 64 waiting slots, 500 packets and 48 warmups before counting 160 sessions per build on Java 17.0.21.1 / 21.0.13.1 / 25.0.5.1. Successful baseline counts were 38 / 24 / 11 in that order. All three candidate runs completed 160. Failed sessions count as rejections and do not enter any latency table. The result depends on the relative speeds of the two workers.

The [socket comparison](../reports/performance-audit/mic-socket-2027-01-02/paired.json) uses the same two server JARs with `config/voice-streaming.yaml`. Only the port, credentials, models and endpoints are replaced for local testing. Each TCP turn sends all microphone packets without pacing, then a boundary. The peers check the complete WAV, the prompt and both chat deltas. The client verifies all 50 reply packets and both boundaries. First ends when the first PCM reply passes validation. Full ends after the final turn boundary. The same paired order runs 12 fresh Java 17 processes per row with 48 warmups and 128 samples each. Values show means and ranges over processes, paired ratios over blocks and separate means for per-process P99, CPU and allocation, including all peers.

| Microphone packets | First A ms | First B ms | Full A ms | Full B ms | Full A/B | Full P99 ms | CPU ms | KiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 25 | 2.29 [2.24–2.32] | 2.27 [2.15–2.38] | 2.63 [2.57–2.66] | 2.61 [2.51–2.70] | 1.00× [1.00–1.01] | 4.07 → 3.91 | 12.82 → 12.07 | 1130.15 → 1124.81 |
| 100 | 3.62 [3.39–3.74] | 3.76 [3.40–4.28] | 3.93 [3.69–4.06] | 4.07 [3.70–4.62] | 0.97× [0.92–1.00] | 5.24 → 6.04 | 20.28 → 19.43 | 1873.79 → 1850.19 |
| 500 | 13.08 [12.44–13.35] | 13.99 [13.73–14.13] | 13.36 [12.74–13.66] | 14.26 [14.01–14.41] | 0.94× [0.93–0.95] | 15.59 → 16.37 | 40.92 → 34.39 | 5842.52 → 5715.65 |

In the [write control](../reports/performance-audit/mic-writes-2027-01-02/paired.json) the same fixture increases only the ASR waiting capacity to 512 on both builds. This keeps the 500-packet burst within the bound even if the ASR worker has not started. The first schedule issues six socket writes per microphone frame for header, mask and payload. The second uses a 2048-byte buffer and flushes one complete frame at a time. Write counts refer to Java calls, not TCP packets. Both check every WAV upload and reply as above. Send measures elapsed time through the final input flush. ASR check ends when the peer has verified the uploaded WAV. Both start at the beginning of the client send loop. The two clocks overlap. The columns show the same process and block statistics as above.

| Write pattern | Send A ms | Send B ms | ASR check A ms | ASR check B ms | Full ms | Full A/B | Full P99 ms | CPU ms | KiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Six per packet | 11.68 [11.43–11.83] | 12.42 [12.24–12.62] | 12.21 [11.95–12.34] | 12.96 [12.76–13.19] | 13.68 → 14.46 | 0.95× [0.92–0.96] | 15.98 → 16.20 | 41.20 → 34.21 | 5849.46 → 5715.34 |
| One per frame | 2.17 [2.07–2.23] | 2.18 [1.86–2.37] | 2.85 [2.73–2.96] | 2.78 [2.48–2.97] | 4.45 → 4.37 | 1.02× [0.97–1.09] | 5.92 → 5.97 | 22.91 → 20.92 | 5746.88 → 5662.05 |

Keep the change for admission under a burst and lower CPU cost. Full turns with 25 packets were effectively unchanged. With the usual unbuffered peer the mean rose by 0.14 ms at 100 packets and 0.90 ms at 500 packets, and both P99 values rose. At 500 packets the mean CPU cost fell by 16%. In the 512-slot control, 0.74 ms of the 0.79 ms elapsed increase with six writes per packet appeared before the client finished sending. With one write per frame the elapsed ratio straddled parity. Socket activity on both sides overlaps the send loop. These timings locate the increase but cannot assign it to a particular scheduler or kernel operation. The leading CPU samples in the socket recordings came from generating fixture data at startup. Check packet pacing and client buffering on the target system. The example still uses 64 ASR waiting slots.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `timed-500` | A | `AbstractQueuedSynchronizer.acquire` (38) | `Object[]` | 56 | 50.73 |
| `timed-500` | B | `AbstractQueuedSynchronizer.acquire` (17) | `Object[]` | 107 | 83.48 |

A separate socket recording includes setup, 48 warmups and 128 measured turns of 500 microphone packets, including all peers.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `example-mic-500` | A | `Random.nextBytes` (50) | `byte[]` | 13 | 40.20 |
| `example-mic-500` | B | `Random.nextBytes` (47) | `byte[]` | 13 | 34.93 |

Run the following after the build commands below. Change the Java runtime for each overload check.

```sh
python3 scripts/paired_transport.py reports/local/mic-socket.json --base reports/local/mic-ingress-base --collect mic-socket
python3 scripts/paired_transport.py reports/performance-audit/mic-socket-2027-01-02/paired.json
python3 scripts/paired_transport.py reports/local/mic-writes.json --base reports/local/mic-ingress-base --collect mic-writes
python3 scripts/paired_transport.py reports/performance-audit/mic-writes-2027-01-02/paired.json
probe=ominicat-benchmarks/target/ominicat-benchmarks.jar
for root in reports/local/mic-ingress-base .; do
  jar="$root/ominicat-server/target/ominicat-server.jar"
  java -Xms512m -Xmx512m -Dominicat.serverSha256="$(shasum -a 256 "$jar" | cut -d' ' -f1)" \
    -Dominicat.probeSha256="$(shasum -a 256 "$probe" | cut -d' ' -f1)" \
    -cp "$jar:$probe" io.ominicat.benchmarks.MicrophoneIngressProbe
done
```

```sh
git worktree add --detach reports/local/mic-ingress-base b9860b4c3a46432f4a04c36a402f786c78ab585f
(cd reports/local/mic-ingress-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/mic-ingress.json --base reports/local/mic-ingress-base --collect mic-ingress
python3 scripts/paired_workload.py reports/performance-audit/mic-ingress-2027-01-02/paired.json
```

## Cancelling a batch of asynchronous operations

Each interrupt previously acquired the session lock once per action and once more to detect the empty queue. For a nonempty backlog the worker now takes ownership and returns it in two critical sections. At 512 pending actions that changes 513 acquisitions to two within the release loop. Invalidation still visits every live handle. Callback code runs outside the session lock. Cancellation storage is created only on the first deferred action. `CancellationBatchTest` blocks the first release across twelve interrupts, checks worker identity, order and cleared interrupt flags, then verifies recovery on the same session. A second test skips a completed handle, includes duplicate and distinct failures and checks the cleanup order and suppressed exceptions.

`ResetCycleProbe` measures an entire cycle on a persistent session. It registers the indicated number of callbacks, triggers one interrupt, waits for reset, checks the exact release count and rejects stale output. No HTTP or external I/O. Time includes registration, handoff and the processor reset. A sixth iteration that also tears down the session is archived separately.

Baseline `582ab62` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/release-batch-2027-01-02/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `0` | 6212.29 [6027.44–6385.83] | 6123.97 [5918.43–6308.17] | 1.01× [0.99–1.04] | 32.08 → 32.08 |
| `1` | 12593.72 [12245.72–12870.21] | 12338.34 [12037.12–12591.29] | 1.02× [1.01–1.03] | 128.16 → 128.16 |
| `4` | 11882.75 [11708.38–11995.24] | 12014.89 [11689.68–12349.80] | 0.99× [0.98–0.99] | 320.15 → 320.15 |
| `64` | 21880.08 [21736.43–21997.05] | 23010.77 [22212.43–26301.57] | 0.95× [0.90–0.98] | 4160.57 → 4160.66 |
| `512` | 100566.20 [99340.91–103094.02] | 100112.78 [98664.58–102605.52] | 1.00× [1.00–1.01] | 33456.04 → 34006.64 |
| `1024` | 220109.62 [213155.06–225740.66] | 201341.15 [193863.91–209621.42] | 1.09× [1.05–1.13] | 73180.90 → 71182.86 |

With 0 and 1 live handles the complete cycle measured 1.01× [0.99–1.04] and 1.02× [1.01–1.03]. At 64, 512 and 1024 the ratios were 0.95× [0.90–0.98], 1.00× [1.00–1.01] and 1.09× [1.05–1.13]. Allocation at 1024 measured 73181 → 71183 B/op. The difference in lock acquisitions applies only to the release loop. Mean time increased most with 64 live handles, by 5.2%.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `1024` | A | `AbstractQueuedSynchronizer.acquire` (29) | `PipelineSession$Handle` | 7 | 8.07 |
| `1024` | B | `Unsafe.getAndBitwiseAndInt` (25) | `PipelineSession$Handle` | 7 | 8.26 |

For a second measurement, use the same two server JARs and heap with `validation/ResetPhases.java`, compiled once on Java 17. Each of the three JDKs runs twelve fresh JVMs (ABBA, BAAB, ABBA). Each JVM runs 64, 512 then 1024 operations per cycle, 512 warmup and 1536 measured cycles per size. This probe checks release order and wakes the caller only on the last registration. Its cycle differs from the JMH fixture above. All columns show means of per-fork medians in µs except for the indicated P99 and the three block ratios. Registration includes handoff to the caller. The span of the callbacks is inside the interval from calling interrupt to entering the reset hook. The cycle ends when the caller observes the reset. [Fork results, allocations and fingerprints](../reports/performance-audit/release-batch-2027-01-02/phases.json) include the JVM versions and probe hashes.

| JDK | Actions | Registration | Callback span | To hook | To hook P99 | Cycle | To hook A/B |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 17 | 64 | 16.30 → 18.50 | 0.81 → 0.21 | 4.76 → 4.60 | 12.99 → 12.00 | 26.02 → 28.92 | 1.05× [0.92, 1.19] |
| 17 | 512 | 56.07 → 54.65 | 5.40 → 1.76 | 12.13 → 8.71 | 16.87 → 13.84 | 70.85 → 66.17 | 1.39× [1.36, 1.42] |
| 17 | 1024 | 133.13 → 122.21 | 10.54 → 2.94 | 19.27 → 11.55 | 24.04 → 17.08 | 154.60 → 137.09 | 1.67× [1.60, 1.73] |
| 21 | 64 | 19.65 → 21.24 | 0.73 → 0.21 | 7.29 → 6.66 | 19.97 → 19.00 | 34.73 → 35.48 | 1.10× [1.02, 1.13] |
| 21 | 512 | 59.74 → 66.49 | 5.31 → 1.39 | 11.02 → 7.13 | 20.36 → 16.00 | 73.93 → 77.30 | 1.55× [1.50, 1.59] |
| 21 | 1024 | 121.35 → 114.88 | 10.59 → 2.98 | 19.42 → 11.32 | 25.49 → 17.03 | 143.67 → 129.20 | 1.72× [1.68, 1.73] |
| 25 | 64 | 20.70 → 19.12 | 1.51 → 0.21 | 7.47 → 6.60 | 19.87 → 17.81 | 34.74 → 31.05 | 1.13× [1.12, 1.15] |
| 25 | 512 | 59.73 → 78.01 | 5.70 → 1.44 | 11.25 → 7.26 | 20.59 → 16.67 | 74.38 → 89.40 | 1.55× [1.54, 1.56] |
| 25 | 1024 | 133.17 → 134.78 | 11.18 → 3.01 | 19.93 → 12.20 | 26.99 → 16.79 | 156.40 → 150.22 | 1.63× [1.62, 1.65] |

At 512 and 1024 actions every block took less time to reach the hook. Registration dominated the cycle. For 512 actions on Java 25 its median grew from 59.73 to 78.01 µs, and total cycle time also rose. The measured reset benefit does not establish a general throughput improvement. Use the JMH build commands below before running this loop on each JDK.

```sh
A=reports/local/release-batch-base/ominicat-server/target/ominicat-server.jar
B=ominicat-server/target/ominicat-server.jar
mkdir -p reports/local/reset-phases
javac --release 17 -cp "$B" -d reports/local/reset-phases validation/ResetPhases.java
for jar in "$A" "$B" "$B" "$A" "$B" "$A" "$A" "$B" "$A" "$B" "$B" "$A"; do
  java -Xms512m -Xmx512m -cp "$jar:reports/local/reset-phases" ResetPhases
done
```

```sh
git worktree add --detach reports/local/release-batch-base 582ab6222b79da4b253ee1da8ca18b382cd75253
(cd reports/local/release-batch-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/release-batch.json --base reports/local/release-batch-base --collect release-batch
python3 scripts/paired_workload.py reports/performance-audit/release-batch-2027-01-02/paired.json
```

## Storing session continuations

The old queue wrapped every continuation in a separate object. `SessionQueue` now owns the frame bound and a ring that grows only on demand up to that bound. A uniform queue stores a single stage index. Per-slot indices are allocated only when two stages coexist. Indices are full integers. While allocated they use up to four extra bytes per slot plus one array header, retained until session release. Removed references are cleared immediately. A generation change discards both occupied spans. Tests exercise wraparound during growth, mixing repeated frames with different indices, refusal at capacity and reference release.

One `SessionQueueProbe` operation sends and checks the indicated number of prebuilt frames through a persistent session. `input` submits ordinary frames. `worker` emits a whole burst before returning from the async stage. `callback` passes the live emitter to the benchmark thread. `mixed` alternates external inputs with callback emissions there. The fixture checks each frame by identity, order and receiving stage, plus exact acceptance and completion on shutdown. The first growth cost is outside the steady state. A sixth iteration including teardown is archived separately.

Baseline `302f834` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/queue-cursor-2027-01-02/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `input-1` | 6209.83 [6052.15–6550.70] | 6077.69 [6038.65–6145.83] | 1.02× [1.01–1.04] | 32.08 → 32.08 |
| `input-512` | 38655.17 [36906.24–39993.45] | 38445.24 [36632.68–41352.80] | 1.01× [0.98–1.02] | 613.60 → 619.44 |
| `worker-1` | 6281.49 [6163.24–6522.42] | 6357.34 [6224.62–6596.92] | 0.99× [0.98–0.99] | 124.08 → 88.08 |
| `worker-16` | 6577.42 [6453.74–6827.11] | 6439.89 [6347.75–6521.78] | 1.02× [1.00–1.05] | 480.08 → 100.08 |
| `worker-512` | 33130.53 [32987.85–33327.66] | 31330.64 [31166.35–31431.73] | 1.06× [1.05–1.06] | 12388.40 → 104.38 |
| `worker-1024` | 57699.79 [57181.90–58361.51] | 56239.85 [56001.70–56713.50] | 1.03× [1.02–1.03] | 24680.69 → 104.66 |
| `callback-1` | 12714.87 [12452.43–13040.61] | 12810.15 [12703.02–12890.66] | 0.99× [0.98–1.00] | 140.16 → 112.16 |
| `callback-512` | 46281.41 [45494.85–46853.95] | 46007.19 [45145.71–46829.13] | 1.01× [0.99–1.02] | 13255.19 → 1212.20 |
| `mixed-512` | 44514.28 [43443.59–45194.21] | 44560.92 [43313.03–45486.20] | 1.00× [0.99–1.02] | 13113.62 → 7116.70 |

At 512 frames the worker burst spent 12388.4 → 104.4 B/op (118.7×) with a time ratio of 1.06× [1.05–1.06]. The external callback spent 13255.2 → 1212.2 B/op (10.9×) and the mixed workload 13113.6 → 7116.7 B/op (1.8×). These allocation ratios describe complete bursts, including producer synchronization. The change removes a per-frame allocation. The live callback and session limits still apply.

The [first attempt](../reports/performance-audit/queue-cursor-2027-01-02/initial-paired.json) derived the insertion slot from the head and size. In the mixed case it took 49.99 µs against 43.34 µs, with all three blocks slower. Apply the [trial patch](../reports/performance-audit/queue-cursor-2027-01-02/initial.patch) to the candidate checkout before building to reproduce it. This earlier version also moved P99 for 384 writers on Java 21 from 5.86 to 6.45 ms. Its separate admission measurements are archived for [Java 17](../reports/performance-audit/queue-cursor-2027-01-02/initial-java17.json), [Java 21](../reports/performance-audit/queue-cursor-2027-01-02/initial-java21.json) and [Java 25](../reports/performance-audit/queue-cursor-2027-01-02/initial-java25.json).

The selected ring tracks the insertion slot independently and initializes the stage array only at the transition to mixed stages. The mixed burst then measured 44.51 → 44.56 µs, with block ratios from 0.99× to 1.02×. With 1024 worker emissions, allocation dropped from 24681 to 105 B per burst, about 236×. This did not produce the same change in elapsed time. Single worker emission and single external callback were 1.2% and 0.7% slower. Normal submissions still pay for coordination even when they never store a stage array.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `worker-512` | A | `SessionQueue.remove` (32) | `SessionQueue$Resume` | 7 | 8.48 |
| `worker-512` | B | `PipelineSession$Handle.tryEmit` (27) | `ConcurrentHashMap$Node[]` | 1 | 1.50 |

### Timed admission after changing the FIFO

Separate admission controls on [Java 17](../reports/performance-audit/queue-cursor-2027-01-02/java17.json), [Java 21](../reports/performance-audit/queue-cursor-2027-01-02/java21.json), [Java 25](../reports/performance-audit/queue-cursor-2027-01-02/java25.json) use the same two source revisions. For each JVM, six scenarios use three blocks of ABBA, 72 fresh processes, with a fixed 512 MiB heap. The middle block reverses the scenario order. Each writer does 20000/60000 warmup/measured submissions for one slot and one writer, 100000/500000 for 64 slots and one writer, 16000/32000 for 64 slots and 16 writers, and 1024/2048, 64/128 or 32/64 for one slot at 16, 128 or 384 writers. The real workers verify producer order and successful drain. Ratios are means and ranges of three elapsed-time ratios. Percentiles are averaged across forks. On each runtime use its own `java` on PATH and change `--java` accordingly when collecting the last command after both builds below.

#### Java 17

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 / 1 | 1.01× [0.99–1.03] | 4.92 → 4.89 | 6.61 → 6.88 | 217.59 → 218.07 | 6.70 → 6.71 | 17.01 → 18.40 |
| 1 / 64 | 0.98× [0.97–0.99] | 0.29 → 0.29 | 0.67 → 0.69 | 151.49 → 153.70 | 12.70 → 13.30 | 29.83 → 31.68 |
| 16 / 64 | 1.00× [0.98–1.04] | 1.26 → 1.26 | 1.69 → 1.67 | 157.02 → 160.21 | 66.36 → 65.36 | 201.42 → 198.13 |
| 16 / 1 | 0.97× [0.96–1.00] | 4.85 → 4.98 | 7.04 → 7.31 | 221.11 → 220.65 | 71.47 → 73.09 | 179.28 → 187.22 |
| 128 / 1 | 1.01× [0.99–1.02] | 6.22 → 6.18 | 10.95 → 10.87 | 219.40 → 219.40 | 731.72 → 744.35 | 1753.27 → 1504.72 |
| 384 / 1 | 1.01× [0.99–1.04] | 12.80 → 12.62 | 18.77 → 18.49 | 199.46 → 198.05 | 4791.57 → 4766.21 | 7898.56 → 5963.74 |

#### Java 21

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 / 1 | 0.98× [0.95–1.03] | 5.52 → 5.63 | 19.57 → 20.17 | 365.76 → 367.85 | 8.44 → 8.52 | 25.76 → 26.16 |
| 1 / 64 | 1.01× [0.99–1.04] | 0.31 → 0.30 | 1.03 → 1.03 | 155.15 → 148.67 | 13.35 → 13.68 | 42.18 → 39.01 |
| 16 / 64 | 1.23× [0.99–1.69] | 2.17 → 1.88 | 8.88 → 7.67 | 222.96 → 214.22 | 140.67 → 118.05 | 785.47 → 713.26 |
| 16 / 1 | 1.02× [1.00–1.05] | 5.75 → 5.63 | 22.34 → 21.67 | 501.69 → 484.83 | 91.41 → 90.59 | 304.26 → 290.44 |
| 128 / 1 | 0.99× [0.94–1.03] | 6.03 → 6.12 | 29.38 → 29.52 | 403.67 → 415.50 | 695.81 → 695.82 | 2246.63 → 2281.12 |
| 384 / 1 | 1.00× [0.98–1.01] | 5.49 → 5.52 | 22.29 → 22.53 | 456.28 → 457.95 | 1965.03 → 1916.01 | 5986.99 → 5954.35 |

#### Java 25

| Writers / capacity | Mean speedup [range] | Elapsed µs/frame | CPU µs/frame | B/frame | P50 µs | P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 / 1 | 1.00× [0.99–1.02] | 6.05 → 6.04 | 22.08 → 22.33 | 345.88 → 345.09 | 8.12 → 8.02 | 28.80 → 28.82 |
| 1 / 64 | 1.03× [1.01–1.05] | 0.32 → 0.31 | 0.93 → 0.90 | 141.48 → 141.00 | 13.58 → 13.74 | 44.85 → 39.97 |
| 16 / 64 | 1.01× [1.00–1.02] | 2.08 → 2.07 | 8.68 → 8.59 | 219.24 → 216.03 | 130.55 → 129.29 | 899.39 → 899.52 |
| 16 / 1 | 1.02× [1.00–1.03] | 7.65 → 7.52 | 32.68 → 32.11 | 489.32 → 483.84 | 122.36 → 120.24 | 403.85 → 395.87 |
| 128 / 1 | 1.03× [1.02–1.04] | 8.07 → 7.84 | 34.86 → 33.90 | 401.89 → 395.64 | 1009.08 → 984.40 | 2986.21 → 2882.93 |
| 384 / 1 | 1.02× [1.01–1.04] | 7.83 → 7.66 | 33.43 → 32.26 | 408.79 → 405.91 | 2951.85 → 2885.62 | 8783.24 → 8572.56 |

At 384 writers and capacity one the mean time ratios were 1.01×, 1.00× and 1.02× on Java 17, 21 and 25. Java 21 P99 measured 5.99 → 5.95 ms. The large change in Java 17 P99 comes from a variable control. At 16 writers and capacity 64 on Java 21 the 1.23× average spans 0.99× to 1.69×. Neither result supports a general admission speedup. The slowest mean ratio was 0.97× with 16 writers and one slot on Java 17. The single writer at that capacity saw P99 rise from 17.01 to 18.40 µs.

```sh
for java in 17 21 25; do
  python3 scripts/session_admission.py reports/performance-audit/queue-cursor-2027-01-02/java"$java".json --java "$java"
done
python3 scripts/session_admission.py reports/local/queue-cursor-admit.json --collect reports/local/queue-cursor-base --java 17
```

```sh
git worktree add --detach reports/local/queue-cursor-base 302f834cbfacd88b519a6beccf2db91eeab5400a
(cd reports/local/queue-cursor-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/queue-cursor.json --base reports/local/queue-cursor-base --collect queue-cursor
python3 scripts/paired_workload.py reports/performance-audit/queue-cursor-2027-01-02/paired.json
```

## Reading short transcripts

The [earlier first-reply comparison](#when-the-transcript-reply-arrives) motivated a separate measurement of short transcript input. A is `4ab60b0`. B recognizes unescaped objects in the public codec and Studio layouts and the earlier six-field form before allocating a JSON tree. The check is limited to 512 UTF-16 units on the existing string path. It consumes the complete object and the normal `Frame.Transcript` constructor still validates the result. Other field orders, escapes, envelopes, extra fields, wide numbers and trailing content go through the public codec. The tests check every truncated prefix of three inputs, 15000 deterministic mutations, typed equality, buffer ownership and rejection of malformed documents.

Both runs use Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1 and a fixed 512 MiB heap. Each row uses 12 fresh JVMs in ABBA, BAAB, ABBA order. A and B show means and ranges of six process means per side. Ratios summarize three paired blocks. Arrows show mean A → B.

The [decoder matrix](../reports/performance-audit/transcript-read-2027-01-02/paired.json) uses JMH 1.37, one caller, a direct buffer at offset 7 and the same probe JAR on both sides. Each process warms up for 3 × 500 ms and measures 5 × 500 ms with the GC profiler. The sixth observation including teardown is archived separately. Setup and teardown verify the returned value and unchanged index.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `transcript` | 737.79 [718.05–763.85] | 231.76 [226.70–234.50] | 3.18× [3.15–3.23] | 3504.01 → 1496.00 |
| `transcript-short` | 710.23 [693.67–725.59] | 155.78 [153.91–158.08] | 4.56× [4.49–4.65] | 2800.01 → 760.00 |
| `transcript-studio` | 743.15 [719.34–763.33] | 238.63 [228.84–247.01] | 3.12× [3.02–3.27] | 3376.01 → 1480.00 |
| `transcript-legacy` | 514.82 [505.52–523.43] | 111.98 [109.22–114.90] | 4.60× [4.49–4.65] | 2256.01 → 528.00 |
| `transcript-caption` | 862.62 [814.41–886.91] | 246.42 [241.57–250.13] | 3.50× [3.44–3.54] | 3592.01 → 1584.00 |
| `transcript-escape` | 719.97 [703.61–736.86] | 732.56 [700.03–746.26] | 0.98× [0.96–0.99] | 2728.01 → 2728.01 |
| `transcript-extra` | 738.21 [713.76–758.73] | 763.58 [750.72–778.02] | 0.97× [0.95–0.99] | 2776.01 → 2776.01 |
| `transcript-large` | 45394.62 [44984.93–45740.00] | 45269.17 [44550.12–45878.92] | 1.00× [1.00–1.01] | 133618.91 → 133618.92 |
| `transcript-envelope` | 1280.89 [1243.76–1312.35] | 1302.96 [1293.95–1311.52] | 0.98× [0.97–1.00] | 4600.02 → 4600.02 |
| `text` | 65.96 [63.74–69.66] | 64.57 [63.78–65.20] | 1.02× [1.00–1.04] | 104.00 → 104.00 |
| `audio-640` | 761.39 [738.80–785.94] | 762.05 [741.72–779.28] | 1.00× [0.98–1.01] | 4496.01 → 4496.01 |
| `turn-end` | 15.72 [15.55–15.81] | 15.73 [15.63–15.82] | 1.00× [1.00–1.00] | 16.00 → 16.00 |

The [WebSocket comparison](../reports/performance-audit/turn-decoding-2027-01-02/paired.json) uses these same two server JARs and the client orders and CPU counters defined [above](#when-the-transcript-reply-arrives). `together` and `wait` use 4096 warmups and 8192 measured exchanges. The `-long` schedules use 16384 and 32768. Across 983040 measured exchanges the client checks the first transcript, complete evaluation and turn boundary. P99 is the average of six process quantiles per side. Compilation is the accumulated time in the measured window per JVM, separate from CPU.

| Schedule | First A µs | First B µs | First A/B | First P99 µs | Full µs | Full A/B | Full P99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `together` | 58.27 [56.99–59.76] | 55.92 [54.95–59.02] | 1.04 [1.02–1.07] | 100.57 → 94.40 | 68.63 → 67.88 | 1.01 [1.00–1.03] | 123.10 → 117.79 |
| `wait` | 42.60 [42.01–43.13] | 42.12 [41.37–42.84] | 1.01 [1.01–1.02] | 80.93 → 81.58 | 93.61 → 93.37 | 1.00 [1.00–1.01] | 154.29 → 156.41 |
| `together-long` | 51.50 [51.02–51.81] | 50.87 [50.15–52.91] | 1.01 [0.99–1.02] | 78.47 → 80.06 | 60.77 → 61.61 | 0.99 [0.97–1.00] | 95.09 → 97.60 |
| `wait-long` | 39.88 [39.62–40.12] | 39.59 [39.44–39.93] | 1.01 [1.00–1.01] | 70.27 → 76.23 | 88.09 → 87.82 | 1.00 [1.00–1.01] | 140.88 → 142.03 |

| Schedule | Client µs | Network µs | Session µs | Process µs | Compilation ms/JVM | KiB/exchange |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `together` | 33.18 → 33.85 | 34.05 → 32.80 | 16.51 → 16.94 | 223.41 → 212.11 | 1248.50 → 1163.83 | 18.07 → 16.05 |
| `wait` | 32.31 → 32.80 | 33.49 → 31.92 | 17.57 → 18.17 | 191.11 → 170.51 | 943.50 → 795.50 | 18.01 → 15.97 |
| `together-long` | 31.89 → 32.94 | 28.14 → 28.23 | 13.44 → 14.41 | 75.29 → 77.53 | 46.50 → 53.33 | 18.05 → 16.06 |
| `wait-long` | 32.07 → 32.45 | 29.81 → 28.62 | 16.21 → 16.70 | 80.25 → 80.18 | 58.83 → 64.00 | 18.07 → 16.06 |

The [first implementation](../reports/performance-audit/transcript-read-2027-01-02/initial.json) built strings before discovering an extra final field. That case rose from 739.07 to 907.91 ns and allocated another 320 bytes per frame. The [first socket run](../reports/performance-audit/turn-decoding-2027-01-02/initial.json) showed 60.68 → 59.95 µs for the complete `together-long` exchange. Apply the [trial patch](../reports/performance-audit/transcript-read-2027-01-02/initial.patch) to this candidate before building to reproduce both runs. B now checks the final field name early. It also converts decimals with up to nine fractional digits by one division of exactly representable integers. The test compares 9000 values with the public decoder and checks the double bits through 18 decimal places. Embedded extra fields can still require a second parse.

Across the five recognized layouts decoding was 3.12–4.60× faster. The standard case saved 2008 bytes per frame. The extra field still cost 3.4% more time, with identical allocation. Escapes and envelopes each cost about 2% more. Over the socket the saving was about 2 KiB per exchange. Shorter runs show more compilation and a larger apparent CPU saving. In `together-long` process CPU rose 75.29 → 77.53 µs and complete latency rose 60.77 → 61.61 µs. In `wait-long` first P99 rose 70.27 → 76.23 µs. The comparison supports a reduction in allocation and shows little change in complete turn time.

Separate JFR recordings cover startup, two 1 s warmups and three 1 s measurements of `transcript`, or the full `together-long` process including expected report generation. Rows show leading CPU leaf and count, highest weighted allocation class, collections and total pauses.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `transcript` | A | `ObjectNode.replace` (52) | `byte[]` | 72 | 59.93 |
| `transcript` | B | `PlainTranscript.string` (75) | `byte[]` | 98 | 72.75 |
| `together-long` | A | `WriterBasedJsonGenerator._writeString2` (13) | `byte[]` | 13 | 43.01 |
| `together-long` | B | `WriterBasedJsonGenerator._writeString2` (17) | `LinkedHashMap$Entry` | 12 | 39.36 |

```sh
git worktree add --detach reports/local/transcript-base 4ab60b04cb963cae25337b18f797e53da5dc0f64
(cd reports/local/transcript-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/short.json --collect transcript-read --base reports/local/transcript-base
python3 scripts/paired_transport.py reports/local/turns.json --collect turn-decoding --base reports/local/transcript-base
python3 scripts/paired_workload.py reports/performance-audit/transcript-read-2027-01-02/paired.json
python3 scripts/paired_transport.py reports/performance-audit/turn-decoding-2027-01-02/paired.json
```

## Checking a live callback for cancellation

An interrupt, failure or close advances the volatile generation before detaching the live handles. After reading an active outcome, `isCancelled()` can therefore return false if the generation still matches. A mismatch takes the lock to observe the settled outcome. Already completed operations remain complete. Each emission still checks under the session lock. The previous implementation could not answer a live query while an unrelated caller held that lock. `AsyncOwnershipTest` checks live, cancelled and normally completed operations with the lock held.

`SessionQueueProbe` uses one outstanding burst per session. Each burst enters a real async stage once, then submits the indicated number of continuations on the session worker or on the external benchmark caller. The `checked-` cases query cancellation before each emission. The two controls emit the same 512 frames without querying. Every case checks the frame identity, stage, order, completions and final session counters. A check authorizes no future side effect. An interrupt can always follow the check.

Baseline `ef42e4f` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/live-cancellation-2027-01-02/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `checked-worker-1` | 6310.61 [6230.92–6398.96] | 6255.42 [6187.01–6409.63] | 1.01× [1.00–1.03] | 100.08 → 84.08 |
| `checked-worker-16` | 6947.31 [6690.28–7042.00] | 6389.31 [6320.33–6443.92] | 1.09× [1.07–1.11] | 96.09 → 104.08 |
| `checked-worker-512` | 37427.10 [37238.05–37821.50] | 31712.16 [31475.09–32110.57] | 1.18× [1.17–1.19] | 104.44 → 104.38 |
| `checked-callback-1` | 12840.69 [12303.71–13848.04] | 12658.11 [11948.41–12887.62] | 1.01× [0.97–1.05] | 112.16 → 120.16 |
| `checked-callback-512` | 69236.72 [63716.45–85564.74] | 46212.39 [44343.65–47942.12] | 1.50× [1.40–1.66] | 3390.59 → 1028.52 |
| `worker-512` | 31723.34 [31278.95–32589.64] | 31505.61 [31305.62–31775.25] | 1.01× [1.00–1.01] | 104.38 → 104.38 |
| `callback-512` | 45595.44 [44227.83–47499.71] | 45763.27 [44479.33–47196.31] | 1.00× [0.99–1.00] | 1236.97 → 1134.61 |

On the session worker, one, 16 and 512 checked frames measured 1.01× [1.00–1.03], 1.09× [1.07–1.11] and 1.18× [1.17–1.19]. On the external thread, one and 512 measured 1.01× [0.97–1.05] and 1.50× [1.40–1.66]. The latter allocated 3391 → 1029 B/op. The 512-frame controls measured 1.01× [1.00–1.01] and 1.00× [0.99–1.00], respectively. These ratios apply to complete bursts with no actual cancellation inside the measured loop. The largest increase in mean time was 0.4% for callback-512.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `checked-worker-512` | A | `SessionQueue.add` (42) | `ConcurrentHashMap$Node[]` | 1 | 1.55 |
| `checked-worker-512` | B | `PipelineSession$Handle.tryEmit` (37) | `ConcurrentHashMap$Node[]` | 1 | 1.49 |

```sh
git worktree add --detach reports/local/live-cancellation-base ef42e4fb3e523e193d1cdbd2ee9efb6ced749bb5
(cd reports/local/live-cancellation-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/live-cancellation.json --base reports/local/live-cancellation-base --collect live-cancellation
python3 scripts/paired_workload.py reports/performance-audit/live-cancellation-2027-01-02/paired.json
```

## Keeping a parked session alive

A provider can keep a valid `AsyncEmitter` while the caller drops its last direct session reference. In the control at `073be91`, retaining only the callback failed to keep a parked worker alive with `-Djdk.trackAllThreads=false` on Java 21 and 25. An independent control with 64 open sessions lost all 64 replies on each of those two JVMs after forced GC. With default tracking, all replies arrived. Java 17 platform workers delivered all replies in both configurations.

B keeps a strong owner reference on the active handle. Normal completion, cancellation and failure detach the list links and action, set the cancellation result and clear the volatile owner. A reader that sees the cleared owner can read the result directly. Only a weak session reference remains for late rejection accounting. The new test starts a child JVM with tracking disabled, retains 64 callbacks and weak session references and puts half the sessions into drain. It checks delivery after GC, rejects late work and keeps every retired callback reachable while the sessions are collected. The new test failed on A and passed on B with both virtual-thread JDKs. The separate control delivered 64 of 64 replies in all six runtime and tracking combinations on B.

`HandleRetirementProbe` fills a session with callbacks, completes them in a fixed shuffle or reverse order, and checks normal completion and stale rejection. `SessionQueueProbe` repeats the [emission checks](#checking-a-live-callback-for-cancellation) against these same two runtime JARs. Timed runs use default tracking. The sixth iteration that closes the worker is separate.

Baseline `073be91` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/active-owner-2027-01-02/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `random-1` | 6497.53 [6428.98–6561.47] | 6468.01 [6373.74–6625.67] | 1.00× [1.00–1.01] | 80.08 → 80.08 |
| `random-64` | 16021.05 [15910.68–16145.14] | 16026.31 [15844.47–16351.44] | 1.00× [0.99–1.01] | 3104.29 → 3104.39 |
| `random-512` | 85464.47 [84026.80–87464.70] | 85432.02 [83818.67–88511.39] | 1.00× [0.99–1.01] | 24630.44 → 24649.01 |
| `reverse-512` | 85837.27 [84424.68–87449.65] | 85503.40 [83034.40–88123.85] | 1.00× [0.98–1.02] | 24653.16 → 24660.34 |

Streaming [measurements and fingerprints](../reports/performance-audit/owner-stream-2027-01-02/paired.json) use the same heap, fork order and durations.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `checked-worker-1` | 6315.30 [6262.08–6370.35] | 6257.95 [6174.70–6365.61] | 1.01× [1.01–1.01] | 100.08 → 92.08 |
| `checked-worker-16` | 6381.31 [6310.08–6453.58] | 6375.56 [6323.03–6466.77] | 1.00× [1.00–1.01] | 97.51 → 104.08 |
| `checked-worker-512` | 31810.99 [31623.49–32123.57] | 31202.40 [31091.09–31294.71] | 1.02× [1.02–1.03] | 104.38 → 104.37 |
| `checked-callback-1` | 12728.67 [12562.51–12863.57] | 12684.52 [12455.06–13008.23] | 1.00× [0.99–1.02] | 112.16 → 112.16 |
| `checked-callback-512` | 46886.22 [45443.03–47872.93] | 43021.98 [41505.08–44011.16] | 1.09× [1.08–1.09] | 1221.72 → 760.85 |
| `worker-512` | 31413.02 [31311.45–31503.05] | 31438.32 [31184.61–31923.11] | 1.00× [0.99–1.00] | 104.38 → 104.37 |
| `callback-512` | 45170.07 [43869.22–46317.49] | 44099.42 [42170.11–46353.42] | 1.03× [0.99–1.09] | 1106.38 → 984.06 |

For 512 callbacks the two completion orders changed by less than 0.5%. Allocation went up by about 19 and 7 bytes per batch respectively. External emission with a cancellation check took 46.89 → 43.02 µs for 512 frames. Unchecked worker emission was stable and the unchecked external control varied across blocks. The single checked worker saved 8 bytes but the 16-frame batch used about 7 more. Treat these small changes as whole-batch measurements. The reason for this change is callback lifetime.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `random-512` | A | `LockSupport.unpark` (39) | `PipelineSession$Handle` | 6 | 7.18 |
| `random-512` | B | `LockSupport.unpark` (51) | `PipelineSession$Handle` | 6 | 7.25 |
| `checked-callback-512` | A | `LockSupport.unpark` (26) | `AbstractQueuedSynchronizer$ExclusiveNode` | 2 | 3.44 |
| `checked-callback-512` | B | `AbstractQueuedSynchronizer.acquire` (52) | `AbstractQueuedSynchronizer$ExclusiveNode` | 2 | 3.50 |

After building the two distributions below, repeat the streaming probe. Run the lifetime test with Java 21 and 25. To see the original failure, copy just this test into the baseline worktree before running it there.

```sh
python3 scripts/paired_workload.py reports/local/owner-stream.json --base reports/local/active-owner-base --collect live-cancellation
python3 scripts/paired_workload.py reports/performance-audit/owner-stream-2027-01-02/paired.json
./mvnw -B -ntp -pl ominicat-core -Dtest=RetiredCallbackRetentionTest test
```

```sh
git worktree add --detach reports/local/active-owner-base 073be91b06f6bdcfeaa872cf23106b19a2ac38dd
(cd reports/local/active-owner-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/active-owner.json --base reports/local/active-owner-base --collect active-owner
python3 scripts/paired_workload.py reports/performance-audit/active-owner-2027-01-02/paired.json
```

## Reading PCM metadata

A voice burst can send hundreds of short PCM packets with distinct sample positions. `InlineMedia` recognizes the exact field sequence emitted by Studio and the public codec after the Base64 field. A bounded `PlainFields` cursor checks literals, unescaped strings and numbers for both PCM and [short transcripts](#reading-short-transcripts). The audio path must consume the entire suffix within 512 UTF-16 code units. Other layouts, wider integers and escaped strings use the regular decoder. The strict Base64 decoder and `Frame.Audio` still validate and snapshot the bytes. No decoder state crosses messages.

`WireDecodeProbe` reads a prebuilt WebSocket message from a direct buffer at a nonzero offset, checks the complete result against the source frame and checks buffer ownership. The 640-byte cases include an unknown position, a known position, a multilingual track, a quoted track and an extra field. Image, transcript and control cases check unrelated paths.

Baseline `47243d9` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/audio-fields-2027-01-02/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `audio-640` | 756.97 [732.89–784.69] | 364.19 [357.94–374.07] | 2.08× [2.06–2.09] | 4496.01 → 2654.67 |
| `audio-positioned` | 766.69 [746.18–776.92] | 370.87 [366.13–375.43] | 2.07× [2.03–2.09] | 4512.01 → 2656.00 |
| `audio-track` | 808.68 [799.25–819.13] | 432.73 [428.24–437.53] | 1.87× [1.85–1.90] | 4976.01 → 3120.01 |
| `audio-3840` | 1955.12 [1912.08–1973.41] | 1586.16 [1556.18–1607.85] | 1.23× [1.23–1.24] | 15160.03 → 13312.03 |
| `audio-48k` | 19533.55 [19216.65–19637.97] | 18982.87 [18760.67–19183.57] | 1.03× [1.02–1.03] | 162361.48 → 160538.76 |
| `audio-escaped` | 1139.92 [1116.67–1155.27] | 1163.33 [1129.78–1262.86] | 0.98× [0.95–1.00] | 4944.02 → 4944.02 |
| `audio-extra` | 802.20 [789.18–807.18] | 792.16 [784.96–802.89] | 1.01× [1.01–1.02] | 4632.01 → 4528.01 |
| `image-64k` | 25815.98 [25426.31–26010.76] | 25846.34 [25555.22–25995.49] | 1.00× [1.00–1.00] | 220458.55 → 220458.55 |
| `transcript` | 231.91 [228.43–234.51] | 234.17 [231.74–236.40] | 0.99× [0.99–1.00] | 1496.00 → 1496.00 |
| `transcript-escape` | 736.33 [716.23–755.27] | 736.74 [714.29–747.24] | 1.00× [0.99–1.01] | 2728.01 → 2728.01 |
| `transcript-extra` | 766.43 [748.71–789.64] | 780.13 [762.05–802.70] | 0.98× [0.97–1.00] | 2776.01 → 2776.01 |
| `transcript-envelope` | 1315.35 [1295.81–1359.58] | 1296.39 [1270.48–1323.73] | 1.01× [0.99–1.03] | 4600.02 → 4600.02 |
| `turn-end` | 15.79 [15.68–15.92] | 15.81 [15.77–15.84] | 1.00× [1.00–1.00] | 16.00 → 16.00 |

The [full exchange](../reports/performance-audit/audio-socket-2027-01-02/paired.json) uses the same JARs and [voice fixture](#buffering-microphone-packets). Each fresh Java 17 process warms up 48 times and measures 128 turns. For each row the same block order compares 12 processes. The local peer checks every PCM byte in the WAV upload, the prompt and the text sent to synthesis. First ends at the first verified reply packet. Full ends after both boundaries and all 50 reply packets. The first two pairs of columns show process means and ranges. Ratios compare full time by block. The last columns average each process's P99, CPU and allocation, including peers.

| Microphone packets | First A ms | First B ms | Full A ms | Full B ms | Full A/B | Full P99 ms | CPU ms | KiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 25 | 2.33 [2.27–2.45] | 2.35 [2.28–2.46] | 2.67 [2.61–2.82] | 2.69 [2.63–2.85] | 0.99× [0.96–1.03] | 3.95 → 3.94 | 13.11 → 13.18 | 1122.77 → 1080.20 |
| 100 | 3.66 [3.61–3.71] | 3.86 [3.50–4.72] | 3.97 [3.92–4.02] | 4.18 [3.83–5.08] | 0.95× [0.86–1.01] | 5.61 → 6.30 | 19.30 → 19.70 | 1850.31 → 1678.07 |
| 500 | 14.21 [13.84–14.51] | 14.16 [14.03–14.37] | 14.49 [14.12–14.79] | 14.45 [14.31–14.65] | 1.00× [1.00–1.01] | 16.51 → 16.38 | 34.07 → 34.39 | 5718.48 → 4856.34 |

The 100-packet result prompted a [second full run](../reports/performance-audit/audio-repeat-2027-01-02/paired.json) with the same probes, JARs and settings. Both sets include every fork.

| Microphone packets | First A ms | First B ms | Full A ms | Full B ms | Full A/B | Full P99 ms | CPU ms | KiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 25 | 2.31 [2.28–2.32] | 2.36 [2.33–2.38] | 2.65 [2.63–2.68] | 2.70 [2.68–2.73] | 0.98× [0.97–0.99] | 3.96 → 3.94 | 12.99 → 13.19 | 1123.01 → 1080.16 |
| 100 | 3.96 [3.79–4.59] | 3.83 [3.65–4.08] | 4.28 [4.10–4.97] | 4.14 [3.97–4.39] | 1.03× [1.00–1.09] | 6.02 → 5.62 | 20.30 → 19.58 | 1849.97 → 1678.64 |
| 500 | 14.02 [13.85–14.12] | 14.22 [14.08–14.37] | 14.30 [14.15–14.40] | 14.51 [14.36–14.66] | 0.99× [0.98–0.99] | 16.38 → 16.85 | 33.80 → 34.75 | 5714.51 → 4856.48 |

The [500-packet write controls](../reports/performance-audit/audio-writes-2027-01-02/paired.json) use the same timing protocol with 512 waiting slots for ASR on both builds. Timing starts before sending the first packet. Send ends at the final flush and ASR check at the verified upload. The standard peer makes six socket writes per microphone packet. A 2048-byte buffer joins them into one write per frame in the second row.

| Write pattern | Send A ms | Send B ms | ASR check A ms | ASR check B ms | Full ms | Full A/B | Full P99 ms | CPU ms | KiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Six per packet | 12.39 [12.18–12.56] | 12.36 [12.26–12.51] | 12.94 [12.72–13.09] | 12.90 [12.80–13.04] | 14.47 → 14.40 | 1.00× [0.99–1.01] | 16.91 → 16.32 | 34.53 → 34.50 | 5709.83 → 4856.78 |
| One per frame | 2.27 [2.03–2.39] | 2.23 [2.19–2.30] | 2.87 [2.63–2.99] | 2.82 [2.77–2.91] | 4.50 → 4.45 | 1.01× [0.99–1.03] | 6.13 → 5.90 | 22.25 → 22.31 | 5658.41 → 4816.45 |

The [PCM change](../reports/performance-audit/audio-turns-2027-01-02/paired.json) uses the same server pair as the microphone runs. The [combined comparison](../reports/performance-audit/combined-turns-2027-01-02/paired.json) reuses the original A from [short transcript input](#reading-short-transcripts) at `4ab60b0` and this B. The combined comparison includes the intervening live cancellation check and active owner fix. It uses synchronous rules. Both repeat the same four schedules, warmups, JVM flags and ABBA ordering for 983040 exchanges each. The [extra field control](../reports/performance-audit/extra-turns-2027-01-02/paired.json) appends an unrecognized null field to the transcripts in 786432 further exchanges on the isolated pair. It verifies the same echoes, evaluations and boundaries in both long schedules. Times and resource use show the average across six processes on each side, including process P99. Ratios give mean and range of the three paired blocks.

| Build | Schedule | First µs | First P99 µs | Full µs | Full A/B | Full P99 µs | CPU µs | KiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| PCM | `together` | 55.76 → 55.68 | 96.33 → 99.88 | 68.15 → 68.15 | 1.00 [0.98–1.01] | 121.72 → 124.28 | 211.05 → 201.91 | 16.06 → 16.05 |
| PCM | `wait` | 43.22 → 41.56 | 95.13 → 80.46 | 96.30 → 92.60 | 1.04 [1.00–1.10] | 181.36 → 152.46 | 161.51 → 166.78 | 15.97 → 15.99 |
| PCM | `together-long` | 51.39 → 50.94 | 82.41 → 78.62 | 62.57 → 61.96 | 1.01 [1.00–1.03] | 101.35 → 96.53 | 78.84 → 78.13 | 16.05 → 16.06 |
| PCM | `wait-long` | 39.78 → 39.48 | 75.63 → 72.85 | 88.39 → 88.45 | 1.00 [0.98–1.01] | 144.12 → 140.49 | 80.93 → 80.84 | 16.05 → 16.06 |
| Both | `together` | 59.27 → 55.55 | 116.98 → 93.22 | 71.00 → 67.61 | 1.05 [1.02–1.10] | 145.41 → 117.85 | 221.64 → 202.88 | 18.06 → 16.05 |
| Both | `wait` | 43.01 → 41.69 | 83.80 → 79.97 | 94.40 → 92.66 | 1.02 [1.01–1.03] | 159.13 → 153.12 | 200.80 → 166.24 | 18.00 → 15.98 |
| Both | `together-long` | 51.64 → 50.79 | 79.10 → 79.85 | 61.11 → 61.65 | 0.99 [0.98–1.00] | 96.10 → 97.88 | 75.78 → 76.93 | 18.06 → 16.06 |
| Both | `wait-long` | 40.47 → 39.54 | 74.09 → 75.11 | 89.51 → 88.07 | 1.02 [1.01–1.03] | 146.17 → 143.44 | 81.35 → 80.63 | 18.05 → 16.06 |
| Extra | `together-extra-long` | 51.94 → 52.25 | 80.33 → 80.21 | 61.02 → 61.34 | 0.99 [0.99–1.01] | 99.50 → 98.16 | 75.87 → 76.23 | 18.18 → 18.17 |
| Extra | `wait-extra-long` | 40.72 → 40.55 | 72.95 → 71.45 | 89.09 → 88.60 | 1.01 [0.99–1.02] | 144.42 → 142.03 | 81.79 → 81.39 | 18.17 → 18.17 |

The 640-byte positioned packet took 766.69 → 370.87 ns and used 4512 → 2656 bytes. At 48000 bytes, time fell by only 3%. Escaped audio took 2.1% longer and transcripts with an extra field took 1.8% longer at unchanged allocation. With an extra transcript field the full socket means shifted by less than 0.6% in either direction. The combined comparison again showed a small increase for the long back-to-back schedule (61.11 → 61.65 µs). The first P99 with a wait rose from 74.09 to 75.11 µs. Both long schedules saved about 2 KiB per turn on this combined pair.

The 100-packet comparison changed direction on repetition (3.97 → 4.18 ms, then 4.28 → 4.14 ms). At 25 packets both runs were slightly slower. At 500 packets full time was nearly flat in the first comparison and 1.5% slower in the second. CPU went up by 0.32 and 0.95 ms respectively. Both runs saved about 860 KiB per turn. The one-write control changed full time more than the decoder change did. The clearest benefits here are less allocation per turn and less time inside the decoder. In the fixed-duration decode recording, B completed more operations and had more collections. The loopback recordings include client masking and all provider peers.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `audio-positioned` | A | `ByteBufUtil.firstIndexOf` (64) | `byte[]` | 93 | 72.12 |
| `audio-positioned` | B | `ByteBufUtil.firstIndexOf` (127) | `byte[]` | 108 | 80.96 |

A separate socket recording includes setup, 48 warmups and 128 measured turns of 500 microphone packets, including all peers.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `example-mic-500` | A | `Random.nextBytes` (65) | `byte[]` | 13 | 38.46 |
| `example-mic-500` | B | `Random.nextBytes` (58) | `byte[]` | 13 | 39.69 |

Run the socket comparison after the build commands below.

```sh
python3 scripts/paired_transport.py reports/local/audio-socket.json --base reports/local/audio-fields-base --collect audio-socket
python3 scripts/paired_transport.py reports/performance-audit/audio-socket-2027-01-02/paired.json
python3 scripts/paired_transport.py reports/local/audio-repeat.json --base reports/local/audio-fields-base --collect audio-socket
python3 scripts/paired_transport.py reports/performance-audit/audio-repeat-2027-01-02/paired.json
python3 scripts/paired_transport.py reports/local/audio-writes.json --base reports/local/audio-fields-base --collect audio-writes
python3 scripts/paired_transport.py reports/performance-audit/audio-writes-2027-01-02/paired.json
git worktree add --detach reports/local/combined-base 4ab60b04cb963cae25337b18f797e53da5dc0f64
(cd reports/local/combined-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
python3 scripts/paired_transport.py reports/local/audio-turns.json --base reports/local/audio-fields-base --collect audio-turns
python3 scripts/paired_transport.py reports/local/combined-turns.json --base reports/local/combined-base --collect combined-turns
python3 scripts/paired_transport.py reports/performance-audit/audio-turns-2027-01-02/paired.json
python3 scripts/paired_transport.py reports/performance-audit/combined-turns-2027-01-02/paired.json
python3 scripts/paired_transport.py reports/local/extra-turns.json --base reports/local/audio-fields-base --collect extra-turns
python3 scripts/paired_transport.py reports/performance-audit/extra-turns-2027-01-02/paired.json
```

```sh
git worktree add --detach reports/local/audio-fields-base 47243d98ac70478cfb5a221f52856f15205156e5
(cd reports/local/audio-fields-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/audio-fields.json --base reports/local/audio-fields-base --collect audio-fields
python3 scripts/paired_workload.py reports/performance-audit/audio-fields-2027-01-02/paired.json
```

## Resetting a full session queue

`SessionQueue` stores a bounded ring and the stage index needed to resume each frame. An interrupt, cancellation or failure advances the generation. For rings up to 8192 slots this still clears both occupied spans. Large rings drop their frame and stage arrays together, even if already drained. The first new frame uses 16 slots. For a backlog above 8192 the previous count, capped at 65536, can skip intermediate sizes once it fits within eight times the current ring size. The hint expires at the next reset. Beyond 65536 slots the ring acquires bounded pages on demand. A moving backlog can reuse pages outside its occupied range. A 257-frame window that traversed a million-slot ring after a 65793-frame burst used three full pages including the first array and a shorter final page. The configured queue limit still applies and the worker keeps its separately selected frame until release.

The following JMH control runs `SessionQueueProbe` without interruptions. It checks frame identity, order, continuation stage and terminal accounting. The numbers measure a complete burst of prebuilt frames on a persistent session, after any initial growth. `worker` emits a full burst in an async processor. `callback` emits from the benchmark thread and `mixed` alternates outside submissions and continuations. A separate sixth iteration includes teardown.

Baseline `6dcb649` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/session-reset-2027-01-02/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `input-1` | 6170.30 [6094.70–6257.63] | 6016.28 [5942.39–6107.73] | 1.03× [1.01–1.04] | 32.08 → 32.08 |
| `worker-1` | 6312.70 [6248.20–6416.38] | 6299.11 [6153.25–6383.42] | 1.00× [1.00–1.01] | 96.08 → 100.08 |
| `worker-512` | 31960.68 [31175.00–34735.74] | 31424.31 [31301.23–31694.89] | 1.02× [1.00–1.06] | 104.39 → 104.38 |
| `worker-4096` | 187675.82 [185969.91–191506.80] | 186651.70 [184055.38–190386.80] | 1.01× [0.99–1.02] | 106.20 → 106.18 |
| `worker-65536` | 2777135.22 [2767498.05–2786106.25] | 2712996.31 [2636310.63–2743757.84] | 1.02× [1.02–1.03] | 136.21 → 135.51 |
| `worker-131073` | 5581551.68 [5530812.99–5645117.36] | 5536561.49 [5436519.45–5700866.91] | 1.01× [0.98–1.02] | 169.06 → 168.82 |
| `worker-1000000` | 42191479.81 [41421016.03–42648978.47] | 42401396.98 [41738855.78–42731581.25] | 1.00× [0.99–1.00] | 575.31 → 581.59 |
| `callback-512` | 45277.10 [43001.36–46884.36] | 44654.78 [43648.74–46308.29] | 1.01× [1.00–1.04] | 1039.56 → 1003.06 |
| `mixed-512` | 44296.60 [43510.73–45907.44] | 44488.58 [42960.75–45807.41] | 1.00× [0.98–1.02] | 6943.90 → 7024.33 |
| `mixed-65536` | 12914176.21 [10138250.79–19573275.21] | 12065940.29 [10326947.82–13267410.42] | 1.08× [0.90–1.26] | 1953006.40 → 2090276.95 |

After the first mixed run, we repeated only those two cases in 24 more JVMs, keeping both artifacts and all settings. [JSON](../reports/performance-audit/session-reset-mixed-2027-01-02/paired.json)

| Case | A ns | B ns | A/B | B/op |
| --- | ---: | ---: | ---: | ---: |
| `mixed-512` | 44384.17 [43321.26–46166.80] | 43365.03 [41923.72–44613.17] | 1.02× [1.01–1.04] | 6992.72 → 6914.47 |
| `mixed-65536` | 13150177.32 [12197951.80–15972112.13] | 12409500.87 [11495317.17–12927752.18] | 1.06× [0.98–1.12] | 2220286.05 → 2178593.25 |

```sh
python3 scripts/paired_workload.py reports/local/session-reset-mixed.json --collect session-reset-mixed --base reports/local/session-reset-base
```

In steady state a 131073-frame burst crosses two page boundaries. Its block ratios straddled parity. One million frames took 0.5% longer on average. The 65536-frame mixed case had a slow A fork at 19.57 ms. The time and allocation ranges vary with contention. In the separate repeat the allocation difference reversed direction and the time range still crossed parity. Both mixed recordings put thread wakeups first for CPU samples and lock wait nodes first for allocation. These observations do not establish a faster mixed path.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `worker-131073` | A | `SessionQueueProbe.check` (54) | `ConcurrentHashMap$Node[]` | 1 | 1.82 |
| `worker-131073` | B | `AbstractQueuedSynchronizer.signalNext` (57) | `ConcurrentHashMap$Node[]` | 1 | 1.39 |
| `mixed-65536` | A | `LockSupport.unpark` (76) | `AbstractQueuedSynchronizer$ExclusiveNode` | 4 | 8.36 |
| `mixed-65536` | B | `LockSupport.unpark` (78) | `AbstractQueuedSynchronizer$ExclusiveNode` | 4 | 7.41 |

### Interrupt to replacement output

`ResetBacklogProbe` blocks a real session processor, submits the specified number of references to one immutable frame, times `interrupt()`, queues a replacement, then releases the old processor. That processor tries to emit stale output. Each cycle requires exactly one reset and only the replacement frame at the sink. The probe verifies cancelled, processed, rejected and failed counts after drain. No HTTP, model calls or audio encoding.

Each comparison uses three ABBA blocks per capacity and JDK. The middle block reverses capacity order. Each side has six fresh JVMs per case. Warmup/measured cycles are 2048/4096 at capacity 256, 512/1024 at 4096, 8192 and 8193, 128/512 at 65536 and 128/256 at one million. Host and heap match the JMH controls, with Homebrew Java 17.0.21.1 and 21.0.13.1 and Temurin 25.0.5.1. The first table averages per-fork medians in µs. The ratio columns show the mean and range of three block ratios. Call measures only the return of `interrupt()`. Reply includes that call and the wait until the caller observes verified replacement output. Cycle additionally includes initial dispatch and filling the queue. The second table averages per-fork P99 values and gives whole-process CPU µs and KiB allocated per cycle. These intervals overlap. Small samples make the largest P99 cases especially sensitive to pauses.

#### Why the queue uses pages

The first implementation dropped a single ring and rebuilt it as one contiguous array. We rejected it even though it cut the Java 17 interrupt call from 252.45 to 5.51 µs for a million pending frames. Against the same previous kernel, whole-cycle P99 rose from 9.53 to 118.06 ms and CPU from 9.15 to 46.14 ms. Whole-cycle P99 also rose from 12.96 to 134.19 ms on Java 21 and 10.03 to 129.26 ms on Java 25. The repeated million-frame cycles used the same settings and checks in both trials. The six-capacity comparison used 216 more processes ([Java 17](../reports/performance-audit/session-reset-2027-01-02/contiguous/java17.json), [Java 21](../reports/performance-audit/session-reset-2027-01-02/contiguous/java21.json), [Java 25](../reports/performance-audit/session-reset-2027-01-02/contiguous/java25.json)). To reproduce this alternative, use the [rejected patch](../reports/performance-audit/session-reset-2027-01-02/contiguous/contiguous.patch) in a disposable copy of the candidate and follow the commands below.

Extra Java 17 JFR recordings use the same probe JAR for the previous kernel (A), contiguous prototype (C) and paged implementation (B). They cover startup and 128 warmup and 256 measured million-frame cycles. Each row shows the most sampled CPU leaf and count, leading weighted allocation type and collection totals. The recordings are separate from the timing runs.

| Build | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | ---: | ---: |
| A | `SessionQueue.add` (187) | `ConcurrentHashMap$Node[]` | 0 | 0.00 |
| C | `SessionQueue.add` (187) | `Frame[]` | 31 | 116.60 |
| B | `SessionQueue.add` (146) | `Frame[]` | 8 | 13.10 |

#### Queue change alone from `6dcb649`

[Java 17](../reports/performance-audit/session-reset-2027-01-02/java17.json), [Java 21](../reports/performance-audit/session-reset-2027-01-02/java21.json), [Java 25](../reports/performance-audit/session-reset-2027-01-02/java25.json)

| JDK | Frames | Call | Call A/B | Reply | Reply A/B | Cycle | Cycle A/B |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 17 | 256 | 0.90 → 0.95 | 0.94× [0.90, 1.00] | 7.65 → 7.68 | 1.00× [0.91, 1.05] | 16.88 → 17.51 | 0.96× [0.93, 1.01] |
| 17 | 4096 | 1.77 → 1.70 | 1.04× [1.00, 1.10] | 9.52 → 9.46 | 1.01× [1.00, 1.03] | 53.15 → 53.27 | 1.00× [0.98, 1.02] |
| 17 | 8192 | 2.97 → 2.80 | 1.06× [0.99, 1.15] | 10.94 → 10.58 | 1.03× [0.99, 1.11] | 88.83 → 89.15 | 1.00× [0.96, 1.03] |
| 17 | 8193 | 2.76 → 0.80 | 3.48× [3.19, 3.88] | 10.53 → 8.74 | 1.20× [1.19, 1.22] | 87.10 → 90.63 | 0.96× [0.93, 0.99] |
| 17 | 65536 | 17.91 → 1.69 | 10.58× [10.18, 10.80] | 26.53 → 10.22 | 2.60× [2.55, 2.62] | 585.34 → 602.57 | 0.97× [0.94, 0.99] |
| 17 | 1000000 | 261.31 → 3.04 | 85.93× [83.35, 90.46] | 275.60 → 14.00 | 19.68× [19.22, 20.60] | 9079.03 → 8707.91 | 1.04× [1.04, 1.05] |
| 21 | 256 | 1.13 → 1.24 | 0.91× [0.85, 0.95] | 8.92 → 9.06 | 0.98× [0.97, 1.00] | 21.02 → 21.34 | 0.99× [0.97, 1.01] |
| 21 | 4096 | 2.01 → 1.97 | 1.02× [1.00, 1.03] | 11.99 → 11.80 | 1.02× [1.00, 1.03] | 64.55 → 63.48 | 1.02× [1.00, 1.03] |
| 21 | 8192 | 3.05 → 3.10 | 0.98× [0.95, 1.01] | 13.01 → 13.19 | 0.99× [0.97, 1.01] | 119.52 → 121.79 | 0.98× [0.91, 1.03] |
| 21 | 8193 | 3.06 → 1.08 | 2.83× [2.66, 3.06] | 13.01 → 11.45 | 1.14× [1.11, 1.16] | 122.67 → 122.35 | 1.00× [0.99, 1.02] |
| 21 | 65536 | 18.10 → 2.05 | 8.85× [8.46, 9.38] | 31.61 → 15.38 | 2.06× [2.02, 2.11] | 808.51 → 845.65 | 0.96× [0.87, 1.00] |
| 21 | 1000000 | 269.53 → 3.64 | 74.08× [72.96, 75.76] | 288.72 → 22.12 | 13.05× [12.82, 13.27] | 12364.91 → 10365.38 | 1.19× [1.15, 1.22] |
| 25 | 256 | 1.51 → 1.65 | 0.92× [0.86, 0.96] | 9.49 → 9.96 | 0.95× [0.94, 0.97] | 22.12 → 23.00 | 0.96× [0.96, 0.97] |
| 25 | 4096 | 4.38 → 4.48 | 0.98× [0.94, 1.01] | 14.88 → 15.19 | 0.98× [0.95, 1.02] | 66.10 → 66.17 | 1.00× [0.98, 1.02] |
| 25 | 8192 | 7.35 → 7.38 | 1.00× [0.99, 1.00] | 17.90 → 18.03 | 0.99× [0.97, 1.01] | 105.50 → 105.34 | 1.00× [1.00, 1.00] |
| 25 | 8193 | 7.42 → 1.48 | 5.03× [4.77, 5.24] | 18.15 → 12.28 | 1.48× [1.46, 1.49] | 105.81 → 103.26 | 1.02× [1.01, 1.03] |
| 25 | 65536 | 50.96 → 2.42 | 21.12× [20.52, 22.27] | 66.76 → 18.19 | 3.67× [3.57, 3.72] | 667.34 → 630.10 | 1.06× [1.04, 1.08] |
| 25 | 1000000 | 716.87 → 5.04 | 143.12× [127.27, 152.71] | 738.78 → 24.93 | 29.65× [28.85, 30.33] | 9663.28 → 10590.75 | 0.91× [0.87, 0.94] |

| JDK | Frames | Call P99 | Reply P99 | Cycle P99 | CPU | KiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 17 | 256 | 3.88 → 4.14 | 17.26 → 17.60 | 34.60 → 36.19 | 40.52 → 43.05 | 0.11 → 0.10 |
| 17 | 4096 | 5.56 → 5.87 | 20.68 → 19.63 | 74.22 → 79.15 | 71.79 → 74.38 | 0.14 → 0.14 |
| 17 | 8192 | 7.80 → 7.01 | 38.61 → 20.97 | 212.21 → 112.94 | 110.72 → 107.89 | 0.13 → 0.14 |
| 17 | 8193 | 7.13 → 4.74 | 20.63 → 19.48 | 110.12 → 129.79 | 106.32 → 124.70 | 0.13 → 48.22 |
| 17 | 65536 | 31.47 → 8.85 | 64.08 → 34.06 | 679.87 → 705.74 | 603.13 → 638.77 | 0.14 → 320.25 |
| 17 | 1000000 | 352.45 → 20.59 | 383.52 → 59.72 | 9597.97 → 9740.26 | 9117.61 → 8866.12 | 0.14 → 3971.17 |
| 21 | 256 | 4.56 → 5.04 | 21.76 → 21.56 | 42.97 → 43.24 | 47.02 → 50.03 | 0.14 → 0.14 |
| 21 | 4096 | 7.82 → 6.96 | 30.94 → 29.42 | 98.09 → 95.08 | 100.21 → 98.62 | 0.19 → 0.18 |
| 21 | 8192 | 9.26 → 9.08 | 31.38 → 30.58 | 166.09 → 159.11 | 153.47 → 157.79 | 0.18 → 0.18 |
| 21 | 8193 | 8.90 → 8.01 | 29.62 → 31.25 | 159.66 → 161.01 | 154.72 → 167.20 | 0.18 → 48.27 |
| 21 | 65536 | 45.08 → 15.24 | 96.01 → 55.72 | 970.85 → 952.12 | 902.18 → 915.81 | 0.19 → 320.31 |
| 21 | 1000000 | 379.08 → 24.29 | 414.79 → 73.24 | 13167.43 → 11263.62 | 12481.54 → 10565.79 | 0.19 → 3971.28 |
| 25 | 256 | 5.79 → 5.96 | 23.08 → 25.36 | 46.61 → 48.85 | 67.06 → 75.48 | 0.16 → 0.18 |
| 25 | 4096 | 10.56 → 10.06 | 34.21 → 33.84 | 99.40 → 100.27 | 117.69 → 113.27 | 0.20 → 0.20 |
| 25 | 8192 | 13.65 → 13.33 | 35.95 → 35.98 | 140.37 → 139.86 | 150.56 → 155.36 | 0.20 → 0.20 |
| 25 | 8193 | 13.69 → 7.39 | 36.24 → 31.60 | 140.37 → 142.60 | 150.22 → 162.71 | 0.20 → 48.29 |
| 25 | 65536 | 72.48 → 18.10 | 112.24 → 57.72 | 773.28 → 731.64 | 712.84 → 676.96 | 0.21 → 320.31 |
| 25 | 1000000 | 805.03 → 29.26 | 839.72 → 80.12 | 10037.02 → 11928.06 | 9735.15 → 10795.01 | 0.20 → 3971.28 |

The threshold is a retention policy. A full 8192-slot ring can be reused. At 8193, dropping it buys a shorter interrupt at the cost of allocating another 48 KiB on the next full cycle. Repeated million-frame resets allocate about 3971 KiB per cycle. Reply P99 fell on all three JDKs at that capacity. Whole-cycle P99 moved from 9.60 to 9.74 ms on Java 17 and from 10.04 to 11.93 ms on Java 25. Java 25 median cycle time rose 9.6% despite the shorter call. Keep queues close to the backlog that actually needs to be admitted.

#### Across revisions from `fbfa5b0` including the original FIFO and worker

[Java 17](../reports/performance-audit/session-reset-2027-01-02/initial17.json), [Java 21](../reports/performance-audit/session-reset-2027-01-02/initial21.json), [Java 25](../reports/performance-audit/session-reset-2027-01-02/initial25.json)

| JDK | Frames | Call | Call A/B | Reply | Reply A/B | Cycle | Cycle A/B |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 17 | 256 | 1.04 → 0.94 | 1.11× [1.02, 1.16] | 8.04 → 7.57 | 1.06× [1.04, 1.10] | 18.29 → 17.06 | 1.07× [1.06, 1.09] |
| 17 | 4096 | 2.83 → 1.76 | 1.60× [1.58, 1.64] | 10.50 → 9.39 | 1.12× [1.11, 1.13] | 67.12 → 53.29 | 1.26× [1.22, 1.30] |
| 17 | 8192 | 4.69 → 2.80 | 1.68× [1.65, 1.70] | 12.64 → 10.42 | 1.21× [1.19, 1.23] | 117.90 → 89.17 | 1.32× [1.30, 1.33] |
| 17 | 8193 | 4.66 → 0.78 | 5.96× [5.44, 6.37] | 12.63 → 8.53 | 1.48× [1.47, 1.50] | 118.07 → 90.40 | 1.31× [1.30, 1.32] |
| 17 | 65536 | 32.01 → 1.72 | 18.67× [18.21, 19.23] | 42.29 → 10.29 | 4.11× [4.09, 4.14] | 642.93 → 601.33 | 1.07× [1.06, 1.08] |
| 17 | 1000000 | 472.74 → 3.19 | 148.42× [135.67, 159.14] | 498.16 → 14.54 | 34.30× [32.00, 35.76] | 9185.85 → 8696.92 | 1.06× [1.05, 1.06] |
| 21 | 256 | 1.20 → 1.17 | 1.03× [1.00, 1.06] | 10.15 → 8.99 | 1.13× [1.09, 1.16] | 23.71 → 21.03 | 1.13× [1.08, 1.16] |
| 21 | 4096 | 3.06 → 1.97 | 1.56× [1.47, 1.67] | 14.88 → 11.86 | 1.26× [1.18, 1.32] | 78.94 → 64.00 | 1.23× [1.16, 1.29] |
| 21 | 8192 | 4.90 → 3.05 | 1.61× [1.57, 1.63] | 16.83 → 13.07 | 1.29× [1.28, 1.31] | 130.89 → 121.84 | 1.08× [1.01, 1.17] |
| 21 | 8193 | 4.92 → 1.06 | 4.66× [4.59, 4.75] | 16.68 → 11.33 | 1.47× [1.45, 1.49] | 127.19 → 120.21 | 1.06× [1.00, 1.11] |
| 21 | 65536 | 32.62 → 1.97 | 16.55× [15.72, 17.26] | 47.62 → 14.83 | 3.21× [3.16, 3.26] | 646.13 → 841.60 | 0.77× [0.77, 0.77] |
| 21 | 1000000 | 463.19 → 3.40 | 136.68× [128.42, 143.32] | 497.38 → 21.81 | 22.82× [22.08, 23.22] | 9604.06 → 10040.59 | 0.96× [0.89, 1.01] |
| 25 | 256 | 1.56 → 1.50 | 1.04× [0.88, 1.22] | 10.84 → 9.35 | 1.16× [1.13, 1.23] | 26.28 → 21.87 | 1.20× [1.15, 1.25] |
| 25 | 4096 | 4.04 → 4.31 | 0.94× [0.93, 0.95] | 15.87 → 14.86 | 1.07× [1.05, 1.08] | 77.76 → 65.70 | 1.18× [1.18, 1.19] |
| 25 | 8192 | 6.74 → 7.33 | 0.92× [0.92, 0.92] | 18.90 → 17.94 | 1.05× [1.05, 1.06] | 124.49 → 105.15 | 1.18× [1.18, 1.19] |
| 25 | 8193 | 6.70 → 1.42 | 4.74× [4.47, 4.94] | 18.57 → 12.01 | 1.55× [1.53, 1.55] | 124.92 → 101.94 | 1.23× [1.20, 1.24] |
| 25 | 65536 | 45.45 → 2.49 | 18.32× [17.54, 19.46] | 62.40 → 18.40 | 3.39× [3.28, 3.47] | 838.33 → 628.05 | 1.33× [1.32, 1.35] |
| 25 | 1000000 | 640.74 → 5.21 | 124.02× [109.78, 136.62] | 676.48 → 24.68 | 27.45× [26.12, 28.52] | 12036.44 → 10327.88 | 1.17× [1.16, 1.17] |

| JDK | Frames | Call P99 | Reply P99 | Cycle P99 | CPU | KiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 17 | 256 | 4.28 → 4.17 | 19.15 → 19.17 | 39.73 → 37.91 | 53.88 → 42.74 | 8.32 → 0.10 |
| 17 | 4096 | 6.92 → 5.81 | 23.57 → 19.16 | 108.16 → 71.27 | 91.43 → 73.94 | 128.38 → 0.14 |
| 17 | 8192 | 9.14 → 7.18 | 24.82 → 20.98 | 156.81 → 112.39 | 155.27 → 107.18 | 256.38 → 0.13 |
| 17 | 8193 | 8.99 → 4.84 | 24.83 → 18.75 | 155.10 → 115.63 | 151.26 → 112.71 | 256.41 → 48.22 |
| 17 | 65536 | 48.00 → 9.69 | 72.05 → 36.17 | 1095.47 → 816.14 | 803.01 → 643.58 | 2048.38 → 320.25 |
| 17 | 1000000 | 604.82 → 21.09 | 632.38 → 58.25 | 13113.96 → 9879.42 | 12234.49 → 8934.81 | 31250.38 → 3971.17 |
| 21 | 256 | 4.80 → 4.40 | 25.62 → 22.11 | 52.72 → 44.59 | 66.31 → 46.52 | 8.40 → 0.14 |
| 21 | 4096 | 8.85 → 7.05 | 36.84 → 30.10 | 125.84 → 97.63 | 143.44 → 96.04 | 128.42 → 0.19 |
| 21 | 8192 | 12.09 → 9.94 | 36.87 → 32.31 | 209.88 → 160.57 | 220.71 → 155.63 | 256.42 → 0.18 |
| 21 | 8193 | 11.51 → 6.74 | 36.62 → 29.35 | 216.62 → 154.97 | 216.65 → 158.11 | 256.46 → 48.27 |
| 21 | 65536 | 51.78 → 16.06 | 91.38 → 54.38 | 931.70 → 936.15 | 832.44 → 909.04 | 2048.46 → 320.31 |
| 21 | 1000000 | 628.87 → 21.60 | 664.78 → 89.50 | 14104.19 → 10979.89 | 13292.07 → 10236.14 | 31250.84 → 3971.28 |
| 25 | 256 | 5.61 → 5.56 | 27.55 → 23.48 | 53.78 → 46.73 | 82.48 → 65.79 | 8.41 → 0.17 |
| 25 | 4096 | 8.92 → 9.74 | 34.03 → 32.52 | 114.37 → 98.36 | 129.65 → 115.69 | 128.44 → 0.20 |
| 25 | 8192 | 14.15 → 13.78 | 39.99 → 36.89 | 178.26 → 142.37 | 179.75 → 153.01 | 256.44 → 0.20 |
| 25 | 8193 | 13.58 → 8.24 | 37.49 → 30.92 | 169.11 → 139.77 | 173.28 → 154.55 | 256.47 → 48.29 |
| 25 | 65536 | 65.34 → 17.06 | 101.53 → 55.86 | 1162.29 → 723.32 | 977.27 → 674.87 | 2048.46 → 320.32 |
| 25 | 1000000 | 725.81 → 29.25 | 772.38 → 82.38 | 17342.10 → 11606.85 | 15894.46 → 10525.55 | 31250.82 → 3971.28 |

At one million pending frames, the interrupt call exceeded 100× in all nine blocks versus the original implementation. Observing the replacement took 22.82–34.30× less time by the mean block ratios. The original version allocated about 31250 KiB per cycle. The complete Java 21 cycle took 4.5% longer at a million and 30.3% longer at 65536. At 256 the mean reply ratios were only 1.06–1.16×. The workload exercises one blocked processor with no outstanding asynchronous cancellation actions. No network or application throughput claim follows.

After the JMH builds below, use the following commands for the original kernel and the two reset comparisons. Collect all three comparisons with Java 17. To collect on another supported JDK, select it on PATH, change the output names and set `--java`.

```sh
git worktree add --detach reports/local/session-reset-initial fbfa5b05087ab76dcefd14d76c42aabc631a9540
(cd reports/local/session-reset-initial && ./mvnw -B -ntp -pl ominicat-core -am -DskipTests clean package)
for j in 17 21 25; do
  python3 scripts/session_resets.py reports/performance-audit/session-reset-2027-01-02/java"$j".json --java "$j"
  python3 scripts/session_resets.py reports/performance-audit/session-reset-2027-01-02/initial"$j".json --initial --java "$j"
done
python3 scripts/session_resets.py reports/local/reset-increment.json --collect reports/local/session-reset-base
python3 scripts/session_resets.py reports/local/reset-complete.json --initial --collect reports/local/session-reset-initial
git worktree add --detach reports/local/session-reset-contiguous HEAD
(
  cd reports/local/session-reset-contiguous
  file=ominicat-core/src/main/java/io/ominicat/core/SessionQueue.java
  git show 6dcb649011434dd5559f5a1b1c378a70827f9415:"$file" > "$file"
  git apply --unidiff-zero reports/performance-audit/session-reset-2027-01-02/contiguous/contiguous.patch
  ./mvnw -B -ntp -DskipTests clean package
  python3 scripts/session_resets.py ../reset-contiguous.json --collect ../session-reset-base
)
```

```sh
git worktree add --detach reports/local/session-reset-base 6dcb649011434dd5559f5a1b1c378a70827f9415
(cd reports/local/session-reset-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/session-reset.json --base reports/local/session-reset-base --collect session-reset
python3 scripts/paired_workload.py reports/performance-audit/session-reset-2027-01-02/paired.json
```

## Storage after session completion

A caller can keep a completed `PipelineSession` to read its metrics. On `e429741` the queue was empty and its payload references were cleared, but a graceful drain still held the arrays at their peak capacity. The worker also kept the table of retired operations and any reusable cancellation buffer. B drops the arrays and releases this bookkeeping after all cleanup, under the lock that publishes terminal state. The callback outcome and rejection counter remain available.

`SessionStorageProbe` holds one ordinary input behind a running stage. The stage fills the remaining slots with continuations before the caller requests drain, close or failure. The first warmup counts both kinds of slots across all pages at peak. Each cycle checks all expected replies, the terminal cause, late emission and input rejection, and accounting. It measures one fresh session from creation through completion and the rejection checks. After the timer stops it reads the arrays and operation field on the retained session. Slots gives the total for **each** kind of array across all pages in all six processes. A released frame array uses a shared empty array. The earlier reset change already dropped the large arrays in the 65536-entry close control. Allocation per lifetime includes all threads and probe checks. Slot counts describe reachable capacity, separate from allocation and GC timing.

The [Java 17](../reports/performance-audit/session-storage-2027-01-02/java17.json), [Java 21](../reports/performance-audit/session-storage-2027-01-02/java21.json), [Java 25](../reports/performance-audit/session-storage-2027-01-02/java25.json) archives contain observations and hashes of the fixture, kernel sources and both JARs. Apple M2 Pro, macOS 26.3 arm64, fixed 512 MiB heap, Homebrew 17.0.21.1 and 21.0.13.1 and Temurin 25.0.5.1. Each case runs three ABBA blocks, with reversed case order in block 2. The 288 fresh JVMs use a single caller. Arrows show A → B means of six process values per side. P50 and P99 use within-process quantiles. The ratio gives the mean and range of three block ratios for P50. At 48 observations P99 is the slowest cycle. Short sessions include worker creation and scheduling.

| Java | Stop | Capacity | Warmup/samples | Slots | P50 µs | A/B | P99 µs | CPU µs | KiB |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 17 | DRAIN | 16 | 512/1024 | 16 → 0 | 60.95 → 59.97 | 1.02× [0.98–1.07] | 109.44 → 106.65 | 161.59 → 162.69 | 2.55 → 2.55 |
| 17 | DRAIN | 256 | 512/1024 | 256 → 0 | 76.73 → 76.90 | 1.00× [0.98–1.01] | 138.10 → 140.06 | 244.05 → 248.66 | 6.42 → 6.42 |
| 17 | DRAIN | 8192 | 128/512 | 8192 → 0 | 433.85 → 439.60 | 0.99× [0.98–0.99] | 552.73 → 558.49 | 527.52 → 536.22 | 130.58 → 130.58 |
| 17 | DRAIN | 65536 | 64/256 | 65536 → 0 | 2857.63 → 2836.26 | 1.01× [1.00–1.01] | 3169.88 → 3104.13 | 2979.91 → 2957.59 | 1026.68 → 1026.68 |
| 17 | DRAIN | 1000000 | 8/48 | 1000000 → 0 | 42605.47 → 43199.28 | 0.99× [0.97–1.00] | 44951.84 → 45325.30 | 43009.16 → 43602.76 | 8330.21 → 8328.10 |
| 17 | CLOSE | 8192 | 128/512 | 8192 → 0 | 176.08 → 176.75 | 1.00× [0.99–1.00] | 248.65 → 250.48 | 284.52 → 289.89 | 134.02 → 134.02 |
| 17 | FAIL | 8192 | 128/512 | 8192 → 0 | 176.35 → 178.36 | 0.99× [0.98–1.00] | 243.99 → 272.17 | 276.60 → 289.67 | 133.94 → 133.94 |
| 17 | CLOSE | 65536 | 64/256 | 0 → 0 | 727.56 → 730.84 | 1.00× [0.99–1.00] | 864.21 → 897.47 | 845.17 → 850.70 | 1030.12 → 1030.11 |
| 21 | DRAIN | 16 | 512/1024 | 16 → 0 | 53.42 → 51.99 | 1.04× [0.94–1.18] | 98.93 → 103.15 | 182.92 → 177.28 | 6.45 → 6.41 |
| 21 | DRAIN | 256 | 512/1024 | 256 → 0 | 64.65 → 63.82 | 1.01× [0.99–1.03] | 127.58 → 129.82 | 218.20 → 226.53 | 9.70 → 9.67 |
| 21 | DRAIN | 8192 | 128/512 | 8192 → 0 | 424.97 → 425.11 | 1.00× [1.00–1.00] | 540.10 → 554.17 | 575.83 → 577.12 | 134.44 → 134.38 |
| 21 | DRAIN | 65536 | 64/256 | 65536 → 0 | 2940.28 → 2939.38 | 1.00× [1.00–1.00] | 3187.53 → 3124.13 | 3124.80 → 3124.70 | 1030.16 → 1030.19 |
| 21 | DRAIN | 1000000 | 8/48 | 1000000 → 0 | 42324.90 → 42048.41 | 1.01× [1.00–1.02] | 45223.64 → 44377.00 | 42951.06 → 42516.88 | 8333.91 → 8331.27 |
| 21 | CLOSE | 8192 | 128/512 | 8192 → 0 | 165.71 → 167.68 | 0.99× [0.97–1.01] | 268.06 → 268.75 | 332.18 → 335.88 | 138.01 → 138.05 |
| 21 | FAIL | 8192 | 128/512 | 8192 → 0 | 162.45 → 164.87 | 0.99× [0.93–1.04] | 283.20 → 269.97 | 328.16 → 334.67 | 138.13 → 137.99 |
| 21 | CLOSE | 65536 | 64/256 | 0 → 0 | 740.42 → 735.40 | 1.01× [0.99–1.02] | 938.36 → 955.87 | 940.13 → 941.33 | 1033.70 → 1033.71 |
| 25 | DRAIN | 16 | 512/1024 | 16 → 0 | 55.34 → 57.35 | 0.97× [0.91–1.02] | 100.78 → 103.01 | 172.85 → 174.45 | 5.93 → 5.92 |
| 25 | DRAIN | 256 | 512/1024 | 256 → 0 | 56.04 → 54.65 | 1.03× [0.98–1.05] | 116.93 → 114.02 | 151.65 → 151.71 | 9.05 → 8.99 |
| 25 | DRAIN | 8192 | 128/512 | 8192 → 0 | 424.58 → 428.69 | 0.99× [0.98–1.00] | 522.71 → 528.44 | 542.38 → 547.55 | 134.46 → 134.52 |
| 25 | DRAIN | 65536 | 64/256 | 65536 → 0 | 2812.97 → 2782.38 | 1.01× [0.98–1.03] | 3039.26 → 3067.12 | 3005.05 → 2977.68 | 1030.48 → 1030.59 |
| 25 | DRAIN | 1000000 | 8/48 | 1000000 → 0 | 43996.14 → 43836.41 | 1.00× [0.99–1.01] | 46552.32 → 45962.88 | 44881.68 → 44375.92 | 8334.56 → 8331.13 |
| 25 | CLOSE | 8192 | 128/512 | 8192 → 0 | 173.41 → 175.40 | 0.99× [0.97–1.01] | 265.31 → 259.28 | 304.74 → 314.23 | 138.26 → 138.25 |
| 25 | FAIL | 8192 | 128/512 | 8192 → 0 | 172.07 → 170.08 | 1.01× [1.01–1.02] | 260.56 → 261.70 | 300.71 → 302.07 | 138.10 → 138.28 |
| 25 | CLOSE | 65536 | 64/256 | 0 → 0 | 738.90 → 741.94 | 1.00× [0.99–1.00] | 875.56 → 930.41 | 921.34 → 929.81 | 1033.92 → 1033.96 |

The operation table was reachable on A for every case and absent on B. On each JDK the largest graceful drain released a million reference slots and a million integer slots. Allocations per lifetime barely changed. At 256 frames the Java 17 median changed by 0.17 µs. Across the matrix, the largest median increase was 3.6% at 16 frames on Java 25. Java 17 failure P99 increased from 243.99 to 272.17 µs. The checks cover session-owned storage even when a cancellation action throws. A separate reachability test is needed for the worker's initial task, which can retain an output target after a virtual thread exits.

Separate Java 17 JFR recordings cover startup and 128 warmup and 1024 measured sessions at 65536 slots. Rows give the leading CPU leaf and sample count, the top weighted allocation class, collections and summed pauses.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `drain-65536` | A | `SessionQueue.add` (35) | `Frame[]` | 5 | 6.13 |
| `drain-65536` | B | `SessionQueue.add` (42) | `Frame[]` | 5 | 5.98 |

```sh
git worktree add --detach reports/local/storage-base e429741e3a820f1329c478c0f6be251bccea36ba
(cd reports/local/storage-base && ./mvnw -B -ntp -pl ominicat-core -DskipTests clean package)
./mvnw -B -ntp -pl ominicat-benchmarks -am -DskipTests clean package
# Run once with each matching JDK on PATH.
feature=17
python3 scripts/session_storage.py "reports/local/storage-$feature.json" --java "$feature" --collect reports/local/storage-base
python3 scripts/session_storage.py "reports/performance-audit/session-storage-2027-01-02/java$feature.json" --java "$feature"
```

## Releasing the worker launch arguments

A caller may retain a completed session for metrics or its joined worker for diagnostics. On `d01169b` (A), both paths through a virtual thread could still reach the original sink. A real local WebSocket echo, end and normal close reproduced the problem in `EndpointRetentionTest` on Java 21. B transfers the references from the initial task to local variables on worker entry. This leaves the active sink strongly reachable during processing and releases this path when the worker exits.

[Reference counts](../reports/performance-audit/session-launch-2027-01-02/retention.json) show what survived up to 30 explicit GC attempts after joining each worker. Each of the 60 groups holds either 64 sessions or 64 threads. A weak reference tracks the sink, processor, pipeline and session. The harness uses a fixed 128 MiB heap and repeats with `-Djdk.trackAllThreads=true` and `-Djdk.trackAllThreads=false`. The flag has no virtual worker to affect on Java 17. The initial `fbfa5b0` (O) only supports direct construction. A retained session there kept all 64 sinks and pipelines on all three runtimes. A held thread alone kept them on Java 21 and 25.

On A, Java 17 released the arguments. Java 21 and 25 retained all 64 sinks for either root and all 64 sessions through the held threads. Only direct construction retained all 64 pipelines and processors. Deferred creation on the worker released both. On B, all groups released the sink, processor and pipeline. Only deliberately held sessions remained. These checks establish reachability for these roots after join. They do not measure time to reclamation during normal operation.

The [build 17](../reports/performance-audit/session-launch-2027-01-02/build17.json), [build 21](../reports/performance-audit/session-launch-2027-01-02/build21.json), [build 25](../reports/performance-audit/session-launch-2027-01-02/build25.json), [deferred 17](../reports/performance-audit/session-launch-2027-01-02/deferred17.json), [deferred 21](../reports/performance-audit/session-launch-2027-01-02/deferred21.json), [deferred 25](../reports/performance-audit/session-launch-2027-01-02/deferred25.json) timing archives include source and JAR hashes. The Apple M2 Pro, macOS 26.3 arm64, runs Homebrew 17.0.21.1 and 21.0.13.1 and Temurin 25.0.5.1. Each case uses one caller and 12 fresh JVMs with default tracking, a fixed 512 MiB heap, 2048 warmups and five groups of 1024 sessions. The timer starts before pipeline construction. `build` creates the pipeline on the caller, `deferred` on the worker. Open time and allocated bytes end at return to the caller, excluding worker allocation. Joined time includes opening, one frame through four stages, one output, reverse cleanup and the physical join. Each session checks order and counters. Arrows compare six process means per side. Ratios show the mean and range across ABBA, BAAB and ABBA blocks.

| Java | Creation | Open µs | A/B open | Joined µs | A/B joined | Caller B |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 17 | build | 23.68 → 23.27 | 1.02× [1.01, 1.03] | 42.73 → 42.16 | 1.01× [1.00, 1.02] | 1273.55 → 1272.11 |
| 17 | deferred | 23.44 → 23.18 | 1.01× [1.00, 1.03] | 43.30 → 42.82 | 1.01× [1.00, 1.02] | 887.96 → 887.97 |
| 21 | build | 3.80 → 3.65 | 1.04× [1.03, 1.05] | 13.29 → 13.08 | 1.02× [1.01, 1.02] | 1124.50 → 1127.46 |
| 21 | deferred | 3.12 → 2.91 | 1.08× [1.02, 1.14] | 13.25 → 12.91 | 1.03× [1.00, 1.08] | 744.00 → 744.00 |
| 25 | build | 4.05 → 3.80 | 1.07× [1.04, 1.09] | 13.24 → 12.78 | 1.04× [1.02, 1.05] | 1150.89 → 1150.69 |
| 25 | deferred | 3.58 → 3.29 | 1.09× [1.05, 1.12] | 13.90 → 12.85 | 1.08× [1.03, 1.15] | 775.74 → 776.01 |

The joined ratios range from 1.01× to 1.08× across these six comparisons. Several block ranges touch parity. Changes in caller allocation stay below 3 B in either direction. The short JFR recordings include artifact checks and only eight CPU samples each. These numbers support a lifetime fix without a large startup penalty. They cannot predict service throughput.

Separate Java 17 JFR recordings cover startup and 2048 warmup and 5120 measured deferred sessions. Rows give the leading CPU leaf and sample count, the top weighted allocation class, collections and summed pauses.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `deferred` | A | `VarHandleByteArrayAsInts$ArrayHandle.index` (6) | `ConcurrentHashMap$Node[]` | 13 | 9.58 |
| `deferred` | B | `VarHandleByteArrayAsInts$ArrayHandle.index` (5) | `ConcurrentHashMap$Node[]` | 13 | 9.96 |

```sh
git worktree add --detach reports/local/launch-base d01169b40e5c5f4764ed6d11c0b8b60c1bd0d1f8
git worktree add --detach reports/local/launch-initial fbfa5b05087ab76dcefd14d76c42aabc631a9540
for tree in reports/local/launch-initial reports/local/launch-base .; do
  (cd "$tree" && ./mvnw -B -ntp -DskipTests clean package)
done
# Repeat this part with each matching JDK on PATH.
feature=17
for track in true false; do
  for tree in reports/local/launch-initial reports/local/launch-base .; do
    extra=
    if [ "$tree" = reports/local/launch-initial ]; then extra=direct; fi
    java -Djdk.trackAllThreads="$track" -Xms128m -Xmx128m \
      -cp "ominicat-core/target/test-classes:$tree/ominicat-server/target/ominicat-server.jar" \
      io.ominicat.core.SessionLaunchRetentionTest $extra
  done
done
for mode in build deferred; do
  python3 scripts/paired_session_setup.py "reports/local/$mode$feature.json" --launch "$mode" --java "$feature" --base reports/local/launch-base
  python3 scripts/paired_session_setup.py "reports/performance-audit/session-launch-2027-01-02/$mode$feature.json" --launch "$mode" --java "$feature"
done
```

## Cancelling a generation of callbacks

Interrupting a session used to visit every live asynchronous operation under the lock, detaching actions and copying them into a second queue. In the Java 17 peak check, 65536 actions left an empty buffer with 72442 slots. In B, callbacks share a reference to their generation's session. Invalidation clears that reference once and resets the count. Normal completion detaches one callback and clears only its action. A late callback cannot keep the live list, the worker or any actions reachable.

The worker publishes the newest action in one volatile field. On normal completion either the worker sees a completed handle or the completing thread clears the published action. The next registration or cleanup transfers any outstanding action to the table. A non-tail completion in the table allocates links in pages, even for FIFO order. With 8193 live actions, normal completion leaves at most 8192 slots and no action. Interrupting them first transfers the last action into the table, so emptying it discards the oversized arrays.

Reentrant calls need special care. An active upstream sink can enter an inner processor before the outer one supplies its action. A draft that followed action arrival released the inner one first. The regression test preserves original handle order. An action supplied after invalidation must instead follow all actions already owed. A reservation in the table distinguishes these cases. The worker takes the batch under the lock, releases it outside the lock and discards storage larger than 8192 slots. The call to `interrupt()` no longer walks the callbacks. Running actions still costs time per action. Pending frame disposal, waking blocked producers and work inside a provider are separate costs. See [ownership and locking](architecture.md#locking-and-callback-boundaries).

There are two independent A/B comparisons. `b48e1f4` isolates the ownership change. `fbfa5b0` includes the earlier scheduling, queue and server work. Both use the same B. Each archive has the source, probe and distribution fingerprints.

**Loopback WebSocket**. The [incremental](../reports/performance-audit/callback-reset-2027-01-02/paired.json) and [original](../reports/performance-audit/callback-base-2027-01-02/paired.json) comparisons each use 96 fresh Java 17 processes and 178944 measured exchanges. A synthetic processor registers the given number of live callbacks and returns a preparation echo. Stride 1 registers one action per callback, 256 one per 256 and 0 none. The client sends interrupt and replacement together. It verifies the ACK, then the exact replacement echo, the order and count of releases, stale rejection, final drain, close `1000` and zero listener resources. CPU and allocation include preparation and both endpoints. The latency clock starts after preparation. Warmups/samples are 1024/4096 through 1024 callbacks, 256/1024 for 8192 and 8193, then 48/192.

A and B columns give means of six process results, including per-process means and P99s. A/B gives the mean and range of paired ratios across three blocks. The socket and JMH order is ABBA, BAAB, ABBA. All measurements run serially on an Apple M2 Pro, macOS 26.3 arm64, fixed 512 MiB heap. The socket and JMH comparisons use Homebrew Java 17.0.21.1.

| A | Live/stride | ACK µs | ACK A/B | ACK P99 µs | Reply µs | Reply A/B | Reply P99 µs | CPU µs | KiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `b48e1f4` | `1/1` | 43.54 → 43.69 | 1.00 [0.99–1.00] | 91.16 → 87.47 | 57.21 → 57.97 | 0.99 [0.97–1.00] | 115.97 → 111.98 | 319.63 → 330.41 | 2.33 → 2.32 |
| `b48e1f4` | `256/1` | 43.98 → 42.38 | 1.04 [1.02–1.05] | 87.42 → 85.23 | 58.20 → 56.78 | 1.02 [1.00–1.04] | 110.78 → 108.54 | 327.27 → 318.94 | 20.27 → 16.29 |
| `b48e1f4` | `1024/1` | 46.80 → 41.64 | 1.12 [1.10–1.15] | 87.32 → 84.49 | 61.61 → 58.07 | 1.06 [1.04–1.08] | 111.67 → 107.59 | 313.99 → 316.77 | 74.26 → 58.27 |
| `b48e1f4` | `8192/1` | 124.37 → 85.63 | 1.45 [1.44–1.47] | 189.78 → 146.36 | 158.88 → 121.76 | 1.30 [1.29–1.32] | 236.69 → 192.43 | 1035.85 → 984.44 | 578.29 → 450.29 |
| `b48e1f4` | `8193/1` | 123.05 → 85.97 | 1.43 [1.42–1.44] | 185.40 → 147.32 | 157.18 → 122.34 | 1.28 [1.28–1.30] | 231.26 → 202.85 | 1001.70 → 952.39 | 578.36 → 498.44 |
| `b48e1f4` | `65536/1` | 432.39 → 151.00 | 2.87 [2.77–2.95] | 619.72 → 296.17 | 592.92 → 318.02 | 1.86 [1.85–1.88] | 819.73 → 477.12 | 3523.69 → 2417.28 | 4610.35 → 3906.41 |
| `b48e1f4` | `65536/256` | 339.04 → 145.71 | 2.33 [2.23–2.39] | 555.01 → 282.51 | 377.21 → 177.28 | 2.13 [2.01–2.31] | 644.89 → 339.17 | 2596.33 → 1787.74 | 3080.31 → 2056.35 |
| `b48e1f4` | `65536/0` | 311.91 → 149.36 | 2.09 [1.97–2.19] | 474.53 → 323.93 | 345.16 → 185.75 | 1.86 [1.72–1.97] | 524.37 → 396.36 | 2333.35 → 1748.62 | 3074.35 → 2050.35 |
| `fbfa5b0` | `1/1` | 51.80 → 43.97 | 1.18 [1.12–1.22] | 100.28 → 93.12 | 68.49 → 58.41 | 1.17 [1.11–1.22] | 128.94 → 119.44 | 473.81 → 315.55 | 9.02 → 2.31 |
| `fbfa5b0` | `256/1` | 51.60 → 42.90 | 1.20 [1.19–1.21] | 101.43 → 99.05 | 67.80 → 58.04 | 1.17 [1.13–1.19] | 130.85 → 134.21 | 526.16 → 311.67 | 42.87 → 16.28 |
| `fbfa5b0` | `1024/1` | 51.14 → 41.82 | 1.22 [1.21–1.24] | 98.74 → 85.66 | 74.17 → 58.32 | 1.27 [1.26–1.29] | 129.29 → 109.02 | 545.16 → 315.10 | 144.82 → 58.26 |
| `fbfa5b0` | `8192/1` | 148.27 → 85.25 | 1.74 [1.72–1.76] | 246.20 → 147.27 | 240.73 → 121.11 | 1.99 [1.98–2.00] | 340.17 → 197.52 | 1844.15 → 934.41 | 1096.90 → 450.30 |
| `fbfa5b0` | `8193/1` | 148.96 → 84.44 | 1.76 [1.73–1.80] | 238.85 → 141.40 | 241.15 → 120.42 | 2.00 [1.98–2.02] | 332.99 → 188.15 | 1846.15 → 947.08 | 1097.04 → 498.44 |
| `fbfa5b0` | `65536/1` | 546.65 → 151.20 | 3.62 [3.37–3.77] | 831.22 → 308.88 | 1121.59 → 317.33 | 3.54 [3.44–3.59] | 1390.85 → 454.88 | 10356.26 → 2343.78 | 8712.99 → 3906.43 |
| `fbfa5b0` | `65536/256` | 487.13 → 144.43 | 3.37 [3.30–3.44] | 771.37 → 282.97 | 547.12 → 173.68 | 3.15 [3.14–3.16] | 858.85 → 357.11 | 8482.12 → 1737.40 | 7183.02 → 2056.35 |
| `fbfa5b0` | `65536/0` | 477.77 → 141.75 | 3.37 [3.35–3.41] | 808.17 → 282.49 | 539.75 → 175.33 | 3.08 [3.07–3.08] | 863.04 → 341.64 | 8438.35 → 1705.09 | 7176.96 → 2050.31 |

At 65536 callbacks with actions the incremental change brings mean ACK time from 432.39 to 151.00 µs. The replacement follows in 318.02 µs from the same start, down from 592.92 µs. With only one callback, the replacement mean instead rises from 57.21 to 57.97 µs. Against `fbfa5b0` the 65536-action replacement is 3.54× faster and the 256-action replacement is 1.17× faster. At 256 the latter comparison has a higher reply P99, 130.85 to 134.21 µs. The worker still has to run every synthetic action before the echo.

**Callback burst**. Each fresh JVM uses one submitting thread and one session. It registers a full set of callbacks, waits for the last registration, calls `interrupt()`, submits one replacement and waits for the exact output. Every callback remains externally reachable through that output. The probe checks all cancellation results, release order, the rejection of late output and conservation of accepted work. The table separates caller return, entry to the reset hook after releases, and receipt of the replacement. All three start just before the interrupt. The hook can run before the caller returns. There are no capacity waiters. The interrupted backlog of queued frames is a [different test](#resetting-a-full-session-queue).

Both the incremental ([Java 17](../reports/performance-audit/group-release-2027-01-02/java17.json), [Java 21](../reports/performance-audit/group-release-2027-01-02/java21.json), [Java 25](../reports/performance-audit/group-release-2027-01-02/java25.json)) and original ([Java 17](../reports/performance-audit/group-release-2027-01-02/original17.json), [Java 21](../reports/performance-audit/group-release-2027-01-02/original21.json), [Java 25](../reports/performance-audit/group-release-2027-01-02/original25.json)) comparisons cover 13 cases per runtime and 468 JVMs each. Each case runs three ABBA blocks, reversing the order of cases in the middle block. The probe JAR checks the loaded kernel and probe hashes. Times in µs are means of six process medians per side. A/B gives mean and range across the three paired ratios. The archives also contain per-process P99s. Warmup/count refer to full cycles. At 36 measured cycles the reported P99 is the slowest observation. The selection below includes every action density at 65536 callbacks.

| A | JDK | Live | Actions | Warmup/count | Caller | Caller A/B | Reset hook | Reply | Reply A/B |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `b48e1f4` | 17 | 1 | 1 | 2048/4096 | 1.16 → 1.08 | 1.07× [1.06–1.08] | 3.94 → 3.85 | 7.79 → 7.73 | 1.01× [0.99–1.02] |
| `b48e1f4` | 17 | 256 | 256 | 2048/4096 | 1.83 → 0.70 | 2.62× [2.51–2.75] | 5.92 → 2.97 | 8.56 → 5.60 | 1.54× [1.40–1.72] |
| `b48e1f4` | 17 | 8192 | 8192 | 128/512 | 39.73 → 1.09 | 36.44× [36.12–36.84] | 64.96 → 27.58 | 68.00 → 31.03 | 2.19× [2.18–2.21] |
| `b48e1f4` | 17 | 8193 | 8193 | 128/512 | 39.58 → 1.12 | 35.42× [34.56–36.67] | 64.78 → 27.71 | 67.90 → 31.19 | 2.18× [2.16–2.19] |
| `b48e1f4` | 17 | 65536 | 65536 | 32/128 | 316.81 → 2.24 | 141.78× [133.87–148.65] | 483.99 → 158.04 | 488.99 → 163.24 | 3.00× [2.93–3.05] |
| `b48e1f4` | 17 | 65536 | 256 | 32/128 | 202.70 → 2.10 | 96.43× [91.30–100.00] | 217.07 → 16.90 | 222.02 → 21.13 | 10.51× [10.32–10.68] |
| `b48e1f4` | 17 | 65536 | 0 | 32/128 | 188.49 → 2.17 | 87.23× [81.79–93.28] | 193.35 → 5.44 | 197.56 → 10.27 | 19.25× [18.73–19.88] |
| `b48e1f4` | 17 | 1000000 | 1000000 | 12/36 | 4972.33 → 7.42 | 671.06× [635.82–692.08] | 7384.44 → 2269.01 | 7409.06 → 2291.83 | 3.23× [3.21–3.26] |
| `b48e1f4` | 21 | 256 | 256 | 2048/4096 | 2.11 → 0.90 | 2.34× [2.30–2.39] | 6.14 → 5.38 | 9.79 → 9.21 | 1.06× [1.04–1.10] |
| `b48e1f4` | 21 | 65536 | 65536 | 32/128 | 293.77 → 3.15 | 93.24× [86.38–97.10] | 447.72 → 160.83 | 454.74 → 168.28 | 2.70× [2.57–2.77] |
| `b48e1f4` | 21 | 65536 | 256 | 32/128 | 200.48 → 3.04 | 65.96× [62.09–68.66] | 214.88 → 18.26 | 220.60 → 24.33 | 9.07× [8.97–9.23] |
| `b48e1f4` | 21 | 65536 | 0 | 32/128 | 196.22 → 3.07 | 63.99× [58.15–72.00] | 200.79 → 7.53 | 205.99 → 14.10 | 14.61× [13.16–16.18] |
| `b48e1f4` | 21 | 1000000 | 1000000 | 12/36 | 5144.81 → 7.70 | 668.33× [652.86–681.62] | 7491.81 → 2267.80 | 7518.17 → 2291.67 | 3.28× [3.26–3.30] |
| `b48e1f4` | 25 | 256 | 256 | 2048/4096 | 2.19 → 0.91 | 2.42× [2.24–2.61] | 6.39 → 5.42 | 10.51 → 9.42 | 1.12× [1.11–1.12] |
| `b48e1f4` | 25 | 65536 | 65536 | 32/128 | 291.88 → 3.19 | 91.39× [90.01–93.19] | 444.40 → 159.01 | 451.63 → 166.59 | 2.71× [2.68–2.73] |
| `b48e1f4` | 25 | 65536 | 256 | 32/128 | 260.74 → 3.31 | 79.13× [73.55–85.06] | 276.56 → 19.08 | 283.31 → 25.70 | 11.07× [10.19–11.90] |
| `b48e1f4` | 25 | 65536 | 0 | 32/128 | 252.17 → 3.10 | 81.47× [80.04–84.29] | 257.10 → 7.47 | 262.85 → 13.51 | 19.49× [18.49–20.15] |
| `b48e1f4` | 25 | 1000000 | 1000000 | 12/36 | 4701.28 → 7.88 | 598.94× [549.50–643.57] | 6934.03 → 2276.74 | 6963.08 → 2302.12 | 3.02× [3.01–3.06] |
| `fbfa5b0` | 17 | 1 | 1 | 2048/4096 | 1.44 → 1.09 | 1.32× [1.28–1.35] | 4.00 → 3.85 | 9.10 → 7.81 | 1.16× [1.13–1.19] |
| `fbfa5b0` | 17 | 256 | 256 | 2048/4096 | 2.44 → 0.72 | 3.42× [3.33–3.49] | 8.35 → 3.08 | 11.57 → 5.60 | 2.07× [1.90–2.21] |
| `fbfa5b0` | 17 | 8192 | 8192 | 128/512 | 46.99 → 1.08 | 43.40× [42.38–45.07] | 126.65 → 27.64 | 130.70 → 31.12 | 4.20× [4.16–4.23] |
| `fbfa5b0` | 17 | 8193 | 8193 | 128/512 | 47.00 → 1.13 | 41.52× [41.05–41.94] | 126.45 → 27.87 | 130.51 → 31.43 | 4.15× [4.15–4.16] |
| `fbfa5b0` | 17 | 65536 | 65536 | 32/128 | 362.12 → 2.22 | 163.12× [155.62–168.95] | 928.57 → 157.88 | 937.89 → 163.38 | 5.74× [5.73–5.75] |
| `fbfa5b0` | 17 | 65536 | 256 | 32/128 | 304.44 → 2.09 | 145.68× [143.49–148.80] | 324.26 → 16.86 | 331.35 → 21.14 | 15.68× [15.54–15.84] |
| `fbfa5b0` | 17 | 65536 | 0 | 32/128 | 300.08 → 2.08 | 144.07× [140.99–145.96] | 305.27 → 5.34 | 312.12 → 9.96 | 31.35× [30.88–31.59] |
| `fbfa5b0` | 17 | 1000000 | 1000000 | 12/36 | 7981.97 → 8.05 | 992.07× [971.62–1008.05] | 17319.74 → 2322.23 | 17360.90 → 2347.47 | 7.40× [7.22–7.51] |
| `fbfa5b0` | 21 | 256 | 256 | 2048/4096 | 2.58 → 0.92 | 2.81× [2.67–2.98] | 8.99 → 5.81 | 13.07 → 9.57 | 1.37× [1.33–1.43] |
| `fbfa5b0` | 21 | 65536 | 65536 | 32/128 | 359.62 → 3.24 | 111.13× [105.49–117.84] | 935.84 → 161.31 | 949.59 → 168.78 | 5.63× [5.60–5.67] |
| `fbfa5b0` | 21 | 65536 | 256 | 32/128 | 235.28 → 3.10 | 75.79× [73.27–77.43] | 246.30 → 18.17 | 256.62 → 24.21 | 10.60× [10.29–10.81] |
| `fbfa5b0` | 21 | 65536 | 0 | 32/128 | 235.24 → 3.02 | 78.01× [75.41–82.89] | 242.78 → 7.38 | 253.61 → 13.40 | 19.02× [17.71–20.99] |
| `fbfa5b0` | 21 | 1000000 | 1000000 | 12/36 | 7819.87 → 7.60 | 1030.91× [971.62–1095.40] | 17028.26 → 2261.97 | 17076.21 → 2286.65 | 7.47× [7.36–7.67] |
| `fbfa5b0` | 25 | 256 | 256 | 2048/4096 | 3.03 → 0.86 | 3.53× [3.27–3.66] | 9.06 → 5.38 | 13.71 → 9.40 | 1.46× [1.45–1.47] |
| `fbfa5b0` | 25 | 65536 | 65536 | 32/128 | 392.70 → 3.26 | 120.66× [116.42–123.87] | 981.72 → 161.74 | 994.37 → 169.90 | 5.85× [5.72–6.01] |
| `fbfa5b0` | 25 | 65536 | 256 | 32/128 | 357.98 → 3.24 | 110.53× [107.03–116.33] | 369.46 → 18.88 | 380.78 → 25.15 | 15.14× [14.92–15.48] |
| `fbfa5b0` | 25 | 65536 | 0 | 32/128 | 359.74 → 3.34 | 107.76× [104.58–111.26] | 366.99 → 8.35 | 377.76 → 14.75 | 25.80× [22.81–27.30] |
| `fbfa5b0` | 25 | 1000000 | 1000000 | 12/36 | 8429.12 → 8.57 | 992.91× [865.85–1066.12] | 17836.09 → 2281.85 | 17899.81 → 2306.09 | 7.76× [7.60–7.92] |

The kernel runs use Homebrew 17.0.21.1 and 21.0.13.1 and Temurin 25.0.5.1. With an action for each of one million live callbacks, the incremental caller speedups reach 671.06×, 668.33× and 598.94× in JDK order. The replacement arrives 3.23×, 3.28× and 3.02× faster. The workload still matters after invalidation. With 65536 live callbacks on Java 17, the replacement takes 10.27 µs with no actions, 21.13 µs with 256 and 163.24 µs with all 65536. An application action that blocks can still dominate recovery.

**Normal completion during a burst**. In the rows with one fewer action a callback in the middle completes before interruption. Its action must disappear, other actions must stay ordered and the completed callback must still report normal completion after reset. Values are means of process P99s in µs. Rows with a full action count are controls.

| A | JDK | Registered | Actions | Complete P99 | Caller P99 | Reset P99 | Reply P99 | Cycle P99 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `b48e1f4` | 17 | 65536 | 65536 | — | 358.65 → 10.67 | 552.53 → 236.60 | 566.23 → 258.67 | 15688.63 → 9137.47 |
| `b48e1f4` | 17 | 256 | 255 | 0.22 → 0.56 | 5.17 → 3.93 | 10.42 → 12.53 | 17.59 → 20.79 | 61.87 → 73.97 |
| `b48e1f4` | 17 | 65536 | 65535 | 14.78 → 15.87 | 443.48 → 8.10 | 703.15 → 256.19 | 720.67 → 267.53 | 15925.94 → 9154.47 |
| `b48e1f4` | 17 | 1000000 | 999999 | 6.88 → 30.48 | 5395.44 → 16.26 | 8413.34 → 3512.19 | 8447.05 → 3540.01 | 262591.88 → 166997.42 |
| `b48e1f4` | 21 | 65536 | 65536 | — | 354.65 → 19.85 | 545.77 → 197.23 | 563.38 → 209.37 | 10253.19 → 7572.95 |
| `b48e1f4` | 21 | 256 | 255 | 0.37 → 0.79 | 6.47 → 5.08 | 14.11 → 14.59 | 22.52 → 24.01 | 75.81 → 89.42 |
| `b48e1f4` | 21 | 65536 | 65535 | 5.20 → 15.24 | 361.14 → 15.10 | 542.57 → 221.45 | 554.66 → 232.83 | 10267.89 → 6661.79 |
| `b48e1f4` | 21 | 1000000 | 999999 | 4.40 → 56.44 | 5584.59 → 18.05 | 8280.17 → 2893.20 | 8315.19 → 2918.70 | 230094.45 → 122429.92 |
| `b48e1f4` | 25 | 65536 | 65536 | — | 386.71 → 12.81 | 555.94 → 195.36 | 565.67 → 205.88 | 11408.90 → 7518.02 |
| `b48e1f4` | 25 | 256 | 255 | 0.29 → 0.68 | 5.59 → 4.57 | 13.38 → 13.55 | 23.38 → 23.90 | 85.62 → 79.28 |
| `b48e1f4` | 25 | 65536 | 65535 | 5.51 → 15.51 | 390.48 → 12.04 | 553.68 → 224.73 | 564.84 → 238.63 | 12872.25 → 7859.94 |
| `b48e1f4` | 25 | 1000000 | 999999 | 6.38 → 32.79 | 5307.57 → 15.01 | 8050.76 → 2956.96 | 8088.97 → 2980.31 | 228873.44 → 131037.44 |
| `fbfa5b0` | 17 | 65536 | 65536 | — | 506.74 → 8.81 | 1151.83 → 201.28 | 1168.99 → 215.15 | 28046.38 → 8981.40 |
| `fbfa5b0` | 17 | 256 | 255 | 4.03 → 0.42 | 3.84 → 3.74 | 13.20 → 10.99 | 21.33 → 18.14 | 117.82 → 64.29 |
| `fbfa5b0` | 17 | 65536 | 65535 | 20.90 → 14.85 | 475.59 → 7.12 | 1054.72 → 235.55 | 1068.93 → 253.17 | 27444.03 → 9028.67 |
| `fbfa5b0` | 17 | 1000000 | 999999 | 41.43 → 28.70 | 9136.32 → 17.91 | 19376.19 → 3281.57 | 19413.24 → 3303.48 | 584055.41 → 153705.97 |
| `fbfa5b0` | 21 | 65536 | 65536 | — | 545.65 → 15.74 | 1132.27 → 208.99 | 1150.52 → 222.50 | 21454.86 → 7778.10 |
| `fbfa5b0` | 21 | 256 | 255 | 4.82 → 0.84 | 4.58 → 4.82 | 15.12 → 14.98 | 25.76 → 24.72 | 108.57 → 84.88 |
| `fbfa5b0` | 21 | 65536 | 65535 | 36.20 → 16.96 | 510.47 → 16.03 | 1088.23 → 217.81 | 1105.44 → 228.65 | 23439.19 → 6790.62 |
| `fbfa5b0` | 21 | 1000000 | 999999 | 1787.81 → 58.12 | 11146.53 → 17.03 | 21018.86 → 2940.94 | 21081.17 → 2970.08 | 494448.06 → 124336.90 |
| `fbfa5b0` | 25 | 65536 | 65536 | — | 625.88 → 17.35 | 1250.19 → 189.81 | 1266.28 → 202.67 | 27219.13 → 8335.28 |
| `fbfa5b0` | 25 | 256 | 255 | 4.63 → 0.55 | 6.68 → 4.32 | 15.74 → 13.26 | 27.49 → 23.39 | 128.32 → 77.88 |
| `fbfa5b0` | 25 | 65536 | 65535 | 18.54 → 13.61 | 615.94 → 12.38 | 1208.76 → 217.00 | 1229.18 → 230.18 | 26459.65 → 8334.55 |
| `fbfa5b0` | 25 | 1000000 | 999999 | 3162.00 → 38.54 | 12506.89 → 19.55 | 23421.80 → 6971.95 | 23482.91 → 6994.60 | 487739.67 → 128986.14 |

**Registration and recovery**. The full cycle includes submitting the entire burst and ends after delivery of the replacement. CPU and allocation also include verifying each retired handle and clearing the external references between cycles. CPU is process time per cycle, allocation is the JVM-wide byte counter per cycle.

| A | JDK | Live | Actions | Cycle µs | Cycle A/B | CPU µs | KiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `b48e1f4` | 17 | 256 | 256 | 36.81 → 31.02 | 1.19× [1.15–1.22] | 58.94 → 45.90 | 18.13 → 14.13 |
| `b48e1f4` | 17 | 65536 | 65536 | 13556.88 → 6471.34 | 2.10× [1.95–2.35] | 23492.12 → 9882.74 | 6221.64 → 4676.42 |
| `b48e1f4` | 17 | 65536 | 0 | 12915.01 → 5746.69 | 2.25× [2.13–2.31] | 23590.02 → 8873.93 | 4568.85 → 2783.42 |
| `b48e1f4` | 17 | 1000000 | 1000000 | 261387.50 → 116484.43 | 2.23× [1.90–2.84] | 466313.28 → 217671.31 | 78891.65 → 66727.84 |
| `b48e1f4` | 21 | 256 | 256 | 41.42 → 36.57 | 1.13× [1.10–1.15] | 89.14 → 81.29 | 18.32 → 14.18 |
| `b48e1f4` | 21 | 65536 | 65536 | 8305.26 → 5460.76 | 1.52× [1.34–1.63] | 13074.47 → 9188.25 | 5581.98 → 4456.03 |
| `b48e1f4` | 21 | 1000000 | 1000000 | 173318.53 → 96349.74 | 1.80× [1.60–2.13] | 295085.94 → 200165.81 | 79955.40 → 64754.18 |
| `b48e1f4` | 25 | 256 | 256 | 39.95 → 37.08 | 1.08× [1.07–1.10] | 73.28 → 72.61 | 18.21 → 14.20 |
| `b48e1f4` | 25 | 65536 | 65536 | 8939.85 → 5634.79 | 1.59× [1.53–1.66] | 14402.12 → 9996.25 | 5660.76 → 4463.81 |
| `b48e1f4` | 25 | 1000000 | 1000000 | 192369.87 → 101623.15 | 1.90× [1.72–2.11] | 351795.79 → 212866.60 | 83257.77 → 64681.80 |
| `fbfa5b0` | 17 | 256 | 256 | 71.16 → 31.79 | 2.24× [2.19–2.28] | 143.68 → 59.20 | 54.62 → 14.13 |
| `fbfa5b0` | 17 | 65536 | 65536 | 23561.22 → 6516.96 | 3.62× [3.55–3.66] | 39696.24 → 9919.05 | 11374.61 → 4653.93 |
| `fbfa5b0` | 17 | 65536 | 0 | 21337.24 → 5954.81 | 3.58× [3.48–3.72] | 35672.41 → 9123.32 | 9772.37 → 2791.15 |
| `fbfa5b0` | 17 | 1000000 | 1000000 | 533623.35 → 176042.67 | 3.04× [2.93–3.19] | 1533788.66 → 311914.08 | 170151.76 → 68261.93 |
| `fbfa5b0` | 21 | 256 | 256 | 69.71 → 36.56 | 1.91× [1.88–1.95] | 108.97 → 92.75 | 49.47 → 14.17 |
| `fbfa5b0` | 21 | 65536 | 65536 | 16833.39 → 5529.47 | 3.04× [2.94–3.17] | 23408.24 → 9584.42 | 13117.29 → 4458.49 |
| `fbfa5b0` | 21 | 1000000 | 1000000 | 422978.47 → 96626.65 | 4.38× [4.35–4.43] | 995635.44 → 203096.96 | 176727.21 → 64831.62 |
| `fbfa5b0` | 25 | 256 | 256 | 69.56 → 37.34 | 1.86× [1.84–1.89] | 109.99 → 67.48 | 53.51 → 14.20 |
| `fbfa5b0` | 25 | 65536 | 65536 | 18645.59 → 5777.98 | 3.23× [3.01–3.43] | 28937.52 → 10227.92 | 11398.86 → 4464.79 |
| `fbfa5b0` | 25 | 1000000 | 1000000 | 421395.68 → 103995.95 | 4.06× [3.87–4.19] | 939350.43 → 223981.18 | 168328.73 → 64659.05 |

Including registration, the million-action cycle improves 1.80–2.23× against the previous revision and 3.04–4.38× against `fbfa5b0`. At 256 actions the respective ranges are 1.08–1.19× and 1.86–2.24×. Work in the scheduler varies. Java 17 measured the same B cycle at 116.48 and 176.04 ms in the two million-action series. Compare within a block. The time to complete a single middle callback in that burst increases from 2.10 to 8.39 µs on Java 17, 0.81 to 7.01 µs on Java 21 and 0.60 to 7.31 µs on Java 25 against the previous revision. At 256 registrations with one early completion, cycle P99 rises from 61.87 to 73.97 µs and 75.81 to 89.42 µs on the first two runtimes. Java 25 moves from 85.62 to 79.28 µs.

**Registration contention.** The [direct lock control](../reports/performance-audit/group-release-2027-01-02/unmodified-locking17.json) uses the same generation and action storage. B in the second comparison first tries the session lock when registering a handle. If the lock is busy the worker hints once with `Thread.yield()` and then acquires the same lock normally. Admission, reset and regular dispatch use the existing lock paths. Both variants publish the newest action without reacquiring that lock. With all actions pending, the direct lock version takes longer to register and recover in all three Java 17 blocks, with a cycle ratio of 0.87× [0.82–0.96]. The version with the hint improves 2.23× [1.90–2.84] against its own paired control. Both versions improve when one handle completes early. The scheduler may ignore a yield. Correctness is independent of this hint.

Each experiment uses `b48e1f4` as A. The table describes a million registrations with every action pending or one callback completed before interrupt. Scheduling varies between runs. For the first B, remove the `lockRegistration()` helper and its comment and restore the one call to `lock.lock()` before the Java 17 build. The control adds 156 fresh JVMs.

| Registration | Actions | A reply / cycle / CPU ms | B reply / cycle / CPU ms |
| --- | ---: | ---: | ---: |
| Original locking | 1000000 | 7.64 / 240.77 / 425.94 | 2.44 / 279.44 / 546.72 |
| Original locking | 999999 | 7.60 / 246.10 / 444.70 | 2.61 / 193.85 / 383.42 |
| Registration hint | 1000000 | 7.41 / 261.39 / 466.31 | 2.29 / 116.48 / 217.67 |
| Registration hint | 999999 | 7.40 / 202.07 / 351.59 | 2.55 / 133.64 / 256.67 |

**Small batches after longer warmup.** A separate series uses 16384 warmups and 32768 measurements in each of 144 additional JVMs, including 16 and 64 actions. The [Java 17](../reports/performance-audit/group-release-2027-01-02/short17.json), [Java 21](../reports/performance-audit/group-release-2027-01-02/short21.json), [Java 25](../reports/performance-audit/group-release-2027-01-02/short25.json) records use the same incremental pair, order and settings. All callbacks have an action and none completes early.

| JDK | Actions | Caller µs | Reply µs | Cycle µs | Cycle A/B | Cycle P99 µs | CPU µs | KiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 17 | 1 | 0.84 → 0.85 | 6.06 → 6.06 | 11.37 → 11.35 | 1.00× [1.00–1.01] | 22.01 → 23.35 | 16.69 → 17.00 | 0.18 → 0.17 |
| 17 | 16 | 0.78 → 0.72 | 6.00 → 6.16 | 13.41 → 12.68 | 1.06× [1.04–1.07] | 25.64 → 22.76 | 17.13 → 16.91 | 1.23 → 0.99 |
| 17 | 64 | 0.94 → 0.62 | 4.94 → 5.08 | 16.19 → 14.81 | 1.09× [1.08–1.10] | 30.57 → 30.80 | 21.16 → 19.75 | 4.61 → 3.62 |
| 17 | 256 | 1.71 → 0.59 | 8.37 → 6.59 | 36.37 → 32.95 | 1.10× [1.07–1.15] | 50.85 → 47.49 | 41.55 → 38.84 | 18.16 → 14.16 |
| 21 | 1 | 1.17 → 1.15 | 7.66 → 7.67 | 14.76 → 14.60 | 1.01× [0.99–1.03] | 25.74 → 27.34 | 20.31 → 20.68 | 0.23 → 0.22 |
| 21 | 16 | 0.83 → 0.96 | 6.74 → 7.35 | 14.85 → 15.08 | 0.98× [0.98–0.99] | 26.81 → 28.08 | 20.58 → 20.88 | 1.28 → 1.04 |
| 21 | 64 | 1.03 → 0.67 | 7.65 → 6.31 | 20.61 → 17.84 | 1.16× [1.14–1.18] | 34.14 → 34.58 | 26.26 → 26.01 | 4.66 → 3.66 |
| 21 | 256 | 1.81 → 0.66 | 8.93 → 6.95 | 40.25 → 34.11 | 1.18× [1.12–1.22] | 57.15 → 52.38 | 52.06 → 42.17 | 18.42 → 14.18 |
| 25 | 1 | 1.24 → 1.28 | 7.93 → 7.96 | 15.62 → 15.66 | 1.00× [0.99–1.00] | 25.10 → 25.89 | 20.31 → 20.43 | 0.24 → 0.23 |
| 25 | 16 | 0.83 → 0.72 | 8.18 → 8.04 | 17.27 → 16.66 | 1.04× [1.02–1.05] | 29.64 → 28.10 | 23.65 → 21.87 | 1.30 → 1.05 |
| 25 | 64 | 1.01 → 0.67 | 8.71 → 8.14 | 22.13 → 20.87 | 1.06× [1.04–1.08] | 33.97 → 32.74 | 29.52 → 26.19 | 4.67 → 3.68 |
| 25 | 256 | 2.03 → 0.66 | 9.88 → 8.91 | 39.33 → 36.46 | 1.08× [1.06–1.11] | 57.11 → 53.90 | 50.47 → 44.71 | 18.27 → 14.21 |

With 4096 measurements the Java 25 single-callback cycle rises from 21.90 to 23.05 µs. The longer series shows 15.62 to 15.66 µs on Java 25 and ratios of 1.00×, 1.01× and 1.00× in JDK order. Single-callback cycle P99 still increases on every JDK. Java 21 takes 14.85 to 15.08 µs at 16 callbacks. At 256 the longer runs improve median and P99 on all three JDKs.

**Hot paths**. [`group-cycle`](../reports/performance-audit/group-cycle-2027-01-02/paired.json) measures a full registration and cancellation cycle. [`group-retire`](../reports/performance-audit/group-retire-2027-01-02/paired.json) completes callbacks normally in a fixed shuffle or reverse order. [`group-emission`](../reports/performance-audit/group-emission-2027-01-02/paired.json) emits frames with and without cancellation checks. The 204 fresh Java 17 JVMs use one shared JMH 1.37 fixture with separate server JARs for `b48e1f4` and B. One caller, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The worker teardown iteration is archived separately where present. Each time is the mean and range of six fork means per side.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `0` | 6547.75 [6465.88–6631.01] | 6482.68 [6408.35–6519.20] | 1.01× [1.00–1.02] | 32.09 → 32.08 |
| `1` | 13162.48 [13025.34–13377.89] | 13245.18 [12963.01–13406.28] | 0.99× [0.99–1.00] | 128.17 → 136.17 |
| `4` | 12442.96 [12204.92–12600.06] | 12723.69 [12430.54–12994.20] | 0.98× [0.97–1.00] | 320.16 → 280.16 |
| `64` | 22494.26 [22373.96–22603.56] | 19458.41 [19114.27–19925.43] | 1.16× [1.14–1.16] | 4160.52 → 3160.48 |
| `512` | 99797.26 [97377.95–101634.31] | 83551.17 [81788.22–84897.33] | 1.19× [1.18–1.22] | 33839.14 → 24914.23 |
| `1024` | 197499.31 [194574.24–201233.21] | 160658.46 [156734.02–163955.38] | 1.23× [1.22–1.25] | 70538.14 → 50736.90 |
| `random-1` | 6321.17 [6132.23–6500.07] | 6319.76 [6193.46–6513.76] | 1.00× [0.99–1.02] | 80.08 → 64.08 |
| `random-64` | 16256.31 [16013.53–16491.90] | 16040.91 [15858.80–16319.58] | 1.01× [1.00–1.02] | 3104.37 → 2080.23 |
| `random-512` | 84491.26 [82712.52–86249.02] | 82931.08 [81812.52–83862.95] | 1.02× [1.02–1.02] | 24641.61 → 16421.96 |
| `reverse-512` | 83417.21 [82774.05–83841.29] | 77534.49 [75513.64–79195.82] | 1.08× [1.07–1.08] | 24650.85 → 16426.14 |
| `checked-worker-1` | 6259.84 [6147.14–6329.49] | 6220.70 [6172.52–6252.79] | 1.01× [1.00–1.01] | 96.08 → 76.08 |
| `checked-worker-16` | 6390.16 [6314.07–6443.62] | 6403.23 [6332.60–6481.99] | 1.00× [0.99–1.01] | 100.08 → 88.08 |
| `checked-worker-512` | 31507.13 [31171.08–32239.78] | 31356.33 [31235.43–31591.75] | 1.00× [1.00–1.01] | 100.38 → 88.38 |
| `checked-callback-1` | 12754.19 [12625.27–12902.55] | 12738.68 [12624.50–12858.68] | 1.00× [1.00–1.01] | 116.16 → 96.24 |
| `checked-callback-512` | 44003.51 [42633.92–44609.74] | 44015.39 [42395.51–45559.75] | 1.00× [0.97–1.03] | 927.60 → 978.60 |
| `worker-512` | 31544.80 [31282.25–31943.86] | 31512.41 [31270.10–31739.97] | 1.00× [0.99–1.01] | 104.38 → 88.38 |
| `callback-512` | 45440.56 [42883.71–46743.15] | 43954.02 [42585.29–46537.06] | 1.03× [1.02–1.06] | 1102.25 → 1025.22 |

At 1024 callbacks the measured cycle improves 1.23×. At four it takes 2% longer. A one-action reset adds 8 B/op. Normal completion of 512 shuffled callbacks uses 16421.96 instead of 24641.61 B/op and improves 1.02×. The reverse order improves 1.08×. At 512 cancellation-checked external emissions the timing range straddles parity and allocation rises from 927.60 to 978.60 B/op. The latter includes contention and handoff costs. These are complete probe operations.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `1024` | A | `Unsafe.getAndBitwiseAndInt` (26) | `PipelineSession$Handle` | 7 | 8.34 |
| `1024` | B | `AbstractQueuedSynchronizer.acquire` (33) | `PipelineSession$Handle` | 6 | 7.36 |
| `random-512` | A | `LockSupport.unpark` (37) | `PipelineSession$Handle` | 6 | 7.03 |
| `random-512` | B | `LockSupport.unpark` (36) | `PipelineSession$Handle` | 4 | 5.28 |
| `checked-callback-512` | A | `AbstractQueuedSynchronizer.acquire` (48) | `AbstractQueuedSynchronizer$ExclusiveNode` | 2 | 3.43 |
| `checked-callback-512` | B | `LockSupport.unpark` (30) | `AbstractQueuedSynchronizer$ExclusiveNode` | 2 | 3.28 |

Two other pairs of recordings cover full JVM runs for 65536 callbacks. The kernel run includes one early completion, 32 warmups and 128 measured cycles. The socket run covers all actions with 48 warmups and 192 measured exchanges. Both use the incremental pair. The last four rows are two pairs with one completion during a million registrations, first with direct locking and then with the registration hint. Each includes 12 warmups and 36 measured cycles.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `65536-1-32768` | A | `CancellationBurstProbe.run` (30) | `PipelineSession$Handle` | 4 | 7.06 |
| `65536-1-32768` | B | `CancellationBurstProbe.run` (16) | `PipelineSession$Handle` | 4 | 7.45 |
| `65536-1` | A | `CallbackReset$1.processAsync` (23) | `PipelineSession$Handle` | 6 | 54.29 |
| `65536-1` | B | `CallbackReset$1.processAsync` (20) | `PipelineSession$Handle` | 5 | 9.50 |
| `1000000-1-500000` | A | `Unsafe.getAndBitwiseAndInt` (164) | `PipelineSession$Handle` | 25 | 172.03 |
| `1000000-1-500000` | B | `AbstractQueuedSynchronizer.acquire` (83) | `PipelineSession$Handle` | 26 | 298.03 |
| `1000000-1-500000` | A | `Unsafe.getAndBitwiseAndInt` (144) | `PipelineSession$Handle` | 25 | 176.80 |
| `1000000-1-500000` | B | `AbstractQueuedSynchronizer.acquire` (80) | `CancellationBurstProbe$$Lambda` | 30 | 327.11 |

Repeat the kernel commands with each named JDK on the path. Run the builds, socket and JMH commands with Java 17. Use new output files for each collection.

```sh
git worktree add --detach reports/local/group-base b48e1f4e45462fd157ed69482afc820bbd534746
git worktree add --detach reports/local/group-original fbfa5b05087ab76dcefd14d76c42aabc631a9540
for root in reports/local/group-base reports/local/group-original .; do
  (cd "$root" && ./mvnw -B -ntp -pl ominicat-server,ominicat-benchmarks -am -DskipTests clean package)
done
for name in group-cycle group-retire group-emission; do
  python3 scripts/paired_workload.py "reports/local/$name.json" --base reports/local/group-base --collect "$name"
  python3 scripts/paired_workload.py "reports/performance-audit/$name-2027-01-02/paired.json"
done
python3 scripts/paired_transport.py reports/local/callback-reset.json --base reports/local/group-base --collect callback-reset
python3 scripts/paired_transport.py reports/local/callback-base.json --base reports/local/group-original --collect callback-base
python3 scripts/paired_transport.py reports/performance-audit/callback-reset-2027-01-02/paired.json
python3 scripts/paired_transport.py reports/performance-audit/callback-base-2027-01-02/paired.json
v=17
python3 scripts/session_cancellations.py "reports/local/group-$v.json" --java "$v" --collect reports/local/group-base
python3 scripts/session_cancellations.py "reports/local/original-$v.json" --java "$v" --collect reports/local/group-original --initial
python3 scripts/session_cancellations.py "reports/performance-audit/group-release-2027-01-02/java$v.json" --java "$v"
python3 scripts/session_cancellations.py "reports/performance-audit/group-release-2027-01-02/original$v.json" --java "$v" --initial
PYTHONPATH=scripts python3 - "$v" <<'PY'
import json, sys
from pathlib import Path
import session_cancellations as trial
v = int(sys.argv[1])
cases = [[n, 1, -1, 16384, 32768] for n in (1, 16, 64, 256)]
report = trial.collect(Path('reports/local/group-base'), v, cases=cases, entry=trial.ENTRY,
                       columns=trial.COLUMNS, identify=trial.fingerprints)
with Path(f'reports/local/group-short{v}.json').open('x') as out:
    json.dump(report, out, allow_nan=False)
PY
```

## Reusing callback slots in registration order

In the [previous comparison](#cancelling-a-generation-of-callbacks), any completion except the last registration could allocate an index page. At a configured limit of 1000000, even a table with just two stored actions could keep the page after the batch ended. A session can also have a newer action awaiting transfer. The counterexample completes the oldest callback before the newest. A test for that allocation fails on `6316a82`.

A fresh table keeps the first and last occupied slots and the next unused slot in a ring. Removing either endpoint needs no order index. A single interior completion leaves a slot that the worker skips in one step. Even the transfer of the newest pending action can use a spare position after that gap. A further removal, reusing the gap or growing across the wrap records the affected links before slot numbers could change. A linked table at or below 8192 slots keeps its index pages for reuse. For arbitrary ordering, each touched slot stores its previous and next indices in adjacent integers.

**Storage and session costs.** [`action-slots`](../reports/performance-audit/action-slots-2027-01-02/paired.json) creates a table per operation through cached method handles. Two actions use a limit of 1000000 in `fifo-2-wide`. Other cases fill to the declared count. The rolling case replaces half the actions and drains across the wrap. The middle case completes just one action before cancellation. The probe checks the exact remaining order with distinct preallocated actions. [`action-retire`](../reports/performance-audit/action-retire-2027-01-02/paired.json) reuses a session, submits and completes each full batch, and checks late emission and terminal metrics. Both paths include the indicated order controls. The latter also includes the worker and scheduling.

Measurements use an Apple M2 Pro, macOS 26.3 arm64, fixed 512 MiB heap. JMH 1.37 runs 264 fresh Homebrew Java 17.0.21.1 JVMs against the two server JARs, with one caller, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement. Worker teardown samples are separate. The socket and JMH order is ABBA, BAAB, ABBA. A/B gives the mean and range of three block ratios. The time columns show the mean and range of six fork means per side. Each archive records source and artifact hashes.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `fifo-2-wide` | 528.09 [525.65–531.99] | 25.71 [25.48–25.91] | 20.54× [20.43–20.66] | 12304.01 → 128.00 |
| `fifo-256` | 2694.64 [2685.95–2701.60] | 2269.65 [2265.25–2274.05] | 1.19× [1.19–1.19] | 4240.03 → 2112.03 |
| `fifo-65536` | 667127.13 [665019.89–670135.95] | 563637.38 [560401.67–572711.84] | 1.18× [1.18–1.19] | 1052631.87 → 524486.64 |
| `rolling-256` | 5121.59 [4955.15–5271.99] | 3380.88 [3360.95–3394.77] | 1.51× [1.47–1.56] | 4240.06 → 2112.04 |
| `rolling-65536` | 1220073.24 [1215208.86–1226502.60] | 840327.19 [834310.56–846188.54] | 1.45× [1.45–1.46] | 796950.33 → 524489.85 |
| `reverse-65536` | 551919.61 [550085.07–554157.30] | 573011.89 [569746.35–577760.33] | 0.96× [0.96–0.97] | 524486.52 → 524486.76 |
| `middle-256` | 2615.91 [2576.65–2650.01] | 2356.66 [2339.67–2383.69] | 1.11× [1.10–1.12] | 4240.03 → 2112.03 |
| `middle-65536` | 601362.96 [599346.51–603748.53] | 585860.04 [583500.86–590144.20] | 1.03× [1.02–1.03] | 541255.08 → 524486.89 |
| `middle-1000000` | 10057823.20 [9977032.92–10188989.01] | 9781209.88 [9712970.43–9961540.62] | 1.03× [1.02–1.04] | 8206853.11 → 8194674.01 |
| `random-65536` | 1715939.58 [1698497.63–1770481.80] | 1361732.47 [1312408.64–1568690.62] | 1.26× [1.18–1.31] | 1052644.12 → 1050079.98 |
| `cancel-65536` | 571650.70 [569896.80–575212.50] | 573221.75 [571937.14–576039.89] | 1.00× [0.99–1.00] | 524486.75 → 524486.74 |
| `fifo-2` | 6091.97 [5903.22–6304.40] | 6034.92 [5790.18–6182.10] | 1.01× [0.99–1.04] | 96.08 → 96.08 |
| `fifo-3` | 5999.83 [5706.05–6178.63] | 6193.57 [6081.99–6333.08] | 0.97× [0.93–0.99] | 128.08 → 128.08 |
| `fifo-256` | 42761.74 [42137.36–43518.92] | 41782.77 [41016.33–42557.22] | 1.02× [1.01–1.04] | 8231.01 → 8231.57 |
| `fifo-8192` | 1445561.64 [1386203.18–1558337.39] | 1396133.85 [1341220.46–1425825.41] | 1.04× [1.01–1.06] | 292012.69 → 292767.39 |
| `fifo-8193` | 1438732.26 [1422684.12–1472209.95] | 1361294.54 [1317264.61–1384809.70] | 1.06× [1.05–1.06] | 290825.19 → 290204.76 |
| `fifo-8194` | 1402986.29 [1362436.63–1484199.00] | 1349949.86 [1285831.63–1387426.80] | 1.04× [1.03–1.05] | 406917.66 → 342531.47 |
| `fifo-65536` | 11041182.19 [10712181.60–11352461.89] | 10865547.23 [10437483.03–11237142.58] | 1.02× [0.98–1.04] | 3242639.29 → 2699852.50 |
| `random-512` | 82350.74 [80594.10–86938.47] | 81414.96 [80262.25–81963.76] | 1.01× [0.99–1.03] | 16429.35 → 16424.93 |
| `reverse-512` | 76811.55 [75318.03–79546.84] | 77404.44 [76472.92–78517.16] | 0.99× [0.98–1.02] | 16428.40 → 16426.94 |
| `random-65536` | 12748452.35 [11897931.95–13528142.12] | 12577086.83 [11729051.77–12985670.79] | 1.01× [0.96–1.06] | 3224250.82 → 3223816.07 |
| `reverse-65536` | 11073689.61 [10663210.27–11321145.60] | 10989200.17 [10571251.33–11811578.22] | 1.01× [0.99–1.03] | 2692359.97 → 2705729.32 |

For two actions in a fresh table with room for 1000000, allocation fell from 12304 to 128 B and time from 528 to 26 ns. The large allowance used to determine the directory size even though only one page was touched. The 65536-entry storage cases measured 1.45× with replacement and 1.26× with random completion. Reverse removal was 3.8% slower. Cancelling the full table without early completions was flat.

The complete session adds scheduling and synchronization. At 65536 FIFO completions the gain in time was uncertain at 1.02× [0.98–1.04], while allocation fell 16.7%. Three FIFO callbacks took 6.00 → 6.19 µs. A pending latest action explains the boundary at 8194 callbacks. Only the preceding 8193 then occupy the table, enough to exceed the 8192-slot retention limit. Smaller batches can reuse the same arrays across operations.

**[WebSocket](../reports/performance-audit/action-recovery-2027-01-02/paired.json) control.** In 84 fresh Java 17 processes a local stage registers every action. Rolling trials complete the oldest half and register their replacements before the interrupt. Both cases check acknowledgement, ordered release, fresh reply, stale emission rejection, normal closure and resource cleanup. Times start after registration. CPU and KiB include preparation and both peers. Up to 256 actions, 1024 warmups precede 4096 measurements. At 8192 and 8193 the counts are 256 and 1024, at 65536 they are 48 and 192. Each cell averages six process means or P99s per side.

| Case | ACK µs | ACK P99 µs | Reply µs | Reply P99 µs | CPU µs | KiB | Reply A/B |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1-1 | 45.66 → 45.62 | 96.94 → 87.83 | 60.44 → 58.86 | 130.15 → 112.88 | 292.58 → 277.02 | 2.33 → 2.34 | 1.03× [1.00, 1.08] |
| 256-1 | 45.60 → 46.40 | 81.74 → 82.97 | 58.04 → 58.59 | 107.58 → 109.16 | 237.86 → 242.06 | 16.31 → 16.30 | 0.99× [0.98, 1.01] |
| 256-1-rolling | 45.34 → 44.47 | 84.34 → 84.29 | 60.24 → 57.82 | 110.08 → 109.83 | 268.99 → 276.85 | 23.30 → 23.30 | 1.04× [1.03, 1.06] |
| 8192-1-rolling | 81.25 → 83.03 | 158.76 → 151.03 | 140.51 → 120.34 | 220.94 → 197.84 | 1171.88 → 1097.45 | 674.30 → 674.30 | 1.17× [1.10, 1.21] |
| 8193-1-rolling | 85.63 → 80.39 | 162.15 → 149.28 | 136.02 → 117.41 | 223.59 → 202.56 | 1054.82 → 1017.51 | 770.82 → 722.44 | 1.16× [1.13, 1.20] |
| 65536-1 | 145.43 → 144.55 | 278.17 → 275.80 | 329.66 → 330.52 | 480.10 → 467.42 | 2473.36 → 2411.81 | 3906.43 → 3906.42 | 1.00× [0.98, 1.02] |
| 65536-1-rolling | 151.25 → 148.76 | 282.81 → 311.29 | 417.85 → 333.13 | 546.03 → 496.06 | 4050.39 → 3651.30 | 5964.49 → 5698.52 | 1.25× [1.24, 1.27] |

Across 176640 measured exchanges the two milestones behaved differently. Replacing half of 65536 callbacks reduced mean time to the fresh reply from 417.85 to 333.13 µs (1.25× [1.24–1.27]) and reply P99 from 546.03 to 496.06 µs. Its acknowledgement P99 went up from 282.81 to 311.29 µs. Without replacement, the same count was flat for mean reply latency. At 256 with replacement, the mean improved 4% and process CPU increased 2.9%.

**One early completion.** For the incremental comparison against `6316a82` ([Java 17](../reports/performance-audit/action-order-2027-01-02/java17.json), [Java 21](../reports/performance-audit/action-order-2027-01-02/java21.json), [Java 25](../reports/performance-audit/action-order-2027-01-02/java25.json)) and the original comparison against `fbfa5b0` ([Java 17](../reports/performance-audit/action-order-2027-01-02/original17.json), [Java 21](../reports/performance-audit/action-order-2027-01-02/original21.json), [Java 25](../reports/performance-audit/action-order-2027-01-02/original25.json)) each runtime runs 13 cases in three ABBA blocks, 936 fresh JVMs in all. Homebrew 17.0.21.1 and 21.0.13.1 and Temurin 25.0.5.1 repeat the [callback protocol](#cancelling-a-generation-of-callbacks) with its warmups and counts. The rows below use 2048/4096 at 1 or 256, 32/128 at 65536 and 12/36 at 1000000. Times in µs are averages of the six process medians or P99s. At 36 measurements P99 is the maximum. CPU and KiB are per cycle, including verification.

In the first table one callback in the middle completes normally before the interrupt. Completion measures just that call. Caller and reply are timed from just before interrupt. Cycle includes registration. The probe retains all handles until the replacement arrives and checks every cancellation status and action.

| JDK | Count | Complete | Complete P99 | Caller | Reply | Reply A/B | Reply P99 | Cycle | Cycle A/B | CPU | KiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 17 | 256 | 0.04 → 0.04 | 0.31 → 0.26 | 0.73 → 0.69 | 7.12 → 6.44 | 1.11× [1.00–1.19] | 17.51 → 16.69 | 34.60 → 33.12 | 1.05× [1.00–1.08] | 59.22 → 57.74 | 14.13 → 14.14 |
| 17 | 65536 | 2.50 → 0.49 | 14.87 → 9.81 | 1.94 → 2.05 | 182.24 → 164.26 | 1.11× [1.11–1.11] | 247.30 → 226.23 | 6464.16 → 6575.06 | 0.98× [0.93–1.04] | 9970.24 → 10078.10 | 4685.94 → 4664.95 |
| 17 | 1000000 | 8.67 → 3.30 | 31.79 → 33.37 | 6.87 → 7.37 | 2569.94 → 2320.49 | 1.11× [1.10–1.11] | 5144.73 → 3084.51 | 124446.99 → 106211.40 | 1.18× [1.04–1.41] | 275078.99 → 228841.20 | 68335.25 → 68015.24 |
| 21 | 256 | 0.06 → 0.04 | 0.78 → 0.70 | 0.87 → 0.90 | 10.03 → 9.36 | 1.07× [1.02–1.11] | 24.22 → 23.12 | 37.44 → 36.96 | 1.01× [0.99–1.03] | 86.85 → 85.10 | 14.17 → 14.18 |
| 21 | 65536 | 3.01 → 0.53 | 14.23 → 7.60 | 2.92 → 3.03 | 186.87 → 169.87 | 1.10× [1.09–1.11] | 239.79 → 212.82 | 5414.56 → 5524.72 | 0.98× [0.97–1.00] | 9005.06 → 9302.45 | 4480.48 → 4456.45 |
| 21 | 1000000 | 7.44 → 2.42 | 57.36 → 46.65 | 5.97 → 6.98 | 2570.62 → 2324.90 | 1.11× [1.09–1.11] | 3288.21 → 2663.98 | 96810.61 → 95101.74 | 1.02× [0.98–1.05] | 199554.48 → 195972.25 | 64779.48 → 64790.26 |
| 25 | 256 | 0.04 → 0.04 | 0.44 → 0.56 | 0.83 → 0.80 | 10.51 → 9.46 | 1.11× [1.10–1.12] | 22.81 → 22.66 | 38.60 → 37.56 | 1.03× [1.02–1.05] | 67.91 → 76.64 | 14.19 → 14.19 |
| 25 | 65536 | 2.75 → 0.64 | 16.99 → 8.85 | 3.18 → 3.20 | 191.15 → 174.24 | 1.10× [1.09–1.10] | 230.15 → 224.52 | 5788.09 → 5826.92 | 0.99× [0.98–1.00] | 10143.40 → 10297.16 | 4489.06 → 4463.00 |
| 25 | 1000000 | 7.09 → 2.49 | 36.02 → 24.35 | 6.27 → 6.99 | 2835.72 → 2376.54 | 1.19× [1.11–1.35] | 3115.52 → 2664.93 | 105047.81 → 104354.01 | 1.01× [1.00–1.01] | 223167.19 → 220010.10 | 64591.14 → 64713.74 |

For a single early completion among 1000000 callbacks, the mean of process medians dropped from 8.67 to 3.30 µs on Java 17, from 7.44 to 2.42 µs on 21 and from 7.09 to 2.49 µs on 25. The immediately following interrupt call cost 0.50, 1.01 and 0.72 µs more respectively. Time through the fresh reply improved 1.11×, 1.11× and 1.19×. This still includes the mandatory cleanup of 999999 actions. On Java 17 completion P99 rose from 31.79 to 33.37 µs. With 256 callbacks on Java 25 the fresh reply came 1.11× sooner but whole-cycle CPU rose 12.9%.

**All callbacks pending.** Every callback has an action. A is `6316a82` in the first table and `fbfa5b0` in the second.

| JDK | Count | Caller | Caller A/B | Reply | Reply A/B | Cycle | Cycle A/B | CPU | KiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 17 | 1 | 1.10 → 1.06 | 1.03× [1.00–1.08] | 7.85 → 7.78 | 1.01× [1.00–1.02] | 14.32 → 14.17 | 1.01× [0.99–1.03] | 41.29 → 39.52 | 0.17 → 0.17 |
| 17 | 256 | 0.69 → 0.71 | 0.98× [0.91–1.03] | 5.28 → 6.06 | 0.87× [0.83–0.91] | 30.78 → 32.51 | 0.95× [0.92–0.98] | 43.95 → 54.73 | 14.12 → 14.14 |
| 17 | 65536 | 2.32 → 2.34 | 1.00× [0.84–1.16] | 164.45 → 162.83 | 1.01× [1.00–1.02] | 6410.67 → 6590.94 | 0.97× [0.94–1.02] | 9838.43 → 9993.09 | 4668.43 → 4668.32 |
| 17 | 1000000 | 8.39 → 8.40 | 1.00× [0.99–1.01] | 2293.70 → 2322.65 | 0.99× [0.98–1.00] | 128195.47 → 107231.76 | 1.20× [0.97–1.64] | 252448.17 → 242858.30 | 68038.81 → 68243.29 |
| 21 | 1 | 1.26 → 1.21 | 1.04× [0.94–1.11] | 11.58 → 11.62 | 1.00× [0.93–1.04] | 22.17 → 22.19 | 1.00× [0.89–1.07] | 78.81 → 75.99 | 0.22 → 0.22 |
| 21 | 256 | 0.93 → 0.92 | 1.02× [1.00–1.02] | 9.35 → 9.63 | 0.97× [0.95–1.00] | 36.67 → 36.96 | 0.99× [0.97–1.00] | 86.57 → 91.48 | 14.18 → 14.17 |
| 21 | 65536 | 2.94 → 3.11 | 0.95× [0.93–0.96] | 166.11 → 165.95 | 1.00× [0.99–1.01] | 5587.27 → 5472.96 | 1.02× [0.99–1.07] | 9530.80 → 9340.21 | 4461.35 → 4456.21 |
| 21 | 1000000 | 7.44 → 7.51 | 0.99× [0.96–1.05] | 2279.90 → 2287.38 | 1.00× [0.99–1.00] | 97009.71 → 96754.20 | 1.00× [0.97–1.03] | 197329.27 → 199556.77 | 64790.79 → 64807.95 |
| 25 | 1 | 1.24 → 1.37 | 0.92× [0.77–1.09] | 11.86 → 11.68 | 1.02× [0.98–1.04] | 22.79 → 22.10 | 1.03× [0.98–1.06] | 87.03 → 80.55 | 0.24 → 0.23 |
| 25 | 256 | 0.86 → 0.87 | 0.99× [0.98–1.03] | 9.53 → 9.55 | 1.00× [0.98–1.02] | 37.27 → 37.68 | 0.99× [0.98–1.00] | 70.17 → 75.48 | 14.19 → 14.20 |
| 25 | 65536 | 3.30 → 3.30 | 1.00× [0.94–1.05] | 180.85 → 169.37 | 1.07× [0.99–1.20] | 5870.92 → 5798.31 | 1.01× [0.98–1.05] | 10188.82 → 10207.47 | 4464.42 → 4464.55 |
| 25 | 1000000 | 8.72 → 8.25 | 1.06× [0.92–1.20] | 2323.56 → 2310.15 | 1.01× [1.00–1.01] | 105039.45 → 104429.17 | 1.01× [0.98–1.03] | 226238.62 → 220962.26 | 64717.76 → 64650.20 |

| JDK | Count | Caller | Caller A/B | Reply | Reply A/B | Cycle | Cycle A/B | CPU | KiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 17 | 1 | 1.51 → 1.12 | 1.35× [1.28–1.42] | 9.27 → 7.84 | 1.18× [1.12–1.23] | 16.93 → 14.30 | 1.19× [1.12–1.22] | 64.55 → 41.03 | 0.66 → 0.17 |
| 17 | 256 | 2.51 → 0.71 | 3.56× [3.36–3.79] | 11.69 → 5.79 | 2.06× [1.69–2.29] | 70.51 → 31.72 | 2.23× [2.09–2.32] | 146.23 → 50.51 | 54.60 → 14.13 |
| 17 | 65536 | 359.47 → 2.15 | 167.09× [160.85–171.01] | 941.02 → 163.02 | 5.77× [5.73–5.80] | 23261.96 → 6441.23 | 3.61× [3.55–3.68] | 39285.84 → 9764.44 | 11388.91 → 4671.69 |
| 17 | 1000000 | 8076.70 → 7.99 | 1015.29× [946.43–1067.92] | 17482.53 → 2300.26 | 7.60× [7.44–7.85] | 506300.41 → 138879.06 | 4.12× [2.42–5.30] | 1485272.28 → 251854.23 | 169151.82 → 68434.78 |
| 21 | 1 | 1.47 → 1.19 | 1.24× [1.22–1.26] | 12.95 → 11.43 | 1.13× [1.11–1.15] | 24.82 → 21.51 | 1.15× [1.13–1.17] | 96.48 → 73.83 | 0.71 → 0.22 |
| 21 | 256 | 2.64 → 0.90 | 2.93× [2.80–3.02] | 13.11 → 9.16 | 1.44× [1.35–1.56] | 70.09 → 36.69 | 1.91× [1.86–1.96] | 114.00 → 89.49 | 50.67 → 14.18 |
| 21 | 65536 | 359.88 → 3.11 | 115.71× [113.91–119.02] | 947.89 → 168.32 | 5.63× [5.56–5.68] | 17790.11 → 5524.73 | 3.22× [3.13–3.28] | 25732.07 → 9401.04 | 13152.02 → 4456.20 |
| 21 | 1000000 | 7674.93 → 7.53 | 1019.61× [999.72–1047.71] | 16919.97 → 2276.85 | 7.43× [7.33–7.49] | 415566.01 → 95897.90 | 4.33× [4.21–4.43] | 960471.16 → 196907.67 | 168571.41 → 64760.72 |
| 25 | 1 | 1.77 → 1.17 | 1.53× [1.38–1.70] | 12.41 → 11.52 | 1.08× [1.02–1.16] | 24.03 → 22.01 | 1.09× [1.02–1.15] | 76.39 → 78.89 | 0.73 → 0.24 |
| 25 | 256 | 3.09 → 0.84 | 3.68× [3.51–3.84] | 13.48 → 9.47 | 1.42× [1.41–1.44] | 70.85 → 36.92 | 1.92× [1.90–1.94] | 118.34 → 70.49 | 54.52 → 14.19 |
| 25 | 65536 | 393.99 → 3.13 | 126.31× [121.22–133.80] | 989.58 → 167.90 | 5.89× [5.82–5.94] | 18806.02 → 5864.08 | 3.21× [2.99–3.48] | 29230.16 → 10322.47 | 11116.29 → 4465.09 |
| 25 | 1000000 | 8388.10 → 7.91 | 1060.79× [1033.59–1100.67] | 17856.80 → 2306.22 | 7.74× [7.71–7.76] | 413238.83 → 103772.47 | 3.98× [3.82–4.07] | 928540.41 → 221369.04 | 167944.22 → 64690.50 |

With no early completion, the three 1000000-callback incremental reply ratios were 0.99×, 1.00× and 1.01×. Most of the improvement over the original build comes from earlier changes, including invalidating a whole generation. Against that original, the paired ratios for interrupt return were 1015.29×, 1019.61× and 1060.79×. Reaching the fresh reply improved 7.60×, 7.43× and 7.74×. Including registration, the cycle improved 4.12×, 4.33× and 3.98×. These time spans overlap.

**Small batches.** A further 288 fresh JVMs use 16384 warmups and 32768 measured cycles per process with no early completion. The incremental pair ([Java 17](../reports/performance-audit/action-order-2027-01-02/short17.json), [Java 21](../reports/performance-audit/action-order-2027-01-02/short21.json), [Java 25](../reports/performance-audit/action-order-2027-01-02/short25.json)) includes CPU time in µs and allocation in KiB. The last three columns compare to the original build ([Java 17](../reports/performance-audit/action-order-2027-01-02/initial-small17.json), [Java 21](../reports/performance-audit/action-order-2027-01-02/initial-small21.json), [Java 25](../reports/performance-audit/action-order-2027-01-02/initial-small25.json)). Times are in µs. The same B is measured independently for each pair.

| JDK | Count | Cycle | A/B | P99 | CPU | KiB | Original → B | A/B | P99 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 17 | 1 | 11.16 → 11.06 | 1.01× [1.00–1.02] | 22.71 → 22.32 | 16.81 → 16.62 | 0.17 → 0.17 | 12.38 → 11.01 | 1.13× [1.11–1.14] | 24.68 → 21.72 |
| 17 | 16 | 12.34 → 12.24 | 1.01× [0.98–1.03] | 22.24 → 23.94 | 16.48 → 16.89 | 0.99 → 0.99 | 14.26 → 12.42 | 1.15× [1.13–1.17] | 26.86 → 23.26 |
| 17 | 64 | 14.64 → 14.68 | 1.00× [0.99–1.01] | 29.93 → 29.32 | 20.22 → 19.68 | 3.62 → 3.62 | 25.41 → 14.84 | 1.71× [1.71–1.72] | 43.01 → 30.23 |
| 17 | 256 | 32.98 → 31.15 | 1.06× [1.00–1.12] | 45.02 → 44.33 | 37.52 → 34.94 | 14.15 → 14.14 | 67.00 → 32.37 | 2.07× [2.04–2.12] | 94.88 → 45.68 |
| 21 | 1 | 15.01 → 14.83 | 1.01× [1.00–1.02] | 25.77 → 25.72 | 20.98 → 20.83 | 0.22 → 0.22 | 15.39 → 14.76 | 1.04× [1.04–1.05] | 26.35 → 26.37 |
| 21 | 16 | 14.85 → 14.93 | 0.99× [0.99–1.00] | 26.99 → 27.33 | 19.83 → 20.73 | 1.04 → 1.04 | 16.33 → 14.92 | 1.10× [1.08–1.10] | 29.38 → 26.82 |
| 21 | 64 | 17.49 → 17.50 | 1.00× [0.99–1.01] | 32.81 → 33.79 | 24.25 → 24.35 | 3.66 → 3.66 | 30.08 → 17.86 | 1.68× [1.67–1.71] | 42.20 → 33.99 |
| 21 | 256 | 34.08 → 34.47 | 0.99× [0.98–1.01] | 55.30 → 52.75 | 43.46 → 42.23 | 14.18 → 14.18 | 64.37 → 34.31 | 1.88× [1.85–1.93] | 84.71 → 54.16 |
| 25 | 1 | 15.31 → 15.30 | 1.00× [1.00–1.00] | 23.97 → 24.22 | 19.49 → 19.75 | 0.23 → 0.23 | 16.66 → 15.37 | 1.08× [1.06–1.10] | 26.78 → 26.15 |
| 25 | 16 | 16.38 → 16.17 | 1.01× [1.00–1.03] | 29.56 → 27.61 | 23.72 → 22.71 | 1.05 → 1.05 | 19.56 → 16.28 | 1.20× [1.19–1.21] | 30.67 → 29.10 |
| 25 | 64 | 20.49 → 20.28 | 1.01× [0.97–1.04] | 32.84 → 33.00 | 26.92 → 26.88 | 3.68 → 3.68 | 30.45 → 21.25 | 1.43× [1.42–1.45] | 45.33 → 34.19 |
| 25 | 256 | 35.76 → 36.19 | 0.99× [0.97–1.00] | 51.00 → 51.52 | 43.37 → 44.27 | 14.20 → 14.21 | 67.50 → 36.04 | 1.87× [1.84–1.91] | 88.44 → 52.64 |

For 256 pending actions on Java 17 the shorter incremental run saw a slower reply (5.28 → 6.06 µs). This did not repeat with more warmup (6.74 → 5.72 µs, one block ratio below one). On Java 25 with extended warmup, the same reply slowed from 8.12 to 8.53 µs and reply P99 from 14.95 to 15.40 µs. At one action the incremental cycle ratios were 1.01×, 1.01× and 1.00×. Against the original the three 256-action cycle ratios were 2.07×, 1.88× and 1.87×.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `rolling-65536` | A | `CancellationActions.add` (114) | `AutoCloseable[]` | 12 | 16.39 |
| `rolling-65536` | B | `CancellationActions.add` (102) | `AutoCloseable[]` | 11 | 15.30 |
| `fifo-65536` | A | `AbstractQueuedSynchronizer.acquire` (113) | `PipelineSession$Handle` | 6 | 17.06 |
| `fifo-65536` | B | `AbstractQueuedSynchronizer.acquire` (81) | `PipelineSession$Handle` | 5 | 14.88 |

The two additional JFR pairs include startup and full Java 17 processes at 65536 callbacks. In the kernel case one action completes early with 32 warmups and 128 measurements. WebSocket uses 48 warmups and 192 measurements with half the callbacks replaced before interrupt.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `65536-1-32768` | A | `AbstractQueuedSynchronizer.acquire` (34) | `PipelineSession$Handle` | 4 | 8.41 |
| `65536-1-32768` | B | `Unsafe.getAndBitwiseAndInt` (19) | `CancellationBurstProbe$$Lambda` | 4 | 7.92 |
| `65536-1-rolling` | A | `CallbackReset$1.processAsync` (23) | `CallbackReset$1$$Lambda` | 7 | 17.91 |
| `65536-1-rolling` | B | `EnvelopeProcessor$AsyncEnvelopeAdapter.processAsync` (28) | `CallbackReset$1$$Lambda` | 7 | 16.20 |

Build and collect JMH and WebSocket results with Java 17. Repeat the last eight commands with each JDK on the path and its feature version in `v`.

```sh
git worktree add --detach reports/local/order-base 6316a82463e62849d8342e5240a929b49e868405
git worktree add --detach reports/local/order-original fbfa5b05087ab76dcefd14d76c42aabc631a9540
for root in reports/local/order-base reports/local/order-original .; do
  (cd "$root" && ./mvnw -B -ntp -pl ominicat-server,ominicat-benchmarks -am -DskipTests clean package)
done
for name in action-slots action-retire; do
  python3 scripts/paired_workload.py "reports/local/$name.json" --base reports/local/order-base --collect "$name"
  python3 scripts/paired_workload.py "reports/performance-audit/$name-2027-01-02/paired.json"
done
python3 scripts/paired_transport.py reports/local/action-recovery.json --base reports/local/order-base --collect action-recovery
python3 scripts/paired_transport.py reports/performance-audit/action-recovery-2027-01-02/paired.json
v=17
python3 scripts/session_cancellations.py "reports/local/order-$v.json" --java "$v" --collect reports/local/order-base --actions
python3 scripts/session_cancellations.py "reports/local/order-original-$v.json" --java "$v" --collect reports/local/order-original --initial
python3 scripts/session_cancellations.py "reports/performance-audit/action-order-2027-01-02/java$v.json" --java "$v" --actions
python3 scripts/session_cancellations.py "reports/performance-audit/action-order-2027-01-02/original$v.json" --java "$v" --initial
python3 scripts/session_cancellations.py "reports/local/order-short-$v.json" --java "$v" --collect reports/local/order-base --actions --small
python3 scripts/session_cancellations.py "reports/local/order-initial-small-$v.json" --java "$v" --collect reports/local/order-original --initial --small
python3 scripts/session_cancellations.py "reports/performance-audit/action-order-2027-01-02/short$v.json" --java "$v" --actions --small
python3 scripts/session_cancellations.py "reports/performance-audit/action-order-2027-01-02/initial-small$v.json" --java "$v" --initial --small
```

## Locating the end of inline media

The transport searched for JSON escapes across the whole message, then searched the Base64 again for its closing quote. `InlineMedia` now owns both checks over contiguous media. It examines eight bytes per word and checks a possible quote or backslash in wire order. Folding ASCII case places every Base64 byte, including padding, between `+` and `z`. A quote is lower and a folded backslash is higher. The range test skips ordinary bytes only. The strict decoder still validates the entire field. Composite messages locate the span before requesting a contiguous copy. The view is local to the read and the immutable frame owns its bytes.

`InboundFrames` checks the suffix once the unescaped span is known, even for metadata above the 4096-byte shortcut limit. A prototype that guessed the closing quote near the end of the message could select a later string and allocate a second decode buffer before falling back. The shipped scan locates the first delimiter. `WireDecodeProbe` checks a direct WebSocket buffer starting at index seven. It compares the returned frame and reader index before and after each trial and checks final release. `image-unicode` escapes a Base64 character. `image-extra` and `image-moved` put a long field after or before the MIME field. `image-studio-extra` and `image-studio-note` append 5000 or 5001 characters after the Studio payload. The tests compare 524288 adjacent byte pairs and offsets against a scalar scan. Full codec comparisons include heap, direct and composite messages, invalid sequences, repeated keys and escaped metadata.

Baseline `6af474d` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/media-scan-2027-01-02/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `audio-640` | 364.95 [354.53–383.08] | 316.30 [308.12–331.96] | 1.15× [1.13–1.20] | 2654.67 → 2696.00 |
| `audio-positioned` | 368.32 [362.30–370.86] | 321.12 [316.72–326.39] | 1.15× [1.14–1.16] | 2656.00 → 2688.00 |
| `audio-3840` | 1580.63 [1559.54–1590.92] | 1291.22 [1280.11–1304.09] | 1.22× [1.22–1.23] | 13312.03 → 13376.02 |
| `audio-48k` | 18899.16 [18801.99–19012.63] | 15237.64 [15043.27–15429.18] | 1.24× [1.23–1.25] | 160566.75 → 160577.15 |
| `image-64k` | 25664.44 [25447.19–25818.93] | 19807.42 [19620.51–20026.45] | 1.30× [1.29–1.30] | 220458.54 → 220468.63 |
| `image-512k` | 248805.30 [244272.26–251435.03] | 185578.86 [169967.54–214379.68] | 1.34× [1.29–1.45] | 1749792.09 → 1749759.77 |
| `image-studio` | 25742.15 [25364.56–25939.59] | 19791.81 [19556.80–19978.78] | 1.30× [1.29–1.31] | 220458.53 → 220480.63 |
| `image-escaped` | 110134.21 [109105.89–111023.12] | 110718.22 [109482.83–112831.99] | 0.99× [0.99–1.00] | 526144.12 → 526290.92 |
| `image-unicode` | 104638.38 [102659.51–107271.57] | 104647.81 [102530.55–106975.76] | 1.00× [0.96–1.04] | 526161.66 → 526225.49 |
| `image-extra` | 84016.63 [83282.63–84697.53] | 78130.32 [77538.03–79188.73] | 1.08× [1.07–1.08] | 400230.29 → 400338.58 |
| `image-moved` | 82839.35 [82265.98–83331.73] | 77331.40 [75785.14–77963.32] | 1.07× [1.06–1.08] | 400238.07 → 400321.10 |
| `image-studio-extra` | 83855.29 [82415.60–84438.38] | 78074.20 [77422.43–78515.49] | 1.07× [1.07–1.08] | 400230.20 → 400345.20 |
| `image-studio-note` | 83599.26 [83062.43–84122.71] | 77793.31 [77040.93–78722.62] | 1.07× [1.07–1.08] | 400230.21 → 400343.91 |
| `image-envelope` | 75190.72 [74304.29–76056.93] | 75191.35 [74380.33–76320.94] | 1.00× [1.00–1.00] | 396652.65 → 396652.69 |
| `text-64k` | 21762.22 [21558.08–21960.19] | 21755.12 [21433.35–22034.68] | 1.00× [1.00–1.01] | 131145.37 → 131145.38 |
| `transcript` | 234.54 [232.23–236.49] | 235.35 [233.96–238.00] | 1.00× [0.99–1.00] | 1496.00 → 1496.00 |
| `turn-end` | 15.75 [15.66–15.96] | 15.74 [15.70–15.80] | 1.00× [1.00–1.01] | 16.00 → 16.00 |

Both 640-byte PCM cases reached 1.15×, with an extra 32–41 B per operation. The 3840-byte case used another 64 B. Both common 64 KiB images reached 1.30×. At 512 KiB the block ratios ranged from 1.29× to 1.45×. The four long-field controls showed A/B time ratios of 1.07–1.08, with an extra 83–115 B. Escaped MIME input took 0.5% longer and allocated another 147 B on average. Escaped Base64, envelopes, plain text and control messages stayed near parity.

The [WebSocket observations](../reports/performance-audit/media-delivery-2027-01-02/paired.json) use the same two distributions, host and JVM with fixed 512 MiB heaps and one loopback connection per process. Each scenario uses ABBA, BAAB and ABBA with 4096 warmups including the cold exchange and 8192 measurements per process. All 393216 timed exchanges check output. Studio echoes quiet or active 640-byte PCM or a 65536-byte image. Conversation checks the transcript, evaluation and turn boundary. Arrows compare the mean of six process values per side. P99 is the mean of process quantiles. The mean ratio and range use three blocks. CPU and allocation cover both peers.

| Case | Mean µs | P99 µs | CPU µs | KiB | A/B mean |
| --- | ---: | ---: | ---: | ---: | ---: |
| quiet | 46.80 → 46.53 | 91.47 → 88.18 | 138.87 → 148.02 | 8.86 → 8.91 | 1.01× [0.99, 1.02] |
| voice | 46.07 → 46.38 | 88.19 → 90.51 | 143.71 → 147.41 | 8.87 → 8.90 | 0.99× [0.99, 1.00] |
| image | 228.53 → 222.88 | 324.87 → 316.94 | 313.84 → 319.05 | 730.62 → 730.65 | 1.03× [0.97, 1.06] |
| conversation | 67.09 → 67.34 | 117.22 → 116.60 | 202.04 → 196.93 | 16.04 → 16.04 | 1.00× [0.96, 1.02] |

A [second run](../reports/performance-audit/media-repeat-2027-01-02/paired.json) repeated all 393216 exchanges on the same artifacts to check small CPU and response time differences.

| Case | Mean µs | P99 µs | CPU µs | KiB | A/B mean |
| --- | ---: | ---: | ---: | ---: | ---: |
| quiet | 46.40 → 45.84 | 92.31 → 87.45 | 141.23 → 139.23 | 8.86 → 8.90 | 1.01× [1.01, 1.01] |
| voice | 46.28 → 46.14 | 90.17 → 90.48 | 145.66 → 136.76 | 8.88 → 8.90 | 1.00× [0.99, 1.01] |
| image | 230.60 → 224.14 | 316.44 → 310.94 | 314.71 → 318.71 | 730.61 → 730.63 | 1.03× [1.03, 1.03] |
| conversation | 67.12 → 67.50 | 116.64 → 119.47 | 203.92 → 206.49 | 16.05 → 16.05 | 0.99× [0.96, 1.03] |

Both image exchanges averaged 1.03× by block, with one initial block below parity. Image CPU rose by 1–2% in both runs. The small voice latency increase and the higher quiet CPU reversed in the repeat. Conversation latency remained within 1% on average. These measurements support faster decoding with a much smaller change on the wire. In the fixed-duration profiles `ByteBufUtil.firstIndexOf` led A with 59 samples. B recorded 18 in `InlineMedia.closingQuote` and 24 in `Base64$Decoder.decodeBlock`. Both profiles were dominated by byte arrays. B completed more work during profiling, so the collection and pause totals cover different numbers of operations.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `image-64k` | A | `ByteBufUtil.firstIndexOf` (59) | `byte[]` | 118 | 88.08 |
| `image-64k` | B | `Base64$Decoder.decodeBlock` (24) | `byte[]` | 151 | 110.67 |

Run the following after building both distributions below. Repeat the first command on Java 17, 21 and 25. Use Java 17 for transport measurements.

```sh
./mvnw -B -ntp -pl ominicat-server -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=InlineMediaTest -Dominicat.inline.cases=65536 test
python3 scripts/paired_transport.py reports/local/media-delivery.json --collect media-delivery --base reports/local/media-scan-base
python3 scripts/paired_transport.py reports/performance-audit/media-delivery-2027-01-02/paired.json
python3 scripts/paired_transport.py reports/performance-audit/media-repeat-2027-01-02/paired.json
```

```sh
git worktree add --detach reports/local/media-scan-base 6af474d69cb8b9ba14763e5f77360eec647d078b
(cd reports/local/media-scan-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/media-scan.json --base reports/local/media-scan-base --collect media-scan
python3 scripts/paired_workload.py reports/performance-audit/media-scan-2027-01-02/paired.json
```

## Repeated evidence in one report

A [previous comparison](#capped-result-frames) recorded a regression for a large Chinese report one byte over the cap. The old fixture reused the same evidence objects in 129 rules. Only `BundledFrames` opts the immutable `RuleResult.evidence` list into reuse. The writer remembers one nonempty list and its byte range in the current message. It copies the bytes only after full value equality and a check of remaining capacity. Jackson supplies field separators and brackets. Reusing the character and byte views across flushes avoids two allocations per write. Growth refreshes the byte view. A message without nonempty evidence never creates this state. The public `FrameCodec` and generic plugin path keep their existing encoding.

`WireEncodeProbe` compares complete messages with the public codec and releases every accepted buffer. The original 16 cases now have five controls. `result-equal` uses freshly constructed but equal records, `result-pairs` changes the list after two rules, `result-near` changes only its final record, and `result-distinct` changes every item. `result-tight-distinct` rejects the last layout by one byte. Tests also cover null fields, matching hash codes, surrogate boundaries and buffer growth.

Baseline `cf56897` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/evidence-wire-2027-01-02/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `result-step` | 223.51 [216.03–231.93] | 225.75 [215.52–234.35] | 0.99× [0.96–1.03] | 849.34 → 848.00 |
| `result-small` | 3360.96 [3273.56–3415.45] | 2352.52 [2325.31–2380.87] | 1.43× [1.42–1.44] | 4448.04 → 4609.36 |
| `result-sparse` | 8733.28 [8513.66–8899.71] | 8554.16 [8374.55–9234.88] | 1.02× [0.99–1.05] | 10504.10 → 10530.77 |
| `result-wide` | 11306.47 [11004.43–12045.38] | 10196.17 [9972.38–10300.41] | 1.11× [1.09–1.12] | 13210.80 → 13374.79 |
| `result-wrapped` | 11632.44 [11328.27–11791.12] | 10509.22 [10261.82–10692.94] | 1.11× [1.10–1.13] | 13304.14 → 13500.12 |
| `result-chinese` | 20996.08 [20564.72–21190.27] | 14576.54 [14366.47–14852.88] | 1.44× [1.41–1.47] | 20888.25 → 20734.84 |
| `result-emoji` | 27034.32 [23361.46–28872.84] | 15881.78 [14854.10–16882.07] | 1.70× [1.64–1.81] | 21008.32 → 20868.19 |
| `result-dense` | 208708.73 [206338.82–213622.08] | 53074.76 [52653.69–53435.36] | 3.93× [3.91–3.96] | 196778.45 → 196912.62 |
| `result-dense-zh` | 675708.75 [670658.12–682153.76] | 150576.88 [149862.80–152464.54] | 4.49× [4.47–4.50] | 679853.41 → 671634.92 |
| `result-reject` | 47.26 [46.42–48.47] | 47.15 [47.02–47.32] | 1.00× [0.99–1.02] | 0.00 → 0.00 |
| `result-reject-zh` | 16.55 [16.42–16.71] | 16.60 [16.40–16.75] | 1.00× [0.99–1.00] | 0.00 → 0.00 |
| `result-tight-zh` | 580430.48 [552888.74–593576.32] | 53550.95 [53004.18–54696.71] | 10.84× [10.57–10.99] | 647548.05 → 639344.63 |
| `result-mixed` | 656673.11 [641379.00–665087.58] | 110614.04 [109853.63–111000.73] | 5.94× [5.89–5.97] | 859491.01 → 851329.30 |
| `result-foreign` | 330.13 [325.68–335.13] | 334.41 [326.17–342.55] | 0.99× [0.96–1.00] | 2032.00 → 2032.00 |
| `result-text` | 52.58 [48.61–55.00] | 52.21 [51.68–53.86] | 1.01× [1.00–1.02] | 120.00 → 120.00 |
| `result-speech` | 644.10 [639.44–651.20] | 646.39 [643.70–650.85] | 1.00× [0.99–1.00] | 2288.01 → 2288.01 |
| `result-equal` | 697033.47 [690578.01–700839.77] | 182610.52 [181044.69–185183.51] | 3.82× [3.80–3.83] | 686037.64 → 677857.67 |
| `result-pairs` | 705555.29 [693387.07–712370.74] | 439131.47 [438162.13–440983.13] | 1.61× [1.59–1.62] | 737406.96 → 704996.39 |
| `result-near` | 697918.36 [695847.65–701319.45] | 708135.13 [697183.36–713771.86] | 0.99× [0.98–0.99] | 692620.36 → 684541.26 |
| `result-distinct` | 709583.47 [695989.04–738720.28] | 692952.17 [682897.22–705794.26] | 1.02× [1.02–1.03] | 738847.34 → 730540.02 |
| `result-tight-distinct` | 612123.42 [603521.58–627052.25] | 595014.73 [590962.07–603070.22] | 1.03× [1.03–1.03] | 707956.38 → 699650.43 |

The one-byte rejection fell from 580.43 to 53.55 µs, 10.84× [10.57–10.99]. Fresh equal values measured 3.82× and pairs 1.61×. The final-item mismatch cost 697.92 → 708.14 µs, 1.5% slower, while saving 8079 B/op. Different lists measured 1.02×. The small report was 1.43× faster with 161 B/op more allocation. The step timing changed direction across blocks and allocation was 849 → 848 B/op. The exact byte limit still requires a large destination for the late rejection. The fixed-duration JFR recorded more collections and pause time as the candidate attempted more messages.

The [WebSocket trial](../reports/performance-audit/evidence-reports-2027-01-02/paired.json) sends `turn_end` to the bundled evaluator with a fixed window of eight Chinese turns. 3, 8 or 64 required phrases match the same eight excerpts. The absent case has 64 prohibited phrases with no matches. The separate control uses 512 turns with eight different matches for each of 64 rules. The first boundary builds the report. Later boundaries reuse the immutable report while each reply is encoded again. Timing includes the client checking the report bytes, then the returned boundary. The final `end` checks another report, a normal close and release of server resources.

The two distributions and the host match JMH. Each of 60 fresh Java 17 JVMs uses one loopback client and a fixed 512 MiB heap. Overlap and separate run 256 warmups and 1024 samples per process, the others 512 and 4096, with 172032 measured exchanges in all. Values average six processes per side including the per-process P99. Boundary ratios show the mean and range of ABBA, BAAB, ABBA. CPU and allocation cover both peers.

| Case | Report µs | Boundary µs | Boundary P99 µs | CPU µs | KiB | Boundary A/B |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| three | 81.65 → 74.28 | 85.46 → 78.19 | 162.17 → 154.48 | 327.71 → 310.49 | 46.79 → 46.72 | 1.09× [1.09, 1.10] |
| eight | 114.20 → 87.76 | 118.00 → 91.72 | 201.39 → 196.40 | 413.21 → 363.94 | 119.87 → 119.45 | 1.29× [1.25, 1.32] |
| absent | 77.64 → 78.58 | 81.40 → 82.49 | 159.42 → 168.01 | 309.66 → 312.73 | 33.66 → 33.66 | 0.99× [0.95, 1.01] |
| overlap | 553.71 → 252.77 | 559.96 → 257.53 | 769.10 → 458.06 | 989.26 → 717.86 | 939.49 → 935.65 | 2.17× [2.17, 2.19] |
| separate | 570.70 → 556.14 | 577.38 → 562.51 | 826.11 → 726.71 | 1080.06 → 1093.81 | 982.60 → 978.55 | 1.03× [0.97, 1.09] |

For 64 overlapping rules the complete response fell from 559.96 to 257.53 µs, 2.17× [2.17–2.19]. Boundary P99 fell from 769.10 to 458.06 µs. With separate excerpts the ratio was 1.03× [0.97–1.09] and CPU increased from 1080.06 to 1093.81 µs. With no matches P99 rose from 159.42 to 168.01 µs. These trials isolate repeated reporting on fixed data. They exclude the cost of adding a new turn.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `result-tight-zh` | A | `UTF_8$Encoder.encodeArrayLoopSlow` (236) | `byte[]` | 145 | 62.94 |
| `result-tight-zh` | B | `AccessibleObject.checkAccess` (45) | `byte[]` | 1941 | 594.52 |

After building the distributions below, repeat the first command on Java 17, 21 and 25. Run the socket comparison on Java 17.

```sh
./mvnw -B -ntp -pl ominicat-server -am -Dsurefire.failIfNoSpecifiedTests=false -Dominicat.results.cases=32768 -Dtest=DirectResultEncodingTest test
python3 scripts/paired_transport.py reports/local/evidence-reports.json --base reports/local/evidence-wire-base --collect evidence-reports
python3 scripts/paired_transport.py reports/performance-audit/evidence-reports-2027-01-02/paired.json
```

```sh
git worktree add --detach reports/local/evidence-wire-base cf5689728abedf7d10188e36d17d5623d2563cc5
(cd reports/local/evidence-wire-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/evidence-wire.json --base reports/local/evidence-wire-base --collect evidence-wire
python3 scripts/paired_workload.py reports/performance-audit/evidence-wire-2027-01-02/paired.json
```

## The entry to a direct pipeline

The [previous construction trial](#pipeline-construction) left an array of references to direct stages in place after a one-stage slowdown in a pilot. A synchronous call always enters at the head. Session resumption by index uses the processor snapshot. The builder starts empty and grows an array from eight slots. That leaves room for the five-stage voice example without growing on the last append. It copies partial snapshots and freezes full arrays in place. The next append always moves to a larger array. A nonempty pipeline binds its immutable successor chain once, at the first direct call, under the private snapshot monitor. Only the head is published. Each processor still has its own scoped invocation, which drops its thread, next stage and output in `finally`. Session-only pipelines skip binding. Four callers race first use at each length from zero through 65 after the builder has already grown and gained an asynchronous stage.

`PipelineBuildProbe` starts with fixed stages and a fresh builder. `build` includes assembly, `mixed` ends with an asynchronous stage, `first` includes one direct call, and `steady` reuses the pipeline. The number is the stage count. Each dispatch checks stage order, identity and a single terminal delivery. Mixed pipelines reject direct input before entering a processor. The lifecycle tests cover nested and overlapping calls, filtering, multiple outputs, thread confinement and sink retirement after success and failure.

Baseline `3dd6f8c` (A) and candidate (B) use one shared JMH 1.37 fixture and separate server JARs on the same Apple M2 Pro, macOS 26.3 arm64, Homebrew Java 17.0.21.1. One caller, fixed 512 MiB heap, GC profiler, 3 × 500 ms warmup and 5 × 500 ms measurement per fork. The [observations and SHA-256 fingerprints](../reports/performance-audit/route-build-2027-01-02/paired.json) include all iterations plus hashes of the relevant sources and artifacts. Times give the mean and range of six fork means per side. Speedup gives the mean and range of the three block ratios (ABBA, BAAB, ABBA).

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `build-1` | 24.14 [23.82–24.60] | 9.42 [9.29–9.60] | 2.56× [2.53–2.61] | 200.00 → 120.00 |
| `build-4` | 47.21 [46.72–47.56] | 34.60 [30.51–39.78] | 1.37× [1.31–1.44] | 288.00 → 128.00 |
| `build-16` | 196.02 [193.38–200.01] | 132.39 [130.47–133.84] | 1.48× [1.46–1.49] | 856.00 → 176.00 |
| `build-64` | 961.91 [906.68–997.30] | 733.05 [729.72–735.01] | 1.31× [1.24–1.35] | 3072.01 → 592.01 |
| `mixed-4` | 57.39 [56.57–57.80] | 30.66 [26.37–36.67] | 1.88× [1.69–1.99] | 160.00 → 128.00 |
| `mixed-64` | 735.05 [724.78–742.56] | 662.42 [656.07–666.21] | 1.11× [1.11–1.11] | 1264.01 → 592.01 |
| `first-4` | 64.17 [59.89–73.13] | 53.86 [53.52–54.15] | 1.19× [1.11–1.34] | 384.00 → 320.00 |
| `first-64` | 1200.65 [1139.29–1223.63] | 1082.34 [1074.87–1094.79] | 1.11× [1.09–1.12] | 4608.01 → 3664.01 |
| `steady-1` | 6.58 [4.35–14.92] | 4.43 [3.08–11.13] | 1.47× [1.42–1.51] | 0.00 → 0.00 |
| `steady-4` | 13.21 [13.10–13.26] | 13.05 [12.92–13.15] | 1.01× [1.00–1.02] | 96.00 → 96.00 |
| `steady-16` | 53.61 [53.18–54.87] | 52.81 [52.28–53.33] | 1.02× [1.01–1.03] | 384.00 → 384.00 |

Four-stage construction saved 160 bytes and measured 1.37× [1.31–1.44]. Including the first dispatch saved 64 bytes and measured 1.19× [1.11–1.34]. At 64 stages, assembly fell from 3072 to 592 B/op. The identity scan is still linear per append and `Builder.add` remains the leading sampled CPU leaf. In a pilot a smaller initial array penalized the five-stage build. Moving retirement into the invocation helped a forwarding loop but slowed the media controls on newer JDKs. The implementation retains the existing invocation scope.

The [additional sizes](../reports/performance-audit/route-sizes-2027-01-02/paired.json) cover empty pipelines, builds between growth points and a five-stage chain in 144 additional forks. They use the same settings and artifacts.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `build-0` | 7.17 [7.11–7.41] | 3.78 [3.71–3.80] | 1.89× [1.87–1.94] | 104.00 → 48.00 |
| `build-3` | 37.84 [37.67–37.96] | 31.67 [28.46–35.63] | 1.20× [1.10–1.31] | 264.00 → 128.00 |
| `build-5` | 56.55 [54.00–66.19] | 50.39 [49.95–50.90] | 1.12× [1.07–1.19] | 328.00 → 136.00 |
| `build-9` | 92.09 [91.18–93.67] | 87.23 [80.81–91.02] | 1.06× [1.04–1.08] | 456.00 → 232.00 |
| `build-33` | 454.88 [452.16–457.28] | 320.90 [319.73–322.01] | 1.42× [1.41–1.42] | 1560.01 → 744.00 |
| `build-63` | 934.46 [903.51–992.85] | 722.78 [720.97–724.53] | 1.29× [1.25–1.31] | 3048.01 → 864.01 |
| `mixed-5` | 63.06 [61.70–65.67] | 43.76 [39.06–46.42] | 1.45× [1.35–1.56] | 168.00 → 136.00 |
| `first-0` | 9.23 [9.07–9.35] | 6.09 [6.08–6.10] | 1.51× [1.51–1.52] | 104.00 → 48.00 |
| `first-1` | 31.10 [30.87–31.38] | 24.85 [24.82–24.87] | 1.25× [1.25–1.26] | 200.00 → 144.00 |
| `first-5` | 82.54 [71.81–130.39] | 65.64 [65.35–65.87] | 1.26× [1.10–1.55] | 448.00 → 376.00 |
| `steady-0` | 1.99 [1.99–1.99] | 2.10 [2.09–2.10] | 0.95× [0.95–0.95] | 0.00 → 0.00 |
| `steady-5` | 16.72 [16.59–16.84] | 16.73 [16.34–17.05] | 1.00× [0.99–1.01] | 120.00 → 120.00 |

The [longer warmup](../reports/performance-audit/route-steady-2027-01-02/paired.json) uses the same JARs for 36 additional forks with 16 × 500 ms warmup. The five measurement intervals remain 500 ms each.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `steady-1` | 4.42 [4.08–4.67] | 3.09 [3.08–3.10] | 1.43× [1.38–1.47] | 0.00 → 0.00 |
| `steady-4` | 13.25 [13.19–13.40] | 13.09 [12.96–13.22] | 1.01× [1.01–1.02] | 96.00 → 96.00 |
| `steady-16` | 53.80 [53.43–54.36] | 53.00 [52.68–53.22] | 1.01× [1.01–1.02] | 384.00 → 384.00 |

The [public paths](../reports/performance-audit/route-direct-2027-01-02/paired.json) reuse the seven `DirectStateProbe` cases through `SessionRoutingProbe`. They check stage-specific arithmetic, envelope fields or media identity. All but `raw-session-4` use direct calls. The latter includes a single outstanding request and the worker handoff. These 84 additional forks use the original warmup and a sixth interval archived separately because worker shutdown can affect allocation counters.

| Scenario | A ns/op | B ns/op | A/B | B/op (A → B) |
| --- | ---: | ---: | ---: | ---: |
| `raw-direct-1` | 14.40 [14.25–14.54] | 13.77 [13.73–13.85] | 1.05× [1.04–1.05] | 88.00 → 88.00 |
| `raw-direct-4` | 30.81 [30.59–30.97] | 30.13 [29.94–30.52] | 1.02× [1.02–1.03] | 256.00 → 256.00 |
| `raw-direct-16` | 95.00 [94.87–95.23] | 94.63 [94.31–95.01] | 1.00× [1.00–1.01] | 928.00 → 928.00 |
| `envelope-direct-4` | 242.60 [233.36–252.06] | 242.07 [229.29–256.86] | 1.00× [0.99–1.03] | 952.00 → 956.00 |
| `raw-session-4` | 6460.38 [6308.08–6619.68] | 6617.28 [6462.30–6751.90] | 0.98× [0.95–1.01] | 296.10 → 296.10 |
| `audio-direct-4` | 25.51 [25.25–25.72] | 25.41 [25.09–25.70] | 1.00× [0.99–1.02] | 96.00 → 96.00 |
| `image-direct-4` | 25.66 [25.40–25.92] | 25.19 [25.02–25.39] | 1.02× [1.01–1.03] | 96.00 → 96.00 |

The empty chain built faster, but forwarding on an existing empty chain cost 1.99 → 2.10 ns. The five-stage mixed build measured 1.45× [1.35–1.56], with steady synchronous reuse at 1.00×. With longer warmup a single forwarding stage measured 1.43×. Creating and checking a number at each stage limited that gain to 1.05×. Envelope allocation averaged four bytes higher. The session control took 6.46 → 6.62 µs and its block ratios spanned 0.95–1.01. The measurements include the worker handoff, with no direct route built on either timed dispatch path for this session case.

The [session control](../reports/performance-audit/route-build-2027-01-02/setup.json) builds a new four-stage pipeline and opens a session. Each of 12 additional JVMs performs 300 warmups and five groups of 100 measurements. `callerBytes` counts only caller allocation through open. `openNs` covers build and open. `joinedNs` extends through the request, finish, output and cleanup checks and worker join. Times are converted to µs. Ranges cover six JVM means or three block ratios.

| Metric | A | B | A/B |
| --- | ---: | ---: | ---: |
| `callerBytes` | 1296.00 [1296.00–1296.00] | 1120.00 [1120.00–1120.00] | 1.16 [1.16–1.16] |
| `openNs` | 32.16 [30.66–33.13] | 31.71 [30.22–32.57] | 1.01 [0.98–1.07] |
| `joinedNs` | 63.31 [61.27–65.13] | 63.81 [60.36–65.44] | 0.99 [0.97–1.04] |

Caller allocation through open fell from 1296 to 1120 bytes. The full session took 63.31 → 63.81 µs with overlapping ranges. The saved construction work is small alongside worker startup, handoff and cleanup.

Separate full-process JFR recordings include startup, two 1 s warmups and three 1 s measurements. Each row gives the leading CPU leaf and sample count, the highest weighted allocation class, collections and summed pauses. Compare normalized allocation in the JMH tables.

| Case | Side | CPU | Allocation | GC count | Pause ms |
| --- | --- | --- | --- | ---: | ---: |
| `build-64` | A | `Pipeline$Builder.add` (172) | `Pipeline$DirectStage` | 49 | 38.35 |
| `build-64` | B | `Pipeline$Builder.add` (225) | `Processor[]` | 14 | 14.16 |
| `raw-direct-4` | A | `DirectStateProbe$Harness.acceptOutput` (208) | `Pipeline$DirectInvocation` | 124 | 84.88 |
| `raw-direct-4` | B | `DirectStateProbe$Harness.acceptOutput` (215) | `DirectStateProbe$Value` | 127 | 85.85 |

Build and run all controls on Java 17.

```sh
git worktree add --detach reports/local/builder-base 3dd6f8cb3cf868ce9d9557f5af64554103f00c8f
(cd reports/local/builder-base && ./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package)
./mvnw -B -ntp -DskipTests clean package
python3 scripts/paired_workload.py reports/local/builder.json --base reports/local/builder-base --collect builder
python3 scripts/paired_workload.py reports/performance-audit/route-build-2027-01-02/paired.json
python3 scripts/paired_workload.py reports/local/builder-sizes.json --base reports/local/builder-base --collect builder-sizes
python3 scripts/paired_workload.py reports/local/builder-steady.json --base reports/local/builder-base --collect builder-steady
python3 scripts/paired_workload.py reports/local/direct-route.json --base reports/local/builder-base --collect direct-route
python3 scripts/paired_session_setup.py reports/local/route-setup.json --paired reports/local/builder.json --base reports/local/builder-base
python3 scripts/paired_workload.py reports/performance-audit/route-sizes-2027-01-02/paired.json
python3 scripts/paired_workload.py reports/performance-audit/route-steady-2027-01-02/paired.json
python3 scripts/paired_workload.py reports/performance-audit/route-direct-2027-01-02/paired.json
python3 scripts/paired_session_setup.py reports/performance-audit/route-build-2027-01-02/setup.json --paired reports/performance-audit/route-build-2027-01-02/paired.json
```

## Remaining optimization candidates

For changes to the write group limits, repeat the [burst and interrupt comparisons](#ordered-websocket-write-groups) under target concurrency. Include slow readers and measure single-frame tails.

## Acceptance and follow-up

Prompt regression tests compare complete outputs with an independently assembled suffix oracle, including random event sequences, repeated placeholders, Unicode, literal placeholder text, errors, deduplication and interruption. The normal Java 17/21/25 checks remain required. Runtime changes need coverage/SBOM verification and 512 stress seeds.

Future routing and media changes retain the [existing evidence requirements](iteration-plan.md#performance-evidence). Preserve generation checks, callback lifetimes, sink retirement and immutable snapshots.
