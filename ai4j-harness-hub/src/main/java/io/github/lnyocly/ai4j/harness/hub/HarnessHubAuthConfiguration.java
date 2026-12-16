package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.AiHarnessProperties;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.plugin.auth.local.LocalAuthConfig;
import io.github.lnyocly.ai4j.plugin.auth.local.LocalDirectoryResolver;
import io.github.lnyocly.ai4j.plugin.auth.local.LocalIdentityProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;

/**
 * Registers Hub managed accounts (including Day-0 temporary {@code root} bootstrap), dynamic
 * OIDC PKCE &amp; Beyond/Trusted-Proxy SSO flows, external {@code /opt/ai4j/plugins} loader,
 * and single-tenant {@code auth-local} compatibility fallback.
 */
@Configuration(proxyBeanMethods = false)
public class HarnessHubAuthConfiguration {

    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean(JdbcHubAuthStore.class)
    public JdbcHubAuthStore jdbcHubAuthStore(DataSource dataSource,
                                             ObjectProvider<AiHarnessProperties> harnessPropertiesProvider) {
        AiHarnessProperties harnessProps = harnessPropertiesProvider == null
                ? null : harnessPropertiesProvider.getIfAvailable();
        boolean autoInit = harnessProps == null || harnessProps.isAutoInitializeSchema();
        return new JdbcHubAuthStore(dataSource, HarnessSqlDialect.detect(dataSource), autoInit);
    }

    @Bean
    @ConditionalOnBean(JdbcHubAuthStore.class)
    @ConditionalOnMissingBean(HubAuthSettingsResolver.class)
    public HubAuthSettingsResolver hubAuthSettingsResolver(JdbcHubAuthStore store,
                                                           HarnessHubProperties hubProperties) {
        return new HubAuthSettingsResolver(store, hubProperties);
    }

    @Bean
    @ConditionalOnMissingBean(HubExternalPluginLoader.class)
    public HubExternalPluginLoader hubExternalPluginLoader(HarnessHubProperties hubProperties) {
        return new HubExternalPluginLoader(HubExternalPluginLoader.resolvePluginsDir(hubProperties));
    }

    @Bean
    @Order(10)
    @ConditionalOnBean(JdbcHubAuthStore.class)
    @ConditionalOnMissingBean(HubManagedIdentityProvider.class)
    public HubManagedIdentityProvider hubManagedIdentityProvider(
            JdbcHubAuthStore store,
            HubAuthSettingsResolver settingsResolver,
            HarnessHubProperties hubProperties,
            ObjectProvider<AiHarnessProperties> harnessPropertiesProvider,
            ObjectProvider<HarnessAuthorizer> authorizerProvider) {
        AiHarnessProperties harnessProps = harnessPropertiesProvider == null
                ? null : harnessPropertiesProvider.getIfAvailable();
        String defaultTenant = TenantContext.normalizeTenantId(
                harnessProps == null ? TenantContext.DEFAULT_TENANT_ID : harnessProps.getDefaultTenantId());
        boolean multiTenant = harnessProps != null && harnessProps.isMultiTenant();
        HarnessAuthorizer authorizer = authorizerProvider == null ? null : authorizerProvider.getIfAvailable();
        JdbcRbacAuthorizer rbac = KernelGovernanceGuard.unwrap(authorizer, JdbcRbacAuthorizer.class);

        HubManagedIdentityProvider provider = new HubManagedIdentityProvider(
                store, rbac, settingsResolver, defaultTenant, multiTenant,
                HubManagedIdentityProvider.DEFAULT_SESSION_TTL_MILLIS, System::currentTimeMillis);
        HarnessHubProperties.Auth auth = hubProperties == null ? null : hubProperties.getAuth();
        if (auth == null || auth.isBootstrapRootEnabled()) {
            provider.ensureBootstrapRootIfNeeded(auth == null ? null : auth.getRootPassword());
        }
        return provider;
    }

