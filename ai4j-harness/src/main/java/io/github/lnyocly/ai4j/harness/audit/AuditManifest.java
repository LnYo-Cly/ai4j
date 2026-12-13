package io.github.lnyocly.ai4j.harness.audit;

import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Deterministic manifest accompanying an exported hash-chained JSONL audit slice.
 * Binds raw JSONL byte digest ({@code entriesDigest}), chain tip ({@code lastChainHash}),
 * cross-slice continuity ({@code prevRootHash}, {@code firstPrevChainHash}), and optional
 * {@link DeliveryCertificateRecord} digest into a tamper-evident {@code rootHash}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AuditManifest {

    public static final String SCHEMA_VERSION = "audit-chain/v1";

    @Builder.Default
    private String schemaVersion = SCHEMA_VERSION;
    private String sliceId;
    private String harnessId;
    private String tenantId;
    private String entriesFileName;
    private long firstSeq;
    private long lastSeq;
    private int entryCount;
    private String prevRootHash;
    private String firstPrevChainHash;
    private String lastChainHash;
    private String entriesDigest;
    private String certificateFileName;
    private String certificateDigest;
    private long exportedAtEpochMs;
    private String exportedBy;
    private String rootHash;

    public AuditManifest copy() {
        return HarnessJson.copy(this, AuditManifest.class);
    }

    public String computeRootHash() {
        Map<String, Object> canonical = new LinkedHashMap<String, Object>();
        canonical.put("schemaVersion", schemaVersion == null ? SCHEMA_VERSION : schemaVersion);
        canonical.put("sliceId", sliceId);
        canonical.put("harnessId", harnessId);
        canonical.put("tenantId", tenantId);
        canonical.put("entriesFileName", entriesFileName);
        canonical.put("firstSeq", Long.valueOf(firstSeq));
        canonical.put("lastSeq", Long.valueOf(lastSeq));
        canonical.put("entryCount", Integer.valueOf(entryCount));
        canonical.put("prevRootHash", prevRootHash);
        canonical.put("firstPrevChainHash", firstPrevChainHash);
        canonical.put("lastChainHash", lastChainHash);
        canonical.put("entriesDigest", entriesDigest);
        canonical.put("certificateFileName", certificateFileName);
        canonical.put("certificateDigest", certificateDigest);
        canonical.put("exportedAtEpochMs", Long.valueOf(exportedAtEpochMs));
        canonical.put("exportedBy", exportedBy);
        return HarnessDigests.sha256Hex(HarnessJson.toJson(canonical));
    }
}
