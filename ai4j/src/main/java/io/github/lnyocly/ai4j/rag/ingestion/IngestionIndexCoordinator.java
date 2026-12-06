package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.rag.ChunkRole;
import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.LexicalIndexStore;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.vector.store.VectorDeleteRequest;
import io.github.lnyocly.ai4j.vector.store.VectorRecord;
import io.github.lnyocly.ai4j.vector.store.VectorSearchRequest;
import io.github.lnyocly.ai4j.vector.store.VectorSearchResult;
import io.github.lnyocly.ai4j.vector.store.VectorStore;
import io.github.lnyocly.ai4j.vector.store.VectorUpsertRequest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Package-private coordinator for dataset-scoped media asset tracking and non-destructive
 * {@code replaceExisting} indexing with rollback across vector, lexical, chunk, and media stores.
 */
final class IngestionIndexCoordinator {

    private static final int PRIOR_VECTOR_PROBE_LIMIT = 1000;

    private IngestionIndexCoordinator() {
    }

    static Set<String> snapshotPriorAssetIds(MediaAssetStore mediaAssetStore,
                                             String dataset,
                                             String documentId) {
        if (mediaAssetStore == null || isBlank(documentId)) {
            return Collections.emptySet();
        }
        try {
            List<RagMediaRef> existing = isBlank(dataset)
                    ? mediaAssetStore.listByDocument(documentId.trim())
                    : mediaAssetStore.listByDocument(dataset.trim(), documentId.trim());
            if (existing == null || existing.isEmpty()) {
                return Collections.emptySet();
            }
            Set<String> ids = new LinkedHashSet<String>();
            for (RagMediaRef ref : existing) {
                if (ref != null && !isBlank(ref.getAssetId())) {
                    ids.add(ref.getAssetId().trim());
                }
            }
            return ids;
        } catch (Exception ignored) {
            return Collections.emptySet();
        }
    }

    static LoadedDocument attachDatasetAndDocumentIdHint(LoadedDocument loadedDocument,
                                                         String dataset,
                                                         String documentId) {
        if (loadedDocument == null) {
            return null;
        }
        String trimmedDataset = isBlank(dataset) ? null : dataset.trim();
        String trimmedDocId = isBlank(documentId) ? null : documentId.trim();
        boolean changed = false;

        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (loadedDocument.getMetadata() != null) {
            metadata.putAll(loadedDocument.getMetadata());
        }
        if (trimmedDocId != null && !metadata.containsKey(RagMetadataKeys.DOCUMENT_ID)) {
            metadata.put(RagMetadataKeys.DOCUMENT_ID, trimmedDocId);
            changed = true;
        }

        List<MediaAsset> updatedAssets = loadedDocument.getAssets();
        if (updatedAssets != null && !updatedAssets.isEmpty() && (trimmedDataset != null || trimmedDocId != null)) {
            List<MediaAsset> scoped = new ArrayList<MediaAsset>(updatedAssets.size());
            boolean assetChanged = false;
            for (MediaAsset asset : updatedAssets) {
                if (asset == null) {
                    continue;
                }
                boolean needDataset = trimmedDataset != null && isBlank(asset.getDataset());
                boolean needDoc = trimmedDocId != null && isBlank(asset.getDocumentId());
                if (needDataset || needDoc) {
                    MediaAsset.MediaAssetBuilder ab = asset.toBuilder();
                    if (needDataset) {
                        ab.dataset(trimmedDataset);
                    }
                    if (needDoc) {
                        ab.documentId(trimmedDocId);
                    }
                    scoped.add(ab.build());
                    assetChanged = true;
                } else {
                    scoped.add(asset);
                }
            }
            if (assetChanged) {
                updatedAssets = scoped;
                changed = true;
            }
        }
        if (!changed) {
            return loadedDocument;
        }
        return loadedDocument.toBuilder()
                .metadata(metadata)
                .assets(updatedAssets)
                .build();
    }

