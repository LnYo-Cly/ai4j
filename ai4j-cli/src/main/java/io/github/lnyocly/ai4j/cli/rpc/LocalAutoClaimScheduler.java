package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.dispatch.WriteSurfaceConflictDetector;
import io.github.lnyocly.ai4j.harness.fleet.AutoClaimPolicy;
import io.github.lnyocly.ai4j.harness.fleet.AutoClaimWorker;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinRequest;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinResponse;
import io.github.lnyocly.ai4j.harness.fleet.ExecutionClaimRequest;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.FleetTopology;
import io.github.lnyocly.ai4j.harness.fleet.InMemoryFleetTransport;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Local autonomous task-claiming scheduler bridging {@link AutoClaimWorker},
 * {@link InMemoryFleetTransport}, {@link WriteSurfaceConflictDetector}, and
 * {@link RuntimePoolRouter} (DEF-POOL-04).
 */
public final class LocalAutoClaimScheduler {

    private static final Logger LOG = Logger.getLogger(LocalAutoClaimScheduler.class.getName());
    private static final String LOCAL_NODE_ID = "local-autoclaim";
    private static final String LOCAL_WORKER_ID = "local-autoclaim-worker";
    private static final long DEFAULT_POLL_INTERVAL_MS = 5_000L;
    private static final int DEFAULT_MAX_CONCURRENT = 2;
    private static final long DEFAULT_LEASE_DURATION_MS = 30L * 60L * 1000L;

    private final HarnessControlPlaneService controlPlane;
    private final HarnessRuntimeOrchestrator orchestrator;
    private final RuntimePoolRouter poolRouter;
    private final Object tickLock = new Object();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private volatile boolean enabled = false;
    private volatile long pollIntervalMs = DEFAULT_POLL_INTERVAL_MS;
    private volatile int maxConcurrent = DEFAULT_MAX_CONCURRENT;
    private volatile String defaultPoolGroup = "default";
    private volatile String defaultRuntimeType = null;
    private volatile boolean useWorktree = true;

    private ScheduledExecutorService scheduler;
    private ScheduledFuture<?> pollFuture;
    private volatile InMemoryFleetTransport fleetTransport;
    private volatile String nodeCredentialToken;

    private final AtomicLong totalTicks = new AtomicLong(0L);
    private final AtomicLong totalClaimed = new AtomicLong(0L);
    private final AtomicLong skippedConflictCount = new AtomicLong(0L);
    private final AtomicLong skippedBudgetCount = new AtomicLong(0L);
    private volatile long lastTickAtEpochMs = 0L;
    private volatile String lastTickError = null;
    private volatile List<Map<String, Object>> lastConflicts = Collections.emptyList();
    private volatile List<String> lastClaimedTaskIds = Collections.emptyList();

    LocalAutoClaimScheduler(HarnessControlPlaneService controlPlane,
                            HarnessRuntimeOrchestrator orchestrator,
                            RuntimePoolRouter poolRouter) {
        this.controlPlane = controlPlane;
        this.orchestrator = orchestrator;
        this.poolRouter = poolRouter;
    }

    public synchronized Map<String, Object> configure(ObjectNode params) {
        if (closed.get()) {
            return statusSnapshot();
        }
        if (params != null) {
            if (params.has("enabled") && !params.get("enabled").isNull()) {
                this.enabled = params.get("enabled").asBoolean(this.enabled);
            }
            if (params.has("pollIntervalMs") && params.get("pollIntervalMs").isNumber()) {
                this.pollIntervalMs = Math.max(250L, Math.min(300_000L, params.get("pollIntervalMs").asLong(DEFAULT_POLL_INTERVAL_MS)));
            }
            if (params.has("maxConcurrent") && params.get("maxConcurrent").isNumber()) {
                this.maxConcurrent = Math.max(1, Math.min(32, params.get("maxConcurrent").asInt(DEFAULT_MAX_CONCURRENT)));
            }
            if (params.has("defaultPoolGroup") && !params.get("defaultPoolGroup").isNull()) {
                String pg = params.get("defaultPoolGroup").asText("").trim();
                this.defaultPoolGroup = pg.isEmpty() ? "default" : pg;
            }
            if (params.has("defaultRuntimeType")) {
                String rt = params.get("defaultRuntimeType").isNull()
                        ? null : params.get("defaultRuntimeType").asText("").trim();
                this.defaultRuntimeType = (rt == null || rt.isEmpty()) ? null : rt;
            }
            if (params.has("useWorktree") && !params.get("useWorktree").isNull()) {
                this.useWorktree = params.get("useWorktree").asBoolean(true);
            }
        }
        rescheduleLocked();
        return statusSnapshot();
    }

