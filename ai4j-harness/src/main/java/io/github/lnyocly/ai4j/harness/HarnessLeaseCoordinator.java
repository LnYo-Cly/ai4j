package io.github.lnyocly.ai4j.harness;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Cohesive lease and writer-epoch coordinator managing concurrent
 * {@code FOR UPDATE SKIP LOCKED} execution claims, monotonic
 * {@code fencing_token} enforcement, lightweight zero-event heartbeats,
 * safe orphan lease reclamation, session mutex leases, and split-brain
 * writer epoch claims.
 */
public final class HarnessLeaseCoordinator {

    public static final String ERROR_EPOCH_FENCED = "EPOCH_FENCED";
    public static final String ERROR_BUDGET_EXCEEDED = "BUDGET_EXCEEDED";
    public static final String ERROR_SELF_REVIEW_FORBIDDEN = "SELF_REVIEW_FORBIDDEN";

    private static final long DEFAULT_LEASE_MILLIS = 60_000L;
    private static final int MAX_SKIP_INELIGIBLE_SLOTS = 64;

    private final HarnessStore store;
    private final HarnessContract contract;
    private final HarnessEventJournal eventJournal;
    private final HarnessActor defaultActor;

    public HarnessLeaseCoordinator(HarnessStore store,
                                   HarnessContract contract,
                                   HarnessEventJournal eventJournal,
                                   HarnessActor defaultActor) {
        if (store == null) {
            throw new IllegalArgumentException("Harness store is required");
        }
        if (eventJournal == null) {
            throw new IllegalArgumentException("Harness event journal is required");
        }
        this.store = store;
        this.contract = contract == null ? HarnessContract.builder().build() : contract;
        this.eventJournal = eventJournal;
        this.defaultActor = HarnessSupport.normalizeActor(defaultActor, HarnessActor.agent("harness-agent"));
    }

    public WriterEpochFence claimWriterEpoch(String nodeId, long expectedEpoch) {
        String normalizedNodeId = HarnessSupport.requireText(nodeId, "node id");
        if (expectedEpoch < 0L) {
            throw new HarnessValidationException("expected writer epoch must be >= 0");
        }
        if (store instanceof HarnessEventStore) {
            return ((HarnessEventStore) store).claimWriterEpoch(normalizedNodeId, expectedEpoch);
        }
        return eventJournal.claimFallbackEpoch(normalizedNodeId, expectedEpoch);
    }

    public WriterEpochFence currentWriterEpoch() {
        if (store instanceof HarnessEventStore) {
            return ((HarnessEventStore) store).currentWriterEpoch();
        }
        return eventJournal.currentFallbackEpoch();
    }

    /**
     * Concurrently claims the highest-priority eligible {@code READY} execution
     * matching tenant, scope, node affinity, and worker capability tags.
     *
     * <p>On PostgreSQL, executes native {@code FOR UPDATE SKIP LOCKED LIMIT 1}
     * directly on {@code ai4j_harness_leases} without locking
     * {@code ai4j_harness_heads}; on H2, uses atomic row-level CAS on
     * {@code ai4j_harness_leases}. Returns {@code null} when no matching work
     * is currently claimable.</p>
     */
    public ExecutionRecord claimNextExecution(LeaseClaimRequest request) {
        if (request == null) {
            throw new HarnessValidationException("lease claim request is required");
        }
        final String worker = HarnessSupport.requireText(request.getWorkerId(), "worker id");
        final String nodeId = HarnessSupport.trimToNull(request.getNodeId());
        final String actorId = HarnessSupport.trimToNull(request.getActorId());
        final String scopeKey = HarnessSupport.normalizeScope(request.getScopeKey());
        final List<String> workerTags = HarnessSupport.copyList(request.getWorkerTags());
        final long duration = request.getLeaseDurationMillis() <= 0L
                ? DEFAULT_LEASE_MILLIS : request.getLeaseDurationMillis();

        if (store instanceof HarnessIncrementalStore) {
            final HarnessIncrementalStore inc = (HarnessIncrementalStore) store;
            final LeaseClaimRequest normalizedRequest = LeaseClaimRequest.builder()
                    .workerId(worker)
                    .nodeId(nodeId)
                    .actorId(actorId)
                    .scopeKey(scopeKey)
                    .workerTags(workerTags)
                    .leaseDurationMillis(duration)
                    .build();
            for (int attempt = 0; attempt < MAX_SKIP_INELIGIBLE_SLOTS; attempt++) {
                // Tx 1: single-row SKIP LOCKED claim on ai4j_harness_leases (zero lock on ai4j_harness_heads).
                final ClaimedLeaseSlot slot = inc.claimNextReadyLease(normalizedRequest);
                if (slot == null) {
                    return null;
                }
                // Tx 2: activate execution + session lease under total lock order (heads -> entities -> events).
                try {
                    ExecutionRecord activated = activateClaimedSlotIncremental(inc, slot, worker, nodeId, actorId);
                    if (activated != null) {
                        return activated;
                    }
                    // Slot belonged to a task/execution that became ineligible before activation; release and continue.
                    inc.releaseLeaseRow(slot.getLeaseId(), HarnessSupport.now());
                } catch (ExcludedClaimantSignal excluded) {
                    // Claimant is excluded (e.g. self-review guard); preserve slot for an eligible independent reviewer.
                    inc.requeueClaimedLease(slot, HarnessSupport.now());
                    return null;
                } catch (RuntimeException error) {
                    try {
                        inc.requeueClaimedLease(slot, HarnessSupport.now());
                    } catch (RuntimeException ignored) {
                        // Preserve primary activation failure.
                    }
                    throw error;
                }
            }
            return null;
        }

        return HarnessSupport.write(store, new HarnessSupport.StateCommand<ExecutionRecord>() {
            @Override
            public ExecutionRecord apply(HarnessState state) {
                List<ExecutionRecord> candidates = new ArrayList<ExecutionRecord>();
                Set<String> workerTagSet = normalizeTagSet(workerTags);
                for (ExecutionRecord candidate : state.getExecutions().values()) {
                    if (candidate == null || !ExecutionStatus.READY.equals(candidate.getStatus())) {
                        continue;
                    }
                    if (scopeKey != null && !scopeKey.equals(HarnessSupport.normalizeScope(candidate.getScopeKey()))) {
                        continue;
                    }
                    String targetNode = HarnessSupport.trimToNull(candidate.getTargetNodeId());
                    if (targetNode != null && !targetNode.equals(nodeId)) {
                        continue;
                    }
                    if (!tagsSatisfied(candidate.getRequiredTags(), workerTagSet)) {
                        continue;
                    }
                    if (ExecutionExclusionMatcher.isExcluded(candidate, nodeId, worker, actorId)) {
                        continue;
                    }
                    TaskRecord task = candidate.getTaskId() == null ? null : state.getTasks().get(candidate.getTaskId());
                    if (isTaskClaimBlocked(state, task, candidate)) {
                        continue;
                    }
                    candidates.add(candidate);
                }
                if (candidates.isEmpty()) {
                    return null;
                }
                Collections.sort(candidates, new Comparator<ExecutionRecord>() {
                    @Override
                    public int compare(ExecutionRecord left, ExecutionRecord right) {
                        int prio = Integer.compare(right.getPriority(), left.getPriority());
                        if (prio != 0) {
                            return prio;
                        }
                        int time = Long.compare(left.getUpdatedAtEpochMs(), right.getUpdatedAtEpochMs());
                        if (time != 0) {
                            return time;
                        }
                        return String.valueOf(left.getExecutionId()).compareTo(String.valueOf(right.getExecutionId()));
                    }
                });
                ExecutionRecord chosen = candidates.get(0);
                TaskRecord task = chosen.getTaskId() == null ? null : state.getTasks().get(chosen.getTaskId());
                long currentTime = HarnessSupport.now();
                if (HarnessSupport.trimToNull(chosen.getSessionId()) == null) {
                    chosen.setSessionId(HarnessSupport.valueOrGenerated(null, "session_"));
                    chosen.setUpdatedAtEpochMs(currentTime);
                    chosen.setVersion(Math.max(1L, chosen.getVersion()) + 1L);
                    eventJournal.addEvent(state, "execution.session_bound", chosen.getExecutionId(),
                            HarnessActor.worker(worker), HarnessSupport.mapOf("sessionId", chosen.getSessionId()));
                }
                long token = nextFencingToken(state);
                String leaseId = HarnessSupport.valueOrGenerated(null, "lease_");
                LeaseRecord lease = LeaseRecord.builder()
                        .leaseId(leaseId)
                        .executionId(chosen.getExecutionId())
                        .workerId(worker)
                        .fencingToken(token)
                        .acquiredAtEpochMs(currentTime)
                        .expiresAtEpochMs(currentTime + duration)
                        .build();
                acquireSessionLease(state, chosen, worker, leaseId, token, currentTime, currentTime + duration);
                state.getLeases().put(leaseId, lease);
                chosen.setStatus(ExecutionStatus.RUNNING);
                chosen.setWorkerId(worker);
                if (nodeId != null) {
                    chosen.setAssignedNodeId(nodeId);
                }
                chosen.setLeaseId(leaseId);
                chosen.setFencingToken(token);
                chosen.setStartedAtEpochMs(chosen.getStartedAtEpochMs() <= 0L
                        ? currentTime : chosen.getStartedAtEpochMs());
                chosen.setUpdatedAtEpochMs(currentTime);
                chosen.setVersion(Math.max(1L, chosen.getVersion()) + 1L);
                if (task != null && (TaskStatus.PLANNED.equals(task.getStatus())
                        || TaskStatus.WAITING.equals(task.getStatus()))) {
                    task.setStatus(TaskStatus.ACTIVE);
                    task.setBlockedReason(null);
                    task.setUpdatedAtEpochMs(currentTime);
                    task.setVersion(Math.max(1L, task.getVersion()) + 1L);
                    eventJournal.addEvent(state, "task.activated", task.getTaskId(),
                            HarnessActor.worker(worker), HarnessSupport.mapOf(
                                    "executionId", chosen.getExecutionId(), "workerId", worker));
                }
                eventJournal.addEvent(state, "execution.claimed", chosen.getExecutionId(),
                        HarnessActor.worker(worker), HarnessSupport.mapOf(
                                "workerId", worker, "leaseId", leaseId, "fencingToken", token));
                return chosen.copy();
            }
        });
    }

