package io.github.lnyocly.ai4j.harness.decisions;

import io.github.lnyocly.ai4j.systemone.entity.SystemOneAnswer;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Outcome record of evaluating one Advisory Decision Point after settlement.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdvisoryDecisionPointResult {

    public enum Status {
        EVALUATED,
        SKIPPED_DIGEST_MISMATCH,
        SKIPPED_NO_PROVIDER,
        ERROR_NON_BLOCKING
    }

    private String pointId;

    private DecisionPointTriggerHook triggerHook;

    private Status status;

    private String declarationDigest;

    private String bindingDigestPrefix;

    private String providerId;

    private String model;

    @Builder.Default
    private Map<String, SystemOneAnswer> answers = new LinkedHashMap<String, SystemOneAnswer>();

    private long latencyMs;

    private String reason;
}
