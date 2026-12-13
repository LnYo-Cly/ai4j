package io.github.lnyocly.ai4j;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationDecision;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.pipeline.RagPipeline;
import io.github.lnyocly.ai4j.rag.version.InMemoryDocumentVersionStore;
import io.github.lnyocly.ai4j.service.IChatService;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * W11 Spring WebMVC tests verifying T18 (versioned citations + 5-state indexing) and
 * T19 (live HarnessAuthorizer + real JdbcRbacAuthorizer Bearer-token RBAC revocation with
 * anti-header-spoofing and zero snippet leakage across /knowledge/*, /api/rag/search,
 * /api/rag/ask, and /api/rag/ask/agui, plus governed experience distillation).
 */
public class W11RagVersionedKnowledgeControllerTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode json(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString());
    }

    private static IdentityProvider staticBearerProvider(final String validToken, final AuthPrincipal principal) {
        return new IdentityProvider() {
            @Override
            public String providerId() {
                return "test-bearer";
            }

            @Override
            public AuthCapabilityManifest capabilityManifest() {
                return AuthCapabilityManifest.builder().providerId("test-bearer").build();
            }

            @Override
            public AuthSession authenticate(AuthCredentials credentials) {
                throw new UnsupportedOperationException("not needed in test");
            }

            @Override
            public AuthPrincipal verifyToken(String token) {
                if (validToken.equals(token)) {
                    return principal;
                }
                throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_INVALID_TOKEN, "invalid token");
            }

            @Override
            public void revokeToken(String token) {
            }

            @Override
            public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
            }
        };
    }

    @Test
    public void testVersionedCitationsFiveStateIndexAndLiveRbacRevocationZeroLeakage() throws Exception {
        final AtomicBoolean accessGranted = new AtomicBoolean(true);
        final AtomicBoolean secretDocGranted = new AtomicBoolean(false);

        HarnessAuthorizer liveAuthorizer = new HarnessAuthorizer() {
            @Override
            public AuthorizationDecision evaluate(AuthorizationRequest request) {
                if (!accessGranted.get()) {
                    return AuthorizationDecision.deny("KNOWLEDGE_ACCESS_DENIED", "revoked");
                }
                if ("doc-secret".equals(request.getAttributes().get("documentId")) && !secretDocGranted.get()) {
                    return AuthorizationDecision.deny("KNOWLEDGE_ACCESS_DENIED", "doc denied");
                }
                return AuthorizationDecision.allow("ok");
            }
        };
        Supplier<AuthPrincipal> trustedPrincipal = new Supplier<AuthPrincipal>() {
            @Override
            public AuthPrincipal get() {
                return AuthPrincipal.builder().principalId("user-1").tenantId("tenant-1").build();
            }
        };

        InMemoryDocumentVersionStore store = new InMemoryDocumentVersionStore();
        RagVersionedKnowledgeController controller = new RagVersionedKnowledgeController(
                store, null, null, null, new RagHarnessRbacBridge(liveAuthorizer, trustedPrincipal));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();

        // 1. Create v1 of doc-sla (ready), a failed doc, and a restricted doc
        JsonNode createdSla = json(mvc.perform(post("/knowledge/datasets/ds-prod/documents")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"documentId\":\"doc-sla\",\"title\":\"SLA Runbook\",\"content\":\"# SLA\\n\\nCircuit breaker cooldown is 30 seconds.\"}"))
                .andExpect(status().isCreated())
                .andReturn());
        assertEquals(1, createdSla.get("version").asInt());
        assertEquals("ready", createdSla.get("indexStatus").asText());

        JsonNode createdBroken = json(mvc.perform(post("/knowledge/datasets/ds-prod/documents")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"documentId\":\"doc-broken\",\"title\":\"Broken PDF\",\"content\":\"\",\"indexStatus\":\"failed\",\"errorMessage\":\"Corrupt PDF header\"}"))
                .andExpect(status().isCreated())
                .andReturn());
        assertEquals("failed", createdBroken.get("indexStatus").asText());

        secretDocGranted.set(true);
        mvc.perform(post("/knowledge/datasets/ds-prod/documents")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"documentId\":\"doc-secret\",\"title\":\"Top Secret Compensation\",\"content\":\"CONFIDENTIAL_SALARY_EXCERPT_999\"}"))
                .andExpect(status().isCreated());
        secretDocGranted.set(false);

        // 2. Listing shows 5-state indexStatus and masks doc-secret with ZERO title/snippet leakage
        MvcResult listResult = mvc.perform(get("/knowledge/datasets/ds-prod/documents"))
                .andExpect(status().isOk())
                .andReturn();
        String listBody = listResult.getResponse().getContentAsString();
        JsonNode listJson = mapper.readTree(listBody);
        assertEquals("ready", listJson.get("documents").get(0).get("indexStatus").asText());
        assertEquals("failed", listJson.get("documents").get(1).get("indexStatus").asText());
        assertEquals("access_denied", listJson.get("documents").get(2).get("indexStatus").asText());
        assertFalse(listBody.contains("Top Secret Compensation"));
        assertFalse(listBody.contains("CONFIDENTIAL_SALARY_EXCERPT_999"));

        // 3. Search yields v1 pinned citation, then update doc-sla to v2
        JsonNode searchJson = json(mvc.perform(post("/knowledge/datasets/ds-prod/search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"circuit breaker cooldown\",\"topK\":5}"))
                .andExpect(status().isOk())
                .andReturn());
        JsonNode firstCit = searchJson.get("citations").get(0);
        assertEquals("ds-prod", firstCit.get("datasetId").asText());
        assertEquals("doc-sla", firstCit.get("documentId").asText());
        assertEquals(1, firstCit.get("documentVersion").asInt());
        assertEquals("doc-sla#p2", firstCit.get("passageId").asText());
        assertEquals("SLA", firstCit.get("heading").asText());

        JsonNode updatedSla = json(mvc.perform(put("/knowledge/datasets/ds-prod/documents/doc-sla")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"SLA Runbook\",\"content\":\"# SLA\\n\\nCircuit breaker cooldown is 90 seconds.\"}"))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals(2, updatedSla.get("version").asInt());

        // 4. Historical v1 snapshot remains pinned & immutable while latestVersion is 2
        JsonNode versionsJson = json(mvc.perform(get("/knowledge/datasets/ds-prod/documents/doc-sla/versions"))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals(2, versionsJson.get("latestVersion").asInt());
        assertEquals(2, versionsJson.get("versions").size());

        JsonNode v1Json = json(mvc.perform(get("/knowledge/datasets/ds-prod/documents/doc-sla/versions/1")
                        .param("passageId", "doc-sla#p2"))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals(1, v1Json.get("version").asInt());
        assertEquals(2, v1Json.get("latestVersion").asInt());
        assertTrue(v1Json.get("content").asText().contains("30 seconds"));
        assertTrue(v1Json.get("focusedPassage").get("snippet").asText().contains("30 seconds"));

        JsonNode v2Json = json(mvc.perform(get("/knowledge/datasets/ds-prod/documents/doc-sla/versions/2"))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals(2, v2Json.get("version").asInt());
        assertTrue(v2Json.get("content").asText().contains("90 seconds"));

        // 5. Live RBAC revocation -> immediate HTTP 403 with ZERO leaked snippets/titles on search, read & version open
        accessGranted.set(false);
        for (MvcResult res : new MvcResult[]{
                mvc.perform(post("/knowledge/datasets/ds-prod/search")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"query\":\"circuit breaker\"}"))
                        .andExpect(status().isForbidden())
                        .andReturn(),
                mvc.perform(get("/knowledge/datasets/ds-prod/documents/doc-sla"))
                        .andExpect(status().isForbidden())
                        .andReturn(),
                mvc.perform(get("/knowledge/datasets/ds-prod/documents/doc-sla/versions/1"))
                        .andExpect(status().isForbidden())
                        .andReturn()
        }) {
            String body = res.getResponse().getContentAsString();
            JsonNode err = mapper.readTree(body);
            assertEquals("KNOWLEDGE_ACCESS_DENIED", err.get("code").asText());
            assertFalse(body.contains("SLA Runbook"));
            assertFalse(body.contains("30 seconds"));
            assertFalse(body.contains("90 seconds"));
        }
    }

    @Test
    public void testLiveJdbcRbacRevocationViaBearerTokenAndAntiHeaderSpoofing() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:w11_rbac_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        // Match AiHarnessAutoConfiguration: mergePrincipalRoles = true
        JdbcRbacAuthorizer rbac = new JdbcRbacAuthorizer(ds, HarnessSqlDialect.detect(ds), true, true);
        rbac.grantRole("tenant-alpha", "user-alice", TenantRole.MEMBER, null, "bootstrap");

        AuthPrincipal alicePrincipal = AuthPrincipal.builder()
                .principalId("user-alice")
                .tenantId("tenant-alpha")
                .build();
        IdentityProvider idp = staticBearerProvider("tok-alice-live", alicePrincipal);
        RagHarnessRbacBridge bridge = new RagHarnessRbacBridge(rbac, Collections.singletonList(idp));

        InMemoryDocumentVersionStore store = new InMemoryDocumentVersionStore();
        store.recordVersion("ds-rbac", "doc-runbook", "Secret Runbook", "runbook.md",
                "# Secret\n\nREVOKABLE_EXCERPT_TOKEN_777",
                Collections.singletonList(io.github.lnyocly.ai4j.rag.version.DocumentVersionPassage.builder()
                        .passageId("doc-runbook#p1")
                        .chunkIndex(0)
                        .heading("Secret")
                        .snippet("REVOKABLE_EXCERPT_TOKEN_777")
                        .startOffset(10)
                        .endOffset(37)
                        .build()),
                io.github.lnyocly.ai4j.rag.version.KnowledgeIndexStatus.READY, null, null);
        RagVersionedKnowledgeController controller = new RagVersionedKnowledgeController(
                store, null, null, null, bridge);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();

        // 1. Unauthenticated caller with spoofed admin headers MUST fail closed with 403 and zero leakage
        MvcResult unauthSpoof = mvc.perform(get("/knowledge/datasets/ds-rbac/documents/doc-runbook")
                        .header("X-AI4J-Principal-Id", "user-alice")
                        .header("X-AI4J-Tenant-Id", "tenant-alpha")
                        .header("X-AI4J-Roles", "TENANT_ADMIN,TENANT_OWNER"))
                .andExpect(status().isForbidden())
                .andReturn();
        assertEquals("KNOWLEDGE_ACCESS_DENIED", json(unauthSpoof).get("code").asText());
        assertFalse(unauthSpoof.getResponse().getContentAsString().contains("REVOKABLE_EXCERPT_TOKEN_777"));
        assertFalse(unauthSpoof.getResponse().getContentAsString().contains("Secret Runbook"));

        // 2. Active verified Bearer token succeeds on search, doc read, and version read
        JsonNode activeDoc = json(mvc.perform(get("/knowledge/datasets/ds-rbac/documents/doc-runbook")
                        .header("Authorization", "Bearer tok-alice-live"))
                .andExpect(status().isOk())
                .andReturn());
        assertTrue(activeDoc.get("content").asText().contains("REVOKABLE_EXCERPT_TOKEN_777"));

        JsonNode activeSearch = json(mvc.perform(post("/knowledge/datasets/ds-rbac/search")
                        .header("Authorization", "Bearer tok-alice-live")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"REVOKABLE_EXCERPT_TOKEN_777\",\"topK\":3}"))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals(1, activeSearch.get("citations").size());

        // 3. Live revocation in JdbcRbacAuthorizer -> immediate 403 even WITH spoofed TENANT_ADMIN headers
        assertTrue(rbac.revokeRole("tenant-alpha", "user-alice", TenantRole.MEMBER));

        for (MvcResult denied : new MvcResult[]{
                mvc.perform(post("/knowledge/datasets/ds-rbac/search")
                                .header("Authorization", "Bearer tok-alice-live")
                                .header("X-AI4J-Principal-Id", "admin")
                                .header("X-AI4J-Tenant-Id", "tenant-alpha")
                                .header("X-AI4J-Roles", "TENANT_ADMIN,TENANT_OWNER")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"query\":\"REVOKABLE_EXCERPT_TOKEN_777\",\"topK\":3}"))
                        .andExpect(status().isForbidden())
                        .andReturn(),
                mvc.perform(get("/knowledge/datasets/ds-rbac/documents/doc-runbook")
                                .header("Authorization", "Bearer tok-alice-live")
                                .header("X-AI4J-Roles", "TENANT_ADMIN"))
                        .andExpect(status().isForbidden())
                        .andReturn(),
                mvc.perform(get("/knowledge/datasets/ds-rbac/documents/doc-runbook/versions/1")
                                .header("Authorization", "Bearer tok-alice-live")
                                .header("X-AI4J-Roles", "TENANT_OWNER"))
                        .andExpect(status().isForbidden())
                        .andReturn()
        }) {
            String body = denied.getResponse().getContentAsString();
            assertEquals("KNOWLEDGE_ACCESS_DENIED", mapper.readTree(body).get("code").asText());
            assertFalse(body.contains("REVOKABLE_EXCERPT_TOKEN_777"));
            assertFalse(body.contains("Secret Runbook"));
        }
    }

    @Test
    public void testDistillPreviewDesensitizationConfirmationAndNonDecisionInvariant() throws Exception {
        RagVersionedKnowledgeController controller = new RagVersionedKnowledgeController(
                new InMemoryDocumentVersionStore(), null, null, null, null);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();

        // Preview desensitizes secrets/emails/paths and declares REFERENCE_EVIDENCE_ONLY
        MvcResult previewRes = mvc.perform(post("/knowledge/distill/preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"datasetId\":\"ds-team\",\"sessionId\":\"sess-1\",\"question\":\"How to fix gateway auth?\",\"answer\":\"Rotate key sk-live9988776655443322 and email ops@corp.example\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String previewBody = previewRes.getResponse().getContentAsString();
        JsonNode previewJson = mapper.readTree(previewBody);
        assertFalse(previewJson.get("autoActivateDecision").asBoolean());
        assertEquals("REFERENCE_EVIDENCE_ONLY", previewJson.get("effectType").asText());
        assertEquals(2, previewJson.get("redactedItems").size());
        assertFalse(previewBody.contains("sk-live9988776655443322"));
        assertFalse(previewBody.contains("ops@corp.example"));

        // Commit without confirmed=true -> 400 CONFIRMATION_REQUIRED
        JsonNode unconfirmedJson = json(mvc.perform(post("/knowledge/distill/commit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"datasetId\":\"ds-team\",\"question\":\"How to fix gateway auth?\",\"answer\":\"Rotate key.\",\"targetScope\":\"PROJECT\",\"confirmed\":false}"))
                .andExpect(status().isBadRequest())
                .andReturn());
        assertEquals("CONFIRMATION_REQUIRED", unconfirmedJson.get("code").asText());

        // Project -> Personal leakage blocked when forbidGlobalMemory=true
        JsonNode leakJson = json(mvc.perform(post("/knowledge/distill/commit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"datasetId\":\"ds-personal\",\"question\":\"Q\",\"answer\":\"A\",\"sourceScope\":\"PROJECT\",\"targetScope\":\"PERSONAL\",\"confirmed\":true,\"forbidGlobalMemory\":true}"))
                .andExpect(status().isForbidden())
                .andReturn());
        assertEquals("PROJECT_SCOPE_ISOLATION_DENIED", leakJson.get("code").asText());

        // Confirmed commit succeeds as REFERENCE_EVIDENCE_ONLY (never auto-activating Decision)
        JsonNode commitJson = json(mvc.perform(post("/knowledge/distill/commit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"datasetId\":\"ds-team\",\"sessionId\":\"sess-1\",\"question\":\"How to fix gateway auth?\",\"answer\":\"Rotate credentials quarterly.\",\"targetScope\":\"PROJECT\",\"confirmed\":true}"))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals("PROJECT", commitJson.get("targetScope").asText());
        assertFalse(commitJson.get("autoActivateDecision").asBoolean());
        assertFalse(commitJson.get("decisionCreated").asBoolean());
        assertEquals("REFERENCE_EVIDENCE_ONLY", commitJson.get("effectType").asText());
    }

    @Test
    public void testRagRestControllerSearchAskAndAskAguiEnforceLiveHarnessAuthorizerRevocation() throws Exception {
        final AtomicBoolean allow = new AtomicBoolean(true);
        final AtomicInteger ragCalls = new AtomicInteger(0);

        HarnessAuthorizer liveAuthorizer = new HarnessAuthorizer() {
            @Override
            public AuthorizationDecision evaluate(AuthorizationRequest request) {
                return allow.get()
                        ? AuthorizationDecision.allow("ok")
                        : AuthorizationDecision.deny("KNOWLEDGE_ACCESS_DENIED", "revoked");
            }
        };
        AuthPrincipal principal = AuthPrincipal.builder().principalId("user-bob").tenantId("tenant-1").build();
        RagHarnessRbacBridge bridge = new RagHarnessRbacBridge(
                liveAuthorizer, Collections.singletonList(staticBearerProvider("tok-bob", principal)));
        RagWebRequestAuthorizer composed = RagRestSecuritySupport.composeAuthorizer(null, bridge);

        final RagResult secretResult = RagResult.builder()
                .query("secret")
                .context("SECRET_SNIPPET_XYZ")
                .citations(Collections.singletonList(RagCitation.builder()
                        .citationId("S1")
                        .documentId("doc-1")
                        .sourceName("Secret Doc")
                        .snippet("SECRET_CITATION_EXCERPT")
                        .build()))
                .build();

        IChatService stubChat = new IChatService() {
            private ChatCompletionResponse response() {
                Choice choice = new Choice();
                choice.setIndex(0);
                choice.setMessage(ChatMessage.withAssistant("SECRET_ANSWER_XYZ [S1]"));
                ChatCompletionResponse resp = new ChatCompletionResponse();
                resp.setChoices(Collections.singletonList(choice));
                return resp;
            }

            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) {
                return response();
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion chatCompletion) {
                return response();
            }

            @Override
            public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion chatCompletion, SseListener listener) {
                ragCalls.incrementAndGet();
            }

            @Override
            public void chatCompletionStream(ChatCompletion chatCompletion, SseListener listener) {
                ragCalls.incrementAndGet();
            }
        };

        RagPipeline pipeline = RagPipeline.builder()
                .ragService(q -> {
                    ragCalls.incrementAndGet();
                    return secretResult;
                })
                .chatService(stubChat)
                .defaultChatModel("test-model")
                .build();

        RagRestController controller = new RagRestController(
                pipeline, new RagProperties(), null, null, null, null, null,
                null, null, null, composed, null, null);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();

        // Active Bearer caller succeeds on /api/rag/search and /api/rag/ask
        mvc.perform(post("/api/rag/search")
                        .header("Authorization", "Bearer tok-bob")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"secret\",\"dataset\":\"ds-1\"}"))
                .andExpect(status().isOk());

        mvc.perform(post("/api/rag/ask")
                        .header("Authorization", "Bearer tok-bob")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"secret\",\"dataset\":\"ds-1\"}"))
                .andExpect(status().isOk());

        // Live revocation -> immediate 403 with ZERO leaked snippets/citations on /search, /ask, AND /ask/agui
        allow.set(false);
        int callsBeforeRevocation = ragCalls.get();
        for (MvcResult denied : new MvcResult[]{
                mvc.perform(post("/api/rag/search")
                                .header("Authorization", "Bearer tok-bob")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"query\":\"secret\",\"dataset\":\"ds-1\"}"))
                        .andExpect(status().isForbidden())
                        .andReturn(),
                mvc.perform(post("/api/rag/ask")
                                .header("Authorization", "Bearer tok-bob")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"query\":\"secret\",\"dataset\":\"ds-1\"}"))
                        .andExpect(status().isForbidden())
                        .andReturn(),
                mvc.perform(post("/api/rag/ask/agui")
                                .header("Authorization", "Bearer tok-bob")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"query\":\"secret\",\"dataset\":\"ds-1\"}"))
                        .andExpect(status().isForbidden())
                        .andReturn()
        }) {
            String body = denied.getResponse().getContentAsString();
            JsonNode deniedJson = mapper.readTree(body);
            assertEquals("KNOWLEDGE_ACCESS_DENIED", deniedJson.get("code").asText());
            assertEquals("access_denied", deniedJson.get("status").asText());
            assertFalse(body.contains("SECRET_SNIPPET_XYZ"));
            assertFalse(body.contains("SECRET_CITATION_EXCERPT"));
            assertFalse(body.contains("SECRET_ANSWER_XYZ"));
            assertFalse(body.contains("Secret Doc"));
        }
        assertEquals("Revoked /search, /ask, and /ask/agui must fail synchronously BEFORE invoking pipeline or SSE stream",
                callsBeforeRevocation, ragCalls.get());
    }
}
