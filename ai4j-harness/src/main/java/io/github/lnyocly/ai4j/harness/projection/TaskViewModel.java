package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Unified three-client view model for a Task including active execution,
 * submission/consent/gate readiness, frozen contract state, blockers, and capabilities.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class TaskViewModel {

    private String taskId;
    private String workId;
    private String scopeKey;
    private String title;
    private String goal;
    private TaskStatus status;
    private String presetId;
    private boolean frozenContractPinned;
    private String activeExecutionId;
    private ExecutionStatus activeExecutionStatus;
    private String activeWorkerId;
    private String latestSubmissionId;
    private String latestSubmissionDigest;
    private boolean reviewApproved;
    private boolean consentSatisfied;
    private boolean blocked;
    private String blockedSummary;
    private int evidenceCount;
    private int openEscalationCount;
    private int pendingGateCount;
    private long version;
    private long createdAtEpochMs;
    private long updatedAtEpochMs;

    @Builder.Default
    private List<String> pendingWitnessGates = new ArrayList<String>();

    @Builder.Default
    private List<CapabilityAvailability> capabilities = new ArrayList<CapabilityAvailability>();

    public TaskViewModel copy() {
        return HarnessJson.copy(this, TaskViewModel.class);
    }
}
