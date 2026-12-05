package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.AiHarnessProperties;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.plugin.auth.local.LocalAuthConfig;
import io.github.lnyocly.ai4j.plugin.auth.local.LocalDirectoryResolver;
import io.github.lnyocly.ai4j.plugin.auth.local.LocalIdentityProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers zero-config {@code auth-local} beans when running in single-tenant mode
 * and no external {@link IdentityProvider} (OIDC / Sa-Token / custom bean) is configured.
 *
 * <p>Does not override {@code HarnessAuthorizer}, allowing {@code AiHarnessAutoConfiguration}
 * to keep {@code JdbcRbacAuthorizer} active across single-tenant and multi-tenant modes.</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "ai4j.harness.hub.auth", name = "local-enabled", havingValue = "true", matchIfMissing = true)
public class HarnessHubAuthConfiguration {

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
        @ConditionalOnMissingBean(IdentityProvider.class)
        public IdentityProvider harnessHubLocalIdentityProvider(LocalAuthConfig localAuthConfig) {
            return new LocalIdentityProvider(localAuthConfig);
        }

        @Bean
        @ConditionalOnMissingBean(DirectoryResolver.class)
        public DirectoryResolver harnessHubLocalDirectoryResolver(LocalAuthConfig localAuthConfig) {
            return new LocalDirectoryResolver(localAuthConfig);
        }
    }
}
