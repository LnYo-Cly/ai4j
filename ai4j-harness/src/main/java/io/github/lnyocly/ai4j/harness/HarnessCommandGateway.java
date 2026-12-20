package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.agent.session.AgentSessionSnapshot;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The only command surface that mutates a Harness ledger.
 *
 * <p>The gateway is deliberately domain neutral. Applications decide what a
 * task means, while this facade coordinates durable task decomposition,
 * dependency safety, provenance, leases, epoch fencing, CQRS event journaling,
 * projections, waits, checkpoints, and completion gates via cohesive
 * collaborators ({@link HarnessEventJournal}, {@link HarnessProjectionEngine},
 * and {@link HarnessLeaseCoordinator}).</p>
 */
public final class HarnessCommandGateway implements AutoCloseable {

    public static final long DEFAULT_BLOB_OFFLOAD_THRESHOLD_BYTES = 64L * 1024L;

    private final HarnessStore store;
    private final HarnessIncrementalStore incrementalStore;
    private final HarnessContract contract;
    private final HarnessActor defaultActor;
    private final HarnessEventJournal eventJournal;
    private final HarnessProjectionEngine projectionEngine;
    private final HarnessLeaseCoordinator leaseCoordinator;
    private final HarnessBudgetCoordinator budgetCoordinator;
    private final KnowledgeLedgerService knowledgeLedgerService;
    private final GovernanceReviewService governanceReviewService;
    private final AgendaQueryService agendaQueryService;
    private final ExecutionCoordinationService executionCoordinationService;
    private final ToolInvocationCommandService toolInvocationCommandService;
    private final TaskLifecycleCommandService taskLifecycleCommandService;
    private final DecisionAndFactCommandService decisionAndFactCommandService;
    private final SubmissionAndCompletionCommandService submissionAndCompletionCommandService;
    private final WaitAndApprovalCommandService waitAndApprovalCommandService;
    private volatile HarnessBlobStore blobStore;
    private volatile long blobOffloadThresholdBytes = DEFAULT_BLOB_OFFLOAD_THRESHOLD_BYTES;

    public HarnessCommandGateway(HarnessStore store) {
        this(store, HarnessContract.builder().build(), HarnessActor.agent("harness-agent"));
    }

    public HarnessCommandGateway(HarnessStore store,
                                 HarnessContract contract,
                                 HarnessActor defaultActor) {
        if (store == null) {
            throw new IllegalArgumentException("Harness store is required");
        }
        this.store = store;
        this.incrementalStore = HarnessIncrementalAccess.of(this.store);
        this.contract = contract == null ? HarnessContract.builder().build() : contract;
        this.defaultActor = HarnessSupport.normalizeActor(defaultActor, HarnessActor.agent("harness-agent"));
        this.eventJournal = new HarnessEventJournal(this.store, this.defaultActor);
        this.projectionEngine = new HarnessProjectionEngine(this.store, this.contract);
        this.leaseCoordinator = new HarnessLeaseCoordinator(
                this.store, this.contract, this.eventJournal, this.defaultActor);
        this.budgetCoordinator = new HarnessBudgetCoordinator(this.eventJournal, this.defaultActor);
        this.knowledgeLedgerService = new KnowledgeLedgerService(
                this.store, this.contract, this.eventJournal, this.defaultActor);
        this.governanceReviewService = new GovernanceReviewService(
                this.store, this.contract, this.eventJournal, this.projectionEngine, this.defaultActor);
        this.agendaQueryService = new AgendaQueryService(
                this.store, this.contract, this.eventJournal, this.projectionEngine,
                this.leaseCoordinator, this.defaultActor);
        this.executionCoordinationService = new ExecutionCoordinationService(
                this.store, this.eventJournal, this.leaseCoordinator, this.defaultActor);
        this.toolInvocationCommandService = new ToolInvocationCommandService(
                this.store, this.incrementalStore, this.contract, this.eventJournal, this.defaultActor);
        this.taskLifecycleCommandService = new TaskLifecycleCommandService(
                this.store, this.incrementalStore, this.contract, this.eventJournal, this.defaultActor);
        this.decisionAndFactCommandService = new DecisionAndFactCommandService(
                this.store, this.incrementalStore, this.contract, this.eventJournal, this.defaultActor);
        this.submissionAndCompletionCommandService = new SubmissionAndCompletionCommandService(
                this.store, this.incrementalStore, this.contract, this.eventJournal,
                this.projectionEngine, this.leaseCoordinator, this.governanceReviewService,
                this.decisionAndFactCommandService, this.defaultActor);
        this.waitAndApprovalCommandService = new WaitAndApprovalCommandService(
                this.store, this.incrementalStore, this.eventJournal,
                this.toolInvocationCommandService, this.defaultActor);
    }

    public void setBlobStore(HarnessBlobStore blobStore) {
        this.blobStore = blobStore;
        this.knowledgeLedgerService.setBlobStore(blobStore);
    }

    public HarnessBlobStore getBlobStore() {
        return blobStore;
    }

    public void setBlobOffloadThresholdBytes(long thresholdBytes) {
        long effective = Math.max(0L, thresholdBytes);
        this.blobOffloadThresholdBytes = effective;
        this.knowledgeLedgerService.setBlobOffloadThresholdBytes(effective);
    }

    public long getBlobOffloadThresholdBytes() {
        return blobOffloadThresholdBytes;
    }

    /**
     * @deprecated Direct store access is deprecated; route through typed gateway commands
     * or {@link #incrementalStore()}. Retained temporarily for external module migration.
     */
    @Deprecated
    public HarnessStore getStore() { return store; }
    public HarnessIncrementalStore incrementalStore() { return incrementalStore; }

    public HarnessContract getContract() {
        return contract;
    }

    public HarnessActor getDefaultActor() {
        return HarnessSupport.copyActor(defaultActor);
    }

    public HarnessEventJournal getEventJournal() {
        return eventJournal;
    }

    public HarnessProjectionEngine getProjectionEngine() {
        return projectionEngine;
    }

    public HarnessLeaseCoordinator getLeaseCoordinator() {
        return leaseCoordinator;
    }

    public KnowledgeLedgerService getKnowledgeLedgerService() {
        return knowledgeLedgerService;
    }

    public GovernanceReviewService getGovernanceReviewService() {
        return governanceReviewService;
    }

    public AgendaQueryService getAgendaQueryService() {
        return agendaQueryService;
    }

    public ExecutionCoordinationService getExecutionCoordinationService() {
        return executionCoordinationService;
    }

    public HarnessState getState() {
        return projectionEngine.getState();
    }

    // ---- Read Projections & Cursor Pagination ----

    public TaskRecord getTask(String taskId) {
        return projectionEngine.getTask(taskId);
    }

    /** Returns a Task only when it belongs to the caller's opaque scope. */
    public TaskRecord getTaskInScope(String taskId, String scopeKey) {
        return projectionEngine.getTaskInScope(taskId, scopeKey);
    }

    public List<TaskRecord> listTasks() {
        return listTasks(null);
    }

    public List<TaskRecord> listTasks(String scopeKey) {
        return projectionEngine.listTasks(scopeKey);
    }

    public CursorPage<TaskRecord> listTasksPage(TaskStatus status, String cursor, int limit) {
        return projectionEngine.listTasksPage(status, cursor, limit);
    }

    public CursorPage<TaskRecord> listTasksPage(String scopeKey,
                                                TaskStatus status,
                                                String cursor,
                                                int limit) {
        return projectionEngine.listTasksPage(scopeKey, status, cursor, limit);
    }

    public CursorPage<HarnessEntityRecord> listEntitiesPage(String entityType,
                                                            String statusFilter,
                                                            String cursor,
                                                            int limit) {
        return projectionEngine.listEntitiesPage(entityType, statusFilter, cursor, limit);
    }

    public CursorPage<HarnessEntityRecord> listEntitiesPage(String entityType,
                                                            String scopeKey,
                                                            String statusFilter,
                                                            String cursor,
                                                            int limit) {
        return projectionEngine.listEntitiesPage(entityType, scopeKey, statusFilter, cursor, limit);
    }

    public CursorPage<WorkRecord> listWorksPage(String scopeKey,
                                                WorkStatus status,
                                                String cursor,
                                                int limit) {
        return projectionEngine.listWorksPage(scopeKey, status, cursor, limit);
    }

    public CursorPage<ExecutionRecord> listExecutionsPage(String scopeKey,
                                                          ExecutionStatus status,
                                                          String cursor,
                                                          int limit) {
        return projectionEngine.listExecutionsPage(scopeKey, status, cursor, limit);
    }

    public SubmissionRecord getSubmission(String submissionId) {
        return projectionEngine.getSubmission(submissionId);
    }

    public List<SubmissionRecord> listSubmissionsForTask(String taskId) {
        String id = HarnessSupport.trimToNull(taskId);
        if (id == null) {
            return Collections.emptyList();
        }
        List<SubmissionRecord> result = new ArrayList<SubmissionRecord>();
        List<HarnessEntityRecord> rows = incrementalStore.listEntitiesByTask(HarnessEntityIndex.TYPE_SUBMISSION, id);
        for (HarnessEntityRecord row : rows) {
            SubmissionRecord sub = row == null ? null : row.decode(SubmissionRecord.class);
            if (sub != null && id.equals(sub.getTaskId())) {
                result.add(sub.copy());
            }
        }
        Collections.sort(result, new java.util.Comparator<SubmissionRecord>() {
            @Override
            public int compare(SubmissionRecord left, SubmissionRecord right) {
                int vCmp = Integer.compare(left.effectiveSubmissionVersion(), right.effectiveSubmissionVersion());
                if (vCmp != 0) {
                    return vCmp;
                }
                return Long.compare(left.getCreatedAtEpochMs(), right.getCreatedAtEpochMs());
            }
        });
        return result;
    }

    public List<ReviewRecord> listReviewsForSubmission(String submissionId) {
        String subKey = HarnessSupport.trimToNull(submissionId);
        if (subKey == null) {
            return Collections.emptyList();
        }
        List<ReviewRecord> result = new ArrayList<ReviewRecord>();
        List<HarnessEntityRecord> rows = incrementalStore.listEntitiesByRef(HarnessEntityIndex.TYPE_REVIEW, subKey);
        for (HarnessEntityRecord row : rows) {
            ReviewRecord rev = row == null ? null : row.decode(ReviewRecord.class);
            if (rev != null && subKey.equals(rev.getSubmissionId())) {
                result.add(rev.copy());
            }
        }
        Collections.sort(result, new java.util.Comparator<ReviewRecord>() {
            @Override
            public int compare(ReviewRecord left, ReviewRecord right) {
                return Long.compare(left.getCreatedAtEpochMs(), right.getCreatedAtEpochMs());
            }
        });
        return result;
    }

    public VersionedGovernanceSupport.GateSummary evaluateSubmissionGates(String submissionId) {
        final String subKey = HarnessSupport.requireText(submissionId, "submission id");
        return incrementalStore.inReadTransaction(ctx -> {
            SubmissionRecord submission = ctx.getEntityAs(
                    HarnessEntityIndex.TYPE_SUBMISSION, subKey, SubmissionRecord.class);
            if (submission == null) {
                throw new HarnessValidationException(
                        VersionedGovernanceSupport.ERROR_SUBMISSION_NOT_FOUND,
                        "submission not found: " + subKey);
            }
            TaskRecord task = requireTask(ctx, submission.getTaskId());
            Set<String> requiredChecks = projectionEngine.effectiveRequiredChecks(ctx, task, submission);
            HarnessState scoped = VersionedGovernanceSupport.buildScopedSubmissionState(ctx, task, submission);
            return VersionedGovernanceSupport.evaluateGateReadiness(scoped, contract, task, submission, requiredChecks);
        });
    }

    public List<TaskRecord> listRunnableTasks() {
        return listRunnableTasks(null);
    }

    public List<TaskRecord> listRunnableTasks(String scopeKey) {
        return projectionEngine.listRunnableTasks(scopeKey);
    }

    public ExecutionRecord getExecution(String executionId) {
        return projectionEngine.getExecution(executionId);
    }

    public List<ExecutionRecord> listExecutions() {
        return projectionEngine.listExecutions();
    }

    public WaitRecord getWait(String waitId) {
        return projectionEngine.getWait(waitId);
    }

    /**
     * Returns every unresolved wait belonging to one Execution in creation order.
     */
    public List<WaitRecord> listOpenWaits(String executionId) {
        return projectionEngine.listOpenWaits(executionId);
    }

    public AgentSessionSnapshot getSessionSnapshot(String sessionId) {
        return projectionEngine.getSessionSnapshot(sessionId);
    }

    public CheckpointRecord getCheckpoint(String checkpointId) {
        return projectionEngine.getCheckpoint(checkpointId);
    }

    public WakeupRecord getLatestWakeup(String executionId) {
        return projectionEngine.getLatestWakeup(executionId);
    }

    public List<WaitRecord> listOpenWaits() {
        return listOpenWaitsInScope(null);
    }

