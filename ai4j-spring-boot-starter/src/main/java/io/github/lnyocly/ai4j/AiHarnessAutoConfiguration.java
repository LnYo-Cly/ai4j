package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.ArtifactStoreService;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessBlobStore;
import io.github.lnyocly.ai4j.harness.HarnessColdArchiveService;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessDistillationService;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.JdbcHarnessWatermarkStore;
import io.github.lnyocly.ai4j.harness.LocalHarnessBlobStore;
import io.github.lnyocly.ai4j.harness.S3HarnessBlobStore;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthServiceKeys;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.InMemoryProjectMemberStore;
import io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberStore;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberService;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberStore;
import io.github.lnyocly.ai4j.harness.auth.SingleOwnerAuthorizer;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.peer.CrossTenantA2ABridgePolicy;
import io.github.lnyocly.ai4j.harness.peer.CrossTenantA2ATransport;
import io.github.lnyocly.ai4j.harness.peer.JdbcPeerInboxStore;
import io.github.lnyocly.ai4j.harness.peer.PeerInboxStore;
import io.github.lnyocly.ai4j.plugin.redis.JedisClientAdapter;
import io.github.lnyocly.ai4j.plugin.redis.RedisClientAdapter;
import io.github.lnyocly.ai4j.plugin.redis.RedisConfig;
import io.github.lnyocly.ai4j.plugin.redis.RedisHarnessLeaseNotifier;
import io.github.lnyocly.ai4j.plugin.redis.RedisHarnessSseFanout;
import io.github.lnyocly.ai4j.plugin.redis.RedisWakeablePollCoordinator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * Boot 2/3/4-compatible auto-configuration for {@code ai4j-harness} supporting both
 * standalone Center Control Plane deployments and embedded Spring Boot host applications
 * (reusing the host {@link DataSource} when present, with {@link FileHarnessStore} fallback).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(HarnessCommandGateway.class)