    @Bean
    @Order(20)
    @ConditionalOnBean(HubAuthSettingsResolver.class)
    public IdentityProvider hubDynamicOidcIdentityProvider(
            HubAuthSettingsResolver settingsResolver,
            ObjectProvider<AiHarnessProperties> harnessPropertiesProvider) {
        AiHarnessProperties harnessProps = harnessPropertiesProvider == null
                ? null : harnessPropertiesProvider.getIfAvailable();
        String defaultTenant = harnessProps == null ? TenantContext.DEFAULT_TENANT_ID : harnessProps.getDefaultTenantId();
        String basePath = harnessProps != null && harnessProps.getWeb() != null
                ? harnessProps.getWeb().getBasePath() : "/api/harness";
        return new HubDynamicSsoProviders.DynamicOidcProvider(settingsResolver, defaultTenant, basePath);
    }

    @Bean
    @Order(30)
    @ConditionalOnBean(HubAuthSettingsResolver.class)
    public IdentityProvider hubDynamicProxyIdentityProvider(
            HubAuthSettingsResolver settingsResolver,
            ObjectProvider<AiHarnessProperties> harnessPropertiesProvider) {
        AiHarnessProperties harnessProps = harnessPropertiesProvider == null
                ? null : harnessPropertiesProvider.getIfAvailable();
        String defaultTenant = harnessProps == null ? TenantContext.DEFAULT_TENANT_ID : harnessProps.getDefaultTenantId();
        String basePath = harnessProps != null && harnessProps.getWeb() != null
                ? harnessProps.getWeb().getBasePath() : "/api/harness";
        return new HubDynamicSsoProviders.DynamicProxyProvider(settingsResolver, defaultTenant, basePath);
    }

    @Bean
    @Order(40)
    @ConditionalOnBean(HubExternalPluginLoader.class)
    public IdentityProvider hubExternalPluginsIdentityProvider(final HubExternalPluginLoader pluginLoader) {
        return new ExternalPluginCompositeIdentityProvider(pluginLoader);
    }

    @Bean
    @ConditionalOnBean(HubManagedIdentityProvider.class)
    @ConditionalOnMissingBean(HubSsoFlowService.class)
    public HubSsoFlowService hubSsoFlowService(JdbcHubAuthStore authStore,
                                               HubAuthSettingsResolver settingsResolver,
                                               HubManagedIdentityProvider hubAuth,
                                               ObjectProvider<HarnessAuthorizer> authorizerProvider,
                                               ObjectProvider<AiHarnessProperties> harnessPropertiesProvider) {
        AiHarnessProperties harnessProps = harnessPropertiesProvider == null
                ? null : harnessPropertiesProvider.getIfAvailable();
        String defaultTenant = harnessProps == null ? TenantContext.DEFAULT_TENANT_ID : harnessProps.getDefaultTenantId();
        HarnessAuthorizer authorizer = authorizerProvider == null ? null : authorizerProvider.getIfAvailable();
        JdbcRbacAuthorizer rbac = KernelGovernanceGuard.unwrap(authorizer, JdbcRbacAuthorizer.class);
        return new HubSsoFlowService(authStore, settingsResolver, hubAuth, rbac, defaultTenant);
    }

    @Bean
    @ConditionalOnBean(HubManagedIdentityProvider.class)
    @ConditionalOnMissingBean(HubAuthAdminController.class)
    public HubAuthAdminController hubAuthAdminController(
            HubManagedIdentityProvider hubAuth,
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
        JdbcRbacAuthorizer rbac = KernelGovernanceGuard.unwrap(authorizer, JdbcRbacAuthorizer.class);
        List<IdentityProvider> merged = new ArrayList<IdentityProvider>();
        List<IdentityProvider> springProviders = providersProvider == null ? null : providersProvider.getIfAvailable();
        if (springProviders != null) {
            merged.addAll(springProviders);
        }
        if (pluginLoader != null) {
            merged.addAll(pluginLoader.getIdentityProviders());
        }
        return new HubAuthAdminController(
                hubAuth, settingsResolver, ssoFlowService, rbac, merged, pluginLoader, defaultTenant);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "ai4j.harness.hub.auth", name = "local-enabled", havingValue = "true", matchIfMissing = true)
    static class LocalAuthWrapperConfiguration {

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnProperty(prefix = "ai4j.harness", name = "multi-tenant", havingValue = "false", matchIfMissing = true)
        static class SingleTenantLocalAuthConfiguration {