    public List<WaitRecord> listOpenWaitsInScope(String scopeKey) {
        return projectionEngine.listOpenWaitsInScope(scopeKey);
    }

    public List<FactRecord> listFactsInScope(String scopeKey) {
        return projectionEngine.listFactsInScope(scopeKey);
    }

    public List<DecisionRecord> listDecisionsInScope(String scopeKey) {
        return projectionEngine.listDecisionsInScope(scopeKey);
    }

    public List<EvidenceRecord> listEvidenceInScope(String scopeKey) {
        return projectionEngine.listEvidenceInScope(scopeKey);
    }

    public List<RelationRecord> listRelations() {
        return listRelationsInScope(null);
    }

    public List<RelationRecord> listRelationsInScope(String scopeKey) {
        return projectionEngine.listRelationsInScope(scopeKey);
    }

    public RelationRecord getRelation(String relationId) {
        return projectionEngine.getRelation(relationId);
    }

    /** Returns a Relation only when it belongs to the caller's opaque scope. */
    public RelationRecord getRelationInScope(String relationId, String scopeKey) {
        return projectionEngine.getRelationInScope(relationId, scopeKey);
    }

    public ToolInvocationRecord getToolInvocation(String invocationId) {
        return projectionEngine.getToolInvocation(invocationId);
    }

    public ToolInvocationRecord getToolInvocationInScope(String invocationId, String scopeKey) {
        return projectionEngine.getToolInvocationInScope(invocationId, scopeKey);
    }

    public List<ToolInvocationRecord> listToolInvocationsInScope(String scopeKey) {
        return projectionEngine.listToolInvocationsInScope(scopeKey);
    }

    public List<HarnessRule> listLearnedRulesInScope(String scopeKey) {
        return projectionEngine.listLearnedRulesInScope(scopeKey);
    }

    public boolean toolRequiresTask(String executionId, String toolName) {
        return contract.requiresTaskForTool(toolName)
                || projectionEngine.hasLearnedToolRule(executionId, toolName, RuleKind.REQUIRE_TASK_FOR_TOOL);
    }

    public boolean toolRequiresApproval(String executionId, String toolName) {
        return contract.requiresApprovalForTool(toolName)
                || projectionEngine.hasLearnedToolRule(executionId, toolName, RuleKind.REQUIRE_APPROVAL_FOR_TOOL);
    }

    public List<AcceptanceRecord> listAcceptances(String executionId) {
        return projectionEngine.listAcceptances(executionId);
    }

    /** Returns the durable repair lineage from a root execution to the given execution. */
    public List<ExecutionRecord> listExecutionLineage(String executionId) {
        return projectionEngine.listExecutionLineage(executionId);
    }

    /** Returns acceptance records attached to every execution in the lineage, root first. */
    public List<AcceptanceRecord> listAcceptanceLineage(String executionId) {
        return projectionEngine.listAcceptanceLineage(executionId);
    }

    public HarnessLineageSummary summarizeLineage(String executionId) {
        return projectionEngine.summarizeLineage(executionId);
    }

    public Map<String, Object> delivery(String waitId) {
        WaitRecord wait = getWait(waitId);
        if (wait == null || wait.getPayload() == null) {
            return Collections.emptyMap();
        }
        Object value = wait.getPayload().get("delivery");
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("value", value);
        result.put("waitId", wait.getWaitId());
        result.put("type", wait.getType());
        return result;
    }

    // ---- CQRS Event Ledger, Epoch Fencing & Fenced Mutations ----

    /** Records a durable observation without exposing the store to callers. */
    public HarnessEventRecord recordEvent(String type,
                                          String entityId,
                                          Map<String, Object> payload,
                                          HarnessActor actor) {
        return eventJournal.recordEvent(type, entityId, payload, actor);
    }

    public List<HarnessEventRecord> eventsSince(long afterSeq, int limit) { return eventJournal.eventsSince(afterSeq, limit); }

    public List<HarnessEventRecord> latestEvents(int limit) { return eventJournal.latestEvents(limit); }

    public WriterEpochFence claimWriterEpoch(String nodeId, long expectedEpoch) {
        return leaseCoordinator.claimWriterEpoch(nodeId, expectedEpoch);
    }

    public WriterEpochFence currentWriterEpoch() {
        return leaseCoordinator.currentWriterEpoch();
    }

    public MutationReceipt executeFencedMutation(String entityType,
                                                 String entityId,
                                                 String eventType,
                                                 Long expectedVersion,
                                                 long writerEpoch,
                                                 String idempotencyKey,
                                                 Map<String, Object> payload,
                                                 HarnessActor actor) {
        return eventJournal.executeFencedMutation(entityType, entityId, eventType,
                expectedVersion, writerEpoch, idempotencyKey, payload, actor);
    }

    public MutationReceipt executeFencedMutation(HarnessEventRecord event) {
        return eventJournal.appendEventAndProject(event);
    }

    public MutationReceipt executeFencedMutation(HarnessEventRecord event,
                                                 String entityStatus,
                                                 String entityPayloadJson) {
        return eventJournal.appendEventAndProject(event, entityStatus, entityPayloadJson);
    }

    public int rebuildEntitiesFromEvents() {
        return eventJournal.rebuildEntitiesFromEvents();
    }

    public List<HarnessEntityRecord> snapshotProjectedEntities() {
        return projectionEngine.snapshotProjectedEntities();
    }

