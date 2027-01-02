<!-- ominicat-language-nav -->
[简体中文](README.zh-CN.md) · **English**
<!-- /ominicat-language-nav -->

<p align="center">
  <a href="docs/assets/banner.svg"><img src="docs/assets/previews/banner.png" alt="OminiCat — high-performance multimodal pipelines for Java 17+" width="100%"></a>
</p>

<p align="center">
  <a href="https://github.com/g5n-dev/ominicat/actions/workflows/ci.yml"><img src="https://github.com/g5n-dev/ominicat/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <img src="https://img.shields.io/badge/Java-17%2B-d5f68b?labelColor=19201c" alt="Java 17 or newer">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache%202.0-d5f68b?labelColor=19201c" alt="Apache 2.0 license"></a>
</p>

<p align="center"><strong>High throughput. Measured latency. A small Java kernel.</strong><br>
<a href="#quick-start">Quick start</a> · <a href="#deployment-architecture">Deployment</a> · <a href="docs/architecture.md">Architecture</a> · <a href="docs/plugins.md">Build a plugin</a> · <a href="#linux-performance-on-java-17">Performance</a> · <a href="#linux-profiles">Profiles</a></p>

OminiCat is a **high-performance Java microkernel for multimodal conversation pipelines**. Embed it in an application or run it as a standalone WebSocket container. Typed frames connect transport, speech, language, vision, and conversation processors through a small plugin contract.

**Status:** early 0.1 development preview. APIs and configuration may evolve. The repository includes executable tests and reproducible profiling tools; the recorded kernel baseline is not a production capacity claim.

**Runtime:** Java 17 is the minimum for building and running every module. Java 21+ automatically uses virtual workers. See [Java compatibility and verification](docs/java-compatibility.md).

[Java 17 verification](reports/verification.md): **297 passing runtime tests** and 512-seed lifecycle checks. CI verifies Java 17, 21 and 25, the runnable distribution and container lifecycle.

## Linux performance on Java 17

The published comparison runs **OminiCat, Pipecat 1.15.0 and Apache Camel 4.22.2 LTS** on Linux. Both environments passed their complete matrices: **90 fresh processes and 17,406,385 validated measured outputs**. Models, network and codecs are outside this numeric-frame workload; native runtime, scheduling, frame allocation and output validation remain included.

### Ubuntu 24.04 / native x86_64

Four available logical processors, AMD EPYC 9V74, Temurin 17.0.21 and CPython 3.12.15. Four application stages, one outstanding frame (**W=1**):

| Framework | Frames/s · W=1 | Terminal p99 | Sampled peak process RSS |
| --- | ---: | ---: | ---: |
| **OminiCat** | **49,084** | **17.30 µs** | 144.1 MiB |
| Pipecat 1.15.0 | 5,300 | 220.35 µs | **93.5 MiB** |
| Apache Camel 4.22.2 LTS | 42,756 | 20.41 µs | 188.7 MiB |

[![Ubuntu Linux framework execution, throughput and tail latency](docs/assets/previews/ubuntu-comparison.png)](reports/comparison/linux-ubuntu24-java17-2026-10-31/overview.svg)

Each cell contains five independent processes, each with three seconds warmup and five seconds measured. Tables show medians; plots retain observed min–max ranges. W=1 frame rate measures a closed client loop, not saturated throughput or production session capacity. RSS includes each runtime, dependencies and a common 16 MiB sample buffer; it is not framework-only allocation or B/op.

### CentOS Stream 9 / container user space

Four available logical processors, AMD EPYC 9V45, distribution OpenJDK 17.0.20.1 and CPython 3.12.15. The official image is digest-pinned and shares its Ubuntu runner kernel.

| Framework | Frames/s · W=1 | Terminal p99 | Sampled peak process RSS |
| --- | ---: | ---: | ---: |
| **OminiCat** | **66,567** | **12.44 µs** | 145.3 MiB |
| Pipecat 1.15.0 | 10,019 | 130.88 µs | **88.0 MiB** |
| Apache Camel 4.22.2 LTS | 59,527 | 13.78 µs | 188.9 MiB |

Compare frameworks within each environment. The jobs use different CPU models and JDK builds, so the two tables do not isolate operating-system effects. Pipecat has lower process RSS in both recorded profiles.

