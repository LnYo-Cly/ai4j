package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberStore;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.ProjectInviteCreateRequest;
import io.github.lnyocly.ai4j.harness.auth.ProjectInviteIssueResult;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberRole;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberService;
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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Verifies same-tenant cross-project permission isolation across Center ledger reads/writes,
 * {@code GET /api/harness/projects} authorized ledger discovery, and project-filtered SSE streaming.
 */
public class HarnessCenterProjectPermissionMockMvcTest {

    private static final String TENANT = "tenant-ent";
    private static final String PROJ_ALPHA = "proj-alpha";
    private static final String PROJ_BETA = "proj-beta";

    private HarnessCommandGateway gateway;
    private JdbcRbacAuthorizer rbac;
    private HarnessAuthorizer authorizer;
    private ProjectMemberService memberService;
    private HarnessCenterSseHub sseHub;
    private StubIdp idp;
    private MockMvc mockMvc;

    private AuthPrincipal alicePrincipal;
    private AuthPrincipal bobPrincipal;
    private String aliceToken;
    private String bobToken;
    private String charlieToken;
    private String tenantBToken;

    private String alphaTaskId;
    private String betaTaskId;
    private String betaExecId;

    @Before
    public void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:proj_perm_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        AiHarnessProperties properties = new AiHarnessProperties();
        properties.setMode("center");
        properties.setHarnessId("center-ent");
        properties.setMultiTenant(true);
        properties.setMinEdgeProtocolVersion(1);
        properties.getWeb().setEnabled(true);
        properties.getWeb().setBasePath("/api/harness");

        JdbcHarnessStore store = JdbcHarnessStore.multiTenant(ds, "center-ent");
        this.gateway = new HarnessCommandGateway(store, HarnessContract.builder().build(), HarnessActor.agent("center"));
        FleetCenterService fleetCenter = new FleetCenterService(gateway);
        this.rbac = new JdbcRbacAuthorizer(ds, HarnessSqlDialect.detect(ds), true, true);
        this.authorizer = KernelGovernanceGuard.wrap(rbac);
        JdbcNodeOnboardingStore onboardingStore = new JdbcNodeOnboardingStore(
                ds, HarnessSqlDialect.detect(ds), "center-ent", authorizer);
        JdbcProjectMemberStore memberStore = new JdbcProjectMemberStore(ds, HarnessSqlDialect.detect(ds), true);
        this.sseHub = new HarnessCenterSseHub(0L);
        this.idp = new StubIdp();

        this.memberService = new ProjectMemberService(
                memberStore,
                rbac,
                new Supplier<List<IdentityProvider>>() {
                    @Override
                    public List<IdentityProvider> get() {
                        return Collections.<IdentityProvider>singletonList(idp);
                    }
                },
                gateway,
                "center-ent",
                System::currentTimeMillis);

        rbac.grantRole(TENANT, "user-alice", TenantRole.TENANT_ADMIN, "ops", "bootstrap");
        memberService.seedActiveMember(TENANT, PROJ_ALPHA, "user-alice", "Alice", "alice@corp.io",
                ProjectMemberRole.ADMIN, "bootstrap");
        memberService.seedActiveMember(TENANT, PROJ_BETA, "user-alice", "Alice", "alice@corp.io",
                ProjectMemberRole.ADMIN, "bootstrap");
        memberService.seedActiveMember(TENANT, PROJ_ALPHA, "user-bob", "Bob", "bob@corp.io",
                ProjectMemberRole.MEMBER, "user-alice");

        this.alicePrincipal = AuthPrincipal.builder()
                .principalId("user-alice").tenantId(TENANT).displayName("Alice")
                .role(TenantRole.TENANT_ADMIN).build();
        this.bobPrincipal = AuthPrincipal.builder()
                .principalId("user-bob").tenantId(TENANT).displayName("Bob")
                .role(TenantRole.MEMBER).build();
        AuthPrincipal charliePrincipal = AuthPrincipal.builder()
                .principalId("user-charlie").tenantId(TENANT).displayName("Charlie").build();
        AuthPrincipal davePrincipal = AuthPrincipal.builder()
                .principalId("user-dave").tenantId("tenant-other").displayName("Dave")
                .role(TenantRole.TENANT_ADMIN).build();

