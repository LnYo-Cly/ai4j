package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.Agent;
import io.github.lnyocly.ai4j.agent.AgentContext;
import io.github.lnyocly.ai4j.agent.AgentRequest;
import io.github.lnyocly.ai4j.agent.AgentResult;
import io.github.lnyocly.ai4j.agent.AgentRuntime;
import io.github.lnyocly.ai4j.agent.a2a.A2AServer;
import io.github.lnyocly.ai4j.agent.a2a.A2ASkill;
import io.github.lnyocly.ai4j.agent.a2a.AgentCard;
import io.github.lnyocly.ai4j.agent.event.AgentEvent;
import io.github.lnyocly.ai4j.agent.event.AgentEventType;
import io.github.lnyocly.ai4j.agent.event.AgentListener;
import io.github.lnyocly.ai4j.agent.memory.AgentMemory;
import io.github.lnyocly.ai4j.agent.memory.InMemoryAgentMemory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Managed inbound A2A 1.0 HTTP Server lifecycle for {@code ai4j-cli} Daemon / Desktop / TUI.
 *
 * <p>Wraps {@code ai4j-a2a}'s {@link A2AServer} so external A2A peers can discover this Studio
 * workspace via {@code /.well-known/agent-card.json} and invoke it over standard A2A 1.0 JSON-RPC
 * ({@code SendMessage} / {@code SendStreamingMessage} / {@code GetTask} / {@code CancelTask}).</p>
 */
final class InboundA2aServerManager implements AutoCloseable {

    interface InboundPromptExecutor {
        String execute(String input, AgentListener listener) throws Exception;
    }

    private final Path workspacePath;
    private final InboundPromptExecutor promptExecutor;
    private final Runnable onStatusChanged;

    private final AtomicLong requestCount = new AtomicLong(0L);
    private volatile long lastRequestAt;
    private volatile String lastError;

    private static final String DEFAULT_BIND_HOST = "127.0.0.1";

    private A2AServer server;
    private String host = DEFAULT_BIND_HOST;
    private String name;
    private String description;
    private String authMode = "none";
    private boolean authConfigured;
    private boolean a2uiEnabled = true;
    private long startedAt;

    InboundA2aServerManager(Path workspacePath,
                            InboundPromptExecutor promptExecutor,
                            Runnable onStatusChanged) {
        this.workspacePath = workspacePath;
        this.promptExecutor = promptExecutor;
        this.onStatusChanged = onStatusChanged;
    }

    synchronized Map<String, Object> start(ObjectNode params) {
        boolean restart = params != null && params.path("restart").asBoolean(false);
        if (server != null) {
            if (!restart) {
                return status();
            }
            stopInternal(false);
        }

        int port = params != null && params.has("port") && params.get("port").isNumber()
                ? params.get("port").asInt(0)
                : 0;
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Invalid A2A server port: " + port);
        }

        String defaultName = defaultAgentName();
        String requestedHost = firstNonBlank(optStr(params, "host"), DEFAULT_BIND_HOST);
        String effectiveName = firstNonBlank(optStr(params, "name"), defaultName);
        String effectiveDesc = firstNonBlank(optStr(params, "description"),
                "AI4J Studio workspace A2A 1.0 agent (" + defaultName + ")");
        String bearerToken = firstNonBlank(optStr(params, "bearerToken"), optStr(params, "token"));
        String apiKey = optStr(params, "apiKey");
        String explicitAuth = optStr(params, "authMode");
        String requestedAuth = explicitAuth != null
                ? explicitAuth.toLowerCase(Locale.ROOT)
                : (bearerToken != null ? "bearer" : (apiKey != null ? "api-key" : "none"));
        String secret;
        if ("none".equals(requestedAuth)) {
            secret = null;
        } else if ("bearer".equals(requestedAuth)) {
            secret = firstNonBlank(bearerToken, apiKey);
            if (secret == null) {
                throw new IllegalArgumentException("A2A authMode 'bearer' requires a non-empty token or bearerToken");
            }
        } else if ("api-key".equals(requestedAuth)) {
            secret = firstNonBlank(apiKey, bearerToken);
            if (secret == null) {
                throw new IllegalArgumentException("A2A authMode 'api-key' requires a non-empty apiKey");
            }
        } else {
            throw new IllegalArgumentException("Unsupported A2A authMode: " + requestedAuth
                    + " (expected none, bearer, or api-key)");
        }
        boolean enableA2ui = params == null || !params.has("a2uiEnabled") || params.path("a2uiEnabled").asBoolean(true);

