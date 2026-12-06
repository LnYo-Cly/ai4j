package io.github.lnyocly.ai4j.vector.store;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.lnyocly.ai4j.codec.JsonCodec;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Zero-dependency, pure Java 8 local file-backed {@link VectorStore}.
 *
 * <p>Persists each dataset in an isolated binary vector + UTF-8 JSON metadata file using
 * temp-file + atomic move replacement, enforces strict per-dataset vector dimension consistency
 * (fail-fast on conflict), evaluates full {@link FilterExpression} predicates on search and delete,
 * guards against path traversal, and supports atomic shadow dataset replacement.</p>
 */
public class LocalFileVectorStore implements VectorStore {

    private static final int MAGIC = 0x41493456; // "AI4V"
    private static final int FORMAT_VERSION = 1;
    private static final int MAX_VECTOR_DIMENSIONS = 65536;
    private static final int MAX_RECORD_COUNT = 5_000_000;
    private static final int MAX_BLOB_BYTES = 64 * 1024 * 1024;
    private static final String DATASETS_DIR = "datasets";
    private static final String SHADOWS_DIR = ".shadows";
    private static final String DATA_FILE = "vectors.bin";

    private static final TypeReference<LinkedHashMap<String, Object>> METADATA_MAP_TYPE =
            new TypeReference<LinkedHashMap<String, Object>>() {
            };

    private final Path rootDir;
    private final ConcurrentHashMap<String, ReentrantReadWriteLock> locks =
            new ConcurrentHashMap<String, ReentrantReadWriteLock>();
    private final ConcurrentHashMap<String, DatasetState> cache =
            new ConcurrentHashMap<String, DatasetState>();

    public LocalFileVectorStore(Path rootDir) {
        if (rootDir == null) {
            throw new IllegalArgumentException("rootDir is required");
        }
        this.rootDir = rootDir.toAbsolutePath().normalize();
    }

    public LocalFileVectorStore(File rootDir) {
        this(rootDir == null ? null : rootDir.toPath());
    }

    public Path getRootDir() {
        return rootDir;
    }

