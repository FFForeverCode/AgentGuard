package agentguard.runtime;

import agentguard.runtime.TaskExecution.Snapshot;
import agentguard.runtime.TaskExecution.Status;
import agentguard.runtime.TaskExecution.StepState;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.zip.CRC32C;
import java.util.zip.CheckedOutputStream;

import static agentguard.runtime.TaskExecution.Status.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/** 可信本地父目录下，一份执行快照独占一个新目录。读取不会调用工具。 */
public final class SnapshotStore {
    private static final int MAGIC = 0x4147534E; // AGSN
    private static final int VERSION = 1;
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_STEPS = 100_000;

    private SnapshotStore() {}

    /** 目标必须不存在。写入失败后保留现场，重试时使用新路径。 */
    public static void save(Path directory, Snapshot snapshot) throws IOException {
        validate(snapshot);
        byte[] record = encode(snapshot);
        // 原子创建目录决定唯一写入者，读者只接受最后发布的记录。
        Files.createDirectory(directory);
        try (var file = FileChannel.open(directory.resolve("snapshot.bin"), CREATE_NEW, WRITE)) {
            var buffer = ByteBuffer.wrap(record);
            while (buffer.hasRemaining()) {
                file.write(buffer);
            }
            file.force(true);
        }
        Files.createFile(directory.resolve("READY"));
    }

    /** 返回保存时的只读状态。缺失、未发布、损坏或不支持的记录均抛出 IOException。 */
    public static Snapshot load(Path directory) throws IOException {
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)
                || !Files.isRegularFile(directory.resolve("READY"), NOFOLLOW_LINKS)) {
            throw new IOException("snapshot not published");
        }
        Path data = directory.resolve("snapshot.bin");
        if (!Files.isRegularFile(data, NOFOLLOW_LINKS)) {
            throw new IOException("missing snapshot data");
        }
        byte[] record;
        try (var file = Files.newInputStream(data, NOFOLLOW_LINKS)) {
            record = file.readNBytes(MAX_BYTES + 1);
        }
        if (record.length > MAX_BYTES || record.length < Integer.BYTES) {
            throw new IOException("invalid snapshot size");
        }
        int length = record.length - Integer.BYTES;
        var crc = new CRC32C();
        crc.update(record, 0, length);
        if ((int) crc.getValue() != ByteBuffer.wrap(record).getInt(length)) {
            throw new IOException("snapshot checksum mismatch");
        }
        var in = new DataInputStream(new ByteArrayInputStream(record, 0, length));
        if (in.readInt() != MAGIC || in.readInt() != VERSION) {
            throw new IOException("unsupported snapshot format");
        }
        String taskId = readText(in);
        Status status = readStatus(in);
        String failure = status == FAILED ? readText(in) : null;
        int count = in.readInt();
        if (count < 1 || count > MAX_STEPS) {
            throw new IOException("invalid step count");
        }
        var steps = new ArrayList<StepState>(count);
        for (int i = 0; i < count; i++) {
            String id = readText(in);
            Status state = readStatus(in);
            steps.add(new StepState(id, state, state == COMPLETED ? readText(in) : null));
        }
        if (in.available() != 0) {
            throw new IOException("unexpected snapshot data");
        }
        var snapshot = new Snapshot(taskId, status, steps, failure);
        validate(snapshot);
        return snapshot;
    }

    private static byte[] encode(Snapshot snapshot) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var crc = new CRC32C();
        var out = new DataOutputStream(new CheckedOutputStream(bytes, crc));
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        writeText(out, snapshot.taskId());
        writeText(out, snapshot.status().name());
        if (snapshot.status() == FAILED) {
            writeText(out, snapshot.failureType());
        }
        out.writeInt(snapshot.steps().size());
        for (StepState step : snapshot.steps()) {
            writeText(out, step.id());
            writeText(out, step.status().name());
            if (step.status() == COMPLETED) {
                writeText(out, step.output());
            }
        }
        out.writeInt((int) crc.getValue());
        return bytes.toByteArray();
    }

    private static void writeText(DataOutputStream out, String text) throws IOException {
        int remaining = MAX_BYTES - out.size() - 2 * Integer.BYTES; // 长度字段及末尾校验值
        if (text.length() > remaining || !UTF_8.newEncoder().canEncode(text)) {
            throw new IOException("oversized or invalid snapshot text");
        }
        byte[] encoded = text.getBytes(UTF_8);
        if (encoded.length > remaining) {
            throw new IOException("snapshot too large");
        }
        out.writeInt(encoded.length);
        out.write(encoded);
    }

    private static String readText(DataInputStream in) throws IOException {
        int length = in.readInt();
        // 底层是已限长的内存流，available() 即剩余载荷字节数。
        if (length < 0 || length > in.available()) {
            throw new IOException("invalid snapshot text length");
        }
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(in.readNBytes(length))).toString();
    }

    private static Status readStatus(DataInputStream in) throws IOException {
        String name = readText(in);
        for (Status status : Status.values()) {
            if (status.name().equals(name)) {
                return status;
            }
        }
        throw new IOException("unknown snapshot status");
    }

    // Snapshot 是公开的记录类型，写入时也要检查调用方构造的值。
    private static void validate(Snapshot snapshot) throws IOException {
        Status status = snapshot.status();
        var steps = snapshot.steps();
        String failure = snapshot.failureType();
        if (snapshot.taskId() == null || snapshot.taskId().isBlank() || status == null
                || steps.isEmpty() || steps.size() > MAX_STEPS
                || (status == FAILED) != (failure != null) || (failure != null && failure.isBlank())) {
            throw new IOException("invalid task snapshot");
        }
        int done = 0;
        while (done < steps.size() && steps.get(done).status() == COMPLETED) {
            done++;
        }
        if ((status == COMPLETED) != (done == steps.size()) || (status == PENDING && done != 0)) {
            throw new IOException("inconsistent task progress");
        }
        var ids = new HashSet<String>();
        for (int i = 0; i < steps.size(); i++) {
            StepState step = steps.get(i);
            Status expected = i < done ? COMPLETED : i == done ? status : PENDING;
            if (step.id() == null || step.id().isBlank() || !ids.add(step.id())
                    || step.status() != expected || (step.output() != null) != (i < done)) {
                throw new IOException("invalid step snapshot");
            }
        }
    }
}
