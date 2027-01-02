package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.ArtifactAvailabilityScope;
import io.github.lnyocly.ai4j.harness.ArtifactStoreService;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.ReviewRecord;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.TypedArtifactRecord;
import io.github.lnyocly.ai4j.harness.VersionedGovernanceSupport;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only artifact, submission, and task projections for the Hub review surface. */
final class HarnessArtifactReviewProjectionService {

    private final HarnessCenterSupport support;
    private final ArtifactStoreService artifactStoreService;

    HarnessArtifactReviewProjectionService(HarnessCenterSupport support, ArtifactStoreService artifactStoreService) {
        this.support = support;
        this.artifactStoreService = artifactStoreService;
    }

    public Map<String, Object> buildArtifactMetaView(TypedArtifactRecord record) {
        ArtifactAvailabilityScope scope = record.effectiveAvailabilityScope();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("artifactId", record.getArtifactId());
        out.put("scopeKey", record.getScopeKey());
        out.put("taskId", record.getTaskId());
        out.put("executionId", record.getExecutionId());
        out.put("submissionId", record.getSubmissionId());
        out.put("submissionVersion", Integer.valueOf(record.getSubmissionVersion()));
        out.put("name", HarnessCenterSupport.firstNonBlank(record.getName(), record.getArtifactId()));
        out.put("kind", HarnessCenterSupport.firstNonBlank(record.getKindId(), "artifact"));
        out.put("contentType", HarnessCenterSupport.firstNonBlank(record.getContentType(), "application/octet-stream"));
        out.put("sizeBytes", Long.valueOf(record.getSizeBytes()));
        out.put("sha256", record.getSha256());
        out.put("blobUri", scope == ArtifactAvailabilityScope.CENTER_PUBLISHED ? record.getBlobUri() : null);
        out.put("availabilityScope", scope.name());
        out.put("repoRef", record.getRepoRef());
        out.put("downloadable", Boolean.valueOf(record.isDownloadable()));
        if (scope == ArtifactAvailabilityScope.LOCAL_ONLY) {
            out.put("remediationHint", HarnessCenterSupport.firstNonBlank(
                    record.getRemediationHint(), VersionedGovernanceSupport.DEFAULT_LOCAL_ONLY_REMEDIATION_HINT));
            out.put("remediationActions", VersionedGovernanceSupport.LOCAL_ONLY_REMEDIATION_ACTIONS);
        } else {
            out.put("remediationHint", null);
            out.put("remediationActions", Collections.emptyList());
        }
        out.put("createdBy", record.getCreatedBy());
        out.put("createdAtEpochMs", Long.valueOf(record.getCreatedAtEpochMs()));
        out.put("metadata", record.getMetadata() == null ? Collections.emptyMap() : record.getMetadata());
        return out;
    }

