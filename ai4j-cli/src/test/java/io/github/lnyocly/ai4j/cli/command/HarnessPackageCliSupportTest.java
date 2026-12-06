package io.github.lnyocly.ai4j.cli.command;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.tui.TerminalIO;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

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

public class HarnessPackageCliSupportTest {

    private HttpServer server;
    private String baseUrl;
    private Path tempDir;
    private final List<CapturedRequest> requests = Collections.synchronizedList(new ArrayList<CapturedRequest>());

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-cli-m2-pkg-");
        requests.clear();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/harness/", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                String method = exchange.getRequestMethod();
                String path = exchange.getRequestURI().getPath();
                String query = exchange.getRequestURI().getRawQuery();
                String body = readStream(exchange.getRequestBody());
                CapturedRequest req = new CapturedRequest(
                        method,
                        path,
                        query,
                        exchange.getRequestHeaders().getFirst("Authorization"),
                        exchange.getRequestHeaders().getFirst(HarnessControlPlaneProtocol.HEADER_TENANT_ID),
                        exchange.getRequestHeaders().getFirst(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY),
                        body);
                requests.add(req);

                if (path.endsWith("/packages/agents/validate")) {
                    writeJson(exchange, 200, "{\"valid\":true,\"packageType\":\"AGENT\",\"name\":\"reviewer-1\",\"digest\":\"sha256:aaa\",\"errors\":[]}");
                    return;
                }
                if (path.endsWith("/packages/agents/install")) {
                    writeJson(exchange, 200, "{\"package\":{\"blueprintId\":\"bp_1\",\"name\":\"reviewer-1\",\"version\":2}}");
                    return;
                }
                if (path.endsWith("/packages/agents")) {
                    writeJson(exchange, 200, "{\"tenantId\":\"tenant-a\",\"count\":1,\"packages\":[{\"blueprintId\":\"bp_1\",\"name\":\"reviewer-1\",\"version\":2,\"scopeKey\":\"repo/a\"}]}");
                    return;
                }
                if (path.contains("/packages/agents/")) {
                    writeJson(exchange, 200, "{\"name\":\"reviewer-1\",\"active\":{\"blueprintId\":\"bp_1\",\"name\":\"reviewer-1\",\"version\":2,\"model\":\"gpt-4.1\"},\"versions\":[{\"version\":1},{\"version\":2}]}");
                    return;
                }
                if (path.endsWith("/packages/squads/validate")) {
                    writeJson(exchange, 200, "{\"valid\":true,\"packageType\":\"SQUAD\",\"name\":\"core-squad\",\"digest\":\"sha256:bbb\",\"errors\":[]}");
                    return;
                }
                if (path.endsWith("/packages/squads/install")) {
                    writeJson(exchange, 200, "{\"package\":{\"squadPackageId\":\"sq_1\",\"name\":\"core-squad\",\"version\":1}}");
                    return;
                }
                if (path.endsWith("/packages/squads")) {
                    writeJson(exchange, 200, "{\"tenantId\":\"tenant-a\",\"count\":1,\"packages\":[{\"squadPackageId\":\"sq_1\",\"name\":\"core-squad\",\"version\":1}]}");
                    return;
                }
                if (path.contains("/packages/squads/")) {
                    writeJson(exchange, 200, "{\"name\":\"core-squad\",\"active\":{\"squadPackageId\":\"sq_1\",\"name\":\"core-squad\",\"version\":1,\"leaderAgentId\":\"lead-1\"},\"versions\":[{\"version\":1}]}");
                    return;
                }
                if (path.endsWith("/dispatch/candidates")) {
                    writeJson(exchange, 200, "{\"tenantId\":\"tenant-a\",\"eligibleCount\":1,\"totalCount\":2,\"candidates\":[{\"nodeId\":\"edge-gpu\",\"eligible\":true}]}");
                    return;
                }
                if (path.endsWith("/dispatch")) {
                    writeJson(exchange, 200, "{\"execution\":{\"executionId\":\"exec_101\",\"status\":\"READY\",\"agentId\":\"coder-1\"}}");
                    return;
                }
                if (path.endsWith("/dispatch-review")) {
                    writeJson(exchange, 200, "{\"alreadyDispatched\":false,\"execution\":{\"executionId\":\"exec_rev_1\",\"executionKind\":\"REVIEW\",\"reviewSubmissionId\":\"sub_1\"}}");
                    return;
                }
                if (path.endsWith("/recover") && path.contains("/executions/")) {
                    writeJson(exchange, 200, "{\"execution\":{\"executionId\":\"exec_9\",\"status\":\"READY\"},\"recovery\":{\"requeued\":true}}");
                    return;
                }
                if (path.endsWith("/dispatch/recover")) {
                    writeJson(exchange, 200, "{\"recoveredCount\":2,\"requeuedCount\":1,\"markedUnknownCount\":1}");
                    return;
                }
                writeJson(exchange, 404, "{\"errorCode\":\"NOT_FOUND\",\"message\":\"unknown path\"}");
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @After
    public void tearDown() throws Exception {
        if (server != null) {
            server.stop(0);
        }
        deleteTree(tempDir);
    }

