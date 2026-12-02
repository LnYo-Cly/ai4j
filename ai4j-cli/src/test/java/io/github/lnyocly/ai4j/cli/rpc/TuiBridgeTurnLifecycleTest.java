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
}
