package io.github.lnyocly.ai4j.plugin.auth.directory;

import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 100% offline {@link MockWebServer} verification suite for Feishu, DingTalk, and WeCom
 * strictly read-only enterprise directory clients.
 */
public class EnterpriseDirectoryClientsMockTest {

    private MockWebServer server;
    private OkHttpClient httpClient;
    private final List<Long> recordedBackoffs = new ArrayList<Long>();

    @Before
    public void setUp() throws IOException {
        server = new MockWebServer();
        server.start(java.net.InetAddress.getByName("127.0.0.1"), 0);
        httpClient = DirectoryHttpTransport.createDefaultClient(3000L, 3000L);
        recordedBackoffs.clear();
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

    private DirectoryHttpTransport fastTransport() {
        return new DirectoryHttpTransport(httpClient, new DirectoryHttpTransport.BackoffSleeper() {
            @Override
            public void sleep(long millis) {
                recordedBackoffs.add(Long.valueOf(millis));
            }
        });
    }

    @Test
    public void feishuMultiPagePaginationMinimalPiiAndTokenRefresh() {
        final AtomicLong clockMs = new AtomicLong(1_760_000_000_000L);
        final AtomicInteger tokenCalls = new AtomicInteger(0);
        final AtomicInteger deptPageCalls = new AtomicInteger(0);

        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                if ("/open-apis/auth/v3/tenant_access_token/internal".equals(path)) {
                    int call = tokenCalls.incrementAndGet();
                    return jsonResponse("{\"code\":0,\"msg\":\"ok\",\"tenant_access_token\":\"fs-tok-"
                            + call + "\",\"expire\":120}");
                }
                if (path != null && path.startsWith("/open-apis/contact/v3/departments/0/children")) {
                    // Simulate expired token on very first call of second sync
                    if ("Bearer fs-tok-1".equals(request.getHeader("Authorization"))
                            && deptPageCalls.get() >= 2) {
                        return jsonResponse("{\"code\":99991663,\"msg\":\"tenant_access_token invalid\"}");
                    }
                    deptPageCalls.incrementAndGet();
                    if (!path.contains("page_token=")) {
                        return jsonResponse("{\"code\":0,\"data\":{\"has_more\":true,\"page_token\":\"dp-2\","
                                + "\"items\":[{\"open_department_id\":\"root\",\"name\":\"HQ\",\"parent_department_id\":\"0\"},"
                                + "{\"open_department_id\":\"eng\",\"name\":\"Engineering\",\"parent_department_id\":\"root\"}]}}");
                    }
                    return jsonResponse("{\"code\":0,\"data\":{\"has_more\":false,"
                            + "\"items\":[{\"open_department_id\":\"backend\",\"name\":\"Backend\",\"parent_department_id\":\"eng\"}]}}");
                }
                if (path != null && path.startsWith("/open-apis/contact/v3/users/find_by_department")) {
                    if (path.contains("department_id=backend") && !path.contains("page_token=")) {
                        return jsonResponse("{\"code\":0,\"data\":{\"has_more\":true,\"page_token\":\"up-2\","
                                + "\"items\":[{\"open_id\":\"ou_alice\",\"union_id\":\"on_alice\",\"name\":\"Alice\","
                                + "\"email\":\"alice@corp.test\",\"mobile\":\"+8613800000001\","
                                + "\"department_ids\":[\"backend\",\"eng\"]}]}}");
                    }
                    if (path.contains("department_id=backend") && path.contains("page_token=up-2")) {
                        return jsonResponse("{\"code\":0,\"data\":{\"has_more\":false,"
                                + "\"items\":[{\"open_id\":\"ou_bob\",\"union_id\":\"on_bob\",\"name\":\"Bob\","
                                + "\"enterprise_email\":\"bob@corp.test\",\"department_ids\":[\"backend\"]}]}}");
                    }
                    return jsonResponse("{\"code\":0,\"data\":{\"has_more\":false,\"items\":[]}}");
                }
                return new MockResponse().setResponseCode(404);
            }
        });

        TenantAccessTokenCache tokenCache = new TenantAccessTokenCache(clockMs::get);
        FeishuDirectoryClient client = new FeishuDirectoryClient(fastTransport(), tokenCache, clockMs::get);

        TenantDirectoryConfig cfgDefaultPii = TenantDirectoryConfig.builder()
                .tenantId("tenant-feishu")
                .providerType(DirectoryProviderType.FEISHU)
                .appIdOrCorpId("cli_app_feishu")
                .secretSupplier(SecretSupplier.ofValue("test-feishu-secret-value"))
                .apiBaseUrl(baseUrl())
                .initialBackoffMs(1L)
                .build();

        DirectorySnapshot snap1 = client.fetchSnapshot(cfgDefaultPii);
        Assert.assertEquals(3, snap1.getDepartments().size());
        Assert.assertEquals(2, snap1.getMembers().size());
        Assert.assertEquals(1, tokenCalls.get());

        // Minimal PII: includeOptionalEmail defaults to false, mobile is never retained
        DirectoryMemberRecord alice = findMember(snap1, "ou_alice");
        Assert.assertNotNull(alice);
        Assert.assertEquals("Alice", alice.getDisplayName());
        Assert.assertNull("email must be omitted when includeOptionalEmail=false", alice.getEmail());
        Assert.assertEquals("open_id", alice.getExternalIdType());
        Assert.assertEquals("on_alice", alice.getAttributes().get("union_id"));
        Assert.assertFalse(alice.getAttributes().containsKey("mobile"));
        Assert.assertEquals(2, alice.getDepartmentIds().size());

        // Second sync triggers 99991663 invalid token -> auto-invalidates and refreshes to fs-tok-2
        TenantDirectoryConfig cfgWithEmail = TenantDirectoryConfig.builder()
                .tenantId("tenant-feishu")
                .providerType(DirectoryProviderType.FEISHU)
                .appIdOrCorpId("cli_app_feishu")
                .secretSupplier(SecretSupplier.ofValue("test-feishu-secret-value"))
                .apiBaseUrl(baseUrl())
                .includeOptionalEmail(true)
                .initialBackoffMs(1L)
                .build();

        DirectorySnapshot snap2 = client.fetchSnapshot(cfgWithEmail);
        Assert.assertEquals(2, tokenCalls.get());
        Assert.assertEquals("alice@corp.test", findMember(snap2, "ou_alice").getEmail());
        Assert.assertEquals("bob@corp.test", findMember(snap2, "ou_bob").getEmail());

        // Department path builder constructs full hierarchical path /root/eng/backend
        List<DepartmentInfo> builtDepts = DepartmentPathBuilder.buildPaths(snap2.getDepartments());
        Map<String, String> paths = DepartmentPathBuilder.pathIndex(builtDepts);
        Assert.assertEquals("/root", paths.get("root"));
        Assert.assertEquals("/root/eng", paths.get("eng"));
        Assert.assertEquals("/root/eng/backend", paths.get("backend"));
    }

    @Test
    public void dingTalkMultiLevelVisibleScopeAndCursorPagination() {
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                String body = request.getBody().readUtf8();
                if (path != null && path.startsWith("/gettoken?")) {
                    Assert.assertTrue(path.contains("appkey=dt_app_1"));
                    Assert.assertTrue(path.contains("appsecret=test-dt-secret"));
                    return jsonResponse("{\"errcode\":0,\"errmsg\":\"ok\",\"access_token\":\"dt-tok-1\",\"expires_in\":7200}");
                }
                if (path != null && path.startsWith("/topapi/v2/department/listsub?")) {
                    if (body.contains("\"dept_id\":101}")) {
                        return jsonResponse("{\"errcode\":0,\"result\":[]}");
                    }
                    if (body.contains("\"dept_id\":10}")) {
                        return jsonResponse("{\"errcode\":0,\"result\":[{\"dept_id\":101,\"name\":\"Platform\",\"parent_id\":10}]}");
                    }
                    if (body.contains("\"dept_id\":1}")) {
                        return jsonResponse("{\"errcode\":0,\"result\":[{\"dept_id\":10,\"name\":\"R&D\",\"parent_id\":1}]}");
                    }
                    return jsonResponse("{\"errcode\":0,\"result\":[]}");
                }
                if (path != null && path.startsWith("/topapi/v2/user/listsimple?")) {
                    if (body.contains("\"dept_id\":101") && body.contains("\"cursor\":0")) {
                        return jsonResponse("{\"errcode\":0,\"result\":{\"has_more\":true,\"next_cursor\":1,"
                                + "\"list\":[{\"userid\":\"dt-u1\",\"name\":\"Chen\",\"dept_id_list\":[10,101]}]}}");
                    }
                    if (body.contains("\"dept_id\":101") && body.contains("\"cursor\":1")) {
                        return jsonResponse("{\"errcode\":0,\"result\":{\"has_more\":false,"
                                + "\"list\":[{\"userid\":\"dt-u2\",\"name\":\"Li\",\"dept_id_list\":[101]}]}}");
                    }
                    return jsonResponse("{\"errcode\":0,\"result\":{\"has_more\":false,\"list\":[]}}");
                }
                return new MockResponse().setResponseCode(404);
            }
        });

        DingTalkDirectoryClient client = new DingTalkDirectoryClient(fastTransport(), new TenantAccessTokenCache());
        TenantDirectoryConfig cfg = TenantDirectoryConfig.builder()
                .tenantId("tenant-dt")
                .providerType(DirectoryProviderType.DINGTALK)
                .appIdOrCorpId("dt_app_1")
                .secretSupplier(SecretSupplier.ofValue("test-dt-secret"))
                .apiBaseUrl(baseUrl())
                .rootDepartmentId("1")
                .build();

        DirectorySnapshot snapshot = client.fetchSnapshot(cfg);
        Assert.assertEquals(2, snapshot.getDepartments().size());
        Assert.assertEquals(2, snapshot.getMembers().size());

        DirectoryMemberRecord u1 = findMember(snapshot, "dt-u1");
        Assert.assertNotNull(u1);
        Assert.assertEquals("Chen", u1.getDisplayName());
        Assert.assertEquals("userid", u1.getExternalIdType());
        Assert.assertTrue(u1.belongsToDepartment("10"));
        Assert.assertTrue(u1.belongsToDepartment("101"));

        Map<String, String> paths = DepartmentPathBuilder.pathIndex(
                DepartmentPathBuilder.buildPaths(snapshot.getDepartments()));
        Assert.assertEquals("/10", paths.get("10"));
        Assert.assertEquals("/10/101", paths.get("101"));
    }

    @Test
    public void weComPrivacyAnonymousDegradationAndListIdFallback() {
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                if (path != null && path.startsWith("/cgi-bin/gettoken?")) {
                    return jsonResponse("{\"errcode\":0,\"errmsg\":\"ok\",\"access_token\":\"wc-tok-1\",\"expires_in\":7200}");
                }
                if (path != null && path.startsWith("/cgi-bin/department/simplelist?")) {
                    // Post-2022 WeCom privacy tightening: NO plaintext name field
                    return jsonResponse("{\"errcode\":0,\"errmsg\":\"ok\",\"department_id\":["
                            + "{\"id\":1,\"parentid\":0,\"order\":1},"
                            + "{\"id\":20,\"parentid\":1,\"order\":2,\"name\":\"\"}]}");
                }
                if (path != null && path.startsWith("/cgi-bin/user/simplelist?")) {
                    // Return users with missing / blank name fields
                    return jsonResponse("{\"errcode\":0,\"errmsg\":\"ok\",\"userlist\":["
                            + "{\"userid\":\"wc_emp_01\",\"department\":[1,20]},"
                            + "{\"userid\":\"wc_emp_02\",\"name\":\"   \",\"department\":[20]}]}");
                }
                return new MockResponse().setResponseCode(404);
            }
        });

        WeComDirectoryClient client = new WeComDirectoryClient(fastTransport(), new TenantAccessTokenCache());
        TenantDirectoryConfig cfg = TenantDirectoryConfig.builder()
                .tenantId("tenant-wecom")
                .providerType(DirectoryProviderType.WECOM)
                .appIdOrCorpId("ww_corp_001")
                .secretSupplier(SecretSupplier.ofValue("test-wecom-secret"))
                .apiBaseUrl(baseUrl())
                .build();

        DirectorySnapshot snapshot = client.fetchSnapshot(cfg);
        Assert.assertEquals(2, snapshot.getDepartments().size());
        Assert.assertEquals("1", snapshot.getDepartments().get(0).getName());
        Assert.assertEquals("20", snapshot.getDepartments().get(1).getName());
        Assert.assertEquals(Boolean.TRUE, snapshot.getDepartments().get(1).getAttributes().get("name_degraded"));

        Assert.assertEquals(2, snapshot.getMembers().size());
        DirectoryMemberRecord emp1 = findMember(snapshot, "wc_emp_01");
        DirectoryMemberRecord emp2 = findMember(snapshot, "wc_emp_02");
        Assert.assertEquals("wc_emp_01", emp1.getDisplayName());
        Assert.assertEquals("wc_emp_02", emp2.getDisplayName());
        Assert.assertEquals("wc_emp_01", emp1.toAuthPrincipal().getDisplayName());
    }

    @Test
    public void weComFallsBackToUserListIdWhenSimplelistPrivacyRestricted() {
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                String body = request.getBody().readUtf8();
                if (path != null && path.startsWith("/cgi-bin/gettoken?")) {
                    return jsonResponse("{\"errcode\":0,\"access_token\":\"wc-tok-fb\",\"expires_in\":7200}");
                }
                if (path != null && path.startsWith("/cgi-bin/department/simplelist?")) {
                    return jsonResponse("{\"errcode\":0,\"department_id\":[{\"id\":1,\"parentid\":0}]}");
                }
                if (path != null && path.startsWith("/cgi-bin/user/simplelist?")) {
                    return jsonResponse("{\"errcode\":48002,\"errmsg\":\"api forbidden by privacy scope\"}");
                }
                if (path != null && path.startsWith("/cgi-bin/user/list_id?")) {
                    if (!body.contains("\"cursor\":\"c2\"")) {
                        return jsonResponse("{\"errcode\":0,\"next_cursor\":\"c2\","
                                + "\"dept_user\":[{\"userid\":\"wc_id_1\",\"department\":1}]}");
                    }
                    return jsonResponse("{\"errcode\":0,\"dept_user\":[{\"userid\":\"wc_id_2\",\"department\":1}]}");
                }
                return new MockResponse().setResponseCode(404);
            }
        });

        WeComDirectoryClient client = new WeComDirectoryClient(fastTransport(), new TenantAccessTokenCache());
        TenantDirectoryConfig cfg = TenantDirectoryConfig.builder()
                .tenantId("tenant-wecom-fb")
                .providerType(DirectoryProviderType.WECOM)
                .appIdOrCorpId("ww_corp_002")
                .secretSupplier(SecretSupplier.ofValue("test-wecom-fb-secret"))
                .apiBaseUrl(baseUrl())
                .weComUseListIdFallback(true)
                .build();

        DirectorySnapshot snapshot = client.fetchSnapshot(cfg);
        Assert.assertEquals(2, snapshot.getMembers().size());
        Assert.assertEquals("wc_id_1", findMember(snapshot, "wc_id_1").getDisplayName());
        Assert.assertEquals("wc_id_2", findMember(snapshot, "wc_id_2").getDisplayName());
    }

    @Test
    public void rateLimit429ExponentialBackoffRecoversAndRedactsSecretsOnError() {
        final AtomicInteger attempts = new AtomicInteger(0);
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                if (path != null && path.startsWith("/cgi-bin/gettoken?")) {
                    return jsonResponse("{\"errcode\":0,\"access_token\":\"wc-secret-token-xyz\",\"expires_in\":7200}");
                }
                if (path != null && path.startsWith("/cgi-bin/department/simplelist?")) {
                    int n = attempts.incrementAndGet();
                    if (n == 1) {
                        return new MockResponse().setResponseCode(429).setBody("{\"errcode\":45009}");
                    }
                    if (n == 2) {
                        return jsonResponse("{\"errcode\":45009,\"errmsg\":\"freq limit\"}");
                    }
                    return jsonResponse("{\"errcode\":0,\"department_id\":[{\"id\":1,\"parentid\":0}]}");
                }
                if (path != null && path.startsWith("/cgi-bin/user/simplelist?")) {
                    return jsonResponse("{\"errcode\":0,\"userlist\":[{\"userid\":\"u_ok\",\"department\":[1]}]}");
                }
                return new MockResponse().setResponseCode(404);
            }
        });

        WeComDirectoryClient client = new WeComDirectoryClient(fastTransport(), new TenantAccessTokenCache());
        TenantDirectoryConfig cfg = TenantDirectoryConfig.builder()
                .tenantId("tenant-429")
                .providerType(DirectoryProviderType.WECOM)
                .appIdOrCorpId("ww_corp_429")
                .secretSupplier(SecretSupplier.ofValue("super-secret-value-never-log"))
                .apiBaseUrl(baseUrl())
                .maxRetries(3)
                .initialBackoffMs(50L)
                .build();

        DirectorySnapshot snap = client.fetchSnapshot(cfg);
        Assert.assertEquals(1, snap.getMembers().size());
        Assert.assertEquals(3, attempts.get());
        // Exponential backoff sequence: 50ms then 100ms
        Assert.assertEquals(2, recordedBackoffs.size());
        Assert.assertEquals(50L, recordedBackoffs.get(0).longValue());
        Assert.assertEquals(100L, recordedBackoffs.get(1).longValue());

        // Verify secret & token redaction when HTTP error occurs
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setResponseCode(500).setBody("internal error");
            }
        });
        TenantDirectoryConfig badCfg = TenantDirectoryConfig.builder()
                .tenantId("tenant-redact")
                .providerType(DirectoryProviderType.WECOM)
                .appIdOrCorpId("ww_corp_redact")
                .secretSupplier(SecretSupplier.ofValue("ultra-secret-corpsecret-999"))
                .apiBaseUrl(baseUrl())
                .maxRetries(0)
                .build();
        try {
            client.fetchSnapshot(badCfg);
            Assert.fail("Expected DirectorySyncException");
        } catch (DirectorySyncException ex) {
            Assert.assertEquals(DirectorySyncException.ERROR_HTTP_ERROR, ex.getErrorCode());
            Assert.assertFalse("exception must never leak corpsecret",
                    ex.getMessage().contains("ultra-secret-corpsecret-999"));
            Assert.assertTrue("redacted placeholder expected", ex.getMessage().contains("corpsecret=***"));
            Assert.assertFalse("config toString must never leak secret",
                    badCfg.toString().contains("ultra-secret-corpsecret-999"));
        }
    }

    @Test
    public void paginationExceedingMaxPagesFailsSafely() {
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                if ("/open-apis/auth/v3/tenant_access_token/internal".equals(path)) {
                    return jsonResponse("{\"code\":0,\"tenant_access_token\":\"tok\",\"expire\":7200}");
                }
                // Always returns a different next page_token to simulate infinite pagination
                return jsonResponse("{\"code\":0,\"data\":{\"has_more\":true,\"page_token\":\"tok-"
                        + System.nanoTime() + "\",\"items\":[]}}");
            }
        });

        FeishuDirectoryClient client = new FeishuDirectoryClient(fastTransport(), new TenantAccessTokenCache());
        TenantDirectoryConfig cfg = TenantDirectoryConfig.builder()
                .tenantId("tenant-loop")
                .providerType(DirectoryProviderType.FEISHU)
                .appIdOrCorpId("cli_loop")
                .secretSupplier(SecretSupplier.ofValue("test-loop-secret"))
                .apiBaseUrl(baseUrl())
                .maxPages(2)
                .build();

        try {
            client.fetchSnapshot(cfg);
            Assert.fail("Expected ERROR_PAGE_LIMIT_EXCEEDED");
        } catch (DirectorySyncException ex) {
            Assert.assertEquals(DirectorySyncException.ERROR_PAGE_LIMIT_EXCEEDED, ex.getErrorCode());
        }
    }

    private static MockResponse jsonResponse(String json) {
        return new MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json; charset=utf-8")
                .setBody(json);
    }

    private static DirectoryMemberRecord findMember(DirectorySnapshot snapshot, String principalId) {
        for (DirectoryMemberRecord rec : snapshot.getMembers()) {
            if (principalId.equals(rec.getPrincipalId())) {
                return rec;
            }
        }
        return null;
    }
}