    @Test
    public void testAgentAndSquadCommandsViaHarnessCommand() throws Exception {
        Path pkgDir = Files.createDirectory(tempDir.resolve("my-agent"));
        Path agentJson = pkgDir.resolve("agent.json");
        Files.write(agentJson, ("{"
                + "\"schema\":\"agent-package/v1\","
                + "\"name\":\"reviewer-1\","
                + "\"role\":\"reviewer\","
                + "\"model\":\"gpt-4.1\","
                + "\"reviewEligible\":true,"
                + "\"requiredTags\":[\"java\",\"review\"]"
                + "}").getBytes(StandardCharsets.UTF_8));

        Path squadJson = tempDir.resolve("squad.json");
        Files.write(squadJson, ("{"
                + "\"schema\":\"squad-package/v1\","
                + "\"name\":\"core-squad\","
                + "\"leaderAgentId\":\"lead-1\","
                + "\"memberAgentIds\":[\"coder-1\",\"reviewer-1\"],"
                + "\"requiredTags\":[\"java\"]"
                + "}").getBytes(StandardCharsets.UTF_8));

        Map<String, String> env = new LinkedHashMap<String, String>();
        env.put("AI4J_HARNESS_CENTER_URL", baseUrl);
        env.put("AI4J_HARNESS_TENANT_ID", "tenant-a");
        env.put("AI4J_HARNESS_TOKEN", "tok-test-123");
        HarnessCommand cmd = new HarnessCommand(env, tempDir);

        // Local validation succeeds offline without network call
        RecordingTerminal localTerm = new RecordingTerminal();
        Assert.assertEquals(0, cmd.run(Arrays.asList("agent", "validate", "--source", pkgDir.toString(), "--local", "--json"), localTerm));
        Assert.assertTrue(localTerm.stdout.toString().contains("\"valid\":true"));
        Assert.assertEquals(0, requests.size());

        // Remote agent validate, install, list, inspect
        RecordingTerminal t1 = new RecordingTerminal();
        Assert.assertEquals(0, cmd.run(Arrays.asList("agent", "validate", "--source", pkgDir.toString()), t1));
        Assert.assertTrue(t1.stdout.toString().contains("VALID agent package"));

        RecordingTerminal t2 = new RecordingTerminal();
        Assert.assertEquals(0, cmd.run(Arrays.asList("agent", "install", "--source", agentJson.toString(), "--idempotency-key", "idem-agent-1"), t2));
        Assert.assertTrue(t2.stdout.toString().contains("Installed agent identity package"));

        RecordingTerminal t3 = new RecordingTerminal();
        Assert.assertEquals(0, cmd.run(Arrays.asList("agent", "list", "--scope", "repo/a"), t3));
        Assert.assertTrue(t3.stdout.toString().contains("reviewer-1"));

        RecordingTerminal t4 = new RecordingTerminal();
        Assert.assertEquals(0, cmd.run(Arrays.asList("agent", "inspect", "reviewer-1"), t4));
        Assert.assertTrue(t4.stdout.toString().contains("activeVersion: 2"));

        // Remote squad validate, install, list, inspect
        RecordingTerminal t5 = new RecordingTerminal();
        Assert.assertEquals(0, cmd.run(Arrays.asList("squad", "validate", "--source", squadJson.toString()), t5));
        Assert.assertEquals(0, cmd.run(Arrays.asList("squad", "install", "--source", squadJson.toString(), "--idempotency-key", "idem-squad-1"), t5));
        Assert.assertEquals(0, cmd.run(Arrays.asList("squad", "list"), t5));
        Assert.assertEquals(0, cmd.run(Arrays.asList("squad", "inspect", "core-squad"), t5));

        Assert.assertEquals(8, requests.size());
        CapturedRequest installReq = requests.get(1);
        Assert.assertEquals("POST", installReq.method);
        Assert.assertEquals("/api/harness/packages/agents/install", installReq.path);
        Assert.assertEquals("Bearer tok-test-123", installReq.authorization);
        Assert.assertEquals("tenant-a", installReq.tenantId);
        Assert.assertEquals("idem-agent-1", installReq.idempotencyKey);

        CapturedRequest listReq = requests.get(2);
        Assert.assertEquals("scope=repo%2Fa", listReq.query);

        CapturedRequest squadInstallReq = requests.get(5);
        Assert.assertEquals("/api/harness/packages/squads/install", squadInstallReq.path);
        Assert.assertEquals("idem-squad-1", squadInstallReq.idempotencyKey);
    }

