package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.CursorPage;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessColdArchiveService;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessDistillationService;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.JdbcHarnessWatermarkStore;
import io.github.lnyocly.ai4j.harness.LeaseHeartbeatResult;
import io.github.lnyocly.ai4j.harness.SupervisoryAgenda;
import io.github.lnyocly.ai4j.harness.SurfaceOverlapReport;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.peer.JdbcPeerInboxStore;
import io.github.lnyocly.ai4j.harness.peer.PeerInboxStore;
import io.github.lnyocly.ai4j.harness.peer.PeerMessageRecord;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Opt-in Boot 2/3/4-compatible Harness Center Control Plane REST &amp; SSE controller
 * (zero {@code javax.servlet}/{@code jakarta.servlet} references).
 *
 * <p>Delegates request handling to focused package-private handlers
 * ({@link HarnessCenterNodeAndAuthHandler}, {@link HarnessCenterGovernanceHandler},
 * {@link HarnessCenterEdgeHandler}) backed by {@link HarnessCenterSupport}.</p>
 */
@RestController
public class HarnessCenterController {

    private final HarnessCenterNodeAndAuthHandler nodeAndAuthHandler;
    private final HarnessCenterGovernanceHandler governanceHandler;
    private final HarnessCenterEdgeHandler edgeHandler;
    private final HarnessCenterArchiveHandler archiveHandler;
    private final HarnessCenterPeerHandler peerHandler;
    private final HarnessCenterDownlinkHandler downlinkHandler;
    private final HarnessCenterControlAckHandler controlAckHandler;
    private final HarnessCenterEdgeTelemetryHandler telemetryHandler;
    private final HarnessCenterLedgerHandler ledgerHandler;
    private final HarnessCenterTaskDocHandler taskDocHandler;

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
        this(gateway, fleetCenter, properties, sseHub, nodeOnboardingStore, authorizer,
                identityProviders, directoryResolvers, extensionRegistry, wakePublisher,
                null, null, null, null, null);
    }

    public HarnessCenterController(HarnessCommandGateway gateway,
                                   FleetCenterService fleetCenter,
                                   AiHarnessProperties properties,
                                   HarnessCenterSseHub sseHub,
                                   JdbcNodeOnboardingStore nodeOnboardingStore,
                                   HarnessAuthorizer authorizer,
                                   List<IdentityProvider> identityProviders,
                                   List<DirectoryResolver> directoryResolvers,
                                   ExtensionRegistry extensionRegistry,
                                   HarnessTenantWakePublisher wakePublisher,
                                   JdbcHarnessWatermarkStore watermarkStore,
                                   HarnessDistillationService distillationService,
                                   HarnessColdArchiveService coldArchiveService) {
        this(gateway, fleetCenter, properties, sseHub, nodeOnboardingStore, authorizer,
                identityProviders, directoryResolvers, extensionRegistry, wakePublisher,
                watermarkStore, distillationService, coldArchiveService, null, null);
    }

    public HarnessCenterController(HarnessCommandGateway gateway,
                                   FleetCenterService fleetCenter,
                                   AiHarnessProperties properties,
                                   HarnessCenterSseHub sseHub,
                                   JdbcNodeOnboardingStore nodeOnboardingStore,
                                   HarnessAuthorizer authorizer,
                                   List<IdentityProvider> identityProviders,
                                   List<DirectoryResolver> directoryResolvers,
                                   ExtensionRegistry extensionRegistry,
                                   HarnessTenantWakePublisher wakePublisher,
                                   JdbcHarnessWatermarkStore watermarkStore,
                                   HarnessDistillationService distillationService,
                                   HarnessColdArchiveService coldArchiveService,
                                   PeerInboxStore peerInboxStore,
                                   CrossTenantA2ABridgeService bridgeService) {
        HarnessCenterSupport support = new HarnessCenterSupport(
                gateway, fleetCenter, properties, sseHub, nodeOnboardingStore,
                authorizer, identityProviders, directoryResolvers, extensionRegistry, wakePublisher);
        this.nodeAndAuthHandler = new HarnessCenterNodeAndAuthHandler(support);
        this.governanceHandler = new HarnessCenterGovernanceHandler(support);
        this.downlinkHandler = new HarnessCenterDownlinkHandler(support);
        this.controlAckHandler = new HarnessCenterControlAckHandler(support);
        this.telemetryHandler = new HarnessCenterEdgeTelemetryHandler(support);
        this.ledgerHandler = new HarnessCenterLedgerHandler(support);
        this.taskDocHandler = new HarnessCenterTaskDocHandler(support);
        this.edgeHandler = new HarnessCenterEdgeHandler(support, downlinkHandler, telemetryHandler);
        this.archiveHandler = new HarnessCenterArchiveHandler(
                support, watermarkStore, distillationService, coldArchiveService);
        this.peerHandler = new HarnessCenterPeerHandler(support, peerInboxStore, bridgeService);
    }

    // ---- Auth & Directory Discovery ----

    @GetMapping({"/api/auth/methods", "${ai4j.harness.web.base-path:/api/harness}/auth/methods"})
    public Map<String, Object> authMethods() {
        return nodeAndAuthHandler.authMethods();
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/auth/login")
    public AuthSession login(@RequestBody(required = false) Map<String, Object> body) {
        return nodeAndAuthHandler.login(body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/auth/logout")
    public Map<String, Object> logout(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody(required = false) Map<String, Object> body) {
        return nodeAndAuthHandler.logout(authorization, body);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/auth/me")
    public AuthPrincipal me(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        return nodeAndAuthHandler.me(authorization);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/auth/directory/departments")
    public Map<String, Object> listDepartments(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam) {
        return nodeAndAuthHandler.listDepartments(authorization, tenantHeader, tenantParam);
    }

    // ---- Cursor Pagination & Incremental Reads ----

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/works")
    public CursorPage<WorkRecord> listWorks(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "scope", required = false) String scope,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "cursor", required = false) String cursor,
            @RequestParam(value = "limit", required = false) Integer limit,
            @RequestParam(value = "includeArchived", required = false, defaultValue = "false") boolean includeArchived) {
        return governanceHandler.listWorks(authorization, tenantHeader, tenantParam,
                scope, status, cursor, limit, includeArchived);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/tasks")
    public CursorPage<TaskRecord> listTasks(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "scope", required = false) String scope,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "cursor", required = false) String cursor,
            @RequestParam(value = "limit", required = false) Integer limit,
            @RequestParam(value = "includeArchived", required = false, defaultValue = "false") boolean includeArchived) {
        return governanceHandler.listTasks(authorization, tenantHeader, tenantParam,
                scope, status, cursor, limit, includeArchived);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/executions")
    public CursorPage<ExecutionRecord> listExecutions(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "scope", required = false) String scope,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "cursor", required = false) String cursor,
            @RequestParam(value = "limit", required = false) Integer limit,
            @RequestParam(value = "includeArchived", required = false, defaultValue = "false") boolean includeArchived) {
        return governanceHandler.listExecutions(authorization, tenantHeader, tenantParam,
                scope, status, cursor, limit, includeArchived);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/agenda")
    public SupervisoryAgenda agenda(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "scope", required = false) String scope,
            @RequestParam(value = "actorId", required = false) String actorId) {
        return governanceHandler.agenda(authorization, tenantHeader, tenantParam, scope, actorId);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/overlaps/preview")
    public SurfaceOverlapReport previewOverlaps(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        return governanceHandler.previewOverlaps(authorization, tenantHeader, body);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/overlaps")
    public Map<String, Object> taskOverlaps(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @PathVariable("taskId") String taskId) {
        return governanceHandler.taskOverlaps(authorization, tenantHeader, tenantParam, taskId);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/relations")
    public ResponseEntity<Map<String, Object>> createRelation(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        return governanceHandler.createRelation(authorization, idemHeader, tenantHeader, body);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/nodes")
    public List<FleetNodeRecord> listNodes(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "status", required = false) String status) {
        return nodeAndAuthHandler.listNodes(authorization, tenantHeader, tenantParam, status);
    }

    // ---- Fleet Node Onboarding & Lifecycle ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/nodes/invites")
    public ResponseEntity<Map<String, Object>> issueNodeInvite(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        return nodeAndAuthHandler.issueNodeInvite(authorization, idemHeader, tenantHeader, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/nodes/enroll")
    public FleetNodeRecord enrollNode(
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, required = false) String protocolVersionHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        return nodeAndAuthHandler.enrollNode(protocolVersionHeader, tenantHeader, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/nodes/{nodeId}/approve")
    public ResponseEntity<Map<String, Object>> approveNode(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("nodeId") final String nodeId,
            @RequestBody(required = false) Map<String, Object> body) {
        return nodeAndAuthHandler.approveNode(authorization, idemHeader, tenantHeader, nodeId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/nodes/{nodeId}/drain")
    public ResponseEntity<Map<String, Object>> drainNode(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("nodeId") final String nodeId,
            @RequestBody(required = false) Map<String, Object> body) {
        return nodeAndAuthHandler.drainNode(authorization, idemHeader, tenantHeader, nodeId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/nodes/{nodeId}/revoke")
    public ResponseEntity<Map<String, Object>> revokeNode(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("nodeId") final String nodeId,
            @RequestBody(required = false) Map<String, Object> body) {
        return nodeAndAuthHandler.revokeNode(authorization, idemHeader, tenantHeader, nodeId, body);
    }

    // ---- Governance & Task Mutations ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/works")
    public ResponseEntity<Map<String, Object>> createWork(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        return governanceHandler.createWork(authorization, idemHeader, tenantHeader, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/tasks")
    public ResponseEntity<Map<String, Object>> createTask(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        return governanceHandler.createTask(authorization, idemHeader, tenantHeader, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/executions")
    public ResponseEntity<Map<String, Object>> createExecution(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        return governanceHandler.createExecution(authorization, idemHeader, tenantHeader, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}")
    public ResponseEntity<Map<String, Object>> updateTask(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("taskId") final String taskId,
            @RequestBody Map<String, Object> body) {
        return governanceHandler.updateTask(authorization, idemHeader, tenantHeader, taskId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/transition")
    public ResponseEntity<Map<String, Object>> transitionTask(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("taskId") final String taskId,
            @RequestBody Map<String, Object> body) {
        return governanceHandler.transitionTask(authorization, idemHeader, tenantHeader, taskId, body);
    }

    @RequestMapping(value = "${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/budget",
            method = {RequestMethod.PUT, RequestMethod.POST})
    public ResponseEntity<Map<String, Object>> updateTaskBudget(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("taskId") final String taskId,
            @RequestBody Map<String, Object> body) {
        return governanceHandler.updateTaskBudget(authorization, idemHeader, tenantHeader, taskId, body);
    }

    @RequestMapping(value = "${ai4j.harness.web.base-path:/api/harness}/works/{workId}/budget",
            method = {RequestMethod.PUT, RequestMethod.POST})
    public ResponseEntity<Map<String, Object>> updateWorkBudget(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("workId") final String workId,
            @RequestBody Map<String, Object> body) {
        return governanceHandler.updateWorkBudget(authorization, idemHeader, tenantHeader, workId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/executions/{executionId}/steer")
    public ResponseEntity<Map<String, Object>> steerExecution(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("executionId") final String executionId,
            @RequestBody Map<String, Object> body) {
        return governanceHandler.steerExecution(authorization, idemHeader, tenantHeader, executionId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/escalations/{escalationId}/answer")
    public ResponseEntity<Map<String, Object>> answerEscalation(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("escalationId") final String escalationId,
            @RequestBody Map<String, Object> body) {
        return governanceHandler.answerEscalation(authorization, idemHeader, tenantHeader, escalationId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/submit")
    public ResponseEntity<Map<String, Object>> submitTask(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("taskId") final String taskId,
            @RequestBody Map<String, Object> body) {
        return governanceHandler.submitTask(authorization, idemHeader, tenantHeader, taskId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/submissions/{submissionId}/reviews")
    public ResponseEntity<Map<String, Object>> reviewSubmission(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("submissionId") final String submissionId,
            @RequestBody Map<String, Object> body) {
        return governanceHandler.reviewSubmission(authorization, idemHeader, tenantHeader, submissionId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/submissions/{submissionId}/consents")
    public ResponseEntity<Map<String, Object>> grantReviewConsent(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("submissionId") final String submissionId,
            @RequestBody Map<String, Object> body) {
        return governanceHandler.grantReviewConsent(authorization, idemHeader, tenantHeader, submissionId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/complete")
    public ResponseEntity<Map<String, Object>> completeTask(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("taskId") final String taskId,
            @RequestBody Map<String, Object> body) {
        return governanceHandler.completeTask(authorization, idemHeader, tenantHeader, taskId, body);
    }

    // ---- Watermark Knowledge Distillation & Cold Archival (TENANT_ADMIN / WORK_OWNER only) ----

    @PostMapping({"/api/v1/harness/distill", "${ai4j.harness.web.base-path:/api/harness}/distill"})
    public ResponseEntity<Map<String, Object>> distill(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        return archiveHandler.distill(authorization, idemHeader, tenantHeader, body);
    }

    @PostMapping({"/api/v1/harness/archive", "${ai4j.harness.web.base-path:/api/harness}/archive"})
    public ResponseEntity<Map<String, Object>> archive(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        return archiveHandler.archive(authorization, idemHeader, tenantHeader, body);
    }

    @PostMapping({"/api/v1/harness/archive/restore", "${ai4j.harness.web.base-path:/api/harness}/archive/restore"})
    public ResponseEntity<Map<String, Object>> restoreArchive(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        return archiveHandler.restore(authorization, idemHeader, tenantHeader, body);
    }

    @GetMapping({"/api/v1/harness/archives", "${ai4j.harness.web.base-path:/api/harness}/archives"})
    public Map<String, Object> listArchives(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "state", required = false) String state) {
        return archiveHandler.listArchives(authorization, tenantHeader, tenantParam, state);
    }

    // ---- Same-Center PeerInbox & Cross-Tenant A2A Bridge ----

    @PostMapping({"/api/v1/harness/peers/messages", "${ai4j.harness.web.base-path:/api/harness}/peers/messages"})
    public ResponseEntity<Map<String, Object>> sendPeerMessage(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        return peerHandler.sendMessage(authorization, idemHeader, tenantHeader, body);
    }

    @GetMapping({"/api/v1/harness/peers/inbox", "${ai4j.harness.web.base-path:/api/harness}/peers/inbox"})
    public CursorPage<PeerMessageRecord> queryPeerInbox(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "recipient", required = false) String recipient,
            @RequestParam(value = "recipientActorId", required = false) String recipientActorId,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "correlationId", required = false) String correlationId,
            @RequestParam(value = "includeExpired", required = false) String includeExpired,
            @RequestParam(value = "cursor", required = false) String cursor,
            @RequestParam(value = "limit", required = false) String limit) {
        return peerHandler.queryInbox(authorization, tenantHeader, tenantParam,
                recipient, recipientActorId, status, correlationId, includeExpired, cursor, limit);
    }

    @PostMapping({"/api/v1/harness/peers/messages/{id}/ack", "${ai4j.harness.web.base-path:/api/harness}/peers/messages/{id}/ack"})
    public ResponseEntity<Map<String, Object>> acknowledgePeerMessage(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("id") final String messageId,
            @RequestBody(required = false) Map<String, Object> body) {
        return peerHandler.acknowledgeMessage(authorization, tenantHeader, messageId, body);
    }

    @PostMapping({"/api/v1/harness/peers/messages/{id}/reply", "${ai4j.harness.web.base-path:/api/harness}/peers/messages/{id}/reply"})
    public ResponseEntity<Map<String, Object>> replyPeerMessage(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("id") final String messageId,
            @RequestBody(required = false) Map<String, Object> body) {
        return peerHandler.replyMessage(authorization, idemHeader, tenantHeader, messageId, body);
    }

    @PostMapping({"/api/v1/harness/peers/a2a/outbound", "${ai4j.harness.web.base-path:/api/harness}/peers/a2a/outbound"})
    public ResponseEntity<Map<String, Object>> sendCrossTenantA2A(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        return peerHandler.sendCrossTenantA2A(authorization, idemHeader, tenantHeader, body);
    }

    @PostMapping({"/api/v1/harness/peers/a2a/inbound", "${ai4j.harness.web.base-path:/api/harness}/peers/a2a/inbound"})
    public ResponseEntity<Map<String, Object>> receiveCrossTenantA2A(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody(required = false) Map<String, Object> body) {
        return peerHandler.receiveCrossTenantA2A(authorization, body);
    }

    // ---- Edge Scheduling Protocol ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/edge/claim")
    public Map<String, Object> edgeClaim(
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, required = false) String protocolVersionHeader,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        return edgeHandler.edgeClaim(protocolVersionHeader, authorization, nodeIdHeader, nodeTokenHeader, tenantHeader, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/edge/heartbeat")
    public Map<String, Object> edgeHeartbeat(
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, required = false) String protocolVersionHeader,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        return edgeHandler.edgeHeartbeat(protocolVersionHeader, authorization, nodeIdHeader, nodeTokenHeader, tenantHeader, body);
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
        return edgeHandler.edgeOutcome(protocolVersionHeader, idemHeader, authorization, nodeIdHeader, nodeTokenHeader, tenantHeader, body);
    }

    // ---- Hub Downlink Control, Runtime Reports & Server-Clock Liveness ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/executions/{executionId}/cancel")
    public ResponseEntity<Map<String, Object>> cancelExecution(@RequestHeader HttpHeaders headers, @PathVariable("executionId") String executionId, @RequestBody(required = false) Map<String, Object> body) {
        return downlinkHandler.cancelExecution(HarnessCenterProtocolSupport.authorization(headers), HarnessCenterProtocolSupport.idempotencyHeader(headers), HarnessCenterProtocolSupport.tenantHeader(headers), executionId, body);
    }

    @PostMapping({"${ai4j.harness.web.base-path:/api/harness}/edge/control", "${ai4j.harness.web.base-path:/api/harness}/edge/control/pending"})
    public Map<String, Object> edgeControl(@RequestHeader HttpHeaders headers, @RequestBody(required = false) Map<String, Object> body) {
        return downlinkHandler.pullControl(HarnessCenterProtocolSupport.protocolHeader(headers), HarnessCenterProtocolSupport.authorization(headers), HarnessCenterProtocolSupport.nodeIdHeader(headers), HarnessCenterProtocolSupport.nodeTokenHeader(headers), HarnessCenterProtocolSupport.tenantHeader(headers), body);
    }

    @PostMapping({"${ai4j.harness.web.base-path:/api/harness}/edge/control/ack", "${ai4j.harness.web.base-path:/api/harness}/edge/control/receipt", "${ai4j.harness.web.base-path:/api/harness}/edge/ack"})
    public ResponseEntity<Map<String, Object>> edgeControlAck(@RequestHeader HttpHeaders headers, @RequestBody(required = false) Map<String, Object> body) {
        return controlAckHandler.ackControl(HarnessCenterProtocolSupport.protocolHeader(headers), HarnessCenterProtocolSupport.idempotencyHeader(headers), HarnessCenterProtocolSupport.authorization(headers), HarnessCenterProtocolSupport.nodeIdHeader(headers), HarnessCenterProtocolSupport.nodeTokenHeader(headers), HarnessCenterProtocolSupport.tenantHeader(headers), body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/edge/report")
    public ResponseEntity<Map<String, Object>> edgeReport(@RequestHeader HttpHeaders headers, @RequestBody(required = false) Map<String, Object> body) {
        return telemetryHandler.edgeReport(HarnessCenterProtocolSupport.protocolHeader(headers), HarnessCenterProtocolSupport.idempotencyHeader(headers), HarnessCenterProtocolSupport.authorization(headers), HarnessCenterProtocolSupport.nodeIdHeader(headers), HarnessCenterProtocolSupport.nodeTokenHeader(headers), HarnessCenterProtocolSupport.tenantHeader(headers), body);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/executions/{executionId}/reports")
    public Map<String, Object> listExecutionReports(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query, @PathVariable("executionId") String executionId) {
        return telemetryHandler.listReports(HarnessCenterProtocolSupport.authorization(headers), HarnessCenterProtocolSupport.tenantHeader(headers), HarnessCenterProtocolSupport.query(query, "tenantId"), executionId, HarnessCenterProtocolSupport.query(query, "kind"));
    }

    @PostMapping({"${ai4j.harness.web.base-path:/api/harness}/edge/liveness", "${ai4j.harness.web.base-path:/api/harness}/edge/capabilities"})
    public ResponseEntity<Map<String, Object>> edgeLiveness(@RequestHeader HttpHeaders headers, @RequestBody(required = false) Map<String, Object> body) {
        return telemetryHandler.edgeLiveness(HarnessCenterProtocolSupport.protocolHeader(headers), HarnessCenterProtocolSupport.idempotencyHeader(headers), HarnessCenterProtocolSupport.authorization(headers), HarnessCenterProtocolSupport.nodeIdHeader(headers), HarnessCenterProtocolSupport.nodeTokenHeader(headers), HarnessCenterProtocolSupport.tenantHeader(headers), body);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/nodes/{nodeId}/liveness")
    public Map<String, Object> nodeLiveness(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query, @PathVariable("nodeId") String nodeId) {
        return telemetryHandler.nodeLiveness(HarnessCenterProtocolSupport.authorization(headers), HarnessCenterProtocolSupport.tenantHeader(headers), HarnessCenterProtocolSupport.query(query, "tenantId"), nodeId);
    }

    // ---- Shared Knowledge Ledger: Escalations, Facts, Decisions, ReadSet & Task Docs ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/escalations")
    public ResponseEntity<Map<String, Object>> createEscalation(@RequestHeader HttpHeaders headers, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.createEscalation(headers, body);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/escalations")
    public Map<String, Object> listEscalations(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query) {
        return ledgerHandler.listEscalations(headers, query);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/escalations/{escalationId}")
    public Map<String, Object> getEscalation(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query, @PathVariable("escalationId") String escalationId) {
        return ledgerHandler.getEscalation(headers, query, escalationId);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/facts")
    public ResponseEntity<Map<String, Object>> createFact(@RequestHeader HttpHeaders headers, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.createFact(headers, body);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/facts")
    public Map<String, Object> listFacts(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query) {
        return ledgerHandler.listFacts(headers, query);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/facts/{factId}")
    public Map<String, Object> getFact(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query, @PathVariable("factId") String factId) {
        return ledgerHandler.getFact(headers, query, factId);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/facts/{factId}/invalidate")
    public ResponseEntity<Map<String, Object>> invalidateFact(@RequestHeader HttpHeaders headers, @PathVariable("factId") String factId, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.invalidateFact(headers, factId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/decisions")
    public ResponseEntity<Map<String, Object>> createDecision(@RequestHeader HttpHeaders headers, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.createDecision(headers, body);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/decisions")
    public Map<String, Object> listDecisions(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query) {
        return ledgerHandler.listDecisions(headers, query);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/decisions/{decisionId}")
    public Map<String, Object> getDecision(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query, @PathVariable("decisionId") String decisionId) {
        return ledgerHandler.getDecision(headers, query, decisionId);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/decisions/{decisionId}/resolve")
    public ResponseEntity<Map<String, Object>> resolveDecision(@RequestHeader HttpHeaders headers, @PathVariable("decisionId") String decisionId, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.resolveDecision(headers, decisionId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/executions/{executionId}/read-set")
    public ResponseEntity<Map<String, Object>> recordExecutionReadSet(@RequestHeader HttpHeaders headers, @PathVariable("executionId") String executionId, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.recordReadSet(headers, executionId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/read-set")
    public ResponseEntity<Map<String, Object>> recordReadSet(@RequestHeader HttpHeaders headers, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.recordReadSet(headers, null, body);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/executions/{executionId}/read-set")
    public Map<String, Object> listReadSet(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query, @PathVariable("executionId") String executionId) {
        return ledgerHandler.listReadSet(headers, query, executionId);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/executions/{executionId}/read-set/reconfirm")
    public ResponseEntity<Map<String, Object>> reconfirmExecutionReadSet(@RequestHeader HttpHeaders headers, @PathVariable("executionId") String executionId, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.reconfirmReadSet(headers, executionId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/read-set/reconfirm")
    public ResponseEntity<Map<String, Object>> reconfirmReadSet(@RequestHeader HttpHeaders headers, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.reconfirmReadSet(headers, null, body);
    }

    @PutMapping("${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/docs/{docName:.+}")
    public ResponseEntity<Map<String, Object>> putTaskDoc(@RequestHeader HttpHeaders headers, @PathVariable("taskId") String taskId, @PathVariable("docName") String docName, @RequestBody(required = false) Map<String, Object> body) {
        return taskDocHandler.putTaskDoc(headers, taskId, docName, body);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/docs/{docName:.+}")
    public Map<String, Object> getTaskDoc(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query, @PathVariable("taskId") String taskId, @PathVariable("docName") String docName) {
        return taskDocHandler.getTaskDoc(headers, query, taskId, docName);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/docs")
    public Map<String, Object> listTaskDocs(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query, @PathVariable("taskId") String taskId) {
        return taskDocHandler.listTaskDocs(headers, query, taskId);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/docs/{docName}/sync")
    public ResponseEntity<Map<String, Object>> syncTaskDoc(@RequestHeader HttpHeaders headers, @PathVariable("taskId") String taskId, @PathVariable("docName") String docName, @RequestBody(required = false) Map<String, Object> body) {
        return taskDocHandler.syncTaskDoc(headers, taskId, docName, body);
    }

    // ---- Tenant-Isolated SSE Live Stream ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/events/ticket")
    public Map<String, Object> issueSseTicket(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "projectId", required = false) String projectIdParam,
            @RequestParam(value = "scope", required = false) String scopeParam,
            @RequestBody(required = false) Map<String, Object> body) {
        return governanceHandler.issueSseTicket(
                authorization, tenantHeader, tenantParam, projectIdParam, scopeParam, body);
    }

    @GetMapping(value = "${ai4j.harness.web.base-path:/api/harness}/events/stream",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamEvents(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_LAST_EVENT_ID, required = false) String lastEventIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "ticket", required = false) String sseTicket,
            @RequestParam(value = "token", required = false) String queryToken,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "projectId", required = false) String projectIdParam,
            @RequestParam(value = "scope", required = false) String scopeParam,
            @RequestParam(value = "afterSeq", required = false) Long afterSeqParam,
            @RequestParam(value = "limit", required = false) Integer limitParam) {
        return governanceHandler.streamEvents(authorization, lastEventIdHeader, tenantHeader,
                sseTicket, queryToken, tenantParam, projectIdParam, scopeParam, afterSeqParam, limitParam);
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
        int status = HarnessCenterSupport.isUnauthenticatedCode(code) ? 401 : 403;
        return ResponseEntity.status(status).body(HarnessCenterSupport.errorBody(code, ex.getMessage()));
    }

    @ExceptionHandler(HarnessConflictException.class)
    public ResponseEntity<Map<String, Object>> handleConflictException(HarnessConflictException ex) {
        String code = ex.getErrorCode() == null ? "CONFLICT" : ex.getErrorCode();
        return ResponseEntity.status(409).body(HarnessCenterSupport.errorBody(code, ex.getMessage()));
    }

    @ExceptionHandler(HarnessValidationException.class)
    public ResponseEntity<Map<String, Object>> handleValidationException(HarnessValidationException ex) {
        String code = ex.getErrorCode() == null ? "VALIDATION_ERROR" : ex.getErrorCode();
        int status = HarnessCenterProtocolSupport.isNotFoundCode(code) ? 404 : 400;
        return ResponseEntity.status(status).body(HarnessCenterSupport.errorBody(code, ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(HarnessCenterSupport.errorBody("INVALID_ARGUMENT", ex.getMessage()));
    }

    static final class ProtocolVersionUnsupportedException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final int clientVersion;
        final int minRequiredVersion;
        final String upgradeGuidance;

        ProtocolVersionUnsupportedException(int clientVersion, int minRequiredVersion, String upgradeGuidance) {
            super(upgradeGuidance);
            this.clientVersion = clientVersion;
            this.minRequiredVersion = minRequiredVersion;
            this.upgradeGuidance = upgradeGuidance;
        }
    }
}
