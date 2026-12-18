package io.github.lnyocly.ai4j;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Durable payload models stored inside {@code ai4j_harness_entities} under dedicated
 * extension entity types for Hub downlink cancellation, edge runtime reports, node
 * capability heartbeats, task-package document sync, and submission PR/CI metadata.
 */
final class HarnessCenterCollaborationModels {

    private HarnessCenterCollaborationModels() {
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    static class EdgeCancelDirective {
        private String cancelId;
        private String executionId;
        private String taskId;
        private String scopeKey;
        private String nodeId;
        private String reason;
        private String status;
        private String source;
        private String requestedBy;
        private long createdAtEpochMs;
        private long ackedAtEpochMs;
        private String ackStatus;
        private String ackReason;
        private String ackActor;
        private int ackStep;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    static class EdgeRuntimeReport {
        private String reportId;
        private String executionId;
        private String taskId;
        private String scopeKey;
        private String nodeId;
        private String workerId;
        private String kind;
        private String message;
        private String severity;
        private String leaseId;
        private long fencingToken;
        private long createdAtEpochMs;
        private long clientTimestampEpochMs;
        @Builder.Default
        private Map<String, Object> metadata = new LinkedHashMap<String, Object>();
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    static class NodeCapabilitySnapshot {
        private String nodeId;
        private String os;
        private String arch;
        private String hostname;
        private String agentVersion;
        @Builder.Default
        private List<String> toolchains = new ArrayList<String>();
        @Builder.Default
        private List<String> runtimes = new ArrayList<String>();
        @Builder.Default
        private List<String> tags = new ArrayList<String>();
        @Builder.Default
        private Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        private long reportedAtEpochMs;
        private long previousHeartbeatEpochMs;
        private long clientReportedAtEpochMs;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    static class TaskDocumentState {
        private String taskId;
        private String docName;
        private String scopeKey;
        private String content;
        private String sha256;
        private long revision;
        private String updatedBy;
        private long createdAtEpochMs;
        private long updatedAtEpochMs;
        private String comment;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    static class SubmissionGitMetadata {
        private String submissionId;
        private String taskId;
        private String prUrl;
        private String headCommitSha;
        private String baseCommitSha;
        private String ciStatus;
        private String mergeStateStatus;
        private String updatedBy;
        private long updatedAtEpochMs;
    }
}
