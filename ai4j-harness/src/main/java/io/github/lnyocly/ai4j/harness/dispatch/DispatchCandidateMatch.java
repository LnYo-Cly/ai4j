package io.github.lnyocly.ai4j.harness.dispatch;

import io.github.lnyocly.ai4j.harness.fleet.FleetNodeStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Evaluation result for one candidate fleet node during capability-tag dispatch matching.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class DispatchCandidateMatch {

    private String nodeId;
    private String displayName;
    private FleetNodeStatus status;
    private boolean eligible;
    private boolean stale;
    private int activeExecutions;
    private int maxConcurrentExecutions;
    private int remainingCapacity;
    private long lastHeartbeatEpochMs;

    @Builder.Default
    private double score = 0.0;

    @Builder.Default
    private List<String> tags = new ArrayList<String>();

    @Builder.Default
    private List<String> allowedAgents = new ArrayList<String>();

    @Builder.Default
    private List<String> allowedScopeKeys = new ArrayList<String>();

    @Builder.Default
    private List<String> mismatchReasons = new ArrayList<String>();
}