    public boolean applySyncedEntity(final HarnessEntityRecord entity, final HarnessActor actor) {
        if (entity == null) {
            return false;
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return write(new HarnessSupport.StateCommand<Boolean>() {
            @Override
            public Boolean apply(HarnessState state) {
                boolean applied = HarnessProjectionEngine.applyProjectedEntity(state, entity);
                if (applied) {
                    eventJournal.addEvent(state, "fleet.entity_synced", entity.getEntityId(),
                            effectiveActor, HarnessSupport.mapOf("entityType", entity.getEntityType(),
                                    "entityVersion", entity.getEntityVersion(), "status", entity.getStatus()));
                }
                return Boolean.valueOf(applied);
            }
        }).booleanValue();
    }

    // ---- Tool Invocations & Approvals ----

    ToolInvocationRecord findApprovedWaitingToolInvocation(String executionId,
                                                           String scopeKey,
                                                           String toolName,
                                                           String callId,
                                                           String arguments) {
        return toolInvocationCommandService.findApprovedWaitingToolInvocation(
                executionId, scopeKey, toolName, callId, arguments);
    }

    public ToolInvocationRecord beginToolInvocation(HarnessToolInvocationSpec spec) {
        return beginToolInvocation(spec, defaultActor);
    }

    public ToolInvocationRecord beginToolInvocation(HarnessToolInvocationSpec spec, HarnessActor actor) {
        return reserveToolInvocation(spec, actor).getInvocation();
    }

    public ToolInvocationReservation reserveToolInvocation(HarnessToolInvocationSpec spec) {
        return reserveToolInvocation(spec, defaultActor);
    }

    public ToolInvocationReservation reserveToolInvocation(HarnessToolInvocationSpec spec, HarnessActor actor) {
        return toolInvocationCommandService.reserveToolInvocation(spec, actor);
    }

    public ToolInvocationRecord markToolInvocationWaiting(String invocationId, String operationId, String waitId) {
        return markToolInvocationWaiting(invocationId, operationId, waitId, defaultActor);
    }

    public ToolInvocationRecord markToolInvocationWaiting(String invocationId,
                                                          String operationId,
                                                          String waitId,
                                                          HarnessActor actor) {
        return toolInvocationCommandService.markToolInvocationWaiting(invocationId, operationId, waitId, actor);
    }

    public ToolInvocationRecord completeToolInvocation(String invocationId,
                                                       ToolInvocationStatus status,
                                                       String operationId,
                                                       String waitId,
                                                       String output,
                                                       String error) {
        return completeToolInvocation(invocationId, status, operationId, waitId, output, error, defaultActor);
    }

    public ToolInvocationRecord completeToolInvocation(String invocationId,
                                                       ToolInvocationStatus status,
                                                       String operationId,
                                                       String waitId,
                                                       String output,
                                                       String error,
                                                       HarnessActor actor) {
        return toolInvocationCommandService.completeToolInvocation(
                invocationId, status, operationId, waitId, output, error, actor);
    }

    public ToolInvocationRecord reconcileToolInvocation(String invocationId,
                                                        ToolInvocationStatus resolution,
                                                        String output,
                                                        String error,
                                                        HarnessActor actor) {
        return toolInvocationCommandService.reconcileToolInvocation(invocationId, resolution, output, error, actor);
    }

    // ---- Tasks & Relations ----

    public TaskRecord createTask(HarnessTaskSpec spec) {
        return createTask(spec, defaultActor);
    }

    public TaskRecord createTask(HarnessTaskSpec spec, HarnessActor actor) {
        return taskLifecycleCommandService.createTask(spec, actor);
    }

    /** Creates a Task and attaches an unbound Execution in one durable state mutation. */
    public TaskRecord createTaskAndAttachExecution(HarnessTaskSpec spec, String executionId, HarnessActor actor) {
        return taskLifecycleCommandService.createTaskAndAttachExecution(spec, executionId, actor);
    }

    public List<TaskRecord> splitTask(String parentTaskId, List<HarnessTaskSpec> children) {
        return splitTask(parentTaskId, children, defaultActor);
    }

    public List<TaskRecord> splitTask(String parentTaskId, List<HarnessTaskSpec> children, HarnessActor actor) {
        return taskLifecycleCommandService.splitTask(parentTaskId, children, actor);
    }

    public TaskRecord updateTask(String taskId,
                                 String title,
                                 String goal,
                                 String plan,
                                 Map<String, Object> metadata) {
        return updateTask(taskId, title, goal, plan, metadata, defaultActor);
    }

    public TaskRecord updateTask(String taskId,
                                 String title,
                                 String goal,
                                 String plan,
                                 Map<String, Object> metadata,
                                 HarnessActor actor) {
        return taskLifecycleCommandService.updateTask(taskId, title, goal, plan, metadata, actor);
    }

    public TaskRecord transitionTask(String taskId, TaskStatus target, String reason) {
        return transitionTask(taskId, target, reason, defaultActor);
    }

    public TaskRecord transitionTask(String taskId, TaskStatus target, String reason, HarnessActor actor) {
        return taskLifecycleCommandService.transitionTask(taskId, target, reason, actor);
    }

    /** Returns the creation-time (or migrated) frozen governance contract pinned onto a task, or null. */
    public FrozenTaskContract getFrozenTaskContract(String taskId) {
        TaskRecord task = getTask(taskId);
        return task == null || task.getFrozenContract() == null ? null : task.getFrozenContract().copy();
    }

    /**
     * Explicitly migrates a task's pinned {@link FrozenTaskContract} to the current live contract
     * (optionally switching its preset). Requires human/owner/system supervision.
     */
    public TaskRecord migrateTaskContract(String taskId,
                                          String targetPreset,
                                          String rationale,
                                          HarnessActor actor) {
        return taskLifecycleCommandService.migrateTaskContract(taskId, targetPreset, rationale, actor);
    }

    public RelationRecord addRelation(HarnessRelationSpec spec) {
        return addRelation(spec, defaultActor);
    }

    public RelationRecord addRelation(HarnessRelationSpec spec, HarnessActor actor) {
        return decisionAndFactCommandService.addRelation(spec, actor);
    }

    public RelationRecord addDependency(String taskId, String dependencyTaskId) {
        return addDependency(taskId, dependencyTaskId, defaultActor);
    }

    public RelationRecord addDependency(String taskId, String dependencyTaskId, HarnessActor actor) {
        return addRelation(HarnessRelationSpec.builder()
                .type(RelationType.DEPENDS_ON)
                .fromKind(EntityKind.TASK)
                .fromId(taskId)
                .toKind(EntityKind.TASK)
                .toId(dependencyTaskId)
                .build(), actor);
    }

    // ---- Facts, Decisions, Learned Rules, Evidence & Acceptance ----

    public FactRecord recordFact(HarnessFactSpec spec) {
        return recordFact(spec, defaultActor);
    }

    public FactRecord recordFact(HarnessFactSpec spec, HarnessActor actor) {
        return decisionAndFactCommandService.recordFact(spec, actor);
    }

    public FactRecord invalidateFact(String factId, String reason) {
        return invalidateFact(factId, reason, defaultActor);
    }

    public FactRecord invalidateFact(String factId, String reason, HarnessActor actor) {
        return decisionAndFactCommandService.invalidateFact(factId, reason, actor);
    }

    public DecisionRecord proposeDecision(HarnessDecisionSpec spec) {
        return proposeDecision(spec, defaultActor);
    }

    public DecisionRecord proposeDecision(HarnessDecisionSpec spec, HarnessActor actor) {
        return decisionAndFactCommandService.proposeDecision(spec, actor);
    }

    public DecisionRecord resolveDecision(String decisionId,
                                          DecisionStatus status,
                                          String rationale,
                                          HarnessActor actor) {
        return decisionAndFactCommandService.resolveDecision(decisionId, status, rationale, actor);
    }

    public HarnessRule promoteLesson(String decisionId, HarnessRuleSpec spec) {
        return promoteLesson(decisionId, spec, defaultActor);
    }

    public HarnessRule promoteLesson(String decisionId, HarnessRuleSpec spec, HarnessActor actor) {
        return decisionAndFactCommandService.promoteLesson(decisionId, spec, actor);
    }

    public HarnessRule revokeLesson(String ruleId) {
        return revokeLesson(ruleId, defaultActor);
    }

    public HarnessRule revokeLesson(String ruleId, HarnessActor actor) {
        return decisionAndFactCommandService.revokeLesson(ruleId, actor);
    }

    public EvidenceRecord recordEvidence(HarnessEvidenceSpec spec) {
        return recordEvidence(spec, defaultActor);
    }

    public EvidenceRecord recordEvidence(HarnessEvidenceSpec spec, HarnessActor actor) {
        return decisionAndFactCommandService.recordEvidence(spec, actor);
    }

    public AcceptanceRecord recordAcceptance(AcceptanceRecord record) {
        return recordAcceptance(record, defaultActor);
    }

    public AcceptanceRecord recordAcceptance(AcceptanceRecord record, HarnessActor actor) {
        return submissionAndCompletionCommandService.recordAcceptance(record, actor);
    }

    public AcceptanceRecord bindAcceptanceToSubmission(String acceptanceId, String submissionId) {
        return submissionAndCompletionCommandService.bindAcceptanceToSubmission(acceptanceId, submissionId);
    }

    // ---- Submissions, Reviews & Completion ----

    public SubmissionRecord submitTask(String taskId, String executionId, HarnessSubmissionSpec spec) {
        return submitTask(taskId, executionId, spec, defaultActor);
    }

    public SubmissionRecord submitTaskWithAcceptance(String taskId, String executionId,
                                                     String acceptanceId,
                                                     HarnessSubmissionSpec spec,
                                                     HarnessActor actor) {
        return submitTaskWithAcceptances(taskId, executionId,
                Collections.singletonList(acceptanceId), spec, actor);
    }

    public SubmissionRecord submitTaskWithAcceptances(String taskId,
                                                      String executionId,
                                                      List<String> acceptanceIds,
                                                      HarnessSubmissionSpec spec,
                                                      HarnessActor actor) {
        return submissionAndCompletionCommandService.submitTaskWithAcceptances(
                taskId, executionId, acceptanceIds, spec, actor);
    }

    public SubmissionRecord submitTask(String taskId,
                                       String executionId,
                                       HarnessSubmissionSpec spec,
                                       HarnessActor actor) {
        return submissionAndCompletionCommandService.submitTask(taskId, executionId, spec, actor);
    }

    public ReviewRecord reviewSubmission(String submissionId,
                                         ReviewVerdict verdict,
                                         String findings,
                                         String rationale,
                                         HarnessActor actor) {
        return submissionAndCompletionCommandService.reviewSubmission(submissionId, verdict, findings, rationale, actor);
    }

    public TaskRecord completeTask(String taskId, String submissionId, HarnessActor actor) {
        return submissionAndCompletionCommandService.completeTask(taskId, submissionId, actor);
    }

    // ---- Executions, Leases, Checkpoints, Waits & Wakeups ----

    public ExecutionRecord createExecution(HarnessExecutionSpec spec) {
        return createExecution(spec, defaultActor);
    }

    public ExecutionRecord createExecution(final HarnessExecutionSpec spec, HarnessActor actor) {
        if (spec == null) {
            throw new HarnessValidationException("execution specification is required");
        }
        final String executionId = HarnessSupport.valueOrGenerated(spec.getExecutionId(), "exe_");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return incrementalStore.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<ExecutionRecord>() {
                    @Override
                    public ExecutionRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        String executionScope = executionSpecScope(ctx, spec);
                        String existingId = idempotentId(ctx, HarnessSupport.IDEMPOTENCY_EXECUTION, executionScope,
                                spec.getIdempotencyKey());
                        if (existingId != null) {
                            ExecutionRecord existing = ctx.getEntityAs(
                                    HarnessEntityIndex.TYPE_EXECUTION, existingId, ExecutionRecord.class);
                            if (existing != null) {
                                if (!HarnessSupport.safeEquals(HarnessSupport.trimToNull(spec.getTaskId()),
                                        HarnessSupport.trimToNull(existing.getTaskId()))
                                        || !HarnessSupport.safeEquals(HarnessSupport.trimToNull(spec.getParentExecutionId()),
                                        HarnessSupport.trimToNull(existing.getParentExecutionId()))) {
                                    throw new HarnessConflictException(
                                            "idempotency key belongs to a different execution task or parent");
                                }
                                return existing.copy();
                            }
                        }
                        if (ctx.entityExists(HarnessEntityIndex.TYPE_EXECUTION, executionId)) {
                            throw new HarnessConflictException("execution already exists: " + executionId);
                        }
                        String executionTaskId = HarnessSupport.trimToNull(spec.getTaskId());
                        String parentId = HarnessSupport.trimToNull(spec.getParentExecutionId());
                        if (parentId != null) {
                            ExecutionRecord parent = ctx.getEntityAs(
                                    HarnessEntityIndex.TYPE_EXECUTION, parentId, ExecutionRecord.class);
                            if (parent == null) {
                                throw new HarnessValidationException("parent execution not found: " + parentId);
                            }
                            if (!HarnessSupport.safeEquals(executionTaskId, parent.getTaskId())
                                    || !HarnessSupport.safeEquals(executionScope, parent.getScopeKey())) {
                                throw new HarnessConflictException("parent execution task and scope must match");
                            }
                            if (parent.getStatus() != ExecutionStatus.SUCCEEDED
                                    && parent.getStatus() != ExecutionStatus.FAILED) {
                                throw new HarnessConflictException(
                                        "parent execution must have succeeded or failed; resume or reconcile it first");
                            }
                        }
                        HarnessEntityRecord taskRow = null;
                        TaskRecord task = null;
                        String executionKind = HarnessSupport.trimToNull(spec.getExecutionKind());
                        if (executionKind == null) {
                            executionKind = ExecutionRecord.KIND_IMPLEMENTATION;
                        } else {
                            executionKind = executionKind.toUpperCase(java.util.Locale.ROOT);
                        }
                        boolean isReviewExecution = ExecutionRecord.KIND_REVIEW.equals(executionKind);
                        if (executionTaskId != null) {
                            taskRow = ctx.getEntity(HarnessEntityIndex.TYPE_TASK, executionTaskId);
                            task = taskRow == null ? null : taskRow.decode(TaskRecord.class);
                            if (task == null) {
                                throw new HarnessValidationException("task not found: " + executionTaskId);
                            }
                            if (TaskStatus.DONE.equals(task.getStatus())
                                    || TaskStatus.CANCELLED.equals(task.getStatus())) {
                                throw new HarnessValidationException(
                                        "cannot execute a terminal task: " + executionTaskId);
                            }
                            if (isReviewExecution) {
                                if (!TaskStatus.IN_REVIEW.equals(task.getStatus())) {
                                    throw new HarnessConflictException(
                                            "review execution requires task in IN_REVIEW status ("
                                                    + task.getStatus() + "): " + executionTaskId);
                                }
                                String reviewSubId = HarnessSupport.trimToNull(spec.getReviewSubmissionId());
                                if (reviewSubId != null && task.getSubmissionId() != null
                                        && !reviewSubId.equals(task.getSubmissionId())) {
                                    throw new HarnessConflictException(
                                            "submission is no longer current for task: " + executionTaskId);
                                }
                                ExecutionRecord activeReview = findActiveReviewExecutionIncremental(
                                        ctx, executionTaskId, reviewSubId, spec.getReviewSubmissionDigest());
                                if (activeReview != null) {
                                    return activeReview.copy();
                                }
                            } else if (TaskStatus.BLOCKED.equals(task.getStatus())
                                    || TaskStatus.IN_REVIEW.equals(task.getStatus())) {
                                String errCode = task.getBudgetUsage() != null
                                        && task.getBudgetUsage().isCircuitBroken()
                                        ? HarnessLeaseCoordinator.ERROR_BUDGET_EXCEEDED : null;
                                throw new HarnessConflictException(errCode,
                                        "task cannot create an execution in status "
                                                + task.getStatus() + ": " + executionTaskId);
                            }
                            if (task.getWorkId() != null) {
                                WorkRecord work = ctx.getEntityAs(
                                        HarnessEntityIndex.TYPE_WORK, task.getWorkId(), WorkRecord.class);
                                if (work != null && work.getBudgetUsage() != null
                                        && work.getBudgetUsage().isCircuitBroken()) {
                                    throw new HarnessConflictException(HarnessLeaseCoordinator.ERROR_BUDGET_EXCEEDED,
                                            "work budget circuit breaker is active for work " + work.getWorkId()
                                                    + ": " + work.getBudgetUsage().getTrippedReason());
                                }
                            }
                            if (!isReviewExecution && !HarnessProjectionEngine.dependenciesSatisfied(ctx, executionTaskId)) {
                                throw new HarnessConflictException(
                                        "task dependencies are not complete: " + executionTaskId);
                            }
                            if (!isReviewExecution && HarnessProjectionEngine.hasOutstandingExecution(ctx, executionTaskId, null)) {
                                throw new HarnessConflictException("task already has an outstanding execution: "
                                        + executionTaskId);
                            }
                        }
                        int attempt = nextAttempt(ctx, executionTaskId);
                        long now = HarnessSupport.now();
                        int effectivePriority = spec.getPriority() != 0
                                ? spec.getPriority() : (task == null ? 0 : task.getPriority());
                        String effectiveTargetNode = HarnessSupport.trimToNull(spec.getTargetNodeId());
                        if (!isReviewExecution && effectiveTargetNode == null && task != null) {
                            effectiveTargetNode = HarnessSupport.trimToNull(task.getTargetNodeId());
                        }
                        List<String> effectiveRequiredTags = HarnessSupport.copyList(spec.getRequiredTags());
                        if (!isReviewExecution && effectiveRequiredTags.isEmpty() && task != null) {
                            effectiveRequiredTags = HarnessSupport.copyList(task.getRequiredTags());
                        }
                        ExecutionRecord execution = ExecutionRecord.builder()
                                .executionId(executionId)
                                .parentExecutionId(parentId)
                                .taskId(executionTaskId)
                                .scopeKey(executionScope)
                                .sessionId(HarnessSupport.trimToNull(spec.getSessionId()))
                                .runId(resolveExecutionRunId(ctx, spec))
                                .status(ExecutionStatus.READY)
                                .attempt(attempt)
                                .priority(effectivePriority)
                                .inputSummary(spec.getInputSummary())
                                .targetNodeId(effectiveTargetNode)
                                .requiredTags(effectiveRequiredTags)
                                .targetModel(HarnessSupport.trimToNull(spec.getTargetModel()))
                                .executionKind(executionKind)
                                .agentId(HarnessSupport.trimToNull(spec.getAgentId()))
                                .squadId(HarnessSupport.trimToNull(spec.getSquadId()))
                                .reviewSubmissionId(HarnessSupport.trimToNull(spec.getReviewSubmissionId()))
                                .reviewSubmissionDigest(HarnessSupport.trimToNull(spec.getReviewSubmissionDigest()))
                                .excludedActors(HarnessSupport.copyList(spec.getExcludedActors()))
                                .excludedNodeIds(HarnessSupport.copyList(spec.getExcludedNodeIds()))
                                .createdAtEpochMs(now)
                                .updatedAtEpochMs(now)
                                .version(1L)
                                .build();
                        HarnessEntityRecord execEntity = HarnessEntityIndex.fromExecution(
                                ctx.getTenantId(), ctx.getHarnessId(), execution);
                        ctx.insertEntity(execEntity);
                        ctx.enqueueReadyLease(executionId, executionTaskId, executionScope,
                                effectiveTargetNode, effectivePriority, effectiveRequiredTags);
                        HarnessEntityRecord updatedTask = null;
                        if (task != null && !isReviewExecution) {
                            task.setLastExecutionId(executionId);
                            task.setUpdatedAtEpochMs(now);
                            task.setVersion(task.getVersion() + 1L);
                            updatedTask = HarnessEntityIndex.fromTask(
                                    ctx.getTenantId(), ctx.getHarnessId(), task);
                            updatedTask.setEntityVersion(
                                    Math.max(task.getVersion(), taskRow.getEntityVersion() + 1L));
                            ctx.updateEntityOptimistic(updatedTask, taskRow.getEntityVersion());
                        }
                        rememberIdempotency(ctx, HarnessSupport.IDEMPOTENCY_EXECUTION, executionScope,
                                spec.getIdempotencyKey(), executionId);
                        String actorKey = HarnessSupport.actorKey(effectiveActor, defaultActor);
                        ctx.appendEvent("execution.created", HarnessEntityIndex.TYPE_EXECUTION, executionId, 1L,
                                actorKey,
                                HarnessSupport.mapOf("taskId", execution.getTaskId(), "attempt", attempt,
                                        "parentExecutionId", execution.getParentExecutionId(),
                                        "priority", effectivePriority),
                                execEntity.getPayloadJson(), null);
                        if (updatedTask != null) {
                            ctx.appendEvent("task.execution_bound", HarnessEntityIndex.TYPE_TASK,
                                    task.getTaskId(), updatedTask.getEntityVersion(), actorKey,
                                    HarnessSupport.mapOf("executionId", executionId),
                                    updatedTask.getPayloadJson(), null);
                        }
                        return execution.copy();
                    }
                });
    }

    private static ExecutionRecord findActiveReviewExecutionIncremental(HarnessIncrementalStore.ReadContext ctx,
                                                                        String taskId,
                                                                        String submissionId,
                                                                        String submissionDigest) {
        String subId = HarnessSupport.trimToNull(submissionId);
        String subDigest = HarnessSupport.trimToNull(submissionDigest);
        if (taskId == null || subId == null || subDigest == null) {
            return null;
        }
        for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_EXECUTION, taskId)) {
            ExecutionRecord exec = row == null ? null : row.decode(ExecutionRecord.class);
            if (isMatchingActiveReview(exec, subId, subDigest)) {
                return exec;
            }
        }
        return null;
    }

    private static boolean isMatchingActiveReview(ExecutionRecord exec, String subId, String subDigest) {
        return exec != null
                && exec.reviewExecution()
                && (exec.getStatus() == ExecutionStatus.READY || exec.getStatus() == ExecutionStatus.RUNNING)
                && subId.equals(HarnessSupport.trimToNull(exec.getReviewSubmissionId()))
                && subDigest.equals(HarnessSupport.trimToNull(exec.getReviewSubmissionDigest()));
    }

    public ExecutionRecord attachExecutionToTask(String executionId, String taskId) {
        return attachExecutionToTask(executionId, taskId, defaultActor);
    }

    public ExecutionRecord attachExecutionToTask(String executionId, String taskId, HarnessActor actor) {
        final String executionKey = HarnessSupport.requireText(executionId, "execution id");
        final String taskKey = HarnessSupport.requireText(taskId, "task id");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return write(new HarnessSupport.StateCommand<ExecutionRecord>() {
            @Override
            public ExecutionRecord apply(HarnessState state) {
                return taskLifecycleCommandService.attachExecutionToTaskInternal(
                        state, executionKey, taskKey, effectiveActor);
            }
        });
    }

    public ExecutionRecord claimNextExecution(LeaseClaimRequest request) {
        return leaseCoordinator.claimNextExecution(request);
    }

    public ExecutionRecord claimExecution(String executionId, String workerId, long leaseDurationMillis) {
        return leaseCoordinator.claimExecution(executionId, workerId, leaseDurationMillis);
    }

    public ExecutionRecord markExecutionUnknownIfLeaseLost(String executionId,
                                                            String leaseId,
                                                            long fencingToken,
                                                            String workerId,
                                                            String reason) {
        return leaseCoordinator.markExecutionUnknownIfLeaseLost(
                executionId, leaseId, fencingToken, workerId, reason);
    }

    public LeaseHeartbeatResult heartbeatLease(String executionId,
                                               String leaseId,
                                               long fencingToken,
                                               String workerId,
                                               long leaseDurationMillis) {
        return leaseCoordinator.heartbeatLease(executionId, leaseId, fencingToken, workerId, leaseDurationMillis);
    }

    public ExecutionRecord heartbeat(String executionId,
                                     String leaseId,
                                     long fencingToken,
                                     String workerId,
                                     long leaseDurationMillis) {
        return leaseCoordinator.heartbeat(executionId, leaseId, fencingToken, workerId, leaseDurationMillis);
    }

    public LeaseReclaimResult reclaimExpiredLeases(boolean requeueReady, int limit) {
        return leaseCoordinator.reclaimExpiredLeases(0L, requeueReady, limit, defaultActor);
    }

    public LeaseReclaimResult reclaimExpiredLeases(long nowEpochMs,
                                                   boolean requeueReady,
                                                   int limit,
                                                   HarnessActor actor) {
        return leaseCoordinator.reclaimExpiredLeases(nowEpochMs, requeueReady, limit, actor);
    }

    public ExecutionRecord releaseExecution(String executionId,
                                            String leaseId,
                                            long fencingToken,
                                            String workerId) {
        return leaseCoordinator.releaseExecution(executionId, leaseId, fencingToken, workerId);
    }

    public ExecutionRecord reconcileExecution(String executionId,
                                              ExecutionStatus resolution,
                                              String reason) {
        return reconcileExecution(executionId, resolution, reason, null, defaultActor);
    }

    public ExecutionRecord reconcileExecution(String executionId,
                                              ExecutionStatus resolution,
                                              String reason,
                                              HarnessActor actor) {
        return reconcileExecution(executionId, resolution, reason, null, actor);
    }

    public ExecutionRecord reconcileExecution(String executionId,
                                              ExecutionStatus resolution,
                                              String reason,
                                              String outputText,
                                              HarnessActor actor) {
        return leaseCoordinator.reconcileExecution(executionId, resolution, reason, outputText, actor);
    }

    // ---- Dual-Layer Budget & Consecutive-Failure Circuit Breaker ----

    public TaskRecord setTaskBudgetPolicy(String taskId, HarnessBudgetPolicy policy) {
        return setTaskBudgetPolicy(taskId, policy, defaultActor);
    }

    public TaskRecord setTaskBudgetPolicy(String taskId,
                                          final HarnessBudgetPolicy policy,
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
                        HarnessBudgetPolicy copy = policy == null ? null : policy.copy();
                        task.setBudgetPolicy(copy);
                        WorkRecord work = task.getWorkId() == null ? null
                                : ctx.getEntityAs(HarnessEntityIndex.TYPE_WORK, task.getWorkId(), WorkRecord.class);
                        boolean workStillBroken = work != null
                                && work.getBudgetUsage() != null
                                && work.getBudgetUsage().isCircuitBroken();
                        boolean trippedByWork = task.getBudgetUsage() != null
                                && HarnessBudgetCoordinator.SCOPE_WORK.equals(
                                        task.getBudgetUsage().getTrippedScope());
                        if ((!workStillBroken || !trippedByWork)
                                && HarnessBudgetCoordinator.shouldClearCircuitBreaker(copy, task.getBudgetUsage())) {
                            HarnessBudgetCoordinator.clearCircuitBreaker(task.getBudgetUsage());
                        }
                        long now = HarnessSupport.now();
                        long expectedVer = row.getEntityVersion();
                        long nextVer = Math.max(Math.max(1L, task.getVersion()) + 1L, expectedVer + 1L);
                        task.setUpdatedAtEpochMs(now);
                        task.setVersion(nextVer);
                        HarnessEntityRecord updated = HarnessEntityIndex.fromTask(
                                ctx.getTenantId(), ctx.getHarnessId(), task);
                        updated.setEntityVersion(nextVer);
                        ctx.updateEntityOptimistic(updated, expectedVer);
                        if (isTaskClaimableForBudgetRecovery(task, work)) {
                            reenqueueReadyExecutionsForTask(ctx, id);
                        }
                        ctx.appendEvent("task.budget_policy_updated", HarnessEntityIndex.TYPE_TASK, id,
                                nextVer, HarnessSupport.actorKey(effectiveActor, defaultActor),
                                HarnessSupport.mapOf("policy", copy), updated.getPayloadJson(), null);
                        return task.copy();
                    }
                });
    }

    public WorkRecord setWorkBudgetPolicy(String workId, HarnessBudgetPolicy policy) {
        return setWorkBudgetPolicy(workId, policy, defaultActor);
    }

    public WorkRecord setWorkBudgetPolicy(String workId,
                                          final HarnessBudgetPolicy policy,
                                          HarnessActor actor) {
        final String id = HarnessSupport.requireText(workId, "work id");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return incrementalStore.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<WorkRecord>() {
                    @Override
                    public WorkRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_WORK, id);
                        WorkRecord work = row == null ? null : row.decode(WorkRecord.class);
                        if (work == null) {
                            throw new HarnessValidationException("work not found: " + id);
                        }
                        HarnessBudgetPolicy copy = policy == null ? null : policy.copy();
                        work.setBudgetPolicy(copy);
                        if (HarnessBudgetCoordinator.shouldClearCircuitBreaker(copy, work.getBudgetUsage())) {
                            HarnessBudgetCoordinator.clearCircuitBreaker(work.getBudgetUsage());
                        }
                        long now = HarnessSupport.now();
                        long expectedVer = row.getEntityVersion();
                        long nextVer = Math.max(Math.max(1L, work.getVersion()) + 1L, expectedVer + 1L);
                        work.setUpdatedAtEpochMs(now);
                        work.setVersion(nextVer);
                        HarnessEntityRecord updated = HarnessEntityIndex.fromWork(
                                ctx.getTenantId(), ctx.getHarnessId(), work);
                        updated.setEntityVersion(nextVer);
                        ctx.updateEntityOptimistic(updated, expectedVer);
                        if ((work.getBudgetUsage() == null || !work.getBudgetUsage().isCircuitBroken())
                                && work.getTaskIds() != null) {
                            for (String memberTaskId : work.getTaskIds()) {
                                if (memberTaskId == null) {
                                    continue;
                                }
                                HarnessEntityRecord memberRow = ctx.getEntity(
                                        HarnessEntityIndex.TYPE_TASK, memberTaskId);
                                TaskRecord memberTask = memberRow == null
                                        ? null : memberRow.decode(TaskRecord.class);
                                if (memberTask == null) {
                                    continue;
                                }
                                if (memberTask.getBudgetUsage() != null
                                        && memberTask.getBudgetUsage().isCircuitBroken()
                                        && HarnessBudgetCoordinator.SCOPE_WORK.equals(
                                                memberTask.getBudgetUsage().getTrippedScope())
                                        && HarnessBudgetCoordinator.evaluatePolicy(
                                                HarnessBudgetCoordinator.SCOPE_TASK,
                                                memberTask.getBudgetPolicy(),
                                                memberTask.getBudgetUsage()) == null) {
                                    HarnessBudgetCoordinator.clearCircuitBreaker(memberTask.getBudgetUsage());
                                    long expectedMemberVer = memberRow.getEntityVersion();
                                    long nextMemberVer = Math.max(
                                            Math.max(1L, memberTask.getVersion()) + 1L,
                                            expectedMemberVer + 1L);
                                    memberTask.setUpdatedAtEpochMs(now);
                                    memberTask.setVersion(nextMemberVer);
                                    HarnessEntityRecord updatedMember = HarnessEntityIndex.fromTask(
                                            ctx.getTenantId(), ctx.getHarnessId(), memberTask);
                                    updatedMember.setEntityVersion(nextMemberVer);
                                    ctx.updateEntityOptimistic(updatedMember, expectedMemberVer);
                                    ctx.appendEvent("task.budget_updated", HarnessEntityIndex.TYPE_TASK,
                                            memberTaskId, nextMemberVer,
                                            HarnessSupport.actorKey(effectiveActor, defaultActor),
                                            HarnessSupport.mapOf("workId", id, "circuitBreakerCleared", Boolean.TRUE),
                                            updatedMember.getPayloadJson(), null);
                                }
                                if (isTaskClaimableForBudgetRecovery(memberTask, work)) {
                                    reenqueueReadyExecutionsForTask(ctx, memberTaskId);
                                }
                            }
                        }
                        ctx.appendEvent("work.budget_policy_updated", HarnessEntityIndex.TYPE_WORK, id,
                                nextVer, HarnessSupport.actorKey(effectiveActor, defaultActor),
                                HarnessSupport.mapOf("policy", copy), updated.getPayloadJson(), null);
                        return work.copy();
                    }
                });
    }

    private static boolean isTaskClaimableForBudgetRecovery(TaskRecord task, WorkRecord work) {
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
        if (work != null && work.getBudgetUsage() != null && work.getBudgetUsage().isCircuitBroken()) {
            return false;
        }
        return true;
    }

    private static void reenqueueReadyExecutionsForTask(HarnessIncrementalStore.WriteContext ctx, String taskId) {
        List<HarnessEntityRecord> execRows = ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_EXECUTION, taskId);
        for (HarnessEntityRecord execRow : execRows) {
            ExecutionRecord exec = execRow == null ? null : execRow.decode(ExecutionRecord.class);
            if (exec != null && ExecutionStatus.READY.equals(exec.getStatus())) {
                ctx.enqueueReadyLease(exec.getExecutionId(), taskId, exec.getScopeKey(),
                        exec.getTargetNodeId(), exec.getPriority(), exec.getRequiredTags());
            }
        }
    }

    public HarnessBudgetReportResult reportSliceUsage(String taskId,
                                                      String executionId,
                                                      HarnessSliceUsage usage) {
        return reportSliceUsage(taskId, executionId, usage, defaultActor);
    }

    public HarnessBudgetReportResult reportSliceUsage(String taskId,
                                                      final String executionId,
                                                      final HarnessSliceUsage usage,
                                                      HarnessActor actor) {
        final String id = HarnessSupport.requireText(taskId, "task id");
        if (usage == null) {
            throw new HarnessValidationException("slice usage is required");
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return incrementalStore.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<HarnessBudgetReportResult>() {
                    @Override
                    public HarnessBudgetReportResult execute(HarnessIncrementalStore.WriteContext ctx) {
                        HarnessEntityRecord taskRow = ctx.getEntity(HarnessEntityIndex.TYPE_TASK, id);
                        TaskRecord task = taskRow == null ? null : taskRow.decode(TaskRecord.class);
                        if (task == null) {
                            throw new HarnessValidationException("task not found: " + id);
                        }
                        return budgetCoordinator.applyAndEvaluateIncremental(
                                ctx, taskRow, task, HarnessSupport.trimToNull(executionId),
                                usage, effectiveActor, HarnessSupport.now(), true);
                    }
                });
    }

    public ExecutionRecord persistExecutionOutcome(final HarnessExecutionOutcome outcome) {
        if (outcome == null) {
            throw new HarnessValidationException("execution outcome is required");
        }
        final String executionKey = HarnessSupport.requireText(outcome.getExecutionId(), "execution id");
        if (outcome.getStatus() == null) {
            throw new HarnessValidationException("execution outcome status is required");
        }
        if (ExecutionStatus.RUNNING.equals(outcome.getStatus())) {
            throw new HarnessValidationException(
                    "RUNNING is not a persistable execution outcome; return READY, WAITING, or a terminal status");
        }
        if (!ExecutionStatus.WAITING.equals(outcome.getStatus())
                && (HarnessSupport.trimToNull(outcome.getWaitId()) != null
                || HarnessSupport.trimToNull(outcome.getOperationId()) != null)) {
            throw new HarnessValidationException(
                    "only a WAITING execution outcome may reference a wait or operation");
        }
        return persistExecutionOutcomeIncremental(incrementalStore, executionKey, outcome);
    }

    private ExecutionRecord persistExecutionOutcomeIncremental(HarnessIncrementalStore inc,
                                                               final String executionKey,
                                                               final HarnessExecutionOutcome outcome) {
        return inc.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<ExecutionRecord>() {
            @Override
            public ExecutionRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                HarnessEntityRecord execRow = ctx.getEntity(HarnessEntityIndex.TYPE_EXECUTION, executionKey);
                ExecutionRecord execution = execRow == null ? null : execRow.decode(ExecutionRecord.class);
                if (execution == null) {
                    throw new HarnessValidationException("execution not found: " + executionKey);
                }
                LeaseRecord lease = leaseCoordinator.assertLeaseIncremental(ctx, execution, outcome.getLeaseId(),
                        outcome.getFencingToken(), execution.getWorkerId());
                assertSnapshotMatchesExecution(execution, outcome.getSessionSnapshot());
                String workerId = execution.getWorkerId();
                HarnessActor workerActor = HarnessActor.worker(workerId);
                String workerActorKey = HarnessSupport.actorKey(workerActor, defaultActor);
                long currentTime = HarnessSupport.now();

                HarnessEntityRecord taskRow = execution.getTaskId() == null ? null
                        : ctx.getEntity(HarnessEntityIndex.TYPE_TASK, execution.getTaskId());
                TaskRecord task = taskRow == null ? null : taskRow.decode(TaskRecord.class);

                ExecutionStatus originalStatus = outcome.getStatus();
                ExecutionStatus persistedStatus = outcome.getStatus();
                String persistedError = outcome.getError();
                boolean cancelledByTask = task != null && TaskStatus.CANCELLED.equals(task.getStatus());
                boolean quarantinedLateOutcome = cancelledByTask
                        && !ExecutionStatus.CANCELLED.equals(persistedStatus);
                if (quarantinedLateOutcome) {
                    persistedStatus = ExecutionStatus.CANCELLED;
                    String lateStatus = originalStatus == null ? "UNKNOWN" : originalStatus.name();
                    String cancellationMessage = "task was cancelled while the execution was running; "
                            + "late outcome was " + lateStatus
                            + " and any external side effect requires reconciliation";
                    if (persistedError == null || persistedError.trim().isEmpty()) {
                        persistedError = cancellationMessage;
                    } else {
                        persistedError = cancellationMessage + ": " + persistedError;
                    }
                }
                HarnessEntityRecord updatedSessionEntity = null;
                if (!cancelledByTask && outcome.getSessionSnapshot() != null
                        && outcome.getSessionSnapshot().getSessionId() != null) {
                    updatedSessionEntity = HarnessEntityIndex.fromSession(ctx.getTenantId(), ctx.getHarnessId(),
                            outcome.getSessionSnapshot().getSessionId(), outcome.getSessionSnapshot());
                    ctx.upsertEntity(updatedSessionEntity);
                }

                String waitId = outcome.getWaitId();
                String operationId = outcome.getOperationId();
                HarnessEntityRecord createdWaitEntity = null;
                if (!cancelledByTask && ExecutionStatus.WAITING.equals(persistedStatus)) {
                    WaitRecord requestedWait = waitId == null || waitId.trim().isEmpty() ? null
                            : ctx.getEntityAs(HarnessEntityIndex.TYPE_WAIT, waitId.trim(), WaitRecord.class);
                    if (requestedWait != null && !executionKey.equals(requestedWait.getExecutionId())) {
                        throw new HarnessConflictException("wait id is already bound to another execution: " + waitId);
                    }
                    List<WaitRecord> openWaitRecords = openWaitsIncremental(ctx, executionKey);
                    if (openWaitRecords.isEmpty()) {
                        String newWaitId = requestedWait == null
                                ? (waitId == null || waitId.trim().isEmpty()
                                ? HarnessSupport.valueOrGenerated(null, "wait_") : waitId.trim())
                                : HarnessSupport.valueOrGenerated(null, "wait_");
                        WaitRecord wait = WaitRecord.builder()
                                .waitId(newWaitId)
                                .executionId(executionKey)
                                .taskId(execution.getTaskId())
                                .type(WaitType.ASYNC_OPERATION)
                                .status(WaitStatus.OPEN)
                                .operationId(operationId)
                                .createdAtEpochMs(currentTime)
                                .payload(new LinkedHashMap<String, Object>())
                                .build();
                        createdWaitEntity = HarnessEntityIndex.fromWait(ctx.getTenantId(), ctx.getHarnessId(), wait);
                        ctx.insertEntity(createdWaitEntity);
                        openWaitRecords = Collections.singletonList(wait);
                    }
                    WaitRecord representative = openWaitRecords.get(0);
                    waitId = representative.getWaitId();
                    operationId = representative.getOperationId() == null
                            ? operationId : representative.getOperationId();
                } else {
                    waitId = null;
                    operationId = null;
                    leaseCoordinator.cancelOpenWaitsIncremental(ctx, executionKey,
                            "execution outcome no longer waits for external input",
                            workerActor, currentTime);
                }

                String checkpointId = cancelledByTask ? execution.getCheckpointId() : null;
                HarnessEntityRecord createdCheckpointEntity = null;
                if (!cancelledByTask && (outcome.getSessionSnapshot() != null || outcome.getCheckpointSummary() != null
                        || (outcome.getCheckpointState() != null && !outcome.getCheckpointState().isEmpty()))) {
                    checkpointId = HarnessSupport.valueOrGenerated(null, "checkpoint_");
                    Map<String, Object> checkpointState = HarnessSupport.copyMap(outcome.getCheckpointState());
                    checkpointState.put("waitId", waitId);
                    checkpointState.put("operationId", operationId);
                    CheckpointRecord checkpoint = CheckpointRecord.builder()
                            .checkpointId(checkpointId)
                            .executionId(executionKey)
                            .taskId(execution.getTaskId())
                            .sessionId(execution.getSessionId())
                            .runId(execution.getRunId())
                            .summary(outcome.getCheckpointSummary())
                            .createdAtEpochMs(currentTime)
                            .state(checkpointState)
                            .build();
                    createdCheckpointEntity = HarnessEntityIndex.fromCheckpoint(
                            ctx.getTenantId(), ctx.getHarnessId(), checkpoint);
                    ctx.insertEntity(createdCheckpointEntity);
                }

                String storedOutputText = outcome.getOutputText();
                String outputBlobId = execution.getOutputBlobId();
                HarnessBlobStore activeBlobStore = blobStore;
                if (activeBlobStore != null && storedOutputText != null
                        && !storedOutputText.startsWith(HarnessBlobStore.BLOB_URI_PREFIX)) {
                    byte[] outputBytes = storedOutputText.getBytes(StandardCharsets.UTF_8);
                    if (outputBytes.length > blobOffloadThresholdBytes) {
                        HarnessBlobRecord blob = activeBlobStore.put(
                                ctx.getTenantId(), ctx.getHarnessId(), outputBytes,
                                "text/plain; charset=utf-8", HarnessEntityIndex.TYPE_EXECUTION, executionKey,
                                workerActorKey,
                                HarnessSupport.mapOf("field", "outputText", "taskId", execution.getTaskId()));
                        ctx.putBlob(blob);
                        outputBlobId = blob.getBlobId();
                        storedOutputText = HarnessBlobStore.BLOB_URI_PREFIX + blob.getStorageKey();
                    }
                }

                lease.setReleasedAtEpochMs(currentTime);
                ctx.upsertLease(lease, execution.getTaskId(), execution.getScopeKey(),
                        execution.getAssignedNodeId(), execution.getPriority(), execution.getRequiredTags());
                leaseCoordinator.releaseSessionLeaseIncremental(ctx, execution, outcome.getLeaseId(),
                        outcome.getFencingToken(), workerId, currentTime);

                long expectedExecVer = execRow.getEntityVersion();
                long nextExecVer = Math.max(Math.max(1L, execution.getVersion()) + 1L, expectedExecVer + 1L);
                execution.setStatus(persistedStatus);
                execution.setWaitId(ExecutionStatus.WAITING.equals(persistedStatus) ? waitId : null);
                execution.setOperationId(ExecutionStatus.WAITING.equals(persistedStatus) ? operationId : null);
                execution.setCheckpointId(checkpointId);
                execution.setOutputText(storedOutputText);
                execution.setOutputBlobId(outputBlobId);
                execution.setError(persistedError);
                execution.setUpdatedAtEpochMs(currentTime);
                execution.setFinishedAtEpochMs(HarnessLeaseCoordinator.isTerminalExecution(persistedStatus)
                        ? currentTime : 0L);
                execution.setVersion(nextExecVer);
                execution.setWorkerId(null);
                execution.setLeaseId(null);
                execution.setFencingToken(0L);
                HarnessEntityRecord updatedExec = HarnessEntityIndex.fromExecution(
                        ctx.getTenantId(), ctx.getHarnessId(), execution);
                updatedExec.setEntityVersion(nextExecVer);
                ctx.updateEntityOptimistic(updatedExec, expectedExecVer);

                boolean taskBlocked = false;
                HarnessEntityRecord updatedTaskEntity = null;
                if (task != null) {
                    if (!execution.reviewExecution()) {
                        task.setLastExecutionId(executionKey);
                    }
                    if (cancelledByTask) {
                        // Cancellation is a terminal handoff boundary.
                    } else if (execution.reviewExecution() && TaskStatus.IN_REVIEW.equals(task.getStatus())) {
                        // Preserve IN_REVIEW while a REVIEW execution enters WAITING, UNKNOWN, or completes.
                    } else if (ExecutionStatus.WAITING.equals(persistedStatus)) {
                        task.setStatus(TaskStatus.WAITING);
                    } else if (ExecutionStatus.UNKNOWN.equals(persistedStatus)) {
                        task.setStatus(TaskStatus.BLOCKED);
                        task.setBlockedReason(persistedError);
                    } else if (!TaskStatus.DONE.equals(task.getStatus())
                            && !TaskStatus.CANCELLED.equals(task.getStatus())
                            && !TaskStatus.IN_REVIEW.equals(task.getStatus())) {
                        task.setStatus(TaskStatus.ACTIVE);
                        task.setBlockedReason(null);
                    }
                    if (!cancelledByTask) {
                        WorkRecord work = task.getWorkId() == null ? null
                                : ctx.getEntityAs(HarnessEntityIndex.TYPE_WORK, task.getWorkId(), WorkRecord.class);
                        HarnessSliceUsage effectiveUsage = resolveEffectiveSliceUsage(
                                outcome.getSliceUsage(), persistedStatus, persistedError, task, work);
                        if (effectiveUsage != null) {
                            budgetCoordinator.applyAndEvaluateIncremental(
                                    ctx, taskRow, task, executionKey, effectiveUsage,
                                    workerActor, currentTime, false);
                        }
                    }
                    long expectedTaskVer = taskRow.getEntityVersion();
                    long nextTaskVer = Math.max(Math.max(1L, task.getVersion()) + 1L, expectedTaskVer + 1L);
                    task.setUpdatedAtEpochMs(currentTime);
                    task.setVersion(nextTaskVer);
                    updatedTaskEntity = HarnessEntityIndex.fromTask(
                            ctx.getTenantId(), ctx.getHarnessId(), task);
                    updatedTaskEntity.setEntityVersion(nextTaskVer);
                    ctx.updateEntityOptimistic(updatedTaskEntity, expectedTaskVer);
                    taskBlocked = TaskStatus.BLOCKED.equals(task.getStatus())
                            || TaskStatus.CANCELLED.equals(task.getStatus())
                            || TaskStatus.DONE.equals(task.getStatus())
                            || (!execution.reviewExecution() && TaskStatus.IN_REVIEW.equals(task.getStatus()));
                }

                if (ExecutionStatus.READY.equals(persistedStatus) && !taskBlocked) {
                    ctx.enqueueReadyLease(executionKey, execution.getTaskId(), execution.getScopeKey(),
                            execution.getTargetNodeId(), execution.getPriority(), execution.getRequiredTags());
                } else if (taskBlocked && execution.getTaskId() != null) {
                    ctx.releaseReadyLeasesForTask(execution.getTaskId(), currentTime);
                }

                if (updatedSessionEntity != null) {
                    ctx.appendEvent("session.updated", HarnessEntityIndex.TYPE_SESSION,
                            updatedSessionEntity.getEntityId(), updatedSessionEntity.getEntityVersion(),
                            workerActorKey, HarnessSupport.mapOf("executionId", executionKey),
                            updatedSessionEntity.getPayloadJson(), null);
                }
                if (createdWaitEntity != null) {
                    ctx.appendEvent("wait.created", HarnessEntityIndex.TYPE_WAIT,
                            createdWaitEntity.getEntityId(), 1L,
                            workerActorKey, HarnessSupport.mapOf("executionId", executionKey, "taskId", execution.getTaskId()),
                            createdWaitEntity.getPayloadJson(), null);
                }
                if (createdCheckpointEntity != null) {
                    ctx.appendEvent("checkpoint.created", HarnessEntityIndex.TYPE_CHECKPOINT,
                            createdCheckpointEntity.getEntityId(), 1L,
                            workerActorKey, HarnessSupport.mapOf("executionId", executionKey, "taskId", execution.getTaskId()),
                            createdCheckpointEntity.getPayloadJson(), null);
                }
                ctx.appendEvent(quarantinedLateOutcome ? "execution.outcome_quarantined"
                                : "execution." + persistedStatus.name().toLowerCase(),
                        HarnessEntityIndex.TYPE_EXECUTION, executionKey, nextExecVer, workerActorKey,
                        HarnessSupport.mapOf("taskId", execution.getTaskId(), "waitId", waitId,
                                "checkpointId", checkpointId, "error", persistedError,
                                "outputBlobId", outputBlobId, "outcomeStatus", originalStatus),
                        updatedExec.getPayloadJson(), null);
                if (updatedTaskEntity != null) {
                    ctx.appendEvent("task.execution_updated", HarnessEntityIndex.TYPE_TASK,
                            task.getTaskId(), updatedTaskEntity.getEntityVersion(), workerActorKey,
                            HarnessSupport.mapOf("executionId", executionKey, "status", task.getStatus()),
                            updatedTaskEntity.getPayloadJson(), null);
                }
                return execution.copy();
            }
        });
    }

    private static HarnessSliceUsage resolveEffectiveSliceUsage(HarnessSliceUsage explicit,
                                                                ExecutionStatus persistedStatus,
                                                                String persistedError,
                                                                TaskRecord task,
                                                                WorkRecord work) {
        if (explicit != null) {
            return explicit;
        }
        boolean hasPolicy = (task != null && task.getBudgetPolicy() != null && task.getBudgetPolicy().hasAnyLimit())
                || (work != null && work.getBudgetPolicy() != null && work.getBudgetPolicy().hasAnyLimit());
        if (!hasPolicy) {
            return null;
        }
        if (ExecutionStatus.FAILED.equals(persistedStatus)) {
            return HarnessSliceUsage.builder()
                    .failed(true)
                    .errorSummary(persistedError)
                    .build();
        }
        if (ExecutionStatus.SUCCEEDED.equals(persistedStatus) || ExecutionStatus.READY.equals(persistedStatus)) {
            return HarnessSliceUsage.builder().failed(false).build();
        }
        return null;
    }

    private static List<WaitRecord> openWaitsIncremental(HarnessIncrementalStore.ReadContext ctx,
                                                         String executionId) {
        List<WaitRecord> open = new ArrayList<WaitRecord>();
        for (HarnessEntityRecord row : ctx.listEntitiesByExecution(HarnessEntityIndex.TYPE_WAIT, executionId)) {
            WaitRecord wait = row == null ? null : row.decode(WaitRecord.class);
            if (wait != null && WaitStatus.OPEN.equals(wait.getStatus())
                    && executionId.equals(wait.getExecutionId())) {
                open.add(wait);
            }
        }
        return open;
    }

    public CheckpointRecord recordCheckpoint(String executionId,
                                             String summary,
                                             Map<String, Object> checkpointState) {
        return recordCheckpoint(executionId, summary, checkpointState, defaultActor);
    }

    public CheckpointRecord recordCheckpoint(String executionId,
                                             final String summary,
                                             final Map<String, Object> checkpointState,
                                             HarnessActor actor) {
        final String executionKey = HarnessSupport.requireText(executionId, "execution id");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return incrementalStore.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<CheckpointRecord>() {
                    @Override
                    public CheckpointRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        HarnessEntityRecord execRow = ctx.getEntity(
                                HarnessEntityIndex.TYPE_EXECUTION, executionKey);
                        ExecutionRecord execution = execRow == null ? null : execRow.decode(ExecutionRecord.class);
                        if (execution == null) {
                            throw new HarnessValidationException("execution not found: " + executionKey);
                        }
                        String checkpointId = HarnessSupport.valueOrGenerated(null, "checkpoint_");
                        long now = HarnessSupport.now();
                        CheckpointRecord checkpoint = CheckpointRecord.builder()
                                .checkpointId(checkpointId)
                                .executionId(executionKey)
                                .taskId(execution.getTaskId())
                                .sessionId(execution.getSessionId())
                                .runId(execution.getRunId())
                                .summary(summary)
                                .createdAtEpochMs(now)
                                .state(HarnessSupport.copyMap(checkpointState))
                                .build();
                        HarnessEntityRecord cpEntity = HarnessEntityIndex.fromCheckpoint(
                                ctx.getTenantId(), ctx.getHarnessId(), checkpoint);
                        ctx.insertEntity(cpEntity);
                        long expectedExecVer = execRow.getEntityVersion();
                        long nextExecVer = Math.max(Math.max(1L, execution.getVersion()) + 1L,
                                expectedExecVer + 1L);
                        execution.setCheckpointId(checkpointId);
                        execution.setUpdatedAtEpochMs(now);
                        execution.setVersion(nextExecVer);
                        HarnessEntityRecord updatedExec = HarnessEntityIndex.fromExecution(
                                ctx.getTenantId(), ctx.getHarnessId(), execution);
                        updatedExec.setEntityVersion(nextExecVer);
                        ctx.updateEntityOptimistic(updatedExec, expectedExecVer);
                        String actorKey = HarnessSupport.actorKey(effectiveActor, defaultActor);
                        ctx.appendEvent("checkpoint.created", HarnessEntityIndex.TYPE_CHECKPOINT, checkpointId, 1L,
                                actorKey,
                                HarnessSupport.mapOf("executionId", executionKey),
                                cpEntity.getPayloadJson(), null);
                        ctx.appendEvent("execution.checkpoint_bound", HarnessEntityIndex.TYPE_EXECUTION,
                                executionKey, nextExecVer, actorKey,
                                HarnessSupport.mapOf("checkpointId", checkpointId),
                                updatedExec.getPayloadJson(), null);
                        return checkpoint.copy();
                    }
                });
    }

    public WaitRecord ensureWait(String executionId,
                                 String taskId,
                                 String waitId,
                                 WaitType type,
                                 String operationId,
                                 String externalKey,
                                 Map<String, Object> payload) {
        return ensureWait(executionId, taskId, waitId, type, operationId, externalKey, payload, defaultActor);
    }

    public WaitRecord ensureWait(String executionId,
                                 String taskId,
                                 String waitId,
                                 WaitType type,
                                 String operationId,
                                 String externalKey,
                                 Map<String, Object> payload,
                                 HarnessActor actor) {
        return waitAndApprovalCommandService.ensureWait(
                executionId, taskId, waitId, type, operationId, externalKey, payload, actor);
    }

    public WaitRecord requestApproval(String executionId,
                                      String taskId,
                                      String toolName,
                                      String callId,
                                      String arguments) {
        return requestApproval(executionId, taskId, toolName, callId, arguments, defaultActor);
    }

    public WaitRecord requestApproval(String executionId,
                                      String taskId,
                                      String toolName,
                                      String callId,
                                      String arguments,
                                      HarnessActor actor) {
        return requestApproval(executionId, taskId, toolName, callId, arguments, null, actor);
    }

    public WaitRecord requestApproval(String executionId,
                                      String taskId,
                                      String toolName,
                                      String callId,
                                      String arguments,
                                      String invocationId,
                                      HarnessActor actor) {
        return waitAndApprovalCommandService.requestApproval(
                executionId, taskId, toolName, callId, arguments, invocationId, actor);
    }

    public boolean isApprovalGranted(String executionId, String toolName, String callId) {
        return isApprovalGranted(executionId, toolName, callId, null);
    }

    public boolean isApprovalGranted(String executionId,
                                     String toolName,
                                     String callId,
                                     String arguments) {
        return waitAndApprovalCommandService.isApprovalGranted(executionId, toolName, callId, arguments);
    }

    public WakeupRecord deliverWait(String waitId, Object input) {
        return deliverWait(waitId, input, null, defaultActor);
    }

    public WakeupRecord deliverWait(String waitId, Object input, HarnessActor actor) {
        return deliverWait(waitId, input, null, actor);
    }

    public WakeupRecord deliverWait(String waitId,
                                    Object input,
                                    AgentSessionSnapshot sessionSnapshot,
                                    HarnessActor actor) {
        return waitAndApprovalCommandService.deliverWaitInternal(waitId, input, sessionSnapshot, null, actor);
    }

    public WakeupRecord deliverAdapterWait(String waitId,
                                           Object input,
                                           HarnessAdapterState adapterState,
                                           HarnessActor actor) {
        return deliverAdapterWait(waitId, input, adapterState, null, actor);
    }

    public WakeupRecord deliverAdapterWait(String waitId,
                                           Object input,
                                           HarnessAdapterState adapterState,
                                           AgentSessionSnapshot sessionSnapshot,
                                           HarnessActor actor) {
        return waitAndApprovalCommandService.deliverWaitInternal(
                waitId, input, sessionSnapshot, adapterState, actor);
    }

    // ---- 2.0 Governance: ExecutionReview vs ContentPinnedConsent & Witness ----

    public ExecutionReviewRecord submitExecutionReview(ExecutionReviewSpec spec) {
        return governanceReviewService.submitExecutionReview(spec, defaultActor);
    }

    public ExecutionReviewRecord submitExecutionReview(ExecutionReviewSpec spec, HarnessActor actor) {
        return governanceReviewService.submitExecutionReview(spec, actor);
    }

    public ContentPinnedConsentRecord reviewConsent(ContentPinnedConsentSpec spec, HarnessActor actor) {
        return governanceReviewService.reviewConsent(spec, actor);
    }

    public List<ExecutionReviewRecord> listExecutionReviews(String submissionId) {
        return governanceReviewService.listExecutionReviews(submissionId);
    }

    public List<ContentPinnedConsentRecord> listConsents(String submissionId) {
        return governanceReviewService.listConsents(submissionId);
    }

    public GateRunRecord witnessRerun(WitnessRunSpec spec, WitnessRunner runner) {
        return governanceReviewService.witnessRerun(spec, runner, defaultActor);
    }

    public GateRunRecord witnessRerun(WitnessRunSpec spec, WitnessRunner runner, HarnessActor actor) {
        return governanceReviewService.witnessRerun(spec, runner, actor);
    }

    /** Re-runs every witness gate required by a task's effective (frozen or live) contract. */
    public List<GateRunRecord> witnessRerunFrozenGates(String taskId, String executionId, String submissionId,
                                                       WitnessRunner runner, HarnessActor actor) {
        return WitnessFrozenGateRerunSupport.rerun(this, taskId, executionId, submissionId, null, null, null, null, runner, actor);
    }

    /** Re-runs required witness gates carrying an impact plan's coverage scope, covered modules and parameters. */
    public List<GateRunRecord> witnessRerunFrozenGates(String taskId, String executionId, String submissionId,
                                                       VerificationImpactPlan impactPlan, Map<String, Object> parameters,
                                                       WitnessRunner runner, HarnessActor actor) {
        return WitnessFrozenGateRerunSupport.rerun(this, taskId, executionId, submissionId, null, null, parameters, impactPlan, runner, actor);
    }

    /** Re-runs required witness gates with an explicit coverage scope, covered modules and parameters. */
    public List<GateRunRecord> witnessRerunFrozenGates(String taskId, String executionId, String submissionId,
                                                       CoverageScope coverageScope, List<String> coveredModules,
                                                       Map<String, Object> parameters, WitnessRunner runner, HarnessActor actor) {
        return WitnessFrozenGateRerunSupport.rerun(this, taskId, executionId, submissionId, coverageScope, coveredModules, parameters, null, runner, actor);
    }

    public List<GateRunRecord> listGateRuns(String taskId) {
        return governanceReviewService.listGateRuns(taskId);
    }

    public List<GateRunRecord> listGateRunsForExecution(String executionId) {
        return governanceReviewService.listGateRunsForExecution(executionId);
    }

    // ---- 2.0 Escalate, SupervisoryAgenda & Explain ----

    public EscalationRecord escalate(HarnessEscalateSpec spec) {
        return agendaQueryService.escalate(spec, defaultActor);
    }

    public EscalationRecord escalate(HarnessEscalateSpec spec, HarnessActor actor) {
        return agendaQueryService.escalate(spec, actor);
    }

    public EscalationRecord escalate(String taskId,
                                     String question,
                                     List<String> options,
                                     String recommend,
                                     String reason) {
        return escalate(taskId, null, question, options, recommend, reason, null, defaultActor);
    }

    public EscalationRecord escalate(String taskId,
                                     String executionId,
                                     String question,
                                     List<String> options,
                                     String recommend,
                                     String reason,
                                     String targetActorId,
                                     HarnessActor actor) {
        return agendaQueryService.escalate(HarnessEscalateSpec.builder()
                .taskId(taskId)
                .executionId(executionId)
                .question(question)
                .options(HarnessSupport.copyList(options))
                .recommend(recommend)
                .reason(reason)
                .targetActorId(targetActorId)
                .build(), actor);
    }

    public EscalationRecord answerEscalation(String escalationId,
                                             String answer,
                                             String selectedOption,
                                             String rationale,
                                             HarnessActor actor) {
        return agendaQueryService.answerEscalation(escalationId, answer, selectedOption, rationale, actor);
    }

    public EscalationRecord followUpEscalation(String escalationId, String followUpNotes) {
        return agendaQueryService.followUpEscalation(escalationId, followUpNotes, defaultActor);
    }

    public EscalationRecord followUpEscalation(String escalationId,
                                               String followUpNotes,
                                               HarnessActor actor) {
        return agendaQueryService.followUpEscalation(escalationId, followUpNotes, actor);
    }

    public EscalationRecord getEscalation(String escalationId) {
        return agendaQueryService.getEscalation(escalationId);
    }

    public List<EscalationRecord> listEscalations(String scopeKey) {
        return agendaQueryService.listEscalations(scopeKey);
    }

    public SupervisoryAgenda projectAgenda(String actorId) {
        return agendaQueryService.projectAgenda(actorId, null);
    }

    public SupervisoryAgenda projectAgenda(String actorId, String scopeKey) {
        return agendaQueryService.projectAgenda(actorId, scopeKey);
    }

    public SurfaceOverlapReport projectSurfaceOverlaps(String scopeKey) {
        return TaskSurfaceOverlapEngine.computeAgendaOverlaps(store, scopeKey);
    }

    public SurfaceOverlapReport findTaskSurfaceOverlaps(String taskId) {
        return TaskSurfaceOverlapEngine.findOverlapsForTask(store, taskId, null);
    }

    public SurfaceOverlapReport previewCreateTaskOverlaps(String scopeKey,
                                                          String title,
                                                          String goal,
                                                          String plan,
                                                          String parentTaskId) {
        return previewCreateTaskOverlaps(scopeKey, title, goal, plan, parentTaskId, null);
    }

    public SurfaceOverlapReport previewCreateTaskOverlaps(String scopeKey,
                                                          String title,
                                                          String goal,
                                                          String plan,
                                                          String parentTaskId,
                                                          String excludeTaskId) {
        return TaskSurfaceOverlapEngine.previewCreateOverlaps(
                store, scopeKey, title, goal, plan, parentTaskId, excludeTaskId);
    }

    public String buildResidentWakeDigest(String scopeKey) {
        return TaskSurfaceOverlapEngine.buildResidentWakeDigest(store, scopeKey);
    }

    public BlockerExplanation explain(String entityRef) {
        return agendaQueryService.explain(entityRef);
    }

    // ---- 2.0 ReadSet, Supersession, Falsifiable Decisions, Blueprints & Vertical/Fact Types ----

    public ReadSetEntry recordFactRead(String executionId, String factId) {
        return knowledgeLedgerService.recordFactRead(executionId, factId, defaultActor);
    }

    public ReadSetEntry recordFactRead(String executionId, String factId, HarnessActor actor) {
        return knowledgeLedgerService.recordFactRead(executionId, factId, actor);
    }

    public ReadSetEntry recordDecisionRead(String executionId, String decisionId) {
        return knowledgeLedgerService.recordDecisionRead(executionId, decisionId, defaultActor);
    }

    public ReadSetEntry recordDecisionRead(String executionId, String decisionId, HarnessActor actor) {
        return knowledgeLedgerService.recordDecisionRead(executionId, decisionId, actor);
    }

    public List<ReadSetEntry> reconfirmReadSet(String executionId, String note, HarnessActor actor) {
        return knowledgeLedgerService.reconfirmReadSet(executionId, null, note, actor);
    }

    public List<ReadSetEntry> reconfirmReadSet(String executionId,
                                               List<String> entityIds,
                                               String note,
                                               HarnessActor actor) {
        return knowledgeLedgerService.reconfirmReadSet(executionId, entityIds, note, actor);
    }

    public List<ReadSetEntry> listReadSet(String executionId) {
        return knowledgeLedgerService.listReadSet(executionId);
    }

    public FactRecord supersedeFact(String oldFactId, HarnessFactSpec newSpec, String reason) {
        return knowledgeLedgerService.supersedeFact(oldFactId, newSpec, reason, defaultActor);
    }

    public FactRecord supersedeFact(String oldFactId,
                                    HarnessFactSpec newSpec,
                                    String reason,
                                    HarnessActor actor) {
        return knowledgeLedgerService.supersedeFact(oldFactId, newSpec, reason, actor);
    }

    public DecisionRecord amendDecision(String decisionId,
                                        HarnessDecisionSpec amendment,
                                        String reason,
                                        HarnessActor actor) {
        return knowledgeLedgerService.amendDecision(decisionId, amendment, reason, actor);
    }

    public DecisionReckonResult reckonDecision(String decisionId,
                                               List<DecisionFulfillment> fulfillments,
                                               boolean autoRevokeRules,
                                               String summary,
                                               HarnessActor actor) {
        return knowledgeLedgerService.reckonDecision(decisionId, fulfillments, autoRevokeRules, summary, actor);
    }

    public AgentBlueprintRecord registerAgentBlueprint(AgentBlueprintSpec spec) {
        return knowledgeLedgerService.registerAgentBlueprint(spec, defaultActor);
    }

    public AgentBlueprintRecord registerAgentBlueprint(AgentBlueprintSpec spec, HarnessActor actor) {
        return knowledgeLedgerService.registerAgentBlueprint(spec, actor);
    }

    public List<AgentBlueprintRecord> listAgentBlueprintVersions(String name) {
        return knowledgeLedgerService.listAgentBlueprintVersions(name);
    }

    public AgentBlueprintRecord getActiveAgentBlueprint(String name) {
        return knowledgeLedgerService.getActiveAgentBlueprint(name);
    }

    public AgentBlueprintDiff diffAgentBlueprints(String name, long fromVersion, long toVersion) {
        return knowledgeLedgerService.diffAgentBlueprints(name, fromVersion, toVersion);
    }

    public AgentBlueprintRecord rollbackAgentBlueprint(String name,
                                                     long targetVersion,
                                                     String reason,
                                                     HarnessActor actor) {
        return knowledgeLedgerService.rollbackAgentBlueprint(name, targetVersion, reason, actor);
    }

    public <T> VerticalKind<T> registerVerticalKind(VerticalKind<T> kind) {
        return knowledgeLedgerService.getVerticalKinds().register(kind);
    }

    public <T> TypedArtifactRecord recordTypedArtifact(VerticalKind<T> kind,
                                                       String taskId,
                                                       String executionId,
                                                       String scopeKey,
                                                       T payload,
                                                       HarnessActor actor) {
        return knowledgeLedgerService.recordTypedArtifact(kind, taskId, executionId, scopeKey, payload, actor);
    }

    public <T> T readTypedArtifact(VerticalKind<T> kind, String artifactId) {
        return knowledgeLedgerService.readTypedArtifact(kind, artifactId);
    }

    public <T> FactType<T> registerFactType(FactType<T> factType) {
        return knowledgeLedgerService.getFactTypes().register(factType);
    }

    public <T> FactRecord recordTypedFact(FactType<T> factType,
                                          String taskId,
                                          String scopeKey,
                                          String statement,
                                          T payload,
                                          String source,
                                          List<String> evidenceIds,
                                          HarnessActor actor) {
        return knowledgeLedgerService.recordTypedFact(factType, taskId, scopeKey, statement,
                payload, source, evidenceIds, actor);
    }

    public <T> T readTypedFactPayload(FactType<T> factType, String factId) {
        return knowledgeLedgerService.readTypedFactPayload(factType, factId);
    }

    // ---- 2.0 Steer, Handoff, SquadRun, Todo/Work & Schedule ----

    public SteerRecord steer(String executionId,
                             String expectedTaskId,
                             long expectedVersion,
                             String instructions,
                             HarnessActor actor) {
        return executionCoordinationService.steer(executionId, expectedTaskId, expectedVersion, instructions, actor);
    }

    public List<SteerRecord> listSteers(String executionId) {
        return executionCoordinationService.listSteers(executionId);
    }

    public List<SteerRecord> consumePendingSteers(String executionId, int step) {
        return executionCoordinationService.consumePendingSteers(executionId, step);
    }

    public HandoffRecord exportHandoff(String executionId,
                                       String targetNodeId,
                                       String targetModel,
                                       String reason,
                                       long ttlMillis,
                                       HarnessActor actor) {
        return executionCoordinationService.exportHandoff(executionId, targetNodeId, targetModel,
                reason, ttlMillis, actor);
    }

    public HandoffRecord claimHandoff(String handoffId,
                                      String claimingNodeId,
                                      String claimingWorkerId,
                                      long leaseDurationMillis,
                                      HarnessActor actor) {
        return executionCoordinationService.claimHandoff(handoffId, claimingNodeId, claimingWorkerId,
                leaseDurationMillis, actor);
    }

    public HandoffRecord revokeHandoff(String handoffId, String reason, HarnessActor actor) {
        return executionCoordinationService.revokeHandoff(handoffId, reason, actor);
    }

    public HandoffRecord getHandoff(String handoffId) {
        return executionCoordinationService.getHandoff(handoffId);
    }

    public List<HandoffRecord> listHandoffs(String scopeKey) {
        return executionCoordinationService.listHandoffs(scopeKey);
    }

    public SquadRunRecord startSquadRun(SquadRunSpec spec) {
        return executionCoordinationService.startSquadRun(spec, defaultActor);
    }

    public SquadRunRecord startSquadRun(SquadRunSpec spec, HarnessActor actor) {
        return executionCoordinationService.startSquadRun(spec, actor);
    }

    public SquadRunRecord recordSquadLeaderTurn(String squadRunId,
                                                String action,
                                                String targetMemberId,
                                                String summary,
                                                String memberResponse,
                                                HarnessActor actor) {
        return executionCoordinationService.recordSquadLeaderTurn(squadRunId, action, targetMemberId,
                summary, memberResponse, actor);
    }

    public SquadRunRecord convergeSquadRun(String squadRunId, String synthesisReport, HarnessActor actor) {
        return executionCoordinationService.convergeSquadRun(squadRunId, synthesisReport, actor);
    }

    public SquadRunRecord getSquadRun(String squadRunId) {
        return executionCoordinationService.getSquadRun(squadRunId);
    }

    public TodoRecord createTodo(String todoId,
                                 String scopeKey,
                                 String title,
                                 String notes,
                                 Map<String, Object> metadata,
                                 HarnessActor actor) {
        return executionCoordinationService.createTodo(todoId, scopeKey, title, notes, metadata, actor);
    }

    public TaskRecord promoteTodoToTask(String todoId, HarnessTaskSpec taskSpec, HarnessActor actor) {
        return executionCoordinationService.promoteTodoToTask(todoId, taskSpec, this, actor);
    }

    public WorkRecord createWork(String workId,
                                 String scopeKey,
                                 String title,
                                 String goal,
                                 Map<String, Object> metadata,
                                 HarnessActor actor) {
        return executionCoordinationService.createWork(workId, scopeKey, title, goal, metadata, actor);
    }

    public WorkRecord createWork(String workId,
                                 String scopeKey,
                                 String title,
                                 String goal,
                                 HarnessBudgetPolicy budgetPolicy,
                                 Map<String, Object> metadata,
                                 HarnessActor actor) {
        return executionCoordinationService.createWork(workId, scopeKey, title, goal, budgetPolicy, metadata, actor);
    }

    public WorkRecord getWork(String workId) {
        return projectionEngine.getWork(workId);
    }

    public WorkRecord attachTaskToWork(String workId, String taskId, HarnessActor actor) {
        return executionCoordinationService.attachTaskToWork(workId, taskId, actor);
    }

    public WorkProgress getWorkProgress(String workId) {
        return executionCoordinationService.getWorkProgress(workId);
    }

    // ---- Claim-Check External Blob Storage ----

    public HarnessBlobRecord putBlob(byte[] content,
                                     String contentType,
                                     String entityType,
                                     String entityId,
                                     Map<String, Object> metadata,
                                     HarnessActor actor) {
        HarnessBlobStore activeBlobStore = requireBlobStore();
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        final String actorKey = HarnessSupport.actorKey(effectiveActor, defaultActor);
        final String tenantId = incrementalStore.resolveTenantId();
        final String harnessId = incrementalStore.getHarnessId();
        final HarnessBlobRecord stored = activeBlobStore.put(
                tenantId, harnessId, content, contentType, entityType, entityId, actorKey, metadata);
        return incrementalStore.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<HarnessBlobRecord>() {
            @Override
            public HarnessBlobRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                ctx.putBlob(stored);
                return stored.copy();
            }
        });
    }

    public byte[] readBlob(String blobId) {
        HarnessBlobStore activeBlobStore = requireBlobStore();
        String id = HarnessSupport.requireText(blobId, "blob id");
        HarnessBlobRecord record = getBlobRecord(id);
        if (record == null) {
            throw new HarnessConflictException(HarnessBlobKeys.ERROR_BLOB_NOT_FOUND,
                    "blob metadata not found: " + id);
        }
        return activeBlobStore.get(KnowledgeLedgerService.resolveBlobTenantId(store), record);
    }

    public byte[] readBlobBySha256(String sha256) {
        HarnessBlobStore activeBlobStore = requireBlobStore();
        String tenantId = KnowledgeLedgerService.resolveBlobTenantId(store);
        return activeBlobStore.get(tenantId, incrementalStore.getHarnessId(), sha256);
    }

    public HarnessBlobRecord getBlobRecord(String blobId) {
        String id = HarnessSupport.requireText(blobId, "blob id");
        HarnessBlobRecord record = incrementalStore.getBlob(id);
        return record == null ? null : record.copy();
    }

    public HarnessBlobRecord findBlobBySha256(String sha256) {
        String safeSha = HarnessBlobKeys.requireSafeSha256(sha256);
        HarnessBlobRecord record = incrementalStore.findBlobBySha256(safeSha);
        return record == null ? null : record.copy();
    }

    public List<HarnessBlobRecord> listBlobsByEntity(String entityType, String entityId) {
        String type = HarnessSupport.requireText(entityType, "entity type");
        String id = HarnessSupport.requireText(entityId, "entity id");
        List<HarnessBlobRecord> rows = incrementalStore.listBlobsByEntity(type, id);
        List<HarnessBlobRecord> copies = new ArrayList<HarnessBlobRecord>(rows.size());
        for (HarnessBlobRecord row : rows) {
            if (row != null) {
                copies.add(row.copy());
            }
        }
        return copies;
    }

    /**
     * Offloads an evidence payload to the configured {@link HarnessBlobStore},
     * registers its metadata row in {@code ai4j_harness_blobs}, and records an
     * {@link EvidenceRecord} referencing {@code harness-blob://<storageKey>}.
     */
    public EvidenceRecord recordBlobEvidence(HarnessEvidenceSpec spec,
                                             byte[] payload,
                                             String contentType,
                                             HarnessActor actor) {
        if (spec == null) {
            throw new HarnessValidationException("evidence specification is required");
        }
        String evidenceId = HarnessSupport.valueOrGenerated(spec.getEvidenceId(), "evidence_");
        HarnessBlobRecord blob = putBlob(payload, contentType,
                HarnessEntityIndex.TYPE_EVIDENCE, evidenceId,
                HarnessSupport.mapOf("taskId", spec.getTaskId(),
                        "executionId", spec.getExecutionId(),
                        "kind", spec.getKind()),
                actor);
        HarnessEvidenceSpec enriched = spec.toBuilder()
                .evidenceId(evidenceId)
                .location(HarnessSupport.trimToNull(spec.getLocation()) == null
                        ? blob.getStorageBackend() + ":" + blob.getStorageKey()
                        : spec.getLocation())
                .contentRef(HarnessBlobStore.BLOB_URI_PREFIX + blob.getStorageKey())
                .build();
        return recordEvidence(enriched, actor);
    }

    /**
     * Returns the full output text of {@code execution}, transparently loading
     * it from {@link HarnessBlobStore} if it was offloaded via Claim-Check.
     */
    public String resolveOutputText(ExecutionRecord execution) {
        if (execution == null) {
            return null;
        }
        String raw = execution.getOutputText();
        if (execution.getOutputBlobId() != null) {
            HarnessBlobStore activeBlobStore = requireBlobStore();
            String tenantId = KnowledgeLedgerService.resolveBlobTenantId(store);
            HarnessBlobRecord record = getBlobRecord(execution.getOutputBlobId());
            if (record != null) {
                return new String(activeBlobStore.get(tenantId, record), StandardCharsets.UTF_8);
            }
        }
        if (raw != null && raw.startsWith(HarnessBlobStore.BLOB_URI_PREFIX)) {
            HarnessBlobStore activeBlobStore = requireBlobStore();
            String tenantId = KnowledgeLedgerService.resolveBlobTenantId(store);
            String key = raw.substring(HarnessBlobStore.BLOB_URI_PREFIX.length());
            return new String(KnowledgeLedgerService.readBlobByStorageKey(activeBlobStore, tenantId, key),
                    StandardCharsets.UTF_8);
        }
        return raw;
    }

    private HarnessBlobStore requireBlobStore() {
        HarnessBlobStore active = this.blobStore;
        if (active == null) {
            throw new HarnessValidationException("HarnessBlobStore is not configured on this gateway");
        }
        return active;
    }

    public ScheduleRecord createSchedule(ScheduleSpec spec, HarnessActor actor) {
        return executionCoordinationService.createSchedule(spec, actor);
    }

    public ScheduleRunRecord triggerSchedule(String scheduleId,
                                             String tickKey,
                                             String claimingNodeId,
                                             ScheduleHandler handler,
                                             HarnessActor actor) {
        return executionCoordinationService.triggerSchedule(scheduleId, tickKey, claimingNodeId,
                handler, this, actor);
    }

    @Override
    public void close() {
        HarnessIncrementalAccess.evict(store);
        store.close();
    }

    // ---- Internal Helpers ----

    boolean deliveryApproved(Object value) {
        return toolInvocationCommandService.deliveryApproved(value);
    }

    private void assertSnapshotMatchesExecution(ExecutionRecord execution,
                                                AgentSessionSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        if (!HarnessSupport.safeEquals(HarnessSupport.trimToNull(execution.getSessionId()),
                HarnessSupport.trimToNull(snapshot.getSessionId()))) {
            throw new HarnessConflictException("session snapshot does not belong to execution session: "
                    + execution.getExecutionId());
        }
        String snapshotRunId = HarnessSupport.trimToNull(snapshot.getRunId());
        if (snapshotRunId != null
                && !HarnessSupport.safeEquals(HarnessSupport.trimToNull(execution.getRunId()), snapshotRunId)) {
            throw new HarnessConflictException("session snapshot run id does not match execution: "
                    + execution.getExecutionId());
        }
    }

    private <T> T write(final HarnessSupport.StateCommand<T> command) {
        return HarnessSupport.write(store, command);
    }

    // ---- Incremental store helpers (single-entity optimistic lock, zero full-state load) ----

    private TaskRecord requireTask(HarnessIncrementalStore.ReadContext ctx, String taskId) {
        TaskRecord task = ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, taskId, TaskRecord.class);
        if (task == null) {
            throw new HarnessValidationException("task not found: " + taskId);
        }
        return task;
    }

    private String executionSpecScope(HarnessIncrementalStore.ReadContext ctx, HarnessExecutionSpec spec) {
        String executionScope = HarnessSupport.normalizeScope(spec.getScopeKey());
        String taskId = HarnessSupport.trimToNull(spec.getTaskId());
        if (taskId == null) {
            return executionScope;
        }
        TaskRecord task = requireTask(ctx, taskId);
        if (executionScope != null) {
            HarnessSupport.assertSameScope(executionScope, task.getScopeKey(),
                    "execution and task scopes must match");
        }
        return executionScope == null ? HarnessSupport.normalizeScope(task.getScopeKey()) : executionScope;
    }

    private String resolveExecutionRunId(HarnessIncrementalStore.ReadContext ctx, HarnessExecutionSpec spec) {
        String requestedRunId = HarnessSupport.trimToNull(spec.getRunId());
        String sessionId = HarnessSupport.trimToNull(spec.getSessionId());
        AgentSessionSnapshot snapshot = sessionId == null
                ? null : ctx.getEntityAs(HarnessEntityIndex.TYPE_SESSION, sessionId, AgentSessionSnapshot.class);
        String sessionRunId = snapshot == null ? null : HarnessSupport.trimToNull(snapshot.getRunId());
        if (requestedRunId != null) {
            if (sessionRunId != null && !HarnessSupport.safeEquals(requestedRunId, sessionRunId)) {
                throw new HarnessConflictException("execution run id does not match session snapshot: "
                        + sessionId);
            }
            return requestedRunId;
        }
        return sessionRunId == null ? HarnessSupport.valueOrGenerated(null, "run_") : sessionRunId;
    }

    private int nextAttempt(HarnessIncrementalStore.ReadContext ctx, String taskId) {
        int max = 0;
        List<HarnessEntityRecord> rows = taskId != null
                ? ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_EXECUTION, taskId)
                : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_EXECUTION, null, null);
        for (HarnessEntityRecord row : rows) {
            ExecutionRecord execution = row == null ? null : row.decode(ExecutionRecord.class);
            if (execution != null && HarnessSupport.safeEquals(taskId, execution.getTaskId())) {
                max = Math.max(max, execution.getAttempt());
            }
        }
        return max + 1;
    }

    private String idempotentId(HarnessIncrementalStore.ReadContext ctx,
                                String entityType,
                                String scopeKey,
                                String key) {
        String normalizedKey = HarnessSupport.trimToNull(key);
        if (normalizedKey == null) {
            return null;
        }
        String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        String namespacedId = ctx.getIdempotencyTarget(
                HarnessSupport.idempotencyNamespace(entityType, normalizedScope, normalizedKey));
        if (isIdempotencyTarget(ctx, entityType, namespacedId)
                && sameEntityScope(ctx, entityType, namespacedId, normalizedScope)) {
            return namespacedId;
        }
        String legacyId = ctx.getIdempotencyTarget(normalizedKey);
        if (isIdempotencyTarget(ctx, entityType, legacyId)
                && sameEntityScope(ctx, entityType, legacyId, normalizedScope)) {
            return legacyId;
        }
        return null;
    }

    private void rememberIdempotency(HarnessIncrementalStore.WriteContext ctx,
                                     String entityType,
                                     String scopeKey,
                                     String key,
                                     String id) {
        String normalizedKey = HarnessSupport.trimToNull(key);
        if (normalizedKey != null && id != null) {
            ctx.putIdempotency(HarnessSupport.idempotencyNamespace(entityType,
                    HarnessSupport.normalizeScope(scopeKey), normalizedKey), id);
        }
    }

    private boolean isIdempotencyTarget(HarnessIncrementalStore.ReadContext ctx, String entityType, String id) {
        if (id == null) {
            return false;
        }
        if (HarnessSupport.IDEMPOTENCY_TASK.equals(entityType)) {
            return ctx.entityExists(HarnessEntityIndex.TYPE_TASK, id);
        }
        if (HarnessSupport.IDEMPOTENCY_EXECUTION.equals(entityType)) {
            return ctx.entityExists(HarnessEntityIndex.TYPE_EXECUTION, id);
        }
        return false;
    }

    private boolean sameEntityScope(HarnessIncrementalStore.ReadContext ctx,
                                    String entityType,
                                    String id,
                                    String scopeKey) {
        if (!isIdempotencyTarget(ctx, entityType, id)) {
            return false;
        }
        return HarnessSupport.safeEquals(HarnessSupport.normalizeScope(scopeKey),
                HarnessProjectionEngine.entityScope(ctx,
                        HarnessSupport.IDEMPOTENCY_TASK.equals(entityType)
                                ? EntityKind.TASK : EntityKind.EXECUTION, id));
    }
}
