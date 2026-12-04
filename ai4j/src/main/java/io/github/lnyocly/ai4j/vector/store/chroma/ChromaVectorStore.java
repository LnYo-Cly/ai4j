package io.github.lnyocly.ai4j.vector.store.chroma;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.config.ChromaConfig;
import io.github.lnyocly.ai4j.constant.Constants;
import io.github.lnyocly.ai4j.network.UrlUtils;
import io.github.lnyocly.ai4j.service.Configuration;
import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import io.github.lnyocly.ai4j.vector.store.VectorDeleteRequest;
import io.github.lnyocly.ai4j.vector.store.VectorExistsRequest;
import io.github.lnyocly.ai4j.vector.store.VectorRecord;
import io.github.lnyocly.ai4j.vector.store.VectorSearchRequest;
import io.github.lnyocly.ai4j.vector.store.VectorSearchResult;
import io.github.lnyocly.ai4j.vector.store.VectorStore;
import io.github.lnyocly.ai4j.vector.store.VectorStoreCapabilities;
import io.github.lnyocly.ai4j.vector.store.VectorUpsertRequest;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link VectorStore} backed by a Chroma collection via the Chroma v2 REST API.
 *
 * <p>All records live in one collection ({@link ChromaConfig#getCollection()},
 * created lazily with cosine distance); the {@code dataset} request field is
 * stored as record metadata and always applied as a {@code where} condition,
 * so multiple datasets can share one collection.</p>
 *
 * <p>Query {@code distances} are cosine distances; the returned score is
 * {@code 1 - distance}, i.e. cosine similarity in [-1, 1].</p>
 */
public class ChromaVectorStore implements VectorStore {

    private static final MediaType JSON_MEDIA_TYPE = MediaType.get(Constants.APPLICATION_JSON);
    private static final String DATASET_KEY = "dataset";
    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE =
            new TypeReference<LinkedHashMap<String, Object>>() {
            };

    private final ChromaConfig config;
    private final OkHttpClient okHttpClient;
    private volatile String collectionId;

    public ChromaVectorStore(Configuration configuration) {
        this(configuration, configuration == null ? null : configuration.getChromaConfig());
    }

    public ChromaVectorStore(Configuration configuration, ChromaConfig config) {
        if (configuration == null || configuration.getOkHttpClient() == null) {
            throw new IllegalArgumentException("OkHttpClient configuration is required");
        }
        if (config == null) {
            throw new IllegalArgumentException("chromaConfig is required");
        }
        this.okHttpClient = configuration.getOkHttpClient();
        this.config = config;
    }

    @Override
    public int upsert(VectorUpsertRequest request) throws Exception {
        String dataset = requiredDataset(request == null ? null : request.getDataset());
        List<VectorRecord> records = request == null || request.getRecords() == null
                ? Collections.<VectorRecord>emptyList()
                : request.getRecords();
        if (records.isEmpty()) {
            return 0;
        }

        ArrayNode ids = JsonCodec.createArrayNode();
        ArrayNode embeddings = JsonCodec.createArrayNode();
        ArrayNode documents = JsonCodec.createArrayNode();
        ArrayNode metadatas = JsonCodec.createArrayNode();
        int index = 0;
        for (VectorRecord record : records) {
            if (record == null || record.getVector() == null || record.getVector().isEmpty()) {
                index++;
                continue;
            }
            ids.add(resolveId(record.getId(), index));
            embeddings.add(JsonCodec.valueToTree(record.getVector()));
            documents.add(record.getContent() == null ? "" : record.getContent());
            ObjectNode metadata = JsonCodec.createObjectNode();
            if (record.getMetadata() != null) {
                for (Map.Entry<String, Object> entry : record.getMetadata().entrySet()) {
                    if (entry != null && entry.getKey() != null && entry.getValue() != null) {
                        metadata.set(entry.getKey(), JsonCodec.valueToTree(entry.getValue()));
                    }
                }
            }
            metadata.put(DATASET_KEY, dataset);
            metadatas.add(metadata);
            index++;
        }
        if (ids.isEmpty()) {
            return 0;
        }

        ObjectNode body = JsonCodec.createObjectNode();
        body.set("ids", ids);
        body.set("embeddings", embeddings);
        body.set("documents", documents);
        body.set("metadatas", metadatas);
        executePost(collectionUrl("/upsert"), body);
        return ids.size();
    }

    @Override
    public List<VectorSearchResult> search(VectorSearchRequest request) throws Exception {
        String dataset = requiredDataset(request == null ? null : request.getDataset());
        if (request == null || request.getVector() == null || request.getVector().isEmpty()) {
            return Collections.emptyList();
        }

        int topK = request.getTopK() == null || request.getTopK() <= 0 ? 10 : request.getTopK().intValue();
        boolean needPostFilter = FilterEvaluator.requiresPostFilter(request.getFilterExpression(), request.getFilter());
        int fetchTopK = needPostFilter ? FilterEvaluator.oversampledTopK(topK) : topK;
        Map<String, Object> pushdownFilter = FilterEvaluator.mergePushdownFilters(request.getFilterExpression(), request.getFilter());
        FilterExpression combinedFilter = needPostFilter
                ? FilterExpression.combine(request.getFilterExpression(), request.getFilter())
                : null;

        ObjectNode body = JsonCodec.createObjectNode();
        ArrayNode queryEmbeddings = JsonCodec.createArrayNode();
        queryEmbeddings.add(JsonCodec.valueToTree(request.getVector()));
        body.set("query_embeddings", queryEmbeddings);
        body.put("n_results", fetchTopK);
        body.set("where", where(dataset, pushdownFilter));
        ArrayNode include = JsonCodec.createArrayNode();
        include.add("documents");
        include.add("metadatas");
        include.add("distances");
        if (Boolean.TRUE.equals(request.getIncludeVector())) {
            include.add("embeddings");
        }
        body.set("include", include);

        ObjectNode response = executePost(collectionUrl("/query"), body);
        JsonNode idsNode = response == null ? null : response.get("ids");
        if (idsNode == null || !idsNode.isArray() || idsNode.isEmpty() || !idsNode.get(0).isArray()) {
            return Collections.emptyList();
        }
        JsonNode hitIds = idsNode.get(0);
        JsonNode hitDocs = arrayAt(response, "documents");
        JsonNode hitMeta = arrayAt(response, "metadatas");
        JsonNode hitDist = arrayAt(response, "distances");
        JsonNode hitEmb = arrayAt(response, "embeddings");

        List<VectorSearchResult> results = new ArrayList<VectorSearchResult>();
        for (int i = 0; i < hitIds.size(); i++) {
            Map<String, Object> metadata = toMetadataMap(hitMeta == null ? null : hitMeta.get(i));
            if (metadata != null) {
                metadata.remove(DATASET_KEY);
            }
            if (needPostFilter && !FilterEvaluator.matches(metadata, combinedFilter)) {
                continue;
            }
            JsonNode distNode = hitDist == null ? null : hitDist.get(i);
            Float distance = distNode == null || distNode.isNull() ? null : Float.valueOf(distNode.floatValue());
            JsonNode idNode = hitIds.get(i);
            JsonNode docNode = hitDocs == null ? null : hitDocs.get(i);
            results.add(VectorSearchResult.builder()
                    .id(idNode == null || idNode.isNull() ? null : idNode.asText())
                    .score(distance == null ? null : 1.0f - distance)
                    .content(docNode == null || docNode.isNull() ? null : docNode.asText())
                    .metadata(Boolean.FALSE.equals(request.getIncludeMetadata()) || metadata == null
                            ? null
                            : metadata)
                    .vector(hitEmb == null ? null : vectorValue(hitEmb.get(i)))
                    .build());
            if (needPostFilter && results.size() >= topK) {
                break;
            }
        }
        return results;
    }

    @Override
    public boolean delete(VectorDeleteRequest request) throws Exception {
        String dataset = requiredDataset(request == null ? null : request.getDataset());
        if (request == null) {
            return false;
        }
        FilterEvaluator.requireFlatDeleteSupported("ChromaVectorStore", request);
        Map<String, Object> pushdownFilter = FilterEvaluator.mergePushdownFilters(request.getFilterExpression(), request.getFilter());
        boolean hasIds = request.getIds() != null && !request.getIds().isEmpty();
        boolean hasFilter = pushdownFilter != null && !pushdownFilter.isEmpty();
        if (!request.isDeleteAll() && !hasIds && !hasFilter) {
            return false;
        }

        ObjectNode body = JsonCodec.createObjectNode();
        if (hasIds) {
            body.set("ids", JsonCodec.valueToTree(request.getIds()));
        }
        body.set("where", where(dataset, pushdownFilter));
        executePost(collectionUrl("/delete"), body);
        return true;
    }

    @Override
    public boolean exists(VectorExistsRequest request) throws Exception {
        String dataset = requiredDataset(request == null ? null : request.getDataset());
        if (request == null) {
            return false;
        }
        boolean hasIds = request.getIds() != null && !request.getIds().isEmpty();
        boolean hasFilter = request.getFilter() != null && !request.getFilter().isEmpty();
        if (!hasIds && !hasFilter) {
            return false;
        }

        ObjectNode body = JsonCodec.createObjectNode();
        if (hasIds) {
            body.set("ids", JsonCodec.valueToTree(request.getIds()));
        }
        body.set("where", where(dataset, request.getFilter()));
        body.put("limit", 1);
        body.set("include", JsonCodec.createArrayNode());

        ObjectNode response = executePost(collectionUrl("/get"), body);
        JsonNode ids = response == null ? null : response.get("ids");
        return ids != null && ids.isArray() && !ids.isEmpty();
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

    private ObjectNode where(String dataset, Map<String, Object> filter) {
        List<ObjectNode> conditions = new ArrayList<ObjectNode>();
        ObjectNode datasetCond = JsonCodec.createObjectNode();
        ObjectNode eq = JsonCodec.createObjectNode();
        eq.put("$eq", dataset);
        datasetCond.set(DATASET_KEY, eq);
        conditions.add(datasetCond);
        if (filter != null) {
            for (Map.Entry<String, Object> entry : filter.entrySet()) {
                if (entry == null || trimToNull(entry.getKey()) == null || entry.getValue() == null) {
                    continue;
                }
                ObjectNode condition = JsonCodec.createObjectNode();
                ObjectNode op = JsonCodec.createObjectNode();
                Object value = entry.getValue();
                if (value instanceof Collection) {
                    ArrayNode in = JsonCodec.createArrayNode();
                    for (Object item : (Collection<?>) value) {
                        if (item != null) {
                            in.add(JsonCodec.valueToTree(item));
                        }
                    }
                    if (in.isEmpty()) {
                        continue;
                    }
                    op.set("$in", in);
                } else {
                    op.set("$eq", JsonCodec.valueToTree(value));
                }
                condition.set(entry.getKey().trim(), op);
                conditions.add(condition);
            }
        }
        if (conditions.size() == 1) {
            return conditions.get(0);
        }
        ObjectNode where = JsonCodec.createObjectNode();
        ArrayNode andArray = JsonCodec.createArrayNode();
        for (ObjectNode cond : conditions) {
            andArray.add(cond);
        }
        where.set("$and", andArray);
        return where;
    }

    private String collectionId() throws Exception {
        if (collectionId != null) {
            return collectionId;
        }
        ObjectNode body = JsonCodec.createObjectNode();
        body.put("name", config.getCollection());
        body.put("get_or_create", Boolean.TRUE);
        ObjectNode metadata = JsonCodec.createObjectNode();
        metadata.put("hnsw:space", "cosine");
        body.set("metadata", metadata);
        ObjectNode response = executePost(baseUrl() + "/collections", body);
        JsonNode idNode = response == null ? null : response.get("id");
        String id = idNode == null || idNode.isNull() ? null : idNode.asText();
        if (id == null || id.isEmpty()) {
            throw new IOException("Chroma collection lookup returned no id");
        }
        collectionId = id;
        return id;
    }

    private String baseUrl() {
        return UrlUtils.concatUrl(config.getHost(), "api/v2/tenants",
                config.getTenant(), "databases", config.getDatabase());
    }

    private String collectionUrl(String suffix) throws Exception {
        return UrlUtils.concatUrl(baseUrl(), "collections", collectionId() + suffix);
    }

    private ObjectNode executePost(String url, ObjectNode body) throws Exception {
        Request.Builder builder = new Request.Builder()
                .url(url)
                .post(RequestBody.create(body == null ? "{}" : JsonCodec.toJson(body), JSON_MEDIA_TYPE))
                .header("accept", Constants.APPLICATION_JSON)
                .header("content-type", Constants.APPLICATION_JSON);
        if (trimToNull(config.getToken()) != null) {
            builder.header("X-Chroma-Token", config.getToken().trim());
        }

        try (Response response = okHttpClient.newCall(builder.build()).execute()) {
            ResponseBody responseBody = response.body();
            String text = responseBody == null ? "" : responseBody.string();
            if (!response.isSuccessful()) {
                throw new IOException("Chroma request failed: " + response.message()
                        + " " + abbreviate(text));
            }
            if (text.trim().isEmpty()) {
                return JsonCodec.createObjectNode();
            }
            JsonNode node = JsonCodec.readTree(text);
            return node != null && node.isObject() ? (ObjectNode) node : JsonCodec.createObjectNode();
        }
    }

    private JsonNode arrayAt(ObjectNode object, String key) {
        JsonNode outer = object == null ? null : object.get(key);
        if (outer == null || !outer.isArray() || outer.isEmpty()) {
            return null;
        }
        JsonNode inner = outer.get(0);
        return inner != null && inner.isArray() ? inner : null;
    }

    private Map<String, Object> toMetadataMap(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        return JsonCodec.mapper().convertValue(node, MAP_TYPE);
    }

    private List<Float> vectorValue(JsonNode values) {
        if (values == null || !values.isArray()) {
            return null;
        }
        List<Float> vector = new ArrayList<Float>(values.size());
        for (int i = 0; i < values.size(); i++) {
            vector.add(values.get(i).floatValue());
        }
        return vector;
    }

    private String resolveId(String id, int index) {
        String value = trimToNull(id);
        return value == null ? "id_" + index : value;
    }

    private String requiredDataset(String dataset) {
        String value = trimToNull(dataset);
        if (value == null) {
            throw new IllegalArgumentException("dataset is required");
        }
        return value;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= 200 ? text : text.substring(0, 200);
    }
}
