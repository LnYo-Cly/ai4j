package io.github.lnyocly.ai4j.harness.decisions;

import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessEventJournal;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalAccess;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.service.ISystemOneService;
import io.github.lnyocly.ai4j.systemone.DecisionsVendor;
import io.github.lnyocly.ai4j.systemone.SystemOneProbeResult;
import io.github.lnyocly.ai4j.systemone.SystemOneProviderSpec;
import io.github.lnyocly.ai4j.systemone.SystemOneServiceFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Authoritative registry and settings service for Harness Decisions Providers.
 *
 * <p>Persists redacted {@link DecisionsProviderRecord} metadata and
 * {@link DecisionsSettingsRecord} via {@link HarnessStore} (compatible with both
 * {@code FileHarnessStore} and {@code JdbcHarnessStore}), resolves runtime secrets
 * out-of-band through {@link DecisionsCredentialResolver}, and constructs/probes
 * vendor services through {@link SystemOneServiceFactory}.</p>
 */
public class DecisionsProviderRegistryService {

    public static final String EVENT_PROVIDER_REGISTERED = "decisions.provider.registered";
    public static final String EVENT_PROVIDER_UPDATED = "decisions.provider.updated";
    public static final String EVENT_PROVIDER_TOGGLED = "decisions.provider.toggled";
    public static final String EVENT_PROVIDER_DELETED = "decisions.provider.deleted";
    public static final String EVENT_PROVIDER_PROBED = "decisions.provider.probed";
    public static final String EVENT_SETTINGS_UPDATED = "decisions.settings.updated";

    private final HarnessStore store;
    private final HarnessEventJournal eventJournal;
    private final SystemOneServiceFactory serviceFactory;
    private final DecisionsCredentialResolver credentialResolver;
    private final HarnessActor defaultActor;

    public DecisionsProviderRegistryService(HarnessCommandGateway gateway) {
        this(gateway, new SystemOneServiceFactory(), new InMemoryDecisionsCredentialStore());
    }

    public DecisionsProviderRegistryService(HarnessCommandGateway gateway,
                                            SystemOneServiceFactory serviceFactory,
                                            DecisionsCredentialResolver credentialResolver) {
        this(requireGateway(gateway).incrementalStore(),
                gateway.getEventJournal(),
                serviceFactory,
                credentialResolver,
                gateway.getDefaultActor());
    }

    public DecisionsProviderRegistryService(HarnessStore store,
                                            HarnessEventJournal eventJournal,
                                            SystemOneServiceFactory serviceFactory,
                                            DecisionsCredentialResolver credentialResolver,
                                            HarnessActor defaultActor) {
        if (store == null) {
            throw new IllegalArgumentException("HarnessStore is required");
        }
        this.store = store;
        this.defaultActor = HarnessSupport.normalizeActor(defaultActor, HarnessActor.agent("harness-decisions"));
        this.eventJournal = eventJournal == null
                ? new HarnessEventJournal(this.store, this.defaultActor) : eventJournal;
        this.serviceFactory = serviceFactory == null ? new SystemOneServiceFactory() : serviceFactory;
        this.credentialResolver = credentialResolver == null
                ? new InMemoryDecisionsCredentialStore() : credentialResolver;
    }

    public DecisionsProviderRecord registerProvider(DecisionsProviderSpec spec) {
        return registerProvider(spec, defaultActor);
    }

