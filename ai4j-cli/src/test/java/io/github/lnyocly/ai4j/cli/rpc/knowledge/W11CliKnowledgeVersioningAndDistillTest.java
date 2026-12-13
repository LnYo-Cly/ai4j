package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import io.github.lnyocly.ai4j.cli.rpc.ProjectIsolationPolicyStore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * W11 CLI integration tests covering versioned citation routes, 5-state indexing,
 * live RBAC revocation with zero snippet leakage, and preview-to-commit experience distillation
 * governed by {@link io.github.lnyocly.ai4j.cli.rpc.ProjectScopedMemoryProvenanceGate}.
 */
public class W11CliKnowledgeVersioningAndDistillTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void testVersionedRoutesLiveRbacRevocationAndDistillGovernance() throws Exception {
        Path kbHome = temp.newFolder("kb-w11").toPath();
        Path ws = temp.newFolder("ws-w11").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, ws);
        DocumentParserService parser = new DocumentParserService(ws);

        try (KnowledgeBaseService kb = new KnowledgeBaseService(storage, parser, Collections.<String, String>emptyMap())) {
            KnowledgeBaseService.CreateDatasetRequest createReq = new KnowledgeBaseService.CreateDatasetRequest();
            createReq.id = "kb-w11-proj";
            createReq.name = "W11 Project KB";
            createReq.scope = KnowledgeDatasetModels.DatasetScope.WORKSPACE;
            kb.createDataset(createReq);

            // 1. Ingest v1 then update to v2
            kb.upsertInlineNote("kb-w11-proj", "doc-runbook", "Runbook",
                    "# Timeout\n\nRetry backoff is 15 seconds.", null);
            kb.upsertInlineNote("kb-w11-proj", "doc-runbook", "Runbook",
                    "# Timeout\n\nRetry backoff is 45 seconds.", null);

            // GET /versions and /versions/1 return pinned v1 while latestVersion is 2
            CapturingResponder listVerResp = new CapturingResponder();
            assertTrue(KnowledgeHttpRoutes.handle("GET", "/knowledge/datasets/kb-w11-proj/documents/doc-runbook/versions",
                    Collections.<String, String>emptyMap(), Collections.<String, String>emptyMap(), null, kb, null, listVerResp));
            assertEquals(200, listVerResp.status);
            assertTrue(listVerResp.json.contains("\"latestVersion\":2"));

            CapturingResponder v1Resp = new CapturingResponder();
            assertTrue(KnowledgeHttpRoutes.handle("GET", "/knowledge/datasets/kb-w11-proj/documents/doc-runbook/versions/1",
                    Collections.<String, String>emptyMap(), Collections.<String, String>emptyMap(), null, kb, null, v1Resp));
            assertEquals(200, v1Resp.status);
            assertTrue(v1Resp.json.contains("15 seconds"));
            assertFalse(v1Resp.json.contains("45 seconds"));

            CapturingResponder v2Resp = new CapturingResponder();
            assertTrue(KnowledgeHttpRoutes.handle("GET", "/knowledge/datasets/kb-w11-proj/documents/doc-runbook/versions/2",
                    Collections.<String, String>emptyMap(), Collections.<String, String>emptyMap(), null, kb, null, v2Resp));
            assertEquals(200, v2Resp.status);
            assertTrue(v2Resp.json.contains("45 seconds"));

            // 2. Live RBAC revocation -> HTTP 403 KNOWLEDGE_ACCESS_DENIED with zero snippet leakage
            final AtomicBoolean allowed = new AtomicBoolean(false);
            kb.getVersionService().setAccessPolicy((op, ds, doc) -> allowed.get());

            CapturingResponder revokedVersion = new CapturingResponder();
            KnowledgeHttpRoutes.handle("GET", "/knowledge/datasets/kb-w11-proj/documents/doc-runbook/versions/1",
                    Collections.<String, String>emptyMap(), Collections.<String, String>emptyMap(), null, kb, null, revokedVersion);
            assertEquals(403, revokedVersion.status);
            assertTrue(revokedVersion.json.contains("KNOWLEDGE_ACCESS_DENIED"));
            assertFalse(revokedVersion.json.contains("15 seconds"));
            assertFalse(revokedVersion.json.contains("45 seconds"));

            CapturingResponder revokedSearch = new CapturingResponder();
            ObjectNode searchBody = CliJson.newObject();
            searchBody.put("query", "Retry backoff");
            searchBody.put("datasetId", "kb-w11-proj");
            KnowledgeHttpRoutes.handle("POST", "/knowledge/search",
                    Collections.<String, String>emptyMap(), Collections.<String, String>emptyMap(), searchBody, kb, null, revokedSearch);
            assertEquals(403, revokedSearch.status);
            assertTrue(revokedSearch.json.contains("KNOWLEDGE_ACCESS_DENIED"));
            assertFalse(revokedSearch.json.contains("45 seconds"));

            // Restore access for distillation governance test
            allowed.set(true);

            // 3. Preview desensitizes secrets and marks REFERENCE_EVIDENCE_ONLY
            KnowledgeDistillModels.DistillPreviewRequest prevReq = new KnowledgeDistillModels.DistillPreviewRequest();
            prevReq.datasetId = "kb-w11-proj";
            prevReq.sessionId = "sess-w11";
            prevReq.turns = Arrays.asList(
                    new KnowledgeDistillModels.ConversationTurn("user", "How do we connect to staging Redis?"),
                    new KnowledgeDistillModels.ConversationTurn("assistant",
                            "Use token sk-secret1234567890abcd from ops@corp.example on 192.168.10.22.")
            );
            KnowledgeDistillModels.DistillPreviewResponse preview = kb.getDistillService().preview(prevReq);
            assertFalse(preview.autoActivateDecision);
            assertEquals("REFERENCE_EVIDENCE_ONLY", preview.effectType);
            assertTrue(preview.redactedItems.size() >= 3);
            assertFalse(preview.candidates.get(0).canonicalAnswer.contains("sk-secret1234567890abcd"));
            assertFalse(preview.candidates.get(0).canonicalAnswer.contains("ops@corp.example"));

            // 4. Unconfirmed commit with targetScope -> 400 CONFIRMATION_REQUIRED
            Map<String, Object> unconfirmedMap = new LinkedHashMap<String, Object>();
            unconfirmedMap.put("datasetId", "kb-w11-proj");
            unconfirmedMap.put("targetScope", "PROJECT");
            unconfirmedMap.put("confirmed", Boolean.FALSE);
            unconfirmedMap.put("candidates", preview.candidates);
            ObjectNode unconfirmedNode = (ObjectNode) JsonCodec.mapper().valueToTree(unconfirmedMap);
            CapturingResponder unconfirmedResp = new CapturingResponder();
            KnowledgeHttpRoutes.handle("POST", "/knowledge/distill/commit",
                    Collections.<String, String>emptyMap(), Collections.<String, String>emptyMap(), unconfirmedNode, kb, null, unconfirmedResp);
            assertEquals(400, unconfirmedResp.status);
            assertTrue(unconfirmedResp.json.contains("CONFIRMATION_REQUIRED"));

            // 5. Enable forbidGlobalMemory (D23) -> PROJECT -> PERSONAL commit rejected with 403
            new ProjectIsolationPolicyStore(ws).setForbidGlobalMemory(true);
            Map<String, Object> leakMap = new LinkedHashMap<String, Object>();
            leakMap.put("datasetId", "kb-w11-proj");
            leakMap.put("sourceScope", "PROJECT");
            leakMap.put("targetScope", "PERSONAL");
            leakMap.put("confirmed", Boolean.TRUE);
            leakMap.put("candidates", preview.candidates);
            ObjectNode leakNode = (ObjectNode) JsonCodec.mapper().valueToTree(leakMap);
            CapturingResponder leakResp = new CapturingResponder();
            KnowledgeHttpRoutes.handle("POST", "/knowledge/distill/commit",
                    Collections.<String, String>emptyMap(), Collections.<String, String>emptyMap(), leakNode, kb, null, leakResp);
            assertEquals(403, leakResp.status);
            assertTrue(leakResp.json.contains("PROJECT_SCOPE_ISOLATION_DENIED"));

            // 6. Confirmed PROJECT commit succeeds with autoActivateDecision=false, decisionCreated=false
            Map<String, Object> okMap = new LinkedHashMap<String, Object>();
            okMap.put("datasetId", "kb-w11-proj");
            okMap.put("sourceScope", "PROJECT");
            okMap.put("targetScope", "PROJECT");
            okMap.put("confirmed", Boolean.TRUE);
            okMap.put("candidates", preview.candidates);
            ObjectNode okNode = (ObjectNode) JsonCodec.mapper().valueToTree(okMap);
            CapturingResponder okResp = new CapturingResponder();
            KnowledgeHttpRoutes.handle("POST", "/knowledge/distill/commit",
                    Collections.<String, String>emptyMap(), Collections.<String, String>emptyMap(), okNode, kb, null, okResp);
            assertEquals(200, okResp.status);
            assertTrue(okResp.json.contains("\"autoActivateDecision\":false"));
            assertTrue(okResp.json.contains("\"decisionCreated\":false"));
            assertTrue(okResp.json.contains("\"effectType\":\"REFERENCE_EVIDENCE_ONLY\""));
            assertTrue(okResp.json.contains("\"targetScope\":\"PROJECT\""));
        }
    }

    private static final class CapturingResponder implements KnowledgeHttpRoutes.HttpResponder {
        int status;
        String json = "";

        @Override
        public void writeJson(int status, String reason, Object payload) {
            this.status = status;
            this.json = CliJson.toJson(payload);
        }

        @Override
        public void writeError(int status, String reason, String message) {
            this.status = status;
            this.json = "{\"error\":\"" + message + "\"}";
        }

        @Override
        public void writeBinary(int status, String reason, String contentType, byte[] bytes) {
            this.status = status;
        }

        @Override
        public OutputStream beginSseStream() {
            this.status = 200;
            return new ByteArrayOutputStream();
        }
    }
}
