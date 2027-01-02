<!-- ominicat-language-nav -->
[简体中文](../docs/zh-CN/validation/README.md) · **English**
<!-- /ominicat-language-nav -->

# Adversarial and sustained validation

The normal test suite includes deterministic concurrency/model tests and real local HTTP/TCP/WebSocket fault fixtures. The drivers here add sustained mixed-media validation and explicit opt-in live service checks. They do not use production conversation data.

## Sustained mixed-media probe

Build an immutable server artifact, then compile the observers/drivers against it:

```bash
./mvnw -pl ominicat-server -am clean package -DskipTests
mkdir -p reports/local/deep/classes reports/local/deep/soak
javac --release 17 -cp ominicat-server/target/ominicat-server.jar \
  -d reports/local/deep/classes validation/ValidationServer.java validation/Soak.java
```

Run the server with constrained memory. The extra observer binds only to loopback; it is validation instrumentation outside the production distribution:

```bash
java -Xms256m -Xmx256m -XX:MaxDirectMemorySize=128m -XX:NativeMemoryTracking=summary -Dio.netty.leakDetection.level=paranoid \
  -cp ominicat-server/target/ominicat-server.jar:reports/local/deep/classes \
  ValidationServer validation/soak.yaml 18082 > reports/local/deep/soak/server.log 2>&1
```

In another terminal, run 60 seconds of warmup followed by 20 minutes of measured traffic:

```bash
java -Xmx512m -cp ominicat-server/target/ominicat-server.jar:reports/local/deep/classes \
  Soak http://127.0.0.1:18081 http://127.0.0.1:18082 1200 60 64 reports/local/deep/soak
```

The probe maintains 64 persistent connections at approximately20 frames/s each plus4 connection-churn workers (100ms pause). Half the churn closures complete a WebSocket close handshake; the others abort TCP. Frames rotate through text, PCM audio, revision-aware transcripts, an encoded image and causal envelopes. Every response is checked against the serialized input; numeric JSON widths are normalized by parsing the sent representation. A persistent connection failure is recorded and never silently healed. The harness itself is preflighted with a short run before collecting sustained evidence.

Latency histograms are bounded:1µs buckets up to100ms, then1ms buckets, with overflow beyond10.1s; reported percentiles are bucket upper bounds. Measurement includes send/receive and payload validation, and is closed-loop/rate-limited. Churn latency excludes handshake time. Unexpected failures are counted separately and fail the run. This is a correctness/resource probe, not a saturation capacity benchmark.

The loopback observer records heap, direct buffers, Netty allocator memory, classes, platform threads, GC time, CPU and open file descriptors. Prometheus samples track active sockets, retained admission and live pipeline workers. On Java 17, session workers are platform threads and appear in this count. On Java 21+, session workers are virtual threads and are not included in the JDK platform-thread count. Full GC is requested once after warmup and once after draining to compare retained heap. Full-GC endpoints are validation-only. Persistent metrics, full-GC comparisons and post-drain class histograms complement one another; stable sampled memory alone does not prove absence of all leaks.

`soak-criteria.json` records exploratory guardrails before the run. The driver requires every persistent client to sustain at least10 successful validated frames/s, zero unexpected failures, and complete active/admitted/worker/output drain. The final analyzer checks all frame types were exercised, histogram/type counters balance, full-GC heap growth (8MiB), direct reservation growth (4MiB), and descriptor/platform-thread growth (8 each). These thresholds are local investigation limits, not production promises.

After the driver exits, stop the validation server and run the analyzer in a separate Python environment. Keep `server.log` local in the run directory. The analyzer looks for one `VALIDATION_READY` marker and counts `LEAK:` lines. A missing or ambiguous log leaves this check unknown and prevents a full pass. A zero count only covers warnings actually logged.

The analyzer requires the specified client counts, at least the requested warmup and measurement durations, and a per-client minimum based on requested seconds. Persistent and churn counts must match their respective latency histograms. A smoke run cannot qualify a larger workload. The summary reports observed `heapMaxBytes`. Record the direct-memory limit with the server command.

```bash
python -m pip install -r validation/requirements.txt
python validation/summarize.py reports/local/deep/soak reports/local/deep/analysis
```

Keep raw JFR, native-memory output and machine-specific logs under ignored `reports/local/`. Publish selected counters, workload, source/artifact hashes and actual failure counts. A 20-minute local run does not establish multi-day stability or a production SLA. The separate Java 17 compatibility regression uses 120 measured seconds and ten seconds of warmup; pass `validation/java17-soak-criteria.json` as the optional third analyzer argument instead of changing the historical 20-minute criteria.

Optional class-histogram diagnostics request additional GC. JFR captures the entire process around the measurement window, including warmup, drain and those diagnostics. NMT committed/reserved memory is not RSS; a256MiB heap limit is not a256MiB process-memory limit.

## Session construction on loopback

