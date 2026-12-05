package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Verifiable manifest describing a deterministic JSONL cold-archive bundle
 * stored in {@link HarnessBlobStore} under {@code <tenantId>/<harnessId>/<sha256>}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ArchiveManifest {

    public static final String SCHEMA_VERSION = "archive-manifest/v1";

    @Builder.Default
    private String schemaVersion = SCHEMA_VERSION;

    private String manifestId;
    private String tenantId;
    private String harnessId;
    private long createdAtEpochMs;
    private long archivedBeforeEpochMs;
    private String createdBy;

    private String bundleSha256;
    private String bundleStorageKey;
    private long bundleSizeBytes;

    private int entityCount;
    private int eventCount;
    private int relationCount;

    @Builder.Default
    private List<ArchivedEntityRef> entities = new ArrayList<ArchivedEntityRef>();

    @Builder.Default
    private List<Long> eventSeqs = new ArrayList<Long>();

    @Builder.Default
    private List<String> relationIds = new ArrayList<String>();

    @Builder.Default
    private Map<String, Object> metadata = new LinkedHashMap<String, Object>();

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ArchivedEntityRef {
        private String entityType;
        private String entityId;
        private String status;
        private long entityVersion;
        private long updatedAtEpochMs;
    }

    public ArchiveManifest copy() {
        return HarnessJson.copy(this, ArchiveManifest.class);
    }
}
