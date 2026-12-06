package io.github.lnyocly.ai4j.harness.dispatch;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Filter criteria used to evaluate candidate {@code ACTIVE} fleet nodes for dispatch.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class DispatchCandidateQuery {

    private String scopeKey;
    private String agentId;
    private String squadId;
    private String targetNodeId;
    private long staleNodeThresholdMs;
    private long nowEpochMs;

    @Builder.Default
    private List<String> requiredTags = new ArrayList<String>();

    @Builder.Default
    private List<String> excludedNodeIds = new ArrayList<String>();
}
