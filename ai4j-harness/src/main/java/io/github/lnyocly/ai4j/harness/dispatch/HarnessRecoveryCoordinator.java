package io.github.lnyocly.ai4j.harness.dispatch;

import io.github.lnyocly.ai4j.harness.ExecutionExclusionMatcher;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.LeaseRecord;
import io.github.lnyocly.ai4j.harness.SessionLeaseRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.WaitRecord;
import io.github.lnyocly.ai4j.harness.WaitStatus;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeStatus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Package-private transactional recovery engine handling single-execution atomic takeover
 * ({@code recoverExecution}) and tenant-wide disconnected/stale scan ({@code recoverStaleDispatches})
 * with strict optimistic-lock single-winner fencing.
 */
final class HarnessRecoveryCoordinator {

    static final String ERROR_EXECUTION_NOT_FOUND = "EXECUTION_NOT_FOUND";
    static final String ERROR_RECOVERY_PRECONDITION_FAILED = "RECOVERY_PRECONDITION_FAILED";
    static final String ERROR_EXECUTION_LEASE_STILL_ACTIVE = "EXECUTION_LEASE_STILL_ACTIVE";
    static final String ERROR_EXECUTION_NOT_RECOVERABLE = "EXECUTION_NOT_RECOVERABLE";

    private static final long DEFAULT_STALE_NODE_THRESHOLD_MS = 60_000L;
    private static final int DEFAULT_RECOVER_LIMIT = 50;

    private final HarnessCommandGateway gateway;

    HarnessRecoveryCoordinator(HarnessCommandGateway gateway) {
        this.gateway = gateway;
    }

    RecoverExecutionResult recoverExecution(final RecoverExecutionRequest request, HarnessActor actor) {
        if (request == null) {
            throw new HarnessValidationException("recover execution request is required");
        }
        final String executionId = HarnessSupport.requireText(request.getExecutionId(), "executionId");
        final RecoverMode mode = request.getMode() == null ? RecoverMode.REQUEUE : request.getMode();
        final long effectiveNow = request.getNowEpochMs() > 0L ? request.getNowEpochMs() : HarnessSupport.now();
        final long staleThreshold = request.getStaleNodeThresholdMs();
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, gateway.getDefaultActor());
        final String explicitReason = HarnessSupport.trimToNull(request.getReason());

