package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.BlockerExplanation;
import io.github.lnyocly.ai4j.harness.BlockerNode;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentRecord;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.EscalationStatus;
import io.github.lnyocly.ai4j.harness.EvidenceRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FrozenTaskContract;
import io.github.lnyocly.ai4j.harness.GateRunRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessRule;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.WorkRecord;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Unified three-client projection service powering Desktop GUI, TUI, and CLI
 * from the single canonical ledger without duplicating projection logic.
 */
public class HarnessProjectionService {

    private final HarnessCommandGateway gateway;
    private final HarnessIncrementalStore incrementalStore;
    private final HarnessContract contract;

    public HarnessProjectionService(HarnessCommandGateway gateway) {
        if (gateway == null) {
            throw new IllegalArgumentException("gateway must not be null");
        }
        this.gateway = gateway;
        this.incrementalStore = gateway.incrementalStore();
        this.contract = gateway.getContract();
    }

    public TaskViewModel projectTask(final String taskId, final HarnessActor viewer) {
        return projectTask(taskId, viewer, false, false);
    }

    public TaskViewModel projectTask(final String taskId,
                                     final HarnessActor viewer,
                                     final boolean gitLocked,
                                     final boolean hasDocConflicts) {
        final String id = HarnessSupport.requireText(taskId, "taskId");
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<TaskViewModel>() {
            @Override
            public TaskViewModel execute(HarnessIncrementalStore.ReadContext ctx) {
                HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_TASK, id);
                return row == null ? null : buildTaskView(ctx, row.decode(TaskRecord.class), viewer, gitLocked, hasDocConflicts);
            }
        });
    }

    public List<TaskViewModel> listTasks(final String scopeKey, final HarnessActor viewer) {
        final String normalizedScope = HarnessSupport.trimToNull(scopeKey);
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<List<TaskViewModel>>() {
            @Override
            public List<TaskViewModel> execute(HarnessIncrementalStore.ReadContext ctx) {
                List<HarnessEntityRecord> rows = ctx.listEntitiesByType(
                        HarnessEntityIndex.TYPE_TASK, normalizedScope, null);
                List<TaskViewModel> views = new ArrayList<TaskViewModel>(rows.size());
                for (HarnessEntityRecord row : rows) {
                    TaskRecord task = row.decode(TaskRecord.class);
                    if (task != null) {
                        views.add(buildTaskView(ctx, task, viewer, false, false));
                    }
                }
                Collections.sort(views, new Comparator<TaskViewModel>() {
                    @Override
                    public int compare(TaskViewModel a, TaskViewModel b) {
                        int cmp = Long.compare(a.getCreatedAtEpochMs(), b.getCreatedAtEpochMs());
                        return cmp != 0 ? cmp : safe(a.getTaskId()).compareTo(safe(b.getTaskId()));
                    }
                });
                return views;
            }
        });
    }

    public WorkViewModel projectWork(final String workId, final HarnessActor viewer) {
        return projectWork(workId, viewer, false, false);
    }

    public WorkViewModel projectWork(final String workId,
                                     final HarnessActor viewer,
                                     final boolean gitLocked,
                                     final boolean hasDocConflicts) {
        final String id = HarnessSupport.requireText(workId, "workId");
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<WorkViewModel>() {
            @Override
            public WorkViewModel execute(HarnessIncrementalStore.ReadContext ctx) {
                HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_WORK, id);
                return row == null ? null : buildWorkView(ctx, row.decode(WorkRecord.class), viewer, gitLocked, hasDocConflicts);
            }
        });
    }

    public List<WorkViewModel> listWorks(final String scopeKey, final HarnessActor viewer) {
        final String normalizedScope = HarnessSupport.trimToNull(scopeKey);
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<List<WorkViewModel>>() {
            @Override
            public List<WorkViewModel> execute(HarnessIncrementalStore.ReadContext ctx) {
                List<HarnessEntityRecord> rows = ctx.listEntitiesByType(
                        HarnessEntityIndex.TYPE_WORK, normalizedScope, null);
                List<WorkViewModel> views = new ArrayList<WorkViewModel>(rows.size());
                for (HarnessEntityRecord row : rows) {
                    WorkRecord work = row.decode(WorkRecord.class);
                    if (work != null) {
                        views.add(buildWorkView(ctx, work, viewer, false, false));
                    }
                }
                Collections.sort(views, new Comparator<WorkViewModel>() {
                    @Override
                    public int compare(WorkViewModel a, WorkViewModel b) {
                        return safe(a.getWorkId()).compareTo(safe(b.getWorkId()));
                    }
                });
                return views;
            }
        });
    }

    public List<NeedsYouItem> projectNeedsYou(final String scopeKey) {
        final String normalizedScope = HarnessSupport.trimToNull(scopeKey);
        final long now = HarnessSupport.now();
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<List<NeedsYouItem>>() {
            @Override
            public List<NeedsYouItem> execute(HarnessIncrementalStore.ReadContext ctx) {
                return AttentionProjectionSupport.collectNeedsYou(ctx, contract, normalizedScope, now);
            }
        });
    }

    public AttentionSummary summarizeAttention(final String scopeKey) {
        final String normalizedScope = HarnessSupport.trimToNull(scopeKey);
        final long now = HarnessSupport.now();
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<AttentionSummary>() {
            @Override
            public AttentionSummary execute(HarnessIncrementalStore.ReadContext ctx) {
                return AttentionProjectionSupport.buildAttentionSummary(ctx, contract, normalizedScope, now);
            }
        });
    }

    public List<WorkerViewModel> listWorkers(final String scopeKey) {
        final String normalizedScope = HarnessSupport.trimToNull(scopeKey);
        final long now = HarnessSupport.now();
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<List<WorkerViewModel>>() {
            @Override
            public List<WorkerViewModel> execute(HarnessIncrementalStore.ReadContext ctx) {
                return AttentionProjectionSupport.buildWorkers(ctx, normalizedScope, now);
            }
        });
    }

    public List<EvidenceViewModel> listEvidence(final String scopeKey, final String taskId) {
        final String normalizedScope = HarnessSupport.trimToNull(scopeKey);
        final String normalizedTaskId = HarnessSupport.trimToNull(taskId);
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<List<EvidenceViewModel>>() {
            @Override
            public List<EvidenceViewModel> execute(HarnessIncrementalStore.ReadContext ctx) {
                List<HarnessEntityRecord> rows = normalizedTaskId != null
                        ? ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_EVIDENCE, normalizedTaskId)
                        : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_EVIDENCE, normalizedScope, null);
                List<EvidenceViewModel> views = new ArrayList<EvidenceViewModel>(rows.size());
                for (HarnessEntityRecord row : rows) {
                    EvidenceRecord ev = row.decode(EvidenceRecord.class);
                    if (ev == null) {
                        continue;
                    }
                    if (normalizedScope != null && !normalizedScope.equals(ev.getScopeKey())) {
                        continue;
                    }
                    views.add(EvidenceViewModel.builder()
                            .evidenceId(ev.getEvidenceId())
                            .scopeKey(ev.getScopeKey())
                            .taskId(ev.getTaskId())
                            .executionId(ev.getExecutionId())
                            .kind(ev.getKind())
                            .location(ev.getLocation())
                            .summary(ev.getSummary())
                            .contentRef(ev.getContentRef())
                            .producerActorId(ev.getProvenance() == null || ev.getProvenance().getActor() == null
                                    ? null
                                    : ev.getProvenance().getActor().getId())
                            .createdAtEpochMs(ev.getCreatedAtEpochMs())
                            .build());
                }
                Collections.sort(views, new Comparator<EvidenceViewModel>() {
                    @Override
                    public int compare(EvidenceViewModel a, EvidenceViewModel b) {
                        return Long.compare(a.getCreatedAtEpochMs(), b.getCreatedAtEpochMs());
                    }
                });
                return views;
            }
        });
    }

    public FleetViewModel projectFleet(final String scopeKey) {
        final String normalizedScope = HarnessSupport.trimToNull(scopeKey);
        final long now = HarnessSupport.now();
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<FleetViewModel>() {
            @Override
            public FleetViewModel execute(HarnessIncrementalStore.ReadContext ctx) {
                return AttentionProjectionSupport.buildFleetView(ctx, normalizedScope, now);
            }
        });
    }

    public List<CapabilityAvailability> evaluateTaskCapabilities(String taskId,
                                                                 HarnessActor actor,
                                                                 boolean gitLocked,
                                                                 boolean hasDocConflicts) {
        TaskViewModel view = projectTask(taskId, actor, gitLocked, hasDocConflicts);
        return view == null ? new ArrayList<CapabilityAvailability>() : view.getCapabilities();
    }

    /** Explains why a Work, Task, Execution, Submission, or Escalation is stuck. */
    public BlockerExplanation explainBlocker(final String entityRef) {
        final String ref = HarnessSupport.requireText(entityRef, "entityRef");
        WorkRecord work = incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<WorkRecord>() {
            @Override
            public WorkRecord execute(HarnessIncrementalStore.ReadContext ctx) {
                HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_WORK, ref);
                return row == null ? null : row.decode(WorkRecord.class);
            }
        });
        return work == null ? gateway.explain(ref) : explainWork(work);
    }

    private BlockerExplanation explainWork(final WorkRecord work) {
        long now = HarnessSupport.now();
        List<TaskRecord> childTasks = incrementalStore.inReadTransaction(
                new HarnessIncrementalStore.ReadTransactionAction<List<TaskRecord>>() {
                    @Override
                    public List<TaskRecord> execute(HarnessIncrementalStore.ReadContext ctx) {
                        return findTasksForWorkInTx(ctx, work);
                    }
                });
        List<BlockerNode> blockers = new ArrayList<BlockerNode>();
        for (TaskRecord task : childTasks) {
            if (task.getStatus() == TaskStatus.DONE || task.getStatus() == TaskStatus.CANCELLED) {
                continue;
            }
            BlockerExplanation child = gateway.explain(task.getTaskId());
            if (child != null && child.isBlocked()) {
                blockers.add(BlockerNode.builder()
                        .code("CHILD_TASK_BLOCKED")
                        .entityType(HarnessEntityIndex.TYPE_TASK)
                        .entityId(task.getTaskId())
                        .status(task.getStatus() == null ? null : task.getStatus().name())
                        .message(child.getSummary())
                        .remediationHint("Resolve blockers on child task " + task.getTaskId())
                        .children(child.getBlockers() == null
                                ? new ArrayList<BlockerNode>()
                                : new ArrayList<BlockerNode>(child.getBlockers()))
                        .build());
            } else {
                blockers.add(BlockerNode.builder()
                        .code("CHILD_TASK_INCOMPLETE")
                        .entityType(HarnessEntityIndex.TYPE_TASK)
                        .entityId(task.getTaskId())
                        .status(task.getStatus() == null ? null : task.getStatus().name())
                        .message("Child task " + task.getTaskId() + " is still " + task.getStatus())
                        .remediationHint("Complete or cancel task " + task.getTaskId())
                        .build());
            }
        }
        boolean blocked = !blockers.isEmpty();
        String summary = blocked
                ? "Work " + work.getWorkId() + " has " + blockers.size() + " blocking/incomplete child task(s)."
                : "Work " + work.getWorkId() + " has no active blockers.";
        BlockerNode root = BlockerNode.builder()
                .code(blocked ? "WORK_BLOCKED" : "WORK_CLEAR")
                .entityType(HarnessEntityIndex.TYPE_WORK)
                .entityId(work.getWorkId())
                .status(work.getStatus() == null ? null : work.getStatus().name())
                .message(summary)
                .children(blockers)
                .build();
        return BlockerExplanation.builder()
                .entityRef(work.getWorkId())
                .entityType(HarnessEntityIndex.TYPE_WORK)
                .entityId(work.getWorkId())
                .status(work.getStatus() == null ? null : work.getStatus().name())
                .blocked(blocked)
                .summary(summary)
                .explainedAtEpochMs(now)
                .root(root)
                .blockers(blockers)
                .build();
    }

    private TaskViewModel buildTaskView(HarnessIncrementalStore.ReadContext ctx,
                                        TaskRecord task,
                                        HarnessActor viewer,
                                        boolean gitLocked,
                                        boolean hasDocConflicts) {
        List<ExecutionRecord> executions = decodeList(
                ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_EXECUTION, task.getTaskId()), ExecutionRecord.class);
        ExecutionRecord activeExec = selectActiveOrLatestExecution(executions, task.getLastExecutionId());
        List<SubmissionRecord> submissions = decodeList(
                ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_SUBMISSION, task.getTaskId()), SubmissionRecord.class);
        SubmissionRecord latestSub = selectLatestSubmission(submissions, task.getSubmissionId());
        List<ExecutionReviewRecord> reviews = decodeList(
                ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_EXECUTION_REVIEW, task.getTaskId()), ExecutionReviewRecord.class);
        List<ContentPinnedConsentRecord> consents = decodeList(
                ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_CONSENT, task.getTaskId()), ContentPinnedConsentRecord.class);
        List<EscalationRecord> openEscalations = filterOpenEscalations(decodeList(
                ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_ESCALATION, task.getTaskId()), EscalationRecord.class));
        List<GateRunRecord> gateRuns = decodeList(
                ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_GATE_RUN, task.getTaskId()), GateRunRecord.class);
        List<HarnessEntityRecord> evidenceRows = ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_EVIDENCE, task.getTaskId());

        List<String> pendingWitnessGates = computePendingWitnessGates(task, latestSub, gateRuns);
        boolean reviewApproved = CapabilityEvaluator.hasApprovedReview(latestSub, reviews);
        boolean consentSatisfied = CapabilityEvaluator.hasMatchingConsent(latestSub, consents);
        List<CapabilityAvailability> capabilities = CapabilityEvaluator.evaluateTask(
                task, activeExec, latestSub, reviews, consents, openEscalations,
                pendingWitnessGates, viewer, contract, gitLocked, hasDocConflicts);

        boolean blocked = task.getStatus() == TaskStatus.BLOCKED
                || task.getStatus() == TaskStatus.WAITING
                || !openEscalations.isEmpty()
                || (activeExec != null && activeExec.getStatus() == ExecutionStatus.UNKNOWN);
        String blockedSummary = task.getBlockedReason();
        if (HarnessSupport.trimToNull(blockedSummary) == null && !openEscalations.isEmpty()) {
            blockedSummary = "Waiting on escalation " + openEscalations.get(0).getEscalationId();
        } else if (HarnessSupport.trimToNull(blockedSummary) == null && !pendingWitnessGates.isEmpty()) {
            blockedSummary = "Pending witness gates: " + pendingWitnessGates;
        }

        return TaskViewModel.builder()
                .taskId(task.getTaskId())
                .workId(task.getWorkId())
                .scopeKey(task.getScopeKey())
                .title(task.getTitle())
                .goal(task.getGoal())
                .status(task.getStatus())
                .presetId(task.getFrozenContract() != null
                        ? task.getFrozenContract().getPresetKey()
                        : HarnessRule.presetOf(task))
                .frozenContractPinned(task.getFrozenContract() != null)
                .activeExecutionId(activeExec == null ? null : activeExec.getExecutionId())
                .activeExecutionStatus(activeExec == null ? null : activeExec.getStatus())
                .activeWorkerId(activeExec == null ? null : activeExec.getWorkerId())
                .latestSubmissionId(latestSub == null ? null : latestSub.getSubmissionId())
                .latestSubmissionDigest(latestSub == null ? null : latestSub.getSubmissionDigest())
                .reviewApproved(reviewApproved)
                .consentSatisfied(consentSatisfied)
                .blocked(blocked)
                .blockedSummary(blockedSummary)
                .evidenceCount(evidenceRows.size())
                .openEscalationCount(openEscalations.size())
                .pendingGateCount(pendingWitnessGates.size())
                .pendingWitnessGates(pendingWitnessGates)
                .capabilities(capabilities)
                .version(task.getVersion())
                .createdAtEpochMs(task.getCreatedAtEpochMs())
                .updatedAtEpochMs(task.getUpdatedAtEpochMs())
                .build();
    }

    private WorkViewModel buildWorkView(HarnessIncrementalStore.ReadContext ctx,
                                        WorkRecord work,
                                        HarnessActor viewer,
                                        boolean gitLocked,
                                        boolean hasDocConflicts) {
        List<TaskRecord> tasks = findTasksForWorkInTx(ctx, work);
        int total = tasks.size();
        int completed = 0;
        int running = 0;
        int blocked = 0;
        int failed = 0;
        int openTasks = 0;
        int openEscalations = 0;
        List<String> taskIds = new ArrayList<String>(total);
        List<String> blockerSummaries = new ArrayList<String>();
        for (TaskRecord task : tasks) {
            taskIds.add(task.getTaskId());
            if (task.getStatus() == TaskStatus.DONE) {
                completed++;
            } else if (task.getStatus() != TaskStatus.CANCELLED) {
                openTasks++;
                if (task.getStatus() == TaskStatus.ACTIVE || task.getStatus() == TaskStatus.IN_REVIEW) {
                    running++;
                } else if (task.getStatus() == TaskStatus.BLOCKED || task.getStatus() == TaskStatus.WAITING) {
                    blocked++;
                    if (HarnessSupport.trimToNull(task.getBlockedReason()) != null) {
                        blockerSummaries.add(task.getTaskId() + ": " + task.getBlockedReason());
                    }
                }
            }
            List<EscalationRecord> escs = filterOpenEscalations(decodeList(
                    ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_ESCALATION, task.getTaskId()), EscalationRecord.class));
            openEscalations += escs.size();
            for (EscalationRecord esc : escs) {
                blockerSummaries.add(esc.getEscalationId() + ": " + esc.getQuestion());
            }
            List<ExecutionRecord> execs = decodeList(
                    ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_EXECUTION, task.getTaskId()), ExecutionRecord.class);
            ExecutionRecord latest = selectActiveOrLatestExecution(execs, task.getLastExecutionId());
            if (latest != null && latest.getStatus() == ExecutionStatus.FAILED) {
                failed++;
            }
        }
        double ratio = total == 0 ? 0.0d : ((double) completed) / ((double) total);
        return WorkViewModel.builder()
                .workId(work.getWorkId())
                .scopeKey(work.getScopeKey())
                .title(work.getTitle())
                .goal(work.getGoal())
                .status(work.getStatus())
                .version(work.getVersion())
                .totalTasks(total)
                .completedTasks(completed)
                .runningTasks(running)
                .blockedTasks(blocked)
                .failedTasks(failed)
                .openEscalations(openEscalations)
                .progressRatio(ratio)
                .taskIds(taskIds)
                .blockerSummaries(blockerSummaries)
                .capabilities(CapabilityEvaluator.evaluateWork(work, openTasks, openEscalations, viewer, gitLocked, hasDocConflicts))
                .createdAtEpochMs(work.getCreatedAtEpochMs())
                .updatedAtEpochMs(work.getUpdatedAtEpochMs())
                .build();
    }

    private List<String> computePendingWitnessGates(TaskRecord task, SubmissionRecord latestSub, List<GateRunRecord> gateRuns) {
        Set<String> required = new LinkedHashSet<String>();
        FrozenTaskContract frozen = task.getFrozenContract();
        if (frozen != null && frozen.getRequiredWitnessGates() != null) {
            required.addAll(frozen.getRequiredWitnessGates());
        } else if (contract != null) {
            Set<String> fromContract = contract.requiredWitnessGates(task, latestSub);
            if (fromContract != null) {
                required.addAll(fromContract);
            }
        }
        if (required.isEmpty()) {
            return new ArrayList<String>();
        }
        Set<String> passed = new LinkedHashSet<String>();
        for (GateRunRecord run : gateRuns) {
            if (run != null && run.isPassed() && run.getGateName() != null
                    && (latestSub == null || run.getSubmissionId() == null
                    || latestSub.getSubmissionId().equals(run.getSubmissionId()))) {
                passed.add(run.getGateName());
            }
        }
        List<String> pending = new ArrayList<String>();
        for (String gate : required) {
            if (!passed.contains(gate)) {
                pending.add(gate);
            }
        }
        return pending;
    }

    private List<TaskRecord> findTasksForWorkInTx(HarnessIncrementalStore.ReadContext ctx, WorkRecord work) {
        Map<String, TaskRecord> byId = new LinkedHashMap<String, TaskRecord>();
        if (work.getTaskIds() != null) {
            for (String taskId : work.getTaskIds()) {
                HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_TASK, taskId);
                if (row != null) {
                    TaskRecord t = row.decode(TaskRecord.class);
                    if (t != null) {
                        byId.put(t.getTaskId(), t);
                    }
                }
            }
        }
        for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_TASK, work.getScopeKey(), null)) {
            TaskRecord t = row.decode(TaskRecord.class);
            if (t != null && work.getWorkId().equals(t.getWorkId())) {
                byId.put(t.getTaskId(), t);
            }
        }
        return new ArrayList<TaskRecord>(byId.values());
    }

    static ExecutionRecord selectActiveOrLatestExecution(List<ExecutionRecord> executions, String lastExecutionId) {
        ExecutionRecord latest = null;
        for (ExecutionRecord exec : executions) {
            if (exec == null) {
                continue;
            }
            if (exec.getStatus() == ExecutionStatus.RUNNING || exec.getStatus() == ExecutionStatus.WAITING) {
                return exec;
            }
            if (lastExecutionId != null && lastExecutionId.equals(exec.getExecutionId())) {
                latest = exec;
            } else if (latest == null || exec.getUpdatedAtEpochMs() > latest.getUpdatedAtEpochMs()) {
                latest = exec;
            }
        }
        return latest;
    }

    static SubmissionRecord selectLatestSubmission(List<SubmissionRecord> submissions, String taskSubmissionId) {
        SubmissionRecord latest = null;
        for (SubmissionRecord sub : submissions) {
            if (sub == null) {
                continue;
            }
            if (taskSubmissionId != null && taskSubmissionId.equals(sub.getSubmissionId())) {
                return sub;
            }
            if (latest == null || sub.effectiveSubmissionVersion() > latest.effectiveSubmissionVersion()
                    || sub.getCreatedAtEpochMs() > latest.getCreatedAtEpochMs()) {
                latest = sub;
            }
        }
        return latest;
    }

    private static List<EscalationRecord> filterOpenEscalations(List<EscalationRecord> list) {
        List<EscalationRecord> open = new ArrayList<EscalationRecord>();
        for (EscalationRecord esc : list) {
            if (esc != null && esc.getStatus() == EscalationStatus.OPEN) {
                open.add(esc);
            }
        }
        return open;
    }

    static <T> List<T> decodeList(List<HarnessEntityRecord> rows, Class<T> type) {
        List<T> out = new ArrayList<T>(rows == null ? 0 : rows.size());
        if (rows == null) {
            return out;
        }
        for (HarnessEntityRecord row : rows) {
            if (row != null) {
                T decoded = row.decode(type);
                if (decoded != null) {
                    out.add(decoded);
                }
            }
        }
        return out;
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