    static IndexOutcome indexWithSafeReplaceAndRollback(VectorStore vectorStore,
                                                        LexicalIndexStore lexicalIndexStore,
                                                        DocumentChunkStore documentChunkStore,
                                                        MediaAssetStore mediaAssetStore,
                                                        String dataset,
                                                        String documentId,
                                                        RagDocument document,
                                                        String normalizedContent,
                                                        boolean replaceExisting,
                                                        List<VectorRecord> records,
                                                        List<RagChunk> searchableChunks,
                                                        List<RagChunk> parentChunks,
                                                        Set<String> priorAssetIds,
                                                        Set<String> currentAssetIds) throws Exception {
        String trimmedDataset = dataset.trim();
        List<VectorRecord> safeRecords = records == null ? Collections.<VectorRecord>emptyList() : records;
        List<RagChunk> priorChunks = Collections.emptyList();
        LocalFileDocumentChunkStore.StoredDocument priorStoredDoc = null;
        Set<String> priorChunkIds = new LinkedHashSet<String>();
        List<RagChunk> priorSearchableChunks = new ArrayList<RagChunk>();
        Map<String, VectorRecord> priorVectorRecords = new LinkedHashMap<String, VectorRecord>();

        if (documentChunkStore instanceof VectorStoreDocumentChunkStore
                && !safeRecords.isEmpty()
                && safeRecords.get(0) != null && safeRecords.get(0).getVector() != null
                && !safeRecords.get(0).getVector().isEmpty()) {
            ((VectorStoreDocumentChunkStore) documentChunkStore)
                    .observeVectorDimension(safeRecords.get(0).getVector().size());
        }

        if (replaceExisting && !isBlank(documentId)) {
            if (documentChunkStore instanceof LocalFileDocumentChunkStore) {
                try {
                    priorStoredDoc = ((LocalFileDocumentChunkStore) documentChunkStore)
                            .getDocument(trimmedDataset, documentId);
                } catch (Exception ignored) {
                    // Best-effort snapshot before replacement.
                }
            }
            if (documentChunkStore != null) {
                try {
                    List<RagChunk> existing = priorStoredDoc != null && priorStoredDoc.getChunks() != null
                            ? priorStoredDoc.getChunks()
                            : documentChunkStore.listByDocument(trimmedDataset, documentId);
                    if (existing != null && !existing.isEmpty()) {
                        priorChunks = existing;
                        for (RagChunk chunk : existing) {
                            if (chunk != null && !isBlank(chunk.getChunkId())) {
                                priorChunkIds.add(chunk.getChunkId().trim());
                            }
                            if (chunk != null && chunk.getChunkRole() != ChunkRole.PARENT) {
                                priorSearchableChunks.add(chunk);
                            }
                        }
                    }
                } catch (Exception ignored) {
                    // Best-effort snapshot before replacement.
                }
            }
            if (!safeRecords.isEmpty() && safeRecords.get(0) != null && safeRecords.get(0).getVector() != null) {
                probePriorVectorRecords(vectorStore, trimmedDataset, documentId,
                        safeRecords.get(0).getVector(), priorChunkIds, priorVectorRecords);
            }
        }

        // Write new records FIRST so an upsert failure never destroys existing indexed data.
        int upsertedCount = 0;
        if (!safeRecords.isEmpty()) {
            upsertedCount = vectorStore.upsert(VectorUpsertRequest.builder()
                    .dataset(trimmedDataset)
                    .records(safeRecords)
                    .build());
        }

        boolean lexicalWritten = false;
        boolean chunkStoreDeleted = false;
        try {
            if (lexicalIndexStore != null && !searchableChunks.isEmpty()) {
                lexicalIndexStore.upsert(trimmedDataset, searchableChunks);
                lexicalWritten = true;
            }
            if (documentChunkStore != null) {
                List<RagChunk> toSave = new ArrayList<RagChunk>(parentChunks.size() + searchableChunks.size());
                toSave.addAll(parentChunks);
                toSave.addAll(searchableChunks);
                if (documentChunkStore instanceof LocalFileDocumentChunkStore && document != null && !isBlank(documentId)) {
                    LocalFileDocumentChunkStore localChunkStore = (LocalFileDocumentChunkStore) documentChunkStore;
                    if (replaceExisting) {
                        chunkStoreDeleted = true;
                        if (toSave.isEmpty()) {
                            localChunkStore.deleteByDocument(trimmedDataset, documentId);
                        } else {
                            localChunkStore.saveDocument(trimmedDataset, document, normalizedContent, toSave);
                        }
                    } else if (!toSave.isEmpty()) {
                        localChunkStore.mergeDocument(trimmedDataset, document, normalizedContent, toSave);
                    }
                } else {
                    if (replaceExisting && !isBlank(documentId)) {
                        documentChunkStore.deleteByDocument(trimmedDataset, documentId);
                        chunkStoreDeleted = true;
                    }
                    if (!toSave.isEmpty()) {
                        documentChunkStore.save(trimmedDataset, toSave);
                    }
                }
            }
        } catch (Exception writeFailure) {
            if (chunkStoreDeleted && documentChunkStore != null) {
                try {
                    if (documentChunkStore instanceof LocalFileDocumentChunkStore && priorStoredDoc != null) {
                        RagDocument restoreDoc = RagDocument.builder()
                                .documentId(priorStoredDoc.getDocumentId())
                                .title(priorStoredDoc.getTitle())
                                .sourceName(priorStoredDoc.getSourceName())
                                .sourcePath(priorStoredDoc.getSourcePath())
                                .sourceUri(priorStoredDoc.getSourceUri())
                                .metadata(priorStoredDoc.getMetadata())
                                .build();
                        ((LocalFileDocumentChunkStore) documentChunkStore).saveDocument(
                                trimmedDataset, restoreDoc, priorStoredDoc.getNormalizedContent(), priorStoredDoc.getChunks());
                    } else if (!priorChunks.isEmpty()) {
                        documentChunkStore.save(trimmedDataset, priorChunks);
                    }
                } catch (Exception ignored) {
                    // Preserve original writeFailure.
                }
            }
            rollbackVectorsAndLexical(vectorStore, lexicalIndexStore, trimmedDataset,
                    records, replaceExisting, lexicalWritten, priorChunkIds, priorVectorRecords, priorSearchableChunks);
            throw writeFailure;
        }

        int deletedCount = 0;
        List<String> postCommitWarnings = new ArrayList<String>();
        if (replaceExisting) {
            Set<String> newIds = new LinkedHashSet<String>();
            for (VectorRecord record : records) {
                if (record != null && !isBlank(record.getId())) {
                    newIds.add(record.getId().trim());
                }
            }
            for (RagChunk chunk : searchableChunks) {
                if (chunk != null && !isBlank(chunk.getChunkId())) {
                    newIds.add(chunk.getChunkId().trim());
                }
            }
            List<String> staleIds = new ArrayList<String>();
            for (String priorId : priorChunkIds) {
                if (!newIds.contains(priorId)) {
                    staleIds.add(priorId);
                }
            }
            if (!staleIds.isEmpty()) {
                try {
                    vectorStore.delete(VectorDeleteRequest.builder()
                            .dataset(trimmedDataset)
                            .ids(staleIds)
                            .build());
                } catch (Exception cleanupEx) {
                    postCommitWarnings.add("Post-commit stale vector cleanup failed: " + errorText(cleanupEx));
                }
                if (lexicalIndexStore != null) {
                    try {
                        lexicalIndexStore.deleteByIds(trimmedDataset, staleIds);
                    } catch (Exception cleanupEx) {
                        postCommitWarnings.add("Post-commit stale lexical cleanup failed: " + errorText(cleanupEx));
                    }
                }
            }
            if (mediaAssetStore != null && priorAssetIds != null && !priorAssetIds.isEmpty()) {
                List<String> staleAssets = new ArrayList<String>();
                for (String priorAsset : priorAssetIds) {
                    if (currentAssetIds == null || !currentAssetIds.contains(priorAsset)) {
                        staleAssets.add(priorAsset);
                    }
                }
                if (!staleAssets.isEmpty()) {
                    try {
                        mediaAssetStore.deleteByIds(staleAssets);
                    } catch (Exception cleanupEx) {
                        postCommitWarnings.add("Post-commit stale media cleanup failed: " + errorText(cleanupEx));
                    }
                }
            }
            deletedCount = priorChunkIds.size();
        }

        return new IndexOutcome(upsertedCount, deletedCount, postCommitWarnings);
    }

