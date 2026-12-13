package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.peer.A2aExpertDirectoryRecords.ServiceRecord;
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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Boot 2/3/4-compatible REST controller exposing the Hub Single-Expert A2A Service Directory,
 * non-monetary grants, and idempotent invocations under {@code /api/harness/a2a/**}
 * (zero {@code javax.servlet}/{@code jakarta.servlet} imports).
 */
@RestController
public class HarnessA2aDirectoryController {

    public static final String HEADER_IDEMPOTENCY_KEY = "Idempotency-Key";

    private final HarnessCenterSupport support;
    private final HarnessA2aDirectoryService directoryService;

    public HarnessA2aDirectoryController(HarnessCommandGateway gateway,
                                         FleetCenterService fleetCenter,
                                         AiHarnessProperties properties,
                                         HarnessCenterSseHub sseHub,
                                         JdbcNodeOnboardingStore nodeOnboardingStore,
                                         HarnessAuthorizer authorizer,
                                         List<IdentityProvider> identityProviders,
                                         List<DirectoryResolver> directoryResolvers,
                                         ExtensionRegistry extensionRegistry,
                                         HarnessTenantWakePublisher wakePublisher,
                                         HarnessA2aDirectoryService directoryService) {
        this.support = new HarnessCenterSupport(
                gateway, fleetCenter, properties, sseHub, nodeOnboardingStore,
                authorizer, identityProviders, directoryResolvers, extensionRegistry, wakePublisher);
        this.directoryService = directoryService == null ? new HarnessA2aDirectoryService() : directoryService;
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/a2a/services")
    public ResponseEntity<Map<String, Object>> publishService(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> payload = safeBody(body);
        ZeroCredentialGuard.validatePayload(payload);
        String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(requestedTenant, caller);
            ServiceRecord svc = directoryService.publishService(caller, payload);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("service", svc.toMap());
            publishEvent(caller, "a2a.service_published", svc.getServiceId(), svc.toMap());
            return ResponseEntity.ok(out);
        }
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/a2a/services")
    public Map<String, Object> listServices(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "shareMode", required = false) String shareMode,
            @RequestParam(value = "status", required = false) String status) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(requestedTenant, caller);
            List<ServiceRecord> records = directoryService.listServices(caller, shareMode, status);
            List<Map<String, Object>> items = new ArrayList<Map<String, Object>>(records.size());
            for (ServiceRecord svc : records) {
                items.add(svc.toMap());
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("tenantId", caller.getTenantId());
            out.put("count", Integer.valueOf(items.size()));
            out.put("services", items);
            return out;
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/a2a/services/{serviceId}/pause")
    public ResponseEntity<Map<String, Object>> pauseService(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @PathVariable("serviceId") String serviceId) {
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, tenantHeader);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(tenantHeader, caller);
            ServiceRecord svc = directoryService.pauseService(caller, serviceId);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("service", svc.toMap());
            publishEvent(caller, "a2a.service_paused", svc.getServiceId(), svc.toMap());
            return ResponseEntity.ok(out);
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/a2a/services/{serviceId}/offline")
    public ResponseEntity<Map<String, Object>> offlineService(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @PathVariable("serviceId") String serviceId) {
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, tenantHeader);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(tenantHeader, caller);
            ServiceRecord svc = directoryService.offlineService(caller, serviceId);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("service", svc.toMap());
            publishEvent(caller, "a2a.service_offline", svc.getServiceId(), svc.toMap());
            return ResponseEntity.ok(out);
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/a2a/services/{serviceId}/heartbeat")
    public ResponseEntity<Map<String, Object>> heartbeatService(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @PathVariable("serviceId") String serviceId,
            @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> payload = safeBody(body);
        ZeroCredentialGuard.validatePayload(payload);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, tenantHeader);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(tenantHeader, caller);
            ServiceRecord svc = directoryService.heartbeatService(caller, serviceId, payload);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("service", svc.toMap());
            return ResponseEntity.ok(out);
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/a2a/services/{serviceId}/grants")
    public ResponseEntity<Map<String, Object>> createGrant(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @PathVariable("serviceId") String serviceId,
            @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> payload = safeBody(body);
        ZeroCredentialGuard.validatePayload(payload);
        String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(requestedTenant, caller);
            Map<String, Object> grant = directoryService.createGrant(caller, serviceId, payload);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("grant", grant);
            publishEvent(caller, "a2a.grant_created", String.valueOf(grant.get("grantId")), grant);
            return ResponseEntity.ok(out);
        }
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/a2a/services/{serviceId}/grants")
    public Map<String, Object> listGrants(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @PathVariable("serviceId") String serviceId) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(requestedTenant, caller);
            List<Map<String, Object>> grants = directoryService.listGrants(caller, serviceId);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("serviceId", serviceId);
            out.put("count", Integer.valueOf(grants.size()));
            out.put("grants", grants);
            return out;
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/a2a/services/{serviceId}/grants/{grantId}/revoke")
    public ResponseEntity<Map<String, Object>> revokeGrant(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @PathVariable("serviceId") String serviceId,
            @PathVariable("grantId") String grantId,
            @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> payload = safeBody(body);
        ZeroCredentialGuard.validatePayload(payload);
        String reason = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("reason")));
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, tenantHeader);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(tenantHeader, caller);
            Map<String, Object> result = directoryService.revokeGrant(caller, serviceId, grantId, reason);
            publishEvent(caller, "a2a.grant_revoked", grantId, result);
            return ResponseEntity.ok(result);
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/a2a/invocations")
    public ResponseEntity<Map<String, Object>> createInvocation(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestHeader(value = HEADER_IDEMPOTENCY_KEY, required = false) String idempotencyKeyHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> payload = safeBody(body);
        ZeroCredentialGuard.validatePayload(payload);
        String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(requestedTenant, caller);
            Map<String, Object> result = directoryService.createInvocation(caller, idempotencyKeyHeader, payload);
            return ResponseEntity.ok(result);
        }
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/a2a/invocations/{id}")
    public ResponseEntity<Map<String, Object>> getInvocation(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @PathVariable("id") String invocationId) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(requestedTenant, caller);
            return ResponseEntity.ok(directoryService.getInvocation(caller, invocationId));
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/a2a/invocations/{id}/cancel")
    public ResponseEntity<Map<String, Object>> cancelInvocation(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @PathVariable("id") String invocationId,
            @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> payload = safeBody(body);
        ZeroCredentialGuard.validatePayload(payload);
        String reason = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("reason")));
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, tenantHeader);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(tenantHeader, caller);
            return ResponseEntity.ok(directoryService.cancelInvocation(caller, invocationId, reason));
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/a2a/invocations/{id}/complete")
    public ResponseEntity<Map<String, Object>> completeInvocation(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @PathVariable("id") String invocationId,
            @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> payload = safeBody(body);
        ZeroCredentialGuard.validatePayload(payload);
        String summary = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("resultSummary")));
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, tenantHeader);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            assertSameTenantIfExplicit(tenantHeader, caller);
            return ResponseEntity.ok(directoryService.completeInvocation(caller, invocationId, summary));
        }
    }

    // ---- Uniform HTTP Exception Translation ----

    @ExceptionHandler(HarnessA2aDirectoryService.A2aDirectoryException.class)
    public ResponseEntity<Map<String, Object>> handleDirectoryException(
            HarnessA2aDirectoryService.A2aDirectoryException ex) {
        Map<String, Object> body = HarnessCenterSupport.errorBody(ex.getErrorCode(), ex.getMessage());
        body.put("errorCode", ex.getErrorCode());
        if (!ex.getDetails().isEmpty()) {
            body.putAll(ex.getDetails());
        }
        return ResponseEntity.status(ex.getHttpStatus()).body(body);
    }

    @ExceptionHandler(HarnessAuthorizationException.class)
    public ResponseEntity<Map<String, Object>> handleAuthorizationException(HarnessAuthorizationException ex) {
        String code = ex.getErrorCode() == null ? HarnessAuthorizationException.ERROR_FORBIDDEN : ex.getErrorCode();
        int status = HarnessCenterSupport.isUnauthenticatedCode(code) ? 401 : 403;
        Map<String, Object> body = HarnessCenterSupport.errorBody(code, ex.getMessage());
        body.put("errorCode", code);
        return ResponseEntity.status(status).body(body);
    }

    @ExceptionHandler(HarnessValidationException.class)
    public ResponseEntity<Map<String, Object>> handleValidationException(HarnessValidationException ex) {
        String code = ex.getErrorCode() == null ? "VALIDATION_ERROR" : ex.getErrorCode();
        Map<String, Object> body = HarnessCenterSupport.errorBody(code, ex.getMessage());
        body.put("errorCode", code);
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException ex) {
        Map<String, Object> body = HarnessCenterSupport.errorBody("INVALID_ARGUMENT", ex.getMessage());
        body.put("errorCode", "INVALID_ARGUMENT");
        return ResponseEntity.badRequest().body(body);
    }

    // ---- Internal Helpers ----

    private AuthPrincipal authenticateCaller(String authorization,
                                             String nodeIdHeader,
                                             String nodeTokenHeader,
                                             String requestedTenant) {
        String trimmedNodeId = HarnessCenterSupport.trimToNull(nodeIdHeader);
        String trimmedNodeToken = HarnessCenterSupport.trimToNull(nodeTokenHeader);
        if (trimmedNodeId != null || trimmedNodeToken != null) {
            return support.authenticateEdgePrincipal(
                    authorization, trimmedNodeId, trimmedNodeToken, requestedTenant, false);
        }
        String bearer = HarnessCenterSupport.requireBearerToken(authorization);
        return support.authenticateBearer(bearer).principal;
    }

    private static void assertSameTenantIfExplicit(String requestedTenant, AuthPrincipal principal) {
        String explicit = HarnessCenterSupport.trimToNull(requestedTenant);
        if (explicit == null) {
            return;
        }
        String normalized = TenantContext.normalizeTenantId(explicit);
        if (!normalized.equals(principal.getTenantId())) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                    "cross-tenant access denied: principal tenant '" + principal.getTenantId()
                            + "' cannot access target tenant '" + normalized + "'");
        }
    }

    private void publishEvent(AuthPrincipal caller, String eventType, String entityId, Map<String, Object> data) {
        if (support.sseHub != null && caller != null) {
            support.sseHub.publishEvent(caller.getTenantId(), eventType, "A2A_DIRECTORY", entityId, 0L, data);
        }
    }

    private static Map<String, Object> safeBody(Map<String, Object> body) {
        return body == null ? Collections.<String, Object>emptyMap() : body;
    }
}
