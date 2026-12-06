package io.github.lnyocly.ai4j.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import io.github.lnyocly.ai4j.vector.store.LocalFileStoreSupport;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Zero-dependency, pure Java 8 local file-backed {@link LexicalIndexStore} with persisted BM25F
 * field-weighted scoring, CJK + camelCase/snake_case tokenization (via {@link DefaultTextTokenizer}),
 * dataset isolation, fail-closed {@link FilterEvaluator} filtering on search and delete, atomic
 * file persistence, and shadow dataset replacement.
 *
 * <p>Can operate standalone via {@link Bm25Retriever#fromStore(LexicalIndexStore)} without any
 * embedding model configured.</p>
 */
public class LocalFileLexicalIndexStore implements LexicalIndexStore {

    private static final int SCHEMA_VERSION = 1;
    private static final String DATASETS_DIR = "datasets";
    private static final String SHADOWS_DIR = ".shadows";
    private static final String DATA_FILE = "lexical.jsonl";

    private final Path rootDir;
    private final TextTokenizer tokenizer;
    private final double k1;
    private final double b;
    private final ConcurrentHashMap<String, ReentrantReadWriteLock> locks =
            new ConcurrentHashMap<String, ReentrantReadWriteLock>();
    private final ConcurrentHashMap<String, DatasetState> cache =
            new ConcurrentHashMap<String, DatasetState>();

    public LocalFileLexicalIndexStore(Path rootDir) {
        this(rootDir, new DefaultTextTokenizer(), 1.5d, 0.75d);
    }

    public LocalFileLexicalIndexStore(File rootDir) {
        this(rootDir == null ? null : rootDir.toPath(), new DefaultTextTokenizer(), 1.5d, 0.75d);
    }

    public LocalFileLexicalIndexStore(Path rootDir, TextTokenizer tokenizer) {
        this(rootDir, tokenizer, 1.5d, 0.75d);
    }

    public LocalFileLexicalIndexStore(Path rootDir, TextTokenizer tokenizer, double k1, double b) {
        if (rootDir == null) {
            throw new IllegalArgumentException("rootDir is required");
        }
        this.rootDir = rootDir.toAbsolutePath().normalize();
        this.tokenizer = tokenizer == null ? new DefaultTextTokenizer() : tokenizer;
        this.k1 = k1;
        this.b = b;
    }

    public Path getRootDir() {
        return rootDir;
    }

    @Override
    public int upsert(String dataset, List<RagChunk> chunks) throws IOException {
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        if (chunks == null || chunks.isEmpty()) {
            return 0;
        }
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.writeLock().lock();
        try {
            DatasetState current = loadStateLocked(datasetName, datasetKey);
            LinkedHashMap<String, IndexedChunk> next = new LinkedHashMap<String, IndexedChunk>(current.chunks);
            int count = 0;
            for (RagChunk chunk : chunks) {
                if (chunk == null || isBlank(chunk.getContent())) {
                    continue;
                }
                if (!isBlank(chunk.getDocumentId())) {
                    LocalFileStoreSupport.validateSafeIdentifier("documentId", chunk.getDocumentId());
                }
                String chunkId = resolveChunkId(chunk);
                RagChunk normalized = copyChunkWithDataset(chunk, chunkId, datasetName);
                next.put(chunkId, indexChunk(normalized));
                count++;
            }
            if (count == 0) {
                return 0;
            }
            DatasetState nextState = new DatasetState(datasetName, next);
            persistStateLocked(datasetKey, nextState);
            cache.put(datasetKey, nextState);
            return count;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public boolean deleteByDocument(String dataset, String documentId) throws IOException {
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        if (isBlank(documentId)) {
            return false;
        }
        String target = LocalFileStoreSupport.validateSafeIdentifier("documentId", documentId);
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.writeLock().lock();
        try {
            DatasetState current = loadStateLocked(datasetName, datasetKey);
            if (current.chunks.isEmpty()) {
                return false;
            }
            LinkedHashMap<String, IndexedChunk> remaining = new LinkedHashMap<String, IndexedChunk>(current.chunks.size());
            boolean removed = false;
            for (Map.Entry<String, IndexedChunk> entry : current.chunks.entrySet()) {
                IndexedChunk indexed = entry.getValue();
                if (indexed == null || indexed.chunk == null) {
                    continue;
                }
                String chunkDocId = RagHitSupport.firstNonBlank(
                        indexed.chunk.getDocumentId(),
                        RagHitSupport.metadataString(indexed.chunk.getMetadata(), RagMetadataKeys.DOCUMENT_ID));
                if (target.equals(chunkDocId)) {
                    removed = true;
                } else {
                    remaining.put(entry.getKey(), indexed);
                }
            }
            if (!removed) {
                return false;
            }
            DatasetState nextState = new DatasetState(datasetName, remaining);
            persistStateLocked(datasetKey, nextState);
            cache.put(datasetKey, nextState);
            return true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public boolean deleteByIds(String dataset, List<String> chunkIds) throws IOException {
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        if (chunkIds == null || chunkIds.isEmpty()) {
            return false;
        }
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.writeLock().lock();
        try {
            DatasetState current = loadStateLocked(datasetName, datasetKey);
            if (current.chunks.isEmpty()) {
                return false;
            }
            LinkedHashMap<String, IndexedChunk> remaining = new LinkedHashMap<String, IndexedChunk>(current.chunks);
            boolean removed = false;
            for (String chunkId : chunkIds) {
                if (!isBlank(chunkId) && remaining.remove(chunkId.trim()) != null) {
                    removed = true;
                }
            }
            if (!removed) {
                return false;
            }
            DatasetState nextState = new DatasetState(datasetName, remaining);
            persistStateLocked(datasetKey, nextState);
            cache.put(datasetKey, nextState);
            return true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Deletes only chunks matching the exact {@link FilterEvaluator} predicate (fail-closed on null
     * equality and empty filters).
     */
    public boolean deleteByFilter(String dataset,
                                  FilterExpression filterExpression,
                                  Map<String, Object> exactFilters) throws IOException {
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        LocalFileStoreSupport.CompiledFilter compiledFilter =
                LocalFileStoreSupport.compileFilter(filterExpression, exactFilters);
        if (!compiledFilter.isActive() || compiledFilter.isMatchNone()) {
            return false;
        }
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.writeLock().lock();
        try {
            DatasetState current = loadStateLocked(datasetName, datasetKey);
            if (current.chunks.isEmpty()) {
                return false;
            }
            LinkedHashMap<String, IndexedChunk> remaining = new LinkedHashMap<String, IndexedChunk>(current.chunks.size());
            boolean removed = false;
            for (Map.Entry<String, IndexedChunk> entry : current.chunks.entrySet()) {
                IndexedChunk indexed = entry.getValue();
                if (indexed == null || indexed.chunk == null) {
                    continue;
                }
                Map<String, Object> metadata = RagHitSupport.effectiveMetadata(indexed.chunk, datasetName);
                if (compiledFilter.matchesForTargetedOp(metadata)) {
                    removed = true;
                } else {
                    remaining.put(entry.getKey(), indexed);
                }
            }
            if (!removed) {
                return false;
            }
            DatasetState nextState = new DatasetState(datasetName, remaining);
            persistStateLocked(datasetKey, nextState);
            cache.put(datasetKey, nextState);
            return true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public boolean deleteDataset(String dataset) throws IOException {
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.writeLock().lock();
        try {
            DatasetState current = loadStateLocked(datasetName, datasetKey);
            boolean hadChunks = !current.chunks.isEmpty();
            DatasetState empty = new DatasetState(datasetName, new LinkedHashMap<String, IndexedChunk>());
            persistStateLocked(datasetKey, empty);
            cache.put(datasetKey, empty);
            return hadChunks;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public List<RagHit> search(RagQuery query) throws IOException {
        if (query == null || isBlank(query.getQuery())) {
            if (query != null) {
                LocalFileStoreSupport.normalizeDataset(query.getDataset());
            }
            return Collections.emptyList();
        }
        String datasetName = LocalFileStoreSupport.normalizeDataset(query.getDataset());
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        DatasetState state = loadStateForRead(datasetName, datasetKey);
        if (state.chunks.isEmpty()) {
            return Collections.emptyList();
        }
        LocalFileStoreSupport.CompiledFilter compiledFilter =
                LocalFileStoreSupport.compileFilter(query.getFilterExpression(), query.getFilter());
        if (compiledFilter.isMatchNone()) {
            return Collections.emptyList();
        }
        List<String> queryTerms = tokenizer.tokenize(query.getQuery());
        if (queryTerms.isEmpty()) {
            return Collections.emptyList();
        }

        List<IndexedChunk> snapshot = state.snapshot;
        Bm25FieldSupport.CorpusStats stats = state.getOrBuildCorpusStats();
        Float minLexicalScore = query.getMinLexicalScore();

        List<RagHit> hits = new ArrayList<RagHit>();
        for (IndexedChunk indexed : snapshot) {
            if (indexed == null || indexed.chunk == null) {
                continue;
            }
            Map<String, Object> metadata = RagHitSupport.effectiveMetadata(indexed.chunk, datasetName);
            if (!compiledFilter.matchesForSearch(metadata)) {
                continue;
            }
            double score = Bm25FieldSupport.score(indexed.fields, queryTerms, stats, k1, b);
            if (score <= 0.0d) {
                continue;
            }
            float floatScore = (float) score;
            if (minLexicalScore != null && floatScore < minLexicalScore.floatValue()) {
                continue;
            }
            hits.add(RagHitSupport.fromChunk(indexed.chunk, Float.valueOf(floatScore)));
        }

        Collections.sort(hits, new Comparator<RagHit>() {
            @Override
            public int compare(RagHit left, RagHit right) {
                float l = left == null || left.getScore() == null ? 0.0f : left.getScore().floatValue();
                float r = right == null || right.getScore() == null ? 0.0f : right.getScore().floatValue();
                int cmp = Float.compare(r, l);
                if (cmp != 0) {
                    return cmp;
                }
                String lId = left == null || left.getId() == null ? "" : left.getId();
                String rId = right == null || right.getId() == null ? "" : right.getId();
                return lId.compareTo(rId);
            }
        });

        int topK = query.getTopK() == null ? 5 : query.getTopK().intValue();
        int limit = topK <= 0 ? hits.size() : Math.min(topK, hits.size());
        return RagHitSupport.prepareRetrievedHits(new ArrayList<RagHit>(hits.subList(0, limit)), "bm25");
    }

    public int size(String dataset) throws IOException {
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        return loadStateForRead(datasetName, datasetKey).chunks.size();
    }

    public List<String> listDatasets() throws IOException {
        Path datasetsRoot = LocalFileStoreSupport.safeResolve(rootDir, DATASETS_DIR);
        if (!Files.isDirectory(datasetsRoot)) {
            return Collections.emptyList();
        }
        List<String> names = new ArrayList<String>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(datasetsRoot)) {
            for (Path dsDir : stream) {
                if (!Files.isDirectory(dsDir)) {
                    continue;
                }
                Path file = dsDir.resolve(DATA_FILE);
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                DatasetState state = readJsonlFile(file, "");
                names.add(state.datasetName);
            }
        }
        Collections.sort(names);
        return names;
    }

    public void replaceDatasetFrom(String dataset, LocalFileLexicalIndexStore shadowStore) throws IOException {
        replaceDatasetFrom(dataset, shadowStore, dataset);
    }

    public void replaceDatasetFrom(String targetDataset,
                                   LocalFileLexicalIndexStore shadowStore,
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
     * Atomically replaces {@code targetDataset} from {@code sourceDataset} stored under {@code shadowRootDir}.
     * Validates the shadow JSONL index fully before modifying live files or memory.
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

        Path shadowFile = LocalFileStoreSupport.safeResolve(shadowRootDir, DATASETS_DIR, sourceKey, DATA_FILE);
        if (!Files.isRegularFile(shadowFile)) {
            throw new IOException("Shadow lexical index file does not exist for dataset '" + normalizedSource + "'");
        }
        DatasetState validated = readJsonlFile(shadowFile, normalizedTarget);
        LinkedHashMap<String, IndexedChunk> reboundChunks =
                new LinkedHashMap<String, IndexedChunk>(validated.chunks.size());
        for (Map.Entry<String, IndexedChunk> entry : validated.chunks.entrySet()) {
            RagChunk copied = copyChunkWithDataset(entry.getValue().chunk, entry.getKey(), normalizedTarget);
            reboundChunks.put(entry.getKey(), indexChunk(copied));
        }
        DatasetState rebound = new DatasetState(normalizedTarget, reboundChunks);

        ReentrantReadWriteLock lock = lockFor(targetKey);
        lock.writeLock().lock();
        try {
            persistStateLocked(targetKey, rebound);
            cache.put(targetKey, rebound);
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
        Path shadowDir = LocalFileStoreSupport.safeResolve(rootDir, SHADOWS_DIR, UUID.randomUUID().toString());
        Files.createDirectories(shadowDir);
        try {
            LocalFileLexicalIndexStore shadowStore = new LocalFileLexicalIndexStore(shadowDir, tokenizer, k1, b);
            writer.populate(shadowStore, normalizedDataset);
            String dsKey = LocalFileStoreSupport.toDatasetKey(normalizedDataset);
            Path shadowFile = LocalFileStoreSupport.safeResolve(shadowDir, DATASETS_DIR, dsKey, DATA_FILE);
            if (!Files.isRegularFile(shadowFile)) {
                shadowStore.deleteDataset(normalizedDataset);
            }
            replaceDatasetFrom(normalizedDataset, shadowStore, normalizedDataset);
        } finally {
            LocalFileStoreSupport.deleteQuietly(shadowDir);
        }
    }

    public interface ShadowDatasetWriter {
        void populate(LocalFileLexicalIndexStore shadowStore, String dataset) throws Exception;
    }

    private DatasetState loadStateForRead(String datasetName, String datasetKey) throws IOException {
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.readLock().lock();
        try {
            DatasetState cached = cache.get(datasetKey);
            if (cached != null) {
                return cached;
            }
        } finally {
            lock.readLock().unlock();
        }
        lock.writeLock().lock();
        try {
            return loadStateLocked(datasetName, datasetKey);
        } finally {
            lock.writeLock().unlock();
        }
    }

    private DatasetState loadStateLocked(String datasetName, String datasetKey) throws IOException {
        DatasetState cached = cache.get(datasetKey);
        if (cached != null) {
            return cached;
        }
        Path file = datasetFile(datasetKey);
        DatasetState loaded = Files.isRegularFile(file)
                ? readJsonlFile(file, datasetName)
                : new DatasetState(datasetName, new LinkedHashMap<String, IndexedChunk>());
        cache.put(datasetKey, loaded);
        return loaded;
    }

    private void persistStateLocked(String datasetKey, DatasetState state) throws IOException {
        Path target = datasetFile(datasetKey);
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path fileName = target.getFileName();
        String baseName = fileName == null ? DATA_FILE : fileName.toString();
        Path temp = target.resolveSibling(baseName + "." + UUID.randomUUID().toString() + ".tmp");
        try {
            try (BufferedWriter writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                ObjectNode header = JsonCodec.createObjectNode();
                header.put("type", "meta");
                header.put("schemaVersion", SCHEMA_VERSION);
                header.put("dataset", state.datasetName);
                writer.write(JsonCodec.toJson(header));
                writer.newLine();
                for (IndexedChunk indexed : state.chunks.values()) {
                    if (indexed == null || indexed.chunk == null) {
                        continue;
                    }
                    ObjectNode line = JsonCodec.createObjectNode();
                    line.put("type", "chunk");
                    line.set("chunk", JsonCodec.valueToTree(indexed.chunk));
                    writer.write(JsonCodec.toJson(line));
                    writer.newLine();
                }
            }
            LocalFileStoreSupport.atomicMove(temp, target);
        } catch (IOException e) {
            LocalFileStoreSupport.deleteQuietly(temp);
            throw e;
        } catch (RuntimeException e) {
            LocalFileStoreSupport.deleteQuietly(temp);
            throw e;
        }
    }

    private DatasetState readJsonlFile(Path file, String fallbackDataset) throws IOException {
        LinkedHashMap<String, IndexedChunk> chunks = new LinkedHashMap<String, IndexedChunk>();
        String resolvedDataset = fallbackDataset == null ? "" : fallbackDataset;
        boolean sawHeader = false;
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                JsonNode node;
                try {
                    node = JsonCodec.readTree(trimmed);
                } catch (RuntimeException e) {
                    throw new IOException("Corrupted lexical index JSON at line " + lineNumber + " in " + file, e);
                }
                if (node == null || !node.isObject()) {
                    throw new IOException("Expected JSON object at line " + lineNumber + " in " + file);
                }
                JsonNode typeNode = node.get("type");
                String type = typeNode == null || typeNode.isNull() ? null : typeNode.asText();
                if ("meta".equals(type)) {
                    sawHeader = true;
                    JsonNode dsNode = node.get("dataset");
                    if (dsNode != null && !dsNode.isNull()) {
                        resolvedDataset = dsNode.asText();
                    }
                    continue;
                }
                JsonNode chunkNode = node.get("chunk");
                if (chunkNode == null || chunkNode.isNull()) {
                    throw new IOException("Missing chunk payload at line " + lineNumber + " in " + file);
                }
                RagChunk chunk;
                try {
                    chunk = JsonCodec.treeToValue(chunkNode, RagChunk.class);
                } catch (RuntimeException e) {
                    throw new IOException("Failed to deserialize chunk at line " + lineNumber + " in " + file, e);
                }
                if (chunk != null && !isBlank(chunk.getContent())) {
                    String chunkId = resolveChunkId(chunk);
                    RagChunk normalized = copyChunkWithDataset(chunk, chunkId, resolvedDataset);
                    chunks.put(chunkId, indexChunk(normalized));
                }
            }
        }
        if (!sawHeader && chunks.isEmpty()) {
            throw new IOException("Invalid or empty lexical index file without metadata header: " + file);
        }
        return new DatasetState(resolvedDataset, chunks);
    }

    private IndexedChunk indexChunk(RagChunk chunk) {
        return new IndexedChunk(chunk, Bm25FieldSupport.indexChunk(chunk, tokenizer));
    }

    private Path datasetFile(String datasetKey) {
        return LocalFileStoreSupport.safeResolve(rootDir, DATASETS_DIR, datasetKey, DATA_FILE);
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

    private static RagChunk copyChunkWithDataset(RagChunk chunk, String chunkId, String datasetName) {
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (chunk.getMetadata() != null) {
            metadata.putAll(chunk.getMetadata());
        }
        if (!datasetName.isEmpty()) {
            metadata.put(RagMetadataKeys.DATASET, datasetName);
        }
        return chunk.toBuilder()
                .chunkId(chunkId)
                .metadata(metadata)
                .build();
    }

    private static String resolveChunkId(RagChunk chunk) {
        if (!isBlank(chunk.getChunkId())) {
            return chunk.getChunkId().trim();
        }
        if (!isBlank(chunk.getDocumentId()) && chunk.getChunkIndex() != null) {
            return chunk.getDocumentId().trim() + "#" + chunk.getChunkIndex();
        }
        return UUID.randomUUID().toString();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    Bm25FieldSupport.CorpusStats cachedCorpusStats(String dataset) {
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        DatasetState state = cache.get(LocalFileStoreSupport.toDatasetKey(datasetName));
        return state == null ? null : state.corpusStats;
    }

    private static final class DatasetState {
        private final String datasetName;
        private final LinkedHashMap<String, IndexedChunk> chunks;
        private final List<IndexedChunk> snapshot;
        private volatile Bm25FieldSupport.CorpusStats corpusStats;

        private DatasetState(String datasetName, LinkedHashMap<String, IndexedChunk> chunks) {
            this.datasetName = datasetName;
            this.chunks = chunks;
            this.snapshot = Collections.unmodifiableList(new ArrayList<IndexedChunk>(chunks.values()));
        }

        private Bm25FieldSupport.CorpusStats getOrBuildCorpusStats() {
            Bm25FieldSupport.CorpusStats stats = this.corpusStats;
            if (stats != null) {
                return stats;
            }
            synchronized (this) {
                stats = this.corpusStats;
                if (stats == null) {
                    List<Bm25FieldSupport.FieldDocument> fieldDocs =
                            new ArrayList<Bm25FieldSupport.FieldDocument>(snapshot.size());
                    for (IndexedChunk indexed : snapshot) {
                        if (indexed != null && indexed.fields != null) {
                            fieldDocs.add(indexed.fields);
                        }
                    }
                    stats = Bm25FieldSupport.buildCorpusStats(fieldDocs);
                    this.corpusStats = stats;
                }
                return stats;
            }
        }
    }

    private static final class IndexedChunk {
        private final RagChunk chunk;
        private final Bm25FieldSupport.FieldDocument fields;

        private IndexedChunk(RagChunk chunk, Bm25FieldSupport.FieldDocument fields) {
            this.chunk = chunk;
            this.fields = fields;
        }
    }
}
