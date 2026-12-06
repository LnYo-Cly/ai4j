package io.github.lnyocly.ai4j.rag;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.config.ElasticsearchConfig;
import io.github.lnyocly.ai4j.constant.Constants;
import io.github.lnyocly.ai4j.network.UrlUtils;
import io.github.lnyocly.ai4j.service.Configuration;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Elasticsearch-backed {@link LexicalIndexStore} executing bulk upserts, {@code _delete_by_query},
 * and BM25 full-text {@code _search} with native {@link FilterExpression} translation to ES {@code bool}
 * queries ({@code term}, {@code terms}, {@code range}, {@code must_not}, {@code should}).
 */
public class ElasticsearchLexicalIndexStore implements LexicalIndexStore {

    private static final MediaType JSON_MEDIA_TYPE = MediaType.get(Constants.APPLICATION_JSON);
    private static final MediaType NDJSON_MEDIA_TYPE = MediaType.get("application/x-ndjson");
    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE =
            new TypeReference<LinkedHashMap<String, Object>>() {
            };

    private final ElasticsearchConfig config;
    private final OkHttpClient okHttpClient;
    private volatile boolean indexEnsured = false;

    public ElasticsearchLexicalIndexStore(Configuration configuration) {
        this(configuration, configuration == null ? null : configuration.getElasticsearchConfig());
    }

    public ElasticsearchLexicalIndexStore(Configuration configuration, ElasticsearchConfig config) {
        this(configuration == null ? null : configuration.getOkHttpClient(), config);
    }

    public ElasticsearchLexicalIndexStore(OkHttpClient okHttpClient, ElasticsearchConfig config) {
        if (okHttpClient == null) {
            throw new IllegalArgumentException("OkHttpClient is required");
        }
        if (config == null) {
            throw new IllegalArgumentException("elasticsearchConfig is required");
        }
        this.okHttpClient = okHttpClient;
        this.config = config;
    }

    @Override
    public int upsert(String dataset, List<RagChunk> chunks) throws Exception {
        String safeDataset = requiredDataset(dataset);
        if (chunks == null || chunks.isEmpty()) {
            return 0;
        }
        ensureIndex();

        StringBuilder ndjson = new StringBuilder();
        int count = 0;
        for (RagChunk chunk : chunks) {
            if (chunk == null || isBlank(chunk.getContent())) {
                continue;
            }
            String chunkId = resolveChunkId(chunk);
            ObjectNode action = JsonCodec.createObjectNode();
            ObjectNode meta = JsonCodec.createObjectNode();
            meta.put("_id", esDocumentId(safeDataset, chunkId));
            action.set("index", meta);
            ndjson.append(JsonCodec.toJson(action)).append('\n');
            ndjson.append(JsonCodec.toJson(toDocument(safeDataset, chunkId, chunk))).append('\n');
            count++;
        }
        if (count == 0) {
            return 0;
        }
        String bulkResponse = execute(url("/_bulk?refresh=true"), ndjson.toString(), NDJSON_MEDIA_TYPE);
        verifyBulkResponse(bulkResponse);
        return count;
    }

    @Override
    public boolean deleteByDocument(String dataset, String documentId) throws Exception {
        String safeDataset = requiredDataset(dataset);
        if (isBlank(documentId)) {
            return false;
        }
        ArrayNode filter = JsonCodec.createArrayNode();
        filter.add(termClause("dataset", safeDataset));
        filter.add(termClause("documentId", documentId.trim()));
        return executeDeleteByQuery(filter);
    }

    @Override
    public boolean deleteByIds(String dataset, List<String> chunkIds) throws Exception {
        String safeDataset = requiredDataset(dataset);
        if (chunkIds == null || chunkIds.isEmpty()) {
            return false;
        }
        List<String> scopedIds = new ArrayList<String>(chunkIds.size());
        for (String chunkId : chunkIds) {
            if (!isBlank(chunkId)) {
                scopedIds.add(esDocumentId(safeDataset, chunkId.trim()));
            }
        }
        if (scopedIds.isEmpty()) {
            return false;
        }
        ArrayNode filter = JsonCodec.createArrayNode();
        filter.add(termClause("dataset", safeDataset));
        ObjectNode idsBody = JsonCodec.createObjectNode();
        idsBody.set("_id", JsonCodec.valueToTree(scopedIds));
        ObjectNode terms = JsonCodec.createObjectNode();
        terms.set("terms", idsBody);
        filter.add(terms);
        return executeDeleteByQuery(filter);
    }

