<!-- ominicat-language-nav -->
**简体中文** · [English](../configuration.md) · [中文文档目录](index.md)
<!-- /ominicat-language-nav -->

# 配置

OminiCat 在启动时读取一次 YAML，配置变更后需重启运行时。未知的服务器属性会尽早报错；各插件负责校验自身以字符串表示的选项。在监听器绑定之前，启动预检会创建并关闭处理器，之后再为每个接纳的会话新建处理器。工厂构造不得发起外部请求或长时间运行的工作。

```sh
java -jar ominicat-server/target/ominicat-server.jar --config config/demo.yaml
```

不传 `--config` 时使用相同的本机回环回显默认配置。无效命令行参数以退出码 2 结束。

## 服务器设置

每个映射内的键必须唯一，阶段和选项也一样。服务端口、容量、字节上限和超时秒数均填写整数。省略字段可使用默认值。显式填写 `null`、空值、小数或浮点数会导致启动失败。例如 `resetTimeoutSeconds: 0.8` 过去会被截为 `0` 并关闭时限。一秒应写成 `resetTimeoutSeconds: 1`。仍支持带引号的整数，插件继续自行校验字符串选项。

```yaml
host: 127.0.0.1
port: 8080
queueCapacity: 256
maxSessions: 256
maxConnections: 512
maxFrameBytes: 1048576
idleTimeoutSeconds: 60
# tokenEnv: OMINICAT_TOKEN
stages:
  - type: echo
    options: {}
```

| 设置 | 默认值 | 含义／范围 |
| --- | --- | --- |
| `host` | `127.0.0.1` | 绑定地址；不能是空白 |
| `port` | `8080` | `0..65535`；零表示选择可用端口 |
| `queueCapacity` | `256` | 每个会话 `1..65536` 个待处理输入帧，另有正在执行的工作 |
| `maxSessions` | `256` | `1..100000` 个已接纳的 WebSocket 会话；直到连接关闭且工作线程清理完成，接纳名额才被释放 |
| `maxConnections` | `max(32, 2 * maxSessions)` | `1..1000000` 条已接纳 TCP 连接，包括未完成的 HTTP／WebSocket 握手 |
| `maxFrameBytes` | `1048576` | 每条完整 WebSocket JSON 消息 `1024..16777216` 字节 |
| `idleTimeoutSeconds` | `60` | 连续 `1..86400` 秒未收到入站活动 |
| `initializationTimeoutSeconds` | `0` | WebSocket 升级后完成会话构造的时限，取值 `0..86400` 秒。零表示关闭此时限。 |
| `resetTimeoutSeconds` | `0` | `0..86400` 秒内完成轮次重置。零值关闭该时限。 |
| `writeTimeoutSeconds` | `0` | 刷出后仍未完成的单次 WebSocket 写入时限，取值 `0..86400` 秒。零值关闭该时限。 |
| `drainTimeoutSeconds` | `0` | 接纳 `end` 后允许处理与清理的时长，为 `0..86400` 秒。零表示关闭此时限。 |
| `tokenEnv` | 未设置 | 必须提供的 bearer token 所在环境变量的名称 |
| `stages` | 一个 `echo` 阶段 | 按顺序排列的 `1..64` 个插件定义 |

