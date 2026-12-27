package agentguard.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 一次同步执行。状态仅在此对象内有效，允许其他线程在工具执行期间查询进度。 */
public final class TaskExecution {
    public enum Status { PENDING, RUNNING, COMPLETED, FAILED }

    /** 仅 COMPLETED 步骤有 output。 */
    public record StepState(String id, Status status, String output) {}

    /** 仅 FAILED 执行有 failureType，避免在状态中传播工具异常消息。 */
    public record Snapshot(String taskId, Status status, List<StepState> steps, String failureType) {
        public Snapshot {
            steps = List.copyOf(steps);
        }
    }

    private final Task task;
    private final Object lock = new Object();
    // 成功步骤始终构成连续前缀，长度就是当前步骤的下标。
    private final List<String> outputs = new ArrayList<>();
    private Status status = Status.PENDING;
    private String failureType;

    public TaskExecution(Task task) {
        this.task = Objects.requireNonNull(task, "task");
    }

    /** 同一实例只允许启动一次。普通异常终止任务，不重试、不调用后续工具。 */
    public Snapshot run() {
        synchronized (lock) {
            if (status != Status.PENDING) {
                throw new IllegalStateException("execution already started");
            }
            status = Status.RUNNING;
        }

        String input = task.input();
        for (Task.Step step : task.steps()) {
            try {
                // 工具可能长时间阻塞，调用时不能持有状态锁。
                input = Objects.requireNonNull(step.tool().execute(input), "null tool output");
            } catch (Exception failure) {
                if (failure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                fail(failure);
                break;
            } catch (Error error) {
                fail(error);
                throw error;
            }
            synchronized (lock) {
                outputs.add(input);
                if (outputs.size() == task.steps().size()) {
                    status = Status.COMPLETED;
                }
            }
        }
        return snapshot();
    }

    private void fail(Throwable failure) {
        synchronized (lock) {
            failureType = failure.getClass().getName();
            status = Status.FAILED;
        }
    }

    public Snapshot snapshot() {
        synchronized (lock) {
            var steps = new ArrayList<StepState>(task.steps().size());
            for (int i = 0; i < task.steps().size(); i++) {
                String id = task.steps().get(i).id();
                if (i < outputs.size()) {
                    steps.add(new StepState(id, Status.COMPLETED, outputs.get(i)));
                } else {
                    steps.add(new StepState(id, i == outputs.size() ? status : Status.PENDING, null));
                }
            }
            return new Snapshot(task.id(), status, steps, failureType);
        }
    }
}
