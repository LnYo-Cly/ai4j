package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.agent.session.AgentSessionSnapshot;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cohesive command delegate for durable waits, tool approval requests,
 * approval checks, and wakeup delivery.
 */
final class WaitAndApprovalCommandService {

    private final HarnessStore store;
    private final HarnessIncrementalStore incrementalStore;
    private final HarnessEventJournal eventJournal;
    private final ToolInvocationCommandService toolInvocationService;
    private final HarnessActor defaultActor;

    WaitAndApprovalCommandService(HarnessStore store,
                                  HarnessIncrementalStore incrementalStore,
                                  HarnessEventJournal eventJournal,
                                  ToolInvocationCommandService toolInvocationService,
                                  HarnessActor defaultActor) {
        this.store = store;
        this.incrementalStore = incrementalStore;
        this.eventJournal = eventJournal;
        this.toolInvocationService = toolInvocationService;
        this.defaultActor = defaultActor;
    }

    WaitRecord ensureWait(String executionId,
                          final String taskId,
                          String waitId,
                          WaitType type,
                          final String operationId,
                          final String externalKey,
                          final Map<String, Object> payload,
                          HarnessActor actor) {
        final String executionKey = HarnessSupport.requireText(executionId, "execution id");
        final String requestedWaitId = waitId == null || waitId.trim().isEmpty()
                ? HarnessSupport.valueOrGenerated(null, "wait_") : waitId.trim();
        final WaitType waitType = type == null ? WaitType.EXTERNAL_EVENT : type;
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return HarnessSupport.write(store, new HarnessSupport.StateCommand<WaitRecord>() {
            @Override
            public WaitRecord apply(HarnessState state) {
                return ensureWaitInternal(state, executionKey, taskId, requestedWaitId,
                        waitType, operationId, externalKey, payload, effectiveActor);
            }
        });
    }

    WaitRecord requestApproval(String executionId,
                               final String taskId,
                               final String toolName,
                               final String callId,
                               final String arguments,
                               String invocationId,
                               HarnessActor actor) {
        final String executionKey = HarnessSupport.requireText(executionId, "execution id");
        final String invocationKey = HarnessSupport.trimToNull(invocationId);
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return HarnessSupport.write(store, new HarnessSupport.StateCommand<WaitRecord>() {
            @Override
            public WaitRecord apply(HarnessState state) {
                ExecutionRecord execution = HarnessSupport.requireExecution(state, executionKey);
                ToolInvocationRecord invocation = invocationKey == null
                        ? null : toolInvocationService.requireApprovalInvocation(state, invocationKey, execution,
                        toolName, callId, arguments);
                for (WaitRecord wait : state.getWaits().values()) {
                    if (wait == null || !WaitType.APPROVAL.equals(wait.getType())
                            || !executionKey.equals(wait.getExecutionId())) {
                        continue;
                    }
                    Map<String, Object> existingPayload = wait.getPayload();
                    if (existingPayload == null) {
                        existingPayload = new LinkedHashMap<String, Object>();
                    }
                    if (HarnessSupport.safeEquals(toolName, String.valueOf(existingPayload.get("toolName")))
                            && toolInvocationService.approvalMatches(existingPayload, callId, arguments)
                            && WaitStatus.OPEN.equals(wait.getStatus())) {
                        if (invocation != null) {
                            existingPayload.put(AgentToolCall.METADATA_KEY_HARNESS_INVOCATION_ID,
                                    invocationKey);
                            wait.setPayload(existingPayload);
                            toolInvocationService.linkApprovalInvocation(invocation, wait, effectiveActor, state);
                        }
                        return wait.copy();
                    }
                }
                Map<String, Object> payload = new LinkedHashMap<String, Object>();
                payload.put("toolName", toolName);
                payload.put("callId", callId);
                payload.put("arguments", arguments);
                payload.put("approval", true);
                if (invocationKey != null) {
                    payload.put(AgentToolCall.METADATA_KEY_HARNESS_INVOCATION_ID, invocationKey);
                }
                WaitRecord wait = ensureWaitInternal(state, executionKey, taskId,
                        HarnessSupport.valueOrGenerated(null, "wait_"), WaitType.APPROVAL, null,
                        toolName, payload, effectiveActor);
                if (invocation != null) {
                    toolInvocationService.linkApprovalInvocation(invocation, wait, effectiveActor, state);
                }
                return wait;
            }
        });
    }

