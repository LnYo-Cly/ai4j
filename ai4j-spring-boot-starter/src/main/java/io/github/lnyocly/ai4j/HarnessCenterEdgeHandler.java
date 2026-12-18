package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.LeaseClaimRequest;
import io.github.lnyocly.ai4j.harness.LeaseHeartbeatResult;
import io.github.lnyocly.ai4j.harness.SteerRecord;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import org.springframework.http.ResponseEntity;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Handles Edge worker scheduling endpoints ({@code /edge/claim}, {@code /edge/heartbeat},
 * {@code /edge/outcome}) with minimum protocol version gating, fencing, and durable idempotency
 * on behalf of {@link HarnessCenterController}.
 */
final class HarnessCenterEdgeHandler {

    private final HarnessCenterSupport support;
    private final HarnessCenterDownlinkHandler downlinkHandler;
    private final HarnessCenterEdgeTelemetryHandler telemetryHandler;

    HarnessCenterEdgeHandler(HarnessCenterSupport support) {
        this(support, new HarnessCenterDownlinkHandler(support), new HarnessCenterEdgeTelemetryHandler(support));
    }

    HarnessCenterEdgeHandler(HarnessCenterSupport support,
                             HarnessCenterDownlinkHandler downlinkHandler,
                             HarnessCenterEdgeTelemetryHandler telemetryHandler) {
        this.support = support;
        this.downlinkHandler = downlinkHandler == null
                ? new HarnessCenterDownlinkHandler(support) : downlinkHandler;
        this.telemetryHandler = telemetryHandler == null
                ? new HarnessCenterEdgeTelemetryHandler(support) : telemetryHandler;
    }

    Map<String, Object> edgeClaim(String protocolVersionHeader,
                                  String authorization,
                                  String nodeIdHeader,
                                  String nodeTokenHeader,
                                  String tenantHeader,
                                  Map<String, Object> body) {
        support.requireEdgeProtocolVersion(protocolVersionHeader);
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);

