package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.AiHarnessProperties;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.auth.TenantRoleBinding;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Boot 2/3/4-compatible REST controller exposing Hub SSO flows (OIDC PKCE + Beyond/Proxy +
 * single-use code exchange) and {@code TENANT_ADMIN} governance endpoints (SSO settings,
 * built-in team accounts, role handover, safe bootstrap {@code root} deletion, and loaded plugins).
 *
 * <p>Uses zero {@code javax.servlet} or {@code jakarta.servlet} references.</p>
 */
@RestController
public class HubAuthAdminController {

    private final HubManagedIdentityProvider hubAuth;
    private final HubAuthSettingsResolver settingsResolver;
    private final HubSsoFlowService ssoFlowService;
    private final JdbcRbacAuthorizer rbacAuthorizer;
    private final List<IdentityProvider> allProviders;
    private final HubExternalPluginLoader pluginLoader;
    private final String defaultTenantId;

    public HubAuthAdminController(HubManagedIdentityProvider hubAuth,
                                  HubAuthSettingsResolver settingsResolver,
                                  HubSsoFlowService ssoFlowService,
                                  HubExternalPluginLoader pluginLoader,
                                  ObjectProvider<HarnessAuthorizer> authorizerProvider,
                                  ObjectProvider<List<IdentityProvider>> providersProvider,
                                  ObjectProvider<AiHarnessProperties> harnessPropertiesProvider) {
        AiHarnessProperties harnessProps = harnessPropertiesProvider == null
                ? null : harnessPropertiesProvider.getIfAvailable();
        String defaultTenant = harnessProps == null ? TenantContext.DEFAULT_TENANT_ID : harnessProps.getDefaultTenantId();
        HarnessAuthorizer authorizer = authorizerProvider == null ? null : authorizerProvider.getIfAvailable();
        List<IdentityProvider> merged = new ArrayList<IdentityProvider>();
        List<IdentityProvider> springProviders = providersProvider == null ? null : providersProvider.getIfAvailable();
        if (springProviders != null) {
            merged.addAll(springProviders);
        }
        if (pluginLoader != null) {
            merged.addAll(pluginLoader.getIdentityProviders());
        }
        this.hubAuth = hubAuth;
        this.settingsResolver = settingsResolver;
        this.ssoFlowService = ssoFlowService;
        this.rbacAuthorizer = KernelGovernanceGuard.unwrap(authorizer, JdbcRbacAuthorizer.class);
        this.allProviders = Collections.unmodifiableList(merged);
        this.pluginLoader = pluginLoader;
        this.defaultTenantId = TenantContext.normalizeTenantId(defaultTenant);
    }

