package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Result of restoring a cold-archived bundle from {@link HarnessBlobStore} by manifest SHA-256.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ArchiveRestoreResult {

    private String tenantId;
    private String harnessId;
    private String manifestSha256;
    private String bundleSha256;
    private int restoredEntities;
    private int restoredEvents;
    private int restoredRelations;
    private int unarchivedIndexRows;
    private boolean alreadyRestored;
    private long restoredAtEpochMs;
}