    static int cleanupEmptyReplace(VectorStore vectorStore,
                                   LexicalIndexStore lexicalIndexStore,
                                   DocumentChunkStore documentChunkStore,
                                   MediaAssetStore mediaAssetStore,
                                   String dataset,
                                   String documentId,
                                   Set<String> priorAssetIds) throws Exception {
        if (isBlank(dataset) || isBlank(documentId)) {
            return 0;
        }
        String trimmedDataset = dataset.trim();
        String trimmedDocId = documentId.trim();
        int deletedCount = 0;
        if (documentChunkStore != null) {
            try {
                List<RagChunk> existing = documentChunkStore.listByDocument(trimmedDataset, trimmedDocId);
                if (existing != null) {
                    deletedCount = existing.size();
                }
            } catch (Exception ignored) {
                // Best-effort count.
            }
        }
        boolean vectorRemoved = false;
        if (vectorStore != null) {
            vectorRemoved = vectorStore.delete(VectorDeleteRequest.builder()
                    .dataset(trimmedDataset)
                    .filter(Collections.<String, Object>singletonMap(RagMetadataKeys.DOCUMENT_ID, trimmedDocId))
                    .build());
        }
        boolean lexicalRemoved = false;
        if (lexicalIndexStore != null) {
            lexicalRemoved = lexicalIndexStore.deleteByDocument(trimmedDataset, trimmedDocId);
        }
        boolean chunkRemoved = false;
        if (documentChunkStore != null) {
            chunkRemoved = documentChunkStore.deleteByDocument(trimmedDataset, trimmedDocId);
        }
        if (mediaAssetStore != null) {
            if (priorAssetIds != null && !priorAssetIds.isEmpty()) {
                mediaAssetStore.deleteByIds(new ArrayList<String>(priorAssetIds));
            } else {
                mediaAssetStore.deleteByDocument(trimmedDataset, trimmedDocId);
            }
        }
        if (deletedCount == 0 && (vectorRemoved || lexicalRemoved || chunkRemoved)) {
            return 1;
        }
        return deletedCount;
    }