    public Map<String, Object> buildSubmissionDetail(String submissionId) {
        SubmissionRecord submission = support.gateway.getSubmission(submissionId);
        if (submission == null) {
            throw new HarnessValidationException(
                    VersionedGovernanceSupport.ERROR_SUBMISSION_NOT_FOUND, "submission not found: " + submissionId);
        }
        TaskRecord task = support.gateway.getTask(submission.getTaskId());
        List<SubmissionRecord> allVersions = support.gateway.listSubmissionsForTask(submission.getTaskId());
        String currentSubId = task == null ? submission.getSubmissionId() : task.getSubmissionId();
        boolean isCurrent = submission.getSubmissionId().equals(currentSubId);
        int currentVersion = resolveVersionNumber(allVersions, currentSubId, submission.effectiveSubmissionVersion());

        List<ExecutionReviewRecord> execReviews = support.gateway.listExecutionReviews(submissionId);
        List<ReviewRecord> legacyReviews = support.gateway.listReviewsForSubmission(submissionId);
        List<ContentPinnedConsentRecord> consents = support.gateway.listConsents(submissionId);
        VersionedGovernanceSupport.GateSummary gateSummary = support.gateway.evaluateSubmissionGates(submissionId);
        List<TypedArtifactRecord> artifacts = artifactStoreService.listArtifactsForSubmission(submissionId);
        List<Map<String, Object>> artifactViews = new ArrayList<Map<String, Object>>(artifacts.size());
        for (TypedArtifactRecord art : artifacts) {
            artifactViews.add(buildArtifactMetaView(art));
        }

        boolean taskDone = task != null && TaskStatus.DONE.equals(task.getStatus());
        boolean completed = isCurrent && taskDone;
        List<Map<String, Object>> versionList = buildVersionSummaryList(allVersions, currentSubId, taskDone);

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("submissionId", submission.getSubmissionId());
        out.put("taskId", submission.getTaskId());
        out.put("executionId", submission.getExecutionId());
        out.put("scopeKey", task == null ? null : task.getScopeKey());
        out.put("submissionVersion", Integer.valueOf(submission.effectiveSubmissionVersion()));
        out.put("submissionDigest", HarnessDigests.computeSubmissionDigest(submission));
        out.put("previousSubmissionId", submission.getPreviousSubmissionId());
        out.put("supersededBySubmissionId", submission.getSupersededBySubmissionId());
        out.put("submitter", submission.getSubmitter());
        out.put("completionClaim", submission.getCompletionClaim());
        out.put("verificationNotes", submission.getVerificationNotes());
        out.put("commitSha", submission.getCommitSha());
        out.put("treeHash", submission.getTreeHash());
        out.put("diffDigest", submission.getDiffDigest());
        out.put("status", deriveSubmissionStatus(submission, isCurrent, completed, execReviews, legacyReviews));
        out.put("taskStatus", task == null || task.getStatus() == null ? null : task.getStatus().name());
        out.put("isCurrentSubmission", Boolean.valueOf(isCurrent));
        out.put("currentSubmissionId", currentSubId);
        out.put("currentSubmissionVersion", Integer.valueOf(currentVersion));
        out.put("reviews", combineReviews(execReviews, legacyReviews));
        out.put("consents", consents);
        out.put("gateSummary", gateSummary);
        out.put("artifacts", artifactViews);
        out.put("versions", versionList);
        out.put("completed", Boolean.valueOf(completed));
        out.put("completedAtEpochMs", completed && task != null ? Long.valueOf(task.getUpdatedAtEpochMs()) : null);
        out.put("autoMerged", Boolean.FALSE);
        out.put("autoPublished", Boolean.FALSE);
        out.put("createdAtEpochMs", Long.valueOf(submission.getCreatedAtEpochMs()));
        out.putAll(HarnessSubmissionGitMetadataSupport.read(support, submission));
        return out;
    }

    public Map<String, Object> buildTaskReadback(String taskId) {
        TaskRecord task = support.gateway.getTask(taskId);
        if (task == null) {
            throw new HarnessValidationException("TASK_NOT_FOUND", "task not found: " + taskId);
        }
        boolean done = TaskStatus.DONE.equals(task.getStatus());
        int currentVersion = resolveVersionNumber(
                support.gateway.listSubmissionsForTask(taskId), task.getSubmissionId(), 0);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("task", task);
        out.put("taskId", task.getTaskId());
        out.put("status", done ? "COMPLETED" : (task.getStatus() == null ? "UNKNOWN" : task.getStatus().name()));
        out.put("taskStatus", task.getStatus() == null ? null : task.getStatus().name());
        out.put("submissionId", task.getSubmissionId());
        out.put("currentSubmissionId", task.getSubmissionId());
        out.put("currentSubmissionVersion", Integer.valueOf(currentVersion));
        out.put("completed", Boolean.valueOf(done));
        out.put("completedAtEpochMs", done ? Long.valueOf(task.getUpdatedAtEpochMs()) : null);
        out.put("autoMerged", Boolean.FALSE);
        out.put("autoPublished", Boolean.FALSE);
        return out;
    }

