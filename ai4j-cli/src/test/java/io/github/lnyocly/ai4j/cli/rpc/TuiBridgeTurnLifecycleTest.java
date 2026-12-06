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

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class TuiBridgeTurnLifecycleTest {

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
    public void testTurnCompletedSeesIdleSessionAndRecordedAssistantTrajectory() throws Exception {
        final List<String> requestedPaths = new CopyOnWriteArrayList<String>();
        HttpServer mockLlm = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockLlm.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                String path = exchange.getRequestURI().getPath();
                requestedPaths.add(path);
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
                    String sse = ""
                            + "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                            + "\"model\":\"mock-gpt\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"All checks passed.\"},\"finish_reason\":null}]}\n\n"
                            + "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                            + "\"model\":\"mock-gpt\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}],"
                            + "\"usage\":{\"prompt_tokens\":120,\"completion_tokens\":25,\"total_tokens\":145}}\n\n"
                            + "data: [DONE]\n\n";
                    byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(bytes);
                    }
                    return;
                }
                byte[] notFound = ("{\"error\":\"unexpected path: " + path + "\"}").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
                exchange.sendResponseHeaders(404, notFound.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(notFound);
                }
            }
        });
        mockLlm.start();

        String baseUrl = "http://127.0.0.1:" + mockLlm.getAddress().getPort() + "/";
        Path ws = tempFolder.newFolder("ws-turn-lifecycle").toPath();

        try (TuiBridgeService service = new TuiBridgeService(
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
                false)) {

            final CountDownLatch completedLatch = new CountDownLatch(1);
            final CountDownLatch postCompleteIdleStatusLatch = new CountDownLatch(1);
            final AtomicReference<Boolean> busyAtTurnCompleted = new AtomicReference<Boolean>();
            final AtomicReference<Boolean> hasAssistantTrajectoryAtTurnCompleted = new AtomicReference<Boolean>();
            final List<String> lifecycleEvents = new CopyOnWriteArrayList<String>();

            try (AutoCloseable sub = service.subscribeEvents(new Consumer<TuiBridgeService.BridgeEvent>() {
                @Override
                public void accept(TuiBridgeService.BridgeEvent ev) {
                    String name = ev.getEvent();
                    if ("turn.started".equals(name)
                            || "turn.completed".equals(name)
                            || "session.status".equals(name)
                            || "error".equals(name)
                            || "turn.retry".equals(name)) {
                        lifecycleEvents.add(name + ":" + ev.getData());
                    }
                    if ("turn.completed".equals(name)) {
                        Map<String, Object> snapNow = service.buildSessionSnapshot();
                        busyAtTurnCompleted.set(Boolean.valueOf(Boolean.TRUE.equals(snapNow.get("busy"))));
                        try {
                            Map<String, Object> trajNow = service.handleRequest("session.trajectory", null);
                            @SuppressWarnings("unchecked")
                            List<Map<String, Object>> entries = (List<Map<String, Object>>) trajNow.get("entries");
                            boolean foundAssistant = false;
                            if (entries != null) {
                                for (Map<String, Object> entry : entries) {
                                    if ("assistant".equals(entry.get("kind"))) {
                                        foundAssistant = true;
                                        break;
                                    }
                                }
                            }
                            hasAssistantTrajectoryAtTurnCompleted.set(Boolean.valueOf(foundAssistant));
                        } catch (Exception ex) {
                            hasAssistantTrajectoryAtTurnCompleted.set(Boolean.FALSE);
                        }
                        completedLatch.countDown();
                    } else if ("session.status".equals(name)
                            && completedLatch.getCount() == 0L
                            && Boolean.FALSE.equals(ev.getData().get("busy"))) {
                        postCompleteIdleStatusLatch.countDown();
                    }
                }
            })) {
                ObjectNode promptParams = CliJson.newObject();
                promptParams.put("input", "Check the latest status and summarize.");
                Map<String, Object> accepted = service.handleRequest("session.prompt", promptParams);
                assertEquals(Boolean.TRUE, accepted.get("accepted"));

                assertTrue("Expected turn.completed within 15s; paths=" + requestedPaths + " events=" + lifecycleEvents,
                        completedLatch.await(15, TimeUnit.SECONDS));
                assertTrue("Expected post-completion idle session.status; events=" + lifecycleEvents,
                        postCompleteIdleStatusLatch.await(5, TimeUnit.SECONDS));

                assertNotNull(busyAtTurnCompleted.get());
                assertFalse("Session must already be busy=false when turn.completed is emitted",
                        busyAtTurnCompleted.get().booleanValue());
                assertEquals("Assistant trajectory entry must be recorded before turn.completed is emitted",
                        Boolean.TRUE, hasAssistantTrajectoryAtTurnCompleted.get());
                assertEquals(Boolean.FALSE, service.buildSessionSnapshot().get("busy"));
            }
        } finally {
            mockLlm.stop(0);
        }
    }

    @Test
    public void testConcurrentSessionsCanSwitchCreateAndRunWithoutErrors() throws Exception {
        final CountDownLatch sessionAStreamingStarted = new CountDownLatch(1);
        final CountDownLatch releaseSessionA = new CountDownLatch(1);
        final java.util.concurrent.ExecutorService serverPool = java.util.concurrent.Executors.newCachedThreadPool();

        HttpServer mockLlm = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockLlm.setExecutor(serverPool);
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
                    java.io.ByteArrayOutputStream reqBuf = new java.io.ByteArrayOutputStream();
                    byte[] tmp = new byte[1024];
                    int n;
                    while ((n = exchange.getRequestBody().read(tmp)) != -1) {
                        reqBuf.write(tmp, 0, n);
                    }
                    String reqBody = new String(reqBuf.toByteArray(), StandardCharsets.UTF_8);
                    boolean isSlowSessionA = reqBody.contains("SLOW_SESSION_A_MARKER");
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
                    exchange.sendResponseHeaders(200, 0);
                    try (OutputStream os = exchange.getResponseBody()) {
                        if (isSlowSessionA) {
                            String chunk1 = "data: {\"id\":\"chatcmpl-a\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                                    + "\"model\":\"mock-gpt\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"Working A...\"},\"finish_reason\":null}]}\n\n";
                            os.write(chunk1.getBytes(StandardCharsets.UTF_8));
                            os.flush();
                            sessionAStreamingStarted.countDown();
                            try {
                                releaseSessionA.await(15, TimeUnit.SECONDS);
                            } catch (InterruptedException ignored) {
                                Thread.currentThread().interrupt();
                            }
                            String chunk2 = "data: {\"id\":\"chatcmpl-a\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                                    + "\"model\":\"mock-gpt\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\" Done A.\"},\"finish_reason\":\"stop\"}],"
                                    + "\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":20,\"total_tokens\":120}}\n\n"
                                    + "data: [DONE]\n\n";
                            os.write(chunk2.getBytes(StandardCharsets.UTF_8));
                            os.flush();
                        } else {
                            String sseB = "data: {\"id\":\"chatcmpl-b\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                                    + "\"model\":\"mock-gpt\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"Fast reply B.\"},\"finish_reason\":\"stop\"}],"
                                    + "\"usage\":{\"prompt_tokens\":80,\"completion_tokens\":12,\"total_tokens\":92}}\n\n"
                                    + "data: [DONE]\n\n";
                            os.write(sseB.getBytes(StandardCharsets.UTF_8));
                            os.flush();
                        }
                    }
                    return;
                }
                exchange.sendResponseHeaders(404, -1);
            }
        });
        mockLlm.start();

        String baseUrl = "http://127.0.0.1:" + mockLlm.getAddress().getPort() + "/";
        Path ws = tempFolder.newFolder("ws-concurrent-sessions").toPath();

        try (TuiBridgeService service = new TuiBridgeService(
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
                false)) {

            final CountDownLatch sessionBCompleted = new CountDownLatch(1);
            final CountDownLatch sessionACompleted = new CountDownLatch(1);
            final AtomicReference<String> sessionAIdRef = new AtomicReference<String>();
            final AtomicReference<String> sessionBIdRef = new AtomicReference<String>();

            try (AutoCloseable sub = service.subscribeEvents(new Consumer<TuiBridgeService.BridgeEvent>() {
                @Override
                public void accept(TuiBridgeService.BridgeEvent ev) {
                    if ("turn.completed".equals(ev.getEvent())) {
                        String sid = ev.getData().get("sessionId") == null ? null : String.valueOf(ev.getData().get("sessionId"));
                        if (sid != null && sid.equals(sessionAIdRef.get())) {
                            sessionACompleted.countDown();
                        } else if (sid != null && sid.equals(sessionBIdRef.get())) {
                            sessionBCompleted.countDown();
                        }
                    }
                }
            })) {
                // 1. Start slow turn in Session A and wait until it is actively streaming
                ObjectNode promptA = CliJson.newObject();
                promptA.put("input", "SLOW_SESSION_A_MARKER please wait");
                assertEquals(Boolean.TRUE, service.handleRequest("session.prompt", promptA).get("accepted"));
                assertTrue("Session A should start streaming within 10s", sessionAStreamingStarted.await(10, TimeUnit.SECONDS));

                Map<String, Object> snapA = service.buildSessionSnapshot();
                String sidA = String.valueOf(snapA.get("sessionId"));
                assertNotNull(sidA);
                sessionAIdRef.set(sidA);
                assertEquals(Boolean.TRUE, snapA.get("busy"));

                // 2. Re-clicking/resuming the currently running Session A must succeed (never 409) and keep live turn
                ObjectNode resumeAParams = CliJson.newObject();
                resumeAParams.put("sessionId", sidA);
                Map<String, Object> resumedSelf = service.handleRequest("session.resume", resumeAParams);
                @SuppressWarnings("unchecked")
                Map<String, Object> resumedSelfSession = (Map<String, Object>) resumedSelf.get("session");
                assertEquals(Boolean.TRUE, resumedSelfSession.get("busy"));
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> resumedSelfTurns = (List<Map<String, Object>>) resumedSelf.get("turns");
                boolean hasLiveTurnA = false;
                for (Map<String, Object> t : resumedSelfTurns) {
                    if ("assistant".equals(t.get("role")) && Boolean.TRUE.equals(t.get("streaming"))) {
                        hasLiveTurnA = true;
                        break;
                    }
                }
                assertTrue("Resuming running Session A must preserve live streaming turn", hasLiveTurnA);

                // 3. Creating a new session while A runs must succeed, park A in background, and give an idle Session B
                Map<String, Object> clearedSnap = service.handleRequest("session.clear", null);
                assertEquals(Boolean.FALSE, clearedSnap.get("busy"));

                // session.list must still show Session A as running in the background
                Map<String, Object> listPayload = service.handleRequest("session.list", null);
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> listed = (List<Map<String, Object>>) listPayload.get("sessions");
                boolean foundRunningA = false;
                for (Map<String, Object> item : listed) {
                    if (sidA.equals(item.get("sessionId")) && Boolean.TRUE.equals(item.get("running"))) {
                        foundRunningA = true;
                        break;
                    }
                }
                assertTrue("Background Session A must appear as running in session.list", foundRunningA);

                // 4. Run and complete a full turn in Session B concurrently while Session A is STILL blocked!
                ObjectNode promptB = CliJson.newObject();
                promptB.put("input", "Quick question in Session B");
                assertEquals(Boolean.TRUE, service.handleRequest("session.prompt", promptB).get("accepted"));
                long deadline = System.currentTimeMillis() + 10000L;
                while (System.currentTimeMillis() < deadline) {
                    Map<String, Object> cur = service.buildSessionSnapshot();
                    Object curSid = cur.get("sessionId");
                    if (curSid != null && !String.valueOf(curSid).trim().isEmpty() && !sidA.equals(String.valueOf(curSid))) {
                        sessionBIdRef.set(String.valueOf(curSid));
                        if (Boolean.FALSE.equals(cur.get("busy"))) {
                            break;
                        }
                    }
                    Thread.sleep(50L);
                }
                assertNotNull("Session B should receive its own distinct sessionId", sessionBIdRef.get());
                assertFalse("Session B must be distinct from Session A", sidA.equals(sessionBIdRef.get()));
                assertEquals("Session B should finish while Session A is still running",
                        Boolean.FALSE, service.buildSessionSnapshot().get("busy"));

                // 5. Switch back to still-running Session A -> must re-attach live busy slot
                Map<String, Object> reattachedA = service.handleRequest("session.resume", resumeAParams);
                @SuppressWarnings("unchecked")
                Map<String, Object> reattachedASession = (Map<String, Object>) reattachedA.get("session");
                assertEquals(Boolean.TRUE, reattachedASession.get("busy"));
                assertEquals(sidA, reattachedASession.get("sessionId"));

                // 6. Release Session A and confirm it completes cleanly
                releaseSessionA.countDown();
                assertTrue("Session A should complete after latch release", sessionACompleted.await(10, TimeUnit.SECONDS));
                long idleDeadline = System.currentTimeMillis() + 5000L;
                while (System.currentTimeMillis() < idleDeadline && Boolean.TRUE.equals(service.buildSessionSnapshot().get("busy"))) {
                    Thread.sleep(50L);
                }
                assertEquals(Boolean.FALSE, service.buildSessionSnapshot().get("busy"));
            }
        } finally {
            releaseSessionA.countDown();
            mockLlm.stop(0);
            serverPool.shutdownNow();
        }
    }
}
