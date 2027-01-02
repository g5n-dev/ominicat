<!-- ominicat-language-nav -->
**简体中文** · [English](../protocol.md) · [中文文档目录](index.md)
<!-- /ominicat-language-nav -->

# 帧协议

独立传输服务在 `GET /ws` 上接收 JSON **文本**消息，每个 JSON 对象表示一帧。在配置的完整消息大小上限内支持 WebSocket 分片；拒绝二进制 WebSocket 消息。不使用多态 Java 类反序列化。

默认管线原样回显帧。其他阶段可以消费、转换或扩展帧。除非配置的组合节点显式改变行为，否则每个会话按顺序处理。客户端提供的标识和时间戳是数据，不是授权边界或服务端签发的凭据。

## 内容帧

### 文本

```json
{"type":"text","text":"Hello, OminiCat."}
```

每个文本帧是一段内容，允许空文本。流式聊天会输出多个文本帧，最后输出 `turn_end`。

### 音频

```json
{"type":"audio","data":"AAA=","sampleRate":16000,"channels":1,"streamId":"microphone-1","startSample":0}
```

`data` 是交错排列的**有符号 PCM16 小端音频**的 base64 编码，不含 WAV 文件头。载荷必须非空且包含完整采样帧：字节长度必须能被 `2 * channels` 整除。`sampleRate` 范围为 `1..384000` Hz，`channels` 范围为 `1..32`。插件可以要求更窄的格式范围。

`streamId` 是非空白的逻辑音轨标识，默认值为 `default`。`startSample` 是该音轨内按通道计的采样偏移；`-1` 表示未知，也是默认值。它不是字节偏移。内核不会自动对音轨重新排序、重采样、混音或同步。

浏览器调试页发送独立的单声道 16 kHz 语音片段，不是持续传输的麦克风音轨。内置语音输出为单声道 24 kHz PCM。

### 图像

```json
{"type":"image","data":"iVBORw0KGgo=","mimeType":"image/png"}
```

请对真实的编码图像做 base64 编码；上面的缩略示例仅演示封装形式。载荷必须非空，`mimeType` 必须是 `image/*` 媒体类型。帧构造函数不校验文件签名，也不解码像素。图像校验及支持的格式由提供方和应用适配器负责。

### 转写

```json
{"type":"transcript","text":"Hello there","speaker":"speaker-1","startMillis":0,"endMillis":700,"finalResult":true,"confidence":0.98,"segmentId":"segment-7","revision":2,"role":"user"}
```

说话人身份与应用角色相互独立。`speaker` 和 `role` 均不能是空白。时间戳满足 `0 <= startMillis <= endMillis`。`confidence` 为 `0..1`，不可用时为 `-1`。`finalResult` 区分中间文本和最终文本。`segmentId` 在修订间保持稳定，`revision` 为非负数。

为兼容旧客户端，`segmentId` 默认是 `speaker:startMillis-endMillis`，`revision` 默认为零，`role` 默认为 `speaker`。处理可修订 ASR 片段的适配器应显式提供 ID。内核承载修订信息；提交、去重与冲突行为由会话插件定义。内核不执行声学说话人分离。

## 关联信封

任何受支持的帧都可以封装一层信封：

```json
{"type":"envelope","id":"event-1","sessionId":"session-1","turnId":"turn-1","correlationId":"trace-1","causationId":"","originTimeNanos":100,"ingestTimeNanos":110,"emitTimeNanos":120,"frame":{"type":"text","text":"Hello"}}
```

标识长度为 `1..256` 个字符；`causationId` 可以为空，默认也为空。`emitTimeNanos` 默认等于 `ingestTimeNanos`。时间顺序必须满足 `originTimeNanos <= ingestTimeNanos <= emitTimeNanos`。拒绝嵌套信封。JSON 解析会拒绝重复属性名、超过 16 层的嵌套以及过长的数字字面量。

服务器为配置中的处理器添加包装以保留信封元数据。每个输出帧获得新的事件 ID，将其 `causationId` 指向该阶段输入的 ID，并保留会话、轮次、关联和原始时间值。裸帧输入仍输出裸帧。中断确认不经过处理阶段，因此直接保留提交的信封。

纳秒值描述单调时钟域，不是 Unix 时间戳。本协议不负责同步客户端与服务器时钟。不要用独立时钟的时间戳相减来声称端到端延迟。跨系统追踪应使用调用方管理的关联标识，以及显式处理时钟域的追踪系统。

