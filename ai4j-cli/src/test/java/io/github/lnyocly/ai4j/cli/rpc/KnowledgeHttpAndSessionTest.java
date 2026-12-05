package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.rag.RagTool;
import io.github.lnyocly.ai4j.agent.rag.TabularQueryTool;
import io.github.lnyocly.ai4j.agent.rag.VisionInspectTool;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeBaseService;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeDatasetModels;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeStorageContext;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.RagModelsConfig;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.RemoteRagConnector;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAsset;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * End-to-end tests covering:
 * - RuntimeSettingsStore backward-compatible ragModels config
 * - Dual-track KnowledgeSessionBinder (native RagToolset vs PRE_RETRIEVE vs external ACP [S1] injection)
 * - Mock remote /api/rag connector with Bearer token, asset fetch, and readOnly enforcement
 * - Live Ai4jHttpDaemonServer /api/knowledge/** REST + SSE routes
 */
public class KnowledgeHttpAndSessionTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void testRuntimeSettingsStoreRagModelsBackwardCompatible() throws Exception {
        Path settingsFile = temp.newFolder("settings-dir").toPath().resolve("settings.json");
        // Write legacy settings.json with NO ragModels section
        Files.write(settingsFile, "{\"revision\":3,\"values\":{\"general\":{\"theme\":\"dark\"}}}".getBytes(StandardCharsets.UTF_8));

        RuntimeSettingsStore store = new RuntimeSettingsStore(settingsFile);
        RagModelsConfig initial = store.getRagModelsConfig();
        assertFalse(initial.isEmbeddingConfigured());
        assertFalse(initial.isRerankerConfigured());

        Map<String, Object> patch = new LinkedHashMap<String, Object>();
        Map<String, Object> emb = new LinkedHashMap<String, Object>();
        emb.put("provider", "openai");
        emb.put("model", "text-embedding-3-small");
        emb.put("baseUrl", "https://api.openai.com/");
        emb.put("apiKeyRef", "${OPENAI_API_KEY}");
        emb.put("dimensions", Integer.valueOf(1536));
        patch.put("embedding", emb);

        Map<String, Object> rr = new LinkedHashMap<String, Object>();
        rr.put("enabled", Boolean.TRUE);
        rr.put("provider", "jina");
        rr.put("model", "jina-reranker-v2-base-multilingual");
        patch.put("reranker", rr);

        store.updateSection("ragModels", patch);

