package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Shared W10 domain helpers for versioned submissions, independent self-review
 * enforcement (for both agent and human actors), stale submission version fencing,
 * and structured gate-readiness evaluation ({@code 412 GATE_UNSATISFIED}).
 */
public final class VersionedGovernanceSupport {

    public static final String ERROR_SELF_REVIEW_FORBIDDEN = "SELF_REVIEW_FORBIDDEN";
    public static final String ERROR_STALE_SUBMISSION_VERSION = "STALE_SUBMISSION_VERSION";
    public static final String ERROR_GATE_UNSATISFIED = "GATE_UNSATISFIED";
    public static final String ERROR_ARTIFACT_LOCAL_ONLY = "ARTIFACT_LOCAL_ONLY";
    public static final String ERROR_ARTIFACT_REPO_REF_ONLY = "ARTIFACT_REPO_REF_ONLY";
    public static final String ERROR_ARTIFACT_NOT_FOUND = "ARTIFACT_NOT_FOUND";
    public static final String ERROR_SUBMISSION_NOT_FOUND = "SUBMISSION_NOT_FOUND";

    public static final List<String> LOCAL_ONLY_REMEDIATION_ACTIONS =
            Collections.unmodifiableList(Arrays.asList("upload", "push", "export_patch"));

    public static final String DEFAULT_LOCAL_ONLY_REMEDIATION_HINT =
            "Artifact exists only on the originating machine. Upload to Hub, push branch, or export patch to share.";

    private static final String[] ACTOR_PREFIXES = new String[]{
            "human:", "owner:", "agent:", "worker:", "user:", "system:", "unknown:",
            "fleet-node:", "fleet-worker:", "edge-worker:", "node:"
    };

    private static final Pattern WINDOWS_LOCAL_PATH = Pattern.compile("^[A-Za-z]:[\\\\/].*");

    private VersionedGovernanceSupport() {
    }

    /**
     * Enforces independent review separation. Same-submission self-review is rejected with
     * {@code SELF_REVIEW_FORBIDDEN}; {@code UNKNOWN} actors fail closed, while distinct
     * {@code AGENT} or {@code WORKER} identities (including a read-only Reviewer Agent
     * running on an Edge node) are allowed to review.
     */
    public static void assertIndependentReviewer(HarnessContract contract,
                                                 TaskRecord task,
                                                 SubmissionRecord submission,
                                                 ExecutionRecord execution,
                                                 HarnessActor reviewer) {
        assertIndependentReviewer(null, contract, task, submission, execution, reviewer);
    }

    /**
     * State-aware variant that also treats the Worker that held any lease for the submission's
     * execution as the executing identity, so a cleared {@code execution.workerId} after outcome
     * persistence cannot be used to bypass self-review.
     */
    public static void assertIndependentReviewer(HarnessState state,
                                                 HarnessContract contract,
                                                 TaskRecord task,
                                                 SubmissionRecord submission,
                                                 ExecutionRecord execution,
                                                 HarnessActor reviewer) {
        if (contract != null && FrozenTaskContract.effectiveRequiresIndependentReview(contract, task, submission)
                && (isSelfReview(reviewer, submission, execution)
                        || isExecutionLeaseWorker(state, submission, reviewer))) {
            throw new HarnessValidationException(ERROR_SELF_REVIEW_FORBIDDEN,
                    "actor is not allowed to self-review their own submission; an independent reviewer is required");
        }
        if (reviewer == null || reviewer.isUnknown()) {
            throw new HarnessValidationException(
                    "actor kind " + (reviewer == null ? "null" : reviewer.resolveKind().wireValue())
                            + " is not allowed to review this submission");
        }
    }

