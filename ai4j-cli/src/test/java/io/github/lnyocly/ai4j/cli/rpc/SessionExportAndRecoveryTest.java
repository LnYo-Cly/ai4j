package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.command.CodeCommandOptions;
import io.github.lnyocly.ai4j.coding.CodingAgentOptions;
import io.github.lnyocly.ai4j.coding.shell.DefaultShellProfileProvider;
import io.github.lnyocly.ai4j.coding.shell.LocalShellCommandExecutor;
import io.github.lnyocly.ai4j.coding.shell.ShellProfile;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SessionExportAndRecoveryTest {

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
    public void testCrashRecoveryMarkerSurfacesOnInitializeAndDismissClearsIt() throws Exception {
        Path ws = tempFolder.newFolder("ws-crash").toPath();
        Path sessionsDir = ws.resolve(".ai4j").resolve("sessions");
        Files.createDirectories(sessionsDir);

        // Simulate leftover active-turn marker from a prior JVM crash
        Map<String, Object> marker = new LinkedHashMap<String, Object>();
        marker.put("sessionId", "sess-crashed-1");
        marker.put("turnId", "turn-crash-99");
        marker.put("userText", "Refactor the HTTP server");
        marker.put("stepCount", Integer.valueOf(4));
        marker.put("interruptedAtMs", Long.valueOf(1735000000000L));
        Path markerFile = sessionsDir.resolve("sess-crashed-1.active-turn.json");
        Files.write(markerFile, CliJson.toPrettyJsonBytes(marker));

        try (TuiBridgeService service = new TuiBridgeService(
                ws, Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, false, false)) {

            Map<String, Object> init = service.handleRequest("initialize", null);
            @SuppressWarnings("unchecked")
            Map<String, Object> interruptedInit = (Map<String, Object>) init.get("interruptedTurn");
            assertNotNull("Expected interruptedTurn on /initialize", interruptedInit);
            assertEquals("turn-crash-99", interruptedInit.get("turnId"));
            assertEquals("Refactor the HTTP server", interruptedInit.get("userText"));
            assertEquals(Integer.valueOf(4), interruptedInit.get("stepCount"));
            assertEquals(Long.valueOf(1735000000000L), interruptedInit.get("interruptedAtMs"));

            Map<String, Object> current = service.handleRequest("session.get", null);
            assertNotNull("Expected interruptedTurn on /session/current", current.get("interruptedTurn"));

            // Dismiss interrupted marker
            Map<String, Object> dismissed = service.handleRequest("session.dismissInterrupted", CliJson.newObject());
            assertEquals(Boolean.TRUE, dismissed.get("dismissed"));
            assertFalse(Files.exists(markerFile));

            Map<String, Object> afterInit = service.handleRequest("initialize", null);
            assertNull(afterInit.get("interruptedTurn"));
        }
    }

    @Test
    public void testMarkdownExportWithAndWithoutToolsOverHttpDaemon() throws Exception {
        Path wsA = tempFolder.newFolder("ws-export-a").toPath();
        Path wsB = tempFolder.newFolder("ws-export-b").toPath();
        String token = "wave2b-token";

        // Seed a persisted session with USER, TOOL_CALL, TOOL_RESULT, ASSISTANT events in wsA
        Path sessionsDir = wsA.resolve(".ai4j").resolve("sessions");
        io.github.lnyocly.ai4j.cli.session.FileSessionEventStore evStore =
                new io.github.lnyocly.ai4j.cli.session.FileSessionEventStore(sessionsDir.resolve("events"));
        evStore.append(io.github.lnyocly.ai4j.coding.session.SessionEvent.builder()
                .eventId("e1").sessionId("sess-exp-1").turnId("t1")
                .type(io.github.lnyocly.ai4j.coding.session.SessionEventType.USER_MESSAGE)
                .summary("List files").payload(Collections.<String, Object>singletonMap("input", "List files in repo"))
                .build());
        Map<String, Object> toolCallPayload = new LinkedHashMap<String, Object>();
        toolCallPayload.put("tool", "bash");
        toolCallPayload.put("callId", "c1");
        toolCallPayload.put("arguments", "{\"command\":\"ls\"}");
        evStore.append(io.github.lnyocly.ai4j.coding.session.SessionEvent.builder()
                .eventId("e2").sessionId("sess-exp-1").turnId("t1")
                .type(io.github.lnyocly.ai4j.coding.session.SessionEventType.TOOL_CALL)
                .summary("bash ls").payload(toolCallPayload)
                .build());
        Map<String, Object> toolResPayload = new LinkedHashMap<String, Object>();
        toolResPayload.put("callId", "c1");
        toolResPayload.put("output", "README.md\npom.xml");
        toolResPayload.put("failed", Boolean.FALSE);
        evStore.append(io.github.lnyocly.ai4j.coding.session.SessionEvent.builder()
                .eventId("e3").sessionId("sess-exp-1").turnId("t1")
                .type(io.github.lnyocly.ai4j.coding.session.SessionEventType.TOOL_RESULT)
                .summary("listed 2 files").payload(toolResPayload)
                .build());
        evStore.append(io.github.lnyocly.ai4j.coding.session.SessionEvent.builder()
                .eventId("e4").sessionId("sess-exp-1").turnId("t1")
                .type(io.github.lnyocly.ai4j.coding.session.SessionEventType.ASSISTANT_MESSAGE)
                .summary("Found README.md and pom.xml")
                .payload(Collections.<String, Object>singletonMap("output", "Found README.md and pom.xml."))
                .build());

        // Seed metadata lineage for /sessions check
        SessionMetadataStore metaStore = new SessionMetadataStore(wsA);
        metaStore.setForkLineage("sess-exp-1", "sess-root-0", "t0", null, "Export Demo");
        // Also persist StoredCodingSession so /sessions lists it
        new io.github.lnyocly.ai4j.cli.session.FileCodingSessionStore(sessionsDir).save(
                io.github.lnyocly.ai4j.cli.session.StoredCodingSession.builder()
                        .sessionId("sess-exp-1")
                        .parentSessionId("sess-root-0")
                        .provider("ollama")
                        .protocol("chat")
                        .model("qwen3.5:4b")
                        .workspace(wsA.toString())
                        .summary("Export Demo")
                        .createdAtEpochMs(System.currentTimeMillis())
                        .updatedAtEpochMs(System.currentTimeMillis())
                        .build()
        );

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, wsA,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, false, false, true, null
        );
        try {
            daemon.start();
            String base = daemon.getUrl();

            // 1. Verify GET /session/export?includeTools=false
            ObjectNode expNoTools = httpJson("GET", base + "/session/export?includeTools=false&sessionId=sess-exp-1", token, wsA, null);
            String mdNoTools = CliJson.getString(expNoTools, "markdown");
            String filename = CliJson.getString(expNoTools, "filename");
            assertNotNull(mdNoTools);
            assertTrue(filename != null && filename.endsWith(".md"));
            assertTrue(mdNoTools.contains("## User"));
            assertTrue(mdNoTools.contains("List files in repo"));
            assertTrue(mdNoTools.contains("## Assistant"));
            assertTrue(mdNoTools.contains("Found README.md and pom.xml."));
            assertFalse("Tool calls must be omitted when includeTools=false", mdNoTools.contains("### Tool:"));

            // 2. Verify GET /session/export?includeTools=true
            ObjectNode expWithTools = httpJson("GET", base + "/session/export?includeTools=true&sessionId=sess-exp-1", token, wsA, null);
            String mdWithTools = CliJson.getString(expWithTools, "markdown");
            assertTrue("Tool calls must be included when includeTools=true", mdWithTools.contains("### Tool:"));
            assertTrue(mdWithTools.contains("README.md"));

            // 3. Verify GET /sessions exposes running, parentSessionId, forkedFromTurnId
            ObjectNode sessionsRes = httpJson("GET", base + "/sessions", token, wsA, null);
            ArrayNode sessionsArr = (ArrayNode) sessionsRes.get("sessions");
            assertNotNull(sessionsArr);
            assertTrue(sessionsArr.size() >= 1);
            ObjectNode first = (ObjectNode) sessionsArr.get(0);
            assertTrue(first.has("running"));
            assertEquals(false, first.get("running").asBoolean());
            assertEquals("sess-root-0", CliJson.getString(first, "parentSessionId"));
            assertEquals("t0", CliJson.getString(first, "forkedFromTurnId"));

            // 4. Verify REST Memory endpoints (/memory/save, /memory/list, /memory/delete, /memory/import-claude)
            ObjectNode saveBody = CliJson.newObject();
            saveBody.put("name", "Daemon Rule");
            saveBody.put("type", "project");
            saveBody.put("content", "Never block cross-workspace requests.");
            ObjectNode savedMem = httpJson("POST", base + "/memory/save", token, wsA, saveBody);
            assertTrue(savedMem.get("saved").asBoolean());
            String memId = CliJson.getString((ObjectNode) savedMem.get("memory"), "id");

            ObjectNode listMem = httpJson("GET", base + "/memory/list?scope=project&type=project", token, wsA, null);
            assertEquals(1, listMem.get("memories").size());

            ObjectNode importDry = httpJson("POST", base + "/memory/import-claude", token, wsA, CliJson.newObject().put("dryRun", true));
            assertEquals(0, importDry.get("importedCount").asInt());

            ObjectNode delMem = httpJson("POST", base + "/memory/delete", token, wsA,
                    CliJson.newObject().put("id", memId).put("scope", "project"));
            assertTrue(delMem.get("deleted").asBoolean());

            // 5. Verify GET /session/checkpoints & cross-workspace isolation between wsA and wsB
            ObjectNode cpA = httpJson("GET", base + "/session/checkpoints?sessionId=sess-exp-1", token, wsA, null);
            assertTrue(cpA.has("checkpoints"));
            assertEquals(false, cpA.get("canRedo").asBoolean());

            ObjectNode initB = httpJson("GET", base + "/initialize", token, wsB, null);
            assertEquals(wsB.toRealPath().toString(), CliJson.getString(initB, "workspace"));

            // 6. Verify POST /session/dismiss-interrupted over HTTP
            ObjectNode dismissRes = httpJson("POST", base + "/session/dismiss-interrupted", token, wsA, CliJson.newObject());
            assertTrue(dismissRes.has("dismissed"));
        } finally {
            daemon.close();
        }
    }

    @Test
    public void testShellProfileProviderWiredIntoRpcAgentFactoryAndSettings() {
        // 1. RuntimeSettingsStore uses DefaultShellProfileProvider.listProfiles()
        List<String> shells = RuntimeSettingsStore.detectAvailableShells();
        assertNotNull(shells);
        assertTrue(shells.contains(DefaultShellProfileProvider.PROFILE_AUTO));
        DefaultShellProfileProvider provider = new DefaultShellProfileProvider();
        List<ShellProfile> detected = provider.listProfiles();
        assertFalse(detected.isEmpty());
        assertTrue("Expected first detected shell profile id in availableShells",
                shells.contains(detected.get(0).getId()));

        // 2. RpcAgentFactory resolves shell.profile into CodingAgentOptions and LocalShellCommandExecutor
        RpcAgentFactory factory = new RpcAgentFactory(null);
        final String chosenId = detected.get(0).getId();
        factory.setShellProfileSupplier(new Supplier<String>() {
            @Override
            public String get() {
                return chosenId;
            }
        });
        ShellProfile active = factory.resolveActiveShellProfile();
        assertNotNull(active);
        assertEquals(chosenId, active.getId());

        CodeCommandOptions cmdOpts = new CodeCommandOptions(
                false, null, io.github.lnyocly.ai4j.service.PlatformType.OLLAMA,
                io.github.lnyocly.ai4j.cli.CliProtocol.CHAT,
                "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                isolatedHome.toString(), null, null, null, null,
                16, null, null, null, null, false, false
        );
        CodingAgentOptions codingOptions = factory.buildCodingOptions(cmdOpts, null, null);
        assertEquals(chosenId, codingOptions.getShellProfile());

        LocalShellCommandExecutor executor = factory.createLocalShellCommandExecutor(
                WorkspaceContext.builder().rootPath(isolatedHome.toString()).build(), 5000L
        );
        assertEquals(chosenId, executor.resolveActiveProfile().getId());
    }

    private static ObjectNode httpJson(String method, String urlStr, String token, Path workspace, ObjectNode body) throws Exception {
        String sep = urlStr.contains("?") ? "&" : "?";
        String fullUrl = urlStr + sep + "workspace=" + URLEncoder.encode(workspace.toString(), "UTF-8");
        HttpURLConnection conn = (HttpURLConnection) new URL(fullUrl).openConnection();
        conn.setRequestMethod(method);
        conn.setRequestProperty(Ai4jHttpDaemonServer.HEADER_TOKEN, token);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        if (body != null) {
            conn.setDoOutput(true);
            byte[] bytes = CliJson.toJson(body).getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
        }
        int status = conn.getResponseCode();
        InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        if (in != null) {
            byte[] chunk = new byte[4096];
            int n;
            while ((n = in.read(chunk)) != -1) {
                buf.write(chunk, 0, n);
            }
            in.close();
        }
        String text = new String(buf.toByteArray(), StandardCharsets.UTF_8);
        assertEquals("Unexpected HTTP status for " + method + " " + urlStr + ": " + text, 200, status);
        return CliJson.parseObject(text);
    }
}