    public ExecutionRecord claimExecution(String executionId, String workerId, long leaseDurationMillis) {
        final String executionKey = HarnessSupport.requireText(executionId, "execution id");
        final String worker = HarnessSupport.requireText(workerId, "worker id");
        final long duration = leaseDurationMillis <= 0L ? DEFAULT_LEASE_MILLIS : leaseDurationMillis;
        if (store instanceof HarnessIncrementalStore) {
            return claimExecutionIncremental((HarnessIncrementalStore) store, executionKey, worker, duration);
        }
        final HarnessSupport.ConflictHolder conflict = new HarnessSupport.ConflictHolder();
        ExecutionRecord result = HarnessSupport.write(store, new HarnessSupport.StateCommand<ExecutionRecord>() {
            @Override
            public ExecutionRecord apply(HarnessState state) {
                ExecutionRecord execution = HarnessSupport.requireExecution(state, executionKey);
                if (ExecutionExclusionMatcher.isExcluded(execution, null, worker, null)) {
                    throw new HarnessConflictException(ERROR_SELF_REVIEW_FORBIDDEN,
                            "claimant is excluded from claiming execution: " + executionKey);
                }
                TaskRecord task = execution.getTaskId() == null
                        ? null : state.getTasks().get(execution.getTaskId());
                assertTaskClaimable(state, task, execution.getTaskId(), execution);
                long currentTime = HarnessSupport.now();
                LeaseRecord currentLease = execution.getLeaseId() == null
                        ? null : state.getLeases().get(execution.getLeaseId());
                if (ExecutionStatus.RUNNING.equals(execution.getStatus()) && currentLease != null
                        && !currentLease.isExpired(currentTime)) {
                    if (worker.equals(currentLease.getWorkerId())) {
                        if (!ensureSessionLeaseForRunning(state, execution, currentLease, currentTime)) {
                            conflict.message = "session lease expired and execution was marked UNKNOWN: " + executionKey;
                        }
                        return execution.copy();
                    }
                    throw new HarnessConflictException("execution is already leased by " + currentLease.getWorkerId());
                }
                if (ExecutionStatus.RUNNING.equals(execution.getStatus())
                        && (currentLease == null || currentLease.isExpired(currentTime))) {
                    markExecutionUnknown(state, execution, currentTime,
                            currentLease == null
                                    ? "execution lease is missing; side effects require reconciliation"
                                    : "execution lease expired; side effects require reconciliation",
                            HarnessActor.worker(worker));
                    conflict.message = "execution lease expired and was marked UNKNOWN: " + executionKey;
                    return execution.copy();
                }
                if (ExecutionStatus.UNKNOWN.equals(execution.getStatus())) {
                    throw new HarnessConflictException("execution is UNKNOWN and needs explicit reconciliation: " + executionKey);
                }
                if (ExecutionStatus.WAITING.equals(execution.getStatus())) {
                    throw new HarnessConflictException("execution is waiting for an external wakeup: " + executionKey);
                }
                if (!ExecutionStatus.READY.equals(execution.getStatus())) {
                    throw new HarnessConflictException("execution cannot be claimed from status " + execution.getStatus());
                }
                if (HarnessSupport.trimToNull(execution.getSessionId()) == null) {
                    execution.setSessionId(HarnessSupport.valueOrGenerated(null, "session_"));
                    execution.setUpdatedAtEpochMs(currentTime);
                    execution.setVersion(execution.getVersion() + 1L);
                    eventJournal.addEvent(state, "execution.session_bound", executionKey,
                            HarnessActor.worker(worker), HarnessSupport.mapOf("sessionId", execution.getSessionId()));
                }
                long token = nextFencingToken(state);
                String leaseId = HarnessSupport.valueOrGenerated(null, "lease_");
                LeaseRecord lease = LeaseRecord.builder()
                        .leaseId(leaseId)
                        .executionId(executionKey)
                        .workerId(worker)
                        .fencingToken(token)
                        .acquiredAtEpochMs(currentTime)
                        .expiresAtEpochMs(currentTime + duration)
                        .build();
                acquireSessionLease(state, execution, worker, leaseId, token,
                        currentTime, currentTime + duration);
                state.getLeases().put(leaseId, lease);
                execution.setStatus(ExecutionStatus.RUNNING);
                execution.setWorkerId(worker);
                execution.setLeaseId(leaseId);
                execution.setFencingToken(token);
                execution.setStartedAtEpochMs(execution.getStartedAtEpochMs() <= 0L
                        ? currentTime : execution.getStartedAtEpochMs());
                execution.setUpdatedAtEpochMs(currentTime);
                execution.setVersion(execution.getVersion() + 1L);
                if (task != null) {
                    if (TaskStatus.PLANNED.equals(task.getStatus()) || TaskStatus.WAITING.equals(task.getStatus())) {
                        task.setStatus(TaskStatus.ACTIVE);
                        task.setBlockedReason(null);
                        task.setUpdatedAtEpochMs(currentTime);
                        task.setVersion(task.getVersion() + 1L);
                        eventJournal.addEvent(state, "task.activated", task.getTaskId(),
                                HarnessActor.worker(worker), HarnessSupport.mapOf(
                                        "executionId", executionKey, "workerId", worker));
                    }
                }
                eventJournal.addEvent(state, "execution.claimed", executionKey,
                        HarnessActor.worker(worker), HarnessSupport.mapOf(
                                "workerId", worker, "fencingToken", token));
                return execution.copy();
            }
        });
        if (conflict.message != null) {
            throw new HarnessConflictException(conflict.message);
        }
        return result;
    }

    public ExecutionRecord markExecutionUnknownIfLeaseLost(String executionId,
                                                            String leaseId,
                                                            long fencingToken,
                                                            String workerId,
                                                            String reason) {
        final String executionKey = HarnessSupport.requireText(executionId, "execution id");
        final String leaseKey = HarnessSupport.requireText(leaseId, "lease id");
        final String worker = HarnessSupport.requireText(workerId, "worker id");
        final String unknownReason = HarnessSupport.trimToNull(reason) == null
                ? "execution lease was lost; side effects require reconciliation" : reason.trim();
        if (store instanceof HarnessIncrementalStore) {
            return markExecutionUnknownIfLeaseLostIncremental(
                    (HarnessIncrementalStore) store, executionKey, leaseKey, fencingToken, worker, unknownReason);
        }
        final HarnessSupport.ConflictHolder conflict = new HarnessSupport.ConflictHolder();
        ExecutionRecord result = HarnessSupport.write(store, new HarnessSupport.StateCommand<ExecutionRecord>() {
            @Override
            public ExecutionRecord apply(HarnessState state) {
                ExecutionRecord execution = HarnessSupport.requireExecution(state, executionKey);
                if (!ExecutionStatus.RUNNING.equals(execution.getStatus())) {
                    return execution.copy();
                }
                if (!HarnessSupport.safeEquals(leaseKey, execution.getLeaseId())
                        || execution.getFencingToken() != fencingToken
                        || !HarnessSupport.safeEquals(worker, execution.getWorkerId())) {
                    conflict.message = "execution lease was already fenced or reclaimed: " + executionKey;
                    return execution.copy();
                }
                long currentTime = HarnessSupport.now();
                LeaseRecord lease = state.getLeases().get(leaseKey);
                SessionLeaseRecord sessionLease = execution.getSessionId() == null
                        ? null : state.getSessionLeases().get(execution.getSessionId());
                boolean executionLeaseLost = lease == null || lease.isExpired(currentTime)
                        || lease.getFencingToken() != fencingToken
                        || !HarnessSupport.safeEquals(worker, lease.getWorkerId());
                boolean sessionLeaseLost = execution.getSessionId() != null
                        && (sessionLease == null
                        || !sameSessionLease(sessionLease, execution, leaseKey, fencingToken, worker)
                        || isSessionLeaseExpired(sessionLease, lease, currentTime));
                if (!executionLeaseLost && !sessionLeaseLost) {
                    conflict.message = "execution lease is still active; outcome was not persisted: " + executionKey;
                    return execution.copy();
                }
                markExecutionUnknown(state, execution, currentTime, unknownReason,
                        HarnessActor.worker(worker));
                return execution.copy();
            }
        });
        if (conflict.message != null) {
            throw new HarnessConflictException(conflict.message);
        }
        return result;
    }

    /**
     * Lightweight lease heartbeat renewal that executes ONLY a single
     * {@code UPDATE ai4j_harness_leases SET lease_expires_at = ?, updated_at = ? WHERE ...}
     * on incremental JDBC stores without locking {@code ai4j_harness_heads} or
     * writing {@code ai4j_harness_events}. Expired or stale {@code fencing_token}
     * always fails with error code {@link #ERROR_EPOCH_FENCED}.
     */
    public LeaseHeartbeatResult heartbeatLease(String executionId,
                                               String leaseId,
                                               long fencingToken,
                                               String workerId,
                                               long leaseDurationMillis) {
        final String leaseKey = HarnessSupport.requireText(leaseId, "lease id");
        final String worker = HarnessSupport.requireText(workerId, "worker id");
        final long duration = leaseDurationMillis <= 0L ? DEFAULT_LEASE_MILLIS : leaseDurationMillis;
        if (store instanceof HarnessIncrementalStore) {
            return ((HarnessIncrementalStore) store).heartbeatLease(
                    executionId, leaseKey, fencingToken, worker, duration);
        }
        final String executionKey = HarnessSupport.requireText(executionId, "execution id");
        return HarnessSupport.write(store, new HarnessSupport.StateCommand<LeaseHeartbeatResult>() {
            @Override
            public LeaseHeartbeatResult apply(HarnessState state) {
                ExecutionRecord execution = HarnessSupport.requireExecution(state, executionKey);
                assertLease(state, execution, leaseKey, fencingToken, worker);
                LeaseRecord lease = state.getLeases().get(leaseKey);
                long currentTime = HarnessSupport.now();
                long newExpires = currentTime + duration;
                lease.setExpiresAtEpochMs(newExpires);
                if (!refreshSessionLease(state, execution, lease, currentTime)) {
                    throw new HarnessConflictException(ERROR_EPOCH_FENCED,
                            "execution session lease expired or fenced (EPOCH_FENCED): " + executionKey);
                }
                execution.setUpdatedAtEpochMs(currentTime);
                execution.setVersion(execution.getVersion() + 1L);
                return LeaseHeartbeatResult.builder()
                        .leaseId(leaseKey)
                        .executionId(executionKey)
                        .workerId(worker)
                        .fencingToken(fencingToken)
                        .expiresAtEpochMs(newExpires)
                        .updatedAtEpochMs(currentTime)
                        .build();
            }
        });
    }

    public ExecutionRecord heartbeat(String executionId,
                                     String leaseId,
                                     long fencingToken,
                                     String workerId,
                                     long leaseDurationMillis) {
        final String executionKey = HarnessSupport.requireText(executionId, "execution id");
        final String leaseKey = HarnessSupport.requireText(leaseId, "lease id");
        final String worker = HarnessSupport.requireText(workerId, "worker id");
        final long duration = leaseDurationMillis <= 0L ? DEFAULT_LEASE_MILLIS : leaseDurationMillis;
        if (store instanceof HarnessIncrementalStore) {
            HarnessIncrementalStore inc = (HarnessIncrementalStore) store;
            // Single lightweight UPDATE on ai4j_harness_leases: ZERO events written, ZERO head lock.
            inc.heartbeatLease(executionKey, leaseKey, fencingToken, worker, duration);
            HarnessEntityRecord entity = inc.getEntity(HarnessEntityIndex.TYPE_EXECUTION, executionKey);
            ExecutionRecord execution = entity == null ? null : entity.decode(ExecutionRecord.class);
            if (execution == null) {
                throw new HarnessValidationException("execution not found: " + executionKey);
            }
            return execution.copy();
        }
        return HarnessSupport.write(store, new HarnessSupport.StateCommand<ExecutionRecord>() {
            @Override
            public ExecutionRecord apply(HarnessState state) {
                ExecutionRecord execution = HarnessSupport.requireExecution(state, executionKey);
                assertLease(state, execution, leaseKey, fencingToken, worker);
                LeaseRecord lease = state.getLeases().get(leaseKey);
                long currentTime = HarnessSupport.now();
                lease.setExpiresAtEpochMs(currentTime + duration);
                if (!refreshSessionLease(state, execution, lease, currentTime)) {
                    return execution.copy();
                }
                execution.setUpdatedAtEpochMs(currentTime);
                execution.setVersion(execution.getVersion() + 1L);
                return execution.copy();
            }
        });
    }

