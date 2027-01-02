<!-- ominicat-language-nav -->
**简体中文** · [English](../architecture.md) · [中文文档目录](index.md)
<!-- /ominicat-language-nav -->

# 运行时架构

OminiCat 是用于多模态会话的 Java 17+ 微内核。内核提供调度与生命周期机制；插件提供媒体处理、模型调用和应用策略。接入新的提供方无需修改内核。

[![OminiCat 模块边界与组装](../assets/previews/architecture-overview-zh-CN.png)](../assets/zh-CN/architecture-overview.svg)

图中将依赖与组装关系同帧流分开。Java 应用可以直接使用内核。服务器 YAML 与工厂发现提供可配置容器体验；提供方和会话状态依赖核心契约，不会成为内核策略。启动时发现工厂，再为每个 WebSocket 会话创建配置中的处理器。

| 模块 | 职责 | 生产依赖 |
|---|---|---|
| `ominicat-core` | 帧、信封、处理器 SPI、生命周期、有界队列与组合 | 仅 JDK |
| `ominicat-conversation` | 最终转写窗口、策略评估、提示组合与步骤流程 | Core |
| `ominicat-providers` | PCM 工具、转写门控与兼容 HTTP 模型适配器 | Core、Jackson |
| `ominicat-server` | Netty WebSocket／HTTP、YAML 组装、鉴权、指标与调试页 | Core、插件、Netty、Jackson |
| `ominicat-benchmarks` | JMH、分配与有界负载测量 | Core、Conversation、JMH |

## 两条执行路径

[![直接调用、会话所有权与异步重入](../assets/previews/execution-path-zh-CN.png)](../assets/zh-CN/execution-path.svg)

| 入口 | 执行与所有权 | 成本边界 |
| --- | --- | --- |
| `Pipeline.process(frame, sink)` | 在调用方线程同步调用处理器。调用方串行访问有状态处理器，并负责清理。已被会话接管或包含 `AsyncProcessor` 的管线拒绝直接使用。 | 非空流水线在首次直接调用时绑定不可变的 `DirectStage` 链。每次调用处理器都会传入新的 `DirectInvocation`，仅在该次调用期间有效。不引入会话 FIFO 或阶段间编解码。 |
| `openSession(...).trySubmit(frame)` | 有界 FIFO 为一个所有者工作线程提供任务。`SessionQueue` 用按需增长的环形缓冲区保存帧，最大长度是配置容量。阶段编号零代表外部输入，异步续接的下一阶段编号与帧按位置对应。工作线程取走帧时清除引用。切换代次时，最多 8192 个槽位的环会清空占用的两个区段。更大的环在同一把锁内释放全部帧和阶段编号数组。首个数组最多存储 65536 项，上一代的积压数量可以加速这个数组在下一代的扩容。更大的积压按需分段，每段最多 65536 项。窗口移动时可以复用同样大小的空段。在发布完成通知前，工作线程释放队列数组和异步操作记录。指标仍可查询。 | 同步调用使用 `SessionInvocation` 保存续接并检查所属线程。执行仍有队列锁、generation 检查和线程交接成本。已接纳的入队顺序决定续接顺序。 |

