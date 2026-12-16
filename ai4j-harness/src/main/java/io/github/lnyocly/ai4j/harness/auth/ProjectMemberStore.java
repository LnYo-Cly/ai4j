package io.github.lnyocly.ai4j.harness.auth;

import java.util.List;

/**
 * Multi-tenant persistence contract for project-scoped human memberships, single-use invites,
 * separate device-to-member bindings, and project binding specs.
 */
public interface ProjectMemberStore {

    ProjectInviteRecord createInvite(ProjectInviteRecord invite);

    ProjectInviteRecord findInviteById(String tenantId, String inviteId);

    ProjectInviteRecord findInviteByTokenHash(String tenantId, String tokenHash);

    /**
     * Atomically validates and consumes a single-use invite token and upserts the accepting
     * principal's {@link ProjectMemberRecord}. Must enforce expired (INVITE_EXPIRED),
     * already-used/revoked (INVITE_USED), and target principal mismatch (INVITE_PRINCIPAL_MISMATCH)
     * without race windows.
     */
    ProjectMemberRecord acceptInviteAtomically(String tenantId,
                                               String tokenHash,
                                               String principalId,
                                               String displayName,
                                               String email,
                                               long nowEpochMs);

    /** Marks any PENDING invites targeting {@code principalId} in {@code projectId} as REVOKED. */
    int revokePendingInvitesForPrincipal(String tenantId, String projectId, String principalId, long nowEpochMs);

    ProjectMemberRecord saveMember(ProjectMemberRecord member);

    ProjectMemberRecord findMember(String tenantId, String projectId, String principalId);

    List<ProjectMemberRecord> listMembers(String tenantId, String projectId);

    List<ProjectMemberRecord> listMembershipsForPrincipal(String tenantId, String principalId);

    ProjectDeviceBindingRecord bindDevice(ProjectDeviceBindingRecord binding);

    ProjectDeviceBindingRecord findDeviceBinding(String tenantId, String projectId, String nodeId);

    List<ProjectDeviceBindingRecord> listDeviceBindingsForPrincipal(String tenantId, String projectId, String principalId);

    List<ProjectDeviceBindingRecord> listDeviceBindingsForNode(String tenantId, String nodeId);

    /** Immediately marks all device bindings owned by {@code principalId} in {@code projectId} as blocked. */
    List<String> blockDevicesForPrincipal(String tenantId,
                                          String projectId,
                                          String principalId,
                                          String reason,
                                          long nowEpochMs);

    /**
     * Returns true when {@code nodeId} is blocked from claiming new work (either explicitly blocked
     * on the requested project / any project when {@code projectId == null}, or lacking an active
     * human owner when {@code projectId != null}).
     */
    boolean isDeviceBlockedForClaims(String tenantId, String nodeId, String projectId);

    ProjectBindingSpec saveBindingSpec(ProjectBindingSpec spec);

    ProjectBindingSpec findBindingSpec(String tenantId, String projectId);

    /** Returns sorted distinct project IDs registered in {@code tenantId} (members or binding specs). */
    List<String> listProjectIds(String tenantId);
}
