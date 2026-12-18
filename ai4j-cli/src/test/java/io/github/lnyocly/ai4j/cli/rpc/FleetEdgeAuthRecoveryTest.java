package io.github.lnyocly.ai4j.cli.rpc;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import org.junit.After;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Edge token recovery tests: one-shot silent 401 token renewal, immediate stop-loss on member/device
 * revocation, and non-throwing default reportProgressOrEvidence wiring.
 */
public class FleetEdgeAuthRecoveryTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private HttpServer server;

    @After
    public void tearDown() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    @Test
    public void silentRefreshRetriesOnceOn401WithFreshToken() throws Exception {
        final List<String> authHeaders = new ArrayList<String>();
        final AtomicInteger requests = new AtomicInteger(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/harness/edge/claim", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                int n = requests.incrementAndGet();
                authHeaders.add(exchange.getRequestHeaders().getFirst("Authorization"));
                if (n == 1) {
                    writeJson(exchange, 401, "{\"errorCode\":\"TOKEN_EXPIRED\",\"message\":\"token expired\"}");
                } else {
                    writeJson(exchange, 200, "{\"executions\":[]}");
                }
            }
        });
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        final AtomicInteger refreshCalls = new AtomicInteger(0);
        final AtomicReference<String> refreshedFor = new AtomicReference<String>();
        FleetEdgeAuthSupport.TokenRefresher refresher = new FleetEdgeAuthSupport.TokenRefresher() {
            @Override
            public String refresh(String currentToken) {
                refreshCalls.incrementAndGet();
                refreshedFor.set(currentToken);
                return "fresh-token";
            }
        };
        FleetEdgeCenterClients.HttpControlPlaneEdgeClient client =
                new FleetEdgeCenterClients.HttpControlPlaneEdgeClient(
                        baseUrl, "/api/harness", null, "edge-refresh-1", "old-token", 1, refresher);
        try {
            List<ExecutionRecord> claimed = client.claimExecutions("edge-refresh-1", "worker", Collections.<String>emptyList(),
                    1, 60_000L, 1);
            Assert.assertTrue(claimed.isEmpty());
            Assert.assertEquals(1, refreshCalls.get());
            Assert.assertEquals("old-token", refreshedFor.get());
            Assert.assertEquals(2, requests.get());
            Assert.assertEquals("Bearer old-token", authHeaders.get(0));
            Assert.assertEquals("Bearer fresh-token", authHeaders.get(1));
        } finally {
            client.close();
        }
    }

    @Test
    public void revokedMemberErrorCodeStopsEdgeImmediately() throws Exception {
        final AtomicInteger claimRequests = new AtomicInteger(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/harness/edge/claim", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                claimRequests.incrementAndGet();
                writeJson(exchange, 403, "{\"errorCode\":\"MEMBER_NOT_ACTIVE\",\"message\":\"member revoked\"}");
            }
        });
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        Path stateDir = tmp.newFolder("auth-revoke-state").toPath();
        FleetEdgeCenterClients.HttpControlPlaneEdgeClient client =
                new FleetEdgeCenterClients.HttpControlPlaneEdgeClient(
                        baseUrl, "/api/harness", null, "edge-revoked-1", "tok-revoked", 1);
        try (FleetEdgeWorkerRunner runner = new FleetEdgeWorkerRunner(
                baseUrl, "edge-revoked-1", "Edge Revoked", Collections.<String>emptyList(),
                1000L, 60_000L, 1000L, 1, stateDir, 10L, 100L, client,
                new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(ExecutionRecord execution,
                                                                          FleetEdgeWorkerRunner.ExecutionContext context) {
                        return new FleetEdgeWorkerRunner.ExecutionOutput("ok", "ok", null);
                    }
                }, System::currentTimeMillis)) {
            Assert.assertEquals(0, runner.pollOnce());
            Assert.assertTrue("revocation must halt runner immediately", runner.isHalted());
            Assert.assertNotNull(runner.getHaltedReason());
            Assert.assertTrue(runner.getHaltedReason().contains("MEMBER_NOT_ACTIVE")
                    || runner.getHaltedReason().contains("AUTH_REVOKED"));
            Assert.assertEquals(1, claimRequests.get());
            Assert.assertEquals(0, runner.pollOnce());
            Assert.assertEquals("halted runner must not poll center again", 1, claimRequests.get());
        }
    }

    @Test
    public void defaultTokenRefresherReReadsRotatedTokenFileAndRetriesOnce() throws Exception {
        final List<String> authHeaders = new ArrayList<String>();
        final AtomicInteger requests = new AtomicInteger(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/harness/edge/claim", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                int n = requests.incrementAndGet();
                authHeaders.add(exchange.getRequestHeaders().getFirst("Authorization"));
                if (n == 1) {
                    writeJson(exchange, 401, "{\"errorCode\":\"TOKEN_EXPIRED\",\"message\":\"token expired\"}");
                } else {
                    writeJson(exchange, 200, "{\"executions\":[]}");
                }
            }
        });
        server.start();
        Path tokenFile = tmp.newFile("fleet-token.txt").toPath();
        Files.write(tokenFile, "rotated-token-from-file\n".getBytes(StandardCharsets.UTF_8));
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        FleetEdgeAuthSupport.TokenRefresher refresher =
                FleetEdgeAuthSupport.defaultTokenRefresher("edge-rot-1", tokenFile, null);
        FleetEdgeCenterClients.HttpControlPlaneEdgeClient client =
                new FleetEdgeCenterClients.HttpControlPlaneEdgeClient(
                        baseUrl, "/api/harness", null, "edge-rot-1", "stale-token", 1, refresher);
        try {
            List<ExecutionRecord> claimed = client.claimExecutions("edge-rot-1", "worker",
                    Collections.<String>emptyList(), 1, 60_000L, 1);
            Assert.assertTrue(claimed.isEmpty());
            Assert.assertEquals(2, requests.get());
            Assert.assertEquals("Bearer stale-token", authHeaders.get(0));
            Assert.assertEquals("Bearer rotated-token-from-file", authHeaders.get(1));
        } finally {
            client.close();
        }
    }

    @Test
    public void defaultTokenRefresherCallsConfiguredRefreshEndpoint() throws Exception {
        final List<String> claimAuthHeaders = new ArrayList<String>();
        final AtomicInteger claimRequests = new AtomicInteger(0);
        final AtomicInteger refreshRequests = new AtomicInteger(0);
        final AtomicReference<String> refreshBody = new AtomicReference<String>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/harness/edge/claim", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                int n = claimRequests.incrementAndGet();
                claimAuthHeaders.add(exchange.getRequestHeaders().getFirst("Authorization"));
                if (n == 1) {
                    writeJson(exchange, 401, "{\"errorCode\":\"TOKEN_EXPIRED\",\"message\":\"expired\"}");
                } else {
                    writeJson(exchange, 200, "{\"executions\":[]}");
                }
            }
        });
        server.createContext("/api/harness/edge/token/refresh", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                refreshRequests.incrementAndGet();
                refreshBody.set(readBody(exchange));
                writeJson(exchange, 200, "{\"token\":\"endpoint-fresh-token\"}");
            }
        });
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        FleetEdgeAuthSupport.TokenRefresher refresher = FleetEdgeAuthSupport.defaultTokenRefresher(
                "edge-refresh-2", null, baseUrl + "/api/harness/edge/token/refresh");
        FleetEdgeCenterClients.HttpControlPlaneEdgeClient client =
                new FleetEdgeCenterClients.HttpControlPlaneEdgeClient(
                        baseUrl, "/api/harness", null, "edge-refresh-2", "old-token-2", 1, refresher);
        try {
            List<ExecutionRecord> claimed = client.claimExecutions("edge-refresh-2", "worker",
                    Collections.<String>emptyList(), 1, 60_000L, 1);
            Assert.assertTrue(claimed.isEmpty());
            Assert.assertEquals(1, refreshRequests.get());
            Assert.assertTrue(refreshBody.get().contains("old-token-2"));
            Assert.assertEquals(2, claimRequests.get());
            Assert.assertEquals("Bearer old-token-2", claimAuthHeaders.get(0));
            Assert.assertEquals("Bearer endpoint-fresh-token", claimAuthHeaders.get(1));
        } finally {
            client.close();
        }
    }

    @Test
    public void persistent401WithUnrefreshableTokenHaltsRunner() throws Exception {
        final AtomicInteger claimRequests = new AtomicInteger(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/harness/edge/claim", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                claimRequests.incrementAndGet();
                writeJson(exchange, 401, "{\"errorCode\":\"TOKEN_EXPIRED\",\"message\":\"token expired\"}");
            }
        });
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        Path stateDir = tmp.newFolder("auth-401-state").toPath();
        FleetEdgeCenterClients.HttpControlPlaneEdgeClient client =
                new FleetEdgeCenterClients.HttpControlPlaneEdgeClient(
                        baseUrl, "/api/harness", null, "edge-401-1", "dead-token", 1,
                        FleetEdgeAuthSupport.defaultTokenRefresher("edge-401-1", null, null));
        try (FleetEdgeWorkerRunner runner = new FleetEdgeWorkerRunner(
                baseUrl, "edge-401-1", "Edge 401", Collections.<String>emptyList(),
                1000L, 60_000L, 1000L, 1, stateDir, 10L, 100L, client,
                new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(ExecutionRecord execution,
                                                                          FleetEdgeWorkerRunner.ExecutionContext context) {
                        return new FleetEdgeWorkerRunner.ExecutionOutput("ok", "ok", null);
                    }
                }, System::currentTimeMillis)) {
            Assert.assertEquals(0, runner.pollOnce());
            Assert.assertTrue("unrefreshable 401 must halt runner", runner.isHalted());
            Assert.assertNotNull(runner.getHaltedReason());
            Assert.assertTrue(runner.getHaltedReason().contains("AUTH_REVOKED")
                    || runner.getHaltedReason().contains("TOKEN_EXPIRED"));
            Assert.assertEquals(1, claimRequests.get());
            Assert.assertEquals(0, runner.pollOnce());
            Assert.assertEquals(1, claimRequests.get());
        }
    }

    @Test
    public void attachOptionsWireDefaultTokenRefresherFromTokenFile() throws Exception {
        final List<String> authHeaders = new ArrayList<String>();
        final AtomicInteger requests = new AtomicInteger(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/harness/edge/claim", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                int n = requests.incrementAndGet();
                authHeaders.add(exchange.getRequestHeaders().getFirst("Authorization"));
                if (n == 1) {
                    writeJson(exchange, 401, "{\"errorCode\":\"TOKEN_EXPIRED\",\"message\":\"expired\"}");
                } else {
                    writeJson(exchange, 200, "{\"executions\":[]}");
                }
            }
        });
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        Path tokenFile = tmp.newFile("attach-token.txt").toPath();
        Files.write(tokenFile, "{\"token\":\"attach-rotated-token\"}".getBytes(StandardCharsets.UTF_8));
        Path state = tmp.newFolder("attach-state").toPath();
        CenterBindingRegistryStore bindings = new CenterBindingRegistryStore(state);
        FleetEdgeMultiCenterManager manager = new FleetEdgeMultiCenterManager(bindings, null);
        try {
            FleetEdgeWorkerRunner runner = manager.attach(new FleetEdgeMultiCenterManager.AttachOptions()
                    .centerId("center-refresh")
                    .centerUrl(baseUrl)
                    .centerToken("attach-stale-token")
                    .nodeId("edge-attach-1")
                    .stateRoot(state)
                    .tokenFile(tokenFile)
                    .pollIntervalMs(1000L)
                    .autoStart(false));
            runner.pollOnce();
            Assert.assertEquals(2, requests.get());
            Assert.assertEquals("Bearer attach-stale-token", authHeaders.get(0));
            Assert.assertEquals("Bearer attach-rotated-token", authHeaders.get(1));
        } finally {
            manager.close();
        }
    }

    @Test
    public void defaultReportProgressOrEvidenceNeverThrowsUnsupportedOperation() throws Exception {
        final AtomicReference<String> runtimeKind = new AtomicReference<String>();
        final AtomicReference<String> runtimeMessage = new AtomicReference<String>();
        final AtomicReference<Long> epoch = new AtomicReference<Long>();
        FleetEdgeWorkerRunner.EdgeCenterClient client = new FleetEdgeWorkerRunner.EdgeCenterClient() {
            @Override public boolean ensureReady() { return true; }
            @Override public List<ExecutionRecord> claimExecutions(String n, String w, List<String> t, int m, long l, int p) { return Collections.emptyList(); }
            @Override public void heartbeat(String n, String e, String l, long f, long d, int p) { }
            @Override public void reportOutcome(String n, String k, HarnessExecutionOutcome o, int p) { }
            @Override public Map<String, Object> reportRuntime(String n, String idempotencyKey, String e, long leaseEpoch,
                                                              String leaseId, String kind, String message,
                                                              Map<String, Object> metadata, int p) {
                runtimeKind.set(kind);
                runtimeMessage.set(message);
                epoch.set(Long.valueOf(leaseEpoch));
                return Collections.<String, Object>singletonMap("accepted", Boolean.TRUE);
            }
            @Override public void close() { }
        };
        Map<String, Object> payload = Collections.<String, Object>singletonMap("message", "progress update");
        client.reportProgressOrEvidence("node-1", "idem-1", "exec-1", 7L, "evt-1",
                EdgeOutcomeOutbox.KIND_PROGRESS, payload, 1);
        Assert.assertEquals(EdgeOutcomeOutbox.KIND_PROGRESS, runtimeKind.get());
        Assert.assertEquals("progress update", runtimeMessage.get());
        Assert.assertEquals(Long.valueOf(7L), epoch.get());
    }

    private static void writeJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String readBody(HttpExchange exchange) throws IOException {
        try (InputStream is = exchange.getRequestBody()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = is.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
