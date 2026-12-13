package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Unified three-client view model summarizing fleet nodes, typed runtime instances,
 * capacity utilization, and pending node approvals.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class FleetViewModel {

    private String scopeKey;
    private int totalNodes;
    private int activeNodes;
    private int pendingApprovalNodes;
    private int drainingNodes;
    private int revokedNodes;
    private int totalRuntimeInstances;
    private int readyRuntimeInstances;
    private int busyRuntimeInstances;
    private int totalCapacitySlots;
    private int usedCapacitySlots;
    private long projectedAtEpochMs;

    @Builder.Default
    private List<WorkerViewModel> workers = new ArrayList<WorkerViewModel>();

    public FleetViewModel copy() {
        return HarnessJson.copy(this, FleetViewModel.class);
    }
}
