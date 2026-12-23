package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.CoverageScope;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Unified three-client view model for an Evidence record and its provenance/binding.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class EvidenceViewModel {

    private String evidenceId;
    private String scopeKey;
    private String taskId;
    private String executionId;
    private String kind;
    private String location;
    private String summary;
    private String contentRef;
    private String producerActorId;
    private long createdAtEpochMs;

    /**
     * Coverage scope of the gate run that references this evidence by exact evidenceId;
     * {@code null} when no gate run references it or the run carries no coverage scope.
     */
    private CoverageScope coverageScope;

    /** Modules the bound gate run actually covered; {@code null} unless {@link #coverageScope} is present. */
    private List<String> coveredModules;

    /** Exit code of the bound gate run; {@code null} when no gate run references this evidence. */
    private Integer gateExitCode;

    public EvidenceViewModel copy() {
        return HarnessJson.copy(this, EvidenceViewModel.class);
    }
}
