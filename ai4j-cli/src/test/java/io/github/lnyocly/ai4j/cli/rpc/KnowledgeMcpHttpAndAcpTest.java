package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.Ai4jCli;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeDatasetModels;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeMcpHandler;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeMcpStdioBridge;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end regression tests for Knowledge Base V2 Slice 2:
 * <ol>
 *   <li>Streamable HTTP read-only MCP endpoint ({@code POST /api/knowledge/mcp}) + Token 401 gate
 *       + {@code GET /api/knowledge/mcp/config} templates</li>
 *   <li>Strict 4-tool read-only boundary and write/unknown tool rejection ({@code -32601})</li>
 *   <li>{@code kb_search} session citation event emission ({@code knowledge.citations})</li>
 *   <li>{@code KnowledgeMcpStdioBridge} ({@code ai4j-cli kb-mcp}) clean stdout NDJSON forwarding</li>
 *   <li>External ACP {@code session/new} {@code mcpServers} injection in {@code TOOL_AUTO} mode and
 *       seamless fallback to V1 {@code PRE_RETRIEVE} context injection on rejection or mode toggle</li>
 * </ol>
 */
public class KnowledgeMcpHttpAndAcpTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void testHttpMcpAuthLifecycleAllFourToolsWriteRejectionAndConfig() throws Exception {
        Path kbHome = temp.newFolder("kb-mcp-http-home").toPath();
        Path workspace = temp.newFolder("ws-mcp-http").toPath();
        String prevProp = System.getProperty("ai4j.knowledge.home");
        System.setProperty("ai4j.knowledge.home", kbHome.toString());

