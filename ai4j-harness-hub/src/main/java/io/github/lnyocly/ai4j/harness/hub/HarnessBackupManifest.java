package io.github.lnyocly.ai4j.harness.hub;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Versioned manifest describing a full Harness Hub backup bundle covering JDBC ledger
 * tables, authority epoch metadata, and content-addressed {@code HarnessBlobStore} payloads,
 * together with the structured isolated-restore verification report.
 */
public final class HarnessBackupManifest {

    public static final String SCHEMA_VERSION = "ai4j-harness-backup/v1";

    private String schemaVersion = SCHEMA_VERSION;
    private String backupId;
    private long createdAtEpochMs;
    private String sourceDialect;
    private List<String> tenants = new ArrayList<String>();
    private long previousAuthorityEpoch;
    private Map<String, Long> tableRowCounts = new LinkedHashMap<String, Long>();
    private Map<String, String> tableFiles = new LinkedHashMap<String, String>();
    private Map<String, String> tableChecksums = new LinkedHashMap<String, String>();
    private Map<String, Long> entityCounts = new LinkedHashMap<String, Long>();
    private List<BlobEntry> blobs = new ArrayList<BlobEntry>();

    public HarnessBackupManifest() {
    }

    public String getSchemaVersion() {
        return schemaVersion;
    }

    public void setSchemaVersion(String schemaVersion) {
        this.schemaVersion = schemaVersion;
    }

    public String getBackupId() {
        return backupId;
    }

    public void setBackupId(String backupId) {
        this.backupId = backupId;
    }

    public long getCreatedAtEpochMs() {
        return createdAtEpochMs;
    }

    public void setCreatedAtEpochMs(long createdAtEpochMs) {
        this.createdAtEpochMs = createdAtEpochMs;
    }

    public String getSourceDialect() {
        return sourceDialect;
    }

    public void setSourceDialect(String sourceDialect) {
        this.sourceDialect = sourceDialect;
    }

