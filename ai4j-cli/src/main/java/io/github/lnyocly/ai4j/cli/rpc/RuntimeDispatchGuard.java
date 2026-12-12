package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.lnyocly.ai4j.cli.rpc.RuntimeDispatchConstraintEvaluator.EffectiveConstraints;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimeDispatchConstraintEvaluator.addUnmet;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimeDispatchConstraintEvaluator.buildWaitingReason;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimeDispatchConstraintEvaluator.constraintMap;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimeDispatchConstraintEvaluator.evaluateCandidate;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimeDispatchConstraintEvaluator.immutableCleanList;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimeDispatchConstraintEvaluator.immutableExactSet;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimeDispatchConstraintEvaluator.immutableLowerSet;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimeDispatchConstraintEvaluator.normalizeIsolation;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimeDispatchConstraintEvaluator.normalizePermission;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimeDispatchConstraintEvaluator.resolveIsolationMode;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimeDispatchConstraintEvaluator.resolvePermissionMode;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimeDispatchConstraintEvaluator.sanitizeRuntimeSummary;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.enabledOf;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.firstNonBlank;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.safeTrim;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.tagsOf;

/**
 * Runtime isolation, non-contamination, in-flight instance pinning, and structured
 * {@code WAITING_RESOURCE} dispatch guard for W05 (T10, D22/D23/D24).
 */
public final class RuntimeDispatchGuard {

    public static final String STATUS_READY = "READY";
    public static final String STATUS_PINNED = "PINNED";
    public static final String STATUS_WAITING_RESOURCE = "WAITING_RESOURCE";
    public static final String CODE_OK = "OK";
    public static final String CODE_WAITING_RESOURCE = "WAITING_RESOURCE";

    public enum DispatchKind {
        DIRECT_EXECUTION,
        TEMP_SUBAGENT,
        SQUAD_MEMBER,
        WORKER
    }

    public static final class AgentModelPolicy {
        private final String agentId;
        private final Set<String> allowedModels;
        private final Set<String> allowedProfiles;
        private final Set<String> allowedRuntimeIds;
        private final String requiredPermissionMode;
        private final String requiredIsolationMode;
        private final List<String> requiredCapabilities;
        private final int minTier;

        private AgentModelPolicy(Builder b) {
            this.agentId = requireText(b.agentId, "agentId");
            this.allowedModels = immutableLowerSet(b.allowedModels);
            this.allowedProfiles = immutableLowerSet(b.allowedProfiles);
            this.allowedRuntimeIds = immutableExactSet(b.allowedRuntimeIds);
            this.requiredPermissionMode = normalizePermission(b.requiredPermissionMode);
            this.requiredIsolationMode = normalizeIsolation(b.requiredIsolationMode);
            this.requiredCapabilities = immutableCleanList(b.requiredCapabilities);
            this.minTier = Math.max(0, b.minTier);
        }

        public static Builder builder(String agentId) { return new Builder(agentId); }
        public String getAgentId() { return agentId; }
        public Set<String> getAllowedModels() { return allowedModels; }
        public Set<String> getAllowedProfiles() { return allowedProfiles; }
        public Set<String> getAllowedRuntimeIds() { return allowedRuntimeIds; }
        public String getRequiredPermissionMode() { return requiredPermissionMode; }
        public String getRequiredIsolationMode() { return requiredIsolationMode; }
        public List<String> getRequiredCapabilities() { return requiredCapabilities; }
        public int getMinTier() { return minTier; }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("agentId", agentId);
            m.put("allowedModels", new ArrayList<String>(allowedModels));
            m.put("allowedProfiles", new ArrayList<String>(allowedProfiles));
            m.put("allowedRuntimeIds", new ArrayList<String>(allowedRuntimeIds));
            if (requiredPermissionMode != null) m.put("requiredPermissionMode", requiredPermissionMode);
            if (requiredIsolationMode != null) m.put("requiredIsolationMode", requiredIsolationMode);
            if (!requiredCapabilities.isEmpty()) m.put("requiredCapabilities", new ArrayList<String>(requiredCapabilities));
            if (minTier > 0) m.put("minTier", Integer.valueOf(minTier));
            return m;
        }

        public static final class Builder {
            private final String agentId;
            private final List<String> allowedModels = new ArrayList<String>();
            private final List<String> allowedProfiles = new ArrayList<String>();
            private final List<String> allowedRuntimeIds = new ArrayList<String>();
            private String requiredPermissionMode;
            private String requiredIsolationMode;
            private final List<String> requiredCapabilities = new ArrayList<String>();
            private int minTier;

