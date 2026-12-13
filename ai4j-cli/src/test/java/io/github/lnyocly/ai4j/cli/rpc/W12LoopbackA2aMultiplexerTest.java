package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.event.AgentListener;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.peer.A2aPayloadIntegrityGuard;
import io.github.lnyocly.ai4j.harness.peer.ScopedA2ABridgeToken;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * W12 CLI verification for strict {@code 127.0.0.1} loopback binding, multi-service
 * {@code /a2a/services/{serviceId}/...} routing, {@link ScopedA2ABridgeToken} verification,
 * SHA-256 frozen-payload integrity ({@code 400 PAYLOAD_DIGEST_MISMATCH}), and read-only
 * capability enforcement ({@code 403 CAPABILITY_FORBIDDEN}) ({@code T21}).
 */
public class W12LoopbackA2aMultiplexerTest {

    private static final String TEST_SECRET = "w12-test-scoped-a2a-secret-key";

    @Test
    public void rejectsNonLoopbackBindHostIncludingZeroZeroZeroZero() {
        InboundA2aServerManager manager = new InboundA2aServerManager(Paths.get("w12-ws"), null, null);
        try {
            for (String badHost : new String[]{"0.0.0.0", "::", "192.168.1.100", "10.0.0.9"}) {
                ObjectNode params = CliJson.newObject();
                params.put("host", badHost);
                params.put("port", 0);
                try {
                    manager.start(params);
                    fail("Expected IllegalArgumentException for non-loopback host: " + badHost);
                } catch (IllegalArgumentException ex) {
                    assertTrue(ex.getMessage().contains(A2aPayloadIntegrityGuard.ERROR_NON_LOOPBACK_BIND_FORBIDDEN));
                }
            }
        } finally {
            manager.close();
        }
    }

    @Test
    public void multiplexesServicesWithScopedTokenSha256AndReadOnlyToolGuards() throws Exception {
        InboundA2aServerManager manager = new InboundA2aServerManager(
                Paths.get("w12-ws"),
                new InboundA2aServerManager.InboundPromptExecutor() {
                    @Override
                    public String execute(String input, AgentListener listener) {
                        return "default:" + input;
                    }
                },
                null);
        try {
            manager.registerService(new InboundA2aServerManager.ServiceRouteConfig(
                    "svc-sql-ro",
                    "SQL Diagnostic Expert",
                    "edge-alice",
                    Arrays.asList("read_file", "query_metrics"),
                    TEST_SECRET,
                    "tenant-a",
                    "tenant-b",
                    "a2a:expert:invoke",
                    new InboundA2aServerManager.InboundPromptExecutor() {
                        @Override
                        public String execute(String input, AgentListener listener) {
                            return "sql-expert-ok:" + input;
                        }
                    }));

            Map<String, Object> status = manager.start(CliJson.newObject().put("port", 0));
            assertEquals("127.0.0.1", status.get("host"));
            assertEquals(Boolean.TRUE, status.get("loopbackOnly"));
            String invokeUrl = manager.getServiceInvokeUrl("svc-sql-ro");
            assertNotNull(invokeUrl);
            assertTrue(invokeUrl.startsWith("http://127.0.0.1:"));

            String validToken = ScopedA2ABridgeToken.issue(
                    TEST_SECRET, "tenant-a", "tenant-b", "a2a:expert:invoke",
                    "user:bob", System.currentTimeMillis(), 120_000L);

            // 1. Missing/invalid ScopedA2ABridgeToken rejected with 401
            byte[] okBody = "{\"frozenPayload\":\"explain select 1\",\"requestedTools\":[\"query_metrics\"]}"
                    .getBytes(StandardCharsets.UTF_8);
            String okDigest = "sha256:" + A2aPayloadIntegrityGuard.sha256Hex(okBody);
            HttpResult noAuth = postRaw(invokeUrl, null, okDigest, okBody);
            assertEquals(401, noAuth.status);
            assertTrue(noAuth.body.contains(ScopedA2ABridgeToken.ERROR_TOKEN_INVALID));

            // 2. Tampered SHA-256 digest rejected with 400 PAYLOAD_DIGEST_MISMATCH
            String badDigest = "sha256:0000000000000000000000000000000000000000000000000000000000000000";
            HttpResult digestErr = postRaw(invokeUrl, validToken, badDigest, okBody);
            assertEquals(400, digestErr.status);
            assertTrue(digestErr.body.contains(A2aPayloadIntegrityGuard.ERROR_PAYLOAD_DIGEST_MISMATCH));

            // 3. Write/DB mutation tools rejected with 403 CAPABILITY_FORBIDDEN
            for (String writeTool : new String[]{"sql_write", "db_mutate", "file_write", "shell_exec"}) {
                byte[] badToolBody = ("{\"frozenPayload\":\"mutate\",\"requestedTools\":[\"" + writeTool + "\"]}")
                        .getBytes(StandardCharsets.UTF_8);
                String badToolDigest = "sha256:" + A2aPayloadIntegrityGuard.sha256Hex(badToolBody);
                HttpResult capErr = postRaw(invokeUrl, validToken, badToolDigest, badToolBody);
                assertEquals("Expected 403 for " + writeTool, 403, capErr.status);
                assertTrue(capErr.body.contains(A2aPayloadIntegrityGuard.ERROR_CAPABILITY_FORBIDDEN));
            }

            // 4. Valid frozen payload via A2aRuntimeBridge succeeds and returns parentTaskAutoCompleted=false
            ObjectNode okResp = A2aRuntimeBridge.invokeFrozenExpertService(
                    invokeUrl, validToken, okBody, okDigest, false);
            assertTrue(okResp.path("ok").asBoolean(false));
            assertEquals("svc-sql-ro", okResp.path("serviceId").asText());
            assertFalse(okResp.path("parentTaskAutoCompleted").asBoolean(true));
            assertTrue(okResp.path("output").asText().contains("sql-expert-ok:explain select 1"));

            // 5. Direct unauthenticated LAN endpoint rejected by A2aRuntimeBridge
            try {
                A2aRuntimeBridge.invokeFrozenExpertService(
                        "http://192.168.1.99:9000/a2a/services/svc-sql-ro/invoke",
                        validToken, okBody, okDigest, false);
                fail("Expected direct LAN endpoint rejection");
            } catch (IllegalArgumentException ex) {
                assertTrue(ex.getMessage().contains("DIRECT_A2A_EXPOSURE_FORBIDDEN"));
            }
        } finally {
            manager.close();
        }
    }

