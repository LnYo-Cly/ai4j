package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ExecutionRecord {

    public static final String KIND_IMPLEMENTATION = "IMPLEMENTATION";
    public static final String KIND_REVIEW = "REVIEW";

    private String executionId;
    /** Optional repair/continuation parent. Null for a root execution. */
    private String parentExecutionId;
    private String taskId;
    private String scopeKey;
    private String sessionId;
    private String runId;
    private ExecutionStatus status;
    private int attempt;
    private String workerId;
    private String leaseId;
    private long fencingToken;
    private String waitId;
    private String operationId;
    private String checkpointId;
    private String outputText;
    private String error;
    private String inputSummary;
    private String targetNodeId;
    @Builder.Default
    private List<String> requiredTags = new ArrayList<String>();
    private String assignedNodeId;
    private String handoffId;
    private String targetModel;
    private int priority;
    private String outputBlobId;
    private long createdAtEpochMs;
    private long startedAtEpochMs;
    private long finishedAtEpochMs;
    private long updatedAtEpochMs;
    private long version;
    @Builder.Default
    private String executionKind = KIND_IMPLEMENTATION;
    private String agentId;
    private String squadId;
    private String reviewSubmissionId;
    private String reviewSubmissionDigest;
    @Builder.Default
    private List<String> excludedActors = new ArrayList<String>();
    @Builder.Default
    private List<String> excludedNodeIds = new ArrayList<String>();

    /** Preserves the constructor signature from before parent execution lineage. */
    public ExecutionRecord(String executionId,
            String taskId,
            String scopeKey,
            String sessionId,
            String runId,
            ExecutionStatus status,
            int attempt,
            String workerId,
            String leaseId,
            long fencingToken,
            String waitId,
            String operationId,
            String checkpointId,
            String outputText,
            String error,
            String inputSummary,
            long createdAtEpochMs,
            long startedAtEpochMs,
            long finishedAtEpochMs,
            long updatedAtEpochMs,
            long version) {
        this(executionId, null, taskId, scopeKey, sessionId, runId, status, attempt, workerId, leaseId, fencingToken,
                waitId, operationId, checkpointId, outputText, error, inputSummary, null, new ArrayList<String>(),
                null, null, null, 0, null, createdAtEpochMs, startedAtEpochMs, finishedAtEpochMs, updatedAtEpochMs,
                version, KIND_IMPLEMENTATION, null, null, null, null, new ArrayList<String>(), new ArrayList<String>());
    }

    /** Preserves the 22-arg constructor signature from before fleet/affinity fields. */
    public ExecutionRecord(String executionId,
            String parentExecutionId,
            String taskId,
            String scopeKey,
            String sessionId,
            String runId,
            ExecutionStatus status,
            int attempt,
            String workerId,
            String leaseId,
            long fencingToken,
            String waitId,
            String operationId,
            String checkpointId,
            String outputText,
            String error,
            String inputSummary,
            long createdAtEpochMs,
            long startedAtEpochMs,
            long finishedAtEpochMs,
            long updatedAtEpochMs,
            long version) {
        this(executionId, parentExecutionId, taskId, scopeKey, sessionId, runId, status, attempt, workerId, leaseId,
                fencingToken, waitId, operationId, checkpointId, outputText, error, inputSummary, null,
                new ArrayList<String>(), null, null, null, 0, null, createdAtEpochMs, startedAtEpochMs,
                finishedAtEpochMs, updatedAtEpochMs, version, KIND_IMPLEMENTATION, null, null, null, null,
                new ArrayList<String>(), new ArrayList<String>());
    }

    /** Preserves the 29-arg constructor signature from before M2 dispatch/review isolation fields. */
    public ExecutionRecord(String executionId,
            String parentExecutionId,
            String taskId,
            String scopeKey,
            String sessionId,
            String runId,
            ExecutionStatus status,
            int attempt,
            String workerId,
            String leaseId,
            long fencingToken,
            String waitId,
            String operationId,
            String checkpointId,
            String outputText,
            String error,
            String inputSummary,
            String targetNodeId,
            List<String> requiredTags,
            String assignedNodeId,
            String handoffId,
            String targetModel,
            int priority,
            String outputBlobId,
            long createdAtEpochMs,
            long startedAtEpochMs,
            long finishedAtEpochMs,
            long updatedAtEpochMs,
            long version) {
        this(executionId, parentExecutionId, taskId, scopeKey, sessionId, runId, status, attempt, workerId, leaseId,
                fencingToken, waitId, operationId, checkpointId, outputText, error, inputSummary, targetNodeId,
                requiredTags == null ? new ArrayList<String>() : requiredTags, assignedNodeId, handoffId, targetModel,
                priority, outputBlobId, createdAtEpochMs, startedAtEpochMs, finishedAtEpochMs, updatedAtEpochMs,
                version, KIND_IMPLEMENTATION, null, null, null, null, new ArrayList<String>(), new ArrayList<String>());
    }

    public boolean reviewExecution() {
        return KIND_REVIEW.equalsIgnoreCase(executionKind);
    }

    public String normalizedExecutionKind() {
        if (executionKind == null || executionKind.trim().isEmpty()) {
            return KIND_IMPLEMENTATION;
        }
        return executionKind.trim().toUpperCase(Locale.ROOT);
    }

    public ExecutionRecord copy() {
        return HarnessJson.copy(this, ExecutionRecord.class);
    }
}
