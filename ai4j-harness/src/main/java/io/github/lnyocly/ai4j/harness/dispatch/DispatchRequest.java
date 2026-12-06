package io.github.lnyocly.ai4j.harness.dispatch;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Hub-to-Edge capability-tag &amp; identity-package dispatch request.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class DispatchRequest {

    private String executionId;
    private String parentExecutionId;
    private String taskId;
    private String scopeKey;
    private String sessionId;
    private String runId;
    private String agentId;
    private String squadId;
    private String targetNodeId;
    private String targetModel;
    private int priority;
    private String inputSummary;
    private String idempotencyKey;
    private boolean requireEligibleNode;
    private long staleNodeThresholdMs;

    @Builder.Default
    private List<String> requiredTags = new ArrayList<String>();

    @Builder.Default
    private List<String> excludedActors = new ArrayList<String>();

    @Builder.Default
    private List<String> excludedNodeIds = new ArrayList<String>();
}
