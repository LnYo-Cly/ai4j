package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;

import java.util.Locale;
import java.util.Map;

/**
 * Cohesive command delegate for durable tool invocation lifecycle,
 * approval retry matching, late-completion quarantine, and reconciliation.
 */
final class ToolInvocationCommandService {

    private final HarnessStore store;
    private final HarnessIncrementalStore incrementalStore;
    private final HarnessContract contract;
    private final HarnessEventJournal eventJournal;
    private final HarnessActor defaultActor;

    ToolInvocationCommandService(HarnessStore store,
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

    ToolInvocationRecord findApprovedWaitingToolInvocation(final String executionId,
                                                           final String scopeKey,
                                                           final String toolName,
                                                           final String callId,
                                                           final String arguments) {
        String execKey = HarnessSupport.trimToNull(executionId);
        if (execKey == null) {
            return null;
        }
        return incrementalStore.inReadTransaction(ctx -> {
            ToolInvocationRecord match = null;
            for (HarnessEntityRecord row : ctx.listEntitiesByExecution(HarnessEntityIndex.TYPE_TOOL_INVOCATION, execKey)) {
                ToolInvocationRecord invocation = row == null ? null : row.decode(ToolInvocationRecord.class);
                if (invocation == null || !ToolInvocationStatus.WAITING.equals(invocation.getStatus())
                        || !HarnessSupport.safeEquals(execKey, invocation.getExecutionId())
                        || !HarnessSupport.visibleScope(invocation.getScopeKey(), scopeKey)
                        || !HarnessSupport.safeEquals(toolName, invocation.getToolName())
                        || !equivalentNullableArguments(invocation.getArguments(), arguments)
                        || !approvedInvocationRetry(ctx, invocation, toolName, callId, arguments)) {
                    continue;
                }
                if (match != null) {
                    return null;
                }
                match = invocation;
            }
            return match == null ? null : match.copy();
        });
    }

    ToolInvocationReservation reserveToolInvocation(final HarnessToolInvocationSpec spec,
                                                    HarnessActor actor) {
        if (spec == null) {
            throw new HarnessValidationException("tool invocation specification is required");
        }
        final String invocationId = HarnessSupport.requireText(spec.getInvocationId(), "tool invocation id");
        final String executionId = HarnessSupport.requireText(spec.getExecutionId(), "execution id");
        final String toolName = HarnessSupport.requireText(spec.getToolName(), "tool name");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return HarnessSupport.write(store, new HarnessSupport.StateCommand<ToolInvocationReservation>() {
            @Override
            public ToolInvocationReservation apply(HarnessState state) {
                ExecutionRecord execution = HarnessSupport.requireExecution(state, executionId);
                String invocationScope = HarnessSupport.normalizeScope(spec.getScopeKey());
                HarnessSupport.assertCompatibleScope(invocationScope, execution.getScopeKey(),
                        "tool invocation and execution scopes must match");
                if (invocationScope == null) {
                    invocationScope = execution.getScopeKey();
                }
                if (spec.getTaskId() != null && !HarnessSupport.safeEquals(spec.getTaskId(), execution.getTaskId())) {
                    throw new HarnessConflictException("tool invocation task does not belong to execution: "
                            + invocationId);
                }
                if (spec.getSessionId() != null
                        && !HarnessSupport.safeEquals(spec.getSessionId(), execution.getSessionId())) {
                    throw new HarnessConflictException("tool invocation session does not belong to execution: "
                            + invocationId);
                }
                ToolInvocationRecord existing = state.getToolInvocations().get(invocationId);
                if (existing != null) {
                    if (ToolInvocationStatus.WAITING.equals(existing.getStatus())
                            && approvedInvocationRetry(state, existing, spec)) {
                        assertSameToolInvocationForApprovedRetry(existing, spec, invocationScope);
                        existing.setStatus(ToolInvocationStatus.STARTED);
                        existing.setOperationId(null);
                        existing.setWaitId(null);
                        existing.setOutput(null);
                        existing.setError(null);
                        existing.setUpdatedAtEpochMs(HarnessSupport.now());
                        existing.setVersion(existing.getVersion() + 1L);
                        eventJournal.addEvent(state, "tool.invocation_restarted_after_approval", invocationId,
                                effectiveActor, HarnessSupport.mapOf("executionId", executionId,
                                        "toolName", toolName, "callId", spec.getCallId()));
                        return ToolInvocationReservation.builder()
                                .invocation(existing.copy())
                                .created(true)
                                .build();
                    }
                    assertSameToolInvocation(existing, spec, invocationScope);
                    return ToolInvocationReservation.builder()
                            .invocation(existing.copy())
                            .created(false)
                            .build();
                }
                long currentTime = HarnessSupport.now();
                ToolInvocationRecord invocation = ToolInvocationRecord.builder()
                        .invocationId(invocationId)
                        .executionId(executionId)
                        .taskId(spec.getTaskId() == null ? execution.getTaskId() : spec.getTaskId())
                        .sessionId(spec.getSessionId() == null ? execution.getSessionId() : spec.getSessionId())
                        .scopeKey(invocationScope)
                        .toolName(toolName)
                        .callId(spec.getCallId())
                        .arguments(spec.getArguments())
                        .status(ToolInvocationStatus.STARTED)
                        .createdBy(HarnessSupport.actorKey(effectiveActor, defaultActor))
                        .createdAtEpochMs(currentTime)
                        .updatedAtEpochMs(currentTime)
                        .version(1L)
                        .build();
                state.getToolInvocations().put(invocationId, invocation);
                eventJournal.addEvent(state, "tool.invocation_started", invocationId, effectiveActor,
                        HarnessSupport.mapOf("executionId", executionId, "taskId", invocation.getTaskId(),
                                "toolName", toolName, "callId", spec.getCallId()));
                return ToolInvocationReservation.builder()
                        .invocation(invocation.copy())
                        .created(true)
                        .build();
            }
        });
    }

    ToolInvocationRecord markToolInvocationWaiting(String invocationId,
                                                   final String operationId,
                                                   final String waitId,
                                                   HarnessActor actor) {
        final String id = HarnessSupport.requireText(invocationId, "tool invocation id");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return HarnessSupport.write(store, new HarnessSupport.StateCommand<ToolInvocationRecord>() {
            @Override
            public ToolInvocationRecord apply(HarnessState state) {
                ToolInvocationRecord invocation = state.getToolInvocations().get(id);
                if (invocation == null) {
                    throw new HarnessValidationException("tool invocation not found: " + id);
                }
                if (ToolInvocationStatus.CANCELLED.equals(invocation.getStatus())
                        || ToolInvocationStatus.SUCCEEDED.equals(invocation.getStatus())
                        || ToolInvocationStatus.FAILED.equals(invocation.getStatus())
                        || ToolInvocationStatus.UNKNOWN.equals(invocation.getStatus())) {
                    return invocation.copy();
                }
                if (ToolInvocationStatus.WAITING.equals(invocation.getStatus())) {
                    if (operationId != null && invocation.getOperationId() != null
                            && !HarnessSupport.safeEquals(operationId, invocation.getOperationId())) {
                        throw new HarnessConflictException("tool invocation operation id changed: " + id);
                    }
                    if (waitId != null && invocation.getWaitId() != null
                            && !HarnessSupport.safeEquals(waitId, invocation.getWaitId())) {
                        throw new HarnessConflictException("tool invocation wait id changed: " + id);
                    }
                    return invocation.copy();
                }
                if (!ToolInvocationStatus.STARTED.equals(invocation.getStatus())) {
                    throw new HarnessConflictException("tool invocation cannot wait from status "
                            + invocation.getStatus() + ": " + id);
                }
                invocation.setStatus(ToolInvocationStatus.WAITING);
                invocation.setOperationId(operationId);
                invocation.setWaitId(waitId);
                invocation.setUpdatedAtEpochMs(HarnessSupport.now());
                invocation.setVersion(invocation.getVersion() + 1L);
                eventJournal.addEvent(state, "tool.invocation_waiting", id, effectiveActor,
                        HarnessSupport.mapOf("operationId", operationId, "waitId", waitId));
                return invocation.copy();
            }
        });
    }

    ToolInvocationRecord completeToolInvocation(String invocationId,
                                                final ToolInvocationStatus status,
                                                final String operationId,
                                                final String waitId,
                                                final String output,
                                                final String error,
                                                HarnessActor actor) {
        final String id = HarnessSupport.requireText(invocationId, "tool invocation id");
        if (status == null || ToolInvocationStatus.STARTED.equals(status)
                || ToolInvocationStatus.WAITING.equals(status)) {
            throw new HarnessValidationException("tool invocation completion must be terminal");
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return HarnessSupport.write(store, new HarnessSupport.StateCommand<ToolInvocationRecord>() {
            @Override
            public ToolInvocationRecord apply(HarnessState state) {
                ToolInvocationRecord invocation = state.getToolInvocations().get(id);
                if (invocation == null) {
                    throw new HarnessValidationException("tool invocation not found: " + id);
                }
                if (ToolInvocationStatus.CANCELLED.equals(invocation.getStatus())) {
                    recordQuarantinedCompletion(state, invocation, status, operationId, waitId,
                            output, error, effectiveActor);
                    return invocation.copy();
                }
                if (ToolInvocationStatus.SUCCEEDED.equals(invocation.getStatus())
                        || ToolInvocationStatus.FAILED.equals(invocation.getStatus())
                        || ToolInvocationStatus.UNKNOWN.equals(invocation.getStatus())) {
                    return invocation.copy();
                }
                invocation.setStatus(status);
                if (operationId != null) invocation.setOperationId(operationId);
                if (waitId != null) invocation.setWaitId(waitId);
                invocation.setOutput(output);
                invocation.setError(error);
                invocation.setUpdatedAtEpochMs(HarnessSupport.now());
                invocation.setVersion(invocation.getVersion() + 1L);
                eventJournal.addEvent(state, "tool.invocation_" + status.name().toLowerCase(Locale.ROOT), id,
                        effectiveActor, HarnessSupport.mapOf("operationId", operationId, "waitId", waitId,
                                "error", error));
                return invocation.copy();
            }
        });
    }

    ToolInvocationRecord reconcileToolInvocation(String invocationId,
                                                 final ToolInvocationStatus resolution,
                                                 final String output,
                                                 final String error,
                                                 HarnessActor actor) {
        final String id = HarnessSupport.requireText(invocationId, "tool invocation id");
        if (resolution == null || ToolInvocationStatus.STARTED.equals(resolution)
                || ToolInvocationStatus.WAITING.equals(resolution)) {
            throw new HarnessValidationException("tool invocation reconciliation must be terminal");
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return HarnessSupport.write(store, new HarnessSupport.StateCommand<ToolInvocationRecord>() {
            @Override
            public ToolInvocationRecord apply(HarnessState state) {
                ToolInvocationRecord invocation = state.getToolInvocations().get(id);
                if (invocation == null) {
                    throw new HarnessValidationException("tool invocation not found: " + id);
                }
                if (!contract.mayReconcileToolInvocation(effectiveActor, invocation, resolution)) {
                    throw new HarnessValidationException(
                            "actor is not allowed to reconcile this tool invocation");
                }
                if (ToolInvocationStatus.CANCELLED.equals(invocation.getStatus())
                        || ToolInvocationStatus.SUCCEEDED.equals(invocation.getStatus())
                        || ToolInvocationStatus.FAILED.equals(invocation.getStatus())) {
                    throw new HarnessConflictException("tool invocation is already terminal: " + id);
                }
                invocation.setStatus(resolution);
                invocation.setOutput(output);
                invocation.setError(error);
                invocation.setUpdatedAtEpochMs(HarnessSupport.now());
                invocation.setVersion(invocation.getVersion() + 1L);
                eventJournal.addEvent(state, "tool.invocation_reconciled", id, effectiveActor,
                        HarnessSupport.mapOf("resolution", resolution, "error", error));
                return invocation.copy();
            }
        });
    }

    ToolInvocationRecord requireApprovalInvocation(HarnessState state,
                                                   String invocationId,
                                                   ExecutionRecord execution,
                                                   String toolName,
                                                   String callId,
                                                   String arguments) {
        ToolInvocationRecord invocation = state.getToolInvocations().get(invocationId);
        if (invocation == null) {
            throw new HarnessValidationException("tool invocation not found: " + invocationId);
        }
        if (!HarnessSupport.safeEquals(invocation.getExecutionId(), execution.getExecutionId())
                || !HarnessSupport.safeEquals(invocation.getToolName(), toolName)
                || !HarnessSupport.safeEquals(invocation.getCallId(), callId)
                || !equivalentNullableArguments(invocation.getArguments(), arguments)) {
            throw new HarnessConflictException("approval invocation does not match the requested tool call: "
                    + invocationId);
        }
        if (!ToolInvocationStatus.STARTED.equals(invocation.getStatus())
                && !ToolInvocationStatus.WAITING.equals(invocation.getStatus())) {
            throw new HarnessConflictException("tool invocation cannot wait from status "
                    + invocation.getStatus() + ": " + invocationId);
        }
        return invocation;
    }

    void linkApprovalInvocation(ToolInvocationRecord invocation,
                                WaitRecord wait,
                                HarnessActor actor,
                                HarnessState state) {
        if (invocation == null || wait == null) {
            return;
        }
        if (ToolInvocationStatus.WAITING.equals(invocation.getStatus())) {
            if (invocation.getWaitId() != null
                    && !HarnessSupport.safeEquals(invocation.getWaitId(), wait.getWaitId())) {
                throw new HarnessConflictException("tool invocation approval wait changed: "
                        + invocation.getInvocationId());
            }
            if (invocation.getWaitId() == null) {
                invocation.setWaitId(wait.getWaitId());
                invocation.setUpdatedAtEpochMs(HarnessSupport.now());
                invocation.setVersion(invocation.getVersion() + 1L);
            }
            return;
        }
        if (!ToolInvocationStatus.STARTED.equals(invocation.getStatus())) {
            throw new HarnessConflictException("tool invocation cannot wait from status "
                    + invocation.getStatus() + ": " + invocation.getInvocationId());
        }
        invocation.setStatus(ToolInvocationStatus.WAITING);
        invocation.setOperationId(null);
        invocation.setWaitId(wait.getWaitId());
        invocation.setUpdatedAtEpochMs(HarnessSupport.now());
        invocation.setVersion(invocation.getVersion() + 1L);
        eventJournal.addEvent(state, "tool.invocation_waiting", invocation.getInvocationId(), actor,
                HarnessSupport.mapOf("operationId", null, "waitId", wait.getWaitId(), "reason", "approval"));
    }

    boolean deliveryApproved(Object value) {
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        if (value instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) value;
            Object approved = map.get("approved");
            if (approved instanceof Boolean) {
                return ((Boolean) approved).booleanValue();
            }
            Object decision = map.get("decision");
            if (decision != null) {
                return isApprovalWord(String.valueOf(decision));
            }
        }
        return value != null && isApprovalWord(String.valueOf(value));
    }

    boolean approvalMatches(Map<String, Object> payload, String callId, String arguments) {
        String approvedCallId = HarnessSupport.trimToNull(
                payload == null ? null : HarnessSupport.stringValue(payload.get("callId")));
        String approvedArguments = HarnessSupport.trimToNull(
                payload == null ? null : HarnessSupport.stringValue(payload.get("arguments")));
        String requestedCallId = HarnessSupport.trimToNull(callId);
        String requestedArguments = HarnessSupport.trimToNull(arguments);
        if (approvedCallId == null && approvedArguments == null) {
            return true;
        }
        if (approvedCallId != null && requestedCallId != null && approvedCallId.equals(requestedCallId)) {
            return approvedArguments == null || requestedArguments == null
                    || equivalentArguments(approvedArguments, requestedArguments);
        }
        return approvedArguments != null && requestedArguments != null
                && equivalentArguments(approvedArguments, requestedArguments);
    }

    private void assertSameToolInvocation(ToolInvocationRecord existing,
                                          HarnessToolInvocationSpec requested,
                                          String scopeKey) {
        if (!HarnessSupport.safeEquals(existing.getExecutionId(), requested.getExecutionId())
                || !HarnessSupport.safeEquals(existing.getToolName(), requested.getToolName())
                || !HarnessSupport.safeEquals(existing.getCallId(), requested.getCallId())
                || !HarnessSupport.safeEquals(existing.getTaskId(), requested.getTaskId())
                || !HarnessSupport.safeEquals(existing.getSessionId(), requested.getSessionId())
                || !HarnessSupport.safeEquals(existing.getScopeKey(), scopeKey)
                || !equivalentNullableArguments(existing.getArguments(), requested.getArguments())) {
            throw new HarnessConflictException("tool invocation id is already bound to another call: "
                    + existing.getInvocationId());
        }
    }

    private boolean approvedInvocationRetry(HarnessState state,
                                            ToolInvocationRecord invocation,
                                            HarnessToolInvocationSpec requested) {
        return approvedInvocationRetry(state, invocation, requested.getToolName(),
                requested.getCallId(), requested.getArguments());
    }

    private boolean approvedInvocationRetry(HarnessIncrementalStore.ReadContext ctx,
                                            ToolInvocationRecord invocation,
                                            String toolName,
                                            String callId,
                                            String arguments) {
        String waitId = HarnessSupport.trimToNull(invocation.getWaitId());
        if (waitId == null) {
            return false;
        }
        WaitRecord wait = ctx.getEntityAs(HarnessEntityIndex.TYPE_WAIT, waitId, WaitRecord.class);
        return isApprovedRetryWait(wait, invocation, toolName, callId, arguments);
    }

    private boolean approvedInvocationRetry(HarnessState state,
                                            ToolInvocationRecord invocation,
                                            String toolName,
                                            String callId,
                                            String arguments) {
        String waitId = HarnessSupport.trimToNull(invocation.getWaitId());
        if (waitId == null) {
            return false;
        }
        return isApprovedRetryWait(state.getWaits().get(waitId), invocation, toolName, callId, arguments);
    }

    private boolean isApprovedRetryWait(WaitRecord wait,
                                        ToolInvocationRecord invocation,
                                        String toolName,
                                        String callId,
                                        String arguments) {
        if (wait == null || !WaitType.APPROVAL.equals(wait.getType())
                || !WaitStatus.DELIVERED.equals(wait.getStatus())
                || !HarnessSupport.safeEquals(wait.getExecutionId(), invocation.getExecutionId())) {
            return false;
        }
        Map<String, Object> payload = wait.getPayload();
        if (payload == null
                || !HarnessSupport.safeEquals(invocation.getInvocationId(), String.valueOf(
                payload.get(AgentToolCall.METADATA_KEY_HARNESS_INVOCATION_ID)))
                || !HarnessSupport.safeEquals(toolName, String.valueOf(payload.get("toolName")))
                || !deliveryApproved(payload.get("delivery"))) {
            return false;
        }
        return approvalMatches(payload, callId, arguments);
    }

    private void assertSameToolInvocationForApprovedRetry(ToolInvocationRecord existing,
                                                          HarnessToolInvocationSpec requested,
                                                          String scopeKey) {
        if (!HarnessSupport.safeEquals(existing.getExecutionId(), requested.getExecutionId())
                || !HarnessSupport.safeEquals(existing.getToolName(), requested.getToolName())
                || !HarnessSupport.safeEquals(existing.getTaskId(), requested.getTaskId())
                || !HarnessSupport.safeEquals(existing.getSessionId(), requested.getSessionId())
                || !HarnessSupport.safeEquals(existing.getScopeKey(), scopeKey)
                || !equivalentNullableArguments(existing.getArguments(), requested.getArguments())) {
            throw new HarnessConflictException("approved retry does not match the original tool invocation: "
                    + existing.getInvocationId());
        }
    }

    private boolean equivalentNullableArguments(String left, String right) {
        if (left == null || right == null) {
            return HarnessSupport.safeEquals(left, right);
        }
        return equivalentArguments(left, right);
    }

    private boolean equivalentArguments(String left, String right) {
        if (left.equals(right)) {
            return true;
        }
        try {
            Object leftValue = HarnessJson.parseAny(left);
            Object rightValue = HarnessJson.parseAny(right);
            return leftValue == null ? rightValue == null : leftValue.equals(rightValue);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private boolean isApprovalWord(String value) {
        String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        return "approve".equals(normalized) || "approved".equals(normalized)
                || "allow".equals(normalized) || "allowed".equals(normalized)
                || "yes".equals(normalized) || "true".equals(normalized);
    }

    private void recordQuarantinedCompletion(HarnessState state,
                                             ToolInvocationRecord invocation,
                                             ToolInvocationStatus status,
                                             String operationId,
                                             String waitId,
                                             String output,
                                             String error,
                                             HarnessActor actor) {
        String effectiveWaitId = waitId == null ? invocation.getWaitId() : waitId;
        WaitRecord wait = effectiveWaitId == null ? null : state.getWaits().get(effectiveWaitId);
        String effectiveOperationId = operationId == null ? invocation.getOperationId() : operationId;
        eventJournal.addEvent(state, "async.completion_quarantined", invocation.getInvocationId(), actor,
                HarnessSupport.mapOf("waitId", effectiveWaitId,
                        "operationId", effectiveOperationId,
                        "invocationId", invocation.getInvocationId(),
                        "waitStatus", wait == null ? null : wait.getStatus(),
                        "delivery", "quarantined",
                        "error", error,
                        "output", output,
                        "lateCompletion", true,
                        "sideEffectStatus", ToolInvocationStatus.SUCCEEDED.equals(status)
                                ? "possibly_applied" : "unknown"));
    }
}
