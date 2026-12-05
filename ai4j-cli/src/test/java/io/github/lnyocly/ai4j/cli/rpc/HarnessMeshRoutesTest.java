package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.plugin.easytier.EasyTierConfig;
import io.github.lnyocly.ai4j.plugin.easytier.EasyTierMeshService;
import io.github.lnyocly.ai4j.plugin.easytier.EasyTierProcessRunner;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HarnessMeshRoutesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void testUnavailableHostAndValidationRejection() {
        StubRunner runner = new StubRunner(false);
        EasyTierMeshService service = new EasyTierMeshService(
                runner,
                new Function<String, String>() {
                    @Override
                    public String apply(String key) {
                        return null;
                    }
                },
                EasyTierConfig.builder().build());
        HarnessMeshRoutes routes = new HarnessMeshRoutes(service);

        HarnessMeshRoutes.Response statusResp = routes.handleHttp("GET", "/mesh/status", null);
        assertEquals(200, statusResp.status);
        assertEquals("UNAVAILABLE", statusResp.payload.get("state"));
        assertEquals(Boolean.FALSE, statusResp.payload.get("installed"));
        assertTrue(String.valueOf(statusResp.payload.get("installGuidance")).contains("EasyTier"));

        ObjectNode enableBody = CliJson.newObject();
        enableBody.put("enabled", true);
        HarnessMeshRoutes.Response toggleResp = routes.handleHttp("POST", "/mesh/toggle", enableBody);
        assertEquals(200, toggleResp.status);
        assertEquals("UNAVAILABLE", toggleResp.payload.get("state"));
        assertEquals(Boolean.FALSE, toggleResp.payload.get("enabled"));

        // Plaintext secret field must be rejected with 400
        ObjectNode secretBody = CliJson.newObject();
        secretBody.put("enabled", true);
        secretBody.put("networkSecret", "do-not-accept-plaintext");
        HarnessMeshRoutes.Response secretResp = routes.handleHttp("POST", "/mesh/toggle", secretBody);
        assertEquals(400, secretResp.status);
        assertEquals(Boolean.FALSE, secretResp.payload.get("ok"));

        // Invalid networkName must be rejected with 400
        ObjectNode badNet = CliJson.newObject();
        badNet.put("enabled", true);
        badNet.put("networkName", "invalid name; rm -rf /");
        HarnessMeshRoutes.Response badResp = routes.handleHttp("POST", "/mesh/toggle", badNet);
        assertEquals(400, badResp.status);
        assertEquals(Boolean.FALSE, badResp.payload.get("ok"));

        // Wrong HTTP method -> 405
        assertEquals(405, routes.handleHttp("POST", "/mesh/status", null).status);
        assertEquals(405, routes.handleHttp("GET", "/mesh/toggle", null).status);
        assertEquals(404, routes.handleHttp("GET", "/mesh/unknown", null).status);

        routes.close();
    }

    @Test
    public void testHttpDaemonAuthAndMeshToggleLifecycle() throws Exception {
        final String token = "mesh-daemon-token-test";
        final String secretValue = "MESH_SECRET_DO_NOT_LEAK_777";
        StubRunner runner = new StubRunner(true);
        EasyTierMeshService meshService = new EasyTierMeshService(
                runner,
                new Function<String, String>() {
                    @Override
                    public String apply(String key) {
                        return "TEAM_MESH_SECRET".equals(key) ? secretValue : null;
                    }
                },
                EasyTierConfig.builder().networkName("studio-mesh").networkSecretEnvRef("TEAM_MESH_SECRET").build());

        Ai4jHttpDaemonServer server = new Ai4jHttpDaemonServer(
                "127.0.0.1",
                0,
                token,
                tmp.newFolder("ws").toPath(),
                Collections.<String, String>emptyMap(),
                new Properties(),
                null,
                null,
                null,
                null,
                null,
                ApprovalMode.SAFE,
                true,
                false,
                true,
                null);
        server.setMeshRoutes(new HarnessMeshRoutes(meshService));
        server.start();
        try {
            // Unauthorized request rejected with 401
            HttpResult unauth = http("GET", server.getUrl() + "/api/mesh/status", null, null);
            assertEquals(401, unauth.status);

            // Initial GET /api/mesh/status -> STOPPED
            HttpResult initial = http("GET", server.getUrl() + "/api/mesh/status", token, null);
            assertEquals(200, initial.status);
            JsonNode initialJson = MAPPER.readTree(initial.body);
            assertTrue(initialJson.get("ok").asBoolean());
            assertEquals("STOPPED", initialJson.get("state").asText());
            assertTrue(initialJson.get("installed").asBoolean());
            assertFalse(initialJson.get("enabled").asBoolean());
            assertFalse(initial.body.contains(secretValue));

            // POST /api/mesh/toggle { enabled: true, peers: [...] } -> CONNECTED
            String enablePayload = "{\"enabled\":true,\"networkName\":\"studio-mesh\",\"networkSecretEnvRef\":\"TEAM_MESH_SECRET\",\"peers\":[\"tcp://public.easytier.top:11010\"]}";
            HttpResult enabled = http("POST", server.getUrl() + "/api/mesh/toggle", token, enablePayload);
            assertEquals(200, enabled.status);
            JsonNode enabledJson = MAPPER.readTree(enabled.body);
            assertEquals("CONNECTED", enabledJson.get("state").asText());
            assertTrue(enabledJson.get("enabled").asBoolean());
            assertTrue(enabledJson.get("healthy").asBoolean());
            assertEquals("10.144.144.1", enabledJson.get("virtualIpv4").asText());
            assertEquals(2, enabledJson.get("peers").size());
            assertFalse("Secret must never appear in HTTP response", enabled.body.contains(secretValue));

            // POST /api/mesh/toggle { enabled: false } -> STOPPED
            HttpResult disabled = http("POST", server.getUrl() + "/api/mesh/toggle", token, "{\"enabled\":false}");
            assertEquals(200, disabled.status);
            JsonNode disabledJson = MAPPER.readTree(disabled.body);
            assertEquals("STOPPED", disabledJson.get("state").asText());
            assertFalse(disabledJson.get("enabled").asBoolean());
            assertEquals(1, runner.stops.get());
        } finally {
            server.close();
        }
    }

    private static HttpResult http(String method, String url, String bearerToken, String body) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(5000);
        if (bearerToken != null) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }
        if (body != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
        }
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String text = readAllUtf8(stream);
        conn.disconnect();
        return new HttpResult(status, text);
    }

    private static String readAllUtf8(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        try (InputStream stream = in) {
            int n;
            while ((n = stream.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static final class HttpResult {
        final int status;
        final String body;

        HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    private static final class StubRunner implements EasyTierProcessRunner {
        private final boolean available;
        private final AtomicInteger stops = new AtomicInteger();

        StubRunner(boolean available) {
            this.available = available;
        }

        @Override
        public BinaryProbeResult probeBinary(String configuredPath, String defaultExecutableName, long timeoutMs) {
            if (!available) {
                return BinaryProbeResult.notFound("missing");
            }
            return BinaryProbeResult.found("/opt/easytier/" + defaultExecutableName, defaultExecutableName + " 2.2.4");
        }

        @Override
        public ManagedProcess startCore(String coreBinaryPath,
                                        List<String> commandArgs,
                                        Map<String, String> extraEnv) {
            final AtomicBoolean alive = new AtomicBoolean(true);
            return new ManagedProcess() {
                @Override
                public boolean isAlive() {
                    return alive.get();
                }

                @Override
                public Long pid() {
                    return Long.valueOf(9001L);
                }

                @Override
                public Integer exitCode() {
                    return alive.get() ? null : Integer.valueOf(0);
                }

                @Override
                public void stopGracefully(long timeoutMs) {
                    if (alive.compareAndSet(true, false)) {
                        stops.incrementAndGet();
                    }
                }
            };
        }

        @Override
        public CommandOutput runCli(String cliBinaryPath, List<String> args, long timeoutMs) {
            String cmd = args.isEmpty() ? "" : args.get(args.size() - 1);
            if ("node".equals(cmd)) {
                return new CommandOutput(0, "{\"ipv4_addr\":\"10.144.144.1\",\"hostname\":\"studio-local\",\"version\":\"2.2.4\"}", "", false);
            }
            return new CommandOutput(0,
                    "[{\"id\":\"1\",\"hostname\":\"studio-local\",\"ipv4\":\"10.144.144.1\",\"cost\":\"Local\"},"
                            + "{\"id\":\"2\",\"hostname\":\"studio-worker-2\",\"ipv4\":\"10.144.144.2\",\"cost\":\"p2p\",\"lat_ms\":8.2,\"loss_rate\":0.0,\"tunnel_proto\":\"udp\"}]",
                    "", false);
        }
    }
}
