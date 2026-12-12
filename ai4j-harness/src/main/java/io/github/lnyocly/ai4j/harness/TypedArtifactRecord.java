package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class TypedArtifactRecord {

    private String artifactId;
    private String scopeKey;
    private String taskId;
    private String executionId;
    private String submissionId;
    private int submissionVersion;
    private String name;
    private String kindId;
    private int schemaVersion;
    private String payloadClass;
    private String payloadJson;
    private String contentType;
    private long sizeBytes;
    private String sha256;
    private String blobId;
    private String blobStorageKey;
    private String blobUri;
    private ArtifactAvailabilityScope availabilityScope;
    private String repoRef;
    private String remediationHint;
    private String digest;
    private HarnessActor createdBy;
    private long createdAtEpochMs;

    @Builder.Default
    private Map<String, Object> metadata = new LinkedHashMap<String, Object>();

    public ArtifactAvailabilityScope effectiveAvailabilityScope() {
        if (availabilityScope != null) {
            return availabilityScope;
        }
        if (HarnessSupport.trimToNull(blobId) != null || HarnessSupport.trimToNull(blobStorageKey) != null
                || payloadJson != null) {
            return ArtifactAvailabilityScope.CENTER_PUBLISHED;
        }
        if (HarnessSupport.trimToNull(repoRef) != null) {
            return ArtifactAvailabilityScope.REPO_REF;
        }
        return ArtifactAvailabilityScope.LOCAL_ONLY;
    }

    public boolean isDownloadable() {
        return effectiveAvailabilityScope() == ArtifactAvailabilityScope.CENTER_PUBLISHED
                && (HarnessSupport.trimToNull(blobId) != null
                        || HarnessSupport.trimToNull(sha256) != null
                        || payloadJson != null);
    }

    public <T> T decode(Class<T> type) {
        return payloadJson == null ? null : HarnessJson.fromJson(payloadJson, type);
    }

    public TypedArtifactRecord copy() {
        return HarnessJson.copy(this, TypedArtifactRecord.class);
    }
}