        // Reload fresh from disk and verify persistence
        RuntimeSettingsStore reloaded = new RuntimeSettingsStore(settingsFile);
        RagModelsConfig cfg = reloaded.getRagModelsConfig();
        assertTrue(cfg.isEmbeddingConfigured());
        assertEquals("text-embedding-3-small", cfg.getEmbedding().getModel());
        assertEquals(Integer.valueOf(1536), cfg.getEmbedding().getDimensions());
        assertTrue(cfg.isRerankerConfigured());
        assertEquals("jina-reranker-v2-base-multilingual", cfg.getReranker().getModel());
        assertEquals("dark", reloaded.getString("general", "theme", "light"));
    }

    /**
     * Negative Control #5a + Native Dual-Track Session Binder:
     * - Native TOOL_AUTO exposes RagToolset (knowledge_search, knowledge_read_more, tabular_query, inspect_image)
     * - External ACP automatically injects grounded [S1] context & emits knowledge.citations metadata
     */
    @Test
    public void testSessionBinderNativeRagToolsetAndExternalAcpInjection() throws Exception {
        Path kbHome = temp.newFolder("kb-sess").toPath();
        Path workspace = temp.newFolder("ws-sess").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, workspace);
        DocumentParserService parser = new DocumentParserService(workspace);
        try (KnowledgeBaseService kb = new KnowledgeBaseService(storage, parser, Collections.<String, String>emptyMap())) {
            KnowledgeBaseService.CreateDatasetRequest createReq = new KnowledgeBaseService.CreateDatasetRequest();
            createReq.name = "Ops & Metrics";
            createReq.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            KnowledgeDatasetModels.DatasetView ds = kb.createDataset(createReq);

            kb.upsertInlineNote(ds.id, "note-retry", "Retry Policy",
                    "# Retry Policy\n\nCircuit breaker opens after 5 consecutive timeouts and cools down for 30 seconds.",
                    null);
            kb.uploadDocument(ds.id, "sales.csv", "Q1 Sales", "doc-csv",
                    "region,revenue\nAPAC,120\nEMEA,80\nAPAC,30\n", null, "text/csv");
            storage.getPersonalStores().mediaStore.save(MediaAsset.builder()
                    .assetId("img-arch-1")
                    .dataset(ds.id)
                    .documentId("note-retry")
                    .mimeType("image/png")
                    .caption("System Architecture Diagram")
                    .bytes(new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47})
                    .build());

            KnowledgeSessionBinder binder = new KnowledgeSessionBinder(kb);
            binder.setMount("sess-native-1", Collections.singletonList(ds.id), KnowledgeDatasetModels.SessionRetrievalMode.TOOL_AUTO);
            assertTrue(binder.isToolAutoActive("sess-native-1"));

            // 1. Verify RagToolset exposes knowledge_search, knowledge_read_more, tabular_query, inspect_image
            AgentToolRegistry reg = binder.createToolRegistry(() -> "sess-native-1");
            List<String> toolNames = new ArrayList<String>();
            for (Object obj : reg.getTools()) {
                JsonNode n = CliJson.parseObjectOrNull(CliJson.toJson(obj));
                if (n != null && n.has("function")) {
                    toolNames.add(n.get("function").get("name").asText());
                }
            }
            assertTrue(toolNames.contains(RagTool.DEFAULT_TOOL_NAME));
            assertTrue(toolNames.contains(io.github.lnyocly.ai4j.agent.rag.KnowledgeGrepTool.DEFAULT_TOOL_NAME));
            assertTrue(toolNames.contains(TabularQueryTool.DEFAULT_TOOL_NAME));
            assertTrue(toolNames.contains(VisionInspectTool.DEFAULT_TOOL_NAME));

            final List<Map<String, Object>> emittedEvents = new ArrayList<Map<String, Object>>();
            ToolExecutor exec = binder.createToolExecutor(() -> "sess-native-1", (type, data) -> {
                Map<String, Object> ev = new LinkedHashMap<String, Object>();
                ev.put("type", type);
                ev.put("data", data);
                emittedEvents.add(ev);
            });

            // Execute knowledge_grep for exact literal matching alongside RAG
            String grepOut = exec.execute(AgentToolCall.builder()
                    .name(io.github.lnyocly.ai4j.agent.rag.KnowledgeGrepTool.DEFAULT_TOOL_NAME)
                    .arguments("{\"pattern\":\"5 consecutive timeouts\",\"fixed_strings\":true}")
                    .build());
            assertTrue(grepOut.contains("[S1]"));
            assertTrue(grepOut.contains("Circuit breaker"));
            assertTrue(grepOut.contains("note-retry"));

            // Execute knowledge_search
            String searchOut = exec.execute(AgentToolCall.builder()
                    .name(RagTool.DEFAULT_TOOL_NAME)
                    .arguments("{\"query\":\"circuit breaker cooldown\"}")
                    .build());
            assertTrue(searchOut.contains("[S1]"));
            assertTrue(searchOut.contains("30 seconds"));
            assertFalse(emittedEvents.isEmpty());
            assertEquals(KnowledgeSessionBinder.EVENT_KNOWLEDGE_CITATIONS, emittedEvents.get(0).get("type"));

            // Execute tabular_query on uploaded CSV
            String tableOut = exec.execute(AgentToolCall.builder()
                    .name(TabularQueryTool.DEFAULT_TOOL_NAME)
                    .arguments("{\"action\":\"query\",\"table\":\"sales.csv\",\"group_by\":[\"region\"],\"aggregations\":[{\"op\":\"sum\",\"column\":\"revenue\",\"alias\":\"total\"}]}")
                    .build());
            assertTrue(tableOut.contains("APAC"));
            assertTrue(tableOut.contains("150"));

            // Execute inspect_image
            String imgOut = exec.execute(AgentToolCall.builder()
                    .name(VisionInspectTool.DEFAULT_TOOL_NAME)
                    .arguments("{\"asset_id\":\"img-arch-1\",\"question\":\"What diagram is this?\"}")
                    .build());
            assertTrue(imgOut.contains("System Architecture Diagram"));
            assertTrue(imgOut.contains("/api/knowledge/assets/" + ds.id + "/img-arch-1"));

            // 2. External ACP session automatically injects [S1] grounded context + emits citation metadata
            emittedEvents.clear();
            binder.setMount("acp-session-9", Collections.singletonList(ds.id), KnowledgeDatasetModels.SessionRetrievalMode.TOOL_AUTO);
            String enrichedAcp = binder.enrichExternalAcpPrompt(
                    "acp-session-9",
                    "What is the circuit breaker cooldown?",
                    (type, data) -> {
                        Map<String, Object> ev = new LinkedHashMap<String, Object>();
                        ev.put("type", type);
                        ev.put("data", data);
                        emittedEvents.add(ev);
                    });
            assertTrue(enrichedAcp.contains("<knowledge_context mode=\"acp_pre_retrieve\""));
            assertTrue(enrichedAcp.contains("[S1]"));
            assertTrue(enrichedAcp.contains("30 seconds"));
            assertEquals(1, emittedEvents.size());
            assertEquals(KnowledgeSessionBinder.EVENT_KNOWLEDGE_CITATIONS, emittedEvents.get(0).get("type"));
            @SuppressWarnings("unchecked")
            Map<String, Object> evData = (Map<String, Object>) emittedEvents.get(0).get("data");
            assertEquals(Boolean.TRUE, evData.get("externalAcp"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> citations = (List<Map<String, Object>>) evData.get("citations");
            assertFalse(citations.isEmpty());
            assertEquals("S1", citations.get(0).get("citationId"));
            assertNotNull(citations.get(0).get("startOffset"));
        }
    }

    /**
     * Negative Control #5b:
     * Mock remote /api/rag server verifying Bearer token transmission, search + RagTrace parsing,
     * binary asset proxy, and readOnly write rejection.
     */
    @Test
    public void testRemoteRagConnectorSearchAssetAndReadOnlyGuard() throws Exception {
        final AtomicReference<String> seenSearchAuth = new AtomicReference<String>();
        final AtomicReference<String> seenAssetAuth = new AtomicReference<String>();
        final byte[] pngBytes = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};

        try (ServerSocket mockServer = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))) {
            final int port = mockServer.getLocalPort();
            Thread serverThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (!mockServer.isClosed()) {
                        try (Socket client = mockServer.accept()) {
                            BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                            String reqLine = reader.readLine();
                            if (reqLine == null) continue;
                            String auth = null;
                            int contentLength = 0;
                            String line;
                            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                                int colon = line.indexOf(':');
                                if (colon > 0) {
                                    String k = line.substring(0, colon).trim().toLowerCase();
                                    String v = line.substring(colon + 1).trim();
                                    if ("authorization".equals(k)) auth = v;
                                    if ("content-length".equals(k)) contentLength = Integer.parseInt(v);
                                }
                            }
                            if (contentLength > 0) {
                                char[] bodyBuf = new char[contentLength];
                                int read = 0;
                                while (read < contentLength) {
                                    int n = reader.read(bodyBuf, read, contentLength - read);
                                    if (n < 0) break;
                                    read += n;
                                }
                            }
                            OutputStream out = client.getOutputStream();
                            if (reqLine.startsWith("POST /api/rag/search")) {
                                seenSearchAuth.set(auth);
                                String respJson = "{\"query\":\"sla\",\"hits\":[{\"id\":\"r-c1\",\"documentId\":\"corp-doc-1\",\"sourceName\":\"CorpSLA.pdf\",\"score\":0.92,\"content\":\"Enterprise SLA guarantees 99.95% uptime.\",\"charStart\":0,\"charEnd\":40}],\"confidenceStatus\":\"AMBIGUOUS_ENTITIES\",\"candidateEntities\":[\"SLA-Gold\",\"SLA-Silver\"],\"trace\":{\"retrieveDurationMs\":12,\"totalDurationMs\":15}}";
                                byte[] b = respJson.getBytes(StandardCharsets.UTF_8);
                                out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + b.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                                out.write(b);
                                out.flush();
                            } else if (reqLine.startsWith("GET /api/rag/assets/fig-99")) {
                                seenAssetAuth.set(auth);
                                out.write(("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: " + pngBytes.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                                out.write(pngBytes);
                                out.flush();
                            } else {
                                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.UTF_8));
                                out.flush();
                            }
                        } catch (IOException ignored) {
                            break;
                        }
                    }
                }
            }, "mock-remote-rag");
            serverThread.setDaemon(true);
            serverThread.start();

            Path kbHome = temp.newFolder("kb-remote").toPath();
            Path workspace = temp.newFolder("ws-remote").toPath();
            Map<String, String> env = Collections.singletonMap("TEST_CORP_RAG_TOKEN", "corp-secret-token");
            try (KnowledgeBaseService kb = new KnowledgeBaseService(
                    new KnowledgeStorageContext(kbHome, workspace), new DocumentParserService(workspace), env)) {
                KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
                req.id = "corp-wiki";
                req.name = "Corporate Wiki";
                req.scope = KnowledgeDatasetModels.DatasetScope.REMOTE;
                req.persistToManifest = true;
                KnowledgeDatasetModels.RemoteConfig rc = new KnowledgeDatasetModels.RemoteConfig();
                rc.endpointUrl = "http://127.0.0.1:" + port + "/api/rag";
                rc.remoteDataset = "engineering";
                rc.authEnvVar = "${TEST_CORP_RAG_TOKEN}";
                rc.readOnly = true;
                req.remote = rc;
                KnowledgeDatasetModels.DatasetView ds = kb.createDataset(req);
                assertTrue(ds.readOnly);

                // Search remote dataset
                KnowledgeDatasetModels.SearchRequest sr = new KnowledgeDatasetModels.SearchRequest();
                sr.query = "Enterprise SLA uptime";
                sr.datasetIds = Collections.singletonList(ds.id);
                KnowledgeDatasetModels.SearchResponse res = kb.search(sr);
                assertEquals("Bearer corp-secret-token", seenSearchAuth.get());
                assertEquals(1, res.hits.size());
                assertEquals("S1", res.hits.get(0).citationId);
                assertTrue(res.hits.get(0).content.contains("99.95%"));
                assertEquals(RagConfidenceStatus.AMBIGUOUS_ENTITIES, res.confidenceStatus);
                assertEquals(2, res.candidateEntities.size());
                assertTrue(res.candidateEntities.contains("SLA-Gold"));
                assertTrue(res.candidateEntities.contains("SLA-Silver"));
                assertNotNull(res.trace);

                // Proxy remote asset
                RemoteRagConnector.RemoteAsset asset = kb.loadAsset(ds.id, "fig-99");
                assertNotNull(asset);
                assertEquals("Bearer corp-secret-token", seenAssetAuth.get());
                assertEquals("image/png", asset.contentType);
                assertArrayEquals(pngBytes, asset.bytes);

                // Read-only remote dataset refuses writes
                try {
                    kb.upsertInlineNote(ds.id, "n1", "Blocked", "Should fail", null);
                    fail("Expected read-only remote dataset to reject write");
                } catch (IllegalStateException expected) {
                    assertTrue(expected.getMessage().contains("read-only"));
                }
            }
        }
    }

    @Test
    public void testHttpDaemonKnowledgeRestAndSseRoutes() throws Exception {
        Path kbHome = temp.newFolder("kb-http-home").toPath();
        Path workspace = temp.newFolder("ws-http").toPath();
        String prevProp = System.getProperty("ai4j.knowledge.home");
        System.setProperty("ai4j.knowledge.home", kbHome.toString());
        try (Ai4jHttpDaemonServer server = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, "test-token", workspace,
                Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null,
                ApprovalMode.SAFE, true, false, true, null)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getPort();

            // 1. GET presets
            HttpResp presets = http("GET", base + "/api/knowledge/presets", "test-token", null);
            assertEquals(200, presets.status);
            assertTrue(presets.body.contains("AUTO_ROUTING"));
            assertTrue(presets.body.contains("TECH_DOC"));

            // 2. POST create dataset
            HttpResp created = http("POST", base + "/api/knowledge/datasets", "test-token",
                    "{\"name\":\"HTTP Test KB\",\"scope\":\"PERSONAL\"}");
            assertEquals(201, created.status);
            ObjectNode createdObj = CliJson.parseObject(created.body.getBytes(StandardCharsets.UTF_8));
            String dsId = createdObj.get("id").asText();
            assertNotNull(dsId);

            // 3. POST inline note
            HttpResp noteResp = http("POST", base + "/api/knowledge/datasets/" + dsId + "/notes", "test-token",
                    "{\"documentId\":\"note-http\",\"title\":\"HTTP Note\",\"content\":\"# HTTP Guide\\n\\nSSE streaming returns live progress events during shadow reindex.\"}");
            assertEquals(201, noteResp.status);

            // 4. GET document detail with offsets
            HttpResp detailResp = http("GET", base + "/api/knowledge/datasets/" + dsId + "/documents/note-http", "test-token", null);
            assertEquals(200, detailResp.status);
            assertTrue(detailResp.body.contains("startOffset"));
            assertTrue(detailResp.body.contains("normalizedContent"));

            // 5. POST live preview (non-mutating)
            HttpResp previewResp = http("POST", base + "/api/knowledge/datasets/" + dsId + "/preview", "test-token",
                    "{\"documentId\":\"note-http\",\"preset\":\"TECH_DOC\"}");
            assertEquals(200, previewResp.status);
            assertTrue(previewResp.body.contains("\"chunks\""));

            // 6. POST search with RagTrace
            HttpResp searchResp = http("POST", base + "/api/knowledge/search", "test-token",
                    "{\"query\":\"SSE streaming shadow reindex\",\"datasetIds\":[\"" + dsId + "\"]}");
            assertEquals(200, searchResp.status);
            assertTrue(searchResp.body.contains("\"citationId\":\"S1\""));
            assertTrue(searchResp.body.contains("\"trace\""));

            // 7. PATCH dataset ingestion profile -> triggers reindexRequired
            HttpResp patchResp = http("PATCH", base + "/api/knowledge/datasets/" + dsId, "test-token",
                    "{\"preset\":\"TECH_DOC\"}");
            assertEquals(200, patchResp.status);
            assertTrue(patchResp.body.contains("\"reindexRequired\":true"));

            // 8. POST reindex?stream=true -> SSE stream
            HttpResp reindexSse = http("POST", base + "/api/knowledge/datasets/" + dsId + "/reindex?stream=true", "test-token", "{}");
            assertEquals(200, reindexSse.status);
            assertTrue(reindexSse.body.contains("event: progress"));
            assertTrue(reindexSse.body.contains("event: done"));

            // 9. PUT & GET session mount
            HttpResp mountPut = http("PUT", base + "/api/knowledge/sessions/s-http-1/mount", "test-token",
                    "{\"mountedDatasetIds\":[\"" + dsId + "\"],\"retrievalMode\":\"PRE_RETRIEVE\"}");
            assertEquals(200, mountPut.status);
            HttpResp mountGet = http("GET", base + "/api/knowledge/sessions/s-http-1/mount", "test-token", null);
            assertEquals(200, mountGet.status);
            assertTrue(mountGet.body.contains("PRE_RETRIEVE"));
            assertTrue(mountGet.body.contains(dsId));

            // 10. DELETE document and dataset
            assertEquals(200, http("DELETE", base + "/api/knowledge/datasets/" + dsId + "/documents/note-http", "test-token", null).status);
            assertEquals(200, http("DELETE", base + "/api/knowledge/datasets/" + dsId, "test-token", null).status);
        } finally {
            if (prevProp == null) {
                System.clearProperty("ai4j.knowledge.home");
            } else {
                System.setProperty("ai4j.knowledge.home", prevProp);
            }
        }
    }

    /**
     * Regression test for F-02 & N-01:
     * HarnessRuntimeOrchestrator MUST resolve external ACP pre-retrieval mounts and citation event
     * sessionId from the active Studio session supplier (NOT an ephemeral ACP subprocess session ID),
     * and local media assets MUST NOT leak across different datasets in the same scope.
     */
    @Test
    public void testHarnessOrchestratorAcpUsesActiveStudioSessionAndAssetIsolation() throws Exception {
        Path kbHome = temp.newFolder("kb-f02").toPath();
        Path workspace = temp.newFolder("ws-f02").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, workspace);
        DocumentParserService parser = new DocumentParserService(workspace);
        try (KnowledgeBaseService kb = new KnowledgeBaseService(storage, parser, Collections.<String, String>emptyMap())) {
            KnowledgeBaseService.CreateDatasetRequest reqA = new KnowledgeBaseService.CreateDatasetRequest();
            reqA.name = "Studio Mounted KB";
            reqA.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            KnowledgeDatasetModels.DatasetView dsA = kb.createDataset(reqA);

            KnowledgeBaseService.CreateDatasetRequest reqB = new KnowledgeBaseService.CreateDatasetRequest();
            reqB.name = "Other KB";
            reqB.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            KnowledgeDatasetModels.DatasetView dsB = kb.createDataset(reqB);

            kb.upsertInlineNote(dsA.id, "note-failover", "Failover Guide",
                    "# Failover\n\nPrimary failover requires draining traffic for 45 seconds before promotion.", null);
            storage.getPersonalStores().mediaStore.save(MediaAsset.builder()
                    .assetId("img-only-a")
                    .dataset(dsA.id)
                    .documentId("note-failover")
                    .mimeType("image/png")
                    .bytes(new byte[]{1, 2, 3, 4})
                    .build());

            // N-01: asset belonging to dsA is readable from dsA, NOT from dsB
            assertNotNull(kb.loadAsset(dsA.id, "img-only-a"));
            assertNull(kb.loadAsset(dsB.id, "img-only-a"));

            // F-02: Mount dsA strictly on the active Studio session ID (no _default mount!)
            KnowledgeSessionBinder binder = new KnowledgeSessionBinder(kb);
            binder.setMount("studio-session-42", Collections.singletonList(dsA.id),
                    KnowledgeDatasetModels.SessionRetrievalMode.TOOL_AUTO);

            final AtomicReference<String> activeStudioSession = new AtomicReference<String>("studio-session-42");
            final List<Map<String, Object>> emitted = new ArrayList<Map<String, Object>>();
            HarnessRuntimeOrchestrator orchestrator = new HarnessRuntimeOrchestrator(
                    workspace, null, () -> null, () -> "gpt-4o", null, null);
            try {
                orchestrator.setKnowledgeSessionBinder(binder, activeStudioSession::get, (type, data) -> {
                    Map<String, Object> ev = new LinkedHashMap<String, Object>();
                    ev.put("type", type);
                    ev.put("data", data);
                    emitted.add(ev);
                });

                String enriched = orchestrator.enrichExternalAcpPromptForKnowledge("How long must failover drain traffic?");
                assertTrue(enriched.contains("<knowledge_context mode=\"acp_pre_retrieve\""));
                assertTrue(enriched.contains("[S1]"));
                assertTrue(enriched.contains("45 seconds"));
                assertEquals(1, emitted.size());
                assertEquals(KnowledgeSessionBinder.EVENT_KNOWLEDGE_CITATIONS, emitted.get(0).get("type"));
                @SuppressWarnings("unchecked")
                Map<String, Object> payload = (Map<String, Object>) emitted.get(0).get("data");
                assertEquals("studio-session-42", payload.get("sessionId"));

                // Switching active Studio session to an unmounted session must NOT inject dsA
                emitted.clear();
                activeStudioSession.set("studio-session-unmounted");
                String untouched = orchestrator.enrichExternalAcpPromptForKnowledge("How long must failover drain traffic?");
                assertEquals("How long must failover drain traffic?", untouched);
                assertTrue(emitted.isEmpty());
            } finally {
                orchestrator.shutdown();
            }
        }
    }

    private static HttpResp http(String method, String urlStr, String token, String jsonBody) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        try {
            if ("PATCH".equals(method)) {
                conn.setRequestMethod("POST");
                conn.setRequestProperty("X-HTTP-Method-Override", "PATCH");
                // Use raw socket for true PATCH since Java 8 HttpURLConnection rejects PATCH
                return rawSocketHttp(method, urlStr, token, jsonBody);
            }
            conn.setRequestMethod(method);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("X-AI4J-Token", token);
            if (jsonBody != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = conn.getResponseCode();
            InputStream in = status >= 200 && status < 400 ? conn.getInputStream() : conn.getErrorStream();
            return new HttpResp(status, readUtf8(in));
        } finally {
            conn.disconnect();
        }
    }

    private static HttpResp rawSocketHttp(String method, String urlStr, String token, String jsonBody) throws IOException {
        URL u = new URL(urlStr);
        byte[] payload = jsonBody == null ? new byte[0] : jsonBody.getBytes(StandardCharsets.UTF_8);
        try (Socket sock = new Socket(u.getHost(), u.getPort())) {
            sock.setSoTimeout(10000);
            String pathAndQuery = u.getPath() + (u.getQuery() == null ? "" : ("?" + u.getQuery()));
            StringBuilder req = new StringBuilder();
            req.append(method).append(' ').append(pathAndQuery).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(u.getHost()).append(':').append(u.getPort()).append("\r\n");
            req.append("X-AI4J-Token: ").append(token).append("\r\n");
            req.append("Content-Type: application/json; charset=UTF-8\r\n");
            req.append("Content-Length: ").append(payload.length).append("\r\n");
            req.append("Connection: close\r\n\r\n");
            OutputStream out = sock.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.UTF_8));
            out.write(payload);
            out.flush();
            String raw = readUtf8(sock.getInputStream());
            int split = raw.indexOf("\r\n\r\n");
            String headerBlock = split >= 0 ? raw.substring(0, split) : raw;
            String body = split >= 0 ? raw.substring(split + 4) : "";
            int sp1 = headerBlock.indexOf(' ');
            int sp2 = headerBlock.indexOf(' ', sp1 + 1);
            int status = Integer.parseInt(headerBlock.substring(sp1 + 1, sp2).trim());
            return new HttpResp(status, body);
        }
    }

    private static String readUtf8(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream c = in) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = c.read(buf)) >= 0) {
                if (n > 0) baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static final class HttpResp {
        final int status;
        final String body;
        HttpResp(int status, String body) { this.status = status; this.body = body; }
    }
}
