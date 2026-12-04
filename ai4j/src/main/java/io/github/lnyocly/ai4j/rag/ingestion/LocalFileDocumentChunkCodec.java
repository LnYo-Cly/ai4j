package io.github.lnyocly.ai4j.rag.ingestion;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.rag.ChunkRole;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.vector.store.LocalFileStoreSupport;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Package-private file I/O, manifest maintenance, and deep-copy codec helpers for
 * {@link LocalFileDocumentChunkStore}.
 */
final class LocalFileDocumentChunkCodec {

    static final int SCHEMA_VERSION = 1;
    static final String DATASETS_DIR = "datasets";
    static final String GENERATIONS_DIR = "generations";
    static final String DOCS_DIR = "docs";
    static final String SHADOWS_DIR = ".shadows";
    static final String ACTIVE_FILE = "active.json";
    static final String MANIFEST_FILE = "manifest.json";
    static final String DOC_SUFFIX = ".json";

    private LocalFileDocumentChunkCodec() {
    }

    static Path generationDir(Path rootDir, String datasetKey, String genId) {
        return LocalFileStoreSupport.safeResolve(rootDir, DATASETS_DIR, datasetKey, GENERATIONS_DIR, genId);
    }

    static Path documentFile(Path genDir, String documentId) {
        String docKey = LocalFileStoreSupport.toDocumentKey(documentId);
        return LocalFileStoreSupport.safeResolve(genDir, DOCS_DIR, docKey + DOC_SUFFIX);
    }

    static ActiveGeneration resolveActiveGeneration(Path rootDir, String datasetKey) throws IOException {
        Path pointerFile = LocalFileStoreSupport.safeResolve(rootDir, DATASETS_DIR, datasetKey, ACTIVE_FILE);
        if (!Files.isRegularFile(pointerFile)) {
            return null;
        }
        ActivePointer pointer = readActivePointer(pointerFile);
        if (pointer == null || isBlank(pointer.getGeneration())) {
            return null;
        }
        String genId = LocalFileStoreSupport.validateSafeIdentifier("generation", pointer.getGeneration());
        Path genDir = generationDir(rootDir, datasetKey, genId);
        return Files.isDirectory(genDir) ? new ActiveGeneration(genId, genDir) : null;
    }

    static ActiveGeneration ensureActiveGeneration(Path rootDir, String datasetName, String datasetKey) throws IOException {
        ActiveGeneration existing = resolveActiveGeneration(rootDir, datasetKey);
        if (existing != null) {
            return existing;
        }
        String genId = newGenerationId();
        Path genDir = generationDir(rootDir, datasetKey, genId);
        Files.createDirectories(LocalFileStoreSupport.safeResolve(genDir, DOCS_DIR));
        writeManifest(genDir, emptyManifest(datasetName));
        writeActivePointer(rootDir, datasetKey,
                new ActivePointer(SCHEMA_VERSION, datasetName, genId, System.currentTimeMillis()));
        return new ActiveGeneration(genId, genDir);
    }

    static void writeActivePointer(Path rootDir, String datasetKey, ActivePointer pointer) throws IOException {
        Path pointerFile = LocalFileStoreSupport.safeResolve(rootDir, DATASETS_DIR, datasetKey, ACTIVE_FILE);
        LocalFileStoreSupport.atomicWriteUtf8(pointerFile, JsonCodec.toJson(pointer));
    }

    static ActivePointer readActivePointer(Path pointerFile) throws IOException {
        String json = new String(Files.readAllBytes(pointerFile), StandardCharsets.UTF_8);
        if (json.trim().isEmpty()) {
            return null;
        }
        try {
            return JsonCodec.fromJson(json, ActivePointer.class);
        } catch (RuntimeException e) {
            throw new IOException("Corrupted active pointer JSON: " + pointerFile, e);
        }
    }

    static GenerationManifest readManifest(Path genDir, String datasetName) throws IOException {
        Path manifestFile = LocalFileStoreSupport.safeResolve(genDir, MANIFEST_FILE);
        if (!Files.isRegularFile(manifestFile)) {
            return emptyManifest(datasetName);
        }
        return readManifestStrict(genDir, datasetName);
    }

