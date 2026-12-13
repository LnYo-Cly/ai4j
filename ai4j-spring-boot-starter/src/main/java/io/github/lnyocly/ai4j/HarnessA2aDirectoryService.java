package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberRecord;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberService;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberStatus;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.peer.A2aExpertDirectoryRecords.CancelOutcome;
import io.github.lnyocly.ai4j.harness.peer.A2aExpertDirectoryRecords.GrantRecord;
import io.github.lnyocly.ai4j.harness.peer.A2aExpertDirectoryRecords.InvocationRecord;
import io.github.lnyocly.ai4j.harness.peer.A2aExpertDirectoryRecords.ServiceRecord;
import io.github.lnyocly.ai4j.harness.peer.A2aExpertServiceStatus;
import io.github.lnyocly.ai4j.harness.peer.A2aExpertShareMode;
import io.github.lnyocly.ai4j.harness.peer.A2aPayloadIntegrityGuard;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Hub Single-Expert A2A Service Directory, non-monetary grant engine, and idempotent invocation
 * coordinator ({@code W12}, {@code T20}, {@code T21}, {@code T22}).
 */
public class HarnessA2aDirectoryService {

    @FunctionalInterface
    public interface ProjectMembershipVerifier {
        boolean isActiveMember(String tenantId, String projectId, String principalId);
    }

    public static final class A2aDirectoryException extends RuntimeException {
        private final int httpStatus;
        private final String errorCode;
        private final Map<String, Object> details;

        public A2aDirectoryException(int httpStatus, String errorCode, String message) {
            this(httpStatus, errorCode, message, null);
        }

        public A2aDirectoryException(int httpStatus, String errorCode, String message, Map<String, Object> details) {
            super(message);
            this.httpStatus = httpStatus;
            this.errorCode = errorCode;
            this.details = details == null
                    ? Collections.<String, Object>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(details));
        }

