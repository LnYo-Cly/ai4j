package io.github.lnyocly.ai4j.harness;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cohesive command delegate for task creation, splitting, updates, status transitions,
 * creation-time {@link FrozenTaskContract} pinning, and explicit contract migration.
 */
final class TaskLifecycleCommandService {

    private final HarnessStore store;
    private final HarnessIncrementalStore incrementalStore;
    private final HarnessContract contract;
    private final HarnessEventJournal eventJournal;
    private final HarnessActor defaultActor;

    TaskLifecycleCommandService(HarnessStore store,
                                HarnessIncrementalStore incrementalStore,
                                HarnessContract contract,
                                HarnessEventJournal eventJournal,
                                HarnessActor defaultActor) {
        this.store = store;
        this.incrementalStore = incrementalStore;
        this.contract = contract;
        this.eventJournal = eventJournal;
        this.defaultActor = defaultActor;
    }

    TaskRecord createTask(final HarnessTaskSpec spec, HarnessActor actor) {
        if (spec == null) {
            throw new HarnessValidationException("task specification is required");
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        final String taskId = HarnessSupport.valueOrGenerated(spec.getTaskId(), "task_");
        return incrementalStore.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<TaskRecord>() {
                    @Override
                    public TaskRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        String taskScope = taskSpecScope(ctx, spec);
                        HarnessTaskSpec effectiveSpec = withScope(spec, taskScope);
                        String existingId = idempotentId(ctx, HarnessSupport.IDEMPOTENCY_TASK, taskScope,
                                spec.getIdempotencyKey());
                        if (existingId != null) {
                            TaskRecord existing = ctx.getEntityAs(
                                    HarnessEntityIndex.TYPE_TASK, existingId, TaskRecord.class);
                            if (existing != null) {
                                return existing.copy();
                            }
                        }
                        TaskRecord task = createTaskInternal(ctx, effectiveSpec, taskId, effectiveActor);
                        rememberIdempotency(ctx, HarnessSupport.IDEMPOTENCY_TASK, taskScope,
                                spec.getIdempotencyKey(), task.getTaskId());
                        return task.copy();
                    }
                });
    }

    TaskRecord createTaskAndAttachExecution(final HarnessTaskSpec spec,
                                            String executionId,
                                            HarnessActor actor) {
        if (spec == null) {
            throw new HarnessValidationException("task specification is required");
        }
        final String executionKey = HarnessSupport.requireText(executionId, "execution id");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        final String taskId = HarnessSupport.valueOrGenerated(spec.getTaskId(), "task_");
        return HarnessSupport.write(store, new HarnessSupport.StateCommand<TaskRecord>() {
            @Override
            public TaskRecord apply(HarnessState state) {
                ExecutionRecord execution = HarnessSupport.requireExecution(state, executionKey);
                String taskScope = taskSpecScope(state, spec);
                HarnessSupport.assertCompatibleScope(taskScope, execution.getScopeKey(),
                        "task and execution scopes must match");
                if (taskScope == null) {
                    taskScope = HarnessSupport.normalizeScope(execution.getScopeKey());
                }
                HarnessTaskSpec effectiveSpec = withScope(spec, taskScope);
                String existingId = idempotentId(state, HarnessSupport.IDEMPOTENCY_TASK, taskScope,
                        spec.getIdempotencyKey());
                TaskRecord task = existingId == null ? null : state.getTasks().get(existingId);
                if (task == null) {
                    task = createTaskInternal(state, effectiveSpec, taskId, effectiveActor);
                    rememberIdempotency(state, HarnessSupport.IDEMPOTENCY_TASK, taskScope,
                            spec.getIdempotencyKey(), task.getTaskId());
                }
                attachExecutionToTaskInternal(state, executionKey, task.getTaskId(), effectiveActor);
                return task.copy();
            }
        });
    }

    List<TaskRecord> splitTask(String parentTaskId,
                               List<HarnessTaskSpec> children,
                               HarnessActor actor) {
        final String parentId = HarnessSupport.requireText(parentTaskId, "parent task id");
        final List<HarnessTaskSpec> requested = children == null
                ? Collections.<HarnessTaskSpec>emptyList() : new ArrayList<HarnessTaskSpec>(children);
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return HarnessSupport.write(store, new HarnessSupport.StateCommand<List<TaskRecord>>() {
            @Override
            public List<TaskRecord> apply(HarnessState state) {
                TaskRecord parent = HarnessSupport.requireTask(state, parentId);
                if (TaskStatus.DONE.equals(parent.getStatus()) || TaskStatus.CANCELLED.equals(parent.getStatus())) {
                    throw new HarnessValidationException("cannot split a terminal task: " + parentId);
                }
                List<TaskRecord> result = new ArrayList<TaskRecord>();
                for (HarnessTaskSpec childSpec : requested) {
                    if (childSpec == null) {
                        continue;
                    }
                    HarnessSupport.assertCompatibleScope(childSpec.getScopeKey(), parent.getScopeKey(),
                            "child task and parent task scopes must match");
                    HarnessTaskSpec effectiveSpec = childSpec.toBuilder()
                            .parentTaskId(parentId)
                            .scopeKey(childSpec.getScopeKey() == null
                                    ? parent.getScopeKey() : childSpec.getScopeKey())
                            .build();
                    String childId = HarnessSupport.valueOrGenerated(effectiveSpec.getTaskId(), "task_");
                    String childScope = HarnessSupport.normalizeScope(effectiveSpec.getScopeKey());
                    String existingId = idempotentId(state, HarnessSupport.IDEMPOTENCY_TASK, childScope,
                            effectiveSpec.getIdempotencyKey());
                    TaskRecord child = existingId == null ? null : state.getTasks().get(existingId);
                    if (child == null) {
                        child = createTaskInternal(state, effectiveSpec, childId, effectiveActor);
                        rememberIdempotency(state, HarnessSupport.IDEMPOTENCY_TASK, childScope,
                                effectiveSpec.getIdempotencyKey(), child.getTaskId());
                    }
                    result.add(child.copy());
                }
                return result;
            }
        });
    }

    TaskRecord updateTask(String taskId,
                          final String title,
                          final String goal,
                          final String plan,
                          final Map<String, Object> metadata,
                          HarnessActor actor) {
        final String id = HarnessSupport.requireText(taskId, "task id");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return incrementalStore.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<TaskRecord>() {
                    @Override
                    public TaskRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_TASK, id);
                        TaskRecord task = row == null ? null : row.decode(TaskRecord.class);
                        if (task == null) {
                            throw new HarnessValidationException("task not found: " + id);
                        }
                        if (title != null && !title.trim().isEmpty()) task.setTitle(title.trim());
                        if (goal != null) task.setGoal(goal);
                        if (plan != null) task.setPlan(plan);
                        if (metadata != null) task.setMetadata(new LinkedHashMap<String, Object>(metadata));
                        task.setUpdatedAtEpochMs(HarnessSupport.now());
                        task.setVersion(task.getVersion() + 1L);
                        HarnessEntityRecord updated = HarnessEntityIndex.fromTask(
                                ctx.getTenantId(), ctx.getHarnessId(), task);
                        updated.setEntityVersion(Math.max(task.getVersion(), row.getEntityVersion() + 1L));
                        ctx.updateEntityOptimistic(updated, row.getEntityVersion());
                        ctx.appendEvent("task.updated", HarnessEntityIndex.TYPE_TASK, id,
                                updated.getEntityVersion(),
                                HarnessSupport.actorKey(effectiveActor, defaultActor),
                                HarnessSupport.mapOf("title", task.getTitle(),
                                        "goal", task.getGoal(), "plan", task.getPlan()),
                                updated.getPayloadJson(), null);
                        return task.copy();
                    }
                });
    }

    TaskRecord transitionTask(String taskId,
                              final TaskStatus target,
                              String reason,
                              HarnessActor actor) {
        final String id = HarnessSupport.requireText(taskId, "task id");
        if (target == null) {
            throw new HarnessValidationException("task target status is required");
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        final String transitionReason = reason;
        return incrementalStore.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<TaskRecord>() {
                    @Override
                    public TaskRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_TASK, id);
                        TaskRecord task = row == null ? null : row.decode(TaskRecord.class);
                        if (task == null) {
                            throw new HarnessValidationException("task not found: " + id);
                        }
                        requireTaskTransition(task.getStatus(), target);
                        if (TaskStatus.DONE.equals(target)) {
                            throw new HarnessValidationException("use completeTask for DONE transitions");
                        }
                        if (TaskStatus.IN_REVIEW.equals(target) && !effectiveActor.isPrivilegedSupervisor(true)) {
                            throw new HarnessValidationException(
                                    "an Agent/Worker/unknown actor must submit a task for review; it cannot enter review directly");
                        }
                        if (TaskStatus.ACTIVE.equals(target)
                                && !HarnessProjectionEngine.dependenciesSatisfied(ctx, id)) {
                            throw new HarnessConflictException("task dependencies are not complete: " + id);
                        }
                        long now = HarnessSupport.now();
                        TaskStatus previousStatus = task.getStatus();
                        WorkRecord work = task.getWorkId() == null ? null
                                : ctx.getEntityAs(HarnessEntityIndex.TYPE_WORK, task.getWorkId(), WorkRecord.class);
                        if (TaskStatus.ACTIVE.equals(target)
                                && task.getBudgetUsage() != null
                                && task.getBudgetUsage().isCircuitBroken()
                                && HarnessBudgetCoordinator.SCOPE_WORK.equals(
                                        task.getBudgetUsage().getTrippedScope())
                                && (work == null || work.getBudgetUsage() == null
                                        || !work.getBudgetUsage().isCircuitBroken())
                                && HarnessBudgetCoordinator.evaluatePolicy(
                                        HarnessBudgetCoordinator.SCOPE_TASK,
                                        task.getBudgetPolicy(), task.getBudgetUsage()) == null) {
                            HarnessBudgetCoordinator.clearCircuitBreaker(task.getBudgetUsage());
                        }
                        task.setStatus(target);
                        task.setBlockedReason(TaskStatus.BLOCKED.equals(target) ? transitionReason : null);
                        task.setUpdatedAtEpochMs(now);
                        task.setVersion(task.getVersion() + 1L);
                        HarnessEntityRecord updated = HarnessEntityIndex.fromTask(
                                ctx.getTenantId(), ctx.getHarnessId(), task);
                        updated.setEntityVersion(Math.max(task.getVersion(), row.getEntityVersion() + 1L));
                        ctx.updateEntityOptimistic(updated, row.getEntityVersion());
                        if (TaskStatus.ACTIVE.equals(target)
                                && isTaskClaimableForBudgetRecovery(task, work)) {
                            reenqueueReadyExecutionsForTask(ctx, id);
                        }
                        if (TaskStatus.BLOCKED.equals(target)) {
                            ctx.releaseReadyLeasesForTask(id, now);
                        }
                        if (TaskStatus.CANCELLED.equals(target)) {
                            ctx.releaseReadyLeasesForTask(id, now);
                            cancelTaskActivity(ctx, id, transitionReason, effectiveActor);
                        }
                        ctx.appendEvent("task.transitioned", HarnessEntityIndex.TYPE_TASK, id,
                                updated.getEntityVersion(),
                                HarnessSupport.actorKey(effectiveActor, defaultActor),
                                HarnessSupport.mapOf("from", previousStatus, "to", target,
                                        "reason", transitionReason),
                                updated.getPayloadJson(), null);
                        return task.copy();
                    }
                });
    }

    /**
     * Explicitly migrates a task's {@link FrozenTaskContract} to the current live contract
     * (optionally switching its preset). Only human/owner/system supervisors may migrate a
     * task's governance contract; agents and workers are rejected fail-closed.
     */
    TaskRecord migrateTaskContract(String taskId,
                                   final String targetPreset,
                                   final String rationale,
                                   HarnessActor actor) {
        final String id = HarnessSupport.requireText(taskId, "task id");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        if (!effectiveActor.isPrivilegedSupervisor(true)) {
            throw new HarnessValidationException(
                    "only a human/owner/system supervisor may migrate a task's frozen contract");
        }
        final String migrationRationale = HarnessSupport.requireText(rationale, "contract migration rationale");
        final String normalizedPreset = HarnessSupport.trimToNull(targetPreset);
        return incrementalStore.inWriteTransaction(ctx -> {
            HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_TASK, id);
            TaskRecord task = row == null ? null : row.decode(TaskRecord.class);
            if (task == null) {
                throw new HarnessValidationException("task not found: " + id);
            }
            if (TaskStatus.DONE.equals(task.getStatus()) || TaskStatus.CANCELLED.equals(task.getStatus())) {
                throw new HarnessConflictException("cannot migrate contract on terminal task: " + id);
            }
            FrozenTaskContract previous = task.getFrozenContract();
            String oldDigest = previous == null ? null : previous.getContractDigest();
            String oldPreset = previous != null ? previous.getPresetKey() : HarnessRule.presetOf(task);
            if (normalizedPreset != null) {
                Map<String, Object> metadata = task.getMetadata() == null
                        ? new LinkedHashMap<String, Object>() : new LinkedHashMap<String, Object>(task.getMetadata());
                metadata.put(HarnessContract.PRESET_METADATA_KEY, normalizedPreset);
                task.setMetadata(metadata);
            }
            String actorKey = HarnessSupport.actorKey(effectiveActor, defaultActor);
            FrozenTaskContract migrated = FrozenTaskContract.captureForMigration(
                    contract, task, normalizedPreset, migrationRationale, actorKey);
            task.setFrozenContract(migrated);
            task.setUpdatedAtEpochMs(HarnessSupport.now());
            task.setVersion(task.getVersion() + 1L);
            HarnessEntityRecord updated = HarnessEntityIndex.fromTask(
                    ctx.getTenantId(), ctx.getHarnessId(), task);
            updated.setEntityVersion(Math.max(task.getVersion(), row.getEntityVersion() + 1L));
            ctx.updateEntityOptimistic(updated, row.getEntityVersion());
            ctx.appendEvent("task.contract_migrated", HarnessEntityIndex.TYPE_TASK, id,
                    updated.getEntityVersion(), actorKey,
                    HarnessSupport.mapOf("fromPreset", oldPreset,
                            "toPreset", migrated.getPresetKey(),
                            "fromDigest", oldDigest,
                            "toDigest", migrated.getContractDigest(),
                            "migrationCount", Integer.valueOf(migrated.getMigrationCount()),
                            "rationale", migrationRationale),
                    updated.getPayloadJson(), null);
            return task.copy();
        });
    }

    ExecutionRecord attachExecutionToTaskInternal(HarnessState state,
                                                  String executionKey,
                                                  String taskKey,
                                                  HarnessActor actor) {
        ExecutionRecord execution = HarnessSupport.requireExecution(state, executionKey);
        TaskRecord task = HarnessSupport.requireTask(state, taskKey);
        if (TaskStatus.DONE.equals(task.getStatus()) || TaskStatus.CANCELLED.equals(task.getStatus())) {
            throw new HarnessValidationException("cannot attach execution to a terminal task: " + taskKey);
        }
        if (TaskStatus.BLOCKED.equals(task.getStatus()) || TaskStatus.IN_REVIEW.equals(task.getStatus())) {
            throw new HarnessConflictException("cannot attach execution to task in status "
                    + task.getStatus() + ": " + taskKey);
        }
        if (!HarnessProjectionEngine.dependenciesSatisfied(state, taskKey)) {
            throw new HarnessConflictException("task dependencies are not complete: " + taskKey);
        }
        if (execution.getTaskId() != null && !taskKey.equals(execution.getTaskId())) {
            throw new HarnessConflictException("execution is already attached to another task: " + executionKey);
        }
        if (execution.getTaskId() == null
                && HarnessProjectionEngine.hasOutstandingExecution(state, taskKey, executionKey)) {
            throw new HarnessConflictException("task already has an outstanding execution: " + taskKey);
        }
        if (execution.getScopeKey() != null) {
            HarnessSupport.assertSameScope(execution.getScopeKey(), task.getScopeKey(),
                    "execution and task scopes must match");
        }
        if (execution.getScopeKey() == null) {
            execution.setScopeKey(task.getScopeKey());
        }
        execution.setTaskId(taskKey);
        task.setLastExecutionId(executionKey);
        task.setUpdatedAtEpochMs(HarnessSupport.now());
        task.setVersion(task.getVersion() + 1L);
        eventJournal.addEvent(state, "execution.attached", executionKey, actor,
                HarnessSupport.mapOf("taskId", taskKey));
        return execution.copy();
    }

    static boolean isTaskClaimableForBudgetRecovery(TaskRecord task, WorkRecord work) {
        if (task == null) {
            return false;
        }
        TaskStatus status = task.getStatus();
        if (TaskStatus.BLOCKED.equals(status)
                || TaskStatus.DONE.equals(status)
                || TaskStatus.CANCELLED.equals(status)
                || TaskStatus.IN_REVIEW.equals(status)) {
            return false;
        }
        if (task.getBudgetUsage() != null && task.getBudgetUsage().isCircuitBroken()) {
            return false;
        }
        return work == null || work.getBudgetUsage() == null || !work.getBudgetUsage().isCircuitBroken();
    }

    static void reenqueueReadyExecutionsForTask(HarnessIncrementalStore.WriteContext ctx, String taskId) {
        for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_EXECUTION, taskId)) {
            ExecutionRecord exec = row == null ? null : row.decode(ExecutionRecord.class);
            if (exec != null && ExecutionStatus.READY.equals(exec.getStatus())) {
                ctx.enqueueReadyLease(exec.getExecutionId(), exec.getTaskId(), exec.getScopeKey(),
                        exec.getTargetNodeId(), exec.getPriority(), exec.getRequiredTags());
            }
        }
    }

    private TaskRecord createTaskInternal(HarnessIncrementalStore.WriteContext ctx,
                                          HarnessTaskSpec spec,
                                          String taskId,
                                          HarnessActor actor) {
        if (ctx.entityExists(HarnessEntityIndex.TYPE_TASK, taskId)) {
            throw new HarnessConflictException("task already exists: " + taskId);
        }
        String title = HarnessSupport.requireText(spec.getTitle(), "task title");
        String parentId = HarnessSupport.trimToNull(spec.getParentTaskId());
        String taskScope = HarnessSupport.normalizeScope(spec.getScopeKey());
        if (parentId != null) {
            TaskRecord parent = requireTask(ctx, parentId);
            if (taskScope != null) {
                HarnessSupport.assertSameScope(taskScope, parent.getScopeKey(),
                        "child task and parent task scopes must match");
            }
            if (taskScope == null) {
                taskScope = parent.getScopeKey();
            }
            if (HarnessProjectionEngine.wouldCreateCycle(ctx, RelationType.PARENT_OF, parentId, taskId)) {
                throw new HarnessConflictException("parent relation would create a cycle");
            }
        }
        long currentTime = HarnessSupport.now();
        TaskRecord task = TaskRecord.builder()
                .taskId(taskId)
                .scopeKey(taskScope)
                .title(title)
                .goal(spec.getGoal())
                .plan(spec.getPlan())
                .status(TaskStatus.PLANNED)
                .priority(spec.getPriority())
                .workId(HarnessSupport.trimToNull(spec.getWorkId()))
                .verticalKind(HarnessSupport.trimToNull(spec.getVerticalKind()))
                .targetNodeId(HarnessSupport.trimToNull(spec.getTargetNodeId()))
                .requiredTags(HarnessSupport.copyList(spec.getRequiredTags()))
                .assignedAgentId(HarnessSupport.trimToNull(spec.getAssignedAgentId()))
                .budgetPolicy(spec.getBudgetPolicy() == null ? null : spec.getBudgetPolicy().copy())
                .createdBy(HarnessSupport.actorKey(actor, defaultActor))
                .createdAtEpochMs(currentTime)
                .updatedAtEpochMs(currentTime)
                .version(1L)
                .tags(HarnessSupport.copyList(spec.getTags()))
                .metadata(HarnessSupport.copyMap(spec.getMetadata()))
                .build();
        FrozenTaskContract frozen = FrozenTaskContract.captureForCreation(contract, task);
        if (frozen != null) {
            task.setFrozenContract(frozen);
        }
        HarnessEntityRecord taskEntity = HarnessEntityIndex.fromTask(ctx.getTenantId(), ctx.getHarnessId(), task);
        ctx.insertEntity(taskEntity);
        if (parentId != null) {
            String relationId = HarnessSupport.valueOrGenerated(null, "rel_");
            RelationRecord relation = RelationRecord.builder()
                    .relationId(relationId)
                    .scopeKey(task.getScopeKey())
                    .type(RelationType.PARENT_OF)
                    .fromKind(EntityKind.TASK)
                    .fromId(parentId)
                    .toKind(EntityKind.TASK)
                    .toId(taskId)
                    .createdBy(HarnessSupport.actorKey(actor, defaultActor))
                    .createdAtEpochMs(currentTime)
                    .metadata(new LinkedHashMap<String, Object>())
                    .build();
            ctx.insertRelation(relation);
            ctx.appendEvent("relation.created", HarnessEntityIndex.TYPE_RELATION, relationId, 1L,
                    HarnessSupport.actorKey(actor, defaultActor),
                    HarnessSupport.mapOf("type", RelationType.PARENT_OF, "from", parentId, "to", taskId),
                    HarnessJson.toJson(relation), null);
        }
        ctx.appendEvent("task.created", HarnessEntityIndex.TYPE_TASK, taskId, 1L,
                HarnessSupport.actorKey(actor, defaultActor),
                HarnessSupport.mapOf("title", title, "parentTaskId", parentId,
                        "frozenContractDigest", frozen == null ? null : frozen.getContractDigest()),
                taskEntity.getPayloadJson(), null);
        return task;
    }

    private TaskRecord createTaskInternal(HarnessState state,
                                          HarnessTaskSpec spec,
                                          String taskId,
                                          HarnessActor actor) {
        if (state.getTasks().containsKey(taskId)) {
            throw new HarnessConflictException("task already exists: " + taskId);
        }
        String title = HarnessSupport.requireText(spec.getTitle(), "task title");
        String parentId = HarnessSupport.trimToNull(spec.getParentTaskId());
        String taskScope = HarnessSupport.normalizeScope(spec.getScopeKey());
        if (parentId != null) {
            TaskRecord parent = HarnessSupport.requireTask(state, parentId);
            if (taskScope != null) {
                HarnessSupport.assertSameScope(taskScope, parent.getScopeKey(),
                        "child task and parent task scopes must match");
            }
            if (taskScope == null) {
                taskScope = parent.getScopeKey();
            }
            if (HarnessProjectionEngine.wouldCreateCycle(state, RelationType.PARENT_OF, parentId, taskId)) {
                throw new HarnessConflictException("parent relation would create a cycle");
            }
        }
        long currentTime = HarnessSupport.now();
        TaskRecord task = TaskRecord.builder()
                .taskId(taskId)
                .scopeKey(taskScope)
                .title(title)
                .goal(spec.getGoal())
                .plan(spec.getPlan())
                .status(TaskStatus.PLANNED)
                .priority(spec.getPriority())
                .workId(HarnessSupport.trimToNull(spec.getWorkId()))
                .verticalKind(HarnessSupport.trimToNull(spec.getVerticalKind()))
                .targetNodeId(HarnessSupport.trimToNull(spec.getTargetNodeId()))
                .requiredTags(HarnessSupport.copyList(spec.getRequiredTags()))
                .assignedAgentId(HarnessSupport.trimToNull(spec.getAssignedAgentId()))
                .budgetPolicy(spec.getBudgetPolicy() == null ? null : spec.getBudgetPolicy().copy())
                .createdBy(HarnessSupport.actorKey(actor, defaultActor))
                .createdAtEpochMs(currentTime)
                .updatedAtEpochMs(currentTime)
                .version(1L)
                .tags(HarnessSupport.copyList(spec.getTags()))
                .metadata(HarnessSupport.copyMap(spec.getMetadata()))
                .build();
        FrozenTaskContract frozen = FrozenTaskContract.captureForCreation(contract, task);
        if (frozen != null) {
            task.setFrozenContract(frozen);
        }
        state.getTasks().put(taskId, task);
        if (parentId != null) {
            String relationId = HarnessSupport.valueOrGenerated(null, "rel_");
            RelationRecord relation = RelationRecord.builder()
                    .relationId(relationId)
                    .scopeKey(task.getScopeKey())
                    .type(RelationType.PARENT_OF)
                    .fromKind(EntityKind.TASK)
                    .fromId(parentId)
                    .toKind(EntityKind.TASK)
                    .toId(taskId)
                    .createdBy(HarnessSupport.actorKey(actor, defaultActor))
                    .createdAtEpochMs(currentTime)
                    .metadata(new LinkedHashMap<String, Object>())
                    .build();
            state.getRelations().put(relationId, relation);
            eventJournal.addEvent(state, "relation.created", relationId, actor, HarnessSupport.mapOf(
                    "type", RelationType.PARENT_OF, "from", parentId, "to", taskId));
        }
        eventJournal.addEvent(state, "task.created", taskId, actor, HarnessSupport.mapOf(
                "title", title, "parentTaskId", parentId,
                "frozenContractDigest", frozen == null ? null : frozen.getContractDigest()));
        return task;
    }

    private void cancelTaskActivity(HarnessIncrementalStore.WriteContext ctx,
                                    String taskId,
                                    String reason,
                                    HarnessActor actor) {
        long currentTime = HarnessSupport.now();
        String cancellationReason = reason == null || reason.trim().isEmpty()
                ? "task cancelled" : reason;
        String actorKey = HarnessSupport.actorKey(actor, defaultActor);
        for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_WAIT, taskId)) {
            WaitRecord wait = row == null ? null : row.decode(WaitRecord.class);
            if (wait == null || !HarnessSupport.safeEquals(taskId, wait.getTaskId())
                    || !WaitStatus.OPEN.equals(wait.getStatus())) {
                continue;
            }
            wait.setStatus(WaitStatus.CANCELLED);
            wait.setResolvedAtEpochMs(currentTime);
            Map<String, Object> payload = wait.getPayload() == null
                    ? new LinkedHashMap<String, Object>() : wait.getPayload();
            payload.put("cancellationReason", cancellationReason);
            wait.setPayload(payload);
            HarnessEntityRecord updatedWait = HarnessEntityIndex.fromWait(
                    ctx.getTenantId(), ctx.getHarnessId(), wait);
            updatedWait.setEntityVersion(row.getEntityVersion() + 1L);
            ctx.updateEntityOptimistic(updatedWait, row.getEntityVersion());
            ctx.appendEvent("wait.cancelled", HarnessEntityIndex.TYPE_WAIT, wait.getWaitId(),
                    updatedWait.getEntityVersion(), actorKey,
                    HarnessSupport.mapOf("taskId", taskId, "reason", cancellationReason),
                    updatedWait.getPayloadJson(), null);
        }
        for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_TOOL_INVOCATION, taskId)) {
            ToolInvocationRecord invocation = row == null ? null : row.decode(ToolInvocationRecord.class);
            if (invocation == null || !HarnessSupport.safeEquals(taskId, invocation.getTaskId())
                    || (ToolInvocationStatus.STARTED != invocation.getStatus()
                    && ToolInvocationStatus.WAITING != invocation.getStatus())) {
                continue;
            }
            invocation.setStatus(ToolInvocationStatus.CANCELLED);
            invocation.setError(cancellationReason);
            invocation.setUpdatedAtEpochMs(currentTime);
            invocation.setVersion(invocation.getVersion() + 1L);
            HarnessEntityRecord updatedInv = HarnessEntityIndex.fromToolInvocation(
                    ctx.getTenantId(), ctx.getHarnessId(), invocation);
            updatedInv.setEntityVersion(Math.max(invocation.getVersion(), row.getEntityVersion() + 1L));
            ctx.updateEntityOptimistic(updatedInv, row.getEntityVersion());
            ctx.appendEvent("tool.invocation_cancelled", HarnessEntityIndex.TYPE_TOOL_INVOCATION,
                    invocation.getInvocationId(), updatedInv.getEntityVersion(), actorKey,
                    HarnessSupport.mapOf("taskId", taskId, "executionId", invocation.getExecutionId(),
                            "waitId", invocation.getWaitId(), "operationId", invocation.getOperationId(),
                            "reason", cancellationReason),
                    updatedInv.getPayloadJson(), null);
        }
        for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_EXECUTION, taskId)) {
            ExecutionRecord execution = row == null ? null : row.decode(ExecutionRecord.class);
            if (execution == null || !HarnessSupport.safeEquals(taskId, execution.getTaskId())
                    || (ExecutionStatus.READY != execution.getStatus()
                    && ExecutionStatus.WAITING != execution.getStatus())) {
                continue;
            }
            execution.setStatus(ExecutionStatus.CANCELLED);
            execution.setWaitId(null);
            execution.setOperationId(null);
            execution.setError(cancellationReason);
            execution.setFinishedAtEpochMs(currentTime);
            execution.setUpdatedAtEpochMs(currentTime);
            execution.setVersion(execution.getVersion() + 1L);
            HarnessEntityRecord updatedExec = HarnessEntityIndex.fromExecution(
                    ctx.getTenantId(), ctx.getHarnessId(), execution);
            updatedExec.setEntityVersion(Math.max(execution.getVersion(), row.getEntityVersion() + 1L));
            ctx.updateEntityOptimistic(updatedExec, row.getEntityVersion());
            ctx.appendEvent("execution.cancelled", HarnessEntityIndex.TYPE_EXECUTION,
                    execution.getExecutionId(), updatedExec.getEntityVersion(), actorKey,
                    HarnessSupport.mapOf("taskId", taskId, "reason", cancellationReason),
                    updatedExec.getPayloadJson(), null);
        }
    }

    private void requireTaskTransition(TaskStatus from, TaskStatus to) {
        if (from == to) {
            return;
        }
        boolean allowed = false;
        if (TaskStatus.PLANNED.equals(from)) {
            allowed = to == TaskStatus.ACTIVE || to == TaskStatus.BLOCKED || to == TaskStatus.CANCELLED;
        }
        if (TaskStatus.ACTIVE.equals(from)) {
            allowed = to == TaskStatus.WAITING || to == TaskStatus.BLOCKED
                    || to == TaskStatus.IN_REVIEW || to == TaskStatus.CANCELLED;
        }
        if (TaskStatus.WAITING.equals(from)) {
            allowed = to == TaskStatus.ACTIVE || to == TaskStatus.BLOCKED || to == TaskStatus.CANCELLED;
        }
        if (TaskStatus.BLOCKED.equals(from)) {
            allowed = to == TaskStatus.PLANNED || to == TaskStatus.ACTIVE || to == TaskStatus.CANCELLED;
        }
        if (TaskStatus.IN_REVIEW.equals(from)) {
            allowed = to == TaskStatus.ACTIVE || to == TaskStatus.CANCELLED;
        }
        if (!allowed || TaskStatus.DONE.equals(from) || TaskStatus.CANCELLED.equals(from)) {
            throw new HarnessConflictException("illegal task transition: " + from + " -> " + to);
        }
    }

    private String taskSpecScope(HarnessState state, HarnessTaskSpec spec) {
        String taskScope = HarnessSupport.normalizeScope(spec.getScopeKey());
        String parentTaskId = HarnessSupport.trimToNull(spec.getParentTaskId());
        if (parentTaskId == null) {
            return taskScope;
        }
        TaskRecord parent = HarnessSupport.requireTask(state, parentTaskId);
        if (taskScope != null) {
            HarnessSupport.assertSameScope(taskScope, parent.getScopeKey(),
                    "child task and parent task scopes must match");
        }
        return taskScope == null ? HarnessSupport.normalizeScope(parent.getScopeKey()) : taskScope;
    }

    private String taskSpecScope(HarnessIncrementalStore.ReadContext ctx, HarnessTaskSpec spec) {
        String taskScope = HarnessSupport.normalizeScope(spec.getScopeKey());
        String parentTaskId = HarnessSupport.trimToNull(spec.getParentTaskId());
        if (parentTaskId == null) {
            return taskScope;
        }
        TaskRecord parent = requireTask(ctx, parentTaskId);
        if (taskScope != null) {
            HarnessSupport.assertSameScope(taskScope, parent.getScopeKey(),
                    "child task and parent task scopes must match");
        }
        return taskScope == null ? HarnessSupport.normalizeScope(parent.getScopeKey()) : taskScope;
    }

    private HarnessTaskSpec withScope(HarnessTaskSpec spec, String scopeKey) {
        String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        if (HarnessSupport.safeEquals(normalizedScope, HarnessSupport.normalizeScope(spec.getScopeKey()))) {
            return spec;
        }
        return spec.toBuilder().scopeKey(normalizedScope).build();
    }

    private TaskRecord requireTask(HarnessIncrementalStore.ReadContext ctx, String taskId) {
        TaskRecord task = ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, taskId, TaskRecord.class);
        if (task == null) {
            throw new HarnessValidationException("task not found: " + taskId);
        }
        return task;
    }

    private String idempotentId(HarnessState state, String entityType, String scopeKey, String key) {
        String normalizedKey = HarnessSupport.trimToNull(key);
        if (normalizedKey == null) return null;
        String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        String namespacedId = state.getIdempotency().get(
                HarnessSupport.idempotencyNamespace(entityType, normalizedScope, normalizedKey));
        if (namespacedId != null && state.getTasks().containsKey(namespacedId)
                && HarnessSupport.safeEquals(normalizedScope,
                HarnessProjectionEngine.entityScope(state, EntityKind.TASK, namespacedId))) {
            return namespacedId;
        }
        String legacyId = state.getIdempotency().get(normalizedKey);
        if (legacyId != null && state.getTasks().containsKey(legacyId)
                && HarnessSupport.safeEquals(normalizedScope,
                HarnessProjectionEngine.entityScope(state, EntityKind.TASK, legacyId))) {
            return legacyId;
        }
        return null;
    }

    private void rememberIdempotency(HarnessState state, String entityType, String scopeKey, String key, String id) {
        String normalizedKey = HarnessSupport.trimToNull(key);
        if (normalizedKey != null && id != null) {
            state.getIdempotency().put(HarnessSupport.idempotencyNamespace(entityType,
                    HarnessSupport.normalizeScope(scopeKey), normalizedKey), id);
        }
    }

    private String idempotentId(HarnessIncrementalStore.ReadContext ctx, String entityType, String scopeKey, String key) {
        String normalizedKey = HarnessSupport.trimToNull(key);
        if (normalizedKey == null) return null;
        String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        String namespacedId = ctx.getIdempotencyTarget(
                HarnessSupport.idempotencyNamespace(entityType, normalizedScope, normalizedKey));
        if (namespacedId != null && ctx.entityExists(HarnessEntityIndex.TYPE_TASK, namespacedId)
                && HarnessSupport.safeEquals(normalizedScope,
                HarnessProjectionEngine.entityScope(ctx, EntityKind.TASK, namespacedId))) {
            return namespacedId;
        }
        String legacyId = ctx.getIdempotencyTarget(normalizedKey);
        if (legacyId != null && ctx.entityExists(HarnessEntityIndex.TYPE_TASK, legacyId)
                && HarnessSupport.safeEquals(normalizedScope,
                HarnessProjectionEngine.entityScope(ctx, EntityKind.TASK, legacyId))) {
            return legacyId;
        }
        return null;
    }

    private void rememberIdempotency(HarnessIncrementalStore.WriteContext ctx, String entityType, String scopeKey, String key, String id) {
        String normalizedKey = HarnessSupport.trimToNull(key);
        if (normalizedKey != null && id != null) {
            ctx.putIdempotency(HarnessSupport.idempotencyNamespace(entityType,
                    HarnessSupport.normalizeScope(scopeKey), normalizedKey), id);
        }
    }
}
