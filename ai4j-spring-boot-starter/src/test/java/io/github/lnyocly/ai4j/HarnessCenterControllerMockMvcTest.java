package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * End-to-end MockMvc integration verification of {@link HarnessCenterController} and
 * {@link HarnessCenterSseHub} over a real multi-tenant H2 {@link JdbcHarnessStore},
 * {@link JdbcRbacAuthorizer} wrapped in {@link KernelGovernanceGuard}, and
 * {@link JdbcNodeOnboardingStore}.
 *
 * <p>Uses ZERO {@code javax.servlet}/{@code jakarta.servlet} imports so it executes identically
 * on Spring Boot 2, Spring Boot 3 ({@code -Psb3}), and Spring Boot 4 ({@code -Psb4}).</p>
 */
public class HarnessCenterControllerMockMvcTest {

    private DataSource dataSource;
    private JdbcHarnessStore store;
    private HarnessCommandGateway gateway;
    private FleetCenterService fleetCenter;
    private HarnessAuthorizer authorizer;
    private JdbcNodeOnboardingStore onboardingStore;
    private HarnessCenterSseHub sseHub;
    private AiHarnessProperties properties;
    private InMemoryTestIdentityProvider identityProvider;
    private InMemoryTestDirectoryResolver directoryResolver;
    private List<String> publishedWakes;
    private HarnessCenterController controller;
    private MockMvc mockMvc;

    private String adminAToken;
    private String reviewerAToken;
    private String observerAToken;
    private String adminBToken;

    @Before
    public void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:harness_ctrl_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        this.dataSource = ds;

        this.properties = new AiHarnessProperties();
        this.properties.setMode("center");
        this.properties.setHarnessId("center-it");
        this.properties.setMultiTenant(true);
        this.properties.setMinEdgeProtocolVersion(1);
        this.properties.getWeb().setEnabled(true);
        this.properties.getWeb().setBasePath("/api/harness");

        this.store = JdbcHarnessStore.builder()
                .dataSource(dataSource)
                .harnessId("center-it")
                .requireTenantContext(true)
                .autoInitializeSchema(true)
                .build();
        this.gateway = new HarnessCommandGateway(
                store,
                new HarnessContract() {
                    @Override
                    public boolean requiresCompletionEvidence(
                            io.github.lnyocly.ai4j.harness.TaskRecord task,
                            io.github.lnyocly.ai4j.harness.SubmissionRecord submission) {
                        return false;
                    }

                    @Override
                    public boolean requiresContentPinnedConsent(
                            io.github.lnyocly.ai4j.harness.TaskRecord task,
                            io.github.lnyocly.ai4j.harness.SubmissionRecord submission) {
                        return true;
                    }
                },
                HarnessActor.agent("harness-center"));
        this.fleetCenter = new FleetCenterService(gateway);
        this.authorizer = KernelGovernanceGuard.wrap(
                new JdbcRbacAuthorizer(dataSource, HarnessSqlDialect.detect(dataSource), true, true));
        this.onboardingStore = new JdbcNodeOnboardingStore(
                dataSource, HarnessSqlDialect.detect(dataSource), "center-it", authorizer);
        this.sseHub = new HarnessCenterSseHub(0L);
        this.identityProvider = new InMemoryTestIdentityProvider();
        this.directoryResolver = new InMemoryTestDirectoryResolver();
        this.publishedWakes = new CopyOnWriteArrayList<String>();

        identityProvider.registerUser("tenant-a", "alice", "pass-a", "user-alice",
                Collections.singleton(TenantRole.TENANT_ADMIN));
        identityProvider.registerUser("tenant-a", "bob", "pass-b", "user-bob",
                Collections.singleton(TenantRole.WORK_OWNER));
        identityProvider.registerUser("tenant-a", "eve", "pass-e", "user-eve",
                Collections.singleton(TenantRole.OBSERVER));
        identityProvider.registerUser("tenant-b", "carol", "pass-c", "user-carol",
                Collections.singleton(TenantRole.TENANT_ADMIN));

        directoryResolver.addDepartment(DepartmentInfo.builder()
                .tenantId("tenant-a").departmentId("dept-eng").name("Engineering").path("/eng").build());
        directoryResolver.addDepartment(DepartmentInfo.builder()
                .tenantId("tenant-b").departmentId("dept-sales").name("Sales").path("/sales").build());

        this.controller = buildController();
        this.mockMvc = buildMockMvc(this.controller);

