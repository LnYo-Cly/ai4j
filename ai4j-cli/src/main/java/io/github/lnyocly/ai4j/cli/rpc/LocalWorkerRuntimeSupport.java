package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.AgentContext;
import io.github.lnyocly.ai4j.agent.interceptor.ModelRequestHook;
import io.github.lnyocly.ai4j.agent.interceptor.ToolCallDecision;
import io.github.lnyocly.ai4j.agent.interceptor.ToolInterceptor;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.coding.CodingAgentResult;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessBudgetReportResult;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessSliceUsage;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.LeaseHeartbeatResult;
import io.github.lnyocly.ai4j.harness.LeaseRecord;
import io.github.lnyocly.ai4j.harness.SteerRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Local Worker autonomous runtime loop collaborator for {@link HarnessRuntimeOrchestrator}.
 *
 * <p>Unifies local worker governance controls:</p>
 * <ul>
 *   <li>Live {@code steer} consumption via {@link ModelRequestHook} (DEF-RT-01)</li>
 *   <li>Budget slice usage reporting via {@code reportSliceUsage} (DEF-RT-02)</li>
 *   <li>Automatic {@code ReadSet} registration for facts and decisions injected into worker prompts (DEF-RT-03)</li>
 *   <li>Pre-edit lease &amp; fencing-token guard via {@link ToolInterceptor} (DEF-RT-09)</li>
 *   <li>Cooperative + subprocess cancellation via {@code harness.runtime.cancel} (DEF-RT-05)</li>
 *   <li>Periodic lease heartbeat renewal for long-running workers (DEF-OPS-01)</li>
 *   <li>Rework &amp; resumed prompt enrichment with prior review findings, escalations, decisions/whyNot,
 *       facts, and failed verify command output (DEF-RT-04, DEF-RT-06, DEF-OPS-03)</li>
 * </ul>
 */
final class LocalWorkerRuntimeSupport {

    private static final Logger LOG = Logger.getLogger(LocalWorkerRuntimeSupport.class.getName());
    private static final long DEFAULT_LEASE_RENEW_MS = 30L * 60L * 1000L;
    private static final long DEFAULT_HEARTBEAT_INTERVAL_MS = 60_000L;

