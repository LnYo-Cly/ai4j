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
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.CliProtocol;
import io.github.lnyocly.ai4j.harness.EvidenceRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessBudgetPolicy;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessSliceUsage;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.fleet.RuntimeAccountHealthState;
import io.github.lnyocly.ai4j.service.PlatformType;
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
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * End-to-end integration and contract tests for P2-A multi-account runtime pool:
 * DEF-POOL-01 (SDK credential/endpoint isolation), DEF-POOL-02 (ACP process isolation),
 * DEF-POOL-04 (local AutoClaimScheduler + write-surface conflict avoidance),
 * DEF-POOL-05 (pool concurrency/weight/tier routing), DEF-POOL-06 (429 circuit breaker,
 * seamless failover preserving worktree/lease, and pool exhaustion inbox alert).
 */
public class MultiAccountRuntimePoolTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static final class MockOpenAiServer implements AutoCloseable {
        final HttpServer server;
        final String baseUrl;
        final List<String> seenAuthHeaders = new CopyOnWriteArrayList<String>();
        final List<String> seenPaths = new CopyOnWriteArrayList<String>();
        final AtomicInteger requestCount = new AtomicInteger(0);
        volatile String expectedToken;
        volatile int statusCode;
        volatile String retryAfterHeader;
        volatile String responseText;
        volatile String errorMessage;

