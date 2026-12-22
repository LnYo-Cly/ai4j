package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * End-to-end HTTP tests for {@code /harness/da-sessions} mounted on the shared daemon:
 * authentication, human-only takeover gate, input forwarding pause guard, export traversal
 * rejection, preview frame polling, and token redaction across all response bodies.
 */
public class HarnessDaSessionRoutesTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void httpRoutesEnforceAuthHumanTakeoverGateAndSanitizeResponses() throws Exception {
        Path ws = tmp.newFolder("ws-da-routes").toPath();
        Path daemonFile = tmp.newFolder("daemon-home").toPath().resolve("daemon.json");
        final DaSessionTestSupport.StubBridgeServer stub =
                new DaSessionTestSupport.StubBridgeServer(DaSessionTestSupport.BRIDGE_TOKEN);
        final DaSessionTestSupport.StubBridgeWebSocketServer wsStub =
                new DaSessionTestSupport.StubBridgeWebSocketServer(DaSessionTestSupport.BRIDGE_TOKEN);
        DaSessionTestSupport.FakeExecutor executor = new DaSessionTestSupport.FakeExecutor();
        executor.listOutput = "[{\"session_id\":\"sess-http\",\"url\":\"https://example.com/login\","
                + "\"paused_for_human\":false}]";
        DaSessionTestSupport.FakeLauncher launcher = new DaSessionTestSupport.FakeLauncher();
        launcher.handshakeJson = stub.handshakeJson(wsStub.wsUrl());
        DaSessionProcessManager mgr = new DaSessionProcessManager(Collections.<String, String>emptyMap(), "da",
                executor, launcher, 1500L, Long.MAX_VALUE);

        Path previewDir = ws.resolve(".da").resolve("sessions").resolve("sess-file");
        Files.createDirectories(previewDir);
        byte[] pngBytes = new byte[]{9, 8, 7, 6};
        Files.write(previewDir.resolve("preview.png"), pngBytes);
        Files.write(previewDir.resolve("preview.json"),
                ("{\"url\":\"https://file.example\",\"paused_for_human\":true,"
                        + "\"token\":\"meta-secret-999999\"}").getBytes(StandardCharsets.UTF_8));