## 控制、取消与失败事件

```json
{"type":"turn_end"}
{"type":"start"}
{"type":"interrupt"}
{"type":"end"}
{"type":"cancel","reason":"user_requested","scope":"turn","targetId":"turn-1"}
{"type":"failure","code":"provider_timeout","retryable":true,"scope":"request","nodeId":"speech-1","message":"Provider timed out"}
```

| 输入 | 传输行为 |
| --- | --- |
| `turn_end` | 作为普通 `Control(TURN_END)` 入队；浏览器在表单提交或录音之后发送 |
| `start` | 作为显式 `Control(START)` 入队；浏览器在建立连接时发送一次 |
| `interrupt` | 会话开放时，丢弃排队工作，在输出提交边界隔离旧代际，中断阶段中的阻塞 I/O，并回送 `interrupt`。接纳 `end` 后，同样的确认表示收到命令，会话继续排空。 |
| `end` | 将 `Control(END)` 入队，停止接收输入，排空已接纳工作，清理处理器，再正常关闭 |
| `cancel` | 转发应用取消事件；作用域和目标匹配由应用／驱动负责 |
| `failure` | 转发分类后的应用事件；不会自动重试或终止会话 |

传输层不自动生成 `turn_end`。请显式发送应用需要的边界。已接纳的 `end` 会经过各阶段，让阶段在清理前输出报告或刷新缓冲内容。若输入队列已满，服务器返回 `overloaded` 并保持入口开放；读取待输出内容后重试 `end`。不会为了给它腾空间而替换已接纳帧。

Studio 按完整轮次核对 2 MiB 的本地发送预算。两次套接字写入仍不具备原子性，服务端逐帧接纳。收到 `overloaded` 错误后，请先核对是否需要打断当前轮次或建立新会话，再继续发送待缓冲的媒体。

`end` 信号不是独立异步提供方回调的屏障：它可能先于延迟的回调结果到达下游阶段。会话的优雅结束会等待已接纳异步操作及其排队的续接。需要完整轮次聚合的阶段，必须先协调自身操作完成，再输出边界；传输层无法推断这种关系。

升级后可用 `initializationTimeoutSeconds` 限制处理器构造时间。默认值 `0` 表示关闭。心跳、排队帧和 `interrupt` 均不重新计时。到期后请求以 `1011` 关闭，客户端需重连并显式决定是否发送新工作。

操作抛出异常时可能跳过成功回调。工作线程失败时，服务端会复查仍在计时的初始化、重置和排空时限。若有多项超时，最早到期且尚未完成的操作决定关闭原因与超时计数。到期前发生的失败仍保留原失败原因。空闲和写入仍独立计时。

工作线程在工厂之间以及启动已装配的流水线前复查仍然有效的操作时限。轮次重置返回后，在恢复输入前还会复查已接受的排空请求，包括禁用 `resetTimeoutSeconds` 时。即使事件循环延迟，超时后的排队工作也不能越过上述边界。已在运行的工厂与钩子仍须配合取消。

工作线程在调用下一个处理阶段前检查排空时限，覆盖普通输入、`end`、同步发射和异步回调的后续分发。每个重置钩子开始前同时检查重置时限和已接受的排空时限。发现过期后，不再从这些边界启动后续处理器或重置钩子，仍执行逆序清理。这些检查无法终止已经开始的调用、撤销已接受的外部工作或直接中断插件私有队列。

启用 `resetTimeoutSeconds` 后，开放状态下首次收到 `interrupt` 即开始计时，直到工作线程重置成功。确认仍只表示旧轮次已失效。重复打断会替换待处理轮次，不延长时限。超时以 `1011` 关闭，原因为 `Pipeline reset timed out`。排在过期重置之后的替换输入不能开始处理。继续使用需重连。

