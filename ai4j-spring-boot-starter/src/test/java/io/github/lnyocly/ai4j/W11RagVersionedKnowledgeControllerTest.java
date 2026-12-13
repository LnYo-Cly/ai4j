package io.github.lnyocly.ai4j;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationDecision;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.pipeline.RagPipeline;
import io.github.lnyocly.ai4j.rag.version.InMemoryDocumentVersionStore;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import org.junit.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * W11 Spring WebMVC tests verifying T18 (versioned citations + 5-state indexing) and
 * T19 (live HarnessAuthorizer RBAC revocation with zero snippet leakage + preview-to-commit
 * experience distillation with explicit confirmation and Non-Decision invariant).
 */
public class W11RagVersionedKnowledgeControllerTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode json(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString());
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

        InMemoryDocumentVersionStore store = new InMemoryDocumentVersionStore();
        RagVersionedKnowledgeController controller = new RagVersionedKnowledgeController(
                store, null, null, null, new RagHarnessRbacBridge(liveAuthorizer));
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
    public void testRagRestControllerSearchEnforcesLiveReadRevocation() throws Exception {
        final AtomicBoolean allow = new AtomicBoolean(false);
        RagWebRequestAuthorizer revokingAuthorizer = new RagWebRequestAuthorizer() {
            @Override
            public FilterExpression resolveFilter() {
                return null;
            }

            @Override
            public boolean canRead(String operation, String dataset, String resourceId) {
                return allow.get();
            }
        };
        RagPipeline pipeline = RagPipeline.builder()
                .ragService(q -> RagResult.builder().query(q.getQuery()).context("SECRET_SNIPPET").build())
                .build();
        RagRestController controller = new RagRestController(
                pipeline, new RagProperties(), null, null, null, null, null,
                null, null, null, revokingAuthorizer, null, null);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();

        MvcResult denied = mvc.perform(post("/api/rag/search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"secret\",\"dataset\":\"ds-1\"}"))
                .andExpect(status().isForbidden())
                .andReturn();
        String body = denied.getResponse().getContentAsString();
        JsonNode deniedJson = mapper.readTree(body);
        assertEquals("KNOWLEDGE_ACCESS_DENIED", deniedJson.get("code").asText());
        assertFalse(body.contains("SECRET_SNIPPET"));
        assertTrue(body.contains("access_denied"));
    }
}
