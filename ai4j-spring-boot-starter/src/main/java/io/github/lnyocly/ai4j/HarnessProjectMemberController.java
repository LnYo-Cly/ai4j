package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.auth.ProjectDeviceBindingRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.ProjectBindingSpec;
import io.github.lnyocly.ai4j.harness.auth.ProjectInviteCreateRequest;
import io.github.lnyocly.ai4j.harness.auth.ProjectInviteIssueResult;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberRecord;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberRevokeResult;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberRole;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberService;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Boot 2/3/4-compatible REST controller exposing project-scoped human membership,
 * single-use invitations, approval/role/revocation governance, and project binding specs
 * under {@code /api/harness/projects/**} (zero {@code javax.servlet}/{@code jakarta.servlet} references).
 */
@RestController
public class HarnessProjectMemberController {

    private final HarnessCenterSupport support;
    private final ProjectMemberService memberService;

    public HarnessProjectMemberController(HarnessCommandGateway gateway,
                                          FleetCenterService fleetCenter,
                                          AiHarnessProperties properties,
                                          HarnessCenterSseHub sseHub,
                                          JdbcNodeOnboardingStore nodeOnboardingStore,
                                          HarnessAuthorizer authorizer,
                                          List<IdentityProvider> identityProviders,
                                          List<DirectoryResolver> directoryResolvers,
                                          ExtensionRegistry extensionRegistry,
                                          HarnessTenantWakePublisher wakePublisher,
                                          ProjectMemberService memberService) {
        if (memberService == null) {
            throw new IllegalArgumentException("ProjectMemberService is required");
        }
        this.support = new HarnessCenterSupport(
                gateway, fleetCenter, properties, sseHub, nodeOnboardingStore,
                authorizer, identityProviders, directoryResolvers, extensionRegistry, wakePublisher);
        this.memberService = memberService;
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/projects")
    public Map<String, Object> listAuthorizedProjects(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(requestedTenant, caller);
            List<ProjectBindingSpec> projects = memberService.listAuthorizedProjects(caller);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("tenantId", caller.getTenantId());
            out.put("principalId", caller.getPrincipalId());
            out.put("count", Integer.valueOf(projects.size()));
            out.put("projects", projects);
            return out;
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/projects")
    public ResponseEntity<Map<String, Object>> createProject(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);
        final String projectId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("projectId")));
        if (projectId == null) {
            throw new HarnessValidationException("projectId is required");
        }
        AuthPrincipal caller = authenticateCaller(authorization, null, null, requestedTenant);
        if (caller.isWorkerNode()) {
            throw new HarnessAuthorizationException(ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE,
                    "device credential cannot register a project");
        }
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(requestedTenant, caller);
            String tenantId = caller.getTenantId();
            support.authorizer.check(AuthorizationRequest.builder()
                    .principal(caller)
                    .targetTenantId(tenantId)
                    .action(AuthAction.CREATE_WORK)
                    .resourceType("project_registry")
                    .resourceId(projectId)
                    .build());
            boolean isTenantAdmin = caller.hasRole(TenantRole.TENANT_ADMIN)
                    || HarnessProjectScopeGuard.resolveVisibility(support.authorizer, tenantId, caller).canAccessProject(projectId);
            if (!isTenantAdmin) {
                throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_FORBIDDEN,
                        "TENANT_ADMIN role is required to register a new project ledger");
            }
            ProjectBindingSpec spec = memberService.configureBindingSpec(
                    tenantId,
                    projectId,
                    HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("centerId"))),
                    HarnessCenterSupport.asStringList(payload.get("allowedRepoRemotes")),
                    HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("repoFingerprint"))),
                    HarnessCenterSupport.asBoolean(payload.get("approvalRequired"), false));
            ProjectMemberRecord owner = memberService.seedActiveMember(
                    tenantId, projectId, caller.getPrincipalId(),
                    caller.getDisplayName(), caller.getEmail(),
                    ProjectMemberRole.ADMIN, caller.getPrincipalId());
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("project", memberService.getBindingSpec(caller, projectId));
            out.put("bindingSpec", spec);
            out.put("owner", owner);
            return ResponseEntity.ok(out);
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/projects/{projectId}/invites")
    public ResponseEntity<Map<String, Object>> createInvite(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @PathVariable("projectId") final String projectId,
            @RequestBody(required = false) Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);
        final ProjectMemberRole role = parseMemberRole(HarnessCenterSupport.asString(payload.get("role")), true);
        final long expiresAt = HarnessCenterSupport.asLong(
                payload.containsKey("expiresAtEpochMs") ? payload.get("expiresAtEpochMs") : payload.get("expiresAt"), 0L);
        final long ttlSeconds = HarnessCenterSupport.asLong(payload.get("ttlSeconds"), 0L);
        final long ttlMillis = HarnessCenterSupport.asLong(payload.get("ttlMillis"), 0L);
        final boolean requiresApproval = HarnessCenterSupport.asBoolean(payload.get("requiresApproval"), false);
        final String targetPrincipalId = HarnessCenterSupport.trimToNull(
                HarnessCenterSupport.asString(payload.get("targetPrincipalId")));

        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(requestedTenant, caller);
            ProjectInviteIssueResult issued = memberService.createInvite(
                    caller,
                    projectId,
                    ProjectInviteCreateRequest.builder()
                            .role(role)
                            .targetPrincipalId(targetPrincipalId)
                            .expiresAtEpochMs(expiresAt)
                            .ttlSeconds(ttlSeconds)
                            .ttlMillis(ttlMillis)
                            .requiresApproval(requiresApproval)
                            .build());
            Map<String, Object> evt = new LinkedHashMap<String, Object>();
            evt.put("projectId", projectId);
            evt.put("inviteId", issued.getInvite().getInviteId());
            evt.put("role", issued.getInvite().getRole().name());
            support.sseHub.publishEvent(caller.getTenantId(), "project.invite_created",
                    "PROJECT_INVITE", issued.getInvite().getInviteId(), 0L, evt);

            Map<String, Object> response = new LinkedHashMap<String, Object>();
            response.put("invite", issued.getInvite());
            response.put("token", issued.getToken());
            response.put("tokenHash", issued.getTokenHash());
            response.put("expiresAtEpochMs", Long.valueOf(issued.getExpiresAtEpochMs()));
            return ResponseEntity.ok(response);
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/projects/invites/{token}/accept")
    public ResponseEntity<Map<String, Object>> acceptInvite(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @PathVariable("token") final String token,
            @RequestBody(required = false) Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);

        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(requestedTenant, caller);
            ProjectMemberRecord member = memberService.acceptInvite(caller, token);
            Map<String, Object> evt = new LinkedHashMap<String, Object>();
            evt.put("projectId", member.getProjectId());
            evt.put("principalId", member.getPrincipalId());
            evt.put("role", member.getRole().name());
            evt.put("status", member.getStatus().name());
            support.sseHub.publishEvent(caller.getTenantId(), "project.member_joined",
                    "PROJECT_MEMBER", member.getProjectId() + ":" + member.getPrincipalId(), 0L, evt);

            Map<String, Object> response = new LinkedHashMap<String, Object>();
            response.put("member", member);
            response.put("projectId", member.getProjectId());
            response.put("principalId", member.getPrincipalId());
            response.put("role", member.getRole().name());
            response.put("status", member.getStatus().name());
            response.put("grantGeneration", Long.valueOf(member.getGrantGeneration()));
            return ResponseEntity.ok(response);
        }
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/projects/{projectId}/members")
    public Map<String, Object> listMembers(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @PathVariable("projectId") final String projectId) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(requestedTenant, caller);
            List<ProjectMemberRecord> members = memberService.listMembers(caller, projectId);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("tenantId", caller.getTenantId());
            out.put("projectId", projectId);
            out.put("count", Integer.valueOf(members.size()));
            out.put("members", members);
            out.put("privateSessionsIsolated", Boolean.TRUE);
            return out;
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/projects/{projectId}/devices/{nodeId}/bind")
    public Map<String, Object> bindProjectDevice(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenant,
            @PathVariable("projectId") String projectId, @PathVariable("nodeId") String nodeId,
            @RequestBody Map<String, Object> body) {
        ZeroCredentialGuard.validatePayload(body);
        AuthPrincipal caller = authenticateCaller(authorization, null, null, tenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(tenant, caller);
            support.authorizer.check(AuthorizationRequest.builder().principal(caller)
                    .targetTenantId(caller.getTenantId()).targetNodeId(nodeId)
                    .action(AuthAction.APPROVE_NODE).resourceType("project_device")
                    .resourceId(nodeId).attribute("projectId", projectId).build());
            FleetNodeRecord node = support.nodeOnboardingStore == null ? null
                    : support.nodeOnboardingStore.getNode(caller.getTenantId(), nodeId);
            if (node == null || !node.isAcceptingNewClaims()) {
                throw new HarnessValidationException("an active enrolled node is required");
            }
            ProjectDeviceBindingRecord binding = memberService.bindDeviceToMember(caller, projectId, nodeId,
                    HarnessCenterSupport.asString(body.get("ownerPrincipalId")));
            return Collections.<String, Object>singletonMap("binding", binding);
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/projects/{projectId}/members/{principalId}/approve")
    public ResponseEntity<Map<String, Object>> approveMember(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @PathVariable("projectId") final String projectId,
            @PathVariable("principalId") final String principalId,
            @RequestBody(required = false) Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);

        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(requestedTenant, caller);
            ProjectMemberRecord approved = memberService.approveMember(caller, projectId, principalId);
            Map<String, Object> evt = new LinkedHashMap<String, Object>();
            evt.put("projectId", projectId);
            evt.put("principalId", principalId);
            evt.put("status", approved.getStatus().name());
            support.sseHub.publishEvent(caller.getTenantId(), "project.member_approved",
                    "PROJECT_MEMBER", projectId + ":" + principalId, 0L, evt);

            Map<String, Object> response = new LinkedHashMap<String, Object>();
            response.put("member", approved);
            response.put("approved", Boolean.TRUE);
            return ResponseEntity.ok(response);
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/projects/{projectId}/members/{principalId}/role")
    public ResponseEntity<Map<String, Object>> changeRole(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @PathVariable("projectId") final String projectId,
            @PathVariable("principalId") final String principalId,
            @RequestBody(required = false) Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);
        ProjectMemberRole newRole = parseMemberRole(HarnessCenterSupport.asString(payload.get("role")), false);

        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(requestedTenant, caller);
            ProjectMemberRecord updated = memberService.changeRole(caller, projectId, principalId, newRole);
            Map<String, Object> evt = new LinkedHashMap<String, Object>();
            evt.put("projectId", projectId);
            evt.put("principalId", principalId);
            evt.put("role", updated.getRole().name());
            support.sseHub.publishEvent(caller.getTenantId(), "project.member_role_changed",
                    "PROJECT_MEMBER", projectId + ":" + principalId, 0L, evt);

            Map<String, Object> response = new LinkedHashMap<String, Object>();
            response.put("member", updated);
            return ResponseEntity.ok(response);
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/projects/{projectId}/members/{principalId}/revoke")
    public ResponseEntity<Map<String, Object>> revokeMember(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @PathVariable("projectId") final String projectId,
            @PathVariable("principalId") final String principalId,
            @RequestBody(required = false) Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);
        String reason = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("reason")));

        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(requestedTenant, caller);
            ProjectMemberRevokeResult result = memberService.revokeMember(caller, projectId, principalId, reason);
            Map<String, Object> evt = new LinkedHashMap<String, Object>();
            evt.put("projectId", projectId);
            evt.put("principalId", principalId);
            evt.put("blockedDeviceIds", result.getBlockedDeviceIds());
            evt.put("activeTaskCount", Integer.valueOf(result.getActiveTaskCount()));
            support.sseHub.publishEvent(caller.getTenantId(), "project.member_revoked",
                    "PROJECT_MEMBER", projectId + ":" + principalId, 0L, evt);

            Map<String, Object> response = new LinkedHashMap<String, Object>();
            response.put("member", result.getMember());
            response.put("sessionsRevoked", Boolean.valueOf(result.isSessionsRevoked()));
            response.put("rbacGrantsRevoked", Boolean.valueOf(result.isRbacGrantsRevoked()));
            response.put("blockedDeviceIds", result.getBlockedDeviceIds());
            response.put("handoffExports", result.getHandoffExports());
            response.put("activeTaskCount", Integer.valueOf(result.getActiveTaskCount()));
            response.put("handoffSummary", result.getHandoffSummary());
            response.put("revokedAtEpochMs", Long.valueOf(result.getRevokedAtEpochMs()));
            return ResponseEntity.ok(response);
        }
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/projects/{projectId}/binding-spec")
    public ProjectBindingSpec getBindingSpec(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @PathVariable("projectId") final String projectId) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(requestedTenant, caller);
            return memberService.getBindingSpec(caller, projectId);
        }
    }

    // ---- Uniform HTTP Exception Translation (410 / 409 / 403 / 401 / 404 / 400) ----

    @ExceptionHandler(HarnessAuthorizationException.class)
    public ResponseEntity<Map<String, Object>> handleAuthorizationException(HarnessAuthorizationException ex) {
        String code = ex.getErrorCode() == null ? HarnessAuthorizationException.ERROR_FORBIDDEN : ex.getErrorCode();
        int status = HarnessCenterSupport.isUnauthenticatedCode(code) ? 401 : 403;
        Map<String, Object> body = HarnessCenterSupport.errorBody(code, ex.getMessage());
        if (ProjectMemberService.ERROR_INVITE_PRINCIPAL_MISMATCH.equals(code)) {
            body.put("reinviteHint", ProjectMemberService.REINVITE_HINT_MISMATCH);
        }
        return ResponseEntity.status(status).body(body);
    }

    @ExceptionHandler(HarnessConflictException.class)
    public ResponseEntity<Map<String, Object>> handleConflictException(HarnessConflictException ex) {
        String code = ex.getErrorCode() == null ? "CONFLICT" : ex.getErrorCode();
        Map<String, Object> body = HarnessCenterSupport.errorBody(code, ex.getMessage());
        if (ProjectMemberService.ERROR_INVITE_USED.equals(code)) {
            body.put("reinviteHint", ProjectMemberService.REINVITE_HINT_USED);
        } else if (ProjectMemberService.ERROR_MEMBER_REVOKED_REINVITE_REQUIRED.equals(code)) {
            body.put("reinviteHint", ProjectMemberService.REINVITE_HINT_REVOKED);
        }
        return ResponseEntity.status(409).body(body);
    }

    @ExceptionHandler(HarnessValidationException.class)
    public ResponseEntity<Map<String, Object>> handleValidationException(HarnessValidationException ex) {
        String code = ex.getErrorCode() == null ? "VALIDATION_ERROR" : ex.getErrorCode();
        Map<String, Object> body = HarnessCenterSupport.errorBody(code, ex.getMessage());
        if (ProjectMemberService.ERROR_INVITE_EXPIRED.equals(code)) {
            body.put("reinviteHint", ProjectMemberService.REINVITE_HINT_EXPIRED);
            return ResponseEntity.status(410).body(body);
        }
        int status = isNotFoundCode(code) ? 404 : 400;
        return ResponseEntity.status(status).body(body);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(HarnessCenterSupport.errorBody("INVALID_ARGUMENT", ex.getMessage()));
    }

    // ---- Internal Helpers ----

    private AuthPrincipal authenticateCaller(String authorization,
                                             String nodeIdHeader,
                                             String nodeTokenHeader,
                                             String requestedTenant) {
        String trimmedNodeId = HarnessCenterSupport.trimToNull(nodeIdHeader);
        String trimmedNodeToken = HarnessCenterSupport.trimToNull(nodeTokenHeader);
        if (trimmedNodeId != null || trimmedNodeToken != null) {
            return support.authenticateEdgePrincipal(
                    authorization, trimmedNodeId, trimmedNodeToken, requestedTenant, false);
        }
        String bearer = HarnessCenterSupport.requireBearerToken(authorization);
        return support.authenticateBearer(bearer).principal;
    }

    private static void assertSameTenantIfExplicit(String requestedTenant, AuthPrincipal principal) {
        String explicit = HarnessCenterSupport.trimToNull(requestedTenant);
        if (explicit == null) {
            return;
        }
        String normalized = TenantContext.normalizeTenantId(explicit);
        if (!normalized.equals(principal.getTenantId())) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                    "cross-tenant access denied: principal tenant '" + principal.getTenantId()
                            + "' cannot access target tenant '" + normalized + "'");
        }
    }

    private static ProjectMemberRole parseMemberRole(String raw, boolean allowDefaultMember) {
        String trimmed = HarnessCenterSupport.trimToNull(raw);
        if (trimmed == null) {
            if (allowDefaultMember) {
                return ProjectMemberRole.MEMBER;
            }
            throw new HarnessValidationException("role is required (MEMBER | PROJECT_LEAD | REVIEWER | ADMIN)");
        }
        ProjectMemberRole parsed = ProjectMemberRole.fromName(trimmed);
        if (parsed == null) {
            throw new HarnessValidationException("Invalid project member role: " + raw);
        }
        return parsed;
    }

    private static boolean isNotFoundCode(String code) {
        return ProjectMemberService.ERROR_INVITE_NOT_FOUND.equals(code)
                || ProjectMemberService.ERROR_MEMBER_NOT_FOUND.equals(code);
    }
}
