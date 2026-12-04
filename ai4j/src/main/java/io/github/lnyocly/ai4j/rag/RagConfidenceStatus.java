package io.github.lnyocly.ai4j.rag;

/**
 * Structured retrieval confidence status returned to direct QA guardrails, Agent tools, and AG-UI frontends.
 */
public enum RagConfidenceStatus {
    /** Sufficient grounded evidence without unresolved cross-entity ambiguity. */
    SUFFICIENT,
    /** No retrieved/reranked hits passed the configured confidence threshold. */
    LOW_CONFIDENCE,
    /** Multiple similar entities/product models were retrieved without clear disambiguation in the query. */
    AMBIGUOUS_ENTITIES
}