    static void cleanupMediaAssetsQuietly(MediaAssetStore mediaAssetStore, List<String> newlyPersistedAssetIds) {
        if (mediaAssetStore == null || newlyPersistedAssetIds == null || newlyPersistedAssetIds.isEmpty()) {
            return;
        }
        try {
            mediaAssetStore.deleteByIds(newlyPersistedAssetIds);
        } catch (Exception ignored) {
            // Preserve the primary ingestion failure.
        }
    }

    private static void rollbackVectorsAndLexical(VectorStore vectorStore,
                                                  LexicalIndexStore lexicalIndexStore,
                                                  String trimmedDataset,
                                                  List<VectorRecord> records,
                                                  boolean replaceExisting,
                                                  boolean lexicalWritten,
                                                  Set<String> priorChunkIds,
                                                  Map<String, VectorRecord> priorVectorRecords,
                                                  List<RagChunk> priorSearchableChunks) {
        List<String> idsToDelete = new ArrayList<String>();
        List<VectorRecord> recordsToRestore = new ArrayList<VectorRecord>();
        Set<String> seenRestoreIds = new LinkedHashSet<String>();
        if (records != null) {
            for (VectorRecord record : records) {
                if (record == null || isBlank(record.getId())) {
                    continue;
                }
                String id = record.getId().trim();
                if (!replaceExisting || !priorChunkIds.contains(id)) {
                    idsToDelete.add(id);
                } else {
                    VectorRecord prior = priorVectorRecords.get(id);
                    if (prior != null && seenRestoreIds.add(id)) {
                        recordsToRestore.add(prior);
                    } else if (prior == null) {
                        // Store did not return prior vectors; remove overwritten v2 record to avoid dirty v2 state.
                        idsToDelete.add(id);
                    }
                }
            }
        }
        if (!idsToDelete.isEmpty()) {
            try {
                vectorStore.delete(VectorDeleteRequest.builder()
                        .dataset(trimmedDataset)
                        .ids(idsToDelete)
                        .build());
            } catch (Exception ignored) {
                // Preserve original writeFailure.
            }
        }
        if (!recordsToRestore.isEmpty()) {
            try {
                vectorStore.upsert(VectorUpsertRequest.builder()
                        .dataset(trimmedDataset)
                        .records(recordsToRestore)
                        .build());
            } catch (Exception ignored) {
                // Preserve original writeFailure.
            }
        }
        if (lexicalWritten && lexicalIndexStore != null) {
            List<String> lexicalDeleteIds = computeNewIds(records, replaceExisting, priorChunkIds);
            if (!lexicalDeleteIds.isEmpty()) {
                try {
                    lexicalIndexStore.deleteByIds(trimmedDataset, lexicalDeleteIds);
                } catch (Exception ignored) {
                    // Preserve original writeFailure.
                }
            }
            if (replaceExisting && !priorSearchableChunks.isEmpty()) {
                try {
                    lexicalIndexStore.upsert(trimmedDataset, priorSearchableChunks);
                } catch (Exception ignored) {
                    // Preserve original writeFailure.
                }
            }
        }
    }

