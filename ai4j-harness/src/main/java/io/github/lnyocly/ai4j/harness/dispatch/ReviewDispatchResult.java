package io.github.lnyocly.ai4j.harness.dispatch;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Result of dispatching (or idempotently reusing) an independent {@code REVIEW} execution.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ReviewDispatchResult {

    private ExecutionRecord execution;
    private String taskId;
    private String submissionId;
    private String submissionDigest;
    private String reviewerAgentId;
    private String submitterActor;
    private String implementationNodeId;
    private boolean alreadyDispatched;
    private int eligibleNodeCount;

    @Builder.Default
    private List<String> excludedActors = new ArrayList<String>();

    @Builder.Default
    private List<String> excludedNodeIds = new ArrayList<String>();

    @Builder.Default
    private List<DispatchCandidateMatch> candidates = new ArrayList<DispatchCandidateMatch>();
}