    private static boolean isExecutionLeaseWorker(HarnessState state,
                                                  SubmissionRecord submission,
                                                  HarnessActor reviewer) {
        if (state == null || submission == null || reviewer == null || state.getLeases() == null) {
            return false;
        }
        String executionId = HarnessSupport.trimToNull(submission.getExecutionId());
        String reviewerId = canonicalActorId(reviewer);
        if (executionId == null || reviewerId == null) {
            return false;
        }
        String reviewerKey = actorKeyOrId(reviewer);
        for (LeaseRecord lease : state.getLeases().values()) {
            if (lease == null || !executionId.equals(lease.getExecutionId())) {
                continue;
            }
            String workerId = HarnessSupport.trimToNull(lease.getWorkerId());
            if (workerId != null && (isSameActorIdentity(reviewerKey, workerId)
                    || isSameActorIdentity(reviewerId, workerId))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Enforces submitter vs approver/consenter separation when review or consent governance is active.
     */
    public static void assertIndependentApprover(HarnessContract contract,
                                                 TaskRecord task,
                                                 SubmissionRecord submission,
                                                 ExecutionRecord execution,
                                                 HarnessActor approver,
                                                 String actionLabel) {
        if (contract != null && FrozenTaskContract.effectiveRequiresIndependentReview(contract, task, submission)
                && (FrozenTaskContract.effectiveRequiresApprovedReview(contract, task, submission)
                        || FrozenTaskContract.effectiveRequiresContentPinnedConsent(contract, task, submission))
                && isSelfReview(approver, submission, execution)) {
            throw new HarnessValidationException(ERROR_SELF_REVIEW_FORBIDDEN,
                    "actor is not allowed to " + actionLabel
                            + " their own submission; an independent approver is required");
        }
    }

    /**
     * Enforces execution-agent vs owner separation on {@link ContentPinnedConsentRecord} signing.
     *
     * <p>An execution Agent/Worker identity may never self-consent ({@code CONSENT_AGENT_FORBIDDEN}
     * is raised earlier by the governance service). A human/owner task owner may sign consent on
     * their own submission only after an independent review is {@code APPROVED}; before that an
     * independent approver is still required ({@code SELF_REVIEW_FORBIDDEN}).</p>
     */
    public static void assertIndependentConsenter(HarnessState state,
                                                  HarnessContract contract,
                                                  TaskRecord task,
                                                  SubmissionRecord submission,
                                                  ExecutionRecord execution,
                                                  HarnessActor consenter) {
        if (contract == null || !FrozenTaskContract.effectiveRequiresIndependentReview(contract, task, submission)
                || !isSelfReview(consenter, submission, execution)) {
            return;
        }
        if (consenter == null || !consenter.isHumanOrOwner()) {
            throw new HarnessValidationException(ERROR_SELF_REVIEW_FORBIDDEN,
                    "an execution Agent/Worker actor is not allowed to grant consent on its own submission; "
                            + "an independent reviewer and a human owner are required");
        }
        String submissionId = submission == null ? null : submission.getSubmissionId();
        boolean governanceActive = FrozenTaskContract.effectiveRequiresApprovedReview(contract, task, submission)
                || FrozenTaskContract.effectiveRequiresContentPinnedConsent(contract, task, submission)
                || GovernanceReviewService.hasExecutionReviews(state, submissionId);
        if (!governanceActive) {
            return;
        }
        if (hasIndependentApprovedReview(state, submission, execution)) {
            return;
        }
        throw new HarnessValidationException(ERROR_SELF_REVIEW_FORBIDDEN,
                "task owner may grant consent on their own submission only after an independent review is APPROVED");
    }

    /**
     * Enforces execution-agent vs owner separation during task completion:
     * <ul>
     *   <li>Direct / unreviewed workflows (neither approved review nor consent mode active):
     *       {@code contract.mayComplete} governs actor eligibility without blocking self-completion.</li>
     *   <li>Review / consent governed workflows: a human/owner task owner may complete once an
     *       independent reviewer has recorded an {@code APPROVED} review; execution Agent/Worker
     *       identities and unreviewed self-completions remain blocked with
     *       {@code SELF_REVIEW_FORBIDDEN}.</li>
     * </ul>
     */
    public static void assertIndependentCompleter(HarnessState state,
                                                  HarnessContract contract,
                                                  TaskRecord task,
                                                  SubmissionRecord submission,
                                                  ExecutionRecord execution,
                                                  HarnessActor completer) {
        if (contract == null || !FrozenTaskContract.effectiveRequiresIndependentReview(contract, task, submission)
                || !isSelfReview(completer, submission, execution)) {
            return;
        }
        String submissionId = submission == null ? null : submission.getSubmissionId();
        boolean hasExecReview = GovernanceReviewService.hasExecutionReviews(state, submissionId);
        boolean hasConsents = GovernanceReviewService.hasConsents(state, submissionId);
        boolean consentMode = FrozenTaskContract.effectiveRequiresContentPinnedConsent(contract, task, submission)
                || hasExecReview || hasConsents;
        boolean reviewRequired = FrozenTaskContract.effectiveRequiresApprovedReview(contract, task, submission);
        if (!reviewRequired && !consentMode) {
            return;
        }
        if (completer != null && completer.isHumanOrOwner()
                && hasIndependentApprovedReview(state, submission, execution)) {
            return;
        }
        throw new HarnessValidationException(ERROR_SELF_REVIEW_FORBIDDEN,
                "actor is not allowed to complete their own submission; an independent reviewer approval is required");
    }

    private static boolean hasIndependentApprovedReview(HarnessState state,
                                                         SubmissionRecord submission,
                                                         ExecutionRecord execution) {
        if (state == null || submission == null) {
            return false;
        }
        String submissionId = submission.getSubmissionId();
        if (GovernanceReviewService.hasExecutionReviews(state, submissionId)) {
            ExecutionReviewRecord latestExec = GovernanceReviewService.latestExecutionReviewForSubmission(
                    state, submissionId);
            return latestExec != null
                    && ReviewVerdict.APPROVED.equals(latestExec.getVerdict())
                    && latestExec.getReviewer() != null
                    && !isSelfReview(latestExec.getReviewer(), submission, execution);
        }
        ReviewRecord latestLegacy = GovernanceReviewService.latestLegacyReviewForSubmission(
                state, submissionId);
        return latestLegacy != null
                && ReviewVerdict.APPROVED.equals(latestLegacy.getVerdict())
                && latestLegacy.getReviewer() != null
                && !isSelfReview(latestLegacy.getReviewer(), submission, execution);
    }

    /**
     * Returns {@code true} when {@code reviewer} matches the submission submitter or
     * execution owner (covers {@code agent:*}, {@code worker:*}, {@code human:*}, {@code owner:*},
     * and unrecognized/unknown actor kinds).
     */
    public static boolean isSelfReview(HarnessActor reviewer,
                                       SubmissionRecord submission,
                                       ExecutionRecord execution) {
        if (reviewer == null || submission == null) {
            return false;
        }
        String reviewerId = canonicalActorId(reviewer);
        if (reviewerId == null) {
            return false;
        }
        String reviewerKey = actorKeyOrId(reviewer);
        if (submission.getSubmitter() != null) {
            String submitterId = canonicalActorId(submission.getSubmitter());
            if (isSameActorIdentity(reviewerKey, actorKeyOrId(submission.getSubmitter()))
                    || isSameActorIdentity(reviewerId, submitterId)) {
                return true;
            }
        }
        if (execution != null) {
            if (isSameActorIdentity(reviewerKey, execution.getAgentId())
                    || isSameActorIdentity(reviewerId, execution.getAgentId())) {
                return true;
            }
            if (isSameActorIdentity(reviewerKey, execution.getWorkerId())
                    || isSameActorIdentity(reviewerId, execution.getWorkerId())) {
                return true;
            }
        }
        return false;
    }

    public static boolean isSameActorIdentity(String left, String right) {
        String a = HarnessSupport.trimToNull(left);
        String b = HarnessSupport.trimToNull(right);
        if (a == null || b == null) {
            return false;
        }
        if (a.equalsIgnoreCase(b)) {
            return true;
        }
        String canonA = stripActorPrefix(a);
        String canonB = stripActorPrefix(b);
        return !canonA.isEmpty() && canonA.equalsIgnoreCase(canonB);
    }

    public static String stripActorPrefix(String value) {
        if (value == null) {
            return "";
        }
        String current = value.trim();
        boolean stripped = true;
        while (stripped && !current.isEmpty()) {
            stripped = false;
            String lower = current.toLowerCase(Locale.ROOT);
            for (String prefix : ACTOR_PREFIXES) {
                if (lower.startsWith(prefix)) {
                    current = current.substring(prefix.length()).trim();
                    stripped = true;
                    break;
                }
            }
        }
        return current;
    }

    /**
     * Validates that {@code submission} is the current submission for {@code task}, and
     * that any supplied {@code expectedVersion} and {@code requestedDigest} match.
     * Throws {@link HarnessConflictException} with {@link #ERROR_STALE_SUBMISSION_VERSION}.
     */
    public static void assertCurrentSubmission(TaskRecord task,
                                               SubmissionRecord submission,
                                               SubmissionRecord currentSubmission,
                                               Integer expectedVersion,
                                               String requestedDigest) {
        if (task == null || submission == null) {
            return;
        }
        String currentId = HarnessSupport.trimToNull(task.getSubmissionId());
        int submittedVer = submission.effectiveSubmissionVersion();
        int currentVer = currentSubmission != null ? currentSubmission.effectiveSubmissionVersion() : submittedVer;
        if (!submission.getSubmissionId().equals(currentId)) {
            throw new HarnessConflictException(
                    ERROR_STALE_SUBMISSION_VERSION,
                    "submission is no longer the current task submission: " + submission.getSubmissionId()
                            + " (submitted v" + submittedVer + ", current v" + currentVer
                            + (currentId == null ? "" : " " + currentId) + ")");
        }
        if (expectedVersion != null && expectedVersion.intValue() != submittedVer) {
            throw new HarnessConflictException(
                    ERROR_STALE_SUBMISSION_VERSION,
                    "stale submission version: expected v" + expectedVersion
                            + " but current is v" + submittedVer + " (" + submission.getSubmissionId() + ")");
        }
        String trimmedDigest = HarnessSupport.trimToNull(requestedDigest);
        if (trimmedDigest != null) {
            String actualDigest = HarnessDigests.computeSubmissionDigest(submission);
            if (!trimmedDigest.equals(actualDigest)) {
                throw new HarnessConflictException(
                        ERROR_STALE_SUBMISSION_VERSION,
                        "submissionDigest mismatch for " + submission.getSubmissionId()
                                + ": expected " + actualDigest + " but got " + trimmedDigest);
            }
        }
    }

    static HarnessState buildScopedSubmissionState(HarnessIncrementalStore.ReadContext ctx,
                                                   TaskRecord task,
                                                   SubmissionRecord submission) {
        HarnessState scoped = HarnessState.empty(ctx.getHarnessId());
        scoped.setVersion(ctx.currentStateVersion());
        if (task != null) {
            scoped.getTasks().put(task.getTaskId(), task.copy());
            for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_EVIDENCE, task.getTaskId())) {
                EvidenceRecord ev = row == null ? null : row.decode(EvidenceRecord.class);
                if (ev != null) scoped.getEvidence().put(ev.getEvidenceId(), ev);
            }
            for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_ACCEPTANCE, task.getTaskId())) {
                AcceptanceRecord acc = row == null ? null : row.decode(AcceptanceRecord.class);
                if (acc != null) scoped.getAcceptances().put(acc.getAcceptanceId(), acc);
            }
            for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_GATE_RUN, task.getTaskId())) {
                GateRunRecord run = row == null ? null : row.decode(GateRunRecord.class);
                if (run != null) scoped.getGateRuns().put(run.getGateRunId(), run);
            }
            for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_DECISION, task.getTaskId())) {
                DecisionRecord dec = row == null ? null : row.decode(DecisionRecord.class);
                if (dec != null) scoped.getDecisions().put(dec.getDecisionId(), dec);
            }
            for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_FACT, task.getTaskId())) {
                FactRecord fact = row == null ? null : row.decode(FactRecord.class);
                if (fact != null) scoped.getFacts().put(fact.getFactId(), fact);
            }
        }
        if (submission != null) {
            String subId = submission.getSubmissionId();
            scoped.getSubmissions().put(subId, submission.copy());
            if (submission.getExecutionId() != null) {
                ExecutionRecord exec = ctx.getEntityAs(
                        HarnessEntityIndex.TYPE_EXECUTION, submission.getExecutionId(), ExecutionRecord.class);
                if (exec != null) scoped.getExecutions().put(exec.getExecutionId(), exec);
            }
            for (HarnessEntityRecord row : ctx.listEntitiesByRef(HarnessEntityIndex.TYPE_REVIEW, subId)) {
                ReviewRecord rev = row == null ? null : row.decode(ReviewRecord.class);
                if (rev != null) scoped.getReviews().put(rev.getReviewId(), rev);
            }
            for (HarnessEntityRecord row : ctx.listEntitiesByRef(HarnessEntityIndex.TYPE_EXECUTION_REVIEW, subId)) {
                ExecutionReviewRecord rev = row == null ? null : row.decode(ExecutionReviewRecord.class);
                if (rev != null) scoped.getExecutionReviews().put(rev.getReviewId(), rev);
            }
            for (HarnessEntityRecord row : ctx.listEntitiesByRef(HarnessEntityIndex.TYPE_CONSENT, subId)) {
                ContentPinnedConsentRecord c = row == null ? null : row.decode(ContentPinnedConsentRecord.class);
                if (c != null) scoped.getConsents().put(c.getConsentId(), c);
            }
            if (submission.getEvidenceIds() != null) {
                for (String evId : submission.getEvidenceIds()) {
                    if (evId != null && !scoped.getEvidence().containsKey(evId)) {
                        EvidenceRecord ev = ctx.getEntityAs(HarnessEntityIndex.TYPE_EVIDENCE, evId, EvidenceRecord.class);
                        if (ev != null) scoped.getEvidence().put(ev.getEvidenceId(), ev);
                    }
                }
            }
        }
        return scoped;
    }

    /**
     * Evaluates all required completion gates (independent review, human/owner consent,
     * witness runs, completion evidence, acceptance checks, and declared completion gates)
     * without mutating state.
     */
    public static GateSummary evaluateGateReadiness(HarnessState state,
                                                    HarnessContract contract,
                                                    TaskRecord task,
                                                    SubmissionRecord submission,
                                                    Set<String> requiredAcceptanceChecks) {
        List<GateCheckItem> items = new ArrayList<GateCheckItem>();
        List<String> missingGates = new ArrayList<String>();
        List<String> failedGates = new ArrayList<String>();

        if (state == null || task == null || submission == null) {
            return GateSummary.builder().ready(false).build();
        }
        HarnessContract effectiveContract = contract == null ? HarnessContract.builder().build() : contract;
        String submissionId = submission.getSubmissionId();
        boolean hasExecReview = GovernanceReviewService.hasExecutionReviews(state, submissionId);
        boolean hasConsents = GovernanceReviewService.hasConsents(state, submissionId);
        boolean consentMode = FrozenTaskContract.effectiveRequiresContentPinnedConsent(effectiveContract, task, submission)
                || hasExecReview || hasConsents;

        // 1. Independent / Approved review gate
        boolean reviewRequired = FrozenTaskContract.effectiveRequiresApprovedReview(effectiveContract, task, submission) || hasExecReview;
        if (reviewRequired) {
            if (hasExecReview) {
                ExecutionReviewRecord latest = GovernanceReviewService.latestExecutionReviewForSubmission(state, submissionId);
                boolean ok = latest != null && ReviewVerdict.APPROVED.equals(latest.getVerdict());
                String status = latest == null ? "MISSING" : (ok ? "PASS" : "FAIL");
                String reason = ok
                        ? "ExecutionReview APPROVED (" + latest.getReviewId() + ")"
                        : "latest ExecutionReview verdict must be APPROVED (got "
                                + (latest == null ? "null" : latest.getVerdict()) + ")";
                items.add(new GateCheckItem("independent_review", "review", true, ok, status, reason,
                        latest == null ? null : latest.getReviewId()));
                if (!ok) {
                    missingGates.add("independent_review");
                    if (latest != null) failedGates.add("independent_review");
                }
            } else {
                ReviewRecord latestLegacy = GovernanceReviewService.latestLegacyReviewForSubmission(state, submissionId);
                boolean ok = latestLegacy != null && ReviewVerdict.APPROVED.equals(latestLegacy.getVerdict());
                String status = latestLegacy == null ? "MISSING" : (ok ? "PASS" : "FAIL");
                String reason = ok
                        ? "Review APPROVED (" + latestLegacy.getReviewId() + ")"
                        : (latestLegacy == null
                                ? "an approved review is required before completion"
                                : "latest review verdict must be APPROVED (got " + latestLegacy.getVerdict() + ")");
                items.add(new GateCheckItem("independent_review", "review", true, ok, status, reason,
                        latestLegacy == null ? null : latestLegacy.getReviewId()));
                if (!ok) {
                    missingGates.add("independent_review");
                    if (latestLegacy != null) failedGates.add("independent_review");
                }
            }
        }

        // 2. Owner content-pinned consent gate
        if (consentMode) {
            ContentPinnedConsentRecord consent = GovernanceReviewService.latestConsentForSubmission(state, submissionId);
            String actualDigest = HarnessDigests.computeSubmissionDigest(submission);
            boolean ok = false;
            String status = "MISSING";
            String reason = "ContentPinnedConsent signed by a human/owner principal is required";
            if (consent != null) {
                List<String> uncovered = GovernanceReviewService.findUncoveredFindings(
                        state, submissionId, consent.getDispositions());
                if (!consent.isApproved()) {
                    status = "FAIL";
                    reason = "latest ContentPinnedConsent rejected the submission";
                } else if (!HarnessSupport.safeEquals(actualDigest, consent.getSubmissionDigest())) {
                    status = "FAIL";
                    reason = "ContentPinnedConsent submissionDigest does not match current submission";
                } else if (!uncovered.isEmpty()) {
                    status = "FAIL";
                    reason = "ContentPinnedConsent dispositions do not cover review findings: " + uncovered;
                } else {
                    ok = true;
                    status = "PASS";
                    reason = "Owner consent pinned to " + shortDigest(actualDigest);
                }
            }
            items.add(new GateCheckItem("owner_consent", "consent", true, ok, status, reason,
                    consent == null ? null : consent.getConsentId()));
            if (!ok) {
                missingGates.add("owner_consent");
                if ("FAIL".equals(status)) failedGates.add("owner_consent");
            }
        }

        // 3. Required witness gates
        Set<String> requiredWitnesses = FrozenTaskContract.effectiveRequiredWitnessGates(effectiveContract, task, submission);
        if (requiredWitnesses != null) {
            for (String gateName : requiredWitnesses) {
                String normalizedGate = HarnessSupport.trimToNull(gateName);
                if (normalizedGate == null) {
                    continue;
                }
                String gateKey = "witness:" + normalizedGate;
                GateRunRecord latest = GovernanceReviewService.latestGateRun(
                        state, task.getTaskId(), submission.getExecutionId(), submissionId, normalizedGate);
                boolean hasEvidence = latest != null && latest.getEvidenceId() != null
                        && state.getEvidence().get(latest.getEvidenceId()) != null;
                boolean ok = latest != null && latest.isPassed() && hasEvidence;
                String status = latest == null ? "MISSING" : (ok ? "PASS" : "FAIL");
                String reason = latest == null
                        ? "required Witness gate run is missing: " + normalizedGate
                        : (!latest.isPassed()
                                ? "required Witness gate run failed: " + normalizedGate
                                : (!hasEvidence
                                        ? "required Witness gate run evidence is missing for: " + normalizedGate
                                        : latest.getSummary()));
                items.add(new GateCheckItem(gateKey, "witness", true, ok, status, reason,
                        latest == null ? null : latest.getEvidenceId()));
                if (!ok) {
                    missingGates.add(gateKey);
                    if (latest != null) failedGates.add(gateKey);
                }
            }
        }

        // 4. Completion evidence gate
        if (FrozenTaskContract.effectiveRequiresCompletionEvidence(effectiveContract, task, submission)) {
            boolean ok = submission.getEvidenceIds() != null && !submission.getEvidenceIds().isEmpty();
            String reason = ok ? submission.getEvidenceIds().size() + " evidence record(s) bound"
                    : "completion evidence is required for governed task";
            if (ok) {
                for (String evId : submission.getEvidenceIds()) {
                    EvidenceRecord ev = state.getEvidence().get(evId);
                    if (ev == null || !task.getTaskId().equals(ev.getTaskId())
                            || !HarnessSupport.safeEquals(submission.getExecutionId(), ev.getExecutionId())) {
                        ok = false;
                        reason = "completion evidence is missing or unbound: " + evId;
                        break;
                    }
                }
            }
            items.add(new GateCheckItem("completion_evidence", "evidence", true, ok,
                    ok ? "PASS" : "MISSING", reason, null));
            if (!ok) {
                missingGates.add("completion_evidence");
            }
        }

        // 5. Required acceptance checks
        Set<String> checks = requiredAcceptanceChecks == null
                ? Collections.<String>emptySet() : new LinkedHashSet<String>(requiredAcceptanceChecks);
        if (checks.isEmpty() && FrozenTaskContract.effectiveRequiresCompletionEvidence(effectiveContract, task, submission)) {
            boolean hasPass = false;
            String accId = null;
            for (AcceptanceRecord acceptance : state.getAcceptances().values()) {
                if (acceptance != null && HarnessAcceptanceStatus.PASS == acceptance.getStatus()
                        && HarnessSupport.safeEquals(task.getTaskId(), acceptance.getTaskId())
                        && HarnessSupport.safeEquals(submission.getExecutionId(), acceptance.getExecutionId())
                        && HarnessSupport.safeEquals(submissionId, acceptance.getSubmissionId())) {
                    hasPass = true;
                    accId = acceptance.getAcceptanceId();
                    break;
                }
            }
            items.add(new GateCheckItem("acceptance:pass", "acceptance", true, hasPass,
                    hasPass ? "PASS" : "MISSING",
                    hasPass ? "PASS acceptance recorded" : "a PASS acceptance record for the current submission is required",
                    accId));
            if (!hasPass) {
                missingGates.add("acceptance:pass");
            }
        } else {
            for (String checkId : checks) {
                boolean accepted = false;
                String accId = null;
                for (AcceptanceRecord acceptance : state.getAcceptances().values()) {
                    if (acceptance != null && HarnessAcceptanceStatus.PASS == acceptance.getStatus()
                            && checkId.equals(HarnessSupport.trimToNull(acceptance.getCheckId()))
                            && HarnessSupport.safeEquals(task.getTaskId(), acceptance.getTaskId())
                            && HarnessSupport.safeEquals(submission.getExecutionId(), acceptance.getExecutionId())
                            && HarnessSupport.safeEquals(submissionId, acceptance.getSubmissionId())) {
                        accepted = true;
                        accId = acceptance.getAcceptanceId();
                        break;
                    }
                }
                String key = "acceptance:" + checkId;
                items.add(new GateCheckItem(key, "acceptance", true, accepted,
                        accepted ? "PASS" : "MISSING",
                        accepted ? "acceptance check passed" : "required acceptance check missing: " + checkId,
                        accId));
                if (!accepted) {
                    missingGates.add(key);
                }
            }
        }

        // 6. Declared completion gates
        List<HarnessGate> declaredGates = effectiveContract.completionGates(task);
        if (declaredGates != null && !declaredGates.isEmpty()) {
            for (HarnessGate gate : declaredGates) {
                if (gate == null) {
                    continue;
                }
                GateResult res;
                try {
                    res = gate.evaluate(task, submission, state);
                } catch (RuntimeException err) {
                    res = GateResult.fail(gate.getName(), "gate threw: " + err.getMessage());
                }
                boolean passed = res != null && res.isPassed();
                String gateName = HarnessSupport.trimToNull(gate.getName()) == null ? "declared_gate" : gate.getName().trim();
                String key = "gate:" + gateName;
                items.add(new GateCheckItem(key, "declared_gate", true, passed,
                        passed ? "PASS" : "FAIL",
                        res == null ? "gate returned no result" : res.getReason(), null));
                if (!passed) {
                    missingGates.add(key);
                    failedGates.add(key);
                }
            }
        }

        int satisfied = 0;
        for (GateCheckItem item : items) {
            if (item.isSatisfied()) {
                satisfied++;
            }
        }
        return GateSummary.builder()
                .ready(missingGates.isEmpty() && failedGates.isEmpty())
                .requiredCount(items.size())
                .satisfiedCount(satisfied)
                .missingGates(missingGates)
                .failedGates(failedGates)
                .gates(items)
                .build();
    }

    public static boolean isHostLocalPath(String raw) {
        String trimmed = HarnessSupport.trimToNull(raw);
        if (trimmed == null) {
            return false;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("file://") || trimmed.startsWith("\\\\")) {
            return true;
        }
        if (WINDOWS_LOCAL_PATH.matcher(trimmed).matches()) {
            return true;
        }
        return lower.startsWith("/users/")
                || lower.startsWith("/home/")
                || lower.startsWith("/root/")
                || lower.startsWith("/tmp/")
                || lower.startsWith("/var/")
                || lower.startsWith("/etc/");
    }

    public static String shortDigest(String digest) {
        String trimmed = HarnessSupport.trimToNull(digest);
        if (trimmed == null) {
            return "";
        }
        return trimmed.length() <= 12 ? trimmed : trimmed.substring(0, 12);
    }

    private static String canonicalActorId(HarnessActor actor) {
        if (actor == null) {
            return null;
        }
        String id = HarnessSupport.trimToNull(actor.getId());
        if (id == null) {
            return null;
        }
        String rawKind = HarnessSupport.trimToNull(actor.getKind());
        if (rawKind != null) {
            String rawPrefix = rawKind.toLowerCase(Locale.ROOT) + ":";
            if (id.toLowerCase(Locale.ROOT).startsWith(rawPrefix)) {
                id = id.substring(rawPrefix.length()).trim();
            }
        }
        String stripped = stripActorPrefix(id);
        return stripped.isEmpty() ? null : stripped;
    }

    private static String actorKeyOrId(HarnessActor actor) {
        if (actor == null) {
            return null;
        }
        String id = canonicalActorId(actor);
        if (id == null) {
            return null;
        }
        return actor.resolveKind().wireValue() + ":" + id;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GateCheckItem {
        private String name;
        private String category;
        private boolean required;
        private boolean satisfied;
        private String status;
        private String reason;
        private String evidenceId;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GateSummary {
        private boolean ready;
        private int requiredCount;
        private int satisfiedCount;
        @Builder.Default
        private List<String> missingGates = new ArrayList<String>();
        @Builder.Default
        private List<String> failedGates = new ArrayList<String>();
        @Builder.Default
        private List<GateCheckItem> gates = new ArrayList<GateCheckItem>();
    }
}
