package io.github.lnyocly.ai4j.rag.distill;

/**
 * Authority layering for enterprise RAG knowledge governance so distilled experience never silently
 * overrides official documentation.
 */
public enum KnowledgeLayer {
    /** Authoritative corporate manuals, specifications, policies, and official documents. */
    OFFICIAL_DOC,
    /** Human-verified Q&A pairs promoted from corrected feedback or SME review. */
    VERIFIED_QA,
    /** Practical troubleshooting/operational experience distilled from approved conversations. */
    EXPERIENCE
}