通配监听地址（`0.0.0.0` 或 `::`）请求端口 `0` 时，启动阶段先用未连接的临时套接字向系统申请候选端口，再关闭地址复用，按通配地址显式绑定该端口。发生绑定冲突时总共最多尝试 32 次。固定端口或指定接口仍只绑定一次。这样可避开在 macOS 实测到的情况，即所选端口已有回环服务监听。参见[绑定验证](performance-audit.md#通配地址的临时端口)。

这些限制以会话为单位，不构成整机内存预算。媒体帧含有载荷字节，JSON／base64 还会增加开销。容纳 256 个大帧的队列比容纳 256 个小文本帧的队列消耗更多内存。应按负载共同调整大小限制、会话接纳量与队列容量。输出有独立且有限的待发送字节预算；连接不可写时会因压力而关闭。详见[协议](protocol.md)。

Pong 与数据输出共享该有限预算。输出压力会立即取消处理；若关闭帧无法刷出，连接会在两秒后被强制关闭。忽略中断的插件会一直占据接纳名额，直到清理完成，因此重复重连不能创建无限的孤立工作线程。传输关闭无法强杀任意 Java 代码；保留的工作线程／接纳名额度量仍然可见。

`idleTimeoutSeconds` 计量入站空闲时间。每个入站 ping 会重置时钟，单靠出站流量无法续期。长请求可通过定期发送 WebSocket ping 或调大超时值维持连接。升级前超时由监听器关闭 TCP。升级后服务器按顺序提交 `1009` 关闭帧，对停滞的对端保留两秒强制关闭上限。

设置 `initializationTimeoutSeconds` 可限制新 WebSocket 等待处理器构造的时间，包含旧工厂的排队时间。所有阶段共用一份时限，构造成功即停止计时。刷新连接活跃度或打断当前轮次均不会延期。若构造期间接纳 `end`，排空时限也可能到期。最先到期的时限会请求取消并以 `1011` 关闭。绑定端口前的预检独立执行。原有 Java 构造器仍默认关闭该功能。使用记录模式的代码需考虑新增的记录组件。

开放会话收到 `interrupt` 时启动 `resetTimeoutSeconds`。它覆盖等待旧工作返回、执行取消动作及处理器重置钩子的时间。在构造期间打断时也计入剩余构造时间。重置成功后先解除计时，再处理替换输入。重复打断共享当前计时。接纳 `end` 后保留已有计时，排空期间继续打断不会启动新计时器。超时请求以 `1011` 关闭，会话名额仍须等连接和工作线程均结束后才释放。需显式重连，输入不会自动重放。

`writeTimeoutSeconds` 限制通道事件循环刷出后每条 WebSocket 写入等待完成的时间。完成回调仅取消本次计时并核对是否已经到期。即便慢读端仍发心跳、待写字节低于上限，时限也不会延长。到期后请求取消并以 `1011` 关闭。通道阻塞时，连接可能在关闭帧送达前断开。该计时只反映本机传输进度，套接字接收的字节仍可能在网络中或对端排队。

可选的 `drainTimeoutSeconds` 时限从服务器接纳 `end` 时开始。被拒绝的结束请求不会启动计时器。心跳只刷新入站空闲超时。后续帧（包括排空期间的 `interrupt`）不会延长排空时限。超时后服务器取消管线并请求以 `1011` 关闭连接。缓慢或阻塞的处理器仍会占用接纳名额直至清理完成。此时限用于 WebSocket 会话，直接调用内核的应用仍自行控制取消。

排空时限覆盖处理与清理。到期前已提交的输出仍排在关闭帧之前，后续等待对端接收的时间不计入这项预算。

## 插件选项

```yaml
stages:
  - type: openai-chat
    options:
      model: "your-chat-model"
      apiKeyEnv: OPENAI_API_KEY
      baseUrl: https://api.openai.com/v1
      timeoutSeconds: "30"
      bodyIdleTimeoutMillis: "5000"
      maxOutputTokens: "1024"
      systemPrompt: "Respond concisely."
```

`type` 是已安装的 `ProcessorFactory.type()`。插件选项均使用字符串，包括数字和布尔设置。`apiKeyEnv` 是环境变量的**名称**，不是密钥值。模型名称由调用方选择；可用性和模态支持取决于所选提供方。兼容 HTTP 客户端要求 HTTPS，本地开发和测试使用的回环端点除外。不跟随 HTTP 重定向。

示例为聊天阶段启用了 5000 毫秒的响应体读取空闲限制。省略 `bodyIdleTimeoutMillis` 时，默认值为 `0`，关闭此限制。设置范围为 `0..300000`。每次读取到字节后，下次读取重新计时。`timeoutSeconds` 仍分别限制请求和响应体总时长。WebSocket ping 可以刷新连接的 `idleTimeoutSeconds`，不会刷新提供方时限。详见 [HTTP 设置](ominicat-providers/README.md#http-设置)。

如果聊天服务持续发送心跳却没有文本，可在 `openai-chat` 上设置 `contentIdleTimeoutMillis: "8000"`，从收到响应头起最多等待八秒，直至首段非空文本或 `[DONE]`。每次成功交付文本后重新计时。注释、空增量和零散字节能满足 `bodyIdleTimeoutMillis`，但不会延长正文等待。范围为 `0..300000` 毫秒，默认 `0` 关闭。选择时限时应考虑模型启动与长停顿。

分块的 `openai-speech` 可设置 `contentIdleTimeoutMillis: "12000"`，最多等待十二秒取得一个完整 PCM 包或流结束。此时 `pcmChunkMillis` 必须为正。范围同为 `0..300000` 毫秒，`0` 关闭该时钟。只有完整包成功交付下游才能续期。若 `bodyIdleTimeoutMillis` 更短，完全无字节时会先触发读取空闲超时。设定两项时应考虑合成启动时间和包大小。

从响应头到达时起按实际经过时间计算响应体总时限。读到字节只重置空闲时限。已输出部分文本的请求若失败，不会再发出表示成功的 `TURN_END`。后续请求独立计时。

内置工厂包括 `echo`、`rms-vad`、`audio-channel-split`、`transcript-gate`、`openai-transcribe`、`openai-chat`、`openai-speech`、`conversation-evaluator`、`prompt-template` 和 `step-flow`。各自的选项与帧行为见[插件文档](plugins.md)和[会话基础组件](ominicat-conversation/README.md)。不同提供方阶段可以使用不同端点、模型和凭据环境变量。

基于片段的语音路径应按转写 → 聊天 → 语音合成排列。发送 PCM 块后再发送 `turn_end`，以刷新缓冲的转写音轨。聊天在 SSE 响应结束时输出 `TURN_END`；语音合成将文本缓冲到该边界。这不会让 HTTP 转写适配器变成连续流式 ASR。RMS 阶段检测能量事件，但这些事件不会自动中断播放。

普通配置错误会指出阶段与选项键，同时隐藏可能包含敏感值的原始工厂异常。致命错误会在先前已拥有的资源均获得清理机会后继续传播。请检查所指阶段的文档要求、数值范围及引用的环境变量。通过校验的工厂仍可能在实际提供方 I/O 中失败；此类失败会关闭会话，不向客户端发送提供方细节。

## 语音示例的超时与重置

[语音示例](../../config/voice.yaml)分别启用 10 秒会话构造、轮次重置和待写时限，在三个 HTTP 阶段均启用 10 秒读取空闲限制，并启用 90 秒排空时限。这些值用于示例，部署前请按各服务正常响应的最长停顿调整。各可选设置省略时均保持关闭。

| 示例中的计时器 | 启动或重置时机 | 无法延长时限的事件 |
| --- | --- | --- |
| `idleTimeoutSeconds: 120` | 收到连接入站活动，包括 ping | 本地计算、向外发送消息 |
| `initializationTimeoutSeconds: 10` | 升级后、构造会话前启动一次 | 心跳、输入或轮次重置 |
| `resetTimeoutSeconds: 10` | 上次重置完成后，开放会话收到首个 `interrupt` | 重复打断、心跳和排队输入 |
| `writeTimeoutSeconds: 10` | 刷出后仍未完成的单帧写入 | 对端心跳与其他写入 |
| `timeoutSeconds: "30"` | 新 HTTP 请求开始，收到响应头后另起 30 秒响应体预算 | 收到字节、注释、WebSocket 流量 |
| `bodyIdleTimeoutMillis: "10000"` | 成功读取字节后，下一次等待数据的读取获得新预算 | 空批次、线程唤醒、WebSocket 心跳 |
| `drainTimeoutSeconds: 90` | 接纳 `end` 时启动一次 | 心跳、后续输入、排空期间的打断 |

示例中还关闭了两项[提供方选项](ominicat-providers/README.md#有序的提供方队列)。两者均可设为 `0`（关闭）或 `1`–`300000` 毫秒。

| 可选时限 | 启动或重置时机 | 无法延长时限的事件 |
| --- | --- | --- |
| `providerQueueTimeoutMillis` | 每帧派发到已启用的提供方队列时开始，工作线程接手该帧时结束 | 后续帧、心跳、之前响应取得进展 |
| `openai-chat` 的 `contentIdleTimeoutMillis` | 收到响应头及每次非空文本增量交付返回后，等到下个增量或 `[DONE]` | SSE 注释、未完成的行、角色变化、空增量 |
| 分块 `openai-speech` 的 `contentIdleTimeoutMillis` | 收到响应头及每次完整 PCM 包交付后，等到下一包或流结束 | 未凑齐完整包的字节及其他阶段的进展 |

在这条链路中，用户发送 `interrupt` 会清空待处理音频、提示历史和待合成的文本，随后可在同一连接提交替换轮次。未被处理的提供方超时会使会话失败并请求以 `1011` 关闭，下一轮需要重新连接。系统不会自动重放请求或已部分交付的输出。

### 交互语音

Studio 等可按采样位置调度多段 PCM 的客户端可以使用[交互示例](../../config/voice-streaming.yaml)。构建服务端后，在环境变量 `OPENAI_API_KEY` 中配置有权访问所选模型的账号密钥，再用以下命令启动。真实对话可能产生服务费用。

```sh
java -jar ominicat-server/target/ominicat-server.jar --config config/voice-streaming.yaml
```

每句发送麦克风 PCM，结束时发送 `turn_end`。识别仍按完整话语上传。合成上一句时，下一句可继续上传和生成文字。合成保持顺序，每个非空回复请求一次。24 kHz 单声道音频每个完整帧有 480 个采样，尾帧可以更短。首包能否提前到达取决于服务是否在 EOF 前发送字节。需要在一条消息中获得整段回复的客户端可保留 `config/voice.yaml`。

上面的会话、写入和 HTTP 时限继续生效。每个活跃会话的三个提供方各自使用一个有序工作线程。识别和聊天各允许 64 个等待帧。合成允许 320 个等待帧，容纳上一句尚未完成时突发的下一轮文字和边界帧。会话还对待处理工作项和活跃异步操作分别设置 512 的上限。每帧最多排队 30000 毫秒，聊天还要求在 10000 毫秒内取得文本进展。合成等待下一个完整音频包或流结束的时限为 12000 毫秒。这会增加峰值线程数和队列用量。按采集节奏发送麦克风帧，配置容量时为边界及透传帧留出余量。如果队列已满或超时导致管线失败，请重新连接，避免重放已部分交付的轮次。会话仍在运行时可用 `interrupt` 立即废弃待处理的工作。当前重置完成后，下一次重置才能启动新的计时器。

可参考[PCM 计时](performance-audit.md#http-发包周期与语音分块时长)选择 `pcmChunkMillis`。24 kHz 单声道的 10 毫秒包需要 480 字节，20 毫秒包需要 960 字节。若 HTTP 对端在 40 毫秒后才首次发出这些字节，两种设置都要等到这次写入。减小分块会增加 WebSocket 消息数量。

## 鉴权与浏览器来源

```yaml
tokenEnv: OMINICAT_TOKEN
```

在运行时环境中设置 `OMINICAT_TOKEN`。若已配置的变量缺失或为空白，启动失败。此后 `/ws`、`/metrics`、`/api/runtime` 和 `/api/activity` 需要 `Authorization: Bearer <token>`。`/`、`/console.css`、`/console.js` 和 `/health` 仍公开可访问。[Studio 指南](studio.md)介绍独立大盘／调试视图和元数据白名单。

绑定回环地址且未配置鉴权的监听器，还会在路由前校验 `Host`：允许 `localhost`、规范的 `127/8` IPv4 字面量以及带方括号的 `::1`。`Host` 不在上述允许列表中时，即使 `Origin` 与其匹配也会被拒绝；此检查不执行 DNS 查询。这项服务端检查补充了浏览器的本地网络访问限制。通过反向代理或外部主机名访问时应配置 `tokenEnv`；通配地址／公网监听仍需显式部署鉴权和配额。

原生浏览器 WebSocket 无法设置任意授权头。随附调试页提供 `ominicat` 和 `bearer.<base64url-encoded UTF-8 token>` 子协议。服务器选择 `ominicat` 并校验 bearer 值。调试页不存储 token，也不会将它放进 URL。反向代理必须保留子协议头，并避免记录含凭据的头部。

浏览器 `Origin` 必须与请求 `Host` 匹配；无关的浏览器站点无法连接未鉴权的回环运行时。非浏览器客户端可以省略 `Origin` 并使用 bearer 头。不提供跨域例外列表。请将调试页与 WebSocket 端点部署在同一来源，或提供应用专用的已鉴权传输。

## 部署与嵌入

独立传输使用 HTTP／WebSocket。向 localhost 之外暴露服务时，应置于 HTTPS／WSS 反向代理之后，保留 WebSocket 升级头和外部 `Host`，并按预期会话时长配置代理超时。运行时不提供 TLS 终止、用户账户、租户路由、持久化或集群协调。

```java
import io.ominicat.core.spi.PluginRegistry;
import io.ominicat.server.OminiCatServer;
import io.ominicat.server.RuntimeConfig;
import java.nio.file.Path;

var config = RuntimeConfig.load(Path.of("config/demo.yaml"));
var plugins = new PluginRegistry();
try (var server = new OminiCatServer(config, plugins).start()) {
    server.awaitTermination();
}
```

启动前注册进程内工厂，或将含 `ServiceLoader` 描述文件的插件 JAR 放到应用 classpath。打包服务会合并随附的服务描述文件。外部插件可通过 classpath 启动，例如类 Unix 系统上的 `java -cp 'ominicat-server.jar:plugins/*' io.ominicat.server.OminiCat --config runtime.yaml`。Windows 请使用平台对应的 classpath 分隔符。

服务器实例只能使用一次。`close()` 停止接纳、关闭连接、取消管线工作线程并释放 Netty 事件循环。处理器取消是合作式的；自定义实现必须响应中断并释放资源。需要等待所有阶段清理的调用方，可以使用内核会话的 `completion()`。
