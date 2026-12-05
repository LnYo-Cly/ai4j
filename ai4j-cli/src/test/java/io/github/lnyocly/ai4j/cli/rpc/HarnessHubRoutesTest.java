package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HarnessHubRoutesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void testRouteValidationAndUnavailableFallback() throws Exception {
        HarnessHubProcessManager manager = new HarnessHubProcessManager(
                Collections.<String, String>emptyMap(),
                tmp.newFolder("work").toPath(),
                tmp.newFolder("home").toPath(),
                new StubLauncher(),
                new StubProber(),
                null,
                null,
                300L,
                20L,
                200L);
        HarnessHubRoutes routes = new HarnessHubRoutes(manager);
        try {
            HarnessHubRoutes.Response status = routes.handleHttp("GET", "/hub/status", null);
            assertEquals(200, status.status);
            assertEquals("UNAVAILABLE", status.payload.get("state"));
            assertEquals(Boolean.FALSE, status.payload.get("installed"));

            ObjectNode badPort = CliJson.newObject();
            badPort.put("port", 70000);
            HarnessHubRoutes.Response invalidResp = routes.handleHttp("POST", "/hub/start", badPort);
            assertEquals(400, invalidResp.status);
            assertEquals(Boolean.FALSE, invalidResp.payload.get("ok"));

            assertEquals(405, routes.handleHttp("POST", "/hub/status", null).status);
            assertEquals(405, routes.handleHttp("GET", "/hub/start", null).status);
            assertEquals(405, routes.handleHttp("GET", "/hub/stop", null).status);
            assertEquals(404, routes.handleHttp("GET", "/hub/unknown", null).status);
        } finally {
            routes.close();
        }
    }

    @Test
    public void testHttpDaemonAuthAndHubStartStopLifecycle() throws Exception {
        final String token = "hub-daemon-token-test";
        Path jarFile = tmp.newFile("ai4j-harness-hub.jar").toPath();
        Files.write(jarFile, "stub-jar".getBytes(StandardCharsets.UTF_8));
        Path dataDir = tmp.newFolder("hub-data").toPath();
        StubLauncher launcher = new StubLauncher();

        HarnessHubProcessManager manager = new HarnessHubProcessManager(
                Collections.singletonMap(HarnessHubProcessManager.ENV_HUB_JAR, jarFile.toString()),
                tmp.newFolder("ws-hub").toPath(),
                tmp.newFolder("home-hub").toPath(),
                launcher,
                new StubProber(),
                null,
                null,
                500L,
                20L,
                200L);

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
        server.setHubRoutes(new HarnessHubRoutes(manager));
        server.start();
        try {
            // Unauthorized request must be rejected with 401
            HttpResult unauth = http("GET", server.getUrl() + "/api/hub/status", null, null);
            assertEquals(401, unauth.status);

            // Initial GET /api/hub/status -> STOPPED
            HttpResult initial = http("GET", server.getUrl() + "/api/hub/status", token, null);
            assertEquals(200, initial.status);
            JsonNode initialJson = MAPPER.readTree(initial.body);
            assertTrue(initialJson.get("ok").asBoolean());
            assertEquals("STOPPED", initialJson.get("state").asText());
            assertTrue(initialJson.get("installed").asBoolean());
            assertFalse(initialJson.get("running").asBoolean());

            // POST /api/hub/start -> RUNNING
            String startBody = "{\"port\":18095,\"dataDir\":\""
                    + dataDir.toString().replace("\\", "\\\\") + "\",\"noUi\":false}";
            HttpResult started = http("POST", server.getUrl() + "/api/hub/start", token, startBody);
            assertEquals(200, started.status);
            JsonNode startedJson = MAPPER.readTree(started.body);
            assertEquals("RUNNING", startedJson.get("state").asText());
            assertTrue(startedJson.get("running").asBoolean());
            assertTrue(startedJson.get("healthy").asBoolean());
            assertEquals(18095, startedJson.get("port").asInt());
            assertEquals("http://127.0.0.1:18095", startedJson.get("hubUrl").asText());

            // POST /api/hub/stop -> STOPPED
            HttpResult stopped = http("POST", server.getUrl() + "/api/hub/stop", token, "{}");
            assertEquals(200, stopped.status);
            JsonNode stoppedJson = MAPPER.readTree(stopped.body);
            assertEquals("STOPPED", stoppedJson.get("state").asText());
            assertFalse(stoppedJson.get("running").asBoolean());
            assertEquals(1, launcher.stopCount.get());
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

    private static final class StubLauncher implements HarnessHubProcessManager.ProcessLauncher {
        private final AtomicInteger stopCount = new AtomicInteger();

        @Override
        public HarnessHubProcessManager.ManagedHubProcess launch(List<String> command,
                                                                 Path workingDir,
                                                                 Map<String, String> extraEnv,
                                                                 Path logFile) {
            final AtomicBoolean alive = new AtomicBoolean(true);
            return new HarnessHubProcessManager.ManagedHubProcess() {
                @Override
                public boolean isAlive() {
                    return alive.get();
                }

                @Override
                public Long pid() {
                    return Long.valueOf(8811L);
                }

                @Override
                public Integer exitCode() {
                    return alive.get() ? null : Integer.valueOf(0);
                }

                @Override
                public void stopGracefully(long timeoutMs) {
                    if (alive.compareAndSet(true, false)) {
                        stopCount.incrementAndGet();
                    }
                }
            };
        }
    }

    private static final class StubProber implements HarnessHubProcessManager.ReadinessProber {
        @Override
        public HarnessHubProcessManager.ProbeResult probe(String baseUrl, long timeoutMs) {
            return HarnessHubProcessManager.ProbeResult.ready(HarnessHubProcessManager.READINESS_PATH, 200);
        }
    }
}
