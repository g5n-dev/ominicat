<!-- ominicat-language-nav -->
**简体中文** · [English](../iteration-plan.md) · [中文文档目录](index.md)
<!-- /ominicat-language-nav -->

# 迭代计划

这是 OminiCat 高性能 Java 17+ 多模态微内核的持续更新队列，用于安排范围小、由证据驱动的改进。已完成工作附有拉取请求与验证链接，新故障可以优先于队列。每个增量开始时应重新审视假设，不能把提案当作已确认缺陷。选择下一项可选能力前，结合[实际交互覆盖](scenario-coverage.md)共同审视使用流程与技术机制。

## 执行循环

1. 阅读仓库指引、当前源码、已打开的拉取请求和近期 CI 结果。继续匹配的未完成工作，避免修改其他任务的文件。
2. 选择一个就绪项目，实现前说明触发证据、有界范围和验收标准。若所有项目都缺少外部信息，记录精确依赖并停止，不做推测性修改。
3. 实现并验证增量，默认使用本地合成协议测试。保留诊断证据与失败输出；未完成的测量必须失败，不能生成成功报告。
4. 用证据和下一项有用行动更新本队列，随后创建或更新范围集中的拉取请求，包含实现与计划变更。当前提交上的全部五项必需检查通过、审查会话解决后，通过受保护 `main` 合并。不得为了完成一次运行而削弱门禁。
5. 确认合并结果，将剩余工作带入下一个增量。实验优化中，测得负面结果同样有效；保留结论，不交付更差的运行时。

性能采集改为按需执行：五个基准／profile 工作流都只接受手动触发。没有每日迭代或每周 profile 定时任务，文档提交不会启动新的性能矩阵。标准 PR CI 保留受保护主分支的全部五项检查；并发控制会取消已过期运行，合并后不再因 main 推送重复完整构建。在相关源码／负载变化需要新测量之前，复用绑定来源的归档。可选诊断产物仍保留 30 天；必需验证产物保留 7 天，标准作业均设 15 分钟超时；CI 运行器波动不得自动更新对外主张。见[性能测量方法](performance.md)。

## 单次源码审查 — 2026-11-01

本轮检查了内核生命周期与插件创建、对话规则与快照、HTTP／音频适配器、服务端观测与 codec、浏览器事件消费、当前检查和开放的维护拉取请求。选定修复的是已复现的证据摘录 Unicode 完整性故障：合法补充字符跨越任一 UTF-16 裁剪边界时，会变成孤立代理字符，导致严格 UTF-8 编码失败。保留原始 180 单元正文窗口与最多两个省略号，仅将切断代理对的边界向内收缩，保持规则结果、归属、原始转写与线协议结构。

| 发现 | 状态与下一步验收 |
| --- | --- |
| 证据摘录边界 | 本轮选定修复。前后截断反例、完整代理对与 ASCII 兼容、独立码点窗口 oracle、严格 UTF-8 及评估到 JSON 检查，必须随正常 Java 17/21/25 门禁通过。这是正确性修复，不宣称加速。 |
| 活动日志持有追加锁编码 | 性能候选。先在锁内冻结游标元数据与最多 128 个不可变事件引用，再移至锁外编码；首先建立并发追加／分页证据与快照覆盖回归。 |
| 短语规则收集八条证据后仍扫描 | 性能候选。先用完整结果 oracle 测量前部／尾部／无匹配，以及混合或缺失目标说话人的负载，再减少扫描或临时说话人列表。 |
| 媒体／请求复制、codec 中间表示与无变化页面重绘 | 独立候选。分别需要载荷／字节限制及取消测试，或浏览器状态／焦点／滚动检查，并测量各自负载。 |
| 工厂创建锁与内核调用分配 | 暂缓的实验。保留旧工厂串行创建与生命周期保护；先明确并发契约，补齐相关异步／envelope／媒体基线。 |
| 开放的依赖与生成图更新 | 独立维护。针对当前 main 重新验证；保留归档报告原始字节及生成图的来源绑定。仅版本升级不能证明当前存在漏洞。 |

