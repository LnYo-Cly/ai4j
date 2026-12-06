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
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.dispatch.HarnessDispatchService;
import io.github.lnyocly.ai4j.harness.dispatch.IdentityPackageService;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinRequest;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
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
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * Full-endpoint MockMvc &amp; AutoConfiguration test for {@link HarnessCenterDispatchController},
 * {@link AiHarnessDispatchWebAutoConfiguration}, and {@code submitTask(..., autoDispatchReview=true)}.
 * Zero {@code javax.servlet}/{@code jakarta.servlet} imports for Boot 2 / -Psb3 / -Psb4 portability.
 */
public class HarnessCenterDispatchControllerMockMvcTest {

    private DataSource dataSource;
    private JdbcHarnessStore store;
    private HarnessCommandGateway gateway;
    private FleetCenterService fleetCenter;
    private HarnessAuthorizer authorizer;
    private JdbcNodeOnboardingStore onboardingStore;
    private HarnessCenterSseHub sseHub;
    private AiHarnessProperties properties;
    private TestIdentityProvider identityProvider;
    private List<String> publishedWakes;
    private List<String> publishedSseEvents;
    private MockMvc mockMvc;

    private String adminAToken;
    private String observerAToken;
    private String adminBToken;

    @Before
    public void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:harness_dispatch_ctrl_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        this.dataSource = ds;

        this.properties = new AiHarnessProperties();
        this.properties.setMode("center");
        this.properties.setHarnessId("dispatch-ctrl-it");
        this.properties.setMultiTenant(true);
        this.properties.setMinEdgeProtocolVersion(1);
        this.properties.getWeb().setEnabled(true);
        this.properties.getWeb().setBasePath("/api/harness");

        this.store = JdbcHarnessStore.builder()
                .dataSource(dataSource)
                .harnessId("dispatch-ctrl-it")
                .requireTenantContext(true)
                .autoInitializeSchema(true)
                .build();
        this.gateway = new HarnessCommandGateway(store, HarnessContract.builder().build(),
                HarnessActor.agent("harness-center"));
        this.fleetCenter = new FleetCenterService(gateway);
        this.authorizer = KernelGovernanceGuard.wrap(
                new JdbcRbacAuthorizer(dataSource, HarnessSqlDialect.detect(dataSource), true, true));
        this.onboardingStore = new JdbcNodeOnboardingStore(
                dataSource, HarnessSqlDialect.detect(dataSource), "dispatch-ctrl-it", authorizer);
        this.sseHub = new HarnessCenterSseHub(0L);
        this.publishedSseEvents = new CopyOnWriteArrayList<String>();
        this.sseHub.subscribe("tenant-a", Collections.<HarnessEventRecord>emptyList(),
                new BiConsumer<String, Map<String, Object>>() {
                    @Override
                    public void accept(String eventName, Map<String, Object> frame) {
                        publishedSseEvents.add("tenant-a:" + eventName);
                    }
                });
        this.sseHub.subscribe("tenant-b", Collections.<HarnessEventRecord>emptyList(),
                new BiConsumer<String, Map<String, Object>>() {
                    @Override
                    public void accept(String eventName, Map<String, Object> frame) {
                        publishedSseEvents.add("tenant-b:" + eventName);
                    }
                });
        this.publishedWakes = new CopyOnWriteArrayList<String>();
        this.identityProvider = new TestIdentityProvider();
        identityProvider.registerUser("tenant-a", "alice", "pass-a", "user-alice",
                Collections.singleton(TenantRole.TENANT_ADMIN));
        identityProvider.registerUser("tenant-a", "eve", "pass-e", "user-eve",
                Collections.singleton(TenantRole.OBSERVER));
        identityProvider.registerUser("tenant-b", "carol", "pass-c", "user-carol",
                Collections.singleton(TenantRole.TENANT_ADMIN));

