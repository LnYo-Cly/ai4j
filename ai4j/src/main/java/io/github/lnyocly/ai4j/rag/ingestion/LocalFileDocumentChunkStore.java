package io.github.lnyocly.ai4j.rag.ingestion;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.vector.store.LocalFileStoreSupport;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Zero-dependency, pure Java 8 local file-backed {@link DocumentChunkStore}.
 *
 * <p>Persists document metadata, normalized full source text, and ordered parent/child chunks
 * (including deterministic {@code startOffset}/{@code endOffset} character bounds) per dataset.
 * Uses Windows-safe atomic file writes and generation-pointer swaps so shadow reindex failures
 * never corrupt live data.</p>
 */
public class LocalFileDocumentChunkStore implements DocumentChunkStore {

    private final Path rootDir;
    private final ConcurrentHashMap<String, ReentrantReadWriteLock> locks =
            new ConcurrentHashMap<String, ReentrantReadWriteLock>();

    public LocalFileDocumentChunkStore(Path rootDir) {
        if (rootDir == null) {
            throw new IllegalArgumentException("rootDir is required");
        }
        this.rootDir = rootDir.toAbsolutePath().normalize();
    }

    public LocalFileDocumentChunkStore(File rootDir) {
        this(rootDir == null ? null : rootDir.toPath());
    }

    public Path getRootDir() {
        return rootDir;
    }

