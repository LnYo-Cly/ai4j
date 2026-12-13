package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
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
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * W15 (T25 & T26) MockMvc contract and Spring Boot AutoConfiguration test for
 * {@link HarnessScheduleHostController}, {@link HarnessScheduleHostService}, and
 * {@link HarnessScheduleHostAutoConfiguration}.
 */
public class W15ScheduleHostControllerMockMvcTest {

    private static final String TENANT_A = "tenant-a";
    private static final String TENANT_B = "tenant-b";

    private Path tempDir;
    private DataSource dataSource;
    private HarnessScheduleHostService scheduleHostService;
    private JdbcRbacAuthorizer rbac;
    private TestIdp idp;
    private MockMvc mockMvc;

    private String ownerToken;
    private String observerToken;
    private String tenantBToken;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-w15-mvc-");
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:w15_mvc_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        this.dataSource = ds;

        AiHarnessProperties properties = new AiHarnessProperties();
        properties.setMode("center");
        properties.setHarnessId("center-w15");
        properties.setMultiTenant(true);
        properties.getWeb().setEnabled(true);
        properties.getWeb().setBasePath("/api/harness");

        JdbcHarnessStore store = JdbcHarnessStore.multiTenant(dataSource, "center-w15");
        HarnessCommandGateway gateway = new HarnessCommandGateway(store);
        this.rbac = new JdbcRbacAuthorizer(dataSource);
        HarnessAuthorizer authorizer = KernelGovernanceGuard.wrap(rbac);
        this.idp = new TestIdp();
        this.scheduleHostService = new HarnessScheduleHostService();

        this.ownerToken = registerUser(TENANT_A, "owner-a", "Owner A", TenantRole.WORK_OWNER);
        this.observerToken = registerUser(TENANT_A, "obs-a", "Observer A", TenantRole.OBSERVER);
        this.tenantBToken = registerUser(TENANT_B, "owner-b", "Owner B", TenantRole.WORK_OWNER);

