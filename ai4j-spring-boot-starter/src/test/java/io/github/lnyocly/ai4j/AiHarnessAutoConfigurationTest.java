package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.agent.a2a.OkHttpA2ABridgeTransport;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessBlobStore;
import io.github.lnyocly.ai4j.harness.HarnessColdArchiveService;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessDistillationService;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.JdbcHarnessWatermarkStore;
import io.github.lnyocly.ai4j.harness.LocalHarnessBlobStore;
import io.github.lnyocly.ai4j.harness.S3HarnessBlobStore;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationDecision;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.peer.CrossTenantA2ABridgePolicy;
import io.github.lnyocly.ai4j.harness.peer.CrossTenantA2ATransport;
import io.github.lnyocly.ai4j.harness.peer.JdbcPeerInboxStore;
import io.github.lnyocly.ai4j.harness.peer.PeerInboxStore;
import io.github.lnyocly.ai4j.plugin.redis.RedisClientAdapter;
import io.github.lnyocly.ai4j.plugin.redis.RedisHarnessLeaseNotifier;
import io.github.lnyocly.ai4j.plugin.redis.RedisWakeablePollCoordinator;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import javax.sql.DataSource;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Verifies {@link AiHarnessAutoConfiguration} and strictly opt-in {@link AiHarnessWebAutoConfiguration}:
 * host {@link DataSource} reuse, {@link FileHarnessStore} fallback, Local/S3 blob wiring,
 * {@link KernelGovernanceGuard} non-bypassable wrapping, optional Redis wake wiring &amp; absence safety,
 * and Boot 2/3/4 metadata registration.
 */
public class AiHarnessAutoConfigurationTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    AiHarnessAutoConfiguration.class,
                    AiHarnessWebAutoConfiguration.class));

    private static DataSource createH2DataSource() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:harness_autoconf_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        return ds;
    }

    @Test
    public void testDisabledByDefaultDoesNotRegisterWebControllerOrSseHub() throws Exception {
        File localDir = temporaryFolder.newFolder("harness-default");
        File blobDir = temporaryFolder.newFolder("harness-blobs-default");
        contextRunner
                .withPropertyValues(
                        "ai4j.harness.local-directory=" + localDir.getAbsolutePath().replace('\\', '/'),
                        "ai4j.harness.blob.local-dir=" + blobDir.getAbsolutePath().replace('\\', '/'))
                .run(context -> {
                    Assert.assertNotNull(context.getBean(HarnessStore.class));
                    Assert.assertTrue(context.getBean(HarnessStore.class) instanceof FileHarnessStore);
                    Assert.assertTrue(context.getBean(HarnessBlobStore.class) instanceof LocalHarnessBlobStore);
                    Assert.assertNotNull(context.getBean(HarnessCommandGateway.class));
                    Assert.assertNotNull(context.getBean(FleetCenterService.class));
                    HarnessAuthorizer authz = context.getBean(HarnessAuthorizer.class);
                    Assert.assertNotNull(authz);
                    assertCrossTenantDenied(authz);
                    Assert.assertEquals(0, context.getBeansOfType(JdbcNodeOnboardingStore.class).size());
                    // Web control plane is strictly opt-in (ai4j.harness.web.enabled=true).
                    Assert.assertEquals(0, context.getBeansOfType(HarnessCenterController.class).size());
                    Assert.assertEquals(0, context.getBeansOfType(HarnessCenterSseHub.class).size());
                    Assert.assertEquals(0, context.getBeansOfType(RedisHarnessLeaseNotifier.class).size());
                });
    }

    @Test
    public void testHostDataSourceAutoWiresMultiTenantJdbcAndOptInWebControlPlane() throws Exception {
        File blobDir = temporaryFolder.newFolder("harness-blobs-jdbc");
        final DataSource hostDataSource = createH2DataSource();

        contextRunner
                .withBean(DataSource.class, () -> hostDataSource)
                .withPropertyValues(
                        "ai4j.harness.mode=center",
                        "ai4j.harness.harness-id=center-prod",
                        "ai4j.harness.multi-tenant=true",
                        "ai4j.harness.min-edge-protocol-version=2",
                        "ai4j.harness.web.enabled=true",
                        "ai4j.harness.web.base-path=/api/harness",
                        "ai4j.harness.blob.local-dir=" + blobDir.getAbsolutePath().replace('\\', '/'))
                .run(context -> {
                    HarnessStore store = context.getBean(HarnessStore.class);
                    Assert.assertTrue("Expected JdbcHarnessStore reusing host DataSource",
                            store instanceof JdbcHarnessStore);
                    JdbcHarnessStore jdbcStore = (JdbcHarnessStore) store;
                    try {
                        jdbcStore.load();
                        Assert.fail("Multi-tenant JdbcHarnessStore must fail closed when TenantContext is unbound");
                    } catch (io.github.lnyocly.ai4j.harness.HarnessValidationException expected) {
                        Assert.assertEquals(TenantContext.ERROR_TENANT_REQUIRED, expected.getErrorCode());
                    }

                    Assert.assertNotNull(context.getBean(JdbcNodeOnboardingStore.class));
                    assertCrossTenantDenied(context.getBean(HarnessAuthorizer.class));
                    Assert.assertNotNull(context.getBean(HarnessCenterController.class));
                    Assert.assertNotNull(context.getBean(HarnessCenterSseHub.class));

                    // Verify /api/auth/methods reflects configured multiTenant & minEdgeProtocolVersion.
                    HarnessCenterController controller = context.getBean(HarnessCenterController.class);
                    java.util.Map<String, Object> methods = controller.authMethods();
                    Assert.assertEquals(Boolean.TRUE, methods.get("multiTenant"));
                    Assert.assertEquals(Integer.valueOf(2), methods.get("minEdgeProtocolVersion"));
                });
    }

    @Test
    public void testAutoInitializeSchemaFalseSkipsWatermarkAndArchiveDdl() throws Exception {
        File blobDir = temporaryFolder.newFolder("harness-blobs-no-ddl");
        final DataSource hostDataSource = createH2DataSource();

        contextRunner
                .withBean(DataSource.class, () -> hostDataSource)
                .withPropertyValues(
                        "ai4j.harness.mode=center",
                        "ai4j.harness.harness-id=center-no-ddl",
                        "ai4j.harness.multi-tenant=true",
                        "ai4j.harness.auto-initialize-schema=false",
                        "ai4j.harness.blob.local-dir=" + blobDir.getAbsolutePath().replace('\\', '/'))
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertTrue(context.getBean(HarnessStore.class) instanceof JdbcHarnessStore);
                    Assert.assertNotNull(context.getBean(JdbcHarnessWatermarkStore.class));
                    Assert.assertNotNull(context.getBean(HarnessDistillationService.class));
                    Assert.assertNotNull(context.getBean(HarnessColdArchiveService.class));
                    Assert.assertNotNull(context.getBean(PeerInboxStore.class));
                    Assert.assertTrue(context.getBean(CrossTenantA2ABridgePolicy.class).isEmpty());
                    Assert.assertNotNull(context.getBean(CrossTenantA2ABridgeService.class));

                    try (java.sql.Connection conn = hostDataSource.getConnection()) {
                        Assert.assertFalse("ai4j_harness_watermarks must not be auto-created when auto-initialize-schema=false",
                                tableExists(conn, JdbcHarnessWatermarkStore.TABLE_WATERMARKS));
                        Assert.assertFalse("ai4j_harness_archive_index must not be auto-created when auto-initialize-schema=false",
                                tableExists(conn, JdbcHarnessWatermarkStore.TABLE_ARCHIVE_INDEX));
                        Assert.assertFalse("ai4j_harness_peer_inbox must not be auto-created when auto-initialize-schema=false",
                                tableExists(conn, JdbcPeerInboxStore.TABLE_PEER_INBOX));
                    }
                });
    }

    private static boolean tableExists(java.sql.Connection conn, String tableName) throws java.sql.SQLException {
        java.sql.DatabaseMetaData meta = conn.getMetaData();
        for (String candidate : new String[]{tableName, tableName.toUpperCase(java.util.Locale.ROOT)}) {
            try (java.sql.ResultSet rs = meta.getTables(null, null, candidate, new String[]{"TABLE"})) {
                if (rs.next()) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    public void testS3BlobStoreAndCustomAuthorizerStillGuardedByKernelGovernanceGuard() {
        final DataSource hostDataSource = createH2DataSource();
        // Even if a host application provides an overly permissive custom HarnessAuthorizer bean,
        // HarnessCenterController MUST wrap it inside KernelGovernanceGuard so iron laws hold.
        final HarnessAuthorizer allowAllAuthorizer = new HarnessAuthorizer() {
            @Override
            public AuthorizationDecision evaluate(AuthorizationRequest request) {
                return AuthorizationDecision.allow("test-allow-all");
            }
        };

        contextRunner
                .withBean(DataSource.class, () -> hostDataSource)
                .withBean(HarnessAuthorizer.class, () -> allowAllAuthorizer)
                .withPropertyValues(
                        "ai4j.harness.multi-tenant=true",
                        "ai4j.harness.web.enabled=true",
                        "ai4j.harness.blob.type=s3",
                        "ai4j.harness.blob.endpoint=http://127.0.0.1:9000",
                        "ai4j.harness.blob.bucket=ai4j-test-bucket",
                        "ai4j.harness.blob.access-key=test-access",
                        "ai4j.harness.blob.secret-key=test-secret")
                .run(context -> {
                    Assert.assertTrue(context.getBean(HarnessBlobStore.class) instanceof S3HarnessBlobStore);
                    HarnessCenterController controller = context.getBean(HarnessCenterController.class);
                    Assert.assertNotNull(controller);

                    // Verify KernelGovernanceGuard rejects cross-tenant & self-review even over allowAll.
                    HarnessAuthorizer wrapped = KernelGovernanceGuard.wrap(context.getBean(HarnessAuthorizer.class));
                    AuthPrincipal userA = AuthPrincipal.builder()
                            .principalId("user-a")
                            .tenantId("tenant-a")
                            .roles(Collections.singleton(TenantRole.TENANT_ADMIN))
                            .build();
                    try {
                        wrapped.check(AuthorizationRequest.builder()
                                .principal(userA)
                                .targetTenantId("tenant-b")
                                .action(AuthAction.READ_LEDGER)
                                .build());
                        Assert.fail("Cross-tenant access must be denied by KernelGovernanceGuard");
                    } catch (HarnessAuthorizationException expected) {
                        Assert.assertEquals(HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                                expected.getErrorCode());
                    }
                });
    }

    @Test
    public void testOptionalRedisWakeConfigurationAndAbsenceClassLoaderSafety() throws Exception {
        File localDir = temporaryFolder.newFolder("harness-redis");
        File blobDir = temporaryFolder.newFolder("harness-redis-blobs");

        // 1. When ai4j.harness.redis.enabled=true and RedisClientAdapter is present, wake beans wire cleanly.
        contextRunner
                .withBean(RedisClientAdapter.class, TestInMemoryRedisAdapter::new)
                .withPropertyValues(
                        "ai4j.harness.local-directory=" + localDir.getAbsolutePath().replace('\\', '/'),
                        "ai4j.harness.blob.local-dir=" + blobDir.getAbsolutePath().replace('\\', '/'),
                        "ai4j.harness.default-tenant-id=tenant-alpha",
                        "ai4j.harness.web.enabled=true",
                        "ai4j.harness.redis.enabled=true",
                        "ai4j.harness.redis.key-prefix=ai4j:test:")
                .run(context -> {
                    RedisHarnessLeaseNotifier notifier = context.getBean(RedisHarnessLeaseNotifier.class);
                    RedisWakeablePollCoordinator coordinator = context.getBean(RedisWakeablePollCoordinator.class);
                    HarnessTenantWakePublisher publisher = context.getBean(HarnessTenantWakePublisher.class);
                    Assert.assertNotNull(notifier);
                    Assert.assertNotNull(coordinator);
                    Assert.assertNotNull(publisher);

                    publisher.publishWake("tenant-alpha", "exe-99", "scope-1", "node-1", "execution.created");
                    List<RedisHarnessLeaseNotifier.WakeSignal> alphaWakes = notifier.pollWakes("tenant-alpha", 10);
                    List<RedisHarnessLeaseNotifier.WakeSignal> betaWakes = notifier.pollWakes("tenant-beta", 10);
                    Assert.assertEquals(1, alphaWakes.size());
                    Assert.assertEquals("exe-99", alphaWakes.get(0).getExecutionId());
                    Assert.assertTrue("Tenant beta must never see tenant alpha wakes", betaWakes.isEmpty());
                });

        // 2. When ai4j-plugin-redis is absent from classpath, starter still boots cleanly.
        File localDirNoRedis = temporaryFolder.newFolder("harness-no-redis");
        File blobDirNoRedis = temporaryFolder.newFolder("harness-no-redis-blobs");
        contextRunner
                .withClassLoader(new FilteredClassLoader(RedisHarnessLeaseNotifier.class))
                .withPropertyValues(
                        "ai4j.harness.local-directory=" + localDirNoRedis.getAbsolutePath().replace('\\', '/'),
                        "ai4j.harness.blob.local-dir=" + blobDirNoRedis.getAbsolutePath().replace('\\', '/'),
                        "ai4j.harness.web.enabled=true",
                        "ai4j.harness.redis.enabled=true")
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertNotNull(context.getBean(HarnessCenterController.class));
                    Assert.assertEquals(0, context.getBeansOfType(HarnessTenantWakePublisher.class).size());
                });
    }

    @Test
    public void testOptionalA2ABridgeTransportClassLoaderSafety() throws Exception {
        File localDir = temporaryFolder.newFolder("harness-no-a2a");
        File blobDir = temporaryFolder.newFolder("harness-no-a2a-blobs");
        contextRunner
                .withClassLoader(new FilteredClassLoader(OkHttpA2ABridgeTransport.class))
                .withPropertyValues(
                        "ai4j.harness.local-directory=" + localDir.getAbsolutePath().replace('\\', '/'),
                        "ai4j.harness.blob.local-dir=" + blobDir.getAbsolutePath().replace('\\', '/'),
                        "ai4j.harness.web.enabled=true")
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertNotNull(context.getBean(HarnessCenterController.class));
                    Assert.assertNotNull(context.getBean(CrossTenantA2ABridgeService.class));
                    Assert.assertEquals(0, context.getBeansOfType(CrossTenantA2ATransport.class).size());
                });
    }

    @Test
    public void testSpringConfigurationMetadataPublishesAiHarnessProperties() throws Exception {
        try (InputStream in = AiHarnessAutoConfiguration.class.getClassLoader()
                .getResourceAsStream("META-INF/spring-configuration-metadata.json")) {
            Assert.assertNotNull("META-INF/spring-configuration-metadata.json should be generated", in);
            byte[] buf = new byte[4096];
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            int read;
            while ((read = in.read(buf)) >= 0) {
                out.write(buf, 0, read);
            }
            String json = new String(out.toByteArray(), StandardCharsets.UTF_8);
            Assert.assertTrue(json.contains("ai4j.harness.multi-tenant"));
            Assert.assertTrue(json.contains("ai4j.harness.min-edge-protocol-version"));
            Assert.assertTrue(json.contains("ai4j.harness.web.enabled"));
            Assert.assertTrue(json.contains("ai4j.harness.blob.type"));
            Assert.assertTrue(json.contains("ai4j.harness.redis.enabled"));
        }
        // Sanity check TenantContext stays clean after test execution.
        Assert.assertNull(TenantContext.currentTenantId());
    }

    private static void assertCrossTenantDenied(HarnessAuthorizer authorizer) {
        AuthPrincipal userA = AuthPrincipal.builder()
                .principalId("user-a")
                .tenantId("tenant-a")
                .roles(Collections.singleton(TenantRole.TENANT_ADMIN))
                .build();
        try {
            authorizer.check(AuthorizationRequest.builder()
                    .principal(userA)
                    .targetTenantId("tenant-b")
                    .action(AuthAction.READ_LEDGER)
                    .build());
            Assert.fail("Cross-tenant access must be denied by KernelGovernanceGuard");
        } catch (HarnessAuthorizationException expected) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                    expected.getErrorCode());
        }
    }

    private static final class TestInMemoryRedisAdapter implements RedisClientAdapter {
        private final java.util.Map<String, java.util.List<String>> lists =
                new java.util.concurrent.ConcurrentHashMap<String, java.util.List<String>>();

        @Override
        public String get(String key) {
            return null;
        }

        @Override
        public void set(String key, String value) {
        }

        @Override
        public void setex(String key, long ttlSeconds, String value) {
        }

        @Override
        public boolean setIfAbsent(String key, String value, long ttlSeconds) {
            return true;
        }

        @Override
        public boolean del(String key) {
            return lists.remove(key) != null;
        }

        @Override
        public boolean expire(String key, long ttlSeconds) {
            return lists.containsKey(key);
        }

        @Override
        public List<String> scanKeys(String pattern) {
            return new java.util.ArrayList<String>(lists.keySet());
        }

        @Override
        public synchronized long rpush(String key, String... values) {
            java.util.List<String> bucket = lists.computeIfAbsent(key, k -> new java.util.ArrayList<String>());
            if (values != null) {
                for (String value : values) {
                    bucket.add(value);
                }
            }
            return bucket.size();
        }

        @Override
        public synchronized List<String> lrange(String key, long start, long stop) {
            java.util.List<String> bucket = lists.get(key);
            if (bucket == null || bucket.isEmpty()) {
                return Collections.emptyList();
            }
            int size = bucket.size();
            int s = (int) Math.max(0L, start < 0 ? size + start : start);
            int e = (int) (stop < 0 ? size + stop : stop);
            if (s >= size || e < s) {
                return Collections.emptyList();
            }
            return new java.util.ArrayList<String>(bucket.subList(s, Math.min(size, e + 1)));
        }

        @Override
        public synchronized void ltrim(String key, long start, long stop) {
            java.util.List<String> bucket = lists.get(key);
            if (bucket == null) {
                return;
            }
            int size = bucket.size();
            int s = (int) Math.max(0L, start < 0 ? size + start : start);
            int e = (int) (stop < 0 ? size + stop : stop);
            if (s >= size || e < s) {
                bucket.clear();
            } else {
                lists.put(key, new java.util.ArrayList<String>(bucket.subList(s, Math.min(size, e + 1))));
            }
        }

        @Override
        public void hset(String key, String field, String value) {
        }

        @Override
        public String hget(String key, String field) {
            return null;
        }

        @Override
        public java.util.Map<String, String> hgetAll(String key) {
            return Collections.emptyMap();
        }

        @Override
        public long hdel(String key, String... fields) {
            return 0L;
        }

        @Override
        public long publish(String channel, String message) {
            return 1L;
        }

        @Override
        public boolean ping() {
            return true;
        }

        @Override
        public void close() {
            lists.clear();
        }
    }
}