    boolean isApprovalGranted(String executionId,
                              String toolName,
                              String callId,
                              String arguments) {
        String execKey = HarnessSupport.trimToNull(executionId);
        if (execKey == null) {
            return false;
        }
        for (HarnessEntityRecord row : incrementalStore.listEntitiesByExecution(HarnessEntityIndex.TYPE_WAIT, execKey)) {
            WaitRecord wait = row == null ? null : row.decode(WaitRecord.class);
            if (wait == null || !WaitType.APPROVAL.equals(wait.getType())
                    || !HarnessSupport.safeEquals(execKey, wait.getExecutionId())
                    || !WaitStatus.DELIVERED.equals(wait.getStatus())) {
                continue;
            }
            Map<String, Object> payload = wait.getPayload();
            if (payload == null || !HarnessSupport.safeEquals(toolName, String.valueOf(payload.get("toolName")))) {
                continue;
            }
            if (toolInvocationService.deliveryApproved(payload.get("delivery"))
                    && toolInvocationService.approvalMatches(payload, callId, arguments)) {
                return true;
            }
        }
        return false;
    }

    WakeupRecord deliverWaitInternal(String waitId,
                                     final Object input,
                                     final AgentSessionSnapshot sessionSnapshot,
                                     final HarnessAdapterState adapterState,
                                     HarnessActor actor) {
        final String id = HarnessSupport.requireText(waitId, "wait id");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        final ExecutionRecord[] requeuedExecution = new ExecutionRecord[1];
        WakeupRecord wakeup = HarnessSupport.write(store, new HarnessSupport.StateCommand<WakeupRecord>() {
            @Override
            public WakeupRecord apply(HarnessState state) {
                WaitRecord wait = state.getWaits().get(id);
                if (wait == null) {
                    throw new HarnessValidationException("wait not found: " + id);
                }
                if (WaitStatus.DELIVERED.equals(wait.getStatus())) {
                    for (WakeupRecord existing : state.getWakeups().values()) {
                        if (existing != null && id.equals(existing.getWaitId())) {
                            return existing.copy();
                        }
                    }
                }
                if (!WaitStatus.OPEN.equals(wait.getStatus())) {
                    throw new HarnessConflictException("wait is not open: " + id);
                }
                long currentTime = HarnessSupport.now();
                wait.setStatus(WaitStatus.DELIVERED);
                wait.setResolvedAtEpochMs(currentTime);
                Map<String, Object> waitPayload = wait.getPayload() == null
                        ? new LinkedHashMap<String, Object>() : wait.getPayload();
                waitPayload.put("delivery", input);
                wait.setPayload(waitPayload);
                if (sessionSnapshot != null && sessionSnapshot.getSessionId() != null) {
                    state.getSessions().put(sessionSnapshot.getSessionId(),
                            HarnessJson.copy(sessionSnapshot, AgentSessionSnapshot.class));
                }
                String wakeupId = HarnessSupport.valueOrGenerated(null, "wakeup_");
                WakeupRecord wakeup = WakeupRecord.builder()
                        .wakeupId(wakeupId)
                        .waitId(id)
                        .executionId(wait.getExecutionId())
                        .type(wait.getType())
                        .dueAtEpochMs(wait.getDueAtEpochMs())
                        .deliveredAtEpochMs(currentTime)
                        .payload(HarnessSupport.copyMap(waitPayload))
                        .build();
                state.getWakeups().put(wakeupId, wakeup);
                ExecutionRecord execution = state.getExecutions().get(wait.getExecutionId());
                if (adapterState != null && execution != null && execution.getCheckpointId() != null) {
                    CheckpointRecord checkpoint = state.getCheckpoints().get(execution.getCheckpointId());
                    if (checkpoint != null) {
                        Map<String, Object> checkpointState = checkpoint.getState() == null
                                ? new LinkedHashMap<String, Object>()
                                : new LinkedHashMap<String, Object>(checkpoint.getState());
                        checkpointState.put("harnessAdapterType", adapterState.getAdapterType());
                        checkpointState.put("harnessAdapterState", HarnessJson.toMap(adapterState));
                        checkpoint.setState(checkpointState);
                    }
                }
                TaskRecord task = wait.getTaskId() == null ? null : state.getTasks().get(wait.getTaskId());
                if (execution != null && (ExecutionStatus.WAITING.equals(execution.getStatus())
                        || ExecutionStatus.READY.equals(execution.getStatus()))) {
                    List<WaitRecord> remainingWaits = HarnessProjectionEngine.openWaits(state, wait.getExecutionId());
                    WaitRecord representative = remainingWaits.isEmpty() ? null : remainingWaits.get(0);
                    if (representative == null) {
                        execution.setStatus(ExecutionStatus.READY);
                        execution.setWaitId(null);
                        execution.setOperationId(null);
                        requeuedExecution[0] = execution.copy();
                    } else {
                        execution.setStatus(ExecutionStatus.WAITING);
                        execution.setWaitId(representative.getWaitId());
                        execution.setOperationId(representative.getOperationId());
                    }
                    execution.setUpdatedAtEpochMs(currentTime);
                    execution.setVersion(execution.getVersion() + 1L);
                }
                if (task != null && TaskStatus.WAITING.equals(task.getStatus())
                        && execution != null && ExecutionStatus.READY.equals(execution.getStatus())) {
                    task.setStatus(TaskStatus.ACTIVE);
                    task.setUpdatedAtEpochMs(currentTime);
                    task.setVersion(task.getVersion() + 1L);
                }
                eventJournal.addEvent(state, "wakeup.delivered", wakeupId, effectiveActor,
                        HarnessSupport.mapOf("waitId", id, "executionId", wait.getExecutionId()));
                return wakeup.copy();
            }
        });
        if (requeuedExecution[0] != null) {
            final ExecutionRecord readyExec = requeuedExecution[0];
            incrementalStore.inWriteTransaction(
                    new HarnessIncrementalStore.WriteTransactionAction<Void>() {
                        @Override
                        public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                            ExecutionRecord current = ctx.getEntityAs(
                                    HarnessEntityIndex.TYPE_EXECUTION, readyExec.getExecutionId(), ExecutionRecord.class);
                            if (current != null && ExecutionStatus.READY.equals(current.getStatus())) {
                                ctx.enqueueReadyLease(current.getExecutionId(), current.getTaskId(),
                                        current.getScopeKey(), current.getTargetNodeId(),
                                        current.getPriority(), current.getRequiredTags());
                            }
                            return null;
                        }
                    });
        }
        return wakeup;
    }

    private WaitRecord ensureWaitInternal(HarnessState state,
                                          String executionKey,
                                          String taskId,
                                          String requestedWaitId,
                                          WaitType waitType,
                                          String operationId,
                                          String externalKey,
                                          Map<String, Object> payload,
                                          HarnessActor actor) {
        ExecutionRecord execution = HarnessSupport.requireExecution(state, executionKey);
        WaitRecord existing = state.getWaits().get(requestedWaitId);
        if (existing != null) {
            if (!executionKey.equals(existing.getExecutionId())) {
                throw new HarnessConflictException("wait id is already bound to another execution: "
                        + requestedWaitId);
            }
            return existing.copy();
        }
        String effectiveTaskId = taskId == null ? execution.getTaskId() : HarnessSupport.trimToNull(taskId);
        if (effectiveTaskId != null) {
            if (!HarnessSupport.safeEquals(effectiveTaskId, execution.getTaskId())) {
                throw new HarnessConflictException("wait task does not belong to execution: " + executionKey);
            }
            TaskRecord task = HarnessSupport.requireTask(state, effectiveTaskId);
            HarnessSupport.assertCompatibleScope(task.getScopeKey(), execution.getScopeKey(),
                    "wait and execution scopes must match");
            if (TaskStatus.DONE.equals(task.getStatus()) || TaskStatus.CANCELLED.equals(task.getStatus())) {
                throw new HarnessConflictException("cannot create a wait for a terminal task: " + effectiveTaskId);
            }
            if (TaskStatus.BLOCKED.equals(task.getStatus())
                    || TaskStatus.IN_REVIEW.equals(task.getStatus())) {
                throw new HarnessConflictException("cannot create a wait for task in status "
                        + task.getStatus() + ": " + effectiveTaskId);
            }
        }
        long currentTime = HarnessSupport.now();
        WaitRecord wait = WaitRecord.builder()
                .waitId(requestedWaitId)
                .executionId(executionKey)
                .taskId(effectiveTaskId)
                .type(waitType)
                .status(WaitStatus.OPEN)
                .operationId(operationId)
                .externalKey(externalKey)
                .createdAtEpochMs(currentTime)
                .payload(HarnessSupport.copyMap(payload))
                .build();
        state.getWaits().put(requestedWaitId, wait);
        WaitRecord representative = HarnessProjectionEngine.firstOpenWait(state, executionKey);
        execution.setWaitId(representative == null ? requestedWaitId : representative.getWaitId());
        execution.setOperationId(representative == null ? operationId : representative.getOperationId());
        execution.setUpdatedAtEpochMs(currentTime);
        execution.setVersion(Math.max(1L, execution.getVersion()) + 1L);
        if (effectiveTaskId != null) {
            TaskRecord task = state.getTasks().get(effectiveTaskId);
            if (task != null && !TaskStatus.DONE.equals(task.getStatus())
                    && !TaskStatus.CANCELLED.equals(task.getStatus())) {
                task.setStatus(TaskStatus.WAITING);
                task.setUpdatedAtEpochMs(currentTime);
                task.setVersion(task.getVersion() + 1L);
            }
        }
        eventJournal.addEvent(state, "wait.created", requestedWaitId, actor, HarnessSupport.mapOf(
                "executionId", executionKey, "type", waitType, "operationId", operationId));
        return wait.copy();
    }
}
