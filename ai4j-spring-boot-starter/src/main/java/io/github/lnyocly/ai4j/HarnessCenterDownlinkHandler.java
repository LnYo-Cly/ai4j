package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.SteerRecord;
import io.github.lnyocly.ai4j.harness.SteerStatus;
import io.github.lnyocly.ai4j.harness.WaitRecord;
import io.github.lnyocly.ai4j.harness.WaitStatus;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Hub downlink control handler: independent priority {@code cancel} channel and pending
 * {@code steer}/{@code cancel} delivery pull with anti-starvation ordering.
 */
final class HarnessCenterDownlinkHandler {

    private static final int DEFAULT_STEER_LIMIT = 20;
    private static final int MAX_CONTROL_LIMIT = 200;

    private final HarnessCenterSupport support;

    HarnessCenterDownlinkHandler(HarnessCenterSupport support) {
        this.support = support;
    }

    // ---- Cancel Execution (independent priority channel) ----

    ResponseEntity<Map<String, Object>> cancelExecution(String authorization,
                                                        String idemHeader,
                                                        String tenantHeader,
                                                        final String executionId,
                                                        Map<String, Object> body) {
        final Map<String, Object> payload = HarnessCenterProtocolSupport.safeBody(body);
        ZeroCredentialGuard.validatePayload(payload);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(payload.get("idempotencyKey")));
        final String expectedTaskId = HarnessCenterSupport.trimToNull(
                HarnessCenterSupport.asString(payload.get("expectedTaskId")));
        final long expectedVersion = HarnessCenterSupport.asLong(payload.get("expectedVersion"), -1L);
        final String reason = HarnessCenterProtocolSupport.firstString(payload, "reason", "message");
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader),
                AuthAction.STEER_EXECUTION, "execution", executionId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveExecutionProjectId(support.gateway, executionId);
                    }
                },
                "executions:cancel:" + executionId, idempotencyKey,
                new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        final String actorKey = HarnessCenterProtocolSupport.actorKey(support.gateway, principal);
                        final long now = System.currentTimeMillis();
                        final String cancelId = "cancel_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                        final HarnessCenterCollaborationModels.EdgeCancelDirective[] directiveRef =
                                new HarnessCenterCollaborationModels.EdgeCancelDirective[1];
                        final ExecutionRecord[] executionRef = new ExecutionRecord[1];
                        support.gateway.incrementalStore().inWriteTransaction(
                                new HarnessIncrementalStore.WriteTransactionAction<Void>() {
                                    @Override
                                    public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                                        HarnessEntityRecord row = ctx.getEntity(
                                                HarnessEntityIndex.TYPE_EXECUTION, executionId);
                                        ExecutionRecord execution = row == null ? null
                                                : row.decode(ExecutionRecord.class);
                                        if (execution == null) {
                                            throw new HarnessValidationException(
                                                    HarnessCenterProtocolSupport.ERROR_EXECUTION_NOT_FOUND,
                                                    "execution not found: " + executionId);
                                        }
                                        if (expectedTaskId != null
                                                && !expectedTaskId.equals(HarnessSupport.trimToNull(execution.getTaskId()))) {
                                            throw new HarnessConflictException(
                                                    "cancel expectedTaskId mismatch: expected " + expectedTaskId
                                                            + " but execution taskId is " + execution.getTaskId());
                                        }
                                        if (expectedVersion >= 0L && execution.getVersion() != expectedVersion) {
                                            throw new HarnessConflictException(
                                                    "cancel expectedVersion mismatch for execution " + executionId
                                                            + ": expected " + expectedVersion
                                                            + " but was " + execution.getVersion());
                                        }
                                        ExecutionStatus status = execution.getStatus();
                                        if (status == ExecutionStatus.SUCCEEDED
                                                || status == ExecutionStatus.FAILED
                                                || status == ExecutionStatus.CANCELLED) {
                                            throw new HarnessConflictException(
                                                    HarnessCenterProtocolSupport.ERROR_EXECUTION_ALREADY_TERMINAL,
                                                    "execution is already terminal: " + executionId + " (" + status + ")");
                                        }
                                        String effectiveReason = reason != null
                                                ? reason : "execution cancelled by Hub request";
                                        boolean direct = status == ExecutionStatus.READY
                                                || status == ExecutionStatus.WAITING;
                                        String nodeId = HarnessSupport.trimToNull(execution.getAssignedNodeId());
                                        if (nodeId == null) {
                                            nodeId = HarnessSupport.trimToNull(execution.getTargetNodeId());
                                        }
                                        HarnessCenterCollaborationModels.EdgeCancelDirective directive =
                                                HarnessCenterCollaborationModels.EdgeCancelDirective.builder()
                                                        .cancelId(cancelId)
                                                        .executionId(executionId)
                                                        .taskId(execution.getTaskId())
                                                        .scopeKey(execution.getScopeKey())
                                                        .nodeId(nodeId)
                                                        .reason(effectiveReason)
                                                        .status(direct
                                                                ? HarnessCenterProtocolSupport.STATUS_APPLIED
                                                                : HarnessCenterProtocolSupport.STATUS_PENDING)
                                                        .source(direct ? "HUB_DIRECT" : "HUB_PRIORITY_CHANNEL")
                                                        .requestedBy(actorKey)
                                                        .createdAtEpochMs(now)
                                                        .ackedAtEpochMs(direct ? now : 0L)
                                                        .ackStatus(direct
                                                                ? HarnessCenterProtocolSupport.STATUS_APPLIED : null)
                                                        .ackReason(direct ? effectiveReason : null)
                                                        .ackActor(direct ? actorKey : null)
                                                        .build();
                                        if (direct) {
                                            cancelOpenWaits(ctx, execution, effectiveReason, actorKey, now);
                                            ctx.releaseReadyLeasesForExecution(executionId, now);
                                            long expectedVer = row.getEntityVersion();
                                            long nextVer = Math.max(Math.max(1L, execution.getVersion()) + 1L,
                                                    expectedVer + 1L);
                                            execution.setStatus(ExecutionStatus.CANCELLED);
                                            execution.setError(effectiveReason);
                                            execution.setWaitId(null);
                                            execution.setOperationId(null);
                                            execution.setFinishedAtEpochMs(now);
                                            execution.setUpdatedAtEpochMs(now);
                                            execution.setVersion(nextVer);
                                            HarnessEntityRecord updatedExec = HarnessEntityIndex.fromExecution(
                                                    ctx.getTenantId(), ctx.getHarnessId(), execution);
                                            updatedExec.setEntityVersion(nextVer);
                                            ctx.updateEntityOptimistic(updatedExec, expectedVer);
                                            appendExecutionEvent(ctx, "execution.cancelled", execution,
                                                    nextVer, actorKey, effectiveReason);
                                        }
                                        HarnessEntityRecord cancelEntity = HarnessCenterProtocolSupport.extensionEntity(
                                                ctx, HarnessCenterProtocolSupport.ENTITY_EDGE_CANCEL, cancelId, 1L,
                                                execution.getScopeKey(), execution.getTaskId(), executionId,
                                                nodeId, directive.getStatus(), now, directive);
                                        ctx.insertEntity(cancelEntity);
                                        appendCancelEvent(ctx, directive, cancelEntity, actorKey, now);
                                        directiveRef[0] = directive;
                                        executionRef[0] = execution;
                                        return null;
                                    }
                                });
                        HarnessCenterCollaborationModels.EdgeCancelDirective directive = directiveRef[0];
                        ExecutionRecord execution = executionRef[0];
                        if (HarnessCenterProtocolSupport.STATUS_PENDING.equals(directive.getStatus())) {
                            support.publishWakeSafely(principal.getTenantId(), executionId,
                                    execution.getScopeKey(), directive.getNodeId(), "execution.cancel_requested");
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("cancelId", cancelId);
                        out.put("cancel", directive);
                        out.put("execution", execution);
                        out.put("direct", Boolean.valueOf(
                                HarnessCenterProtocolSupport.STATUS_APPLIED.equals(directive.getStatus())));
                        return new HarnessCenterSupport.MutationResult(cancelId, out);
                    }
                });
    }

    private static void cancelOpenWaits(HarnessIncrementalStore.WriteContext ctx,
                                        ExecutionRecord execution,
                                        String reason,
                                        String actorKey,
                                        long now) {
        for (HarnessEntityRecord waitRow : ctx.listEntitiesByExecution(
                HarnessEntityIndex.TYPE_WAIT, execution.getExecutionId())) {
            WaitRecord wait = waitRow == null ? null : waitRow.decode(WaitRecord.class);
            if (wait == null || wait.getStatus() != WaitStatus.OPEN) {
                continue;
            }
            wait.setStatus(WaitStatus.CANCELLED);
            wait.setResolvedAtEpochMs(now);
            Map<String, Object> waitPayload = wait.getPayload() == null
                    ? new LinkedHashMap<String, Object>() : wait.getPayload();
            waitPayload.put("cancellationReason", reason);
            wait.setPayload(waitPayload);
            HarnessEntityRecord updated = waitRow.toBuilder()
                    .entityVersion(waitRow.getEntityVersion() + 1L)
                    .status(WaitStatus.CANCELLED.name())
                    .updatedAtEpochMs(now)
                    .payloadJson(HarnessJson.toJson(wait))
                    .build();
            ctx.updateEntityOptimistic(updated, waitRow.getEntityVersion());
            ctx.appendEvent("wait.cancelled", HarnessEntityIndex.TYPE_WAIT,
                    wait.getWaitId(), updated.getEntityVersion(), actorKey,
                    HarnessSupport.mapOf("taskId", wait.getTaskId(),
                            "executionId", wait.getExecutionId(),
                            "reason", reason),
                    updated.getPayloadJson(), null);
        }
    }

    private static void appendExecutionEvent(HarnessIncrementalStore.WriteContext ctx,
                                             String eventType,
                                             ExecutionRecord execution,
                                             long version,
                                             String actorKey,
                                             String reason) {
        ctx.appendEvent(eventType, HarnessEntityIndex.TYPE_EXECUTION,
                execution.getExecutionId(), version, actorKey,
                HarnessSupport.mapOf("taskId", execution.getTaskId(),
                        "scopeKey", execution.getScopeKey(),
                        "projectId", HarnessProjectScopeGuard.normalizeProjectId(execution.getScopeKey()),
                        "reason", reason),
                HarnessJson.toJson(execution), null);
    }

    private static void appendCancelEvent(HarnessIncrementalStore.WriteContext ctx,
                                          HarnessCenterCollaborationModels.EdgeCancelDirective directive,
                                          HarnessEntityRecord entity,
                                          String actorKey,
                                          long now) {
        ctx.appendEvent(HarnessCenterProtocolSupport.STATUS_PENDING.equals(directive.getStatus())
                        ? "edge.cancel_requested" : "edge.cancel_applied_direct",
                HarnessCenterProtocolSupport.ENTITY_EDGE_CANCEL, directive.getCancelId(), 1L, actorKey,
                HarnessSupport.mapOf("executionId", directive.getExecutionId(),
                        "taskId", directive.getTaskId(),
                        "scopeKey", directive.getScopeKey(),
                        "projectId", HarnessProjectScopeGuard.normalizeProjectId(directive.getScopeKey()),
                        "nodeId", directive.getNodeId(),
                        "status", directive.getStatus(),
                        "priority", Integer.valueOf(0),
                        "reason", directive.getReason(),
                        "serverTimeEpochMs", Long.valueOf(now)),
                entity.getPayloadJson(), null);
    }

    // ---- Edge Control Pull (cancel channel queried independently, never starved) ----

    Map<String, Object> pullControl(String protocolVersionHeader,
                                    String authorization,
                                    String nodeIdHeader,
                                    String nodeTokenHeader,
                                    String tenantHeader,
                                    Map<String, Object> body) {
        support.requireEdgeProtocolVersion(protocolVersionHeader);
        final Map<String, Object> payload = HarnessCenterProtocolSupport.safeBody(body);
        ZeroCredentialGuard.validatePayload(payload);
        final String requestedNodeId = HarnessCenterSupport.firstNonBlank(
                nodeIdHeader, HarnessCenterSupport.asString(payload.get("nodeId")));
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);
        AuthPrincipal principal = support.authenticateEdgePrincipal(
                authorization, requestedNodeId, nodeTokenHeader, requestedTenant, true);
        try (AuthContext.Scope ignored = AuthContext.open(principal)) {
            String effectiveNodeId = HarnessCenterSupport.firstNonBlank(principal.getNodeId(), requestedNodeId);
            String targetTenant = HarnessCenterSupport.resolveTargetTenant(requestedTenant, principal);
            final String requestedExecutionId = HarnessCenterSupport.trimToNull(
                    HarnessCenterSupport.asString(payload.get("executionId")));
            String projectId = null;
            if (requestedExecutionId != null) {
                ExecutionRecord execution = support.gateway.getExecution(requestedExecutionId);
                if (execution == null) {
                    throw new HarnessValidationException(
                            HarnessCenterProtocolSupport.ERROR_EXECUTION_NOT_FOUND,
                            "execution not found: " + requestedExecutionId);
                }
                assertNodeMayAccessExecution(principal, effectiveNodeId, execution);
                projectId = HarnessProjectScopeGuard.normalizeProjectId(execution.getScopeKey());
            } else {
                projectId = HarnessProjectScopeGuard.normalizeProjectId(
                        HarnessCenterProtocolSupport.firstString(payload, "projectId", "scopeKey", "scope"));
            }
            AuthorizationRequest.Builder authBuilder = AuthorizationRequest.builder()
                    .principal(principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.READ_LEDGER)
                    .resourceType("edge_control")
                    .resourceId(requestedExecutionId)
                    .targetNodeId(effectiveNodeId);
            if (projectId != null) {
                authBuilder.attribute("projectId", projectId);
            }
            support.authorizer.check(authBuilder.build());

            int steerLimit = clampControlLimit(payload.get("steerLimit") != null
                    ? payload.get("steerLimit") : payload.get("limit"), DEFAULT_STEER_LIMIT);
            int cancelLimit = clampControlLimit(payload.get("cancelLimit"), DEFAULT_STEER_LIMIT);

            List<HarnessCenterCollaborationModels.EdgeCancelDirective> pendingCancels =
                    new ArrayList<HarnessCenterCollaborationModels.EdgeCancelDirective>();
            List<SteerRecord> pendingSteers = new ArrayList<SteerRecord>();
            if (requestedExecutionId != null) {
                pendingCancels.addAll(pendingCancelsForExecution(requestedExecutionId));
                pendingSteers.addAll(pendingSteersForExecution(requestedExecutionId));
            } else if (effectiveNodeId != null) {
                List<ExecutionRecord> nodeExecutions = listNodeExecutions(effectiveNodeId);
                for (ExecutionRecord execution : nodeExecutions) {
                    pendingCancels.addAll(pendingCancelsForExecution(execution.getExecutionId()));
                    pendingSteers.addAll(pendingSteersForExecution(execution.getExecutionId()));
                }
                addNodeAddressedCancels(effectiveNodeId, pendingCancels);
            } else {
                throw new HarnessValidationException(
                        "executionId is required when no node identity is present");
            }
            sortCancels(pendingCancels);
            sortSteers(pendingSteers);
            int totalCancels = pendingCancels.size();
            int totalSteers = pendingSteers.size();
            List<HarnessCenterCollaborationModels.EdgeCancelDirective> limitedCancels =
                    new ArrayList<HarnessCenterCollaborationModels.EdgeCancelDirective>(
                            pendingCancels.subList(0, Math.min(cancelLimit, pendingCancels.size())));
            List<SteerRecord> limitedSteers = new ArrayList<SteerRecord>(
                    pendingSteers.subList(0, Math.min(steerLimit, pendingSteers.size())));

            List<Map<String, Object>> cancelViews = new ArrayList<Map<String, Object>>();
            for (HarnessCenterCollaborationModels.EdgeCancelDirective cancel : limitedCancels) {
                cancelViews.add(cancelView(cancel));
            }
            List<Map<String, Object>> steerViews = new ArrayList<Map<String, Object>>();
            for (SteerRecord steer : limitedSteers) {
                steerViews.add(steerView(steer));
            }
            List<Map<String, Object>> directives = new ArrayList<Map<String, Object>>();
            for (Map<String, Object> cancelView : cancelViews) {
                Map<String, Object> unified = new LinkedHashMap<String, Object>(cancelView);
                unified.put("directiveId", cancelView.get("cancelId"));
                unified.put("kind", "CANCEL");
                unified.put("priority", Integer.valueOf(0));
                directives.add(unified);
            }
            for (Map<String, Object> steerView : steerViews) {
                Map<String, Object> unified = new LinkedHashMap<String, Object>(steerView);
                unified.put("directiveId", steerView.get("steerId"));
                unified.put("kind", "STEER");
                unified.put("priority", Integer.valueOf(10));
                directives.add(unified);
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("cancellations", cancelViews);
            out.put("steers", steerViews);
            out.put("directives", directives);
            out.put("cancelCount", Integer.valueOf(totalCancels));
            out.put("steerCount", Integer.valueOf(totalSteers));
            out.put("returnedCancelCount", Integer.valueOf(cancelViews.size()));
            out.put("returnedSteerCount", Integer.valueOf(steerViews.size()));
            out.put("cancelStarved", Boolean.FALSE);
            out.put("serverTimeEpochMs", Long.valueOf(System.currentTimeMillis()));
            out.put("protocolVersion", Integer.valueOf(
                    HarnessControlPlaneProtocol.CURRENT_EDGE_PROTOCOL_VERSION));
            return out;
        }
    }

    private static Map<String, Object> cancelView(HarnessCenterCollaborationModels.EdgeCancelDirective cancel) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("cancelId", cancel.getCancelId());
        map.put("executionId", cancel.getExecutionId());
        map.put("taskId", cancel.getTaskId());
        map.put("scopeKey", cancel.getScopeKey());
        map.put("nodeId", cancel.getNodeId());
        map.put("reason", cancel.getReason());
        map.put("status", cancel.getStatus());
        map.put("source", cancel.getSource());
        map.put("requestedBy", cancel.getRequestedBy());
        map.put("createdAtEpochMs", Long.valueOf(cancel.getCreatedAtEpochMs()));
        map.put("ackedAtEpochMs", Long.valueOf(cancel.getAckedAtEpochMs()));
        map.put("ackStatus", cancel.getAckStatus());
        map.put("ackReason", cancel.getAckReason());
        map.put("ackActor", cancel.getAckActor());
        return map;
    }

    private static Map<String, Object> steerView(SteerRecord steer) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("steerId", steer.getSteerId());
        map.put("executionId", steer.getExecutionId());
        map.put("taskId", steer.getTaskId());
        map.put("scopeKey", steer.getScopeKey());
        map.put("instructions", steer.getInstructions());
        map.put("status", steer.getStatus() == null ? null : steer.getStatus().name());
        map.put("createdAtEpochMs", Long.valueOf(steer.getCreatedAtEpochMs()));
        return map;
    }

    // ---- Pending Directive Queries (reused by heartbeat liveness delivery) ----

    List<HarnessCenterCollaborationModels.EdgeCancelDirective> pendingCancelsForExecution(String executionId) {
        List<HarnessCenterCollaborationModels.EdgeCancelDirective> out =
                new ArrayList<HarnessCenterCollaborationModels.EdgeCancelDirective>();
        if (HarnessCenterSupport.trimToNull(executionId) == null) {
            return out;
        }
        List<HarnessEntityRecord> rows = support.gateway.incrementalStore()
                .listEntitiesByExecution(HarnessCenterProtocolSupport.ENTITY_EDGE_CANCEL, executionId);
        for (HarnessEntityRecord row : rows) {
            HarnessCenterCollaborationModels.EdgeCancelDirective directive =
                    HarnessCenterProtocolSupport.decode(row,
                            HarnessCenterCollaborationModels.EdgeCancelDirective.class);
            if (directive != null
                    && executionId.equals(directive.getExecutionId())
                    && HarnessCenterProtocolSupport.STATUS_PENDING.equals(directive.getStatus())) {
                out.add(directive);
            }
        }
        sortCancels(out);
        return out;
    }

    private void addNodeAddressedCancels(String nodeId,
                                         List<HarnessCenterCollaborationModels.EdgeCancelDirective> target) {
        List<HarnessEntityRecord> rows = support.gateway.incrementalStore().listEntitiesByType(
                HarnessCenterProtocolSupport.ENTITY_EDGE_CANCEL, null,
                HarnessCenterProtocolSupport.STATUS_PENDING);
        for (HarnessEntityRecord row : rows) {
            HarnessCenterCollaborationModels.EdgeCancelDirective directive =
                    HarnessCenterProtocolSupport.decode(row,
                            HarnessCenterCollaborationModels.EdgeCancelDirective.class);
            if (directive == null || !nodeId.equals(directive.getNodeId())) {
                continue;
            }
            boolean duplicate = false;
            for (HarnessCenterCollaborationModels.EdgeCancelDirective existing : target) {
                if (existing.getCancelId() != null
                        && existing.getCancelId().equals(directive.getCancelId())) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) {
                target.add(directive);
            }
        }
    }

    List<SteerRecord> pendingSteersForExecution(String executionId) {
        List<SteerRecord> out = new ArrayList<SteerRecord>();
        if (HarnessCenterSupport.trimToNull(executionId) == null) {
            return out;
        }
        for (SteerRecord steer : support.gateway.listSteers(executionId)) {
            if (steer != null && executionId.equals(steer.getExecutionId())
                    && steer.getStatus() == SteerStatus.PENDING) {
                out.add(steer);
            }
        }
        sortSteers(out);
        return out;
    }

    private List<ExecutionRecord> listNodeExecutions(String nodeId) {
        List<ExecutionRecord> out = new ArrayList<ExecutionRecord>();
        List<HarnessEntityRecord> rows = support.gateway.incrementalStore().listEntitiesByType(
                HarnessEntityIndex.TYPE_EXECUTION, null, null);
        for (HarnessEntityRecord row : rows) {
            ExecutionRecord execution = row == null ? null : row.decode(ExecutionRecord.class);
            if (execution != null && belongsToNode(execution, nodeId)) {
                out.add(execution);
            }
        }
        return out;
    }

    void assertNodeMayAccessExecution(AuthPrincipal principal,
                                      String effectiveNodeId,
                                      ExecutionRecord execution) {
        if (principal == null || !principal.isWorkerNode()) {
            return;
        }
        if (effectiveNodeId == null || !belongsToNode(execution, effectiveNodeId)) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "execution '" + execution.getExecutionId()
                            + "' is not assigned to node '" + effectiveNodeId + "'");
        }
    }

    static boolean belongsToNode(ExecutionRecord execution, String nodeId) {
        if (execution == null || HarnessCenterSupport.trimToNull(nodeId) == null) {
            return false;
        }
        String id = nodeId.trim();
        if (id.equals(HarnessSupport.trimToNull(execution.getAssignedNodeId()))) {
            return true;
        }
        String workerId = HarnessSupport.trimToNull(execution.getWorkerId());
        if (workerId == null) {
            return false;
        }
        return workerId.equals(id)
                || workerId.startsWith(id + ":")
                || workerId.equals("edge-worker:" + id)
                || workerId.startsWith("edge-worker:" + id + ":")
                || workerId.equals("fleet-node:" + id)
                || workerId.equals("fleet-worker:" + id)
                || workerId.startsWith("fleet-worker:" + id + ":");
    }

    private static void sortCancels(List<HarnessCenterCollaborationModels.EdgeCancelDirective> list) {
        Collections.sort(list, new Comparator<HarnessCenterCollaborationModels.EdgeCancelDirective>() {
            @Override
            public int compare(HarnessCenterCollaborationModels.EdgeCancelDirective left,
                               HarnessCenterCollaborationModels.EdgeCancelDirective right) {
                return Long.compare(left.getCreatedAtEpochMs(), right.getCreatedAtEpochMs());
            }
        });
    }

    private static void sortSteers(List<SteerRecord> list) {
        Collections.sort(list, new Comparator<SteerRecord>() {
            @Override
            public int compare(SteerRecord left, SteerRecord right) {
                return Long.compare(left.getCreatedAtEpochMs(), right.getCreatedAtEpochMs());
            }
        });
    }

    private static int clampControlLimit(Object raw, int defaultValue) {
        int requested = HarnessCenterSupport.asInt(raw, defaultValue);
        if (requested <= 0) {
            requested = defaultValue;
        }
        return Math.min(requested, MAX_CONTROL_LIMIT);
    }
}

