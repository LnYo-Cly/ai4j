package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Immutable ledger record of one rework iteration dispatched for a
 * {@code CHANGES_REQUESTED} review. Captures the reused task branch/PR, the exact
 * injected {@link ReviewFinding}s, convergence telemetry (HEAD advance and blocking
 * finding count), and circuit-breaker escalation state.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ReworkIterationRecord {

    private String iterationId;
    private String taskId;
    private String executionId;
    private String reviewId;
    private String submissionId;
    private String scopeKey;
    private int round;
    private int returnBudget;
    private String status;
    private String errorCode;
    private boolean circuitOpen;
    private boolean dispatchAllowed;
    private boolean humanEscalationRequired;
    private String escalationId;
    private String branchName;
    private String prUrl;
    private boolean reusesSameBranch;
    private boolean reusesSamePr;
    private boolean rebaseRequired;
    private String headCommitSha;
    private String previousHeadCommitSha;
    private boolean headAdvanced;
    private int blockingFindingCount;
    private Integer previousBlockingFindingCount;
    private boolean blockingFindingsDecreased;
    private boolean nonConvergentRound;
    private int consecutiveNonConvergentRounds;
    private String workerPrompt;
    @Builder.Default
    private List<ReviewFinding> injectedFindings = new ArrayList<ReviewFinding>();
    @Builder.Default
    private List<String> findingIds = new ArrayList<String>();
    private String requestedBy;
    private long createdAtEpochMs;
    @Builder.Default
    private long version = 1L;

    public ReworkIterationRecord copy() {
        return HarnessJson.copy(this, ReworkIterationRecord.class);
    }
}