        MockOpenAiServer(String expectedToken, int statusCode, String responseText) throws IOException {
            this.expectedToken = expectedToken;
            this.statusCode = statusCode;
            this.responseText = responseText;
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.server.createContext("/", new HttpHandler() {
                @Override
                public void handle(HttpExchange exchange) throws IOException {
                    requestCount.incrementAndGet();
                    seenPaths.add(exchange.getRequestURI() == null ? "" : exchange.getRequestURI().getPath());
                    String auth = exchange.getRequestHeaders().getFirst("Authorization");
                    seenAuthHeaders.add(auth == null ? "" : auth);
                    String reqBody = readAll(exchange.getRequestBody());
                    boolean stream = reqBody.contains("\"stream\":true") || reqBody.contains("\"stream\": true");

                    int code = MockOpenAiServer.this.statusCode;
                    String errMsg = MockOpenAiServer.this.errorMessage;
                    String expTok = MockOpenAiServer.this.expectedToken;
                    if (code == 200 && expTok != null && !("Bearer " + expTok).equals(auth)) {
                        code = 401;
                        errMsg = "Invalid API key provided (invalid_api_key)";
                    }

                    if (code != 200) {
                        if (MockOpenAiServer.this.retryAfterHeader != null) {
                            exchange.getResponseHeaders().set("Retry-After", MockOpenAiServer.this.retryAfterHeader);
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

                    String text = MockOpenAiServer.this.responseText == null ? "ok" : MockOpenAiServer.this.responseText;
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
                                + "\"usage\":{\"prompt_tokens\":8,\"completion_tokens\":4,\"total_tokens\":12}}";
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
                if (n > 0) {
                    out.write(buf, 0, n);
                }
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }

        private static String escapeJson(String s) {
            return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
        }
    }

    private static void initGitRepo(Path dir) throws Exception {
        WorktreeBindingStore.runProcess(dir, Arrays.asList("git", "init"), 15, null);
        WorktreeBindingStore.runProcess(dir, Arrays.asList("git", "config", "user.name", "AI4J Test"), 10, null);
        WorktreeBindingStore.runProcess(dir, Arrays.asList("git", "config", "user.email", "test@ai4j.local"), 10, null);
        Files.write(dir.resolve("README.md"), "# multi-account test\n".getBytes(StandardCharsets.UTF_8));
        WorktreeBindingStore.runProcess(dir, Arrays.asList("git", "add", "-A"), 15, null);
        WorktreeBindingStore.runProcess(dir, Arrays.asList("git", "commit", "-m", "initial"), 15, null);
    }

    /** (1) DEF-POOL-01: Per-instance SDK credential & endpoint isolation with zero global leakage or secret exposure. */
    @Test
    public void testSdkPerInstanceCredentialAndEndpointIsolation() throws Exception {
        Path ws = tempFolder.newFolder("ws-sdk-isolation").toPath();
        Path cfgDir = tempFolder.newFolder("cfg-sdk-isolation").toPath();
        final AtomicInteger globalSupplierCalls = new AtomicInteger(0);
        Supplier<AgentModelClient> forbiddenGlobalSupplier = new Supplier<AgentModelClient>() {
            @Override
            public AgentModelClient get() {
                globalSupplierCalls.incrementAndGet();
                throw new AssertionError("Global modelClientSupplier MUST NOT be called for custom ai4j-sdk runtimes");
            }
        };

        try (MockOpenAiServer serverA = new MockOpenAiServer("sk-acct-A", 200, "reply-from-account-A");
             MockOpenAiServer serverB = new MockOpenAiServer("sk-acct-B", 200, "reply-from-account-B")) {

            HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-iso", () -> "agent", null);
            HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(
                    ws, cp, forbiddenGlobalSupplier, () -> "global-model", null, null, cfgDir);
            try {
                ObjectNode rtA = CliJson.newObject();
                rtA.put("id", "rt-a");
                rtA.put("name", "Account A");
                rtA.put("runtimeType", "ai4j-sdk");
                rtA.put("providerId", "openai");
                rtA.put("protocol", "chat");
                rtA.put("model", "model-a");
                rtA.put("baseUrl", serverA.baseUrl);
                rtA.put("apiKey", "sk-acct-A");
                rtA.put("poolGroup", "pool-a");
                ObjectNode secEnvA = CliJson.newObject();
                secEnvA.put("CUSTOM_SECRET_A", "val-secret-A");
                rtA.set("secretEnv", secEnvA);

                ObjectNode rtB = CliJson.newObject();
                rtB.put("id", "rt-b");
                rtB.put("name", "Account B");
                rtB.put("runtimeType", "ai4j-sdk");
                rtB.put("providerId", "openai");
                rtB.put("protocol", "chat");
                rtB.put("model", "model-b");
                rtB.put("baseUrl", serverB.baseUrl);
                rtB.put("apiKey", "sk-acct-B");
                rtB.put("poolGroup", "pool-b");

                Map<String, Object> createdA = orch.createRuntimeInstance(rtA);
                Map<String, Object> createdB = orch.createRuntimeInstance(rtB);
                Assert.assertNotNull(createdA.get("runtime"));
                Assert.assertNotNull(createdB.get("runtime"));

                // Direct invokeSdkRuntime check for both accounts
                @SuppressWarnings("unchecked")
                Map<String, Object> viewA = (Map<String, Object>) createdA.get("runtime");
                @SuppressWarnings("unchecked")
                Map<String, Object> viewB = (Map<String, Object>) createdB.get("runtime");

                String directA = orch.invokeSdkRuntime(viewA, "sys", "ping A");
                String directB = orch.invokeSdkRuntime(viewB, "sys", "ping B");
                Assert.assertEquals("reply-from-account-A", directA);
                Assert.assertEquals("reply-from-account-B", directB);

                // Dispatched worker check for both accounts
                ObjectNode dispatchA = CliJson.newObject();
                dispatchA.put("title", "Task A");
                dispatchA.put("instructions", "Do work A");
                dispatchA.put("runtimeInstanceId", "rt-a");
                dispatchA.put("autoSubmit", false);
                Map<String, Object> resA = orch.dispatchWorker(dispatchA);
                Assert.assertEquals("completed", resA.get("status"));
                Assert.assertEquals("reply-from-account-A", resA.get("output"));

                ObjectNode dispatchB = CliJson.newObject();
                dispatchB.put("title", "Task B");
                dispatchB.put("instructions", "Do work B");
                dispatchB.put("runtimeInstanceId", "rt-b");
                dispatchB.put("autoSubmit", false);
                Map<String, Object> resB = orch.dispatchWorker(dispatchB);
                Assert.assertEquals("completed", resB.get("status"));
                Assert.assertEquals("reply-from-account-B", resB.get("output"));

                // Verify strict isolation: serverA ONLY saw sk-acct-A, serverB ONLY saw sk-acct-B
                Assert.assertEquals(0, globalSupplierCalls.get());
                Assert.assertTrue(serverA.seenAuthHeaders.size() >= 2);
                Assert.assertTrue(serverB.seenAuthHeaders.size() >= 2);
                for (String h : serverA.seenAuthHeaders) {
                    Assert.assertEquals("Bearer sk-acct-A", h);
                }
                for (String h : serverB.seenAuthHeaders) {
                    Assert.assertEquals("Bearer sk-acct-B", h);
                }

                // Verify zero plaintext secret leakage in list, probe, and disk JSON
                String listJson = CliJson.toJson(orch.listRuntimeInstances());
                Assert.assertFalse(listJson.contains("sk-acct-A"));
                Assert.assertFalse(listJson.contains("sk-acct-B"));
                Assert.assertFalse(listJson.contains("val-secret-A"));
                Assert.assertTrue(listJson.contains("CUSTOM_SECRET_A"));

                ObjectNode probeA = CliJson.newObject();
                probeA.put("id", "rt-a");
                String probeJson = CliJson.toJson(orch.probeRuntimeInstance(probeA));
                Assert.assertFalse(probeJson.contains("sk-acct-A"));
                Assert.assertFalse(probeJson.contains("val-secret-A"));
                Assert.assertTrue(probeJson.contains("\"ready\""));

                Path diskFile = cfgDir.resolve("runtime-instances.json");
                Assert.assertTrue(Files.isRegularFile(diskFile));
                String diskJson = new String(Files.readAllBytes(diskFile), StandardCharsets.UTF_8);
                Assert.assertFalse(diskJson.contains("sk-acct-A"));
                Assert.assertFalse(diskJson.contains("sk-acct-B"));
                Assert.assertFalse(diskJson.contains("val-secret-A"));
                Assert.assertTrue(diskJson.contains("secretEnvRefs"));
            } finally {
                orch.shutdown();
                cp.close();
            }
        }
    }

    /** (2) DEF-POOL-02: ACP subprocess environment, profile directory, secretEnv, and MCP policy isolation. */
    @Test
    public void testAcpProcessEnvironmentAndDirectoryIsolation() throws Exception {
        Path cfgDir = tempFolder.newFolder("cfg-acp-iso").toPath();
        RuntimeSecretVault vault = new RuntimeSecretVault(cfgDir);

        Map<String, Object> claudeRaw = new LinkedHashMap<String, Object>();
        claudeRaw.put("id", "claude-a");
        claudeRaw.put("name", "Claude Account A");
        claudeRaw.put("runtimeType", "acp");
        claudeRaw.put("clientKind", "claude");
        claudeRaw.put("command", "claude-code-acp");
        claudeRaw.put("baseUrl", "https://anthropic-a.example.test");
        claudeRaw.put("model", "deepseek-v4.1-flash");
        claudeRaw.put("mcpPolicy", "none");
        claudeRaw.put("permissionMode", "read-only");
        Map<String, String> envA = new LinkedHashMap<String, String>();
        envA.put("PUBLIC_TAG", "acct-a");
        claudeRaw.put("env", envA);
        vault.storeRuntimeEntrySecrets("claude-a", claudeRaw, null, "sk-ant-secret-A");
        Map<String, String> secEnvA = new LinkedHashMap<String, String>();
        secEnvA.put("Z_TOKEN", "z-val-secret");
        secEnvA.put("A_TOKEN", "a-val-secret");
        vault.storeRuntimeSecretEnv("claude-a", claudeRaw, secEnvA);

        Map<String, Object> codexRaw = new LinkedHashMap<String, Object>();
        codexRaw.put("id", "codex-b");
        codexRaw.put("name", "Codex Account B");
        codexRaw.put("runtimeType", "acp");
        codexRaw.put("clientKind", "codex");
        codexRaw.put("command", "codex-acp");
        codexRaw.put("baseUrl", "https://openai-b.example.test");
        codexRaw.put("mcpPolicy", "inherit");
        vault.storeRuntimeEntrySecrets("codex-b", codexRaw, null, "sk-openai-secret-B");

        // Verify client sanitization hides secret values and exposes sorted secretEnvKeys
        Map<String, Object> sanitizedClaude = RuntimeSecretVault.sanitizeForClient(claudeRaw);
        Assert.assertNull(sanitizedClaude.get("apiKey"));
        Assert.assertNull(sanitizedClaude.get("secretEnv"));
        Assert.assertNull(sanitizedClaude.get("secretEnvRefs"));
        Assert.assertEquals(Boolean.TRUE, sanitizedClaude.get("apiKeyConfigured"));
        Assert.assertEquals(Arrays.asList("A_TOKEN", "Z_TOKEN"), sanitizedClaude.get("secretEnvKeys"));

        List<Map<String, Object>> stored = Arrays.asList(claudeRaw, codexRaw);
        Map<String, Object> claudeHydrated = vault.hydrateSecretsForInternalUse(sanitizedClaude, stored);
        Map<String, Object> codexHydrated = vault.hydrateSecretsForInternalUse(RuntimeSecretVault.sanitizeForClient(codexRaw), stored);

        ProcessBuilder pbA = new ProcessBuilder("echo", "a");
        pbA.environment().put("ANTHROPIC_API_KEY", "host-leaked-ant");
        pbA.environment().put("ANTHROPIC_AUTH_TOKEN", "host-leaked-auth-token");
        pbA.environment().put("ANTHROPIC_MODEL", "host-leaked-model");
        pbA.environment().put("OPENAI_API_KEY", "host-leaked-oai");
        pbA.environment().put("GEMINI_API_KEY", "host-leaked-gem");
        AcpProcessIsolationSupport.AcpIsolationPlan planA =
                AcpProcessIsolationSupport.applyToProcessBuilder(pbA, claudeHydrated, cfgDir);

        ProcessBuilder pbB = new ProcessBuilder("echo", "b");
        pbB.environment().put("ANTHROPIC_API_KEY", "host-leaked-ant");
        pbB.environment().put("ANTHROPIC_AUTH_TOKEN", "host-leaked-auth-token");
        pbB.environment().put("ANTHROPIC_MODEL", "host-leaked-model");
        pbB.environment().put("OPENAI_API_KEY", "host-leaked-oai");
        pbB.environment().put("GEMINI_API_KEY", "host-leaked-gem");
        AcpProcessIsolationSupport.AcpIsolationPlan planB =
                AcpProcessIsolationSupport.applyToProcessBuilder(pbB, codexHydrated, cfgDir);

        // Distinct profile roots & created subdirectories
        Assert.assertNotNull(planA.getProfileRoot());
        Assert.assertNotNull(planB.getProfileRoot());
        Assert.assertNotEquals(planA.getProfileRoot(), planB.getProfileRoot());
        Assert.assertTrue(Files.isDirectory(planA.getProfileRoot().resolve("home")));
        Assert.assertTrue(Files.isDirectory(planA.getProfileRoot().resolve("claude")));
        Assert.assertTrue(Files.isDirectory(planB.getProfileRoot().resolve("codex")));
        Assert.assertTrue(Files.isDirectory(planB.getProfileRoot().resolve("gemini")));

        Assert.assertNotEquals(pbA.environment().get("HOME"), pbB.environment().get("HOME"));
        Assert.assertNotEquals(pbA.environment().get("CLAUDE_CONFIG_DIR"), pbB.environment().get("CLAUDE_CONFIG_DIR"));
        Assert.assertNotEquals(pbA.environment().get("CODEX_HOME"), pbB.environment().get("CODEX_HOME"));
        Assert.assertNotEquals(pbA.environment().get("GEMINI_CLI_HOME"), pbB.environment().get("GEMINI_CLI_HOME"));

        // Account A got its own Anthropic key & decrypted secretEnv, and cleared inherited OpenAI/Gemini keys
        Assert.assertEquals("sk-ant-secret-A", pbA.environment().get("ANTHROPIC_API_KEY"));
        Assert.assertNull(pbA.environment().get("ANTHROPIC_AUTH_TOKEN"));
        Assert.assertEquals("https://anthropic-a.example.test", pbA.environment().get("ANTHROPIC_BASE_URL"));
        Assert.assertEquals("deepseek-v4.1-flash", pbA.environment().get("ANTHROPIC_MODEL"));
        Assert.assertNull(pbA.environment().get("OPENAI_API_KEY"));
        Assert.assertNull(pbA.environment().get("GEMINI_API_KEY"));
        Assert.assertEquals("a-val-secret", pbA.environment().get("A_TOKEN"));
        Assert.assertEquals("z-val-secret", pbA.environment().get("Z_TOKEN"));
        Assert.assertEquals("acct-a", pbA.environment().get("PUBLIC_TAG"));
        Assert.assertEquals("read-only", pbA.environment().get("AI4J_PERMISSION_MODE"));
        Assert.assertFalse(planA.isInjectMcpServers());

        // Account B got its own OpenAI key, cleared inherited Anthropic/Gemini keys, and inherits MCP
        Assert.assertEquals("sk-openai-secret-B", pbB.environment().get("OPENAI_API_KEY"));
        Assert.assertEquals("https://openai-b.example.test", pbB.environment().get("OPENAI_BASE_URL"));
        Assert.assertNull(pbB.environment().get("ANTHROPIC_API_KEY"));
        Assert.assertNull(pbB.environment().get("ANTHROPIC_AUTH_TOKEN"));
        Assert.assertNull(pbB.environment().get("ANTHROPIC_MODEL"));
        Assert.assertNull(pbB.environment().get("GEMINI_API_KEY"));
        Assert.assertTrue(planB.isInjectMcpServers());
    }

    /** (3) DEF-POOL-06: HTTP 429 circuit breaker, seamless failover preserving worktree & lease, pool exhausted alert & inbox, secret-preserving update & circuit reset. */
    @Test
    public void testHttp429CircuitBreakerFailoverExhaustionAndInboxAlert() throws Exception {
        Path ws = tempFolder.newFolder("ws-failover-git").toPath().toAbsolutePath().normalize();
        Path cfgDir = tempFolder.newFolder("cfg-failover-git").toPath();
        initGitRepo(ws);

        try (MockOpenAiServer primary429 = new MockOpenAiServer("sk-primary", 429, null);
             MockOpenAiServer backupServer = new MockOpenAiServer("sk-backup", 200, "Completed by backup account")) {
            primary429.retryAfterHeader = "30";
            primary429.errorMessage = "Rate limit exceeded, retry after 30s";

            HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-failover", () -> "agent", null);
            HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(
                    ws, cp, () -> null, () -> "fallback-model", null, null, cfgDir);

            final List<Map<String, Object>> failoverEvents = new CopyOnWriteArrayList<Map<String, Object>>();
            final List<Map<String, Object>> exhaustedAlerts = new CopyOnWriteArrayList<Map<String, Object>>();
            orch.setRuntimePoolEventSink(new RuntimePoolRouter.RuntimeEventSink() {
                @Override
                public void onFailover(Map<String, Object> event) {
                    failoverEvents.add(event);
                }

                @Override
                public void onPoolExhausted(Map<String, Object> alert) {
                    exhaustedAlerts.add(alert);
                }
            });

            try {
                ObjectNode pNode = CliJson.newObject();
                pNode.put("id", "rt-primary");
                pNode.put("name", "Primary Account");
                pNode.put("runtimeType", "ai4j-sdk");
                pNode.put("providerId", "openai");
                pNode.put("protocol", "chat");
                pNode.put("model", "gpt-primary");
                pNode.put("baseUrl", primary429.baseUrl);
                pNode.put("apiKey", "sk-primary");
                pNode.put("poolGroup", "prod-pool");
                pNode.put("weight", 150);
                orch.createRuntimeInstance(pNode);

                ObjectNode bNode = CliJson.newObject();
                bNode.put("id", "rt-backup");
                bNode.put("name", "Backup Account");
                bNode.put("runtimeType", "ai4j-sdk");
                bNode.put("providerId", "openai");
                bNode.put("protocol", "chat");
                bNode.put("model", "gpt-backup");
                bNode.put("baseUrl", backupServer.baseUrl);
                bNode.put("apiKey", "sk-backup");
                bNode.put("poolGroup", "prod-pool");
                bNode.put("weight", 100);
                orch.createRuntimeInstance(bNode);

                TaskRecord task = cp.getGateway().createTask(HarnessTaskSpec.builder()
                        .scopeKey(cp.getScopeKey())
                        .title("Failover Worktree Task")
                        .goal("Deliver work seamlessly across 429 failover")
                        .build());

                long beforeDispatch = System.currentTimeMillis();
                ObjectNode dispatch = CliJson.newObject();
                dispatch.put("taskId", task.getTaskId());
                dispatch.put("instructions", "Complete task in isolated worktree");
                dispatch.put("runtimeInstanceId", "rt-primary");
                dispatch.put("worktree", true);
                dispatch.put("autoSubmit", true);
                dispatch.put("autoReview", false);

                Map<String, Object> result = orch.dispatchWorker(dispatch);
                Assert.assertEquals("completed", result.get("status"));
                Assert.assertEquals(Boolean.TRUE, result.get("submitted"));
                Assert.assertEquals("rt-backup", result.get("runtimeInstanceId"));
                Assert.assertNotNull(result.get("worktreePath"));
                Assert.assertNotNull(result.get("worktreeBranch"));
                Assert.assertNotNull(result.get("executionId"));
                Assert.assertTrue(Files.isDirectory(java.nio.file.Paths.get(String.valueOf(result.get("worktreePath")))));

                // Same execution lease completed without creating a second execution
                List<ExecutionRecord> taskExecs = new ArrayList<ExecutionRecord>();
                for (ExecutionRecord e : cp.getGateway().getState().getExecutions().values()) {
                    if (task.getTaskId().equals(e.getTaskId())) {
                        taskExecs.add(e);
                    }
                }
                Assert.assertEquals(1, taskExecs.size());
                Assert.assertEquals(result.get("executionId"), taskExecs.get(0).getExecutionId());

                // N-02: Worker delivery evidence and submission verificationNotes reflect post-failover backup runtime
                boolean foundBackupSubmissionNote = false;
                for (SubmissionRecord sub : cp.getGateway().getState().getSubmissions().values()) {
                    if (task.getTaskId().equals(sub.getTaskId()) && sub.getVerificationNotes() != null
                            && sub.getVerificationNotes().contains("runtime `rt-backup`")) {
                        foundBackupSubmissionNote = true;
                        break;
                    }
                }
                Assert.assertTrue("Submission verificationNotes must record post-failover rt-backup", foundBackupSubmissionNote);
                boolean foundBackupEvidence = false;
                for (EvidenceRecord ev : cp.getGateway().getState().getEvidence().values()) {
                    if (task.getTaskId().equals(ev.getTaskId()) && "worker-delivery:ai4j-sdk".equals(ev.getKind())) {
                        foundBackupEvidence = true;
                        break;
                    }
                }
                Assert.assertTrue("Worker delivery evidence must record post-failover runtime type", foundBackupEvidence);

                // Primary transitioned to COOLDOWN_429 with future cooldownUntilEpochMs
                Assert.assertEquals(RuntimeAccountHealthState.COOLDOWN_429, orch.getPoolRouter().getHealthState("rt-primary"));
                Assert.assertTrue(orch.getPoolRouter().getCooldownUntilEpochMs("rt-primary") > beforeDispatch);

                // Failover event emitted
                Assert.assertEquals(1, failoverEvents.size());
                Assert.assertEquals("rt-primary", failoverEvents.get(0).get("fromRuntimeId"));
                Assert.assertEquals("rt-backup", failoverEvents.get(0).get("toRuntimeId"));
                Assert.assertEquals("RATE_LIMITED", failoverEvents.get(0).get("reason"));

                // Verify updateRuntimeInstance preserves existing secret when apiKey is omitted
                ObjectNode updateMetaOnly = CliJson.newObject();
                updateMetaOnly.put("id", "rt-backup");
                updateMetaOnly.put("weight", 120);
                Map<String, Object> updatedBackup = orch.updateRuntimeInstance(updateMetaOnly);
                @SuppressWarnings("unchecked")
                Map<String, Object> updatedView = (Map<String, Object>) updatedBackup.get("runtime");
                Assert.assertEquals(Integer.valueOf(120), updatedView.get("weight"));
                Assert.assertEquals(Boolean.TRUE, updatedView.get("apiKeyConfigured"));
                // Still authenticates with original sk-backup!
                Assert.assertEquals("Completed by backup account", orch.invokeSdkRuntime(updatedView, "sys", "verify kept key"));

                // Now cause backup to return 401 AUTH_EXPIRED while primary is in COOLDOWN_429 -> POOL EXHAUSTED!
                backupServer.statusCode = 401;
                backupServer.errorMessage = "Invalid API key (invalid_api_key)";
                TaskRecord task2 = cp.getGateway().createTask(HarnessTaskSpec.builder()
                        .scopeKey(cp.getScopeKey())
                        .title("Exhausted Pool Task")
                        .goal("Should trigger pool exhausted alert")
                        .build());
                ObjectNode dispatch2 = CliJson.newObject();
                dispatch2.put("taskId", task2.getTaskId());
                dispatch2.put("instructions", "Attempt on exhausted pool");
                dispatch2.put("runtimeInstanceId", "rt-primary");
                dispatch2.put("autoSubmit", false);
                try {
                    Map<String, Object> unexpected = orch.dispatchWorker(dispatch2);
                    Assert.fail("Expected pool exhaustion exception, but got: " + unexpected
                            + " | primaryState=" + orch.getPoolRouter().getHealthState("rt-primary")
                            + " | backupState=" + orch.getPoolRouter().getHealthState("rt-backup")
                            + " | backupReqs=" + backupServer.requestCount.get()
                            + " | primaryReqs=" + primary429.requestCount.get());
                } catch (IllegalStateException expected) {
                    Assert.assertTrue(expected.getMessage().contains("exhausted"));
                }

                Assert.assertEquals(RuntimeAccountHealthState.AUTH_EXPIRED, orch.getPoolRouter().getHealthState("rt-backup"));
                Assert.assertFalse(exhaustedAlerts.isEmpty());
                Assert.assertEquals("prod-pool", exhaustedAlerts.get(0).get("poolGroup"));
                Assert.assertEquals(1, orch.getActivePoolAlerts().size());

                // Reset circuit restores HEALTHY and clears active alert
                ObjectNode resetP = CliJson.newObject();
                resetP.put("id", "rt-primary");
                orch.resetRuntimeCircuit(resetP);
                Assert.assertEquals(RuntimeAccountHealthState.HEALTHY, orch.getPoolRouter().getHealthState("rt-primary"));
                Assert.assertTrue(orch.getActivePoolAlerts().isEmpty());
            } finally {
                orch.shutdown();
                cp.close();
            }

            // Also verify TuiBridgeService + MultiWorkspaceInboxAggregator surfaces POOL_EXHAUSTED exception item
            Path inboxWs = tempFolder.newFolder("ws-inbox-alert").toPath().toAbsolutePath().normalize();
            try (TuiBridgeService bridge = new TuiBridgeService(
                    inboxWs, Collections.<String, String>emptyMap(), new Properties(),
                    null, null, null, null, null, ApprovalMode.SAFE, true, false)) {
                String pId = "rt-inbox-p-" + System.nanoTime();
                String bId = "rt-inbox-b-" + System.nanoTime();
                try {
                    ObjectNode c1 = CliJson.newObject();
                    c1.put("id", pId);
                    c1.put("name", "Inbox Primary");
                    c1.put("runtimeType", "ai4j-sdk");
                    c1.put("providerId", "openai");
                    c1.put("protocol", "chat");
                    c1.put("baseUrl", primary429.baseUrl);
                    c1.put("apiKey", "sk-primary");
                    c1.put("poolGroup", "inbox-pool");
                    bridge.handleRequest("harness.runtime.create", c1);

                    ObjectNode c2 = CliJson.newObject();
                    c2.put("id", bId);
                    c2.put("name", "Inbox Backup");
                    c2.put("runtimeType", "ai4j-sdk");
                    c2.put("providerId", "openai");
                    c2.put("protocol", "chat");
                    c2.put("baseUrl", backupServer.baseUrl);
                    c2.put("apiKey", "sk-backup");
                    c2.put("poolGroup", "inbox-pool");
                    bridge.handleRequest("harness.runtime.create", c2);

                    ObjectNode d = CliJson.newObject();
                    d.put("title", "Exhaust inbox pool");
                    d.put("instructions", "Trigger exhaustion");
                    d.put("runtimeInstanceId", pId);
                    d.put("autoSubmit", false);
                    try {
                        bridge.handleRequest("harness.worker.dispatch", d);
                    } catch (RuntimeException expected) {
                    }

                    ConcurrentHashMap<String, TuiBridgeService> activeMap = new ConcurrentHashMap<String, TuiBridgeService>();
                    activeMap.put(inboxWs.toString(), bridge);
                    Map<String, Object> inbox = MultiWorkspaceInboxAggregator.buildGlobalInbox(activeMap, null);
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> items = (List<Map<String, Object>>) inbox.get("items");
                    Map<String, Object> poolItem = null;
                    String expectedId = "local::" + DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(inboxWs).toString()
                            + "::exception::pool:inbox-pool";
                    for (Map<String, Object> item : items) {
                        if (expectedId.equals(item.get("id"))) {
                            poolItem = item;
                            break;
                        }
                    }
                    Assert.assertNotNull("Global inbox must surface POOL_EXHAUSTED exception item", poolItem);
                    Assert.assertEquals("exception", poolItem.get("category"));
                    Assert.assertEquals("POOL_EXHAUSTED", poolItem.get("status"));
                    Assert.assertNotNull(poolItem.get("blockedReason"));

                    // Resetting circuit clears the inbox alert
                    ObjectNode resetReq = CliJson.newObject();
                    resetReq.put("id", pId);
                    bridge.handleRequest("harness.runtime.circuit.reset", resetReq);
                    Assert.assertTrue(bridge.getHarnessOrchestrator().getActivePoolAlerts().isEmpty());
                } finally {
                    ObjectNode rm1 = CliJson.newObject();
                    rm1.put("id", pId);
                    bridge.handleRequest("harness.runtime.remove", rm1);
                    ObjectNode rm2 = CliJson.newObject();
                    rm2.put("id", bId);
                    bridge.handleRequest("harness.runtime.remove", rm2);
                }
            }
        }
    }

    /** (4) DEF-POOL-04 & DEF-POOL-05: LocalAutoClaimScheduler write-surface conflict avoidance + Router concurrency/weight/tier. */
    @Test
    public void testAutoClaimSchedulerConflictAvoidanceAndPoolRoutingScoring() throws Exception {
        Path ws = tempFolder.newFolder("ws-autoclaim").toPath();
        Path cfgDir = tempFolder.newFolder("cfg-autoclaim").toPath();

        final CountDownLatch task1Started = new CountDownLatch(1);
        final CountDownLatch releaseTask1 = new CountDownLatch(1);
        final CountDownLatch task3Done = new CountDownLatch(1);
        final CountDownLatch task2Done = new CountDownLatch(1);
        final AtomicReference<String> task1IdRef = new AtomicReference<String>();
        final AtomicReference<String> task2IdRef = new AtomicReference<String>();
        final AtomicReference<String> task3IdRef = new AtomicReference<String>();

        AgentModelClient gatingClient = new AgentModelClient() {
            private AgentModelResult handlePrompt(AgentPrompt prompt) throws Exception {
                String instr = prompt.getInstructions() == null ? "" : prompt.getInstructions();
                if (instr.contains("closeout-reviewer")) {
                    return AgentModelResult.builder().outputText("VERDICT: APPROVED\nAll checks verified.").build();
                }
                String combined = instr + " " + String.valueOf(prompt.getItems());
                if (task1IdRef.get() != null && combined.contains(task1IdRef.get())) {
                    task1Started.countDown();
                    releaseTask1.await(10, TimeUnit.SECONDS);
                    return AgentModelResult.builder().outputText("Task 1 done").build();
                }
                if (task3IdRef.get() != null && combined.contains(task3IdRef.get())) {
                    task3Done.countDown();
                    return AgentModelResult.builder().outputText("Task 3 done").build();
                }
                if (task2IdRef.get() != null && combined.contains(task2IdRef.get())) {
                    task2Done.countDown();
                    return AgentModelResult.builder().outputText("Task 2 done").build();
                }
                return AgentModelResult.builder().outputText("Done").build();
            }

            @Override
            public AgentModelResult create(AgentPrompt prompt) throws Exception {
                return handlePrompt(prompt);
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) throws Exception {
                AgentModelResult res = handlePrompt(prompt);
                if (listener != null && res.getOutputText() != null) {
                    listener.onDeltaText(res.getOutputText());
                    listener.onComplete(res);
                }
                return res;
            }
        };

        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-auto", () -> "agent", null);
        HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(
                ws, cp, () -> gatingClient, () -> "mock-model", null, null, cfgDir);
        try {
            HarnessCommandGateway gw = cp.getGateway();
            TaskRecord t1 = gw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(cp.getScopeKey())
                    .title("Core Engine Refactor")
                    .goal("Refactor core engine")
                    .priority(10)
                    .metadata(Collections.<String, Object>singletonMap("writeScopes", Collections.singletonList("src/core/engine.java")))
                    .build());
            TaskRecord t2 = gw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(cp.getScopeKey())
                    .title("Core Directory Cleanup")
                    .goal("Cleanup core directory")
                    .priority(9)
                    .metadata(Collections.<String, Object>singletonMap("writeScopes", Collections.singletonList("src/core/")))
                    .build());
            TaskRecord t3 = gw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(cp.getScopeKey())
                    .title("Docs Update")
                    .goal("Update docs readme")
                    .priority(5)
                    .metadata(Collections.<String, Object>singletonMap("writeScopes", Collections.singletonList("docs/readme.md")))
                    .build());
            task1IdRef.set(t1.getTaskId());
            task2IdRef.set(t2.getTaskId());
            task3IdRef.set(t3.getTaskId());

            ObjectNode cfg = CliJson.newObject();
            cfg.put("enabled", false);
            cfg.put("maxConcurrent", 2);
            cfg.put("defaultPoolGroup", "default");
            cfg.put("useWorktree", false);
            orch.configureAutoClaim(cfg);

            // Tick 1: claims Task 1 (priority 10) and Task 3 (priority 5), skipping conflicting Task 2 (priority 9)!
            Map<String, Object> tick1 = orch.getAutoClaimScheduler().tickOnce();
            @SuppressWarnings("unchecked")
            List<String> claimed1 = (List<String>) tick1.get("claimedTaskIds");
            Assert.assertEquals(Arrays.asList(t1.getTaskId(), t3.getTaskId()), claimed1);
            Assert.assertTrue(((Number) tick1.get("skippedConflictCount")).longValue() >= 1L);

            Assert.assertTrue("Task 1 should start running", task1Started.await(10, TimeUnit.SECONDS));
            Assert.assertTrue("Task 3 should run concurrently", task3Done.await(10, TimeUnit.SECONDS));

            // Release Task 1 and wait until Task 1 (and Task 3) finish submission cleanly
            releaseTask1.countDown();
            long waitDeadline = System.currentTimeMillis() + 10_000L;
            while (System.currentTimeMillis() < waitDeadline) {
                TaskRecord cur1 = gw.getTask(t1.getTaskId());
                ExecutionRecord e1 = gw.getExecution(cur1.getLastExecutionId());
                if (e1 != null && e1.getStatus() != ExecutionStatus.RUNNING && e1.getStatus() != ExecutionStatus.WAITING
                        && !orch.getWorkerRuntimeSupport().hasActiveWorkerForTask(t1.getTaskId())
                        && !orch.getWorkerRuntimeSupport().hasActiveWorkerForTask(t3.getTaskId())) {
                    break;
                }
                Thread.sleep(50L);
            }

            // Tick 2: now Task 1 finished, Task 2 is no longer conflicted and is claimed!
            Map<String, Object> tick2 = orch.getAutoClaimScheduler().tickOnce();
            @SuppressWarnings("unchecked")
            List<String> claimed2 = (List<String>) tick2.get("claimedTaskIds");
            Assert.assertEquals(Collections.singletonList(t2.getTaskId()), claimed2);
            Assert.assertTrue("Task 2 should execute after conflict cleared", task2Done.await(10, TimeUnit.SECONDS));
            long t2Wait = System.currentTimeMillis() + 10_000L;
            while (System.currentTimeMillis() < t2Wait && orch.getWorkerRuntimeSupport().hasActiveWorkerForTask(t2.getTaskId())) {
                Thread.sleep(50L);
            }
        } finally {
            releaseTask1.countDown();
            orch.shutdown();
            cp.close();
        }

        // Direct RuntimePoolRouter unit assertions: maxConcurrent, weight, tier, NON_ROUTING_ERROR, half-open recovery
        AtomicLong clock = new AtomicLong(1_000_000L);
        RuntimePoolRouter router = new RuntimePoolRouter(clock::get, 5_000L, 60_000L, 2);

        Map<String, Object> rtLight = runtimeEntry("rt-light", "ai4j-sdk", "pool-s", 2, 50, 5, true);
        Map<String, Object> rtHeavy = runtimeEntry("rt-heavy", "ai4j-sdk", "pool-s", 1, 200, 5, true);
        Map<String, Object> rtPremium = runtimeEntry("rt-premium", "ai4j-sdk", "pool-s", 2, 100, 9, true);
        List<Map<String, Object>> pool = Arrays.asList(rtLight, rtHeavy, rtPremium);

        // Higher weight selected first when tier unconstrained
        List<Map<String, Object>> ranked = router.selectCandidates("auto", "pool-s", "ai4j-sdk", 0, null, null, pool, true);
        Assert.assertEquals("rt-heavy", ranked.get(0).get("id"));

        // Per-instance maxConcurrent=1 saturation skips rt-heavy cleanly
        Assert.assertTrue(router.tryAcquirePermit("rt-heavy", 1));
        Assert.assertFalse(router.tryAcquirePermit("rt-heavy", 1));
        List<Map<String, Object>> rankedWhenFull = router.selectCandidates("auto", "pool-s", "ai4j-sdk", 0, null, null, pool, true);
        Assert.assertEquals("rt-premium", rankedWhenFull.get(0).get("id"));
        router.releasePermit("rt-heavy");

        // Tier filtering: minTier=8 only returns rt-premium (tier 9)
        List<Map<String, Object>> highTier = router.selectCandidates("auto", "pool-s", "ai4j-sdk", 8, null, null, pool, true);
        Assert.assertEquals(1, highTier.size());
        Assert.assertEquals("rt-premium", highTier.get(0).get("id"));

        // NON_ROUTING_ERROR (400 / context_length_exceeded) must NOT trip circuit breaker or trigger failover
        final AtomicInteger calls = new AtomicInteger(0);
        try {
            router.executeWithFailover("rt-heavy", "pool-s", "ai4j-sdk", 0, "t-non-routing", true, pool, null,
                    new RuntimePoolRouter.RuntimeInvocation<String>() {
                        @Override
                        public String invoke(Map<String, Object> hydratedRuntime) {
                            calls.incrementAndGet();
                            throw new IllegalArgumentException("HTTP 400 context_length_exceeded");
                        }
                    });
            Assert.fail("Expected non-routing exception to propagate");
        } catch (IllegalArgumentException expected) {
            Assert.assertEquals(1, calls.get());
            Assert.assertEquals(RuntimeAccountHealthState.HEALTHY, router.getHealthState("rt-heavy"));
        }

        // 429 cooldown expires via controllable clock without sleeping
        try {
            router.executeWithFailover("rt-heavy", "pool-s", "ai4j-sdk", 0, "t-429", false, pool, null,
                    new RuntimePoolRouter.RuntimeInvocation<String>() {
                        @Override
                        public String invoke(Map<String, Object> hydratedRuntime) {
                            throw new RuntimeException("HTTP 429 Too Many Requests retry after 10s");
                        }
                    });
            Assert.fail("Expected 429");
        } catch (RuntimeException expected) {
        }
        Assert.assertEquals(RuntimeAccountHealthState.COOLDOWN_429, router.getHealthState("rt-heavy"));
        Assert.assertEquals(1_010_000L, router.getCooldownUntilEpochMs("rt-heavy"));
        // Still blocked at +5s
        clock.addAndGet(5_000L);
        Assert.assertFalse(router.selectCandidates("rt-heavy", "pool-s", "ai4j-sdk", 0, null, null, pool, false).size() > 0);
        // Half-open recovery at +10s
        clock.addAndGet(5_000L);
        Assert.assertEquals(1, router.selectCandidates("rt-heavy", "pool-s", "ai4j-sdk", 0, null, null, pool, false).size());
    }

    /** (5) HTTP Route Mapping & Pool RPC Dispatch Contract. */
    @Test
    public void testHttpPostRouteMappingAndPoolRpcDispatch() throws Exception {
        Assert.assertEquals("harness.runtime.update",
                Ai4jHttpDaemonServer.mapHarnessPostPathToRpc("/harness/runtime/update"));
        Assert.assertEquals("harness.runtime.circuit.reset",
                Ai4jHttpDaemonServer.mapHarnessPostPathToRpc("/harness/runtime/circuit/reset"));
        Assert.assertEquals("harness.autoclaim.configure",
                Ai4jHttpDaemonServer.mapHarnessPostPathToRpc("/harness/autoclaim/configure"));
        Assert.assertEquals("harness.autoclaim.trigger",
                Ai4jHttpDaemonServer.mapHarnessPostPathToRpc("/harness/autoclaim/trigger"));
        Assert.assertNull(Ai4jHttpDaemonServer.mapHarnessPostPathToRpc("/harness/unknown/path"));

        Path ws = tempFolder.newFolder("ws-routes").toPath();
        Path cfgDir = tempFolder.newFolder("cfg-routes").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-rt", () -> "agent", null);
        HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(
                ws, cp, () -> null, () -> "m", null, null, cfgDir);
        try {
            Assert.assertTrue(HarnessRuntimePoolRoutes.isPoolRpcMethod("harness.runtime.pool.status"));
            Map<String, Object> poolStatus = HarnessRuntimePoolRoutes.handleRpc("harness.runtime.pool.status", null, orch);
            Assert.assertNotNull(poolStatus.get("totalAccounts"));
            Assert.assertNotNull(poolStatus.get("autoClaim"));

            ObjectNode cfg = CliJson.newObject();
            cfg.put("enabled", false);
            cfg.put("maxConcurrent", 3);
            cfg.put("defaultPoolGroup", "team-alpha");
            Map<String, Object> autoCfg = HarnessRuntimePoolRoutes.handleRpc("harness.autoclaim.configure", cfg, orch);
            Assert.assertEquals(Integer.valueOf(3), autoCfg.get("maxConcurrent"));
            Assert.assertEquals("team-alpha", autoCfg.get("defaultPoolGroup"));

            Map<String, Object> trig = HarnessRuntimePoolRoutes.handleRpc("harness.autoclaim.trigger", null, orch);
            Assert.assertEquals(Integer.valueOf(0), trig.get("claimedCount"));
        } finally {
            orch.shutdown();
            cp.close();
        }
    }

    /** (6) F-01 Regression: Desktop/config 'chat_completions' alias resolves to CliProtocol.CHAT and hits /chat/completions. */
    @Test
    public void testSdkProtocolAliasChatCompletionsResolvesToChatAndHitsChatEndpoint() throws Exception {
        Assert.assertEquals(CliProtocol.CHAT,
                RuntimeSdkClientFactory.resolveProtocol("chat_completions", PlatformType.OPENAI, null));
        Assert.assertEquals(CliProtocol.CHAT,
                RuntimeSdkClientFactory.resolveProtocol("chat-completions", PlatformType.OPENAI, "https://api.openai.com/v1"));
        Assert.assertEquals(CliProtocol.CHAT,
                RuntimeSdkClientFactory.resolveProtocol("openai_chat", PlatformType.OPENAI, null));
        Assert.assertEquals(CliProtocol.CHAT,
                RuntimeSdkClientFactory.resolveProtocol("chat_completions", PlatformType.DOUBAO, null));
        Assert.assertEquals(CliProtocol.RESPONSES,
                RuntimeSdkClientFactory.resolveProtocol("responses", PlatformType.OPENAI, null));

        Path ws = tempFolder.newFolder("ws-proto-alias").toPath();
        Path cfgDir = tempFolder.newFolder("cfg-proto-alias").toPath();
        try (MockOpenAiServer chatServer = new MockOpenAiServer("sk-proto-chat", 200, "chat-completions-ok")) {
            HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-proto", () -> "agent", null);
            HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(
                    ws, cp, () -> null, () -> "global-model", null, null, cfgDir);
            try {
                ObjectNode rt = CliJson.newObject();
                rt.put("id", "rt-proto-alias");
                rt.put("name", "OpenAI Chat Alias");
                rt.put("runtimeType", "ai4j-sdk");
                rt.put("providerId", "openai");
                rt.put("protocol", "chat_completions");
                rt.put("model", "gpt-4o");
                rt.put("baseUrl", chatServer.baseUrl);
                rt.put("apiKey", "sk-proto-chat");
                Map<String, Object> created = orch.createRuntimeInstance(rt);
                @SuppressWarnings("unchecked")
                Map<String, Object> view = (Map<String, Object>) created.get("runtime");

                String out = orch.invokeSdkRuntime(view, "sys", "hello alias");
                Assert.assertEquals("chat-completions-ok", out);
                Assert.assertFalse("Server must receive request", chatServer.seenPaths.isEmpty());
                Assert.assertTrue("Expected /chat/completions path, got: " + chatServer.seenPaths.get(0),
                        chatServer.seenPaths.get(0).endsWith("/chat/completions"));
            } finally {
                orch.shutdown();
                cp.close();
            }
        }
    }

    /** (7) F-02 Regression: auto/omitted runtimeInstanceId targeting an exhausted custom poolGroup fails closed without falling back to sdk-default. */
    @Test
    public void testExhaustedCustomPoolGroupAutoDispatchFailsClosedWithoutSdkDefaultFallback() throws Exception {
        Path ws = tempFolder.newFolder("ws-auto-exhaust").toPath().toAbsolutePath().normalize();
        Path cfgDir = tempFolder.newFolder("cfg-auto-exhaust").toPath();
        final AtomicInteger globalSupplierCalls = new AtomicInteger(0);
        Supplier<AgentModelClient> forbiddenGlobalSupplier = new Supplier<AgentModelClient>() {
            @Override
            public AgentModelClient get() {
                globalSupplierCalls.incrementAndGet();
                throw new AssertionError("Global sdk-default MUST NOT be invoked when custom poolGroup is exhausted");
            }
        };

        try (MockOpenAiServer failing401 = new MockOpenAiServer("sk-bad", 401, null)) {
            failing401.errorMessage = "Invalid API key provided (invalid_api_key)";
            HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-exhaust", () -> "agent", null);
            HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(
                    ws, cp, forbiddenGlobalSupplier, () -> "global-model", null, null, cfgDir);
            final List<Map<String, Object>> exhaustedAlerts = new CopyOnWriteArrayList<Map<String, Object>>();
            orch.setRuntimePoolEventSink(new RuntimePoolRouter.RuntimeEventSink() {
                @Override
                public void onFailover(Map<String, Object> event) {
                }

                @Override
                public void onPoolExhausted(Map<String, Object> alert) {
                    exhaustedAlerts.add(alert);
                }
            });
            try {
                ObjectNode disabledRt = CliJson.newObject();
                disabledRt.put("id", "rt-iso-disabled");
                disabledRt.put("name", "Isolated Disabled");
                disabledRt.put("runtimeType", "ai4j-sdk");
                disabledRt.put("providerId", "openai");
                disabledRt.put("protocol", "chat");
                disabledRt.put("baseUrl", failing401.baseUrl);
                disabledRt.put("apiKey", "sk-disabled");
                disabledRt.put("poolGroup", "isolated-pool");
                disabledRt.put("enabled", false);
                orch.createRuntimeInstance(disabledRt);

                ObjectNode activeRt = CliJson.newObject();
                activeRt.put("id", "rt-iso-401");
                activeRt.put("name", "Isolated 401");
                activeRt.put("runtimeType", "ai4j-sdk");
                activeRt.put("providerId", "openai");
                activeRt.put("protocol", "chat");
                activeRt.put("baseUrl", failing401.baseUrl);
                activeRt.put("apiKey", "sk-bad");
                activeRt.put("poolGroup", "isolated-pool");
                activeRt.put("enabled", true);
                orch.createRuntimeInstance(activeRt);

                // First call trips rt-iso-401 -> AUTH_EXPIRED and exhausts isolated-pool
                ObjectNode d1 = CliJson.newObject();
                d1.put("title", "Exhaust isolated pool step 1");
                d1.put("instructions", "Run on isolated-pool");
                d1.put("runtimeInstanceId", "auto");
                d1.put("poolGroup", "isolated-pool");
                d1.put("autoSubmit", false);
                try {
                    orch.dispatchWorker(d1);
                    Assert.fail("Expected pool exhaustion on first auto dispatch");
                } catch (IllegalStateException expected) {
                    Assert.assertTrue(expected.getMessage().contains("exhausted"));
                }
                Assert.assertEquals(0, globalSupplierCalls.get());
                Assert.assertEquals(RuntimeAccountHealthState.AUTH_EXPIRED, orch.getPoolRouter().getHealthState("rt-iso-401"));
                Assert.assertEquals(1, exhaustedAlerts.size());
                Assert.assertEquals("isolated-pool", exhaustedAlerts.get(0).get("poolGroup"));

                // Second call: isolated-pool is ALREADY exhausted BEFORE resolveRuntimeForDispatch -> MUST NOT fall back to sdk-default
                ObjectNode d2 = CliJson.newObject();
                d2.put("title", "Exhaust isolated pool step 2");
                d2.put("instructions", "Must fail closed on already-exhausted pool");
                d2.put("runtimeInstanceId", "auto");
                d2.put("poolGroup", "isolated-pool");
                d2.put("autoSubmit", false);
                try {
                    orch.dispatchWorker(d2);
                    Assert.fail("Expected fail-closed exhaustion without falling back to sdk-default");
                } catch (IllegalStateException expected) {
                    Assert.assertTrue(expected.getMessage().contains("exhausted"));
                }
                Assert.assertEquals(0, globalSupplierCalls.get());
                Assert.assertTrue("Second exhausted alert must be emitted", exhaustedAlerts.size() >= 2);
                Assert.assertEquals(1, orch.getActivePoolAlerts().size());

                // Third call: omitted runtimeInstanceId with explicit poolGroup defaults to 'auto' and fails closed
                ObjectNode d3 = CliJson.newObject();
                d3.put("title", "Exhaust isolated pool omitted runtimeInstanceId");
                d3.put("instructions", "Omitted runtimeInstanceId must honor poolGroup");
                d3.put("poolGroup", "isolated-pool");
                d3.put("autoSubmit", false);
                try {
                    orch.dispatchWorker(d3);
                    Assert.fail("Expected fail-closed exhaustion when runtimeInstanceId is omitted with poolGroup");
                } catch (IllegalStateException expected) {
                    Assert.assertTrue(expected.getMessage().contains("exhausted"));
                }
                Assert.assertEquals(0, globalSupplierCalls.get());
            } finally {
                orch.shutdown();
                cp.close();
            }

            // Global Inbox integration for auto + exhausted custom poolGroup
            Path inboxWs = tempFolder.newFolder("ws-auto-inbox").toPath().toAbsolutePath().normalize();
            try (TuiBridgeService bridge = new TuiBridgeService(
                    inboxWs, Collections.<String, String>emptyMap(), new Properties(),
                    null, null, null, null, null, ApprovalMode.SAFE, true, false)) {
                String disId = "rt-auto-dis-" + System.nanoTime();
                try {
                    ObjectNode c = CliJson.newObject();
                    c.put("id", disId);
                    c.put("name", "Disabled Custom Pool Account");
                    c.put("runtimeType", "ai4j-sdk");
                    c.put("providerId", "openai");
                    c.put("protocol", "chat");
                    c.put("baseUrl", failing401.baseUrl);
                    c.put("apiKey", "sk-disabled");
                    c.put("poolGroup", "inbox-auto-pool");
                    c.put("enabled", false);
                    bridge.handleRequest("harness.runtime.create", c);

                    ObjectNode dispatch = CliJson.newObject();
                    dispatch.put("title", "Auto pool inbox trigger");
                    dispatch.put("instructions", "Should surface POOL_EXHAUSTED");
                    dispatch.put("runtimeInstanceId", "auto");
                    dispatch.put("poolGroup", "inbox-auto-pool");
                    dispatch.put("autoSubmit", false);
                    try {
                        bridge.handleRequest("harness.worker.dispatch", dispatch);
                        Assert.fail("Expected exhausted custom pool exception");
                    } catch (RuntimeException expected) {
                    }

                    ConcurrentHashMap<String, TuiBridgeService> activeMap = new ConcurrentHashMap<String, TuiBridgeService>();
                    activeMap.put(inboxWs.toString(), bridge);
                    Map<String, Object> inbox = MultiWorkspaceInboxAggregator.buildGlobalInbox(activeMap, null);
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> items = (List<Map<String, Object>>) inbox.get("items");
                    String expectedId = "local::" + DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(inboxWs).toString()
                            + "::exception::pool:inbox-auto-pool";
                    boolean found = false;
                    for (Map<String, Object> item : items) {
                        if (expectedId.equals(item.get("id")) && "POOL_EXHAUSTED".equals(item.get("status"))) {
                            found = true;
                            break;
                        }
                    }
                    Assert.assertTrue("Global inbox must surface POOL_EXHAUSTED for auto + custom poolGroup", found);
                } finally {
                    ObjectNode rm = CliJson.newObject();
                    rm.put("id", disId);
                    bridge.handleRequest("harness.runtime.remove", rm);
                }
            }
        }
    }

    /** (8) F-03 Regression: LocalAutoClaimScheduler never claims/dispatches READY review executions or budget-circuit-broken tasks as workers. */
    @Test
    public void testAutoClaimSchedulerRejectsReviewAndBudgetCircuitBrokenExecutions() throws Exception {
        Path ws = tempFolder.newFolder("ws-autoclaim-guard").toPath();
        Path cfgDir = tempFolder.newFolder("cfg-autoclaim-guard").toPath();

        final CountDownLatch healthyDone = new CountDownLatch(1);
        final List<String> executedPrompts = new CopyOnWriteArrayList<String>();
        final AtomicReference<String> healthyIdRef = new AtomicReference<String>();

        AgentModelClient trackingClient = new AgentModelClient() {
            private AgentModelResult handle(AgentPrompt prompt) {
                String combined = (prompt.getInstructions() == null ? "" : prompt.getInstructions())
                        + " " + String.valueOf(prompt.getItems());
                executedPrompts.add(combined);
                if (healthyIdRef.get() != null && combined.contains(healthyIdRef.get())) {
                    healthyDone.countDown();
                }
                return AgentModelResult.builder().outputText("Worker completed").build();
            }

            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                return handle(prompt);
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                AgentModelResult res = handle(prompt);
                if (listener != null && res.getOutputText() != null) {
                    listener.onDeltaText(res.getOutputText());
                    listener.onComplete(res);
                }
                return res;
            }
        };

        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-guard", () -> "agent", null);
        HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(
                ws, cp, () -> trackingClient, () -> "mock-model", null, null, cfgDir);
        try {
            HarnessCommandGateway gw = cp.getGateway();

            // 1. Highest-priority IN_REVIEW task with a READY REVIEW execution
            TaskRecord reviewTask = gw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(cp.getScopeKey())
                    .title("High Priority Review Task")
                    .goal("Already implemented and waiting for review")
                    .priority(100)
                    .build());
            ExecutionRecord implExec = gw.createExecution(HarnessExecutionSpec.builder()
                    .scopeKey(cp.getScopeKey())
                    .taskId(reviewTask.getTaskId())
                    .agentId("worker-prev")
                    .inputSummary("Initial impl")
                    .priority(100)
                    .build());
            ExecutionRecord claimedImpl = gw.claimExecution(implExec.getExecutionId(), "worker-prev", 60_000L);
            gw.submitTask(reviewTask.getTaskId(), claimedImpl.getExecutionId(),
                    HarnessSubmissionSpec.builder()
                            .completionClaim("Submitted impl")
                            .leaseId(claimedImpl.getLeaseId())
                            .fencingToken(claimedImpl.getFencingToken())
                            .build(),
                    HarnessActor.agent("worker-prev"));
            Assert.assertEquals(TaskStatus.IN_REVIEW, gw.getTask(reviewTask.getTaskId()).getStatus());
            ExecutionRecord readyReviewExec = gw.createExecution(HarnessExecutionSpec.builder()
                    .scopeKey(cp.getScopeKey())
                    .taskId(reviewTask.getTaskId())
                    .executionKind(ExecutionRecord.KIND_REVIEW)
                    .agentId("closeout-reviewer")
                    .inputSummary("Independent review")
                    .priority(100)
                    .build());
            Assert.assertTrue(readyReviewExec.reviewExecution());
            Assert.assertEquals(ExecutionStatus.READY, readyReviewExec.getStatus());

            // 2. Second-highest-priority ACTIVE task whose budget circuit breaker is tripped, with a READY execution
            TaskRecord brokenTask = gw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(cp.getScopeKey())
                    .title("High Priority Budget Broken Task")
                    .goal("Exceeded token budget")
                    .priority(90)
                    .build());
            gw.setTaskBudgetPolicy(brokenTask.getTaskId(), HarnessBudgetPolicy.builder().maxTokens(10L).build());
            ExecutionRecord brokenExec = gw.createExecution(HarnessExecutionSpec.builder()
                    .scopeKey(cp.getScopeKey())
                    .taskId(brokenTask.getTaskId())
                    .agentId("worker-broken")
                    .inputSummary("Over budget slice")
                    .priority(90)
                    .build());
            gw.reportSliceUsage(brokenTask.getTaskId(), brokenExec.getExecutionId(),
                    HarnessSliceUsage.builder().tokens(50L).build());
            Assert.assertTrue("Budget task must be circuit-broken",
                    gw.getTask(brokenTask.getTaskId()).getBudgetUsage().isCircuitBroken());