    public ExecutionRecord releaseExecution(String executionId,
                                            String leaseId,
                                            long fencingToken,
                                            String workerId) {
        final String executionKey = HarnessSupport.requireText(executionId, "execution id");
        final String leaseKey = HarnessSupport.requireText(leaseId, "lease id");
        final String worker = HarnessSupport.requireText(workerId, "worker id");
        if (store instanceof HarnessIncrementalStore) {
            return releaseExecutionIncremental((HarnessIncrementalStore) store, executionKey, leaseKey, fencingToken, worker);
        }
        return HarnessSupport.write(store, new HarnessSupport.StateCommand<ExecutionRecord>() {
            @Override
            public ExecutionRecord apply(HarnessState state) {
                ExecutionRecord execution = HarnessSupport.requireExecution(state, executionKey);
                assertLease(state, execution, leaseKey, fencingToken, worker);
                LeaseRecord lease = state.getLeases().get(leaseKey);
                long currentTime = HarnessSupport.now();
                lease.setReleasedAtEpochMs(currentTime);
                releaseSessionLease(state, execution, leaseKey, fencingToken, worker, currentTime);
                TaskRecord task = execution.getTaskId() == null
                        ? null : state.getTasks().get(execution.getTaskId());
                boolean cancelled = task != null && TaskStatus.CANCELLED.equals(task.getStatus());
                execution.setStatus(cancelled ? ExecutionStatus.CANCELLED : ExecutionStatus.READY);
                execution.setWorkerId(null);
                execution.setLeaseId(null);
                execution.setFencingToken(0L);
                if (cancelled) {
                    execution.setWaitId(null);
                    execution.setOperationId(null);
                    execution.setError(task.getBlockedReason() == null
                            ? "task was cancelled while the execution was running"
                            : task.getBlockedReason());
                    execution.setFinishedAtEpochMs(currentTime);
                }
                execution.setUpdatedAtEpochMs(currentTime);
                execution.setVersion(execution.getVersion() + 1L);
                eventJournal.addEvent(state, cancelled ? "execution.cancelled" : "execution.requeued",
                        executionKey, HarnessActor.worker(worker),
                        HarnessSupport.mapOf("taskId", execution.getTaskId()));
                return execution.copy();
            }
        });
    }

    public ExecutionRecord reconcileExecution(String executionId,
                                              ExecutionStatus resolution,
                                              String reason,
                                              String outputText,
                                              HarnessActor actor) {
        final String executionKey = HarnessSupport.requireText(executionId, "execution id");
        if (resolution == null || resolution == ExecutionStatus.RUNNING
                || resolution == ExecutionStatus.WAITING
                || resolution == ExecutionStatus.UNKNOWN) {
            throw new HarnessValidationException(
                    "execution reconciliation must resolve to READY, SUCCEEDED, FAILED, or CANCELLED");
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        if (store instanceof HarnessIncrementalStore) {
            return reconcileExecutionIncremental((HarnessIncrementalStore) store, executionKey,
                    resolution, reason, outputText, effectiveActor);
        }
        return HarnessSupport.write(store, new HarnessSupport.StateCommand<ExecutionRecord>() {
            @Override
            public ExecutionRecord apply(HarnessState state) {
                ExecutionRecord execution = HarnessSupport.requireExecution(state, executionKey);
                if (!ExecutionStatus.UNKNOWN.equals(execution.getStatus())) {
                    throw new HarnessConflictException(
                            "only UNKNOWN executions can be reconciled: " + executionKey);
                }
                if (!contract.mayReconcile(effectiveActor, execution, resolution)) {
                    throw new HarnessValidationException("actor is not allowed to reconcile this execution");
                }
                long currentTime = HarnessSupport.now();
                LeaseRecord lease = execution.getLeaseId() == null
                        ? null : state.getLeases().get(execution.getLeaseId());
                releaseSessionLease(state, execution, execution.getLeaseId(),
                        execution.getFencingToken(), execution.getWorkerId(), currentTime);
                if (lease != null) {
                    lease.setReleasedAtEpochMs(currentTime);
                }
                execution.setStatus(resolution);
                execution.setWorkerId(null);
                execution.setLeaseId(null);
                execution.setFencingToken(0L);
                execution.setWaitId(null);
                execution.setOperationId(null);
                if (outputText != null) {
                    execution.setOutputText(outputText);
                }
                execution.setError(ExecutionStatus.SUCCEEDED.equals(resolution) ? null : reason);
                execution.setFinishedAtEpochMs(isTerminalExecution(resolution) ? currentTime : 0L);
                execution.setUpdatedAtEpochMs(currentTime);
                execution.setVersion(execution.getVersion() + 1L);
                TaskRecord task = execution.getTaskId() == null
                        ? null : state.getTasks().get(execution.getTaskId());
                if (task != null) {
                    task.setLastExecutionId(executionKey);
                    if (!TaskStatus.DONE.equals(task.getStatus())
                            && !TaskStatus.CANCELLED.equals(task.getStatus())
                            && !TaskStatus.IN_REVIEW.equals(task.getStatus())) {
                        task.setStatus(TaskStatus.ACTIVE);
                        task.setBlockedReason(null);
                        task.setUpdatedAtEpochMs(currentTime);
                        task.setVersion(task.getVersion() + 1L);
                    }
                    eventJournal.addEvent(state, "task.reconciled", task.getTaskId(), effectiveActor,
                            HarnessSupport.mapOf("executionId", executionKey, "resolution", resolution));
                }
                eventJournal.addEvent(state, "execution.reconciled", executionKey, effectiveActor,
                        HarnessSupport.mapOf("resolution", resolution, "reason", reason));
                return execution.copy();
            }
        });
    }

    /**
     * Safely reclaims expired active orphan leases and either re-queues their
     * executions to {@code READY} (with a fresh dispatch slot so the next claim
     * receives a strictly higher {@code fencing_token}) or marks them
     * {@code UNKNOWN} for explicit operator reconciliation.
     */
    public LeaseReclaimResult reclaimExpiredLeases(long nowEpochMs,
                                                   final boolean requeueReady,
                                                   int limit,
                                                   HarnessActor actor) {
        final long effectiveNow = nowEpochMs <= 0L ? HarnessSupport.now() : nowEpochMs;
        final int effectiveLimit = limit <= 0 ? 50 : limit;
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);

        if (store instanceof HarnessIncrementalStore) {
            final HarnessIncrementalStore inc = (HarnessIncrementalStore) store;
            final List<ClaimedLeaseSlot> releasedSlots = inc.releaseExpiredActiveLeases(effectiveNow, effectiveLimit);
            if (releasedSlots.isEmpty()) {
                return LeaseReclaimResult.builder().build();
            }
            return inc.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<LeaseReclaimResult>() {
                @Override
                public LeaseReclaimResult execute(HarnessIncrementalStore.WriteContext ctx) {
                    List<String> leaseIds = new ArrayList<String>();
                    List<String> execIds = new ArrayList<String>();
                    List<String> requeuedIds = new ArrayList<String>();
                    List<String> fencedWorkers = new ArrayList<String>();
                    int markedUnknown = 0;

                    for (ClaimedLeaseSlot slot : releasedSlots) {
                        leaseIds.add(slot.getLeaseId());
                        if (slot.getWorkerId() != null) {
                            fencedWorkers.add(slot.getWorkerId());
                        }
                        HarnessEntityRecord execRow = ctx.getEntity(
                                HarnessEntityIndex.TYPE_EXECUTION, slot.getExecutionId());
                        ExecutionRecord execution = execRow == null ? null : execRow.decode(ExecutionRecord.class);
                        if (execution == null || !ExecutionStatus.RUNNING.equals(execution.getStatus())
                                || !HarnessSupport.safeEquals(slot.getLeaseId(), execution.getLeaseId())
                                || execution.getFencingToken() != slot.getFencingToken()) {
                            continue;
                        }
                        execIds.add(execution.getExecutionId());
                        releaseSessionLeaseIncremental(ctx, execution, slot.getLeaseId(),
                                slot.getFencingToken(), slot.getWorkerId(), effectiveNow);
                        cancelOpenWaitsIncremental(ctx, execution.getExecutionId(),
                                "orphan execution lease expired and was reclaimed",
                                effectiveActor, effectiveNow);

                        HarnessEntityRecord taskRow = execution.getTaskId() == null ? null
                                : ctx.getEntity(HarnessEntityIndex.TYPE_TASK, execution.getTaskId());
                        TaskRecord task = taskRow == null ? null : taskRow.decode(TaskRecord.class);
                        boolean canRequeue = requeueReady && !isTaskClaimBlockedIncremental(ctx, task, execution);
                        if (canRequeue) {
                            long expectedExecVer = execRow.getEntityVersion();
                            long nextExecVer = Math.max(Math.max(1L, execution.getVersion()) + 1L,
                                    expectedExecVer + 1L);
                            execution.setStatus(ExecutionStatus.READY);
                            execution.setWorkerId(null);
                            execution.setLeaseId(null);
                            execution.setFencingToken(0L);
                            execution.setWaitId(null);
                            execution.setOperationId(null);
                            execution.setUpdatedAtEpochMs(effectiveNow);
                            execution.setVersion(nextExecVer);
                            HarnessEntityRecord updatedExec = HarnessEntityIndex.fromExecution(
                                    ctx.getTenantId(), ctx.getHarnessId(), execution);
                            updatedExec.setEntityVersion(nextExecVer);
                            ctx.updateEntityOptimistic(updatedExec, expectedExecVer);
                            ctx.enqueueReadyLease(execution.getExecutionId(), execution.getTaskId(),
                                    execution.getScopeKey(), execution.getTargetNodeId(),
                                    execution.getPriority(), execution.getRequiredTags());
                            ctx.appendEvent("lease.reclaimed", HarnessEntityIndex.TYPE_EXECUTION,
                                    execution.getExecutionId(), nextExecVer,
                                    HarnessSupport.actorKey(effectiveActor, defaultActor),
                                    HarnessSupport.mapOf("requeued", Boolean.TRUE,
                                            "previousLeaseId", slot.getLeaseId(),
                                            "previousWorkerId", slot.getWorkerId(),
                                            "previousFencingToken", slot.getFencingToken()),
                                    updatedExec.getPayloadJson(), null);
                            requeuedIds.add(execution.getExecutionId());
                        } else {
                            markExecutionUnknownIncremental(ctx, execRow, execution, taskRow, task,
                                    effectiveNow,
                                    "orphan execution lease expired and was reclaimed for reconciliation",
                                    effectiveActor);
                            markedUnknown++;
                        }
                    }

                    return LeaseReclaimResult.builder()
                            .reclaimedCount(leaseIds.size())
                            .requeuedCount(requeuedIds.size())
                            .markedUnknownCount(markedUnknown)
                            .reclaimedLeaseIds(leaseIds)
                            .reclaimedExecutionIds(execIds)
                            .requeuedExecutionIds(requeuedIds)
                            .fencedWorkerIds(fencedWorkers)
                            .build();
                }
            });
        }

