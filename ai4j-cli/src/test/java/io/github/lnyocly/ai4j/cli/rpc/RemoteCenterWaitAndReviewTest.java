package io.github.lnyocly.ai4j.cli.rpc;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessToolNames;
import okhttp3.OkHttpClient;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class RemoteCenterWaitAndReviewTest {
    @Rule public TemporaryFolder folders = new TemporaryFolder();
    private HttpServer hub;
    private RemoteCenterToolRouter.BindingContext binding;
    private RemoteCenterSessionStore.Session session;
    private final RemoteCenterToolRouter router = new RemoteCenterToolRouter(new OkHttpClient.Builder()
            .readTimeout(400, TimeUnit.MILLISECONDS).retryOnConnectionFailure(false).build());

    @Before public void start() throws IOException {
        hub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String url = "http://127.0.0.1:" + hub.getAddress().getPort();
        binding = new RemoteCenterToolRouter.BindingContext("hub", url, "tenant", "project");
        session = new RemoteCenterSessionStore.Session("hub", url, "/api/harness", "tenant", "test", "actor", 0L);
        hub.start();
    }

    @After public void stop() { hub.stop(0); }

    private static void reply(HttpExchange exchange, int status, String json) throws IOException {
        byte[] data = json.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, data.length);
        exchange.getResponseBody().write(data);
        exchange.close();
    }

    private static void delay() {
        try { Thread.sleep(550); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
    }

    private Map<String, Object> waitFor(int seconds) throws IOException {
        return router.waitWorkers(CliJson.newObject().put("executionId", "exe_1").put("timeoutSeconds", seconds),
                binding, session);
    }

    @Test public void retryReadTimeoutAndKeepFinalDecisionAheadOfLongOutput() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        String log = String.join("", Collections.nCopies(1000, "test output\\n"));
        hub.createContext("/api/harness/executions", exchange -> {
            int count = requests.incrementAndGet();
            if (count == 1) {
                delay();
                exchange.close();
                return;
            }
            String decision = count == 2 ? "APPROVED" : "CHANGES_REQUESTED";
            reply(exchange, 200, "{\"items\":[{\"executionId\":\"exe_1\",\"status\":\"SUCCEEDED\","
                    + "\"outputText\":\"" + log + "Verdict: " + decision + "\"}]}");
        });
        for (String verdict : new String[]{"APPROVED", "CHANGES_REQUESTED"}) {
            Map<String, Object> result = waitFor(5);
            assertEquals(false, result.get("timedOut"));
            assertEquals(true, result.get("allDone"));
            Map<?, ?> record = (Map<?, ?>) ((List<?>) result.get("completed")).get(0);
            assertEquals(verdict, record.get("verdict"));
            assertTrue(record.get("outputPreview").toString().endsWith(verdict));
            assertTrue(record.get("outputText").toString().length() > 10000);
            assertTrue(CliJson.toJson(result).substring(0, 250).contains(verdict));
        }
        assertEquals(3, requests.get());
    }

    @Test public void exhaustedTimeoutNeverReportsFalseCompletion() throws Exception {
        hub.createContext("/api/harness/executions", exchange -> { delay(); exchange.close(); });
        Map<String, Object> result = waitFor(1);
        assertEquals(true, result.get("timedOut"));
        assertEquals(false, result.get("allDone"));
    }

    @Test public void updateCarriesOnlyEditableFieldsAndSurfacesLegacyHub() throws Exception {
        AtomicInteger code = new AtomicInteger(200);
        AtomicReference<String> body = new AtomicReference<>();
        hub.createContext("/api/harness/tasks/task_a", exchange -> {
            if (!"POST".equals(exchange.getRequestMethod()) || exchange.getRequestHeaders().getFirst("Idempotency-Key") == null) {
                reply(exchange, 400, "{}");
                return;
            }
            body.set(new Scanner(exchange.getRequestBody(), "UTF-8").useDelimiter("\\A").next());
            reply(exchange, code.get(), "{\"task\":{\"goal\":\"rework\"}}");
        });
        AgentToolCall call = AgentToolCall.builder().callId("update-call").type("function")
                .name(HarnessToolNames.TASK_MANAGE).arguments("{\"taskId\":\"task_a\",\"operation\":\"update\","
                        + "\"goal\":\"rework\",\"plan\":\"verify\",\"metadata\":{\"owner\":\"test\"},\"status\":\"DONE\"}").build();
        assertEquals("rework", CliJson.parseObjectOrNull(router.executeManagementTool(call, binding, session,
                Collections.emptyList())).path("goal").asText());
        assertEquals("test", CliJson.parseObjectOrNull(body.get()).path("metadata").path("owner").asText());
        assertTrue(body.get().contains("verify"));
        assertFalse(body.get().contains("status"));
        for (int status : new int[]{404, 405, 401, 403}) {
            code.set(status);
            IllegalStateException error = assertThrows(IllegalStateException.class,
                    () -> router.executeManagementTool(call, binding, session, Collections.emptyList()));
            assertTrue(error.getMessage().contains(status >= 404 ? "upgrade Hub" : "HUB_AUTH_REQUIRED"));
        }
    }

    @Test public void remoteExecutionIdExplainsHowToFollowUp() throws Exception {
        HarnessRuntimeOrchestrator runtime = new HarnessRuntimeOrchestrator(folders.newFolder().toPath(),
                null, null, null, null, null, folders.newFolder().toPath());
        try {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () ->
                    runtime.sendAgentMessage(CliJson.newObject().put("agentId", "exe_1").put("message", "status")));
            assertTrue(failure.getMessage().contains("harness_context_get"));
        } finally {
            runtime.shutdown();
        }
    }
}