    @Override
    public void save(String dataset, List<RagChunk> chunks) throws IOException {
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        if (chunks == null || chunks.isEmpty()) {
            return;
        }
        Map<String, List<RagChunk>> grouped = new LinkedHashMap<String, List<RagChunk>>();
        for (RagChunk chunk : chunks) {
            if (chunk == null || LocalFileDocumentChunkCodec.isBlank(chunk.getChunkId())) {
                continue;
            }
            String docId = LocalFileDocumentChunkCodec.resolveDocumentId(chunk);
            LocalFileStoreSupport.validateSafeIdentifier("documentId", docId);
            List<RagChunk> list = grouped.get(docId);
            if (list == null) {
                list = new ArrayList<RagChunk>();
                grouped.put(docId, list);
            }
            list.add(InMemoryDocumentChunkStore.copyChunk(chunk));
        }
        if (grouped.isEmpty()) {
            return;
        }

        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.writeLock().lock();
        try {
            LocalFileDocumentChunkCodec.ActiveGeneration gen =
                    LocalFileDocumentChunkCodec.ensureActiveGeneration(rootDir, datasetName, datasetKey);
            LocalFileDocumentChunkCodec.GenerationManifest manifest =
                    LocalFileDocumentChunkCodec.readManifest(gen.genDir, datasetName);

            for (Map.Entry<String, List<RagChunk>> entry : grouped.entrySet()) {
                String docId = entry.getKey();
                StoredDocument existing = LocalFileDocumentChunkCodec.readDocumentFile(gen.genDir, docId);
                LinkedHashMap<String, RagChunk> mergedById = new LinkedHashMap<String, RagChunk>();
                if (existing != null && existing.getChunks() != null) {
                    for (RagChunk oldChunk : existing.getChunks()) {
                        if (oldChunk != null && !LocalFileDocumentChunkCodec.isBlank(oldChunk.getChunkId())) {
                            mergedById.put(oldChunk.getChunkId().trim(), oldChunk);
                        }
                    }
                }
                for (RagChunk chunk : entry.getValue()) {
                    RagChunk prepared = LocalFileDocumentChunkCodec.normalizeChunkForStorage(chunk, docId);
                    mergedById.put(prepared.getChunkId(), prepared);
                }
                List<RagChunk> ordered = new ArrayList<RagChunk>(mergedById.values());
                InMemoryDocumentChunkStore.sortChunks(ordered);
                ChunkOffsetLocator.locateAll(ordered, existing == null ? null : existing.getNormalizedContent());

                StoredDocument updated = LocalFileDocumentChunkCodec.buildUpdatedDocument(
                        datasetName, docId, existing, null, null, ordered);
                LocalFileDocumentChunkCodec.writeDocumentFile(gen.genDir, docId, updated);
                LocalFileDocumentChunkCodec.updateManifestForDocument(manifest, docId, existing, updated);
            }

            LocalFileDocumentChunkCodec.writeManifest(gen.genDir, manifest);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Persists a document's metadata, normalized source text, and complete ordered chunk list
     * (fully replacing any previous document fields and chunks for the same {@code documentId})
     * atomically without leaking stale metadata from the previous version.
     */
    public void saveDocument(String dataset,
                             RagDocument document,
                             String normalizedContent,
                             List<RagChunk> chunks) throws IOException {
        if (document == null || LocalFileDocumentChunkCodec.isBlank(document.getDocumentId())) {
            throw new IllegalArgumentException("document with non-blank documentId is required");
        }
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        String docId = LocalFileStoreSupport.validateSafeIdentifier("documentId", document.getDocumentId());
        List<RagChunk> copied = new ArrayList<RagChunk>();
        if (chunks != null) {
            for (RagChunk chunk : chunks) {
                if (chunk != null && !LocalFileDocumentChunkCodec.isBlank(chunk.getChunkId())) {
                    copied.add(LocalFileDocumentChunkCodec.normalizeChunkForStorage(
                            InMemoryDocumentChunkStore.copyChunk(chunk), docId));
                }
            }
        }
        InMemoryDocumentChunkStore.sortChunks(copied);
        ChunkOffsetLocator.locateAll(copied, normalizedContent);

        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.writeLock().lock();
        try {
            LocalFileDocumentChunkCodec.ActiveGeneration gen =
                    LocalFileDocumentChunkCodec.ensureActiveGeneration(rootDir, datasetName, datasetKey);
            LocalFileDocumentChunkCodec.GenerationManifest manifest =
                    LocalFileDocumentChunkCodec.readManifest(gen.genDir, datasetName);
            StoredDocument existing = LocalFileDocumentChunkCodec.readDocumentFile(gen.genDir, docId);
            StoredDocument updated = LocalFileDocumentChunkCodec.buildReplacedDocument(
                    datasetName, docId, document, normalizedContent, copied);
            LocalFileDocumentChunkCodec.writeDocumentFile(gen.genDir, docId, updated);
            LocalFileDocumentChunkCodec.updateManifestForDocument(manifest, docId, existing, updated);
            LocalFileDocumentChunkCodec.writeManifest(gen.genDir, manifest);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Non-destructively merges {@code chunks} (and document metadata / normalized content) into
     * any existing stored document for {@code document.getDocumentId()}, preserving previously
     * persisted chunks whose IDs are not overwritten.
     */
    public void mergeDocument(String dataset,
                              RagDocument document,
                              String normalizedContent,
                              List<RagChunk> chunks) throws IOException {
        if (document == null || LocalFileDocumentChunkCodec.isBlank(document.getDocumentId())) {
            throw new IllegalArgumentException("document with non-blank documentId is required");
        }
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        String docId = LocalFileStoreSupport.validateSafeIdentifier("documentId", document.getDocumentId());
        List<RagChunk> incoming = new ArrayList<RagChunk>();
        if (chunks != null) {
            for (RagChunk chunk : chunks) {
                if (chunk != null && !LocalFileDocumentChunkCodec.isBlank(chunk.getChunkId())) {
                    incoming.add(LocalFileDocumentChunkCodec.normalizeChunkForStorage(
                            InMemoryDocumentChunkStore.copyChunk(chunk), docId));
                }
            }
        }

        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.writeLock().lock();
        try {
            LocalFileDocumentChunkCodec.ActiveGeneration gen =
                    LocalFileDocumentChunkCodec.ensureActiveGeneration(rootDir, datasetName, datasetKey);
            LocalFileDocumentChunkCodec.GenerationManifest manifest =
                    LocalFileDocumentChunkCodec.readManifest(gen.genDir, datasetName);
            StoredDocument existing = LocalFileDocumentChunkCodec.readDocumentFile(gen.genDir, docId);
            LinkedHashMap<String, RagChunk> mergedById = new LinkedHashMap<String, RagChunk>();
            if (existing != null && existing.getChunks() != null) {
                for (RagChunk oldChunk : existing.getChunks()) {
                    if (oldChunk != null && !LocalFileDocumentChunkCodec.isBlank(oldChunk.getChunkId())) {
                        mergedById.put(oldChunk.getChunkId().trim(), oldChunk);
                    }
                }
            }
            for (RagChunk chunk : incoming) {
                mergedById.put(chunk.getChunkId(), chunk);
            }
            List<RagChunk> ordered = new ArrayList<RagChunk>(mergedById.values());
            InMemoryDocumentChunkStore.sortChunks(ordered);
            String effectiveContent = normalizedContent != null
                    ? normalizedContent
                    : (existing == null ? null : existing.getNormalizedContent());
            ChunkOffsetLocator.locateAll(ordered, effectiveContent);

            StoredDocument updated = existing == null
                    ? LocalFileDocumentChunkCodec.buildReplacedDocument(
                            datasetName, docId, document, effectiveContent, ordered)
                    : LocalFileDocumentChunkCodec.buildUpdatedDocument(
                            datasetName, docId, existing, document, effectiveContent, ordered);
            LocalFileDocumentChunkCodec.writeDocumentFile(gen.genDir, docId, updated);
            LocalFileDocumentChunkCodec.updateManifestForDocument(manifest, docId, existing, updated);
            LocalFileDocumentChunkCodec.writeManifest(gen.genDir, manifest);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Reads a persisted document including metadata, normalized source text, and ordered chunks.
     */
    public StoredDocument getDocument(String dataset, String documentId) throws IOException {
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        if (LocalFileDocumentChunkCodec.isBlank(documentId)) {
            return null;
        }
        String docId = LocalFileStoreSupport.validateSafeIdentifier("documentId", documentId);
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.readLock().lock();
        try {
            LocalFileDocumentChunkCodec.ActiveGeneration gen =
                    LocalFileDocumentChunkCodec.resolveActiveGeneration(rootDir, datasetKey);
            if (gen == null) {
                return null;
            }
            return LocalFileDocumentChunkCodec.copyStoredDocument(
                    LocalFileDocumentChunkCodec.readDocumentFile(gen.genDir, docId));
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Lists lightweight summaries for all documents persisted in {@code dataset}.
     */
    public List<DocumentSummary> listDocuments(String dataset) throws IOException {
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.readLock().lock();
        try {
            LocalFileDocumentChunkCodec.ActiveGeneration gen =
                    LocalFileDocumentChunkCodec.resolveActiveGeneration(rootDir, datasetKey);
            if (gen == null) {
                return Collections.emptyList();
            }
            LocalFileDocumentChunkCodec.GenerationManifest manifest =
                    LocalFileDocumentChunkCodec.readManifest(gen.genDir, datasetName);
            if (manifest.getDocuments() == null || manifest.getDocuments().isEmpty()) {
                return Collections.emptyList();
            }
            List<DocumentSummary> result = new ArrayList<DocumentSummary>(manifest.getDocuments().size());
            for (DocumentSummary summary : manifest.getDocuments().values()) {
                if (summary != null) {
                    result.add(LocalFileDocumentChunkCodec.copySummary(summary));
                }
            }
            Collections.sort(result, new Comparator<DocumentSummary>() {
                @Override
                public int compare(DocumentSummary a, DocumentSummary b) {
                    String ia = a == null || a.getDocumentId() == null ? "" : a.getDocumentId();
                    String ib = b == null || b.getDocumentId() == null ? "" : b.getDocumentId();
                    return ia.compareTo(ib);
                }
            });
            return result;
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public RagChunk getById(String dataset, String chunkId) throws IOException {
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        if (LocalFileDocumentChunkCodec.isBlank(chunkId)) {
            return null;
        }
        String targetChunkId = chunkId.trim();
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.readLock().lock();
        try {
            LocalFileDocumentChunkCodec.ActiveGeneration gen =
                    LocalFileDocumentChunkCodec.resolveActiveGeneration(rootDir, datasetKey);
            if (gen == null) {
                return null;
            }
            LocalFileDocumentChunkCodec.GenerationManifest manifest =
                    LocalFileDocumentChunkCodec.readManifest(gen.genDir, datasetName);
            String docId = manifest.getChunkToDocument().get(targetChunkId);
            if (LocalFileDocumentChunkCodec.isBlank(docId)) {
                return null;
            }
            StoredDocument doc = LocalFileDocumentChunkCodec.readDocumentFile(gen.genDir, docId);
            if (doc == null || doc.getChunks() == null) {
                return null;
            }
            for (RagChunk chunk : doc.getChunks()) {
                if (chunk != null && targetChunkId.equals(chunk.getChunkId())) {
                    return InMemoryDocumentChunkStore.copyChunk(chunk);
                }
            }
            return null;
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public List<RagChunk> getByIds(String dataset, List<String> chunkIds) throws IOException {
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        if (chunkIds == null || chunkIds.isEmpty()) {
            return Collections.emptyList();
        }
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.readLock().lock();
        try {
            LocalFileDocumentChunkCodec.ActiveGeneration gen =
                    LocalFileDocumentChunkCodec.resolveActiveGeneration(rootDir, datasetKey);
            if (gen == null) {
                return Collections.emptyList();
            }
            LocalFileDocumentChunkCodec.GenerationManifest manifest =
                    LocalFileDocumentChunkCodec.readManifest(gen.genDir, datasetName);
            Map<String, Map<String, RagChunk>> loadedDocs = new HashMap<String, Map<String, RagChunk>>();
            List<RagChunk> results = new ArrayList<RagChunk>(chunkIds.size());
            Set<String> seen = new LinkedHashSet<String>();
            for (String rawId : chunkIds) {
                if (LocalFileDocumentChunkCodec.isBlank(rawId)) {
                    continue;
                }
                String key = rawId.trim();
                if (!seen.add(key)) {
                    continue;
                }
                String docId = manifest.getChunkToDocument().get(key);
                if (LocalFileDocumentChunkCodec.isBlank(docId)) {
                    continue;
                }
                Map<String, RagChunk> docChunks = loadedDocs.get(docId);
                if (docChunks == null) {
                    docChunks = new HashMap<String, RagChunk>();
                    StoredDocument doc = LocalFileDocumentChunkCodec.readDocumentFile(gen.genDir, docId);
                    if (doc != null && doc.getChunks() != null) {
                        for (RagChunk chunk : doc.getChunks()) {
                            if (chunk != null && !LocalFileDocumentChunkCodec.isBlank(chunk.getChunkId())) {
                                docChunks.put(chunk.getChunkId().trim(), chunk);
                            }
                        }
                    }
                    loadedDocs.put(docId, docChunks);
                }
                RagChunk found = docChunks.get(key);
                if (found != null) {
                    results.add(InMemoryDocumentChunkStore.copyChunk(found));
                }
            }
            return results;
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public List<RagChunk> listByDocument(String dataset, String documentId) throws IOException {
        StoredDocument doc = getDocument(dataset, documentId);
        if (doc == null || doc.getChunks() == null || doc.getChunks().isEmpty()) {
            return Collections.emptyList();
        }
        return doc.getChunks();
    }

    @Override
    public List<RagChunk> listByDocumentAndPage(String dataset, String documentId, int pageNumber) throws IOException {
        List<RagChunk> docChunks = listByDocument(dataset, documentId);
        if (docChunks.isEmpty()) {
            return Collections.emptyList();
        }
        List<RagChunk> matched = new ArrayList<RagChunk>();
        for (RagChunk chunk : docChunks) {
            if (InMemoryDocumentChunkStore.matchesPage(chunk, pageNumber)) {
                matched.add(chunk);
            }
        }
        return matched;
    }

    @Override
    public List<RagChunk> listByDocumentAndSection(String dataset, String documentId, String sectionTitle) throws IOException {
        if (LocalFileDocumentChunkCodec.isBlank(sectionTitle)) {
            LocalFileStoreSupport.normalizeDataset(dataset);
            if (!LocalFileDocumentChunkCodec.isBlank(documentId)) {
                LocalFileStoreSupport.validateSafeIdentifier("documentId", documentId);
            }
            return Collections.emptyList();
        }
        List<RagChunk> docChunks = listByDocument(dataset, documentId);
        if (docChunks.isEmpty()) {
            return Collections.emptyList();
        }
        String target = sectionTitle.trim().toLowerCase(Locale.ROOT);
        List<RagChunk> matched = new ArrayList<RagChunk>();
        for (RagChunk chunk : docChunks) {
            if (InMemoryDocumentChunkStore.matchesSection(chunk, target)) {
                matched.add(chunk);
            }
        }
        return matched;
    }

    @Override
    public boolean deleteByDocument(String dataset, String documentId) throws IOException {
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        if (LocalFileDocumentChunkCodec.isBlank(documentId)) {
            return false;
        }
        String docId = LocalFileStoreSupport.validateSafeIdentifier("documentId", documentId);
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.writeLock().lock();
        try {
            LocalFileDocumentChunkCodec.ActiveGeneration gen =
                    LocalFileDocumentChunkCodec.resolveActiveGeneration(rootDir, datasetKey);
            if (gen == null) {
                return false;
            }
            LocalFileDocumentChunkCodec.GenerationManifest manifest =
                    LocalFileDocumentChunkCodec.readManifest(gen.genDir, datasetName);
            StoredDocument existing = LocalFileDocumentChunkCodec.readDocumentFile(gen.genDir, docId);
            boolean existed = manifest.getDocuments().remove(docId) != null || existing != null;
            if (!existed) {
                return false;
            }
            LocalFileDocumentChunkCodec.removeDocumentChunksFromManifest(manifest, docId, existing);
            LocalFileDocumentChunkCodec.writeManifest(gen.genDir, manifest);
            Files.deleteIfExists(LocalFileDocumentChunkCodec.documentFile(gen.genDir, docId));
            return true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Atomically clears all documents in {@code dataset} by switching to a fresh empty generation.
     */
    public boolean deleteDataset(String dataset) throws IOException {
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.writeLock().lock();
        try {
            LocalFileDocumentChunkCodec.ActiveGeneration previous =
                    LocalFileDocumentChunkCodec.resolveActiveGeneration(rootDir, datasetKey);
            boolean hadDocs = false;
            if (previous != null) {
                LocalFileDocumentChunkCodec.GenerationManifest prevManifest =
                        LocalFileDocumentChunkCodec.readManifest(previous.genDir, datasetName);
                hadDocs = !prevManifest.getDocuments().isEmpty();
            }
            String newGenId = LocalFileDocumentChunkCodec.newGenerationId();
            Path newGenDir = LocalFileDocumentChunkCodec.generationDir(rootDir, datasetKey, newGenId);
            Files.createDirectories(LocalFileStoreSupport.safeResolve(newGenDir, LocalFileDocumentChunkCodec.DOCS_DIR));
            LocalFileDocumentChunkCodec.writeManifest(newGenDir, LocalFileDocumentChunkCodec.emptyManifest(datasetName));
            LocalFileDocumentChunkCodec.writeActivePointer(rootDir, datasetKey,
                    new LocalFileDocumentChunkCodec.ActivePointer(
                            LocalFileDocumentChunkCodec.SCHEMA_VERSION, datasetName, newGenId, System.currentTimeMillis()));
            if (previous != null) {
                LocalFileStoreSupport.deleteQuietly(previous.genDir);
            }
            return hadDocs;
        } finally {
            lock.writeLock().unlock();
        }
    }

    public List<String> listDatasets() throws IOException {
        Path datasetsRoot = LocalFileStoreSupport.safeResolve(rootDir, LocalFileDocumentChunkCodec.DATASETS_DIR);
        if (!Files.isDirectory(datasetsRoot)) {
            return Collections.emptyList();
        }
        List<String> names = new ArrayList<String>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(datasetsRoot)) {
            for (Path dsDir : stream) {
                if (!Files.isDirectory(dsDir)) {
                    continue;
                }
                Path pointerFile = dsDir.resolve(LocalFileDocumentChunkCodec.ACTIVE_FILE);
                if (!Files.isRegularFile(pointerFile)) {
                    continue;
                }
                LocalFileDocumentChunkCodec.ActivePointer pointer =
                        LocalFileDocumentChunkCodec.readActivePointer(pointerFile);
                if (pointer != null) {
                    names.add(pointer.getDataset() == null ? "" : pointer.getDataset());
                }
            }
        }
        Collections.sort(names);
        return names;
    }

    public void replaceDatasetFrom(String dataset, LocalFileDocumentChunkStore shadowStore) throws IOException {
        replaceDatasetFrom(dataset, shadowStore, dataset);
    }

    public void replaceDatasetFrom(String targetDataset,
                                   LocalFileDocumentChunkStore shadowStore,
                                   String sourceDataset) throws IOException {
        if (shadowStore == null) {
            throw new IllegalArgumentException("shadowStore is required");
        }
        replaceDatasetFrom(targetDataset, shadowStore.getRootDir(), sourceDataset);
    }

    public void replaceDatasetFrom(String dataset, Path shadowRootDir) throws IOException {
        replaceDatasetFrom(dataset, shadowRootDir, dataset);
    }

    /**
     * Atomically replaces {@code targetDataset} from {@code sourceDataset} built under
     * {@code shadowRootDir} using a generation-pointer swap. Validates every shadow manifest and
     * document file before switching {@code active.json}; any failure leaves the live dataset intact.
     */
    public void replaceDatasetFrom(String targetDataset,
                                   Path shadowRootDir,
                                   String sourceDataset) throws IOException {
        if (shadowRootDir == null || !Files.isDirectory(shadowRootDir)) {
            throw new IOException("Shadow directory does not exist: " + shadowRootDir);
        }
        String normalizedTarget = LocalFileStoreSupport.normalizeDataset(targetDataset);
        String normalizedSource = LocalFileStoreSupport.normalizeDataset(sourceDataset);
        String targetKey = LocalFileStoreSupport.toDatasetKey(normalizedTarget);
        String sourceKey = LocalFileStoreSupport.toDatasetKey(normalizedSource);

        Path shadowPointerFile = LocalFileStoreSupport.safeResolve(
                shadowRootDir, LocalFileDocumentChunkCodec.DATASETS_DIR, sourceKey, LocalFileDocumentChunkCodec.ACTIVE_FILE);
        if (!Files.isRegularFile(shadowPointerFile)) {
            throw new IOException("Shadow chunk store dataset does not exist: '" + normalizedSource + "'");
        }
        LocalFileDocumentChunkCodec.ActivePointer shadowPointer =
                LocalFileDocumentChunkCodec.readActivePointer(shadowPointerFile);
        if (shadowPointer == null || LocalFileDocumentChunkCodec.isBlank(shadowPointer.getGeneration())) {
            throw new IOException("Corrupted shadow active pointer: " + shadowPointerFile);
        }
        String shadowGenId = LocalFileStoreSupport.validateSafeIdentifier("generation", shadowPointer.getGeneration());
        Path shadowGenDir = LocalFileDocumentChunkCodec.generationDir(shadowRootDir, sourceKey, shadowGenId);
        LocalFileDocumentChunkCodec.GenerationManifest shadowManifest =
                LocalFileDocumentChunkCodec.readManifestStrict(shadowGenDir, normalizedSource);

        List<StoredDocument> validatedDocs = new ArrayList<StoredDocument>(shadowManifest.getDocuments().size());
        for (String docId : shadowManifest.getDocuments().keySet()) {
            LocalFileStoreSupport.validateSafeIdentifier("documentId", docId);
            StoredDocument doc = LocalFileDocumentChunkCodec.readDocumentFileStrict(shadowGenDir, docId);
            doc.setDataset(normalizedTarget);
            validatedDocs.add(doc);
        }

        ReentrantReadWriteLock lock = lockFor(targetKey);
        lock.writeLock().lock();
        String newGenId = LocalFileDocumentChunkCodec.newGenerationId();
        Path stagedGenDir = LocalFileDocumentChunkCodec.generationDir(rootDir, targetKey, newGenId);
        try {
            LocalFileDocumentChunkCodec.ActiveGeneration previous =
                    LocalFileDocumentChunkCodec.resolveActiveGeneration(rootDir, targetKey);
            Files.createDirectories(LocalFileStoreSupport.safeResolve(stagedGenDir, LocalFileDocumentChunkCodec.DOCS_DIR));
            LocalFileDocumentChunkCodec.GenerationManifest targetManifest =
                    LocalFileDocumentChunkCodec.emptyManifest(normalizedTarget);
            for (StoredDocument doc : validatedDocs) {
                LocalFileDocumentChunkCodec.writeDocumentFile(stagedGenDir, doc.getDocumentId(), doc);
                LocalFileDocumentChunkCodec.updateManifestForDocument(targetManifest, doc.getDocumentId(), null, doc);
            }
            LocalFileDocumentChunkCodec.writeManifest(stagedGenDir, targetManifest);
            LocalFileDocumentChunkCodec.writeActivePointer(rootDir, targetKey,
                    new LocalFileDocumentChunkCodec.ActivePointer(
                            LocalFileDocumentChunkCodec.SCHEMA_VERSION, normalizedTarget, newGenId, System.currentTimeMillis()));
            if (previous != null) {
                LocalFileStoreSupport.deleteQuietly(previous.genDir);
            }
        } catch (IOException e) {
            LocalFileStoreSupport.deleteQuietly(stagedGenDir);
            throw e;
        } catch (RuntimeException e) {
            LocalFileStoreSupport.deleteQuietly(stagedGenDir);
            throw e;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Builds a fresh shadow copy of {@code dataset} in an isolated temporary directory and atomically
     * swaps it into place only if {@code writer} completes without throwing.
     */
    public void rebuildDatasetAtomically(String dataset, ShadowDatasetWriter writer) throws Exception {
        if (writer == null) {
            throw new IllegalArgumentException("writer is required");
        }
        String normalizedDataset = LocalFileStoreSupport.normalizeDataset(dataset);
        Path shadowDir = LocalFileStoreSupport.safeResolve(
                rootDir, LocalFileDocumentChunkCodec.SHADOWS_DIR, UUID.randomUUID().toString());
        Files.createDirectories(shadowDir);
        try {
            LocalFileDocumentChunkStore shadowStore = new LocalFileDocumentChunkStore(shadowDir);
            writer.populate(shadowStore, normalizedDataset);
            String dsKey = LocalFileStoreSupport.toDatasetKey(normalizedDataset);
            Path shadowPointer = LocalFileStoreSupport.safeResolve(
                    shadowDir, LocalFileDocumentChunkCodec.DATASETS_DIR, dsKey, LocalFileDocumentChunkCodec.ACTIVE_FILE);
            if (!Files.isRegularFile(shadowPointer)) {
                shadowStore.deleteDataset(normalizedDataset);
            }
            replaceDatasetFrom(normalizedDataset, shadowStore, normalizedDataset);
        } finally {
            LocalFileStoreSupport.deleteQuietly(shadowDir);
        }
    }

    public interface ShadowDatasetWriter {
        void populate(LocalFileDocumentChunkStore shadowStore, String dataset) throws Exception;
    }

    private ReentrantReadWriteLock lockFor(String datasetKey) {
        ReentrantReadWriteLock lock = locks.get(datasetKey);
        if (lock == null) {
            lock = new ReentrantReadWriteLock();
            ReentrantReadWriteLock existing = locks.putIfAbsent(datasetKey, lock);
            if (existing != null) {
                lock = existing;
            }
        }
        return lock;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class StoredDocument {
        private String dataset;
        private String documentId;
        private String title;
        private String sourceName;
        private String sourcePath;
        private String sourceUri;
        private String normalizedContent;
        private Map<String, Object> metadata;
        private long updatedAt;
        private List<RagChunk> chunks;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DocumentSummary {
        private String dataset;
        private String documentId;
        private String title;
        private String sourceName;
        private String sourcePath;
        private String sourceUri;
        private int chunkCount;
        private int parentChunkCount;
        private int contentLength;
        private long updatedAt;
        private Map<String, Object> metadata;
    }
}
