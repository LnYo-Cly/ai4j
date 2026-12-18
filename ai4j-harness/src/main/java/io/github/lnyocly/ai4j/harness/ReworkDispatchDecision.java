package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Outcome of a {@link ReworkConvergenceService#dispatch} call: either the next rework
 * iteration was dispatched on the existing branch/PR, or the return budget /
 * non-convergence circuit breaker tripped and a human escalation was raised.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ReworkDispatchDecision {

    private String taskId;
    private String status;
    private boolean dispatchAllowed;
    private boolean circuitOpen;
    private String errorCode;
    private boolean humanEscalationRequired;
    private String escalationId;
    private ReworkIterationRecord iteration;
    private int round;
    private int returnBudget;
    private int consecutiveNonConvergentRounds;
    private String branchName;
    private String prUrl;
    private boolean reusesSameBranch;
    private boolean reusesSamePr;
    private boolean rebaseRequired;
    private String headCommitSha;
    private String workerPrompt;
    @Builder.Default
    private List<ReviewFinding> injectedFindings = new ArrayList<ReviewFinding>();
}