每条流水线回复保留各自的 WebSocket 消息边界。通道事件循环[一次](performance-audit.md#websocket-有序分组写入)最多接收已预留额度的 32 帧、合计最多 16 KiB。一次交接最多排入八个此类任务（合计上限为 256 帧和 16 KiB），超出后走常规 Netty 队列。每个任务立即刷出首帧，此后每八帧和任务结束时刷出，无需等待凑齐。打断确认排在此前已提交的流水线输出之后，新一轮输出之前。

`writeTimeoutSeconds` 默认值为 `0`，表示关闭。升级后事件循环分别监控未完成写入，含心跳响应和打断确认。同一次刷出中尚未完成的写入共用一个定时器。每次完成只移除对应写入，后续刷出不能刷新先前的时限。计时器执行时仍未写完，或计时器尚未执行但事件循环观察到写入完成时已到期，服务器会请求以 `1011` 关闭，原因为 `WebSocket write timed out`。关闭帧排在此前的写入之后。即使客户端读不到关闭原因，两秒后服务器也会强制断开。事件循环繁忙时计时器执行可能延后。本地写入完成不能证明客户端已经收取。

可选的 `drainTimeoutSeconds` 只适用于已接纳的 `end`。即使心跳保持连接活跃，排空超时后也会请求取消并以 WebSocket `1011` 关闭。默认值 `0` 不启动排空计时器。空闲与输出限制独立生效。

排空时限到期后，服务端拒绝新流水线输出。到期前已提交的写操作保持顺序。仅传输延迟不会将按时完成的排空判为失败。

WebSocket 升级后，创建处理器期间仍响应心跳并执行传输超时。提前发送的输入共用原有的有界 FIFO。队列满时 `end` 可能被拒，腾出空间后可重试。若已配置排空时限，接纳 `end` 后立即计时，包含剩余构造时间。轮次 `interrupt` 使旧输入失效，同时构造继续。关闭会话还会中断工厂。

取消作用域包括 `request`、`turn` 和 `session`。线性 WebSocket 驱动不维护由它管理的请求／轮次索引，也不会把带作用域的 `cancel` 扩大为无条件中断整个会话。要使用传输层已实现的中断行为，请发送 `interrupt`。身份字段不允许取消另一条连接的工作。

会话开放时，已提交给 Netty 的输出排在中断确认之前。正在编码的旧代际输出会在预留字节和提交写入前丢弃，包括超过配置限制的输出。确认帧表示逻辑失效已经生效。服务端提交的关闭帧排在已入队的确认之后。工作线程重置和提供方清理仍需各阶段配合，已提交输出和外部操作仍可能生效。客户端自行管理播放缓冲。Studio 在手动或采集能量触发中断时停止播放，直到最后一次有序确认都忽略在途音频。客户端等待 15 秒的期限与服务端重置时限相互独立。见 [Studio 操作](studio.md)。

控制输出使用小写名称 `start`、`end`、`interrupt`、`turn_end`、`speech_started` 和 `speech_stopped`。独立服务的解码器仅接收列出的客户端控制项；语音活动信号可以由插件产生，或通过 Java 提交。

`Failure` 字段是应用提供的分类。`code` 与 `scope` 长度为 `1..128` 个字符，`nodeId` 为 `1..256`，`message` 为 `1..2048`。`Cancel.reason` 与 `targetId` 长度为 `1..256`。输出适配器必须自行清理失败消息中的敏感信息。收到的失败帧不能视为可信的服务端事故报告。

## 插件输出

自定义 Java `Frame` 实现使用仅用于输出的封装：

```json
{"type":"EvaluationFrame","data":{"policyVersion":"v1","score":0.8}}
```

该示例展示结构，实际字段由插件决定。类型名是实现类的简单类名，不是稳定的全局 schema 命名空间。需要版本化外部契约的应用应提供专用传输编解码器。不接受自定义入站帧类名。

服务端在 `data` 内直接写出内置的 `EvaluationFrame` 和 `StepFlowProcessor.StepEvent`。这条路径按类身份选择。其他插件包括简单类名相同的类型，均保留默认 `FrameCodec` 的 JSON 树转换。输出结构与字节限制保持不变。

服务端可直接读写严格符合 `{"type":"text","text":"hello"}` 形式的纯文本帧。先核对完整前缀、正文和后缀。正文含原始控制字符、反斜线或引号，或对象包含多余字段或尾随数据时，仍由 JSON 编解码器处理。通用解析路径从 WebSocket 缓冲区读取至少 512 字节且全为 ASCII 的消息，其余内容经 Netty 转换为文本。传输限额和 JSON 规则不变。网络缓冲区释放后，媒体帧仍独立拥有自己的数据。

服务端可将标准无转义音频和图像消息的 base64 值与 JSON 元数据分开读取。拆分前必须核对类型和字段布局。严格的 base64 解码器检查全部数据值，JSON 解析器仍会检查对象、字段类型、嵌套、重复键与尾随内容。内置编码器与 Studio 图像的字段顺序均支持这条路径。客户端仍可使用其他字段顺序或转义值。

## 限制与错误处理

音频与图像输出在仅 base64 负载已超出消息上限时就会被拒绝。文本与转写使用正文长度作为字节数下界。通过初步检查后仍要计入全部 JSON 元数据与转义字符。[出站测量](performance-audit.md#出站媒体编码)包含恰好达到上限和超出一个字节的检查。

`maxFrameBytes` 限制完整 UTF-8 JSON 消息，包括 base64。会话输入队列已满时返回错误，不会静默丢弃已接纳帧：

```json
{"type":"error","code":"overloaded","message":"Session input queue is full or closed"}
```

无效 JSON、未知类型和无效模态字段会返回 `invalid_frame`，并附带已清理敏感信息的消息。每个成功解码的合法入站消息都会增加输入帧计数，包括控制帧以及因队列压力被拒绝的消息。拒绝另有独立计数器。

每条输出 JSON 消息也受 `maxFrameBytes` 限制。服务端将 JSON 字符串转为 WebSocket 输出的 UTF-8 字节时，会把每个未配对的 UTF-16 代理项替换为 `?`。紧随其后的字符（包括合法代理项对）单独编码。除 Netty 可写性检查外，待发送数据与 Pong 载荷共享最多为配置大小四倍的预算。出现压力时立即取消处理，并在两秒截止时间后强制关闭停滞连接。该载荷预算不包含帧头，也不是 JVM 总分配上限。慢消费者必须及时读取帧。

| 结果 | 代码／状态 |
| --- | --- |
| 管线完成或客户端关闭 | WebSocket `1000` |
| 不支持的二进制输入 | WebSocket `1003` |
| 超大／无效 WebSocket 输入或空闲超时 | WebSocket `1009` |
| 处理器初始化／执行失败、输出失败、待写超时、重置超时或排空超时 | WebSocket `1011` |
| 输出超过消息／待发送字节预算，或通道不可写 | WebSocket `1013` |
| 达到活跃会话上限 | HTTP `503`，发生在升级前 |
| 已配置的 bearer token 缺失／无效 | HTTP `401` |
| 不匹配的浏览器来源 | HTTP `403` |

收到入站 ping 会重置空闲时钟。仅有出站流量无法维持会话。升级前超时由监听器关闭 TCP。升级后服务器按顺序提交 `1009` 关闭帧，对停滞的对端保留两秒强制关闭上限。

鉴权见[配置](configuration.md)。`/health` 返回 `{"status":"up"}`。`/metrics` 输出原始连接数、活跃连接、保留的接纳名额、活跃管线工作线程和待发送输出载荷字节的聚合计数器与度量，不含会话内容或逐会话标签。只读 [`/api/runtime`](studio.md) 为 Studio 大盘／调试器提供白名单配置蓝图与 JVM／聚合度量，不引入新帧类型。可选的 `/ws?observe=1` 连接通过 `/api/activity` 暴露有界阶段事件，普通连接不受观测。这是操作日志，不是任务提交或持久化交付协议。只有连接关闭且工作线程完成清理后，才释放接纳名额。本传输不保证持久化交付、重传、会话恢复或恰好一次语义。

`ominicat_websocket_timeouts_total` 计数器的 `phase` 标签有五个固定值。`initialization` 表示处理器创建超时，`idle` 表示 WebSocket 读取空闲超时，`reset` 表示重置超时，`write` 表示待写超时，`drain` 表示接纳 `end` 后排空超时。最终导致关闭的超时还会使 `ominicat_session_failures_total` 增加一次。调整预算前先检查超时阶段，心跳只重置连接空闲计时器。未赢得关闭竞争的计时器、升级前的 HTTP 超时、提供方失败以及 `interrupt` 确认均不会增加这五个序列。

独立的 `ominicat_provider_timeouts_total` 计数器只在内置 HTTP 提供方的超时导致会话关闭时增加。五个 `phase` 值分别为等待响应头（含建立连接）的 `request`、响应体固定时限的 `body`、等待读取的 `body_idle`、等待聊天内容的 `content_idle` 以及等待队列工作线程的 `queue`。每次此类关闭仍只向 `ominicat_session_failures_total` 计入一次。HTTP 状态码（如 `504`）、手动中断、已恢复的故障及传输层超时均不计入本组。指标标签不含消息、端点或会话标识。详见[超时校验](performance-audit.md#区分提供方超时)。
