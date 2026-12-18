package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.ArtifactStoreService;
import io.github.lnyocly.ai4j.harness.HarnessColdArchiveService;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessDistillationService;
import io.github.lnyocly.ai4j.harness.JdbcHarnessWatermarkStore;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberService;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.peer.PeerInboxStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

/**
 * Strictly opt-in Boot 2/3/4-compatible auto-configuration exposing
 * {@link HarnessCenterController} and {@link HarnessCenterSseHub} when
 * {@code ai4j.harness.web.enabled=true} and Spring WebMVC + {@code ai4j-harness}
 * are present on the classpath (zero {@code javax.servlet}/{@code jakarta.servlet} references).
 */
@Configuration(proxyBeanMethods = false)
@AutoConfigureAfter(AiHarnessAutoConfiguration.class)
@ConditionalOnClass({RestController.class, SseEmitter.class, HarnessCommandGateway.class})
@ConditionalOnBean(HarnessCommandGateway.class)
@ConditionalOnProperty(prefix = "ai4j.harness.web", name = "enabled", havingValue = "true", matchIfMissing = false)
public class AiHarnessWebAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(HarnessCenterSseHub.class)
    public HarnessCenterSseHub harnessCenterSseHub(
            ObjectProvider<AiHarnessProperties> propertiesProvider,
            ObjectProvider<HarnessSseFanoutBridge> fanoutBridgeProvider) {
        AiHarnessProperties props = propertiesProvider == null ? null : propertiesProvider.getIfAvailable();
        long timeout = (props == null || props.getWeb() == null) ? 0L : props.getWeb().getSseTimeoutMillis();
        HarnessSseFanoutBridge bridge = fanoutBridgeProvider == null ? null : fanoutBridgeProvider.getIfAvailable();
        return new HarnessCenterSseHub(timeout, bridge, true);
    }

    @Bean
    @ConditionalOnMissingBean(HarnessCenterController.class)
    public HarnessCenterController harnessCenterController(
            HarnessCommandGateway gateway,
            ObjectProvider<FleetCenterService> fleetCenterProvider,
            ObjectProvider<AiHarnessProperties> propertiesProvider,
            HarnessCenterSseHub sseHub,
            ObjectProvider<JdbcNodeOnboardingStore> nodeOnboardingStoreProvider,
            ObjectProvider<HarnessAuthorizer> authorizerProvider,
            ObjectProvider<List<IdentityProvider>> identityProvidersProvider,
            ObjectProvider<List<DirectoryResolver>> directoryResolversProvider,
            ObjectProvider<ExtensionRegistry> extensionRegistryProvider,
            ObjectProvider<HarnessTenantWakePublisher> wakePublisherProvider,
            ObjectProvider<JdbcHarnessWatermarkStore> watermarkStoreProvider,
            ObjectProvider<HarnessDistillationService> distillationServiceProvider,
            ObjectProvider<HarnessColdArchiveService> coldArchiveServiceProvider,
            ObjectProvider<PeerInboxStore> peerInboxStoreProvider,
            ObjectProvider<CrossTenantA2ABridgeService> bridgeServiceProvider) {
        return new HarnessCenterController(
                gateway,
                fleetCenterProvider == null ? null : fleetCenterProvider.getIfAvailable(),
                propertiesProvider == null ? null : propertiesProvider.getIfAvailable(),
                sseHub,
                nodeOnboardingStoreProvider == null ? null : nodeOnboardingStoreProvider.getIfAvailable(),
                authorizerProvider == null ? null : authorizerProvider.getIfAvailable(),
                identityProvidersProvider == null ? null : identityProvidersProvider.getIfAvailable(),
                directoryResolversProvider == null ? null : directoryResolversProvider.getIfAvailable(),
                extensionRegistryProvider == null ? null : extensionRegistryProvider.getIfAvailable(),
                wakePublisherProvider == null ? null : wakePublisherProvider.getIfAvailable(),
                watermarkStoreProvider == null ? null : watermarkStoreProvider.getIfAvailable(),
                distillationServiceProvider == null ? null : distillationServiceProvider.getIfAvailable(),
                coldArchiveServiceProvider == null ? null : coldArchiveServiceProvider.getIfAvailable(),
                peerInboxStoreProvider == null ? null : peerInboxStoreProvider.getIfAvailable(),
                bridgeServiceProvider == null ? null : bridgeServiceProvider.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean(HarnessCenterPeerRequestHandler.class)
    public HarnessCenterPeerRequestHandler harnessCenterPeerRequestHandler(
            HarnessCommandGateway gateway,
            ObjectProvider<FleetCenterService> fleetCenterProvider,
            ObjectProvider<AiHarnessProperties> propertiesProvider,
            HarnessCenterSseHub sseHub,
            ObjectProvider<JdbcNodeOnboardingStore> nodeOnboardingStoreProvider,
            ObjectProvider<HarnessAuthorizer> authorizerProvider,
            ObjectProvider<List<IdentityProvider>> identityProvidersProvider,
            ObjectProvider<List<DirectoryResolver>> directoryResolversProvider,
            ObjectProvider<ExtensionRegistry> extensionRegistryProvider,
            ObjectProvider<HarnessTenantWakePublisher> wakePublisherProvider) {
        return new HarnessCenterPeerRequestHandler(
                gateway,
                fleetCenterProvider == null ? null : fleetCenterProvider.getIfAvailable(),
                propertiesProvider == null ? null : propertiesProvider.getIfAvailable(),
                sseHub,
                nodeOnboardingStoreProvider == null ? null : nodeOnboardingStoreProvider.getIfAvailable(),
                authorizerProvider == null ? null : authorizerProvider.getIfAvailable(),
                identityProvidersProvider == null ? null : identityProvidersProvider.getIfAvailable(),
                directoryResolversProvider == null ? null : directoryResolversProvider.getIfAvailable(),
                extensionRegistryProvider == null ? null : extensionRegistryProvider.getIfAvailable(),
                wakePublisherProvider == null ? null : wakePublisherProvider.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean(HarnessCenterInviteController.class)
    public HarnessCenterInviteController harnessCenterInviteController(
            HarnessCommandGateway gateway,
            ObjectProvider<FleetCenterService> fleetCenterProvider,
            ObjectProvider<AiHarnessProperties> propertiesProvider,
            HarnessCenterSseHub sseHub,
            ObjectProvider<JdbcNodeOnboardingStore> nodeOnboardingStoreProvider,
            ObjectProvider<HarnessAuthorizer> authorizerProvider,
            ObjectProvider<List<IdentityProvider>> identityProvidersProvider,
            ObjectProvider<List<DirectoryResolver>> directoryResolversProvider,
            ObjectProvider<ExtensionRegistry> extensionRegistryProvider,
            ObjectProvider<HarnessTenantWakePublisher> wakePublisherProvider,
            Environment environment) {
        String externalUrl = environment == null ? "" : environment.getProperty("ai4j.harness.hub.external-url", "");
        String meshVirtualIp = environment == null ? "" : environment.getProperty("ai4j.harness.hub.mesh-virtual-ip", "");
        String certFingerprint = environment == null ? "" : environment.getProperty("ai4j.harness.hub.cert-fingerprint", "");
        String port = environment == null ? "8080" : environment.getProperty("server.port", "8080");
        String fallbackUrl = "http://127.0.0.1:" + (port == null || port.trim().isEmpty() ? "8080" : port.trim());
        return new HarnessCenterInviteController(
                gateway,
                fleetCenterProvider == null ? null : fleetCenterProvider.getIfAvailable(),
                propertiesProvider == null ? null : propertiesProvider.getIfAvailable(),
                sseHub,
                nodeOnboardingStoreProvider == null ? null : nodeOnboardingStoreProvider.getIfAvailable(),
                authorizerProvider == null ? null : authorizerProvider.getIfAvailable(),
                identityProvidersProvider == null ? null : identityProvidersProvider.getIfAvailable(),
                directoryResolversProvider == null ? null : directoryResolversProvider.getIfAvailable(),
                extensionRegistryProvider == null ? null : extensionRegistryProvider.getIfAvailable(),
                wakePublisherProvider == null ? null : wakePublisherProvider.getIfAvailable(),
                externalUrl, meshVirtualIp, certFingerprint, fallbackUrl, null);
    }

    @Bean
    @ConditionalOnBean(ProjectMemberService.class)
    @ConditionalOnMissingBean(HarnessProjectMemberController.class)    public HarnessProjectMemberController harnessProjectMemberController(
            HarnessCommandGateway gateway,
            ObjectProvider<FleetCenterService> fleetCenterProvider,
            ObjectProvider<AiHarnessProperties> propertiesProvider,
            HarnessCenterSseHub sseHub,
            ObjectProvider<JdbcNodeOnboardingStore> nodeOnboardingStoreProvider,
            ObjectProvider<HarnessAuthorizer> authorizerProvider,
            ObjectProvider<List<IdentityProvider>> identityProvidersProvider,
            ObjectProvider<List<DirectoryResolver>> directoryResolversProvider,
            ObjectProvider<ExtensionRegistry> extensionRegistryProvider,
            ObjectProvider<HarnessTenantWakePublisher> wakePublisherProvider,
            ProjectMemberService projectMemberService) {
        return new HarnessProjectMemberController(
                gateway,
                fleetCenterProvider == null ? null : fleetCenterProvider.getIfAvailable(),
                propertiesProvider == null ? null : propertiesProvider.getIfAvailable(),
                sseHub,
                nodeOnboardingStoreProvider == null ? null : nodeOnboardingStoreProvider.getIfAvailable(),
                authorizerProvider == null ? null : authorizerProvider.getIfAvailable(),
                identityProvidersProvider == null ? null : identityProvidersProvider.getIfAvailable(),
                directoryResolversProvider == null ? null : directoryResolversProvider.getIfAvailable(),
                extensionRegistryProvider == null ? null : extensionRegistryProvider.getIfAvailable(),
                wakePublisherProvider == null ? null : wakePublisherProvider.getIfAvailable(),
                projectMemberService);
    }

    @Bean
    @ConditionalOnMissingBean(HarnessArtifactReviewController.class)
    public HarnessArtifactReviewController harnessArtifactReviewController(
            HarnessCommandGateway gateway,
            ObjectProvider<FleetCenterService> fleetCenterProvider,
            ObjectProvider<AiHarnessProperties> propertiesProvider,
            HarnessCenterSseHub sseHub,
            ObjectProvider<JdbcNodeOnboardingStore> nodeOnboardingStoreProvider,
            ObjectProvider<HarnessAuthorizer> authorizerProvider,
            ObjectProvider<List<IdentityProvider>> identityProvidersProvider,
            ObjectProvider<List<DirectoryResolver>> directoryResolversProvider,
            ObjectProvider<ExtensionRegistry> extensionRegistryProvider,
            ObjectProvider<HarnessTenantWakePublisher> wakePublisherProvider,
            ObjectProvider<ArtifactStoreService> artifactStoreServiceProvider) {
        return new HarnessArtifactReviewController(
                gateway,
                fleetCenterProvider == null ? null : fleetCenterProvider.getIfAvailable(),
                propertiesProvider == null ? null : propertiesProvider.getIfAvailable(),
                sseHub,
                nodeOnboardingStoreProvider == null ? null : nodeOnboardingStoreProvider.getIfAvailable(),
                authorizerProvider == null ? null : authorizerProvider.getIfAvailable(),
                identityProvidersProvider == null ? null : identityProvidersProvider.getIfAvailable(),
                directoryResolversProvider == null ? null : directoryResolversProvider.getIfAvailable(),
                extensionRegistryProvider == null ? null : extensionRegistryProvider.getIfAvailable(),
                wakePublisherProvider == null ? null : wakePublisherProvider.getIfAvailable(),
                artifactStoreServiceProvider == null ? null : artifactStoreServiceProvider.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean(HarnessCenterContinuationAndAuditController.class)
    public HarnessCenterContinuationAndAuditController harnessCenterContinuationAndAuditController(
            HarnessCommandGateway gateway,
            ObjectProvider<FleetCenterService> fleetCenterProvider,
            ObjectProvider<AiHarnessProperties> propertiesProvider,
            HarnessCenterSseHub sseHub,
            ObjectProvider<JdbcNodeOnboardingStore> nodeOnboardingStoreProvider,
            ObjectProvider<HarnessAuthorizer> authorizerProvider,
            ObjectProvider<List<IdentityProvider>> identityProvidersProvider,
            ObjectProvider<List<DirectoryResolver>> directoryResolversProvider,
            ObjectProvider<ExtensionRegistry> extensionRegistryProvider,
            ObjectProvider<HarnessTenantWakePublisher> wakePublisherProvider) {
        return new HarnessCenterContinuationAndAuditController(
                gateway,
                fleetCenterProvider == null ? null : fleetCenterProvider.getIfAvailable(),
                propertiesProvider == null ? null : propertiesProvider.getIfAvailable(),
                sseHub,
                nodeOnboardingStoreProvider == null ? null : nodeOnboardingStoreProvider.getIfAvailable(),
                authorizerProvider == null ? null : authorizerProvider.getIfAvailable(),
                identityProvidersProvider == null ? null : identityProvidersProvider.getIfAvailable(),
                directoryResolversProvider == null ? null : directoryResolversProvider.getIfAvailable(),
                extensionRegistryProvider == null ? null : extensionRegistryProvider.getIfAvailable(),
                wakePublisherProvider == null ? null : wakePublisherProvider.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean(HarnessA2aDirectoryService.class)
    public HarnessA2aDirectoryService harnessA2aDirectoryService(
            ObjectProvider<ProjectMemberService> projectMemberServiceProvider) {
        ProjectMemberService memberService = projectMemberServiceProvider == null
                ? null : projectMemberServiceProvider.getIfAvailable();
        return new HarnessA2aDirectoryService(
                System::currentTimeMillis,
                null,
                HarnessA2aDirectoryService.fromProjectMemberService(memberService));
    }

    @Bean
    @ConditionalOnMissingBean(HarnessA2aDirectoryController.class)
    public HarnessA2aDirectoryController harnessA2aDirectoryController(
            HarnessCommandGateway gateway,
            ObjectProvider<FleetCenterService> fleetCenterProvider,
            ObjectProvider<AiHarnessProperties> propertiesProvider,
            HarnessCenterSseHub sseHub,
            ObjectProvider<JdbcNodeOnboardingStore> nodeOnboardingStoreProvider,
            ObjectProvider<HarnessAuthorizer> authorizerProvider,
            ObjectProvider<List<IdentityProvider>> identityProvidersProvider,
            ObjectProvider<List<DirectoryResolver>> directoryResolversProvider,
            ObjectProvider<ExtensionRegistry> extensionRegistryProvider,
            ObjectProvider<HarnessTenantWakePublisher> wakePublisherProvider,
            HarnessA2aDirectoryService a2aDirectoryService) {
        return new HarnessA2aDirectoryController(
                gateway,
                fleetCenterProvider == null ? null : fleetCenterProvider.getIfAvailable(),
                propertiesProvider == null ? null : propertiesProvider.getIfAvailable(),
                sseHub,
                nodeOnboardingStoreProvider == null ? null : nodeOnboardingStoreProvider.getIfAvailable(),
                authorizerProvider == null ? null : authorizerProvider.getIfAvailable(),
                identityProvidersProvider == null ? null : identityProvidersProvider.getIfAvailable(),
                directoryResolversProvider == null ? null : directoryResolversProvider.getIfAvailable(),
                extensionRegistryProvider == null ? null : extensionRegistryProvider.getIfAvailable(),
                wakePublisherProvider == null ? null : wakePublisherProvider.getIfAvailable(),
                a2aDirectoryService);
    }
}
