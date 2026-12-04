package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Disk-persisted idempotent outcome retry outbox stored under {@code <stateDir>/outbox/*.json}.
 *
 * <p>Every completed or failed edge execution is written atomically to disk BEFORE network
 * submission with a deterministic {@code idempotencyKey} bound to
 * {@code (nodeId, executionId, leaseId, fencingToken)}. Across center restarts, temporary 5xx
 * failures, or short network disconnects, entries survive restarts and flush strictly in order
 * without losing deliveries or creating duplicate center events.</p>
 */
final class EdgeOutcomeOutbox {

    static final long DEFAULT_INITIAL_BACKOFF_MS = 250L;
    static final long DEFAULT_MAX_BACKOFF_MS = 30_000L;

    private final Path outboxDir;
    private final long initialBackoffMs;
    private final long maxBackoffMs;
    private final AtomicLong sequenceGenerator = new AtomicLong(0L);
    private final Map<String, OutboxEntry> entriesByKey = new LinkedHashMap<String, OutboxEntry>();

    EdgeOutcomeOutbox(Path stateDir) {
        this(stateDir, DEFAULT_INITIAL_BACKOFF_MS, DEFAULT_MAX_BACKOFF_MS);
    }

    EdgeOutcomeOutbox(Path stateDir, long initialBackoffMs, long maxBackoffMs) {
        if (stateDir == null) {
            throw new IllegalArgumentException("stateDir must not be null");
        }
        this.outboxDir = stateDir.toAbsolutePath().normalize().resolve("outbox");
        this.initialBackoffMs = Math.max(10L, initialBackoffMs);
        this.maxBackoffMs = Math.max(this.initialBackoffMs, maxBackoffMs);
        loadFromDisk();
    }

    Path getOutboxDir() {
        return outboxDir;
    }

    /** Computes a deterministic idempotency key for an edge execution outcome. */
    static String deterministicIdempotencyKey(String nodeId, HarnessExecutionOutcome outcome) {
        String safeNode = nodeId == null ? "edge" : nodeId.trim();
        String execId = outcome == null || outcome.getExecutionId() == null ? "unknown" : outcome.getExecutionId().trim();
        String leaseId = outcome == null || outcome.getLeaseId() == null ? "nolease" : outcome.getLeaseId().trim();
        long token = outcome == null ? 0L : outcome.getFencingToken();
        return "edge-outcome:" + safeNode + ":" + execId + ":" + leaseId + ":" + token;
    }

    synchronized OutboxEntry enqueue(String nodeId, HarnessExecutionOutcome outcome, long nowEpochMs) {
        if (outcome == null || outcome.getExecutionId() == null || outcome.getExecutionId().trim().isEmpty()) {
            throw new IllegalArgumentException("outcome with executionId is required");
        }
        String key = deterministicIdempotencyKey(nodeId, outcome);
        OutboxEntry existing = entriesByKey.get(key);
        if (existing != null) {
            return existing.copy();
        }
        long seq = sequenceGenerator.incrementAndGet();
        String fileName = String.format(Locale.ROOT, "%012d_%s.json",
                Long.valueOf(seq),
                HarnessDigests.sha256Hex(key).substring(0, 16));
        OutboxEntry entry = OutboxEntry.builder()
                .sequence(seq)
                .fileName(fileName)
                .idempotencyKey(key)
                .nodeId(nodeId)
                .executionId(outcome.getExecutionId())
                .leaseId(outcome.getLeaseId())
                .fencingToken(outcome.getFencingToken())
                .outcome(HarnessJson.copy(outcome, HarnessExecutionOutcome.class))
                .createdAtEpochMs(nowEpochMs)
                .nextRetryAtEpochMs(nowEpochMs)
                .attemptCount(0)
                .lastError(null)
                .build();
        persistAtomically(entry);
        entriesByKey.put(key, entry);
        return entry.copy();
    }

    synchronized List<OutboxEntry> listPending() {
        List<OutboxEntry> sorted = new ArrayList<OutboxEntry>(entriesByKey.size());
        for (OutboxEntry entry : entriesByKey.values()) {
            sorted.add(entry.copy());
        }
        sortEntries(sorted);
        return Collections.unmodifiableList(sorted);
    }

    synchronized List<OutboxEntry> listDue(long nowEpochMs) {
        List<OutboxEntry> due = new ArrayList<OutboxEntry>();
        for (OutboxEntry entry : entriesByKey.values()) {
            if (entry.getNextRetryAtEpochMs() <= nowEpochMs) {
                due.add(entry.copy());
            }
        }
        sortEntries(due);
        return Collections.unmodifiableList(due);
    }

    synchronized int size() {
        return entriesByKey.size();
    }

    synchronized boolean markDelivered(String idempotencyKey) {
        return removeEntry(idempotencyKey);
    }

    synchronized boolean markFencedAndDrop(String idempotencyKey) {
        return removeEntry(idempotencyKey);
    }

    synchronized boolean dropByExecution(String executionId, long fencingToken) {
        if (executionId == null || executionId.trim().isEmpty()) {
            return false;
        }
        List<String> toRemove = new ArrayList<String>();
        for (OutboxEntry entry : entriesByKey.values()) {
            if (executionId.equals(entry.getExecutionId())
                    && (fencingToken <= 0L || entry.getFencingToken() == fencingToken)) {
                toRemove.add(entry.getIdempotencyKey());
            }
        }
        boolean removedAny = false;
        for (String key : toRemove) {
            if (removeEntry(key)) {
                removedAny = true;
            }
        }
        return removedAny;
    }

    synchronized OutboxEntry recordRetryFailure(String idempotencyKey, String errorMessage, long nowEpochMs) {
        OutboxEntry entry = entriesByKey.get(idempotencyKey);
        if (entry == null) {
            return null;
        }
        int nextAttempts = entry.getAttemptCount() + 1;
        long backoff = computeBackoffMs(nextAttempts);
        entry.setAttemptCount(nextAttempts);
        entry.setLastError(errorMessage);
        entry.setNextRetryAtEpochMs(nowEpochMs + backoff);
        persistAtomically(entry);
        return entry.copy();
    }

    private long computeBackoffMs(int attemptCount) {
        int shift = Math.min(16, Math.max(0, attemptCount - 1));
        long multiplier = 1L << shift;
        long candidate = initialBackoffMs * multiplier;
        if (candidate <= 0L || candidate > maxBackoffMs) {
            return maxBackoffMs;
        }
        return candidate;
    }

    private boolean removeEntry(String idempotencyKey) {
        if (idempotencyKey == null) {
            return false;
        }
        OutboxEntry removed = entriesByKey.remove(idempotencyKey);
        if (removed == null) {
            return false;
        }
        if (removed.getFileName() != null) {
            try {
                Files.deleteIfExists(outboxDir.resolve(removed.getFileName()));
            } catch (IOException ignored) {
                // Best-effort cleanup of already-delivered outbox file.
            }
        }
        return true;
    }

    private void loadFromDisk() {
        if (!Files.isDirectory(outboxDir)) {
            return;
        }
        List<OutboxEntry> loaded = new ArrayList<OutboxEntry>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(outboxDir, "*.json")) {
            for (Path file : stream) {
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                Path fileNamePath = file.getFileName();
                String name = fileNamePath == null ? null : fileNamePath.toString();
                if (name == null || name.startsWith(".tmp-")) {
                    continue;
                }
                try {
                    String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                    OutboxEntry entry = HarnessJson.fromJson(raw, OutboxEntry.class);
                    if (entry != null && entry.getIdempotencyKey() != null
                            && !entry.getIdempotencyKey().trim().isEmpty()) {
                        entry.setFileName(name);
                        loaded.add(entry);
                    }
                } catch (IOException | RuntimeException ignored) {
                    // Ignore unreadable/partial files and keep healthy entries.
                }
            }
        } catch (IOException ignored) {
            return;
        }
        sortEntries(loaded);
        long maxSeq = 0L;
        for (OutboxEntry entry : loaded) {
            entriesByKey.put(entry.getIdempotencyKey(), entry);
            if (entry.getSequence() > maxSeq) {
                maxSeq = entry.getSequence();
            }
        }
        sequenceGenerator.set(maxSeq);
    }

    private void persistAtomically(OutboxEntry entry) {
        try {
            Files.createDirectories(outboxDir);
            Path target = outboxDir.resolve(entry.getFileName());
            Path tmp = outboxDir.resolve(".tmp-" + UUID.randomUUID().toString().replace("-", "") + ".json");
            byte[] bytes = HarnessJson.toJson(entry).getBytes(StandardCharsets.UTF_8);
            try {
                Files.write(tmp, bytes);
                try {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException fallback) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to persist edge outcome outbox entry "
                    + entry.getIdempotencyKey() + ": " + ex.getMessage(), ex);
        }
    }

    private static void sortEntries(List<OutboxEntry> entries) {
        Collections.sort(entries, new Comparator<OutboxEntry>() {
            @Override
            public int compare(OutboxEntry left, OutboxEntry right) {
                int cmp = Long.compare(left.getSequence(), right.getSequence());
                if (cmp != 0) {
                    return cmp;
                }
                cmp = Long.compare(left.getCreatedAtEpochMs(), right.getCreatedAtEpochMs());
                if (cmp != 0) {
                    return cmp;
                }
                return String.valueOf(left.getIdempotencyKey()).compareTo(String.valueOf(right.getIdempotencyKey()));
            }
        });
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    static class OutboxEntry {
        private long sequence;
        private String fileName;
        private String idempotencyKey;
        private String nodeId;
        private String executionId;
        private String leaseId;
        private long fencingToken;
        private HarnessExecutionOutcome outcome;
        private long createdAtEpochMs;
        private long nextRetryAtEpochMs;
        private int attemptCount;
        private String lastError;

        OutboxEntry copy() {
            return HarnessJson.copy(this, OutboxEntry.class);
        }
    }
}
