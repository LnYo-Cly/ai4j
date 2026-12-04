package io.github.lnyocly.ai4j.vector.store.pinecone;

import io.github.lnyocly.ai4j.constant.Constants;
import io.github.lnyocly.ai4j.vector.pinecone.PineconeDelete;
import io.github.lnyocly.ai4j.vector.pinecone.PineconeFetchResponse;
import io.github.lnyocly.ai4j.vector.pinecone.PineconeInsert;
import io.github.lnyocly.ai4j.vector.pinecone.PineconeQuery;
import io.github.lnyocly.ai4j.vector.pinecone.PineconeQueryResponse;
import io.github.lnyocly.ai4j.vector.pinecone.PineconeVectors;
import io.github.lnyocly.ai4j.vector.service.PineconeService;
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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class PineconeVectorStore implements VectorStore {

    private final PineconeService pineconeService;

    public PineconeVectorStore(PineconeService pineconeService) {
        if (pineconeService == null) {
            throw new IllegalArgumentException("pineconeService is required");
        }
        this.pineconeService = pineconeService;
    }

    @Override
    public int upsert(VectorUpsertRequest request) {
        String dataset = requiredDataset(request == null ? null : request.getDataset());
        List<VectorRecord> records = request == null || request.getRecords() == null
                ? Collections.<VectorRecord>emptyList()
                : request.getRecords();
        if (records.isEmpty()) {
            return 0;
        }

        List<PineconeVectors> vectors = new ArrayList<PineconeVectors>();
        int index = 0;
        for (VectorRecord record : records) {
            if (record == null || record.getVector() == null || record.getVector().isEmpty()) {
                index++;
                continue;
            }
            Map<String, String> metadata = stringifyMetadata(record.getMetadata());
            String content = trimToNull(record.getContent());
            if (content != null && !metadata.containsKey(Constants.METADATA_KEY)) {
                metadata.put(Constants.METADATA_KEY, content);
            }
            vectors.add(PineconeVectors.builder()
                    .id(resolveId(record.getId(), index))
                    .values(record.getVector())
                    .metadata(metadata)
                    .build());
            index++;
        }
        if (vectors.isEmpty()) {
            return 0;
        }
        return pineconeService.insert(new PineconeInsert(vectors, dataset));
    }

    @Override
    public List<VectorSearchResult> search(VectorSearchRequest request) {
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
        boolean includeMetadata = !Boolean.FALSE.equals(request.getIncludeMetadata());

        PineconeQueryResponse response = pineconeService.query(PineconeQuery.builder()
                .namespace(dataset)
                .topK(Integer.valueOf(fetchTopK))
                .filter(stringifyMetadata(pushdownFilter))
                .includeMetadata(Boolean.valueOf(needPostFilter || includeMetadata))
                .includeValues(request.getIncludeVector() == null ? Boolean.FALSE : request.getIncludeVector())
                .vector(request.getVector())
                .build());
        if (response == null || response.getMatches() == null || response.getMatches().isEmpty()) {
            return Collections.emptyList();
        }
        List<VectorSearchResult> results = new ArrayList<VectorSearchResult>();
        for (PineconeQueryResponse.Match match : response.getMatches()) {
            if (match == null) {
                continue;
            }
            Map<String, Object> metadata = objectMetadata(match.getMetadata());
            if (needPostFilter && !FilterEvaluator.matches(metadata, combinedFilter)) {
                continue;
            }
            String content = metadata == null ? null : stringValue(metadata.get(Constants.METADATA_KEY));
            results.add(VectorSearchResult.builder()
                    .id(match.getId())
                    .score(match.getScore())
                    .content(content)
                    .vector(match.getValues())
                    .metadata(includeMetadata ? metadata : Collections.<String, Object>emptyMap())
                    .build());
            if (needPostFilter && results.size() >= topK) {
                break;
            }
        }
        return results;
    }

    @Override
    public boolean exists(VectorExistsRequest request) {
        String dataset = requiredDataset(request == null ? null : request.getDataset());
        if (request == null || request.getIds() == null || request.getIds().isEmpty()) {
            return false;
        }
        PineconeFetchResponse response = pineconeService.fetch(request.getIds(), dataset);
        return response != null && response.getVectors() != null && !response.getVectors().isEmpty();
    }

    @Override
    public boolean delete(VectorDeleteRequest request) {
        String dataset = requiredDataset(request == null ? null : request.getDataset());
        if (request == null) {
            return false;
        }
        FilterEvaluator.requireFlatDeleteSupported("PineconeVectorStore", request);
        Map<String, Object> pushdownFilter = FilterEvaluator.mergePushdownFilters(request.getFilterExpression(), request.getFilter());
        Map<String, String> serializedFilter = stringifyMetadata(pushdownFilter);
        boolean hasIds = request.getIds() != null && !request.getIds().isEmpty();
        if (!request.isDeleteAll() && pushdownFilter != null && !pushdownFilter.isEmpty()
                && (serializedFilter == null || serializedFilter.size() < pushdownFilter.size())) {
            throw new UnsupportedOperationException(
                    "PineconeVectorStore.delete() cannot drop blank/unserializable filter values");
        }
        if (!hasIds && !request.isDeleteAll() && (serializedFilter == null || serializedFilter.isEmpty())) {
            return false;
        }
        return pineconeService.delete(PineconeDelete.builder()
                .ids(request.getIds())
                .deleteAll(request.isDeleteAll())
                .namespace(dataset)
                .filter(serializedFilter)
                .build());
    }

    @Override
    public VectorStoreCapabilities capabilities() {
        return VectorStoreCapabilities.builder()
                .dataset(true)
                .metadataFilter(true)
                .idLookup(true)
                .deleteByFilter(true)
                .returnStoredVector(true)
                .build();
    }

    private String requiredDataset(String dataset) {
        String value = trimToNull(dataset);
        if (value == null) {
            throw new IllegalArgumentException("dataset is required");
        }
        return value;
    }

    private String resolveId(String id, int index) {
        String value = trimToNull(id);
        return value == null ? "id_" + index : value;
    }

    private Map<String, String> stringifyMetadata(Map<String, ?> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return null;
        }
        Map<String, String> result = new LinkedHashMap<String, String>();
        for (Map.Entry<String, ?> entry : metadata.entrySet()) {
            if (entry == null || entry.getKey() == null) {
                continue;
            }
            String value = stringValue(entry.getValue());
            if (value != null) {
                result.put(entry.getKey(), value);
            }
        }
        return result.isEmpty() ? null : result;
    }

    private Map<String, Object> objectMetadata(Map<String, String> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, String> entry : metadata.entrySet()) {
            if (entry != null && entry.getKey() != null) {
                result.put(entry.getKey(), entry.getValue());
            }
        }
        return result;
    }

    private String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        return text.isEmpty() ? null : text;
    }
}
