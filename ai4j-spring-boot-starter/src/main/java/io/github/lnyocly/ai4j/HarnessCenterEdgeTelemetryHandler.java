package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.LeaseRecord;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Hub runtime telemetry handler: {@code /edge/report} progress reports, server-clock
 * relative liveness ({@code runningForMs / idleForMs / remainingMs}), and node capability
 * heartbeats that never depend on the edge host clock.
 */
final class HarnessCenterEdgeTelemetryHandler {

    private final HarnessCenterSupport support;

    HarnessCenterEdgeTelemetryHandler(HarnessCenterSupport support) {
        this.support = support;
    }

    // ---- Runtime Report ----

    ResponseEntity<Map<String, Object>> edgeReport(String protocolVersionHeader,
                                                   String idemHeader,
                                                   String authorization,
                                                   String nodeIdHeader,
                                                   String nodeTokenHeader,
                                                   String tenantHeader,
                                                   Map<String, Object> body) {
        support.requireEdgeProtocolVersion(protocolVersionHeader);
        if (body == null) {
            throw new HarnessValidationException("edge report payload is required");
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
            final String effectiveNodeId = HarnessCenterSupport.firstNonBlank(
                    principal.getNodeId(), requestedNodeId);
            String targetTenant = HarnessCenterSupport.resolveTargetTenant(requestedTenant, principal);
            final String executionId = HarnessCenterSupport.trimToNull(
                    HarnessCenterSupport.asString(body.get("executionId")));
            if (executionId == null) {
                throw new HarnessValidationException("executionId is required for edge report");
            }
            final String kind = HarnessCenterProtocolSupport.normalizeReportKind(
                    HarnessCenterProtocolSupport.firstString(body, "kind", "type", "reportKind", "reportType"));
            final String message = HarnessCenterProtocolSupport.firstString(
                    body, "message", "summary", "description", "detail");
            if (message == null) {
                throw new HarnessValidationException("report message is required");
            }
            final String severity = HarnessCenterProtocolSupport.firstString(body, "severity", "level");
            final String leaseId = HarnessCenterSupport.trimToNull(
                    HarnessCenterSupport.asString(body.get("leaseId")));
            final long fencingToken = HarnessCenterSupport.asLong(body.get("fencingToken"), 0L);
            final long clientTimestampEpochMs = HarnessCenterSupport.asLong(
                    body.containsKey("clientTimestampEpochMs")
                            ? body.get("clientTimestampEpochMs") : body.get("timestampEpochMs"), 0L);
            final Map<String, Object> metadata = HarnessCenterSupport.asObjectMap(
                    body.containsKey("metadata") ? body.get("metadata")
                            : (body.containsKey("data") ? body.get("data") : body.get("payload")));
            final ExecutionRecord execution = support.gateway.getExecution(executionId);
            if (execution == null) {
                throw new HarnessValidationException(
                        HarnessCenterProtocolSupport.ERROR_EXECUTION_NOT_FOUND,
                        "execution not found: " + executionId);
            }
            assertNodeMayAccessExecution(principal, effectiveNodeId, execution);
            assertFencingIfProvided(execution, leaseId, fencingToken);
            String projectId = HarnessProjectScopeGuard.normalizeProjectId(execution.getScopeKey());
            AuthorizationRequest.Builder authBuilder = AuthorizationRequest.builder()
                    .principal(principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.REPORT_EXECUTION_OUTCOME)
                    .resourceType("execution")
                    .resourceId(executionId)
                    .targetNodeId(effectiveNodeId);
            if (projectId != null) {
                authBuilder.attribute("projectId", projectId);
            }
            support.authorizer.check(authBuilder.build());

            return HarnessCenterProtocolSupport.idempotentWrite(support, principal,
                    "edge:report", idempotencyKey, executionId,
                    new HarnessCenterSupport.IdempotentAction() {
                        @Override
                        public HarnessCenterSupport.MutationResult run(AuthPrincipal actorPrincipal) {
                            final String actorKey = HarnessCenterProtocolSupport.actorKey(
                                    support.gateway, actorPrincipal);
                            final long now = System.currentTimeMillis();
                            final String reportId = "report_"
                                    + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                            final HarnessCenterCollaborationModels.EdgeRuntimeReport[] reportRef =
                                    new HarnessCenterCollaborationModels.EdgeRuntimeReport[1];
                            support.gateway.incrementalStore().inWriteTransaction(
                                    new HarnessIncrementalStore.WriteTransactionAction<Void>() {
                                        @Override
                                        public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                                            HarnessEntityRecord execRow = ctx.getEntity(
                                                    HarnessEntityIndex.TYPE_EXECUTION, executionId);
                                            ExecutionRecord current = execRow == null ? null
                                                    : execRow.decode(ExecutionRecord.class);
                                            if (current == null) {
                                                throw new HarnessValidationException(
                                                        HarnessCenterProtocolSupport.ERROR_EXECUTION_NOT_FOUND,
                                                        "execution not found: " + executionId);
                                            }
                                            String nodeId = effectiveNodeId != null
                                                    ? effectiveNodeId : current.getAssignedNodeId();
                                            HarnessCenterCollaborationModels.EdgeRuntimeReport report =
                                                    HarnessCenterCollaborationModels.EdgeRuntimeReport.builder()
                                                            .reportId(reportId)
                                                            .executionId(executionId)
                                                            .taskId(current.getTaskId())
                                                            .scopeKey(current.getScopeKey())
                                                            .nodeId(nodeId)
                                                            .workerId(current.getWorkerId())
                                                            .kind(kind)
                                                            .message(message)
                                                            .severity(severity)
                                                            .leaseId(leaseId)
                                                            .fencingToken(fencingToken)
                                                            .createdAtEpochMs(now)
                                                            .clientTimestampEpochMs(clientTimestampEpochMs)
                                                            .metadata(new LinkedHashMap<String, Object>(metadata))
                                                            .build();
                                            HarnessEntityRecord entity = HarnessCenterProtocolSupport.extensionEntity(
                                                    ctx, HarnessCenterProtocolSupport.ENTITY_EDGE_REPORT, reportId, 1L,
                                                    current.getScopeKey(), current.getTaskId(), executionId,
                                                    kind, "RECORDED", now, report);
                                            ctx.insertEntity(entity);
                                            ctx.appendEvent("execution.runtime_report",
                                                    HarnessCenterProtocolSupport.ENTITY_EDGE_REPORT,
                                                    reportId, 1L, actorKey,
                                                    HarnessSupport.mapOf("reportId", reportId,
                                                            "executionId", executionId,
                                                            "taskId", current.getTaskId(),
                                                            "scopeKey", current.getScopeKey(),
                                                            "projectId", HarnessProjectScopeGuard.normalizeProjectId(
                                                                    current.getScopeKey()),
                                                            "kind", kind,
                                                            "severity", severity,
                                                            "nodeId", nodeId,
                                                            "serverTimeEpochMs", Long.valueOf(now)),
                                                    entity.getPayloadJson(), null);
                                            reportRef[0] = report;
                                            return null;
                                        }
                                    });
                            HarnessCenterCollaborationModels.EdgeRuntimeReport report = reportRef[0];
                            support.publishWakeSafely(actorPrincipal.getTenantId(), executionId,
                                    execution.getScopeKey(), effectiveNodeId, "execution.report." + kind);
                            Map<String, Object> out = new LinkedHashMap<String, Object>();
                            out.put("report", report);
                            out.put("reportId", reportId);
                            out.put("executionId", executionId);
                            out.put("kind", kind);
                            out.put("serverTimeEpochMs", Long.valueOf(now));
                            return new HarnessCenterSupport.MutationResult(executionId, out);
                        }
                    });
        }
    }

    Map<String, Object> listReports(String authorization,
                                    String tenantHeader,
                                    String tenantParam,
                                    final String executionId,
                                    final String kindFilter) {
        final String normalizedKind = HarnessCenterSupport.trimToNull(kindFilter) == null
                ? null : kindFilter.trim().toLowerCase(Locale.ROOT);
        return support.executeAsUser(authorization,
                HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_LEDGER, "execution", executionId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveExecutionProjectId(support.gateway, executionId);
                    }
                },
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        ExecutionRecord execution = support.gateway.getExecution(executionId);
                        if (execution == null) {
                            throw new HarnessValidationException(
                                    HarnessCenterProtocolSupport.ERROR_EXECUTION_NOT_FOUND,
                                    "execution not found: " + executionId);
                        }
                        List<HarnessCenterCollaborationModels.EdgeRuntimeReport> reports =
                                new ArrayList<HarnessCenterCollaborationModels.EdgeRuntimeReport>();
                        for (HarnessEntityRecord row : support.gateway.incrementalStore()
                                .listEntitiesByExecution(HarnessCenterProtocolSupport.ENTITY_EDGE_REPORT,
                                        executionId)) {
                            HarnessCenterCollaborationModels.EdgeRuntimeReport report =
                                    HarnessCenterProtocolSupport.decode(row,
                                            HarnessCenterCollaborationModels.EdgeRuntimeReport.class);
                            if (report == null || !executionId.equals(report.getExecutionId())) {
                                continue;
                            }
                            if (normalizedKind != null
                                    && !normalizedKind.equals(String.valueOf(report.getKind()).toLowerCase(Locale.ROOT))) {
                                continue;
                            }
                            reports.add(report);
                        }
                        Collections.sort(reports,
                                new Comparator<HarnessCenterCollaborationModels.EdgeRuntimeReport>() {
                                    @Override
                                    public int compare(HarnessCenterCollaborationModels.EdgeRuntimeReport left,
                                                       HarnessCenterCollaborationModels.EdgeRuntimeReport right) {
                                        return Long.compare(left.getCreatedAtEpochMs(), right.getCreatedAtEpochMs());
                                    }
                                });
                        long now = System.currentTimeMillis();
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("executionId", executionId);
                        out.put("count", Integer.valueOf(reports.size()));
                        out.put("reports", reports);
                        out.put("serverTimeEpochMs", Long.valueOf(now));
                        out.put("liveness", computeExecutionLiveness(null, execution, now));
                        return out;
                    }
                });
    }

    // ---- Node Capability Heartbeat & Relative Liveness ----

    ResponseEntity<Map<String, Object>> edgeLiveness(String protocolVersionHeader,
                                                     String idemHeader,
                                                     String authorization,
                                                     String nodeIdHeader,
                                                     String nodeTokenHeader,
                                                     String tenantHeader,
                                                     Map<String, Object> body) {
        support.requireEdgeProtocolVersion(protocolVersionHeader);
        final Map<String, Object> payload = HarnessCenterProtocolSupport.safeBody(body);
        ZeroCredentialGuard.validatePayload(payload);
        final String optionalKey = HarnessCenterSupport.firstNonBlank(
                idemHeader, HarnessCenterSupport.asString(payload.get("idempotencyKey")));
        final String requestedNodeId = HarnessCenterSupport.firstNonBlank(
                nodeIdHeader, HarnessCenterSupport.asString(payload.get("nodeId")));
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);
        AuthPrincipal principal = support.authenticateEdgePrincipal(
                authorization, requestedNodeId, nodeTokenHeader, requestedTenant, true);
        try (AuthContext.Scope ignored = AuthContext.open(principal)) {
            final String effectiveNodeId = HarnessCenterSupport.firstNonBlank(
                    principal.getNodeId(), requestedNodeId);
            if (effectiveNodeId == null) {
                throw new HarnessValidationException("nodeId is required for edge liveness");
            }
            String targetTenant = HarnessCenterSupport.resolveTargetTenant(requestedTenant, principal);
            final Set<String> requestedExecutionIds = requestedExecutionIds(payload);
            String projectId = null;
            if (!requestedExecutionIds.isEmpty()) {
                for (String execId : requestedExecutionIds) {
                    ExecutionRecord execution = support.gateway.getExecution(execId);
                    if (execution == null) {
                        throw new HarnessValidationException(
                                HarnessCenterProtocolSupport.ERROR_EXECUTION_NOT_FOUND,
                                "execution not found: " + execId);
                    }
                    assertNodeMayAccessExecution(principal, effectiveNodeId, execution);
                    if (projectId == null) {
                        projectId = HarnessProjectScopeGuard.normalizeProjectId(execution.getScopeKey());
                    }
                }
            }
            AuthorizationRequest.Builder authBuilder = AuthorizationRequest.builder()
                    .principal(principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.CLAIM_EXECUTION)
                    .resourceType("fleet_node")
                    .resourceId(effectiveNodeId)
                    .targetNodeId(effectiveNodeId);
            if (projectId != null) {
                authBuilder.attribute("projectId", projectId);
            }
            support.authorizer.check(authBuilder.build());

            return HarnessCenterProtocolSupport.maybeIdempotentWrite(support, principal,
                    "edge:liveness", optionalKey, effectiveNodeId,
                    new HarnessCenterSupport.IdempotentAction() {
                        @Override
                        public HarnessCenterSupport.MutationResult run(AuthPrincipal actorPrincipal) {
                            final String actorKey = HarnessCenterProtocolSupport.actorKey(
                                    support.gateway, actorPrincipal);
                            final long now = System.currentTimeMillis();
                            final HarnessCenterCollaborationModels.NodeCapabilitySnapshot[] snapshotRef =
                                    new HarnessCenterCollaborationModels.NodeCapabilitySnapshot[1];
                            final List<Map<String, Object>> executionViews =
                                    new ArrayList<Map<String, Object>>();
                            final String[] nodeStatusRef = new String[1];
                            final long[] previousHeartbeatRef = new long[1];
                            final boolean[] nodeFoundRef = new boolean[1];
                            support.gateway.incrementalStore().inWriteTransaction(
                                    new HarnessIncrementalStore.WriteTransactionAction<Void>() {
                                        @Override
                                        public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                                            FleetNodeRecord node = ctx.getNode(effectiveNodeId);
                                            if (node == null && support.nodeOnboardingStore != null) {
                                                node = support.nodeOnboardingStore.getNode(
                                                        actorPrincipal.getTenantId(), effectiveNodeId);
                                            }
                                            HarnessEntityRecord existingRow = ctx.getEntity(
                                                    HarnessCenterProtocolSupport.ENTITY_NODE_CAPABILITY,
                                                    effectiveNodeId);
                                            HarnessCenterCollaborationModels.NodeCapabilitySnapshot existing =
                                                    HarnessCenterProtocolSupport.decode(existingRow,
                                                            HarnessCenterCollaborationModels.NodeCapabilitySnapshot.class);
                                            long previousHeartbeat = existing != null
                                                    ? existing.getReportedAtEpochMs()
                                                    : (node != null ? node.getLastHeartbeatEpochMs() : 0L);
                                            previousHeartbeatRef[0] = previousHeartbeat;
                                            nodeFoundRef[0] = node != null;
                                            nodeStatusRef[0] = node == null || node.getStatus() == null
                                                    ? null : node.getStatus().name();
                                            HarnessCenterCollaborationModels.NodeCapabilitySnapshot snapshot =
                                                    buildCapabilitySnapshot(payload, effectiveNodeId,
                                                            previousHeartbeat, now, node);
                                            long version = existingRow == null
                                                    ? 1L : Math.max(1L, existingRow.getEntityVersion() + 1L);
                                            HarnessEntityRecord entity = HarnessCenterProtocolSupport.extensionEntity(
                                                    ctx, HarnessCenterProtocolSupport.ENTITY_NODE_CAPABILITY,
                                                    effectiveNodeId, version, null, null, null, effectiveNodeId,
                                                    "HEARTBEAT", now, snapshot);
                                            ctx.upsertEntity(entity);
                                            long idleForMs = previousHeartbeat > 0L
                                                    ? Math.max(0L, now - previousHeartbeat) : 0L;
                                            ctx.appendEvent("fleet.node_capability_heartbeat",
                                                    HarnessCenterProtocolSupport.ENTITY_NODE_CAPABILITY,
                                                    effectiveNodeId, version, actorKey,
                                                    HarnessSupport.mapOf("nodeId", effectiveNodeId,
                                                            "status", nodeStatusRef[0],
                                                            "os", snapshot.getOs(),
                                                            "arch", snapshot.getArch(),
                                                            "toolchains", snapshot.getToolchains(),
                                                            "runtimes", snapshot.getRuntimes(),
                                                            "tags", snapshot.getTags(),
                                                            "previousHeartbeatEpochMs",
                                                            Long.valueOf(previousHeartbeat),
                                                            "idleForMs", Long.valueOf(idleForMs),
                                                            "serverTimeEpochMs", Long.valueOf(now)),
                                                    entity.getPayloadJson(), null);
                                            List<ExecutionRecord> executions = new ArrayList<ExecutionRecord>();
                                            if (requestedExecutionIds.isEmpty()) {
                                                for (HarnessEntityRecord execRow : ctx.listEntitiesByType(
                                                        HarnessEntityIndex.TYPE_EXECUTION, null, null)) {
                                                    ExecutionRecord exec = execRow == null ? null
                                                            : execRow.decode(ExecutionRecord.class);
                                                    if (exec != null && HarnessCenterDownlinkHandler.belongsToNode(
                                                            exec, effectiveNodeId)) {
                                                        executions.add(exec);
                                                    }
                                                }
                                            } else {
                                                for (String execId : requestedExecutionIds) {
                                                    ExecutionRecord exec = ctx.getEntityAs(
                                                            HarnessEntityIndex.TYPE_EXECUTION, execId,
                                                            ExecutionRecord.class);
                                                    if (exec != null) {
                                                        executions.add(exec);
                                                    }
                                                }
                                            }
                                            for (ExecutionRecord exec : executions) {
                                                executionViews.add(computeExecutionLiveness(ctx, exec, now));
                                            }
                                            snapshotRef[0] = snapshot;
                                            return null;
                                        }
                                    });
                            HarnessCenterCollaborationModels.NodeCapabilitySnapshot snapshot = snapshotRef[0];
                            long idleForMs = previousHeartbeatRef[0] > 0L
                                    ? Math.max(0L, now - previousHeartbeatRef[0]) : 0L;
                            Map<String, Object> out = new LinkedHashMap<String, Object>();
                            out.put("nodeId", effectiveNodeId);
                            out.put("nodeStatus", nodeStatusRef[0]);
                            out.put("nodeFound", Boolean.valueOf(nodeFoundRef[0]));
                            out.put("serverTimeEpochMs", Long.valueOf(now));
                            out.put("serverClockSource", "HUB_SERVER_CLOCK");
                            out.put("lastHeartbeatEpochMs", Long.valueOf(now));
                            out.put("previousHeartbeatEpochMs", Long.valueOf(previousHeartbeatRef[0]));
                            out.put("idleForMs", Long.valueOf(idleForMs));
                            out.put("clientReportedAtEpochMs",
                                    Long.valueOf(snapshot.getClientReportedAtEpochMs()));
                            out.put("capabilities", snapshot);
                            out.put("executions", executionViews);
                            out.put("executionLiveness", executionViews);
                            out.put("protocolVersion", Integer.valueOf(
                                    HarnessControlPlaneProtocol.CURRENT_EDGE_PROTOCOL_VERSION));
                            return new HarnessCenterSupport.MutationResult(effectiveNodeId, out);
                        }
                    });
        }
    }

    Map<String, Object> nodeLiveness(String authorization,
                                     String tenantHeader,
                                     String tenantParam,
                                     final String nodeId) {
        return support.executeAsUser(authorization,
                HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_NODES, "fleet_node", nodeId, nodeId, null,
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        FleetNodeRecord node;
                        if (support.nodeOnboardingStore != null) {
                            node = support.nodeOnboardingStore.getNode(principal.getTenantId(), nodeId);
                        } else {
                            node = support.gateway.incrementalStore().getNode(nodeId);
                        }
                        HarnessEntityRecord snapshotRow = support.gateway.incrementalStore().getEntity(
                                HarnessCenterProtocolSupport.ENTITY_NODE_CAPABILITY, nodeId);
                        HarnessCenterCollaborationModels.NodeCapabilitySnapshot snapshot =
                                HarnessCenterProtocolSupport.decode(snapshotRow,
                                        HarnessCenterCollaborationModels.NodeCapabilitySnapshot.class);
                        if (node == null && snapshot == null) {
                            throw new HarnessValidationException(
                                    HarnessCenterProtocolSupport.ERROR_LIVENESS_SUBJECT_NOT_FOUND,
                                    "node not found: " + nodeId);
                        }
                        long now = System.currentTimeMillis();
                        long lastHeartbeat = snapshot != null
                                ? snapshot.getReportedAtEpochMs()
                                : (node != null ? node.getLastHeartbeatEpochMs() : 0L);
                        long idleForMs = lastHeartbeat > 0L
                                ? Math.max(0L, now - lastHeartbeat) : 0L;
                        List<Map<String, Object>> executionViews = new ArrayList<Map<String, Object>>();
                        for (HarnessEntityRecord row : support.gateway.incrementalStore().listEntitiesByType(
                                HarnessEntityIndex.TYPE_EXECUTION, null, null)) {
                            ExecutionRecord exec = row == null ? null : row.decode(ExecutionRecord.class);
                            if (exec != null && HarnessCenterDownlinkHandler.belongsToNode(exec, nodeId)) {
                                executionViews.add(computeExecutionLiveness(null, exec, now));
                            }
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("nodeId", nodeId);
                        out.put("nodeStatus", node == null || node.getStatus() == null
                                ? null : node.getStatus().name());
                        out.put("node", ZeroCredentialGuard.sanitizeNode(node));
                        out.put("serverTimeEpochMs", Long.valueOf(now));
                        out.put("serverClockSource", "HUB_SERVER_CLOCK");
                        out.put("lastHeartbeatEpochMs", Long.valueOf(lastHeartbeat));
                        out.put("idleForMs", Long.valueOf(idleForMs));
                        out.put("capabilities", snapshot);
                        out.put("executions", executionViews);
                        out.put("executionLiveness", executionViews);
                        return out;
                    }
                });
    }

    // ---- Relative Duration Projection (always computed on Hub server clock) ----

    Map<String, Object> computeExecutionLiveness(HarnessIncrementalStore.ReadContext ctx,
                                                 ExecutionRecord execution,
                                                 long now) {
        return computeExecutionLiveness(ctx, execution, now, null);
    }

    Map<String, Object> computeExecutionLiveness(HarnessIncrementalStore.ReadContext ctx,
                                                 ExecutionRecord execution,
                                                 long now,
                                                 Long leaseExpiresOverride) {
        long lastReportAt = latestReportEpochMs(ctx, execution.getExecutionId());
        long lastActivity = Math.max(execution.getUpdatedAtEpochMs(), lastReportAt);
        long runningForMs = execution.getStartedAtEpochMs() > 0L
                ? Math.max(0L, now - execution.getStartedAtEpochMs()) : 0L;
        long idleForMs = lastActivity > 0L ? Math.max(0L, now - lastActivity) : 0L;
        Long leaseExpires = leaseExpiresOverride;
        LeaseRecord lease = findRelevantLease(ctx, execution);
        if (leaseExpires == null && lease != null) {
            leaseExpires = Long.valueOf(lease.getExpiresAtEpochMs());
        }
        long remainingMs = leaseExpires != null && leaseExpires.longValue() > 0L
                ? Math.max(0L, leaseExpires.longValue() - now) : 0L;
        Map<String, Object> view = new LinkedHashMap<String, Object>();
        view.put("executionId", execution.getExecutionId());
        view.put("taskId", execution.getTaskId());
        view.put("scopeKey", execution.getScopeKey());
        view.put("status", execution.getStatus() == null ? null : execution.getStatus().name());
        view.put("workerId", execution.getWorkerId());
        view.put("assignedNodeId", execution.getAssignedNodeId());
        view.put("leaseId", lease != null ? lease.getLeaseId() : execution.getLeaseId());
        view.put("fencingToken", Long.valueOf(execution.getFencingToken()));
        view.put("leaseExpiresAtEpochMs", leaseExpires == null ? null : leaseExpires);
        view.put("startedAtEpochMs", Long.valueOf(execution.getStartedAtEpochMs()));
        view.put("updatedAtEpochMs", Long.valueOf(execution.getUpdatedAtEpochMs()));
        view.put("lastActivityEpochMs", Long.valueOf(lastActivity));
        view.put("runningForMs", Long.valueOf(runningForMs));
        view.put("idleForMs", Long.valueOf(idleForMs));
        view.put("remainingMs", Long.valueOf(remainingMs));
        view.put("serverTimeEpochMs", Long.valueOf(now));
        return view;
    }

    private long latestReportEpochMs(HarnessIncrementalStore.ReadContext ctx, String executionId) {
        List<HarnessEntityRecord> rows;
        if (ctx != null) {
            rows = ctx.listEntitiesByExecution(HarnessCenterProtocolSupport.ENTITY_EDGE_REPORT, executionId);
        } else {
            rows = support.gateway.incrementalStore()
                    .listEntitiesByExecution(HarnessCenterProtocolSupport.ENTITY_EDGE_REPORT, executionId);
        }
        long latest = 0L;
        for (HarnessEntityRecord row : rows) {
            HarnessCenterCollaborationModels.EdgeRuntimeReport report =
                    HarnessCenterProtocolSupport.decode(row,
                            HarnessCenterCollaborationModels.EdgeRuntimeReport.class);
            if (report != null && report.getCreatedAtEpochMs() > latest) {
                latest = report.getCreatedAtEpochMs();
            }
        }
        return latest;
    }

    private LeaseRecord findRelevantLease(HarnessIncrementalStore.ReadContext ctx,
                                          ExecutionRecord execution) {
        List<LeaseRecord> leases;
        if (ctx != null) {
            leases = ctx.listLeasesByExecution(execution.getExecutionId());
        } else {
            leases = support.gateway.incrementalStore().listLeasesByExecution(execution.getExecutionId());
        }
        if (leases == null || leases.isEmpty()) {
            return null;
        }
        LeaseRecord best = null;
        for (LeaseRecord lease : leases) {
            if (lease == null || lease.getReleasedAtEpochMs() > 0L) {
                continue;
            }
            if (execution.getLeaseId() != null && execution.getLeaseId().equals(lease.getLeaseId())) {
                return lease;
            }
            if (best == null || lease.getAcquiredAtEpochMs() >= best.getAcquiredAtEpochMs()) {
                best = lease;
            }
        }
        return best;
    }

    private static HarnessCenterCollaborationModels.NodeCapabilitySnapshot buildCapabilitySnapshot(
            Map<String, Object> payload,
            String nodeId,
            long previousHeartbeat,
            long now,
            FleetNodeRecord node) {
        Map<String, Object> caps = payload.get("capabilities") instanceof Map
                ? HarnessCenterSupport.asObjectMap(payload.get("capabilities")) : payload;
        List<String> tags = HarnessCenterSupport.asStringList(
                caps.containsKey("tags") ? caps.get("tags") : payload.get("tags"));
        if (tags.isEmpty() && node != null) {
            tags = HarnessCenterSupport.asStringList(node.getTags());
        }
        return HarnessCenterCollaborationModels.NodeCapabilitySnapshot.builder()
                .nodeId(nodeId)
                .os(HarnessCenterProtocolSupport.firstString(caps, "os", "osName", "platform"))
                .arch(HarnessCenterProtocolSupport.firstString(caps, "arch", "architecture", "cpuArch"))
                .hostname(HarnessCenterProtocolSupport.firstString(caps, "hostname", "host"))
                .agentVersion(HarnessCenterProtocolSupport.firstString(
                        caps, "agentVersion", "version", "edgeVersion"))
                .toolchains(HarnessCenterSupport.asStringList(
                        caps.containsKey("toolchains") ? caps.get("toolchains") : caps.get("toolchain")))
                .runtimes(HarnessCenterSupport.asStringList(
                        caps.containsKey("runtimes") ? caps.get("runtimes")
                                : (caps.containsKey("runtime") ? caps.get("runtime")
                                : caps.get("availableRuntimes"))))
                .tags(tags)
                .metadata(HarnessCenterSupport.asObjectMap(caps.get("metadata")))
                .reportedAtEpochMs(now)
                .previousHeartbeatEpochMs(previousHeartbeat)
                .clientReportedAtEpochMs(HarnessCenterSupport.asLong(
                        payload.containsKey("clientReportedAtEpochMs")
                                ? payload.get("clientReportedAtEpochMs")
                                : payload.get("reportedAtEpochMs"), 0L))
                .build();
    }

    private static Set<String> requestedExecutionIds(Map<String, Object> payload) {
        Set<String> ids = new LinkedHashSet<String>();
        String single = HarnessCenterSupport.trimToNull(
                HarnessCenterSupport.asString(payload.get("executionId")));
        if (single != null) {
            ids.add(single);
        }
        Object executions = payload.get("executions");
        if (executions instanceof List) {
            for (Object item : (List<?>) executions) {
                if (item instanceof Map) {
                    String id = HarnessCenterSupport.trimToNull(
                            HarnessCenterSupport.asString(((Map<?, ?>) item).get("executionId")));
                    if (id != null) {
                        ids.add(id);
                    }
                } else if (item != null) {
                    String id = HarnessCenterSupport.trimToNull(String.valueOf(item));
                    if (id != null) {
                        ids.add(id);
                    }
                }
            }
        }
        return ids;
    }

    private static void assertFencingIfProvided(ExecutionRecord execution,
                                                String leaseId,
                                                long fencingToken) {
        if (leaseId != null) {
            if (!HarnessSupport.safeEquals(leaseId, execution.getLeaseId())) {
                throw new HarnessConflictException(
                        HarnessLeaseCoordinator.ERROR_EPOCH_FENCED,
                        "leaseId does not match current execution lease for " + execution.getExecutionId());
            }
        }
        if (fencingToken > 0L && fencingToken != execution.getFencingToken()) {
            throw new HarnessConflictException(
                    HarnessLeaseCoordinator.ERROR_EPOCH_FENCED,
                    "stale fencingToken " + fencingToken + " for execution " + execution.getExecutionId());
        }
    }

    private static void assertNodeMayAccessExecution(AuthPrincipal principal,
                                                     String effectiveNodeId,
                                                     ExecutionRecord execution) {
        if (principal == null || !principal.isWorkerNode()) {
            return;
        }
        if (effectiveNodeId == null
                || !HarnessCenterDownlinkHandler.belongsToNode(execution, effectiveNodeId)) {
            throw new io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException(
                    io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "execution '" + execution.getExecutionId()
                            + "' is not assigned to node '" + effectiveNodeId + "'");
        }
    }
}



