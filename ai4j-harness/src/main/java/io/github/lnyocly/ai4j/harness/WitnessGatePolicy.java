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
        return WitnessRequest.builder()
                .gateName(gateName)
                .taskId(HarnessSupport.trimToNull(spec.getTaskId()))
                .executionId(HarnessSupport.trimToNull(spec.getExecutionId()))
                .submissionId(HarnessSupport.trimToNull(spec.getSubmissionId()))
                .submissionDigest(HarnessSupport.trimToNull(spec.getSubmissionDigest()))
                .contractDigest(HarnessSupport.trimToNull(spec.getContractDigest()))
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

    public static void assertIndependentWitnessPrecheck(HarnessIncrementalStore store,
                                                        String submissionId,
                                                        String executionId,
                                                        HarnessActor witness) {
        if (witness == null || !witness.isWorker()) {
            return;
        }
        final String subId = HarnessSupport.trimToNull(submissionId);
        final String execId = HarnessSupport.trimToNull(executionId);
        store.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<Void>() {
            @Override
            public Void execute(HarnessIncrementalStore.ReadContext ctx) {
                SubmissionRecord submission = subId == null ? null
                        : ctx.getEntityAs(HarnessEntityIndex.TYPE_SUBMISSION, subId, SubmissionRecord.class);
                String resolvedExec = execId != null ? execId
                        : (submission == null ? null : submission.getExecutionId());
                ExecutionRecord execution = resolvedExec == null ? null
                        : ctx.getEntityAs(HarnessEntityIndex.TYPE_EXECUTION, resolvedExec, ExecutionRecord.class);
                List<LeaseRecord> leases = resolvedExec == null ? null : ctx.listLeasesByExecution(resolvedExec);
                assertIndependentWitness(submission, execution, leases, witness);
                return null;
            }
        });
    }

    public static void assertIndependentWitness(HarnessState state,
                                                SubmissionRecord submission,
                                                ExecutionRecord execution,
                                                HarnessActor witness) {
        Collection<LeaseRecord> leases = state == null || state.getLeases() == null
                ? null : state.getLeases().values();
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
        if (!CoverageScope.PARTIAL.equals(run.getCoverageScope())) {
            return;
        }
        String gateName = run.getGateName();
        if (contract != null && contract.requireFullCoverage(task, submission)) {
            throw gateConflict("required Witness gate run must use FULL coverage for gate " + gateName
                    + " because the contract requires full coverage");
        }
        Set<String> affected = normalizeModuleSet(contract == null
                ? null : contract.affectedModules(task, submission));
        Set<String> triggers = normalizeModuleSet(contract == null
                ? null : contract.globalCoverageTriggers(task, submission));
        Set<String> triggered = new LinkedHashSet<String>(affected);
        triggered.retainAll(triggers);
        if (!triggered.isEmpty()) {
            throw gateConflict("required Witness gate run must use FULL coverage for gate " + gateName
                    + " because affected modules hit global coverage trigger(s): " + triggered);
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