    private static final Set<String> READ_ONLY_TOOLS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList("read", "read_file", "glob", "grep", "harness_context_get")
    ));

    static final class WorkerCancelledException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        WorkerCancelledException(String message) {
            super(message);
        }
    }

    static final class WorkerDispatchSpec {
        final String taskId, workerName, instructions, runtimeId, customBranch, verifyCommand;
        final boolean autoSubmit, autoReview, useWorktree;
        final int maxSteps, verifyTimeoutSec;

        WorkerDispatchSpec(String taskId, String workerName, String instructions, String runtimeId,
                           boolean autoSubmit, boolean autoReview, boolean useWorktree,
                           String customBranch, int maxSteps, String verifyCommand, int verifyTimeoutSec) {
            this.taskId = taskId;
            this.workerName = workerName;
            this.instructions = instructions;
            this.runtimeId = runtimeId;
            this.autoSubmit = autoSubmit;
            this.autoReview = autoReview;
            this.useWorktree = useWorktree;
            this.customBranch = customBranch;
            this.maxSteps = maxSteps;
            this.verifyCommand = verifyCommand;
            this.verifyTimeoutSec = verifyTimeoutSec;
        }
    }

    static final class ActiveWorkerHandle {
        final String activityId, taskId, executionId, leaseId, workerId, runtimeId, worktreePath, worktreeBranch;
        final long fencingToken;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicInteger steersConsumed = new AtomicInteger(0);
        final AtomicInteger observedToolCalls = new AtomicInteger(0);
        final AtomicInteger leaseHeartbeats = new AtomicInteger(0);
        final AtomicReference<Future<Map<String, Object>>> futureRef = new AtomicReference<Future<Map<String, Object>>>();
        final AtomicReference<Process> activeProcessRef = new AtomicReference<Process>();
        final AtomicReference<ScheduledFuture<?>> heartbeatRef = new AtomicReference<ScheduledFuture<?>>();
        final AtomicReference<CodingAgentResult> lastResultRef = new AtomicReference<CodingAgentResult>();

        ActiveWorkerHandle(String activityId, String taskId, String executionId, String leaseId,
                           long fencingToken, String workerId, String runtimeId,
                           String worktreePath, String worktreeBranch) {
            this.activityId = activityId;
            this.taskId = taskId;
            this.executionId = executionId;
            this.leaseId = leaseId;
            this.fencingToken = fencingToken;
            this.workerId = workerId;
            this.runtimeId = runtimeId;
            this.worktreePath = worktreePath;
            this.worktreeBranch = worktreeBranch;
        }

        boolean isCancelled() {
            return cancelled.get();
        }

        void markCancelled() {
            cancelled.set(true);
            destroyActiveProcess();
        }

        void registerProcess(Process proc) {
            activeProcessRef.set(proc);
            if (cancelled.get() && proc != null) {
                destroyProcessSafely(proc);
            }
        }

        void clearProcess(Process proc) {
            activeProcessRef.compareAndSet(proc, null);
        }

        void destroyActiveProcess() {
            Process proc = activeProcessRef.getAndSet(null);
            if (proc != null) {
                destroyProcessSafely(proc);
            }
        }

        void stopHeartbeat() {
            ScheduledFuture<?> sf = heartbeatRef.getAndSet(null);
            if (sf != null) {
                sf.cancel(false);
            }
        }

        private static void destroyProcessSafely(Process proc) {
            try {
                proc.destroy();
                if (proc.isAlive()) {
                    proc.destroyForcibly();
                }
            } catch (RuntimeException ignored) {
            }
        }
    }

    private final ConcurrentHashMap<String, ActiveWorkerHandle> activeByActivity =
            new ConcurrentHashMap<String, ActiveWorkerHandle>();
    private final ConcurrentHashMap<String, WorkerDispatchSpec> dispatchSpecsByTask =
            new ConcurrentHashMap<String, WorkerDispatchSpec>();
    private final ConcurrentHashMap<String, String> lastVerifyFailuresByTask =
            new ConcurrentHashMap<String, String>();
    private final ConcurrentHashMap<String, Integer> heartbeatCountsByExecution =
            new ConcurrentHashMap<String, Integer>();

    private final ScheduledExecutorService heartbeatScheduler;
    private volatile long leaseHeartbeatIntervalMs = DEFAULT_HEARTBEAT_INTERVAL_MS;
    private volatile long leaseRenewalDurationMs = DEFAULT_LEASE_RENEW_MS;

    LocalWorkerRuntimeSupport() {
        this.heartbeatScheduler = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "ai4j-harness-lease-hb");
                t.setDaemon(true);
                return t;
            }
        });
    }

    void shutdown() {
        for (ActiveWorkerHandle handle : activeByActivity.values()) {
            handle.stopHeartbeat();
            handle.destroyActiveProcess();
        }
        activeByActivity.clear();
        heartbeatScheduler.shutdownNow();
    }

    void configureLeaseHeartbeat(long intervalMs, long renewalDurationMs) {
        if (intervalMs > 0L) {
            this.leaseHeartbeatIntervalMs = intervalMs;
        }
        if (renewalDurationMs > 0L) {
            this.leaseRenewalDurationMs = renewalDurationMs;
        }
    }

    int getHeartbeatCount(String executionId) {
        if (executionId == null) {
            return 0;
        }
        Integer count = heartbeatCountsByExecution.get(executionId);
        return count == null ? 0 : count.intValue();
    }

    void rememberDispatchSpec(WorkerDispatchSpec spec) {
        if (spec != null && spec.taskId != null) {
            dispatchSpecsByTask.put(spec.taskId, spec);
        }
    }

    WorkerDispatchSpec getDispatchSpec(String taskId) {
        return taskId == null ? null : dispatchSpecsByTask.get(taskId);
    }

    void recordVerifyFailure(String taskId, String summary) {
        if (taskId != null && summary != null && !summary.trim().isEmpty()) {
            lastVerifyFailuresByTask.put(taskId, summary.trim());
        }
    }

    void clearVerifyFailure(String taskId) {
        if (taskId != null) {
            lastVerifyFailuresByTask.remove(taskId);
        }
    }

    boolean hasActiveWorkerForTask(String taskId) {
        if (taskId == null) {
            return false;
        }
        for (ActiveWorkerHandle h : activeByActivity.values()) {
            if (taskId.equals(h.taskId) && !h.isCancelled()) {
                return true;
            }
        }
        return false;
    }

    ActiveWorkerHandle registerActiveWorker(String activityId,
                                            String taskId,
                                            ExecutionRecord exec,
                                            String runtimeId,
                                            String worktreePath,
                                            String worktreeBranch,
                                            WorktreeBindingStore bindingStore,
                                            final HarnessCommandGateway gateway) {
        String executionId = exec == null ? null : exec.getExecutionId();
        String leaseId = exec == null ? null : exec.getLeaseId();
        long fencingToken = exec == null ? 0L : exec.getFencingToken();
        String workerId = exec == null ? null : exec.getWorkerId();

        final ActiveWorkerHandle handle = new ActiveWorkerHandle(
                activityId, taskId, executionId, leaseId, fencingToken, workerId, runtimeId, worktreePath, worktreeBranch);
        activeByActivity.put(activityId, handle);
        if (bindingStore != null) {
            bindingStore.recordActiveWorker(
                    activityId, taskId, executionId, leaseId, fencingToken, workerId, runtimeId, worktreePath, worktreeBranch);
        }
        startLeaseHeartbeat(handle, gateway);
        return handle;
    }

    void unregisterActiveWorker(ActiveWorkerHandle handle, WorktreeBindingStore bindingStore) {
        if (handle == null) {
            return;
        }
        handle.stopHeartbeat();
        handle.destroyActiveProcess();
        activeByActivity.remove(handle.activityId);
        if (bindingStore != null) {
            bindingStore.clearActiveWorker(handle.activityId);
        }
    }

    ActiveWorkerHandle findActiveHandle(String activityId, String executionId, String taskId) {
        if (activityId != null && activeByActivity.containsKey(activityId)) {
            return activeByActivity.get(activityId);
        }
        for (ActiveWorkerHandle h : activeByActivity.values()) {
            if (executionId != null && executionId.equals(h.executionId)) {
                return h;
            }
            if (taskId != null && taskId.equals(h.taskId)) {
                return h;
            }
        }
        return null;
    }

    private void startLeaseHeartbeat(final ActiveWorkerHandle handle, final HarnessCommandGateway gateway) {
        if (handle == null || gateway == null || handle.executionId == null
                || handle.leaseId == null || handle.workerId == null || handle.fencingToken <= 0L) {
            return;
        }
        long intervalMs = Math.max(50L, leaseHeartbeatIntervalMs);
        final long durationMs = Math.max(intervalMs * 3L, leaseRenewalDurationMs);
        try {
            ScheduledFuture<?> sf = heartbeatScheduler.scheduleWithFixedDelay(new Runnable() {
                @Override
                public void run() {
                    if (handle.isCancelled()) {
                        handle.stopHeartbeat();
                        return;
                    }
                    try {
                        LeaseHeartbeatResult hb = gateway.heartbeatLease(
                                handle.executionId,
                                handle.leaseId,
                                handle.fencingToken,
                                handle.workerId,
                                durationMs
                        );
                        if (hb != null) {
                            int count = handle.leaseHeartbeats.incrementAndGet();
                            heartbeatCountsByExecution.put(handle.executionId, Integer.valueOf(count));
                        }
                    } catch (RuntimeException ex) {
                        LOG.log(Level.FINE, "Lease heartbeat stopped for " + handle.executionId + ": " + ex.getMessage());
                        handle.stopHeartbeat();
                    }
                }
            }, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
            handle.heartbeatRef.set(sf);
        } catch (RuntimeException ex) {
            LOG.log(Level.FINE, "Could not schedule lease heartbeat for " + handle.executionId, ex);
        }
    }

    /**
     * Builds a {@link ModelRequestHook} that enforces fast cooperative cancellation (DEF-RT-05)
     * and consumes live pending {@code steer} instructions before every model step (DEF-RT-01).
     */
    ModelRequestHook createSteerAndCancelHook(final HarnessCommandGateway gateway,
                                              final ActiveWorkerHandle handle,
                                              final Map<String, Object> activity,
                                              final Runnable onUpdated) {
        final AtomicInteger stepCounter = new AtomicInteger(0);
        return new ModelRequestHook() {
            @Override
            public AgentPrompt beforeModelRequest(AgentPrompt prompt, AgentContext context) {
                prompt = FleetEdgeRuntimeHooks.beforeModelRequest(prompt, handle);
                if (handle != null && (handle.isCancelled() || Thread.currentThread().isInterrupted())) {
                    throw new WorkerCancelledException("Worker cancelled before model request: " + handle.activityId);
                }
                if (prompt == null || gateway == null || handle == null || handle.executionId == null) {
                    return prompt;
                }
                List<SteerRecord> steers = gateway.consumePendingSteers(handle.executionId, stepCounter.getAndIncrement());
                if (steers == null || steers.isEmpty()) {
                    return prompt;
                }
                StringBuilder steerText = new StringBuilder();
                for (SteerRecord steer : steers) {
                    if (steer != null && steer.getInstructions() != null && !steer.getInstructions().trim().isEmpty()) {
                        if (steerText.length() > 0) {
                            steerText.append("\n");
                        }
                        steerText.append("[HARNESS_STEER]: ").append(steer.getInstructions().trim());
                        handle.steersConsumed.incrementAndGet();
                    }
                }
                if (steerText.length() == 0) {
                    return prompt;
                }
                if (activity != null) {
                    activity.put("steersConsumed", Integer.valueOf(handle.steersConsumed.get()));
                    appendStep(activity, "steer", "harness.steer", "completed", clip(steerText.toString(), 180));
                    if (onUpdated != null) {
                        onUpdated.run();
                    }
                }
                String mergedInstructions = appendText(prompt.getInstructions(), steerText.toString());
                return prompt.toBuilder().instructions(mergedInstructions).build();
            }
        };
    }

    /**
     * Builds a pre-edit lease &amp; fencing-token guard {@link ToolInterceptor} (DEF-RT-09, DEF-RT-05).
     * Blocks mutating tools whenever the worker is cancelled or no longer holds a valid active lease.
     */
    ToolInterceptor createPreEditLeaseGuard(final HarnessCommandGateway gateway,
                                            final ActiveWorkerHandle handle) {
        return new ToolInterceptor() {
            @Override
            public ToolCallDecision beforeToolCall(AgentToolCall call, AgentContext context) {
                ToolCallDecision fleetDecision = FleetEdgeRuntimeHooks.beforeToolCall(call, handle);
                if (fleetDecision != null) {
                    return fleetDecision;
                }
                String toolName = call == null || call.getName() == null
                        ? "" : call.getName().trim().toLowerCase(Locale.ROOT);
                if (handle != null) {
                    handle.observedToolCalls.incrementAndGet();
                }
                if (handle != null && (handle.isCancelled() || Thread.currentThread().isInterrupted())) {
                    return ToolCallDecision.block("HARNESS_CANCELLED: execution " + handle.executionId
                            + " was cancelled before tool `" + toolName + "`.");
                }
                if (READ_ONLY_TOOLS.contains(toolName)) {
                    return ToolCallDecision.allow();
                }
                if (gateway == null || handle == null || handle.executionId == null) {
                    return ToolCallDecision.allow();
                }
                ExecutionRecord exec = gateway.getExecution(handle.executionId);
                if (exec == null || !ExecutionStatus.RUNNING.equals(exec.getStatus())) {
                    return ToolCallDecision.block("HARNESS_LEASE_FENCED: execution `" + handle.executionId
                            + "` is not RUNNING (status=" + (exec == null ? "missing" : exec.getStatus())
                            + "); mutating tool `" + toolName + "` denied.");
                }
                if (handle.leaseId == null || exec.getLeaseId() == null || !handle.leaseId.equals(exec.getLeaseId())) {
                    return ToolCallDecision.block("HARNESS_LEASE_FENCED: missing or mismatched lease for execution `"
                            + handle.executionId + "` before mutating tool `" + toolName + "`.");
                }
                if (handle.fencingToken <= 0L || exec.getFencingToken() != handle.fencingToken) {
                    return ToolCallDecision.block("HARNESS_LEASE_FENCED: missing or stale fencingToken ("
                            + handle.fencingToken + " != " + exec.getFencingToken() + ") before mutating tool `"
                            + toolName + "`.");
                }
                HarnessState state = gateway.getState();
                LeaseRecord lease = (state == null || state.getLeases() == null)
                        ? null : state.getLeases().get(exec.getLeaseId());
                if (lease == null || lease.isExpired(System.currentTimeMillis())) {
                    return ToolCallDecision.block("HARNESS_LEASE_FENCED: lease `" + exec.getLeaseId()
                            + "` is missing, expired, or released before mutating tool `" + toolName + "`.");
                }
                return ToolCallDecision.allow();
            }
        };
    }

    /** Acquires or re-claims an active execution lease, reclaiming expired RUNNING leases first (F2). */
    ExecutionRecord acquireClaimedExecution(HarnessCommandGateway gateway,
                                            HarnessControlPlaneService controlPlane,
                                            String taskId,
                                            TaskRecord task,
                                            String workerId) {
        String execId = task.getLastExecutionId();
        ExecutionRecord exec = execId == null ? null : gateway.getExecution(execId);
        if (exec != null && ExecutionStatus.RUNNING.equals(exec.getStatus())) {
            HarnessState state = gateway.getState();
            LeaseRecord lease = (state == null || state.getLeases() == null || exec.getLeaseId() == null)
                    ? null : state.getLeases().get(exec.getLeaseId());
            if (lease == null || lease.isExpired(System.currentTimeMillis())) {
                gateway.reclaimExpiredLeases(true, 100);
                exec = gateway.getExecution(exec.getExecutionId());
                if (exec != null && ExecutionStatus.RUNNING.equals(exec.getStatus())) {
                    try { gateway.claimExecution(exec.getExecutionId(), workerId, leaseRenewalDurationMs); } catch (RuntimeException ignored) { }
                    exec = gateway.getExecution(exec.getExecutionId());
                }
                if (exec != null && ExecutionStatus.UNKNOWN.equals(exec.getStatus())) {
                    exec = gateway.reconcileExecution(exec.getExecutionId(), ExecutionStatus.READY,
                            "Re-queued expired or abandoned local worker execution for rework", HarnessActor.human("owner"));
                }
            }
        }
        if (exec != null && ExecutionStatus.READY.equals(exec.getStatus())) {
            return gateway.claimExecution(exec.getExecutionId(), workerId, leaseRenewalDurationMs);
        }
        if (exec == null || !ExecutionStatus.RUNNING.equals(exec.getStatus())
                || !"ACTIVE".equals(String.valueOf(task.getStatus()))) {
            ObjectNode startP = CliJson.newObject();
            startP.put("taskId", taskId);
            startP.put("workerId", workerId);
            Map<String, Object> startedRes = controlPlane.startTask(startP);
            @SuppressWarnings("unchecked")
            Map<String, Object> execMap = (Map<String, Object>) startedRes.get("execution");
            String startedId = execMap == null ? task.getLastExecutionId() : String.valueOf(execMap.get("executionId"));
            exec = startedId == null ? null : gateway.getExecution(startedId);
        }
        return exec;
    }

    /** Releases the execution lease back to READY on non-submitting worker exits (F2). */
    void releaseLeaseOnNonSubmitExit(HarnessCommandGateway gateway, ActiveWorkerHandle handle) {
        if (gateway == null || handle == null || handle.isCancelled() || handle.executionId == null || handle.leaseId == null) {
            return;
        }
        try {
            ExecutionRecord exec = gateway.getExecution(handle.executionId);
            if (exec != null && ExecutionStatus.RUNNING.equals(exec.getStatus())
                    && handle.leaseId.equals(exec.getLeaseId())
                    && handle.fencingToken == exec.getFencingToken()) {
                gateway.releaseExecution(handle.executionId, handle.leaseId, handle.fencingToken, handle.workerId);
            }
        } catch (RuntimeException ex) {
            LOG.log(Level.WARNING, "Failed to release lease on non-submit exit for " + handle.executionId + ": " + ex.getMessage(), ex);
        }
    }

    /** Persists FAILED + slice usage when an owned worker crashes without clobbering fenced/superseded leases (F2). */
    void failExecutionOnCrash(HarnessCommandGateway gateway, String taskId, ActiveWorkerHandle handle,
                              long elapsedMs, String errorSummary, HarnessActor workerActor) {
        HarnessSliceUsage usage = buildSliceUsage(handle == null ? null : handle.lastResultRef.get(),
                handle == null ? 0 : handle.observedToolCalls.get(), elapsedMs, true, errorSummary);
        if (gateway != null && handle != null && !handle.isCancelled() && handle.executionId != null && handle.leaseId != null) {
            try {
                ExecutionRecord exec = gateway.getExecution(handle.executionId);
                if (exec != null && ExecutionStatus.RUNNING.equals(exec.getStatus())
                        && handle.leaseId.equals(exec.getLeaseId())
                        && handle.fencingToken == exec.getFencingToken()) {
                    gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                            .executionId(handle.executionId)
                            .leaseId(handle.leaseId)
                            .fencingToken(handle.fencingToken)
                            .status(ExecutionStatus.FAILED)
                            .error(errorSummary)
                            .sliceUsage(usage)
                            .build());
                    return;
                }
            } catch (RuntimeException ex) {
                LOG.log(Level.WARNING, "Failed to persist FAILED outcome for " + handle.executionId + ": " + ex.getMessage(), ex);
            }
        }
        reportWorkerSliceUsage(gateway, taskId, handle == null ? null : handle.executionId,
                handle == null ? null : handle.lastResultRef.get(),
                handle == null ? 0 : handle.observedToolCalls.get(), elapsedMs, true, errorSummary, workerActor);
    }

    private static HarnessSliceUsage buildSliceUsage(CodingAgentResult result, int observedToolCalls,
                                                     long elapsedMs, boolean failed, String errorSummary) {
        long tokens = 0L;
        double costUsd = 0.0d;
        int resultToolCalls = 0;
        if (result != null) {
            if (result.getTotalTokens() != null && result.getTotalTokens().longValue() > 0L) {
                tokens = result.getTotalTokens().longValue();
            } else {
                long inTok = result.getInputTokens() == null ? 0L : Math.max(0L, result.getInputTokens().longValue());
                long outTok = result.getOutputTokens() == null ? 0L : Math.max(0L, result.getOutputTokens().longValue());
                tokens = inTok + outTok;
            }
            if (result.getTotalCost() != null && result.getTotalCost().doubleValue() > 0.0d) {
                costUsd = result.getTotalCost().doubleValue();
            }
            if (result.getToolCalls() != null) {
                resultToolCalls = result.getToolCalls().size();
            }
        }
        return HarnessSliceUsage.builder()
                .tokens(tokens).costUsd(costUsd).toolCalls(Math.max(observedToolCalls, resultToolCalls))
                .wallTimeMs(Math.max(1L, elapsedMs)).failed(failed).errorSummary(errorSummary).build();
    }

    HarnessBudgetReportResult reportWorkerSliceUsage(HarnessCommandGateway gateway, String taskId, String executionId,
                                                     CodingAgentResult result, int observedToolCalls, long elapsedMs,
                                                     boolean failed, String errorSummary, HarnessActor workerActor) {
        if (gateway == null || taskId == null || taskId.trim().isEmpty()) {
            return null;
        }
        HarnessSliceUsage usage = buildSliceUsage(result, observedToolCalls, elapsedMs, failed, errorSummary);
        try {
            return gateway.reportSliceUsage(taskId, executionId, usage, workerActor);
        } catch (RuntimeException ex) {
            LOG.log(Level.WARNING, "Failed to report slice usage for task " + taskId + ": " + ex.getMessage(), ex);
            return null;
        }
    }

    /**
     * Builds an enriched Worker prompt incorporating active in-effect Decisions (including rejected
     * {@code whyNot} red lines), verified Facts (recording both into {@code ReadSet} for DEF-RT-03),
     * resolved human Escalation rulings, prior Review blocking findings, and prior verifyCommand
     * failure output (DEF-OPS-03, DEF-RT-04, DEF-RT-06).
     */
    String buildWorkerPrompt(HarnessCommandGateway gateway,
                             String scopeKey,
                             TaskRecord task,
                             String executionId,
                             String instructions,
                             String worktreePath,
                             String worktreeBranch,
                             String verifyCommand,
                             HarnessActor workerActor) {
        return WorkerPromptContextBuilder.buildWorkerPrompt(
                gateway, scopeKey, task, executionId, instructions,
                worktreePath, worktreeBranch, verifyCommand, lastVerifyFailuresByTask, workerActor);
    }

    /**
     * Cancels an active or running local worker, destroys any spawned child process, releases its
     * execution lease, transitions the execution to {@code CANCELLED}, and updates activity state
     * (DEF-RT-05).
     */
    Map<String, Object> cancelWorker(HarnessCommandGateway gateway,
                                     WorktreeBindingStore bindingStore,
                                     ConcurrentHashMap<String, Future<Map<String, Object>>> asyncWorkerFutures,
                                     ConcurrentHashMap<String, Map<String, Object>> asyncWorkerResults,
                                     List<Map<String, Object>> activities,
                                     ObjectNode params,
                                     Runnable onUpdated) {
        String activityId = optStr(params, "activityId");
        String executionId = optStr(params, "executionId");
        String taskId = optStr(params, "taskId");
        String reason = firstNonBlank(optStr(params, "reason"), "Cancelled via harness.runtime.cancel");
        boolean cleanupWorktree = params != null && params.has("cleanupWorktree")
                && params.get("cleanupWorktree").asBoolean(false);

        ActiveWorkerHandle handle = findActiveHandle(activityId, executionId, taskId);
        if (handle != null) {
            activityId = handle.activityId;
            if (executionId == null) {
                executionId = handle.executionId;
            }
            if (taskId == null) {
                taskId = handle.taskId;
            }
            handle.markCancelled();
            handle.stopHeartbeat();
            Future<Map<String, Object>> f = handle.futureRef.get();
            if (f == null && activityId != null) {
                f = asyncWorkerFutures.get(activityId);
            }
            if (f != null) {
                f.cancel(true);
            }
            unregisterActiveWorker(handle, bindingStore);
        } else if (activityId != null) {
            Future<Map<String, Object>> f = asyncWorkerFutures.get(activityId);
            if (f != null) {
                f.cancel(true);
            }
        }

        // Transition Harness execution to CANCELLED and release lease cleanly
        boolean executionCancelled = false;
        if (gateway != null && executionId != null) {
            ExecutionRecord exec = gateway.getExecution(executionId);
            if (exec != null && !ExecutionStatus.CANCELLED.equals(exec.getStatus())
                    && !ExecutionStatus.SUCCEEDED.equals(exec.getStatus())) {
                try {
                    if (ExecutionStatus.RUNNING.equals(exec.getStatus()) && exec.getLeaseId() != null) {
                        gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                                .executionId(executionId)
                                .leaseId(exec.getLeaseId())
                                .fencingToken(exec.getFencingToken())
                                .status(ExecutionStatus.CANCELLED)
                                .error(reason)
                                .build());
                        executionCancelled = true;
                    } else {
                        gateway.reconcileExecution(executionId, ExecutionStatus.CANCELLED, reason,
                                HarnessActor.human("owner"));
                        executionCancelled = true;
                    }
                } catch (RuntimeException ex) {
                    try {
                        gateway.reconcileExecution(executionId, ExecutionStatus.CANCELLED, reason,
                                HarnessActor.human("owner"));
                        executionCancelled = true;
                    } catch (RuntimeException fallbackEx) {
                        LOG.log(Level.WARNING, "Failed to cancel execution " + executionId + ": " + fallbackEx.getMessage(), fallbackEx);
                    }
                }
            } else if (exec != null && ExecutionStatus.CANCELLED.equals(exec.getStatus())) {
                executionCancelled = true;
            }
        }

        if (activityId != null) {
            for (Map<String, Object> act : activities) {
                if (activityId.equals(act.get("id"))) {
                    act.put("status", "cancelled");
                    act.put("error", reason);
                    act.put("finishedAt", Long.valueOf(System.currentTimeMillis()));
                    break;
                }
            }
            Map<String, Object> cancelledResult = new LinkedHashMap<String, Object>();
            cancelledResult.put("activityId", activityId);
            if (taskId != null) {
                cancelledResult.put("taskId", taskId);
            }
            if (executionId != null) {
                cancelledResult.put("executionId", executionId);
            }
            cancelledResult.put("status", "cancelled");
            cancelledResult.put("cancelled", Boolean.TRUE);
            cancelledResult.put("reason", reason);
            asyncWorkerResults.put(activityId, cancelledResult);
        }

        Map<String, Object> worktreeCleanup = null;
        if (cleanupWorktree && bindingStore != null && taskId != null) {
            worktreeCleanup = bindingStore.cleanupTaskWorktree(taskId);
        }
        if (onUpdated != null) {
            onUpdated.run();
        }

        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("cancelled", Boolean.valueOf(handle != null || executionCancelled || activityId != null));
        res.put("activeHandleFound", Boolean.valueOf(handle != null));
        res.put("executionCancelled", Boolean.valueOf(executionCancelled));
        if (activityId != null) {
            res.put("activityId", activityId);
        }
        if (executionId != null) {
            res.put("executionId", executionId);
        }
        if (taskId != null) {
            res.put("taskId", taskId);
        }
        res.put("reason", reason);
        if (worktreeCleanup != null) {
            res.put("worktreeCleanup", worktreeCleanup);
        }
        return res;
    }

    @SuppressWarnings("unchecked")
    private static void appendStep(Map<String, Object> activity,
                                   String kind,
                                   String name,
                                   String status,
                                   String summary) {
        if (activity == null) {
            return;
        }
        Object raw = activity.get("steps");
        if (!(raw instanceof List)) {
            return;
        }
        List<Map<String, Object>> steps = (List<Map<String, Object>>) raw;
        Map<String, Object> step = new LinkedHashMap<String, Object>();
        step.put("kind", kind);
        step.put("name", name);
        step.put("status", status);
        step.put("summary", summary);
        step.put("ts", Long.valueOf(System.currentTimeMillis()));
        steps.add(step);
        while (steps.size() > 60) {
            steps.remove(0);
        }
    }

    private static String appendText(String base, String addition) {
        if (base == null || base.trim().isEmpty()) {
            return addition;
        }
        if (addition == null || addition.trim().isEmpty()) {
            return base;
        }
        return base + "\n\n" + addition;
    }

    private static String optStr(ObjectNode params, String key) {
        if (params == null || !params.has(key) || params.get(key).isNull()) {
            return null;
        }
        String s = params.get(key).asText().trim();
        return s.isEmpty() ? null : s;
    }

    private static String firstNonBlank(String a, String b) {
        return (a != null && !a.trim().isEmpty()) ? a.trim() : b;
    }

    private static String clip(String text, int max) {
        if (text == null) {
            return "";
        }
        String clean = text.replace('\r', ' ').replace('\n', ' ').trim();
        return clean.length() <= max ? clean : (clean.substring(0, max) + "...");
    }
}
