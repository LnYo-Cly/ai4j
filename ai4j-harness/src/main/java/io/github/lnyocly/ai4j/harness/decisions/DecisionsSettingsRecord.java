package io.github.lnyocly.ai4j.harness.decisions;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Harness-wide decisions governance settings, aligned with HA's
 * {@code decisionsProvider}, {@code decisionsEnabledPoints}, and CEO gate settings.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class DecisionsSettingsRecord {

    public static final String SINGLETON_ENTITY_ID = "default";

    private String defaultProviderId;

    @Builder.Default
    private List<DecisionPointBinding> enabledPoints = new ArrayList<DecisionPointBinding>();

    @Builder.Default
    private ProposalGatePolicy proposalGatePolicy = ProposalGatePolicy.builder().build();

    private long updatedAtEpochMs;

    public static DecisionsSettingsRecord defaults() {
        return DecisionsSettingsRecord.builder()
                .enabledPoints(new ArrayList<DecisionPointBinding>())
                .proposalGatePolicy(ProposalGatePolicy.builder().build())
                .build();
    }

    public void ensureDefaults() {
        if (enabledPoints == null) {
            enabledPoints = new ArrayList<DecisionPointBinding>();
        }
        if (proposalGatePolicy == null) {
            proposalGatePolicy = ProposalGatePolicy.builder().build();
        }
    }

    public DecisionsSettingsRecord copy() {
        DecisionsSettingsRecord copy = HarnessJson.copy(this, DecisionsSettingsRecord.class);
        if (copy == null) {
            return defaults();
        }
        copy.ensureDefaults();
        return copy;
    }
}