    @Override
    public boolean deleteDataset(String dataset) throws Exception {
        String safeDataset = requiredDataset(dataset);
        ArrayNode filter = JsonCodec.createArrayNode();
        filter.add(termClause("dataset", safeDataset));
        return executeDeleteByQuery(filter);
    }

    @Override
    public List<RagHit> search(RagQuery query) throws Exception {
        if (query == null || isBlank(query.getQuery())) {
            return Collections.emptyList();
        }
        String safeDataset = requiredDataset(query.getDataset());
        int topK = query.getTopK() == null || query.getTopK() <= 0 ? 10 : query.getTopK().intValue();

        ObjectNode multiMatch = JsonCodec.createObjectNode();
        multiMatch.put("query", query.getQuery().trim());
        ArrayNode fields = JsonCodec.createArrayNode();
        fields.add("title^2");
        fields.add("sectionTitle^1.5");
        fields.add("content");
        multiMatch.set("fields", fields);
        multiMatch.put("type", "best_fields");
        ObjectNode matchClause = JsonCodec.createObjectNode();
        matchClause.set("multi_match", multiMatch);

        ArrayNode must = JsonCodec.createArrayNode();
        must.add(matchClause);

        ArrayNode filter = JsonCodec.createArrayNode();
        filter.add(termClause("dataset", safeDataset));
        FilterExpression combined = FilterExpression.combine(query.getFilterExpression(), query.getFilter());
        if (combined != null) {
            filter.add(toEsQuery(combined));
        }

        ObjectNode bool = JsonCodec.createObjectNode();
        bool.set("must", must);
        bool.set("filter", filter);
        ObjectNode queryNode = JsonCodec.createObjectNode();
        queryNode.set("bool", bool);

        ObjectNode body = JsonCodec.createObjectNode();
        body.put("size", topK);
        if (query.getMinLexicalScore() != null) {
            body.put("min_score", query.getMinLexicalScore().floatValue());
        }
        body.set("query", queryNode);

        ObjectNode response = executePostAllowMissingIndex(url("/_search"), body);
        if (response == null) {
            return Collections.emptyList();
        }
        JsonNode hitsNode = response.get("hits");
        JsonNode hitList = hitsNode == null ? null : hitsNode.get("hits");
        if (hitList == null || !hitList.isArray() || hitList.isEmpty()) {
            return Collections.emptyList();
        }

        Float minLexicalScore = query.getMinLexicalScore();
        List<RagHit> hits = new ArrayList<RagHit>(hitList.size());
        for (int i = 0; i < hitList.size(); i++) {
            JsonNode item = hitList.get(i);
            if (item == null || !item.isObject()) {
                continue;
            }
            JsonNode scoreNode = item.get("_score");
            Float score = scoreNode == null || scoreNode.isNull() ? null : Float.valueOf(scoreNode.floatValue());
            if (minLexicalScore != null && score != null && score.floatValue() < minLexicalScore.floatValue()) {
                continue;
            }
            RagHit hit = fromEsHit(item, score);
            if (hit != null) {
                hits.add(hit);
            }
        }
        return RagHitSupport.prepareRetrievedHits(hits, "bm25");
    }