    public void triggerNow() {
        if (!enabled || closed.get()) {
            return;
        }
        ScheduledExecutorService exec;
        synchronized (this) {
            if (!enabled || closed.get()) {
                return;
            }
            exec = ensureSchedulerLocked();
        }
        try {
            exec.execute(new Runnable() {
                @Override
                public void run() {
                    if (enabled && !closed.get()) {
                        tickOnce();
                    }
                }
            });
        } catch (RuntimeException ignored) {
        }
    }

    public Map<String, Object> tickOnce() {
        synchronized (tickLock) {
            long now = System.currentTimeMillis();
            lastTickAtEpochMs = now;
            totalTicks.incrementAndGet();
            lastTickError = null;

            List<String> claimedTaskIds = new ArrayList<String>();
            List<String> claimedExecutionIds = new ArrayList<String>();
            List<Map<String, Object>> tickConflicts = new ArrayList<Map<String, Object>>();
            int tickBudgetSkipped = 0;
            boolean poolExhausted = false;

            if (closed.get() || controlPlane == null || controlPlane.getGateway() == null || orchestrator == null) {
                lastClaimedTaskIds = claimedTaskIds;
                lastConflicts = tickConflicts;
                return buildTickResult(claimedTaskIds, claimedExecutionIds, tickConflicts, 0, false);
            }

            try {
                HarnessCommandGateway gateway = controlPlane.getGateway();
                String scopeKey = controlPlane.getScopeKey();
                HarnessState state = gateway.getState();

                List<TaskRecord> inFlightTasks = new ArrayList<TaskRecord>();
                Set<String> inFlightTaskIds = new LinkedHashSet<String>();
                collectInFlightTasks(state, scopeKey, inFlightTasks, inFlightTaskIds);

                int activeCount = inFlightTaskIds.size();
                int remainingSlots = Math.max(0, maxConcurrent - activeCount);
                if (poolRouter != null) {
                    remainingSlots = Math.min(remainingSlots, poolRouter.getMachineLimiter().remainingSlots());
                }

                List<TaskRecord> candidates = collectRunnableCandidates(gateway, state, scopeKey);
                List<Map<String, Object>> runtimeSnapshot = orchestrator.listRuntimeInstances();

                for (TaskRecord candidate : candidates) {
                    if (candidate == null || candidate.getTaskId() == null) {
                        continue;
                    }
                    String taskId = candidate.getTaskId();
                    if (inFlightTaskIds.contains(taskId)) {
                        continue;
                    }
                    if (candidate.getBudgetUsage() != null && candidate.getBudgetUsage().isCircuitBroken()) {
                        tickBudgetSkipped++;
                        skippedBudgetCount.incrementAndGet();
                        continue;
                    }
                    if (WriteSurfaceConflictDetector.hasWriteSurfaceConflict(candidate, inFlightTasks)) {
                        List<String> overlapping = WriteSurfaceConflictDetector.findOverlappingTaskIds(candidate, inFlightTasks);
                        Map<String, Object> conflictInfo = new LinkedHashMap<String, Object>();
                        conflictInfo.put("taskId", taskId);
                        conflictInfo.put("title", candidate.getTitle());
                        conflictInfo.put("conflictingTaskIds", overlapping);
                        conflictInfo.put("reason", "write_surface_conflict");
                        tickConflicts.add(conflictInfo);
                        skippedConflictCount.incrementAndGet();
                        continue;
                    }
                    if (remainingSlots <= 0) {
                        break;
                    }
                    if (poolRouter != null && !poolRouter.hasRoutableCapacity(
                            defaultPoolGroup, defaultRuntimeType, null, 0, candidate.getRequiredTags(), runtimeSnapshot,
                            orchestrator.getProjectPolicyStore(), orchestrator.getProfileResolver().resolveWorkspaceActiveProfile())) {
                        poolExhausted = true;
                        break;
                    }

                    ExecutionRecord readyExec = ensureReadyExecution(gateway, scopeKey, candidate);
                    if (readyExec == null) {
                        continue;
                    }
                    ExecutionRecord claimed = claimExecutionViaAutoClaim(gateway, scopeKey, candidate, readyExec, inFlightTasks);
                    if (claimed == null) {
                        continue;
                    }
                    TaskRecord refreshedTask = gateway.getTask(claimed.getTaskId());
                    TaskRecord dispatchTask = refreshedTask != null ? refreshedTask : candidate;
                    orchestrator.dispatchAutoClaimedTask(dispatchTask, claimed, defaultPoolGroup, useWorktree);

                    inFlightTasks.add(dispatchTask);
                    inFlightTaskIds.add(dispatchTask.getTaskId());
                    claimedTaskIds.add(dispatchTask.getTaskId());
                    claimedExecutionIds.add(claimed.getExecutionId());
                    totalClaimed.incrementAndGet();
                    remainingSlots--;
                }

                lastClaimedTaskIds = new ArrayList<String>(claimedTaskIds);
                lastConflicts = new ArrayList<Map<String, Object>>(tickConflicts);
                return buildTickResult(claimedTaskIds, claimedExecutionIds, tickConflicts, tickBudgetSkipped, poolExhausted);
            } catch (RuntimeException ex) {
                lastTickError = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                LOG.log(Level.WARNING, "LocalAutoClaimScheduler tick failed: " + lastTickError, ex);
                lastClaimedTaskIds = claimedTaskIds;
                lastConflicts = tickConflicts;
                return buildTickResult(claimedTaskIds, claimedExecutionIds, tickConflicts, tickBudgetSkipped, poolExhausted);
            }
        }
    }