    private static void probePriorVectorRecords(VectorStore vectorStore,
                                                String dataset,
                                                String documentId,
                                                List<Float> probeVector,
                                                Set<String> targetIds,
                                                Map<String, VectorRecord> targetRecords) {
        try {
            boolean supportsFilter = vectorStore.capabilities() != null
                    && vectorStore.capabilities().isMetadataFilter();
            Map<String, Object> filter = supportsFilter
                    ? Collections.<String, Object>singletonMap(RagMetadataKeys.DOCUMENT_ID, documentId)
                    : null;
            List<VectorSearchResult> existing = vectorStore.search(VectorSearchRequest.builder()
                    .dataset(dataset)
                    .vector(probeVector)
                    .filter(filter)
                    .topK(Integer.valueOf(PRIOR_VECTOR_PROBE_LIMIT))
                    .includeMetadata(Boolean.TRUE)
                    .includeVector(Boolean.TRUE)
                    .build());
            if (existing != null) {
                for (VectorSearchResult item : existing) {
                    if (item == null || isBlank(item.getId())) {
                        continue;
                    }
                    if (!supportsFilter) {
                        Object itemDocId = item.getMetadata() == null ? null : item.getMetadata().get(RagMetadataKeys.DOCUMENT_ID);
                        if (itemDocId == null || !documentId.equals(String.valueOf(itemDocId).trim())) {
                            continue;
                        }
                    }
                    String id = item.getId().trim();
                    targetIds.add(id);
                    if (item.getVector() != null && !item.getVector().isEmpty()) {
                        Map<String, Object> metaCopy = item.getMetadata() == null
                                ? null
                                : new LinkedHashMap<String, Object>(item.getMetadata());
                        targetRecords.put(id, VectorRecord.builder()
                                .id(id)
                                .vector(new ArrayList<Float>(item.getVector()))
                                .content(item.getContent())
                                .metadata(metaCopy)
                                .build());
                    }
                }
            }
        } catch (Exception ignored) {
            // Best-effort probe before replacement.
        }
    }

    private static List<String> computeNewIds(List<VectorRecord> records,
                                              boolean replaceExisting,
                                              Set<String> priorChunkIds) {
        if (records == null || records.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> ids = new ArrayList<String>(records.size());
        for (VectorRecord record : records) {
            if (record == null || isBlank(record.getId())) {
                continue;
            }
            String id = record.getId().trim();
            if (!replaceExisting || !priorChunkIds.contains(id)) {
                ids.add(id);
            }
        }
        return ids;
    }

    private static String errorText(Exception ex) {
        if (ex == null) {
            return "unknown error";
        }
        return ex.getMessage() == null || ex.getMessage().trim().isEmpty()
                ? ex.getClass().getSimpleName()
                : ex.getMessage().trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    static final class IndexOutcome {
        final int upsertedCount;
        final int deletedCount;
        final List<String> warnings;

        IndexOutcome(int upsertedCount, int deletedCount, List<String> warnings) {
            this.upsertedCount = upsertedCount;
            this.deletedCount = deletedCount;
            this.warnings = warnings == null ? Collections.<String>emptyList() : warnings;
        }
    }
}
