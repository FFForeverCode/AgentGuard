package agentguard.runtime;

import agentguard.runtime.TaskExecution.Snapshot;
import agentguard.runtime.TaskExecution.StepState;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.zip.CRC32C;

import static agentguard.runtime.TaskExecution.Status.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

public final class SnapshotStoreTest {
    public static void main(String[] args) throws Exception {
        Path root = Files.createDirectory(Path.of(args[0]));
        roundTrip(root);
        checkLimits(root);
        rejectInvalidState(root);
        rejectDamagedRecords(root);
        raceToSave(root);
        System.out.println("PASS SnapshotStoreTest (5 groups)");
    }

    private static void checkLimits(Path root) throws IOException {
        Path empty = root.resolve("empty");
        SnapshotStore.save(empty, completed(""));
        int maxBytes = 16 * 1024 * 1024;
        int capacity = maxBytes - Math.toIntExact(Files.size(empty.resolve("snapshot.bin")));
        Path full = root.resolve("full");
        String output = "x".repeat(capacity);
        SnapshotStore.save(full, completed(output));
        check(Files.size(full.resolve("snapshot.bin")) == maxBytes);
        check(completed(output).equals(SnapshotStore.load(full)));
        Path excess = root.resolve("excess");
        expectIOException(() -> SnapshotStore.save(excess, completed(output + "x")));
        check(Files.notExists(excess));

        var steps = IntStream.range(0, 100_001)
                .mapToObj(i -> new StepState("s" + i, PENDING, null)).toList();
        var limit = new Snapshot("t", PENDING, steps.subList(0, 100_000), null);
        Path many = root.resolve("many");
        SnapshotStore.save(many, limit);
        check(limit.equals(SnapshotStore.load(many)));
        expectIOException(() -> SnapshotStore.save(excess, new Snapshot("t", PENDING, steps, null)));
        check(Files.notExists(excess));
    }

    private static Snapshot completed(String output) {
        return new Snapshot("任务", COMPLETED, List.of(
                new StepState("first", COMPLETED, ""),
                new StepState("second", COMPLETED, output)), null);
    }

    private static void roundTrip(Path root) throws IOException {
        Path dir = root.resolve("text");
        Snapshot original = completed("一行\n\0🤖".repeat(10_000));
        SnapshotStore.save(dir, original);
        expectIOException(() -> SnapshotStore.save(dir, completed("replacement")));
        check(original.equals(SnapshotStore.load(dir)));
        Path occupied = Files.writeString(root.resolve("occupied"), "keep", CREATE_NEW);
        expectIOException(() -> SnapshotStore.save(occupied, original));
        check(Files.readString(occupied).equals("keep"));
    }

    private static void rejectInvalidState(Path root) throws IOException {
        StepState done = new StepState("a", COMPLETED, "result");
        StepState waiting = new StepState("b", PENDING, null);
        StepState failed = new StepState("c", FAILED, null);
        Path path = root.resolve("invalid");
        for (var snapshot : List.of(
                new Snapshot(" ", COMPLETED, List.of(done), null),
                new Snapshot("t", PENDING, List.of(), null),
                new Snapshot("t", COMPLETED, List.of(done, done), null),
                new Snapshot("t", COMPLETED, List.of(waiting), null),
                new Snapshot("t", PENDING, List.of(done, waiting), null),
                new Snapshot("t", RUNNING, List.of(done), null),
                new Snapshot("t", FAILED, List.of(failed, done), "failure"),
                new Snapshot("t", FAILED, List.of(failed), null),
                new Snapshot("t", FAILED, List.of(failed), " "),
                new Snapshot("t", COMPLETED, List.of(done), "failure"),
                new Snapshot("t", PENDING, List.of(new StepState("a", PENDING, "")), null),
                new Snapshot("t", COMPLETED, List.of(new StepState("a", COMPLETED, null)), null),
                completed("\uD800"))) {
            expectIOException(() -> SnapshotStore.save(path, snapshot));
            check(Files.notExists(path));
        }
    }

