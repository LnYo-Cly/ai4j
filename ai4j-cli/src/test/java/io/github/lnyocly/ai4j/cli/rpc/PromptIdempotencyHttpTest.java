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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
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

    @Test
    public void testAcceptedPromptUpstreamFailureReplayAndFreshRetrySucceeds() throws Exception {
        final AtomicBoolean failUpstream = new AtomicBoolean(true);
        final AtomicInteger streamingAttempt = new AtomicInteger(0);
        HttpServer mockLlm = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockLlm.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                String path = exchange.getRequestURI().getPath();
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
                        streamingAttempt.incrementAndGet();
                        if (failUpstream.get()) {
                            byte[] errBytes = "{\"error\":{\"message\":\"Upstream 401 invalid api key\"}}".getBytes(StandardCharsets.UTF_8);
                            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
                            exchange.sendResponseHeaders(401, errBytes.length);
                            try (OutputStream os = exchange.getResponseBody()) {
                                os.write(errBytes);
                            }
                            return;
                        }
                        String sse = ""
                                + "data: {\"id\":\"chatcmpl-rec\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                                + "\"model\":\"mock-gpt\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"Recovered after upstream failure.\"},\"finish_reason\":null}]}\n\n"
                                + "data: {\"id\":\"chatcmpl-rec\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                                + "\"model\":\"mock-gpt\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                                + "data: [DONE]\n\n";
                        byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
                        exchange.sendResponseHeaders(200, bytes.length);
                        try (OutputStream os = exchange.getResponseBody()) {
                            os.write(bytes);
                        }
                        return;
                    }
                    byte[] titleJson = "{\"id\":\"chatcmpl-t\",\"object\":\"chat.completion\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"Recovery Test\"},\"finish_reason\":\"stop\"}]}"
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
                    exchange.sendResponseHeaders(200, titleJson.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(titleJson);
                    }
                    return;
                }
                byte[] ok = "{\"object\":\"list\",\"data\":[]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
                exchange.sendResponseHeaders(200, ok.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(ok);
                }
            }
        });
        mockLlm.start();

        Path ws = tempFolder.newFolder("ws-retry-fail").toPath();
        Path daemonFile = isolatedHome.resolve(".ai4j").resolve("daemon-retry-fail.json");
        String token = "retry-fail-token";
        String baseUrl = "http://127.0.0.1:" + mockLlm.getAddress().getPort() + "/";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, ws, Collections.<String, String>emptyMap(), new Properties(),
                "openai", "chat", "mock-gpt", "test-local-key", baseUrl,
                ApprovalMode.SAFE, false, false, true, daemonFile
        );

        try {
            daemon.start();

            // Disable automatic mid-turn retry backoff so upstream 401 fails deterministically without 10s+ jitter
            HttpRes settingsRes = httpRequest("POST", daemon.getUrl() + "/settings", token, ws.toString(),
                    "{\"namespace\":\"agent\",\"patch\":{\"retryEnabled\":false,\"maxRetries\":0}}");
            assertEquals(200, settingsRes.status);

            // 1. First prompt is accepted (202) but upstream fails with 401 before first token
            HttpRes first = httpRequest("POST", daemon.getUrl() + "/session/prompt", token, ws.toString(),
                    "{\"input\":\"Analyze spec\",\"clientRequestId\":\"req-up-fail-1\"}");
            assertEquals(202, first.status);

            ObjectNode failedStatus = null;
            long deadline = System.currentTimeMillis() + 15000L;
            while (System.currentTimeMillis() < deadline) {
                HttpRes poll = httpRequest("GET", daemon.getUrl() + "/session/prompt/req-up-fail-1", token, ws.toString(), null);
                assertEquals(200, poll.status);
                failedStatus = CliJson.parseObject(poll.body);
                if ("failed".equals(CliJson.getString(failedStatus, "status"))) {
                    break;
                }
                Thread.sleep(60L);
            }
            assertNotNull(failedStatus);
            assertEquals("failed", CliJson.getString(failedStatus, "status"));
            assertFalse(failedStatus.get("partialOutput").asBoolean(true));
            assertNotNull(CliJson.getString(failedStatus, "error"));

            // 2. Duplicate replay with SAME clientRequestId returns duplicate=true with terminal failed status & error (never silently hangs)
            int callsAfterFailure = streamingAttempt.get();
            assertTrue(callsAfterFailure >= 1);
            HttpRes dup = httpRequest("POST", daemon.getUrl() + "/session/prompt", token, ws.toString(),
                    "{\"input\":\"Analyze spec\",\"clientRequestId\":\"req-up-fail-1\"}");
            assertEquals(202, dup.status);
            ObjectNode dupJson = CliJson.parseObject(dup.body);
            assertTrue(dupJson.get("duplicate").asBoolean(false));
            assertEquals("failed", CliJson.getString(dupJson, "status"));
            assertNotNull(CliJson.getString(dupJson, "error"));
            assertEquals(callsAfterFailure, streamingAttempt.get());

            // 3. Fresh retry with a new clientRequestId executes after upstream recovers and completes cleanly
            failUpstream.set(false);
            HttpRes retry = httpRequest("POST", daemon.getUrl() + "/session/prompt", token, ws.toString(),
                    "{\"input\":\"Analyze spec\",\"clientRequestId\":\"req-up-fail-1-retry\"}");
            assertEquals(202, retry.status);
            ObjectNode retryJson = CliJson.parseObject(retry.body);
            assertFalse(retryJson.get("duplicate").asBoolean(true));

            ObjectNode completedStatus = null;
            long retryDeadline = System.currentTimeMillis() + 10000L;
            while (System.currentTimeMillis() < retryDeadline) {
                HttpRes poll = httpRequest("GET", daemon.getUrl() + "/session/prompt/req-up-fail-1-retry", token, ws.toString(), null);
                assertEquals(200, poll.status);
                completedStatus = CliJson.parseObject(poll.body);
                if ("completed".equals(CliJson.getString(completedStatus, "status"))) {
                    break;
                }
                Thread.sleep(60L);
            }
            assertNotNull(completedStatus);
            assertEquals("completed", CliJson.getString(completedStatus, "status"));
            assertTrue(String.valueOf(CliJson.getString(completedStatus, "output")).contains("Recovered after upstream failure."));
            assertEquals(callsAfterFailure + 1, streamingAttempt.get());
        } finally {
            daemon.close();
            mockLlm.stop(0);
        }
    }

    @Test
    public void testPreTurnStartFailureAndIdleAbortEvictStaleAcceptedRecords() {
        PromptIdempotencyTracker.WorkspaceLedger ledger = new PromptIdempotencyTracker.WorkspaceLedger();
        long now = System.currentTimeMillis();

        // F-02(a): Pre-turn.started error (no turnId) fails & evicts accepted record so subsequent prompt never miscorrelates
        PromptIdempotencyTracker.PromptRecord failedPreStart = new PromptIdempotencyTracker.PromptRecord("req-prestart-fail", "First prompt", "queue", now);
        ledger.byRequestId.put(failedPreStart.clientRequestId, failedPreStart);
        ledger.awaitingTurnStart.addLast(failedPreStart);

        Map<String, Object> errPayload = new LinkedHashMap<String, Object>();
        errPayload.put("message", "Provider session init failed");
        ledger.onBridgeEvent(new TuiBridgeService.BridgeEvent("error", errPayload));

        Map<String, Object> idlePayload = new LinkedHashMap<String, Object>();
        idlePayload.put("busy", Boolean.FALSE);
        ledger.onBridgeEvent(new TuiBridgeService.BridgeEvent("session.status", idlePayload));

        assertEquals("failed", failedPreStart.status);
        assertEquals("Provider session init failed", failedPreStart.error);
        assertNull(failedPreStart.turnId);
        assertTrue("Stale failed accepted record must be evicted from awaitingTurnStart", ledger.awaitingTurnStart.isEmpty());

        // Subsequent prompt binds cleanly to turn-2 without colliding with failedPreStart
        PromptIdempotencyTracker.PromptRecord nextPrompt = new PromptIdempotencyTracker.PromptRecord("req-next-ok", "Second prompt", "queue", now + 10L);
        ledger.byRequestId.put(nextPrompt.clientRequestId, nextPrompt);
        ledger.awaitingTurnStart.addLast(nextPrompt);

        Map<String, Object> startPayload = new LinkedHashMap<String, Object>();
        startPayload.put("turnId", "turn-2");
        startPayload.put("input", "Different formatted input");
        ledger.onBridgeEvent(new TuiBridgeService.BridgeEvent("turn.started", startPayload));

        assertNull("Stale failed record must never receive later turnId", failedPreStart.turnId);
        assertEquals("turn-2", nextPrompt.turnId);
        assertEquals("running", nextPrompt.status);

        // Complete turn-2 so idle event tests pre-start abort cleanly
        Map<String, Object> donePayload = new LinkedHashMap<String, Object>();
        donePayload.put("turnId", "turn-2");
        donePayload.put("output", "Done");
        ledger.onBridgeEvent(new TuiBridgeService.BridgeEvent("turn.completed", donePayload));
        assertEquals("completed", nextPrompt.status);

        // F-02(b): session.status(busy=false) aborts & evicts stale "accepted" record while preserving valid "queued" record
        PromptIdempotencyTracker.PromptRecord abortedPreStart = new PromptIdempotencyTracker.PromptRecord("req-prestart-abort", "Aborted prompt", "queue", now + 20L);
        PromptIdempotencyTracker.PromptRecord queuedPrompt = new PromptIdempotencyTracker.PromptRecord("req-queued-keep", "Queued prompt", "queue", now + 25L);
        queuedPrompt.status = "queued";
        ledger.byRequestId.put(abortedPreStart.clientRequestId, abortedPreStart);
        ledger.byRequestId.put(queuedPrompt.clientRequestId, queuedPrompt);
        ledger.awaitingTurnStart.addLast(abortedPreStart);
        ledger.awaitingTurnStart.addLast(queuedPrompt);

        ledger.onBridgeEvent(new TuiBridgeService.BridgeEvent("session.status", idlePayload));

        assertEquals("aborted", abortedPreStart.status);
        assertEquals("queued", queuedPrompt.status);
        assertEquals(1, ledger.awaitingTurnStart.size());
        assertEquals("req-queued-keep", ledger.awaitingTurnStart.peekFirst().clientRequestId);
    }

    @Test
    public void testStaleIdleSessionStatusDoesNotAbortAcceptedPromptWhileServiceBusy() throws Exception {
        assertTrue("TuiSessionSlot.busy must be volatile for lock-free reads",
                java.lang.reflect.Modifier.isVolatile(TuiSessionSlot.class.getDeclaredField("busy").getModifiers()));

        final AtomicBoolean serviceBusy = new AtomicBoolean(true);
        PromptIdempotencyTracker.WorkspaceLedger ledger = new PromptIdempotencyTracker.WorkspaceLedger(new Predicate<String>() {
            @Override
            public boolean test(String sessionId) {
                return serviceBusy.get();
            }
        });
        long now = System.currentTimeMillis();

        // F-04(a): Stale session.status(busy=false) arriving while service is actually busy must NOT abort or evict newly accepted prompt
        PromptIdempotencyTracker.PromptRecord freshAccepted = new PromptIdempotencyTracker.PromptRecord("req-fresh-accepted", "Retry prompt", "queue", now);
        ledger.byRequestId.put(freshAccepted.clientRequestId, freshAccepted);
        ledger.awaitingTurnStart.addLast(freshAccepted);

        Map<String, Object> staleIdle = new LinkedHashMap<String, Object>();
        staleIdle.put("busy", Boolean.FALSE);
        staleIdle.put("sessionId", "sess-1");
        ledger.onBridgeEvent(new TuiBridgeService.BridgeEvent("session.status", staleIdle));

        assertEquals("accepted", freshAccepted.status);
        assertEquals(1, ledger.awaitingTurnStart.size());
        assertEquals("req-fresh-accepted", ledger.awaitingTurnStart.peekFirst().clientRequestId);

        // Subsequent turn.started and turn.completed correlate and reconcile to completed
        Map<String, Object> startEv = new LinkedHashMap<String, Object>();
        startEv.put("turnId", "turn-retry-99");
        startEv.put("sessionId", "sess-1");
        startEv.put("input", "Retry prompt");
        ledger.onBridgeEvent(new TuiBridgeService.BridgeEvent("turn.started", startEv));
        assertEquals("running", freshAccepted.status);
        assertEquals("turn-retry-99", freshAccepted.turnId);

        Map<String, Object> doneEv = new LinkedHashMap<String, Object>();
        doneEv.put("turnId", "turn-retry-99");
        doneEv.put("output", "Reconciled after stale idle event");
        ledger.onBridgeEvent(new TuiBridgeService.BridgeEvent("turn.completed", doneEv));
        assertEquals("completed", freshAccepted.status);
        assertEquals("Reconciled after stale idle event", freshAccepted.output);

        // F-04(b): Genuine idle session.status(busy=false) when service is NOT busy still aborts & evicts orphaned accepted record
        serviceBusy.set(false);
        PromptIdempotencyTracker.PromptRecord orphanedAccepted = new PromptIdempotencyTracker.PromptRecord("req-orphan-idle", "Orphan prompt", "queue", now + 50L);
        ledger.byRequestId.put(orphanedAccepted.clientRequestId, orphanedAccepted);
        ledger.awaitingTurnStart.addLast(orphanedAccepted);

        ledger.onBridgeEvent(new TuiBridgeService.BridgeEvent("session.status", staleIdle));

        assertEquals("aborted", orphanedAccepted.status);
        assertTrue("Orphaned accepted record must be evicted on genuine idle", ledger.awaitingTurnStart.isEmpty());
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
