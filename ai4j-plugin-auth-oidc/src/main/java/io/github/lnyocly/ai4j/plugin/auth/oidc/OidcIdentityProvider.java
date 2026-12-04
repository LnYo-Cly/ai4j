package io.github.lnyocly.ai4j.plugin.auth.oidc;

import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure Java 8 enterprise OIDC/OAuth2 {@link IdentityProvider} backed by {@link OidcJwtVerifier}
 * with immediate token/subject revocation denylists and claim-driven directory sync.
 */
public final class OidcIdentityProvider implements IdentityProvider {

    public static final String PROVIDER_ID = "auth-oidc";

    private final OidcAuthConfig config;
    private final OidcJwtVerifier verifier;
    private final OidcDirectoryResolver directoryResolver;
    private final Set<String> revokedTokenHashes = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> subjectRevokedBeforeMs = new ConcurrentHashMap<String, Long>();

    public OidcIdentityProvider(OidcAuthConfig config) {
        this(config, new OidcDirectoryResolver());
    }

    public OidcIdentityProvider(OidcAuthConfig config, OidcDirectoryResolver directoryResolver) {
        if (config == null) {
            throw new IllegalArgumentException("OidcAuthConfig is required");
        }
        this.config = config;
        this.verifier = new OidcJwtVerifier(config);
        this.directoryResolver = directoryResolver == null ? new OidcDirectoryResolver() : directoryResolver;
    }

    public OidcDirectoryResolver getDirectoryResolver() {
        return directoryResolver;
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public AuthCapabilityManifest capabilityManifest() {
        String issuer = null;
        String authUrl = null;
        try {
            issuer = verifier.resolveIssuer();
            authUrl = verifier.resolveAuthorizationEndpoint();
        } catch (RuntimeException ignored) {
            issuer = config.getIssuer();
            authUrl = config.getAuthorizationEndpoint();
        }
        return AuthCapabilityManifest.builder()
                .providerId(PROVIDER_ID)
                .displayName("Enterprise OIDC / OAuth2 SSO")
                .authMode(AuthCapabilityManifest.AuthMode.OIDC_SSO)
                .loginSupported(true)
                .logoutSupported(true)
                .tokenRevocationSupported(true)
                .directorySupported(true)
                .multiTenantSupported(true)
                .issuer(issuer)
                .interactiveLoginUrl(authUrl)
                .loginFields(Collections.singletonList("token"))
                .build();
    }

    @Override
    public AuthSession authenticate(AuthCredentials credentials) {
        if (credentials == null || credentials.getToken() == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS,
                    "OIDC JWT token is required in credentials");
        }
        String rawJwt = credentials.getToken();
        OidcJwtVerifier.VerifiedOidcToken verified = verifyInternal(rawJwt);
        if (credentials.getTenantId() != null) {
            String requestedTenant = TenantContext.normalizeTenantId(credentials.getTenantId());
            if (!requestedTenant.equals(verified.getPrincipal().getTenantId())) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                        "OIDC JWT tenant '" + verified.getPrincipal().getTenantId()
                                + "' does not match requested tenant '" + requestedTenant + "'");
            }
        }
        return AuthSession.builder()
                .principal(verified.getPrincipal())
                .accessToken(rawJwt)
                .tokenType("Bearer")
                .sessionId(verified.getJti())
                .issuedAtEpochMs(verified.isIssuedAtClaimPresent()
                        ? verified.getIssuedAtEpochMs()
                        : config.getClock().getAsLong())
                .expiresAtEpochMs(verified.getExpiresAtEpochMs())
                .build();
    }

    @Override
    public AuthPrincipal verifyToken(String token) {
        return verifyInternal(token).getPrincipal();
    }

    @Override
    public void revokeToken(String token) {
        String norm = HarnessSupport.trimToNull(token);
        if (norm != null) {
            revokedTokenHashes.add(HarnessDigests.sha256Hex(norm));
        }
    }

    @Override
    public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normPrincipal = HarnessSupport.requireText(principalId, "principalId");
        long cutoff = config.getClock().getAsLong() + 1_000L;
        subjectRevokedBeforeMs.put(normTenant + "\u0000" + normPrincipal, Long.valueOf(cutoff));
    }

    void clearRevocations() {
        revokedTokenHashes.clear();
        subjectRevokedBeforeMs.clear();
    }

    private OidcJwtVerifier.VerifiedOidcToken verifyInternal(String token) {
        String norm = HarnessSupport.trimToNull(token);
        if (norm == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "OIDC JWT must not be blank");
        }
        if (revokedTokenHashes.contains(HarnessDigests.sha256Hex(norm))) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_TOKEN_REVOKED,
                    "OIDC JWT has been revoked");
        }
        OidcJwtVerifier.VerifiedOidcToken verified = verifier.verify(norm);
        String subjectKey = verified.getPrincipal().getTenantId() + "\u0000" + verified.getPrincipal().getPrincipalId();
        Long cutoff = subjectRevokedBeforeMs.get(subjectKey);
        if (cutoff != null
                && (!verified.isIssuedAtClaimPresent() || verified.getIssuedAtEpochMs() <= cutoff.longValue())) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_TOKEN_REVOKED,
                    "OIDC sessions for principal have been revoked");
        }
        directoryResolver.recordVerifiedToken(verified);
        return verified;
    }
}
