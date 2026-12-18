package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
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
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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
 * Verifies the Hub structured {@code PeerRequest} REST protocol: create with anti-spoofing,
 * worker-to-worker blocking, atomic claim with writer-epoch conflict, reply/reject, and
 * promotion to a formal Harness task under the hybrid write-surface overlap guardrail
 * ({@code PENDING_APPROVAL} on high-confidence overlap vs. auto-{@code DEPENDS_ON} via approve).
 */
public class HarnessCenterPeerRequestHandlerTest {

    private JdbcHarnessStore store;
    private HarnessCommandGateway gateway;
    private HarnessCenterSseHub sseHub;
    private MockMvc mockMvc;
    private String adminToken;
    private String ceoAToken;
    private String ceoBToken;
    private String workerToken;
    private String workerPrefixMemberToken;

    @Before
    public void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:harness_peer_req_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        this.store = JdbcHarnessStore.multiTenant(ds, "center-peer-req");
        this.gateway = new HarnessCommandGateway(store, new HarnessContract() {
            @Override
            public boolean requiresCompletionEvidence(TaskRecord task, SubmissionRecord submission) {
                return false;
            }
        }, HarnessActor.agent("center-agent"));
        this.sseHub = new HarnessCenterSseHub(0L);

        HarnessAuthorizer authorizer = KernelGovernanceGuard.wrap(
                new JdbcRbacAuthorizer(ds, HarnessSqlDialect.detect(ds), true, true));
        AiHarnessProperties props = new AiHarnessProperties();
        props.setMode("center");
        props.setHarnessId("center-peer-req");
        props.setMultiTenant(true);
        props.getWeb().setEnabled(true);

        SimpleTokenIdp idp = new SimpleTokenIdp();
        this.adminToken = idp.issue("tenant-a", "admin-a", Collections.singleton(TenantRole.TENANT_ADMIN), null);
        this.ceoAToken = idp.issue("tenant-a", "ceo-a", Collections.singleton(TenantRole.WORK_OWNER), null);
        this.ceoBToken = idp.issue("tenant-a", "ceo-b", Collections.singleton(TenantRole.WORK_OWNER), null);
        this.workerToken = idp.issue("tenant-a", "node-w1", Collections.singleton(TenantRole.WORKER_NODE), "node-w1");
        this.workerPrefixMemberToken = idp.issue("tenant-a", "worker-1", Collections.singleton(TenantRole.MEMBER), null);

