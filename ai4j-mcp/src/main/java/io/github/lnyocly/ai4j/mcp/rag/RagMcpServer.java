package io.github.lnyocly.ai4j.mcp.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.mcp.entity.McpError;
import io.github.lnyocly.ai4j.mcp.entity.McpMessage;
import io.github.lnyocly.ai4j.mcp.entity.McpResponse;
import io.github.lnyocly.ai4j.mcp.server.McpAuthProvider;
import io.github.lnyocly.ai4j.mcp.server.McpHttpServerSupport;
import io.github.lnyocly.ai4j.mcp.server.McpServer;
import io.github.lnyocly.ai4j.mcp.util.McpMessageCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Ergonomic {@link McpServer} transport and authentication bridge for mounting
 * {@link RagMcpServerAdapter} onto enterprise HTTP (Spring MVC, Netty, Servlet, or built-in
 * {@link HttpServer}) and Stdio MCP hosts.
 *
 * <p>Supports three usage styles:</p>
 * <ol>
 *   <li><b>Framework bridge (Spring MVC / WebFlux / Netty):</b> invoke
 *       {@link #handleJsonRpc(String, Map)} or
 *       {@link #handleJsonRpc(String, RagMcpServerAdapter.McpRequestContext)} directly from any
 *       HTTP controller or message handler.</li>
 *   <li><b>Embedded HTTP server:</b> configure {@link Builder#http(int)} or
 *       {@link Builder#http(String, int)} and call {@link #start()} / {@link #stop()}.</li>
 *   <li><b>Stdio transport:</b> configure {@link Builder#stdio()} (or custom streams) or invoke
 *       {@link #serveStdio(InputStream, OutputStream, RagMcpServerAdapter.McpRequestContext)}.</li>
 * </ol>
 */
public class RagMcpServer implements McpServer {

    private static final Logger log = LoggerFactory.getLogger(RagMcpServer.class);

    public static final int JSON_RPC_UNAUTHORIZED_CODE = -32001;
    public static final String DEFAULT_TENANT_HEADER = "X-Tenant-Id";
    public static final String DEFAULT_ROLES_HEADER = "X-Roles";
    public static final String DEFAULT_PRINCIPAL_HEADER = "X-Principal";
    public static final String DEFAULT_HOST = "127.0.0.1";
    public static final String DEFAULT_ENDPOINT_PATH = "/mcp";
    public static final String ATTR_AUTHENTICATED_CONTEXT = "ai4j.mcp.authenticatedContext";
    public static final String ATTR_AUTHENTICATED_PRINCIPAL = "ai4j.mcp.authenticatedPrincipal";
    public static final String ATTR_AUTHENTICATED_TENANT_ID = "ai4j.mcp.authenticatedTenantId";
    public static final String ATTR_AUTHENTICATED_ROLES = "ai4j.mcp.authenticatedRoles";

    /**
     * Optional custom resolver mapping inbound request headers into a trusted server-side
     * {@link RagMcpServerAdapter.McpRequestContext}.
     */
    @FunctionalInterface
    public interface RequestContextResolver {
        RagMcpServerAdapter.McpRequestContext resolve(Map<String, String> headers);
    }

    private final RagMcpServerAdapter adapter;
    private final McpAuthProvider authProvider;
    private final boolean trustIdentityHeaders;
    private final String tenantHeader;
    private final String rolesHeader;
    private final String principalHeader;
    private final RequestContextResolver requestContextResolver;
    private final String host;
    private final int configuredPort;
    private final String endpointPath;
    private final String corsAllowedOrigin;
    private final boolean stdioEnabled;
    private final InputStream stdioInput;
    private final OutputStream stdioOutput;
    private final RagMcpServerAdapter.McpRequestContext stdioRequestContext;

    private final Object lifecycleLock = new Object();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger boundPort = new AtomicInteger(-1);
    private HttpServer httpServer;
    private ExecutorService httpExecutor;

    public RagMcpServer(RagMcpServerAdapter adapter) {
        this(builder(adapter));
    }

    public RagMcpServer(RagMcpServerAdapter adapter, McpAuthProvider authProvider) {
        this(builder(adapter).authProvider(authProvider));
    }

    private RagMcpServer(Builder builder) {
        if (builder.adapter == null) {
            throw new IllegalArgumentException("adapter is required");
        }
        this.adapter = builder.adapter;
        this.authProvider = builder.authProvider;
        this.trustIdentityHeaders = builder.trustIdentityHeaders;
        this.tenantHeader = isBlank(builder.tenantHeader) ? DEFAULT_TENANT_HEADER : builder.tenantHeader.trim();
        this.rolesHeader = isBlank(builder.rolesHeader) ? DEFAULT_ROLES_HEADER : builder.rolesHeader.trim();
        this.principalHeader = isBlank(builder.principalHeader) ? DEFAULT_PRINCIPAL_HEADER : builder.principalHeader.trim();
        this.requestContextResolver = builder.requestContextResolver;
        this.host = isBlank(builder.host) ? DEFAULT_HOST : builder.host.trim();
        this.configuredPort = builder.port;
        this.endpointPath = normalizePath(builder.endpointPath);
        this.corsAllowedOrigin = builder.corsAllowedOrigin;
        this.stdioEnabled = builder.stdioEnabled;
        this.stdioInput = builder.stdioInput;
        this.stdioOutput = builder.stdioOutput;
        this.stdioRequestContext = builder.stdioRequestContext == null
                ? RagMcpServerAdapter.McpRequestContext.empty()
                : builder.stdioRequestContext;
    }

    public static Builder builder(RagMcpServerAdapter adapter) {
        return new Builder(adapter);
    }

    /**
     * Convenience helper constructing a trusted server-side {@link RagMcpServerAdapter.McpRequestContext}
     * from HTTP headers in a single call.
     */
    public static RagMcpServerAdapter.McpRequestContext fromHeaders(Map<String, String> headers,
                                                                    String tenantHeader,
                                                                    String rolesHeader) {
        return RagMcpServerAdapter.McpRequestContext.fromHeaders(headers, tenantHeader, rolesHeader);
    }

    public RagMcpServerAdapter getAdapter() {
        return adapter;
    }

    /** Returns the bound HTTP port when running in embedded HTTP mode, or {@code -1} otherwise. */
    public int getBoundPort() {
        return boundPort.get();
    }

    @Override
    public CompletableFuture<Void> start() {
        if (configuredPort >= 0) {
            return CompletableFuture.runAsync(new Runnable() {
                @Override
                public void run() {
                    startHttpServer();
                }
            });
        }
        if (stdioEnabled) {
            return CompletableFuture.runAsync(new Runnable() {
                @Override
                public void run() {
                    if (running.compareAndSet(false, true)) {
                        InputStream in = stdioInput != null ? stdioInput : System.in;
                        OutputStream out = stdioOutput != null ? stdioOutput : System.out;
                        try {
                            serveStdioLoop(in, out, stdioRequestContext, true);
                        } catch (IOException e) {
                            running.set(false);
                            throw new RuntimeException("Failed to serve RAG MCP stdio transport", e);
                        }
                    }
                }
            });
        }
        running.set(true);
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<Void> stop() {
        return CompletableFuture.runAsync(new Runnable() {
            @Override
            public void run() {
                synchronized (lifecycleLock) {
                    running.set(false);
                    if (httpServer != null) {
                        httpServer.stop(0);
                        httpServer = null;
                    }
                    if (httpExecutor != null) {
                        httpExecutor.shutdownNow();
                        httpExecutor = null;
                    }
                    boundPort.set(-1);
                }
            }
        });
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public String getServerInfo() {
        return getServerName() + " v" + getServerVersion() + " (" + transportLabel() + ")";
    }

    @Override
    public String getServerName() {
        return adapter.getServerName();
    }

    @Override
    public String getServerVersion() {
        return adapter.getServerVersion();
    }

    /**
     * Handles a raw JSON-RPC 2.0 request string using an already-authenticated server-side
     * {@link RagMcpServerAdapter.McpRequestContext} and returns the serialized JSON-RPC 2.0 response.
     *
     * @return serialized JSON-RPC 2.0 response string, or {@code null} for JSON-RPC notifications
     */
    public String handleJsonRpc(String rawJson, RagMcpServerAdapter.McpRequestContext context) {
        if (isBlank(rawJson)) {
            return JsonCodec.toJson(createErrorResponse(null, -32700, "Parse error: empty request"));
        }
        McpMessage message;
        try {
            message = McpMessageCodec.parseMessage(rawJson);
        } catch (Exception e) {
            return JsonCodec.toJson(createErrorResponse(null, -32700, "Parse error: " + e.getMessage()));
        }
        if (message.isNotification()) {
            return null;
        }
        RagMcpServerAdapter.McpRequestContext effectiveContext = context == null
                ? RagMcpServerAdapter.McpRequestContext.empty()
                : context;
        McpMessage response = adapter.handleMessage(message, effectiveContext);
        return JsonCodec.toJson(response);
    }

    /**
     * Handles a raw JSON-RPC 2.0 request string with inbound HTTP headers. When an
     * {@link McpAuthProvider} is configured, validates the headers via
     * {@link McpAuthProvider#authenticate(HttpExchange)} before dispatching and rejects
     * unauthorized requests with JSON-RPC error code {@code -32001}.
     *
     * @return serialized JSON-RPC 2.0 response string, or {@code null} for JSON-RPC notifications
     */
    public String handleJsonRpc(String rawJson, Map<String, String> headers) {
        Map<String, String> safeHeaders = headers == null ? Collections.<String, String>emptyMap() : headers;
        HeaderOnlyHttpExchange syntheticExchange = null;
        if (authProvider != null) {
            syntheticExchange = new HeaderOnlyHttpExchange(safeHeaders, endpointPath);
            if (!authProvider.authenticate(syntheticExchange)) {
                Object requestId = extractRequestIdBestEffort(rawJson);
                return JsonCodec.toJson(createErrorResponse(
                        requestId, JSON_RPC_UNAUTHORIZED_CODE, "Unauthorized"));
            }
        }
        RagMcpServerAdapter.McpRequestContext context = resolveRequestContext(syntheticExchange, safeHeaders);
        return handleJsonRpc(rawJson, context);
    }

    /**
     * Processes newline-delimited JSON-RPC 2.0 messages from {@code input} and writes serialized
     * responses to {@code output} until EOF.
     */
    public void serveStdio(InputStream input,
                           OutputStream output,
                           RagMcpServerAdapter.McpRequestContext defaultContext) throws IOException {
        if (input == null || output == null) {
            throw new IllegalArgumentException("input and output streams are required");
        }
        serveStdioLoop(input, output, defaultContext, false);
    }

    private void serveStdioLoop(InputStream input,
                                OutputStream output,
                                RagMcpServerAdapter.McpRequestContext defaultContext,
                                boolean checkRunningFlag) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        PrintWriter writer = new PrintWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8), true);
        String line;
        while ((!checkRunningFlag || running.get()) && (line = reader.readLine()) != null) {
            if (isBlank(line)) {
                continue;
            }
            String responseJson = handleJsonRpc(line, defaultContext);
            if (responseJson != null) {
                writer.println(responseJson);
                writer.flush();
            }
        }
    }

    private void startHttpServer() {
        synchronized (lifecycleLock) {
            if (running.get()) {
                return;
            }
            try {
                HttpServer server = HttpServer.create(new InetSocketAddress(host, configuredPort), 0);
                ExecutorService executor = Executors.newCachedThreadPool();
                server.setExecutor(executor);
                server.createContext(endpointPath, new RagMcpHttpHandler());
                server.createContext("/health", new HealthHandler());
                server.start();
                this.httpServer = server;
                this.httpExecutor = executor;
                this.boundPort.set(server.getAddress().getPort());
                this.running.set(true);
                log.info("Started RAG MCP HTTP server: {} on http://{}:{}{}",
                        getServerInfo(), host, Integer.valueOf(this.boundPort.get()), endpointPath);
            } catch (IOException e) {
                throw new RuntimeException("Failed to start RAG MCP HTTP server", e);
            }
        }
    }

    private RagMcpServerAdapter.McpRequestContext resolveRequestContext(HttpExchange exchange,
                                                                        Map<String, String> headers) {
        Map<String, String> effectiveHeaders = (authProvider != null && !trustIdentityHeaders)
                ? stripIdentityHeaders(headers)
                : copyHeaders(headers);
        if (requestContextResolver != null) {
            RagMcpServerAdapter.McpRequestContext resolved = requestContextResolver.resolve(effectiveHeaders);
            return resolved == null ? RagMcpServerAdapter.McpRequestContext.empty() : resolved;
        }
        if (authProvider == null) {
            return RagMcpServerAdapter.McpRequestContext.fromHeaders(
                    effectiveHeaders, tenantHeader, rolesHeader, principalHeader);
        }

        if (exchange != null) {
            Object attrCtx = exchange.getAttribute(ATTR_AUTHENTICATED_CONTEXT);
            if (attrCtx instanceof RagMcpServerAdapter.McpRequestContext) {
                RagMcpServerAdapter.McpRequestContext trusted = (RagMcpServerAdapter.McpRequestContext) attrCtx;
                if (trusted.getHeaders() == null || trusted.getHeaders().isEmpty()) {
                    return trusted.toBuilder().headers(effectiveHeaders).build();
                }
                return trusted;
            }
        }

        String authPrincipal = resolveAuthenticatedPrincipal(exchange);
        String authTenantId = resolveAuthenticatedString(exchange, ATTR_AUTHENTICATED_TENANT_ID);
        List<String> authRoles = resolveAuthenticatedRoles(exchange);

        if (trustIdentityHeaders) {
            RagMcpServerAdapter.McpRequestContext fromHdr = RagMcpServerAdapter.McpRequestContext.fromHeaders(
                    effectiveHeaders, tenantHeader, rolesHeader, principalHeader);
            String resolvedPrincipal = !isBlank(authPrincipal)
                    ? authPrincipal
                    : (!isBlank(fromHdr.getPrincipal()) ? fromHdr.getPrincipal() : "authenticated");
            String resolvedTenant = !isBlank(authTenantId) ? authTenantId : fromHdr.getTenantId();
            List<String> resolvedRoles = !authRoles.isEmpty() ? authRoles : fromHdr.getRoles();
            return fromHdr.toBuilder()
                    .principal(resolvedPrincipal)
                    .tenantId(resolvedTenant)
                    .roles(resolvedRoles)
                    .build();
        }

        // Default secure behavior when authProvider is configured: ignore raw client identity headers
        // and derive identity strictly from the authenticated exchange principal/attributes.
        return RagMcpServerAdapter.McpRequestContext.builder()
                .principal(isBlank(authPrincipal) ? "authenticated" : authPrincipal)
                .tenantId(authTenantId)
                .roles(authRoles)
                .headers(effectiveHeaders)
                .build();
    }

    private Map<String, String> stripIdentityHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> sanitized = new LinkedHashMap<String, String>();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String key = entry.getKey();
            if (key == null || entry.getValue() == null) {
                continue;
            }
            if (key.equalsIgnoreCase(tenantHeader)
                    || key.equalsIgnoreCase(rolesHeader)
                    || key.equalsIgnoreCase(principalHeader)) {
                continue;
            }
            sanitized.put(key, entry.getValue());
        }
        return Collections.unmodifiableMap(sanitized);
    }

    private static Map<String, String> copyHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> copy = new LinkedHashMap<String, String>();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                copy.put(entry.getKey(), entry.getValue());
            }
        }
        return Collections.unmodifiableMap(copy);
    }

    private static String resolveAuthenticatedPrincipal(HttpExchange exchange) {
        String attr = resolveAuthenticatedString(exchange, ATTR_AUTHENTICATED_PRINCIPAL);
        if (attr != null) {
            return attr;
        }
        if (exchange != null && exchange.getPrincipal() != null) {
            String name = exchange.getPrincipal().getName();
            if (!isBlank(name)) {
                return name.trim();
            }
        }
        return null;
    }

    private static String resolveAuthenticatedString(HttpExchange exchange, String attributeName) {
        if (exchange == null || isBlank(attributeName)) {
            return null;
        }
        Object raw = exchange.getAttribute(attributeName);
        if (raw == null) {
            return null;
        }
        String text = String.valueOf(raw).trim();
        return text.isEmpty() ? null : text;
    }

    private static List<String> resolveAuthenticatedRoles(HttpExchange exchange) {
        if (exchange == null) {
            return Collections.emptyList();
        }
        Object raw = exchange.getAttribute(ATTR_AUTHENTICATED_ROLES);
        if (raw == null) {
            return Collections.emptyList();
        }
        Set<String> roles = new LinkedHashSet<String>();
        if (raw instanceof Collection<?>) {
            for (Object item : (Collection<?>) raw) {
                if (item != null) {
                    String trimmed = String.valueOf(item).trim();
                    if (!trimmed.isEmpty()) {
                        roles.add(trimmed);
                    }
                }
            }
        } else if (raw instanceof String) {
            String[] parts = ((String) raw).split(",");
            for (String part : parts) {
                if (!isBlank(part)) {
                    roles.add(part.trim());
                }
            }
        }
        return roles.isEmpty()
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(roles));
    }

    private String transportLabel() {
        if (configuredPort >= 0) {
            int port = boundPort.get();
            return "http://" + host + ":" + (port >= 0 ? port : configuredPort) + endpointPath;
        }
        if (stdioEnabled) {
            return "stdio";
        }
        return "embedded";
    }

    private static Map<String, String> flattenHeaders(Headers requestHeaders) {
        if (requestHeaders == null || requestHeaders.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> flat = new LinkedHashMap<String, String>();
        for (Map.Entry<String, List<String>> entry : requestHeaders.entrySet()) {
            String key = entry.getKey();
            List<String> values = entry.getValue();
            if (key == null || values == null || values.isEmpty()) {
                continue;
            }
            if (values.size() == 1) {
                flat.put(key, values.get(0));
            } else {
                StringBuilder joined = new StringBuilder();
                for (String value : values) {
                    if (value == null) {
                        continue;
                    }
                    if (joined.length() > 0) {
                        joined.append(", ");
                    }
                    joined.append(value);
                }
                flat.put(key, joined.toString());
            }
        }
        return flat;
    }

    private static Object extractRequestIdBestEffort(String rawJson) {
        if (isBlank(rawJson)) {
            return null;
        }
        try {
            JsonNode root = JsonCodec.readTree(rawJson);
            if (root == null || !root.isObject() || !root.has("id")) {
                return null;
            }
            JsonNode idNode = root.get("id");
            if (idNode == null || idNode.isNull()) {
                return null;
            }
            if (idNode.isIntegralNumber()) {
                return Long.valueOf(idNode.longValue());
            }
            if (idNode.isFloatingPointNumber()) {
                return Double.valueOf(idNode.doubleValue());
            }
            if (idNode.isTextual()) {
                return idNode.asText();
            }
            return idNode.toString();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static McpResponse createErrorResponse(Object id, int code, String message) {
        McpError error = new McpError();
        error.setCode(Integer.valueOf(code));
        error.setMessage(message);
        return new McpResponse(id, error);
    }

    private static String normalizePath(String path) {
        if (isBlank(path)) {
            return DEFAULT_ENDPOINT_PATH;
        }
        String trimmed = path.trim();
        return trimmed.startsWith("/") ? trimmed : ("/" + trimmed);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private final class RagMcpHttpHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String allowHeaders = "Content-Type, Authorization, "
                    + tenantHeader + ", " + rolesHeader + ", " + principalHeader;
            McpHttpServerSupport.setCorsHeaders(exchange, "POST, OPTIONS", allowHeaders, corsAllowedOrigin);

            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                McpHttpServerSupport.writeNoContent(exchange, 204);
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                McpHttpServerSupport.sendError(exchange, 405, "Method Not Allowed");
                return;
            }
            if (!McpHttpServerSupport.isAllowedOrigin(exchange, corsAllowedOrigin)) {
                McpHttpServerSupport.sendError(exchange, 403, "Forbidden origin");
                return;
            }
            if (!McpHttpServerSupport.requireAuth(exchange, authProvider)) {
                return;
            }

            String requestBody = McpHttpServerSupport.readRequestBody(exchange);
            Map<String, String> headers = flattenHeaders(exchange.getRequestHeaders());
            RagMcpServerAdapter.McpRequestContext context = resolveRequestContext(exchange, headers);
            String responseJson = handleJsonRpc(requestBody, context);
            if (responseJson == null) {
                McpHttpServerSupport.writeNoContent(exchange, 202);
                return;
            }
            byte[] responseBytes = responseJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, responseBytes.length);
            OutputStream os = exchange.getResponseBody();
            try {
                os.write(responseBytes);
            } finally {
                os.close();
            }
        }
    }

    private final class HealthHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            payload.put("status", running.get() ? "ok" : "stopped");
            payload.put("server", getServerName());
            payload.put("version", getServerVersion());
            McpHttpServerSupport.writeJsonResponse(exchange, 200, payload);
        }
    }

    public static final class Builder {
        private final RagMcpServerAdapter adapter;
        private McpAuthProvider authProvider;
        private boolean trustIdentityHeaders = false;
        private String tenantHeader = DEFAULT_TENANT_HEADER;
        private String rolesHeader = DEFAULT_ROLES_HEADER;
        private String principalHeader = DEFAULT_PRINCIPAL_HEADER;
        private RequestContextResolver requestContextResolver;
        private String host = DEFAULT_HOST;
        private int port = -1;
        private String endpointPath = DEFAULT_ENDPOINT_PATH;
        private String corsAllowedOrigin = McpHttpServerSupport.CORS_SAME_ORIGIN;
        private boolean stdioEnabled;
        private InputStream stdioInput;
        private OutputStream stdioOutput;
        private RagMcpServerAdapter.McpRequestContext stdioRequestContext;

        public Builder(RagMcpServerAdapter adapter) {
            this.adapter = adapter;
        }

        public Builder authProvider(McpAuthProvider authProvider) {
            this.authProvider = authProvider;
            return this;
        }

        /**
         * Explicitly opt into trusting inbound {@code X-Tenant-Id} / {@code X-Roles} /
         * {@code X-Principal} headers even when an {@link McpAuthProvider} is configured (for
         * deployments behind a trusted authenticating reverse proxy). Defaults to {@code false}
         * so raw client headers cannot spoof tenant or role identity.
         */
        public Builder trustIdentityHeaders(boolean trustIdentityHeaders) {
            this.trustIdentityHeaders = trustIdentityHeaders;
            return this;
        }

        public Builder tenantHeader(String tenantHeader) {
            this.tenantHeader = tenantHeader;
            return this;
        }

        public Builder rolesHeader(String rolesHeader) {
            this.rolesHeader = rolesHeader;
            return this;
        }

        public Builder principalHeader(String principalHeader) {
            this.principalHeader = principalHeader;
            return this;
        }

        public Builder requestContextResolver(RequestContextResolver requestContextResolver) {
            this.requestContextResolver = requestContextResolver;
            return this;
        }

        public Builder http(int port) {
            return http(DEFAULT_HOST, port);
        }

        public Builder http(String host, int port) {
            if (port < 0) {
                throw new IllegalArgumentException("port must be >= 0");
            }
            this.host = host;
            this.port = port;
            this.stdioEnabled = false;
            return this;
        }

        public Builder endpointPath(String endpointPath) {
            this.endpointPath = endpointPath;
            return this;
        }

        public Builder corsAllowedOrigin(String corsAllowedOrigin) {
            this.corsAllowedOrigin = corsAllowedOrigin;
            return this;
        }

        public Builder stdio() {
            return stdio(null, null, null);
        }

        public Builder stdio(InputStream input,
                             OutputStream output,
                             RagMcpServerAdapter.McpRequestContext defaultContext) {
            this.stdioEnabled = true;
            this.port = -1;
            this.stdioInput = input;
            this.stdioOutput = output;
            this.stdioRequestContext = defaultContext;
            return this;
        }

        public RagMcpServer build() {
            return new RagMcpServer(this);
        }
    }
}
