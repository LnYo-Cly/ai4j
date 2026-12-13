package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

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

    public EvidenceViewModel copy() {
        return HarnessJson.copy(this, EvidenceViewModel.class);
    }
}
