package io.github.lnyocly.ai4j.harness;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Domain-neutral policy helpers for independent Witness gate runs: submission,
 * frozen-contract and spec digest pinning, coverage scope admission, fail-closed
 * legacy fallback gating, and Worker self-review exclusion.
 */
public final class WitnessGatePolicy {

    private WitnessGatePolicy() {
    }

    public static WitnessRequest buildWitnessRequest(String gateName, WitnessRunSpec spec) {
        return buildWitnessRequest(gateName, spec, null);
    }

    public static WitnessRequest buildWitnessRequest(String gateName,
                                                     WitnessRunSpec spec,
                                                     WitnessBinding binding) {
        String submissionId = binding != null && binding.getSubmissionId() != null
                ? binding.getSubmissionId() : HarnessSupport.trimToNull(spec.getSubmissionId());
        String submissionDigest = binding != null && binding.getSubmissionDigest() != null
                ? binding.getSubmissionDigest() : HarnessSupport.trimToNull(spec.getSubmissionDigest());
        String contractDigest = binding != null && binding.getContractDigest() != null
                ? binding.getContractDigest() : HarnessSupport.trimToNull(spec.getContractDigest());
        return WitnessRequest.builder()
                .gateName(gateName)
                .taskId(HarnessSupport.trimToNull(spec.getTaskId()))
                .executionId(HarnessSupport.trimToNull(spec.getExecutionId()))
                .submissionId(submissionId)
                .submissionDigest(submissionDigest)
                .contractDigest(contractDigest)
                .specDigest(HarnessSupport.trimToNull(spec.getSpecDigest()))
                .coverageScope(spec.getCoverageScope())
                .coveredModules(normalizeModules(spec.getCoveredModules()))
                .command(spec.getCommand())
                .workspaceRef(spec.getWorkspaceRef())
                .parameters(HarnessSupport.copyMap(spec.getParameters()))
                .build();
    }

    public static String resolveSubmissionDigest(SubmissionRecord submission, String requested) {
        String computed = submission == null ? null : HarnessDigests.computeSubmissionDigest(submission);
        String requestedTrimmed = HarnessSupport.trimToNull(requested);
        if (computed != null && requestedTrimmed != null && !computed.equals(requestedTrimmed)) {
            throw new HarnessConflictException(VersionedGovernanceSupport.ERROR_STALE_SUBMISSION_VERSION,
                    "witness submissionDigest does not match current submission: expected "
                            + computed + " but got " + requestedTrimmed);
        }
        return computed != null ? computed : requestedTrimmed;
    }

    public static String resolveContractDigest(TaskRecord task, String requested) {
        String computed = currentContractDigest(task);
        String requestedTrimmed = HarnessSupport.trimToNull(requested);
        if (computed != null && requestedTrimmed != null && !computed.equals(requestedTrimmed)) {
            throw new HarnessConflictException(VersionedGovernanceSupport.ERROR_STALE_SUBMISSION_VERSION,
                    "witness contractDigest does not match current frozen contract: expected "
                            + computed + " but got " + requestedTrimmed);
        }
        return computed != null ? computed : requestedTrimmed;
    }

    public static String currentContractDigest(TaskRecord task) {
        if (task == null || task.getFrozenContract() == null) {
            return null;
        }
        FrozenTaskContract frozen = task.getFrozenContract();
        String digest = HarnessSupport.trimToNull(frozen.getContractDigest());
        return digest != null ? digest : frozen.computeCanonicalDigest();
    }

