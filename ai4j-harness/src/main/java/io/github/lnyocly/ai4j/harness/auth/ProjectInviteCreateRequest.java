package io.github.lnyocly.ai4j.harness.auth;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Request payload for creating a single-use human project invitation.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ProjectInviteCreateRequest {

    private ProjectMemberRole role;
    private String targetPrincipalId;
    private long expiresAtEpochMs;
    private long ttlSeconds;
    private long ttlMillis;
    private boolean requiresApproval;
}
