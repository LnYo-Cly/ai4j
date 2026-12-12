package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.fleet.RuntimeAccountHealthState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.enabledOf;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.findById;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.firstNonBlank;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.isBuiltin;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.maxConcurrentOf;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.poolGroupOf;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.safeError;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.safeTrim;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.tagsOf;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.tierOf;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.weightOf;

/**
 * Multi-account runtime pool router, concurrency limiter, circuit breaker, and seamless
 * failover engine (DEF-POOL-05, DEF-POOL-06).
 */
public final class RuntimePoolRouter {

    private static final long DEFAULT_BASE_COOLDOWN_MS = 5_000L;
    private static final long DEFAULT_MAX_BACKOFF_MS = 300_000L;
    private static final long DEFAULT_QUOTA_COOLDOWN_MS = 900_000L;
    private static final int DEFAULT_TRANSIENT_THRESHOLD = 3;
    private static final int MAX_RECENT_FAILOVERS = 30;
    private static final double EMA_ALPHA = 0.25d;

    public interface RuntimeEventSink {
        void onFailover(Map<String, Object> event);
        void onPoolExhausted(Map<String, Object> alert);
    }

    public interface RuntimeInvocation<T> {
        T invoke(Map<String, Object> hydratedRuntime) throws Exception;
    }

    public enum FailureKind {
        RATE_LIMITED,
        QUOTA_EXHAUSTED,
        AUTH_EXPIRED,
        TRANSIENT_FAILURE,
        NON_ROUTING_ERROR
    }

    static final class InstanceState {
        final AtomicInteger inFlight = new AtomicInteger(0);
        RuntimeAccountHealthState healthState = RuntimeAccountHealthState.HEALTHY;
        long cooldownUntilEpochMs = 0L;
        int consecutiveFailures = 0;
        long totalRequests = 0L;
        long totalFailures = 0L;
        double emaLatencyMs = 0.0d;
        String lastError = null;
        long lastStateChangeEpochMs = 0L;
        String lastPoolGroup = "default";

        synchronized double errorRate() {
            return totalRequests <= 0L ? 0.0d : (double) totalFailures / (double) totalRequests;
        }
    }

    private final LongSupplier clockMs;
    private final long baseCooldownMs;
    private final long quotaCooldownMs;
    private final int transientFailureThreshold;

    private final ConcurrentHashMap<String, InstanceState> statesById =
            new ConcurrentHashMap<String, InstanceState>();
    private final ConcurrentHashMap<String, Map<String, Object>> activeAlertsByPool =
            new ConcurrentHashMap<String, Map<String, Object>>();
    private final CopyOnWriteArrayList<Map<String, Object>> recentFailovers =
            new CopyOnWriteArrayList<Map<String, Object>>();
    private volatile RuntimeEventSink eventSink;
    private volatile MachineConcurrencyLimiter machineLimiter =
            new MachineConcurrencyLimiter(MachineConcurrencyLimiter.DEFAULT_MAX_CONCURRENT);
    private volatile RuntimeDispatchGuard dispatchGuard = new RuntimeDispatchGuard();

    public RuntimePoolRouter() {
        this(System::currentTimeMillis, DEFAULT_BASE_COOLDOWN_MS, DEFAULT_QUOTA_COOLDOWN_MS, DEFAULT_TRANSIENT_THRESHOLD);
    }

    public RuntimePoolRouter(LongSupplier clockMs, long baseCooldownMs, long quotaCooldownMs, int transientFailureThreshold) {
        this.clockMs = clockMs != null ? clockMs : System::currentTimeMillis;
        this.baseCooldownMs = Math.max(1L, baseCooldownMs);
        this.quotaCooldownMs = Math.max(1L, quotaCooldownMs);
        this.transientFailureThreshold = Math.max(1, transientFailureThreshold);
    }

    public void setMachineLimiter(MachineConcurrencyLimiter limiter) {
        if (limiter != null) {
            this.machineLimiter = limiter;
        }
    }

    public MachineConcurrencyLimiter getMachineLimiter() {
        return machineLimiter;
    }

    public int getMachineMaxConcurrent() {
        return machineLimiter.getMaxConcurrent();
    }

    public void setMachineMaxConcurrent(int maxConcurrent) {
        machineLimiter.setMaxConcurrent(maxConcurrent);
    }

    public boolean hasMachineCapacity() {
        return machineLimiter.hasAvailableSlot();
    }

    public void setEventSink(RuntimeEventSink sink) { this.eventSink = sink; }
    public RuntimeDispatchGuard getDispatchGuard() { return dispatchGuard; }
    public void setDispatchGuard(RuntimeDispatchGuard guard) { if (guard != null) this.dispatchGuard = guard; }
    public long currentTimeMs() { return clockMs.getAsLong(); }

