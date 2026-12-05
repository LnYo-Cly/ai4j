package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.agent.a2a.OkHttpA2ABridgeTransport;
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
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationDecision;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.peer.CrossTenantA2ABridgePolicy;
import io.github.lnyocly.ai4j.harness.peer.CrossTenantA2ABridgeRequest;
import io.github.lnyocly.ai4j.harness.peer.CrossTenantA2ABridgeResult;
import io.github.lnyocly.ai4j.harness.peer.CrossTenantA2ATransport;
import io.github.lnyocly.ai4j.harness.peer.JdbcPeerInboxStore;
import io.github.lnyocly.ai4j.harness.peer.PeerInboxQuery;
import io.github.lnyocly.ai4j.harness.peer.PeerMessageRecord;
import io.github.lnyocly.ai4j.harness.peer.PeerMessageStatus;
import io.github.lnyocly.ai4j.harness.peer.ScopedA2ABridgeToken;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Boot 2/3/4-compatible MockMvc + loopback {@link MockWebServer} tests for same-center
 * {@code PeerInbox} REST/SSE endpoints, strict RBAC/ownership/parameter validation, and
 * cross-tenant {@code ai4j-a2a} explicit allowlist bridging (zero servlet imports).
 */
public class HarnessCenterPeerAndA2ABridgeTest {

    private static final String BRIDGE_SECRET_ENV_REF = "AI4J_TEST_A2A_BRIDGE_AB_SECRET";
    private static final String BRIDGE_SECRET_VALUE = "test-only-hmac-signing-secret-a2a-ab";

    private JdbcHarnessStore store;
    private JdbcPeerInboxStore peerStore;
    private HarnessCommandGateway gateway;
    private HarnessCenterSseHub sseHub;
    private MockWebServer mockA2AServer;
    private OkHttpClient okHttpClient;
    private OkHttpA2ABridgeTransport okHttpTransport;
    private CrossTenantA2ABridgeService bridgeService;
    private MockMvc mockMvc;

    private String a2aInboundUrl;
    private String adminAToken;
    private String ownerAToken;
    private String memberA1Token;
    private String memberA2Token;
    private String observerAToken;
    private String workerAToken;
    private String adminBToken;
    private String ownerBToken;

    @Before
    public void setUp() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:harness_peer_mvc_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        this.store = JdbcHarnessStore.multiTenant(ds, "center-peer");
        this.peerStore = new JdbcPeerInboxStore(store, true);
        this.gateway = new HarnessCommandGateway(store, new HarnessContract() {
            @Override
            public boolean requiresCompletionEvidence(TaskRecord task, SubmissionRecord submission) {
                return false;
            }
        }, HarnessActor.agent("center-agent"));

        this.sseHub = new HarnessCenterSseHub(0L);
        this.mockA2AServer = new MockWebServer();
        this.mockA2AServer.start(InetAddress.getByName("127.0.0.1"), 0);
        this.a2aInboundUrl = "http://127.0.0.1:" + mockA2AServer.getPort() + "/api/v1/harness/peers/a2a/inbound";

        this.okHttpClient = new OkHttpClient.Builder()
                .connectTimeout(5L, TimeUnit.SECONDS)
                .readTimeout(5L, TimeUnit.SECONDS)
                .build();
        this.okHttpTransport = new OkHttpA2ABridgeTransport(okHttpClient);
        CrossTenantA2ATransport transportAdapter = new CrossTenantA2ATransport() {
            @Override
            public Map<String, Object> sendJsonRpc(String targetEndpoint,
                                                   String bearerToken,
                                                   Map<String, Object> jsonRpcPayload) throws java.io.IOException {
                return okHttpTransport.sendJsonRpc(targetEndpoint, bearerToken, jsonRpcPayload);
            }
        };

        CrossTenantA2ABridgePolicy policy = CrossTenantA2ABridgePolicy.builder()
                .allow(CrossTenantA2ABridgePolicy.RouteRule.builder()
                        .ruleId("tenant-a-to-b-handoff")
                        .sourceTenantId("tenant-a")
                        .targetTenantId("tenant-b")
                        .targetAgentEndpoint(a2aInboundUrl)
                        .allowedScope("peer.handoff")
                        .tokenEnvRef(BRIDGE_SECRET_ENV_REF)
                        .outboundActorMapping("ceo-a", "ext-ceo-a")
                        .inboundActorMapping("ext-ceo-a", "partner:tenant-a:ceo")
                        .allowedTargetRecipient("ceo-b")
                        .build())
                .build();