            private Builder(String agentId) { this.agentId = agentId; }
            public Builder allowedModels(Collection<String> v) { if (v != null) this.allowedModels.addAll(v); return this; }
            public Builder allowedProfiles(Collection<String> v) { if (v != null) this.allowedProfiles.addAll(v); return this; }
            public Builder allowedRuntimeIds(Collection<String> v) { if (v != null) this.allowedRuntimeIds.addAll(v); return this; }
            public Builder requiredPermissionMode(String v) { this.requiredPermissionMode = v; return this; }
            public Builder requiredIsolationMode(String v) { this.requiredIsolationMode = v; return this; }
            public Builder requiredCapabilities(Collection<String> v) { if (v != null) this.requiredCapabilities.addAll(v); return this; }
            public Builder minTier(int v) { this.minTier = v; return this; }
            public AgentModelPolicy build() { return new AgentModelPolicy(this); }
        }
    }

    public static final class InFlightPin {
        private final String executionId;
        private final String taskId;
        private final String runtimeInstanceId;
        private final String model;
        private final String providerId;
        private final String profileName;
        private final String runtimeType;
        private final DispatchKind dispatchKind;
        private final long pinnedAtEpochMs;

        public InFlightPin(String executionId, String taskId, String runtimeInstanceId, String model,
                           String providerId, String profileName, String runtimeType,
                           DispatchKind dispatchKind, long pinnedAtEpochMs) {
            this.executionId = executionId;
            this.taskId = taskId;
            this.runtimeInstanceId = runtimeInstanceId;
            this.model = model;
            this.providerId = providerId;
            this.profileName = profileName;
            this.runtimeType = runtimeType;
            this.dispatchKind = dispatchKind == null ? DispatchKind.WORKER : dispatchKind;
            this.pinnedAtEpochMs = pinnedAtEpochMs;
        }

        public String getExecutionId() { return executionId; }
        public String getTaskId() { return taskId; }
        public String getRuntimeInstanceId() { return runtimeInstanceId; }
        public String getModel() { return model; }
        public String getProviderId() { return providerId; }
        public String getProfileName() { return profileName; }
        public String getRuntimeType() { return runtimeType; }
        public DispatchKind getDispatchKind() { return dispatchKind; }
        public long getPinnedAtEpochMs() { return pinnedAtEpochMs; }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("executionId", executionId);
            if (taskId != null) m.put("taskId", taskId);
            m.put("runtimeInstanceId", runtimeInstanceId);
            if (model != null) m.put("model", model);
            if (providerId != null) m.put("providerId", providerId);
            if (profileName != null) m.put("profileName", profileName);
            if (runtimeType != null) m.put("runtimeType", runtimeType);
            m.put("dispatchKind", dispatchKind.name());
            m.put("pinnedAtEpochMs", Long.valueOf(pinnedAtEpochMs));
            m.put("locked", Boolean.TRUE);
            return m;
        }
    }

    public static final class DispatchRequest {
        final DispatchKind dispatchKind;
        final String executionId;
        final String taskId;
        final String agentId;
        final String squadId;
        final String memberId;
        final String ledgerKey;
        final String requestedRuntimeId;
        final String poolGroup;
        final String runtimeType;
        final String targetModel;
        final Set<String> allowedModels;
        final Set<String> allowedProfiles;
        final Set<String> allowedRuntimeIds;
        final String requiredPermissionMode;
        final String requiredIsolationMode;
        final List<String> requiredCapabilities;
        final int minTier;
        final boolean allowFailover;
        final boolean enqueueIfUnavailable;

        private DispatchRequest(Builder b) {
            this.dispatchKind = b.dispatchKind == null ? DispatchKind.WORKER : b.dispatchKind;
            this.executionId = safeTrim(b.executionId);
            this.taskId = safeTrim(b.taskId);
            this.agentId = safeTrim(b.agentId);
            this.squadId = safeTrim(b.squadId);
            this.memberId = safeTrim(b.memberId);
            this.ledgerKey = firstNonBlank(safeTrim(b.ledgerKey), "local:default");
            this.requestedRuntimeId = safeTrim(b.requestedRuntimeId);
            this.poolGroup = safeTrim(b.poolGroup);
            this.runtimeType = safeTrim(b.runtimeType);
            this.targetModel = safeTrim(b.targetModel);
            this.allowedModels = immutableLowerSet(b.allowedModels);
            this.allowedProfiles = immutableLowerSet(b.allowedProfiles);
            this.allowedRuntimeIds = immutableExactSet(b.allowedRuntimeIds);
            this.requiredPermissionMode = normalizePermission(b.requiredPermissionMode);
            this.requiredIsolationMode = normalizeIsolation(b.requiredIsolationMode);
            this.requiredCapabilities = immutableCleanList(b.requiredCapabilities);
            this.minTier = Math.max(0, b.minTier);
            this.allowFailover = b.allowFailover;
            this.enqueueIfUnavailable = b.enqueueIfUnavailable;
        }

        public static Builder builder(DispatchKind kind) { return new Builder(kind); }

        public static final class Builder {
            private final DispatchKind dispatchKind;
            private String executionId;
            private String taskId;
            private String agentId;
            private String squadId;
            private String memberId;
            private String ledgerKey;
            private String requestedRuntimeId;
            private String poolGroup;
            private String runtimeType;
            private String targetModel;
            private final List<String> allowedModels = new ArrayList<String>();
            private final List<String> allowedProfiles = new ArrayList<String>();
            private final List<String> allowedRuntimeIds = new ArrayList<String>();
            private String requiredPermissionMode;
            private String requiredIsolationMode;
            private final List<String> requiredCapabilities = new ArrayList<String>();
            private int minTier;
            private boolean allowFailover = true;
            private boolean enqueueIfUnavailable = true;

            private Builder(DispatchKind dispatchKind) { this.dispatchKind = dispatchKind; }
            public Builder executionId(String v) { this.executionId = v; return this; }
            public Builder taskId(String v) { this.taskId = v; return this; }
            public Builder agentId(String v) { this.agentId = v; return this; }
            public Builder squadId(String v) { this.squadId = v; return this; }
            public Builder memberId(String v) { this.memberId = v; return this; }
            public Builder ledgerKey(String v) { this.ledgerKey = v; return this; }
            public Builder requestedRuntimeId(String v) { this.requestedRuntimeId = v; return this; }
            public Builder poolGroup(String v) { this.poolGroup = v; return this; }
            public Builder runtimeType(String v) { this.runtimeType = v; return this; }
            public Builder targetModel(String v) { this.targetModel = v; return this; }
            public Builder allowedModels(Collection<String> v) { if (v != null) this.allowedModels.addAll(v); return this; }
            public Builder allowedProfiles(Collection<String> v) { if (v != null) this.allowedProfiles.addAll(v); return this; }
            public Builder allowedRuntimeIds(Collection<String> v) { if (v != null) this.allowedRuntimeIds.addAll(v); return this; }
            public Builder requiredPermissionMode(String v) { this.requiredPermissionMode = v; return this; }
            public Builder requiredIsolationMode(String v) { this.requiredIsolationMode = v; return this; }
            public Builder requiredCapabilities(Collection<String> v) { if (v != null) this.requiredCapabilities.addAll(v); return this; }
            public Builder minTier(int v) { this.minTier = v; return this; }
            public Builder allowFailover(boolean v) { this.allowFailover = v; return this; }
            public Builder enqueueIfUnavailable(boolean v) { this.enqueueIfUnavailable = v; return this; }
            public DispatchRequest build() { return new DispatchRequest(this); }
        }
    }

    public static final class DispatchDecision {
        private final boolean dispatched;
        private final String status;
        private final String code;
        private final DispatchKind dispatchKind;
        private final String taskId;
        private final String executionId;
        private final String agentId;
        private final String squadId;
        private final String memberId;
        private final Map<String, Object> selectedRuntime;
        private final InFlightPin inFlightPin;
        private final String reason;
        private final List<Map<String, Object>> unmetConstraints;
        private final boolean queued;
        private final String queueId;
        private final int queuePosition;
        private final long queuedAtEpochMs;
        private final List<Map<String, Object>> availableAlternatives;
        private final Map<String, Object> machineSnapshot;

        DispatchDecision(boolean dispatched, String status, String code, DispatchRequest req,
                         Map<String, Object> selectedRuntime, InFlightPin inFlightPin, String reason,
                         List<Map<String, Object>> unmetConstraints, boolean queued, String queueId,
                         int queuePosition, long queuedAtEpochMs,
                         List<Map<String, Object>> availableAlternatives, Map<String, Object> machineSnapshot) {
            this.dispatched = dispatched;
            this.status = status;
            this.code = code;
            this.dispatchKind = req == null ? DispatchKind.WORKER : req.dispatchKind;
            this.taskId = req == null ? null : req.taskId;
            this.executionId = req == null ? null : req.executionId;
            this.agentId = req == null ? null : req.agentId;
            this.squadId = req == null ? null : req.squadId;
            this.memberId = req == null ? null : req.memberId;
            this.selectedRuntime = selectedRuntime == null ? null : new LinkedHashMap<String, Object>(selectedRuntime);
            this.inFlightPin = inFlightPin;
            this.reason = reason;
            this.unmetConstraints = unmetConstraints == null
                    ? Collections.<Map<String, Object>>emptyList()
                    : Collections.unmodifiableList(new ArrayList<Map<String, Object>>(unmetConstraints));
            this.queued = queued;
            this.queueId = queueId;
            this.queuePosition = queuePosition;
            this.queuedAtEpochMs = queuedAtEpochMs;
            this.availableAlternatives = availableAlternatives == null
                    ? Collections.<Map<String, Object>>emptyList()
                    : Collections.unmodifiableList(new ArrayList<Map<String, Object>>(availableAlternatives));
            this.machineSnapshot = machineSnapshot == null
                    ? Collections.<String, Object>emptyMap()
                    : new LinkedHashMap<String, Object>(machineSnapshot);
        }

        public boolean isDispatched() { return dispatched; }
        public boolean isWaitingResource() { return STATUS_WAITING_RESOURCE.equals(status); }
        public boolean isPinned() { return inFlightPin != null; }
        public boolean isQueued() { return queued; }
        public String getStatus() { return status; }
        public String getCode() { return code; }
        public String getReason() { return reason; }
        public Map<String, Object> getSelectedRuntime() { return selectedRuntime == null ? null : new LinkedHashMap<String, Object>(selectedRuntime); }
        public InFlightPin getInFlightPin() { return inFlightPin; }
        public List<Map<String, Object>> getUnmetConstraints() { return unmetConstraints; }
        public String getQueueId() { return queueId; }
        public int getQueuePosition() { return queuePosition; }
        public List<Map<String, Object>> getAvailableAlternatives() { return availableAlternatives; }

        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("status", status);
            out.put("code", code);
            out.put("dispatchKind", dispatchKind.name());
            if (taskId != null) out.put("taskId", taskId);
            if (executionId != null) out.put("executionId", executionId);
            if (agentId != null) out.put("agentId", agentId);
            if (squadId != null) out.put("squadId", squadId);
            if (memberId != null) out.put("memberId", memberId);
            out.put("reason", reason);
            out.put("queued", Boolean.valueOf(queued));
            if (dispatched) {
                String rtId = inFlightPin != null ? inFlightPin.getRuntimeInstanceId()
                        : (selectedRuntime == null ? null : safeTrim(selectedRuntime.get("id")));
                out.put("runtimeInstanceId", rtId);
                if (inFlightPin != null) {
                    out.put("pinned", Boolean.TRUE);
                    out.put("inFlightPin", inFlightPin.toMap());
                    if (inFlightPin.getModel() != null) out.put("model", inFlightPin.getModel());
                    if (inFlightPin.getProfileName() != null) out.put("profileName", inFlightPin.getProfileName());
                    if (inFlightPin.getProviderId() != null) out.put("providerId", inFlightPin.getProviderId());
                } else if (selectedRuntime != null) {
                    out.put("pinned", Boolean.FALSE);
                    if (selectedRuntime.get("model") != null) out.put("model", selectedRuntime.get("model"));
                    if (selectedRuntime.get("profileName") != null) out.put("profileName", selectedRuntime.get("profileName"));
                }
                if (selectedRuntime != null) {
                    out.put("selectedRuntime", sanitizeRuntimeSummary(selectedRuntime, null, Collections.<Map<String, Object>>emptyList()));
                }
            } else {
                out.put("unmetConstraints", unmetConstraints);
                if (queueId != null) out.put("queueId", queueId);
                if (queuePosition > 0) out.put("queuePosition", Integer.valueOf(queuePosition));
                if (queuedAtEpochMs > 0L) out.put("queuedAtEpochMs", Long.valueOf(queuedAtEpochMs));
                out.put("availableAlternatives", availableAlternatives);
            }
            if (machineSnapshot.containsKey("machineMaxConcurrent")) {
                out.put("machineMaxConcurrent", machineSnapshot.get("machineMaxConcurrent"));
                out.put("machineActiveWorkers", machineSnapshot.get("machineActiveWorkers"));
                out.put("machineQueuedWorkers", machineSnapshot.get("machineQueuedWorkers"));
            }
            return out;
        }
    }

    private final ConcurrentHashMap<String, AgentModelPolicy> agentPoliciesById =
            new ConcurrentHashMap<String, AgentModelPolicy>();
    private final ConcurrentHashMap<String, InFlightPin> inFlightPinsByExecutionId =
            new ConcurrentHashMap<String, InFlightPin>();
    private final ConcurrentHashMap<String, DispatchRequest> queuedRequestsById =
            new ConcurrentHashMap<String, DispatchRequest>();
    private final AtomicReference<String> mainChatProfile = new AtomicReference<String>(null);
    private final AtomicReference<String> mainChatModel = new AtomicReference<String>(null);
    private final AtomicInteger mainModelSwitchCount = new AtomicInteger(0);

    // ---- 1. Main Model Switch Isolation ----

    public void registerAgentPolicy(AgentModelPolicy policy) {
        if (policy == null) throw new IllegalArgumentException("AgentModelPolicy must not be null");
        agentPoliciesById.put(policy.getAgentId().toLowerCase(Locale.ROOT), policy);
    }

    public AgentModelPolicy getAgentPolicy(String agentId) {
        String key = safeTrim(agentId);
        return key == null ? null : agentPoliciesById.get(key.toLowerCase(Locale.ROOT));
    }

    public Map<String, AgentModelPolicy> snapshotAgentPolicies() {
        return Collections.unmodifiableMap(new LinkedHashMap<String, AgentModelPolicy>(agentPoliciesById));
    }

    public Map<String, Object> switchMainChatModel(String profileName, String model) {
        String nextProfile = safeTrim(profileName);
        String nextModel = safeTrim(model);
        mainChatProfile.set(nextProfile);
        mainChatModel.set(nextModel);
        int switchCount = mainModelSwitchCount.incrementAndGet();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("mainChatProfile", nextProfile);
        out.put("mainChatModel", nextModel);
        out.put("switchCount", Integer.valueOf(switchCount));
        out.put("workerPoliciesMutated", Boolean.FALSE);
        out.put("inFlightPinsMutated", Boolean.FALSE);
        out.put("activeInFlightPinCount", Integer.valueOf(inFlightPinsByExecutionId.size()));
        return out;
    }

    public String getMainChatProfile() { return mainChatProfile.get(); }
    public String getMainChatModel() { return mainChatModel.get(); }
    public int getMainModelSwitchCount() { return mainModelSwitchCount.get(); }

    public static List<Map<String, Object>> snapshotWorkerWhitelist(List<Map<String, Object>> instances) {
        List<Map<String, Object>> snapshot = new ArrayList<Map<String, Object>>();
        if (instances == null) return snapshot;
        for (Map<String, Object> inst : instances) {
            if (!ProviderProfileRuntimeResolver.isWhitelistEntry(inst)) continue;
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("id", safeTrim(inst.get("id")));
            row.put("profileName", firstNonBlank(safeTrim(inst.get("profileName")), safeTrim(inst.get("providerProfile"))));
            row.put("model", safeTrim(inst.get("model")));
            row.put("enabled", Boolean.valueOf(enabledOf(inst)));
            row.put("permissionMode", resolvePermissionMode(inst));
            row.put("isolationMode", resolveIsolationMode(inst));
            row.put("tags", new ArrayList<String>(tagsOf(inst)));
            snapshot.add(Collections.unmodifiableMap(row));
        }
        return Collections.unmodifiableList(snapshot);
    }

    // ---- 2. In-Flight Instance Pinning ----

    public InFlightPin pinInFlightExecution(ExecutionRecord execution, Map<String, Object> runtime, DispatchKind kind) {
        if (execution == null || safeTrim(execution.getExecutionId()) == null) {
            throw new IllegalArgumentException("ExecutionRecord with executionId is required");
        }
        if (runtime == null || safeTrim(runtime.get("id")) == null) {
            throw new IllegalArgumentException("Runtime entry with id is required");
        }
        return pinInFlightExecution(
                execution.getExecutionId(), execution.getTaskId(), safeTrim(runtime.get("id")),
                firstNonBlank(safeTrim(runtime.get("model")), safeTrim(execution.getTargetModel())),
                safeTrim(runtime.get("providerId")),
                firstNonBlank(safeTrim(runtime.get("profileName")), safeTrim(runtime.get("providerProfile"))),
                firstNonBlank(safeTrim(runtime.get("runtimeType")), HarnessRuntimeOrchestrator.RUNTIME_SDK), kind);
    }

    public InFlightPin pinInFlightExecution(String executionId, String taskId, String runtimeInstanceId,
                                            String model, String providerId, String profileName,
                                            String runtimeType, DispatchKind dispatchKind) {
        String execId = requireText(executionId, "executionId");
        String rtId = requireText(runtimeInstanceId, "runtimeInstanceId");
        String cleanModel = safeTrim(model);
        String cleanProvider = safeTrim(providerId);
        String cleanProfile = safeTrim(profileName);
        String cleanType = firstNonBlank(safeTrim(runtimeType), HarnessRuntimeOrchestrator.RUNTIME_SDK);

        InFlightPin candidate = new InFlightPin(execId, safeTrim(taskId), rtId, cleanModel,
                cleanProvider, cleanProfile, cleanType, dispatchKind, System.currentTimeMillis());
        InFlightPin existing = inFlightPinsByExecutionId.putIfAbsent(execId, candidate);
        if (existing != null) {
            verifyNoDrift(existing, rtId, cleanModel, cleanProfile);
            return existing;
        }
        return candidate;
    }

    InFlightPin pinFromParams(ExecutionRecord execution, ObjectNode params) {
        if (execution == null || params == null) return null;
        String rtId = optStr(params, "runtimeInstanceId");
        if (rtId == null || "auto".equalsIgnoreCase(rtId)) return null;
        DispatchKind kind = DispatchKind.DIRECT_EXECUTION;
        String kindRaw = optStr(params, "dispatchKind");
        if (kindRaw != null) {
            try { kind = DispatchKind.valueOf(kindRaw.trim().toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException ignored) { }
        }
        return pinInFlightExecution(execution.getExecutionId(), execution.getTaskId(), rtId,
                firstNonBlank(optStr(params, "targetModel"), optStr(params, "model")),
                optStr(params, "providerId"),
                firstNonBlank(optStr(params, "profileName"), optStr(params, "providerProfile")),
                firstNonBlank(optStr(params, "runtimeType"), HarnessRuntimeOrchestrator.RUNTIME_SDK), kind);
    }

    public InFlightPin getInFlightPin(String executionId) {
        String execId = safeTrim(executionId);
        return execId == null ? null : inFlightPinsByExecutionId.get(execId);
    }

    public InFlightPin resolveInFlightBinding(ExecutionRecord execution) {
        return execution == null ? null : getInFlightPin(execution.getExecutionId());
    }

    public boolean isExecutionPinned(String executionId) { return getInFlightPin(executionId) != null; }

    public void assertNoInFlightDrift(String executionId, String candidateRuntimeId,
                                      String candidateModel, String candidateProfile) {
        InFlightPin pin = getInFlightPin(executionId);
        if (pin != null) verifyNoDrift(pin, safeTrim(candidateRuntimeId), safeTrim(candidateModel), safeTrim(candidateProfile));
    }

    public InFlightPin releaseInFlightPin(String executionId) {
        String execId = safeTrim(executionId);
        return execId == null ? null : inFlightPinsByExecutionId.remove(execId);
    }

    public Map<String, InFlightPin> activeInFlightPins() {
        return Collections.unmodifiableMap(new LinkedHashMap<String, InFlightPin>(inFlightPinsByExecutionId));
    }

    // ---- 3. Guarded Dispatch Evaluation & Structured WAITING_RESOURCE ----

    public DispatchDecision evaluateDispatch(DispatchRequest request, List<Map<String, Object>> rawInstances,
                                             RuntimePoolRouter poolRouter, ProjectIsolationPolicyStore projectPolicy,
                                             String activeWorkspaceProfile) {
        return evaluateDispatchInternal(request, rawInstances, poolRouter, projectPolicy, activeWorkspaceProfile, null);
    }

    public DispatchDecision tryPromoteQueuedDispatch(String queueId, List<Map<String, Object>> currentInstances,
                                                     RuntimePoolRouter poolRouter, ProjectIsolationPolicyStore projectPolicy,
                                                     String activeWorkspaceProfile) {
        String qid = requireText(queueId, "queueId");
        DispatchRequest queuedReq = queuedRequestsById.get(qid);
        if (queuedReq == null) throw new IllegalArgumentException("Queued dispatch not found: " + qid);
        DispatchDecision decision = evaluateDispatchInternal(
                queuedReq, currentInstances, poolRouter, projectPolicy, activeWorkspaceProfile, qid);
        if (decision.isDispatched()) {
            queuedRequestsById.remove(qid);
            if (poolRouter != null && poolRouter.getMachineLimiter() != null) {
                poolRouter.getMachineLimiter().removeResourceWait(qid);
            }
        }
        return decision;
    }

    private DispatchDecision evaluateDispatchInternal(DispatchRequest request, List<Map<String, Object>> rawInstances,
                                                      RuntimePoolRouter poolRouter, ProjectIsolationPolicyStore projectPolicy,
                                                      String activeWorkspaceProfile, String existingQueueId) {
        if (request == null) throw new IllegalArgumentException("DispatchRequest must not be null");
        RuntimePoolRouter router = poolRouter != null ? poolRouter : new RuntimePoolRouter();
        MachineConcurrencyLimiter limiter = router.getMachineLimiter();
        Map<String, Object> machineSnap = limiter == null ? Collections.<String, Object>emptyMap() : limiter.snapshot();

        if (request.executionId != null) {
            InFlightPin existingPin = inFlightPinsByExecutionId.get(request.executionId);
            if (existingPin != null) {
                if (request.requestedRuntimeId != null && !"auto".equalsIgnoreCase(request.requestedRuntimeId)) {
                    verifyNoDrift(existingPin, request.requestedRuntimeId, request.targetModel, null);
                } else if (request.targetModel != null) {
                    verifyNoDrift(existingPin, existingPin.getRuntimeInstanceId(), request.targetModel, null);
                }
                return new DispatchDecision(true, STATUS_PINNED, CODE_OK, request,
                        resolvePinnedRuntimeMap(existingPin, rawInstances), existingPin,
                        "In-flight execution remains locked to pinned runtime '" + existingPin.getRuntimeInstanceId() + "'.",
                        Collections.<Map<String, Object>>emptyList(), false, null, 0, 0L,
                        Collections.<Map<String, Object>>emptyList(), machineSnap);
            }
        }

        EffectiveConstraints effective = EffectiveConstraints.merge(request, resolveEffectivePolicy(request));
        List<Map<String, Object>> instances = rawInstances == null
                ? Collections.<Map<String, Object>>emptyList() : rawInstances;
        boolean whitelistActive = ProviderProfileRuntimeResolver.hasWorkerWhitelist(instances);
        boolean channelRestricted = projectPolicy != null && projectPolicy.isChannelRestricted();
        long now = router.currentTimeMs();

        List<Map<String, Object>> eligible = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> alternatives = new ArrayList<Map<String, Object>>();
        Map<String, Map<String, Object>> aggregatedUnmet = new LinkedHashMap<String, Map<String, Object>>();

        if (effective.policyConflict) {
            addUnmet(aggregatedUnmet, "POLICY_CONFLICT", "policy", effective.policyConflictDetail, effective.policyConflictDetail);
        }
        if (instances.isEmpty()) {
            addUnmet(aggregatedUnmet, "NO_RUNTIME_INSTANCES", "pool", "at least 1 ready runtime",
                    "No runtime instances are registered in the pool.");
        } else if (!effective.policyConflict) {
            for (Map<String, Object> cand : instances) {
                if (cand == null) continue;
                List<Map<String, Object>> mismatches = evaluateCandidate(cand, request, effective,
                        whitelistActive, channelRestricted, projectPolicy, activeWorkspaceProfile, router, now);
                if (mismatches.isEmpty()) {
                    eligible.add(cand);
                } else {
                    for (Map<String, Object> mm : mismatches) {
                        String key = String.valueOf(mm.get("code")) + "::" + String.valueOf(mm.get("required"));
                        if (!aggregatedUnmet.containsKey(key)) aggregatedUnmet.put(key, mm);
                    }
                    alternatives.add(sanitizeRuntimeSummary(cand, router, mismatches));
                }
            }
        }

        if (limiter != null && !limiter.hasAvailableSlot()) {
            addUnmet(aggregatedUnmet, "MACHINE_CONCURRENCY_FULL", "concurrency",
                    "machineMaxConcurrent=" + limiter.getMaxConcurrent(),
                    "Global machine concurrency slots are saturated ("
                            + limiter.getActiveCount() + "/" + limiter.getMaxConcurrent() + " active).");
            for (Map<String, Object> cand : eligible) {
                alternatives.add(sanitizeRuntimeSummary(cand, router, Collections.singletonList(
                        constraintMap("MACHINE_CONCURRENCY_FULL", "concurrency",
                                "machineMaxConcurrent=" + limiter.getMaxConcurrent(),
                                "Instance matches constraints but machine concurrency is saturated."))));
            }
            eligible.clear();
        }

        if (!eligible.isEmpty()) {
            router.rankCandidates(eligible, effective.minTier);
            Map<String, Object> chosen = selectPreferredEligible(eligible, request.requestedRuntimeId);
            InFlightPin pin = null;
            if (request.executionId != null) {
                pin = pinInFlightExecution(request.executionId, request.taskId, safeTrim(chosen.get("id")),
                        safeTrim(chosen.get("model")), safeTrim(chosen.get("providerId")),
                        firstNonBlank(safeTrim(chosen.get("profileName")), safeTrim(chosen.get("providerProfile"))),
                        firstNonBlank(safeTrim(chosen.get("runtimeType")), HarnessRuntimeOrchestrator.RUNTIME_SDK),
                        request.dispatchKind);
            }
            return new DispatchDecision(true, pin != null ? STATUS_PINNED : STATUS_READY, CODE_OK, request,
                    chosen, pin, "Dispatched to eligible ready runtime '" + safeTrim(chosen.get("id")) + "'.",
                    Collections.<Map<String, Object>>emptyList(), false, null, 0, 0L,
                    Collections.<Map<String, Object>>emptyList(), machineSnap);
        }

        List<Map<String, Object>> unmetList = new ArrayList<Map<String, Object>>(aggregatedUnmet.values());
        if (unmetList.isEmpty()) {
            unmetList.add(constraintMap("NO_ELIGIBLE_RUNTIME", "pool", "ready runtime",
                    "No eligible ready runtime instance satisfied dispatch constraints."));
        }
        String reason = buildWaitingReason(request.dispatchKind, unmetList);
        boolean queued = false;
        String queueId = existingQueueId;
        int queuePosition = 0;
        long queuedAt = 0L;

        if (existingQueueId != null && limiter != null) {
            MachineConcurrencyLimiter.ResourceWaitEntry existingEntry = limiter.findResourceWait(existingQueueId);
            if (existingEntry != null) {
                queued = true;
                queuePosition = existingEntry.getPosition();
                queuedAt = existingEntry.getQueuedAtEpochMs();
            } else {
                queued = false;
                queueId = null;
                queuedRequestsById.remove(existingQueueId);
            }
        } else if (request.enqueueIfUnavailable && limiter != null) {
            MachineConcurrencyLimiter.ResourceWaitEntry entry = limiter.enqueueResourceWait(
                    request.ledgerKey, request.taskId, request.executionId,
                    request.dispatchKind.name(), reason, unmetList);
            queued = true;
            queueId = entry.getQueueId();
            queuePosition = entry.getPosition();
            queuedAt = entry.getQueuedAtEpochMs();
            queuedRequestsById.put(queueId, request);
        }
        return new DispatchDecision(false, STATUS_WAITING_RESOURCE, CODE_WAITING_RESOURCE, request,
                null, null, reason, unmetList, queued, queueId, queuePosition, queuedAt,
                alternatives, limiter == null ? machineSnap : limiter.snapshot());
    }

    private static Map<String, Object> selectPreferredEligible(List<Map<String, Object>> eligible,
                                                               String requestedRuntimeId) {
        if (requestedRuntimeId != null && !"auto".equalsIgnoreCase(requestedRuntimeId)) {
            for (Map<String, Object> cand : eligible) {
                if (requestedRuntimeId.equals(safeTrim(cand.get("id")))) {
                    return cand;
                }
            }
        }
        return eligible.get(0);
    }

    private AgentModelPolicy resolveEffectivePolicy(DispatchRequest req) {
        if (req.memberId != null) {
            AgentModelPolicy memberPol = getAgentPolicy(req.memberId);
            if (memberPol != null) return memberPol;
        }
        return req.agentId == null ? null : getAgentPolicy(req.agentId);
    }

    Map<String, Object> resolvePinnedRuntimeMap(InFlightPin pin, List<Map<String, Object>> rawInstances) {
        if (rawInstances != null) {
            for (Map<String, Object> inst : rawInstances) {
                if (inst != null && pin.getRuntimeInstanceId().equals(safeTrim(inst.get("id")))) {
                    Map<String, Object> locked = new LinkedHashMap<String, Object>(inst);
                    if (pin.getModel() != null) locked.put("model", pin.getModel());
                    if (pin.getProviderId() != null) locked.put("providerId", pin.getProviderId());
                    if (pin.getProfileName() != null) locked.put("profileName", pin.getProfileName());
                    return locked;
                }
            }
        }
        Map<String, Object> fallback = new LinkedHashMap<String, Object>();
        fallback.put("id", pin.getRuntimeInstanceId());
        fallback.put("runtimeType", pin.getRuntimeType());
        if (pin.getModel() != null) fallback.put("model", pin.getModel());
        if (pin.getProviderId() != null) fallback.put("providerId", pin.getProviderId());
        if (pin.getProfileName() != null) fallback.put("profileName", pin.getProfileName());
        return fallback;
    }

    private static void verifyNoDrift(InFlightPin pin, String candidateRuntimeId,
                                      String candidateModel, String candidateProfile) {
        if (candidateRuntimeId != null && !pin.getRuntimeInstanceId().equals(candidateRuntimeId)) {
            throw new IllegalStateException("In-flight execution '" + pin.getExecutionId()
                    + "' is locked to runtime '" + pin.getRuntimeInstanceId()
                    + "' and cannot drift to '" + candidateRuntimeId + "'");
        }
        if (candidateModel != null && pin.getModel() != null && !pin.getModel().equalsIgnoreCase(candidateModel)) {
            throw new IllegalStateException("In-flight execution '" + pin.getExecutionId()
                    + "' is locked to model '" + pin.getModel()
                    + "' and cannot drift to '" + candidateModel + "'");
        }
        if (candidateProfile != null && pin.getProfileName() != null
                && !pin.getProfileName().equalsIgnoreCase(candidateProfile)) {
            throw new IllegalStateException("In-flight execution '" + pin.getExecutionId()
                    + "' is locked to profile '" + pin.getProfileName()
                    + "' and cannot drift to '" + candidateProfile + "'");
        }
    }

    private static String requireText(String value, String field) {
        String t = safeTrim(value);
        if (t == null) throw new IllegalArgumentException("Missing required field: " + field);
        return t;
    }

    private static String optStr(ObjectNode params, String key) {
        if (params == null || !params.has(key) || params.get(key).isNull()) return null;
        return safeTrim(params.get(key).asText());
    }
}
