package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.tool.AgentToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.CliProtocol;
import io.github.lnyocly.ai4j.cli.acp.AcpToolApprovalDecorator;
import io.github.lnyocly.ai4j.cli.command.CodeCommandOptions;
import io.github.lnyocly.ai4j.cli.factory.CodingCliAgentFactory;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeDatasetModels;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeHttpRoutes;
import io.github.lnyocly.ai4j.coding.CodingAgent;
import io.github.lnyocly.ai4j.coding.CodingAgents;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAsset;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Positive-control regression suite covering:
 * <ul>
 *   <li>{@code CLI-P0-1}: Multi-workspace shared {@code PERSONAL} storage zero-clobber &amp; cache consistency;</li>
 *   <li>{@code CLI-P2-7}: {@code POST /knowledge/models/apply} broadcast reload across all loaded workspaces;</li>
 *   <li>{@code D2}: Loopback-restricted {@code POST /knowledge/paths/inspect} and {@code localFilePath}
 *       upload with 403/400/413/401 guards;</li>
 *   <li>{@code CLI-P2-4}: CORS headers on {@code writeBinary} ({@code /knowledge/assets/...} &amp; MCP 202);</li>
 *   <li>{@code D3} &amp; {@code CLI-P2-1}: {@link RuntimeSettingsSections} {@code #dataset} copy and
 *       Turn 1 session initialization prior to {@code appendPreRetrievalContext}.</li>
 * </ul>
 */
public class KnowledgeDaemonIsolationAndContractsTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @AfterClass
    public static void shutdownHttpClient() {
        HTTP.dispatcher().executorService().shutdown();
        HTTP.connectionPool().evictAll();
    }

    private String previousKnowledgeHome;
    private String previousUserHome;

    @Before
    public void isolateUserHome() throws Exception {
        previousUserHome = System.getProperty("user.home");
        System.setProperty("user.home", temp.newFolder("isolated-home").toPath().toString());
    }

    @After
    public void restoreKnowledgeHome() {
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
    public void testMultiWorkspaceSharedPersonalZeroClobberAndModelsApplyBroadcast() throws Exception {
        previousKnowledgeHome = System.getProperty("ai4j.knowledge.home");
        Path kbHome = temp.newFolder("daemon-kb-home").toPath();
        System.setProperty("ai4j.knowledge.home", kbHome.toString());

        Path wsA = temp.newFolder("daemon-ws-a").toPath();
        Path wsB = temp.newFolder("daemon-ws-b").toPath();
        String token = "daemon-test-secret";

        try (Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, wsA,
                Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null,
                ApprovalMode.SAFE, true, false, true, null)) {
            daemon.start();
            String baseUrl = daemon.getUrl();

            // 1. Workspace A creates a PERSONAL dataset and uploads a doc
            HttpResult createPersonal = send(baseUrl + "/knowledge/datasets", "POST", token, wsA, null,
                    "{\"id\":\"shared-personal\",\"name\":\"My Personal Notes\",\"scope\":\"PERSONAL\"}");
            assertEquals(201, createPersonal.status);

            HttpResult uploadA = send(baseUrl + "/knowledge/datasets/shared-personal/documents/upload", "POST", token, wsA, null,
                    "{\"fileName\":\"a.md\",\"documentId\":\"doc-a\",\"content\":\"# Note A\\n\\nAlpha personal knowledge.\"}");
            assertEquals(200, uploadA.status);

            // 2. Workspace B immediately sees shared-personal, then creates its OWN WORKSPACE dataset
            HttpResult listB1 = send(baseUrl + "/knowledge/datasets", "GET", token, wsB, null, null);
            assertEquals(200, listB1.status);
            assertTrue("Workspace B must see Workspace A's PERSONAL dataset immediately",
                    listB1.bodyText().contains("\"shared-personal\""));

            HttpResult createWsB = send(baseUrl + "/knowledge/datasets", "POST", token, wsB, null,
                    "{\"id\":\"only-in-b\",\"name\":\"WS B Local\",\"scope\":\"WORKSPACE\"}");
            assertEquals(201, createWsB.status);

            // 3. Workspace B's write MUST NOT clobber personal/registry.json or hide shared-personal from A
            HttpResult listA = send(baseUrl + "/knowledge/datasets", "GET", token, wsA, null, null);
            assertEquals(200, listA.status);
            assertTrue("Workspace A must still see shared-personal after Workspace B writes",
                    listA.bodyText().contains("\"shared-personal\""));
            assertFalse("Workspace A must NOT see Workspace B's WORKSPACE dataset",
                    listA.bodyText().contains("\"only-in-b\""));

            // 4. Workspace B uploads a 2nd doc into shared-personal -> Workspace A sees documentCount == 2 (no stale cache!)
            HttpResult uploadB = send(baseUrl + "/knowledge/datasets/shared-personal/documents/upload", "POST", token, wsB, null,
                    "{\"fileName\":\"b.md\",\"documentId\":\"doc-b\",\"content\":\"# Note B\\n\\nBeta personal knowledge.\"}");
            assertEquals(200, uploadB.status);

            HttpResult getFromA = send(baseUrl + "/knowledge/datasets/shared-personal", "GET", token, wsA, null, null);
            assertEquals(200, getFromA.status);
            JsonNode viewA = CliJson.parseObject(getFromA.bodyText());
            assertEquals("Workspace A must immediately observe Workspace B's write to shared PERSONAL store",
                    2, viewA.path("documentCount").asInt());

            // 5. CLI-P2-7: POST /knowledge/models/apply on Workspace A broadcasts to Workspace B
            HttpResult applyA = send(baseUrl + "/knowledge/models/apply", "POST", token, wsA, null,
                    "{\"provider\":\"ollama\",\"model\":\"nomic-embed-text:latest\",\"wikiCompilerModel\":\"qwen-wiki-test\"}");
            assertEquals(200, applyA.status);

            HttpResult discoverB = send(baseUrl + "/knowledge/models/discover", "GET", token, wsB, null, null);
            assertEquals(200, discoverB.status);
            JsonNode discB = CliJson.parseObject(discoverB.bodyText());
            assertEquals("ollama", discB.path("current").path("embedding").path("provider").asText());
            assertEquals("nomic-embed-text:latest", discB.path("current").path("embedding").path("model").asText());
            assertEquals("qwen-wiki-test", discB.path("current").path("wikiCompilerModel").asText());
        }
    }

    @Test
    public void testPathInspectLocalFileUploadSecurityGuardsAndBinaryCors() throws Exception {
        previousKnowledgeHome = System.getProperty("ai4j.knowledge.home");
        Path kbHome = temp.newFolder("daemon-kb-paths").toPath();
        System.setProperty("ai4j.knowledge.home", kbHome.toString());

        Path ws = temp.newFolder("daemon-ws-paths").toPath();
        Path vaultDir = temp.newFolder("sample-vault").toPath();
        Files.createDirectories(vaultDir.resolve(".obsidian"));
        Path normalDir = temp.newFolder("normal-dir").toPath();
        Path validMd = temp.newFile("guide.md").toPath();
        Files.write(validMd, "# Drag Drop Guide\n\nDirect loopback localFilePath ingestion works."
                .getBytes(StandardCharsets.UTF_8));
        Path unsupportedBin = temp.newFile("binary.exe").toPath();
        Files.write(unsupportedBin, new byte[]{0x4D, 0x5A, 0x00, 0x01});
        Path oversizedMd = temp.newFile("huge.md").toPath();
        try (RandomAccessFile raf = new RandomAccessFile(oversizedMd.toFile(), "rw")) {
            raf.setLength(DocumentParserService.MAX_UPLOAD_BYTES + 1024L);
        }
        Path missingPath = ws.resolve("does-not-exist.md");

        String token = "loopback-guard-token";
        String origin = "http://localhost:5173";

        try (Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null,
                ApprovalMode.SAFE, true, false, true, null)) {
            daemon.start();
            String baseUrl = daemon.getUrl();

            // 1. Auth guard: missing token -> 401
            HttpResult unauth = send(baseUrl + "/knowledge/paths/inspect", "POST", null, ws, null,
                    "{\"paths\":[]}");
            assertEquals(401, unauth.status);

            // 2. Non-loopback guard (via X-Forwarded-For remote IP) -> 403
            Map<String, String> remoteHeaders = Collections.singletonMap("X-Forwarded-For", "203.0.113.55");
            HttpResult nonLoopInspect = send(baseUrl + "/knowledge/paths/inspect", "POST", token, ws, remoteHeaders,
                    "{\"paths\":[" + CliJson.toJson(validMd.toString()) + "]}");
            assertEquals(403, nonLoopInspect.status);

            // 3. Valid loopback POST /knowledge/paths/inspect classifies vault, dir, valid file, unsupported, oversized, missing
            String inspectPayload = CliJson.toJson(Collections.singletonMap("paths", java.util.Arrays.asList(
                    vaultDir.toString(),
                    normalDir.toString(),
                    validMd.toString(),
                    unsupportedBin.toString(),
                    oversizedMd.toString(),
                    missingPath.toString()
            )));
            HttpResult inspectOk = send(baseUrl + "/knowledge/paths/inspect", "POST", token, ws, null, inspectPayload);
            assertEquals(200, inspectOk.status);
            JsonNode items = CliJson.parseObject(inspectOk.bodyText()).path("items");
            assertEquals(6, items.size());

            assertTrue(items.get(0).path("exists").asBoolean());
            assertTrue(items.get(0).path("isDir").asBoolean());
            assertTrue(items.get(0).path("isObsidianVault").asBoolean());
            assertTrue(items.get(0).path("supported").asBoolean());

            assertTrue(items.get(1).path("isDir").asBoolean());
            assertFalse(items.get(1).path("isObsidianVault").asBoolean());
            assertTrue(items.get(1).path("supported").asBoolean());

            assertTrue(items.get(2).path("exists").asBoolean());
            assertFalse(items.get(2).path("isDir").asBoolean());
            assertTrue(items.get(2).path("supported").asBoolean());
            assertTrue(items.get(2).path("sizeBytes").asLong() > 0L);

            assertFalse(items.get(3).path("supported").asBoolean());
            assertFalse(items.get(3).path("reason").asText("").isEmpty());

            assertFalse(items.get(4).path("supported").asBoolean());
            assertTrue(items.get(4).path("reason").asText("").contains("20 MiB"));

            assertFalse(items.get(5).path("exists").asBoolean());
            assertFalse(items.get(5).path("supported").asBoolean());

            // 4. Create dataset and test localFilePath upload + guards (403 non-loopback, 400 conflict, 413 > 20 MiB, 200 ok)
            HttpResult dsRes = send(baseUrl + "/knowledge/datasets", "POST", token, ws, null,
                    "{\"id\":\"drop-ds\",\"name\":\"Drop DS\",\"scope\":\"WORKSPACE\"}");
            assertEquals(201, dsRes.status);

            HttpResult nonLoopUpload = send(baseUrl + "/knowledge/datasets/drop-ds/documents/upload", "POST", token, ws,
                    remoteHeaders, "{\"localFilePath\":" + CliJson.toJson(validMd.toString()) + "}");
            assertEquals(403, nonLoopUpload.status);

            HttpResult conflictUpload = send(baseUrl + "/knowledge/datasets/drop-ds/documents/upload", "POST", token, ws, null,
                    "{\"localFilePath\":" + CliJson.toJson(validMd.toString()) + ",\"content\":\"duplicate\"}");
            assertEquals(400, conflictUpload.status);

            HttpResult tooLargeUpload = send(baseUrl + "/knowledge/datasets/drop-ds/documents/upload", "POST", token, ws, null,
                    "{\"localFilePath\":" + CliJson.toJson(oversizedMd.toString()) + "}");
            assertEquals(413, tooLargeUpload.status);

            HttpResult localUploadOk = send(baseUrl + "/knowledge/datasets/drop-ds/documents/upload", "POST", token, ws, null,
                    "{\"localFilePath\":" + CliJson.toJson(validMd.toString()) + ",\"documentId\":\"local-doc-1\"}");
            assertEquals(200, localUploadOk.status);

            HttpResult searchRes = send(baseUrl + "/knowledge/search", "POST", token, ws, null,
                    "{\"query\":\"loopback localFilePath ingestion\",\"datasetIds\":[\"drop-ds\"]}");
            assertEquals(200, searchRes.status);
            assertTrue(searchRes.bodyText().contains("local-doc-1"));

            // 5. Positive control: direct route call with loopbackClient=false MUST return 403
            final int[] directStatus = new int[]{0};
            KnowledgeHttpRoutes.HttpResponder captureResponder = new KnowledgeHttpRoutes.HttpResponder() {
                @Override public void writeJson(int st, String r, Object p) { directStatus[0] = st; }
                @Override public void writeError(int st, String r, String m) { directStatus[0] = st; }
                @Override public void writeBinary(int st, String r, String ct, byte[] b) { directStatus[0] = st; }
                @Override public OutputStream beginSseStream() { return new ByteArrayOutputStream(); }
            };
            KnowledgeHttpRoutes.handle("POST", "/knowledge/paths/inspect",
                    Collections.<String, String>emptyMap(), Collections.<String, String>emptyMap(),
                    CliJson.parseObject("{\"paths\":[]}"), null, null, captureResponder, false);
            assertEquals(403, directStatus[0]);

            // 6. CLI-P2-4: writeBinary CORS headers on /knowledge/assets/{datasetId}/{assetId} AND MCP 202
            byte[] png = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 1, 2, 3};
            // Store asset directly in the workspace's mediaStore via daemon's storage layout
            io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeStorageContext wsStorage =
                    new io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeStorageContext(kbHome, ws);
            wsStorage.getWorkspaceStores().mediaStore.save(MediaAsset.builder()
                    .assetId("cors-img-1")
                    .dataset("drop-ds")
                    .documentId("local-doc-1")
                    .mimeType("image/png")
                    .bytes(png)
                    .build());

            Map<String, String> originHeaders = Collections.singletonMap("Origin", origin);
            HttpResult assetResp = send(baseUrl + "/knowledge/assets/drop-ds/cors-img-1", "GET", token, ws, originHeaders, null);
            assertEquals(200, assetResp.status);
            assertArrayEquals(png, assetResp.body);
            assertEquals("Binary asset preview must include CORS allow-origin header",
                    origin, assetResp.header("access-control-allow-origin"));

            HttpResult mcp202 = send(baseUrl + "/knowledge/mcp", "POST", token, ws, originHeaders,
                    "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            assertEquals(202, mcp202.status);
            assertEquals("MCP 202 Accepted must include CORS allow-origin header",
                    origin, mcp202.header("access-control-allow-origin"));
        }
    }

    @Test
    public void testRuntimeSettingsCopyAlignedToD3AndTurn1SessionInitializedBeforePreRetrieval() throws Exception {
        // 1. D3 copy check in RuntimeSettingsSections
        List<Map<String, Object>> sections = RuntimeSettingsSections.build(
                Collections.singletonList("auto"), Collections.<Map<String, Object>>emptyList());
        String knowledgeDesc = null;
        for (Map<String, Object> sec : sections) {
            if ("knowledge".equals(sec.get("id"))) {
                knowledgeDesc = String.valueOf(sec.get("description"));
                break;
            }
        }
        assertNotNull(knowledgeDesc);
        assertTrue("RuntimeSettingsSections knowledge copy must match D3 quick-mount semantics",
                knowledgeDesc.contains("输入框输入 # 可快捷挂载知识集到当前会话"));
        assertFalse(knowledgeDesc.contains("用 # 指定特定知识集"));

        // 2. CLI-P2-1: Turn 1 initializes activeSession BEFORE appendPreRetrievalContext
        previousKnowledgeHome = System.getProperty("ai4j.knowledge.home");
        Path kbHome = temp.newFolder("turn1-kb-home").toPath();
        System.setProperty("ai4j.knowledge.home", kbHome.toString());
        Path ws = temp.newFolder("turn1-ws").toPath();

        final List<String> capturedPrompts = new CopyOnWriteArrayList<String>();
        final List<Map<String, Object>> citationEvents = new CopyOnWriteArrayList<Map<String, Object>>();
        final CountDownLatch turn1Done = new CountDownLatch(1);
        final CountDownLatch turn2Done = new CountDownLatch(1);

        TuiBridgeService.AgentFactorySupplier fakeFactory = new TuiBridgeService.AgentFactorySupplier() {
            @Override
            public CodingCliAgentFactory create(AcpToolApprovalDecorator.PermissionGateway gateway,
                                                Supplier<String> reasoningEffortSupplier,
                                                RpcAgentFactory.ToolLifecycleListener lifecycleListener,
                                                AgentToolRegistry additionalToolRegistry,
                                                ToolExecutor additionalToolExecutor) {
                return new CodingCliAgentFactory() {
                    @Override
                    public PreparedCodingAgent prepare(CodeCommandOptions options) {
                        AgentModelClient fakeClient = new AgentModelClient() {
                            @Override
                            public AgentModelResult create(AgentPrompt prompt) {
                                String userText = extractLastUserPrompt(prompt);
                                if (userText.contains("<knowledge_context")) {
                                    capturedPrompts.add(userText);
                                }
                                return AgentModelResult.builder().outputText("Ack").build();
                            }

                            @Override
                            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                                String userText = extractLastUserPrompt(prompt);
                                if (userText.contains("<knowledge_context")) {
                                    capturedPrompts.add(userText);
                                }
                                if (listener != null) {
                                    listener.onDeltaText("Ack");
                                }
                                return AgentModelResult.builder().outputText("Ack").build();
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
        };

        try (TuiBridgeService bridge = new TuiBridgeService(
                ws, Collections.<String, String>emptyMap(), new Properties(),
                "openai", null, "mock-model", "test-key", "http://127.0.0.1:9/",
                ApprovalMode.SAFE, true, false, fakeFactory, null);
             AutoCloseable sub = bridge.subscribeEvents(ev -> {
                 if (ev == null) return;
                 if ("knowledge.citations".equals(ev.getEvent())) {
                     citationEvents.add(ev.getData());
                 } else if ("turn.completed".equals(ev.getEvent())) {
                     if (turn1Done.getCount() > 0) {
                         turn1Done.countDown();
                     } else {
                         turn2Done.countDown();
                     }
                 }
             })) {

            // Create dataset with note (auto-creates structural Wiki rev 1) and mount on _default in PRE_RETRIEVE mode
            io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeBaseService.CreateDatasetRequest dsReq =
                    new io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeBaseService.CreateDatasetRequest();
            dsReq.id = "turn1-ds";
            dsReq.name = "Turn1 Wiki DS";
            dsReq.scope = KnowledgeDatasetModels.DatasetScope.WORKSPACE;
            bridge.getKnowledgeBaseService().createDataset(dsReq);
            bridge.getKnowledgeBaseService().upsertInlineNote("turn1-ds", "doc-1", "Retry Guide",
                    "# Retry Guide\n\nCircuit breaker cooldown is 30 seconds.", null);
            bridge.getKnowledgeSessionBinder().setMount(
                    io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder.DEFAULT_SESSION_KEY,
                    Collections.singletonList("turn1-ds"),
                    KnowledgeDatasetModels.SessionRetrievalMode.PRE_RETRIEVE);

            // Turn 1: activeSession was null prior to this prompt!
            bridge.handleRequest("session.prompt", CliJson.parseObject("{\"input\":\"What is the circuit breaker cooldown?\"}"));
            assertTrue("Turn 1 must finish", turn1Done.await(15L, TimeUnit.SECONDS));

            // Turn 2 on the same session
            bridge.handleRequest("session.prompt", CliJson.parseObject("{\"input\":\"Remind me the cooldown value?\"}"));
            assertTrue("Turn 2 must finish", turn2Done.await(15L, TimeUnit.SECONDS));

            assertEquals(2, capturedPrompts.size());
            assertTrue("Turn 1 prompt should receive initial Wiki <system-reminder>",
                    capturedPrompts.get(0).contains("<system-reminder>"));
            assertFalse("Turn 2 on same session must NOT emit duplicate Wiki <system-reminder>",
                    capturedPrompts.get(1).contains("<system-reminder>"));

            assertFalse("Expected knowledge.citations events", citationEvents.isEmpty());
            String turn1Sid = String.valueOf(citationEvents.get(0).get("sessionId"));
            assertNotEquals("Turn 1 citation sessionId must be the real session UUID, never _default",
                    "_default", turn1Sid);
            if (citationEvents.size() >= 2) {
                assertEquals("Turn 1 and Turn 2 citation sessionIds must match",
                        turn1Sid, String.valueOf(citationEvents.get(1).get("sessionId")));
            }
        }
    }

    private static String extractLastUserPrompt(AgentPrompt prompt) {
        if (prompt == null || prompt.getItems() == null) {
            return "";
        }
        String last = "";
        for (Object item : prompt.getItems()) {
            if (item instanceof Map) {
                Object role = ((Map<?, ?>) item).get("role");
                Object content = ((Map<?, ?>) item).get("content");
                if ("user".equals(String.valueOf(role)) && content != null) {
                    last = String.valueOf(content);
                }
            }
        }
        return last;
    }

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(5L, TimeUnit.SECONDS)
            .readTimeout(15L, TimeUnit.SECONDS)
            .build();

    private static HttpResult send(String urlStr,
                                   String method,
                                   String token,
                                   Path workspace,
                                   Map<String, String> extraHeaders,
                                   String jsonBody) throws IOException {
        Request.Builder rb = new Request.Builder().url(urlStr);
        if (token != null) {
            rb.header(Ai4jHttpDaemonServer.HEADER_TOKEN, token);
        }
        if (workspace != null) {
            rb.header(Ai4jHttpDaemonServer.HEADER_WORKSPACE, workspace.toString());
        }
        if (extraHeaders != null) {
            for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                rb.header(e.getKey(), e.getValue());
            }
        }
        if (jsonBody != null) {
            rb.method(method, RequestBody.create(jsonBody, MediaType.get("application/json; charset=UTF-8")));
        } else if ("POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method) || "PATCH".equalsIgnoreCase(method)) {
            rb.method(method, RequestBody.create(new byte[0], null));
        } else {
            rb.method(method, null);
        }
        try (Response resp = HTTP.newCall(rb.build()).execute()) {
            byte[] bytes = resp.body() == null ? new byte[0] : resp.body().bytes();
            Map<String, String> lowerHeaders = new LinkedHashMap<String, String>();
            for (String name : resp.headers().names()) {
                lowerHeaders.put(name.toLowerCase(java.util.Locale.ROOT), resp.header(name));
            }
            return new HttpResult(resp.code(), lowerHeaders, bytes);
        }
    }

    private static final class HttpResult {
        final int status;
        final Map<String, String> headers;
        final byte[] body;

        HttpResult(int status, Map<String, String> headers, byte[] body) {
            this.status = status;
            this.headers = headers;
            this.body = body;
        }

        String bodyText() {
            return new String(body, StandardCharsets.UTF_8);
        }

        String header(String lowerName) {
            return headers.get(lowerName);
        }
    }
}
