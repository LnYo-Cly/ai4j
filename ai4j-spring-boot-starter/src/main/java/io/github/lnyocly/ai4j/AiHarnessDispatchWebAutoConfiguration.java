package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.dispatch.HarnessDispatchService;
import io.github.lnyocly.ai4j.harness.dispatch.IdentityPackageService;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Strictly opt-in Boot 2/3/4-compatible auto-configuration exposing
 * {@link IdentityPackageService}, {@link HarnessDispatchService}, and
 * {@link HarnessCenterDispatchController} when {@code ai4j.harness.web.enabled=true}
 * and Spring WebMVC + {@code ai4j-harness} are present on the classpath
 * (zero {@code javax.servlet}/{@code jakarta.servlet} references).
 */
@Configuration(proxyBeanMethods = false)
@AutoConfigureAfter({AiHarnessAutoConfiguration.class, AiHarnessWebAutoConfiguration.class})
@ConditionalOnClass({RestController.class, HarnessCommandGateway.class, HarnessDispatchService.class})
@ConditionalOnBean(HarnessCommandGateway.class)
@ConditionalOnProperty(prefix = "ai4j.harness.web", name = "enabled", havingValue = "true", matchIfMissing = false)
public class AiHarnessDispatchWebAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(IdentityPackageService.class)
    public IdentityPackageService identityPackageService(HarnessCommandGateway gateway) {
        return new IdentityPackageService(gateway);
    }

    @Bean
    @ConditionalOnMissingBean(HarnessDispatchService.class)
    public HarnessDispatchService harnessDispatchService(HarnessCommandGateway gateway,
                                                         IdentityPackageService identityPackageService) {
        return new HarnessDispatchService(gateway, identityPackageService);
    }

    @Bean
    @ConditionalOnMissingBean(HarnessCenterDispatchController.class)
    public HarnessCenterDispatchController harnessCenterDispatchController(
            HarnessCommandGateway gateway,
            ObjectProvider<FleetCenterService> fleetCenterProvider,
            ObjectProvider<AiHarnessProperties> propertiesProvider,
            ObjectProvider<HarnessCenterSseHub> sseHubProvider,
            ObjectProvider<JdbcNodeOnboardingStore> nodeOnboardingStoreProvider,
            ObjectProvider<HarnessAuthorizer> authorizerProvider,
            ObjectProvider<List<IdentityProvider>> identityProvidersProvider,
            ObjectProvider<List<DirectoryResolver>> directoryResolversProvider,
            ObjectProvider<ExtensionRegistry> extensionRegistryProvider,
            ObjectProvider<HarnessTenantWakePublisher> wakePublisherProvider,
            IdentityPackageService identityPackageService,
            HarnessDispatchService harnessDispatchService) {
        return new HarnessCenterDispatchController(
                gateway,
                fleetCenterProvider == null ? null : fleetCenterProvider.getIfAvailable(),
                propertiesProvider == null ? null : propertiesProvider.getIfAvailable(),
                sseHubProvider == null ? null : sseHubProvider.getIfAvailable(),
                nodeOnboardingStoreProvider == null ? null : nodeOnboardingStoreProvider.getIfAvailable(),
                authorizerProvider == null ? null : authorizerProvider.getIfAvailable(),
                identityProvidersProvider == null ? null : identityProvidersProvider.getIfAvailable(),
                directoryResolversProvider == null ? null : directoryResolversProvider.getIfAvailable(),
                extensionRegistryProvider == null ? null : extensionRegistryProvider.getIfAvailable(),
                wakePublisherProvider == null ? null : wakePublisherProvider.getIfAvailable(),
                identityPackageService,
                harnessDispatchService);
    }
}