@ConditionalOnProperty(prefix = "ai4j.harness", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(AiHarnessProperties.class)
public class AiHarnessAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(AiHarnessAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean(HarnessStore.class)
    public HarnessStore harnessStore(AiHarnessProperties properties,
                                     ObjectProvider<DataSource> dataSourceProvider) {
        AiHarnessProperties effective = properties == null ? new AiHarnessProperties() : properties;
        String harnessId = trimOrDefault(effective.getHarnessId(), "default");
        String defaultTenantId = TenantContext.normalizeTenantId(
                trimOrDefault(effective.getDefaultTenantId(), TenantContext.DEFAULT_TENANT_ID));
        DataSource dataSource = dataSourceProvider == null ? null : dataSourceProvider.getIfAvailable();

        if (dataSource != null) {
            if (effective.isMultiTenant()) {
                return JdbcHarnessStore.builder()
                        .dataSource(dataSource)
                        .harnessId(harnessId)
                        .requireTenantContext(true)
                        .autoInitializeSchema(effective.isAutoInitializeSchema())
                        .autoMigrateLegacyState(false)
                        .build();
            }
            return JdbcHarnessStore.builder()
                    .dataSource(dataSource)
                    .tenantId(defaultTenantId)
                    .harnessId(harnessId)
                    .requireTenantContext(false)
                    .autoInitializeSchema(effective.isAutoInitializeSchema())
                    .autoMigrateLegacyState(effective.isAutoMigrateLegacyState())
                    .legacyMigrationTargetTenantId(defaultTenantId)
                    .build();
        }

        String localDir = trimOrDefault(effective.getLocalDirectory(), ".ai4j/harness");
        return new FileHarnessStore(FileHarnessConfig.builder()
                .directory(Paths.get(localDir))
                .harnessId(harnessId)
                .build());
    }

    @Bean
    @ConditionalOnMissingBean(HarnessBlobStore.class)
    @ConditionalOnProperty(prefix = "ai4j.harness.blob", name = "enabled", havingValue = "true", matchIfMissing = true)
    public HarnessBlobStore harnessBlobStore(AiHarnessProperties properties) {
        AiHarnessProperties.Blob blob = properties == null || properties.getBlob() == null
                ? new AiHarnessProperties.Blob() : properties.getBlob();
        String type = trimOrDefault(blob.getType(), "local");
        if ("s3".equalsIgnoreCase(type)) {
            return S3HarnessBlobStore.builder()
                    .endpoint(blob.getEndpoint())
                    .bucket(blob.getBucket())
                    .region(trimOrDefault(blob.getRegion(), "us-east-1"))
                    .accessKey(blob.getAccessKey())
                    .secretKey(blob.getSecretKey())
                    .sessionToken(blob.getSessionToken())
                    .keyPrefix(blob.getKeyPrefix())
                    .pathStyleAccess(blob.isPathStyleAccess())
                    .connectTimeoutMs(blob.getConnectTimeoutMs())
                    .readTimeoutMs(blob.getReadTimeoutMs())
                    .build();
        }
        String localDir = trimOrDefault(blob.getLocalDir(), ".ai4j/harness-blobs");
        return new LocalHarnessBlobStore(Paths.get(localDir));
    }

    @Bean
    @ConditionalOnMissingBean(HarnessCommandGateway.class)
    public HarnessCommandGateway harnessCommandGateway(HarnessStore store,
                                                       ObjectProvider<HarnessContract> contractProvider,
                                                       ObjectProvider<HarnessBlobStore> blobStoreProvider,
                                                       AiHarnessProperties properties) {
        HarnessContract contract = contractProvider == null ? null : contractProvider.getIfAvailable();
        HarnessCommandGateway gateway = new HarnessCommandGateway(
                store,
                contract == null ? HarnessContract.builder().build() : contract,
                HarnessActor.agent("harness-center"));
        HarnessBlobStore blobStore = blobStoreProvider == null ? null : blobStoreProvider.getIfAvailable();
        if (blobStore != null) {
            gateway.setBlobStore(blobStore);
        }
        if (properties != null && properties.getBlobOffloadThresholdBytes() >= 0L) {
            gateway.setBlobOffloadThresholdBytes(properties.getBlobOffloadThresholdBytes());
        }
        return gateway;
    }

    @Bean
    @ConditionalOnMissingBean(FleetCenterService.class)
    public FleetCenterService fleetCenterService(HarnessCommandGateway gateway) {
        return new FleetCenterService(gateway);
    }

    @Bean
    @ConditionalOnMissingBean(ArtifactStoreService.class)
    public ArtifactStoreService artifactStoreService(HarnessCommandGateway gateway) {
        return new ArtifactStoreService(gateway);
    }

    @Bean
    @ConditionalOnMissingBean(HarnessAuthorizer.class)
    public HarnessAuthorizer harnessAuthorizer(AiHarnessProperties properties,
                                               ObjectProvider<DataSource> dataSourceProvider,
                                               ObjectProvider<ExtensionRegistry> extensionRegistryProvider) {
        AiHarnessProperties effective = properties == null ? new AiHarnessProperties() : properties;
        ExtensionRegistry registry = extensionRegistryProvider == null
                ? null : extensionRegistryProvider.getIfAvailable();
        if (registry != null) {
            Optional<HarnessAuthorizer> fromExt = registry.findService(HarnessAuthServiceKeys.AUTHORIZER);
            if (fromExt.isPresent()) {
                return KernelGovernanceGuard.wrap(fromExt.get());
            }
        }
        DataSource dataSource = dataSourceProvider == null ? null : dataSourceProvider.getIfAvailable();
        boolean centerOrMultiTenant = effective.isMultiTenant()
                || "center".equalsIgnoreCase(trimOrDefault(effective.getMode(), "standalone"));
        if (dataSource != null && centerOrMultiTenant) {
            HarnessSqlDialect dialect = HarnessSqlDialect.detect(dataSource);
            return KernelGovernanceGuard.wrap(
                    new JdbcRbacAuthorizer(dataSource, dialect, effective.isAutoInitializeSchema(), true));
        }
        String tenantId = TenantContext.normalizeTenantId(
                trimOrDefault(effective.getDefaultTenantId(), TenantContext.DEFAULT_TENANT_ID));
        return KernelGovernanceGuard.wrap(new SingleOwnerAuthorizer(tenantId));
    }

    @Bean
    @ConditionalOnMissingBean(ProjectMemberStore.class)
    public ProjectMemberStore projectMemberStore(AiHarnessProperties properties,
                                                 ObjectProvider<DataSource> dataSourceProvider) {
        AiHarnessProperties effective = properties == null ? new AiHarnessProperties() : properties;
        DataSource dataSource = dataSourceProvider == null ? null : dataSourceProvider.getIfAvailable();
        if (dataSource != null) {
            return new JdbcProjectMemberStore(
                    dataSource,
                    HarnessSqlDialect.detect(dataSource),
                    effective.isAutoInitializeSchema());
        }
        return new InMemoryProjectMemberStore();
    }

    @Bean
    @ConditionalOnMissingBean(ProjectMemberService.class)
    public ProjectMemberService projectMemberService(ProjectMemberStore projectMemberStore,
                                                     ObjectProvider<HarnessAuthorizer> authorizerProvider,
                                                     ObjectProvider<List<IdentityProvider>> identityProvidersProvider,
                                                     ObjectProvider<ExtensionRegistry> extensionRegistryProvider,
                                                     ObjectProvider<HarnessCommandGateway> gatewayProvider,
                                                     AiHarnessProperties properties) {
        AiHarnessProperties effective = properties == null ? new AiHarnessProperties() : properties;
        HarnessAuthorizer authorizer = authorizerProvider == null ? null : authorizerProvider.getIfAvailable();
        JdbcRbacAuthorizer rbac = KernelGovernanceGuard.unwrap(authorizer, JdbcRbacAuthorizer.class);
        final Supplier<List<IdentityProvider>> providersSupplier = new Supplier<List<IdentityProvider>>() {
            @Override
            public List<IdentityProvider> get() {
                List<IdentityProvider> resolved = new ArrayList<IdentityProvider>();
                List<IdentityProvider> configured = identityProvidersProvider == null
                        ? null : identityProvidersProvider.getIfAvailable();
                if (configured != null) {
                    resolved.addAll(configured);
                }
                ExtensionRegistry registry = extensionRegistryProvider == null
                        ? null : extensionRegistryProvider.getIfAvailable();
                if (registry != null) {
                    Optional<IdentityProvider> ext = registry.findService(HarnessAuthServiceKeys.IDENTITY_PROVIDER);
                    if (ext.isPresent() && !resolved.contains(ext.get())) {
                        resolved.add(ext.get());
                    }
                }
                return Collections.unmodifiableList(resolved);
            }
        };
        return new ProjectMemberService(
                projectMemberStore,
                rbac,
                providersSupplier,
                gatewayProvider == null ? null : gatewayProvider.getIfAvailable(),
                trimOrDefault(effective.getHarnessId(), "default"),
                System::currentTimeMillis);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(DataSource.class)
    static class JdbcNodeOnboardingConfiguration {

        @Bean
        @ConditionalOnMissingBean(JdbcNodeOnboardingStore.class)
        public JdbcNodeOnboardingStore jdbcNodeOnboardingStore(DataSource dataSource,
                                                               HarnessStore harnessStore,
                                                               AiHarnessProperties properties,
                                                               ObjectProvider<HarnessAuthorizer> authorizerProvider) {
            // harnessStore parameter guarantees ai4j_harness_nodes DDL & FORCE RLS are initialized first.
            if (harnessStore == null) {
                throw new IllegalStateException("HarnessStore must be initialized before JdbcNodeOnboardingStore");
            }
            AiHarnessProperties effective = properties == null ? new AiHarnessProperties() : properties;
            String harnessId = trimOrDefault(effective.getHarnessId(), "default");
            HarnessAuthorizer authorizer = authorizerProvider == null ? null : authorizerProvider.getIfAvailable();
            HarnessAuthorizer guarded = authorizer == null ? null : KernelGovernanceGuard.wrap(authorizer);
            return new JdbcNodeOnboardingStore(
                    dataSource,
                    HarnessSqlDialect.detect(dataSource),
                    harnessId,
                    guarded);
        }

        @Bean
        @ConditionalOnMissingBean(JdbcHarnessWatermarkStore.class)
        public JdbcHarnessWatermarkStore jdbcHarnessWatermarkStore(DataSource dataSource,
                                                                   HarnessStore harnessStore,
                                                                   AiHarnessProperties properties) {
            AiHarnessProperties effective = properties == null ? new AiHarnessProperties() : properties;
            if (harnessStore instanceof JdbcHarnessStore) {
                return new JdbcHarnessWatermarkStore(
                        (JdbcHarnessStore) harnessStore,
                        effective.isAutoInitializeSchema());
            }
            String harnessId = trimOrDefault(effective.getHarnessId(), "default");
            String defaultTenantId = TenantContext.normalizeTenantId(
                    trimOrDefault(effective.getDefaultTenantId(), TenantContext.DEFAULT_TENANT_ID));
            return new JdbcHarnessWatermarkStore(
                    dataSource,
                    HarnessSqlDialect.detect(dataSource),
                    harnessId,
                    effective.isMultiTenant(),
                    effective.isMultiTenant() ? null : defaultTenantId,
                    effective.isAutoInitializeSchema());
        }

        @Bean
        @ConditionalOnMissingBean(HarnessDistillationService.class)
        public HarnessDistillationService harnessDistillationService(HarnessStore harnessStore,
                                                                     JdbcHarnessWatermarkStore watermarkStore) {
            if (!(harnessStore instanceof JdbcHarnessStore)) {
                return null;
            }
            return new HarnessDistillationService((JdbcHarnessStore) harnessStore, watermarkStore);
        }

        @Bean
        @ConditionalOnMissingBean(HarnessColdArchiveService.class)
        public HarnessColdArchiveService harnessColdArchiveService(HarnessStore harnessStore,
                                                                   JdbcHarnessWatermarkStore watermarkStore,
                                                                   ObjectProvider<HarnessBlobStore> blobStoreProvider) {
            if (!(harnessStore instanceof JdbcHarnessStore)) {
                return null;
            }
            HarnessBlobStore blobStore = blobStoreProvider == null ? null : blobStoreProvider.getIfAvailable();
            if (blobStore == null) {
                return null;
            }
            return new HarnessColdArchiveService((JdbcHarnessStore) harnessStore, watermarkStore, blobStore, null);
        }

        @Bean
        @ConditionalOnMissingBean(PeerInboxStore.class)
        public PeerInboxStore peerInboxStore(DataSource dataSource,
                                             HarnessStore harnessStore,
                                             AiHarnessProperties properties) {
            AiHarnessProperties effective = properties == null ? new AiHarnessProperties() : properties;
            if (harnessStore instanceof JdbcHarnessStore) {
                return new JdbcPeerInboxStore(
                        (JdbcHarnessStore) harnessStore,
                        effective.isAutoInitializeSchema());
            }
            String harnessId = trimOrDefault(effective.getHarnessId(), "default");
            String defaultTenantId = TenantContext.normalizeTenantId(
                    trimOrDefault(effective.getDefaultTenantId(), TenantContext.DEFAULT_TENANT_ID));
            return new JdbcPeerInboxStore(
                    dataSource,
                    HarnessSqlDialect.detect(dataSource),
                    harnessId,
                    effective.isMultiTenant(),
                    effective.isMultiTenant() ? null : defaultTenantId,
                    effective.isAutoInitializeSchema());
        }
    }

    @Bean
    @ConditionalOnMissingBean(CrossTenantA2ABridgePolicy.class)
    public CrossTenantA2ABridgePolicy crossTenantA2ABridgePolicy(AiHarnessProperties properties) {
        if (properties == null || properties.getPeerBridge() == null
                || properties.getPeerBridge().getRoutes() == null
                || properties.getPeerBridge().getRoutes().isEmpty()) {
            return CrossTenantA2ABridgePolicy.denyAll();
        }
        CrossTenantA2ABridgePolicy.Builder builder = CrossTenantA2ABridgePolicy.builder();
        for (AiHarnessProperties.PeerBridge.RouteRule cfg : properties.getPeerBridge().getRoutes()) {
            if (cfg == null) {
                continue;
            }
            builder.allow(CrossTenantA2ABridgePolicy.RouteRule.builder()
                    .ruleId(cfg.getRuleId())
                    .sourceTenantId(cfg.getSourceTenantId())
                    .targetTenantId(cfg.getTargetTenantId())
                    .targetAgentEndpoint(cfg.getTargetAgentEndpoint())
                    .allowedScopes(cfg.getAllowedScopes())
                    .tokenEnvRef(cfg.getTokenEnvRef())
                    .outboundActorMap(cfg.getOutboundActorMap())
                    .inboundActorMap(cfg.getInboundActorMap())
                    .allowedTargetRecipients(cfg.getAllowedTargetRecipients())
                    .tokenTtlMillis(cfg.getTokenTtlMillis())
                    .build());
        }
        return builder.build();
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.github.lnyocly.ai4j.agent.a2a.OkHttpA2ABridgeTransport")
    static class A2ABridgeTransportConfiguration {

        @Bean
        @ConditionalOnMissingBean(CrossTenantA2ATransport.class)
        public CrossTenantA2ATransport crossTenantA2ATransport() {
            return new Ai4jA2ABridgeTransportAdapter();
        }
    }

    @Bean
    @ConditionalOnMissingBean(CrossTenantA2ABridgeService.class)
    public CrossTenantA2ABridgeService crossTenantA2ABridgeService(
            CrossTenantA2ABridgePolicy policy,
            ObjectProvider<PeerInboxStore> peerInboxStoreProvider,
            ObjectProvider<HarnessCenterSseHub> sseHubProvider,
            ObjectProvider<CrossTenantA2ATransport> transportProvider) {
        return new CrossTenantA2ABridgeService(
                policy,
                peerInboxStoreProvider == null ? null : peerInboxStoreProvider.getIfAvailable(),
                sseHubProvider == null ? null : sseHubProvider.getIfAvailable(),
                transportProvider == null ? null : transportProvider.getIfAvailable());
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.github.lnyocly.ai4j.plugin.redis.RedisHarnessLeaseNotifier")
    @ConditionalOnProperty(prefix = "ai4j.harness.redis", name = "enabled", havingValue = "true", matchIfMissing = false)
    static class RedisWakeConfiguration {

        @Bean
        @ConditionalOnMissingBean(RedisClientAdapter.class)
        public RedisClientAdapter harnessRedisClientAdapter(AiHarnessProperties properties) {
            AiHarnessProperties.Redis cfg = properties == null || properties.getRedis() == null
                    ? new AiHarnessProperties.Redis() : properties.getRedis();
            RedisConfig redisConfig = RedisConfig.builder()
                    .host(trimOrDefault(cfg.getHost(), "127.0.0.1"))
                    .port(cfg.getPort())
                    .password(cfg.getPassword())
                    .database(cfg.getDatabase())
                    .ssl(cfg.isSsl())
                    .keyPrefix(trimOrDefault(cfg.getKeyPrefix(), RedisHarnessLeaseNotifier.DEFAULT_KEY_PREFIX))
                    .defaultTtlSeconds(cfg.getTtlSeconds())
                    .build();
            return new JedisClientAdapter(redisConfig);
        }

        @Bean
        @ConditionalOnMissingBean(RedisHarnessLeaseNotifier.class)
        public RedisHarnessLeaseNotifier redisHarnessLeaseNotifier(RedisClientAdapter clientAdapter,
                                                                   AiHarnessProperties properties) {
            AiHarnessProperties.Redis cfg = properties == null || properties.getRedis() == null
                    ? new AiHarnessProperties.Redis() : properties.getRedis();
            return new RedisHarnessLeaseNotifier(
                    clientAdapter,
                    trimOrDefault(cfg.getKeyPrefix(), RedisHarnessLeaseNotifier.DEFAULT_KEY_PREFIX),
                    cfg.getTtlSeconds());
        }

        @Bean
        @ConditionalOnMissingBean(RedisWakeablePollCoordinator.class)
        public RedisWakeablePollCoordinator redisWakeablePollCoordinator(RedisHarnessLeaseNotifier notifier,
                                                                         AiHarnessProperties properties) {
            AiHarnessProperties effective = properties == null ? new AiHarnessProperties() : properties;
            AiHarnessProperties.Redis cfg = effective.getRedis() == null
                    ? new AiHarnessProperties.Redis() : effective.getRedis();
            String defaultTenantId = TenantContext.normalizeTenantId(
                    trimOrDefault(effective.getDefaultTenantId(), TenantContext.DEFAULT_TENANT_ID));
            return new RedisWakeablePollCoordinator(
                    notifier,
                    defaultTenantId,
                    cfg.getFallbackPollIntervalMs(),
                    cfg.getRecoveryProbeIntervalMs());
        }

        @Bean
        @ConditionalOnMissingBean(HarnessTenantWakePublisher.class)
        public HarnessTenantWakePublisher harnessTenantWakePublisher(final RedisHarnessLeaseNotifier notifier) {
            return new HarnessTenantWakePublisher() {
                @Override
                public void publishWake(String tenantId,
                                        String executionId,
                                        String scopeKey,
                                        String targetNodeId,
                                        String eventType) {
                    try {
                        notifier.publishWake(tenantId, executionId, scopeKey, targetNodeId, eventType);
                    } catch (RuntimeException ex) {
                        log.warn("Redis wake publish failed for tenant '{}' (DB remains authoritative): {}",
                                tenantId, ex.getMessage());
                    }
                }
            };
        }

        @Bean(destroyMethod = "close")
        @ConditionalOnMissingBean(RedisHarnessSseFanout.class)
        @ConditionalOnProperty(prefix = "ai4j.harness.redis", name = "sse-fanout-enabled",
                havingValue = "true", matchIfMissing = true)
        public RedisHarnessSseFanout redisHarnessSseFanout(RedisClientAdapter clientAdapter,
                                                           AiHarnessProperties properties) {
            AiHarnessProperties.Redis cfg = properties == null || properties.getRedis() == null
                    ? new AiHarnessProperties.Redis() : properties.getRedis();
            return new RedisHarnessSseFanout(
                    clientAdapter,
                    trimOrDefault(cfg.getSseKeyPrefix(), RedisHarnessSseFanout.DEFAULT_KEY_PREFIX));
        }

        @Bean
        @ConditionalOnMissingBean(HarnessSseFanoutBridge.class)
        @ConditionalOnProperty(prefix = "ai4j.harness.redis", name = "sse-fanout-enabled",
                havingValue = "true", matchIfMissing = true)
        public HarnessSseFanoutBridge harnessSseFanoutBridge(final RedisHarnessSseFanout fanout) {
            return new HarnessSseFanoutBridge() {
                @Override
                public String getReplicaId() {
                    return fanout.getReplicaId();
                }

                @Override
                public String getMode() {
                    return fanout.getMode();
                }

                @Override
                public void publish(String tenantId, List<HarnessEventRecord> events) {
                    fanout.publish(tenantId, events);
                }

                @Override
                public AutoCloseable subscribe(BiConsumer<String, List<HarnessEventRecord>> remoteEventConsumer) {
                    return fanout.subscribe(remoteEventConsumer);
                }

                @Override
                public Map<String, Object> statusSnapshot() {
                    return fanout.statusSnapshot();
                }
            };
        }
    }

    private static String trimOrDefault(String value, String fallback) {
        if (value == null || value.trim().isEmpty()) {
            return fallback;
        }
        return value.trim();
    }
}
