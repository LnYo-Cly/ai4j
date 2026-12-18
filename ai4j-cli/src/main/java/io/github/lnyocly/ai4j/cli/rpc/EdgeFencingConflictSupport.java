package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;
import io.github.lnyocly.ai4j.harness.fleet.LeaseEpochFencingSupport;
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
import java.util.Map;
import java.util.UUID;

/**
 * Disk-persisted conflict records for {@code EPOCH_FENCED} edge stop-loss and
 * {@code ACCEPTED_SYNCING} projection-lag signals used by {@link FleetEdgeWorkerRunner}.
 */
final class EdgeFencingConflictSupport {

    static final String STATUS_PENDING = "PENDING";
    static final String STATUS_ACCEPTED_SYNCING = "ACCEPTED_SYNCING";
    static final String STATUS_RESOLVED = "RESOLVED";
    static final String FENCED_WORKTREE_MARKER = "ai4j-fenced-conflict.json";

    private EdgeFencingConflictSupport() {
    }

    /**
     * Writes a lightweight fenced-draft marker into the worktree's Git metadata directory so
     * {@code WorktreeBindingStore.cleanupTaskWorktree} and {@code EdgeWorkspaceGitSupport.gcWorktreeIfSafe}
     * preserve the worktree even though Edge conflict stores live in a different state directory.
     */
    static boolean writeFencedWorktreeMarker(Path worktreeDir,
                                             String taskId,
                                             String executionId,
                                             String reason,
                                             long nowEpochMs) {
        Path metadataDir = resolveWorktreeMetadataDir(worktreeDir);
        if (metadataDir == null) {
            return false;
        }
        try {
            Files.createDirectories(metadataDir);
            Map<String, Object> marker = new LinkedHashMap<String, Object>();
            marker.put("taskId", taskId);
            marker.put("executionId", executionId);
            marker.put("code", HarnessLeaseCoordinator.ERROR_EPOCH_FENCED);
            marker.put("reason", reason == null || reason.trim().isEmpty()
                    ? HarnessLeaseCoordinator.ERROR_EPOCH_FENCED : reason);
            marker.put("localWorkPreserved", Boolean.TRUE);
            marker.put("occurredAtEpochMs", Long.valueOf(nowEpochMs));
            Files.write(metadataDir.resolve(FENCED_WORKTREE_MARKER),
                    HarnessJson.toJson(marker).getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }

    static boolean hasFencedWorktreeMarker(Path worktreeDir) {
        Path metadataDir = resolveWorktreeMetadataDir(worktreeDir);
        if (metadataDir == null) {
            return false;
        }
        return Files.isRegularFile(metadataDir.resolve(FENCED_WORKTREE_MARKER));
    }

    private static Path resolveWorktreeMetadataDir(Path worktreeDir) {
        if (worktreeDir == null) {
            return null;
        }
        Path wt = worktreeDir.toAbsolutePath().normalize();
        Path dotGit = wt.resolve(".git");
        if (Files.isDirectory(dotGit)) {
            return dotGit;
        }
        if (Files.isRegularFile(dotGit)) {
            try {
                List<String> lines = Files.readAllLines(dotGit, StandardCharsets.UTF_8);
                for (String line : lines) {
                    if (line == null) continue;
                    String trimmed = line.trim();
                    if (trimmed.regionMatches(true, 0, "gitdir:", 0, 7)) {
                        String raw = trimmed.substring(7).trim();
                        if (!raw.isEmpty()) {
                            Path resolved = wt.resolve(raw).normalize();
                            return resolved;
                        }
                    }
                }
            } catch (IOException ignored) {
                return null;
            }
        }
        return null;
    }

    /**
     * Signals that the center durably accepted an outcome/event at {@code acceptedEventSeq},
     * while the read-model projection has not caught up yet (blocks duplicate resubmission).
     */
    static final class AcceptedSyncingException extends RuntimeException {
        private final long acceptedEventSeq;

        AcceptedSyncingException(long acceptedEventSeq, String message) {
            super(message == null || message.trim().isEmpty()
                    ? "Accepted by center, waiting for projection sync" : message);
            this.acceptedEventSeq = Math.max(0L, acceptedEventSeq);
        }

        long getAcceptedEventSeq() {
            return acceptedEventSeq;
        }
    }

    static AcceptedSyncingException findAcceptedSyncing(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof AcceptedSyncingException) {
                return (AcceptedSyncingException) cursor;
            }
            cursor = cursor.getCause();
        }
        return null;
    }

