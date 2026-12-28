## 本科论文毕设——面向长周期任务的 AI Agent 可靠性保障与故障恢复机制研究与实现

AgentGuard 当前提供 Java 21 单进程、固定顺序的任务执行器。可接入本地文本工具，查看任务及各步骤的状态，并通过 `SnapshotStore` 显式保存到本地、在新 JVM 中只读加载。默认执行仍只使用内存。尚无模型规划、自动续跑或工具去重。

在仓库根目录使用 Bash 和 JDK 21 运行离线检查，无需下载依赖。

```bash
bash scripts/test.sh
```

脚本在独立临时目录中编译并运行单测，目录路径在首行输出。两组集成测试分别启动独立的写入和后续进程。

- `FileTaskIT` 从头执行两次标题提取任务。`PASS FileTaskIT restart FAILED` 表示第二次写入遇到预期冲突，原文件保留。
- `SnapshotStoreIT` 在 `records/` 下保存四种状态，随后只读核对任务、步骤、成功输出和失败类型。`PASS SnapshotStoreIT read` 表示记录一致。读取不会启动任务。

参见 [Runtime 使用与验证](文档/Runtime使用与验证.md) 和 [论文研究笔记](文档/论文研究笔记.md)。
