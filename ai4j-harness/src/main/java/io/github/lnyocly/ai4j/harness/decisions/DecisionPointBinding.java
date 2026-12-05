package io.github.lnyocly.ai4j.harness.decisions;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Declarative binding enabling an Advisory Decision Point only when the
 * declaration's SHA-256 digest starts with {@link #bindingDigestPrefix}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class DecisionPointBinding {

    private String pointId;

    private String bindingDigestPrefix;

    private String providerId;

    public DecisionPointBinding copy() {
        return HarnessJson.copy(this, DecisionPointBinding.class);
    }
}
