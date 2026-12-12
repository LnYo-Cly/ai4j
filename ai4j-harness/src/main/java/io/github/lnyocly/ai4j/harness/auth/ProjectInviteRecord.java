package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Persisted single-use human project invitation record.
 * Only {@code tokenHash} (SHA-256 hex) is ever persisted; the plaintext token is returned once at creation.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ProjectInviteRecord {

    private String inviteId;
    private String tenantId;
    private String projectId;
    private ProjectMemberRole role;
    private String targetPrincipalId;
    private boolean requiresApproval;
    private ProjectInviteStatus status;
    private String tokenHash;
    private String invitedBy;
    private long createdAtEpochMs;
    private long expiresAtEpochMs;
    private String acceptedBy;
    private long acceptedAtEpochMs;
    private long updatedAtEpochMs;
    @Builder.Default
    private long version = 1L;

    public ProjectInviteRecord copy() {
        return HarnessJson.copy(this, ProjectInviteRecord.class);
    }
}
