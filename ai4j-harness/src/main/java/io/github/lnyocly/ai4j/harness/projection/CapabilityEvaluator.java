package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.ContentPinnedConsentRecord;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FrozenTaskContract;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import io.github.lnyocly.ai4j.harness.WorkStatus;

import java.util.ArrayList;
import java.util.List;

/**
 * Evaluates GUI/TUI/CLI action button availability with explicit machine-readable
 * {@code reasonCode}, human-readable {@code explanation}, and concrete {@code nextStep}.
 */
public final class CapabilityEvaluator {

    public static final String ACTION_DISPATCH = "dispatch";
    public static final String ACTION_APPROVE = "approve";
    public static final String ACTION_CONSENT = "consent";
    public static final String ACTION_COMPLETE = "complete";
    public static final String ACTION_SYNC = "sync";
    public static final String ACTION_FORCE_TAKEOVER = "force_takeover";
    public static final String ACTION_MIGRATE_CONTRACT = "migrate_contract";

    private CapabilityEvaluator() {
    }

    public static List<CapabilityAvailability> evaluateTask(TaskRecord task,
                                                            ExecutionRecord activeExecution,
                                                            SubmissionRecord latestSubmission,
                                                            List<ExecutionReviewRecord> reviews,
                                                            List<ContentPinnedConsentRecord> consents,
                                                            List<EscalationRecord> openEscalations,
                                                            List<String> pendingWitnessGates,
                                                            HarnessActor actor,
                                                            HarnessContract contract,
                                                            boolean gitLocked,
                                                            boolean hasDocConflicts) {
        List<CapabilityAvailability> result = new ArrayList<CapabilityAvailability>();
        if (task == null) {
            return result;
        }
        List<EscalationRecord> escalations = openEscalations == null
                ? new ArrayList<EscalationRecord>()
                : openEscalations;
        List<String> pendingGates = pendingWitnessGates == null
                ? new ArrayList<String>()
                : pendingWitnessGates;

        FrozenTaskContract frozen = task.getFrozenContract();
        boolean approvedReviewRequired = frozen != null
                ? frozen.isApprovedReviewRequired()
                : (contract != null && contract.requiresApprovedReview(task, latestSubmission));
        boolean independentReviewRequired = frozen != null
                ? frozen.isIndependentReviewRequired()
                : (contract != null && contract.requiresIndependentReview(task, latestSubmission));
        boolean consentRequired = frozen != null
                ? frozen.isContentPinnedConsentRequired()
                : (contract != null && contract.requiresContentPinnedConsent(task, latestSubmission));

        boolean reviewApproved = hasApprovedReview(latestSubmission, reviews);
        boolean consentSatisfied = hasMatchingConsent(latestSubmission, consents);

        result.add(evaluateDispatch(task, activeExecution, escalations));
        result.add(evaluateApprove(task, latestSubmission, actor, independentReviewRequired));
        result.add(evaluateConsent(task, latestSubmission, consentSatisfied, actor));
        result.add(evaluateComplete(task, latestSubmission, escalations, pendingGates,
                approvedReviewRequired, reviewApproved, consentRequired, consentSatisfied,
                actor, contract));
        result.add(evaluateSync(gitLocked, hasDocConflicts));
        result.add(evaluatePrivilegedHumanAction(ACTION_FORCE_TAKEOVER,
                "Force takeover of an active execution lease", actor,
                activeExecution != null && (activeExecution.getStatus() == ExecutionStatus.RUNNING
                        || activeExecution.getStatus() == ExecutionStatus.WAITING),
                "NO_ACTIVE_EXECUTION",
                "No running or waiting execution exists to take over.",
                "Start or dispatch an execution before requesting takeover."));
        result.add(evaluatePrivilegedHumanAction(ACTION_MIGRATE_CONTRACT,
                "Migrate frozen task governance contract", actor,
                task.getStatus() != TaskStatus.DONE && task.getStatus() != TaskStatus.CANCELLED,
                "TASK_TERMINAL",
                "Cannot migrate contract on a terminal task (" + task.getStatus() + ").",
                "Create a new task if updated preset policies are required."));
        return result;
    }

