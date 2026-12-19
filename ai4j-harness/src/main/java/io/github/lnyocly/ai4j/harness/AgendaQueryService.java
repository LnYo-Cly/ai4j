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
 * Collaborator managing first-class {@link EscalationRecord} lifecycles,
 * dual-queue {@link SupervisoryAgenda} projections, and the recursive
 * {@link #explain(String)} blocker self-explanation engine.
 */
public final class AgendaQueryService {

    private final HarnessStore store;
    private final HarnessContract contract;
    private final HarnessEventJournal eventJournal;
    private final HarnessProjectionEngine projectionEngine;
    private final HarnessLeaseCoordinator leaseCoordinator;
    private final HarnessActor defaultActor;

    public AgendaQueryService(HarnessStore store,
                              HarnessContract contract,
                              HarnessEventJournal eventJournal,
                              HarnessProjectionEngine projectionEngine,
                              HarnessLeaseCoordinator leaseCoordinator,
                              HarnessActor defaultActor) {
        this.store = store;
        this.contract = contract == null ? HarnessContract.builder().build() : contract;
        this.eventJournal = eventJournal;
        this.projectionEngine = projectionEngine;
        this.leaseCoordinator = leaseCoordinator;
        this.defaultActor = HarnessSupport.normalizeActor(defaultActor, HarnessActor.agent("harness-agent"));
    }

    public EscalationRecord escalate(HarnessEscalateSpec spec, HarnessActor actor) {
        if (spec == null) {
            throw new HarnessValidationException("escalation specification is required");
        }
        final String question = HarnessSupport.requireText(spec.getQuestion(), "escalation question");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        final String escalationId = HarnessSupport.valueOrGenerated(spec.getEscalationId(), "esc_");

        return HarnessIncrementalAccess.of(store).inWriteTransaction(ctx -> {
            if (ctx.entityExists(HarnessEntityIndex.TYPE_ESCALATION, escalationId)) {
                throw new HarnessConflictException("escalation already exists: " + escalationId);
            }
            String taskId = HarnessSupport.trimToNull(spec.getTaskId());
            String executionId = HarnessSupport.trimToNull(spec.getExecutionId());
            String scopeKey = HarnessSupport.normalizeScope(spec.getScopeKey());

            HarnessEntityRecord taskRow = null;
            TaskRecord task = null;
            HarnessEntityRecord execRow = null;
            ExecutionRecord execution = null;
            if (executionId != null) {
                execRow = ctx.getEntity(HarnessEntityIndex.TYPE_EXECUTION, executionId);
                execution = execRow == null ? null : execRow.decode(ExecutionRecord.class);
                if (execution == null) {
                    throw new HarnessValidationException("execution not found: " + executionId);
                }
                if (taskId == null) {
                    taskId = execution.getTaskId();
                } else if (execution.getTaskId() != null && !taskId.equals(execution.getTaskId())) {
                    throw new HarnessConflictException("escalation task does not belong to execution: " + executionId);
                }
                HarnessSupport.assertCompatibleScope(scopeKey, execution.getScopeKey(),
                        "escalation and execution scopes must match");
                if (scopeKey == null) {
                    scopeKey = execution.getScopeKey();
                }
            }
            if (taskId != null) {
                taskRow = ctx.getEntity(HarnessEntityIndex.TYPE_TASK, taskId);
                task = taskRow == null ? null : taskRow.decode(TaskRecord.class);
                if (task == null) {
                    throw new HarnessValidationException("task not found: " + taskId);
                }
                HarnessSupport.assertCompatibleScope(scopeKey, task.getScopeKey(),
                        "escalation and task scopes must match");
                if (scopeKey == null) {
                    scopeKey = task.getScopeKey();
                }
            }

            long now = HarnessSupport.now();
            String waitId = null;
            if (spec.isCreateWait() && execution != null
                    && (execution.getStatus() == ExecutionStatus.READY
                    || execution.getStatus() == ExecutionStatus.RUNNING
                    || execution.getStatus() == ExecutionStatus.WAITING)
                    && (task == null || (!TaskStatus.DONE.equals(task.getStatus())
                    && !TaskStatus.CANCELLED.equals(task.getStatus())
                    && !TaskStatus.BLOCKED.equals(task.getStatus())
                    && !TaskStatus.IN_REVIEW.equals(task.getStatus())))) {
                waitId = HarnessSupport.valueOrGenerated(null, "wait_");
                Map<String, Object> waitPayload = new LinkedHashMap<String, Object>();
                waitPayload.put("escalationId", escalationId);
                waitPayload.put("question", question);
                waitPayload.put("options", HarnessSupport.copyList(spec.getOptions()));
                waitPayload.put("recommend", spec.getRecommend());
                waitPayload.put("reason", spec.getReason());
                waitPayload.put("targetActorId", HarnessSupport.trimToNull(spec.getTargetActorId()));
                WaitRecord wait = WaitRecord.builder()
                        .waitId(waitId).executionId(executionId).taskId(taskId)
                        .type(WaitType.ESCALATION).status(WaitStatus.OPEN)
                        .externalKey(escalationId).createdAtEpochMs(now).payload(waitPayload).build();
                HarnessEntityRecord waitEntity = HarnessEntityIndex.fromWait(
                        ctx.getTenantId(), ctx.getHarnessId(), wait);
                ctx.insertEntity(waitEntity);
                String actorKey = HarnessSupport.actorKey(effectiveActor, defaultActor);
                ctx.appendEvent("wait.created", HarnessEntityIndex.TYPE_WAIT, waitId, 1L, actorKey,
                        HarnessSupport.mapOf("taskId", taskId, "executionId", executionId,
                                "escalationId", escalationId, "type", WaitType.ESCALATION),
                        waitEntity.getPayloadJson(), null);
                long expectedExecVer = execRow.getEntityVersion();
                long nextExecVer = Math.max(Math.max(1L, execution.getVersion()) + 1L, expectedExecVer + 1L);
                execution.setWaitId(waitId);
                execution.setUpdatedAtEpochMs(now);
                execution.setVersion(nextExecVer);
                HarnessEntityRecord updatedExec = HarnessEntityIndex.fromExecution(
                        ctx.getTenantId(), ctx.getHarnessId(), execution);
                updatedExec.setEntityVersion(nextExecVer);
                ctx.updateEntityOptimistic(updatedExec, expectedExecVer);
                ctx.appendEvent("execution.waiting_escalation", HarnessEntityIndex.TYPE_EXECUTION,
                        executionId, nextExecVer, actorKey,
                        HarnessSupport.mapOf("taskId", taskId, "waitId", waitId, "escalationId", escalationId),
                        updatedExec.getPayloadJson(), null);
                if (task != null) {
                    long expectedTaskVer = taskRow.getEntityVersion();
                    task.setStatus(TaskStatus.WAITING);
                    task.setUpdatedAtEpochMs(now);
                    task.setVersion(task.getVersion() + 1L);
                    HarnessEntityRecord updatedTask = HarnessEntityIndex.fromTask(
                            ctx.getTenantId(), ctx.getHarnessId(), task);
                    updatedTask.setEntityVersion(Math.max(task.getVersion(), expectedTaskVer + 1L));
                    ctx.updateEntityOptimistic(updatedTask, expectedTaskVer);
                    ctx.appendEvent("task.escalated", HarnessEntityIndex.TYPE_TASK,
                            taskId, updatedTask.getEntityVersion(), actorKey,
                            HarnessSupport.mapOf("escalationId", escalationId, "waitId", waitId,
                                    "status", TaskStatus.WAITING),
                            updatedTask.getPayloadJson(), null);
                }
            } else if (task != null && (TaskStatus.PLANNED.equals(task.getStatus())
                    || TaskStatus.ACTIVE.equals(task.getStatus()))) {
                long expectedTaskVer = taskRow.getEntityVersion();
                task.setStatus(TaskStatus.BLOCKED);
                task.setBlockedReason("ESCALATION: " + question);
                task.setUpdatedAtEpochMs(now);
                task.setVersion(task.getVersion() + 1L);
                HarnessEntityRecord updatedTask = HarnessEntityIndex.fromTask(
                        ctx.getTenantId(), ctx.getHarnessId(), task);
                updatedTask.setEntityVersion(Math.max(task.getVersion(), expectedTaskVer + 1L));
                ctx.updateEntityOptimistic(updatedTask, expectedTaskVer);
                ctx.appendEvent("task.escalated", HarnessEntityIndex.TYPE_TASK,
                        taskId, updatedTask.getEntityVersion(),
                        HarnessSupport.actorKey(effectiveActor, defaultActor),
                        HarnessSupport.mapOf("escalationId", escalationId, "status", TaskStatus.BLOCKED),
                        updatedTask.getPayloadJson(), null);
            }

            EscalationRecord record = EscalationRecord.builder()
                    .escalationId(escalationId).scopeKey(scopeKey).taskId(taskId).executionId(executionId)
                    .waitId(waitId).targetActorId(HarnessSupport.trimToNull(spec.getTargetActorId()))
                    .requester(HarnessSupport.copyActor(effectiveActor)).question(question)
                    .options(HarnessSupport.copyList(spec.getOptions())).recommend(spec.getRecommend())
                    .reason(spec.getReason()).status(EscalationStatus.OPEN).createdAtEpochMs(now).version(1L)
                    .metadata(HarnessSupport.copyMap(spec.getMetadata())).build();
            HarnessEntityRecord escEntity = HarnessEntityIndex.fromEscalation(
                    ctx.getTenantId(), ctx.getHarnessId(), record);
            ctx.insertEntity(escEntity);
            ctx.appendEvent("escalation.created", HarnessEntityIndex.TYPE_ESCALATION, escalationId, 1L,
                    HarnessSupport.actorKey(effectiveActor, defaultActor),
                    HarnessSupport.mapOf("taskId", taskId, "executionId", executionId,
                            "waitId", waitId, "question", question, "targetActorId", record.getTargetActorId()),
                    escEntity.getPayloadJson(), null);
            return record.copy();
        });
    }

    public EscalationRecord answerEscalation(String escalationId,
                                             String answer,
                                             String selectedOption,
                                             String rationale,
                                             HarnessActor actor) {
        final String id = HarnessSupport.requireText(escalationId, "escalation id");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        if (!effectiveActor.isPrivilegedSupervisor(true)) {
            throw new HarnessValidationException("an Agent/Worker/unknown actor cannot rule on an Escalation; human/owner supervisor required");
        }
        if (HarnessSupport.trimToNull(answer) == null && HarnessSupport.trimToNull(selectedOption) == null) {
            throw new HarnessValidationException("escalation answer or selectedOption is required");
        }
        return HarnessIncrementalAccess.of(store).inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<EscalationRecord>() {
                    @Override
                    public EscalationRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                            HarnessEntityRecord escRow = ctx.getEntity(HarnessEntityIndex.TYPE_ESCALATION, id);
                            EscalationRecord esc = escRow == null ? null : escRow.decode(EscalationRecord.class);
                            if (esc == null) {
                                throw new HarnessValidationException("escalation not found: " + id);
                            }
                            if (esc.getStatus() != EscalationStatus.OPEN) {
                                throw new HarnessConflictException("escalation is not OPEN: " + id + " (" + esc.getStatus() + ")");
                            }
                            long now = HarnessSupport.now();
                            long expectedEscVer = escRow.getEntityVersion();
                            esc.setStatus(EscalationStatus.ANSWERED);
                            esc.setAnswer(answer);
                            esc.setSelectedOption(selectedOption);
                            esc.setRulingRationale(rationale);
                            esc.setAnsweredBy(HarnessSupport.copyActor(effectiveActor));
                            esc.setAnsweredAtEpochMs(now);
                            esc.setVersion(Math.max(1L, esc.getVersion()) + 1L);
                            HarnessEntityRecord updatedEsc = HarnessEntityIndex.fromEscalation(
                                    ctx.getTenantId(), ctx.getHarnessId(), esc);
                            updatedEsc.setEntityVersion(Math.max(esc.getVersion(), expectedEscVer + 1L));
                            ctx.updateEntityOptimistic(updatedEsc, expectedEscVer);

                            String actorKey = HarnessSupport.actorKey(effectiveActor, defaultActor);
                            if (esc.getWaitId() != null) {
                                HarnessEntityRecord waitRow = ctx.getEntity(HarnessEntityIndex.TYPE_WAIT, esc.getWaitId());
                                WaitRecord wait = waitRow == null ? null : waitRow.decode(WaitRecord.class);
                                if (wait != null && WaitStatus.OPEN.equals(wait.getStatus())) {
                                    wait.setStatus(WaitStatus.DELIVERED);
                                    wait.setResolvedAtEpochMs(now);
                                    Map<String, Object> waitPayload = wait.getPayload() == null
                                            ? new LinkedHashMap<String, Object>() : wait.getPayload();
                                    Map<String, Object> delivery = new LinkedHashMap<String, Object>();
                                    delivery.put("escalationId", id);
                                    delivery.put("answer", answer);
                                    delivery.put("selectedOption", selectedOption);
                                    delivery.put("rationale", rationale);
                                    waitPayload.put("delivery", delivery);
                                    wait.setPayload(waitPayload);
                                    HarnessEntityRecord updatedWait = HarnessEntityIndex.fromWait(
                                            ctx.getTenantId(), ctx.getHarnessId(), wait);
                                    updatedWait.setEntityVersion(waitRow.getEntityVersion() + 1L);
                                    ctx.updateEntityOptimistic(updatedWait, waitRow.getEntityVersion());
                                    ctx.appendEvent("wait.delivered", HarnessEntityIndex.TYPE_WAIT,
                                            wait.getWaitId(), updatedWait.getEntityVersion(), actorKey,
                                            HarnessSupport.mapOf("escalationId", id, "executionId", wait.getExecutionId()),
                                            updatedWait.getPayloadJson(), null);

                                    String wakeupId = HarnessSupport.valueOrGenerated(null, "wakeup_");
                                    WakeupRecord wakeup = WakeupRecord.builder()
                                            .wakeupId(wakeupId)
                                            .waitId(wait.getWaitId())
                                            .executionId(wait.getExecutionId())
                                            .type(wait.getType())
                                            .dueAtEpochMs(wait.getDueAtEpochMs())
                                            .deliveredAtEpochMs(now)
                                            .payload(HarnessSupport.copyMap(waitPayload))
                                            .build();
                                    HarnessEntityRecord wakeupEntity = HarnessEntityIndex.fromWakeup(
                                            ctx.getTenantId(), ctx.getHarnessId(), wakeup);
                                    ctx.insertEntity(wakeupEntity);
                                    ctx.appendEvent("wakeup.created", HarnessEntityIndex.TYPE_WAKEUP,
                                            wakeupId, 1L, actorKey,
                                            HarnessSupport.mapOf("waitId", wait.getWaitId(),
                                                    "executionId", wait.getExecutionId(), "escalationId", id),
                                            wakeupEntity.getPayloadJson(), null);

                                    HarnessEntityRecord execRow = wait.getExecutionId() == null
                                            ? null : ctx.getEntity(HarnessEntityIndex.TYPE_EXECUTION, wait.getExecutionId());
                                    ExecutionRecord execution = execRow == null ? null : execRow.decode(ExecutionRecord.class);
                                    if (execution != null && (ExecutionStatus.WAITING.equals(execution.getStatus())
                                            || ExecutionStatus.READY.equals(execution.getStatus()))) {
                                        List<WaitRecord> remainingWaits = HarnessProjectionEngine.openWaits(
                                                ctx, wait.getExecutionId());
                                        WaitRecord representative = remainingWaits.isEmpty() ? null : remainingWaits.get(0);
                                        if (representative == null) {
                                            execution.setStatus(ExecutionStatus.READY);
                                            execution.setWaitId(null);
                                            execution.setOperationId(null);
                                        } else {
                                            execution.setStatus(ExecutionStatus.WAITING);
                                            execution.setWaitId(representative.getWaitId());
                                            execution.setOperationId(representative.getOperationId());
                                        }
                                        execution.setUpdatedAtEpochMs(now);
                                        execution.setVersion(execution.getVersion() + 1L);
                                        HarnessEntityRecord updatedExec = HarnessEntityIndex.fromExecution(
                                                ctx.getTenantId(), ctx.getHarnessId(), execution);
                                        updatedExec.setEntityVersion(Math.max(execution.getVersion(),
                                                execRow.getEntityVersion() + 1L));
                                        ctx.updateEntityOptimistic(updatedExec, execRow.getEntityVersion());
                                        ctx.appendEvent("execution.resumed", HarnessEntityIndex.TYPE_EXECUTION,
                                                execution.getExecutionId(), updatedExec.getEntityVersion(), actorKey,
                                                HarnessSupport.mapOf("escalationId", id, "waitId", wait.getWaitId(),
                                                        "status", execution.getStatus()),
                                                updatedExec.getPayloadJson(), null);
                                    }
                                }
                            }

                            if (esc.getTaskId() != null) {
                                HarnessEntityRecord taskRow = ctx.getEntity(HarnessEntityIndex.TYPE_TASK, esc.getTaskId());
                                TaskRecord task = taskRow == null ? null : taskRow.decode(TaskRecord.class);
                                if (task != null && (TaskStatus.BLOCKED.equals(task.getStatus())
                                        || TaskStatus.WAITING.equals(task.getStatus()))) {
                                    boolean otherOpenEsc = hasOpenEscalationForTask(ctx, esc.getTaskId(), id);
                                    boolean otherOpenWait = esc.getExecutionId() != null
                                            && !HarnessProjectionEngine.openWaits(ctx, esc.getExecutionId()).isEmpty();
                                    if (!otherOpenEsc && !otherOpenWait) {
                                        task.setStatus(TaskStatus.ACTIVE);
                                        task.setBlockedReason(null);
                                        task.setUpdatedAtEpochMs(now);
                                        task.setVersion(task.getVersion() + 1L);
                                        HarnessEntityRecord updatedTask = HarnessEntityIndex.fromTask(
                                                ctx.getTenantId(), ctx.getHarnessId(), task);
                                        updatedTask.setEntityVersion(Math.max(task.getVersion(),
                                                taskRow.getEntityVersion() + 1L));
                                        ctx.updateEntityOptimistic(updatedTask, taskRow.getEntityVersion());
                                        ctx.appendEvent("task.resumed", HarnessEntityIndex.TYPE_TASK,
                                                task.getTaskId(), updatedTask.getEntityVersion(), actorKey,
                                                HarnessSupport.mapOf("escalationId", id, "status", TaskStatus.ACTIVE),
                                                updatedTask.getPayloadJson(), null);
                                    }
                                }
                            }

                            ctx.appendEvent("escalation.answered", HarnessEntityIndex.TYPE_ESCALATION, id,
                                    updatedEsc.getEntityVersion(), actorKey,
                                    HarnessSupport.mapOf("selectedOption", selectedOption, "answer", answer),
                                    updatedEsc.getPayloadJson(), null);
                            return esc.copy();
                        }
                    });
    }

    public EscalationRecord followUpEscalation(String escalationId,
                                               String followUpNotes,
                                               HarnessActor actor) {
        final String id = HarnessSupport.requireText(escalationId, "escalation id");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return HarnessIncrementalAccess.of(store).inWriteTransaction(ctx -> {
            HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_ESCALATION, id);
            EscalationRecord esc = row == null ? null : row.decode(EscalationRecord.class);
            if (esc == null) {
                throw new HarnessValidationException("escalation not found: " + id);
            }
            if (esc.getStatus() == EscalationStatus.RESOLVED) {
                return esc.copy();
            }
            if (esc.getStatus() != EscalationStatus.ANSWERED) {
                throw new HarnessConflictException("only ANSWERED escalations can be followed up: " + id);
            }
            long now = HarnessSupport.now();
            long expectedVer = row.getEntityVersion();
            esc.setStatus(EscalationStatus.RESOLVED);
            esc.setFollowUpNotes(followUpNotes);
            esc.setFollowedUpBy(HarnessSupport.copyActor(effectiveActor));
            esc.setFollowedUpAtEpochMs(now);
            esc.setVersion(Math.max(1L, esc.getVersion()) + 1L);
            HarnessEntityRecord updated = HarnessEntityIndex.fromEscalation(
                    ctx.getTenantId(), ctx.getHarnessId(), esc);
            updated.setEntityVersion(Math.max(esc.getVersion(), expectedVer + 1L));
            ctx.updateEntityOptimistic(updated, expectedVer);
            ctx.appendEvent("escalation.followed_up", HarnessEntityIndex.TYPE_ESCALATION, id,
                    updated.getEntityVersion(), HarnessSupport.actorKey(effectiveActor, defaultActor),
                    HarnessSupport.mapOf("notes", followUpNotes), updated.getPayloadJson(), null);
            return esc.copy();
        });
    }

    public EscalationRecord getEscalation(String escalationId) {
        String id = HarnessSupport.requireText(escalationId, "escalation id");
        HarnessEntityRecord row = HarnessIncrementalAccess.of(store)
                .getEntity(HarnessEntityIndex.TYPE_ESCALATION, id);
        EscalationRecord esc = row == null ? null : row.decode(EscalationRecord.class);
        return esc == null ? null : esc.copy();
    }

    public List<EscalationRecord> listEscalations(String scopeKey) {
        List<HarnessEntityRecord> rows = HarnessIncrementalAccess.of(store)
                .listEntitiesByType(HarnessEntityIndex.TYPE_ESCALATION, scopeKey, null);
        List<EscalationRecord> result = new ArrayList<EscalationRecord>(rows.size());
        for (HarnessEntityRecord row : rows) {
            EscalationRecord esc = row == null ? null : row.decode(EscalationRecord.class);
            if (esc != null && HarnessSupport.visibleScope(esc.getScopeKey(), scopeKey)) {
                result.add(esc.copy());
            }
        }
        return result;
    }

    public SupervisoryAgenda projectAgenda(String actorId, String scopeKey) {
        final String normalizedActor = HarnessSupport.trimToNull(actorId);
        final String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        return HarnessIncrementalAccess.of(store).inReadTransaction(
                new HarnessIncrementalStore.ReadTransactionAction<SupervisoryAgenda>() {
                    @Override
                    public SupervisoryAgenda execute(HarnessIncrementalStore.ReadContext ctx) {
                            List<AgendaItem> awaiting = new ArrayList<AgendaItem>();
                            List<AgendaItem> answered = new ArrayList<AgendaItem>();
                            Set<String> escalationWaitIds = new LinkedHashSet<String>();

                            List<HarnessEntityRecord> escRows = new ArrayList<HarnessEntityRecord>();
                            escRows.addAll(ctx.listEntitiesByType(
                                    HarnessEntityIndex.TYPE_ESCALATION, normalizedScope, EscalationStatus.OPEN.name()));
                            escRows.addAll(ctx.listEntitiesByType(
                                    HarnessEntityIndex.TYPE_ESCALATION, normalizedScope, EscalationStatus.ANSWERED.name()));
                            for (HarnessEntityRecord row : escRows) {
                                EscalationRecord esc = row == null ? null : row.decode(EscalationRecord.class);
                                if (esc == null || !HarnessSupport.visibleScope(esc.getScopeKey(), normalizedScope)) {
                                    continue;
                                }
                                if (esc.getWaitId() != null) {
                                    escalationWaitIds.add(esc.getWaitId());
                                }
                                if (!matchesActorTarget(normalizedActor, esc.getTargetActorId())) {
                                    continue;
                                }
                                if (esc.getStatus() == EscalationStatus.OPEN) {
                                    awaiting.add(AgendaItem.builder()
                                            .itemId(esc.getEscalationId())
                                            .kind(AgendaItemKind.ESCALATION)
                                            .scopeKey(esc.getScopeKey())
                                            .taskId(esc.getTaskId())
                                            .executionId(esc.getExecutionId())
                                            .waitId(esc.getWaitId())
                                            .escalationId(esc.getEscalationId())
                                            .targetActorId(esc.getTargetActorId())
                                            .title("Escalation awaiting ruling")
                                            .question(esc.getQuestion())
                                            .options(HarnessSupport.copyList(esc.getOptions()))
                                            .recommend(esc.getRecommend())
                                            .reason(esc.getReason())
                                            .status(esc.getStatus().name())
                                            .createdAtEpochMs(esc.getCreatedAtEpochMs())
                                            .updatedAtEpochMs(esc.getCreatedAtEpochMs())
                                            .build());
                                } else if (esc.getStatus() == EscalationStatus.ANSWERED) {
                                    answered.add(AgendaItem.builder()
                                            .itemId(esc.getEscalationId())
                                            .kind(AgendaItemKind.ESCALATION)
                                            .scopeKey(esc.getScopeKey())
                                            .taskId(esc.getTaskId())
                                            .executionId(esc.getExecutionId())
                                            .waitId(esc.getWaitId())
                                            .escalationId(esc.getEscalationId())
                                            .targetActorId(esc.getTargetActorId())
                                            .title("Escalation answered; pending follow-up")
                                            .question(esc.getQuestion())
                                            .options(HarnessSupport.copyList(esc.getOptions()))
                                            .recommend(esc.getRecommend())
                                            .reason(esc.getReason())
                                            .answer(esc.getAnswer())
                                            .selectedOption(esc.getSelectedOption())
                                            .status(esc.getStatus().name())
                                            .createdAtEpochMs(esc.getCreatedAtEpochMs())
                                            .updatedAtEpochMs(esc.getAnsweredAtEpochMs())
                                            .build());
                                }
                            }

                            List<HarnessEntityRecord> waitRows = new ArrayList<HarnessEntityRecord>();
                            waitRows.addAll(ctx.listEntitiesByType(
                                    HarnessEntityIndex.TYPE_WAIT, null, WaitStatus.OPEN.name()));
                            waitRows.addAll(ctx.listEntitiesByType(
                                    HarnessEntityIndex.TYPE_WAIT, null, WaitStatus.DELIVERED.name()));
                            for (HarnessEntityRecord row : waitRows) {
                                WaitRecord wait = row == null ? null : row.decode(WaitRecord.class);
                                if (wait == null || escalationWaitIds.contains(wait.getWaitId())) {
                                    continue;
                                }
                                if (wait.getType() != WaitType.APPROVAL && wait.getType() != WaitType.USER_INPUT) {
                                    continue;
                                }
                                ExecutionRecord execution = wait.getExecutionId() == null
                                        ? null : ctx.getEntityAs(
                                        HarnessEntityIndex.TYPE_EXECUTION, wait.getExecutionId(), ExecutionRecord.class);
                                String waitScope = execution == null ? null : execution.getScopeKey();
                                if (!HarnessSupport.visibleScope(waitScope, normalizedScope)) {
                                    continue;
                                }
                                AgendaItemKind kind = wait.getType() == WaitType.APPROVAL
                                        ? AgendaItemKind.APPROVAL_WAIT : AgendaItemKind.USER_INPUT_WAIT;
                                if (wait.getStatus() == WaitStatus.OPEN) {
                                    awaiting.add(AgendaItem.builder()
                                            .itemId(wait.getWaitId())
                                            .kind(kind)
                                            .scopeKey(waitScope)
                                            .taskId(wait.getTaskId())
                                            .executionId(wait.getExecutionId())
                                            .waitId(wait.getWaitId())
                                            .title(wait.getType() == WaitType.APPROVAL
                                                    ? "Tool approval requested" : "User input requested")
                                            .question(wait.getExternalKey())
                                            .status(wait.getStatus().name())
                                            .createdAtEpochMs(wait.getCreatedAtEpochMs())
                                            .updatedAtEpochMs(wait.getCreatedAtEpochMs())
                                            .build());
                                } else if (wait.getStatus() == WaitStatus.DELIVERED
                                        && execution != null && execution.getStatus() == ExecutionStatus.READY) {
                                    answered.add(AgendaItem.builder()
                                            .itemId(wait.getWaitId())
                                            .kind(kind)
                                            .scopeKey(waitScope)
                                            .taskId(wait.getTaskId())
                                            .executionId(wait.getExecutionId())
                                            .waitId(wait.getWaitId())
                                            .title("Delivered wait pending execution resume")
                                            .question(wait.getExternalKey())
                                            .status(wait.getStatus().name())
                                            .createdAtEpochMs(wait.getCreatedAtEpochMs())
                                            .updatedAtEpochMs(wait.getResolvedAtEpochMs())
                                            .build());
                                }
                            }

                            List<HarnessEntityRecord> inReviewTasks = ctx.listEntitiesByType(
                                    HarnessEntityIndex.TYPE_TASK, normalizedScope, TaskStatus.IN_REVIEW.name());
                            for (HarnessEntityRecord row : inReviewTasks) {
                                TaskRecord task = row == null ? null : row.decode(TaskRecord.class);
                                if (task == null || task.getStatus() != TaskStatus.IN_REVIEW
                                        || !HarnessSupport.visibleScope(task.getScopeKey(), normalizedScope)) {
                                    continue;
                                }
                                SubmissionRecord submission = task.getSubmissionId() == null
                                        ? null : ctx.getEntityAs(HarnessEntityIndex.TYPE_SUBMISSION,
                                        task.getSubmissionId(), SubmissionRecord.class);
                                if (submission == null) {
                                    continue;
                                }
                                boolean needsConsent = FrozenTaskContract.effectiveRequiresContentPinnedConsent(contract, task, submission)
                                        || GovernanceReviewService.hasExecutionReviews(ctx, submission.getSubmissionId());
                                if (!needsConsent) {
                                    continue;
                                }
                                ContentPinnedConsentRecord consent = GovernanceReviewService.latestConsentForSubmission(
                                        ctx, submission.getSubmissionId());
                                if (consent == null || !consent.isApproved()) {
                                    awaiting.add(AgendaItem.builder()
                                            .itemId("consent_pending:" + submission.getSubmissionId())
                                            .kind(AgendaItemKind.PENDING_CONSENT)
                                            .scopeKey(task.getScopeKey())
                                            .taskId(task.getTaskId())
                                            .executionId(submission.getExecutionId())
                                            .submissionId(submission.getSubmissionId())
                                            .title("Submission awaiting ContentPinnedConsent: " + task.getTitle())
                                            .question(submission.getCompletionClaim())
                                            .status("PENDING_CONSENT")
                                            .createdAtEpochMs(submission.getCreatedAtEpochMs())
                                            .updatedAtEpochMs(task.getUpdatedAtEpochMs())
                                            .build());
                                }
                            }

                            List<HarnessEntityRecord> unknownExecs = ctx.listEntitiesByType(
                                    HarnessEntityIndex.TYPE_EXECUTION, normalizedScope, ExecutionStatus.UNKNOWN.name());
                            for (HarnessEntityRecord row : unknownExecs) {
                                ExecutionRecord execution = row == null ? null : row.decode(ExecutionRecord.class);
                                if (execution == null || execution.getStatus() != ExecutionStatus.UNKNOWN
                                        || !HarnessSupport.visibleScope(execution.getScopeKey(), normalizedScope)) {
                                    continue;
                                }
                                awaiting.add(AgendaItem.builder()
                                        .itemId("unknown:" + execution.getExecutionId())
                                        .kind(AgendaItemKind.UNKNOWN_EXECUTION)
                                        .scopeKey(execution.getScopeKey())
                                        .taskId(execution.getTaskId())
                                        .executionId(execution.getExecutionId())
                                        .title("Execution requires reconciliation")
                                        .reason(execution.getError())
                                        .status(ExecutionStatus.UNKNOWN.name())
                                        .createdAtEpochMs(execution.getCreatedAtEpochMs())
                                        .updatedAtEpochMs(execution.getUpdatedAtEpochMs())
                                        .build());
                            }

                            Comparator<AgendaItem> order = new Comparator<AgendaItem>() {
                                @Override
                                public int compare(AgendaItem left, AgendaItem right) {
                                    int byTime = Long.compare(left.getCreatedAtEpochMs(), right.getCreatedAtEpochMs());
                                    return byTime != 0 ? byTime : String.valueOf(left.getItemId())
                                            .compareTo(String.valueOf(right.getItemId()));
                                }
                            };
                            Collections.sort(awaiting, order);
                            Collections.sort(answered, order);
                            SurfaceOverlapReport overlapReport =
                                    TaskSurfaceOverlapEngine.computeAgendaOverlapsInContext(ctx, normalizedScope);

                            return SupervisoryAgenda.builder()
                                    .actorId(normalizedActor)
                                    .scopeKey(normalizedScope)
                                    .generatedAtEpochMs(HarnessSupport.now())
                                    .awaitingRuling(awaiting)
                                    .answeredPendingFollowUp(answered)
                                    .surfaceOverlaps(overlapReport.getOverlaps())
                                    .surfaceOverlapsTruncated(overlapReport.isTruncated())
                                    .build();
                        }
                    });
    }

    public BlockerExplanation explain(String entityRef) {
        final String ref = HarnessSupport.requireText(entityRef, "entityRef");
        return HarnessIncrementalAccess.of(store).inReadTransaction(ctx -> explainInContext(ctx, ref));
    }

    private BlockerExplanation explainInContext(HarnessIncrementalStore.ReadContext ctx, String ref) {
        String explicitType = null;
        String id = ref;
        int colon = ref.indexOf(':');
        if (colon > 0 && colon < ref.length() - 1) {
            explicitType = ref.substring(0, colon).trim().toUpperCase();
            id = ref.substring(colon + 1).trim();
        }
        String resolvedType = explicitType;
        if (resolvedType == null) {
            if (ctx.entityExists(HarnessEntityIndex.TYPE_TASK, id)) resolvedType = "TASK";
            else if (ctx.entityExists(HarnessEntityIndex.TYPE_EXECUTION, id)) resolvedType = "EXECUTION";
            else if (ctx.entityExists(HarnessEntityIndex.TYPE_SUBMISSION, id)) resolvedType = "SUBMISSION";
            else if (ctx.entityExists(HarnessEntityIndex.TYPE_ESCALATION, id)) resolvedType = "ESCALATION";
            else if (ctx.entityExists(HarnessEntityIndex.TYPE_DECISION, id)) resolvedType = "DECISION";
            else if (ctx.entityExists(HarnessEntityIndex.TYPE_FACT, id)) resolvedType = "FACT";
        }
        if (resolvedType == null) {
            throw new HarnessValidationException("entity not found for explain: " + ref);
        }

        Set<String> visited = new LinkedHashSet<String>();
        BlockerNode root;
        String status;
        if ("TASK".equals(resolvedType)) {
            TaskRecord task = ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, id, TaskRecord.class);
            if (task == null) throw new HarnessValidationException("task not found: " + id);
            status = task.getStatus() == null ? null : task.getStatus().name();
            root = explainTaskNode(ctx, task, visited);
        } else if ("EXECUTION".equals(resolvedType)) {
            ExecutionRecord execution = ctx.getEntityAs(HarnessEntityIndex.TYPE_EXECUTION, id, ExecutionRecord.class);
            if (execution == null) throw new HarnessValidationException("execution not found: " + id);
            status = execution.getStatus() == null ? null : execution.getStatus().name();
            root = explainExecutionNode(ctx, execution);
        } else if ("SUBMISSION".equals(resolvedType)) {
            SubmissionRecord submission = ctx.getEntityAs(HarnessEntityIndex.TYPE_SUBMISSION, id, SubmissionRecord.class);
            if (submission == null) throw new HarnessValidationException("submission not found: " + id);
            status = "SUBMITTED";
            root = explainSubmissionNode(ctx, submission);
        } else if ("ESCALATION".equals(resolvedType)) {
            EscalationRecord esc = ctx.getEntityAs(HarnessEntityIndex.TYPE_ESCALATION, id, EscalationRecord.class);
            if (esc == null) throw new HarnessValidationException("escalation not found: " + id);
            status = esc.getStatus() == null ? null : esc.getStatus().name();
            root = explainEscalationNode(esc);
        } else if ("DECISION".equals(resolvedType)) {
            DecisionRecord decision = ctx.getEntityAs(HarnessEntityIndex.TYPE_DECISION, id, DecisionRecord.class);
            if (decision == null) throw new HarnessValidationException("decision not found: " + id);
            status = decision.getStatus() == null ? null : decision.getStatus().name();
            root = explainDecisionNode(decision);
        } else if ("FACT".equals(resolvedType)) {
            FactRecord fact = ctx.getEntityAs(HarnessEntityIndex.TYPE_FACT, id, FactRecord.class);
            if (fact == null) throw new HarnessValidationException("fact not found: " + id);
            status = fact.isValid() ? "VALID" : "INVALIDATED";
            root = explainFactNode(fact);
        } else {
            throw new HarnessValidationException("unsupported entityRef type for explain: " + resolvedType);
        }

        List<BlockerNode> leafBlockers = new ArrayList<BlockerNode>();
        collectLeafBlockers(root, leafBlockers);
        boolean blocked = !leafBlockers.isEmpty();
        String summary = blocked
                ? leafBlockers.size() + " blocker(s) preventing completion/progress: " + leafBlockers.get(0).getMessage()
                : resolvedType + " " + id + " has no active blockers";
        return BlockerExplanation.builder()
                .entityRef(ref).entityType(resolvedType).entityId(id).status(status)
                .blocked(blocked).summary(summary).explainedAtEpochMs(HarnessSupport.now())
                .root(root).blockers(leafBlockers).build();
    }

    private BlockerNode explainTaskNode(HarnessIncrementalStore.ReadContext ctx, TaskRecord task, Set<String> visited) {
        String key = "TASK:" + task.getTaskId();
        if (!visited.add(key)) {
            return BlockerNode.builder().code("CYCLE_DETECTED").entityType("TASK").entityId(task.getTaskId())
                    .status(task.getStatus() == null ? null : task.getStatus().name())
                    .message("Dependency cycle detected at task " + task.getTaskId()).build();
        }
        List<BlockerNode> children = new ArrayList<BlockerNode>();
        if (TaskStatus.BLOCKED.equals(task.getStatus())) {
            children.add(BlockerNode.builder().code("TASK_BLOCKED").entityType("TASK").entityId(task.getTaskId())
                    .status(TaskStatus.BLOCKED.name())
                    .message(task.getBlockedReason() != null ? task.getBlockedReason() : "Task is in BLOCKED status")
                    .remediationHint("Resolve blocking escalation/dependency or transition task to ACTIVE").build());
        }
        for (RelationRecord rel : ctx.listRelationsFrom(EntityKind.TASK, task.getTaskId(), RelationType.DEPENDS_ON)) {
            if (rel == null) continue;
            TaskRecord dep = ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, rel.getToId(), TaskRecord.class);
            if (dep == null) {
                children.add(BlockerNode.builder().code("MISSING_DEPENDENCY").entityType("TASK")
                        .entityId(rel.getToId()).message("Dependency task missing: " + rel.getToId()).build());
            } else if (!TaskStatus.DONE.equals(dep.getStatus())) {
                BlockerNode depNode = explainTaskNode(ctx, dep, new LinkedHashSet<String>(visited));
                children.add(BlockerNode.builder().code("UNSATISFIED_DEPENDENCY").entityType("TASK")
                        .entityId(dep.getTaskId()).status(dep.getStatus() == null ? null : dep.getStatus().name())
                        .message("Prerequisite task " + dep.getTaskId() + " is " + dep.getStatus() + " (must be DONE)")
                        .remediationHint("Complete prerequisite task " + dep.getTaskId())
                        .children(depNode.getChildren()).build());
            }
        }
        for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_ESCALATION, task.getTaskId())) {
            EscalationRecord esc = row == null ? null : row.decode(EscalationRecord.class);
            if (esc != null && (esc.getStatus() == EscalationStatus.OPEN || esc.getStatus() == EscalationStatus.ANSWERED)) {
                children.add(explainEscalationNode(esc));
            }
        }
        for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_DECISION, task.getTaskId())) {
            DecisionRecord decision = row == null ? null : row.decode(DecisionRecord.class);
            if (decision != null && decision.getStatus() == DecisionStatus.FALSIFIED) {
                children.add(explainDecisionNode(decision));
            }
        }
        Set<String> seenExecutionIds = new LinkedHashSet<String>();
        String lastExecutionId = HarnessSupport.trimToNull(task.getLastExecutionId());
        if (lastExecutionId != null) {
            ExecutionRecord lastExec = ctx.getEntityAs(HarnessEntityIndex.TYPE_EXECUTION, lastExecutionId, ExecutionRecord.class);
            if (lastExec != null) {
                seenExecutionIds.add(lastExecutionId);
                BlockerNode execNode = explainExecutionNode(ctx, lastExec);
                if (!execNode.getChildren().isEmpty()) children.addAll(execNode.getChildren());
            }
        }
        for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_EXECUTION, task.getTaskId())) {
            ExecutionRecord exec = row == null ? null : row.decode(ExecutionRecord.class);
            if (exec != null && exec.getExecutionId() != null && !seenExecutionIds.contains(exec.getExecutionId())) {
                seenExecutionIds.add(exec.getExecutionId());
                BlockerNode execNode = explainExecutionNode(ctx, exec);
                if (!execNode.getChildren().isEmpty()) children.addAll(execNode.getChildren());
            }
        }
        if (TaskStatus.IN_REVIEW.equals(task.getStatus()) || HarnessSupport.trimToNull(task.getSubmissionId()) != null) {
            SubmissionRecord submission = task.getSubmissionId() == null ? null
                    : ctx.getEntityAs(HarnessEntityIndex.TYPE_SUBMISSION, task.getSubmissionId(), SubmissionRecord.class);
            if (submission == null) {
                children.add(BlockerNode.builder().code("MISSING_SUBMISSION").entityType("TASK")
                        .entityId(task.getTaskId()).status(task.getStatus() == null ? null : task.getStatus().name())
                        .message("Task is IN_REVIEW without an active SubmissionRecord").build());
            } else if (!TaskStatus.DONE.equals(task.getStatus())) {
                children.addAll(explainSubmissionNode(ctx, submission).getChildren());
            }
        }
        return BlockerNode.builder().code(children.isEmpty() ? "READY" : "TASK_BLOCKED_ROOT")
                .entityType("TASK").entityId(task.getTaskId())
                .status(task.getStatus() == null ? null : task.getStatus().name())
                .message(children.isEmpty() ? "No blockers on task " + task.getTaskId()
                        : "Task " + task.getTaskId() + " has " + children.size() + " blocker(s)")
                .children(children).build();
    }

    private BlockerNode explainExecutionNode(HarnessIncrementalStore.ReadContext ctx, ExecutionRecord execution) {
        List<BlockerNode> children = new ArrayList<BlockerNode>();
        if (ExecutionStatus.UNKNOWN.equals(execution.getStatus())) {
            children.add(BlockerNode.builder().code("EXECUTION_UNKNOWN").entityType("EXECUTION")
                    .entityId(execution.getExecutionId()).status(ExecutionStatus.UNKNOWN.name())
                    .message(execution.getError() != null ? execution.getError() : "Execution lease expired/lost; reconciliation required")
                    .remediationHint("Run reconcileExecution as a human/system operator").build());
        } else if (ExecutionStatus.FAILED.equals(execution.getStatus())) {
            children.add(BlockerNode.builder().code("EXECUTION_FAILED").entityType("EXECUTION")
                    .entityId(execution.getExecutionId()).status(ExecutionStatus.FAILED.name())
                    .message(execution.getError() != null ? execution.getError() : "Execution failed")
                    .remediationHint("Inspect error and launch a repair execution").build());
        } else if (ExecutionStatus.WAITING.equals(execution.getStatus())) {
            children.add(BlockerNode.builder().code("EXECUTION_WAITING").entityType("EXECUTION")
                    .entityId(execution.getExecutionId()).status(ExecutionStatus.WAITING.name())
                    .message("Execution is waiting on external wakeup/waitId=" + execution.getWaitId()).build());
        }
        for (WaitRecord wait : HarnessProjectionEngine.openWaits(ctx, execution.getExecutionId())) {
            children.add(BlockerNode.builder().code("OPEN_WAIT").entityType("WAIT").entityId(wait.getWaitId())
                    .status(wait.getStatus().name())
                    .message("Open wait of type " + wait.getType() + " (" + wait.getWaitId() + ")")
                    .remediationHint("Deliver wait " + wait.getWaitId()).build());
        }
        for (KnowledgeLedgerService.StaleReadDetail stale
                : KnowledgeLedgerService.findStaleReadEntries(ctx, execution.getExecutionId())) {
            ReadSetEntry entry = stale.getEntry();
            children.add(BlockerNode.builder().code("STALE_READ_SET")
                    .entityType(entry.getEntityKind() == null ? "READ_SET" : entry.getEntityKind().name())
                    .entityId(entry.getEntityId()).status("STALE").message(stale.getDescription())
                    .remediationHint("Call reconfirmReadSet for execution " + execution.getExecutionId() + " or rerun with fresh state")
                    .details(HarnessSupport.mapOf("executionId", execution.getExecutionId(),
                            "observedVersion", entry.effectiveObservedVersion())).build());
        }
        return BlockerNode.builder().code(children.isEmpty() ? "READY" : "EXECUTION_BLOCKED_ROOT")
                .entityType("EXECUTION").entityId(execution.getExecutionId())
                .status(execution.getStatus() == null ? null : execution.getStatus().name())
                .message(children.isEmpty() ? "No blockers on execution " + execution.getExecutionId()
                        : "Execution " + execution.getExecutionId() + " has " + children.size() + " blocker(s)")
                .children(children).build();
    }

    private BlockerNode explainSubmissionNode(HarnessIncrementalStore.ReadContext ctx, SubmissionRecord submission) {
        List<BlockerNode> children = new ArrayList<BlockerNode>();
        TaskRecord task = submission.getTaskId() == null ? null
                : ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, submission.getTaskId(), TaskRecord.class);
        String executionId = HarnessSupport.trimToNull(submission.getExecutionId());
        ExecutionRecord execution = null;
        if (executionId == null) {
            children.add(BlockerNode.builder().code("MISSING_EXECUTION").entityType("SUBMISSION")
                    .entityId(submission.getSubmissionId()).message("Submission does not reference an execution").build());
        } else {
            execution = ctx.getEntityAs(HarnessEntityIndex.TYPE_EXECUTION, executionId, ExecutionRecord.class);
            if (execution == null || !ExecutionStatus.SUCCEEDED.equals(execution.getStatus())) {
                children.add(BlockerNode.builder().code("EXECUTION_NOT_SUCCEEDED").entityType("EXECUTION")
                        .entityId(executionId)
                        .status(execution == null || execution.getStatus() == null ? "MISSING" : execution.getStatus().name())
                        .message("Submission execution must be SUCCEEDED before completion").build());
            }
            for (KnowledgeLedgerService.StaleReadDetail stale
                    : KnowledgeLedgerService.findStaleReadEntries(ctx, executionId)) {
                children.add(BlockerNode.builder().code("STALE_READ_SET")
                        .entityType(stale.getEntry().getEntityKind().name())
                        .entityId(stale.getEntry().getEntityId()).status("STALE")
                        .message(stale.getDescription()).remediationHint("Reconfirm read-set or rerun execution").build());
            }
        }

        boolean hasExecReviews = GovernanceReviewService.hasExecutionReviews(ctx, submission.getSubmissionId());
        boolean hasConsents = GovernanceReviewService.hasConsents(ctx, submission.getSubmissionId());
        boolean consentMode = FrozenTaskContract.effectiveRequiresContentPinnedConsent(contract, task, submission) || hasExecReviews || hasConsents;
        if (consentMode) {
            ContentPinnedConsentRecord consent = GovernanceReviewService.latestConsentForSubmission(ctx, submission.getSubmissionId());
            if (consent == null) {
                children.add(BlockerNode.builder().code("MISSING_CONSENT").entityType("SUBMISSION")
                        .entityId(submission.getSubmissionId()).message("Human/owner ContentPinnedConsent is required")
                        .remediationHint("Sign reviewConsent pinning submissionDigest " + submission.getSubmissionDigest()).build());
            } else {
                if (!consent.isApproved()) {
                    children.add(BlockerNode.builder().code("CONSENT_REJECTED").entityType("CONSENT")
                            .entityId(consent.getConsentId()).status("REJECTED")
                            .message("ContentPinnedConsent rejected submission").build());
                }
                if (!HarnessSupport.safeEquals(submission.getSubmissionDigest(), consent.getSubmissionDigest())) {
                    children.add(BlockerNode.builder().code("CONSENT_DIGEST_MISMATCH").entityType("CONSENT")
                            .entityId(consent.getConsentId())
                            .message("Consent submissionDigest does not match current submission digest").build());
                }
                List<String> uncovered = GovernanceReviewService.findUncoveredFindings(
                        ctx, submission.getSubmissionId(), consent.getDispositions());
                if (!uncovered.isEmpty()) {
                    children.add(BlockerNode.builder().code("UNCOVERED_REVIEW_FINDING").entityType("CONSENT")
                            .entityId(consent.getConsentId()).message("Uncovered ExecutionReview findings: " + uncovered)
                            .remediationHint("Provide FindingDisposition for every finding id").build());
                }
            }
        } else if (FrozenTaskContract.effectiveRequiresApprovedReview(contract, task, submission)
                && !GovernanceReviewService.hasApprovedLegacyReview(ctx, submission.getSubmissionId())) {
            children.add(BlockerNode.builder().code("MISSING_REVIEW").entityType("SUBMISSION")
                    .entityId(submission.getSubmissionId()).message("An approved review is required before completion")
                    .remediationHint("Approve submission via reviewSubmission").build());
        }

        if (FrozenTaskContract.effectiveRequiresCompletionEvidence(contract, task, submission)
                && (submission.getEvidenceIds() == null || submission.getEvidenceIds().isEmpty())) {
            children.add(BlockerNode.builder().code("MISSING_EVIDENCE").entityType("SUBMISSION")
                    .entityId(submission.getSubmissionId()).message("Completion evidence is required for governed task").build());
        }

        Set<String> requiredChecks = projectionEngine.effectiveRequiredChecks(ctx, task, submission);
        if (!requiredChecks.isEmpty()) {
            List<AcceptanceRecord> subAcceptances = new ArrayList<AcceptanceRecord>();
            for (HarnessEntityRecord row : ctx.listEntitiesByRef(HarnessEntityIndex.TYPE_ACCEPTANCE, submission.getSubmissionId())) {
                AcceptanceRecord acc = row == null ? null : row.decode(AcceptanceRecord.class);
                if (acc != null) subAcceptances.add(acc);
            }
            for (String checkId : requiredChecks) {
                boolean passed = false;
                for (AcceptanceRecord acceptance : subAcceptances) {
                    if (HarnessAcceptanceStatus.PASS == acceptance.getStatus()
                            && checkId.equals(HarnessSupport.trimToNull(acceptance.getCheckId()))
                            && HarnessSupport.safeEquals(submission.getTaskId(), acceptance.getTaskId())
                            && HarnessSupport.safeEquals(submission.getExecutionId(), acceptance.getExecutionId())
                            && HarnessSupport.safeEquals(submission.getSubmissionId(), acceptance.getSubmissionId())) {
                        passed = true;
                        break;
                    }
                }
                if (!passed) {
                    children.add(BlockerNode.builder().code("MISSING_ACCEPTANCE_CHECK").entityType("ACCEPTANCE")
                            .entityId(checkId).message("Required acceptance check missing or not PASS: " + checkId).build());
                }
            }
        }

        Set<String> requiredWitnesses = FrozenTaskContract.effectiveRequiredWitnessGates(contract, task, submission);
        if (requiredWitnesses != null) {
            for (String gateName : requiredWitnesses) {
                GateRunRecord latest = GovernanceReviewService.latestGateRun(ctx, submission.getTaskId(),
                        submission.getExecutionId(), submission.getSubmissionId(), gateName, contract.allowLegacyGateRunFallback());
                String problem = WitnessGatePolicy.findWitnessRunProblem(contract, task, submission, gateName, latest, ctx);
                if (latest == null) {
                    children.add(BlockerNode.builder().code("MISSING_WITNESS_GATE_RUN").entityType("GATE_RUN")
                            .entityId(gateName).message("Required Witness gate run missing: " + gateName)
                            .remediationHint("Run witnessRerun for gate '" + gateName + "'").build());
                } else if (problem != null) {
                    children.add(BlockerNode.builder().code("FAILED_WITNESS_GATE_RUN").entityType("GATE_RUN")
                            .entityId(latest.getGateRunId()).status("FAIL").message(problem).build());
                }
            }
        }

        if (task != null) {
            List<HarnessGate> configuredGates = contract.completionGates(task);
            if (configuredGates != null && !configuredGates.isEmpty()) {
                HarnessState scopedState = buildScopedGateState(ctx, task, submission, execution);
                List<GateResult> gateResults = contract.evaluateCompletion(task, submission, scopedState);
                if (gateResults != null) {
                    for (GateResult gr : gateResults) {
                        if (gr != null && !gr.isPassed()) {
                            children.add(BlockerNode.builder().code("FAILED_GATE").entityType("GATE")
                                    .entityId(gr.getName()).status("FAIL")
                                    .message("Completion gate '" + gr.getName() + "' failed: " + gr.getReason()).build());
                        }
                    }
                }
            }
        }

        return BlockerNode.builder().code(children.isEmpty() ? "READY" : "SUBMISSION_BLOCKED_ROOT")
                .entityType("SUBMISSION").entityId(submission.getSubmissionId()).status("SUBMITTED")
                .message(children.isEmpty() ? "Submission ready for completion"
                        : "Submission has " + children.size() + " unmet gate(s)")
                .children(children).build();
    }

    private HarnessState buildScopedGateState(HarnessIncrementalStore.ReadContext ctx,
                                              TaskRecord task,
                                              SubmissionRecord submission,
                                              ExecutionRecord execution) {
        HarnessState scoped = HarnessState.empty(ctx.getHarnessId());
        scoped.setVersion(ctx.currentStateVersion());
        scoped.getTasks().put(task.getTaskId(), task.copy());
        scoped.getSubmissions().put(submission.getSubmissionId(), submission.copy());
        if (execution != null) scoped.getExecutions().put(execution.getExecutionId(), execution.copy());
        for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_EVIDENCE, task.getTaskId())) {
            EvidenceRecord ev = row == null ? null : row.decode(EvidenceRecord.class);
            if (ev != null) scoped.getEvidence().put(ev.getEvidenceId(), ev);
        }
        for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_ACCEPTANCE, task.getTaskId())) {
            AcceptanceRecord acc = row == null ? null : row.decode(AcceptanceRecord.class);
            if (acc != null) scoped.getAcceptances().put(acc.getAcceptanceId(), acc);
        }
        for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_DECISION, task.getTaskId())) {
            DecisionRecord dec = row == null ? null : row.decode(DecisionRecord.class);
            if (dec != null) scoped.getDecisions().put(dec.getDecisionId(), dec);
        }
        for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_FACT, task.getTaskId())) {
            FactRecord fact = row == null ? null : row.decode(FactRecord.class);
            if (fact != null) scoped.getFacts().put(fact.getFactId(), fact);
        }
        for (RelationRecord rel : ctx.listRelationsFrom(EntityKind.TASK, task.getTaskId(), null)) {
            if (rel != null) scoped.getRelations().put(rel.getRelationId(), rel);
        }
        return scoped;
    }

    private BlockerNode explainEscalationNode(EscalationRecord esc) {
        String code = esc.getStatus() == EscalationStatus.OPEN
                ? "OPEN_ESCALATION"
                : esc.getStatus() == EscalationStatus.ANSWERED ? "ESCALATION_PENDING_FOLLOWUP" : "RESOLVED";
        List<BlockerNode> children = new ArrayList<BlockerNode>();
        if (esc.getStatus() == EscalationStatus.OPEN || esc.getStatus() == EscalationStatus.ANSWERED) {
            children.add(BlockerNode.builder()
                    .code(code)
                    .entityType("ESCALATION")
                    .entityId(esc.getEscalationId())
                    .status(esc.getStatus().name())
                    .message(esc.getStatus() == EscalationStatus.OPEN
                            ? "Open escalation awaiting supervisory ruling: " + esc.getQuestion()
                            : "Answered escalation awaiting execution follow-up: " + esc.getQuestion())
                    .remediationHint(esc.getStatus() == EscalationStatus.OPEN
                            ? "Call answerEscalation" : "Call followUpEscalation after acting on ruling")
                    .build());
        }
        return BlockerNode.builder()
                .code(code)
                .entityType("ESCALATION")
                .entityId(esc.getEscalationId())
                .status(esc.getStatus() == null ? null : esc.getStatus().name())
                .message(esc.getQuestion())
                .children(children)
                .build();
    }

    private BlockerNode explainDecisionNode(DecisionRecord decision) {
        List<BlockerNode> children = new ArrayList<BlockerNode>();
        if (decision.getStatus() == DecisionStatus.FALSIFIED) {
            children.add(BlockerNode.builder()
                    .code("FALSIFIED_DECISION")
                    .entityType("DECISION")
                    .entityId(decision.getDecisionId())
                    .status(DecisionStatus.FALSIFIED.name())
                    .message("Decision '" + decision.getQuestion() + "' was falsified during reckoning")
                    .remediationHint("Amend or replace decision " + decision.getDecisionId())
                    .build());
        }
        return BlockerNode.builder()
                .code(children.isEmpty() ? "READY" : "FALSIFIED_DECISION")
                .entityType("DECISION")
                .entityId(decision.getDecisionId())
                .status(decision.getStatus() == null ? null : decision.getStatus().name())
                .message(decision.getQuestion())
                .children(children)
                .build();
    }

    private BlockerNode explainFactNode(FactRecord fact) {
        List<BlockerNode> children = new ArrayList<BlockerNode>();
        if (!fact.isValid()) {
            children.add(BlockerNode.builder()
                    .code("FACT_INVALIDATED")
                    .entityType("FACT")
                    .entityId(fact.getFactId())
                    .status("INVALIDATED")
                    .message("Fact invalidated: " + fact.getInvalidatedBy())
                    .build());
        }
        return BlockerNode.builder()
                .code(children.isEmpty() ? "VALID" : "FACT_INVALIDATED")
                .entityType("FACT")
                .entityId(fact.getFactId())
                .status(fact.isValid() ? "VALID" : "INVALIDATED")
                .message(fact.getStatement())
                .children(children)
                .build();
    }

    private void collectLeafBlockers(BlockerNode node, List<BlockerNode> out) {
        if (node == null) {
            return;
        }
        if (node.getChildren() == null || node.getChildren().isEmpty()) {
            if (!"READY".equals(node.getCode()) && !"VALID".equals(node.getCode()) && !"RESOLVED".equals(node.getCode())) {
                out.add(node);
            }
            return;
        }
        for (BlockerNode child : node.getChildren()) {
            collectLeafBlockers(child, out);
        }
    }

    private boolean matchesActorTarget(String actorId, String targetActorId) {
        if (actorId == null || targetActorId == null) {
            return true;
        }
        if (actorId.equals(targetActorId)) {
            return true;
        }
        return ("human:" + actorId).equals(targetActorId) || targetActorId.equals("owner:" + actorId);
    }

    private boolean hasOpenEscalationForTask(HarnessIncrementalStore.ReadContext ctx,
                                             String taskId,
                                             String excludeEscalationId) {
        if (taskId == null) {
            return false;
        }
        List<HarnessEntityRecord> rows = ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_ESCALATION, taskId);
        for (HarnessEntityRecord row : rows) {
            EscalationRecord candidate = row == null ? null : row.decode(EscalationRecord.class);
            if (candidate != null && !HarnessSupport.safeEquals(excludeEscalationId, candidate.getEscalationId())
                    && HarnessSupport.safeEquals(taskId, candidate.getTaskId())
                    && candidate.getStatus() == EscalationStatus.OPEN) {
                return true;
            }
        }
        return false;
    }
}
