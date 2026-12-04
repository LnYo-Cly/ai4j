package io.github.lnyocly.ai4j.plugin.auth.satoken;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.parameter.SaLoginParameter;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure Java 8 {@link IdentityProvider} backed by {@code cn.dev33:sa-token-core:1.44.0}
 * (zero Spring / Servlet dependencies).
 *
 * <p>Supports multi-tenant login isolation (via tenant-prefixed Sa-Token loginId),
 * multi-device token issuance, per-token revocation, per-tenant/principal/device kickout,
 * and worker-node token issuance/revocation.</p>
 */
public final class SaTokenIdentityProvider implements IdentityProvider, AutoCloseable {

    public static final String PROVIDER_ID = "auth-satoken";
    /** Injective delimiter strictly outside {@link TenantContext} SAFE_TENANT_ID ([A-Za-z0-9._:-]+). */
    private static final String LOGIN_ID_SEPARATOR = "|";
    private static final String ATTR_PRINCIPAL_JSON = "ai4j.principal.json";
    private static final String DEFAULT_DEVICE = "default";

    private final SaTokenAuthConfig config;
    private final StpLogic stpLogic;
    private final Set<String> explicitlyRevokedTokenHashes = ConcurrentHashMap.newKeySet();

    public SaTokenIdentityProvider(SaTokenAuthConfig config) {
        this.config = config == null ? SaTokenAuthConfig.defaults() : config;
        if (this.config.getSaTokenDao() != null) {
            SaManager.setSaTokenDao(this.config.getSaTokenDao());
        }
        SaTokenConfig saConfig = new SaTokenConfig();
        saConfig.setIsPrint(false);
        saConfig.setIsLog(false);
        saConfig.setIsConcurrent(true);
        saConfig.setIsShare(false);
        saConfig.setTokenStyle(this.config.getTokenStyle());
        saConfig.setTimeout(this.config.getTokenTimeoutSeconds());
        saConfig.setActiveTimeout(this.config.getActiveTimeoutSeconds());
        this.stpLogic = new StpLogic(this.config.getLoginType());
        this.stpLogic.setConfig(saConfig);
    }