    private static int resolveVersionNumber(List<SubmissionRecord> versions, String targetId, int fallback) {
        if (targetId == null || versions == null) {
            return fallback;
        }
        for (SubmissionRecord v : versions) {
            if (v != null && targetId.equals(v.getSubmissionId())) {
                return v.effectiveSubmissionVersion();
            }
        }
        return fallback;
    }

    private static List<Map<String, Object>> buildVersionSummaryList(List<SubmissionRecord> allVersions,
                                                                     String currentSubId,
                                                                     boolean taskDone) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(allVersions.size());
        for (SubmissionRecord v : allVersions) {
            if (v == null) {
                continue;
            }
            boolean vCurrent = v.getSubmissionId().equals(currentSubId);
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("submissionId", v.getSubmissionId());
            item.put("submissionVersion", Integer.valueOf(v.effectiveSubmissionVersion()));
            item.put("submissionDigest", v.getSubmissionDigest());
            item.put("isCurrentSubmission", Boolean.valueOf(vCurrent));
            item.put("supersededBySubmissionId", v.getSupersededBySubmissionId());
            item.put("status", vCurrent && taskDone ? "COMPLETED"
                    : (!vCurrent || v.getSupersededBySubmissionId() != null ? "SUPERSEDED" : "SUBMITTED"));
            item.put("createdAtEpochMs", Long.valueOf(v.getCreatedAtEpochMs()));
            list.add(item);
        }
        return list;
    }

    private static List<Map<String, Object>> combineReviews(List<ExecutionReviewRecord> execReviews,
                                                            List<ReviewRecord> legacyReviews) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        for (ExecutionReviewRecord r : execReviews) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("reviewId", r.getReviewId());
            m.put("type", "EXECUTION_REVIEW");
            m.put("submissionId", r.getSubmissionId());
            m.put("submissionDigest", r.getSubmissionDigest());
            m.put("reviewer", r.getReviewer());
            m.put("verdict", r.getVerdict() == null ? null : r.getVerdict().name());
            m.put("findingsSummary", r.getFindingsSummary());
            m.put("findings", r.getFindings());
            m.put("rationale", r.getRationale());
            m.put("createdAtEpochMs", Long.valueOf(r.getCreatedAtEpochMs()));
            list.add(m);
        }
        for (ReviewRecord r : legacyReviews) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("reviewId", r.getReviewId());
            m.put("type", "REVIEW");
            m.put("submissionId", r.getSubmissionId());
            m.put("reviewer", r.getReviewer());
            m.put("verdict", r.getVerdict() == null ? null : r.getVerdict().name());
            m.put("findingsSummary", r.getFindings());
            m.put("findings", Collections.emptyList());
            m.put("rationale", r.getRationale());
            m.put("createdAtEpochMs", Long.valueOf(r.getCreatedAtEpochMs()));
            list.add(m);
        }
        return list;
    }

    private static String deriveSubmissionStatus(SubmissionRecord submission,
                                                 boolean isCurrent,
                                                 boolean completed,
                                                 List<ExecutionReviewRecord> execReviews,
                                                 List<ReviewRecord> legacyReviews) {
        if (completed) {
            return "COMPLETED";
        }
        if (!isCurrent || HarnessCenterSupport.trimToNull(submission.getSupersededBySubmissionId()) != null) {
            return "SUPERSEDED";
        }
        ReviewVerdict latest = null;
        long latestTs = -1L;
        for (ExecutionReviewRecord r : execReviews) {
            if (r != null && r.getCreatedAtEpochMs() >= latestTs) {
                latestTs = r.getCreatedAtEpochMs();
                latest = r.getVerdict();
            }
        }
        for (ReviewRecord r : legacyReviews) {
            if (r != null && r.getCreatedAtEpochMs() >= latestTs) {
                latestTs = r.getCreatedAtEpochMs();
                latest = r.getVerdict();
            }
        }
        if (latest == ReviewVerdict.CHANGES_REQUESTED) {
            return "CHANGES_REQUESTED";
        }
        if (latest == ReviewVerdict.DISMISSED) {
            return "DISMISSED";
        }
        return latest == ReviewVerdict.APPROVED ? "APPROVED" : "SUBMITTED";
    }
}
