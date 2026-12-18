package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.SteerRecord;
import io.github.lnyocly.ai4j.harness.SteerStatus;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Durable idempotent ACK receipt handler for Hub downlink {@code steer} and {@code cancel}
 * directives, enforcing applied/rejected conflict detection and terminal idempotency.
 */
final class HarnessCenterControlAckHandler {

    private final HarnessCenterSupport support;

    HarnessCenterControlAckHandler(HarnessCenterSupport support) {
        this.support = support;
    }

    ResponseEntity<Map<String, Object>> ackControl(String protocolVersionHeader,
                                                   String idemHeader,
                                                   String authorization,
                                                   String nodeIdHeader,
                                                   String nodeTokenHeader,
                                                   String tenantHeader,
                                                   Map<String, Object> body) {
        support.requireEdgeProtocolVersion(protocolVersionHeader);
        if (body == null) {
            throw new HarnessValidationException("control ack payload is required");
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
        try (AuthContext.Scope ignored = AuthContext.open(principal)) {
            String effectiveNodeId = HarnessCenterSupport.firstNonBlank(principal.getNodeId(), requestedNodeId);
            String targetTenant = HarnessCenterSupport.resolveTargetTenant(requestedTenant, principal);
            final String directiveId = HarnessCenterProtocolSupport.firstString(
                    body, "directiveId", "steerId", "cancelId", "id");
            if (directiveId == null) {
                throw new HarnessValidationException("directiveId is required for control ack");
            }
            final String ackStatus = normalizeAckStatus(
                    HarnessCenterProtocolSupport.firstString(body, "status", "ackStatus", "result"));
            final String reason = HarnessCenterProtocolSupport.firstString(body, "reason", "message");
            final int step = HarnessCenterSupport.asInt(body.get("step"), 0);
            final String bodyExecutionId = HarnessCenterSupport.trimToNull(
                    HarnessCenterSupport.asString(body.get("executionId")));
            final HarnessEntityRecord preRow = findDirectiveEntity(directiveId);
            if (preRow == null) {
                throw new HarnessValidationException(
                        HarnessCenterProtocolSupport.ERROR_DIRECTIVE_NOT_FOUND,
                        "control directive not found: " + directiveId);
            }
            String executionId = resolveDirectiveExecutionId(preRow);
            if (executionId != null) {
                ExecutionRecord execution = support.gateway.getExecution(executionId);
                if (execution != null) {
                    assertNodeMayAccessExecution(principal, effectiveNodeId, execution);
                }
            }
            String projectId = executionId == null ? null
                    : HarnessProjectScopeGuard.resolveExecutionProjectId(support.gateway, executionId);
            AuthorizationRequest.Builder authBuilder = AuthorizationRequest.builder()
                    .principal(principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.REPORT_EXECUTION_OUTCOME)
                    .resourceType("edge_control")
                    .resourceId(directiveId)
                    .targetNodeId(effectiveNodeId);
            if (projectId != null) {
                authBuilder.attribute("projectId", projectId);
            }
            support.authorizer.check(authBuilder.build());

            return HarnessCenterProtocolSupport.idempotentWrite(support, principal,
                    "edge:control:ack", idempotencyKey, directiveId,
                    new HarnessCenterSupport.IdempotentAction() {
                        @Override
                        public HarnessCenterSupport.MutationResult run(AuthPrincipal actorPrincipal) {
                            final String actorKey = HarnessCenterProtocolSupport.actorKey(
                                    support.gateway, actorPrincipal);
                            final long now = System.currentTimeMillis();
                            final Map<String, Object> out = new LinkedHashMap<String, Object>();
                            support.gateway.incrementalStore().inWriteTransaction(
                                    new HarnessIncrementalStore.WriteTransactionAction<Void>() {
                                        @Override
                                        public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                                            HarnessEntityRecord cancelRow = ctx.getEntity(
                                                    HarnessCenterProtocolSupport.ENTITY_EDGE_CANCEL, directiveId);
                                            if (cancelRow != null) {
                                                ackCancel(ctx, cancelRow, ackStatus, reason, step,
                                                        actorKey, now, bodyExecutionId, out);
                                                return null;
                                            }
                                            HarnessEntityRecord steerRow = ctx.getEntity(
                                                    HarnessEntityIndex.TYPE_STEER, directiveId);
                                            if (steerRow != null) {
                                                ackSteer(ctx, steerRow, ackStatus, reason, step,
                                                        actorKey, now, bodyExecutionId, out);
                                                return null;
                                            }
                                            throw new HarnessValidationException(
                                                    HarnessCenterProtocolSupport.ERROR_DIRECTIVE_NOT_FOUND,
                                                    "control directive not found: " + directiveId);
                                        }
                                    });
                            return new HarnessCenterSupport.MutationResult(directiveId, out);
                        }
                    });
        }
    }

