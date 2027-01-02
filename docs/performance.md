<!-- ominicat-language-nav -->
[简体中文](zh-CN/performance.md) · **English**
<!-- /ominicat-language-nav -->

# Performance design and Linux evidence

OminiCat controls dispatch overhead, queued work and ownership boundaries through a small Java 17+ kernel. Public performance figures use **Ubuntu 24.04 and CentOS Stream 9 user-space CI recordings**. The [complete evidence](../reports/comparison/README.md) contains every process result, source/runtime/dependency manifest, plot and checksum.

## Published Linux baseline

Each environment ran three native queued implementations: OminiCat, Pipecat 1.15.0 and Apache Camel 4.22.2 LTS. Each completed 45 fresh processes across 1/4/16 application stages and five processes per cell. Together they validated **17,406,385 measured outputs**. The four-stage medians are:

| Environment | Framework | Frames/s · W=1 | Terminal p99 µs | Phase peak RSS MiB |
| --- | --- | ---: | ---: | ---: |
| Ubuntu 24.04 native | OminiCat | 49,084 | 17.30 | 144.1 |
| Ubuntu 24.04 native | Pipecat | 5,300 | 220.35 | 93.5 |
| Ubuntu 24.04 native | Apache Camel | 42,756 | 20.41 | 188.7 |
| CentOS Stream 9 user space | OminiCat | 66,567 | 12.44 | 145.3 |
| CentOS Stream 9 user space | Pipecat | 10,019 | 130.88 | 88.0 |
| CentOS Stream 9 user space | Apache Camel | 59,527 | 13.78 | 188.9 |

Ubuntu used an AMD EPYC 9V74 with four available logical processors, Temurin 17.0.21, CPython 3.12.15 and glibc 2.39. CentOS used an AMD EPYC 9V45 with four available logical processors, distribution OpenJDK 17.0.20.1, CPython 3.12.15 and glibc 2.34. CentOS is a digest-pinned official container on an Ubuntu runner and shares its kernel. These are independent hosts: compare frameworks within each job, not operating systems across jobs.

[![Ubuntu native queued-path comparison](assets/previews/ubuntu-comparison.png)](../reports/comparison/linux-ubuntu24-java17-2026-10-31/overview.svg)

