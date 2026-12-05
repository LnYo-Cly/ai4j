package io.github.lnyocly.ai4j.harness.auth;

/**
 * Pure Java 8 SPI for authentication, token verification, and session revocation.
 *
 * <p>Implementations live in pluggable modules ({@code auth-local}, {@code auth-satoken},
 * {@code auth-oidc}, or enterprise custom plugins) with zero security-framework coupling
 * in {@code ai4j-harness}.</p>
 */
public interface IdentityProvider {

    /** Stable identifier of this provider (e.g. {@code auth-local}, {@code auth-satoken}, {@code auth-oidc}). */
    String providerId();

    /** Advertises supported login flows and capabilities for control-plane discovery. */
    AuthCapabilityManifest capabilityManifest();

    /**
     * Authenticates supplied credentials and returns an {@link AuthSession} carrying
     * the verified {@link AuthPrincipal} and access token.
     */
    AuthSession authenticate(AuthCredentials credentials);

    /**
     * Verifies a bearer/session/JWT token and returns its {@link AuthPrincipal}.
     * Implementations MUST throw {@link HarnessAuthorizationException} when invalid, expired, or revoked.
     */
    AuthPrincipal verifyToken(String token);

    /** Immediately revokes a single token/session when supported. */
    void revokeToken(String token);

    /**
     * Immediately revokes sessions for {@code principalId} in {@code tenantId}.
     * When {@code deviceId} is {@code null} or blank, all devices/sessions for that principal in the tenant are revoked.
     */
    void revokeSubjectSessions(String tenantId, String principalId, String deviceId);
}
