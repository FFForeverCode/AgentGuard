package agentguard.runtime;

import agentguard.runtime.Task.Step;
import agentguard.runtime.TaskExecution.Snapshot;
import agentguard.runtime.TaskExecution.StepState;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static agentguard.runtime.TaskExecution.Status.*;

/** 写进程保存真实执行视图，读进程只凭目录核对各字段。 */
public final class SnapshotStoreIT {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[1]);
        switch (args[0]) {
            case "write" -> write(Files.createDirectory(root));
            case "read" -> read(root);
            default -> throw new IllegalArgumentException("unknown mode");
        }
        System.out.println("PASS SnapshotStoreIT " + args[0] + " PENDING RUNNING COMPLETED FAILED");
    }

    private static TaskExecution execution(Task.Tool middle) {
        return new TaskExecution(new Task("count", " 文本 ", List.of(
                new Step("trim", String::strip),
                new Step("count", middle),
                new Step("format", text -> "长度=" + text))));
    }

    private static void write(Path root) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var run = execution(text -> {
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("tool blocked");
            }
            return Integer.toString(text.length());
        });
        SnapshotStore.save(root.resolve("pending"), run.snapshot());
        try (var worker = Executors.newSingleThreadExecutor()) {
            var result = worker.submit(run::run);
            try {
                if (!entered.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("tool did not start");
                }
                SnapshotStore.save(root.resolve("running"), run.snapshot());
            } finally {
                release.countDown();
            }
            SnapshotStore.save(root.resolve("completed"), result.get(5, TimeUnit.SECONDS));
        }
        var failure = execution(text -> { throw new IOException("test detail"); });
        SnapshotStore.save(root.resolve("failed"), failure.run());
    }

    private static void read(Path root) throws IOException {
        var trimmed = new StepState("trim", COMPLETED, "文本");
        var waiting = new StepState("format", PENDING, null);
        verify(root.resolve("pending"), new Snapshot("count", PENDING, List.of(
                new StepState("trim", PENDING, null), new StepState("count", PENDING, null), waiting), null));
        verify(root.resolve("running"), new Snapshot("count", RUNNING, List.of(
                trimmed, new StepState("count", RUNNING, null), waiting), null));
        verify(root.resolve("completed"), new Snapshot("count", COMPLETED, List.of(
                trimmed, new StepState("count", COMPLETED, "2"),
                new StepState("format", COMPLETED, "长度=2")), null));
        verify(root.resolve("failed"), new Snapshot("count", FAILED, List.of(
                trimmed, new StepState("count", FAILED, null), waiting), IOException.class.getName()));
    }

    private static void verify(Path dir, Snapshot expected) throws IOException {
        if (!SnapshotStore.load(dir).equals(expected)) {
            throw new AssertionError("snapshot mismatch: " + expected.status());
        }
    }
}