        public int getHttpStatus() { return httpStatus; }
        public String getErrorCode() { return errorCode; }
        public Map<String, Object> getDetails() { return details; }
    }

    private static final long MILLIS_PER_DAY = 86_400_000L;

    private final LongSupplier clock;
    private final Function<InvocationRecord, Boolean> remoteCancelHook;
    private final ProjectMembershipVerifier membershipVerifier;
    private final Map<String, ServiceRecord> services = new LinkedHashMap<String, ServiceRecord>();
    private final Map<String, GrantRecord> grants = new LinkedHashMap<String, GrantRecord>();
    private final Map<String, InvocationRecord> invocations = new LinkedHashMap<String, InvocationRecord>();
    private final Map<String, String> idempotencyIndex = new LinkedHashMap<String, String>();
    private final Map<String, Integer> dailyUsageCounters = new LinkedHashMap<String, Integer>();

    public HarnessA2aDirectoryService() {
        this(System::currentTimeMillis, null, null);
    }

    public HarnessA2aDirectoryService(LongSupplier clock, Function<InvocationRecord, Boolean> remoteCancelHook) {
        this(clock, remoteCancelHook, null);
    }

    public HarnessA2aDirectoryService(LongSupplier clock,
                                      Function<InvocationRecord, Boolean> remoteCancelHook,
                                      ProjectMembershipVerifier membershipVerifier) {
        this.clock = clock == null ? System::currentTimeMillis : clock;
        this.remoteCancelHook = remoteCancelHook;
        this.membershipVerifier = membershipVerifier;
    }

    public static ProjectMembershipVerifier fromProjectMemberService(final ProjectMemberService memberService) {
        if (memberService == null) {
            return null;
        }
        return new ProjectMembershipVerifier() {
            @Override
            public boolean isActiveMember(String tenantId, String projectId, String principalId) {
                String cleanTenant = HarnessCenterSupport.trimToNull(tenantId);
                String cleanProject = HarnessCenterSupport.trimToNull(projectId);
                String cleanPrincipal = HarnessCenterSupport.trimToNull(principalId);
                if (cleanTenant == null || cleanProject == null || cleanPrincipal == null) {
                    return false;
                }
                try {
                    AuthPrincipal probe = AuthPrincipal.builder()
                            .tenantId(cleanTenant)
                            .principalId(cleanPrincipal)
                            .build();
                    ProjectMemberRecord rec = memberService.verifyActiveHumanMember(probe, cleanProject);
                    return rec != null && rec.getStatus() == ProjectMemberStatus.ACTIVE;
                } catch (RuntimeException ignored) {
                    return false;
                }
            }
        };
    }

    public synchronized ServiceRecord publishService(AuthPrincipal caller, Map<String, Object> body) {
        AuthPrincipal principal = requirePrincipal(caller);
        Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        assertNoMonetary(payload);

        String name = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("name")));
        if (name == null) throw new A2aDirectoryException(400, "INVALID_SERVICE_NAME", "name is required");
        String executionHost = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("executionHost")));
        if (executionHost == null) throw new A2aDirectoryException(400, "INVALID_EXECUTION_HOST", "executionHost is required");
        String rawMode = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("shareMode")));
        A2aExpertShareMode shareMode = rawMode == null ? A2aExpertShareMode.REMOTE_A2A_INVOCATION : A2aExpertShareMode.fromName(rawMode);
        if (shareMode == null) {
            throw new A2aDirectoryException(400, "INVALID_SHARE_MODE", "shareMode must be DEFINITION_SHARE or REMOTE_A2A_INVOCATION");
        }

        List<String> allowedTools = parseStringList(payload.get("allowedTools"));
        for (String tool : allowedTools) {
            if (A2aPayloadIntegrityGuard.isForbiddenWriteTool(tool)) {
                throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_CAPABILITY_FORBIDDEN,
                        "write/mutation tool is forbidden in single-expert read-only allowlist: " + tool);
            }
        }

        boolean sharedInstance = HarnessCenterSupport.asBoolean(payload.get("sharedRuntimeInstanceEnabled"), false);
        String explicitId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("serviceId")));
        String serviceId = explicitId != null ? explicitId : "a2asvc_" + shortUuid();
        String description = HarnessCenterSupport.asString(payload.get("description"));
        String endpointUrl = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("endpointUrl")));
        long now = clock.getAsLong();

        ServiceRecord existing = services.get(serviceId);
        if (existing != null) {
            if (!existing.getTenantId().equals(principal.getTenantId())) {
                throw new A2aDirectoryException(403, "CROSS_TENANT_DENIED", "serviceId belongs to another tenant");
            }
            if (!existing.getOwnerPrincipalId().equals(principal.getPrincipalId()) && !isAdminPrincipal(principal)) {
                throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_SERVICE_OWNER_REQUIRED,
                        "only the service owner or tenant admin may update service " + serviceId);
            }
        }
        String ownerPrincipalId = existing != null ? existing.getOwnerPrincipalId() : principal.getPrincipalId();
        long createdAt = existing != null ? existing.getCreatedAtEpochMs() : now;
        ServiceRecord record = new ServiceRecord(
                serviceId, principal.getTenantId(), ownerPrincipalId, name,
                description == null ? "" : description.trim(), shareMode, A2aExpertServiceStatus.ONLINE,
                executionHost, endpointUrl, allowedTools, sharedInstance, createdAt, now, now);
        services.put(serviceId, record);
        return record;
    }

    public synchronized List<ServiceRecord> listServices(AuthPrincipal caller, String shareModeFilter, String statusFilter) {
        AuthPrincipal principal = requirePrincipal(caller);
        A2aExpertShareMode mode = shareModeFilter == null ? null : A2aExpertShareMode.fromName(shareModeFilter);
        A2aExpertServiceStatus status = statusFilter == null ? null : A2aExpertServiceStatus.fromName(statusFilter);
        List<ServiceRecord> out = new ArrayList<ServiceRecord>();
        for (ServiceRecord svc : services.values()) {
            if (!svc.getTenantId().equals(principal.getTenantId())) continue;
            if (mode != null && svc.getShareMode() != mode) continue;
            if (status != null && svc.getStatus() != status) continue;
            out.add(svc);
        }
        return out;
    }

    public synchronized ServiceRecord pauseService(AuthPrincipal caller, String serviceId) {
        ServiceRecord svc = requireServiceOwned(caller, serviceId);
        ServiceRecord updated = svc.withStatus(A2aExpertServiceStatus.PAUSED, clock.getAsLong());
        services.put(serviceId, updated);
        return updated;
    }

    public synchronized ServiceRecord offlineService(AuthPrincipal caller, String serviceId) {
        ServiceRecord svc = requireServiceOwned(caller, serviceId);
        ServiceRecord updated = svc.withStatus(A2aExpertServiceStatus.OFFLINE, clock.getAsLong());
        services.put(serviceId, updated);
        return updated;
    }

    public synchronized ServiceRecord heartbeatService(AuthPrincipal caller, String serviceId, Map<String, Object> body) {
        ServiceRecord svc = requireServiceOwned(caller, serviceId);
        Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        boolean resumeOnline = HarnessCenterSupport.asBoolean(payload.get("online"), false)
                || HarnessCenterSupport.asBoolean(payload.get("resume"), false);
        ServiceRecord updated = svc.withHeartbeat(resumeOnline ? A2aExpertServiceStatus.ONLINE : svc.getStatus(), clock.getAsLong());
        services.put(serviceId, updated);
        return updated;
    }

    public synchronized Map<String, Object> createGrant(AuthPrincipal caller, String serviceId, Map<String, Object> body) {
        ServiceRecord svc = requireServiceOwned(caller, serviceId);
        if (svc.getShareMode() != A2aExpertShareMode.REMOTE_A2A_INVOCATION) {
            throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_DEFINITION_SHARE_NOT_INVOKABLE,
                    "DEFINITION_SHARE service does not accept remote invocation grants: " + svc.getServiceId());
        }
        Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        assertNoMonetary(payload);

        String granteePrincipalId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("granteePrincipalId")));
        String projectId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("projectId")));
        if (granteePrincipalId == null && projectId == null) {
            throw new A2aDirectoryException(400, "GRANTEE_OR_PROJECT_REQUIRED", "granteePrincipalId or projectId is required");
        }
        long now = clock.getAsLong();
        long expiresAt = HarnessCenterSupport.asLong(payload.get("expiresAtEpochMs"), 0L);
        if (expiresAt <= 0L) {
            long ttlSec = HarnessCenterSupport.asLong(payload.get("ttlSeconds"), 0L);
            expiresAt = ttlSec > 0L ? now + ttlSec * 1000L : now + MILLIS_PER_DAY;
        }
        int dailyCallLimit = parsePositiveInt(payload.get("dailyCallLimit"), 50, "dailyCallLimit");
        int maxConcurrency = parsePositiveInt(payload.get("maxConcurrency"), 2, "maxConcurrency");
        int maxDurationSeconds = parsePositiveInt(payload.get("maxDurationSeconds"), 120, "maxDurationSeconds");
        String quotaGroupLabel = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("quotaGroupLabel")));
        if (quotaGroupLabel == null) quotaGroupLabel = "default-readonly";
        boolean allowShared = HarnessCenterSupport.asBoolean(payload.get("allowSharedRuntimeInstance"), false);

        String grantId = "a2agrant_" + shortUuid();
        GrantRecord record = new GrantRecord(
                grantId, svc.getServiceId(), svc.getTenantId(), caller.getPrincipalId(),
                granteePrincipalId, projectId, expiresAt, dailyCallLimit, maxConcurrency,
                maxDurationSeconds, quotaGroupLabel, allowShared, false, null, null, now);
        grants.put(grantId, record);
        return record.toMap(0, 0);
    }

    public synchronized List<Map<String, Object>> listGrants(AuthPrincipal caller, String serviceId) {
        ServiceRecord svc = requireServiceInTenant(caller, serviceId);
        long dayBucket = currentDayBucket();
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (GrantRecord grant : grants.values()) {
            if (!grant.getServiceId().equals(svc.getServiceId()) || !grant.getTenantId().equals(svc.getTenantId())) continue;
            out.add(grant.toMap(dailyCallsUsed(grant.getGrantId(), dayBucket), activeConcurrency(grant.getGrantId())));
        }
        return out;
    }

    public synchronized Map<String, Object> revokeGrant(AuthPrincipal caller, String serviceId, String grantId, String reason) {
        ServiceRecord svc = requireServiceOwned(caller, serviceId);
        GrantRecord grant = grants.get(grantId);
        if (grant == null || !grant.getServiceId().equals(svc.getServiceId()) || !grant.getTenantId().equals(svc.getTenantId())) {
            throw new A2aDirectoryException(404, A2aPayloadIntegrityGuard.ERROR_GRANT_NOT_FOUND, "grant not found: " + grantId);
        }
        long now = clock.getAsLong();
        GrantRecord revoked = grant.isRevoked() ? grant : grant.withRevoked(now, reason);
        grants.put(grantId, revoked);

        List<Map<String, Object>> outcomes = new ArrayList<Map<String, Object>>();
        for (InvocationRecord inv : invocations.values()) {
            if (!grantId.equals(inv.getGrantId()) || !svc.getTenantId().equals(inv.getTenantId())) continue;
            CancelOutcome outcome = applyRevocationCancel(inv, now, reason);
            if (outcome != null) outcomes.add(outcome.toMap());
        }
        Map<String, Object> resp = new LinkedHashMap<String, Object>();
        resp.put("grant", revoked.toMap(dailyCallsUsed(grantId, currentDayBucket()), activeConcurrency(grantId)));
        resp.put("revoked", Boolean.TRUE);
        resp.put("revokedAtEpochMs", revoked.getRevokedAtEpochMs());
        resp.put("cancelOutcomes", outcomes);
        return resp;
    }

    public synchronized Map<String, Object> createInvocation(AuthPrincipal caller, String idempotencyKeyHeader, Map<String, Object> body) {
        AuthPrincipal principal = requirePrincipal(caller);
        Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        assertNoMonetary(payload);

        String idempotencyKey = HarnessCenterSupport.firstNonBlank(idempotencyKeyHeader, HarnessCenterSupport.asString(payload.get("idempotencyKey")));
        if (idempotencyKey == null) {
            throw new A2aDirectoryException(400, A2aPayloadIntegrityGuard.ERROR_IDEMPOTENCY_KEY_REQUIRED,
                    "Idempotency-Key header or idempotencyKey field is required");
        }
        String serviceId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("serviceId")));
        String payloadDigest = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("payloadDigest")));

        String idemCacheKey = principal.getTenantId() + "|" + principal.getPrincipalId() + "|" + idempotencyKey;
        String existingInvId = idempotencyIndex.get(idemCacheKey);
        if (existingInvId != null) {
            InvocationRecord existing = invocations.get(existingInvId);
            if (existing != null) {
                verifyIdempotentReplayConsistency(existing, serviceId, payloadDigest);
                return buildInvocationResponse(existing, true);
            }
        }

        ServiceRecord svc = requireServiceInTenant(principal, serviceId);
        if (svc.getShareMode() != A2aExpertShareMode.REMOTE_A2A_INVOCATION) {
            throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_DEFINITION_SHARE_NOT_INVOKABLE,
                    "DEFINITION_SHARE service cannot be invoked remotely: " + svc.getServiceId());
        }

        boolean scheduleOnShared = HarnessCenterSupport.asBoolean(payload.get("scheduleOnProviderRuntimeInstance"), false);
        if (scheduleOnShared && !svc.isSharedRuntimeInstanceEnabled()) {
            throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_SHARED_INSTANCE_FORBIDDEN,
                    "shared runtime instance scheduling is disabled by default for service " + svc.getServiceId());
        }
        if (svc.getStatus() != A2aExpertServiceStatus.ONLINE) {
            Map<String, Object> details = new LinkedHashMap<String, Object>();
            details.put("serviceId", svc.getServiceId());
            details.put("serviceStatus", svc.getStatus().name());
            details.put("silentlyRerouted", Boolean.FALSE);
            throw new A2aDirectoryException(503, A2aPayloadIntegrityGuard.ERROR_EXPERT_OFFLINE,
                    "expert service is " + svc.getStatus().name() + " and will not be silently re-routed", details);
        }

        String requestedGrantId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("grantId")));
        String projectId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("projectId")));
        GrantRecord grant = resolveAndValidateGrant(svc, principal.getPrincipalId(), projectId, requestedGrantId);
        if (scheduleOnShared && !grant.isAllowSharedRuntimeInstance()) {
            throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_SHARED_INSTANCE_FORBIDDEN,
                    "grant " + grant.getGrantId() + " does not opt in to shared runtime instance scheduling");
        }

        String frozenPayload = payload.containsKey("frozenPayload") && payload.get("frozenPayload") != null
                ? String.valueOf(payload.get("frozenPayload")) : "";
        if (payloadDigest == null || !A2aPayloadIntegrityGuard.verifyPayloadDigest(
                frozenPayload.getBytes(StandardCharsets.UTF_8), payloadDigest)) {
            throw new A2aDirectoryException(400, A2aPayloadIntegrityGuard.ERROR_PAYLOAD_DIGEST_MISMATCH,
                    "SHA-256 payloadDigest does not match exact frozenPayload bytes");
        }

        List<String> requestedTools = parseStringList(payload.get("requestedTools"));
        for (String tool : requestedTools) {
            if (!A2aPayloadIntegrityGuard.isToolPermitted(tool, svc.getAllowedTools())) {
                throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_CAPABILITY_FORBIDDEN,
                        "tool '" + tool + "' is outside the read-only allowlist for service " + svc.getServiceId());
            }
        }

        long dayBucket = currentDayBucket();
        if (dailyCallsUsed(grant.getGrantId(), dayBucket) >= grant.getDailyCallLimit()) {
            throw new A2aDirectoryException(429, A2aPayloadIntegrityGuard.ERROR_QUOTA_EXHAUSTED,
                    "daily call quota exhausted for quota group " + grant.getQuotaGroupLabel());
        }
        if (activeConcurrency(grant.getGrantId()) >= grant.getMaxConcurrency()) {
            throw new A2aDirectoryException(429, A2aPayloadIntegrityGuard.ERROR_CONCURRENCY_LIMIT_EXCEEDED,
                    "max concurrency limit reached for grant " + grant.getGrantId());
        }

        String taskId = HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(payload.get("taskId")), "task_" + shortUuid());
        String executionId = HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(payload.get("executionId")), "exe_" + shortUuid());
        String remoteTaskId = HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(payload.get("remoteTaskId")), "rmt_" + shortUuid());
        String rawInitial = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("initialStatus")));
        String initialStatus = "QUEUED".equalsIgnoreCase(rawInitial) ? "QUEUED" : "RUNNING";

        long now = clock.getAsLong();
        String invocationId = "a2ainv_" + shortUuid();
        String canonicalDigest = "sha256:" + A2aPayloadIntegrityGuard.normalizeDigestHex(payloadDigest);
        InvocationRecord record = new InvocationRecord(
                invocationId, svc.getServiceId(), grant.getGrantId(), principal.getTenantId(),
                principal.getPrincipalId(), projectId, taskId, executionId, remoteTaskId,
                idempotencyKey, initialStatus, svc.getExecutionHost(), canonicalDigest, frozenPayload,
                requestedTools, scheduleOnShared, null, null, null, now, now, null);

        invocations.put(invocationId, record);
        idempotencyIndex.put(idemCacheKey, invocationId);
        incrementDailyUsage(grant.getGrantId(), dayBucket);
        return buildInvocationResponse(record, false);
    }

    public synchronized Map<String, Object> getInvocation(AuthPrincipal caller, String invocationId) {
        return buildInvocationResponse(requireInvocationAuthorized(caller, invocationId), false);
    }

    public synchronized Map<String, Object> cancelInvocation(AuthPrincipal caller, String invocationId, String reason) {
        InvocationRecord inv = requireInvocationAuthorized(caller, invocationId);
        CancelOutcome outcome = applyRevocationCancel(inv, clock.getAsLong(), reason);
        Map<String, Object> out = buildInvocationResponse(invocations.get(invocationId), false);
        out.put("cancelOutcome", outcome.toMap());
        return out;
    }

    public synchronized Map<String, Object> completeInvocation(AuthPrincipal caller, String invocationId, String resultSummary) {
        InvocationRecord inv = requireInvocationAuthorized(caller, invocationId);
        if ("CANCELLED".equals(inv.getStatus()) || "COMPLETED".equals(inv.getStatus())) {
            throw new A2aDirectoryException(409, A2aPayloadIntegrityGuard.ERROR_INVOCATION_ALREADY_TERMINAL,
                    "invocation " + inv.getInvocationId() + " is already terminal: " + inv.getStatus());
        }
        long now = clock.getAsLong();
        InvocationRecord completed = inv.withStatus("COMPLETED", resultSummary == null ? "completed" : resultSummary,
                null, null, now, Long.valueOf(now));
        invocations.put(invocationId, completed);
        return buildInvocationResponse(completed, false);
    }

    private static void verifyIdempotentReplayConsistency(InvocationRecord existing, String serviceId, String payloadDigest) {
        if (serviceId != null && !serviceId.equals(existing.getServiceId())) {
            throw new A2aDirectoryException(409, A2aPayloadIntegrityGuard.ERROR_IDEMPOTENCY_PAYLOAD_MISMATCH,
                    "Idempotency-Key replay attempted with different serviceId");
        }
        String normHex = A2aPayloadIntegrityGuard.normalizeDigestHex(payloadDigest);
        String expectedCanonical = normHex == null ? null : ("sha256:" + normHex);
        if (expectedCanonical != null && !expectedCanonical.equals(existing.getPayloadDigest())) {
            throw new A2aDirectoryException(409, A2aPayloadIntegrityGuard.ERROR_IDEMPOTENCY_PAYLOAD_MISMATCH,
                    "Idempotency-Key replay attempted with different payloadDigest");
        }
    }

    private CancelOutcome applyRevocationCancel(InvocationRecord inv, long nowMs, String reason) {
        String prev = inv.getStatus();
        if ("QUEUED".equals(prev)) {
            invocations.put(inv.getInvocationId(), inv.withStatus("CANCELLED", inv.getResultSummary(),
                    "CANCELLED", reason == null ? "Cancelled before dispatch" : reason, nowMs, Long.valueOf(nowMs)));
            return new CancelOutcome(inv.getInvocationId(), inv.getRemoteTaskId(), "cancelled", prev, "CANCELLED");
        }
        if ("RUNNING".equals(prev)) {
            boolean cancelledImmediately = remoteCancelHook != null && Boolean.TRUE.equals(remoteCancelHook.apply(inv));
            String nextStatus = cancelledImmediately ? "CANCELLED" : "CANCEL_REQUESTED";
            invocations.put(inv.getInvocationId(), inv.withStatus(nextStatus, inv.getResultSummary(),
                    nextStatus, reason == null ? "Cancel requested on remote expert" : reason, nowMs,
                    cancelledImmediately ? Long.valueOf(nowMs) : null));
            return new CancelOutcome(inv.getInvocationId(), inv.getRemoteTaskId(),
                    cancelledImmediately ? "cancelled" : "cancel_requested", prev, nextStatus);
        }
        if ("COMPLETED".equals(prev)) {
            return new CancelOutcome(inv.getInvocationId(), inv.getRemoteTaskId(), "already_completed", prev, prev);
        }
        return new CancelOutcome(inv.getInvocationId(), inv.getRemoteTaskId(),
                "CANCEL_REQUESTED".equals(prev) ? "cancel_requested" : "cancelled", prev, prev);
    }

    private GrantRecord resolveAndValidateGrant(ServiceRecord svc, String callerPrincipalId, String projectId, String requestedGrantId) {
        long now = clock.getAsLong();
        if (requestedGrantId != null) {
            GrantRecord explicit = grants.get(requestedGrantId);
            if (explicit == null || !explicit.getServiceId().equals(svc.getServiceId()) || !explicit.getTenantId().equals(svc.getTenantId())) {
                throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_GRANT_NOT_FOUND, "grant not found for service: " + requestedGrantId);
            }
            if (!grantMatchesCaller(explicit, callerPrincipalId, projectId)) {
                throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_GRANT_NOT_FOUND, "grant does not cover caller principal or project");
            }
            assertProjectMembershipIfScoped(svc.getTenantId(), explicit, callerPrincipalId);
            assertGrantActive(explicit, now);
            return explicit;
        }
        GrantRecord revokedMatch = null;
        GrantRecord expiredMatch = null;
        GrantRecord membershipFailedMatch = null;
        for (GrantRecord candidate : grants.values()) {
            if (!candidate.getServiceId().equals(svc.getServiceId()) || !candidate.getTenantId().equals(svc.getTenantId())) continue;
            if (!grantMatchesCaller(candidate, callerPrincipalId, projectId)) continue;
            if (candidate.getProjectId() != null && !isVerifiedProjectMember(svc.getTenantId(), candidate.getProjectId(), callerPrincipalId)) {
                membershipFailedMatch = candidate;
                continue;
            }
            if (candidate.isRevoked()) { revokedMatch = candidate; continue; }
            if (now >= candidate.getExpiresAtEpochMs()) { expiredMatch = candidate; continue; }
            return candidate;
        }
        if (membershipFailedMatch != null) {
            throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_PROJECT_MEMBERSHIP_REQUIRED,
                    "active project membership is required for projectId " + membershipFailedMatch.getProjectId());
        }
        if (revokedMatch != null) {
            throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_GRANT_REVOKED, "grant " + revokedMatch.getGrantId() + " has been revoked");
        }
        if (expiredMatch != null) {
            throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_GRANT_EXPIRED, "grant " + expiredMatch.getGrantId() + " has expired");
        }
        throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_GRANT_NOT_FOUND, "no active grant authorizes caller for service " + svc.getServiceId());
    }

    private void assertProjectMembershipIfScoped(String tenantId, GrantRecord grant, String callerPrincipalId) {
        if (grant.getProjectId() != null && !isVerifiedProjectMember(tenantId, grant.getProjectId(), callerPrincipalId)) {
            throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_PROJECT_MEMBERSHIP_REQUIRED,
                    "active project membership is required for projectId " + grant.getProjectId());
        }
    }

    private boolean isVerifiedProjectMember(String tenantId, String projectId, String callerPrincipalId) {
        return membershipVerifier != null && membershipVerifier.isActiveMember(tenantId, projectId, callerPrincipalId);
    }

    private static void assertGrantActive(GrantRecord grant, long nowMs) {
        if (grant.isRevoked()) {
            throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_GRANT_REVOKED, "grant " + grant.getGrantId() + " has been revoked");
        }
        if (nowMs >= grant.getExpiresAtEpochMs()) {
            throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_GRANT_EXPIRED, "grant " + grant.getGrantId() + " has expired");
        }
    }

    private static boolean grantMatchesCaller(GrantRecord grant, String callerPrincipalId, String projectId) {
        boolean personOk = grant.getGranteePrincipalId() == null || grant.getGranteePrincipalId().equals(callerPrincipalId);
        boolean projectOk = grant.getProjectId() == null || (projectId != null && grant.getProjectId().equals(projectId));
        return personOk && projectOk;
    }

    private Map<String, Object> buildInvocationResponse(InvocationRecord inv, boolean idempotentReplay) {
        GrantRecord grant = grants.get(inv.getGrantId());
        int used = dailyCallsUsed(inv.getGrantId(), currentDayBucket());
        int active = activeConcurrency(inv.getGrantId());
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("invocation", inv.toMap());
        out.put("idempotentReplay", Boolean.valueOf(idempotentReplay));
        out.put("parentTaskAutoCompleted", Boolean.FALSE);
        if (grant != null) {
            out.put("quotaGroupLabel", grant.getQuotaGroupLabel());
            out.put("dailyCallLimit", Integer.valueOf(grant.getDailyCallLimit()));
            out.put("dailyCallsUsed", Integer.valueOf(used));
            out.put("remainingDailyCalls", Integer.valueOf(Math.max(0, grant.getDailyCallLimit() - used)));
            out.put("maxConcurrency", Integer.valueOf(grant.getMaxConcurrency()));
            out.put("activeConcurrency", Integer.valueOf(active));
        }
        return out;
    }

    private ServiceRecord requireServiceInTenant(AuthPrincipal caller, String serviceId) {
        AuthPrincipal principal = requirePrincipal(caller);
        if (serviceId == null || serviceId.trim().isEmpty()) {
            throw new A2aDirectoryException(404, A2aPayloadIntegrityGuard.ERROR_SERVICE_NOT_FOUND, "serviceId is required");
        }
        ServiceRecord svc = services.get(serviceId.trim());
        if (svc == null || !svc.getTenantId().equals(principal.getTenantId())) {
            throw new A2aDirectoryException(404, A2aPayloadIntegrityGuard.ERROR_SERVICE_NOT_FOUND, "service not found: " + serviceId);
        }
        return svc;
    }

    private ServiceRecord requireServiceOwned(AuthPrincipal caller, String serviceId) {
        ServiceRecord svc = requireServiceInTenant(caller, serviceId);
        if (!svc.getOwnerPrincipalId().equals(caller.getPrincipalId()) && !isAdminPrincipal(caller)) {
            throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_SERVICE_OWNER_REQUIRED,
                    "only the service owner may mutate service " + svc.getServiceId());
        }
        return svc;
    }

    private InvocationRecord requireInvocationAuthorized(AuthPrincipal caller, String invocationId) {
        AuthPrincipal principal = requirePrincipal(caller);
        InvocationRecord inv = invocationId == null ? null : invocations.get(invocationId.trim());
        if (inv == null || !inv.getTenantId().equals(principal.getTenantId())) {
            throw new A2aDirectoryException(404, A2aPayloadIntegrityGuard.ERROR_INVOCATION_NOT_FOUND, "invocation not found: " + invocationId);
        }
        ServiceRecord svc = services.get(inv.getServiceId());
        boolean isCaller = inv.getCallerPrincipalId().equals(principal.getPrincipalId());
        boolean isOwner = svc != null && svc.getOwnerPrincipalId().equals(principal.getPrincipalId());
        if (!isCaller && !isOwner && !isAdminPrincipal(principal)) {
            throw new A2aDirectoryException(403, A2aPayloadIntegrityGuard.ERROR_INVOCATION_FORBIDDEN,
                    "principal is not authorized to access invocation " + inv.getInvocationId());
        }
        return inv;
    }

    private static AuthPrincipal requirePrincipal(AuthPrincipal caller) {
        if (caller == null) throw new A2aDirectoryException(401, "AUTH_UNAUTHENTICATED", "authenticated principal is required");
        return caller;
    }

    private static boolean isAdminPrincipal(AuthPrincipal principal) {
        return principal != null && principal.getRoles() != null
                && (principal.getRoles().contains(TenantRole.TENANT_ADMIN) || principal.getRoles().contains(TenantRole.WORK_OWNER));
    }

    private static void assertNoMonetary(Map<String, Object> payload) {
        String offending = A2aPayloadIntegrityGuard.findForbiddenMonetaryField(payload);
        if (offending != null) {
            throw new A2aDirectoryException(400, A2aPayloadIntegrityGuard.ERROR_MONETARY_FIELD_FORBIDDEN,
                    "monetary pricing/cost field is forbidden by non-monetary quota policy: " + offending);
        }
    }

    private long currentDayBucket() { return Math.max(0L, clock.getAsLong()) / MILLIS_PER_DAY; }
    private int dailyCallsUsed(String grantId, long dayBucket) {
        Integer count = dailyUsageCounters.get(grantId + "|" + dayBucket);
        return count == null ? 0 : count.intValue();
    }
    private void incrementDailyUsage(String grantId, long dayBucket) {
        String key = grantId + "|" + dayBucket;
        Integer prev = dailyUsageCounters.get(key);
        dailyUsageCounters.put(key, Integer.valueOf(prev == null ? 1 : prev.intValue() + 1));
    }
    private int activeConcurrency(String grantId) {
        int active = 0;
        for (InvocationRecord inv : invocations.values()) {
            if (grantId.equals(inv.getGrantId()) && inv.isActive()) active++;
        }
        return active;
    }
    private static int parsePositiveInt(Object raw, int defaultVal, String field) {
        if (raw == null) return defaultVal;
        long val = HarnessCenterSupport.asLong(raw, -1L);
        if (val <= 0L || val > Integer.MAX_VALUE) {
            throw new A2aDirectoryException(400, "INVALID_" + field.toUpperCase(Locale.ROOT), field + " must be a positive integer");
        }
        return (int) val;
    }
    private static List<String> parseStringList(Object raw) {
        if (raw == null) return Collections.emptyList();
        List<String> out = new ArrayList<String>();
        if (raw instanceof Collection) {
            for (Object item : (Collection<?>) raw) {
                String trimmed = item == null ? null : HarnessSupport.trimToNull(String.valueOf(item));
                if (trimmed != null) out.add(trimmed);
            }
        } else if (raw instanceof String) {
            for (String part : ((String) raw).split(",")) {
                String trimmed = HarnessSupport.trimToNull(part);
                if (trimmed != null) out.add(trimmed);
            }
        }
        return out;
    }
    private static String shortUuid() { return UUID.randomUUID().toString().replace("-", "").substring(0, 16); }
}