    public DecisionsProviderRecord registerProvider(final DecisionsProviderSpec spec, final HarnessActor actor) {
        if (spec == null) {
            throw new HarnessValidationException("DecisionsProviderSpec is required");
        }
        if (spec.getVendor() == null) {
            throw new HarnessValidationException("decisions provider vendor is required");
        }
        final String providerId = HarnessSupport.valueOrGenerated(spec.getProviderId(), "dprov_");
        final DecisionsVendor vendor = spec.getVendor();
        final String resolvedBaseUrl = resolveAndValidateBaseUrl(vendor, spec.getBaseUrl());
        final String resolvedModel = resolveModel(vendor, spec.getModel());
        final String name = HarnessSupport.trimToNull(spec.getName()) == null
                ? vendor.getCode() + ":" + resolvedModel : spec.getName().trim();
        final Map<String, String> cleanHeaders = DecisionsSecretSupport.sanitizeHeaders(spec.getHeaders());
        final PreparedCredential preparedCredential = prepareCredential(providerId, spec.getCredentialRef(), spec.getApiKey(), null);
        final long now = HarnessSupport.now();
        final boolean enabled = spec.getEnabled() == null || spec.getEnabled().booleanValue();

        DecisionsProviderRecord saved = HarnessSupport.write(store,
                new HarnessSupport.StateCommand<DecisionsProviderRecord>() {
                    @Override
                    public DecisionsProviderRecord apply(HarnessState state) {
                        if (state.getDecisionsProviders().containsKey(providerId)) {
                            throw new HarnessValidationException("decisions provider already exists: " + providerId);
                        }
                        assertCredentialRefAvailable(state, providerId, preparedCredential.credentialRef);
                        CredentialBinding binding = commitCredential(preparedCredential, null);
                        DecisionsProviderRecord record = DecisionsProviderRecord.builder()
                                .providerId(providerId)
                                .name(name)
                                .vendor(vendor)
                                .model(resolvedModel)
                                .baseUrl(resolvedBaseUrl)
                                .requestTimeoutMs(normalizeTimeout(spec.getRequestTimeoutMs()))
                                .maxRetries(normalizeRetries(spec.getMaxRetries()))
                                .credentialRef(binding.credentialRef)
                                .hasSecret(binding.hasSecret)
                                .apiKeyMasked(binding.apiKeyMasked)
                                .enabled(enabled)
                                .createdAtEpochMs(now)
                                .updatedAtEpochMs(now)
                                .headers(cleanHeaders)
                                .build();
                        state.getDecisionsProviders().put(providerId, record);
                        return record.copy();
                    }
                });

        eventJournal.recordEvent(EVENT_PROVIDER_REGISTERED, providerId, safeProviderAuditMap(saved), actor);
        return saved;
    }

    public DecisionsProviderRecord updateProvider(String providerId, DecisionsProviderSpec patch) {
        return updateProvider(providerId, patch, defaultActor);
    }

    public DecisionsProviderRecord updateProvider(String providerId,
                                                  final DecisionsProviderSpec patch,
                                                  final HarnessActor actor) {
        final String id = HarnessSupport.requireText(providerId, "providerId");
        if (patch == null) {
            throw new HarnessValidationException("DecisionsProviderSpec patch is required");
        }
        final Map<String, String> sanitizedPatchHeaders = patch.getHeaders() != null
                ? DecisionsSecretSupport.sanitizeHeaders(patch.getHeaders()) : null;
        final long now = HarnessSupport.now();

        DecisionsProviderRecord updated = HarnessSupport.write(store,
                new HarnessSupport.StateCommand<DecisionsProviderRecord>() {
                    @Override
                    public DecisionsProviderRecord apply(HarnessState state) {
                        DecisionsProviderRecord current = state.getDecisionsProviders().get(id);
                        if (current == null) {
                            throw new HarnessValidationException("decisions provider not found: " + id);
                        }
                        DecisionsVendor vendor = patch.getVendor() != null ? patch.getVendor() : current.getVendor();
                        String baseUrl = patch.getBaseUrl() != null
                                ? resolveAndValidateBaseUrl(vendor, patch.getBaseUrl())
                                : resolveAndValidateBaseUrl(vendor, current.getBaseUrl());
                        String model = patch.getModel() != null
                                ? resolveModel(vendor, patch.getModel())
                                : resolveModel(vendor, current.getModel());
                        String name = patch.getName() != null && HarnessSupport.trimToNull(patch.getName()) != null
                                ? patch.getName().trim() : current.getName();
                        Integer timeout = patch.getRequestTimeoutMs() != null
                                ? normalizeTimeout(patch.getRequestTimeoutMs()) : current.getRequestTimeoutMs();
                        Integer retries = patch.getMaxRetries() != null
                                ? normalizeRetries(patch.getMaxRetries()) : current.getMaxRetries();
                        Map<String, String> headers = sanitizedPatchHeaders != null
                                ? sanitizedPatchHeaders : current.getHeaders();
                        boolean enabled = patch.getEnabled() != null
                                ? patch.getEnabled().booleanValue() : current.isEnabled();

                        PreparedCredential prepared = prepareCredential(
                                id, patch.getCredentialRef(), patch.getApiKey(), current);
                        assertCredentialRefAvailable(state, id, prepared.credentialRef);
                        String previousRef = current.getCredentialRef();
                        CredentialBinding binding = commitCredential(prepared, current);

                        current.setName(name);
                        current.setVendor(vendor);
                        current.setBaseUrl(baseUrl);
                        current.setModel(model);
                        current.setRequestTimeoutMs(timeout);
                        current.setMaxRetries(retries);
                        current.setCredentialRef(binding.credentialRef);
                        current.setHasSecret(binding.hasSecret);
                        current.setApiKeyMasked(binding.apiKeyMasked);
                        current.setEnabled(enabled);
                        current.setHeaders(headers);
                        current.setUpdatedAtEpochMs(now);

                        if (previousRef != null
                                && !previousRef.equals(binding.credentialRef)
                                && !isCredentialRefUsedByAnyProvider(state, previousRef)) {
                            deleteStoredCredentialQuietly(previousRef);
                        }
                        return current.copy();
                    }
                });

        eventJournal.recordEvent(EVENT_PROVIDER_UPDATED, id, safeProviderAuditMap(updated), actor);
        return updated;
    }