    /**
     * Translates a {@link FilterExpression} AST into an Elasticsearch Query DSL clause.
     */
    ObjectNode toEsQuery(FilterExpression expr) {
        FilterExpression.Operator op = expr.getOperator();
        if (op == FilterExpression.Operator.AND) {
            ArrayNode clauses = JsonCodec.createArrayNode();
            for (FilterExpression child : expr.getChildren()) {
                if (child != null) {
                    clauses.add(toEsQuery(child));
                }
            }
            ObjectNode bool = JsonCodec.createObjectNode();
            bool.set("filter", clauses);
            ObjectNode wrapper = JsonCodec.createObjectNode();
            wrapper.set("bool", bool);
            return wrapper;
        }
        if (op == FilterExpression.Operator.OR) {
            ArrayNode should = JsonCodec.createArrayNode();
            for (FilterExpression child : expr.getChildren()) {
                if (child != null) {
                    should.add(toEsQuery(child));
                }
            }
            if (should.isEmpty()) {
                return matchNone();
            }
            ObjectNode bool = JsonCodec.createObjectNode();
            bool.set("should", should);
            bool.put("minimum_should_match", 1);
            ObjectNode wrapper = JsonCodec.createObjectNode();
            wrapper.set("bool", bool);
            return wrapper;
        }
        if (op == FilterExpression.Operator.NOT) {
            if (expr.getChildren().isEmpty() || expr.getChildren().get(0) == null) {
                return matchNone();
            }
            ArrayNode mustNot = JsonCodec.createArrayNode();
            mustNot.add(toEsQuery(expr.getChildren().get(0)));
            ObjectNode bool = JsonCodec.createObjectNode();
            bool.set("must_not", mustNot);
            ObjectNode wrapper = JsonCodec.createObjectNode();
            wrapper.set("bool", bool);
            return wrapper;
        }

        String field = "metadata." + expr.getField();
        if (op == FilterExpression.Operator.EQ) {
            if (expr.getValue() == null) {
                return matchNone();
            }
            return termClause(field, expr.getValue());
        }
        if (op == FilterExpression.Operator.NE) {
            if (expr.getValue() == null) {
                return existsClause(field);
            }
            ArrayNode filter = JsonCodec.createArrayNode();
            filter.add(existsClause(field));
            ArrayNode mustNot = JsonCodec.createArrayNode();
            mustNot.add(termClause(field, expr.getValue()));
            ObjectNode bool = JsonCodec.createObjectNode();
            bool.set("filter", filter);
            bool.set("must_not", mustNot);
            ObjectNode wrapper = JsonCodec.createObjectNode();
            wrapper.set("bool", bool);
            return wrapper;
        }
        if (op == FilterExpression.Operator.IN || op == FilterExpression.Operator.CONTAINS_ANY) {
            ArrayNode values = JsonCodec.createArrayNode();
            for (Object item : expr.getValues()) {
                if (item != null) {
                    values.add(JsonCodec.valueToTree(item));
                }
            }
            if (values.isEmpty()) {
                return matchNone();
            }
            ObjectNode fieldObj = JsonCodec.createObjectNode();
            fieldObj.set(field, values);
            ObjectNode terms = JsonCodec.createObjectNode();
            terms.set("terms", fieldObj);
            return terms;
        }
        if (op == FilterExpression.Operator.GT
                || op == FilterExpression.Operator.GTE
                || op == FilterExpression.Operator.LT
                || op == FilterExpression.Operator.LTE) {
            if (expr.getValue() == null) {
                return matchNone();
            }
            String boundKey;
            if (op == FilterExpression.Operator.GT) {
                boundKey = "gt";
            } else if (op == FilterExpression.Operator.GTE) {
                boundKey = "gte";
            } else if (op == FilterExpression.Operator.LT) {
                boundKey = "lt";
            } else {
                boundKey = "lte";
            }
            ObjectNode bounds = JsonCodec.createObjectNode();
            bounds.set(boundKey, JsonCodec.valueToTree(expr.getValue()));
            ObjectNode fieldObj = JsonCodec.createObjectNode();
            fieldObj.set(field, bounds);
            ObjectNode range = JsonCodec.createObjectNode();
            range.set("range", fieldObj);
            return range;
        }
        return matchNone();
    }

    private ObjectNode matchNone() {
        ObjectNode matchNone = JsonCodec.createObjectNode();
        matchNone.set("match_none", JsonCodec.createObjectNode());
        return matchNone;
    }

    private ObjectNode existsClause(String field) {
        ObjectNode body = JsonCodec.createObjectNode();
        body.put("field", field);
        ObjectNode exists = JsonCodec.createObjectNode();
        exists.set("exists", body);
        return exists;
    }

    private ObjectNode termClause(String field, Object value) {
        ObjectNode body = JsonCodec.createObjectNode();
        body.set(field, JsonCodec.valueToTree(value));
        ObjectNode term = JsonCodec.createObjectNode();
        term.set("term", body);
        return term;
    }

    private boolean executeDeleteByQuery(ArrayNode filter) throws Exception {
        ObjectNode bool = JsonCodec.createObjectNode();
        bool.set("filter", filter);
        ObjectNode boolQuery = JsonCodec.createObjectNode();
        boolQuery.set("bool", bool);
        ObjectNode body = JsonCodec.createObjectNode();
        body.set("query", boolQuery);
        String response = executeAllowMissingIndex(
                url("/_delete_by_query?refresh=true&conflicts=proceed"),
                JsonCodec.toJson(body),
                JSON_MEDIA_TYPE);
        return response != null;
    }

