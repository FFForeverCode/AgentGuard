# 基础 Runtime 使用与验证

## 范围与选型

按《论文选题》第三、六节和《申报申明》第四、七节，先为预先拆好的单任务提供顺序执行入口。《验证指标》第十节把普通执行放在可靠性设施之前。这里仅覆盖其中的工具执行部分。

选题建议使用 Java 21。直接用 JDK 编译便于离线复测，不需要服务容器、数据库或依赖下载。Spring Boot 适合后续服务接入，本轮没有需要验证的 HTTP 接口。用固定步骤表可以直接核对失败位置与执行顺序，代价是工具只能传递文本，不能动态改写计划。

## 调用约定

在 `src/main/java/agentguard/runtime` 中，`Task` 保存任务定义，`TaskExecution` 表示一次执行。以下代码可放在 Java 方法中，需导入 `agentguard.runtime.Task`、`agentguard.runtime.TaskExecution` 和 `java.util.List`。

```java
var task = new Task("count", " Java ", List.of(
        new Task.Step("trim", String::strip),
        new Task.Step("length", text -> Integer.toString(text.length()))));
var execution = new TaskExecution(task);
var result = execution.run();
```

- 任务和步骤 ID 必须非空白，步骤 ID 在任务内按字符串精确匹配且唯一。步骤表非空，构造时复制。工具对象自身的可变状态仍由调用方管理。
- `run()` 在调用线程执行。首步接收初始输入，之后每步接收上一结果。空字符串有效，`null` 输出会使当前步骤失败。上例最后一步的 `output()` 为 `"4"`。
- `snapshot()` 返回查询时的只读视图。任务起初为 `PENDING`，启动后为 `RUNNING`。成功步骤形成连续的 `COMPLETED` 前缀，下一步标为 `RUNNING`，尾部保持 `PENDING`。最后一个结果和任务的 `COMPLETED` 状态在同一锁内更新。
- 工具抛出 `Exception` 后，当前步骤和任务标为 `FAILED`，其余未执行步骤保留 `PENDING`。`failureType()` 只保存异常类名。收到 `InterruptedException` 会恢复线程中断标志。工具抛出 `Error` 时记录失败并重新抛出。失败无法说明外部操作是否已生效。
- 同一实例并发或重复启动会抛出 `IllegalStateException`。锁只保护实例的状态，工具执行期间可查询进度。重新构造实例即从头开始，即使任务 ID 相同。没有跨实例互斥、超时或取消机制。

内存保留每个成功步骤的输出，查询时遍历整个步骤表。大文本和高频查询的成本尚未测量。调用方应避免记录含敏感输入或输出的任务及视图。

## 显式保存和只读加载

在前例后接上以下代码，另导入 `agentguard.runtime.SnapshotStore`、`java.nio.file.Files`，由调用方处理 `IOException`。写入前请确认输出可在本机明文保存，使用受控的私有父目录。

```java
var root = Files.createTempDirectory("agentguard-example-");
var path = root.resolve("attempt-1");
SnapshotStore.save(path, result);
var saved = SnapshotStore.load(path);
if (!saved.equals(result)) {
    throw new IllegalStateException("snapshot mismatch");
}
```

其他 JVM 拿到同一路径后也可调用 `load`。需要观察执行中状态时，在另一个线程将 `execution.snapshot()` 传给 `save`。读到的 `RUNNING` 仅表示取样时该步骤处在运行阶段，无法据此判断工具是否已生效或当前进程是否存活。`load` 不会创建 `TaskExecution`，没有重试或跳步行为。

