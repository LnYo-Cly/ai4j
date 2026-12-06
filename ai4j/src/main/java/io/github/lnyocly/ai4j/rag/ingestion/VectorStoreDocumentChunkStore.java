package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.rag.ChunkRole;
import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.vector.store.VectorDeleteRequest;
import io.github.lnyocly.ai4j.vector.store.VectorRecord;
import io.github.lnyocly.ai4j.vector.store.VectorSearchRequest;
import io.github.lnyocly.ai4j.vector.store.VectorSearchResult;
import io.github.lnyocly.ai4j.vector.store.VectorStore;
import io.github.lnyocly.ai4j.vector.store.VectorStoreCapabilities;
import io.github.lnyocly.ai4j.vector.store.VectorUpsertRequest;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Zero-extra-database {@link DocumentChunkStore} backed by any existing {@link VectorStore}.
 *
 * <p>Persists chunks (including {@link ChunkRole#PARENT} chunks) using a lightweight 1-dim
 * (or configurable-dim) unit sentinel vector in a dedicated chunk dataset suffix
 * (default {@code "__chunks"}) so records never collide with searchable dense embeddings
 * and require no extra SQL/Redis deployment. Gracefully falls back to client-side filtering
 * or ID-based deletion when the backing store lacks metadata filter/lookup capabilities.</p>
 */
public class VectorStoreDocumentChunkStore implements DocumentChunkStore {

    public static final String DEFAULT_DATASET_SUFFIX = "__chunks";
    public static final int DEFAULT_SENTINEL_DIMENSION = 1;
    public static final int DEFAULT_MAX_SCAN_TOP_K = 1000;

    private final VectorStore vectorStore;
    private final String datasetSuffix;
    private final Integer explicitSentinelDimension;
    private final int maxScanTopK;
    private volatile int observedDimension;
    private volatile List<Float> cachedSentinelVector;

    public VectorStoreDocumentChunkStore(VectorStore vectorStore) {
        this(vectorStore, DEFAULT_DATASET_SUFFIX, null, DEFAULT_MAX_SCAN_TOP_K);
    }

    public VectorStoreDocumentChunkStore(VectorStore vectorStore, String datasetSuffix) {
        this(vectorStore, datasetSuffix, null, DEFAULT_MAX_SCAN_TOP_K);
    }

    public VectorStoreDocumentChunkStore(VectorStore vectorStore, int sentinelDimension) {
        this(vectorStore, DEFAULT_DATASET_SUFFIX, sentinelDimension, DEFAULT_MAX_SCAN_TOP_K);
    }

    public VectorStoreDocumentChunkStore(VectorStore vectorStore,
                                         String datasetSuffix,
                                         int sentinelDimension,
                                         int maxScanTopK) {
        this(vectorStore, datasetSuffix, Integer.valueOf(sentinelDimension), maxScanTopK);
    }

    private VectorStoreDocumentChunkStore(VectorStore vectorStore,
                                          String datasetSuffix,
                                          Integer explicitSentinelDimension,
                                          int maxScanTopK) {
        if (vectorStore == null) {
            throw new IllegalArgumentException("vectorStore is required");
        }
        if (explicitSentinelDimension != null && explicitSentinelDimension.intValue() <= 0) {
            throw new IllegalArgumentException("sentinelDimension must be positive");
        }
        if (maxScanTopK <= 0) {
            throw new IllegalArgumentException("maxScanTopK must be positive");
        }
        this.vectorStore = vectorStore;
        this.datasetSuffix = datasetSuffix == null ? "" : datasetSuffix;
        this.explicitSentinelDimension = explicitSentinelDimension;
        this.maxScanTopK = maxScanTopK;
        if (explicitSentinelDimension != null) {
            this.cachedSentinelVector = buildSentinelVector(explicitSentinelDimension.intValue());
        } else {
            Integer detected = probeStoreDimension(null);
            if (detected != null && detected.intValue() > 0) {
                this.observedDimension = detected.intValue();
                this.cachedSentinelVector = buildSentinelVector(detected.intValue());
            }
        }
    }

    /**
     * Records a vector dimension observed during ingestion so auto-dimension mode matches
     * fixed-dimension vector stores (e.g. Elasticsearch/Redis/PgVector/Milvus/Qdrant) without
     * falling back to a 1-dimensional sentinel vector. Ignored when an explicit sentinel
     * dimension was configured in the constructor.
     */
    public void observeVectorDimension(int dimension) {
        if (explicitSentinelDimension != null || dimension <= 0) {
            return;
        }
        if (this.observedDimension != dimension || this.cachedSentinelVector == null
                || this.cachedSentinelVector.size() != dimension) {
            this.observedDimension = dimension;
            this.cachedSentinelVector = buildSentinelVector(dimension);
        }
    }

    /**
     * Resolves the effective sentinel vector dimension for {@code dataset}.
     */
    public int resolveSentinelDimension(String dataset) {
        return resolveSentinelVector(dataset).size();
    }

    @Override
    public void save(String dataset, List<RagChunk> chunks) throws Exception {
        if (chunks == null || chunks.isEmpty()) {
            return;
        }
        List<Float> sentinel = resolveSentinelVector(dataset);
        List<VectorRecord> records = new ArrayList<VectorRecord>(chunks.size());
        for (RagChunk chunk : chunks) {
            if (chunk == null || isBlank(chunk.getChunkId())) {
                continue;
            }
            records.add(toRecord(chunk, sentinel));
        }
        if (records.isEmpty()) {
            return;
        }
        vectorStore.upsert(VectorUpsertRequest.builder()
                .dataset(resolveDataset(dataset))
                .records(records)
                .build());
    }

    @Override
    public RagChunk getById(String dataset, String chunkId) throws Exception {
        if (isBlank(chunkId)) {
            return null;
        }
        String targetId = chunkId.trim();
        Map<String, Object> filter = supportsMetadataFilter()
                ? Collections.<String, Object>singletonMap(RagMetadataKeys.CHUNK_ID, targetId)
                : null;
        int topK = filter != null ? 1 : maxScanTopK;
        List<VectorSearchResult> results = safeSearch(dataset, filter, topK);
        for (VectorSearchResult result : results) {
            if (result == null) {
                continue;
            }
            RagChunk chunk = fromResult(result);
            if (chunk != null && targetId.equals(chunk.getChunkId())) {
                return chunk;
            }
        }
        return null;
    }

    @Override
    public List<RagChunk> getByIds(String dataset, List<String> chunkIds) throws Exception {
        if (chunkIds == null || chunkIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> uniqueIds = new ArrayList<String>(chunkIds.size());
        Set<String> seen = new LinkedHashSet<String>();
        for (String id : chunkIds) {
            if (!isBlank(id) && seen.add(id.trim())) {
                uniqueIds.add(id.trim());
            }
        }
        if (uniqueIds.isEmpty()) {
            return Collections.emptyList();
        }
        if (supportsMetadataFilter()) {
            List<RagChunk> matched = new ArrayList<RagChunk>(uniqueIds.size());
            for (String id : uniqueIds) {
                RagChunk chunk = getById(dataset, id);
                if (chunk != null) {
                    matched.add(chunk);
                }
            }
            return matched;
        }
        List<VectorSearchResult> all = safeSearch(dataset, null, maxScanTopK);
        Map<String, RagChunk> byId = new LinkedHashMap<String, RagChunk>();
        for (VectorSearchResult result : all) {
            RagChunk chunk = fromResult(result);
            if (chunk != null && chunk.getChunkId() != null && seen.contains(chunk.getChunkId())) {
                byId.put(chunk.getChunkId(), chunk);
            }
        }
        List<RagChunk> ordered = new ArrayList<RagChunk>(byId.size());
        for (String id : uniqueIds) {
            RagChunk found = byId.get(id);
            if (found != null) {
                ordered.add(found);
            }
        }
        return ordered;
    }

    @Override
    public List<RagChunk> listByDocument(String dataset, String documentId) throws Exception {
        if (isBlank(documentId)) {
            return Collections.emptyList();
        }
        String targetDocId = documentId.trim();
        Map<String, Object> filter = supportsMetadataFilter()
                ? Collections.<String, Object>singletonMap(RagMetadataKeys.DOCUMENT_ID, targetDocId)
                : null;
        List<VectorSearchResult> results = safeSearch(dataset, filter, maxScanTopK);
        List<RagChunk> matched = new ArrayList<RagChunk>();
        for (VectorSearchResult result : results) {
            RagChunk chunk = fromResult(result);
            if (chunk != null && targetDocId.equals(chunk.getDocumentId())) {
                matched.add(chunk);
            }
        }
        InMemoryDocumentChunkStore.sortChunks(matched);
        return matched;
    }

    @Override
    public List<RagChunk> listByDocumentAndPage(String dataset, String documentId, int pageNumber) throws Exception {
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
    public List<RagChunk> listByDocumentAndSection(String dataset, String documentId, String sectionTitle) throws Exception {
        if (isBlank(sectionTitle)) {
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
    public boolean deleteByDocument(String dataset, String documentId) throws Exception {
        if (isBlank(documentId)) {
            return false;
        }
        String targetDocId = documentId.trim();
        String effectiveDataset = resolveDataset(dataset);
        if (supportsDeleteByFilter()) {
            return vectorStore.delete(VectorDeleteRequest.builder()
                    .dataset(effectiveDataset)
                    .filter(Collections.<String, Object>singletonMap(RagMetadataKeys.DOCUMENT_ID, targetDocId))
                    .build());
        }
        List<RagChunk> chunks = listByDocument(dataset, targetDocId);
        if (chunks.isEmpty()) {
            return false;
        }
        List<String> ids = new ArrayList<String>(chunks.size());
        for (RagChunk chunk : chunks) {
            if (chunk != null && !isBlank(chunk.getChunkId())) {
                ids.add(chunk.getChunkId());
            }
        }
        if (ids.isEmpty()) {
            return false;
        }
        return vectorStore.delete(VectorDeleteRequest.builder()
                .dataset(effectiveDataset)
                .ids(ids)
                .build());
    }

    private List<VectorSearchResult> safeSearch(String dataset, Map<String, Object> filter, int topK) {
        try {
            List<VectorSearchResult> results = vectorStore.search(VectorSearchRequest.builder()
                    .dataset(resolveDataset(dataset))
                    .vector(resolveSentinelVector(dataset))
                    .topK(Integer.valueOf(topK))
                    .filter(filter)
                    .includeMetadata(Boolean.TRUE)
                    .includeVector(Boolean.FALSE)
                    .build());
            return results == null ? Collections.<VectorSearchResult>emptyList() : results;
        } catch (Exception ignored) {
            // Fall back cleanly when a store cannot perform metadata-filtered sentinel lookup.
            return Collections.emptyList();
        }
    }

    private List<Float> resolveSentinelVector(String dataset) {
        if (explicitSentinelDimension != null) {
            return cachedSentinelVector;
        }
        Integer detected = probeStoreDimension(dataset);
        int targetDim = detected != null && detected.intValue() > 0
                ? detected.intValue()
                : (observedDimension > 0 ? observedDimension : DEFAULT_SENTINEL_DIMENSION);
        List<Float> cached = cachedSentinelVector;
        if (cached != null && cached.size() == targetDim) {
            return cached;
        }
        List<Float> built = buildSentinelVector(targetDim);
        if (detected != null && detected.intValue() > 0) {
            observedDimension = targetDim;
        }
        cachedSentinelVector = built;
        return built;
    }

    private Integer probeStoreDimension(String dataset) {
        try {
            if (!isBlank(dataset)) {
                Integer chunkDatasetDim = vectorStore.vectorDimension(resolveDataset(dataset));
                if (chunkDatasetDim != null && chunkDatasetDim.intValue() > 0) {
                    return chunkDatasetDim;
                }
                Integer baseDatasetDim = vectorStore.vectorDimension(dataset.trim());
                if (baseDatasetDim != null && baseDatasetDim.intValue() > 0) {
                    return baseDatasetDim;
                }
            }
            Integer defaultDim = vectorStore.vectorDimension(null);
            if (defaultDim != null && defaultDim.intValue() > 0) {
                return defaultDim;
            }
        } catch (RuntimeException ignored) {
            // Fall back to observed or default dimension if probe is unsupported.
        }
        return null;
    }

    private VectorRecord toRecord(RagChunk chunk, List<Float> sentinelVector) {
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (chunk.getMetadata() != null) {
            metadata.putAll(chunk.getMetadata());
        }
        putIfNotBlank(metadata, RagMetadataKeys.CHUNK_ID, chunk.getChunkId());
        putIfNotBlank(metadata, RagMetadataKeys.DOCUMENT_ID, chunk.getDocumentId());
        putIfNotBlank(metadata, RagMetadataKeys.PARENT_CHUNK_ID, chunk.getParentChunkId());
        if (chunk.getChunkRole() != null) {
            metadata.put(RagMetadataKeys.CHUNK_ROLE, chunk.getChunkRole().name());
        } else {
            metadata.remove(RagMetadataKeys.CHUNK_ROLE);
        }
        putIfNotBlank(metadata, RagMetadataKeys.CHUNK_STRATEGY, chunk.getChunkStrategy());
        putIfNotBlank(metadata, RagMetadataKeys.CONTENT, chunk.getContent());
        putIfNotBlank(metadata, RagMetadataKeys.DISPLAY_CONTENT, chunk.getDisplayContent());
        if (chunk.getChunkIndex() != null) {
            metadata.put(RagMetadataKeys.CHUNK_INDEX, chunk.getChunkIndex());
        }
        if (chunk.getPageNumber() != null) {
            metadata.put(RagMetadataKeys.PAGE_NUMBER, chunk.getPageNumber());
        }
        if (chunk.getPageEnd() != null) {
            metadata.put(RagMetadataKeys.PAGE_END, chunk.getPageEnd());
        }
        putIfNotBlank(metadata, RagMetadataKeys.SECTION_TITLE, chunk.getSectionTitle());
        if (chunk.getSectionPath() != null && !chunk.getSectionPath().isEmpty()) {
            metadata.put(RagMetadataKeys.SECTION_PATH, new ArrayList<String>(chunk.getSectionPath()));
        }
        if (chunk.getCharStart() != null) {
            metadata.put(RagMetadataKeys.CHAR_START, chunk.getCharStart());
        }
        if (chunk.getCharEnd() != null) {
            metadata.put(RagMetadataKeys.CHAR_END, chunk.getCharEnd());
        }
        if (chunk.getBboxes() != null && !chunk.getBboxes().isEmpty()) {
            metadata.put(RagMetadataKeys.BBOXES, new ArrayList<RagBoundingBox>(chunk.getBboxes()));
        }
        if (chunk.getMediaRefs() != null && !chunk.getMediaRefs().isEmpty()) {
            metadata.put(RagMetadataKeys.MEDIA_REFS, new ArrayList<RagMediaRef>(chunk.getMediaRefs()));
        }
        if (chunk.getEntityKeys() != null && !chunk.getEntityKeys().isEmpty()) {
            metadata.put(RagMetadataKeys.ENTITY_KEYS, new ArrayList<String>(chunk.getEntityKeys()));
        }

        return VectorRecord.builder()
                .id(chunk.getChunkId().trim())
                .vector(sentinelVector)
                .content(chunk.getContent())
                .metadata(metadata)
                .build();
    }

    private RagChunk fromResult(VectorSearchResult result) {
        if (result == null) {
            return null;
        }
        Map<String, Object> metadata = result.getMetadata() == null
                ? Collections.<String, Object>emptyMap()
                : new LinkedHashMap<String, Object>(result.getMetadata());
        String chunkId = firstNonBlank(result.getId(), stringValue(metadata.get(RagMetadataKeys.CHUNK_ID)));
        if (chunkId == null) {
            return null;
        }
        String content = firstNonBlank(result.getContent(), stringValue(metadata.get(RagMetadataKeys.CONTENT)));
        return RagChunk.builder()
                .chunkId(chunkId)
                .documentId(stringValue(metadata.get(RagMetadataKeys.DOCUMENT_ID)))
                .parentChunkId(stringValue(metadata.get(RagMetadataKeys.PARENT_CHUNK_ID)))
                .chunkRole(parseChunkRole(metadata.get(RagMetadataKeys.CHUNK_ROLE)))
                .chunkStrategy(stringValue(metadata.get(RagMetadataKeys.CHUNK_STRATEGY)))
                .content(content)
                .displayContent(stringValue(metadata.get(RagMetadataKeys.DISPLAY_CONTENT)))
                .chunkIndex(intValue(metadata.get(RagMetadataKeys.CHUNK_INDEX)))
                .pageNumber(intValue(metadata.get(RagMetadataKeys.PAGE_NUMBER)))
                .pageEnd(intValue(metadata.get(RagMetadataKeys.PAGE_END)))
                .sectionTitle(stringValue(metadata.get(RagMetadataKeys.SECTION_TITLE)))
                .sectionPath(stringList(metadata.get(RagMetadataKeys.SECTION_PATH)))
                .charStart(intValue(metadata.get(RagMetadataKeys.CHAR_START)))
                .charEnd(intValue(metadata.get(RagMetadataKeys.CHAR_END)))
                .bboxes(convertList(metadata.get(RagMetadataKeys.BBOXES), RagBoundingBox.class))
                .mediaRefs(convertList(metadata.get(RagMetadataKeys.MEDIA_REFS), RagMediaRef.class))
                .entityKeys(stringList(metadata.get(RagMetadataKeys.ENTITY_KEYS)))
                .metadata(metadata.isEmpty() ? null : metadata)
                .build();
    }

    private String resolveDataset(String dataset) {
        String base = dataset == null ? "" : dataset.trim();
        return datasetSuffix.isEmpty() ? base : base + datasetSuffix;
    }

    private boolean supportsMetadataFilter() {
        VectorStoreCapabilities capabilities = safeCapabilities();
        return capabilities != null && capabilities.isMetadataFilter();
    }

    private boolean supportsDeleteByFilter() {
        VectorStoreCapabilities capabilities = safeCapabilities();
        return capabilities != null && capabilities.isDeleteByFilter();
    }

    private VectorStoreCapabilities safeCapabilities() {
        try {
            return vectorStore.capabilities();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static List<Float> buildSentinelVector(int dimension) {
        List<Float> vector = new ArrayList<Float>(dimension);
        vector.add(Float.valueOf(1.0f));
        for (int i = 1; i < dimension; i++) {
            vector.add(Float.valueOf(0.0f));
        }
        return Collections.unmodifiableList(vector);
    }

    private static ChunkRole parseChunkRole(Object value) {
        if (value instanceof ChunkRole) {
            return (ChunkRole) value;
        }
        String text = stringValue(value);
        if (text == null) {
            return null;
        }
        try {
            return ChunkRole.valueOf(text.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static <T> List<T> convertList(Object value, Class<T> elementType) {
        if (!(value instanceof Collection)) {
            return null;
        }
        Collection<?> raw = (Collection<?>) value;
        if (raw.isEmpty()) {
            return null;
        }
        List<T> converted = new ArrayList<T>(raw.size());
        for (Object item : raw) {
            if (item == null) {
                continue;
            }
            if (elementType.isInstance(item)) {
                converted.add(elementType.cast(item));
            } else {
                try {
                    T mapped = JsonCodec.mapper().convertValue(item, elementType);
                    if (mapped != null) {
                        converted.add(mapped);
                    }
                } catch (IllegalArgumentException ignored) {
                    // Ignore malformed metadata entry rather than failing chunk lookup.
                }
            }
        }
        return converted.isEmpty() ? null : converted;
    }

    private static List<String> stringList(Object value) {
        if (!(value instanceof Collection)) {
            return null;
        }
        Collection<?> raw = (Collection<?>) value;
        if (raw.isEmpty()) {
            return null;
        }
        List<String> list = new ArrayList<String>(raw.size());
        for (Object item : raw) {
            String text = stringValue(item);
            if (text != null) {
                list.add(text);
            }
        }
        return list.isEmpty() ? null : list;
    }

    private static Integer intValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return Integer.valueOf(((Number) value).intValue());
        }
        try {
            return Integer.valueOf(Integer.parseInt(String.valueOf(value).trim()));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static void putIfNotBlank(Map<String, Object> metadata, String key, String value) {
        if (!isBlank(value)) {
            metadata.put(key, value.trim());
        }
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

    private static String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