    static GenerationManifest readManifestStrict(Path genDir, String datasetName) throws IOException {
        Path manifestFile = LocalFileStoreSupport.safeResolve(genDir, MANIFEST_FILE);
        if (!Files.isRegularFile(manifestFile)) {
            throw new IOException("Missing chunk store manifest: " + manifestFile);
        }
        String json = new String(Files.readAllBytes(manifestFile), StandardCharsets.UTF_8);
        GenerationManifest parsed;
        try {
            parsed = JsonCodec.fromJson(json, GenerationManifest.class);
        } catch (RuntimeException e) {
            throw new IOException("Corrupted chunk store manifest JSON: " + manifestFile, e);
        }
        if (parsed == null) {
            throw new IOException("Empty chunk store manifest: " + manifestFile);
        }
        if (parsed.getDocuments() == null) {
            parsed.setDocuments(new LinkedHashMap<String, LocalFileDocumentChunkStore.DocumentSummary>());
        }
        if (parsed.getChunkToDocument() == null) {
            parsed.setChunkToDocument(new LinkedHashMap<String, String>());
        }
        if (parsed.getDataset() == null) {
            parsed.setDataset(datasetName);
        }
        return parsed;
    }

    static void writeManifest(Path genDir, GenerationManifest manifest) throws IOException {
        Path manifestFile = LocalFileStoreSupport.safeResolve(genDir, MANIFEST_FILE);
        LocalFileStoreSupport.atomicWriteUtf8(manifestFile, JsonCodec.toJson(manifest));
    }

    static LocalFileDocumentChunkStore.StoredDocument readDocumentFile(Path genDir, String docId) throws IOException {
        Path docFile = documentFile(genDir, docId);
        if (!Files.isRegularFile(docFile)) {
            return null;
        }
        return readDocumentFileStrict(genDir, docId);
    }

    static LocalFileDocumentChunkStore.StoredDocument readDocumentFileStrict(Path genDir, String docId) throws IOException {
        Path docFile = documentFile(genDir, docId);
        if (!Files.isRegularFile(docFile)) {
            throw new IOException("Missing document chunk file for documentId '" + docId + "'");
        }
        String json = new String(Files.readAllBytes(docFile), StandardCharsets.UTF_8);
        try {
            LocalFileDocumentChunkStore.StoredDocument doc =
                    JsonCodec.fromJson(json, LocalFileDocumentChunkStore.StoredDocument.class);
            if (doc == null) {
                throw new IOException("Empty document chunk file: " + docFile);
            }
            if (doc.getChunks() == null) {
                doc.setChunks(Collections.<RagChunk>emptyList());
            }
            return doc;
        } catch (RuntimeException e) {
            throw new IOException("Corrupted document chunk JSON: " + docFile, e);
        }
    }

    static void writeDocumentFile(Path genDir,
                                  String docId,
                                  LocalFileDocumentChunkStore.StoredDocument document) throws IOException {
        Path docFile = documentFile(genDir, docId);
        LocalFileStoreSupport.atomicWriteUtf8(docFile, JsonCodec.toJson(document));
    }

    static void updateManifestForDocument(GenerationManifest manifest,
                                          String docId,
                                          LocalFileDocumentChunkStore.StoredDocument previous,
                                          LocalFileDocumentChunkStore.StoredDocument updated) {
        removeDocumentChunksFromManifest(manifest, docId, previous);
        int parentCount = 0;
        List<RagChunk> chunks = updated.getChunks();
        if (chunks != null) {
            for (RagChunk chunk : chunks) {
                if (chunk == null || isBlank(chunk.getChunkId())) {
                    continue;
                }
                manifest.getChunkToDocument().put(chunk.getChunkId().trim(), docId);
                if (chunk.getChunkRole() == ChunkRole.PARENT) {
                    parentCount++;
                }
            }
        }
        LocalFileDocumentChunkStore.DocumentSummary summary = LocalFileDocumentChunkStore.DocumentSummary.builder()
                .dataset(updated.getDataset())
                .documentId(docId)
                .title(updated.getTitle())
                .sourceName(updated.getSourceName())
                .sourcePath(updated.getSourcePath())
                .sourceUri(updated.getSourceUri())
                .chunkCount(chunks == null ? 0 : chunks.size())
                .parentChunkCount(parentCount)
                .contentLength(updated.getNormalizedContent() == null ? 0 : updated.getNormalizedContent().length())
                .updatedAt(updated.getUpdatedAt())
                .metadata(updated.getMetadata() == null ? null : new LinkedHashMap<String, Object>(updated.getMetadata()))
                .build();
        manifest.getDocuments().put(docId, summary);
    }