    public static String computeDigest(String gateName,
                                       WitnessRunSpec spec,
                                       WitnessResult result,
                                       String submissionDigest,
                                       String contractDigest,
                                       String specDigest,
                                       CoverageScope coverageScope,
                                       List<String> coveredModules) {
        String explicit = HarnessSupport.trimToNull(result.getDigest());
        if (explicit != null) {
            return explicit;
        }
        Map<String, Object> input = new LinkedHashMap<String, Object>();
        input.put("gateName", gateName);
        input.put("command", spec.getCommand());
        input.put("exitCode", result.getExitCode());
        input.put("passed", result.isPassed());
        input.put("output", result.getOutput());
        input.put("artifacts", result.getArtifacts());
        input.put("submissionDigest", submissionDigest);
        input.put("contractDigest", contractDigest);
        input.put("specDigest", specDigest);
        input.put("coverageScope", coverageScope == null ? null : coverageScope.name());
        input.put("coveredModules", coveredModules);
        return HarnessDigests.sha256Hex(HarnessJson.toJson(input));
    }

    public static List<String> normalizeModules(List<String> modules) {
        List<String> normalized = new ArrayList<String>();
        if (modules == null) {
            return normalized;
        }
        Set<String> seen = new LinkedHashSet<String>();
        for (String module : modules) {
            String trimmed = HarnessSupport.trimToNull(module);
            if (trimmed != null && seen.add(trimmed)) {
                normalized.add(trimmed);
            }
        }
        return normalized;
    }

    private static Set<String> normalizeModuleSet(Set<String> modules) {
        Set<String> normalized = new LinkedHashSet<String>();
        if (modules == null) {
            return normalized;
        }
        for (String module : modules) {
            String trimmed = HarnessSupport.trimToNull(module);
            if (trimmed != null) {
                normalized.add(trimmed);
            }
        }
        return normalized;
    }

    /**
     * Resolved submission/contract binding used to build the witness request before the
     * runner executes. The write transaction still re-resolves authoritative state.
     */
    public static final class WitnessBinding {
        private final String submissionId;
        private final String submissionDigest;
        private final String contractDigest;

        WitnessBinding(String submissionId, String submissionDigest, String contractDigest) {
            this.submissionId = submissionId;
            this.submissionDigest = submissionDigest;
            this.contractDigest = contractDigest;
        }

        public String getSubmissionId() {
            return submissionId;
        }

        public String getSubmissionDigest() {
            return submissionDigest;
        }

        public String getContractDigest() {
            return contractDigest;
        }
    }

