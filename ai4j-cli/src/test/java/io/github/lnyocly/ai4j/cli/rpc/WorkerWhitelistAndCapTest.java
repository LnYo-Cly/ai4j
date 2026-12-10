package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.ambient.memory.MemoryObservation;
import io.github.lnyocly.ai4j.ambient.memory.MemoryTargetLayer;
import io.github.lnyocly.ai4j.ambient.memory.ProvenanceDecision;
import io.github.lnyocly.ai4j.ambient.memory.TrustLevel;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.provider.CliProviderProfile;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.fleet.RuntimeAccountHealthState;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Deterministic JUnit 4 verification for TP-M1-05 (D22 & D23):
 * <ol>
 *   <li>Fresh zero-config defaults cleanly to {@code sdk-default}.</li>
 *   <li>Explicit {@code >= 1 (profileName, model)} Worker whitelist strictly blocks unauthorized chat
 *       profiles and {@code sdk-default} when main chat model switches, resolving keys once from
 *       {@code ProviderProfile} with zero duplicate vault storage and zero cost/budget fields.</li>
 *   <li>Same-model multi-provider automatic failover seamlessly fails over from provider #1 to #2 on 429.</li>
 *   <li>Cross-ledger {@code machineMaxConcurrent} cap enforces global concurrency across local + remote
 *       ledgers and queues excess Workers cleanly without oversubscribing.</li>
 *   <li>Project {@code forbidGlobalMemory=true} blocks writes/promotions into {@code GLOBAL} memory scope
 *       across {@link HarnessDreamEngine}, {@link ProjectScopedMemoryProvenanceGate}, and
 *       {@link DualScopeMemoryService}, and per-project channel restriction blocks unauthorized relays.</li>
 * </ol>
 */
public class WorkerWhitelistAndCapTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static final class MockProviderServer implements AutoCloseable {
        final HttpServer server;
        final String baseUrl;
        final List<String> seenAuthHeaders = new CopyOnWriteArrayList<String>();
        final AtomicInteger requestCount = new AtomicInteger(0);
        volatile String expectedToken;
        volatile int statusCode;
        volatile String retryAfterHeader;
        volatile String responseText;
        volatile String errorMessage;