    private void ackCancel(HarnessIncrementalStore.WriteContext ctx,
                           HarnessEntityRecord row,
                           String ackStatus,
                           String reason,
                           int step,
                           String actorKey,
                           long now,
                           String bodyExecutionId,
                           Map<String, Object> out) {
        HarnessCenterCollaborationModels.EdgeCancelDirective directive =
                HarnessCenterProtocolSupport.decode(row,
                        HarnessCenterCollaborationModels.EdgeCancelDirective.class);
        if (directive == null) {
            throw new HarnessValidationException(
                    HarnessCenterProtocolSupport.ERROR_DIRECTIVE_NOT_FOUND,
                    "cancel directive not found: " + row.getEntityId());
        }
        if (bodyExecutionId != null && !bodyExecutionId.equals(directive.getExecutionId())) {
            throw new HarnessConflictException("executionId does not match cancel directive "
                    + directive.getCancelId());
        }
        String currentAck = directive.getAckStatus();
        if (currentAck == null && HarnessCenterProtocolSupport.STATUS_APPLIED.equals(directive.getStatus())) {
            currentAck = HarnessCenterProtocolSupport.STATUS_APPLIED;
        }
        if (currentAck != null && !HarnessCenterProtocolSupport.STATUS_PENDING.equals(currentAck)) {
            if (!currentAck.equals(ackStatus)) {
                throw new HarnessConflictException(
                        HarnessCenterProtocolSupport.ERROR_CONTROL_ACK_CONFLICT,
                        "cancel directive " + directive.getCancelId()
                                + " already acknowledged as " + currentAck);
            }
            out.putAll(ackReceipt("CANCEL", directive.getCancelId(), directive.getExecutionId(),
                    directive.getTaskId(), ackStatus, reason, step, directive.getAckedAtEpochMs(),
                    actorKey, true));
            return;
        }
        directive.setStatus(ackStatus);
        directive.setAckStatus(ackStatus);
        directive.setAckReason(reason);
        directive.setAckActor(actorKey);
        directive.setAckedAtEpochMs(now);
        directive.setAckStep(step);
        HarnessEntityRecord updated = row.toBuilder()
                .entityVersion(row.getEntityVersion() + 1L)
                .status(ackStatus)
                .updatedAtEpochMs(now)
                .payloadJson(HarnessJson.toJson(directive))
                .build();
        ctx.updateEntityOptimistic(updated, row.getEntityVersion());
        if (HarnessCenterProtocolSupport.STATUS_APPLIED.equals(ackStatus)) {
            cancelPendingSteers(ctx, directive.getExecutionId(), actorKey, now);
        }
        ctx.appendEvent("edge.control_acked", HarnessCenterProtocolSupport.ENTITY_EDGE_CANCEL,
                directive.getCancelId(), updated.getEntityVersion(), actorKey,
                HarnessSupport.mapOf("directiveId", directive.getCancelId(),
                        "kind", "CANCEL",
                        "executionId", directive.getExecutionId(),
                        "taskId", directive.getTaskId(),
                        "scopeKey", directive.getScopeKey(),
                        "projectId", HarnessProjectScopeGuard.normalizeProjectId(directive.getScopeKey()),
                        "status", ackStatus,
                        "reason", reason,
                        "step", Integer.valueOf(step)),
                updated.getPayloadJson(), null);
        out.putAll(ackReceipt("CANCEL", directive.getCancelId(), directive.getExecutionId(),
                directive.getTaskId(), ackStatus, reason, step, now, actorKey, false));
    }

