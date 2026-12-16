package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.CliProtocol;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class TuiBridgeAndServeTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;
    private Path isolatedHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        isolatedHome = tempFolder.newFolder("home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void testFirstRunOnboardingAndProviderSavePersistsAndHotReloads() throws Exception {
        Path ws = tempFolder.newFolder("ws-onboarding").toPath();
        try (TuiBridgeService service = new TuiBridgeService(
                ws,
                Collections.<String, String>emptyMap(),
                new Properties(),
                null,
                null,
                null,
                null,
                null,
                ApprovalMode.SAFE,
                true,
                false)) {

            Map<String, Object> init = service.handleRequest("initialize", null);
            assertEquals(Boolean.FALSE, init.get("configured"));
            assertNotNull(init.get("presets"));

            ObjectNode saveParams = CliJson.newObject();
            saveParams.put("provider", "deepseek");
            saveParams.put("protocol", "chat");
            saveParams.put("model", "deepseek-chat");
            saveParams.put("baseUrl", "https://api.deepseek.com/");
            saveParams.put("apiKey", "sk-test-secret-9876");

            Map<String, Object> saved = service.handleRequest("config.saveProvider", saveParams);
            assertEquals(Boolean.TRUE, saved.get("configured"));

            @SuppressWarnings("unchecked")
            Map<String, Object> config = (Map<String, Object>) saved.get("config");
            assertEquals("deepseek", config.get("provider"));
            assertEquals("deepseek-chat", config.get("model"));
            assertEquals("sk-****9876", config.get("apiKeyMasked"));
            assertFalse(String.valueOf(config.get("apiKeyMasked")).contains("secret"));

            // Persisted to isolated ~/.ai4j/providers.json
            assertTrue(Files.exists(isolatedHome.resolve(".ai4j").resolve("providers.json")));

            // Mode switching (legacy "plan" activates KV-cache-stable planMode overlay on standard preset)
            ObjectNode modeParams = CliJson.newObject();
            modeParams.put("mode", "plan");
            Map<String, Object> modeRes = service.handleRequest("session.setMode", modeParams);
            assertEquals("standard", modeRes.get("mode"));
            assertEquals(Boolean.TRUE, modeRes.get("planMode"));
        }
    }

    @Test
    public void testRpcStdioServerNdjsonRoundTrip() throws Exception {
        Path ws = tempFolder.newFolder("ws-rpc").toPath();
        String inbound = ""
                + "{\"id\":\"1\",\"method\":\"initialize\"}\n"
                + "{\"id\":\"2\",\"method\":\"session.setMode\",\"params\":{\"mode\":\"plan\"}}\n"
                + "{\"id\":\"3\",\"method\":\"shutdown\"}\n";
        ByteArrayInputStream in = new ByteArrayInputStream(inbound.getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        try (TuiBridgeService service = new TuiBridgeService(
                ws,
                Collections.<String, String>emptyMap(),
                new Properties(),
                "ollama",
                "chat",
                "qwen3.5:4b",
                null,
                "http://127.0.0.1:11434/",
                ApprovalMode.SAFE,
                true,
                false);
             RpcStdioServer server = new RpcStdioServer(in, out, err, service)) {
            int exitCode = server.run();
            assertEquals(0, exitCode);
        }

        String[] lines = new String(out.toByteArray(), StandardCharsets.UTF_8).trim().split("\\r?\\n");
        assertTrue("Expected ready + responses, got " + lines.length, lines.length >= 4);

        ObjectNode ready = CliJson.parseObject(lines[0]);
        assertEquals("event", CliJson.getString(ready, "type"));
        assertEquals("ready", CliJson.getString(ready, "event"));

        ObjectNode resp1 = CliJson.parseObject(lines[1]);
        assertEquals("response", CliJson.getString(resp1, "type"));
        assertEquals("1", CliJson.getString(resp1, "id"));
        assertTrue(resp1.get("ok").asBoolean());
        assertTrue(resp1.get("result").get("configured").asBoolean());
    }

    @Test
    public void testHttpDaemonMultiWorkspaceAuthRestAndSseStream() throws Exception {
        Path wsA = tempFolder.newFolder("ws-alpha").toPath();
        Path wsB = tempFolder.newFolder("ws-beta").toPath();
        Path daemonFile = isolatedHome.resolve(".ai4j").resolve("daemon.json");
        String token = "test-daemon-token-42";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1",
                0,
                token,
                wsA,
                Collections.<String, String>emptyMap(),
                new Properties(),
                "ollama",
                "chat",
                "qwen3.5:4b",
                null,
                "http://127.0.0.1:11434/",
                ApprovalMode.SAFE,
                true,
                false,
                true,
                daemonFile
        );

        try {
            daemon.start();
            assertTrue(daemon.getPort() > 0);
            assertTrue(Files.exists(daemonFile));

            // 1. /health does not require auth
            HttpResult health = httpRequest("GET", daemon.getUrl() + "/health", null, null, null);
            assertEquals(200, health.status);
            assertTrue(CliJson.parseObject(health.body).get("ok").asBoolean());

            // 2. /config without token -> 401
            HttpResult unauth = httpRequest("GET", daemon.getUrl() + "/config", null, null, null);
            assertEquals(401, unauth.status);

            // 3. /config with bearer token -> 200
            HttpResult cfg = httpRequest("GET", daemon.getUrl() + "/config", token, wsA.toString(), null);
            assertEquals(200, cfg.status);
            assertEquals("ollama", CliJson.getString(CliJson.parseObject(cfg.body), "provider"));

            // 4. Open SSE stream for wsA using a short-lived ticket and verify initial ready + live mode change event
            HttpResult ticketRes = httpRequest("POST", daemon.getUrl() + "/events/ticket", token, wsA.toString(), "{}");
            assertEquals(200, ticketRes.status);
            String sseTicket = CliJson.parseObject(ticketRes.body).path("ticket").asText();
            assertFalse(sseTicket.isEmpty());
            String sseUrl = daemon.getUrl() + "/event?ticket=" + URLEncoder.encode(sseTicket, "UTF-8")
                    + "&workspace=" + URLEncoder.encode(wsA.toString(), "UTF-8");
            HttpURLConnection sseConn = (HttpURLConnection) new URL(sseUrl).openConnection();
            sseConn.setConnectTimeout(3000);
            sseConn.setReadTimeout(5000);
            assertEquals(200, sseConn.getResponseCode());

            try (BufferedReader sseReader = new BufferedReader(
                    new InputStreamReader(sseConn.getInputStream(), StandardCharsets.UTF_8))) {
                String ev1 = readNextSseEventName(sseReader);
                assertEquals("ready", ev1);

                // Switch wsA to plan overlay while wsB stays in default standard mode
                HttpResult modeA = httpRequest("POST", daemon.getUrl() + "/session/mode", token, wsA.toString(), "{\"mode\":\"plan\"}");
                assertEquals(200, modeA.status);
                ObjectNode modeAObj = CliJson.parseObject(modeA.body);
                assertEquals("standard", CliJson.getString(modeAObj, "mode"));
                assertTrue(modeAObj.get("planMode").asBoolean(false));

                String ev2 = readNextSseEventName(sseReader);
                assertEquals("session.status", ev2);
            } finally {
                sseConn.disconnect();
            }

            // 5. Verify wsB is completely isolated in standard mode inside the same JVM daemon
            HttpResult sessB = httpRequest("GET", daemon.getUrl() + "/session/current", token, wsB.toString(), null);
            assertEquals(200, sessB.status);
            ObjectNode sessBObj = CliJson.parseObject(sessB.body);
            assertEquals("standard", CliJson.getString(sessBObj, "mode"));
            assertFalse(sessBObj.get("planMode").asBoolean(true));

            // 6. /workspaces lists both wsA and wsB
            HttpResult allWs = httpRequest("GET", daemon.getUrl() + "/workspaces", token, null, null);
            assertEquals(200, allWs.status);
            ArrayNode arr = CliJson.getArray(CliJson.parseObject(allWs.body), "workspaces");
            assertNotNull(arr);
            assertEquals(2, arr.size());
        } finally {
            daemon.close();
        }

        // Daemon discovery file cleaned up on shutdown
        assertFalse(Files.exists(daemonFile));
    }

    @Test
    public void testFileSearchAndProtocolReasoningPayloads() throws Exception {
        Path ws = tempFolder.newFolder("ws-files").toPath();
        Files.createDirectories(ws.resolve("src/main"));
        Files.createDirectories(ws.resolve("node_modules/pkg"));
        Files.createDirectories(ws.resolve("target/classes"));
        Files.write(ws.resolve("src/main/App.tsx"), "export {}".getBytes(StandardCharsets.UTF_8));
        Files.write(ws.resolve("src/main/MyAppHelper.ts"), "export {}".getBytes(StandardCharsets.UTF_8));
        Files.write(ws.resolve("node_modules/pkg/App.js"), "ignored".getBytes(StandardCharsets.UTF_8));
        Files.write(ws.resolve("target/classes/App.class"), "ignored".getBytes(StandardCharsets.UTF_8));

        try (TuiBridgeService service = new TuiBridgeService(
                ws,
                Collections.<String, String>emptyMap(),
                new Properties(),
                "ollama",
                "chat",
                "qwen3.5:4b",
                null,
                "http://127.0.0.1:11434/",
                ApprovalMode.SAFE,
                true,
                false)) {

            ObjectNode searchParams = CliJson.newObject();
            searchParams.put("query", "app");
            searchParams.put("limit", 10);
            Map<String, Object> res = service.handleRequest("files.search", searchParams);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> files = (List<Map<String, Object>>) res.get("files");
            assertEquals(2, files.size());
            // Prefix match App.tsx ranks ahead of substring match MyAppHelper.ts, and node_modules/target are skipped
            assertEquals("src/main/App.tsx", files.get(0).get("path"));
            assertEquals("src/main/MyAppHelper.ts", files.get(1).get("path"));
        }

        // Verify reasoning payloads for Chat, Responses, and Anthropic Messages
        assertEquals("high", RpcAgentFactory.buildProtocolReasoningPayload(CliProtocol.CHAT, "high"));
        @SuppressWarnings("unchecked")
        Map<String, Object> respReasoning = (Map<String, Object>) RpcAgentFactory.buildProtocolReasoningPayload(CliProtocol.RESPONSES, "medium");
        assertEquals("medium", respReasoning.get("effort"));
        @SuppressWarnings("unchecked")
        Map<String, Object> msgReasoning = (Map<String, Object>) RpcAgentFactory.buildProtocolReasoningPayload(CliProtocol.MESSAGES, "high");
        assertEquals("enabled", msgReasoning.get("type"));
        assertEquals(Integer.valueOf(16000), msgReasoning.get("budget_tokens"));
        @SuppressWarnings("unchecked")
        Map<String, Object> geminiReasoning = (Map<String, Object>) RpcAgentFactory.buildProtocolReasoningPayload(CliProtocol.GEMINI, "high");
        assertEquals(Boolean.TRUE, geminiReasoning.get("includeThoughts"));
        assertEquals(Integer.valueOf(16384), geminiReasoning.get("thinkingBudget"));
        assertEquals(null, RpcAgentFactory.buildProtocolReasoningPayload(CliProtocol.CHAT, "off"));
        assertTrue(RpcAgentFactory.isRetryableModelFailure(new IllegalStateException("HTTP 429 Too Many Requests")));
        assertFalse(RpcAgentFactory.isRetryableModelFailure(new IllegalArgumentException("HTTP 400 Bad Request")));
    }

    @Test
    public void testProgressiveSkillToolAndTypedTrajectoryContextDeltas() throws Exception {
        Path ws = tempFolder.newFolder("ws-skill-traj").toPath();
        Path skillDir = ws.resolve(".ai4j").resolve("skills").resolve("demo-review");
        Files.createDirectories(skillDir.resolve("references"));
        Files.write(skillDir.resolve("SKILL.md"),
                "---\nname: demo-review\ndescription: Review Java PRs\n---\n# Demo Review\nCheck null safety.\n"
                        .getBytes(StandardCharsets.UTF_8));
        Files.write(skillDir.resolve("references").resolve("checklist.md"),
                "- Verify Java 8\n".getBytes(StandardCharsets.UTF_8));

        TuiHostTools hostTools = new TuiHostTools(ws, null, null);
        // 1. Listing skills via skill({})
        String listJson = hostTools.createToolExecutor().execute(
                io.github.lnyocly.ai4j.agent.tool.AgentToolCall.builder()
                        .callId("s-1").name("skill").arguments("{}").build());
        assertTrue(listJson.contains("demo-review"));

        // 2. Loading full skill on demand via skill({"name":"demo-review"})
        String loaded = hostTools.createToolExecutor().execute(
                io.github.lnyocly.ai4j.agent.tool.AgentToolCall.builder()
                        .callId("s-2").name("skill").arguments("{\"name\":\"demo-review\"}").build());
        assertTrue(loaded.contains("<skill_content name=\"demo-review\""));
        assertTrue(loaded.contains("Check null safety."));
        assertTrue(loaded.contains("references/checklist.md"));

        // 3. TrajectoryLedger emits Time-context, Mode-delta, Plugin-delta, Skill-delta
        TrajectoryLedger ledger = new TrajectoryLedger();
        int turn1 = ledger.nextTurnNumber();
        ledger.recordUserInput(turn1, "t1", "Audit this repo", Collections.<Map<String, Object>>emptyList());
        TrajectoryLedger.PreparedContextDeltas d1 = ledger.prepareTurnContextDeltas(
                turn1,
                "t1",
                "creator",
                Collections.singletonList("plugin__official.git__git_quick_status"),
                hostTools.discoverAllAvailableSkills()
        );
        assertTrue("Expected Time-context, Mode-delta, Plugin-delta, Skill-delta", d1.entries.size() >= 4);
        assertTrue(d1.modelContextPrefix.contains("Time-context"));
        assertTrue(d1.modelContextPrefix.contains("Mode-delta"));
        assertTrue(d1.modelContextPrefix.contains("Plugin-delta"));
        assertTrue(d1.modelContextPrefix.contains("Skill-delta"));

        // 4. Second turn with unchanged mode/tools/skills ONLY emits Time-context (zero redundant bloat!)
        int turn2 = ledger.nextTurnNumber();
        TrajectoryLedger.PreparedContextDeltas d2 = ledger.prepareTurnContextDeltas(
                turn2,
                "t2",
                "creator",
                Collections.singletonList("plugin__official.git__git_quick_status"),
                hostTools.discoverAllAvailableSkills()
        );
        assertEquals(1, d2.entries.size());
        assertEquals("Time-context", d2.entries.get(0).get("source"));

        // 5. Composite "<mode>+plan" parses accurately (Plan Mode ENABLED / EXITED), Memory-context injects once across all modes,
        // and seedBaselineSkills prevents duplicating skills already baked into the static System Prompt.
        TrajectoryLedger kvLedger = new TrajectoryLedger();
        kvLedger.seedBaselineSkills(Collections.singleton("demo-review"));
        int kvTurn1 = kvLedger.nextTurnNumber();
        TrajectoryLedger.PreparedContextDeltas kv1 = kvLedger.prepareTurnContextDeltas(
                kvTurn1,
                "kv1",
                "standard+plan",
                Collections.<String>emptyList(),
                Collections.<Map<String, Object>>singletonList(Collections.<String, Object>singletonMap("name", "demo-review")),
                null,
                "gateway",
                "# Project Memory\n- Always keep Java 8 compatibility",
                null
        );
        assertTrue("Plan mode composite must emit Plan Mode ENABLED", kv1.modelContextPrefix.contains("Plan Mode ENABLED"));
        assertTrue("Memory-context must inject in standard mode", kv1.modelContextPrefix.contains("Memory-context"));
        assertTrue("Seeded baseline skill must NOT duplicate in Turn 1 Skill-delta", !kv1.modelContextPrefix.contains("Skill-delta"));

        int kvTurn2 = kvLedger.nextTurnNumber();
        TrajectoryLedger.PreparedContextDeltas kv2 = kvLedger.prepareTurnContextDeltas(
                kvTurn2,
                "kv2",
                "standard",
                Collections.<String>emptyList(),
                Collections.<Map<String, Object>>singletonList(Collections.<String, Object>singletonMap("name", "demo-review")),
                null,
                "gateway",
                "# Project Memory\n- Always keep Java 8 compatibility",
                null
        );
        assertTrue("Leaving plan mode must emit Plan Mode EXITED", kv2.modelContextPrefix.contains("Plan Mode EXITED"));
        assertTrue("Unchanged memory must NOT re-inject on Turn 2", !kv2.modelContextPrefix.contains("Memory-context"));

        Map<String, Object> payload = ledger.buildTrajectoryPayload(4000, 128000);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> entries = (List<Map<String, Object>>) payload.get("entries");
        assertTrue(entries.size() >= 6);
    }

    @Test
    public void testEmbeddedDesktopWebUiAndApiPrefixRouting() throws Exception {
        Path ws = tempFolder.newFolder("ws-web").toPath();
        Path webDir = tempFolder.newFolder("desktop-dist").toPath();
        Files.write(
                webDir.resolve("index.html"),
                "<!doctype html><html><head><title>AI4J</title></head><body><div id=\"root\"></div></body></html>".getBytes(StandardCharsets.UTF_8)
        );
        Path daemonFile = tempFolder.newFile("daemon-web.json").toPath();

        Ai4jHttpDaemonServer server = new Ai4jHttpDaemonServer(
                "127.0.0.1",
                0,
                "secret-web-tok",
                ws,
                Collections.<String, String>emptyMap(),
                new Properties(),
                null,
                null,
                null,
                null,
                null,
                ApprovalMode.AUTO,
                true,
                false,
                true,
                daemonFile
        );
        server.setWebRootDir(webDir);
        server.start();
        try {
            // 1. GET / serves index.html with authMode=cookie, HttpOnly cookie, and ZERO plaintext token in HTML
            String loopbackUi = rawHttpExchange(
                    "127.0.0.1",
                    server.getPort(),
                    "GET / HTTP/1.1\r\nHost: 127.0.0.1:" + server.getPort() + "\r\nConnection: close\r\n\r\n"
            );
            assertTrue(loopbackUi.startsWith("HTTP/1.1 200"));
            assertTrue(loopbackUi.contains("window.__AI4J_BOOTSTRAP__"));
            assertTrue(loopbackUi.contains("\"authMode\":\"cookie\""));
            assertTrue(loopbackUi.contains("Set-Cookie: ai4j_session="));
            assertTrue(loopbackUi.contains("HttpOnly; SameSite=Strict; Path=/"));
            assertFalse("Plaintext daemon authToken must NEVER appear in index.html", loopbackUi.contains("secret-web-tok"));
            assertTrue(loopbackUi.contains("\"/api\""));

            // 2. /api/initialize and /api/session/trajectory work identically to direct routes
            HttpResult init = httpRequest("GET", server.getUrl() + "/api/initialize", "secret-web-tok", null, null);
            assertEquals(200, init.status);
            assertTrue(init.body.contains("\"session\""));

            HttpResult traj = httpRequest("GET", server.getUrl() + "/api/session/trajectory", "secret-web-tok", null, null);
            assertEquals(200, traj.status);
            assertTrue(traj.body.contains("\"entries\""));

            // 2b. Direct /network/proxy/status must NOT fall through to SPA index.html when Web UI is mounted
            HttpResult proxyStatus = httpRequest("GET", server.getUrl() + "/network/proxy/status", "secret-web-tok", null, null);
            assertEquals(200, proxyStatus.status);
            assertFalse("Direct /network/proxy/status must return JSON, not HTML fallback", proxyStatus.body.trim().startsWith("<!doctype"));
            ObjectNode proxyStatusJson = CliJson.parseObject(proxyStatus.body);
            assertTrue(proxyStatusJson.has("systemProxyActive"));
            assertTrue(proxyStatusJson.has("detectedSource"));
            assertTrue(proxyStatusJson.has("config"));

            // 2c. Cross-origin error responses (400/409/500) must include CORS headers so Tauri/WebView receives JSON instead of Failed to fetch
            String badResumeReq = "POST /session/resume HTTP/1.1\r\n"
                    + "Host: 127.0.0.1:" + server.getPort() + "\r\n"
                    + "Origin: http://tauri.localhost\r\n"
                    + "Authorization: Bearer secret-web-tok\r\n"
                    + "Content-Type: application/json\r\n"
                    + "Content-Length: 2\r\n"
                    + "Connection: close\r\n\r\n{}";
            String badResumeResp = rawHttpExchange("127.0.0.1", server.getPort(), badResumeReq);
            assertTrue("Expected 400 JSON error, got: " + badResumeResp, badResumeResp.startsWith("HTTP/1.1 400"));
            assertTrue("400 error must echo allowed Tauri Origin in ACAO header, got: " + badResumeResp,
                    badResumeResp.contains("Access-Control-Allow-Origin: http://tauri.localhost"));
            assertTrue("400 error must include JSON error payload", badResumeResp.contains("\"error\""));

            // 3. DNS Rebinding guard rejects non-loopback Host header with 403 Forbidden
            String evilHostResp = rawHttpExchange(
                    "127.0.0.1",
                    server.getPort(),
                    "GET / HTTP/1.1\r\nHost: evil.attacker.example\r\nConnection: close\r\n\r\n"
            );
            assertTrue("Expected 403 for foreign Host header, got: " + evilHostResp, evilHostResp.startsWith("HTTP/1.1 403"));

            // 4. Cross-site Sec-Fetch-Site on GET / must NOT receive bootstrap token and must carry X-Frame-Options: DENY
            String crossSiteUi = rawHttpExchange(
                    "127.0.0.1",
                    server.getPort(),
                    "GET / HTTP/1.1\r\nHost: 127.0.0.1:" + server.getPort() + "\r\nSec-Fetch-Site: cross-site\r\nConnection: close\r\n\r\n"
            );
            assertTrue(crossSiteUi.startsWith("HTTP/1.1 200"));
            assertTrue(crossSiteUi.contains("X-Frame-Options: DENY"));
            assertFalse("Cross-site request must not leak daemon auth token", crossSiteUi.contains("secret-web-tok"));

            // 5. Strict CORS allowlist rejects foreign Origin and allows loopback Origin
            String evilCors = rawHttpExchange(
                    "127.0.0.1",
                    server.getPort(),
                    "OPTIONS /api/health HTTP/1.1\r\nHost: 127.0.0.1:" + server.getPort() + "\r\nOrigin: https://evil.example\r\nConnection: close\r\n\r\n"
            );
            assertFalse("Foreign origin must not be echoed in ACAO", evilCors.contains("Access-Control-Allow-Origin:"));

            String localCors = rawHttpExchange(
                    "127.0.0.1",
                    server.getPort(),
                    "OPTIONS /api/health HTTP/1.1\r\nHost: 127.0.0.1:" + server.getPort() + "\r\nOrigin: http://127.0.0.1:5173\r\nConnection: close\r\n\r\n"
            );
            assertTrue("Loopback dev origin should be allowed", localCors.contains("Access-Control-Allow-Origin: http://127.0.0.1:5173"));
        } finally {
            server.close();
        }
    }

    @Test
    public void testTrajectoryLedgerCapsMemoryAndStripsLargeInlineData() {
        TrajectoryLedger ledger = new TrajectoryLedger();
        StringBuilder hugeBase64 = new StringBuilder("data:image/png;base64,");
        for (int i = 0; i < 2000; i++) {
            hugeBase64.append('A');
        }
        Map<String, Object> att = new java.util.LinkedHashMap<String, Object>();
        att.put("type", "IMAGE");
        att.put("name", "shot.png");
        att.put("url", hugeBase64.toString());

        Map<String, Object> userEntry = ledger.recordUserInput(1, "t1", "check image", Collections.singletonList(att));
        String serialized = io.github.lnyocly.ai4j.cli.CliJson.toJson(userEntry);
        assertFalse("Huge inline base64 should not be stored verbatim in trajectory", serialized.contains("AAAAAAAAAAAAAAAAAAAA"));
        assertTrue(serialized.contains("inline data omitted"));

        // Exceed 1000-entry retention cap and confirm ledger stays bounded
        for (int i = 0; i < 1100; i++) {
            ledger.recordContextEvent("Time-context", "tick " + i, null);
        }
        Map<String, Object> payload = ledger.buildTrajectoryPayload(1000, 128000);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> entries = (List<Map<String, Object>>) payload.get("entries");
        assertEquals(1000, entries.size());
    }

    @Test
    public void testPtcCodeRunnerToolBridgeAndModeFilteringAndRealUsage() throws Exception {
        // 1. Real PTC script execution invoking tools over ephemeral loopback bridge
        PtcCodeRunner runner = new PtcCodeRunner(tempFolder.getRoot().toPath());
        PtcCodeRunner.ToolDispatcher mockDispatcher = new PtcCodeRunner.ToolDispatcher() {
            @Override
            public List<Map<String, Object>> listAvailableTools() {
                Map<String, Object> t = new java.util.LinkedHashMap<String, Object>();
                t.put("name", "sum_pair");
                t.put("description", "Add a and b");
                return Collections.singletonList(t);
            }

            @Override
            public String invokeTool(String toolName, String argumentsJson) {
                com.fasterxml.jackson.databind.node.ObjectNode obj = io.github.lnyocly.ai4j.cli.CliJson.parseObject(argumentsJson);
                int a = io.github.lnyocly.ai4j.cli.CliJson.getIntValue(obj, "a");
                int b = io.github.lnyocly.ai4j.cli.CliJson.getIntValue(obj, "b");
                return "{\"sum\":" + (a + b) + "}";
            }
        };
        String jsScript = "const list = await tools.list_tools();\n"
                + "const batch = await tools.call_many([['sum_pair', {a: 10, b: 32}], ['sum_pair', {a: 7, b: 8}]]);\n"
                + "console.log(JSON.stringify({tools: list.length, sums: batch.map(x => x.sum)}));";
        Map<String, Object> ptcRes = runner.execute("javascript", jsScript, 20, mockDispatcher);
        assertEquals(Boolean.TRUE, ptcRes.get("ok"));
        assertEquals(Integer.valueOf(2), ptcRes.get("toolCallsExecuted"));
        String stdout = String.valueOf(ptcRes.get("stdout"));
        assertTrue("Expected aggregated PTC stdout, got: " + stdout, stdout.contains("[42,15]"));

        // 2. Mode-aware tool filtering (minimal, ptc, standard/build, creator)
        List<Object> allTools = java.util.Arrays.<Object>asList(
                Collections.singletonMap("name", "bash"),
                Collections.singletonMap("name", TuiHostTools.TOOL_READ_IMAGE),
                Collections.singletonMap("name", "read"),
                Collections.singletonMap("name", "grep_search"),
                Collections.singletonMap("name", TuiHostTools.TOOL_RUN_CODE),
                Collections.singletonMap("name", TuiHostTools.TOOL_SKILL),
                Collections.singletonMap("name", TuiHostTools.TOOL_PLUGIN_CREATE)
        );
        List<Object> minimalTools = RpcAgentFactory.ResilientReasoningModelClient.filterToolsForMode(allTools, "minimal");
        assertEquals(2, minimalTools.size()); // bash + read_image

        List<Object> ptcTools = RpcAgentFactory.ResilientReasoningModelClient.filterToolsForMode(allTools, "ptc");
        assertEquals(2, ptcTools.size()); // run_code + skill

        List<Object> buildTools = RpcAgentFactory.ResilientReasoningModelClient.filterToolsForMode(allTools, "build");
        assertEquals(6, buildTools.size()); // includes plugin_create_and_load by default, excludes run_code

        List<Object> creatorTools = RpcAgentFactory.ResilientReasoningModelClient.filterToolsForMode(allTools, "creator");
        assertEquals(6, creatorTools.size()); // legacy creator alias matches standard toolset, excludes run_code

        assertTrue(RpcAgentFactory.ResilientReasoningModelClient.buildModeSystemPromptAddon("ptc").contains("run_code"));
        assertTrue(RpcAgentFactory.ResilientReasoningModelClient.buildModeSystemPromptAddon("minimal").contains("MINIMAL"));

        // 3. Real Usage recording in TrajectoryLedger
        TrajectoryLedger ledger = new TrajectoryLedger();
        ledger.recordAssistantCompleted(1, "t1", "hy4", "", "hello", 500L, false);
        ledger.recordTurnUsage(Long.valueOf(1000L), Long.valueOf(200L), Long.valueOf(1200L), Long.valueOf(800L), Long.valueOf(50L));
        Map<String, Object> stats = ledger.buildStatsSnapshot(1000, 128000);
        assertEquals(Boolean.TRUE, stats.get("usageExact"));
        assertEquals(Long.valueOf(1200L), stats.get("totalTokens"));
        assertEquals(Integer.valueOf(80), stats.get("cacheHitPercent"));
        assertEquals(Integer.valueOf(400), stats.get("tokensPerSec"));
    }

    @Test
    public void testAutoRetryAndMidStreamReconnect() throws Exception {
        // 1. Error classification & Retry-After parsing
        assertTrue(RpcAgentFactory.isRetryableModelFailure(new RuntimeException("HTTP 429 Too Many Requests")));
        assertTrue(RpcAgentFactory.isRetryableModelFailure(new RuntimeException("HTTP 529 overloaded_error")));
        assertTrue(RpcAgentFactory.isRetryableModelFailure(new RuntimeException("HTTP 500 Internal Server Error")));
        assertTrue(RpcAgentFactory.isRetryableModelFailure(new EOFException("Unexpected end of stream")));
        assertTrue(RpcAgentFactory.isRetryableModelFailure(new SocketTimeoutException("Read timed out")));
        assertFalse(RpcAgentFactory.isRetryableModelFailure(new RuntimeException("HTTP 401 Unauthorized: invalid_api_key")));
        assertFalse(RpcAgentFactory.isRetryableModelFailure(new RuntimeException("HTTP 400 context_length_exceeded")));
        assertFalse(RpcAgentFactory.isRetryableModelFailure(new InterruptedException("cancelled")));

        assertEquals(2000L, RpcAgentFactory.extractRetryAfterMs(new RuntimeException("429 rate limit, Retry-After: 2")));
        assertEquals(750L, RpcAgentFactory.extractRetryAfterMs(new RuntimeException("Please try again in 750ms")));

        final RpcAgentFactory.RetryPolicy fastPolicy = new RpcAgentFactory.RetryPolicy(true, 3, 0L, 100L, true);
        final Supplier<RpcAgentFactory.RetryPolicy> policySupplier = new Supplier<RpcAgentFactory.RetryPolicy>() {
            @Override
            public RpcAgentFactory.RetryPolicy get() {
                return fastPolicy;
            }
        };

        // 2. Mid-stream disconnect (before any tool call) triggers resetPartial reconnect and succeeds
        final AtomicInteger streamAttempts = new AtomicInteger(0);
        AgentModelClient flakyMidStreamDelegate = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                throw new UnsupportedOperationException();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) throws Exception {
                int n = streamAttempts.incrementAndGet();
                if (n == 1) {
                    listener.onDeltaText("partial-broken");
                    EOFException eof = new EOFException("Unexpected end of stream");
                    listener.onError(eof);
                    throw eof;
                }
                listener.onDeltaText("clean-recovered-output");
                AgentModelResult ok = AgentModelResult.builder().outputText("clean-recovered-output").build();
                listener.onComplete(ok);
                return ok;
            }
        };
        RpcAgentFactory.ResilientReasoningModelClient midStreamClient = new RpcAgentFactory.ResilientReasoningModelClient(
                flakyMidStreamDelegate, CliProtocol.CHAT, null, null, null, null, null, policySupplier, 4, 0L);

        final List<String> retryMessages = new ArrayList<String>();
        final AtomicInteger errorCallbacks = new AtomicInteger(0);
        AgentModelResult recovered = midStreamClient.createStream(AgentPrompt.builder().build(), new AgentModelStreamListener() {
            @Override
            public void onRetry(String message, int attempt, int maxRetries, Throwable cause) {
                retryMessages.add(message);
            }

            @Override
            public void onError(Throwable t) {
                errorCallbacks.incrementAndGet();
            }
        });
        assertEquals("clean-recovered-output", recovered.getOutputText());
        assertEquals(2, streamAttempts.get());
        assertEquals(1, retryMessages.size());
        assertTrue(retryMessages.get(0).contains("[resetPartial=true]"));
        assertEquals(0, errorCallbacks.get());

        // 3. Stream drop AFTER tool call must NOT retry (prevents duplicate tool execution)
        final AtomicInteger postToolAttempts = new AtomicInteger(0);
        AgentModelClient postToolFailDelegate = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                throw new UnsupportedOperationException();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) throws Exception {
                postToolAttempts.incrementAndGet();
                listener.onToolCall(AgentToolCall.builder().callId("c1").name("bash").arguments("{}").build());
                throw new EOFException("Connection reset");
            }
        };
        RpcAgentFactory.ResilientReasoningModelClient postToolClient = new RpcAgentFactory.ResilientReasoningModelClient(
                postToolFailDelegate, CliProtocol.CHAT, null, null, null, null, null, policySupplier, 4, 0L);
        boolean threwAfterTool = false;
        try {
            postToolClient.createStream(AgentPrompt.builder().build(), new AgentModelStreamListener() {
            });
        } catch (EOFException expected) {
            threwAfterTool = true;
        }
        assertTrue(threwAfterTool);
        assertEquals(1, postToolAttempts.get());

        // 4. Non-retryable 401 fails fast on attempt 1
        final AtomicInteger authAttempts = new AtomicInteger(0);
        AgentModelClient authFailDelegate = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                authAttempts.incrementAndGet();
                throw new RuntimeException("HTTP 401 Unauthorized: invalid_api_key");
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                authAttempts.incrementAndGet();
                throw new RuntimeException("HTTP 401 Unauthorized: invalid_api_key");
            }
        };
        RpcAgentFactory.ResilientReasoningModelClient authClient = new RpcAgentFactory.ResilientReasoningModelClient(
                authFailDelegate, CliProtocol.CHAT, null, null, null, null, null, policySupplier, 4, 0L);
        boolean threwAuth = false;
        try {
            authClient.createStream(AgentPrompt.builder().build(), new AgentModelStreamListener() {
            });
        } catch (RuntimeException expected) {
            threwAuth = true;
        }
        assertTrue(threwAuth);
        assertEquals(1, authAttempts.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testTeamTaskBoardAndOfficeDocumentPreview() throws Exception {
        Path ws = tempFolder.newFolder("team-office-ws").toPath();

        // 1. TeamTaskBoardService: default disabled, enable, create, DAG dependency, write-scope overlap, CAS revision, cycle check, toggle off preserves tasks
        TeamTaskBoardService board = new TeamTaskBoardService(ws, false, null);
        assertFalse(board.isEnabled());
        boolean rejectedWhileOff = false;
        try {
            board.createTask("t", "d", null, null);
        } catch (IllegalStateException expected) {
            rejectedWhileOff = true;
        }
        assertTrue(rejectedWhileOff);

        board.setEnabled(true);
        assertTrue(board.isEnabled());

        Map<String, Object> t1 = board.createTask(
                "Build core API",
                "Implement REST endpoints",
                Collections.<String>emptyList(),
                Collections.singletonList("ai4j-cli/src/main")
        );
        assertEquals("task-1", t1.get("id"));
        assertEquals(Integer.valueOf(1), t1.get("revision"));
        assertEquals(Boolean.TRUE, t1.get("ready"));

        Map<String, Object> t2 = board.createTask(
                "Add integration tests",
                "Cover new endpoints",
                Collections.singletonList("task-1"),
                Collections.singletonList("ai4j-cli/src/main/java")
        );
        assertEquals("task-2", t2.get("id"));
        assertEquals(Boolean.FALSE, t2.get("ready")); // blocked by task-1
        List<String> warnings = (List<String>) t2.get("writeScopeWarnings");
        assertFalse(warnings.isEmpty());

        // Claim blocked task-2 must fail
        boolean blockedClaimFailed = false;
        try {
            board.updateTask("task-2", 1, "claim", "tester", null, null, null, false, null, null);
        } catch (IllegalStateException expected) {
            blockedClaimFailed = true;
        }
        assertTrue(blockedClaimFailed);

        // Circular dependency (task-1 blocked_by task-2) must fail
        boolean cycleFailed = false;
        try {
            board.updateTask("task-1", 1, "set_dependencies", "lead", null, null,
                    Collections.singletonList("task-2"), false, null, null);
        } catch (IllegalArgumentException expected) {
            cycleFailed = true;
        }
        assertTrue(cycleFailed);

        // Claim & complete task-1 with CAS revision lock -> unlocks task-2
        Map<String, Object> claimed = board.updateTask("task-1", 1, "claim", "coder-1", null, null, null, false, null, null);
        assertEquals("in_progress", claimed.get("status"));
        assertEquals("coder-1", claimed.get("owner"));
        assertEquals(Integer.valueOf(2), claimed.get("revision"));

        // Stale revision must fail
        boolean staleFailed = false;
        try {
            board.updateTask("task-1", 1, "complete", "coder-1", null, null, null, false, null, null);
        } catch (IllegalStateException expected) {
            staleFailed = true;
        }
        assertTrue(staleFailed);

        Map<String, Object> done = board.updateTask("task-1", 2, "complete", "coder-1", null, null, null, false, null, null);
        assertEquals("completed", done.get("status"));

        Map<String, Object> t2Now = board.getTask("task-2");
        assertEquals(Boolean.TRUE, t2Now.get("ready")); // now unblocked!

        // Disabling Team mode preserves existing tasks
        Map<String, Object> disabledSnap = board.setEnabled(false);
        assertEquals(Boolean.FALSE, disabledSnap.get("enabled"));
        assertEquals(2, ((List<?>) disabledSnap.get("tasks")).size());

        // 2. OfficeDocumentPreviewer: real PPTX, DOCX, and CSV extraction
        Path pptx = ws.resolve("deck.pptx");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(pptx))) {
            zos.putNextEntry(new ZipEntry("ppt/slides/slide1.xml"));
            zos.write(("<p:sld xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\" "
                    + "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\">"
                    + "<p:cSld><p:spTree><p:sp><p:txBody>"
                    + "<a:p><a:r><a:t>AI4J Architecture</a:t></a:r></a:p>"
                    + "<a:p><a:r><a:t>Modular Cordis Plugins</a:t></a:r></a:p>"
                    + "</p:txBody></p:sp></p:spTree></p:cSld></p:sld>").getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        Map<String, Object> pptPreview = OfficeDocumentPreviewer.preview(pptx, "deck.pptx");
        assertEquals("pptx", pptPreview.get("kind"));
        List<Map<String, Object>> slides = (List<Map<String, Object>>) pptPreview.get("slides");
        assertEquals(1, slides.size());
        assertEquals("AI4J Architecture", slides.get(0).get("title"));
        assertEquals(Collections.singletonList("Modular Cordis Plugins"), slides.get(0).get("bullets"));

        Path docx = ws.resolve("spec.docx");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(docx))) {
            zos.putNextEntry(new ZipEntry("word/document.xml"));
            zos.write(("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">"
                    + "<w:body><w:p><w:pPr><w:pStyle w:val=\"Heading1\"/></w:pPr><w:r><w:t>Overview</w:t></w:r></w:p>"
                    + "<w:p><w:r><w:t>Hello Word Preview</w:t></w:r></w:p></w:body></w:document>")
                    .getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        Map<String, Object> docPreview = OfficeDocumentPreviewer.preview(docx, "spec.docx");
        assertEquals("docx", docPreview.get("kind"));
        List<Map<String, Object>> blocks = (List<Map<String, Object>>) docPreview.get("blocks");
        assertEquals(2, blocks.size());
        assertEquals("heading", blocks.get(0).get("type"));
        assertEquals("Overview", blocks.get(0).get("text"));

        Path csv = ws.resolve("metrics.csv");
        Files.write(csv, "Module,Tests\nai4j-cli,389\n".getBytes(StandardCharsets.UTF_8));
        Map<String, Object> csvPreview = OfficeDocumentPreviewer.preview(csv, "metrics.csv");
        assertEquals("csv", csvPreview.get("kind"));
        List<Map<String, Object>> sheets = (List<Map<String, Object>>) csvPreview.get("sheets");
        assertEquals(1, sheets.size());
        assertEquals(2, ((List<?>) sheets.get(0).get("rows")).size());

        // 3. SessionMetadataStore: boilerplate stripping, LLM title cleaning, manual rename lock, pin & archive
        assertEquals(null, SessionMetadataStore.sanitizeFallbackSummary("## Constraints & Preferences\n- Java 8 only"));
        assertEquals(null, SessionMetadataStore.sanitizeFallbackSummary(
                "## Goal\nContinue the current coding session.\n## Constraints & Preferences\n- (none)\n## Progress\n### Done\n- [x] (none)\n## Next Steps\n1. Resume from the latest workspace"));
        assertEquals("修复左侧栏历史会话标题",
                SessionMetadataStore.sanitizeFallbackSummary("<goal_activated>x</goal_activated>\n修复左侧栏历史会话标题"));
        assertEquals("修复侧边栏标题污染",
                SessionMetadataStore.cleanLlmTitle("<think>hmm</think>\n标题：「修复侧边栏标题污染。」"));
        assertEquals("AI4J 模块架构概览",
                SessionMetadataStore.cleanLlmTitle("<think>We need to summarize...</think>\n<title>AI4J 模块架构概览</title>"));
        assertEquals(null, SessionMetadataStore.cleanLlmTitle("We need answer the user's request"));
        assertEquals(null, SessionMetadataStore.cleanLlmTitle("< | DSML | calls>"));
        assertEquals(null, SessionMetadataStore.cleanLlmTitle("<\uFF5CDSML\uFF5Cfunction_calls>"));
        assertEquals(null, SessionMetadataStore.cleanLlmTitle("<function_calls><invoke name=\"bash\"/></function_calls>"));
        assertTrue(SessionMetadataStore.isCorruptedArtifactTitle("< | DSML | calls>"));
        assertFalse(SessionMetadataStore.isCorruptedArtifactTitle("AI4J 模块架构概览"));

        SessionMetadataStore metaStore = new SessionMetadataStore(ws);
        assertTrue(metaStore.needsAutoTitle("s-1"));
        assertTrue(metaStore.setAutoTitle("s-1", "\"自动生成的标题\""));
        assertFalse(metaStore.needsAutoTitle("s-1"));
        assertEquals("自动生成的标题", metaStore.get("s-1").title);
        // Manual rename locks title against subsequent auto-title overwrites
        metaStore.rename("s-1", "手动命名标题");
        assertFalse(metaStore.setAutoTitle("s-1", "不应覆盖"));
        assertEquals("手动命名标题", metaStore.get("s-1").title);
        metaStore.setPinned("s-1", true);
        assertTrue(metaStore.get("s-1").pinned);
        metaStore.setArchived("s-1", true);
        assertTrue(metaStore.get("s-1").archived);
        assertFalse(metaStore.get("s-1").pinned);

        // 4. WorkspaceProvisioningService: local browse/mkdir, GitHub shorthand, Google Drive URL, upload & SSH workspace
        Path fakeAi4jHome = ws.resolve(".test-ai4j-home");
        WorkspaceProvisioningService provisioner = new WorkspaceProvisioningService(fakeAi4jHome);
        assertEquals("https://github.com/lnyo-cly/ai4j-sdk.git",
                WorkspaceProvisioningService.normalizeGitUrl("lnyo-cly/ai4j-sdk"));
        assertEquals("https://drive.google.com/uc?export=download&id=1AbCdEfGhIjKlMnOpQr",
                WorkspaceProvisioningService.resolveCloudDownloadUrl("https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQr/view?usp=sharing", "gdrive"));

        Map<String, Object> mkOut = provisioner.createDirectory(ws.toString(), "new-local-proj");
        assertTrue(Files.isDirectory(Paths.get(String.valueOf(mkOut.get("path")))));
        Map<String, Object> browseOut = provisioner.browseDirectory(ws.toString(), ws);
        assertEquals(ws.toAbsolutePath().normalize().toString(), browseOut.get("currentPath"));

        ObjectNode uploadBody = CliJson.newObject();
        uploadBody.put("name", "uploaded-demo");
        com.fasterxml.jackson.databind.node.ArrayNode uploadFiles = uploadBody.putArray("files");
        ObjectNode f1 = uploadFiles.addObject();
        f1.put("relativePath", "src/App.java");
        f1.put("base64", java.util.Base64.getEncoder().encodeToString("class App {}".getBytes(StandardCharsets.UTF_8)));
        WorkspaceProvisioningService.WorkspaceRecord uploadedRec = provisioner.createUploadedWorkspace(uploadBody);
        assertEquals("upload", uploadedRec.sourceType);
        assertEquals(1, uploadedRec.fileCount);
        assertTrue(Files.isRegularFile(Paths.get(uploadedRec.path).resolve("src").resolve("App.java")));

        ObjectNode sshBody = CliJson.newObject();
        sshBody.put("name", "gpu-cluster");
        sshBody.put("host", "10.0.0.12");
        sshBody.put("port", 2222);
        sshBody.put("username", "ubuntu");
        sshBody.put("remotePath", "/home/ubuntu/ai4j");
        WorkspaceProvisioningService.WorkspaceRecord sshRec = provisioner.createSshWorkspace(sshBody);
        assertEquals("ssh", sshRec.kind);
        assertEquals("ssh", sshRec.sourceType);
        assertEquals("ssh://ubuntu@10.0.0.12:2222/home/ubuntu/ai4j", sshRec.sourceUrl);
        assertTrue(Files.isRegularFile(Paths.get(sshRec.path).resolve(".ai4j").resolve("ssh-target.json")));

        ObjectNode sshPwBody = CliJson.newObject();
        sshPwBody.put("name", "gpu-pw");
        sshPwBody.put("host", "10.0.0.13");
        sshPwBody.put("port", 22);
        sshPwBody.put("username", "root");
        sshPwBody.put("remotePath", "/opt/work");
        sshPwBody.put("authType", "password");
        sshPwBody.put("password", "s3cr3t-pass!");
        sshPwBody.put("savePassword", true);
        WorkspaceProvisioningService.WorkspaceRecord sshPwRec = provisioner.createSshWorkspace(sshPwBody);
        assertEquals("password", sshPwRec.ssh.authType);
        assertTrue(sshPwRec.ssh.passwordSaved);
        assertFalse(sshPwRec.ssh.toMap().containsKey("password"));
        assertTrue(Files.isRegularFile(Paths.get(sshPwRec.path).resolve(".ai4j").resolve("ssh-secret.dat")));

        // 5. TrajectoryLedger 5-stage timing instrumentation (prepMs, approvalWaitMs, toolDurationMs, avgTtftMs)
        TrajectoryLedger ledger = new TrajectoryLedger();
        ledger.recordPrepDuration(14L);
        ledger.recordPrepDuration(26L);
        ledger.recordApprovalWaitDuration(3500L);
        ledger.recordToolDuration(180L);
        Map<String, Object> timingStats = ledger.buildStatsSnapshot(1024, 128000);
        assertEquals(Long.valueOf(26L), timingStats.get("lastPrepMs"));
        assertEquals(Long.valueOf(20L), timingStats.get("avgPrepMs"));
        assertEquals(Long.valueOf(3500L), timingStats.get("approvalWaitMs"));
        assertEquals(Long.valueOf(180L), timingStats.get("toolDurationMs"));

        // 6. TrajectoryLedger Mcp-delta (emits on connect/toggle, silent when unchanged)
        Map<String, Object> mcpFetchOn = new java.util.LinkedHashMap<String, Object>();
        mcpFetchOn.put("name", "fetch");
        mcpFetchOn.put("enabled", Boolean.TRUE);
        mcpFetchOn.put("connected", Boolean.TRUE);
        mcpFetchOn.put("toolCount", Integer.valueOf(2));
        TrajectoryLedger.PreparedContextDeltas d1 = ledger.prepareTurnContextDeltas(
                1, "t-1", "standard", Collections.<String>emptyList(),
                Collections.<Map<String, Object>>emptyList(),
                Collections.singletonList(mcpFetchOn), "gateway");
        assertTrue(d1.modelContextPrefix.contains("<context source=\"Mcp-delta\">"));
        assertTrue(d1.modelContextPrefix.contains("mcp_list_tools"));
        // Unchanged MCP server state emits NO duplicate Mcp-delta
        TrajectoryLedger.PreparedContextDeltas d2 = ledger.prepareTurnContextDeltas(
                2, "t-2", "standard", Collections.<String>emptyList(),
                Collections.<Map<String, Object>>emptyList(),
                Collections.singletonList(mcpFetchOn), "gateway");
        assertFalse(d2.modelContextPrefix.contains("<context source=\"Mcp-delta\">"));
        // Toggling MCP off emits Mcp-delta notifying model of disabled server without mutating top-level tools
        Map<String, Object> mcpFetchOff = new java.util.LinkedHashMap<String, Object>(mcpFetchOn);
        mcpFetchOff.put("enabled", Boolean.FALSE);
        mcpFetchOff.put("connected", Boolean.FALSE);
        TrajectoryLedger.PreparedContextDeltas d3 = ledger.prepareTurnContextDeltas(
                3, "t-3", "standard", Collections.<String>emptyList(),
                Collections.<Map<String, Object>>emptyList(),
                Collections.singletonList(mcpFetchOff), "gateway");
        assertTrue(d3.modelContextPrefix.contains("<context source=\"Mcp-delta\">"));
        assertTrue(d3.modelContextPrefix.contains("disabled: [fetch]"));

        // 7. Exact prompt token breakdown (systemPromptTokens + toolDefTokens) & SSH remote path resolution
        ledger.recordPromptTokenBreakdown(1840, 6120);
        Map<String, Object> exactStats = ledger.buildStatsSnapshot(12000, 128000);
        assertEquals(Integer.valueOf(1840), exactStats.get("systemPromptTokens"));
        assertEquals(Integer.valueOf(6120), exactStats.get("toolDefTokens"));
        assertEquals(Integer.valueOf(12000 - 1840 - 6120), exactStats.get("conversationTokens"));

        WorkspaceProvisioningService.SshConfig testSsh = new WorkspaceProvisioningService.SshConfig();
        testSsh.remotePath = "~/proj";
        assertEquals("~/proj/src/Main.java", WorkspaceProvisioningService.resolveRemoteTargetPath(testSsh, "src\\Main.java"));
        assertEquals("/etc/hosts", WorkspaceProvisioningService.resolveRemoteTargetPath(testSsh, "/etc/hosts"));
    }

    @Test
    public void testWorkspaceRemovalSupportsStartupWorkspaceAndRejectsProtectedOrLast() throws Exception {
        Path wsStartup = tempFolder.newFolder("ws-startup-home").toPath().toRealPath();
        Path wsSecond = tempFolder.newFolder("ws-second-project").toPath().toRealPath();
        Path daemonFile = isolatedHome.resolve(".ai4j").resolve("daemon-ws-remove.json");
        String token = "test-remove-token";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1",
                0,
                token,
                wsStartup,
                Collections.<String, String>emptyMap(),
                new Properties(),
                "ollama",
                "chat",
                "qwen3.5:4b",
                null,
                "http://127.0.0.1:11434/",
                ApprovalMode.SAFE,
                true,
                false,
                true,
                daemonFile
        );

        try {
            daemon.start();

            // 1. Removing the only remaining workspace must be rejected with 409
            ObjectNode removeStartupBody = CliJson.newObject();
            removeStartupBody.put("path", wsStartup.toString());
            HttpResult removeLast = httpRequest(
                    "POST",
                    daemon.getUrl() + "/workspaces/remove",
                    token,
                    null,
                    CliJson.toJson(removeStartupBody)
            );
            assertEquals(409, removeLast.status);
            assertTrue(CliJson.getString(CliJson.parseObject(removeLast.body), "error").contains("last remaining workspace"));

            // 2. Add a second workspace
            ObjectNode addSecondBody = CliJson.newObject();
            addSecondBody.put("path", wsSecond.toString());
            HttpResult addSecond = httpRequest(
                    "POST",
                    daemon.getUrl() + "/workspaces/add",
                    token,
                    null,
                    CliJson.toJson(addSecondBody)
            );
            assertEquals(200, addSecond.status);

            // 3. Removing the startup defaultWorkspace must now succeed and exclude it from the returned list
            HttpResult removeStartup = httpRequest(
                    "POST",
                    daemon.getUrl() + "/workspaces/remove",
                    token,
                    null,
                    CliJson.toJson(removeStartupBody)
            );
            assertEquals(200, removeStartup.status);
            ArrayNode afterRemove = CliJson.getArray(CliJson.parseObject(removeStartup.body), "workspaces");
            assertNotNull(afterRemove);
            assertEquals(1, afterRemove.size());
            assertEquals(wsSecond.toString(), CliJson.getString((ObjectNode) afterRemove.get(0), "workspace"));

            // 4. Subsequent default-workspace request must route to wsSecond and must NOT resurrect wsStartup
            HttpResult defaultSession = httpRequest("GET", daemon.getUrl() + "/session/current", token, null, null);
            assertEquals(200, defaultSession.status);
            assertEquals(wsSecond.toString(), CliJson.getString(CliJson.parseObject(defaultSession.body), "workspace"));

            HttpResult listAfterDefaultReq = httpRequest("GET", daemon.getUrl() + "/workspaces", token, null, null);
            assertEquals(200, listAfterDefaultReq.status);
            ArrayNode afterDefaultReq = CliJson.getArray(CliJson.parseObject(listAfterDefaultReq.body), "workspaces");
            assertNotNull(afterDefaultReq);
            assertEquals(1, afterDefaultReq.size());
            assertEquals(wsSecond.toString(), CliJson.getString((ObjectNode) afterDefaultReq.get(0), "workspace"));

            // 5. Built-in default workspace remains protected and returns 409
            Path builtinDefault = Ai4jHttpDaemonServer.ensureBuiltinDefaultWorkspace().toRealPath();
            ObjectNode addBuiltinBody = CliJson.newObject();
            addBuiltinBody.put("path", builtinDefault.toString());
            HttpResult addBuiltin = httpRequest(
                    "POST",
                    daemon.getUrl() + "/workspaces/add",
                    token,
                    null,
                    CliJson.toJson(addBuiltinBody)
            );
            assertEquals(200, addBuiltin.status);

            ObjectNode removeBuiltinBody = CliJson.newObject();
            removeBuiltinBody.put("path", builtinDefault.toString());
            HttpResult removeBuiltin = httpRequest(
                    "POST",
                    daemon.getUrl() + "/workspaces/remove",
                    token,
                    null,
                    CliJson.toJson(removeBuiltinBody)
            );
            assertEquals(409, removeBuiltin.status);
            assertTrue(CliJson.getString(CliJson.parseObject(removeBuiltin.body), "error").contains("Built-in default workspace"));
        } finally {
            daemon.close();
        }
    }

    @Test
    public void testDaemonHandlesChineseWorkspacePathViaQueryAndUtf8Header() throws Exception {
        Path wsAscii = tempFolder.newFolder("ws-ascii-main").toPath().toRealPath();
        Path wsChinese = tempFolder.newFolder("数据中心创新项目申请").toPath().toRealPath();
        Path daemonFile = tempFolder.newFolder("daemon-utf8-home").toPath().resolve("daemon.json");
        String token = "test-utf8-ws-token";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1",
                0,
                token,
                wsAscii,
                Collections.<String, String>emptyMap(),
                new Properties(),
                "ollama",
                "chat",
                "qwen3.5:4b",
                null,
                "http://127.0.0.1:11434/",
                ApprovalMode.SAFE,
                true,
                false,
                true,
                daemonFile
        );

        try {
            daemon.start();

            // 1. Resolve via UTF-8 percent-encoded query parameter
            String encodedWs = java.net.URLEncoder.encode(wsChinese.toString(), "UTF-8");
            HttpResult initViaQuery = httpRequest(
                    "GET",
                    daemon.getUrl() + "/initialize?workspace=" + encodedWs,
                    token,
                    null,
                    null
            );
            assertEquals(200, initViaQuery.status);
            ObjectNode queryInitJson = CliJson.parseObject(initViaQuery.body);
            assertEquals(wsChinese.toString(), CliJson.getString(CliJson.getObject(queryInitJson, "session"), "workspace"));

            // 2. Resolve via ASCII-safe X-AI4J-Workspace-Utf8 header only (no query param)
            HttpURLConnection conn = (HttpURLConnection) new URL(daemon.getUrl() + "/session/current").openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty(Ai4jHttpDaemonServer.HEADER_WORKSPACE_UTF8, encodedWs.replace("+", "%20"));
            assertEquals(200, conn.getResponseCode());
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line);
                }
                assertEquals(wsChinese.toString(), CliJson.getString(CliJson.parseObject(sb.toString()), "workspace"));
            } finally {
                conn.disconnect();
            }
        } finally {
            daemon.close();
        }
    }

    private String rawHttpExchange(String host, int port, String rawRequest) throws Exception {
        try (java.net.Socket sock = new java.net.Socket(host, port)) {
            sock.setSoTimeout(3000);
            OutputStream out = sock.getOutputStream();
            out.write(rawRequest.getBytes(StandardCharsets.UTF_8));
            out.flush();
            BufferedReader reader = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        }
    }

    private String readNextSseEventName(BufferedReader reader) throws Exception {
        String eventName = null;
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.startsWith("event:")) {
                eventName = line.substring(6).trim();
            } else if (line.isEmpty() && eventName != null) {
                return eventName;
            }
        }
        return eventName;
    }

    private HttpResult httpRequest(String method, String url, String token, String workspace, String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(15000);
        if (token != null) {
            conn.setRequestProperty("Authorization", "Bearer " + token);
        }
        if (workspace != null) {
            conn.setRequestProperty(Ai4jHttpDaemonServer.HEADER_WORKSPACE, workspace);
        }
        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
        }
        int status = conn.getResponseCode();
        BufferedReader reader = new BufferedReader(new InputStreamReader(
                status >= 400 ? conn.getErrorStream() : conn.getInputStream(),
                StandardCharsets.UTF_8
        ));
        StringBuilder sb = new StringBuilder();
        String line;
        try {
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
        } finally {
            reader.close();
            conn.disconnect();
        }
        return new HttpResult(status, sb.toString());
    }

    private static final class HttpResult {
        final int status;
        final String body;

        HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }
}