<details>
<summary>View the CentOS comparison figure</summary>

[![CentOS Stream 9 user-space framework comparison](docs/assets/previews/centos-comparison.png)](reports/comparison/linux-centos9-java17-2026-10-31/overview.svg)

</details>

[All Linux figures, ranges and raw processes](reports/comparison/README.md) · [Recorded CI run](https://github.com/g5n-dev/ominicat/actions/runs/41222330745) · [Reproduce](comparison/README.md) · [Automatic Linux workflow](https://github.com/g5n-dev/ominicat/actions/workflows/framework-comparison.yml).

## Microkernel architecture

The kernel keeps execution mechanisms separate from capabilities. Applications can call a typed pipeline directly or open a bounded session; the standalone container adds Netty transport, wire codecs and YAML assembly. Conversation logic and provider adapters remain optional modules.

[![Microkernel boundaries, embedding and container assembly](docs/assets/previews/architecture-overview.png)](docs/assets/architecture-overview.svg)

## Deployment architecture

Choose the deployment boundary around your application. The core, conversation and provider modules are libraries that run together in one JVM; each processing stage does not need its own service.

| Shape | When to use it | What you deploy and own |
| --- | --- | --- |
| Embedded Java runtime | An existing backend or worker owns transport and application state | Add `ominicat-core` and the required plugins to the application. Create a fresh pipeline per session; the application owns admission, authentication, persistence and shutdown. See [embedding](#embed-the-runtime). |
| One standalone instance | A browser/client needs the bundled WebSocket protocol and Studio | Run the server JAR or Docker image with YAML configuration. Each WebSocket gets isolated processors, a bounded session queue and a worker. Start here, then measure your actual media/provider workload. |
| Multiple standalone instances | New sessions need to be distributed across processes or hosts | Deploy independent instances behind a WebSocket-capable load balancer. Routing, fleet-wide quotas, durable state and recovery belong to the application/infrastructure. OminiCat has no built-in cluster coordinator. |

### Standalone service topology

[![Client, gateway, independent runtime instances and external model services](docs/assets/previews/deployment-topology.png)](docs/assets/deployment-topology.svg)

Use one instance initially; the second illustrates independent replicas. The gateway terminates TLS and implements application identity, tenant routing and quotas. Keep the runtime listener on a private network. Serve Studio and `/ws` on the same browser origin; preserve the external `Host`, `Origin`, WebSocket upgrade and `Sec-WebSocket-Protocol` headers. Configure `tokenEnv` behind a proxy, and keep credential-bearing headers out of access logs. The server's bearer token is a shared service credential, not a user-account system. See [authentication and browser origins](docs/configuration.md#authentication-and-browser-origins).

Model services run separately and scale according to their own limits. Select each provider's endpoint, model and credential environment-variable name in YAML. Durable conversation storage is optional application integration: snapshot APIs do not automatically connect to a database, restore a WebSocket session or replay external effects.

### Example: a voice support service in YAML

For a customer asking a spoken question, deploy a gateway and one OminiCat conversation service, then connect three independently operated model services. The gateway forwards the browser's WebSocket; the conversation service owns the turn and calls ASR → LLM → TTS through its configured stages.

| Service / component | Processing responsibility | Configuration location |
| --- | --- | --- |
| Gateway | Forward the same-origin Studio, HTTP and WebSocket traffic | `services.gateway` in [Compose](deploy/voice-assistant/compose.yaml), plus [NGINX routing](deploy/voice-assistant/gateway.conf) |
| Conversation service | Isolate sessions, buffer PCM until `turn_end`, gate duplicate transcripts and compose bounded prompts | `services.conversation` and the ordered `stages` in [runtime YAML](deploy/voice-assistant/runtime.yaml) |
| ASR service | Accept a multipart WAV utterance at `/v1/audio/transcriptions`; return final transcript JSON | `openai-transcribe` → its own `baseUrl`, `model`, `apiKeyEnv` |
| LLM service | Accept prompt messages at `/v1/chat/completions`; return SSE text chunks and `[DONE]` | `openai-chat` → its own endpoint/model/credential |
| TTS service | Accept the completed reply at `/v1/audio/speech`; return 24 kHz mono PCM16 | `openai-speech` → its own endpoint/model/credential |

The two YAML files describe different boundaries. This excerpt from `compose.yaml` shows **which processes run and which runtime configuration they load**; the complete file also declares the network, gateway configuration and credential environment variables:

```yaml
services:
  gateway:
    image: nginx:stable-alpine
    ports:
      - "127.0.0.1:${OMINICAT_GATEWAY_PORT:-18088}:8080"
    depends_on:
      - conversation
  conversation:
    image: ${OMINICAT_IMAGE:-ominicat:voice-example}
    build:
      context: ../..
    command: ["--config", "/app/config/voice-service.yaml"]
    configs:
      - source: pipeline
        target: /app/config/voice-service.yaml
configs:
  pipeline:
    file: ./runtime.yaml
```

The corresponding `runtime.yaml` excerpt shows **how one conversation is processed and which external service handles each step**. Gate and prompt stages run inside the conversation process:

```yaml
host: 0.0.0.0
port: 8080
tokenEnv: OMINICAT_TOKEN
stages:
  - type: openai-transcribe
    options:
      baseUrl: https://asr.example.invalid/v1
      model: replace-with-asr-model
      apiKeyEnv: ASR_API_KEY
  - type: transcript-gate
  - type: prompt-template
    options:
      inputSpeaker: user
      role: assistant
      instruction: "Answer the customer's latest question briefly. Do not invent account or order information."
      maxTurns: "16"
  - type: openai-chat
    options:
      baseUrl: https://llm.example.invalid/v1
      model: replace-with-chat-model
      apiKeyEnv: LLM_API_KEY
  - type: openai-speech
    options:
      baseUrl: https://tts.example.invalid/v1
      model: replace-with-speech-model
      apiKeyEnv: TTS_API_KEY
      voice: alloy
```

Use the [complete example and startup guide](docs/voice-service-deployment.md), which includes per-service deadlines and size limits. Replace all placeholder endpoints/models and select a supported voice; ASR, LLM and TTS are operator-supplied compatible services, not model servers installed by Compose. Set `OMINICAT_TOKEN`, `ASR_API_KEY`, `LLM_API_KEY` and `TTS_API_KEY` in the deployment environment. Compose expands its own variables; mounted runtime YAML uses literal endpoint/model values, with environment lookups only through `tokenEnv` and `apiKeyEnv`. Separately addressed providers require HTTPS.

The example publishes local HTTP on `127.0.0.1:18088`; add HTTPS/WSS and application identity before external deployment. ASR works on complete utterances and TTS returns completed-turn audio. Incoming transcript history is bounded; assistant replies, order lookups and durable recovery require application integration. The example is checked with three local protocol fixtures and a gateway probe, not a live-provider trial.

### Run the container

From the repository root, with Docker available and `OMINICAT_TOKEN` already set to a nonempty secret in your shell environment:

```sh
docker build -t ominicat:local .
docker run --detach --rm --name ominicat \
  --publish 127.0.0.1:8080:8080 \
  --env OMINICAT_TOKEN ominicat:local
curl --fail --retry 30 --retry-connrefused --retry-delay 1 \
  http://127.0.0.1:8080/health
curl --fail -H "Authorization: Bearer ${OMINICAT_TOKEN}" \
  http://127.0.0.1:8080/metrics
docker stop ominicat
```

The first probe retries during startup; stop the container when finished. The [Dockerfile](Dockerfile) defaults to Java 17 and a non-root user. Its [container configuration](config/container.yaml) listens on `0.0.0.0:8080` inside the container, requires `OMINICAT_TOKEN` and runs credential-free `echo`; the host port above is restricted to loopback. For a real pipeline, mount your YAML read-only, select it with `--config /app/config/runtime.yaml` after the image name, and inject the referenced provider credentials through your deployment's secret mechanism. Configuration and classpath plugins load at startup and require a restart to change. [Configuration and plugin launch options](docs/configuration.md#deployment-and-embedding).

### Scaling, state and operations

- **Route connections, preserve ownership.** An established WebSocket stays on its owning instance. A reconnect creates a new session, even on the same instance; load-balancer affinity alone does not restore conversation state. Applications needing recovery must define identity, snapshot storage, restore and external-effect handling. Route Studio's `/api/runtime` and `/api/activity` to the instance being inspected, or build external aggregation; both views are local to one process.
- **Size each instance from workload evidence.** Tune instance-level `maxSessions` and `maxConnections` together with per-session `queueCapacity`, `maxFrameBytes` and provider limits. Include media payloads, JSON/Base64, queued output, JVM/native memory and model latency. Queue counts and numeric-frame benchmark throughput are not memory or production-capacity guarantees. Align proxy timeouts and client heartbeats with `idleTimeoutSeconds`, which measures inbound activity.
- **Observe capacity separately from liveness.** `/health` reports that the HTTP listener responds; it does not check provider availability or spare session capacity. Scrape authenticated `/metrics` per instance and track admitted sessions, live workers, rejected frames, failures and pending output bytes. Add application-specific readiness and provider checks where needed.
- **Plan session-aware rollouts.** First stop routing new connections to the old instance and let the application finish active sessions within its chosen deadline. Server shutdown closes sockets and cooperatively cancels workers; it does not automatically drain every conversation or migrate it. Set termination time for your plugins' cleanup and handle client reconnects explicitly.

[Runtime boundaries and lifecycle](docs/architecture.md) · [Configuration and limits](docs/configuration.md) · [Wire protocol](docs/protocol.md).

## Why the execution path stays small

For a linear synchronous chain, **OminiCat crosses the session queue once, then calls the stages on the same worker**. Typed frames travel through ordinary Java calls: adding a stage adds a processor invocation and its payload work, without adding another stage queue or coroutine task. External asynchronous results use a separate contract and re-enter the owner worker at the next stage.

The published comparison exercises these three concrete paths:

| Framework | Measured queued execution path | Costs retained |
| --- | --- | --- |
| **OminiCat** | One session FIFO → same-worker synchronous processor calls → terminal callback → bounded caller acknowledgment queue | Queue locking, per-stage generation checks, scoped sinks/continuations and newly transformed values |
| **Pipecat 1.15.0** | Worker input queue → each default queued application stage: input priority queue → input coroutine → processing queue → processing coroutine → next stage | Two persistent coroutine tasks per stage, native frame metadata, asyncio scheduling, output-event dispatch and the benchmark's immutable-payload guard; pipeline source/sink use direct mode |
| **Apache Camel 4.22.2 LTS** | One SEDA entrance → consumer → `route.process` chain → request/reply completion | Exchange copying/correlation and completion synchronization, plus route/lifecycle machinery; there is no SEDA queue per application stage |

[![The three measured framework execution paths](docs/assets/previews/framework-paths.png)](docs/assets/framework-paths.svg)

This gives OminiCat a small synchronous stage-to-stage path while keeping session ownership and cancellation explicit. Camel also executes its route behind one queue, so its difference cannot be explained by counting stage queues. The benchmark retains each framework's native public API, metadata and runtime rather than replacing them with a common scheduler.

Pipecat also exposes direct mode and Camel has a `direct:` endpoint; those modes are outside this queued comparison. [Pinned source and mode boundaries](docs/performance.md#why-the-measured-paths-differ).

| Four-stage Linux profile | OminiCat / Pipecat frame rate | OminiCat / Camel frame rate | Memory tradeoff |
| --- | ---: | ---: | --- |
| Ubuntu 24.04 | **9.26×** | **1.15×** | Pipecat's sampled process RSS is **35.1% lower** than OminiCat's |
| CentOS Stream 9 user space | **6.64×** | **1.12×** | Pipecat's sampled process RSS is **39.4% lower** than OminiCat's |

Ratios divide the five-process median rates within each job. OminiCat leads the recorded rate/latency medians; individual CentOS forks overlap with Camel in some cases. These are measured tradeoffs for W=1, not a claim that one framework wins every workload.

[![Stage-count scaling and measured process CPU cost](docs/assets/previews/framework-cost-scaling.png)](docs/assets/framework-cost-scaling.svg)

Across 1→16 stages, OminiCat retains about **97.8%** of its one-stage frame rate in each Linux job; Pipecat retains **18.0% / 19.0%**, and Camel **92.0% / 95.7%** on Ubuntu / CentOS. This is consistent with different stage-to-stage work, but does not isolate its causal share: runtime, allocation, the output oracle and acknowledgment also cost time. [All stage counts, CPU costs, source paths and counterexamples](docs/performance.md).

### Controlled mechanism verification

A separate **Ubuntu 24.04 / Java 17** experiment compares the real `Pipeline.process` and Camel `direct:` APIs, first inline and then behind the **same capacity-one queues, worker and return acknowledgment**. Every operation checks all four stages, its output and its execution thread. Twelve fresh JMH processes retain both fork means and every measured iteration.

The inline cell summaries are **66.34 / 1,122.60 ns/op** and **368 / 1,624 B/op** for OminiCat / Camel. With the common handoff they are **20.59 / 21.54 µs/op**: the shared handoff package dominates this tiny workload. Whole-process CPU ranges overlap in that mode. A separate prepared-Exchange copy probe records about **704 B/op**, excluding source construction, SEDA queueing and completion. These costs cannot be added together to explain the earlier native comparison.

[![Controlled Java execution, common handoff and Exchange-copy costs](docs/assets/previews/mechanism-costs.png)](reports/mechanisms/java17-2026-11-02/costs.svg)

[Complete results, CPU/allocation/GC profiles and all attempts](reports/mechanisms/java17-2026-11-02/README.md) · [Runnable protocol and failure controls](comparison/mechanism-protocol.md). This increment verifies mechanisms; it changes no production scheduler and makes no blanket framework-speed claim.

### Paired evidence for a structural improvement

The 2026 direct-path experiment bound immutable processor and successor references at construction time. Each stage invocation creates one fresh guarded object containing its owner, successor and output; `finally` detaches all three references. Filtering, ordered fan-out, nested calls and wrong-thread/retired-handle rejection remain checked. That experiment left session and asynchronous dispatch and generation fences unchanged.

[![Source-bound direct plan and invocation lifetime](docs/assets/previews/direct-state-final-structure.png)](reports/performance-audit/direct-state-2026-11-02/structure.svg)

One Ubuntu 24.04 / Java 17 job compared two actual core JARs through the same probe: **84 fresh JVMs, seven scenarios and three ABBA blocks**. Four-stage numeric dispatch went from **352 to 256 B/op**, a **27.27%** allocation reduction; the mean paired time ratio improved by **20.09%**. Envelope allocation/time improved by **8.39% / 3.57%**. Every changed direct scenario met the preregistered targets in every block. These are matched in-framework effects; the older cross-framework results above retain their recorded revisions and different oracle.

[![All paired structural results, fork means and block ratios](docs/assets/previews/direct-state-final-costs.png)](reports/performance-audit/direct-state-2026-11-02/costs.svg)

Read these units within their fixture: `ns/op` is timed work per operation; `B/op` is normalized allocation, not retained memory. Lower is better for both. Paired `C/B` divides the candidate block mean by the baseline block mean; percentage reductions use `100 × (1 − mean block ratio)`, averaging the three paired block ratios. The observed fork/block ranges are not confidence intervals. One request in flight does not measure saturated capacity. [Metric definitions and timing boundaries](docs/performance.md).

That revision added about **136 B** per four-stage build and **32 B** per build including first use in separate warmed-JVM probes. Synchronous pipelines used only for sessions also incurred that setup cost. [Complete source changes, initialization costs, CPU/allocation/GC profiles and the two rejected prototypes](reports/performance-audit/direct-state-2026-11-02/README.md). The measurements do not establish production capacity or a universal framework ranking.

The [current implementation](docs/performance-audit.md#the-entry-to-a-direct-pipeline) binds successors on the first direct call. Session-only pipelines skip this step. In a separate local Java 17 comparison, four-stage construction dropped from **288 to 128 B/op**. The full session including worker exit showed no clear timing change.

<details>
<summary>OminiCat's direct and queued execution paths</summary>

[![Direct synchronous calls and queued session execution with asynchronous re-entry](docs/assets/previews/execution-path.png)](docs/assets/execution-path.svg)

[Pipeline](ominicat-core/src/main/java/io/ominicat/core/Pipeline.java) binds direct successors on demand and allocates fresh scoped invocations. Envelope adapters retain their own guards and derivation work. [PipelineSession](ominicat-core/src/main/java/io/ominicat/core/PipelineSession.java) uses a lock and FIFO. Direct embedding omits session scheduling and leaves serialization/cleanup to the caller. Media constructors make defensive copies; transport JSON/Base64 has separate costs.

In the container, processor work runs on session workers. JSON decoding and connection assembly remain on Netty's I/O callbacks. The published Java 17 runs use platform workers; they do not measure a virtual-thread speedup.

</details>

### Bounded work and cancellation

Pending frames, active async invocations, branch workers/buffers and transport output each have their own limit. In an open session, an interrupt advances its generation, clears pending work and fences late callbacks. `finish()` waits for accepted work and outstanding async invocations; plugin cooperation determines how promptly cancellation completes.

[![Independent queue, asynchronous, branch and transport resource boundaries](docs/assets/previews/bounded-runtime.png)](docs/assets/bounded-runtime.svg)

[Source-backed architecture and lifecycle](docs/architecture.md) · [Performance mechanisms and measurement scope](docs/performance.md) · [Configuration and limits](docs/configuration.md).

<details>
<summary>How locks, cancellation and cleanup fit together</summary>

The session lock protects admission, queue state, generation and async handles. The owner worker calls processors, output sinks and cleanup after releasing that lock. Registry, branch, wrapper and transport synchronization have their own scopes, documented in the [lock table](docs/architecture.md#locking-and-callback-boundaries).

[![Session lock scope, worker execution and independent synchronization boundaries](docs/assets/previews/locking-boundaries.png)](docs/assets/locking-boundaries.svg)

`finish()` drains accepted work; `interrupt()` changes the generation of an open session; `close()` requests cooperative cancellation. Completion is published after cleanup. The server releases a WebSocket admission slot only after socket inactivity and logical worker completion.

[![Drain, cancellation, cleanup and the separate server-admission release gate](docs/assets/previews/session-lifecycle.png)](docs/assets/session-lifecycle.svg)

[Lifecycle guarantees, reference release and regression evidence](docs/architecture.md#lifecycle-cancellation-and-release).

</details>

## Linux profiles

The following **Ubuntu / Java 17** JFR diagnostics were collected in a separate instrumented run: **41 CPU stack samples, 445 allocation samples and three garbage collections**. Their scope includes JVM/framework startup, warmup, measurement, harness work and teardown. Sample counts are observations, not method-duration percentages; allocation weights estimate allocated bytes, not retained heap or exact B/op.

[![Ubuntu Java 17 sampled CPU leaf methods](docs/assets/previews/ubuntu-cpu-hotspots.png)](reports/comparison/linux-ubuntu24-java17-2026-10-31/profiles/ominicat/cpu-hotspots.svg)

[![Ubuntu Java 17 sampled allocation classes](docs/assets/previews/ubuntu-allocation-hotspots.png)](reports/comparison/linux-ubuntu24-java17-2026-10-31/profiles/ominicat/allocation-hotspots.svg)

[![Ubuntu Java 17 collection pause timeline](docs/assets/previews/ubuntu-gc-pauses.png)](reports/comparison/linux-ubuntu24-java17-2026-10-31/profiles/ominicat/gc-pauses.svg)

The recorded GC pause sum is **4.876 ms**, with a largest per-collection pause sum of **2.580 ms**. Sparse CPU samples and sampled allocations identify observations to investigate; they do not prove the causal contribution of an optimization. Instrumented timings are excluded from the 90-process comparison.

<details>
<summary>Full exported stacks and peer diagnostics</summary>

[Ubuntu CPU flame graph](reports/comparison/linux-ubuntu24-java17-2026-10-31/profiles/ominicat/cpu-flamegraph.svg) · [Ubuntu allocation flame graph](reports/comparison/linux-ubuntu24-java17-2026-10-31/profiles/ominicat/allocation-flamegraph.svg) · [Ubuntu OminiCat / Camel / Pipecat diagnostics](reports/comparison/linux-ubuntu24-java17-2026-10-31/profiles/README.md) · [CentOS diagnostics](reports/comparison/linux-centos9-java17-2026-10-31/profiles/README.md).

</details>

Relevant kernel, comparison, build and profiling changes trigger the Linux workflow for pull requests and main pushes. Each complete run publishes figures, raw numeric results, source/runtime manifests and checksums in a downloadable artifact retained for 30 days. The committed Linux baseline remains available independently of artifact expiry. [Collection and publication scope](comparison/README.md#linux-ci).

## Quick start

Install **JDK 17 or newer**, then build and run the credential-free demo:

```sh
git clone https://github.com/g5n-dev/ominicat.git
cd ominicat
./mvnw -B verify
java -jar ominicat-server/target/ominicat-server.jar --config config/demo.yaml
```

Open **[localhost:8080](http://127.0.0.1:8080)**. **OminiCat Studio** starts with a task execution board: inspect content, actual processing stages, observed outputs and animated handoffs, then enter the separate pipeline debugger to send text, a microphone utterance, images or transcripts. The default `echo` pipeline returns your input without an external model.

![OminiCat Studio operation overview](docs/assets/studio-overview.jpg)

[Studio guide and debugger](docs/studio.md) · [Three-stage offline example](config/studio.yaml) · [Browser and resource verification](reports/studio/README.md).

```sh
curl http://127.0.0.1:8080/health
curl http://127.0.0.1:8080/metrics
```

Using an existing Maven installation also works: `mvn -B verify` requires Maven 3.9 or newer.

## A kernel, with replaceable capabilities

The core owns frame flow, session scheduling, cancellation generations and processor lifecycle. Provider and transport dependencies remain in separate modules. YAML selects configured stages; the Java SPI discovers factories at assembly time. Each session owns its pipeline and linear execution worker.

| Module | Responsibility | Production dependencies |
| --- | --- | --- |
| `ominicat-core` | Frames, envelopes, pipelines, session lifecycle, plugin SPI | JDK only |
| `ominicat-conversation` | Bounded transcript windows, policies, prompt composition, optional media references | Core |
| `ominicat-providers` | Compatible model adapters, echo, energy-based VAD | Core, Jackson |
| `ominicat-server` | Embedded/standalone Netty container, YAML, browser playground | Runtime modules, Netty, Jackson YAML |
| `ominicat-benchmarks` | JMH, allocation measurements, queue-inclusive load driver | Core, JMH |

The open `Frame` interface supports application events alongside `Text`, PCM16 `Audio`, encoded `Image`, revision-aware `Transcript`, classified `Failure`, and explicit `Cancel` frames. Optional `FrameEnvelope` metadata preserves event, session, turn, correlation and causation identities through configured stages. See [architecture](docs/architecture.md) and the [wire protocol](docs/protocol.md).

## Configure a pipeline

```yaml
host: 127.0.0.1
port: 8080
queueCapacity: 256
maxSessions: 256
maxFrameBytes: 1048576
idleTimeoutSeconds: 60
stages:
  - type: echo
    options: {}
```

Swap stages without changing the kernel. For a model pipeline, select provider plugins and reference credentials through environment-variable names. Startup checks configured factories before binding; session state stays isolated. See [configuration](docs/configuration.md) for limits, authentication, and examples.

| Capability | Included behavior |
| --- | --- |
| Text and vision | OpenAI-compatible Chat Completions with streamed SSE text; encoded image input |
| Speech recognition | PCM utterance uploaded as WAV over HTTP, producing a final transcript |
| Speech synthesis | Text collected until a turn boundary, then returned as 24 kHz mono PCM |
| Voice activity | Deterministic RMS energy detector with configurable silence duration |
| Conversation state | Bounded final transcript windows, stable segment IDs, policy evidence, prompt templates |
| Media references | Optional source/producer-scoped range versions, explicit frame boundaries and bounded binary import/export; [Java API](docs/media-references.md) |
| Transport | JSON over WebSocket, explicit overload handling, bearer authentication, Prometheus metrics |

Speech recognition and synthesis adapters use **utterance/turn requests**. They do not provide continuous provider-native streaming ASR/TTS, WebRTC, acoustic echo cancellation, or automatic speaker diarization. The browser supports manual interruption. The [ASR/TTS interaction guide](docs/scenario-coverage.md) maps practical needs to technical mechanisms, runnable fixtures and remaining gaps, including assistant history and automatic barge-in.

Ready-to-edit configurations include [voice](config/voice.yaml), [interactive voice with 20 ms playback frames](config/voice-streaming.yaml), [vision](config/vision.yaml), [separate audio tracks](config/dual-stream.yaml), [transcript policies](config/conversation.yaml), and [a step sequence](config/steps.yaml).

## Embed the runtime

```java
import io.ominicat.core.Frame;
import io.ominicat.core.Pipeline;
import io.ominicat.core.SessionOptions;

public final class EmbedDemo {
    public static void main(String[] args) {
        var pipeline = Pipeline.builder()
            .add((frame, next) -> next.accept(frame))
            .build();

        try (var session = pipeline.openSession(
                SessionOptions.defaults(), System.out::println)) {
            if (!session.trySubmit(new Frame.Text("Hello, OminiCat."))) {
                throw new IllegalStateException("Session input is full or closed");
            }
            session.finish();
            session.completion().join();
        }
    }
}
```

Save the example as `EmbedDemo.java` and run `java --class-path ominicat-server/target/ominicat-server.jar EmbedDemo.java` after building the repository.

Processors can emit zero, one, or many frames. Blocking provider I/O runs on session workers. `finish()` drains accepted work; `interrupt()` fences stale emissions and prepares a new generation; `close()` cancels cooperatively and `completion()` joins cleanup. Construct a fresh pipeline for each session. A synchronous sink is valid only during its invocation and on its owning thread. External callbacks use `AsyncProcessor` through a session; handle `tryEmit()` rejection and terminate each invocation with `complete()` or `fail()`.

## Add a plugin

Implement one factory and register its class in `META-INF/services/io.ominicat.core.spi.ProcessorFactory`:

```java
package example;

import io.ominicat.core.*;
import io.ominicat.core.spi.ProcessorFactory;
import java.util.Locale;
import java.util.Map;

public final class UppercaseFactory implements ProcessorFactory {
    public String type() { return "uppercase"; }

    public Processor create(Map<String, String> options) {
        if (!options.isEmpty()) throw new IllegalArgumentException("uppercase accepts no options");
        return new Processor() {
            @Override public void process(Frame frame, FrameSink next) throws Exception {
                if (frame instanceof Frame.Text text) {
                    next.accept(new Frame.Text(text.text().toUpperCase(Locale.ROOT)));
                } else {
                    next.accept(frame);
                }
            }
        };
    }
}
```

The service file contains `example.UppercaseFactory`; a YAML stage with `type: uppercase` selects it. Factories validate options, create isolated state, and return processors that honor interruption and clean up resources. [Plugin development](docs/plugins.md) covers lifecycle and richer compositions.

## Measure what runs

```sh
# Tests, per-module HTML coverage, and a dependency inventory
./mvnw -B -Pcoverage,sbom verify

# Forked JMH + allocation profiling, bounded-session load, JFR and GC logs
./scripts/profile.sh quick reports/local/profile
```

The [Linux profiles above](#linux-profiles) expose the recorded execution and allocation costs. Use the [Linux comparison guide](comparison/README.md#linux-ci) to run the same three-framework matrix on GitHub, or reproduce it on your own Linux host. The [performance guide](docs/performance.md) explains timing boundaries, worker selection and how to compare changes.

## Documentation

- [Architecture and lifecycle](docs/architecture.md)
- [Configuration and deployment](docs/configuration.md)
- [Frame protocol and metadata](docs/protocol.md)
- [Plugin development](docs/plugins.md)
- [ASR/TTS interactions, technical abstractions and current limits](docs/scenario-coverage.md)
- [Immutable media references and import/export](docs/media-references.md)
- [Studio operation overview and pipeline debugger](docs/studio.md)
- [Performance methodology](docs/performance.md) and [Linux measurements](reports/comparison/README.md)
- [Performance audit and bounded prompt experiment](docs/performance-audit.md)
- [Iteration plan and acceptance criteria](docs/iteration-plan.md)
- [Cross-project integration contract proposal](docs/integration-contracts.md)
- [Temporal segment and annotation contract proposal](docs/temporal-annotations.md)
- [Conversation primitives](ominicat-conversation/README.md)

## License

[Apache License 2.0](LICENSE).
