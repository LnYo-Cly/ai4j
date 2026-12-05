package io.github.lnyocly.ai4j.harness.decisions;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Result of evaluating a proposal against {@link ProposalGatePolicy}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ProposalGateEvaluation {

    private ProposalGateOutcome outcome;

    private ProposalGateMode mode;

    private Double confidence;

    private Double riskProbability;

    private String rationale;

    private String providerId;

    private String model;

    private long latencyMs;

    public boolean isBlocked() {
        return outcome == ProposalGateOutcome.BLOCKED;
    }

    public boolean isAutoPromote() {
        return outcome == ProposalGateOutcome.AUTO_PROMOTE;
    }

    public boolean requiresManualReview() {
        return outcome == ProposalGateOutcome.ALLOW_MANUAL
                || outcome == ProposalGateOutcome.DEGRADED_MANUAL;
    }
}