            @Bean
            @ConditionalOnMissingBean(LocalAuthConfig.class)
            public LocalAuthConfig harnessHubLocalAuthConfig(HarnessHubProperties hubProperties,
                                                             ObjectProvider<AiHarnessProperties> harnessPropertiesProvider) {
                HarnessHubProperties.Auth auth = hubProperties == null || hubProperties.getAuth() == null
                        ? new HarnessHubProperties.Auth() : hubProperties.getAuth();
                AiHarnessProperties harnessProps = harnessPropertiesProvider == null
                        ? null : harnessPropertiesProvider.getIfAvailable();
                String tenantId = TenantContext.normalizeTenantId(
                        harnessProps == null ? TenantContext.DEFAULT_TENANT_ID : harnessProps.getDefaultTenantId());

                LocalAuthConfig.Builder builder = LocalAuthConfig.builder()
                        .tenantId(tenantId)
                        .ownerPrincipalId(auth.getOwnerPrincipalId())
                        .ownerDisplayName(auth.getOwnerDisplayName());
                if (auth.getStaticToken() != null && !auth.getStaticToken().trim().isEmpty()) {
                    builder.staticToken(auth.getStaticToken().trim());
                }
                return builder.build();
            }

            @Bean
            @Order(0)
            @ConditionalOnMissingBean(LocalIdentityProvider.class)
            public LocalIdentityProvider harnessHubLocalIdentityProvider(LocalAuthConfig localAuthConfig) {
                return new LocalIdentityProvider(localAuthConfig);
            }

            @Bean
            @ConditionalOnMissingBean(DirectoryResolver.class)
            public DirectoryResolver harnessHubLocalDirectoryResolver(LocalAuthConfig localAuthConfig) {
                return new LocalDirectoryResolver(localAuthConfig);
            }
        }
    }

    /** Delegates Bearer verification and login to any external JAR IdentityProviders loaded from pluginsDir. */
    private static final class ExternalPluginCompositeIdentityProvider implements IdentityProvider {

        private final HubExternalPluginLoader pluginLoader;

        private ExternalPluginCompositeIdentityProvider(HubExternalPluginLoader pluginLoader) {
            this.pluginLoader = pluginLoader;
        }

        @Override
        public String providerId() {
            List<IdentityProvider> list = pluginLoader.getIdentityProviders();
            return list.isEmpty() ? "auth-hub-external-plugins" : list.get(0).providerId();
        }

        @Override
        public AuthCapabilityManifest capabilityManifest() {
            List<IdentityProvider> list = pluginLoader.getIdentityProviders();
            return list.isEmpty() ? null : list.get(0).capabilityManifest();
        }

        @Override
        public AuthSession authenticate(AuthCredentials credentials) {
            List<IdentityProvider> list = pluginLoader.getIdentityProviders();
            if (list.isEmpty()) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_UNAUTHENTICATED, "no external auth plugin loaded");
            }
            return list.get(0).authenticate(credentials);
        }

        @Override
        public AuthPrincipal verifyToken(String token) {
            List<IdentityProvider> list = pluginLoader.getIdentityProviders();
            if (list.isEmpty()) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_INVALID_TOKEN, "no external auth plugin loaded");
            }
            HarnessAuthorizationException lastError = null;
            for (IdentityProvider p : list) {
                try {
                    AuthPrincipal principal = p.verifyToken(token);
                    if (principal != null) {
                        return principal;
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
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN, "invalid token for external plugins");
        }

        @Override
        public void revokeToken(String token) {
            for (IdentityProvider p : pluginLoader.getIdentityProviders()) {
                p.revokeToken(token);
            }
        }

        @Override
        public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
            for (IdentityProvider p : pluginLoader.getIdentityProviders()) {
                p.revokeSubjectSessions(tenantId, principalId, deviceId);
            }
        }
    }
}
