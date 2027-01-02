package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.TenantContext;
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
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberRole;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberService;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberStore;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.fleet.NodeApprovalResult;
import io.github.lnyocly.ai4j.harness.fleet.NodeEnrollmentRequest;
import io.github.lnyocly.ai4j.harness.fleet.NodeInviteIssueResult;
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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * End-to-end MockMvc &amp; Spring Boot auto-configuration verification for all 7
 * {@link HarnessProjectMemberController} endpoints, HTTP error semantics (401/403/404/409/410),
 * separate human vs device checks, and revocation-induced edge claim blocking.
 */
public class HarnessProjectMemberControllerMockMvcTest {

    private static final String TENANT = "tenant-a";
    private static final String PROJECT = "proj-studio";

    private DataSource dataSource;
    private JdbcHarnessStore store;
    private HarnessCommandGateway gateway;
    private FleetCenterService fleetCenter;
    private JdbcRbacAuthorizer rbac;
    private HarnessAuthorizer authorizer;
    private JdbcNodeOnboardingStore onboardingStore;
    private JdbcProjectMemberStore memberStore;
    private ProjectMemberService memberService;
    private HarnessCenterSseHub sseHub;
    private AiHarnessProperties properties;
    private TestIdentityProvider idp;
    private AtomicLong fakeClock;
    private MockMvc mockMvc;

    private String adminToken;
    private String bobToken;
    private String charlieToken;
    private String tenantBAdminToken;

    @Before
    public void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:w07_ctrl_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        this.dataSource = ds;

        this.properties = new AiHarnessProperties();
        this.properties.setMode("center");
        this.properties.setHarnessId("center-w07");
        this.properties.setMultiTenant(true);
        this.properties.setMinEdgeProtocolVersion(1);
        this.properties.getWeb().setEnabled(true);
        this.properties.getWeb().setBasePath("/api/harness");

