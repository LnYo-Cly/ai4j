package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.fleet.OrphanHandoffExport;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Outcome of revoking a human project member: updated membership record, immediate
 * session/RBAC revocation flags, blocked owned device IDs, and exported orphan handoff checklist.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ProjectMemberRevokeResult {

    private ProjectMemberRecord member;
    private boolean sessionsRevoked;
    private boolean rbacGrantsRevoked;
    @Builder.Default
    private List<String> blockedDeviceIds = new ArrayList<String>();
    @Builder.Default
    private List<OrphanHandoffExport> handoffExports = new ArrayList<OrphanHandoffExport>();
    private int activeTaskCount;
    private String handoffSummary;
    private long revokedAtEpochMs;
}
