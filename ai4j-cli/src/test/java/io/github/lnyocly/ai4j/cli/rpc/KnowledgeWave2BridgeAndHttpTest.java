package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.cli.Ai4jCli;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.CliProtocol;
import io.github.lnyocly.ai4j.cli.command.CodeCommandOptions;
import io.github.lnyocly.ai4j.cli.factory.CodingCliAgentFactory;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeBaseService;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeDatasetModels;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeDistillModels;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeHttpRoutes;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeStorageContext;
import io.github.lnyocly.ai4j.coding.CodingAgent;
import io.github.lnyocly.ai4j.coding.CodingAgents;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Integration tests for Wave 2 (W2-1) bridge lifecycle, {@code setSessionTurnLoader},
 * V1 SSE pre-200 HTTP 404/400 validation + {@code /sync} client-disconnect cancellation,
 * and CLI / Serve help documentation.
 */
public class KnowledgeWave2BridgeAndHttpTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private String previousUserHome;
    private String previousKnowledgeHome;

    @Before
    public void isolateHome() throws Exception {
        previousUserHome = System.getProperty("user.home");
        previousKnowledgeHome = System.getProperty("ai4j.knowledge.home");
        System.setProperty("user.home", temp.newFolder("w2-user-home").toPath().toString());
        System.setProperty("ai4j.knowledge.home", temp.newFolder("w2-kb-home").toPath().toString());
    }

    @After
    public void restoreHome() {
        if (previousKnowledgeHome == null) {
            System.clearProperty("ai4j.knowledge.home");
        } else {
            System.setProperty("ai4j.knowledge.home", previousKnowledgeHome);
        }
        if (previousUserHome != null) {
            System.setProperty("user.home", previousUserHome);
        }
    }

    @Test
    public void testCliAndServeHelpIncludeKbMcpDoctorAndKnowledgeRoutes() {
        ByteArrayOutputStream cliOut = new ByteArrayOutputStream();
        ByteArrayOutputStream cliErr = new ByteArrayOutputStream();
        int cliRc = new Ai4jCli().run(
                new String[]{"help"},
                new ByteArrayInputStream(new byte[0]),
                cliOut,
                cliErr
        );
        assertEquals(0, cliRc);
        String cliHelp = new String(cliOut.toByteArray(), StandardCharsets.UTF_8);
        assertTrue("Ai4jCli Commands help must list kb-mcp", cliHelp.contains("  kb-mcp"));
        assertTrue("Ai4jCli Commands help must list doctor with Knowledge Base diagnostics",
                cliHelp.contains("  doctor") && cliHelp.contains("Knowledge Base"));

        ByteArrayOutputStream serveOut = new ByteArrayOutputStream();
        ByteArrayOutputStream serveErr = new ByteArrayOutputStream();
        int serveRc = new ServeCommand(Collections.<String, String>emptyMap(), new Properties(), temp.getRoot().toPath())
                .run(Collections.singletonList("--help"), serveOut, serveErr);
        assertEquals(0, serveRc);
        String serveHelp = new String(serveErr.toByteArray(), StandardCharsets.UTF_8);
        assertTrue("ServeCommand help must document /knowledge/* routes", serveHelp.contains("/knowledge/*"));
        assertTrue("ServeCommand help must document /doctor endpoint", serveHelp.contains("/doctor"));
    }

    @Test
    public void testSessionClearCompactDeleteCleanupAndDeleteDatasetMountPruning() throws Exception {
        Path ws = temp.newFolder("ws-w2-lifecycle").toPath();
        final List<String> capturedPrompts = new CopyOnWriteArrayList<String>();
        final AtomicReference<CountDownLatch> turnLatchRef = new AtomicReference<CountDownLatch>(new CountDownLatch(1));

        CodingCliAgentFactory fakeFactory = createFakeAgentFactory(ws, capturedPrompts,
                "Production timeout is 45 seconds with jittered exponential backoff.");

        try (TuiBridgeService bridge = new TuiBridgeService(
                ws, Collections.<String, String>emptyMap(), new Properties(),
                "openai", null, "mock-model", "test-key", "http://127.0.0.1:9/",
                ApprovalMode.SAFE, false, false,
                (g, r, l, tr, te) -> fakeFactory, null);
             AutoCloseable sub = bridge.subscribeEvents(ev -> {
                 if (ev != null && "turn.completed".equals(ev.getEvent())) {
                     turnLatchRef.get().countDown();
                 }
             })) {

            KnowledgeBaseService kb = bridge.getKnowledgeBaseService();
            KnowledgeSessionBinder binder = bridge.getKnowledgeSessionBinder();

            KnowledgeBaseService.CreateDatasetRequest dsReq = new KnowledgeBaseService.CreateDatasetRequest();
            dsReq.id = "ops-lifecycle";
            dsReq.name = "Ops Lifecycle KB";
            dsReq.scope = KnowledgeDatasetModels.DatasetScope.WORKSPACE;
            kb.createDataset(dsReq);
            kb.upsertInlineNote("ops-lifecycle", "doc-1", "Timeout Policy",
                    "# Timeout Policy\n\nProduction gateway timeout is 45 seconds.", null);

            // Mount on _default in PRE_RETRIEVE mode
            binder.setMount(KnowledgeSessionBinder.DEFAULT_SESSION_KEY,
                    Collections.singletonList("ops-lifecycle"),
                    KnowledgeDatasetModels.SessionRetrievalMode.PRE_RETRIEVE);

            // Turn 1: emits Wiki <system-reminder>
            bridge.handleRequest("session.prompt", CliJson.parseObject("{\"input\":\"What is gateway timeout?\"}"));
            assertTrue(turnLatchRef.get().await(15L, TimeUnit.SECONDS));
            assertEquals(1, capturedPrompts.size());
            assertTrue("Turn 1 must receive Wiki <system-reminder>", capturedPrompts.get(0).contains("<system-reminder>"));

            String liveSessionId = String.valueOf(bridge.buildSessionSnapshot().get("sessionId"));
            assertNotNull(liveSessionId);
            binder.setMount(liveSessionId, Collections.singletonList("ops-lifecycle"),
                    KnowledgeDatasetModels.SessionRetrievalMode.PRE_RETRIEVE);

            // Turn 2: repeat on same session suppresses duplicate Wiki <system-reminder>
            turnLatchRef.set(new CountDownLatch(1));
            bridge.handleRequest("session.prompt", CliJson.parseObject("{\"input\":\"Repeat timeout value\"}"));
            assertTrue(turnLatchRef.get().await(15L, TimeUnit.SECONDS));
            assertFalse("Turn 2 must suppress duplicate Wiki <system-reminder>",
                    capturedPrompts.get(1).contains("<system-reminder>"));

            // /compact resets observations so the post-compaction turn re-emits Wiki <system-reminder>
            bridge.handleRequest("session.compact", CliJson.newObject());
            turnLatchRef.set(new CountDownLatch(1));
            bridge.handleRequest("session.prompt", CliJson.parseObject("{\"input\":\"After compact timeout?\"}"));
            assertTrue(turnLatchRef.get().await(15L, TimeUnit.SECONDS));
            assertTrue("Post-compact turn must re-emit Wiki <system-reminder> after resetSessionObservations",
                    capturedPrompts.get(2).contains("<system-reminder>"));

            // session.clear clears _default mount & observations
            bridge.handleRequest("session.clear", CliJson.newObject());
            assertFalse("session.clear must remove stale _default mount",
                    binder.hasExplicitMount(KnowledgeSessionBinder.DEFAULT_SESSION_KEY));

            // session.delete removes the deleted session's explicit mount from memory & disk
            assertTrue("Deleted session still had explicit mount prior to delete", binder.hasExplicitMount(liveSessionId));
            bridge.handleRequest("session.delete",
                    CliJson.parseObject("{\"sessionId\":\"" + liveSessionId + "\"}"));
            assertFalse("session.delete must remove session mount", binder.hasExplicitMount(liveSessionId));

            // deleteDataset must prune datasetId from all active and persisted session mounts!
            binder.setMount("sess-ghost-check", Collections.singletonList("ops-lifecycle"),
                    KnowledgeDatasetModels.SessionRetrievalMode.TOOL_AUTO);
            assertTrue(binder.isToolAutoActive("sess-ghost-check"));

            assertTrue(kb.deleteDataset("ops-lifecycle"));
            KnowledgeDatasetModels.SessionMountConfig afterDelete = binder.getMount("sess-ghost-check");
            assertTrue("Deleted dataset must be removed from active session mount: " + afterDelete.mountedDatasetIds,
                    afterDelete.mountedDatasetIds.isEmpty());
            assertFalse("ToolAuto must turn off when sole mounted dataset is deleted",
                    binder.isToolAutoActive("sess-ghost-check"));

            // Reload fresh binder from disk to prove persisted session-mounts.json was also pruned
            KnowledgeSessionBinder reloadedBinder = new KnowledgeSessionBinder(kb);
            assertTrue("Persisted session-mounts.json must not retain deleted datasetId",
                    reloadedBinder.getMount("sess-ghost-check").mountedDatasetIds.isEmpty());
        }
    }

    @Test
    public void testTuiBridgeWiresSessionTurnLoaderForInMemorySessionDistillation() throws Exception {
        Path ws = temp.newFolder("ws-w2-distill").toPath();
        final List<String> capturedPrompts = new CopyOnWriteArrayList<String>();
        final CountDownLatch turnDone = new CountDownLatch(1);

        CodingCliAgentFactory fakeFactory = createFakeAgentFactory(ws, capturedPrompts,
                "Enable connection pool keepAlive=30s and set maxRetries=3 to prevent idle socket resets.");

        // noSession=true ensures zero persisted .ai4j/sessions files on disk -> proves live setSessionTurnLoader works!
        try (TuiBridgeService bridge = new TuiBridgeService(
                ws, Collections.<String, String>emptyMap(), new Properties(),
                "openai", null, "mock-model", "test-key", "http://127.0.0.1:9/",
                ApprovalMode.SAFE, true, false,
                (g, r, l, tr, te) -> fakeFactory, null);
             AutoCloseable sub = bridge.subscribeEvents(ev -> {
                 if (ev != null && "turn.completed".equals(ev.getEvent())) {
                     turnDone.countDown();
                 }
             })) {

            bridge.handleRequest("session.prompt",
                    CliJson.parseObject("{\"input\":\"How do we prevent idle socket resets in production?\"}"));
            assertTrue("Live turn must finish", turnDone.await(15L, TimeUnit.SECONDS));

            String liveSid = String.valueOf(bridge.buildSessionSnapshot().get("sessionId"));
            assertNotNull(liveSid);

            KnowledgeBaseService kb = bridge.getKnowledgeBaseService();
            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.id = "distill-target";
            req.name = "Distill Target";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            kb.createDataset(req);

            KnowledgeDistillModels.DistillPreviewRequest prevReq = new KnowledgeDistillModels.DistillPreviewRequest();
            prevReq.datasetId = "distill-target";
            prevReq.sessionId = liveSid;
            // Deliberately pass NO inline turns so KnowledgeDistillService MUST use TuiBridgeService's setSessionTurnLoader
            prevReq.turns = null;

            KnowledgeDistillModels.DistillPreviewResponse preview = kb.getDistillService().preview(prevReq);
            assertNotNull(preview);
            assertTrue("Expected at least 1 analyzed live turn via setSessionTurnLoader", preview.analyzedTurnCount >= 1);
            assertFalse("Expected extracted candidate(s) from live session turn", preview.candidates.isEmpty());
            assertTrue(preview.candidates.get(0).canonicalAnswer.contains("keepAlive=30s"));
        }
    }

    @Test
    public void testV1SyncAndReindexSsePreValidate404And400AndWireSyncDisconnectCancellation() throws Exception {
        Path ws = temp.newFolder("ws-w2-sse").toPath();
        String token = "w2-sse-token";
        try (Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null,
                ApprovalMode.SAFE, true, false, true, null)) {
            daemon.start();
            String base = daemon.getUrl();

            // 1. Missing dataset on V1 /sync?stream=true and /reindex?stream=true MUST return HTTP 404 (not 200 SSE!)
            HttpRes missingSync = postHttp(base + "/api/knowledge/datasets/missing-ds/sync?stream=true", token, "{}");
            assertEquals("Missing dataset /sync?stream=true must return 404 before SSE headers", 404, missingSync.status);
            assertFalse("Must not emit text/event-stream for 404", missingSync.contentType.contains("text/event-stream"));

            HttpRes missingReindex = postHttp(base + "/api/knowledge/datasets/missing-ds/reindex?stream=true", token, "{}");
            assertEquals("Missing dataset /reindex?stream=true must return 404 before SSE headers", 404, missingReindex.status);
            assertFalse("Must not emit text/event-stream for 404", missingReindex.contentType.contains("text/event-stream"));

            // 2. Upload-only dataset (no linkedFolderPath) on /sync?stream=true MUST return HTTP 400 (not 200 SSE!)
            HttpRes uploadDs = postHttp(base + "/api/knowledge/datasets", token,
                    "{\"id\":\"upload-only\",\"name\":\"Upload Only\",\"scope\":\"PERSONAL\"}");
            assertEquals(201, uploadDs.status);
            HttpRes badSync = postHttp(base + "/api/knowledge/datasets/upload-only/sync?stream=true", token, "{}");
            assertEquals("Dataset without linked folder /sync?stream=true must return 400 before SSE headers", 400, badSync.status);
            assertFalse(badSync.contentType.contains("text/event-stream"));

            // 3. REMOTE dataset on /reindex?stream=true MUST return HTTP 400 (not 200 SSE!)
            HttpRes remoteDs = postHttp(base + "/api/knowledge/datasets", token,
                    "{\"id\":\"remote-ds\",\"name\":\"Remote KB\",\"scope\":\"REMOTE\",\"remote\":{\"endpointUrl\":\"http://127.0.0.1:9999/api/rag\",\"remoteDataset\":\"eng\"}}");
            assertEquals(201, remoteDs.status);
            HttpRes badReindex = postHttp(base + "/api/knowledge/datasets/remote-ds/reindex?stream=true", token, "{}");
            assertEquals("REMOTE dataset /reindex?stream=true must return 400 before SSE headers", 400, badReindex.status);
            assertFalse(badReindex.contentType.contains("text/event-stream"));
        }

        // 4. Client disconnect during V1 /sync?stream=true cancels remaining file indexing!
        Path kbHome = temp.newFolder("kb-sync-cancel").toPath();
        Path syncWs = temp.newFolder("ws-sync-cancel").toPath();
        Path linkedDir = syncWs.resolve("many-docs");
        Files.createDirectories(linkedDir);
        for (int i = 1; i <= 5; i++) {
            Files.write(linkedDir.resolve("doc-" + i + ".md"),
                    ("# Doc " + i + "\n\nContent for document " + i + ".\n").getBytes(StandardCharsets.UTF_8));
        }

        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                new KnowledgeStorageContext(kbHome, syncWs), new DocumentParserService(syncWs), Collections.<String, String>emptyMap())) {
            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.id = "cancel-sync-ds";
            req.name = "Cancel Sync DS";
            req.scope = KnowledgeDatasetModels.DatasetScope.WORKSPACE;
            req.linkedFolderPath = linkedDir.toString();
            kb.createDataset(req);

            KnowledgeSessionBinder binder = new KnowledgeSessionBinder(kb);
            final AtomicInteger framesWritten = new AtomicInteger(0);
            OutputStream disconnectingOut = new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    throw new IOException("Client disconnected");
                }

                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    // Allow scanning frame (1st) and 1st indexed file frame (2nd), then simulate client disconnect!
                    if (framesWritten.incrementAndGet() >= 2) {
                        throw new IOException("Simulated SSE client disconnect");
                    }
                }
            };

            KnowledgeHttpRoutes.handle("POST", "/knowledge/datasets/cancel-sync-ds/sync",
                    Collections.singletonMap("stream", "true"),
                    Collections.<String, String>emptyMap(),
                    CliJson.newObject(),
                    kb, binder,
                    new KnowledgeHttpRoutes.HttpResponder() {
                        @Override public void writeJson(int status, String reason, Object payload) { }
                        @Override public void writeError(int status, String reason, String message) { }
                        @Override public void writeBinary(int status, String reason, String contentType, byte[] bytes) { }
                        @Override public OutputStream beginSseStream() { return disconnectingOut; }
                    }, true);

            int indexedAfterDisconnect = kb.listDocuments("cancel-sync-ds").size();
            assertTrue("Client disconnect must stop /sync before all 5 files are indexed (indexed=" + indexedAfterDisconnect + ")",
                    indexedAfterDisconnect < 5);
        }
    }

    private static CodingCliAgentFactory createFakeAgentFactory(final Path ws,
                                                                final List<String> capturedPrompts,
                                                                final String replyText) {
        return new CodingCliAgentFactory() {
            @Override
            public PreparedCodingAgent prepare(CodeCommandOptions options) {
                AgentModelClient fakeClient = new AgentModelClient() {
                    @Override
                    public AgentModelResult create(AgentPrompt prompt) {
                        String userText = extractLastUserPrompt(prompt);
                        if (userText.contains("<knowledge_context") || userText.contains("<system-reminder>")) {
                            capturedPrompts.add(userText);
                        }
                        return AgentModelResult.builder().outputText(replyText).build();
                    }

                    @Override
                    public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                        String userText = extractLastUserPrompt(prompt);
                        if (userText.contains("<knowledge_context") || userText.contains("<system-reminder>")) {
                            capturedPrompts.add(userText);
                        }
                        if (listener != null) {
                            listener.onDeltaText(replyText);
                        }
                        return AgentModelResult.builder().outputText(replyText).build();
                    }
                };
                CodingAgent agent = CodingAgents.builder()
                        .modelClient(fakeClient)
                        .model("mock-model")
                        .workspaceContext(WorkspaceContext.builder().rootPath(ws.toString()).build())
                        .build();
                return new PreparedCodingAgent(agent, CliProtocol.CHAT);
            }
        };
    }

    private static String extractLastUserPrompt(AgentPrompt prompt) {
        if (prompt == null || prompt.getItems() == null) {
            return "";
        }
        String last = "";
        for (Object item : prompt.getItems()) {
            if (item == null) continue;
            ObjectNode n = CliJson.parseObjectOrNull(CliJson.toJson(item));
            if (n != null && "user".equalsIgnoreCase(CliJson.getString(n, "role"))) {
                if (n.has("content") && n.get("content").isTextual()) {
                    last = n.get("content").asText("");
                } else if (n.has("content") && n.get("content").isArray()) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < n.get("content").size(); i++) {
                        String txt = n.get("content").get(i).path("text").asText("");
                        if (!txt.isEmpty()) sb.append(txt);
                    }
                    last = sb.toString();
                }
            }
        }
        return last;
    }

    private static HttpRes postHttp(String urlStr, String token, String jsonBody) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("X-AI4J-Token", token);
            conn.setRequestProperty("Accept", "text/event-stream, application/json");
            if (jsonBody != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = conn.getResponseCode();
            String ct = conn.getContentType() == null ? "" : conn.getContentType();
            InputStream in = status >= 200 && status < 400 ? conn.getInputStream() : conn.getErrorStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            if (in != null) {
                try (InputStream closeable = in) {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = closeable.read(buf)) >= 0) {
                        if (n > 0) baos.write(buf, 0, n);
                    }
                }
            }
            return new HttpRes(status, ct, new String(baos.toByteArray(), StandardCharsets.UTF_8));
        } finally {
            conn.disconnect();
        }
    }

    private static final class HttpRes {
        final int status;
        final String contentType;
        final String body;

        HttpRes(int status, String contentType, String body) {
            this.status = status;
            this.contentType = contentType;
            this.body = body;
        }
    }
}