    static void removeDocumentChunksFromManifest(GenerationManifest manifest,
                                                 String docId,
                                                 LocalFileDocumentChunkStore.StoredDocument previous) {
        if (previous != null && previous.getChunks() != null) {
            for (RagChunk chunk : previous.getChunks()) {
                if (chunk != null && !isBlank(chunk.getChunkId())) {
                    manifest.getChunkToDocument().remove(chunk.getChunkId().trim());
                }
            }
        }
        List<String> stale = new ArrayList<String>();
        for (Map.Entry<String, String> entry : manifest.getChunkToDocument().entrySet()) {
            if (docId.equals(entry.getValue())) {
                stale.add(entry.getKey());
            }
        }
        for (String key : stale) {
            manifest.getChunkToDocument().remove(key);
        }
    }

    static LocalFileDocumentChunkStore.StoredDocument buildReplacedDocument(
            String datasetName,
            String docId,
            RagDocument document,
            String normalizedContent,
            List<RagChunk> orderedChunks) {
        Map<String, Object> metadata = (document == null || document.getMetadata() == null)
                ? null
                : new LinkedHashMap<String, Object>(document.getMetadata());
        return LocalFileDocumentChunkStore.StoredDocument.builder()
                .dataset(datasetName)
                .documentId(docId)
                .title(trimToNull(document == null ? null : document.getTitle()))
                .sourceName(trimToNull(document == null ? null : document.getSourceName()))
                .sourcePath(trimToNull(document == null ? null : document.getSourcePath()))
                .sourceUri(trimToNull(document == null ? null : document.getSourceUri()))
                .normalizedContent(normalizedContent)
                .metadata(metadata)
                .updatedAt(System.currentTimeMillis())
                .chunks(orderedChunks)
                .build();
    }

    static LocalFileDocumentChunkStore.StoredDocument buildUpdatedDocument(
            String datasetName,
            String docId,
            LocalFileDocumentChunkStore.StoredDocument existing,
            RagDocument document,
            String normalizedContent,
            List<RagChunk> orderedChunks) {
        String title = firstNonBlank(
                document == null ? null : document.getTitle(),
                existing == null ? null : existing.getTitle(),
                inferFromChunks(orderedChunks, RagMetadataKeys.SOURCE_NAME));
        String sourceName = firstNonBlank(
                document == null ? null : document.getSourceName(),
                existing == null ? null : existing.getSourceName(),
                inferFromChunks(orderedChunks, RagMetadataKeys.SOURCE_NAME));
        String sourcePath = firstNonBlank(
                document == null ? null : document.getSourcePath(),
                existing == null ? null : existing.getSourcePath(),
                inferFromChunks(orderedChunks, RagMetadataKeys.SOURCE_PATH));
        String sourceUri = firstNonBlank(
                document == null ? null : document.getSourceUri(),
                existing == null ? null : existing.getSourceUri(),
                inferFromChunks(orderedChunks, RagMetadataKeys.SOURCE_URI));
        String content = normalizedContent != null
                ? normalizedContent
                : (existing == null ? null : existing.getNormalizedContent());

        Map<String, Object> metadata = null;
        if (existing != null && existing.getMetadata() != null) {
            metadata = new LinkedHashMap<String, Object>(existing.getMetadata());
        }
        if (document != null && document.getMetadata() != null) {
            if (metadata == null) {
                metadata = new LinkedHashMap<String, Object>();
            }
            metadata.putAll(document.getMetadata());
        }

        return LocalFileDocumentChunkStore.StoredDocument.builder()
                .dataset(datasetName)
                .documentId(docId)
                .title(title)
                .sourceName(sourceName)
                .sourcePath(sourcePath)
                .sourceUri(sourceUri)
                .normalizedContent(content)
                .metadata(metadata)
                .updatedAt(System.currentTimeMillis())
                .chunks(orderedChunks)
                .build();
    }

