package io.github.lnyocly.ai4j.harness.docsync;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Durable tracking state for a single derived Markdown document synchronized
 * bidirectionally between the canonical Harness ledger and a local file path.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class DocSyncRecord {

    public enum Status {
        CLEAN,
        LOCAL_MODIFIED,
        CENTER_MODIFIED,
        CONFLICT,
        FRONTMATTER_VIOLATION,
        MISSING_LOCAL
    }

    private String docId;
    private String entityType;
    private String entityId;
    private String scopeKey;
    private String relativePath;
    private Status status;
    private String baseFrontmatterSha256;
    private String baseBodySha256;
    private String centerBodySha256;
    private String localBodySha256;
    private String lastMaterializedSha256;
    private long baseEntityVersion;
    private long lastMaterializedAtEpochMs;
    private long lastSyncedAtEpochMs;
    private String conflictSummary;
    private String conflictBaseBody;
    private String conflictLocalBody;
    private String conflictCenterBody;
    private long updatedAtEpochMs;

    @Builder.Default
    private long version = 1L;

    public DocSyncRecord copy() {
        return HarnessJson.copy(this, DocSyncRecord.class);
    }
}