[Ubuntu figures and raw results](../reports/comparison/linux-ubuntu24-java17-2026-10-31/README.md) · [CentOS figures and raw results](../reports/comparison/linux-centos9-java17-2026-10-31/README.md) · [Recorded CI run](https://github.com/g5n-dev/ominicat/actions/runs/41222330745) · [Publication and archive provenance](../reports/comparison/linux-ci-41222330745.json).

## Why the measured paths differ

The useful optimization in OminiCat's linear synchronous path is **one session handoff, followed by same-worker calls through all application stages**. A stage that emits synchronously can immediately invoke its successor with a typed frame. More stages do not require more scheduler tasks or stage queues. This keeps the common path small while the session still owns cancellation, reset and cleanup.

That statement describes work avoided; it is not an attribution of the complete benchmark gap. Here is what the three tested adapters actually execute:

| Part of the measured path | OminiCat | Pipecat 1.15.0 | Apache Camel 4.22.2 LTS |
| --- | --- | --- | --- |
| Entrance | `trySubmit` into a capacity-one session FIFO; one platform worker | Worker input queue → native queued application processors on an asyncio event loop | `ProducerTemplate.requestBody` into one capacity-one SEDA endpoint; one consumer |
| Between application stages | Typed recursive calls on the session worker; each stage creates a transformed `Value` | Each default queued stage uses an input priority queue/input task, then a processing queue/processing task before forwarding | The same route's `process` chain runs behind the single SEDA entrance; no SEDA queue is inserted per stage |
| Per-invocation machinery | Generation validity checks, scoped `SynchronousSink`, captured continuations and frame/value allocations | Native `Frame` initialization/metadata, scheduling and the adapter's immutable numeric-payload guard | Exchange/Message state, correlated exchange copy, completion callbacks/synchronization and route execution |
| Terminal → caller | Output oracle, then a bounded acknowledgment queue and caller-side validation | Native downstream-output event dispatch, oracle and an asyncio acknowledgment event | Output oracle followed by native InOut request/reply completion and caller-side validation |

[![Concrete paths retained by the three framework adapters](assets/previews/framework-paths.png)](assets/framework-paths.svg)

Pipecat's pipeline/source/sink processors use direct mode in this version; the **configured application stages** use default queued mode. Each such stage has two persistent coroutine tasks, not two newly created tasks per frame or two OS-thread switches. Its native downstream-output event creates a terminal task that remains included. The experiment does not turn every Pipecat processor into a direct call, or bound its internal queues: W=1 bounds work admitted by the benchmark.

Camel also has one queue before a synchronous route, so a queue-count explanation cannot account for OminiCat versus Camel. Camel's request/reply path retains correlated exchange preparation and completion synchronization; OminiCat retains its own generation/sink checks and acknowledgment queue. This copies exchange state/correlation, not the numeric payload deeply at every stage. The comparison measures those public paths together rather than removing one framework's normal machinery.

The peers also expose paths that avoid these queue boundaries: Pipecat's [`enable_direct_mode=True`](https://github.com/pipecat-ai/pipecat/blob/v1.15.0/src/pipecat/processors/frame_processor.py#L230-L251) processes frames immediately, and Camel's [`direct:` component](https://camel.apache.org/components/4.22.x/direct-component.html) invokes a consumer synchronously in the same Camel context. OminiCat's `Pipeline.process` likewise omits session queuing. Those modes are **not measured by this queued matrix**; a direct-mode comparison needs its own adapters and lifecycle scope. The published ratios do not rank every configuration of these frameworks.

Sources: the measured checkout's [OminiCat adapter](https://github.com/g5n-dev/ominicat/blob/fbd3c610eb4e2c8ad0c4bc53fcebfdb903bbb96a/comparison/benchmarks/src/main/java/io/ominicat/comparison/OminiCatAdapter.java), [Camel adapter](https://github.com/g5n-dev/ominicat/blob/fbd3c610eb4e2c8ad0c4bc53fcebfdb903bbb96a/comparison/benchmarks/src/main/java/io/ominicat/comparison/CamelAdapter.java), [Pipecat adapter](https://github.com/g5n-dev/ominicat/blob/fbd3c610eb4e2c8ad0c4bc53fcebfdb903bbb96a/comparison/pipecat/benchmark.py); native [Pipecat processors](https://github.com/pipecat-ai/pipecat/blob/v1.15.0/src/pipecat/processors/frame_processor.py#L726-L757), [Pipecat pipeline](https://github.com/pipecat-ai/pipecat/blob/v1.15.0/src/pipecat/pipeline/pipeline.py), [Camel SEDA producer](https://github.com/apache/camel/blob/camel-4.22.2/components/camel-seda/src/main/java/org/apache/camel/component/seda/SedaProducer.java#L63-L125) and [Camel route pipeline](https://github.com/apache/camel/blob/camel-4.22.2/core/camel-core-processor/src/main/java/org/apache/camel/processor/Pipeline.java#L84-L118).

## Read stage scaling and CPU together

[![Stage count and measured process CPU cost](assets/previews/framework-cost-scaling.png)](assets/framework-cost-scaling.svg)

The ratios below divide the **five-process median rates** from the same Linux job. They are not paired-run ratios, speedup confidence intervals or ratios of saturated throughput.

| Environment | Stages | OminiCat / Pipecat rate | OminiCat / Camel rate |
| --- | ---: | ---: | ---: |
| Ubuntu 24.04 | 1 | 4.70× | 1.10× |
| Ubuntu 24.04 | 4 | 9.26× | 1.15× |
| Ubuntu 24.04 | 16 | 25.46× | 1.17× |
| CentOS Stream 9 user space | 1 | 3.45× | 1.12× |
| CentOS Stream 9 user space | 4 | 6.64× | 1.12× |
| CentOS Stream 9 user space | 16 | 17.74× | 1.14× |

OminiCat retains **97.8%** of its one-stage rate at 16 stages in both jobs. Camel retains **92.0% / 95.7%**, and Pipecat **18.0% / 19.0%**, on Ubuntu / CentOS respectively. Together with the path inspection, this shows why stage count matters when each stage adds scheduling and frame construction. It does not establish how much of the gap comes from the scheduler, language, frame metadata or the benchmark adapter.

Process CPU microseconds per validated frame divide measured process CPU time by output count. They include the benchmark loop, transformations, oracle, acknowledgment and runtime work on the process's threads. They are neither terminal wall latency nor per-stage CPU attribution. The whole-loop rate also includes caller acknowledgment after the terminal timer stops; subtracting a latency median from inverse throughput would not isolate acknowledgment cost.

<details>
<summary>All stage-count medians: rate, terminal p99, CPU cost and RSS</summary>

| Environment | Stages | Framework | Frames/s · W=1 | Terminal p99 µs | Process CPU µs/frame | Phase peak RSS MiB |
| --- | ---: | --- | ---: | ---: | ---: | ---: |
| Ubuntu | 1 | OminiCat | 48,330.11 | 17.211 | 20.02 | 127.88 |
| Ubuntu | 1 | Pipecat | 10,287.85 | 109.327 | 97.19 | 93.45 |
| Ubuntu | 1 | Apache Camel | 43,766.91 | 19.740 | 23.49 | 187.85 |
| Ubuntu | 4 | OminiCat | 49,083.83 | 17.296 | 18.95 | 144.15 |
| Ubuntu | 4 | Pipecat | 5,299.93 | 220.352 | 188.67 | 93.51 |
| Ubuntu | 4 | Apache Camel | 42,755.82 | 20.410 | 23.56 | 188.68 |
| Ubuntu | 16 | OminiCat | 47,273.73 | 17.562 | 19.97 | 145.89 |
| Ubuntu | 16 | Pipecat | 1,856.45 | 588.249 | 538.61 | 93.73 |
| Ubuntu | 16 | Apache Camel | 40,261.62 | 24.287 | 24.99 | 192.50 |
| CentOS user space | 1 | OminiCat | 66,985.74 | 12.364 | 13.73 | 145.93 |
| CentOS user space | 1 | Pipecat | 19,405.11 | 63.945 | 51.53 | 87.97 |
| CentOS user space | 1 | Apache Camel | 59,887.15 | 14.137 | 16.17 | 189.25 |
| CentOS user space | 4 | OminiCat | 66,567.06 | 12.443 | 13.72 | 145.28 |
| CentOS user space | 4 | Pipecat | 10,018.98 | 130.875 | 99.80 | 88.04 |
| CentOS user space | 4 | Apache Camel | 59,526.61 | 13.776 | 16.08 | 188.88 |
| CentOS user space | 16 | OminiCat | 65,540.53 | 12.097 | 14.04 | 146.50 |
| CentOS user space | 16 | Pipecat | 3,694.49 | 332.986 | 270.65 | 88.26 |
| CentOS user space | 16 | Apache Camel | 57,329.89 | 15.122 | 16.70 | 188.89 |

Each latency cell is the median of five per-process percentiles, not a pooled percentile across processes. Source values and all five forks remain in the [Ubuntu summary](../reports/comparison/linux-ubuntu24-java17-2026-10-31/summary.json) and [CentOS summary](../reports/comparison/linux-centos9-java17-2026-10-31/summary.json).

</details>

### Tradeoffs and counterexamples

- **Pipecat uses less sampled process RSS in every stage-count cell.** At four stages its median is 35.1% lower than OminiCat's on Ubuntu and 39.4% lower on CentOS. OminiCat's four-stage RSS is 23.6% / 23.1% lower than Camel's. These are whole-process observations with different runtime heap policies, not framework-only allocation savings.
- **Individual ranges overlap with Camel.** CentOS one-stage rate ranges overlap: OminiCat 61,951.58–68,604.53 versus Camel 57,632.92–63,146.58 frames/s. Its one- and four-stage p99 ranges also overlap. OminiCat leads all six cell medians for rate, p50/p99, CPU per frame and RSS against Camel; the independent runs do not support an unqualified claim that its every observation beats Camel's every observation.
- **Stage scaling is not a per-stage cost estimate.** OminiCat's Ubuntu four-stage median rate is 1.56% higher than its one-stage rate, and its CentOS 16-stage median p99 is lower than its four-stage value. Fixed handoff/oracle costs, JIT and shared-host noise preclude deriving nanoseconds per stage by subtraction.
- **The adapter also costs time.** The [Ubuntu Pipecat cProfile](../reports/comparison/linux-ubuntu24-java17-2026-10-31/profiles/pipecat/profile.md) ranks the benchmark's immutable-payload `NumericFrame.__setattr__` first by individual self time (0.343092 seconds). Native queue/frame methods and asyncio also appear. This separate instrumented profile cannot allocate the unprofiled speed ratio entirely to Pipecat internals.

The numeric comparison uses no envelopes, media byte snapshots, parallel branches, external asynchronous providers or network transport. Their bounds and lifecycle mechanisms matter in other workloads, but do not explain this measured gap. A focused before/after ablation on the same host is needed to quantify a specific optimization.

## How the implementation controls cost

[![Typed direct calls and session execution](assets/previews/execution-path.png)](assets/execution-path.svg)

| Mechanism and source | Work avoided or controlled | Costs and boundaries that remain |
| --- | --- | --- |
| [Typed dispatch](../ominicat-core/src/main/java/io/ominicat/core/Pipeline.java) | Synchronous stages invoke the next processor on the same call stack; no per-stage wire codec, queue or worker handoff is introduced. Direct embedding can avoid session scheduling. | A nonempty chain binds its `DirectStage` nodes on first direct use. Every synchronous stage gets a fresh `DirectInvocation` or `SessionInvocation` with a [thread check](../ominicat-core/src/main/java/io/ominicat/core/SynchronousSink.java). Sessions bind routing once in `SessionDispatch`. Direct callers serialize mutable processors and own cleanup. |
| [Session ownership](../ominicat-core/src/main/java/io/ominicat/core/PipelineSession.java) | One owner worker serializes linear stage execution, reset and reverse cleanup. External callbacks enqueue a continuation at its next stage. | A `ReentrantLock` protects `SessionQueue`. Producers waiting for space use a `Condition`. The worker resumes continuations in admission order. Interrupt invalidates a shared generation, then the worker runs cancellation actions before reset. |
| [Independent work limits](../ominicat-core/src/main/java/io/ominicat/core/PipelineSession.java) | Pending entries and active asynchronous handles each have a count limit using the configured capacity. Saturation is explicit. | The two counts do not share a combined reservation pool and are not a total-memory limit. Payload size, current work and plugin state must be budgeted separately. |
| [Bounded parallel composition](../ominicat-core/src/main/java/io/ominicat/core/ParallelProcessor.java) | Explicit branch workers and per-branch output buffers bound concurrency and retained frame references; results are joined in declaration order after every branch succeeds. | A shared deadline covers branch scheduling/wait, not all downstream delivery. Buffered frame references are not payload-byte/RSS limits; already-emitted sink effects cannot be rolled back. |
| [Container processing boundary](../ominicat-server/src/main/java/io/ominicat/server/OminiCatServer.java) | Normal processor work runs on session workers, separate from Netty NIO event loops. Pending encoded payload bytes and writability are checked before network writes. | I/O callbacks decode frames and handle connections. The session worker constructs its own stages. Output encoding, Netty tasks, sockets and native buffers have their own costs. Write completion is not client consumption. |
| [Worker capability discovery](../ominicat-core/src/main/java/io/ominicat/core/WorkerThreads.java) | Java 17 platform workers and Java 21+ virtual workers share the Java 17-compatible API; discovery happens outside frame dispatch. | Virtual workers do not make CPU computation inherently faster. Branch executors keep explicit limits on either backend. The published comparison used Java 17 platform workers. |
| [Media snapshots](../ominicat-core/src/main/java/io/ominicat/core/Frame.java) | Constructed immutable frame instances can pass between stages by reference without sharing mutable payload storage. | Audio/image construction copies bytes; getters create read-only views. JSON/Base64, new media construction and optional envelope identities add costs. The numeric profile does not measure those costs. |

These mechanisms need workload-specific evidence. The direct-path experiment below measures one combined representation change. The peer comparison retains runtime, frame-object, scheduler and harness differences; it does not isolate the contribution of each design choice. [Architecture, limits and lifecycle diagrams](architecture.md).

## Verified direct-invocation allocation change

The [controlled direct-path report](../reports/performance-audit/direct-state-2026-11-02/README.md) compares baseline c2def9d with candidate f5454f4 in [Ubuntu run 41401882524](https://github.com/g5n-dev/ominicat/actions/runs/41401882524). The collector swaps the two actual core JARs ahead of one shared probe JAR, verifies loaded origins and source/artifact hashes, and retains all seven scenarios. On the same Ubuntu 24.04 / Java 17 host, three ABBA blocks produce 84 fresh JVMs and six forks per side/scenario. Each fork has three 1-second warmups and five 1-second measurements with a 256 MiB heap.

[![Paired direct-state time and allocation](assets/previews/direct-state-final-costs.png)](../reports/performance-audit/direct-state-2026-11-02/costs.svg)

| Direct workload | Baseline → candidate B/op, rounded | Less allocation | Less mean paired-block time |
| --- | ---: | ---: | ---: |
| `raw-direct-4` | 352 → 256 | 27.27% | 20.09% |
| `envelope-direct-4` | 1144 → 1048 | 8.39% | 3.57% |

In that experiment, `Pipeline.java` was the only production core file to change. That version bound immutable processor/successor topology at construction time and each direct stage invocation received fresh, unpooled state containing `owner`, `nextStage` and `output`, cleared in `finally`. The same nine lifecycle regressions run against both source versions, covering wrong-thread and retired sinks, rejection of null frames, filtering/fan-out, nested calls, exceptions and reference release. This source change, behavioral checks and paired actual-JAR measurements support the combined direct-path effect; allocation expressions and sampled stacks do not prove a physical-object count or isolate one JIT transformation.

All six direct cases met the unchanged per-block rules: primary allocation ratio ≤0.90, direct time ratio ≤1.05 and direct allocation ratio ≤1.01. The unchanged session control does not adjust runner noise or rescue a failed case. The first candidate's `targets-not-met` and second candidate's `uncertain` results remain in the report with their complete evidence. Absolute times from those different hosted jobs are not pooled or used to rank prototypes. The result does not explain a percentage of the earlier Camel SEDA gap or establish a session/async speedup.

The separate eight-JVM construction diagnostic records approximately **136 B/op more** for building a four-stage pipeline and **32 B/op more** for building it plus its first direct call. These are new-pipeline costs in warmed JVMs, not OS/JVM cold-start latency. At that revision, a synchronous pipeline used only for sessions also paid the setup cost. The [direct entry measurements](performance-audit.md#the-entry-to-a-direct-pipeline) compare the later change that defers binding until first direct use. The two-fork results and full ranges remain archived; do not subtract different probes to derive an exact amortization point or production capacity. Main media cases use prebuilt immutable frames, excluding their constructors and codecs. Broader session/async allocation and media-construction optimizations remain separate experiments.

### Reading the metrics

API names, case IDs, units and hashes remain literal in both languages for reproduction; the surrounding text and labels explain their meaning.

| Metric | Meaning and interpretation |
| --- | --- |
| `ns/op` | Mean wall time per declared benchmark operation; lower is better. Probe boundaries include their stated checks and differ between steady-state and construction work. |
| `B/op` | GC-profiler allocated bytes normalized by benchmark operations, including timed harness work; lower is better. This is not retained heap or an exact physical-object count. |
| `frames/s` | Validated whole-loop output rate at one frame outstanding, including caller acknowledgment; higher is better. This is not saturated throughput. |
| `p50` / `p95` / `p99` | Measured latency sample percentiles under the declared timer; lower is better, without an SLA guarantee. The peer tables take the median of per-process percentiles, not a pooled percentile. |
| Process CPU, `ns/frame` or `µs/frame` | Process CPU time divided by validated output count, including harness, checks, acknowledgment and runtime work. It is neither wall latency nor method duration. |
| Peak `RSS`, MiB | Sampled process-resident memory, including runtime, dependencies and harness buffers; brief peaks can be missed. It is not allocated B/op or retained heap. |
| Paired C/B | Within one ABBA block, the mean of two candidate fork means divided by the mean of two baseline fork means; lower is better. Reported reduction is `100 × (1 − mean block ratio)`, using the arithmetic mean of all three block ratios, not a ratio of global column means. |
| Fork/block ranges | As labelled, the range of six fork means or three paired-block ratios; neither is a confidence interval or a significance claim. Iterations within one fork are not independent replications. |
| `W=1` | One frame outstanding in the queued comparison/session control; this does not establish saturated throughput or production capacity. |
| Construction cost | Fresh-pipeline build or build-plus-first-call work after JVM warmup, with two forks per side/scenario; not operating-system/JVM cold startup and not a main acceptance target. |

## What the comparison measures

The [protocol](../comparison/protocol.md) fixes immutable numeric work and an independent output oracle. One pipeline/session admits **one outstanding frame**. Every application stage creates the same numeric transformation. OminiCat uses `PipelineSession`, Pipecat its native queued processors, and Camel single-consumer SEDA. Native lifecycle and metadata differences remain included; this is not feature or backpressure equivalence.

Every process warms for three seconds and measures for five seconds. Framework order rotates between processes. Throughput covers the complete validated client loop. Per-input terminal latency starts before construction/submission and stops after output validation, before caller acknowledgment. It therefore has a different boundary from whole-loop throughput.

Five-process medians and observed min–max ranges are retained; ranges are not confidence intervals. W=1 rate is not saturated capacity or production sizing. Models, codecs, network exchanges and audio quality are outside this profile. The collector validates every output, nonce, count, sequence, transformed value, timer binding and cleanup result. Missing, duplicated, modified, failed or mixed-source observations prevent publication.

An exact, pre-touched 16 MiB sample buffer holds at most 2,000,000 observations. Overflow fails collection rather than silently sampling or truncating. The parent samples process RSS every 50 ms and reports whole-process and measurement-phase peaks separately. RSS includes the runtime, dependencies and common buffer, is not B/op or retained heap, and can miss brief peaks. Java uses `-Xms128m -Xmx512m`; Python has no corresponding managed-heap limit. OS-reported host memory, CPU affinity and readable cgroup limits are recorded separately.

## CPU, allocation and GC

The [Ubuntu diagnostic report](../reports/comparison/linux-ubuntu24-java17-2026-10-31/profiles/README.md) and [CentOS diagnostic report](../reports/comparison/linux-centos9-java17-2026-10-31/profiles/README.md) were captured in **additional instrumented processes**. Their timings do not enter the 90-process matrix.

Java JFR covers process startup, warmup, the measured loop, harness work and teardown. It requests 64-frame capture/export and 1 ms execution sampling. The renderer preserves supplied stacks and reports sampled weights and GC pause timelines. Ubuntu's OminiCat capture contains 41 CPU samples, 445 allocation samples and three collections; the GC pause sum is 4.876 ms and its largest per-collection pause sum is 2.580 ms. CPU samples are sparse observations, not method durations. Allocation weights are estimates, not retained heap or exact bytes per operation.

Pipecat cProfile captures only the measured event-loop phase, after warmup and before teardown. Its deterministic call self times include exposed waits/system calls and do not resolve native internals. They are not Java CPU samples or a cross-language B/op axis. Zero sampled events do not prove absence in another workload or below sampling thresholds.

To inspect the whole exported stacks, use [Ubuntu CPU](../reports/comparison/linux-ubuntu24-java17-2026-10-31/profiles/ominicat/cpu-flamegraph.svg), [Ubuntu allocation](../reports/comparison/linux-ubuntu24-java17-2026-10-31/profiles/ominicat/allocation-flamegraph.svg) and the per-framework diagnostic indices above. Numeric observations, original archive hashes, tool hashes and exact publication changes are recorded in the [publication provenance](../reports/comparison/linux-ci-41222330745.json).

## Run the Linux workflow

The [comparison workflow](../.github/workflows/framework-comparison.yml) runs on demand through `workflow_dispatch`. Ubuntu uses a native runner; CentOS uses its native RPM Python/JDK inside the official digest-pinned image. Each job completes all 45 cells, separate diagnostics and allowlisted/checksummed publication before uploading. The job summary includes four-stage medians and artifact instructions. Artifacts expire after 30 days; use the committed baseline until a relevant source or workload change calls for new evidence.

Actual distribution and architecture are checked, and context is bound to the measured Git revision and kernel. Manifests include actual JDK/Python versions, CPU model, libc, dependency inventory, source hashes, affinity and readable cgroup limits. Shared hosted runners have no exclusive CPU isolation. CI collects evidence without imposing fixed throughput thresholds or automatically replacing recorded headline values.

## Reproduce on Linux

Use an actual Java 17 JDK, CPython 3.12 and the native dependencies listed in the [comparison guide](../comparison/README.md#linux-ci). Run builds and measurements serially on the same host:

```sh
./mvnw -B -ntp -pl ominicat-core -am install -DskipTests
./mvnw -B -ntp -f comparison/benchmarks/pom.xml clean verify
python3.12 -m venv reports/local/framework-env
reports/local/framework-env/bin/python -m pip install -r comparison/requirements.lock
reports/local/framework-env/bin/python comparison/run.py \
  --java "$JAVA_HOME/bin/java" --python reports/local/framework-env/bin/python \
  --output reports/local/framework-run
reports/local/framework-env/bin/python comparison/report.py \
  reports/local/framework-run reports/local/framework-publish
```

The [same guide](../comparison/README.md#separate-diagnostic-profiles) gives separate JFR/cProfile and allowlisted packaging commands. Use new output folders; collection refuses stale results. Raw JFR, profiler dumps, environments and private logs stay local.

## Rebuild the explanatory figures

The [derived data](assets/framework-costs.json) retains all five observations per metric, both source manifests and suite hashes. It is recomputed from the same 90 archived Linux processes, not a new measurement or an optimization experiment. The exporter validates every raw file before calculating ratios and CPU cost; the SVG embeds the derived-data hash, and the PNG inventory binds each preview to its SVG.

Using the environment installed from [comparison/requirements.lock](../comparison/requirements.lock), plus `rsvg-convert` for PNGs:

```sh
python scripts/render_performance_explainer.py
python scripts/localize_readme.py
python scripts/render_doc_previews.py
```

CI runs `python3 scripts/render_performance_explainer.py --check` and the preview check using only the standard library. It rejects altered/missing raw evidence, stale derived data and a CPU figure bound to different data. Path topology is reviewed against the pinned source links above; this numerical check does not certify a causal explanation.

## Controlled Java mechanisms

The [mechanism report](../reports/mechanisms/java17-2026-11-02/README.md) adds a separate Ubuntu 24.04 / Java 17 experiment with twelve fresh JMH processes. Four path cells compare real public synchronous APIs, inline or behind exactly the same bounded queue/worker/acknowledgment implementation. Two component cells compare a prepared Exchange identity against the pinned SEDA correlated-copy call. The [protocol](../comparison/mechanism-protocol.md) defines exact output, execution-thread and post-output-failure oracles; these are executable experiments, with no production runtime changes.

[![Execution, common handoff and isolated Exchange-copy costs](assets/previews/mechanism-costs.png)](../reports/mechanisms/java17-2026-11-02/costs.svg)

For this four-stage workload, inline OminiCat / Camel summaries are 66.34 / 1,122.60 ns/op and 368 / 1,624 B/op. The common handoff raises wall-time summaries to 20.59 / 21.54 µs/op; its observed increment is about 20.52 / 20.42 µs/op within each framework. That is the complete handoff package, including waiting, allocation and confirmation. It is not a pure context-switch or lock measurement. Whole-process CPU iteration ranges overlap in handoff mode, so their small central difference does not establish a CPU advantage.

The prepared correlated-copy probe records 88.16 ns/op and about 704 B/op, versus 12.36 ns/op and near-zero allocation for its identity control. It excludes source construction and SEDA queue/latch/result-copy-back work. The inline path difference remains without SEDA; neither that difference nor this isolated copy cost can be summed into an attribution of the old native queued result. JIT, object escape, caching and GC can change with the complete execution path.

The report retains two fork means, every iteration, CPU/allocation/GC diagnostics, source/JAR/dependency hashes and earlier complete measurement bundles from attempts whose diagnostics failed or were cancelled. Shared-runner observations provide no confidence interval, p99, RSS, media/model capacity or universal framework ranking. The separate [prompt optimization](performance-audit.md) has its own paired before/after evidence; it is not an optimization of these numeric-frame paths.

## Other probes and comparisons

`scripts/profile.sh quick reports/local/profile` runs synchronous JMH, its allocation profiler, bounded concurrent load and JFR. `full` uses longer forks/warmup/measurement. Use a Linux recording with matching source, host, JDK, worker backend, heap, stage count and payload before publishing B/op or an optimization result. The queued peer matrix above does not supply a Linux synchronous-dispatch or concurrent-saturation headline.

For a separate loopback transport probe, start the default container and run:

```sh
java -jar ominicat-server/target/ominicat-server.jar --config config/demo.yaml
# In another terminal:
java scripts/WebSocketLoad.java ws://127.0.0.1:8080/ws 32 5000
```

This warms each connection for 100 frames and times from `sendText` to matching response. It has a different workload and timing scope from numeric kernel dispatch. Slow peers, TLS, large payloads, independent arrivals and actual provider chains need their own probes.

The separate [on-demand profile workflow](../.github/workflows/performance.yml) runs Linux profiling on Java 17 and 21 through `workflow_dispatch` and retains allowlisted artifacts for 30 days. Its success means collection and validation completed. Reuse archived evidence until a relevant source or workload change warrants another run. Proposed experiments and their acceptance boundaries are in the [iteration plan](iteration-plan.md).

For changes, retain raw observations and report uncertainty alongside throughput, latency and allocation. A matching before/after experiment is needed to attribute an improvement; the existing framework comparison is not an optimization ablation or a model-latency claim.