    public static List<CapabilityAvailability> evaluateWork(WorkRecord work,
                                                            int openTasks,
                                                            int openEscalations,
                                                            HarnessActor actor,
                                                            boolean gitLocked,
                                                            boolean hasDocConflicts) {
        List<CapabilityAvailability> result = new ArrayList<CapabilityAvailability>();
        if (work == null) {
            return result;
        }
        if (work.getStatus() == WorkStatus.DONE || work.getStatus() == WorkStatus.CANCELLED) {
            result.add(CapabilityAvailability.unavailable(
                    ACTION_COMPLETE,
                    "WORK_TERMINAL",
                    "Work " + work.getWorkId() + " is already " + work.getStatus() + ".",
                    "Inspect historical deliverables or create a follow-up work campaign."));
        } else if (openEscalations > 0) {
            result.add(CapabilityAvailability.unavailable(
                    ACTION_COMPLETE,
                    "OPEN_ESCALATIONS",
                    "Work has " + openEscalations + " unresolved escalation(s).",
                    "Resolve all open escalations before closing this work."));
        } else if (openTasks > 0) {
            result.add(CapabilityAvailability.unavailable(
                    ACTION_COMPLETE,
                    "OPEN_TASKS_REMAINING",
                    "Work still has " + openTasks + " non-terminal task(s).",
                    "Complete or cancel all child tasks before completing work " + work.getWorkId() + "."));
        } else {
            result.add(CapabilityAvailability.allowed(
                    ACTION_COMPLETE,
                    "All child tasks are terminal and no escalations are open."));
        }
        result.add(evaluateSync(gitLocked, hasDocConflicts));
        return result;
    }

    public static CapabilityAvailability evaluateSync(boolean gitLocked, boolean hasDocConflicts) {
        if (gitLocked) {
            return CapabilityAvailability.unavailable(
                    ACTION_SYNC,
                    "GIT_INDEX_LOCKED",
                    "Sync is paused while .git/index.lock is held by another git operation.",
                    "Wait for the active git command to finish (or clean up a stale .git/index.lock) and retry sync.");
        }
        if (hasDocConflicts) {
            return CapabilityAvailability.unavailable(
                    ACTION_SYNC,
                    "DOC_SYNC_CONFLICT",
                    "One or more derived Markdown documents have unresolved 3-way sync conflicts.",
                    "Resolve conflicts via docConflictResolve, docConflictDiscardLocal, or docConflictOverwriteCenter.");
        }
        return CapabilityAvailability.allowed(ACTION_SYNC, "Derived docs and public ledger are ready to sync.");
    }

    private static CapabilityAvailability evaluateDispatch(TaskRecord task,
                                                           ExecutionRecord activeExecution,
                                                           List<EscalationRecord> openEscalations) {
        if (task.getStatus() == TaskStatus.DONE || task.getStatus() == TaskStatus.CANCELLED) {
            return CapabilityAvailability.unavailable(
                    ACTION_DISPATCH,
                    "TASK_TERMINAL",
                    "Task " + task.getTaskId() + " is terminal (" + task.getStatus() + ") and cannot be dispatched.",
                    "Reopen or create a follow-up task if more work is needed.");
        }
        if (!openEscalations.isEmpty()) {
            return CapabilityAvailability.unavailable(
                    ACTION_DISPATCH,
                    "OPEN_ESCALATIONS",
                    "Task is waiting on " + openEscalations.size() + " open escalation(s).",
                    "Answer and resolve escalation " + openEscalations.get(0).getEscalationId() + " first.");
        }
        if (activeExecution != null && (activeExecution.getStatus() == ExecutionStatus.RUNNING
                || activeExecution.getStatus() == ExecutionStatus.WAITING)) {
            return CapabilityAvailability.unavailable(
                    ACTION_DISPATCH,
                    "EXECUTION_ALREADY_ACTIVE",
                    "Execution " + activeExecution.getExecutionId() + " is already " + activeExecution.getStatus() + ".",
                    "Await completion, create a peer handoff, or trigger a human force takeover.");
        }
        return CapabilityAvailability.allowed(ACTION_DISPATCH, "Task is eligible to dispatch a new execution.");
    }