本轮只选择摘录修复，其余候选仍未实现；真实 provider 试验仍需下文列出的显式服务配置。修复前，最初六项单元测试中四项失败，两个正向线协议测试均失败。随后 Java 17 覆盖率／SBOM 验证通过 350 项测试，无失败、错误或跳过，另通过 512 个运行时压力种子；最终测试包含 12 项新增回归和 512 个合成 Unicode 样例。见 [PR #34](https://github.com/g5n-dev/ominicat/pull/34)；仍须在当前提交上通过全部受保护主分支检查。

## WebSocket 中断与输出顺序

在 `553ceb1` 上，工作线程通过代际检查后进入 JSON 编码，仍可能在中断确认后提交旧输出。回环回归在开启和关闭观测时均复现了旧帧泄漏，以及超大旧输出导致连接以 `1013` 关闭。另一项事件循环测试暂缓活动工作线程已经提交的写入，验证确认帧排在它之后。修复在连接输出锁内核对正在派发的代际，然后才决定容量拒绝或提交写入。确认帧进入 Netty 事件循环，排在先前提交的写入之后。正常排空和对端关闭测试都验证已入队的确认先于关闭帧。已接纳的 `END` 继续排空。

Java 17 覆盖率／SBOM 验证通过 434 项测试和 512 个压力种子，包含工作线程作用域和续体测试。同机回环冒烟测试使用四个全新 JVM 交替运行基线和候选 JAR，校验了 514,848 个回显响应与资源排空。候选版本的回显速率较低，其中一轮的 p99 更高。各轮观测见拉取请求。这些本地观测覆盖回显传输，用于检查回归。Linux 归档结果沿用原有测量范围。见[协议](protocol.md#控制取消与失败事件)与 [WebSocket 回归](../../ominicat-server/src/test/java/io/ominicat/server/OminiCatServerTest.java)。

全双工语音可先验证有界提供方续体适配器等待响应时，会话仍能接纳另一条输入，再用分块 PCM 测试首段音频、取消和资源释放。本轮修复沿用单一有序 FIFO。调整调度优先级之前，需要有能重现饥饿的负载，以及保留排空与容量语义的排序规则。

## 会话输出句柄的引用释放

在 `a187dac` 上，引用释放回归在同步会话和混合异步会话中都复现了处理器及会话引用被保留。混合异步测试保留异步阶段前和续接后的同步输出句柄，在逻辑完成后等待工作线程退出，并在强引用失效句柄的情况下，以弱引用检查会话、处理器链、阶段状态、输出状态、输入和所属线程。另有独立于 GC 的字段检查。四个回归用例在基线失败，在 `finally` 断开调用引用后通过。Java 17 覆盖率／SBOM 验证通过 438 项测试和 512 个压力种子。[回归测试](../../ominicat-core/src/test/java/io/ominicat/core/SessionSinkRetentionTest.java)

本地 Java 17 测量使用同一探针 JAR 和两份内核 JAR，在 32 个全新 JVM 中配对运行。普通四阶段会话的分配从 448 增至 528 B/op，普通续体从 664 增至 704 B/op，信封续体从 1448 增至 1488 B/op。信封会话维持 1320 B/op。本次修复优先释放已结束的会话引用，并记录实测的逐操作成本。后续分配优化应保留两种引用释放校验。本地结果覆盖合成的单请求在途负载。Linux 归档早于这次修复。

## 会话接纳超时与竞争

在 `fbfa5b0` 上，锁竞争会让零时长和限时提交一直等待，已经等待空位的旧帧能越过会话中断，调用线程在收到信号后被中断也可能继续入队。[接纳回归测试](../../ominicat-core/src/test/java/io/ominicat/core/SessionAdmissionTest.java)覆盖这三种情况、超时后空位转交，以及排空、关闭和异步失败时的代次检查。现在 `submit` 用一份单调时钟预算覆盖锁竞争及队列等待。每释放一个空位只通知一个生产者。会话状态切换仍会唤醒全部等待者。

Java 17 覆盖率和 SBOM 验证通过 454 个测试及 512 个压力种子。[72 个独立 JVM 的配对测量](performance-audit.md#会话接纳竞争)中，384 个生产者竞争 1 个空位时平均加速 109.61×，范围为 96.24–124.18×。单生产者为 1.12–1.35×。后续需要跟踪多生产者的 P50 上升和较大容量下的分配成本。Java 25 的构建暴露了探针直接使用特定 Java 17 更新版计数器的兼容性问题。新版探针在运行时检查计数器，内核与实测版本保持一致。下一节记录 HTTP 适配器独立的读取空闲超时与响应体总时限。

## HTTP 响应体的空闲超时与重置

聊天、转写和语音合成共享可选的 `bodyIdleTimeoutMillis`，默认 `0` 关闭。需要等待数据时才启动计时。每次读到字节后，下一次读取重新获得预算。空批次不会续期，也不会为每个分块创建定时任务。原有 `timeoutSeconds` 仍独立限制请求和整个响应体。WebSocket 的入站空闲计时只受连接入站活动影响。相关语义见[配置说明](configuration.md)与[回归测试](../../ominicat-providers/src/test/java/io/ominicat/providers/ResponseIdleTimeoutTest.java)。

Java 17 覆盖率和 SBOM 验证通过 468 个测试与 512 个压力种子。回环验证覆盖字节进展、流停顿、整体超时、空闲超时后下一次请求、打断后同一连接复用、心跳续期和静默释放。独立的持续测试在 EOF 前按序校验 6000 个 CR 分隔的 SSE 事件。服务端和探针 JAR 的[配对测量](performance-audit.md#http-响应体读取与空闲超时)显示，合成单缓冲区交付每次少分配约 56 B。后续应分别测量异步交付和 SSE 解码成本，外部提供方延迟未测量。

## 转写重置与临时修订

门控保留一个先进先出窗口，辅助索引在默认容量下最多跟踪 32 个未定稿编号，在最大容量下最多跟踪 100 个。溢出时若窗口混有最终稿则扫描，若全是临时稿则直接清空。提交、淘汰和中断都会释放相应编号。内核与线协议不变。

Java 17 覆盖率和 SBOM 验证通过 472 项测试和 512 个压力测试种子。独立的有序列表模型检查了 80000 步，边界测试覆盖 31、32、33、99、100、101 个未定稿编号、溢出、复用以及连续重置。[配对探针](performance-audit.md#转写重置与临时修订)单独测量门控。只有 1 个未定稿时，10000 个槽位的区组平均加速比为 957.02×，默认 256 个槽位为 15.79×。密集场景和普通提交的差异较小，还需在负载更稳定的机器上复核。

## 并行取消与有序汇合

以往首个分支迟迟不退出时，后续两次等待会导致第三次调用被队列拒绝。关闭丢弃尚未运行的任务时，排队调用方也无法及时醒来。[恢复测试](../../ominicat-core/src/test/java/io/ominicat/core/ParallelRecoveryTest.java)复现了这两个问题。现在超时会移除尚未运行的任务，关闭会唤醒其父调用。提交、分支锁获取及结果等待共用一个时限。清理仍与分支运行串行。

Java 17 覆盖率及 SBOM 验证通过 476 项测试和 512 个压力测试种子。Java 21 通过 28 项专项测试。[配对测量](performance-audit.md#并行取消与有序汇合)检查 6 种负载的顺序和分配量。6 种场景均减少了分配，4 个分支各输出一帧时为 2027 → 1297 B/op。耗时波动较大。

## WebSocket 排空时限

接纳 `end` 后，未结束的异步回调可能长期占用会话，心跳则持续刷新空闲时限。可选的 `drainTimeoutSeconds` 到期后只发起一次取消并以 `1011` 关闭。默认值 `0` 保持原行为。被拒绝的命令不启动计时器，后续消息无法续期。原有两个 Java 构造函数均保留。逐项解构记录的模式需要适配新增字段。

Java 17 覆盖率及 SBOM 验证通过 481 项测试及 512 个压力种子。Java 21 通过 32 项专项测试。真实套接字用例覆盖未终止的发射器、重复控制与心跳、结束命令被拒后重试、禁用时限、失败计数及不配合清理时持续占用名额。[回环对照](performance-audit.md#websocket-排空时限)测量了 4608 次正常排空。超时会发起取消，忽略中断的处理器仍可能延迟清理与名额释放。

## 会话规则和区间统计

[配对评估矩阵](performance-audit.md#会话规则和区间统计)验证了 11 月审查中的短语扫描候选。早期命中平均为 524.54× [289.38–688.39]。混合规则在 256 轮和 10000 轮窗口上的完整边界评估平均分别为 1.30× 和 1.47×。后续可单独验证有界索引能否减少变化窗口的反复全量扫描。

Java 17 覆盖率与 SBOM 验证通过 487 项测试及 512 个压力种子。Java 21 通过 43 项专项测试。全量扫描与区间对照覆盖会话间共享规则、补充字符、正则元字符、重叠与乱序区间、长整型边界、淘汰、拒绝无效恢复、快照失效和用户规则失败。

## 滑动窗口会话评估

[滑动评估与 WebSocket 探针](performance-audit.md#滑动窗口会话评估)分别对照上一步的扫描优化及两次评估变更前的初始服务端。相对于前一步优化，10000 轮、三条规则的变化窗口为 622.64× [351.92–896.10]。与原始服务端回环对照，256 轮窗口配置一条和八条禁用短语时为 1.48× 与 2.68×。10000 轮、64 条禁用短语的平均往返从 189.79 毫秒变为 1.06 毫秒，区组加速比为 192.05× [116.57–261.25]。待改进第二次评估的索引构建成本，该次耗时由 250.31 毫秒增至 372.89 毫秒。结果仅覆盖填充和预热后的稳定评估，不涉及外部提供方，不能用于推算模型延迟。

Java 17 覆盖率和 SBOM 通过 492 项测试及 512 个压力种子。Java 21 通过 48 项专项测试。差分测试覆盖从 1 到 10000 的十种容量、多次回绕、多条待处理发言、区间重叠与恢复、零时长、长整型边界、恢复失败及混合用户规则。

## 正常完成后登记取消动作

异步句柄已正常完成后，若中断、关闭或同会话内另一操作失败先推进了会话代次，工作线程随后在 `onCancel` 中登记的取消动作仍可能被执行。观测层还可能同时记录完成与取消。现在会话在现有锁内读取句柄自身的取消状态。过期输出仍会被拦截，失效时尚未结束的句柄仍要执行取消动作。

旧实现未通过三项[顺序测试](../../ominicat-core/src/test/java/io/ominicat/core/AsyncRegistrationRaceTest.java)及一项[活动记录回归测试](../../ominicat-server/src/test/java/io/ominicat/server/ActivitySessionTest.java)。三种状态变化的两种先后顺序现均通过，并核对了完整清理顺序。Java 17 覆盖率与 SBOM 通过 499 项测试及 512 个压力种子，Java 21 通过 50 项专项测试。本项修正生命周期行为，不主张性能提升。

## 已取消的执行器任务

[有界执行器重试](performance-audit.md#已取消的执行器任务)原本在显式取消超时排队任务后仍会拒绝替代任务。三项可重复的回归用例现已通过。仅等待结果超时仍会保留任务。取消一项、64 项及 1024 项排队任务时，区组均值分别为 1.72×、1.62× 和 1.29×。短队列的单任务分配量不变，平均耗时增加 0.42 微秒。长队列的每个任务仍需保存一个标记引用。

Java 17 覆盖率与 SBOM 通过 509 项测试及 512 个压力种子，Java 21 通过 47 项专项测试。对照覆盖容量 1、64、128、129、1024、65536，外部完成服务包装、两种取消模式、限时批量提交、队列顺序与容量限制、中断和关闭。

## 字面短语查找与索引构建

[字面短语查找](performance-audit.md#字面短语查找与索引构建)针对上次 WebSocket 对照发现的首次使用成本。10000 轮双报告的英文、中文及混合夹具分别测得 2.34×、7.27× 和 1.06×。10000 轮、64 条禁用短语的 WebSocket 对照中，首次往返为 239.77 → 101.36 毫秒，第二次为 233.43 → 87.72 毫秒，合计 2.50× [2.27–2.63]。256 轮、一条禁用短语两次合计 0.98× [0.94–0.99]。各项均以已有滑动评估器为基线独立比较。

Java 17 覆盖率与 SBOM 通过 512 项测试及 512 个压力种子。Java 21 通过 51 项专项测试。与 JDK 字面匹配器的独立对照覆盖 50000 组固定种子文本、Unicode 大小写等价字符、异常代理项和首次命中偏移。穷举映射测试在每个支持的 JDK 上检查统一表意文字范围。

## 就绪队列

### 时间与注释语义

[时间契约提案](temporal-annotations.md)定义可选行为组合。最小 T1a 来源／区间／版本引用与不可变导入导出测试现已[实现](media-references.md)；下列能力仍在计划中。根据要启用的具体接入选择工作，现有原始帧管线不需要这些能力。I1 仍可独立执行；需要时，仅面向主体的基础 T2 是下一项小规模时间数据增量。

| 能力组合 | 增量 | 验收边界 |
| --- | --- | --- |
| T2 基础 | 独立、版本化的注释数据 | 仅面向主体的注释无需媒体时间线；区间目标仅使用必需的 T1a 子集。测试维度／值、限定范围的目标、schema 和载荷限制。分组区间与变更是分别声明的行为，不是基线前提。 |
| T1b 编辑 | 可选的本地片段变更 | 依赖编辑测试实际使用的引用子集。测试有界原子区间调整／拆分／合并及精确预期修订；状态变更前拒绝冲突。只读注释导入不必等待此归约器。 |
| T3 投影 | 可选证据依赖与结果生命周期 | 仅使用适配器拥有的有界依赖和显式影响策略。当前指针、有效性和证据可用性分开。不因缓存淘汰而失效，不引入全局图或自动调度器，也不宣称外部作用可回滚。 |

先建立最小进程内测试。这些能力不是一条强制依赖链：I1 独立，仅面向主体的 T2 绕过时间能力，只读区间 T2 不要求 T1b/T3。已交付 T1a 二进制适配器与拟议 I2 OminiCat 线协议相互独立；其他项目／文件 codec 也保持独立。I3 恢复绑定只纳入实际使用的版本。行为探测仅验证所声明能力。质量指标应匹配算法主张，可选表示／归约器成本与内核派发分开测量。

### 接入兼容性

[跨项目契约提案](integration-contracts.md)定义配套接入增量与三类测试。I1a 已实现有界能力声明、按配置查询及显式要求检查，见[能力指南](plugin-capabilities.md)。其余 I1、I2/I3 和三类更广测试仍在计划中。一次优先实现一个有界项目，保留 Java 17 及现有默认 API／协议行为。

| 顺序 | 增量 | 验收边界 |
| --- | --- | --- |
| I1a | 可选声明与显式要求检查，已实现子集 | 保留旧插件二进制；查询不调用 `ProcessorFactory.create`；内置描述不解析凭据或联网。使用不可变、有界、按配置查询的声明，分别拒绝未知与不支持，并区分整段终稿与边界前部分结果。不改默认配置、线协议或 Studio。 |
| I1 后续 | 丰富描述与更广兼容性测试 | 选项 schema、格式、媒体／时间契约及流式／重放／聚合基线仍在计划中；用局部行为探针检验声明，I2/I3 随对应契约交付扩展。 |
| I2 | 选择启用的命名空间结果 schema 与溯源 | 保留默认线协议测试；区分同名帧类；拒绝重复／不支持的 schema 注册；保留证据时间单位、因果 ID 和窗口范围。显式主体映射须区分跨应用的相同本地键。单独测量 codec 成本。 |
| I3 | 外部运行清单与检查点绑定 | 恢复时，在状态变化前拒绝输入／定义内容不匹配；允许将新策略重新评估作为新运行。sink 失败不得推进游标。存储与持久作用仍由外部负责。 |

### 性能证据

[Java 机制受控实验](comparison/mechanism-protocol.md)已有 [Ubuntu／Java 17 证据](reports/mechanisms/java17-2026-11-02/README.md)：固定阶段数的四个公开 API／交接用例与两个独立 Exchange 复制用例，不改变生产调度。精确的结果／线程／失败校验、十二个全新基准 JVM 和五个独立白名单 JFR 诊断确定了声明范围。组件成本不能相加解释此前 SEDA 差距；1/16 阶段、饱和负载与媒体实验仍是独立后续工作。

[直接调用状态实验](comparison/direct-state-protocol.md)现已有[完整 Ubuntu／Java 17 证据](reports/performance-audit/direct-state-2026-11-02/README.md)。保留前两次未达到或未能一致满足预登记目标的尝试后，最终原型在管线组装时预绑定不可变后继，每次直接调用仅保留三个引用。84 个全新基准 JVM 中，四阶段原始帧分配从 352 降至 256 B/op（27.27%），三个配对块比值的均值显示耗时减少 20.09%；envelope 分配／耗时减少 8.39%/3.57%。所有已改变的直接调用用例均达到原定逐块目标。独立的预热 JVM 构造探针呈现每条管线约 +136 B、构造加首次直接调用约 +32 B 的代价。会话／异步派发及媒体构造器保持不变；仅用于非异步会话的管线仍承担预绑定初始化。此直接调用结果不代表下方更广的会话／异步前置工作已经完成。九项生命周期回归在两份 core 修订上均通过；完整 Java 17 验证通过 390 项测试及 512 个压力种子。发布仍需当前 PR 的正常受保护主分支门禁。

[性能深度审计](performance-audit.md)以 Ubuntu 配对测量验证了有界的提示词统计／历史优化，完整的不使用历史／完整历史／截短历史矩阵均通过逐字输出和运行时来源检查。其他源码可确认的候选仍需各自负载验证。

当相关负载有助于评估改动时，将这些测量增量与接入工作并行推进。分配实验依赖相应基线，不能先于基线。

| 顺序 | 增量 | 证据与范围 | 验收 |
| --- | --- | --- | --- |
| 1 | 异步 continuation 与 envelope 成本 | **已实现为 [`AsyncContinuationProbe`](../../ominicat-benchmarks/src/main/java/io/ominicat/benchmarks/AsyncContinuationProbe.java)**：`raw-async-4`／`envelope-async-4` 有界外部回调用例，运行于真实单容量会话，单请求在途，精确 nonce／因果／时间校验，执行器／会话资源排空记账（异步重入会结算两个 accepted/processed 项）与 worker join 清理。运行时契约不变。剩余工作：配对 Linux 采集与 GC/B/op 证据。 | 校验、单请求在途与资源排空检查由[探针测试](../../ominicat-benchmarks/src/test/java/io/ominicat/benchmarks/AsyncContinuationProbeTest.java)强制执行；单台 macOS JVM 冒烟计时（非证据）：raw ≈8.3 µs、envelope ≈9.2 µs。在得出结论前发布 Java 17 配对测量（≥2 forks、源码哈希与计时边界）。 |
| 2 | 媒体快照与派发成本 | **已实现为 [`MediaCostProbe`](../../ominicat-benchmarks/src/main/java/io/ominicat/benchmarks/MediaCostProbe.java)**：将构造（防御性快照）与预先构建的不可变帧四阶段直通派发分开测量；pcm-640、pcm-3840、image-64k、image-1m 载荷，复用并在计时内变更源数据防止常量折叠，计时内执行精确快照／只读校验。剩余工作：配对 Linux 采集。 | 快照语义、源变更隔离与派发身份由[探针测试](../../ominicat-benchmarks/src/test/java/io/ominicat/benchmarks/MediaCostProbeTest.java)强制执行；单台 macOS JVM 冒烟（非证据）：构造 0.8–40 µs 随载荷缩放，派发 0.02–0.04 µs。发布 Java 17 配对运行的精确载荷时间／吞吐、B/op 与 GC；不宣称编解码、模型或实时媒体容量。 |
| 3 | 有证据时减少同步调用分配 | **原型已实现**：`SessionInvocation` 将每阶段的 `SynchronousSink` 与捕获 lambda 合并为单个对象（两条会话派发路径），保留线程校验、退役、generation 围栏与终末检查。本地 macOS 冒烟（非证据）：raw-session-4 从 487.9 降至 343.8 B/op（−29.5%），1/16 阶段同步下降；419 项测试与 512 种子通过。配对 Linux 证据：[Ubuntu 运行 44932115058](reports/performance-audit/session-state-2026-11-22/README.md) 观察为 **uncertain（不确定）**——所有会话分配/时间目标在每个块均达标（主用例 raw-session-4 分配 0.7027/0.7027/0.7568，均值 −27.9%），而两条未改动的直接控制在 29 ns 级测量上出现单块时间尖峰（≤1.107）且分配比精确为 1.000000，即字节相同代码上的共享 runner 噪声。完整归档含全部 84 个原始单元已保留；在更安静主机上重跑可升级判定。 | 目标至少降低 10% 分配；在受控主机和测量不确定性下，吞吐或平均往返不能出现超过 5% 的退化。通过 17/21/25 验证和 512 个压力种子，包括过期 sink、错误线程、关闭与引用释放测试。不池化／重新激活 sink，不改变公共 API。未达目标时发布实验结论，运行时保持不变。 |

## 有条件队列

| 项目 | 依赖 | 验收 |
| --- | --- | --- |
| 真实兼容服务试验 | 操作者显式提供端点、所选模型与凭据环境变量名。现有本地协议测试不能满足此依赖。 | 有界、显式启用的调用；验证流式内容、对端 EOF／截止时间之前的取消、错误处理及名额／资源排空。仅发布带服务／运行时／源码上下文的脱敏证据。记录实际失败与支持能力。 |
| 后续传输或 provider 优化 | 当前证据中可复现的回归、profile 热点或负载缺口。 | 改变运行时行为前定义负载、资源预算与故障注入。重跑相关集成测试，附上绑定到已改产物的证据。 |
| 资源预算整合 | 有证据表明文档中的逐层限制无法表达某个所需接入预算；仅参数重复不构成依据。 | 对媒体复制、队列／分支／出口、原生／JVM 开销和插件限制建模；用明确负载验证矛盾与排空。身份、租户配额、计费和分布式接纳留在应用／边缘服务。 |
| 与 provider 无关的音频预处理 | 为可复用媒体插件提供代表性目标语料和明确质量／延迟目标。仅 RMS 能量检测不能满足降噪要求。 | 声明 PCM 格式、逐轨连续性／状态、流式范围、重置／取消及 CPU／缓冲上限。滤波／抑制与下游识别质量应独立于内核吞吐评估，不能仅凭能量推断归属。 |
| 传输无关的操作事件适配器 | 多次需要通过可复用适配器统一观测嵌入式、工作线程和传输驱动操作。 | 限制版本化事件载荷与投递，保留因果／目标引用，在声明提交点注入失败测试。避免把公共事件契约绑定到 HTTP controller 拦截器；授权、保留和持久审计保证由应用／存储负责。 |

## 已完成增量

| 增量 | 结果 | 证据 |
| --- | --- | --- |
| 语音服务部署 YAML | 具体的网关／会话服务 Compose 拓扑和运行时流水线，配置运营方分别提供的 ASR、LLM、TTS 端点、模型、凭据与限制。双语 README 摘录和服务指南将处理职责对应到配置文件。生产 TLS／身份、真实提供方兼容性、容量与恢复仍由运营方及应用负责。 | [服务指南](voice-service-deployment.md)、[发布的 YAML](../../deploy/voice-assistant/runtime.yaml)、[三服务 WebSocket 夹具](../../ominicat-server/src/test/java/io/ominicat/server/VoiceServiceDeploymentTest.java)、[网关探测](../../scripts/check_voice_gateway.py)。Java 17 覆盖率／SBOM 验证通过 391 项测试和 512 个压力种子；验证 Compose 配置，必需的容器作业检查网关启动、认证及 WebSocket 升级。夹具不代表真实提供方验证。 |
| README 部署架构 | 用双语静态拓扑和容器命令说明嵌入式、单实例与多实例部署。源码审查确认会话与 Studio 视图仅在进程内、共享令牌及代理边界、仅反映存活的健康接口、应用负责持久化／恢复及协作关闭。目标负载容量、应用就绪判断与恢复仍需按部署场景实现。 | [部署指南](../../README.zh-CN.md#部署架构)、[图形源码](../../scripts/render_architecture.py)；Java 17 覆盖率／SBOM 验证通过 390 项测试和 512 个压力种子。发行包探测验证公开健康接口及需认证的指标／运行时／活动接口。检查文档新鲜度、链接与预览；PR 当前提交仍须通过受保护 main 的全部五项检查。 |
| 直接调用拓扑与生命周期状态 | 不可变预绑定后继及每次新建的三引用调用保护减少了实测直接调用分配，并保留终点、失败、线程、退役与引用图释放行为。七个配对场景、独立构造探针及 CPU／分配／GC 诊断同时保留前两次未成功尝试和初始化代价。 | [PR #38](https://github.com/g5n-dev/ominicat/pull/38)、[结果与不可变证据](reports/performance-audit/direct-state-2026-11-02/README.md)、[预登记协议](comparison/direct-state-protocol.md)、[生命周期回归](../../ominicat-core/src/test/java/io/ominicat/core/DirectInvocationLifecycleTest.java) |
| Java 机制的受控验证 | 可执行的真实 API、相同交接和预建关联复制探针；每格两个全新进程，在 Ubuntu 保留完整时间／分配／进程 CPU 观察及独立 CPU／分配／GC 图。保留早期完整测量和诊断失败／取消记录；生产运行时未改动，不相加归因 SEDA。 | [PR #37](https://github.com/g5n-dev/ominicat/pull/37)、[结果与不可变证据](reports/mechanisms/java17-2026-11-02/README.md)、[协议](comparison/mechanism-protocol.md)、[失败控制](../../comparison/mechanisms/src/test/java/io/ominicat/mechanisms/PathHarnessTest.java) |
| 锁与生命周期架构 | 中英文锁范围表、真实会话状态转换、回调／引用所有权、HTTP 响应清理与独立的服务器接纳释放条件。两张本地化 SVG 图及静态预览呈现这些边界；CI 检查生成图与源码的新鲜度。运行时行为和已记录性能证据保持不变。 | [PR #35](https://github.com/g5n-dev/ominicat/pull/35)、[锁与生命周期指南](architecture.md#锁职责与回调边界)、[源码与可执行证据](architecture.md#源码与可执行证据)、[确定性生成器](../../scripts/render_architecture.py) |
| Unicode 完整的证据摘录 | 裁剪不再在任一边界切断合法补充字符。正文保持在原始 180 个 UTF-16 单元内，最多另加两个省略号；元数据、规则结果与默认线协议结构保留。 | [PR #34](https://github.com/g5n-dev/ominicat/pull/34)、[边界与独立 oracle 回归](../../ominicat-conversation/src/test/java/io/ominicat/conversation/EvidenceUnicodeTest.java)、[评估／严格 UTF-8／JSON 回归](../../ominicat-server/src/test/java/io/ominicat/server/EvidenceUnicodeWireTest.java) |
| I1a 可选插件能力声明 | 有界不可变描述、按配置查询与显式能力要求检查；旧工厂接口及默认创建行为保留。内置转写分别声明整段终稿支持、边界前部分结果不支持；声明与行为证据分开，不引入已验证标志。更广 I1/I2/I3 仍在计划中。 | [PR #33](https://github.com/g5n-dev/ominicat/pull/33)、[API、可运行检查与验收](plugin-capabilities.md)、[接入边界](integration-contracts.md) |
| 有界提示词构造与性能深度审计 | 提示渲染跳过未使用的评估指标和多余历史实体化。Ubuntu／Java 17 配对测量覆盖九种窗口／历史用例，并逐字校验输出和运行时来源；独立的完整 Linux 内核 profile 为下一步分配假设提供依据。公开 API 与生命周期行为保持稳定。 | [PR #32](https://github.com/g5n-dev/ominicat/pull/32)、[审计与完整结果](performance-audit.md)、[配对原始证据](../../reports/performance-audit/prompt-render-2026-11-01/manifest.json)、[独立提示词回归](../../ominicat-conversation/src/test/java/io/ominicat/conversation/PromptTemplateOracleTest.java) |
| 完整中文文档阅读路径 | 所有项目指南、协议、配置与部署、模块说明和报告叙述均有中文阅读版。内部页面与标题跳转保留中文；所有已发布图表均有中文标签和绑定源文件的 PNG 预览。CI 检查源文新鲜度、可执行示例、API 字面值、表格数值和导航；原始测量归档保持不变。 | [PR #31](https://github.com/g5n-dev/ominicat/pull/31), [中文目录](index.md)、[页面绑定](../i18n/pages.json)、[图表绑定](../i18n/figures.json)、[导航与证据保护测试](../../scripts/test_chinese_docs.py) |
| 易发现的英文／简体中文 README | 主视觉之前提供语言切换。中文版本包含嵌入、插件打包和生命周期示例，并本地化横幅、组成与框架路径图。两版保留相同 Linux 证据；CI 检查译文新鲜度及绑定来源的 PNG。 | [PR #30](https://github.com/g5n-dev/ominicat/pull/30)、[项目首页](../../README.zh-CN.md)、[简体中文](../../README.zh-CN.md)、[翻译词表](../i18n/zh-CN.json)、[图形本地化检查](../../scripts/localize_readme.py) |
| 性能原理与框架执行路径 | 根据源码说明 OminiCat、Pipecat 和 Camel 的同步交接、保留的生命周期成本及原生确认。阶段数 CPU 图和六组比值来自全部 90 个已校验 Linux 进程；README 公开内存取舍与重叠轮次范围。运行时和已记录基准数值均未改变。 | [PR #29](https://github.com/g5n-dev/ominicat/pull/29)、[机制、固定源码与完整比较](performance.md#实测路径为何不同)、[可复现推导与原始证据检查](../../scripts/render_performance_explainer.py)、[派生数据](../assets/framework-costs.json) |
| 静态文档图片预览 | 两版 README 与架构／性能指南嵌入 11 张共享 2× PNG 预览，并链接到可编辑 SVG 原图。读者无需客户端图形引擎或 SVG 嵌入支持；Linux 测量归档未变。 | [PR #27](https://github.com/g5n-dev/ominicat/pull/27)、[预览导出器与来源／哈希／尺寸／链接检查](../../scripts/render_doc_previews.py)、[重生成指南](architecture.md#性能证据与图表源码)、必需的 source-hygiene CI |
| HTTP/1.1 响应关闭声明 | 将关闭 TCP 连接的响应显式声明为 `Connection: close`，包括不支持的 WebSocket 版本。原生 socket 回归检查完整响应体和 EOF；成功升级保留独立握手路径。 | [PR #28](https://github.com/g5n-dev/ominicat/pull/28)、[HTTP 响应边界测试](../../ominicat-server/src/test/java/io/ominicat/server/HttpResponseBoundaryTest.java)、[共享客户端运行时 API 检查](../../ominicat-server/src/test/java/io/ominicat/server/RuntimeApiTest.java) |
| Linux 优先 README 与架构说明 | 两个首页只展示 Ubuntu/CentOS 性能及 Linux 诊断。三张经源码核对的 SVG 图说明组成、执行与独立资源限制；确定性生成器和成本边界指南使图表可审查。数值测量归档未变。 | [PR #26](https://github.com/g5n-dev/ominicat/pull/26)、[架构](architecture.md)、[性能指南](performance.md)、[SVG 生成器](../../scripts/render_architecture.py) |
| Java 17 基线与可中断 HTTP 响应体读取 | 最低 Java 17，在 17/21/25 验证；取消可释放阻塞的本地 HTTP 读取，无需等待对端 EOF。 | [PR #12](https://github.com/g5n-dev/ominicat/pull/12)、[PR #14](https://github.com/g5n-dev/ominicat/pull/14)、[当前 Java 17 验证](reports/java17/http-cancellation/README.md) |
| 性能与 profile 文档 | README 展示实测吞吐、分配、CPU 栈、GC 和资源排空，并区分负载范围。 | [PR #13](https://github.com/g5n-dev/ominicat/pull/13)、[PR #15](https://github.com/g5n-dev/ominicat/pull/15)、[内核 profile](reports/java17/kernel/profiles.md) |
| 完整 profile 导出与可读图形 | 显式采集／导出 64 帧栈，完整渲染提供的栈，汇总保留热点权重，并提供 GC 暂停时间线。从原始 Java 17 记录恢复更深栈，不替换测量结果。成功采集会先生成全部图，再移动本地原始导出。 | [生成器回归](../../scripts/test_summarize_profiles.py)、[打包控制](../../scripts/test_package_profiles.py)、[已恢复 profile](reports/java17/kernel/profiles.md) |
| 可重复规划与证据采集 | 持续维护验收队列、按需 profiling、完整结果校验、白名单／校验和诊断以及经隐私检查的失败输出。 | [工作流](../../.github/workflows/performance.yml)、[报告校验](../../scripts/test_report.py)、[打包控制](../../scripts/test_package_profiles.py)、[失败控制](../../scripts/test_profile_failure.py) |
| 跨项目契约审查 | 根据源码区分现有机制、拟议兼容契约与外部职责，并提供显式负向验收案例。I1a 声明子集已经实现；其余 I1 及 I2/I3 仍在队列中。 | [设计与验收计划](integration-contracts.md) |
| 时间／注释覆盖审查 | 区分中间转写修订与通用片段变更、规则结果与独立注释，以及本地归约与外部发布保证。可选能力的实现仍在队列中。 | [语义与验收计划](temporal-annotations.md) |
| 最小能力架构审查 | 移除强制的编辑／媒体依赖，限定跨生产者引用，并将缓存可用性与结果有效性分开。指标与一致性检查针对实际声明的能力。 | [可选能力](temporal-annotations.md)、仓库架构审查指引 |
| T1a 不可变媒体引用 | 可选的来源／生产者限定区间版本值、显式区间／点／未知位置、PCM 每通道单位、精确给定帧边界和有界二进制导入导出。新增二十项测试；对应 Java 17 全量验证共 276 项、512 个压力种子。无内核源码或依赖变化。 | [API 指南](media-references.md)、[值／映射测试](../../ominicat-conversation/src/test/java/io/ominicat/conversation/reference/MediaReferenceTest.java)、[I/O 测试](../../ominicat-conversation/src/test/java/io/ominicat/conversation/reference/MediaReferenceIOTest.java)、[验证](reports/verification.md) |
| Studio 任务大盘与独立管线调试器 | 任务／内容列、阶段调用观测、输出卡片及有界活动回放与详情；独立多模态调试器。连接级显式启用的服务端观测、游标缺口及脱敏预览，帧载荷与内核派发不变。HTTP/WS、异步取消、记录边界与浏览器生命周期测试，以及资源排空证据。原生滚动／拖动审查、可见模块端口和独立列滚动。 | [Studio 指南](studio.md)、[运行时 API 测试](../../ominicat-server/src/test/java/io/ominicat/server/RuntimeApiTest.java)、[浏览器控制](../../scripts/test_console.cjs)、[验证](reports/studio/README.md) |
| 可复现的跨框架排队比较 | 同机 Java 17／CPython 3.12 原生排队 W=1 路径，Pipecat 1.15.0 与 Camel 4.22.2 LTS；1/4/16 阶段共 45 个全新进程，精确输出／生命周期校验、源码／依赖哈希，以及可读吞吐／延迟／RSS 图。独立插桩不进入主计时。 | [PR #24](https://github.com/g5n-dev/ominicat/pull/24)、[协议](comparison/protocol.md)、[结果](reports/comparison/java17-2026-10-31/README.md)、[失败控制](../../comparison/tests/test_evidence.py) |
| 自动 Linux 框架性能证据 | Ubuntu 24.04 原生环境与以摘要固定的 CentOS Stream 9 用户态各通过 45 个全新进程及独立 JFR/cProfile 诊断，共验证 17,406,385 个测量输出。校验发行版／源码／内核／架构绑定、CPU/libc／资源范围、真实图形导出控制及不可变 CI 产物。采集现改为手动触发以控制 CI 成本，受保护 main 的五项 PR 检查仍为必需。 | [PR #25](https://github.com/g5n-dev/ominicat/pull/25)、[成功 Linux 运行](https://github.com/g5n-dev/ominicat/actions/runs/41222330745)、[图表及源码／归档溯源](reports/comparison/README.md)、[Linux 失败控制](../../comparison/tests/test_linux_evidence.py) |

本队列提出工作，不声称尚未实现的优化正确或更快。已记录主指标始终绑定原始源码、负载和主机，直到出现经审查的替代测量。