    private void cancelPendingSteers(HarnessIncrementalStore.WriteContext ctx,
                                     String executionId,
                                     String actorKey,
                                     long now) {
        if (executionId == null) {
            return;
        }
        for (HarnessEntityRecord row : ctx.listEntitiesByExecution(
                HarnessEntityIndex.TYPE_STEER, executionId)) {
            SteerRecord steer = row == null ? null : row.decode(SteerRecord.class);
            if (steer == null || steer.getStatus() != SteerStatus.PENDING) {
                continue;
            }
            steer.setStatus(SteerStatus.CANCELLED);
            HarnessEntityRecord updated = row.toBuilder()
                    .entityVersion(row.getEntityVersion() + 1L)
                    .status(SteerStatus.CANCELLED.name())
                    .updatedAtEpochMs(now)
                    .payloadJson(HarnessJson.toJson(steer))
                    .build();
            ctx.updateEntityOptimistic(updated, row.getEntityVersion());
            ctx.appendEvent("steer.cancelled", HarnessEntityIndex.TYPE_STEER, steer.getSteerId(),
                    updated.getEntityVersion(), actorKey,
                    HarnessSupport.mapOf("executionId", executionId,
                            "reason", "cancel acknowledged"),
                            updated.getPayloadJson(), null);
        }
    }

    private void ackSteer(HarnessIncrementalStore.WriteContext ctx,
                          HarnessEntityRecord row,
                          String ackStatus,
                          String reason,
                          int step,
                          String actorKey,
                          long now,
                          String bodyExecutionId,
                          Map<String, Object> out) {
        SteerRecord steer = row.decode(SteerRecord.class);
        if (steer == null) {
            throw new HarnessValidationException(
                    HarnessCenterProtocolSupport.ERROR_DIRECTIVE_NOT_FOUND,
                    "steer directive not found: " + row.getEntityId());
        }
        if (bodyExecutionId != null && !bodyExecutionId.equals(steer.getExecutionId())) {
            throw new HarnessConflictException("executionId does not match steer directive "
                    + steer.getSteerId());
        }
        SteerStatus status = steer.getStatus() == null ? SteerStatus.PENDING : steer.getStatus();
        String existingAckStatus = status == SteerStatus.APPLIED
                ? HarnessCenterProtocolSupport.STATUS_APPLIED
                : (status == SteerStatus.CANCELLED ? HarnessCenterProtocolSupport.STATUS_REJECTED : null);
        if (existingAckStatus != null) {
            if (!existingAckStatus.equals(ackStatus)) {
                throw new HarnessConflictException(
                        HarnessCenterProtocolSupport.ERROR_CONTROL_ACK_CONFLICT,
                        "steer directive " + steer.getSteerId()
                                + " already acknowledged as " + existingAckStatus);
            }
            out.putAll(ackReceipt("STEER", steer.getSteerId(), steer.getExecutionId(),
                    steer.getTaskId(), ackStatus, reason, step, steer.getAppliedAtEpochMs(),
                    actorKey, true));
            return;
        }
        SteerStatus nextStatus = HarnessCenterProtocolSupport.STATUS_APPLIED.equals(ackStatus)
                ? SteerStatus.APPLIED : SteerStatus.CANCELLED;
        steer.setStatus(nextStatus);
        if (nextStatus == SteerStatus.APPLIED) {
            steer.setAppliedAtEpochMs(now);
            steer.setAppliedStep(step);
        }
        HarnessEntityRecord updated = row.toBuilder()
                .entityVersion(row.getEntityVersion() + 1L)
                .status(nextStatus.name())
                .updatedAtEpochMs(now)
                .payloadJson(HarnessJson.toJson(steer))
                .build();
        ctx.updateEntityOptimistic(updated, row.getEntityVersion());
        ctx.appendEvent(nextStatus == SteerStatus.APPLIED ? "steer.applied" : "steer.rejected",
                HarnessEntityIndex.TYPE_STEER, steer.getSteerId(), updated.getEntityVersion(), actorKey,
                HarnessSupport.mapOf("directiveId", steer.getSteerId(),
                        "kind", "STEER",
                        "executionId", steer.getExecutionId(),
                        "taskId", steer.getTaskId(),
                        "scopeKey", steer.getScopeKey(),
                        "projectId", HarnessProjectScopeGuard.normalizeProjectId(steer.getScopeKey()),
                        "status", ackStatus,
                        "reason", reason,
                        "step", Integer.valueOf(step)),
                updated.getPayloadJson(), null);
        out.putAll(ackReceipt("STEER", steer.getSteerId(), steer.getExecutionId(),
                steer.getTaskId(), ackStatus, reason, step, now, actorKey, false));
    }