每次构建都固定处理器引用的顺序。数组还有空位时，构建器只复制已填充的部分。数组已满时，下次追加必须分配新空间，原数组就可以用作快照。会话根据快照[按阶段下标续接](performance-audit.md#会话路由与调用作用域)。仅用于会话的流水线不会构建直接调用链。

非空同步流水线首次直接调用时，调用方从最后一个处理器向前逐个建立 `DirectStage` 节点。每个节点的 `processor` 和 `next` 引用都为 final。初始化期间对快照数组加锁，再通过 volatile 头节点发布整条链。处理器在锁外执行。并发调用共享拓扑，各自保存调用状态。[直接调用入口测量](performance-audit.md#直接调用的流水线入口)覆盖构建、首次使用、重复调用和打开会话。

下图展示的是早期实现，它在构建流水线时就建立了直接调用链和索引。

[![早期直接调用节点索引与逐次调用状态](../assets/previews/reports--performance-audit--direct-state-2026-11-02--structure-zh-CN.png)](../assets/zh-CN/reports/performance-audit/direct-state-2026-11-02/structure.svg)

[配对结构实验报告](reports/performance-audit/direct-state-2026-11-02/README.md) 记录了早期预先建立调用链的成本。在采用预建处理器桩的四阶段构造 fixture 中，管线构建的分配增加约 **136 B/op**；构建管线并进行首次直接调用的合计分配增加约 **32 B/op**。这些是在已预热 JVM 中测得的新管线成本，不是 JVM 冷启动延迟，也不是存活堆统计。评估实测稳态直接分发收益时，需要同时考虑新增的组装工作。这些不同的 fixture 无法给出精确的盈亏平衡调用次数，直接路径收益也不能证明默认会话执行变快。

Netty NIO 事件循环负责连接建立、帧解码和传输计时。升级后，服务端通过 `PipelineSession.openOnWorker` 在同一个会话工作线程上创建处理器、派发帧、编码输出并清理资源。`PipelineAssembly` 负责组装过程，失败时逆序关闭已创建的阶段。移交成功后由会话独占管线。Java 调用方仍可在已经构建好的管线上调用 `openSession`。

源码：[Pipeline](../../ominicat-core/src/main/java/io/ominicat/core/Pipeline.java)、[SynchronousSink](../../ominicat-core/src/main/java/io/ominicat/core/SynchronousSink.java)、[PipelineSession](../../ominicat-core/src/main/java/io/ominicat/core/PipelineSession.java)、[服务器回调与输出](../../ominicat-server/src/main/java/io/ominicat/server/WebSocketEndpoint.java)。

## 契约

`Frame` 是开放接口。扩展可引入事件，无需修改中央子类型列表。内置媒体帧对输入字节建立快照，返回独立的只读缓冲区。音频为交错排列的有符号 PCM16 小端数据；`streamId` 标识音轨，`startSample` 表示按通道计的采样位置（`-1` 表示不可用）。

`Transcript` 将说话人身份与应用角色分开。来源提供稳定的 `segmentId`、非负修订号、时间范围、最终标志与置信度（`-1` 表示不可用）。ASR 来源修订片段时间范围时，必须使用显式 ID。六参数便捷构造函数根据说话人／时间范围派生 ID，适用于简单不可变片段。

`transcript-gate` 明确区分中间结果替换与最终提交：修订替换较早的中间结果；相同的已提交最终结果被抑制；矛盾的已提交事实导致失败。去重仅覆盖保留的 ID。会话窗口评估已提交最终结果并提供淘汰计数，不会把保留窗口称作完整会话。

`FrameEnvelope` 本身也是帧。`EnvelopeProcessor.wrap` 在保留会话、轮次与关联 ID 的同时，为输出帧派生新 ID 和因果链接，也适用于异步输出。回放时注入 ID 和单调时钟。简单本地管线和低开销内核仍可使用裸帧。纳秒字段共享一个本地单调时钟域；远程采集时钟必须由驱动归一化后才能比较。这些由调用方管理的 ID 是关联数据，不是鉴权身份。

`Failure` 和带作用域的 `Cancel` 是类型化应用事件。当前 generation 的处理器异常会使所属会话失败。通用传输将带作用域的取消事件传给应用逻辑；显式 `interrupt` 命令中断当前会话 generation。管理请求 ID 的应用必须实现请求级取消，不能把一个请求等同于整个会话。

## 调度与所有权

同一份 Java 17 字节码可运行于 Java 17、21 和 25。`WorkerThreads` 在 Java 17 使用命名守护平台线程，在 Java 21+ 通过公开 JDK API 发现虚拟线程工厂。工作线程能力发现发生在初始化期间，不在帧分发路径中。两个后端的分支执行器都有显式并发与队列上限。详见 [Java 兼容性](java-compatibility.md)。

`WorkerThreads.TaskExecutor` 使用有界先进先出队列。`Future.get` 等待超时后任务仍有效。显式取消排队中的 `submit` 任务或 `invokeAll` 批量超时取消会标记待回收项。队列满时，提交方在拒绝前可扫描一次回收已取消的直接提交项。容量不超过 128 时直接做有界扫描。较长队列共享取消标记，所有任务仍有效时可跳过扫描。运行中的任务仍会占用工作线程直至退出。`ExecutorCompletionService` 的包装任务需要执行才能发布内部任务的完成通知。

会话工作线程从只使用一次的 `Runnable` 接收会话、可选的已认领管线和输出接收器，进入事件循环前清空这几个字段。即使虚拟线程已退出，线程对象仍可能引用启动任务。执行期间由工作线程栈持有这些参数。完成通知表示清理已完成，`Thread.join` 还会等待运行方法返回。

每个会话独占新建的管线及处理器实例。同步处理器调用、重置钩子和清理都在一个会话工作线程上串行执行。处理器可同步输出零帧、一帧或多帧，不得保存同步 `FrameSink` 供以后使用。

`PipelineAssembly` 在包装之前检查实例是否重复。服务端逐个比对此前已取得的对象引用，整个管线最多 64 个阶段。检查无需调用插件的相等性方法，也无需全局保存活跃处理器。预检和工作线程初始化共用同一项检查，后者还会添加会话专用的包装器。

`AsyncProcessor` 是独立的回调契约。它的 emitter 携带原始取消 generation，把续接放入队列，从下一阶段继续。回调线程绝不直接进入下游处理器。续接共享有界会话队列；活跃异步调用另有独立计数上限。`tryEmit` 成功只表示队列接纳，不表示下游已执行或结果已交付。生产者必须处理拒绝，并最终调用 `complete()` 或 `fail()`。

## 锁职责与回调边界

[![锁职责、回调交接与 HTTP 响应体所有权](../assets/previews/locking-boundaries-zh-CN.png)](../assets/zh-CN/locking-boundaries.svg)

每个会话由一个工作线程串行处理状态。`ReentrantLock` 协调接纳、回调、队列操作与生命周期变化。工作线程在每个同步阶段和输出入口读取 volatile 代次，无须重复获取会话锁。中断、失败和取消都在锁内发布新代次。排空期间当前代次保持有效，最后一次派发结束后才会终止。异步接纳仍在同一把锁内检查代次、容量并入队。

唯一的工作线程在会话锁内登记等待，初始通过 `LockSupport` 直接挂起，提前发出的唤醒信号会留下许可。当限时提交者首次需要等待空位时，FIFO 已满，之前直接挂起的工作线程已收到唤醒信号。此后工作线程改用独立的 `Condition` 等待，在生产者持锁时先进入锁的等待队列，减少提前唤醒后再次竞争锁。每次唤醒后工作线程重新获取锁并检查状态，优先处理重置，再处理帧。通常工作线程在统计上一项结果的同一锁区间内选出下一项。发生背压且队列为空时，工作线程可以在挂起前释放锁并调用一次 `Thread.yield()`。重新获得锁后再次检查中断、终止和待处理项。即使调度器忽略此提示，正确性仍有保障。工作线程在锁外调用处理阶段。生产者在独立的容量条件变量上等待，每次出队唤醒一个等待的生产者。若生产者醒来时已经超时或在重新获取锁期间被中断，它会把空位交给下一位等待者。入口关闭或代次变化会唤醒所有等待者。FIFO 从成功接纳时开始排序，会话不保证竞争空位的调用方之间公平。

`submit(frame, timeout)` 对获取锁和等待容量共用一次单调计时预算。零时长只尝试一次。线程调度与条件等待后重新获取锁可能推迟返回，但等待超时后不能再入队。`submit` 和 `trySubmit` 等待期间若会话发生中断，旧提交都会被拒绝并计入拒绝数。只有已接纳工作才能计入取消数。限时等待期间若调用线程自身被中断，方法会抛出异常，不计入接纳数或拒绝数。

| 保护机制 | 保护的职责 | 持有期间的边界 |
| --- | --- | --- |
| 会话 `ReentrantLock` 与 `Condition` | 入口状态、代次更新、FIFO、活跃句柄、取消队列与指标 | 获取锁超时会直接更新原子拒绝计数。处理器调用、取消动作、重置钩子与逆序清理均在此锁外执行。 |
| 信封与可选观测包装器的 monitor | 回调终态、元数据与委托句柄引用 | 输出时可能在仍持有包装器 monitor 的情况下进入核心会话锁。提供方取消动作在包装器释放自身 monitor 后执行。 |
| 显式并行分支锁 | 每个分支的处理、重置与关闭所有权 | 分支代码执行时持有自身锁。这不同于调用处理器前即释放的会话锁。 |
| HTTP 响应体 `stateLock` | 订阅和需求量、当前字节缓冲区与终态 | 条件等待期间释放锁。`Subscription.request(1)` 和 `Subscription.cancel()` 在锁外调用。 |
| 服务器 `outputLock` | WebSocket 中断、输出代际检查、可写性、字节预留与写入提交 | 服务端在持有此锁时使代际失效或提交输出。工作线程核对派发代次与已发布的代次。写入完成后归还预留量。 |
| `PluginRegistry` 私有映射表锁 | 类型注册、列举和未命中时的二次查找 | 已注册的类型不可替换。成功命中时直接读取并发映射。所有插件回调都在此锁外执行。 |
| 旧工厂锁 | 同一注册表中旧工厂的 `type` 与 `create` 调用串行执行 | 同线程可重入。显式声明 `ConcurrentProcessorFactory` 的工厂绕过此锁。独立的 `describe` 回调不获取此锁。 |
| 可选 `ActivityJournal` monitor | 环形记录写入、会话编号、游标信息、事件引用与一份编码页面 | `json` 在锁内复制至多 128 个不可变事件引用，随后在锁外编码。只有游标与日志版本均相符时才能复用结果。 |

对于带信封且开启观测的异步输出，包装器嵌套顺序为信封 monitor → 观测 monitor → 会话锁。观测包装器追加 journal 事件前，核心已释放自己的锁，但包装器 monitor 可能仍被持有。这是当前实现的嵌套关系，不表示任意插件调用都无锁，或总在所有锁外执行。Studio 观测需要显式启用；序号表示 journal 插入顺序，不是全局因果顺序。

直接路径每次新建的 `DirectInvocation` 仅持有 `owner`、`nextStage` 和 `output` 引用，只允许在所属调用线程上输出。处理器返回或抛出时，`finally` 调用 `retire()` 并清除全部三个引用。`owner == null` 表示调用已退休；所属线程仍有效时，`nextStage == null` 是合法的末端调用，会转发给输出。句柄不会池化或重新激活。无状态的直接调用可以重叠执行，不共享调用所属线程、输出或可变游标；有状态处理器仍由调用方串行访问。

会话用一个 `SessionDispatch` 绑定处理器数组、终点输出接收器、代际检查及可选异步回调。队列中所有待处理任务属于同一个代际。每次轮次中断、取消或失败都在持有会话锁时推进代际并清空队列。工作线程选取一帧时将当前代际复制到私有 `Dispatch`，后续中断不会改写该值。记账或等待前，工作线程在 `finally` 中清空帧引用。该绑定持有所属工作线程。每次同步调用新建 `SessionInvocation`，只保存下一个索引和一个指向绑定的引用，并在 `finally` 中清除该引用。阶段退出时，即使插件仍持有失效句柄，这些引用也会释放，复用时会报生命周期错误。使用 `SynchronousSink` 的组合包装器会在 `finally` 中清除所属线程与下游委托。活跃异步回调通过共享代际保持会话存活。退出后，句柄无法继续持有会话或其他回调。信封包装器在结束时还会断开 emitter、元数据、ID 供应器与时钟引用。插件或 SDK 如果自行捕获了媒体或应用对象，仍需自行管理那些引用。

## 生命周期、取消与释放

[![会话状态、generation 隔离与资源释放](../assets/previews/session-lifecycle-zh-CN.png)](../assets/zh-CN/session-lifecycle.svg)

| 操作 | 状态与已接纳工作 | 完成边界 |
| --- | --- | --- |
| 普通 `Frame.Control(END)` | 应用载荷，没有隐含的内核状态变更。服务器在接纳 END 命令后，另行调用 `finish()`。 | 标记可能在更早的异步调用发出最终续接前经过下游，并不是排空屏障。 |
| `finish()` | `OPEN` → `DRAINING`。关闭外部入口；活跃 emitter 仍可在容量允许时加入续接。 | 工作线程等待 FIFO 为空且没有活跃句柄后，再执行清理。永不结束的回调可能阻止排空；插件需要有限截止时间。 |
| `interrupt()` | 仅在 `OPEN` 生效：推进 generation、清空排队工作、使句柄失效并中断处理。构造期间只安排重置，入口保持开放。 | 工作线程先执行取消动作，再按阶段顺序执行 `onInterrupt()` 重置，随后恢复处理工作。任一取消动作失败或当前 generation 重置失败时，进入 `FAILED` 并清理。重置会在首个抛错钩子处停止，不再续接工作。多次请求可以合并成一次重置，不保证每次请求都对应一次钩子调用。 |
| `close()` | `OPEN` 或 `DRAINING` → `CANCELLED`：关闭入口、清空排队工作、使句柄失效并中断工作线程。 | 不等待合作式清理即返回。完成 future 报告取消及保留的清理错误。 |
| 当前 generation 的处理器异常或活跃 `AsyncEmitter.fail()` | 会话进入 `FAILED`，推进 generation，取消待处理与活跃工作。 | 取消动作与阶段逆序清理均先于异常完成；清理错误会附加保留。 |

工作线程在会话锁内接管整批取消动作，解锁后依次执行。此时所有活跃句柄都已退出，且只有该工作线程能再登记新动作。重复打断不会中断正在进行的取消动作。下一次释放或重置前会清除残留中断。某次释放失败后，仍会按登记顺序执行剩余动作。最终收尾时，它排空剩余取消动作，逆序关闭处理器，发布逻辑 `TERMINATED`，再完成 future。`completion()` 是这个清理屏障。future 在工作线程上完成，因此同步完成回调可能在线程返回前就在该线程上运行；它不保证物理线程已经完成 `Thread.join()`。

`PipelineSession` 在会话锁内统计活跃回调数。每个代际首次注册会创建一个共享的会话引用。即使 JVM 没有跟踪所有虚拟线程，等待中的工作线程也能恢复。正常完成只断开单个句柄。中断、失败或关闭会清空共享会话引用并将活跃计数归零，无需遍历回调。句柄观察到代际已断开时会重新检查自身是否仍属于该代际，以区分此前已正常完成的情况。另有一个会话弱引用供迟到拒绝计数使用。提交依然在锁内复核成员资格与容量。

登记异步回调时，工作线程会获取会话锁。立即获取失败时，工作线程通过 `Thread.yield()` 给当前持锁方一次调度机会。即使调度器忽略该提示，工作线程也会正常获取同一把锁，仍在锁内检查代际并决定完成、取消及清理顺序。

[CancellationActions](../../ominicat-core/src/main/java/io/ominicat/core/CancellationActions.java) 按句柄登记顺序保存清理动作。句柄记录槽位编号。外层调用尚未结束时，上游同步接收器可以再次进入异步阶段。即使内层先提供清理动作，预留槽位也能保证外层动作在前。失效后才登记的动作排在当时已需执行的动作之后。回调正常完成会立即清空对应动作。新建的环形数组可直接移除首尾，并跳过一个内部空位。空位尚在时再次移除、复用该空位或回绕后扩容，都会引入稀疏链接，保持顺序且不会移动任何存活的槽位。容量曾超过 8192 个槽位的批次清空后即丢弃。执行清理动作的耗时仍随数量增长。中断确认可以先于清理动作到达，新输入要等清理完成。

只有工作线程能读取或关闭取消注册作用域。它先将最新的动作写入 volatile 字段，再检查句柄是否已完成。正常完成先清空句柄的活跃状态，再在会话锁内清空这个字段。两者并发时至少一方能观察到对方的操作。工作线程在同一把锁内将尚未完成的动作转入有序表，随后才登记下一个句柄或开始清理。只有重入时填充预留槽位才需要立即获取锁。

`complete()` 结束一次异步调用，不确认其已入队输出是否已被消费。正常完成会清除注册的取消动作，而不执行它；插件必须自行释放正常路径的提供方资源。取消动作只允许在会话工作线程的 `processAsync` 调用期间注册一次。若失效早于注册，工作线程仍会为失效时尚未结束的句柄执行一次取消动作。提供方已成功调用 `complete()` 时，正常清理仍由提供方负责。一个已正常完成的句柄，即使随后会话被中断，也仍保持正常完成状态；但此前已入队的输出仍可能被后续中断丢弃。

代际检查阻止旧续接入队，并检查下游入口。WebSocket 输出端先编码处理器输出，再获取 `outputLock`。持锁后，`PipelineSession.isCurrentOutput()` 核对工作线程的当前派发代际，然后才预留字节并提交写入。中断处理器获取同一把锁，使代际失效，并把确认帧排入 Netty 事件循环，放在工作线程已提交写入之后。关闭帧也会排在已经提交的写入和确认之后。编解码和处理器代码在会话锁外执行。

接纳 `END` 后继续排空，此时中断确认表示收到命令。开放会话中的确认表示逻辑失效已经生效，工作线程重置、提供方清理与客户端播放有各自的完成边界。见 [WebSocket 协议](protocol.md#控制取消与失败事件)。

WebSocket 会话构造可选配 `initializationTimeoutSeconds` 时限。事件循环在启动工作线程前安排取消任务。工作线程在各工厂之间以及交付完整管线前检查已用时间。工厂若忽略取消，接纳名额会保留到工作线程释放部分或完整管线。构造成功后计时结束，与排空及连接空闲时限相互独立。

`PipelineSession.interruptWithResetObserver(Runnable)` 可接收一个重置成功通知。被更新的打断取代或终止时，内核丢弃待选通知。在会话锁内选取通知，工作线程在锁外执行，随后才分发替换输入。WebSocket 适配器在输出锁下排序每个新令牌和确认，已选中的旧通知无法解除新令牌。启用 `resetTimeoutSeconds` 时，全部令牌共用同一单调时限，直至重置成功。事件循环计时器和工作线程都会检查到期状态。超时策略与关闭顺序归传输层管理。

WebSocket 处理器可在接纳 `END` 后设置一次 `drainTimeoutSeconds` 时限。它属于连接策略，由通道事件循环管理计时器。处理完成与超时竞争一次终结关闭。到期后发起取消，接纳名额仍要等到通道失活和处理清理均完成后释放。内核保留原有的 `finish()` 行为。

配置重置或排空时限后，`PipelineAssembly` 会在信封处理和活动记录的外层用 `DeadlineStage` 包装每个已配置的阶段。包装器保留 `Processor` 与 `AsyncProcessor` 的区别。每次进入阶段前，它请 `WebSocketEndpoint` 检查排空时限，进入重置钩子前则同时检查两项时限。即使通道线程繁忙，过期的调用也无法再启动下一阶段。异步阶段通过 `AsyncEmitter.isCancelled()` 检查取消状态时，也会复核排空期限。提供方工作线程取出排队请求时会检查，即使会话线程和事件循环同时繁忙也可生效。查询在复核时钟前释放会话锁。到期后回调可进入 `outputLock` 发起取消，取消动作另由会话线程执行。弱引用避免被缓存的回调持有连接。已开始的请求仍需配合取消。清理始终交由底层阶段执行。内核负责执行顺序与取消，服务端选择时钟和关闭原因。

工作线程在预留处理器输出与清理完成时检查同一单调排空时限，避免事件循环繁忙时接纳过期结果。工作线程无法推进时仍由计时器请求取消。

传输另有生命周期。裸 TCP 连接槽位在 channel 关闭时归还。已接纳的 WebSocket 会话槽位则只归还一次，而且必须同时确认 socket 已不活跃、工作线程清理已完成。单独关闭 socket 不会释放该会话容量。Netty 写出 future 归还载荷字节预留量，也不表示对端已消费消息。

`OminiCatServer` 负责监听、HTTP 路由、令牌校验和升级决策。准入成功后，将握手、名额和可选活动记录器交给 `WebSocketEndpoint`。端点在会话间共享已校验配置、处理器装配器、帧编解码器和累计计数器。每个通道独立管理工作线程、各项时限及输出顺序锁。会话回调不再通过外部类引用持有 HTTP 服务及其解析后的令牌。

`ServerCapacity` 管理当前连接、工作线程与待写字节，与累计计数分开。升级失败的连接断开时即可释放其会话，无需等待从未启动的工作线程。每会话的锁只保护归属与计数，计时器、处理器回调和网络写入均在锁外操作。即使槽位已分给新会话，迟到的写入完成通知仍只归还原会话的字节。

`WebSocketWrites` 按先进先出顺序将已预留额度的回复交给通道事件循环。监视器保护当前可追加位置以及 256 帧、16 KiB 两项限制。每个任务最多处理 32 帧，取走任务后在锁外调用 Netty。打断确认会封住交接队列，防止新轮次插入旧任务。

`WriteDeadline` 在通道事件循环上运行。每次刷出时，最多八个尚未完成的分组写入共用一个定时器。每次完成时检查计时器，到期时检查各条写入。一次完成仅清除对应的引用，最后一次完成取消定时器。每条回复仍独立处理成功、失败和字节归还。见[慢读端检查](performance-audit.md#每次刷出共用一个写入定时器)。

### HTTP 适配器与响应所有权

默认情况下，内置 `openai-chat`、`openai-transcribe` 和 `openai-speech` 工厂创建同步 `Processor`。会话工作线程发起 HTTP 请求并读取响应。JDK Flow 回调向 [PublisherInputStream](../../ominicat-providers/src/main/java/io/ominicat/providers/PublisherInputStream.java) 交付一个按需请求的 `List<ByteBuffer>` 批次。终态单独记录，先前收到的字节始终先于 EOF 或错误交付。回调不使用 `AsyncEmitter`，也不执行下游阶段。批次和终态共用一把锁，无须为每个批次创建队列项，也没有独立的读取线程。原始响应字节预算单独计量。

启用 `providerQueueCapacity` 后，[有序适配器](ominicat-providers/README.md#有序的提供方队列)用专属工作线程依次执行 HTTP 请求。仅转写阶段可在之前提交的工作全部完成时，直接在会话工作线程缓冲音频。`QueuedProvider` 将提交数与串行工作线程发布的完成数比较。跳过或执行前已取消的任务不能解锁这条路径。重置会等旧工作线程退出后才清零两项计数。适配器在入队前登记取消操作，`AsyncEmitter` 通过会话 FIFO 从下一阶段继续执行。重置或关闭前等待各自的工作线程退出。转写和聊天各用独立队列后，会话工作线程仍可交付上一轮语音回调。工作线程数和活跃句柄数会变化，会话接纳和内核调度方式保持不变。可选的 `providerQueueTimeoutMillis` 复用 HTTP 计时线程，工作线程在每次开始前也会检查单调时钟。等待超时沿用已有的分代失败回调。

各适配器决定何时重置 `contentIdleTimeoutMillis`。`ChatFactory` 在非空文本交付后续期，`SpeechPcm` 在完整音频包交付后续期。`BodyDeadline` 取该时限与固定响应时限间的较早者。传输等待和缓冲数据检查共用该时钟。HTTP 读取器无需了解 SSE 语法或 PCM 边界。

响应头到达后开始独立的响应体总时限。每次读取和处理已缓冲的 SSE 事件时，都会检查实际经过时间，即使定时关闭连接的任务延后也能生效。可选的 `bodyIdleTimeoutMillis` 为每次非零长度读取提供一份单调时钟预算。空批次不能续期，收到字节也不会延长总时限。条件等待使用剩余时间，无须逐块安排定时任务。空闲超时抛出 `HttpTimeoutException`。被中断的读取会恢复中断标志并抛出 `InterruptedIOException`。两者均会关闭流，清除缓冲区与订阅引用，唤醒读取方并在锁外取消仍活跃的订阅。迟到数据会被忽略。每个适配器都会关闭 `Response` 并取消总时限任务，解析或下游代码抛出异常时也一样。共享 HTTP 连接池与守护定时器的生命周期与进程一致。

Chat 可能在稍后的提供方错误发生前就已经输出文本；没有 `[DONE]` 时不会输出成功的 `TURN_END`。默认情况下，Speech 在交付前校验整个 PCM 响应。启用 `pcmChunkMillis` 后，可在同一次 HTTP 请求期间交付先读满的分块。每一块都是不可变快照，后续失败无法撤回。转写与语音合成在请求前已消耗相应缓冲输入，失败不会自动将它重新排队，也不会自动重试远端操作。转写中断会丢弃待处理 PCM，同时保留已接纳采样的时间线。这些本地清理动作均无法回滚提供方已经收到的远端请求。

### 源码与可执行证据

| 契约 | 实现 | 本地可执行证据 |
| --- | --- | --- |
| 有界回调 → FIFO → 工作线程续接；END 与排空的区别 | [PipelineSession](../../ominicat-core/src/main/java/io/ominicat/core/PipelineSession.java)、[AsyncEmitter](../../ominicat-core/src/main/java/io/ominicat/core/AsyncEmitter.java) | [AsyncSessionTest](../../ominicat-core/src/test/java/io/ominicat/core/AsyncSessionTest.java)、[AsyncRaceStressTest](../../ominicat-core/src/test/java/io/ominicat/core/AsyncRaceStressTest.java) |
| 直接／会话调用生命周期与回调引用释放 | [Pipeline](../../ominicat-core/src/main/java/io/ominicat/core/Pipeline.java)、[SynchronousSink](../../ominicat-core/src/main/java/io/ominicat/core/SynchronousSink.java)、[EnvelopeProcessor](../../ominicat-core/src/main/java/io/ominicat/core/EnvelopeProcessor.java) | [DirectInvocationLifecycleTest](../../ominicat-core/src/test/java/io/ominicat/core/DirectInvocationLifecycleTest.java)、[SinkLifetimeTest](../../ominicat-core/src/test/java/io/ominicat/core/SinkLifetimeTest.java)、[RetiredCallbackRetentionTest](../../ominicat-core/src/test/java/io/ominicat/core/RetiredCallbackRetentionTest.java)、[SessionSinkRetentionTest](../../ominicat-core/src/test/java/io/ominicat/core/SessionSinkRetentionTest.java) |
| 并行分支处理／重置／关闭的串行化 | [ParallelProcessor](../../ominicat-core/src/main/java/io/ominicat/core/ParallelProcessor.java) | [CompositeLifetimeTest](../../ominicat-core/src/test/java/io/ominicat/core/CompositeLifetimeTest.java) |
| HTTP 需求量、终态顺序、取消与截止时间 | [CompatibleClient](../../ominicat-providers/src/main/java/io/ominicat/providers/CompatibleClient.java) | [PublisherInputStreamTest](../../ominicat-providers/src/test/java/io/ominicat/providers/PublisherInputStreamTest.java)、[ProviderFaultMatrixTest](../../ominicat-providers/src/test/java/io/ominicat/providers/ProviderFaultMatrixTest.java) |
| 提供方响应体保持开启：断连释放及同一 socket 的中断恢复 | [ChatFactory](../../ominicat-providers/src/main/java/io/ominicat/providers/ChatFactory.java)、[会话生命周期](../../ominicat-server/src/main/java/io/ominicat/server/WebSocketEndpoint.java) | [HttpBodyCancellationTest](../../ominicat-server/src/test/java/io/ominicat/server/HttpBodyCancellationTest.java)、[SpeechFactoryTest](../../ominicat-providers/src/test/java/io/ominicat/providers/SpeechFactoryTest.java) |
| 声明与工厂创建的区别；可选活动记录顺序与上限 | [PluginRegistry](../../ominicat-core/src/main/java/io/ominicat/core/spi/PluginRegistry.java)、[ActivityJournal](../../ominicat-server/src/main/java/io/ominicat/server/ActivityJournal.java) | [PluginCapabilityTest](../../ominicat-core/src/test/java/io/ominicat/core/spi/PluginCapabilityTest.java)、[ActivityJournalTest](../../ominicat-server/src/test/java/io/ominicat/server/ActivityJournalTest.java)、[ActivitySessionTest](../../ominicat-server/src/test/java/io/ominicat/server/ActivitySessionTest.java) |

这些 fixture 验证本地调度、协议与清理行为，不证明远端服务可用性、模型质量、通用内存上限或生产环境关闭延迟。

## 独立资源限制

[![队列、异步、分支与传输边界](../assets/previews/bounded-runtime-zh-CN.png)](../assets/zh-CN/bounded-runtime.svg)

| 边界 | 已实现的限制 | 单位与重要范围 |
| --- | --- | --- |
| 待处理会话工作 | 使用 `ReentrantLock` 和 `SessionQueue`，满足 `queue.size() <= C` | 队列项，包括已接纳异步续接；正在执行的帧不属于待处理队列项。 |
| 活跃异步调用 | `AsyncHandles` 记录的活跃句柄数至多为 `C` | 使用相同配置 `SessionOptions.queueCapacity` 的独立计数上限，不是队列与在途工作共享的预算。 |
| 显式并行分支 | `P` 个工作线程、`P` 槽位的执行器任务队列，每个分支最多缓冲 `B` 个输出帧引用 | 分支调度／等待使用共同截止时间。汇合后的交付可以持续更久；数量限制不约束载荷字节或总 RSS。 |
| 网络输出 | 待发送编码载荷字节最多为 `4 * maxFrameBytes`，另检查通道可写性 | 写 future 完成后释放预留。这不约束每个 Netty 任务或原生分配，写完成也不代表客户端已消费。 |
| 服务器接纳 | 配置的连接／会话容量 | TCP 名额在 channel 关闭时归还。WebSocket 会话名额还需等待工作线程清理完成，因此缓慢清理仍会占用会话容量。 |

这些限制对应不同的所有权边界。队列或句柄数量不能约束所有载荷字节、原生分配或第三方插件保留的内存。

源码：[会话入口、句柄与 generation 检查](../../ominicat-core/src/main/java/io/ominicat/core/PipelineSession.java)、[并行组合](../../ominicat-core/src/main/java/io/ominicat/core/ParallelProcessor.java)、[有界工作线程执行器](../../ominicat-core/src/main/java/io/ominicat/core/WorkerThreads.java)、[会话输出](../../ominicat-server/src/main/java/io/ominicat/server/WebSocketEndpoint.java)、[监听器准入](../../ominicat-server/src/main/java/io/ominicat/server/OminiCatServer.java)、[名额和待写字节](../../ominicat-server/src/main/java/io/ominicat/server/ServerCapacity.java)。

## 组合与失败

`ParallelProcessor` 拥有具名且彼此独立的分支实例，限制各分支缓冲帧数，应用一个截止时间，并仅在所有分支成功后按声明顺序输出汇合结果。失败、超时或父级中断会取消兄弟分支。它是显式 fork/join 节点，不是任意 YAML DAG 调度器。

每个并行任务只发出一次完成信号。取消会将尚未执行的任务从有界执行器队列中移除。关闭时会取消已丢弃任务，让等待相应信号的父调用及时退出。分支锁获取、调度和等待完成共用一份单调时钟预算。汇合成功后，使用长度与结果一致的私有数组按声明顺序交付。时限不包含下游交付。正在运行的处理器仍需配合中断。

汇合失败后，直接调用者或降级组合可能继续复用并行处理器。超过截止时间、分支异常（包括适配器超时）、中断或输出溢出都会留下待执行的重置。显式重置失败也需要恢复。读取下一帧前，所有分支都须在各自的锁内完成 `onInterrupt()`，包括已经成功返回的其他分支。恢复复用已有工作线程池，与处理过程共享下一次调用的截止时间。重置失败或超时会阻止替换帧进入处理器，并保留恢复请求。显式重置成功也能完成待处理的恢复。关闭时丢弃待处理工作。汇合成功之后的下游超时由相应的接收方处理。

`FallbackProcessor` 仅在主处理器尚未输出任何内容就失败时使用备用处理器。它不会重放已经部分交付的流，也不会在中断时降级。适配器截止时间仍需显式设置。`AsyncOutlet` 用有界队列把慢交付与会话工作线程分开；饱和、sink 失败和排空完成均可观察。它不提供持久化重试或恰好一次交付。

阻塞等待清除线程中断标记后，适配器仍可能包装 `InterruptedException`。故障切换检查当前标记，并沿直接原因链查找 `InterruptedException` 或 `ClosedByInterruptException`。遇到环就停止检查，清理时附加的受抑制异常不参与判断。单独发生 `SocketTimeoutException` 等超时，且尚未产生任何输出时，仍可切换到备用处理器。

服务器限制会话数、帧字节数、入口容量和待发送字节数。过载会显式暴露，不会静默丢失控制帧。客户端代码必须响应错误／关闭并停止发送。全局配额和多节点接纳控制属于边缘服务或应用插件的职责。

## 状态与接入边界

会话与步骤流程快照是经过校验的运行态状态。应用选择持久化存储、提交点、访问控制与重连身份。恢复不会重放已完成的外部作用。运行时不声称提供崩溃恢复、持久化消息交付、媒体回声消除器、WebRTC 传输、分布式编排或厂商专用实时 ASR 实现。

有状态插件可在进程内组合。外部模型服务、消息队列与存储可独立扩容。凭据应放在环境变量或部署密钥管理系统中；YAML 仅包含环境变量名。进程启动时从 classpath 加载插件，不提供运行时插件包热卸载。

## 性能证据与图表源码

[Linux 性能指南](performance.md)将这些实现机制与明确的负载、诊断范围对应起来。[Ubuntu 和 CentOS 框架比较](reports/comparison/README.md)测量各自声明的完整路径。独立的[直接状态配对实验](reports/performance-audit/direct-state-2026-11-02/README.md)在 OminiCat 内检验一项受控的表示变化，不将其解释为此前跨框架差距中的某个百分比。

六张架构与部署图都有可编辑的 SVG 原图，带可访问标题／描述，不依赖外部资源。文档嵌入预渲染 PNG，因此读者无需 Mermaid 或 SVG 支持；点击图表可打开矢量原图。使用 `python3 scripts/render_architecture.py` 重新生成这些 SVG；独立且绑定源码的直接状态图使用[该实验的渲染器](../../comparison/render_direct_state.py)。再用 `python3 scripts/localize_readme.py` 更新中文入口图，最后用 `python3 scripts/render_doc_previews.py` 刷新 2× PNG 预览（本地化预览需要 librsvg 和中文字体）。共享图在两份 README 与本指南间复用；中文版本沿用相同的源图几何和翻译目录。CI 校验翻译新鲜度、源图／预览哈希及图片链接。[图表源码](../../scripts/render_architecture.py) · [预览导出器](../../scripts/render_doc_previews.py) · [翻译维护](i18n/README.md)。
