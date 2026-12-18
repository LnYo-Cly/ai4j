package io.github.lnyocly.ai4j.harness.thread;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessStoreException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * JSON file-backed durable store for {@link TaskThreadRecord}.
 *
 * <p>Each thread lives in its own {@code <threadId>.json} file under the store directory and is
 * replaced atomically (temp file + rename). The directory layout makes a thread's state, mailbox
 * and both TTL deadlines survive daemon restarts without a shared mutable index.</p>
 */
public final class TaskThreadStore {

    private final Path directory;
    private final Object ioLock = new Object();

    public TaskThreadStore(Path directory) {
        if (directory == null) {
            throw new IllegalArgumentException("thread store directory is required");
        }
        this.directory = directory.toAbsolutePath().normalize();
    }

    public Path directory() {
        return directory;
    }

    public void save(TaskThreadRecord record) {
        if (record == null || record.getThreadId() == null || record.getThreadId().trim().isEmpty()) {
            throw new IllegalArgumentException("thread record with threadId is required");
        }
        String json = HarnessJson.toPrettyJson(record);
        synchronized (ioLock) {
            try {
                Files.createDirectories(directory);
                Path target = fileFor(record.getThreadId());
                Path temp = directory.resolve(record.getThreadId() + ".json.tmp");
                Files.write(temp, json.getBytes(StandardCharsets.UTF_8));
                try {
                    Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ignored) {
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException ex) {
                throw new HarnessStoreException("cannot persist task thread " + record.getThreadId(), ex);
            }
        }
    }

    public TaskThreadRecord load(String threadId) {
        if (threadId == null || threadId.trim().isEmpty()) {
            return null;
        }
        synchronized (ioLock) {
            Path file = fileFor(threadId);
            if (!Files.isRegularFile(file)) {
                return null;
            }
            try {
                String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                return HarnessJson.fromJson(text, TaskThreadRecord.class);
            } catch (IOException ex) {
                throw new HarnessStoreException("cannot read task thread " + threadId, ex);
            }
        }
    }

    public boolean delete(String threadId) {
        if (threadId == null || threadId.trim().isEmpty()) {
            return false;
        }
        synchronized (ioLock) {
            try {
                return Files.deleteIfExists(fileFor(threadId));
            } catch (IOException ex) {
                throw new HarnessStoreException("cannot delete task thread " + threadId, ex);
            }
        }
    }

    /** Loads every persisted thread ordered by creation time so recovery is deterministic. */
    public List<TaskThreadRecord> listAll() {
        synchronized (ioLock) {
            List<TaskThreadRecord> out = new ArrayList<TaskThreadRecord>();
            if (!Files.isDirectory(directory)) {
                return out;
            }
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "*.json")) {
                for (Path file : stream) {
                    String name = file.getFileName().toString();
                    if (name.endsWith(".json.tmp")) {
                        continue;
                    }
                    String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                    TaskThreadRecord record = HarnessJson.fromJson(text, TaskThreadRecord.class);
                    if (record != null && record.getThreadId() != null) {
                        out.add(record);
                    }
                }
            } catch (IOException ex) {
                throw new HarnessStoreException("cannot list task threads under " + directory, ex);
            }
            Collections.sort(out, new Comparator<TaskThreadRecord>() {
                @Override
                public int compare(TaskThreadRecord a, TaskThreadRecord b) {
                    long left = a.getCreatedAtEpochMs();
                    long right = b.getCreatedAtEpochMs();
                    if (left != right) {
                        return left < right ? -1 : 1;
                    }
                    return String.valueOf(a.getThreadId()).compareTo(String.valueOf(b.getThreadId()));
                }
            });
            return out;
        }
    }

    private Path fileFor(String threadId) {
        return directory.resolve(sanitize(threadId) + ".json");
    }

    private static String sanitize(String raw) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        String out = sb.toString();
        if (out.isEmpty() || ".".equals(out) || "..".equals(out)) {
            throw new IllegalArgumentException("invalid thread id: " + raw);
        }
        return out;
    }
}