        HarnessStore store = gateway.getStore();
        if (store instanceof HarnessIncrementalStore) {
            return recoverExecutionIncremental((HarnessIncrementalStore) store, executionId, request, mode,
                    effectiveNow, staleThreshold, explicitReason, effectiveActor);
        }
        return recoverExecutionFallback(store, executionId, request, mode,
                effectiveNow, staleThreshold, explicitReason, effectiveActor);
    }

    RecoverDispatchReport recoverStaleDispatches(RecoverStaleRequest request, HarnessActor actor) {
        RecoverStaleRequest effectiveReq = request == null ? RecoverStaleRequest.builder().build() : request;
        RecoverMode mode = effectiveReq.getMode() == null ? RecoverMode.REQUEUE : effectiveReq.getMode();
        long staleThreshold = effectiveReq.getStaleNodeThresholdMs() > 0L
                ? effectiveReq.getStaleNodeThresholdMs() : DEFAULT_STALE_NODE_THRESHOLD_MS;
        int limit = effectiveReq.getLimit() > 0 ? effectiveReq.getLimit() : DEFAULT_RECOVER_LIMIT;
        long effectiveNow = effectiveReq.getNowEpochMs() > 0L ? effectiveReq.getNowEpochMs() : HarnessSupport.now();
        String explicitReason = HarnessSupport.trimToNull(effectiveReq.getReason());

        Map<String, FleetNodeRecord> nodesById = loadNodesMap();
        Set<String> staleNodeSet = new LinkedHashSet<String>();
        for (FleetNodeRecord node : nodesById.values()) {
            if (isNodeUnavailableOrStale(node, staleThreshold, effectiveNow)) {
                staleNodeSet.add(node.getNodeId());
            }
        }

        List<ExecutionRecord> runningExecutions = loadRunningExecutions();
        Collections.sort(runningExecutions, new Comparator<ExecutionRecord>() {
            @Override
            public int compare(ExecutionRecord left, ExecutionRecord right) {
                int cmp = Long.compare(left.getUpdatedAtEpochMs(), right.getUpdatedAtEpochMs());
                return cmp != 0 ? cmp : String.valueOf(left.getExecutionId()).compareTo(String.valueOf(right.getExecutionId()));
            }
        });

        List<String> fencedLeaseIds = new ArrayList<String>();
        List<ExecutionRecord> recoveredExecutions = new ArrayList<ExecutionRecord>();
        int requeuedCount = 0;
        int markedUnknownCount = 0;

        for (ExecutionRecord candidate : runningExecutions) {
            if (recoveredExecutions.size() >= limit) {
                break;
            }
            if (candidate == null || candidate.getStatus() != ExecutionStatus.RUNNING) {
                continue;
            }
            String assignedNode = resolveExecutionNodeId(candidate);
            boolean nodeStale = assignedNode != null && staleNodeSet.contains(assignedNode);
            boolean leaseExpiredOrMissing = isLeaseExpiredOrMissing(candidate, effectiveNow);
            if (!nodeStale && !leaseExpiredOrMissing) {
                continue;
            }
            String reason = explicitReason != null ? explicitReason
                    : (nodeStale ? "assigned node disconnected or stale: " + assignedNode
                    : "execution lease expired");
            try {
                RecoverExecutionResult res = recoverExecution(RecoverExecutionRequest.builder()
                        .executionId(candidate.getExecutionId())
                        .mode(mode)
                        .expectedVersion(Long.valueOf(candidate.getVersion()))
                        .expectedLeaseId(candidate.getLeaseId())
                        .expectedFencingToken(candidate.getFencingToken() > 0L
                                ? Long.valueOf(candidate.getFencingToken()) : null)
                        .force(false)
                        .staleNodeThresholdMs(staleThreshold)
                        .nowEpochMs(effectiveNow)
                        .reason(reason)
                        .build(), actor);
                recoveredExecutions.add(res.getExecution());
                if (res.getPreviousLeaseId() != null) {
                    fencedLeaseIds.add(res.getPreviousLeaseId());
                }
                if (res.isRequeued()) {
                    requeuedCount++;
                }
                if (res.isMarkedUnknown()) {
                    markedUnknownCount++;
                }
            } catch (HarnessConflictException ignored) {
                // Concurrent recovery or outcome already transitioned this execution; skip cleanly.
            }
        }

        return RecoverDispatchReport.builder()
                .recoveredCount(recoveredExecutions.size())
                .requeuedCount(requeuedCount)
                .markedUnknownCount(markedUnknownCount)
                .fencedLeaseIds(fencedLeaseIds)
                .staleNodeIds(new ArrayList<String>(staleNodeSet))
                .recoveredExecutions(recoveredExecutions)
                .build();
    }

    private RecoverExecutionResult recoverExecutionIncremental(HarnessIncrementalStore inc,
                                                               final String executionId,
                                                               final RecoverExecutionRequest request,
                                                               final RecoverMode mode,
                                                               final long effectiveNow,
                                                               final long staleThreshold,
                                                               final String explicitReason,
                                                               final HarnessActor effectiveActor) {
        return inc.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<RecoverExecutionResult>() {
            @Override
            public RecoverExecutionResult execute(HarnessIncrementalStore.WriteContext ctx) {
                HarnessEntityRecord execRow = ctx.getEntity(HarnessEntityIndex.TYPE_EXECUTION, executionId);
                ExecutionRecord execution = execRow == null ? null : execRow.decode(ExecutionRecord.class);
                if (execution == null) {
                    throw new HarnessValidationException(ERROR_EXECUTION_NOT_FOUND,
                            "execution not found: " + executionId);
                }
                validatePreconditions(execution, execRow.getEntityVersion(), request);
                if (execution.getStatus() != ExecutionStatus.RUNNING) {
                    throw new HarnessConflictException(ERROR_EXECUTION_NOT_RECOVERABLE,
                            "only RUNNING executions can be recovered (status=" + execution.getStatus()
                                    + "): " + executionId);
                }

                String prevLeaseId = HarnessSupport.trimToNull(execution.getLeaseId());
                long prevFencingToken = execution.getFencingToken();
                String prevWorkerId = HarnessSupport.trimToNull(execution.getWorkerId());
                String prevNodeId = resolveExecutionNodeId(execution);

                LeaseRecord activeLease = prevLeaseId == null ? null : ctx.getLease(prevLeaseId);
                FleetNodeRecord assignedNode = prevNodeId == null ? null : ctx.getNode(prevNodeId);
                String eligibilityReason = resolveEligibilityReason(
                        activeLease, assignedNode, staleThreshold, effectiveNow, request.isForce(), executionId);
                String finalReason = explicitReason != null ? explicitReason : eligibilityReason;

                // Release all unreleased active leases for this execution while preserving fencing_token history.
                List<LeaseRecord> execLeases = ctx.listLeasesByExecution(executionId);
                boolean releasedCurrent = false;
                for (LeaseRecord lease : execLeases) {
                    if (lease != null && lease.getReleasedAtEpochMs() <= 0L) {
                        lease.setReleasedAtEpochMs(effectiveNow);
                        ctx.upsertLease(lease, execution.getTaskId(), execution.getScopeKey(),
                                execution.getAssignedNodeId(), execution.getPriority(), execution.getRequiredTags());
                        if (HarnessSupport.safeEquals(prevLeaseId, lease.getLeaseId())) {
                            releasedCurrent = true;
                        }
                    }
                }
                if (!releasedCurrent && activeLease != null && activeLease.getReleasedAtEpochMs() <= 0L) {
                    activeLease.setReleasedAtEpochMs(effectiveNow);
                    ctx.upsertLease(activeLease, execution.getTaskId(), execution.getScopeKey(),
                            execution.getAssignedNodeId(), execution.getPriority(), execution.getRequiredTags());
                }
                ctx.releaseReadyLeasesForExecution(executionId, effectiveNow);
                releaseSessionLeaseIncremental(ctx, execution, prevLeaseId, prevFencingToken, prevWorkerId, effectiveNow);
                cancelOpenWaitsIncremental(ctx, executionId, finalReason, effectiveActor, effectiveNow);

                HarnessEntityRecord taskRow = execution.getTaskId() == null ? null
                        : ctx.getEntity(HarnessEntityIndex.TYPE_TASK, execution.getTaskId());
                TaskRecord task = taskRow == null ? null : taskRow.decode(TaskRecord.class);

                boolean nodeUnavailable = isNodeUnavailableOrStale(assignedNode, staleThreshold, effectiveNow);
                boolean taskBlocked = isTaskBlockedForRequeueIncremental(ctx, task, execution);
                boolean shouldMarkUnknown = mode == RecoverMode.MARK_UNKNOWN || taskBlocked;

                long expectedExecVer = execRow.getEntityVersion();
                long nextExecVer = Math.max(Math.max(1L, execution.getVersion()) + 1L, expectedExecVer + 1L);
                applyExecutionRecoveryMutation(execution, request, mode, shouldMarkUnknown, nodeUnavailable,
                        prevNodeId, finalReason, effectiveNow, nextExecVer);

                HarnessEntityRecord updatedExec = HarnessEntityIndex.fromExecution(
                        ctx.getTenantId(), ctx.getHarnessId(), execution);
                updatedExec.setEntityVersion(nextExecVer);
                ctx.updateEntityOptimistic(updatedExec, expectedExecVer);

                if (!shouldMarkUnknown) {
                    ctx.enqueueReadyLease(execution.getExecutionId(), execution.getTaskId(),
                            execution.getScopeKey(), execution.getTargetNodeId(),
                            execution.getPriority(), execution.getRequiredTags());
                } else if (task != null && taskRow != null
                        && !TaskStatus.DONE.equals(task.getStatus())
                        && !TaskStatus.CANCELLED.equals(task.getStatus())
                        && !TaskStatus.IN_REVIEW.equals(task.getStatus())) {
                    long expectedTaskVer = taskRow.getEntityVersion();
                    long nextTaskVer = Math.max(Math.max(1L, task.getVersion()) + 1L, expectedTaskVer + 1L);
                    task.setStatus(TaskStatus.BLOCKED);
                    task.setBlockedReason(finalReason);
                    task.setUpdatedAtEpochMs(effectiveNow);
                    task.setVersion(nextTaskVer);
                    HarnessEntityRecord updatedTask = HarnessEntityIndex.fromTask(
                            ctx.getTenantId(), ctx.getHarnessId(), task);
                    updatedTask.setEntityVersion(nextTaskVer);
                    ctx.updateEntityOptimistic(updatedTask, expectedTaskVer);
                    ctx.appendEvent("task.blocked", HarnessEntityIndex.TYPE_TASK, task.getTaskId(), nextTaskVer,
                            HarnessSupport.actorKey(effectiveActor, gateway.getDefaultActor()),
                            HarnessSupport.mapOf("executionId", executionId, "reason", finalReason),
                            updatedTask.getPayloadJson(), null);
                }

                if (assignedNode != null && assignedNode.getActiveExecutions() > 0) {
                    assignedNode.setActiveExecutions(Math.max(0, assignedNode.getActiveExecutions() - 1));
                    assignedNode.setVersion(Math.max(1L, assignedNode.getVersion()) + 1L);
                    ctx.upsertNode(assignedNode);
                }

                ctx.appendEvent("dispatch.recovered", HarnessEntityIndex.TYPE_EXECUTION, executionId, nextExecVer,
                        HarnessSupport.actorKey(effectiveActor, gateway.getDefaultActor()),
                        recoveredEventPayload(mode, shouldMarkUnknown, prevLeaseId, prevFencingToken,
                                prevWorkerId, prevNodeId, execution, finalReason),
                        updatedExec.getPayloadJson(), null);

                return RecoverExecutionResult.builder()
                        .execution(execution.copy())
                        .mode(mode)
                        .previousLeaseId(prevLeaseId)
                        .previousFencingToken(prevFencingToken)
                        .previousWorkerId(prevWorkerId)
                        .previousNodeId(prevNodeId)
                        .recoveryReason(finalReason)
                        .requeued(!shouldMarkUnknown)
                        .markedUnknown(shouldMarkUnknown)
                        .build();
            }
        });
    }

    private RecoverExecutionResult recoverExecutionFallback(HarnessStore store,
                                                            final String executionId,
                                                            final RecoverExecutionRequest request,
                                                            final RecoverMode mode,
                                                            final long effectiveNow,
                                                            final long staleThreshold,
                                                            final String explicitReason,
                                                            final HarnessActor effectiveActor) {
        RecoverExecutionResult result = HarnessSupport.write(store, new HarnessSupport.StateCommand<RecoverExecutionResult>() {
            @Override
            public RecoverExecutionResult apply(HarnessState state) {
                ExecutionRecord execution = state.getExecutions().get(executionId);
                if (execution == null) {
                    throw new HarnessValidationException(ERROR_EXECUTION_NOT_FOUND,
                            "execution not found: " + executionId);
                }
                validatePreconditions(execution, execution.getVersion(), request);
                if (execution.getStatus() != ExecutionStatus.RUNNING) {
                    throw new HarnessConflictException(ERROR_EXECUTION_NOT_RECOVERABLE,
                            "only RUNNING executions can be recovered (status=" + execution.getStatus()
                                    + "): " + executionId);
                }

                String prevLeaseId = HarnessSupport.trimToNull(execution.getLeaseId());
                long prevFencingToken = execution.getFencingToken();
                String prevWorkerId = HarnessSupport.trimToNull(execution.getWorkerId());
                String prevNodeId = resolveExecutionNodeId(execution);

                LeaseRecord activeLease = prevLeaseId == null ? null : state.getLeases().get(prevLeaseId);
                FleetNodeRecord assignedNode = prevNodeId == null ? null : state.getFleetNodes().get(prevNodeId);
                String eligibilityReason = resolveEligibilityReason(
                        activeLease, assignedNode, staleThreshold, effectiveNow, request.isForce(), executionId);
                String finalReason = explicitReason != null ? explicitReason : eligibilityReason;

                for (LeaseRecord lease : state.getLeases().values()) {
                    if (lease != null && lease.getReleasedAtEpochMs() <= 0L
                            && executionId.equals(lease.getExecutionId())) {
                        lease.setReleasedAtEpochMs(effectiveNow);
                    }
                }
                if (execution.getSessionId() != null) {
                    SessionLeaseRecord sl = state.getSessionLeases().get(execution.getSessionId());
                    if (sl != null && sl.getReleasedAtEpochMs() <= 0L
                            && executionId.equals(sl.getExecutionId())) {
                        sl.setReleasedAtEpochMs(effectiveNow);
                    }
                }
                for (WaitRecord wait : state.getWaits().values()) {
                    if (wait != null && executionId.equals(wait.getExecutionId())
                            && WaitStatus.OPEN.equals(wait.getStatus())) {
                        wait.setStatus(WaitStatus.CANCELLED);
                        wait.setResolvedAtEpochMs(effectiveNow);
                    }
                }

                TaskRecord task = execution.getTaskId() == null ? null : state.getTasks().get(execution.getTaskId());
                boolean nodeUnavailable = isNodeUnavailableOrStale(assignedNode, staleThreshold, effectiveNow);
                boolean taskBlocked = isTaskBlockedForRequeueFallback(state, task, execution);
                boolean shouldMarkUnknown = mode == RecoverMode.MARK_UNKNOWN || taskBlocked;

                long nextExecVer = Math.max(1L, execution.getVersion()) + 1L;
                applyExecutionRecoveryMutation(execution, request, mode, shouldMarkUnknown, nodeUnavailable,
                        prevNodeId, finalReason, effectiveNow, nextExecVer);

                if (shouldMarkUnknown && task != null
                        && !TaskStatus.DONE.equals(task.getStatus())
                        && !TaskStatus.CANCELLED.equals(task.getStatus())
                        && !TaskStatus.IN_REVIEW.equals(task.getStatus())) {
                    task.setStatus(TaskStatus.BLOCKED);
                    task.setBlockedReason(finalReason);
                    task.setUpdatedAtEpochMs(effectiveNow);
                    task.setVersion(Math.max(1L, task.getVersion()) + 1L);
                }
                if (assignedNode != null && assignedNode.getActiveExecutions() > 0) {
                    assignedNode.setActiveExecutions(Math.max(0, assignedNode.getActiveExecutions() - 1));
                    assignedNode.setVersion(Math.max(1L, assignedNode.getVersion()) + 1L);
                }

                return RecoverExecutionResult.builder()
                        .execution(execution.copy())
                        .mode(mode)
                        .previousLeaseId(prevLeaseId)
                        .previousFencingToken(prevFencingToken)
                        .previousWorkerId(prevWorkerId)
                        .previousNodeId(prevNodeId)
                        .recoveryReason(finalReason)
                        .requeued(!shouldMarkUnknown)
                        .markedUnknown(shouldMarkUnknown)
                        .build();
            }
        });
        if (result.isMarkedUnknown() && result.getExecution() != null && result.getExecution().getTaskId() != null) {
            gateway.recordEvent("task.blocked", result.getExecution().getTaskId(),
                    HarnessSupport.mapOf("executionId", executionId, "reason", result.getRecoveryReason()),
                    effectiveActor);
        }
        gateway.recordEvent("dispatch.recovered", executionId,
                recoveredEventPayload(mode, result.isMarkedUnknown(), result.getPreviousLeaseId(),
                        result.getPreviousFencingToken(), result.getPreviousWorkerId(),
                        result.getPreviousNodeId(), result.getExecution(), result.getRecoveryReason()),
                effectiveActor);
        return result;
    }

    private static void validatePreconditions(ExecutionRecord execution,
                                              long storedEntityVersion,
                                              RecoverExecutionRequest request) {
        if (request.getExpectedVersion() != null && request.getExpectedVersion().longValue() > 0L) {
            long expected = request.getExpectedVersion().longValue();
            if (storedEntityVersion != expected && execution.getVersion() != expected) {
                throw new HarnessConflictException(ERROR_RECOVERY_PRECONDITION_FAILED,
                        "expectedVersion mismatch for " + execution.getExecutionId()
                                + ": expected " + expected + " but current is " + storedEntityVersion);
            }
        }
        String expectedLease = HarnessSupport.trimToNull(request.getExpectedLeaseId());
        if (expectedLease != null && !expectedLease.equals(HarnessSupport.trimToNull(execution.getLeaseId()))) {
            throw new HarnessConflictException(ERROR_RECOVERY_PRECONDITION_FAILED,
                    "expectedLeaseId mismatch for " + execution.getExecutionId()
                            + ": expected " + expectedLease + " but current is " + execution.getLeaseId());
        }
        if (request.getExpectedFencingToken() != null && request.getExpectedFencingToken().longValue() > 0L) {
            long expectedToken = request.getExpectedFencingToken().longValue();
            if (execution.getFencingToken() != expectedToken) {
                throw new HarnessConflictException(ERROR_RECOVERY_PRECONDITION_FAILED,
                        "expectedFencingToken mismatch for " + execution.getExecutionId()
                                + ": expected " + expectedToken + " but current is " + execution.getFencingToken());
            }
        }
    }

    private static String resolveEligibilityReason(LeaseRecord activeLease,
                                                   FleetNodeRecord assignedNode,
                                                   long staleThreshold,
                                                   long effectiveNow,
                                                   boolean force,
                                                   String executionId) {
        if (activeLease == null || activeLease.getReleasedAtEpochMs() > 0L || activeLease.isExpired(effectiveNow)) {
            return activeLease == null ? "execution lease is missing" : "execution lease expired";
        }
        if (assignedNode != null) {
            if (assignedNode.getStatus() == FleetNodeStatus.REVOKED) {
                return "assigned fleet node is REVOKED: " + assignedNode.getNodeId();
            }
            if (assignedNode.getStatus() == FleetNodeStatus.UNREGISTERED) {
                return "assigned fleet node is UNREGISTERED: " + assignedNode.getNodeId();
            }
            if (staleThreshold > 0L && assignedNode.getLastHeartbeatEpochMs() > 0L
                    && (effectiveNow - assignedNode.getLastHeartbeatEpochMs()) > staleThreshold) {
                return "assigned fleet node heartbeat stale: " + assignedNode.getNodeId();
            }
        }
        if (force) {
            return "operator forced recovery";
        }
        throw new HarnessConflictException(ERROR_EXECUTION_LEASE_STILL_ACTIVE,
                "execution lease is still active and assigned node is healthy; pass force=true to override: "
                        + executionId);
    }

    private static void applyExecutionRecoveryMutation(ExecutionRecord execution,
                                                       RecoverExecutionRequest request,
                                                       RecoverMode mode,
                                                       boolean shouldMarkUnknown,
                                                       boolean nodeUnavailable,
                                                       String prevNodeId,
                                                       String reason,
                                                       long effectiveNow,
                                                       long nextExecVer) {
        execution.setWorkerId(null);
        execution.setLeaseId(null);
        execution.setFencingToken(0L);
        execution.setWaitId(null);
        execution.setOperationId(null);
        execution.setAssignedNodeId(null);
        execution.setUpdatedAtEpochMs(effectiveNow);
        execution.setVersion(nextExecVer);

        if (shouldMarkUnknown) {
            execution.setStatus(ExecutionStatus.UNKNOWN);
            execution.setError(reason);
            execution.setFinishedAtEpochMs(effectiveNow);
            return;
        }

        execution.setStatus(ExecutionStatus.READY);
        execution.setFinishedAtEpochMs(0L);
        if (mode == RecoverMode.REASSIGN) {
            String newTarget = HarnessSupport.trimToNull(request.getTargetNodeId());
            execution.setTargetNodeId(newTarget);
            if (request.getRequiredTags() != null) {
                execution.setRequiredTags(IdentityPackageService.normalizeDistinctStrings(request.getRequiredTags()));
            }
        } else if (nodeUnavailable && prevNodeId != null
                && prevNodeId.equals(HarnessSupport.trimToNull(execution.getTargetNodeId()))) {
            execution.setTargetNodeId(null);
        }
    }

    private static boolean isNodeUnavailableOrStale(FleetNodeRecord node, long staleThreshold, long now) {
        if (node == null) {
            return false;
        }
        if (node.getStatus() == FleetNodeStatus.REVOKED || node.getStatus() == FleetNodeStatus.UNREGISTERED) {
            return true;
        }
        return staleThreshold > 0L && node.getLastHeartbeatEpochMs() > 0L
                && (now - node.getLastHeartbeatEpochMs()) > staleThreshold;
    }

    static String resolveExecutionNodeId(ExecutionRecord execution) {
        if (execution == null) {
            return null;
        }
        String assigned = HarnessSupport.trimToNull(execution.getAssignedNodeId());
        if (assigned != null) {
            return assigned;
        }
        return ExecutionExclusionMatcher.extractNodeIdFromWorkerId(execution.getWorkerId());
    }

    private boolean isLeaseExpiredOrMissing(ExecutionRecord execution, long now) {
        String leaseId = HarnessSupport.trimToNull(execution.getLeaseId());
        if (leaseId == null) {
            return true;
        }
        HarnessStore store = gateway.getStore();
        LeaseRecord lease;
        if (store instanceof HarnessIncrementalStore) {
            lease = ((HarnessIncrementalStore) store).getLease(leaseId);
        } else {
            lease = gateway.getState().getLeases().get(leaseId);
        }
        return lease == null || lease.getReleasedAtEpochMs() > 0L || lease.isExpired(now);
    }

    private Map<String, FleetNodeRecord> loadNodesMap() {
        Map<String, FleetNodeRecord> map = new LinkedHashMap<String, FleetNodeRecord>();
        HarnessStore store = gateway.getStore();
        List<FleetNodeRecord> nodes;
        if (store instanceof HarnessIncrementalStore) {
            nodes = ((HarnessIncrementalStore) store).listNodes(null);
        } else {
            nodes = new ArrayList<FleetNodeRecord>(gateway.getState().getFleetNodes().values());
        }
        if (nodes != null) {
            for (FleetNodeRecord node : nodes) {
                if (node != null && node.getNodeId() != null) {
                    map.put(node.getNodeId(), node);
                }
            }
        }
        return map;
    }

    private List<ExecutionRecord> loadRunningExecutions() {
        List<ExecutionRecord> result = new ArrayList<ExecutionRecord>();
        HarnessStore store = gateway.getStore();
        if (store instanceof HarnessIncrementalStore) {
            List<HarnessEntityRecord> rows = ((HarnessIncrementalStore) store)
                    .listEntitiesByType(HarnessEntityIndex.TYPE_EXECUTION, null, ExecutionStatus.RUNNING.name());
            for (HarnessEntityRecord row : rows) {
                ExecutionRecord exec = row == null ? null : row.decode(ExecutionRecord.class);
                if (exec != null && exec.getStatus() == ExecutionStatus.RUNNING) {
                    result.add(exec.copy());
                }
            }
            return result;
        }
        for (ExecutionRecord exec : gateway.getState().getExecutions().values()) {
            if (exec != null && exec.getStatus() == ExecutionStatus.RUNNING) {
                result.add(exec.copy());
            }
        }
        return result;
    }

    private static boolean isTaskBlockedForRequeueIncremental(HarnessIncrementalStore.ReadContext ctx,
                                                              TaskRecord task,
                                                              ExecutionRecord execution) {
        if (task == null) {
            return false;
        }
        if (execution.reviewExecution()) {
            if (!TaskStatus.IN_REVIEW.equals(task.getStatus())) {
                return true;
            }
        } else if (TaskStatus.CANCELLED.equals(task.getStatus())
                || TaskStatus.DONE.equals(task.getStatus())
                || TaskStatus.BLOCKED.equals(task.getStatus())
                || TaskStatus.IN_REVIEW.equals(task.getStatus())) {
            return true;
        }
        if (task.getBudgetUsage() != null && task.getBudgetUsage().isCircuitBroken()) {
            return true;
        }
        if (task.getWorkId() != null) {
            WorkRecord work = ctx.getEntityAs(HarnessEntityIndex.TYPE_WORK, task.getWorkId(), WorkRecord.class);
            if (work != null && work.getBudgetUsage() != null && work.getBudgetUsage().isCircuitBroken()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTaskBlockedForRequeueFallback(HarnessState state,
                                                           TaskRecord task,
                                                           ExecutionRecord execution) {
        if (task == null) {
            return false;
        }
        if (execution.reviewExecution()) {
            if (!TaskStatus.IN_REVIEW.equals(task.getStatus())) {
                return true;
            }
        } else if (TaskStatus.CANCELLED.equals(task.getStatus())
                || TaskStatus.DONE.equals(task.getStatus())
                || TaskStatus.BLOCKED.equals(task.getStatus())
                || TaskStatus.IN_REVIEW.equals(task.getStatus())) {
            return true;
        }
        if (task.getBudgetUsage() != null && task.getBudgetUsage().isCircuitBroken()) {
            return true;
        }
        if (task.getWorkId() != null) {
            WorkRecord work = state.getWorks().get(task.getWorkId());
            if (work != null && work.getBudgetUsage() != null && work.getBudgetUsage().isCircuitBroken()) {
                return true;
            }
        }
        return false;
    }

    private static void releaseSessionLeaseIncremental(HarnessIncrementalStore.WriteContext ctx,
                                                       ExecutionRecord execution,
                                                       String leaseId,
                                                       long fencingToken,
                                                       String workerId,
                                                       long now) {
        String sessionId = HarnessSupport.trimToNull(execution.getSessionId());
        if (sessionId == null) {
            return;
        }
        SessionLeaseRecord current = ctx.getEntityAs(
                HarnessEntityIndex.TYPE_SESSION_LEASE, sessionId, SessionLeaseRecord.class);
        if (current == null || current.getReleasedAtEpochMs() > 0L) {
            return;
        }
        if (!HarnessSupport.safeEquals(execution.getExecutionId(), current.getExecutionId())) {
            return;
        }
        current.setReleasedAtEpochMs(now);
        HarnessEntityRecord entity = HarnessEntityIndex.fromSessionLease(ctx.getTenantId(), ctx.getHarnessId(), current);
        ctx.upsertEntity(entity);
    }

    private static void cancelOpenWaitsIncremental(HarnessIncrementalStore.WriteContext ctx,
                                                   String executionId,
                                                   String reason,
                                                   HarnessActor actor,
                                                   long now) {
        for (HarnessEntityRecord row : ctx.listEntitiesByExecution(HarnessEntityIndex.TYPE_WAIT, executionId)) {
            WaitRecord wait = row == null ? null : row.decode(WaitRecord.class);
            if (wait == null || !WaitStatus.OPEN.equals(wait.getStatus())) {
                continue;
            }
            wait.setStatus(WaitStatus.CANCELLED);
            wait.setResolvedAtEpochMs(now);
            Map<String, Object> payload = HarnessSupport.copyMap(wait.getPayload());
            payload.put("cancellationReason", reason);
            wait.setPayload(payload);
            HarnessEntityRecord updated = HarnessEntityIndex.fromWait(ctx.getTenantId(), ctx.getHarnessId(), wait);
            updated.setEntityVersion(row.getEntityVersion() + 1L);
            ctx.updateEntityOptimistic(updated, row.getEntityVersion());
        }
    }

    private static Map<String, Object> recoveredEventPayload(RecoverMode mode,
                                                             boolean markedUnknown,
                                                             String prevLeaseId,
                                                             long prevFencingToken,
                                                             String prevWorkerId,
                                                             String prevNodeId,
                                                             ExecutionRecord updated,
                                                             String reason) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("mode", mode.name());
        payload.put("requeued", Boolean.valueOf(!markedUnknown));
        payload.put("markedUnknown", Boolean.valueOf(markedUnknown));
        payload.put("previousLeaseId", prevLeaseId);
        payload.put("previousFencingToken", Long.valueOf(prevFencingToken));
        payload.put("previousWorkerId", prevWorkerId);
        payload.put("previousNodeId", prevNodeId);
        payload.put("newStatus", updated.getStatus() == null ? null : updated.getStatus().name());
        payload.put("targetNodeId", updated.getTargetNodeId());
        payload.put("requiredTags", updated.getRequiredTags());
        payload.put("reason", reason);
        return payload;
    }
}