    @Test
    public void testDispatchReviewAndRecoverViaHubCommand() throws Exception {
        Map<String, String> env = new LinkedHashMap<String, String>();
        env.put("AI4J_HARNESS_HUB_URL", baseUrl);
        env.put("AI4J_HARNESS_TENANT_ID", "tenant-a");
        env.put("AI4J_HARNESS_TOKEN", "tok-hub-999");
        HarnessHubCommand hubCmd = new HarnessHubCommand(env, tempDir);

        RecordingTerminal term = new RecordingTerminal();
        Assert.assertEquals(0, hubCmd.run(Arrays.asList(
                "dispatch", "--task", "task_1", "--agent", "coder-1", "--tags", "java,gpu",
                "--candidates-only", "--json"), term));
        Assert.assertTrue(term.stdout.toString().contains("\"eligibleCount\":1"));

        RecordingTerminal term2 = new RecordingTerminal();
        Assert.assertEquals(0, hubCmd.run(Arrays.asList(
                "dispatch", "--task", "task_1", "--agent", "coder-1", "--tags", "java,gpu",
                "--require-eligible-node", "--priority", "5", "--input", "Implement feature"), term2));
        Assert.assertTrue(term2.stdout.toString().contains("exec_101"));

        RecordingTerminal term3 = new RecordingTerminal();
        Assert.assertEquals(0, hubCmd.run(Arrays.asList(
                "dispatch-review", "task_1", "--submission", "sub_1",
                "--reviewer", "reviewer-1", "--strict-node-isolation"), term3));
        Assert.assertTrue(term3.stdout.toString().contains("exec_rev_1"));

        RecordingTerminal term4 = new RecordingTerminal();
        Assert.assertEquals(0, hubCmd.run(Arrays.asList(
                "recover-dispatch", "exec_9", "--mode", "REQUEUE", "--force", "--reason", "node offline"), term4));
        Assert.assertTrue(term4.stdout.toString().contains("exec_9"));

        RecordingTerminal term5 = new RecordingTerminal();
        Assert.assertEquals(0, hubCmd.run(Arrays.asList(
                "recover-dispatch", "--mode", "MARK_UNKNOWN", "--stale-threshold-ms", "45000", "--limit", "25"), term5));
        Assert.assertTrue(term5.stdout.toString().contains("total=2"));

        Assert.assertEquals(5, requests.size());
        Assert.assertEquals("/api/harness/dispatch/candidates", requests.get(0).path);
        Assert.assertTrue(requests.get(0).query.contains("requiredTags=java%2Cgpu"));

        CapturedRequest dispatchReq = requests.get(1);
        Assert.assertEquals("/api/harness/dispatch", dispatchReq.path);
        Assert.assertNotNull(dispatchReq.idempotencyKey);
        Assert.assertEquals("tenant-a", dispatchReq.tenantId);
        JsonNode dispatchJson = CliJson.parseObject(dispatchReq.body);
        Assert.assertEquals("task_1", CliJson.getString(dispatchJson, "taskId"));
        Assert.assertEquals("coder-1", CliJson.getString(dispatchJson, "agentId"));
        Assert.assertTrue(CliJson.getBooleanValue(dispatchJson, "requireEligibleNode"));

        CapturedRequest reviewReq = requests.get(2);
        Assert.assertEquals("/api/harness/tasks/task_1/dispatch-review", reviewReq.path);
        Assert.assertNotNull(reviewReq.idempotencyKey);
        JsonNode reviewJson = CliJson.parseObject(reviewReq.body);
        Assert.assertEquals("sub_1", CliJson.getString(reviewJson, "submissionId"));
        Assert.assertTrue(CliJson.getBooleanValue(reviewJson, "strictNodeIsolation"));

        CapturedRequest singleRecover = requests.get(3);
        Assert.assertEquals("/api/harness/executions/exec_9/recover", singleRecover.path);
        JsonNode singleRecoverJson = CliJson.parseObject(singleRecover.body);
        Assert.assertEquals("REQUEUE", CliJson.getString(singleRecoverJson, "mode"));
        Assert.assertTrue(CliJson.getBooleanValue(singleRecoverJson, "force"));

        CapturedRequest bulkRecover = requests.get(4);
        Assert.assertEquals("/api/harness/dispatch/recover", bulkRecover.path);
        JsonNode bulkRecoverJson = CliJson.parseObject(bulkRecover.body);
        Assert.assertEquals("MARK_UNKNOWN", CliJson.getString(bulkRecoverJson, "mode"));
        Assert.assertEquals(25, CliJson.getIntValue(bulkRecoverJson, "limit"));
    }