`transport/SessionRoundTrip.java` uses a new TCP connection for each exchange. It checks the upgrade, pong payload, exact text and `end` replies, close code `1000`, zero remaining resources and one close per created stage. The delayed fixture sleeps once in a factory. Run `python3 scripts/paired_transport.py reports/local/assembly.json --base reports/local/assembly-base --collect assembly` with two built server JARs. The [performance audit](../docs/performance-audit.md#session-construction-and-transport-timers) records the baseline revision, timing boundaries and uncertainty.

## WebSocket flush timing

Run `python3 scripts/paired_transport.py reports/local/flush.json --collect flush` against one built server JAR. `transport/BurstRoundTrip.java` installs each strategy after upgrade and checks the echo and all replies byte for byte. See [WebSocket flush tradeoffs](../docs/performance-audit.md#websocket-flush-tradeoffs) for the timing boundaries and limits.

## Offline example matrix

Run `python3 scripts/paired_transport.py reports/local/offline.json --base reports/local/offline-base --collect configured` with two built server JARs. `transport/ConfiguredRoundTrip.java` drives text, PCM, interruption, synthetic image transport and rolling evaluation using the shipped configurations. See [Offline examples over WebSocket](../docs/performance-audit.md#offline-examples-over-websocket) for the expected outputs and collection protocol.

## Full voice example

Run the [voice controls](../docs/performance-audit.md#voice-from-microphone-packets-to-synthesized-pcm) with `--collect voice-base` across two builds and `--collect voice-chunks` on one build. All three local HTTP fixtures require the synthetic configuration. The timing endpoint is verified audio on the client.

## Ordered background synthesis

The [overlap checks](../docs/performance-audit.md#processing-the-next-utterance-during-speech-synthesis) use `--collect speech-queue-off` across builds and `--collect speech-overlap` on one build. For pairs, `first` ends at validation of the second WAV by the transcription peer. `complete` includes both replies.

## Earlier speech during a later HTTP request

[Delivery checks](../docs/performance-audit.md#audio-delivery-during-the-next-provider-request) use `--collect upstream-off` across builds and `--collect upstream-wait` on one build. In `gap-` cases, `first` ends when the second PCM packet of the first turn passes verification. `complete` includes both replies.

## Provider queue wait

[Queue timing](../docs/performance-audit.md#waiting-for-a-provider-worker) uses `--collect queue-deadline-off` for the defaults and `--collect queue-deadline` for the 5000 ms limit. `QueueDeadlineTest` and `VoiceRecoveryTest` exercise expiration separately.

## Playing the last reply after END

From the repository root after packaging the server, `python3 scripts/verify_voice_completion.py "$BROWSER"` runs [four final playback checks](../docs/performance-audit.md#playing-the-last-reply-after-end) in a muted local Chromium executable. Use a synthetic microphone, the actual Studio worklet and loopback HTTP services. The probe does not record device input.

## Audio during a streamed chat response

The [first speech experiment](../docs/performance-audit.md#speech-before-the-final-chat-delta) uses `--collect first-speech-off` for the revision control and `--collect first-speech` for the delimiter comparison. The two-stage WebSocket fixture checks text, PCM bytes, positions, ordering and the number of HTTP requests. `VoiceRecoveryTest` covers the five-stage examples.

## Interactive voice configuration

`StreamingVoiceTest` holds a synthesis response open while the next chat sends 256 deltas. It checks complete delivery and interrupt replacement, including prompt history and sample positions. Separate cases expire a queued boundary while synthesis progresses and verify that text renews the chat clock while comments do not. Reconnect before the old HTTP response ends and check that a cancelled queue timer cannot affect a replacement turn. The following trial compares both example files at their published timeouts.

```sh
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
./mvnw -B -ntp -pl ominicat-server -am -Dtest=StreamingVoiceTest -Dominicat.testVoiceExampleTimeout=true -Dsurefire.failIfNoSpecifiedTests=false test
python3 scripts/paired_transport.py reports/local/streaming-example.json --collect streaming-example
python3 scripts/paired_transport.py reports/performance-audit/streaming-example-2027-01-02/paired.json
```

## From recording stop to playback

The `examples` browser profile holds the built server constant and times both YAML files. The `held` control waits five seconds before sending all measured PCM at once. Use the same browser and machine for all launches.

```sh
./mvnw -B -ntp -pl ominicat-server -am -DskipTests clean package
PYTHONPATH=scripts python3 -m unittest test_paired_studio_voice
python3 scripts/paired_studio_voice.py reports/local/voice-examples.json --profile examples --browser /path/to/chromium
python3 scripts/paired_studio_voice.py reports/local/voice-held.json --profile held --browser /path/to/chromium
python3 scripts/paired_studio_voice.py reports/performance-audit/studio-examples-2027-01-02/browser.json
python3 scripts/paired_studio_voice.py reports/performance-audit/studio-examples-2027-01-02/held.json
```

## Check the checker

`NegativeControl.java` provides deliberately wrong `corrupt` and `drop` fixtures on caller-selected loopback ports. Compile it with the other drivers, run a fixture with an observer port, then point a short `Soak` run at it. The corruption fixture must fail payload checks; the drop fixture must fail per-client progress checks even if errors arrive after the measurement stops. Its observer values are explicitly dummy values, so these controls are not resource measurements. [Recorded negative controls](../reports/deep/harness-controls.json) retain both expected rejections.

## Opt-in real compatible service

Copy `live-example.json` to an ignored `*.local.json` file, provide a test endpoint and the name of an already configured credential environment variable. Model fields are explicit. The probe makes one request per configured capability, with short synthetic input and bounded output; it does not auto-discover models or silently use a different account.

```bash
javac --release 17 -cp ominicat-server/target/ominicat-server.jar \
  -d reports/local/deep/classes validation/LiveCompatible.java
java -cp ominicat-server/target/ominicat-server.jar:reports/local/deep/classes \
  LiveCompatible validation/test.local.json reports/local/deep/live-result.json
```

Optional configuration fields are `vision: true`, `transcriptionModel`, `pcmFixture` (PCM16LE/16kHz/mono, at most10seconds), `speechModel`, and `voice`. The speech fixture should say “The blue cat has seven stars.” Text and vision checks use an exact marker and a solid blue image. Speech output must contain non-silent PCM; transcription must recover the known words. The results omit endpoint and credentials. Live-provider success applies only to configured capabilities and that endpoint/model at test time. No credential means no real-provider result.