    @Test
    public void meshRoutePolicyEnforcesLoopbackHubAndMeshBoundaries() {
        HarnessMeshRoutes routes = new HarnessMeshRoutes(Collections.<String, String>emptyMap());
        try {
            HarnessMeshRoutes.Response info = routes.handleHttp("GET", HarnessMeshRoutes.PATH_A2A_ROUTE_POLICY, null);
            assertEquals(200, info.status);
            assertEquals("127.0.0.1", info.payload.get("localBindHost"));
            assertEquals(Boolean.TRUE, info.payload.get("loopbackOnly"));

            ObjectNode hubTarget = CliJson.newObject().put("targetUrl", "https://hub.example.com/peers/a2a/svc-1");
            HarnessMeshRoutes.Response hubAllowed = routes.handleHttp(
                    "POST", HarnessMeshRoutes.PATH_A2A_ROUTE_POLICY, hubTarget);
            assertEquals(200, hubAllowed.status);
            assertEquals(Boolean.TRUE, hubAllowed.payload.get("targetAllowed"));

            ObjectNode directLan = CliJson.newObject().put("targetUrl", "http://192.168.1.44:19000/a2a/services/svc-1");
            HarnessMeshRoutes.Response lanDenied = routes.handleHttp(
                    "POST", HarnessMeshRoutes.PATH_A2A_ROUTE_POLICY, directLan);
            assertEquals(403, lanDenied.status);
            assertEquals(HarnessMeshRoutes.ERROR_DIRECT_A2A_EXPOSURE_FORBIDDEN, lanDenied.payload.get("errorCode"));
        } finally {
            routes.close();
        }
    }

    @Test
    public void ipv6LoopbackMultiplexerUrlWrapsHostInBrackets() {
        InboundA2aServerManager manager = new InboundA2aServerManager(Paths.get("w12-ws-v6"), null, null);
        try {
            ObjectNode params = CliJson.newObject().put("host", "::1").put("port", 0);
            Map<String, Object> status = manager.start(params);
            String muxUrl = String.valueOf(status.get("multiplexerBaseUrl"));
            assertTrue("Expected bracketed IPv6 URL, got: " + muxUrl, muxUrl.startsWith("http://[::1]:"));
        } finally {
            manager.close();
        }
    }

    private static final class HttpResult {
        final int status;
        final String body;
        HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    private static HttpResult postRaw(String url, String bearer, String digest, byte[] payload) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            if (bearer != null) {
                conn.setRequestProperty("Authorization", "Bearer " + bearer);
            }
            if (digest != null) {
                conn.setRequestProperty(InboundA2aServerManager.HEADER_PAYLOAD_DIGEST, digest);
            }
            conn.setDoOutput(true);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(payload);
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            if (in != null) {
                byte[] buf = new byte[1024];
                int n;
                while ((n = in.read(buf)) != -1) {
                    baos.write(buf, 0, n);
                }
                in.close();
            }
            return new HttpResult(code, new String(baos.toByteArray(), StandardCharsets.UTF_8));
        } finally {
            conn.disconnect();
        }
    }
}