    @Override
    public int upsert(VectorUpsertRequest request) throws IOException {
        if (request == null || request.getRecords() == null || request.getRecords().isEmpty()) {
            if (request != null) {
                LocalFileStoreSupport.normalizeDataset(request.getDataset());
            }
            return 0;
        }
        String datasetName = LocalFileStoreSupport.normalizeDataset(request.getDataset());
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.writeLock().lock();
        try {
            DatasetState current = loadStateLocked(datasetName, datasetKey);
            int expectedDim = current.records.isEmpty() ? 0 : current.dimension;

            // Validate the full batch BEFORE mutating state or disk (fail-fast, all-or-nothing).
            List<StoredRecord> prepared = new ArrayList<StoredRecord>(request.getRecords().size());
            for (VectorRecord record : request.getRecords()) {
                if (record == null || isBlank(record.getId())) {
                    continue;
                }
                List<Float> vectorList = record.getVector();
                if (vectorList == null || vectorList.isEmpty()) {
                    throw new IllegalArgumentException(
                            "Vector must not be null or empty for record '" + record.getId() + "'");
                }
                int dim = vectorList.size();
                if (dim > MAX_VECTOR_DIMENSIONS) {
                    throw new IllegalArgumentException("Vector dimension exceeds limit: " + dim);
                }
                if (expectedDim == 0) {
                    expectedDim = dim;
                } else if (dim != expectedDim) {
                    throw new IllegalArgumentException("Vector dimension mismatch for dataset '" + datasetName
                            + "': expected " + expectedDim + ", got " + dim + " (recordId=" + record.getId() + ")");
                }
                float[] primitiveVector = toValidatedPrimitiveVector(record.getId(), vectorList);
                Map<String, Object> metadataCopy = copyMetadata(record.getMetadata());
                prepared.add(new StoredRecord(
                        record.getId().trim(),
                        primitiveVector,
                        computeNorm(primitiveVector),
                        record.getContent(),
                        metadataCopy
                ));
            }
            if (prepared.isEmpty()) {
                return 0;
            }

            LinkedHashMap<String, StoredRecord> nextRecords = new LinkedHashMap<String, StoredRecord>(current.records);
            for (StoredRecord item : prepared) {
                nextRecords.put(item.id, item);
            }
            DatasetState nextState = new DatasetState(datasetName, expectedDim, nextRecords);
            persistStateLocked(datasetKey, nextState);
            cache.put(datasetKey, nextState);
            return prepared.size();
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public List<VectorSearchResult> search(VectorSearchRequest request) throws IOException {
        if (request == null || request.getVector() == null || request.getVector().isEmpty()) {
            if (request != null) {
                LocalFileStoreSupport.normalizeDataset(request.getDataset());
            }
            return Collections.emptyList();
        }
        String datasetName = LocalFileStoreSupport.normalizeDataset(request.getDataset());
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        float[] queryVector = toValidatedPrimitiveVector("query", request.getVector());
        double queryNorm = computeNorm(queryVector);

        DatasetState state = loadStateForRead(datasetName, datasetKey);
        if (state.records.isEmpty() || state.dimension != queryVector.length) {
            return Collections.emptyList();
        }
        LocalFileStoreSupport.CompiledFilter compiledFilter =
                LocalFileStoreSupport.compileFilter(request.getFilterExpression(), request.getFilter());
        if (compiledFilter.isMatchNone()) {
            return Collections.emptyList();
        }

        boolean includeMetadata = !Boolean.FALSE.equals(request.getIncludeMetadata());
        boolean includeVector = Boolean.TRUE.equals(request.getIncludeVector());
        List<VectorSearchResult> scored = new ArrayList<VectorSearchResult>();
        for (StoredRecord record : state.records.values()) {
            if (record == null || record.vector.length != queryVector.length) {
                continue;
            }
            if (!compiledFilter.matchesForSearch(record.metadata)) {
                continue;
            }
            float score = cosine(queryVector, queryNorm, record.vector, record.norm);
            scored.add(VectorSearchResult.builder()
                    .id(record.id)
                    .score(Float.valueOf(score))
                    .content(record.content)
                    .metadata(includeMetadata ? copyMetadata(record.metadata) : null)
                    .vector(includeVector ? toFloatList(record.vector) : null)
                    .build());
        }
        Collections.sort(scored, new Comparator<VectorSearchResult>() {
            @Override
            public int compare(VectorSearchResult a, VectorSearchResult b) {
                float sa = a == null || a.getScore() == null ? Float.NEGATIVE_INFINITY : a.getScore().floatValue();
                float sb = b == null || b.getScore() == null ? Float.NEGATIVE_INFINITY : b.getScore().floatValue();
                int cmp = Float.compare(sb, sa);
                if (cmp != 0) {
                    return cmp;
                }
                String ia = a == null || a.getId() == null ? "" : a.getId();
                String ib = b == null || b.getId() == null ? "" : b.getId();
                return ia.compareTo(ib);
            }
        });
        Integer topK = request.getTopK();
        if (topK != null && topK.intValue() > 0 && scored.size() > topK.intValue()) {
            return new ArrayList<VectorSearchResult>(scored.subList(0, topK.intValue()));
        }
        return scored;
    }

    @Override
    public boolean delete(VectorDeleteRequest request) throws IOException {
        if (request == null) {
            return false;
        }
        String datasetName = LocalFileStoreSupport.normalizeDataset(request.getDataset());
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        ReentrantReadWriteLock lock = lockFor(datasetKey);
        lock.writeLock().lock();
        try {
            DatasetState current = loadStateLocked(datasetName, datasetKey);
            if (request.isDeleteAll()) {
                boolean hadRecords = !current.records.isEmpty();
                DatasetState empty = new DatasetState(datasetName, 0, new LinkedHashMap<String, StoredRecord>());
                persistStateLocked(datasetKey, empty);
                cache.put(datasetKey, empty);
                return hadRecords;
            }
            if (current.records.isEmpty()) {
                return false;
            }
            Set<String> ids = new HashSet<String>();
            if (request.getIds() != null) {
                for (String id : request.getIds()) {
                    if (!isBlank(id)) {
                        ids.add(id.trim());
                    }
                }
            }
            boolean hasIds = !ids.isEmpty();
            LocalFileStoreSupport.CompiledFilter compiledFilter =
                    LocalFileStoreSupport.compileFilter(request.getFilterExpression(), request.getFilter());
            boolean hasUsableFilter = compiledFilter.isActive() && !compiledFilter.isMatchNone();
            if (!hasIds && !hasUsableFilter) {
                return false;
            }

            LinkedHashMap<String, StoredRecord> remaining = new LinkedHashMap<String, StoredRecord>(current.records.size());
            boolean removed = false;
            for (StoredRecord record : current.records.values()) {
                if (record == null) {
                    continue;
                }
                boolean matchId = hasIds && ids.contains(record.id);
                boolean matchFilter = hasUsableFilter && compiledFilter.matchesForTargetedOp(record.metadata);
                if (matchId || matchFilter) {
                    removed = true;
                } else {
                    remaining.put(record.id, record);
                }
            }
            if (!removed) {
                return false;
            }
            int nextDim = remaining.isEmpty() ? 0 : current.dimension;
            DatasetState nextState = new DatasetState(datasetName, nextDim, remaining);
            persistStateLocked(datasetKey, nextState);
            cache.put(datasetKey, nextState);
            return true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public boolean exists(VectorExistsRequest request) throws IOException {
        if (request == null) {
            return false;
        }
        String datasetName = LocalFileStoreSupport.normalizeDataset(request.getDataset());
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        DatasetState state = loadStateForRead(datasetName, datasetKey);
        if (state.records.isEmpty()) {
            return false;
        }
        Set<String> ids = new HashSet<String>();
        if (request.getIds() != null) {
            for (String id : request.getIds()) {
                if (!isBlank(id)) {
                    ids.add(id.trim());
                }
            }
        }
        boolean hasIds = !ids.isEmpty();
        LocalFileStoreSupport.CompiledFilter compiledFilter =
                LocalFileStoreSupport.compileFilter(null, request.getFilter());
        boolean hasUsableFilter = compiledFilter.isActive() && !compiledFilter.isMatchNone();
        if (!hasIds && !hasUsableFilter) {
            return false;
        }
        for (StoredRecord record : state.records.values()) {
            if (record == null) {
                continue;
            }
            if ((hasIds && ids.contains(record.id))
                    || (hasUsableFilter && compiledFilter.matchesForTargetedOp(record.metadata))) {
                return true;
            }
        }
        return false;
    }

    @Override
    public VectorStoreCapabilities capabilities() {
        return VectorStoreCapabilities.builder()
                .dataset(true)
                .metadataFilter(true)
                .metadataLookup(true)
                .idLookup(true)
                .deleteByFilter(true)
                .returnStoredVector(true)
                .build();
    }

    /**
     * Returns the current vector count in {@code dataset}.
     */
    public int size(String dataset) throws IOException {
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        return loadStateForRead(datasetName, datasetKey).records.size();
    }

    /**
     * Returns the locked vector dimension of {@code dataset}, or {@code null} if empty.
     */
    public Integer getDimension(String dataset) throws IOException {
        String datasetName = LocalFileStoreSupport.normalizeDataset(dataset);
        String datasetKey = LocalFileStoreSupport.toDatasetKey(datasetName);
        DatasetState state = loadStateForRead(datasetName, datasetKey);
        return state.records.isEmpty() || state.dimension <= 0 ? null : Integer.valueOf(state.dimension);
    }

    @Override
    public Integer vectorDimension(String dataset) {
        try {
            return getDimension(dataset);
        } catch (IOException ignored) {
            return null;
        }
    }

    /**
     * Lists persisted dataset names stored under {@link #rootDir}.
     */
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
                DatasetState state = readBinaryFile(file);
                if (state != null) {
                    names.add(state.datasetName);
                }
            }
        }
        Collections.sort(names);
        return names;
    }

    /**
     * Atomically replaces {@code dataset} with the validated dataset built in {@code shadowStore}.
     */
    public void replaceDatasetFrom(String dataset, LocalFileVectorStore shadowStore) throws IOException {
        replaceDatasetFrom(dataset, shadowStore, dataset);
    }

    /**
     * Atomically replaces {@code targetDataset} with {@code sourceDataset} built in {@code shadowStore}.
     */
    public void replaceDatasetFrom(String targetDataset,
                                   LocalFileVectorStore shadowStore,
                                   String sourceDataset) throws IOException {
        if (shadowStore == null) {
            throw new IllegalArgumentException("shadowStore is required");
        }
        replaceDatasetFrom(targetDataset, shadowStore.getRootDir(), sourceDataset);
    }

    /**
     * Atomically replaces {@code dataset} from a shadow store directory {@code shadowRootDir}.
     */
    public void replaceDatasetFrom(String dataset, Path shadowRootDir) throws IOException {
        replaceDatasetFrom(dataset, shadowRootDir, dataset);
    }

    /**
     * Atomically replaces {@code targetDataset} from {@code sourceDataset} stored under {@code shadowRootDir}.
     * Validates the shadow binary payload completely before modifying live files or memory.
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
            throw new IOException("Shadow dataset file does not exist for dataset '" + normalizedSource + "'");
        }
        // Validate the entire shadow dataset BEFORE acquiring live write lock or touching live state.
        DatasetState validatedShadow = readBinaryFile(shadowFile);
        DatasetState rebound = new DatasetState(normalizedTarget, validatedShadow.dimension, validatedShadow.records);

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
            LocalFileVectorStore shadowStore = new LocalFileVectorStore(shadowDir);
            writer.populate(shadowStore, normalizedDataset);
            String dsKey = LocalFileStoreSupport.toDatasetKey(normalizedDataset);
            Path shadowFile = LocalFileStoreSupport.safeResolve(shadowDir, DATASETS_DIR, dsKey, DATA_FILE);
            if (!Files.isRegularFile(shadowFile)) {
                // Writer completed normally with 0 records: materialize valid empty dataset file.
                shadowStore.delete(VectorDeleteRequest.builder()
                        .dataset(normalizedDataset)
                        .deleteAll(true)
                        .build());
            }
            replaceDatasetFrom(normalizedDataset, shadowStore, normalizedDataset);
        } finally {
            LocalFileStoreSupport.deleteQuietly(shadowDir);
        }
    }

    /**
     * Callback used with {@link #rebuildDatasetAtomically(String, ShadowDatasetWriter)}.
     */
    public interface ShadowDatasetWriter {
        void populate(LocalFileVectorStore shadowStore, String dataset) throws Exception;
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
        DatasetState loaded;
        if (Files.isRegularFile(file)) {
            loaded = readBinaryFile(file);
        } else {
            loaded = new DatasetState(datasetName, 0, new LinkedHashMap<String, StoredRecord>());
        }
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
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                out.writeInt(MAGIC);
                out.writeInt(FORMAT_VERSION);
                writeNullableUtf8(out, state.datasetName);
                out.writeInt(state.dimension);
                out.writeInt(state.records.size());
                for (StoredRecord record : state.records.values()) {
                    writeNullableUtf8(out, record.id);
                    for (int i = 0; i < state.dimension; i++) {
                        out.writeFloat(record.vector[i]);
                    }
                    writeNullableUtf8(out, record.content);
                    byte[] metaBytes = record.metadata == null ? null : JsonCodec.toJsonBytes(record.metadata);
                    writeNullableBytes(out, metaBytes);
                }
                out.flush();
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

    private DatasetState readBinaryFile(Path file) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            int magic = in.readInt();
            if (magic != MAGIC) {
                throw new IOException("Invalid vector store file magic header: " + file);
            }
            int version = in.readInt();
            if (version != FORMAT_VERSION) {
                throw new IOException("Unsupported vector store format version " + version + ": " + file);
            }
            String datasetName = readNullableUtf8(in);
            int dimension = in.readInt();
            int count = in.readInt();
            if (dimension < 0 || dimension > MAX_VECTOR_DIMENSIONS) {
                throw new IOException("Corrupted vector dimension " + dimension + " in " + file);
            }
            if (count < 0 || count > MAX_RECORD_COUNT) {
                throw new IOException("Corrupted vector record count " + count + " in " + file);
            }
            if (count > 0 && dimension == 0) {
                throw new IOException("Corrupted vector store: non-empty dataset with zero dimension in " + file);
            }
            LinkedHashMap<String, StoredRecord> records = new LinkedHashMap<String, StoredRecord>(Math.min(count, 1024));
            for (int i = 0; i < count; i++) {
                String id = readNullableUtf8(in);
                if (isBlank(id)) {
                    throw new IOException("Corrupted vector store: missing record id at index " + i);
                }
                float[] vector = new float[dimension];
                for (int d = 0; d < dimension; d++) {
                    float v = in.readFloat();
                    if (Float.isNaN(v) || Float.isInfinite(v)) {
                        throw new IOException("Corrupted vector value (NaN/Infinite) for record " + id);
                    }
                    vector[d] = v;
                }
                String content = readNullableUtf8(in);
                byte[] metaBytes = readNullableBytes(in);
                Map<String, Object> metadata = null;
                if (metaBytes != null && metaBytes.length > 0) {
                    String metaJson = new String(metaBytes, StandardCharsets.UTF_8);
                    try {
                        metadata = JsonCodec.fromJson(metaJson, METADATA_MAP_TYPE);
                    } catch (RuntimeException e) {
                        throw new IOException("Corrupted vector metadata JSON for record '" + id + "' in " + file, e);
                    }
                }
                records.put(id, new StoredRecord(id, vector, computeNorm(vector), content, metadata));
            }
            return new DatasetState(datasetName == null ? "" : datasetName, dimension, records);
        } catch (EOFException e) {
            throw new IOException("Truncated or corrupted vector store file: " + file, e);
        }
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

    private static void writeNullableUtf8(DataOutputStream out, String value) throws IOException {
        if (value == null) {
            out.writeInt(-1);
            return;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readNullableUtf8(DataInputStream in) throws IOException {
        byte[] bytes = readNullableBytes(in);
        return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
    }

    private static void writeNullableBytes(DataOutputStream out, byte[] bytes) throws IOException {
        if (bytes == null) {
            out.writeInt(-1);
            return;
        }
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static byte[] readNullableBytes(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len == -1) {
            return null;
        }
        if (len < 0 || len > MAX_BLOB_BYTES) {
            throw new IOException("Corrupted binary payload length: " + len);
        }
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        return bytes;
    }

    private static float[] toValidatedPrimitiveVector(String recordId, List<Float> vector) {
        float[] result = new float[vector.size()];
        for (int i = 0; i < vector.size(); i++) {
            Float value = vector.get(i);
            if (value == null || Float.isNaN(value.floatValue()) || Float.isInfinite(value.floatValue())) {
                throw new IllegalArgumentException(
                        "Vector contains null/NaN/Infinite element at index " + i + " for record '" + recordId + "'");
            }
            result[i] = value.floatValue();
        }
        return result;
    }

    private static List<Float> toFloatList(float[] vector) {
        List<Float> list = new ArrayList<Float>(vector.length);
        for (float v : vector) {
            list.add(Float.valueOf(v));
        }
        return list;
    }

    private static double computeNorm(float[] vector) {
        double sum = 0.0d;
        for (float v : vector) {
            sum += (double) v * (double) v;
        }
        return Math.sqrt(sum);
    }

    private static float cosine(float[] a, double normA, float[] b, double normB) {
        if (normA <= 0.0d || normB <= 0.0d) {
            return 0.0f;
        }
        double dot = 0.0d;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * (double) b[i];
        }
        return (float) (dot / (normA * normB));
    }

    private static Map<String, Object> copyMetadata(Map<String, Object> metadata) {
        if (metadata == null) {
            return null;
        }
        return new LinkedHashMap<String, Object>(metadata);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class DatasetState {
        private final String datasetName;
        private final int dimension;
        private final LinkedHashMap<String, StoredRecord> records;

        private DatasetState(String datasetName, int dimension, LinkedHashMap<String, StoredRecord> records) {
            this.datasetName = datasetName;
            this.dimension = dimension;
            this.records = records;
        }
    }

    private static final class StoredRecord {
        private final String id;
        private final float[] vector;
        private final double norm;
        private final String content;
        private final Map<String, Object> metadata;

        private StoredRecord(String id, float[] vector, double norm, String content, Map<String, Object> metadata) {
            this.id = id;
            this.vector = vector;
            this.norm = norm;
            this.content = content;
            this.metadata = metadata;
        }
    }
}