        HarnessTenantWakePublisher wakePublisher = new HarnessTenantWakePublisher() {
            @Override
            public void publishWake(String tenantId,
                                    String executionId,
                                    String scopeKey,
                                    String targetNodeId,
                                    String eventType) {
                publishedWakes.add(tenantId + ":" + executionId + ":" + eventType);
            }
        };

        HarnessCenterController coreController = new HarnessCenterController(
                gateway, fleetCenter, properties, sseHub, onboardingStore, authorizer,
                Collections.<IdentityProvider>singletonList(identityProvider),
                Collections.<io.github.lnyocly.ai4j.harness.auth.DirectoryResolver>emptyList(),
                null, wakePublisher);
        IdentityPackageService packageService = new IdentityPackageService(gateway);
        HarnessDispatchService dispatchService = new HarnessDispatchService(gateway, packageService);
        HarnessCenterDispatchController dispatchController = new HarnessCenterDispatchController(
                gateway, fleetCenter, properties, sseHub, onboardingStore, authorizer,
                Collections.<IdentityProvider>singletonList(identityProvider),
                Collections.<io.github.lnyocly.ai4j.harness.auth.DirectoryResolver>emptyList(),
                null, wakePublisher, packageService, dispatchService);

        this.mockMvc = MockMvcBuilders.standaloneSetup(coreController, dispatchController)
                .addPlaceholderValue("ai4j.harness.web.base-path", "/api/harness")
                .build();

        this.adminAToken = identityProvider.authenticate(AuthCredentials.builder()
                .type(AuthCredentials.Type.PASSWORD).tenantId("tenant-a")
                .username("alice").password("pass-a").build()).getAccessToken();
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
        Assert.assertNull(AuthContext.currentPrincipal());
        Assert.assertNull(TenantContext.currentTenantId());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testPackagesEndpointsRbacZeroCredentialAndIdempotencyReplay() throws Exception {
        // 1. Validate agent package (200)
        Map<String, Object> coderManifest = new LinkedHashMap<String, Object>();
        coderManifest.put("schema", "agent-package/v1");
        coderManifest.put("name", "java-coder");
        coderManifest.put("displayName", "Java Coder");
        coderManifest.put("role", "coder");
        coderManifest.put("model", "gpt-5.4");
        coderManifest.put("requiredTags", Arrays.asList("jdk8", "maven"));
        coderManifest.put("reviewEligible", Boolean.FALSE);

        MvcResult valRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/packages/agents/validate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(coderManifest)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Boolean.TRUE, readJsonMap(valRes).get("valid"));

