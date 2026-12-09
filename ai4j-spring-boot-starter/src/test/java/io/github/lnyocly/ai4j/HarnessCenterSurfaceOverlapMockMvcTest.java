package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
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
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.dispatch.HarnessDispatchService;
import io.github.lnyocly.ai4j.harness.dispatch.IdentityPackageService;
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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Verifies RFC #4998 built-in Center Hub REST endpoints: agenda overlaps, pre-create preview,
 * create-task advisory receipt, task overlaps + collision XML, DEPENDS_ON relation clearing,
 * and dispatch collision context propagation.
 */
public class HarnessCenterSurfaceOverlapMockMvcTest {

    private HarnessCommandGateway gateway;
    private HarnessCenterSseHub sseHub;
    private MockMvc mockMvc;
    private String adminToken;

    @Before
    public void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:harness_overlap_ctrl_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        AiHarnessProperties properties = new AiHarnessProperties();
        properties.setMode("center");
        properties.setHarnessId("center-overlap-it");
        properties.setMultiTenant(true);
        properties.getWeb().setEnabled(true);
        properties.getWeb().setBasePath("/api/harness");

        JdbcHarnessStore store = JdbcHarnessStore.builder()
                .dataSource(ds)
                .harnessId("center-overlap-it")
                .requireTenantContext(true)
                .autoInitializeSchema(true)
                .build();
        this.gateway = new HarnessCommandGateway(store, HarnessContract.builder().build(),
                HarnessActor.agent("harness-center"));
        FleetCenterService fleetCenter = new FleetCenterService(gateway);
        HarnessAuthorizer authorizer = KernelGovernanceGuard.wrap(
                new JdbcRbacAuthorizer(ds, HarnessSqlDialect.detect(ds), true, true));
        JdbcNodeOnboardingStore onboardingStore = new JdbcNodeOnboardingStore(
                ds, HarnessSqlDialect.detect(ds), "center-overlap-it", authorizer);
        this.sseHub = new HarnessCenterSseHub(0L);
        SimpleIdentityProvider idp = new SimpleIdentityProvider();
        idp.register("tenant-a", "alice", "pass", "user-alice", Collections.singleton(TenantRole.TENANT_ADMIN));

        HarnessCenterController coreController = new HarnessCenterController(
                gateway, fleetCenter, properties, sseHub, onboardingStore, authorizer,
                Collections.<IdentityProvider>singletonList(idp), Collections.<DirectoryResolver>emptyList(), null, null);
        IdentityPackageService pkgService = new IdentityPackageService(gateway);
        HarnessDispatchService dispatchService = new HarnessDispatchService(gateway, pkgService);
        HarnessCenterDispatchController dispatchController = new HarnessCenterDispatchController(
                gateway, fleetCenter, properties, sseHub, onboardingStore, authorizer,
                Collections.<IdentityProvider>singletonList(idp), Collections.<DirectoryResolver>emptyList(),
                null, null, pkgService, dispatchService);

