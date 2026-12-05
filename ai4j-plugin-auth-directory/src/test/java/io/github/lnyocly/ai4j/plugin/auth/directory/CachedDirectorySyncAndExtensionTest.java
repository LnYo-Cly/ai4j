package io.github.lnyocly.ai4j.plugin.auth.directory;

import io.github.lnyocly.ai4j.extension.Ai4jExtension;
import io.github.lnyocly.ai4j.extension.DiscoveredExtension;
import io.github.lnyocly.ai4j.extension.ExtensionCapability;
import io.github.lnyocly.ai4j.extension.ExtensionContext;
import io.github.lnyocly.ai4j.extension.ExtensionManifest;
import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthServiceKeys;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * End-to-end offline tests for {@link CachedDirectorySyncService}, {@link InMemoryDirectoryCacheStore},
 * H2 {@link JdbcDirectoryCacheStore}, dual-tenant isolation, zero-HTTP hot reads, 429 fallback
 * snapshot preservation, offboarding session revocation, and {@link AuthDirectoryExtension} ServiceLoader lifecycle.
 */
public class CachedDirectorySyncAndExtensionTest {

    private MockWebServer server;
    private OkHttpClient httpClient;

    @Before
    public void setUp() throws IOException {
        server = new MockWebServer();
        server.start(java.net.InetAddress.getByName("127.0.0.1"), 0);
        httpClient = DirectoryHttpTransport.createDefaultClient(3000L, 3000L);
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getPort() + "/";
    }

    @After
    public void tearDown() throws IOException {
        if (httpClient != null) {
            httpClient.dispatcher().executorService().shutdownNow();
            httpClient.connectionPool().evictAll();
        }
        if (server != null) {
            server.shutdown();
        }
    }

