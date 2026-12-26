package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeHttpRoutes;
import io.github.lnyocly.ai4j.cli.doctor.Ai4jDoctorService;
import io.github.lnyocly.ai4j.cli.plugin.PluginManagerService;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.fleet.ClaimPullRequest;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinRequest;
import io.github.lnyocly.ai4j.harness.fleet.EdgeSyncRequest;
import io.github.lnyocly.ai4j.harness.fleet.ExecutionClaimRequest;
import io.github.lnyocly.ai4j.harness.fleet.ExecutionOutcomeRequest;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.HttpFleetServer;
import io.github.lnyocly.ai4j.plugin.channel.ChannelInboundMessage;
import io.github.lnyocly.ai4j.plugin.channel.ChannelInboundMessageHandler;
import io.github.lnyocly.ai4j.plugin.channel.ChannelLongConnectionManager;
import io.github.lnyocly.ai4j.plugin.channel.ChannelPluginConfig;
import io.github.lnyocly.ai4j.plugin.channel.WebhookResponse;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Shared single-JVM multi-workspace HTTP REST + SSE daemon for {@code ai4j-cli serve}.
 *
 * <p>Modelled after OpenCode's client-server architecture combined with Gradle's shared JVM daemon:
 * multiple terminal windows / projects (and future web or mobile clients) connect to one JVM
 * process, isolated per workspace path, avoiding repeated JVM cold starts and ~150MB/window memory
 * overhead.
 *
 * <p>Uses pure Java 8 {@link ServerSocket} (zero external dependencies, zero {@code com.sun.*}
 * APIs, 100% compatible with {@code animal-sniffer} java18).
 */
public class Ai4jHttpDaemonServer implements Closeable {

    public static final String HEADER_TOKEN = "x-ai4j-token";
    public static final String HEADER_WORKSPACE = "x-ai4j-workspace";
    public static final String HEADER_WORKSPACE_UTF8 = "x-ai4j-workspace-utf8";
    private static final int MAX_REQUEST_BODY_BYTES = 32 * 1024 * 1024;
    private static final int MAX_HEADER_LINE_BYTES = 16 * 1024;

    private final String host;
    private final int requestedPort;
    private final String authToken;
    private volatile Path defaultWorkspace;
    private final Map<String, String> env;
    private final Properties properties;
    private final String providerOverride;
    private final String protocolOverride;
    private final String modelOverride;
    private final String apiKeyOverride;
    private final String baseUrlOverride;
    private final ApprovalMode approvalMode;
    private final boolean noSession;
    private final boolean verbose;
    private final boolean allowCors;
    private final Path daemonInfoFile;
    private final TuiBridgeService.AgentFactorySupplier agentFactorySupplier;
    private final PluginManagerService sharedPluginManager;
    private final io.github.lnyocly.ai4j.cli.rpc.knowledge.SharedPersonalKnowledgeContext sharedPersonalKnowledge;
    private final WorkspaceProvisioningService workspaceProvisioner;
    private final MobileRemoteAccessService mobileRemoteAccessService;
    private volatile java.util.function.LongSupplier authClock = System::currentTimeMillis;
    private final DaemonSseTicketStore sseTicketStore;
    private final DaemonPluginAssetTicketStore pluginAssetTicketStore;
    private final DaemonAuthManager authManager;
    private final ChannelLongConnectionManager channelLongConnectionManager;
    private final Ai4jDoctorService doctorService;
    private volatile GitHubPreviewService gitHubPreviewService;
    private volatile HarnessMeshRoutes meshRoutes;
    private volatile HarnessHubRoutes hubRoutes;
    private volatile HarnessCenterBindingRoutes centerBindingRoutes; private volatile HarnessHostLifecycleRoutes hostLifecycleRoutes; private volatile HarnessDaSessionRoutes daSessionRoutes;

    private final ConcurrentMap<String, TuiBridgeService> workspaces = new ConcurrentHashMap<String, TuiBridgeService>();
    private final PromptIdempotencyTracker promptIdempotency = new PromptIdempotencyTracker();
    private final Set<SseClient> sseClients = Collections.newSetFromMap(new ConcurrentHashMap<SseClient, Boolean>());
    private final DaemonRuntimeExecutors.WorkerPoolHandle workerPoolHandle = DaemonRuntimeExecutors.createHttpWorkerPool("ai4j-serve-http");
    private final ExecutorService workerPool = workerPoolHandle.executor;
    private final ScheduledExecutorService heartbeatScheduler = Executors.newSingleThreadScheduledExecutor(new DaemonRuntimeExecutors.DaemonThreadFactory("ai4j-serve-heartbeat"));
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private volatile ServerSocket serverSocket;
    private volatile int boundPort = -1;
    private volatile Thread acceptThread;
    private volatile Path webRootDir;

    public Ai4jHttpDaemonServer(String host,
                                int port,
                                String authToken,
                                Path defaultWorkspace,
                                Map<String, String> env,
                                Properties properties,
                                String providerOverride,
                                String protocolOverride,
                                String modelOverride,
                                String apiKeyOverride,
                                String baseUrlOverride,
                                ApprovalMode approvalMode,
                                boolean noSession,
                                boolean verbose,
                                boolean allowCors,
                                Path daemonInfoFile) {
        this(host,
                port,
                authToken,
                defaultWorkspace,
                env,
                properties,
                providerOverride,
                protocolOverride,
                modelOverride,
                apiKeyOverride,
                baseUrlOverride,
                approvalMode,
                noSession,
                verbose,
                allowCors,
                daemonInfoFile,
                new TuiBridgeService.AgentFactorySupplier() {
                    @Override
                    public io.github.lnyocly.ai4j.cli.factory.CodingCliAgentFactory create(
                            io.github.lnyocly.ai4j.cli.acp.AcpToolApprovalDecorator.PermissionGateway gateway,
                            java.util.function.Supplier<String> reasoningEffortSupplier,
                            RpcAgentFactory.ToolLifecycleListener lifecycleListener,
                            io.github.lnyocly.ai4j.agent.tool.AgentToolRegistry additionalToolRegistry,
                            io.github.lnyocly.ai4j.agent.tool.ToolExecutor additionalToolExecutor) {
                        return new RpcAgentFactory(
                                gateway,
                                reasoningEffortSupplier,
                                lifecycleListener,
                                additionalToolRegistry,
                                additionalToolExecutor
                        );
                    }
                });
    }

    Ai4jHttpDaemonServer(String host,
                         int port,
                         String authToken,
                         Path defaultWorkspace,
                         Map<String, String> env,
                         Properties properties,
                         String providerOverride,
                         String protocolOverride,
                         String modelOverride,
                         String apiKeyOverride,
                         String baseUrlOverride,
                         ApprovalMode approvalMode,
                         boolean noSession,
                         boolean verbose,
                         boolean allowCors,
                         Path daemonInfoFile,
                         TuiBridgeService.AgentFactorySupplier agentFactorySupplier) {
        this.host = isBlank(host) ? "127.0.0.1" : host.trim();
        this.requestedPort = Math.max(0, port);
        this.authToken = trimToNull(authToken);
        this.defaultWorkspace = resolveCanonicalWorkspacePath(defaultWorkspace == null
                ? ensureBuiltinDefaultWorkspace()
                : defaultWorkspace);
        this.env = env == null ? Collections.<String, String>emptyMap() : new LinkedHashMap<String, String>(env);
        this.properties = properties == null ? new Properties() : properties;
        this.providerOverride = trimToNull(providerOverride);
        this.protocolOverride = trimToNull(protocolOverride);
        this.modelOverride = trimToNull(modelOverride);
        this.apiKeyOverride = trimToNull(apiKeyOverride);
        this.baseUrlOverride = trimToNull(baseUrlOverride);
        this.approvalMode = approvalMode == null ? ApprovalMode.SAFE : approvalMode;
        this.noSession = noSession;
        this.verbose = verbose;
        this.allowCors = allowCors;
        this.daemonInfoFile = daemonInfoFile;
        this.agentFactorySupplier = agentFactorySupplier;
        this.sharedPluginManager = new PluginManagerService();
        this.sharedPersonalKnowledge = new io.github.lnyocly.ai4j.cli.rpc.knowledge.SharedPersonalKnowledgeContext(
                io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeStorageContext.resolveDefaultKnowledgeRoot());
        this.workspaceProvisioner = new WorkspaceProvisioningService();
        Path ai4jHome = MobileRemoteAccessService.resolveDefaultAi4jHome();
        this.mobileRemoteAccessService = new MobileRemoteAccessService(ai4jHome);
        java.util.function.LongSupplier clockRef = () -> this.authClock.getAsLong();
        this.sseTicketStore = new DaemonSseTicketStore(clockRef);
        this.pluginAssetTicketStore = new DaemonPluginAssetTicketStore(clockRef);
        this.authManager = new DaemonAuthManager(this.authToken, this.env, this.mobileRemoteAccessService, this.sseTicketStore, clockRef);
        ChannelPluginConfig channelPluginConfig = MobileRemoteAccessService.buildChannelPluginConfig(
                this.env, ai4jHome.resolve("ambient-config.json"));
        this.channelLongConnectionManager = new ChannelLongConnectionManager(channelPluginConfig);
        this.doctorService = new Ai4jDoctorService(
                ai4jHome, this.mobileRemoteAccessService, this.channelLongConnectionManager);
        this.gitHubPreviewService = new GitHubPreviewService(this.env);
        this.meshRoutes = new HarnessMeshRoutes(this.env);
        this.centerBindingRoutes = HarnessCenterBindingRoutes.createDefault(this.daemonInfoFile, ai4jHome); this.hostLifecycleRoutes = HarnessHostLifecycleRoutes.createDefault(this.daemonInfoFile, ai4jHome); this.daSessionRoutes = new HarnessDaSessionRoutes(new DaSessionProcessManager(this.env, null));
        this.centerBindingRoutes.setEdgeRunnerController(new HarnessCenterBindingRoutes.EdgeRunnerController() { @Override public Map<String, Object> snapshot() { return fleetEdgeManager().statusSnapshot(); } @Override public Map<String, Object> attach(ObjectNode b) { return fleetEdgeManager().attachFromHttpPayload(b); } @Override public boolean detach(String id) { return fleetEdgeManager().detach(id); } });
        this.hubRoutes = new HarnessHubRoutes(this.env, this.defaultWorkspace, new HarnessHubProcessManager.LocalEdgeRegistrar() {
            @Override
            public boolean registerLocalEdge(String hubUrl, String nodeId, List<String> tags) {
                attachFleetEdgeRunner(hubUrl, null, nodeId, tags, 3000L, true);
                return true;
            }
        }, new HarnessHubRoutes.EdgePolicyHandler() {
            @Override public Map<String, Object> snapshot(String centerId) { return fleetEdgeManager().statusSnapshot(); }
            @Override public Map<String, Object> update(String centerId, Boolean autoAccept, List<String> allowedAgents) {
                FleetEdgeMultiCenterManager mgr = fleetEdgeManager();
                if (autoAccept != null) mgr.setNodeAutoAccept(autoAccept.booleanValue());
                if (allowedAgents != null) mgr.setAllowedAgents(allowedAgents);
                return mgr.statusSnapshot();
            }
        });
        this.webRootDir = resolveDefaultWebRootDir(this.defaultWorkspace);
    }

    void setGitHubPreviewService(GitHubPreviewService service) { if (service != null) { this.gitHubPreviewService = service; } }
    void setMeshRoutes(HarnessMeshRoutes routes) { if (routes != null) { this.meshRoutes = routes; } }
    void setHubRoutes(HarnessHubRoutes routes) { if (routes != null) { this.hubRoutes = routes; } }
    void setCenterBindingRoutes(HarnessCenterBindingRoutes routes) { if (routes != null) { this.centerBindingRoutes = routes; } } HarnessHostLifecycleRoutes getHostLifecycleRoutes() { return hostLifecycleRoutes; } void setHostLifecycleRoutes(HarnessHostLifecycleRoutes routes) { if (routes != null) { DaemonDutyRoutes.bindDutyIfUnbound(routes, workspaces.get(canonicalWorkspaceKey(defaultWorkspace))); this.hostLifecycleRoutes = routes; } } void setDaSessionRoutes(HarnessDaSessionRoutes routes) { if (routes != null) { this.daSessionRoutes = routes; } }

    public MobileRemoteAccessService getMobileRemoteAccessService() { return mobileRemoteAccessService; }
    public DaemonAuthManager getAuthManager() { return authManager; }
    public DaemonSseTicketStore getSseTicketStore() { return sseTicketStore; }
    public DaemonPluginAssetTicketStore getPluginAssetTicketStore() { return pluginAssetTicketStore; }
    public DaemonAuthManager.IssuedScopedCredential issueAgentCredential(String agentId, String runtimeSessionId, long ttlMillis) { return authManager.issueScopedCredential(io.github.lnyocly.ai4j.harness.ActorKind.AGENT, agentId, runtimeSessionId, ttlMillis); }
    public DaemonAuthManager.IssuedScopedCredential issueWorkerCredential(String workerId, String runtimeSessionId, long ttlMillis) { return authManager.issueScopedCredential(io.github.lnyocly.ai4j.harness.ActorKind.WORKER, workerId, runtimeSessionId, ttlMillis); }
    void setAuthClock(java.util.function.LongSupplier clock) { if (clock != null) this.authClock = clock; }
    public ChannelLongConnectionManager getChannelLongConnectionManager() { return channelLongConnectionManager; }
    public void setWebRootDir(Path dir) { this.webRootDir = dir == null ? null : dir.toAbsolutePath().normalize(); }
    public Path getWebRootDir() { return webRootDir; }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        sharedPluginManager.initializeAndLoadEnabled();
        InetAddress bindAddress = InetAddress.getByName(host);
        ServerSocket socket = new ServerSocket(requestedPort, 50, bindAddress);
        this.serverSocket = socket;
        this.boundPort = socket.getLocalPort();