        this.adminAToken = identityProvider.authenticate(AuthCredentials.builder()
                .type(AuthCredentials.Type.PASSWORD).tenantId("tenant-a")
                .username("alice").password("pass-a").build()).getAccessToken();
        this.reviewerAToken = identityProvider.authenticate(AuthCredentials.builder()
                .type(AuthCredentials.Type.PASSWORD).tenantId("tenant-a")
                .username("bob").password("pass-b").build()).getAccessToken();
        this.observerAToken = identityProvider.authenticate(AuthCredentials.builder()
                .type(AuthCredentials.Type.PASSWORD).tenantId("tenant-a")
                .username("eve").password("pass-e").build()).getAccessToken();
        this.adminBToken = identityProvider.authenticate(AuthCredentials.builder()
                .type(AuthCredentials.Type.PASSWORD).tenantId("tenant-b")
                .username("carol").password("pass-c").build()).getAccessToken();
    }

    @After
    public void tearDown() {
        sseHub.destroy();
        gateway.close();
        Assert.assertNull("AuthContext must be clean after request", AuthContext.currentPrincipal());
        Assert.assertNull("TenantContext must be clean after request", TenantContext.currentTenantId());
    }

    private HarnessCenterController buildController() {
        return new HarnessCenterController(
                gateway,
                fleetCenter,
                properties,
                sseHub,
                onboardingStore,
                authorizer,
                Collections.<IdentityProvider>singletonList(identityProvider),
                Collections.<DirectoryResolver>singletonList(directoryResolver),
                null,
                new HarnessTenantWakePublisher() {
                    @Override
                    public void publishWake(String tenantId,
                                            String executionId,
                                            String scopeKey,
                                            String targetNodeId,
                                            String eventType) {
                        publishedWakes.add(tenantId + ":" + executionId + ":" + eventType);
                    }
                });
    }

    private static MockMvc buildMockMvc(HarnessCenterController ctrl) {
        return MockMvcBuilders.standaloneSetup(ctrl)
                .addPlaceholderValue("ai4j.harness.web.base-path", "/api/harness")
                .build();
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testAuthMethodsLoginMeDirectoryAndLogoutRevocation() throws Exception {
        // 1. GET /api/auth/methods AND /api/harness/auth/methods
        MvcResult methodsRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/auth/methods"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> methodsBody = readJsonMap(methodsRes);
        Assert.assertEquals(Boolean.TRUE, methodsBody.get("multiTenant"));
        Assert.assertEquals(Integer.valueOf(1), Integer.valueOf(((Number) methodsBody.get("minEdgeProtocolVersion")).intValue()));
        List<Map<String, Object>> manifests = (List<Map<String, Object>>) methodsBody.get("methods");
        Assert.assertEquals(1, manifests.size());
        Assert.assertEquals("test-local", manifests.get(0).get("providerId"));

        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/auth/methods"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        // 2. POST /api/harness/auth/login
        Map<String, Object> loginReq = new LinkedHashMap<String, Object>();
        loginReq.put("providerId", "test-local");
        loginReq.put("tenantId", "tenant-a");
        loginReq.put("username", "alice");
        loginReq.put("password", "pass-a");
        MvcResult loginRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(loginReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> session = readJsonMap(loginRes);
        String token = String.valueOf(session.get("accessToken"));
        Assert.assertNotNull(token);

        // 3. GET /api/harness/auth/me
        MvcResult meRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> me = readJsonMap(meRes);
        Assert.assertEquals("user-alice", me.get("principalId"));
        Assert.assertEquals("tenant-a", me.get("tenantId"));

        // 4. GET /api/harness/auth/directory/departments (strictly tenant-a only; cross-tenant denied)
        MvcResult deptRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/auth/directory/departments")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        List<Map<String, Object>> depts = (List<Map<String, Object>>) readJsonMap(deptRes).get("departments");
        Assert.assertEquals(1, depts.size());
        Assert.assertEquals("dept-eng", depts.get(0).get("departmentId"));

        MvcResult crossTenantDept = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/auth/directory/departments")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .param("tenantId", "tenant-b"))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals(HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                readJsonMap(crossTenantDept).get("errorCode"));

        // 5. POST /api/harness/auth/logout -> subsequent /auth/me MUST return 401
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/auth/logout")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testCursorPaginationCrossTenantIsolationAndRbacEnforcement() throws Exception {
        // Seed 3 works & 3 tasks in tenant-a and 1 work in tenant-b.
        for (int i = 1; i <= 3; i++) {
            Map<String, Object> work = new LinkedHashMap<String, Object>();
            work.put("workId", "work-a-" + i);
            work.put("scopeKey", "repo/alpha");
            work.put("title", "Work A " + i);
            work.put("goal", "Goal " + i);
            mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/works")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                            .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-work-a-" + i)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(HarnessJson.toJson(work)))
                    .andExpect(MockMvcResultMatchers.status().isOk());

            Map<String, Object> task = new LinkedHashMap<String, Object>();
            task.put("taskId", "task-a-" + i);
            task.put("workId", "work-a-" + i);
            task.put("scopeKey", "repo/alpha");
            task.put("title", "Task A " + i);
            mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                            .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-task-a-" + i)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(HarnessJson.toJson(task)))
                    .andExpect(MockMvcResultMatchers.status().isOk());
        }
        Map<String, Object> workB = new LinkedHashMap<String, Object>();
        workB.put("workId", "work-b-1");
        workB.put("scopeKey", "repo/beta");
        workB.put("title", "Work B 1");
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/works")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminBToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-work-b-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(workB)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        // Paginate tenant-a works with limit=2 -> page1 has 2 items + nextCursor, page2 has 1 item + hasMore=false.
        MvcResult page1Res = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/works")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .param("scope", "repo/alpha")
                        .param("limit", "2"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> page1 = readJsonMap(page1Res);
        List<Map<String, Object>> page1Items = (List<Map<String, Object>>) page1.get("items");
        Assert.assertEquals(2, page1Items.size());
        Assert.assertEquals(Boolean.TRUE, page1.get("hasMore"));
        String cursor = String.valueOf(page1.get("nextCursor"));
        Assert.assertNotNull(cursor);

        MvcResult page2Res = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/works")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .param("scope", "repo/alpha")
                        .param("limit", "2")
                        .param("cursor", cursor))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> page2 = readJsonMap(page2Res);
        List<Map<String, Object>> page2Items = (List<Map<String, Object>>) page2.get("items");
        Assert.assertEquals(1, page2Items.size());
        Assert.assertEquals(Boolean.FALSE, page2.get("hasMore"));

        // Tenant B sees ONLY work-b-1 (zero leakage of tenant-a works).
        MvcResult tenantBWorks = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/works")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminBToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        List<Map<String, Object>> bItems = (List<Map<String, Object>>) readJsonMap(tenantBWorks).get("items");
        Assert.assertEquals(1, bItems.size());
        Assert.assertEquals("work-b-1", bItems.get(0).get("workId"));

        // Observer can read tasks/agenda but is forbidden from creating tasks (403).
        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + observerAToken)
                        .param("limit", "2"))
                .andExpect(MockMvcResultMatchers.status().isOk());
        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/agenda")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + observerAToken))
                .andExpect(MockMvcResultMatchers.status().isOk());

        Map<String, Object> deniedTask = new LinkedHashMap<String, Object>();
        deniedTask.put("title", "Observer cannot mutate");
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + observerAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-obs-deny")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(deniedTask)))
                .andExpect(MockMvcResultMatchers.status().isForbidden());
    }

    @Test
    public void testZeroCredentialGuardRejectsSecretsWithoutEchoing() throws Exception {
        String fakeSecret = "sk-proj-fake1234567890ABCDEFGHIJKLMNOPQRST";
        Map<String, Object> badKeyField = new LinkedHashMap<String, Object>();
        badKeyField.put("title", "Try smuggling key");
        badKeyField.put("openaiApiKey", fakeSecret);
        MvcResult r1 = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-zc-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(badKeyField)))
                .andExpect(MockMvcResultMatchers.status().isBadRequest())
                .andReturn();
        String raw1 = r1.getResponse().getContentAsString(StandardCharsets.UTF_8);
        Assert.assertEquals(HarnessControlPlaneProtocol.ERROR_ZERO_CREDENTIAL_VIOLATION,
                readJsonMap(r1).get("errorCode"));
        Assert.assertFalse("Rejected secret must never be echoed in HTTP error body", raw1.contains(fakeSecret));

        // Nested metadata with plaintext sk- secret and gitPassword must also be rejected.
        Map<String, Object> nestedMeta = new LinkedHashMap<String, Object>();
        nestedMeta.put("notes", "Bearer " + fakeSecret);
        Map<String, Object> badPlaintext = new LinkedHashMap<String, Object>();
        badPlaintext.put("title", "Nested plaintext key");
        badPlaintext.put("metadata", nestedMeta);
        MvcResult r2 = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-zc-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(badPlaintext)))
                .andExpect(MockMvcResultMatchers.status().isBadRequest())
                .andReturn();
        Assert.assertEquals(HarnessControlPlaneProtocol.ERROR_ZERO_CREDENTIAL_VIOLATION,
                readJsonMap(r2).get("errorCode"));
        Assert.assertFalse(r2.getResponse().getContentAsString(StandardCharsets.UTF_8).contains(fakeSecret));

        Map<String, Object> badGit = new LinkedHashMap<String, Object>();
        badGit.put("title", "Git cred");
        badGit.put("gitToken", "ghp_0123456789abcdefghijklmnopqrstuvwxyz");
        MvcResult r3 = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-zc-3")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(badGit)))
                .andExpect(MockMvcResultMatchers.status().isBadRequest())
                .andReturn();
        Assert.assertEquals(HarnessControlPlaneProtocol.ERROR_ZERO_CREDENTIAL_VIOLATION,
                readJsonMap(r3).get("errorCode"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testIdempotencyKeyRequiredAndDeduplicatesWrites() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("title", "Idempotent Task");
        payload.put("scopeKey", "repo/idem");

        // Missing Idempotency-Key -> 400 IDEMPOTENCY_KEY_REQUIRED
        MvcResult missing = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(payload)))
                .andExpect(MockMvcResultMatchers.status().isBadRequest())
                .andReturn();
        Assert.assertEquals(HarnessControlPlaneProtocol.ERROR_IDEMPOTENCY_KEY_REQUIRED,
                readJsonMap(missing).get("errorCode"));

        // First call succeeds and creates task; second call with same Idempotency-Key replays cleanly.
        MvcResult first = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-create-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(payload)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> firstMap = readJsonMap(first);
        String taskId = String.valueOf(((Map<String, Object>) firstMap.get("task")).get("taskId"));

        MvcResult replay = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-create-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(payload)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> replayMap = readJsonMap(replay);
        Assert.assertEquals(Boolean.TRUE, replayMap.get("idempotentReplay"));
        Assert.assertEquals(taskId, ((Map<String, Object>) replayMap.get("task")).get("taskId"));

        // Confirm only 1 task exists in tenant-a for scope repo/idem.
        MvcResult listed = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .param("scope", "repo/idem"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(1, ((List<Object>) readJsonMap(listed).get("items")).size());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testNodeOnboardingProtocolGateEdgeClaimHeartbeatOutcomeFencingAndRestartIdempotency() throws Exception {
        // 1. Issue one-time invite
        Map<String, Object> inviteReq = new LinkedHashMap<String, Object>();
        inviteReq.put("preboundNodeId", "edge-gpu-1");
        MvcResult inviteRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/nodes/invites")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-inv-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(inviteReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> inviteBody = readJsonMap(inviteRes);
        String inviteCode = String.valueOf(inviteBody.get("inviteCode"));
        Assert.assertNotNull(inviteCode);

        // Replay of invite idempotency key does NOT re-expose plaintext inviteCode!
        MvcResult inviteReplay = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/nodes/invites")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-inv-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(inviteReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> inviteReplayBody = readJsonMap(inviteReplay);
        Assert.assertEquals(Boolean.TRUE, inviteReplayBody.get("idempotentReplay"));
        Assert.assertNull("Plaintext inviteCode must never be stored/replayed", inviteReplayBody.get("inviteCode"));

        // 2. Enroll with missing/old protocol version -> 426 PROTOCOL_VERSION_UNSUPPORTED
        Map<String, Object> enrollReq = new LinkedHashMap<String, Object>();
        enrollReq.put("tenantId", "tenant-a");
        enrollReq.put("inviteCode", inviteCode);
        enrollReq.put("nodeId", "edge-gpu-1");
        enrollReq.put("displayName", "GPU Worker 1");
        enrollReq.put("tags", Arrays.asList("gpu", "coding"));
        MvcResult protoFail = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/nodes/enroll")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "0")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(enrollReq)))
                .andExpect(MockMvcResultMatchers.status().is(426))
                .andReturn();
        Map<String, Object> protoErr = readJsonMap(protoFail);
        Assert.assertEquals(HarnessControlPlaneProtocol.ERROR_PROTOCOL_VERSION_UNSUPPORTED, protoErr.get("errorCode"));
        Assert.assertTrue(String.valueOf(protoErr.get("upgradeGuidance")).contains("X-Ai4j-Protocol-Version"));

        // 3. Enroll with valid protocol version 1 -> PENDING_APPROVAL
        MvcResult enrollOk = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/nodes/enroll")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(enrollReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals("PENDING_APPROVAL", readJsonMap(enrollOk).get("status"));

        // Reusing the one-time invite code MUST fail (409).
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/nodes/enroll")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(enrollReq)))
                .andExpect(MockMvcResultMatchers.status().isConflict());

        // 4. Approve node -> ACTIVE + one-time credentialToken
        MvcResult approveRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/nodes/edge-gpu-1/approve")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-approve-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> approveBody = readJsonMap(approveRes);
        String nodeToken = String.valueOf(approveBody.get("credentialToken"));
        Assert.assertNotNull(nodeToken);

        // GET /nodes must never leak credentialToken/hashes.
        MvcResult nodesListRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/nodes")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertFalse(nodesListRes.getResponse().getContentAsString(StandardCharsets.UTF_8).contains(nodeToken));

        // 5. Create work + task + execution with budget policy -> verify wake signal published!
        Map<String, Object> work = new LinkedHashMap<String, Object>();
        work.put("workId", "work-edge");
        work.put("scopeKey", "repo/edge");
        work.put("title", "Edge Work");
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/works")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-w-edge")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(work)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        Map<String, Object> task = new LinkedHashMap<String, Object>();
        task.put("taskId", "task-edge");
        task.put("workId", "work-edge");
        task.put("scopeKey", "repo/edge");
        task.put("title", "Edge Task");
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-t-edge")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(task)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        // PUT task budget policy
        Map<String, Object> budget = new LinkedHashMap<String, Object>();
        budget.put("maxTotalTokens", Integer.valueOf(10000));
        budget.put("maxConsecutiveFailures", Integer.valueOf(2));
        mockMvc.perform(MockMvcRequestBuilders.put("/api/harness/tasks/task-edge/budget")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-budget-t1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(budget)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        Map<String, Object> exec = new LinkedHashMap<String, Object>();
        exec.put("executionId", "exe-edge-1");
        exec.put("taskId", "task-edge");
        exec.put("scopeKey", "repo/edge");
        exec.put("requiredTags", Collections.singletonList("gpu"));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/executions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-e-edge")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(exec)))
                .andExpect(MockMvcResultMatchers.status().isOk());
        Assert.assertTrue("Creating execution should publish tenant-scoped wake",
                publishedWakes.contains("tenant-a:exe-edge-1:execution.created"));

        // 6. Edge claim with missing protocol version -> 426
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/claim")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-gpu-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workerTags\":[\"gpu\"]}"))
                .andExpect(MockMvcResultMatchers.status().is(426));

        // 7. Edge claim with protocol v1 -> claims exe-edge-1
        MvcResult claimRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/claim")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-gpu-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workerTags\":[\"gpu\"],\"leaseDurationMillis\":30000}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> claimBody = readJsonMap(claimRes);
        Assert.assertEquals(Boolean.TRUE, claimBody.get("claimed"));
        Map<String, Object> claimedExec = (Map<String, Object>) claimBody.get("execution");
        String leaseId = String.valueOf(claimedExec.get("leaseId"));
        long fencingToken = ((Number) claimedExec.get("fencingToken")).longValue();
        Assert.assertEquals("exe-edge-1", claimedExec.get("executionId"));
        Assert.assertTrue(fencingToken >= 1L);

        // 8. Edge heartbeat (valid token -> 200; stale fencingToken -> 409 EPOCH_FENCED)
        Map<String, Object> hbOk = new LinkedHashMap<String, Object>();
        hbOk.put("executionId", "exe-edge-1");
        hbOk.put("leaseId", leaseId);
        hbOk.put("fencingToken", Long.valueOf(fencingToken));
        hbOk.put("leaseDurationMillis", Long.valueOf(60000L));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/heartbeat")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-gpu-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(hbOk)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        Map<String, Object> hbStale = new LinkedHashMap<String, Object>(hbOk);
        hbStale.put("fencingToken", Long.valueOf(fencingToken + 99L));
        MvcResult hbFenced = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/heartbeat")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-gpu-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(hbStale)))
                .andExpect(MockMvcResultMatchers.status().isConflict())
                .andReturn();
        Assert.assertEquals(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED, readJsonMap(hbFenced).get("errorCode"));

        // 9. Edge outcome with sliceUsage + durable Idempotency-Key across simulated center restart!
        Map<String, Object> sliceUsage = new LinkedHashMap<String, Object>();
        sliceUsage.put("promptTokens", Integer.valueOf(120));
        sliceUsage.put("completionTokens", Integer.valueOf(80));
        sliceUsage.put("totalTokens", Integer.valueOf(200));
        sliceUsage.put("toolCalls", Integer.valueOf(2));
        Map<String, Object> outcome = new LinkedHashMap<String, Object>();
        outcome.put("executionId", "exe-edge-1");
        outcome.put("leaseId", leaseId);
        outcome.put("fencingToken", Long.valueOf(fencingToken));
        outcome.put("status", "SUCCEEDED");
        outcome.put("outputText", "Edge execution complete");
        outcome.put("sliceUsage", sliceUsage);
        Map<String, Object> outcomeReq = new LinkedHashMap<String, Object>();
        outcomeReq.put("outcome", outcome);

        MvcResult outFirst = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/outcome")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "edge-outcome-key-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-gpu-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(outcomeReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Boolean.FALSE, readJsonMap(outFirst).get("idempotentReplay"));

        // Verify N-01: sliceUsage.totalTokens=200 accumulated into task budgetUsage.tokensUsed!
        MvcResult taskCheck = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .param("scope", "repo/edge"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        List<Map<String, Object>> edgeTasks = (List<Map<String, Object>>) readJsonMap(taskCheck).get("items");
        Assert.assertEquals(1, edgeTasks.size());
        Map<String, Object> budgetUsage = (Map<String, Object>) edgeTasks.get(0).get("budgetUsage");
        Assert.assertNotNull("Task budgetUsage must be updated after edge outcome", budgetUsage);
        Assert.assertEquals(200L, ((Number) budgetUsage.get("totalTokens")).longValue());

        // Simulate center restart by instantiating a brand new HarnessCenterController on same DataSource!
        MockMvc restartedMvc = buildMockMvc(buildController());
        MvcResult outReplayAfterRestart = restartedMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/outcome")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "edge-outcome-key-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-gpu-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(outcomeReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Boolean.TRUE, readJsonMap(outReplayAfterRestart).get("idempotentReplay"));

        // 10. Drain node -> rejects new claims (403); Revoke node -> immediately rejects token (401).
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/nodes/edge-gpu-1/drain")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-drain-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"maintenance\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/claim")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-gpu-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden());

        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/nodes/edge-gpu-1/revoke")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-revoke-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"decommissioned\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/heartbeat")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-gpu-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(hbOk)))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testMultiTenantJdbcBearerEdgeAuthWithoutTenantHeaderAndNodeLifecycleGates() throws Exception {
        // Register an IdentityProvider-backed WORKER_NODE principal bound to edge-bearer-1 (e.g. Sa-Token / OIDC worker).
        identityProvider.registerUser("tenant-a", "worker-bearer", "pass-wb", "worker-bearer-1",
                Collections.singleton(TenantRole.WORKER_NODE), "edge-bearer-1");
        String workerBearerToken = identityProvider.authenticate(AuthCredentials.builder()
                .type(AuthCredentials.Type.PASSWORD).tenantId("tenant-a")
                .username("worker-bearer").password("pass-wb").build()).getAccessToken();

        // 1. Invite + enroll node -> PENDING_APPROVAL: Bearer-only call without X-Ai4j-Tenant-Id must fail with 403 NODE_PENDING_APPROVAL (not 400 TENANT_REQUIRED).
        MvcResult inviteRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/nodes/invites")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-inv-bearer-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"preboundNodeId\":\"edge-bearer-1\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        String inviteCode = (String) readJsonMap(inviteRes).get("inviteCode");

        Map<String, Object> enrollBody = new LinkedHashMap<String, Object>();
        enrollBody.put("inviteCode", inviteCode);
        enrollBody.put("nodeId", "edge-bearer-1");
        enrollBody.put("displayName", "Bearer Edge Worker");
        enrollBody.put("tags", Collections.singletonList("bearer-pool"));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/nodes/enroll")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(enrollBody)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        MvcResult pendingDenied = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/claim")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + workerBearerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-bearer-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tags\":[\"bearer-pool\"]}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals(JdbcNodeOnboardingStore.ERROR_NODE_PENDING_APPROVAL,
                readJsonMap(pendingDenied).get("errorCode"));

        // 2. Approve node -> ACTIVE, create task + execution targeted to bearer-pool.
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/nodes/edge-bearer-1/approve")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-app-bearer-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-tb-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"taskId\":\"task-bearer-1\",\"scopeKey\":\"repo/bearer\",\"title\":\"Bearer Edge Task\",\"requiredTags\":[\"bearer-pool\"]}"))
                .andExpect(MockMvcResultMatchers.status().isOk());
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/executions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-eb-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"executionId\":\"exe-bearer-1\",\"taskId\":\"task-bearer-1\",\"scopeKey\":\"repo/bearer\",\"requiredTags\":[\"bearer-pool\"]}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        // 3. Bearer /edge/claim WITHOUT X-Ai4j-Tenant-Id must succeed via IdentityProvider fallback!
        MvcResult claimRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/claim")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + workerBearerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-bearer-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tags\":[\"bearer-pool\"]}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> claimBody = readJsonMap(claimRes);
        Assert.assertEquals(Boolean.TRUE, claimBody.get("claimed"));
        Map<String, Object> claimedExec = (Map<String, Object>) claimBody.get("execution");
        String leaseId = (String) claimedExec.get("leaseId");
        long fencingToken = ((Number) claimedExec.get("fencingToken")).longValue();

        // 4. Bearer /edge/heartbeat WITH mirrored X-Fleet-Token + X-Ai4j-Tenant-Id must still fall back to IdentityProvider!
        Map<String, Object> hbBody = new LinkedHashMap<String, Object>();
        hbBody.put("executionId", "exe-bearer-1");
        hbBody.put("leaseId", leaseId);
        hbBody.put("fencingToken", Long.valueOf(fencingToken));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/heartbeat")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + workerBearerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, workerBearerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-bearer-1")
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(hbBody)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        // 5. Bearer /edge/outcome WITHOUT X-Ai4j-Tenant-Id must succeed!
        Map<String, Object> outReq = new LinkedHashMap<String, Object>();
        outReq.put("executionId", "exe-bearer-1");
        outReq.put("leaseId", leaseId);
        outReq.put("fencingToken", Long.valueOf(fencingToken));
        outReq.put("status", "SUCCEEDED");
        outReq.put("outputText", "Bearer edge done");
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/outcome")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-out-bearer-1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + workerBearerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-bearer-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(outReq)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        // 6. Drain -> Bearer /edge/claim without tenant header rejected 403 NODE_DRAINING.
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/nodes/edge-bearer-1/drain")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-drain-bearer-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"drain\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        MvcResult drainDenied = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/claim")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + workerBearerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-bearer-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tags\":[\"bearer-pool\"]}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals(JdbcNodeOnboardingStore.ERROR_NODE_DRAINING, readJsonMap(drainDenied).get("errorCode"));

        // 7. Revoke -> Bearer /edge/heartbeat without tenant header rejected 401 AUTH_TOKEN_REVOKED.
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/nodes/edge-bearer-1/revoke")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-revoke-bearer-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"revoked\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        MvcResult revokeDenied = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/heartbeat")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + workerBearerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-bearer-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(hbBody)))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized())
                .andReturn();
        Assert.assertEquals(HarnessAuthorizationException.ERROR_TOKEN_REVOKED,
                readJsonMap(revokeDenied).get("errorCode"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testGovernanceSelfReviewIronLawAndIndependentCloseout() throws Exception {
        // Alice creates & submits a task
        Map<String, Object> task = new LinkedHashMap<String, Object>();
        task.put("taskId", "task-gov-1");
        task.put("scopeKey", "repo/gov");
        task.put("title", "Governed task");
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-gov-t1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(task)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        MvcResult updated = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/task-gov-1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-gov-update")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"goal\":\"rework\",\"plan\":\"verify\",\"metadata\":{\"stage\":\"review\"}}"))
                .andExpect(MockMvcResultMatchers.status().isOk()).andReturn();
        Map<String, Object> changedTask = (Map<String, Object>) readJsonMap(updated).get("task");
        Assert.assertEquals("Governed task", changedTask.get("title"));
        Assert.assertEquals("rework", changedTask.get("goal"));
        Assert.assertEquals("verify", changedTask.get("plan"));
        Assert.assertEquals("review", ((Map<?, ?>) changedTask.get("metadata")).get("stage"));

        MvcResult replay = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/task-gov-1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-gov-update")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"goal\":\"rework\",\"plan\":\"verify\",\"metadata\":{\"stage\":\"review\"}}"))
                .andExpect(MockMvcResultMatchers.status().isOk()).andReturn();
        Assert.assertEquals(Boolean.TRUE, readJsonMap(replay).get("idempotentReplay"));
        Assert.assertEquals(changedTask.get("version"), ((Map<?, ?>) readJsonMap(replay).get("task")).get("version"));

        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/task-gov-1/transition")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-gov-tr1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetStatus\":\"ACTIVE\",\"reason\":\"start\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        // Also exercise work budget update, execution steer, and escalation answer endpoints.
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/works")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-gov-w1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workId\":\"work-gov-1\",\"scopeKey\":\"repo/gov\",\"title\":\"Gov Work\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());
        mockMvc.perform(MockMvcRequestBuilders.put("/api/harness/works/work-gov-1/budget")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-gov-wb1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"maxTotalTokens\":50000,\"maxConsecutiveFailures\":3}"))
                .andExpect(MockMvcResultMatchers.status().isOk());
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/executions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-gov-ex1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"executionId\":\"exe-gov-1\",\"taskId\":\"task-gov-1\",\"scopeKey\":\"repo/gov\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/executions/exe-gov-1/steer")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-gov-steer1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedTaskId\":\"task-gov-1\",\"expectedVersion\":1,\"instructions\":\"Focus on unit tests\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());
        // Seed an escalation under tenant-a and answer it through REST
        String escalationId;
        try (TenantContext.Scope ignored = TenantContext.open("tenant-a")) {
            escalationId = gateway.escalate(
                    "task-gov-1", "Choose rollout strategy?",
                    Arrays.asList("canary", "full"), "canary", "Lower blast radius").getEscalationId();
        }
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/escalations/" + escalationId + "/answer")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-gov-esc1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"answer\":\"Use canary first\",\"selectedOption\":\"canary\",\"rationale\":\"Safer\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        // Complete exe-gov-1 so submission references a SUCCEEDED execution (required by Harness completion gate)
        try (TenantContext.Scope ignored = TenantContext.open("tenant-a")) {
            io.github.lnyocly.ai4j.harness.ExecutionRecord claimed = gateway.claimNextExecution(
                    io.github.lnyocly.ai4j.harness.LeaseClaimRequest.builder()
                            .workerId("worker-gov")
                            .nodeId("node-gov")
                            .scopeKey("repo/gov")
                            .leaseDurationMillis(30_000L)
                            .build());
            Assert.assertNotNull(claimed);
            gateway.persistExecutionOutcome(io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(io.github.lnyocly.ai4j.harness.ExecutionStatus.SUCCEEDED)
                    .outputText("Completed governed execution")
                    .build());
        }

        MvcResult submitRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/task-gov-1/submit")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-gov-sub1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"executionId\":\"exe-gov-1\",\"completionClaim\":\"Implemented feature\",\"verificationNotes\":\"All tests green\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> sub = (Map<String, Object>) readJsonMap(submitRes).get("submission");
        String submissionId = String.valueOf(sub.get("submissionId"));

        // Alice CANNOT review her own submission (KernelGovernanceGuard iron law -> 403 AUTH_SELF_REVIEW_DENIED)
        MvcResult selfReview = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/submissions/" + submissionId + "/reviews")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-self-rev")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"verdict\":\"APPROVED\",\"summary\":\"Looks good to myself\"}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals(HarnessAuthorizationException.ERROR_SELF_REVIEW_DENIED,
                readJsonMap(selfReview).get("errorCode"));

        // Independent reviewer Bob approves review & grants consent, then completes task cleanly!
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/submissions/" + submissionId + "/reviews")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-bob-rev")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"verdict\":\"APPROVED\",\"summary\":\"Verified independently\",\"rationale\":\"LGTM\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/submissions/" + submissionId + "/consents")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-bob-consent")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"approved\":true,\"rationale\":\"Accepted\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        MvcResult completeRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/task-gov-1/complete")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-bob-complete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"submissionId\":\"" + submissionId + "\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> completedTask = (Map<String, Object>) readJsonMap(completeRes).get("task");
        Assert.assertEquals("DONE", completedTask.get("status"));
    }

    @Test
    public void testTenantIsolatedSseStreamAndIncrementalCatchUp() throws Exception {
        final List<Map<String, Object>> tenantAFrames = new CopyOnWriteArrayList<Map<String, Object>>();
        final List<Map<String, Object>> tenantBFrames = new CopyOnWriteArrayList<Map<String, Object>>();

        sseHub.subscribe("tenant-a", Collections.<HarnessEventRecord>emptyList(),
                new BiConsumer<String, Map<String, Object>>() {
                    @Override
                    public void accept(String eventName, Map<String, Object> frame) {
                        if (!"connected".equals(eventName)) {
                            tenantAFrames.add(frame);
                        }
                    }
                });
        sseHub.subscribe("tenant-b", Collections.<HarnessEventRecord>emptyList(),
                new BiConsumer<String, Map<String, Object>>() {
                    @Override
                    public void accept(String eventName, Map<String, Object> frame) {
                        if (!"connected".equals(eventName)) {
                            tenantBFrames.add(frame);
                        }
                    }
                });

        // Tenant A creates a work & task -> ONLY Tenant A receives SSE live frames!
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/works")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-sse-w1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workId\":\"work-sse-a\",\"scopeKey\":\"repo/sse\",\"title\":\"SSE Work A\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-sse-t1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"taskId\":\"task-sse-a\",\"workId\":\"work-sse-a\",\"scopeKey\":\"repo/sse\",\"title\":\"SSE Task A\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        Assert.assertTrue("Tenant A subscriber must receive live ledger events", tenantAFrames.size() >= 2);
        for (Map<String, Object> frame : tenantAFrames) {
            Assert.assertEquals("tenant-a", frame.get("tenantId"));
        }
        Assert.assertTrue("Tenant B subscriber must NEVER receive Tenant A events", tenantBFrames.isEmpty());

        // HTTP SSE endpoint enforces auth & cross-tenant fence & supports Last-Event-ID / afterSeq
        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/events/stream"))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized());

        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/events/stream")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .param("tenantId", "tenant-b"))
                .andExpect(MockMvcResultMatchers.status().isForbidden());

        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/events/stream")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_LAST_EVENT_ID, "1"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.request().asyncStarted());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readJsonMap(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return HarnessJson.fromJson(body, Map.class);
    }

    private static final class InMemoryTestIdentityProvider implements IdentityProvider {
        private final Map<String, UserRecord> usersByKey = new ConcurrentHashMap<String, UserRecord>();
        private final Map<String, AuthPrincipal> sessionsByToken = new ConcurrentHashMap<String, AuthPrincipal>();

        void registerUser(String tenantId, String username, String password, String principalId, Set<TenantRole> roles) {
            registerUser(tenantId, username, password, principalId, roles, null);
        }

        void registerUser(String tenantId, String username, String password, String principalId,
                          Set<TenantRole> roles, String nodeId) {
            String key = TenantContext.normalizeTenantId(tenantId) + ":" + username;
            usersByKey.put(key, new UserRecord(
                    TenantContext.normalizeTenantId(tenantId), username, password, principalId, roles, nodeId));
        }

        @Override
        public String providerId() {
            return "test-local";
        }

        @Override
        public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder()
                    .providerId("test-local")
                    .displayName("Test Local Password Auth")
                    .authMode(AuthCapabilityManifest.AuthMode.PASSWORD_TOKEN)
                    .loginSupported(true)
                    .logoutSupported(true)
                    .tokenRevocationSupported(true)
                    .directorySupported(true)
                    .multiTenantSupported(true)
                    .loginFields(Arrays.asList("tenantId", "username", "password"))
                    .build();
        }

        @Override
        public AuthSession authenticate(AuthCredentials credentials) {
            String tenant = TenantContext.normalizeTenantId(credentials.getTenantId());
            UserRecord user = usersByKey.get(tenant + ":" + credentials.getUsername());
            if (user == null || !user.password.equals(credentials.getPassword())) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_UNAUTHENTICATED, "Invalid credentials");
            }
            long now = System.currentTimeMillis();
            AuthPrincipal principal = AuthPrincipal.builder()
                    .principalId(user.principalId)
                    .tenantId(user.tenantId)
                    .displayName(user.username)
                    .authProvider(providerId())
                    .roles(user.roles)
                    .nodeId(user.nodeId)
                    .authenticatedAtEpochMs(now)
                    .expiresAtEpochMs(now + 3600_000L)
                    .build();
            String token = "tok_" + UUID.randomUUID().toString().replace("-", "");
            sessionsByToken.put(token, principal);
            return AuthSession.builder()
                    .sessionId("sess_" + token.substring(4, 12))
                    .accessToken(token)
                    .principal(principal)
                    .issuedAtEpochMs(now)
                    .expiresAtEpochMs(now + 3600_000L)
                    .build();
        }

        @Override
        public AuthPrincipal verifyToken(String token) {
            AuthPrincipal principal = token == null ? null : sessionsByToken.get(token);
            if (principal == null) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_TOKEN_REVOKED, "Token missing or revoked");
            }
            return principal;
        }

        @Override
        public void revokeToken(String token) {
            if (token != null) {
                sessionsByToken.remove(token);
            }
        }

        @Override
        public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
            String norm = TenantContext.normalizeTenantId(tenantId);
            List<String> keys = new ArrayList<String>();
            for (Map.Entry<String, AuthPrincipal> entry : sessionsByToken.entrySet()) {
                if (norm.equals(entry.getValue().getTenantId())
                        && principalId.equals(entry.getValue().getPrincipalId())) {
                    keys.add(entry.getKey());
                }
            }
            for (String key : keys) {
                sessionsByToken.remove(key);
            }
        }

        private static final class UserRecord {
            final String tenantId;
            final String username;
            final String password;
            final String principalId;
            final Set<TenantRole> roles;
            final String nodeId;

            UserRecord(String tenantId, String username, String password, String principalId,
                       Set<TenantRole> roles, String nodeId) {
                this.tenantId = tenantId;
                this.username = username;
                this.password = password;
                this.principalId = principalId;
                this.roles = roles;
                this.nodeId = nodeId;
            }
        }
    }

    private static final class InMemoryTestDirectoryResolver implements DirectoryResolver {
        private final List<DepartmentInfo> departments = new CopyOnWriteArrayList<DepartmentInfo>();

        void addDepartment(DepartmentInfo info) {
            departments.add(info);
        }

        @Override
        public String resolverId() {
            return "test-dir";
        }

        @Override
        public Optional<AuthPrincipal> findPrincipal(String tenantId, String principalId) {
            return Optional.empty();
        }

        @Override
        public Optional<DepartmentInfo> findDepartment(String tenantId, String departmentId) {
            String norm = TenantContext.normalizeTenantId(tenantId);
            for (DepartmentInfo dept : departments) {
                if (norm.equals(dept.getTenantId()) && departmentId.equals(dept.getDepartmentId())) {
                    return Optional.of(dept);
                }
            }
            return Optional.empty();
        }

        @Override
        public List<DepartmentInfo> listDepartments(String tenantId) {
            String norm = TenantContext.normalizeTenantId(tenantId);
            List<DepartmentInfo> out = new ArrayList<DepartmentInfo>();
            for (DepartmentInfo dept : departments) {
                if (norm.equals(dept.getTenantId())) {
                    out.add(dept);
                }
            }
            return out;
        }

        @Override
        public List<AuthPrincipal> listDepartmentMembers(String tenantId, String departmentId) {
            return Collections.emptyList();
        }
    }
}
