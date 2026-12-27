package agentguard.runtime;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** 固定顺序的任务定义。首步接收 input，后续步骤接收前一步的输出。 */
public record Task(String id, String input, List<Step> steps) {
    public Task {
        requireId(id);
        Objects.requireNonNull(input, "input");
        steps = List.copyOf(steps);
        if (steps.isEmpty()) {
            throw new IllegalArgumentException("task needs at least one step");
        }
        var ids = new HashSet<String>();
        for (Step step : steps) {
            if (!ids.add(step.id())) {
                throw new IllegalArgumentException("duplicate step id");
            }
        }
    }

    public record Step(String id, Tool tool) {
        public Step {
            requireId(id);
            Objects.requireNonNull(tool, "tool");
        }
    }

    @FunctionalInterface
    public interface Tool {
        /** 成功时返回非 null 文本，失败时抛出异常。 */
        String execute(String input) throws Exception;
    }

    private static void requireId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("missing id");
        }
    }
}
