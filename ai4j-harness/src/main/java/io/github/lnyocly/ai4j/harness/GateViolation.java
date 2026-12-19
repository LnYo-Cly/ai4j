package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Structured gate violation detail enabling callers and UI to locate every
 * unsatisfied obligation without parsing concatenated reason text.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class GateViolation {

    private String code;
    private String target;
    private String expected;
    private String actual;
    private String remediationHint;

    public GateViolation copy() {
        return HarnessJson.copy(this, GateViolation.class);
    }
}
