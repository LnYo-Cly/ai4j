package io.github.lnyocly.ai4j.harness;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Collaborator enforcing {@link ExecutionReviewRecord} vs {@link ContentPinnedConsentRecord}
 * separation, human/owner-only consent signing, submission digest pinning, per-finding
 * disposition coverage, and independent {@link WitnessRunner} verification ({@link GateRunRecord}).
 */
public final class GovernanceReviewService {

    public static final String ERROR_CONSENT_AGENT_FORBIDDEN = "CONSENT_AGENT_FORBIDDEN";
    public static final String ERROR_CONSENT_DIGEST_MISMATCH = "CONSENT_DIGEST_MISMATCH";
    public static final String ERROR_CONSENT_FINDINGS_UNCOVERED = "CONSENT_FINDINGS_UNCOVERED";
    public static final String ERROR_WITNESS_FAILED = "WITNESS_FAILED";
    public static final String ERROR_SELF_REVIEW_FORBIDDEN = VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN;
    public static final String ERROR_STALE_SUBMISSION_VERSION = VersionedGovernanceSupport.ERROR_STALE_SUBMISSION_VERSION;
    public static final String ERROR_GATE_UNSATISFIED = VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED;

    private final HarnessStore store;
    private final HarnessContract contract;
    private final HarnessEventJournal eventJournal;
    private final HarnessProjectionEngine projectionEngine;
    private final HarnessActor defaultActor;

    public GovernanceReviewService(HarnessStore store,
                                   HarnessContract contract,
                                   HarnessEventJournal eventJournal,
                                   HarnessProjectionEngine projectionEngine,
                                   HarnessActor defaultActor) {
        this.store = store;
        this.contract = contract == null ? HarnessContract.builder().build() : contract;
        this.eventJournal = eventJournal;
        this.projectionEngine = projectionEngine;
        this.defaultActor = HarnessSupport.normalizeActor(defaultActor, HarnessActor.agent("harness-agent"));
    }

