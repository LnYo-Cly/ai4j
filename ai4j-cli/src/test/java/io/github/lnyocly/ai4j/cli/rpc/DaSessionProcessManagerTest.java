package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies the controlled {@code da session preview-bridge} manager against the real
 * {@code da 0.3.18} contract: {@code http_url}/{@code ws_url} handshake parsing, loopback-only
 * endpoints, WebSocket human input forwarding (the bridge has no HTTP {@code /input}),
 * fail-closed pause gating, privacy handling through the routes the bridge really has,
 * workspace-confined export, session id validation, Bearer token redaction, and child process
 * cleanup.
 */
public class DaSessionProcessManagerTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static DaSessionProcessManager manager(DaSessionTestSupport.FakeExecutor executor,
                                                   DaSessionTestSupport.FakeLauncher launcher) {
        return new DaSessionProcessManager(Collections.<String, String>emptyMap(), "da",
                executor, launcher, 1500L, Long.MAX_VALUE);
    }

    @Test
    public void loopbackValidationRejectsNonLoopbackEndpoints() {
        assertTrue(DaSessionBridgeSupport.isLoopbackHost("127.0.0.1"));
        assertTrue(DaSessionBridgeSupport.isLoopbackHost("localhost"));
        assertTrue(DaSessionBridgeSupport.isLoopbackHost("::1"));
        assertTrue(DaSessionBridgeSupport.isLoopbackHost("[::1]"));
        assertTrue(DaSessionBridgeSupport.isLoopbackHost("127.0.0.2"));
        assertFalse(DaSessionBridgeSupport.isLoopbackHost("10.0.0.1"));
        assertFalse(DaSessionBridgeSupport.isLoopbackHost("example.com"));
        assertFalse(DaSessionBridgeSupport.isLoopbackHost("0.0.0.0"));

        assertEquals("http://127.0.0.1:8080",
                DaSessionBridgeSupport.validateLoopbackBaseUrl("http://127.0.0.1:8080"));
        assertEquals("http://127.0.0.1:8080",
                DaSessionBridgeSupport.validateLoopbackBaseUrl("http://localhost:8080"));

        assertRejectedEndpoint("http://10.0.0.1:8080", "BRIDGE_ENDPOINT_NOT_LOOPBACK");
        assertRejectedEndpoint("http://example.com:8080", "BRIDGE_ENDPOINT_NOT_LOOPBACK");
        assertRejectedEndpoint("https://127.0.0.1:8080", "BRIDGE_ENDPOINT_NOT_LOOPBACK");
        assertRejectedEndpoint("http://127.0.0.1:8080/sub", "BRIDGE_ENDPOINT_INVALID");
        assertRejectedEndpoint("http://127.0.0.1", "BRIDGE_ENDPOINT_INVALID");
        assertRejectedEndpoint("http://user@127.0.0.1:8080", "BRIDGE_ENDPOINT_INVALID");
    }

    @Test
    public void websocketEndpointValidationRejectsNonLoopbackAndTokenSmugglingShapes() {
        assertEquals("ws://127.0.0.1:8080/ws",
                DaSessionBridgeSupport.validateLoopbackWebSocketUrl("ws://127.0.0.1:8080/ws"));
        assertEquals("ws://127.0.0.1:8080/ws",
                DaSessionBridgeSupport.validateLoopbackWebSocketUrl("ws://localhost:8080/ws"));
        assertEquals("ws://[::1]:8080/ws",
                DaSessionBridgeSupport.validateLoopbackWebSocketUrl("ws://[::1]:8080/ws"));

        assertRejectedWebSocket("ws://10.0.0.1:8080/ws", "BRIDGE_ENDPOINT_NOT_LOOPBACK");
        assertRejectedWebSocket("ws://example.com:8080/ws", "BRIDGE_ENDPOINT_NOT_LOOPBACK");
        assertRejectedWebSocket("wss://127.0.0.1:8080/ws", "BRIDGE_ENDPOINT_NOT_LOOPBACK");
        assertRejectedWebSocket("http://127.0.0.1:8080/ws", "BRIDGE_ENDPOINT_NOT_LOOPBACK");
        assertRejectedWebSocket("ws://127.0.0.1/ws", "BRIDGE_ENDPOINT_INVALID");
        assertRejectedWebSocket("ws://user@127.0.0.1:8080/ws", "BRIDGE_ENDPOINT_INVALID");
        assertRejectedWebSocket("ws://127.0.0.1:8080/ws?token=secret", "BRIDGE_ENDPOINT_INVALID");
        assertRejectedWebSocket("ws://127.0.0.1:8080/ws#frag", "BRIDGE_ENDPOINT_INVALID");
        assertRejectedWebSocket("ws://127.0.0.1:8080", "BRIDGE_ENDPOINT_INVALID");
        assertRejectedWebSocket(null, "BRIDGE_ENDPOINT_INVALID");
    }

    @Test
    public void realHandshakeShapeIsParsedAndUnsupportedProtocolIsRefused() {
        ObjectNode node = CliJson.newObject();
        node.put("ok", true);
        node.put("protocol_version", 1);
        node.put("session_id", "s-1");
        node.put("bind", "127.0.0.1:46552");
        node.put("http_url", "http://127.0.0.1:46552");
        node.put("ws_url", "ws://127.0.0.1:46552/ws");
        node.put("token", DaSessionTestSupport.BRIDGE_TOKEN);
        node.put("target_id", "T");
        node.put("format", "jpeg");
        node.put("quality", 80);

        DaSessionBridgeSupport.BridgeHandshake handshake = DaSessionBridgeSupport.parseHandshakeNode(node);
        assertNotNull(handshake);
        assertEquals("http://127.0.0.1:46552", handshake.baseUrl);
        assertEquals("ws://127.0.0.1:46552/ws", handshake.wsUrl);
        assertEquals(DaSessionTestSupport.BRIDGE_TOKEN, handshake.token);

        ObjectNode bindOnly = CliJson.newObject();
        bindOnly.put("bind", "127.0.0.1:46552");
        bindOnly.put("token", DaSessionTestSupport.BRIDGE_TOKEN);
        DaSessionBridgeSupport.BridgeHandshake fromBind = DaSessionBridgeSupport.parseHandshakeNode(bindOnly);
        assertNotNull(fromBind);
        assertEquals("http://127.0.0.1:46552", fromBind.baseUrl);
        assertNull("No ws_url announced means no input channel", fromBind.wsUrl);

        // `http_url` alone (no `bind`, no `port`) must still resolve the HTTP base URL.
        ObjectNode httpUrlOnly = CliJson.newObject();
        httpUrlOnly.put("http_url", "http://127.0.0.1:46552");
        httpUrlOnly.put("token", DaSessionTestSupport.BRIDGE_TOKEN);
        DaSessionBridgeSupport.BridgeHandshake fromHttpUrl = DaSessionBridgeSupport.parseHandshakeNode(httpUrlOnly);
        assertNotNull("http_url must be a recognized handshake field", fromHttpUrl);
        assertEquals("http://127.0.0.1:46552", fromHttpUrl.baseUrl);

        ObjectNode future = node.deepCopy();
        future.put("protocol_version", 2);
        try {
            DaSessionBridgeSupport.parseHandshakeNode(future);
            fail("Expected unsupported protocol_version rejection");
        } catch (DaSessionException ex) {
            assertEquals("BRIDGE_PROTOCOL_UNSUPPORTED", ex.errorCode);
        }

        ObjectNode nonLoopbackWs = node.deepCopy();
        nonLoopbackWs.put("ws_url", "ws://10.1.2.3:46552/ws");
        try {
            DaSessionBridgeSupport.parseHandshakeNode(nonLoopbackWs);
            fail("Expected non-loopback ws_url rejection");
        } catch (DaSessionException ex) {
            assertEquals("BRIDGE_ENDPOINT_NOT_LOOPBACK", ex.errorCode);
        }
    }

    private static void assertRejectedEndpoint(String url, String expectedCode) {
        try {
            DaSessionBridgeSupport.validateLoopbackBaseUrl(url);
            fail("Expected loopback rejection for " + url);
        } catch (DaSessionException ex) {
            assertEquals(expectedCode, ex.errorCode);
        }
    }

    private static void assertRejectedWebSocket(String url, String expectedCode) {
        try {
            DaSessionBridgeSupport.validateLoopbackWebSocketUrl(url);
            fail("Expected websocket endpoint rejection for " + url);
        } catch (DaSessionException ex) {
            assertEquals(expectedCode, ex.errorCode);
        }
    }

    @Test
    public void startBridgeRejectsNonLoopbackHandshakeAndDestroysChild() throws Exception {
        Path ws = tmp.newFolder("ws-loopback").toPath();
        DaSessionTestSupport.FakeExecutor executor = new DaSessionTestSupport.FakeExecutor();
        DaSessionTestSupport.FakeLauncher launcher = new DaSessionTestSupport.FakeLauncher();
        launcher.handshakeJson = "{\"http_url\":\"http://10.0.0.1:4321\",\"token\":\""
                + DaSessionTestSupport.BRIDGE_TOKEN + "\"}";
        DaSessionProcessManager mgr = manager(executor, launcher);
        try {
            mgr.startBridge(ws, "sess-1", false, false);
            fail("Expected non-loopback handshake rejection");
        } catch (DaSessionException ex) {
            assertEquals("BRIDGE_ENDPOINT_NOT_LOOPBACK", ex.errorCode);
        }
        assertEquals(1, launcher.handles.size());
        assertTrue("Child process must be destroyed after rejected handshake", launcher.handles.get(0).destroyed);
        mgr.close();
    }

    @Test
    public void bridgeLaunchNeverPassesUnsupportedFlagsAndAppliesPrivacyThroughRealRoute() throws Exception {
        Path ws = tmp.newFolder("ws-flags").toPath();
        DaSessionTestSupport.StubBridgeServer stub =
                new DaSessionTestSupport.StubBridgeServer(DaSessionTestSupport.BRIDGE_TOKEN);
        DaSessionTestSupport.FakeExecutor executor = new DaSessionTestSupport.FakeExecutor();
        DaSessionTestSupport.FakeLauncher launcher = new DaSessionTestSupport.FakeLauncher();
        launcher.handshakeJson = stub.handshakeJson(null);
        DaSessionProcessManager mgr = manager(executor, launcher);
        try {
            Map<String, Object> started = mgr.startBridge(ws, "sess-flags", false, false);
            assertEquals(Boolean.TRUE, started.get("bridge_attached"));
            List<String> command = launcher.commands.get(0);
            assertTrue(command.contains("preview-bridge"));
            assertFalse("da 0.3.18 has no --privacy-mode flag", command.contains("--privacy-mode"));
            assertFalse("da 0.3.18 has no --suppress-recording flag", command.contains("--suppress-recording"));
            assertTrue("No privacy route call without a privacy request", stub.privacyBodies.isEmpty());

            Map<String, Object> privacy = mgr.startBridge(ws, "sess-privacy", true, false);
            assertEquals(Boolean.TRUE, privacy.get("privacy_mode"));
            assertEquals(1, stub.privacyBodies.size());
            assertTrue(CliJson.parseObject(stub.privacyBodies.get(0)).path("enabled").asBoolean());

            try {
                mgr.startBridge(ws, "sess-suppress", false, true);
                fail("suppress_recording cannot be honored at bridge launch");
            } catch (DaSessionException ex) {
                assertEquals(409, ex.status);
                assertEquals("PRIVACY_MODE_UNSUPPORTED", ex.errorCode);
            }
            assertEquals("Rejected launch must not spawn a child", 2, launcher.commands.size());
        } finally {
            mgr.close();
            stub.close();
        }
    }
    @Test
    public void inputForwardingUsesBridgeWebSocketAndRequiresPausedForHuman() throws Exception {
        Path ws = tmp.newFolder("ws-input").toPath();
        DaSessionTestSupport.StubBridgeServer stub =
                new DaSessionTestSupport.StubBridgeServer(DaSessionTestSupport.BRIDGE_TOKEN);
        DaSessionTestSupport.StubBridgeWebSocketServer wsStub =
                new DaSessionTestSupport.StubBridgeWebSocketServer(DaSessionTestSupport.BRIDGE_TOKEN);
        DaSessionTestSupport.FakeExecutor executor = new DaSessionTestSupport.FakeExecutor();
        DaSessionTestSupport.FakeLauncher launcher = new DaSessionTestSupport.FakeLauncher();
        launcher.handshakeJson = stub.handshakeJson(wsStub.wsUrl());
        DaSessionProcessManager mgr = manager(executor, launcher);
        try {
            Map<String, Object> started = mgr.startBridge(ws, "sess-input", false, false);
            assertEquals(Boolean.TRUE, started.get("bridge_attached"));
            assertEquals(Boolean.TRUE, started.get("bridge_ready"));
            assertEquals(Boolean.FALSE, started.get("paused_for_human"));

            ObjectNode event = CliJson.newObject();
            event.put("type", "mouse");
            event.put("x", 10);
            event.put("y", 20);
            try {
                mgr.forwardInput(ws, "sess-input", event);
                fail("Input forwarding must be rejected while paused_for_human is false");
            } catch (DaSessionException ex) {
                assertEquals(409, ex.status);
                assertEquals("SESSION_NOT_PAUSED_FOR_HUMAN", ex.errorCode);
            }
            assertEquals("No websocket upgrade before takeover", 0, wsStub.upgradeCount.get());
            assertTrue("Bridge must not receive input before pause", wsStub.receivedMessages.isEmpty());

            Map<String, Object> paused = mgr.pause(ws, "sess-input", null, Boolean.TRUE);
            assertEquals(Boolean.TRUE, paused.get("paused_for_human"));
            assertEquals(1, stub.pauseBodies.size());
            ObjectNode pauseBody = CliJson.parseObject(stub.pauseBodies.get(0));
            assertTrue(pauseBody.path("suppress_recording").asBoolean());
            assertFalse("privacy_mode is not a /pause field", pauseBody.has("privacy_mode"));

            Map<String, Object> forwarded = mgr.forwardInput(ws, "sess-input", event);
            assertEquals(Boolean.TRUE, forwarded.get("forwarded"));
            assertEquals("Input must go over the bridge websocket", 1, wsStub.upgradeCount.get());
            assertEquals("A product click expands to press + release", 2, wsStub.receivedMessages.size());
            ObjectNode pressed = CliJson.parseObject(wsStub.receivedMessages.get(0));
            assertEquals("mouse", pressed.path("type").asText());
            assertEquals("mousePressed", pressed.path("event_type").asText());
            assertEquals(10.0, pressed.path("x").asDouble(), 0.0001);
            assertEquals(20.0, pressed.path("y").asDouble(), 0.0001);
            assertEquals("left", pressed.path("button").asText());
            assertEquals("mouseReleased",
                    CliJson.parseObject(wsStub.receivedMessages.get(1)).path("event_type").asText());
            assertTrue("The bridge has no HTTP /input route", stub.inputBodies.isEmpty());

            ObjectNode keyEvent = CliJson.newObject();
            keyEvent.put("type", "key");
            keyEvent.put("key", "a");
            Map<String, Object> keyForwarded = mgr.forwardInput(ws, "sess-input", keyEvent);
            assertEquals(Boolean.TRUE, keyForwarded.get("forwarded"));
            assertEquals(4, wsStub.receivedMessages.size());
            ObjectNode keyDown = CliJson.parseObject(wsStub.receivedMessages.get(2));
            assertEquals("key", keyDown.path("type").asText());
            assertEquals("keyDown", keyDown.path("event_type").asText());
            assertEquals("a", keyDown.path("key").asText());
            assertEquals("a", keyDown.path("text").asText());
            assertEquals("keyUp",
                    CliJson.parseObject(wsStub.receivedMessages.get(3)).path("event_type").asText());

            Map<String, Object> resumed = mgr.resume(ws, "sess-input", Boolean.FALSE, null);
            assertEquals(Boolean.FALSE, resumed.get("paused_for_human"));
            assertEquals(1, stub.resumeBodies.size());
            ObjectNode resumeBody = CliJson.parseObject(stub.resumeBodies.get(0));
            assertFalse("resume maps privacy_mode to keep_privacy", resumeBody.path("keep_privacy").asBoolean(true));
            assertFalse("resume has no suppress_recording field", resumeBody.has("suppress_recording"));

            try {
                mgr.forwardInput(ws, "sess-input", event);
                fail("Input forwarding must be rejected again after resume");
            } catch (DaSessionException ex) {
                assertEquals(409, ex.status);
                assertEquals("SESSION_NOT_PAUSED_FOR_HUMAN", ex.errorCode);
            }
            assertEquals("No further input after handback", 4, wsStub.receivedMessages.size());

            ObjectNode badEvent = CliJson.newObject();
            badEvent.put("x", 1);
            try {
                mgr.forwardInput(ws, "sess-input", badEvent);
                fail("Missing event type must be rejected");
            } catch (DaSessionException ex) {
                assertEquals(400, ex.status);
                assertEquals("INVALID_INPUT_EVENT", ex.errorCode);
            }

            ObjectNode stateEvent = CliJson.newObject();
            stateEvent.put("type", "pause");
            try {
                mgr.forwardInput(ws, "sess-input", stateEvent);
                fail("State-control messages must not be forwarded through /input");
            } catch (DaSessionException ex) {
                assertEquals(400, ex.status);
                assertEquals("INVALID_INPUT_EVENT", ex.errorCode);
            }
        } finally {
            mgr.close();
            stub.close();
            wsStub.close();
        }
    }

    @Test
    public void inputForwardingFailsClosedOnWebSocketErrorCloseAndTimeout() throws Exception {
        Path ws = tmp.newFolder("ws-input-fail").toPath();
        DaSessionTestSupport.StubBridgeServer stub =
                new DaSessionTestSupport.StubBridgeServer(DaSessionTestSupport.BRIDGE_TOKEN);
        DaSessionTestSupport.StubBridgeWebSocketServer wsStub =
                new DaSessionTestSupport.StubBridgeWebSocketServer(DaSessionTestSupport.BRIDGE_TOKEN);
        DaSessionTestSupport.FakeExecutor executor = new DaSessionTestSupport.FakeExecutor();
        DaSessionTestSupport.FakeLauncher launcher = new DaSessionTestSupport.FakeLauncher();
        launcher.handshakeJson = stub.handshakeJson(wsStub.wsUrl());
        DaSessionProcessManager mgr = manager(executor, launcher);
        try {
            mgr.startBridge(ws, "sess-fail", false, false);
            mgr.pause(ws, "sess-fail", null, null);

            ObjectNode event = CliJson.newObject();
            event.put("type", "key");
            event.put("key", "Enter");

            wsStub.mode = "error";
            wsStub.errorMessage = "stub refused input with " + DaSessionTestSupport.BRIDGE_TOKEN;
            try {
                mgr.forwardInput(ws, "sess-fail", event);
                fail("A bridge error reply must not report forwarded=true");
            } catch (DaSessionException ex) {
                assertEquals(502, ex.status);
                assertEquals("BRIDGE_INPUT_REJECTED", ex.errorCode);
                assertFalse("Token must never leak", ex.getMessage().contains(DaSessionTestSupport.BRIDGE_TOKEN));
            }

            wsStub.mode = "close";
            try {
                mgr.forwardInput(ws, "sess-fail", event);
                fail("A closed websocket must not report forwarded=true");
            } catch (DaSessionException ex) {
                assertEquals(502, ex.status);
                assertTrue("Unexpected error code: " + ex.errorCode,
                        Arrays.asList("BRIDGE_INPUT_CHANNEL_CLOSED", "BRIDGE_INPUT_SEND_FAILED")
                                .contains(ex.errorCode));
            }

            List<DaSessionBridgeInputSupport.InputMessage> messages =
                    DaSessionBridgeInputSupport.translate(event);
            try {
                DaSessionBridgeWebSocketClient.forward(wsStub.wsUrl(), "wrong-token-value", messages, 2000, 2000L);
                fail("An unauthorized websocket upgrade must fail");
            } catch (DaSessionException ex) {
                assertEquals("BRIDGE_WS_HANDSHAKE_FAILED", ex.errorCode);
            }

            wsStub.mode = "silent";
            try {
                DaSessionBridgeWebSocketClient.forward(wsStub.wsUrl(), DaSessionTestSupport.BRIDGE_TOKEN,
                        messages, 2000, 400L);
                fail("A silent bridge must time out instead of reporting success");
            } catch (DaSessionException ex) {
                assertEquals("BRIDGE_INPUT_TIMEOUT", ex.errorCode);
            }
        } finally {
            mgr.close();
            stub.close();
            wsStub.close();
        }
    }

    @Test
    public void inputForwardingRequiresAnAnnouncedWebSocketEndpoint() throws Exception {
        Path ws = tmp.newFolder("ws-no-ws-url").toPath();
        DaSessionTestSupport.StubBridgeServer stub =
                new DaSessionTestSupport.StubBridgeServer(DaSessionTestSupport.BRIDGE_TOKEN);
        DaSessionTestSupport.FakeExecutor executor = new DaSessionTestSupport.FakeExecutor();
        DaSessionTestSupport.FakeLauncher launcher = new DaSessionTestSupport.FakeLauncher();
        launcher.handshakeJson = stub.handshakeJson(null);
        DaSessionProcessManager mgr = manager(executor, launcher);
        try {
            mgr.startBridge(ws, "sess-no-ws", false, false);
            mgr.pause(ws, "sess-no-ws", null, null);
            ObjectNode event = CliJson.newObject();
            event.put("type", "mouse");
            event.put("x", 1);
            event.put("y", 2);
            try {
                mgr.forwardInput(ws, "sess-no-ws", event);
                fail("Input must fail closed when the bridge announced no ws_url");
            } catch (DaSessionException ex) {
                assertEquals("BRIDGE_WS_URL_UNAVAILABLE", ex.errorCode);
            }
            assertTrue("No HTTP /input fallback is allowed", stub.inputBodies.isEmpty());
        } finally {
            mgr.close();
            stub.close();
        }
    }

    @Test
    public void bearerTokenNeverLeaksInStatusErrorsOrListPayloads() throws Exception {
        Path ws = tmp.newFolder("ws-token").toPath();
        DaSessionTestSupport.StubBridgeServer stub =
                new DaSessionTestSupport.StubBridgeServer(DaSessionTestSupport.BRIDGE_TOKEN);
        String token = DaSessionTestSupport.BRIDGE_TOKEN;
        stub.statusExtraFields = ",\"token\":\"" + token + "\",\"bearer_token\":\"" + token
                + "\",\"nested\":{\"auth_token\":\"" + token + "\",\"note\":\"leaked " + token + "\"}";
        DaSessionTestSupport.FakeExecutor executor = new DaSessionTestSupport.FakeExecutor();
        executor.listOutput = "[{\"session_id\":\"sess-token\",\"url\":\"https://example.com\","
                + "\"token\":\"" + token + "\"}]";
        DaSessionTestSupport.FakeLauncher launcher = new DaSessionTestSupport.FakeLauncher();
        launcher.handshakeJson = stub.handshakeJson(null);
        DaSessionProcessManager mgr = manager(executor, launcher);
        try {
            Map<String, Object> started = mgr.startBridge(ws, "sess-token", false, false);
            String startedJson = CliJson.toJson(started);
            assertFalse("Start payload must never contain bridge token", startedJson.contains(token));
            assertTrue(stub.authHeaders.contains("Bearer " + token));

            Map<String, Object> status = mgr.status(ws, "sess-token");
            String statusJson = CliJson.toJson(status);
            assertFalse("Status payload must never contain bridge token", statusJson.contains(token));
            @SuppressWarnings("unchecked")
            Map<String, Object> upstream = (Map<String, Object>) status.get("status");
            assertNotNull(upstream);
            assertEquals("[REDACTED]", upstream.get("token"));
            assertEquals("[REDACTED]", upstream.get("bearer_token"));
            @SuppressWarnings("unchecked")
            Map<String, Object> nested = (Map<String, Object>) upstream.get("nested");
            assertEquals("[REDACTED]", nested.get("auth_token"));
            assertFalse(String.valueOf(nested.get("note")).contains(token));
            assertTrue(String.valueOf(nested.get("note")).contains("[REDACTED]"));

            Map<String, Object> listed = mgr.listSessions(ws);
            String listedJson = CliJson.toJson(listed);
            assertFalse("List payload must never contain bridge token", listedJson.contains(token));
            assertTrue(listedJson.contains("sess-token"));
        } finally {
            mgr.close();
            stub.close();
        }
    }
    @Test
    public void exportRejectsTraversalAbsoluteAndNonYamlPaths() throws Exception {
        Path ws = tmp.newFolder("ws-export").toPath();
        DaSessionTestSupport.FakeExecutor executor = new DaSessionTestSupport.FakeExecutor();
        DaSessionTestSupport.FakeLauncher launcher = new DaSessionTestSupport.FakeLauncher();
        DaSessionProcessManager mgr = manager(executor, launcher);
        try {
            String[] rejected = new String[]{
                    "../escape.yaml",
                    "..\\escape.yaml",
                    "cases/../../escape.yaml",
                    "cases\\..\\..\\escape.yaml",
                    "/tmp/escape.yaml",
                    "C:\\temp\\escape.yaml",
                    "~/.da/escape.yaml",
                    "cases/not-yaml.txt",
                    "cases/escape.yaml\0.txt"
            };
            for (String path : rejected) {
                try {
                    mgr.exportSession(ws, "sess-export", path, false);
                    fail("Expected export path rejection for: " + path);
                } catch (DaSessionException ex) {
                    assertEquals("INVALID_EXPORT_PATH", ex.errorCode);
                    assertEquals(400, ex.status);
                }
            }
            assertTrue("Rejected exports must not invoke da", executor.commands.isEmpty());

            Map<String, Object> exported = mgr.exportSession(ws, "sess-export", "cases/login.yaml", false);
            assertEquals("cases/login.yaml", exported.get("path"));
            assertEquals(Boolean.TRUE, exported.get("exported"));
            assertEquals(0, ((Number) exported.get("tokens_used")).intValue());
            assertTrue(Files.isRegularFile(ws.resolve("cases").resolve("login.yaml")));
            List<String> exportCommand = executor.commands.get(executor.commands.size() - 1);
            assertTrue(exportCommand.contains("session"));
            assertTrue(exportCommand.contains("export"));
            assertTrue(exportCommand.contains("sess-export"));
            assertTrue(exportCommand.contains("-o"));
            assertTrue(exportCommand.contains("cases/login.yaml"));
            assertFalse("Export must never enable AI healing", exportCommand.contains("--allow-ai"));
            assertTrue(executor.envs.get(executor.envs.size() - 1).isEmpty());

            try {
                mgr.exportSession(ws, "sess-export", "cases/login.yaml", false);
                fail("Existing export target must require overwrite=true");
            } catch (DaSessionException ex) {
                assertEquals(409, ex.status);
                assertEquals("EXPORT_TARGET_EXISTS", ex.errorCode);
            }
            Map<String, Object> overwritten = mgr.exportSession(ws, "sess-export", "cases/login.yaml", true);
            assertEquals("cases/login.yaml", overwritten.get("path"));

            Map<String, Object> defaultPath = mgr.exportSession(ws, "sess-export", null, false);
            assertEquals(".da/exports/sess-export.yaml", defaultPath.get("path"));
            assertTrue(Files.isRegularFile(ws.resolve(".da").resolve("exports").resolve("sess-export.yaml")));
        } finally {
            mgr.close();
        }
    }

    @Test
    public void exportFailureScrubsBridgeTokenFromError() throws Exception {
        Path ws = tmp.newFolder("ws-export-token").toPath();
        DaSessionTestSupport.StubBridgeServer stub =
                new DaSessionTestSupport.StubBridgeServer(DaSessionTestSupport.BRIDGE_TOKEN);
        DaSessionTestSupport.FakeExecutor executor = new DaSessionTestSupport.FakeExecutor();
        executor.exportExit = 2;
        executor.exportOutput = "export failed using " + DaSessionTestSupport.BRIDGE_TOKEN;
        DaSessionTestSupport.FakeLauncher launcher = new DaSessionTestSupport.FakeLauncher();
        launcher.handshakeJson = stub.handshakeJson(null);
        DaSessionProcessManager mgr = manager(executor, launcher);
        try {
            mgr.startBridge(ws, "sess-fail", false, false);
            try {
                mgr.exportSession(ws, "sess-fail", "cases/fail.yaml", false);
                fail("Expected export failure");
            } catch (DaSessionException ex) {
                assertEquals("EXPORT_FAILED", ex.errorCode);
                assertFalse(ex.getMessage().contains(DaSessionTestSupport.BRIDGE_TOKEN));
                assertTrue(ex.getMessage().contains("[REDACTED]"));
            }
        } finally {
            mgr.close();
            stub.close();
        }
    }

    @Test
    public void invalidSessionIdsAndFlagLikeInputsAreRejected() throws Exception {
        Path ws = tmp.newFolder("ws-ids").toPath();
        DaSessionTestSupport.FakeExecutor executor = new DaSessionTestSupport.FakeExecutor();
        DaSessionTestSupport.FakeLauncher launcher = new DaSessionTestSupport.FakeLauncher();
        DaSessionProcessManager mgr = manager(executor, launcher);
        try {
            String[] invalid = new String[]{
                    null, "", " ", "-rf", "--force", "a b", "a/b", "a\\b", "a;rm", "..", ".hidden",
                    "sess\n1", "sess\t1", "sess$1", "sess|1", "sess`1", "sess'1", "sess\"1"
            };
            for (String id : invalid) {
                try {
                    mgr.status(ws, id);
                    fail("Expected invalid session_id rejection for: " + String.valueOf(id));
                } catch (DaSessionException ex) {
                    assertEquals(400, ex.status);
                    assertEquals("INVALID_SESSION_ID", ex.errorCode);
                }
                try {
                    mgr.startBridge(ws, id, false, false);
                    fail("Expected invalid session_id rejection on start for: " + String.valueOf(id));
                } catch (DaSessionException ex) {
                    assertEquals("INVALID_SESSION_ID", ex.errorCode);
                }
            }
            assertTrue("Invalid ids must never launch a process", launcher.commands.isEmpty());

            StringBuilder tooLong = new StringBuilder();
            for (int i = 0; i < 129; i++) {
                tooLong.append('a');
            }
            try {
                mgr.status(ws, tooLong.toString());
                fail("Expected overlong session_id rejection");
            } catch (DaSessionException ex) {
                assertEquals("INVALID_SESSION_ID", ex.errorCode);
            }

            for (String valid : new String[]{"sess-1", "A1_b.c-2", "abc", "s_1.2-3"}) {
                assertEquals(valid, DaSessionBridgeSupport.validateSessionId(valid));
            }
        } finally {
            mgr.close();
        }
    }

    @Test
    public void childProcessesDestroyedOnStopCloseHandshakeFailureAndIdleTimeout() throws Exception {
        Path ws = tmp.newFolder("ws-cleanup").toPath();
        DaSessionTestSupport.StubBridgeServer stub =
                new DaSessionTestSupport.StubBridgeServer(DaSessionTestSupport.BRIDGE_TOKEN);
        DaSessionTestSupport.FakeExecutor executor = new DaSessionTestSupport.FakeExecutor();
        DaSessionTestSupport.FakeLauncher launcher = new DaSessionTestSupport.FakeLauncher();
        launcher.handshakeJson = stub.handshakeJson(null);
        DaSessionProcessManager mgr = new DaSessionProcessManager(Collections.<String, String>emptyMap(),
                "da", executor, launcher, 1500L, 60000L);
        try {
            mgr.startBridge(ws, "sess-stop", false, false);
            DaSessionTestSupport.FakeProcessHandle first = launcher.handles.get(0);
            assertFalse(first.destroyed);
            Map<String, Object> stopped = mgr.stopBridge(ws, "sess-stop");
            assertEquals(Boolean.TRUE, stopped.get("stopped"));
            assertTrue(first.destroyed);
            assertEquals(1, first.destroyCount);
            Map<String, Object> stoppedAgain = mgr.stopBridge(ws, "sess-stop");
            assertEquals(Boolean.FALSE, stoppedAgain.get("stopped"));

            mgr.startBridge(ws, "sess-idle", false, false);
            DaSessionTestSupport.FakeProcessHandle idleHandle = launcher.handles.get(1);
            assertFalse(idleHandle.destroyed);
            mgr.sweepIdleBridges(System.currentTimeMillis() + 120000L);
            assertTrue("Idle bridge must be destroyed", idleHandle.destroyed);
            Map<String, Object> afterIdle = mgr.status(ws, "sess-idle");
            assertEquals(Boolean.FALSE, afterIdle.get("bridge_attached"));

            mgr.startBridge(ws, "sess-close", false, false);
            DaSessionTestSupport.FakeProcessHandle closeHandle = launcher.handles.get(2);
            assertFalse(closeHandle.destroyed);
            mgr.close();
            assertTrue("close() must destroy all managed children", closeHandle.destroyed);

            DaSessionTestSupport.FakeLauncher failingLauncher = new DaSessionTestSupport.FakeLauncher();
            failingLauncher.exitBeforeHandshake = true;
            DaSessionProcessManager failingMgr = manager(executor, failingLauncher);
            try {
                failingMgr.startBridge(ws, "sess-fail-handshake", false, false);
                fail("Expected handshake failure");
            } catch (DaSessionException ex) {
                assertEquals("BRIDGE_START_FAILED", ex.errorCode);
            }
            assertEquals(1, failingLauncher.handles.size());
            assertTrue("Failed handshake child must be destroyed", failingLauncher.handles.get(0).destroyed);
            failingMgr.close();
        } finally {
            stub.close();
        }
    }

    @Test
    public void listSessionsNormalizesMetadataAndFallsBackToWorkspacePreviewFiles() throws Exception {
        Path ws = tmp.newFolder("ws-list").toPath();
        DaSessionTestSupport.FakeExecutor executor = new DaSessionTestSupport.FakeExecutor();
        executor.listOutput = "{\"sessions\":["
                + "{\"session_id\":\"sess-1\",\"url\":\"https://example.com/a\","
                + "\"paused_for_human\":true,\"preview_bridge\":true},"
                + "{\"session_id\":\"--bad-flag\",\"url\":\"https://evil.example\"},"
                + "{\"sessionId\":\"sess-2\",\"currentUrl\":\"https://b.test\","
                + "\"pausedForHuman\":false,\"token\":\"" + DaSessionTestSupport.BRIDGE_TOKEN + "\"}"
                + "]}";
        DaSessionTestSupport.FakeLauncher launcher = new DaSessionTestSupport.FakeLauncher();
        DaSessionProcessManager mgr = manager(executor, launcher);
        try {
            Map<String, Object> listed = mgr.listSessions(ws);
            String listedJson = CliJson.toJson(listed);
            assertFalse(listedJson.contains(DaSessionTestSupport.BRIDGE_TOKEN));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> sessions = (List<Map<String, Object>>) listed.get("sessions");
            assertEquals(2, sessions.size());
            Map<String, Object> first = sessions.get(0);
            assertEquals("sess-1", first.get("session_id"));
            assertEquals("https://example.com/a", first.get("url"));
            assertEquals(Boolean.TRUE, first.get("paused_for_human"));
            assertEquals(Boolean.TRUE, first.get("bridge_attached"));
            assertEquals(Boolean.FALSE, first.get("managed"));
            Map<String, Object> second = sessions.get(1);
            assertEquals("sess-2", second.get("session_id"));
            assertEquals("https://b.test", second.get("url"));
            assertEquals(Boolean.FALSE, second.get("paused_for_human"));

            executor.listExit = 1;
            Path sessionDir = ws.resolve(".da").resolve("sessions").resolve("sess-file");
            Files.createDirectories(sessionDir);
            Files.write(sessionDir.resolve("preview.json"),
                    ("{\"url\":\"https://file.example\",\"paused_for_human\":true,"
                            + "\"token\":\"meta-secret-123456\"}").getBytes(StandardCharsets.UTF_8));
            byte[] pngBytes = new byte[]{1, 2, 3, 4, 5};
            Files.write(sessionDir.resolve("preview.png"), pngBytes);
            Files.createDirectories(ws.resolve(".da").resolve("sessions").resolve("-bad"));

            Map<String, Object> fallback = mgr.listSessions(ws);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> fallbackSessions = (List<Map<String, Object>>) fallback.get("sessions");
            assertEquals(1, fallbackSessions.size());
            Map<String, Object> fileRec = fallbackSessions.get(0);
            assertEquals("sess-file", fileRec.get("session_id"));
            assertEquals("https://file.example", fileRec.get("url"));
            assertEquals(Boolean.TRUE, fileRec.get("paused_for_human"));
            assertEquals(Boolean.TRUE, fileRec.get("preview_available"));

            Map<String, Object> preview = mgr.preview(ws, "sess-file");
            assertEquals(Boolean.TRUE, preview.get("available"));
            assertEquals(Boolean.TRUE, preview.get("frame_available"));
            @SuppressWarnings("unchecked")
            Map<String, Object> meta = (Map<String, Object>) preview.get("meta");
            assertEquals("[REDACTED]", meta.get("token"));
            assertEquals("https://file.example", meta.get("url"));

            Map<String, Object> frame = mgr.frame(ws, "sess-file");
            assertEquals("image/png", frame.get("content_type"));
            byte[] decoded = Base64.getDecoder().decode(String.valueOf(frame.get("png_base64")));
            assertTrue(Arrays.equals(pngBytes, decoded));

            try {
                mgr.frame(ws, "sess-1");
                fail("Expected missing preview.png to return 404");
            } catch (DaSessionException ex) {
                assertEquals(404, ex.status);
                assertEquals("PREVIEW_FRAME_UNAVAILABLE", ex.errorCode);
            }
        } finally {
            mgr.close();
        }
    }

    @Test
    public void inputForwardingFailsClosedWhenPausedStateCannotBeConfirmed() throws Exception {
        Path ws = tmp.newFolder("ws-fail-closed").toPath();
        DaSessionTestSupport.StubBridgeServer stub =
                new DaSessionTestSupport.StubBridgeServer(DaSessionTestSupport.BRIDGE_TOKEN);
        DaSessionTestSupport.StubBridgeWebSocketServer wsStub =
                new DaSessionTestSupport.StubBridgeWebSocketServer(DaSessionTestSupport.BRIDGE_TOKEN);
        DaSessionTestSupport.FakeExecutor executor = new DaSessionTestSupport.FakeExecutor();
        DaSessionTestSupport.FakeLauncher launcher = new DaSessionTestSupport.FakeLauncher();
        launcher.handshakeJson = stub.handshakeJson(wsStub.wsUrl());
        DaSessionProcessManager mgr = manager(executor, launcher);
        try {
            mgr.startBridge(ws, "sess-fail-closed", false, false);
            mgr.pause(ws, "sess-fail-closed", null, null);
            stub.statusStatus = 500;
            ObjectNode event = CliJson.newObject();
            event.put("type", "key");
            event.put("key", "Enter");
            try {
                mgr.forwardInput(ws, "sess-fail-closed", event);
                fail("Input forwarding must fail closed when paused_for_human cannot be confirmed");
            } catch (DaSessionException ex) {
                assertEquals(502, ex.status);
                assertEquals("BRIDGE_STATUS_UNAVAILABLE", ex.errorCode);
            }
            assertEquals("Input must not reach the bridge when status check fails",
                    0, wsStub.upgradeCount.get());
        } finally {
            mgr.close();
            stub.close();
            wsStub.close();
        }
    }

    @Test
    public void sessionDaemonAdapterSeamAttachesAndDetachesWithoutChildProcess() throws Exception {
        Path ws = tmp.newFolder("ws-adapter").toPath();
        final DaSessionTestSupport.StubBridgeServer stub =
                new DaSessionTestSupport.StubBridgeServer(DaSessionTestSupport.BRIDGE_TOKEN);
        DaSessionTestSupport.FakeExecutor executor = new DaSessionTestSupport.FakeExecutor();
        DaSessionTestSupport.FakeLauncher launcher = new DaSessionTestSupport.FakeLauncher();
        final int[] detachCount = new int[]{0};
        DaSessionProcessManager mgr = manager(executor, launcher);
        mgr.setSessionDaemonAdapter(new DaSessionProcessManager.SessionDaemonAdapter() {
            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public DaSessionBridgeSupport.BridgeHandshake attach(Path workspace, String sessionId,
                                                                 boolean privacyMode, boolean suppressRecording) {
                return new DaSessionBridgeSupport.BridgeHandshake(stub.baseUrl(), stub.token);
            }

            @Override
            public void detach(Path workspace, String sessionId) {
                detachCount[0]++;
            }
        });
        try {
            assertEquals("session-daemon", mgr.getBackendMode());
            Map<String, Object> started = mgr.startBridge(ws, "sess-daemon", false, false);
            assertEquals("session-daemon", started.get("backend"));
            assertEquals(Boolean.FALSE, started.get("managed"));
            assertTrue("Adapter path must not launch child process", launcher.commands.isEmpty());
            mgr.stopBridge(ws, "sess-daemon");
            assertEquals(1, detachCount[0]);
        } finally {
            mgr.close();
            stub.close();
        }
    }
}