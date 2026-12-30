package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.*;

public class RemoteKnowledgeClosureTest {
    @Rule public final TemporaryFolder folders = new TemporaryFolder();

    private static AgentToolCall call(String name, String arguments) {
        return AgentToolCall.builder().callId("chat-call").type("function").name(name).arguments(arguments).build();
    }

    private static void bind(Path ws, String url) {
        new ProjectIsolationPolicyStore(ws).setRemoteCenterBinding(
                new ProjectIsolationPolicyStore.RemoteCenterBindingRef("hub", "team", "project", url, "REMOTE_CENTER_REQUIRED"));
    }

    private HarnessCenterBindingRoutes attachSessions(HarnessControlPlaneService cp) throws IOException {
        CenterBindingRegistryStore registry = new CenterBindingRegistryStore(folders.newFolder().toPath());
        HarnessCenterBindingRoutes routes = new HarnessCenterBindingRoutes(registry);
        cp.setRemoteCenterSessions(routes.remoteSessionStore());
        return routes;
    }

    private static void signIn(HarnessCenterBindingRoutes routes, Path ws, String url) {
        ObjectNode session = CliJson.newObject().put("centerId", "hub").put("baseUrl", url)
                .put("basePath", "/api/harness").put("tenantId", "team")
                .put("accessToken", UUID.randomUUID().toString()).put("principalId", "member");
        assertEquals(200, routes.handleHttp("POST", "/harness/center/session", null, session, ws).status);
    }

