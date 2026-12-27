package agentguard.runtime;

import agentguard.runtime.Task.Step;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static agentguard.runtime.TaskExecution.Status.*;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** 在独立 JVM 中各运行一次，区分外部文件留存和运行时状态留存。 */
public final class FileTaskIT {
    public static void main(String[] args) throws Exception {
        boolean restart = switch (args[0]) {
            case "create" -> false;
            case "restart" -> true;
            default -> throw new IllegalArgumentException("unknown mode");
        };
        Path target = Path.of(args[1]);
        Path source = Path.of("README.md");
        String heading = Files.readAllLines(source).getFirst();
        if (!heading.startsWith("#") || Files.exists(target) != restart) {
            throw new AssertionError("unexpected initial files");
        }
        var task = new Task("extract-heading", source.toString(), List.of(
                new Step("read", path -> Files.readString(Path.of(path))),
                new Step("extract", text -> text.lines().findFirst().orElseThrow()),
                new Step("save", text -> Files.writeString(target, text, CREATE_NEW).toString()),
                new Step("read-back", path -> Files.readString(Path.of(path)))));
        var run = new TaskExecution(task);
        if (run.snapshot().steps().stream().anyMatch(step -> step.status() != PENDING)) {
            throw new AssertionError("expected a fresh execution");
        }
        var result = run.run();
        var steps = result.steps();
        if (!heading.equals(steps.get(1).output()) || !heading.equals(Files.readString(target))) {
            throw new AssertionError("heading mismatch");
        }
        if (restart) {
            if (result.status() != FAILED || steps.get(2).status() != FAILED
                    || !FileAlreadyExistsException.class.getName().equals(result.failureType())
                    || steps.getLast().status() != PENDING) {
                throw new AssertionError("expected a rejected second write");
            }
        } else if (result.status() != COMPLETED || !heading.equals(steps.getLast().output())) {
            throw new AssertionError("read-back failed");
        }
        System.out.println("PASS FileTaskIT " + args[0] + " " + result.status()
                + " " + steps.stream().map(step -> step.status()).toList());
    }
}