        String secretToken = "mcp-secret-token-xyz";
        try (Ai4jHttpDaemonServer server = createDaemon(workspace, secretToken)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getPort();
            String mcpUrl = base + "/api/knowledge/mcp";

            // 1. Auth enforcement: missing / invalid token MUST return 401
            assertEquals(401, postHttp(mcpUrl, null, null, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}").status);
            assertEquals(401, postHttp(mcpUrl, "wrong-token", null, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}").status);
            assertEquals(401, getHttp(base + "/api/knowledge/mcp/config", null).status);

            // 2. Seed dataset with a multi-chunk document
            HttpResp created = postHttp(base + "/api/knowledge/datasets", secretToken, null,
                    "{\"name\":\"Ops Handbook\",\"scope\":\"PERSONAL\"}");
            assertEquals(201, created.status);
            String dsId = CliJson.parseObject(created.body.getBytes(StandardCharsets.UTF_8)).get("id").asText();

            StringBuilder bigDoc = new StringBuilder();
            bigDoc.append("# Retry Policy\n\n");
            bigDoc.append("Circuit breaker opens after 5 consecutive timeouts and cools down for 30 seconds.\n\n");
            for (int i = 1; i <= 8; i++) {
                bigDoc.append("## Section ").append(i).append("\n\n");
                bigDoc.append("Operational guideline paragraph ").append(i)
                        .append(": keep retry backoff exponential with jitter and cap retries at 3 attempts ")
                        .append("so downstream latency stays bounded during partial brownouts.\n\n");
            }
            HttpResp uploaded = postHttp(base + "/api/knowledge/datasets/" + dsId + "/documents/upload",
                    secretToken, null,
                    CliJson.toJson(mapOf(
                            "documentId", "doc-retry",
                            "fileName", "retry-policy.md",
                            "title", "Retry Policy Guide",
                            "content", bigDoc.toString()
                    )));
            assertEquals(200, uploaded.status);

            // Mount dataset on sess-mcp-1
            HttpResp mountResp = putHttp(base + "/api/knowledge/sessions/sess-mcp-1/mount", secretToken,
                    CliJson.toJson(mapOf(
                            "mountedDatasetIds", Collections.singletonList(dsId),
                            "retrievalMode", "TOOL_AUTO"
                    )));
            assertEquals(200, mountResp.status);

            // Capture emitted knowledge.citations events via TuiBridgeService event listener
            final List<Map<String, Object>> citationEvents = new CopyOnWriteArrayList<Map<String, Object>>();
            final CountDownLatch citationLatch = new CountDownLatch(1);
            // Attach via SSE /api/event or directly inspect by adding a listener on the workspace service
            // Here we open a real SSE listener against /api/event to prove full Studio bus delivery!
            Thread sseThread = startSseCitationCollector(base + "/api/event", secretToken, citationEvents, citationLatch);

            // 3. MCP initialize, notifications/initialized, ping
            HttpResp initResp = postHttp(mcpUrl, secretToken, "sess-mcp-1",
                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-03-26\"}}");
            assertEquals(200, initResp.status);
            ObjectNode initJson = CliJson.parseObject(initResp.body.getBytes(StandardCharsets.UTF_8));
            assertEquals("2.0", initJson.path("jsonrpc").asText());
            assertEquals(1, initJson.path("id").asInt());
            assertEquals(KnowledgeMcpHandler.SERVER_NAME, initJson.path("result").path("serverInfo").path("name").asText());
            assertEquals("2025-03-26", initJson.path("result").path("protocolVersion").asText());

            HttpResp notifResp = postHttp(mcpUrl, secretToken, "sess-mcp-1",
                    "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            assertEquals(202, notifResp.status);
            assertEquals("", notifResp.body);

            HttpResp pingResp = postHttp(mcpUrl, secretToken, "sess-mcp-1",
                    "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}");
            assertEquals(200, pingResp.status);
            assertTrue(CliJson.parseObject(pingResp.body.getBytes(StandardCharsets.UTF_8)).has("result"));

            // 4. tools/list MUST expose strictly the 7 read-only tools (V3 adds kb_get_index & kb_get_wiki_page alongside kb_grep)
            HttpResp listToolsResp = postHttp(mcpUrl, secretToken, "sess-mcp-1",
                    "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}");
            assertEquals(200, listToolsResp.status);
            ArrayNode toolsArr = (ArrayNode) CliJson.parseObject(listToolsResp.body.getBytes(StandardCharsets.UTF_8))
                    .path("result").path("tools");
            assertEquals(7, toolsArr.size());
            List<String> toolNames = new ArrayList<String>();
            for (int i = 0; i < toolsArr.size(); i++) {
                toolNames.add(toolsArr.get(i).path("name").asText());
                assertTrue(toolsArr.get(i).path("annotations").path("readOnlyHint").asBoolean(false));
                assertFalse(toolsArr.get(i).path("annotations").path("destructiveHint").asBoolean(true));
            }
            assertEquals(Arrays.asList("kb_list_datasets", "kb_search", "kb_grep", "kb_get_document", "kb_get_chunk",
                    "kb_get_index", "kb_get_wiki_page"), toolNames);

            // 5. tools/call: kb_list_datasets
            HttpResp dsListResp = postHttp(mcpUrl, secretToken, "sess-mcp-1",
                    "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"kb_list_datasets\",\"arguments\":{}}}");
            assertEquals(200, dsListResp.status);
            ObjectNode dsListJson = CliJson.parseObject(dsListResp.body.getBytes(StandardCharsets.UTF_8));
            assertFalse(dsListJson.path("result").path("isError").asBoolean(true));
            JsonNode listed = dsListJson.path("result").path("structuredContent").path("datasets");
            assertEquals(1, listed.size());
            assertEquals(dsId, listed.get(0).path("id").asText());
            assertTrue(listed.get(0).path("mounted").asBoolean(false));
            assertEquals(1, listed.get(0).path("documentCount").asInt());

            // 6. tools/call: kb_search (defaults to mounted session datasets + emits knowledge.citations!)
            HttpResp searchResp = postHttp(mcpUrl, secretToken, "sess-mcp-1",
                    "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":{\"name\":\"kb_search\",\"arguments\":{\"query\":\"circuit breaker cooldown 30 seconds\",\"topK\":4}}}");
            assertEquals(200, searchResp.status);
            ObjectNode searchJson = CliJson.parseObject(searchResp.body.getBytes(StandardCharsets.UTF_8));
            assertFalse(searchJson.path("result").path("isError").asBoolean(true));
            String searchText = searchJson.path("result").path("content").get(0).path("text").asText();
            assertTrue("Expected [S1] citation in kb_search text: " + searchText, searchText.contains("[S1]"));
            JsonNode hits = searchJson.path("result").path("structuredContent").path("hits");
            assertTrue(hits.size() >= 1);
            String firstChunkId = hits.get(0).path("chunkId").asText();
            assertFalse(firstChunkId.isEmpty());

            // Verify SSE knowledge.citations event was emitted!
            assertTrue("Expected knowledge.citations SSE event on session bus", citationLatch.await(5, TimeUnit.SECONDS));
            assertFalse(citationEvents.isEmpty());
            assertEquals("sess-mcp-1", citationEvents.get(0).get("sessionId"));
            assertEquals("ACP_MCP", citationEvents.get(0).get("mode"));
            sseThread.interrupt();

            // 6b. tools/call: kb_grep exact/regex full-text search
            HttpResp grepResp = postHttp(mcpUrl, secretToken, "sess-mcp-1",
                    "{\"jsonrpc\":\"2.0\",\"id\":51,\"method\":\"tools/call\",\"params\":{\"name\":\"kb_grep\",\"arguments\":{\"pattern\":\"30 seconds\",\"fixedStrings\":true}}}");
            assertEquals(200, grepResp.status);
            ObjectNode grepJson = CliJson.parseObject(grepResp.body.getBytes(StandardCharsets.UTF_8));
            assertFalse(grepJson.path("result").path("isError").asBoolean(true));
            String grepText = grepJson.path("result").path("content").get(0).path("text").asText();
            assertTrue("Expected [S1] match in kb_grep text: " + grepText, grepText.contains("[S1]"));
            assertTrue("Expected matched line in kb_grep text: " + grepText, grepText.contains("30 seconds"));
            assertTrue(grepJson.path("result").path("structuredContent").path("totalMatches").asInt(0) >= 1);

            // 7. tools/call: kb_get_document with truncation pagination
            HttpResp docResp = postHttp(mcpUrl, secretToken, "sess-mcp-1",
                    CliJson.toJson(mapOf(
                            "jsonrpc", "2.0",
                            "id", Integer.valueOf(6),
                            "method", "tools/call",
                            "params", mapOf(
                                    "name", "kb_get_document",
                                    "arguments", mapOf("datasetId", dsId, "documentId", "doc-retry", "maxChars", Integer.valueOf(250))
                            )
                    )));
            assertEquals(200, docResp.status);
            ObjectNode docJson = CliJson.parseObject(docResp.body.getBytes(StandardCharsets.UTF_8));
            JsonNode docStructured = docJson.path("result").path("structuredContent");
            assertTrue(docStructured.path("truncated").asBoolean(false));
            assertEquals(250, docStructured.path("returnedChars").asInt());
            int nextOffset = docStructured.path("nextOffset").asInt(-1);
            assertEquals(250, nextOffset);

            // 8. tools/call: kb_get_chunk with offsets & neighbors
            HttpResp chunkResp = postHttp(mcpUrl, secretToken, "sess-mcp-1",
                    CliJson.toJson(mapOf(
                            "jsonrpc", "2.0",
                            "id", Integer.valueOf(7),
                            "method", "tools/call",
                            "params", mapOf(
                                    "name", "kb_get_chunk",
                                    "arguments", mapOf(
                                            "datasetId", dsId,
                                            "documentId", "doc-retry",
                                            "chunkId", firstChunkId,
                                            "neighborRadius", Integer.valueOf(1)
                                    )
                            )
                    )));
            assertEquals(200, chunkResp.status);
            ObjectNode chunkJson = CliJson.parseObject(chunkResp.body.getBytes(StandardCharsets.UTF_8));
            JsonNode chunkStructured = chunkJson.path("result").path("structuredContent");
            assertEquals(firstChunkId, chunkStructured.path("chunk").path("chunkId").asText());
            assertTrue(chunkStructured.has("startOffset"));
            assertTrue(chunkStructured.has("endOffset"));
            assertTrue(chunkStructured.path("previousNeighbors").isArray());
            assertTrue(chunkStructured.path("nextNeighbors").isArray());

            // 9. Negative controls: unauthorized / write tools MUST be rejected with -32601 & zero writes
            for (String forbiddenTool : Arrays.asList("kb_delete_dataset", "kb_create_note", "kb_upload_document", "kb_sync")) {
                HttpResp rej = postHttp(mcpUrl, secretToken, "sess-mcp-1",
                        "{\"jsonrpc\":\"2.0\",\"id\":99,\"method\":\"tools/call\",\"params\":{\"name\":\""
                                + forbiddenTool + "\",\"arguments\":{\"datasetId\":\"" + dsId + "\"}}}");
                assertEquals(200, rej.status);
                ObjectNode rejJson = CliJson.parseObject(rej.body.getBytes(StandardCharsets.UTF_8));
                assertEquals(-32601, rejJson.path("error").path("code").asInt());
            }
            // Invalid params (-32602) and malformed JSON (-32700)
            HttpResp badParams = postHttp(mcpUrl, secretToken, "sess-mcp-1",
                    "{\"jsonrpc\":\"2.0\",\"id\":100,\"method\":\"tools/call\",\"params\":{\"name\":\"kb_search\",\"arguments\":{}}}");
            assertEquals(-32602, CliJson.parseObject(badParams.body.getBytes(StandardCharsets.UTF_8)).path("error").path("code").asInt());

            HttpResp parseErr = postHttp(mcpUrl, secretToken, "sess-mcp-1", "{malformed-json");
            assertEquals(200, parseErr.status);
            assertEquals(-32700, CliJson.parseObject(parseErr.body.getBytes(StandardCharsets.UTF_8)).path("error").path("code").asInt());

            // Verify dataset still exists untouched
            HttpResp checkDs = getHttp(base + "/api/knowledge/datasets/" + dsId, secretToken);
            assertEquals(200, checkDs.status);

            // 10. GET /api/knowledge/mcp/config returns client templates with workspace propagation and without leaking secret token
            HttpResp cfgResp = getHttp(base + "/api/knowledge/mcp/config", secretToken);
            assertEquals(200, cfgResp.status);
            assertFalse("Config payload MUST NOT leak raw daemon token", cfgResp.body.contains(secretToken));
            ObjectNode cfgJson = CliJson.parseObject(cfgResp.body.getBytes(StandardCharsets.UTF_8));
            String expectedCanonicalWs = DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(workspace).toString();
            String expectedEncodedWs = KnowledgeMcpHandler.encodePercentUtf8(expectedCanonicalWs);
            assertEquals(expectedCanonicalWs, cfgJson.path("workspace").asText());
            assertEquals(base + "/api/knowledge/mcp?workspace=" + expectedEncodedWs, cfgJson.path("endpointUrl").asText());
            assertTrue(cfgJson.path("readOnly").asBoolean(false));
            assertEquals("AI4J_DAEMON_TOKEN", cfgJson.path("tokenEnvVar").asText());
            assertEquals(7, cfgJson.path("tools").size());
            assertTrue(cfgJson.path("clients").has("claudeCode"));
            assertTrue(cfgJson.path("clients").has("codex"));
            assertTrue(cfgJson.path("clients").has("cursor"));
            assertEquals(expectedEncodedWs, cfgJson.path("clients").path("claudeCode").path("http")
                    .path("config").path("mcpServers").path(KnowledgeMcpHandler.SERVER_NAME)
                    .path("headers").path("X-AI4J-Workspace-Utf8").asText());

            // Verify CliJson.toNameValueMap supports both ACP [{name,value}] headers and object headers
            Map<String, String> fromArr = CliJson.toNameValueMap(
                    CliJson.parseArray("[{\"name\":\"X-AI4J-Token\",\"value\":\"t1\"},{\"name\":\"X-AI4J-Session-Id\",\"value\":\"s1\"}]"));
            assertEquals("t1", fromArr.get("X-AI4J-Token"));
            assertEquals("s1", fromArr.get("X-AI4J-Session-Id"));
            Map<String, String> fromObj = CliJson.toNameValueMap(
                    CliJson.parseObject("{\"X-AI4J-Token\":\"t2\"}"));
            assertEquals("t2", fromObj.get("X-AI4J-Token"));
        } finally {
            restoreProp("ai4j.knowledge.home", prevProp);
        }
    }

    @Test
    public void testStdioBridgeForwardsJsonRpcWithCleanStdoutAndEnvToken() throws Exception {
        Path kbHome = temp.newFolder("kb-mcp-stdio-home").toPath();
        Path workspace = temp.newFolder("ws-mcp-stdio").toPath();
        String prevProp = System.getProperty("ai4j.knowledge.home");
        System.setProperty("ai4j.knowledge.home", kbHome.toString());

        String secretToken = "stdio-secret-token-999";
        try (Ai4jHttpDaemonServer server = createDaemon(workspace, secretToken)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getPort();

            HttpResp created = postHttp(base + "/api/knowledge/datasets", secretToken, null,
                    "{\"name\":\"Stdio KB\",\"scope\":\"PERSONAL\"}");
            String dsId = CliJson.parseObject(created.body.getBytes(StandardCharsets.UTF_8)).get("id").asText();
            postHttp(base + "/api/knowledge/datasets/" + dsId + "/notes", secretToken, null,
                    "{\"documentId\":\"note-port\",\"title\":\"Port Note\",\"content\":\"Daemon binds loopback port with zero extra ports.\"}");

            // Use PipedInputStream / PipedOutputStream to exercise real streaming pipe forwarding
            final PipedOutputStream stdinFeed = new PipedOutputStream();
            final PipedInputStream stdinPipe = new PipedInputStream(stdinFeed);
            final ByteArrayOutputStream stdoutBuf = new ByteArrayOutputStream();
            final ByteArrayOutputStream stderrBuf = new ByteArrayOutputStream();

            final Map<String, String> env = new LinkedHashMap<String, String>();
            env.put("AI4J_DAEMON_TOKEN", secretToken);

            final AtomicInteger exitCode = new AtomicInteger(-1);
            Thread bridgeThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    KnowledgeMcpStdioBridge bridge = new KnowledgeMcpStdioBridge(env, null);
                    int rc = bridge.run(
                            Arrays.asList("--url", base, "--token-env", "AI4J_DAEMON_TOKEN", "--session-id", "sess-stdio-1"),
                            stdinPipe, stdoutBuf, stderrBuf);
                    exitCode.set(rc);
                }
            }, "test-kb-mcp-bridge");
            bridgeThread.start();

            try (BufferedWriter feed = new BufferedWriter(new OutputStreamWriter(stdinFeed, StandardCharsets.UTF_8))) {
                feed.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}\n");
                feed.write("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}\n");
                feed.write("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}\n");
                feed.write("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"kb_search\",\"arguments\":{\"query\":\"loopback port\"}}}\n");
                feed.write("{broken-json-line\n");
                feed.write("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"kb_delete_dataset\",\"arguments\":{\"datasetId\":\"" + dsId + "\"}}}\n");
                feed.flush();
            }

            bridgeThread.join(10000L);
            assertEquals(0, exitCode.get());

            String stdoutText = new String(stdoutBuf.toByteArray(), StandardCharsets.UTF_8);
            String stderrText = new String(stderrBuf.toByteArray(), StandardCharsets.UTF_8);
            assertFalse("stderr must NEVER leak token", stderrText.contains(secretToken));
            assertFalse("stdout must NEVER leak token", stdoutText.contains(secretToken));
            assertTrue("stderr should log malformed input diagnostic", stderrText.contains("malformed JSON-RPC"));

            // Every single stdout line MUST be valid JSON-RPC 2.0 (zero log pollution; no line for notification)
            String[] lines = stdoutText.trim().split("\\r?\\n");
            assertEquals("Expected 5 JSON-RPC responses (notification produces no stdout line): " + stdoutText, 5, lines.length);
            ObjectNode r1 = CliJson.parseObject(lines[0].getBytes(StandardCharsets.UTF_8));
            assertEquals(1, r1.path("id").asInt());
            assertEquals(KnowledgeMcpHandler.SERVER_NAME, r1.path("result").path("serverInfo").path("name").asText());

            ObjectNode r2 = CliJson.parseObject(lines[1].getBytes(StandardCharsets.UTF_8));
            assertEquals(2, r2.path("id").asInt());
            assertEquals(7, r2.path("result").path("tools").size());

            ObjectNode r3 = CliJson.parseObject(lines[2].getBytes(StandardCharsets.UTF_8));
            assertEquals(3, r3.path("id").asInt());
            assertTrue(r3.path("result").path("content").get(0).path("text").asText().contains("[S1]"));

            ObjectNode r4 = CliJson.parseObject(lines[3].getBytes(StandardCharsets.UTF_8));
            assertEquals(-32700, r4.path("error").path("code").asInt());

            ObjectNode r5 = CliJson.parseObject(lines[4].getBytes(StandardCharsets.UTF_8));
            assertEquals(4, r5.path("id").asInt());
            assertEquals(-32601, r5.path("error").path("code").asInt());

            // Also verify CLI entrypoint `ai4j-cli kb-mcp --help` writes help to stderr and leaves stdout clean
            ByteArrayOutputStream cliOut = new ByteArrayOutputStream();
            ByteArrayOutputStream cliErr = new ByteArrayOutputStream();
            int helpRc = new Ai4jCli().run(
                    new String[]{"kb-mcp", "--help"},
                    new ByteArrayInputStream(new byte[0]),
                    cliOut,
                    cliErr);
            assertEquals(0, helpRc);
            assertEquals("", new String(cliOut.toByteArray(), StandardCharsets.UTF_8));
            assertTrue(new String(cliErr.toByteArray(), StandardCharsets.UTF_8).contains("ai4j-cli kb-mcp"));
        } finally {
            restoreProp("ai4j.knowledge.home", prevProp);
        }
    }

    @Test
    public void testExternalAcpToolAutoMcpInjectionAndSeamlessFallback() throws Exception {
        Path kbHome = temp.newFolder("kb-mcp-acp-home").toPath();
        Path workspace = temp.newFolder("ws-mcp-acp").toPath();
        String prevProp = System.getProperty("ai4j.knowledge.home");
        System.setProperty("ai4j.knowledge.home", kbHome.toString());

        String secretToken = "acp-mcp-token-777";
        try (Ai4jHttpDaemonServer server = createDaemon(workspace, secretToken)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getPort();

            // Seed dataset & mount to sess-acp-1 in TOOL_AUTO mode
            HttpResp created = postHttp(base + "/api/knowledge/datasets", secretToken, null,
                    "{\"name\":\"ACP Knowledge\",\"scope\":\"PERSONAL\"}");
            String dsId = CliJson.parseObject(created.body.getBytes(StandardCharsets.UTF_8)).get("id").asText();
            postHttp(base + "/api/knowledge/datasets/" + dsId + "/notes", secretToken, null,
                    "{\"documentId\":\"note-sla\",\"title\":\"SLA\",\"content\":\"Payment gateway timeout is 45 seconds with exponential backoff.\"}");

            // Retrieve the workspace's TuiBridgeService via a lightweight mounted session API + orchestrator
            TuiBridgeService bridgeService = new TuiBridgeService(
                    workspace, Collections.<String, String>emptyMap(), new Properties(),
                    null, null, null, null, null, ApprovalMode.SAFE, true, false, null, null);
            try {
                KnowledgeSessionBinder binder = bridgeService.getKnowledgeSessionBinder();
                binder.setMount("sess-acp-1", Collections.singletonList(dsId),
                        KnowledgeDatasetModels.SessionRetrievalMode.TOOL_AUTO);
                binder.bindLocalDaemonEndpoint(() -> base, secretToken);

                final List<Map<String, Object>> emittedCitations = new CopyOnWriteArrayList<Map<String, Object>>();
                HarnessRuntimeOrchestrator orchestrator = bridgeService.getHarnessOrchestrator();
                orchestrator.setKnowledgeSessionBinder(
                        binder,
                        () -> "sess-acp-1",
                        (eventName, payload) -> {
                            if (KnowledgeSessionBinder.EVENT_KNOWLEDGE_CITATIONS.equals(eventName)) {
                                emittedCitations.add(payload);
                            }
                        });

                // Case A: TOOL_AUTO + ACP client accepts mcpServers and invokes live kb_search over HTTP
                // Attach SSE collector on the live server to confirm server-side citation event too!
                final List<Map<String, Object>> serverCitations = new CopyOnWriteArrayList<Map<String, Object>>();
                final CountDownLatch serverCitationLatch = new CountDownLatch(1);
                Thread sseThread = startSseCitationCollector(base + "/api/event", secretToken, serverCitations, serverCitationLatch);

                Map<String, Object> acceptRuntime = buildMockAcpRuntime("accept-and-call-mcp");
                String outAccept = orchestrator.invokeAcpRuntime(acceptRuntime, "What is the payment gateway timeout?", null, workspace);
                assertTrue("Expected mock ACP to receive ai4j-knowledge mcpServer: " + outAccept,
                        outAccept.contains("MCP_ATTACHED=true"));
                assertTrue("Expected mock ACP prompt NOT to duplicate V1 <knowledge_context>: " + outAccept,
                        outAccept.contains("PROMPT_HAS_V1_CONTEXT=false"));
                assertTrue("Expected live MCP kb_search call from child ACP process to return [S1]: " + outAccept,
                        outAccept.contains("MCP_SEARCH_HAS_S1=true"));
                assertTrue("Expected Studio server SSE bus to receive knowledge.citations from MCP call",
                        serverCitationLatch.await(5, TimeUnit.SECONDS));
                assertEquals("ACP_MCP", serverCitations.get(0).get("mode"));
                assertEquals("sess-acp-1", serverCitations.get(0).get("sessionId"));
                sseThread.interrupt();

                // Case B: TOOL_AUTO + ACP client REJECTS mcpServers -> automatic fallback to V1 pre-retrieval
                emittedCitations.clear();
                Map<String, Object> rejectRuntime = buildMockAcpRuntime("reject-mcp");
                String outReject = orchestrator.invokeAcpRuntime(rejectRuntime, "What is the payment gateway timeout?", null, workspace);
                assertTrue("Expected retry with empty mcpServers after rejection: " + outReject,
                        outReject.contains("RETRIED_EMPTY_MCP=true"));
                assertTrue("Expected fallback to V1 <knowledge_context mode=\"acp_pre_retrieve\">: " + outReject,
                        outReject.contains("PROMPT_HAS_V1_CONTEXT=true"));
                assertTrue("Expected fallback V1 pre-retrieval to emit knowledge.citations", !emittedCitations.isEmpty());
                assertEquals("ACP_PRE_RETRIEVE", emittedCitations.get(0).get("mode"));

                // Case C: PRE_RETRIEVE mode -> sends empty mcpServers directly + V1 pre-retrieval
                emittedCitations.clear();
                binder.setMount("sess-acp-1", Collections.singletonList(dsId),
                        KnowledgeDatasetModels.SessionRetrievalMode.PRE_RETRIEVE);
                Map<String, Object> preRetrieveRuntime = buildMockAcpRuntime("accept-only");
                String outPre = orchestrator.invokeAcpRuntime(preRetrieveRuntime, "What is the payment gateway timeout?", null, workspace);
                assertTrue("Expected empty mcpServers in PRE_RETRIEVE mode: " + outPre,
                        outPre.contains("MCP_ATTACHED=false"));
                assertTrue("Expected V1 <knowledge_context> in PRE_RETRIEVE mode: " + outPre,
                        outPre.contains("PROMPT_HAS_V1_CONTEXT=true"));
                assertFalse(emittedCitations.isEmpty());
                assertEquals("ACP_PRE_RETRIEVE", emittedCitations.get(0).get("mode"));
            } finally {
                bridgeService.close();
            }
        } finally {
            restoreProp("ai4j.knowledge.home", prevProp);
        }
    }

    @Test
    public void testMultiWorkspaceNonAsciiAcpMcpRoutingStdioBridgeAndConfig() throws Exception {
        Path kbHome = temp.newFolder("kb-mcp-multi-ws-home").toPath();
        Path wsA = temp.newFolder("ws-default-a").toPath();
        Path wsB = temp.newFolder("工作区 B 项目").toPath();
        Path canonicalWsB = DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(wsB);
        String encodedWsB = KnowledgeMcpHandler.encodePercentUtf8(canonicalWsB.toString());
        String prevProp = System.getProperty("ai4j.knowledge.home");
        System.setProperty("ai4j.knowledge.home", kbHome.toString());

        String secretToken = "multi-ws-secret-token-408";
        try (Ai4jHttpDaemonServer server = createDaemon(wsA, secretToken)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getPort();

            // Seed WORKSPACE-scoped dataset in default Workspace A and mount on sess-multi-1
            HttpResp createdA = postHttp(base + "/api/knowledge/datasets", secretToken, null,
                    "{\"name\":\"Workspace A Docs\",\"scope\":\"WORKSPACE\"}");
            assertEquals(201, createdA.status);
            String dsA = CliJson.parseObject(createdA.body.getBytes(StandardCharsets.UTF_8)).get("id").asText();
            HttpResp noteA = postHttp(base + "/api/knowledge/datasets/" + dsA + "/notes", secretToken, null,
                    "{\"documentId\":\"note-a\",\"title\":\"Alpha\",\"content\":\"Alpha workspace protocol uses port 8111.\"}");
            assertEquals(201, noteA.status);
            HttpResp mountA = putHttp(base + "/api/knowledge/sessions/sess-multi-1/mount", secretToken,
                    CliJson.toJson(mapOf(
                            "mountedDatasetIds", Collections.singletonList(dsA),
                            "retrievalMode", "TOOL_AUTO"
                    )));
            assertEquals(200, mountA.status);

            // Seed WORKSPACE-scoped dataset in non-default non-ASCII Workspace B and mount on same sess-multi-1
            HttpResp createdB = sendHttpWithWorkspace("POST", base + "/api/knowledge/datasets",
                    secretToken, null, encodedWsB,
                    "{\"name\":\"Workspace B Docs\",\"scope\":\"WORKSPACE\"}");
            assertEquals(201, createdB.status);
            String dsB = CliJson.parseObject(createdB.body.getBytes(StandardCharsets.UTF_8)).get("id").asText();
            HttpResp noteB = sendHttpWithWorkspace("POST", base + "/api/knowledge/datasets/" + dsB + "/notes",
                    secretToken, null, encodedWsB,
                    "{\"documentId\":\"note-b\",\"title\":\"Beta\",\"content\":\"Beta workspace protocol uses port 9443 exclusively.\"}");
            assertEquals(201, noteB.status);
            HttpResp mountB = sendHttpWithWorkspace("PUT", base + "/api/knowledge/sessions/sess-multi-1/mount",
                    secretToken, null, encodedWsB,
                    CliJson.toJson(mapOf(
                            "mountedDatasetIds", Collections.singletonList(dsB),
                            "retrievalMode", "TOOL_AUTO"
                    )));
            assertEquals(200, mountB.status);

            // Attach SSE collectors on BOTH Workspace A (default) and Workspace B (non-default)
            final List<Map<String, Object>> citationsA = new CopyOnWriteArrayList<Map<String, Object>>();
            final CountDownLatch latchA = new CountDownLatch(1);
            Thread sseA = startSseCitationCollector(base + "/api/event", secretToken, citationsA, latchA);

            final List<Map<String, Object>> citationsB = new CopyOnWriteArrayList<Map<String, Object>>();
            final CountDownLatch latchB = new CountDownLatch(1);
            Thread sseB = startSseCitationCollector(
                    base + "/api/event?workspace=" + encodedWsB, secretToken, citationsB, latchB);

            // 1. F-01: External ACP session in Workspace B injects workspace-scoped MCP server & isolates SSE bus
            TuiBridgeService wsBService = new TuiBridgeService(
                    canonicalWsB, Collections.<String, String>emptyMap(), new Properties(),
                    null, null, null, null, null, ApprovalMode.SAFE, true, false, null, null);
            try {
                KnowledgeSessionBinder binderB = wsBService.getKnowledgeSessionBinder();
                binderB.bindLocalDaemonEndpoint(() -> base, secretToken);
                HarnessRuntimeOrchestrator orchestratorB = wsBService.getHarnessOrchestrator();
                orchestratorB.setKnowledgeSessionBinder(binderB, () -> "sess-multi-1", null);

                Map<String, Object> multiWsRuntime = buildMockAcpRuntime("accept-and-verify-ws-b");
                String outB = orchestratorB.invokeAcpRuntime(
                        multiWsRuntime, "What port does Beta workspace protocol use?", null, canonicalWsB);
                assertTrue("Expected Workspace B mcpServer attached: " + outB, outB.contains("MCP_ATTACHED=true"));
                assertTrue("Expected workspace query param in injected URL: " + outB, outB.contains("HAS_WS_QUERY=true"));
                assertTrue("Expected X-AI4J-Workspace-Utf8 header in injected headers: " + outB, outB.contains("HAS_WS_HEADER=true"));
                assertTrue("Expected Workspace B dataset visible and Workspace A hidden: " + outB, outB.contains("WS_B_LIST_ISOLATED=true"));
                assertTrue("Expected header-only UTF-8 routing to isolate Workspace B: " + outB, outB.contains("WS_B_HEADER_ONLY_OK=true"));
                assertTrue("Expected Workspace B kb_search to hit port 9443 with [S1]: " + outB, outB.contains("WS_B_SEARCH_9443=true"));
                assertTrue("Expected prompt not to duplicate V1 pre-retrieval: " + outB, outB.contains("PROMPT_HAS_V1_CONTEXT=false"));

                assertTrue("Expected Workspace B SSE bus to receive knowledge.citations", latchB.await(5, TimeUnit.SECONDS));
                assertEquals("ACP_MCP", citationsB.get(0).get("mode"));
                assertEquals("sess-multi-1", citationsB.get(0).get("sessionId"));
                assertFalse("Default Workspace A SSE bus MUST NOT receive Workspace B citations",
                        latchA.await(300, TimeUnit.MILLISECONDS));
                assertTrue("Default Workspace A citation list must remain empty", citationsA.isEmpty());
            } finally {
                sseA.interrupt();
                sseB.interrupt();
                wsBService.close();
            }

            // 2. N-01: KnowledgeMcpStdioBridge with non-ASCII + space --workspace routes cleanly to Workspace B
            final PipedOutputStream stdinFeed = new PipedOutputStream();
            final PipedInputStream stdinPipe = new PipedInputStream(stdinFeed);
            final ByteArrayOutputStream stdoutBuf = new ByteArrayOutputStream();
            final ByteArrayOutputStream stderrBuf = new ByteArrayOutputStream();
            final Map<String, String> env = new LinkedHashMap<String, String>();
            env.put("AI4J_DAEMON_TOKEN", secretToken);

            final AtomicInteger exitCode = new AtomicInteger(-1);
            Thread bridgeThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    KnowledgeMcpStdioBridge bridge = new KnowledgeMcpStdioBridge(env, null);
                    int rc = bridge.run(
                            Arrays.asList("--url", base, "--token-env", "AI4J_DAEMON_TOKEN",
                                    "--workspace", canonicalWsB.toString(), "--session-id", "sess-multi-1"),
                            stdinPipe, stdoutBuf, stderrBuf);
                    exitCode.set(rc);
                }
            }, "test-kb-mcp-bridge-ws-b");
            bridgeThread.start();
            try (BufferedWriter feed = new BufferedWriter(new OutputStreamWriter(stdinFeed, StandardCharsets.UTF_8))) {
                feed.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"kb_list_datasets\",\"arguments\":{}}}\n");
                feed.write("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"kb_search\",\"arguments\":{\"query\":\"Beta workspace protocol port 9443\"}}}\n");
                feed.flush();
            }
            bridgeThread.join(10000L);
            assertEquals(0, exitCode.get());

            String bridgeOut = new String(stdoutBuf.toByteArray(), StandardCharsets.UTF_8);
            String bridgeErr = new String(stderrBuf.toByteArray(), StandardCharsets.UTF_8);
            assertFalse("stderr must not leak token", bridgeErr.contains(secretToken));
            String[] bridgeLines = bridgeOut.trim().split("\\r?\\n");
            assertEquals("Expected 2 NDJSON lines from stdio bridge: " + bridgeOut, 2, bridgeLines.length);
            assertTrue("Stdio bridge list must see Workspace B Docs: " + bridgeLines[0],
                    bridgeLines[0].contains("Workspace B Docs") && !bridgeLines[0].contains("Workspace A Docs"));
            assertTrue("Stdio bridge search must hit Workspace B 9443 with [S1]: " + bridgeLines[1],
                    bridgeLines[1].contains("[S1]") && bridgeLines[1].contains("9443"));

            // 3. N-02: GET /api/knowledge/mcp/config on Workspace B propagates workspace into HTTP & Stdio templates
            HttpResp cfgB = sendHttpWithWorkspace("GET", base + "/api/knowledge/mcp/config",
                    secretToken, null, encodedWsB, null);
            assertEquals(200, cfgB.status);
            assertFalse("Config must not leak raw daemon token", cfgB.body.contains(secretToken));
            ObjectNode cfgBJson = CliJson.parseObject(cfgB.body.getBytes(StandardCharsets.UTF_8));
            assertEquals(canonicalWsB.toString(), cfgBJson.path("workspace").asText());
            String expectedEndpointB = base + "/api/knowledge/mcp?workspace=" + encodedWsB;
            assertEquals(expectedEndpointB, cfgBJson.path("endpointUrl").asText());

            ArrayNode stdioArgsNode = (ArrayNode) cfgBJson.path("stdioArgs");
            List<String> stdioArgsList = new ArrayList<String>();
            for (int i = 0; i < stdioArgsNode.size(); i++) {
                stdioArgsList.add(stdioArgsNode.get(i).asText());
            }
            int wsFlagIdx = stdioArgsList.indexOf("--workspace");
            assertTrue("stdioArgs must include --workspace: " + stdioArgsList, wsFlagIdx >= 0 && wsFlagIdx + 1 < stdioArgsList.size());
            assertEquals(canonicalWsB.toString(), stdioArgsList.get(wsFlagIdx + 1));

            JsonNode claudeHttpCfg = cfgBJson.path("clients").path("claudeCode").path("http").path("config")
                    .path("mcpServers").path(KnowledgeMcpHandler.SERVER_NAME);
            assertEquals(expectedEndpointB, claudeHttpCfg.path("url").asText());
            assertEquals(encodedWsB, claudeHttpCfg.path("headers").path("X-AI4J-Workspace-Utf8").asText());
            assertTrue(cfgBJson.path("clients").path("claudeCode").path("stdio").path("cliCommand").asText()
                    .contains("--workspace \"" + canonicalWsB.toString() + "\""));
            assertTrue(cfgBJson.path("clients").path("codex").path("http").path("toml").asText()
                    .contains("\"X-AI4J-Workspace-Utf8\" = \"" + encodedWsB + "\""));
            assertTrue(cfgBJson.path("clients").path("codex").path("stdio").path("toml").asText()
                    .contains("\"--workspace\", \"" + canonicalWsB.toString().replace("\\", "\\\\") + "\""));
            assertEquals(expectedEndpointB, cfgBJson.path("clients").path("cursor").path("http").path("config")
                    .path("mcpServers").path(KnowledgeMcpHandler.SERVER_NAME).path("url").asText());

            // Verify calling the generated endpointUrl directly routes to Workspace B with no extra workspace header
            HttpResp directCfgCall = postHttp(expectedEndpointB, secretToken, null,
                    "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\"kb_list_datasets\",\"arguments\":{}}}");
            assertEquals(200, directCfgCall.status);
            assertTrue("Calling config endpointUrl must route directly to Workspace B: " + directCfgCall.body,
                    directCfgCall.body.contains("Workspace B Docs") && !directCfgCall.body.contains("Workspace A Docs"));
        } finally {
            restoreProp("ai4j.knowledge.home", prevProp);
        }
    }

    /**
     * Cross-platform mock external ACP STDIO server used by {@link #testExternalAcpToolAutoMcpInjectionAndSeamlessFallback()}.
     */
    public static final class MockAcpServerMain {
        public static void main(String[] args) throws Exception {
            String mode = args.length > 0 ? args[0] : "accept-only";
            BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8));
            boolean mcpAttached = false;
            boolean rejectedOnce = false;
            boolean retriedEmpty = false;
            boolean mcpSearchHasS1 = false;
            String extraSummary = "";
            String line;
            while ((line = in.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                ObjectNode msg = CliJson.parseObject(trimmed.getBytes(StandardCharsets.UTF_8));
                int id = msg.path("id").asInt(-1);
                String method = msg.path("method").asText("");
                if ("initialize".equals(method)) {
                    writeRpc(out, mapOf("jsonrpc", "2.0", "id", Integer.valueOf(id), "result", mapOf("protocolVersion", Integer.valueOf(1))));
                } else if ("session/new".equals(method)) {
                    JsonNode servers = msg.path("params").path("mcpServers");
                    boolean hasServers = servers.isArray() && servers.size() > 0;
                    if ("reject-mcp".equals(mode) && hasServers && !rejectedOnce) {
                        rejectedOnce = true;
                        writeRpc(out, mapOf("jsonrpc", "2.0", "id", Integer.valueOf(id),
                                "error", mapOf("code", Integer.valueOf(-32602), "message", "Unsupported mcpServers transport: http")));
                        continue;
                    }
                    if (rejectedOnce && !hasServers) {
                        retriedEmpty = true;
                    }
                    if (hasServers) {
                        JsonNode srv = servers.get(0);
                        if (KnowledgeMcpHandler.SERVER_NAME.equals(srv.path("name").asText())
                                && "http".equals(srv.path("type").asText())) {
                            mcpAttached = true;
                            if ("accept-and-call-mcp".equals(mode)) {
                                mcpSearchHasS1 = invokeMcpSearchFromChild(srv);
                            } else if ("accept-and-verify-ws-b".equals(mode)) {
                                extraSummary = verifyWorkspaceBFromChild(srv);
                            }
                        }
                    }
                    writeRpc(out, mapOf("jsonrpc", "2.0", "id", Integer.valueOf(id),
                            "result", mapOf("sessionId", "mock-acp-sess-1")));
                } else if ("session/prompt".equals(method)) {
                    String prompt = msg.path("params").path("prompt").get(0).path("text").asText("");
                    boolean hasV1 = prompt.contains("<knowledge_context mode=\"acp_pre_retrieve\"");
                    String summary = "MCP_ATTACHED=" + mcpAttached
                            + ";RETRIED_EMPTY_MCP=" + retriedEmpty
                            + ";PROMPT_HAS_V1_CONTEXT=" + hasV1
                            + ";MCP_SEARCH_HAS_S1=" + mcpSearchHasS1
                            + extraSummary;
                    writeRpc(out, mapOf("jsonrpc", "2.0", "id", Integer.valueOf(id),
                            "result", mapOf("output", summary)));
                    return;
                }
            }
        }

        private static String verifyWorkspaceBFromChild(JsonNode srv) throws Exception {
            String url = srv.path("url").asText("");
            boolean hasWsQuery = url.contains("workspace=");
            boolean hasWsHeader = false;
            JsonNode headers = srv.path("headers");
            if (headers.isArray()) {
                for (int i = 0; i < headers.size(); i++) {
                    if ("X-AI4J-Workspace-Utf8".equals(headers.get(i).path("name").asText(""))) {
                        hasWsHeader = !headers.get(i).path("value").asText("").isEmpty();
                    }
                }
            }
            String listBody = "{\"jsonrpc\":\"2.0\",\"id\":11,\"method\":\"tools/call\","
                    + "\"params\":{\"name\":\"kb_list_datasets\",\"arguments\":{}}}";
            String listResp = postMcpFromChild(url, headers, listBody);
            boolean listIsolated = listResp.contains("Workspace B Docs") && !listResp.contains("Workspace A Docs");

            String baseUrlNoQuery = url.indexOf('?') >= 0 ? url.substring(0, url.indexOf('?')) : url;
            String headerOnlyResp = postMcpFromChild(baseUrlNoQuery, headers, listBody);
            boolean headerOnlyOk = headerOnlyResp.contains("Workspace B Docs") && !headerOnlyResp.contains("Workspace A Docs");

            String searchBody = "{\"jsonrpc\":\"2.0\",\"id\":12,\"method\":\"tools/call\","
                    + "\"params\":{\"name\":\"kb_search\",\"arguments\":{\"query\":\"Beta workspace protocol port 9443\"}}}";
            String searchResp = postMcpFromChild(url, headers, searchBody);
            boolean search9443 = searchResp.contains("[S1]") && searchResp.contains("9443") && !searchResp.contains("8111");

            return ";HAS_WS_QUERY=" + hasWsQuery
                    + ";HAS_WS_HEADER=" + hasWsHeader
                    + ";WS_B_LIST_ISOLATED=" + listIsolated
                    + ";WS_B_HEADER_ONLY_OK=" + headerOnlyOk
                    + ";WS_B_SEARCH_9443=" + search9443;
        }

        private static String postMcpFromChild(String url, JsonNode headers, String reqBody) throws Exception {
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            if (headers != null && headers.isArray()) {
                for (int i = 0; i < headers.size(); i++) {
                    String name = headers.get(i).path("name").asText("");
                    String value = headers.get(i).path("value").asText("");
                    if (!name.isEmpty()) {
                        conn.setRequestProperty(name, value);
                    }
                }
            }
            try (OutputStream os = conn.getOutputStream()) {
                os.write(reqBody.getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            String resp = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            conn.disconnect();
            return code == 200 ? resp : ("HTTP_" + code + ":" + resp);
        }

        private static boolean invokeMcpSearchFromChild(JsonNode srv) throws Exception {
            String url = srv.path("url").asText();
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            JsonNode headers = srv.path("headers");
            if (headers.isArray()) {
                for (int i = 0; i < headers.size(); i++) {
                    String name = headers.get(i).path("name").asText("");
                    String value = headers.get(i).path("value").asText("");
                    if (!name.isEmpty()) {
                        conn.setRequestProperty(name, value);
                    }
                }
            }
            String reqBody = "{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"tools/call\","
                    + "\"params\":{\"name\":\"kb_search\",\"arguments\":{\"query\":\"payment gateway timeout\"}}}";
            try (OutputStream os = conn.getOutputStream()) {
                os.write(reqBody.getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            String resp = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            conn.disconnect();
            return code == 200 && resp.contains("[S1]");
        }

        private static void writeRpc(BufferedWriter out, Map<String, Object> frame) throws IOException {
            out.write(CliJson.toJson(frame));
            out.write('\n');
            out.flush();
        }
    }

    private static Map<String, Object> buildMockAcpRuntime(String mode) {
        String javaBin = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        String cp = System.getProperty("java.class.path");
        Map<String, Object> rt = new LinkedHashMap<String, Object>();
        rt.put("command", javaBin);
        rt.put("args", Arrays.asList("-cp", cp, MockAcpServerMain.class.getName(), mode));
        return rt;
    }

    private static Ai4jHttpDaemonServer createDaemon(Path workspace, String token) {
        return new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, workspace,
                Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null,
                ApprovalMode.SAFE, true, false, true, null,
                (gateway, effort, listener, extraReg, extraExec) -> {
                    throw new IllegalStateException("Offline deterministic test");
                });
    }

    private static Thread startSseCitationCollector(final String sseUrl,
                                                    final String token,
                                                    final List<Map<String, Object>> target,
                                                    final CountDownLatch latch) {
        final CountDownLatch connected = new CountDownLatch(1);
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(sseUrl).openConnection();
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(5000);
                    conn.setReadTimeout(10000);
                    conn.setRequestProperty("X-AI4J-Token", token);
                    conn.setRequestProperty("Accept", "text/event-stream");
                    if (conn.getResponseCode() != 200) {
                        return;
                    }
                    connected.countDown();
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                        String currentEvent = null;
                        String line;
                        while ((line = reader.readLine()) != null && !Thread.currentThread().isInterrupted()) {
                            if (line.startsWith("event:")) {
                                currentEvent = line.substring(6).trim();
                            } else if (line.startsWith("data:") && KnowledgeSessionBinder.EVENT_KNOWLEDGE_CITATIONS.equals(currentEvent)) {
                                String json = line.substring(5).trim();
                                ObjectNode obj = CliJson.parseObjectOrNull(json);
                                if (obj != null) {
                                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                                    row.put("sessionId", obj.path("sessionId").asText());
                                    row.put("mode", obj.path("mode").asText());
                                    row.put("citationsCount", Integer.valueOf(obj.path("citations").size()));
                                    target.add(row);
                                    latch.countDown();
                                }
                            }
                        }
                    }
                } catch (IOException ignored) {
                } finally {
                    connected.countDown();
                    if (conn != null) {
                        conn.disconnect();
                    }
                }
            }
        }, "test-sse-collector");
        t.setDaemon(true);
        t.start();
        try {
            connected.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        return t;
    }

    private static HttpResp getHttp(String url, String token) throws IOException {
        return sendHttp("GET", url, token, null, null);
    }

    private static HttpResp postHttp(String url, String token, String sessionId, String body) throws IOException {
        return sendHttp("POST", url, token, sessionId, body);
    }

    private static HttpResp putHttp(String url, String token, String body) throws IOException {
        return sendHttp("PUT", url, token, null, body);
    }

    private static HttpResp sendHttp(String method, String url, String token, String sessionId, String body) throws IOException {
        return sendHttpWithWorkspace(method, url, token, sessionId, null, body);
    }

    private static HttpResp sendHttpWithWorkspace(String method,
                                                  String url,
                                                  String token,
                                                  String sessionId,
                                                  String encodedWorkspaceUtf8,
                                                  String body) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);
        if (token != null) {
            conn.setRequestProperty("X-AI4J-Token", token);
        }
        if (sessionId != null) {
            conn.setRequestProperty("X-AI4J-Session-Id", sessionId);
        }
        if (encodedWorkspaceUtf8 != null) {
            conn.setRequestProperty("X-AI4J-Workspace-Utf8", encodedWorkspaceUtf8);
        }
        if (body != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }
        int status = conn.getResponseCode();
        String respBody = readAll(status >= 400 ? conn.getErrorStream() : conn.getInputStream());
        conn.disconnect();
        return new HttpResp(status, respBody);
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = stream.read(buf)) >= 0) {
                if (n > 0) {
                    out.write(buf, 0, n);
                }
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    private static void restoreProp(String key, String prev) {
        if (prev == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, prev);
        }
    }

    private static final class HttpResp {
        final int status;
        final String body;

        HttpResp(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }
}
