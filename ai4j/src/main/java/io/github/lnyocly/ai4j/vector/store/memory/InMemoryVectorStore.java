package io.github.lnyocly.ai4j.vector.store.memory;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;
import io.github.lnyocly.ai4j.vector.store.VectorDeleteRequest;
import io.github.lnyocly.ai4j.vector.store.VectorExistsRequest;
import io.github.lnyocly.ai4j.vector.store.VectorSearchRequest;
import io.github.lnyocly.ai4j.vector.store.VectorSearchResult;
import io.github.lnyocly.ai4j.vector.store.VectorStore;
import io.github.lnyocly.ai4j.vector.store.VectorStoreCapabilities;
import io.github.lnyocly.ai4j.vector.store.VectorUpsertRequest;
import io.github.lnyocly.ai4j.vector.store.VectorRecord;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Dependency-free in-process {@link VectorStore} backed by JVM memory.
 *
 * <p>Intended for demos, unit tests, smoke tests, and small embedded
 * applications. Records live in the process heap and are lost on restart;
 * for production deployments use a durable backend such as Qdrant, Milvus,
 * pgvector, Pinecone, or Redis.</p>
 *
 * <p>Search uses exact cosine similarity over the stored vectors; records
 * without a vector (or with a dimension that does not match the query) are
 * skipped. {@code filter} maps are matched as equality on record metadata.
 * All declared capabilities are supported, including metadata lookup and
 * delete-by-filter, so {@code skipExistingContentHash} ingestion works.</p>
 *
 * <p>{@link #persistToFile(Path)} writes all datasets and records to a JSON
 * file and {@link #loadFromFile(Path)} restores them, which covers small
 * embedded use cases that need restart durability without running a
 * dedicated vector database.</p>
 */
public class InMemoryVectorStore implements VectorStore {

    private static final TypeReference<java.util.LinkedHashMap<String, Object>> METADATA_MAP_TYPE =
            new TypeReference<java.util.LinkedHashMap<String, Object>>() {
            };

    private final Map<String, List<VectorRecord>> datasets = new ConcurrentHashMap<String, List<VectorRecord>>();

    @Override
    public int upsert(VectorUpsertRequest request) throws Exception {
        if (request == null || request.getRecords() == null) {
            return 0;
        }
        List<VectorRecord> records = dataset(request.getDataset());
        int count = 0;
        for (VectorRecord record : request.getRecords()) {
            if (record == null || isBlank(record.getId())) {
                continue;
            }
            for (int i = 0; i < records.size(); i++) {
                VectorRecord existing = records.get(i);
                if (existing != null && record.getId().equals(existing.getId())) {
                    records.set(i, record);
                    record = null;
                    break;
                }
            }
            if (record != null) {
                records.add(record);
            }
            count++;
        }
        return count;
    }

    @Override
    public List<VectorSearchResult> search(VectorSearchRequest request) throws Exception {
        if (request == null || request.getVector() == null || request.getVector().isEmpty()) {
            return Collections.emptyList();
        }
        List<VectorRecord> records = records(request.getDataset());
        if (records.isEmpty()) {
            return Collections.emptyList();
        }
        List<VectorSearchResult> scored = new ArrayList<VectorSearchResult>(records.size());
        for (VectorRecord record : records) {
            if (record == null || record.getVector() == null
                    || record.getVector().size() != request.getVector().size()) {
                continue;
            }
            if (!FilterEvaluator.matches(record.getMetadata(), request.getFilterExpression(), request.getFilter())) {
                continue;
            }
            scored.add(VectorSearchResult.builder()
                    .id(record.getId())
                    .score(cosine(request.getVector(), record.getVector()))
                    .content(record.getContent())
                    .metadata(Boolean.FALSE.equals(request.getIncludeMetadata()) ? null : record.getMetadata())
                    .vector(Boolean.TRUE.equals(request.getIncludeVector()) ? record.getVector() : null)
                    .build());
        }
        scored.sort(new Comparator<VectorSearchResult>() {
            @Override
            public int compare(VectorSearchResult a, VectorSearchResult b) {
                return Float.compare(nullScore(b), nullScore(a));
            }
        });
        Integer topK = request.getTopK();
        if (topK != null && topK > 0 && scored.size() > topK) {
            return new ArrayList<VectorSearchResult>(scored.subList(0, topK));
        }
        return scored;
    }

    @Override
    public boolean delete(VectorDeleteRequest request) throws Exception {
        if (request == null) {
            return false;
        }
        List<VectorRecord> records = dataset(request.getDataset());
        if (request.isDeleteAll()) {
            boolean had = !records.isEmpty();
            records.clear();
            return had;
        }
        Set<String> ids = request.getIds() == null
                ? Collections.<String>emptySet()
                : new HashSet<String>(request.getIds());
        boolean hasFilter = (request.getFilter() != null && !request.getFilter().isEmpty())
                || request.getFilterExpression() != null;
        boolean removed = false;
        for (int i = records.size() - 1; i >= 0; i--) {
            VectorRecord record = records.get(i);
            if (record == null) {
                continue;
            }
            if (ids.contains(record.getId())
                    || (hasFilter && FilterEvaluator.matches(record.getMetadata(), request.getFilterExpression(), request.getFilter()))) {
                records.remove(i);
                removed = true;
            }
        }
        return removed;
    }

    @Override
    public boolean exists(VectorExistsRequest request) throws Exception {
        if (request == null) {
            return false;
        }
        List<VectorRecord> records = records(request.getDataset());
        if (records.isEmpty()) {
            return false;
        }
        Set<String> ids = request.getIds() == null
                ? Collections.<String>emptySet()
                : new HashSet<String>(request.getIds());
        boolean hasIds = !ids.isEmpty();
        boolean hasFilter = request.getFilter() != null && !request.getFilter().isEmpty();
        if (!hasIds && !hasFilter) {
            return false;
        }
        for (VectorRecord record : records) {
            if (record == null) {
                continue;
            }
            if (ids.contains(record.getId()) || (hasFilter && matches(record, request.getFilter()))) {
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
     * Persist every dataset and record to {@code path} as JSON. The format is
     * {@code {"datasets":{"<dataset>":[<record>, ...]}}} where each record has
     * {@code id}, {@code content}, {@code vector}, and {@code metadata}.
     * The payload is written to a sibling temp file first and then moved into
     * place (atomically where the filesystem supports it), so a crash mid-write
     * cannot leave a truncated JSON at {@code path}.
     */
    public void persistToFile(Path path) throws IOException {
        ObjectNode root = JsonCodec.createObjectNode();
        ObjectNode datasetsJson = JsonCodec.createObjectNode();
        for (Map.Entry<String, List<VectorRecord>> entry : datasets.entrySet()) {
            ArrayNode recordsJson = JsonCodec.createArrayNode();
            for (VectorRecord record : entry.getValue()) {
                if (record == null) {
                    continue;
                }
                ObjectNode recordJson = JsonCodec.createObjectNode();
                recordJson.put("id", record.getId());
                recordJson.put("content", record.getContent());
                recordJson.set("vector", JsonCodec.valueToTree(record.getVector()));
                recordJson.set("metadata", JsonCodec.valueToTree(record.getMetadata()));
                recordsJson.add(recordJson);
            }
            datasetsJson.set(entry.getKey(), recordsJson);
        }
        root.set("datasets", datasetsJson);
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        byte[] payload = JsonCodec.toJson(root).getBytes(StandardCharsets.UTF_8);
        Path temp = path.resolveSibling(path.getFileName() + ".tmp");
        Files.write(temp, payload);
        try {
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Load a store previously written by {@link #persistToFile(Path)}.
     */
    public static InMemoryVectorStore loadFromFile(Path path) throws IOException {
        InMemoryVectorStore store = new InMemoryVectorStore();
        byte[] bytes = Files.readAllBytes(path);
        String jsonText = new String(bytes, StandardCharsets.UTF_8);
        if (jsonText.trim().isEmpty()) {
            return store;
        }
        JsonNode root = JsonCodec.readTree(jsonText);
        JsonNode datasetsJson = root == null ? null : root.get("datasets");
        if (datasetsJson == null || !datasetsJson.isObject()) {
            return store;
        }
        java.util.Iterator<Map.Entry<String, JsonNode>> fields = datasetsJson.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String dataset = entry.getKey();
            JsonNode recordsJson = entry.getValue();
            if (recordsJson == null || !recordsJson.isArray()) {
                continue;
            }
            for (int i = 0; i < recordsJson.size(); i++) {
                JsonNode recordJson = recordsJson.get(i);
                if (recordJson == null || !recordJson.isObject()) {
                    continue;
                }
                List<Float> vector = null;
                JsonNode vectorJson = recordJson.get("vector");
                if (vectorJson != null && vectorJson.isArray()) {
                    vector = new ArrayList<Float>(vectorJson.size());
                    for (int j = 0; j < vectorJson.size(); j++) {
                        vector.add(vectorJson.get(j).floatValue());
                    }
                }
                JsonNode idNode = recordJson.get("id");
                JsonNode contentNode = recordJson.get("content");
                JsonNode metadataNode = recordJson.get("metadata");
                Map<String, Object> metadata = metadataNode != null && metadataNode.isObject()
                        ? JsonCodec.mapper().convertValue(metadataNode, METADATA_MAP_TYPE)
                        : null;
                store.dataset(dataset).add(VectorRecord.builder()
                        .id(idNode == null || idNode.isNull() ? null : idNode.asText())
                        .content(contentNode == null || contentNode.isNull() ? null : contentNode.asText())
                        .vector(vector)
                        .metadata(metadata)
                        .build());
            }
        }
        return store;
    }

    private List<VectorRecord> dataset(String dataset) {
        String key = isBlank(dataset) ? "" : dataset;
        List<VectorRecord> records = datasets.get(key);
        if (records == null) {
            records = new CopyOnWriteArrayList<VectorRecord>();
            List<VectorRecord> previous = datasets.putIfAbsent(key, records);
            if (previous != null) {
                records = previous;
            }
        }
        return records;
    }

    private List<VectorRecord> records(String dataset) {
        List<VectorRecord> records = datasets.get(isBlank(dataset) ? "" : dataset);
        return records == null ? Collections.<VectorRecord>emptyList() : records;
    }

    private boolean matches(VectorRecord record, Map<String, Object> filter) {
        if (filter == null || filter.isEmpty()) {
            return true;
        }
        Map<String, Object> metadata = record.getMetadata();
        for (Map.Entry<String, Object> entry : filter.entrySet()) {
            Object expected = entry.getValue();
            Object actual = metadata == null ? null : metadata.get(entry.getKey());
            if (expected == null ? actual != null : !expected.equals(actual)) {
                return false;
            }
        }
        return true;
    }

    private float cosine(List<Float> a, List<Float> b) {
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.size(); i++) {
            double x = a.get(i) == null ? 0.0 : a.get(i);
            double y = b.get(i) == null ? 0.0 : b.get(i);
            dot += x * y;
            normA += x * x;
            normB += y * y;
        }
        if (normA == 0.0 || normB == 0.0) {
            return 0.0f;
        }
        return (float) (dot / (Math.sqrt(normA) * Math.sqrt(normB)));
    }

    private float nullScore(VectorSearchResult result) {
        return result.getScore() == null ? Float.NEGATIVE_INFINITY : result.getScore();
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