    private static Map<String, Object> ackReceipt(String kind,
                                                  String directiveId,
                                                  String executionId,
                                                  String taskId,
                                                  String ackStatus,
                                                  String reason,
                                                  int step,
                                                  long ackedAtEpochMs,
                                                  String actorKey,
                                                  boolean alreadyAcked) {
        Map<String, Object> receipt = new LinkedHashMap<String, Object>();
        receipt.put("directiveId", directiveId);
        receipt.put("kind", kind);
        receipt.put("executionId", executionId);
        receipt.put("taskId", taskId);
        receipt.put("status", ackStatus);
        receipt.put("applied", Boolean.valueOf(
                HarnessCenterProtocolSupport.STATUS_APPLIED.equals(ackStatus)));
        receipt.put("reason", reason);
        receipt.put("step", Integer.valueOf(step));
        receipt.put("ackedAtEpochMs", Long.valueOf(ackedAtEpochMs));
        receipt.put("actor", actorKey);
        receipt.put("alreadyAcknowledged", Boolean.valueOf(alreadyAcked));
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.putAll(receipt);
        out.put("receipt", receipt);
        return out;
    }

    private static String normalizeAckStatus(String raw) {
        String trimmed = HarnessCenterSupport.trimToNull(raw);
        if (trimmed == null) {
            throw new HarnessValidationException("ack status is required (APPLIED|REJECTED)");
        }
        String upper = trimmed.toUpperCase(Locale.ROOT);
        if (!HarnessCenterProtocolSupport.STATUS_APPLIED.equals(upper)
                && !HarnessCenterProtocolSupport.STATUS_REJECTED.equals(upper)) {
            throw new HarnessValidationException(
                    "invalid ack status '" + trimmed + "'; expected APPLIED|REJECTED");
        }
        return upper;
    }

    private HarnessEntityRecord findDirectiveEntity(String directiveId) {
        HarnessEntityRecord cancelRow = support.gateway.incrementalStore().getEntity(
                HarnessCenterProtocolSupport.ENTITY_EDGE_CANCEL, directiveId);
        if (cancelRow != null) {
            return cancelRow;
        }
        return support.gateway.incrementalStore().getEntity(HarnessEntityIndex.TYPE_STEER, directiveId);
    }

    private static String resolveDirectiveExecutionId(HarnessEntityRecord row) {
        if (row == null) {
            return null;
        }
        if (HarnessCenterProtocolSupport.ENTITY_EDGE_CANCEL.equals(row.getEntityType())) {
            HarnessCenterCollaborationModels.EdgeCancelDirective cancel =
                    HarnessCenterProtocolSupport.decode(row,
                            HarnessCenterCollaborationModels.EdgeCancelDirective.class);
            return cancel == null ? row.getExecutionId() : cancel.getExecutionId();
        }
        SteerRecord steer = row.decode(SteerRecord.class);
        return steer == null ? row.getExecutionId() : steer.getExecutionId();
    }

    private void assertNodeMayAccessExecution(AuthPrincipal principal,
                                              String effectiveNodeId,
                                              ExecutionRecord execution) {
        if (principal == null || !principal.isWorkerNode()) {
            return;
        }
        if (effectiveNodeId == null || !HarnessCenterDownlinkHandler.belongsToNode(execution, effectiveNodeId)) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "execution '" + execution.getExecutionId()
                            + "' is not assigned to node '" + effectiveNodeId + "'");
        }
    }
}