        HarnessCenterController coreController = new HarnessCenterController(
                gateway, new FleetCenterService(gateway), props, sseHub, null, authorizer,
                Collections.<IdentityProvider>singletonList(idp), null, null, null);
        HarnessCenterPeerRequestHandler requestHandler = new HarnessCenterPeerRequestHandler(
                gateway, new FleetCenterService(gateway), props, sseHub, null, authorizer,
                Collections.<IdentityProvider>singletonList(idp), null, null, null);
        this.mockMvc = MockMvcBuilders.standaloneSetup(coreController, requestHandler)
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
    public void createClaimConflictReplyRejectAndTenantIsolatedSse() throws Exception {
        final List<String> tenantAEvents = new CopyOnWriteArrayList<String>();
        sseHub.subscribe("tenant-a", null, new BiConsumer<String, Map<String, Object>>() {
            @Override
            public void accept(String eventName, Map<String, Object> frame) {
                tenantAEvents.add(eventName);
            }
        });

        // 1. ceo-a opens a QUESTION request to ceo-b (anti-spoofed default sender = ceo-a).
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("kind", "question");
        body.put("recipientActorId", "ceo-b");
        body.put("scopeKey", "payment-core");
        body.put("title", "Contract for retry guard?");
        body.put("body", "Please confirm the interface before I promote.");
        MvcResult createdRes = post("/api/harness/peers/requests", ceoAToken, body, 200);
        Map<String, Object> created = readJsonMap(createdRes);
        String requestId = String.valueOf(created.get("requestId"));
        Assert.assertEquals("OPEN", created.get("status"));
        Assert.assertTrue(tenantAEvents.contains(HarnessCenterPeerRequestHandler.EVENT_CREATED));

        // 2. Anti-spoofing: ceo-a claims to be ceo-b -> 403.
        Map<String, Object> spoof = new LinkedHashMap<String, Object>(body);
        spoof.put("senderActorId", "ceo-b");
        MvcResult spoofRes = post("/api/harness/peers/requests", ceoAToken, spoof, 403);
        Assert.assertEquals(HarnessAuthorizationException.ERROR_FORBIDDEN,
                readJsonMap(spoofRes).get("errorCode"));

        // 3. Worker-to-worker blocked: WORKER_NODE principal -> 403; member named worker-1 -> 400.
        MvcResult workerRes = post("/api/harness/peers/requests", workerToken, body, 403);
        Assert.assertNotNull(readJsonMap(workerRes).get("errorCode"));
        Map<String, Object> workerSpoof = new LinkedHashMap<String, Object>(body);
        workerSpoof.put("senderActorId", "worker-1");
        MvcResult workerPrefixRes = post("/api/harness/peers/requests", workerPrefixMemberToken, workerSpoof, 400);
        Assert.assertEquals("PEER_WORKER_DIRECT_CHAT_FORBIDDEN",
                readJsonMap(workerPrefixRes).get("errorCode"));

        // 4. List filters by status and recipient.
        MvcResult listRes = get("/api/harness/peers/requests?status=OPEN&recipientActorId=ceo-b&scopeKey=payment-core",
                ceoBToken, 200);
        Assert.assertEquals(Integer.valueOf(1), readJsonMap(listRes).get("count"));

        // 5. Atomic claim by ceo-b with writerEpoch; a second claimer conflicts with 409.
        Map<String, Object> claim = new LinkedHashMap<String, Object>();
        claim.put("claimerActorId", "ceo-b");
        claim.put("writerEpoch", Long.valueOf(7L));
        MvcResult claimedRes = post("/api/harness/peers/requests/" + requestId + "/claim", ceoBToken, claim, 200);
        Assert.assertEquals("CLAIMED", readJsonMap(claimedRes).get("status"));
        Assert.assertTrue(tenantAEvents.contains(HarnessCenterPeerRequestHandler.EVENT_CLAIMED));

        Map<String, Object> secondClaim = new LinkedHashMap<String, Object>();
        secondClaim.put("claimerActorId", "admin-a");
        secondClaim.put("writerEpoch", Long.valueOf(8L));
        MvcResult conflictRes = post("/api/harness/peers/requests/" + requestId + "/claim", adminToken, secondClaim, 409);
        Assert.assertEquals("ALREADY_CLAIMED", readJsonMap(conflictRes).get("errorCode"));

        // 6. Reply transitions CLAIMED -> ANSWERED.
        Map<String, Object> reply = new LinkedHashMap<String, Object>();
        reply.put("answer", "Use RetryIdempotencyGuard#onCallback.");
        MvcResult answeredRes = post("/api/harness/peers/requests/" + requestId + "/reply", ceoBToken, reply, 200);
        Assert.assertEquals("ANSWERED", readJsonMap(answeredRes).get("status"));

        // 7. Reject requires non-empty reason; then rejects an OPEN request.
        Map<String, Object> secondReq = new LinkedHashMap<String, Object>(body);
        secondReq.put("title", "Second question");
        String secondId = String.valueOf(readJsonMap(post("/api/harness/peers/requests", ceoAToken, secondReq, 200))
                .get("requestId"));
        post("/api/harness/peers/requests/" + secondId + "/reject", ceoBToken,
                new LinkedHashMap<String, Object>(), 400);
        Map<String, Object> reject = new LinkedHashMap<String, Object>();
        reject.put("reason", "out of scope for this project");
        MvcResult rejectedRes = post("/api/harness/peers/requests/" + secondId + "/reject", ceoBToken, reject, 200);
        Assert.assertEquals("REJECTED", readJsonMap(rejectedRes).get("status"));

        // 8. Unknown requestId -> 404.
        MvcResult missingRes = post("/api/harness/peers/requests/peer-req-missing/claim", ceoBToken, claim, 404);
        Assert.assertEquals("PEER_REQUEST_NOT_FOUND", readJsonMap(missingRes).get("errorCode"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void promoteDelegateRequestEnforcesHighConfidenceOverlapGuardrail() throws Exception {
        // Active task already owns payment/src/main/java/RetryIdempotencyGuard.java in scope payment-core.
        try (TenantContext.Scope ignored = TenantContext.open("tenant-a")) {
            gateway.createTask(io.github.lnyocly.ai4j.harness.HarnessTaskSpec.builder()
                    .taskId("task_ov_a")
                    .scopeKey("payment-core")
                    .title("Fix retry idempotency race")
                    .goal("Guard payment callback duplicate debit")
                    .plan("## Execution Surface\n- payment/src/main/java/RetryIdempotencyGuard.java\n")
                    .build(), HarnessActor.agent("center-agent"));
        }

        Map<String, Object> delegate = new LinkedHashMap<String, Object>();
        delegate.put("kind", "delegate");
        delegate.put("recipientActorId", "ceo-b");
        delegate.put("scopeKey", "payment-core");
        delegate.put("title", "Add retry guard metrics");
        delegate.put("body", "Please promote and implement metrics.");
        String requestId = String.valueOf(readJsonMap(
                post("/api/harness/peers/requests", ceoAToken, delegate, 200)).get("requestId"));

        Map<String, Object> claim = new LinkedHashMap<String, Object>();
        claim.put("claimerActorId", "ceo-b");
        claim.put("writerEpoch", Long.valueOf(3L));
        post("/api/harness/peers/requests/" + requestId + "/claim", ceoBToken, claim, 200);

        // 1. Blind promote with high-confidence overlap -> PENDING_APPROVAL (no task created, request stays CLAIMED).
        Map<String, Object> promoteBody = new LinkedHashMap<String, Object>();
        promoteBody.put("actorId", "ceo-b");
        promoteBody.put("taskId", "task_ov_new");
        promoteBody.put("scopeKey", "payment-core");
        promoteBody.put("title", "Add retry guard metrics");
        promoteBody.put("goal", "Guard callback metrics");
        promoteBody.put("plan", "## Execution Surface\n- payment/src/main/java/RetryIdempotencyGuard.java\n");
        MvcResult pendingRes = post("/api/harness/peers/requests/" + requestId + "/promote", ceoBToken, promoteBody, 200);
        Map<String, Object> pending = readJsonMap(pendingRes);
        Assert.assertEquals("PENDING_APPROVAL", pending.get("outcome"));
        Assert.assertEquals("CLAIMED", pending.get("status"));
        Assert.assertNull(pending.get("promotedTaskId"));
        List<Map<String, Object>> overlaps = (List<Map<String, Object>>) pending.get("highConfidenceOverlaps");
        Assert.assertEquals(1, overlaps.size());
        Assert.assertEquals("task_ov_a", overlaps.get(0).get("targetTaskId"));
        Assert.assertNull(readTaskOrNull("task_ov_new"));

        // 2. Explicit human approval with auto-sequence -> PROMOTED with auto DEPENDS_ON task_ov_a.
        final List<String> events = new CopyOnWriteArrayList<String>();
        sseHub.subscribe("tenant-a", null, new BiConsumer<String, Map<String, Object>>() {
            @Override
            public void accept(String eventName, Map<String, Object> frame) {
                events.add(eventName);
            }
        });
        Map<String, Object> approveBody = new LinkedHashMap<String, Object>(promoteBody);
        approveBody.put("autoSequenceOnOverlap", Boolean.TRUE);
        MvcResult approvedRes = post("/api/harness/peers/requests/" + requestId + "/approve", ceoBToken, approveBody, 200);
        Map<String, Object> approved = readJsonMap(approvedRes);
        Assert.assertEquals("PROMOTED", approved.get("outcome"));
        Assert.assertEquals("PROMOTED", approved.get("status"));
        Assert.assertEquals("task_ov_new", approved.get("promotedTaskId"));
        List<String> dependsOn = (List<String>) approved.get("dependsOnTaskIds");
        Assert.assertEquals(Collections.singletonList("task_ov_a"), dependsOn);
        Assert.assertNotNull(readTaskOrNull("task_ov_new"));
        Assert.assertTrue("promotion must emit peer.request_promoted SSE event",
                events.contains(HarnessCenterPeerRequestHandler.EVENT_PROMOTED));
    }

    private TaskRecord readTaskOrNull(String taskId) {
        if (taskId == null) {
            return null;
        }
        try (TenantContext.Scope ignored = TenantContext.open("tenant-a")) {
            return gateway.getTask(taskId);
        }
    }

    // ---- Helpers ----

    private MvcResult post(String uri, String token, Map<String, Object> body, int expectedStatus) throws Exception {
        MockHttpServletRequestBuilder req = MockMvcRequestBuilders.post(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                .contentType(MediaType.APPLICATION_JSON)
                .content(HarnessJson.toJson(body));
        return mockMvc.perform(req)
                .andExpect(MockMvcResultMatchers.status().is(expectedStatus))
                .andReturn();
    }

    private MvcResult get(String uri, String token, int expectedStatus) throws Exception {
        MockHttpServletRequestBuilder req = MockMvcRequestBuilders.get(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a");
        return mockMvc.perform(req)
                .andExpect(MockMvcResultMatchers.status().is(expectedStatus))
                .andReturn();
    }

    private static Map<String, Object> readJsonMap(MvcResult result) throws Exception {
        return HarnessJson.parseMap(new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8));
    }

    private static final class SimpleTokenIdp implements IdentityProvider {
        private final Map<String, AuthPrincipal> tokens = new ConcurrentHashMap<String, AuthPrincipal>();

        String issue(String tenantId, String principalId, Set<TenantRole> roles, String nodeId) {
            String token = "tok-" + UUID.randomUUID().toString().replace("-", "");
            tokens.put(token, AuthPrincipal.builder()
                    .tenantId(tenantId)
                    .principalId(principalId)
                    .displayName(principalId)
                    .authProvider("simple")
                    .roles(roles)
                    .nodeId(nodeId)
                    .build());
            return token;
        }

        @Override public String providerId() { return "simple"; }
        @Override public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder().providerId("simple").displayName("Simple").build();
        }
        @Override public AuthSession authenticate(AuthCredentials c) {
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS, "unsupported");
        }
        @Override public AuthPrincipal verifyToken(String token) { return tokens.get(token); }
        @Override public void revokeToken(String token) { tokens.remove(token); }
        @Override public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) { }
    }
}