    public int getInFlightCount(String runtimeId) {
        String id = safeTrim(runtimeId);
        InstanceState st = id == null ? null : statesById.get(id);
        return st == null ? 0 : st.inFlight.get();
    }

    public RuntimeDispatchGuard.DispatchDecision evaluateDispatch(RuntimeDispatchGuard.DispatchRequest request,
                                                                  List<Map<String, Object>> rawInstances,
                                                                  ProjectIsolationPolicyStore projectPolicy,
                                                                  String activeWorkspaceProfile) {
        return dispatchGuard.evaluateDispatch(request, rawInstances, this, projectPolicy, activeWorkspaceProfile);
    }

    public <T> T executePinned(String executionId, List<Map<String, Object>> storedInstances,
                               Function<Map<String, Object>, Map<String, Object>> hydrator,
                               RuntimeInvocation<T> invocation) throws Exception {
        RuntimeDispatchGuard.InFlightPin pin = dispatchGuard.getInFlightPin(executionId);
        if (pin == null) throw new IllegalStateException("No in-flight runtime pin found for execution: " + executionId);
        Map<String, Object> runtime = dispatchGuard.resolvePinnedRuntimeMap(pin, storedInstances);
        return invocation.invoke(hydrator == null ? runtime : hydrator.apply(runtime));
    }

    void rankCandidates(List<Map<String, Object>> list, int minTier) { sortRanked(list, minTier); }

    public static FailureKind classifyFailure(Throwable error) {
        return RuntimePoolFailureClassifier.classify(error);
    }

    public List<Map<String, Object>> selectCandidates(String requestedRuntimeId, String poolGroup, String runtimeType,
                                                      int minTier, List<String> requiredTags, Set<String> excludedIds,
                                                      List<Map<String, Object>> rawInstances, boolean allowFailover) {
        return selectCandidates(requestedRuntimeId, poolGroup, runtimeType, null, minTier, requiredTags,
                excludedIds, rawInstances, allowFailover, null, null);
    }

