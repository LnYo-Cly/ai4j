package io.github.lnyocly.ai4j.rag.eval;

/**
 * Classification of an individual benchmark case when comparing a candidate run against a baseline run.
 */
public enum CaseDiffStatus {
    IMPROVED,
    REGRESSED,
    UNCHANGED
}
