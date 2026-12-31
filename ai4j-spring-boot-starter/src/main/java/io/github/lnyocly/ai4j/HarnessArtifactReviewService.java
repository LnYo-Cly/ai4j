package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.ArtifactAvailabilityScope;
import io.github.lnyocly.ai4j.harness.ArtifactStoreService;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentRecord;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentSpec;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewSpec;
import io.github.lnyocly.ai4j.harness.FindingDisposition;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessStoreException;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.AcceptanceRecord;
import io.github.lnyocly.ai4j.harness.HarnessAcceptanceStatus;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.ReviewFinding;
import io.github.lnyocly.ai4j.harness.ReviewRecord;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.TypedArtifactRecord;
import io.github.lnyocly.ai4j.harness.VersionedGovernanceSupport;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.dispatch.HarnessDispatchService;
import io.github.lnyocly.ai4j.harness.dispatch.ReviewDispatchRequest;
import io.github.lnyocly.ai4j.harness.dispatch.ReviewDispatchResult;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cohesive service backing W10 cross-machine artifact exposure ({@code T11}) and
 * versioned independent review, stale-version fencing, and gate-witnessed completion
 * ({@code T16}, {@code T17}) with Boot 2/3/4-compatible HTTP error contracts.
 */
public final class HarnessArtifactReviewService {

    private final HarnessCenterSupport support;
    private final ArtifactStoreService artifactStoreService;
    private final HarnessDispatchService dispatchService;

    public HarnessArtifactReviewService(HarnessCenterSupport support, ArtifactStoreService artifactStoreService) {
        if (support == null) {
            throw new IllegalArgumentException("HarnessCenterSupport is required");
        }
        this.support = support;
        this.artifactStoreService = artifactStoreService == null
                ? new ArtifactStoreService(support.gateway) : artifactStoreService;
        this.dispatchService = new HarnessDispatchService(support.gateway);
    }

    public ArtifactStoreService getArtifactStoreService() {
        return artifactStoreService;
    }

    // ---- Versioned Submission, Review, Consent & Completion ----

