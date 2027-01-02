package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.fleet.OrphanHandoffExport;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Domain service governing project-scoped human memberships, single-use invites,
 * RBAC synchronization, separate human-vs-device verification, member revocation
 * (instant session &amp; grant revocation + device claim blocking + {@link OrphanHandoffExport}),
 * and project binding specs.
 */
public final class ProjectMemberService {

    public static final String ERROR_INVITE_NOT_FOUND = "INVITE_NOT_FOUND";
    public static final String ERROR_INVITE_EXPIRED = "INVITE_EXPIRED";
    public static final String ERROR_INVITE_USED = "INVITE_USED";
    public static final String ERROR_INVITE_PRINCIPAL_MISMATCH = "INVITE_PRINCIPAL_MISMATCH";
    public static final String ERROR_MEMBER_NOT_FOUND = "MEMBER_NOT_FOUND";
    public static final String ERROR_MEMBER_NOT_ACTIVE = "MEMBER_NOT_ACTIVE";
    public static final String ERROR_MEMBER_ALREADY_ACTIVE = "MEMBER_ALREADY_ACTIVE";
    public static final String ERROR_MEMBER_STATE_INVALID = "MEMBER_STATE_INVALID";
    public static final String ERROR_MEMBER_REVOKED_REINVITE_REQUIRED = "MEMBER_REVOKED_REINVITE_REQUIRED";

    public static final String REINVITE_HINT_EXPIRED =
            "Ask a PROJECT_LEAD or ADMIN to issue a brand-new single-use invite.";
    public static final String REINVITE_HINT_USED =
            "Single-use invite cannot be replayed; ask a PROJECT_LEAD or ADMIN for a new invite.";
    public static final String REINVITE_HINT_MISMATCH =
            "Sign in as the targeted principal or ask a PROJECT_LEAD or ADMIN for an invite addressed to your principalId.";
    public static final String REINVITE_HINT_REVOKED =
            "Revoked members cannot reuse previous grants/sessions; issue and accept a brand-new invite to rejoin.";

    public static final long DEFAULT_INVITE_TTL_MILLIS = 24L * 60L * 60L * 1000L;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final ProjectMemberStore store;
    private final JdbcRbacAuthorizer rbacAuthorizer;
    private final Supplier<List<IdentityProvider>> identityProvidersSupplier;
    private final HarnessCommandGateway gateway;
    private final String defaultCenterId;
    private final LongSupplier clock;

    public ProjectMemberService(ProjectMemberStore store) {
        this(store, null, null, null, "ai4j-center", System::currentTimeMillis);
    }

    public ProjectMemberService(ProjectMemberStore store,
                                JdbcRbacAuthorizer rbacAuthorizer,
                                Supplier<List<IdentityProvider>> identityProvidersSupplier,
                                HarnessCommandGateway gateway,
                                String defaultCenterId,
                                LongSupplier clock) {
        if (store == null) {
            throw new IllegalArgumentException("ProjectMemberStore is required");
        }
        this.store = store;
        this.rbacAuthorizer = rbacAuthorizer;
        this.identityProvidersSupplier = identityProvidersSupplier;
        this.gateway = gateway;
        this.defaultCenterId = HarnessSupport.trimToNull(defaultCenterId) == null
                ? "ai4j-center" : defaultCenterId.trim();
        this.clock = clock == null ? System::currentTimeMillis : clock;
        if (this.rbacAuthorizer != null) {
            this.rbacAuthorizer.setProjectMemberStore(this.store);
        }
    }

    public ProjectMemberStore getStore() {
        return store;
    }

