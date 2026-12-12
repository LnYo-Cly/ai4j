package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class PromptIdempotencyHttpTest {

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
    public void testPromptClientRequestIdDeduplicatesAndReportsStatus() throws Exception {
        final AtomicInteger chatCompletionsCalls = new AtomicInteger(0);
        HttpServer mockLlm = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockLlm.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                String path = exchange.getRequestURI().getPath();
                if (path != null && path.endsWith("/models")) {
                    byte[] bytes = "{\"object\":\"list\",\"data\":[]}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(bytes);
                    }
                    return;
                }
                if (path != null && path.endsWith("/chat/completions")) {
                    ByteArrayOutputStream reqBuf = new ByteArrayOutputStream();
                    try (InputStream reqIn = exchange.getRequestBody()) {
                        byte[] chunk = new byte[1024];
                        int r;
                        while ((r = reqIn.read(chunk)) >= 0) {
                            reqBuf.write(chunk, 0, r);
                        }
                    }
                    String reqBody = new String(reqBuf.toByteArray(), StandardCharsets.UTF_8);
                    boolean isStreamingTurn = reqBody.contains("\"stream\":true") || reqBody.contains("\"stream\": true");
                    if (isStreamingTurn) {
                        chatCompletionsCalls.incrementAndGet();
                        try {
                            Thread.sleep(120L);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                        String sse = ""
                                + "data: {\"id\":\"chatcmpl-idem\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                                + "\"model\":\"mock-gpt\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"Idempotent reply OK.\"},\"finish_reason\":null}]}\n\n"
                                + "data: {\"id\":\"chatcmpl-idem\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                                + "\"model\":\"mock-gpt\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}],"
                                + "\"usage\":{\"prompt_tokens\":60,\"completion_tokens\":10,\"total_tokens\":70}}\n\n"
                                + "data: [DONE]\n\n";
                        byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
                        exchange.sendResponseHeaders(200, bytes.length);
                        try (OutputStream os = exchange.getResponseBody()) {
                            os.write(bytes);
                        }
                        return;
                    }
                    byte[] titleJson = "{\"id\":\"chatcmpl-title\",\"object\":\"chat.completion\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"Idempotency Check\"},\"finish_reason\":\"stop\"}]}"
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
                    exchange.sendResponseHeaders(200, titleJson.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(titleJson);
                    }
                    return;
                }
                byte[] notFound = "{\"error\":\"not found\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
                exchange.sendResponseHeaders(404, notFound.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(notFound);
                }
            }
        });
        mockLlm.start();

        Path ws = tempFolder.newFolder("ws-idem").toPath();
        Path daemonFile = isolatedHome.resolve(".ai4j").resolve("daemon-idem.json");
        String token = "idem-token-123";
        String baseUrl = "http://127.0.0.1:" + mockLlm.getAddress().getPort() + "/";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1",
                0,
                token,
                ws,
                Collections.<String, String>emptyMap(),
                new Properties(),
                "openai",
                "chat",
                "mock-gpt",
                "test-local-key",
                baseUrl,
                ApprovalMode.SAFE,
                false,
                false,
                true,
                daemonFile
        );

        try {
            daemon.start();

            // 1. Unknown clientRequestId reports not_found
            HttpRes missing = httpRequest("GET", daemon.getUrl() + "/session/prompt/req-unknown-99", token, ws.toString(), null);
            assertEquals(200, missing.status);
            ObjectNode missingJson = CliJson.parseObject(missing.body);
            assertFalse(missingJson.get("found").asBoolean(true));
            assertFalse(missingJson.get("accepted").asBoolean(true));
            assertEquals("not_found", CliJson.getString(missingJson, "status"));

            // 2. First POST /session/prompt with clientRequestId is accepted (duplicate=false)
            String body = "{\"input\":\"Check idempotency\",\"clientRequestId\":\"req-idem-001\"}";
            HttpRes first = httpRequest("POST", daemon.getUrl() + "/session/prompt", token, ws.toString(), body);
            assertEquals(202, first.status);
            ObjectNode firstJson = CliJson.parseObject(first.body);
            assertTrue(firstJson.get("accepted").asBoolean(false));
            assertFalse(firstJson.get("duplicate").asBoolean(true));
            assertEquals("req-idem-001", CliJson.getString(firstJson, "clientRequestId"));

            // 3. Replaying POST /session/prompt with the same clientRequestId deduplicates (duplicate=true)
            HttpRes replay = httpRequest("POST", daemon.getUrl() + "/session/prompt", token, ws.toString(), body);
            assertEquals(202, replay.status);
            ObjectNode replayJson = CliJson.parseObject(replay.body);
            assertTrue(replayJson.get("accepted").asBoolean(false));
            assertTrue(replayJson.get("duplicate").asBoolean(false));
            assertEquals("req-idem-001", CliJson.getString(replayJson, "clientRequestId"));

            // 4. Poll GET /session/prompt/req-idem-001 until turn reaches completed
            ObjectNode statusJson = null;
            long deadline = System.currentTimeMillis() + 10000L;
            while (System.currentTimeMillis() < deadline) {
                HttpRes poll = httpRequest("GET", daemon.getUrl() + "/session/prompt/req-idem-001", token, ws.toString(), null);
                assertEquals(200, poll.status);
                statusJson = CliJson.parseObject(poll.body);
                if ("completed".equals(CliJson.getString(statusJson, "status"))) {
                    break;
                }
                Thread.sleep(60L);
            }
            assertNotNull(statusJson);
            assertTrue(statusJson.get("found").asBoolean(false));
            assertTrue(statusJson.get("accepted").asBoolean(false));
            assertEquals("completed", CliJson.getString(statusJson, "status"));
            assertNotNull(CliJson.getString(statusJson, "turnId"));
            assertTrue(String.valueOf(CliJson.getString(statusJson, "output")).contains("Idempotent reply OK."));

            // 5. Underlying streaming turn was called exactly once despite duplicate POST, and trajectory has 1 user turn
            assertEquals(1, chatCompletionsCalls.get());
            HttpRes trajRes = httpRequest("GET", daemon.getUrl() + "/session/trajectory", token, ws.toString(), null);
            assertEquals(200, trajRes.status);
            ObjectNode trajJson = CliJson.parseObject(trajRes.body);
            assertEquals(1, trajJson.get("stats").get("turns").asInt());
        } finally {
            daemon.close();
            mockLlm.stop(0);
        }
    }

    @Test
    public void testUnconfiguredPromptRejectionIsNotCachedAsAccepted() throws Exception {
        Path ws = tempFolder.newFolder("ws-unconf").toPath();
        Path daemonFile = isolatedHome.resolve(".ai4j").resolve("daemon-unconf.json");
        String token = "unconf-token-123";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1",
                0,
                token,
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
                false,
                true,
                daemonFile
        );

        try {
            daemon.start();

            String body = "{\"input\":\"Should fail\",\"clientRequestId\":\"req-unconf-1\"}";
            HttpRes rejected = httpRequest("POST", daemon.getUrl() + "/session/prompt", token, ws.toString(), body);
            assertTrue("Expected error status when provider unconfigured, got " + rejected.status, rejected.status >= 400);

            HttpRes status = httpRequest("GET", daemon.getUrl() + "/session/prompt/req-unconf-1", token, ws.toString(), null);
            assertEquals(200, status.status);
            ObjectNode statusJson = CliJson.parseObject(status.body);
            assertFalse(statusJson.get("found").asBoolean(true));
            assertFalse(statusJson.get("accepted").asBoolean(true));
            assertEquals("not_found", CliJson.getString(statusJson, "status"));
        } finally {
            daemon.close();
        }
    }

    private static final class HttpRes {
        final int status;
        final String body;

        HttpRes(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    private static HttpRes httpRequest(String method, String url, String token, String workspace, String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(5000);
        if (token != null) {
            conn.setRequestProperty("Authorization", "Bearer " + token);
        }
        if (workspace != null) {
            conn.setRequestProperty("X-Ai4j-Workspace", workspace);
        }
        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
        }
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = "";
        if (stream != null) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[1024];
            int n;
            while ((n = stream.read(chunk)) >= 0) {
                buf.write(chunk, 0, n);
            }
            stream.close();
            body = new String(buf.toByteArray(), StandardCharsets.UTF_8);
        }
        conn.disconnect();
        return new HttpRes(status, body);
    }
}
