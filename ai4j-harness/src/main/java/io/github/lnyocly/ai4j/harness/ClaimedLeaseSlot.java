package io.github.lnyocly.ai4j.harness;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Snapshot of a lease row atomically claimed or reclaimed directly on
 * {@code ai4j_harness_leases} via {@code FOR UPDATE SKIP LOCKED} (PostgreSQL)
 * or atomic row-lock CAS (H2).
 */
public final class ClaimedLeaseSlot {

    private final String leaseId;
    private final String executionId;
    private final String taskId;
    private final String scopeKey;
    private final String workerId;
    private final String nodeId;
    private final String targetNodeId;
    private final long fencingToken;
    private final int priority;
    private final List<String> requiredTags;
    private final long acquiredAtEpochMs;
    private final long expiresAtEpochMs;

    public ClaimedLeaseSlot(String leaseId,
                            String executionId,
                            String taskId,
                            String scopeKey,
                            String workerId,
                            String nodeId,
                            long fencingToken,
                            int priority,
                            List<String> requiredTags,
                            long acquiredAtEpochMs,
                            long expiresAtEpochMs) {
        this(leaseId, executionId, taskId, scopeKey, workerId, nodeId, nodeId,
                fencingToken, priority, requiredTags, acquiredAtEpochMs, expiresAtEpochMs);
    }

    public ClaimedLeaseSlot(String leaseId,
                            String executionId,
                            String taskId,
                            String scopeKey,
                            String workerId,
                            String nodeId,
                            String targetNodeId,
                            long fencingToken,
                            int priority,
                            List<String> requiredTags,
                            long acquiredAtEpochMs,
                            long expiresAtEpochMs) {
        this.leaseId = leaseId;
        this.executionId = executionId;
        this.taskId = taskId;
        this.scopeKey = scopeKey;
        this.workerId = workerId;
        this.nodeId = nodeId;
        this.targetNodeId = targetNodeId;
        this.fencingToken = fencingToken;
        this.priority = priority;
        this.requiredTags = requiredTags == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(requiredTags));
        this.acquiredAtEpochMs = acquiredAtEpochMs;
        this.expiresAtEpochMs = expiresAtEpochMs;
    }

    public String getLeaseId() {
        return leaseId;
    }

    public String getExecutionId() {
        return executionId;
    }

    public String getTaskId() {
        return taskId;
    }

    public String getScopeKey() {
        return scopeKey;
    }

    public String getWorkerId() {
        return workerId;
    }

    public String getNodeId() {
        return nodeId;
    }

    /** Returns the original node-affinity constraint before claim assignment (may be {@code null}). */
    public String getTargetNodeId() {
        return targetNodeId;
    }

    public long getFencingToken() {
        return fencingToken;
    }

    public int getPriority() {
        return priority;
    }

    public List<String> getRequiredTags() {
        return requiredTags;
    }

    public long getAcquiredAtEpochMs() {
        return acquiredAtEpochMs;
    }

    public long getExpiresAtEpochMs() {
        return expiresAtEpochMs;
    }

    public LeaseRecord toLeaseRecord() {
        return LeaseRecord.builder()
                .leaseId(leaseId)
                .executionId(executionId)
                .workerId(workerId)
                .fencingToken(fencingToken)
                .acquiredAtEpochMs(acquiredAtEpochMs)
                .expiresAtEpochMs(expiresAtEpochMs)
                .releasedAtEpochMs(0L)
                .build();
    }
}