    public StpLogic getStpLogic() {
        return stpLogic;
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public AuthCapabilityManifest capabilityManifest() {
        return AuthCapabilityManifest.builder()
                .providerId(PROVIDER_ID)
                .displayName("Sa-Token Multi-Tenant Auth")
                .authMode(AuthCapabilityManifest.AuthMode.PASSWORD_TOKEN)
                .loginSupported(true)
                .logoutSupported(true)
                .tokenRevocationSupported(true)
                .directorySupported(true)
                .multiTenantSupported(true)
                .loginFields(Arrays.asList("tenantId", "username", "password"))
                .metadata("loginType", config.getLoginType())
                .build();
    }

    @Override
    public AuthSession authenticate(AuthCredentials credentials) {
        if (credentials == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS,
                    "credentials are required");
        }
        if (credentials.getType() == AuthCredentials.Type.BEARER_TOKEN && credentials.getToken() != null) {
            AuthPrincipal principal = verifyToken(credentials.getToken());
            return AuthSession.builder()
                    .principal(principal)
                    .accessToken(credentials.getToken())
                    .tokenType("Bearer")
                    .issuedAtEpochMs(principal.getAuthenticatedAtEpochMs())
                    .expiresAtEpochMs(principal.getExpiresAtEpochMs())
                    .build();
        }
        String tenantId = TenantContext.normalizeTenantId(credentials.getTenantId());
        String username = HarnessSupport.trimToNull(credentials.getUsername());
        String password = credentials.getPassword();
        if (username == null || password == null || password.isEmpty()) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS,
                    "username and password are required");
        }
        Optional<AuthPrincipal> matched = config.getAccountStore().verifyPassword(tenantId, username, password);
        if (!matched.isPresent()) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS,
                    "invalid username or password for tenant '" + tenantId + "'");
        }
        String device = HarnessSupport.trimToNull(credentials.getDeviceId());
        if (device == null) {
            device = DEFAULT_DEVICE;
        }
        return createSession(matched.get(), device, config.getTokenTimeoutSeconds());
    }

    /**
     * Issues a Sa-Token backed {@link TenantRole#WORKER_NODE} session bound to {@code (tenantId, nodeId)}
     * so worker tokens can be revoked immediately by node or tenant.
     */
    public AuthSession issueNodeToken(String tenantId, String nodeId, long ttlSeconds) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normNodeId = HarnessSupport.requireText(nodeId, "nodeId");
        long effectiveTtl = ttlSeconds > 0L ? ttlSeconds : config.getTokenTimeoutSeconds();
        AuthPrincipal nodePrincipal = AuthPrincipal.builder()
                .principalId("node:" + normNodeId)
                .tenantId(normTenant)
                .displayName(normNodeId)
                .nodeId(normNodeId)
                .authProvider(PROVIDER_ID)
                .role(TenantRole.WORKER_NODE)
                .build();
        return createSession(nodePrincipal, "worker:" + normNodeId, effectiveTtl);
    }

    /** Immediately revokes all Sa-Token sessions for the given worker node in {@code tenantId}. */
    public void revokeNodeToken(String tenantId, String nodeId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normNodeId = HarnessSupport.requireText(nodeId, "nodeId");
        revokeSubjectSessions(normTenant, "node:" + normNodeId, "worker:" + normNodeId);
    }

    @Override
    public AuthPrincipal verifyToken(String token) {
        String normToken = HarnessSupport.trimToNull(token);
        if (normToken == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "Sa-Token value must not be blank");
        }
        if (explicitlyRevokedTokenHashes.contains(HarnessDigests.sha256Hex(normToken))) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_TOKEN_REVOKED,
                    "Sa-Token has been revoked");
        }
        Object rawLoginId = stpLogic.getLoginIdByToken(normToken);
        if (rawLoginId == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "Sa-Token is invalid or expired");
        }
        String loginId = String.valueOf(rawLoginId);
        if ("-3".equals(loginId)) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_TOKEN_EXPIRED,
                    "Sa-Token has expired");
        }
        if ("-4".equals(loginId) || "-5".equals(loginId) || "-6".equals(loginId)) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_TOKEN_REVOKED,
                    "Sa-Token session was kicked out or revoked");
        }
        if ("-1".equals(loginId) || "-2".equals(loginId) || "-7".equals(loginId)) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "Sa-Token is not active");
        }

        int sep = loginId.indexOf(LOGIN_ID_SEPARATOR);
        if (sep <= 0 || sep + LOGIN_ID_SEPARATOR.length() >= loginId.length()) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "Sa-Token loginId lacks tenant namespace");
        }
        String tenantId = TenantContext.normalizeTenantId(loginId.substring(0, sep));
        String principalId = loginId.substring(sep + LOGIN_ID_SEPARATOR.length());

        SaSession tokenSession = stpLogic.getTokenSessionByToken(normToken, false);
        if (tokenSession != null) {
            Object json = tokenSession.get(ATTR_PRINCIPAL_JSON);
            if (json instanceof String) {
                AuthPrincipal restored = deserializePrincipal((String) json);
                if (restored != null) {
                    if (!tenantId.equals(restored.getTenantId()) || !principalId.equals(restored.getPrincipalId())) {
                        throw new HarnessAuthorizationException(
                                HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                                "token session principal does not match Sa-Token loginId");
                    }
                    if (restored.isExpired(HarnessSupport.now())) {
                        throw new HarnessAuthorizationException(
                                HarnessAuthorizationException.ERROR_TOKEN_EXPIRED,
                                "Sa-Token session has expired");
                    }
                    return restored;
                }
            }
        }

        Optional<AuthPrincipal> lookedUp = config.getAccountStore().findPrincipal(tenantId, principalId);
        if (lookedUp.isPresent()) {
            return lookedUp.get();
        }
        throw new HarnessAuthorizationException(
                HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                "principal session metadata not found for token");
    }

    @Override
    public void revokeToken(String token) {
        String normToken = HarnessSupport.trimToNull(token);
        if (normToken == null) {
            return;
        }
        explicitlyRevokedTokenHashes.add(HarnessDigests.sha256Hex(normToken));
        stpLogic.logoutByTokenValue(normToken);
    }

    @Override
    public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normPrincipal = HarnessSupport.requireText(principalId, "principalId");
        String loginId = buildLoginId(normTenant, normPrincipal);
        String normDevice = HarnessSupport.trimToNull(deviceId);
        List<String> tokens = normDevice == null
                ? stpLogic.getTokenValueListByLoginId(loginId)
                : stpLogic.getTokenValueListByLoginId(loginId, normDevice);
        if (tokens != null) {
            for (String token : tokens) {
                if (token != null && !token.trim().isEmpty()) {
                    explicitlyRevokedTokenHashes.add(HarnessDigests.sha256Hex(token.trim()));
                }
            }
        }
        if (normDevice == null) {
            stpLogic.kickout(loginId);
        } else {
            stpLogic.kickout(loginId, normDevice);
        }
    }

    @Override
    public void close() {
        explicitlyRevokedTokenHashes.clear();
        SaTokenDao dao = config.getSaTokenDao();
        if (dao != null) {
            dao.destroy();
        }
    }

    private AuthSession createSession(AuthPrincipal basePrincipal, String deviceType, long timeoutSeconds) {
        long now = HarnessSupport.now();
        long expiresAt = timeoutSeconds > 0L ? now + timeoutSeconds * 1000L : 0L;
        AuthPrincipal stamped = basePrincipal.toBuilder()
                .authProvider(PROVIDER_ID)
                .authenticatedAtEpochMs(now)
                .expiresAtEpochMs(expiresAt)
                .build();
        String loginId = buildLoginId(stamped.getTenantId(), stamped.getPrincipalId());
        SaLoginParameter params = SaLoginParameter.create()
                .setDeviceType(deviceType)
                .setTimeout(timeoutSeconds)
                .setIsConcurrent(true)
                .setIsShare(false);
        String token = stpLogic.createLoginSession(loginId, params);
        explicitlyRevokedTokenHashes.remove(HarnessDigests.sha256Hex(token));
        SaSession tokenSession = stpLogic.getTokenSessionByToken(token, true);
        tokenSession.set(ATTR_PRINCIPAL_JSON, serializePrincipal(stamped));

        return AuthSession.builder()
                .principal(stamped)
                .accessToken(token)
                .tokenType("Bearer")
                .sessionId(tokenSession.getId())
                .issuedAtEpochMs(now)
                .expiresAtEpochMs(expiresAt)
                .metadata("deviceType", deviceType)
                .metadata("loginType", config.getLoginType())
                .build();
    }

    private static String buildLoginId(String tenantId, String principalId) {
        return tenantId + LOGIN_ID_SEPARATOR + principalId;
    }

    private static String serializePrincipal(AuthPrincipal principal) {
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("principalId", principal.getPrincipalId());
        data.put("tenantId", principal.getTenantId());
        data.put("displayName", principal.getDisplayName());
        data.put("email", principal.getEmail());
        data.put("departmentId", principal.getDepartmentId());
        data.put("departmentPath", principal.getDepartmentPath());
        data.put("nodeId", principal.getNodeId());
        data.put("authProvider", principal.getAuthProvider());
        List<String> roleNames = new ArrayList<String>();
        for (TenantRole role : principal.getRoles()) {
            roleNames.add(role.name());
        }
        data.put("roles", roleNames);
        data.put("attributes", principal.getAttributes());
        data.put("authenticatedAtEpochMs", Long.valueOf(principal.getAuthenticatedAtEpochMs()));
        data.put("expiresAtEpochMs", Long.valueOf(principal.getExpiresAtEpochMs()));
        return HarnessJson.toJson(data);
    }

    @SuppressWarnings("unchecked")
    private static AuthPrincipal deserializePrincipal(String json) {
        Map<String, Object> data = HarnessJson.parseMap(json);
        if (data == null) {
            return null;
        }
        AuthPrincipal.Builder builder = AuthPrincipal.builder()
                .principalId(stringValue(data.get("principalId")))
                .tenantId(stringValue(data.get("tenantId")))
                .displayName(stringValue(data.get("displayName")))
                .email(stringValue(data.get("email")))
                .departmentId(stringValue(data.get("departmentId")))
                .departmentPath(stringValue(data.get("departmentPath")))
                .nodeId(stringValue(data.get("nodeId")))
                .authProvider(stringValue(data.get("authProvider")))
                .authenticatedAtEpochMs(longValue(data.get("authenticatedAtEpochMs")))
                .expiresAtEpochMs(longValue(data.get("expiresAtEpochMs")));
        Object rawRoles = data.get("roles");
        if (rawRoles instanceof List) {
            for (Object item : (List<Object>) rawRoles) {
                TenantRole role = TenantRole.fromName(stringValue(item));
                if (role != null) {
                    builder.role(role);
                }
            }
        }
        Object rawAttrs = data.get("attributes");
        if (rawAttrs instanceof Map) {
            builder.attributes((Map<String, Object>) rawAttrs);
        }
        return builder.build();
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static long longValue(Object value) {
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        return 0L;
    }
}
