package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Explicit binding between an enrolled edge device ({@code nodeId}) and its owning
 * human member ({@code ownerPrincipalId}) inside a project. Kept strictly separate
 * from device enrollment in {@code ai4j_harness_nodes}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ProjectDeviceBindingRecord {

    private String tenantId;
    private String projectId;
    private String nodeId;
    private String ownerPrincipalId;
    private boolean blocked;
    private String blockReason;
    private long boundAtEpochMs;
    private long blockedAtEpochMs;
    private long updatedAtEpochMs;

    public ProjectDeviceBindingRecord copy() {
        return HarnessJson.copy(this, ProjectDeviceBindingRecord.class);
    }
}
