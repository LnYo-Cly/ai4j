package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceLifecycleState;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class TuiA2uiBridgeTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void shouldStreamInlineA2uiAndArchiveOnNextTurn() throws Exception {
        final List<String> events = new CopyOnWriteArrayList<String>();
        TuiA2uiBridge bridge = new TuiA2uiBridge(tmp.getRoot().toPath(), new TuiA2uiBridge.HostHooks() {
            @Override
            public void emitEvent(String type, Map<String, Object> data) {
                events.add(type + ":" + data.get("surfaceId") + ":" + data.get("state"));
            }

            @Override
            public void emitToolPhaseUpdate(String callId, String phase, String message) {
            }
        });

        bridge.onTurnStarted("turn-1");
        String stream = "Summary below.\n<a2ui surface=\"card_1\" title=\"Metrics\">\n$/v = \"99%\"\nroot = Card(Text($/v, \"h2\"))\n</a2ui>\nDone.";
        StringBuilder prose = new StringBuilder();
        for (int i = 0; i < stream.length(); i += 7) {
            prose.append(bridge.filterAssistantDelta("turn-1", stream.substring(i, Math.min(stream.length(), i + 7))));
        }
        TuiA2uiBridge.TurnFinishResult finish = bridge.finishTurn("turn-1", stream, false);
        prose.append(finish.trailingProse);

        Assert.assertTrue(prose.toString().contains("Summary below."));
        Assert.assertFalse("Raw <a2ui> tag must not leak into prose", prose.toString().contains("<a2ui"));
        Assert.assertTrue(events.contains("a2ui.surface:card_1:active"));
        Assert.assertEquals(A2uiSurfaceLifecycleState.ACTIVE, bridge.getDispatcher().getSurface("card_1").getState());

        // Starting a new turn archives the previous active inline surface (D3)
        bridge.onTurnStarted("turn-2");
        Assert.assertTrue(events.contains("a2ui.state:card_1:archived"));
        Assert.assertEquals(A2uiSurfaceLifecycleState.ARCHIVED, bridge.getDispatcher().getSurface("card_1").getState());
    }

    @Test
    public void shouldBlockOnAskUserFormSubmitCompactValuesAndExpireOnCancel() throws Exception {
        final List<String> events = new CopyOnWriteArrayList<String>();
        final TuiA2uiBridge bridge = new TuiA2uiBridge(tmp.getRoot().toPath(), new TuiA2uiBridge.HostHooks() {
            @Override
            public void emitEvent(String type, Map<String, Object> data) {
                events.add(type + ":" + data.get("surfaceId") + ":" + data.get("state"));
            }

            @Override
            public void emitToolPhaseUpdate(String callId, String phase, String message) {
            }
        });

        String argsJson = "{"
                + "\"surfaceId\":\"release_form\","
                + "\"question\":\"Configure release\","
                + "\"fields\":["
                + "  {\"name\":\"env\",\"label\":\"Env\",\"type\":\"select\",\"options\":[\"staging\",\"prod\"],\"defaultValue\":\"staging\",\"required\":true},"
                + "  {\"name\":\"canary\",\"label\":\"Canary\",\"type\":\"boolean\",\"defaultValue\":true}"
                + "]"
                + "}";
        final A2uiEnvelope env = A2uiHostTools.tryCompileSurface(CliJson.parseObjectOrNull(argsJson), "Configure release");
        Assert.assertNotNull(env);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<String> future = pool.submit(() -> bridge.askUserA2uiForm("call-1", "turn-1", env, "Configure release"));
            long deadline = System.currentTimeMillis() + 3000L;
            while (!events.contains("a2ui.surface:release_form:active") && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L);
            }
            Assert.assertTrue(events.contains("a2ui.surface:release_form:active"));

            ObjectNode submitBody = CliJson.parseObjectOrNull(
                    "{\"surfaceId\":\"release_form\",\"name\":\"submitForm\",\"dataModel\":{\"env\":\"prod\",\"canary\":false}}");
            A2uiDaemonHandler.Response resp = A2uiDaemonHandler.handle("POST", "/a2ui/action", submitBody, bridge);
            Assert.assertEquals(200, resp.status);
            Assert.assertEquals("submitted", resp.payload.get("state"));

            String toolOutput = future.get(3, TimeUnit.SECONDS);
            Assert.assertTrue(toolOutput.contains("\"prod\""));
            Assert.assertFalse("Compact tool answer must not include raw wire components", toolOutput.contains("createSurface"));

            // Second submission on already-submitted form is rejected with 409 (D3)
            A2uiDaemonHandler.Response dup = A2uiDaemonHandler.handle("POST", "/a2ui/action", submitBody, bridge);
            Assert.assertEquals(409, dup.status);

            // Second blocking form expires cleanly when session cancels (D3)
            String args2 = "{\"surfaceId\":\"cancel_form\",\"question\":\"Cancel me\",\"fields\":[{\"name\":\"x\",\"type\":\"text\"}]}";
            final A2uiEnvelope env2 = A2uiHostTools.tryCompileSurface(CliJson.parseObjectOrNull(args2), "Cancel me");
            Future<String> future2 = pool.submit(() -> bridge.askUserA2uiForm("call-2", "turn-1", env2, "Cancel me"));
            deadline = System.currentTimeMillis() + 3000L;
            while (!events.contains("a2ui.surface:cancel_form:active") && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L);
            }
            bridge.expirePendingBlockingSurfaces("Turn cancelled");
            String expiredOut = future2.get(3, TimeUnit.SECONDS);
            Assert.assertTrue(expiredOut.contains("\"expired\":true"));
            Assert.assertEquals(A2uiSurfaceLifecycleState.EXPIRED, bridge.getDispatcher().getSurface("cancel_form").getState());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void shouldEnforceIsolatedRpcAllowlistAndWorkspacePathBoundary() throws Exception {
        Path ws = tmp.getRoot().toPath();
        Files.write(ws.resolve("README.md"), "hello".getBytes(StandardCharsets.UTF_8));
        TuiA2uiBridge bridge = new TuiA2uiBridge(ws, null);

        // 1. Valid in-workspace path passes
        ObjectNode okReq = CliJson.parseObjectOrNull(
                "{\"callId\":\"c1\",\"name\":\"studio.validatePath\",\"args\":{\"path\":\"README.md\"}}");
        A2uiDaemonHandler.Response okResp = A2uiDaemonHandler.handle("POST", "/a2ui/rpc", okReq, bridge);
        Assert.assertEquals(200, okResp.status);
        @SuppressWarnings("unchecked")
        Map<String, Object> okResult = (Map<String, Object>) okResp.payload.get("result");
        Assert.assertEquals(Boolean.TRUE, okResult.get("valid"));
        Assert.assertEquals(Boolean.TRUE, okResult.get("exists"));

        // 2. Traversal path rejected inside workspace boundary
        ObjectNode escReq = CliJson.parseObjectOrNull(
                "{\"callId\":\"c2\",\"name\":\"studio.validatePath\",\"args\":{\"path\":\"../../etc/passwd\"}}");
        A2uiDaemonHandler.Response escResp = A2uiDaemonHandler.handle("POST", "/a2ui/rpc", escReq, bridge);
        Assert.assertEquals(200, escResp.status);
        @SuppressWarnings("unchecked")
        Map<String, Object> escResult = (Map<String, Object>) escResp.payload.get("result");
        Assert.assertEquals(Boolean.FALSE, escResult.get("valid"));

        // 3. Coding Agent tool 'bash' MUST be denied with HTTP 403 (D2 physical isolation)
        ObjectNode bashReq = CliJson.parseObjectOrNull(
                "{\"callId\":\"c3\",\"name\":\"bash\",\"args\":{\"command\":\"whoami\"}}");
        A2uiDaemonHandler.Response bashResp = A2uiDaemonHandler.handle("POST", "/a2ui/rpc", bashReq, bridge);
        Assert.assertEquals(403, bashResp.status);
        Assert.assertEquals("FUNCTION_NOT_ALLOWED", bashResp.payload.get("errorCode"));

        // 4. File search finds README.md
        ObjectNode searchReq = CliJson.parseObjectOrNull(
                "{\"callId\":\"c4\",\"name\":\"studio.searchFiles\",\"args\":{\"query\":\"readme\"}}");
        A2uiDaemonHandler.Response searchResp = A2uiDaemonHandler.handle("POST", "/a2ui/rpc", searchReq, bridge);
        Assert.assertEquals(200, searchResp.status);
        @SuppressWarnings("unchecked")
        Map<String, Object> searchResult = (Map<String, Object>) searchResp.payload.get("result");
        Assert.assertTrue(String.valueOf(searchResult.get("matches")).contains("README.md"));
    }

    @Test
    public void shouldProtectDaemonA2uiEndpointsBehindAuthToken() throws Exception {
        Path ws = tmp.getRoot().toPath();
        String token = "test-secret-token-a2ui";
        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null,
                ApprovalMode.SAFE, true, false, false, null);
        daemon.start();
        try {
            int port = daemon.getPort();
            // Unauthenticated request MUST fail with 401 (D2)
            HttpURLConnection unauth = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/a2ui/surfaces").openConnection();
            unauth.setRequestMethod("GET");
            Assert.assertEquals(401, unauth.getResponseCode());
            unauth.disconnect();

            // Authenticated GET /a2ui/surfaces succeeds
            HttpURLConnection authGet = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/a2ui/surfaces").openConnection();
            authGet.setRequestMethod("GET");
            authGet.setRequestProperty("Authorization", "Bearer " + token);
            Assert.assertEquals(200, authGet.getResponseCode());
            String body = readStream(authGet.getInputStream());
            Assert.assertTrue(body.contains("\"version\":\"1.0\""));
            authGet.disconnect();

            // Authenticated POST /a2ui/rpc for bash returns 403
            HttpURLConnection authRpc = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/a2ui/rpc").openConnection();
            authRpc.setRequestMethod("POST");
            authRpc.setRequestProperty("Authorization", "Bearer " + token);
            authRpc.setRequestProperty("Content-Type", "application/json");
            authRpc.setDoOutput(true);
            byte[] payload = "{\"callId\":\"x1\",\"name\":\"bash\",\"args\":{}}".getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = authRpc.getOutputStream()) {
                os.write(payload);
            }
            Assert.assertEquals(403, authRpc.getResponseCode());
            authRpc.disconnect();
        } finally {
            daemon.close();
        }
    }

    private static String readStream(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = in.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
