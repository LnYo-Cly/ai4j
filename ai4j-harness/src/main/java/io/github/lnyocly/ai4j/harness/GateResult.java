package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class GateResult {

    private String name;
    private GateStatus status;
    private String reason;

    @Builder.Default
    private List<GateViolation> violations = new ArrayList<GateViolation>();

    public static GateResult pass(String name) {
        return GateResult.builder().name(name).status(GateStatus.PASS).reason("passed").build();
    }

    public static GateResult fail(String name, String reason) {
        return GateResult.builder().name(name).status(GateStatus.FAIL).reason(reason).build();
    }

    public static GateResult fail(String name, String reason, List<GateViolation> violations) {
        return GateResult.builder()
                .name(name)
                .status(GateStatus.FAIL)
                .reason(reason)
                .violations(violations == null
                        ? new ArrayList<GateViolation>() : new ArrayList<GateViolation>(violations))
                .build();
    }

    public boolean isPassed() {
        return GateStatus.PASS.equals(status);
    }

    /** Null-safe accessor: legacy JSON payloads lacking {@code violations} read as empty. */
    public List<GateViolation> getViolations() {
        return violations == null ? Collections.<GateViolation>emptyList() : violations;
    }

    /**
     * Read-only structured violations for this gate. A failed gate without explicit
     * structured details exposes one synthetic violation carrying its reason text.
     */
    public List<GateViolation> unresolvedViolations() {
        if (isPassed()) {
            return Collections.emptyList();
        }
        if (violations != null && !violations.isEmpty()) {
            return Collections.unmodifiableList(new ArrayList<GateViolation>(violations));
        }
        return Collections.singletonList(GateViolation.builder()
                .code("GATE_FAILED")
                .target(name)
                .expected("PASS")
                .actual(reason == null ? "FAIL" : reason)
                .remediationHint("resolve gate failure and rerun")
                .build());
    }

    /**
     * Unified read-only aggregation of all unresolved obligations across gate results.
     */
    public static List<GateViolation> collectUnresolvedViolations(List<GateResult> results) {
        if (results == null || results.isEmpty()) {
            return Collections.emptyList();
        }
        List<GateViolation> collected = new ArrayList<GateViolation>();
        for (GateResult result : results) {
            if (result == null || result.isPassed()) {
                continue;
            }
            collected.addAll(result.unresolvedViolations());
        }
        return Collections.unmodifiableList(collected);
    }
}
