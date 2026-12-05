package io.github.lnyocly.ai4j.harness.decisions;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Input envelope describing a Dream/delegation proposal evaluated by {@link ProposalGateEvaluator}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ProposalGateRequest {

    private String proposalId;

    private String kind;

    private String title;

    private String summary;

    private Object context;

    @Builder.Default
    private Map<String, Object> metadata = new LinkedHashMap<String, Object>();

    /**
     * Optional explicit bypass marker (for pre-authorized operator actions).
     */
    private boolean bypass;
}
