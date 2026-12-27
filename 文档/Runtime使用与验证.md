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

## 离线回归

在根目录执行 `bash scripts/test.sh`。脚本启用 `javac --release 21 -encoding UTF-8 -Xlint:all -Werror`，使用独立的 `mktemp` 目录保存 `classes/` 和 `heading.txt`。测试不依赖 JVM 的 `-ea` 开关，断言失败时退出码非零。

| 检查 | 代码位置 | 核对内容 |
| --- | --- | --- |
| 计划与正常执行 | `TaskExecutionTest.validatePlan`、`runInOrder` | 非法参数、顺序传值、计划复制、历史视图不随执行变化 |
| 异常 | `stopOnFailure`、`handleExceptionalExits` | 保留成功前缀、跳过后续工具、异常类型、中断、空返回及严重错误 |
| 并发 | `observeConcurrentRun`、`raceToStart` | 阻塞中可查询、第二次启动被拒、双线程同时启动 100 轮 |
| 长步骤链 | `runLongChain` | 逐步累加 10,000 次并核对最终输出和步骤数 |
| 两个 JVM | `FileTaskIT` | 首次写入并读回，第二次从首步开始，文件冲突时不覆盖且不再读回 |

测试源文件位于 `src/test/java/agentguard/runtime`。集成测试使用临时路径，防止覆盖依靠文件工具的 `CREATE_NEW`。两次调用之间第一个 JVM 正常退出，未模拟崩溃。
