package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessToolNames;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class RemoteCenterSessionPersistenceTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String SESSION = "/harness/center/session";
    private final String credential = UUID.randomUUID().toString();

    private ObjectNode profile(String url) {
        return CliJson.newObject().put("centerId", "office").put("baseUrl", url)
                .put("basePath", "/api/harness").put("tenantId", "team").put("principalId", "user");
    }

    private HarnessCenterBindingRoutes restart(Path state) {
        return HarnessCenterBindingRoutes.createDefault(state.resolve("daemon.json"), state);
    }

    @Test public void restartCanActuallyReadTasksUntilRevocation() throws Exception {
        Path dir = temp.newFolder().toPath();
        AtomicInteger calls = new AtomicInteger();
        HttpServer hub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        hub.createContext("/api/harness/tasks", exchange -> {
            calls.incrementAndGet();
            boolean authorized = ("Bearer " + credential).equals(exchange.getRequestHeaders().getFirst("Authorization"))
                    && "team".equals(exchange.getRequestHeaders().getFirst("X-Ai4j-Tenant-Id"));
            byte[] response = "{\"items\":[{\"taskId\":\"remote-one\"}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(authorized ? 200 : 401, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        hub.createContext("/api/harness/auth/me", exchange -> {
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
        });
        hub.start();
        try {
            String url = "http://127.0.0.1:" + hub.getAddress().getPort();
            ObjectNode login = profile(url).put("accessToken", credential);
            HarnessCenterBindingRoutes.Response saved = restart(dir).handleHttp("POST", SESSION, null, login, dir);
            assertEquals(200, saved.status);
            assertFalse(CliJson.toJson(saved.payload).contains(credential));
            Path vaultDir = dir.resolve("hub-sessions");
            String index = new String(Files.readAllBytes(vaultDir.resolve("sessions.json")), StandardCharsets.UTF_8);
            assertFalse(index.contains(credential));
            assertFalse(new String(Files.readAllBytes(vaultDir.resolve("runtime-secrets.vault")), StandardCharsets.UTF_8).contains(credential));
            String ref = CliJson.parseObject(index).path("office").path("tokenRef").asText();
            assertTrue(RuntimeSecretVault.isReference(ref));
            HarnessCenterBindingRoutes daemon = restart(dir);
            String status = CliJson.toJson(daemon.handleHttp("GET", SESSION, null, null, dir).payload);
            assertTrue(status.contains("office"));
            assertFalse(status.contains(credential));
            assertFalse(status.contains(ref));
            ObjectNode query = profile(url).put("method", "GET").put("path", "/tasks?scope=project");
            for (String field : new String[]{"centerId", "basePath", "tenantId", "baseUrl"}) {
                assertEquals(401, daemon.handleHttp("POST", SESSION + "/request", null, query.deepCopy().put(field, "other"), dir).status);
            }
            assertEquals(400, daemon.handleHttp("POST", SESSION + "/request", null, query.deepCopy().put("path", "/../outside"), dir).status);
            HarnessCenterBindingRoutes.Response fetched = daemon.handleHttp("POST", SESSION + "/request", null, query, dir);
            assertEquals(200, fetched.payload.get("status"));
            assertTrue(fetched.payload.get("body").toString().contains("remote-one"));
            assertEquals(200, daemon.handleHttp("DELETE", SESSION, null, profile(url), dir).status);
            assertNull(new RuntimeSecretVault(vaultDir).getSecret(ref));
            assertEquals(401, restart(dir).handleHttp("POST", SESSION + "/request", null, query, dir).status);
            assertEquals(1, calls.get());
            daemon.handleHttp("POST", SESSION, null, login, dir);
            assertEquals(401, daemon.handleHttp("POST", SESSION + "/request", null, query.put("path", "/auth/me"), dir).payload.get("status"));
            assertTrue(restart(dir).remoteSessionStore().listRedactedStatus().isEmpty());

            // A restarted bound workspace must fail closed at the tool boundary after session deletion.
            Path workspace = temp.newFolder("bound-workspace").toPath();
            CenterBindingRegistryStore registry = new CenterBindingRegistryStore(temp.newFolder("bindings").toPath());
            registry.bindProject("office", null, "team", "project", workspace.toString(), null,
                    CenterBindingRegistryStore.RESOLUTION_MIGRATE_PLANNED, null, null, null);
            try (HarnessControlPlaneService cp = new HarnessControlPlaneService(workspace, () -> "chat", () -> "agent", null)) {
                cp.setCenterBindings(registry);
                cp.setRemoteCenterSessions(restart(dir).remoteSessionStore());
                IllegalStateException failedClosed = assertThrows(IllegalStateException.class,
                        () -> cp.getToolExecutor().execute(AgentToolCall.builder().callId("negative-control")
                                .type("function").name(HarnessToolNames.TASK_MANAGE)
                                .arguments("{\"operation\":\"list\"}").build()));
                assertTrue(failedClosed.getMessage().contains("REMOTE_CENTER_REQUIRED"));
            }
        } finally {
            hub.stop(0);
        }
    }

    @Test public void replacementExpiryAndClearAreDurableAndScoped() throws Exception {
        Path dir = temp.newFolder().toPath();
        HarnessCenterBindingRoutes daemon = restart(dir);
        ObjectNode login = profile("https://hub.test").put("accessToken", credential);
        daemon.handleHttp("POST", SESSION, null, login, dir);
        RemoteCenterSessionStore.Session old = daemon.remoteSessionStore().resolveForBinding("office", "https://hub.test", "team");
        assertNotNull(old);
        daemon.handleHttp("POST", SESSION, null, login.put("accessToken", UUID.randomUUID().toString()), dir);
        old.invalidate();
        assertEquals(1, restart(dir).remoteSessionStore().listRedactedStatus().size());
        daemon.handleHttp("POST", SESSION, null, login.put("centerId", "second"), dir);
        assertEquals(400, daemon.handleHttp("POST", SESSION, null, login.put("expiresAtEpochMs", 1L), dir).status);
        assertEquals(1, restart(dir).remoteSessionStore().listRedactedStatus().size());
        daemon.handleHttp("DELETE", SESSION, null, null, dir);
        assertTrue(restart(dir).remoteSessionStore().listRedactedStatus().isEmpty());
    }
}
