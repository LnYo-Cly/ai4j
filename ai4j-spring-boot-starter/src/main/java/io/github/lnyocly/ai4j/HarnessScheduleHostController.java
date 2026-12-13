package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Boot 2/3/4-compatible Center REST controller exposing schedule host health,
 * missed-run ledger, atomic host migration, and pause/resume controls (W15 / T25, T26).
 *
 * <p>Enforces real {@link HarnessCenterSupport} / {@link IdentityProvider} + {@link HarnessAuthorizer}
 * authentication and tenant isolation (fail closed 401/403; never trusts spoofed identity headers).
 */
@RestController
public class HarnessScheduleHostController {

    private final HarnessCenterSupport support;
    private final HarnessScheduleHostService service;

    public HarnessScheduleHostController(HarnessCommandGateway gateway,
                                         FleetCenterService fleetCenter,
                                         AiHarnessProperties properties,
                                         HarnessCenterSseHub sseHub,
                                         JdbcNodeOnboardingStore nodeOnboardingStore,
                                         HarnessAuthorizer authorizer,
                                         List<IdentityProvider> identityProviders,
                                         List<DirectoryResolver> directoryResolvers,
                                         ExtensionRegistry extensionRegistry,
                                         HarnessTenantWakePublisher wakePublisher,
                                         HarnessScheduleHostService service) {
        this.support = new HarnessCenterSupport(
                gateway, fleetCenter, properties, sseHub, nodeOnboardingStore,
                authorizer, identityProviders, directoryResolvers, extensionRegistry, wakePublisher);
        this.service = service == null ? new HarnessScheduleHostService() : service;
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/host/health")
    public Map<String, Object> getHostHealth(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "nowMs", required = false) Long nowMs) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        AuthPrincipal caller = authenticateUser(authorization);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            authorizeTenantAction(caller, requestedTenant, AuthAction.READ_NODES, "host", null);
            return service.getHostHealth(caller.getTenantId(), nowMs == null ? 0L : nowMs.longValue());
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/host/register")
    public Map<String, Object> registerHost(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("INVALID_ARGUMENT", "request body is required");
        }
        String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        AuthPrincipal caller = authenticateUser(authorization);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            String hostId = HarnessCenterSupport.asString(body.get("hostId"));
            authorizeTenantAction(caller, requestedTenant, AuthAction.UPDATE_TASK, "host", hostId);
            Map<String, Object> host = service.registerHost(
                    caller.getTenantId(),
                    hostId,
                    HarnessCenterSupport.asString(body.get("displayName")),
                    HarnessCenterSupport.asString(body.get("hostKind")),
                    HarnessCenterSupport.asBoolean(body.get("authorized"), true),
                    HarnessCenterSupport.asLong(body.get("lastHeartbeatAt"), 0L),
                    HarnessCenterSupport.asLong(body.get("unknownAfterMs"), 0L),
                    HarnessCenterSupport.asLong(body.get("offlineAfterMs"), 0L),
                    HarnessCenterSupport.asLong(body.get("nowMs"), 0L)
            );
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("host", host);
            return out;
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/schedules")
    public Map<String, Object> upsertSchedule(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("INVALID_ARGUMENT", "request body is required");
        }
        String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        AuthPrincipal caller = authenticateUser(authorization);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            String scheduleId = HarnessCenterSupport.asString(body.get("scheduleId"));
            authorizeTenantAction(caller, requestedTenant, AuthAction.UPDATE_TASK, "schedule", scheduleId);
            Map<String, Object> schedule = service.upsertSchedule(
                    caller.getTenantId(),
                    scheduleId,
                    HarnessCenterSupport.asString(body.get("name")),
                    HarnessCenterSupport.asLong(body.get("intervalMs"), 60_000L),
                    HarnessCenterSupport.asString(body.get("cronExpr")),
                    HarnessCenterSupport.asString(body.get("assignedHostId")),
                    HarnessScheduleHostService.parseMissedRunPolicy(
                            HarnessCenterSupport.asString(body.get("missedRunPolicy"))),
                    HarnessCenterSupport.asBoolean(body.get("writeCapable"), false),
                    HarnessCenterSupport.asLong(body.get("lastScheduledTickAt"), 0L),
                    HarnessCenterSupport.asLong(body.get("nowMs"), 0L)
            );
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("schedule", schedule);
            return out;
        }
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/schedules/{id}/runs")
    public Map<String, Object> getScheduleRuns(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "nowMs", required = false) Long nowMs,
            @PathVariable("id") String scheduleId) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        AuthPrincipal caller = authenticateUser(authorization);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            authorizeTenantAction(caller, requestedTenant, AuthAction.READ_LEDGER, "schedule", scheduleId);
            return service.getScheduleRuns(caller.getTenantId(), scheduleId, nowMs == null ? 0L : nowMs.longValue());
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/schedules/{id}/reconcile")
    public Map<String, Object> reconcileSchedule(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("id") String scheduleId,
            @RequestBody(required = false) Map<String, Object> body) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(
                body == null ? null : HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        long nowMs = body == null ? 0L : HarnessCenterSupport.asLong(body.get("nowMs"), 0L);
        AuthPrincipal caller = authenticateUser(authorization);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            authorizeTenantAction(caller, requestedTenant, AuthAction.UPDATE_TASK, "schedule", scheduleId);
            return service.reconcileDowntime(caller.getTenantId(), scheduleId, nowMs);
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/schedules/{id}/migrate")
    public Map<String, Object> migrateSchedule(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("id") String scheduleId,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("INVALID_ARGUMENT", "migration payload is required");
        }
        String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        String targetHostId = HarnessCenterSupport.asString(body.get("targetHostId"));
        long nowMs = HarnessCenterSupport.asLong(body.get("nowMs"), 0L);
        AuthPrincipal caller = authenticateUser(authorization);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            authorizeTenantAction(caller, requestedTenant, AuthAction.UPDATE_TASK, "schedule", scheduleId);
            return service.migrateSchedule(caller.getTenantId(), scheduleId, targetHostId, nowMs);
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/schedules/{id}/pause")
    public Map<String, Object> pauseSchedule(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("id") String scheduleId,
            @RequestBody(required = false) Map<String, Object> body) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(
                body == null ? null : HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        long nowMs = body == null ? 0L : HarnessCenterSupport.asLong(body.get("nowMs"), 0L);
        AuthPrincipal caller = authenticateUser(authorization);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            authorizeTenantAction(caller, requestedTenant, AuthAction.UPDATE_TASK, "schedule", scheduleId);
            return service.pauseSchedule(caller.getTenantId(), scheduleId, nowMs);
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/schedules/{id}/resume")
    public Map<String, Object> resumeSchedule(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("id") String scheduleId,
            @RequestBody(required = false) Map<String, Object> body) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(
                body == null ? null : HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        long nowMs = body == null ? 0L : HarnessCenterSupport.asLong(body.get("nowMs"), 0L);
        AuthPrincipal caller = authenticateUser(authorization);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            authorizeTenantAction(caller, requestedTenant, AuthAction.UPDATE_TASK, "schedule", scheduleId);
            return service.resumeSchedule(caller.getTenantId(), scheduleId, nowMs);
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/schedules/{id}/stop-run")
    public Map<String, Object> stopScheduleRun(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("id") String scheduleId,
            @RequestBody(required = false) Map<String, Object> body) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(
                body == null ? null : HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        long nowMs = body == null ? 0L : HarnessCenterSupport.asLong(body.get("nowMs"), 0L);
        AuthPrincipal caller = authenticateUser(authorization);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            authorizeTenantAction(caller, requestedTenant, AuthAction.UPDATE_TASK, "schedule", scheduleId);
            return service.stopActiveRun(caller.getTenantId(), scheduleId, nowMs);
        }
    }

    // ---- Exception Handlers ----

    @ExceptionHandler(HarnessAuthorizationException.class)
    public ResponseEntity<Map<String, Object>> handleAuthException(HarnessAuthorizationException ex) {
        String code = ex.getErrorCode() == null ? "UNAUTHORIZED" : ex.getErrorCode();
        int status = HarnessCenterSupport.isUnauthenticatedCode(code) ? 401 : 403;
        return ResponseEntity.status(status).body(errorWithEnvelope(code, ex.getMessage()));
    }

    @ExceptionHandler(HarnessConflictException.class)
    public ResponseEntity<Map<String, Object>> handleConflictException(HarnessConflictException ex) {
        String code = ex.getErrorCode() == null ? "CONFLICT" : ex.getErrorCode();
        return ResponseEntity.status(409).body(errorWithEnvelope(code, ex.getMessage()));
    }

    @ExceptionHandler(HarnessValidationException.class)
    public ResponseEntity<Map<String, Object>> handleValidationException(HarnessValidationException ex) {
        String code = ex.getErrorCode() == null ? "VALIDATION_ERROR" : ex.getErrorCode();
        int status = ("SCHEDULE_NOT_FOUND".equals(code) || "HOST_NOT_FOUND".equals(code)) ? 404 : 400;
        return ResponseEntity.status(status).body(errorWithEnvelope(code, ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.status(400).body(errorWithEnvelope("INVALID_ARGUMENT", ex.getMessage()));
    }

    // ---- Auth Helpers ----

    private AuthPrincipal authenticateUser(String authorization) {
        String bearer = HarnessCenterSupport.requireBearerToken(authorization);
        return support.authenticateBearer(bearer).principal;
    }

    private void authorizeTenantAction(AuthPrincipal caller,
                                       String requestedTenant,
                                       AuthAction action,
                                       String resourceType,
                                       String resourceId) {
        String explicit = HarnessCenterSupport.trimToNull(requestedTenant);
        if (explicit != null
                && !TenantContext.normalizeTenantId(explicit).equals(caller.getTenantId())) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                    "cross-tenant access denied: principal tenant '" + caller.getTenantId()
                            + "' cannot access target tenant '" + explicit + "'");
        }
        String targetTenant = HarnessCenterSupport.resolveTargetTenant(requestedTenant, caller);
        support.authorizer.check(AuthorizationRequest.builder()
                .principal(caller)
                .targetTenantId(targetTenant)
                .action(action)
                .resourceType(resourceType)
                .resourceId(resourceId)
                .build());
    }

    private static Map<String, Object> errorWithEnvelope(String code, String message) {
        Map<String, Object> err = new LinkedHashMap<String, Object>();
        err.put("code", code);
        err.put("message", message == null ? code : message);
        Map<String, Object> out = HarnessCenterSupport.errorBody(code, message);
        out.put("error", err);
        return out;
    }
}
