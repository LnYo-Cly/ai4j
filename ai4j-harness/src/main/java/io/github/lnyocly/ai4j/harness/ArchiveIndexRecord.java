package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Per-entity cold-archive index entry stored in {@code ai4j_harness_archive_index}
 * under PostgreSQL {@code FORCE ROW LEVEL SECURITY}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ArchiveIndexRecord {

    private String tenantId;
    private String harnessId;
    private String entityType;
    private String entityId;
    private ArchiveState archiveState;
    private String manifestSha256;
    private String bundleSha256;
    private long archivedAtEpochMs;
    private Long purgedAtEpochMs;

    public ArchiveIndexRecord copy() {
        return HarnessJson.copy(this, ArchiveIndexRecord.class);
    }
}