        this.store = JdbcHarnessStore.multiTenant(dataSource, "center-w07");
        this.gateway = new HarnessCommandGateway(store, HarnessContract.builder().build(), HarnessActor.agent("center"));
        this.fleetCenter = new FleetCenterService(gateway);
        this.rbac = new JdbcRbacAuthorizer(dataSource, HarnessSqlDialect.detect(dataSource), true, true);
        this.authorizer = KernelGovernanceGuard.wrap(rbac);
        this.onboardingStore = new JdbcNodeOnboardingStore(
                dataSource, HarnessSqlDialect.detect(dataSource), "center-w07", authorizer);
        this.memberStore = new JdbcProjectMemberStore(dataSource, HarnessSqlDialect.detect(dataSource), true);
        this.sseHub = new HarnessCenterSseHub(0L);
        this.idp = new TestIdentityProvider();
        this.fakeClock = new AtomicLong(1_700_000_000_000L);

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
                "center-w07",
                fakeClock::get);

        this.memberService.seedActiveMember(TENANT, PROJECT, "user-alice", "Alice", "alice@example.com",
                ProjectMemberRole.ADMIN, "bootstrap");
        this.memberService.configureBindingSpec(
                TENANT, PROJECT, "center-w07",
                Collections.singletonList("https://git.example.com/ai4j/studio.git"),
                "sha256:studio-fp-001", true);

        this.adminToken = idp.issue(TENANT, "user-alice", "Alice", Collections.singleton(TenantRole.TENANT_ADMIN));
        this.bobToken = idp.issue(TENANT, "user-bob", "Bob", Collections.<TenantRole>emptySet());
        this.charlieToken = idp.issue(TENANT, "user-charlie", "Charlie", Collections.<TenantRole>emptySet());
        this.tenantBAdminToken = idp.issue("tenant-b", "user-dave", "Dave", Collections.singleton(TenantRole.TENANT_ADMIN));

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
    public void allSevenEndpointsErrorSemanticsDeviceSeparationAndRevokeBlockEdgeClaim() throws Exception {
        // 0. Unauthenticated -> 401
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/projects/" + PROJECT + "/invites")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"MEMBER\"}"))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized());

        // 1. Enroll an approved device (without any human member binding) -> 403 MEMBER_NOT_ACTIVE on project endpoints!
        AuthPrincipal alicePrincipal = AuthPrincipal.builder()
                .principalId("user-alice").tenantId(TENANT).role(TenantRole.TENANT_ADMIN).build();
        NodeInviteIssueResult nodeInv = onboardingStore.issueInvite(TENANT, "edge-bob-1", 60_000L, alicePrincipal);
        onboardingStore.applyWithInvite(TENANT, NodeEnrollmentRequest.builder()
                .inviteCode(nodeInv.getInviteCode()).nodeId("edge-bob-1").protocolVersion("1").build());
        NodeApprovalResult approvedNode = onboardingStore.approveNode(TENANT, "edge-bob-1", alicePrincipal);
        String nodeToken = approvedNode.getCredentialToken();

        MvcResult deviceSpecDenied = mockMvc.perform(MockMvcRequestBuilders.get(
                        "/api/harness/projects/" + PROJECT + "/binding-spec")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-bob-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, TENANT))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals(ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE,
                readJsonMap(deviceSpecDenied).get("errorCode"));

        MvcResult deviceMembersDenied = mockMvc.perform(MockMvcRequestBuilders.get(
                        "/api/harness/projects/" + PROJECT + "/members")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-bob-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, TENANT))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals(ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE,
                readJsonMap(deviceMembersDenied).get("errorCode"));

        // 2. POST /projects/{projectId}/invites (targeted to user-bob, requiresApproval=true)
        Map<String, Object> createReq = new LinkedHashMap<String, Object>();
        createReq.put("role", "MEMBER");
        createReq.put("targetPrincipalId", "user-bob");
        createReq.put("ttlSeconds", Long.valueOf(120L));
        createReq.put("requiresApproval", Boolean.TRUE);
        MvcResult invRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/projects/" + PROJECT + "/invites")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(createReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        String bobInviteToken = String.valueOf(readJsonMap(invRes).get("token"));
        Assert.assertTrue(bobInviteToken.startsWith("pinv_"));

        // Wrong principal (Charlie) -> 403 INVITE_PRINCIPAL_MISMATCH + reinviteHint
        MvcResult mismatchRes = mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/harness/projects/invites/" + bobInviteToken + "/accept")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + charlieToken))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Map<String, Object> mismatchBody = readJsonMap(mismatchRes);
        Assert.assertEquals(ProjectMemberService.ERROR_INVITE_PRINCIPAL_MISMATCH, mismatchBody.get("errorCode"));
        Assert.assertNotNull(mismatchBody.get("reinviteHint"));

        // 3. POST /projects/invites/{token}/accept by Bob -> 200 PENDING_APPROVAL
        MvcResult acceptRes = mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/harness/projects/invites/" + bobInviteToken + "/accept")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals("PENDING_APPROVAL", readJsonMap(acceptRes).get("status"));

        // Replaying used token -> 409 INVITE_USED + reinviteHint
        MvcResult usedRes = mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/harness/projects/invites/" + bobInviteToken + "/accept")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
                .andExpect(MockMvcResultMatchers.status().isConflict())
                .andReturn();
        Assert.assertEquals(ProjectMemberService.ERROR_INVITE_USED, readJsonMap(usedRes).get("errorCode"));
        Assert.assertNotNull(readJsonMap(usedRes).get("reinviteHint"));

        // Expired invite -> 410 INVITE_EXPIRED + reinviteHint
        Map<String, Object> expReq = new LinkedHashMap<String, Object>();
        expReq.put("role", "REVIEWER");
        expReq.put("ttlSeconds", Long.valueOf(5L));
        MvcResult expInvRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/projects/" + PROJECT + "/invites")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(expReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        String expiredToken = String.valueOf(readJsonMap(expInvRes).get("token"));
        fakeClock.addAndGet(10_000L);
        MvcResult goneRes = mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/harness/projects/invites/" + expiredToken + "/accept")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + charlieToken))
                .andExpect(MockMvcResultMatchers.status().is(410))
                .andReturn();
        Map<String, Object> goneBody = readJsonMap(goneRes);
        Assert.assertEquals(ProjectMemberService.ERROR_INVITE_EXPIRED, goneBody.get("errorCode"));
        Assert.assertNotNull(goneBody.get("reinviteHint"));

        // 4. POST /projects/{projectId}/members/{principalId}/approve -> ACTIVE
        MvcResult approveRes = mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/harness/projects/" + PROJECT + "/members/user-bob/approve")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Boolean.TRUE, readJsonMap(approveRes).get("approved"));
        Assert.assertEquals("ACTIVE", ((Map<String, Object>) readJsonMap(approveRes).get("member")).get("status"));

        // Ordinary MEMBER Bob cannot create invites (403)
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/projects/" + PROJECT + "/invites")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"MEMBER\"}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden());

        // Cross-tenant access by tenant-b admin -> 403 AUTH_CROSS_TENANT_DENIED
        MvcResult crossTenantRes = mockMvc.perform(MockMvcRequestBuilders.get(
                        "/api/harness/projects/" + PROJECT + "/members")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenantBAdminToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, TENANT))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals(HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                readJsonMap(crossTenantRes).get("errorCode"));

        // 5. POST /projects/{projectId}/members/{principalId}/role -> REVIEWER
        MvcResult roleRes = mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/harness/projects/" + PROJECT + "/members/user-bob/role")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"REVIEWER\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals("REVIEWER", ((Map<String, Object>) readJsonMap(roleRes).get("member")).get("role"));

        String bobTaskId;
        try (TenantContext.Scope ignored = TenantContext.open(TENANT)) {
            TaskRecord t = gateway.createTask(HarnessTaskSpec.builder()
                    .scopeKey(PROJECT).title("Refactor sync worker").targetNodeId("edge-bob-1").build(),
                    HarnessActor.human("user-bob"));
            bobTaskId = t.getTaskId();
            gateway.transitionTask(bobTaskId, TaskStatus.ACTIVE, null, HarnessActor.human("user-bob"));
            ExecutionRecord e = gateway.createExecution(HarnessExecutionSpec.builder()
                    .taskId(bobTaskId).scopeKey(PROJECT).targetNodeId("edge-bob-1").build(),
                    HarnessActor.human("user-bob"));
            Assert.assertNotNull(e);
        }

        String bindingUrl = "/api/harness/projects/" + PROJECT + "/devices/edge-bob-1/bind";
        String owner = "{\"ownerPrincipalId\":\"user-bob\"}";
        String alice = "{\"ownerPrincipalId\":\"user-alice\"}";
        MvcResult unbound = mockMvc.perform(claimBobDevice(nodeToken))
                .andExpect(MockMvcResultMatchers.status().isForbidden()).andReturn();
        Assert.assertEquals(ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE, readJsonMap(unbound).get("errorCode"));

        mockMvc.perform(MockMvcRequestBuilders.post(bindingUrl)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + charlieToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden());
        mockMvc.perform(MockMvcRequestBuilders.post(bindingUrl)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
                        .contentType(MediaType.APPLICATION_JSON).content(alice))
                .andExpect(MockMvcResultMatchers.status().isForbidden());
        MvcResult bindingResult = mockMvc.perform(MockMvcRequestBuilders.post(bindingUrl)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(MockMvcResultMatchers.status().isOk()).andReturn();
        Assert.assertEquals("user-bob", ((Map<?, ?>) readJsonMap(bindingResult).get("binding")).get("ownerPrincipalId"));
        MvcResult bound = mockMvc.perform(claimBobDevice(nodeToken))
                .andExpect(MockMvcResultMatchers.status().isOk()).andReturn();
        Assert.assertEquals(Boolean.TRUE, readJsonMap(bound).get("claimed"));
        Assert.assertEquals(bobTaskId, ((Map<?, ?>) readJsonMap(bound).get("execution")).get("taskId"));

        // Only a manager may transfer an existing binding, even if the new owner is the caller.
        mockMvc.perform(MockMvcRequestBuilders.post(bindingUrl)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(alice))
                .andExpect(MockMvcResultMatchers.status().isOk());
        mockMvc.perform(MockMvcRequestBuilders.post(bindingUrl)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
                        .contentType(MediaType.APPLICATION_JSON).content(owner))
                .andExpect(MockMvcResultMatchers.status().isForbidden());
        mockMvc.perform(MockMvcRequestBuilders.post(bindingUrl)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(owner))
                .andExpect(MockMvcResultMatchers.status().isOk());

        // 6. GET /projects/{projectId}/members
        MvcResult membersRes = mockMvc.perform(MockMvcRequestBuilders.get(
                        "/api/harness/projects/" + PROJECT + "/members")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> membersBody = readJsonMap(membersRes);
        Assert.assertEquals(Integer.valueOf(2), Integer.valueOf(((Number) membersBody.get("count")).intValue()));
        Assert.assertEquals(Boolean.TRUE, membersBody.get("privateSessionsIsolated"));

        // 7. GET /projects/{projectId}/binding-spec (both human Bob and his bound device succeed!)
        MvcResult specRes = mockMvc.perform(MockMvcRequestBuilders.get(
                        "/api/harness/projects/" + PROJECT + "/binding-spec")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> specBody = readJsonMap(specRes);
        Assert.assertEquals("center-w07", specBody.get("centerId"));
        Assert.assertEquals(TENANT, specBody.get("tenantId"));
        Assert.assertEquals(PROJECT, specBody.get("projectId"));
        Assert.assertEquals("sha256:studio-fp-001", specBody.get("repoFingerprint"));
        Assert.assertEquals("ACTIVE", specBody.get("memberStatus"));
        Assert.assertEquals("REVIEWER", specBody.get("memberRole"));
        Assert.assertEquals(Boolean.TRUE, specBody.get("approvalRequired"));
        Assert.assertEquals(Boolean.TRUE, specBody.get("deviceBound"));

        // POST /projects/{projectId}/members/{principalId}/revoke
        MvcResult revokeRes = mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/harness/projects/" + PROJECT + "/members/user-bob/revoke")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"left-project\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> revokeBody = readJsonMap(revokeRes);
        Assert.assertEquals(Boolean.TRUE, revokeBody.get("sessionsRevoked"));
        Assert.assertEquals(Boolean.TRUE, revokeBody.get("rbacGrantsRevoked"));
        Assert.assertEquals(Collections.singletonList("edge-bob-1"), revokeBody.get("blockedDeviceIds"));
        List<Map<String, Object>> exports = (List<Map<String, Object>>) revokeBody.get("handoffExports");
        Assert.assertEquals(1, exports.size());
        Assert.assertEquals(bobTaskId, exports.get(0).get("taskId"));

        // Bob's old Bearer token is IMMEDIATELY rejected on /auth/me (401)
        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized());

        // Bob's owned device is IMMEDIATELY blocked on POST /api/harness/edge/claim (403 MEMBER_NOT_ACTIVE)!
        MvcResult claimBlocked = mockMvc.perform(claimBobDevice(nodeToken))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals(ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE,
                readJsonMap(claimBlocked).get("errorCode"));

        // Trying to approve revoked Bob directly -> 409 MEMBER_REVOKED_REINVITE_REQUIRED
        MvcResult resurrectRes = mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/harness/projects/" + PROJECT + "/members/user-bob/approve")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(MockMvcResultMatchers.status().isConflict())
                .andReturn();
        Assert.assertEquals(ProjectMemberService.ERROR_MEMBER_REVOKED_REINVITE_REQUIRED,
                readJsonMap(resurrectRes).get("errorCode"));
    }

    @Test
    public void projectLeadPrivilegeEscalationAndAlreadyActiveInviteHttpGuards() throws Exception {
        // Seed Charlie as active PROJECT_LEAD and persist genuine TENANT_ADMIN for Alice.
        rbac.grantRole(TENANT, "user-alice", TenantRole.TENANT_ADMIN, "ops", "bootstrap");
        memberService.seedActiveMember(TENANT, PROJECT, "user-charlie", "Charlie", "charlie@example.com",
                ProjectMemberRole.PROJECT_LEAD, "user-alice");

        // F1 over HTTP: PROJECT_LEAD cannot invite ADMIN (403 AUTH_FORBIDDEN)
        MvcResult leadInviteAdmin = mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/harness/projects/" + PROJECT + "/invites")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + charlieToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"ADMIN\",\"targetPrincipalId\":\"user-bob\"}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals(HarnessAuthorizationException.ERROR_FORBIDDEN,
                readJsonMap(leadInviteAdmin).get("errorCode"));

        // F1 over HTTP: PROJECT_LEAD cannot self-promote to ADMIN (403 AUTH_FORBIDDEN)
        MvcResult leadSelfPromote = mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/harness/projects/" + PROJECT + "/members/user-charlie/role")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + charlieToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"ADMIN\"}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals(HarnessAuthorizationException.ERROR_FORBIDDEN,
                readJsonMap(leadSelfPromote).get("errorCode"));

        // F1 over HTTP: PROJECT_LEAD cannot demote or revoke ADMIN/TENANT_ADMIN Alice (403 AUTH_FORBIDDEN)
        MvcResult leadDemoteAdmin = mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/harness/projects/" + PROJECT + "/members/user-alice/role")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + charlieToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"MEMBER\"}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals(HarnessAuthorizationException.ERROR_FORBIDDEN,
                readJsonMap(leadDemoteAdmin).get("errorCode"));

        MvcResult leadRevokeAdmin = mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/harness/projects/" + PROJECT + "/members/user-alice/revoke")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + charlieToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"takeover\"}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals(HarnessAuthorizationException.ERROR_FORBIDDEN,
                readJsonMap(leadRevokeAdmin).get("errorCode"));

        // F4 over HTTP: Already-ACTIVE Charlie accepting an open MEMBER invite -> 409 MEMBER_ALREADY_ACTIVE, invite stays usable!
        MvcResult openInvRes = mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/harness/projects/" + PROJECT + "/invites")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"MEMBER\",\"requiresApproval\":true,\"ttlSeconds\":300}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        String openToken = String.valueOf(readJsonMap(openInvRes).get("token"));

        MvcResult activeAcceptRes = mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/harness/projects/invites/" + openToken + "/accept")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + charlieToken))
                .andExpect(MockMvcResultMatchers.status().isConflict())
                .andReturn();
        Assert.assertEquals(ProjectMemberService.ERROR_MEMBER_ALREADY_ACTIVE,
                readJsonMap(activeAcceptRes).get("errorCode"));

        // Unconsumed open invite can still be accepted by newcomer Bob!
        mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/harness/projects/invites/" + openToken + "/accept")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
                .andExpect(MockMvcResultMatchers.status().isOk());
    }

    @Test
    public void autoConfigurationWiresJdbcProjectMemberStoreServiceAndController() {
        final JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:w07_autoconf_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        AiHarnessAutoConfiguration.class,
                        AiHarnessWebAutoConfiguration.class))
                .withBean(DataSource.class, () -> ds)
                .withPropertyValues(
                        "ai4j.harness.mode=center",
                        "ai4j.harness.multi-tenant=true",
                        "ai4j.harness.web.enabled=true")
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertTrue(context.getBean(ProjectMemberStore.class) instanceof JdbcProjectMemberStore);
                    Assert.assertNotNull(context.getBean(ProjectMemberService.class));
                    Assert.assertNotNull(context.getBean(HarnessProjectMemberController.class));
                    JdbcRbacAuthorizer unwrapped = KernelGovernanceGuard.unwrap(
                            context.getBean(HarnessAuthorizer.class), JdbcRbacAuthorizer.class);
                    Assert.assertNotNull(unwrapped);
                    Assert.assertSame(context.getBean(ProjectMemberStore.class), unwrapped.getProjectMemberStore());
                });
    }

    private static Map<String, Object> readJsonMap(MvcResult result) throws Exception {
        String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return HarnessJson.parseMap(raw);
    }

    private static final class TestIdentityProvider implements IdentityProvider {

        private final Map<String, AuthPrincipal> tokens = new ConcurrentHashMap<String, AuthPrincipal>();
        private final Set<String> revoked = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

        String issue(String tenantId, String principalId, String displayName, Set<TenantRole> roles) {
            String tok = "btok_" + UUID.randomUUID().toString().replace("-", "");
            tokens.put(tok, AuthPrincipal.builder()
                    .principalId(principalId)
                    .tenantId(tenantId)
                    .displayName(displayName)
                    .roles(roles)
                    .build());
            return tok;
        }

        @Override
        public String providerId() {
            return "test-idp";
        }

        @Override
        public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder().providerId("test-idp").build();
        }

        @Override
        public AuthSession authenticate(AuthCredentials credentials) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AuthPrincipal verifyToken(String token) {
            if (revoked.contains(token)) {
                throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_TOKEN_REVOKED,
                        "session revoked");
            }
            AuthPrincipal p = tokens.get(token);
            if (p == null) {
                throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                        "invalid token");
            }
            return p;
        }

        @Override
        public void revokeToken(String token) {
            if (token != null) {
                tokens.remove(token);
                revoked.add(token);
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
            for (String key : keys) {
                tokens.remove(key);
                revoked.add(key);
            }
        }
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder claimBobDevice(String nodeToken) {
        return MockMvcRequestBuilders.post("/api/harness/edge/claim")
                .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-bob-1")
                .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, TENANT)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeId\":\"edge-bob-1\",\"workerId\":\"edge-worker:edge-bob-1\",\"scopeKey\":\""
                        + PROJECT + "\",\"leaseDurationMillis\":60000}");
    }
}