    public DecisionsProviderRecord setEnabled(String providerId, final boolean enabled, final HarnessActor actor) {
        final String id = HarnessSupport.requireText(providerId, "providerId");
        final long now = HarnessSupport.now();
        DecisionsProviderRecord updated = HarnessSupport.write(store,
                new HarnessSupport.StateCommand<DecisionsProviderRecord>() {
                    @Override
                    public DecisionsProviderRecord apply(HarnessState state) {
                        DecisionsProviderRecord current = state.getDecisionsProviders().get(id);
                        if (current == null) {
                            throw new HarnessValidationException("decisions provider not found: " + id);
                        }
                        current.setEnabled(enabled);
                        current.setUpdatedAtEpochMs(now);
                        return current.copy();
                    }
                });
        eventJournal.recordEvent(EVENT_PROVIDER_TOGGLED, id,
                HarnessSupport.mapOf("providerId", id, "enabled", Boolean.valueOf(enabled)), actor);
        return updated;
    }

    public boolean deleteProvider(String providerId, HarnessActor actor) {
        final String id = HarnessSupport.requireText(providerId, "providerId");
        final DeleteResult result = HarnessSupport.write(store,
                new HarnessSupport.StateCommand<DeleteResult>() {
                    @Override
                    public DeleteResult apply(HarnessState state) {
                        DecisionsProviderRecord prev = state.getDecisionsProviders().remove(id);
                        if (prev == null) {
                            return null;
                        }
                        if (state.getDecisionsSettings() != null) {
                            DecisionsSettingsRecord settings = state.getDecisionsSettings();
                            if (id.equals(settings.getDefaultProviderId())) {
                                settings.setDefaultProviderId(null);
                                settings.setUpdatedAtEpochMs(HarnessSupport.now());
                            }
                            if (settings.getProposalGatePolicy() != null
                                    && id.equals(settings.getProposalGatePolicy().getProviderId())) {
                                settings.getProposalGatePolicy().setProviderId(null);
                                settings.setUpdatedAtEpochMs(HarnessSupport.now());
                            }
                        }
                        boolean stillReferenced = isCredentialRefUsedByAnyProvider(state, prev.getCredentialRef());
                        return new DeleteResult(prev.copy(), !stillReferenced);
                    }
                });
        if (result == null) {
            return false;
        }
        if (result.shouldDeleteCredential && result.removed.getCredentialRef() != null) {
            deleteStoredCredentialQuietly(result.removed.getCredentialRef());
        }
        eventJournal.recordEvent(EVENT_PROVIDER_DELETED, id,
                HarnessSupport.mapOf("providerId", id, "vendor",
                        result.removed.getVendor() == null ? null : result.removed.getVendor().getCode()), actor);
        return true;
    }

    public DecisionsProviderRecord getProvider(String providerId) {
        String id = HarnessSupport.trimToNull(providerId);
        if (id == null) {
            return null;
        }
        HarnessEntityRecord row = HarnessIncrementalAccess.of(store)
                .getEntity(HarnessEntityIndex.TYPE_DECISIONS_PROVIDER, id);
        DecisionsProviderRecord record = row == null ? null : row.decode(DecisionsProviderRecord.class);
        return record == null ? null : record.copy();
    }

