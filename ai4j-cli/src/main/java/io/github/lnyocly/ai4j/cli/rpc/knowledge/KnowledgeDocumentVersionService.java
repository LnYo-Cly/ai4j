package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.version.DocumentVersionPassage;
import io.github.lnyocly.ai4j.rag.version.DocumentVersionSnapshot;
import io.github.lnyocly.ai4j.rag.version.KnowledgeIndexStatus;
import io.github.lnyocly.ai4j.rag.version.LocalFileDocumentVersionStore;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Manages immutable per-document version snapshots, unified 5-state indexing status
 * ({@code pending | indexing | ready | failed | access_denied}), and live RBAC access checks
 * for {@link KnowledgeBaseService}.
 */
public final class KnowledgeDocumentVersionService {

    public static final String CODE_KNOWLEDGE_ACCESS_DENIED = "KNOWLEDGE_ACCESS_DENIED";

    @FunctionalInterface
    public interface KnowledgeAccessPolicy {
        boolean isAllowed(String operation, String datasetId, String documentId);
    }

    public static final class KnowledgeAccessDeniedException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String code;

        public KnowledgeAccessDeniedException(String message) {
            this(CODE_KNOWLEDGE_ACCESS_DENIED, message);
        }

        public KnowledgeAccessDeniedException(String code, String message) {
            super(message);
            this.code = code == null || code.trim().isEmpty() ? CODE_KNOWLEDGE_ACCESS_DENIED : code.trim();
        }

