<!-- ominicat-language-nav -->
[简体中文](../docs/zh-CN/ominicat-conversation/README.md) · **English**
<!-- /ominicat-language-nav -->

# Conversation primitives

See the [adversarial verification matrix](../ominicat-providers/DEEP_VERIFICATION.md) for seeded interval, revision, evidence and snapshot checks.

`ominicat-conversation` adds bounded transcript state, configurable policies and prompt composition to the microkernel. It depends only on `ominicat-core`; it requires no network service or model credentials. State is transient and confined to one session. This module does not provide durable storage, automatic crash recovery or delivery guarantees.

## Optional media references

`io.ominicat.conversation.reference` provides immutable source/producer/segment-version values independently of the configured stages. `MediaReference` distinguishes half-open ranges, points and unknown positions; its PCM adapter counts samples per channel. `FrameBoundaryMap` uses explicit, strictly increasing integer-millisecond boundaries including the final end boundary. `MediaReferenceIO` offers bounded version-1 binary import/export with full Java `long` precision and strict UTF-8.

See the [API guide and examples](../docs/media-references.md) for source/fingerprint checks, limits and failure cases. Applications supply identities, verified source metadata and mappings. These types neither edit committed transcripts nor change the default WebSocket codec or kernel dispatch.

## Configured stages

The JAR registers three `ProcessorFactory` implementations through Java `ServiceLoader`. Each factory creates fresh state for each session.

```yaml
stages:
  - type: conversation-evaluator
    options:
      speaker: agent
      policyVersion: "document-v1"
      requiredPhrases: "hello,thank you"
      prohibitedPhrases: "unsupported guarantee"
      minimumQuestionRatio: "0.2"
      maxTurns: "256"
      maxTextChars: "8192"
      evaluateOnTurnEnd: "false"
```

This stage forwards input frames unchanged. A final `Transcript` commits a turn to the retained window; partial transcripts never enter it. Deduplication uses stable `segmentId`. Repeated finals with identical speaker, interval, text and role do not add a turn; confidence or revision changes do not overwrite the committed final. Conflicting final facts for a retained segment ID are rejected. Deduplication covers retained turns only. Speaker identity and domain role remain distinct fields. Confidence `-1` means unavailable. The convenience transcript constructor derives an ID from speaker and interval; adapters handling revisions should supply explicit IDs.

Before forwarding `Control(END)`, the stage emits an `EvaluationFrame`. Setting `evaluateOnTurnEnd: "true"` also emits a current-window evaluation before each `Control(TURN_END)`. Repeated boundary frames produce repeated evaluations. A control frame itself does not close a kernel session; the caller owns `finish()` and `close()`.

Policy matching is literal, case-insensitive, speaker-specific and confined to the retained window. Commas separate configured phrases; use the Java API for phrases containing commas. Each phrase option accepts up to 64 distinct entries. The optional question-ratio rule counts turns containing `?` or `？`; it is a punctuation heuristic. Rule scores range from zero to one. The aggregate is the mean of applicable scores. A missing target speaker or empty rule list produces `score: null`, rather than a passing score. Evidence includes up to eight excerpts per rule, speaker labels and transcript intervals.

A phrase rule stops after collecting its first eight matching turns. The question ratio still uses all turns of the target speaker. The window reuses a single immutable snapshot while unchanged. New commits, reset and validated restore replace or invalidate it. Every evaluation that includes user code still calls every configured rule with the complete snapshot.