    public List<DecisionsProviderRecord> listProviders() {
        List<HarnessEntityRecord> rows = HarnessIncrementalAccess.of(store)
                .listEntitiesByType(HarnessEntityIndex.TYPE_DECISIONS_PROVIDER, null, null);
        List<DecisionsProviderRecord> result = new ArrayList<DecisionsProviderRecord>();
        for (HarnessEntityRecord row : rows) {
            DecisionsProviderRecord record = row == null ? null : row.decode(DecisionsProviderRecord.class);
            if (record != null) {
                result.add(record.copy());
            }
        }
        return result;
    }

    public DecisionsSettingsRecord getSettings() {
        HarnessEntityRecord row = HarnessIncrementalAccess.of(store)
                .getEntity(HarnessEntityIndex.TYPE_DECISIONS_SETTINGS, DecisionsSettingsRecord.SINGLETON_ENTITY_ID);
        DecisionsSettingsRecord settings = row == null ? null : row.decode(DecisionsSettingsRecord.class);
        if (settings == null) {
            return DecisionsSettingsRecord.defaults();
        }
        settings.ensureDefaults();
        return settings.copy();
    }

    public DecisionsSettingsRecord updateSettings(DecisionsSettingsRecord incoming) {
        return updateSettings(incoming, defaultActor);
    }

    public DecisionsSettingsRecord updateSettings(final DecisionsSettingsRecord incoming, final HarnessActor actor) {
        if (incoming == null) {
            throw new HarnessValidationException("DecisionsSettingsRecord is required");
        }
        final ProposalGatePolicy normalizedGate = incoming.getProposalGatePolicy() == null
                ? ProposalGatePolicy.builder().build()
                : incoming.getProposalGatePolicy().normalized();
        final List<DecisionPointBinding> normalizedPoints = normalizeBindings(incoming.getEnabledPoints());
        final String requestedDefaultId = HarnessSupport.trimToNull(incoming.getDefaultProviderId());
        final long now = HarnessSupport.now();

        DecisionsSettingsRecord saved = HarnessSupport.write(store,
                new HarnessSupport.StateCommand<DecisionsSettingsRecord>() {
                    @Override
                    public DecisionsSettingsRecord apply(HarnessState state) {
                        if (requestedDefaultId != null && !state.getDecisionsProviders().containsKey(requestedDefaultId)) {
                            throw new HarnessValidationException(
                                    "defaultProviderId does not reference a registered provider: " + requestedDefaultId);
                        }
                        if (normalizedGate.getProviderId() != null
                                && !state.getDecisionsProviders().containsKey(normalizedGate.getProviderId())) {
                            throw new HarnessValidationException(
                                    "proposalGatePolicy.providerId does not reference a registered provider: "
                                            + normalizedGate.getProviderId());
                        }
                        DecisionsSettingsRecord next = DecisionsSettingsRecord.builder()
                                .defaultProviderId(requestedDefaultId)
                                .enabledPoints(normalizedPoints)
                                .proposalGatePolicy(normalizedGate)
                                .updatedAtEpochMs(now)
                                .build();
                        state.setDecisionsSettings(next);
                        return next.copy();
                    }
                });

        Map<String, Object> audit = new LinkedHashMap<String, Object>();
        audit.put("defaultProviderId", saved.getDefaultProviderId());
        audit.put("enabledPointCount", Integer.valueOf(saved.getEnabledPoints().size()));
        audit.put("gateMode", saved.getProposalGatePolicy().getMode().getCode());
        audit.put("gateMinConfidence", Double.valueOf(saved.getProposalGatePolicy().getMinConfidence()));
        eventJournal.recordEvent(EVENT_SETTINGS_UPDATED, DecisionsSettingsRecord.SINGLETON_ENTITY_ID, audit, actor);
        return saved;
    }

