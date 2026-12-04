package io.github.lnyocly.ai4j.rag.eval;

/**
 * Root-cause failure attribution taxonomy for enterprise RAG evaluation and bad-case triage.
 */
public enum FailureAttribution {
    /** Case passed with no diagnosed failure. */
    NONE,
    /** Knowledge base does not contain the needed fact or document. */
    KNOWLEDGE_GAP,
    /** Expected document exists and was found, but parsing/OCR/chunking corrupted or lost the required content. */
    INGESTION_DEFECT,
    /** Expected evidence was not recalled in initial retrieval. */
    RETRIEVAL_MISS,
    /** Retrieved context was polluted by chunks belonging to a different entity/product model. */
    ENTITY_CONTAMINATION,
    /** Expected evidence was recalled before reranking, but dropped or demoted by the reranker. */
    RERANK_ORDER_ERROR,
    /** Sufficient grounded evidence was provided, but answer generation failed faithfulness/relevancy/constraints. */
    AGENT_OR_GEN_DEFECT
}
