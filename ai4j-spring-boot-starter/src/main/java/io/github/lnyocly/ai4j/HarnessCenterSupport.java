package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.HarnessBudgetPolicy;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSliceUsage;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthServiceKeys;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.SingleOwnerAuthorizer;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeStatus;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.peer.ScopedA2ABridgeToken;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Shared authentication, tenant context binding, authorization, durable idempotency,
 * SSE/wake publication, and request-parsing support for {@link HarnessCenterController}.
 */
final class HarnessCenterSupport {

    static final long DEFAULT_EDGE_LEASE_MILLIS = 60_000L;

    final HarnessCommandGateway gateway;
    final FleetCenterService fleetCenter;
    final AiHarnessProperties properties;
    final HarnessCenterSseHub sseHub;
    final JdbcNodeOnboardingStore nodeOnboardingStore;
    final HarnessAuthorizer authorizer;
    final List<IdentityProvider> identityProviders;
    final List<DirectoryResolver> directoryResolvers;
    final ExtensionRegistry extensionRegistry;
    final HarnessTenantWakePublisher wakePublisher;
    final HarnessCenterIdempotencyStore idempotencyStore;
    final HarnessSseTicketStore sseTicketStore;

    HarnessCenterSupport(HarnessCommandGateway gateway,
                         FleetCenterService fleetCenter,
                         AiHarnessProperties properties,
                         HarnessCenterSseHub sseHub,
                         JdbcNodeOnboardingStore nodeOnboardingStore,
                         HarnessAuthorizer authorizer,
                         List<IdentityProvider> identityProviders,
                         List<DirectoryResolver> directoryResolvers,
                         ExtensionRegistry extensionRegistry,
                         HarnessTenantWakePublisher wakePublisher) {
        if (gateway == null) {
            throw new IllegalArgumentException("HarnessCommandGateway is required");
        }
        this.gateway = gateway;
        this.fleetCenter = fleetCenter == null ? new FleetCenterService(gateway) : fleetCenter;
        this.properties = properties == null ? new AiHarnessProperties() : properties;
        this.sseHub = sseHub == null ? new HarnessCenterSseHub(0L) : sseHub;
        this.nodeOnboardingStore = nodeOnboardingStore;
        String defaultTenant = TenantContext.normalizeTenantId(
                trimOrDefault(this.properties.getDefaultTenantId(), TenantContext.DEFAULT_TENANT_ID));
        HarnessAuthorizer baseAuthorizer = authorizer != null ? authorizer : new SingleOwnerAuthorizer(defaultTenant);
        this.authorizer = KernelGovernanceGuard.wrap(baseAuthorizer);
        this.identityProviders = identityProviders == null
                ? Collections.<IdentityProvider>emptyList()
                : Collections.unmodifiableList(new ArrayList<IdentityProvider>(identityProviders));
        this.directoryResolvers = directoryResolvers == null
                ? Collections.<DirectoryResolver>emptyList()
                : Collections.unmodifiableList(new ArrayList<DirectoryResolver>(directoryResolvers));
        this.extensionRegistry = extensionRegistry;
        this.wakePublisher = wakePublisher;
        this.idempotencyStore = new HarnessCenterIdempotencyStore(gateway.incrementalStore());
        this.sseTicketStore = new HarnessSseTicketStore(gateway.incrementalStore());
        HarnessCacheInvalidationBridge.attach(this.sseHub, this.authorizer, this.nodeOnboardingStore);
    }

    <T> T executeAsUser(String authorization,
                        String requestedTenant,
                        AuthAction action,
                        String resourceType,
                        String resourceId,
                        String targetNodeId,
                        String submitterPrincipalId,
                        AuthenticatedSupplier<T> supplier) {
        return executeAsUser(authorization, requestedTenant, action, resourceType, resourceId,
                targetNodeId, submitterPrincipalId, (ProjectIdResolver) null, supplier);
    }