    /**
     * Resolves an active (enabled) provider by explicit {@code preferredProviderId},
     * falling back to {@link DecisionsSettingsRecord#getDefaultProviderId()}, and then
     * to the first enabled provider registered in the Harness. Returns {@code null} when
     * no enabled provider matches.
     */
    public DecisionsProviderRecord resolveActiveProvider(String preferredProviderId) {
        String explicit = HarnessSupport.trimToNull(preferredProviderId);
        return HarnessIncrementalAccess.of(store).inReadTransaction(ctx -> {
            if (explicit != null) {
                DecisionsProviderRecord matched = ctx.getEntityAs(
                        HarnessEntityIndex.TYPE_DECISIONS_PROVIDER, explicit, DecisionsProviderRecord.class);
                return matched != null && matched.isEnabled() ? matched.copy() : null;
            }
            DecisionsSettingsRecord settings = ctx.getEntityAs(
                    HarnessEntityIndex.TYPE_DECISIONS_SETTINGS,
                    DecisionsSettingsRecord.SINGLETON_ENTITY_ID,
                    DecisionsSettingsRecord.class);
            if (settings != null && HarnessSupport.trimToNull(settings.getDefaultProviderId()) != null) {
                DecisionsProviderRecord configured = ctx.getEntityAs(
                        HarnessEntityIndex.TYPE_DECISIONS_PROVIDER,
                        settings.getDefaultProviderId().trim(),
                        DecisionsProviderRecord.class);
                if (configured != null && configured.isEnabled()) {
                    return configured.copy();
                }
            }
            for (HarnessEntityRecord row : ctx.listEntitiesByType(
                    HarnessEntityIndex.TYPE_DECISIONS_PROVIDER, null, "ENABLED")) {
                DecisionsProviderRecord candidate = row == null ? null : row.decode(DecisionsProviderRecord.class);
                if (candidate != null && candidate.isEnabled()) {
                    return candidate.copy();
                }
            }
            return null;
        });
    }

    /**
     * Builds an ephemeral {@link SystemOneProviderSpec} containing the resolved runtime secret.
     */
    public SystemOneProviderSpec buildRuntimeSpec(DecisionsProviderRecord record) {
        if (record == null || record.getVendor() == null) {
            throw new HarnessValidationException("DecisionsProviderRecord with vendor is required");
        }
        String resolvedKey = record.getCredentialRef() == null
                ? null : credentialResolver.resolve(record.getCredentialRef());
        return SystemOneProviderSpec.builder()
                .vendor(record.getVendor())
                .baseUrl(record.getBaseUrl())
                .apiKey(resolvedKey)
                .model(record.getModel())
                .requestTimeoutMs(record.getRequestTimeoutMs())
                .maxRetries(record.getMaxRetries())
                .headers(record.getHeaders())
                .build();
    }

    public ISystemOneService createService(DecisionsProviderRecord record) {
        return serviceFactory.create(buildRuntimeSpec(record));
    }

    public ISystemOneService resolveService(String preferredProviderId) {
        DecisionsProviderRecord provider = resolveActiveProvider(preferredProviderId);
        if (provider == null) {
            return null;
        }
        return createService(provider);
    }

    public SystemOneProbeResult probeProvider(String providerId) {
        return probeProvider(providerId, defaultActor);
    }

    public SystemOneProbeResult probeProvider(String providerId, HarnessActor actor) {
        final String id = HarnessSupport.requireText(providerId, "providerId");
        DecisionsProviderRecord record = getProvider(id);
        if (record == null) {
            throw new HarnessValidationException("decisions provider not found: " + id);
        }
        SystemOneProviderSpec runtimeSpec = buildRuntimeSpec(record);
        final SystemOneProbeResult probe = serviceFactory.probe(runtimeSpec);
        final String safeMsg = DecisionsSecretSupport.redact(probe.getMessage(), runtimeSpec.getApiKey());
        probe.setMessage(safeMsg);
        final long now = HarnessSupport.now();

        HarnessSupport.write(store, new HarnessSupport.StateCommand<Void>() {
            @Override
            public Void apply(HarnessState state) {
                DecisionsProviderRecord stored = state.getDecisionsProviders().get(id);
                if (stored != null) {
                    stored.setLastProbeAtEpochMs(Long.valueOf(now));
                    stored.setLastProbeOk(Boolean.valueOf(probe.isOk()));
                    stored.setLastProbeMessage(safeMsg);
                    stored.setUpdatedAtEpochMs(now);
                }
                return null;
            }
        });

        Map<String, Object> audit = new LinkedHashMap<String, Object>();
        audit.put("providerId", id);
        audit.put("vendor", record.getVendor().getCode());
        audit.put("model", probe.getModel());
        audit.put("ok", Boolean.valueOf(probe.isOk()));
        audit.put("statusCode", Integer.valueOf(probe.getStatusCode()));
        audit.put("latencyMs", Long.valueOf(probe.getLatencyMs()));
        audit.put("message", safeMsg);
        eventJournal.recordEvent(EVENT_PROVIDER_PROBED, id, audit, actor);
        return probe;
    }

