package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic verification impact plan produced by
 * {@link VerificationImpactResolver}: which modules are impacted, which
 * transitive consumers must also be verified, whether coverage is
 * {@code PARTIAL} or fail-safe {@code FULL}, and an explanation per decision.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class VerificationImpactPlan {

    @Builder.Default
    private List<String> changedPaths = new ArrayList<String>();

    /** Directly impacted modules (implementation or contract path hits). */
    @Builder.Default
    private List<String> impactedModules = new ArrayList<String>();

    /** Downstream modules reached transitively through {@code dependsOn}. */
    @Builder.Default
    private List<String> transitiveConsumers = new ArrayList<String>();

    private CoverageScope coverageScope;

    /** Global trigger patterns hit by the changed paths. */
    @Builder.Default
    private List<String> globalTriggerHits = new ArrayList<String>();

    /** Changed paths not mapped to any module or global trigger. */
    @Builder.Default
    private List<String> unmappedPaths = new ArrayList<String>();

    @Builder.Default
    private List<String> selectedChecks = new ArrayList<String>();

    @Builder.Default
    private List<VerificationSelector> selectedSelectors = new ArrayList<VerificationSelector>();

    @Builder.Default
    private List<String> skippedModules = new ArrayList<String>();

    /** Ordered, human-readable explanation per routing decision. */
    @Builder.Default
    private List<String> explanations = new ArrayList<String>();

    public boolean isFullCoverage() {
        return CoverageScope.FULL == coverageScope;
    }

    /** Modules that must pass for this plan: direct impacts first, then transitive consumers. */
    public List<String> allCoveredModules() {
        List<String> all = new ArrayList<String>();
        for (String module : impactedModules) {
            if (module != null && !all.contains(module)) {
                all.add(module);
            }
        }
        for (String consumer : transitiveConsumers) {
            if (consumer != null && !all.contains(consumer)) {
                all.add(consumer);
            }
        }
        return all;
    }

    /**
     * Opaque parameter map for a witness request carrying this plan. Callers
     * may append runner-specific keys; the kernel only stores the map.
     */
    public Map<String, Object> toWitnessParameters() {
        Map<String, Object> params = new LinkedHashMap<String, Object>();
        params.put("coverageScope", coverageScope == null ? null : coverageScope.name());
        params.put("impactedModules", new ArrayList<String>(impactedModules));
        params.put("transitiveConsumers", new ArrayList<String>(transitiveConsumers));
        params.put("globalTriggerHits", new ArrayList<String>(globalTriggerHits));
        params.put("unmappedPaths", new ArrayList<String>(unmappedPaths));
        params.put("selectedChecks", new ArrayList<String>(selectedChecks));
        params.put("skippedModules", new ArrayList<String>(skippedModules));
        params.put("explanations", new ArrayList<String>(explanations));
        return params;
    }
}
