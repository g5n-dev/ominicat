<!-- ominicat-language-nav -->
**简体中文** · [English](../../../ominicat-conversation/README.md) · [中文文档目录](../index.md)
<!-- /ominicat-language-nav -->

# 会话处理原语

带种子的区间、修订、证据和快照检查见[对抗性验证矩阵](../ominicat-providers/DEEP_VERIFICATION.md)。

`ominicat-conversation` 为微内核增加有界转写状态、可配置策略和提示组合。它只依赖 `ominicat-core`，不需要网络服务或模型凭据。状态是临时的，限定在一个会话内。本模块不提供持久化存储、自动崩溃恢复或投递保证。

## 可选媒体引用

`io.ominicat.conversation.reference` 提供不可变的来源／生产者／片段版本值，独立于已配置的阶段。`MediaReference` 区分半开区间、点与未知位置，其 PCM 适配器按通道计算样本。`FrameBoundaryMap` 使用显式、严格递增的整数毫秒边界，并包含最后的结束边界。`MediaReferenceIO` 提供有界的版本 1 二进制导入导出，保留完整 Java `long` 精度，严格校验 UTF-8。

来源／指纹检查、限制与失败案例见 [API 指南和示例](../media-references.md)。应用负责提供标识、已验证的来源元数据和映射。这些类型不会编辑已提交转写，也不会改变默认 WebSocket 编解码或内核派发。

## 可配置阶段

JAR 通过 Java `ServiceLoader` 注册三个 `ProcessorFactory` 实现。每个工厂为每个会话创建全新状态。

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

此阶段原样透传输入帧。最终 `Transcript` 会把一个轮次提交到保留窗口，中间转写不会进入窗口。去重使用稳定的 `segmentId`。说话人、区间、文本和角色完全相同的重复最终结果不会增加轮次；置信度或修订号变化不会覆盖已提交最终结果。保留片段 ID 对应的最终事实若发生冲突会被拒绝。去重只覆盖保留轮次。说话人标识和领域角色仍是不同字段。置信度 `-1` 表示不可用。便捷转写构造器从说话人和区间派生 ID；处理修订的适配器应提供显式 ID。

此阶段在透传 `Control(END)` 之前输出 `EvaluationFrame`。设置 `evaluateOnTurnEnd: "true"` 后，还会在每次 `Control(TURN_END)` 之前输出当前窗口的评估。重复边界帧会产生重复评估。控制帧本身不会关闭内核会话，调用方负责 `finish()` 和 `close()`。

策略采用不区分大小写的字面匹配，针对指定说话人，范围限定为保留窗口。配置短语以逗号分隔；包含逗号的短语请使用 Java API。每个短语选项最多接受 64 个不同条目。可选的问句比例规则统计包含 `?` 或 `？` 的轮次，是标点启发式。规则分数介于零与一之间，汇总值为适用分数的平均数。目标说话人缺失或规则列表为空时输出 `score: null`，不会给出通过分数。证据为每条规则提供最多八段摘录、说话人标签和转写区间。

短语规则收集到前八条匹配发言后停止搜索。问句比例仍统计目标说话人的全部发言。窗口在内容不变时复用一份不可变快照。新提交、重置和通过校验的恢复会使快照失效或替换快照。包含用户代码的评估仍会在每次调用时向所有已配置规则传入完整快照。

