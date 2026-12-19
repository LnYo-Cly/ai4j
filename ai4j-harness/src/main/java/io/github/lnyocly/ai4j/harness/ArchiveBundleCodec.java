package io.github.lnyocly.ai4j.harness;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic JSONL serialization, parsing, and SHA-256 verification helper
 * for {@link HarnessColdArchiveService}.
 */
final class ArchiveBundleCodec {

    static final String TYPE_ENTITY = "ENTITY";
    static final String TYPE_EVENT = "EVENT";
    static final String TYPE_RELATION = "RELATION";

    private ArchiveBundleCodec() {
    }

    static byte[] encodeJsonl(List<HarnessEntityRecord> entities,
                              List<HarnessEventRecord> events,
                              List<RelationRecord> relations) {
        List<HarnessEntityRecord> sortedEntities = new ArrayList<HarnessEntityRecord>(
                entities == null ? Collections.<HarnessEntityRecord>emptyList() : entities);
        Collections.sort(sortedEntities, new Comparator<HarnessEntityRecord>() {
            @Override
            public int compare(HarnessEntityRecord a, HarnessEntityRecord b) {
                int cmp = safe(a.getEntityType()).compareTo(safe(b.getEntityType()));
                return cmp != 0 ? cmp : safe(a.getEntityId()).compareTo(safe(b.getEntityId()));
            }
        });

        List<HarnessEventRecord> sortedEvents = new ArrayList<HarnessEventRecord>(
                events == null ? Collections.<HarnessEventRecord>emptyList() : events);
        Collections.sort(sortedEvents, new Comparator<HarnessEventRecord>() {
            @Override
            public int compare(HarnessEventRecord a, HarnessEventRecord b) {
                return Long.compare(a.getSeq(), b.getSeq());
            }
        });

        List<RelationRecord> sortedRelations = new ArrayList<RelationRecord>(
                relations == null ? Collections.<RelationRecord>emptyList() : relations);
        Collections.sort(sortedRelations, new Comparator<RelationRecord>() {
            @Override
            public int compare(RelationRecord a, RelationRecord b) {
                return safe(a.getRelationId()).compareTo(safe(b.getRelationId()));
            }
        });

        StringBuilder sb = new StringBuilder();
        for (HarnessEntityRecord entity : sortedEntities) {
            appendLine(sb, TYPE_ENTITY, entity);
        }
        for (HarnessEventRecord event : sortedEvents) {
            appendLine(sb, TYPE_EVENT, event);
        }
        for (RelationRecord relation : sortedRelations) {
            appendLine(sb, TYPE_RELATION, relation);
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    static DecodedBundle decodeJsonl(byte[] bytes, String expectedTenantId) {
        if (bytes == null) {
            throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                    "archive bundle bytes are null");
        }
        List<HarnessEntityRecord> entities = new ArrayList<HarnessEntityRecord>();
        List<HarnessEventRecord> events = new ArrayList<HarnessEventRecord>();
        List<RelationRecord> relations = new ArrayList<RelationRecord>();

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8))) {
            String line;
            int lineNo = 0;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                Map<String, Object> envelope;
                try {
                    envelope = HarnessJson.parseMap(trimmed);
                } catch (RuntimeException parseErr) {
                    throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                            "corrupt archive JSONL at line " + lineNo + ": " + parseErr.getMessage());
                }
                if (envelope == null || envelope.get("recordType") == null || envelope.get("data") == null) {
                    throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                            "invalid archive JSONL envelope at line " + lineNo);
                }
                String recordType = String.valueOf(envelope.get("recordType"));
                Object data = envelope.get("data");
                if (TYPE_ENTITY.equals(recordType)) {
                    HarnessEntityRecord entity = HarnessJson.convert(data, HarnessEntityRecord.class);
                    if (entity == null || entity.getEntityType() == null || entity.getEntityId() == null) {
                        throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                                "malformed ENTITY record in archive JSONL at line " + lineNo);
                    }
                    if (entity.getTenantId() != null && !expectedTenantId.equals(entity.getTenantId())) {
                        throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_TENANT_MISMATCH,
                                "cross-tenant entity record in archive bundle: expected " + expectedTenantId
                                        + " but found " + entity.getTenantId());
                    }
                    entities.add(entity);
                } else if (TYPE_EVENT.equals(recordType)) {
                    HarnessEventRecord event = HarnessJson.convert(data, HarnessEventRecord.class);
                    if (event == null) {
                        throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                                "malformed EVENT record in archive JSONL at line " + lineNo);
                    }
                    // Restore/read boundary upcasts in memory only; source archive bytes stay untouched.
                    HarnessEventRecord upgraded = HarnessEventUpcasterChain.standard().upcast(event);
                    if (upgraded.getEntityType() == null || upgraded.getEntityId() == null) {
                        throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                                "malformed EVENT record in archive JSONL at line " + lineNo);
                    }
                    events.add(upgraded);
                } else if (TYPE_RELATION.equals(recordType)) {
                    RelationRecord relation = HarnessJson.convert(data, RelationRecord.class);
                    if (relation == null || relation.getRelationId() == null) {
                        throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                                "malformed RELATION record in archive JSONL at line " + lineNo);
                    }
                    relations.add(relation);
                } else {
                    throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                            "unknown recordType in archive JSONL at line " + lineNo + ": " + recordType);
                }
            }
        } catch (IOException ioError) {
            throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                    "failed to read archive JSONL stream: " + ioError.getMessage());
        }
        return new DecodedBundle(entities, events, relations);
    }

    static VerifiedArchive loadAndVerify(HarnessBlobStore blobStore,
                                         String expectedTenantId,
                                         String expectedHarnessId,
                                         String rawManifestSha256) {
        String manifestSha = HarnessBlobKeys.requireSafeSha256(rawManifestSha256);
        byte[] manifestBytes = fetchBlobOrIntegrityFail(blobStore, expectedTenantId, expectedHarnessId,
                manifestSha, "archive manifest");
        String actualManifestSha = HarnessBlobKeys.sha256Hex(manifestBytes);
        if (!manifestSha.equals(actualManifestSha)) {
            throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                    "archive manifest SHA-256 mismatch: expected " + manifestSha + " but got " + actualManifestSha);
        }

        ArchiveManifest manifest;
        try {
            manifest = HarnessJson.fromJson(new String(manifestBytes, StandardCharsets.UTF_8), ArchiveManifest.class);
        } catch (RuntimeException parseErr) {
            throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                    "archive manifest JSON is corrupt: " + parseErr.getMessage());
        }
        if (manifest == null) {
            throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                    "archive manifest decoded to null");
        }
        if (!expectedTenantId.equals(manifest.getTenantId())) {
            throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_TENANT_MISMATCH,
                    "cross-tenant archive access denied: active tenant " + expectedTenantId
                            + " cannot access manifest owned by tenant " + manifest.getTenantId());
        }
        if (!expectedHarnessId.equals(manifest.getHarnessId())) {
            throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_TENANT_MISMATCH,
                    "archive harness mismatch: expected " + expectedHarnessId
                            + " but manifest belongs to " + manifest.getHarnessId());
        }

        String bundleSha = HarnessBlobKeys.requireSafeSha256(manifest.getBundleSha256());
        byte[] bundleBytes = fetchBlobOrIntegrityFail(blobStore, expectedTenantId, expectedHarnessId,
                bundleSha, "archive bundle");
        String actualBundleSha = HarnessBlobKeys.sha256Hex(bundleBytes);
        if (!bundleSha.equals(actualBundleSha)) {
            throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                    "archive bundle SHA-256 mismatch: expected " + bundleSha + " but got " + actualBundleSha);
        }

        DecodedBundle bundle = decodeJsonl(bundleBytes, expectedTenantId);
        if (bundle.entities.size() != manifest.getEntityCount()
                || bundle.events.size() != manifest.getEventCount()
                || bundle.relations.size() != manifest.getRelationCount()) {
            throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                    "archive bundle record counts do not match manifest");
        }
        return new VerifiedArchive(manifestSha, manifest, bundle);
    }

    private static byte[] fetchBlobOrIntegrityFail(HarnessBlobStore blobStore,
                                                   String tenantId,
                                                   String harnessId,
                                                   String sha256,
                                                   String label) {
        try {
            return blobStore.get(tenantId, harnessId, sha256);
        } catch (HarnessConflictException conflict) {
            if (HarnessBlobKeys.ERROR_BLOB_NOT_FOUND.equals(conflict.getErrorCode())) {
                throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_INTEGRITY_FAILED,
                        label + " missing from HarnessBlobStore: " + sha256);
            }
            throw conflict;
        }
    }

    private static void appendLine(StringBuilder sb, String recordType, Object data) {
        Map<String, Object> envelope = new LinkedHashMap<String, Object>();
        envelope.put("recordType", recordType);
        envelope.put("data", data);
        sb.append(HarnessJson.toJson(envelope)).append('\n');
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    static final class DecodedBundle {
        final List<HarnessEntityRecord> entities;
        final List<HarnessEventRecord> events;
        final List<RelationRecord> relations;

        DecodedBundle(List<HarnessEntityRecord> entities,
                      List<HarnessEventRecord> events,
                      List<RelationRecord> relations) {
            this.entities = entities;
            this.events = events;
            this.relations = relations;
        }
    }

    static final class VerifiedArchive {
        final String manifestSha256;
        final ArchiveManifest manifest;
        final DecodedBundle bundle;

        VerifiedArchive(String manifestSha256, ArchiveManifest manifest, DecodedBundle bundle) {
            this.manifestSha256 = manifestSha256;
            this.manifest = manifest;
            this.bundle = bundle;
        }
    }
}