        // Pre-warm default workspace service and bind active duty guardrails to host lifecycle governance
        hostLifecycleRoutes.bindDutyCircuitBreaker(DaemonDutyRoutes.dutyServiceOf(getOrCreateWorkspaceService(defaultWorkspace.toString())));
        writeDaemonInfoFile();

        // Start configured outbound IM long-connections cleanly (Feishu WS, DingTalk Stream, Telegram Long Polling)
        if (!channelLongConnectionManager.receivers().isEmpty()) {
            try {
                channelLongConnectionManager.startAll(new ChannelInboundMessageHandler() {
                    @Override
                    public void onMessage(ChannelInboundMessage message) {
                        handleInboundChannelLongConnectionMessage(message);
                    }
                });
            } catch (Exception ignored) {
            }
        }

        heartbeatScheduler.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                sendSseHeartbeats();
            }
        }, 15L, 15L, TimeUnit.SECONDS);

        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop(socket);
            }
        }, "ai4j-serve-accept");
        thread.setDaemon(true);
        this.acceptThread = thread;
        thread.start();
    }

    public void awaitShutdown() {
        Thread thread = this.acceptThread;
        if (thread != null) {
            try {
                thread.join();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public int getPort() { return boundPort; }
    public String getHost() { return host; }
    public String getUrl() { return "http://" + host + ":" + boundPort; }
    public String getAuthToken() { return authToken; }

    private volatile FleetEdgeMultiCenterManager fleetEdgeManager;
    FleetEdgeMultiCenterManager fleetEdgeManager() {
        FleetEdgeMultiCenterManager m = this.fleetEdgeManager;
        if (m == null) { synchronized (this) { m = this.fleetEdgeManager; if (m == null) { m = new FleetEdgeMultiCenterManager(centerBindingRoutes.bindingRegistryStore(), new FleetEdgeMultiCenterManager.WorkspaceHandlerResolver() { @Override public FleetEdgeWorkerRunner.CancellableExecutionHandler handlerFor(final String workspacePath, final boolean useWorktree) { final TuiBridgeService service = getOrCreateWorkspaceService(workspacePath); return new FleetEdgeWorkerRunner.CancellableExecutionHandler() { @Override public FleetEdgeWorkerRunner.ExecutionOutput execute(io.github.lnyocly.ai4j.harness.ExecutionRecord execution, FleetEdgeWorkerRunner.ExecutionContext context) throws Exception { return service.getHarnessOrchestrator().executeFleetExecution(execution, useWorktree, context); } }; } }); m.restorePersistedLinks(); this.fleetEdgeManager = m; } } }
        return m;
    }
    void setFleetEdgeRunner(FleetEdgeWorkerRunner runner) { fleetEdgeManager().registerLegacyRunner(runner); }
    public void attachFleetEdgeRunner(String centerUrl, String centerToken, String nodeId, List<String> tags, long pollIntervalMs, final boolean useWorktree) { attachFleetEdgeRunner(null, centerUrl, centerToken, nodeId, tags, pollIntervalMs, useWorktree); }
    public void attachFleetEdgeRunner(String centerId, String centerUrl, String centerToken, String nodeId, List<String> tags, long pollIntervalMs, final boolean useWorktree) {
        attachFleetEdgeRunner(new FleetEdgeMultiCenterManager.AttachOptions().centerId(centerId).centerUrl(centerUrl).centerToken(centerToken).nodeId(nodeId).tags(tags).pollIntervalMs(pollIntervalMs).useWorktree(useWorktree));
    }
    public void attachFleetEdgeRunner(FleetEdgeMultiCenterManager.AttachOptions options) {
        if (options == null) throw new IllegalArgumentException("AttachOptions is required");
        if (options.autoAccept == null || options.allowedAgents == null) {
            try {
                io.github.lnyocly.ai4j.cli.config.CliFleetEdgeDescriptor d = new io.github.lnyocly.ai4j.cli.provider.CliProviderConfigManager(defaultWorkspace).resolveFleetEdgeDescriptor();
                if (d != null) {
                    if (options.autoAccept == null) options.autoAccept(d.getAutoAccept());
                    if (options.allowedAgents == null) options.allowedAgents(d.getAllowedAgents());
                }
            } catch (RuntimeException ignored) { }
        }
        fleetEdgeManager().attach(options);
    }
    public Map<String, Object> buildReadyPayload() {
        TuiBridgeService defaultService = getOrCreateWorkspaceService(defaultWorkspace.toString());
        Map<String, Object> ready = new LinkedHashMap<String, Object>();
        ready.put("type", "ready");
        ready.put("url", getUrl());
        ready.put("host", host);
        ready.put("port", Integer.valueOf(boundPort));
        if (authToken != null) {
            ready.put("token", authToken);
        }
        ready.put("workspace", defaultWorkspace.toString());
        ready.put("configured", Boolean.valueOf(defaultService.isConfigured()));
        ready.put("startedAt", Long.valueOf(System.currentTimeMillis()));
        FleetEdgeMultiCenterManager edgeMgr = fleetEdgeManager();
        if (edgeMgr != null && edgeMgr.hasRunners()) {
            ready.put("fleetEdge", edgeMgr.statusSnapshot());
        }
        return ready;
    }

    private void acceptLoop(ServerSocket socket) {
        while (running.get() && !socket.isClosed()) {
            try {
                final Socket client = socket.accept();
                workerPool.submit(new Runnable() {
                    @Override
                    public void run() {
                        handleClientSocket(client);
                    }
                });
            } catch (SocketException ex) {
                if (!running.get() || socket.isClosed()) {
                    break;
                }
            } catch (IOException ignored) {
                if (!running.get()) {
                    break;
                }
            }
        }
    }

    private void handleClientSocket(Socket socket) {
        boolean keepOpenForSse = false; String requestOrigin = null;
        try {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(30000);
            InputStream rawIn = new BufferedInputStream(socket.getInputStream());
            OutputStream rawOut = socket.getOutputStream();

            HttpRequest req = readHttpRequest(rawIn);
            if (req == null) {
                return;
            }
            requestOrigin = req.headers.get("origin");
            if (!isAllowedHostHeader(req)) {
                writeJsonError(rawOut, 403, "Forbidden", "Disallowed Host header");
                return;
            }
            if ("OPTIONS".equalsIgnoreCase(req.method)) {
                writeEmptyResponse(rawOut, 204, "No Content", requestOrigin);
                return;
            }
            if ("GET".equalsIgnoreCase(req.method) && !isApiPath(req.path) && hasWebUi()) {
                serveStaticWebAsset(rawOut, req, socket.getInetAddress());
                return;
            }
            if (req.path.startsWith("/api/")) {
                req = stripApiPrefix(req);
            }
            if ("GET".equalsIgnoreCase(req.method) && "/health".equals(req.path)) {
                writeJsonResponse(rawOut, 200, "OK", buildHealthPayload(), requestOrigin);
                return;
            }
            if ("POST".equalsIgnoreCase(req.method) && req.path.startsWith("/channels/") && req.path.endsWith("/webhook")) {
                String epId = req.path.substring("/channels/".length(), req.path.length() - "/webhook".length());
                String wsParam = resolveWorkspaceParam(req);
                TuiBridgeService wsService = getOrCreateWorkspaceService(wsParam);
                String rawBody = req.body == null ? "" : new String(req.body, StandardCharsets.UTF_8);
                WebhookResponse whResp = wsService.getHarnessAmbientDaemon().handleChannelWebhook(
                        epId, req.method, req.path, req.headers, req.query, rawBody);
                writeRawHttpResponse(rawOut, whResp.getStatusCode(),
                        whResp.getContentType(), whResp.getBody(), requestOrigin);
                return;
            }
            if ("POST".equalsIgnoreCase(req.method) && "/remote/pair/redeem".equals(req.path)) {
                ObjectNode redeemBody = parseJsonBody(req.body);
                String pairingToken = redeemBody == null ? null : CliJson.getString(redeemBody, "pairingToken");
                String deviceName = redeemBody == null ? null : CliJson.getString(redeemBody, "deviceName");
                String userAgent = redeemBody == null ? null : CliJson.getString(redeemBody, "userAgent");
                if (isBlank(userAgent)) {
                    userAgent = req.headers.get("user-agent");
                }
                String remoteAddr = socket.getInetAddress() == null
                        ? "unknown"
                        : socket.getInetAddress().getHostAddress();
                try {
                    Map<String, Object> paired = mobileRemoteAccessService.redeemPairingToken(
                            pairingToken, deviceName, remoteAddr, userAgent);
                    writeJsonResponse(rawOut, 200, "OK", paired, requestOrigin);
                } catch (MobileRemoteAccessService.PairingException pex) {
                    writeJsonError(rawOut, 401, "Unauthorized", safeMessage(pex), requestOrigin);
                }
                return;
            }
            if ("GET".equalsIgnoreCase(req.method) && req.path.startsWith("/plugins/") && req.path.contains("/assets/")) {
                if (handlePluginAssetTicketFastPath(rawOut, req, requestOrigin)) { return; }
            }
            String preWsParam = resolveWorkspaceParam(req);
            Path wsHint = isBlank(preWsParam) ? this.defaultWorkspace : resolveCanonicalWorkspacePath(Paths.get(preWsParam));
            DaemonAuthContext authCtx = authManager.authenticateRequest(
                    req.method, req.path, req.query, req.headers, socket.getInetAddress(), wsHint, centerBindingRoutes);
            if (authCtx == null) {
                writeJsonError(rawOut, 401, "Unauthorized", "Missing or invalid authorization token", requestOrigin);
                return;
            }
            try (DaemonAuthContext.Scope ignoredAuthScope = DaemonAuthContext.enter(authCtx)) {
                if ("POST".equalsIgnoreCase(req.method) && "/events/ticket".equals(req.path)) {
                    ObjectNode tb = parseJsonBody(req.body);
                    long reqTtl = tb != null && tb.has("ttlMillis") ? tb.path("ttlMillis").asLong(0L) : (tb != null && tb.has("ttlSeconds") ? tb.path("ttlSeconds").asLong(0L) * 1000L : 0L);
                    String ticketWs = tb != null && !isBlank(CliJson.getString(tb, "workspace")) ? CliJson.getString(tb, "workspace") : preWsParam;
                    writeJsonResponse(rawOut, 200, "OK", sseTicketStore.issue(authCtx, ticketWs, reqTtl).toResponseMap(), requestOrigin);
                    return;
                }
                String assetTicketPluginId = "POST".equalsIgnoreCase(req.method) ? DaemonPluginAssetTicketStore.extractAssetTicketIssuePluginId(req.path) : null;
                if (assetTicketPluginId != null) {
                    DaemonDelegationRoutes.enforceRouteAuthorization(authCtx, req.method, req.path, null, null, authClock);
                    ObjectNode tb = parseJsonBody(req.body);
                    long reqTtl = tb != null && tb.has("ttlMillis") ? tb.path("ttlMillis").asLong(0L) : (tb != null && tb.has("ttlSeconds") ? tb.path("ttlSeconds").asLong(0L) * 1000L : 0L);
                    writeJsonResponse(rawOut, 200, "OK", pluginAssetTicketStore.issue(assetTicketPluginId, reqTtl).toResponseMap(), requestOrigin);
                    return;
                }
                if (req.path.startsWith("/mesh/")) {
                    ObjectNode meshBody = parseJsonBody(req.body);
                    DaemonDelegationRoutes.enforceRouteAuthorization(authCtx, req.method, req.path, meshBody, null, authClock);
                    HarnessMeshRoutes.Response meshResp = meshRoutes.handleHttp(req.method, req.path, meshBody);
                    writeJsonResponse(rawOut, meshResp.status, meshResp.statusText, meshResp.payload, requestOrigin);
                    return;
                }
                if (req.path.startsWith("/hub/")) {
                    ObjectNode hubBody = parseJsonBody(req.body);
                    DaemonDelegationRoutes.enforceRouteAuthorization(authCtx, req.method, req.path, hubBody, null, authClock);
                    HarnessHubRoutes.Response hubResp = hubRoutes.handleHttp(req.method, req.path, hubBody);
                    writeJsonResponse(rawOut, hubResp.status, hubResp.statusText, hubResp.payload, requestOrigin);
                    return;
                }
                if (req.path.startsWith("/harness/center/")) {
                    ObjectNode cbBody = parseJsonBody(req.body);
                    DaemonDelegationRoutes.enforceRouteAuthorization(authCtx, req.method, req.path, cbBody, authCtx.isAgentOrWorker() ? getOrCreateWorkspaceService(preWsParam).getHarnessControlPlane() : null, authClock);
                    HarnessCenterBindingRoutes.Response cbr = centerBindingRoutes.handleHttp(req.method, req.path, req.query, cbBody, wsHint);
                    writeJsonResponse(rawOut, cbr.status, cbr.statusText, cbr.payload, requestOrigin);
                    return;
                }
                if (DaemonDutyRoutes.isHostLifecycleOrSchedulePath(req.path)) {
                    HarnessHostLifecycleRoutes.Response hlr = DaemonDutyRoutes.handleHostLifecycleHttp(hostLifecycleRoutes, authCtx, req.method, req.path, req.query, parseJsonBody(req.body), getOrCreateWorkspaceService(preWsParam), authClock);
                    writeJsonResponse(rawOut, hlr.status, hlr.statusText, hlr.payload, requestOrigin);
                    return;
                }
                if (req.path.startsWith("/remote/")) {
                    DaemonDelegationRoutes.enforceRouteAuthorization(authCtx, req.method, req.path, null, null, authClock);
                    DaemonDelegationRoutes.Response remResp = authManager.handleRemoteHttp(req.method, req.path, parseJsonBody(req.body), host, boundPort, channelLongConnectionManager);
                    if (remResp != null) { writeJsonResponse(rawOut, remResp.status, remResp.statusText, remResp.payload, requestOrigin); return; }
                }
                if ("POST".equalsIgnoreCase(req.method) && ("/shutdown".equals(req.path) || "/doctor/export".equals(req.path) || "/fs/mkdir".equals(req.path))) {
                    DaemonDelegationRoutes.enforceRouteAuthorization(authCtx, req.method, req.path, null, null, authClock);
                }
            if ("GET".equalsIgnoreCase(req.method) && "/doctor".equals(req.path)) {
                Path wsPath = Paths.get(resolveWorkspaceParam(req)).toAbsolutePath().normalize();
                writeJsonResponse(rawOut, 200, "OK",
                        doctorService.runChecks(wsPath, env, properties, host, boundPort), requestOrigin);
                return;
            }
            if ("POST".equalsIgnoreCase(req.method) && "/doctor/export".equals(req.path)) {
                ObjectNode exportBody = parseJsonBody(req.body);
                Path wsPath = Paths.get(resolveWorkspaceParam(req)).toAbsolutePath().normalize();
                String customPath = exportBody == null ? null : CliJson.getString(exportBody, "path");
                Path outputPath = isBlank(customPath)
                        ? null
                        : Paths.get(customPath.trim()).toAbsolutePath().normalize();
                writeJsonResponse(rawOut, 200, "OK",
                        doctorService.exportRedactedBundle(outputPath, wsPath, env, properties, host, boundPort),
                        requestOrigin);
                return;
            }

            if ("GET".equalsIgnoreCase(req.method) && "/event".equals(req.path)) {
                keepOpenForSse = true;
                socket.setSoTimeout(0);
                handleSseStream(socket, rawOut, req);
                return;
            }
            if ("GET".equalsIgnoreCase(req.method) && "/fs/browse".equals(req.path)) {
                String browsePath = req.query.get("path");
                writeJsonResponse(rawOut, 200, "OK",
                        workspaceProvisioner.browseDirectory(browsePath, defaultWorkspace), requestOrigin);
                return;
            }
            if ("POST".equalsIgnoreCase(req.method) && "/fs/mkdir".equals(req.path)) {
                ObjectNode mkBody = parseJsonBody(req.body);
                String parentPath = mkBody == null ? null : CliJson.getString(mkBody, "parentPath");
                String folderName = mkBody == null ? null : CliJson.getString(mkBody, "name");
                writeJsonResponse(rawOut, 200, "OK",
                        workspaceProvisioner.createDirectory(parentPath, folderName), requestOrigin);
                return;
            }
            if ("GET".equalsIgnoreCase(req.method) && "/workspaces".equals(req.path)) { writeJsonResponse(rawOut, 200, "OK", buildWorkspacesPayload(), requestOrigin); return; }
            if ("GET".equalsIgnoreCase(req.method) && "/harness/inbox".equals(req.path)) { writeJsonResponse(rawOut, 200, "OK", MultiWorkspaceInboxAggregator.buildGlobalInbox(workspaces, workspaceProvisioner), requestOrigin); return; }
            if ("GET".equalsIgnoreCase(req.method) && "/workspaces/ssh/presets".equals(req.path)) {
                writeJsonResponse(rawOut, 200, "OK", workspaceProvisioner.discoverSshPresets(), requestOrigin);
                return;
            }
            if (req.path.startsWith("/workspaces/") && !"GET".equalsIgnoreCase(req.method)) {
                DaemonDelegationRoutes.enforceRouteAuthorization(authCtx, req.method, req.path, null, null, authClock);
            }
            if ("POST".equalsIgnoreCase(req.method) && "/workspaces/ssh/test".equals(req.path)) {
                ObjectNode sshBody = parseJsonBody(req.body);
                writeJsonResponse(rawOut, 200, "OK", workspaceProvisioner.testSshConnection(sshBody), requestOrigin);
                return;
            }
            if ("POST".equalsIgnoreCase(req.method) && "/workspaces/ssh/create".equals(req.path)) {
                ObjectNode sshBody = parseJsonBody(req.body);
                WorkspaceProvisioningService.WorkspaceRecord rec = workspaceProvisioner.createSshWorkspace(sshBody);
                getOrCreateWorkspaceService(rec.path);
                Map<String, Object> out = buildWorkspacesPayload();
                out.put("workspace", rec.toMap());
                writeJsonResponse(rawOut, 200, "OK", out, requestOrigin);
                return;
            }
            if ("POST".equalsIgnoreCase(req.method) && "/workspaces/clone".equals(req.path)) {
                ObjectNode cloneBody = parseJsonBody(req.body);
                WorkspaceProvisioningService.WorkspaceRecord rec = workspaceProvisioner.cloneGitRepository(cloneBody);
                getOrCreateWorkspaceService(rec.path);
                Map<String, Object> out = buildWorkspacesPayload();
                out.put("workspace", rec.toMap());
                writeJsonResponse(rawOut, 200, "OK", out, requestOrigin);
                return;
            }
            if ("POST".equalsIgnoreCase(req.method) && "/workspaces/cloud".equals(req.path)) {
                ObjectNode cloudBody = parseJsonBody(req.body);
                WorkspaceProvisioningService.WorkspaceRecord rec = workspaceProvisioner.importCloudResource(cloudBody);
                getOrCreateWorkspaceService(rec.path);
                Map<String, Object> out = buildWorkspacesPayload();
                out.put("workspace", rec.toMap());
                writeJsonResponse(rawOut, 200, "OK", out, requestOrigin);
                return;
            }
            if ("POST".equalsIgnoreCase(req.method) && "/workspaces/upload".equals(req.path)) {
                ObjectNode uploadBody = parseJsonBody(req.body);
                WorkspaceProvisioningService.WorkspaceRecord rec = workspaceProvisioner.createUploadedWorkspace(uploadBody);
                getOrCreateWorkspaceService(rec.path);
                Map<String, Object> out = buildWorkspacesPayload();
                out.put("workspace", rec.toMap());
                writeJsonResponse(rawOut, 200, "OK", out, requestOrigin);
                return;
            }
            if ("POST".equalsIgnoreCase(req.method) && "/workspaces/add".equals(req.path)) {
                ObjectNode addBody = parseJsonBody(req.body);
                String rawWsPath = addBody == null ? null : CliJson.getString(addBody, "path");
                String customName = addBody == null ? null : CliJson.getString(addBody, "name");
                if (rawWsPath == null || rawWsPath.trim().isEmpty()) { writeJsonError(rawOut, 400, "Bad Request", "Workspace path is required", requestOrigin); return; }
                Path dir = Paths.get(rawWsPath.trim()).toAbsolutePath().normalize();
                if (!Files.isDirectory(dir)) { writeJsonError(rawOut, 400, "Bad Request", "Directory does not exist: " + dir, requestOrigin); return; }
                List<WorkspaceFolderSupport.FolderEntry> extra = WorkspaceFolderSupport.parseFolders(addBody.get("additionalFolders"), dir, true);
                WorkspaceProvisioningService.WorkspaceRecord rec = workspaceProvisioner.registerLocal(dir, customName, extra);
                TuiBridgeService wsSvc = getOrCreateWorkspaceService(dir.toString());
                wsSvc.updateWorkspaceFolders(rec.name, WorkspaceFolderSupport.toCodingFolders(rec.additionalFolders));
                Map<String, Object> out = buildWorkspacesPayload();
                out.put("workspace", rec.toMap());
                writeJsonResponse(rawOut, 200, "OK", out, requestOrigin);
                return;
            }
            if ("POST".equalsIgnoreCase(req.method) && "/workspaces/update".equals(req.path)) {
                WorkspaceFolderSupport.UpdateOutcome upd = WorkspaceFolderSupport.updateWorkspace(
                        parseJsonBody(req.body), workspaceProvisioner, workspaces, this.defaultWorkspace, resolveBuiltinDefaultWorkspace());
                if (upd.hasError()) { writeJsonError(rawOut, upd.errorStatus, upd.errorReason, upd.errorMessage, requestOrigin); return; }
                if (upd.replacementDefaultWorkspace != null) this.defaultWorkspace = upd.replacementDefaultWorkspace;
                if (upd.staleService != null) upd.staleService.close();
                getOrCreateWorkspaceService(upd.updatedRecord.path).updateWorkspaceFolders(upd.updatedRecord.name, upd.codingFolders);
                Map<String, Object> out = buildWorkspacesPayload();
                out.put("workspace", upd.updatedRecord.toMap());
                writeJsonResponse(rawOut, 200, "OK", out, requestOrigin);
                return;
            }
            if ("POST".equalsIgnoreCase(req.method) && "/workspaces/remove".equals(req.path)) {
                ObjectNode rmBody = parseJsonBody(req.body);
                String rawWsPath = rmBody == null ? null : CliJson.getString(rmBody, "path");
                DaemonWorkspaceSupport.RemoveOutcome outcome = DaemonWorkspaceSupport.removeWorkspace(
                        rawWsPath, workspaces, workspaceProvisioner, this.defaultWorkspace, resolveBuiltinDefaultWorkspace());
                if (outcome.hasError()) { writeJsonError(rawOut, outcome.errorStatus, outcome.errorReason, outcome.errorMessage, requestOrigin); return; }
                if (outcome.replacementDefaultWorkspace != null) this.defaultWorkspace = outcome.replacementDefaultWorkspace;
                if (outcome.removedService != null) outcome.removedService.close();
                writeJsonResponse(rawOut, 200, "OK", buildWorkspacesPayload(), requestOrigin);
                return;
            }
            if ("POST".equalsIgnoreCase(req.method) && "/shutdown".equals(req.path)) {
                Map<String, Object> result = new LinkedHashMap<String, Object>();
                result.put("shutdown", Boolean.TRUE);
                writeJsonResponse(rawOut, 200, "OK", result, requestOrigin);
                workerPool.submit(new Runnable() { @Override public void run() { close(); } });
                return;
            }

            String workspaceParam = resolveWorkspaceParam(req);
            if (WorkspaceGitHttpHandler.isGitWorkspaceRoute(req.path)) {
                Path wsPath = isBlank(workspaceParam) ? this.defaultWorkspace : resolveCanonicalWorkspacePath(Paths.get(workspaceParam));
                writeJsonResponse(rawOut, 200, "OK", WorkspaceGitHttpHandler.handle(req.method, req.path, parseJsonBody(req.body), wsPath), requestOrigin);
                return;
            }
            if ("GET".equalsIgnoreCase(req.method) && "/github/context".equals(req.path)) {
                Path wsPath = isBlank(workspaceParam) ? this.defaultWorkspace : resolveCanonicalWorkspacePath(Paths.get(workspaceParam));
                writeJsonResponse(rawOut, 200, "OK", gitHubPreviewService.resolveWorkspaceContext(wsPath), requestOrigin);
                return;
            }
            if ("GET".equalsIgnoreCase(req.method) && "/github/preview".equals(req.path)) {
                String owner = req.query.get("owner");
                String repo = req.query.get("repo");
                if (isBlank(owner) || isBlank(repo)) {
                    Path wsPath = isBlank(workspaceParam) ? this.defaultWorkspace : resolveCanonicalWorkspacePath(Paths.get(workspaceParam));
                    Map<String, Object> ctx = gitHubPreviewService.resolveWorkspaceContext(wsPath);
                    if (isBlank(owner) && ctx.get("owner") != null) owner = String.valueOf(ctx.get("owner"));
                    if (isBlank(repo) && ctx.get("repo") != null) repo = String.valueOf(ctx.get("repo"));
                }
                int num;
                try {
                    num = Integer.parseInt(String.valueOf(req.query.get("number")).trim());
                } catch (Exception ex) {
                    throw new IllegalArgumentException("Invalid GitHub number");
                }
                writeJsonResponse(rawOut, 200, "OK",
                        gitHubPreviewService.fetchPreview(owner, repo, num, req.query.get("kind")), requestOrigin);
                return;
            }
            if (!isBlank(workspaceParam) && !"1".equals(req.query.get("peek")) && !"true".equalsIgnoreCase(req.query.get("peek"))) {
                try {
                    workspaceProvisioner.touchLastOpened(Paths.get(workspaceParam));
                } catch (Exception ignored) {
                }
            }
            TuiBridgeService service = getOrCreateWorkspaceService(workspaceParam);
            dispatchRestOrRpc(rawOut, req, service, socket.getInetAddress(), authCtx);
            }
        } catch (HarnessValidationException ex) {
            int code = DaemonDelegationRoutes.mapAuthErrorStatus(ex);
            String reason = code == 401 ? "Unauthorized" : (code == 403 ? "Forbidden" : "Bad Request");
            try {
                Map<String, Object> err = new LinkedHashMap<String, Object>();
                err.put("ok", Boolean.FALSE);
                if (ex.getErrorCode() != null) err.put("errorCode", ex.getErrorCode());
                err.put("error", safeMessage(ex));
                writeJsonResponse(socket.getOutputStream(), code, reason, err, requestOrigin);
            } catch (IOException ignored) {
            }
        } catch (HarnessConflictException ex) {
            try {
                if (ex instanceof io.github.lnyocly.ai4j.harness.fleet.LeaseEpochFencingSupport.LeaseEpochFencedException) {
                    writeJsonResponse(socket.getOutputStream(), 409, "Conflict", ((io.github.lnyocly.ai4j.harness.fleet.LeaseEpochFencingSupport.LeaseEpochFencedException) ex).toErrorPayload(), requestOrigin);
                } else {
                    writeJsonError(socket.getOutputStream(), 409, "Conflict", safeMessage(ex), requestOrigin);
                }
            } catch (IOException ignored) {
            }
        } catch (io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService.DutyBlockedException ex) {
            try { Map<String, Object> err = new LinkedHashMap<String, Object>(); err.put("ok", Boolean.FALSE); err.put("errorCode", ex.getErrorCode()); err.put("error", safeMessage(ex)); writeJsonResponse(socket.getOutputStream(), 409, "Conflict", err, requestOrigin); } catch (IOException ignored) { }
        } catch (IllegalArgumentException ex) {
            try {
                writeJsonError(socket.getOutputStream(), 400, "Bad Request", safeMessage(ex), requestOrigin);
            } catch (IOException ignored) {
            }
        } catch (IllegalStateException ex) {
            try {
                writeJsonError(socket.getOutputStream(), 409, "Conflict", safeMessage(ex), requestOrigin);
            } catch (IOException ignored) {
            }
        } catch (Exception ex) {
            try {
                writeJsonError(socket.getOutputStream(), 500, "Internal Server Error", safeMessage(ex), requestOrigin);
            } catch (IOException ignored) {
            }
        } finally {
            if (!keepOpenForSse) {
                closeQuietly(socket);
            }
        }
    }

    private void dispatchRestOrRpc(OutputStream out, HttpRequest req, TuiBridgeService service, InetAddress clientAddress, DaemonAuthContext authCtx) throws Exception {
        String method = req.method.toUpperCase(Locale.ROOT);
        String path = req.path;
        String origin = req.headers.get("origin");
        ObjectNode body = "/knowledge/mcp".equals(path)
                ? CliJson.parseObjectOrNull(req.body == null ? null : new String(req.body, StandardCharsets.UTF_8))
                : parseJsonBody(req.body);
        DaemonDelegationRoutes.enforceRouteAuthorization(authCtx, method, path, body, service.getHarnessControlPlane(), authClock);

        if ("GET".equals(method) && "/mcp/gateway".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.buildMcpGatewaySnapshot(), origin);
            return;
        }
        if (path.startsWith("/a2ui/")) {
            A2uiDaemonHandler.Response a2uiResp = A2uiDaemonHandler.handle(method, path, body, service.getA2uiBridge());
            writeJsonResponse(out, a2uiResp.status, a2uiResp.statusText, a2uiResp.payload, origin);
            return;
        }
        if (AgUiProtocolAdapter.isAgUiRunPath(path)) {
            AgUiProtocolAdapter.handleHttp(method, body, service, () -> openSseHeaders(out, origin), (st, r, m) -> writeJsonError(out, st, r, m, origin));
            return;
        }
        if ("/knowledge".equals(path) || path.startsWith("/knowledge/")) {
            boolean loopbackClient = io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeLocalPathSupport.isLoopbackRequest(clientAddress, req.headers);
            KnowledgeHttpRoutes.handle(method, path, req.query, req.headers, body,
                    service.getKnowledgeBaseService(), service.getKnowledgeSessionBinder(),
                    new KnowledgeHttpRoutes.HttpResponder() {
                        @Override public void writeJson(int st, String r, Object p) throws IOException { writeJsonResponse(out, st, r, p, origin); }
                        @Override public void writeError(int st, String r, String m) throws IOException { writeJsonError(out, st, r, m, origin); }
                        @Override public void writeBinary(int st, String r, String ct, byte[] b) throws IOException { writeRawBytesResponse(out, st, r, ct, b, origin); }
                        @Override public OutputStream beginSseStream() throws IOException { return openSseHeaders(out, origin); }
                    }, loopbackClient);
            return;
        }
        if ("GET".equals(method) && "/mcp/prompts".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("mcp.prompts", null), origin);
            return;
        }
        if ("GET".equals(method) && "/mcp/resources".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("mcp.resources", null), origin);
            return;
        }
        if ("GET".equals(method) && "/skills".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("skills.list", null), origin);
            return;
        }
        if ("GET".equals(method) && "/stats/heatmap".equals(path)) {
            ObjectNode params = CliJson.newObject();
            String daysStr = req.query.get("days");
            if (daysStr != null) {
                try {
                    params.put("days", Integer.parseInt(daysStr.trim()));
                } catch (NumberFormatException ignored) {
                }
            }
            writeJsonResponse(out, 200, "OK", service.handleRequest("stats.heatmap", params), origin);
            return;
        }
        if ("POST".equals(method) && "/mcp/gateway/reset".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.resetAndReconnectMcpGateway(), origin);
            return;
        }
        if ("POST".equals(method) && "/mcp/toggle".equals(path)) {
            String serverName = body == null ? null : CliJson.getString(body, "server");
            boolean enabled = body != null && body.has("enabled") && body.get("enabled").asBoolean(false);
            writeJsonResponse(out, 200, "OK", service.toggleMcpServer(serverName, enabled), origin);
            return;
        }
        if ("POST".equals(method) && "/mcp/mode".equals(path)) {
            String mode = body == null ? "gateway" : CliJson.getString(body, "mode");
            writeJsonResponse(out, 200, "OK", service.setMcpToolMode(mode), origin);
            return;
        }
        if ("POST".equals(method) && "/mcp/save".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.saveMcpServer(body), origin);
            return;
        }
        if ("POST".equals(method) && "/mcp/delete".equals(path)) {
            String serverName = body == null ? null : CliJson.getString(body, "server");
            writeJsonResponse(out, 200, "OK", service.deleteMcpServer(serverName), origin);
            return;
        }
        if ("POST".equals(method) && "/rpc".equals(path)) {
            if (body == null) {
                throw new IllegalArgumentException("JSON body with `method` is required");
            }
            String rpcMethod = CliJson.getString(body, "method");
            ObjectNode params = CliJson.getObject(body, "params");
            Map<String, Object> direct = HarnessTaskMatchSupport.handleDirectRpc(rpcMethod, params, service.getHarnessControlPlane());
            writeJsonResponse(out, 200, "OK", direct != null ? direct : service.handleRequest(rpcMethod, params), origin);
            return;
        }
        if ("GET".equals(method) && "/initialize".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("initialize", null), origin);
            return;
        }
        if ("GET".equals(method) && "/config".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("config.get", null), origin);
            return;
        }
        if ("POST".equals(method) && "/config/provider".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("config.saveProvider", body), origin);
            return;
        }
        if ("POST".equals(method) && "/config/provider/delete".equals(path)) { writeJsonResponse(out, 200, "OK", service.handleRequest("config.deleteProvider", body), origin); return; }
        if ("POST".equals(method) && "/config/models".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("config.fetchModels", body), origin);
            return;
        }
        if ("POST".equals(method) && "/config/probe".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("config.probeModel", body), origin);
            return;
        }
        if ("GET".equals(method) && "/files/search".equals(path)) {
            ObjectNode params = CliJson.newObject();
            String q = req.query.get("q");
            if (q != null) {
                params.put("query", q);
            }
            String lim = req.query.get("limit");
            if (lim != null) {
                try {
                    params.put("limit", Integer.parseInt(lim));
                } catch (NumberFormatException ignored) {
                }
            }
            writeJsonResponse(out, 200, "OK", service.handleRequest("files.search", params), origin);
            return;
        }
        if ("POST".equals(method) && "/files/search".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("files.search", body), origin);
            return;
        }
        if ("GET".equals(method) && "/files/tree".equals(path)) {
            ObjectNode params = CliJson.newObject();
            if (req.query.get("dir") != null) params.put("dir", req.query.get("dir"));
            if (req.query.get("root") != null) params.put("root", req.query.get("root"));
            writeJsonResponse(out, 200, "OK", service.handleRequest("files.tree", params), origin);
            return;
        }
        if ("GET".equals(method) && "/files/read".equals(path)) {
            ObjectNode params = CliJson.newObject();
            String filePath = req.query.get("path");
            if (filePath != null) {
                params.put("path", filePath);
            }
            writeJsonResponse(out, 200, "OK", service.handleRequest("files.read", params), origin);
            return;
        }
        if ("GET".equals(method) && "/files/diff".equals(path)) {
            ObjectNode params = CliJson.newObject();
            String filePath = req.query.get("path");
            if (filePath != null) {
                params.put("path", filePath);
            }
            writeJsonResponse(out, 200, "OK", service.handleRequest("files.diff", params), origin);
            return;
        }
        if ("GET".equals(method) && "/files/raw".equals(path)) {
            serveRawWorkspaceFile(out, service, req, origin);
            return;
        }
        if ("GET".equals(method) && "/files/preview".equals(path)) {
            ObjectNode params = CliJson.newObject();
            String filePath = req.query.get("path");
            if (filePath != null) {
                params.put("path", filePath);
            }
            writeJsonResponse(out, 200, "OK", service.handleRequest("files.preview", params), origin);
            return;
        }
        if ("POST".equals(method) && "/files/upload".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("files.upload", body), origin);
            return;
        }
        if ("POST".equals(method) && "/files/open-in-app".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("files.openInApp", body), origin);
            return;
        }
        if ("GET".equals(method) && "/team/board".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("team.board", null), origin);
            return;
        }
        if ("POST".equals(method) && "/team/enabled".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("team.setEnabled", body), origin);
            return;
        }
        if ("GET".equals(method) && "/jobs".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("jobs.list", null), origin);
            return;
        }
        if ("POST".equals(method) && "/jobs/output".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("jobs.output", body), origin);
            return;
        }
        if ("POST".equals(method) && "/jobs/kill".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("jobs.kill", body), origin);
            return;
        }
        if ("GET".equals(method) && "/settings".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("settings.get", null), origin);
            return;
        }
        if ("POST".equals(method) && "/settings".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("settings.update", body), origin);
            return;
        }
        Object proxyResp = path.startsWith("/network/proxy/") ? io.github.lnyocly.ai4j.cli.net.DynamicProxyManager.getInstance().handleHttpRoute(method, path, body) : null;
        if (proxyResp != null) { writeJsonResponse(out, 200, "OK", proxyResp, origin); return; }
        if ("GET".equals(method) && "/session/current".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.get", null), origin);
            return;
        }
        if ("GET".equals(method) && "/sessions".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.list", null), origin);
            return;
        }
        if ("POST".equals(method) && "/session/resume".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.resume", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/delete".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.delete", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/rename".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.rename", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/pin".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.pin", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/archive".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.archive", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/autotitle".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.autoTitle", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/compact".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.compact", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/prompt".equals(path)) { writeJsonResponse(out, 202, "Accepted", promptIdempotency.submitPrompt(service, body, req.headers), origin); return; }
        if ("GET".equals(method) && path.startsWith("/session/prompt/")) { writeJsonResponse(out, 200, "OK", promptIdempotency.getPromptStatus(service, URLDecoder.decode(path.substring("/session/prompt/".length()), "UTF-8")), origin); return; }
        if ("POST".equals(method) && "/session/abort".equals(path)) { writeJsonResponse(out, 200, "OK", service.handleRequest("session.abort", body), origin); return; }
        if ("POST".equals(method) && "/session/mode".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.setMode", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/planMode".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.setPlanMode", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/approvalMode".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.setApprovalMode", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/sideQuestion/stream".equals(path)) {
            handleSideQuestionStream(out, req, service, body);
            return;
        }
        if ("POST".equals(method) && "/session/sideQuestion".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.sideQuestion", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/queue/clear".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.queue.clear", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/queue/remove".equals(path)) { writeJsonResponse(out, 200, "OK", service.handleRequest("session.queue.remove", body), origin); return; }
        if ("POST".equals(method) && "/session/queue/steer".equals(path)) { writeJsonResponse(out, 200, "OK", service.handleRequest("session.queue.steer", body), origin); return; }
        if ("POST".equals(method) && "/session/reasoning".equals(path)) { writeJsonResponse(out, 200, "OK", service.handleRequest("session.setReasoning", body), origin); return; }
        if ("POST".equals(method) && "/session/runtime".equals(path)) { writeJsonResponse(out, 200, "OK", service.handleRequest("session.setRuntime", body), origin); return; }
        if ("POST".equals(method) && "/session/approve".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.approve", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/answer".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.answer", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/undo".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.undo", body), origin);
            return;
        }
        if ("GET".equals(method) && "/session/checkpoints".equals(path)) {
            ObjectNode params = CliJson.newObject();
            String sid = req.query.get("sessionId");
            if (sid != null) {
                params.put("sessionId", sid);
            }
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.checkpoints", params), origin);
            return;
        }
        if ("POST".equals(method) && "/session/rewind".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.rewind", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/redo".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.redo", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/fork".equals(path)) {
            Map<String, Object> forkRes = service.handleRequest("session.fork", body);
            Object wtObj = forkRes == null ? null : forkRes.get("worktreePath");
            if (wtObj != null && !isBlank(String.valueOf(wtObj))) {
                Path wtDir = Paths.get(String.valueOf(wtObj)).toAbsolutePath().normalize();
                if (Files.isDirectory(wtDir)) {
                    try {
                        workspaceProvisioner.registerLocal(wtDir, forkRes.get("title") == null ? null : String.valueOf(forkRes.get("title")));
                    } catch (Exception ignored) {
                    }
                    getOrCreateWorkspaceService(wtDir.toString());
                }
            }
            writeJsonResponse(out, 200, "OK", forkRes, origin);
            return;
        }
        if ("POST".equals(method) && "/session/dismiss-interrupted".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.dismissInterrupted", body), origin);
            return;
        }
        if ("GET".equals(method) && "/session/export".equals(path)) {
            ObjectNode params = CliJson.newObject();
            String incTools = req.query.get("includeTools");
            if (incTools != null) {
                params.put("includeTools", "true".equalsIgnoreCase(incTools.trim()) || "1".equals(incTools.trim()));
            }
            String sid = req.query.get("sessionId");
            if (sid != null) {
                params.put("sessionId", sid);
            }
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.export", params), origin);
            return;
        }
        if ("GET".equals(method) && "/session/trajectory".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.trajectory", null), origin);
            return;
        }
        if ("GET".equals(method) && "/memory/list".equals(path)) {
            ObjectNode params = CliJson.newObject();
            String scope = req.query.get("scope");
            if (scope != null) {
                params.put("scope", scope);
            }
            String type = req.query.get("type");
            if (type != null) {
                params.put("type", type);
            }
            writeJsonResponse(out, 200, "OK", service.handleRequest("memory.list", params), origin);
            return;
        }
        if ("POST".equals(method) && "/memory/save".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("memory.save", body), origin);
            return;
        }
        if ("POST".equals(method) && "/memory/delete".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("memory.delete", body), origin);
            return;
        }
        if ("POST".equals(method) && "/memory/import-claude".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("memory.importClaude", body), origin);
            return;
        }
        if ("POST".equals(method) && "/session/clear".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("session.clear", body), origin);
            return;
        }
        if ("GET".equals(method) && "/plugins".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("plugins.list", null), origin);
            return;
        }
        if ("GET".equals(method) && "/plugins/registries".equals(path)) {
            writeJsonResponse(out, 200, "OK", sharedPluginManager.listPluginRegistries(), origin);
            return;
        }
        if ("POST".equals(method) && "/plugins/registries".equals(path)) {
            String action = body == null ? null : CliJson.getString(body, "action");
            String url = body == null ? null : CliJson.getString(body, "url");
            String name = body == null ? null : CliJson.getString(body, "name");
            String id = body == null ? null : CliJson.getString(body, "id");
            writeJsonResponse(out, 200, "OK",
                    sharedPluginManager.handleRegistryAction(action, url, name, id), origin);
            return;
        }
        if ("POST".equals(method) && "/plugins/install".equals(path)) {
            Map<String, Object> res = service.handleRequest("plugins.install", body);
            broadcastPluginsUpdatedToOtherWorkspaces(service);
            writeJsonResponse(out, 200, "OK", res, origin);
            return;
        }
        if ("POST".equals(method) && "/plugins/toggle".equals(path)) {
            Map<String, Object> res = service.handleRequest("plugins.toggle", body);
            broadcastPluginsUpdatedToOtherWorkspaces(service);
            writeJsonResponse(out, 200, "OK", res, origin);
            return;
        }
        if ("POST".equals(method) && "/plugins/reload".equals(path)) {
            Map<String, Object> res = service.handleRequest("plugins.reload", body);
            broadcastPluginsUpdatedToOtherWorkspaces(service);
            writeJsonResponse(out, 200, "OK", res, origin);
            return;
        }
        if ("POST".equals(method) && "/plugins/update".equals(path)) {
            Map<String, Object> res = service.handleRequest("plugins.update", body);
            broadcastPluginsUpdatedToOtherWorkspaces(service);
            writeJsonResponse(out, 200, "OK", res, origin);
            return;
        }
        if ("POST".equals(method) && "/plugins/remove".equals(path)) {
            Map<String, Object> res = service.handleRequest("plugins.remove", body);
            broadcastPluginsUpdatedToOtherWorkspaces(service);
            writeJsonResponse(out, 200, "OK", res, origin);
            return;
        }
        if ("GET".equals(method) && path.startsWith("/plugins/") && path.contains("/assets/")) {
            servePluginStaticAsset(out, path, origin, null);
            return;
        }
        // ---- Harness 2.0 Control Plane REST API ----
        if (DaemonDelegationRoutes.isDelegationPath(path)) {
            DaemonDelegationRoutes.Response delResp = DaemonDelegationRoutes.handleHttp(method, path, req.query, body, authCtx, service.getHarnessControlPlane(), authClock);
            writeJsonResponse(out, delResp.status, delResp.statusText, delResp.payload, origin);
            return;
        }
        DaemonDutyRoutes.Response dr = DaemonDutyRoutes.tryHandleHttp(method, path, body, authCtx, service, authClock);
        if (dr != null) { writeJsonResponse(out, dr.status, dr.statusText, dr.payload, origin); return; }
        DaemonDutyRoutes.Response rcr = DaemonResidentCeoRoutes.tryHandleHttp(method, path, req.query, body, authCtx, service.getHarnessAmbientDaemon() == null ? null : service.getHarnessAmbientDaemon().getResidentCeoService());
        if (rcr != null) { writeJsonResponse(out, rcr.status, rcr.statusText, rcr.payload, origin); return; }
        DaemonNativeHaRoutes.Response nhr = DaemonNativeHaRoutes.tryHandleHttp(method, path, req.query, body, authCtx, service.getHarnessControlPlane(), authClock);
        if (nhr != null) { writeJsonResponse(out, nhr.status, nhr.statusText, nhr.payload, origin); return; }
        if (path.equals("/harness/da-sessions") || path.startsWith("/harness/da-sessions/")) { HarnessDaSessionRoutes.Response dsResp = daSessionRoutes.handleHttp(method, path, req.query, body, service.getHarnessControlPlane().getWorkspacePath(), authCtx); writeJsonResponse(out, dsResp.status, dsResp.statusText, dsResp.payload, origin); return; }
        if (path.startsWith("/harness/decisions/")) {
            HarnessDecisionsRoutes.Response decResp = HarnessDecisionsRoutes.handleHttp(method, path, body, service.getHarnessControlPlane().getDecisionsRuntime());
            writeJsonResponse(out, decResp.status, decResp.statusText, decResp.payload, origin);
            return;
        }
        if ("POST".equals(method) && "/harness/conflict/resolve".equals(path)) {
            HarnessConflictRoutes.Response cr = HarnessConflictRoutes.handleResolve(body, service.getHarnessControlPlane(), fleetEdgeManager);
            writeJsonResponse(out, cr.status, cr.statusText, cr.payload, origin);
            return;
        }
        if ("GET".equals(method) && "/harness/overview".equals(path)) {
            ObjectNode params = CliJson.newObject();
            String actorId = req.query.get("actorId");
            if (actorId != null) { params.put("actorId", actorId); }
            writeJsonResponse(out, 200, "OK", service.handleRequest("harness.overview", params), origin);
            return;
        }
        if ("GET".equals(method) && "/harness/tasks/match".equals(path)) { writeJsonResponse(out, 200, "OK", service.getHarnessControlPlane().matchTasks(HarnessTaskMatchSupport.paramsFromQuery(req.query)), origin); return; }
        if ("POST".equals(method) && "/harness/tasks/match".equals(path)) { writeJsonResponse(out, 200, "OK", service.getHarnessControlPlane().matchTasks(body), origin); return; }
        if ("POST".equals(method) && "/harness/evidence/record".equals(path)) { writeJsonResponse(out, 200, "OK", service.getHarnessControlPlane().recordEvidence(body), origin); return; }
        if ("GET".equals(method) && "/harness/nodes".equals(path)) { writeJsonResponse(out, 200, "OK", service.handleRequest("harness.node.list", null), origin); return; }
        if ("GET".equals(method) && "/harness/settings".equals(path)) { writeJsonResponse(out, 200, "OK", service.handleRequest("harness.settings.get", null), origin); return; }
        if ("GET".equals(method) && "/harness/goal".equals(path)) { writeJsonResponse(out, 200, "OK", service.handleRequest("harness.goal.get", null), origin); return; }
        if ("GET".equals(method) && "/harness/agents".equals(path)) { writeJsonResponse(out, 200, "OK", service.handleRequest("harness.agents.snapshot", null), origin); return; }
        if ("GET".equals(method) && "/harness/runtimes".equals(path)) {
            ObjectNode params = CliJson.newObject();
            String refresh = req.query.get("refresh");
            if ("true".equalsIgnoreCase(refresh) || "1".equals(refresh)) {
                params.put("refresh", true);
            }
            writeJsonResponse(out, 200, "OK", service.handleRequest("harness.runtime.list", params), origin);
            return;
        }
        if ("GET".equals(method) && "/harness/runtime/pool".equals(path)) { writeJsonResponse(out, 200, "OK", service.handleRequest("harness.runtime.pool.status", null), origin); return; }
        if ("GET".equals(method) && ("/a2a/server/status".equals(path) || "/harness/a2a/server/status".equals(path))) { writeJsonResponse(out, 200, "OK", service.handleRequest("a2a.server.status", null), origin); return; }
        if ("POST".equals(method) && ("/a2a/server/start".equals(path) || "/harness/a2a/server/start".equals(path))) { writeJsonResponse(out, 200, "OK", service.handleRequest("a2a.server.start", body), origin); return; }
        if ("POST".equals(method) && ("/a2a/server/stop".equals(path) || "/harness/a2a/server/stop".equals(path))) { writeJsonResponse(out, 200, "OK", service.handleRequest("a2a.server.stop", body), origin); return; }
        if ("GET".equals(method) && "/harness/ambient/status".equals(path)) {
            writeJsonResponse(out, 200, "OK", service.handleRequest("harness.ambient.status", null), origin);
            return;
        }
        if ("POST".equals(method) && path.startsWith("/harness/")) {
            String rpcMethod = mapHarnessPostPathToRpc(path);
            if (rpcMethod != null) {
                writeJsonResponse(out, 200, "OK", service.handleRequest(rpcMethod, body), origin);
                return;
            }
        }
        // ---- Fleet Center Multi-Machine Edge Protocol (/fleet/*) ----
        if (path.startsWith("/fleet/")) {
            if (handleFleetRoute(out, method, path, req, service.getHarnessControlPlane().getFleetCenter(), origin)) {
                return;
            }
        }
        writeJsonError(out, 404, "Not Found", "Unknown route: " + method + " " + path, origin);
    }

    static String mapHarnessPostPathToRpc(String path) {
        if ("/harness/settings".equals(path)) return "harness.settings.update";
        if ("/harness/trace".equals(path)) return "harness.trace";
        if ("/harness/goal".equals(path)) return "harness.goal.manage";
        if ("/harness/runtime/create".equals(path)) return "harness.runtime.create";
        if ("/harness/runtime/remove".equals(path)) return "harness.runtime.remove";
        if ("/harness/runtime/probe".equals(path)) return "harness.runtime.probe";
        if ("/harness/runtime/detect".equals(path)) return "harness.runtime.detect";
        if ("/harness/runtime/cancel".equals(path)) return "harness.runtime.cancel";
        if ("/harness/subagent/run".equals(path)) return "harness.subagent.run";
        if ("/harness/team/run".equals(path)) return "harness.team.run";
        if ("/harness/worker/dispatch".equals(path)) return "harness.worker.dispatch";
        if ("/harness/worker/wait".equals(path)) return "harness.worker.wait";
        if ("/harness/worker/cancel".equals(path)) return "harness.worker.cancel";
        if ("/harness/worktree/merge".equals(path)) return "harness.worktree.merge";
        if ("/harness/reviewer/dispatch".equals(path)) return "harness.reviewer.dispatch";
        if ("/harness/task/create".equals(path)) return "harness.task.create";
        if ("/harness/task/start".equals(path)) return "harness.task.start";
        if ("/harness/task/transition".equals(path)) return "harness.task.transition";
        if ("/harness/task/submit".equals(path)) return "harness.task.submit";
        if ("/harness/task/complete".equals(path)) return "harness.task.complete";
        if ("/harness/delivery/certificate".equals(path)) return "harness.delivery.certificate";
        if ("/harness/review/submit".equals(path)) return "harness.review.submit";
        if ("/harness/consent/sign".equals(path)) return "harness.consent.sign";
        if ("/harness/escalation/answer".equals(path)) return "harness.escalation.answer";
        if ("/harness/steer".equals(path)) return "harness.steer";
        if ("/harness/explain".equals(path)) return "harness.explain";
        if ("/harness/task/docs".equals(path)) return "harness.task.docs";
        if ("/harness/inspect".equals(path)) return "harness.inspect";
        if ("/harness/work/create".equals(path)) return "harness.work.create";
        if ("/harness/todo/create".equals(path)) return "harness.todo.create";
        if ("/harness/todo/promote".equals(path)) return "harness.todo.promote";
        if ("/harness/fact/record".equals(path)) return "harness.fact.record";
        if ("/harness/decision/propose".equals(path)) return "harness.decision.propose";
        if ("/harness/decision/resolve".equals(path)) return "harness.decision.resolve";
        if ("/harness/decision/reckon".equals(path)) return "harness.decision.reckon";
        if ("/harness/blueprint/register".equals(path)) return "harness.blueprint.register";
        if ("/harness/blueprint/rollback".equals(path)) return "harness.blueprint.rollback";
        if ("/harness/schedule/create".equals(path)) return "harness.schedule.create";
        if ("/harness/schedule/toggle".equals(path)) return "harness.schedule.toggle";
        if ("/harness/schedule/trigger".equals(path)) return "harness.schedule.trigger";
        if ("/harness/ambient/update".equals(path)) return "harness.ambient.update";
        if ("/harness/ambient/tick".equals(path)) return "harness.ambient.tick";
        if ("/harness/channel/save".equals(path)) return "harness.channel.save";
        if ("/harness/channel/remove".equals(path)) return "harness.channel.remove";
        if ("/harness/channel/test".equals(path)) return "harness.channel.test";
        if ("/harness/dream/run".equals(path)) return "harness.dream.run";
        if ("/harness/dream/brief".equals(path)) return "harness.dream.brief";
        if ("/harness/dream/proposal/adopt".equals(path)) return "harness.dream.proposal.adopt";
        if ("/harness/dream/proposal/dismiss".equals(path)) return "harness.dream.proposal.dismiss";
        if ("/harness/memory/note".equals(path)) return "harness.memory.note";
        if ("/harness/proactive/feedback".equals(path)) return "harness.proactive.feedback";
        if ("/harness/squad/start".equals(path)) return "harness.squad.start";
        if ("/harness/ledger/rebuild".equals(path)) return "harness.ledger.rebuild";
        if ("/harness/node/add".equals(path)) return "harness.node.add";
        if ("/harness/node/remove".equals(path)) return "harness.node.remove";
        if ("/harness/node/probe".equals(path)) return "harness.node.probe";
        if ("/harness/fleet/join".equals(path)) return "harness.fleet.join";
        if ("/harness/fleet/unregister".equals(path)) return "harness.fleet.unregister";
        if ("/harness/overlaps/preview".equals(path)) return "harness.overlaps.preview";
        if ("/harness/relation/add".equals(path)) return "harness.relation.add";
        return HarnessRuntimePoolRoutes.mapPostPathToRpc(path);
    }

    private boolean handleFleetRoute(OutputStream out,
                                     String method,
                                     String path,
                                     HttpRequest req,
                                     FleetCenterService fleetCenter,
                                     String origin) throws IOException {
        String rawBody = req.body == null ? "" : new String(req.body, StandardCharsets.UTF_8);
        if ("POST".equals(method) && "/fleet/edge/join".equals(path)) {
            EdgeJoinRequest r = HarnessJson.fromJson(rawBody, EdgeJoinRequest.class);
            writeJsonResponse(out, 200, "OK", fleetCenter.edgeJoin(r), origin);
            return true;
        }
        if ("POST".equals(method) && "/fleet/edge/sync".equals(path)) {
            EdgeSyncRequest r = HarnessJson.fromJson(rawBody, EdgeSyncRequest.class);
            writeJsonResponse(out, 200, "OK", fleetCenter.edgeSync(r), origin);
            return true;
        }
        if ("POST".equals(method) && "/fleet/executions/pull".equals(path)) {
            ClaimPullRequest r = HarnessJson.fromJson(rawBody, ClaimPullRequest.class);
            writeJsonResponse(out, 200, "OK", fleetCenter.pullClaimableExecutions(r), origin);
            return true;
        }
        if ("POST".equals(method) && "/fleet/executions/claim".equals(path)) {
            ExecutionClaimRequest r = HarnessJson.fromJson(rawBody, ExecutionClaimRequest.class);
            writeJsonResponse(out, 200, "OK", fleetCenter.claimExecution(r), origin);
            return true;
        }
        if ("POST".equals(method) && "/fleet/executions/outcome".equals(path)) {
            ExecutionOutcomeRequest r = HarnessJson.fromJson(rawBody, ExecutionOutcomeRequest.class);
            writeJsonResponse(out, 200, "OK", fleetCenter.persistOutcome(r), origin);
            return true;
        }
        if ("GET".equals(method) && "/fleet/agenda".equals(path)) {
            String nodeId = req.headers.get(HttpFleetServer.HEADER_NODE_ID.toLowerCase(Locale.ROOT));
            String token = req.headers.get(HttpFleetServer.HEADER_CREDENTIAL_TOKEN.toLowerCase(Locale.ROOT));
            writeJsonResponse(out, 200, "OK",
                    fleetCenter.fetchAgenda(nodeId, token, req.query.get("actorId"), req.query.get("scopeKey")), origin);
            return true;
        }
        if ("GET".equals(method) && "/fleet/orphans".equals(path)) {
            writeJsonResponse(out, 200, "OK", fleetCenter.listOrphanExports(req.query.get("scopeKey")), origin);
            return true;
        }
        return false;
    }

    private OutputStream openSseHeaders(OutputStream out, String origin) throws IOException {
        StringBuilder headers = new StringBuilder();
        headers.append("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream; charset=UTF-8\r\nCache-Control: no-cache, no-transform\r\nConnection: close\r\nX-Accel-Buffering: no\r\n");
        appendCorsHeaders(headers, origin);
        headers.append("\r\n");
        out.write(headers.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();
        return out;
    }

    private void handleSideQuestionStream(final OutputStream out,
                                          HttpRequest req,
                                          TuiBridgeService service,
                                          ObjectNode body) throws IOException {
        String origin = req.headers.get("origin");
        StringBuilder headers = new StringBuilder();
        headers.append("HTTP/1.1 200 OK\r\n");
        headers.append("Content-Type: text/event-stream; charset=UTF-8\r\n");
        headers.append("Cache-Control: no-cache, no-transform\r\n");
        headers.append("Connection: close\r\n");
        headers.append("X-Accel-Buffering: no\r\n");
        appendCorsHeaders(headers, origin);
        headers.append("\r\n");
        synchronized (out) {
            out.write(headers.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
        try {
            Map<String, Object> result = service.streamSideQuestion(body, new Consumer<String>() {
                @Override
                public void accept(String delta) {
                    if (delta == null || delta.isEmpty()) {
                        return;
                    }
                    Map<String, Object> payload = new LinkedHashMap<String, Object>();
                    payload.put("text", delta);
                    String frame = "event: delta\ndata: " + CliJson.toJson(payload) + "\n\n";
                    synchronized (out) {
                        try {
                            out.write(frame.getBytes(StandardCharsets.UTF_8));
                            out.flush();
                        } catch (IOException ex) {
                            throw new RuntimeException(ex);
                        }
                    }
                }
            });
            String doneFrame = "event: done\ndata: " + CliJson.toJson(result) + "\n\n";
            synchronized (out) {
                out.write(doneFrame.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (Exception ex) {
            Map<String, Object> errPayload = new LinkedHashMap<String, Object>();
            errPayload.put("error", safeMessage(ex));
            String errFrame = "event: error\ndata: " + CliJson.toJson(errPayload) + "\n\n";
            synchronized (out) {
                try {
                    out.write(errFrame.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private void handleSseStream(Socket socket, OutputStream out, HttpRequest req) {
        String workspaceParam = resolveWorkspaceParam(req);
        TuiBridgeService service = getOrCreateWorkspaceService(workspaceParam);
        final SseClient client = new SseClient(socket, out);
        sseClients.add(client);

        AutoCloseable subscription = null;
        try {
            StringBuilder headers = new StringBuilder();
            headers.append("HTTP/1.1 200 OK\r\n");
            headers.append("Content-Type: text/event-stream; charset=UTF-8\r\n");
            headers.append("Cache-Control: no-cache, no-transform\r\n");
            headers.append("Connection: keep-alive\r\n");
            headers.append("X-Accel-Buffering: no\r\n");
            appendCorsHeaders(headers, req.headers.get("origin"));
            headers.append("\r\n");
            client.writeRaw(headers.toString());

            long lastEventId = parseLastEventId(req);
            final java.util.concurrent.atomic.AtomicLong highWaterId = new java.util.concurrent.atomic.AtomicLong(lastEventId);

            // Subscribe BEFORE sending initial snapshot/replay so no live event is missed
            subscription = service.subscribeEvents(new Consumer<TuiBridgeService.BridgeEvent>() {
                @Override
                public void accept(TuiBridgeService.BridgeEvent event) {
                    if (event.getId() > 0L && event.getId() <= highWaterId.get()) {
                        return;
                    }
                    if (!client.sendEvent(event.getId(), event.getEvent(), event.getData())) {
                        sseClients.remove(client);
                        client.close();
                    }
                }
            });

            if (!client.sendEvent(0L, "ready", service.buildInitializeResult())) {
                return;
            }
            if (lastEventId > 0L) {
                List<TuiBridgeService.BridgeEvent> missed = service.getEventsAfter(lastEventId);
                for (TuiBridgeService.BridgeEvent ev : missed) {
                    if (!client.sendEvent(ev.getId(), ev.getEvent(), ev.getData())) {
                        return;
                    }
                    if (ev.getId() > highWaterId.get()) {
                        highWaterId.set(ev.getId());
                    }
                }
            }

            // Block until client closes socket or daemon shuts down
            InputStream in = socket.getInputStream();
            byte[] buf = new byte[64];
            while (running.get() && !client.isClosed()) {
                int read = in.read(buf);
                if (read < 0) {
                    break;
                }
            }
        } catch (IOException ignored) {
        } finally {
            if (subscription != null) {
                try {
                    subscription.close();
                } catch (Exception ignored) {
                }
            }
            sseClients.remove(client);
            client.close();
        }
    }

    private static long parseLastEventId(HttpRequest req) {
        if (req == null) {
            return 0L;
        }
        String raw = req.headers.get("last-event-id");
        if (isBlank(raw)) {
            raw = req.query.get("lastEventId");
        }
        if (isBlank(raw)) {
            return 0L;
        }
        try {
            return Math.max(0L, Long.parseLong(raw.trim()));
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    private void sendSseHeartbeats() {
        for (SseClient client : new ArrayList<SseClient>(sseClients)) {
            if (!client.sendComment("keepalive")) {
                sseClients.remove(client);
                client.close();
            }
        }
    }

    private TuiBridgeService getOrCreateWorkspaceService(String rawWorkspace) {
        Path normalized = resolveCanonicalWorkspacePath(isBlank(rawWorkspace)
                ? defaultWorkspace
                : Paths.get(rawWorkspace));
        final String key = canonicalWorkspaceKey(normalized);
        TuiBridgeService existing = workspaces.get(key);
        if (existing != null) {
            return existing;
        }
        final TuiBridgeService created = new TuiBridgeService(
                normalized, env, properties, providerOverride, protocolOverride, modelOverride,
                apiKeyOverride, baseUrlOverride, approvalMode, noSession, verbose,
                agentFactorySupplier, sharedPluginManager, sharedPersonalKnowledge);
        created.getHarnessControlPlane().setCenterBindings(centerBindingRoutes.bindingRegistryStore());
        created.getHarnessControlPlane().setRemoteCenterSessions(centerBindingRoutes.remoteSessionStore());
        TuiBridgeService race = workspaces.putIfAbsent(key, created);
        if (race != null) {
            created.close();
            return race;
        }
        created.setRagModelsBroadcastListener(patch -> broadcastRagModelsReload(created, patch));
        WorkspaceProvisioningService.WorkspaceRecord savedRec = workspaceProvisioner.getRecord(normalized.toString());
        if (savedRec != null) { created.updateWorkspaceFolders(savedRec.name, WorkspaceFolderSupport.toCodingFolders(savedRec.additionalFolders)); }
        String localAgentToken = authToken == null ? null : authManager.issueScopedCredential(io.github.lnyocly.ai4j.harness.ActorKind.AGENT, "knowledge-mcp:" + key, null, 0L).getToken();
        created.bindLocalDaemonEndpoint(() -> io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeMcpHandler.normalizeLoopbackUrl(host, boundPort), localAgentToken);
        created.warmUpAsync();
        return created;
    }

    private void broadcastRagModelsReload(TuiBridgeService source, Map<String, Object> ragModelsSection) {
        for (TuiBridgeService ws : workspaces.values()) { if (ws != null && ws != source) ws.reloadRagModelsConfig(ragModelsSection); }
    }

    private Map<String, Object> buildHealthPayload() {
        Map<String, Object> health = new LinkedHashMap<String, Object>();
        health.put("ok", Boolean.TRUE);
        health.put("service", "ai4j-cli-daemon");
        health.put("host", host);
        health.put("port", Integer.valueOf(boundPort));
        health.put("workspaceCount", Integer.valueOf(workspaces.size()));
        health.put("sseClients", Integer.valueOf(sseClients.size()));
        health.put("javaVersion", DaemonRuntimeExecutors.javaRuntimeVersion());
        health.put("virtualThreads", Boolean.valueOf(workerPoolHandle.virtualThreads));
        FleetEdgeMultiCenterManager edgeMgr = this.fleetEdgeManager;
        if (edgeMgr != null && edgeMgr.hasRunners()) {
            health.put("fleetEdge", edgeMgr.statusSnapshot());
        }
        return health;
    }

    private Map<String, Object> buildWorkspacesPayload() {
        return DaemonWorkspaceSupport.buildWorkspacesPayload(workspaces, workspaceProvisioner, resolveBuiltinDefaultWorkspace());
    }

    private String resolveWorkspaceParam(HttpRequest req) {
        return DaemonWorkspaceSupport.resolveWorkspaceParam(req.query, req.headers, defaultWorkspace);
    }

    private void writeDaemonInfoFile() {
        if (daemonInfoFile == null) {
            return;
        }
        try {
            Path parent = daemonInfoFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, Object> info = new LinkedHashMap<String, Object>();
            info.put("url", getUrl());
            info.put("host", host);
            info.put("port", Integer.valueOf(boundPort));
            if (authToken != null) {
                info.put("token", authToken);
            }
            info.put("startedAt", Long.valueOf(System.currentTimeMillis()));
            Files.write(daemonInfoFile, CliJson.toPrettyJsonBytes(info));
        } catch (IOException ignored) {
        }
    }

    private void deleteOwnDaemonInfoFile() {
        if (daemonInfoFile == null || !Files.exists(daemonInfoFile)) {
            return;
        }
        try {
            ObjectNode current = CliJson.parseObject(Files.readAllBytes(daemonInfoFile));
            int filePort = current == null ? -1 : CliJson.getIntValue(current, "port");
            if (filePort == boundPort) {
                Files.deleteIfExists(daemonInfoFile);
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private HttpRequest readHttpRequest(InputStream in) throws IOException {
        String requestLine = readAsciiLine(in);
        if (requestLine == null || requestLine.isEmpty()) {
            return null;
        }
        String[] parts = requestLine.split(" ");
        if (parts.length < 2) {
            throw new IllegalArgumentException("Malformed HTTP request line");
        }
        String method = parts[0].trim();
        String rawTarget = parts[1].trim();
        String path = rawTarget;
        Map<String, String> query = new LinkedHashMap<String, String>();
        int qIdx = rawTarget.indexOf('?');
        if (qIdx >= 0) {
            path = rawTarget.substring(0, qIdx);
            parseQueryString(rawTarget.substring(qIdx + 1), query);
        }

        Map<String, String> headers = new LinkedHashMap<String, String>();
        int contentLength = 0;
        String line;
        while ((line = readAsciiLine(in)) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String value = line.substring(colon + 1).trim();
                headers.put(name, value);
                if ("content-length".equals(name)) {
                    try {
                        contentLength = Integer.parseInt(value);
                    } catch (NumberFormatException ex) {
                        throw new IllegalArgumentException("Invalid Content-Length header");
                    }
                }
            }
        }
        if (contentLength < 0 || contentLength > MAX_REQUEST_BODY_BYTES) {
            throw new IllegalArgumentException("Request body too large: " + contentLength);
        }
        byte[] body = new byte[contentLength];
        int offset = 0;
        while (offset < contentLength) {
            int read = in.read(body, offset, contentLength - offset);
            if (read < 0) {
                break;
            }
            offset += read;
        }
        return new HttpRequest(method, path, query, headers, body);
    }

    private String readAsciiLine(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(128);
        int b;
        boolean sawAny = false;
        while ((b = in.read()) != -1) {
            sawAny = true;
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                buffer.write(b);
                if (buffer.size() > MAX_HEADER_LINE_BYTES) {
                    throw new IllegalArgumentException("HTTP header line too long");
                }
            }
        }
        if (!sawAny && buffer.size() == 0) {
            return null;
        }
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }

    private void parseQueryString(String rawQuery, Map<String, String> out) {
        if (isBlank(rawQuery)) {
            return;
        }
        String[] pairs = rawQuery.split("&");
        for (String pair : pairs) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair;
            String v = eq >= 0 ? pair.substring(eq + 1) : "";
            try {
                out.put(URLDecoder.decode(k, "UTF-8"), URLDecoder.decode(v, "UTF-8"));
            } catch (Exception ignored) {
                out.put(k, v);
            }
        }
    }

    private ObjectNode parseJsonBody(byte[] body) {
        if (body == null || body.length == 0) {
            return null;
        }
        return CliJson.parseObject(body);
    }

    private void writeJsonResponse(OutputStream out,
                                   int status,
                                   String reason,
                                   Object payload,
                                   String requestOrigin) throws IOException {
        byte[] jsonBytes = CliJson.toJson(payload).getBytes(StandardCharsets.UTF_8);
        StringBuilder headers = new StringBuilder();
        headers.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n");
        headers.append("Content-Type: application/json; charset=UTF-8\r\n");
        headers.append("Content-Length: ").append(jsonBytes.length).append("\r\n");
        headers.append("Connection: close\r\n");
        appendCorsHeaders(headers, requestOrigin);
        headers.append("\r\n");
        out.write(headers.toString().getBytes(StandardCharsets.UTF_8));
        out.write(jsonBytes);
        out.flush();
    }

    private void writeRawHttpResponse(OutputStream out,
                                      int status,
                                      String contentType,
                                      String body,
                                      String requestOrigin) throws IOException {
        byte[] bytes = (body == null ? "" : body).getBytes(StandardCharsets.UTF_8);
        String reason = status == 200 ? "OK"
                : (status == 401 ? "Unauthorized"
                : (status == 404 ? "Not Found"
                : (status == 405 ? "Method Not Allowed" : "Error")));
        String ct = (contentType == null || contentType.trim().isEmpty())
                ? "application/json; charset=UTF-8"
                : contentType;
        StringBuilder headers = new StringBuilder();
        headers.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n");
        headers.append("Content-Type: ").append(ct).append("\r\n");
        headers.append("Content-Length: ").append(bytes.length).append("\r\n");
        headers.append("Connection: close\r\n");
        appendCorsHeaders(headers, requestOrigin);
        headers.append("\r\n");
        out.write(headers.toString().getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.flush();
    }

    private void writeJsonError(OutputStream out, int status, String reason, String message) throws IOException {
        writeJsonError(out, status, reason, message, null);
    }

    private void writeJsonError(OutputStream out,
                                int status,
                                String reason,
                                String message,
                                String requestOrigin) throws IOException {
        Map<String, Object> err = new LinkedHashMap<String, Object>();
        err.put("ok", Boolean.FALSE);
        err.put("error", message);
        writeJsonResponse(out, status, reason, err, requestOrigin);
    }

    private void writeEmptyResponse(OutputStream out, int status, String reason, String requestOrigin) throws IOException {
        StringBuilder headers = new StringBuilder();
        headers.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n");
        headers.append("Content-Length: 0\r\n");
        headers.append("Connection: close\r\n");
        appendCorsHeaders(headers, requestOrigin);
        headers.append("\r\n");
        out.write(headers.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private void writeRawBytesResponse(OutputStream out, int status, String reason,
                                       String contentType, byte[] body, String requestOrigin) throws IOException {
        writeRawBytesResponse(out, status, reason, contentType, body, requestOrigin, null);
    }

    private void writeRawBytesResponse(OutputStream out, int status, String reason,
                                       String contentType, byte[] body, String requestOrigin, String setCookieHeader) throws IOException {
        StringBuilder headers = new StringBuilder();
        headers.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n");
        headers.append("Content-Type: ").append(contentType).append("\r\n");
        headers.append("Content-Length: ").append(body.length).append("\r\n");
        headers.append("Cache-Control: no-cache\r\n");
        headers.append("X-Content-Type-Options: nosniff\r\n");
        headers.append("X-Frame-Options: DENY\r\n");
        headers.append("Content-Security-Policy: frame-ancestors 'none'\r\n");
        if (setCookieHeader != null) headers.append("Set-Cookie: ").append(setCookieHeader).append("\r\n");
        appendCorsHeaders(headers, requestOrigin);
        headers.append("Connection: close\r\n");
        headers.append("\r\n");
        out.write(headers.toString().getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    private boolean hasWebUi() {
        Path root = this.webRootDir;
        return root != null && Files.isRegularFile(root.resolve("index.html"));
    }

    private static boolean isApiPath(String path) {
        if (path == null) {
            return false;
        }
        return path.startsWith("/api/")
                || "/health".equals(path)
                || "/event".equals(path)
                || path.startsWith("/events/")
                || "/workspaces".equals(path)
                || path.startsWith("/workspaces/")
                || "/shutdown".equals(path)
                || "/rpc".equals(path)
                || "/initialize".equals(path)
                || "/config".equals(path)
                || path.startsWith("/config/")
                || path.startsWith("/mcp/")
                || "/knowledge".equals(path)
                || path.startsWith("/knowledge/")
                || "/skills".equals(path)
                || path.startsWith("/skills/")
                || "/stats".equals(path)
                || path.startsWith("/stats/")
                || path.startsWith("/fs/")
                || path.startsWith("/files/")
                || "/jobs".equals(path)
                || path.startsWith("/jobs/")
                || "/settings".equals(path)
                || path.startsWith("/settings/")
                || "/team".equals(path)
                || path.startsWith("/team/")
                || "/sessions".equals(path)
                || path.startsWith("/session/")
                || "/memory".equals(path)
                || path.startsWith("/memory/")
                || "/plugins".equals(path)
                || path.startsWith("/plugins/")
                || "/a2ui".equals(path) || path.startsWith("/a2ui/") || "/a2a".equals(path) || path.startsWith("/a2a/")
                || "/harness".equals(path) || path.startsWith("/harness/")
                || "/fleet".equals(path) || path.startsWith("/fleet/") || "/mesh".equals(path) || path.startsWith("/mesh/") || "/hub".equals(path) || path.startsWith("/hub/")
                || "/remote".equals(path) || path.startsWith("/remote/") || "/doctor".equals(path) || path.startsWith("/doctor/")
                || path.startsWith("/github/") || path.startsWith("/channels/") || "/network".equals(path) || path.startsWith("/network/");
    }

    private boolean handlePluginAssetTicketFastPath(OutputStream out, HttpRequest req, String origin) throws IOException {
        if (!isBlank(req.query.get("token"))) {
            writeJsonError(out, 401, "Unauthorized", "Long-lived query token is not permitted on plugin assets", origin);
            return true;
        }
        String pluginId = DaemonPluginAssetTicketStore.extractPluginAssetPluginId(req.path);
        String rawTicket = trimToNull(req.query.get(DaemonPluginAssetTicketStore.QUERY_PARAM));
        if (rawTicket == null && pluginId != null) {
            rawTicket = DaemonPluginAssetTicketStore.extractTicketFromSamePluginReferer(req.headers.get("referer"), pluginId);
        }
        if (rawTicket == null) { return false; }
        DaemonPluginAssetTicketStore.VerifyStatus status = pluginAssetTicketStore.verify(rawTicket, pluginId);
        if (status == DaemonPluginAssetTicketStore.VerifyStatus.VALID) {
            servePluginStaticAsset(out, req.path, origin, rawTicket);
            return true;
        }
        if (status == DaemonPluginAssetTicketStore.VerifyStatus.WRONG_PLUGIN) {
            writeJsonError(out, 403, "Forbidden", "Plugin asset ticket is not scoped to plugin: " + pluginId, origin);
            return true;
        }
        writeJsonError(out, 401, "Unauthorized", "Invalid or expired plugin asset ticket", origin);
        return true;
    }

    private void servePluginStaticAsset(OutputStream out, String path, String origin, String assetTicket) throws IOException {
        String rest = path.substring("/plugins/".length());
        int marker = rest.indexOf("/assets/");
        String pluginId = DaemonPluginAssetTicketStore.extractPluginAssetPluginId(path);
        if (marker <= 0 || pluginId == null) {
            writeJsonError(out, 404, "Not Found", "Invalid plugin asset path", origin);
            return;
        }
        String relAsset = rest.substring(marker + "/assets/".length());
        Path file = sharedPluginManager.resolvePluginAsset(pluginId, relAsset);
        if (file == null || !Files.isRegularFile(file)) {
            writeJsonError(out, 404, "Not Found", "Plugin asset not found: " + relAsset, origin);
            return;
        }
        byte[] bytes = Files.readAllBytes(file);
        Path assetFileName = file.getFileName();
        String contentType = detectPluginAssetMime(assetFileName == null ? "" : assetFileName.toString());
        if (assetTicket != null && contentType.startsWith("text/html")) {
            bytes = DaemonPluginAssetTicketStore.rewriteHtmlAssetTicketRefs(bytes, pluginId, assetTicket);
        }
        StringBuilder headers = new StringBuilder();
        headers.append("HTTP/1.1 200 OK\r\n");
        headers.append("Content-Type: ").append(contentType).append("\r\n");
        headers.append("Content-Length: ").append(bytes.length).append("\r\n");
        headers.append("Cache-Control: no-cache, no-store\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\n");
        if (allowCors && assetTicket != null && "null".equalsIgnoreCase(trimToNull(origin))) {
            headers.append("Access-Control-Allow-Origin: *\r\n");
        }
        appendCorsHeaders(headers, origin);
        headers.append("Connection: close\r\n\r\n");
        out.write(headers.toString().getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.flush();
    }

    private void serveRawWorkspaceFile(OutputStream out,
                                       TuiBridgeService service,
                                       HttpRequest req,
                                       String origin) throws IOException {
        String rawPath = req.query.get("path");
        if (rawPath == null || rawPath.trim().isEmpty()) {
            writeJsonError(out, 400, "Bad Request", "Query parameter 'path' is required", origin);
            return;
        }
        Path file = service.resolveRawWorkspaceFile(rawPath);
        if (file == null || !Files.isRegularFile(file)) {
            writeJsonError(out, 404, "Not Found", "File not found or outside allowed workspace: " + rawPath, origin);
            return;
        }
        long size = Files.size(file);
        if (size > 50L * 1024L * 1024L) {
            writeJsonError(out, 413, "Payload Too Large", "File exceeds 50 MiB raw preview limit", origin);
            return;
        }
        byte[] bytes = Files.readAllBytes(file);
        Path nameObj = file.getFileName();
        String fileName = nameObj == null ? "file" : nameObj.toString();
        String contentType = detectWorkspaceFileMime(fileName);
        boolean forceDownload = "1".equals(req.query.get("download")) || "true".equalsIgnoreCase(req.query.get("download"));
        StringBuilder headers = new StringBuilder();
        headers.append("HTTP/1.1 200 OK\r\n");
        headers.append("Content-Type: ").append(contentType).append("\r\n");
        headers.append("Content-Length: ").append(bytes.length).append("\r\n");
        headers.append("Cache-Control: private, max-age=30\r\n");
        if (forceDownload) {
            headers.append("Content-Disposition: ")
                    .append(WorkspacePathSupport.buildAttachmentContentDisposition(fileName))
                    .append("\r\n");
        }
        appendCorsHeaders(headers, origin);
        headers.append("Connection: close\r\n\r\n");
        out.write(headers.toString().getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.flush();
    }

    private static String detectWorkspaceFileMime(String fileName) {
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".pptx")) return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
        if (lower.endsWith(".ppt")) return "application/vnd.ms-powerpoint";
        if (lower.endsWith(".docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if (lower.endsWith(".doc")) return "application/msword";
        if (lower.endsWith(".xlsx")) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        if (lower.endsWith(".xls")) return "application/vnd.ms-excel";
        if (lower.endsWith(".csv")) return "text/csv; charset=UTF-8";
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html; charset=UTF-8";
        if (lower.endsWith(".md")) return "text/markdown; charset=UTF-8";
        if (lower.endsWith(".json")) return "application/json; charset=UTF-8";
        if (lower.endsWith(".txt") || lower.endsWith(".log")) return "text/plain; charset=UTF-8";
        return "application/octet-stream";
    }

    private static String detectPluginAssetMime(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".js") || lower.endsWith(".mjs")) return "application/javascript; charset=UTF-8";
        if (lower.endsWith(".css")) return "text/css; charset=UTF-8";
        if (lower.endsWith(".json")) return "application/json; charset=UTF-8";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".html")) return "text/html; charset=UTF-8";
        return "text/plain; charset=UTF-8";
    }

    private static HttpRequest stripApiPrefix(HttpRequest req) {
        String stripped = req.path.substring("/api".length());
        if (stripped.isEmpty()) {
            stripped = "/";
        }
        return new HttpRequest(req.method, stripped, req.query, req.headers, req.body);
    }

    private void serveStaticWebAsset(OutputStream out, HttpRequest req, InetAddress clientAddress) throws IOException {
        Path root = this.webRootDir;
        if (root == null) {
            writeJsonError(out, 404, "Not Found", "Web UI bundle not configured");
            return;
        }
        Path realRoot = root.toRealPath();
        String rawPath = req == null ? "/" : req.path;
        String decodedPath;
        try {
            decodedPath = URLDecoder.decode(rawPath == null ? "/" : rawPath, "UTF-8");
        } catch (IllegalArgumentException ex) {
            writeJsonError(out, 400, "Bad Request", "Malformed request path");
            return;
        }
        String rel = "/".equals(decodedPath) || decodedPath.isEmpty() ? "index.html" : decodedPath;
        while (rel.startsWith("/")) {
            rel = rel.substring(1);
        }
        Path candidate = realRoot.resolve(rel).normalize();
        if (!candidate.startsWith(realRoot) || !Files.isRegularFile(candidate)) {
            candidate = realRoot.resolve("index.html").normalize();
            if (!Files.isRegularFile(candidate)) {
                writeJsonError(out, 404, "Not Found", "Web UI index.html not found");
                return;
            }
        }
        Path realCandidate = candidate.toRealPath();
        if (!realCandidate.startsWith(realRoot)) {
            writeJsonError(out, 403, "Forbidden", "Blocked path escape outside web root");
            return;
        }
        byte[] bytes = Files.readAllBytes(realCandidate);
        Path fileNamePath = realCandidate.getFileName();
        String name = fileNamePath == null ? "" : fileNamePath.toString().toLowerCase(Locale.ROOT);
        if ("index.html".equals(name)) {
            DaemonAuthManager.BootstrapPageResult boot = authManager.prepareIndexHtmlBootstrap(bytes, req == null ? null : req.headers, clientAddress);
            writeRawBytesResponse(out, 200, "OK", "text/html; charset=UTF-8", boot.htmlBytes, req == null ? null : req.headers.get("origin"), boot.setCookieHeader);
            return;
        }
        writeRawBytesResponse(out, 200, "OK", guessContentType(name), bytes, req == null ? null : req.headers.get("origin"));
    }

    private static String guessContentType(String fileName) {
        if (fileName.endsWith(".js") || fileName.endsWith(".mjs")) {
            return "application/javascript; charset=UTF-8";
        }
        if (fileName.endsWith(".css")) {
            return "text/css; charset=UTF-8";
        }
        if (fileName.endsWith(".html") || fileName.endsWith(".htm")) {
            return "text/html; charset=UTF-8";
        }
        if (fileName.endsWith(".json")) {
            return "application/json; charset=UTF-8";
        }
        if (fileName.endsWith(".svg")) {
            return "image/svg+xml";
        }
        if (fileName.endsWith(".png")) {
            return "image/png";
        }
        if (fileName.endsWith(".jpg") || fileName.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (fileName.endsWith(".ico")) {
            return "image/x-icon";
        }
        if (fileName.endsWith(".woff2")) {
            return "font/woff2";
        }
        return "application/octet-stream";
    }

    private static Path resolveDefaultWebRootDir(Path workspace) {
        List<Path> candidates = new ArrayList<Path>();
        if (workspace != null) {
            candidates.add(workspace.resolve("ai4j-desktop").resolve("dist"));
            Path parent = workspace.getParent();
            if (parent != null) {
                candidates.add(parent.resolve("ai4j-desktop").resolve("dist"));
            }
        }
        Path cwd = Paths.get(".").toAbsolutePath().normalize();
        candidates.add(cwd.resolve("ai4j-desktop").resolve("dist"));
        String home = System.getProperty("user.home");
        if (!isBlank(home)) {
            candidates.add(Paths.get(home).resolve(".ai4j").resolve("desktop"));
        }
        for (Path candidate : candidates) {
            Path normalized = candidate.toAbsolutePath().normalize();
            if (Files.isRegularFile(normalized.resolve("index.html"))) {
                return normalized;
            }
        }
        return null;
    }

    private boolean isAllowedHostHeader(HttpRequest req) {
        String hostHeader = req == null ? null : req.headers.get("host");
        if (isBlank(hostHeader)) {
            return true;
        }
        String normalized = hostHeader.trim().toLowerCase(Locale.ROOT);
        String hostOnly;
        if (normalized.startsWith("[")) {
            int close = normalized.indexOf(']');
            hostOnly = close > 0 ? normalized.substring(0, close + 1) : normalized;
        } else {
            int colon = normalized.indexOf(':');
            hostOnly = colon > 0 ? normalized.substring(0, colon) : normalized;
        }
        return mobileRemoteAccessService.isHostAllowed(hostOnly, this.host);
    }

    private void appendCorsHeaders(StringBuilder headers, String requestOrigin) {
        if (!allowCors) {
            return;
        }
        String allowed = resolveAllowedCorsOrigin(requestOrigin);
        if (allowed != null) {
            headers.append("Access-Control-Allow-Origin: ").append(allowed).append("\r\n");
            headers.append("Vary: Origin\r\n");
        }
        headers.append("Access-Control-Allow-Methods: GET, POST, PUT, PATCH, DELETE, OPTIONS\r\n");
        headers.append("Access-Control-Allow-Headers: Content-Type, Authorization, X-AI4J-Token, X-AI4J-Session-Id, X-AI4J-Runtime-Session-Id, X-AI4J-Delegation-Token, X-AI4J-Workspace, X-AI4J-Workspace-Utf8, Last-Event-ID\r\n");
    }

    private String resolveAllowedCorsOrigin(String origin) {
        if (isBlank(origin)) {
            return null;
        }
        String trimmed = origin.trim();
        return mobileRemoteAccessService.isOriginAllowed(trimmed, this.host) ? trimmed : null;
    }

    private static Path resolveCanonicalWorkspacePath(Path path) {
        return DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(path);
    }

    private static String canonicalWorkspaceKey(Path path) {
        return DaemonWorkspaceSupport.canonicalWorkspaceKey(path);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        running.set(false);
        FleetEdgeMultiCenterManager edgeMgr = this.fleetEdgeManager;
        if (edgeMgr != null) {
            this.fleetEdgeManager = null;
            edgeMgr.close();
        }
        try { channelLongConnectionManager.close(); } catch (Exception ignored) { }
        try { meshRoutes.close(); } catch (Exception ignored) { }
        try { hubRoutes.close(); } catch (Exception ignored) { } try { daSessionRoutes.close(); } catch (Exception ignored) { }
        deleteOwnDaemonInfoFile();
        ServerSocket sock = this.serverSocket;
        if (sock != null) { try { sock.close(); } catch (IOException ignored) { } }
        for (SseClient client : new ArrayList<SseClient>(sseClients)) {
            client.close();
        }
        sseClients.clear();
        for (TuiBridgeService service : workspaces.values()) {
            try {
                service.close();
            } catch (Exception ignored) {
            }
        }
        workspaces.clear();
        sharedPluginManager.close();
        io.github.lnyocly.ai4j.cli.mcp.CliSharedMcpGateway.getGlobal().closeAll();
        heartbeatScheduler.shutdownNow();
        workerPool.shutdownNow();
    }

    private void handleInboundChannelLongConnectionMessage(ChannelInboundMessage message) {
        if (message == null || isBlank(message.getText())) {
            return;
        }
        try {
            TuiBridgeService defaultService = workspaces.get(canonicalWorkspaceKey(defaultWorkspace));
            if (defaultService != null) {
                defaultService.getHarnessAmbientDaemon().getDreamEngine().captureExternalChannelMessage(
                        message.getChannelId(),
                        message.getSenderId(),
                        message.getText(),
                        io.github.lnyocly.ai4j.ambient.memory.TrustLevel.EXTERNAL_UNTRUSTED
                );
            }
        } catch (RuntimeException ex) {
            // Keep inbound IM receiver resilient if default workspace memory capture fails
            if (Boolean.getBoolean("ai4j.debug")) {
                ex.printStackTrace(System.err);
            }
        }
    }

    private void broadcastPluginsUpdatedToOtherWorkspaces(TuiBridgeService origin) {
        for (TuiBridgeService ws : workspaces.values()) {
            if (ws != origin) {
                ws.notifyPluginsUpdated();
            }
        }
    }

    public static String generateToken() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public static Path resolveBuiltinDefaultWorkspace() {
        String home = System.getProperty("user.home");
        if (isBlank(home)) {
            return Paths.get(".").toAbsolutePath().normalize();
        }
        return Paths.get(home).resolve(".ai4j").resolve("workspaces").resolve("default").toAbsolutePath().normalize();
    }

    public static Path ensureBuiltinDefaultWorkspace() {
        Path dir = resolveBuiltinDefaultWorkspace();
        try {
            Files.createDirectories(dir);
        } catch (IOException ignored) {
        }
        return dir;
    }

    public static Path defaultDaemonInfoPath() {
        String home = System.getProperty("user.home");
        if (isBlank(home)) {
            return null;
        }
        return Paths.get(home).resolve(".ai4j").resolve("daemon.json");
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String safeMessage(Throwable ex) {
        if (ex == null) {
            return "unknown error";
        }
        String msg = ex.getMessage();
        return isBlank(msg) ? ex.getClass().getSimpleName() : msg.trim();
    }

    private static String trimToNull(String value) {
        return isBlank(value) ? null : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class HttpRequest {
        final String method;
        final String path;
        final Map<String, String> query;
        final Map<String, String> headers;
        final byte[] body;

        HttpRequest(String method,
                    String path,
                    Map<String, String> query,
                    Map<String, String> headers,
                    byte[] body) {
            this.method = method;
            this.path = path;
            this.query = query;
            this.headers = headers;
            this.body = body;
        }
    }

    private static final class SseClient {
        private final Socket socket;
        private final OutputStream out;
        private final Object writeLock = new Object();
        private final AtomicBoolean closed = new AtomicBoolean(false);

        SseClient(Socket socket, OutputStream out) {
            this.socket = socket;
            this.out = out;
        }

        boolean isClosed() {
            return closed.get() || socket.isClosed();
        }

        boolean writeRaw(String text) {
            if (isClosed()) {
                return false;
            }
            synchronized (writeLock) {
                try {
                    out.write(text.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    return true;
                } catch (IOException ex) {
                    close();
                    return false;
                }
            }
        }

        boolean sendEvent(String eventName, Object data) {
            return sendEvent(0L, eventName, data);
        }

        boolean sendEvent(long id, String eventName, Object data) {
            String json = CliJson.toJson(data);
            StringBuilder frame = new StringBuilder();
            if (id > 0L) {
                frame.append("id: ").append(id).append('\n');
            }
            frame.append("event: ").append(eventName).append("\ndata: ").append(json).append("\n\n");
            return writeRaw(frame.toString());
        }

        boolean sendComment(String comment) {
            return writeRaw(": " + comment + "\n\n");
        }

        void close() {
            if (closed.compareAndSet(false, true)) {
                closeQuietly(socket);
            }
        }
    }
}
