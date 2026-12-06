package io.github.lnyocly.ai4j.rag.pipeline;

import io.github.lnyocly.ai4j.memory.ChatMemoryItem;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * Unified request object for end-to-end grounded RAG question answering ({@link RagPipeline#ask} and
 * {@link RagPipeline#askStream}).
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class RagAskRequest {

    private String query;

    private String dataset;

    private String embeddingModel;

    private Map<String, Object> filter;

    private FilterExpression filterExpression;

    private List<RagMediaRef> queryImages;

    private List<String> entityHints;

    /**
     * Optional per-request multi-hop retrieval budget when backed by {@code MultiHopRagService}.
     * Null uses the service default; values &lt;= 1 force single-hop retrieval.
     */
    private Integer maxHops;

    private List<ChatMemoryItem> history;

    private Integer topK;

    private Integer finalTopK;

    private Float minScore;

    private Float minLexicalScore;

    private Float minRerankScore;

    private Float confidenceThreshold;

    private String systemPrompt;

    private String model;

    private Float temperature;

    private Integer maxTokens;

    private String abstentionMessage;

    private String disambiguationPromptTemplate;

    @Builder.Default
    private boolean includeTrace = true;

    /**
     * Converts this ask request into a retrieval {@link RagQuery}.
     */
    public RagQuery toRagQuery() {
        RagQuery.RagQueryBuilder builder = RagQuery.builder()
                .query(query)
                .dataset(dataset)
                .embeddingModel(embeddingModel)
                .filter(filter)
                .filterExpression(filterExpression)
                .queryImages(queryImages)
                .entityHints(entityHints)
                .maxHops(maxHops)
                .history(history)
                .finalTopK(finalTopK)
                .minScore(minScore)
                .minLexicalScore(minLexicalScore)
                .minRerankScore(minRerankScore)
                .confidenceThreshold(confidenceThreshold)
                .includeCitations(true)
                .includeTrace(includeTrace);
        if (topK != null) {
            builder.topK(topK);
        }
        return builder.build();
    }
}
