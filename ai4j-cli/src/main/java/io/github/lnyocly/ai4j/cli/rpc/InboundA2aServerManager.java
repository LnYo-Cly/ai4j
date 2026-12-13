package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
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
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.peer.A2aPayloadIntegrityGuard;
import io.github.lnyocly.ai4j.harness.peer.ScopedA2ABridgeToken;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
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
    static final String HEADER_PAYLOAD_DIGEST = "X-A2A-Payload-Digest";

    static final class ServiceRouteConfig {
        final String serviceId;
        final String name;
        final String executionHost;
        final List<String> allowedTools;
        final String scopedTokenSecret;
        final String expectedSourceTenant;
        final String expectedTargetTenant;
        final String requiredScope;
        final InboundPromptExecutor executor;

        ServiceRouteConfig(String serviceId,
                           String name,
                           String executionHost,
                           List<String> allowedTools,
                           String scopedTokenSecret,
                           String expectedSourceTenant,
                           String expectedTargetTenant,
                           String requiredScope,
                           InboundPromptExecutor executor) {
            if (serviceId == null || serviceId.trim().isEmpty()) {
                throw new IllegalArgumentException("serviceId is required");
            }
            this.serviceId = serviceId.trim();
            this.name = name == null || name.trim().isEmpty() ? this.serviceId : name.trim();
            this.executionHost = executionHost == null || executionHost.trim().isEmpty()
                    ? DEFAULT_BIND_HOST : executionHost.trim();
            List<String> cleanTools = new ArrayList<String>();
            if (allowedTools != null) {
                for (String tool : allowedTools) {
                    String trimmed = safeTrim(tool);
                    if (trimmed != null) {
                        if (A2aPayloadIntegrityGuard.isForbiddenWriteTool(trimmed)) {
                            throw new IllegalArgumentException(
                                    A2aPayloadIntegrityGuard.ERROR_CAPABILITY_FORBIDDEN
                                            + ": write tool cannot be registered in read-only allowlist: " + trimmed);
                        }
                        cleanTools.add(trimmed);
                    }
                }
            }
            this.allowedTools = Collections.unmodifiableList(cleanTools);
            this.scopedTokenSecret = safeTrim(scopedTokenSecret);
            this.expectedSourceTenant = safeTrim(expectedSourceTenant);
            this.expectedTargetTenant = safeTrim(expectedTargetTenant);
            this.requiredScope = safeTrim(requiredScope);
            this.executor = executor;
        }
    }

    private final ConcurrentMap<String, ServiceRouteConfig> serviceRoutes =
            new ConcurrentHashMap<String, ServiceRouteConfig>();

    private A2AServer server;
    private HttpServer serviceMuxServer;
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
        String requestedHost = A2aPayloadIntegrityGuard.requireLoopbackBindHost(optStr(params, "host"));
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

            HttpServer mux;
            try {
                mux = startServiceMultiplexer(requestedHost);
            } catch (IOException | RuntimeException ex) {
                try {
                    created.close();
                } catch (RuntimeException ignored) {
                }
                throw ex;
            }
            this.server = created;
            this.serviceMuxServer = mux;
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

    synchronized Map<String, Object> registerService(ServiceRouteConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("ServiceRouteConfig is required");
        }
        serviceRoutes.put(config.serviceId, config);
        return toServiceRouteMap(config);
    }

    synchronized boolean unregisterService(String serviceId) {
        String id = safeTrim(serviceId);
        return id != null && serviceRoutes.remove(id) != null;
    }

    synchronized String getMultiplexerBaseUrl() {
        if (serviceMuxServer == null) {
            return null;
        }
        String formattedHost = host != null && host.contains(":") && !host.startsWith("[")
                ? "[" + host + "]"
                : host;
        return "http://" + formattedHost + ":" + serviceMuxServer.getAddress().getPort();
    }

    synchronized String getServiceInvokeUrl(String serviceId) {
        String base = getMultiplexerBaseUrl();
        return base == null ? null : base + "/a2a/services/" + serviceId + "/invoke";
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
        out.put("loopbackOnly", Boolean.TRUE);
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
            out.put("multiplexerBaseUrl", getMultiplexerBaseUrl());
            out.put("services", listServiceRouteMaps());
            out.put("startedAt", Long.valueOf(startedAt));
            out.put("skills", extractSkills(server.getAgentCard()));
        } else {
            out.put("host", DEFAULT_BIND_HOST);
            out.put("port", null);
            out.put("baseUrl", null);
            out.put("agentCardUrl", null);
            out.put("legacyCardUrl", null);
            out.put("multiplexerBaseUrl", null);
            out.put("services", listServiceRouteMaps());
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
        if (serviceMuxServer != null) {
            try {
                serviceMuxServer.stop(0);
            } catch (RuntimeException ignored) {
            }
            serviceMuxServer = null;
        }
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

    private HttpServer startServiceMultiplexer(String bindHost) throws IOException {
        String loopbackHost = A2aPayloadIntegrityGuard.requireLoopbackBindHost(bindHost);
        HttpServer mux = HttpServer.create(new InetSocketAddress(loopbackHost, 0), 0);
        mux.createContext("/a2a/services/", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                handleServiceMuxRequest(exchange);
            }
        });
        mux.start();
        return mux;
    }

    private void handleServiceMuxRequest(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            String prefix = "/a2a/services/";
            if (path == null || !path.startsWith(prefix)) {
                sendJson(exchange, 404, errorMap("SERVICE_NOT_FOUND", "Unknown A2A service path"));
                return;
            }
            String remainder = path.substring(prefix.length());
            int slash = remainder.indexOf('/');
            String serviceId = slash >= 0 ? remainder.substring(0, slash) : remainder;
            String subPath = slash >= 0 ? remainder.substring(slash) : "";
            ServiceRouteConfig route = serviceRoutes.get(serviceId);
            if (route == null) {
                sendJson(exchange, 404, errorMap(A2aPayloadIntegrityGuard.ERROR_SERVICE_NOT_FOUND,
                        "A2A service not registered: " + serviceId));
                return;
            }

            String method = exchange.getRequestMethod();
            if ("GET".equalsIgnoreCase(method) && ("/card".equals(subPath) || "/.well-known/agent-card.json".equals(subPath))) {
                sendJson(exchange, 200, toServiceRouteMap(route));
                return;
            }
            if (!"POST".equalsIgnoreCase(method)) {
                sendJson(exchange, 405, errorMap("METHOD_NOT_ALLOWED", "Method not allowed: " + method));
                return;
            }

            // 1. Verify ScopedA2ABridgeToken when configured on the service route.
            if (route.scopedTokenSecret != null) {
                String authHeader = exchange.getRequestHeaders().getFirst("Authorization");
                String bearer = extractBearer(authHeader);
                try {
                    ScopedA2ABridgeToken.verify(
                            bearer,
                            route.scopedTokenSecret,
                            route.expectedSourceTenant,
                            route.expectedTargetTenant,
                            route.requiredScope,
                            System.currentTimeMillis());
                } catch (HarnessAuthorizationException ex) {
                    String code = ex.getErrorCode() == null
                            ? ScopedA2ABridgeToken.ERROR_TOKEN_INVALID : ex.getErrorCode();
                    int status = ScopedA2ABridgeToken.ERROR_TOKEN_SCOPE_DENIED.equals(code) ? 403 : 401;
                    sendJson(exchange, status, errorMap(code, ex.getMessage()));
                    return;
                }
            }

            // 2. Read exact received bytes and verify SHA-256 payload digest (T21).
            byte[] rawBytes = readAllBytes(exchange.getRequestBody());
            String headerDigest = safeTrim(exchange.getRequestHeaders().getFirst(HEADER_PAYLOAD_DIGEST));
            String rawText = new String(rawBytes, StandardCharsets.UTF_8);
            ObjectNode jsonBody = CliJson.parseObject(rawText);
            String bodyDigest = jsonBody == null ? null : optStr(jsonBody, "payloadDigest");
            boolean verified = false;
            if (headerDigest != null) {
                if (!A2aPayloadIntegrityGuard.verifyPayloadDigest(rawBytes, headerDigest)) {
                    sendJson(exchange, 400, errorMap(A2aPayloadIntegrityGuard.ERROR_PAYLOAD_DIGEST_MISMATCH,
                            "X-A2A-Payload-Digest does not match exact received payload bytes"));
                    return;
                }
                verified = true;
            }
            if (bodyDigest != null) {
                String frozenField = jsonBody.has("frozenPayload") && !jsonBody.get("frozenPayload").isNull()
                        ? jsonBody.get("frozenPayload").asText("") : rawText;
                if (!A2aPayloadIntegrityGuard.verifyPayloadDigest(frozenField.getBytes(StandardCharsets.UTF_8), bodyDigest)) {
                    sendJson(exchange, 400, errorMap(A2aPayloadIntegrityGuard.ERROR_PAYLOAD_DIGEST_MISMATCH,
                            "payloadDigest does not match exact frozenPayload bytes"));
                    return;
                }
                verified = true;
            }
            if (!verified) {
                sendJson(exchange, 400, errorMap(A2aPayloadIntegrityGuard.ERROR_PAYLOAD_DIGEST_MISMATCH,
                        "SHA-256 payload digest header or payloadDigest field is required"));
                return;
            }

            // 3. Enforce read-only allowedTools allowlist (T21).
            List<String> requestedTools = extractRequestedTools(jsonBody);
            for (String tool : requestedTools) {
                if (!A2aPayloadIntegrityGuard.isToolPermitted(tool, route.allowedTools)) {
                    Map<String, Object> err = errorMap(A2aPayloadIntegrityGuard.ERROR_CAPABILITY_FORBIDDEN,
                            "Tool '" + tool + "' is forbidden by service read-only allowlist");
                    err.put("forbiddenTool", tool);
                    sendJson(exchange, 403, err);
                    return;
                }
            }

            // 4. Execute bound service executor with the verified frozen payload.
            String promptInput = jsonBody != null && jsonBody.has("frozenPayload") && !jsonBody.get("frozenPayload").isNull()
                    ? jsonBody.get("frozenPayload").asText("") : rawText;
            InboundPromptExecutor exec = route.executor != null ? route.executor : promptExecutor;
            requestCount.incrementAndGet();
            lastRequestAt = System.currentTimeMillis();
            String output = exec != null ? exec.execute(promptInput, null) : "";
            Map<String, Object> resp = new LinkedHashMap<String, Object>();
            resp.put("ok", Boolean.TRUE);
            resp.put("serviceId", route.serviceId);
            resp.put("status", "COMPLETED");
            resp.put("payloadDigest", headerDigest != null ? headerDigest : bodyDigest);
            resp.put("parentTaskAutoCompleted", Boolean.FALSE);
            resp.put("output", output == null ? "" : output);
            sendJson(exchange, 200, resp);
        } catch (Exception ex) {
            lastError = safeErr(ex);
            sendJson(exchange, 500, errorMap("INTERNAL_ERROR", safeErr(ex)));
        }
    }

    private List<Map<String, Object>> listServiceRouteMaps() {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(serviceRoutes.size());
        for (ServiceRouteConfig cfg : serviceRoutes.values()) {
            list.add(toServiceRouteMap(cfg));
        }
        return list;
    }

    private Map<String, Object> toServiceRouteMap(ServiceRouteConfig cfg) {
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put("serviceId", cfg.serviceId);
        item.put("name", cfg.name);
        item.put("executionHost", cfg.executionHost);
        item.put("allowedTools", new ArrayList<String>(cfg.allowedTools));
        item.put("loopbackOnly", Boolean.TRUE);
        item.put("routePrefix", "/a2a/services/" + cfg.serviceId);
        String invokeUrl = getServiceInvokeUrl(cfg.serviceId);
        if (invokeUrl != null) {
            item.put("invokeUrl", invokeUrl);
        }
        return item;
    }

    private static List<String> extractRequestedTools(ObjectNode body) {
        if (body == null) {
            return Collections.emptyList();
        }
        List<String> tools = new ArrayList<String>();
        collectToolField(body.get("requestedTools"), tools);
        collectToolField(body.get("tool"), tools);
        JsonNode params = body.get("params");
        if (params != null && params.isObject()) {
            collectToolField(params.get("requestedTools"), tools);
            collectToolField(params.get("tool"), tools);
        }
        return tools;
    }

    private static void collectToolField(JsonNode node, List<String> out) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isTextual()) {
            String t = safeTrim(node.asText(null));
            if (t != null) out.add(t);
        } else if (node.isArray()) {
            for (JsonNode item : node) {
                if (item != null && !item.isNull()) {
                    String t = safeTrim(item.asText(null));
                    if (t != null) out.add(t);
                }
            }
        }
    }

    private static String extractBearer(String header) {
        String trimmed = safeTrim(header);
        if (trimmed == null) return null;
        if (trimmed.length() > 7 && trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return safeTrim(trimmed.substring(7));
        }
        return null;
    }

    private static byte[] readAllBytes(InputStream in) throws IOException {
        if (in == null) return new byte[0];
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    private static Map<String, Object> errorMap(String code, String message) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("ok", Boolean.FALSE);
        map.put("errorCode", code);
        map.put("error", message == null ? code : message);
        return map;
    }

    private static void sendJson(HttpExchange exchange, int status, Map<String, Object> body) throws IOException {
        byte[] bytes = CliJson.toJson(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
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
