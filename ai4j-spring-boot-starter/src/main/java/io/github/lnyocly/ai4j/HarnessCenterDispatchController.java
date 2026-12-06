package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.AgentBlueprintRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.dispatch.AgentPackageDetail;
import io.github.lnyocly.ai4j.harness.dispatch.AgentPackageManifest;
import io.github.lnyocly.ai4j.harness.dispatch.DispatchCandidateMatch;
import io.github.lnyocly.ai4j.harness.dispatch.DispatchCandidateQuery;
import io.github.lnyocly.ai4j.harness.dispatch.DispatchRequest;
import io.github.lnyocly.ai4j.harness.dispatch.DispatchResult;
import io.github.lnyocly.ai4j.harness.dispatch.HarnessDispatchService;
import io.github.lnyocly.ai4j.harness.dispatch.IdentityPackageService;
import io.github.lnyocly.ai4j.harness.dispatch.PackageValidationResult;
import io.github.lnyocly.ai4j.harness.dispatch.RecoverDispatchReport;
import io.github.lnyocly.ai4j.harness.dispatch.RecoverExecutionRequest;
import io.github.lnyocly.ai4j.harness.dispatch.RecoverExecutionResult;
import io.github.lnyocly.ai4j.harness.dispatch.RecoverMode;
import io.github.lnyocly.ai4j.harness.dispatch.RecoverStaleRequest;
import io.github.lnyocly.ai4j.harness.dispatch.ReviewDispatchRequest;
import io.github.lnyocly.ai4j.harness.dispatch.ReviewDispatchResult;
import io.github.lnyocly.ai4j.harness.dispatch.SquadPackageDetail;
import io.github.lnyocly.ai4j.harness.dispatch.SquadPackageManifest;
import io.github.lnyocly.ai4j.harness.dispatch.SquadPackageRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.peer.JdbcPeerInboxStore;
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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dedicated Boot 2/3/4-compatible REST controller exposing M2 declarative Agent/Squad
 * identity packages, capability-tag Hub-to-Edge dispatch, independent review dispatch,
 * and atomic disconnected-node recovery (zero {@code javax.servlet}/{@code jakarta.servlet}).
 */
@RestController
public class HarnessCenterDispatchController {

    private final HarnessCenterSupport support;
    private final IdentityPackageService packageService;
    private final HarnessDispatchService dispatchService;

    public HarnessCenterDispatchController(HarnessCommandGateway gateway,
                                           FleetCenterService fleetCenter,
                                           AiHarnessProperties properties,
                                           HarnessCenterSseHub sseHub,
                                           JdbcNodeOnboardingStore nodeOnboardingStore,
                                           HarnessAuthorizer authorizer,
                                           List<IdentityProvider> identityProviders,
                                           List<DirectoryResolver> directoryResolvers,
                                           ExtensionRegistry extensionRegistry,
                                           HarnessTenantWakePublisher wakePublisher,
                                           IdentityPackageService packageService,
                                           HarnessDispatchService dispatchService) {
        this.support = new HarnessCenterSupport(
                gateway, fleetCenter, properties, sseHub, nodeOnboardingStore,
                authorizer, identityProviders, directoryResolvers, extensionRegistry, wakePublisher);
        this.packageService = packageService == null ? new IdentityPackageService(gateway) : packageService;
        this.dispatchService = dispatchService == null
                ? new HarnessDispatchService(gateway, this.packageService) : dispatchService;
    }