        HarnessScheduleHostController controller = new HarnessScheduleHostController(
                gateway,
                new FleetCenterService(gateway),
                properties,
                new HarnessCenterSseHub(0L),
                null,
                authorizer,
                Collections.<IdentityProvider>singletonList(idp),
                Collections.<DirectoryResolver>emptyList(),
                null,
                null,
                scheduleHostService
        );
        this.mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @After
    public void tearDown() throws Exception {
        if (tempDir != null && Files.exists(tempDir)) {
            Files.walk(tempDir).sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                }
            });
        }
    }

    @Test
    public void unauthenticatedSpoofedHeadersAndCrossTenantFailClosed() throws Exception {
        // 1. Missing Bearer token with spoofed headers -> 401
        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/host/health")
                        .header("X-User-Id", "owner-a")
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, TENANT_A))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized());

        // 2. Invalid Bearer token -> 401
        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/host/health")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer invalid-forged-token"))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized());

        // 3. Cross-tenant access (tenant-b asking for tenant-a) -> 403
        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/host/health")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenantBToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, TENANT_A))
                .andExpect(MockMvcResultMatchers.status().isForbidden());

        // 4. Observer role cannot mutate (migrate/pause) -> 403
        Map<String, Object> migrateBody = new LinkedHashMap<String, Object>();
        migrateBody.put("targetHostId", "host-b");
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/schedules/sched-1/migrate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + observerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(migrateBody)))
                .andExpect(MockMvcResultMatchers.status().isForbidden());
    }

    @Test
    public void hostHealthMissedRunRecoveryAtomicMigrationAndTenantIsolation() throws Exception {
        long t0 = 1_760_000_000_000L;

        // Register hosts in tenant-a
        registerHostViaHttp(ownerToken, "host-a", "桌面工作站", "desktop_managed", true, t0);
        registerHostViaHttp(ownerToken, "host-b", "研发服务器", "remote_server", true, t0);
        registerHostViaHttp(ownerToken, "host-unauth", "未授权主机", "remote_server", false, t0);
        registerHostViaHttp(ownerToken, "host-offline", "离线主机", "remote_server", true, t0 - 200_000L);

        // Create read-only CATCH_UP_ONCE and write-capable schedules in tenant-a
        upsertScheduleViaHttp(ownerToken, "sched-ro", "只读巡检", 3_600_000L, "host-a", "CATCH_UP_ONCE", false, t0);
        upsertScheduleViaHttp(ownerToken, "sched-rw", "写操作发布", 3_600_000L, "host-a", "CATCH_UP_ONCE", true, t0);

        // Observer can read host health at fresh time (ONLINE / WATCHING)
        MvcResult freshRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/host/health")
                        .param("nowMs", String.valueOf(t0 + 5_000L))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + observerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> freshMap = HarnessJson.parseMap(freshRes.getResponse().getContentAsString());
        Assert.assertEquals(Boolean.TRUE, freshMap.get("activeWatchPromised"));

        // When all hosts become stale past offlineAfterMs -> NOT_WATCHING
        MvcResult offlineRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/host/health")
                        .param("nowMs", String.valueOf(t0 + 150_000L))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> offlineMap = HarnessJson.parseMap(offlineRes.getResponse().getContentAsString());
        Assert.assertEquals("NOT_WATCHING", offlineMap.get("watchState"));
        Assert.assertEquals(Boolean.FALSE, offlineMap.get("activeWatchPromised"));

        // Downtime recovery after 3 missed hours
        long recoveryMs = t0 + 3L * 3_600_000L + 10_000L;
        Map<String, Object> recBody = Collections.<String, Object>singletonMap("nowMs", Long.valueOf(recoveryMs));

        MvcResult roRec1 = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/schedules/sched-ro/reconcile")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(recBody)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Boolean.TRUE, HarnessJson.parseMap(roRec1.getResponse().getContentAsString()).get("catchUpTriggered"));

        // Second reconcile is idempotent (no duplicate catch-up)
        MvcResult roRec2 = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/schedules/sched-ro/reconcile")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(recBody)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Boolean.FALSE, HarnessJson.parseMap(roRec2.getResponse().getContentAsString()).get("catchUpTriggered"));

        // Write-capable schedule records MISSED_WRITE_SKIPPED (never blindly replays)
        MvcResult rwRec = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/schedules/sched-rw/reconcile")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(recBody)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> rwRecMap = HarnessJson.parseMap(rwRec.getResponse().getContentAsString());
        Assert.assertEquals(Boolean.FALSE, rwRecMap.get("catchUpTriggered"));
        Assert.assertEquals(Boolean.TRUE, rwRecMap.get("writeReviewRequired"));

        // Start active run on host-a epoch 1, then migrate atomically to host-b
        scheduleHostService.startActiveRun(TENANT_A, "sched-ro", "host-a", 1L, t0 + 1_000L);
        Assert.assertTrue(scheduleHostService.canHostExecute(TENANT_A, "sched-ro", "host-a", 1L));

        // Unauthorized target host -> 403
        Map<String, Object> badUnauth = new LinkedHashMap<String, Object>();
        badUnauth.put("targetHostId", "host-unauth");
        badUnauth.put("nowMs", Long.valueOf(t0 + 2_000L));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/schedules/sched-ro/migrate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(badUnauth)))
                .andExpect(MockMvcResultMatchers.status().isForbidden());

        // Offline target host -> 409
        Map<String, Object> badOffline = new LinkedHashMap<String, Object>();
        badOffline.put("targetHostId", "host-offline");
        badOffline.put("nowMs", Long.valueOf(t0 + 2_000L));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/schedules/sched-ro/migrate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(badOffline)))
                .andExpect(MockMvcResultMatchers.status().isConflict());

        // Valid atomic migration -> 200, old epoch fenced, target host epoch 2 active
        Map<String, Object> okMig = new LinkedHashMap<String, Object>();
        okMig.put("targetHostId", "host-b");
        okMig.put("nowMs", Long.valueOf(t0 + 2_000L));
        MvcResult migRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/schedules/sched-ro/migrate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(okMig)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> migMap = HarnessJson.parseMap(migRes.getResponse().getContentAsString());
        Assert.assertEquals("host-b", migMap.get("targetHostId"));
        Assert.assertEquals(1, ((Number) migMap.get("fencedLeaseEpoch")).intValue());
        Assert.assertEquals(2, ((Number) migMap.get("hostLeaseEpoch")).intValue());

        Assert.assertFalse("Old host lease must be fenced",
                scheduleHostService.canHostExecute(TENANT_A, "sched-ro", "host-a", 1L));
        Assert.assertTrue("Target host lease must be active",
                scheduleHostService.canHostExecute(TENANT_A, "sched-ro", "host-b", 2L));

        // Pause preserves run history strictly
        MvcResult runsBeforePause = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/schedules/sched-ro/runs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        int countBefore = ((Number) HarnessJson.parseMap(runsBeforePause.getResponse().getContentAsString()).get("count")).intValue();
        Assert.assertTrue(countBefore >= 3);

        MvcResult pauseRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/schedules/sched-ro/pause")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> pauseMap = HarnessJson.parseMap(pauseRes.getResponse().getContentAsString());
        @SuppressWarnings("unchecked")
        Map<String, Object> pausedSched = (Map<String, Object>) pauseMap.get("schedule");
        Assert.assertEquals("PAUSED", pausedSched.get("scheduleEnabledStatus"));
        Assert.assertEquals(countBefore, ((Number) pauseMap.get("preservedRunHistoryCount")).intValue());

        MvcResult resumeRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/schedules/sched-ro/resume")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        @SuppressWarnings("unchecked")
        Map<String, Object> resumedSched = (Map<String, Object>) HarnessJson.parseMap(resumeRes.getResponse().getContentAsString()).get("schedule");
        Assert.assertEquals("ENABLED", resumedSched.get("scheduleEnabledStatus"));

        // Tenant B cannot see Tenant A's schedule runs (404 isolated)
        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/schedules/sched-ro/runs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenantBToken))
                .andExpect(MockMvcResultMatchers.status().isNotFound());
    }

    @Test
    public void downtimeOver64IntervalsFastForwardsAndFiresCatchUpOnceOnlyOnce() throws Exception {
        long t0 = 1_760_000_000_000L;
        long intervalMs = 60_000L;
        registerHostViaHttp(ownerToken, "host-long", "本机独立服务", "standalone_local_service", true, t0);
        upsertScheduleViaHttp(ownerToken, "sched-long", "长离线只读巡检", intervalMs, "host-long", "CATCH_UP_ONCE", false, t0);

        // Simulate 100 missed intervals (> MAX_RECOVERY_TICKS = 64)
        long recoveryMs = t0 + 100L * intervalMs + 5_000L;
        Map<String, Object> recBody1 = Collections.<String, Object>singletonMap("nowMs", Long.valueOf(recoveryMs));
        MvcResult r1 = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/schedules/sched-long/reconcile")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(recBody1)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Boolean.TRUE, HarnessJson.parseMap(r1.getResponse().getContentAsString()).get("catchUpTriggered"));

        // Second reconcile immediately afterwards MUST NOT trigger another CATCH_UP_ONCE
        Map<String, Object> recBody2 = Collections.<String, Object>singletonMap("nowMs", Long.valueOf(recoveryMs + 1_000L));
        MvcResult r2 = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/schedules/sched-long/reconcile")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(recBody2)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Boolean.FALSE, HarnessJson.parseMap(r2.getResponse().getContentAsString()).get("catchUpTriggered"));

        MvcResult runsRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/schedules/sched-long/runs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> runs = (List<Map<String, Object>>) HarnessJson.parseMap(runsRes.getResponse().getContentAsString()).get("runs");
        int catchUpRuns = 0;
        for (Map<String, Object> run : runs) {
            if ("CATCH_UP_ONCE".equals(run.get("status"))) {
                catchUpRuns++;
            }
        }
        Assert.assertEquals("Long downtime (>64 intervals) must trigger CATCH_UP_ONCE at most once", 1, catchUpRuns);
    }

    @Test
    public void standaloneAutoConfigurationWiresControllerAndRespectsOptInProperty() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        AiHarnessAutoConfiguration.class,
                        HarnessScheduleHostAutoConfiguration.class))
                .withPropertyValues(
                        "ai4j.harness.enabled=true",
                        "ai4j.harness.web.enabled=true",
                        "ai4j.harness.local-directory=" + tempDir.resolve("auto-store").toAbsolutePath())
                .run(ctx -> {
                    Assert.assertNotNull(ctx.getBean(HarnessScheduleHostService.class));
                    Assert.assertNotNull(ctx.getBean(HarnessScheduleHostController.class));
                });

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        AiHarnessAutoConfiguration.class,
                        HarnessScheduleHostAutoConfiguration.class))
                .withPropertyValues(
                        "ai4j.harness.enabled=true",
                        "ai4j.harness.web.enabled=false",
                        "ai4j.harness.local-directory=" + tempDir.resolve("auto-store-off").toAbsolutePath())
                .run(ctx -> {
                    Assert.assertTrue(ctx.getBeansOfType(HarnessScheduleHostController.class).isEmpty());
                });
    }

    private void registerHostViaHttp(String token, String hostId, String displayName,
                                     String hostKind, boolean authorized, long heartbeatAt) throws Exception {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("hostId", hostId);
        body.put("displayName", displayName);
        body.put("hostKind", hostKind);
        body.put("authorized", Boolean.valueOf(authorized));
        body.put("lastHeartbeatAt", Long.valueOf(heartbeatAt));
        body.put("nowMs", Long.valueOf(heartbeatAt));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/host/register")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(body)))
                .andExpect(MockMvcResultMatchers.status().isOk());
    }

    private void upsertScheduleViaHttp(String token, String scheduleId, String name, long intervalMs,
                                       String assignedHostId, String missedRunPolicy,
                                       boolean writeCapable, long lastTick) throws Exception {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("scheduleId", scheduleId);
        body.put("name", name);
        body.put("intervalMs", Long.valueOf(intervalMs));
        body.put("assignedHostId", assignedHostId);
        body.put("missedRunPolicy", missedRunPolicy);
        body.put("writeCapable", Boolean.valueOf(writeCapable));
        body.put("lastScheduledTickAt", Long.valueOf(lastTick));
        body.put("nowMs", Long.valueOf(lastTick));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/schedules")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(body)))
                .andExpect(MockMvcResultMatchers.status().isOk());
    }

    private String registerUser(String tenantId, String principalId, String displayName, TenantRole role) {
        String token = "tok-" + tenantId + "-" + principalId + "-" + UUID.randomUUID();
        AuthPrincipal principal = AuthPrincipal.builder()
                .principalId(principalId)
                .tenantId(tenantId)
                .displayName(displayName)
                .roles(Collections.singleton(role))
                .build();
        idp.register(token, principal);
        rbac.grantRole(tenantId, principalId, role, "bootstrap", "w15-test");
        return token;
    }

    private static final class TestIdp implements IdentityProvider {
        private final Map<String, AuthPrincipal> tokens = new ConcurrentHashMap<String, AuthPrincipal>();

        void register(String token, AuthPrincipal principal) { tokens.put(token, principal); }
        @Override public String providerId() { return "test-idp"; }
        @Override public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder().providerId("test-idp").build();
        }
        @Override public AuthSession authenticate(AuthCredentials credentials) { throw new UnsupportedOperationException(); }
        @Override public AuthPrincipal verifyToken(String token) {
            AuthPrincipal p = token == null ? null : tokens.get(token);
            if (p == null) {
                throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_UNAUTHENTICATED, "invalid token");
            }
            return p;
        }
        @Override public void revokeToken(String token) { if (token != null) { tokens.remove(token); } }
        @Override public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) { }
    }
}