    <T> T executeAsUser(String authorization,
                        String requestedTenant,
                        AuthAction action,
                        String resourceType,
                        String resourceId,
                        String targetNodeId,
                        String submitterPrincipalId,
                        final String projectId,
                        AuthenticatedSupplier<T> supplier) {
        ProjectIdResolver resolver = HarnessProjectScopeGuard.normalizeProjectId(projectId) == null
                ? null
                : new ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.normalizeProjectId(projectId);
                    }
                };
        return executeAsUser(authorization, requestedTenant, action, resourceType, resourceId,
                targetNodeId, submitterPrincipalId, resolver, supplier);
    }

    <T> T executeAsUser(String authorization,
                        String requestedTenant,
                        AuthAction action,
                        String resourceType,
                        String resourceId,
                        String targetNodeId,
                        String submitterPrincipalId,
                        ProjectIdResolver projectIdResolver,
                        AuthenticatedSupplier<T> supplier) {
        VerifiedAuth verified = authenticateBearer(requireBearerToken(authorization));
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            String targetTenant = resolveTargetTenant(requestedTenant, verified.principal);
            AuthorizationRequest.Builder reqBuilder = AuthorizationRequest.builder()
                    .principal(verified.principal)
                    .targetTenantId(targetTenant)
                    .action(action)
                    .resourceType(resourceType)
                    .resourceId(resourceId)
                    .targetNodeId(targetNodeId)
                    .submitterPrincipalId(submitterPrincipalId);
            if (projectIdResolver != null) {
                String resolvedProjectId = HarnessProjectScopeGuard.normalizeProjectId(
                        projectIdResolver.resolve(verified.principal));
                if (resolvedProjectId != null) {
                    reqBuilder.attribute("projectId", resolvedProjectId);
                }
            }
            authorizer.check(reqBuilder.build());
            return supplier.execute(verified.principal);
        }
    }

    ResponseEntity<Map<String, Object>> executeIdempotentWrite(String authorization,
                                                               String requestedTenant,
                                                               AuthAction action,
                                                               String resourceType,
                                                               String resourceId,
                                                               String targetNodeId,
                                                               String submitterPrincipalId,
                                                               final String operation,
                                                               final String idempotencyKey,
                                                               final IdempotentAction mutation) {
        return executeIdempotentWrite(authorization, requestedTenant, action, resourceType, resourceId,
                targetNodeId, submitterPrincipalId, (ProjectIdResolver) null, operation, idempotencyKey, mutation);
    }

    ResponseEntity<Map<String, Object>> executeIdempotentWrite(String authorization,
                                                               String requestedTenant,
                                                               AuthAction action,
                                                               String resourceType,
                                                               String resourceId,
                                                               String targetNodeId,
                                                               String submitterPrincipalId,
                                                               ProjectIdResolver projectIdResolver,
                                                               final String operation,
                                                               final String idempotencyKey,
                                                               final IdempotentAction mutation) {
        return executeAsUser(authorization, requestedTenant, action, resourceType, resourceId, targetNodeId,
                submitterPrincipalId, projectIdResolver, new AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        return runIdempotentInActiveContext(principal, operation, idempotencyKey, mutation);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> runIdempotentInActiveContext(AuthPrincipal principal,
                                                                     String operation,
                                                                     String idempotencyKey,
                                                                     IdempotentAction mutation) {
        boolean needEvents = sseHub.hasEventConsumers(principal.getTenantId());
        HarnessCenterIdempotencyStore.FindWithHeadSeqResult lookup =
                idempotencyStore.findWithHeadSeq(principal.getTenantId(), operation, idempotencyKey, needEvents);
        if (lookup.receipt != null) {
            Map<String, Object> replay = HarnessCenterIdempotencyStore.decodeMapResponse(lookup.receipt);
            replay.put("idempotentReplay", Boolean.TRUE);
            return ResponseEntity.status(lookup.receipt.getStatusCode()).body(replay);
        }
        MutationResult result = mutation.run(principal);
        Map<String, Object> response = new LinkedHashMap<String, Object>(result.body);
        response.put("idempotentReplay", Boolean.FALSE);
        idempotencyStore.save(principal.getTenantId(), operation, idempotencyKey, result.targetId, 200, response);
        if (needEvents) {
            publishNewTenantEvents(principal.getTenantId(), lookup.headSeq);
        }
        return ResponseEntity.ok(response);
    }

    AuthPrincipal authenticateEdgePrincipal(String authorization,
                                            String nodeId,
                                            String nodeTokenHeader,
                                            String requestedTenant,
                                            boolean allowDraining) {
        String explicitNodeToken = trimToNull(nodeTokenHeader);
        String bearerToken = extractBearerTokenOrNull(authorization);

        // 1. Prefer JDBC onboarding node-token verification when nodeId + node token are supplied
        //    and a tenantId can be resolved without prematurely rejecting Bearer-only multi-tenant callers.
        if (nodeOnboardingStore != null && trimToNull(nodeId) != null) {
            String candidateToken = explicitNodeToken != null ? explicitNodeToken : bearerToken;
            if (candidateToken != null) {
                String tenantId = resolveOptionalTenantId(requestedTenant);
                if (tenantId == null && bearerToken == null) {
                    // Explicit X-Fleet-Token without Authorization: Bearer requires tenantId in multi-tenant mode.
                    tenantId = resolveUnauthenticatedTenantId(requestedTenant);
                }
                if (tenantId != null) {
                    try {
                        return nodeOnboardingStore.authenticateNodeToken(tenantId, nodeId, candidateToken, allowDraining);
                    } catch (HarnessAuthorizationException nodeAuthEx) {
                        // Fail-close immediately on explicit node lifecycle denials (revoked/draining/pending),
                        // when no Bearer fallback is present, or when an explicit X-Fleet-Token differs from Bearer.
                        boolean distinctExplicitNodeToken = explicitNodeToken != null
                                && (bearerToken == null || !explicitNodeToken.equals(bearerToken));
                        if (bearerToken == null
                                || distinctExplicitNodeToken
                                || HarnessAuthorizationException.ERROR_TOKEN_REVOKED.equals(nodeAuthEx.getErrorCode())
                                || JdbcNodeOnboardingStore.ERROR_NODE_DRAINING.equals(nodeAuthEx.getErrorCode())
                                || JdbcNodeOnboardingStore.ERROR_NODE_PENDING_APPROVAL.equals(nodeAuthEx.getErrorCode())) {
                            throw nodeAuthEx;
                        }
                        // Otherwise (AUTH_INVALID_TOKEN / node not onboarded via invite) fall through to Step 2
                        // IdentityProvider Bearer verification (e.g. Sa-Token / OIDC worker token).
                    }
                }
            }
        }

        // 2. Fallback to IdentityProvider bearer token verification (e.g. Sa-Token / OIDC worker token).
        if (bearerToken != null) {
            VerifiedAuth verified = authenticateBearer(bearerToken);
            String lookupNodeId = firstNonBlank(verified.principal.getNodeId(), nodeId);
            if (nodeOnboardingStore != null && lookupNodeId != null) {
                FleetNodeRecord node = nodeOnboardingStore.getNode(
                        verified.principal.getTenantId(), lookupNodeId);
                if (node != null) {
                    if (node.getStatus() == FleetNodeStatus.REVOKED || node.getStatus() == FleetNodeStatus.UNREGISTERED) {
                        throw new HarnessAuthorizationException(
                                HarnessAuthorizationException.ERROR_TOKEN_REVOKED,
                                "fleet node has been revoked: " + node.getNodeId());
                    }
                    if (node.getStatus() == FleetNodeStatus.PENDING_APPROVAL) {
                        throw new HarnessAuthorizationException(
                                JdbcNodeOnboardingStore.ERROR_NODE_PENDING_APPROVAL,
                                "fleet node is pending approval: " + node.getNodeId());
                    }
                    if (node.getStatus() == FleetNodeStatus.DRAINING && !allowDraining) {
                        throw new HarnessAuthorizationException(
                                JdbcNodeOnboardingStore.ERROR_NODE_DRAINING,
                                "fleet node is draining and cannot claim new executions: " + node.getNodeId());
                    }
                }
            }
            return verified.principal;
        }

        throw new HarnessAuthorizationException(
                HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                "valid edge node token or Bearer token is required");
    }

    private String resolveOptionalTenantId(String requestedTenant) {
        String explicit = trimToNull(requestedTenant);
        if (explicit != null) {
            return TenantContext.normalizeTenantId(explicit);
        }
        if (!properties.isMultiTenant()) {
            return TenantContext.normalizeTenantId(
                    trimOrDefault(properties.getDefaultTenantId(), TenantContext.DEFAULT_TENANT_ID));
        }
        return null;
    }

    VerifiedAuth authenticateBearer(String bearerToken) {
        List<IdentityProvider> providers = resolveIdentityProviders();
        if (providers.isEmpty()) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "no IdentityProvider configured to verify Bearer token");
        }
        HarnessAuthorizationException lastError = null;
        for (IdentityProvider provider : providers) {
            if (provider == null) {
                continue;
            }
            try {
                AuthPrincipal principal = provider.verifyToken(bearerToken);
                if (principal != null) {
                    return new VerifiedAuth(provider, principal);
                }
            } catch (HarnessAuthorizationException ex) {
                lastError = ex;
                if (HarnessAuthorizationException.ERROR_TOKEN_REVOKED.equals(ex.getErrorCode())
                        || HarnessAuthorizationException.ERROR_TOKEN_EXPIRED.equals(ex.getErrorCode())) {
                    throw ex;
                }
            }
        }
        if (lastError != null) {
            throw lastError;
        }
        throw new HarnessAuthorizationException(
                HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                "invalid Bearer token");
    }

    List<IdentityProvider> resolveIdentityProviders() {
        List<IdentityProvider> list = new ArrayList<IdentityProvider>(identityProviders);
        if (extensionRegistry != null) {
            Optional<IdentityProvider> extProvider = extensionRegistry.findService(HarnessAuthServiceKeys.IDENTITY_PROVIDER);
            if (extProvider.isPresent() && !containsProviderId(list, extProvider.get().providerId())) {
                list.add(extProvider.get());
            }
        }
        return list;
    }

    List<DirectoryResolver> resolveDirectoryResolvers() {
        List<DirectoryResolver> list = new ArrayList<DirectoryResolver>(directoryResolvers);
        if (extensionRegistry != null) {
            Optional<DirectoryResolver> extResolver = extensionRegistry.findService(HarnessAuthServiceKeys.DIRECTORY_RESOLVER);
            if (extResolver.isPresent() && !containsResolverId(list, extResolver.get().resolverId())) {
                list.add(extResolver.get());
            }
        }
        return list;
    }

    IdentityProvider selectIdentityProvider(String requestedProviderId) {
        List<IdentityProvider> providers = resolveIdentityProviders();
        if (providers.isEmpty()) {
            return null;
        }
        if (requestedProviderId == null) {
            return providers.get(0);
        }
        for (IdentityProvider provider : providers) {
            if (provider != null && requestedProviderId.equalsIgnoreCase(provider.providerId())) {
                return provider;
            }
        }
        return null;
    }

    int requireEdgeProtocolVersion(String protocolVersionHeader) {
        int clientVersion = HarnessControlPlaneProtocol.parseProtocolVersion(protocolVersionHeader);
        int minVersion = effectiveMinEdgeProtocolVersion();
        if (!HarnessControlPlaneProtocol.isSupportedProtocolVersion(clientVersion, minVersion)) {
            throw new HarnessCenterController.ProtocolVersionUnsupportedException(
                    clientVersion, minVersion, HarnessControlPlaneProtocol.upgradeGuidance(clientVersion, minVersion));
        }
        return clientVersion;
    }

    int effectiveMinEdgeProtocolVersion() {
        return Math.max(HarnessControlPlaneProtocol.DEFAULT_MIN_EDGE_PROTOCOL_VERSION,
                properties.getMinEdgeProtocolVersion());
    }

    String requireIdempotencyKey(String headerKey, String bodyKey) {
        String h = trimToNull(headerKey);
        String b = trimToNull(bodyKey);
        if (h != null && b != null && !h.equals(b)) {
            throw new HarnessValidationException(
                    HarnessControlPlaneProtocol.ERROR_IDEMPOTENCY_KEY_CONFLICT,
                    "Header Idempotency-Key and body idempotencyKey do not match");
        }
        String effective = h != null ? h : b;
        if (effective == null) {
            throw new HarnessValidationException(
                    HarnessControlPlaneProtocol.ERROR_IDEMPOTENCY_KEY_REQUIRED,
                    "Idempotency-Key header or idempotencyKey body field is required for mutating requests");
        }
        return effective;
    }

    String resolveUnauthenticatedTenantId(String requestedTenant) {
        String explicit = trimToNull(requestedTenant);
        if (explicit != null) {
            return TenantContext.normalizeTenantId(explicit);
        }
        if (!properties.isMultiTenant()) {
            return TenantContext.normalizeTenantId(
                    trimOrDefault(properties.getDefaultTenantId(), TenantContext.DEFAULT_TENANT_ID));
        }
        throw new HarnessValidationException(TenantContext.ERROR_TENANT_REQUIRED,
                "tenantId (header X-Ai4j-Tenant-Id or body tenantId) is required in multi-tenant mode");
    }

    JdbcHarnessStore jdbcStoreOrNull() {
        HarnessIncrementalStore inc = gateway.incrementalStore();
        return inc instanceof JdbcHarnessStore ? (JdbcHarnessStore) inc : null;
    }

    long currentHeadSeq() {
        return gateway.incrementalStore().inReadTransaction(
                new HarnessIncrementalStore.ReadTransactionAction<Long>() {
                    @Override
                    public Long execute(HarnessIncrementalStore.ReadContext ctx) {
                        return Long.valueOf(ctx.currentHeadSeq());
                    }
                }).longValue();
    }

    void publishNewTenantEvents(String tenantId, long seqBefore) {
        List<HarnessEventRecord> newEvents = gateway.eventsSince(seqBefore, 100);
        if (newEvents != null && !newEvents.isEmpty()) {
            sseHub.publishEvents(tenantId, newEvents);
        }
    }

    void publishWakeSafely(String tenantId,
                           String executionId,
                           String scopeKey,
                           String targetNodeId,
                           String eventType) {
        if (wakePublisher != null) {
            wakePublisher.publishWake(tenantId, executionId, scopeKey, targetNodeId, eventType);
        }
    }

    int clampLimit(Integer requested) {
        AiHarnessProperties.Web web = properties.getWeb();
        int defLimit = (web == null || web.getDefaultPageLimit() <= 0) ? 50 : web.getDefaultPageLimit();
        int maxLimit = (web == null || web.getMaxPageLimit() <= 0) ? 200 : web.getMaxPageLimit();
        int effective = (requested == null || requested.intValue() <= 0) ? defLimit : requested.intValue();
        return Math.min(effective, maxLimit);
    }

    // ---- Static Parsing & Utility Helpers ----

    static String resolveTargetTenant(String requestedTenant, AuthPrincipal principal) {
        String explicit = trimToNull(requestedTenant);
        return explicit != null ? explicit : principal.getTenantId();
    }

    static String resolveSubmitterId(SubmissionRecord submission) {
        if (submission == null || submission.getSubmitter() == null) {
            return null;
        }
        return trimToNull(submission.getSubmitter().getId());
    }

    static String requireBearerToken(String authorization) {
        String token = extractBearerTokenOrNull(authorization);
        if (token == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "Authorization: Bearer <token> header is required");
        }
        return token;
    }

    static String extractBearerTokenOrNull(String authorization) {
        String trimmed = trimToNull(authorization);
        if (trimmed == null) {
            return null;
        }
        if (trimmed.length() > 7 && trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return trimToNull(trimmed.substring(7));
        }
        return null;
    }

    static Long resolveAfterSeq(Long afterSeqParam, String lastEventIdHeader) {
        if (afterSeqParam != null && afterSeqParam.longValue() >= 0L) {
            return afterSeqParam;
        }
        String lastId = trimToNull(lastEventIdHeader);
        if (lastId == null) {
            return null;
        }
        try {
            long parsed = Long.parseLong(lastId);
            return parsed >= 0L ? Long.valueOf(parsed) : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static AuthCredentials.Type parseCredentialsType(String raw, Map<String, Object> body) {
        if (trimToNull(raw) != null) {
            return parseEnum(AuthCredentials.Type.class, raw, "credentials type");
        }
        if (trimToNull(asString(body.get("username"))) != null) {
            return AuthCredentials.Type.PASSWORD;
        }
        if (trimToNull(asString(body.get("token"))) != null) {
            return AuthCredentials.Type.BEARER_TOKEN;
        }
        return AuthCredentials.Type.LOCAL;
    }

    @SuppressWarnings("unchecked")
    static HarnessBudgetPolicy parseBudgetPolicy(Object raw) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof Map)) {
            return HarnessJson.convert(raw, HarnessBudgetPolicy.class);
        }
        Map<String, Object> map = (Map<String, Object>) raw;
        long maxTokens = firstPositiveLong(map, "maxTokens", "maxTotalTokens");
        double maxCostUsd = firstPositiveDouble(map, "maxCostUsd", "maxTotalCostUsd");
        int maxToolCalls = (int) firstPositiveLong(map, "maxToolCalls", "maxTotalToolCalls");
        long maxWallTimeMs = firstPositiveLong(map, "maxWallTimeMs", "maxTotalWallTimeMillis");
        int maxConsecutiveFailures = (int) firstPositiveLong(map, "maxConsecutiveFailures", "maxFailures");
        String targetActor = trimToNull(asString(map.get("escalationTargetActorId")));
        return HarnessBudgetPolicy.builder()
                .maxTokens(maxTokens)
                .maxCostUsd(maxCostUsd)
                .maxToolCalls(maxToolCalls)
                .maxWallTimeMs(maxWallTimeMs)
                .maxConsecutiveFailures(maxConsecutiveFailures)
                .escalationTargetActorId(targetActor)
                .build();
    }

    @SuppressWarnings("unchecked")
    static HarnessExecutionOutcome parseExecutionOutcome(Map<String, Object> body) {
        Object nested = body.get("outcome");
        Map<String, Object> src = nested instanceof Map ? (Map<String, Object>) nested : body;
        ExecutionStatus status = parseEnum(ExecutionStatus.class, asString(src.get("status")), "execution status");
        if (status == null) {
            status = ExecutionStatus.SUCCEEDED;
        }
        HarnessSliceUsage sliceUsage = parseSliceUsage(src.get("sliceUsage"));
        return HarnessExecutionOutcome.builder()
                .executionId(firstNonBlank(asString(src.get("executionId")), asString(body.get("executionId"))))
                .leaseId(firstNonBlank(asString(src.get("leaseId")), asString(body.get("leaseId"))))
                .fencingToken(asLong(src.containsKey("fencingToken")
                        ? src.get("fencingToken") : body.get("fencingToken"), 0L))
                .status(status)
                .outputText(asString(src.get("outputText")))
                .error(asString(src.get("error")))
                .waitId(trimToNull(asString(src.get("waitId"))))
                .operationId(trimToNull(asString(src.get("operationId"))))
                .checkpointSummary(asString(src.get("checkpointSummary")))
                .checkpointState(asObjectMap(src.get("checkpointState")))
                .sliceUsage(sliceUsage)
                .build();
    }

    @SuppressWarnings("unchecked")
    static HarnessSliceUsage parseSliceUsage(Object raw) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof Map)) {
            return HarnessJson.convert(raw, HarnessSliceUsage.class);
        }
        Map<String, Object> map = (Map<String, Object>) raw;
        long tokens = firstPositiveLong(map, "tokens", "totalTokens");
        return HarnessSliceUsage.builder()
                .tokens(tokens)
                .costUsd(asDouble(map.get("costUsd"), 0.0d))
                .toolCalls(asInt(map.get("toolCalls"), 0))
                .wallTimeMs(asLong(map.get("wallTimeMs"), 0L))
                .failed(asBoolean(map.get("failed"), false))
                .errorSummary(trimToNull(asString(map.get("errorSummary"))))
                .build();
    }

    static <E extends Enum<E>> E parseEnum(Class<E> enumType, String raw, String fieldName) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            return null;
        }
        try {
            return Enum.valueOf(enumType, trimmed.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new HarnessValidationException("Invalid " + fieldName + ": " + raw);
        }
    }

    static <T> List<T> convertList(Object raw, Class<T> elementType) {
        if (!(raw instanceof Collection)) {
            return Collections.emptyList();
        }
        List<T> result = new ArrayList<T>();
        for (Object item : (Collection<?>) raw) {
            if (item != null) {
                result.add(HarnessJson.convert(item, elementType));
            }
        }
        return result;
    }

    static boolean isUnauthenticatedCode(String code) {
        return HarnessAuthorizationException.ERROR_UNAUTHENTICATED.equals(code)
                || HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS.equals(code)
                || HarnessAuthorizationException.ERROR_INVALID_TOKEN.equals(code)
                || HarnessAuthorizationException.ERROR_TOKEN_EXPIRED.equals(code)
                || HarnessAuthorizationException.ERROR_TOKEN_REVOKED.equals(code)
                || ScopedA2ABridgeToken.ERROR_TOKEN_INVALID.equals(code)
                || ScopedA2ABridgeToken.ERROR_TOKEN_EXPIRED.equals(code);
    }

    static Map<String, Object> errorBody(String errorCode, String message) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("errorCode", errorCode);
        body.put("message", message == null ? errorCode : message);
        return body;
    }

    static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static String trimOrDefault(String value, String fallback) {
        String trimmed = trimToNull(value);
        return trimmed == null ? fallback : trimmed;
    }

    static String firstNonBlank(String first, String second) {
        String a = trimToNull(first);
        return a != null ? a : trimToNull(second);
    }

    static long asLong(Object value, long defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    static int asInt(Object value, int defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    static double asDouble(Object value, double defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    static boolean asBoolean(Object value, boolean defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        return Boolean.parseBoolean(String.valueOf(value).trim());
    }

    static List<String> asStringList(Object value) {
        if (!(value instanceof Collection)) {
            return new ArrayList<String>();
        }
        List<String> out = new ArrayList<String>();
        for (Object item : (Collection<?>) value) {
            String trimmed = trimToNull(asString(item));
            if (trimmed != null) {
                out.add(trimmed);
            }
        }
        return out;
    }

    static Map<String, Object> asObjectMap(Object value) {
        if (!(value instanceof Map)) {
            return new LinkedHashMap<String, Object>();
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
            if (entry.getKey() != null) {
                out.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return out;
    }

    private static boolean containsProviderId(List<IdentityProvider> list, String providerId) {
        for (IdentityProvider p : list) {
            if (p != null && providerId != null && providerId.equalsIgnoreCase(p.providerId())) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsResolverId(List<DirectoryResolver> list, String resolverId) {
        for (DirectoryResolver r : list) {
            if (r != null && resolverId != null && resolverId.equalsIgnoreCase(r.resolverId())) {
                return true;
            }
        }
        return false;
    }

    private static long firstPositiveLong(Map<String, Object> map, String primary, String alias) {
        long v = asLong(map.get(primary), 0L);
        return v > 0L ? v : asLong(map.get(alias), 0L);
    }

    private static double firstPositiveDouble(Map<String, Object> map, String primary, String alias) {
        double v = asDouble(map.get(primary), 0.0d);
        return v > 0.0d ? v : asDouble(map.get(alias), 0.0d);
    }

    interface AuthenticatedSupplier<T> {
        T execute(AuthPrincipal principal);
    }

    interface ProjectIdResolver {
        String resolve(AuthPrincipal principal);
    }

    interface IdempotentAction {
        MutationResult run(AuthPrincipal principal);
    }

    static final class MutationResult {
        final String targetId;
        final Map<String, Object> body;

        MutationResult(String targetId, Map<String, Object> body) {
            this.targetId = targetId;
            this.body = body;
        }
    }

    static final class VerifiedAuth {
        final IdentityProvider provider;
        final AuthPrincipal principal;

        VerifiedAuth(IdentityProvider provider, AuthPrincipal principal) {
            this.provider = provider;
            this.principal = principal;
        }
    }
}
