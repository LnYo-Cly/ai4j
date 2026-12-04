package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Claim-Check blob metadata record stored in {@code ai4j_harness_blobs}
 * and isolated by {@code (tenant_id, harness_id)}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class HarnessBlobRecord {

    private String blobId;
    private String tenantId;
    private String harnessId;
    private String sha256;
    private String storageBackend;
    private String storageKey;
    private String contentType;
    private long sizeBytes;
    private String entityType;
    private String entityId;
    private String createdBy;
    private long createdAtEpochMs;

    @Builder.Default
    private Map<String, Object> metadata = new LinkedHashMap<String, Object>();

    public HarnessBlobRecord copy() {
        return HarnessJson.copy(this, HarnessBlobRecord.class);
    }
}
