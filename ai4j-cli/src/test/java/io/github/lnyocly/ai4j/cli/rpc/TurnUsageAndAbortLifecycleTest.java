package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.runtime.HeadlessCodingSessionRuntime;
import io.github.lnyocly.ai4j.coding.CodingAgentResult;
import io.github.lnyocly.ai4j.coding.loop.CodingStopReason;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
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
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class TurnUsageAndAbortLifecycleTest {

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
    public void testBuildPerTurnUsageMapReconcilesTotalOnlyAndHalfMissingUsage() {
        CodingAgentResult totalOnlyRaw = CodingAgentResult.builder()
                .inputTokens(Long.valueOf(0L))
                .outputTokens(Long.valueOf(0L))
                .totalTokens(Long.valueOf(4023L))
                .stopReason(CodingStopReason.COMPLETED)
                .build();
        HeadlessCodingSessionRuntime.PromptResult totalOnly =
                HeadlessCodingSessionRuntime.PromptResult.completedWithResult("t-total-only", "Summary reply", totalOnlyRaw);
        Map<String, Object> reconciled = TuiBridgeService.buildPerTurnUsageMap(
                totalOnly, 3600, "Inspecting telemetry", "Here is a detailed summary of the changes.");
        long inTok = ((Number) reconciled.get("inputTokens")).longValue();
        long uncachedTok = ((Number) reconciled.get("uncachedInputTokens")).longValue();
        long outTok = ((Number) reconciled.get("outputTokens")).longValue();
        long totalTok = ((Number) reconciled.get("totalTokens")).longValue();
        assertEquals(4023L, totalTok);
        assertTrue("inputTokens must be > 0 when totalTokens > 0 with fallback context", inTok > 0L);
        assertTrue("outputTokens must be > 0 when totalTokens > 0 with final output", outTok > 0L);
        assertEquals(inTok, uncachedTok);
        assertEquals(totalTok, inTok + outTok);

        CodingAgentResult halfMissingRaw = CodingAgentResult.builder()
                .inputTokens(Long.valueOf(1500L))
                .outputTokens(Long.valueOf(0L))
                .totalTokens(Long.valueOf(1820L))
                .stopReason(CodingStopReason.COMPLETED)
                .build();
        HeadlessCodingSessionRuntime.PromptResult halfMissing =
                HeadlessCodingSessionRuntime.PromptResult.completedWithResult("t-half", "Done", halfMissingRaw);
        Map<String, Object> halfMap = TuiBridgeService.buildPerTurnUsageMap(halfMissing, 0, "", "Done");
        assertEquals(Long.valueOf(1500L), halfMap.get("inputTokens"));
        assertEquals(Long.valueOf(320L), halfMap.get("outputTokens"));
        assertEquals(Long.valueOf(1820L), halfMap.get("totalTokens"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testTrajectoryLedgerPersistsStructuredUsageProviderAndReplaysTurnUsageEvent() {
        TrajectoryLedger ledger = new TrajectoryLedger();
        int turn = ledger.nextTurnNumber();
        ledger.recordUserInput(turn, "turn-1", "Inspect usage", null);

        List<Map<String, Object>> stepEntries = ledger.recordAssistantStepEntries(
                turn, 1, ledger.nextRequestNumber(), "turn-1", "openai", "specai-hy/hy4",
                "checking files", "step output", 1000L, 120L, 600L);
        Map<String, Object> stepEntry = stepEntries.get(stepEntries.size() - 1);
        Map<String, Object> stepMeta = (Map<String, Object>) stepEntry.get("sourceMeta");
        assertEquals("openai", stepMeta.get("provider"));
        assertEquals("specai-hy/hy4", stepMeta.get("model"));
        assertEquals(TurnUsageTelemetrySupport.USAGE_SCOPE_STEP_ESTIMATE, stepMeta.get("usageScope"));

        Map<String, Object> usage = new LinkedHashMap<String, Object>();
        usage.put("totalTokens", Long.valueOf(4023L));
        usage.put("inputTokens", Long.valueOf(3200L));
        usage.put("uncachedInputTokens", Long.valueOf(2000L));
        usage.put("cacheReadTokens", Long.valueOf(1200L));
        usage.put("outputTokens", Long.valueOf(823L));

        List<Map<String, Object>> completed = ledger.recordAssistantCompletedEntries(
                turn, ledger.nextRequestNumber(), "turn-1", "openai", "specai-hy/hy4",
                "", "Final answer", 2000L, 150L, 900L, 67000L, 823L, usage, false, false);
        Map<String, Object> finalEntry = completed.get(completed.size() - 1);
        Map<String, Object> finalMeta = (Map<String, Object>) finalEntry.get("sourceMeta");
        assertEquals("openai", finalMeta.get("provider"));
        assertEquals("specai-hy/hy4", finalMeta.get("model"));
        assertEquals(TurnUsageTelemetrySupport.USAGE_SCOPE_TURN, finalMeta.get("usageScope"));
        assertEquals(Long.valueOf(67000L), finalMeta.get("turnDurationMs"));
        Map<String, Object> savedUsage = (Map<String, Object>) finalMeta.get("usage");
        assertNotNull(savedUsage);
        assertEquals(Long.valueOf(4023L), savedUsage.get("totalTokens"));
        assertEquals(Long.valueOf(3200L), savedUsage.get("inputTokens"));
        assertEquals(Long.valueOf(2000L), savedUsage.get("uncachedInputTokens"));
        assertEquals(Long.valueOf(1200L), savedUsage.get("cacheReadTokens"));
        assertEquals(Long.valueOf(823L), savedUsage.get("outputTokens"));

        // Verify cold replay from persisted SessionEvents restores sourceMeta.usage + provider + stats
        Map<String, Object> usageEventPayload = new LinkedHashMap<String, Object>();
        usageEventPayload.put("kind", TurnUsageTelemetrySupport.EVENT_KIND_TURN_USAGE);
        usageEventPayload.put("provider", "openai");
        usageEventPayload.put("model", "specai-hy/hy4");
        usageEventPayload.put("durationMs", Long.valueOf(67000L));
        usageEventPayload.put("usage", usage);

        SessionEvent userEv = SessionEvent.builder()
                .eventId("ev-1").sessionId("s-1").turnId("turn-1").type(SessionEventType.USER_MESSAGE)
                .timestamp(1000L).summary("Inspect usage").payload(Collections.<String, Object>singletonMap("input", "Inspect usage")).build();
        SessionEvent assistantEv = SessionEvent.builder()
                .eventId("ev-2").sessionId("s-1").turnId("turn-1").type(SessionEventType.ASSISTANT_MESSAGE)
                .timestamp(2000L).summary("Final answer").payload(Collections.<String, Object>singletonMap("output", "Final answer")).build();
        SessionEvent usageEv = SessionEvent.builder()
                .eventId("ev-3").sessionId("s-1").turnId("turn-1").type(SessionEventType.TASK_UPDATED)
                .timestamp(2100L).summary("turn usage").payload(usageEventPayload).build();

        TrajectoryLedger replayed = new TrajectoryLedger();
        replayed.replaySessionEvents(Arrays.asList(userEv, assistantEv, usageEv));
        Map<String, Object> payload = replayed.buildTrajectoryPayload(0, 128000);
        List<Map<String, Object>> replayedEntries = (List<Map<String, Object>>) payload.get("entries");
        Map<String, Object> replayedAssistant = null;
        for (Map<String, Object> entry : replayedEntries) {
            if ("assistant".equals(entry.get("kind"))) {
                replayedAssistant = entry;
            }
        }
        assertNotNull(replayedAssistant);
        Map<String, Object> replayedMeta = (Map<String, Object>) replayedAssistant.get("sourceMeta");
        assertNotNull(replayedMeta);
        assertEquals("openai", replayedMeta.get("provider"));
        assertEquals("specai-hy/hy4", replayedMeta.get("model"));
        Map<String, Object> replayedUsage = (Map<String, Object>) replayedMeta.get("usage");
        assertEquals(Long.valueOf(4023L), replayedUsage.get("totalTokens"));
        assertEquals(Long.valueOf(2000L), replayedUsage.get("uncachedInputTokens"));
        assertEquals(Long.valueOf(823L), replayedUsage.get("outputTokens"));

        Map<String, Object> stats = (Map<String, Object>) payload.get("stats");
        assertEquals(Boolean.TRUE, stats.get("usageExact"));
        assertEquals(Long.valueOf(3200L), stats.get("inputTokens"));
        assertEquals(Long.valueOf(823L), stats.get("outputTokens"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testEndToEndProxyInputOutputTokensPersistInTurnCompletedTrajectoryAndColdResume() throws Exception {
        HttpServer mockLlm = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockLlm.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                String path = exchange.getRequestURI().getPath();
                if (path != null && path.endsWith("/models")) {
                    byte[] bytes = "{\"object\":\"list\",\"data\":[]}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (OutputStream os = exchange.getResponseBody()) { os.write(bytes); }
                    return;
                }
                if (path != null && path.endsWith("/chat/completions")) {
                    if (respondToTitleRequest(exchange)) {
                        return;
                    }
                    String sse = ""
                            + "data: {\"id\":\"chatcmpl-proxy\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                            + "\"model\":\"specai-hy/hy4\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"Structured usage verified.\"},\"finish_reason\":null}]}\n\n"
                            + "data: {\"id\":\"chatcmpl-proxy\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                            + "\"model\":\"specai-hy/hy4\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}],"
                            + "\"usage\":{\"input_tokens\":1800,\"output_tokens\":420,\"total_tokens\":2220,\"input_tokens_details\":{\"cached_tokens\":500}}}\n\n"
                            + "data: [DONE]\n\n";
                    byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (OutputStream os = exchange.getResponseBody()) { os.write(bytes); }
                    return;
                }
                exchange.sendResponseHeaders(404, -1);
            }
        });
        mockLlm.start();

        String baseUrl = "http://127.0.0.1:" + mockLlm.getAddress().getPort() + "/";
        Path ws = tempFolder.newFolder("ws-usage-proxy").toPath();
        String sessionId;
        try {
            try (TuiBridgeService service = new TuiBridgeService(
                    ws, Collections.<String, String>emptyMap(), new Properties(),
                    "openai", "chat", "specai-hy/hy4", "test-local-key", baseUrl,
                    ApprovalMode.SAFE, false, false)) {

                final CountDownLatch completedLatch = new CountDownLatch(1);
                final AtomicReference<Map<String, Object>> completedPayload = new AtomicReference<Map<String, Object>>();
                try (AutoCloseable sub = service.subscribeEvents(new Consumer<TuiBridgeService.BridgeEvent>() {
                    @Override
                    public void accept(TuiBridgeService.BridgeEvent ev) {
                        if ("turn.completed".equals(ev.getEvent())) {
                            completedPayload.set(ev.getData());
                            completedLatch.countDown();
                        }
                    }
                })) {
                    ObjectNode promptParams = CliJson.newObject();
                    promptParams.put("input", "Verify proxy token usage");
                    assertEquals(Boolean.TRUE, service.handleRequest("session.prompt", promptParams).get("accepted"));
                    assertTrue("Expected turn.completed within 15s", completedLatch.await(15, TimeUnit.SECONDS));

                    Map<String, Object> liveCompleted = completedPayload.get();
                    assertNotNull(liveCompleted);
                    assertEquals("openai", liveCompleted.get("provider"));
                    Map<String, Object> liveUsage = (Map<String, Object>) liveCompleted.get("usage");
                    assertNotNull(liveUsage);
                    assertEquals(2220L, ((Number) liveUsage.get("totalTokens")).longValue());
                    assertEquals(1800L, ((Number) liveUsage.get("inputTokens")).longValue());
                    assertEquals(1300L, ((Number) liveUsage.get("uncachedInputTokens")).longValue());
                    assertEquals(500L, ((Number) liveUsage.get("cacheReadTokens")).longValue());
                    assertEquals(420L, ((Number) liveUsage.get("outputTokens")).longValue());

                    Map<String, Object> traj = service.handleRequest("session.trajectory", null);
                    Map<String, Object> assistantEntry = findLastAssistantEntry((List<Map<String, Object>>) traj.get("entries"));
                    assertNotNull(assistantEntry);
                    Map<String, Object> meta = (Map<String, Object>) assistantEntry.get("sourceMeta");
                    assertEquals("openai", meta.get("provider"));
                    assertEquals("specai-hy/hy4", meta.get("model"));
                    Map<String, Object> trajUsage = (Map<String, Object>) meta.get("usage");
                    assertNotNull(trajUsage);
                    assertEquals(2220L, ((Number) trajUsage.get("totalTokens")).longValue());
                    assertEquals(1300L, ((Number) trajUsage.get("uncachedInputTokens")).longValue());
                    assertEquals(420L, ((Number) trajUsage.get("outputTokens")).longValue());

                    sessionId = String.valueOf(service.buildSessionSnapshot().get("sessionId"));
                    assertNotNull(sessionId);
                }
            }

            // Cold restart: resume session in a fresh TuiBridgeService and verify persisted usage survives replay
            try (TuiBridgeService coldService = new TuiBridgeService(
                    ws, Collections.<String, String>emptyMap(), new Properties(),
                    "openai", "chat", "specai-hy/hy4", "test-local-key", baseUrl,
                    ApprovalMode.SAFE, false, false)) {
                ObjectNode resumeParams = CliJson.newObject();
                resumeParams.put("sessionId", sessionId);
                coldService.handleRequest("session.resume", resumeParams);

                Map<String, Object> coldTraj = coldService.handleRequest("session.trajectory", null);
                Map<String, Object> coldAssistant = findLastAssistantEntry((List<Map<String, Object>>) coldTraj.get("entries"));
                assertNotNull("Cold-resumed trajectory must include assistant entry", coldAssistant);
                Map<String, Object> coldMeta = (Map<String, Object>) coldAssistant.get("sourceMeta");
                assertNotNull(coldMeta);
                assertEquals("openai", coldMeta.get("provider"));
                assertEquals("specai-hy/hy4", coldMeta.get("model"));
                Map<String, Object> coldUsage = (Map<String, Object>) coldMeta.get("usage");
                assertNotNull("Cold-resumed assistant entry must retain structured usage", coldUsage);
                assertEquals(2220L, ((Number) coldUsage.get("totalTokens")).longValue());
                assertEquals(1800L, ((Number) coldUsage.get("inputTokens")).longValue());
                assertEquals(1300L, ((Number) coldUsage.get("uncachedInputTokens")).longValue());
                assertEquals(500L, ((Number) coldUsage.get("cacheReadTokens")).longValue());
                assertEquals(420L, ((Number) coldUsage.get("outputTokens")).longValue());
            }
        } finally {
            mockLlm.stop(0);
        }
    }

    @Test
    public void testAbortMidStreamEmitsTerminalCompletedIdleStatusAndIdleSessionsUpdated() throws Exception {
        assertAbortLifecycle(false);
    }

    @Test
    public void testAbortAtTurnStartedSkipsModelStream() throws Exception {
        assertAbortLifecycle(true);
    }

    @SuppressWarnings("unchecked")
    private void assertAbortLifecycle(final boolean abortAtStart) throws Exception {
        final CountDownLatch abortPoint = new CountDownLatch(1);
        final CountDownLatch abortHandled = new CountDownLatch(1);
        final AtomicBoolean streamRequested = new AtomicBoolean();
        final CountDownLatch releaseServer = new CountDownLatch(1);
        final ExecutorService pool = Executors.newCachedThreadPool();

        HttpServer mockLlm = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockLlm.setExecutor(pool);
        mockLlm.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                String path = exchange.getRequestURI().getPath();
                if (path != null && path.endsWith("/models")) {
                    byte[] bytes = "{\"object\":\"list\",\"data\":[]}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (OutputStream os = exchange.getResponseBody()) { os.write(bytes); }
                    return;
                }
                if (path != null && path.endsWith("/chat/completions")) {
                    if (respondToTitleRequest(exchange)) {
                        return;
                    }
                    streamRequested.set(true);
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
                    exchange.sendResponseHeaders(200, 0);
                    try (OutputStream os = exchange.getResponseBody()) {
                        String chunk1 = "data: {\"id\":\"chatcmpl-abort\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                                + "\"model\":\"mock-gpt\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"Partial work...\"},\"finish_reason\":null}]}\n\n";
                        os.write(chunk1.getBytes(StandardCharsets.UTF_8));
                        os.flush();
                        try {
                            releaseServer.await(15, TimeUnit.SECONDS);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                    } catch (IOException ignored) {
                    }
                    return;
                }
                exchange.sendResponseHeaders(404, -1);
            }
        });
        mockLlm.start();

        String baseUrl = "http://127.0.0.1:" + mockLlm.getAddress().getPort() + "/";
        Path ws = tempFolder.newFolder("ws-abort-lifecycle").toPath();

        try (TuiBridgeService service = new TuiBridgeService(
                ws, Collections.<String, String>emptyMap(), new Properties(),
                "openai", "chat", "mock-gpt", "test-local-key", baseUrl,
                ApprovalMode.SAFE, false, false)) {

            final CountDownLatch turnCompletedLatch = new CountDownLatch(1);
            final CountDownLatch idleStatusLatch = new CountDownLatch(1);
            final CountDownLatch idleSessionsUpdatedLatch = new CountDownLatch(1);
            final AtomicReference<Boolean> completedWasCancelled = new AtomicReference<Boolean>();
            final List<String> seenEvents = new CopyOnWriteArrayList<String>();

            try (AutoCloseable sub = service.subscribeEvents(new Consumer<TuiBridgeService.BridgeEvent>() {
                @Override
                public void accept(TuiBridgeService.BridgeEvent ev) {
                    String name = ev.getEvent();
                    seenEvents.add(name);
                    if (abortAtStart && "turn.started".equals(name)) {
                        // Hold the synchronous observer until the caller cancels, before worker attachment.
                        abortPoint.countDown();
                        try {
                            abortHandled.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                    } else if (!abortAtStart && "assistant.delta".equals(name)) {
                        abortPoint.countDown();
                    } else if ("turn.completed".equals(name)) {
                        completedWasCancelled.set(Boolean.valueOf(Boolean.TRUE.equals(ev.getData().get("cancelled"))));
                        turnCompletedLatch.countDown();
                    } else if ("session.status".equals(name)
                            && turnCompletedLatch.getCount() == 0L
                            && Boolean.FALSE.equals(ev.getData().get("busy"))) {
                        idleStatusLatch.countDown();
                    } else if ("sessions.updated".equals(name) && turnCompletedLatch.getCount() == 0L) {
                        List<Map<String, Object>> sessions = (List<Map<String, Object>>) ev.getData().get("sessions");
                        boolean anyRunning = false;
                        if (sessions != null) {
                            for (Map<String, Object> row : sessions) {
                                if (Boolean.TRUE.equals(row.get("running")) || "running".equals(row.get("status"))) {
                                    anyRunning = true;
                                }
                            }
                        }
                        if (!anyRunning) {
                            idleSessionsUpdatedLatch.countDown();
                        }
                    }
                }
            })) {
                ObjectNode promptParams = CliJson.newObject();
                promptParams.put("input", "Start a long streaming turn");
                assertEquals(Boolean.TRUE, service.handleRequest("session.prompt", promptParams).get("accepted"));
                try {
                    assertTrue("Expected " + (abortAtStart ? "turn.started" : "assistant.delta"),
                            abortPoint.await(10, TimeUnit.SECONDS));
                    assertEquals(Boolean.TRUE, service.handleRequest("session.abort", null).get("aborted"));
                } finally {
                    abortHandled.countDown();
                }

                boolean completed = turnCompletedLatch.await(10, TimeUnit.SECONDS);
                assertEquals("Unexpected streaming request state", !abortAtStart, streamRequested.get());
                assertTrue("Expected cancelled turn.completed after abort; events=" + seenEvents, completed);
                assertEquals(Boolean.TRUE, completedWasCancelled.get());
                assertTrue("Expected idle session.status after abort; events=" + seenEvents,
                        idleStatusLatch.await(5, TimeUnit.SECONDS));
                assertTrue("Expected idle sessions.updated after abort; events=" + seenEvents,
                        idleSessionsUpdatedLatch.await(5, TimeUnit.SECONDS));
                assertEquals(Boolean.FALSE, service.buildSessionSnapshot().get("busy"));
            }
        } finally {
            releaseServer.countDown();
            mockLlm.stop(0);
            pool.shutdownNow();
        }
    }

    // Auto-titling shares /chat/completions with the foreground turn, but never requests SSE.
    private static boolean respondToTitleRequest(HttpExchange exchange) throws IOException {
        if (new ObjectMapper().readTree(exchange.getRequestBody()).path("stream").asBoolean()) {
            return false;
        }
        byte[] body = "{\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"<title>Test</title>\"},\"finish_reason\":\"stop\"}]}"
                .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
        return true;
    }

    private static Map<String, Object> findLastAssistantEntry(List<Map<String, Object>> entries) {
        if (entries == null) {
            return null;
        }
        Map<String, Object> found = null;
        for (Map<String, Object> entry : entries) {
            if ("assistant".equals(entry.get("kind"))) {
                found = entry;
            }
        }
        return found;
    }
}
