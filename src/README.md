# AgentGuard 源码与测试

[项目首页](../README.md) · [运行时用法](../文档/Runtime使用与验证.md) · [任务清单](../全局任务清单.md)

当前使用 Java 21 标准库。单元和集成测试放在 `test/java/agentguard/`，已有 [TaskExecutionTest](test/java/agentguard/runtime/TaskExecutionTest.java) 与 [FileTaskIT](test/java/agentguard/runtime/FileTaskIT.java)。

|任务|包目录|边界与进度|
|---|---|---|
|A01|[main / runtime](main/java/agentguard/runtime/)|任务定义、顺序执行和内存状态。现有入口为 Task 与 TaskExecution。|
|B02–B04|[main / persistence](main/java/agentguard/persistence/)|预留给执行标识、状态持久化及并发版本校验。现有快照草稿仍在 runtime 包中。|
|C01、F01|[main / checkpoint](main/java/agentguard/checkpoint/)|预留给检查点、事件回放、续跑位置及保存策略。|
|D01|[main / recovery](main/java/agentguard/recovery/)|预留给故障分类、有限重试和分级恢复。|
|E01|[main / idempotency](main/java/agentguard/idempotency/)|预留给工具调用记录、重复操作判定和外部结果核对。|
|G01|[test / fault](test/java/agentguard/fault/)|预留给测试用的故障注入与故障点控制，保持与生产代码隔离。|

除 `runtime` 外，目前各包只有 `package-info.java` 职责说明。快照分支 #6 仍待审核，未复制或改名其实现。数据库、模型接入和 Web 服务以实际引入的依赖为准。

在仓库根目录执行 `bash scripts/test.sh`。脚本递归编译生产和测试源码，随后运行明确列出的测试入口。新增测试类如需执行，在脚本中补充相应的 `java` 调用。