    /**
     * Validates an explicit witness submission binding or resolves the current
     * non-superseded submission for a legacy caller that omitted {@code submissionId}.
     * Explicit stale submission ids are rejected before any witness command runs.
     */
    public static WitnessBinding resolveWitnessPrecheckBinding(HarnessIncrementalStore store,
                                                               final String taskId,
                                                               final String executionId,
                                                               final String explicitSubmissionId,
                                                               final String requestedSubmissionDigest,
                                                               final String requestedContractDigest) {
        final String explicit = HarnessSupport.trimToNull(explicitSubmissionId);
        if (store == null) {
            return new WitnessBinding(explicit, HarnessSupport.trimToNull(requestedSubmissionDigest),
                    HarnessSupport.trimToNull(requestedContractDigest));
        }
        return store.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<WitnessBinding>() {
            @Override
            public WitnessBinding execute(HarnessIncrementalStore.ReadContext ctx) {
                String taskKey = HarnessSupport.trimToNull(taskId);
                String execKey = HarnessSupport.trimToNull(executionId);
                SubmissionRecord submission;
                TaskRecord task = null;
                if (explicit != null) {
                    submission = ctx.getEntityAs(
                            HarnessEntityIndex.TYPE_SUBMISSION, explicit, SubmissionRecord.class);
                    if (submission == null) {
                        throw new HarnessValidationException("submission not found: " + explicit);
                    }
                    String submissionTaskId = HarnessSupport.trimToNull(submission.getTaskId());
                    task = submissionTaskId == null ? null
                            : ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, submissionTaskId, TaskRecord.class);
                    String currentId = task == null ? null : HarnessSupport.trimToNull(task.getSubmissionId());
                    SubmissionRecord current = currentId == null ? null
                            : ctx.getEntityAs(HarnessEntityIndex.TYPE_SUBMISSION, currentId, SubmissionRecord.class);
                    VersionedGovernanceSupport.assertCurrentSubmission(
                            task, submission, current, null, requestedSubmissionDigest);
                } else {
                    submission = resolveCurrentSubmission(ctx, taskKey, execKey);
                }
                if (task == null) {
                    String lookupTask = submission != null ? HarnessSupport.trimToNull(submission.getTaskId()) : taskKey;
                    if (lookupTask == null && execKey != null) {
                        ExecutionRecord execution = ctx.getEntityAs(
                                HarnessEntityIndex.TYPE_EXECUTION, execKey, ExecutionRecord.class);
                        lookupTask = execution == null ? null : HarnessSupport.trimToNull(execution.getTaskId());
                    }
                    if (lookupTask != null) {
                        task = ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, lookupTask, TaskRecord.class);
                    }
                }
                String submissionDigest = resolveSubmissionDigest(submission, requestedSubmissionDigest);
                String contractDigest = resolveContractDigest(task, requestedContractDigest);
                return new WitnessBinding(
                        submission == null ? null : submission.getSubmissionId(),
                        submissionDigest,
                        contractDigest);
            }
        });
    }

    /**
     * Resolves the current non-superseded submission matching a task and/or execution
     * reference. Used only to bind legacy witness callers that omit {@code submissionId};
     * old task/execution-only {@link GateRunRecord}s remain unselectable by default.
     */
    public static SubmissionRecord resolveCurrentSubmission(HarnessIncrementalStore.ReadContext ctx,
                                                            String taskId,
                                                            String executionId) {
        if (ctx == null) {
            return null;
        }
        String taskKey = HarnessSupport.trimToNull(taskId);
        String execKey = HarnessSupport.trimToNull(executionId);
        if (taskKey == null && execKey == null) {
            return null;
        }
        if (taskKey == null) {
            ExecutionRecord execution = ctx.getEntityAs(
                    HarnessEntityIndex.TYPE_EXECUTION, execKey, ExecutionRecord.class);
            taskKey = execution == null ? null : HarnessSupport.trimToNull(execution.getTaskId());
        }
        if (taskKey != null) {
            TaskRecord task = ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, taskKey, TaskRecord.class);
            if (task != null) {
                String currentId = HarnessSupport.trimToNull(task.getSubmissionId());
                if (currentId != null) {
                    SubmissionRecord current = ctx.getEntityAs(
                            HarnessEntityIndex.TYPE_SUBMISSION, currentId, SubmissionRecord.class);
                    return matchesCurrentSubmission(current, taskKey, execKey) ? current : null;
                }
            }
            List<SubmissionRecord> candidates = new ArrayList<SubmissionRecord>();
            for (HarnessEntityRecord row : ctx.listEntitiesByTask(
                    HarnessEntityIndex.TYPE_SUBMISSION, taskKey)) {
                SubmissionRecord candidate = row == null ? null : row.decode(SubmissionRecord.class);
                if (candidate != null) {
                    candidates.add(candidate);
                }
            }
            return pickCurrentSubmission(candidates, taskKey, execKey);
        }
        List<SubmissionRecord> candidates = new ArrayList<SubmissionRecord>();
        for (HarnessEntityRecord row : ctx.listEntitiesByExecution(
                HarnessEntityIndex.TYPE_SUBMISSION, execKey)) {
            SubmissionRecord candidate = row == null ? null : row.decode(SubmissionRecord.class);
            if (candidate != null) {
                candidates.add(candidate);
            }
        }
        return pickCurrentSubmission(candidates, null, execKey);
    }

    public static SubmissionRecord resolveCurrentSubmission(HarnessState state,
                                                            String taskId,
                                                            String executionId) {
        if (state == null || state.getSubmissions() == null) {
            return null;
        }
        state.ensureCollections();
        String taskKey = HarnessSupport.trimToNull(taskId);
        String execKey = HarnessSupport.trimToNull(executionId);
        if (taskKey == null && execKey == null) {
            return null;
        }
        if (taskKey == null) {
            ExecutionRecord execution = state.getExecutions().get(execKey);
            taskKey = execution == null ? null : HarnessSupport.trimToNull(execution.getTaskId());
        }
        if (taskKey != null) {
            TaskRecord task = state.getTasks().get(taskKey);
            if (task != null) {
                String currentId = HarnessSupport.trimToNull(task.getSubmissionId());
                if (currentId != null) {
                    SubmissionRecord current = state.getSubmissions().get(currentId);
                    return matchesCurrentSubmission(current, taskKey, execKey) ? current : null;
                }
            }
            return pickCurrentSubmission(state.getSubmissions().values(), taskKey, execKey);
        }
        return pickCurrentSubmission(state.getSubmissions().values(), null, execKey);
    }

    private static SubmissionRecord pickCurrentSubmission(Collection<SubmissionRecord> candidates,
                                                          String taskKey,
                                                          String execKey) {
        if (candidates == null) {
            return null;
        }
        SubmissionRecord latest = null;
        for (SubmissionRecord candidate : candidates) {
            if (!matchesCurrentSubmission(candidate, taskKey, execKey)) {
                continue;
            }
            if (latest == null || isNewerSubmission(candidate, latest)) {
                latest = candidate;
            }
        }
        return latest;
    }

    private static boolean matchesCurrentSubmission(SubmissionRecord candidate,
                                                    String taskKey,
                                                    String execKey) {
        if (candidate == null || HarnessSupport.trimToNull(candidate.getSubmissionId()) == null
                || HarnessSupport.trimToNull(candidate.getSupersededBySubmissionId()) != null) {
            return false;
        }
        if (taskKey != null && !taskKey.equals(HarnessSupport.trimToNull(candidate.getTaskId()))) {
            return false;
        }
        if (execKey != null && !execKey.equals(HarnessSupport.trimToNull(candidate.getExecutionId()))) {
            return false;
        }
        return true;
    }

    private static boolean isNewerSubmission(SubmissionRecord candidate, SubmissionRecord latest) {
        int candidateVersion = candidate.effectiveSubmissionVersion();
        int latestVersion = latest.effectiveSubmissionVersion();
        if (candidateVersion != latestVersion) {
            return candidateVersion > latestVersion;
        }
        if (candidate.getCreatedAtEpochMs() != latest.getCreatedAtEpochMs()) {
            return candidate.getCreatedAtEpochMs() > latest.getCreatedAtEpochMs();
        }
        String candidateId = String.valueOf(candidate.getSubmissionId());
        String latestId = String.valueOf(latest.getSubmissionId());
        return candidateId.compareTo(latestId) > 0;
    }

    public static void assertIndependentWitnessPrecheck(HarnessIncrementalStore store,
                                                        String submissionId,
                                                        String executionId,
                                                        HarnessActor witness) {
        final String subId = HarnessSupport.trimToNull(submissionId);
        final String execId = HarnessSupport.trimToNull(executionId);
        if (store == null || (subId == null && execId == null)) {
            return;
        }
        store.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<Void>() {
            @Override
            public Void execute(HarnessIncrementalStore.ReadContext ctx) {
                SubmissionRecord submission = subId == null ? null
                        : ctx.getEntityAs(HarnessEntityIndex.TYPE_SUBMISSION, subId, SubmissionRecord.class);
                String resolvedExec = checkedExecutionId(submission, execId);
                ExecutionRecord execution = resolvedExec == null ? null
                        : ctx.getEntityAs(HarnessEntityIndex.TYPE_EXECUTION, resolvedExec, ExecutionRecord.class);
                List<LeaseRecord> leases = resolvedExec == null ? null : ctx.listLeasesByExecution(resolvedExec);
                assertIndependentWitness(submission, execution, leases, witness);
                assertExecutionMatchesSubmission(submission, execId);
                return null;
            }
        });
    }

    /**
     * The executed submission's own execution is authoritative for Worker self-witness
     * exclusion; a caller-supplied executionId must never redirect the owner/lease check.
     */
    static String checkedExecutionId(SubmissionRecord submission, String requestedExecutionId) {
        if (submission != null) {
            String submissionExecutionId = HarnessSupport.trimToNull(submission.getExecutionId());
            if (submissionExecutionId != null) {
                return submissionExecutionId;
            }
        }
        return HarnessSupport.trimToNull(requestedExecutionId);
    }

    /**
     * Rejects a caller-supplied executionId that disagrees with the resolved submission's
     * execution, so witness runs cannot be recorded against an unrelated execution.
     */
    public static void assertExecutionMatchesSubmission(SubmissionRecord submission, String requestedExecutionId) {
        if (submission == null) {
            return;
        }
        String submissionExecutionId = HarnessSupport.trimToNull(submission.getExecutionId());
        String requested = HarnessSupport.trimToNull(requestedExecutionId);
        if (submissionExecutionId != null && requested != null && !submissionExecutionId.equals(requested)) {
            throw new HarnessValidationException(
                    "witness executionId does not match the submission execution: expected "
                            + submissionExecutionId + " but got " + requested);
        }
    }

    public static void assertIndependentWitness(HarnessState state,
                                                SubmissionRecord submission,
                                                ExecutionRecord execution,
                                                HarnessActor witness) {
        Collection<LeaseRecord> leases = state == null || state.getLeases() == null
                ? null : state.getLeases().values();
        if (submission != null && state != null && state.getExecutions() != null) {
            String submissionExecutionId = HarnessSupport.trimToNull(submission.getExecutionId());
            if (submissionExecutionId != null
                    && (execution == null || !submissionExecutionId.equals(
                    HarnessSupport.trimToNull(execution.getExecutionId())))) {
                ExecutionRecord submissionExecution = state.getExecutions().get(submissionExecutionId);
                if (submissionExecution != null) {
                    assertIndependentWitness(submission, submissionExecution, leases, witness);
                }
            }
        }
        assertIndependentWitness(submission, execution, leases, witness);
    }

    public static void assertIndependentWitness(SubmissionRecord submission,
                                                ExecutionRecord execution,
                                                Collection<LeaseRecord> leases,
                                                HarnessActor witness) {
        if (witness == null || !witness.isWorker()) {
            return;
        }
        String witnessId = HarnessSupport.trimToNull(witness.getId());
        String witnessKey = witnessId == null ? null
                : witness.resolveKind().wireValue() + ":" + witnessId;
        if (submission != null && submission.getSubmitter() != null
                && sameActor(witnessId, witnessKey, submission.getSubmitter())) {
            throw selfReviewForbidden();
        }
        if (execution != null && (sameActor(witnessId, witnessKey, execution.getAgentId())
                || sameActor(witnessId, witnessKey, execution.getWorkerId()))) {
            throw selfReviewForbidden();
        }
        String executionId = execution == null ? null : HarnessSupport.trimToNull(execution.getExecutionId());
        if (executionId != null && leases != null) {
            for (LeaseRecord lease : leases) {
                if (lease != null && executionId.equals(lease.getExecutionId())
                        && sameActor(witnessId, witnessKey, lease.getWorkerId())) {
                    throw selfReviewForbidden();
                }
            }
        }
    }

    private static HarnessValidationException selfReviewForbidden() {
        return new HarnessValidationException(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN,
                "worker actor is not allowed to execute an independent Witness gate run for its own submission; "
                        + "an independent witness principal is required");
    }

    private static boolean sameActor(String actorId, String actorKey, HarnessActor candidate) {
        if (candidate == null) {
            return false;
        }
        String candidateId = HarnessSupport.trimToNull(candidate.getId());
        String candidateKey = candidateId == null ? null
                : candidate.resolveKind().wireValue() + ":" + candidateId;
        return sameActor(actorId, actorKey, candidateId) || sameActor(actorId, actorKey, candidateKey);
    }

    private static boolean sameActor(String actorId, String actorKey, String candidate) {
        return VersionedGovernanceSupport.isSameActorIdentity(actorKey, candidate)
                || VersionedGovernanceSupport.isSameActorIdentity(actorId, candidate);
    }

    public static GateRunRecord selectLatest(Iterable<GateRunRecord> candidates,
                                             String taskId,
                                             String executionId,
                                             String submissionId,
                                             String gateName,
                                             boolean allowLegacyFallback) {
        if (candidates == null || gateName == null) {
            return null;
        }
        GateRunRecord latest = null;
        for (GateRunRecord candidate : candidates) {
            if (candidate == null || !gateName.equals(HarnessSupport.trimToNull(candidate.getGateName()))) {
                continue;
            }
            if (!matchesCandidate(candidate, taskId, executionId, submissionId, allowLegacyFallback)) {
                continue;
            }
            if (latest == null || candidate.getCreatedAtEpochMs() >= latest.getCreatedAtEpochMs()) {
                latest = candidate;
            }
        }
        return latest;
    }

    private static boolean matchesCandidate(GateRunRecord candidate,
                                            String taskId,
                                            String executionId,
                                            String submissionId,
                                            boolean allowLegacyFallback) {
        boolean matchesSubmission = submissionId != null && submissionId.equals(candidate.getSubmissionId());
        if (matchesSubmission) {
            return true;
        }
        if (!allowLegacyFallback || candidate.getSubmissionId() != null) {
            return false;
        }
        boolean matchesExecution = executionId != null && executionId.equals(candidate.getExecutionId());
        boolean matchesTask = taskId != null && taskId.equals(candidate.getTaskId())
                && candidate.getExecutionId() == null;
        return matchesExecution || matchesTask;
    }

    public static String findWitnessRunProblem(HarnessContract contract,
                                               TaskRecord task,
                                               SubmissionRecord submission,
                                               String gateName,
                                               GateRunRecord run,
                                               HarnessIncrementalStore.ReadContext ctx) {
        boolean evidencePresent = run != null && run.getEvidenceId() != null
                && ctx != null && ctx.entityExists(HarnessEntityIndex.TYPE_EVIDENCE, run.getEvidenceId());
        boolean allowLegacy = contract != null && contract.allowLegacyGateRunFallback();
        return findWitnessRunProblem(contract, task, submission, gateName, run, evidencePresent, allowLegacy);
    }

    public static String findWitnessRunProblem(HarnessContract contract,
                                               TaskRecord task,
                                               SubmissionRecord submission,
                                               String gateName,
                                               GateRunRecord run,
                                               boolean evidencePresent,
                                               boolean allowLegacyFallback) {
        if (run == null) {
            return "required Witness gate run is missing: " + gateName;
        }
        if (!run.isPassed()) {
            return "required Witness gate run failed: " + gateName + " (" + run.getSummary() + ")";
        }
        if (!evidencePresent) {
            return "required Witness gate run evidence is missing for: " + gateName;
        }
        try {
            validateBinding(contract, task, submission, run, allowLegacyFallback);
        } catch (RuntimeException error) {
            return error.getMessage();
        }
        return null;
    }

    public static void validateRequiredWitnessRun(HarnessContract contract,
                                                  TaskRecord task,
                                                  SubmissionRecord submission,
                                                  String gateName,
                                                  GateRunRecord run,
                                                  boolean evidencePresent,
                                                  boolean allowLegacyFallback) {
        String problem = findWitnessRunProblem(contract, task, submission, gateName, run, evidencePresent,
                allowLegacyFallback);
        if (problem != null) {
            throw new HarnessConflictException(VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED, problem);
        }
    }

    private static void validateBinding(HarnessContract contract,
                                        TaskRecord task,
                                        SubmissionRecord submission,
                                        GateRunRecord run,
                                        boolean allowLegacyFallback) {
        String gateName = run.getGateName();
        String runSubmissionId = HarnessSupport.trimToNull(run.getSubmissionId());
        String currentSubmissionId = submission == null ? null : submission.getSubmissionId();
        boolean legacy = allowLegacyFallback && runSubmissionId == null;
        if (runSubmissionId != null && !HarnessSupport.safeEquals(currentSubmissionId, runSubmissionId)) {
            throw gateConflict("required Witness gate run is bound to a stale submission for gate "
                    + gateName + ": expected " + currentSubmissionId + " but run pinned " + runSubmissionId);
        }
        if (!legacy && !HarnessSupport.safeEquals(currentSubmissionId, runSubmissionId)) {
            throw gateConflict("required Witness gate run is missing a current submissionId binding for gate "
                    + gateName + " (run " + run.getGateRunId() + ")");
        }
        String expectedSubmissionDigest = submission == null ? null
                : HarnessDigests.computeSubmissionDigest(submission);
        if (!legacy) {
            if (!HarnessSupport.safeEquals(expectedSubmissionDigest, run.getSubmissionDigest())) {
                throw gateConflict("required Witness gate run submissionDigest does not match current submission for gate "
                        + gateName + ": expected " + expectedSubmissionDigest
                        + " but run pinned " + run.getSubmissionDigest());
            }
            String expectedContractDigest = currentContractDigest(task);
            if (!HarnessSupport.safeEquals(expectedContractDigest, run.getContractDigest())) {
                throw gateConflict("required Witness gate run contractDigest does not match current frozen contract for gate "
                        + gateName + ": expected " + expectedContractDigest
                        + " but run pinned " + run.getContractDigest());
            }
        } else {
            if (run.getSubmissionDigest() != null
                    && !HarnessSupport.safeEquals(expectedSubmissionDigest, run.getSubmissionDigest())) {
                throw gateConflict("legacy Witness gate run submissionDigest does not match current submission for gate "
                        + gateName);
            }
            if (run.getContractDigest() != null
                    && !HarnessSupport.safeEquals(currentContractDigest(task), run.getContractDigest())) {
                throw gateConflict("legacy Witness gate run contractDigest does not match current frozen contract for gate "
                        + gateName);
            }
        }
        validateCoverage(contract, task, submission, run);
    }

    private static void validateCoverage(HarnessContract contract,
                                         TaskRecord task,
                                         SubmissionRecord submission,
                                         GateRunRecord run) {
        String gateName = run.getGateName();
        CoverageScope scope = run.getCoverageScope();
        boolean fullRequired = contract != null && contract.requireFullCoverage(task, submission);
        Set<String> affected = normalizeModuleSet(contract == null
                ? null : contract.affectedModules(task, submission));
        Set<String> triggers = normalizeModuleSet(contract == null
                ? null : contract.globalCoverageTriggers(task, submission));
        Set<String> triggered = new LinkedHashSet<String>(affected);
        triggered.retainAll(triggers);
        if (fullRequired && !CoverageScope.FULL.equals(scope)) {
            throw gateConflict("required Witness gate run must use FULL coverage for gate " + gateName
                    + " because the contract requires full coverage (actual coverageScope=" + scope + ")");
        }
        if (!triggered.isEmpty() && !CoverageScope.FULL.equals(scope)) {
            throw gateConflict("required Witness gate run must use FULL coverage for gate " + gateName
                    + " because affected modules hit global coverage trigger(s): " + triggered
                    + " (actual coverageScope=" + scope + ")");
        }
        if (!CoverageScope.PARTIAL.equals(scope)) {
            return;
        }
        Set<String> missing = new LinkedHashSet<String>(affected);
        missing.removeAll(normalizeModules(run.getCoveredModules()));
        if (!missing.isEmpty()) {
            throw gateConflict("PARTIAL Witness gate run coverage is missing affected modules for gate "
                    + gateName + ": " + missing);
        }
    }

    private static HarnessConflictException gateConflict(String message) {
        return new HarnessConflictException(VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED, message);
    }
}