    // ---- Public Bootstrap Status & Browser/Desktop SSO Endpoints ----

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/admin/bootstrap-status")
    public Map<String, Object> bootstrapStatus(
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam) {
        String tenantId = firstNonBlank(tenantParam, tenantHeader, defaultTenantId);
        return hubAuth.bootstrapStatus(tenantId);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/auth/oidc/authorize")
    public ResponseEntity<Void> oidcAuthorize(
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "client", required = false, defaultValue = "web") String clientMode,
            @RequestParam(value = "redirectUri", required = false) String desktopRedirectUri,
            @RequestParam(value = "state", required = false) String desktopState,
            @RequestHeader(value = "X-Forwarded-Proto", required = false) String fwdProto,
            @RequestHeader(value = "X-Forwarded-Host", required = false) String fwdHost,
            @RequestHeader(value = HttpHeaders.HOST, required = false) String hostHeader,
            UriComponentsBuilder uriBuilder) {
        String callbackBase = resolvePublicOrigin(fwdProto, fwdHost, hostHeader, uriBuilder);
        String target = ssoFlowService.buildOidcAuthorizeUrl(
                tenantParam, clientMode, callbackBase, desktopRedirectUri, desktopState);
        HttpHeaders headers = new HttpHeaders();
        headers.setLocation(URI.create(target));
        return ResponseEntity.status(302).headers(headers).build();
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/auth/oidc/callback")
    public ResponseEntity<String> oidcCallback(
            @RequestParam(value = "code", required = false) String code,
            @RequestParam(value = "state", required = false) String state,
            @RequestParam(value = "error", required = false) String error,
            @RequestParam(value = "error_description", required = false) String errorDesc) {
        HubSsoFlowService.CallbackOutcome outcome = ssoFlowService.handleOidcCallback(code, state, error, errorDesc);
        if (outcome.desktop) {
            String html = HubSsoFlowService.renderDesktopHandoffHtml(
                    outcome.oneTimeCode, outcome.desktopRedirectUri, outcome.desktopState);
            return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(html);
        }
        String redirect = "/?sso_code=" + urlEncode(outcome.oneTimeCode) + "&tenantId=" + urlEncode(outcome.tenantId);
        HttpHeaders headers = new HttpHeaders();
        headers.setLocation(URI.create(redirect));
        return ResponseEntity.status(302).headers(headers).build();
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/auth/sso/exchange")
    public AuthSession exchangeSsoCode(@RequestBody(required = false) Map<String, Object> body) {
        String code = body == null ? null : asString(body.get("code"));
        return ssoFlowService.exchangeOneTimeCode(code);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/auth/proxy/session")
    public ResponseEntity<?> proxySessionGet(
            @RequestHeader Map<String, String> headers,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "client", required = false, defaultValue = "web") String clientMode,
            @RequestParam(value = "redirectUri", required = false) String desktopRedirectUri,
            @RequestParam(value = "state", required = false) String desktopState) {
        HubSsoFlowService.ProxyOutcome outcome = ssoFlowService.exchangeTrustedProxy(
                tenantParam, headers, clientMode, desktopRedirectUri, desktopState);
        if (outcome.desktop) {
            String html = HubSsoFlowService.renderDesktopHandoffHtml(
                    outcome.oneTimeCode, outcome.desktopRedirectUri, outcome.desktopState);
            return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(html);
        }
        return ResponseEntity.ok(outcome.session);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/auth/proxy/session")
    public AuthSession proxySessionPost(
            @RequestHeader Map<String, String> headers,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestBody(required = false) Map<String, Object> body) {
        String reqTenant = firstNonBlank(tenantParam, body == null ? null : asString(body.get("tenantId")), null);
        return ssoFlowService.exchangeTrustedProxy(reqTenant, headers, "web", null, null).session;
    }

    // ---- TENANT_ADMIN Governance Endpoints ----

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/admin/auth/config")
    public Map<String, Object> getAuthConfig(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam) {
        AuthPrincipal admin = requireTenantAdmin(authorization, firstNonBlank(tenantParam, tenantHeader, null));
        try (AuthContext.Scope ignored = AuthContext.open(admin)) {
            return settingsResolver.resolve(admin.getTenantId()).toSanitizedAdminView(admin.getTenantId());
        }
    }

    @PutMapping("${ai4j.harness.web.base-path:/api/harness}/admin/auth/config")
    public Map<String, Object> updateAuthConfig(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        String reqTenant = firstNonBlank(body == null ? null : asString(body.get("tenantId")), tenantHeader, null);
        AuthPrincipal admin = requireTenantAdmin(authorization, reqTenant);
        try (AuthContext.Scope ignored = AuthContext.open(admin)) {
            HubAuthModels.HubAuthSettings saved = settingsResolver.update(admin.getTenantId(), body);
            return saved.toSanitizedAdminView(admin.getTenantId());
        }
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/admin/auth/plugins")
    public Map<String, Object> listAuthPlugins(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader) {
        AuthPrincipal admin = requireTenantAdmin(authorization, tenantHeader);
        try (AuthContext.Scope ignored = AuthContext.open(admin)) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("pluginsDir", pluginLoader == null || pluginLoader.getPluginsDir() == null
                    ? "" : pluginLoader.getPluginsDir().toString());
            out.put("plugins", pluginLoader == null ? Collections.emptyList() : pluginLoader.getPluginSummaries());
            return out;
        }
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/admin/accounts")
    public Map<String, Object> listAccounts(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam) {
        AuthPrincipal admin = requireTenantAdmin(authorization, firstNonBlank(tenantParam, tenantHeader, null));
        try (AuthContext.Scope ignored = AuthContext.open(admin)) {
            String tid = admin.getTenantId();
            List<Map<String, Object>> accounts = new ArrayList<Map<String, Object>>();
            for (HubAuthModels.HubAccountRecord rec : hubAuth.listAccounts(tid)) {
                accounts.add(rec.toPublicView());
            }
            List<Map<String, Object>> roleBindings = new ArrayList<Map<String, Object>>();
            if (rbacAuthorizer != null) {
                for (TenantRoleBinding b : rbacAuthorizer.listTenantBindings(tid)) {
                    Map<String, Object> item = new LinkedHashMap<String, Object>();
                    item.put("principalId", b.getPrincipalId());
                    item.put("role", b.getRole() == null ? null : b.getRole().name());
                    item.put("departmentId", b.getDepartmentId());
                    item.put("grantedBy", b.getGrantedBy());
                    item.put("grantedAtEpochMs", Long.valueOf(b.getGrantedAtEpochMs()));
                    roleBindings.add(item);
                }
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("tenantId", tid);
            out.put("accounts", accounts);
            out.put("tenantRoles", roleBindings);
            out.putAll(hubAuth.bootstrapStatus(tid));
            return out;
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/admin/accounts")
    public Map<String, Object> createOrUpdateAccount(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("account payload is required");
        }
        String reqTenant = firstNonBlank(asString(body.get("tenantId")), tenantHeader, null);
        AuthPrincipal admin = requireTenantAdmin(authorization, reqTenant);
        try (AuthContext.Scope ignored = AuthContext.open(admin)) {
            Set<TenantRole> roles = parseRoles(body.get("roles"), body.get("role"));
            boolean active = body.get("active") == null || !"false".equalsIgnoreCase(String.valueOf(body.get("active")).trim());
            HubAuthModels.HubAccountRecord saved = hubAuth.upsertAccount(
                    admin.getTenantId(),
                    asString(body.get("principalId")),
                    asString(body.get("username")),
                    asString(body.get("displayName")),
                    asString(body.get("email")),
                    body.get("password") == null ? null : String.valueOf(body.get("password")),
                    roles,
                    active,
                    admin.getPrincipalId());
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("account", saved.toPublicView());
            out.put("canDeleteRoot", hubAuth.bootstrapStatus(admin.getTenantId()).get("canDeleteRoot"));
            return out;
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/admin/roles/grant")
    public Map<String, Object> grantTenantRole(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("role grant payload is required");
        }
        String reqTenant = firstNonBlank(asString(body.get("tenantId")), tenantHeader, null);
        AuthPrincipal admin = requireTenantAdmin(authorization, reqTenant);
        try (AuthContext.Scope ignored = AuthContext.open(admin)) {
            String targetPrincipal = HarnessSupport.requireText(asString(body.get("principalId")), "principalId");
            TenantRole role = parseSingleRole(asString(body.get("role")));
            String departmentId = HarnessSupport.trimToNull(asString(body.get("departmentId")));
            if (rbacAuthorizer == null) {
                throw new HarnessValidationException("RBAC authorizer is not configured");
            }
            TenantRoleBinding binding = rbacAuthorizer.grantRole(
                    admin.getTenantId(), targetPrincipal, role, departmentId, admin.getPrincipalId());
            hubAuth.invalidatePrincipalCache(admin.getTenantId(), targetPrincipal);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("granted", Boolean.TRUE);
            out.put("principalId", binding.getPrincipalId());
            out.put("role", binding.getRole().name());
            out.putAll(hubAuth.bootstrapStatus(admin.getTenantId()));
            return out;
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/admin/roles/revoke")
    public Map<String, Object> revokeTenantRole(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("role revoke payload is required");
        }
        String reqTenant = firstNonBlank(asString(body.get("tenantId")), tenantHeader, null);
        AuthPrincipal admin = requireTenantAdmin(authorization, reqTenant);
        try (AuthContext.Scope ignored = AuthContext.open(admin)) {
            String targetPrincipal = HarnessSupport.requireText(asString(body.get("principalId")), "principalId");
            TenantRole role = parseSingleRole(asString(body.get("role")));
            if (rbacAuthorizer == null) {
                throw new HarnessValidationException("RBAC authorizer is not configured");
            }
            if (role == TenantRole.TENANT_ADMIN) {
                Set<String> remaining = new java.util.LinkedHashSet<String>(hubAuth.listNonRootTenantAdminIds(admin.getTenantId()));
                remaining.remove(targetPrincipal);
                boolean rootStillActive = Boolean.TRUE.equals(hubAuth.bootstrapStatus(admin.getTenantId()).get("rootActive"));
                if (remaining.isEmpty() && (!rootStillActive || HubManagedIdentityProvider.ROOT_PRINCIPAL_ID.equals(targetPrincipal))) {
                    throw new HarnessConflictException(
                            HubManagedIdentityProvider.ERROR_LAST_ADMIN_PROTECTED,
                            "Cannot revoke TENANT_ADMIN from the last active tenant administrator");
                }
            }
            boolean revoked = rbacAuthorizer.revokeRole(admin.getTenantId(), targetPrincipal, role);
            hubAuth.invalidatePrincipalCache(admin.getTenantId(), targetPrincipal);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("revoked", Boolean.valueOf(revoked));
            out.put("principalId", targetPrincipal);
            out.put("role", role.name());
            return out;
        }
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/admin/root/delete")
    public Map<String, Object> deleteBootstrapRoot(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) Map<String, Object> body) {
        String reqTenant = firstNonBlank(body == null ? null : asString(body.get("tenantId")), tenantHeader, null);
        AuthPrincipal admin = requireTenantAdmin(authorization, reqTenant);
        try (AuthContext.Scope ignored = AuthContext.open(admin)) {
            return hubAuth.deleteBootstrapRoot(admin.getTenantId(), admin.getPrincipalId());
        }
    }

    // ---- Uniform HTTP Exception Translation (Boot 2/3/4 safe) ----

    @ExceptionHandler(HarnessAuthorizationException.class)
    public ResponseEntity<Map<String, Object>> handleAuthError(HarnessAuthorizationException ex) {
        String code = ex.getErrorCode() == null ? HarnessAuthorizationException.ERROR_FORBIDDEN : ex.getErrorCode();
        int status = (HarnessAuthorizationException.ERROR_UNAUTHENTICATED.equals(code)
                || HarnessAuthorizationException.ERROR_INVALID_TOKEN.equals(code)
                || HarnessAuthorizationException.ERROR_TOKEN_EXPIRED.equals(code)
                || HarnessAuthorizationException.ERROR_TOKEN_REVOKED.equals(code)
                || HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS.equals(code)) ? 401 : 403;
        return ResponseEntity.status(status).body(errorBody(code, ex.getMessage()));
    }

    @ExceptionHandler(HarnessConflictException.class)
    public ResponseEntity<Map<String, Object>> handleConflict(HarnessConflictException ex) {
        String code = ex.getErrorCode() == null ? "CONFLICT" : ex.getErrorCode();
        return ResponseEntity.status(409).body(errorBody(code, ex.getMessage()));
    }

    @ExceptionHandler(HarnessValidationException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(HarnessValidationException ex) {
        String code = ex.getErrorCode() == null ? "VALIDATION_ERROR" : ex.getErrorCode();
        return ResponseEntity.status(400).body(errorBody(code, ex.getMessage()));
    }

    // ---- Internal Auth Helpers ----

    private AuthPrincipal requireTenantAdmin(String authorization, String requestedTenant) {
        String token = extractBearerToken(authorization);
        AuthPrincipal principal = verifyBearerAcrossProviders(token);
        String explicitTenant = HarnessSupport.trimToNull(requestedTenant);
        if (explicitTenant != null && !TenantContext.normalizeTenantId(explicitTenant).equals(principal.getTenantId())) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED, "cross-tenant admin access denied");
        }
        boolean isAdmin = principal.hasRole(TenantRole.TENANT_ADMIN)
                || (rbacAuthorizer != null && rbacAuthorizer.isTenantAdmin(principal.getTenantId(), principal));
        if (!isAdmin) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_FORBIDDEN, "TENANT_ADMIN role is required");
        }
        return principal;
    }

    private AuthPrincipal verifyBearerAcrossProviders(String token) {
        HarnessAuthorizationException lastErr = null;
        for (IdentityProvider p : allProviders) {
            if (p == null) {
                continue;
            }
            try {
                AuthPrincipal principal = p.verifyToken(token);
                if (principal != null) {
                    return principal;
                }
            } catch (HarnessAuthorizationException ex) {
                lastErr = ex;
                if (HarnessAuthorizationException.ERROR_TOKEN_REVOKED.equals(ex.getErrorCode())
                        || HarnessAuthorizationException.ERROR_TOKEN_EXPIRED.equals(ex.getErrorCode())) {
                    throw ex;
                }
            }
        }
        if (lastErr != null) {
            throw lastErr;
        }
        throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_INVALID_TOKEN, "invalid Bearer token");
    }

    private static String extractBearerToken(String authorization) {
        String raw = HarnessSupport.trimToNull(authorization);
        if (raw == null || raw.length() <= 7 || !raw.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED, "Authorization Bearer token is required");
        }
        String token = HarnessSupport.trimToNull(raw.substring(7));
        if (token == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED, "Authorization Bearer token is required");
        }
        return token;
    }

    private static String resolvePublicOrigin(String fwdProto,
                                              String fwdHost,
                                              String hostHeader,
                                              UriComponentsBuilder uriBuilder) {
        String proto = HarnessSupport.trimToNull(fwdProto);
        String host = HarnessSupport.trimToNull(fwdHost);
        if (host == null) {
            host = HarnessSupport.trimToNull(hostHeader);
        }
        if (host != null) {
            String scheme = proto != null ? proto.split(",")[0].trim() : "http";
            return scheme + "://" + host.split(",")[0].trim();
        }
        if (uriBuilder != null) {
            URI built = uriBuilder.replacePath("").replaceQuery(null).build().toUri();
            if (built.getScheme() != null && built.getAuthority() != null) {
                return built.getScheme() + "://" + built.getAuthority();
            }
        }
        return "http://127.0.0.1:8080";
    }

    private static Set<TenantRole> parseRoles(Object rolesObj, Object singleRoleObj) {
        Set<TenantRole> out = EnumSet.noneOf(TenantRole.class);
        if (rolesObj instanceof Iterable) {
            for (Object item : (Iterable<?>) rolesObj) {
                if (item != null) {
                    out.add(parseSingleRole(String.valueOf(item)));
                }
            }
        } else if (rolesObj instanceof String && !((String) rolesObj).trim().isEmpty()) {
            for (String token : HubAuthSettingsResolver.parseCsv((String) rolesObj)) {
                out.add(parseSingleRole(token));
            }
        }
        if (out.isEmpty() && singleRoleObj != null && !String.valueOf(singleRoleObj).trim().isEmpty()) {
            out.add(parseSingleRole(String.valueOf(singleRoleObj)));
        }
        return out;
    }

    private static TenantRole parseSingleRole(String raw) {
        String norm = HarnessSupport.requireText(raw, "role").toUpperCase(Locale.ROOT);
        try {
            return TenantRole.valueOf(norm);
        } catch (IllegalArgumentException ex) {
            throw new HarnessValidationException("invalid tenant role: " + raw);
        }
    }

    private static Map<String, Object> errorBody(String code, String message) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("errorCode", code);
        out.put("message", message == null ? code : message);
        return out;
    }

    private static String firstNonBlank(String a, String b, String c) {
        String t1 = HarnessSupport.trimToNull(a);
        if (t1 != null) {
            return t1;
        }
        String t2 = HarnessSupport.trimToNull(b);
        return t2 != null ? t2 : HarnessSupport.trimToNull(c);
    }

    private static String asString(Object value) {
        return value == null ? null : HarnessSupport.trimToNull(String.valueOf(value));
    }

    private static String urlEncode(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, "UTF-8");
        } catch (UnsupportedEncodingException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