    private ObjectNode toDocument(String dataset, String chunkId, RagChunk chunk) {
        ObjectNode doc = JsonCodec.createObjectNode();
        doc.put("chunkId", chunkId);
        doc.put("dataset", dataset);
        if (!isBlank(chunk.getDocumentId())) {
            doc.put("documentId", chunk.getDocumentId().trim());
        }
        if (!isBlank(chunk.getParentChunkId())) {
            doc.put("parentChunkId", chunk.getParentChunkId().trim());
        }
        if (chunk.getChunkRole() != null) {
            doc.put("chunkRole", chunk.getChunkRole().name());
        }
        doc.put("content", chunk.getContent());
        if (!isBlank(chunk.getDisplayContent())) {
            doc.put("displayContent", chunk.getDisplayContent());
        }
        if (chunk.getChunkIndex() != null) {
            doc.put("chunkIndex", chunk.getChunkIndex().intValue());
        }
        if (chunk.getPageNumber() != null) {
            doc.put("pageNumber", chunk.getPageNumber().intValue());
        }
        if (chunk.getPageEnd() != null) {
            doc.put("pageEnd", chunk.getPageEnd().intValue());
        }
        if (!isBlank(chunk.getSectionTitle())) {
            doc.put("sectionTitle", chunk.getSectionTitle());
        }
        if (chunk.getSectionPath() != null && !chunk.getSectionPath().isEmpty()) {
            doc.set("sectionPath", JsonCodec.valueToTree(chunk.getSectionPath()));
        }
        if (chunk.getCharStart() != null) {
            doc.put("charStart", chunk.getCharStart().intValue());
        }
        if (chunk.getCharEnd() != null) {
            doc.put("charEnd", chunk.getCharEnd().intValue());
        }
        if (chunk.getBboxes() != null && !chunk.getBboxes().isEmpty()) {
            doc.set("bboxes", JsonCodec.valueToTree(chunk.getBboxes()));
        }
        if (chunk.getMediaRefs() != null && !chunk.getMediaRefs().isEmpty()) {
            doc.set("mediaRefs", JsonCodec.valueToTree(chunk.getMediaRefs()));
        }
        if (chunk.getEntityKeys() != null && !chunk.getEntityKeys().isEmpty()) {
            doc.set("entityKeys", JsonCodec.valueToTree(chunk.getEntityKeys()));
        }
        Map<String, Object> metadata = RagHitSupport.effectiveMetadata(chunk, dataset);
        String title = extractTitle(metadata);
        if (title != null) {
            doc.put("title", title);
        }
        if (!metadata.isEmpty()) {
            doc.set("metadata", JsonCodec.valueToTree(metadata));
        }
        return doc;
    }

