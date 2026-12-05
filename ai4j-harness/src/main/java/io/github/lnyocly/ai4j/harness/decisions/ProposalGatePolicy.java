package io.github.lnyocly.ai4j.harness.decisions;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Policy governing confidence-based proposal and delegation gating,
 * aligned with HA {@code --gate-mode / --gate-provider / --gate-min-confidence}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ProposalGatePolicy {

    public static final double DEFAULT_MIN_CONFIDENCE = 0.85;

    @Builder.Default
    private ProposalGateMode mode = ProposalGateMode.OFF;

    private String providerId;

    @Builder.Default
    private double minConfidence = DEFAULT_MIN_CONFIDENCE;

    public ProposalGatePolicy normalized() {
        if (Double.isNaN(minConfidence) || Double.isInfinite(minConfidence)
                || minConfidence < 0.0 || minConfidence > 1.0) {
            throw new HarnessValidationException("minConfidence must be between 0.0 and 1.0");
        }
        return ProposalGatePolicy.builder()
                .mode(mode == null ? ProposalGateMode.OFF : mode)
                .providerId(HarnessSupport.trimToNull(providerId))
                .minConfidence(minConfidence)
                .build();
    }

    public ProposalGatePolicy copy() {
        ProposalGatePolicy copy = HarnessJson.copy(this, ProposalGatePolicy.class);
        return copy == null ? ProposalGatePolicy.builder().build() : copy;
    }
}