    @Test public void allLocalMutationEntrypointsRejectBoundProjectsBeforeValidationOrMutation() throws Exception {
        Path ws = folders.newFolder().toPath();
        try (HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "chat", () -> "agent", null)) {
            bind(ws, "https://host.invalid");
            String before = CliJson.toJson(cp.getGateway().getState());
            ObjectNode input = CliJson.newObject().put("title", "local").put("operation", "create").put("profile", "strict");
            List<Runnable> writes = java.util.Arrays.asList(
                    () -> cp.createWork(input), () -> cp.createTodo(input), () -> cp.recordFact(input),
                    () -> cp.proposeDecision(input), () -> cp.resolveDecision(input), () -> cp.reckonDecision(input),
                    () -> cp.registerBlueprint(input), () -> cp.createSchedule(input), () -> cp.toggleSchedule(input),
                    () -> cp.handleGoalTool(input), () -> cp.updateCloseoutSettings(input));
            for (Runnable write : writes) {
                IllegalStateException ex = assertThrows(IllegalStateException.class, write::run);
                assertTrue(ex.getMessage().contains("REMOTE_CENTER_REQUIRED"));
            }
            assertEquals(before, CliJson.toJson(cp.getGateway().getState()));
        }
    }

    @Test public void publicChatToolsUseOnlyBoundProjectAndOwnerKeepsDecisionAuthority() throws Exception {
        Path ws = folders.newFolder().toPath();
        HttpServer hub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> requests = new CopyOnWriteArrayList<>();
        List<String> keys = new CopyOnWriteArrayList<>();
        hub.createContext("/api/harness/", ex -> {
            String path = ex.getRequestURI().getPath().substring("/api/harness".length());
            requests.add(ex.getRequestMethod() + " " + path);
            if (!"team".equals(ex.getRequestHeaders().getFirst("X-Ai4j-Tenant-Id"))) {
                respond(ex, 403, "{}");
                return;
            }
            if ("POST".equals(ex.getRequestMethod())) {
                String key = ex.getRequestHeaders().getFirst("Idempotency-Key");
                ObjectNode body = CliJson.parseObject(readAll(ex.getRequestBody()));
                if (key == null || !"project".equals(body.path("scopeKey").asText())
                        || body.has("tenantId") || body.has("projectId") || body.has("operation")) {
                    respond(ex, 400, "{}");
                    return;
                }
                keys.add(key);
                respond(ex, 200, body.toString());
            } else if (!"scope=project".equals(ex.getRequestURI().getQuery())) {
                respond(ex, 400, "{}");
            } else if (path.endsWith("/other")) {
                respond(ex, 200, "{\"fact\":{\"scopeKey\":\"other\"}}");
            } else if (path.endsWith("/id")) {
                respond(ex, 200, "{\"fact\":{\"scopeKey\":\"project\"},\"decision\":{\"scopeKey\":\"project\"}}");
            } else {
                respond(ex, 200, "{\"items\":[]}");
            }
        });
        hub.start();
        String url = "http://127.0.0.1:" + hub.getAddress().getPort();
        try (HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "chat", () -> "agent", null)) {
            bind(ws, url);
            signIn(attachSessions(cp), ws, url);
            assertTrue(CliJson.toJson(cp.getToolRegistry().getTools()).contains("harness_decision_manage"));
            String before = CliJson.toJson(cp.getGateway().getState());
            String[] names = {HarnessToolNames.FACT_RECORD, "harness_decision_manage", HarnessToolNames.EVIDENCE_RECORD};
            String[] routes = {"/facts", "/decisions", "/evidence"};
            for (int i = 0; i < names.length; i++) {
                ObjectNode body = CliJson.newObject().put("operation", i == 1 ? "propose" : "record")
                        .put("scopeKey", "wrong").put("tenantId", "wrong").put("projectId", "wrong")
                        .put("question", "why").put("statement", "observed").put("summary", "tested");
                for (int n = 0; n < 2; n++) {
                    String output = cp.getToolExecutor().execute(call(names[i], body.toString()));
                    assertEquals("project", CliJson.parseObject(output).path("scopeKey").asText());
                    assertEquals("POST " + routes[i], requests.get(requests.size() - 1));
                }
                assertEquals(keys.get(2 * i), keys.get(2 * i + 1));
                cp.getToolExecutor().execute(call(names[i], "{\"operation\":\"list\"}"));
                assertEquals("GET " + routes[i], requests.get(requests.size() - 1));
                if (i < 2) {
                    cp.getToolExecutor().execute(call(names[i], "{\"operation\":\"get\",\"factId\":\"id\",\"decisionId\":\"id\"}"));
                    assertEquals("GET " + routes[i] + "/id", requests.get(requests.size() - 1));
                }
            }
            assertThrows(IllegalStateException.class, () -> cp.getToolExecutor().execute(call(HarnessToolNames.FACT_RECORD,
                    "{\"operation\":\"get\",\"factId\":\"other\"}")));
            int count = requests.size();
            for (String name : new String[]{HarnessToolNames.DECISION_PROPOSE, "harness_decision_manage"}) {
                for (String op : new String[]{"resolve", "approve", "invalidate", "reckon"}) {
                    IllegalStateException ex = assertThrows(IllegalStateException.class,
                            () -> cp.getToolExecutor().execute(call(name, "{\"operation\":\"" + op + "\"}")));
                    assertTrue(ex.getMessage().contains("REMOTE_OWNER_GATE_REQUIRED"));
                }
            }
            assertEquals(count, requests.size());
            assertEquals(before, CliJson.toJson(cp.getGateway().getState()));
        } finally {
            hub.stop(0);
        }
    }

    @Test public void evidenceErrorsNeverReportSuccessOrFallBackToLocal() throws Exception {
        Path ws = folders.newFolder().toPath();
        HttpServer hub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.atomic.AtomicInteger code = new java.util.concurrent.atomic.AtomicInteger();
        hub.createContext("/api/harness/evidence", ex -> respond(ex, code.get(), "{}"));
        hub.start();
        String url = "http://127.0.0.1:" + hub.getAddress().getPort();
        try (HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "chat", () -> "agent", null)) {
            bind(ws, url);
            HarnessCenterBindingRoutes routes = attachSessions(cp);
            for (int status : new int[]{404, 405, 401, 403, 500}) {
                code.set(status);
                signIn(routes, ws, url);
                IllegalStateException ex = assertThrows(IllegalStateException.class, () ->
                        cp.getToolExecutor().execute(call(HarnessToolNames.EVIDENCE_RECORD, "{\"kind\":\"test\"}")));
                assertTrue(ex.getMessage().contains("HTTP " + status));
                assertTrue(ex.getMessage().contains(status == 401 || status == 403 ? "HUB_AUTH_REQUIRED"
                        : status == 500 ? "HUB_REQUEST_FAILED" : "HUB_EVIDENCE_UNAVAILABLE"));
                assertEquals("Session after HTTP " + status, status != 401,
                        routes.remoteSessionStore().listRedactedStatus().containsKey("hub"));
            }
            assertTrue(cp.getGateway().getState().getEvidence().isEmpty());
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