        this.mockMvc = MockMvcBuilders.standaloneSetup(coreController, dispatchController)
                .addPlaceholderValue("ai4j.harness.web.base-path", "/api/harness")
                .build();
        this.adminToken = idp.authenticate(AuthCredentials.builder()
                .type(AuthCredentials.Type.PASSWORD).tenantId("tenant-a")
                .username("alice").password("pass").build()).getAccessToken();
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
    public void endToEndCenterOverlapPreviewReceiptAgendaDispatchAndDependsOnClearing() throws Exception {
        // 1. Create Task A and dispatch/claim it on edge-1
        Map<String, Object> taskABody = new LinkedHashMap<String, Object>();
        taskABody.put("taskId", "task_ov_a");
        taskABody.put("scopeKey", "payment-core");
        taskABody.put("title", "Fix retry idempotency race");
        taskABody.put("goal", "Guard payment callback duplicate debit");
        taskABody.put("plan", "## Execution Surface\n- payment/src/main/java/RetryIdempotencyGuard.java\n");
        taskABody.put("targetNodeId", "edge-1");
        postJson("/api/harness/tasks", "idem-a", taskABody);

        Map<String, Object> dispatchA = new LinkedHashMap<String, Object>();
        dispatchA.put("taskId", "task_ov_a");
        dispatchA.put("scopeKey", "payment-core");
        dispatchA.put("targetNodeId", "edge-1");
        postJson("/api/harness/dispatch", "idem-disp-a", dispatchA);

        // 2. Pre-create preview detects Task A before Task B even exists
        Map<String, Object> previewReq = new LinkedHashMap<String, Object>();
        previewReq.put("scopeKey", "payment-core");
        previewReq.put("title", "Add retry guard metrics");
        previewReq.put("plan", "## Execution Surface\n- payment/src/main/java/RetryIdempotencyGuard.java\n");
        Map<String, Object> previewRes = postJson("/api/harness/overlaps/preview", null, previewReq);
        List<Map<String, Object>> previewHits = (List<Map<String, Object>>) previewRes.get("overlaps");
        Assert.assertEquals(1, previewHits.size());
        Assert.assertEquals("task_ov_a", previewHits.get(0).get("targetTaskId"));
        Assert.assertEquals("high", previewHits.get(0).get("confidence"));

        // 3. Create Task B returns advisory overlappingTasks without blocking
        Map<String, Object> taskBBody = new LinkedHashMap<String, Object>();
        taskBBody.put("taskId", "task_ov_b");
        taskBBody.put("scopeKey", "payment-core");
        taskBBody.put("title", "Add retry guard metrics");
        taskBBody.put("plan", "## Execution Surface\n- payment/src/main/java/RetryIdempotencyGuard.java\n");
        taskBBody.put("targetNodeId", "edge-2");
        Map<String, Object> createBRes = postJson("/api/harness/tasks", "idem-b", taskBBody);
        List<Map<String, Object>> receiptHits = (List<Map<String, Object>>) createBRes.get("overlappingTasks");
        Assert.assertEquals(1, receiptHits.size());
        Assert.assertEquals("task_ov_a", receiptHits.get(0).get("targetTaskId"));

        // 4. Dispatch Task B returns <collision> XML inside dispatch payload
        Map<String, Object> dispatchB = new LinkedHashMap<String, Object>();
        dispatchB.put("taskId", "task_ov_b");
        dispatchB.put("scopeKey", "payment-core");
        dispatchB.put("targetNodeId", "edge-2");
        Map<String, Object> dispBRes = postJson("/api/harness/dispatch", "idem-disp-b", dispatchB);
        Map<String, Object> dispatchObj = (Map<String, Object>) dispBRes.get("dispatch");
        String collisionXml = String.valueOf(dispatchObj.get("collisionContextXml"));
        Assert.assertTrue("dispatch must carry collision XML", collisionXml.contains("task/task_ov_a"));

        // 5. GET /agenda surfaces overlap WITHOUT inflating awaitingRuling
        Map<String, Object> agenda = getJson("/api/harness/agenda?scope=payment-core");
        List<Map<String, Object>> awaiting = (List<Map<String, Object>>) agenda.get("awaitingRuling");
        List<Map<String, Object>> agendaOverlaps = (List<Map<String, Object>>) agenda.get("surfaceOverlaps");
        Assert.assertTrue("surface overlaps must not inflate awaitingRuling", awaiting == null || awaiting.isEmpty());
        Assert.assertEquals(1, agendaOverlaps.size());

        // 6. GET /tasks/task_ov_b/overlaps returns collision XML for detail drawer
        Map<String, Object> detail = getJson("/api/harness/tasks/task_ov_b/overlaps");
        Assert.assertTrue(String.valueOf(detail.get("collisionContextXml")).contains("RetryIdempotencyGuard.java"));

        // 7. POST /relations (DEPENDS_ON) clears the overlap pair from agenda immediately
        Map<String, Object> relBody = new LinkedHashMap<String, Object>();
        relBody.put("type", "DEPENDS_ON");
        relBody.put("fromId", "task_ov_b");
        relBody.put("toId", "task_ov_a");
        relBody.put("scopeKey", "payment-core");
        postJson("/api/harness/relations", "idem-rel-1", relBody);

        Map<String, Object> afterAgenda = getJson("/api/harness/agenda?scope=payment-core");
        List<Map<String, Object>> afterOverlaps = (List<Map<String, Object>>) afterAgenda.get("surfaceOverlaps");
        Assert.assertTrue("DEPENDS_ON must clear the overlap pair", afterOverlaps == null || afterOverlaps.isEmpty());
    }

    private Map<String, Object> postJson(String uri, String idemKey, Map<String, Object> body) throws Exception {
        org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req =
                MockMvcRequestBuilders.post(uri)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(body));
        if (idemKey != null) {
            req.header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, idemKey);
        }
        MvcResult res = mockMvc.perform(req).andExpect(MockMvcResultMatchers.status().is2xxSuccessful()).andReturn();
        return HarnessJson.parseMap(new String(res.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8));
    }

    private Map<String, Object> getJson(String uri) throws Exception {
        MvcResult res = mockMvc.perform(MockMvcRequestBuilders.get(uri)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a"))
                .andExpect(MockMvcResultMatchers.status().is2xxSuccessful())
                .andReturn();
        return HarnessJson.parseMap(new String(res.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8));
    }

    private static final class SimpleIdentityProvider implements IdentityProvider {
        private final Map<String, AuthPrincipal> users = new ConcurrentHashMap<String, AuthPrincipal>();
        private final Map<String, AuthPrincipal> tokens = new ConcurrentHashMap<String, AuthPrincipal>();

        void register(String tenant, String user, String pass, String pid, Set<TenantRole> roles) {
            users.put(tenant + ":" + user + ":" + pass, AuthPrincipal.builder()
                    .tenantId(tenant).principalId(pid).displayName(user).authProvider("simple").roles(roles).build());
        }

        @Override public String providerId() { return "simple"; }
        @Override public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder().providerId("simple").displayName("Simple").build();
        }
        @Override public AuthSession authenticate(AuthCredentials c) {
            AuthPrincipal p = users.get(c.getTenantId() + ":" + c.getUsername() + ":" + c.getPassword());
            if (p == null) { throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS, "bad"); }
            String tok = "tok-" + UUID.randomUUID();
            tokens.put(tok, p);
            return AuthSession.builder().accessToken(tok).principal(p).build();
        }
        @Override public AuthPrincipal verifyToken(String token) { return tokens.get(token); }
        @Override public void revokeToken(String token) { tokens.remove(token); }
        @Override public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {}
    }
}