    private String extractTitle(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return null;
        }
        String title = RagHitSupport.firstNonBlank(
                RagHitSupport.metadataString(metadata, "title"),
                RagHitSupport.metadataString(metadata, "docTitle"),
                RagHitSupport.metadataString(metadata, "documentTitle"));
        return isBlank(title) ? null : title.trim();
    }

    private RagHit fromEsHit(JsonNode item, Float score) {
        JsonNode src = item.get("_source");
        if (src == null || !src.isObject()) {
            return null;
        }
        JsonNode metaNode = src.get("metadata");
        Map<String, Object> metadata = metaNode != null && metaNode.isObject()
                ? JsonCodec.mapper().convertValue(metaNode, MAP_TYPE)
                : Collections.<String, Object>emptyMap();
        String id = textOrNull(src.get("chunkId"));
        if (id == null) {
            id = textOrNull(item.get("_id"));
        }
        RagChunk chunk = RagChunk.builder()
                .chunkId(id)
                .documentId(textOrNull(src.get("documentId")))
                .parentChunkId(textOrNull(src.get("parentChunkId")))
                .chunkRole(RagHitSupport.parseChunkRole(textOrNull(src.get("chunkRole"))))
                .content(textOrNull(src.get("content")))
                .displayContent(textOrNull(src.get("displayContent")))
                .chunkIndex(intOrNull(src.get("chunkIndex")))
                .pageNumber(intOrNull(src.get("pageNumber")))
                .pageEnd(intOrNull(src.get("pageEnd")))
                .sectionTitle(textOrNull(src.get("sectionTitle")))
                .sectionPath(src.hasNonNull("sectionPath") ? RagHitSupport.parseStringList(JsonCodec.mapper().convertValue(src.get("sectionPath"), Object.class)) : null)
                .charStart(intOrNull(src.get("charStart")))
                .charEnd(intOrNull(src.get("charEnd")))
                .bboxes(src.hasNonNull("bboxes") ? RagHitSupport.parseBoundingBoxes(JsonCodec.mapper().convertValue(src.get("bboxes"), Object.class)) : null)
                .mediaRefs(src.hasNonNull("mediaRefs") ? RagHitSupport.parseMediaRefs(JsonCodec.mapper().convertValue(src.get("mediaRefs"), Object.class)) : null)
                .entityKeys(src.hasNonNull("entityKeys") ? RagHitSupport.parseStringList(JsonCodec.mapper().convertValue(src.get("entityKeys"), Object.class)) : null)
                .metadata(metadata)
                .build();
        return RagHitSupport.fromChunk(chunk, score);
    }

    private void ensureIndex() throws Exception {
        if (indexEnsured) {
            return;
        }
        Request.Builder head = new Request.Builder().url(indexUrl()).head();
        applyAuth(head);
        try (Response response = okHttpClient.newCall(head.build()).execute()) {
            if (response.isSuccessful()) {
                indexEnsured = true;
                return;
            }
            if (response.code() != 404) {
                throw new IOException("Elasticsearch lexical index check failed: " + response.message());
            }
        }

        ObjectNode properties = JsonCodec.createObjectNode();
        properties.set("chunkId", typedField("keyword"));
        properties.set("dataset", typedField("keyword"));
        properties.set("documentId", typedField("keyword"));
        properties.set("parentChunkId", typedField("keyword"));
        properties.set("chunkRole", typedField("keyword"));
        properties.set("content", typedField("text"));
        ObjectNode displayContent = typedField("text");
        displayContent.put("index", Boolean.FALSE);
        properties.set("displayContent", displayContent);
        properties.set("title", typedField("text"));
        properties.set("sectionTitle", typedField("text"));
        properties.set("sectionPath", typedField("keyword"));
        properties.set("entityKeys", typedField("keyword"));
        properties.set("bboxes", disabledObjectField());
        properties.set("mediaRefs", disabledObjectField());
        properties.set("metadata", typedField("object"));

        ArrayNode dynamicTemplates = JsonCodec.createArrayNode();
        ObjectNode stringTemplateRule = JsonCodec.createObjectNode();
        stringTemplateRule.put("path_match", "metadata.*");
        stringTemplateRule.put("match_mapping_type", "string");
        stringTemplateRule.set("mapping", typedField("keyword"));
        ObjectNode stringTemplate = JsonCodec.createObjectNode();
        stringTemplate.set("metadata_strings_as_keyword", stringTemplateRule);
        dynamicTemplates.add(stringTemplate);

        ObjectNode mappings = JsonCodec.createObjectNode();
        mappings.set("dynamic_templates", dynamicTemplates);
        mappings.set("properties", properties);
        ObjectNode body = JsonCodec.createObjectNode();
        body.set("mappings", mappings);

        Request.Builder put = new Request.Builder()
                .url(indexUrl())
                .put(RequestBody.create(JsonCodec.toJson(body), JSON_MEDIA_TYPE));
        applyAuth(put);
        try (Response response = okHttpClient.newCall(put.build()).execute()) {
            if (!response.isSuccessful() && response.code() != 400) {
                throw new IOException("Elasticsearch lexical index creation failed: " + response.message());
            }
        }
        indexEnsured = true;
    }

    private ObjectNode typedField(String type) {
        ObjectNode node = JsonCodec.createObjectNode();
        node.put("type", type);
        return node;
    }

    private ObjectNode disabledObjectField() {
        ObjectNode node = JsonCodec.createObjectNode();
        node.put("type", "object");
        node.put("enabled", Boolean.FALSE);
        return node;
    }

    private String indexUrl() {
        return UrlUtils.concatUrl(config.getHost(), config.getIndexName());
    }

    private String url(String suffix) {
        return UrlUtils.concatUrl(indexUrl(), suffix);
    }

    private void applyAuth(Request.Builder builder) {
        if (!isBlank(config.getApiKey())) {
            builder.header("Authorization", "ApiKey " + config.getApiKey().trim());
        } else if (!isBlank(config.getUsername())) {
            String credentials = config.getUsername().trim() + ":"
                    + (config.getPassword() == null ? "" : config.getPassword());
            builder.header("Authorization", "Basic "
                    + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
        }
    }

    private ObjectNode executePostAllowMissingIndex(String url, ObjectNode body) throws Exception {
        String text = executeAllowMissingIndex(url, body == null ? "{}" : JsonCodec.toJson(body), JSON_MEDIA_TYPE);
        if (text == null) {
            return null;
        }
        if (text.trim().isEmpty()) {
            return JsonCodec.createObjectNode();
        }
        JsonNode node = JsonCodec.readTree(text);
        return node != null && node.isObject() ? (ObjectNode) node : JsonCodec.createObjectNode();
    }

    private String execute(String url, String payload, MediaType mediaType) throws Exception {
        return executeInternal(url, payload, mediaType, false);
    }

    private String executeAllowMissingIndex(String url, String payload, MediaType mediaType) throws Exception {
        return executeInternal(url, payload, mediaType, true);
    }

    private String executeInternal(String url, String payload, MediaType mediaType, boolean allowMissingIndex) throws Exception {
        Request.Builder builder = new Request.Builder()
                .url(url)
                .post(RequestBody.create(payload, mediaType))
                .header("accept", Constants.APPLICATION_JSON)
                .header("content-type", mediaType.toString());
        applyAuth(builder);
        try (Response response = okHttpClient.newCall(builder.build()).execute()) {
            ResponseBody responseBody = response.body();
            String text = responseBody == null ? "" : responseBody.string();
            if (!response.isSuccessful()) {
                if (allowMissingIndex && isMissingIndexResponse(response.code(), text)) {
                    indexEnsured = false;
                    return null;
                }
                throw new IOException("Elasticsearch lexical request failed (" + response.code() + "): "
                        + response.message() + " " + abbreviate(text));
            }
            return text;
        }
    }

    private boolean isMissingIndexResponse(int statusCode, String responseText) {
        if (statusCode == 404) {
            return true;
        }
        return responseText != null && responseText.contains("index_not_found_exception");
    }

    private void verifyBulkResponse(String responseText) throws IOException {
        if (isBlank(responseText)) {
            return;
        }
        JsonNode root = JsonCodec.readTree(responseText);
        if (root == null || !root.path("errors").asBoolean(false)) {
            return;
        }
        String detail = abbreviate(responseText);
        JsonNode items = root.get("items");
        if (items != null && items.isArray()) {
            for (int i = 0; i < items.size(); i++) {
                JsonNode entry = items.get(i);
                if (entry != null && entry.isObject() && entry.fields().hasNext()) {
                    JsonNode opNode = entry.fields().next().getValue();
                    JsonNode errNode = opNode == null ? null : opNode.get("error");
                    if (errNode != null && !errNode.isNull()) {
                        detail = abbreviate(errNode.toString());
                        break;
                    }
                }
            }
        }
        throw new IOException("Elasticsearch lexical bulk upsert reported item errors: " + detail);
    }

    static String esDocumentId(String dataset, String chunkId) {
        String scoped = dataset.length() + ":" + dataset + ":" + chunkId;
        if (scoped.getBytes(StandardCharsets.UTF_8).length <= 512) {
            return scoped;
        }
        return "sha256:" + sha256Hex(scoped);
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                String hex = Integer.toHexString(b & 0xff);
                if (hex.length() == 1) {
                    sb.append('0');
                }
                sb.append(hex);
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }

    private String resolveChunkId(RagChunk chunk) {
        if (!isBlank(chunk.getChunkId())) {
            return chunk.getChunkId().trim();
        }
        if (!isBlank(chunk.getDocumentId()) && chunk.getChunkIndex() != null) {
            return chunk.getDocumentId().trim() + "#" + chunk.getChunkIndex();
        }
        return UUID.randomUUID().toString();
    }

    private String requiredDataset(String dataset) {
        if (isBlank(dataset)) {
            throw new IllegalArgumentException("dataset is required");
        }
        return dataset.trim();
    }

    private String textOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String text = node.asText();
        return text == null || text.trim().isEmpty() ? null : text;
    }

    private Integer intOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        return Integer.valueOf(node.intValue());
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= 200 ? text : text.substring(0, 200);
    }
}
