package io.github.lnyocly.ai4j.harness;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Cohesive dual-layer (Task + Work) budget and consecutive-failure circuit
 * breaker evaluator and state mutator.
 *
 * <p>On every reported slice (either explicitly via
 * {@link HarnessCommandGateway#reportSliceUsage} or automatically inside
 * {@link HarnessCommandGateway#persistExecutionOutcome}), this coordinator
 * accumulates usage at both Task and Work layers and evaluates:
 * {@code maxTokens}, {@code maxCostUsd}, {@code maxToolCalls},
 * {@code maxWallTimeMs}, and {@code maxConsecutiveFailures}. When any limit is
 * breached, it atomically transitions the Task to {@link TaskStatus#BLOCKED},
 * cancels open {@code READY} dispatch lease slots, marks the breached scope as
 * circuit-broken so no new slices can be claimed, and emits a pending
 * {@link EscalationRecord} for human adjudication.</p>
 */
final class HarnessBudgetCoordinator {

    static final String SCOPE_TASK = "TASK";
    static final String SCOPE_WORK = "WORK";

    static final String DIM_TOKENS = "tokens";
    static final String DIM_COST_USD = "costUsd";
    static final String DIM_TOOL_CALLS = "toolCalls";
    static final String DIM_WALL_TIME_MS = "wallTimeMs";
    static final String DIM_CONSECUTIVE_FAILURES = "consecutiveFailures";

    private static final double COST_EPSILON = 1e-9d;

    private final HarnessEventJournal eventJournal;
    private final HarnessActor defaultActor;

    HarnessBudgetCoordinator(HarnessEventJournal eventJournal, HarnessActor defaultActor) {
        this.eventJournal = eventJournal;
        this.defaultActor = HarnessSupport.normalizeActor(defaultActor, HarnessActor.agent("harness-agent"));
    }

    static HarnessBudgetUsage applySliceUsage(HarnessBudgetUsage existing,
                                              HarnessSliceUsage slice,
                                              long nowEpochMs) {
        HarnessBudgetUsage usage = existing == null
                ? HarnessBudgetUsage.builder().build() : existing.copy();
        if (slice == null) {
            return usage;
        }
        long tokens = Math.max(0L, slice.getTokens());
        double costUsd = (Double.isNaN(slice.getCostUsd()) || Double.isInfinite(slice.getCostUsd())
                || slice.getCostUsd() < 0.0d) ? 0.0d : slice.getCostUsd();
        int toolCalls = Math.max(0, slice.getToolCalls());
        long wallTimeMs = Math.max(0L, slice.getWallTimeMs());

        usage.setTotalTokens(safeAddLong(usage.getTotalTokens(), tokens));
        usage.setTotalCostUsd(usage.getTotalCostUsd() + costUsd);
        usage.setTotalToolCalls(safeAddInt(usage.getTotalToolCalls(), toolCalls));
        usage.setTotalWallTimeMs(safeAddLong(usage.getTotalWallTimeMs(), wallTimeMs));
        usage.setTotalSlices(usage.getTotalSlices() + 1);
        if (slice.isFailed()) {
            usage.setFailedSlices(usage.getFailedSlices() + 1);
            usage.setConsecutiveFailures(usage.getConsecutiveFailures() + 1);
        } else {
            usage.setConsecutiveFailures(0);
        }
        usage.setLastReportedAtEpochMs(nowEpochMs);
        return usage;
    }

    static Breach evaluatePolicy(String scope, HarnessBudgetPolicy policy, HarnessBudgetUsage usage) {
        if (policy == null || usage == null || !policy.hasAnyLimit()) {
            return null;
        }
        if (policy.getMaxConsecutiveFailures() > 0
                && usage.getConsecutiveFailures() >= policy.getMaxConsecutiveFailures()) {
            return new Breach(scope, DIM_CONSECUTIVE_FAILURES,
                    String.valueOf(usage.getConsecutiveFailures()),
                    String.valueOf(policy.getMaxConsecutiveFailures()),
                    policy.getEscalationTargetActorId());
        }
        if (policy.getMaxTokens() > 0L && usage.getTotalTokens() > policy.getMaxTokens()) {
            return new Breach(scope, DIM_TOKENS,
                    String.valueOf(usage.getTotalTokens()),
                    String.valueOf(policy.getMaxTokens()),
                    policy.getEscalationTargetActorId());
        }
        if (policy.getMaxCostUsd() > 0.0d && usage.getTotalCostUsd() > policy.getMaxCostUsd() + COST_EPSILON) {
            return new Breach(scope, DIM_COST_USD,
                    formatUsd(usage.getTotalCostUsd()),
                    formatUsd(policy.getMaxCostUsd()),
                    policy.getEscalationTargetActorId());
        }
        if (policy.getMaxToolCalls() > 0 && usage.getTotalToolCalls() > policy.getMaxToolCalls()) {
            return new Breach(scope, DIM_TOOL_CALLS,
                    String.valueOf(usage.getTotalToolCalls()),
                    String.valueOf(policy.getMaxToolCalls()),
                    policy.getEscalationTargetActorId());
        }
        if (policy.getMaxWallTimeMs() > 0L && usage.getTotalWallTimeMs() > policy.getMaxWallTimeMs()) {
            return new Breach(scope, DIM_WALL_TIME_MS,
                    String.valueOf(usage.getTotalWallTimeMs()),
                    String.valueOf(policy.getMaxWallTimeMs()),
                    policy.getEscalationTargetActorId());
        }
        return null;
    }

    static boolean shouldClearCircuitBreaker(HarnessBudgetPolicy policy, HarnessBudgetUsage usage) {
        if (usage == null || !usage.isCircuitBroken()) {
            return false;
        }
        return evaluatePolicy(usage.getTrippedScope() == null ? SCOPE_TASK : usage.getTrippedScope(),
                policy, usage) == null;
    }

    static void clearCircuitBreaker(HarnessBudgetUsage usage) {
        if (usage == null) {
            return;
        }
        usage.setCircuitBroken(false);
        usage.setTrippedScope(null);
        usage.setTrippedDimension(null);
        usage.setTrippedReason(null);
        usage.setEscalationId(null);
        usage.setTrippedAtEpochMs(0L);
    }

    /**
     * Records slice usage and evaluates Task + Work budget circuit breakers inside
     * an active incremental write transaction (zero full-state load/update).
     */
    HarnessBudgetReportResult applyAndEvaluateIncremental(HarnessIncrementalStore.WriteContext ctx,
                                                          HarnessEntityRecord taskRow,
                                                          TaskRecord task,
                                                          String executionId,
                                                          HarnessSliceUsage slice,
                                                          HarnessActor actor,
                                                          long nowEpochMs,
                                                          boolean persistTaskRowIfUnchanged) {
        if (task == null) {
            return HarnessBudgetReportResult.builder()
                    .executionId(executionId)
                    .circuitBroken(false)
                    .build();
        }
        HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        String actorKey = HarnessSupport.actorKey(effectiveActor, defaultActor);

        HarnessBudgetUsage updatedTaskUsage = applySliceUsage(task.getBudgetUsage(), slice, nowEpochMs);
        task.setBudgetUsage(updatedTaskUsage);

        HarnessEntityRecord workRow = null;
        WorkRecord work = null;
        HarnessBudgetUsage updatedWorkUsage = null;
        if (task.getWorkId() != null) {
            workRow = ctx.getEntity(HarnessEntityIndex.TYPE_WORK, task.getWorkId());
            work = workRow == null ? null : workRow.decode(WorkRecord.class);
            if (work != null) {
                updatedWorkUsage = applySliceUsage(work.getBudgetUsage(), slice, nowEpochMs);
                work.setBudgetUsage(updatedWorkUsage);
            }
        }

        Breach breach = evaluatePolicy(SCOPE_TASK, task.getBudgetPolicy(), updatedTaskUsage);
        if (breach == null && work != null) {
            breach = evaluatePolicy(SCOPE_WORK, work.getBudgetPolicy(), updatedWorkUsage);
        }

        EscalationRecord escalation = null;
        boolean newlyTripped = false;
        if (breach != null) {
            String reason = breach.formatReason(task.getTaskId(), work == null ? null : work.getWorkId());
            boolean alreadyEscalated = (SCOPE_TASK.equals(breach.scope)
                    && updatedTaskUsage.isCircuitBroken()
                    && updatedTaskUsage.getEscalationId() != null)
                    || (SCOPE_WORK.equals(breach.scope) && updatedWorkUsage != null
                    && updatedWorkUsage.isCircuitBroken()
                    && updatedWorkUsage.getEscalationId() != null);

            if (!alreadyEscalated) {
                escalation = buildEscalation(task, work, executionId, breach, reason,
                        updatedTaskUsage, updatedWorkUsage, effectiveActor, nowEpochMs);
                HarnessEntityRecord escRow = HarnessEntityIndex.fromEscalation(
                        ctx.getTenantId(), ctx.getHarnessId(), escalation);
                ctx.insertEntity(escRow);
                ctx.appendEvent("escalation.created", HarnessEntityIndex.TYPE_ESCALATION,
                        escalation.getEscalationId(), 1L, actorKey,
                        HarnessSupport.mapOf("taskId", task.getTaskId(),
                                "executionId", executionId,
                                "circuitBreaker", Boolean.TRUE,
                                "scope", breach.scope,
                                "dimension", breach.dimension),
                        escRow.getPayloadJson(), null);
                newlyTripped = true;
            } else {
                String existingEscId = SCOPE_TASK.equals(breach.scope)
                        ? updatedTaskUsage.getEscalationId() : updatedWorkUsage.getEscalationId();
                if (existingEscId != null) {
                    escalation = ctx.getEntityAs(
                            HarnessEntityIndex.TYPE_ESCALATION, existingEscId, EscalationRecord.class);
                }
            }

            String escId = escalation == null ? null : escalation.getEscalationId();
            markBreachedUsage(updatedTaskUsage, breach, reason, escId, nowEpochMs);
            if (SCOPE_WORK.equals(breach.scope) && updatedWorkUsage != null) {
                markBreachedUsage(updatedWorkUsage, breach, reason, escId, nowEpochMs);
            }

            if (!TaskStatus.DONE.equals(task.getStatus()) && !TaskStatus.CANCELLED.equals(task.getStatus())) {
                task.setStatus(TaskStatus.BLOCKED);
                task.setBlockedReason(reason);
            }
            // Immediately cancel open READY dispatch slots so no new slice can be claimed.
            ctx.releaseReadyLeasesForTask(task.getTaskId(), nowEpochMs);
            if (SCOPE_WORK.equals(breach.scope) && work != null && work.getTaskIds() != null) {
                for (String siblingTaskId : work.getTaskIds()) {
                    if (siblingTaskId != null && !siblingTaskId.equals(task.getTaskId())) {
                        ctx.releaseReadyLeasesForTask(siblingTaskId, nowEpochMs);
                    }
                }
            }
        }

        if (work != null && workRow != null) {
            long expectedWorkVer = workRow.getEntityVersion();
            long nextWorkVer = Math.max(Math.max(1L, work.getVersion()) + 1L, expectedWorkVer + 1L);
            work.setUpdatedAtEpochMs(nowEpochMs);
            work.setVersion(nextWorkVer);
            HarnessEntityRecord updatedWorkRow = HarnessEntityIndex.fromWork(
                    ctx.getTenantId(), ctx.getHarnessId(), work);
            updatedWorkRow.setEntityVersion(nextWorkVer);
            ctx.updateEntityOptimistic(updatedWorkRow, expectedWorkVer);
            ctx.appendEvent("work.budget_updated", HarnessEntityIndex.TYPE_WORK, work.getWorkId(),
                    nextWorkVer, actorKey,
                    HarnessSupport.mapOf("taskId", task.getTaskId(), "executionId", executionId),
                    updatedWorkRow.getPayloadJson(), null);
        }

        if (persistTaskRowIfUnchanged && taskRow != null) {
            long expectedTaskVer = taskRow.getEntityVersion();
            long nextTaskVer = Math.max(Math.max(1L, task.getVersion()) + 1L, expectedTaskVer + 1L);
            task.setUpdatedAtEpochMs(nowEpochMs);
            task.setVersion(nextTaskVer);
            HarnessEntityRecord updatedTaskRow = HarnessEntityIndex.fromTask(
                    ctx.getTenantId(), ctx.getHarnessId(), task);
            updatedTaskRow.setEntityVersion(nextTaskVer);
            ctx.updateEntityOptimistic(updatedTaskRow, expectedTaskVer);
            ctx.appendEvent("task.budget_updated", HarnessEntityIndex.TYPE_TASK, task.getTaskId(),
                    nextTaskVer, actorKey,
                    HarnessSupport.mapOf("executionId", executionId, "workId", work == null ? null : work.getWorkId()),
                    updatedTaskRow.getPayloadJson(), null);
        }

        if (breach != null && newlyTripped) {
            String reason = breach.formatReason(task.getTaskId(), work == null ? null : work.getWorkId());
            ctx.appendEvent("budget.circuit_broken", HarnessEntityIndex.TYPE_TASK, task.getTaskId(),
                    Math.max(1L, task.getVersion()), actorKey,
                    HarnessSupport.mapOf("scope", breach.scope,
                            "dimension", breach.dimension,
                            "currentValue", breach.currentValue,
                            "limitValue", breach.limitValue,
                            "workId", work == null ? null : work.getWorkId(),
                            "executionId", executionId,
                            "escalationId", escalation == null ? null : escalation.getEscalationId(),
                            "reason", reason),
                    null, null);
        }

        return HarnessBudgetReportResult.builder()
                .taskId(task.getTaskId())
                .workId(work == null ? null : work.getWorkId())
                .executionId(executionId)
                .taskUsage(updatedTaskUsage.copy())
                .workUsage(updatedWorkUsage == null ? null : updatedWorkUsage.copy())
                .circuitBroken(breach != null || updatedTaskUsage.isCircuitBroken()
                        || (updatedWorkUsage != null && updatedWorkUsage.isCircuitBroken()))
                .trippedScope(breach == null ? updatedTaskUsage.getTrippedScope() : breach.scope)
                .trippedDimension(breach == null ? updatedTaskUsage.getTrippedDimension() : breach.dimension)
                .currentValue(breach == null ? null : breach.currentValue)
                .limitValue(breach == null ? null : breach.limitValue)
                .reason(breach == null ? updatedTaskUsage.getTrippedReason()
                        : breach.formatReason(task.getTaskId(), work == null ? null : work.getWorkId()))
                .task(task.copy())
                .escalation(escalation == null ? null : escalation.copy())
                .build();
    }

    /**
     * Records slice usage and evaluates Task + Work budget circuit breakers on
     * {@link FileHarnessStore} (in-memory {@link HarnessState} mutation).
     */
    HarnessBudgetReportResult applyAndEvaluateState(HarnessState state,
                                                    TaskRecord task,
                                                    String executionId,
                                                    HarnessSliceUsage slice,
                                                    HarnessActor actor,
                                                    long nowEpochMs) {
        if (task == null) {
            return HarnessBudgetReportResult.builder()
                    .executionId(executionId)
                    .circuitBroken(false)
                    .build();
        }
        HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);

        HarnessBudgetUsage updatedTaskUsage = applySliceUsage(task.getBudgetUsage(), slice, nowEpochMs);
        task.setBudgetUsage(updatedTaskUsage);

        WorkRecord work = task.getWorkId() == null ? null : state.getWorks().get(task.getWorkId());
        HarnessBudgetUsage updatedWorkUsage = null;
        if (work != null) {
            updatedWorkUsage = applySliceUsage(work.getBudgetUsage(), slice, nowEpochMs);
            work.setBudgetUsage(updatedWorkUsage);
            work.setUpdatedAtEpochMs(nowEpochMs);
            work.setVersion(Math.max(1L, work.getVersion()) + 1L);
        }

        Breach breach = evaluatePolicy(SCOPE_TASK, task.getBudgetPolicy(), updatedTaskUsage);
        if (breach == null && work != null) {
            breach = evaluatePolicy(SCOPE_WORK, work.getBudgetPolicy(), updatedWorkUsage);
        }

        EscalationRecord escalation = null;
        if (breach != null) {
            String reason = breach.formatReason(task.getTaskId(), work == null ? null : work.getWorkId());
            boolean alreadyEscalated = (SCOPE_TASK.equals(breach.scope)
                    && updatedTaskUsage.isCircuitBroken()
                    && updatedTaskUsage.getEscalationId() != null)
                    || (SCOPE_WORK.equals(breach.scope) && updatedWorkUsage != null
                    && updatedWorkUsage.isCircuitBroken()
                    && updatedWorkUsage.getEscalationId() != null);

            if (!alreadyEscalated) {
                escalation = buildEscalation(task, work, executionId, breach, reason,
                        updatedTaskUsage, updatedWorkUsage, effectiveActor, nowEpochMs);
                state.getEscalations().put(escalation.getEscalationId(), escalation);
                eventJournal.addEvent(state, "escalation.created", escalation.getEscalationId(), effectiveActor,
                        HarnessSupport.mapOf("taskId", task.getTaskId(),
                                "executionId", executionId,
                                "circuitBreaker", Boolean.TRUE,
                                "scope", breach.scope,
                                "dimension", breach.dimension));
                eventJournal.addEvent(state, "budget.circuit_broken", task.getTaskId(), effectiveActor,
                        HarnessSupport.mapOf("scope", breach.scope,
                                "dimension", breach.dimension,
                                "currentValue", breach.currentValue,
                                "limitValue", breach.limitValue,
                                "workId", work == null ? null : work.getWorkId(),
                                "executionId", executionId,
                                "escalationId", escalation.getEscalationId(),
                                "reason", reason));
            } else {
                String existingEscId = SCOPE_TASK.equals(breach.scope)
                        ? updatedTaskUsage.getEscalationId() : updatedWorkUsage.getEscalationId();
                if (existingEscId != null) {
                    escalation = state.getEscalations().get(existingEscId);
                }
            }

            String escId = escalation == null ? null : escalation.getEscalationId();
            markBreachedUsage(updatedTaskUsage, breach, reason, escId, nowEpochMs);
            if (SCOPE_WORK.equals(breach.scope) && updatedWorkUsage != null) {
                markBreachedUsage(updatedWorkUsage, breach, reason, escId, nowEpochMs);
            }
            if (!TaskStatus.DONE.equals(task.getStatus()) && !TaskStatus.CANCELLED.equals(task.getStatus())) {
                task.setStatus(TaskStatus.BLOCKED);
                task.setBlockedReason(reason);
            }
        }
        if (work != null) {
            eventJournal.addEvent(state, "work.budget_updated", work.getWorkId(), effectiveActor,
                    HarnessSupport.mapOf("taskId", task.getTaskId(), "executionId", executionId));
        }
        eventJournal.addEvent(state, "task.budget_updated", task.getTaskId(), effectiveActor,
                HarnessSupport.mapOf("executionId", executionId, "workId", work == null ? null : work.getWorkId()));

        return HarnessBudgetReportResult.builder()
                .taskId(task.getTaskId())
                .workId(work == null ? null : work.getWorkId())
                .executionId(executionId)
                .taskUsage(updatedTaskUsage.copy())
                .workUsage(updatedWorkUsage == null ? null : updatedWorkUsage.copy())
                .circuitBroken(breach != null || updatedTaskUsage.isCircuitBroken()
                        || (updatedWorkUsage != null && updatedWorkUsage.isCircuitBroken()))
                .trippedScope(breach == null ? updatedTaskUsage.getTrippedScope() : breach.scope)
                .trippedDimension(breach == null ? updatedTaskUsage.getTrippedDimension() : breach.dimension)
                .currentValue(breach == null ? null : breach.currentValue)
                .limitValue(breach == null ? null : breach.limitValue)
                .reason(breach == null ? updatedTaskUsage.getTrippedReason()
                        : breach.formatReason(task.getTaskId(), work == null ? null : work.getWorkId()))
                .task(task.copy())
                .escalation(escalation == null ? null : escalation.copy())
                .build();
    }

    private static void markBreachedUsage(HarnessBudgetUsage usage,
                                          Breach breach,
                                          String reason,
                                          String escalationId,
                                          long nowEpochMs) {
        usage.setCircuitBroken(true);
        usage.setTrippedScope(breach.scope);
        usage.setTrippedDimension(breach.dimension);
        usage.setTrippedReason(reason);
        if (escalationId != null) {
            usage.setEscalationId(escalationId);
        }
        if (usage.getTrippedAtEpochMs() <= 0L) {
            usage.setTrippedAtEpochMs(nowEpochMs);
        }
    }

    private static EscalationRecord buildEscalation(TaskRecord task,
                                                    WorkRecord work,
                                                    String executionId,
                                                    Breach breach,
                                                    String reason,
                                                    HarnessBudgetUsage taskUsage,
                                                    HarnessBudgetUsage workUsage,
                                                    HarnessActor actor,
                                                    long nowEpochMs) {
        String escalationId = HarnessSupport.valueOrGenerated(null, "esc_");
        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        meta.put("circuitBreaker", Boolean.TRUE);
        meta.put("errorCode", HarnessLeaseCoordinator.ERROR_BUDGET_EXCEEDED);
        meta.put("scope", breach.scope);
        meta.put("dimension", breach.dimension);
        meta.put("currentValue", breach.currentValue);
        meta.put("limitValue", breach.limitValue);
        meta.put("taskId", task.getTaskId());
        if (work != null) {
            meta.put("workId", work.getWorkId());
        }
        if (executionId != null) {
            meta.put("executionId", executionId);
        }
        meta.put("taskTotalTokens", Long.valueOf(taskUsage.getTotalTokens()));
        meta.put("taskTotalCostUsd", Double.valueOf(taskUsage.getTotalCostUsd()));
        meta.put("taskTotalToolCalls", Integer.valueOf(taskUsage.getTotalToolCalls()));
        meta.put("taskTotalWallTimeMs", Long.valueOf(taskUsage.getTotalWallTimeMs()));
        meta.put("taskConsecutiveFailures", Integer.valueOf(taskUsage.getConsecutiveFailures()));
        if (workUsage != null) {
            meta.put("workTotalTokens", Long.valueOf(workUsage.getTotalTokens()));
            meta.put("workTotalCostUsd", Double.valueOf(workUsage.getTotalCostUsd()));
            meta.put("workTotalToolCalls", Integer.valueOf(workUsage.getTotalToolCalls()));
            meta.put("workTotalWallTimeMs", Long.valueOf(workUsage.getTotalWallTimeMs()));
            meta.put("workConsecutiveFailures", Integer.valueOf(workUsage.getConsecutiveFailures()));
        }

        List<String> options = Arrays.asList(
                "raise_budget_and_resume",
                "cancel_task",
                "inspect_and_reconcile");
        String question = "Budget circuit breaker tripped (" + breach.scope + "." + breach.dimension
                + "=" + breach.currentValue + " exceeded limit " + breach.limitValue
                + ") for task " + task.getTaskId()
                + (work != null && SCOPE_WORK.equals(breach.scope) ? " in work " + work.getWorkId() : "")
                + ". Raise budget and resume, or cancel?";

        return EscalationRecord.builder()
                .escalationId(escalationId)
                .scopeKey(task.getScopeKey())
                .taskId(task.getTaskId())
                .executionId(executionId)
                .targetActorId(HarnessSupport.trimToNull(breach.targetActorId))
                .requester(HarnessSupport.copyActor(actor))
                .question(question)
                .options(options)
                .recommend("inspect_and_reconcile")
                .reason(reason)
                .status(EscalationStatus.OPEN)
                .createdAtEpochMs(nowEpochMs)
                .version(1L)
                .metadata(meta)
                .build();
    }

    private static long safeAddLong(long current, long delta) {
        if (delta <= 0L) {
            return current;
        }
        if (Long.MAX_VALUE - current < delta) {
            return Long.MAX_VALUE;
        }
        return current + delta;
    }

    private static int safeAddInt(int current, int delta) {
        if (delta <= 0) {
            return current;
        }
        if (Integer.MAX_VALUE - current < delta) {
            return Integer.MAX_VALUE;
        }
        return current + delta;
    }

    private static String formatUsd(double value) {
        String formatted = String.format(Locale.ROOT, "%.6f", value);
        while (formatted.contains(".") && (formatted.endsWith("0") || formatted.endsWith("."))) {
            formatted = formatted.substring(0, formatted.length() - 1);
        }
        return formatted;
    }

    static final class Breach {
        final String scope;
        final String dimension;
        final String currentValue;
        final String limitValue;
        final String targetActorId;

        Breach(String scope, String dimension, String currentValue, String limitValue, String targetActorId) {
            this.scope = scope;
            this.dimension = dimension;
            this.currentValue = currentValue;
            this.limitValue = limitValue;
            this.targetActorId = targetActorId;
        }

        String formatReason(String taskId, String workId) {
            String target = SCOPE_WORK.equals(scope) && workId != null ? "work=" + workId : "task=" + taskId;
            return HarnessLeaseCoordinator.ERROR_BUDGET_EXCEEDED + "[" + scope + ":" + dimension
                    + " " + currentValue + " / " + limitValue + " (" + target + ")]";
        }
    }
}
