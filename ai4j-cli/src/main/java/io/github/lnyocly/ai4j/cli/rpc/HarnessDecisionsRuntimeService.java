package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.decisions.AdvisoryDecisionPointDeclaration;
import io.github.lnyocly.ai4j.harness.decisions.AdvisoryDecisionPointEngine;
import io.github.lnyocly.ai4j.harness.decisions.AdvisoryDecisionPointResult;
import io.github.lnyocly.ai4j.harness.decisions.DecisionPointBinding;
import io.github.lnyocly.ai4j.harness.decisions.DecisionPointTriggerHook;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsCredentialStore;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsProviderRecord;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsProviderRegistryService;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsProviderSpec;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsSettingsRecord;
import io.github.lnyocly.ai4j.harness.decisions.ProposalGateEvaluation;
import io.github.lnyocly.ai4j.harness.decisions.ProposalGateEvaluator;
import io.github.lnyocly.ai4j.harness.decisions.ProposalGateMode;
import io.github.lnyocly.ai4j.harness.decisions.ProposalGatePolicy;
import io.github.lnyocly.ai4j.harness.decisions.ProposalGateRequest;
import io.github.lnyocly.ai4j.service.ISystemOneService;
import io.github.lnyocly.ai4j.systemone.DecisionsVendor;
import io.github.lnyocly.ai4j.systemone.SystemOneProbeResult;
import io.github.lnyocly.ai4j.systemone.SystemOneServiceFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Modular CLI Daemon runtime bridging {@code ai4j-harness}'s Decisions kernel
 * ({@link DecisionsProviderRegistryService}, {@link AdvisoryDecisionPointEngine},
 * {@link ProposalGateEvaluator}) with owner-only local credential storage,
 * redacted overview projection, asynchronous post-settlement advisory execution,
 * and unified provider resolution for {@link ProactiveSentinelBridge}.
 */
final class HarnessDecisionsRuntimeService implements AutoCloseable {

    static final String POINT_POST_SUBMISSION_RISK = "post-submission-risk-audit";
    static final String POINT_POST_COMPLETION_RETRO = "post-completion-retrospective";

    private final HarnessControlPlaneService controlPlane;
    private final DecisionsCredentialStore credentialStore;
    private final DecisionsProviderRegistryService registryService;
    private final AdvisoryDecisionPointEngine advisoryEngine;
    private final ProposalGateEvaluator proposalGateEvaluator;
    private final ExecutorService advisoryExecutor;
    private final List<Runnable> changeListeners = new CopyOnWriteArrayList<Runnable>();
    private final AtomicLong providerConfigVersion = new AtomicLong(0L);
    private final AtomicBoolean closed = new AtomicBoolean(false);

    HarnessDecisionsRuntimeService(HarnessControlPlaneService controlPlane) {
        this(controlPlane,
                new FileDecisionsCredentialStore(
                        FileDecisionsCredentialStore.resolveDefaultCredentialsFile(),
                        controlPlane == null ? null : controlPlane.getScopeKey()),
                new SystemOneServiceFactory());
    }

    HarnessDecisionsRuntimeService(HarnessControlPlaneService controlPlane,
                                   Path credentialsFile,
                                   SystemOneServiceFactory serviceFactory) {
        this(controlPlane,
                new FileDecisionsCredentialStore(
                        credentialsFile,
                        controlPlane == null ? null : controlPlane.getScopeKey()),
                serviceFactory);
    }

