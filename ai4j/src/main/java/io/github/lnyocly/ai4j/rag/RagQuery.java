package io.github.lnyocly.ai4j.rag;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import io.github.lnyocly.ai4j.memory.ChatMemoryItem;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;

import java.util.List;
import java.util.Map;

@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class RagQuery {

    private String query;

    private String dataset;

    private String embeddingModel;

    /**
     * Optional retrieval candidate count. Null delegates to the service/retriever default (5 in
     * {@link DefaultRagService}, or {@code ai.rag.retrieval.top-k} in Spring Boot auto-configuration).
     */
    private Integer topK;

    private Integer finalTopK;

    /**
     * Optional minimum retrieval score. Hits whose dense retriever score is
     * below this value are dropped before fusion/rerank. Null means no
     * threshold.
     */
    private Float minScore;

    /**
     * Optional minimum lexical (BM25 / full-text) retrieval score. Hits whose lexical
     * retriever score is below this value are dropped before fusion/rerank. Null means
     * no lexical threshold (separate from {@link #minScore}, which applies only to dense retrieval).
     */
    private Float minLexicalScore;

    /**
     * Optional minimum rerank relevance score applied after reranking to filter out
     * low-relevance noise before assembling LLM context.
     */
    private Float minRerankScore;

    private Map<String, Object> filter;

    /**
     * Expressive metadata filter AST (multi-role ACLs, validity ranges, boolean logic).
     * Combined with {@link #filter} via logical AND when both are present.
     */
    private FilterExpression filterExpression;

    /** Optional query images for multimodal embedding / multimodal reranking. */
    private List<RagMediaRef> queryImages;

    /** Optional explicit entity/product-model hints (e.g. ["XR-3000 Pro"]). */
    private List<String> entityHints;

    /**
     * Optional per-query multi-hop budget override when using a multi-hop {@link RagService}.
     * Null uses the service default; values &lt;= 1 force single-hop retrieval.
     */
    private Integer maxHops;

    /** Optional threshold for determining LOW_CONFIDENCE status when hits fall short. */
    private Float confidenceThreshold;

    /** Whether parent chunk expansion should run when a parent chunk store is configured. */
    @Builder.Default
    private boolean expandParent = true;

    /**
     * Optional conversation history for conversational RAG query rewrite.
     */
    private List<ChatMemoryItem> history;

    @Builder.Default
    private String delimiter = "\n\n";

    @Builder.Default
    private boolean includeCitations = true;

    @Builder.Default
    private boolean includeTrace = true;

    /**
     * Optional real-time stage progress listener notified as plan/retrieve/rerank/assemble
     * stages begin and complete. Excluded from JSON serialization.
     */
    @JsonIgnore
    private transient RagStageListener stageListener;
}
