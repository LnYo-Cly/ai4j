package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Options for two-phase cold archiving via {@link HarnessColdArchiveService}.
 *
 * <p>By default ({@code purge=false}), Phase 1 exports deterministic JSONL + SHA-256 manifest
 * to {@link HarnessBlobStore} and soft-marks rows as {@link ArchiveState#ARCHIVED} without
 * deleting any database rows. Physical deletion occurs ONLY when {@code purge=true} is
 * explicitly requested and SHA-256 verification against {@link HarnessBlobStore} succeeds.</p>
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ColdArchiveOptions {

    /**
     * Age threshold in milliseconds: terminal entities with {@code updatedAt <= now - olderThanMs}
     * are eligible for archival. Ignored when {@link #archivedBeforeEpochMs} is explicitly set.
     */
    private Long olderThanMs;

    /** Explicit cutoff timestamp in epoch ms (inclusive). Overrides {@link #olderThanMs} if set. */
    private Long archivedBeforeEpochMs;

    /** Optional explicit list of terminal Work/Task/Execution IDs to archive. */
    @Builder.Default
    private List<String> entityIds = new ArrayList<String>();

    /** Optional scope filter. */
    private String scopeKey;

    /** Optional manifest SHA-256 when executing Phase 2 physical purge on a specific soft archive. */
    private String manifestSha256;

    /**
     * Phase 2 switch: when {@code true}, verifies manifest + bundle SHA-256 against
     * {@link HarnessBlobStore} before physically deleting cold rows and marking them {@code PURGED}.
     * Defaults to {@code false} (safe Phase 1 soft archive only).
     */
    @Builder.Default
    private boolean purge = false;

    /** When true, computes candidate set without uploading blobs or mutating DB state. */
    @Builder.Default
    private boolean dryRun = false;

    /** Optional actor recorded on archive manifest metadata. */
    private HarnessActor actor;
}
