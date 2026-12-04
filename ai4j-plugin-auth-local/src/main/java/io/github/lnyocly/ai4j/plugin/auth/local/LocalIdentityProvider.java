package io.github.lnyocly.ai4j.plugin.auth.local;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Zero-configuration local single-owner {@link IdentityProvider} for single-machine Studio &amp; SDK runs.
 */
public final class LocalIdentityProvider implements IdentityProvider {

    public static final String PROVIDER_ID = "auth-local";

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final LocalAuthConfig config;
    private final Map<String, LocalSessionEntry> activeSessions = new ConcurrentHashMap<String, LocalSessionEntry>();
    private final Set<String> revokedTokens = ConcurrentHashMap.newKeySet();

    public LocalIdentityProvider() {
        this(LocalAuthConfig.defaults());
    }

    public LocalIdentityProvider(LocalAuthConfig config) {
        this.config = config == null ? LocalAuthConfig.defaults() : config;
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public AuthCapabilityManifest capabilityManifest() {
        AuthCapabilityManifest.Builder builder = AuthCapabilityManifest.builder()
                .providerId(PROVIDER_ID)
                .displayName("Local Single Owner")
                .authMode(AuthCapabilityManifest.AuthMode.LOCAL_SINGLE_OWNER)
                .loginSupported(true)
                .logoutSupported(true)
                .tokenRevocationSupported(true)
                .directorySupported(true)
                .multiTenantSupported(false);
        if (config.getStaticToken() != null) {
            builder.loginField("token");
        }
        return builder.build();
    }

    @Override
    public AuthSession authenticate(AuthCredentials credentials) {
        AuthCredentials effective = credentials == null ? AuthCredentials.local() : credentials;
        if (effective.getTenantId() != null) {
            String requestedTenant = TenantContext.normalizeTenantId(effective.getTenantId());
            if (!config.getTenantId().equals(requestedTenant)) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                        "auth-local is bound to tenant '" + config.getTenantId()
                                + "' and rejects tenant '" + requestedTenant + "'");
            }
        }
        if (config.getStaticToken() != null) {
            String providedToken = effective.getToken();
            if (providedToken == null || !constantTimeEquals(config.getStaticToken(), providedToken)) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS,
                        "invalid local authentication token");
            }
        }
        long now = HarnessSupport.now();
        AuthPrincipal principal = buildOwnerPrincipal(now);
        String token = config.getStaticToken() != null ? config.getStaticToken() : generateToken();
        String deviceId = effective.getDeviceId() == null ? "local" : effective.getDeviceId();
        String sessionId = "loc_sess_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        revokedTokens.remove(token);
        activeSessions.put(token, new LocalSessionEntry(principal, deviceId, sessionId));
        return AuthSession.builder()
                .principal(principal)
                .accessToken(token)
                .tokenType("Bearer")
                .sessionId(sessionId)
                .issuedAtEpochMs(now)
                .expiresAtEpochMs(0L)
                .build();
    }

    @Override
    public AuthPrincipal verifyToken(String token) {
        String normalized = HarnessSupport.trimToNull(token);
        if (normalized == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "local token must not be blank");
        }
        if (revokedTokens.contains(normalized)) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_TOKEN_REVOKED,
                    "local token has been revoked");
        }
        LocalSessionEntry entry = activeSessions.get(normalized);
        if (entry != null) {
            return entry.principal;
        }
        if (config.getStaticToken() != null && constantTimeEquals(config.getStaticToken(), normalized)) {
            return buildOwnerPrincipal(HarnessSupport.now());
        }
        throw new HarnessAuthorizationException(
                HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                "unrecognized local session token");
    }

    @Override
    public void revokeToken(String token) {
        String normalized = HarnessSupport.trimToNull(token);
        if (normalized == null) {
            return;
        }
        activeSessions.remove(normalized);
        revokedTokens.add(normalized);
    }

    @Override
    public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        if (!config.getTenantId().equals(normTenant)) {
            return;
        }
        String normPrincipal = HarnessSupport.trimToNull(principalId);
        String normDevice = HarnessSupport.trimToNull(deviceId);
        Iterator<Map.Entry<String, LocalSessionEntry>> it = activeSessions.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, LocalSessionEntry> entry = it.next();
            LocalSessionEntry session = entry.getValue();
            boolean matchesPrincipal = normPrincipal == null
                    || normPrincipal.equals(session.principal.getPrincipalId());
            boolean matchesDevice = normDevice == null || normDevice.equals(session.deviceId);
            if (matchesPrincipal && matchesDevice) {
                revokedTokens.add(entry.getKey());
                it.remove();
            }
        }
    }

    public AuthPrincipal defaultOwnerPrincipal() {
        return buildOwnerPrincipal(HarnessSupport.now());
    }

    void clearSessions() {
        activeSessions.clear();
        revokedTokens.clear();
    }

    private AuthPrincipal buildOwnerPrincipal(long now) {
        return AuthPrincipal.builder()
                .principalId(config.getOwnerPrincipalId())
                .tenantId(config.getTenantId())
                .displayName(config.getOwnerDisplayName())
                .email(config.getOwnerEmail())
                .departmentId(config.getDepartmentId())
                .departmentPath("/" + config.getDepartmentId())
                .authProvider(PROVIDER_ID)
                .role(TenantRole.TENANT_ADMIN)
                .role(TenantRole.WORK_OWNER)
                .authenticatedAtEpochMs(now)
                .build();
    }

    private static String generateToken() {
        byte[] bytes = new byte[24];
        SECURE_RANDOM.nextBytes(bytes);
        return "loc_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    private static final class LocalSessionEntry {
        private final AuthPrincipal principal;
        private final String deviceId;
        private final String sessionId;

        private LocalSessionEntry(AuthPrincipal principal, String deviceId, String sessionId) {
            this.principal = principal;
            this.deviceId = deviceId;
            this.sessionId = sessionId;
        }
    }
}
