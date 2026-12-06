package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingObject;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.vector.store.VectorSearchRequest;
import io.github.lnyocly.ai4j.vector.store.VectorSearchResult;
import io.github.lnyocly.ai4j.vector.store.VectorStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class DenseRetriever implements Retriever {

    private final IEmbeddingService embeddingService;
    private final VectorStore vectorStore;
    private final String defaultEmbeddingModel;
    private final EmbeddingInputAdapter embeddingInputAdapter;
    private final TextRedactor textRedactor;

    public DenseRetriever(IEmbeddingService embeddingService, VectorStore vectorStore) {
        this(embeddingService, vectorStore, null, EmbeddingInputAdapter.textOnly(), TextRedactor.noop());
    }

    public DenseRetriever(IEmbeddingService embeddingService, VectorStore vectorStore, String defaultEmbeddingModel) {
        this(embeddingService, vectorStore, defaultEmbeddingModel, EmbeddingInputAdapter.textOnly(), TextRedactor.noop());
    }

    public DenseRetriever(IEmbeddingService embeddingService,
                          VectorStore vectorStore,
                          String defaultEmbeddingModel,
                          EmbeddingInputAdapter embeddingInputAdapter) {
        this(embeddingService, vectorStore, defaultEmbeddingModel, embeddingInputAdapter, TextRedactor.noop());
    }

    public DenseRetriever(IEmbeddingService embeddingService,
                          VectorStore vectorStore,
                          String defaultEmbeddingModel,
                          EmbeddingInputAdapter embeddingInputAdapter,
                          TextRedactor textRedactor) {
        if (embeddingService == null) {
            throw new IllegalArgumentException("embeddingService is required");
        }
        if (vectorStore == null) {
            throw new IllegalArgumentException("vectorStore is required");
        }
        this.embeddingService = embeddingService;
        this.vectorStore = vectorStore;
        this.defaultEmbeddingModel = defaultEmbeddingModel;
        this.embeddingInputAdapter = embeddingInputAdapter == null ? EmbeddingInputAdapter.textOnly() : embeddingInputAdapter;
        this.textRedactor = textRedactor == null ? TextRedactor.noop() : textRedactor;
    }

    @Override
    public List<RagHit> retrieve(RagQuery query) throws Exception {
        if (query == null) {
            return Collections.emptyList();
        }
        boolean hasText = query.getQuery() != null && !query.getQuery().trim().isEmpty();
        boolean hasMultimodalImages = embeddingInputAdapter.supportsMultimodal()
                && query.getQueryImages() != null
                && !query.getQueryImages().isEmpty();
        if (!hasText && !hasMultimodalImages) {
            return Collections.emptyList();
        }
        String embeddingModel = RagHitSupport.firstNonBlank(query.getEmbeddingModel(), defaultEmbeddingModel);
        if (embeddingModel == null) {
            throw new IllegalArgumentException("embeddingModel is required");
        }

        RagQuery effectiveQuery = redactQuery(query);
        Embedding embeddingRequest = embeddingInputAdapter.buildQueryRequest(embeddingModel, effectiveQuery);
        EmbeddingResponse response = embeddingService.embedding(embeddingRequest);
        List<EmbeddingObject> data = response == null ? null : response.getData();
        if (data == null || data.isEmpty() || data.get(0) == null || data.get(0).getEmbedding() == null) {
            throw new IllegalStateException("Failed to generate query embedding");
        }

        Integer effectiveTopK = query.getTopK() == null || query.getTopK().intValue() <= 0
                ? Integer.valueOf(5)
                : query.getTopK();
        List<VectorSearchResult> searchResults = vectorStore.search(VectorSearchRequest.builder()
                .dataset(query.getDataset())
                .vector(data.get(0).getEmbedding())
                .topK(effectiveTopK)
                .filter(query.getFilter())
                .filterExpression(query.getFilterExpression())
                .includeMetadata(Boolean.TRUE)
                .includeVector(Boolean.FALSE)
                .build());
        if (searchResults == null || searchResults.isEmpty()) {
            return Collections.emptyList();
        }
        List<RagHit> hits = new ArrayList<RagHit>(searchResults.size());
        for (VectorSearchResult result : searchResults) {
            if (result == null) {
                continue;
            }
            if (query.getMinScore() != null && result.getScore() != null && result.getScore() < query.getMinScore()) {
                continue;
            }
            RagHit hit = RagHitSupport.fromVectorSearchResult(result);
            if (hit != null) {
                hits.add(hit);
            }
        }
        return RagHitSupport.prepareRetrievedHits(hits, retrieverSource());
    }

    @Override
    public String retrieverSource() {
        return "dense";
    }

    private RagQuery redactQuery(RagQuery query) {
        if (query == null || query.getQuery() == null) {
            return query;
        }
        String redacted = textRedactor.redact(query.getQuery());
        if (query.getQuery().equals(redacted)) {
            return query;
        }
        return query.toBuilder().query(redacted).build();
    }
}