    ResponseEntity<Map<String, Object>> submitTask(String authorization,
                                                   String idemHeader,
                                                   String tenantHeader,
                                                   final String taskId,
                                                   final Map<String, Object> body) {
        requirePayload(body, "submission payload is required");
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final String executionId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("executionId")));
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                AuthAction.SUBMIT_TASK, "task", taskId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, taskId);
                    }
                },
                "tasks:submit:" + taskId, idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        HarnessSubmissionSpec spec = HarnessSubmissionSpec.builder()
                                .completionClaim(HarnessCenterSupport.firstNonBlank(
                                        HarnessCenterSupport.asString(body.get("completionClaim")),
                                        HarnessCenterSupport.asString(body.get("summary"))))
                                .verificationNotes(HarnessCenterSupport.asString(body.get("verificationNotes")))
                                .commitSha(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("commitSha"))))
                                .treeHash(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("treeHash"))))
                                .diffDigest(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("diffDigest"))))
                                .diffText(HarnessCenterSupport.asString(body.get("diffText")))
                                .diffBlobId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("diffBlobId"))))
                                .leaseId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("leaseId"))))
                                .fencingToken(HarnessCenterSupport.asLong(body.get("fencingToken"), 0L))
                                .deliverables(HarnessCenterSupport.asStringList(body.get("deliverables")))
                                .artifactIds(HarnessCenterSupport.asStringList(body.get("artifactIds")))
                                .evidenceIds(HarnessCenterSupport.asStringList(body.get("evidenceIds")))
                                .knownGaps(HarnessCenterSupport.asStringList(body.get("knownGaps")))
                                .residualRisks(HarnessCenterSupport.asStringList(body.get("residualRisks")))
                                .build();
                        SubmissionRecord submission = support.gateway.submitTask(
                                taskId, executionId, spec, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        Map<String, Object> gitFields = HarnessSubmissionGitMetadataSupport.record(support, principal, submission, body);
                        out.put("submission", HarnessSubmissionGitMetadataSupport.withMetadata(submission, gitFields));
                        out.putAll(gitFields);
                        out.put("submissionId", submission.getSubmissionId());
                        out.put("submissionVersion", Integer.valueOf(submission.effectiveSubmissionVersion()));
                        out.put("submissionDigest", HarnessDigests.computeSubmissionDigest(submission));
                        out.put("previousSubmissionId", submission.getPreviousSubmissionId());
                        if (HarnessCenterSupport.asBoolean(body.get("autoDispatchReview"), false)) {
                            ReviewDispatchResult reviewDispatch = dispatchService.dispatchReview(
                                    ReviewDispatchRequest.builder()
                                            .taskId(taskId)
                                            .submissionId(submission.getSubmissionId())
                                            .reviewerAgentId(HarnessCenterSupport.trimToNull(
                                                    HarnessCenterSupport.asString(body.get("reviewerAgentId"))))
                                            .targetNodeId(HarnessCenterSupport.trimToNull(
                                                    HarnessCenterSupport.asString(body.get("reviewTargetNodeId"))))
                                            .requiredTags(HarnessCenterSupport.asStringList(body.get("reviewRequiredTags")))
                                            .strictNodeIsolation(HarnessCenterSupport.asBoolean(body.get("strictNodeIsolation"), false))
                                            .requireEligibleNode(HarnessCenterSupport.asBoolean(body.get("requireEligibleNode"), false))
                                            .build(),
                                    principal.toHarnessActor());
                            out.put("reviewDispatch", reviewDispatch);
                            if (!reviewDispatch.isAlreadyDispatched() && reviewDispatch.getExecution() != null) {
                                ExecutionRecord reviewExec = reviewDispatch.getExecution();
                                support.publishWakeSafely(principal.getTenantId(), reviewExec.getExecutionId(),
                                        reviewExec.getScopeKey(), reviewExec.getTargetNodeId(), "review.dispatched");
                            }
                        }
                        return new HarnessCenterSupport.MutationResult(submission.getSubmissionId(), out);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> recordAcceptance(String authorization, String idemHeader,
            String tenantHeader, String submissionId, Map<String, Object> body) {
        requirePayload(body, "acceptance payload is required");
        String digest = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("submissionDigest")));
        String check = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("checkId")));
        String summary = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("summary")));
        HarnessAcceptanceStatus status = HarnessCenterSupport.parseEnum(
                HarnessAcceptanceStatus.class, HarnessCenterSupport.asString(body.get("status")), "acceptance status");
        if (digest == null || check == null || summary == null
                || (status != HarnessAcceptanceStatus.PASS && status != HarnessAcceptanceStatus.FAIL)) {
            throw new HarnessValidationException("submissionDigest, checkId, summary and PASS or FAIL are required");
        }
        return runSubmissionGovernanceMutation(authorization, idemHeader, tenantHeader,
                AuthAction.REVIEW_SUBMISSION, "submissions:acceptance:" + submissionId,
                submissionId, body, optionalInt(body.get("expectedSubmissionVersion")), digest,
                (principal, submission) -> {
                    AcceptanceRecord record = support.gateway.recordAcceptance(AcceptanceRecord.builder()
                            .acceptanceId("acceptance_" + java.util.UUID.randomUUID())
                            .taskId(submission.getTaskId()).executionId(submission.getExecutionId())
                            .submissionId(submission.getSubmissionId()).checkId(check)
                            .status(status).summary(summary).evaluatedAtEpochMs(System.currentTimeMillis())
                            .build(), principal.toHarnessActor());
                    return new HarnessCenterSupport.MutationResult(record.getAcceptanceId(),
                            Collections.<String, Object>singletonMap("acceptance", record));
                });
    }

    ResponseEntity<Map<String, Object>> reviewSubmission(String authorization,
                                                         String idemHeader,
                                                         String tenantHeader,
                                                         final String submissionId,
                                                         final Map<String, Object> body) {
        requirePayload(body, "review payload is required");
        final ReviewVerdict verdict = HarnessCenterSupport.parseEnum(
                ReviewVerdict.class, HarnessCenterSupport.asString(body.get("verdict")), "review verdict");
        if (verdict == null) {
            throw new HarnessValidationException("verdict is required");
        }
        final Integer expectedVersion = optionalInt(body.get("expectedSubmissionVersion"));
        final String requestedDigest = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("submissionDigest")));
        return runSubmissionGovernanceMutation(authorization, idemHeader, tenantHeader,
                AuthAction.REVIEW_SUBMISSION, "submissions:review:" + submissionId,
                submissionId, body, expectedVersion, requestedDigest,
                new SubmissionMutation() {
                    @Override
                    public HarnessCenterSupport.MutationResult execute(AuthPrincipal principal, SubmissionRecord submission) {
                        boolean typed = HarnessCenterSupport.asBoolean(body.get("executionReview"), false)
                                || requestedDigest != null
                                || expectedVersion != null
                                || body.get("findings") instanceof Collection;
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        if (typed) {
                            ExecutionReviewSpec spec = ExecutionReviewSpec.builder()
                                    .reviewId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("reviewId"))))
                                    .submissionId(submissionId)
                                    .expectedSubmissionVersion(expectedVersion)
                                    .submissionDigest(HarnessCenterSupport.firstNonBlank(
                                            requestedDigest, HarnessDigests.computeSubmissionDigest(submission)))
                                    .verdict(verdict)
                                    .findingsSummary(HarnessCenterSupport.firstNonBlank(
                                            HarnessCenterSupport.asString(body.get("findingsSummary")),
                                            HarnessCenterSupport.asString(body.get("summary"))))
                                    .rationale(HarnessCenterSupport.asString(body.get("rationale")))
                                    .findings(HarnessCenterSupport.convertList(body.get("findings"), ReviewFinding.class))
                                    .build();
                            ExecutionReviewRecord record = support.gateway.submitExecutionReview(spec, principal.toHarnessActor());
                            Map<String, Object> gitFields = HarnessSubmissionGitMetadataSupport.merge(support, principal, submission, body);
                            out.put("review", HarnessSubmissionGitMetadataSupport.withMetadata(record, gitFields));
                            out.putAll(gitFields);
                            return new HarnessCenterSupport.MutationResult(record.getReviewId(), out);
                        }
                        ReviewRecord record = support.gateway.reviewSubmission(
                                submissionId, verdict,
                                HarnessCenterSupport.firstNonBlank(
                                        HarnessCenterSupport.asString(body.get("findingsSummary")),
                                        HarnessCenterSupport.asString(body.get("findings"))),
                                HarnessCenterSupport.asString(body.get("rationale")),
                                principal.toHarnessActor());
                        Map<String, Object> gitFields = HarnessSubmissionGitMetadataSupport.merge(support, principal, submission, body);
                            out.put("review", HarnessSubmissionGitMetadataSupport.withMetadata(record, gitFields));
                            out.putAll(gitFields);
                        return new HarnessCenterSupport.MutationResult(record.getReviewId(), out);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> grantReviewConsent(String authorization,
                                                           String idemHeader,
                                                           String tenantHeader,
                                                           final String submissionId,
                                                           final Map<String, Object> body) {
        requirePayload(body, "consent payload is required");
        final Integer expectedVersion = optionalInt(body.get("expectedSubmissionVersion"));
        final String requestedDigest = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("submissionDigest")));
        return runSubmissionGovernanceMutation(authorization, idemHeader, tenantHeader,
                AuthAction.GRANT_REVIEW_CONSENT, "submissions:consent:" + submissionId,
                submissionId, body, expectedVersion, requestedDigest,
                new SubmissionMutation() {
                    @Override
                    public HarnessCenterSupport.MutationResult execute(AuthPrincipal principal, SubmissionRecord submission) {
                        ContentPinnedConsentSpec spec = ContentPinnedConsentSpec.builder()
                                .consentId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("consentId"))))
                                .submissionId(submissionId)
                                .expectedSubmissionVersion(expectedVersion)
                                .submissionDigest(HarnessCenterSupport.firstNonBlank(
                                        requestedDigest, HarnessDigests.computeSubmissionDigest(submission)))
                                .approved(HarnessCenterSupport.asBoolean(body.get("approved"), true))
                                .rationale(HarnessCenterSupport.asString(body.get("rationale")))
                                .dispositions(HarnessCenterSupport.convertList(body.get("dispositions"), FindingDisposition.class))
                                .build();
                        ContentPinnedConsentRecord record = support.gateway.reviewConsent(spec, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("consent", record);
                        return new HarnessCenterSupport.MutationResult(record.getConsentId(), out);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> completeTask(String authorization,
                                                     String idemHeader,
                                                     String tenantHeader,
                                                     final String taskId,
                                                     final Map<String, Object> body) {
        requirePayload(body, "complete task payload is required");
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final String submissionId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("submissionId")));
        if (submissionId == null) {
            throw new HarnessValidationException("submissionId is required");
        }
        final Integer expectedVersion = optionalInt(body.get("expectedSubmissionVersion"));
        final String requestedDigest = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("submissionDigest")));
        final HarnessCenterSupport.VerifiedAuth verified =
                support.authenticateBearer(HarnessCenterSupport.requireBearerToken(authorization));
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            final SubmissionRecord submission = support.gateway.getSubmission(submissionId);
            String submitterId = resolveSubmitterOrOwnerId(submission);
            String targetTenant = HarnessCenterSupport.resolveTargetTenant(
                    HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                    verified.principal);
            String projectId = HarnessCenterSupport.firstNonBlank(
                    HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, taskId),
                    HarnessProjectScopeGuard.resolveSubmissionProjectId(support.gateway, submission));
            AuthorizationRequest.Builder completeAuth = AuthorizationRequest.builder()
                    .principal(verified.principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.COMPLETE_TASK)
                    .resourceType("task")
                    .resourceId(taskId)
                    .submitterPrincipalId(submitterId);
            if (projectId != null) {
                completeAuth.attribute("projectId", projectId);
            }
            support.authorizer.check(completeAuth.build());

            // Durable idempotency replay before state-transition checks so retries after delayed receipts succeed cleanly.
            HarnessCenterIdempotencyStore.StoredReceipt cached =
                    support.idempotencyStore.find(verified.principal.getTenantId(), "tasks:complete:" + taskId, idempotencyKey);
            if (cached != null) {
                Map<String, Object> replay = HarnessCenterIdempotencyStore.decodeMapResponse(cached);
                replay.put("idempotentReplay", Boolean.TRUE);
                return ResponseEntity.status(cached.getStatusCode()).body(replay);
            }

            if (submission == null) {
                throw new HarnessValidationException(
                        VersionedGovernanceSupport.ERROR_SUBMISSION_NOT_FOUND, "submission not found: " + submissionId);
            }
            TaskRecord task = support.gateway.getTask(taskId);
            ResponseEntity<Map<String, Object>> stale = checkStaleSubmissionResponse(
                    task, submission, expectedVersion, requestedDigest);
            if (stale != null) {
                return stale;
            }
            try {
                return support.runIdempotentInActiveContext(verified.principal, "tasks:complete:" + taskId,
                        idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                            @Override
                            public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                                TaskRecord completed = support.gateway.completeTask(
                                        taskId, submissionId, principal.toHarnessActor());
                                VersionedGovernanceSupport.GateSummary gateSummary =
                                        support.gateway.evaluateSubmissionGates(submissionId);
                                Map<String, Object> out = new LinkedHashMap<String, Object>();
                                out.put("task", completed);
                                out.put("taskId", completed.getTaskId());
                                out.put("submissionId", submissionId);
                                out.put("submissionVersion", Integer.valueOf(submission.effectiveSubmissionVersion()));
                                out.put("submissionDigest", HarnessDigests.computeSubmissionDigest(submission));
                                out.put("status", "COMPLETED");
                                out.put("taskStatus", completed.getStatus() == null ? "DONE" : completed.getStatus().name());
                                out.put("completed", Boolean.TRUE);
                                out.put("completedAtEpochMs", Long.valueOf(completed.getUpdatedAtEpochMs()));
                                out.put("autoMerged", Boolean.FALSE);
                                out.put("autoPublished", Boolean.FALSE);
                                out.put("gateSummary", gateSummary);
                                return new HarnessCenterSupport.MutationResult(completed.getTaskId(), out);
                            }
                        });
            } catch (HarnessStoreException ex) {
                return translateGovernanceMutationError(ex, task, submission, submitterId, verified.principal.getPrincipalId());
            }
        }
    }

    // ---- Read Projections & Artifact Upload Helpers ----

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

    public static byte[] decodeArtifactBytes(Map<String, Object> body) {
        String b64 = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("contentBase64")));
        if (b64 != null) {
            try {
                return Base64.getDecoder().decode(b64);
            } catch (IllegalArgumentException ex) {
                throw new HarnessValidationException("invalid base64 in contentBase64");
            }
        }
        Object rawText = body.get("contentText");
        return rawText != null ? String.valueOf(rawText).getBytes(StandardCharsets.UTF_8) : null;
    }

    public static ResponseEntity<Map<String, Object>> localOnlyArtifactResponse(String artifactId,
                                                                                String remediationHint,
                                                                                String message) {
        Map<String, Object> extra = new LinkedHashMap<String, Object>();
        extra.put("artifactId", artifactId);
        extra.put("availabilityScope", ArtifactAvailabilityScope.LOCAL_ONLY.name());
        extra.put("remediationActions", VersionedGovernanceSupport.LOCAL_ONLY_REMEDIATION_ACTIONS);
        extra.put("remediationHint", HarnessCenterSupport.firstNonBlank(
                remediationHint, VersionedGovernanceSupport.DEFAULT_LOCAL_ONLY_REMEDIATION_HINT));
        return errorEnvelopeResponse(409, VersionedGovernanceSupport.ERROR_ARTIFACT_LOCAL_ONLY,
                VersionedGovernanceSupport.ERROR_ARTIFACT_LOCAL_ONLY, message, extra);
    }

    // ---- Internal Helpers ----

    private interface SubmissionMutation {
        HarnessCenterSupport.MutationResult execute(AuthPrincipal principal, SubmissionRecord submission);
    }

    private ResponseEntity<Map<String, Object>> runSubmissionGovernanceMutation(String authorization,
                                                                                String idemHeader,
                                                                                String tenantHeader,
                                                                                AuthAction action,
                                                                                String idemScope,
                                                                                String submissionId,
                                                                                Map<String, Object> body,
                                                                                Integer expectedVersion,
                                                                                String requestedDigest,
                                                                                final SubmissionMutation mutation) {
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final HarnessCenterSupport.VerifiedAuth verified =
                support.authenticateBearer(HarnessCenterSupport.requireBearerToken(authorization));
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            final SubmissionRecord submission = support.gateway.getSubmission(submissionId);
            String submitterId = resolveSubmitterOrOwnerId(submission);
            String targetTenant = HarnessCenterSupport.resolveTargetTenant(
                    HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                    verified.principal);
            String projectId = HarnessProjectScopeGuard.resolveSubmissionProjectId(support.gateway, submission);
            AuthorizationRequest.Builder subAuth = AuthorizationRequest.builder()
                    .principal(verified.principal)
                    .targetTenantId(targetTenant)
                    .action(action)
                    .resourceType("submission")
                    .resourceId(submissionId)
                    .submitterPrincipalId(submitterId);
            if (projectId != null) {
                subAuth.attribute("projectId", projectId);
            }
            try {
                support.authorizer.check(subAuth.build());
            } catch (HarnessAuthorizationException authEx) {
                if (HarnessAuthorizationException.ERROR_SELF_REVIEW_DENIED.equals(authEx.getErrorCode())) {
                    return selfReviewForbiddenResponse(true, authEx.getMessage(),
                            submissionId, submitterId, verified.principal.getPrincipalId());
                }
                throw authEx;
            }
            if (submission == null) {
                throw new HarnessValidationException(
                        VersionedGovernanceSupport.ERROR_SUBMISSION_NOT_FOUND, "submission not found: " + submissionId);
            }
            TaskRecord task = support.gateway.getTask(submission.getTaskId());
            ResponseEntity<Map<String, Object>> stale = checkStaleSubmissionResponse(
                    task, submission, expectedVersion, requestedDigest);
            if (stale != null) {
                return stale;
            }
            try {
                return support.runIdempotentInActiveContext(verified.principal, idemScope, idempotencyKey,
                        new HarnessCenterSupport.IdempotentAction() {
                            @Override
                            public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                                return mutation.execute(principal, submission);
                            }
                        });
            } catch (HarnessStoreException ex) {
                return translateGovernanceMutationError(ex, task, submission, submitterId, verified.principal.getPrincipalId());
            }
        }
    }

    private ResponseEntity<Map<String, Object>> checkStaleSubmissionResponse(TaskRecord task,
                                                                             SubmissionRecord submission,
                                                                             Integer expectedVersion,
                                                                             String requestedDigest) {
        if (task == null || submission == null) {
            return null;
        }
        String currentId = HarnessCenterSupport.trimToNull(task.getSubmissionId());
        SubmissionRecord currentSub = currentId == null ? null : support.gateway.getSubmission(currentId);
        int submittedVer = submission.effectiveSubmissionVersion();
        int currentVer = currentSub != null ? currentSub.effectiveSubmissionVersion() : submittedVer;
        String canonicalDigest = HarnessDigests.computeSubmissionDigest(submission);
        String currentDigest = currentSub == null ? null : HarnessDigests.computeSubmissionDigest(currentSub);
        if (!submission.getSubmissionId().equals(currentId)) {
            return staleSubmissionResponse(submission.getSubmissionId(), submittedVer, currentVer,
                    currentId, currentDigest,
                    "submission is no longer the current task submission: " + submission.getSubmissionId());
        }
        if (expectedVersion != null && expectedVersion.intValue() != submittedVer) {
            return staleSubmissionResponse(submission.getSubmissionId(), expectedVersion.intValue(), currentVer,
                    currentId, canonicalDigest,
                    "stale submission version: expected v" + expectedVersion + " but current is v" + currentVer);
        }
        if (requestedDigest != null && !requestedDigest.equals(canonicalDigest)) {
            return staleSubmissionResponse(submission.getSubmissionId(), submittedVer, currentVer,
                    currentId, canonicalDigest,
                    "submissionDigest mismatch for " + submission.getSubmissionId());
        }
        return null;
    }

    private ResponseEntity<Map<String, Object>> translateGovernanceMutationError(HarnessStoreException ex,
                                                                                 TaskRecord task,
                                                                                 SubmissionRecord submission,
                                                                                 String submitterId,
                                                                                 String callerId) {
        String code = ex.getErrorCode();
        if (VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN.equals(code)) {
            return selfReviewForbiddenResponse(false, ex.getMessage(),
                    submission == null ? null : submission.getSubmissionId(), submitterId, callerId);
        }
        if (VersionedGovernanceSupport.ERROR_STALE_SUBMISSION_VERSION.equals(code)) {
            String currentId = task == null ? null : task.getSubmissionId();
            SubmissionRecord currentSub = currentId == null ? null : support.gateway.getSubmission(currentId);
            int submittedVer = submission == null ? 0 : submission.effectiveSubmissionVersion();
            int currentVer = currentSub == null ? submittedVer : currentSub.effectiveSubmissionVersion();
            return staleSubmissionResponse(
                    submission == null ? null : submission.getSubmissionId(), submittedVer, currentVer,
                    currentId, currentSub == null ? null : currentSub.getSubmissionDigest(), ex.getMessage());
        }
        if (VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED.equals(code)) {
            return gateUnsatisfiedResponse(task, submission, ex.getMessage());
        }
        throw ex;
    }

    private ResponseEntity<Map<String, Object>> gateUnsatisfiedResponse(TaskRecord task,
                                                                        SubmissionRecord submission,
                                                                        String message) {
        VersionedGovernanceSupport.GateSummary summary = submission == null
                ? VersionedGovernanceSupport.GateSummary.builder().ready(false).build()
                : support.gateway.evaluateSubmissionGates(submission.getSubmissionId());
        List<String> missing = new ArrayList<String>(summary.getMissingGates());
        if (missing.isEmpty()) {
            missing.add("completion_gate");
        }
        Map<String, Object> extra = new LinkedHashMap<String, Object>();
        extra.put("taskId", task == null ? null : task.getTaskId());
        extra.put("submissionId", submission == null ? null : submission.getSubmissionId());
        extra.put("missingGates", missing);
        extra.put("failedGates", summary.getFailedGates());
        extra.put("gateSummary", summary);
        extra.put("autoMerged", Boolean.FALSE);
        extra.put("autoPublished", Boolean.FALSE);
        return errorEnvelopeResponse(412, VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED,
                VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED, message, extra);
    }

    private static ResponseEntity<Map<String, Object>> selfReviewForbiddenResponse(boolean kernelOrigin,
                                                                                   String message,
                                                                                   String submissionId,
                                                                                   String submitterId,
                                                                                   String reviewerId) {
        Map<String, Object> extra = new LinkedHashMap<String, Object>();
        extra.put("submissionId", submissionId);
        extra.put("submitterId", submitterId);
        extra.put("reviewerId", reviewerId);
        String topCode = kernelOrigin
                ? HarnessAuthorizationException.ERROR_SELF_REVIEW_DENIED
                : VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN;
        return errorEnvelopeResponse(403, topCode, VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN, message, extra);
    }

    private static ResponseEntity<Map<String, Object>> staleSubmissionResponse(String submissionId,
                                                                               int submittedVersion,
                                                                               int currentVersion,
                                                                               String currentSubmissionId,
                                                                               String currentDigest,
                                                                               String message) {
        Map<String, Object> extra = new LinkedHashMap<String, Object>();
        extra.put("submissionId", submissionId);
        extra.put("submittedVersion", Integer.valueOf(submittedVersion));
        extra.put("currentVersion", Integer.valueOf(currentVersion));
        extra.put("currentSubmissionId", currentSubmissionId);
        extra.put("currentSubmissionDigest", currentDigest);
        return errorEnvelopeResponse(409, VersionedGovernanceSupport.ERROR_STALE_SUBMISSION_VERSION,
                VersionedGovernanceSupport.ERROR_STALE_SUBMISSION_VERSION, message, extra);
    }

    private static ResponseEntity<Map<String, Object>> errorEnvelopeResponse(int status,
                                                                             String topErrorCode,
                                                                             String nestedErrorCode,
                                                                             String message,
                                                                             Map<String, Object> extra) {
        Map<String, Object> err = new LinkedHashMap<String, Object>();
        err.put("code", nestedErrorCode);
        err.put("message", message);
        if (extra != null) {
            err.putAll(extra);
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("errorCode", topErrorCode);
        out.put("message", message);
        if (extra != null) {
            out.putAll(extra);
        }
        out.put("error", err);
        return ResponseEntity.status(status).body(out);
    }

    private String resolveSubmitterOrOwnerId(SubmissionRecord submission) {
        String id = HarnessCenterSupport.resolveSubmitterId(submission);
        if (id != null || submission == null || submission.getExecutionId() == null) {
            return id;
        }
        ExecutionRecord exec = support.gateway.getExecution(submission.getExecutionId());
        return exec == null ? null : HarnessCenterSupport.firstNonBlank(exec.getAgentId(), exec.getWorkerId());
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

    private static void requirePayload(Map<String, Object> body, String message) {
        if (body == null) {
            throw new HarnessValidationException(message);
        }
        ZeroCredentialGuard.validatePayload(body);
    }

    private static Integer optionalInt(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return Integer.valueOf(((Number) value).intValue());
        }
        try {
            return Integer.valueOf(Integer.parseInt(String.valueOf(value).trim()));
        } catch (NumberFormatException ex) {
            throw new HarnessValidationException("expectedSubmissionVersion must be an integer");
        }
    }
}