    public ExecutionReviewRecord submitExecutionReview(ExecutionReviewSpec spec, HarnessActor actor) {
        if (spec == null) {
            throw new HarnessValidationException("execution review specification is required");
        }
        final String submissionId = HarnessSupport.requireText(spec.getSubmissionId(), "submission id");
        if (spec.getVerdict() == null) {
            throw new HarnessValidationException("execution review verdict is required");
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return HarnessSupport.write(store, new HarnessSupport.StateCommand<ExecutionReviewRecord>() {
            @Override
            public ExecutionReviewRecord apply(HarnessState state) {
                SubmissionRecord submission = state.getSubmissions().get(submissionId);
                if (submission == null) {
                    throw new HarnessValidationException(VersionedGovernanceSupport.ERROR_SUBMISSION_NOT_FOUND,
                            "submission not found: " + submissionId);
                }
                TaskRecord task = HarnessSupport.requireTask(state, submission.getTaskId());
                SubmissionRecord currentSub = task.getSubmissionId() == null
                        ? null : state.getSubmissions().get(task.getSubmissionId());
                VersionedGovernanceSupport.assertCurrentSubmission(
                        task, submission, currentSub, spec.getExpectedSubmissionVersion(), spec.getSubmissionDigest());
                ExecutionRecord execution = submission.getExecutionId() == null
                        ? null : state.getExecutions().get(submission.getExecutionId());
                VersionedGovernanceSupport.assertIndependentReviewer(state, contract, task, submission, execution, effectiveActor);
                String actualDigest = ensureSubmissionDigest(submission);
                List<ReviewFinding> findings = normalizeFindings(spec.getFindings());
                String reviewId = HarnessSupport.valueOrGenerated(spec.getReviewId(), "exrev_");
                ExecutionReviewRecord review = ExecutionReviewRecord.builder()
                        .reviewId(reviewId)
                        .submissionId(submissionId)
                        .taskId(submission.getTaskId())
                        .executionId(submission.getExecutionId())
                        .scopeKey(task.getScopeKey())
                        .submissionDigest(actualDigest)
                        .reviewer(HarnessSupport.copyActor(effectiveActor))
                        .verdict(spec.getVerdict())
                        .findingsSummary(spec.getFindingsSummary())
                        .findings(findings)
                        .rationale(spec.getRationale())
                        .createdAtEpochMs(HarnessSupport.now())
                        .build();
                state.getExecutionReviews().put(reviewId, review);
                if (spec.getVerdict() == ReviewVerdict.CHANGES_REQUESTED) {
                    task.setStatus(TaskStatus.ACTIVE);
                    task.setUpdatedAtEpochMs(HarnessSupport.now());
                    task.setVersion(task.getVersion() + 1L);
                    eventJournal.addEvent(state, "task.changes_requested", task.getTaskId(), effectiveActor,
                            HarnessSupport.mapOf("submissionId", submissionId, "reviewId", reviewId));
                }
                eventJournal.addEvent(state, "execution_review.recorded", reviewId, effectiveActor,
                        HarnessSupport.mapOf("submissionId", submissionId,
                                "verdict", spec.getVerdict().name(),
                                "findingCount", findings.size(),
                                "submissionDigest", actualDigest));
                return review.copy();
            }
        });
    }

    public ContentPinnedConsentRecord reviewConsent(ContentPinnedConsentSpec spec, HarnessActor actor) {
        if (spec == null) {
            throw new HarnessValidationException("content-pinned consent specification is required");
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        if (!effectiveActor.isHumanOrOwner()) {
            throw new HarnessValidationException(ERROR_CONSENT_AGENT_FORBIDDEN,
                    "protocol violation: only a human or owner principal may sign ContentPinnedConsent, rejected actor "
                            + effectiveActor.resolveKind().wireValue() + ":" + effectiveActor.getId());
        }
        final String submissionId = HarnessSupport.requireText(spec.getSubmissionId(), "submission id");
        final String pinnedDigest = HarnessSupport.requireText(spec.getSubmissionDigest(), "submissionDigest");
        return HarnessSupport.write(store, new HarnessSupport.StateCommand<ContentPinnedConsentRecord>() {
            @Override
            public ContentPinnedConsentRecord apply(HarnessState state) {
                SubmissionRecord submission = state.getSubmissions().get(submissionId);
                if (submission == null) {
                    throw new HarnessValidationException(VersionedGovernanceSupport.ERROR_SUBMISSION_NOT_FOUND,
                            "submission not found: " + submissionId);
                }
                TaskRecord task = HarnessSupport.requireTask(state, submission.getTaskId());
                SubmissionRecord currentSub = task.getSubmissionId() == null
                        ? null : state.getSubmissions().get(task.getSubmissionId());
                VersionedGovernanceSupport.assertCurrentSubmission(
                        task, submission, currentSub, spec.getExpectedSubmissionVersion(), pinnedDigest);
                ExecutionRecord execution = submission.getExecutionId() == null ? null : state.getExecutions().get(submission.getExecutionId());
                VersionedGovernanceSupport.assertIndependentConsenter(state, contract, task, submission, execution, effectiveActor);
                ensureSubmissionDigest(submission);
                List<FindingDisposition> dispositions = normalizeDispositions(spec.getDispositions());
                if (spec.isApproved()) {
                    List<String> uncovered = findUncoveredFindings(state, submissionId, dispositions);
                    if (!uncovered.isEmpty()) {
                        throw new HarnessConflictException(ERROR_CONSENT_FINDINGS_UNCOVERED,
                                "ContentPinnedConsent must cover every review finding disposition; uncovered: "
                                        + uncovered);
                    }
                }
                long now = HarnessSupport.now();
                String consentId = HarnessSupport.valueOrGenerated(spec.getConsentId(), "consent_");
                ContentPinnedConsentRecord consent = ContentPinnedConsentRecord.builder()
                        .consentId(consentId)
                        .submissionId(submissionId)
                        .taskId(submission.getTaskId())
                        .executionId(submission.getExecutionId())
                        .scopeKey(task.getScopeKey())
                        .submissionDigest(pinnedDigest)
                        .consenter(HarnessSupport.copyActor(effectiveActor))
                        .approved(spec.isApproved())
                        .rationale(spec.getRationale())
                        .dispositions(dispositions)
                        .consentedAtEpochMs(now)
                        .version(1L)
                        .build();
                state.getConsents().put(consentId, consent);
                eventJournal.addEvent(state, "consent.recorded", consentId, effectiveActor,
                        HarnessSupport.mapOf("submissionId", submissionId,
                                "approved", spec.isApproved(),
                                "submissionDigest", pinnedDigest,
                                "dispositionCount", dispositions.size()));
                return consent.copy();
            }
        });
    }

    public List<ExecutionReviewRecord> listExecutionReviews(String submissionId) {
        String subKey = HarnessSupport.trimToNull(submissionId);
        HarnessIncrementalStore inc = HarnessIncrementalAccess.of(store);
        List<HarnessEntityRecord> rows = subKey != null
                ? inc.listEntitiesByRef(HarnessEntityIndex.TYPE_EXECUTION_REVIEW, subKey)
                : inc.listEntitiesByType(HarnessEntityIndex.TYPE_EXECUTION_REVIEW, null, null);
        List<ExecutionReviewRecord> result = new ArrayList<ExecutionReviewRecord>();
        for (HarnessEntityRecord row : rows) {
            ExecutionReviewRecord review = row == null ? null : row.decode(ExecutionReviewRecord.class);
            if (review != null && (subKey == null || subKey.equals(review.getSubmissionId()))) {
                result.add(review.copy());
            }
        }
        Collections.sort(result, Comparator.comparingLong(ExecutionReviewRecord::getCreatedAtEpochMs));
        return result;
    }

    public List<ContentPinnedConsentRecord> listConsents(String submissionId) {
        String subKey = HarnessSupport.trimToNull(submissionId);
        HarnessIncrementalStore inc = HarnessIncrementalAccess.of(store);
        List<HarnessEntityRecord> rows = subKey != null
                ? inc.listEntitiesByRef(HarnessEntityIndex.TYPE_CONSENT, subKey)
                : inc.listEntitiesByType(HarnessEntityIndex.TYPE_CONSENT, null, null);
        List<ContentPinnedConsentRecord> result = new ArrayList<ContentPinnedConsentRecord>();
        for (HarnessEntityRecord row : rows) {
            ContentPinnedConsentRecord consent = row == null ? null : row.decode(ContentPinnedConsentRecord.class);
            if (consent != null && (subKey == null || subKey.equals(consent.getSubmissionId()))) {
                result.add(consent.copy());
            }
        }
        Collections.sort(result, Comparator.comparingLong(ContentPinnedConsentRecord::getConsentedAtEpochMs));
        return result;
    }

    public GateRunRecord witnessRerun(WitnessRunSpec spec, WitnessRunner runner, HarnessActor actor) {
        if (spec == null) {
            throw new HarnessValidationException("witness run specification is required");
        }
        if (runner == null) {
            throw new HarnessValidationException("witness runner is required");
        }
        final String gateName = HarnessSupport.requireText(spec.getGateName(), "witness gate name");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        if (!effectiveActor.isPrivilegedSupervisor(true) && !effectiveActor.isWorker()) {
            throw new HarnessValidationException(
                    "an Agent or unknown actor cannot execute an independent Witness gate run; host/system/human witness principal required");
        }
        final WitnessGatePolicy.WitnessBinding precheckBinding = WitnessGatePolicy.resolveWitnessPrecheckBinding(
                HarnessIncrementalAccess.of(store), spec.getTaskId(), spec.getExecutionId(),
                spec.getSubmissionId(), spec.getSubmissionDigest(), spec.getContractDigest());
        WitnessGatePolicy.assertIndependentWitnessPrecheck(HarnessIncrementalAccess.of(store),
                precheckBinding.getSubmissionId(), spec.getExecutionId(), effectiveActor);

        WitnessRequest request = WitnessGatePolicy.buildWitnessRequest(gateName, spec, precheckBinding);

        long startedAt = System.currentTimeMillis();
        WitnessResult rawResult;
        try {
            rawResult = runner.run(request);
            if (rawResult == null) {
                rawResult = WitnessResult.builder()
                        .exitCode(1)
                        .passed(false)
                        .summary("witness runner returned null result")
                        .build();
            }
        } catch (Exception error) {
            rawResult = WitnessResult.builder()
                    .exitCode(1)
                    .passed(false)
                    .output(error.getMessage())
                    .summary("witness runner threw: " + error.getMessage())
                    .build();
        }
        long elapsed = rawResult.getDurationMillis() >= 0L
                ? rawResult.getDurationMillis() : Math.max(0L, System.currentTimeMillis() - startedAt);
        final WitnessResult result = rawResult;
        final long durationMillis = elapsed;

        return HarnessSupport.write(store, new HarnessSupport.StateCommand<GateRunRecord>() {
            @Override
            public GateRunRecord apply(HarnessState state) {
                String taskId = HarnessSupport.trimToNull(spec.getTaskId());
                String executionId = HarnessSupport.trimToNull(spec.getExecutionId());
                String explicitSubmissionId = HarnessSupport.trimToNull(spec.getSubmissionId());
                String submissionId = explicitSubmissionId;
                SubmissionRecord submission = null;
                ExecutionRecord execution = null;
                TaskRecord task = null;
                String scopeKey = null;
                if (submissionId == null) {
                    submission = WitnessGatePolicy.resolveCurrentSubmission(state, taskId, executionId);
                    if (submission != null) {
                        submissionId = submission.getSubmissionId();
                    }
                }
                if (submissionId != null) {
                    if (submission == null) {
                        submission = state.getSubmissions().get(submissionId);
                    }
                    if (submission == null) {
                        throw new HarnessValidationException("submission not found: " + submissionId);
                    }
                    if (explicitSubmissionId != null) {
                        TaskRecord submissionTask = state.getTasks().get(submission.getTaskId());
                        SubmissionRecord currentSub = submissionTask == null
                                || submissionTask.getSubmissionId() == null ? null
                                : state.getSubmissions().get(submissionTask.getSubmissionId());
                        VersionedGovernanceSupport.assertCurrentSubmission(
                                submissionTask, submission, currentSub, null, spec.getSubmissionDigest());
                    }
                    if (taskId == null) taskId = submission.getTaskId();
                    if (executionId == null) executionId = submission.getExecutionId();
                }
                if (executionId != null) {
                    execution = HarnessSupport.requireExecution(state, executionId);
                    if (taskId == null) taskId = execution.getTaskId();
                    scopeKey = execution.getScopeKey();
                }
                if (taskId != null) {
                    task = HarnessSupport.requireTask(state, taskId);
                    HarnessSupport.assertCompatibleScope(scopeKey, task.getScopeKey(),
                            "witness task and execution scopes must match");
                    if (scopeKey == null) scopeKey = task.getScopeKey();
                }
                WitnessGatePolicy.assertIndependentWitness(state, submission, execution, effectiveActor);
                WitnessGatePolicy.assertExecutionMatchesSubmission(submission, executionId);
                String submissionDigest = WitnessGatePolicy.resolveSubmissionDigest(submission, spec.getSubmissionDigest());
                String contractDigest = WitnessGatePolicy.resolveContractDigest(task, spec.getContractDigest());
                String specDigest = HarnessSupport.trimToNull(spec.getSpecDigest());
                List<String> coveredModules = WitnessGatePolicy.normalizeModules(spec.getCoveredModules());
                String digest = WitnessGatePolicy.computeDigest(gateName, spec, result, submissionDigest,
                        contractDigest, specDigest, spec.getCoverageScope(), coveredModules);

                long now = HarnessSupport.now();
                String gateRunId = HarnessSupport.valueOrGenerated(spec.getGateRunId(), "gaterun_");
                String evidenceId = "evidence_" + gateRunId;
                String summary = HarnessSupport.trimToNull(result.getSummary());
                if (summary == null) {
                    summary = "Witness gate '" + gateName + "' " + (result.isPassed() ? "PASSED" : "FAILED")
                            + " (exitCode=" + result.getExitCode() + ", digest=" + digest + ")";
                }

                EvidenceRecord evidence = EvidenceRecord.builder()
                        .evidenceId(evidenceId)
                        .scopeKey(scopeKey)
                        .taskId(taskId)
                        .executionId(executionId)
                        .kind("witness-gate-run")
                        .location(HarnessSupport.trimToNull(result.getLocation()) != null
                                ? result.getLocation() : spec.getCommand())
                        .summary(summary)
                        .contentRef(gateRunId)
                        .createdAtEpochMs(now)
                        .provenance(HarnessSupport.provenance(effectiveActor, defaultActor,
                                executionId, null, "witness", gateRunId))
                        .build();
                state.getEvidence().put(evidenceId, evidence);

                GateRunRecord gateRun = GateRunRecord.builder()
                        .gateRunId(gateRunId)
                        .scopeKey(scopeKey)
                        .taskId(taskId)
                        .executionId(executionId)
                        .submissionId(submissionId)
                        .submissionDigest(submissionDigest)
                        .contractDigest(contractDigest)
                        .specDigest(specDigest)
                        .coverageScope(spec.getCoverageScope())
                        .coveredModules(coveredModules)
                        .gateName(gateName)
                        .command(spec.getCommand())
                        .exitCode(result.getExitCode())
                        .passed(result.isPassed())
                        .digest(digest)
                        .durationMillis(durationMillis)
                        .evidenceId(evidenceId)
                        .summary(summary)
                        .witnessActor(HarnessSupport.copyActor(effectiveActor))
                        .createdAtEpochMs(now)
                        .build();
                state.getGateRuns().put(gateRunId, gateRun);

                String gateId = HarnessSupport.valueOrGenerated(null, "gate_");
                state.getGates().put(gateId, GateRecord.builder()
                        .gateId(gateId)
                        .taskId(taskId)
                        .executionId(executionId)
                        .submissionId(submissionId)
                        .name(gateName)
                        .status(result.isPassed() ? GateStatus.PASS : GateStatus.FAIL)
                        .reason(summary)
                        .evaluatedAtEpochMs(now)
                        .build());

                eventJournal.addEvent(state, "evidence.recorded", evidenceId, effectiveActor,
                        HarnessSupport.mapOf("taskId", taskId, "executionId", executionId,
                                "kind", "witness-gate-run", "gateRunId", gateRunId));
                eventJournal.addEvent(state, "gate.recorded", gateId, effectiveActor,
                        HarnessSupport.mapOf("taskId", taskId, "executionId", executionId,
                                "submissionId", submissionId, "name", gateName,
                                "status", result.isPassed() ? GateStatus.PASS.name() : GateStatus.FAIL.name()));
                eventJournal.addEvent(state, "witness.gate_run", gateRunId, effectiveActor,
                        HarnessSupport.mapOf("gateName", gateName, "exitCode", result.getExitCode(),
                                "passed", result.isPassed(), "digest", digest,
                                "durationMillis", durationMillis, "evidenceId", evidenceId));
                return gateRun.copy();
            }
        });
    }

    public List<GateRunRecord> listGateRuns(String taskId) {
        String key = HarnessSupport.trimToNull(taskId);
        HarnessIncrementalStore inc = HarnessIncrementalAccess.of(store);
        List<HarnessEntityRecord> rows = key != null
                ? inc.listEntitiesByTask(HarnessEntityIndex.TYPE_GATE_RUN, key)
                : inc.listEntitiesByType(HarnessEntityIndex.TYPE_GATE_RUN, null, null);
        List<GateRunRecord> result = new ArrayList<GateRunRecord>();
        for (HarnessEntityRecord row : rows) {
            GateRunRecord run = row == null ? null : row.decode(GateRunRecord.class);
            if (run != null && (key == null || key.equals(run.getTaskId()))) {
                result.add(run.copy());
            }
        }
        Collections.sort(result, Comparator.comparingLong(GateRunRecord::getCreatedAtEpochMs));
        return result;
    }

    public List<GateRunRecord> listGateRunsForExecution(String executionId) {
        String key = HarnessSupport.requireText(executionId, "execution id");
        List<HarnessEntityRecord> rows = HarnessIncrementalAccess.of(store)
                .listEntitiesByExecution(HarnessEntityIndex.TYPE_GATE_RUN, key);
        List<GateRunRecord> result = new ArrayList<GateRunRecord>();
        for (HarnessEntityRecord row : rows) {
            GateRunRecord run = row == null ? null : row.decode(GateRunRecord.class);
            if (run != null && key.equals(run.getExecutionId())) {
                result.add(run.copy());
            }
        }
        return result;
    }

    void validateCompletionGovernance(HarnessIncrementalStore.ReadContext ctx,
                                      TaskRecord task,
                                      SubmissionRecord submission) {
        String submissionId = submission.getSubmissionId();
        boolean hasExecReview = hasExecutionReviews(ctx, submissionId);
        boolean hasConsents = hasConsents(ctx, submissionId);
        boolean consentMode = FrozenTaskContract.effectiveRequiresContentPinnedConsent(contract, task, submission)
                || hasExecReview || hasConsents;

        if (consentMode) {
            if (hasExecReview) {
                ExecutionReviewRecord latestExecReview = latestExecutionReviewForSubmission(ctx, submissionId);
                if (latestExecReview == null || !ReviewVerdict.APPROVED.equals(latestExecReview.getVerdict())) {
                    throw new HarnessConflictException(ERROR_GATE_UNSATISFIED,
                            "latest ExecutionReview verdict must be APPROVED before completion (got "
                                    + (latestExecReview == null ? "null" : latestExecReview.getVerdict()) + ")");
                }
            } else {
                ReviewRecord latestLegacy = latestLegacyReviewForSubmission(ctx, submissionId);
                if (latestLegacy != null && !ReviewVerdict.APPROVED.equals(latestLegacy.getVerdict())) {
                    throw new HarnessConflictException(ERROR_GATE_UNSATISFIED,
                            "latest review verdict must be APPROVED before completion (got "
                                    + latestLegacy.getVerdict() + ")");
                }
                if (FrozenTaskContract.effectiveRequiresApprovedReview(contract, task, submission)
                        && (latestLegacy == null || !ReviewVerdict.APPROVED.equals(latestLegacy.getVerdict()))) {
                    throw new HarnessValidationException(ERROR_GATE_UNSATISFIED,
                            "an approved review is required before completion");
                }
            }
            ContentPinnedConsentRecord consent = latestConsentForSubmission(ctx, submissionId);
            if (consent == null) {
                throw new HarnessValidationException(ERROR_GATE_UNSATISFIED,
                        "ContentPinnedConsent signed by a human/owner principal is required before completion");
            }
            if (!consent.isApproved()) {
                throw new HarnessConflictException(ERROR_GATE_UNSATISFIED,
                        "latest ContentPinnedConsent rejected the submission");
            }
            String actualDigest = ensureSubmissionDigest(submission);
            if (!HarnessSupport.safeEquals(actualDigest, consent.getSubmissionDigest())) {
                throw new HarnessConflictException(ERROR_GATE_UNSATISFIED,
                        "ContentPinnedConsent submissionDigest does not match current submission: expected "
                                + actualDigest + " but consent pinned " + consent.getSubmissionDigest());
            }
            List<String> uncovered = findUncoveredFindings(ctx, submissionId, consent.getDispositions());
            if (!uncovered.isEmpty()) {
                throw new HarnessConflictException(ERROR_GATE_UNSATISFIED,
                        "ContentPinnedConsent dispositions do not cover all review findings: " + uncovered);
            }
        } else {
            ReviewRecord latestLegacy = latestLegacyReviewForSubmission(ctx, submissionId);
            if (latestLegacy != null && !ReviewVerdict.APPROVED.equals(latestLegacy.getVerdict())) {
                throw new HarnessConflictException(ERROR_GATE_UNSATISFIED,
                        "latest review verdict must be APPROVED before completion (got "
                                + latestLegacy.getVerdict() + ")");
            }
            if (FrozenTaskContract.effectiveRequiresApprovedReview(contract, task, submission)
                    && (latestLegacy == null || !ReviewVerdict.APPROVED.equals(latestLegacy.getVerdict()))) {
                throw new HarnessValidationException(ERROR_GATE_UNSATISFIED,
                        "an approved review is required before completion");
            }
        }

        Set<String> requiredWitnesses = FrozenTaskContract.effectiveRequiredWitnessGates(contract, task, submission);
        if (requiredWitnesses != null && !requiredWitnesses.isEmpty()) {
            for (String gateName : requiredWitnesses) {
                String normalizedGate = HarnessSupport.trimToNull(gateName);
                if (normalizedGate == null) {
                    continue;
                }
                GateRunRecord latest = latestGateRun(ctx, task.getTaskId(),
                        submission.getExecutionId(), submissionId, normalizedGate,
                        contract.allowLegacyGateRunFallback());
                WitnessGatePolicy.validateRequiredWitnessRun(contract, task, submission, normalizedGate, latest,
                        latest != null && latest.getEvidenceId() != null
                                && ctx.entityExists(HarnessEntityIndex.TYPE_EVIDENCE, latest.getEvidenceId()),
                        contract.allowLegacyGateRunFallback());
            }
        }
    }

    /**
     * Validates review vs content-pinned consent separation and required witness gate runs
     * before task completion. Preserves legacy 1.x reviewSubmission flow when neither
     * ExecutionReview nor ContentPinnedConsent is used and contract does not require consent.
     */
    public void validateCompletionGovernance(HarnessState state,
                                             TaskRecord task,
                                             SubmissionRecord submission) {
        String submissionId = submission.getSubmissionId();
        boolean hasExecReview = hasExecutionReviews(state, submissionId);
        boolean hasConsents = hasConsents(state, submissionId);
        boolean consentMode = FrozenTaskContract.effectiveRequiresContentPinnedConsent(contract, task, submission)
                || hasExecReview || hasConsents;

        if (consentMode) {
            if (hasExecReview) {
                ExecutionReviewRecord latestExecReview = latestExecutionReviewForSubmission(state, submissionId);
                if (latestExecReview == null || !ReviewVerdict.APPROVED.equals(latestExecReview.getVerdict())) {
                    throw new HarnessConflictException(ERROR_GATE_UNSATISFIED,
                            "latest ExecutionReview verdict must be APPROVED before completion (got "
                                    + (latestExecReview == null ? "null" : latestExecReview.getVerdict()) + ")");
                }
            } else {
                ReviewRecord latestLegacy = latestLegacyReviewForSubmission(state, submissionId);
                if (latestLegacy != null && !ReviewVerdict.APPROVED.equals(latestLegacy.getVerdict())) {
                    throw new HarnessConflictException(ERROR_GATE_UNSATISFIED,
                            "latest review verdict must be APPROVED before completion (got "
                                    + latestLegacy.getVerdict() + ")");
                }
                if (FrozenTaskContract.effectiveRequiresApprovedReview(contract, task, submission)
                        && (latestLegacy == null || !ReviewVerdict.APPROVED.equals(latestLegacy.getVerdict()))) {
                    throw new HarnessValidationException(ERROR_GATE_UNSATISFIED,
                            "an approved review is required before completion");
                }
            }
            ContentPinnedConsentRecord consent = latestConsentForSubmission(state, submissionId);
            if (consent == null) {
                throw new HarnessValidationException(ERROR_GATE_UNSATISFIED,
                        "ContentPinnedConsent signed by a human/owner principal is required before completion");
            }
            if (!consent.isApproved()) {
                throw new HarnessConflictException(ERROR_GATE_UNSATISFIED,
                        "latest ContentPinnedConsent rejected the submission");
            }
            String actualDigest = ensureSubmissionDigest(submission);
            if (!HarnessSupport.safeEquals(actualDigest, consent.getSubmissionDigest())) {
                throw new HarnessConflictException(ERROR_GATE_UNSATISFIED,
                        "ContentPinnedConsent submissionDigest does not match current submission: expected "
                                + actualDigest + " but consent pinned " + consent.getSubmissionDigest());
            }
            List<String> uncovered = findUncoveredFindings(state, submissionId, consent.getDispositions());
            if (!uncovered.isEmpty()) {
                throw new HarnessConflictException(ERROR_GATE_UNSATISFIED,
                        "ContentPinnedConsent dispositions do not cover all review findings: " + uncovered);
            }
        } else {
            ReviewRecord latestLegacy = latestLegacyReviewForSubmission(state, submissionId);
            if (latestLegacy != null && !ReviewVerdict.APPROVED.equals(latestLegacy.getVerdict())) {
                throw new HarnessConflictException(ERROR_GATE_UNSATISFIED,
                        "latest review verdict must be APPROVED before completion (got "
                                + latestLegacy.getVerdict() + ")");
            }
            if (FrozenTaskContract.effectiveRequiresApprovedReview(contract, task, submission)
                    && (latestLegacy == null || !ReviewVerdict.APPROVED.equals(latestLegacy.getVerdict()))) {
                throw new HarnessValidationException(ERROR_GATE_UNSATISFIED,
                        "an approved review is required before completion");
            }
        }

        Set<String> requiredWitnesses = FrozenTaskContract.effectiveRequiredWitnessGates(contract, task, submission);
        if (requiredWitnesses != null && !requiredWitnesses.isEmpty()) {
            for (String gateName : requiredWitnesses) {
                String normalizedGate = HarnessSupport.trimToNull(gateName);
                if (normalizedGate == null) {
                    continue;
                }
                GateRunRecord latest = latestGateRun(state, task.getTaskId(),
                        submission.getExecutionId(), submissionId, normalizedGate,
                        contract.allowLegacyGateRunFallback());
                WitnessGatePolicy.validateRequiredWitnessRun(contract, task, submission, normalizedGate, latest,
                        latest != null && latest.getEvidenceId() != null
                                && state.getEvidence().get(latest.getEvidenceId()) != null,
                        contract.allowLegacyGateRunFallback());
            }
        }
    }

    public static List<String> findUncoveredFindings(HarnessState state,
                                                     String submissionId,
                                                     List<FindingDisposition> dispositions) {
        Map<String, FindingDisposition> dispositionMap = new LinkedHashMap<String, FindingDisposition>();
        if (dispositions != null) {
            for (FindingDisposition d : dispositions) {
                if (d != null && HarnessSupport.trimToNull(d.getFindingId()) != null) {
                    dispositionMap.put(d.getFindingId().trim(), d);
                }
            }
        }
        Set<String> requiredFindingIds = new LinkedHashSet<String>();
        if (state != null && state.getExecutionReviews() != null) {
            for (ExecutionReviewRecord review : state.getExecutionReviews().values()) {
                if (review == null || !HarnessSupport.safeEquals(submissionId, review.getSubmissionId())
                        || review.getFindings() == null) {
                    continue;
                }
                for (ReviewFinding finding : review.getFindings()) {
                    if (finding != null && HarnessSupport.trimToNull(finding.getFindingId()) != null) {
                        requiredFindingIds.add(finding.getFindingId().trim());
                    }
                }
            }
        }
        List<String> uncovered = new ArrayList<String>();
        for (String findingId : requiredFindingIds) {
            FindingDisposition disposition = dispositionMap.get(findingId);
            if (disposition == null || !disposition.isResolvedDisposition()) {
                uncovered.add(findingId);
            }
        }
        return uncovered;
    }

    public static boolean hasExecutionReviews(HarnessIncrementalStore.ReadContext ctx, String submissionId) {
        if (ctx == null || submissionId == null) {
            return false;
        }
        for (HarnessEntityRecord row : ctx.listEntitiesByRef(
                HarnessEntityIndex.TYPE_EXECUTION_REVIEW, submissionId)) {
            ExecutionReviewRecord review = row == null ? null : row.decode(ExecutionReviewRecord.class);
            if (review != null && HarnessSupport.safeEquals(submissionId, review.getSubmissionId())) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasConsents(HarnessIncrementalStore.ReadContext ctx, String submissionId) {
        if (ctx == null || submissionId == null) {
            return false;
        }
        for (HarnessEntityRecord row : ctx.listEntitiesByRef(HarnessEntityIndex.TYPE_CONSENT, submissionId)) {
            ContentPinnedConsentRecord consent = row == null ? null : row.decode(ContentPinnedConsentRecord.class);
            if (consent != null && HarnessSupport.safeEquals(submissionId, consent.getSubmissionId())) {
                return true;
            }
        }
        return false;
    }

    public static ContentPinnedConsentRecord latestConsentForSubmission(HarnessIncrementalStore.ReadContext ctx,
                                                                        String submissionId) {
        if (ctx == null || submissionId == null) {
            return null;
        }
        ContentPinnedConsentRecord latest = null;
        for (HarnessEntityRecord row : ctx.listEntitiesByRef(HarnessEntityIndex.TYPE_CONSENT, submissionId)) {
            ContentPinnedConsentRecord candidate = row == null ? null : row.decode(ContentPinnedConsentRecord.class);
            if (candidate == null || !HarnessSupport.safeEquals(submissionId, candidate.getSubmissionId())) {
                continue;
            }
            if (latest == null || candidate.getConsentedAtEpochMs() >= latest.getConsentedAtEpochMs()) {
                latest = candidate;
            }
        }
        return latest;
    }

    public static List<String> findUncoveredFindings(HarnessIncrementalStore.ReadContext ctx,
                                                     String submissionId,
                                                     List<FindingDisposition> dispositions) {
        Map<String, FindingDisposition> dispositionMap = new LinkedHashMap<String, FindingDisposition>();
        if (dispositions != null) {
            for (FindingDisposition d : dispositions) {
                if (d != null && HarnessSupport.trimToNull(d.getFindingId()) != null) {
                    dispositionMap.put(d.getFindingId().trim(), d);
                }
            }
        }
        Set<String> requiredFindingIds = new LinkedHashSet<String>();
        if (ctx != null && submissionId != null) {
            for (HarnessEntityRecord row : ctx.listEntitiesByRef(
                    HarnessEntityIndex.TYPE_EXECUTION_REVIEW, submissionId)) {
                ExecutionReviewRecord review = row == null ? null : row.decode(ExecutionReviewRecord.class);
                if (review == null || !HarnessSupport.safeEquals(submissionId, review.getSubmissionId())
                        || review.getFindings() == null) {
                    continue;
                }
                for (ReviewFinding finding : review.getFindings()) {
                    if (finding != null && HarnessSupport.trimToNull(finding.getFindingId()) != null) {
                        requiredFindingIds.add(finding.getFindingId().trim());
                    }
                }
            }
        }
        List<String> uncovered = new ArrayList<String>();
        for (String findingId : requiredFindingIds) {
            FindingDisposition disposition = dispositionMap.get(findingId);
            if (disposition == null || !disposition.isResolvedDisposition()) {
                uncovered.add(findingId);
            }
        }
        return uncovered;
    }

    public static ExecutionReviewRecord latestExecutionReviewForSubmission(HarnessIncrementalStore.ReadContext ctx,
                                                                           String submissionId) {
        if (ctx == null || submissionId == null) {
            return null;
        }
        ExecutionReviewRecord latest = null;
        for (HarnessEntityRecord row : ctx.listEntitiesByRef(
                HarnessEntityIndex.TYPE_EXECUTION_REVIEW, submissionId)) {
            ExecutionReviewRecord candidate = row == null ? null : row.decode(ExecutionReviewRecord.class);
            if (candidate == null || !HarnessSupport.safeEquals(submissionId, candidate.getSubmissionId())) {
                continue;
            }
            if (latest == null || candidate.getCreatedAtEpochMs() >= latest.getCreatedAtEpochMs()) {
                latest = candidate;
            }
        }
        return latest;
    }

    public static ReviewRecord latestLegacyReviewForSubmission(HarnessIncrementalStore.ReadContext ctx,
                                                               String submissionId) {
        if (ctx == null || submissionId == null) {
            return null;
        }
        ReviewRecord latest = null;
        for (HarnessEntityRecord row : ctx.listEntitiesByRef(HarnessEntityIndex.TYPE_REVIEW, submissionId)) {
            ReviewRecord review = row == null ? null : row.decode(ReviewRecord.class);
            if (review == null || !HarnessSupport.safeEquals(submissionId, review.getSubmissionId())) {
                continue;
            }
            if (latest == null || review.getCreatedAtEpochMs() >= latest.getCreatedAtEpochMs()) {
                latest = review;
            }
        }
        return latest;
    }

    public static boolean hasApprovedLegacyReview(HarnessIncrementalStore.ReadContext ctx, String submissionId) {
        ReviewRecord latest = latestLegacyReviewForSubmission(ctx, submissionId);
        return latest != null && ReviewVerdict.APPROVED.equals(latest.getVerdict());
    }

    public static GateRunRecord latestGateRun(HarnessIncrementalStore.ReadContext ctx,
                                              String taskId,
                                              String executionId,
                                              String submissionId,
                                              String gateName) {
        return latestGateRun(ctx, taskId, executionId, submissionId, gateName, false);
    }

    public static GateRunRecord latestGateRun(HarnessIncrementalStore.ReadContext ctx,
                                              String taskId,
                                              String executionId,
                                              String submissionId,
                                              String gateName,
                                              boolean allowLegacyFallback) {
        if (ctx == null || gateName == null) {
            return null;
        }
        List<HarnessEntityRecord> candidates = new ArrayList<HarnessEntityRecord>();
        if (taskId != null) {
            candidates.addAll(ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_GATE_RUN, taskId));
        } else if (executionId != null) {
            candidates.addAll(ctx.listEntitiesByExecution(HarnessEntityIndex.TYPE_GATE_RUN, executionId));
        } else if (submissionId != null) {
            candidates.addAll(ctx.listEntitiesByRef(HarnessEntityIndex.TYPE_GATE_RUN, submissionId));
        }
        List<GateRunRecord> decoded = new ArrayList<GateRunRecord>();
        for (HarnessEntityRecord row : candidates) {
            GateRunRecord run = row == null ? null : row.decode(GateRunRecord.class);
            if (run != null) {
                decoded.add(run);
            }
        }
        return WitnessGatePolicy.selectLatest(decoded, taskId, executionId, submissionId, gateName,
                allowLegacyFallback);
    }

    public static boolean hasExecutionReviews(HarnessState state, String submissionId) {
        if (state == null || state.getExecutionReviews() == null) {
            return false;
        }
        for (ExecutionReviewRecord review : state.getExecutionReviews().values()) {
            if (review != null && HarnessSupport.safeEquals(submissionId, review.getSubmissionId())) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasConsents(HarnessState state, String submissionId) {
        if (state == null || state.getConsents() == null) {
            return false;
        }
        for (ContentPinnedConsentRecord consent : state.getConsents().values()) {
            if (consent != null && HarnessSupport.safeEquals(submissionId, consent.getSubmissionId())) {
                return true;
            }
        }
        return false;
    }

    public static ContentPinnedConsentRecord latestConsentForSubmission(HarnessState state, String submissionId) {
        if (state == null || state.getConsents() == null) {
            return null;
        }
        ContentPinnedConsentRecord latest = null;
        for (ContentPinnedConsentRecord candidate : state.getConsents().values()) {
            if (candidate == null || !HarnessSupport.safeEquals(submissionId, candidate.getSubmissionId())) {
                continue;
            }
            if (latest == null || candidate.getConsentedAtEpochMs() >= latest.getConsentedAtEpochMs()) {
                latest = candidate;
            }
        }
        return latest;
    }

    public static ExecutionReviewRecord latestExecutionReviewForSubmission(HarnessState state, String submissionId) {
        if (state == null || state.getExecutionReviews() == null || submissionId == null) {
            return null;
        }
        ExecutionReviewRecord latest = null;
        for (ExecutionReviewRecord candidate : state.getExecutionReviews().values()) {
            if (candidate == null || !HarnessSupport.safeEquals(submissionId, candidate.getSubmissionId())) {
                continue;
            }
            if (latest == null || candidate.getCreatedAtEpochMs() >= latest.getCreatedAtEpochMs()) {
                latest = candidate;
            }
        }
        return latest;
    }

    public static ReviewRecord latestLegacyReviewForSubmission(HarnessState state, String submissionId) {
        if (state == null || state.getReviews() == null || submissionId == null) {
            return null;
        }
        ReviewRecord latest = null;
        for (ReviewRecord review : state.getReviews().values()) {
            if (review == null || !HarnessSupport.safeEquals(submissionId, review.getSubmissionId())) {
                continue;
            }
            if (latest == null || review.getCreatedAtEpochMs() >= latest.getCreatedAtEpochMs()) {
                latest = review;
            }
        }
        return latest;
    }

    public static boolean hasApprovedLegacyReview(HarnessState state, String submissionId) {
        ReviewRecord latest = latestLegacyReviewForSubmission(state, submissionId);
        return latest != null && ReviewVerdict.APPROVED.equals(latest.getVerdict());
    }

    public static GateRunRecord latestGateRun(HarnessState state,
                                              String taskId,
                                              String executionId,
                                              String submissionId,
                                              String gateName) {
        return latestGateRun(state, taskId, executionId, submissionId, gateName, false);
    }

    public static GateRunRecord latestGateRun(HarnessState state,
                                              String taskId,
                                              String executionId,
                                              String submissionId,
                                              String gateName,
                                              boolean allowLegacyFallback) {
        if (state == null || state.getGateRuns() == null) {
            return null;
        }
        return WitnessGatePolicy.selectLatest(state.getGateRuns().values(),
                taskId, executionId, submissionId, gateName, allowLegacyFallback);
    }

    private static String ensureSubmissionDigest(SubmissionRecord submission) {
        String computed = HarnessDigests.computeSubmissionDigest(submission);
        submission.setSubmissionDigest(computed);
        return computed;
    }

    private static List<ReviewFinding> normalizeFindings(List<ReviewFinding> raw) {
        List<ReviewFinding> result = new ArrayList<ReviewFinding>();
        if (raw == null) {
            return result;
        }
        int idx = 1;
        for (ReviewFinding item : raw) {
            if (item == null) {
                continue;
            }
            String findingId = HarnessSupport.trimToNull(item.getFindingId());
            if (findingId == null) {
                findingId = "finding-" + idx;
            }
            idx++;
            result.add(item.toBuilder()
                    .findingId(findingId)
                    .severity(item.getSeverity() == null ? ReviewFinding.Severity.WARN : item.getSeverity())
                    .build());
        }
        return result;
    }

    private static List<FindingDisposition> normalizeDispositions(List<FindingDisposition> raw) {
        List<FindingDisposition> result = new ArrayList<FindingDisposition>();
        if (raw == null) {
            return result;
        }
        for (FindingDisposition item : raw) {
            if (item == null || HarnessSupport.trimToNull(item.getFindingId()) == null) {
                continue;
            }
            result.add(item.toBuilder()
                    .findingId(item.getFindingId().trim())
                    .status(item.getStatus() == null ? FindingDisposition.Status.RESOLVED : item.getStatus())
                    .build());
        }
        return result;
    }
}