启用 `evaluateOnTurnEnd` 且只配置 1 至 129 条内置规则时，首次评估会为当前会话建立索引。每条规则只记录在保留窗口内找证据时已经检查到的位置。索引共享原窗口，窗口已满时另记下一条待淘汰的发言。起点非递减时，按全部发言和单个说话人分别滚动统计发声区间并集。下一轮覆盖前一轮剩余部分时，队列只保存对后继轮次的引用。若前一轮持续得更久，则用另一个队列和栈统计所有后续发言的覆盖时长。每轮只会进入一个队列，只有嵌套区间需要使用栈。找到第八条证据后暂停查找，旧证据淘汰后从原位置继续。问句比例独立计入全部命中，包含超过摘录上限的问句。详见[首次与后续评估](../performance-audit.md#首次和后续策略评估)。详见[重叠发言测量](../performance-audit.md#重叠发言的滚动时长统计)。恢复成功即丢弃索引，恢复失败则保留。规则数量更多的 Java 调用和包含自定义规则的评估始终使用完整快照。仅在结束时评估也可使用相同的首次扫描，但不保留索引和报告。

当首次报告包含至少 32 条目标说话人的发言和 16 条规则时，评估器会在前 64 条发言中查找该说话人最早的 8 条发言，检查其[相同开头](../performance-audit.md#短语证据中的相同开头)。命中该部分时，扫描一次即可确定 8 个证据位置。每条摘录仍取自各自的发言。若还剩至少 16 个可筛选短语，则用一张临时的 8 KiB 表按每组 64 条发言筛选。短语最前面的两个字符须为 ASCII 字符或基本汉字。筛选只能排除不可能的命中，原有字面量匹配器仍按到达顺序核对候选并确定摘录位置。待查短语少于 16 个后，各自从已有游标继续。详见[多短语策略实测](../performance-audit.md#多短语策略的首次报告)。

上述内置规则在输入不变时可复用最近一份不可变 `EvaluationFrame`。新提交会使报告失效。只要说话人仍在窗口内且证据不变，各条短语的结果仍可共享。问句比例还取决于该说话人的准确发言次数。详见[逐轮评估](../performance-audit.md#对话增长过程中的评估)。成功恢复和关闭会释放索引与报告。中间结果、内容相同的重复输入和被拒绝的变更保留已提交状态。用户规则每次评估都执行。详见[报告测量](../performance-audit.md#重复评估报告)。

每条已索引的内置规则至多保留八条不可变摘录，对应已提交窗口内最早命中的发言。淘汰发言时立即移除相应摘录。后续报告可复用仍在窗口内的摘录，返回的列表保持不可变。[移动证据测量](../performance-audit.md#滑动窗口内的证据)包含复用片段 ID 与长文本用例。

后到的发言可能更早开始。只有时长计算按时间戳排序，转写、提示、证据和淘汰均保留到达顺序。较小窗口每份报告计算一次完整区间并集。保留至少 64 轮时，一段乱序期间的首份报告尝试线性归并两位说话人各自有序的发言。其他情况使用稳定排序。相邻报告之间，临时有序列表最多增量处理 16 轮新发言。更长的突发输入会丢弃列表，限制搬移成本。相同起点保留到达顺序，淘汰时移除最早到达的一轮。

达到这个规模且已出 8 份报告后，后续报告从最近的发言开始建索引。每次评估至多补入保留窗口的 1/32（向上取整），另计新提交的轮次。完全覆盖窗口之前，报告仍计算完整并集。覆盖完成后，会话释放临时列表。

每个起点增加一个活跃区间，每个终点减少一个。全局和各说话人的索引分别记录活跃区间数为零的时长。重合端点保留到最后一个引用过期，包括零时长发言。每轮在所有索引中最多占四个端点引用。最后一处逆序移出窗口后，会话丢弃额外的索引并重新使用按序统计。详见[移动窗口和短会话](../performance-audit.md#乱序发言的时长)。

乱序索引完全覆盖窗口后，若新轮次替换同一说话人的旧轮次，且该说话人的发言总时长不变，就可以复用不可变时长表。新旧轮次等长仍可能与之前的发言发生不同的重叠。报告始终计算全局时间范围和说话人之间的重叠。替换时说话人变更或其总时长变化，提交时即丢弃旧表。

短语查找保留 JDK 字面匹配器在开启 `CASE_INSENSITIVE` 与 `UNICODE_CASE` 时的首个匹配，涵盖 K 与开尔文符号等 Unicode 等价字符。偏移量以原始文本为准。加载历史后的前两次报告见[字面短语查找测量](../performance-audit.md#字面短语查找与索引构建)。

仅含 ASCII 与基本汉字的短语共享不可变扫描器，其中数字、标点和汉字按原字符匹配。没有需要忽略大小写的字母时，直接查找子串。否则可以用至少两个连续的固定单元来定位[带编号的短语](../performance-audit.md#订单编号与混合语言短语)。扫描器只查找一次以两个不同字符起始、最长 16 个单元的固定片段，在原文核对其余字符。首个候选失败后，向后移动一位改用首字符继续查找，保留重叠起点的顺序。该范围内其余短语根据首字符及其大小写等价字符查找，包括 i、k、s 的 Unicode 等价字符。超出该范围的字面量仍使用 JDK 正则。[混合文本测量](../performance-audit.md#混合文本中的-ascii-短语)涵盖构造与评估。

证据摘录最多保留 180 个 UTF-16 正文单元，另加最多两个省略号。输入 Unicode 完整时，裁剪仅将切断代理对的边界向内收缩，以保留完整 Unicode 码点；不扩大原始窗口，也不定义字素簇边界。归属与整个轮次的媒体区间保持不变。

`EvaluationFrame.policyVersion` 是调用方提供的策略配置标签。`retainedTurns` 与 `evictedTurns` 明确保留范围。若需要日后重现评估，须在外部保存应用版本、配置与输入转写。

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

`prompt-template` 保留所有说话人的最终转写。仅进入该阶段的转写会写入其历史，下游模型回复不会自动回灌；因此默认语音管线不维护完整的用户／助手消息历史。每个来自 `inputSpeaker` 的新最终转写会被消费，并替换为一个 `Frame.Text` 提示；该说话人的重复最终结果不产生输出。其他帧，包括中间转写和其他说话人的转写，直接透传。占位符只替换一遍，因此转写文本中的 `{{role}}`、美元符号或反斜杠仍是字面数据。

支持变量 `role`、`context`、`instruction`、`transcript`、`speaker` 与 `history`。未知变量名会在创建阶段时失败。历史使用 `speaker: text` 行；为适应 `maxPromptChars`，必要时丢弃最旧的完整行。最新轮次或静态模板无法容纳时会明确报错。`Processor.onInterrupt()` 在串行化的会话中断边界清空提示历史与去重状态。直接调用管线时，在转发 `INTERRUPT` 前也会清空，包括信封封装场景。下游拒绝接收控制帧时清空仍生效。`TURN_END` 保留历史，关闭提示阶段时释放已保留的发言。评估器跨中断保留已提交转写窗口。

每个处理器只编译一次模板。字符数按 UTF-16 代码单元计算。所有 `history` 占位符使用同一段历史后缀，并为每次出现预留空间。变量值按字面插入，固定内容和 `transcript` 的展开长度在渲染前检查。渲染失败仍保留已提交的最终转写片段。

窗口用按需增长的有界数组维护轮次顺序。在淘汰前，[片段标识索引](../performance-audit.md#提交最终转写)会区分相同重放与内容冲突。即使淘汰计数已达上限，仍可重放。渲染提示时按到达顺序直接读取能容纳的后缀。评估器按同一逻辑顺序查找证据。外部快照仍保存不可变副本，之后的淘汰、重置与恢复不会改动既有报告。

## Java 扩展点

```java
PolicyRule rule = (snapshot, targetSpeaker) -> {
    var turns = snapshot.turnsBySpeaker(targetSpeaker);
    return new RuleResult("custom-rule", RuleResult.Status.PASS, 1.0,
            "Evaluated " + turns.size() + " retained turns", List.of());
};

var stage = new ConversationEvaluatorProcessor("agent", List.of(rule), 256);
```

`PolicyRule` 接收不可变 `ConversationSnapshot`，自定义规则可使用独立规则引擎或模型适配器，无需改变内核。规则异常传播到会话错误边界。`EvaluationFrame` 实现开放的 `Frame` 接口，传输层可将其序列化，无需让内核依赖本模块。

`ConversationEvaluatorProcessor.snapshot()` 与 `.restore(snapshot)` 允许调用方在外部保留和恢复已提交窗口。`ConversationWindow` 的构造器也可接收快照。恢复会在替换现有状态之前校验限制、唯一片段 ID 和由区间推导的指标，不执行存储 I/O。相同的已提交快照配合相同规则与策略版本，会产生相同的内置评估；自定义规则自行保证确定性。

`ConversationWindow` 最多保留 `maxTurns` 个最终轮次，拒绝超过 `maxTextChars` 个 UTF-16 代码单元的最终文本。说话人标签最多 128 个字符。默认上限为 256 个轮次、每轮 8192 个文本字符。各阶段的限制相互独立，阶段实例必须归属一个会话。

`ConversationMetrics` 合并转写区间，报告保留窗口时长、发声区间并集、区间间隔及各说话人的区间并集。重叠部分不会重复计入总发声时长。这些指标使用提供的转写时间戳，不测量声学静音、不识别说话人，也不推断意图。快照与提示保留到达顺序；只有区间计算会按时间戳排序。

## 可寻址步骤流程

`step-flow` 进入步骤时输出 `StepEvent` 和配置的文本。只需发送一次 `START`，重复 START 是幂等的。每份匹配 `inputRole` 的新最终转写都会推进配置序列；中间结果和其他角色不会推进流程。最终输入会被消费，避免在下游触发第二次模型请求。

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

用 `step.<id>.next` 显式指定后继，空值表示终止步骤。Java `StepFlowProcessor.Step`／`Transition` API 还支持有序谓词与分支。定义在使用前校验。`snapshot()` 与 `restore()` 保留步骤标识、版本、修订及有界的已提交片段 ID。恢复会拒绝其他定义版本，应用须持久化并校验匹配的定义。媒体中断不会重置已提交的流程进度。去重覆盖 `maxRememberedSegments` 个保留 ID（默认 1024）。原子存储、外部副作用重放和重连授权由调用应用负责。

重复调用 `snapshot()` 可以共享最近一次不可变视图。新片段 ID 即使未触发步骤跳转且修订号不变，也会改变检查点。`restore()` 校验完整 ID 列表后才替换状态。详见[步骤流程测量](../performance-audit.md#步骤流程检查点)。