        // Charlie accepts a requiresApproval invite to proj-beta -> PENDING_APPROVAL (must NOT see proj-beta)
        ProjectInviteIssueResult pendingInvite = memberService.createInvite(
                alicePrincipal, PROJ_BETA,
                ProjectInviteCreateRequest.builder()
                        .role(ProjectMemberRole.MEMBER)
                        .targetPrincipalId("user-charlie")
                        .requiresApproval(true)
                        .build());
        memberService.acceptInvite(charliePrincipal, pendingInvite.getToken());

        this.aliceToken = idp.issue(alicePrincipal);
        this.bobToken = idp.issue(bobPrincipal);
        this.charlieToken = idp.issue(charliePrincipal);
        this.tenantBToken = idp.issue(davePrincipal);

        try (TenantContext.Scope ignored = TenantContext.open(TENANT)) {
            WorkRecord wAlpha = gateway.createWork(null, PROJ_ALPHA, "Alpha Work", "Alpha goal", null, null, HarnessActor.human("user-alice"));
            WorkRecord wBeta = gateway.createWork(null, PROJ_BETA, "Beta Secret Work", "Beta goal", null, null, HarnessActor.human("user-alice"));
            TaskRecord tAlpha = gateway.createTask(HarnessTaskSpec.builder()
                    .scopeKey(PROJ_ALPHA).workId(wAlpha.getWorkId()).title("Alpha Task").build(), HarnessActor.human("user-alice"));
            TaskRecord tBeta = gateway.createTask(HarnessTaskSpec.builder()
                    .scopeKey(PROJ_BETA).workId(wBeta.getWorkId()).title("Beta Secret Task").build(), HarnessActor.human("user-alice"));
            ExecutionRecord eAlpha = gateway.createExecution(HarnessExecutionSpec.builder()
                    .scopeKey(PROJ_ALPHA).taskId(tAlpha.getTaskId()).build(), HarnessActor.human("user-alice"));
            ExecutionRecord eBeta = gateway.createExecution(HarnessExecutionSpec.builder()
                    .scopeKey(PROJ_BETA).taskId(tBeta.getTaskId()).build(), HarnessActor.human("user-alice"));
            Assert.assertNotNull(eAlpha);
            this.alphaTaskId = tAlpha.getTaskId();
            this.betaTaskId = tBeta.getTaskId();
            this.betaExecId = eBeta.getExecutionId();
        }

        HarnessCenterController centerController = new HarnessCenterController(
                gateway, fleetCenter, properties, sseHub, onboardingStore, authorizer,
                Collections.<IdentityProvider>singletonList(idp), Collections.<DirectoryResolver>emptyList(), null, null);
        HarnessProjectMemberController memberController = new HarnessProjectMemberController(
                gateway, fleetCenter, properties, sseHub, onboardingStore, authorizer,
                Collections.<IdentityProvider>singletonList(idp), Collections.<DirectoryResolver>emptyList(),
                null, null, memberService);