    /** Bootstraps an active project member directly (for server bootstrap or test setup). */
    public ProjectMemberRecord seedActiveMember(String tenantId,
                                                String projectId,
                                                String principalId,
                                                String displayName,
                                                String email,
                                                ProjectMemberRole role,
                                                String seededBy) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normProject = HarnessSupport.requireText(projectId, "projectId");
        String normPrincipal = HarnessSupport.requireText(principalId, "principalId");
        ProjectMemberRole effectiveRole = role == null ? ProjectMemberRole.ADMIN : role;
        long now = clock.getAsLong();
        ProjectMemberRecord existing = store.findMember(normTenant, normProject, normPrincipal);
        ProjectMemberRecord record = ProjectMemberRecord.builder()
                .tenantId(normTenant)
                .projectId(normProject)
                .principalId(normPrincipal)
                .displayName(HarnessSupport.trimToNull(displayName) == null ? normPrincipal : displayName.trim())
                .email(HarnessSupport.trimToNull(email))
                .role(effectiveRole)
                .status(ProjectMemberStatus.ACTIVE)
                .inviteId("bootstrap")
                .grantGeneration(existing == null ? 1L : existing.getGrantGeneration() + 1L)
                .invitedBy(HarnessSupport.trimToNull(seededBy) == null ? "bootstrap" : seededBy.trim())
                .approvedBy(HarnessSupport.trimToNull(seededBy) == null ? "bootstrap" : seededBy.trim())
                .approvedAtEpochMs(now)
                .joinedAtEpochMs(now)
                .updatedAtEpochMs(now)
                .version(existing == null ? 1L : existing.getVersion() + 1L)
                .build();
        ProjectMemberRecord saved = store.saveMember(record);
        syncRbacGrant(normTenant, normProject, normPrincipal, effectiveRole, record.getApprovedBy());
        return saved;
    }

    /** Creates a single-use human project invite. Requires caller to be ADMIN or PROJECT_LEAD on the project. */
    public ProjectInviteIssueResult createInvite(AuthPrincipal caller,
                                                 String projectId,
                                                 ProjectInviteCreateRequest request) {
        String normProject = HarnessSupport.requireText(projectId, "projectId");
        String tenantId = requireProjectManager(caller, null, normProject);
        ProjectInviteCreateRequest req = request == null ? new ProjectInviteCreateRequest() : request;
        ProjectMemberRole role = req.getRole() == null ? ProjectMemberRole.MEMBER : req.getRole();
        if (role.isProjectAdmin() && !isProjectAdminOrTenantAdmin(tenantId, normProject, caller)) {
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "PROJECT_LEAD cannot invite or grant ADMIN role on project '" + normProject + "'");
        }

        long now = clock.getAsLong();
        long expiresAt;
        if (req.getExpiresAtEpochMs() > 0L) {
            expiresAt = req.getExpiresAtEpochMs();
        } else if (req.getTtlMillis() > 0L) {
            expiresAt = now + req.getTtlMillis();
        } else if (req.getTtlSeconds() > 0L) {
            expiresAt = now + (req.getTtlSeconds() * 1000L);
        } else if (req.getTtlSeconds() < 0L || req.getTtlMillis() < 0L) {
            throw new HarnessValidationException("invite ttl must be positive");
        } else {
            expiresAt = now + DEFAULT_INVITE_TTL_MILLIS;
        }

        String rawToken = generateSecret("pinv_", 24);
        String tokenHash = HarnessDigests.sha256Hex(rawToken);
        String inviteId = "pinv_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);

        ProjectInviteRecord record = ProjectInviteRecord.builder()
                .inviteId(inviteId)
                .tenantId(tenantId)
                .projectId(normProject)
                .role(role)
                .targetPrincipalId(HarnessSupport.trimToNull(req.getTargetPrincipalId()))
                .requiresApproval(req.isRequiresApproval())
                .status(ProjectInviteStatus.PENDING)
                .tokenHash(tokenHash)
                .invitedBy(caller.getPrincipalId())
                .createdAtEpochMs(now)
                .expiresAtEpochMs(expiresAt)
                .updatedAtEpochMs(now)
                .version(1L)
                .build();
        ProjectInviteRecord created = store.createInvite(record);
        return ProjectInviteIssueResult.builder()
                .invite(created)
                .token(rawToken)
                .tokenHash(tokenHash)
                .expiresAtEpochMs(expiresAt)
                .build();
    }

    /** Atomically accepts a single-use project invite for the authenticated human principal. */
    public ProjectMemberRecord acceptInvite(AuthPrincipal caller, String rawToken) {
        requireHumanCaller(caller, null);
        String token = HarnessSupport.requireText(rawToken, "token");
        String tokenHash = HarnessDigests.sha256Hex(token);
        String tenantId = caller.getTenantId();
        long now = clock.getAsLong();

        ProjectMemberRecord member = store.acceptInviteAtomically(
                tenantId, tokenHash, caller.getPrincipalId(), caller.getDisplayName(), caller.getEmail(), now);
        if (member.getStatus() == ProjectMemberStatus.ACTIVE) {
            syncRbacGrant(tenantId, member.getProjectId(), member.getPrincipalId(),
                    member.getRole(), member.getApprovedBy());
        }
        return member;
    }

    /** Lists team members of {@code projectId}. Rejects unauthenticated callers and device-only credentials. */
    public List<ProjectMemberRecord> listMembers(AuthPrincipal caller, String projectId) {
        String normProject = HarnessSupport.requireText(projectId, "projectId");
        String tenantId = requireActiveHumanMemberOrTenantAdmin(caller, null, normProject);
        return store.listMembers(tenantId, normProject);
    }

    /** Approves a {@code PENDING_APPROVAL} member into {@code ACTIVE} and syncs RBAC grant. */
    public ProjectMemberRecord approveMember(AuthPrincipal caller, String projectId, String targetPrincipalId) {
        String normProject = HarnessSupport.requireText(projectId, "projectId");
        String normTarget = HarnessSupport.requireText(targetPrincipalId, "principalId");
        String tenantId = requireProjectManager(caller, null, normProject);

        ProjectMemberRecord existing = store.findMember(tenantId, normProject, normTarget);
        if (existing == null) {
            throw new HarnessValidationException(ERROR_MEMBER_NOT_FOUND,
                    "Project member not found: " + normTarget);
        }
        if (existing.getStatus() == ProjectMemberStatus.REVOKED) {
            throw new HarnessConflictException(ERROR_MEMBER_REVOKED_REINVITE_REQUIRED,
                    "Cannot approve revoked member '" + normTarget + "'. " + REINVITE_HINT_REVOKED);
        }
        if (existing.getStatus() != ProjectMemberStatus.PENDING_APPROVAL) {
            throw new HarnessConflictException(ERROR_MEMBER_STATE_INVALID,
                    "Member must be PENDING_APPROVAL to approve, current status: " + existing.getStatus());
        }
        if (existing.getRole() != null && existing.getRole().isProjectAdmin()
                && !isProjectAdminOrTenantAdmin(tenantId, normProject, caller)) {
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "PROJECT_LEAD cannot approve an ADMIN member on project '" + normProject + "'");
        }
        long now = clock.getAsLong();
        ProjectMemberRecord updated = existing.toBuilder()
                .status(ProjectMemberStatus.ACTIVE)
                .approvedBy(caller.getPrincipalId())
                .approvedAtEpochMs(now)
                .updatedAtEpochMs(now)
                .version(Math.max(1L, existing.getVersion()) + 1L)
                .build();
        ProjectMemberRecord saved = store.saveMember(updated);
        syncRbacGrant(tenantId, normProject, normTarget, saved.getRole(), caller.getPrincipalId());
        return saved;
    }

    /** Changes a non-revoked member's role and syncs tenant RBAC grants. */
    public ProjectMemberRecord changeRole(AuthPrincipal caller,
                                          String projectId,
                                          String targetPrincipalId,
                                          ProjectMemberRole newRole) {
        String normProject = HarnessSupport.requireText(projectId, "projectId");
        String normTarget = HarnessSupport.requireText(targetPrincipalId, "principalId");
        if (newRole == null) {
            throw new HarnessValidationException("role is required");
        }
        String tenantId = requireProjectManager(caller, null, normProject);

        ProjectMemberRecord existing = store.findMember(tenantId, normProject, normTarget);
        if (existing == null) {
            throw new HarnessValidationException(ERROR_MEMBER_NOT_FOUND,
                    "Project member not found: " + normTarget);
        }
        if (existing.getStatus() == ProjectMemberStatus.REVOKED) {
            throw new HarnessConflictException(ERROR_MEMBER_REVOKED_REINVITE_REQUIRED,
                    "Cannot change role of revoked member '" + normTarget + "'. " + REINVITE_HINT_REVOKED);
        }
        enforceRoleHierarchyForMutation(tenantId, normProject, caller, normTarget, existing.getRole(), newRole, "change role of");
        ProjectMemberRole previousRole = existing.getRole();
        long now = clock.getAsLong();
        ProjectMemberRecord updated = existing.toBuilder()
                .role(newRole)
                .updatedAtEpochMs(now)
                .version(Math.max(1L, existing.getVersion()) + 1L)
                .build();
        ProjectMemberRecord saved = store.saveMember(updated);
        if (saved.getStatus() == ProjectMemberStatus.ACTIVE) {
            reconcileRbacRoles(tenantId, normProject, normTarget, previousRole, newRole, caller.getPrincipalId());
        }
        return saved;
    }

    /**
     * Revokes a project member: marks {@code REVOKED}, revokes pending invites, immediately revokes
     * active principal sessions &amp; RBAC grants, blocks new claims from owned devices for this project,
     * and exports a real {@link OrphanHandoffExport} handoff checklist of non-private active work.
     */
    public ProjectMemberRevokeResult revokeMember(AuthPrincipal caller,
                                                  String projectId,
                                                  String targetPrincipalId,
                                                  String reason) {
        String normProject = HarnessSupport.requireText(projectId, "projectId");
        String normTarget = HarnessSupport.requireText(targetPrincipalId, "principalId");
        String tenantId = requireProjectManager(caller, null, normProject);

        ProjectMemberRecord existing = store.findMember(tenantId, normProject, normTarget);
        if (existing == null) {
            throw new HarnessValidationException(ERROR_MEMBER_NOT_FOUND,
                    "Project member not found: " + normTarget);
        }
        enforceRoleHierarchyForMutation(tenantId, normProject, caller, normTarget, existing.getRole(), null, "revoke");

        long now = clock.getAsLong();
        String effectiveReason = HarnessSupport.trimToNull(reason) == null ? "revoked" : reason.trim();
        ProjectMemberRole previousRole = existing.getRole();

        ProjectMemberRecord revoked = existing.toBuilder()
                .status(ProjectMemberStatus.REVOKED)
                .revokedBy(caller.getPrincipalId())
                .revokedAtEpochMs(now)
                .revokeReason(effectiveReason)
                .updatedAtEpochMs(now)
                .version(Math.max(1L, existing.getVersion()) + 1L)
                .build();
        ProjectMemberRecord saved = store.saveMember(revoked);

        store.revokePendingInvitesForPrincipal(tenantId, normProject, normTarget, now);
        List<String> blockedDevices = store.blockDevicesForPrincipal(
                tenantId, normProject, normTarget, "MEMBER_REVOKED:" + effectiveReason, now);
        boolean sessionsRevoked = revokeActiveSessions(tenantId, normTarget);
        boolean rbacRevoked = revokeRbacGrantsAfterMemberRevoke(tenantId, normProject, normTarget, previousRole);
        List<OrphanHandoffExport> handoffExports = exportActiveWorkForHandoff(
                tenantId, normProject, normTarget, blockedDevices, now);

        String summary = handoffExports.isEmpty()
                ? "No active tasks required handoff for revoked member " + normTarget
                : "Exported " + handoffExports.size() + " active handoff item(s) for revoked member " + normTarget;

        return ProjectMemberRevokeResult.builder()
                .member(saved)
                .sessionsRevoked(sessionsRevoked)
                .rbacGrantsRevoked(rbacRevoked)
                .blockedDeviceIds(blockedDevices)
                .handoffExports(handoffExports)
                .activeTaskCount(handoffExports.size())
                .handoffSummary(summary)
                .revokedAtEpochMs(now)
                .build();
    }

    /** Binds an enrolled edge device to an active human member in {@code projectId}. */
    public ProjectDeviceBindingRecord bindDeviceToMember(AuthPrincipal caller,
                                                         String projectId,
                                                         String nodeId,
                                                         String ownerPrincipalId) {
        String normProject = HarnessSupport.requireText(projectId, "projectId");
        String normNode = HarnessSupport.requireText(nodeId, "nodeId");
        requireHumanCaller(caller, null);
        String tenantId = caller.getTenantId();
        String normOwner = HarnessSupport.trimToNull(ownerPrincipalId) == null
                ? caller.getPrincipalId() : ownerPrincipalId.trim();

        ProjectDeviceBindingRecord existing = store.findDeviceBinding(tenantId, normProject, normNode);
        if (!caller.getPrincipalId().equals(normOwner)
                || (existing != null && (existing.isBlocked() || !normOwner.equals(existing.getOwnerPrincipalId())))) {
            requireProjectManager(caller, tenantId, normProject);
        }
        ProjectMemberRecord owner = store.findMember(tenantId, normProject, normOwner);
        if (owner == null || owner.getStatus() != ProjectMemberStatus.ACTIVE) {
            throw new HarnessAuthorizationException(ERROR_MEMBER_NOT_ACTIVE,
                    "Device cannot be bound because principal '" + normOwner
                            + "' is not an ACTIVE member of project '" + normProject + "'");
        }
        long now = clock.getAsLong();
        return store.bindDevice(ProjectDeviceBindingRecord.builder()
                .tenantId(tenantId)
                .projectId(normProject)
                .nodeId(normNode)
                .ownerPrincipalId(normOwner)
                .blocked(false)
                .blockReason(null)
                .boundAtEpochMs(now)
                .blockedAtEpochMs(0L)
                .updatedAtEpochMs(now)
                .build());
    }

    /**
     * Separate human-vs-device verification: verifies that an enrolled device credential
     * is bound to an ACTIVE human project member and is not blocked. Rejects device-only
     * credentials without active human membership with {@code 403 MEMBER_NOT_ACTIVE}.
     */
    public ProjectMemberRecord verifyDeviceProjectAccess(AuthPrincipal devicePrincipal, String projectId) {
        if (devicePrincipal == null) {
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "authenticated principal is required");
        }
        String normProject = HarnessSupport.requireText(projectId, "projectId");
        String tenantId = devicePrincipal.getTenantId();
        String nodeId = HarnessSupport.trimToNull(devicePrincipal.getNodeId());
        if (nodeId == null) {
            throw new HarnessAuthorizationException(ERROR_MEMBER_NOT_ACTIVE,
                    "device nodeId is required for device access verification");
        }
        ProjectDeviceBindingRecord binding = store.findDeviceBinding(tenantId, normProject, nodeId);
        if (binding == null) {
            throw new HarnessAuthorizationException(ERROR_MEMBER_NOT_ACTIVE,
                    "Enrolled device '" + nodeId + "' has no active human membership binding in project '"
                            + normProject + "'");
        }
        if (binding.isBlocked()) {
            throw new HarnessAuthorizationException(ERROR_MEMBER_NOT_ACTIVE,
                    "Device '" + nodeId + "' is blocked from accessing project '" + normProject
                            + "' (" + binding.getBlockReason() + ")");
        }
        ProjectMemberRecord owner = store.findMember(tenantId, normProject, binding.getOwnerPrincipalId());
        if (owner == null || owner.getStatus() != ProjectMemberStatus.ACTIVE) {
            throw new HarnessAuthorizationException(ERROR_MEMBER_NOT_ACTIVE,
                    "Owning human member '" + binding.getOwnerPrincipalId()
                            + "' is not ACTIVE in project '" + normProject + "'");
        }
        return owner;
    }

    /** Verifies active human membership for {@code principal} in {@code projectId}. */
    public ProjectMemberRecord verifyActiveHumanMember(AuthPrincipal principal, String projectId) {
        requireHumanCaller(principal, null);
        String normProject = HarnessSupport.requireText(projectId, "projectId");
        ProjectMemberRecord member = store.findMember(principal.getTenantId(), normProject, principal.getPrincipalId());
        if (member == null || member.getStatus() != ProjectMemberStatus.ACTIVE) {
            throw new HarnessAuthorizationException(ERROR_MEMBER_NOT_ACTIVE,
                    "Principal '" + principal.getPrincipalId()
                            + "' is not an ACTIVE human member of project '" + normProject + "'");
        }
        return member;
    }

    /** Saves project-level binding metadata (centerId, allowedRepoRemotes, repoFingerprint, approvalRequired). */
    public ProjectBindingSpec configureBindingSpec(String tenantId,
                                                   String projectId,
                                                   String centerId,
                                                   List<String> allowedRepoRemotes,
                                                   String repoFingerprint,
                                                   boolean approvalRequired) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normProject = HarnessSupport.requireText(projectId, "projectId");
        return store.saveBindingSpec(ProjectBindingSpec.builder()
                .centerId(HarnessSupport.trimToNull(centerId) == null ? defaultCenterId : centerId.trim())
                .tenantId(normTenant)
                .projectId(normProject)
                .allowedRepoRemotes(HarnessSupport.copyList(allowedRepoRemotes))
                .repoFingerprint(HarnessSupport.trimToNull(repoFingerprint))
                .approvalRequired(approvalRequired)
                .privateSessionsIsolated(true)
                .updatedAtEpochMs(clock.getAsLong())
                .build());
    }

    /** Returns the effective {@link ProjectBindingSpec} for the authenticated caller in {@code projectId}. */
    public ProjectBindingSpec getBindingSpec(AuthPrincipal caller, String projectId) {
        if (caller == null) {
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "authenticated principal is required");
        }
        String normProject = HarnessSupport.requireText(projectId, "projectId");
        String tenantId = caller.getTenantId();

        ProjectMemberRecord resolvedMember;
        if (caller.isWorkerNode()) {
            // Enrolled device alone WITHOUT an active human member in this project MUST be rejected (403 MEMBER_NOT_ACTIVE).
            resolvedMember = verifyDeviceProjectAccess(caller, normProject);
        } else {
            resolvedMember = store.findMember(tenantId, normProject, caller.getPrincipalId());
            if (resolvedMember != null && resolvedMember.getStatus() == ProjectMemberStatus.REVOKED) {
                throw new HarnessAuthorizationException(ERROR_MEMBER_NOT_ACTIVE,
                        "Member '" + caller.getPrincipalId() + "' has been revoked from project '" + normProject + "'");
            }
            if (resolvedMember == null && !isTenantAdmin(tenantId, caller)) {
                throw new HarnessAuthorizationException(ERROR_MEMBER_NOT_ACTIVE,
                        "Principal '" + caller.getPrincipalId()
                                + "' is not a member of project '" + normProject + "'");
            }
        }

        return ProjectDirectoryQuerySupport.buildBindingSpec(
                store, defaultCenterId, clock.getAsLong(), tenantId, normProject, caller, resolvedMember);
    }

    /**
     * Lists all remote project ledgers the authenticated {@code caller} is authorized to view/bind
     * within their tenant. {@link TenantRole#TENANT_ADMIN} sees all non-revoked projects in the tenant;
     * normal human callers see only projects where their membership is {@code ACTIVE}; worker nodes see
     * only projects where their device binding is unblocked and owned by an {@code ACTIVE} human member.
     */
    public List<ProjectBindingSpec> listAuthorizedProjects(AuthPrincipal caller) {
        if (caller == null) {
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "authenticated principal is required");
        }
        long now = clock.getAsLong();
        if (caller.isExpired(now)) {
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_TOKEN_EXPIRED,
                    "principal session has expired");
        }
        boolean admin = !caller.isWorkerNode() && isTenantAdmin(caller.getTenantId(), caller);
        return ProjectDirectoryQuerySupport.listAuthorizedProjects(
                store, gateway, defaultCenterId, now, caller, admin);
    }

    /** Normalizes a raw scope key (e.g. {@code "project:proj-a"} or {@code "proj-a"}) into a canonical project ID. */
    public static String normalizeProjectId(String rawScope) {
        String trimmed = HarnessSupport.trimToNull(rawScope);
        if (trimmed == null) {
            return null;
        }
        if (trimmed.length() > 8 && "project:".equalsIgnoreCase(trimmed.substring(0, 8))) {
            return HarnessSupport.trimToNull(trimmed.substring(8));
        }
        return trimmed;
    }

    /** Returns true when a scope key or metadata denotes a private session that must never enter team views. */
    public static boolean isPrivateScopeOrMetadata(String scopeKey, Map<String, Object> metadata) {
        return ProjectMemberHandoffExporter.isPrivateScopeOrMetadata(scopeKey, metadata);
    }

    // ---- Internal Authorization & Sync Helpers ----

    private void requireHumanCaller(AuthPrincipal caller, String requestedTenant) {
        if (caller == null) {
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "authenticated human principal is required");
        }
        if (caller.isExpired(clock.getAsLong())) {
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_TOKEN_EXPIRED,
                    "principal session has expired");
        }
        if (caller.isWorkerNode()) {
            throw new HarnessAuthorizationException(ERROR_MEMBER_NOT_ACTIVE,
                    "Enrolled device credential cannot perform human membership operations without active human identity");
        }
        if (requestedTenant != null && !TenantContext.normalizeTenantId(requestedTenant).equals(caller.getTenantId())) {
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                    "cross-tenant access denied");
        }
    }

    private String requireProjectManager(AuthPrincipal caller, String requestedTenant, String projectId) {
        requireHumanCaller(caller, requestedTenant);
        String tenantId = caller.getTenantId();
        ProjectMemberRecord member = store.findMember(tenantId, projectId, caller.getPrincipalId());
        if (member != null) {
            if (member.getStatus() != ProjectMemberStatus.ACTIVE) {
                throw new HarnessAuthorizationException(ERROR_MEMBER_NOT_ACTIVE,
                        "Principal '" + caller.getPrincipalId() + "' is not ACTIVE in project '" + projectId + "'");
            }
            if (member.getRole() != null && member.getRole().canManageMembers()) {
                return tenantId;
            }
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "Role " + member.getRole() + " cannot manage members in project '" + projectId
                            + "' (requires ADMIN or PROJECT_LEAD)");
        }
        if (isTenantAdmin(tenantId, caller)) {
            return tenantId;
        }
        throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_FORBIDDEN,
                "Caller '" + caller.getPrincipalId() + "' must be ADMIN or PROJECT_LEAD on project '" + projectId + "'");
    }

    private String requireActiveHumanMemberOrTenantAdmin(AuthPrincipal caller, String requestedTenant, String projectId) {
        requireHumanCaller(caller, requestedTenant);
        String tenantId = caller.getTenantId();
        ProjectMemberRecord member = store.findMember(tenantId, projectId, caller.getPrincipalId());
        if (member != null) {
            if (member.getStatus() != ProjectMemberStatus.ACTIVE) {
                throw new HarnessAuthorizationException(ERROR_MEMBER_NOT_ACTIVE,
                        "Principal '" + caller.getPrincipalId() + "' is not ACTIVE in project '" + projectId + "'");
            }
            return tenantId;
        }
        if (isTenantAdmin(tenantId, caller)) {
            return tenantId;
        }
        throw new HarnessAuthorizationException(ERROR_MEMBER_NOT_ACTIVE,
                "Principal '" + caller.getPrincipalId() + "' is not an ACTIVE member of project '" + projectId + "'");
    }

    private boolean isTenantAdmin(String tenantId, AuthPrincipal caller) {
        if (caller.hasRole(TenantRole.TENANT_ADMIN)) {
            return true;
        }
        if (rbacAuthorizer != null) {
            return rbacAuthorizer.listRoles(tenantId, caller.getPrincipalId()).contains(TenantRole.TENANT_ADMIN);
        }
        return false;
    }

    private boolean isPrincipalTenantAdmin(String tenantId, String principalId) {
        if (rbacAuthorizer == null || principalId == null) {
            return false;
        }
        return rbacAuthorizer.listRoles(tenantId, principalId).contains(TenantRole.TENANT_ADMIN);
    }

    private boolean isProjectAdminOrTenantAdmin(String tenantId, String projectId, AuthPrincipal caller) {
        if (isTenantAdmin(tenantId, caller)) {
            return true;
        }
        ProjectMemberRecord callerMember = store.findMember(tenantId, projectId, caller.getPrincipalId());
        return callerMember != null
                && callerMember.getStatus() == ProjectMemberStatus.ACTIVE
                && callerMember.getRole() != null
                && callerMember.getRole().isProjectAdmin();
    }

    private void enforceRoleHierarchyForMutation(String tenantId,
                                                 String projectId,
                                                 AuthPrincipal caller,
                                                 String targetPrincipalId,
                                                 ProjectMemberRole existingTargetRole,
                                                 ProjectMemberRole requestedNewRole,
                                                 String operationLabel) {
        boolean callerIsTenantAdmin = isTenantAdmin(tenantId, caller);
        boolean callerIsAdmin = isProjectAdminOrTenantAdmin(tenantId, projectId, caller);
        if (requestedNewRole != null && requestedNewRole.isProjectAdmin() && !callerIsAdmin) {
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "PROJECT_LEAD cannot promote '" + targetPrincipalId + "' to ADMIN on project '" + projectId + "'");
        }
        if (existingTargetRole != null && existingTargetRole.isProjectAdmin() && !callerIsAdmin) {
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "PROJECT_LEAD cannot " + operationLabel + " ADMIN member '" + targetPrincipalId
                            + "' on project '" + projectId + "'");
        }
        if (isPrincipalTenantAdmin(tenantId, targetPrincipalId) && !callerIsTenantAdmin) {
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "Caller '" + caller.getPrincipalId() + "' cannot " + operationLabel
                            + " TENANT_ADMIN principal '" + targetPrincipalId + "'");
        }
    }

    private static TenantRole safeProjectMappedRole(ProjectMemberRole role) {
        if (role == null) {
            return null;
        }
        TenantRole mapped = role.toTenantRole();
        return mapped == TenantRole.TENANT_ADMIN ? TenantRole.WORK_OWNER : mapped;
    }

    private void syncRbacGrant(String tenantId,
                               String projectId,
                               String principalId,
                               ProjectMemberRole role,
                               String grantedBy) {
        TenantRole mapped = safeProjectMappedRole(role);
        if (rbacAuthorizer == null || mapped == null) {
            return;
        }
        rbacAuthorizer.grantRole(tenantId, principalId, mapped, "project:" + projectId, grantedBy);
    }

    private void reconcileRbacRoles(String tenantId,
                                    String projectId,
                                    String principalId,
                                    ProjectMemberRole previousRole,
                                    ProjectMemberRole newRole,
                                    String actorId) {
        if (rbacAuthorizer == null) {
            return;
        }
        TenantRole newMapped = safeProjectMappedRole(newRole);
        TenantRole prevMapped = safeProjectMappedRole(previousRole);
        if (newMapped != null) {
            rbacAuthorizer.grantRole(tenantId, principalId, newMapped, "project:" + projectId, actorId);
        }
        if (prevMapped != null && prevMapped != newMapped) {
            Set<TenantRole> stillNeeded = remainingActiveTenantRoles(tenantId, principalId);
            if (!stillNeeded.contains(prevMapped)) {
                rbacAuthorizer.revokeRole(tenantId, principalId, prevMapped);
            }
        }
    }

    private boolean revokeRbacGrantsAfterMemberRevoke(String tenantId,
                                                      String projectId,
                                                      String principalId,
                                                      ProjectMemberRole previousRole) {
        if (rbacAuthorizer == null) {
            return false;
        }
        Set<TenantRole> stillNeeded = remainingActiveTenantRoles(tenantId, principalId);
        boolean anyRevoked = false;
        TenantRole prevMapped = safeProjectMappedRole(previousRole);
        if (prevMapped != null && !stillNeeded.contains(prevMapped)) {
            anyRevoked |= rbacAuthorizer.revokeRole(tenantId, principalId, prevMapped);
        }
        if (stillNeeded.isEmpty()) {
            Set<TenantRole> currentRoles = rbacAuthorizer.listRoles(tenantId, principalId);
            for (TenantRole role : currentRoles) {
                if (role != TenantRole.TENANT_ADMIN) {
                    anyRevoked |= rbacAuthorizer.revokeRole(tenantId, principalId, role);
                }
            }
        }
        return anyRevoked;
    }

    private Set<TenantRole> remainingActiveTenantRoles(String tenantId, String principalId) {
        EnumSet<TenantRole> roles = EnumSet.noneOf(TenantRole.class);
        for (ProjectMemberRecord rec : store.listMembershipsForPrincipal(tenantId, principalId)) {
            if (rec != null && rec.getStatus() == ProjectMemberStatus.ACTIVE && rec.getRole() != null) {
                TenantRole mapped = safeProjectMappedRole(rec.getRole());
                if (mapped != null) {
                    roles.add(mapped);
                }
            }
        }
        return roles;
    }

    private boolean revokeActiveSessions(String tenantId, String principalId) {
        if (identityProvidersSupplier == null) {
            return false;
        }
        List<IdentityProvider> providers = identityProvidersSupplier.get();
        if (providers == null || providers.isEmpty()) {
            return false;
        }
        boolean revoked = false;
        for (IdentityProvider provider : providers) {
            if (provider != null) {
                provider.revokeSubjectSessions(tenantId, principalId, null);
                revoked = true;
            }
        }
        return revoked;
    }

    private List<OrphanHandoffExport> exportActiveWorkForHandoff(String tenantId,
                                                                 String projectId,
                                                                 String targetPrincipalId,
                                                                 List<String> blockedDevices,
                                                                 long nowEpochMs) {
        return ProjectMemberHandoffExporter.exportActiveWork(
                gateway, tenantId, projectId, targetPrincipalId, blockedDevices, nowEpochMs);
    }

    private static String generateSecret(String prefix, int numBytes) {
        byte[] bytes = new byte[numBytes];
        SECURE_RANDOM.nextBytes(bytes);
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