    public List<String> getTenants() {
        return tenants == null ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(tenants));
    }

    public void setTenants(List<String> tenants) {
        this.tenants = tenants == null ? new ArrayList<String>() : new ArrayList<String>(tenants);
    }

    public long getPreviousAuthorityEpoch() {
        return previousAuthorityEpoch;
    }

    public void setPreviousAuthorityEpoch(long previousAuthorityEpoch) {
        this.previousAuthorityEpoch = previousAuthorityEpoch;
    }

    public Map<String, Long> getTableRowCounts() {
        return tableRowCounts == null ? Collections.<String, Long>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, Long>(tableRowCounts));
    }

    public void setTableRowCounts(Map<String, Long> tableRowCounts) {
        this.tableRowCounts = tableRowCounts == null
                ? new LinkedHashMap<String, Long>() : new LinkedHashMap<String, Long>(tableRowCounts);
    }

    public Map<String, String> getTableFiles() {
        return tableFiles == null ? Collections.<String, String>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, String>(tableFiles));
    }

    public void setTableFiles(Map<String, String> tableFiles) {
        this.tableFiles = tableFiles == null
                ? new LinkedHashMap<String, String>() : new LinkedHashMap<String, String>(tableFiles);
    }

    public Map<String, String> getTableChecksums() {
        return tableChecksums == null ? Collections.<String, String>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, String>(tableChecksums));
    }

    public void setTableChecksums(Map<String, String> tableChecksums) {
        this.tableChecksums = tableChecksums == null
                ? new LinkedHashMap<String, String>() : new LinkedHashMap<String, String>(tableChecksums);
    }

    public Map<String, Long> getEntityCounts() {
        return entityCounts == null ? Collections.<String, Long>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, Long>(entityCounts));
    }

    public void setEntityCounts(Map<String, Long> entityCounts) {
        this.entityCounts = entityCounts == null
                ? new LinkedHashMap<String, Long>() : new LinkedHashMap<String, Long>(entityCounts);
    }

    public List<BlobEntry> getBlobs() {
        if (blobs == null) {
            return Collections.emptyList();
        }
        List<BlobEntry> copy = new ArrayList<BlobEntry>(blobs.size());
        for (BlobEntry entry : blobs) {
            if (entry != null) {
                copy.add(entry.copy());
            }
        }
        return Collections.unmodifiableList(copy);
    }

    public void setBlobs(List<BlobEntry> blobs) {
        this.blobs = new ArrayList<BlobEntry>();
        if (blobs != null) {
            for (BlobEntry entry : blobs) {
                if (entry != null) {
                    this.blobs.add(entry.copy());
                }
            }
        }
    }

    public static final class BlobEntry {
        private String blobId;
        private String tenantId;
        private String harnessId;
        private String sha256;
        private long sizeBytes;
        private String contentType;
        private String entityType;
        private String entityId;
        private String storageBackend;
        private String storageKey;
        private String relativeFile;
        private String createdBy;
        private long createdAtEpochMs;
        private Map<String, Object> metadata = new LinkedHashMap<String, Object>();

        public BlobEntry() {
        }

        public BlobEntry copy() {
            BlobEntry out = new BlobEntry();
            out.blobId = this.blobId;
            out.tenantId = this.tenantId;
            out.harnessId = this.harnessId;
            out.sha256 = this.sha256;
            out.sizeBytes = this.sizeBytes;
            out.contentType = this.contentType;
            out.entityType = this.entityType;
            out.entityId = this.entityId;
            out.storageBackend = this.storageBackend;
            out.storageKey = this.storageKey;
            out.relativeFile = this.relativeFile;
            out.createdBy = this.createdBy;
            out.createdAtEpochMs = this.createdAtEpochMs;
            out.metadata = this.metadata == null
                    ? new LinkedHashMap<String, Object>() : new LinkedHashMap<String, Object>(this.metadata);
            return out;
        }

        public String getBlobId() { return blobId; }
        public void setBlobId(String blobId) { this.blobId = blobId; }
        public String getTenantId() { return tenantId; }
        public void setTenantId(String tenantId) { this.tenantId = tenantId; }
        public String getHarnessId() { return harnessId; }
        public void setHarnessId(String harnessId) { this.harnessId = harnessId; }
        public String getSha256() { return sha256; }
        public void setSha256(String sha256) { this.sha256 = sha256; }
        public long getSizeBytes() { return sizeBytes; }
        public void setSizeBytes(long sizeBytes) { this.sizeBytes = sizeBytes; }
        public String getContentType() { return contentType; }
        public void setContentType(String contentType) { this.contentType = contentType; }
        public String getEntityType() { return entityType; }
        public void setEntityType(String entityType) { this.entityType = entityType; }
        public String getEntityId() { return entityId; }
        public void setEntityId(String entityId) { this.entityId = entityId; }
        public String getStorageBackend() { return storageBackend; }
        public void setStorageBackend(String storageBackend) { this.storageBackend = storageBackend; }
        public String getStorageKey() { return storageKey; }
        public void setStorageKey(String storageKey) { this.storageKey = storageKey; }
        public String getRelativeFile() { return relativeFile; }
        public void setRelativeFile(String relativeFile) { this.relativeFile = relativeFile; }
        public String getCreatedBy() { return createdBy; }
        public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
        public long getCreatedAtEpochMs() { return createdAtEpochMs; }
        public void setCreatedAtEpochMs(long createdAtEpochMs) { this.createdAtEpochMs = createdAtEpochMs; }
        public Map<String, Object> getMetadata() {
            return metadata == null ? Collections.<String, Object>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(metadata));
        }
        public void setMetadata(Map<String, Object> metadata) {
            this.metadata = metadata == null
                    ? new LinkedHashMap<String, Object>() : new LinkedHashMap<String, Object>(metadata);
        }
    }

    public static final class RestoreReport {
        private final String backupId;
        private final String targetDialect;
        private final List<String> tenantsRestored;
        private final long totalRowsRestored;
        private final Map<String, Long> tableRowsRestored;
        private final int blobsRestored;
        private final int blobsVerified;
        private final long previousAuthorityEpoch;
        private final long restoreAuthorityEpoch;
        private final int fencedStaleLeases;
        private final int fencedStaleNodes;
        private final long submissionsReadable;
        private final long decisionsReadable;
        private final long artifactsReadable;
        private final boolean verified;

        public RestoreReport(String backupId,
                             String targetDialect,
                             List<String> tenantsRestored,
                             long totalRowsRestored,
                             Map<String, Long> tableRowsRestored,
                             int blobsRestored,
                             int blobsVerified,
                             long previousAuthorityEpoch,
                             long restoreAuthorityEpoch,
                             int fencedStaleLeases,
                             int fencedStaleNodes,
                             long submissionsReadable,
                             long decisionsReadable,
                             long artifactsReadable,
                             boolean verified) {
            this.backupId = backupId;
            this.targetDialect = targetDialect;
            this.tenantsRestored = tenantsRestored == null ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(tenantsRestored));
            this.totalRowsRestored = totalRowsRestored;
            this.tableRowsRestored = tableRowsRestored == null ? Collections.<String, Long>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<String, Long>(tableRowsRestored));
            this.blobsRestored = blobsRestored;
            this.blobsVerified = blobsVerified;
            this.previousAuthorityEpoch = previousAuthorityEpoch;
            this.restoreAuthorityEpoch = restoreAuthorityEpoch;
            this.fencedStaleLeases = fencedStaleLeases;
            this.fencedStaleNodes = fencedStaleNodes;
            this.submissionsReadable = submissionsReadable;
            this.decisionsReadable = decisionsReadable;
            this.artifactsReadable = artifactsReadable;
            this.verified = verified;
        }

        public String getBackupId() { return backupId; }
        public String getTargetDialect() { return targetDialect; }
        public List<String> getTenantsRestored() { return tenantsRestored; }
        public long getTotalRowsRestored() { return totalRowsRestored; }
        public Map<String, Long> getTableRowsRestored() { return tableRowsRestored; }
        public int getBlobsRestored() { return blobsRestored; }
        public int getBlobsVerified() { return blobsVerified; }
        public long getPreviousAuthorityEpoch() { return previousAuthorityEpoch; }
        public long getRestoreAuthorityEpoch() { return restoreAuthorityEpoch; }
        public int getFencedStaleLeases() { return fencedStaleLeases; }
        public int getFencedStaleNodes() { return fencedStaleNodes; }
        public long getSubmissionsReadable() { return submissionsReadable; }
        public long getDecisionsReadable() { return decisionsReadable; }
        public long getArtifactsReadable() { return artifactsReadable; }
        public boolean isVerified() { return verified; }
    }
}
