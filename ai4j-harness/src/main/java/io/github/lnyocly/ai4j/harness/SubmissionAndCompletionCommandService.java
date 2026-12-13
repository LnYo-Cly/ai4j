package io.github.lnyocly.ai4j.harness;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Cohesive command delegate for acceptance recording/binding, versioned task
 * submissions, legacy reviews, and governed task completion with
 * {@link FrozenTaskContract} enforcement.
 */
final class SubmissionAndCompletionCommandService {

    private final HarnessStore store;
    private final HarnessIncrementalStore incrementalStore;
    private final HarnessContract contract;
    private final HarnessEventJournal eventJournal;
    private final HarnessProjectionEngine projectionEngine;
    private final HarnessLeaseCoordinator leaseCoordinator;
    private final GovernanceReviewService governanceReviewService;
    private final DecisionAndFactCommandService decisionAndFactService;
    private final HarnessActor defaultActor;

    SubmissionAndCompletionCommandService(HarnessStore store,
                                          HarnessIncrementalStore incrementalStore,
                                          HarnessContract contract,
                                          HarnessEventJournal eventJournal,
                                          HarnessProjectionEngine projectionEngine,
                                          HarnessLeaseCoordinator leaseCoordinator,
                                          GovernanceReviewService governanceReviewService,
                                          DecisionAndFactCommandService decisionAndFactService,
                                          HarnessActor defaultActor) {
        this.store = store;
        this.incrementalStore = incrementalStore;
        this.contract = contract;
        this.eventJournal = eventJournal;
        this.projectionEngine = projectionEngine;
        this.leaseCoordinator = leaseCoordinator;
        this.governanceReviewService = governanceReviewService;
        this.decisionAndFactService = decisionAndFactService;
        this.defaultActor = defaultActor;
    }