            // 3. Lower-priority healthy PLANNED task — the ONLY valid implementation candidate
            TaskRecord healthyTask = gw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(cp.getScopeKey())
                    .title("Healthy Implementation Task")
                    .goal("Should be claimed cleanly")
                    .priority(10)
                    .build());
            healthyIdRef.set(healthyTask.getTaskId());

            ObjectNode cfg = CliJson.newObject();
            cfg.put("enabled", false);
            cfg.put("maxConcurrent", 3);
            cfg.put("defaultPoolGroup", "default");
            cfg.put("useWorktree", false);
            orch.configureAutoClaim(cfg);

            Map<String, Object> tick = orch.getAutoClaimScheduler().tickOnce();
            @SuppressWarnings("unchecked")
            List<String> claimed = (List<String>) tick.get("claimedTaskIds");
            Assert.assertEquals(Collections.singletonList(healthyTask.getTaskId()), claimed);
            Assert.assertTrue("Healthy task must execute", healthyDone.await(10, TimeUnit.SECONDS));

            // Wait for healthy worker to settle
            long deadline = System.currentTimeMillis() + 10_000L;
            while (System.currentTimeMillis() < deadline
                    && orch.getWorkerRuntimeSupport().hasActiveWorkerForTask(healthyTask.getTaskId())) {
                Thread.sleep(50L);
            }

            // Verify review execution was NOT claimed/dispatched as an implementation worker and remains READY
            Assert.assertEquals(TaskStatus.IN_REVIEW, gw.getTask(reviewTask.getTaskId()).getStatus());
            Assert.assertEquals(ExecutionStatus.READY, gw.getExecution(readyReviewExec.getExecutionId()).getStatus());
            // Verify budget-broken execution was NOT claimed/dispatched and remains READY
            Assert.assertEquals(ExecutionStatus.READY, gw.getExecution(brokenExec.getExecutionId()).getStatus());
            for (String p : executedPrompts) {
                Assert.assertFalse("Review task must never be dispatched as implementation worker",
                        p.contains(reviewTask.getTaskId()));
                Assert.assertFalse("Budget-broken task must never be dispatched as implementation worker",
                        p.contains(brokenTask.getTaskId()));
            }
        } finally {
            orch.shutdown();
            cp.close();
        }
    }

    private static Map<String, Object> runtimeEntry(String id, String type, String poolGroup,
                                                    int maxConcurrent, int weight, int tier, boolean enabled) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", id);
        m.put("runtimeType", type);
        m.put("builtin", Boolean.FALSE);
        m.put("poolGroup", poolGroup);
        m.put("maxConcurrent", Integer.valueOf(maxConcurrent));
        m.put("weight", Integer.valueOf(weight));
        m.put("tier", Integer.valueOf(tier));
        m.put("enabled", Boolean.valueOf(enabled));
        return m;
    }
}
