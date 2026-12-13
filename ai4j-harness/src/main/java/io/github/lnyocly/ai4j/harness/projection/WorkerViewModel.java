package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.runtime.RuntimeIsolationMode;
import io.github.lnyocly.ai4j.harness.runtime.RuntimePermissionMode;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Unified three-client view model for a worker / runtime instance and its active leases.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class WorkerViewModel {

    private String workerId;
    private String instanceId;
    private String nodeId;
    private String scopeKey;
    private String displayName;
    private String runtimeKind;
    private String model;
    private String status;
    private RuntimePermissionMode permissionMode;
    private RuntimeIsolationMode isolationMode;
    private int activeExecutions;
    private int maxConcurrentExecutions;
    private long lastHeartbeatEpochMs;
    private boolean stale;

    @Builder.Default
    private List<String> activeExecutionIds = new ArrayList<String>();

    @Builder.Default
    private List<String> tags = new ArrayList<String>();

    public WorkerViewModel copy() {
        return HarnessJson.copy(this, WorkerViewModel.class);
    }
}
