package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.WorkStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Unified three-client view model for a Work campaign aggregating its Tasks,
 * progress ratios, open blockers, and capability availability.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class WorkViewModel {

    private String workId;
    private String scopeKey;
    private String title;
    private String goal;
    private WorkStatus status;
    private long version;
    private int totalTasks;
    private int completedTasks;
    private int runningTasks;
    private int blockedTasks;
    private int failedTasks;
    private int openEscalations;
    private double progressRatio;
    private long createdAtEpochMs;
    private long updatedAtEpochMs;

    @Builder.Default
    private List<String> taskIds = new ArrayList<String>();

    @Builder.Default
    private List<String> blockerSummaries = new ArrayList<String>();

    @Builder.Default
    private List<CapabilityAvailability> capabilities = new ArrayList<CapabilityAvailability>();

    public WorkViewModel copy() {
        return HarnessJson.copy(this, WorkViewModel.class);
    }
}