    static LeaseEpochFencingSupport.LeaseEpochFencedException findLeaseFenced(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof LeaseEpochFencingSupport.LeaseEpochFencedException) {
                return (LeaseEpochFencingSupport.LeaseEpochFencedException) cursor;
            }
            cursor = cursor.getCause();
        }
        return null;
    }

    static EdgeSyncConflictRecord buildFromOutboxEntry(String nodeId,
                                                       EdgeOutcomeOutbox.OutboxEntry entry,
                                                       Throwable ex,
                                                       long nowEpochMs) {
        LeaseEpochFencingSupport.LeaseEpochFencedException fenced = findLeaseFenced(ex);
        LeaseEpochFencingSupport.FencedWriteRecord archived = fenced == null ? null : fenced.getArchivedRecord();
        String taskId = archived != null ? archived.getTaskId() : null;
        if (taskId == null && entry != null && entry.getOutcome() != null
                && entry.getOutcome().getCheckpointState() != null
                && entry.getOutcome().getCheckpointState().get("taskId") != null) {
            taskId = String.valueOf(entry.getOutcome().getCheckpointState().get("taskId"));
        }
        if (taskId == null && entry != null && entry.getEventPayload() != null
                && entry.getEventPayload().get("taskId") != null) {
            taskId = String.valueOf(entry.getEventPayload().get("taskId"));
        }
        String localBranch = null;
        if (entry != null && entry.getOutcome() != null && entry.getOutcome().getCheckpointState() != null
                && entry.getOutcome().getCheckpointState().get("localBranch") != null) {
            localBranch = String.valueOf(entry.getOutcome().getCheckpointState().get("localBranch"));
        }
        if (localBranch == null && entry != null && entry.getEventPayload() != null
                && entry.getEventPayload().get("localBranch") != null) {
            localBranch = String.valueOf(entry.getEventPayload().get("localBranch"));
        }
        long staleEpoch = entry == null ? 0L
                : (entry.getLeaseEpoch() > 0L ? entry.getLeaseEpoch() : entry.getFencingToken());
        return EdgeSyncConflictRecord.builder()
                .conflictId("conflict_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12))
                .code(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED)
                .executionId(entry == null ? null : entry.getExecutionId())
                .taskId(taskId)
                .nodeId(nodeId)
                .staleLeaseEpoch(archived != null && archived.getStaleLeaseEpoch() > 0L
                        ? archived.getStaleLeaseEpoch() : staleEpoch)
                .currentLeaseEpoch(archived == null ? 0L : archived.getCurrentLeaseEpoch())
                .takenOverByNodeId(archived == null ? null : archived.getCurrentOwnerNodeId())
                .takenOverByWorkerId(archived == null ? null : archived.getCurrentOwnerWorkerId())
                .archiveId(archived == null ? null : archived.getArchiveId())
                .idempotencyKey(entry == null ? null : entry.getIdempotencyKey())
                .localBranch(localBranch)
                .localWorkPreserved(true)
                .reason(ex == null || ex.getMessage() == null
                        ? HarnessLeaseCoordinator.ERROR_EPOCH_FENCED : ex.getMessage())
                .status(STATUS_PENDING)
                .occurredAtEpochMs(nowEpochMs)
                .build();
    }

    static EdgeSyncConflictRecord buildFromExecution(String nodeId,
                                                     ExecutionRecord exec,
                                                     String reason,
                                                     long nowEpochMs) {
        return EdgeSyncConflictRecord.builder()
                .conflictId("conflict_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12))
                .code(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED)
                .executionId(exec == null ? null : exec.getExecutionId())
                .taskId(exec == null ? null : exec.getTaskId())
                .nodeId(nodeId)
                .staleLeaseEpoch(exec == null ? 0L : exec.getFencingToken())
                .localWorkPreserved(true)
                .reason(reason == null ? HarnessLeaseCoordinator.ERROR_EPOCH_FENCED : reason)
                .status(STATUS_PENDING)
                .occurredAtEpochMs(nowEpochMs)
                .build();
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    static class EdgeSyncConflictRecord {
        private String conflictId;
        private String code;
        private String executionId;
        private String taskId;
        private String nodeId;
        private long staleLeaseEpoch;
        private long currentLeaseEpoch;
        private String takenOverByNodeId;
        private String takenOverByWorkerId;
        private String archiveId;
        private String idempotencyKey;
        private String localBranch;
        private String remoteBranch;
        private String workspacePath;
        private String title;
        private String summary;
        @Builder.Default
        private List<Map<String, Object>> fieldConflicts = new ArrayList<Map<String, Object>>();
        @Builder.Default
        private boolean localWorkPreserved = true;
        private String reason;
        @Builder.Default
        private String status = STATUS_PENDING;
        private String resolvedStrategy;
        @Builder.Default
        private Map<String, Object> resolvedFields = new LinkedHashMap<String, Object>();
        private String resolutionReason;
        private long acceptedEventSeq;
        private long resolvedAtEpochMs;
        private long occurredAtEpochMs;

        EdgeSyncConflictRecord copy() {
            return HarnessJson.copy(this, EdgeSyncConflictRecord.class);
        }
    }

    static final class ConflictStore {
        private final Path conflictsDir;
        private final Map<String, EdgeSyncConflictRecord> records = new LinkedHashMap<String, EdgeSyncConflictRecord>();

        ConflictStore(Path stateDir) {
            this.conflictsDir = stateDir.toAbsolutePath().normalize().resolve("conflicts");
            loadFromDisk();
        }

        Path getConflictsDir() {
            return conflictsDir;
        }

        synchronized EdgeSyncConflictRecord find(String conflictId) {
            if (conflictId == null || conflictId.trim().isEmpty()) {
                return null;
            }
            EdgeSyncConflictRecord existing = records.get(conflictId.trim());
            return existing == null ? null : existing.copy();
        }

        synchronized EdgeSyncConflictRecord record(EdgeSyncConflictRecord record) {
            if (record == null) {
                return null;
            }
            if (record.getConflictId() == null || record.getConflictId().trim().isEmpty()) {
                record.setConflictId("conflict_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
            }
            EdgeSyncConflictRecord copy = record.copy();
            records.put(copy.getConflictId(), copy);
            persistAtomically(copy);
            return copy.copy();
        }

        synchronized List<EdgeSyncConflictRecord> listAll() {
            List<EdgeSyncConflictRecord> out = new ArrayList<EdgeSyncConflictRecord>(records.size());
            for (EdgeSyncConflictRecord r : records.values()) {
                out.add(r.copy());
            }
            Collections.sort(out, new Comparator<EdgeSyncConflictRecord>() {
                @Override
                public int compare(EdgeSyncConflictRecord a, EdgeSyncConflictRecord b) {
                    return Long.compare(a.getOccurredAtEpochMs(), b.getOccurredAtEpochMs());
                }
            });
            return Collections.unmodifiableList(out);
        }

        synchronized int pendingCount() {
            int count = 0;
            for (EdgeSyncConflictRecord r : records.values()) {
                if (!STATUS_RESOLVED.equals(r.getStatus())) {
                    count++;
                }
            }
            return count;
        }

        synchronized boolean resolve(String conflictId) {
            EdgeSyncConflictRecord existing = records.get(conflictId);
            if (existing == null) {
                return false;
            }
            existing.setStatus(STATUS_RESOLVED);
            persistAtomically(existing);
            return true;
        }

        synchronized EdgeSyncConflictRecord updateResolution(String conflictId,
                                                             String targetStatus,
                                                             String strategy,
                                                             Map<String, Object> appliedFields,
                                                             String reason,
                                                             long acceptedEventSeq,
                                                             long nowEpochMs) {
            EdgeSyncConflictRecord existing = conflictId == null ? null : records.get(conflictId.trim());
            if (existing == null) {
                return null;
            }
            EdgeSyncConflictRecord updated = existing.copy();
            updated.setStatus(targetStatus == null ? STATUS_RESOLVED : targetStatus);
            updated.setResolvedStrategy(strategy);
            updated.setResolvedFields(appliedFields == null
                    ? new LinkedHashMap<String, Object>() : new LinkedHashMap<String, Object>(appliedFields));
            if (reason != null && !reason.trim().isEmpty()) {
                updated.setResolutionReason(reason.trim());
            }
            if (acceptedEventSeq > 0L) {
                updated.setAcceptedEventSeq(acceptedEventSeq);
            }
            if (STATUS_RESOLVED.equals(updated.getStatus())) {
                updated.setResolvedAtEpochMs(nowEpochMs);
            }
            persistAtomically(updated);
            records.put(updated.getConflictId(), updated);
            return updated.copy();
        }

        private void loadFromDisk() {
            if (!Files.isDirectory(conflictsDir)) {
                return;
            }
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(conflictsDir, "*.json")) {
                for (Path file : stream) {
                    if (!Files.isRegularFile(file)) {
                        continue;
                    }
                    String name = file.getFileName() == null ? null : file.getFileName().toString();
                    if (name == null || name.startsWith(".tmp-")) {
                        continue;
                    }
                    try {
                        String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                        EdgeSyncConflictRecord rec = HarnessJson.fromJson(raw, EdgeSyncConflictRecord.class);
                        if (rec != null && rec.getConflictId() != null) {
                            records.put(rec.getConflictId(), rec);
                        }
                    } catch (IOException | RuntimeException ignored) {
                    }
                }
            } catch (IOException ignored) {
            }
        }

        private void persistAtomically(EdgeSyncConflictRecord rec) {
            try {
                Files.createDirectories(conflictsDir);
                Path target = conflictsDir.resolve(rec.getConflictId() + ".json");
                Path tmp = conflictsDir.resolve(".tmp-" + UUID.randomUUID().toString().replace("-", "") + ".json");
                byte[] bytes = HarnessJson.toJson(rec).getBytes(StandardCharsets.UTF_8);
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
                throw new IllegalStateException("Failed to persist sync conflict "
                        + rec.getConflictId() + ": " + ex.getMessage(), ex);
            }
        }
    }
}