    private PreparedCredential prepareCredential(String providerId,
                                                 String requestedRef,
                                                 String rawApiKey,
                                                 DecisionsProviderRecord existing) {
        String cleanKey = HarnessSupport.trimToNull(rawApiKey);
        String cleanRef = HarnessSupport.trimToNull(requestedRef);

        if (cleanKey != null) {
            if (!(credentialResolver instanceof DecisionsCredentialStore)) {
                throw new HarnessValidationException(
                        "DecisionsCredentialStore is required to persist raw apiKey; supply credentialRef (e.g. env:VAR) instead");
            }
            String targetRef;
            if (cleanRef != null) {
                targetRef = DecisionsSecretSupport.validateCredentialRef(cleanRef);
                if (!targetRef.startsWith(InMemoryDecisionsCredentialStore.CREDENTIAL_V1_PREFIX)) {
                    throw new HarnessValidationException(
                            "raw apiKey can only be bound to a 'credential:v1:<id>' reference, not " + targetRef);
                }
            } else if (existing != null
                    && existing.getCredentialRef() != null
                    && existing.getCredentialRef().startsWith(InMemoryDecisionsCredentialStore.CREDENTIAL_V1_PREFIX)) {
                targetRef = existing.getCredentialRef();
            } else {
                targetRef = InMemoryDecisionsCredentialStore.CREDENTIAL_V1_PREFIX + providerId;
            }
            return new PreparedCredential(targetRef, cleanKey, true);
        }

        if (cleanRef != null) {
            String validatedRef = DecisionsSecretSupport.validateCredentialRef(cleanRef);
            return new PreparedCredential(validatedRef, null, false);
        }

        if (existing != null) {
            return new PreparedCredential(existing.getCredentialRef(), null, false);
        }
        return new PreparedCredential(null, null, false);
    }

    private CredentialBinding commitCredential(PreparedCredential prepared, DecisionsProviderRecord existing) {
        if (prepared.storeSecret) {
            ((DecisionsCredentialStore) credentialResolver).store(prepared.credentialRef, prepared.rawSecret);
            return new CredentialBinding(
                    prepared.credentialRef, true, DecisionsSecretSupport.maskSecret(prepared.rawSecret));
        }
        if (prepared.credentialRef != null) {
            if (existing != null && prepared.credentialRef.equals(existing.getCredentialRef())) {
                return new CredentialBinding(
                        existing.getCredentialRef(), existing.isHasSecret(), existing.getApiKeyMasked());
            }
            String resolved = credentialResolver.resolve(prepared.credentialRef);
            boolean hasSecret = resolved != null;
            String masked = hasSecret ? DecisionsSecretSupport.maskSecret(resolved) : null;
            return new CredentialBinding(prepared.credentialRef, hasSecret, masked);
        }
        return new CredentialBinding(null, false, null);
    }

    private static void assertCredentialRefAvailable(HarnessState state,
                                                     String ownerProviderId,
                                                     String credentialRef) {
        if (credentialRef == null || !credentialRef.startsWith(InMemoryDecisionsCredentialStore.CREDENTIAL_V1_PREFIX)) {
            return;
        }
        for (Map.Entry<String, DecisionsProviderRecord> entry : state.getDecisionsProviders().entrySet()) {
            if (ownerProviderId.equals(entry.getKey()) || entry.getValue() == null) {
                continue;
            }
            if (credentialRef.equals(entry.getValue().getCredentialRef())) {
                throw new HarnessValidationException(
                        "credentialRef '" + credentialRef + "' is already owned by provider: " + entry.getKey());
            }
        }
    }

    private static boolean isCredentialRefUsedByAnyProvider(HarnessState state, String credentialRef) {
        if (credentialRef == null || !credentialRef.startsWith(InMemoryDecisionsCredentialStore.CREDENTIAL_V1_PREFIX)) {
            return false;
        }
        for (DecisionsProviderRecord record : state.getDecisionsProviders().values()) {
            if (record != null && credentialRef.equals(record.getCredentialRef())) {
                return true;
            }
        }
        return false;
    }