    @Test
    public void dualTenantHardIsolationZeroHttpHotReadsAndRateLimitPreservesHealthySnapshot() {
        final AtomicBoolean failTenantAWith429 = new AtomicBoolean(false);
        final AtomicInteger tokenFetchA = new AtomicInteger(0);
        final AtomicInteger tokenFetchB = new AtomicInteger(0);
        final AtomicLong clockMs = new AtomicLong(1_760_000_000_000L);

        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                String body = request.getBody().readUtf8();
                if ("/open-apis/auth/v3/tenant_access_token/internal".equals(path)) {
                    if (body.contains("app-tenant-a")) {
                        tokenFetchA.incrementAndGet();
                        return json("{\"code\":0,\"tenant_access_token\":\"tok-tenant-a\",\"expire\":7200}");
                    }
                    if (body.contains("app-tenant-b")) {
                        tokenFetchB.incrementAndGet();
                        return json("{\"code\":0,\"tenant_access_token\":\"tok-tenant-b\",\"expire\":7200}");
                    }
                    return json("{\"code\":10003,\"msg\":\"unknown app\"}");
                }
                String auth = request.getHeader("Authorization");
                if ("Bearer tok-tenant-a".equals(auth)) {
                    if (failTenantAWith429.get()) {
                        return new MockResponse().setResponseCode(429).setBody("{\"code\":99991400}");
                    }
                    if (path != null && path.contains("/departments/0/children")) {
                        return json("{\"code\":0,\"data\":{\"has_more\":false,\"items\":["
                                + "{\"open_department_id\":\"dept-a\",\"name\":\"Alpha Eng\",\"parent_department_id\":\"0\"}]}}");
                    }
                    if (path != null && path.contains("department_id=dept-a")) {
                        return json("{\"code\":0,\"data\":{\"has_more\":false,\"items\":["
                                + "{\"open_id\":\"emp-alpha\",\"name\":\"Alice Alpha\",\"department_ids\":[\"dept-a\"]}]}}");
                    }
                    return json("{\"code\":0,\"data\":{\"has_more\":false,\"items\":[]}}");
                }
                if ("Bearer tok-tenant-b".equals(auth)) {
                    if (path != null && path.contains("/departments/0/children")) {
                        return json("{\"code\":0,\"data\":{\"has_more\":false,\"items\":["
                                + "{\"open_department_id\":\"dept-b\",\"name\":\"Beta Ops\",\"parent_department_id\":\"0\"}]}}");
                    }
                    if (path != null && path.contains("department_id=dept-b")) {
                        return json("{\"code\":0,\"data\":{\"has_more\":false,\"items\":["
                                + "{\"open_id\":\"emp-beta\",\"name\":\"Bob Beta\",\"department_ids\":[\"dept-b\"]}]}}");
                    }
                    return json("{\"code\":0,\"data\":{\"has_more\":false,\"items\":[]}}");
                }
                return new MockResponse().setResponseCode(401);
            }
        });

        TenantDirectoryConfig cfgA = TenantDirectoryConfig.builder()
                .tenantId("tenant-a")
                .providerType(DirectoryProviderType.FEISHU)
                .appIdOrCorpId("app-tenant-a")
                .secretSupplier(SecretSupplier.ofValue("secret-a"))
                .apiBaseUrl(baseUrl())
                .maxRetries(2)
                .initialBackoffMs(1L)
                .cacheTtlSeconds(60L)
                .build();
        TenantDirectoryConfig cfgB = TenantDirectoryConfig.builder()
                .tenantId("tenant-b")
                .providerType(DirectoryProviderType.FEISHU)
                .appIdOrCorpId("app-tenant-b")
                .secretSupplier(SecretSupplier.ofValue("secret-b"))
                .apiBaseUrl(baseUrl())
                .maxRetries(2)
                .initialBackoffMs(1L)
                .cacheTtlSeconds(60L)
                .build();

        DirectorySyncConfig syncConfig = DirectorySyncConfig.builder()
                .tenant(cfgA)
                .tenant(cfgB)
                .build();
        InMemoryDirectoryCacheStore cache = new InMemoryDirectoryCacheStore(clockMs::get);
        TenantAccessTokenCache tokenCache = new TenantAccessTokenCache(clockMs::get);
        DirectoryHttpTransport transport = new DirectoryHttpTransport(httpClient, millis -> { });

        try (CachedDirectorySyncService service = new CachedDirectorySyncService(
                syncConfig,
                cache,
                CachedDirectorySyncService.createDefaultClients(transport, tokenCache, clockMs::get),
                clockMs::get,
                null)) {

            Map<String, DirectorySyncResult> results = service.syncAllTenants();
            Assert.assertEquals(2, results.size());
            Assert.assertEquals(1, tokenFetchA.get());
            Assert.assertEquals(1, tokenFetchB.get());

            // Snapshot HTTP count BEFORE hot-path reads
            int httpCallsAfterSync = server.getRequestCount();

            // Strict tenant isolation
            Assert.assertTrue(service.findPrincipal("tenant-a", "emp-alpha").isPresent());
            Assert.assertFalse(service.findPrincipal("tenant-a", "emp-beta").isPresent());
            Assert.assertTrue(service.findPrincipal("tenant-b", "emp-beta").isPresent());
            Assert.assertFalse(service.findPrincipal("tenant-b", "emp-alpha").isPresent());

            Assert.assertEquals(1, service.listDepartments("tenant-a").size());
            Assert.assertEquals("dept-a", service.listDepartments("tenant-a").get(0).getDepartmentId());
            Assert.assertFalse(service.findDepartment("tenant-a", "dept-b").isPresent());
            Assert.assertEquals(1, service.listDepartmentMembers("tenant-b", "dept-b").size());
            Assert.assertTrue(service.listDepartmentMembers("tenant-a", "dept-b").isEmpty());

            // Unconfigured tenant reads return empty & sync fails explicitly
            Assert.assertFalse(service.findPrincipal("tenant-unknown", "emp-alpha").isPresent());
            Assert.assertTrue(service.listDepartments("tenant-unknown").isEmpty());

            // Verify ZERO external HTTP calls occurred during all hot-path reads
            Assert.assertEquals("hot reads must never call external API",
                    httpCallsAfterSync, server.getRequestCount());

            try {
                service.syncTenant("tenant-unknown");
                Assert.fail("Expected ERROR_TENANT_NOT_CONFIGURED");
            } catch (DirectorySyncException ex) {
                Assert.assertEquals(DirectorySyncException.ERROR_TENANT_NOT_CONFIGURED, ex.getErrorCode());
            }

            // TTL staleness check
            Assert.assertFalse(service.isCacheStale("tenant-a"));
            clockMs.addAndGet(61_000L);
            Assert.assertTrue(service.isCacheStale("tenant-a"));

            // 429 exceeding maxRetries fails gracefully AND preserves the previous healthy snapshot
            failTenantAWith429.set(true);
            try {
                service.syncTenant("tenant-a");
                Assert.fail("Expected ERROR_RATE_LIMITED");
            } catch (DirectorySyncException ex) {
                Assert.assertEquals(DirectorySyncException.ERROR_RATE_LIMITED, ex.getErrorCode());
            }
            Assert.assertTrue("previous healthy snapshot must survive failed sync",
                    service.findPrincipal("tenant-a", "emp-alpha").isPresent());
            Assert.assertEquals(1, service.listDepartments("tenant-a").size());
        }
    }

    @Test
    public void offboardingSoftDisablesMemberRevokesSessionsAndPreservesAuditInBothMemoryAndJdbcH2() {
        runOffboardingScenario(new InMemoryDirectoryCacheStore());

        JdbcDataSource h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:dir_offboard_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        h2.setUser("sa");
        h2.setPassword("");
        JdbcDirectoryCacheStore jdbcStore = new JdbcDirectoryCacheStore(h2, HarnessSqlDialect.H2, true);
        Assert.assertTrue(jdbcStore.isRlsEnforced());
        runOffboardingScenario(jdbcStore);
    }

    private void runOffboardingScenario(DirectoryCacheStore cacheStore) {
        final AtomicInteger syncRound = new AtomicInteger(1);
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                if (path != null && path.startsWith("/cgi-bin/gettoken?")) {
                    return json("{\"errcode\":0,\"access_token\":\"wc-offboard-tok\",\"expires_in\":7200}");
                }
                if (path != null && path.startsWith("/cgi-bin/department/simplelist?")) {
                    return json("{\"errcode\":0,\"department_id\":["
                            + "{\"id\":1,\"parentid\":0,\"name\":\"Root\"},"
                            + "{\"id\":2,\"parentid\":1,\"name\":\"Core\"}]}");
                }
                if (path != null && path.startsWith("/cgi-bin/user/simplelist?")) {
                    if (syncRound.get() == 1) {
                        return json("{\"errcode\":0,\"userlist\":["
                                + "{\"userid\":\"alice\",\"name\":\"Alice\",\"department\":[2]},"
                                + "{\"userid\":\"bob\",\"name\":\"Bob\",\"department\":[2]}]}");
                    }
                    // Round 2 & 3: Bob left / removed from visible scope
                    return json("{\"errcode\":0,\"userlist\":["
                            + "{\"userid\":\"alice\",\"name\":\"Alice\",\"department\":[2]}]}");
                }
                return new MockResponse().setResponseCode(404);
            }
        });

        TenantDirectoryConfig cfg = TenantDirectoryConfig.builder()
                .tenantId("tenant-corp")
                .providerType(DirectoryProviderType.WECOM)
                .appIdOrCorpId("ww-corp")
                .secretSupplier(SecretSupplier.ofValue("secret-corp"))
                .apiBaseUrl(baseUrl())
                .build();

        RecordingIdentityProvider idp = new RecordingIdentityProvider();
        DirectoryHttpTransport transport = new DirectoryHttpTransport(httpClient, millis -> { });
        try (CachedDirectorySyncService service = new CachedDirectorySyncService(
                DirectorySyncConfig.builder().tenant(cfg).build(),
                cacheStore,
                CachedDirectorySyncService.createDefaultClients(transport, new TenantAccessTokenCache(),
                        System::currentTimeMillis),
                System::currentTimeMillis,
                null)) {

            service.bindIdentityProvider(idp);

            // Round 1: Alice & Bob active
            DirectorySyncResult r1 = service.syncTenant("tenant-corp");
            Assert.assertEquals(2, r1.getActiveMemberCount());
            Assert.assertEquals(0, r1.getDisabledMemberCount());
            Assert.assertTrue(r1.getNewlyOffboardedPrincipalIds().isEmpty());
            Assert.assertEquals("/1/2", service.findPrincipal("tenant-corp", "bob").get().getDepartmentPath());
            Assert.assertTrue(idp.revocations.isEmpty());

            // Round 2: Bob offboarded -> soft DISABLED + immediate revokeSubjectSessions
            syncRound.set(2);
            DirectorySyncResult r2 = service.syncTenant("tenant-corp");
            Assert.assertEquals(1, r2.getActiveMemberCount());
            Assert.assertEquals(1, r2.getDisabledMemberCount());
            Assert.assertEquals(1, r2.getNewlyOffboardedPrincipalIds().size());
            Assert.assertEquals("bob", r2.getNewlyOffboardedPrincipalIds().get(0));

            Assert.assertFalse("active lookup must exclude DISABLED member",
                    service.findPrincipal("tenant-corp", "bob").isPresent());
            Assert.assertEquals(1, service.listDepartmentMembers("tenant-corp", "2").size());

            // Audit lookup preserves historical attribution
            AuthPrincipal bobAudit = service.findPrincipalIncludingDisabled("tenant-corp", "bob").orElse(null);
            Assert.assertNotNull("audit lookup must retain DISABLED member", bobAudit);
            Assert.assertEquals("Bob", bobAudit.getDisplayName());
            Assert.assertEquals("DISABLED", bobAudit.getAttributes().get("directory_status"));

            // Session revocation callback fired once with deviceId == null (all devices)
            Assert.assertEquals(1, idp.revocations.size());
            Assert.assertEquals("tenant-corp:bob:null", idp.revocations.get(0));

            // Round 3: Bob remains DISABLED -> must NOT duplicate revocation callback
            syncRound.set(3);
            DirectorySyncResult r3 = service.syncTenant("tenant-corp");
            Assert.assertEquals(1, r3.getDisabledMemberCount());
            Assert.assertTrue(r3.getNewlyOffboardedPrincipalIds().isEmpty());
            Assert.assertEquals(1, idp.revocations.size());
        }
    }

    @Test
    public void serviceLoaderDiscoversExtensionRespectsEnableGateAndInjectsIdentityProvider() {
        ExtensionRegistry registry = ExtensionRegistry.discover();
        DiscoveredExtension found = null;
        for (DiscoveredExtension ext : registry.list()) {
            if (AuthDirectoryExtension.EXTENSION_ID.equals(ext.getManifest().getId())) {
                found = ext;
                break;
            }
        }
        Assert.assertNotNull("auth-directory must be discovered via ServiceLoader", found);
        Assert.assertFalse("must be disabled by default until explicitly enabled", found.isEnabled());
        Assert.assertTrue(found.getManifest().hasCapability(ExtensionCapability.DIRECTORY));
        Assert.assertFalse(registry.findService(HarnessAuthServiceKeys.DIRECTORY_RESOLVER).isPresent());
        Assert.assertFalse(registry.findService(AuthDirectoryExtension.SYNC_SERVICE_KEY).isPresent());

        registry.enable(AuthDirectoryExtension.EXTENSION_ID);
        DirectoryResolver resolver = registry.service(HarnessAuthServiceKeys.DIRECTORY_RESOLVER);
        CachedDirectorySyncService syncService = registry.service(AuthDirectoryExtension.SYNC_SERVICE_KEY);
        Assert.assertEquals(CachedDirectorySyncService.RESOLVER_ID, resolver.resolverId());
        Assert.assertSame(resolver, syncService);

        syncService.startScheduler();
        Assert.assertTrue(syncService.isSchedulerRunning());

        registry.disable(AuthDirectoryExtension.EXTENSION_ID);
        Assert.assertTrue(syncService.isClosed());
        Assert.assertFalse(syncService.isSchedulerRunning());
        Assert.assertFalse(registry.findService(HarnessAuthServiceKeys.DIRECTORY_RESOLVER).isPresent());
    }

    @Test
    public void extensionAutoWiresIdentityProviderOffboardingHook() {
        final AtomicInteger round = new AtomicInteger(1);
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                if (path != null && path.startsWith("/cgi-bin/gettoken?")) {
                    return json("{\"errcode\":0,\"access_token\":\"tok-ext\",\"expires_in\":7200}");
                }
                if (path != null && path.startsWith("/cgi-bin/department/simplelist?")) {
                    return json("{\"errcode\":0,\"department_id\":[{\"id\":1,\"parentid\":0}]}");
                }
                if (path != null && path.startsWith("/cgi-bin/user/simplelist?")) {
                    if (round.get() == 1) {
                        return json("{\"errcode\":0,\"userlist\":[{\"userid\":\"u_ext\",\"department\":[1]}]}");
                    }
                    return json("{\"errcode\":0,\"userlist\":[]}");
                }
                return new MockResponse().setResponseCode(404);
            }
        });

        final RecordingIdentityProvider idp = new RecordingIdentityProvider();
        Ai4jExtension idpStubExtension = new Ai4jExtension() {
            @Override
            public ExtensionManifest manifest() {
                return ExtensionManifest.builder()
                        .id("test-idp-stub")
                        .name("Test IDP Stub")
                        .version("1.0.0")
                        .capability(ExtensionCapability.AUTH)
                        .build();
            }

            @Override
            public void apply(ExtensionContext context) {
                context.provide(HarnessAuthServiceKeys.IDENTITY_PROVIDER, idp);
            }
        };

        DirectorySyncConfig cfg = DirectorySyncConfig.builder()
                .tenant(TenantDirectoryConfig.builder()
                        .tenantId("tenant-ext")
                        .providerType(DirectoryProviderType.WECOM)
                        .appIdOrCorpId("ww-ext")
                        .secretSupplier(SecretSupplier.ofValue("secret-ext"))
                        .apiBaseUrl(baseUrl())
                        .build())
                .build();

        ExtensionRegistry registry = ExtensionRegistry.of(idpStubExtension, new AuthDirectoryExtension(cfg));
        registry.enable("test-idp-stub").enable(AuthDirectoryExtension.EXTENSION_ID);

        CachedDirectorySyncService sync = registry.service(AuthDirectoryExtension.SYNC_SERVICE_KEY);
        sync.syncTenant("tenant-ext");
        round.set(2);
        sync.syncTenant("tenant-ext");

        Assert.assertEquals(1, idp.revocations.size());
        Assert.assertEquals("tenant-ext:u_ext:null", idp.revocations.get(0));
        registry.close();
        Assert.assertTrue(sync.isClosed());
    }

    private static MockResponse json(String body) {
        return new MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json; charset=utf-8")
                .setBody(body);
    }

    private static final class RecordingIdentityProvider implements IdentityProvider {

        private final List<String> revocations = new CopyOnWriteArrayList<String>();

        @Override
        public String providerId() {
            return "test-recording-idp";
        }

        @Override
        public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder()
                    .providerId(providerId())
                    .authMode(AuthCapabilityManifest.AuthMode.LOCAL_SINGLE_OWNER)
                    .build();
        }

        @Override
        public AuthSession authenticate(AuthCredentials credentials) {
            throw new UnsupportedOperationException("not used");
        }

        @Override
        public AuthPrincipal verifyToken(String token) {
            throw new UnsupportedOperationException("not used");
        }

        @Override
        public void revokeToken(String token) {
            // no-op
        }

        @Override
        public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
            revocations.add(tenantId + ":" + principalId + ":" + String.valueOf(deviceId));
        }
    }
}
