<!-- ominicat-language-nav -->
[简体中文](zh-CN/plugins.md) · **English**
<!-- /ominicat-language-nav -->

# Add a plugin

A plugin depends on `io.ominicat:ominicat-core:0.1.0-SNAPSHOT`. Build and install this checkout first with `./mvnw install`; artifacts are not yet published to Maven Central.

```java
package example;

import io.ominicat.core.*;
import io.ominicat.core.spi.ProcessorFactory;
import java.util.Map;

public final class PrefixFactory implements ProcessorFactory {
    public String type() { return "prefix"; }
    public Processor create(Map<String, String> options) {
        String prefix = options.getOrDefault("value", "[event] ");
        return (frame, next) -> {
            if (frame instanceof Frame.Text text) next.accept(new Frame.Text(prefix + text.text()));
            else next.accept(frame);
        };
    }
}
```

Add this line to `META-INF/services/io.ominicat.core.spi.ProcessorFactory` in the plugin JAR:

```text
example.PrefixFactory
```

Place the plugin and its dependencies on the application's classpath. To extend the standalone shaded distribution:

```bash
java -cp 'ominicat-server/target/ominicat-server.jar:plugins/*' \
  io.ominicat.server.OminiCat --config config/custom.yaml
```

```yaml
stages:
  - type: prefix
    options:
      value: "[event] "
```

Use `ProcessorFactory.isValidType(name)` to check a type before registration. A type has 1 to 64 ASCII characters, begins with a lowercase letter and may continue with lowercase letters, digits, `.`, `_` or `-`. Stage configuration and capability descriptions apply the same check. A valid name can still be unregistered.

The registry rejects duplicate plugin names. Factories must create fresh processor state per session, reject unknown/invalid options and release resources in `close()`. The server performs create/close preflight before binding. Avoid network requests during construction; perform owned I/O during processing/startup callbacks instead.

Return a distinct processor on every `ProcessorFactory.create` call, even for two identical stages within one session. A lambda that captures nothing can return the same object each time. For a stateless stage, use `new` with a named implementation as in `EchoFactory`. The server checks raw identities within one preflight and again within each session, before adding decorators. A duplicate fails construction and each previously acquired instance is closed once in reverse order. The preflight diagnostic names both stage numbers without including option values. Factories remain responsible for isolation across sessions and across preflight runs.

Before binding, preflight runs synchronously. After upgrade, a fresh session worker invokes the factories. Give each blocking operation its own deadline. A turn `interrupt` clears queued input and schedules a reset before replacement input runs, allowing the session factory to finish. Session cancellation interrupts construction and checks for closure between stages. A factory that throws must release resources it has acquired. The server closes previously returned processors in reverse order. A factory that ignores cancellation retains admission until cleanup finishes.

## Factory concurrency

A registry keeps calls to `type()` and `create(options)` serialized across legacy factories in that registry. A factory may call back into the registry on its own thread. Avoid waiting for another thread to run a legacy callback while holding this slot. Registry lookups, listing types and the optional `describe(options)` callback can proceed during construction.

Implement [`ConcurrentProcessorFactory`](../ominicat-core/src/main/java/io/ominicat/core/spi/ConcurrentProcessorFactory.java) only if simultaneous calls are safe, including multiple calls on the same instance. Each new processor must own its mutable state. This opt-in applies to factory callbacks only. It grants no additional thread access to a processor or output sink. Keep the existing `ProcessorFactory` service registration. Descriptions remain independent of this opt-in.

The WebSocket server calls `PluginRegistry.createInterruptibly` during session construction. Closing a session can stop a wait for a legacy factory without cancelling the callback holding the lock. Once a callback has started it must cooperate with interruption. Direct `create` calls retain the original uninterruptible wait. Preflight remains synchronous.

The server can limit all post-upgrade construction with [`initializationTimeoutSeconds`](configuration.md). Factories must still release their own partially allocated resources on interruption. The server closes processors that were already returned.

An optional `resetTimeoutSeconds` limits the wait for the previous call, cancellation actions and `onInterrupt()` hooks. A terminal close can interrupt any of them. Plugins should still stop promptly and release their resources. The timer cannot force a blocking plugin to return.

## Optional capability declarations

I1a adds the optional `DescribedProcessorFactory` interface; existing `ProcessorFactory` implementations and ServiceLoader registrations remain valid. Implement `describe(options)` to return an immutable `ProcessorDescription` for the supplied configuration. `PluginRegistry.describe(type, options)` does not call `create`; `requireDeclaredCapabilities(type, options, required)` rejects both known unsupported and unknown requirements. These are explicit binding-time operations, not per-frame checks.

Keep descriptions free of processor creation, network calls, credential resolution and option-value disclosure. The registry does not cache descriptions by type. Third-party code remains trusted Java code, not sandboxed code. A capability declaration is not a verified behavior result, full option validation or proof that a remote model is available.

The [capability guide](plugin-capabilities.md) includes runnable checks and the precise utterance-final versus pre-boundary-partial transcription profiles. Ordinary creation and server preflight remain unchanged; no YAML, WebSocket or Studio field enables this check automatically.

## Streaming callbacks

Implement `AsyncProcessor` when a provider returns results on its own threads. `processAsync` starts or feeds the operation and returns promptly. Retain its `AsyncEmitter`, not a synchronous `FrameSink`:

```java
if (!emitter.tryEmit(transcript)) {
    // Explicit backpressure: pause the source or terminate this operation.
}
// When no further callbacks can arrive for this invocation:
emitter.complete();
```

Register a provider cancellation handle with `emitter.onCancel(...)` during the initial invocation, propagate provider errors with `fail(...)`, and enforce a provider deadline. Finalizing an emitter is idempotent. Late emissions after interruption/completion are rejected. The kernel schedules accepted outputs at the next stage on the session worker.

A later turn interruption can discard input queued during a cancellation action, but lets that once-only action finish. A failing action stops the session even if a newer turn has arrived. A terminal `close()` can interrupt the action and retains any cleanup failure. Give each action its own finite deadline.

Capabilities vary by adapter. Declare them in the plugin's documentation: input/output formats, streaming direction, channel mapping, timestamp origin, partial/final semantics, limits, deadlines and cancellation behavior. A file-transcription HTTP endpoint must not be advertised as a streaming ASR connection.

## Composition

Use `ParallelProcessor` for independent branches with bounded ordered join, `FallbackProcessor` for pre-output failover, and `AsyncOutlet` for an independently bounded destination. Resource cleanup remains owned by the composing node. Persistent acknowledgment, deduplication and retry policy belong in a destination plugin that uses envelope IDs and external storage.

When an adapter catches an interruption, rethrow it, preserve the cause when wrapping it or restore the thread interrupt flag. Discarding both the flag and cause makes interruption indistinguishable from an ordinary failure. See [fallback behavior](architecture.md#composition-and-failure).

See [architecture](architecture.md), [configuration](configuration.md), [wire protocol](protocol.md) and the [provider reference](../ominicat-providers/README.md).

The [cross-project integration proposal](integration-contracts.md) separates implemented I1a declarations from planned richer descriptions, compatibility fixtures, versioned result codecs and run/checkpoint manifests. The remaining contracts are not configuration fields or runtime guarantees; I1a leaves the existing factory SPI methods unchanged.

The [temporal/annotation proposal](temporal-annotations.md) defines separate future semantics for source-bound ranges, segment changes and independent annotations. A capability description or registered wire type must not advertise those operations as implemented without executable conformance evidence.
