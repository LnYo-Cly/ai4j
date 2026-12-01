package io.github.lnyocly.ai4j.cli.mcp;

import io.github.lnyocly.ai4j.agent.tool.AgentToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.StaticToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.coding.tool.CodingToolNames;
import io.github.lnyocly.ai4j.mcp.client.McpClient;
import io.github.lnyocly.ai4j.mcp.entity.McpToolDefinition;
import io.github.lnyocly.ai4j.mcp.transport.McpTransport;
import io.github.lnyocly.ai4j.mcp.transport.McpTransportFactory;
import io.github.lnyocly.ai4j.mcp.transport.TransportConfig;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class CliMcpRuntimeManager implements AutoCloseable {

    public static final String STATE_CONNECTED = "connected";
    public static final String STATE_DISABLED = "disabled";
    public static final String STATE_PAUSED = "paused";
    public static final String STATE_ERROR = "error";
    public static final String STATE_MISSING = "missing";

    private static final Set<String> RESERVED_TOOL_NAMES = new LinkedHashSet<String>(Arrays.asList(
            CodingToolNames.BASH,
            CodingToolNames.READ_FILE,
            CodingToolNames.WRITE_FILE,
            CodingToolNames.APPLY_PATCH
    ));

    private final CliResolvedMcpConfig resolvedConfig;
    private final ClientFactory clientFactory;
    private final CliSharedMcpGateway sharedGateway;
    private final Map<String, CliMcpConnectionHandle> handlesByServerName = new LinkedHashMap<String, CliMcpConnectionHandle>();
    private final Map<String, CliMcpConnectionHandle> handlesByToolName = new LinkedHashMap<String, CliMcpConnectionHandle>();
    private List<CliMcpStatusSnapshot> statuses = Collections.emptyList();
    private AgentToolRegistry toolRegistry;
    private ToolExecutor toolExecutor;

    public static CliMcpRuntimeManager initialize(Path workspaceRoot, Collection<String> pausedServerNames) {
        CliResolvedMcpConfig resolvedConfig = new CliMcpConfigManager(workspaceRoot).resolve(pausedServerNames);
        return initialize(resolvedConfig);
    }

    public static CliMcpRuntimeManager initialize(CliResolvedMcpConfig resolvedConfig) {
        if (!hasRelevantConfiguration(resolvedConfig)) {
            return null;
        }
        CliMcpRuntimeManager runtimeManager = new CliMcpRuntimeManager(resolvedConfig);
        runtimeManager.start();
        return runtimeManager;
    }

    CliMcpRuntimeManager(CliResolvedMcpConfig resolvedConfig) {
        this(resolvedConfig, new DefaultClientFactory(), CliSharedMcpGateway.getGlobal());
    }

    CliMcpRuntimeManager(CliResolvedMcpConfig resolvedConfig, ClientFactory clientFactory) {
        this(resolvedConfig, clientFactory, null);
    }

    CliMcpRuntimeManager(CliResolvedMcpConfig resolvedConfig,
                         ClientFactory clientFactory,
                         CliSharedMcpGateway sharedGateway) {
        this.resolvedConfig = resolvedConfig == null
                ? new CliResolvedMcpConfig(null, null, null, null)
                : resolvedConfig;
        this.clientFactory = clientFactory == null ? new DefaultClientFactory() : clientFactory;
        this.sharedGateway = sharedGateway;
    }

    private static final long MCP_SHARED_DEADLINE_MS = 3000L;

    public void start() {
        close();
        List<CliMcpStatusSnapshot> nextStatuses = new ArrayList<CliMcpStatusSnapshot>();
        Map<String, String> claimedToolOwners = new LinkedHashMap<String, String>();

        List<CliMcpConnectionHandle> orderedHandles = new ArrayList<CliMcpConnectionHandle>();
        List<CliMcpConnectionHandle> toConnect = new ArrayList<CliMcpConnectionHandle>();
        Map<String, String> sigByServerName = new LinkedHashMap<String, String>();
        Map<String, List<McpToolDefinition>> discoveredByServer = new LinkedHashMap<String, List<McpToolDefinition>>();

        for (CliResolvedMcpServer server : resolvedConfig.getServers().values()) {
            CliMcpConnectionHandle handle = new CliMcpConnectionHandle(server);
            handlesByServerName.put(server.getName(), handle);
            orderedHandles.add(handle);

            if (!server.isWorkspaceEnabled()) {
                handle.setState(STATE_DISABLED);
                continue;
            }
            if (server.isSessionPaused()) {
                handle.setState(STATE_PAUSED);
                continue;
            }
            if (!server.isValid()) {
                handle.setState(STATE_ERROR);
                handle.setErrorSummary(server.getValidationError());
                continue;
            }
            if (sharedGateway != null) {
                CliSharedMcpGateway.LookupResult lookup = sharedGateway.lookup(server);
                sigByServerName.put(server.getName(), lookup.signature);
                if (lookup.hit) {
                    handle.setClientSession(lookup.session);
                    discoveredByServer.put(server.getName(), lookup.tools);
                    continue;
                }
                if (lookup.circuitOpen) {
                    handle.setState(STATE_ERROR);
                    handle.setErrorSummary(lookup.errorMessage);
                    continue;
                }
            }
            toConnect.add(handle);
        }

        // Connect all uncached enabled MCP servers in parallel under ONE shared total deadline (3s),
        // caching healthy connections in CliSharedMcpGateway and circuit-breaking failed servers for 60s.
        if (!toConnect.isEmpty()) {
            final long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(MCP_SHARED_DEADLINE_MS);
            ExecutorService pool = Executors.newFixedThreadPool(
                    Math.min(4, toConnect.size()),
                    new ThreadFactory() {
                        @Override
                        public Thread newThread(Runnable r) {
                            Thread t = new Thread(r, "ai4j-mcp-connect");
                            t.setDaemon(true);
                            return t;
                        }
                    });
            Map<CliMcpConnectionHandle, Future<ConnectOutcome>> futures =
                    new LinkedHashMap<CliMcpConnectionHandle, Future<ConnectOutcome>>();
            for (final CliMcpConnectionHandle handle : toConnect) {
                futures.put(handle, pool.submit(new Callable<ConnectOutcome>() {
                    @Override
                    public ConnectOutcome call() throws Exception {
                        ClientSession rawSession = clientFactory.create(handle.getServer());
                        try {
                            rawSession.connect();
                            List<McpToolDefinition> defs = rawSession.listTools();
                            return new ConnectOutcome(rawSession, defs);
                        } catch (Exception ex) {
                            try {
                                rawSession.close();
                            } catch (Exception ignored) {
                            }
                            throw ex;
                        }
                    }
                }));
            }
            for (Map.Entry<CliMcpConnectionHandle, Future<ConnectOutcome>> entry : futures.entrySet()) {
                CliMcpConnectionHandle handle = entry.getKey();
                Future<ConnectOutcome> future = entry.getValue();
                String serverName = handle.getServer().getName();
                String transport = handle.getServer().getTransportType();
                String sig = sigByServerName.get(serverName);
                long remainNanos = Math.max(1L, deadlineNanos - System.nanoTime());
                try {
                    ConnectOutcome outcome = future.get(remainNanos, TimeUnit.NANOSECONDS);
                    ClientSession effectiveSession = (sharedGateway != null && sig != null)
                            ? sharedGateway.registerConnected(sig, serverName, transport, outcome.session, outcome.tools)
                            : outcome.session;
                    handle.setClientSession(effectiveSession);
                    discoveredByServer.put(serverName, outcome.tools);
                } catch (TimeoutException tex) {
                    future.cancel(true);
                    String msg = "MCP connect timed out after " + (MCP_SHARED_DEADLINE_MS / 1000L) + "s";
                    handle.setState(STATE_ERROR);
                    handle.setErrorSummary(msg);
                    handle.closeQuietly();
                    if (sharedGateway != null && sig != null) {
                        sharedGateway.recordFailure(sig, serverName, transport, msg);
                    }
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    String msg = safeMessage(cause);
                    handle.setState(STATE_ERROR);
                    handle.setErrorSummary(msg);
                    handle.closeQuietly();
                    if (sharedGateway != null && sig != null) {
                        sharedGateway.recordFailure(sig, serverName, transport, msg);
                    }
                }
            }
            pool.shutdownNow();
        }

        for (CliMcpConnectionHandle handle : orderedHandles) {
            CliResolvedMcpServer server = handle.getServer();
            if (discoveredByServer.containsKey(server.getName())) {
                try {
                    List<McpToolDefinition> toolDefinitions = discoveredByServer.get(server.getName());
                    validateToolNames(server, toolDefinitions, claimedToolOwners);
                    List<Tool> tools = convertTools(toolDefinitions);
                    handle.setTools(tools);
                    handle.setState(STATE_CONNECTED);
                    for (Tool tool : tools) {
                        if (tool == null || tool.getFunction() == null || isBlank(tool.getFunction().getName())) {
                            continue;
                        }
                        String toolName = tool.getFunction().getName().trim();
                        claimedToolOwners.put(toolName.toLowerCase(Locale.ROOT), server.getName());
                        handlesByToolName.put(toolName, handle);
                    }
                } catch (Exception ex) {
                    handle.setState(STATE_ERROR);
                    handle.setErrorSummary(safeMessage(ex));
                    handle.closeQuietly();
                }
            }
            nextStatuses.add(handle.toStatusSnapshot());
        }

        for (String missing : resolvedConfig.getUnknownEnabledServerNames()) {
            nextStatuses.add(new CliMcpStatusSnapshot(missing, null, STATE_MISSING, 0,
                    "workspace references undefined MCP server", true, false));
        }

        rebuildToolView();
        statuses = Collections.unmodifiableList(nextStatuses);
    }

    public AgentToolRegistry getToolRegistry() {
        return toolRegistry;
    }

    public ToolExecutor getToolExecutor() {
        return toolExecutor;
    }

    public List<CliMcpStatusSnapshot> getStatuses() {
        return statuses;
    }

    public List<String> buildStartupWarnings() {
        if (statuses == null || statuses.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> warnings = new ArrayList<String>();
        for (CliMcpStatusSnapshot status : statuses) {
            if (status == null) {
                continue;
            }
            if (!STATE_ERROR.equals(status.getState()) && !STATE_MISSING.equals(status.getState())) {
                continue;
            }
            warnings.add("MCP unavailable: "
                    + firstNonBlank(status.getServerName(), "(unknown)")
                    + " ("
                    + firstNonBlank(status.getErrorSummary(), "unknown MCP error")
                    + ")");
        }
        return warnings.isEmpty()
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(warnings);
    }

    public boolean hasStatuses() {
        return statuses != null && !statuses.isEmpty();
    }

    public String findServerNameByToolName(String toolName) {
        if (isBlank(toolName)) {
            return null;
        }
        CliMcpConnectionHandle handle = handlesByToolName.get(toolName.trim());
        return handle == null ? null : handle.getServerName();
    }

    /**
     * Lists discovered tools from connected MCP servers in deterministic (server, toolName) order
     * for Cache-Preserving Gateway meta-tool {@code mcp_list_tools}.
     */
    public List<Map<String, Object>> listServerTools(String serverFilter, String queryFilter) {
        String sf = serverFilter == null ? "" : serverFilter.trim().toLowerCase(Locale.ROOT);
        String qf = queryFilter == null ? "" : queryFilter.trim().toLowerCase(Locale.ROOT);
        List<String> serverNames = new ArrayList<String>(handlesByServerName.keySet());
        Collections.sort(serverNames);
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (String serverName : serverNames) {
            if (!sf.isEmpty() && !serverName.toLowerCase(Locale.ROOT).equals(sf)) {
                continue;
            }
            CliMcpConnectionHandle handle = handlesByServerName.get(serverName);
            if (handle == null || !STATE_CONNECTED.equals(handle.getState()) || handle.getTools().isEmpty()) {
                continue;
            }
            List<Tool> sortedTools = new ArrayList<Tool>(handle.getTools());
            Collections.sort(sortedTools, new java.util.Comparator<Tool>() {
                @Override
                public int compare(Tool a, Tool b) {
                    String na = a != null && a.getFunction() != null && a.getFunction().getName() != null ? a.getFunction().getName() : "";
                    String nb = b != null && b.getFunction() != null && b.getFunction().getName() != null ? b.getFunction().getName() : "";
                    return na.compareTo(nb);
                }
            });
            for (Tool tool : sortedTools) {
                if (tool == null || tool.getFunction() == null || isBlank(tool.getFunction().getName())) {
                    continue;
                }
                String name = tool.getFunction().getName().trim();
                String desc = tool.getFunction().getDescription() == null ? "" : tool.getFunction().getDescription();
                if (!qf.isEmpty()) {
                    boolean matches = name.toLowerCase(Locale.ROOT).contains(qf)
                            || desc.toLowerCase(Locale.ROOT).contains(qf)
                            || serverName.toLowerCase(Locale.ROOT).contains(qf);
                    if (!matches) {
                        continue;
                    }
                }
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("server", serverName);
                item.put("name", name);
                item.put("description", desc);
                if (tool.getFunction().getParameters() != null) {
                    item.put("parameters", tool.getFunction().getParameters());
                }
                out.add(item);
            }
        }
        return out;
    }

    /**
     * Executes a tool through the MCP Gateway meta-tool {@code mcp_call}, validating that
     * the target server is connected in this workspace runtime.
     */
    public String callServerTool(String serverName, String rawToolName, Object arguments) throws Exception {
        if (isBlank(rawToolName)) {
            throw new IllegalArgumentException("tool is required");
        }
        CliMcpConnectionHandle handle = null;
        if (!isBlank(serverName)) {
            handle = handlesByServerName.get(serverName.trim());
            if (handle == null) {
                throw new IllegalArgumentException("Unknown MCP server: " + serverName.trim());
            }
            if (!STATE_CONNECTED.equals(handle.getState()) || handle.getClientSession() == null) {
                throw new IllegalStateException("MCP server '" + serverName.trim() + "' is not connected (state=" + handle.getState() + ")");
            }
        } else {
            handle = handlesByToolName.get(rawToolName.trim());
            if (handle == null || !STATE_CONNECTED.equals(handle.getState()) || handle.getClientSession() == null) {
                throw new IllegalArgumentException("Unknown or disconnected MCP tool: " + rawToolName.trim());
            }
        }
        try {
            return handle.getClientSession().callTool(rawToolName.trim(), arguments);
        } catch (Exception ex) {
            if (!isRecoverableTransportError(ex)) {
                throw ex;
            }
            // Single bounded transparent reconnect on mid-session transport drop (Supervisor pattern)
            CliResolvedMcpServer srv = handle.getServer();
            String sig = CliSharedMcpGateway.buildServerSignature(srv);
            if (sharedGateway != null) {
                sharedGateway.invalidateSignature(sig);
            }
            ClientSession freshRaw = clientFactory.create(srv);
            try {
                freshRaw.connect();
                List<McpToolDefinition> refreshedTools = freshRaw.listTools();
                ClientSession effective = sharedGateway != null
                        ? sharedGateway.registerConnected(sig, srv.getName(), srv.getTransportType(), freshRaw, refreshedTools)
                        : freshRaw;
                handle.setClientSession(effective);
                handle.setState(STATE_CONNECTED);
                handle.setErrorSummary(null);
                return effective.callTool(rawToolName.trim(), arguments);
            } catch (Exception reconnectEx) {
                try {
                    freshRaw.close();
                } catch (Exception ignored) {
                }
                String msg = safeMessage(reconnectEx);
                handle.setState(STATE_ERROR);
                handle.setErrorSummary(msg);
                if (sharedGateway != null) {
                    sharedGateway.recordFailure(sig, srv.getName(), srv.getTransportType(), msg);
                }
                throw reconnectEx;
            }
        }
    }

    private static boolean isRecoverableTransportError(Throwable ex) {
        for (Throwable cur = ex; cur != null; cur = cur.getCause()) {
            if (cur instanceof java.io.IOException) {
                return true;
            }
            String m = cur.getMessage();
            if (m != null) {
                String lower = m.toLowerCase(Locale.ROOT);
                if (lower.contains("closed") || lower.contains("broken pipe") || lower.contains("reset")
                        || lower.contains("disconnected") || lower.contains("eof")
                        || lower.contains("not connected") || lower.contains("connection")) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public void close() {
        for (CliMcpConnectionHandle handle : handlesByServerName.values()) {
            if (handle != null) {
                handle.closeQuietly();
            }
        }
        handlesByServerName.clear();
        handlesByToolName.clear();
        toolRegistry = null;
        toolExecutor = null;
        if (statuses == null) {
            statuses = Collections.emptyList();
        }
    }

    private void rebuildToolView() {
        List<Object> tools = new ArrayList<Object>();
        for (CliMcpConnectionHandle handle : handlesByServerName.values()) {
            if (!STATE_CONNECTED.equals(handle.getState()) || handle.getTools().isEmpty()) {
                continue;
            }
            tools.addAll(handle.getTools());
        }
        if (tools.isEmpty()) {
            toolRegistry = null;
            toolExecutor = null;
            return;
        }
        toolRegistry = new StaticToolRegistry(tools);
        toolExecutor = new ToolExecutor() {
            @Override
            public String execute(AgentToolCall call) throws Exception {
                if (call == null || isBlank(call.getName())) {
                    throw new IllegalArgumentException("MCP tool call is missing tool name");
                }
                CliMcpConnectionHandle handle = handlesByToolName.get(call.getName());
                if (handle == null || handle.getClientSession() == null) {
                    throw new IllegalArgumentException("Unknown MCP tool: " + call.getName());
                }
                Object arguments = parseArguments(call.getArguments());
                return handle.getClientSession().callTool(call.getName(), arguments);
            }
        };
    }

    private void validateToolNames(CliResolvedMcpServer server,
                                   List<McpToolDefinition> toolDefinitions,
                                   Map<String, String> claimedToolOwners) {
        Set<String> localToolNames = new LinkedHashSet<String>();
        if (toolDefinitions == null) {
            return;
        }
        for (McpToolDefinition toolDefinition : toolDefinitions) {
            String toolName = toolDefinition == null ? null : normalizeToolName(toolDefinition.getName());
            if (isBlank(toolName)) {
                throw new IllegalStateException("MCP server " + server.getName() + " returned a tool without a name");
            }
            String normalizedToolName = toolName.toLowerCase(Locale.ROOT);
            if (RESERVED_TOOL_NAMES.contains(normalizedToolName)) {
                throw new IllegalStateException("MCP tool name conflicts with built-in tool: " + toolName);
            }
            if (!localToolNames.add(normalizedToolName)) {
                throw new IllegalStateException("MCP server " + server.getName() + " returned duplicate tool: " + toolName);
            }
            String existingOwner = claimedToolOwners.get(normalizedToolName);
            if (!isBlank(existingOwner)) {
                throw new IllegalStateException("MCP tool name conflict: " + toolName + " already provided by " + existingOwner);
            }
        }
    }

    private List<Tool> convertTools(List<McpToolDefinition> toolDefinitions) {
        if (toolDefinitions == null || toolDefinitions.isEmpty()) {
            return Collections.emptyList();
        }
        List<Tool> tools = new ArrayList<Tool>();
        for (McpToolDefinition toolDefinition : toolDefinitions) {
            if (toolDefinition == null || isBlank(toolDefinition.getName())) {
                continue;
            }
            Tool tool = new Tool();
            tool.setType("function");
            Tool.Function function = new Tool.Function();
            function.setName(normalizeToolName(toolDefinition.getName()));
            function.setDescription(toolDefinition.getDescription());
            function.setParameters(convertInputSchema(toolDefinition.getInputSchema()));
            tool.setFunction(function);
            tools.add(tool);
        }
        return tools;
    }

    private Tool.Function.Parameter convertInputSchema(Map<String, Object> inputSchema) {
        Tool.Function.Parameter parameter = new Tool.Function.Parameter();
        parameter.setType("object");
        if (inputSchema == null || inputSchema.isEmpty()) {
            return parameter;
        }

        Object properties = inputSchema.get("properties");
        if (properties instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> propertyMap = (Map<String, Object>) properties;
            Map<String, Tool.Function.Property> convertedProperties = new LinkedHashMap<String, Tool.Function.Property>();
            for (Map.Entry<String, Object> entry : propertyMap.entrySet()) {
                if (isBlank(entry.getKey()) || !(entry.getValue() instanceof Map)) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> rawProperty = (Map<String, Object>) entry.getValue();
                convertedProperties.put(entry.getKey(), convertProperty(rawProperty));
            }
            parameter.setProperties(convertedProperties);
        }

        Object required = inputSchema.get("required");
        if (required instanceof List) {
            @SuppressWarnings("unchecked")
            List<String> requiredNames = (List<String>) required;
            parameter.setRequired(requiredNames);
        }
        return parameter;
    }

    private Tool.Function.Property convertProperty(Map<String, Object> rawProperty) {
        Tool.Function.Property property = new Tool.Function.Property();
        property.setType(asString(rawProperty.get("type")));
        property.setDescription(asString(rawProperty.get("description")));

        Object enumValues = rawProperty.get("enum");
        if (enumValues instanceof List) {
            @SuppressWarnings("unchecked")
            List<String> values = (List<String>) enumValues;
            property.setEnumValues(values);
        }

        Object items = rawProperty.get("items");
        if (items instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> rawItems = (Map<String, Object>) items;
            property.setItems(convertProperty(rawItems));
        }
        return property;
    }

    private Object parseArguments(String rawArguments) {
        if (isBlank(rawArguments)) {
            return Collections.emptyMap();
        }
        try {
            Map<String, Object> parsed = CliJson.parseMap(rawArguments);
            return parsed == null ? Collections.emptyMap() : parsed;
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("Invalid MCP tool arguments: " + safeMessage(ex), ex);
        }
    }

    private String normalizeToolName(String value) {
        return isBlank(value) ? null : value.trim();
    }

    private String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private String safeMessage(Throwable throwable) {
        String message = null;
        Throwable last = throwable;
        Throwable current = throwable;
        while (current != null) {
            if (!isBlank(current.getMessage())) {
                message = current.getMessage().trim();
            }
            last = current;
            current = current.getCause();
        }
        return isBlank(message)
                ? (last == null ? "unknown MCP error" : last.getClass().getSimpleName())
                : message;
    }

    private String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (!isBlank(value)) {
                return value;
            }
        }
        return null;
    }

    private static boolean hasRelevantConfiguration(CliResolvedMcpConfig resolvedConfig) {
        if (resolvedConfig == null) {
            return false;
        }
        if (!resolvedConfig.getServers().isEmpty()) {
            return true;
        }
        return !resolvedConfig.getUnknownEnabledServerNames().isEmpty();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class ConnectOutcome {
        final ClientSession session;
        final List<McpToolDefinition> tools;

        ConnectOutcome(ClientSession session, List<McpToolDefinition> tools) {
            this.session = session;
            this.tools = tools;
        }
    }

    interface ClientFactory {

        ClientSession create(CliResolvedMcpServer server) throws Exception;
    }

    interface ClientSession extends AutoCloseable {

        void connect() throws Exception;

        List<McpToolDefinition> listTools() throws Exception;

        String callTool(String toolName, Object arguments) throws Exception;

        @Override
        void close() throws Exception;
    }

    private static final class DefaultClientFactory implements ClientFactory {

        @Override
        public ClientSession create(CliResolvedMcpServer server) throws Exception {
            CliMcpServerDefinition definition = server == null ? null : server.getDefinition();
            if (definition == null) {
                throw new IllegalArgumentException("missing MCP definition");
            }

            TransportConfig config = new TransportConfig();
            config.setType(definition.getType());
            config.setUrl(definition.getUrl());
            config.setCommand(definition.getCommand());
            config.setArgs(definition.getArgs());
            config.setEnv(definition.getEnv());
            config.setHeaders(definition.getHeaders());

            McpTransport transport = McpTransportFactory.createTransport(definition.getType(), config);
            McpClient client = new McpClient("ai4j-cli-" + server.getName(), "2.1.0", transport, false);
            return new McpClientSessionAdapter(client);
        }
    }

    private static final class McpClientSessionAdapter implements ClientSession {

        private final McpClient delegate;

        private McpClientSessionAdapter(McpClient delegate) {
            this.delegate = delegate;
        }

        @Override
        public void connect() {
            delegate.connect().join();
        }

        @Override
        public List<McpToolDefinition> listTools() {
            return delegate.getAvailableTools().join();
        }

        @Override
        public String callTool(String toolName, Object arguments) {
            return delegate.callTool(toolName, arguments).join();
        }

        @Override
        public void close() {
            delegate.disconnect().join();
        }
    }
}