| 约定 | 实现与边界 |
| --- | --- |
| 路径 | 父目录须已存在。每份快照使用新目录，路径由调用方分配，任务 ID 不参与路径拼接。相同目录通过 `createDirectory` 竞争，已有目录或文件会导致保存失败。不同路径可保存同一任务的多个视图，没有跨路径互斥或最新版本选择。 |
| 写入顺序 | 校验并编码后独占创建目录，用 `CREATE_NEW` 写 `snapshot.bin`，执行 `force(true)` 并关闭文件，最后创建空文件 `READY`。失败时保留现场，不覆盖、不清理。未见标记时不可读，重试保存需另选路径。未同步父目录元数据，断电持久性未验证。 |
| 内容 | `AGSN`、格式版本 1、任务 ID、状态、仅失败时的异常类名、步骤数，再按顺序写各步 ID、状态及仅成功时的输出，末尾为此前字节的 CRC32C。数值为大端 4 字节，文本为字节长度加严格 UTF-8，状态使用枚举名。无工具对象、独立输入字段或异常消息，输出仍可能含输入。 |
| 约束 | 单条记录含校验值最多 16 MiB，1 至 100,000 步。任务与步骤 ID 非空白，步骤 ID 唯一。成功步骤连续且有输出，空串有效。`PENDING` 无成功步骤，`COMPLETED` 全部成功，`RUNNING` 或 `FAILED` 只有成功前缀后的第一步与任务同状态，其后均待执行。仅 `FAILED` 带非空白失败类型。 |
| 异常 | 未就绪、缺件、未知版本、长度或编码错误、校验失败、字段矛盾均抛出 `IOException`。调用方不应据此自动从头执行。CRC32C 用于发现意外损坏，不能鉴别来源。限定在可信本地文件系统中使用。 |

当前实现对单条记录整体编解码，内存峰值可能超过文件大小。与直接覆盖同名文件相比，独立目录可保留旧记录并区分未完成写入，代价是需要调用方管理路径和容量。数据库事务可进一步处理按执行标识查询和并发更新，本阶段只验证单条快照的离线留存和读回。

## 离线回归

在根目录执行 `bash scripts/test.sh`。脚本启用 `javac --release 21 -encoding UTF-8 -Xlint:all -Werror`，使用独立的 `mktemp` 目录保存 `classes/` 和 `heading.txt`。测试不依赖 JVM 的 `-ea` 开关，断言失败时退出码非零。

| 检查 | 代码位置 | 核对内容 |
| --- | --- | --- |
| 计划与正常执行 | `TaskExecutionTest.validatePlan`、`runInOrder` | 非法参数、顺序传值、计划复制、历史视图不随执行变化 |
| 异常 | `stopOnFailure`、`handleExceptionalExits` | 保留成功前缀、跳过后续工具、异常类型、中断、空返回及严重错误 |
| 并发 | `observeConcurrentRun`、`raceToStart` | 阻塞中可查询、第二次启动被拒、双线程同时启动 100 轮 |
| 长步骤链 | `runLongChain` | 逐步累加 10,000 次并核对最终输出和步骤数 |
| 两个 JVM | `FileTaskIT` | 首次写入并读回，第二次从首步开始，文件冲突时不覆盖且不再读回 |
| 快照边界 | `SnapshotStoreTest.roundTrip`、`checkLimits` | 长文本、空串、换行、零字符、补充平面字符、已有路径保护、16 MiB 和 100,000 步上限及各自超限一单位 |
| 快照拒绝条件 | `rejectInvalidState`、`rejectDamagedRecords` | 非法进度、错误输出、未发布、缺失、截断、损坏，以及校验值正确但版本、长度、编码、状态等非法的副本 |
| 并发写入 | `raceToSave` | 双线程竞争 20 轮，每轮只准一个成功且读回胜者的内容 |
| 跨 JVM 读回 | `SnapshotStoreIT` | 写进程保存开始前、工具阻塞时、正常完成及另一实例失败后的状态，读进程逐字段核对四条记录 |

测试源文件位于 `src/test/java/agentguard/runtime`。单测数据放在 `store-tests/`，集成快照在 `records/{pending,running,completed,failed}/`。两组集成测试均由前一个 JVM 正常退出后启动下一个 JVM，未模拟崩溃。
