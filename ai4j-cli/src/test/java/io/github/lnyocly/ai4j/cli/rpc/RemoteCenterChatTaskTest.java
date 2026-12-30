package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessToolNames;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.*;

public class RemoteCenterChatTaskTest {
    @Rule public final TemporaryFolder folders = new TemporaryFolder();

    private static AgentToolCall call(String name, String arguments) {
        return AgentToolCall.builder().callId("chat-call").type("function").name(name).arguments(arguments).build();
    }

    private static final AgentToolCall CREATE = call(HarnessToolNames.TASK_MANAGE,
            "{\"operation\":\"create\",\"title\":\"private-local-title\",\"goal\":\"local goal\"}");

    @Test
    public void projectBindingRejectsManagementBeforeCreatingAnExecutionAndUnbindRestoresLocalChat() throws Exception {
        Path ws = folders.newFolder("project").toPath();
        ProjectIsolationPolicyStore policy = new ProjectIsolationPolicyStore(ws);
        try (HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "chat", () -> "agent", null)) {
            policy.setRemoteCenterBinding(new ProjectIsolationPolicyStore.RemoteCenterBindingRef(
                    "center", "tenant", "project", "https://private-host.invalid", "REMOTE_CENTER_REQUIRED"));
            for (String name : HarnessToolNames.all()) {
                AgentToolCall request = HarnessToolNames.TASK_MANAGE.equals(name) ? CREATE : call(name, "{}");
                IllegalStateException error = assertThrows(IllegalStateException.class, () -> cp.getToolExecutor().execute(request));
                assertTrue(error.getMessage().contains("REMOTE_CENTER_REQUIRED"));
                assertTrue(error.getMessage().contains("Studio"));
                assertTrue(error.getMessage().contains("工作看板"));
                assertTrue(error.getMessage().contains("新建"));
                assertFalse(error.getMessage().contains("private-host"));
            }
            assertFalse(cp.ensureBaselineInitialized());
            assertTrue(cp.getGateway().getState().getExecutions().isEmpty());
            assertTrue(cp.getGateway().listTasks(cp.getScopeKey()).isEmpty());
            policy.setRemoteCenterBinding(null);
            String output = cp.getToolExecutor().execute(CREATE);
            assertTrue(CliJson.parseObject(output).hasNonNull("taskId"));
            assertEquals(1, cp.getGateway().listTasks(cp.getScopeKey()).size());
        }
    }

    @Test
    public void registryOnlyBindingHidesExistingTasksEvenWhenCenterIsOffline() throws Exception {
        Path ws = folders.newFolder("bound").toPath();
        CenterBindingRegistryStore registry = new CenterBindingRegistryStore(folders.newFolder("daemon").toPath());
        try (HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "chat", () -> "agent", null)) {
            cp.setCenterBindings(registry);
            String taskId = CliJson.parseObject(cp.getToolExecutor().execute(CREATE)).path("taskId").asText();
            registry.bindProject("center", null, "tenant", "project", ws.toString(), null,
                    CenterBindingRegistryStore.RESOLUTION_MIGRATE_PLANNED, null, null, null);
            assertNull(new ProjectIsolationPolicyStore(ws).getRemoteCenterBinding());
            registry.setCenterReachable("center", false, "private connection error");
            assertFalse(cp.isProgressiveHarnessExpanded());
            assertNull(cp.getActiveTaskId());
            String context = cp.buildCompactContextWarmup(Collections.emptyList());
            assertTrue(context.contains("REMOTE_CENTER_REQUIRED"));
            assertFalse(context.contains("private-local-title"));
            assertFalse(context.contains("private connection error"));
            assertEquals(Collections.emptyList(), cp.overview("owner").get("tasks"));
            assertThrows(IllegalStateException.class, () -> cp.getToolExecutor().execute(call(HarnessToolNames.TASK_MANAGE,
                    "{\"operation\":\"list\",\"scopeKey\":\"local::override\"}")));
            assertThrows(IllegalStateException.class, () -> cp.getToolExecutor().execute(CREATE));
            assertThrows(IllegalStateException.class, () -> cp.matchTasks(CliJson.newObject()));
            assertThrows(IllegalStateException.class, () -> cp.readTaskDocs(taskId));
            assertThrows(IllegalStateException.class, () -> cp.createTask(CliJson.newObject().put("title", "forbidden")));
            assertEquals(1, cp.getGateway().listTasks(cp.getScopeKey()).size());
        }
    }

    @Test
    public void signedInRemoteSessionRoutesChatTaskCreateListSplitAndClearsOnLogout() throws Exception {
        final List<String> seenRequests = new CopyOnWriteArrayList<String>();
        final List<JsonNode> createdBodies = new CopyOnWriteArrayList<JsonNode>();
        final String expectedToken = "secret-hub-session-token";
        HttpServer hub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        hub.createContext("/api/harness", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                String path = ex.getRequestURI().getPath();
                String method = ex.getRequestMethod();
                seenRequests.add(method + " " + path);
                String auth = ex.getRequestHeaders().getFirst("Authorization");
                String tenant = ex.getRequestHeaders().getFirst("X-Ai4j-Tenant-Id");
                if (!("Bearer " + expectedToken).equals(auth) || !"tenant-a".equals(tenant)) {
                    respond(ex, 401, "{\"code\":\"UNAUTHORIZED\"}");
                    return;
                }
                if ("POST".equals(method) && "/api/harness/tasks".equals(path)) {
                    String idem = ex.getRequestHeaders().getFirst("Idempotency-Key");
                    assertNotNull("Idempotency-Key must be sent", idem);
                    JsonNode body = CliJson.parseObject(readAll(ex.getRequestBody()));
                    createdBodies.add(body);
                    int idx = createdBodies.size();
                    String id = "task_hub_" + idx;
                    String resp = "{\"task\":{\"taskId\":\"" + id + "\",\"scopeKey\":\"" + body.path("scopeKey").asText()
                            + "\",\"title\":\"" + body.path("title").asText() + "\",\"status\":\"PLANNED\"}}";
                    respond(ex, 200, resp);
                    return;
                }
                if ("GET".equals(method) && "/api/harness/tasks".equals(path)) {
                    respond(ex, 200, "{\"items\":[{\"taskId\":\"task_hub_1\",\"scopeKey\":\"proj-a\",\"title\":\"Remote Title\",\"status\":\"PLANNED\"}],\"hasMore\":false}");
                    return;
                }
                if ("POST".equals(method) && "/api/harness/relations".equals(path)) {
                    respond(ex, 200, "{\"ok\":true,\"type\":\"DEPENDS_ON\"}");
                    return;
                }
                if ("GET".equals(method) && "/api/harness/packages/agents".equals(path)) {
                    respond(ex, 200, "{\"packages\":[{\"name\":\"acp-coder\",\"role\":\"worker\"}]}");
                    return;
                }
                if ("POST".equals(method) && "/api/harness/packages/agents/install".equals(path)) {
                    JsonNode body = CliJson.parseObject(readAll(ex.getRequestBody()));
                    respond(ex, 200, "{\"package\":{\"name\":\"" + body.path("name").asText() + "\",\"version\":1}}");
                    return;
                }
                if ("GET".equals(method) && "/api/harness/nodes".equals(path)) {
                    respond(ex, 200, "{\"nodes\":[{\"nodeId\":\"edge-desktop-06\",\"status\":\"ACTIVE\",\"lastHeartbeatEpochMs\":1000},{\"nodeId\":\"edge-desktop-08\",\"status\":\"ACTIVE\",\"lastHeartbeatEpochMs\":999999999}]}");
                    return;
                }
                if ("POST".equals(method) && "/api/harness/dispatch".equals(path)) {
                    JsonNode body = CliJson.parseObject(readAll(ex.getRequestBody()));
                    respond(ex, 200, "{\"dispatch\":{\"targetNodeId\":\"" + body.path("targetNodeId").asText() + "\"}}");
                    return;
                }
                if ("POST".equals(method) && "/api/harness/executions/exe_stale_1/recover".equals(path)) {
                    JsonNode body = CliJson.parseObject(readAll(ex.getRequestBody()));
                    respond(ex, 200, "{\"recovery\":{\"requeued\":true,\"mode\":\"" + body.path("mode").asText() + "\",\"targetNodeId\":\"" + body.path("targetNodeId").asText() + "\"}}");
                    return;
                }
                if ("POST".equals(method) && "/api/harness/dispatch/recover".equals(path)) {
                    respond(ex, 200, "{\"recoveredCount\":1}");
                    return;
                }
                if ("GET".equals(method) && "/api/harness/packages/squads".equals(path)) {
                    respond(ex, 200, "{\"packages\":[]}");
                    return;
                }
                if ("GET".equals(method) && "/api/harness/executions".equals(path)) {
                    respond(ex, 200, "{\"items\":[{\"executionId\":\"exe_hub_1\",\"taskId\":\"task_hub_1\",\"status\":\"SUCCEEDED\"}]}");
                    return;
                }
                if ("POST".equals(method) && "/api/harness/tasks/task_hub_1/complete".equals(path)) {
                    respond(ex, 200, "{\"task\":{\"taskId\":\"task_hub_1\",\"scopeKey\":\"proj-a\",\"status\":\"DONE\"}}");
                    return;
                }
                if ("POST".equals(method) && "/api/harness/submissions/sub_1/consents".equals(path)) {
                    respond(ex, 200, "{\"ok\":true,\"decision\":\"APPROVED\"}");
                    return;
                }
                if ("POST".equals(method) && "/api/harness/submissions/sub_1/reviews".equals(path)) {
                    respond(ex, 200, "{\"ok\":true,\"verdict\":\"APPROVED\"}");
                    return;
                }
                respond(ex, 200, "{\"items\":[]}");
            }
        });
        hub.start();
        String hubUrl = "http://127.0.0.1:" + hub.getAddress().getPort();
        Path ws = folders.newFolder("remote-chat").toPath();
        CenterBindingRegistryStore registry = new CenterBindingRegistryStore(folders.newFolder("daemon-state").toPath());
        HarnessCenterBindingRoutes routes = new HarnessCenterBindingRoutes(registry);
        try (HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "chat", () -> "agent", null)) {
            cp.setCenterBindings(registry);
            cp.setRemoteCenterSessions(routes.remoteSessionStore());
            registry.bindProject("center-1", hubUrl, "tenant-a", "proj-a", ws.toString(), null,
                    CenterBindingRegistryStore.RESOLUTION_MIGRATE_PLANNED, null, null, null);

            // Without session, chat create still fails closed and progressive harness tools stay collapsed
            assertFalse(cp.isProgressiveHarnessExpanded());
            assertThrows(IllegalStateException.class, () -> cp.getToolExecutor().execute(CREATE));

            // Push in-memory session via /harness/center/session
            ObjectNode sessionBody = CliJson.newObject()
                    .put("centerId", "center-1")
                    .put("baseUrl", hubUrl)
                    .put("basePath", "/api/harness")
                    .put("tenantId", "tenant-a")
                    .put("accessToken", expectedToken)
                    .put("principalId", "user-1");
            HarnessCenterBindingRoutes.Response setResp = routes.handleHttp("POST", "/harness/center/session", null, sessionBody, ws);
            assertEquals(200, setResp.status);
            assertFalse("Token must never be echoed", CliJson.toJson(setResp.payload).contains(expectedToken));

            HarnessCenterBindingRoutes.Response statusResp = routes.handleHttp("GET", "/harness/center/session", null, null, ws);
            assertEquals(200, statusResp.status);
            assertFalse("Token must never appear in GET status", CliJson.toJson(statusResp.payload).contains(expectedToken));
            assertTrue("Signed-in remote session must expose dispatch/management tools", cp.isProgressiveHarnessExpanded());
            String signedInWarmup = cp.buildCompactContextWarmup(Collections.emptyList());
            assertTrue(signedInWarmup.contains("harness_dispatch_worker"));
            assertTrue(signedInWarmup.contains("harness_dispatch_reviewer"));
            assertTrue(signedInWarmup.contains("recover_stale"));

            // Chat create with bogus local scopeKey is pinned to bound projectId "proj-a"
            String out = cp.getToolExecutor().execute(call(HarnessToolNames.TASK_MANAGE,
                    "{\"operation\":\"create\",\"scopeKey\":\"G:/local/wrong\",\"title\":\"Remote Title\",\"goal\":\"Remote Goal\"}"));
            JsonNode created = CliJson.parseObject(out);
            assertEquals("task_hub_1", created.path("taskId").asText());
            assertEquals("proj-a", created.path("scopeKey").asText());
            assertEquals("proj-a", createdBodies.get(0).path("scopeKey").asText());
            assertTrue("Must not create any local tasks", cp.getGateway().listTasks(cp.getScopeKey()).isEmpty());
            assertTrue("Must not create any local executions", cp.getGateway().getState().getExecutions().isEmpty());

            // Chat list & get route to remote Hub (get includes matching executions)
            String listOut = cp.getToolExecutor().execute(call(HarnessToolNames.TASK_MANAGE, "{\"operation\":\"list\"}"));
            assertTrue(listOut.contains("task_hub_1"));
            String getOut = cp.getToolExecutor().execute(call(HarnessToolNames.TASK_MANAGE,
                    "{\"operation\":\"get\",\"taskId\":\"task_hub_1\"}"));
            assertEquals("task_hub_1", CliJson.parseObject(getOut).path("taskId").asText());
            assertTrue("task get must include matching executions", getOut.contains("exe_hub_1"));

            // Chat tools must never bypass human/owner review, consent, or completion gates
            for (AgentToolCall blocked : new AgentToolCall[] {
                    call(HarnessToolNames.TASK_MANAGE, "{\"operation\":\"complete\",\"taskId\":\"task_hub_1\",\"summary\":\"done\"}"),
                    call(HarnessToolNames.SUBMISSION_REQUEST, "{\"operation\":\"consent\",\"submissionId\":\"sub_1\",\"decision\":\"APPROVED\"}"),
                    call(HarnessToolNames.SUBMISSION_REQUEST, "{\"operation\":\"review\",\"submissionId\":\"sub_1\",\"verdict\":\"APPROVED\"}")
            }) {
                try {
                    cp.getToolExecutor().execute(blocked);
                    fail("Expected REMOTE_OWNER_GATE_REQUIRED for " + blocked.getName() + " " + blocked.getArguments());
                } catch (IllegalStateException ex) {
                    assertTrue("Expected REMOTE_OWNER_GATE_REQUIRED, got: " + ex.getMessage(),
                            ex.getMessage() != null && ex.getMessage().contains("REMOTE_OWNER_GATE_REQUIRED"));
                }
            }

            // Chat split creates child tasks under parentTaskId in remote Hub
            String splitOut = cp.getToolExecutor().execute(call(HarnessToolNames.TASK_MANAGE,
                    "{\"operation\":\"split\",\"taskId\":\"task_hub_1\",\"children\":[{\"title\":\"Sub A\",\"goal\":\"G1\"}]}"));
            assertTrue(splitOut.contains("task_hub_2"));
            assertEquals("task_hub_1", createdBodies.get(1).path("parentTaskId").asText());
            assertEquals("proj-a", createdBodies.get(1).path("scopeKey").asText());

            // Chat context_get includes installed Hub agentPackages and executions
            String ctxOut = cp.getToolExecutor().execute(call(HarnessToolNames.CONTEXT_GET, "{}"));
            assertTrue("context_get must surface Hub agentPackages", ctxOut.contains("acp-coder"));
            assertTrue("context_get must surface Hub executions", ctxOut.contains("exe_hub_1"));

            // Dispatch without targetNodeId automatically picks the freshest-heartbeat online node over stale ACTIVE nodes
            java.util.Map<String, Object> dispResp = cp.executeRemoteDispatch("worker", CliJson.parseObject(
                    "{\"taskId\":\"task_hub_1\",\"instructions\":\"run\"}"));
            assertTrue("Dispatch must pick freshest node edge-desktop-08, got: " + dispResp,
                    CliJson.toJson(dispResp).contains("edge-desktop-08"));

            // Remote execution recovery routes to /executions/{id}/recover and /dispatch/recover
            String recOut = cp.getToolExecutor().execute(call(HarnessToolNames.TASK_MANAGE,
                    "{\"operation\":\"recover_execution\",\"executionId\":\"exe_stale_1\",\"mode\":\"REQUEUE\"}"));
            assertTrue(recOut.contains("edge-desktop-08"));
            String staleOut = cp.getToolExecutor().execute(call(HarnessToolNames.TASK_MANAGE,
                    "{\"operation\":\"recover_stale\",\"mode\":\"REQUEUE\"}"));
            assertTrue(staleOut.contains("recoveredCount"));

            // Async JSON-RPC write + stderr drain completes cleanly for large (>32KB) payloads without pipe deadlock
            StringBuilder bigPrompt = new StringBuilder();
            for (int i = 0; i < 4000; i++) bigPrompt.append("abcdefghij");
            java.io.StringWriter sw = new java.io.StringWriter();
            java.util.concurrent.atomic.AtomicReference<IOException> wErr = new java.util.concurrent.atomic.AtomicReference<IOException>();
            Thread writer = AcpProcessIoSupport.sendJsonRpcAsync(new java.io.BufferedWriter(sw), 9, "session/prompt",
                    Collections.<String, Object>singletonMap("text", bigPrompt.toString()), wErr);
            writer.join(5000L);
            assertFalse(writer.isAlive());
            assertNull(wErr.get());
            assertTrue(sw.toString().contains("\"method\":\"session/prompt\""));
            java.util.concurrent.CountDownLatch drained = new java.util.concurrent.CountDownLatch(1);
            InputStream stderr = new java.io.ByteArrayInputStream("line1\nline2\n".getBytes(StandardCharsets.UTF_8)) {
                @Override public void close() throws IOException {
                    super.close();
                    drained.countDown();
                }
            };
            StringBuilder errTail = AcpProcessIoSupport.startProcessStderrDrain(stderr, "test-stderr");
            assertTrue("stderr drain did not finish", drained.await(5, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(AcpProcessIoSupport.readStderrTail(errTail).contains("line2"));

            // Chat agent package install routes to Hub /packages/agents/install
            java.util.Map<String, Object> pkgResp = cp.executeRemoteDispatch("package", CliJson.parseObject(
                    "{\"operation\":\"install\",\"name\":\"kimi-coder\",\"role\":\"worker\",\"runtimeType\":\"acp\",\"acpCommand\":\"kimi\",\"acpArgs\":[\"acp\"]}"));
            assertTrue(CliJson.toJson(pkgResp).contains("kimi-coder"));

            // HTTP/2 stream resets, first-token timeouts, and ACP fetch/connection errors must be classified as retryable/transient
            assertTrue(RpcAgentFactory.isRetryableModelFailure(new RuntimeException("stream was reset: CANCEL")));
            assertTrue(RpcAgentFactory.isRetryableModelFailure(new RuntimeException("HTTP/2 GOAWAY")));
            assertTrue(RpcAgentFactory.isRetryableModelFailure(new RuntimeException("Timed out waiting for first model stream event after 120000 ms")));
            assertEquals(RuntimePoolRouter.FailureKind.TRANSIENT_FAILURE,
                    RuntimePoolFailureClassifier.classify(new RuntimeException("ACP RPC error: fetch failed (provider.connection_error)")));
            assertEquals(RuntimePoolRouter.FailureKind.TRANSIENT_FAILURE,
                    RuntimePoolFailureClassifier.classify(new RuntimeException("stream was reset: CANCEL")));

            // FleetEdgeLinkStore persists metadata without plaintext token and restores encrypted token via RuntimeSecretVault
            Path linkDir = folders.newFolder("edge-links").toPath();
            FleetEdgeLinkStore linkStore = new FleetEdgeLinkStore(linkDir);
            String edgeSecret = "edge-credential-secret-xyz";
            linkStore.save(new FleetEdgeMultiCenterManager.AttachOptions()
                    .centerId("center-1")
                    .centerUrl(hubUrl)
                    .basePath("/api/harness")
                    .tenantId("tenant-a")
                    .centerToken(edgeSecret)
                    .nodeId("edge-desktop-08")
                    .displayName("edge-desktop-08")
                    .tags(Collections.singletonList("acp")));
            String rawLinksFile = new String(java.nio.file.Files.readAllBytes(linkStore.getLinksFile()), StandardCharsets.UTF_8);
            assertFalse("Edge link metadata must never store plaintext token", rawLinksFile.contains(edgeSecret));
            assertTrue(rawLinksFile.contains("edge-desktop-08"));
            List<FleetEdgeMultiCenterManager.AttachOptions> loadedLinks = linkStore.loadAll();
            assertEquals(1, loadedLinks.size());
            assertEquals("edge-desktop-08", loadedLinks.get(0).nodeId);
            assertEquals(edgeSecret, loadedLinks.get(0).centerToken);
            linkStore.remove("center-1");
            assertTrue(linkStore.loadAll().isEmpty());

            // Clearing session immediately restores fail-closed rejection and hides expanded tools
            routes.handleHttp("POST", "/harness/center/session", null, CliJson.newObject().put("centerId", "center-1"), ws);
            assertFalse(cp.isProgressiveHarnessExpanded());
            assertThrows(IllegalStateException.class, () -> cp.getToolExecutor().execute(CREATE));
            assertTrue(cp.getGateway().listTasks(cp.getScopeKey()).isEmpty());
            assertFalse(seenRequests.isEmpty());
        } finally {
            hub.stop(0);
        }
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void respond(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