    // ---- Agent Identity Packages ----

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/packages/agents")
    public Map<String, Object> listAgentPackages(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "scope", required = false) final String scope) {
        return support.executeAsUser(authorization, HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_LEDGER, "agent_package", null, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        List<AgentBlueprintRecord> packages = packageService.listActiveAgentPackages(
                                HarnessCenterSupport.trimToNull(scope));
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("tenantId", principal.getTenantId());
                        out.put("packages", packages);
                        out.put("count", Integer.valueOf(packages.size()));
                        return out;
                    }
                });
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/packages/agents/{name}")
    public AgentPackageDetail getAgentPackage(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @PathVariable("name") final String name) {
        return support.executeAsUser(authorization, HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_LEDGER, "agent_package", name, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<AgentPackageDetail>() {
                    @Override
                    public AgentPackageDetail execute(AuthPrincipal principal) {
                        AgentPackageDetail detail = packageService.getAgentPackage(name);
                        if (detail == null) {
                            throw new HarnessValidationException(
                                    IdentityPackageService.ERROR_AGENT_PACKAGE_NOT_FOUND,
                                    "agent package not found: " + name);
                        }
                        return detail;
                    }
                });
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/packages/agents/validate")
    public PackageValidationResult validateAgentPackage(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final AgentPackageManifest manifest = parseAgentManifest(payload);
        return support.executeAsUser(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader),
                AuthAction.READ_LEDGER, "agent_package", manifest.effectiveName(), null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<PackageValidationResult>() {
                    @Override
                    public PackageValidationResult execute(AuthPrincipal principal) {
                        return packageService.validateAgentPackage(manifest);
                    }
                });
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/packages/agents/install")
    public ResponseEntity<Map<String, Object>> installAgentPackage(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("agent package payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final AgentPackageManifest manifest = parseAgentManifest(body);
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                AuthAction.CREATE_WORK, "agent_package", manifest.effectiveName(), null, null,
                "packages:agents:install", idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        AgentBlueprintRecord installed = packageService.installAgentPackage(
                                manifest, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("package", installed);
                        return new HarnessCenterSupport.MutationResult(installed.getBlueprintId(), out);
                    }
                });
    }

    // ---- Squad Identity Packages ----

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/packages/squads")
    public Map<String, Object> listSquadPackages(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "scope", required = false) final String scope) {
        return support.executeAsUser(authorization, HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_LEDGER, "squad_package", null, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        List<SquadPackageRecord> packages = packageService.listActiveSquadPackages(
                                HarnessCenterSupport.trimToNull(scope));
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("tenantId", principal.getTenantId());
                        out.put("packages", packages);
                        out.put("count", Integer.valueOf(packages.size()));
                        return out;
                    }
                });
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/packages/squads/{name}")
    public SquadPackageDetail getSquadPackage(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @PathVariable("name") final String name) {
        return support.executeAsUser(authorization, HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_LEDGER, "squad_package", name, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<SquadPackageDetail>() {
                    @Override
                    public SquadPackageDetail execute(AuthPrincipal principal) {
                        SquadPackageDetail detail = packageService.getSquadPackage(name);
                        if (detail == null) {
                            throw new HarnessValidationException(
                                    IdentityPackageService.ERROR_SQUAD_PACKAGE_NOT_FOUND,
                                    "squad package not found: " + name);
                        }
                        return detail;
                    }
                });
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/packages/squads/validate")
    public PackageValidationResult validateSquadPackage(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final SquadPackageManifest manifest = parseSquadManifest(payload);
        return support.executeAsUser(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader),
                AuthAction.READ_LEDGER, "squad_package", manifest.effectiveName(), null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<PackageValidationResult>() {
                    @Override
                    public PackageValidationResult execute(AuthPrincipal principal) {
                        return packageService.validateSquadPackage(manifest);
                    }
                });
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/packages/squads/install")
    public ResponseEntity<Map<String, Object>> installSquadPackage(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("squad package payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final SquadPackageManifest manifest = parseSquadManifest(body);
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                AuthAction.CREATE_WORK, "squad_package", manifest.effectiveName(), null, null,
                "packages:squads:install", idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        SquadPackageRecord installed = packageService.installSquadPackage(
                                manifest, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("package", installed);
                        return new HarnessCenterSupport.MutationResult(installed.getSquadPackageId(), out);
                    }
                });
    }

    // ---- Capability-Tag Dispatch & Candidate Matching ----

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/dispatch/candidates")
    public Map<String, Object> matchDispatchCandidates(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "scope", required = false) final String scope,
            @RequestParam(value = "agentId", required = false) final String agentId,
            @RequestParam(value = "squadId", required = false) final String squadId,
            @RequestParam(value = "targetNodeId", required = false) final String targetNodeId,
            @RequestParam(value = "requiredTags", required = false) final List<String> requiredTags,
            @RequestParam(value = "excludedNodeIds", required = false) final List<String> excludedNodeIds,
            @RequestParam(value = "staleNodeThresholdMs", required = false) final Long staleNodeThresholdMs) {
        return support.executeAsUser(authorization, HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_NODES, "dispatch_candidates", null, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        List<DispatchCandidateMatch> candidates = dispatchService.matchCandidates(
                                DispatchCandidateQuery.builder()
                                        .scopeKey(HarnessCenterSupport.trimToNull(scope))
                                        .agentId(HarnessCenterSupport.trimToNull(agentId))
                                        .squadId(HarnessCenterSupport.trimToNull(squadId))
                                        .targetNodeId(HarnessCenterSupport.trimToNull(targetNodeId))
                                        .requiredTags(splitCsvParams(requiredTags))
                                        .excludedNodeIds(splitCsvParams(excludedNodeIds))
                                        .staleNodeThresholdMs(staleNodeThresholdMs == null ? 0L : staleNodeThresholdMs.longValue())
                                        .build());
                        int eligible = 0;
                        for (DispatchCandidateMatch match : candidates) {
                            if (match != null && match.isEligible()) {
                                eligible++;
                            }
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("tenantId", principal.getTenantId());
                        out.put("eligibleCount", Integer.valueOf(eligible));
                        out.put("totalCount", Integer.valueOf(candidates.size()));
                        out.put("candidates", candidates);
                        return out;
                    }
                });
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/dispatch")
    public ResponseEntity<Map<String, Object>> dispatchExecution(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("dispatch payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final DispatchRequest req = DispatchRequest.builder()
                .executionId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("executionId"))))
                .parentExecutionId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("parentExecutionId"))))
                .taskId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("taskId"))))
                .scopeKey(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("scopeKey"))))
                .sessionId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("sessionId"))))
                .runId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("runId"))))
                .agentId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("agentId"))))
                .squadId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("squadId"))))
                .targetNodeId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("targetNodeId"))))
                .requiredTags(HarnessCenterSupport.asStringList(body.get("requiredTags")))
                .targetModel(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("targetModel"))))
                .priority(HarnessCenterSupport.asInt(body.get("priority"), 0))
                .inputSummary(HarnessCenterSupport.asString(body.get("inputSummary")))
                .idempotencyKey(idempotencyKey)
                .requireEligibleNode(HarnessCenterSupport.asBoolean(body.get("requireEligibleNode"), false))
                .staleNodeThresholdMs(HarnessCenterSupport.asLong(body.get("staleNodeThresholdMs"), 0L))
                .excludedActors(HarnessCenterSupport.asStringList(body.get("excludedActors")))
                .excludedNodeIds(HarnessCenterSupport.asStringList(body.get("excludedNodeIds")))
                .build();
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                AuthAction.CREATE_TASK, "execution", req.getExecutionId(), req.getTargetNodeId(), null,
                "dispatch:create", idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        DispatchResult result = dispatchService.dispatch(req, principal.toHarnessActor());
                        ExecutionRecord execution = result.getExecution();
                        support.publishWakeSafely(principal.getTenantId(), execution.getExecutionId(),
                                execution.getScopeKey(), execution.getTargetNodeId(), "execution.dispatched");
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("dispatch", result);
                        out.put("execution", execution);
                        return new HarnessCenterSupport.MutationResult(execution.getExecutionId(), out);
                    }
                });
    }

    // ---- Independent Review Dispatch ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/dispatch-review")
    public ResponseEntity<Map<String, Object>> dispatchReview(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("taskId") final String taskId,
            @RequestBody(required = false) Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(payload.get("idempotencyKey")));
        final ReviewDispatchRequest req = ReviewDispatchRequest.builder()
                .taskId(taskId)
                .submissionId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("submissionId"))))
                .reviewerAgentId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("reviewerAgentId"))))
                .targetNodeId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("targetNodeId"))))
                .requiredTags(HarnessCenterSupport.asStringList(payload.get("requiredTags")))
                .targetModel(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("targetModel"))))
                .priority(HarnessCenterSupport.asInt(payload.get("priority"), 0))
                .inputSummary(HarnessCenterSupport.asString(payload.get("inputSummary")))
                .idempotencyKey(idempotencyKey)
                .strictNodeIsolation(HarnessCenterSupport.asBoolean(payload.get("strictNodeIsolation"), false))
                .requireEligibleNode(HarnessCenterSupport.asBoolean(payload.get("requireEligibleNode"), false))
                .staleNodeThresholdMs(HarnessCenterSupport.asLong(payload.get("staleNodeThresholdMs"), 0L))
                .excludedActors(HarnessCenterSupport.asStringList(payload.get("excludedActors")))
                .excludedNodeIds(HarnessCenterSupport.asStringList(payload.get("excludedNodeIds")))
                .build();
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader),
                AuthAction.UPDATE_TASK, "task", taskId, req.getTargetNodeId(), null,
                "tasks:dispatch-review:" + taskId, idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        ReviewDispatchResult result = dispatchService.dispatchReview(req, principal.toHarnessActor());
                        ExecutionRecord execution = result.getExecution();
                        if (!result.isAlreadyDispatched() && execution != null) {
                            support.publishWakeSafely(principal.getTenantId(), execution.getExecutionId(),
                                    execution.getScopeKey(), execution.getTargetNodeId(), "review.dispatched");
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("reviewDispatch", result);
                        out.put("execution", execution);
                        out.put("alreadyDispatched", Boolean.valueOf(result.isAlreadyDispatched()));
                        return new HarnessCenterSupport.MutationResult(
                                execution == null ? taskId : execution.getExecutionId(), out);
                    }
                });
    }

    // ---- Atomic Disconnected / Stale Execution Recovery ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/executions/{executionId}/recover")
    public ResponseEntity<Map<String, Object>> recoverExecution(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("executionId") final String executionId,
            @RequestBody(required = false) Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(payload.get("idempotencyKey")));
        RecoverMode mode = HarnessCenterSupport.parseEnum(
                RecoverMode.class, HarnessCenterSupport.asString(payload.get("mode")), "recover mode");
        final RecoverExecutionRequest req = RecoverExecutionRequest.builder()
                .executionId(executionId)
                .mode(mode == null ? RecoverMode.REQUEUE : mode)
                .expectedVersion(optionalLong(payload.get("expectedVersion")))
                .expectedLeaseId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("expectedLeaseId"))))
                .expectedFencingToken(optionalLong(payload.get("expectedFencingToken")))
                .force(HarnessCenterSupport.asBoolean(payload.get("force"), false))
                .staleNodeThresholdMs(HarnessCenterSupport.asLong(payload.get("staleNodeThresholdMs"), 0L))
                .nowEpochMs(HarnessCenterSupport.asLong(payload.get("nowEpochMs"), 0L))
                .targetNodeId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("targetNodeId"))))
                .requiredTags(payload.containsKey("requiredTags")
                        ? HarnessCenterSupport.asStringList(payload.get("requiredTags")) : null)
                .reason(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("reason"))))
                .build();
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader),
                AuthAction.DRAIN_NODE, "execution", executionId, req.getTargetNodeId(), null,
                "executions:recover:" + executionId, idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        RecoverExecutionResult result = dispatchService.recoverExecution(req, principal.toHarnessActor());
                        ExecutionRecord execution = result.getExecution();
                        if (result.isRequeued() && execution != null) {
                            support.publishWakeSafely(principal.getTenantId(), execution.getExecutionId(),
                                    execution.getScopeKey(), execution.getTargetNodeId(), "dispatch.recovered");
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("recovery", result);
                        out.put("execution", execution);
                        return new HarnessCenterSupport.MutationResult(executionId, out);
                    }
                });
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/dispatch/recover")
    public ResponseEntity<Map<String, Object>> recoverStaleDispatches(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, required = false) String idemHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(payload.get("idempotencyKey")));
        RecoverMode mode = HarnessCenterSupport.parseEnum(
                RecoverMode.class, HarnessCenterSupport.asString(payload.get("mode")), "recover mode");
        final RecoverStaleRequest req = RecoverStaleRequest.builder()
                .mode(mode == null ? RecoverMode.REQUEUE : mode)
                .staleNodeThresholdMs(HarnessCenterSupport.asLong(payload.get("staleNodeThresholdMs"), 60_000L))
                .limit(HarnessCenterSupport.asInt(payload.get("limit"), 50))
                .nowEpochMs(HarnessCenterSupport.asLong(payload.get("nowEpochMs"), 0L))
                .reason(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("reason"))))
                .build();
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader),
                AuthAction.DRAIN_NODE, "dispatch_recover", null, null, null,
                "dispatch:recover", idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        RecoverDispatchReport report = dispatchService.recoverStaleDispatches(
                                req, principal.toHarnessActor());
                        for (ExecutionRecord exec : report.getRecoveredExecutions()) {
                            if (exec != null && exec.getStatus() == ExecutionStatus.READY) {
                                support.publishWakeSafely(principal.getTenantId(), exec.getExecutionId(),
                                        exec.getScopeKey(), exec.getTargetNodeId(), "dispatch.recovered");
                            }
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("report", report);
                        out.put("recoveredCount", Integer.valueOf(report.getRecoveredCount()));
                        out.put("requeuedCount", Integer.valueOf(report.getRequeuedCount()));
                        out.put("markedUnknownCount", Integer.valueOf(report.getMarkedUnknownCount()));
                        out.put("fencedLeaseIds", report.getFencedLeaseIds());
                        out.put("staleNodeIds", report.getStaleNodeIds());
                        out.put("recoveredExecutions", report.getRecoveredExecutions());
                        return new HarnessCenterSupport.MutationResult("recover:" + report.getRecoveredCount(), out);
                    }
                });
    }

    // ---- Uniform HTTP Exception Translation ----

    @ExceptionHandler(HarnessAuthorizationException.class)
    public ResponseEntity<Map<String, Object>> handleAuthorizationException(HarnessAuthorizationException ex) {
        String code = ex.getErrorCode() == null ? HarnessAuthorizationException.ERROR_FORBIDDEN : ex.getErrorCode();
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
        int status = isNotFoundCode(code) ? 404 : 400;
        return ResponseEntity.status(status).body(HarnessCenterSupport.errorBody(code, ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(HarnessCenterSupport.errorBody("INVALID_ARGUMENT", ex.getMessage()));
    }

    private static boolean isNotFoundCode(String code) {
        return IdentityPackageService.ERROR_AGENT_PACKAGE_NOT_FOUND.equals(code)
                || IdentityPackageService.ERROR_SQUAD_PACKAGE_NOT_FOUND.equals(code)
                || HarnessDispatchService.ERROR_TASK_NOT_FOUND.equals(code)
                || HarnessDispatchService.ERROR_EXECUTION_NOT_FOUND.equals(code)
                || HarnessDispatchService.ERROR_SUBMISSION_NOT_FOUND.equals(code)
                || JdbcNodeOnboardingStore.ERROR_NODE_NOT_FOUND.equals(code)
                || JdbcPeerInboxStore.ERROR_MESSAGE_NOT_FOUND.equals(code);
    }

    @SuppressWarnings("unchecked")
    private static AgentPackageManifest parseAgentManifest(Map<String, Object> body) {
        Object nested = body.get("manifest");
        Map<String, Object> src = nested instanceof Map ? (Map<String, Object>) nested : body;
        return AgentPackageManifest.builder()
                .schema(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(src.get("schema"))))
                .name(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(src.get("name"))))
                .id(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(src.get("id"))))
                .displayName(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(src.get("displayName"))))
                .role(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(src.get("role"))))
                .model(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(src.get("model"))))
                .systemPrompt(HarnessCenterSupport.asString(src.get("systemPrompt")))
                .description(HarnessCenterSupport.asString(src.get("description")))
                .scopeKey(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(src.get("scopeKey"))))
                .reviewEligible(HarnessCenterSupport.asBoolean(src.get("reviewEligible"), false))
                .capabilities(HarnessCenterSupport.asStringList(src.get("capabilities")))
                .requiredTags(HarnessCenterSupport.asStringList(src.get("requiredTags")))
                .allowedTools(HarnessCenterSupport.asStringList(src.get("allowedTools")))
                .metadata(HarnessCenterSupport.asObjectMap(src.get("metadata")))
                .build();
    }

    @SuppressWarnings("unchecked")
    private static SquadPackageManifest parseSquadManifest(Map<String, Object> body) {
        Object nested = body.get("manifest");
        Map<String, Object> src = nested instanceof Map ? (Map<String, Object>) nested : body;
        Object rawReviewPolicy = src.get("reviewPolicy");
        String reviewPolicy = rawReviewPolicy instanceof Map
                ? HarnessJson.toJson(rawReviewPolicy)
                : HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(rawReviewPolicy));
        int budget = src.containsKey("defaultLeaderTurnBudget")
                ? HarnessCenterSupport.asInt(src.get("defaultLeaderTurnBudget"), 0) : 4;
        return SquadPackageManifest.builder()
                .schema(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(src.get("schema"))))
                .name(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(src.get("name"))))
                .id(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(src.get("id"))))
                .displayName(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(src.get("displayName"))))
                .description(HarnessCenterSupport.asString(src.get("description")))
                .scopeKey(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(src.get("scopeKey"))))
                .leaderAgentId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(src.get("leaderAgentId"))))
                .memberAgentIds(HarnessCenterSupport.asStringList(src.get("memberAgentIds")))
                .requiredTags(HarnessCenterSupport.asStringList(src.get("requiredTags")))
                .defaultLeaderTurnBudget(budget)
                .reviewPolicy(reviewPolicy)
                .metadata(HarnessCenterSupport.asObjectMap(src.get("metadata")))
                .build();
    }

    private static List<String> splitCsvParams(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        for (String item : raw) {
            if (item == null) {
                continue;
            }
            for (String part : item.split(",")) {
                String trimmed = HarnessCenterSupport.trimToNull(part);
                if (trimmed != null) {
                    out.add(trimmed);
                }
            }
        }
        return out;
    }

    private static Long optionalLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return Long.valueOf(((Number) value).longValue());
        }
        String trimmed = HarnessCenterSupport.trimToNull(String.valueOf(value));
        if (trimmed == null) {
            return null;
        }
        try {
            return Long.valueOf(Long.parseLong(trimmed));
        } catch (NumberFormatException ex) {
            throw new HarnessValidationException("Invalid numeric field value: " + trimmed);
        }
    }
}