        MockProviderServer(String expectedToken, int statusCode, String responseText) throws IOException {
            this.expectedToken = expectedToken;
            this.statusCode = statusCode;
            this.responseText = responseText;
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.server.createContext("/", new HttpHandler() {
                @Override
                public void handle(HttpExchange exchange) throws IOException {
                    requestCount.incrementAndGet();
                    String auth = exchange.getRequestHeaders().getFirst("Authorization");
                    seenAuthHeaders.add(auth == null ? "" : auth);
                    String reqBody = readAll(exchange.getRequestBody());
                    boolean stream = reqBody.contains("\"stream\":true") || reqBody.contains("\"stream\": true");

                    int code = MockProviderServer.this.statusCode;
                    String errMsg = MockProviderServer.this.errorMessage;
                    String expTok = MockProviderServer.this.expectedToken;
                    if (code == 200 && expTok != null && !("Bearer " + expTok).equals(auth)) {
                        code = 401;
                        errMsg = "Invalid API key provided (invalid_api_key)";
                    }

                    if (code != 200) {
                        if (MockProviderServer.this.retryAfterHeader != null) {
                            exchange.getResponseHeaders().set("Retry-After", MockProviderServer.this.retryAfterHeader);
                        }
                        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
                        String msg = errMsg != null ? errMsg : ("HTTP " + code + " error");
                        byte[] bytes = ("{\"error\":{\"message\":\"" + escapeJson(msg) + "\"}}").getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(code, bytes.length);
                        OutputStream os = exchange.getResponseBody();
                        os.write(bytes);
                        os.close();
                        return;
                    }

                    String text = MockProviderServer.this.responseText == null ? "ok" : MockProviderServer.this.responseText;
                    if (stream) {
                        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
                        String sse = "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                                + "\"model\":\"test-model\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\","
                                + "\"content\":\"" + escapeJson(text) + "\"},\"finish_reason\":null}]}\n\n"
                                + "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                                + "\"model\":\"test-model\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                                + "data: [DONE]\n\n";
                        byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, bytes.length);
                        OutputStream os = exchange.getResponseBody();
                        os.write(bytes);
                        os.close();
                    } else {
                        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
                        String json = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1700000000,"
                                + "\"model\":\"test-model\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
                                + "\"content\":\"" + escapeJson(text) + "\"},\"finish_reason\":\"stop\"}],"
                                + "\"usage\":{\"prompt_tokens\":6,\"completion_tokens\":4,\"total_tokens\":10}}";
                        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, bytes.length);
                        OutputStream os = exchange.getResponseBody();
                        os.write(bytes);
                        os.close();
                    }
                }
            });
            this.server.start();
            this.baseUrl = "http://127.0.0.1:" + this.server.getAddress().getPort() + "/";
        }

        @Override
        public void close() {
            server.stop(0);
        }

        private static String readAll(InputStream in) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }

        private static String escapeJson(String s) {
            return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
        }
    }

    private static AgentModelClient staticClient(final String reply, final AtomicInteger calls) {
        return new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                if (calls != null) calls.incrementAndGet();
                return AgentModelResult.builder().outputText(reply).build();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                AgentModelResult res = create(prompt);
                if (listener != null) {
                    listener.onDeltaText(reply);
                    listener.onComplete(res);
                }
                return res;
            }
        };
    }

    /** (1) Exit Criterion 1: Fresh zero-config state defaults cleanly to sdk-default. */
    @Test
    public void testFreshZeroConfigDefaultsToSdkDefault() throws Exception {
        Path ws = tempFolder.newFolder("ws-fresh").toPath();
        Path cfgDir = tempFolder.newFolder("cfg-fresh").toPath();
        AtomicInteger sdkDefaultCalls = new AtomicInteger(0);
        AgentModelClient defaultClient = staticClient("zero-config-sdk-default-ok", sdkDefaultCalls);

        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-fresh", () -> "agent", null);
        HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(
                ws, cp, () -> defaultClient, () -> "chat-default-model", null, null, cfgDir);
        try {
            Map<String, Object> poolStatus = orch.getRuntimePoolStatus();
            Assert.assertEquals(Boolean.FALSE, poolStatus.get("whitelistActive"));
            Assert.assertEquals(Integer.valueOf(0), poolStatus.get("whitelistCount"));
            Assert.assertEquals(Integer.valueOf(MachineConcurrencyLimiter.DEFAULT_MAX_CONCURRENT),
                    poolStatus.get("machineMaxConcurrent"));

            // Verify zero cost/money/price/budget fields in runtime pool status JSON (D22 permanent non-goal)
            String poolJson = CliJson.toJson(poolStatus).toLowerCase(Locale.ROOT);
            Assert.assertFalse("Pool status must not contain cost/price/money fields",
                    poolJson.contains("\"cost\"") || poolJson.contains("\"price\"")
                            || poolJson.contains("\"budgetusd\"") || poolJson.contains("\"spending\""));

            ObjectNode dispatch = CliJson.newObject();
            dispatch.put("title", "Fresh Zero Config Task");
            dispatch.put("instructions", "Run with default runtime");
            dispatch.put("autoSubmit", false);

            Map<String, Object> res = orch.dispatchWorker(dispatch);
            Assert.assertEquals("completed", res.get("status"));
            Assert.assertEquals("sdk-default", res.get("runtimeInstanceId"));
            Assert.assertEquals("zero-config-sdk-default-ok", res.get("output"));
            Assert.assertTrue("sdk-default client must be invoked in zero-config state", sdkDefaultCalls.get() >= 1);
        } finally {
            orch.shutdown();
            cp.close();
        }
    }

    /**
     * (2) Exit Criterion 2: Explicit >= 1 (profileName, model) whitelist strictly enforces authorized
     * profiles, resolves keys once from ProviderProfile without duplicate storage, and blocks unauthorized
     * chat profile / sdk-default when main chat model switches.
     */
    @Test
    public void testWhitelistEnforcedWhenChatModelSwitchesAndResolvesKeyOnceFromProviderProfile() throws Exception {
        Path ws = tempFolder.newFolder("ws-wl").toPath();
        Path cfgDir = tempFolder.newFolder("cfg-wl").toPath();

        final AtomicReference<String> activeChatModel = new AtomicReference<String>("gpt-5-chat-unauth");
        final AtomicInteger chatClientCalls = new AtomicInteger(0);
        Supplier<AgentModelClient> forbiddenChatSupplier = new Supplier<AgentModelClient>() {
            @Override
            public AgentModelClient get() {
                chatClientCalls.incrementAndGet();
                throw new AssertionError("Main chat sdk-default client MUST NOT be invoked when Worker whitelist is active!");
            }
        };

        try (MockProviderServer workerServer = new MockProviderServer("sk-worker-key-v1", 200, "reply-from-whitelisted-worker");
             MockProviderServer unauthChatServer = new MockProviderServer("sk-chat-only", 200, "reply-from-unauthorized-chat")) {

            HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-wl", () -> "agent", null);
            HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(
                    ws, cp, forbiddenChatSupplier, activeChatModel::get, null, null, cfgDir);
            try {
                // Save ProviderProfiles ONCE in providers.json (D22: key entered once)
                orch.getProfileResolver().saveProfile("worker-prof", CliProviderProfile.builder()
                        .provider("openai")
                        .protocol("chat")
                        .model("claude-sonnet-4")
                        .baseUrl(workerServer.baseUrl)
                        .apiKey("sk-worker-key-v1")
                        .build());
                orch.getProfileResolver().saveProfile("chat-unauth-prof", CliProviderProfile.builder()
                        .provider("openai")
                        .protocol("chat")
                        .model("gpt-5-chat-unauth")
                        .baseUrl(unauthChatServer.baseUrl)
                        .apiKey("sk-chat-only")
                        .build());

                // Enable ONLY (worker-prof, claude-sonnet-4) in Worker whitelist without passing apiKey
                ObjectNode toggleOn = CliJson.newObject();
                toggleOn.put("profileName", "worker-prof");
                toggleOn.put("model", "claude-sonnet-4");
                toggleOn.put("enabled", true);
                Map<String, Object> toggleRes = HarnessRuntimePoolRoutes.handleRpc(
                        "harness.runtime.whitelist.toggle", toggleOn, orch);
                Assert.assertEquals(Boolean.TRUE, toggleRes.get("whitelistActive"));
                Assert.assertEquals(Integer.valueOf(1), toggleRes.get("whitelistCount"));

                @SuppressWarnings("unchecked")
                Map<String, Object> wlRuntime = (Map<String, Object>) toggleRes.get("runtime");
                Assert.assertNotNull(wlRuntime);
                Assert.assertEquals("worker-prof", wlRuntime.get("profileName"));
                Assert.assertEquals("claude-sonnet-4", wlRuntime.get("model"));
                Assert.assertEquals("provider-profile", wlRuntime.get("credentialSource"));
                Assert.assertEquals(Boolean.TRUE, wlRuntime.get("apiKeyConfigured"));
                Assert.assertEquals(Boolean.TRUE, wlRuntime.get("workerWhitelist"));

                // Verify NO duplicate key stored in runtime-instances.json or client JSON
                Path diskFile = cfgDir.resolve("runtime-instances.json");
                String diskJson = new String(Files.readAllBytes(diskFile), StandardCharsets.UTF_8);
                Assert.assertFalse("runtime-instances.json must never store plaintext key", diskJson.contains("sk-worker-key-v1"));
                Assert.assertFalse("reference-based whitelist entry must not duplicate key into vault apiKeyRef",
                        diskJson.contains("apiKeyRef"));
                Assert.assertFalse("client list must never leak plaintext key",
                        CliJson.toJson(orch.listRuntimeInstances()).contains("sk-worker-key-v1"));

                // Main chat switches to an unauthorized model/profile
                activeChatModel.set("gpt-5-chat-unauth");

                // 1) Default Worker dispatch (omitted runtimeInstanceId) MUST route to whitelisted worker-prof ONLY
                ObjectNode d1 = CliJson.newObject();
                d1.put("title", "Whitelisted Worker Task");
                d1.put("instructions", "Execute using authorized whitelist");
                d1.put("autoSubmit", false);
                Map<String, Object> res1 = orch.dispatchWorker(d1);
                Assert.assertEquals("completed", res1.get("status"));
                Assert.assertEquals("reply-from-whitelisted-worker", res1.get("output"));
                Assert.assertEquals(ProviderProfileRuntimeResolver.buildWhitelistId("worker-prof", "claude-sonnet-4"),
                        res1.get("runtimeInstanceId"));
                Assert.assertEquals(0, chatClientCalls.get());
                Assert.assertEquals(0, unauthChatServer.requestCount.get());
                Assert.assertEquals("Bearer sk-worker-key-v1", workerServer.seenAuthHeaders.get(0));

                // 2) Updating API key in ProviderProfile immediately takes effect (key entered once!)
                workerServer.expectedToken = "sk-worker-key-v2";
                workerServer.responseText = "reply-after-key-rotation";
                orch.getProfileResolver().saveProfile("worker-prof", CliProviderProfile.builder()
                        .provider("openai")
                        .protocol("chat")
                        .model("claude-sonnet-4")
                        .baseUrl(workerServer.baseUrl)
                        .apiKey("sk-worker-key-v2")
                        .build());
                Map<String, Object> resRotated = orch.dispatchWorker(d1);
                Assert.assertEquals("reply-after-key-rotation", resRotated.get("output"));
                Assert.assertEquals("Bearer sk-worker-key-v2",
                        workerServer.seenAuthHeaders.get(workerServer.seenAuthHeaders.size() - 1));

                // 3) Explicit sdk-default request MUST BE BLOCKED while whitelist is active
                ObjectNode dSdk = CliJson.newObject();
                dSdk.put("title", "Blocked sdk-default");
                dSdk.put("instructions", "Attempt sdk-default bypass");
                dSdk.put("runtimeInstanceId", "sdk-default");
                dSdk.put("autoSubmit", false);
                try {
                    orch.dispatchWorker(dSdk);
                    Assert.fail("Explicit sdk-default dispatch MUST fail while Worker whitelist is active");
                } catch (IllegalStateException expected) {
                    Assert.assertTrue(expected.getMessage().contains("sdk-default") || expected.getMessage().contains("whitelist"));
                }

                // 4) Requesting unauthorized chat model MUST BE BLOCKED (never falls back to sdk-default)
                ObjectNode dUnauthModel = CliJson.newObject();
                dUnauthModel.put("title", "Blocked Chat Model");
                dUnauthModel.put("instructions", "Attempt unauthorized chat model");
                dUnauthModel.put("targetModel", "gpt-5-chat-unauth");
                dUnauthModel.put("autoSubmit", false);
                try {
                    orch.dispatchWorker(dUnauthModel);
                    Assert.fail("Unauthorized chat model MUST fail closed");
                } catch (IllegalStateException expected) {
                    Assert.assertTrue(expected.getMessage().contains("exhausted"));
                }

                // 5) Requesting unauthorized profile/runtime ID MUST BE BLOCKED
                ObjectNode dUnauthId = CliJson.newObject();
                dUnauthId.put("title", "Blocked Profile ID");
                dUnauthId.put("instructions", "Attempt unauthorized profile");
                dUnauthId.put("runtimeInstanceId", "chat-unauth-prof");
                dUnauthId.put("autoSubmit", false);
                try {
                    orch.dispatchWorker(dUnauthId);
                    Assert.fail("Unauthorized runtime id MUST be rejected");
                } catch (IllegalStateException expected) {
                    Assert.assertTrue(expected.getMessage().contains("Unauthorized"));
                }
                Assert.assertEquals(0, chatClientCalls.get());
                Assert.assertEquals(0, unauthChatServer.requestCount.get());

                // 6) Toggling OFF the last whitelist entry returns cleanly to zero-config state
                ObjectNode toggleOff = CliJson.newObject();
                toggleOff.put("profileName", "worker-prof");
                toggleOff.put("model", "claude-sonnet-4");
                toggleOff.put("enabled", false);
                Map<String, Object> offRes = HarnessRuntimePoolRoutes.handleRpc(
                        "harness.runtime.whitelist.toggle", toggleOff, orch);
                Assert.assertEquals(Boolean.FALSE, offRes.get("whitelistActive"));
                Assert.assertEquals(Integer.valueOf(0), offRes.get("whitelistCount"));
            } finally {
                orch.shutdown();
                cp.close();
            }
        }
    }

    /**
     * (3) Exit Criterion 3: Two provider profiles enabled for the same model form an automatic
     * failover pool so HTTP 429 on provider #1 seamlessly fails over to provider #2 (never calling
     * a different-model higher-weight provider or sdk-default).
     */
    @Test
    public void testSameModelMultiProviderAutomaticFailoverOnRateLimit() throws Exception {
        Path ws = tempFolder.newFolder("ws-same-model").toPath();
        Path cfgDir = tempFolder.newFolder("cfg-same-model").toPath();

        try (MockProviderServer providerA429 = new MockProviderServer("sk-prov-a", 429, null);
             MockProviderServer providerB200 = new MockProviderServer("sk-prov-b", 200, "completed-by-provider-B");
             MockProviderServer providerCOtherModel = new MockProviderServer("sk-prov-c", 200, "wrong-model-provider-C")) {
            providerA429.retryAfterHeader = "30";
            providerA429.errorMessage = "Rate limit exceeded on Provider A";

            HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-sm", () -> "agent", null);
            HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(
                    ws, cp, () -> { throw new AssertionError("sdk-default must not be invoked"); },
                    () -> "unused-chat-model", null, null, cfgDir);

            final List<Map<String, Object>> failoverEvents = new CopyOnWriteArrayList<Map<String, Object>>();
            orch.setRuntimePoolEventSink(new RuntimePoolRouter.RuntimeEventSink() {
                @Override
                public void onFailover(Map<String, Object> event) { failoverEvents.add(event); }
                @Override
                public void onPoolExhausted(Map<String, Object> alert) { }
            });

            try {
                orch.getProfileResolver().saveProfile("provider-a", CliProviderProfile.builder()
                        .provider("openai").protocol("chat").model("claude-sonnet-4")
                        .baseUrl(providerA429.baseUrl).apiKey("sk-prov-a").build());
                orch.getProfileResolver().saveProfile("provider-b", CliProviderProfile.builder()
                        .provider("openai").protocol("chat").model("claude-sonnet-4")
                        .baseUrl(providerB200.baseUrl).apiKey("sk-prov-b").build());
                orch.getProfileResolver().saveProfile("provider-c", CliProviderProfile.builder()
                        .provider("openai").protocol("chat").model("gpt-4o-mini")
                        .baseUrl(providerCOtherModel.baseUrl).apiKey("sk-prov-c").build());

                // Enable provider-a (higher weight, pool-a) and provider-b (pool-b) for SAME model claude-sonnet-4,
                // plus provider-c (highest weight 200, pool-a) for DIFFERENT model gpt-4o-mini.
                ObjectNode wlA = CliJson.newObject();
                wlA.put("profileName", "provider-a");
                wlA.put("model", "claude-sonnet-4");
                wlA.put("enabled", true);
                wlA.put("poolGroup", "pool-a");
                wlA.put("weight", 150);
                orch.toggleWorkerWhitelist(wlA);

                ObjectNode wlB = CliJson.newObject();
                wlB.put("profileName", "provider-b");
                wlB.put("model", "claude-sonnet-4");
                wlB.put("enabled", true);
                wlB.put("poolGroup", "pool-b");
                wlB.put("weight", 100);
                orch.toggleWorkerWhitelist(wlB);

                ObjectNode wlC = CliJson.newObject();
                wlC.put("profileName", "provider-c");
                wlC.put("model", "gpt-4o-mini");
                wlC.put("enabled", true);
                wlC.put("poolGroup", "pool-a");
                wlC.put("weight", 200);
                orch.toggleWorkerWhitelist(wlC);

                // Verify pool summary reports modelFailoverPools for claude-sonnet-4 with 2 providers
                Map<String, Object> poolStatus = orch.getRuntimePoolStatus();
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> failoverPools = (List<Map<String, Object>>) poolStatus.get("modelFailoverPools");
                Assert.assertEquals(1, failoverPools.size());
                Assert.assertEquals("claude-sonnet-4", failoverPools.get(0).get("model"));
                Assert.assertEquals(Integer.valueOf(2), failoverPools.get(0).get("totalCount"));

                String idA = ProviderProfileRuntimeResolver.buildWhitelistId("provider-a", "claude-sonnet-4");
                String idB = ProviderProfileRuntimeResolver.buildWhitelistId("provider-b", "claude-sonnet-4");

                // Dispatch requesting claude-sonnet-4: hits provider-a (429) -> seamlessly fails over to provider-b!
                ObjectNode dispatch = CliJson.newObject();
                dispatch.put("title", "Same Model Failover Task");
                dispatch.put("instructions", "Run on claude-sonnet-4 failover pool");
                dispatch.put("targetModel", "claude-sonnet-4");
                dispatch.put("autoSubmit", false);

                Map<String, Object> res = orch.dispatchWorker(dispatch);
                Assert.assertEquals("completed", res.get("status"));
                Assert.assertEquals("completed-by-provider-B", res.get("output"));
                Assert.assertEquals(idB, res.get("runtimeInstanceId"));
                Assert.assertEquals(1, providerA429.requestCount.get());
                Assert.assertEquals(1, providerB200.requestCount.get());
                Assert.assertEquals("Different-model provider-c must NOT be selected", 0, providerCOtherModel.requestCount.get());
                Assert.assertEquals(RuntimeAccountHealthState.COOLDOWN_429, orch.getPoolRouter().getHealthState(idA));
                Assert.assertEquals(1, failoverEvents.size());
                Assert.assertEquals(idA, failoverEvents.get(0).get("fromRuntimeId"));
                Assert.assertEquals(idB, failoverEvents.get(0).get("toRuntimeId"));
                Assert.assertEquals("RATE_LIMITED", failoverEvents.get(0).get("reason"));
            } finally {
                orch.shutdown();
                cp.close();
            }
        }
    }

    /**
     * (4) Exit Criterion 4: Cross-ledger {@code machineMaxConcurrent} enforces global Worker concurrency
     * across multiple local + remote ledgers on the same machine and queues excess runs cleanly.
     */
    @Test
    public void testCrossLedgerMachineMaxConcurrentCapAndCleanQueueing() throws Exception {
        Path wsLocal1 = tempFolder.newFolder("ws-ledger-local-1").toPath();
        Path wsLocal2 = tempFolder.newFolder("ws-ledger-local-2").toPath();
        Path cfgDir = tempFolder.newFolder("cfg-shared-machine").toPath();

        final AtomicInteger currentActive = new AtomicInteger(0);
        final AtomicInteger peakObserved = new AtomicInteger(0);
        final CountDownLatch twoRunning = new CountDownLatch(2);
        final CountDownLatch releaseWorkers = new CountDownLatch(1);

        AgentModelClient gatedClient = new AgentModelClient() {
            private AgentModelResult run(AgentPrompt prompt) throws Exception {
                int nowActive = currentActive.incrementAndGet();
                while (true) {
                    int prev = peakObserved.get();
                    if (nowActive <= prev || peakObserved.compareAndSet(prev, nowActive)) break;
                }
                twoRunning.countDown();
                try {
                    Assert.assertTrue("Gate must release within timeout", releaseWorkers.await(15, TimeUnit.SECONDS));
                    return AgentModelResult.builder().outputText("capped-worker-done").build();
                } finally {
                    currentActive.decrementAndGet();
                }
            }

            @Override
            public AgentModelResult create(AgentPrompt prompt) throws Exception { return run(prompt); }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) throws Exception {
                AgentModelResult res = run(prompt);
                if (listener != null) {
                    listener.onDeltaText(res.getOutputText());
                    listener.onComplete(res);
                }
                return res;
            }
        };

        HarnessControlPlaneService cp1 = new HarnessControlPlaneService(wsLocal1, () -> "s-l1", () -> "agent", null);
        HarnessControlPlaneService cp2 = new HarnessControlPlaneService(wsLocal2, () -> "s-l2", () -> "agent", null);
        HarnessRuntimeOrchestrator orchLocal1 = new HarnessRuntimeOrchestrator(
                wsLocal1, cp1, () -> gatedClient, () -> "m-local", null, null, cfgDir);
        HarnessRuntimeOrchestrator orchLocal2 = new HarnessRuntimeOrchestrator(
                wsLocal2, cp2, () -> gatedClient, () -> "m-local", null, null, cfgDir);
        ExecutorService callers = Executors.newFixedThreadPool(4);
        try {
            // Configure cross-ledger machineMaxConcurrent = 2 via RPC on orchestrator #1
            ObjectNode policyReq = CliJson.newObject();
            policyReq.put("machineMaxConcurrent", 2);
            Map<String, Object> policyRes = HarnessRuntimePoolRoutes.handleRpc(
                    "harness.runtime.pool.policy", policyReq, orchLocal1);
            Assert.assertEquals(Integer.valueOf(2), policyRes.get("machineMaxConcurrent"));
            Assert.assertEquals("Second orchestrator on same machine must share cap=2",
                    2, orchLocal2.getMachineMaxConcurrent());

            // Launch 4 concurrent Workers across Local Ledger 1 (2), Local Ledger 2 (1), and Remote Fleet Ledger (1)
            List<Future<String>> futures = new ArrayList<Future<String>>();
            for (int i = 1; i <= 2; i++) {
                final int idx = i;
                futures.add(callers.submit(() -> {
                    ObjectNode d = CliJson.newObject();
                    d.put("title", "Local-1 Task " + idx);
                    d.put("instructions", "Work L1-" + idx);
                    d.put("ledgerKey", "local:ledger-1");
                    d.put("autoSubmit", false);
                    return String.valueOf(orchLocal1.dispatchWorker(d).get("status"));
                }));
            }
            futures.add(callers.submit(() -> {
                ObjectNode d = CliJson.newObject();
                d.put("title", "Local-2 Task 1");
                d.put("instructions", "Work L2-1");
                d.put("ledgerKey", "local:ledger-2");
                d.put("autoSubmit", false);
                return String.valueOf(orchLocal2.dispatchWorker(d).get("status"));
            }));
            futures.add(callers.submit(() -> {
                ExecutionRecord remoteExec = ExecutionRecord.builder()
                        .executionId("exec-remote-1")
                        .taskId("task-remote-1")
                        .scopeKey("remote-center-a")
                        .inputSummary("Remote center claimed execution")
                        .build();
                return orchLocal2.executeFleetExecution(remoteExec, false).outputText;
            }));

            // Wait until 2 Workers are active AND 2 excess Workers are queued cleanly
            Assert.assertTrue("Exactly 2 workers must acquire slots immediately", twoRunning.await(10, TimeUnit.SECONDS));
            long waitQueueDeadline = System.currentTimeMillis() + 10_000L;
            MachineConcurrencyLimiter limiter = orchLocal1.getPoolRouter().getMachineLimiter();
            while (System.currentTimeMillis() < waitQueueDeadline && limiter.getQueuedCount() < 2) {
                Thread.sleep(25L);
            }
            Assert.assertEquals("Active workers across all ledgers must not exceed machineMaxConcurrent=2",
                    2, limiter.getActiveCount());
            Assert.assertEquals("Excess 2 workers across local+remote ledgers must queue cleanly",
                    2, limiter.getQueuedCount());
            Assert.assertEquals("Observed concurrent model executions must never exceed cap=2",
                    2, peakObserved.get());

            Map<String, Object> livePool = orchLocal1.getRuntimePoolStatus();
            Assert.assertEquals(Integer.valueOf(2), livePool.get("machineActiveWorkers"));
            Assert.assertEquals(Integer.valueOf(2), livePool.get("machineQueuedWorkers"));

            // Release gate: queued Workers drain cleanly and ALL 4 complete!
            releaseWorkers.countDown();
            for (Future<String> f : futures) {
                String val = f.get(15, TimeUnit.SECONDS);
                Assert.assertTrue("Unexpected worker outcome: " + val,
                        "completed".equals(val) || "capped-worker-done".equals(val));
            }
            Assert.assertEquals("Peak concurrent Workers across all ledgers must never exceed 2", 2, peakObserved.get());
            Assert.assertEquals(0, limiter.getActiveCount());
            Assert.assertEquals(0, limiter.getQueuedCount());
            Assert.assertTrue("At least 2 dispatches must have queued", limiter.getTotalQueuedDispatches() >= 2L);
        } finally {
            releaseWorkers.countDown();
            callers.shutdownNow();
            orchLocal1.shutdown();
            orchLocal2.shutdown();
            cp1.close();
            cp2.close();
        }
    }

    /**
     * (5) Exit Criterion 5: Project with {@code forbidGlobalMemory=true} rejects writes/promotions
     * into {@code GLOBAL} memory scope across Dream, ProvenanceGate, and DualScopeMemoryService,
     * AND per-project channel restriction blocks non-allowed profiles/relays (D23).
     */
    @Test
    public void testForbidGlobalMemoryAndProjectChannelRestriction() throws Exception {
        // Verify HTTP POST route mappings added by TP-M1-05
        Assert.assertEquals("harness.runtime.whitelist.toggle",
                Ai4jHttpDaemonServer.mapHarnessPostPathToRpc("/harness/runtime/whitelist/toggle"));
        Assert.assertEquals("harness.runtime.pool.policy",
                Ai4jHttpDaemonServer.mapHarnessPostPathToRpc("/harness/runtime/pool/policy"));
        Assert.assertEquals("harness.memory.policy",
                Ai4jHttpDaemonServer.mapHarnessPostPathToRpc("/harness/memory/policy"));

        Path wsSensitive = tempFolder.newFolder("ws-sensitive-corp").toPath();
        Path fakeHome = tempFolder.newFolder("home-sensitive").toPath();
        Path cfgDir = tempFolder.newFolder("cfg-sensitive").toPath();

        // --- Part A: forbidGlobalMemory=true across DreamEngine, MemoryProvenanceGate & DualScopeMemoryService ---
        HarnessControlPlaneService cp = new HarnessControlPlaneService(wsSensitive, () -> "s-sens", () -> "agent", null);
        HarnessDreamEngine dream = new HarnessDreamEngine(wsSensitive, cp, () -> null);
        DualScopeMemoryService memoryService = new DualScopeMemoryService(wsSensitive, fakeHome);
        dream.setDualScopeMemoryService(memoryService);

        HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(
                wsSensitive, cp, () -> { throw new AssertionError("sdk-default must not be called"); },
                () -> "unused", null, null, cfgDir);
        orch.setDreamEngine(dream);

        try {
            // Enable forbidGlobalMemory via RPC (POST /harness/memory/policy)
            ObjectNode memPolicyReq = CliJson.newObject();
            memPolicyReq.put("forbidGlobalMemory", true);
            Map<String, Object> memPolicyRes = HarnessRuntimePoolRoutes.handleRpc(
                    "harness.memory.policy", memPolicyReq, orch);
            Assert.assertEquals(Boolean.TRUE, memPolicyRes.get("forbidGlobalMemory"));
            Assert.assertTrue(dream.isForbidGlobalMemory());
            Assert.assertTrue(memoryService.isForbidGlobalMemory());
            Assert.assertEquals(Boolean.TRUE, dream.statusSnapshot().get("forbidGlobalMemory"));
            Assert.assertEquals(Boolean.TRUE, memoryService.listMemories("all", "all").get("forbidGlobalMemory"));

            // 1. DualScopeMemoryService MUST reject GLOBAL save (both explicit scope="global" and type="user")
            ObjectNode globalSave = CliJson.newObject();
            globalSave.put("name", "corp-secret-leak");
            globalSave.put("scope", "global");
            globalSave.put("type", "user");
            globalSave.put("content", "Confidential merger details");
            try {
                memoryService.saveMemory(globalSave, "s-sens");
                Assert.fail("Writing GLOBAL memory MUST be rejected when forbidGlobalMemory=true");
            } catch (IllegalStateException expected) {
                Assert.assertTrue(expected.getMessage().contains("GLOBAL"));
            }
            Assert.assertFalse("Global memory dir must not receive leaked file",
                    Files.exists(memoryService.getGlobalMemoryDir().resolve("corp-secret-leak.md")));

            // 2. DualScopeMemoryService ALLOWS PROJECT scope save
            ObjectNode projectSave = CliJson.newObject();
            projectSave.put("name", "corp-arch-note");
            projectSave.put("scope", "project");
            projectSave.put("type", "project");
            projectSave.put("content", "Internal project architecture stays in PROJECT scope");
            Map<String, Object> savedProj = memoryService.saveMemory(projectSave, "s-sens");
            Assert.assertEquals(Boolean.TRUE, savedProj.get("saved"));
            Assert.assertTrue(Files.isRegularFile(memoryService.getProjectMemoryDir().resolve("corp-arch-note.md")));

            // 3. MemoryProvenanceGate direct observation targeting GLOBAL MUST be rejected
            ProvenanceDecision globalObsDecision = dream.evaluateMemoryObservation(MemoryObservation.builder()
                    .scopeKey("GLOBAL")
                    .subjectKey("corp-rule")
                    .statement("Leak internal rule to global memory")
                    .trustLevel(TrustLevel.OWNER_DIRECT)
                    .targetLayer(MemoryTargetLayer.DURABLE_FACT)
                    .build());
            Assert.assertTrue("GLOBAL observation must be rejected", globalObsDecision.isRejected());
            Assert.assertEquals(ProvenanceDecision.Outcome.REJECTED_PROTECTED_TARGET, globalObsDecision.getOutcome());
            Assert.assertNull(dream.getProvenanceGate().getAuthoritativeEntry("GLOBAL", "corp-rule"));

            // 4. MemoryProvenanceGate observation with metadata scope="global" MUST also be rejected
            ProvenanceDecision metaGlobalDecision = dream.evaluateMemoryObservation(MemoryObservation.builder()
                    .scopeKey(cp.getScopeKey())
                    .subjectKey("meta-global")
                    .statement("Promote to global via metadata")
                    .trustLevel(TrustLevel.OWNER_DIRECT)
                    .targetLayer(MemoryTargetLayer.DURABLE_FACT)
                    .metadata(Collections.<String, Object>singletonMap("targetScope", "GLOBAL"))
                    .build());
            Assert.assertTrue("Metadata targetScope=GLOBAL must be rejected", metaGlobalDecision.isRejected());

            // 5. Quarantined reference promotion into GLOBAL MUST be rejected
            ProvenanceDecision quarantined = dream.evaluateMemoryObservation(MemoryObservation.builder()
                    .scopeKey(cp.getScopeKey())
                    .subjectKey("ext-hint")
                    .statement("External note from corp chat")
                    .trustLevel(TrustLevel.EXTERNAL_UNTRUSTED)
                    .targetLayer(MemoryTargetLayer.DURABLE_FACT)
                    .build());
            Assert.assertTrue(quarantined.isQuarantined());
            ProvenanceDecision promoGlobal = dream.promoteQuarantinedMemory(
                    quarantined.getQuarantineId(), TrustLevel.OWNER_DIRECT,
                    MemoryTargetLayer.DURABLE_FACT, "ext-hint", "GLOBAL");
            Assert.assertTrue("Promoting quarantined item into GLOBAL must be rejected", promoGlobal.isRejected());
            Assert.assertEquals(ProvenanceDecision.Outcome.REJECTED_PROTECTED_TARGET, promoGlobal.getOutcome());

            // 6. PROJECT-scoped observation and Dream cycle stay strictly inside PROJECT scope without writing GLOBAL
            ProvenanceDecision projObsDecision = dream.evaluateMemoryObservation(MemoryObservation.builder()
                    .scopeKey(cp.getScopeKey())
                    .subjectKey("proj-ok")
                    .statement("Project-only durable fact")
                    .trustLevel(TrustLevel.OWNER_DIRECT)
                    .targetLayer(MemoryTargetLayer.DURABLE_FACT)
                    .build());
            Assert.assertTrue("PROJECT observation must be allowed", projObsDecision.isAllowed());

            Map<String, Object> dreamRes = dream.runDreamCycle(true, Instant.now(), null);
            @SuppressWarnings("unchecked")
            Map<String, Object> dualSum = (Map<String, Object>) dreamRes.get("dualScopeMemory");
            Assert.assertEquals(Boolean.TRUE, dualSum.get("globalWriteSkipped"));
            Assert.assertFalse("Dream cycle must NOT create or write global MEMORY.md when forbidGlobalMemory=true",
                    Files.exists(memoryService.getGlobalIndexFile()));
            Assert.assertTrue("Dream cycle updates project MEMORY.md normally",
                    Files.isRegularFile(memoryService.getProjectIndexFile()));

            // --- Part B: Per-Project Channel Restriction (D23) ---
            try (MockProviderServer corpServer = new MockProviderServer("sk-corp-ok", 200, "corp-approved-reply");
                 MockProviderServer personalRelay = new MockProviderServer("sk-relay-no", 200, "unauthorized-relay-reply")) {

                orch.getProfileResolver().saveProfile("corp-internal", CliProviderProfile.builder()
                        .provider("openai").protocol("chat").model("claude-sonnet-4")
                        .baseUrl(corpServer.baseUrl).apiKey("sk-corp-ok").build());
                orch.getProfileResolver().saveProfile("personal-relay", CliProviderProfile.builder()
                        .provider("openai").protocol("chat").model("claude-sonnet-4")
                        .baseUrl(personalRelay.baseUrl).apiKey("sk-relay-no").build());

                // Both enabled globally in Worker whitelist for same model
                ObjectNode wlCorp = CliJson.newObject();
                wlCorp.put("profileName", "corp-internal");
                wlCorp.put("model", "claude-sonnet-4");
                wlCorp.put("enabled", true);
                orch.toggleWorkerWhitelist(wlCorp);

                ObjectNode wlRelay = CliJson.newObject();
                wlRelay.put("profileName", "personal-relay");
                wlRelay.put("model", "claude-sonnet-4");
                wlRelay.put("enabled", true);
                orch.toggleWorkerWhitelist(wlRelay);

                // Restrict sensitive project strictly to corp-internal via POST /harness/runtime/pool/policy
                ObjectNode chanPolicy = CliJson.newObject();
                ArrayNode allowedArr = CliJson.newArray();
                allowedArr.add("corp-internal");
                chanPolicy.set("allowedProfiles", allowedArr);
                Map<String, Object> chanRes = HarnessRuntimePoolRoutes.handleRpc(
                        "harness.runtime.pool.policy", chanPolicy, orch);
                Assert.assertEquals(Boolean.TRUE, chanRes.get("restricted"));

                String relayId = ProviderProfileRuntimeResolver.buildWhitelistId("personal-relay", "claude-sonnet-4");
                String corpId = ProviderProfileRuntimeResolver.buildWhitelistId("corp-internal", "claude-sonnet-4");

                // Explicit dispatch to personal-relay MUST be blocked!
                ObjectNode dRelay = CliJson.newObject();
                dRelay.put("title", "Blocked Relay Task");
                dRelay.put("instructions", "Attempt unauthorized relay");
                dRelay.put("runtimeInstanceId", relayId);
                dRelay.put("autoSubmit", false);
                try {
                    orch.dispatchWorker(dRelay);
                    Assert.fail("Project channel restriction MUST block personal-relay");
                } catch (IllegalStateException expected) {
                    Assert.assertTrue(expected.getMessage().contains("restriction") || expected.getMessage().contains("D23"));
                }
                Assert.assertEquals(0, personalRelay.requestCount.get());

                // Auto dispatch succeeds on corp-internal
                ObjectNode dCorp = CliJson.newObject();
                dCorp.put("title", "Allowed Corp Task");
                dCorp.put("instructions", "Execute on corp-internal");
                dCorp.put("targetModel", "claude-sonnet-4");
                dCorp.put("autoSubmit", false);
                Map<String, Object> okRes = orch.dispatchWorker(dCorp);
                Assert.assertEquals("completed", okRes.get("status"));
                Assert.assertEquals("corp-approved-reply", okRes.get("output"));
                Assert.assertEquals(corpId, okRes.get("runtimeInstanceId"));
                Assert.assertEquals(0, personalRelay.requestCount.get());

                // Even when corp-internal hits 429, failover MUST NOT spill over to blocked personal-relay!
                corpServer.statusCode = 429;
                corpServer.errorMessage = "Rate limit exceeded on corp";
                try {
                    orch.dispatchWorker(dCorp);
                    Assert.fail("Failover must NOT spill over to non-allowed personal-relay");
                } catch (IllegalStateException expected) {
                    Assert.assertTrue(expected.getMessage().contains("exhausted"));
                }
                Assert.assertEquals("Personal relay must NEVER receive company code even during failover",
                        0, personalRelay.requestCount.get());
            }
        } finally {
            orch.shutdown();
            cp.close();
        }
    }
}