        return HarnessSupport.write(store, new HarnessSupport.StateCommand<LeaseReclaimResult>() {
            @Override
            public LeaseReclaimResult apply(HarnessState state) {
                List<String> leaseIds = new ArrayList<String>();
                List<String> execIds = new ArrayList<String>();
                List<String> requeuedIds = new ArrayList<String>();
                List<String> fencedWorkers = new ArrayList<String>();
                int markedUnknown = 0;

                for (LeaseRecord lease : state.getLeases().values()) {
                    if (leaseIds.size() >= effectiveLimit) {
                        break;
                    }
                    if (lease == null || lease.getReleasedAtEpochMs() > 0L
                            || lease.getExpiresAtEpochMs() > effectiveNow) {
                        continue;
                    }
                    lease.setReleasedAtEpochMs(effectiveNow);
                    leaseIds.add(lease.getLeaseId());
                    if (lease.getWorkerId() != null) {
                        fencedWorkers.add(lease.getWorkerId());
                    }
                    ExecutionRecord execution = lease.getExecutionId() == null ? null
                            : state.getExecutions().get(lease.getExecutionId());
                    if (execution == null || !ExecutionStatus.RUNNING.equals(execution.getStatus())
                            || !HarnessSupport.safeEquals(lease.getLeaseId(), execution.getLeaseId())
                            || execution.getFencingToken() != lease.getFencingToken()) {
                        continue;
                    }
                    execIds.add(execution.getExecutionId());
                    TaskRecord task = execution.getTaskId() == null ? null : state.getTasks().get(execution.getTaskId());
                    if (requeueReady && !isTaskClaimBlocked(state, task, execution)) {
                        releaseSessionLease(state, execution, lease.getLeaseId(),
                                lease.getFencingToken(), lease.getWorkerId(), effectiveNow);
                        cancelOpenWaitsForExecution(state, execution.getExecutionId(),
                                "orphan execution lease expired and was reclaimed", effectiveActor, effectiveNow);
                        execution.setStatus(ExecutionStatus.READY);
                        execution.setWorkerId(null);
                        execution.setLeaseId(null);
                        execution.setFencingToken(0L);
                        execution.setWaitId(null);
                        execution.setOperationId(null);
                        execution.setUpdatedAtEpochMs(effectiveNow);
                        execution.setVersion(Math.max(1L, execution.getVersion()) + 1L);
                        eventJournal.addEvent(state, "lease.reclaimed", execution.getExecutionId(), effectiveActor,
                                HarnessSupport.mapOf("requeued", Boolean.TRUE,
                                        "previousLeaseId", lease.getLeaseId(),
                                        "previousWorkerId", lease.getWorkerId(),
                                        "previousFencingToken", lease.getFencingToken()));
                        requeuedIds.add(execution.getExecutionId());
                    } else {
                        markExecutionUnknown(state, execution, effectiveNow,
                                "orphan execution lease expired and was reclaimed for reconciliation", effectiveActor);
                        markedUnknown++;
                    }
                }
                return LeaseReclaimResult.builder()
                        .reclaimedCount(leaseIds.size())
                        .requeuedCount(requeuedIds.size())
                        .markedUnknownCount(markedUnknown)
                        .reclaimedLeaseIds(leaseIds)
                        .reclaimedExecutionIds(execIds)
                        .requeuedExecutionIds(requeuedIds)
                        .fencedWorkerIds(fencedWorkers)
                        .build();
            }
        });
    }

    // ---- Incremental (Zero-Full-State) Implementations ----

    private ExecutionRecord activateClaimedSlotIncremental(HarnessIncrementalStore inc,
                                                           final ClaimedLeaseSlot slot,
                                                           final String worker,
                                                           final String nodeId,
                                                           final String explicitActorId) {
        return inc.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<ExecutionRecord>() {
            @Override
            public ExecutionRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                HarnessEntityRecord execRow = ctx.getEntity(
                        HarnessEntityIndex.TYPE_EXECUTION, slot.getExecutionId());
                ExecutionRecord execution = execRow == null ? null : execRow.decode(ExecutionRecord.class);
                if (execution == null || !ExecutionStatus.READY.equals(execution.getStatus())) {
                    return null;
                }
                String effectiveNode = nodeId != null ? nodeId : slot.getNodeId();
                if (ExecutionExclusionMatcher.isExcluded(execution, effectiveNode, worker, explicitActorId)) {
                    throw new ExcludedClaimantSignal();
                }
                HarnessEntityRecord taskRow = execution.getTaskId() == null ? null
                        : ctx.getEntity(HarnessEntityIndex.TYPE_TASK, execution.getTaskId());
                TaskRecord task = taskRow == null ? null : taskRow.decode(TaskRecord.class);
                if (isTaskClaimBlockedIncremental(ctx, task, execution)) {
                    return null;
                }
                long currentTime = slot.getAcquiredAtEpochMs() > 0L ? slot.getAcquiredAtEpochMs() : HarnessSupport.now();
                long expectedExecVer = execRow.getEntityVersion();
                long nextExecVer = Math.max(Math.max(1L, execution.getVersion()), expectedExecVer);

                if (HarnessSupport.trimToNull(execution.getSessionId()) == null) {
                    execution.setSessionId(HarnessSupport.valueOrGenerated(null, "session_"));
                    nextExecVer++;
                    execution.setUpdatedAtEpochMs(currentTime);
                    execution.setVersion(nextExecVer);
                    ctx.appendEvent("execution.session_bound", HarnessEntityIndex.TYPE_EXECUTION,
                            execution.getExecutionId(), nextExecVer,
                            HarnessSupport.actorKey(HarnessActor.worker(worker), defaultActor),
                            HarnessSupport.mapOf("sessionId", execution.getSessionId()), null, null);
                }
                acquireSessionLeaseIncremental(ctx, execution, worker, slot.getLeaseId(),
                        slot.getFencingToken(), currentTime, slot.getExpiresAtEpochMs());

                nextExecVer++;
                execution.setStatus(ExecutionStatus.RUNNING);
                execution.setWorkerId(worker);
                if (slot.getNodeId() != null) {
                    execution.setAssignedNodeId(slot.getNodeId());
                }
                execution.setLeaseId(slot.getLeaseId());
                execution.setFencingToken(slot.getFencingToken());
                execution.setStartedAtEpochMs(execution.getStartedAtEpochMs() <= 0L
                        ? currentTime : execution.getStartedAtEpochMs());
                execution.setUpdatedAtEpochMs(currentTime);
                execution.setVersion(nextExecVer);
                HarnessEntityRecord updatedExec = HarnessEntityIndex.fromExecution(
                        ctx.getTenantId(), ctx.getHarnessId(), execution);
                updatedExec.setEntityVersion(nextExecVer);
                ctx.updateEntityOptimistic(updatedExec, expectedExecVer);

                HarnessEntityRecord updatedTask = null;
                if (task != null && (TaskStatus.PLANNED.equals(task.getStatus())
                        || TaskStatus.WAITING.equals(task.getStatus()))) {
                    long expectedTaskVer = taskRow.getEntityVersion();
                    long nextTaskVer = Math.max(Math.max(1L, task.getVersion()) + 1L, expectedTaskVer + 1L);
                    task.setStatus(TaskStatus.ACTIVE);
                    task.setBlockedReason(null);
                    task.setUpdatedAtEpochMs(currentTime);
                    task.setVersion(nextTaskVer);
                    updatedTask = HarnessEntityIndex.fromTask(
                            ctx.getTenantId(), ctx.getHarnessId(), task);
                    updatedTask.setEntityVersion(nextTaskVer);
                    ctx.updateEntityOptimistic(updatedTask, expectedTaskVer);
                }

                String actorKey = HarnessSupport.actorKey(HarnessActor.worker(worker), defaultActor);
                ctx.appendEvent("execution.claimed", HarnessEntityIndex.TYPE_EXECUTION,
                        execution.getExecutionId(), nextExecVer,
                        actorKey,
                        HarnessSupport.mapOf("workerId", worker,
                                "leaseId", slot.getLeaseId(),
                                "fencingToken", slot.getFencingToken()),
                        updatedExec.getPayloadJson(), null);
                if (updatedTask != null) {
                    ctx.appendEvent("task.activated", HarnessEntityIndex.TYPE_TASK,
                            task.getTaskId(), updatedTask.getEntityVersion(), actorKey,
                            HarnessSupport.mapOf("executionId", execution.getExecutionId(), "workerId", worker),
                            updatedTask.getPayloadJson(), null);
                }
                return execution.copy();
            }
        });
    }

    private ExecutionRecord claimExecutionIncremental(HarnessIncrementalStore inc,
                                                      final String executionKey,
                                                      final String worker,
                                                      final long duration) {
        final HarnessSupport.ConflictHolder conflict = new HarnessSupport.ConflictHolder();
        ExecutionRecord result = inc.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<ExecutionRecord>() {
                    @Override
                    public ExecutionRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        HarnessEntityRecord execRow = ctx.getEntity(
                                HarnessEntityIndex.TYPE_EXECUTION, executionKey);
                        ExecutionRecord execution = execRow == null ? null : execRow.decode(ExecutionRecord.class);
                        if (execution == null) {
                            throw new HarnessValidationException("execution not found: " + executionKey);
                        }
                        if (ExecutionExclusionMatcher.isExcluded(execution, null, worker, null)) {
                            throw new HarnessConflictException(ERROR_SELF_REVIEW_FORBIDDEN,
                                    "claimant is excluded from claiming execution: " + executionKey);
                        }
                        HarnessEntityRecord taskRow = execution.getTaskId() == null ? null
                                : ctx.getEntity(HarnessEntityIndex.TYPE_TASK, execution.getTaskId());
                        TaskRecord task = taskRow == null ? null : taskRow.decode(TaskRecord.class);
                        assertTaskClaimableIncremental(ctx, task, execution.getTaskId(), execution);

                        long currentTime = HarnessSupport.now();
                        LeaseRecord currentLease = execution.getLeaseId() == null
                                ? null : ctx.getLease(execution.getLeaseId());
                        if (ExecutionStatus.RUNNING.equals(execution.getStatus()) && currentLease != null
                                && !currentLease.isExpired(currentTime)) {
                            if (worker.equals(currentLease.getWorkerId())) {
                                if (!ensureSessionLeaseForRunningIncremental(ctx, execRow, execution,
                                        taskRow, task, currentLease, currentTime)) {
                                    conflict.message = "session lease expired and execution was marked UNKNOWN: "
                                            + executionKey;
                                }
                                return execution.copy();
                            }
                            throw new HarnessConflictException("execution is already leased by "
                                    + currentLease.getWorkerId());
                        }
                        if (ExecutionStatus.RUNNING.equals(execution.getStatus())
                                && (currentLease == null || currentLease.isExpired(currentTime))) {
                            markExecutionUnknownIncremental(ctx, execRow, execution, taskRow, task, currentTime,
                                    currentLease == null
                                            ? "execution lease is missing; side effects require reconciliation"
                                            : "execution lease expired; side effects require reconciliation",
                                    HarnessActor.worker(worker));
                            conflict.message = "execution lease expired and was marked UNKNOWN: " + executionKey;
                            return execution.copy();
                        }
                        if (ExecutionStatus.UNKNOWN.equals(execution.getStatus())) {
                            throw new HarnessConflictException(
                                    "execution is UNKNOWN and needs explicit reconciliation: " + executionKey);
                        }
                        if (ExecutionStatus.WAITING.equals(execution.getStatus())) {
                            throw new HarnessConflictException(
                                    "execution is waiting for an external wakeup: " + executionKey);
                        }
                        if (!ExecutionStatus.READY.equals(execution.getStatus())) {
                            throw new HarnessConflictException(
                                    "execution cannot be claimed from status " + execution.getStatus());
                        }

                        ctx.releaseReadyLeasesForExecution(executionKey, currentTime);

                        long expectedExecVer = execRow.getEntityVersion();
                        long nextExecVer = Math.max(Math.max(1L, execution.getVersion()), expectedExecVer);
                        if (HarnessSupport.trimToNull(execution.getSessionId()) == null) {
                            execution.setSessionId(HarnessSupport.valueOrGenerated(null, "session_"));
                            nextExecVer++;
                            execution.setUpdatedAtEpochMs(currentTime);
                            execution.setVersion(nextExecVer);
                            ctx.appendEvent("execution.session_bound", HarnessEntityIndex.TYPE_EXECUTION,
                                    executionKey, nextExecVer,
                                    HarnessSupport.actorKey(HarnessActor.worker(worker), defaultActor),
                                    HarnessSupport.mapOf("sessionId", execution.getSessionId()), null, null);
                        }
                        long token = ctx.nextFencingTokenForExecution(executionKey);
                        String leaseId = HarnessSupport.valueOrGenerated(null, "lease_");
                        LeaseRecord lease = LeaseRecord.builder()
                                .leaseId(leaseId)
                                .executionId(executionKey)
                                .workerId(worker)
                                .fencingToken(token)
                                .acquiredAtEpochMs(currentTime)
                                .expiresAtEpochMs(currentTime + duration)
                                .build();
                        acquireSessionLeaseIncremental(ctx, execution, worker, leaseId, token,
                                currentTime, currentTime + duration);
                        ctx.upsertLease(lease, execution.getTaskId(), execution.getScopeKey(),
                                execution.getAssignedNodeId(), execution.getPriority(), execution.getRequiredTags());

                        nextExecVer++;
                        execution.setStatus(ExecutionStatus.RUNNING);
                        execution.setWorkerId(worker);
                        execution.setLeaseId(leaseId);
                        execution.setFencingToken(token);
                        execution.setStartedAtEpochMs(execution.getStartedAtEpochMs() <= 0L
                                ? currentTime : execution.getStartedAtEpochMs());
                        execution.setUpdatedAtEpochMs(currentTime);
                        execution.setVersion(nextExecVer);
                        HarnessEntityRecord updatedExec = HarnessEntityIndex.fromExecution(
                                ctx.getTenantId(), ctx.getHarnessId(), execution);
                        updatedExec.setEntityVersion(nextExecVer);
                        ctx.updateEntityOptimistic(updatedExec, expectedExecVer);

                        HarnessEntityRecord updatedTask = null;
                        if (task != null && (TaskStatus.PLANNED.equals(task.getStatus())
                                || TaskStatus.WAITING.equals(task.getStatus()))) {
                            long expectedTaskVer = taskRow.getEntityVersion();
                            long nextTaskVer = Math.max(Math.max(1L, task.getVersion()) + 1L, expectedTaskVer + 1L);
                            task.setStatus(TaskStatus.ACTIVE);
                            task.setBlockedReason(null);
                            task.setUpdatedAtEpochMs(currentTime);
                            task.setVersion(nextTaskVer);
                            updatedTask = HarnessEntityIndex.fromTask(
                                    ctx.getTenantId(), ctx.getHarnessId(), task);
                            updatedTask.setEntityVersion(nextTaskVer);
                            ctx.updateEntityOptimistic(updatedTask, expectedTaskVer);
                        }
                        String actorKey = HarnessSupport.actorKey(HarnessActor.worker(worker), defaultActor);
                        ctx.appendEvent("execution.claimed", HarnessEntityIndex.TYPE_EXECUTION,
                                executionKey, nextExecVer,
                                actorKey,
                                HarnessSupport.mapOf("workerId", worker, "fencingToken", token),
                                updatedExec.getPayloadJson(), null);
                        if (updatedTask != null) {
                            ctx.appendEvent("task.activated", HarnessEntityIndex.TYPE_TASK,
                                    task.getTaskId(), updatedTask.getEntityVersion(), actorKey,
                                    HarnessSupport.mapOf("executionId", executionKey, "workerId", worker),
                                    updatedTask.getPayloadJson(), null);
                        }
                        return execution.copy();
                    }
                });
        if (conflict.message != null) {
            throw new HarnessConflictException(conflict.message);
        }
        return result;
    }

    private ExecutionRecord markExecutionUnknownIfLeaseLostIncremental(HarnessIncrementalStore inc,
                                                                       final String executionKey,
                                                                       final String leaseKey,
                                                                       final long fencingToken,
                                                                       final String worker,
                                                                       final String unknownReason) {
        final HarnessSupport.ConflictHolder conflict = new HarnessSupport.ConflictHolder();
        ExecutionRecord result = inc.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<ExecutionRecord>() {
                    @Override
                    public ExecutionRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        HarnessEntityRecord execRow = ctx.getEntity(
                                HarnessEntityIndex.TYPE_EXECUTION, executionKey);
                        ExecutionRecord execution = execRow == null ? null : execRow.decode(ExecutionRecord.class);
                        if (execution == null) {
                            throw new HarnessValidationException("execution not found: " + executionKey);
                        }
                        if (!ExecutionStatus.RUNNING.equals(execution.getStatus())) {
                            return execution.copy();
                        }
                        if (!HarnessSupport.safeEquals(leaseKey, execution.getLeaseId())
                                || execution.getFencingToken() != fencingToken
                                || !HarnessSupport.safeEquals(worker, execution.getWorkerId())) {
                            conflict.message = "execution lease was already fenced or reclaimed: " + executionKey;
                            return execution.copy();
                        }
                        long currentTime = HarnessSupport.now();
                        LeaseRecord lease = ctx.getLease(leaseKey);
                        SessionLeaseRecord sessionLease = execution.getSessionId() == null ? null
                                : ctx.getEntityAs(HarnessEntityIndex.TYPE_SESSION_LEASE,
                                        execution.getSessionId(), SessionLeaseRecord.class);
                        boolean executionLeaseLost = lease == null || lease.isExpired(currentTime)
                                || lease.getFencingToken() != fencingToken
                                || !HarnessSupport.safeEquals(worker, lease.getWorkerId());
                        boolean sessionLeaseLost = execution.getSessionId() != null
                                && (sessionLease == null
                                || !sameSessionLease(sessionLease, execution, leaseKey, fencingToken, worker)
                                || isSessionLeaseExpired(sessionLease, lease, currentTime));
                        if (!executionLeaseLost && !sessionLeaseLost) {
                            conflict.message = "execution lease is still active; outcome was not persisted: "
                                    + executionKey;
                            return execution.copy();
                        }
                        HarnessEntityRecord taskRow = execution.getTaskId() == null ? null
                                : ctx.getEntity(HarnessEntityIndex.TYPE_TASK, execution.getTaskId());
                        TaskRecord task = taskRow == null ? null : taskRow.decode(TaskRecord.class);
                        markExecutionUnknownIncremental(ctx, execRow, execution, taskRow, task,
                                currentTime, unknownReason, HarnessActor.worker(worker));
                        return execution.copy();
                    }
                });
        if (conflict.message != null) {
            throw new HarnessConflictException(conflict.message);
        }
        return result;
    }

    private ExecutionRecord releaseExecutionIncremental(HarnessIncrementalStore inc,
                                                        final String executionKey,
                                                        final String leaseKey,
                                                        final long fencingToken,
                                                        final String worker) {
        return inc.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<ExecutionRecord>() {
            @Override
            public ExecutionRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                HarnessEntityRecord execRow = ctx.getEntity(HarnessEntityIndex.TYPE_EXECUTION, executionKey);
                ExecutionRecord execution = execRow == null ? null : execRow.decode(ExecutionRecord.class);
                if (execution == null) {
                    throw new HarnessValidationException("execution not found: " + executionKey);
                }
                LeaseRecord lease = assertLeaseIncremental(ctx, execution, leaseKey, fencingToken, worker);
                long currentTime = HarnessSupport.now();
                lease.setReleasedAtEpochMs(currentTime);
                ctx.upsertLease(lease, execution.getTaskId(), execution.getScopeKey(),
                        execution.getAssignedNodeId(), execution.getPriority(), execution.getRequiredTags());
                releaseSessionLeaseIncremental(ctx, execution, leaseKey, fencingToken, worker, currentTime);

                TaskRecord task = execution.getTaskId() == null ? null
                        : ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, execution.getTaskId(), TaskRecord.class);
                boolean cancelled = task != null && TaskStatus.CANCELLED.equals(task.getStatus());
                long expectedExecVer = execRow.getEntityVersion();
                long nextExecVer = Math.max(Math.max(1L, execution.getVersion()) + 1L, expectedExecVer + 1L);
                execution.setStatus(cancelled ? ExecutionStatus.CANCELLED : ExecutionStatus.READY);
                execution.setWorkerId(null);
                execution.setLeaseId(null);
                execution.setFencingToken(0L);
                if (cancelled) {
                    execution.setWaitId(null);
                    execution.setOperationId(null);
                    execution.setError(task.getBlockedReason() == null
                            ? "task was cancelled while the execution was running"
                            : task.getBlockedReason());
                    execution.setFinishedAtEpochMs(currentTime);
                }
                execution.setUpdatedAtEpochMs(currentTime);
                execution.setVersion(nextExecVer);
                HarnessEntityRecord updatedExec = HarnessEntityIndex.fromExecution(
                        ctx.getTenantId(), ctx.getHarnessId(), execution);
                updatedExec.setEntityVersion(nextExecVer);
                ctx.updateEntityOptimistic(updatedExec, expectedExecVer);

                if (!cancelled && !isTaskClaimBlockedIncremental(ctx, task, execution)) {
                    ctx.enqueueReadyLease(executionKey, execution.getTaskId(), execution.getScopeKey(),
                            execution.getTargetNodeId(), execution.getPriority(), execution.getRequiredTags());
                }
                ctx.appendEvent(cancelled ? "execution.cancelled" : "execution.requeued",
                        HarnessEntityIndex.TYPE_EXECUTION, executionKey, nextExecVer,
                        HarnessSupport.actorKey(HarnessActor.worker(worker), defaultActor),
                        HarnessSupport.mapOf("taskId", execution.getTaskId()),
                        updatedExec.getPayloadJson(), null);
                return execution.copy();
            }
        });
    }

    private ExecutionRecord reconcileExecutionIncremental(HarnessIncrementalStore inc,
                                                          final String executionKey,
                                                          final ExecutionStatus resolution,
                                                          final String reason,
                                                          final String outputText,
                                                          final HarnessActor effectiveActor) {
        return inc.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<ExecutionRecord>() {
            @Override
            public ExecutionRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                HarnessEntityRecord execRow = ctx.getEntity(HarnessEntityIndex.TYPE_EXECUTION, executionKey);
                ExecutionRecord execution = execRow == null ? null : execRow.decode(ExecutionRecord.class);
                if (execution == null) {
                    throw new HarnessValidationException("execution not found: " + executionKey);
                }
                if (!ExecutionStatus.UNKNOWN.equals(execution.getStatus())) {
                    throw new HarnessConflictException(
                            "only UNKNOWN executions can be reconciled: " + executionKey);
                }
                if (!contract.mayReconcile(effectiveActor, execution, resolution)) {
                    throw new HarnessValidationException("actor is not allowed to reconcile this execution");
                }
                long currentTime = HarnessSupport.now();
                LeaseRecord lease = execution.getLeaseId() == null ? null : ctx.getLease(execution.getLeaseId());
                releaseSessionLeaseIncremental(ctx, execution, execution.getLeaseId(),
                        execution.getFencingToken(), execution.getWorkerId(), currentTime);
                if (lease != null && lease.getReleasedAtEpochMs() <= 0L) {
                    lease.setReleasedAtEpochMs(currentTime);
                    ctx.upsertLease(lease, execution.getTaskId(), execution.getScopeKey(),
                            execution.getAssignedNodeId(), execution.getPriority(), execution.getRequiredTags());
                }
                long expectedExecVer = execRow.getEntityVersion();
                long nextExecVer = Math.max(Math.max(1L, execution.getVersion()) + 1L, expectedExecVer + 1L);
                execution.setStatus(resolution);
                execution.setWorkerId(null);
                execution.setLeaseId(null);
                execution.setFencingToken(0L);
                execution.setWaitId(null);
                execution.setOperationId(null);
                if (outputText != null) {
                    execution.setOutputText(outputText);
                }
                execution.setError(ExecutionStatus.SUCCEEDED.equals(resolution) ? null : reason);
                execution.setFinishedAtEpochMs(isTerminalExecution(resolution) ? currentTime : 0L);
                execution.setUpdatedAtEpochMs(currentTime);
                execution.setVersion(nextExecVer);
                HarnessEntityRecord updatedExec = HarnessEntityIndex.fromExecution(
                        ctx.getTenantId(), ctx.getHarnessId(), execution);
                updatedExec.setEntityVersion(nextExecVer);
                ctx.updateEntityOptimistic(updatedExec, expectedExecVer);

                HarnessEntityRecord taskRow = execution.getTaskId() == null ? null
                        : ctx.getEntity(HarnessEntityIndex.TYPE_TASK, execution.getTaskId());
                TaskRecord task = taskRow == null ? null : taskRow.decode(TaskRecord.class);
                if (task != null) {
                    long expectedTaskVer = taskRow.getEntityVersion();
                    long nextTaskVer = Math.max(Math.max(1L, task.getVersion()) + 1L, expectedTaskVer + 1L);
                    task.setLastExecutionId(executionKey);
                    if (!TaskStatus.DONE.equals(task.getStatus())
                            && !TaskStatus.CANCELLED.equals(task.getStatus())
                            && !TaskStatus.IN_REVIEW.equals(task.getStatus())) {
                        task.setStatus(TaskStatus.ACTIVE);
                        task.setBlockedReason(null);
                    }
                    task.setUpdatedAtEpochMs(currentTime);
                    task.setVersion(nextTaskVer);
                    HarnessEntityRecord updatedTask = HarnessEntityIndex.fromTask(
                            ctx.getTenantId(), ctx.getHarnessId(), task);
                    updatedTask.setEntityVersion(nextTaskVer);
                    ctx.updateEntityOptimistic(updatedTask, expectedTaskVer);
                    ctx.appendEvent("task.reconciled", HarnessEntityIndex.TYPE_TASK, task.getTaskId(), nextTaskVer,
                            HarnessSupport.actorKey(effectiveActor, defaultActor),
                            HarnessSupport.mapOf("executionId", executionKey, "resolution", resolution),
                            updatedTask.getPayloadJson(), null);
                }
                if (ExecutionStatus.READY.equals(resolution) && !isTaskClaimBlockedIncremental(ctx, task, execution)) {
                    ctx.enqueueReadyLease(executionKey, execution.getTaskId(), execution.getScopeKey(),
                            execution.getTargetNodeId(), execution.getPriority(), execution.getRequiredTags());
                }
                ctx.appendEvent("execution.reconciled", HarnessEntityIndex.TYPE_EXECUTION, executionKey, nextExecVer,
                        HarnessSupport.actorKey(effectiveActor, defaultActor),
                        HarnessSupport.mapOf("resolution", resolution, "reason", reason),
                        updatedExec.getPayloadJson(), null);
                return execution.copy();
            }
        });
    }

    // ---- Shared Lease Fencing & Incremental Helpers ----

    LeaseRecord assertLeaseIncremental(HarnessIncrementalStore.ReadContext ctx,
                                       ExecutionRecord execution,
                                       String leaseId,
                                       long fencingToken,
                                       String workerId) {
        if (leaseId == null || execution.getLeaseId() == null || !leaseId.equals(execution.getLeaseId())
                || execution.getFencingToken() != fencingToken || workerId == null
                || !workerId.equals(execution.getWorkerId())) {
            throw new HarnessConflictException(ERROR_EPOCH_FENCED,
                    "stale execution lease or fencing token (EPOCH_FENCED): " + execution.getExecutionId());
        }
        LeaseRecord lease = ctx.getLease(leaseId);
        if (lease == null || lease.isExpired(HarnessSupport.now()) || lease.getFencingToken() != fencingToken
                || !workerId.equals(lease.getWorkerId())) {
            throw new HarnessConflictException(ERROR_EPOCH_FENCED,
                    "execution lease is expired or fenced (EPOCH_FENCED): " + execution.getExecutionId());
        }
        return lease;
    }

    void assertLease(HarnessState state,
                     ExecutionRecord execution,
                     String leaseId,
                     long fencingToken,
                     String workerId) {
        if (leaseId == null || execution.getLeaseId() == null || !leaseId.equals(execution.getLeaseId())
                || execution.getFencingToken() != fencingToken || workerId == null
                || !workerId.equals(execution.getWorkerId())) {
            throw new HarnessConflictException(ERROR_EPOCH_FENCED,
                    "stale execution lease or fencing token (EPOCH_FENCED): " + execution.getExecutionId());
        }
        LeaseRecord lease = state.getLeases().get(leaseId);
        if (lease == null || lease.isExpired(HarnessSupport.now()) || lease.getFencingToken() != fencingToken
                || !workerId.equals(lease.getWorkerId())) {
            throw new HarnessConflictException(ERROR_EPOCH_FENCED,
                    "execution lease is expired or fenced (EPOCH_FENCED): " + execution.getExecutionId());
        }
    }

    void releaseSessionLeaseIncremental(HarnessIncrementalStore.WriteContext ctx,
                                        ExecutionRecord execution,
                                        String leaseId,
                                        long fencingToken,
                                        String workerId,
                                        long releasedAt) {
        String sessionId = execution == null ? null : HarnessSupport.trimToNull(execution.getSessionId());
        if (sessionId == null) {
            return;
        }
        SessionLeaseRecord current = ctx.getEntityAs(
                HarnessEntityIndex.TYPE_SESSION_LEASE, sessionId, SessionLeaseRecord.class);
        if (current == null || !sameSessionLease(current, execution, leaseId, fencingToken, workerId)) {
            return;
        }
        current.setReleasedAtEpochMs(releasedAt);
        HarnessEntityRecord entity = HarnessEntityIndex.fromSessionLease(ctx.getTenantId(), ctx.getHarnessId(), current);
        ctx.upsertEntity(entity);
        ctx.appendEvent("session.lease_released", HarnessEntityIndex.TYPE_SESSION_LEASE, sessionId, 1L,
                HarnessSupport.actorKey(HarnessActor.worker(workerId == null ? "unknown" : workerId), defaultActor),
                HarnessSupport.mapOf("executionId", execution.getExecutionId(),
                        "leaseId", leaseId, "fencingToken", fencingToken),
                entity.getPayloadJson(), null);
    }

    void releaseSessionLease(HarnessState state,
                             ExecutionRecord execution,
                             String leaseId,
                             long fencingToken,
                             String workerId,
                             long releasedAt) {
        String sessionId = execution == null ? null : HarnessSupport.trimToNull(execution.getSessionId());
        if (sessionId == null) {
            return;
        }
        SessionLeaseRecord current = state.getSessionLeases().get(sessionId);
        if (current == null || !sameSessionLease(current, execution, leaseId, fencingToken, workerId)) {
            return;
        }
        current.setReleasedAtEpochMs(releasedAt);
        eventJournal.addEvent(state, "session.lease_released", sessionId,
                HarnessActor.worker(workerId == null ? "unknown" : workerId),
                HarnessSupport.mapOf("executionId", execution.getExecutionId(),
                        "leaseId", leaseId, "fencingToken", fencingToken));
    }

    void cancelOpenWaitsIncremental(HarnessIncrementalStore.WriteContext ctx,
                                    String executionId,
                                    String reason,
                                    HarnessActor actor,
                                    long currentTime) {
        for (HarnessEntityRecord row : ctx.listEntitiesByExecution(HarnessEntityIndex.TYPE_WAIT, executionId)) {
            WaitRecord wait = row == null ? null : row.decode(WaitRecord.class);
            if (wait == null || !HarnessSupport.safeEquals(executionId, wait.getExecutionId())
                    || !WaitStatus.OPEN.equals(wait.getStatus())) {
                continue;
            }
            wait.setStatus(WaitStatus.CANCELLED);
            wait.setResolvedAtEpochMs(currentTime);
            Map<String, Object> payload = HarnessSupport.copyMap(wait.getPayload());
            payload.put("cancellationReason", reason);
            payload.put("executionUnknown", true);
            wait.setPayload(payload);
            HarnessEntityRecord updated = HarnessEntityIndex.fromWait(ctx.getTenantId(), ctx.getHarnessId(), wait);
            updated.setEntityVersion(row.getEntityVersion() + 1L);
            ctx.updateEntityOptimistic(updated, row.getEntityVersion());
            ctx.appendEvent("wait.cancelled", HarnessEntityIndex.TYPE_WAIT, wait.getWaitId(),
                    updated.getEntityVersion(),
                    HarnessSupport.actorKey(actor, defaultActor),
                    HarnessSupport.mapOf("executionId", executionId, "reason", reason),
                    updated.getPayloadJson(), null);
        }
    }

    void cancelOpenWaitsForExecution(HarnessState state,
                                     String executionId,
                                     String reason,
                                     HarnessActor actor,
                                     long currentTime) {
        for (WaitRecord wait : state.getWaits().values()) {
            if (wait == null || !HarnessSupport.safeEquals(executionId, wait.getExecutionId())
                    || !WaitStatus.OPEN.equals(wait.getStatus())) {
                continue;
            }
            wait.setStatus(WaitStatus.CANCELLED);
            wait.setResolvedAtEpochMs(currentTime);
            Map<String, Object> payload = HarnessSupport.copyMap(wait.getPayload());
            payload.put("cancellationReason", reason);
            payload.put("executionUnknown", true);
            wait.setPayload(payload);
            eventJournal.addEvent(state, "wait.cancelled", wait.getWaitId(), actor,
                    HarnessSupport.mapOf("executionId", executionId, "reason", reason));
        }
    }

    static boolean isTerminalExecution(ExecutionStatus status) {
        return status == ExecutionStatus.SUCCEEDED || status == ExecutionStatus.FAILED
                || status == ExecutionStatus.UNKNOWN || status == ExecutionStatus.CANCELLED;
    }

    private void assertTaskClaimableIncremental(HarnessIncrementalStore.ReadContext ctx,
                                                TaskRecord task,
                                                String taskId,
                                                ExecutionRecord execution) {
        if (task == null) {
            return;
        }
        boolean isReview = execution != null && execution.reviewExecution();
        boolean statusBlocked = isReview
                ? !TaskStatus.IN_REVIEW.equals(task.getStatus())
                : (TaskStatus.CANCELLED.equals(task.getStatus())
                || TaskStatus.DONE.equals(task.getStatus())
                || TaskStatus.BLOCKED.equals(task.getStatus())
                || TaskStatus.IN_REVIEW.equals(task.getStatus()));
        if (statusBlocked) {
            String code = task.getBudgetUsage() != null && task.getBudgetUsage().isCircuitBroken()
                    ? ERROR_BUDGET_EXCEEDED : null;
            throw new HarnessConflictException(code, "cannot claim execution for task in status "
                    + task.getStatus() + ": " + taskId);
        }
        if (task.getWorkId() != null) {
            WorkRecord work = ctx.getEntityAs(HarnessEntityIndex.TYPE_WORK, task.getWorkId(), WorkRecord.class);
            if (work != null && work.getBudgetUsage() != null && work.getBudgetUsage().isCircuitBroken()) {
                throw new HarnessConflictException(ERROR_BUDGET_EXCEEDED,
                        "work budget circuit breaker is active for work " + work.getWorkId()
                                + ": " + work.getBudgetUsage().getTrippedReason());
            }
        }
    }

    private void assertTaskClaimable(HarnessState state,
                                     TaskRecord task,
                                     String taskId,
                                     ExecutionRecord execution) {
        if (task == null) {
            return;
        }
        boolean isReview = execution != null && execution.reviewExecution();
        boolean statusBlocked = isReview
                ? !TaskStatus.IN_REVIEW.equals(task.getStatus())
                : (TaskStatus.CANCELLED.equals(task.getStatus())
                || TaskStatus.DONE.equals(task.getStatus())
                || TaskStatus.BLOCKED.equals(task.getStatus())
                || TaskStatus.IN_REVIEW.equals(task.getStatus()));
        if (statusBlocked) {
            String code = task.getBudgetUsage() != null && task.getBudgetUsage().isCircuitBroken()
                    ? ERROR_BUDGET_EXCEEDED : null;
            throw new HarnessConflictException(code, "cannot claim execution for task in status "
                    + task.getStatus() + ": " + taskId);
        }
        if (task.getWorkId() != null) {
            WorkRecord work = state.getWorks().get(task.getWorkId());
            if (work != null && work.getBudgetUsage() != null && work.getBudgetUsage().isCircuitBroken()) {
                throw new HarnessConflictException(ERROR_BUDGET_EXCEEDED,
                        "work budget circuit breaker is active for work " + work.getWorkId()
                                + ": " + work.getBudgetUsage().getTrippedReason());
            }
        }
    }

    private boolean isTaskClaimBlockedIncremental(HarnessIncrementalStore.ReadContext ctx,
                                                  TaskRecord task,
                                                  ExecutionRecord execution) {
        if (task == null) {
            return false;
        }
        boolean isReview = execution != null && execution.reviewExecution();
        if (isReview) {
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

    private boolean isTaskClaimBlocked(HarnessState state,
                                       TaskRecord task,
                                       ExecutionRecord execution) {
        if (task == null) {
            return false;
        }
        boolean isReview = execution != null && execution.reviewExecution();
        if (isReview) {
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

    private static final class ExcludedClaimantSignal extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private void acquireSessionLeaseIncremental(HarnessIncrementalStore.WriteContext ctx,
                                                ExecutionRecord execution,
                                                String workerId,
                                                String leaseId,
                                                long fencingToken,
                                                long acquiredAt,
                                                long expiresAt) {
        String sessionId = HarnessSupport.trimToNull(execution.getSessionId());
        if (sessionId == null) {
            return;
        }
        SessionLeaseRecord current = ctx.getEntityAs(
                HarnessEntityIndex.TYPE_SESSION_LEASE, sessionId, SessionLeaseRecord.class);
        if (current != null) {
            LeaseRecord boundLease = current.getLeaseId() == null ? null : ctx.getLease(current.getLeaseId());
            if (!isSessionLeaseExpired(current, boundLease, acquiredAt)) {
                if (sameSessionLease(current, execution, leaseId, fencingToken, workerId)) {
                    current.setExpiresAtEpochMs(Math.max(current.getExpiresAtEpochMs(), expiresAt));
                    ctx.upsertEntity(HarnessEntityIndex.fromSessionLease(
                            ctx.getTenantId(), ctx.getHarnessId(), current));
                    return;
                }
                throw new HarnessConflictException("session is already leased by execution "
                        + current.getExecutionId() + " for worker " + current.getWorkerId());
            }
            HarnessEntityRecord prevExecRow = current.getExecutionId() == null ? null
                    : ctx.getEntity(HarnessEntityIndex.TYPE_EXECUTION, current.getExecutionId());
            ExecutionRecord previous = prevExecRow == null ? null : prevExecRow.decode(ExecutionRecord.class);
            if (previous != null && ExecutionStatus.RUNNING.equals(previous.getStatus())
                    && sameSessionLease(current, previous, current.getLeaseId(),
                    current.getFencingToken(), current.getWorkerId())) {
                HarnessEntityRecord prevTaskRow = previous.getTaskId() == null ? null
                        : ctx.getEntity(HarnessEntityIndex.TYPE_TASK, previous.getTaskId());
                TaskRecord prevTask = prevTaskRow == null ? null : prevTaskRow.decode(TaskRecord.class);
                markExecutionUnknownIncremental(ctx, prevExecRow, previous, prevTaskRow, prevTask, acquiredAt,
                        "session lease expired; side effects require reconciliation",
                        HarnessActor.worker(workerId));
            } else {
                current.setReleasedAtEpochMs(acquiredAt);
                ctx.upsertEntity(HarnessEntityIndex.fromSessionLease(
                        ctx.getTenantId(), ctx.getHarnessId(), current));
            }
        }
        SessionLeaseRecord replacement = SessionLeaseRecord.builder()
                .sessionId(sessionId)
                .executionId(execution.getExecutionId())
                .workerId(workerId)
                .leaseId(leaseId)
                .fencingToken(fencingToken)
                .acquiredAtEpochMs(acquiredAt)
                .expiresAtEpochMs(expiresAt)
                .build();
        HarnessEntityRecord entity = HarnessEntityIndex.fromSessionLease(
                ctx.getTenantId(), ctx.getHarnessId(), replacement);
        ctx.upsertEntity(entity);
        ctx.appendEvent("session.lease_acquired", HarnessEntityIndex.TYPE_SESSION_LEASE, sessionId, 1L,
                HarnessSupport.actorKey(HarnessActor.worker(workerId), defaultActor),
                HarnessSupport.mapOf("executionId", execution.getExecutionId(),
                        "leaseId", leaseId, "fencingToken", fencingToken),
                entity.getPayloadJson(), null);
    }

    private boolean ensureSessionLeaseForRunningIncremental(HarnessIncrementalStore.WriteContext ctx,
                                                            HarnessEntityRecord execRow,
                                                            ExecutionRecord execution,
                                                            HarnessEntityRecord taskRow,
                                                            TaskRecord task,
                                                            LeaseRecord executionLease,
                                                            long currentTime) {
        String sessionId = HarnessSupport.trimToNull(execution.getSessionId());
        if (sessionId == null) {
            return true;
        }
        SessionLeaseRecord current = ctx.getEntityAs(
                HarnessEntityIndex.TYPE_SESSION_LEASE, sessionId, SessionLeaseRecord.class);
        if (current == null) {
            SessionLeaseRecord reconstructed = SessionLeaseRecord.builder()
                    .sessionId(sessionId)
                    .executionId(execution.getExecutionId())
                    .workerId(execution.getWorkerId())
                    .leaseId(executionLease.getLeaseId())
                    .fencingToken(executionLease.getFencingToken())
                    .acquiredAtEpochMs(executionLease.getAcquiredAtEpochMs())
                    .expiresAtEpochMs(executionLease.getExpiresAtEpochMs())
                    .build();
            HarnessEntityRecord entity = HarnessEntityIndex.fromSessionLease(
                    ctx.getTenantId(), ctx.getHarnessId(), reconstructed);
            ctx.upsertEntity(entity);
            ctx.appendEvent("session.lease_reconstructed", HarnessEntityIndex.TYPE_SESSION_LEASE, sessionId, 1L,
                    HarnessSupport.actorKey(HarnessActor.worker(execution.getWorkerId()), defaultActor),
                    HarnessSupport.mapOf("executionId", execution.getExecutionId(),
                            "leaseId", executionLease.getLeaseId()),
                    entity.getPayloadJson(), null);
            return true;
        }
        if (isSessionLeaseExpired(current, executionLease, currentTime)) {
            markExecutionUnknownIncremental(ctx, execRow, execution, taskRow, task, currentTime,
                    "session lease expired; side effects require reconciliation",
                    HarnessActor.worker(execution.getWorkerId()));
            return false;
        }
        if (!sameSessionLease(current, execution, executionLease.getLeaseId(),
                executionLease.getFencingToken(), execution.getWorkerId())) {
            throw new HarnessConflictException("session is owned by another execution: " + sessionId);
        }
        current.setExpiresAtEpochMs(Math.max(current.getExpiresAtEpochMs(),
                executionLease.getExpiresAtEpochMs()));
        ctx.upsertEntity(HarnessEntityIndex.fromSessionLease(ctx.getTenantId(), ctx.getHarnessId(), current));
        return true;
    }

    private void markExecutionUnknownIncremental(HarnessIncrementalStore.WriteContext ctx,
                                                 HarnessEntityRecord execRow,
                                                 ExecutionRecord execution,
                                                 HarnessEntityRecord taskRow,
                                                 TaskRecord task,
                                                 long currentTime,
                                                 String reason,
                                                 HarnessActor actor) {
        if (execution == null || ExecutionStatus.UNKNOWN.equals(execution.getStatus())) {
            return;
        }
        String executionId = execution.getExecutionId();
        String oldLeaseId = execution.getLeaseId();
        long oldFencingToken = execution.getFencingToken();
        String oldWorkerId = execution.getWorkerId();
        LeaseRecord lease = oldLeaseId == null ? null : ctx.getLease(oldLeaseId);
        if (lease != null && lease.getReleasedAtEpochMs() <= 0L) {
            lease.setReleasedAtEpochMs(currentTime);
            ctx.upsertLease(lease, execution.getTaskId(), execution.getScopeKey(),
                    execution.getAssignedNodeId(), execution.getPriority(), execution.getRequiredTags());
        }
        ctx.releaseReadyLeasesForExecution(executionId, currentTime);
        releaseSessionLeaseIncremental(ctx, execution, oldLeaseId, oldFencingToken, oldWorkerId, currentTime);
        cancelOpenWaitsIncremental(ctx, executionId, reason, actor, currentTime);
        markExecutionToolInvocationsUnknownIncremental(ctx, executionId, reason, actor, currentTime);

        long expectedExecVer = execRow.getEntityVersion();
        long nextExecVer = Math.max(Math.max(1L, execution.getVersion()) + 1L, expectedExecVer + 1L);
        execution.setStatus(ExecutionStatus.UNKNOWN);
        execution.setWaitId(null);
        execution.setOperationId(null);
        execution.setError(reason);
        execution.setWorkerId(null);
        execution.setLeaseId(null);
        execution.setFencingToken(0L);
        execution.setFinishedAtEpochMs(currentTime);
        execution.setUpdatedAtEpochMs(currentTime);
        execution.setVersion(nextExecVer);
        HarnessEntityRecord updatedExec = HarnessEntityIndex.fromExecution(
                ctx.getTenantId(), ctx.getHarnessId(), execution);
        updatedExec.setEntityVersion(nextExecVer);
        ctx.updateEntityOptimistic(updatedExec, expectedExecVer);

        if (task != null && taskRow != null && !TaskStatus.DONE.equals(task.getStatus())
                && !TaskStatus.CANCELLED.equals(task.getStatus())
                && !TaskStatus.IN_REVIEW.equals(task.getStatus())) {
            long expectedTaskVer = taskRow.getEntityVersion();
            long nextTaskVer = Math.max(Math.max(1L, task.getVersion()) + 1L, expectedTaskVer + 1L);
            task.setStatus(TaskStatus.BLOCKED);
            task.setBlockedReason(reason);
            task.setUpdatedAtEpochMs(currentTime);
            task.setVersion(nextTaskVer);
            HarnessEntityRecord updatedTask = HarnessEntityIndex.fromTask(
                    ctx.getTenantId(), ctx.getHarnessId(), task);
            updatedTask.setEntityVersion(nextTaskVer);
            ctx.updateEntityOptimistic(updatedTask, expectedTaskVer);
            ctx.releaseReadyLeasesForTask(task.getTaskId(), currentTime);
            ctx.appendEvent("task.blocked", HarnessEntityIndex.TYPE_TASK, task.getTaskId(), nextTaskVer,
                    HarnessSupport.actorKey(actor, defaultActor),
                    HarnessSupport.mapOf("executionId", executionId, "reason", reason),
                    updatedTask.getPayloadJson(), null);
        }
        ctx.appendEvent("execution.unknown", HarnessEntityIndex.TYPE_EXECUTION, executionId, nextExecVer,
                HarnessSupport.actorKey(actor, defaultActor),
                HarnessSupport.mapOf("taskId", execution.getTaskId(), "workerId", oldWorkerId,
                        "leaseId", oldLeaseId, "fencingToken", oldFencingToken, "reason", reason),
                updatedExec.getPayloadJson(), null);
    }

    private void markExecutionToolInvocationsUnknownIncremental(HarnessIncrementalStore.WriteContext ctx,
                                                                String executionId,
                                                                String reason,
                                                                HarnessActor actor,
                                                                long currentTime) {
        for (HarnessEntityRecord row : ctx.listEntitiesByExecution(
                HarnessEntityIndex.TYPE_TOOL_INVOCATION, executionId)) {
            ToolInvocationRecord invocation = row == null ? null : row.decode(ToolInvocationRecord.class);
            if (invocation == null || !HarnessSupport.safeEquals(executionId, invocation.getExecutionId())
                    || (ToolInvocationStatus.STARTED != invocation.getStatus()
                    && ToolInvocationStatus.WAITING != invocation.getStatus())) {
                continue;
            }
            long expectedVer = row.getEntityVersion();
            long nextVer = Math.max(Math.max(1L, invocation.getVersion()) + 1L, expectedVer + 1L);
            invocation.setStatus(ToolInvocationStatus.UNKNOWN);
            invocation.setError(reason);
            invocation.setUpdatedAtEpochMs(currentTime);
            invocation.setVersion(nextVer);
            HarnessEntityRecord updated = HarnessEntityIndex.fromToolInvocation(
                    ctx.getTenantId(), ctx.getHarnessId(), invocation);
            updated.setEntityVersion(nextVer);
            ctx.updateEntityOptimistic(updated, expectedVer);
            ctx.appendEvent("tool.invocation_unknown", HarnessEntityIndex.TYPE_TOOL_INVOCATION,
                    invocation.getInvocationId(), nextVer,
                    HarnessSupport.actorKey(actor, defaultActor),
                    HarnessSupport.mapOf("executionId", executionId, "waitId", invocation.getWaitId(),
                            "operationId", invocation.getOperationId(), "reason", reason),
                    updated.getPayloadJson(), null);
        }
    }

    private static boolean isSessionLeaseExpired(SessionLeaseRecord sessionLease,
                                                 LeaseRecord boundExecutionLease,
                                                 long now) {
        if (sessionLease == null) {
            return true;
        }
        if (sessionLease.getReleasedAtEpochMs() > 0L) {
            return true;
        }
        if (!sessionLease.isExpired(now)) {
            return false;
        }
        // Lightweight heartbeat renews ai4j_harness_leases.lease_expires_at without touching
        // ai4j_harness_entities; honor the bound execution lease expiry as authoritative.
        return boundExecutionLease == null
                || boundExecutionLease.isExpired(now)
                || !HarnessSupport.safeEquals(sessionLease.getLeaseId(), boundExecutionLease.getLeaseId())
                || sessionLease.getFencingToken() != boundExecutionLease.getFencingToken();
    }

    private static Set<String> normalizeTagSet(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> set = new LinkedHashSet<String>();
        for (String tag : raw) {
            String trimmed = HarnessSupport.trimToNull(tag);
            if (trimmed != null) {
                set.add(trimmed);
            }
        }
        return set;
    }

    private static boolean tagsSatisfied(List<String> requiredTags, Set<String> workerTags) {
        if (requiredTags == null || requiredTags.isEmpty()) {
            return true;
        }
        for (String required : requiredTags) {
            String trimmed = HarnessSupport.trimToNull(required);
            if (trimmed != null && !workerTags.contains(trimmed)) {
                return false;
            }
        }
        return true;
    }

    // ---- FileHarnessStore Fallback Helpers ----

    private void acquireSessionLease(HarnessState state,
                                     ExecutionRecord execution,
                                     String workerId,
                                     String leaseId,
                                     long fencingToken,
                                     long acquiredAt,
                                     long expiresAt) {
        String sessionId = HarnessSupport.trimToNull(execution.getSessionId());
        if (sessionId == null) {
            return;
        }
        SessionLeaseRecord current = state.getSessionLeases().get(sessionId);
        if (current != null && !current.isExpired(acquiredAt)) {
            if (sameSessionLease(current, execution, leaseId, fencingToken, workerId)) {
                current.setExpiresAtEpochMs(Math.max(current.getExpiresAtEpochMs(), expiresAt));
                return;
            }
            throw new HarnessConflictException("session is already leased by execution "
                    + current.getExecutionId() + " for worker " + current.getWorkerId());
        }
        if (current != null) {
            ExecutionRecord previous = state.getExecutions().get(current.getExecutionId());
            if (previous != null && ExecutionStatus.RUNNING.equals(previous.getStatus())
                    && sameSessionLease(current, previous, current.getLeaseId(),
                    current.getFencingToken(), current.getWorkerId())) {
                markExecutionUnknown(state, previous, acquiredAt,
                        "session lease expired; side effects require reconciliation",
                        HarnessActor.worker(workerId));
            } else {
                current.setReleasedAtEpochMs(acquiredAt);
            }
        }
        SessionLeaseRecord replacement = SessionLeaseRecord.builder()
                .sessionId(sessionId)
                .executionId(execution.getExecutionId())
                .workerId(workerId)
                .leaseId(leaseId)
                .fencingToken(fencingToken)
                .acquiredAtEpochMs(acquiredAt)
                .expiresAtEpochMs(expiresAt)
                .build();
        state.getSessionLeases().put(sessionId, replacement);
        eventJournal.addEvent(state, "session.lease_acquired", sessionId, HarnessActor.worker(workerId),
                HarnessSupport.mapOf("executionId", execution.getExecutionId(),
                        "leaseId", leaseId, "fencingToken", fencingToken));
    }

    private boolean ensureSessionLeaseForRunning(HarnessState state,
                                                 ExecutionRecord execution,
                                                 LeaseRecord executionLease,
                                                 long currentTime) {
        String sessionId = HarnessSupport.trimToNull(execution.getSessionId());
        if (sessionId == null) {
            return true;
        }
        SessionLeaseRecord current = state.getSessionLeases().get(sessionId);
        if (current == null) {
            SessionLeaseRecord reconstructed = SessionLeaseRecord.builder()
                    .sessionId(sessionId)
                    .executionId(execution.getExecutionId())
                    .workerId(execution.getWorkerId())
                    .leaseId(executionLease.getLeaseId())
                    .fencingToken(executionLease.getFencingToken())
                    .acquiredAtEpochMs(executionLease.getAcquiredAtEpochMs())
                    .expiresAtEpochMs(executionLease.getExpiresAtEpochMs())
                    .build();
            state.getSessionLeases().put(sessionId, reconstructed);
            eventJournal.addEvent(state, "session.lease_reconstructed", sessionId,
                    HarnessActor.worker(execution.getWorkerId()),
                    HarnessSupport.mapOf("executionId", execution.getExecutionId(),
                            "leaseId", executionLease.getLeaseId()));
            return true;
        }
        if (current.isExpired(currentTime)) {
            markExecutionUnknown(state, execution, currentTime,
                    "session lease expired; side effects require reconciliation",
                    HarnessActor.worker(execution.getWorkerId()));
            return false;
        }
        if (!sameSessionLease(current, execution, executionLease.getLeaseId(),
                executionLease.getFencingToken(), execution.getWorkerId())) {
            throw new HarnessConflictException("session is owned by another execution: " + sessionId);
        }
        current.setExpiresAtEpochMs(Math.max(current.getExpiresAtEpochMs(),
                executionLease.getExpiresAtEpochMs()));
        return true;
    }

    private boolean refreshSessionLease(HarnessState state,
                                        ExecutionRecord execution,
                                        LeaseRecord executionLease,
                                        long currentTime) {
        String sessionId = HarnessSupport.trimToNull(execution.getSessionId());
        if (sessionId == null) {
            return true;
        }
        SessionLeaseRecord current = state.getSessionLeases().get(sessionId);
        if (current == null || current.isExpired(currentTime)
                || !sameSessionLease(current, execution, executionLease.getLeaseId(),
                executionLease.getFencingToken(), execution.getWorkerId())) {
            markExecutionUnknown(state, execution, currentTime,
                    "session lease was lost during heartbeat; side effects require reconciliation",
                    HarnessActor.worker(execution.getWorkerId()));
            return false;
        }
        current.setExpiresAtEpochMs(executionLease.getExpiresAtEpochMs());
        return true;
    }

    private boolean sameSessionLease(SessionLeaseRecord sessionLease,
                                     ExecutionRecord execution,
                                     String leaseId,
                                     long fencingToken,
                                     String workerId) {
        return sessionLease != null && execution != null
                && HarnessSupport.safeEquals(sessionLease.getSessionId(),
                HarnessSupport.trimToNull(execution.getSessionId()))
                && HarnessSupport.safeEquals(sessionLease.getExecutionId(), execution.getExecutionId())
                && HarnessSupport.safeEquals(sessionLease.getLeaseId(), leaseId)
                && sessionLease.getFencingToken() == fencingToken
                && HarnessSupport.safeEquals(sessionLease.getWorkerId(), workerId);
    }

    private void markExecutionUnknown(HarnessState state,
                                      ExecutionRecord execution,
                                      long currentTime,
                                      String reason,
                                      HarnessActor actor) {
        if (execution == null || ExecutionStatus.UNKNOWN.equals(execution.getStatus())) {
            return;
        }
        String executionId = execution.getExecutionId();
        String oldLeaseId = execution.getLeaseId();
        long oldFencingToken = execution.getFencingToken();
        String oldWorkerId = execution.getWorkerId();
        LeaseRecord lease = oldLeaseId == null ? null : state.getLeases().get(oldLeaseId);
        if (lease != null && lease.getReleasedAtEpochMs() <= 0L) {
            lease.setReleasedAtEpochMs(currentTime);
        }
        releaseSessionLease(state, execution, oldLeaseId, oldFencingToken, oldWorkerId, currentTime);
        cancelOpenWaitsForExecution(state, executionId, reason, actor, currentTime);
        markExecutionToolInvocationsUnknown(state, executionId, reason, actor, currentTime);
        execution.setStatus(ExecutionStatus.UNKNOWN);
        execution.setWaitId(null);
        execution.setOperationId(null);
        execution.setError(reason);
        execution.setWorkerId(null);
        execution.setLeaseId(null);
        execution.setFencingToken(0L);
        execution.setFinishedAtEpochMs(currentTime);
        execution.setUpdatedAtEpochMs(currentTime);
        execution.setVersion(execution.getVersion() + 1L);
        TaskRecord task = execution.getTaskId() == null
                ? null : state.getTasks().get(execution.getTaskId());
        if (task != null && !TaskStatus.DONE.equals(task.getStatus())
                && !TaskStatus.CANCELLED.equals(task.getStatus())
                && !TaskStatus.IN_REVIEW.equals(task.getStatus())) {
            task.setStatus(TaskStatus.BLOCKED);
            task.setBlockedReason(reason);
            task.setUpdatedAtEpochMs(currentTime);
            task.setVersion(task.getVersion() + 1L);
            eventJournal.addEvent(state, "task.blocked", task.getTaskId(), actor,
                    HarnessSupport.mapOf("executionId", executionId, "reason", reason));
        }
        eventJournal.addEvent(state, "execution.unknown", executionId, actor,
                HarnessSupport.mapOf("taskId", execution.getTaskId(), "workerId", oldWorkerId,
                        "leaseId", oldLeaseId, "fencingToken", oldFencingToken, "reason", reason));
    }

    private void markExecutionToolInvocationsUnknown(HarnessState state,
                                                     String executionId,
                                                     String reason,
                                                     HarnessActor actor,
                                                     long currentTime) {
        for (ToolInvocationRecord invocation : state.getToolInvocations().values()) {
            if (invocation == null || !HarnessSupport.safeEquals(executionId, invocation.getExecutionId())
                    || (ToolInvocationStatus.STARTED != invocation.getStatus()
                    && ToolInvocationStatus.WAITING != invocation.getStatus())) {
                continue;
            }
            invocation.setStatus(ToolInvocationStatus.UNKNOWN);
            invocation.setError(reason);
            invocation.setUpdatedAtEpochMs(currentTime);
            invocation.setVersion(invocation.getVersion() + 1L);
            eventJournal.addEvent(state, "tool.invocation_unknown", invocation.getInvocationId(), actor,
                    HarnessSupport.mapOf("executionId", executionId, "waitId", invocation.getWaitId(),
                            "operationId", invocation.getOperationId(), "reason", reason));
        }
    }

    private long nextFencingToken(HarnessState state) {
        long max = 0L;
        for (LeaseRecord lease : state.getLeases().values()) {
            if (lease != null) {
                max = Math.max(max, lease.getFencingToken());
            }
        }
        return max + 1L;
    }
}
