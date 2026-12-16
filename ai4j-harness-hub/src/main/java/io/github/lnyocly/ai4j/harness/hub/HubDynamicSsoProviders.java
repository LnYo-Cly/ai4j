package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;

import java.util.Collections;

/**
 * Dynamic {@link IdentityProvider} descriptors that reflect live DB/env OIDC &amp; Beyond/Proxy
 * settings in {@code GET /api/auth/methods} with zero server restart.
 */
final class HubDynamicSsoProviders {

    private HubDynamicSsoProviders() {
    }

    static final class DynamicOidcProvider implements IdentityProvider {
        static final String PROVIDER_ID = "auth-hub-oidc";

        private final HubAuthSettingsResolver resolver;
        private final String defaultTenantId;
        private final String webBasePath;

        DynamicOidcProvider(HubAuthSettingsResolver resolver, String defaultTenantId, String webBasePath) {
            this.resolver = resolver;
            this.defaultTenantId = TenantContext.normalizeTenantId(defaultTenantId);
            this.webBasePath = webBasePath == null || webBasePath.trim().isEmpty() ? "/api/harness" : webBasePath.trim();
        }

        @Override
        public String providerId() {
            return PROVIDER_ID;
        }

        @Override
        public AuthCapabilityManifest capabilityManifest() {
            HubAuthModels.HubAuthSettings s = resolver.resolve(defaultTenantId);
            if (!s.oidcEnabled) {
                return null;
            }
            return AuthCapabilityManifest.builder()
                    .providerId(PROVIDER_ID)
                    .displayName(s.oidcDisplayName)
                    .authMode(AuthCapabilityManifest.AuthMode.OIDC_SSO)
                    .loginSupported(true)
                    .logoutSupported(true)
                    .tokenRevocationSupported(true)
                    .multiTenantSupported(true)
                    .issuer(s.oidcIssuer)
                    .interactiveLoginUrl(webBasePath + "/auth/oidc/authorize")
                    .loginFields(Collections.singletonList("code"))
                    .metadata("ssoFlow", "oidc_pkce")
                    .metadata("desktopCallbackSupported", Boolean.TRUE)
                    .build();
        }

        @Override
        public AuthSession authenticate(AuthCredentials credentials) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS,
                    "Use browser OIDC PKCE flow (/auth/oidc/authorize) or /auth/sso/exchange");
        }

        @Override
        public AuthPrincipal verifyToken(String token) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN, "OIDC sessions are verified via auth-hub");
        }

        @Override
        public void revokeToken(String token) {
            // Managed by HubManagedIdentityProvider.
        }

        @Override
        public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
            // Managed by HubManagedIdentityProvider.
        }
    }

    static final class DynamicProxyProvider implements IdentityProvider {
        static final String PROVIDER_ID = "auth-hub-proxy";

        private final HubAuthSettingsResolver resolver;
        private final String defaultTenantId;
        private final String webBasePath;

        DynamicProxyProvider(HubAuthSettingsResolver resolver, String defaultTenantId, String webBasePath) {
            this.resolver = resolver;
            this.defaultTenantId = TenantContext.normalizeTenantId(defaultTenantId);
            this.webBasePath = webBasePath == null || webBasePath.trim().isEmpty() ? "/api/harness" : webBasePath.trim();
        }

        @Override
        public String providerId() {
            return PROVIDER_ID;
        }

        @Override
        public AuthCapabilityManifest capabilityManifest() {
            HubAuthModels.HubAuthSettings s = resolver.resolve(defaultTenantId);
            if (!s.proxyEnabled) {
                return null;
            }
            return AuthCapabilityManifest.builder()
                    .providerId(PROVIDER_ID)
                    .displayName(s.proxyDisplayName)
                    .authMode(AuthCapabilityManifest.AuthMode.OIDC_SSO)
                    .loginSupported(true)
                    .logoutSupported(true)
                    .tokenRevocationSupported(true)
                    .multiTenantSupported(true)
                    .interactiveLoginUrl(webBasePath + "/auth/proxy/session")
                    .loginFields(Collections.<String>emptyList())
                    .metadata("ssoFlow", "trusted_proxy")
                    .metadata("desktopCallbackSupported", Boolean.TRUE)
                    .build();
        }

        @Override
        public AuthSession authenticate(AuthCredentials credentials) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS,
                    "Use Trusted Proxy exchange (/auth/proxy/session)");
        }

        @Override
        public AuthPrincipal verifyToken(String token) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN, "Proxy sessions are verified via auth-hub");
        }

        @Override
        public void revokeToken(String token) {
            // Managed by HubManagedIdentityProvider.
        }

        @Override
        public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
            // Managed by HubManagedIdentityProvider.
        }
    }
}
