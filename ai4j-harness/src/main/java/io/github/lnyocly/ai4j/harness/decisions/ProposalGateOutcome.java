package io.github.lnyocly.ai4j.harness.decisions;

/**
 * Governance verdict produced by {@link ProposalGateEvaluator}.
 */
public enum ProposalGateOutcome {
    BYPASSED,
    ALLOW_MANUAL,
    AUTO_PROMOTE,
    BLOCKED,
    DEGRADED_MANUAL
}