        Function<String, String> secretResolver = new Function<String, String>() {
            @Override
            public String apply(String envRef) {
                return BRIDGE_SECRET_ENV_REF.equals(envRef) ? BRIDGE_SECRET_VALUE : null;
            }
        };
        this.bridgeService = new CrossTenantA2ABridgeService(
                policy, peerStore, sseHub, transportAdapter, secretResolver, System::currentTimeMillis);

        // Route loopback MockWebServer inbound requests directly into bridgeService.receiveInbound(...)
        // to exercise real OkHttp JSON-RPC wire format + independent inbound token verification + target TenantContext.
        this.mockA2AServer.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                try {
                    String auth = request.getHeader("Authorization");
                    Map<String, Object> body = HarnessJson.parseMap(request.getBody().readUtf8());
                    Map<String, Object> response = bridgeService.receiveInbound(auth, body);
                    return new MockResponse()
                            .setResponseCode(200)
                            .addHeader("Content-Type", "application/json")
                            .setBody(HarnessJson.toJson(response));
                } catch (HarnessAuthorizationException authEx) {
                    int code = HarnessCenterSupport.isUnauthenticatedCode(authEx.getErrorCode()) ? 401 : 403;
                    return new MockResponse()
                            .setResponseCode(code)
                            .addHeader("Content-Type", "application/json")
                            .setBody(HarnessJson.toJson(HarnessCenterSupport.errorBody(
                                    authEx.getErrorCode(), authEx.getMessage())));
                } catch (Exception ex) {
                    return new MockResponse()
                            .setResponseCode(400)
                            .addHeader("Content-Type", "application/json")
                            .setBody(HarnessJson.toJson(HarnessCenterSupport.errorBody("ERROR", ex.getMessage())));
                }
            }
        });

        HarnessAuthorizer authorizer = KernelGovernanceGuard.wrap(
                new JdbcRbacAuthorizer(ds, HarnessSqlDialect.detect(ds), true, true));
        AiHarnessProperties props = new AiHarnessProperties();
        props.setMode("center");
        props.setHarnessId("center-peer");
        props.setMultiTenant(true);
        props.getWeb().setEnabled(true);

        SimpleTokenIdp idp = new SimpleTokenIdp();
        this.adminAToken = idp.issue("tenant-a", "admin-a", Collections.singleton(TenantRole.TENANT_ADMIN), null);
        this.ownerAToken = idp.issue("tenant-a", "ceo-a", Collections.singleton(TenantRole.WORK_OWNER), null);
        this.memberA1Token = idp.issue("tenant-a", "agent-1", Collections.singleton(TenantRole.MEMBER), null);
        this.memberA2Token = idp.issue("tenant-a", "agent-2", Collections.singleton(TenantRole.MEMBER), null);
        this.observerAToken = idp.issue("tenant-a", "observer-a", Collections.singleton(TenantRole.OBSERVER), null);
        this.workerAToken = idp.issue("tenant-a", "node-w1", Collections.singleton(TenantRole.WORKER_NODE), "node-w1");
        this.adminBToken = idp.issue("tenant-b", "admin-b", Collections.singleton(TenantRole.TENANT_ADMIN), null);
        this.ownerBToken = idp.issue("tenant-b", "ceo-b", Collections.singleton(TenantRole.WORK_OWNER), null);

        HarnessCenterController controller = new HarnessCenterController(
                gateway, new FleetCenterService(gateway), props, sseHub, null, authorizer,
                Collections.<IdentityProvider>singletonList(idp), null, null, null,
                null, null, null, peerStore, bridgeService);
        this.mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .addPlaceholderValue("ai4j.harness.web.base-path", "/api/harness")
                .build();
    }

    @After
    public void tearDown() throws Exception {
        if (okHttpTransport != null) {
            okHttpTransport.close();
        }
        if (okHttpClient != null) {
            okHttpClient.dispatcher().executorService().shutdown();
            okHttpClient.connectionPool().evictAll();
        }
        if (mockA2AServer != null) {
            mockA2AServer.shutdown();
        }
        sseHub.destroy();
        gateway.close();
        Assert.assertNull(AuthContext.currentPrincipal());
        Assert.assertNull(TenantContext.currentTenantId());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void sameCenterPeerInboxIdempotencyCursorAckReplyAndTenantIsolatedSse() throws Exception {
        final List<String> tenantAEvents = new CopyOnWriteArrayList<String>();
        final List<String> tenantBEvents = new CopyOnWriteArrayList<String>();
        sseHub.subscribe("tenant-a", null, new BiConsumer<String, Map<String, Object>>() {
            @Override
            public void accept(String eventName, Map<String, Object> frame) {
                if (CrossTenantA2ABridgeService.EVENT_PEER_MESSAGE_RECEIVED.equals(eventName)) {
                    tenantAEvents.add(String.valueOf(((Map<?, ?>) frame.get("payload")).get("messageId")));
                }
            }
        });
        sseHub.subscribe("tenant-b", null, new BiConsumer<String, Map<String, Object>>() {
            @Override
            public void accept(String eventName, Map<String, Object> frame) {
                if (CrossTenantA2ABridgeService.EVENT_PEER_MESSAGE_RECEIVED.equals(eventName)) {
                    tenantBEvents.add(String.valueOf(((Map<?, ?>) frame.get("payload")).get("messageId")));
                }
            }
        });

        // 1. Idempotent send from agent-1 -> agent-2 emits exactly one tenant-a SSE event.
        Map<String, Object> sendPayload = new LinkedHashMap<String, Object>();
        sendPayload.put("recipientActorId", "agent-2");
        sendPayload.put("topic", "task-handoff");
        sendPayload.put("body", "Please verify PR #12");
        sendPayload.put("payload", Collections.singletonMap("pr", Integer.valueOf(12)));

        MvcResult firstRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA1Token)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-peer-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(sendPayload)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> firstBody = readJsonMap(firstRes);
        String msgId1 = String.valueOf(firstBody.get("messageId"));
        Assert.assertEquals(Boolean.FALSE, firstBody.get("idempotentReplay"));
        Assert.assertEquals(1, tenantAEvents.size());
        Assert.assertEquals(msgId1, tenantAEvents.get(0));
        Assert.assertTrue("Tenant B SSE subscriber must never receive tenant A peer events", tenantBEvents.isEmpty());

        // Replay with identical Idempotency-Key returns exact same messageId and zero duplicate SSE events.
        MvcResult replayRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA1Token)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-peer-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(sendPayload)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> replayBody = readJsonMap(replayRes);
        Assert.assertEquals(msgId1, replayBody.get("messageId"));
        Assert.assertEquals(Boolean.TRUE, replayBody.get("idempotentReplay"));
        Assert.assertEquals(1, tenantAEvents.size());

        // Send a second message to test cursor pagination (limit=1).
        Map<String, Object> secondPayload = new LinkedHashMap<String, Object>();
        secondPayload.put("recipientActorId", "agent-2");
        secondPayload.put("body", "Second message");
        MvcResult secondRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(secondPayload)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        String msgId2 = String.valueOf(readJsonMap(secondRes).get("messageId"));

        // 2. Cursor pagination on GET /api/v1/harness/peers/inbox
        MvcResult page1Res = mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA2Token)
                        .param("recipient", "agent-2")
                        .param("status", "UNREAD")
                        .param("limit", "1"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> page1 = readJsonMap(page1Res);
        Assert.assertEquals(Boolean.TRUE, page1.get("hasMore"));
        Assert.assertEquals(1, ((List<?>) page1.get("items")).size());
        String nextCursor = String.valueOf(page1.get("nextCursor"));

        MvcResult page2Res = mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA2Token)
                        .param("recipient", "agent-2")
                        .param("status", "UNREAD")
                        .param("cursor", nextCursor)
                        .param("limit", "1"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> page2 = readJsonMap(page2Res);
        Assert.assertEquals(Boolean.FALSE, page2.get("hasMore"));
        Assert.assertEquals(1, ((List<?>) page2.get("items")).size());

        // 3. Acknowledge message 1
        MvcResult ackRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages/" + msgId1 + "/ack")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals("ACKNOWLEDGED", readJsonMap(ackRes).get("status"));

        // 4. Reply to message 2 -> marks parent REPLIED and pushes SSE to tenant-a
        Map<String, Object> replyPayload = new LinkedHashMap<String, Object>();
        replyPayload.put("body", "Done and verified");
        MvcResult replyRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages/" + msgId2 + "/reply")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(replyPayload)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> replyBody = readJsonMap(replyRes);
        Assert.assertEquals(msgId2, replyBody.get("replyToMessageId"));
        Assert.assertEquals(3, tenantAEvents.size());
        Assert.assertTrue(tenantBEvents.isEmpty());
    }

    @Test
    public void rbacOwnershipTenantFenceAndStrictParameterValidation() throws Exception {
        // Seed a message for agent-2 in tenant-a and a message for ceo-b in tenant-b.
        MvcResult sendA = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"recipientActorId\":\"agent-2\",\"body\":\"for agent-2\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        String msgA = String.valueOf(readJsonMap(sendA).get("messageId"));

        MvcResult sendB = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"recipientActorId\":\"ceo-b\",\"body\":\"secret tenant-b\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        String msgB = String.valueOf(readJsonMap(sendB).get("messageId"));

        // agent-1 cannot read agent-2's inbox or ack agent-2's message (403 AUTH_FORBIDDEN).
        assertStatusAndCode(mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA1Token)
                        .param("recipient", "agent-2")).andReturn(),
                403, HarnessAuthorizationException.ERROR_FORBIDDEN);
        assertStatusAndCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages/" + msgA + "/ack")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA1Token)).andReturn(),
                403, HarnessAuthorizationException.ERROR_FORBIDDEN);

        // Same-tenant TENANT_ADMIN CAN inspect agent-2's inbox, but CANNOT access tenant-b.
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .param("recipient", "agent-2"))
                .andExpect(MockMvcResultMatchers.status().isOk());
        assertStatusAndCode(mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-b")
                        .param("recipient", "ceo-b")).andReturn(),
                403, HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED);

        // Tenant-a admin attempting to ack tenant-b's messageId directly sees 404 (RLS tenant fence).
        assertStatusAndCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages/" + msgB + "/ack")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)).andReturn(),
                404, JdbcPeerInboxStore.ERROR_MESSAGE_NOT_FOUND);

        // OBSERVER can read own inbox, denied send/ack.
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + observerAToken))
                .andExpect(MockMvcResultMatchers.status().isOk());
        assertStatusAndCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + observerAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"recipientActorId\":\"agent-2\",\"body\":\"nope\"}")).andReturn(),
                403, HarnessAuthorizationException.ERROR_FORBIDDEN);

        // WORKER_NODE can send/read own inbox, but cannot read another actor or use cross-tenant A2A bridge.
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + workerAToken))
                .andExpect(MockMvcResultMatchers.status().isOk());
        assertStatusAndCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/a2a/outbound")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + workerAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetTenantId\":\"tenant-b\",\"targetAgentEndpoint\":\"" + a2aInboundUrl
                                + "\",\"scope\":\"peer.handoff\",\"targetRecipientActorId\":\"ceo-b\",\"body\":\"hi\"}")).andReturn(),
                403, HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED);

        // Strict HTTP 400 validation on malformed query/numeric/cursor parameters and ZeroCredentialGuard.
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA2Token)
                        .param("limit", "abc"))
                .andExpect(MockMvcResultMatchers.status().isBadRequest());
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA2Token)
                        .param("limit", "0"))
                .andExpect(MockMvcResultMatchers.status().isBadRequest());
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA2Token)
                        .param("includeExpired", "maybe"))
                .andExpect(MockMvcResultMatchers.status().isBadRequest());
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA2Token)
                        .param("status", "UNKNOWN_STATUS"))
                .andExpect(MockMvcResultMatchers.status().isBadRequest());
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA2Token)
                        .param("cursor", "broken"))
                .andExpect(MockMvcResultMatchers.status().isBadRequest());
        mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"recipientActorId\":\"agent-2\",\"body\":\"hi\",\"ttlMillis\":1.5}"))
                .andExpect(MockMvcResultMatchers.status().isBadRequest());
        mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"recipientActorId\":\"agent-2\",\"body\":\"hi\",\"ttlMillis\":-10}"))
                .andExpect(MockMvcResultMatchers.status().isBadRequest());
        assertStatusAndCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberA1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"recipientActorId\":\"agent-2\",\"body\":\"leak sk-proj-1234567890abcdef\"}")).andReturn(),
                400, HarnessControlPlaneProtocol.ERROR_ZERO_CREDENTIAL_VIOLATION);

        // Unauthenticated returns 401.
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox"))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized());
    }

    @Test
    public void dbAuthoritativeRbacAndCustomAuthorizerEnforcedForPeerInboxAdminAccess() throws Exception {
        JdbcDataSource dbAuthDs = new JdbcDataSource();
        dbAuthDs.setURL("jdbc:h2:mem:harness_peer_dbauth_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        dbAuthDs.setUser("sa");
        dbAuthDs.setPassword("");

        JdbcHarnessStore dbStore = JdbcHarnessStore.multiTenant(dbAuthDs, "center-peer-dbauth");
        JdbcPeerInboxStore dbPeerStore = new JdbcPeerInboxStore(dbStore, true);
        HarnessCommandGateway dbGateway = new HarnessCommandGateway(dbStore, new HarnessContract() {
            @Override
            public boolean requiresCompletionEvidence(TaskRecord task, SubmissionRecord submission) {
                return false;
            }
        }, HarnessActor.agent("center-agent"));

        try {
            // DB-authoritative JdbcRbacAuthorizer: mergePrincipalRoles=false!
            JdbcRbacAuthorizer dbRbac = new JdbcRbacAuthorizer(
                    dbAuthDs, HarnessSqlDialect.detect(dbAuthDs), true, false);
            dbRbac.grantRole("tenant-a", "db-admin", TenantRole.TENANT_ADMIN, null, "bootstrap");
            dbRbac.grantRole("tenant-a", "stale-admin", TenantRole.MEMBER, null, "bootstrap");
            dbRbac.grantRole("tenant-a", "agent-2", TenantRole.MEMBER, null, "bootstrap");

            SimpleTokenIdp dbIdp = new SimpleTokenIdp();
            // Principal carries default MEMBER role, but DB grants TENANT_ADMIN.
            String dbAdminWithMemberClaim = dbIdp.issue(
                    "tenant-a", "db-admin", Collections.singleton(TenantRole.MEMBER), null);
            // Principal carries stale/untrusted TENANT_ADMIN claim, but DB role is MEMBER.
            String staleAdminWithAdminClaim = dbIdp.issue(
                    "tenant-a", "stale-admin", Collections.singleton(TenantRole.TENANT_ADMIN), null);
            String agent2Token = dbIdp.issue(
                    "tenant-a", "agent-2", Collections.singleton(TenantRole.MEMBER), null);

            AiHarnessProperties props = new AiHarnessProperties();
            props.setMode("center");
            props.setHarnessId("center-peer-dbauth");
            props.setMultiTenant(true);
            props.getWeb().setEnabled(true);

            HarnessCenterController dbController = new HarnessCenterController(
                    dbGateway, new FleetCenterService(dbGateway), props, sseHub, null,
                    KernelGovernanceGuard.wrap(dbRbac),
                    Collections.<IdentityProvider>singletonList(dbIdp), null, null, null,
                    null, null, null, dbPeerStore, null);
            MockMvc dbMvc = MockMvcBuilders.standaloneSetup(dbController)
                    .addPlaceholderValue("ai4j.harness.web.base-path", "/api/harness")
                    .build();

            // Seed a message for agent-2 in tenant-a.
            MvcResult seeded = dbMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + agent2Token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"recipientActorId\":\"agent-2\",\"body\":\"inbox item for agent-2\"}"))
                    .andExpect(MockMvcResultMatchers.status().isOk())
                    .andReturn();
            String msgId = String.valueOf(readJsonMap(seeded).get("messageId"));

            // Direction 1: DB-granted TENANT_ADMIN carrying default MEMBER principal role IS ALLOWED
            // to inspect and manage another same-tenant actor's peer inbox.
            MvcResult adminInboxRes = dbMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + dbAdminWithMemberClaim)
                            .param("recipient", "agent-2"))
                    .andExpect(MockMvcResultMatchers.status().isOk())
                    .andReturn();
            Assert.assertEquals(1, ((List<?>) readJsonMap(adminInboxRes).get("items")).size());

            // Direction 2: Stale/untrusted TENANT_ADMIN principal whose DB role is MEMBER MUST BE DENIED (403)
            // across read, ack, reply, and send-as-other-actor, while still permitted on own inbox.
            assertStatusAndCode(dbMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staleAdminWithAdminClaim)
                            .param("recipient", "agent-2")).andReturn(),
                    403, HarnessAuthorizationException.ERROR_FORBIDDEN);
            assertStatusAndCode(dbMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages/" + msgId + "/ack")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staleAdminWithAdminClaim)).andReturn(),
                    403, HarnessAuthorizationException.ERROR_FORBIDDEN);
            assertStatusAndCode(dbMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages/" + msgId + "/reply")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staleAdminWithAdminClaim)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"body\":\"impersonated reply\"}")).andReturn(),
                    403, HarnessAuthorizationException.ERROR_FORBIDDEN);
            assertStatusAndCode(dbMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staleAdminWithAdminClaim)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"senderActorId\":\"agent-2\",\"recipientActorId\":\"agent-2\",\"body\":\"spoof\"}")).andReturn(),
                    403, HarnessAuthorizationException.ERROR_FORBIDDEN);
            dbMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staleAdminWithAdminClaim))
                    .andExpect(MockMvcResultMatchers.status().isOk());

            // DB-granted TENANT_ADMIN can acknowledge agent-2's message.
            MvcResult adminAckRes = dbMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/messages/" + msgId + "/ack")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + dbAdminWithMemberClaim))
                    .andExpect(MockMvcResultMatchers.status().isOk())
                    .andReturn();
            Assert.assertEquals("ACKNOWLEDGED", readJsonMap(adminAckRes).get("status"));

            // Custom HarnessAuthorizer policy denying MANAGE_TENANT_ROLES is respected even when principal carries TENANT_ADMIN.
            HarnessAuthorizer customAuthorizer = new HarnessAuthorizer() {
                @Override
                public AuthorizationDecision evaluate(AuthorizationRequest request) {
                    if (request.getAction() == AuthAction.MANAGE_TENANT_ROLES) {
                        return AuthorizationDecision.deny(
                                HarnessAuthorizationException.ERROR_FORBIDDEN,
                                "custom policy denies cross-actor peer inbox administration");
                    }
                    return AuthorizationDecision.allow("custom policy allows own peer action");
                }
            };
            HarnessCenterController customController = new HarnessCenterController(
                    dbGateway, new FleetCenterService(dbGateway), props, sseHub, null,
                    KernelGovernanceGuard.wrap(customAuthorizer),
                    Collections.<IdentityProvider>singletonList(dbIdp), null, null, null,
                    null, null, null, dbPeerStore, null);
            MockMvc customMvc = MockMvcBuilders.standaloneSetup(customController)
                    .addPlaceholderValue("ai4j.harness.web.base-path", "/api/harness")
                    .build();

            assertStatusAndCode(customMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/peers/inbox")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staleAdminWithAdminClaim)
                            .param("recipient", "agent-2")).andReturn(),
                    403, HarnessAuthorizationException.ERROR_FORBIDDEN);
        } finally {
            dbGateway.close();
        }
    }

    @Test
    public void crossTenantA2ABridgeEndToEndAndNegativeGuards() throws Exception {
        final List<String> tenantBEvents = new CopyOnWriteArrayList<String>();
        final List<String> tenantAEvents = new CopyOnWriteArrayList<String>();
        sseHub.subscribe("tenant-b", null, new BiConsumer<String, Map<String, Object>>() {
            @Override
            public void accept(String eventName, Map<String, Object> frame) {
                if (CrossTenantA2ABridgeService.EVENT_PEER_MESSAGE_RECEIVED.equals(eventName)) {
                    tenantBEvents.add(String.valueOf(((Map<?, ?>) frame.get("payload")).get("messageId")));
                }
            }
        });
        sseHub.subscribe("tenant-a", null, new BiConsumer<String, Map<String, Object>>() {
            @Override
            public void accept(String eventName, Map<String, Object> frame) {
                if (CrossTenantA2ABridgeService.EVENT_PEER_MESSAGE_RECEIVED.equals(eventName)) {
                    tenantAEvents.add(String.valueOf(((Map<?, ?>) frame.get("payload")).get("messageId")));
                }
            }
        });

        // 1. Positive allowlisted cross-tenant A2A outbound -> MockWebServer -> inbound -> tenant-b PeerInbox!
        Map<String, Object> bridgeReq = new LinkedHashMap<String, Object>();
        bridgeReq.put("targetTenantId", "tenant-b");
        bridgeReq.put("targetAgentEndpoint", a2aInboundUrl);
        bridgeReq.put("scope", "peer.handoff");
        bridgeReq.put("targetRecipientActorId", "ceo-b");
        bridgeReq.put("topic", "cross-org-review");
        bridgeReq.put("body", "Cross-tenant handoff payload");
        bridgeReq.put("payload", Collections.singletonMap("artifactRef", "sha256:abc"));
        bridgeReq.put("idempotencyKey", "a2a-idem-1");

        MvcResult okRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/a2a/outbound")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(bridgeReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> okBody = readJsonMap(okRes);
        String remoteMsgId = String.valueOf(okBody.get("remoteMessageId"));
        Assert.assertNotNull(remoteMsgId);
        Assert.assertEquals("UNREAD", okBody.get("status"));
        Assert.assertEquals(1, tenantBEvents.size());
        Assert.assertEquals(remoteMsgId, tenantBEvents.get(0));
        Assert.assertTrue("Tenant A SSE must not receive target-tenant inbound events", tenantAEvents.isEmpty());

        // Verify target tenant-b received the message with bidirectionally mapped sender & audit metadata.
        TenantContext.runWithTenant("tenant-b", new Runnable() {
            @Override
            public void run() {
                PeerMessageRecord delivered = peerStore.getMessage(remoteMsgId);
                Assert.assertNotNull(delivered);
                Assert.assertEquals("tenant-b", delivered.getTenantId());
                Assert.assertEquals("partner:tenant-a:ceo", delivered.getSenderActorId());
                Assert.assertEquals("ceo-b", delivered.getRecipientActorId());
                Assert.assertEquals("tenant-a", delivered.getMetadata().get("bridgeSourceTenantId"));
                Assert.assertEquals("peer.handoff", delivered.getMetadata().get("bridgeScope"));
            }
        });
        // Source tenant-a MUST NOT see the delivered message in its own PeerInbox!
        TenantContext.runWithTenant("tenant-a", new Runnable() {
            @Override
            public void run() {
                Assert.assertNull(peerStore.getMessage(remoteMsgId));
                Assert.assertEquals(0, peerStore.queryInbox(PeerInboxQuery.builder()
                        .recipientActorId("ceo-b").build()).size());
            }
        });

        // 2. Unlisted target tenant rejected with 403 A2A_BRIDGE_DENIED.
        Map<String, Object> unlistedTenant = new LinkedHashMap<String, Object>(bridgeReq);
        unlistedTenant.put("targetTenantId", "tenant-c");
        assertStatusAndCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/a2a/outbound")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(unlistedTenant))).andReturn(),
                403, CrossTenantA2ABridgePolicy.ERROR_BRIDGE_DENIED);

        // 3. Disallowed scope rejected with 403 A2A_BRIDGE_SCOPE_DENIED.
        Map<String, Object> badScope = new LinkedHashMap<String, Object>(bridgeReq);
        badScope.put("scope", "peer.admin");
        assertStatusAndCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/a2a/outbound")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(badScope))).andReturn(),
                403, CrossTenantA2ABridgePolicy.ERROR_BRIDGE_SCOPE_DENIED);

        // 4. Forged/escalated scope token directly hitting inbound endpoint is rejected with 403!
        String wrongScopeToken = ScopedA2ABridgeToken.issue(
                BRIDGE_SECRET_VALUE, "tenant-a", "tenant-b", "peer.notify", "ext-ceo-a",
                System.currentTimeMillis(), 60_000L);
        Map<String, Object> forgedRpc = buildInboundJsonRpc("tenant-a", "tenant-b", "ext-ceo-a", "ceo-b", "peer.handoff");
        assertStatusAndCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/a2a/inbound")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + wrongScopeToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(forgedRpc))).andReturn(),
                403, ScopedA2ABridgeToken.ERROR_TOKEN_SCOPE_DENIED);

        // 5. Tampered / invalid signature token hitting inbound endpoint returns 401!
        assertStatusAndCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/peers/a2a/inbound")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer a2ab1.invalid.signature")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(forgedRpc))).andReturn(),
                401, ScopedA2ABridgeToken.ERROR_TOKEN_INVALID);

        // Confirm tenant-b still has ONLY the 1 legitimate bridged message (zero leaked writes from rejected calls).
        TenantContext.runWithTenant("tenant-b", new Runnable() {
            @Override
            public void run() {
                Assert.assertEquals(1, peerStore.queryInbox(PeerInboxQuery.builder()
                        .recipientActorId("ceo-b").status(PeerMessageStatus.UNREAD).build()).size());
            }
        });

        // Verify direct service call also rejects source TenantContext spoofing.
        TenantContext.runWithTenant("tenant-b", new Runnable() {
            @Override
            public void run() {
                try {
                    bridgeService.sendOutbound(CrossTenantA2ABridgeRequest.builder()
                            .sourceTenantId("tenant-a")
                            .targetTenantId("tenant-b")
                            .targetAgentEndpoint(a2aInboundUrl)
                            .scope("peer.handoff")
                            .sourceActorId("ceo-a")
                            .targetRecipientActorId("ceo-b")
                            .body("spoof")
                            .build());
                    Assert.fail("Expected AUTH_CROSS_TENANT_DENIED");
                } catch (HarnessAuthorizationException ex) {
                    Assert.assertEquals(HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED, ex.getErrorCode());
                }
            }
        });
    }

    private static Map<String, Object> buildInboundJsonRpc(String srcTenant,
                                                           String dstTenant,
                                                           String srcActor,
                                                           String dstRecipient,
                                                           String scope) {
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("sourceTenantId", srcTenant);
        data.put("targetTenantId", dstTenant);
        data.put("sourceActorId", srcActor);
        data.put("targetRecipientActorId", dstRecipient);
        data.put("scope", scope);
        Map<String, Object> textPart = Collections.<String, Object>singletonMap("text", "forged");
        Map<String, Object> dataPart = Collections.<String, Object>singletonMap("data", data);
        Map<String, Object> msg = new LinkedHashMap<String, Object>();
        msg.put("messageId", "m-forged");
        msg.put("role", "ROLE_USER");
        msg.put("parts", java.util.Arrays.asList(textPart, dataPart));
        Map<String, Object> rpc = new LinkedHashMap<String, Object>();
        rpc.put("jsonrpc", "2.0");
        rpc.put("id", "rpc-forged");
        rpc.put("method", "SendMessage");
        rpc.put("params", Collections.<String, Object>singletonMap("message", msg));
        return rpc;
    }

    private static void assertStatusAndCode(MvcResult res, int expectedStatus, String expectedCode) throws Exception {
        Assert.assertEquals(expectedStatus, res.getResponse().getStatus());
        Assert.assertEquals(expectedCode, readJsonMap(res).get("errorCode"));
    }

    private static Map<String, Object> readJsonMap(MvcResult result) throws Exception {
        return HarnessJson.parseMap(new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8));
    }

    private static final class SimpleTokenIdp implements IdentityProvider {

        private final Map<String, AuthPrincipal> tokens = new ConcurrentHashMap<String, AuthPrincipal>();

        String issue(String tenantId, String principalId, Set<TenantRole> roles, String nodeId) {
            String token = "tok-" + UUID.randomUUID().toString().replace("-", "");
            tokens.put(token, AuthPrincipal.builder()
                    .principalId(principalId)
                    .tenantId(tenantId)
                    .displayName(principalId)
                    .roles(roles)
                    .nodeId(nodeId)
                    .authProvider(providerId())
                    .build());
            return token;
        }

        @Override
        public String providerId() {
            return "test-peer-idp";
        }

        @Override
        public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder()
                    .providerId(providerId())
                    .displayName("Test Peer IDP")
                    .multiTenantSupported(true)
                    .build();
        }

        @Override
        public AuthSession authenticate(AuthCredentials credentials) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AuthPrincipal verifyToken(String token) {
            return token == null ? null : tokens.get(token);
        }

        @Override
        public void revokeToken(String token) {
            if (token != null) {
                tokens.remove(token);
            }
        }

        @Override
        public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
            // No-op in test stub.
        }
    }
}