    private static CapabilityAvailability evaluateApprove(TaskRecord task,
                                                          SubmissionRecord latestSubmission,
                                                          HarnessActor actor,
                                                          boolean independentReviewRequired) {
        if (task.getStatus() == TaskStatus.DONE || task.getStatus() == TaskStatus.CANCELLED) {
            return CapabilityAvailability.unavailable(
                    ACTION_APPROVE,
                    "TASK_TERMINAL",
                    "Task " + task.getTaskId() + " is already " + task.getStatus() + ".",
                    "No further review action is required.");
        }
        if (latestSubmission == null) {
            return CapabilityAvailability.unavailable(
                    ACTION_APPROVE,
                    "NO_SUBMISSION",
                    "Task has no submission awaiting review.",
                    "Submit an execution deliverable via submitExecution before recording a review.");
        }
        if (actor == null || HarnessSupport.trimToNull(actor.getId()) == null) {
            return CapabilityAvailability.unavailable(
                    ACTION_APPROVE,
                    "ACTOR_REQUIRED",
                    "An authenticated reviewer actor is required to approve a submission.",
                    "Provide a reviewer actor identity.");
        }
        if (independentReviewRequired && latestSubmission.getSubmitter() != null
                && sameActor(actor, latestSubmission.getSubmitter())) {
            return CapabilityAvailability.unavailable(
                    ACTION_APPROVE,
                    "SELF_REVIEW_FORBIDDEN",
                    "Independent review policy prevents submitter " + actor.getId() + " from approving their own submission.",
                    "Request an independent reviewer (different actor identity) to review submission "
                            + latestSubmission.getSubmissionId() + ".");
        }
        return CapabilityAvailability.allowed(ACTION_APPROVE,
                "Actor may record an execution review for submission " + latestSubmission.getSubmissionId() + ".");
    }

    private static CapabilityAvailability evaluateConsent(TaskRecord task,
                                                          SubmissionRecord latestSubmission,
                                                          boolean consentSatisfied,
                                                          HarnessActor actor) {
        if (task.getStatus() == TaskStatus.DONE || task.getStatus() == TaskStatus.CANCELLED) {
            return CapabilityAvailability.unavailable(
                    ACTION_CONSENT,
                    "TASK_TERMINAL",
                    "Task " + task.getTaskId() + " is already " + task.getStatus() + ".",
                    "No consent action is needed.");
        }
        if (actor == null || !actor.isHumanOrOwner()) {
            return CapabilityAvailability.unavailable(
                    ACTION_CONSENT,
                    "HUMAN_ACTOR_REQUIRED",
                    "Content-pinned consent can only be granted by a HUMAN or OWNER actor.",
                    "Have a human supervisor review submission deliverables and record consent.");
        }
        if (latestSubmission == null) {
            return CapabilityAvailability.unavailable(
                    ACTION_CONSENT,
                    "NO_SUBMISSION",
                    "No submission exists to bind content-pinned consent.",
                    "Submit an execution first so a canonical submissionDigest is generated.");
        }
        if (consentSatisfied) {
            return CapabilityAvailability.unavailable(
                    ACTION_CONSENT,
                    "ALREADY_CONSENTED",
                    "Content-pinned consent is already satisfied for submission " + latestSubmission.getSubmissionId() + ".",
                    "Complete the task once all remaining gates pass.");
        }
        return CapabilityAvailability.allowed(ACTION_CONSENT,
                "Human supervisor can grant content-pinned consent for submission " + latestSubmission.getSubmissionId() + ".");
    }

