package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentRecord;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentSpec;
import io.github.lnyocly.ai4j.harness.CursorPage;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewSpec;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FindingDisposition;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessBudgetPolicy;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;
import io.github.lnyocly.ai4j.harness.HarnessSliceUsage;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.LeaseClaimRequest;
import io.github.lnyocly.ai4j.harness.LeaseHeartbeatResult;
import io.github.lnyocly.ai4j.harness.ReviewFinding;
import io.github.lnyocly.ai4j.harness.ReviewRecord;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.SteerRecord;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.SupervisoryAgenda;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import io.github.lnyocly.ai4j.harness.WorkStatus;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthServiceKeys;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.SingleOwnerAuthorizer;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeStatus;
import io.github.lnyocly.ai4j.harness.fleet.FleetTopology;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.fleet.NodeApprovalResult;
import io.github.lnyocly.ai4j.harness.fleet.NodeEnrollmentRequest;
import io.github.lnyocly.ai4j.harness.fleet.NodeInviteIssueResult;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Opt-in Boot 2/3/4-compatible Harness Center Control Plane REST &amp; SSE controller
 * (zero {@code javax.servlet}/{@code jakarta.servlet} references).
 *
 * <p>Enforces on every request:</p>
 * <ul>
 *   <li>Token authentication via pluggable {@link IdentityProvider} / {@link JdbcNodeOnboardingStore}
 *       with atomic {@link AuthContext} + {@link TenantContext} binding and {@code finally} cleanup.</li>
 *   <li>Unbypassable {@link KernelGovernanceGuard#wrap(HarnessAuthorizer)} authorization.</li>
 *   <li>Zero-Credential Center enforcement ({@code 400 ZERO_CREDENTIAL_VIOLATION}).</li>
 *   <li>Fail-closed {@code Idempotency-Key} validation and durable deduplication on mutating endpoints.</li>
 *   <li>Minimum edge protocol version handshake ({@code 426 PROTOCOL_VERSION_UNSUPPORTED}).</li>
 *   <li>Strictly tenant-isolated SSE live streaming and {@code afterSeq}/{@code Last-Event-ID} catch-up.</li>
 * </ul>
 */
@RestController
public class HarnessCenterController {

    private static final long DEFAULT_EDGE_LEASE_MILLIS = 60_000L;

    private final HarnessCommandGateway gateway;
    private final FleetCenterService fleetCenter;
    private final AiHarnessProperties properties;
    private final HarnessCenterSseHub sseHub;
    private final JdbcNodeOnboardingStore nodeOnboardingStore;
    private final HarnessAuthorizer authorizer;
    private final List<IdentityProvider> identityProviders;
    private final List<DirectoryResolver> directoryResolvers;
    private final ExtensionRegistry extensionRegistry;
    private final HarnessTenantWakePublisher wakePublisher;
    private final HarnessCenterIdempotencyStore idempotencyStore;

    public HarnessCenterController(HarnessCommandGateway gateway,
                                   FleetCenterService fleetCenter,
                                   AiHarnessProperties properties,
                                   HarnessCenterSseHub sseHub,
                                   JdbcNodeOnboardingStore nodeOnboardingStore,
                                   HarnessAuthorizer authorizer,
                                   List<IdentityProvider> identityProviders,
                                   List<DirectoryResolver> directoryResolvers,
                                   ExtensionRegistry extensionRegistry,
                                   HarnessTenantWakePublisher wakePublisher) {
        if (gateway == null) {
            throw new IllegalArgumentException("HarnessCommandGateway is required");
        }
        this.gateway = gateway;
        this.fleetCenter = fleetCenter == null ? new FleetCenterService(gateway) : fleetCenter;
        this.properties = properties == null ? new AiHarnessProperties() : properties;
        this.sseHub = sseHub == null ? new HarnessCenterSseHub(0L) : sseHub;
        this.nodeOnboardingStore = nodeOnboardingStore;
        String defaultTenant = TenantContext.normalizeTenantId(
                trimOrDefault(this.properties.getDefaultTenantId(), TenantContext.DEFAULT_TENANT_ID));
        HarnessAuthorizer baseAuthorizer = authorizer != null ? authorizer : new SingleOwnerAuthorizer(defaultTenant);
        this.authorizer = KernelGovernanceGuard.wrap(baseAuthorizer);
        this.identityProviders = identityProviders == null
                ? Collections.<IdentityProvider>emptyList()
                : Collections.unmodifiableList(new ArrayList<IdentityProvider>(identityProviders));
        this.directoryResolvers = directoryResolvers == null
                ? Collections.<DirectoryResolver>emptyList()
                : Collections.unmodifiableList(new ArrayList<DirectoryResolver>(directoryResolvers));
        this.extensionRegistry = extensionRegistry;
        this.wakePublisher = wakePublisher;
        this.idempotencyStore = new HarnessCenterIdempotencyStore(gateway.getStore());
    }

    // ---- Auth & Directory Discovery ----

    @GetMapping({"/api/auth/methods", "${ai4j.harness.web.base-path:/api/harness}/auth/methods"})
    public Map<String, Object> authMethods() {
        List<IdentityProvider> providers = resolveIdentityProviders();
        List<AuthCapabilityManifest> manifests = new ArrayList<AuthCapabilityManifest>(providers.size());
        for (IdentityProvider provider : providers) {
            if (provider != null && provider.capabilityManifest() != null) {
                manifests.add(provider.capabilityManifest());
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("methods", manifests);
        out.put("multiTenant", Boolean.valueOf(properties.isMultiTenant()));
        out.put("minEdgeProtocolVersion", Integer.valueOf(effectiveMinEdgeProtocolVersion()));
        out.put("currentEdgeProtocolVersion", Integer.valueOf(HarnessControlPlaneProtocol.CURRENT_EDGE_PROTOCOL_VERSION));
        return out;
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/auth/login")
    public AuthSession login(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validateLoginPayload(payload);

        String requestedProviderId = trimToNull(asString(payload.get("providerId")));
        IdentityProvider provider = selectIdentityProvider(requestedProviderId);
        if (provider == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    requestedProviderId == null
                            ? "no IdentityProvider configured"
                            : "unknown IdentityProvider: " + requestedProviderId);
        }

        AuthCredentials.Type credType = parseCredentialsType(asString(payload.get("type")), payload);
        String tenantId = trimToNull(asString(payload.get("tenantId")));
        if (tenantId == null && !properties.isMultiTenant()) {
            tenantId = properties.getDefaultTenantId();
        }
        AuthCredentials credentials = AuthCredentials.builder()
                .type(credType)
                .tenantId(tenantId)
                .username(trimToNull(asString(payload.get("username"))))
                .password(asString(payload.get("password")))
                .token(trimToNull(asString(payload.get("token"))))
                .deviceId(trimToNull(asString(payload.get("deviceId"))))
                .attributes(asObjectMap(payload.get("attributes")))
                .build();
        return provider.authenticate(credentials);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/auth/logout")
    public Map<String, Object> logout(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody(required = false) Map<String, Object> body) {
        if (body != null) {
            ZeroCredentialGuard.validatePayload(body);
        }
        final String bearerToken = requireBearerToken(authorization);
        final VerifiedAuth verified = authenticateBearer(bearerToken);
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            boolean allDevices = body != null && asBoolean(body.get("allDevices"), false);
            String deviceId = body == null ? null : trimToNull(asString(body.get("deviceId")));
            if (allDevices || deviceId != null) {
                verified.provider.revokeSubjectSessions(
                        verified.principal.getTenantId(),
                        verified.principal.getPrincipalId(),
                        allDevices ? null : deviceId);
            } else {
                verified.provider.revokeToken(bearerToken);
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("loggedOut", Boolean.TRUE);
            out.put("principalId", verified.principal.getPrincipalId());
            out.put("tenantId", verified.principal.getTenantId());
            return out;
        }
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/auth/me")
    public AuthPrincipal me(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        final VerifiedAuth verified = authenticateBearer(requireBearerToken(authorization));
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            return verified.principal;
        }
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/auth/directory/departments")
    public Map<String, Object> listDepartments(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam) {
        String requestedTenant = firstNonBlank(tenantParam, tenantHeader);
        return executeAsUser(authorization, requestedTenant, AuthAction.READ_DIRECTORY,
                "directory", null, null, null, new AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        List<DepartmentInfo> merged = new ArrayList<DepartmentInfo>();
                        Set<String> seenIds = new LinkedHashSet<String>();
                        for (DirectoryResolver resolver : resolveDirectoryResolvers()) {
                            List<DepartmentInfo> depts = resolver.listDepartments(principal.getTenantId());
                            if (depts == null) {
                                continue;
                            }
                            for (DepartmentInfo dept : depts) {
                                if (dept != null && seenIds.add(dept.getDepartmentId())) {
                                    merged.add(dept);
                                }
                            }
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("tenantId", principal.getTenantId());
                        out.put("departments", merged);
                        return out;
                    }
                });
    }

    // ---- Cursor Pagination & Incremental Reads (O(Active), zero getState() on JDBC) ----

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/works")
    public CursorPage<WorkRecord> listWorks(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "scope", required = false) String scope,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "cursor", required = false) String cursor,
            @RequestParam(value = "limit", required = false) Integer limit) {
        final WorkStatus parsedStatus = parseEnum(WorkStatus.class, status, "work status");
        final int pageLimit = clampLimit(limit);
        return executeAsUser(authorization, firstNonBlank(tenantParam, tenantHeader), AuthAction.READ_LEDGER,
                "work", null, null, null, new AuthenticatedSupplier<CursorPage<WorkRecord>>() {
                    @Override
                    public CursorPage<WorkRecord> execute(AuthPrincipal principal) {
                        return gateway.listWorksPage(trimToNull(scope), parsedStatus, trimToNull(cursor), pageLimit);
                    }
                });
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/tasks")
    public CursorPage<TaskRecord> listTasks(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "scope", required = false) String scope,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "cursor", required = false) String cursor,
            @RequestParam(value = "limit", required = false) Integer limit) {
        final TaskStatus parsedStatus = parseEnum(TaskStatus.class, status, "task status");
        final int pageLimit = clampLimit(limit);
        return executeAsUser(authorization, firstNonBlank(tenantParam, tenantHeader), AuthAction.READ_LEDGER,
                "task", null, null, null, new AuthenticatedSupplier<CursorPage<TaskRecord>>() {
                    @Override
                    public CursorPage<TaskRecord> execute(AuthPrincipal principal) {
                        return gateway.listTasksPage(trimToNull(scope), parsedStatus, trimToNull(cursor), pageLimit);
                    }
                });
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/executions")
    public CursorPage<ExecutionRecord> listExecutions(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "scope", required = false) String scope,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "cursor", required = false) String cursor,
            @RequestParam(value = "limit", required = false) Integer limit) {
        final ExecutionStatus parsedStatus = parseEnum(ExecutionStatus.class, status, "execution status");
        final int pageLimit = clampLimit(limit);
        return executeAsUser(authorization, firstNonBlank(tenantParam, tenantHeader), AuthAction.READ_LEDGER,
                "execution", null, null, null, new AuthenticatedSupplier<CursorPage<ExecutionRecord>>() {
                    @Override
                    public CursorPage<ExecutionRecord> execute(AuthPrincipal principal) {
                        return gateway.listExecutionsPage(trimToNull(scope), parsedStatus, trimToNull(cursor), pageLimit);
                    }
                });
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/agenda")
    public SupervisoryAgenda agenda(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "scope", required = false) String scope,
            @RequestParam(value = "actorId", required = false) String actorId) {
        return executeAsUser(authorization, firstNonBlank(tenantParam, tenantHeader), AuthAction.READ_LEDGER,
                "agenda", null, null, null, new AuthenticatedSupplier<SupervisoryAgenda>() {
                    @Override
                    public SupervisoryAgenda execute(AuthPrincipal principal) {
                        String effectiveActorId = firstNonBlank(actorId, principal.getPrincipalId());
                        return gateway.projectAgenda(effectiveActorId, trimToNull(scope));
                    }
                });
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/nodes")
    public List<FleetNodeRecord> listNodes(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "status", required = false) String status) {
        final FleetNodeStatus parsedStatus = parseEnum(FleetNodeStatus.class, status, "fleet node status");
        return executeAsUser(authorization, firstNonBlank(tenantParam, tenantHeader), AuthAction.READ_NODES,
                "fleet_node", null, null, null, new AuthenticatedSupplier<List<FleetNodeRecord>>() {
                    @Override
                    public List<FleetNodeRecord> execute(AuthPrincipal principal) {
                        List<FleetNodeRecord> raw;
                        if (nodeOnboardingStore != null) {
                            raw = nodeOnboardingStore.listNodes(principal.getTenantId(), parsedStatus);
                        } else if (gateway.getStore() instanceof HarnessIncrementalStore) {
                            raw = ((HarnessIncrementalStore) gateway.getStore())
                                    .listNodes(parsedStatus == null ? null : parsedStatus.name());
                        } else {
                            raw = fleetCenter.listNodes();
                        }
                        List<FleetNodeRecord> sanitized = new ArrayList<FleetNodeRecord>(raw.size());
                        for (FleetNodeRecord node : raw) {
                            if (node == null) {
                                continue;
                            }
                            if (parsedStatus != null && node.getStatus() != parsedStatus) {
                                continue;
                            }
                            sanitized.add(ZeroCredentialGuard.sanitizeNode(node));
                        }
                        return sanitized;
                    }
                });
    }

    // ---- Fleet Node Onboarding & Lifecycle ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/nodes/invites")
    public ResponseEntity<Map<String, Object>> issueNodeInvite(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(payload.get("idempotencyKey")));
        final String preboundNodeId = trimToNull(asString(payload.get("preboundNodeId")));
        final long ttlMillis = asLong(payload.get("ttlMillis"), JdbcNodeOnboardingStore.DEFAULT_INVITE_TTL_MILLIS);

        return executeAsUser(authorization, firstNonBlank(asString(payload.get("tenantId")), tenantHeader),
                AuthAction.ISSUE_NODE_INVITE, "fleet_node", preboundNodeId, preboundNodeId, null,
                new AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        if (nodeOnboardingStore == null) {
                            throw new HarnessValidationException("NODE_ONBOARDING_UNAVAILABLE",
                                    "JdbcNodeOnboardingStore requires a configured DataSource");
                        }
                        HarnessCenterIdempotencyStore.StoredReceipt cached =
                                idempotencyStore.find(principal.getTenantId(), "nodes:invite", idempotencyKey);
                        if (cached != null) {
                            Map<String, Object> replay = HarnessCenterIdempotencyStore.decodeMapResponse(cached);
                            replay.put("idempotentReplay", Boolean.TRUE);
                            return ResponseEntity.status(cached.getStatusCode()).body(replay);
                        }
                        NodeInviteIssueResult issued = nodeOnboardingStore.issueInvite(
                                principal.getTenantId(), preboundNodeId, ttlMillis, principal);

                        Map<String, Object> persistentView = new LinkedHashMap<String, Object>();
                        persistentView.put("nodeId", issued.getNodeId());
                        persistentView.put("inviteCodeHash", issued.getInviteCodeHash());
                        persistentView.put("expiresAtEpochMs", Long.valueOf(issued.getExpiresAtEpochMs()));
                        persistentView.put("issuedBy", issued.getIssuedBy());
                        persistentView.put("node", ZeroCredentialGuard.sanitizeNode(issued.getNode()));
                        // Persist ONLY hash/metadata in idempotency store — never persist plaintext inviteCode.
                        idempotencyStore.save(principal.getTenantId(), "nodes:invite", idempotencyKey,
                                issued.getNodeId(), 200, persistentView);

                        Map<String, Object> response = new LinkedHashMap<String, Object>(persistentView);
                        response.put("inviteCode", issued.getInviteCode());
                        return ResponseEntity.ok(response);
                    }
                });
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/nodes/enroll")
    public FleetNodeRecord enrollNode(
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, required = false) String protocolVersionHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        int clientProtocol = requireEdgeProtocolVersion(protocolVersionHeader);
        if (body == null) {
            throw new HarnessValidationException("node enrollment body is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        if (nodeOnboardingStore == null) {
            throw new HarnessValidationException("NODE_ONBOARDING_UNAVAILABLE",
                    "JdbcNodeOnboardingStore requires a configured DataSource");
        }
        String tenantId = resolveUnauthenticatedTenantId(firstNonBlank(asString(body.get("tenantId")), tenantHeader));
        NodeEnrollmentRequest req = NodeEnrollmentRequest.builder()
                .inviteCode(trimToNull(asString(body.get("inviteCode"))))
                .nodeId(trimToNull(asString(body.get("nodeId"))))
                .displayName(trimToNull(asString(body.get("displayName"))))
                .topology(parseEnum(FleetTopology.class, asString(body.get("topology")), "fleet topology"))
                .protocolVersion(firstNonBlank(asString(body.get("protocolVersion")), String.valueOf(clientProtocol)))
                .maxConcurrentExecutions(asInt(body.get("maxConcurrentExecutions"), 4))
                .tags(asStringList(body.get("tags")))
                .allowedAgents(asStringList(body.get("allowedAgents")))
                .allowedScopeKeys(asStringList(body.get("allowedScopeKeys")))
                .build();

        try (TenantContext.Scope ignored = TenantContext.open(tenantId)) {
            FleetNodeRecord enrolled = ZeroCredentialGuard.sanitizeNode(
                    nodeOnboardingStore.applyWithInvite(tenantId, req));
            Map<String, Object> evt = new LinkedHashMap<String, Object>();
            evt.put("nodeId", enrolled.getNodeId());
            evt.put("status", enrolled.getStatus() == null ? null : enrolled.getStatus().name());
            sseHub.publishEvent(tenantId, "fleet.node_enrolled", "FLEET_NODE", enrolled.getNodeId(), 0L, evt);
            return enrolled;
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/nodes/{nodeId}/approve")
    public ResponseEntity<Map<String, Object>> approveNode(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("nodeId") final String nodeId,
            @RequestBody(required = false) Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(payload.get("idempotencyKey")));

        return executeAsUser(authorization, firstNonBlank(asString(payload.get("tenantId")), tenantHeader),
                AuthAction.APPROVE_NODE, "fleet_node", nodeId, nodeId, null,
                new AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        if (nodeOnboardingStore == null) {
                            throw new HarnessValidationException("NODE_ONBOARDING_UNAVAILABLE",
                                    "JdbcNodeOnboardingStore requires a configured DataSource");
                        }
                        HarnessCenterIdempotencyStore.StoredReceipt cached =
                                idempotencyStore.find(principal.getTenantId(), "nodes:approve:" + nodeId, idempotencyKey);
                        if (cached != null) {
                            Map<String, Object> replay = HarnessCenterIdempotencyStore.decodeMapResponse(cached);
                            replay.put("idempotentReplay", Boolean.TRUE);
                            return ResponseEntity.status(cached.getStatusCode()).body(replay);
                        }
                        NodeApprovalResult approved = nodeOnboardingStore.approveNode(
                                principal.getTenantId(), nodeId, principal);

                        Map<String, Object> persistentView = new LinkedHashMap<String, Object>();
                        persistentView.put("node", ZeroCredentialGuard.sanitizeNode(approved.getNode()));
                        persistentView.put("credentialTokenHash", approved.getCredentialTokenHash());
                        persistentView.put("approvedBy", approved.getApprovedBy());
                        persistentView.put("approvedAtEpochMs", Long.valueOf(approved.getApprovedAtEpochMs()));
                        // Persist ONLY hash/metadata — never persist plaintext node credential token.
                        idempotencyStore.save(principal.getTenantId(), "nodes:approve:" + nodeId,
                                idempotencyKey, nodeId, 200, persistentView);

                        Map<String, Object> evt = new LinkedHashMap<String, Object>();
                        evt.put("nodeId", nodeId);
                        evt.put("status", FleetNodeStatus.ACTIVE.name());
                        evt.put("approvedBy", approved.getApprovedBy());
                        sseHub.publishEvent(principal.getTenantId(), "fleet.node_approved", "FLEET_NODE", nodeId, 0L, evt);

                        Map<String, Object> response = new LinkedHashMap<String, Object>(persistentView);
                        response.put("credentialToken", approved.getCredentialToken());
                        return ResponseEntity.ok(response);
                    }
                });
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/nodes/{nodeId}/drain")
    public ResponseEntity<Map<String, Object>> drainNode(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("nodeId") final String nodeId,
            @RequestBody(required = false) Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(payload.get("idempotencyKey")));
        final String reason = trimToNull(asString(payload.get("reason")));

        return executeIdempotentWrite(authorization, firstNonBlank(asString(payload.get("tenantId")), tenantHeader),
                AuthAction.DRAIN_NODE, "fleet_node", nodeId, nodeId, null, "nodes:drain:" + nodeId, idempotencyKey,
                new IdempotentAction() {
                    @Override
                    public MutationResult run(AuthPrincipal principal) {
                        FleetNodeRecord node = nodeOnboardingStore != null
                                ? nodeOnboardingStore.drainNode(principal.getTenantId(), nodeId, reason, principal)
                                : fleetCenter.drainNode(nodeId, reason, principal.toHarnessActor());
                        FleetNodeRecord sanitized = ZeroCredentialGuard.sanitizeNode(node);
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("node", sanitized);
                        Map<String, Object> evt = new LinkedHashMap<String, Object>();
                        evt.put("nodeId", nodeId);
                        evt.put("status", FleetNodeStatus.DRAINING.name());
                        sseHub.publishEvent(principal.getTenantId(), "fleet.node_draining", "FLEET_NODE", nodeId, 0L, evt);
                        return new MutationResult(nodeId, out);
                    }
                });
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/nodes/{nodeId}/revoke")
    public ResponseEntity<Map<String, Object>> revokeNode(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("nodeId") final String nodeId,
            @RequestBody(required = false) Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(payload.get("idempotencyKey")));
        final String reason = trimToNull(asString(payload.get("reason")));

        return executeIdempotentWrite(authorization, firstNonBlank(asString(payload.get("tenantId")), tenantHeader),
                AuthAction.REVOKE_NODE, "fleet_node", nodeId, nodeId, null, "nodes:revoke:" + nodeId, idempotencyKey,
                new IdempotentAction() {
                    @Override
                    public MutationResult run(AuthPrincipal principal) {
                        FleetNodeRecord node = nodeOnboardingStore != null
                                ? nodeOnboardingStore.revokeNode(principal.getTenantId(), nodeId, reason, principal)
                                : fleetCenter.revokeNode(nodeId, reason, principal.toHarnessActor());
                        FleetNodeRecord sanitized = ZeroCredentialGuard.sanitizeNode(node);
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("node", sanitized);
                        Map<String, Object> evt = new LinkedHashMap<String, Object>();
                        evt.put("nodeId", nodeId);
                        evt.put("status", FleetNodeStatus.REVOKED.name());
                        sseHub.publishEvent(principal.getTenantId(), "fleet.node_revoked", "FLEET_NODE", nodeId, 0L, evt);
                        return new MutationResult(nodeId, out);
                    }
                });
    }

    // ---- Governance & Task Mutations (Idempotency-Key + KernelGovernanceGuard + Zero-Credential) ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/works")
    public ResponseEntity<Map<String, Object>> createWork(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("work payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(body.get("idempotencyKey")));
        return executeIdempotentWrite(authorization, firstNonBlank(asString(body.get("tenantId")), tenantHeader),
                AuthAction.CREATE_WORK, "work", trimToNull(asString(body.get("workId"))), null, null,
                "works:create", idempotencyKey, new IdempotentAction() {
                    @Override
                    public MutationResult run(AuthPrincipal principal) {
                        HarnessBudgetPolicy policy = parseBudgetPolicy(body.get("budgetPolicy"));
                        WorkRecord work = gateway.createWork(
                                trimToNull(asString(body.get("workId"))),
                                trimToNull(asString(body.get("scopeKey"))),
                                asString(body.get("title")),
                                asString(body.get("goal")),
                                policy,
                                asObjectMap(body.get("metadata")),
                                principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("work", work);
                        return new MutationResult(work.getWorkId(), out);
                    }
                });
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/tasks")
    public ResponseEntity<Map<String, Object>> createTask(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("task payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(body.get("idempotencyKey")));
        return executeIdempotentWrite(authorization, firstNonBlank(asString(body.get("tenantId")), tenantHeader),
                AuthAction.CREATE_TASK, "task", trimToNull(asString(body.get("taskId"))), null, null,
                "tasks:create", idempotencyKey, new IdempotentAction() {
                    @Override
                    public MutationResult run(AuthPrincipal principal) {
                        HarnessTaskSpec spec = HarnessTaskSpec.builder()
                                .taskId(trimToNull(asString(body.get("taskId"))))
                                .scopeKey(trimToNull(asString(body.get("scopeKey"))))
                                .title(asString(body.get("title")))
                                .goal(asString(body.get("goal")))
                                .plan(asString(body.get("plan")))
                                .parentTaskId(trimToNull(asString(body.get("parentTaskId"))))
                                .workId(trimToNull(asString(body.get("workId"))))
                                .verticalKind(trimToNull(asString(body.get("verticalKind"))))
                                .targetNodeId(trimToNull(asString(body.get("targetNodeId"))))
                                .requiredTags(asStringList(body.get("requiredTags")))
                                .assignedAgentId(trimToNull(asString(body.get("assignedAgentId"))))
                                .priority(asInt(body.get("priority"), 0))
                                .budgetPolicy(parseBudgetPolicy(body.get("budgetPolicy")))
                                .idempotencyKey(idempotencyKey)
                                .tags(asStringList(body.get("tags")))
                                .metadata(asObjectMap(body.get("metadata")))
                                .build();
                        TaskRecord task = gateway.createTask(spec, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("task", task);
                        return new MutationResult(task.getTaskId(), out);
                    }
                });
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/executions")
    public ResponseEntity<Map<String, Object>> createExecution(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("execution payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(body.get("idempotencyKey")));
        return executeIdempotentWrite(authorization, firstNonBlank(asString(body.get("tenantId")), tenantHeader),
                AuthAction.CREATE_TASK, "execution", trimToNull(asString(body.get("executionId"))), null, null,
                "executions:create", idempotencyKey, new IdempotentAction() {
                    @Override
                    public MutationResult run(AuthPrincipal principal) {
                        HarnessExecutionSpec spec = HarnessExecutionSpec.builder()
                                .executionId(trimToNull(asString(body.get("executionId"))))
                                .parentExecutionId(trimToNull(asString(body.get("parentExecutionId"))))
                                .taskId(trimToNull(asString(body.get("taskId"))))
                                .scopeKey(trimToNull(asString(body.get("scopeKey"))))
                                .sessionId(trimToNull(asString(body.get("sessionId"))))
                                .runId(trimToNull(asString(body.get("runId"))))
                                .inputSummary(asString(body.get("inputSummary")))
                                .idempotencyKey(idempotencyKey)
                                .targetNodeId(trimToNull(asString(body.get("targetNodeId"))))
                                .requiredTags(asStringList(body.get("requiredTags")))
                                .targetModel(trimToNull(asString(body.get("targetModel"))))
                                .priority(asInt(body.get("priority"), 0))
                                .build();
                        ExecutionRecord execution = gateway.createExecution(spec, principal.toHarnessActor());
                        publishWakeSafely(principal.getTenantId(), execution.getExecutionId(),
                                execution.getScopeKey(), execution.getTargetNodeId(), "execution.created");
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("execution", execution);
                        return new MutationResult(execution.getExecutionId(), out);
                    }
                });
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/transition")
    public ResponseEntity<Map<String, Object>> transitionTask(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("taskId") final String taskId,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("task transition payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(body.get("idempotencyKey")));
        final String rawStatus = firstNonBlank(asString(body.get("targetStatus")), asString(body.get("status")));
        final TaskStatus targetStatus = parseEnum(TaskStatus.class, rawStatus, "targetStatus");
        if (targetStatus == null) {
            throw new HarnessValidationException("targetStatus is required");
        }
        final String reason = trimToNull(asString(body.get("reason")));
        return executeIdempotentWrite(authorization, firstNonBlank(asString(body.get("tenantId")), tenantHeader),
                AuthAction.UPDATE_TASK, "task", taskId, null, null,
                "tasks:transition:" + taskId, idempotencyKey, new IdempotentAction() {
                    @Override
                    public MutationResult run(AuthPrincipal principal) {
                        TaskRecord task = gateway.transitionTask(taskId, targetStatus, reason, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("task", task);
                        return new MutationResult(task.getTaskId(), out);
                    }
                });
    }

    @RequestMapping(value = "${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/budget",
            method = {RequestMethod.PUT, RequestMethod.POST})
    public ResponseEntity<Map<String, Object>> updateTaskBudget(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("taskId") final String taskId,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("task budget payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(body.get("idempotencyKey")));
        final HarnessBudgetPolicy policy = parseBudgetPolicy(
                body.containsKey("policy") ? body.get("policy") : body);
        return executeIdempotentWrite(authorization, firstNonBlank(asString(body.get("tenantId")), tenantHeader),
                AuthAction.UPDATE_TASK, "task", taskId, null, null,
                "tasks:budget:" + taskId, idempotencyKey, new IdempotentAction() {
                    @Override
                    public MutationResult run(AuthPrincipal principal) {
                        TaskRecord task = gateway.setTaskBudgetPolicy(taskId, policy, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("task", task);
                        return new MutationResult(task.getTaskId(), out);
                    }
                });
    }

    @RequestMapping(value = "${ai4j.harness.web.base-path:/api/harness}/works/{workId}/budget",
            method = {RequestMethod.PUT, RequestMethod.POST})
    public ResponseEntity<Map<String, Object>> updateWorkBudget(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("workId") final String workId,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("work budget payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(body.get("idempotencyKey")));
        final HarnessBudgetPolicy policy = parseBudgetPolicy(
                body.containsKey("policy") ? body.get("policy") : body);
        return executeIdempotentWrite(authorization, firstNonBlank(asString(body.get("tenantId")), tenantHeader),
                AuthAction.CREATE_WORK, "work", workId, null, null,
                "works:budget:" + workId, idempotencyKey, new IdempotentAction() {
                    @Override
                    public MutationResult run(AuthPrincipal principal) {
                        WorkRecord work = gateway.setWorkBudgetPolicy(workId, policy, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("work", work);
                        return new MutationResult(work.getWorkId(), out);
                    }
                });
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/executions/{executionId}/steer")
    public ResponseEntity<Map<String, Object>> steerExecution(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("executionId") final String executionId,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("steer payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(body.get("idempotencyKey")));
        final String expectedTaskId = trimToNull(asString(body.get("expectedTaskId")));
        final long expectedVersion = asLong(body.get("expectedVersion"), 0L);
        final String instructions = asString(body.get("instructions"));
        return executeIdempotentWrite(authorization, firstNonBlank(asString(body.get("tenantId")), tenantHeader),
                AuthAction.STEER_EXECUTION, "execution", executionId, null, null,
                "executions:steer:" + executionId, idempotencyKey, new IdempotentAction() {
                    @Override
                    public MutationResult run(AuthPrincipal principal) {
                        SteerRecord steer = gateway.steer(executionId, expectedTaskId, expectedVersion,
                                instructions, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("steer", steer);
                        return new MutationResult(steer.getSteerId(), out);
                    }
                });
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/escalations/{escalationId}/answer")
    public ResponseEntity<Map<String, Object>> answerEscalation(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("escalationId") final String escalationId,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("escalation answer payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(body.get("idempotencyKey")));
        final String answer = asString(body.get("answer"));
        final String selectedOption = trimToNull(asString(body.get("selectedOption")));
        final String rationale = trimToNull(asString(body.get("rationale")));
        return executeIdempotentWrite(authorization, firstNonBlank(asString(body.get("tenantId")), tenantHeader),
                AuthAction.RESOLVE_ESCALATION, "escalation", escalationId, null, null,
                "escalations:answer:" + escalationId, idempotencyKey, new IdempotentAction() {
                    @Override
                    public MutationResult run(AuthPrincipal principal) {
                        EscalationRecord escalation = gateway.answerEscalation(
                                escalationId, answer, selectedOption, rationale, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("escalation", escalation);
                        return new MutationResult(escalation.getEscalationId(), out);
                    }
                });
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/submit")
    public ResponseEntity<Map<String, Object>> submitTask(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("taskId") final String taskId,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("submission payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(body.get("idempotencyKey")));
        final String executionId = trimToNull(asString(body.get("executionId")));
        return executeIdempotentWrite(authorization, firstNonBlank(asString(body.get("tenantId")), tenantHeader),
                AuthAction.SUBMIT_TASK, "task", taskId, null, null,
                "tasks:submit:" + taskId, idempotencyKey, new IdempotentAction() {
                    @Override
                    public MutationResult run(AuthPrincipal principal) {
                        HarnessSubmissionSpec spec = HarnessSubmissionSpec.builder()
                                .completionClaim(firstNonBlank(asString(body.get("completionClaim")), asString(body.get("summary"))))
                                .verificationNotes(asString(body.get("verificationNotes")))
                                .deliverables(asStringList(body.get("deliverables")))
                                .evidenceIds(asStringList(body.get("evidenceIds")))
                                .knownGaps(asStringList(body.get("knownGaps")))
                                .residualRisks(asStringList(body.get("residualRisks")))
                                .build();
                        SubmissionRecord submission = gateway.submitTask(
                                taskId, executionId, spec, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("submission", submission);
                        return new MutationResult(submission.getSubmissionId(), out);
                    }
                });
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/submissions/{submissionId}/reviews")
    public ResponseEntity<Map<String, Object>> reviewSubmission(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("submissionId") final String submissionId,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("review payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(body.get("idempotencyKey")));
        final ReviewVerdict verdict = parseEnum(ReviewVerdict.class, asString(body.get("verdict")), "review verdict");
        if (verdict == null) {
            throw new HarnessValidationException("verdict is required");
        }
        final VerifiedAuth verified = authenticateBearer(requireBearerToken(authorization));
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            SubmissionRecord submission = gateway.getSubmission(submissionId);
            String submitterId = resolveSubmitterId(submission);
            String targetTenant = resolveTargetTenant(firstNonBlank(asString(body.get("tenantId")), tenantHeader),
                    verified.principal);
            authorizer.check(AuthorizationRequest.builder()
                    .principal(verified.principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.REVIEW_SUBMISSION)
                    .resourceType("submission")
                    .resourceId(submissionId)
                    .submitterPrincipalId(submitterId)
                    .build());

            return runIdempotentInActiveContext(verified.principal, "submissions:review:" + submissionId,
                    idempotencyKey, new IdempotentAction() {
                        @Override
                        public MutationResult run(AuthPrincipal principal) {
                            boolean typedExecutionReview = asBoolean(body.get("executionReview"), false)
                                    || trimToNull(asString(body.get("submissionDigest"))) != null
                                    || body.get("findings") instanceof Collection;
                            Map<String, Object> out = new LinkedHashMap<String, Object>();
                            if (typedExecutionReview) {
                                List<ReviewFinding> findings = convertList(body.get("findings"), ReviewFinding.class);
                                String digest = firstNonBlank(asString(body.get("submissionDigest")),
                                        submission == null ? null : submission.getSubmissionDigest());
                                ExecutionReviewSpec spec = ExecutionReviewSpec.builder()
                                        .reviewId(trimToNull(asString(body.get("reviewId"))))
                                        .submissionId(submissionId)
                                        .submissionDigest(digest)
                                        .verdict(verdict)
                                        .findingsSummary(firstNonBlank(asString(body.get("findingsSummary")),
                                                asString(body.get("summary"))))
                                        .rationale(asString(body.get("rationale")))
                                        .findings(findings)
                                        .build();
                                ExecutionReviewRecord record = gateway.submitExecutionReview(
                                        spec, principal.toHarnessActor());
                                out.put("review", record);
                                return new MutationResult(record.getReviewId(), out);
                            }
                            ReviewRecord record = gateway.reviewSubmission(
                                    submissionId,
                                    verdict,
                                    firstNonBlank(asString(body.get("findingsSummary")), asString(body.get("findings"))),
                                    asString(body.get("rationale")),
                                    principal.toHarnessActor());
                            out.put("review", record);
                            return new MutationResult(record.getReviewId(), out);
                        }
                    });
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/submissions/{submissionId}/consents")
    public ResponseEntity<Map<String, Object>> grantReviewConsent(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("submissionId") final String submissionId,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("consent payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(body.get("idempotencyKey")));
        final VerifiedAuth verified = authenticateBearer(requireBearerToken(authorization));
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            final SubmissionRecord submission = gateway.getSubmission(submissionId);
            String submitterId = resolveSubmitterId(submission);
            String targetTenant = resolveTargetTenant(firstNonBlank(asString(body.get("tenantId")), tenantHeader),
                    verified.principal);
            authorizer.check(AuthorizationRequest.builder()
                    .principal(verified.principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.GRANT_REVIEW_CONSENT)
                    .resourceType("submission")
                    .resourceId(submissionId)
                    .submitterPrincipalId(submitterId)
                    .build());

            return runIdempotentInActiveContext(verified.principal, "submissions:consent:" + submissionId,
                    idempotencyKey, new IdempotentAction() {
                        @Override
                        public MutationResult run(AuthPrincipal principal) {
                            String digest = firstNonBlank(asString(body.get("submissionDigest")),
                                    submission == null ? null : submission.getSubmissionDigest());
                            ContentPinnedConsentSpec spec = ContentPinnedConsentSpec.builder()
                                    .consentId(trimToNull(asString(body.get("consentId"))))
                                    .submissionId(submissionId)
                                    .submissionDigest(digest)
                                    .approved(asBoolean(body.get("approved"), true))
                                    .rationale(asString(body.get("rationale")))
                                    .dispositions(convertList(body.get("dispositions"), FindingDisposition.class))
                                    .build();
                            ContentPinnedConsentRecord record = gateway.reviewConsent(spec, principal.toHarnessActor());
                            Map<String, Object> out = new LinkedHashMap<String, Object>();
                            out.put("consent", record);
                            return new MutationResult(record.getConsentId(), out);
                        }
                    });
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/complete")
    public ResponseEntity<Map<String, Object>> completeTask(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("taskId") final String taskId,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("complete task payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(body.get("idempotencyKey")));
        final String submissionId = trimToNull(asString(body.get("submissionId")));
        if (submissionId == null) {
            throw new HarnessValidationException("submissionId is required");
        }
        final VerifiedAuth verified = authenticateBearer(requireBearerToken(authorization));
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            SubmissionRecord submission = gateway.getSubmission(submissionId);
            String submitterId = resolveSubmitterId(submission);
            String targetTenant = resolveTargetTenant(firstNonBlank(asString(body.get("tenantId")), tenantHeader),
                    verified.principal);
            authorizer.check(AuthorizationRequest.builder()
                    .principal(verified.principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.COMPLETE_TASK)
                    .resourceType("task")
                    .resourceId(taskId)
                    .submitterPrincipalId(submitterId)
                    .build());

            return runIdempotentInActiveContext(verified.principal, "tasks:complete:" + taskId,
                    idempotencyKey, new IdempotentAction() {
                        @Override
                        public MutationResult run(AuthPrincipal principal) {
                            TaskRecord completed = gateway.completeTask(taskId, submissionId, principal.toHarnessActor());
                            Map<String, Object> out = new LinkedHashMap<String, Object>();
                            out.put("task", completed);
                            return new MutationResult(completed.getTaskId(), out);
                        }
                    });
        }
    }

    // ---- Edge Scheduling Protocol (with Minimum Protocol Version Handshake Gate) ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/edge/claim")
    public Map<String, Object> edgeClaim(
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, required = false) String protocolVersionHeader,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        requireEdgeProtocolVersion(protocolVersionHeader);
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);

        final String requestedNodeId = firstNonBlank(nodeIdHeader, asString(payload.get("nodeId")));
        final String requestedTenant = firstNonBlank(asString(payload.get("tenantId")), tenantHeader);
        AuthPrincipal principal = authenticateEdgePrincipal(
                authorization, requestedNodeId, nodeTokenHeader, requestedTenant, false);

        try (AuthContext.Scope ignored = AuthContext.open(principal)) {
            String effectiveNodeId = firstNonBlank(principal.getNodeId(), requestedNodeId);
            String targetTenant = resolveTargetTenant(requestedTenant, principal);
            authorizer.check(AuthorizationRequest.builder()
                    .principal(principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.CLAIM_EXECUTION)
                    .resourceType("execution")
                    .targetNodeId(effectiveNodeId)
                    .build());

            String workerId = firstNonBlank(asString(payload.get("workerId")),
                    effectiveNodeId == null ? principal.getPrincipalId() : "edge-worker:" + effectiveNodeId);
            List<String> tags = payload.containsKey("workerTags")
                    ? asStringList(payload.get("workerTags"))
                    : asStringList(payload.get("tags"));
            long leaseDuration = asLong(payload.get("leaseDurationMillis"), DEFAULT_EDGE_LEASE_MILLIS);

            long seqBefore = currentHeadSeq();
            ExecutionRecord claimed = gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId(workerId)
                    .nodeId(effectiveNodeId)
                    .scopeKey(trimToNull(asString(payload.get("scopeKey"))))
                    .workerTags(tags)
                    .leaseDurationMillis(leaseDuration)
                    .build());
            if (claimed != null) {
                publishNewTenantEvents(principal.getTenantId(), seqBefore);
            }

            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("claimed", Boolean.valueOf(claimed != null));
            out.put("execution", claimed);
            out.put("protocolVersion", Integer.valueOf(HarnessControlPlaneProtocol.CURRENT_EDGE_PROTOCOL_VERSION));
            return out;
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/edge/heartbeat")
    public LeaseHeartbeatResult edgeHeartbeat(
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, required = false) String protocolVersionHeader,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        requireEdgeProtocolVersion(protocolVersionHeader);
        if (body == null) {
            throw new HarnessValidationException("heartbeat payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);

        final String requestedNodeId = firstNonBlank(nodeIdHeader, asString(body.get("nodeId")));
        final String requestedTenant = firstNonBlank(asString(body.get("tenantId")), tenantHeader);
        AuthPrincipal principal = authenticateEdgePrincipal(
                authorization, requestedNodeId, nodeTokenHeader, requestedTenant, true);

        try (AuthContext.Scope ignored = AuthContext.open(principal)) {
            String effectiveNodeId = firstNonBlank(principal.getNodeId(), requestedNodeId);
            String targetTenant = resolveTargetTenant(requestedTenant, principal);
            authorizer.check(AuthorizationRequest.builder()
                    .principal(principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.CLAIM_EXECUTION)
                    .resourceType("execution")
                    .resourceId(trimToNull(asString(body.get("executionId"))))
                    .targetNodeId(effectiveNodeId)
                    .build());

            String executionId = trimToNull(asString(body.get("executionId")));
            String leaseId = trimToNull(asString(body.get("leaseId")));
            long fencingToken = asLong(body.get("fencingToken"), -1L);
            String workerId = firstNonBlank(asString(body.get("workerId")),
                    effectiveNodeId == null ? principal.getPrincipalId() : "edge-worker:" + effectiveNodeId);
            long leaseDuration = asLong(body.get("leaseDurationMillis"), DEFAULT_EDGE_LEASE_MILLIS);

            // Lightweight single-SQL heartbeat renewal; expired/stale fencingToken throws EPOCH_FENCED (HTTP 409).
            return gateway.heartbeatLease(executionId, leaseId, fencingToken, workerId, leaseDuration);
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/edge/outcome")
    public ResponseEntity<Map<String, Object>> edgeOutcome(
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, required = false) String protocolVersionHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        requireEdgeProtocolVersion(protocolVersionHeader);
        if (body == null) {
            throw new HarnessValidationException("edge outcome payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);

        final String idempotencyKey = requireIdempotencyKey(idemHeader, asString(body.get("idempotencyKey")));
        final String requestedNodeId = firstNonBlank(nodeIdHeader, asString(body.get("nodeId")));
        final String requestedTenant = firstNonBlank(asString(body.get("tenantId")), tenantHeader);
        AuthPrincipal principal = authenticateEdgePrincipal(
                authorization, requestedNodeId, nodeTokenHeader, requestedTenant, true);

        final HarnessExecutionOutcome outcome = parseExecutionOutcome(body);
        if (trimToNull(outcome.getExecutionId()) == null) {
            throw new HarnessValidationException("executionId is required");
        }
        if (trimToNull(outcome.getLeaseId()) == null || outcome.getFencingToken() <= 0L) {
            throw new HarnessValidationException(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED,
                    "leaseId and positive fencingToken are required to report edge execution outcome");
        }

        try (AuthContext.Scope ignored = AuthContext.open(principal)) {
            String effectiveNodeId = firstNonBlank(principal.getNodeId(), requestedNodeId);
            String targetTenant = resolveTargetTenant(requestedTenant, principal);
            authorizer.check(AuthorizationRequest.builder()
                    .principal(principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.REPORT_EXECUTION_OUTCOME)
                    .resourceType("execution")
                    .resourceId(outcome.getExecutionId())
                    .targetNodeId(effectiveNodeId)
                    .build());

            // Durable idempotency check BEFORE lease verification so post-commit replays across
            // center restarts return 200 OK instead of false EPOCH_FENCED or duplicate events.
            HarnessCenterIdempotencyStore.StoredReceipt cached =
                    idempotencyStore.find(principal.getTenantId(), "edge:outcome", idempotencyKey);
            if (cached != null) {
                if (cached.getTargetId() != null && !outcome.getExecutionId().equals(cached.getTargetId())) {
                    throw new HarnessConflictException(
                            HarnessControlPlaneProtocol.ERROR_IDEMPOTENCY_KEY_CONFLICT,
                            "Idempotency-Key already bound to execution " + cached.getTargetId());
                }
                Map<String, Object> replay = HarnessCenterIdempotencyStore.decodeMapResponse(cached);
                replay.put("idempotentReplay", Boolean.TRUE);
                return ResponseEntity.status(cached.getStatusCode()).body(replay);
            }

            long seqBefore = currentHeadSeq();
            ExecutionRecord updated = gateway.persistExecutionOutcome(outcome);
            Map<String, Object> response = new LinkedHashMap<String, Object>();
            response.put("execution", updated);
            response.put("idempotentReplay", Boolean.FALSE);
            idempotencyStore.save(principal.getTenantId(), "edge:outcome", idempotencyKey,
                    updated.getExecutionId(), 200, response);
            publishNewTenantEvents(principal.getTenantId(), seqBefore);
            return ResponseEntity.ok(response);
        }
    }

    // ---- Tenant-Isolated SSE Live Stream ----

    @GetMapping(value = "${ai4j.harness.web.base-path:/api/harness}/events/stream",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamEvents(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_LAST_EVENT_ID, required = false) String lastEventIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "token", required = false) String queryToken,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "afterSeq", required = false) Long afterSeqParam,
            @RequestParam(value = "limit", required = false) Integer limitParam) {
        String rawToken = extractBearerTokenOrNull(authorization);
        if (rawToken == null) {
            rawToken = trimToNull(queryToken);
        }
        if (rawToken == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "Bearer token is required for SSE stream");
        }
        final VerifiedAuth verified = authenticateBearer(rawToken);
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            String targetTenant = resolveTargetTenant(firstNonBlank(tenantParam, tenantHeader), verified.principal);
            authorizer.check(AuthorizationRequest.builder()
                    .principal(verified.principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.READ_LEDGER)
                    .resourceType("event_stream")
                    .build());

            Long effectiveAfterSeq = resolveAfterSeq(afterSeqParam, lastEventIdHeader);
            List<HarnessEventRecord> catchUp = Collections.emptyList();
            if (effectiveAfterSeq != null) {
                int catchUpLimit = clampLimit(limitParam);
                catchUp = gateway.eventsSince(Math.max(0L, effectiveAfterSeq.longValue()), catchUpLimit);
            }
            return sseHub.subscribe(verified.principal.getTenantId(), catchUp);
        }
    }

    // ---- Uniform HTTP Exception Translation ----

    @ExceptionHandler(ProtocolVersionUnsupportedException.class)
    public ResponseEntity<Map<String, Object>> handleProtocolUnsupported(ProtocolVersionUnsupportedException ex) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("errorCode", HarnessControlPlaneProtocol.ERROR_PROTOCOL_VERSION_UNSUPPORTED);
        body.put("message", ex.getMessage());
        body.put("clientProtocolVersion", Integer.valueOf(ex.clientVersion));
        body.put("minEdgeProtocolVersion", Integer.valueOf(ex.minRequiredVersion));
        body.put("currentEdgeProtocolVersion", Integer.valueOf(HarnessControlPlaneProtocol.CURRENT_EDGE_PROTOCOL_VERSION));
        body.put("upgradeGuidance", ex.upgradeGuidance);
        return ResponseEntity.status(426).body(body);
    }

    @ExceptionHandler(HarnessAuthorizationException.class)
    public ResponseEntity<Map<String, Object>> handleAuthorizationException(HarnessAuthorizationException ex) {
        String code = ex.getErrorCode() == null ? HarnessAuthorizationException.ERROR_FORBIDDEN : ex.getErrorCode();
        // Use ResponseEntity.status(int) instead of status(HttpStatus) for Spring 5/6/7 binary compatibility.
        int status = isUnauthenticatedCode(code) ? 401 : 403;
        return ResponseEntity.status(status).body(errorBody(code, ex.getMessage()));
    }

    @ExceptionHandler(HarnessConflictException.class)
    public ResponseEntity<Map<String, Object>> handleConflictException(HarnessConflictException ex) {
        String code = ex.getErrorCode() == null ? "CONFLICT" : ex.getErrorCode();
        return ResponseEntity.status(409).body(errorBody(code, ex.getMessage()));
    }

    @ExceptionHandler(HarnessValidationException.class)
    public ResponseEntity<Map<String, Object>> handleValidationException(HarnessValidationException ex) {
        String code = ex.getErrorCode() == null ? "VALIDATION_ERROR" : ex.getErrorCode();
        int status = JdbcNodeOnboardingStore.ERROR_NODE_NOT_FOUND.equals(code) ? 404 : 400;
        return ResponseEntity.status(status).body(errorBody(code, ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(errorBody("INVALID_ARGUMENT", ex.getMessage()));
    }

    // ---- Internal Auth, Idempotency & Event Helpers ----

    private <T> T executeAsUser(String authorization,
                                String requestedTenant,
                                AuthAction action,
                                String resourceType,
                                String resourceId,
                                String targetNodeId,
                                String submitterPrincipalId,
                                AuthenticatedSupplier<T> supplier) {
        VerifiedAuth verified = authenticateBearer(requireBearerToken(authorization));
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            String targetTenant = resolveTargetTenant(requestedTenant, verified.principal);
            authorizer.check(AuthorizationRequest.builder()
                    .principal(verified.principal)
                    .targetTenantId(targetTenant)
                    .action(action)
                    .resourceType(resourceType)
                    .resourceId(resourceId)
                    .targetNodeId(targetNodeId)
                    .submitterPrincipalId(submitterPrincipalId)
                    .build());
            return supplier.execute(verified.principal);
        }
    }

    private ResponseEntity<Map<String, Object>> executeIdempotentWrite(String authorization,
                                                                       String requestedTenant,
                                                                       AuthAction action,
                                                                       String resourceType,
                                                                       String resourceId,
                                                                       String targetNodeId,
                                                                       String submitterPrincipalId,
                                                                       final String operation,
                                                                       final String idempotencyKey,
                                                                       final IdempotentAction mutation) {
        return executeAsUser(authorization, requestedTenant, action, resourceType, resourceId, targetNodeId,
                submitterPrincipalId, new AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        return runIdempotentInActiveContext(principal, operation, idempotencyKey, mutation);
                    }
                });
    }

    private ResponseEntity<Map<String, Object>> runIdempotentInActiveContext(AuthPrincipal principal,
                                                                             String operation,
                                                                             String idempotencyKey,
                                                                             IdempotentAction mutation) {
        HarnessCenterIdempotencyStore.StoredReceipt cached =
                idempotencyStore.find(principal.getTenantId(), operation, idempotencyKey);
        if (cached != null) {
            Map<String, Object> replay = HarnessCenterIdempotencyStore.decodeMapResponse(cached);
            replay.put("idempotentReplay", Boolean.TRUE);
            return ResponseEntity.status(cached.getStatusCode()).body(replay);
        }
        long seqBefore = currentHeadSeq();
        MutationResult result = mutation.run(principal);
        Map<String, Object> response = new LinkedHashMap<String, Object>(result.body);
        response.put("idempotentReplay", Boolean.FALSE);
        idempotencyStore.save(principal.getTenantId(), operation, idempotencyKey, result.targetId, 200, response);
        publishNewTenantEvents(principal.getTenantId(), seqBefore);
        return ResponseEntity.ok(response);
    }

    private AuthPrincipal authenticateEdgePrincipal(String authorization,
                                                    String nodeId,
                                                    String nodeTokenHeader,
                                                    String requestedTenant,
                                                    boolean allowDraining) {
        String explicitNodeToken = trimToNull(nodeTokenHeader);
        String bearerToken = extractBearerTokenOrNull(authorization);

        // 1. Prefer JDBC onboarding node-token verification when nodeId + node token are supplied.
        if (nodeOnboardingStore != null && trimToNull(nodeId) != null) {
            String candidateToken = explicitNodeToken != null ? explicitNodeToken : bearerToken;
            if (candidateToken != null) {
                try {
                    String tenantId = resolveUnauthenticatedTenantId(requestedTenant);
                    return nodeOnboardingStore.authenticateNodeToken(tenantId, nodeId, candidateToken, allowDraining);
                } catch (HarnessAuthorizationException nodeAuthEx) {
                    // If an explicit X-Fleet-Token was sent or node is revoked/draining/pending, fail immediately.
                    if (explicitNodeToken != null
                            || HarnessAuthorizationException.ERROR_TOKEN_REVOKED.equals(nodeAuthEx.getErrorCode())
                            || JdbcNodeOnboardingStore.ERROR_NODE_DRAINING.equals(nodeAuthEx.getErrorCode())
                            || JdbcNodeOnboardingStore.ERROR_NODE_PENDING_APPROVAL.equals(nodeAuthEx.getErrorCode())) {
                        throw nodeAuthEx;
                    }
                    // Otherwise allow fallback to IdentityProvider bearer token (e.g. Sa-Token worker token).
                }
            }
        }

        // 2. Fallback to IdentityProvider bearer token verification (e.g. Sa-Token / OIDC worker token).
        if (bearerToken != null) {
            VerifiedAuth verified = authenticateBearer(bearerToken);
            if (nodeOnboardingStore != null && verified.principal.getNodeId() != null) {
                FleetNodeRecord node = nodeOnboardingStore.getNode(
                        verified.principal.getTenantId(), verified.principal.getNodeId());
                if (node != null) {
                    if (node.getStatus() == FleetNodeStatus.REVOKED || node.getStatus() == FleetNodeStatus.UNREGISTERED) {
                        throw new HarnessAuthorizationException(
                                HarnessAuthorizationException.ERROR_TOKEN_REVOKED,
                                "fleet node has been revoked: " + node.getNodeId());
                    }
                    if (node.getStatus() == FleetNodeStatus.DRAINING && !allowDraining) {
                        throw new HarnessAuthorizationException(
                                JdbcNodeOnboardingStore.ERROR_NODE_DRAINING,
                                "fleet node is draining and cannot claim new executions: " + node.getNodeId());
                    }
                }
            }
            return verified.principal;
        }

        throw new HarnessAuthorizationException(
                HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                "valid edge node token or Bearer token is required");
    }

    private VerifiedAuth authenticateBearer(String bearerToken) {
        List<IdentityProvider> providers = resolveIdentityProviders();
        if (providers.isEmpty()) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "no IdentityProvider configured to verify Bearer token");
        }
        HarnessAuthorizationException lastError = null;
        for (IdentityProvider provider : providers) {
            if (provider == null) {
                continue;
            }
            try {
                AuthPrincipal principal = provider.verifyToken(bearerToken);
                if (principal != null) {
                    return new VerifiedAuth(provider, principal);
                }
            } catch (HarnessAuthorizationException ex) {
                lastError = ex;
                if (HarnessAuthorizationException.ERROR_TOKEN_REVOKED.equals(ex.getErrorCode())
                        || HarnessAuthorizationException.ERROR_TOKEN_EXPIRED.equals(ex.getErrorCode())) {
                    throw ex;
                }
            }
        }
        if (lastError != null) {
            throw lastError;
        }
        throw new HarnessAuthorizationException(
                HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                "invalid Bearer token");
    }

    private List<IdentityProvider> resolveIdentityProviders() {
        List<IdentityProvider> list = new ArrayList<IdentityProvider>(identityProviders);
        if (extensionRegistry != null) {
            Optional<IdentityProvider> extProvider = extensionRegistry.findService(HarnessAuthServiceKeys.IDENTITY_PROVIDER);
            if (extProvider.isPresent() && !containsProviderId(list, extProvider.get().providerId())) {
                list.add(extProvider.get());
            }
        }
        return list;
    }

    private List<DirectoryResolver> resolveDirectoryResolvers() {
        List<DirectoryResolver> list = new ArrayList<DirectoryResolver>(directoryResolvers);
        if (extensionRegistry != null) {
            Optional<DirectoryResolver> extResolver = extensionRegistry.findService(HarnessAuthServiceKeys.DIRECTORY_RESOLVER);
            if (extResolver.isPresent() && !containsResolverId(list, extResolver.get().resolverId())) {
                list.add(extResolver.get());
            }
        }
        return list;
    }

    private IdentityProvider selectIdentityProvider(String requestedProviderId) {
        List<IdentityProvider> providers = resolveIdentityProviders();
        if (providers.isEmpty()) {
            return null;
        }
        if (requestedProviderId == null) {
            return providers.get(0);
        }
        for (IdentityProvider provider : providers) {
            if (provider != null && requestedProviderId.equalsIgnoreCase(provider.providerId())) {
                return provider;
            }
        }
        return null;
    }

    private int requireEdgeProtocolVersion(String protocolVersionHeader) {
        int clientVersion = HarnessControlPlaneProtocol.parseProtocolVersion(protocolVersionHeader);
        int minVersion = effectiveMinEdgeProtocolVersion();
        if (!HarnessControlPlaneProtocol.isSupportedProtocolVersion(clientVersion, minVersion)) {
            throw new ProtocolVersionUnsupportedException(
                    clientVersion, minVersion, HarnessControlPlaneProtocol.upgradeGuidance(clientVersion, minVersion));
        }
        return clientVersion;
    }

    private int effectiveMinEdgeProtocolVersion() {
        return Math.max(HarnessControlPlaneProtocol.DEFAULT_MIN_EDGE_PROTOCOL_VERSION,
                properties.getMinEdgeProtocolVersion());
    }

    private String requireIdempotencyKey(String headerKey, String bodyKey) {
        String h = trimToNull(headerKey);
        String b = trimToNull(bodyKey);
        if (h != null && b != null && !h.equals(b)) {
            throw new HarnessValidationException(
                    HarnessControlPlaneProtocol.ERROR_IDEMPOTENCY_KEY_CONFLICT,
                    "Header Idempotency-Key and body idempotencyKey do not match");
        }
        String effective = h != null ? h : b;
        if (effective == null) {
            throw new HarnessValidationException(
                    HarnessControlPlaneProtocol.ERROR_IDEMPOTENCY_KEY_REQUIRED,
                    "Idempotency-Key header or idempotencyKey body field is required for mutating requests");
        }
        return effective;
    }

    private String resolveUnauthenticatedTenantId(String requestedTenant) {
        String explicit = trimToNull(requestedTenant);
        if (explicit != null) {
            return TenantContext.normalizeTenantId(explicit);
        }
        if (!properties.isMultiTenant()) {
            return TenantContext.normalizeTenantId(
                    trimOrDefault(properties.getDefaultTenantId(), TenantContext.DEFAULT_TENANT_ID));
        }
        throw new HarnessValidationException(TenantContext.ERROR_TENANT_REQUIRED,
                "tenantId (header X-Ai4j-Tenant-Id or body tenantId) is required in multi-tenant mode");
    }

    private long currentHeadSeq() {
        if (gateway.getStore() instanceof HarnessIncrementalStore) {
            return ((HarnessIncrementalStore) gateway.getStore()).inReadTransaction(
                    new HarnessIncrementalStore.ReadTransactionAction<Long>() {
                        @Override
                        public Long execute(HarnessIncrementalStore.ReadContext ctx) {
                            return Long.valueOf(ctx.currentHeadSeq());
                        }
                    }).longValue();
        }
        List<HarnessEventRecord> events = gateway.eventsSince(0L, 1000);
        return events.isEmpty() ? 0L : events.get(events.size() - 1).getSeq();
    }

    private void publishNewTenantEvents(String tenantId, long seqBefore) {
        List<HarnessEventRecord> newEvents = gateway.eventsSince(seqBefore, 100);
        if (newEvents != null && !newEvents.isEmpty()) {
            sseHub.publishEvents(tenantId, newEvents);
        }
    }

    private void publishWakeSafely(String tenantId,
                                   String executionId,
                                   String scopeKey,
                                   String targetNodeId,
                                   String eventType) {
        if (wakePublisher != null) {
            wakePublisher.publishWake(tenantId, executionId, scopeKey, targetNodeId, eventType);
        }
    }

    private int clampLimit(Integer requested) {
        AiHarnessProperties.Web web = properties.getWeb();
        int defLimit = (web == null || web.getDefaultPageLimit() <= 0) ? 50 : web.getDefaultPageLimit();
        int maxLimit = (web == null || web.getMaxPageLimit() <= 0) ? 200 : web.getMaxPageLimit();
        int effective = (requested == null || requested.intValue() <= 0) ? defLimit : requested.intValue();
        return Math.min(effective, maxLimit);
    }

    // ---- Static Parsing & Utility Helpers ----

    private static String resolveTargetTenant(String requestedTenant, AuthPrincipal principal) {
        String explicit = trimToNull(requestedTenant);
        return explicit != null ? explicit : principal.getTenantId();
    }

    private static String resolveSubmitterId(SubmissionRecord submission) {
        if (submission == null || submission.getSubmitter() == null) {
            return null;
        }
        return trimToNull(submission.getSubmitter().getId());
    }

    private static String requireBearerToken(String authorization) {
        String token = extractBearerTokenOrNull(authorization);
        if (token == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "Authorization: Bearer <token> header is required");
        }
        return token;
    }

    private static String extractBearerTokenOrNull(String authorization) {
        String trimmed = trimToNull(authorization);
        if (trimmed == null) {
            return null;
        }
        if (trimmed.length() > 7 && trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return trimToNull(trimmed.substring(7));
        }
        return null;
    }

    private static Long resolveAfterSeq(Long afterSeqParam, String lastEventIdHeader) {
        if (afterSeqParam != null && afterSeqParam.longValue() >= 0L) {
            return afterSeqParam;
        }
        String lastId = trimToNull(lastEventIdHeader);
        if (lastId == null) {
            return null;
        }
        try {
            long parsed = Long.parseLong(lastId);
            return parsed >= 0L ? Long.valueOf(parsed) : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static AuthCredentials.Type parseCredentialsType(String raw, Map<String, Object> body) {
        if (trimToNull(raw) != null) {
            return parseEnum(AuthCredentials.Type.class, raw, "credentials type");
        }
        if (trimToNull(asString(body.get("username"))) != null) {
            return AuthCredentials.Type.PASSWORD;
        }
        if (trimToNull(asString(body.get("token"))) != null) {
            return AuthCredentials.Type.BEARER_TOKEN;
        }
        return AuthCredentials.Type.LOCAL;
    }

    @SuppressWarnings("unchecked")
    private static HarnessBudgetPolicy parseBudgetPolicy(Object raw) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof Map)) {
            return HarnessJson.convert(raw, HarnessBudgetPolicy.class);
        }
        Map<String, Object> map = (Map<String, Object>) raw;
        long maxTokens = firstPositiveLong(map, "maxTokens", "maxTotalTokens");
        double maxCostUsd = firstPositiveDouble(map, "maxCostUsd", "maxTotalCostUsd");
        int maxToolCalls = (int) firstPositiveLong(map, "maxToolCalls", "maxTotalToolCalls");
        long maxWallTimeMs = firstPositiveLong(map, "maxWallTimeMs", "maxTotalWallTimeMillis");
        int maxConsecutiveFailures = (int) firstPositiveLong(map, "maxConsecutiveFailures", "maxFailures");
        String targetActor = trimToNull(asString(map.get("escalationTargetActorId")));
        return HarnessBudgetPolicy.builder()
                .maxTokens(maxTokens)
                .maxCostUsd(maxCostUsd)
                .maxToolCalls(maxToolCalls)
                .maxWallTimeMs(maxWallTimeMs)
                .maxConsecutiveFailures(maxConsecutiveFailures)
                .escalationTargetActorId(targetActor)
                .build();
    }

    @SuppressWarnings("unchecked")
    private static HarnessExecutionOutcome parseExecutionOutcome(Map<String, Object> body) {
        Object nested = body.get("outcome");
        Map<String, Object> src = nested instanceof Map ? (Map<String, Object>) nested : body;
        ExecutionStatus status = parseEnum(ExecutionStatus.class, asString(src.get("status")), "execution status");
        if (status == null) {
            status = ExecutionStatus.SUCCEEDED;
        }
        HarnessSliceUsage sliceUsage = parseSliceUsage(src.get("sliceUsage"));
        return HarnessExecutionOutcome.builder()
                .executionId(firstNonBlank(asString(src.get("executionId")), asString(body.get("executionId"))))
                .leaseId(firstNonBlank(asString(src.get("leaseId")), asString(body.get("leaseId"))))
                .fencingToken(asLong(src.containsKey("fencingToken")
                        ? src.get("fencingToken") : body.get("fencingToken"), 0L))
                .status(status)
                .outputText(asString(src.get("outputText")))
                .error(asString(src.get("error")))
                .waitId(trimToNull(asString(src.get("waitId"))))
                .operationId(trimToNull(asString(src.get("operationId"))))
                .checkpointSummary(asString(src.get("checkpointSummary")))
                .checkpointState(asObjectMap(src.get("checkpointState")))
                .sliceUsage(sliceUsage)
                .build();
    }

    @SuppressWarnings("unchecked")
    private static HarnessSliceUsage parseSliceUsage(Object raw) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof Map)) {
            return HarnessJson.convert(raw, HarnessSliceUsage.class);
        }
        Map<String, Object> map = (Map<String, Object>) raw;
        return HarnessSliceUsage.builder()
                .tokens(asLong(map.get("tokens"), 0L))
                .costUsd(asDouble(map.get("costUsd"), 0.0d))
                .toolCalls(asInt(map.get("toolCalls"), 0))
                .wallTimeMs(asLong(map.get("wallTimeMs"), 0L))
                .failed(asBoolean(map.get("failed"), false))
                .errorSummary(trimToNull(asString(map.get("errorSummary"))))
                .build();
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> enumType, String raw, String fieldName) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            return null;
        }
        try {
            return Enum.valueOf(enumType, trimmed.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new HarnessValidationException("Invalid " + fieldName + ": " + raw);
        }
    }

    private static <T> List<T> convertList(Object raw, Class<T> elementType) {
        if (!(raw instanceof Collection)) {
            return Collections.emptyList();
        }
        List<T> result = new ArrayList<T>();
        for (Object item : (Collection<?>) raw) {
            if (item != null) {
                result.add(HarnessJson.convert(item, elementType));
            }
        }
        return result;
    }

    private static boolean containsProviderId(List<IdentityProvider> list, String providerId) {
        for (IdentityProvider p : list) {
            if (p != null && providerId != null && providerId.equalsIgnoreCase(p.providerId())) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsResolverId(List<DirectoryResolver> list, String resolverId) {
        for (DirectoryResolver r : list) {
            if (r != null && resolverId != null && resolverId.equalsIgnoreCase(r.resolverId())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isUnauthenticatedCode(String code) {
        return HarnessAuthorizationException.ERROR_UNAUTHENTICATED.equals(code)
                || HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS.equals(code)
                || HarnessAuthorizationException.ERROR_INVALID_TOKEN.equals(code)
                || HarnessAuthorizationException.ERROR_TOKEN_EXPIRED.equals(code)
                || HarnessAuthorizationException.ERROR_TOKEN_REVOKED.equals(code);
    }

    private static Map<String, Object> errorBody(String errorCode, String message) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("errorCode", errorCode);
        body.put("message", message == null ? errorCode : message);
        return body;
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String trimOrDefault(String value, String fallback) {
        String trimmed = trimToNull(value);
        return trimmed == null ? fallback : trimmed;
    }

    private static String firstNonBlank(String first, String second) {
        String a = trimToNull(first);
        return a != null ? a : trimToNull(second);
    }

    private static long asLong(Object value, long defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    private static int asInt(Object value, int defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    private static double asDouble(Object value, double defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    private static boolean asBoolean(Object value, boolean defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        return Boolean.parseBoolean(String.valueOf(value).trim());
    }

    private static long firstPositiveLong(Map<String, Object> map, String primary, String alias) {
        long v = asLong(map.get(primary), 0L);
        return v > 0L ? v : asLong(map.get(alias), 0L);
    }

    private static double firstPositiveDouble(Map<String, Object> map, String primary, String alias) {
        double v = asDouble(map.get(primary), 0.0d);
        return v > 0.0d ? v : asDouble(map.get(alias), 0.0d);
    }

    private static List<String> asStringList(Object value) {
        if (!(value instanceof Collection)) {
            return new ArrayList<String>();
        }
        List<String> out = new ArrayList<String>();
        for (Object item : (Collection<?>) value) {
            String trimmed = trimToNull(asString(item));
            if (trimmed != null) {
                out.add(trimmed);
            }
        }
        return out;
    }

    private static Map<String, Object> asObjectMap(Object value) {
        if (!(value instanceof Map)) {
            return new LinkedHashMap<String, Object>();
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
            if (entry.getKey() != null) {
                out.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return out;
    }

    private interface AuthenticatedSupplier<T> {
        T execute(AuthPrincipal principal);
    }

    private interface IdempotentAction {
        MutationResult run(AuthPrincipal principal);
    }

    private static final class MutationResult {
        private final String targetId;
        private final Map<String, Object> body;

        private MutationResult(String targetId, Map<String, Object> body) {
            this.targetId = targetId;
            this.body = body;
        }
    }

    private static final class VerifiedAuth {
        private final IdentityProvider provider;
        private final AuthPrincipal principal;

        private VerifiedAuth(IdentityProvider provider, AuthPrincipal principal) {
            this.provider = provider;
            this.principal = principal;
        }
    }

    static final class ProtocolVersionUnsupportedException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int clientVersion;
        private final int minRequiredVersion;
        private final String upgradeGuidance;

        ProtocolVersionUnsupportedException(int clientVersion, int minRequiredVersion, String upgradeGuidance) {
            super(upgradeGuidance);
            this.clientVersion = clientVersion;
            this.minRequiredVersion = minRequiredVersion;
            this.upgradeGuidance = upgradeGuidance;
        }
    }
}