    HarnessDecisionsRuntimeService(HarnessControlPlaneService controlPlane,
                                   DecisionsCredentialStore credentialStore,
                                   SystemOneServiceFactory serviceFactory) {
        if (controlPlane == null) {
            throw new IllegalArgumentException("controlPlane is required");
        }
        this.controlPlane = controlPlane;
        this.credentialStore = credentialStore == null ? new FileDecisionsCredentialStore() : credentialStore;
        SystemOneServiceFactory factory = serviceFactory == null ? new SystemOneServiceFactory() : serviceFactory;
        this.registryService = new DecisionsProviderRegistryService(
                controlPlane.getGateway(), factory, this.credentialStore);
        this.advisoryEngine = new AdvisoryDecisionPointEngine(controlPlane.getGateway(), this.registryService);
        this.proposalGateEvaluator = new ProposalGateEvaluator(controlPlane.getGateway(), this.registryService);
        this.advisoryExecutor = Executors.newSingleThreadExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "ai4j-harness-advisory-decisions");
                thread.setDaemon(true);
                return thread;
            }
        });
        HarnessDecisionsPayloads.registerBuiltinAdvisoryPoints(this.advisoryEngine);
    }

    DecisionsProviderRegistryService getRegistryService() {
        return registryService;
    }

    AdvisoryDecisionPointEngine getAdvisoryEngine() {
        return advisoryEngine;
    }

    ProposalGateEvaluator getProposalGateEvaluator() {
        return proposalGateEvaluator;
    }

    DecisionsCredentialStore getCredentialStore() {
        return credentialStore;
    }

    long getMutationSequence() {
        return providerConfigVersion.get();
    }

    void addChangeListener(Runnable listener) {
        if (listener != null) {
            changeListeners.add(listener);
        }
    }

    boolean isAutoPromoteGateEnabled() {
        try {
            DecisionsSettingsRecord settings = registryService.getSettings();
            return settings != null
                    && settings.getProposalGatePolicy() != null
                    && settings.getProposalGatePolicy().getMode() == ProposalGateMode.AUTO_PROMOTE;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    AdvisoryDecisionPointDeclaration registerAdvisoryPoint(AdvisoryDecisionPointDeclaration declaration) {
        return advisoryEngine.registerDeclaration(declaration);
    }

    // ---- Provider & Settings HTTP/RPC Operations ----

    Map<String, Object> listProvidersPayload() {
        DecisionsSettingsRecord settings = registryService.getSettings();
        List<Map<String, Object>> providers =
                HarnessDecisionsPayloads.buildProviderList(registryService.listProviders(), settings);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("defaultProviderId", settings.getDefaultProviderId());
        out.put("providers", providers);
        out.put("vendors", HarnessDecisionsPayloads.buildVendorCatalog());
        return out;
    }

    Map<String, Object> saveProvider(ObjectNode params, HarnessActor actor) {
        if (params == null || !params.isObject()) {
            throw new HarnessValidationException("provider payload is required");
        }
        String requestedId = HarnessSupport.trimToNull(CliJson.getString(params, "providerId"));
        if (requestedId == null) {
            requestedId = HarnessSupport.trimToNull(CliJson.getString(params, "id"));
        }
        DecisionsProviderRecord existing = requestedId == null ? null : registryService.getProvider(requestedId);
        boolean isUpdate = existing != null;

        DecisionsVendor vendor = null;
        String vendorRaw = HarnessSupport.trimToNull(CliJson.getString(params, "vendor"));
        if (vendorRaw != null) {
            try {
                vendor = DecisionsVendor.fromCode(vendorRaw);
            } catch (IllegalArgumentException ex) {
                throw new HarnessValidationException(ex.getMessage());
            }
        } else if (!isUpdate) {
            throw new HarnessValidationException("decisions provider vendor is required");
        }

        String rawApiKey = HarnessDecisionsPayloads.extractWriteOnlyApiKey(params, existing);
        String credentialRef = params.has("credentialRef")
                ? HarnessSupport.trimToNull(CliJson.getString(params, "credentialRef"))
                : null;
        Boolean enabled = params.has("enabled") && !params.get("enabled").isNull()
                ? Boolean.valueOf(params.get("enabled").asBoolean(true))
                : null;

        DecisionsProviderSpec spec = DecisionsProviderSpec.builder()
                .providerId(requestedId)
                .name(params.has("name") ? HarnessSupport.trimToNull(CliJson.getString(params, "name")) : null)
                .vendor(vendor)
                .model(params.has("model") ? HarnessSupport.trimToNull(CliJson.getString(params, "model")) : null)
                .baseUrl(params.has("baseUrl") ? HarnessSupport.trimToNull(CliJson.getString(params, "baseUrl")) : null)
                .requestTimeoutMs(HarnessDecisionsPayloads.parseOptionalInt(params, "requestTimeoutMs"))
                .maxRetries(HarnessDecisionsPayloads.parseOptionalInt(params, "maxRetries"))
                .credentialRef(credentialRef)
                .apiKey(rawApiKey)
                .enabled(enabled)
                .headers(HarnessDecisionsPayloads.parseOptionalHeaders(params))
                .build();

        HarnessActor effectiveActor = actor == null ? HarnessActor.human("owner") : actor;
        DecisionsProviderRecord saved = isUpdate
                ? registryService.updateProvider(requestedId, spec, effectiveActor)
                : registryService.registerProvider(spec, effectiveActor);

        if (params.has("setDefault") && params.get("setDefault").asBoolean(false)) {
            DecisionsSettingsRecord currentSettings = registryService.getSettings();
            currentSettings.setDefaultProviderId(saved.getProviderId());
            registryService.updateSettings(currentSettings, effectiveActor);
        }

        notifyMutations();
        DecisionsSettingsRecord latestSettings = registryService.getSettings();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("created", Boolean.valueOf(!isUpdate));
        out.put("provider", HarnessDecisionsPayloads.safeProviderMap(saved, latestSettings));
        out.put("settings", HarnessDecisionsPayloads.safeSettingsMap(latestSettings));
        return out;
    }

    Map<String, Object> deleteProvider(ObjectNode params, HarnessActor actor) {
        String providerId = HarnessDecisionsPayloads.extractProviderId(params);
        HarnessActor effectiveActor = actor == null ? HarnessActor.human("owner") : actor;
        boolean deleted = registryService.deleteProvider(providerId, effectiveActor);
        if (deleted) {
            notifyMutations();
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("deleted", Boolean.valueOf(deleted));
        out.put("providerId", providerId);
        out.put("settings", HarnessDecisionsPayloads.safeSettingsMap(registryService.getSettings()));
        return out;
    }

    Map<String, Object> probeProvider(ObjectNode params, HarnessActor actor) {
        String providerId = HarnessDecisionsPayloads.extractProviderId(params);
        HarnessActor effectiveActor = actor == null ? HarnessActor.human("owner") : actor;
        SystemOneProbeResult probe = registryService.probeProvider(providerId, effectiveActor);
        controlPlane.notifyExternalStateChanged();

        DecisionsSettingsRecord settings = registryService.getSettings();
        DecisionsProviderRecord refreshed = registryService.getProvider(providerId);
        Map<String, Object> probeMap = new LinkedHashMap<String, Object>();
        probeMap.put("ok", Boolean.valueOf(probe.isOk()));
        probeMap.put("vendor", probe.getVendor() == null ? null : probe.getVendor().getCode());
        probeMap.put("model", probe.getModel());
        probeMap.put("latencyMs", Long.valueOf(probe.getLatencyMs()));
        probeMap.put("statusCode", Integer.valueOf(probe.getStatusCode()));
        probeMap.put("message", probe.getMessage());

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.valueOf(probe.isOk()));
        out.put("providerId", providerId);
        out.put("probe", probeMap);
        out.put("provider", refreshed == null ? null : HarnessDecisionsPayloads.safeProviderMap(refreshed, settings));
        return out;
    }

    Map<String, Object> getSettingsPayload() {
        Map<String, Object> out = HarnessDecisionsPayloads.safeSettingsMap(registryService.getSettings());
        out.put("ok", Boolean.TRUE);
        return out;
    }

    Map<String, Object> updateSettings(ObjectNode params, HarnessActor actor) {
        if (params == null || !params.isObject()) {
            throw new HarnessValidationException("decisions settings payload is required");
        }
        DecisionsSettingsRecord current = registryService.getSettings();
        String defaultProviderId = params.has("defaultProviderId")
                ? HarnessSupport.trimToNull(CliJson.getString(params, "defaultProviderId"))
                : current.getDefaultProviderId();

        List<DecisionPointBinding> enabledPoints = params.has("enabledPoints")
                ? HarnessDecisionsPayloads.parseEnabledPoints(params.get("enabledPoints"), advisoryEngine)
                : current.getEnabledPoints();

        ProposalGatePolicy nextGate =
                HarnessDecisionsPayloads.parseGatePolicyPatch(params, current.getProposalGatePolicy());

        DecisionsSettingsRecord next = DecisionsSettingsRecord.builder()
                .defaultProviderId(defaultProviderId)
                .enabledPoints(enabledPoints)
                .proposalGatePolicy(nextGate)
                .build();
        HarnessActor effectiveActor = actor == null ? HarnessActor.human("owner") : actor;
        DecisionsSettingsRecord saved = registryService.updateSettings(next, effectiveActor);
        notifyMutations();
        Map<String, Object> out = HarnessDecisionsPayloads.safeSettingsMap(saved);
        out.put("ok", Boolean.TRUE);
        return out;
    }

    Map<String, Object> listPointsPayload() {
        DecisionsSettingsRecord settings = registryService.getSettings();
        List<HarnessEventRecord> events = controlPlane.getGateway().eventsSince(0L, 400);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("defaultProviderId", settings.getDefaultProviderId());
        out.put("points", HarnessDecisionsPayloads.buildPointCatalog(settings, advisoryEngine, registryService));
        out.put("recentEvaluations", HarnessDecisionsPayloads.projectRecentDecisionPointEvaluations(events));
        return out;
    }

    // ---- Overview Projection & Post-Settlement Hooks ----

    void enrichOverview(Map<String, Object> overview,
                        HarnessState state,
                        List<HarnessEventRecord> rawEvents) {
        if (overview == null) {
            return;
        }
        DecisionsSettingsRecord settings = state != null && state.getDecisionsSettings() != null
                ? state.getDecisionsSettings().copy()
                : DecisionsSettingsRecord.defaults();
        List<DecisionsProviderRecord> providerRecords = new ArrayList<DecisionsProviderRecord>();
        if (state != null && state.getDecisionsProviders() != null) {
            for (DecisionsProviderRecord record : state.getDecisionsProviders().values()) {
                if (record != null) {
                    providerRecords.add(record.copy());
                }
            }
        }
        enrichOverview(overview, settings, providerRecords, rawEvents);
    }

    void enrichOverview(Map<String, Object> overview,
                        DecisionsSettingsRecord settings,
                        List<DecisionsProviderRecord> providerRecords,
                        List<HarnessEventRecord> rawEvents) {
        if (overview == null) {
            return;
        }
        DecisionsSettingsRecord effectiveSettings = settings == null ? DecisionsSettingsRecord.defaults() : settings;
        List<DecisionsProviderRecord> effectiveProviders = providerRecords == null
                ? new ArrayList<DecisionsProviderRecord>()
                : providerRecords;
        overview.put("decisionsProviders", HarnessDecisionsPayloads.buildProviderList(effectiveProviders, effectiveSettings));
        overview.put("decisionsSettings", HarnessDecisionsPayloads.safeSettingsMap(effectiveSettings));
        overview.put("decisionsPoints",
                HarnessDecisionsPayloads.buildPointCatalog(effectiveSettings, advisoryEngine, registryService));
        overview.put("recentDecisionPointEvaluations",
                HarnessDecisionsPayloads.projectRecentDecisionPointEvaluations(rawEvents));
    }

    void triggerPostSubmissionAsync(final SubmissionRecord submission, final HarnessActor actor) {
        if (submission == null || closed.get()) {
            return;
        }
        final Map<String, Object> snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("taskId", submission.getTaskId());
        snapshot.put("executionId", submission.getExecutionId());
        snapshot.put("submissionId", submission.getSubmissionId());
        snapshot.put("completionClaim", submission.getCompletionClaim());
        snapshot.put("deliverables", submission.getDeliverables());
        snapshot.put("knownGaps", submission.getKnownGaps());
        snapshot.put("residualRisks", submission.getResidualRisks());
        submitAdvisoryTask(DecisionPointTriggerHook.POST_SUBMISSION, submission.getSubmissionId(), snapshot, actor);
    }

    void triggerPostCompletionAsync(final TaskRecord completed,
                                    final String submissionId,
                                    final HarnessActor actor) {
        if (completed == null || closed.get()) {
            return;
        }
        final Map<String, Object> snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("taskId", completed.getTaskId());
        snapshot.put("status", completed.getStatus() == null ? null : completed.getStatus().name());
        snapshot.put("submissionId", submissionId);
        snapshot.put("title", completed.getTitle());
        snapshot.put("goal", completed.getGoal());
        submitAdvisoryTask(DecisionPointTriggerHook.POST_COMPLETION, completed.getTaskId(), snapshot, actor);
    }

    boolean awaitPendingAdvisoryEvaluations(long timeoutMs) {
        if (closed.get()) {
            return true;
        }
        try {
            Future<?> barrier = advisoryExecutor.submit(new Runnable() {
                @Override
                public void run() {
                    // Barrier ensuring all queued post-settlement advisory evaluations have completed.
                }
            });
            barrier.get(Math.max(50L, timeoutMs), TimeUnit.MILLISECONDS);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    // ---- Sentinel Unified Provider Resolution & Proposal Gate ----

    ActiveSentinelProvider resolveActiveSentinelProvider() {
        try {
            DecisionsProviderRecord record = registryService.resolveActiveProvider(null);
            if (record == null || !record.isEnabled()) {
                return null;
            }
            ISystemOneService service = registryService.createService(record);
            if (service == null) {
                return null;
            }
            return new ActiveSentinelProvider(
                    record.getProviderId(),
                    record.getName(),
                    record.getVendor(),
                    record.getModel(),
                    record.getBaseUrl(),
                    record.getCredentialRef(),
                    record.getUpdatedAtEpochMs(),
                    service);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    String currentSentinelProviderFingerprint() {
        try {
            DecisionsProviderRecord record = registryService.resolveActiveProvider(null);
            if (record == null || !record.isEnabled()) {
                return "NONE|" + providerConfigVersion.get();
            }
            return record.getProviderId()
                    + "|" + (record.getVendor() == null ? "" : record.getVendor().getCode())
                    + "|" + nullSafe(record.getModel())
                    + "|" + nullSafe(record.getBaseUrl())
                    + "|" + nullSafe(record.getCredentialRef())
                    + "|" + providerConfigVersion.get();
        } catch (RuntimeException ignored) {
            return "ERROR|" + providerConfigVersion.get();
        }
    }

    ProposalGateEvaluation evaluateProposalGate(ProposalGateRequest request, HarnessActor actor) {
        return proposalGateEvaluator.evaluate(request, actor);
    }

    ProposalGatePolicy currentProposalGatePolicy() {
        DecisionsSettingsRecord settings = registryService.getSettings();
        if (settings == null || settings.getProposalGatePolicy() == null) {
            return ProposalGatePolicy.builder().build();
        }
        return settings.getProposalGatePolicy().normalized();
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            advisoryExecutor.shutdownNow();
        }
    }

    private void submitAdvisoryTask(final DecisionPointTriggerHook hook,
                                    final String entityId,
                                    final Map<String, Object> snapshot,
                                    final HarnessActor actor) {
        if (closed.get()) {
            return;
        }
        try {
            advisoryExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    if (closed.get()) {
                        return;
                    }
                    try {
                        List<AdvisoryDecisionPointResult> results =
                                advisoryEngine.evaluatePostSettlement(hook, entityId, snapshot, actor);
                        if (results != null && !results.isEmpty() && !closed.get()) {
                            controlPlane.notifyExternalStateChanged();
                        }
                    } catch (Throwable ignored) {
                        // Advisory evaluation is strictly non-blocking and must never disrupt settlement.
                    }
                }
            });
        } catch (RuntimeException ignored) {
        }
    }

    private void notifyMutations() {
        providerConfigVersion.incrementAndGet();
        for (Runnable listener : changeListeners) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
            }
        }
        controlPlane.notifyExternalStateChanged();
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }

    static final class ActiveSentinelProvider {
        final String providerId;
        final String name;
        final DecisionsVendor vendor;
        final String model;
        final String baseUrl;
        final String credentialRef;
        final long updatedAtEpochMs;
        final ISystemOneService service;

        ActiveSentinelProvider(String providerId,
                               String name,
                               DecisionsVendor vendor,
                               String model,
                               String baseUrl,
                               String credentialRef,
                               long updatedAtEpochMs,
                               ISystemOneService service) {
            this.providerId = providerId;
            this.name = name;
            this.vendor = vendor;
            this.model = model;
            this.baseUrl = baseUrl;
            this.credentialRef = credentialRef;
            this.updatedAtEpochMs = updatedAtEpochMs;
            this.service = service;
        }
    }
}
