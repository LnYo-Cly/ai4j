package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.agent.Agent;
import io.github.lnyocly.ai4j.agent.AgentContext;
import io.github.lnyocly.ai4j.agent.AgentRequest;
import io.github.lnyocly.ai4j.agent.AgentResult;
import io.github.lnyocly.ai4j.agent.AgentRuntime;
import io.github.lnyocly.ai4j.agent.a2a.A2AClient;
import io.github.lnyocly.ai4j.agent.a2a.A2AServer;
import io.github.lnyocly.ai4j.agent.a2a.AgentCard;
import io.github.lnyocly.ai4j.agent.event.AgentEvent;
import io.github.lnyocly.ai4j.agent.event.AgentEventType;
import io.github.lnyocly.ai4j.agent.event.AgentListener;
import io.github.lnyocly.ai4j.agent.memory.AgentMemory;
import io.github.lnyocly.ai4j.agent.memory.InMemoryAgentMemory;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.command.A2aCommand;
import io.github.lnyocly.ai4j.tui.StreamsTerminalIO;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class A2aRuntimeBridgeAndInboundServerTest {

    @Test
    public void outboundBridgeDiscoversAndStreamsStandardA2aV1Server() throws Exception {
        Agent echoAgent = buildTestAgent("echo-v1");
        try (A2AServer server = new A2AServer(echoAgent, 0, "PeerV1", "Standard A2A 1.0 Peer", "secret-tok")) {
            server.withBearerAuthentication(server.getBaseUrl());
            server.withCapabilities("coding", "streaming");
            server.withSkill("repo-audit", "Audit repository layout");

            Map<String, Object> runtime = new LinkedHashMap<String, Object>();
            runtime.put("id", "rt-a2a-v1");
            runtime.put("runtimeType", "a2a");
            runtime.put("baseUrl", server.getBaseUrl());
            runtime.put("token", "secret-tok");

            A2aRuntimeBridge.probe(runtime);
            assertEquals("ready", runtime.get("health"));
            assertEquals("PeerV1", runtime.get("agentCardName"));
            assertEquals("a2a/1.0", runtime.get("protocol"));
            assertTrue(String.valueOf(runtime.get("probeMessage")).contains("PeerV1"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> skills = (List<Map<String, Object>>) runtime.get("skills");
            assertNotNull(skills);
            assertEquals(1, skills.size());
            assertEquals("repo-audit", skills.get(0).get("name"));

            final List<String> steps = new ArrayList<String>();
            String streamedOut = A2aRuntimeBridge.invoke(runtime, "ping-stream", true, new A2aRuntimeBridge.StepRecorder() {
                @Override
                public void record(String kind, String title, String detail) {
                    steps.add(kind + ":" + title);
                }
            });
            assertTrue(streamedOut.contains("echo-v1: ping-stream"));
            assertFalse("Expected A2A 1.0 streaming step updates", steps.isEmpty());

            String blockingOut = A2aRuntimeBridge.invoke(runtime, "ping-sync", false, null);
            assertTrue(blockingOut.contains("echo-v1: ping-sync"));
        }
    }

    @Test
    public void outboundBridgeFallsBackToLegacyAgentJsonAndTasksSend() throws Exception {
        HttpServer legacy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        legacy.createContext("/.well-known/agent.json", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                byte[] body = "{\"name\":\"LegacyPeer\",\"version\":\"0.3\",\"protocolVersion\":\"0.3\"}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            }
        });
        legacy.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                String path = exchange.getRequestURI().getPath();
                if ("/.well-known/agent-card.json".equals(path) || "/tasks/send".equals(path)) {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                    return;
                }
                byte[] body = ("{\"jsonrpc\":\"2.0\",\"id\":\"1\",\"result\":{\"status\":{\"state\":\"completed\"},"
                        + "\"artifacts\":[{\"parts\":[{\"type\":\"text\",\"text\":\"legacy-ok\"}]}]}}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            }
        });
        legacy.start();
        try {
            String baseUrl = "http://127.0.0.1:" + legacy.getAddress().getPort();
            Map<String, Object> runtime = new LinkedHashMap<String, Object>();
            runtime.put("baseUrl", baseUrl);

            A2aRuntimeBridge.probe(runtime);
            assertEquals("ready", runtime.get("health"));
            assertEquals("LegacyPeer", runtime.get("agentCardName"));

            String out = A2aRuntimeBridge.invoke(runtime, "hello-legacy", false, null);
            assertEquals("legacy-ok", out);
        } finally {
            legacy.stop(0);
        }
    }

    @Test
    public void inboundA2aServerLifecycleAndCliDiscoverSendRoundTrip() throws Exception {
        final AtomicInteger statusNotifications = new AtomicInteger(0);
        InboundA2aServerManager manager = new InboundA2aServerManager(
                Paths.get("demo-workspace"),
                new InboundA2aServerManager.InboundPromptExecutor() {
                    @Override
                    public String execute(String input, AgentListener listener) {
                        return "studio-inbound: " + input;
                    }
                },
                new Runnable() {
                    @Override
                    public void run() {
                        statusNotifications.incrementAndGet();
                    }
                }
        );

        try {
            Map<String, Object> initial = manager.status();
            assertEquals(Boolean.FALSE, initial.get("running"));
            assertNull(initial.get("baseUrl"));

            ObjectNode startParams = CliJson.newObject();
            startParams.put("port", 0);
            startParams.put("name", "StudioInboundPeer");
            startParams.put("token", "inbound-bearer-123");
            startParams.put("authMode", "bearer");
            Map<String, Object> started = manager.start(startParams);

            assertEquals(Boolean.TRUE, started.get("running"));
            assertEquals("bearer", started.get("authMode"));
            assertEquals(Boolean.TRUE, started.get("authConfigured"));
            assertFalse("Secret must never be exposed in status", started.containsKey("token"));
            assertFalse("Secret must never be exposed in status", started.containsKey("apiKey"));
            String baseUrl = String.valueOf(started.get("baseUrl"));
            assertNotNull(baseUrl);
            assertTrue("Expected default loopback 127.0.0.1 bind, got " + baseUrl, baseUrl.startsWith("http://127.0.0.1:"));
            assertTrue(String.valueOf(started.get("agentCardUrl")).endsWith("/.well-known/agent-card.json"));

            // Real A2A 1.0 client round-trip (discover + blocking + streaming)
            A2AClient client = A2AClient.bearerToken("inbound-bearer-123");
            AgentCard card = client.discover(baseUrl);
            assertEquals("StudioInboundPeer", card.getName());
            assertEquals("a2a/1.0", card.getProtocol());
            assertFalse(card.getSkills().isEmpty());

            String reply = client.sendTask(baseUrl, "check status");
            assertEquals("studio-inbound: check status", reply);

            final List<ObjectNode> streamedEvents = new ArrayList<ObjectNode>();
            client.sendStreamingTask(baseUrl, "stream test", new java.util.function.Consumer<ObjectNode>() {
                @Override
                public void accept(ObjectNode ev) {
                    streamedEvents.add(ev);
                }
            });
            assertFalse(streamedEvents.isEmpty());

            Map<String, Object> afterCalls = manager.status();
            assertEquals(Long.valueOf(2L), afterCalls.get("requestCount"));

            // Verify standalone `ai4j-cli a2a discover` and `ai4j-cli a2a send`
            A2aCommand cmd = new A2aCommand(null, Collections.<String, String>emptyMap(), new Properties(), Paths.get("."));
            ByteArrayOutputStream discoverOut = new ByteArrayOutputStream();
            ByteArrayOutputStream discoverErr = new ByteArrayOutputStream();
            int discoverExit = cmd.run(
                    Arrays.asList("discover", baseUrl, "--token", "inbound-bearer-123"),
                    new StreamsTerminalIO(new ByteArrayInputStream(new byte[0]), discoverOut, discoverErr)
            );
            assertEquals(0, discoverExit);
            assertTrue(new String(discoverOut.toByteArray(), StandardCharsets.UTF_8).contains("StudioInboundPeer"));

            ByteArrayOutputStream sendOut = new ByteArrayOutputStream();
            ByteArrayOutputStream sendErr = new ByteArrayOutputStream();
            int sendExit = cmd.run(
                    Arrays.asList("send", baseUrl, "hello", "cli", "--token", "inbound-bearer-123"),
                    new StreamsTerminalIO(new ByteArrayInputStream(new byte[0]), sendOut, sendErr)
            );
            assertEquals(0, sendExit);
            assertTrue(new String(sendOut.toByteArray(), StandardCharsets.UTF_8).contains("studio-inbound: hello cli"));

            Map<String, Object> stopped = manager.stop();
            assertEquals(Boolean.FALSE, stopped.get("running"));
            assertTrue(statusNotifications.get() >= 2);
        } finally {
            manager.close();
        }
    }

    @Test
    public void inboundA2aServerBindsLoopbackByDefaultAndFailsClosedOnMissingAuthSecret() throws Exception {
        InboundA2aServerManager manager = new InboundA2aServerManager(
                Paths.get("demo-workspace"),
                new InboundA2aServerManager.InboundPromptExecutor() {
                    @Override
                    public String execute(String input, AgentListener listener) {
                        return "ok:" + input;
                    }
                },
                null
        );
        try {
            // Default start binds loopback 127.0.0.1 (never 0.0.0.0)
            Map<String, Object> started = manager.start(CliJson.newObject());
            assertEquals("127.0.0.1", started.get("host"));
            assertTrue(String.valueOf(started.get("baseUrl")).startsWith("http://127.0.0.1:"));
            assertNotNull(manager.getBoundAddress());
            assertTrue("Socket must bind loopback address", manager.getBoundAddress().getAddress().isLoopbackAddress());
            manager.stop();

            // Fail closed on explicit authMode=bearer with blank/missing token
            ObjectNode missingBearer = CliJson.newObject();
            missingBearer.put("authMode", "bearer");
            missingBearer.put("token", "   ");
            try {
                manager.start(missingBearer);
                fail("Expected IllegalArgumentException for bearer authMode without secret");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("bearer"));
            }
            assertEquals(Boolean.FALSE, manager.status().get("running"));

            // Fail closed on explicit authMode=api-key without apiKey
            ObjectNode missingApiKey = CliJson.newObject();
            missingApiKey.put("authMode", "api-key");
            try {
                manager.start(missingApiKey);
                fail("Expected IllegalArgumentException for api-key authMode without secret");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("api-key"));
            }
            assertEquals(Boolean.FALSE, manager.status().get("running"));

            // CLI `a2a serve --auth-mode bearer` without --token fails closed with exit code 1
            A2aCommand cmd = new A2aCommand(null, Collections.<String, String>emptyMap(), new Properties(), Paths.get("."));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            int exit = cmd.run(
                    Arrays.asList("serve", "--auth-mode", "bearer"),
                    new StreamsTerminalIO(new ByteArrayInputStream(new byte[0]), out, err)
            );
            assertEquals(1, exit);
            assertTrue(new String(err.toByteArray(), StandardCharsets.UTF_8).contains("bearer"));
        } finally {
            manager.close();
        }
    }

    @Test
    public void outboundBridgePropagatesTaskFailureAndAuthErrorWithoutReexecuting() throws Exception {
        final AtomicInteger invocations = new AtomicInteger(0);
        Agent failingAgent = buildFailingAgent(invocations, "upstream boom");
        try (A2AServer server = new A2AServer(failingAgent, "127.0.0.1", 0, "FailingPeer", "Always fails", "valid-secret")) {
            server.withBearerAuthentication(server.getBaseUrl());
            assertTrue(server.getAddress().getAddress().isLoopbackAddress());

            Map<String, Object> runtime = new LinkedHashMap<String, Object>();
            runtime.put("baseUrl", server.getBaseUrl());
            runtime.put("token", "valid-secret");

            // Streaming TaskState.FAILED must throw and execute backing agent exactly once
            try {
                A2aRuntimeBridge.invoke(runtime, "trigger-stream-fail", true, null);
                fail("Expected IOException for failed streaming A2A 1.0 task");
            } catch (IOException expected) {
                assertTrue("Expected failure state in error, got: " + expected.getMessage(),
                        expected.getMessage().contains("FAILED") || expected.getMessage().contains("upstream boom"));
            }
            assertEquals("Failed streaming A2A task must not retry via SendMessage/legacy", 1, invocations.get());

            // Blocking SendMessage TaskState.FAILED must throw (never mask as success) and execute once
            invocations.set(0);
            try {
                A2aRuntimeBridge.invoke(runtime, "trigger-blocking-fail", false, null);
                fail("Expected IOException for failed blocking A2A 1.0 task");
            } catch (IOException expected) {
                assertTrue("Expected failure state in error, got: " + expected.getMessage(),
                        expected.getMessage().contains("FAILED") || expected.getMessage().contains("upstream boom"));
            }
            assertEquals("Failed blocking A2A task must execute once", 1, invocations.get());

            // HTTP 401 auth failure must propagate immediately without fallback retries
            invocations.set(0);
            Map<String, Object> badAuthRuntime = new LinkedHashMap<String, Object>();
            badAuthRuntime.put("baseUrl", server.getBaseUrl());
            badAuthRuntime.put("token", "wrong-secret");
            try {
                A2aRuntimeBridge.invoke(badAuthRuntime, "unauthorized-stream", true, null);
                fail("Expected IOException for HTTP 401");
            } catch (IOException expected) {
                assertTrue("Expected HTTP 401 error, got: " + expected.getMessage(), expected.getMessage().contains("401"));
            }
            assertEquals(0, invocations.get());
        }
    }

    @Test
    public void outboundBridgeReplacesArtifactOnNonAppendStreamingUpdate() throws Exception {
        final HttpServer mock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final int port = mock.getAddress().getPort();
        final String baseUrl = "http://127.0.0.1:" + port;
        mock.createContext("/.well-known/agent-card.json", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                byte[] body = ("{\"name\":\"StreamReplacePeer\",\"version\":\"1.0\","
                        + "\"supportedInterfaces\":[{\"url\":\"" + baseUrl
                        + "\",\"protocolBinding\":\"JSONRPC\",\"protocolVersion\":\"1.0\"}]}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            }
        });
        mock.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                String sse = "data: {\"jsonrpc\":\"2.0\",\"id\":\"1\",\"result\":{\"artifactUpdate\":{\"append\":false,\"artifact\":{\"parts\":[{\"text\":\"draft-v1\"}]}}}}\n\n"
                        + "data: {\"jsonrpc\":\"2.0\",\"id\":\"1\",\"result\":{\"artifactUpdate\":{\"append\":false,\"artifact\":{\"parts\":[{\"text\":\"final-v2\"}]}}}}\n\n"
                        + "data: {\"jsonrpc\":\"2.0\",\"id\":\"1\",\"result\":{\"statusUpdate\":{\"status\":{\"state\":\"TASK_STATE_COMPLETED\"}}}}\n\n";
                byte[] body = sse.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            }
        });
        mock.start();
        try {
            Map<String, Object> runtime = new LinkedHashMap<String, Object>();
            runtime.put("baseUrl", baseUrl);
            String out = A2aRuntimeBridge.invoke(runtime, "produce-replacement", true, null);
            assertEquals("final-v2", out);
        } finally {
            mock.stop(0);
        }
    }

    private static Agent buildFailingAgent(final AtomicInteger invocations, final String message) {
        AgentRuntime runtime = new AgentRuntime() {
            @Override
            public AgentResult run(AgentContext context, AgentRequest request) {
                invocations.incrementAndGet();
                throw new RuntimeException(message);
            }

            @Override
            public void runStream(AgentContext context, AgentRequest request, AgentListener listener) {
                invocations.incrementAndGet();
                throw new RuntimeException(message);
            }

            @Override
            public AgentResult runStreamResult(AgentContext context, AgentRequest request, AgentListener listener) {
                invocations.incrementAndGet();
                throw new RuntimeException(message);
            }
        };
        return new Agent(runtime, AgentContext.builder().memory(new InMemoryAgentMemory()).build(), new Supplier<AgentMemory>() {
            @Override
            public AgentMemory get() {
                return new InMemoryAgentMemory();
            }
        });
    }

    private static Agent buildTestAgent(final String prefix) {
        AgentRuntime runtime = new AgentRuntime() {
            @Override
            public AgentResult run(AgentContext context, AgentRequest request) {
                return AgentResult.builder().outputText(prefix + ": " + request.getInput()).steps(1).build();
            }

            @Override
            public void runStream(AgentContext context, AgentRequest request, AgentListener listener) {
                runStreamResult(context, request, listener);
            }

            @Override
            public AgentResult runStreamResult(AgentContext context, AgentRequest request, AgentListener listener) {
                String out = prefix + ": " + request.getInput();
                if (listener != null) {
                    listener.onEvent(AgentEvent.builder().type(AgentEventType.MODEL_RESPONSE).step(1).message(out).build());
                    listener.onEvent(AgentEvent.builder().type(AgentEventType.FINAL_OUTPUT).step(1).message(out).build());
                }
                return AgentResult.builder().outputText(out).steps(1).build();
            }
        };
        return new Agent(runtime, AgentContext.builder().memory(new InMemoryAgentMemory()).build(), new Supplier<AgentMemory>() {
            @Override
            public AgentMemory get() {
                return new InMemoryAgentMemory();
            }
        });
    }
}