    private static CapabilityAvailability evaluateComplete(TaskRecord task,
                                                           SubmissionRecord latestSubmission,
                                                           List<EscalationRecord> openEscalations,
                                                           List<String> pendingWitnessGates,
                                                           boolean approvedReviewRequired,
                                                           boolean reviewApproved,
                                                           boolean consentRequired,
                                                           boolean consentSatisfied,
                                                           HarnessActor actor,
                                                           HarnessContract contract) {
        if (task.getStatus() == TaskStatus.DONE) {
            return CapabilityAvailability.unavailable(
                    ACTION_COMPLETE,
                    "ALREADY_COMPLETED",
                    "Task " + task.getTaskId() + " is already DONE.",
                    "No further action is required.");
        }
        if (task.getStatus() == TaskStatus.CANCELLED) {
            return CapabilityAvailability.unavailable(
                    ACTION_COMPLETE,
                    "TASK_CANCELLED",
                    "Cancelled task " + task.getTaskId() + " cannot be completed.",
                    "Create a new task if work must resume.");
        }
        if (actor == null || HarnessSupport.trimToNull(actor.getId()) == null) {
            return CapabilityAvailability.unavailable(
                    ACTION_COMPLETE,
                    "ACTOR_REQUIRED",
                    "An authenticated actor permitted by contract is required to complete task "
                            + task.getTaskId() + ".",
                    "Provide an authorized HUMAN or OWNER actor identity.");
        }
        boolean allowedByContract = contract != null
                ? contract.mayComplete(actor, latestSubmission)
                : actor.isHumanOrOwner();
        if (!allowedByContract) {
            return CapabilityAvailability.unavailable(
                    ACTION_COMPLETE,
                    "COMPLETION_ACTOR_FORBIDDEN",
                    "Actor " + actor.resolveKind().wireValue() + ":" + actor.getId().trim()
                            + " is not permitted by contract to complete task " + task.getTaskId() + ".",
                    "Have an authorized HUMAN or OWNER supervisor complete task " + task.getTaskId() + ".");
        }
        if (!openEscalations.isEmpty()) {
            return CapabilityAvailability.unavailable(
                    ACTION_COMPLETE,
                    "OPEN_ESCALATIONS",
                    "Task has " + openEscalations.size() + " unresolved escalation(s).",
                    "Resolve escalation " + openEscalations.get(0).getEscalationId() + " before completing.");
        }
        if (latestSubmission == null && (approvedReviewRequired || consentRequired || !pendingWitnessGates.isEmpty())) {
            return CapabilityAvailability.unavailable(
                    ACTION_COMPLETE,
                    "NO_SUBMISSION",
                    "Governed completion requires a submitted execution before closing.",
                    "Submit execution deliverables via submitExecution.");
        }
        if (approvedReviewRequired && !reviewApproved) {
            return CapabilityAvailability.unavailable(
                    ACTION_COMPLETE,
                    "REVIEW_REQUIRED",
                    "Completion requires an APPROVED execution review on the latest submission.",
                    "Have an independent reviewer approve submission "
                            + (latestSubmission == null ? "(pending)" : latestSubmission.getSubmissionId()) + ".");
        }
        if (consentRequired && !consentSatisfied) {
            return CapabilityAvailability.unavailable(
                    ACTION_COMPLETE,
                    "CONSENT_REQUIRED",
                    "Completion requires human content-pinned consent bound to the latest submission digest.",
                    "Record human consent via recordConsent for submission "
                            + (latestSubmission == null ? "(pending)" : latestSubmission.getSubmissionId()) + ".");
        }
        if (!pendingWitnessGates.isEmpty()) {
            return CapabilityAvailability.unavailable(
                    ACTION_COMPLETE,
                    "WITNESS_GATES_PENDING",
                    "Required frozen witness gate(s) have not passed: " + pendingWitnessGates + ".",
                    "Run witnessRerun for gate(s) " + pendingWitnessGates + " and ensure exit code 0.");
        }
        return CapabilityAvailability.allowed(ACTION_COMPLETE, "All completion gates and governance prerequisites are satisfied.");
    }

    private static CapabilityAvailability evaluatePrivilegedHumanAction(String action,
                                                                        String label,
                                                                        HarnessActor actor,
                                                                        boolean preconditionMet,
                                                                        String preconditionCode,
                                                                        String preconditionExplanation,
                                                                        String preconditionNextStep) {
        if (actor == null || !actor.isHumanOrOwner()) {
            return CapabilityAvailability.unavailable(
                    action,
                    "HUMAN_SUPERVISOR_REQUIRED",
                    label + " requires a HUMAN or OWNER actor.",
                    "Re-issue this command using a verified human supervisor actor.");
        }
        if (!preconditionMet) {
            return CapabilityAvailability.unavailable(
                    action, preconditionCode, preconditionExplanation, preconditionNextStep);
        }
        return CapabilityAvailability.allowed(action, label + " is available to this human supervisor.");
    }

    public static boolean hasApprovedReview(SubmissionRecord submission, List<ExecutionReviewRecord> reviews) {
        if (submission == null || reviews == null || reviews.isEmpty()) {
            return false;
        }
        for (ExecutionReviewRecord review : reviews) {
            if (review != null
                    && review.getVerdict() == ReviewVerdict.APPROVED
                    && submission.getSubmissionId().equals(review.getSubmissionId())
                    && (submission.getSubmissionDigest() == null
                    || submission.getSubmissionDigest().equals(review.getSubmissionDigest()))) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasMatchingConsent(SubmissionRecord submission, List<ContentPinnedConsentRecord> consents) {
        if (submission == null || consents == null || consents.isEmpty()) {
            return false;
        }
        for (ContentPinnedConsentRecord consent : consents) {
            if (consent != null
                    && consent.isApproved()
                    && submission.getSubmissionId().equals(consent.getSubmissionId())
                    && (submission.getSubmissionDigest() == null
                    || submission.getSubmissionDigest().equals(consent.getSubmissionDigest()))) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameActor(HarnessActor a, HarnessActor b) {
        if (a == null || b == null) {
            return false;
        }
        String aId = HarnessSupport.trimToNull(a.getId());
        String bId = HarnessSupport.trimToNull(b.getId());
        return aId != null && aId.equals(bId) && a.resolveKind() == b.resolveKind();
    }
}