        this.mockMvc = MockMvcBuilders.standaloneSetup(centerController, memberController)
                .addPlaceholderValue("ai4j.harness.web.base-path", "/api/harness")
                .build();
    }

    @After
    public void tearDown() {
        sseHub.destroy();
        gateway.close();
        Assert.assertNull(AuthContext.currentPrincipal());
        Assert.assertNull(TenantContext.currentTenantId());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void authorizedProjectDirectoryFiltersByActiveMembershipAndTenantAdmin() throws Exception {
        // Alice (TENANT_ADMIN) sees both proj-alpha and proj-beta
        MvcResult aliceRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/projects")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        List<Map<String, Object>> aliceProjects = (List<Map<String, Object>>) readJsonMap(aliceRes).get("projects");
        Assert.assertEquals(2, aliceProjects.size());
        Assert.assertEquals(PROJ_ALPHA, aliceProjects.get(0).get("projectId"));
        Assert.assertEquals(PROJ_BETA, aliceProjects.get(1).get("projectId"));

        // Bob (ACTIVE member of proj-alpha only) sees ONLY proj-alpha
        MvcResult bobRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/projects")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> bobBody = readJsonMap(bobRes);
        List<Map<String, Object>> bobProjects = (List<Map<String, Object>>) bobBody.get("projects");
        Assert.assertEquals(Integer.valueOf(1), Integer.valueOf(((Number) bobBody.get("count")).intValue()));
        Assert.assertEquals(PROJ_ALPHA, bobProjects.get(0).get("projectId"));
        Assert.assertEquals("MEMBER", bobProjects.get(0).get("memberRole"));

        // Charlie (PENDING_APPROVAL only) sees 0 authorized projects
        MvcResult charlieRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/projects")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + charlieToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Integer.valueOf(0), Integer.valueOf(((Number) readJsonMap(charlieRes).get("count")).intValue()));

        // Cross-tenant caller -> 403 AUTH_CROSS_TENANT_DENIED
        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/projects")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenantBToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, TENANT))
                .andExpect(MockMvcResultMatchers.status().isForbidden());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void ledgerReadsAndWritesEnforcePerProjectMembershipWithinSameTenant() throws Exception {
        // Bob reading authorized scope proj-alpha -> 200
        MvcResult bobAlphaTasks = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/tasks")
                        .param("scope", PROJ_ALPHA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        List<Map<String, Object>> alphaItems = (List<Map<String, Object>>) readJsonMap(bobAlphaTasks).get("items");
        Assert.assertEquals(1, alphaItems.size());
        Assert.assertEquals(alphaTaskId, alphaItems.get(0).get("taskId"));

        // Bob explicitly requesting unauthorized scope proj-beta (plain or project: prefix) -> 403 MEMBER_NOT_ACTIVE
        MvcResult bobBetaDenied = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/tasks")
                        .param("scope", PROJ_BETA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals(ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE, readJsonMap(bobBetaDenied).get("errorCode"));

        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/works")
                        .param("scope", "project:" + PROJ_BETA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
                .andExpect(MockMvcResultMatchers.status().isForbidden());

        // Bob unscoped GET /works, /tasks, /executions -> sees ONLY proj-alpha (proj-beta filtered out!)
        MvcResult bobUnscopedWorks = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/works")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        List<Map<String, Object>> bobWorkItems = (List<Map<String, Object>>) readJsonMap(bobUnscopedWorks).get("items");
        Assert.assertEquals(1, bobWorkItems.size());
        Assert.assertEquals(PROJ_ALPHA, bobWorkItems.get(0).get("scopeKey"));

        MvcResult bobUnscopedTasks = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        List<Map<String, Object>> bobTaskItems = (List<Map<String, Object>>) readJsonMap(bobUnscopedTasks).get("items");
        Assert.assertEquals(1, bobTaskItems.size());
        Assert.assertEquals(alphaTaskId, bobTaskItems.get(0).get("taskId"));

        // Alice (TENANT_ADMIN) unscoped GET /tasks -> sees BOTH projects
        MvcResult aliceUnscopedTasks = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(2, ((List<Object>) readJsonMap(aliceUnscopedTasks).get("items")).size());

        // Bob writing to proj-alpha -> 200; writing to proj-beta -> 403 MEMBER_NOT_ACTIVE
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-alpha-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scopeKey\":\"proj-alpha\",\"title\":\"Bob Alpha Task\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        MvcResult bobCreateBetaDenied = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-beta-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scopeKey\":\"proj-beta\",\"title\":\"Unauthorized Beta Task\"}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals(ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE, readJsonMap(bobCreateBetaDenied).get("errorCode"));

        // Bob mutating existing task / execution in proj-beta by ID -> 403 MEMBER_NOT_ACTIVE
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/" + betaTaskId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-update-beta")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"goal\":\"ACTIVE\"}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden());

        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/" + betaTaskId + "/transition")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-trans-beta")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetStatus\":\"ACTIVE\"}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden());

        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/executions/" + betaExecId + "/steer")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-steer-beta")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instructions\":\"steal beta\"}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden());

        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/tasks/" + betaTaskId + "/overlaps")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
                .andExpect(MockMvcResultMatchers.status().isForbidden());
    }

    @Test
    public void sseTicketsAndLiveStreamIsolateProjectsAndStopImmediatelyOnRevoke() throws Exception {
        // Bob requesting SSE ticket for unauthorized proj-beta -> 403 MEMBER_NOT_ACTIVE
        MvcResult betaTicketDenied = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/events/ticket")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"projectId\":\"proj-beta\"}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals(ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE, readJsonMap(betaTicketDenied).get("errorCode"));

        // Bob requesting SSE ticket for authorized proj-alpha -> 200 with projectId=proj-alpha
        MvcResult alphaTicketRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/events/ticket")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"projectId\":\"proj-alpha\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> ticketBody = readJsonMap(alphaTicketRes);
        String alphaTicket = String.valueOf(ticketBody.get("ticket"));
        Assert.assertEquals(PROJ_ALPHA, ticketBody.get("projectId"));

        // Reusing proj-alpha ticket to subscribe to proj-beta -> 403
        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/events/stream")
                        .param("ticket", alphaTicket)
                        .param("projectId", PROJ_BETA))
                .andExpect(MockMvcResultMatchers.status().isForbidden());

        // Live SSE hub filtering: Bob receives proj-alpha events, NEVER proj-beta events,
        // and stops receiving proj-alpha events immediately after revocation!
        final List<String> bobDelivered = new CopyOnWriteArrayList<String>();
        Predicate<HarnessEventRecord> bobFilter = HarnessProjectScopeGuard.buildEventFilter(
                authorizer, gateway, TENANT, bobPrincipal, null);
        sseHub.subscribe(TENANT, Collections.<HarnessEventRecord>emptyList(),
                new BiConsumer<String, Map<String, Object>>() {
                    @Override
                    public void accept(String eventName, Map<String, Object> frame) {
                        if (!"connected".equals(eventName)) {
                            bobDelivered.add(eventName + ":" + frame.get("entityId"));
                        }
                    }
                },
                bobFilter);

        sseHub.publishEvent(TENANT, "task.updated", "TASK", alphaTaskId, 10L,
                Collections.<String, Object>singletonMap("scopeKey", PROJ_ALPHA));
        sseHub.publishEvent(TENANT, "task.updated", "TASK", betaTaskId, 11L,
                Collections.<String, Object>singletonMap("scopeKey", PROJ_BETA));
        Assert.assertEquals(Collections.singletonList("task.updated:" + alphaTaskId), bobDelivered);

        // Revoke Bob from proj-alpha -> next live proj-alpha event is blocked immediately
        memberService.revokeMember(alicePrincipal, PROJ_ALPHA, "user-bob", "left project");
        sseHub.publishEvent(TENANT, "task.updated", "TASK", alphaTaskId, 12L,
                Collections.<String, Object>singletonMap("scopeKey", PROJ_ALPHA));
        Assert.assertEquals(1, bobDelivered.size());
    }

    @Test
    public void evidenceIsIdempotentAndFilteredByMembershipAndLinkedTask() throws Exception {
        String path = "/api/harness/evidence";
        String data = "{\"scopeKey\":\"proj-alpha\",\"kind\":\"test\",\"summary\":\"passed\",\"taskId\":\"" + alphaTaskId + "\"}";
        Object id = null;
        for (int i = 0; i < 2; i++) {
            MvcResult result = mockMvc.perform(MockMvcRequestBuilders.post(path)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
                            .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "record-evidence")
                            .contentType(MediaType.APPLICATION_JSON).content(data))
                    .andExpect(MockMvcResultMatchers.status().isOk()).andReturn();
            Map<String, Object> receipt = readJsonMap(result);
            Assert.assertEquals(i == 1, receipt.get("idempotentReplay"));
            if (i == 0) id = receipt.get("evidenceId");
            Assert.assertNotNull(id);
            Assert.assertEquals(id, receipt.get("evidenceId"));
        }
        mockMvc.perform(MockMvcRequestBuilders.post(path)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
                        .contentType(MediaType.APPLICATION_JSON).content(data))
                .andExpect(MockMvcResultMatchers.status().isBadRequest());
        for (String denied : new String[]{data.replace(alphaTaskId, betaTaskId),
                data.replace(alphaTaskId, betaTaskId).replace(PROJ_ALPHA, PROJ_BETA),
                "{\"scopeKey\":\"proj-alpha\",\"executionId\":\"" + betaExecId + "\"}"}) {
            mockMvc.perform(MockMvcRequestBuilders.post(path)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
                            .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "record-evidence")
                            .contentType(MediaType.APPLICATION_JSON).content(denied))
                    .andExpect(MockMvcResultMatchers.status().isForbidden());
        }
        mockMvc.perform(MockMvcRequestBuilders.post(path)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "record-evidence")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(data.replace(alphaTaskId, betaTaskId).replace(PROJ_ALPHA, PROJ_BETA)))
                .andExpect(MockMvcResultMatchers.status().isOk());
        for (String route : new String[]{path, path + "?scope=proj-alpha", "/api/harness/tasks/" + alphaTaskId + "/evidence"}) {
            MvcResult result = mockMvc.perform(MockMvcRequestBuilders.get(route)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
                    .andExpect(MockMvcResultMatchers.status().isOk()).andReturn();
            Map<String, Object> response = readJsonMap(result);
            Assert.assertEquals(1, response.get("count"));
            Assert.assertEquals(id, ((Map<?, ?>) ((List<?>) response.get("items")).get(0)).get("evidenceId"));
        }
        for (String route : new String[]{path + "?scope=proj-beta", "/api/harness/tasks/" + betaTaskId + "/evidence"}) {
            mockMvc.perform(MockMvcRequestBuilders.get(route)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
                    .andExpect(MockMvcResultMatchers.status().isForbidden());
        }
    }

    private static Map<String, Object> readJsonMap(MvcResult result) throws Exception {
        return HarnessJson.parseMap(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static final class StubIdp implements IdentityProvider {
        private final Map<String, AuthPrincipal> tokens = new ConcurrentHashMap<String, AuthPrincipal>();

        String issue(AuthPrincipal principal) {
            String tok = "tok_" + UUID.randomUUID().toString().replace("-", "");
            tokens.put(tok, principal);
            return tok;
        }

        @Override
        public String providerId() {
            return "stub-idp";
        }

        @Override
        public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder().providerId("stub-idp").build();
        }

        @Override
        public AuthSession authenticate(AuthCredentials credentials) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AuthPrincipal verifyToken(String token) {
            AuthPrincipal p = tokens.get(token);
            if (p == null) {
                throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_INVALID_TOKEN, "invalid token");
            }
            return p;
        }

        @Override
        public void revokeToken(String token) {
            if (token != null) {
                tokens.remove(token);
            }
        }

        @Override
        public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
            List<String> keys = new ArrayList<String>();
            for (Map.Entry<String, AuthPrincipal> entry : tokens.entrySet()) {
                AuthPrincipal p = entry.getValue();
                if (tenantId.equals(p.getTenantId()) && principalId.equals(p.getPrincipalId())) {
                    keys.add(entry.getKey());
                }
            }
            for (String k : keys) {
                tokens.remove(k);
            }
        }
    }
}
