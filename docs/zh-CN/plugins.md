<!-- ominicat-language-nav -->
**简体中文** · [English](../plugins.md) · [中文文档目录](index.md)
<!-- /ominicat-language-nav -->

# 添加插件

插件依赖 `io.ominicat:ominicat-core:0.1.0-SNAPSHOT`。请先运行 `./mvnw install` 构建并安装本仓库；产物尚未发布至 Maven Central。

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

在插件 JAR 的 `META-INF/services/io.ominicat.core.spi.ProcessorFactory` 中加入以下一行：

```text
example.PrefixFactory
```

将插件及其依赖放到应用 classpath。扩展独立 shaded 发行物时可使用：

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

注册前可用 `ProcessorFactory.isValidType(name)` 检查类型名。名称由 1 至 64 个 ASCII 字符组成，以小写字母开头，后续允许小写字母、数字、`.`、`_` 和 `-`。阶段配置和能力描述使用同一检查。名称合法的插件仍可能尚未注册。

注册表拒绝重复插件名。工厂必须为每个会话创建新的处理器状态，拒绝未知／无效选项，并在 `close()` 中释放资源。服务器在绑定前执行创建／关闭预检。避免在构造时发起网络请求；应在处理或启动回调中执行由插件管理的 I/O。

每次调用 `ProcessorFactory.create` 都应返回独立的处理器，即使一个会话中的两个阶段配置完全相同。没有捕获变量的 lambda 可能每次返回同一个对象。无状态阶段可以参考 `EchoFactory`，用 `new` 创建有名称的实现类。服务端在单次预检以及每个会话内分别检查包装前的对象身份。出现重复会终止构造，并按逆序将此前取得的每个实例关闭一次。预检报错会指出重复的两个阶段编号，隐藏选项值。工厂仍需负责跨会话及跨预检的隔离。

绑定前同步执行预检。升级后由新会话的工作线程调用各工厂。请为每项阻塞操作设置独立时限。轮次 `interrupt` 会丢弃已排队的输入并安排重置，允许会话工厂完成构造，重置后才处理替换输入。会话取消会中断构造，并在阶段间检查关闭状态。抛错的工厂须自行释放已获取的资源，服务器按逆序关闭之前已返回的处理器。忽略取消的工厂会一直占用会话名额，直至清理完成。

## 工厂并发

同一个注册表内，旧工厂之间的 `type()` 与 `create(options)` 调用保持串行。工厂可在同一线程内再次调用注册表。持有串行执行权时，应避免等待另一个线程执行旧工厂回调。注册表查询、列出类型以及可选的 `describe(options)` 回调可在创建期间继续进行。

只有在同一实例上的多个调用也能安全并发时才实现 [`ConcurrentProcessorFactory`](../../ominicat-core/src/main/java/io/ominicat/core/spi/ConcurrentProcessorFactory.java)。每个新处理器都要独立拥有可变状态。并发声明只针对工厂回调，不会扩大处理器或输出接收器允许访问的线程范围。沿用原有的 `ProcessorFactory` 服务注册方式。元数据描述与此声明相互独立。

WebSocket 服务端在构造会话时调用 `PluginRegistry.createInterruptibly`。关闭会话可以终止对旧工厂的排队等待，持锁的回调继续执行。已开始运行的回调需要配合中断。直接调用 `create` 仍采用原有的不可中断等待。预检仍同步执行。

服务端可通过 [`initializationTimeoutSeconds`](configuration.md) 限制升级后的整个构造过程。工厂被中断时仍须释放自身未完成分配的资源。服务端关闭已返回的处理器。

可选的 `resetTimeoutSeconds` 限制等待上次调用、取消动作以及 `onInterrupt()` 钩子结束的时间。终止关闭可能中断其中任何一步。插件仍需尽快停止并释放资源。计时器无法强迫阻塞的插件返回。

## 可选能力声明

I1a 新增可选接口 `DescribedProcessorFactory`；现有 `ProcessorFactory` 实现和 ServiceLoader 注册保持有效。实现 `describe(options)`，为所给配置返回不可变的 `ProcessorDescription`。`PluginRegistry.describe(type, options)` 不调用 `create`；`requireDeclaredCapabilities(type, options, required)` 会拒绝已知不支持及未知的要求。这些是显式的绑定期操作，不是逐帧检查。

描述不得创建处理器、发起网络请求、解析凭据或披露选项值。注册表不按类型缓存描述。第三方代码仍是受信任的 Java 代码，不受沙箱隔离。能力声明不是已验证的行为结果，不是完整选项校验，也不证明远端模型可用。

[能力指南](plugin-capabilities.md)包含可运行检查，以及整段终稿与边界前部分转写的精确定义。普通创建与服务端预检不变；不会新增 YAML、WebSocket 或 Studio 字段来自动启用这项检查。

## 流式回调

当提供方在自己的线程上返回结果时，实现 `AsyncProcessor`。`processAsync` 启动或输入操作后应及时返回。请保留它的 `AsyncEmitter`，不要保留同步 `FrameSink`：

```java
if (!emitter.tryEmit(transcript)) {
    // Explicit backpressure: pause the source or terminate this operation.
}
// When no further callbacks can arrive for this invocation:
emitter.complete();
```

在初始调用期间用 `emitter.onCancel(...)` 注册提供方取消句柄，通过 `fail(...)` 传播提供方错误，并设置提供方截止时间。结束 emitter 是幂等操作。中断／完成后的迟到输出会被拒绝。内核将已接纳输出安排到会话工作线程上的下一阶段。

取消动作执行期间若再次打断，仍会丢弃排队输入，同时允许这个只执行一次的动作完成。即使新一轮已到达，取消动作失败也会停止会话。终止会话的 `close()` 可以中断该动作，并保留清理错误。请为每个动作设置独立的有限时限。

适配器能力并不相同。应在插件文档声明输入／输出格式、流式方向、声道映射、时间戳原点、中间／最终结果语义、限制、截止时间与取消行为。不能把文件转写 HTTP 端点宣传为流式 ASR 连接。

## 组合

独立分支的有界顺序汇合使用 `ParallelProcessor`，输出前故障切换使用 `FallbackProcessor`，独立有界目的端使用 `AsyncOutlet`。资源清理由组合节点负责。持久化确认、去重与重试策略属于目的端插件，它应使用信封 ID 和外部存储。

适配器捕获中断后应重新抛出、在包装异常时保留原始原因，或恢复线程中断标记。标记和原因都丢失时，组合节点无法区分中断与普通故障。参见[故障切换行为](architecture.md#组合与失败)。

参见[架构](architecture.md)、[配置](configuration.md)、[线协议](protocol.md)与[提供方参考](ominicat-providers/README.md)。

[跨项目接入提案](integration-contracts.md)区分已实现的 I1a 声明，以及计划中的丰富描述、兼容性测试、版本化结果编解码器和运行／检查点清单。其余契约不是配置字段或运行时保证；I1a 不改变现有工厂 SPI 方法。

[时间／注释提案](temporal-annotations.md)为绑定来源的区间、片段变更和独立注释定义分别的未来语义。若没有可执行的一致性证据，能力描述或注册线协议类型不得宣称这些操作已实现。