        Agent backingAgent = buildInboundAgent(effectiveName);
        try {
            A2AServer created = new A2AServer(backingAgent, requestedHost, port, effectiveName, effectiveDesc, secret);
            if (secret != null && "bearer".equals(requestedAuth)) {
                created.withBearerAuthentication(created.getBaseUrl());
            }
            created.withCapabilities("coding", "workspace", "subagent", "team-orchestration", "streaming");
            if (enableA2ui) {
                created.withA2uiSupport();
            }
            applySkills(created, params);

            this.server = created;
            this.host = requestedHost;
            this.name = effectiveName;
            this.description = effectiveDesc;
            this.authConfigured = secret != null;
            this.authMode = requestedAuth;
            this.a2uiEnabled = enableA2ui;
            this.startedAt = System.currentTimeMillis();
            this.lastError = null;
            notifyChanged();
            return status();
        } catch (IOException ex) {
            this.lastError = safeErr(ex);
            throw new IllegalStateException("Failed to start inbound A2A server: " + safeErr(ex), ex);
        }
    }

    synchronized Map<String, Object> stop() {
        stopInternal(true);
        return status();
    }

    synchronized Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        boolean running = server != null;
        out.put("running", Boolean.valueOf(running));
        out.put("protocol", "a2a/1.0");
        out.put("name", running ? name : defaultAgentName());
        out.put("description", running ? description : ("AI4J Studio workspace A2A 1.0 agent (" + defaultAgentName() + ")"));
        out.put("authMode", running ? authMode : "none");
        out.put("authConfigured", Boolean.valueOf(running && authConfigured));
        out.put("a2uiEnabled", Boolean.valueOf(a2uiEnabled));
        out.put("requestCount", Long.valueOf(requestCount.get()));
        if (lastRequestAt > 0L) {
            out.put("lastRequestAt", Long.valueOf(lastRequestAt));
        }
        if (lastError != null) {
            out.put("lastError", lastError);
        }
        if (running) {
            String baseUrl = server.getBaseUrl();
            out.put("host", host);
            out.put("port", Integer.valueOf(server.getPort()));
            out.put("baseUrl", baseUrl);
            out.put("agentCardUrl", baseUrl + "/.well-known/agent-card.json");
            out.put("legacyCardUrl", baseUrl + "/.well-known/agent.json");
            out.put("startedAt", Long.valueOf(startedAt));
            out.put("skills", extractSkills(server.getAgentCard()));
        } else {
            out.put("host", DEFAULT_BIND_HOST);
            out.put("port", null);
            out.put("baseUrl", null);
            out.put("agentCardUrl", null);
            out.put("legacyCardUrl", null);
            out.put("skills", Collections.emptyList());
        }
        return out;
    }

    synchronized InetSocketAddress getBoundAddress() {
        return server == null ? null : server.getAddress();
    }

    @Override
    public synchronized void close() {
        stopInternal(false);
    }

    private void stopInternal(boolean emitNotification) {
        if (server != null) {
            try {
                server.close();
            } catch (RuntimeException ignored) {
            }
            server = null;
            startedAt = 0L;
            authConfigured = false;
            authMode = "none";
            if (emitNotification) {
                notifyChanged();
            }
        }
    }

    private Agent buildInboundAgent(final String agentName) {
        AgentRuntime runtime = new AgentRuntime() {
            @Override
            public AgentResult run(AgentContext context, AgentRequest request) throws Exception {
                return executeInbound(request, null);
            }

            @Override
            public void runStream(AgentContext context, AgentRequest request, AgentListener listener) throws Exception {
                executeInbound(request, listener);
            }

            @Override
            public AgentResult runStreamResult(AgentContext context, AgentRequest request, AgentListener listener) throws Exception {
                return executeInbound(request, listener);
            }

            private AgentResult executeInbound(AgentRequest request, AgentListener listener) throws Exception {
                String input = request == null || request.getInput() == null ? "" : String.valueOf(request.getInput());
                requestCount.incrementAndGet();
                lastRequestAt = System.currentTimeMillis();
                try {
                    if (promptExecutor == null) {
                        throw new IllegalStateException("Inbound A2A executor is not configured");
                    }
                    String output = promptExecutor.execute(input, listener);
                    String safeOutput = output == null ? "" : output;
                    if (listener != null) {
                        listener.onEvent(AgentEvent.builder()
                                .type(AgentEventType.MODEL_RESPONSE)
                                .step(1)
                                .message(safeOutput)
                                .build());
                        listener.onEvent(AgentEvent.builder()
                                .type(AgentEventType.FINAL_OUTPUT)
                                .step(1)
                                .message(safeOutput)
                                .build());
                    }
                    return AgentResult.builder()
                            .outputText(safeOutput)
                            .steps(1)
                            .build();
                } catch (Exception ex) {
                    lastError = safeErr(ex);
                    if (listener != null) {
                        listener.onEvent(AgentEvent.builder()
                                .type(AgentEventType.ERROR)
                                .step(1)
                                .message(safeErr(ex))
                                .build());
                    }
                    throw ex;
                }
            }
        };
        AgentContext ctx = AgentContext.builder()
                .memory(new InMemoryAgentMemory())
                .systemPrompt("AI4J Studio inbound A2A 1.0 agent: " + agentName)
                .build();
        return new Agent(runtime, ctx, new Supplier<AgentMemory>() {
            @Override
            public AgentMemory get() {
                return new InMemoryAgentMemory();
            }
        });
    }

    private static void applySkills(A2AServer target, ObjectNode params) {
        boolean addedCustom = false;
        if (params != null && params.has("skills") && params.get("skills").isArray()) {
            ArrayNode arr = (ArrayNode) params.get("skills");
            for (int i = 0; i < arr.size(); i++) {
                JsonNode node = arr.get(i);
                if (node == null || node.isNull()) {
                    continue;
                }
                if (node.isTextual()) {
                    String s = safeTrim(node.asText(null));
                    if (s != null) {
                        target.withSkill(s, s);
                        addedCustom = true;
                    }
                } else if (node.isObject()) {
                    String sName = safeTrim(node.path("name").asText(null));
                    String sDesc = safeTrim(node.path("description").asText(null));
                    if (sName != null) {
                        target.withSkill(sName, sDesc == null ? sName : sDesc);
                        addedCustom = true;
                    }
                }
            }
        }
        if (!addedCustom) {
            target.withSkill("workspace-assistant", "Answer questions and inspect files in the active workspace");
            target.withSkill("subagent-delegation", "Delegate focused research and verification tasks");
            target.withSkill("team-orchestration", "Run multi-role AgentTeam collaboration and synthesis");
        }
    }

    private static List<Map<String, Object>> extractSkills(AgentCard card) {
        if (card == null || card.getSkills() == null || card.getSkills().isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (A2ASkill skill : card.getSkills()) {
            if (skill == null) continue;
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            if (safeTrim(skill.getId()) != null) item.put("id", skill.getId().trim());
            if (safeTrim(skill.getName()) != null) item.put("name", skill.getName().trim());
            if (safeTrim(skill.getDescription()) != null) item.put("description", skill.getDescription().trim());
            if (!item.isEmpty()) out.add(item);
        }
        return out;
    }

    private String defaultAgentName() {
        Path fileName = workspacePath == null ? null : workspacePath.getFileName();
        if (fileName != null) {
            return "ai4j-studio-" + fileName.toString();
        }
        return "ai4j-studio";
    }

    private void notifyChanged() {
        if (onStatusChanged != null) {
            try {
                onStatusChanged.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static String optStr(ObjectNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        return safeTrim(node.get(field).asText(null));
    }

    private static String safeTrim(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            String t = safeTrim(v);
            if (t != null) return t;
        }
        return null;
    }

    private static String safeErr(Throwable ex) {
        if (ex == null) return "unknown error";
        String m = ex.getMessage();
        return m == null || m.trim().isEmpty() ? ex.getClass().getSimpleName() : m.trim();
    }
}
