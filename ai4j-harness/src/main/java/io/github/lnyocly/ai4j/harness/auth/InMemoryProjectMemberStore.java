package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Thread-safe in-memory {@link ProjectMemberStore} for standalone/local mode and deterministic unit testing.
 */
public final class InMemoryProjectMemberStore implements ProjectMemberStore {

    private final Map<String, ProjectInviteRecord> invitesById = new LinkedHashMap<String, ProjectInviteRecord>();
    private final Map<String, String> inviteIdByTokenKey = new LinkedHashMap<String, String>();
    private final Map<String, ProjectMemberRecord> membersByKey = new LinkedHashMap<String, ProjectMemberRecord>();
    private final Map<String, ProjectDeviceBindingRecord> devicesByKey = new LinkedHashMap<String, ProjectDeviceBindingRecord>();
    private final Map<String, ProjectBindingSpec> specsByKey = new LinkedHashMap<String, ProjectBindingSpec>();

    @Override
    public synchronized ProjectInviteRecord createInvite(ProjectInviteRecord invite) {
        if (invite == null) {
            throw new HarnessValidationException("invite is required");
        }
        String tenantId = TenantContext.normalizeTenantId(invite.getTenantId());
        String inviteId = HarnessSupport.requireText(invite.getInviteId(), "inviteId");
        String tokenHash = HarnessSupport.requireText(invite.getTokenHash(), "tokenHash");
        String idKey = key(tenantId, inviteId);
        String tokenKey = key(tenantId, tokenHash);
        if (invitesById.containsKey(idKey) || inviteIdByTokenKey.containsKey(tokenKey)) {
            throw new HarnessConflictException("INVITE_ALREADY_EXISTS", "invite already exists: " + inviteId);
        }
        ProjectInviteRecord copy = invite.copy();
        copy.setTenantId(tenantId);
        invitesById.put(idKey, copy);
        inviteIdByTokenKey.put(tokenKey, idKey);
        return copy.copy();
    }

    @Override
    public synchronized ProjectInviteRecord findInviteById(String tenantId, String inviteId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normId = HarnessSupport.trimToNull(inviteId);
        if (normId == null) {
            return null;
        }
        ProjectInviteRecord found = invitesById.get(key(normTenant, normId));
        return found == null ? null : found.copy();
    }

