package agentguard.runtime;

import agentguard.runtime.Task.Step;
import agentguard.runtime.TaskExecution.Snapshot;
import agentguard.runtime.TaskExecution.StepState;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static agentguard.runtime.TaskExecution.Status.*;

public final class TaskExecutionTest {
    public static void main(String[] args) throws Exception {
        validatePlan();
        runInOrder();
        stopOnFailure();
        handleExceptionalExits();
        observeConcurrentRun();
        raceToStart();
        runLongChain();
        System.out.println("PASS TaskExecutionTest (7 groups)");
    }

    private static void validatePlan() {
        Step first = new Step("read", String::strip);
        expect(IllegalArgumentException.class, () -> new Task(" ", "", List.of(first)));
        expect(IllegalArgumentException.class, () -> new Step("", String::strip));
        expect(IllegalArgumentException.class, () -> new Task("t", "", List.of()));
        expect(IllegalArgumentException.class, () -> new Task("t", "", List.of(first, first)));
        expect(NullPointerException.class, () -> new Step("read", null));
        expect(NullPointerException.class, () -> new Task("t", null, List.of(first)));
    }

    private static void runInOrder() {
        var plan = new ArrayList<>(List.of(
                new Step("trim", String::strip),
                new Step("count", text -> Integer.toString(text.length()))));
        var task = new Task("t", " Java ", plan);
        plan.clear();
        var run = new TaskExecution(task);
        Snapshot before = run.snapshot();
        equal(new Snapshot("t", COMPLETED, List.of(
                new StepState("trim", COMPLETED, "Java"),
                new StepState("count", COMPLETED, "4")), null), run.run());
        equal(new Snapshot("t", PENDING, List.of(
                new StepState("trim", PENDING, null),
                new StepState("count", PENDING, null)), null), before);
        expect(UnsupportedOperationException.class, () -> before.steps().clear());
        expect(UnsupportedOperationException.class, () -> task.steps().clear());
        expect(IllegalStateException.class, run::run);
    }

    private static void stopOnFailure() {
        var run = new TaskExecution(new Task("t", " ", List.of(
                new Step("trim", String::strip),
                new Step("fail", text -> { throw new IOException("detail"); }),
                new Step("skip", text -> { throw new AssertionError("unexpected call"); }))));
        Snapshot result = run.run();
        equal(new Snapshot("t", FAILED, List.of(
                new StepState("trim", COMPLETED, ""),
                new StepState("fail", FAILED, null),
                new StepState("skip", PENDING, null)), IOException.class.getName()), result);
        expect(IllegalStateException.class, run::run);
        equal(result, run.snapshot());
    }

    private static TaskExecution single(Task.Tool tool) {
        return new TaskExecution(new Task("t", "", List.of(new Step("only", tool))));
    }

    private static void handleExceptionalExits() {
        Snapshot missing = single(text -> null).run();
        equal(FAILED, missing.status());
        equal(NullPointerException.class.getName(), missing.failureType());
        Snapshot interrupted = single(text -> { throw new InterruptedException(); }).run();
        equal(true, Thread.interrupted()); // 同时清除测试线程的中断标志。
        equal(FAILED, interrupted.status());
        equal(InterruptedException.class.getName(), interrupted.failureType());
        var fatal = single(text -> { throw new AssertionError(); });
        expect(AssertionError.class, fatal::run);
        equal(FAILED, fatal.snapshot().status());
    }

    private static void observeConcurrentRun() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var run = new TaskExecution(new Task("t", " text ", List.of(
                new Step("trim", String::strip),
                new Step("wait", text -> {
                    calls.incrementAndGet();
                    entered.countDown();
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        throw new AssertionError("tool blocked");
                    }
                    return text;
                }),
                new Step("end", String::strip))));
        try (var workers = Executors.newFixedThreadPool(2)) {
            var owner = workers.submit(run::run);
            try {
                equal(true, entered.await(5, TimeUnit.SECONDS));
                var observer = workers.submit(() -> {
                    expect(IllegalStateException.class, run::run);
                    return run.snapshot();
                });
                equal(new Snapshot("t", RUNNING, List.of(
                        new StepState("trim", COMPLETED, "text"),
                        new StepState("wait", RUNNING, null),
                        new StepState("end", PENDING, null)), null),
                        observer.get(5, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
            equal(COMPLETED, owner.get(5, TimeUnit.SECONDS).status());
            equal(1, calls.get());
        }
    }

    private static void raceToStart() throws Exception {
        try (var workers = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 100; round++) {
                var start = new CyclicBarrier(2);
                var calls = new AtomicInteger();
                var run = single(text -> Integer.toString(calls.incrementAndGet()));
                Callable<Boolean> attempt = () -> {
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        equal(COMPLETED, run.run().status());
                        return true;
                    } catch (IllegalStateException alreadyStarted) {
                        return false;
                    }
                };
                var a = workers.submit(attempt);
                var b = workers.submit(attempt);
                equal(true, a.get(5, TimeUnit.SECONDS) ^ b.get(5, TimeUnit.SECONDS));
                equal(1, calls.get());
            }
        }
    }

    private static void runLongChain() {
        int count = 10_000;
        var steps = IntStream.range(0, count)
                .mapToObj(i -> new Step("step-" + i, text -> Integer.toString(Integer.parseInt(text) + 1)))
                .toList();
        Snapshot result = new TaskExecution(new Task("chain", "0", steps)).run();
        equal(COMPLETED, result.status());
        equal(count, result.steps().size());
        equal(Integer.toString(count), result.steps().getLast().output());
    }

    private static void equal(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("expected " + expected + ", got " + actual);
        }
    }

    private static void expect(Class<? extends Throwable> type, Runnable action) {
        try {
            action.run();
        } catch (Throwable failure) {
            if (type.isInstance(failure)) {
                return;
            }
            throw new AssertionError(failure);
        }
        throw new AssertionError("expected " + type.getName());
    }
}