    @Test
    public void testSquadLocalValidationSupportsStringAndObjectReviewPolicyAndRejectsInvalidManifests() throws Exception {
        Map<String, String> env = new LinkedHashMap<String, String>();
        env.put("AI4J_HARNESS_CENTER_URL", baseUrl);
        env.put("AI4J_HARNESS_TENANT_ID", "tenant-a");
        env.put("AI4J_HARNESS_TOKEN", "tok-test-123");
        HarnessCommand cmd = new HarnessCommand(env, tempDir);

        // 1. Valid squad.json with string reviewPolicy & omitted defaultLeaderTurnBudget passes offline
        Path validStringPolicy = tempDir.resolve("squad-valid-str.json");
        Files.write(validStringPolicy, ("{"
                + "\"schema\":\"squad-package/v1\","
                + "\"name\":\"core-squad\","
                + "\"leaderAgentId\":\"lead-1\","
                + "\"memberAgentIds\":[\"coder-1\",\"reviewer-1\"],"
                + "\"requiredTags\":[\"java\",\"review\"],"
                + "\"reviewPolicy\":\"independent-review\""
                + "}").getBytes(StandardCharsets.UTF_8));
        RecordingTerminal tValidStr = new RecordingTerminal();
        Assert.assertEquals(0, cmd.run(Arrays.asList(
                "squad", "validate", "--source", validStringPolicy.toString(), "--local", "--json"), tValidStr));
        JsonNode validStrJson = CliJson.parseObject(tValidStr.stdout.toString());
        Assert.assertTrue(CliJson.getBooleanValue(validStrJson, "valid"));
        Assert.assertEquals("core-squad", CliJson.getString(validStrJson, "name"));
        Assert.assertNotNull(CliJson.getString(validStrJson, "digest"));
        Assert.assertTrue(validStrJson.get("warnings").toString().contains("offline --local"));
        Assert.assertEquals(0, requests.size());

        // 2. Valid squad.json with JSON-object reviewPolicy & id alias passes offline
        Path validObjectPolicy = tempDir.resolve("squad-valid-obj.json");
        Files.write(validObjectPolicy, ("{"
                + "\"schema\":\"squad-package/v1\","
                + "\"id\":\"obj-policy-squad\","
                + "\"leaderAgentId\":\"lead-1\","
                + "\"memberAgentIds\":[\"reviewer-1\"],"
                + "\"defaultLeaderTurnBudget\":6,"
                + "\"reviewPolicy\":{\"strictNodeIsolation\":true,\"minApprovals\":1}"
                + "}").getBytes(StandardCharsets.UTF_8));
        RecordingTerminal tValidObj = new RecordingTerminal();
        Assert.assertEquals(0, cmd.run(Arrays.asList(
                "squad", "validate", "--source", validObjectPolicy.toString(), "--local", "--json"), tValidObj));
        JsonNode validObjJson = CliJson.parseObject(tValidObj.stdout.toString());
        Assert.assertTrue(CliJson.getBooleanValue(validObjJson, "valid"));
        Assert.assertEquals("obj-policy-squad", CliJson.getString(validObjJson, "name"));
        Assert.assertEquals(0, requests.size());

        // 3. Invalid schema rejected locally
        Path badSchema = tempDir.resolve("squad-bad-schema.json");
        Files.write(badSchema, ("{"
                + "\"schema\":\"squad-package/v99\","
                + "\"name\":\"bad-schema-squad\","
                + "\"leaderAgentId\":\"lead-1\""
                + "}").getBytes(StandardCharsets.UTF_8));
        RecordingTerminal tBadSchema = new RecordingTerminal();
        Assert.assertEquals(1, cmd.run(Arrays.asList(
                "squad", "validate", "--source", badSchema.toString(), "--local", "--json"), tBadSchema));
        Assert.assertFalse(CliJson.getBooleanValue(CliJson.parseObject(tBadSchema.stdout.toString()), "valid"));

        // 4. Blank leaderAgentId rejected locally
        Path blankLeader = tempDir.resolve("squad-blank-leader.json");
        Files.write(blankLeader, ("{"
                + "\"schema\":\"squad-package/v1\","
                + "\"name\":\"blank-leader-squad\","
                + "\"leaderAgentId\":\"   \""
                + "}").getBytes(StandardCharsets.UTF_8));
        RecordingTerminal tBlankLeader = new RecordingTerminal();
        Assert.assertEquals(1, cmd.run(Arrays.asList(
                "squad", "validate", "--source", blankLeader.toString(), "--local", "--json"), tBlankLeader));
        JsonNode blankLeaderJson = CliJson.parseObject(tBlankLeader.stdout.toString());
        Assert.assertFalse(CliJson.getBooleanValue(blankLeaderJson, "valid"));
        Assert.assertTrue(blankLeaderJson.get("errors").toString().contains("leaderAgentId is required"));

        // 5. Out-of-range defaultLeaderTurnBudget rejected locally
        Path badBudget = tempDir.resolve("squad-bad-budget.json");
        Files.write(badBudget, ("{"
                + "\"schema\":\"squad-package/v1\","
                + "\"name\":\"bad-budget-squad\","
                + "\"leaderAgentId\":\"lead-1\","
                + "\"defaultLeaderTurnBudget\":0"
                + "}").getBytes(StandardCharsets.UTF_8));
        RecordingTerminal tBadBudget = new RecordingTerminal();
        Assert.assertEquals(1, cmd.run(Arrays.asList(
                "squad", "validate", "--source", badBudget.toString(), "--local", "--json"), tBadBudget));
        Assert.assertFalse(CliJson.getBooleanValue(CliJson.parseObject(tBadBudget.stdout.toString()), "valid"));

        // 6. Embedded secret in object-form reviewPolicy rejected locally as Zero-Credential violation
        Path secretPolicy = tempDir.resolve("squad-secret-policy.json");
        Files.write(secretPolicy, ("{"
                + "\"schema\":\"squad-package/v1\","
                + "\"name\":\"secret-squad\","
                + "\"leaderAgentId\":\"lead-1\","
                + "\"reviewPolicy\":{\"apiKey\":\"plain-secret-value\"}"
                + "}").getBytes(StandardCharsets.UTF_8));
        RecordingTerminal tSecret = new RecordingTerminal();
        Assert.assertEquals(1, cmd.run(Arrays.asList(
                "squad", "validate", "--source", secretPolicy.toString(), "--local", "--json"), tSecret));
        JsonNode secretJson = CliJson.parseObject(tSecret.stdout.toString());
        Assert.assertFalse(CliJson.getBooleanValue(secretJson, "valid"));
        Assert.assertTrue(CliJson.getBooleanValue(secretJson, "zeroCredentialViolation"));
        Assert.assertEquals(0, requests.size());

        // 7. Remote validation without --local still delegates to Hub POST /packages/squads/validate
        RecordingTerminal tRemote = new RecordingTerminal();
        Assert.assertEquals(0, cmd.run(Arrays.asList(
                "squad", "validate", "--source", validObjectPolicy.toString()), tRemote));
        Assert.assertEquals(1, requests.size());
        Assert.assertEquals("/api/harness/packages/squads/validate", requests.get(0).path);
    }

    private static String readStream(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void writeJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void deleteTree(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        if (Files.isDirectory(dir)) {
            for (Path child : Files.list(dir).toArray(Path[]::new)) {
                deleteTree(child);
            }
        }
        Files.deleteIfExists(dir);
    }

    private static final class CapturedRequest {
        final String method;
        final String path;
        final String query;
        final String authorization;
        final String tenantId;
        final String idempotencyKey;
        final String body;

        CapturedRequest(String method, String path, String query, String authorization,
                        String tenantId, String idempotencyKey, String body) {
            this.method = method;
            this.path = path;
            this.query = query;
            this.authorization = authorization;
            this.tenantId = tenantId;
            this.idempotencyKey = idempotencyKey;
            this.body = body;
        }
    }

    private static final class RecordingTerminal implements TerminalIO {
        final StringBuilder stdout = new StringBuilder();
        final StringBuilder stderr = new StringBuilder();

        @Override
        public String readLine(String prompt) {
            return null;
        }

        @Override
        public void print(String message) {
            stdout.append(message);
        }

        @Override
        public void println(String message) {
            stdout.append(message).append('\n');
        }

        @Override
        public void errorln(String message) {
            stderr.append(message).append('\n');
        }
    }
}
