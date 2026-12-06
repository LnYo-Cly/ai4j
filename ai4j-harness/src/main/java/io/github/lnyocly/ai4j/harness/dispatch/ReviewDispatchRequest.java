package io.github.lnyocly.ai4j.harness.dispatch;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Request to dispatch an independent {@code REVIEW} execution for an {@code IN_REVIEW} task submission.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ReviewDispatchRequest {

    private String taskId;
    /** Optional; defaults to {@code task.submissionId}. */
    private String submissionId;
    private String reviewerAgentId;
    private String targetNodeId;
    private String targetModel;
    private int priority;
    private String inputSummary;
    private String idempotencyKey;
    private boolean strictNodeIsolation;
    private boolean requireEligibleNode;
    private long staleNodeThresholdMs;

    @Builder.Default
    private List<String> requiredTags = new ArrayList<String>();

    @Builder.Default
    private List<String> excludedActors = new ArrayList<String>();

    @Builder.Default
    private List<String> excludedNodeIds = new ArrayList<String>();
}