    static RagChunk normalizeChunkForStorage(RagChunk chunk, String docId) {
        RagChunk copy = InMemoryDocumentChunkStore.copyChunk(chunk);
        copy.setChunkId(copy.getChunkId().trim());
        if (isBlank(copy.getDocumentId())) {
            copy.setDocumentId(docId);
        }
        return copy;
    }

    static String resolveDocumentId(RagChunk chunk) {
        if (!isBlank(chunk.getDocumentId())) {
            return chunk.getDocumentId().trim();
        }
        if (chunk.getMetadata() != null) {
            Object metaDoc = chunk.getMetadata().get(RagMetadataKeys.DOCUMENT_ID);
            if (metaDoc != null && !isBlank(String.valueOf(metaDoc))) {
                return String.valueOf(metaDoc).trim();
            }
        }
        throw new IllegalArgumentException("Chunk '" + chunk.getChunkId() + "' is missing documentId");
    }

    static GenerationManifest emptyManifest(String datasetName) {
        return GenerationManifest.builder()
                .schemaVersion(SCHEMA_VERSION)
                .dataset(datasetName)
                .documents(new LinkedHashMap<String, LocalFileDocumentChunkStore.DocumentSummary>())
                .chunkToDocument(new LinkedHashMap<String, String>())
                .build();
    }

    static LocalFileDocumentChunkStore.StoredDocument copyStoredDocument(
            LocalFileDocumentChunkStore.StoredDocument source) {
        if (source == null) {
            return null;
        }
        List<RagChunk> chunks = new ArrayList<RagChunk>();
        if (source.getChunks() != null) {
            for (RagChunk chunk : source.getChunks()) {
                if (chunk != null) {
                    chunks.add(InMemoryDocumentChunkStore.copyChunk(chunk));
                }
            }
        }
        InMemoryDocumentChunkStore.sortChunks(chunks);
        return LocalFileDocumentChunkStore.StoredDocument.builder()
                .dataset(source.getDataset())
                .documentId(source.getDocumentId())
                .title(source.getTitle())
                .sourceName(source.getSourceName())
                .sourcePath(source.getSourcePath())
                .sourceUri(source.getSourceUri())
                .normalizedContent(source.getNormalizedContent())
                .metadata(source.getMetadata() == null ? null : new LinkedHashMap<String, Object>(source.getMetadata()))
                .updatedAt(source.getUpdatedAt())
                .chunks(chunks)
                .build();
    }

    static LocalFileDocumentChunkStore.DocumentSummary copySummary(
            LocalFileDocumentChunkStore.DocumentSummary source) {
        return LocalFileDocumentChunkStore.DocumentSummary.builder()
                .dataset(source.getDataset())
                .documentId(source.getDocumentId())
                .title(source.getTitle())
                .sourceName(source.getSourceName())
                .sourcePath(source.getSourcePath())
                .sourceUri(source.getSourceUri())
                .chunkCount(source.getChunkCount())
                .parentChunkCount(source.getParentChunkCount())
                .contentLength(source.getContentLength())
                .updatedAt(source.getUpdatedAt())
                .metadata(source.getMetadata() == null ? null : new LinkedHashMap<String, Object>(source.getMetadata()))
                .build();
    }

    static String newGenerationId() {
        return "gen_" + UUID.randomUUID().toString().replace("-", "");
    }

    static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String inferFromChunks(List<RagChunk> chunks, String key) {
        if (chunks == null) {
            return null;
        }
        for (RagChunk chunk : chunks) {
            if (chunk != null && chunk.getMetadata() != null) {
                Object value = chunk.getMetadata().get(key);
                if (value != null && !isBlank(String.valueOf(value))) {
                    return String.valueOf(value).trim();
                }
            }
        }
        return null;
    }

    private static String trimToNull(String value) {
        return isBlank(value) ? null : value.trim();
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (!isBlank(value)) {
                return value.trim();
            }
        }
        return null;
    }

    static final class ActiveGeneration {
        final String generationId;
        final Path genDir;

        ActiveGeneration(String generationId, Path genDir) {
            this.generationId = generationId;
            this.genDir = genDir;
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    static class ActivePointer {
        private int schemaVersion;
        private String dataset;
        private String generation;
        private long updatedAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    static class GenerationManifest {
        private int schemaVersion;
        private String dataset;
        private Map<String, LocalFileDocumentChunkStore.DocumentSummary> documents;
        private Map<String, String> chunkToDocument;
    }
}