    private static void rejectDamagedRecords(Path root) throws IOException {
        Path source = root.resolve("source");
        SnapshotStore.save(source, completed("ok"));
        byte[] valid = Files.readAllBytes(source.resolve("snapshot.bin"));
        Path unfinished = root.resolve("unfinished");
        expectIOException(() -> SnapshotStore.load(unfinished));
        Files.createDirectory(unfinished);
        Files.write(unfinished.resolve("snapshot.bin"), valid, CREATE_NEW);
        expectIOException(() -> SnapshotStore.load(unfinished));
        Path missing = Files.createDirectory(root.resolve("missing"));
        Files.createFile(missing.resolve("READY"));
        expectIOException(() -> SnapshotStore.load(missing));

        reject(root, "short", Arrays.copyOf(valid, valid.length - 1));
        byte[] damaged = valid.clone();
        damaged[damaged.length - 5] ^= 1;
        reject(root, "checksum", damaged);
        // 在独立副本中重新计算 CRC，确保解码器自身也会拒绝这些内容。
        reject(root, "version", withChecksum(ByteBuffer.wrap(valid.clone()).putInt(4, 99)));
        reject(root, "length", withChecksum(ByteBuffer.wrap(valid.clone()).putInt(8, Integer.MAX_VALUE)));
        reject(root, "utf8", withChecksum(ByteBuffer.wrap(valid.clone()).put(12, (byte) 0xff)));
        reject(root, "trailing", withChecksum(ByteBuffer.wrap(Arrays.copyOf(valid, valid.length + 1))));
        var inconsistent = ByteBuffer.wrap(valid.clone());
        int statusOffset = 12 + inconsistent.getInt(8);
        // 格式头占 8 字节，任务 ID 长度占 4 字节，随后是 ID 和任务状态字段。
        inconsistent.put(statusOffset + 4, (byte) 'X');
        reject(root, "status", withChecksum(inconsistent));
        int countOffset = statusOffset + 4 + inconsistent.getInt(statusOffset);
        reject(root, "count", withChecksum(ByteBuffer.wrap(valid.clone()).putInt(countOffset, 100_001)));
        Path pending = root.resolve("pending");
        SnapshotStore.save(pending, new Snapshot("t", PENDING,
                List.of(new StepState("a", PENDING, null)), null));
        var progress = ByteBuffer.wrap(Files.readAllBytes(pending.resolve("snapshot.bin")));
        progress.position(12 + progress.getInt(8) + 4);
        progress.put("RUNNING".getBytes(UTF_8));
        reject(root, "progress", withChecksum(progress));
    }

    private static byte[] withChecksum(ByteBuffer record) {
        var crc = new CRC32C();
        int length = record.capacity() - Integer.BYTES;
        crc.update(record.array(), 0, length);
        return record.putInt(length, (int) crc.getValue()).array();
    }

    private static void reject(Path root, String name, byte[] record) throws IOException {
        Path dir = Files.createDirectory(root.resolve(name));
        Files.write(dir.resolve("snapshot.bin"), record, CREATE_NEW);
        Files.createFile(dir.resolve("READY"));
        expectIOException(() -> SnapshotStore.load(dir));
    }

    private static void raceToSave(Path root) throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 20; round++) {
                Path path = root.resolve("race-" + round);
                var start = new CyclicBarrier(2);
                var first = pool.submit(() -> attempt(path, start, completed("first")));
                var second = pool.submit(() -> attempt(path, start, completed("second")));
                var a = first.get(5, TimeUnit.SECONDS);
                var b = second.get(5, TimeUnit.SECONDS);
                check((a == null) != (b == null));
                check(SnapshotStore.load(path).equals(a == null ? b : a));
            }
        }
    }

    private static Snapshot attempt(Path dir, CyclicBarrier start, Snapshot value) throws Exception {
        start.await(5, TimeUnit.SECONDS);
        try {
            SnapshotStore.save(dir, value);
            return value;
        } catch (FileAlreadyExistsException conflict) {
            return null;
        }
    }

    @FunctionalInterface
    private interface Operation {
        void run() throws IOException;
    }

    private static void expectIOException(Operation operation) {
        try {
            operation.run();
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError("expected IOException");
    }

    private static void check(boolean condition) {
        if (!condition) {
            throw new AssertionError();
        }
    }
}