With `evaluateOnTurnEnd` enabled and 1 to 129 built-in rules only, the first evaluation builds a per-session index. Each rule remembers how far it has searched for evidence within the retained window. It shares the window and remembers the next expiring turn when full. For nondecreasing starts, it tracks total and per-speaker speech unions. When the next turn covers the rest of the previous one, a queue retains a reference to the successor. If the previous turn extends farther, a separate queue and stack track coverage by all later turns. Each turn can contribute to only one queue, and only nested intervals need the stack. Each search stops at the eighth excerpt, resuming when eviction makes room. The question ratio separately counts all matching turns, including those beyond the excerpt limit. See [first and later boundaries](../docs/performance-audit.md#first-and-later-policy-evaluations). See [overlap measurements](../docs/performance-audit.md#rolling-speech-duration-with-overlaps). Successful restore discards the index. A rejected restore preserves it. Larger Java rule sets and custom rules always use the full snapshot. End-only evaluations can use the same first scan without retaining an index or report.

For a first report with at least 32 target-speaker turns and 16 rules, the evaluator checks for a [shared prefix](../docs/performance-audit.md#shared-prefixes-in-phrase-evidence) across the first eight turns by that speaker in the first block of 64. A match there can fill all eight evidence positions with one scan. Each excerpt still comes from its own turn. If at least 16 eligible phrases remain, a temporary 8 KiB table shortlists turns in blocks of 64. A supported prefix starts with two ASCII or basic Chinese ideograph characters. The filter can only skip impossible matches. The normal literal scanner checks every candidate in arrival order and determines the excerpt position. When fewer than 16 searches remain, each continues from its existing cursor. See [wide policy measurements](../docs/performance-audit.md#first-reports-with-many-phrases).

With these built-ins, unchanged input may reuse the latest immutable `EvaluationFrame`. A new commit invalidates the report. Its individual phrase results can still be shared while the speaker remains present and the evidence stays the same. Question ratios also depend on the exact number of turns by that speaker. See [live evaluations](../docs/performance-audit.md#evaluating-as-a-conversation-grows). Successful restore and close release both the index and the report. Partial updates, identical duplicates and rejected changes preserve committed state. User rules run at every evaluation. See [report measurements](../docs/performance-audit.md#repeated-evaluation-reports).

Each indexed built-in keeps at most eight immutable excerpts, the first matching turns still in the committed window. Eviction drops the corresponding excerpt before the next evaluation. New reports can reuse the surviving excerpts and still return immutable lists. [Moving evidence measurements](../docs/performance-audit.md#evidence-in-a-moving-window) include segment ID reuse and long quotations.

A turn can start earlier than one that arrived before it. Only duration calculations use timestamp order. The transcript, prompt, evidence and evictions all retain arrival order. For small windows each report computes the full interval union. With 64 or more retained turns, the first report in a period of disorder tries a linear merge of two independently ordered speaker tracks. Other input shapes use a stable sort. A temporary sorted list can absorb up to 16 new turns between reports. A longer burst drops the list, bounding the cost of moving its entries. Equal start times retain arrival order, so eviction removes the oldest tie.

After 8 reports at that size, subsequent reports index the newest part of the window. Each evaluation adds at most 1/32 of the retained window (rounded up), plus new commits. Reports still use the full union until the index covers the entire window. The session then releases the temporary list.

A start adds one active interval and an end removes one. The global index and each speaker index track the duration at zero activity. Coincident points remain until their last reference expires, including zero-length utterances. Each turn contributes at most four endpoint references across the indexes. As soon as the last inversion leaves, the session discards the additional index and uses the ordered path again. See [moving windows and short sessions](../docs/performance-audit.md#out-of-order-speech-durations).

A complete unordered index can share an immutable duration map when a turn replaces another from the same speaker and their total speech time stays unchanged. Equal lengths alone cannot establish this. A new turn may overlap an earlier one. Every report still accounts for the overall range and overlap across speakers. A new speaker or a change in that speaker’s total invalidates the map on commit.

Phrase searches preserve the first match under the JDK literal matcher with `CASE_INSENSITIVE` and `UNICODE_CASE`. This includes Unicode equivalents such as the Kelvin sign for K. Offsets refer to the original text. See [literal search measurements](../docs/performance-audit.md#literal-search-and-index-construction) for the first two reports after loading history.

Phrases made of ASCII and basic Chinese ideographs share immutable scanners. Digits, punctuation and ideographs in this set match exactly. If there are no letters to fold, a direct substring search suffices. Otherwise a fixed run of at least two units can locate [numbered phrases](../docs/performance-audit.md#order-numbers-and-mixed-language-phrases). The scanner looks for up to 16 units starting with two different characters. It verifies the rest in the original text. If the first candidate fails, it resumes one position later using the initial character, keeping overlapping matches in order. Other phrases in this set use the initial character and its case equivalents, including the Unicode folds for i, k and s. A literal outside this set still uses the JDK pattern. [Mixed-text measurements](../docs/performance-audit.md#ascii-phrases-in-mixed-text) cover both construction and evaluation.

Evidence excerpts keep at most 180 UTF-16 content units plus two optional ellipses. For well-formed input, cropping moves split surrogate-pair boundaries inward to retain complete Unicode code points; it does not expand the original window or define grapheme boundaries. Attribution and the whole turn's media interval remain unchanged.

`EvaluationFrame.policyVersion` is the caller-supplied policy configuration label. `retainedTurns` and `evictedTurns` make the bounded scope explicit. Preserve the application version, configuration and input transcripts externally if evaluations must be reproduced later.

```yaml
stages:
  - type: prompt-template
    options:
      inputSpeaker: user
      role: assistant
      context: "Discuss the shared document."
      instruction: "Respond concisely and ask a relevant question."
      template: |
        Role: {{role}}
        Context: {{context}}
        Instruction: {{instruction}}
        Transcript:
        {{history}}
        Latest {{speaker}} turn: {{transcript}}
      maxTurns: "32"
      maxTextChars: "8192"
      maxPromptChars: "65536"
  - type: openai-chat
    options:
      model: "your-model"
```

`prompt-template` retains final transcripts from all speakers. Only transcripts entering this stage enter its history; downstream model replies are not fed back automatically. The default voice pipeline therefore does not maintain a complete user/assistant message history. Each new final transcript from `inputSpeaker` is consumed and replaced by one `Frame.Text` prompt; duplicate finals from that speaker emit nothing. Other frames, including partial transcripts and other speakers' transcripts, pass through. Placeholders are replaced in one pass, so transcript text containing `{{role}}`, dollar signs or backslashes stays literal data.

Supported variables are `role`, `context`, `instruction`, `transcript`, `speaker` and `history`. Unknown variable names fail when the stage is created. History uses `speaker: text` lines. It drops the oldest complete lines when necessary to fit `maxPromptChars`; a latest turn or static template that cannot fit causes an explicit error. `Processor.onInterrupt()` clears prompt history and deduplication state at the serialized session interruption boundary. Direct pipelines also clear that state before forwarding `INTERRUPT`, including through an envelope. A rejected control does not undo the reset. `TURN_END` keeps the history. Closing the prompt stage releases its retained turns. The evaluator retains its committed transcript window across an interruption.

The template is compiled once per processor. The character limit counts UTF-16 code units. All occurrences of `history` receive the same suffix, with space budgeted for every occurrence. Values are inserted literally. Fixed content and `transcript` expansions are checked before rendering. A failed render retains the committed segment in the same way as other final transcripts.

The window owns turn order in a bounded array that grows on demand. Its [segment ID index](../docs/performance-audit.md#committing-final-transcripts) distinguishes exact replays from conflicting facts before eviction. A replay remains valid at the eviction counter limit. Prompt rendering reads the fitting suffix directly in arrival order. The evaluator reads the same logical order when locating evidence. External snapshots still contain an immutable copy, so later eviction, reset and restore cannot alter previous reports.

## Java extension points

```java
PolicyRule rule = (snapshot, targetSpeaker) -> {
    var turns = snapshot.turnsBySpeaker(targetSpeaker);
    return new RuleResult("custom-rule", RuleResult.Status.PASS, 1.0,
            "Evaluated " + turns.size() + " retained turns", List.of());
};

var stage = new ConversationEvaluatorProcessor("agent", List.of(rule), 256);
```

`PolicyRule` receives an immutable `ConversationSnapshot`, so a custom rule can use an independent rules engine or model adapter without changing the kernel. Rule exceptions propagate to the session error boundary. `EvaluationFrame` implements the open `Frame` interface; transports can serialize it without adding a kernel dependency on this module.

`ConversationEvaluatorProcessor.snapshot()` and `.restore(snapshot)` let a caller retain and restore the committed window externally. `ConversationWindow` also accepts a snapshot in its constructor. Restore validates limits, unique segment IDs and interval-derived metrics before replacing existing state; it performs no storage I/O. Replaying the same committed snapshot with the same rules and policy version produces the same built-in evaluation. Custom rules own their determinism.

`ConversationWindow` retains at most `maxTurns` final turns and rejects final text exceeding `maxTextChars` UTF-16 code units. Speaker labels may contain at most 128 characters. Default bounds are 256 turns and 8192 text characters per turn. Bounds apply to each stage independently; stage instances must belong to one session.

`ConversationMetrics` merges transcript intervals to report retained-window duration, speech interval union, interval gaps and per-speaker interval unions. Overlap is not double-counted in total speech duration. These metrics use provided transcript timestamps; they do not measure acoustic silence, identify speakers or infer intent. Arrival order is preserved in snapshots and prompts; timestamp sorting is used only for interval calculations.

## Addressable step flows

`step-flow` emits a `StepEvent` and the configured text when it enters a step. Send `START` once; repeated START is idempotent. Each new final transcript matching `inputRole` advances through the configured sequence. Partials and other roles do not advance it. Final inputs are consumed so they cannot trigger a second model request downstream.

```yaml
stages:
  - type: step-flow
    options:
      steps: "welcome,details,complete"
      definitionVersion: "v1"
      inputRole: user
      step.welcome.prompt: "What would you like to discuss?"
      step.details.prompt: "Please share one more detail."
      step.complete.prompt: "Thank you."
```

Use `step.<id>.next` for an explicit successor or an empty value for a terminal step. The Java `StepFlowProcessor.Step`/`Transition` API also supports ordered predicates and branches. Definitions are validated before use. `snapshot()` and `restore()` retain step identity, version, revision and bounded committed segment IDs. Restore rejects another definition version; applications must persist and validate the matching definition. Interrupted media does not reset committed flow progress. Deduplication covers `maxRememberedSegments` retained IDs (default 1024). Atomic storage, replay of external side effects and reconnection authorization belong to the calling application.

Repeated `snapshot()` calls may share the latest immutable view. A new segment ID changes the checkpoint even when no transition matches and the revision stays unchanged. `restore()` validates the full ID list before replacing state. See [step flow measurements](../docs/performance-audit.md#step-flow-checkpoints).