    private void deleteStoredCredentialQuietly(String credentialRef) {
        if (credentialResolver instanceof DecisionsCredentialStore
                && credentialRef != null
                && credentialRef.startsWith(InMemoryDecisionsCredentialStore.CREDENTIAL_V1_PREFIX)) {
            ((DecisionsCredentialStore) credentialResolver).delete(credentialRef);
        }
    }

    private static List<DecisionPointBinding> normalizeBindings(List<DecisionPointBinding> bindings) {
        List<DecisionPointBinding> result = new ArrayList<DecisionPointBinding>();
        if (bindings == null) {
            return result;
        }
        for (DecisionPointBinding binding : bindings) {
            if (binding == null) {
                continue;
            }
            String pointId = HarnessSupport.requireText(binding.getPointId(), "pointId");
            String digestPrefix = HarnessSupport.requireText(binding.getBindingDigestPrefix(), "bindingDigestPrefix");
            result.add(DecisionPointBinding.builder()
                    .pointId(pointId)
                    .bindingDigestPrefix(digestPrefix)
                    .providerId(HarnessSupport.trimToNull(binding.getProviderId()))
                    .build());
        }
        return result;
    }

    private static String resolveAndValidateBaseUrl(DecisionsVendor vendor, String rawBaseUrl) {
        String explicit = HarnessSupport.trimToNull(rawBaseUrl);
        if (explicit != null) {
            return explicit;
        }
        String fallback = vendor.getDefaultBaseUrl();
        if (fallback == null) {
            throw new HarnessValidationException("baseUrl is required for vendor " + vendor.getCode());
        }
        return fallback;
    }

    private static String resolveModel(DecisionsVendor vendor, String rawModel) {
        String explicit = HarnessSupport.trimToNull(rawModel);
        return explicit != null ? explicit : vendor.getDefaultModel();
    }

    private static Integer normalizeTimeout(Integer timeoutMs) {
        if (timeoutMs == null || timeoutMs.intValue() <= 0) {
            return Integer.valueOf(SystemOneProviderSpec.DEFAULT_REQUEST_TIMEOUT_MS);
        }
        return timeoutMs;
    }

    private static Integer normalizeRetries(Integer retries) {
        if (retries == null || retries.intValue() < 0) {
            return Integer.valueOf(SystemOneProviderSpec.DEFAULT_MAX_RETRIES);
        }
        return Integer.valueOf(Math.min(retries.intValue(), SystemOneProviderSpec.MAX_ALLOWED_RETRIES));
    }

    private static Map<String, Object> safeProviderAuditMap(DecisionsProviderRecord record) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("providerId", record.getProviderId());
        map.put("name", record.getName());
        map.put("vendor", record.getVendor() == null ? null : record.getVendor().getCode());
        map.put("model", record.getModel());
        map.put("baseUrl", record.getBaseUrl());
        map.put("credentialRef", record.getCredentialRef());
        map.put("hasSecret", Boolean.valueOf(record.isHasSecret()));
        map.put("apiKeyMasked", record.getApiKeyMasked());
        map.put("enabled", Boolean.valueOf(record.isEnabled()));
        return map;
    }

    private static HarnessCommandGateway requireGateway(HarnessCommandGateway gateway) {
        if (gateway == null) {
            throw new IllegalArgumentException("HarnessCommandGateway is required");
        }
        return gateway;
    }

    private static final class PreparedCredential {
        private final String credentialRef;
        private final String rawSecret;
        private final boolean storeSecret;

        private PreparedCredential(String credentialRef, String rawSecret, boolean storeSecret) {
            this.credentialRef = credentialRef;
            this.rawSecret = rawSecret;
            this.storeSecret = storeSecret;
        }
    }

    private static final class DeleteResult {
        private final DecisionsProviderRecord removed;
        private final boolean shouldDeleteCredential;

        private DeleteResult(DecisionsProviderRecord removed, boolean shouldDeleteCredential) {
            this.removed = removed;
            this.shouldDeleteCredential = shouldDeleteCredential;
        }
    }

    private static final class CredentialBinding {
        private final String credentialRef;
        private final boolean hasSecret;
        private final String apiKeyMasked;

        private CredentialBinding(String credentialRef, boolean hasSecret, String apiKeyMasked) {
            this.credentialRef = credentialRef;
            this.hasSecret = hasSecret;
            this.apiKeyMasked = apiKeyMasked;
        }
    }
}