    public List<Map<String, Object>> selectCandidates(String requestedRuntimeId, String poolGroup, String runtimeType,
                                                      String targetModel, int minTier, List<String> requiredTags,
                                                      Set<String> excludedIds, List<Map<String, Object>> rawInstances,
                                                      boolean allowFailover, ProjectIsolationPolicyStore projectPolicy,
                                                      String activeWorkspaceProfile) {
        if (rawInstances == null || rawInstances.isEmpty()) {
            return Collections.emptyList();
        }
        long now = clockMs.getAsLong();
        String reqId = safeTrim(requestedRuntimeId);
        String explicitPool = safeTrim(poolGroup);
        String explicitType = safeTrim(runtimeType);
        String reqModel = safeTrim(targetModel);
        boolean autoSelect = reqId == null || "auto".equalsIgnoreCase(reqId);
        boolean whitelistActive = ProviderProfileRuntimeResolver.hasWorkerWhitelist(rawInstances);
        boolean channelRestricted = projectPolicy != null && projectPolicy.isChannelRestricted();

        if (!autoSelect) {
            Map<String, Object> primary = findById(rawInstances, reqId);
            if (primary == null && (whitelistActive || channelRestricted)) {
                return Collections.emptyList();
            }
            if (primary != null && !isAuthorized(primary, whitelistActive, projectPolicy, activeWorkspaceProfile, false)) {
                return Collections.emptyList();
            }
            List<Map<String, Object>> ordered = new ArrayList<Map<String, Object>>();
            Set<String> addedIds = new LinkedHashSet<String>();
            if (primary != null && matchesModel(primary, reqModel)
                    && isEligible(primary, excludedIds, 0, null, now, true)) {
                ordered.add(primary);
                addedIds.add(reqId);
            }
            if (!allowFailover) {
                return ordered;
            }
            boolean primaryIsBuiltin = primary != null && isBuiltin(primary);
            String targetPool = explicitPool != null ? explicitPool : (primary != null ? poolGroupOf(primary) : "default");
            String targetType = explicitType != null ? explicitType : (primary != null ? safeTrim(primary.get("runtimeType")) : null);
            String failoverModel = firstNonBlank(reqModel, primary != null ? safeTrim(primary.get("model")) : null);

            if (failoverModel != null) {
                List<Map<String, Object>> sameModelBackups = new ArrayList<Map<String, Object>>();
                for (Map<String, Object> cand : rawInstances) {
                    if (cand == null) continue;
                    String cid = safeTrim(cand.get("id"));
                    if (cid == null || cid.equals(reqId) || addedIds.contains(cid) || (!primaryIsBuiltin && isBuiltin(cand))) continue;
                    if (explicitPool != null && !explicitPool.equalsIgnoreCase(poolGroupOf(cand))) continue;
                    if (explicitType != null && !explicitType.equalsIgnoreCase(safeTrim(cand.get("runtimeType")))) continue;
                    if (!failoverModel.equalsIgnoreCase(safeTrim(cand.get("model")))) continue;
                    if (!isAuthorized(cand, whitelistActive, projectPolicy, activeWorkspaceProfile, true)) continue;
                    if (isEligible(cand, excludedIds, minTier, requiredTags, now, true)) {
                        sameModelBackups.add(cand);
                    }
                }
                sortRanked(sameModelBackups, minTier);
                for (Map<String, Object> b : sameModelBackups) {
                    ordered.add(b);
                    addedIds.add(safeTrim(b.get("id")));
                }
            }

            if (reqModel == null) {
                List<Map<String, Object>> samePoolBackups = new ArrayList<Map<String, Object>>();
                int configuredSamePoolPeers = 0;
                for (Map<String, Object> cand : rawInstances) {
                    if (cand == null) continue;
                    String cid = safeTrim(cand.get("id"));
                    if (cid == null || cid.equals(reqId) || (!primaryIsBuiltin && isBuiltin(cand))) continue;
                    if (targetPool.equalsIgnoreCase(poolGroupOf(cand))) {
                        configuredSamePoolPeers++;
                        if (addedIds.contains(cid)) continue;
                        if (explicitType != null && !explicitType.equalsIgnoreCase(safeTrim(cand.get("runtimeType")))) continue;
                        if (!isAuthorized(cand, whitelistActive, projectPolicy, activeWorkspaceProfile, true)) continue;
                        if (isEligible(cand, excludedIds, minTier, requiredTags, now, true)) {
                            samePoolBackups.add(cand);
                        }
                    }
                }
                sortRanked(samePoolBackups, minTier);
                for (Map<String, Object> b : samePoolBackups) {
                    ordered.add(b);
                    addedIds.add(safeTrim(b.get("id")));
                }

                if (!whitelistActive && configuredSamePoolPeers == 0 && explicitPool == null && targetType != null) {
                    List<Map<String, Object>> sameTypeBackups = new ArrayList<Map<String, Object>>();
                    for (Map<String, Object> cand : rawInstances) {
                        if (cand == null) continue;
                        String cid = safeTrim(cand.get("id"));
                        if (cid == null || cid.equals(reqId) || addedIds.contains(cid) || (!primaryIsBuiltin && isBuiltin(cand))) continue;
                        if (!isAuthorized(cand, false, projectPolicy, activeWorkspaceProfile, true)) continue;
                        if (targetType.equalsIgnoreCase(safeTrim(cand.get("runtimeType")))
                                && isEligible(cand, excludedIds, minTier, requiredTags, now, true)) {
                            sameTypeBackups.add(cand);
                        }
                    }
                    sortRanked(sameTypeBackups, minTier);
                    ordered.addAll(sameTypeBackups);
                }
            }
            return ordered;
        }

        List<Map<String, Object>> candidates = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> cand : rawInstances) {
            if (cand == null) continue;
            if (!isAuthorized(cand, whitelistActive, projectPolicy, activeWorkspaceProfile, true)) continue;
            if (explicitPool != null && !explicitPool.equalsIgnoreCase(poolGroupOf(cand))) continue;
            if (explicitType != null && !explicitType.equalsIgnoreCase(safeTrim(cand.get("runtimeType")))) continue;
            if (!matchesModel(cand, reqModel)) continue;
            if (isEligible(cand, excludedIds, minTier, requiredTags, now, true)) {
                candidates.add(cand);
            }
        }
        sortRanked(candidates, minTier);
        return candidates;
    }

    public boolean hasRoutableCapacity(String poolGroup, String runtimeType, int minTier,
                                       List<String> requiredTags, List<Map<String, Object>> rawInstances) {
        return hasRoutableCapacity(poolGroup, runtimeType, null, minTier, requiredTags, rawInstances, null, null);
    }

    public boolean hasRoutableCapacity(String poolGroup, String runtimeType, String targetModel, int minTier,
                                       List<String> requiredTags, List<Map<String, Object>> rawInstances,
                                       ProjectIsolationPolicyStore projectPolicy, String activeWorkspaceProfile) {
        return machineLimiter.hasAvailableSlot()
                && !selectCandidates("auto", poolGroup, runtimeType, targetModel, minTier, requiredTags,
                        null, rawInstances, true, projectPolicy, activeWorkspaceProfile).isEmpty();
    }

    public <T> T executeWithFailover(String requestedRuntimeId, String poolGroup, String runtimeType, int minTier,
                                     String taskId, boolean allowFailover, List<Map<String, Object>> storedInstances,
                                     Function<Map<String, Object>, Map<String, Object>> hydrator,
                                     RuntimeInvocation<T> invocation) throws Exception {
        return executeWithFailover(requestedRuntimeId, poolGroup, runtimeType, minTier, taskId,
                allowFailover, storedInstances, hydrator, invocation, null);
    }

    public <T> T executeWithFailover(String requestedRuntimeId, String poolGroup, String runtimeType, int minTier,
                                     String taskId, boolean allowFailover, List<Map<String, Object>> storedInstances,
                                     Function<Map<String, Object>, Map<String, Object>> hydrator,
                                     RuntimeInvocation<T> invocation,
                                     Consumer<Map<String, Object>> onCandidateSelected) throws Exception {
        return executeWithFailover(requestedRuntimeId, poolGroup, runtimeType, null, minTier, taskId,
                "local:default", allowFailover, storedInstances, null, null,
                hydrator, invocation, onCandidateSelected, null, null);
    }

    public <T> T executeWithFailover(String requestedRuntimeId, String poolGroup, String runtimeType,
                                     String targetModel, int minTier, String taskId, String ledgerKey,
                                     boolean allowFailover, List<Map<String, Object>> storedInstances,
                                     ProjectIsolationPolicyStore projectPolicy, String activeWorkspaceProfile,
                                     Function<Map<String, Object>, Map<String, Object>> hydrator,
                                     RuntimeInvocation<T> invocation,
                                     Consumer<Map<String, Object>> onCandidateSelected,
                                     Runnable onQueued,
                                     Runnable onAcquired) throws Exception {
        if (invocation == null) {
            throw new IllegalArgumentException("RuntimeInvocation must not be null");
        }
        String reqId = safeTrim(requestedRuntimeId);
        boolean whitelistActive = ProviderProfileRuntimeResolver.hasWorkerWhitelist(storedInstances);
        boolean channelRestricted = projectPolicy != null && projectPolicy.isChannelRestricted();
        Map<String, Object> matchedPrimary = (reqId != null && !"auto".equalsIgnoreCase(reqId))
                ? findById(storedInstances, reqId) : null;
        if (reqId != null && !"auto".equalsIgnoreCase(reqId)) {
            if (matchedPrimary == null && (whitelistActive || channelRestricted)) {
                throw new IllegalStateException("Unauthorized worker runtime '" + reqId + "' is not permitted by active Worker whitelist/channel policy");
            }
            if (matchedPrimary != null && isBuiltin(matchedPrimary) && whitelistActive) {
                throw new IllegalStateException("Built-in sdk-default is disabled while Worker (profileName, model) whitelist is active (D22)");
            }
            if (matchedPrimary != null && channelRestricted && !projectPolicy.isRuntimeAllowed(matchedPrimary, activeWorkspaceProfile)) {
                throw new IllegalStateException("Project channel restriction blocks runtime '" + reqId + "' (D23)");
            }
        }
        String effectivePool = firstNonBlank(safeTrim(poolGroup),
                matchedPrimary != null ? poolGroupOf(matchedPrimary) : "default");

        final MachineConcurrencyLimiter.Permit machinePermit;
        try {
            machinePermit = machineLimiter.acquire(ledgerKey, taskId, 0L, onQueued, onAcquired);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Worker interrupted while waiting for machine concurrency slot", ie);
        }

        try {
            Set<String> triedIds = new LinkedHashSet<String>();
            Exception lastException = null;
            FailureKind lastKind = null;
            String previousId = null;

            while (true) {
                List<Map<String, Object>> candidates = selectCandidates(
                        reqId, poolGroup, runtimeType, targetModel, minTier, null, triedIds,
                        storedInstances, allowFailover, projectPolicy, activeWorkspaceProfile);
                Map<String, Object> chosen = null;
                String chosenId = null;
                for (Map<String, Object> cand : candidates) {
                    String cid = safeTrim(cand.get("id"));
                    if (cid == null || triedIds.contains(cid)) continue;
                    if (tryAcquirePermit(cid, maxConcurrentOf(cand))) {
                        chosen = cand;
                        chosenId = cid;
                        break;
                    }
                }
                if (chosen == null) break;

                triedIds.add(chosenId);
                String candidatePool = poolGroupOf(chosen);
                stateFor(chosenId, candidatePool);

                if (previousId != null) {
                    recordFailoverEvent(taskId, effectivePool, previousId, chosenId, lastKind, lastException);
                }
                if (onCandidateSelected != null) {
                    try { onCandidateSelected.accept(chosen); } catch (RuntimeException ignored) { }
                }

                Map<String, Object> hydrated = hydrator == null ? chosen : hydrator.apply(chosen);
                long startedMs = clockMs.getAsLong();
                try {
                    T result = invocation.invoke(hydrated);
                    recordSuccess(chosenId, effectivePool, Math.max(0L, clockMs.getAsLong() - startedMs));
                    return result;
                } catch (Exception ex) {
                    FailureKind kind = classifyFailure(ex);
                    if (kind == FailureKind.NON_ROUTING_ERROR) {
                        recordNonRoutingAttempt(chosenId);
                        throw ex;
                    }
                    recordFailure(chosenId, candidatePool, kind, ex);
                    lastException = ex;
                    lastKind = kind;
                    previousId = chosenId;
                    if (!allowFailover) throw ex;
                } finally {
                    releasePermit(chosenId);
                }
            }

            if (!allowFailover && lastException != null) {
                throw lastException;
            }
            recordPoolExhaustedAlert(effectivePool, taskId, triedIds, storedInstances, lastKind, lastException);
            String detail = lastException != null ? safeError(lastException)
                    : (channelRestricted ? "no runtime accounts permitted by project channel restriction"
                    : (whitelistActive ? "no authorized Worker whitelist accounts available" : "no healthy or available runtime accounts"));
            throw new IllegalStateException("Runtime pool '" + effectivePool + "' exhausted (" + detail + ")", lastException);
        } finally {
            machinePermit.release();
        }
    }

    public boolean tryAcquirePermit(String runtimeId, int maxConcurrent) {
        String id = safeTrim(runtimeId);
        if (id == null) return false;
        int limit = Math.max(1, maxConcurrent);
        InstanceState st = stateFor(id, null);
        while (true) {
            int cur = st.inFlight.get();
            if (cur >= limit) return false;
            if (st.inFlight.compareAndSet(cur, cur + 1)) return true;
        }
    }

    public void releasePermit(String runtimeId) {
        String id = safeTrim(runtimeId);
        if (id == null) return;
        InstanceState st = statesById.get(id);
        if (st == null) return;
        while (true) {
            int cur = st.inFlight.get();
            if (cur <= 0 || st.inFlight.compareAndSet(cur, cur - 1)) return;
        }
    }

    public void resetCircuit(String runtimeId) {
        String id = safeTrim(runtimeId);
        if (id == null) return;
        long now = clockMs.getAsLong();
        InstanceState st = stateFor(id, null);
        String pool;
        synchronized (st) {
            st.healthState = RuntimeAccountHealthState.HEALTHY;
            st.cooldownUntilEpochMs = 0L;
            st.consecutiveFailures = 0;
            st.lastError = null;
            st.lastStateChangeEpochMs = now;
            pool = st.lastPoolGroup;
        }
        clearPoolAlertsForRuntime(id, pool);
    }

    public void removeRuntime(String runtimeId) {
        String id = safeTrim(runtimeId);
        if (id == null) return;
        InstanceState removed = statesById.remove(id);
        clearPoolAlertsForRuntime(id, removed == null ? null : removed.lastPoolGroup);
    }

    public RuntimeAccountHealthState getHealthState(String runtimeId) {
        String id = safeTrim(runtimeId);
        InstanceState st = id == null ? null : statesById.get(id);
        if (st == null) return RuntimeAccountHealthState.HEALTHY;
        synchronized (st) { return st.healthState; }
    }

    public long getCooldownUntilEpochMs(String runtimeId) {
        String id = safeTrim(runtimeId);
        InstanceState st = id == null ? null : statesById.get(id);
        if (st == null) return 0L;
        synchronized (st) { return st.cooldownUntilEpochMs; }
    }

    public Map<String, Object> enrichRuntimeEntry(Map<String, Object> sanitizedEntry) {
        if (sanitizedEntry == null) return Collections.emptyMap();
        String id = firstNonBlank(safeTrim(sanitizedEntry.get("id")), "sdk-default");
        String poolGroup = poolGroupOf(sanitizedEntry);
        boolean enabled = enabledOf(sanitizedEntry);
        sanitizedEntry.put("poolGroup", poolGroup);
        sanitizedEntry.put("maxConcurrent", Integer.valueOf(maxConcurrentOf(sanitizedEntry)));
        sanitizedEntry.put("weight", Integer.valueOf(weightOf(sanitizedEntry)));
        sanitizedEntry.put("tier", Integer.valueOf(tierOf(sanitizedEntry)));
        sanitizedEntry.put("enabled", Boolean.valueOf(enabled));
        if (!(sanitizedEntry.get("tags") instanceof List)) {
            sanitizedEntry.put("tags", tagsOf(sanitizedEntry));
        }

        long now = clockMs.getAsLong();
        InstanceState st = stateFor(id, poolGroup);
        RuntimeAccountHealthState health;
        long cooldownUntil, totalReq, totalFail;
        double ema, errRate;
        int consecFail;
        String lastErr;
        synchronized (st) {
            st.lastPoolGroup = poolGroup;
            health = st.healthState;
            cooldownUntil = st.cooldownUntilEpochMs;
            ema = st.emaLatencyMs;
            errRate = st.errorRate();
            consecFail = st.consecutiveFailures;
            totalReq = st.totalRequests;
            totalFail = st.totalFailures;
            lastErr = st.lastError;
        }
        sanitizedEntry.put("inFlight", Integer.valueOf(st.inFlight.get()));
        sanitizedEntry.put("healthState", health.name());
        sanitizedEntry.put("cooldownUntilEpochMs", Long.valueOf(cooldownUntil));
        sanitizedEntry.put("emaLatencyMs", Double.valueOf(Math.round(ema * 100.0d) / 100.0d));
        sanitizedEntry.put("errorRate", Double.valueOf(Math.round(errRate * 10000.0d) / 10000.0d));
        sanitizedEntry.put("consecutiveFailures", Integer.valueOf(consecFail));
        sanitizedEntry.put("totalRequests", Long.valueOf(totalReq));
        sanitizedEntry.put("totalFailures", Long.valueOf(totalFail));
        sanitizedEntry.put("routable", Boolean.valueOf(enabled && health.isRoutable(now, cooldownUntil)));
        if (lastErr != null) {
            sanitizedEntry.put("lastError", lastErr);
        }
        return sanitizedEntry;
    }

    public Map<String, Object> poolSummarySnapshot(List<Map<String, Object>> sanitizedInstances,
                                                   Map<String, Object> autoClaimSnapshot) {
        long now = clockMs.getAsLong();
        int total = 0, healthy = 0, degraded = 0;
        if (sanitizedInstances != null) {
            for (Map<String, Object> rt : sanitizedInstances) {
                if (rt == null) continue;
                total++;
                String id = safeTrim(rt.get("id"));
                boolean enabled = enabledOf(rt);
                RuntimeAccountHealthState hs = id == null ? RuntimeAccountHealthState.HEALTHY : getHealthState(id);
                long cd = id == null ? 0L : getCooldownUntilEpochMs(id);
                if (enabled && hs.isRoutable(now, cd)) { healthy++; } else { degraded++; }
            }
        }
        List<Map<String, Object>> alerts = activePoolAlertsSnapshot();
        List<String> exhaustedPools = new ArrayList<String>();
        for (Map<String, Object> a : alerts) {
            String p = safeTrim(a.get("poolGroup"));
            if (p != null && !exhaustedPools.contains(p)) exhaustedPools.add(p);
        }
        List<Map<String, Object>> failovers = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> f : recentFailovers) failovers.add(new LinkedHashMap<String, Object>(f));

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("totalAccounts", Integer.valueOf(total));
        out.put("healthyAccounts", Integer.valueOf(healthy));
        out.put("degradedAccounts", Integer.valueOf(degraded));
        out.put("exhaustedPools", exhaustedPools);
        out.put("activeAlerts", alerts);
        out.put("recentFailovers", failovers);
        out.put("autoClaim", autoClaimSnapshot == null
                ? Collections.<String, Object>emptyMap()
                : new LinkedHashMap<String, Object>(autoClaimSnapshot));
        List<Map<String, Object>> whitelistEntries = ProviderProfileRuntimeResolver.buildWhitelistEntries(sanitizedInstances);
        out.put("runtimes", sanitizedInstances == null
                ? Collections.<Map<String, Object>>emptyList()
                : new ArrayList<Map<String, Object>>(sanitizedInstances));
        out.put("whitelistActive", Boolean.valueOf(!whitelistEntries.isEmpty()));
        out.put("whitelistCount", Integer.valueOf(whitelistEntries.size()));
        out.put("whitelistEntries", whitelistEntries);
        out.put("modelFailoverPools", ProviderProfileRuntimeResolver.buildModelFailoverPools(sanitizedInstances));
        out.putAll(machineLimiter.snapshot());
        return out;
    }

    public List<Map<String, Object>> activePoolAlertsSnapshot() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> alert : activeAlertsByPool.values()) {
            out.add(new LinkedHashMap<String, Object>(alert));
        }
        return out;
    }

    private void recordSuccess(String runtimeId, String poolGroup, long latencyMs) {
        long now = clockMs.getAsLong();
        InstanceState st = stateFor(runtimeId, poolGroup);
        synchronized (st) {
            st.healthState = RuntimeAccountHealthState.HEALTHY;
            st.cooldownUntilEpochMs = 0L;
            st.consecutiveFailures = 0;
            st.totalRequests++;
            st.lastError = null;
            st.lastStateChangeEpochMs = now;
            st.emaLatencyMs = st.emaLatencyMs <= 0.0d
                    ? (double) latencyMs : (EMA_ALPHA * (double) latencyMs + (1.0d - EMA_ALPHA) * st.emaLatencyMs);
        }
        clearPoolAlertsForRuntime(runtimeId, poolGroup);
    }

    private void recordNonRoutingAttempt(String runtimeId) {
        InstanceState st = stateFor(runtimeId, null);
        synchronized (st) { st.totalRequests++; }
    }

    private void recordFailure(String runtimeId, String poolGroup, FailureKind kind, Throwable error) {
        long now = clockMs.getAsLong();
        InstanceState st = stateFor(runtimeId, poolGroup);
        String safeMsg = safeError(error);
        synchronized (st) {
            st.totalRequests++;
            st.totalFailures++;
            st.consecutiveFailures++;
            st.lastError = safeMsg;
            st.lastStateChangeEpochMs = now;
            if (poolGroup != null) st.lastPoolGroup = poolGroup;
            if (kind == FailureKind.RATE_LIMITED) {
                long retryAfter = RpcAgentFactory.extractRetryAfterMs(error);
                long expBackoff = baseCooldownMs << Math.min(5, Math.max(0, st.consecutiveFailures - 1));
                long waitMs = Math.min(DEFAULT_MAX_BACKOFF_MS, Math.max(retryAfter, expBackoff));
                st.healthState = RuntimeAccountHealthState.COOLDOWN_429;
                st.cooldownUntilEpochMs = now + Math.max(1L, waitMs);
            } else if (kind == FailureKind.QUOTA_EXHAUSTED) {
                st.healthState = RuntimeAccountHealthState.QUOTA_EXHAUSTED;
                st.cooldownUntilEpochMs = now + quotaCooldownMs;
            } else if (kind == FailureKind.AUTH_EXPIRED) {
                st.healthState = RuntimeAccountHealthState.AUTH_EXPIRED;
                st.cooldownUntilEpochMs = 0L;
            } else if (kind == FailureKind.TRANSIENT_FAILURE && st.consecutiveFailures >= transientFailureThreshold) {
                long waitMs = Math.min(DEFAULT_MAX_BACKOFF_MS,
                        baseCooldownMs << Math.min(5, st.consecutiveFailures - transientFailureThreshold));
                st.healthState = RuntimeAccountHealthState.CIRCUIT_OPEN;
                st.cooldownUntilEpochMs = now + Math.max(1L, waitMs);
            }
        }
    }

    private void recordFailoverEvent(String taskId, String poolGroup, String fromRuntimeId,
                                     String toRuntimeId, FailureKind kind, Throwable error) {
        Map<String, Object> ev = new LinkedHashMap<String, Object>();
        ev.put("timestampEpochMs", Long.valueOf(clockMs.getAsLong()));
        ev.put("taskId", taskId);
        ev.put("poolGroup", poolGroup);
        ev.put("fromRuntimeId", fromRuntimeId);
        ev.put("toRuntimeId", toRuntimeId);
        ev.put("reason", kind == null ? "FAILOVER" : kind.name());
        ev.put("error", safeError(error));
        recentFailovers.add(ev);
        while (recentFailovers.size() > MAX_RECENT_FAILOVERS) recentFailovers.remove(0);
        RuntimeEventSink sink = this.eventSink;
        if (sink != null) {
            try { sink.onFailover(new LinkedHashMap<String, Object>(ev)); } catch (RuntimeException ignored) { }
        }
    }

    private void recordPoolExhaustedAlert(String poolGroup, String taskId, Set<String> triedIds,
                                          List<Map<String, Object>> storedInstances,
                                          FailureKind lastKind, Throwable lastError) {
        Set<String> affected = new LinkedHashSet<String>(triedIds);
        if (storedInstances != null) {
            for (Map<String, Object> inst : storedInstances) {
                if (inst == null) continue;
                String id = safeTrim(inst.get("id"));
                if (id != null && poolGroup.equalsIgnoreCase(poolGroupOf(inst)) && !isBuiltin(inst)) {
                    affected.add(id);
                }
            }
        }
        String reason = lastKind != null
                ? ("All accounts in pool '" + poolGroup + "' unavailable (last=" + lastKind.name() + ": " + safeError(lastError) + ")")
                : ("No healthy or available accounts in pool '" + poolGroup + "'");
        Map<String, Object> alert = new LinkedHashMap<String, Object>();
        alert.put("poolGroup", poolGroup);
        alert.put("reason", reason);
        alert.put("affectedRuntimeIds", new ArrayList<String>(affected));
        alert.put("detectedAtEpochMs", Long.valueOf(clockMs.getAsLong()));
        if (taskId != null) alert.put("taskId", taskId);
        activeAlertsByPool.put(poolGroup, alert);
        RuntimeEventSink sink = this.eventSink;
        if (sink != null) {
            try { sink.onPoolExhausted(new LinkedHashMap<String, Object>(alert)); } catch (RuntimeException ignored) { }
        }
    }

    private void clearPoolAlertsForRuntime(String runtimeId, String poolGroup) {
        if (poolGroup != null) activeAlertsByPool.remove(poolGroup);
        for (Map.Entry<String, Map<String, Object>> entry : activeAlertsByPool.entrySet()) {
            Object affected = entry.getValue().get("affectedRuntimeIds");
            if (affected instanceof List && ((List<?>) affected).contains(runtimeId)) {
                activeAlertsByPool.remove(entry.getKey());
            }
        }
    }

    private static boolean isAuthorized(Map<String, Object> cand,
                                        boolean whitelistActive,
                                        ProjectIsolationPolicyStore projectPolicy,
                                        String activeWorkspaceProfile,
                                        boolean requireWhitelistForSdkAuto) {
        if (cand == null) {
            return false;
        }
        if (whitelistActive && isBuiltin(cand)) {
            return false;
        }
        if (whitelistActive && requireWhitelistForSdkAuto
                && HarnessRuntimeOrchestrator.RUNTIME_SDK.equalsIgnoreCase(safeTrim(cand.get("runtimeType")))
                && !ProviderProfileRuntimeResolver.isWhitelistEntry(cand)) {
            return false;
        }
        if (projectPolicy != null && projectPolicy.isChannelRestricted()
                && !projectPolicy.isRuntimeAllowed(cand, activeWorkspaceProfile)) {
            return false;
        }
        return true;
    }

    private static boolean matchesModel(Map<String, Object> cand, String requiredModel) {
        if (requiredModel == null) {
            return true;
        }
        String candModel = cand == null ? null : safeTrim(cand.get("model"));
        return candModel != null && requiredModel.equalsIgnoreCase(candModel);
    }

    private boolean isEligible(Map<String, Object> cand, Set<String> excludedIds, int minTier,
                               List<String> requiredTags, long now, boolean checkCapacity) {
        String id = safeTrim(cand.get("id"));
        if (id == null || (excludedIds != null && excludedIds.contains(id)) || !enabledOf(cand)) return false;
        if (minTier > 0 && tierOf(cand) < minTier) return false;
        if (requiredTags != null && !requiredTags.isEmpty()) {
            List<String> candTags = tagsOf(cand);
            for (String req : requiredTags) {
                String trimmed = safeTrim(req);
                if (trimmed == null) continue;
                boolean found = false;
                for (String ct : candTags) {
                    if (trimmed.equalsIgnoreCase(ct)) { found = true; break; }
                }
                if (!found) return false;
            }
        }
        InstanceState st = stateFor(id, poolGroupOf(cand));
        RuntimeAccountHealthState health;
        long cooldown;
        synchronized (st) {
            health = st.healthState;
            cooldown = st.cooldownUntilEpochMs;
        }
        return health.isRoutable(now, cooldown) && (!checkCapacity || st.inFlight.get() < maxConcurrentOf(cand));
    }

    private void sortRanked(List<Map<String, Object>> list, final int minTier) {
        Collections.sort(list, new Comparator<Map<String, Object>>() {
            @Override
            public int compare(Map<String, Object> a, Map<String, Object> b) {
                int c = Double.compare(scoreCandidate(b, minTier), scoreCandidate(a, minTier));
                return c != 0 ? c : String.valueOf(a.get("id")).compareTo(String.valueOf(b.get("id")));
            }
        });
    }

    private double scoreCandidate(Map<String, Object> cand, int minTier) {
        String id = safeTrim(cand.get("id"));
        int maxConc = maxConcurrentOf(cand);
        int weight = weightOf(cand);
        int tier = tierOf(cand);
        InstanceState st = stateFor(id, poolGroupOf(cand));
        double remainingRatio = Math.max(0.0d, (double) (maxConc - st.inFlight.get()) / (double) maxConc);
        double errRate, ema;
        synchronized (st) {
            errRate = st.errorRate();
            ema = st.emaLatencyMs;
        }
        double tierBonus = minTier > 0 ? Math.max(0.02d, 0.15d - (tier - minTier) * 0.02d) : (tier * 0.01d);
        return (weight / 100.0d) * remainingRatio - errRate * 0.8d - Math.min(0.4d, ema / 25000.0d) + tierBonus;
    }

    private InstanceState stateFor(String id, String poolGroup) {
        InstanceState st = statesById.get(id);
        if (st == null) {
            InstanceState created = new InstanceState();
            if (poolGroup != null) created.lastPoolGroup = poolGroup;
            InstanceState existing = statesById.putIfAbsent(id, created);
            st = existing != null ? existing : created;
        }
        return st;
    }
}