        // 2. Zero-Credential guard rejects API key in install payload (400)
        Map<String, Object> leaky = new LinkedHashMap<String, Object>(coderManifest);
        leaky.put("systemPrompt", "Call OpenAI with sk-live-secret9876543210");
        MvcResult leakRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/packages/agents/install")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-leak")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(leaky)))
                .andExpect(MockMvcResultMatchers.status().isBadRequest())
                .andReturn();
        Assert.assertEquals("ZERO_CREDENTIAL_VIOLATION", readJsonMap(leakRes).get("errorCode"));

        // 3. OBSERVER cannot install packages (403)
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/packages/agents/install")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + observerAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-obs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(coderManifest)))
                .andExpect(MockMvcResultMatchers.status().isForbidden());

        // 4. Install agent package + Idempotency-Key replay
        MvcResult install1 = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/packages/agents/install")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-coder-v1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(coderManifest)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> install1Body = readJsonMap(install1);
        Assert.assertEquals(Boolean.FALSE, install1Body.get("idempotentReplay"));
        Assert.assertTrue(publishedSseEvents.contains("tenant-a:package.installed"));

        MvcResult replay = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/packages/agents/install")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-coder-v1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(coderManifest)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Boolean.TRUE, readJsonMap(replay).get("idempotentReplay"));

        // 5. GET list & detail + 404 for unknown package
        MvcResult agentListRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/packages/agents")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + observerAToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(1, ((Number) readJsonMap(agentListRes).get("count")).intValue());

        MvcResult agentDetailRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/packages/agents/java-coder")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals("java-coder@v1", ((Map<String, Object>) readJsonMap(agentDetailRes).get("active")).get("blueprintId"));

        MvcResult agentMissingRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/packages/agents/does-not-exist")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken))
                .andExpect(MockMvcResultMatchers.status().isNotFound())
                .andReturn();
        Assert.assertEquals("AGENT_PACKAGE_NOT_FOUND", readJsonMap(agentMissingRes).get("errorCode"));

        // 6. Install reviewer agent + squad package
        Map<String, Object> revManifest = new LinkedHashMap<String, Object>();
        revManifest.put("name", "independent-rev");
        revManifest.put("role", "reviewer");
        revManifest.put("reviewEligible", Boolean.TRUE);
        revManifest.put("requiredTags", Collections.singletonList("review"));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/packages/agents/install")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-rev-v1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(revManifest)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        Map<String, Object> squadManifest = new LinkedHashMap<String, Object>();
        squadManifest.put("schema", "squad-package/v1");
        squadManifest.put("name", "delivery-squad");
        squadManifest.put("leaderAgentId", "java-coder");
        squadManifest.put("memberAgentIds", Collections.singletonList("independent-rev"));
        squadManifest.put("requiredTags", Collections.singletonList("jdk8"));
        squadManifest.put("defaultLeaderTurnBudget", Integer.valueOf(6));
        squadManifest.put("reviewPolicy", "independent");

        MvcResult squadValRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/packages/squads/validate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(squadManifest)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Boolean.TRUE, readJsonMap(squadValRes).get("valid"));

        MvcResult squadInstRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/packages/squads/install")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-squad-v1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(squadManifest)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals("delivery-squad@v1", ((Map<String, Object>) readJsonMap(squadInstRes).get("package")).get("squadPackageId"));

        MvcResult squadListRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/packages/squads")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(1, ((Number) readJsonMap(squadListRes).get("count")).intValue());

        MvcResult squadDetailRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/packages/squads/delivery-squad")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals("java-coder", ((Map<String, Object>) readJsonMap(squadDetailRes).get("active")).get("leaderAgentId"));

        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/packages/squads/unknown-squad")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken))
                .andExpect(MockMvcResultMatchers.status().isNotFound());

        // Cross-tenant isolation: tenant-b sees 0 packages and gets 403 when trying to pass tenant-a header
        MvcResult tenantBSquads = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/packages/squads")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminBToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(0, ((Number) readJsonMap(tenantBSquads).get("count")).intValue());

        MvcResult crossTenantRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/packages/squads")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminBToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a"))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals("AUTH_CROSS_TENANT_DENIED", readJsonMap(crossTenantRes).get("errorCode"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testDispatchAutoReviewOnSubmitAndRecoverEndpoints() throws Exception {
        // Seed nodes & packages in tenant-a
        try (TenantContext.Scope ignored = TenantContext.open("tenant-a")) {
            fleetCenter.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("node-impl")
                    .tags(Arrays.asList("jdk8", "review"))
                    .maxConcurrentExecutions(4)
                    .build());
            fleetCenter.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("node-rev")
                    .tags(Arrays.asList("jdk8", "review"))
                    .maxConcurrentExecutions(4)
                    .build());
        }

        // Install reviewer agent package
        Map<String, Object> revPkg = new LinkedHashMap<String, Object>();
        revPkg.put("name", "auto-reviewer");
        revPkg.put("role", "reviewer");
        revPkg.put("reviewEligible", Boolean.TRUE);
        revPkg.put("requiredTags", Collections.singletonList("review"));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/packages/agents/install")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-auto-rev")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(revPkg)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        // 1. GET /dispatch/candidates
        MvcResult candRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/dispatch/candidates")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .param("requiredTags", "jdk8,review"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(2, ((Number) readJsonMap(candRes).get("eligibleCount")).intValue());

        // 2. Create task & POST /dispatch (409 on missing tag with requireEligibleNode=true, 200 on valid)
        Map<String, Object> createTask = new LinkedHashMap<String, Object>();
        createTask.put("taskId", "task-m2-e2e");
        createTask.put("title", "M2 Controller E2E");
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-task-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(createTask)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        Map<String, Object> badDispatch = new LinkedHashMap<String, Object>();
        badDispatch.put("taskId", "task-m2-e2e");
        badDispatch.put("requiredTags", Collections.singletonList("nonexistent-gpu"));
        badDispatch.put("requireEligibleNode", Boolean.TRUE);
        MvcResult badDispRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/dispatch")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-bad-dispatch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(badDispatch)))
                .andExpect(MockMvcResultMatchers.status().isConflict())
                .andReturn();
        Assert.assertEquals("NO_ELIGIBLE_NODE", readJsonMap(badDispRes).get("errorCode"));

        Map<String, Object> goodDispatch = new LinkedHashMap<String, Object>();
        goodDispatch.put("taskId", "task-m2-e2e");
        goodDispatch.put("targetNodeId", "node-impl");
        goodDispatch.put("requiredTags", Collections.singletonList("jdk8"));
        goodDispatch.put("requireEligibleNode", Boolean.TRUE);
        MvcResult dispRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/dispatch")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-good-dispatch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(goodDispatch)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> dispExec = (Map<String, Object>) readJsonMap(dispRes).get("execution");
        String implExecId = String.valueOf(dispExec.get("executionId"));
        Assert.assertTrue(publishedWakes.contains("tenant-a:" + implExecId + ":execution.dispatched"));
        Assert.assertTrue(publishedSseEvents.contains("tenant-a:execution.dispatched"));

        // 3. Claim & finish implementation execution on node-impl
        Map<String, Object> claimReq = new LinkedHashMap<String, Object>();
        claimReq.put("nodeId", "node-impl");
        claimReq.put("workerId", "edge-worker:node-impl");
        claimReq.put("workerTags", Arrays.asList("jdk8", "review"));
        MvcResult claimRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/claim")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(claimReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> claimedImpl = (Map<String, Object>) readJsonMap(claimRes).get("execution");

        Map<String, Object> outcomeReq = new LinkedHashMap<String, Object>();
        outcomeReq.put("executionId", claimedImpl.get("executionId"));
        outcomeReq.put("leaseId", claimedImpl.get("leaseId"));
        outcomeReq.put("fencingToken", claimedImpl.get("fencingToken"));
        outcomeReq.put("status", "SUCCEEDED");
        outcomeReq.put("outputText", "Implemented cleanly");
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/outcome")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-impl-outcome")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(outcomeReq)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        // 4. Submit task with autoDispatchReview=true -> automatically creates REVIEW execution!
        Map<String, Object> submitReq = new LinkedHashMap<String, Object>();
        submitReq.put("executionId", implExecId);
        submitReq.put("completionClaim", "M2 done");
        submitReq.put("autoDispatchReview", Boolean.TRUE);
        submitReq.put("strictNodeIsolation", Boolean.TRUE);
        MvcResult subRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/task-m2-e2e/submit")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-submit-auto")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(submitReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> subBody = readJsonMap(subRes);
        Map<String, Object> reviewDispatch = (Map<String, Object>) subBody.get("reviewDispatch");
        Assert.assertNotNull(reviewDispatch);
        Map<String, Object> reviewExec = (Map<String, Object>) reviewDispatch.get("execution");
        String reviewExecId = String.valueOf(reviewExec.get("executionId"));
        Assert.assertEquals("REVIEW", reviewExec.get("executionKind"));
        Assert.assertEquals("auto-reviewer", reviewDispatch.get("reviewerAgentId"));
        Assert.assertTrue(publishedWakes.contains("tenant-a:" + reviewExecId + ":review.dispatched"));
        Assert.assertTrue(publishedSseEvents.contains("tenant-a:review.dispatched"));

        // 5. Explicit POST /tasks/{taskId}/dispatch-review is idempotent (alreadyDispatched=true)
        Map<String, Object> revDispReq = new LinkedHashMap<String, Object>();
        revDispReq.put("strictNodeIsolation", Boolean.TRUE);
        MvcResult revRepeatRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/task-m2-e2e/dispatch-review")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-rev-repeat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(revDispReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> revRepeatBody = readJsonMap(revRepeatRes);
        Assert.assertEquals(Boolean.TRUE, revRepeatBody.get("alreadyDispatched"));
        Assert.assertEquals(reviewExecId, ((Map<String, Object>) revRepeatBody.get("execution")).get("executionId"));

        // Self-review targetNodeId == node-impl with strictNodeIsolation=true -> 409 SELF_REVIEW_FORBIDDEN
        Map<String, Object> selfRevReq = new LinkedHashMap<String, Object>();
        selfRevReq.put("targetNodeId", "node-impl");
        selfRevReq.put("strictNodeIsolation", Boolean.TRUE);
        MvcResult selfRevRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/task-m2-e2e/dispatch-review")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-self-rev")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(selfRevReq)))
                .andExpect(MockMvcResultMatchers.status().isConflict())
                .andReturn();
        Assert.assertEquals("SELF_REVIEW_FORBIDDEN", readJsonMap(selfRevRes).get("errorCode"));

        // 6. Claim review execution on node-rev via direct gateway (different actor), then recover via REST
        io.github.lnyocly.ai4j.harness.ExecutionRecord claimedRev;
        try (TenantContext.Scope ignored = TenantContext.open("tenant-a")) {
            claimedRev = gateway.claimNextExecution(io.github.lnyocly.ai4j.harness.LeaseClaimRequest.builder()
                    .workerId("edge-worker:node-rev")
                    .nodeId("node-rev")
                    .actorId("agent:auto-reviewer")
                    .workerTags(Arrays.asList("jdk8", "review"))
                    .leaseDurationMillis(60_000L)
                    .build());
        }
        Assert.assertNotNull(claimedRev);
        Assert.assertEquals(reviewExecId, claimedRev.getExecutionId());

        // Without force=true -> 409 EXECUTION_LEASE_STILL_ACTIVE
        MvcResult recActiveRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/executions/" + reviewExecId + "/recover")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-rec-active")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"REQUEUE\",\"force\":false}"))
                .andExpect(MockMvcResultMatchers.status().isConflict())
                .andReturn();
        Assert.assertEquals("EXECUTION_LEASE_STILL_ACTIVE", readJsonMap(recActiveRes).get("errorCode"));

        // OBSERVER -> 403
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/executions/" + reviewExecId + "/recover")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + observerAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-rec-obs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"REQUEUE\",\"force\":true}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden());

        // Unknown execution -> 404
        MvcResult recMissingRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/executions/exe-missing/recover")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-rec-404")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"REQUEUE\",\"force\":true}"))
                .andExpect(MockMvcResultMatchers.status().isNotFound())
                .andReturn();
        Assert.assertEquals("EXECUTION_NOT_FOUND", readJsonMap(recMissingRes).get("errorCode"));

        // Revoke node-rev and run POST /dispatch/recover -> recovers atomically & publishes wake + SSE
        try (TenantContext.Scope ignored = TenantContext.open("tenant-a")) {
            fleetCenter.revokeNode("node-rev", "crash", HarnessActor.human("user-alice"));
        }
        MvcResult scanRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/dispatch/recover")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-rec-scan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"REQUEUE\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> scanBody = readJsonMap(scanRes);
        Assert.assertEquals(1, ((Number) scanBody.get("recoveredCount")).intValue());
        Assert.assertEquals(1, ((Number) scanBody.get("requeuedCount")).intValue());
        Assert.assertTrue(publishedWakes.contains("tenant-a:" + reviewExecId + ":dispatch.recovered"));
        Assert.assertTrue(publishedSseEvents.contains("tenant-a:dispatch.recovered"));

        // Late outcome from fenced old worker via /edge/outcome -> 409 EPOCH_FENCED
        Map<String, Object> lateOutcome = new LinkedHashMap<String, Object>();
        lateOutcome.put("executionId", claimedRev.getExecutionId());
        lateOutcome.put("leaseId", claimedRev.getLeaseId());
        lateOutcome.put("fencingToken", Long.valueOf(claimedRev.getFencingToken()));
        lateOutcome.put("status", "SUCCEEDED");
        lateOutcome.put("outputText", "Late review");
        MvcResult lateRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/outcome")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-late-rev")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(lateOutcome)))
                .andExpect(MockMvcResultMatchers.status().isConflict())
                .andReturn();
        Assert.assertEquals(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED, readJsonMap(lateRes).get("errorCode"));
    }

    @Test
    public void testAutoConfigurationRegistersDispatchBeansOnlyWhenWebEnabled() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        AiHarnessAutoConfiguration.class,
                        AiHarnessWebAutoConfiguration.class,
                        AiHarnessDispatchWebAutoConfiguration.class));

        runner.withPropertyValues("ai4j.harness.enabled=true", "ai4j.harness.web.enabled=false")
                .run(ctx -> {
                    Assert.assertTrue(ctx.getBeansOfType(HarnessCenterDispatchController.class).isEmpty());
                    Assert.assertTrue(ctx.getBeansOfType(HarnessDispatchService.class).isEmpty());
                });

        runner.withPropertyValues("ai4j.harness.enabled=true", "ai4j.harness.web.enabled=true")
                .run(ctx -> {
                    Assert.assertEquals(1, ctx.getBeansOfType(IdentityPackageService.class).size());
                    Assert.assertEquals(1, ctx.getBeansOfType(HarnessDispatchService.class).size());
                    Assert.assertEquals(1, ctx.getBeansOfType(HarnessCenterDispatchController.class).size());
                });
    }

    private static Map<String, Object> readJsonMap(MvcResult result) throws Exception {
        String text = new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        return HarnessJson.parseMap(text);
    }

    private static final class TestIdentityProvider implements IdentityProvider {

        private final Map<String, UserRecord> users = new ConcurrentHashMap<String, UserRecord>();
        private final Map<String, AuthPrincipal> tokens = new ConcurrentHashMap<String, AuthPrincipal>();

        void registerUser(String tenantId, String username, String password, String principalId, Set<TenantRole> roles) {
            users.put(tenantId + ":" + username, new UserRecord(tenantId, username, password, principalId, roles));
        }

        @Override
        public String providerId() {
            return "test-dispatch";
        }

        @Override
        public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder()
                    .providerId(providerId())
                    .displayName("Test Local")
                    .build();
        }

        @Override
        public AuthSession authenticate(AuthCredentials credentials) {
            UserRecord user = users.get(credentials.getTenantId() + ":" + credentials.getUsername());
            if (user == null || !user.password.equals(credentials.getPassword())) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS, "invalid credentials");
            }
            String token = "tok-" + UUID.randomUUID().toString();
            AuthPrincipal principal = AuthPrincipal.builder()
                    .tenantId(user.tenantId)
                    .principalId(user.principalId)
                    .displayName(user.username)
                    .authProvider(providerId())
                    .roles(user.roles)
                    .build();
            tokens.put(token, principal);
            return AuthSession.builder().accessToken(token).principal(principal).build();
        }

        @Override
        public AuthPrincipal verifyToken(String token) {
            return tokens.get(token);
        }

        @Override
        public void revokeToken(String token) {
            tokens.remove(token);
        }

        @Override
        public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
            // No-op in test provider.
        }

        private static final class UserRecord {
            final String tenantId;
            final String username;
            final String password;
            final String principalId;
            final Set<TenantRole> roles;

            UserRecord(String tenantId, String username, String password, String principalId, Set<TenantRole> roles) {
                this.tenantId = tenantId;
                this.username = username;
                this.password = password;
                this.principalId = principalId;
                this.roles = roles;
            }
        }
    }
}