        final String requestedNodeId = HarnessCenterSupport.firstNonBlank(
                nodeIdHeader, HarnessCenterSupport.asString(payload.get("nodeId")));
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);
        AuthPrincipal principal = support.authenticateEdgePrincipal(
                authorization, requestedNodeId, nodeTokenHeader, requestedTenant, false);

        try (AuthContext.Scope ignored = AuthContext.open(principal)) {
            String effectiveNodeId = HarnessCenterSupport.firstNonBlank(principal.getNodeId(), requestedNodeId);
            String targetTenant = HarnessCenterSupport.resolveTargetTenant(requestedTenant, principal);
            String requestedScope = HarnessCenterSupport.trimToNull(HarnessCenterSupport.firstNonBlank(
                    HarnessCenterSupport.asString(payload.get("scopeKey")),
                    HarnessCenterSupport.asString(payload.get("projectId"))));
            String requestedProject = HarnessProjectScopeGuard.normalizeProjectId(requestedScope);
            AuthorizationRequest.Builder claimAuth = AuthorizationRequest.builder()
                    .principal(principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.CLAIM_EXECUTION)
                    .resourceType("execution")
                    .targetNodeId(effectiveNodeId);
            if (requestedProject != null) {
                claimAuth.attribute("projectId", requestedProject);
            }
            support.authorizer.check(claimAuth.build());

            String workerId = HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(payload.get("workerId")),
                    effectiveNodeId == null ? principal.getPrincipalId() : "edge-worker:" + effectiveNodeId);
            List<String> tags = payload.containsKey("workerTags")
                    ? HarnessCenterSupport.asStringList(payload.get("workerTags"))
                    : HarnessCenterSupport.asStringList(payload.get("tags"));
            long leaseDuration = HarnessCenterSupport.asLong(
                    payload.get("leaseDurationMillis"), HarnessCenterSupport.DEFAULT_EDGE_LEASE_MILLIS);

            boolean needEvents = support.sseHub.hasEventConsumers(principal.getTenantId());
            long seqBefore = needEvents ? support.currentHeadSeq() : -1L;
            ExecutionRecord claimed = support.gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId(workerId)
                    .nodeId(effectiveNodeId)
                    .scopeKey(requestedScope)
                    .workerTags(tags)
                    .leaseDurationMillis(leaseDuration)
                    .build());
            if (claimed != null && needEvents) {
                support.publishNewTenantEvents(principal.getTenantId(), seqBefore);
            }

            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("claimed", Boolean.valueOf(claimed != null));
            out.put("execution", claimed);
            out.put("protocolVersion", Integer.valueOf(HarnessControlPlaneProtocol.CURRENT_EDGE_PROTOCOL_VERSION));
            return out;
        }
    }

    Map<String, Object> edgeHeartbeat(String protocolVersionHeader,
                                      String authorization,
                                      String nodeIdHeader,
                                      String nodeTokenHeader,
                                      String tenantHeader,
                                      Map<String, Object> body) {
        support.requireEdgeProtocolVersion(protocolVersionHeader);
        if (body == null) {
            throw new HarnessValidationException("heartbeat payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);

        final String requestedNodeId = HarnessCenterSupport.firstNonBlank(
                nodeIdHeader, HarnessCenterSupport.asString(body.get("nodeId")));
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        AuthPrincipal principal = support.authenticateEdgePrincipal(
                authorization, requestedNodeId, nodeTokenHeader, requestedTenant, true);

        try (AuthContext.Scope ignored = AuthContext.open(principal)) {
            String effectiveNodeId = HarnessCenterSupport.firstNonBlank(principal.getNodeId(), requestedNodeId);
            String targetTenant = HarnessCenterSupport.resolveTargetTenant(requestedTenant, principal);
            support.authorizer.check(AuthorizationRequest.builder()
                    .principal(principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.CLAIM_EXECUTION)
                    .resourceType("execution")
                    .resourceId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("executionId"))))
                    .targetNodeId(effectiveNodeId)
                    .build());

            String executionId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("executionId")));
            String leaseId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("leaseId")));
            long fencingToken = HarnessCenterSupport.asLong(body.get("fencingToken"), -1L);
            String workerId = HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("workerId")),
                    effectiveNodeId == null ? principal.getPrincipalId() : "edge-worker:" + effectiveNodeId);
            long leaseDuration = HarnessCenterSupport.asLong(
                    body.get("leaseDurationMillis"), HarnessCenterSupport.DEFAULT_EDGE_LEASE_MILLIS);

            // Lightweight single-SQL heartbeat renewal; expired/stale fencingToken throws EPOCH_FENCED (HTTP 409).
            LeaseHeartbeatResult result =
                    support.gateway.heartbeatLease(executionId, leaseId, fencingToken, workerId, leaseDuration);

            long serverTimeEpochMs = System.currentTimeMillis();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("leaseId", result.getLeaseId());
            out.put("executionId", result.getExecutionId());
            out.put("workerId", result.getWorkerId());
            out.put("fencingToken", Long.valueOf(result.getFencingToken()));
            out.put("expiresAtEpochMs", Long.valueOf(result.getExpiresAtEpochMs()));
            out.put("updatedAtEpochMs", Long.valueOf(result.getUpdatedAtEpochMs()));
            out.put("serverTimeEpochMs", Long.valueOf(serverTimeEpochMs));
            out.put("serverClockSource", "HUB_SERVER_CLOCK");

            ExecutionRecord execution = executionId == null ? null : support.gateway.getExecution(executionId);
            if (execution != null) {
                Map<String, Object> liveness = telemetryHandler.computeExecutionLiveness(
                        null, execution, serverTimeEpochMs, Long.valueOf(result.getExpiresAtEpochMs()));
                out.put("runningForMs", liveness.get("runningForMs"));
                out.put("idleForMs", liveness.get("idleForMs"));
                out.put("remainingMs", liveness.get("remainingMs"));
                out.put("status", liveness.get("status"));
            } else {
                out.put("limitMs", Long.valueOf(leaseDuration));
                out.put("runningForMs", Long.valueOf(0L));
                out.put("idleForMs", Long.valueOf(0L));
                out.put("remainingMs", Long.valueOf(Math.max(0L,
                        result.getExpiresAtEpochMs() - serverTimeEpochMs)));
            }

            // Downlink control delivery: cancel directives are queried independently so they are
            // never starved by a pending steer backlog.
            List<HarnessCenterCollaborationModels.EdgeCancelDirective> pendingCancels =
                    downlinkHandler.pendingCancelsForExecution(executionId);
            List<SteerRecord> pendingSteers = downlinkHandler.pendingSteersForExecution(executionId);
            out.put("pendingCancels", pendingCancels);
            out.put("pendingSteers", pendingSteers);
            out.put("cancelCount", Integer.valueOf(pendingCancels.size()));
            out.put("steerCount", Integer.valueOf(pendingSteers.size()));
            out.put("pendingCancel", pendingCancels.isEmpty() ? null : pendingCancels.get(0));
            out.put("protocolVersion", Integer.valueOf(HarnessControlPlaneProtocol.CURRENT_EDGE_PROTOCOL_VERSION));
            return out;
        }
    }

    ResponseEntity<Map<String, Object>> edgeOutcome(String protocolVersionHeader,
                                                    String idemHeader,
                                                    String authorization,
                                                    String nodeIdHeader,
                                                    String nodeTokenHeader,
                                                    String tenantHeader,
                                                    Map<String, Object> body) {
        support.requireEdgeProtocolVersion(protocolVersionHeader);
        if (body == null) {
            throw new HarnessValidationException("edge outcome payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);

        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final String requestedNodeId = HarnessCenterSupport.firstNonBlank(
                nodeIdHeader, HarnessCenterSupport.asString(body.get("nodeId")));
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        AuthPrincipal principal = support.authenticateEdgePrincipal(
                authorization, requestedNodeId, nodeTokenHeader, requestedTenant, true);

        final HarnessExecutionOutcome outcome = HarnessCenterSupport.parseExecutionOutcome(body);
        if (HarnessCenterSupport.trimToNull(outcome.getExecutionId()) == null) {
            throw new HarnessValidationException("executionId is required");
        }
        if (HarnessCenterSupport.trimToNull(outcome.getLeaseId()) == null || outcome.getFencingToken() <= 0L) {
            throw new HarnessValidationException(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED,
                    "leaseId and positive fencingToken are required to report edge execution outcome");
        }

        try (AuthContext.Scope ignored = AuthContext.open(principal)) {
            String effectiveNodeId = HarnessCenterSupport.firstNonBlank(principal.getNodeId(), requestedNodeId);
            String targetTenant = HarnessCenterSupport.resolveTargetTenant(requestedTenant, principal);
            support.authorizer.check(AuthorizationRequest.builder()
                    .principal(principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.REPORT_EXECUTION_OUTCOME)
                    .resourceType("execution")
                    .resourceId(outcome.getExecutionId())
                    .targetNodeId(effectiveNodeId)
                    .build());

            // Durable idempotency check BEFORE lease verification so post-commit replays across
            // center restarts return 200 OK instead of false EPOCH_FENCED or duplicate events.
            boolean needEvents = support.sseHub.hasEventConsumers(principal.getTenantId());
            HarnessCenterIdempotencyStore.FindWithHeadSeqResult lookup =
                    support.idempotencyStore.findWithHeadSeq(
                            principal.getTenantId(), "edge:outcome", idempotencyKey, needEvents);
            if (lookup.receipt != null) {
                if (lookup.receipt.getTargetId() != null && !outcome.getExecutionId().equals(lookup.receipt.getTargetId())) {
                    throw new HarnessConflictException(
                            HarnessControlPlaneProtocol.ERROR_IDEMPOTENCY_KEY_CONFLICT,
                            "Idempotency-Key already bound to execution " + lookup.receipt.getTargetId());
                }
                Map<String, Object> replay = HarnessCenterIdempotencyStore.decodeMapResponse(lookup.receipt);
                replay.put("idempotentReplay", Boolean.TRUE);
                return ResponseEntity.status(lookup.receipt.getStatusCode()).body(replay);
            }

            ExecutionRecord updated = support.gateway.persistExecutionOutcome(outcome);
            Map<String, Object> response = new LinkedHashMap<String, Object>();
            response.put("execution", updated);
            response.put("idempotentReplay", Boolean.FALSE);
            support.idempotencyStore.save(principal.getTenantId(), "edge:outcome", idempotencyKey,
                    updated.getExecutionId(), 200, response);
            if (needEvents) {
                support.publishNewTenantEvents(principal.getTenantId(), lookup.headSeq);
            }
            return ResponseEntity.ok(response);
        }
    }
}
