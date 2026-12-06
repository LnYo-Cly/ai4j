package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable M2 execution-kind and independent review context exposed to Fleet Edge execution
 * handlers when a claimed {@link ExecutionRecord} carries {@code executionKind=REVIEW} or
 * declarative Agent/Squad identity metadata.
 */
final class EdgeReviewExecutionContext {

    static final EdgeReviewExecutionContext EMPTY = new EdgeReviewExecutionContext(
            ExecutionRecord.KIND_IMPLEMENTATION,
            false,
            null,
            null,
            null,
            null,
            Collections.<String>emptyList(),
            Collections.<String>emptyList(),
            Collections.<String>emptyList());

    private final String executionKind;
    private final boolean reviewExecution;
    private final String reviewSubmissionId;
    private final String reviewSubmissionDigest;
    private final String agentId;
    private final String squadId;
    private final List<String> requiredTags;
    private final List<String> excludedActors;
    private final List<String> excludedNodeIds;

    private EdgeReviewExecutionContext(String executionKind,
                                       boolean reviewExecution,
                                       String reviewSubmissionId,
                                       String reviewSubmissionDigest,
                                       String agentId,
                                       String squadId,
                                       List<String> requiredTags,
                                       List<String> excludedActors,
                                       List<String> excludedNodeIds) {
        this.executionKind = executionKind;
        this.reviewExecution = reviewExecution;
        this.reviewSubmissionId = reviewSubmissionId;
        this.reviewSubmissionDigest = reviewSubmissionDigest;
        this.agentId = agentId;
        this.squadId = squadId;
        this.requiredTags = Collections.unmodifiableList(new ArrayList<String>(requiredTags));
        this.excludedActors = Collections.unmodifiableList(new ArrayList<String>(excludedActors));
        this.excludedNodeIds = Collections.unmodifiableList(new ArrayList<String>(excludedNodeIds));
    }

    static EdgeReviewExecutionContext from(ExecutionRecord execution) {
        if (execution == null) {
            return EMPTY;
        }
        return new EdgeReviewExecutionContext(
                execution.normalizedExecutionKind(),
                execution.reviewExecution(),
                trimToNull(execution.getReviewSubmissionId()),
                trimToNull(execution.getReviewSubmissionDigest()),
                trimToNull(execution.getAgentId()),
                trimToNull(execution.getSquadId()),
                copyNonEmpty(execution.getRequiredTags()),
                copyNonEmpty(execution.getExcludedActors()),
                copyNonEmpty(execution.getExcludedNodeIds()));
    }

    String getExecutionKind() {
        return executionKind;
    }

    boolean isReviewExecution() {
        return reviewExecution;
    }

    String getReviewSubmissionId() {
        return reviewSubmissionId;
    }

    String getReviewSubmissionDigest() {
        return reviewSubmissionDigest;
    }

    String getAgentId() {
        return agentId;
    }

    String getSquadId() {
        return squadId;
    }

    List<String> getRequiredTags() {
        return requiredTags;
    }

    List<String> getExcludedActors() {
        return excludedActors;
    }

    List<String> getExcludedNodeIds() {
        return excludedNodeIds;
    }

    Map<String, Object> toCheckpointMetadata() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("executionKind", executionKind);
        if (agentId != null) {
            out.put("agentId", agentId);
        }
        if (squadId != null) {
            out.put("squadId", squadId);
        }
        if (reviewSubmissionId != null) {
            out.put("reviewSubmissionId", reviewSubmissionId);
        }
        if (reviewSubmissionDigest != null) {
            out.put("reviewSubmissionDigest", reviewSubmissionDigest);
        }
        return out;
    }

    private static List<String> copyNonEmpty(List<String> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>(source.size());
        for (String item : source) {
            String t = trimToNull(item);
            if (t != null && !out.contains(t)) {
                out.add(t);
            }
        }
        return out;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }
}