    @Override
    public synchronized ProjectInviteRecord findInviteByTokenHash(String tenantId, String tokenHash) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normHash = HarnessSupport.trimToNull(tokenHash);
        if (normHash == null) {
            return null;
        }
        String idKey = inviteIdByTokenKey.get(key(normTenant, normHash));
        if (idKey == null) {
            return null;
        }
        ProjectInviteRecord found = invitesById.get(idKey);
        return found == null ? null : found.copy();
    }

    @Override
    public synchronized ProjectMemberRecord acceptInviteAtomically(String tenantId,
                                                                   String tokenHash,
                                                                   String principalId,
                                                                   String displayName,
                                                                   String email,
                                                                   long nowEpochMs) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normHash = HarnessSupport.requireText(tokenHash, "tokenHash");
        String normPrincipal = HarnessSupport.requireText(principalId, "principalId");
        String idKey = inviteIdByTokenKey.get(key(normTenant, normHash));
        ProjectInviteRecord invite = idKey == null ? null : invitesById.get(idKey);
        if (invite == null) {
            throw new HarnessValidationException(ProjectMemberService.ERROR_INVITE_NOT_FOUND,
                    "Project invite not found");
        }
        if (invite.getStatus() == ProjectInviteStatus.ACCEPTED
                || invite.getStatus() == ProjectInviteStatus.REVOKED
                || invite.getAcceptedAtEpochMs() > 0L) {
            throw new HarnessConflictException(ProjectMemberService.ERROR_INVITE_USED,
                    "Project invite has already been used or revoked; request a new single-use invite");
        }
        if (invite.getStatus() == ProjectInviteStatus.EXPIRED
                || (invite.getExpiresAtEpochMs() > 0L && nowEpochMs > invite.getExpiresAtEpochMs())) {
            invite.setStatus(ProjectInviteStatus.EXPIRED);
            invite.setUpdatedAtEpochMs(nowEpochMs);
            throw new HarnessValidationException(ProjectMemberService.ERROR_INVITE_EXPIRED,
                    "Project invite expired at " + invite.getExpiresAtEpochMs() + ". "
                            + ProjectMemberService.REINVITE_HINT_EXPIRED);
        }
        String targetPrincipal = HarnessSupport.trimToNull(invite.getTargetPrincipalId());
        if (targetPrincipal != null && !targetPrincipal.equals(normPrincipal)) {
            throw new HarnessAuthorizationException(ProjectMemberService.ERROR_INVITE_PRINCIPAL_MISMATCH,
                    "Project invite is targeted to another principal. "
                            + ProjectMemberService.REINVITE_HINT_MISMATCH);
        }

        String mKey = key(normTenant, invite.getProjectId(), normPrincipal);
        ProjectMemberRecord existing = membersByKey.get(mKey);
        if (existing != null && existing.getStatus() == ProjectMemberStatus.ACTIVE) {
            throw new HarnessConflictException(ProjectMemberService.ERROR_MEMBER_ALREADY_ACTIVE,
                    "Principal '" + normPrincipal + "' is already an ACTIVE member of project '"
                            + invite.getProjectId() + "'");
        }

        invite.setStatus(ProjectInviteStatus.ACCEPTED);
        invite.setAcceptedBy(normPrincipal);
        invite.setAcceptedAtEpochMs(nowEpochMs);
        invite.setUpdatedAtEpochMs(nowEpochMs);
        invite.setVersion(Math.max(1L, invite.getVersion()) + 1L);

        long nextGen = existing == null ? 1L : Math.max(1L, existing.getGrantGeneration()) + 1L;
        long nextVer = existing == null ? 1L : Math.max(1L, existing.getVersion()) + 1L;
        ProjectMemberStatus nextStatus = invite.isRequiresApproval()
                ? ProjectMemberStatus.PENDING_APPROVAL
                : ProjectMemberStatus.ACTIVE;

        ProjectMemberRecord member = ProjectMemberRecord.builder()
                .tenantId(normTenant)
                .projectId(invite.getProjectId())
                .principalId(normPrincipal)
                .displayName(HarnessSupport.trimToNull(displayName) == null ? normPrincipal : displayName.trim())
                .email(HarnessSupport.trimToNull(email))
                .role(invite.getRole() == null ? ProjectMemberRole.MEMBER : invite.getRole())
                .status(nextStatus)
                .inviteId(invite.getInviteId())
                .grantGeneration(nextGen)
                .invitedBy(invite.getInvitedBy())
                .approvedBy(invite.isRequiresApproval() ? null : invite.getInvitedBy())
                .approvedAtEpochMs(invite.isRequiresApproval() ? 0L : nowEpochMs)
                .revokedBy(null)
                .revokedAtEpochMs(0L)
                .revokeReason(null)
                .joinedAtEpochMs(nowEpochMs)
                .updatedAtEpochMs(nowEpochMs)
                .version(nextVer)
                .build();
        membersByKey.put(mKey, member);
        return attachActiveDevices(member.copy());
    }

    @Override
    public synchronized int revokePendingInvitesForPrincipal(String tenantId,
                                                             String projectId,
                                                             String principalId,
                                                             long nowEpochMs) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normProject = HarnessSupport.requireText(projectId, "projectId");
        String normPrincipal = HarnessSupport.requireText(principalId, "principalId");
        int count = 0;
        for (ProjectInviteRecord invite : invitesById.values()) {
            if (normTenant.equals(invite.getTenantId())
                    && normProject.equals(invite.getProjectId())
                    && normPrincipal.equals(invite.getTargetPrincipalId())
                    && invite.getStatus() == ProjectInviteStatus.PENDING) {
                invite.setStatus(ProjectInviteStatus.REVOKED);
                invite.setUpdatedAtEpochMs(nowEpochMs);
                invite.setVersion(Math.max(1L, invite.getVersion()) + 1L);
                count++;
            }
        }
        return count;
    }

    @Override
    public synchronized ProjectMemberRecord saveMember(ProjectMemberRecord member) {
        if (member == null) {
            throw new HarnessValidationException("member is required");
        }
        String tenantId = TenantContext.normalizeTenantId(member.getTenantId());
        String projectId = HarnessSupport.requireText(member.getProjectId(), "projectId");
        String principalId = HarnessSupport.requireText(member.getPrincipalId(), "principalId");
        ProjectMemberRecord copy = member.copy();
        copy.setTenantId(tenantId);
        copy.setProjectId(projectId);
        copy.setPrincipalId(principalId);
        membersByKey.put(key(tenantId, projectId, principalId), copy);
        return attachActiveDevices(copy.copy());
    }

    @Override
    public synchronized ProjectMemberRecord findMember(String tenantId, String projectId, String principalId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normProject = HarnessSupport.trimToNull(projectId);
        String normPrincipal = HarnessSupport.trimToNull(principalId);
        if (normProject == null || normPrincipal == null) {
            return null;
        }
        ProjectMemberRecord found = membersByKey.get(key(normTenant, normProject, normPrincipal));
        return found == null ? null : attachActiveDevices(found.copy());
    }

    @Override
    public synchronized List<ProjectMemberRecord> listMembers(String tenantId, String projectId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normProject = HarnessSupport.requireText(projectId, "projectId");
        List<ProjectMemberRecord> result = new ArrayList<ProjectMemberRecord>();
        for (ProjectMemberRecord member : membersByKey.values()) {
            if (normTenant.equals(member.getTenantId()) && normProject.equals(member.getProjectId())) {
                result.add(attachActiveDevices(member.copy()));
            }
        }
        Collections.sort(result, new Comparator<ProjectMemberRecord>() {
            @Override
            public int compare(ProjectMemberRecord a, ProjectMemberRecord b) {
                return a.getPrincipalId().compareTo(b.getPrincipalId());
            }
        });
        return Collections.unmodifiableList(result);
    }

    @Override
    public synchronized List<ProjectMemberRecord> listMembershipsForPrincipal(String tenantId, String principalId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normPrincipal = HarnessSupport.requireText(principalId, "principalId");
        List<ProjectMemberRecord> result = new ArrayList<ProjectMemberRecord>();
        for (ProjectMemberRecord member : membersByKey.values()) {
            if (normTenant.equals(member.getTenantId()) && normPrincipal.equals(member.getPrincipalId())) {
                result.add(attachActiveDevices(member.copy()));
            }
        }
        return Collections.unmodifiableList(result);
    }

    @Override
    public synchronized ProjectDeviceBindingRecord bindDevice(ProjectDeviceBindingRecord binding) {
        if (binding == null) {
            throw new HarnessValidationException("device binding is required");
        }
        String tenantId = TenantContext.normalizeTenantId(binding.getTenantId());
        String projectId = HarnessSupport.requireText(binding.getProjectId(), "projectId");
        String nodeId = HarnessSupport.requireText(binding.getNodeId(), "nodeId");
        String owner = HarnessSupport.requireText(binding.getOwnerPrincipalId(), "ownerPrincipalId");
        ProjectDeviceBindingRecord copy = binding.copy();
        copy.setTenantId(tenantId);
        copy.setProjectId(projectId);
        copy.setNodeId(nodeId);
        copy.setOwnerPrincipalId(owner);
        devicesByKey.put(key(tenantId, projectId, nodeId), copy);
        return copy.copy();
    }

    @Override
    public synchronized ProjectDeviceBindingRecord findDeviceBinding(String tenantId, String projectId, String nodeId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normProject = HarnessSupport.trimToNull(projectId);
        String normNode = HarnessSupport.trimToNull(nodeId);
        if (normProject == null || normNode == null) {
            return null;
        }
        ProjectDeviceBindingRecord found = devicesByKey.get(key(normTenant, normProject, normNode));
        return found == null ? null : found.copy();
    }

    @Override
    public synchronized List<ProjectDeviceBindingRecord> listDeviceBindingsForPrincipal(String tenantId,
                                                                                        String projectId,
                                                                                        String principalId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normProject = HarnessSupport.requireText(projectId, "projectId");
        String normPrincipal = HarnessSupport.requireText(principalId, "principalId");
        List<ProjectDeviceBindingRecord> out = new ArrayList<ProjectDeviceBindingRecord>();
        for (ProjectDeviceBindingRecord binding : devicesByKey.values()) {
            if (normTenant.equals(binding.getTenantId())
                    && normProject.equals(binding.getProjectId())
                    && normPrincipal.equals(binding.getOwnerPrincipalId())) {
                out.add(binding.copy());
            }
        }
        return Collections.unmodifiableList(out);
    }

    @Override
    public synchronized List<ProjectDeviceBindingRecord> listDeviceBindingsForNode(String tenantId, String nodeId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normNode = HarnessSupport.requireText(nodeId, "nodeId");
        List<ProjectDeviceBindingRecord> out = new ArrayList<ProjectDeviceBindingRecord>();
        for (ProjectDeviceBindingRecord binding : devicesByKey.values()) {
            if (normTenant.equals(binding.getTenantId()) && normNode.equals(binding.getNodeId())) {
                out.add(binding.copy());
            }
        }
        return Collections.unmodifiableList(out);
    }

    @Override
    public synchronized List<String> blockDevicesForPrincipal(String tenantId,
                                                            String projectId,
                                                            String principalId,
                                                            String reason,
                                                            long nowEpochMs) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normProject = HarnessSupport.requireText(projectId, "projectId");
        String normPrincipal = HarnessSupport.requireText(principalId, "principalId");
        List<String> blocked = new ArrayList<String>();
        for (ProjectDeviceBindingRecord binding : devicesByKey.values()) {
            if (normTenant.equals(binding.getTenantId())
                    && normProject.equals(binding.getProjectId())
                    && normPrincipal.equals(binding.getOwnerPrincipalId())) {
                binding.setBlocked(true);
                binding.setBlockReason(reason);
                binding.setBlockedAtEpochMs(nowEpochMs);
                binding.setUpdatedAtEpochMs(nowEpochMs);
                blocked.add(binding.getNodeId());
            }
        }
        Collections.sort(blocked);
        return Collections.unmodifiableList(blocked);
    }

    @Override
    public synchronized boolean isDeviceBlockedForClaims(String tenantId, String nodeId, String projectId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normNode = HarnessSupport.trimToNull(nodeId);
        if (normNode == null) {
            return false;
        }
        String normProject = HarnessSupport.trimToNull(projectId);
        if (normProject != null) {
            ProjectDeviceBindingRecord binding = devicesByKey.get(key(normTenant, normProject, normNode));
            if (binding != null) {
                if (binding.isBlocked()) {
                    return true;
                }
                ProjectMemberRecord owner = membersByKey.get(key(normTenant, normProject, binding.getOwnerPrincipalId()));
                return owner == null || owner.getStatus() != ProjectMemberStatus.ACTIVE;
            }
            boolean hasProjectAcl = !listMembers(normTenant, normProject).isEmpty()
                    || bindingSpecsByKey.containsKey(specKey(normTenant, normProject));
            if (hasProjectAcl || !listDeviceBindingsForNode(normTenant, normNode).isEmpty()) {
                return true;
            }
            return false;
        }
        List<ProjectDeviceBindingRecord> bindings = listDeviceBindingsForNode(normTenant, normNode);
        if (bindings.isEmpty()) {
            return false;
        }
        boolean hasActiveUnblocked = false;
        for (ProjectDeviceBindingRecord binding : bindings) {
            if (binding.isBlocked()) {
                return true;
            }
            ProjectMemberRecord owner = membersByKey.get(
                    key(normTenant, binding.getProjectId(), binding.getOwnerPrincipalId()));
            if (owner != null && owner.getStatus() == ProjectMemberStatus.ACTIVE) {
                hasActiveUnblocked = true;
            }
        }
        return !hasActiveUnblocked;
    }

    @Override
    public synchronized ProjectBindingSpec saveBindingSpec(ProjectBindingSpec spec) {
        if (spec == null) {
            throw new HarnessValidationException("bindingSpec is required");
        }
        String tenantId = TenantContext.normalizeTenantId(spec.getTenantId());
        String projectId = HarnessSupport.requireText(spec.getProjectId(), "projectId");
        ProjectBindingSpec copy = spec.copy();
        copy.setTenantId(tenantId);
        copy.setProjectId(projectId);
        specsByKey.put(key(tenantId, projectId), copy);
        return copy.copy();
    }

    @Override
    public synchronized ProjectBindingSpec findBindingSpec(String tenantId, String projectId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normProject = HarnessSupport.trimToNull(projectId);
        if (normProject == null) {
            return null;
        }
        ProjectBindingSpec found = specsByKey.get(key(normTenant, normProject));
        return found == null ? null : found.copy();
    }

    @Override
    public synchronized List<String> listProjectIds(String tenantId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        Set<String> ids = new TreeSet<String>();
        for (ProjectMemberRecord member : membersByKey.values()) {
            if (normTenant.equals(member.getTenantId()) && member.getProjectId() != null) {
                ids.add(member.getProjectId());
            }
        }
        for (ProjectBindingSpec spec : specsByKey.values()) {
            if (normTenant.equals(spec.getTenantId()) && spec.getProjectId() != null) {
                ids.add(spec.getProjectId());
            }
        }
        return Collections.unmodifiableList(new ArrayList<String>(ids));
    }

    private ProjectMemberRecord attachActiveDevices(ProjectMemberRecord member) {
        List<String> deviceIds = new ArrayList<String>();
        for (ProjectDeviceBindingRecord binding : devicesByKey.values()) {
            if (member.getTenantId().equals(binding.getTenantId())
                    && member.getProjectId().equals(binding.getProjectId())
                    && member.getPrincipalId().equals(binding.getOwnerPrincipalId())
                    && !binding.isBlocked()) {
                deviceIds.add(binding.getNodeId());
            }
        }
        Collections.sort(deviceIds);
        member.setBoundDeviceIds(deviceIds);
        return member;
    }

    private static String key(String a, String b) {
        return a + "|" + b;
    }

    private static String key(String a, String b, String c) {
        return a + "|" + b + "|" + c;
    }
}