    public Map<String, Object> statusSnapshot() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("enabled", Boolean.valueOf(enabled));
        out.put("pollIntervalMs", Long.valueOf(pollIntervalMs));
        out.put("maxConcurrent", Integer.valueOf(maxConcurrent));
        out.put("defaultPoolGroup", defaultPoolGroup);
        if (defaultRuntimeType != null) {
            out.put("defaultRuntimeType", defaultRuntimeType);
        }
        out.put("useWorktree", Boolean.valueOf(useWorktree));
        out.put("totalTicks", Long.valueOf(totalTicks.get()));
        out.put("totalClaimed", Long.valueOf(totalClaimed.get()));
        out.put("skippedConflictCount", Long.valueOf(skippedConflictCount.get()));
        out.put("skippedBudgetCount", Long.valueOf(skippedBudgetCount.get()));
        out.put("lastTickAtEpochMs", Long.valueOf(lastTickAtEpochMs));
        out.put("lastClaimedTaskIds", new ArrayList<String>(lastClaimedTaskIds));
        out.put("lastConflicts", new ArrayList<Map<String, Object>>(lastConflicts));
        if (lastTickError != null) {
            out.put("lastTickError", lastTickError);
        }
        return out;
    }

    public synchronized void close() {
        closed.set(true);
        enabled = false;
        if (pollFuture != null) {
            pollFuture.cancel(false);
            pollFuture = null;
        }
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    private Map<String, Object> buildTickResult(List<String> claimedTaskIds,
                                                List<String> claimedExecutionIds,
                                                List<Map<String, Object>> tickConflicts,
                                                int tickBudgetSkipped,
                                                boolean poolExhausted) {
        Map<String, Object> res = statusSnapshot();
        res.put("claimedCount", Integer.valueOf(claimedTaskIds.size()));
        res.put("claimedTaskIds", claimedTaskIds);
        res.put("claimedExecutionIds", claimedExecutionIds);
        res.put("tickSkippedConflicts", Integer.valueOf(tickConflicts.size()));
        res.put("conflicts", tickConflicts);
        res.put("tickSkippedBudget", Integer.valueOf(tickBudgetSkipped));
        res.put("poolExhausted", Boolean.valueOf(poolExhausted));
        return res;
    }

    private void rescheduleLocked() {
        if (pollFuture != null) {
            pollFuture.cancel(false);
            pollFuture = null;
        }
        if (!enabled || closed.get()) {
            return;
        }
        ScheduledExecutorService exec = ensureSchedulerLocked();
        pollFuture = exec.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                if (enabled && !closed.get()) {
                    tickOnce();
                }
            }
        }, pollIntervalMs, pollIntervalMs, TimeUnit.MILLISECONDS);
    }

    private ScheduledExecutorService ensureSchedulerLocked() {
        if (scheduler == null || scheduler.isShutdown()) {
            scheduler = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "ai4j-harness-autoclaim");
                    t.setDaemon(true);
                    return t;
                }
            });
        }
        return scheduler;
    }

    private void collectInFlightTasks(HarnessState state,
                                      String scopeKey,
                                      List<TaskRecord> inFlightTasks,
                                      Set<String> inFlightTaskIds) {
        if (state != null && state.getExecutions() != null) {
            for (ExecutionRecord exec : state.getExecutions().values()) {
                if (exec == null || exec.getTaskId() == null) {
                    continue;
                }
                if (exec.getStatus() == ExecutionStatus.RUNNING || exec.getStatus() == ExecutionStatus.WAITING) {
                    TaskRecord task = state.getTasks().get(exec.getTaskId());
                    if (task != null && inFlightTaskIds.add(task.getTaskId())) {
                        inFlightTasks.add(task.copy());
                    }
                }
            }
        }
        if (state != null && state.getTasks() != null && orchestrator != null && orchestrator.getWorkerRuntimeSupport() != null) {
            for (TaskRecord task : state.getTasks().values()) {
                if (task != null && task.getTaskId() != null
                        && orchestrator.getWorkerRuntimeSupport().hasActiveWorkerForTask(task.getTaskId())
                        && inFlightTaskIds.add(task.getTaskId())) {
                    inFlightTasks.add(task.copy());
                }
            }
        }
    }

    private List<TaskRecord> collectRunnableCandidates(HarnessCommandGateway gateway,
                                                       HarnessState state,
                                                       String scopeKey) {
        Map<String, TaskRecord> byId = new LinkedHashMap<String, TaskRecord>();
        List<TaskRecord> runnable = gateway.listRunnableTasks(scopeKey);
        if (runnable != null) {
            for (TaskRecord t : runnable) {
                if (t != null && t.getTaskId() != null) {
                    byId.put(t.getTaskId(), t);
                }
            }
        }
        if (state != null && state.getExecutions() != null && state.getTasks() != null) {
            for (ExecutionRecord exec : state.getExecutions().values()) {
                if (exec != null && exec.getStatus() == ExecutionStatus.READY && exec.getTaskId() != null) {
                    TaskRecord task = state.getTasks().get(exec.getTaskId());
                    if (task != null && (task.getStatus() == TaskStatus.PLANNED || task.getStatus() == TaskStatus.ACTIVE)
                            && !byId.containsKey(task.getTaskId())) {
                        byId.put(task.getTaskId(), task.copy());
                    }
                }
            }
        }
        List<TaskRecord> sorted = new ArrayList<TaskRecord>(byId.values());
        Collections.sort(sorted, new Comparator<TaskRecord>() {
            @Override
            public int compare(TaskRecord a, TaskRecord b) {
                int p = Integer.compare(b.getPriority(), a.getPriority());
                if (p != 0) {
                    return p;
                }
                int c = Long.compare(a.getCreatedAtEpochMs(), b.getCreatedAtEpochMs());
                if (c != 0) {
                    return c;
                }
                return String.valueOf(a.getTaskId()).compareTo(String.valueOf(b.getTaskId()));
            }
        });
        return sorted;
    }

    private ExecutionRecord ensureReadyExecution(HarnessCommandGateway gateway,
                                                 String scopeKey,
                                                 TaskRecord task) {
        HarnessState state = gateway.getState();
        if (state != null && state.getExecutions() != null) {
            for (ExecutionRecord exec : state.getExecutions().values()) {
                if (exec != null && task.getTaskId().equals(exec.getTaskId())
                        && !exec.reviewExecution()
                        && exec.getStatus() == ExecutionStatus.READY) {
                    return exec;
                }
            }
        }
        String agentId = (task.getAssignedAgentId() == null || task.getAssignedAgentId().trim().isEmpty())
                ? "general-governed-agent" : task.getAssignedAgentId().trim();
        String summary = (task.getGoal() != null && !task.getGoal().trim().isEmpty())
                ? task.getGoal().trim() : task.getTitle();
        return gateway.createExecution(HarnessExecutionSpec.builder()
                .scopeKey(task.getScopeKey() != null ? task.getScopeKey() : scopeKey)
                .taskId(task.getTaskId())
                .agentId(agentId)
                .inputSummary(summary)
                .targetNodeId(task.getTargetNodeId())
                .requiredTags(task.getRequiredTags())
                .priority(task.getPriority())
                .build(), HarnessActor.system("local-autoclaim"));
    }

    private ExecutionRecord claimExecutionViaAutoClaim(HarnessCommandGateway gateway,
                                                       String scopeKey,
                                                       TaskRecord targetTask,
                                                       ExecutionRecord readyExec,
                                                       List<TaskRecord> inFlightTasks) {
        FleetCenterService fleetCenter = controlPlane.getFleetCenter();
        if (fleetCenter == null) {
            return gateway.claimExecution(readyExec.getExecutionId(), LOCAL_WORKER_ID, DEFAULT_LEASE_DURATION_MS);
        }
        InMemoryFleetTransport transport = ensureFleetTransport(fleetCenter, scopeKey);
        AutoClaimPolicy policy = AutoClaimPolicy.builder()
                .allowedScopeKeys(scopeKey == null ? Collections.<String>emptyList() : Collections.singletonList(scopeKey))
                .maxConcurrentExecutions(1)
                .batchSize(1)
                .leaseDurationMillis(DEFAULT_LEASE_DURATION_MS)
                .build();
        AutoClaimWorker worker = new AutoClaimWorker(
                LOCAL_NODE_ID, LOCAL_WORKER_ID, nodeCredentialToken, policy, transport);
        List<ExecutionRecord> pulled = worker.pullAndClaimOnce();
        if (pulled != null && !pulled.isEmpty()) {
            ExecutionRecord first = pulled.get(0);
            if (!first.reviewExecution() && targetTask.getTaskId().equals(first.getTaskId())) {
                return first;
            }
            TaskRecord pulledTask = gateway.getTask(first.getTaskId());
            boolean alreadyInFlight = false;
            for (TaskRecord active : inFlightTasks) {
                if (active != null && first.getTaskId().equals(active.getTaskId())) {
                    alreadyInFlight = true;
                    break;
                }
            }
            boolean pulledEligible = !first.reviewExecution()
                    && !alreadyInFlight
                    && pulledTask != null
                    && (pulledTask.getStatus() == TaskStatus.PLANNED || pulledTask.getStatus() == TaskStatus.ACTIVE)
                    && (pulledTask.getBudgetUsage() == null || !pulledTask.getBudgetUsage().isCircuitBroken())
                    && !WriteSurfaceConflictDetector.hasWriteSurfaceConflict(pulledTask, inFlightTasks);
            if (pulledEligible) {
                return first;
            }
            if (first.getLeaseId() != null) {
                try {
                    gateway.releaseExecution(first.getExecutionId(), first.getLeaseId(),
                            first.getFencingToken(), LOCAL_WORKER_ID);
                } catch (RuntimeException ignored) {
                }
            }
        }
        return transport.claimExecution(ExecutionClaimRequest.builder()
                .nodeId(LOCAL_NODE_ID)
                .credentialToken(nodeCredentialToken)
                .executionId(readyExec.getExecutionId())
                .workerId(LOCAL_WORKER_ID)
                .leaseDurationMillis(DEFAULT_LEASE_DURATION_MS)
                .build());
    }

    private InMemoryFleetTransport ensureFleetTransport(FleetCenterService fleetCenter, String scopeKey) {
        if (this.fleetTransport == null) {
            this.fleetTransport = new InMemoryFleetTransport(fleetCenter);
        }
        if (this.nodeCredentialToken == null) {
            EdgeJoinResponse joined = this.fleetTransport.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId(LOCAL_NODE_ID)
                    .displayName("Local Auto-Claim Scheduler")
                    .topology(FleetTopology.LOCAL)
                    .maxConcurrentExecutions(Math.max(64, maxConcurrent * 4))
                    .allowedScopeKeys(scopeKey == null ? Collections.<String>emptyList() : Collections.singletonList(scopeKey))
                    .build());
            this.nodeCredentialToken = joined.getCredentialToken();
        }
        return this.fleetTransport;
    }
}