        public String getCode() {
            return code;
        }
    }

    private final KnowledgeStorageContext storage;
    private final Map<KnowledgeDatasetModels.DatasetScope, LocalFileDocumentVersionStore> storesByScope =
            new EnumMap<KnowledgeDatasetModels.DatasetScope, LocalFileDocumentVersionStore>(
                    KnowledgeDatasetModels.DatasetScope.class);
    private volatile KnowledgeAccessPolicy accessPolicy;

    public KnowledgeDocumentVersionService(KnowledgeStorageContext storage) {
        if (storage == null) {
            throw new IllegalArgumentException("storage is required");
        }
        this.storage = storage;
    }

    public void setAccessPolicy(KnowledgeAccessPolicy accessPolicy) {
        this.accessPolicy = accessPolicy;
    }

    public boolean isAllowed(String operation, String datasetId, String documentId) {
        KnowledgeAccessPolicy policy = this.accessPolicy;
        return policy == null || policy.isAllowed(operation, datasetId, documentId);
    }

    public void enforceAllowed(String operation, String datasetId, String documentId) {
        if (!isAllowed(operation, datasetId, documentId)) {
            throw new KnowledgeAccessDeniedException(CODE_KNOWLEDGE_ACCESS_DENIED, "Knowledge access denied");
        }
    }

    public DocumentVersionSnapshot markIndexingStatus(KnowledgeDatasetModels.DatasetScope scope,
                                                      String datasetId,
                                                      String documentId,
                                                      KnowledgeIndexStatus status,
                                                      String errorMessage) {
        if (scope == null || scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            return null;
        }
        return storeFor(scope).updateIndexStatus(datasetId, documentId, status, errorMessage);
    }

    public DocumentVersionSnapshot recordIngestedDocument(KnowledgeDatasetModels.DatasetScope scope,
                                                          String datasetId,
                                                          String documentId,
                                                          String title,
                                                          String sourceName,
                                                          String normalizedContent,
                                                          List<RagChunk> chunks,
                                                          Map<String, Object> metadata) {
        if (scope == null || scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            return null;
        }
        List<DocumentVersionPassage> passages = toPassages(documentId, chunks);
        return storeFor(scope).recordVersion(
                datasetId, documentId, title, sourceName, normalizedContent, passages,
                KnowledgeIndexStatus.READY, null, metadata);
    }

    public DocumentVersionSnapshot getLatestSnapshot(KnowledgeDatasetModels.DatasetScope scope,
                                                     String datasetId,
                                                     String documentId) {
        if (scope == null || scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            return null;
        }
        return storeFor(scope).getLatestVersion(datasetId, documentId);
    }

    public Map<String, Object> listDocumentVersions(KnowledgeDatasetModels.DatasetRecord rec, String documentId) {
        enforceAllowed("read_document_version", rec.id, documentId);
        if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            return null;
        }
        List<DocumentVersionSnapshot> versions = storeFor(rec.scope).listVersions(rec.id, documentId);
        if (versions.isEmpty()) {
            return null;
        }
        int latestVersion = versions.get(versions.size() - 1).getVersion();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("datasetId", rec.id);
        out.put("documentId", documentId);
        out.put("latestVersion", Integer.valueOf(latestVersion));
        out.put("versions", versions);
        return out;
    }

    public Map<String, Object> getDocumentVersion(KnowledgeDatasetModels.DatasetRecord rec,
                                                  String documentId,
                                                  int version,
                                                  String passageId) {
        enforceAllowed("read_document_version", rec.id, documentId);
        if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            return null;
        }
        LocalFileDocumentVersionStore store = storeFor(rec.scope);
        DocumentVersionSnapshot snapshot = store.getVersion(rec.id, documentId, version);
        if (snapshot == null) {
            return null;
        }
        DocumentVersionSnapshot latest = store.getLatestVersion(rec.id, documentId);
        int latestVer = latest == null ? snapshot.getVersion() : latest.getVersion();
        DocumentVersionPassage focused = passageId == null || passageId.trim().isEmpty()
                ? null : snapshot.findPassage(passageId);

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("datasetId", snapshot.getDatasetId());
        out.put("documentId", snapshot.getDocumentId());
        out.put("version", Integer.valueOf(snapshot.getVersion()));
        out.put("latestVersion", Integer.valueOf(latestVer));
        out.put("title", snapshot.getTitle());
        out.put("sourceName", snapshot.getSourceName());
        out.put("content", snapshot.getContent());
        out.put("passages", snapshot.getPassages());
        out.put("indexStatus", snapshot.getIndexStatus().getWireValue());
        out.put("errorMessage", snapshot.getErrorMessage());
        out.put("sha256", snapshot.getSha256());
        out.put("updatedAtEpochMs", Long.valueOf(snapshot.getUpdatedAtEpochMs()));
        out.put("metadata", snapshot.getMetadata());
        if (focused != null) {
            out.put("focusedPassage", focused);
        }
        return out;
    }

    public List<Map<String, Object>> enrichDocumentSummaries(KnowledgeDatasetModels.DatasetRecord rec,
                                                             List<LocalFileDocumentChunkStore.DocumentSummary> baseSummaries) {
        enforceAllowed("list_documents", rec.id, null);
        if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            return Collections.emptyList();
        }
        LocalFileDocumentVersionStore store = storeFor(rec.scope);
        Map<String, DocumentVersionSnapshot> byDocId = new LinkedHashMap<String, DocumentVersionSnapshot>();
        for (DocumentVersionSnapshot snap : store.listLatestDocuments(rec.id)) {
            if (snap != null && snap.getDocumentId() != null) {
                byDocId.put(snap.getDocumentId(), snap);
            }
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        Map<String, Boolean> emitted = new LinkedHashMap<String, Boolean>();
        if (baseSummaries != null) {
            for (LocalFileDocumentChunkStore.DocumentSummary summary : baseSummaries) {
                if (summary == null || summary.getDocumentId() == null) {
                    continue;
                }
                String docId = summary.getDocumentId();
                emitted.put(docId, Boolean.TRUE);
                DocumentVersionSnapshot snap = byDocId.get(docId);
                int version = snap == null || snap.getVersion() <= 0 ? 1 : snap.getVersion();
                if (!isAllowed("read_document", rec.id, docId)) {
                    out.add(buildAccessDeniedSummary(rec.id, docId, version));
                    continue;
                }
                KnowledgeIndexStatus status = snap == null || snap.getIndexStatus() == null
                        ? KnowledgeIndexStatus.READY : snap.getIndexStatus();
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("dataset", rec.id);
                row.put("documentId", docId);
                row.put("title", summary.getTitle());
                row.put("sourceName", summary.getSourceName());
                row.put("sourcePath", summary.getSourcePath());
                row.put("sourceUri", summary.getSourceUri());
                row.put("chunkCount", Integer.valueOf(summary.getChunkCount()));
                row.put("parentChunkCount", Integer.valueOf(summary.getParentChunkCount()));
                row.put("contentLength", Integer.valueOf(summary.getContentLength()));
                row.put("updatedAt", Long.valueOf(summary.getUpdatedAt()));
                row.put("metadata", summary.getMetadata());
                row.put("version", Integer.valueOf(version));
                row.put("indexStatus", status.getWireValue());
                if (snap != null && snap.getSha256() != null) {
                    row.put("sha256", snap.getSha256());
                }
                if (snap != null && snap.getErrorMessage() != null) {
                    row.put("errorMessage", snap.getErrorMessage());
                }
                out.add(row);
            }
        }
        // Also expose tracked pending / indexing / failed documents not yet in chunkStore
        for (DocumentVersionSnapshot snap : byDocId.values()) {
            if (snap == null || snap.getDocumentId() == null || emitted.containsKey(snap.getDocumentId())) {
                continue;
            }
            if (!isAllowed("read_document", rec.id, snap.getDocumentId())) {
                out.add(buildAccessDeniedSummary(rec.id, snap.getDocumentId(), snap.getVersion()));
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("dataset", rec.id);
            row.put("documentId", snap.getDocumentId());
            row.put("title", snap.getTitle());
            row.put("sourceName", snap.getSourceName());
            row.put("chunkCount", Integer.valueOf(snap.getPassages() == null ? 0 : snap.getPassages().size()));
            row.put("updatedAt", Long.valueOf(snap.getUpdatedAtEpochMs()));
            row.put("version", Integer.valueOf(snap.getVersion()));
            row.put("indexStatus", snap.getIndexStatus().getWireValue());
            if (snap.getErrorMessage() != null) {
                row.put("errorMessage", snap.getErrorMessage());
            }
            out.add(row);
        }
        return out;
    }

    public void enrichDocumentDetail(KnowledgeDatasetModels.DatasetRecord rec,
                                     String documentId,
                                     Map<String, Object> detail) {
        enforceAllowed("read_document", rec.id, documentId);
        if (detail == null || rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            return;
        }
        DocumentVersionSnapshot latest = storeFor(rec.scope).getLatestVersion(rec.id, documentId);
        int ver = latest == null || latest.getVersion() <= 0 ? 1 : latest.getVersion();
        KnowledgeIndexStatus status = latest == null || latest.getIndexStatus() == null
                ? KnowledgeIndexStatus.READY : latest.getIndexStatus();
        detail.put("version", Integer.valueOf(ver));
        detail.put("latestVersion", Integer.valueOf(ver));
        detail.put("indexStatus", status.getWireValue());
        if (latest != null && latest.getSha256() != null) {
            detail.put("sha256", latest.getSha256());
        }
    }

    public void deleteDocument(KnowledgeDatasetModels.DatasetScope scope, String datasetId, String documentId) {
        if (scope != null && scope != KnowledgeDatasetModels.DatasetScope.REMOTE) {
            storeFor(scope).deleteDocument(datasetId, documentId);
        }
    }

    public void deleteDataset(KnowledgeDatasetModels.DatasetScope scope, String datasetId) {
        if (scope != null && scope != KnowledgeDatasetModels.DatasetScope.REMOTE) {
            storeFor(scope).deleteDataset(datasetId);
        }
    }

    public static Map<String, Object> buildForbiddenPayload(KnowledgeAccessDeniedException ex) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("code", ex == null ? CODE_KNOWLEDGE_ACCESS_DENIED : ex.getCode());
        body.put("status", KnowledgeIndexStatus.ACCESS_DENIED.getWireValue());
        body.put("error", ex == null || ex.getMessage() == null ? "Knowledge access denied" : ex.getMessage());
        return body;
    }

    private static Map<String, Object> buildAccessDeniedSummary(String datasetId, String docId, int version) {
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("dataset", datasetId);
        row.put("documentId", docId);
        row.put("version", Integer.valueOf(version));
        row.put("chunkCount", Integer.valueOf(0));
        row.put("updatedAt", Long.valueOf(0L));
        row.put("indexStatus", KnowledgeIndexStatus.ACCESS_DENIED.getWireValue());
        return row;
    }

    private synchronized LocalFileDocumentVersionStore storeFor(KnowledgeDatasetModels.DatasetScope scope) {
        LocalFileDocumentVersionStore existing = storesByScope.get(scope);
        if (existing != null) {
            return existing;
        }
        KnowledgeStorageContext.ScopeStores scopeStores = storage.storesFor(scope);
        Path versionDir = scopeStores.scopeDir.resolve("versions");
        LocalFileDocumentVersionStore created = new LocalFileDocumentVersionStore(versionDir);
        storesByScope.put(scope, created);
        return created;
    }

    private static List<DocumentVersionPassage> toPassages(String documentId, List<RagChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return Collections.emptyList();
        }
        List<DocumentVersionPassage> out = new ArrayList<DocumentVersionPassage>(chunks.size());
        int idx = 0;
        for (RagChunk chunk : chunks) {
            if (chunk == null) {
                continue;
            }
            String passageId = chunk.getChunkId() != null && !chunk.getChunkId().trim().isEmpty()
                    ? chunk.getChunkId().trim()
                    : (documentId + "#c" + idx);
            out.add(DocumentVersionPassage.builder()
                    .passageId(passageId)
                    .chunkIndex(chunk.getChunkIndex() == null ? Integer.valueOf(idx) : chunk.getChunkIndex())
                    .heading(chunk.getSectionTitle())
                    .snippet(chunk.getDisplayContent() != null ? chunk.getDisplayContent() : chunk.getContent())
                    .startOffset(chunk.getCharStart())
                    .endOffset(chunk.getCharEnd())
                    .pageNumber(chunk.getPageNumber())
                    .build());
            idx++;
        }
        return out;
    }
}