        String ownerToken = "owner-token-da-session-77";
        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, ownerToken, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonFile);
        daemon.setDaSessionRoutes(new HarnessDaSessionRoutes(mgr));
        try {
            daemon.start();
            String base = daemon.getUrl();

            // 1. Unauthenticated requests are rejected by the daemon auth layer.
            assertEquals(401, http("GET", base + "/harness/da-sessions", null, ws, null).status);
            assertEquals(401, http("POST", base + "/harness/da-sessions/sess-http/bridge/start",
                    null, ws, "{}").status);

            // 2. Owner list works and the /api prefix is stripped by the daemon.
            DaSessionTestSupport.HttpResult list = http("GET", base + "/api/harness/da-sessions",
                    ownerToken, ws, null);
            assertEquals(200, list.status);
            ObjectNode listJson = CliJson.parseObject(list.body);
            assertTrue(listJson.path("ok").asBoolean());
            assertEquals(1, listJson.path("sessions").size());
            assertEquals("sess-http", listJson.path("sessions").get(0).path("session_id").asText());

            // 3. Start managed bridge; token must never appear in the response.
            DaSessionTestSupport.HttpResult start = http("POST",
                    base + "/harness/da-sessions/sess-http/bridge/start", ownerToken, ws,
                    "{\"privacy_mode\":true}");
            assertEquals(200, start.status);
            assertFalse(start.body.contains(DaSessionTestSupport.BRIDGE_TOKEN));
            ObjectNode startJson = CliJson.parseObject(start.body);
            assertEquals(Boolean.TRUE, startJson.path("bridge_attached").asBoolean());
            assertEquals(Boolean.TRUE, startJson.path("bridge_ready").asBoolean());
            assertEquals(Boolean.TRUE, startJson.path("privacy_mode").asBoolean());
            assertEquals("Privacy must be applied through the real /privacy route",
                    1, stub.privacyBodies.size());

            // 4. Input forwarding is rejected (409) while paused_for_human is false.
            DaSessionTestSupport.HttpResult inputBefore = http("POST",
                    base + "/harness/da-sessions/sess-http/input", ownerToken, ws,
                    "{\"type\":\"mouse\",\"x\":1,\"y\":2}");
            assertEquals(409, inputBefore.status);
            assertEquals("SESSION_NOT_PAUSED_FOR_HUMAN",
                    CliJson.parseObject(inputBefore.body).path("errorCode").asText());
            assertEquals(0, wsStub.upgradeCount.get());

            // 5. Pause (with privacy flags) opens human takeover and input forwarding.
            DaSessionTestSupport.HttpResult pause = http("POST",
                    base + "/harness/da-sessions/sess-http/pause", ownerToken, ws,
                    "{\"privacy_mode\":true,\"suppress_recording\":true}");
            assertEquals(200, pause.status);
            ObjectNode pauseJson = CliJson.parseObject(pause.body);
            assertEquals(Boolean.TRUE, pauseJson.path("paused_for_human").asBoolean());
            assertEquals(Boolean.TRUE, pauseJson.path("privacy_mode").asBoolean());
            assertFalse("The bridge reports no suppress_recording state",
                    pauseJson.has("suppress_recording"));
            assertTrue(stub.pauseBodies.get(0).contains("suppress_recording"));
            assertFalse("privacy_mode is not a /pause field",
                    stub.pauseBodies.get(0).contains("privacy_mode"));

            DaSessionTestSupport.HttpResult input = http("POST",
                    base + "/harness/da-sessions/sess-http/input", ownerToken, ws,
                    "{\"type\":\"key\",\"key\":\"Enter\"}");
            assertEquals(200, input.status);
            assertEquals(Boolean.TRUE, CliJson.parseObject(input.body).path("forwarded").asBoolean());
            assertEquals("Input must reach the bridge websocket", 1, wsStub.upgradeCount.get());
            assertEquals(2, wsStub.receivedMessages.size());
            assertTrue("The bridge has no HTTP /input route", stub.inputBodies.isEmpty());

            // 6. Export traversal is rejected; valid export works and overwrite is guarded.
            DaSessionTestSupport.HttpResult badExport = http("POST",
                    base + "/harness/da-sessions/sess-http/export", ownerToken, ws,
                    "{\"path\":\"../escape.yaml\"}");
            assertEquals(400, badExport.status);
            assertEquals("INVALID_EXPORT_PATH",
                    CliJson.parseObject(badExport.body).path("errorCode").asText());

            DaSessionTestSupport.HttpResult okExport = http("POST",
                    base + "/harness/da-sessions/sess-http/export", ownerToken, ws,
                    "{\"path\":\"cases/login.yaml\"}");
            assertEquals(200, okExport.status);
            assertEquals("cases/login.yaml", CliJson.parseObject(okExport.body).path("path").asText());
            assertTrue(Files.isRegularFile(ws.resolve("cases").resolve("login.yaml")));

            DaSessionTestSupport.HttpResult existsExport = http("POST",
                    base + "/harness/da-sessions/sess-http/export", ownerToken, ws,
                    "{\"path\":\"cases/login.yaml\"}");
            assertEquals(409, existsExport.status);
            assertEquals("EXPORT_TARGET_EXISTS",
                    CliJson.parseObject(existsExport.body).path("errorCode").asText());

            DaSessionTestSupport.HttpResult overwriteExport = http("POST",
                    base + "/harness/da-sessions/sess-http/export", ownerToken, ws,
                    "{\"path\":\"cases/login.yaml\",\"overwrite\":true}");
            assertEquals(200, overwriteExport.status);

            // 7. Invalid/flag-like session ids are rejected before any command or process spawn.
            DaSessionTestSupport.HttpResult badId = http("GET",
                    base + "/harness/da-sessions/-rf/status", ownerToken, ws, null);
            assertEquals(400, badId.status);
            assertEquals("INVALID_SESSION_ID",
                    CliJson.parseObject(badId.body).path("errorCode").asText());
            DaSessionTestSupport.HttpResult flagId = http("POST",
                    base + "/harness/da-sessions/--force/bridge/start", ownerToken, ws, "{}");
            assertEquals(400, flagId.status);
            assertEquals("INVALID_SESSION_ID",
                    CliJson.parseObject(flagId.body).path("errorCode").asText());

            // 8. Agent/Worker credentials may read but cannot pause/resume/input/export.
            DaemonAuthManager.IssuedScopedCredential agentCred =
                    daemon.issueAgentCredential("agent-da", "sess-agent", 60000L);
            DaSessionTestSupport.HttpResult agentResume = http("POST",
                    base + "/harness/da-sessions/sess-http/resume", agentCred.getToken(), ws, "{}");
            assertEquals(403, agentResume.status);
            assertEquals("HUMAN_CREDENTIAL_REQUIRED",
                    CliJson.parseObject(agentResume.body).path("errorCode").asText());
            DaSessionTestSupport.HttpResult agentList = http("GET",
                    base + "/harness/da-sessions", agentCred.getToken(), ws, null);
            assertEquals(200, agentList.status);

            // 9. Preview/frame polling returns sanitized metadata and base64 PNG.
            DaSessionTestSupport.HttpResult preview = http("GET",
                    base + "/harness/da-sessions/sess-file/preview", ownerToken, ws, null);
            assertEquals(200, preview.status);
            ObjectNode previewJson = CliJson.parseObject(preview.body);
            assertEquals(Boolean.TRUE, previewJson.path("available").asBoolean());
            assertEquals(Boolean.TRUE, previewJson.path("frame_available").asBoolean());
            assertEquals("[REDACTED]", previewJson.path("meta").path("token").asText());
            assertFalse(preview.body.contains("meta-secret-999999"));

            DaSessionTestSupport.HttpResult frame = http("GET",
                    base + "/harness/da-sessions/sess-file/frame", ownerToken, ws, null);
            assertEquals(200, frame.status);
            ObjectNode frameJson = CliJson.parseObject(frame.body);
            assertEquals("image/png", frameJson.path("content_type").asText());
            assertTrue(java.util.Arrays.equals(pngBytes,
                    Base64.getDecoder().decode(frameJson.path("png_base64").asText())));
            assertFalse(frame.body.contains("meta-secret-999999"));

            // 10. Method mismatch and stop/cleanup.
            assertEquals(405, http("DELETE", base + "/harness/da-sessions", ownerToken, ws, null).status);
            DaSessionTestSupport.HttpResult stop = http("POST",
                    base + "/harness/da-sessions/sess-http/bridge/stop", ownerToken, ws, "{}");
            assertEquals(200, stop.status);
            assertEquals(Boolean.TRUE, CliJson.parseObject(stop.body).path("stopped").asBoolean());
            assertTrue(launcher.handles.get(0).destroyed);
            assertFalse(stop.body.contains(DaSessionTestSupport.BRIDGE_TOKEN));
        } finally {
            daemon.close();
            stub.close();
            wsStub.close();
        }
    }

    private static DaSessionTestSupport.HttpResult http(String method, String url, String token,
                                                        Path workspace, String jsonBody) throws Exception {
        return DaSessionTestSupport.http(method, url, token, workspace, jsonBody);
    }
}
