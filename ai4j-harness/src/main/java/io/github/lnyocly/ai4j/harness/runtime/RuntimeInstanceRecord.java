package io.github.lnyocly.ai4j.harness.runtime;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * First-class typed runtime instance descriptor lowered into {@code ai4j-harness}.
 * <p>
 * Represents an execution resource (local CLI worker, remote fleet worker, container
 * runner, or hosted agent runtime) distinct from declared agent/squad identities.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class RuntimeInstanceRecord {

    public enum Status {
        READY,
        BUSY,
        DRAINING,
        OFFLINE,
        DEREGISTERED
    }

    private String instanceId;
    private String scopeKey;
    private String nodeId;
    private String displayName;
    private String runtimeKind;
    private String model;
    private String endpointUrl;
    private Status status;
    private RuntimePermissionMode permissionMode;
    private RuntimeIsolationMode isolationMode;
    private HostingCredentialRef hostingCredential;
    private int maxConcurrentExecutions;
    private int activeExecutions;
    private long lastHeartbeatEpochMs;
    private long createdAtEpochMs;
    private long updatedAtEpochMs;

    @Builder.Default
    private long version = 1L;

    @Builder.Default
    private List<String> tags = new ArrayList<String>();

    @Builder.Default
    private List<String> allowedAgents = new ArrayList<String>();

    @Builder.Default
    private Map<String, Object> metadata = new LinkedHashMap<String, Object>();

    public RuntimeInstanceRecord copy() {
        return HarnessJson.copy(this, RuntimeInstanceRecord.class);
    }
}