    AcceptanceRecord recordAcceptance(final AcceptanceRecord record, HarnessActor actor) {
        if (record == null || record.getAcceptanceId() == null || record.getExecutionId() == null
                || record.getCheckId() == null || record.getStatus() == null) {
            throw new HarnessValidationException("acceptance record requires id, execution, check and status");
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return incrementalStore.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<AcceptanceRecord>() {
                    @Override
                    public AcceptanceRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        ExecutionRecord execution = ctx.getEntityAs(
                                HarnessEntityIndex.TYPE_EXECUTION, record.getExecutionId(), ExecutionRecord.class);
                        if (execution == null) {
                            throw new HarnessValidationException(
                                    "acceptance execution not found: " + record.getExecutionId());
                        }
                        if (record.getTaskId() != null
                                && !HarnessSupport.safeEquals(record.getTaskId(), execution.getTaskId())) {
                            throw new HarnessConflictException("acceptance task does not match execution");
                        }
                        if (record.getSubmissionId() != null) {
                            SubmissionRecord submission = ctx.getEntityAs(HarnessEntityIndex.TYPE_SUBMISSION,
                                    record.getSubmissionId(), SubmissionRecord.class);
                            if (submission == null) {
                                throw new HarnessValidationException(
                                        "acceptance submission not found: " + record.getSubmissionId());
                            }
                            if (!HarnessSupport.safeEquals(submission.getExecutionId(), record.getExecutionId())
                                    || !HarnessSupport.safeEquals(submission.getTaskId(), execution.getTaskId())) {
                                throw new HarnessConflictException("acceptance submission does not match execution");
                            }
                        }
                        AcceptanceRecord stored = record.copy();
                        stored.setTaskId(execution.getTaskId());
                        stored.setEvaluatedAtEpochMs(stored.getEvaluatedAtEpochMs() == 0
                                ? HarnessSupport.now() : stored.getEvaluatedAtEpochMs());
                        HarnessEntityRecord entity = HarnessEntityIndex.fromAcceptance(
                                ctx.getTenantId(), ctx.getHarnessId(), stored);
                        ctx.upsertEntity(entity);
                        ctx.appendEvent("acceptance.recorded", HarnessEntityIndex.TYPE_ACCEPTANCE,
                                stored.getAcceptanceId(), 1L,
                                HarnessSupport.actorKey(effectiveActor, defaultActor),
                                HarnessSupport.mapOf("executionId", stored.getExecutionId(),
                                        "submissionId", stored.getSubmissionId(),
                                        "status", stored.getStatus().name()),
                                entity.getPayloadJson(), null);
                        return stored.copy();
                    }
                });
    }

    AcceptanceRecord bindAcceptanceToSubmission(final String acceptanceId, final String submissionId) {
        final AcceptanceRecord[] resolved = incrementalStore.inReadTransaction(ctx -> {
            AcceptanceRecord source = ctx.getEntityAs(
                    HarnessEntityIndex.TYPE_ACCEPTANCE, acceptanceId, AcceptanceRecord.class);
            if (source == null) {
                throw new HarnessValidationException("acceptance not found: " + acceptanceId);
            }
            if (source.getStatus() != HarnessAcceptanceStatus.PASS) {
                throw new HarnessConflictException("only a PASS acceptance can be bound to a submission");
            }
            SubmissionRecord submission = ctx.getEntityAs(
                    HarnessEntityIndex.TYPE_SUBMISSION, submissionId, SubmissionRecord.class);
            if (submission == null) {
                throw new HarnessValidationException("submission not found: " + submissionId);
            }
            if (!HarnessSupport.safeEquals(source.getTaskId(), submission.getTaskId())
                    || !HarnessSupport.safeEquals(source.getExecutionId(), submission.getExecutionId())) {
                throw new HarnessConflictException("acceptance and submission lineage must match");
            }
            for (HarnessEntityRecord row : ctx.listEntitiesByRef(HarnessEntityIndex.TYPE_ACCEPTANCE, submissionId)) {
                AcceptanceRecord existing = row == null ? null : row.decode(AcceptanceRecord.class);
                if (existing != null && HarnessSupport.safeEquals(existing.getSubmissionId(), submissionId)
                        && HarnessSupport.safeEquals(existing.getCheckId(), source.getCheckId())
                        && HarnessSupport.safeEquals(existing.getSummary(), source.getSummary())) {
                    return new AcceptanceRecord[]{source, existing.copy()};
                }
            }
            return new AcceptanceRecord[]{source, null};
        });
        if (resolved[1] != null) {
            return resolved[1];
        }
        return recordAcceptance(resolved[0].toBuilder()
                .acceptanceId("acc_" + UUID.randomUUID().toString().replace("-", ""))
                .submissionId(submissionId).evaluatedAtEpochMs(HarnessSupport.now()).build(), defaultActor);
    }

    SubmissionRecord submitTaskWithAcceptances(String taskId,
                                               String executionId,
                                               List<String> acceptanceIds,
                                               HarnessSubmissionSpec spec,
                                               HarnessActor actor) {
        final String taskKey = HarnessSupport.requireText(taskId, "task id");
        final String executionKey = HarnessSupport.requireText(executionId, "execution id");
        if (acceptanceIds == null || acceptanceIds.isEmpty()) {
            throw new HarnessValidationException("acceptance ids are required");
        }
        final Set<String> uniqueAcceptanceIds = new LinkedHashSet<String>();
        final Set<String> evidenceIds = incrementalStore.inReadTransaction(ctx -> {
            List<EvidenceRecord> execEvidence = new ArrayList<EvidenceRecord>();
            for (HarnessEntityRecord row : ctx.listEntitiesByExecution(HarnessEntityIndex.TYPE_EVIDENCE, executionKey)) {
                EvidenceRecord ev = row == null ? null : row.decode(EvidenceRecord.class);
                if (ev != null) execEvidence.add(ev);
            }
            Set<String> matched = new LinkedHashSet<String>();
            for (String rawAcceptanceId : acceptanceIds) {
                String acceptanceId = HarnessSupport.requireText(rawAcceptanceId, "acceptance id");
                if (!uniqueAcceptanceIds.add(acceptanceId)) {
                    continue;
                }
                AcceptanceRecord acceptance = ctx.getEntityAs(
                        HarnessEntityIndex.TYPE_ACCEPTANCE, acceptanceId, AcceptanceRecord.class);
                if (acceptance == null || acceptance.getStatus() != HarnessAcceptanceStatus.PASS
                        || !taskKey.equals(acceptance.getTaskId()) || !executionKey.equals(acceptance.getExecutionId())) {
                    throw new HarnessConflictException("PASS acceptance does not belong to current task and execution: "
                            + acceptanceId);
                }
                boolean hasEvidence = false;
                for (EvidenceRecord evidence : execEvidence) {
                    if (executionKey.equals(evidence.getExecutionId())
                            && acceptanceId.equals(evidence.getContentRef())) {
                        matched.add(evidence.getEvidenceId());
                        hasEvidence = true;
                    }
                }
                if (!hasEvidence) {
                    throw new HarnessConflictException("PASS acceptance has no durable evidence: " + acceptanceId);
                }
            }
            return matched;
        });
        HarnessSubmissionSpec base = spec == null ? HarnessSubmissionSpec.builder().build() : spec;
        SubmissionRecord submission = submitTask(taskKey, executionKey, base.toBuilder()
                .evidenceIds(new ArrayList<String>(evidenceIds)).build(), actor);
        for (String acceptanceId : uniqueAcceptanceIds) {
            bindAcceptanceToSubmission(acceptanceId, submission.getSubmissionId());
        }
        return submission;
    }

    SubmissionRecord submitTask(String taskId,
                                final String executionId,
                                HarnessSubmissionSpec spec,
                                HarnessActor actor) {
        final String id = HarnessSupport.requireText(taskId, "task id");
        final HarnessSubmissionSpec requested = spec == null ? HarnessSubmissionSpec.builder().build() : spec;
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return incrementalStore.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<SubmissionRecord>() {
                    @Override
                    public SubmissionRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        HarnessEntityRecord taskRow = ctx.getEntity(HarnessEntityIndex.TYPE_TASK, id);
                        TaskRecord task = taskRow == null ? null : taskRow.decode(TaskRecord.class);
                        if (task == null) {
                            throw new HarnessValidationException("task not found: " + id);
                        }
                        if (TaskStatus.DONE.equals(task.getStatus()) || TaskStatus.CANCELLED.equals(task.getStatus())) {
                            throw new HarnessValidationException("cannot submit a terminal task: " + id);
                        }
                        String executionKey = HarnessSupport.trimToNull(executionId);
                        if (executionKey != null) {
                            ExecutionRecord execution = ctx.getEntityAs(
                                    HarnessEntityIndex.TYPE_EXECUTION, executionKey, ExecutionRecord.class);
                            if (execution == null) {
                                throw new HarnessValidationException("execution not found: " + executionKey);
                            }
                            if (!id.equals(execution.getTaskId())) {
                                throw new HarnessValidationException("execution does not belong to task: " + id);
                            }
                            assertCurrentTaskExecution(task, executionKey);
                            assertSubmitExecutionLeaseIncremental(ctx, execution, requested, effectiveActor);
                            HarnessSupport.assertSameScope(task.getScopeKey(), execution.getScopeKey(),
                                    "submission and execution scopes must match");
                            KnowledgeLedgerService.assertReadSetFresh(ctx, executionKey);
                        }
                        decisionAndFactService.resolveEvidenceReferenceScope(ctx, requested.getEvidenceIds(),
                                task.getScopeKey(), true,
                                "submission and evidence scopes must match");
                        String submissionId = HarnessSupport.valueOrGenerated(null, "submission_");
                        long now = HarnessSupport.now();
                        int maxVersion = 0;
                        String prevSubmissionId = HarnessSupport.trimToNull(task.getSubmissionId());
                        HarnessEntityRecord prevSubRow = null;
                        SubmissionRecord prevSubmission = null;
                        for (HarnessEntityRecord existingSubRow : ctx.listEntitiesByTask(
                                HarnessEntityIndex.TYPE_SUBMISSION, id)) {
                            SubmissionRecord existingSub = existingSubRow == null
                                    ? null : existingSubRow.decode(SubmissionRecord.class);
                            if (existingSub == null || !id.equals(existingSub.getTaskId())) {
                                continue;
                            }
                            int ver = existingSub.effectiveSubmissionVersion();
                            if (ver >= maxVersion) {
                                maxVersion = ver;
                                if (prevSubmissionId == null) {
                                    prevSubmissionId = existingSub.getSubmissionId();
                                }
                            }
                            if (existingSub.getSubmissionId().equals(prevSubmissionId)) {
                                prevSubRow = existingSubRow;
                                prevSubmission = existingSub;
                            }
                        }
                        if (prevSubmissionId != null && prevSubmission == null) {
                            prevSubRow = ctx.getEntity(HarnessEntityIndex.TYPE_SUBMISSION, prevSubmissionId);
                            prevSubmission = prevSubRow == null ? null : prevSubRow.decode(SubmissionRecord.class);
                        }
                        int nextVersion = maxVersion + 1;
                        SubmissionRecord submission = SubmissionRecord.builder()
                                .submissionId(submissionId)
                                .taskId(id)
                                .executionId(executionKey)
                                .submissionVersion(nextVersion)
                                .previousSubmissionId(prevSubmissionId)
                                .submitter(HarnessSupport.copyActor(effectiveActor))
                                .completionClaim(requested.getCompletionClaim())
                                .verificationNotes(requested.getVerificationNotes())
                                .commitSha(HarnessSupport.trimToNull(requested.getCommitSha()))
                                .treeHash(HarnessSupport.trimToNull(requested.getTreeHash()))
                                .diffDigest(HarnessSupport.trimToNull(requested.getDiffDigest()))
                                .diffText(requested.getDiffText())
                                .diffBlobId(HarnessSupport.trimToNull(requested.getDiffBlobId()))
                                .deliverables(HarnessSupport.copyList(requested.getDeliverables()))
                                .artifactIds(HarnessSupport.copyList(requested.getArtifactIds()))
                                .evidenceIds(HarnessSupport.copyList(requested.getEvidenceIds()))
                                .knownGaps(HarnessSupport.copyList(requested.getKnownGaps()))
                                .residualRisks(HarnessSupport.copyList(requested.getResidualRisks()))
                                .createdAtEpochMs(now)
                                .build();
                        submission.setSubmissionDigest(HarnessDigests.computeSubmissionDigest(submission));
                        HarnessEntityRecord subEntity = HarnessEntityIndex.fromSubmission(
                                ctx.getTenantId(), ctx.getHarnessId(), submission);
                        ctx.insertEntity(subEntity);
                        String actorKey = HarnessSupport.actorKey(effectiveActor, defaultActor);
                        if (prevSubmission != null && prevSubRow != null) {
                            prevSubmission.setSupersededBySubmissionId(submissionId);
                            HarnessEntityRecord updatedPrev = HarnessEntityIndex.fromSubmission(
                                    ctx.getTenantId(), ctx.getHarnessId(), prevSubmission);
                            updatedPrev.setEntityVersion(prevSubRow.getEntityVersion() + 1L);
                            ctx.updateEntityOptimistic(updatedPrev, prevSubRow.getEntityVersion());
                            ctx.appendEvent("submission.superseded", HarnessEntityIndex.TYPE_SUBMISSION,
                                    prevSubmission.getSubmissionId(), updatedPrev.getEntityVersion(), actorKey,
                                    HarnessSupport.mapOf("taskId", id, "supersededBySubmissionId", submissionId),
                                    updatedPrev.getPayloadJson(), null);
                        }
                        task.setSubmissionId(submissionId);
                        task.setStatus(TaskStatus.IN_REVIEW);
                        task.setUpdatedAtEpochMs(now);
                        task.setVersion(task.getVersion() + 1L);
                        HarnessEntityRecord updatedTask = HarnessEntityIndex.fromTask(
                                ctx.getTenantId(), ctx.getHarnessId(), task);
                        updatedTask.setEntityVersion(Math.max(task.getVersion(), taskRow.getEntityVersion() + 1L));
                        ctx.updateEntityOptimistic(updatedTask, taskRow.getEntityVersion());
                        ctx.appendEvent("submission.created", HarnessEntityIndex.TYPE_SUBMISSION, submissionId, 1L,
                                actorKey,
                                HarnessSupport.mapOf("taskId", id, "submissionVersion", Integer.valueOf(nextVersion),
                                        "previousSubmissionId", prevSubmissionId),
                                subEntity.getPayloadJson(), null);
                        ctx.appendEvent("task.submitted", HarnessEntityIndex.TYPE_TASK, id,
                                updatedTask.getEntityVersion(), actorKey,
                                HarnessSupport.mapOf("submissionId", submissionId, "executionId", executionKey,
                                        "submissionVersion", Integer.valueOf(nextVersion)),
                                updatedTask.getPayloadJson(), null);
                        return submission.copy();
                    }
                });
    }

    ReviewRecord reviewSubmission(String submissionId,
                                  final ReviewVerdict verdict,
                                  final String findings,
                                  final String rationale,
                                  HarnessActor actor) {
        final String id = HarnessSupport.requireText(submissionId, "submission id");
        if (verdict == null) {
            throw new HarnessValidationException("review verdict is required");
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return incrementalStore.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<ReviewRecord>() {
                    @Override
                    public ReviewRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        SubmissionRecord submission = ctx.getEntityAs(
                                HarnessEntityIndex.TYPE_SUBMISSION, id, SubmissionRecord.class);
                        if (submission == null) {
                            throw new HarnessValidationException("submission not found: " + id);
                        }
                        HarnessEntityRecord taskRow = ctx.getEntity(
                                HarnessEntityIndex.TYPE_TASK, submission.getTaskId());
                        TaskRecord task = taskRow == null ? null : taskRow.decode(TaskRecord.class);
                        if (task == null) {
                            throw new HarnessValidationException("task not found: " + submission.getTaskId());
                        }
                        if (!id.equals(task.getSubmissionId())) {
                            SubmissionRecord currentSub = task.getSubmissionId() == null ? null
                                    : ctx.getEntityAs(HarnessEntityIndex.TYPE_SUBMISSION, task.getSubmissionId(),
                                            SubmissionRecord.class);
                            VersionedGovernanceSupport.assertCurrentSubmission(task, submission, currentSub, null, null);
                        }
                        String executionId = HarnessSupport.trimToNull(submission.getExecutionId());
                        ExecutionRecord execution = null;
                        if (executionId != null) {
                            execution = requireExecution(ctx, executionId);
                            if (!submission.getTaskId().equals(execution.getTaskId())) {
                                throw new HarnessValidationException("submission execution does not belong to task: "
                                        + submission.getTaskId());
                            }
                            assertCurrentTaskExecution(task, executionId);
                            HarnessSupport.assertSameScope(task.getScopeKey(), execution.getScopeKey(),
                                    "submission and execution scopes must match");
                        }
                        VersionedGovernanceSupport.assertIndependentReviewer(contract, task, submission, execution, effectiveActor);
                        if (!contract.mayApprove(effectiveActor, submission)) {
                            throw new HarnessValidationException("actor is not allowed to review this submission");
                        }
                        String reviewId = HarnessSupport.valueOrGenerated(null, "review_");
                        long now = HarnessSupport.now();
                        ReviewRecord review = ReviewRecord.builder()
                                .reviewId(reviewId)
                                .submissionId(id)
                                .taskId(submission.getTaskId())
                                .reviewer(HarnessSupport.copyActor(effectiveActor))
                                .verdict(verdict)
                                .findings(findings)
                                .rationale(rationale)
                                .createdAtEpochMs(now)
                                .build();
                        HarnessEntityRecord revEntity = HarnessEntityIndex.fromReview(
                                ctx.getTenantId(), ctx.getHarnessId(), review);
                        ctx.insertEntity(revEntity);
                        HarnessEntityRecord updatedTask = null;
                        if (verdict == ReviewVerdict.CHANGES_REQUESTED) {
                            task.setStatus(TaskStatus.ACTIVE);
                            task.setUpdatedAtEpochMs(now);
                            task.setVersion(task.getVersion() + 1L);
                            updatedTask = HarnessEntityIndex.fromTask(
                                    ctx.getTenantId(), ctx.getHarnessId(), task);
                            updatedTask.setEntityVersion(
                                    Math.max(task.getVersion(), taskRow.getEntityVersion() + 1L));
                            ctx.updateEntityOptimistic(updatedTask, taskRow.getEntityVersion());
                        }
                        String actorKey = HarnessSupport.actorKey(effectiveActor, defaultActor);
                        ctx.appendEvent("review.recorded", HarnessEntityIndex.TYPE_REVIEW, reviewId, 1L,
                                actorKey,
                                HarnessSupport.mapOf("submissionId", id, "verdict", verdict),
                                revEntity.getPayloadJson(), null);
                        if (updatedTask != null) {
                            ctx.appendEvent("task.changes_requested", HarnessEntityIndex.TYPE_TASK,
                                    task.getTaskId(), updatedTask.getEntityVersion(), actorKey,
                                    HarnessSupport.mapOf("submissionId", id, "reviewId", reviewId),
                                    updatedTask.getPayloadJson(), null);
                        }
                        return review.copy();
                    }
                });
    }

    TaskRecord completeTask(String taskId, String submissionId, HarnessActor actor) {
        final String id = HarnessSupport.requireText(taskId, "task id");
        final String submissionKey = HarnessSupport.requireText(submissionId, "submission id");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        final HarnessState snapshot = projectionEngine.getState();
        final long evaluatedVersion = snapshot.getVersion();
        SubmissionRecord candidate = validateCompletion(snapshot, id, submissionKey, effectiveActor);
        final List<GateResult> gateResults = contract.evaluateCompletion(
                HarnessSupport.requireTask(snapshot, id), candidate, snapshot);
        final CompletionFailure failure = new CompletionFailure();
        TaskRecord result = HarnessSupport.write(store, new HarnessSupport.StateCommand<TaskRecord>() {
            @Override
            public TaskRecord apply(HarnessState state) {
                SubmissionRecord submission = validateCompletion(state, id, submissionKey, effectiveActor);
                if (state.getVersion() != evaluatedVersion) {
                    throw new HarnessConflictException(
                            "Harness state changed during completion evaluation; retry completion");
                }
                TaskRecord task = HarnessSupport.requireTask(state, id);
                String executionId = submission.getExecutionId();
                boolean passed = gateResults != null && !gateResults.isEmpty();
                String failedReason = null;
                if (gateResults != null) {
                    for (GateResult gateResult : gateResults) {
                        if (gateResult == null || !gateResult.isPassed()) {
                            passed = false;
                            if (failedReason == null) {
                                failedReason = gateResult == null ? "gate returned no result" : gateResult.getReason();
                            }
                        }
                        String gateName = gateResult == null ? "unknown" : gateResult.getName();
                        String gateId = HarnessSupport.valueOrGenerated(null, "gate_");
                        GateRecord gateRecord = GateRecord.builder()
                                .gateId(gateId)
                                .taskId(id)
                                .executionId(executionId)
                                .submissionId(submissionKey)
                                .name(gateName)
                                .status(gateResult != null && gateResult.isPassed() ? GateStatus.PASS : GateStatus.FAIL)
                                .reason(gateResult == null ? "gate returned no result" : gateResult.getReason())
                                .evaluatedAtEpochMs(HarnessSupport.now())
                                .build();
                        state.getGates().put(gateId, gateRecord);
                        eventJournal.addEvent(state, "gate.recorded", gateId, effectiveActor,
                                HarnessSupport.mapOf("taskId", id, "executionId", executionId,
                                        "submissionId", submissionKey, "name", gateName,
                                        "status", gateRecord.getStatus()));
                    }
                }
                if (!passed) {
                    failure.reason = failedReason == null ? "completion gates did not pass" : failedReason;
                    eventJournal.addEvent(state, "task.completion_rejected", id, effectiveActor,
                            HarnessSupport.mapOf("reason", failure.reason));
                    return task.copy();
                }
                task.setStatus(TaskStatus.DONE);
                task.setBlockedReason(null);
                task.setUpdatedAtEpochMs(HarnessSupport.now());
                task.setVersion(task.getVersion() + 1L);
                eventJournal.addEvent(state, "task.completed", id, effectiveActor,
                        HarnessSupport.mapOf("submissionId", submissionKey, "executionId", executionId));
                return task.copy();
            }
        });
        if (failure.reason != null) {
            throw new HarnessValidationException(VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED, failure.reason);
        }
        return result;
    }

    private void assertSubmitExecutionLeaseIncremental(HarnessIncrementalStore.ReadContext ctx,
                                                       ExecutionRecord execution,
                                                       HarnessSubmissionSpec requested,
                                                       HarnessActor effectiveActor) {
        if (ExecutionStatus.CANCELLED.equals(execution.getStatus())
                || ExecutionStatus.FAILED.equals(execution.getStatus())
                || ExecutionStatus.UNKNOWN.equals(execution.getStatus())) {
            throw new HarnessConflictException("cannot submit a " + execution.getStatus()
                    + " execution: " + execution.getExecutionId());
        }
        String reqLeaseId = HarnessSupport.trimToNull(requested.getLeaseId());
        long reqFencing = requested.getFencingToken();
        boolean callerFenced = reqLeaseId != null || reqFencing > 0L;
        if (ExecutionStatus.RUNNING.equals(execution.getStatus())) {
            if (callerFenced) {
                leaseCoordinator.assertLeaseIncremental(ctx, execution, reqLeaseId, reqFencing,
                        effectiveActor != null && effectiveActor.isWorker()
                                ? effectiveActor.getId() : execution.getWorkerId());
                return;
            }
            String activeLeaseId = HarnessSupport.trimToNull(execution.getLeaseId());
            if (activeLeaseId != null) {
                LeaseRecord activeLease = ctx.getLease(activeLeaseId);
                long now = HarnessSupport.now();
                if (activeLease == null || activeLease.getReleasedAtEpochMs() > 0L
                        || activeLease.getExpiresAtEpochMs() <= now) {
                    throw new HarnessConflictException(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED,
                            "execution lease is expired or released: " + activeLeaseId);
                }
                if (effectiveActor != null && effectiveActor.isWorker()
                        && execution.getWorkerId() != null
                        && !execution.getWorkerId().equals(effectiveActor.getId())) {
                    throw new HarnessConflictException(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED,
                            "execution is leased by another worker: " + execution.getWorkerId());
                }
            }
            return;
        }
        if (callerFenced) {
            List<LeaseRecord> leases = ctx.listLeasesByExecution(execution.getExecutionId());
            assertHistoricalSubmitLeaseMatch(execution, leases, reqLeaseId, reqFencing);
        }
    }

    private static void assertHistoricalSubmitLeaseMatch(ExecutionRecord execution,
                                                         List<LeaseRecord> leases,
                                                         String reqLeaseId,
                                                         long reqFencing) {
        LeaseRecord latest = null;
        if (leases != null) {
            for (LeaseRecord candidate : leases) {
                if (candidate == null) {
                    continue;
                }
                if (latest == null || candidate.getFencingToken() >= latest.getFencingToken()) {
                    latest = candidate;
                }
            }
        }
        if (latest == null) {
            throw new HarnessConflictException(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED,
                    "no lease exists for fenced submission on execution " + execution.getExecutionId());
        }
        if (!ExecutionStatus.SUCCEEDED.equals(execution.getStatus())) {
            throw new HarnessConflictException(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED,
                    "stale lease cannot submit execution in status " + execution.getStatus()
                            + ": " + execution.getExecutionId());
        }
        if (reqLeaseId != null && !reqLeaseId.equals(latest.getLeaseId())) {
            throw new HarnessConflictException(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED,
                    "stale leaseId for execution " + execution.getExecutionId()
                            + ": expected " + latest.getLeaseId() + " but got " + reqLeaseId);
        }
        if (reqFencing > 0L && reqFencing != latest.getFencingToken()) {
            throw new HarnessConflictException(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED,
                    "stale fencingToken for execution " + execution.getExecutionId()
                            + ": expected " + latest.getFencingToken() + " but got " + reqFencing);
        }
    }

    private SubmissionRecord validateCompletion(HarnessState state,
                                                String id,
                                                String submissionKey,
                                                HarnessActor effectiveActor) {
        TaskRecord task = HarnessSupport.requireTask(state, id);
        if (!TaskStatus.IN_REVIEW.equals(task.getStatus())) {
            throw new HarnessConflictException("task must be in IN_REVIEW status before completion (current: "
                    + task.getStatus() + "): " + id);
        }
        assertChildTasksComplete(state, id);
        SubmissionRecord submission = state.getSubmissions().get(submissionKey);
        if (submission == null) {
            throw new HarnessValidationException("submission not found: " + submissionKey);
        }
        if (!id.equals(submission.getTaskId())) {
            throw new HarnessValidationException("submission does not belong to task: " + id);
        }
        if (!submissionKey.equals(task.getSubmissionId())) {
            SubmissionRecord currentSub = task.getSubmissionId() == null ? null
                    : state.getSubmissions().get(task.getSubmissionId());
            VersionedGovernanceSupport.assertCurrentSubmission(task, submission, currentSub, null, null);
        }
        String executionId = HarnessSupport.trimToNull(submission.getExecutionId());
        if (executionId == null) {
            throw new HarnessValidationException("submission must reference an execution before completion");
        }
        ExecutionRecord execution = state.getExecutions().get(executionId);
        if (execution == null) {
            throw new HarnessValidationException("submission execution not found: " + executionId);
        }
        if (!id.equals(execution.getTaskId())) {
            throw new HarnessValidationException("submission execution does not belong to task: " + id);
        }
        assertCurrentTaskExecution(task, executionId);
        HarnessSupport.assertSameScope(task.getScopeKey(), execution.getScopeKey(),
                "submission and execution scopes must match");
        if (!ExecutionStatus.SUCCEEDED.equals(execution.getStatus())) {
            throw new HarnessConflictException("submission execution must be SUCCEEDED before completion: "
                    + executionId);
        }
        if (!HarnessProjectionEngine.dependenciesSatisfied(state, id)) {
            throw new HarnessConflictException("task dependencies are not complete: " + id);
        }
        if (!contract.mayComplete(effectiveActor, submission)) {
            throw new HarnessValidationException("actor is not allowed to complete this task");
        }
        VersionedGovernanceSupport.assertIndependentCompleter(state, contract, task, submission, execution, effectiveActor);
        KnowledgeLedgerService.assertReadSetFresh(state, executionId);
        governanceReviewService.validateCompletionGovernance(state, task, submission);
        if (FrozenTaskContract.effectiveRequiresCompletionEvidence(contract, task, submission)) {
            if (submission.getEvidenceIds() == null || submission.getEvidenceIds().isEmpty()) {
                throw new HarnessValidationException(VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED,
                        "completion evidence is required for governed task");
            }
            for (String evidenceId : submission.getEvidenceIds()) {
                EvidenceRecord evidence = state.getEvidence().get(evidenceId);
                if (evidence == null || !id.equals(evidence.getTaskId())
                        || !executionId.equals(evidence.getExecutionId())) {
                    throw new HarnessConflictException(VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED,
                            "completion evidence is missing or not bound to current execution: " + evidenceId);
                }
            }
        }
        validateRequiredAcceptances(state, task, submission, executionId);
        return submission;
    }

    private static void assertChildTasksComplete(HarnessState state, String parentTaskId) {
        if (state == null || parentTaskId == null) {
            return;
        }
        for (RelationRecord relation : state.getRelations().values()) {
            if (relation == null || relation.getType() != RelationType.PARENT_OF
                    || relation.getFromKind() != EntityKind.TASK || relation.getToKind() != EntityKind.TASK) {
                continue;
            }
            if (!parentTaskId.equals(relation.getFromId()) || parentTaskId.equals(relation.getToId())) {
                continue;
            }
            TaskRecord child = state.getTasks().get(relation.getToId());
            if (child != null && !TaskStatus.DONE.equals(child.getStatus())
                    && !TaskStatus.CANCELLED.equals(child.getStatus())) {
                throw new HarnessConflictException("CHILD_TASKS_INCOMPLETE",
                        "cannot complete parent task " + parentTaskId + " while child task "
                                + child.getTaskId() + " is " + child.getStatus());
            }
        }
    }

    private void validateRequiredAcceptances(HarnessState state,
                                             TaskRecord task,
                                             SubmissionRecord submission,
                                             String executionId) {
        Set<String> requiredChecks = projectionEngine.effectiveRequiredChecks(state, task, submission);
        if (requiredChecks.isEmpty()) {
            if (!FrozenTaskContract.effectiveRequiresCompletionEvidence(contract, task, submission)) {
                return;
            }
            for (AcceptanceRecord acceptance : state.getAcceptances().values()) {
                if (acceptance != null && HarnessAcceptanceStatus.PASS == acceptance.getStatus()
                        && HarnessSupport.safeEquals(task.getTaskId(), acceptance.getTaskId())
                        && HarnessSupport.safeEquals(executionId, acceptance.getExecutionId())
                        && HarnessSupport.safeEquals(submission.getSubmissionId(), acceptance.getSubmissionId())) {
                    return;
                }
            }
            throw new HarnessConflictException(VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED,
                    "a PASS acceptance record for the current submission is required");
        }
        for (String checkId : requiredChecks) {
            boolean accepted = false;
            for (AcceptanceRecord acceptance : state.getAcceptances().values()) {
                if (acceptance != null && HarnessAcceptanceStatus.PASS == acceptance.getStatus()
                        && checkId.equals(HarnessSupport.trimToNull(acceptance.getCheckId()))
                        && HarnessSupport.safeEquals(task.getTaskId(), acceptance.getTaskId())
                        && HarnessSupport.safeEquals(executionId, acceptance.getExecutionId())
                        && HarnessSupport.safeEquals(submission.getSubmissionId(), acceptance.getSubmissionId())) {
                    accepted = true;
                    break;
                }
            }
            if (!accepted) {
                throw new HarnessConflictException(VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED,
                        "a PASS acceptance record for required check is missing: " + checkId);
            }
        }
    }

    private ExecutionRecord requireExecution(HarnessIncrementalStore.ReadContext ctx, String executionId) {
        ExecutionRecord execution = ctx.getEntityAs(
                HarnessEntityIndex.TYPE_EXECUTION, executionId, ExecutionRecord.class);
        if (execution == null) {
            throw new HarnessValidationException("execution not found: " + executionId);
        }
        return execution;
    }

    private void assertCurrentTaskExecution(TaskRecord task, String executionId) {
        String currentExecutionId = HarnessSupport.trimToNull(task == null ? null : task.getLastExecutionId());
        if (currentExecutionId != null && !currentExecutionId.equals(executionId)) {
            throw new HarnessConflictException("execution is no longer the current task execution: "
                    + executionId);
        }
    }

    private static final class CompletionFailure {
        private String reason;
    }
}
