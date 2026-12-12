package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Persisted human membership record scoped to a {@code (tenantId, projectId, principalId)}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ProjectMemberRecord {

    private String tenantId;
    private String projectId;
    private String principalId;
    private String displayName;
    private String email;
    private ProjectMemberRole role;
    private ProjectMemberStatus status;
    private String inviteId;
    @Builder.Default
    private long grantGeneration = 1L;
    private String invitedBy;
    private String approvedBy;
    private long approvedAtEpochMs;
    private String revokedBy;
    private long revokedAtEpochMs;
    private String revokeReason;
    private long joinedAtEpochMs;
    private long updatedAtEpochMs;
    @Builder.Default
    private long version = 1L;
    @Builder.Default
    private List<String> boundDeviceIds = new ArrayList<String>();

    public ProjectMemberRecord copy() {
        ProjectMemberRecord copied = HarnessJson.copy(this, ProjectMemberRecord.class);
        if (copied != null && copied.getBoundDeviceIds() == null) {
            copied.setBoundDeviceIds(new ArrayList<String>());
        }
        return copied;
    }
}
