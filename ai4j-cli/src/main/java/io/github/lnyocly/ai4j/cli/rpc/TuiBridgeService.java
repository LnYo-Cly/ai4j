package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.AgentToolResult;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.CliProtocol;
import io.github.lnyocly.ai4j.cli.CliUiMode;
import io.github.lnyocly.ai4j.cli.acp.AcpToolApprovalDecorator;
import io.github.lnyocly.ai4j.cli.command.CodeCommandOptions;
import io.github.lnyocly.ai4j.cli.config.CliWorkspaceConfig;
import io.github.lnyocly.ai4j.cli.core.CliUiEvent;
import io.github.lnyocly.ai4j.cli.core.CliUiEventBus;
import io.github.lnyocly.ai4j.cli.core.HeadlessUiEventBridge;
import io.github.lnyocly.ai4j.cli.factory.CodingCliAgentFactory;
import io.github.lnyocly.ai4j.cli.mcp.CliMcpConfig;
import io.github.lnyocly.ai4j.cli.mcp.CliMcpConfigManager;
import io.github.lnyocly.ai4j.cli.mcp.CliMcpRuntimeManager;
import io.github.lnyocly.ai4j.cli.mcp.CliMcpServerDefinition;
import io.github.lnyocly.ai4j.cli.mcp.CliMcpStatusSnapshot;
import io.github.lnyocly.ai4j.cli.mcp.CliResolvedMcpConfig;
import io.github.lnyocly.ai4j.cli.mcp.CliResolvedMcpServer;
import io.github.lnyocly.ai4j.cli.mcp.CliSharedMcpGateway;
import io.github.lnyocly.ai4j.cli.plugin.PluginManagerService;
import io.github.lnyocly.ai4j.cli.provider.CliProviderConfigManager;
import io.github.lnyocly.ai4j.cli.provider.CliProviderProfile;
import io.github.lnyocly.ai4j.cli.provider.CliProvidersConfig;
import io.github.lnyocly.ai4j.cli.provider.CliResolvedProviderConfig;
import io.github.lnyocly.ai4j.cli.render.PatchSummaryFormatter;
import io.github.lnyocly.ai4j.cli.render.SafeApprovalText;
import io.github.lnyocly.ai4j.cli.runtime.HeadlessCodingSessionRuntime;
import io.github.lnyocly.ai4j.cli.runtime.HeadlessTurnObserver;
import io.github.lnyocly.ai4j.cli.session.CodingSessionManager;
import io.github.lnyocly.ai4j.cli.session.DefaultCodingSessionManager;
import io.github.lnyocly.ai4j.cli.session.FileCodingSessionStore;
import io.github.lnyocly.ai4j.cli.session.FileSessionEventStore;
import io.github.lnyocly.ai4j.cli.session.InMemoryCodingSessionStore;
import io.github.lnyocly.ai4j.cli.session.InMemorySessionEventStore;
import io.github.lnyocly.ai4j.coding.CodingSessionCompactResult;
import io.github.lnyocly.ai4j.coding.CodingSessionSnapshot;
import io.github.lnyocly.ai4j.coding.CodingSessionState;
import io.github.lnyocly.ai4j.coding.session.CodingSessionDescriptor;
import io.github.lnyocly.ai4j.coding.session.ManagedCodingSession;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceFolder;
import io.github.lnyocly.ai4j.harness.HarnessToolNames;
import io.github.lnyocly.ai4j.service.PlatformType;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Transport-agnostic bridge controller that connects external UI frontends (OpenTUI over STDIO NDJSON,
 * or future HTTP/SSE/WebSocket servers for web/mobile) to {@code ai4j-cli}'s coding session runtime,
 * provider config store, approval gateway, and {@link CliUiEventBus}.
 */
public class TuiBridgeService implements Closeable {

    public interface AgentFactorySupplier {
        CodingCliAgentFactory create(AcpToolApprovalDecorator.PermissionGateway gateway,
                                     Supplier<String> reasoningEffortSupplier,
                                     RpcAgentFactory.ToolLifecycleListener lifecycleListener,
                                     AgentToolRegistry additionalToolRegistry,
                                     ToolExecutor additionalToolExecutor);
    }

    public static final class BridgeEvent {
        private final long id;
        private final String event;
        private final Map<String, Object> data;

        public BridgeEvent(String event, Map<String, Object> data) {
            this(0L, event, data);
        }

        public BridgeEvent(long id, String event, Map<String, Object> data) {
            this.id = id;
            this.event = event;
            this.data = data == null ? Collections.<String, Object>emptyMap() : data;
        }

        public long getId() {
            return id;
        }

        public String getEvent() {
            return event;
        }

        public Map<String, Object> getData() {
            return data;
        }
    }

    private static final String MODE_STANDARD = "standard";
    private static final String MODE_BUILD = "build";
    private static final String MODE_PLAN = "plan";
    private static final String MODE_MINIMAL = "minimal";
    private static final String MODE_PTC = "ptc";
    private static final String MODE_CREATOR = "creator";
    private static final String MODE_HARNESS = "harness";
    private static final int DEFAULT_CONTEXT_LIMIT = 128000;

    private final Path workspacePath;
    private final Map<String, String> env;
    private final Properties properties;
    private final CliProviderConfigManager providerConfigManager;
    private final AgentFactorySupplier agentFactorySupplier;
    private final PluginManagerService pluginManager;
    private final boolean ownsPluginManager;
    private final HarnessControlPlaneService harnessControlPlane;
    private final HarnessEventThrottleSupport harnessEventThrottle;
    private final HarnessRuntimeOrchestrator harnessOrchestrator;
    private final HarnessAmbientDaemon harnessAmbientDaemon;
    private final BackgroundJobManager backgroundJobManager;
    private final ToolResultPruner toolResultPruner;
    private final WebToolsExecutor webToolsExecutor;
    private final WorktreeToolsExecutor worktreeToolsExecutor;
    private final RuntimeSettingsStore settingsStore;
    private final ModelsDevRegistry modelsDevRegistry;
    private final SkillSlashInjector skillSlashInjector;
    private final DocumentParserService documentParserService;
    private final SecretMaskingService secretMaskingService;
    private final OpenInAppService openInAppService;
    private final DailyUsageStatsStore dailyUsageStatsStore;
    private final Set<Path> extraReadableRoots = Collections.newSetFromMap(new ConcurrentHashMap<Path, Boolean>());
    private final Set<Path> attachedFolderReadableRoots = Collections.newSetFromMap(new ConcurrentHashMap<Path, Boolean>());
    private volatile String customWorkspaceName;
    private volatile List<WorkspaceFolder> additionalFolders = Collections.emptyList();
    private boolean pendingWorkspaceContextRebuild;
    private final TeamTaskBoardService teamTaskBoard;
    private final SessionMetadataStore sessionMetadataStore;
    private final DualScopeMemoryService dualScopeMemoryService;
    private final TurnCheckpointService turnCheckpointService;
    private final CliMcpConfigManager mcpConfigManager;
    private final TuiA2uiBridge a2uiBridge;
    private final io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeBaseService knowledgeBaseService;
    private final io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder knowledgeSessionBinder;
    private volatile Consumer<Map<String, Object>> ragModelsBroadcastListener;
    private volatile String activeMcpToolMode = "gateway";
    private volatile CliMcpRuntimeManager liveMcpRuntimeManager;
    private final CliUiEventBus uiEventBus = new CliUiEventBus();
    private final List<Consumer<BridgeEvent>> eventListeners = new CopyOnWriteArrayList<Consumer<BridgeEvent>>();
    private final AtomicLong eventSeq = new AtomicLong(0L);
    private final java.util.ArrayDeque<BridgeEvent> recentEvents = new java.util.ArrayDeque<BridgeEvent>(256);
    private static final int MAX_RECENT_SSE_EVENTS = 256;
    private final ExecutorService promptExecutor = DaemonRuntimeExecutors.newIoExecutor("ai4j-rpc-prompt");
    private final ExecutorService titleExecutor = DaemonRuntimeExecutors.newIoExecutor("ai4j-session-title");

    private final Object stateLock = new Object();
    private volatile TuiSessionSlot activeSlot = new TuiSessionSlot();
    private final Map<String, TuiSessionSlot> backgroundSlots = new ConcurrentHashMap<String, TuiSessionSlot>();
    private final Set<TuiSessionSlot> pendingBackgroundSlots = Collections.newSetFromMap(new ConcurrentHashMap<TuiSessionSlot, Boolean>());
    private final InheritableThreadLocal<TuiSessionSlot> turnSlotContext = new InheritableThreadLocal<TuiSessionSlot>();
    private final Set<String> alwaysAllowedTools = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final Map<String, Map<String, Object>> modelCatalog = new ConcurrentHashMap<String, Map<String, Object>>();
    private final Set<String> warmedUpModelBaseUrls = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private volatile String lastFetchedModelsBaseUrl;
    private volatile String lastFetchedModelsProfile;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean suppressReasoningForCompaction = new AtomicBoolean(false);
    private volatile String activeOutputStyle = "auto";
    private volatile long cachedMemoryFilesAtMs = 0L;
    private volatile int cachedMemoryFilesTokens = 0;
    private volatile List<Map<String, Object>> cachedMemoryFiles = Collections.emptyList();

    // CLI override parameters (optional; null means resolve from ~/.ai4j/providers.json + env)
    private String providerOverride;
    private String protocolOverride;
    private String modelOverride;
    private String apiKeyOverride;
    private String baseUrlOverride;
    private volatile ApprovalMode configuredApprovalMode;
    private final boolean noSession;
    private final boolean verbose;

    // Live runtime state (guarded by stateLock)
    private CodeCommandOptions currentOptions;
    private CodingCliAgentFactory.PreparedCodingAgent preparedAgent;
    private CompletableFuture<CodingCliAgentFactory.PreparedCodingAgent> prepareFuture;
    private long prepareGeneration = 0L;
    private CodingSessionManager sessionManager;
    private String activeMode = MODE_STANDARD;
    private boolean activePlanMode = false;
    private String activeReasoningEffort;
    private int activeContextLimit = DEFAULT_CONTEXT_LIMIT;
    private Integer manualContextWindowOverride;
    private Integer activeMaxOutputTokens;
    private boolean autoCompactEnabled = true;
    private int autoCompactThresholdPercent = 85;
    private String defaultChatRuntimeId, defaultChatRuntimeModel;

    private TuiSessionSlot currentSlot() { TuiSessionSlot bound = turnSlotContext.get(); return bound != null ? bound : activeSlot; }

    private TuiSessionSlot findLiveSlotLocked(String sid) {
        if (isBlank(sid)) { return null; }
        if (sid.equals(activeSlot.sessionId())) { return activeSlot; }
        return backgroundSlots.get(sid);
    }

    private boolean anySessionBusyLocked() {
        if (activeSlot.busy || activeSlot.compacting.get()) { return true; }
        for (TuiSessionSlot bg : backgroundSlots.values()) { if (bg.busy || bg.compacting.get()) { return true; } }
        for (TuiSessionSlot pending : pendingBackgroundSlots) { if (pending.busy || pending.compacting.get()) { return true; } }
        return false;
    }

    private void parkOrCloseActiveSlotLocked() {
        TuiSessionSlot prev = activeSlot;
        if (prev.hasLiveWork()) {
            String prevSid = prev.sessionId();
            if (!isBlank(prevSid)) { backgroundSlots.put(prevSid, prev); } else { pendingBackgroundSlots.add(prev); }
        } else {
            String prevSid = prev.sessionId();
            if (!isBlank(prevSid)) { backgroundSlots.remove(prevSid, prev); }
            pendingBackgroundSlots.remove(prev);
            closeSessionLocked(prev);
        }
    }

    public TuiBridgeService(Path workspacePath,
                            Map<String, String> env,
                            Properties properties,
                            String providerOverride,
                            String protocolOverride,
                            String modelOverride,
                            String apiKeyOverride,
                            String baseUrlOverride,
                            ApprovalMode approvalMode,
                            boolean noSession,
                            boolean verbose) {
        this(workspacePath, env, properties, providerOverride, protocolOverride, modelOverride,
                apiKeyOverride, baseUrlOverride, approvalMode, noSession, verbose,
                new AgentFactorySupplier() {
                    @Override
                    public CodingCliAgentFactory create(AcpToolApprovalDecorator.PermissionGateway gateway,
                                                        Supplier<String> reasoningEffortSupplier,
                                                        RpcAgentFactory.ToolLifecycleListener lifecycleListener,
                                                        AgentToolRegistry additionalToolRegistry,
                                                        ToolExecutor additionalToolExecutor) {
                        return new RpcAgentFactory(gateway, reasoningEffortSupplier, lifecycleListener,
                                additionalToolRegistry, additionalToolExecutor);
                    }
                }, null, null);
    }

    TuiBridgeService(Path workspacePath, Map<String, String> env, Properties properties,
                     String providerOverride, String protocolOverride, String modelOverride,
                     String apiKeyOverride, String baseUrlOverride, ApprovalMode approvalMode,
                     boolean noSession, boolean verbose, AgentFactorySupplier agentFactorySupplier,
                     PluginManagerService sharedPluginManager) {
        this(workspacePath, env, properties, providerOverride, protocolOverride, modelOverride,
                apiKeyOverride, baseUrlOverride, approvalMode, noSession, verbose,
                agentFactorySupplier, sharedPluginManager, null);
    }

    TuiBridgeService(Path workspacePath, Map<String, String> env, Properties properties,
                     String providerOverride, String protocolOverride, String modelOverride,
                     String apiKeyOverride, String baseUrlOverride, ApprovalMode approvalMode,
                     boolean noSession, boolean verbose, AgentFactorySupplier agentFactorySupplier,
                     PluginManagerService sharedPluginManager,
                     io.github.lnyocly.ai4j.cli.rpc.knowledge.SharedPersonalKnowledgeContext sharedPersonalKnowledge) {
        this.workspacePath = workspacePath == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : workspacePath.toAbsolutePath().normalize();
        this.env = env == null ? Collections.<String, String>emptyMap() : new LinkedHashMap<String, String>(env);
        this.properties = properties == null ? new Properties() : properties;
        this.providerOverride = trimToNull(providerOverride);
        this.protocolOverride = trimToNull(protocolOverride);
        this.modelOverride = trimToNull(modelOverride);
        this.apiKeyOverride = trimToNull(apiKeyOverride);
        this.baseUrlOverride = trimToNull(baseUrlOverride);
        this.configuredApprovalMode = approvalMode == null ? ApprovalMode.SAFE : approvalMode;
        this.noSession = noSession;
        this.verbose = verbose;
        this.providerConfigManager = new CliProviderConfigManager(this.workspacePath);
        this.agentFactorySupplier = agentFactorySupplier;
        if (sharedPluginManager != null) {
            this.pluginManager = sharedPluginManager;
            this.ownsPluginManager = false;
        } else {
            this.pluginManager = new PluginManagerService();
            this.pluginManager.initializeAndLoadEnabled();
            this.ownsPluginManager = true;
        }
        this.harnessEventThrottle = new HarnessEventThrottleSupport(
                this::emitHarnessUpdatedNow,
                this::emitAgentsUpdatedNow
        );
        this.harnessControlPlane = new HarnessControlPlaneService(
                this.workspacePath,
                () -> { synchronized (stateLock) { return currentSlot().sessionId(); } },
                () -> { synchronized (stateLock) { String m = currentOptions == null ? null : trimToNull(currentOptions.getModel()); return m == null ? "ai4j-agent" : m; } },
                this::emitHarnessUpdated
        );
        this.harnessOrchestrator = new HarnessRuntimeOrchestrator(
                this.workspacePath,
                this.harnessControlPlane,
                new Supplier<AgentModelClient>() {
                    @Override
                    public AgentModelClient get() {
                        return resolveLiveModelClient();
                    }
                },
                new Supplier<String>() {
                    @Override
                    public String get() {
                        synchronized (stateLock) {
                            String m = currentOptions == null ? null : trimToNull(currentOptions.getModel());
                            return m == null ? "ai4j-agent" : m;
                        }
                    }
                },
                new Runnable() {
                    @Override
                    public void run() {
                        emitAgentsUpdated();
                    }
                },
                new HarnessRuntimeOrchestrator.SubcallListener() {
                    @Override
                    public void onSubcallRecorded(String category,
                                                  String runtimeType,
                                                  String label,
                                                  String status,
                                                  long durationMs,
                                                  String summary,
                                                  String outputPreview,
                                                  Map<String, Object> metadata) {
                        TuiSessionSlot slot = currentSlot();
                        Map<String, Object> entry = slot.trajectoryLedger.recordSubcall(
                                slot.trajectoryLedger.currentTurnNumber(),
                                slot.trajectoryLedger.currentStepNumber(),
                                slot.activeTurnId,
                                category,
                                runtimeType,
                                label,
                                status,
                                durationMs,
                                summary,
                                outputPreview,
                                metadata
                        );
                        emitSlotEvent(slot, "trajectory.entry", entry);
                    }
                }
        );
        this.harnessOrchestrator.setOnAcpDetectionUpdated(this::emitHarnessUpdated);
        this.harnessOrchestrator.setRuntimePoolEventSink(HarnessRuntimePoolRoutes.createEventSink(this::emitEvent, this::emitHarnessUpdated));
        this.harnessAmbientDaemon = new HarnessAmbientDaemon(
                this.workspacePath,
                this.harnessControlPlane,
                this.harnessOrchestrator,
                new Supplier<AgentModelClient>() {
                    @Override
                    public AgentModelClient get() {
                        return resolveLiveModelClient();
                    }
                },
                new Runnable() {
                    @Override
                    public void run() {
                        emitHarnessUpdated();
                    }
                }
        );
        this.harnessOrchestrator.setDreamEngine(this.harnessAmbientDaemon.getDreamEngine());
        this.backgroundJobManager = new BackgroundJobManager(this.workspacePath, new BackgroundJobManager.JobEventListener() {
            @Override
            public void onJobsChanged(Map<String, Object> snapshot) {
                if (!closed.get()) {
                    emitEvent("jobs.updated", snapshot);
                    emitEvent("session.status", buildSessionSnapshot());
                }
            }

            @Override
            public void onJobCompleted(Map<String, Object> jobSummary, String completionNotice) {
                if (!closed.get()) {
                    TuiSessionSlot slot = activeSlot;
                    Map<String, Object> ctx = slot.trajectoryLedger.recordContextEvent(
                            "Background-job",
                            completionNotice,
                            jobSummary
                    );
                    emitSlotEvent(slot, "trajectory.entry", ctx);
                }
            }
        });
        this.toolResultPruner = new ToolResultPruner(this.workspacePath);
        this.webToolsExecutor = new WebToolsExecutor();
        this.worktreeToolsExecutor = new WorktreeToolsExecutor(this.workspacePath);
        this.settingsStore = new RuntimeSettingsStore();
        this.modelsDevRegistry = ModelsDevRegistry.sharedDefault();
        this.skillSlashInjector = new SkillSlashInjector(this.workspacePath);
        this.documentParserService = new DocumentParserService(this.workspacePath);
        io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeStorageContext kbStorage = sharedPersonalKnowledge != null
                ? new io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeStorageContext(sharedPersonalKnowledge.getKnowledgeRoot(), this.workspacePath, sharedPersonalKnowledge)
                : new io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeStorageContext(this.workspacePath);
        this.knowledgeBaseService = new io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeBaseService(kbStorage, this.documentParserService, this.env);
        this.knowledgeBaseService.setProviderConfigManager(this.providerConfigManager); this.knowledgeBaseService.setRagModelsSettingsPersister(patch -> { settingsStore.updateSection("ragModels", patch); Consumer<Map<String, Object>> cb = this.ragModelsBroadcastListener; if (cb != null) cb.accept(patch); }); this.knowledgeBaseService.setLiveModelSupplier(this::resolveLiveModelClient, () -> { synchronized (stateLock) { return currentOptions == null ? null : trimToNull(currentOptions.getModel()); } }); this.knowledgeBaseService.setSessionTurnLoader(this::loadLiveSessionTurns);
        this.knowledgeSessionBinder = new io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder(this.knowledgeBaseService);
        this.knowledgeSessionBinder.setEventEmitter(this::emitEvent);
        this.knowledgeSessionBinder.setDefaultKnowledgePolicySuppliers(
                () -> Boolean.valueOf(settingsStore.getBoolean("knowledge", "enabled", true)),
                () -> "PRE_RETRIEVE".equalsIgnoreCase(settingsStore.getString("knowledge", "retrievalMode", "TOOL_AUTO"))
                        ? io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeDatasetModels.SessionRetrievalMode.PRE_RETRIEVE
                        : io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeDatasetModels.SessionRetrievalMode.TOOL_AUTO);
        this.harnessOrchestrator.setKnowledgeSessionBinder(this.knowledgeSessionBinder, this::currentSessionIdForKnowledge, this::emitEvent);
        this.secretMaskingService = new SecretMaskingService();
        this.openInAppService = new OpenInAppService();
        this.dailyUsageStatsStore = new DailyUsageStatsStore();
        this.sessionMetadataStore = new SessionMetadataStore(this.workspacePath);
        this.dualScopeMemoryService = new DualScopeMemoryService(this.workspacePath);
        this.harnessAmbientDaemon.getDreamEngine().setDualScopeMemoryService(this.dualScopeMemoryService);
        this.turnCheckpointService = new TurnCheckpointService(this.workspacePath);
        this.mcpConfigManager = new CliMcpConfigManager(this.workspacePath);
        this.a2uiBridge = new TuiA2uiBridge(this.workspacePath, new TuiA2uiBridge.HostHooks() {
            @Override public void emitEvent(String type, Map<String, Object> data) { TuiBridgeService.this.emitEvent(type, data); }
            @Override public void emitToolPhaseUpdate(String callId, String phase, String msg) { TuiBridgeService.this.emitToolPhaseUpdate(currentSlot(), callId, phase, msg); }
            @Override public void onSurfaceUpserted(String tid, io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot snap, io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope env, String cid) { handleA2uiSurfaceUpserted(tid, snap, env, cid); }
            @Override public void onSurfaceStateChanged(String sid, io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceLifecycleState st, String r, Map<String, Object> dm) { handleA2uiSurfaceStateChanged(sid, st, r, dm); }
        });
        this.teamTaskBoard = new TeamTaskBoardService(
                this.workspacePath,
                false,
                new TeamTaskBoardService.ChangeListener() {
                    @Override
                    public void onBoardChanged(Map<String, Object> snapshot) {
                        if (!closed.get()) {
                            emitEvent("team.board.updated", snapshot);
                            emitEvent("session.status", buildSessionSnapshot());
                        }
                    }
                }
        );
        applyRuntimeSettings();
        refreshCurrentOptions();
        restoreStickyEffortForActiveModel();
    }

    private void restoreStickyEffortForActiveModel() {
        synchronized (stateLock) {
            String activeModel = currentOptions == null ? null : trimToNull(currentOptions.getModel());
            if (isBlank(activeModel)) {
                return;
            }
            Map<String, Object> catalogEntry = lookupModelCatalog(activeModel);
            boolean isReasoning = catalogEntry != null && Boolean.TRUE.equals(catalogEntry.get("reasoning"));
            @SuppressWarnings("unchecked")
            List<String> levels = (catalogEntry != null && catalogEntry.get("reasoningLevels") instanceof List)
                    ? (List<String>) catalogEntry.get("reasoningLevels")
                    : null;
            String sticky = settingsStore.getStickyEffortForModel(activeModel);
            if (!isBlank(sticky)) {
                if (isReasoning || (levels != null && !levels.isEmpty()) || catalogEntry == null) {
                    this.activeReasoningEffort = sticky;
                } else {
                    this.activeReasoningEffort = null;
                }
            } else if (isReasoning || (levels != null && !levels.isEmpty())) {
                String defaultLevel = catalogEntry.get("defaultReasoningLevel") == null
                        ? null
                        : trimToNull(String.valueOf(catalogEntry.get("defaultReasoningLevel")));
                this.activeReasoningEffort = choosePreferredReasoningLevel(levels, defaultLevel);
            } else {
                this.activeReasoningEffort = null;
            }
            if (this.manualContextWindowOverride == null && catalogEntry != null) {
                int cw = asPositiveInt(catalogEntry.get("contextWindow"));
                if (cw > 0) {
                    this.activeContextLimit = Math.max(1024, cw);
                }
                int mo = asPositiveInt(catalogEntry.get("maxOutputTokens"));
                if (mo > 0) {
                    this.activeMaxOutputTokens = Integer.valueOf(mo);
                }
            }
        }
    }

    private void applyRuntimeSettings() {
        io.github.lnyocly.ai4j.cli.net.DynamicProxyManager.getInstance().installJvmDefaultProxySelector();
        io.github.lnyocly.ai4j.cli.net.DynamicProxyManager.getInstance().configureFromSection(settingsStore.getSectionMap("network"));
        toolResultPruner.configure(
                settingsStore.getInt("agent", "toolPruneMaxChars", ToolResultPruner.DEFAULT_MAX_CHARS),
                settingsStore.getInt("agent", "toolPruneHeadChars", ToolResultPruner.DEFAULT_HEAD_CHARS),
                settingsStore.getInt("agent", "toolPruneTailChars", ToolResultPruner.DEFAULT_TAIL_CHARS)
        );
        webToolsExecutor.configure(
                settingsStore.getBoolean("webSearch", "searchEnabled",
                        settingsStore.getBoolean("web", "searchEnabled", true)),
                settingsStore.getString("webSearch", "searchMode",
                        settingsStore.getString("web", "searchMode", "auto")),
                settingsStore.getString("webSearch", "searchProvider",
                        settingsStore.getString("web", "searchProvider", "auto")),
                settingsStore.getString("webSearch", "fetchProvider",
                        settingsStore.getString("web", "fetchProvider", "builtin")),
                settingsStore.getString("webSearch", "tavilyApiKey",
                        settingsStore.getString("web", "tavilyApiKey", null)),
                settingsStore.getString("webSearch", "searxngUrl",
                        settingsStore.getString("web", "searxngUrl", null)),
                settingsStore.getString("webSearch", "braveApiKey",
                        settingsStore.getString("web", "braveApiKey", null)),
                settingsStore.getString("webSearch", "customSearchUrl",
                        settingsStore.getString("web", "customSearchUrl", null)),
                settingsStore.getString("webSearch", "customSearchApiKey",
                        settingsStore.getString("web", "customSearchApiKey", null)),
                settingsStore.getInt("webSearch", "fetchTimeoutMs",
                        settingsStore.getInt("web", "fetchTimeoutMs", 15000)),
                settingsStore.getInt("webSearch", "maxFetchChars",
                        settingsStore.getInt("web", "maxFetchChars", 24000))
        );
        modelsDevRegistry.configure(
                settingsStore.getBoolean("models", "modelsDevSyncEnabled", true),
                settingsStore.getString("models", "modelsDevMirrorUrl", ModelsDevRegistry.DEFAULT_MIRROR_URL)
        );
        modelsDevRegistry.triggerBackgroundSyncIfStale();
        documentParserService.configureFromSettings(settingsStore, this.env);
        knowledgeBaseService.updateRagModelsConfig(settingsStore.getRagModelsSection());
        secretMaskingService.configure(
                settingsStore.getBoolean("security", "secretMaskEnabled", true),
                settingsStore.getBoolean("security", "piiMaskEnabled", false)
        );
        a2uiBridge.setEnabled(settingsStore.getBoolean("agent", "a2uiEnabled", true));
        this.activeOutputStyle = RpcAgentFactory.ResilientReasoningModelClient.normalizeOutputStyle(
                settingsStore.getString("agent", "outputStyle", "auto"));
        String savedMcpMode = settingsStore.getString("mcp", "toolMode", "gateway");
        this.activeMcpToolMode = "eager".equalsIgnoreCase(savedMcpMode) ? "eager" : "gateway";
        boolean savedAutoCompactEnabled = settingsStore.getBoolean("agent", "autoCompactEnabled", true);
        int savedCompactThreshold = settingsStore.getInt("agent", "autoCompactThresholdPercent",
                settingsStore.getInt("agent", "autoCompactPercent", 85));
        int clampedThreshold = Math.max(50, Math.min(95, savedCompactThreshold));
        int savedContextOverride = settingsStore.getInt("agent", "contextWindowOverride", 0);
        synchronized (stateLock) {
            this.autoCompactEnabled = savedAutoCompactEnabled;
            this.autoCompactThresholdPercent = clampedThreshold;
            if (savedContextOverride > 0) {
                int normalizedOverride = Math.max(1024, savedContextOverride);
                this.manualContextWindowOverride = Integer.valueOf(normalizedOverride);
                this.activeContextLimit = normalizedOverride;
            } else {
                this.manualContextWindowOverride = null;
                this.activeContextLimit = resolveAutoContextLimitFromCatalogLocked();
            }
            syncCompactionOptionsToActiveSessionLocked();
        }
    }

    HarnessControlPlaneService getHarnessControlPlane() {
        return harnessControlPlane;
    }

    HarnessRuntimeOrchestrator getHarnessOrchestrator() {
        return harnessOrchestrator;
    }

    private AgentModelClient resolveLiveModelClient() {
        CodingCliAgentFactory.PreparedCodingAgent agent;
        boolean shouldPrepare = false;
        synchronized (stateLock) {
            agent = preparedAgent;
            if (agent == null && isOptionsConfigured(currentOptions)) {
                shouldPrepare = true;
            }
        }
        if (agent == null && shouldPrepare) {
            try {
                agent = ensurePreparedAgent();
            } catch (Exception ignored) {
            }
        }
        if (agent != null
                && agent.getAgent() != null
                && agent.getAgent().getDelegate() != null
                && agent.getAgent().getDelegate().getContext() != null) {
            return agent.getAgent().getDelegate().getContext().getModelClient();
        }
        return null;
    }

    HarnessAmbientDaemon getHarnessAmbientDaemon() {
        return harnessAmbientDaemon;
    }

    io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeBaseService getKnowledgeBaseService() { return knowledgeBaseService; }
    void setRagModelsBroadcastListener(Consumer<Map<String, Object>> listener) { this.ragModelsBroadcastListener = listener; }
    void reloadRagModelsConfig(Map<String, Object> section) { settingsStore.reloadFromDisk(); knowledgeBaseService.updateRagModelsConfig(section != null ? section : settingsStore.getRagModelsSection()); }
    io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder getKnowledgeSessionBinder() { return knowledgeSessionBinder; }
    void bindLocalDaemonEndpoint(java.util.function.Supplier<String> urlSupplier, String token) { this.knowledgeSessionBinder.bindLocalDaemonEndpoint(urlSupplier, token); }

    private Map<String, Object> buildEnrichedHarnessOverview(String actorId) {
        Map<String, Object> ov = new LinkedHashMap<String, Object>(harnessControlPlane.overview(actorId));
        List<Map<String, Object>> localInstalls = harnessOrchestrator.listDetectedInstallations(false);
        ov.put("agents", harnessOrchestrator.agentsSnapshot());
        ov.put("runtimes", harnessOrchestrator.listRuntimeInstances());
        ov.put("acpPresets", harnessOrchestrator.listAcpPresets(false));
        ov.put("detectedInstallations", localInstalls);
        ov.put("ambient", harnessAmbientDaemon.statusSnapshot());
        ov.put("a2aServer", harnessOrchestrator.getInboundA2aStatus());
        ov.put("runtimePool", harnessOrchestrator.getRuntimePoolStatus());
        if (!CenterBindingRegistryStore.AUTHORITY_REMOTE_REQUIRED.equals(ov.get("authority"))) {
            ov.put("ledgerBackend", "builtin");
        }
        return ov;
    }

    private void emitHarnessUpdated() {
        if (closed.get()) {
            return;
        }
        harnessEventThrottle.requestOverviewEmit();
    }

    private void emitHarnessUpdatedNow() {
        if (closed.get() || harnessControlPlane == null || harnessOrchestrator == null || harnessAmbientDaemon == null) {
            return;
        }
        try {
            emitEvent("harness.updated", buildEnrichedHarnessOverview("owner"));
            emitEvent("session.status", buildSessionSnapshot());
        } catch (RuntimeException ignored) {
        }
    }

    private void emitAgentsUpdated() {
        if (closed.get()) {
            return;
        }
        harnessEventThrottle.requestAgentsEmit();
    }

    private void emitAgentsUpdatedNow() {
        if (closed.get() || harnessOrchestrator == null) {
            return;
        }
        try {
            Map<String, Object> snap = harnessOrchestrator.agentsSnapshot();
            emitEvent("agents.updated", snap);
            emitEvent("session.status", buildSessionSnapshot());
        } catch (RuntimeException ignored) {
        }
    }

    public AutoCloseable subscribeEvents(final Consumer<BridgeEvent> listener) {
        if (listener == null) {
            throw new IllegalArgumentException("listener must not be null");
        }
        eventListeners.add(listener);
        return new AutoCloseable() {
            @Override
            public void close() {
                eventListeners.remove(listener);
            }
        };
    }

    public CliUiEventBus getUiEventBus() {
        return uiEventBus;
    }

    public Map<String, Object> handleRequest(String method, ObjectNode params) throws Exception {
        if (isBlank(method)) {
            throw new IllegalArgumentException("method is required");
        }
        String normalized = method.trim();
        if ("initialize".equals(normalized)) {
            return buildInitializeResult();
        }
        if ("config.get".equals(normalized)) {
            return buildConfigSnapshot();
        }
        if ("config.saveProvider".equals(normalized)) {
            return handleSaveProvider(params);
        }
        if ("config.deleteProvider".equals(normalized)) return handleDeleteProvider(params);
        if ("config.fetchModels".equals(normalized)) return handleFetchModels(params);
        if ("config.probeModel".equals(normalized)) return handleProbeModel(params);
        if ("files.search".equals(normalized)) {
            return handleSearchFiles(params);
        }
        if ("files.tree".equals(normalized)) {
            return handleListFileTree(params);
        }
        if ("files.read".equals(normalized)) {
            return handleReadWorkspaceFile(params);
        }
        if ("files.diff".equals(normalized)) {
            return handleReadWorkspaceFileDiff(params);
        }
        if ("jobs.list".equals(normalized)) {
            return backgroundJobManager.listJobs();
        }
        if ("jobs.output".equals(normalized)) {
            String jobId = params == null ? null : firstNonBlank(CliJson.getString(params, "jobId"), CliJson.getString(params, "job_id"));
            Integer offset = params != null && params.has("offset") && params.get("offset").isNumber() ? Integer.valueOf(params.get("offset").asInt()) : null;
            Integer limit = params != null && params.has("limit") && params.get("limit").isNumber() ? Integer.valueOf(params.get("limit").asInt()) : null;
            return backgroundJobManager.readJobOutput(jobId, offset, limit, false, 0);
        }
        if ("jobs.kill".equals(normalized)) {
            String jobId = params == null ? null : firstNonBlank(CliJson.getString(params, "jobId"), CliJson.getString(params, "job_id"));
            return backgroundJobManager.killJob(jobId);
        }
        if ("settings.get".equals(normalized)) {
            return handleGetSettings();
        }
        if ("settings.update".equals(normalized)) {
            return handleUpdateSettings(params);
        }
        if ("session.get".equals(normalized)) return buildSessionSnapshot();
        if ("session.list".equals(normalized)) return handleListSessions();
        if ("session.resume".equals(normalized)) return handleResumeSession(params);
        if ("session.delete".equals(normalized)) return handleDeleteSession(params);
        if ("session.rename".equals(normalized)) return handleRenameSession(params);
        if ("session.pin".equals(normalized)) return handlePinSession(params);
        if ("session.archive".equals(normalized)) return handleArchiveSession(params);
        if ("session.autoTitle".equals(normalized)) return handleAutoTitleSession(params);
        if ("session.compact".equals(normalized)) return handleCompactSession(params);
        if ("session.clear".equals(normalized)) return handleClearSession();
        if ("session.setMode".equals(normalized)) return handleSetMode(params);
        if ("session.setPlanMode".equals(normalized)) return handleSetPlanMode(params);
        if ("session.setApprovalMode".equals(normalized)) return handleSetApprovalMode(params);
        if ("session.sideQuestion".equals(normalized)) return handleSideQuestion(params);
        if ("session.queue.clear".equals(normalized)) return handleQueueClear(params);
        if ("session.queue.remove".equals(normalized)) return handleQueueRemove(params);
        if ("session.queue.steer".equals(normalized)) return handleQueueSteer(params);
        if ("session.setReasoning".equals(normalized)) return handleSetReasoning(params);
        if ("session.setRuntime".equals(normalized)) return handleSetRuntime(params);
        if ("session.prompt".equals(normalized)) return handlePrompt(params);
        if ("session.abort".equals(normalized)) return handleAbort();
        if ("session.approve".equals(normalized)) return handleApprove(params);
        if ("session.answer".equals(normalized)) return handleAnswer(params);
        if ("session.undo".equals(normalized)) return handleUndo();
        if ("session.checkpoints".equals(normalized)) return handleSessionCheckpoints(params);
        if ("session.rewind".equals(normalized)) return handleSessionRewind(params);
        if ("session.redo".equals(normalized)) return handleSessionRedo(params);
        if ("session.fork".equals(normalized)) return handleSessionFork(params);
        if ("session.dismissInterrupted".equals(normalized)) return handleDismissInterrupted(params);
        if ("session.export".equals(normalized)) return handleSessionExport(params);
        if ("session.trajectory".equals(normalized)) return handleGetTrajectory();
        if ("memory.list".equals(normalized)) {
            return handleMemoryList(params);
        }
        if ("memory.save".equals(normalized)) {
            return handleMemorySave(params);
        }
        if ("memory.delete".equals(normalized)) {
            return handleMemoryDelete(params);
        }
        if ("memory.importClaude".equals(normalized)) {
            return handleMemoryImportClaude(params);
        }
        if ("files.preview".equals(normalized)) {
            return handlePreviewWorkspaceFile(params);
        }
        if ("files.upload".equals(normalized)) {
            return handleUploadFile(params);
        }
        if ("files.openInApp".equals(normalized)) {
            return handleOpenInApp(params);
        }
        if ("skills.list".equals(normalized)) {
            return handleListSkills();
        }
        if ("mcp.prompts".equals(normalized)) {
            return handleListMcpPrompts();
        }
        if ("mcp.resources".equals(normalized)) {
            return handleListMcpResources();
        }
        if ("stats.heatmap".equals(normalized)) {
            int days = params != null && params.has("days") && params.get("days").isNumber()
                    ? params.get("days").asInt(182)
                    : 182;
            return dailyUsageStatsStore.buildHeatmap(days);
        }
        if ("team.board".equals(normalized)) return teamTaskBoard.buildSnapshot();
        if ("team.setEnabled".equals(normalized)) return teamTaskBoard.setEnabled(params != null && params.has("enabled") && params.get("enabled").asBoolean(false));
        if (normalized.startsWith("a2a.server.")) return harnessOrchestrator.handleA2aRpc("harness." + normalized, params);
        if ("plugins.list".equals(normalized)) return buildPluginsPayload();
        if ("plugins.install".equals(normalized)) return handleInstallPlugin(params);
        if ("plugins.toggle".equals(normalized)) return handleTogglePlugin(params);
        if ("plugins.reload".equals(normalized)) return handleReloadPlugins(params);
        if ("plugins.update".equals(normalized)) return handleUpdatePlugin(params);
        if ("plugins.remove".equals(normalized)) return handleRemovePlugin(params);
        if (normalized.startsWith("harness.")) return handleHarnessRequest(normalized, params);
        if ("shutdown".equals(normalized)) {
            close();
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("shutdown", Boolean.TRUE);
            return result;
        }
        throw new IllegalArgumentException("Unsupported method: " + normalized);
    }

    public Map<String, Object> buildInitializeResult() {
        triggerBackgroundModelCatalogWarmup();
        Map<String, Object> sessionSnap = buildSessionSnapshot();
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("workspace", workspacePath.toString());
        result.put("workspaceName", resolveDisplayWorkspaceName());
        result.put("configured", Boolean.valueOf(isConfigured()));
        result.put("config", buildConfigSnapshot());
        result.put("session", sessionSnap);
        result.put("presets", buildProviderPresets());
        if (sessionSnap.get("interruptedTurn") != null) {
            result.put("interruptedTurn", sessionSnap.get("interruptedTurn"));
        }
        return result;
    }

    private boolean isBuiltinDefaultWorkspace() {
        Path builtin = Ai4jHttpDaemonServer.resolveBuiltinDefaultWorkspace();
        if (builtin == null || workspacePath == null) {
            return false;
        }
        return workspacePath.toAbsolutePath().normalize().toString()
                .equalsIgnoreCase(builtin.toAbsolutePath().normalize().toString());
    }

    private String resolveDisplayWorkspaceName() {
        if (isBuiltinDefaultWorkspace()) {
            return "默认工作区";
        }
        String custom = trimToNull(customWorkspaceName);
        if (custom != null) {
            return custom;
        }
        Path fileName = workspacePath.getFileName();
        return fileName == null ? workspacePath.toString() : fileName.toString();
    }

    public List<WorkspaceFolder> getAdditionalFolders() { return additionalFolders; }
    boolean isBusy() { synchronized (stateLock) { return anySessionBusyLocked(); } }
    boolean isActiveSlotBusy() { TuiSessionSlot slot = activeSlot; return slot != null && slot.busy; }
    boolean isSlotBusy(String sid) {
        if (isActiveSlotBusy()) return true;
        for (TuiSessionSlot s : backgroundSlots.values()) { if (s != null && s.busy) return true; }
        for (TuiSessionSlot s : pendingBackgroundSlots) { if (s != null && s.busy) return true; }
        return false;
    }

    public void updateWorkspaceFolders(String displayName, List<WorkspaceFolder> folders) {
        String nextCustomName = isBuiltinDefaultWorkspace() ? null : trimToNull(displayName);
        List<WorkspaceFolder> nextFolders = folders == null || folders.isEmpty()
                ? Collections.<WorkspaceFolder>emptyList()
                : Collections.unmodifiableList(new ArrayList<WorkspaceFolder>(folders));
        boolean nameChanged = !java.util.Objects.equals(this.customWorkspaceName, nextCustomName);
        boolean foldersChanged = !sameWorkspaceFolders(this.additionalFolders, nextFolders);
        this.customWorkspaceName = nextCustomName;
        this.additionalFolders = nextFolders;

        Set<Path> nextRoots = new java.util.LinkedHashSet<Path>();
        for (WorkspaceFolder folder : nextFolders) {
            Path fp = folder == null ? null : folder.resolvePath();
            if (fp != null) {
                nextRoots.add(fp);
            }
        }
        for (Path stale : new ArrayList<Path>(attachedFolderReadableRoots)) {
            if (!nextRoots.contains(stale)) {
                attachedFolderReadableRoots.remove(stale);
                extraReadableRoots.remove(stale);
            }
        }
        for (Path root : nextRoots) {
            attachedFolderReadableRoots.add(root);
            extraReadableRoots.add(root);
        }

        if (foldersChanged) {
            synchronized (stateLock) {
                if (anySessionBusyLocked()) {
                    pendingWorkspaceContextRebuild = true;
                } else {
                    String prevSid = activeSlot.sessionId();
                    resetPreparedRuntimeLocked();
                    if (!isBlank(prevSid) && sessionManager != null) {
                        activeSlot.pendingWorkspaceResumeSessionId = prevSid;
                    }
                }
            }
        }
        if (nameChanged || foldersChanged) {
            emitEvent("session.status", buildSessionSnapshot());
        }
    }

    private static boolean sameWorkspaceFolders(List<WorkspaceFolder> a, List<WorkspaceFolder> b) {
        if (a == b) return true;
        if (a == null || b == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            WorkspaceFolder fa = a.get(i);
            WorkspaceFolder fb = b.get(i);
            if (fa == fb) continue;
            if (fa == null || fb == null) return false;
            if (fa.isWritable() != fb.isWritable()) return false;
            if (!java.util.Objects.equals(fa.getPath(), fb.getPath())) return false;
            if (!java.util.Objects.equals(fa.getAlias(), fb.getAlias())) return false;
        }
        return true;
    }

    public boolean isConfigured() {
        synchronized (stateLock) {
            return isOptionsConfigured(currentOptions);
        }
    }

    private boolean isOptionsConfigured(CodeCommandOptions options) {
        if (options == null || isBlank(options.getModel())) {
            return false;
        }
        // If workspace references an activeProfile that does not exist in ~/.ai4j/providers.json
        // and no explicit CLI provider/model override was passed, require onboarding instead of
        // silently routing a mismatched modelOverride to the default OpenAI endpoint.
        if (isBlank(providerOverride) && isBlank(modelOverride)) {
            CliWorkspaceConfig wsCfg = providerConfigManager.loadWorkspaceConfig();
            String wsProfile = wsCfg == null ? null : trimToNull(wsCfg.getActiveProfile());
            if (!isBlank(wsProfile) && providerConfigManager.getProfile(wsProfile) == null) {
                return false;
            }
        }
        if (options.getProvider() == PlatformType.OLLAMA) {
            return true;
        }
        if (isLocalEndpoint(options.getBaseUrl())) {
            return true;
        }
        return !isBlank(options.getApiKey());
    }

    private boolean isLocalEndpoint(String baseUrl) {
        if (isBlank(baseUrl)) {
            return false;
        }
        String lower = baseUrl.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("http://localhost")
                || lower.startsWith("http://127.0.0.1")
                || lower.startsWith("http://[::1]")
                || lower.startsWith("http://0.0.0.0");
    }

    public Map<String, Object> buildConfigSnapshot() {
        synchronized (stateLock) {
            CodeCommandOptions opts = currentOptions;
            CliProvidersConfig providersConfig = providerConfigManager.loadProvidersConfig();
            CliWorkspaceConfig workspaceConfig = providerConfigManager.loadWorkspaceConfig();

            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("configured", Boolean.valueOf(isOptionsConfigured(opts)));
            map.put("workspace", workspacePath.toString());
            map.put("provider", opts == null || opts.getProvider() == null ? "openai" : opts.getProvider().getPlatform());
            map.put("protocol", opts == null || opts.getProtocol() == null ? "chat" : opts.getProtocol().getValue());
            map.put("model", opts == null ? null : opts.getModel());
            map.put("baseUrl", opts == null ? null : opts.getBaseUrl());
            map.put("apiKeyConfigured", Boolean.valueOf(opts != null && !isBlank(opts.getApiKey())));
            map.put("apiKeyMasked", PromptAttachmentSupport.maskApiKey(opts == null ? null : opts.getApiKey()));
            map.put("activeProfile", firstNonBlank(
                    workspaceConfig == null ? null : workspaceConfig.getActiveProfile(),
                    providersConfig == null ? null : providersConfig.getDefaultProfile()
            ));
            map.put("approvalMode", configuredApprovalMode.getValue());

            List<Map<String, Object>> profiles = new ArrayList<Map<String, Object>>();
            if (providersConfig != null && providersConfig.getProfiles() != null) {
                for (Map.Entry<String, CliProviderProfile> entry : providersConfig.getProfiles().entrySet()) {
                    CliProviderProfile profile = entry.getValue();
                    if (profile == null) {
                        continue;
                    }
                    Map<String, Object> item = new LinkedHashMap<String, Object>();
                    item.put("name", entry.getKey());
                    item.put("provider", profile.getProvider());
                    item.put("protocol", profile.getProtocol());
                    item.put("model", profile.getModel());
                    item.put("baseUrl", profile.getBaseUrl());
                    item.put("apiKeyConfigured", Boolean.valueOf(!isBlank(profile.getApiKey())));
                    item.put("apiKeyMasked", PromptAttachmentSupport.maskApiKey(profile.getApiKey()));
                    item.put("customModels", profile.getCustomModels() == null ? Collections.<String>emptyList() : new ArrayList<String>(profile.getCustomModels()));
                    if (profile.getEnabledModels() != null) {
                        item.put("enabledModels", new ArrayList<String>(profile.getEnabledModels()));
                    }
                    profiles.add(item);
                }
            }
            map.put("profiles", profiles);
            map.put("presets", buildProviderPresets());
            return map;
        }
    }

    private Map<String, Object> handleSaveProvider(ObjectNode params) throws Exception {
        if (params == null) {
            throw new IllegalArgumentException("provider config payload is required");
        }
        String providerRaw = firstNonBlank(CliJson.getString(params, "provider"), "openai");
        PlatformType provider = parsePlatformType(providerRaw);
        String baseUrl = normalizeSavedBaseUrl(provider, trimToNull(CliJson.getString(params, "baseUrl")));
        String protocolRaw = trimToNull(CliJson.getString(params, "protocol"));
        CliProtocol protocol = CliProtocol.resolveConfigured(protocolRaw, provider, baseUrl);
        String model = trimToNull(CliJson.getString(params, "model"));
        List<String> requestedCustomModels = PromptAttachmentSupport.parseCustomModelsParam(params);
        List<String> requestedEnabledModels = PromptAttachmentSupport.parseEnabledModelsParam(params);
        String rawApiKey = trimToNull(CliJson.getString(params, "apiKey"));
        String requestedProfileName = trimToNull(CliJson.getString(params, "profileName"));
        String previousProfileName = trimToNull(CliJson.getString(params, "previousProfileName"));
        boolean createNew = params.has("createNew") && params.get("createNew").asBoolean(false);
        boolean activate = !params.has("activate") || params.get("activate").asBoolean(true);
        if (isBlank(model) && createNew) {
            if (requestedEnabledModels != null && !requestedEnabledModels.isEmpty()) {
                model = requestedEnabledModels.get(0);
            } else if (requestedCustomModels != null && !requestedCustomModels.isEmpty()) {
                model = requestedCustomModels.get(0);
            }
        }
        if (isBlank(model) && createNew) {
            activate = false;
        }
        String requestedEffort = trimToNull(CliJson.getString(params, "reasoningEffort"));
        int requestedContextWindow = CliJson.getIntValue(params, "contextWindow");
        int requestedMaxOutput = CliJson.getIntValue(params, "maxOutputTokens");

        boolean shouldTriggerWarmup = false;
        synchronized (stateLock) {
            CliProvidersConfig providersConfig = providerConfigManager.loadProvidersConfig();
            CliWorkspaceConfig workspaceConfig = providerConfigManager.loadWorkspaceConfig();
            String profileName = PromptAttachmentSupport.resolveProfileName(
                    requestedProfileName, provider.getPlatform(), baseUrl, createNew,
                    providersConfig.getProfiles() == null ? Collections.<String>emptySet() : providersConfig.getProfiles().keySet());
            String lookupName = !isBlank(previousProfileName) ? previousProfileName : profileName;
            String existingKey = createNew ? null : PromptAttachmentSupport.resolveExistingProfileKey(providersConfig, lookupName);
            CliProviderProfile existing = existingKey != null && providersConfig.getProfiles() != null
                    ? providersConfig.getProfiles().get(existingKey) : null;
            List<String> effectiveCustomModels = requestedCustomModels != null
                    ? (requestedCustomModels.isEmpty() ? null : requestedCustomModels)
                    : (existing == null ? null : existing.getCustomModels());
            List<String> effectiveEnabledModels = requestedEnabledModels != null
                    ? new ArrayList<String>(requestedEnabledModels)
                    : (existing == null ? null : existing.getEnabledModels());
            if (requestedEnabledModels == null && effectiveEnabledModels != null && !isBlank(model) && !effectiveEnabledModels.contains(model)) {
                effectiveEnabledModels.add(model);
            }
            if (isBlank(model) && !createNew) {
                if (existing != null && !isBlank(existing.getModel())) {
                    model = existing.getModel();
                } else if (effectiveCustomModels != null && !effectiveCustomModels.isEmpty()) {
                    model = effectiveCustomModels.get(0);
                } else if (activate) {
                    throw new IllegalArgumentException("model is required");
                }
            }
            boolean editingActive = !createNew && (PromptAttachmentSupport.isProfileCurrentlyActive(providersConfig, workspaceConfig, profileName)
                    || (!isBlank(previousProfileName) && PromptAttachmentSupport.isProfileCurrentlyActive(providersConfig, workspaceConfig, previousProfileName)));
            boolean willActivate = activate || editingActive;
            if (willActivate && anySessionBusyLocked()) {
                throw new IllegalStateException("Cannot switch model provider while a turn is running; abort first.");
            }
            // If user left apiKey blank when editing an existing profile, keep the previously stored key (never steal key when createNew=true)
            String effectiveApiKey = rawApiKey;
            if (isBlank(effectiveApiKey) && !createNew) {
                if (existing != null && !isBlank(existing.getApiKey())) {
                    effectiveApiKey = existing.getApiKey();
                } else if (editingActive && currentOptions != null
                        && currentOptions.getProvider() == provider
                        && !isBlank(currentOptions.getApiKey())) {
                    effectiveApiKey = currentOptions.getApiKey();
                }
            }

            CliProviderProfile profile = CliProviderProfile.builder()
                    .provider(provider.getPlatform())
                    .protocol(protocol.getValue())
                    .model(model)
                    .baseUrl(baseUrl)
                    .apiKey(effectiveApiKey)
                    .customModels(effectiveCustomModels)
                    .enabledModels(effectiveEnabledModels)
                    .build();
            if (!createNew && !isBlank(previousProfileName) && !previousProfileName.equals(profileName)) {
                providersConfig.getProfiles().remove(previousProfileName);
            }
            providersConfig.getProfiles().put(profileName, profile);
            if (willActivate) {
                String prevBase = lastFetchedModelsBaseUrl;
                String prevProf = lastFetchedModelsProfile;
                boolean profileChanged = !isBlank(prevProf) && !prevProf.equalsIgnoreCase(profileName);
                boolean baseChanged = !isBlank(baseUrl) && !isBlank(prevBase) && !baseUrl.equalsIgnoreCase(prevBase);
                if (baseChanged || profileChanged) {
                    modelCatalog.clear();
                    lastFetchedModelsBaseUrl = null;
                    lastFetchedModelsProfile = null;
                }
                if (!isBlank(baseUrl)) {
                    warmedUpModelBaseUrls.remove(resolveModelsEndpoint(provider.getPlatform(), baseUrl));
                }
                Map<String, Object> catalogEntry = isBlank(model) ? null : lookupModelCatalog(model);
                if (requestedContextWindow <= 0 && catalogEntry != null) requestedContextWindow = asPositiveInt(catalogEntry.get("contextWindow"));
                if (requestedMaxOutput <= 0 && catalogEntry != null) requestedMaxOutput = asPositiveInt(catalogEntry.get("maxOutputTokens"));
                this.activeContextLimit = (this.manualContextWindowOverride != null && this.manualContextWindowOverride.intValue() > 0)
                        ? Math.max(1024, this.manualContextWindowOverride.intValue())
                        : (requestedContextWindow > 0 ? Math.max(1024, requestedContextWindow) : DEFAULT_CONTEXT_LIMIT);
                this.activeMaxOutputTokens = requestedMaxOutput > 0 ? Integer.valueOf(requestedMaxOutput) : null;
                if (!isBlank(requestedEffort)) {
                    this.activeReasoningEffort = RuntimeSettingsStore.sanitizeEffort(requestedEffort);
                } else if (!isBlank(model)) {
                    String stickyEffort = settingsStore.getStickyEffortForModel(model);
                    boolean isReasoningModel = catalogEntry != null && Boolean.TRUE.equals(catalogEntry.get("reasoning"));
                    @SuppressWarnings("unchecked")
                    List<String> levels = (catalogEntry != null && catalogEntry.get("reasoningLevels") instanceof List)
                            ? (List<String>) catalogEntry.get("reasoningLevels") : null;
                    String defaultLevel = (catalogEntry != null && catalogEntry.get("defaultReasoningLevel") != null)
                            ? trimToNull(String.valueOf(catalogEntry.get("defaultReasoningLevel"))) : null;
                    if (isReasoningModel || (levels != null && !levels.isEmpty())) {
                        this.activeReasoningEffort = (!isBlank(stickyEffort) && (levels == null || levels.isEmpty() || containsIgnoreCase(levels, stickyEffort)))
                                ? stickyEffort : choosePreferredReasoningLevel(levels, defaultLevel);
                    } else {
                        this.activeReasoningEffort = null;
                    }
                }
                if (!isBlank(model)) settingsStore.saveStickyModelSelection(provider.getPlatform(), model, this.activeReasoningEffort);
                shouldTriggerWarmup = catalogEntry == null && !isBlank(baseUrl);
                providersConfig.setDefaultProfile(profileName);
                providerConfigManager.saveProvidersConfig(providersConfig);
                workspaceConfig.setActiveProfile(profileName);
                workspaceConfig.setModelOverride(null);
                providerConfigManager.saveWorkspaceConfig(workspaceConfig);
                this.providerOverride = null;
                this.protocolOverride = null;
                this.modelOverride = null;
                this.apiKeyOverride = null;
                this.baseUrlOverride = null;
                refreshCurrentOptions();
                resetPreparedRuntimeLocked();
            } else {
                providerConfigManager.saveProvidersConfig(providersConfig);
            }
        }
        if (shouldTriggerWarmup) {
            triggerBackgroundModelCatalogWarmup();
        }

        Map<String, Object> configSnapshot = buildConfigSnapshot();
        Map<String, Object> sessionSnapshot = buildSessionSnapshot();

        Map<String, Object> eventData = new LinkedHashMap<String, Object>();
        eventData.put("configured", Boolean.valueOf(isConfigured()));
        eventData.put("config", configSnapshot);
        eventData.put("session", sessionSnapshot);
        emitEvent("config.updated", eventData);
        emitEvent("session.status", sessionSnapshot);

        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("configured", Boolean.valueOf(isConfigured()));
        result.put("config", configSnapshot);
        result.put("session", sessionSnapshot);
        return result;
    }

    private Map<String, Object> handleDeleteProvider(ObjectNode params) throws Exception {
        String requested = params == null ? null : firstNonBlank(CliJson.getString(params, "profileName"), CliJson.getString(params, "name"));
        if (isBlank(requested)) throw new IllegalArgumentException("profileName is required");
        String deletedKey;
        synchronized (stateLock) {
            CliProvidersConfig providersConfig = providerConfigManager.loadProvidersConfig();
            CliWorkspaceConfig workspaceConfig = providerConfigManager.loadWorkspaceConfig();
            deletedKey = PromptAttachmentSupport.resolveExistingProfileKey(providersConfig, requested);
            if (deletedKey == null) throw new IllegalArgumentException("provider profile not found: " + requested);
            boolean deletingActive = PromptAttachmentSupport.isProfileCurrentlyActive(providersConfig, workspaceConfig, deletedKey);
            if (deletingActive && anySessionBusyLocked()) {
                throw new IllegalStateException("Cannot delete active model provider while a turn is running; abort first.");
            }
            boolean activeChanged = PromptAttachmentSupport.removeProfileAndReassignActive(
                    providerConfigManager, providersConfig, workspaceConfig, deletedKey);
            if (activeChanged || (lastFetchedModelsProfile != null && lastFetchedModelsProfile.equalsIgnoreCase(deletedKey))) {
                modelCatalog.clear();
                lastFetchedModelsBaseUrl = null;
                lastFetchedModelsProfile = null;
            }
            if (activeChanged) {
                this.providerOverride = null;
                this.protocolOverride = null;
                this.modelOverride = null;
                this.apiKeyOverride = null;
                this.baseUrlOverride = null;
                refreshCurrentOptions();
                resetPreparedRuntimeLocked();
            }
        }
        Map<String, Object> configSnapshot = buildConfigSnapshot();
        Map<String, Object> sessionSnapshot = buildSessionSnapshot();
        Map<String, Object> eventData = new LinkedHashMap<String, Object>();
        eventData.put("configured", Boolean.valueOf(isConfigured()));
        eventData.put("config", configSnapshot);
        eventData.put("session", sessionSnapshot);
        emitEvent("config.updated", eventData);
        emitEvent("session.status", sessionSnapshot);
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("deleted", Boolean.TRUE);
        result.put("deletedProfile", deletedKey);
        result.put("configured", Boolean.valueOf(isConfigured()));
        result.put("config", configSnapshot);
        result.put("session", sessionSnapshot);
        return result;
    }

    private Map<String, Object> handleFetchModels(ObjectNode params) throws Exception {
        CodeCommandOptions snapOpts;
        String activeProfileName;
        synchronized (stateLock) {
            snapOpts = currentOptions;
            CliWorkspaceConfig wsCfg = providerConfigManager.loadWorkspaceConfig();
            CliProvidersConfig provCfg = providerConfigManager.loadProvidersConfig();
            activeProfileName = firstNonBlank(wsCfg == null ? null : wsCfg.getActiveProfile(), provCfg == null ? null : provCfg.getDefaultProfile());
        }
        String requestedProfile = params == null ? null : trimToNull(CliJson.getString(params, "profileName"));
        String[] resolved = RuntimeConnectivityProbeSupport.resolveProviderCredentialsForFetch(params, providerConfigManager, harnessOrchestrator, snapOpts);
        String providerRaw = resolved[0], rawBaseUrl = resolved[1], apiKey = resolved[2];
        if (isBlank(rawBaseUrl)) throw new IllegalArgumentException("baseUrl is required to fetch models");
        String modelsUrl = resolveModelsEndpoint(providerRaw, rawBaseUrl);
        List<Map<String, Object>> rawItems = fetchModelDescriptorsFromUrl(modelsUrl, apiKey);
        boolean isActiveTarget = isBlank(requestedProfile) || requestedProfile.equalsIgnoreCase(activeProfileName);
        List<Map<String, Object>> enrichedItems = new ArrayList<Map<String, Object>>(rawItems.size());
        List<String> models = new ArrayList<String>(rawItems.size());
        for (Map<String, Object> item : rawItems) {
            String id = item == null ? null : (String) item.get("id");
            if (!isBlank(id)) {
                Map<String, Object> enriched = modelsDevRegistry.enrichCatalogItem(item);
                enrichedItems.add(enriched);
                models.add(id);
                if (isActiveTarget) modelCatalog.put(id, enriched);
            }
        }
        if (isActiveTarget) {
            if (!isBlank(rawBaseUrl)) lastFetchedModelsBaseUrl = rawBaseUrl;
            lastFetchedModelsProfile = firstNonBlank(requestedProfile, activeProfileName);
            boolean statusChanged;
            synchronized (stateLock) { statusChanged = applyDiscoveredModelMetadataLocked(); }
            if (statusChanged) emitEvent("session.status", buildSessionSnapshot());
        }
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("url", modelsUrl);
        result.put("count", Integer.valueOf(models.size()));
        result.put("models", models);
        result.put("items", enrichedItems);
        return result;
    }

    private Map<String, Object> handleProbeModel(ObjectNode params) {
        CodeCommandOptions snapOpts;
        synchronized (stateLock) { snapOpts = currentOptions; }
        return RuntimeConnectivityProbeSupport.probeConfiguredProviderModel(params, providerConfigManager, harnessOrchestrator, snapOpts);
    }

    void triggerBackgroundModelCatalogWarmup() {
        if (closed.get() || !modelCatalog.isEmpty()) {
            return;
        }
        final String providerRaw;
        final String rawBaseUrl;
        final String apiKey;
        synchronized (stateLock) {
            if (currentOptions == null || isBlank(currentOptions.getBaseUrl())) {
                return;
            }
            providerRaw = currentOptions.getProvider() == null ? "openai" : currentOptions.getProvider().getPlatform();
            rawBaseUrl = currentOptions.getBaseUrl();
            apiKey = currentOptions.getApiKey();
        }
        final String modelsUrl = resolveModelsEndpoint(providerRaw, rawBaseUrl);
        if (!warmedUpModelBaseUrls.add(modelsUrl)) {
            return;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                if (closed.get()) {
                    return;
                }
                try {
                    List<Map<String, Object>> items = fetchModelDescriptorsFromUrl(modelsUrl, apiKey);
                    if (closed.get() || items.isEmpty()) {
                        return;
                    }
                    populateModelCatalog(rawBaseUrl, items);
                    boolean emit;
                    synchronized (stateLock) {
                        boolean updated = applyDiscoveredModelMetadataLocked();
                        String currentModel = currentOptions == null ? null : trimToNull(currentOptions.getModel());
                        emit = updated || (!isBlank(currentModel) && lookupModelCatalog(currentModel) != null);
                    }
                    if (emit && !closed.get()) {
                        emitEvent("session.status", buildSessionSnapshot());
                    }
                } catch (Exception ignored) {
                }
            }
        }, "ai4j-model-catalog-warmup");
        t.setDaemon(true);
        t.start();
    }

    private List<Map<String, Object>> fetchModelDescriptorsFromUrl(String modelsUrl, String apiKey) throws IOException {
        HttpURLConnection conn = openModelDiscoveryConnection(modelsUrl);
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(6000);
        conn.setRequestProperty("Accept", "application/json");
        if (!isBlank(apiKey)) {
            conn.setRequestProperty("Authorization", "Bearer " + apiKey);
        }

        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = readStreamToString(stream);
        conn.disconnect();
        if (status >= 400) {
            throw new IllegalStateException("GET " + modelsUrl + " returned HTTP " + status
                    + (isBlank(body) ? "" : ": " + firstLineClip(body, 160)));
        }
        return extractModelDescriptors(body);
    }

    private List<String> populateModelCatalog(String rawBaseUrl, List<Map<String, Object>> items) {
        List<String> models = new ArrayList<String>(items == null ? 0 : items.size());
        if (items != null) {
            for (Map<String, Object> item : items) {
                String id = item == null ? null : (String) item.get("id");
                if (!isBlank(id)) {
                    Map<String, Object> enriched = modelsDevRegistry.enrichCatalogItem(item);
                    models.add(id);
                    modelCatalog.put(id, enriched);
                }
            }
        }
        if (!isBlank(rawBaseUrl)) {
            lastFetchedModelsBaseUrl = rawBaseUrl;
        }
        return models;
    }

    private boolean applyDiscoveredModelMetadataLocked() {
        String currentModel = currentOptions == null ? null : trimToNull(currentOptions.getModel());
        if (isBlank(currentModel)) {
            return false;
        }
        Map<String, Object> activeMeta = lookupModelCatalog(currentModel);
        if (activeMeta == null) {
            return false;
        }
        boolean changed = false;
        if (this.manualContextWindowOverride == null) {
            int cw = asPositiveInt(activeMeta.get("contextWindow"));
            if (cw > 0 && cw != this.activeContextLimit) {
                this.activeContextLimit = Math.max(1024, cw);
                syncCompactionOptionsToActiveSessionLocked();
                changed = true;
            }
        }
        int mo = asPositiveInt(activeMeta.get("maxOutputTokens"));
        if (mo > 0 && (this.activeMaxOutputTokens == null || this.activeMaxOutputTokens.intValue() != mo)) {
            this.activeMaxOutputTokens = Integer.valueOf(mo);
            changed = true;
        }
        @SuppressWarnings("unchecked")
        List<String> levels = activeMeta.get("reasoningLevels") instanceof List
                ? (List<String>) activeMeta.get("reasoningLevels")
                : null;
        String defaultLevel = activeMeta.get("defaultReasoningLevel") == null
                ? null
                : trimToNull(String.valueOf(activeMeta.get("defaultReasoningLevel")));
        if (levels != null && !levels.isEmpty()) {
            if (isBlank(this.activeReasoningEffort) || !containsIgnoreCase(levels, this.activeReasoningEffort)) {
                String preferred = choosePreferredReasoningLevel(levels, defaultLevel);
                if (preferred != null && !preferred.equals(this.activeReasoningEffort)) {
                    this.activeReasoningEffort = preferred;
                    changed = true;
                }
            }
        } else if (isBlank(this.activeReasoningEffort) && !isBlank(defaultLevel)) {
            String sanitizedDefault = RuntimeSettingsStore.sanitizeEffort(defaultLevel);
            if (sanitizedDefault != null) {
                this.activeReasoningEffort = sanitizedDefault;
                changed = true;
            }
        }
        return changed;
    }

    int resolveActiveContextLimitLocked() {
        if (this.manualContextWindowOverride != null && this.manualContextWindowOverride.intValue() > 0) {
            return Math.max(1024, this.manualContextWindowOverride.intValue());
        }
        int catalogLimit = resolveAutoContextLimitFromCatalogLocked();
        if (catalogLimit != this.activeContextLimit && currentOptions != null && !isBlank(currentOptions.getModel())
                && lookupModelCatalog(currentOptions.getModel()) != null) {
            this.activeContextLimit = catalogLimit;
        }
        return Math.max(1024, this.activeContextLimit > 0 ? this.activeContextLimit : DEFAULT_CONTEXT_LIMIT);
    }

    private int resolveAutoContextLimitFromCatalogLocked() {
        if (currentOptions != null && !isBlank(currentOptions.getModel())) {
            Map<String, Object> activeMeta = lookupModelCatalog(currentOptions.getModel());
            if (activeMeta != null) {
                int cw = asPositiveInt(activeMeta.get("contextWindow"));
                if (cw > 0) {
                    return Math.max(1024, cw);
                }
            }
        }
        return DEFAULT_CONTEXT_LIMIT;
    }

    private Map<String, Object> lookupModelCatalog(String modelId) {
        if (isBlank(modelId)) {
            return null;
        }
        Map<String, Object> exact = modelCatalog.get(modelId);
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, Map<String, Object>> entry : modelCatalog.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(modelId)) {
                return entry.getValue();
            }
        }
        return modelsDevRegistry.lookupAsCatalogMap(modelId);
    }

    private static boolean containsIgnoreCase(List<String> list, String value) {
        if (list == null || value == null) {
            return false;
        }
        for (String item : list) {
            if (item != null && item.equalsIgnoreCase(value)) {
                return true;
            }
        }
        return false;
    }

    private static String choosePreferredReasoningLevel(List<String> levels, String defaultLevel) {
        String cleanDefault = RuntimeSettingsStore.sanitizeEffort(defaultLevel);
        if (levels == null || levels.isEmpty()) {
            return cleanDefault != null ? cleanDefault : "medium";
        }
        if (cleanDefault != null) {
            for (String lvl : levels) {
                if (lvl != null && lvl.equalsIgnoreCase(cleanDefault)) {
                    return lvl.toLowerCase(Locale.ROOT);
                }
            }
        }
        for (String lvl : levels) {
            if ("medium".equalsIgnoreCase(lvl)) {
                return "medium";
            }
        }
        for (String lvl : levels) {
            String sanitized = RuntimeSettingsStore.sanitizeEffort(lvl);
            if (sanitized != null) {
                return sanitized;
            }
        }
        return "medium";
    }

    private HttpURLConnection openModelDiscoveryConnection(String targetUrl) throws IOException {
        URL url = new URL(targetUrl);
        if (isLocalEndpoint(targetUrl)) {
            return (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
        }
        return (HttpURLConnection) url.openConnection();
    }

    private String resolveModelsEndpoint(String providerRaw, String rawBaseUrl) {
        String trimmed = rawBaseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if ("ollama".equalsIgnoreCase(providerRaw) && !trimmed.toLowerCase(Locale.ROOT).endsWith("/v1")) {
            return trimmed + "/api/tags";
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.endsWith("/models") || lower.endsWith("/api/tags")) {
            return trimmed;
        }
        if (lower.endsWith("/v1") || lower.endsWith("/v4")) {
            return trimmed + "/models";
        }
        return trimmed + "/v1/models";
    }

    private List<Map<String, Object>> extractModelDescriptors(String jsonBody) {
        ObjectNode root = CliJson.parseObjectOrNull(jsonBody);
        if (root == null) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> descriptors = new ArrayList<Map<String, Object>>();
        ArrayNode data = CliJson.getArray(root, "data");
        if (data != null) {
            for (int i = 0; i < data.size(); i++) {
                ObjectNode item = CliJson.getObject(data, i);
                Map<String, Object> desc = parseOpenAiModelDescriptor(item);
                if (desc != null) {
                    descriptors.add(desc);
                }
            }
        }
        ArrayNode ollamaModels = CliJson.getArray(root, "models");
        if (descriptors.isEmpty() && ollamaModels != null) {
            for (int i = 0; i < ollamaModels.size(); i++) {
                ObjectNode item = CliJson.getObject(ollamaModels, i);
                String name = item == null ? null : firstNonBlank(CliJson.getString(item, "name"), CliJson.getString(item, "id"));
                if (isBlank(name)) {
                    continue;
                }
                Map<String, Object> desc = new LinkedHashMap<String, Object>();
                desc.put("id", name);
                desc.put("displayName", name);
                desc.put("group", classifyModelGroup(name, "ollama"));
                desc.put("ownedBy", "ollama");
                desc.put("recommendedProtocol", "chat");
                desc.put("reasoning", Boolean.FALSE);
                desc.put("reasoningLevels", Collections.<String>emptyList());
                desc.put("inputModalities", Collections.singletonList("text"));
                desc.put("toolCall", Boolean.TRUE);
                descriptors.add(desc);
            }
        }
        return descriptors;
    }

    Map<String, Object> parseOpenAiModelDescriptor(ObjectNode item) {
        if (item == null) {
            return null;
        }
        String id = trimToNull(CliJson.getString(item, "id"));
        if (isBlank(id)) {
            return null;
        }
        String displayName = firstNonBlank(CliJson.getString(item, "display_name"), CliJson.getString(item, "name"), id);
        String ownedBy = trimToNull(CliJson.getString(item, "owned_by"));
        ObjectNode limitsObj = CliJson.getObject(item, "limits");
        ObjectNode topProviderObj = CliJson.getObject(item, "top_provider");
        int contextWindow = firstPositiveInt(
                safeIntValue(item, "context_window"),
                safeIntValue(item, "context_length"),
                safeIntValue(item, "max_input_tokens"),
                safeIntValue(item, "max_context_tokens"),
                safeIntValue(item, "max_model_len"),
                safeIntValue(limitsObj, "context"),
                safeIntValue(limitsObj, "input"),
                safeIntValue(topProviderObj, "context_length")
        );
        int maxOutputTokens = firstPositiveInt(
                safeIntValue(item, "max_output_tokens"),
                safeIntValue(item, "max_tokens"),
                safeIntValue(limitsObj, "output"),
                safeIntValue(topProviderObj, "max_completion_tokens")
        );

        List<String> reasoningLevels = new ArrayList<String>();
        Map<String, String> reasoningLevelDescriptions = new LinkedHashMap<String, String>();
        extractReasoningLevelsFromArray(CliJson.getArray(item, "reasoning_levels"), reasoningLevels, reasoningLevelDescriptions);
        extractReasoningLevelsFromArray(CliJson.getArray(item, "supported_reasoning_levels"), reasoningLevels, reasoningLevelDescriptions);
        extractReasoningLevelsFromArray(CliJson.getArray(item, "supported_efforts"), reasoningLevels, reasoningLevelDescriptions);
        extractReasoningLevelsFromArray(CliJson.getArray(item, "reasoning_effort_levels"), reasoningLevels, reasoningLevelDescriptions);

        JsonNode reasoningNode = item.get("reasoning");
        ObjectNode reasoningObj = (reasoningNode != null && reasoningNode.isObject()) ? (ObjectNode) reasoningNode : null;
        if (reasoningObj != null) {
            extractReasoningLevelsFromArray(CliJson.getArray(reasoningObj, "levels"), reasoningLevels, reasoningLevelDescriptions);
            extractReasoningLevelsFromArray(CliJson.getArray(reasoningObj, "supported_efforts"), reasoningLevels, reasoningLevelDescriptions);
            extractReasoningLevelsFromArray(CliJson.getArray(reasoningObj, "efforts"), reasoningLevels, reasoningLevelDescriptions);
        }

        String defaultReasoningLevel = firstNonBlank(
                trimToNull(CliJson.getString(item, "default_reasoning_level")),
                trimToNull(CliJson.getString(item, "default_effort")),
                trimToNull(CliJson.getString(item, "default_reasoning_effort")),
                reasoningObj == null ? null : trimToNull(CliJson.getString(reasoningObj, "default"))
        );

        boolean reasoningFlag = false;
        if (reasoningNode != null) {
            if (reasoningNode.isBoolean()) {
                reasoningFlag = reasoningNode.asBoolean(false);
            } else if (reasoningObj != null) {
                JsonNode enabledNode = reasoningObj.get("enabled");
                if (enabledNode != null && !enabledNode.isNull()) {
                    reasoningFlag = enabledNode.asBoolean(false);
                }
            }
        }
        boolean reasoning = reasoningFlag || !reasoningLevels.isEmpty() || !isBlank(defaultReasoningLevel);

        List<String> inputModalities = new ArrayList<String>();
        ObjectNode modalitiesObj = CliJson.getObject(item, "modalities");
        ArrayNode inputArr = modalitiesObj == null ? CliJson.getArray(item, "input_modalities") : CliJson.getArray(modalitiesObj, "input");
        if (inputArr != null) {
            for (int i = 0; i < inputArr.size(); i++) {
                JsonNode n = inputArr.get(i);
                if (n != null && n.isTextual() && !isBlank(n.asText())) {
                    inputModalities.add(n.asText().trim());
                }
            }
        }
        if (inputModalities.isEmpty()) {
            inputModalities.add("text");
        }

        JsonNode toolCallNode = item.get("tool_call");
        boolean toolCall = toolCallNode != null && toolCallNode.asBoolean(false);
        if (!toolCall) {
            ArrayNode paramsArr = CliJson.getArray(item, "supported_parameters");
            if (paramsArr != null) {
                for (int i = 0; i < paramsArr.size(); i++) {
                    JsonNode n = paramsArr.get(i);
                    if (n != null && "tools".equalsIgnoreCase(n.asText())) {
                        toolCall = true;
                        break;
                    }
                }
            }
        }

        Map<String, Object> desc = new LinkedHashMap<String, Object>();
        desc.put("id", id);
        desc.put("displayName", displayName);
        desc.put("group", classifyModelGroup(id, ownedBy));
        if (!isBlank(ownedBy)) {
            desc.put("ownedBy", ownedBy);
        }
        if (contextWindow > 0) {
            desc.put("contextWindow", Integer.valueOf(contextWindow));
        }
        if (maxOutputTokens > 0) {
            desc.put("maxOutputTokens", Integer.valueOf(maxOutputTokens));
        }
        desc.put("reasoning", Boolean.valueOf(reasoning));
        desc.put("reasoningLevels", reasoningLevels);
        if (!isBlank(defaultReasoningLevel)) {
            desc.put("defaultReasoningLevel", defaultReasoningLevel);
        }
        if (!reasoningLevelDescriptions.isEmpty()) {
            desc.put("reasoningLevelDescriptions", reasoningLevelDescriptions);
        }
        desc.put("inputModalities", inputModalities);
        desc.put("toolCall", Boolean.valueOf(toolCall));
        desc.put("recommendedProtocol", recommendProtocolForModel(id));
        return desc;
    }

    private static void extractReasoningLevelsFromArray(ArrayNode arr,
                                                        List<String> targetLevels,
                                                        Map<String, String> targetDescriptions) {
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.size(); i++) {
            JsonNode n = arr.get(i);
            if (n == null || n.isNull()) {
                continue;
            }
            if (n.isTextual()) {
                String effort = trimToNull(n.asText());
                if (!isBlank(effort) && !containsIgnoreCase(targetLevels, effort)) {
                    targetLevels.add(effort);
                }
            } else if (n.isObject()) {
                String effort = firstNonBlank(
                        trimToNull(CliJson.getString(n, "effort")),
                        trimToNull(CliJson.getString(n, "id")),
                        trimToNull(CliJson.getString(n, "level")),
                        trimToNull(CliJson.getString(n, "value"))
                );
                if (!isBlank(effort)) {
                    if (!containsIgnoreCase(targetLevels, effort)) {
                        targetLevels.add(effort);
                    }
                    String description = trimToNull(CliJson.getString(n, "description"));
                    if (!isBlank(description) && !targetDescriptions.containsKey(effort)) {
                        targetDescriptions.put(effort, description);
                    }
                }
            }
        }
    }

    private static int safeIntValue(JsonNode node, String key) {
        if (node == null || key == null) {
            return 0;
        }
        JsonNode v = node.get(key);
        if (v == null || v.isNull() || v.isMissingNode()) {
            return 0;
        }
        if (v.isNumber()) {
            return v.intValue();
        }
        if (v.isTextual()) {
            String s = v.asText().trim();
            if (s.isEmpty()) {
                return 0;
            }
            try {
                return Integer.parseInt(s);
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    private String classifyModelGroup(String modelId, String ownedBy) {
        String lower = modelId == null ? "" : modelId.toLowerCase(Locale.ROOT);
        if (lower.contains("claude")) {
            return "Claude";
        }
        if (lower.contains("gpt") || lower.contains("codex") || lower.startsWith("o1") || lower.startsWith("o3") || lower.startsWith("o4")) {
            return "GPT";
        }
        if (lower.contains("gemini")) {
            return "Gemini";
        }
        if (lower.contains("deepseek")) {
            return "DeepSeek";
        }
        if (lower.contains("qwen")) {
            return "Qwen";
        }
        if (lower.contains("glm")) {
            return "GLM";
        }
        if (lower.startsWith("group/") || lower.startsWith("auto/")) {
            return "Routing";
        }
        return isBlank(ownedBy) ? "Other" : ownedBy;
    }

    private String recommendProtocolForModel(String modelId) {
        String lower = modelId == null ? "" : modelId.toLowerCase(Locale.ROOT);
        if (lower.contains("claude")) {
            return "messages";
        }
        if (lower.contains("gpt-5") || lower.contains("gpt-6") || lower.contains("codex")) {
            return "responses";
        }
        return "chat";
    }

    private static int firstPositiveInt(int... values) {
        if (values == null) {
            return 0;
        }
        for (int v : values) {
            if (v > 0) {
                return v;
            }
        }
        return 0;
    }

    private static int asPositiveInt(Object val) {
        if (val instanceof Number) {
            int n = ((Number) val).intValue();
            return n > 0 ? n : 0;
        }
        return 0;
    }

    private String readStreamToString(InputStream stream) throws IOException {
        if (stream == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(line);
            }
        }
        return sb.toString();
    }

    private String normalizeSavedBaseUrl(PlatformType provider, String baseUrl) {
        if (isBlank(baseUrl)) {
            return null;
        }
        String trimmed = baseUrl.trim();
        if (provider == PlatformType.OPENAI) {
            // OpenAiChatService / OpenAiResponsesService automatically append `v1/...`;
            // strip a trailing `/v1` or `/v1/` so OpenAI-compatible gateways never hit `/v1/v1/...`.
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if (lower.endsWith("/v1/")) {
                trimmed = trimmed.substring(0, trimmed.length() - 3);
            } else if (lower.endsWith("/v1")) {
                trimmed = trimmed.substring(0, trimmed.length() - 2);
            }
            if (!trimmed.endsWith("/")) {
                trimmed = trimmed + "/";
            }
        }
        return trimmed;
    }

    public Map<String, Object> buildSessionSnapshot() {
        return buildSessionSnapshotForSlot(activeSlot);
    }

    private Map<String, Object> buildSessionSnapshotForSlot(TuiSessionSlot slot) {
        synchronized (stateLock) {
            TuiSessionSlot target = slot == null ? activeSlot : slot;
            CodeCommandOptions opts = currentOptions;
            int messagesTokens = computeContextTokensLocked(target);
            int contextLimit = resolveActiveContextLimitLocked();
            TrajectoryLedger.ContextBreakdownInput breakdownInput = buildContextBreakdownInputLocked(opts, target, messagesTokens);
            Map<String, Object> stats = target.trajectoryLedger.buildStatsSnapshot(0, contextLimit, breakdownInput);
            int contextTokens = stats.get("contextTokens") instanceof Number ? ((Number) stats.get("contextTokens")).intValue() : messagesTokens;

            Map<String, Object> map = new LinkedHashMap<String, Object>();
            String snapSessionId = target.sessionId();
            map.put("sessionId", snapSessionId == null ? "" : snapSessionId);
            map.put("workspace", workspacePath.toString());
            map.put("workspaceName", resolveDisplayWorkspaceName());
            if (additionalFolders != null && !additionalFolders.isEmpty()) {
                map.put("additionalFolders", WorkspaceFolderSupport.codingFoldersToMaps(additionalFolders));
            }
            if (isBuiltinDefaultWorkspace()) {
                map.put("kind", "default");
                map.put("sourceType", "default");
            }
            WorkspaceProvisioningService.SshConfig sshTarget = WorkspaceProvisioningService.loadWorkspaceSshTarget(workspacePath);
            if (sshTarget != null) {
                map.put("kind", WorkspaceProvisioningService.KIND_SSH);
                map.put("sourceType", WorkspaceProvisioningService.SOURCE_SSH);
                map.put("sourceUrl", "ssh://" + sshTarget.username + "@" + sshTarget.host + ":" + sshTarget.port + sshTarget.remotePath);
                map.put("ssh", sshTarget.toMap());
            }
            map.put("mode", activeMode);
            map.put("planMode", Boolean.valueOf(activePlanMode));
            map.put("approvalMode", configuredApprovalMode.getValue());
            map.put("teamCollaborationEnabled", Boolean.valueOf(teamTaskBoard.isEnabled()));
            map.put("a2uiEnabled", Boolean.valueOf(a2uiBridge.isEnabled()));
            map.put("outputStyle", activeOutputStyle);
            map.put("teamBoard", teamTaskBoard.buildSnapshot());
            map.put("reasoningEffort", activeReasoningEffort);
            boolean usingExternalAcp = AcpChatTurnCoordinator.populateRuntimeSnapshot(map, target, defaultChatRuntimeId, defaultChatRuntimeModel, harnessOrchestrator);
            map.put("busy", Boolean.valueOf(target.busy));
            map.put("configured", Boolean.valueOf(isOptionsConfigured(opts) || usingExternalAcp));
            map.put("provider", opts == null || opts.getProvider() == null ? "openai" : opts.getProvider().getPlatform());
            map.put("protocol", opts == null || opts.getProtocol() == null ? "chat" : opts.getProtocol().getValue());
            map.put("model", opts == null ? null : opts.getModel());
            map.put("baseUrl", opts == null ? null : opts.getBaseUrl());
            map.put("contextTokens", Integer.valueOf(contextTokens));
            map.put("contextLimit", Integer.valueOf(contextLimit));
            map.put("autoCompactEnabled", Boolean.valueOf(autoCompactEnabled));
            map.put("autoCompactThresholdPercent", Integer.valueOf(autoCompactThresholdPercent));
            if (activeMaxOutputTokens != null) {
                map.put("maxOutputTokens", activeMaxOutputTokens);
            }
            String modelId = opts == null ? null : trimToNull(opts.getModel());
            if (modelId != null) {
                Map<String, Object> cap = lookupModelCatalog(modelId);
                map.put("activeModelMeta", buildActiveModelMetaLocked(modelId, cap, contextLimit));
                if (cap != null) {
                    map.put("modelCapabilities", cap);
                }
            }
            map.put("modifiedFiles", snapshotModifiedFilesLocked(target));
            map.put("todos", snapshotTodosLocked(target));
            map.put("mcpServers", snapshotMcpServersLocked());
            map.put("pendingApprovals", snapshotPendingApprovals(target));
            map.put("pendingQuestions", snapshotPendingQuestions(target));
            map.put("undoAvailable", Boolean.valueOf(!target.undoStack.isEmpty()));
            String sidForSnap = snapSessionId;
            map.put("canRedo", Boolean.valueOf(sidForSnap != null && turnCheckpointService.canRedo(sidForSnap)));
            map.put("shellProfile", settingsStore.getString("shell", "profile", "auto"));
            map.put("availableShells", RuntimeSettingsStore.detectAvailableShells());
            if (sidForSnap != null) {
                SessionMetadataStore.SessionMeta activeMeta = sessionMetadataStore.get(sidForSnap);
                if (activeMeta != null) {
                    if (!isBlank(activeMeta.parentSessionId)) {
                        map.put("parentSessionId", activeMeta.parentSessionId);
                    }
                    if (!isBlank(activeMeta.forkedFromTurnId)) {
                        map.put("forkedFromTurnId", activeMeta.forkedFromTurnId);
                    }
                }
            }
            if (!target.busy) {
                Map<String, Object> interrupted = resolveInterruptedTurnLocked(target);
                if (interrupted != null) {
                    map.put("interruptedTurn", interrupted);
                }
            }
            map.put("plugins", buildPluginsSummary());
            map.put("stats", stats);
            map.put("activeGoal", harnessControlPlane.getActiveGoal());
            map.put("closeoutSettings", harnessControlPlane.getCloseoutSettings());
            map.put("agents", harnessOrchestrator.agentsSnapshot());
            map.put("jobs", backgroundJobManager.snapshot());
            map.put("deliverables", new ArrayList<Map<String, Object>>(target.deliverables));
            map.put("queuedPrompts", new ArrayList<Map<String, Object>>(target.queuedPrompts));
            map.put("webConfig", webToolsExecutor.describeConfig());
            return map;
        }
    }

    private Map<String, Object> buildActiveModelMetaLocked(String modelId, Map<String, Object> catalogEntry,
                                                           int resolvedContextLimit) {
        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        meta.put("id", modelId);
        meta.put("displayName", catalogEntry != null && catalogEntry.get("displayName") != null
                ? catalogEntry.get("displayName")
                : modelId);
        meta.put("contextWindow", Integer.valueOf(resolvedContextLimit));
        Integer maxOut = activeMaxOutputTokens;
        if (maxOut == null && catalogEntry != null) {
            int mo = asPositiveInt(catalogEntry.get("maxOutputTokens"));
            if (mo > 0) {
                maxOut = Integer.valueOf(mo);
            }
        }
        meta.put("maxOutputTokens", maxOut);
        boolean reasoning = catalogEntry != null && Boolean.TRUE.equals(catalogEntry.get("reasoning"));
        List<String> reasoningLevels = Collections.emptyList();
        if (catalogEntry != null && catalogEntry.get("reasoningLevels") instanceof List) {
            @SuppressWarnings("unchecked")
            List<String> rawLevels = (List<String>) catalogEntry.get("reasoningLevels");
            reasoningLevels = new ArrayList<String>(rawLevels);
        }
        String defaultReasoningLevel = catalogEntry != null && catalogEntry.get("defaultReasoningLevel") != null
                ? trimToNull(String.valueOf(catalogEntry.get("defaultReasoningLevel")))
                : null;
        Map<String, String> reasoningLevelDescriptions = Collections.emptyMap();
        if (catalogEntry != null && catalogEntry.get("reasoningLevelDescriptions") instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, String> rawDescs = (Map<String, String>) catalogEntry.get("reasoningLevelDescriptions");
            reasoningLevelDescriptions = new LinkedHashMap<String, String>(rawDescs);
        }
        List<String> inputModalities = Collections.singletonList("text");
        if (catalogEntry != null && catalogEntry.get("inputModalities") instanceof List) {
            @SuppressWarnings("unchecked")
            List<String> rawMods = (List<String>) catalogEntry.get("inputModalities");
            if (!rawMods.isEmpty()) {
                inputModalities = new ArrayList<String>(rawMods);
            }
        }
        boolean toolCall = catalogEntry == null || !catalogEntry.containsKey("toolCall")
                || Boolean.TRUE.equals(catalogEntry.get("toolCall"));
        String contextWindowSource = (manualContextWindowOverride != null && manualContextWindowOverride.intValue() > 0)
                ? "manual"
                : "auto";

        meta.put("reasoning", Boolean.valueOf(reasoning));
        meta.put("reasoningLevels", reasoningLevels);
        meta.put("defaultReasoningLevel", defaultReasoningLevel);
        meta.put("reasoningLevelDescriptions", reasoningLevelDescriptions);
        meta.put("inputModalities", inputModalities);
        if (catalogEntry != null && catalogEntry.get("modalities") instanceof Map) {
            meta.put("modalities", catalogEntry.get("modalities"));
        } else {
            Map<String, Object> mods = new LinkedHashMap<String, Object>();
            mods.put("input", inputModalities);
            mods.put("output", Collections.singletonList("text"));
            meta.put("modalities", mods);
        }
        if (catalogEntry != null && catalogEntry.get("cost") instanceof Map) {
            meta.put("cost", catalogEntry.get("cost"));
        }
        if (catalogEntry != null && catalogEntry.get("interleavedField") != null) {
            meta.put("interleavedField", catalogEntry.get("interleavedField"));
        }
        meta.put("toolCall", Boolean.valueOf(toolCall));
        meta.put("contextWindowSource", contextWindowSource);
        return meta;
    }

    private TrajectoryLedger.ContextBreakdownInput buildContextBreakdownInputLocked(CodeCommandOptions opts, TuiSessionSlot slot, int messagesTokens) {
        TrajectoryLedger.ContextBreakdownInput input = new TrajectoryLedger.ContextBreakdownInput();
        input.autoCompactEnabled = this.autoCompactEnabled;
        input.autoCompactThresholdPercent = this.autoCompactThresholdPercent;
        input.messagesTokens = Math.max(0, messagesTokens);
        input.fallbackSystemPromptTokens = estimateSystemPromptTokensLocked(opts, slot);

        // MCP breakdown (eager mounted vs gateway deferred)
        CliMcpRuntimeManager mcp = liveMcpRuntimeManager != null
                ? liveMcpRuntimeManager
                : (preparedAgent == null ? null : preparedAgent.getMcpRuntimeManager());
        boolean deferredMode = !"eager".equalsIgnoreCase(activeMcpToolMode);
        List<Map<String, Object>> mcpServerRows = new ArrayList<Map<String, Object>>();
        int mcpToolsTokens = 0;
        int mcpDeferredTokens = 0;
        int mcpToolCount = 0;
        if (mcp != null && mcp.getStatuses() != null) {
            for (CliMcpStatusSnapshot srv : mcp.getStatuses()) {
                if (srv == null || isBlank(srv.getServerName())) {
                    continue;
                }
                String name = srv.getServerName();
                boolean connected = CliMcpRuntimeManager.STATE_CONNECTED.equals(srv.getState());
                int tc = Math.max(0, srv.getToolCount());
                int srvTokens = 0;
                if (connected) {
                    List<Map<String, Object>> serverTools = mcp.listServerTools(name, null);
                    if (serverTools != null && !serverTools.isEmpty()) {
                        tc = Math.max(tc, serverTools.size());
                        srvTokens = estimateTextTokens(CliJson.toJson(serverTools));
                    } else if (tc > 0) {
                        srvTokens = tc * 220;
                    }
                    mcpToolCount += tc;
                    if (deferredMode) {
                        mcpDeferredTokens += srvTokens;
                    } else {
                        mcpToolsTokens += srvTokens;
                    }
                }
                if (srv.isWorkspaceEnabled() || connected) {
                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("name", name);
                    row.put("tokens", Integer.valueOf(srvTokens));
                    row.put("toolCount", Integer.valueOf(tc));
                    row.put("deferred", Boolean.valueOf(deferredMode));
                    mcpServerRows.add(row);
                }
            }
        }
        input.mcpToolsTokens = mcpToolsTokens;
        input.mcpDeferredTokens = mcpDeferredTokens;
        input.mcpToolCount = mcpToolCount;
        input.mcpServers = mcpServerRows;

        input.fallbackSystemToolsTokens = estimateSystemToolsTokensLocked(mcp, deferredMode, slot);
        input.skillsTokens = estimateSkillsMetadataTokens();

        refreshMemoryFilesCacheIfNeeded();
        input.memoryFilesTokens = cachedMemoryFilesTokens;
        input.memoryFiles = cachedMemoryFiles;
        return input;
    }

    private int estimateSystemPromptTokensLocked(CodeCommandOptions opts, TuiSessionSlot slot) {
        StringBuilder sb = new StringBuilder();
        ManagedCodingSession sess = slot == null ? null : slot.activeSession;
        io.github.lnyocly.ai4j.agent.AgentContext ctx = null;
        if (sess != null && sess.getSession() != null
                && sess.getSession().getDelegate() != null) {
            ctx = sess.getSession().getDelegate().getContext();
        } else if (preparedAgent != null && preparedAgent.getAgent() != null
                && preparedAgent.getAgent().getDelegate() != null) {
            ctx = preparedAgent.getAgent().getDelegate().getContext();
        }
        if (ctx != null) {
            if (!isBlank(ctx.getSystemPrompt())) {
                sb.append(ctx.getSystemPrompt()).append('\n');
            }
            if (!isBlank(ctx.getInstructions())) {
                sb.append(ctx.getInstructions()).append('\n');
            }
        } else if (opts != null) {
            if (!isBlank(opts.getSystemPrompt())) {
                sb.append(opts.getSystemPrompt()).append('\n');
            }
            if (!isBlank(opts.getInstructions())) {
                sb.append(opts.getInstructions()).append('\n');
            }
        }
        String modeAddon = RpcAgentFactory.ResilientReasoningModelClient.buildModeSystemPromptAddon(
                activeMode, activePlanMode, harnessControlPlane.isProgressiveHarnessExpanded());
        if (!isBlank(modeAddon)) {
            sb.append(modeAddon);
        }
        String styleAddon = RpcAgentFactory.ResilientReasoningModelClient.buildOutputStyleAddon(activeOutputStyle);
        if (!isBlank(styleAddon)) {
            sb.append('\n').append(styleAddon);
        }
        if (a2uiBridge.isEnabled()) {
            sb.append('\n').append(a2uiBridge.buildStaticExpressPrompt());
        }
        return estimateTextTokens(PromptContextBreakdownMath.stripEmbeddedBreakdownSections(sb.toString()));
    }

    private int estimateSystemToolsTokensLocked(CliMcpRuntimeManager mcp, boolean deferredMode, TuiSessionSlot slot) {
        AgentToolRegistry registry = null;
        ManagedCodingSession sess = slot == null ? null : slot.activeSession;
        if (sess != null && sess.getSession() != null
                && sess.getSession().getDelegate() != null
                && sess.getSession().getDelegate().getContext() != null) {
            registry = sess.getSession().getDelegate().getContext().getToolRegistry();
        } else if (preparedAgent != null && preparedAgent.getAgent() != null
                && preparedAgent.getAgent().getDelegate() != null
                && preparedAgent.getAgent().getDelegate().getContext() != null) {
            registry = preparedAgent.getAgent().getDelegate().getContext().getToolRegistry();
        }
        List<Object> tools = registry == null ? null : registry.getTools();
        if (tools == null || tools.isEmpty()) {
            tools = new TuiHostTools(workspacePath, pluginManager, null).createToolRegistry().getTools();
        }
        if (tools == null || tools.isEmpty()) {
            return 0;
        }
        if (deferredMode || mcp == null) {
            return estimateTextTokens(CliJson.toJson(tools));
        }
        List<Object> systemOnly = new ArrayList<Object>(tools.size());
        for (Object item : tools) {
            String toolName = null;
            if (item instanceof io.github.lnyocly.ai4j.platform.openai.tool.Tool) {
                io.github.lnyocly.ai4j.platform.openai.tool.Tool.Function fn =
                        ((io.github.lnyocly.ai4j.platform.openai.tool.Tool) item).getFunction();
                toolName = fn == null ? null : fn.getName();
            }
            if (!isBlank(toolName) && mcp.findServerNameByToolName(toolName) != null) {
                continue;
            }
            systemOnly.add(item);
        }
        return systemOnly.isEmpty() ? 0 : estimateTextTokens(CliJson.toJson(systemOnly));
    }

    private int estimateSkillsMetadataTokens() {
        List<Map<String, Object>> skills = discoverAvailableSkills();
        if (skills == null || skills.isEmpty()) {
            return 0;
        }
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> s : skills) {
            if (s == null) {
                continue;
            }
            Object n = s.get("name");
            if (n != null && !String.valueOf(n).trim().isEmpty()) {
                sb.append("+ ").append(String.valueOf(n).trim());
                Object d = s.get("description");
                if (d != null && !String.valueOf(d).trim().isEmpty()) {
                    sb.append(": ").append(String.valueOf(d).trim());
                }
                sb.append('\n');
            }
        }
        return estimateTextTokens(sb.toString());
    }

    private void refreshMemoryFilesCacheIfNeeded() {
        long now = System.currentTimeMillis();
        if (cachedMemoryFilesAtMs > 0L && (now - cachedMemoryFilesAtMs) < 10000L) {
            return;
        }
        List<Path> candidates = new ArrayList<Path>();
        candidates.add(workspacePath.resolve("AGENTS.md"));
        candidates.add(workspacePath.resolve("CLAUDE.md"));
        candidates.add(workspacePath.resolve(".ai4j").resolve("AGENTS.md"));
        candidates.add(workspacePath.resolve(".ai4j").resolve("memory.md"));
        candidates.add(workspacePath.resolve(".ai4j").resolve("MEMORY.md"));
        candidates.add(workspacePath.resolve(".ai4j").resolve("memory").resolve("MEMORY.md"));
        candidates.add(dualScopeMemoryService.getGlobalIndexFile());
        candidates.add(dualScopeMemoryService.getProjectIndexFile());
        collectMarkdownFiles(workspacePath.resolve("harness").resolve("context"), candidates);
        collectMarkdownFiles(workspacePath.resolve("harness").resolve("memory"), candidates);

        Set<String> seen = new HashSet<String>();
        List<Map<String, Object>> files = new ArrayList<Map<String, Object>>();
        int totalTokens = 0;
        for (Path p : candidates) {
            if (p == null || !Files.isRegularFile(p)) {
                continue;
            }
            Path norm = p.toAbsolutePath().normalize();
            String rel = norm.startsWith(workspacePath)
                    ? workspacePath.relativize(norm).toString().replace('\\', '/')
                    : norm.toString().replace('\\', '/');
            if (!seen.add(rel.toLowerCase(Locale.ROOT))) {
                continue;
            }
            int tokens = estimateFileTokens(norm);
            if (tokens > 0) {
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("name", rel);
                row.put("tokens", Integer.valueOf(tokens));
                files.add(row);
                totalTokens += tokens;
            }
        }
        cachedMemoryFiles = Collections.unmodifiableList(files);
        cachedMemoryFilesTokens = totalTokens;
        cachedMemoryFilesAtMs = now;
    }

    private static void collectMarkdownFiles(Path dir, List<Path> target) {
        if (dir == null || !Files.isDirectory(dir)) {
            return;
        }
        try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            List<Path> found = new ArrayList<Path>();
            for (Path child : stream) {
                if (Files.isRegularFile(child)) {
                    Path fn = child.getFileName();
                    if (fn != null && fn.toString().toLowerCase(Locale.ROOT).endsWith(".md")) {
                        found.add(child);
                    }
                }
            }
            Collections.sort(found);
            target.addAll(found);
        } catch (IOException ignored) {
        }
    }

    private static int estimateFileTokens(Path file) {
        try {
            long size = Files.size(file);
            if (size <= 0L) {
                return 0;
            }
            if (size > 256L * 1024L) {
                return (int) Math.max(1L, size / 4L);
            }
            String content = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            return estimateTextTokens(content);
        } catch (IOException ignored) {
            return 0;
        }
    }

    private static int estimateTextTokens(String text) {
        return TurnUsageTelemetrySupport.estimateTextTokens(text);
    }

    private static final Set<String> IGNORED_DIRS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            ".git", ".hg", ".svn", "node_modules", "target", "build", "dist", "out",
            ".idea", ".vscode", ".harness", ".worktrees", ".ai4j", "__pycache__", ".venv", "venv"
    )));

    private Map<String, Object> handleSearchFiles(ObjectNode params) throws IOException {
        return WorkspaceFolderSupport.searchFiles(workspacePath, additionalFolders, IGNORED_DIRS, params);
    }

    private Map<String, Object> handleListFileTree(ObjectNode params) throws IOException {
        String relDir = params == null ? "" : trimToNull(CliJson.getString(params, "dir"));
        WorkspaceProvisioningService.SshConfig ssh = WorkspaceProvisioningService.loadWorkspaceSshTarget(workspacePath);
        if (ssh != null) {
            try {
                return WorkspaceProvisioningService.listRemoteFileTree(ssh, relDir);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while listing remote SSH directory", ex);
            }
        }
        return WorkspaceFolderSupport.listFileTree(workspacePath, additionalFolders, IGNORED_DIRS, params);
    }

    private Map<String, Object> handleReadWorkspaceFile(ObjectNode params) throws IOException {
        String relPath = params == null ? null : trimToNull(CliJson.getString(params, "path"));
        if (isBlank(relPath)) {
            throw new IllegalArgumentException("path is required");
        }
        WorkspaceProvisioningService.SshConfig ssh = WorkspaceProvisioningService.loadWorkspaceSshTarget(workspacePath);
        if (ssh != null) {
            try {
                return WorkspaceProvisioningService.readRemoteFile(ssh, relPath, null, null);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while reading remote SSH file", ex);
            }
        }
        return WorkspaceFolderSupport.readWorkspaceFile(workspacePath, additionalFolders, params);
    }

    private Map<String, Object> handleReadWorkspaceFileDiff(ObjectNode params) throws IOException {
        String relPath = params == null ? null : trimToNull(CliJson.getString(params, "path"));
        if (relPath == null) {
            throw new IllegalArgumentException("path is required");
        }
        Path candidate = Paths.get(relPath);
        Path target = candidate.isAbsolute() ? candidate.normalize() : workspacePath.resolve(candidate).normalize();
        if (!target.startsWith(workspacePath)) {
            throw new IllegalArgumentException("Path is outside workspace: " + relPath);
        }
        String normalizedRel = workspacePath.relativize(target).toString().replace('\\', '/');
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("path", normalizedRel);

        String patch = runWorkspaceGitCommand("diff", "HEAD", "--", normalizedRel);
        if (patch != null && !patch.trim().isEmpty()) {
            out.put("hasDiff", Boolean.TRUE);
            out.put("patch", patch);
            out.put("source", "git");
            return out;
        }

        // Fallback: if the file is an untracked new file in a git repo, synthesize a unified new-file diff
        String statusLine = runWorkspaceGitCommand("status", "--porcelain", "--", normalizedRel);
        if (statusLine != null && statusLine.startsWith("??") && Files.isRegularFile(target)) {
            byte[] all = Files.readAllBytes(target);
            int maxBytes = 128 * 1024;
            String content = new String(all, 0, Math.min(all.length, maxBytes), StandardCharsets.UTF_8)
                    .replace("\r\n", "\n");
            String[] lines = content.split("\n", -1);
            StringBuilder sb = new StringBuilder();
            sb.append("diff --git a/").append(normalizedRel).append(" b/").append(normalizedRel).append('\n');
            sb.append("--- /dev/null\n");
            sb.append("+++ b/").append(normalizedRel).append('\n');
            sb.append("@@ -0,0 +1,").append(lines.length).append(" @@\n");
            for (String line : lines) {
                sb.append('+').append(line).append('\n');
            }
            out.put("hasDiff", Boolean.TRUE);
            out.put("patch", sb.toString());
            out.put("source", "untracked");
            return out;
        }

        out.put("hasDiff", Boolean.FALSE);
        out.put("patch", "");
        out.put("source", "none");
        return out;
    }

    private String runWorkspaceGitCommand(String... gitArgs) {
        List<String> cmd = new ArrayList<String>();
        cmd.add("git");
        cmd.add("-C");
        cmd.add(workspacePath.toString());
        for (String a : gitArgs) {
            cmd.add(a);
        }
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(false);
            process = pb.start();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            InputStream in = process.getInputStream();
            byte[] chunk = new byte[4096];
            int total = 0;
            int maxBytes = 256 * 1024;
            int read;
            while ((read = in.read(chunk)) != -1) {
                if (total < maxBytes) {
                    int toWrite = Math.min(read, maxBytes - total);
                    buf.write(chunk, 0, toWrite);
                    total += toWrite;
                }
            }
            boolean finished = process.waitFor(5, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return null;
            }
            if (process.exitValue() != 0) {
                return null;
            }
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException | InterruptedException | RuntimeException ignored) {
            if (process != null) {
                process.destroyForcibly();
            }
            return null;
        }
    }

    private Map<String, Object> handleGetSettings() {
        return settingsStore.getSnapshot(
                harnessControlPlane.getCloseoutSettings(),
                pluginManager.listActivePluginSettingsSections()
        );
    }

    private Map<String, Object> handleUpdateSettings(ObjectNode params) {
        if (params == null) {
            throw new IllegalArgumentException("settings payload is required");
        }
        String namespace = trimToNull(CliJson.getString(params, "namespace"));
        ObjectNode patchNode = CliJson.getObject(params, "patch");
        if (patchNode == null) {
            patchNode = params;
        }
        if ("harness".equals(namespace)) {
            harnessControlPlane.updateCloseoutSettings(patchNode);
        } else {
            String targetNs = namespace == null ? "general" : namespace;
            Map<String, Object> patch = CliJson.toPlainMap(patchNode);
            patch.remove("namespace");
            settingsStore.updateSection(targetNs, patch);
            applyRuntimeSettings();
            if ("ragModels".equals(targetNs)) { Consumer<Map<String, Object>> cb = this.ragModelsBroadcastListener; if (cb != null) cb.accept(settingsStore.getRagModelsSection()); }
            if ("agent".equals(targetNs) || "shell".equals(targetNs)) {
                synchronized (stateLock) {
                    if (!anySessionBusyLocked()) {
                        if ("shell".equals(targetNs)) {
                            resetPreparedRuntimeLocked();
                        }
                        refreshCurrentOptions();
                    }
                }
            }
        }
        Map<String, Object> snap = handleGetSettings();
        emitEvent("settings.updated", snap);
        emitEvent("session.status", buildSessionSnapshot());
        return snap;
    }

    private Map<String, Object> handleListSessions() throws IOException {
        CodingSessionManager manager = ensureSessionManager();
        List<CodingSessionDescriptor> descriptors = manager.list();
        String currentId;
        Map<String, String> liveStatusBySid = new LinkedHashMap<String, String>();
        Map<String, Boolean> liveRunningBySid = new LinkedHashMap<String, Boolean>();
        CodeCommandOptions optsForList;
        synchronized (stateLock) {
            currentId = activeSlot.sessionId();
            if (!isBlank(currentId)) {
                liveStatusBySid.put(currentId, activeSlot.liveStatus());
                liveRunningBySid.put(currentId, Boolean.valueOf(activeSlot.busy || activeSlot.compacting.get()));
            }
            for (Map.Entry<String, TuiSessionSlot> bg : backgroundSlots.entrySet()) {
                if (!isBlank(bg.getKey()) && bg.getValue() != null) {
                    liveStatusBySid.put(bg.getKey(), bg.getValue().liveStatus());
                    liveRunningBySid.put(bg.getKey(), Boolean.valueOf(bg.getValue().busy || bg.getValue().compacting.get()));
                }
            }
            optsForList = currentOptions;
        }
        List<Map<String, Object>> pinnedItems = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> normalItems = new ArrayList<Map<String, Object>>();
        Set<String> seenSids = new HashSet<String>();
        int hydratedCount = 0;
        for (CodingSessionDescriptor descriptor : descriptors) {
            String sid = descriptor.getSessionId();
            seenSids.add(sid);
            SessionMetadataStore.SessionMeta meta = sessionMetadataStore.get(sid);
            boolean metaTitleUsable = meta != null
                    && !isBlank(meta.title)
                    && (SessionMetadataStore.SOURCE_USER.equals(meta.titleSource)
                        || !SessionMetadataStore.isCorruptedArtifactTitle(meta.title));
            String title = metaTitleUsable
                    ? meta.title
                    : SessionMetadataStore.sanitizeFallbackSummary(descriptor.getSummary());
            if (title == null && descriptor.getMemoryItemCount() > 0 && hydratedCount < 15) {
                hydratedCount++;
                String extracted = extractFirstUserPrompt(manager, sid);
                String sanitized = SessionMetadataStore.sanitizeFallbackSummary(extracted);
                if (sanitized != null) {
                    title = sanitized;
                    if (!metaTitleUsable) {
                        sessionMetadataStore.setFallbackTitleIfEmpty(sid, extracted);
                    }
                }
            }
            String titleSource = meta != null && !isBlank(meta.titleSource)
                    ? meta.titleSource
                    : (title != null ? SessionMetadataStore.SOURCE_FALLBACK : null);
            boolean pinned = meta != null && meta.pinned;
            boolean archived = meta != null && meta.archived;
            boolean isCur = currentId != null && currentId.equals(sid);
            String liveStatus = liveStatusBySid.containsKey(sid) ? liveStatusBySid.get(sid) : "idle";
            boolean isRunning = Boolean.TRUE.equals(liveRunningBySid.get(sid));
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("sessionId", sid);
            row.put("summary", title == null ? "" : title);
            if (titleSource != null) {
                row.put("titleSource", titleSource);
            }
            row.put("status", liveStatus);
            row.put("running", Boolean.valueOf(isRunning));
            SessionMetadataStore.applySessionListMeta(row, meta, descriptor.getParentSessionId());
            row.put("provider", descriptor.getProvider());
            row.put("model", descriptor.getModel());
            row.put("createdAt", Long.valueOf(descriptor.getCreatedAtEpochMs()));
            row.put("updatedAt", Long.valueOf(descriptor.getUpdatedAtEpochMs()));
            row.put("isCurrent", Boolean.valueOf(isCur));
            if (pinned && !archived) {
                pinnedItems.add(row);
            } else {
                normalItems.add(row);
            }
        }
        for (Map.Entry<String, String> liveEntry : liveStatusBySid.entrySet()) {
            String liveSid = liveEntry.getKey();
            if (seenSids.contains(liveSid)) {
                continue;
            }
            SessionMetadataStore.SessionMeta meta = sessionMetadataStore.get(liveSid);
            String title = meta != null && !isBlank(meta.title) ? meta.title : "";
            String titleSource = meta != null && !isBlank(meta.titleSource) ? meta.titleSource : null;
            boolean pinned = meta != null && meta.pinned;
            boolean archived = meta != null && meta.archived;
            boolean isCur = currentId != null && currentId.equals(liveSid);
            long now = System.currentTimeMillis();
            Map<String, Object> liveRow = new LinkedHashMap<String, Object>();
            liveRow.put("sessionId", liveSid);
            liveRow.put("summary", title);
            if (titleSource != null) {
                liveRow.put("titleSource", titleSource);
            }
            liveRow.put("status", liveEntry.getValue());
            liveRow.put("running", Boolean.valueOf(Boolean.TRUE.equals(liveRunningBySid.get(liveSid))));
            SessionMetadataStore.applySessionListMeta(liveRow, meta, null);
            liveRow.put("provider", optsForList == null || optsForList.getProvider() == null ? null : optsForList.getProvider().getPlatform());
            liveRow.put("model", optsForList == null ? null : optsForList.getModel());
            liveRow.put("createdAt", Long.valueOf(now));
            liveRow.put("updatedAt", Long.valueOf(now));
            liveRow.put("isCurrent", Boolean.valueOf(isCur));
            if (pinned && !archived) {
                pinnedItems.add(0, liveRow);
            } else {
                normalItems.add(0, liveRow);
            }
        }
        List<Map<String, Object>> items = new ArrayList<Map<String, Object>>(pinnedItems.size() + normalItems.size());
        items.addAll(pinnedItems);
        items.addAll(normalItems);
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("sessions", items);
        return result;
    }

    private void emitSessionsUpdated() {
        if (closed.get()) {
            return;
        }
        try {
            emitEvent("sessions.updated", handleListSessions());
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private Map<String, Object> handleRenameSession(ObjectNode params) throws IOException {
        String sessionId = params == null ? null : trimToNull(CliJson.getString(params, "sessionId"));
        String title = params == null ? null : CliJson.getString(params, "title");
        sessionMetadataStore.rename(sessionId, title);
        Map<String, Object> list = handleListSessions();
        emitEvent("sessions.updated", list);
        return list;
    }

    private Map<String, Object> handlePinSession(ObjectNode params) throws IOException {
        String sessionId = params == null ? null : trimToNull(CliJson.getString(params, "sessionId"));
        boolean pinned = params != null && params.has("pinned") && params.get("pinned").asBoolean(false);
        sessionMetadataStore.setPinned(sessionId, pinned);
        Map<String, Object> list = handleListSessions();
        emitEvent("sessions.updated", list);
        return list;
    }

    private Map<String, Object> handleArchiveSession(ObjectNode params) throws IOException {
        String sessionId = params == null ? null : trimToNull(CliJson.getString(params, "sessionId"));
        boolean archived = params != null && params.has("archived") && params.get("archived").asBoolean(false);
        sessionMetadataStore.setArchived(sessionId, archived);
        Map<String, Object> list = handleListSessions();
        list.put("tasksPreserved", Boolean.TRUE);
        emitEvent("sessions.updated", list);
        return list;
    }

    private Map<String, Object> handleAutoTitleSession(ObjectNode params) throws IOException {
        String sessionId = params == null ? null : trimToNull(CliJson.getString(params, "sessionId"));
        String hint = params == null ? null : trimToNull(CliJson.getString(params, "prompt"));
        if (isBlank(sessionId)) {
            synchronized (stateLock) {
                sessionId = activeSlot.sessionId();
            }
        }
        if (isBlank(sessionId)) {
            throw new IllegalArgumentException("sessionId is required");
        }
        if (isBlank(hint)) {
            CodingSessionManager manager = ensureSessionManager();
            hint = extractFirstUserPrompt(manager, sessionId);
        }
        if (!isBlank(hint)) {
            scheduleLlmSessionTitle(sessionId, hint, true);
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("scheduled", Boolean.valueOf(!isBlank(hint)));
        out.put("sessionId", sessionId);
        return out;
    }

    private String extractFirstUserPrompt(CodingSessionManager manager, String sessionId) {
        if (isBlank(sessionId)) {
            return null;
        }
        try {
            Path sessionFile = workspacePath.resolve(".ai4j").resolve("sessions").resolve(sessionId + ".json");
            if (Files.isRegularFile(sessionFile)) {
                ObjectNode root = CliJson.parseObject(Files.readAllBytes(sessionFile));
                if (root != null) {
                    JsonNode items = root.path("state").path("memorySnapshot").path("items");
                    if (items.isArray()) {
                        for (JsonNode item : items) {
                            if (!"user".equals(item.path("role").asText(""))) {
                                continue;
                            }
                            JsonNode content = item.get("content");
                            StringBuilder sb = new StringBuilder();
                            if (content != null && content.isTextual()) {
                                sb.append(content.asText(""));
                            } else if (content != null && content.isArray()) {
                                for (JsonNode part : content) {
                                    String pType = part.path("type").asText("");
                                    if ("input_text".equals(pType) || "text".equals(pType) || pType.isEmpty()) {
                                        String txt = part.path("text").asText("");
                                        if (!txt.isEmpty()) {
                                            if (sb.length() > 0) sb.append('\n');
                                            sb.append(txt);
                                        }
                                    }
                                }
                            }
                            String raw = sb.toString();
                            if (SessionMetadataStore.sanitizeFallbackSummary(raw) != null) {
                                return raw;
                            }
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
        try {
            if (manager != null) {
                List<SessionEvent> evs = manager.listEvents(sessionId, Integer.valueOf(24), null);
                for (SessionEvent ev : evs) {
                    if (ev != null && ev.getType() == SessionEventType.USER_MESSAGE && !isBlank(ev.getSummary())) {
                        String sanitized = SessionMetadataStore.sanitizeFallbackSummary(ev.getSummary());
                        if (sanitized != null) {
                            return ev.getSummary();
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
        return null;
    }

    private void scheduleLlmSessionTitle(final String sessionId, final String userPrompt, final boolean force) {
        if (closed.get() || isBlank(sessionId) || isBlank(userPrompt)) {
            return;
        }
        final String cleanPrompt = SessionMetadataStore.sanitizeFallbackSummary(userPrompt);
        if (!force) {
            if (!sessionMetadataStore.needsAutoTitle(sessionId)) {
                return;
            }
            if (cleanPrompt != null) {
                sessionMetadataStore.setFallbackTitleIfEmpty(sessionId, userPrompt);
                emitSessionsUpdated();
            }
        }
        String sanitizedForPrompt = userPrompt
                .replaceAll("(?is)<(?:goal_activated|goal_round|plan_mode|attachments|system|context)[^>]*>[\\s\\S]*?</(?:goal_activated|goal_round|plan_mode|attachments|system|context)>", " ")
                .trim();
        if (sanitizedForPrompt.isEmpty()) {
            sanitizedForPrompt = userPrompt.trim();
        }
        final String snippet = sanitizedForPrompt.length() > 400
                ? sanitizedForPrompt.substring(0, 400)
                : sanitizedForPrompt;
        titleExecutor.submit(new Runnable() {
            @Override
            public void run() {
                if (closed.get()) {
                    return;
                }
                if (!force && !sessionMetadataStore.needsAutoTitle(sessionId)) {
                    return;
                }
                try {
                    AgentModelClient client = resolveLiveModelClient();
                    if (client == null) {
                        return;
                    }
                    CodeCommandOptions opts;
                    synchronized (stateLock) {
                        opts = currentOptions;
                    }
                    String modelName = opts == null ? null : opts.getModel();
                    if (isBlank(modelName)) {
                        return;
                    }
                    Map<String, Object> userMsg = new LinkedHashMap<String, Object>();
                    userMsg.put("type", "message");
                    userMsg.put("role", "user");
                    userMsg.put("content", snippet);
                    AgentPrompt prompt = AgentPrompt.builder()
                            .model(modelName)
                            .systemPrompt("Write a short, natural chat title summarizing the user message in the same language. Reply ONLY with <title>...</title>.")
                            .items(Collections.<Object>singletonList(userMsg))
                            .tools(Collections.emptyList())
                            .temperature(Double.valueOf(0.2d))
                            .stream(false)
                            .build();
                    AgentModelResult res = client.create(prompt);
                    String rawTitle = res == null ? null : res.getOutputText();
                    if (!isBlank(rawTitle) && sessionMetadataStore.setAutoTitle(sessionId, rawTitle, force)) {
                        emitSessionsUpdated();
                    }
                } catch (Exception ignored) {
                    // Best-effort background titling never disrupts the main turn
                }
            }
        });
    }

    /**
     * Stateless ephemeral Side Question ("旁白提问"): answers a quick side question using the live
     * model client and optional read-only main-conversation context + quoted snippet without ever
     * mutating activeSession memory, turns, or disrupting the main KV cache.
     */
    private Map<String, Object> handleSideQuestion(ObjectNode params) throws Exception {
        return executeSideQuestion(params, null);
    }

    /**
     * Streaming variant of Side Question used by {@code POST /session/sideQuestion/stream}.
     */
    Map<String, Object> streamSideQuestion(ObjectNode params, final Consumer<String> onDelta) throws Exception {
        return executeSideQuestion(params, onDelta);
    }

    private Map<String, Object> executeSideQuestion(ObjectNode params, final Consumer<String> onDelta) throws Exception {
        String question = params == null ? null : trimToNull(CliJson.getString(params, "question"));
        if (isBlank(question)) {
            throw new IllegalArgumentException("question is required");
        }
        String quote = params == null ? null : trimToNull(CliJson.getString(params, "quote"));
        String contextExcerpt = params == null ? null : trimToNull(CliJson.getString(params, "contextExcerpt"));

        AgentModelClient client = resolveLiveModelClient();
        CodeCommandOptions opts;
        synchronized (stateLock) {
            opts = currentOptions;
        }
        if (client == null || opts == null || isBlank(opts.getModel())) {
            throw new IllegalStateException("请先配置可用的模型供应商后再使用旁白提问");
        }
        String modelName = opts.getModel();

        StringBuilder sysPrompt = new StringBuilder();
        sysPrompt.append("You are an ephemeral Side Question assistant inside AI4J Desktop.\n");
        sysPrompt.append("Answer the user's side question concisely, accurately, and directly in the same language as the user's question.\n");
        sysPrompt.append("This side thread is strictly read-only and stateless with respect to the main conversation: do not claim to edit files or run tools.\n");
        Path wsName = workspacePath.getFileName();
        sysPrompt.append("Workspace: ").append(wsName != null ? wsName.toString() : workspacePath.toString()).append('\n');
        if (!isBlank(contextExcerpt)) {
            String trimmedCtx = contextExcerpt.length() > 4000
                    ? contextExcerpt.substring(contextExcerpt.length() - 4000)
                    : contextExcerpt;
            sysPrompt.append("\nRead-only excerpt from the main conversation (for background reference only):\n");
            sysPrompt.append(trimmedCtx);
        }

        List<Object> items = new ArrayList<Object>();
        if (params != null && params.has("history") && params.get("history").isArray()) {
            ArrayNode history = (ArrayNode) params.get("history");
            int start = Math.max(0, history.size() - 10);
            for (int i = start; i < history.size(); i++) {
                JsonNode node = history.get(i);
                if (node == null || !node.isObject()) {
                    continue;
                }
                ObjectNode obj = (ObjectNode) node;
                String role = trimToNull(CliJson.getString(obj, "role"));
                String text = trimToNull(CliJson.getString(obj, "text"));
                if (isBlank(text)) {
                    continue;
                }
                String normalizedRole = "assistant".equalsIgnoreCase(role) ? "assistant" : "user";
                Map<String, Object> msg = new LinkedHashMap<String, Object>();
                msg.put("type", "message");
                msg.put("role", normalizedRole);
                msg.put("content", text.length() > 3000 ? text.substring(0, 3000) : text);
                items.add(msg);
            }
        }

        StringBuilder userContent = new StringBuilder();
        if (!isBlank(quote)) {
            String trimmedQuote = quote.length() > 2500 ? quote.substring(0, 2500) + "..." : quote;
            userContent.append("Quoted excerpt from main conversation:\n");
            String[] qLines = trimmedQuote.split("\\r?\\n");
            for (String line : qLines) {
                userContent.append("> ").append(line).append('\n');
            }
            userContent.append('\n');
        }
        userContent.append(question);

        Map<String, Object> currentMsg = new LinkedHashMap<String, Object>();
        currentMsg.put("type", "message");
        currentMsg.put("role", "user");
        currentMsg.put("content", userContent.toString());
        items.add(currentMsg);

        long startedAt = System.currentTimeMillis();
        boolean streaming = onDelta != null;
        AgentPrompt prompt = AgentPrompt.builder()
                .model(modelName)
                .systemPrompt(sysPrompt.toString())
                .items(items)
                .tools(Collections.emptyList())
                .temperature(Double.valueOf(0.3d))
                .stream(streaming)
                .build();

        final StringBuilder streamedText = new StringBuilder();
        AgentModelResult res;
        if (streaming) {
            res = client.createStream(prompt, new io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener() {
                @Override
                public void onDeltaText(String delta) {
                    if (delta != null && !delta.isEmpty()) {
                        streamedText.append(delta);
                        onDelta.accept(delta);
                    }
                }
            });
        } else {
            res = client.create(prompt);
        }
        long durationMs = Math.max(1L, System.currentTimeMillis() - startedAt);
        String answer = res == null ? null : trimToNull(res.getOutputText());
        if (isBlank(answer) && streamedText.length() > 0) {
            answer = streamedText.toString().trim();
        }
        if (streaming && streamedText.length() == 0 && !isBlank(answer)) {
            onDelta.accept(answer);
        }
        if (isBlank(answer)) {
            answer = "（模型未返回文本内容）";
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("answer", answer);
        out.put("model", modelName);
        out.put("durationMs", Long.valueOf(durationMs));
        if (res != null && res.getInputTokens() != null) {
            out.put("inputTokens", res.getInputTokens());
        }
        if (res != null && res.getOutputTokens() != null) {
            out.put("outputTokens", res.getOutputTokens());
        }
        return out;
    }

    private Map<String, Object> handleResumeSession(ObjectNode params) throws Exception {
        String sessionId = params == null ? null : trimToNull(CliJson.getString(params, "sessionId"));
        if (isBlank(sessionId)) {
            throw new IllegalArgumentException("sessionId is required");
        }
        TuiSessionSlot alreadyLive = null;
        CodingSessionManager mgrForLive = null;
        synchronized (stateLock) {
            if (!isOptionsConfigured(currentOptions)) {
                throw new IllegalStateException("Configure a model provider before resuming a session");
            }
            if (sessionId.equals(activeSlot.sessionId())) {
                alreadyLive = activeSlot;
                mgrForLive = sessionManager;
            } else {
                TuiSessionSlot bg = backgroundSlots.remove(sessionId);
                if (bg != null) {
                    parkOrCloseActiveSlotLocked();
                    activeSlot = bg;
                    alreadyLive = bg;
                    mgrForLive = sessionManager;
                }
            }
        }
        if (alreadyLive != null) {
            List<SessionEvent> persisted = mgrForLive == null ? Collections.<SessionEvent>emptyList() : mgrForLive.listEvents(sessionId, Integer.valueOf(200), null);
            if (a2uiBridge.getDispatcher().snapshotSurfaces().isEmpty()) { a2uiBridge.restorePersistedSurfaces(A2uiTrajectorySupport.restoreSurfacesFromEvents(persisted)); }
            List<Map<String, Object>> turns = alreadyLive.mergeLiveTurnInto(A2uiTrajectorySupport.decorateReplayedTurns(replayEventsToTurns(persisted), persisted));
            Map<String, Object> snapshot = buildSessionSnapshotForSlot(alreadyLive);
            emitEvent("session.status", snapshot);
            emitSessionsUpdated();
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("session", snapshot);
            result.put("turns", turns);
            return result;
        }
        CodingCliAgentFactory.PreparedCodingAgent readyAgent = ensurePreparedAgent();
        List<SessionEvent> events;
        TuiSessionSlot nextSlot;
        synchronized (stateLock) {
            if (sessionManager == null) { sessionManager = createSessionManager(currentOptions); }
            TuiSessionSlot racedBg = backgroundSlots.remove(sessionId);
            if (racedBg != null) {
                parkOrCloseActiveSlotLocked();
                activeSlot = racedBg;
                nextSlot = racedBg;
                events = sessionManager.listEvents(sessionId, Integer.valueOf(200), null);
            } else {
                ManagedCodingSession resumed = sessionManager.resume(readyAgent.getAgent(), readyAgent.getProtocol(), currentOptions, sessionId);
                parkOrCloseActiveSlotLocked();
                nextSlot = new TuiSessionSlot();
                nextSlot.activeSession = resumed;
                activeSlot = nextSlot;
                syncCompactionOptionsToSlotLocked(nextSlot);
                events = sessionManager.listEvents(sessionId, Integer.valueOf(200), null);
                nextSlot.trajectoryLedger.replaySessionEvents(events);
                a2uiBridge.restorePersistedSurfaces(A2uiTrajectorySupport.restoreSurfacesFromEvents(events));
                SessionDeliverableSupport.restoreFromSessionEvents(nextSlot.deliverables, events, sessionId);
                SessionTodoSupport.restoreAndTrackOnResume(nextSlot.activeTodos, nextSlot.todoTracker, sessionManager, sessionId);
                computeContextTokensLocked(nextSlot);
            }
        }
        Map<String, Object> snapshot = buildSessionSnapshotForSlot(nextSlot);
        emitEvent("session.status", snapshot);
        emitSessionsUpdated();
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("session", snapshot);
        result.put("turns", nextSlot.mergeLiveTurnInto(A2uiTrajectorySupport.decorateReplayedTurns(replayEventsToTurns(events), events)));
        return result;
    }

    private Map<String, Object> handleDeleteSession(ObjectNode params) throws IOException {
        String sessionId = params == null ? null : trimToNull(CliJson.getString(params, "sessionId"));
        if (isBlank(sessionId)) {
            throw new IllegalArgumentException("sessionId is required");
        }
        CodingSessionManager manager;
        synchronized (stateLock) {
            TuiSessionSlot targetSlot = findLiveSlotLocked(sessionId);
            if (targetSlot != null) {
                if (targetSlot.busy || targetSlot.compacting.get()) {
                    throw new IllegalStateException("Cannot delete active running session");
                }
                backgroundSlots.remove(sessionId, targetSlot);
                closeSessionLocked(targetSlot);
                targetSlot.clearStateForReset();
            }
            manager = ensureSessionManager();
        }
        manager.delete(sessionId);
        sessionMetadataStore.remove(sessionId);
        knowledgeBaseService.resetSessionObservations(sessionId);
        knowledgeSessionBinder.removeSessionMount(sessionId);
        emitEvent("session.status", buildSessionSnapshot());
        emitSessionsUpdated();
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("deleted", Boolean.TRUE);
        result.put("sessionId", sessionId);
        result.put("tasksPreserved", Boolean.TRUE);
        return result;
    }

    private Map<String, Object> handleCompactSession(ObjectNode params) throws IOException {
        String customInstructions = params == null
                ? null
                : firstNonBlank(
                        trimToNull(CliJson.getString(params, "instructions")),
                        trimToNull(CliJson.getString(params, "focus"))
                );
        TuiSessionSlot slot;
        ManagedCodingSession sessionToCompact;
        CodingSessionManager managerSnapshot;
        CodeCommandOptions optionsSnapshot;
        synchronized (stateLock) {
            slot = activeSlot;
            if (slot.busy || slot.compacting.get()) {
                throw new IllegalStateException("Cannot compact session while a turn or compaction is running");
            }
            if (slot.activeSession == null || slot.activeSession.getSession() == null) {
                throw new IllegalStateException("No active conversation to compact yet");
            }
            syncCompactionOptionsToSlotLocked(slot);
            sessionToCompact = slot.activeSession;
            managerSnapshot = sessionManager;
            optionsSnapshot = currentOptions;
            slot.busy = true;
            slot.compacting.set(true);
        }

        Map<String, Object> startingData = new LinkedHashMap<String, Object>();
        startingData.put("compacting", Boolean.TRUE);
        startingData.put("sessionId", sessionToCompact.getSessionId());
        if (!isBlank(customInstructions)) {
            startingData.put("instructions", customInstructions);
        }
        emitSlotEvent(slot, "session.compacting", startingData);

        CodingSessionCompactResult compactResult;
        try {
            suppressReasoningForCompaction.set(true);
            try {
                compactResult = sessionToCompact.getSession().compact(customInstructions);
            } finally {
                suppressReasoningForCompaction.set(false);
            }
            synchronized (stateLock) {
                if (managerSnapshot != null && optionsSnapshot != null && optionsSnapshot.isAutoSaveSession()) {
                    managerSnapshot.save(sessionToCompact);
                }
                computeContextTokensLocked(slot);
            }
        } catch (RuntimeException ex) {
            Map<String, Object> failedData = new LinkedHashMap<String, Object>();
            failedData.put("compacting", Boolean.FALSE);
            failedData.put("failed", Boolean.TRUE);
            failedData.put("error", safeMessage(ex));
            emitSlotEvent(slot, "session.compacting", failedData);
            throw ex;
        } catch (IOException ex) {
            Map<String, Object> failedData = new LinkedHashMap<String, Object>();
            failedData.put("compacting", Boolean.FALSE);
            failedData.put("failed", Boolean.TRUE);
            failedData.put("error", safeMessage(ex));
            emitSlotEvent(slot, "session.compacting", failedData);
            throw ex;
        } finally {
            slot.compacting.set(false);
            synchronized (stateLock) {
                slot.busy = false;
            }
            emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
            emitSessionsUpdated();
        }

        int beforeTokens = compactResult == null ? 0 : compactResult.getEstimatedTokensBefore();
        int afterTokens = compactResult == null ? 0 : compactResult.getEstimatedTokensAfter();
        int beforeItemCount = compactResult == null ? 0 : compactResult.getBeforeItemCount();
        int afterItemCount = compactResult == null ? 0 : compactResult.getAfterItemCount();
        String strategy = compactResult == null ? null : compactResult.getStrategy();
        boolean fallbackSummary = compactResult != null && compactResult.isFallbackSummary();
        boolean automatic = compactResult != null && compactResult.isAutomatic();
        boolean forkedPrefix = compactResult != null && compactResult.isForkedPrefix();
        String compactSummary = compactResult == null ? null : compactResult.getSummary();
        String compactionId = UUID.randomUUID().toString();

        if (managerSnapshot != null) {
            Map<String, Object> compactPayload = new LinkedHashMap<String, Object>();
            compactPayload.put("compactionId", compactionId);
            compactPayload.put("automatic", Boolean.valueOf(automatic));
            compactPayload.put("strategy", strategy);
            compactPayload.put("beforeItemCount", Integer.valueOf(beforeItemCount));
            compactPayload.put("afterItemCount", Integer.valueOf(afterItemCount));
            compactPayload.put("beforeTokens", Integer.valueOf(beforeTokens));
            compactPayload.put("afterTokens", Integer.valueOf(afterTokens));
            compactPayload.put("estimatedTokensBefore", Integer.valueOf(beforeTokens));
            compactPayload.put("estimatedTokensAfter", Integer.valueOf(afterTokens));
            compactPayload.put("fallbackSummary", Boolean.valueOf(fallbackSummary));
            compactPayload.put("forkedPrefix", Boolean.valueOf(forkedPrefix));
            compactPayload.put("summary", compactSummary);
            if (!isBlank(customInstructions)) {
                compactPayload.put("instructions", customInstructions);
            }
            if (compactResult != null && compactResult.getCheckpoint() != null) {
                compactPayload.put("checkpointGoal", compactResult.getCheckpoint().getGoal());
            }
            try {
                managerSnapshot.appendEvent(sessionToCompact.getSessionId(), SessionEvent.builder()
                        .eventId(UUID.randomUUID().toString())
                        .runId(sessionToCompact.getRunId())
                        .sessionId(sessionToCompact.getSessionId())
                        .type(SessionEventType.COMPACT)
                        .traceId(sessionToCompact.getRunId())
                        .summary((automatic ? "auto" : "manual") + " compact " + beforeTokens + "->" + afterTokens + " tokens")
                        .payload(compactPayload)
                        .build());
            } catch (IOException ignored) {
            }
        }

        List<Map<String, Object>> checkpointEntries = slot.trajectoryLedger.recordCompactCheckpoint(
                compactionId,
                beforeTokens,
                afterTokens,
                beforeItemCount,
                afterItemCount,
                strategy,
                fallbackSummary,
                automatic,
                forkedPrefix,
                compactSummary
        );
        for (Map<String, Object> cpEntry : checkpointEntries) {
            emitSlotEvent(slot, "trajectory.entry", cpEntry);
        }
        synchronized (stateLock) { slot.todoTracker.markCarryoverIfNonEmpty(slot.activeTodos); }
        knowledgeBaseService.resetSessionObservations(sessionToCompact.getSessionId()); knowledgeSessionBinder.pruneStaleDatasetMounts();
        Map<String, Object> snapshot = buildSessionSnapshotForSlot(slot);

        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("compactionId", compactionId);
        result.put("beforeTokens", Integer.valueOf(beforeTokens));
        result.put("afterTokens", Integer.valueOf(afterTokens));
        result.put("beforeItemCount", Integer.valueOf(beforeItemCount));
        result.put("afterItemCount", Integer.valueOf(afterItemCount));
        result.put("strategy", strategy);
        result.put("fallbackSummary", Boolean.valueOf(fallbackSummary));
        result.put("automatic", Boolean.valueOf(automatic));
        result.put("forkedPrefix", Boolean.valueOf(forkedPrefix));
        result.put("summary", compactSummary);
        result.put("session", snapshot);

        emitSlotEvent(slot, "session.compacted", result);
        emitSlotEvent(slot, "session.status", snapshot);
        return result;
    }

    private void surfaceAutoCompactFromEvent(SessionEvent event) {
        if (event == null || event.getType() != SessionEventType.COMPACT) {
            return;
        }
        Map<String, Object> payload = event.getPayload();
        String compactionId = payload != null && payload.get("compactionId") != null
                ? String.valueOf(payload.get("compactionId"))
                : firstNonBlank(event.getEventId(), UUID.randomUUID().toString());
        int beforeTokens = intFromMap(payload, "beforeTokens", intFromMap(payload, "estimatedTokensBefore", 0));
        int afterTokens = intFromMap(payload, "afterTokens", intFromMap(payload, "estimatedTokensAfter", 0));
        int beforeItemCount = intFromMap(payload, "beforeItemCount", 0);
        int afterItemCount = intFromMap(payload, "afterItemCount", 0);
        String strategy = payload != null && payload.get("strategy") != null ? String.valueOf(payload.get("strategy")) : null;
        boolean fallbackSummary = payload != null && Boolean.TRUE.equals(payload.get("fallbackSummary"));
        boolean automatic = payload == null || payload.get("automatic") == null || Boolean.TRUE.equals(payload.get("automatic"));
        boolean forkedPrefix = payload != null && Boolean.TRUE.equals(payload.get("forkedPrefix"));
        String summary = payload != null && payload.get("summary") != null
                ? String.valueOf(payload.get("summary"))
                : event.getSummary();
        emitCompactedCheckpointAndEvents(
                compactionId,
                beforeTokens,
                afterTokens,
                beforeItemCount,
                afterItemCount,
                strategy,
                fallbackSummary,
                automatic,
                forkedPrefix,
                summary
        );
    }

    private void surfaceAutoCompactResult(CodingSessionCompactResult compactResult) {
        if (compactResult == null) {
            return;
        }
        emitCompactedCheckpointAndEvents(
                UUID.randomUUID().toString(),
                compactResult.getEstimatedTokensBefore(),
                compactResult.getEstimatedTokensAfter(),
                compactResult.getBeforeItemCount(),
                compactResult.getAfterItemCount(),
                compactResult.getStrategy(),
                compactResult.isFallbackSummary(),
                true,
                compactResult.isForkedPrefix(),
                compactResult.getSummary()
        );
    }

    private void emitCompactedCheckpointAndEvents(String compactionId,
                                                  int beforeTokens,
                                                  int afterTokens,
                                                  int beforeItemCount,
                                                  int afterItemCount,
                                                  String strategy,
                                                  boolean fallbackSummary,
                                                  boolean automatic,
                                                  boolean forkedPrefix,
                                                  String summary) {
        TuiSessionSlot slot = currentSlot();
        synchronized (stateLock) {
            computeContextTokensLocked(slot);
            slot.todoTracker.markCarryoverIfNonEmpty(slot.activeTodos);
        }
        knowledgeBaseService.resetSessionObservations(slot.sessionId()); knowledgeSessionBinder.pruneStaleDatasetMounts();
        List<Map<String, Object>> checkpointEntries = slot.trajectoryLedger.recordCompactCheckpoint(
                compactionId,
                beforeTokens,
                afterTokens,
                beforeItemCount,
                afterItemCount,
                strategy,
                fallbackSummary,
                automatic,
                forkedPrefix,
                summary
        );
        for (Map<String, Object> cpEntry : checkpointEntries) {
            emitSlotEvent(slot, "trajectory.entry", cpEntry);
        }
        Map<String, Object> snapshot = buildSessionSnapshotForSlot(slot);
        Map<String, Object> compactEvent = new LinkedHashMap<String, Object>();
        compactEvent.put("compactionId", compactionId);
        compactEvent.put("beforeTokens", Integer.valueOf(beforeTokens));
        compactEvent.put("afterTokens", Integer.valueOf(afterTokens));
        compactEvent.put("beforeItemCount", Integer.valueOf(beforeItemCount));
        compactEvent.put("afterItemCount", Integer.valueOf(afterItemCount));
        compactEvent.put("strategy", strategy);
        compactEvent.put("fallbackSummary", Boolean.valueOf(fallbackSummary));
        compactEvent.put("automatic", Boolean.valueOf(automatic));
        compactEvent.put("forkedPrefix", Boolean.valueOf(forkedPrefix));
        compactEvent.put("summary", summary);
        compactEvent.put("session", snapshot);
        emitSlotEvent(slot, "session.compacted", compactEvent);
        emitSlotEvent(slot, "session.status", snapshot);
    }

    private static int intFromMap(Map<String, Object> map, String key, int fallback) {
        if (map == null || key == null) {
            return fallback;
        }
        Object v = map.get(key);
        if (v instanceof Number) {
            return ((Number) v).intValue();
        }
        if (v != null) {
            try {
                return Integer.parseInt(String.valueOf(v).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private List<Map<String, Object>> replayEventsToTurns(List<SessionEvent> events) {
        if (events == null || events.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> turns = new ArrayList<Map<String, Object>>();
        Map<String, Map<String, Object>> assistantByTurn = new LinkedHashMap<String, Map<String, Object>>();
        int seq = 0;
        for (SessionEvent ev : events) {
            if (ev == null || ev.getType() == null) {
                continue;
            }
            seq++;
            String turnId = firstNonBlank(ev.getTurnId(), "hist-" + seq);
            String ts = formatEpochHHMM(ev.getTimestamp());
            Map<String, Object> payload = ev.getPayload();
            if (ev.getType() == SessionEventType.USER_MESSAGE) {
                String text = payload != null && payload.get("input") != null
                        ? String.valueOf(payload.get("input"))
                        : firstNonBlank(ev.getSummary(), "");
                Map<String, Object> userTurn = new LinkedHashMap<String, Object>();
                userTurn.put("id", "u-" + turnId + "-" + seq);
                userTurn.put("role", "user");
                userTurn.put("timestamp", ts);
                userTurn.put("text", text);
                turns.add(userTurn);
            } else if (ev.getType() == SessionEventType.ASSISTANT_MESSAGE) {
                Map<String, Object> assistant = getOrCreateHistoryAssistant(turns, assistantByTurn, turnId, ts);
                String payloadKind = payload != null && payload.get("kind") != null
                        ? String.valueOf(payload.get("kind")).trim()
                        : null;
                String text = payload != null && payload.get("output") != null
                        ? String.valueOf(payload.get("output"))
                        : firstNonBlank(ev.getSummary(), "");
                String payloadThinking = payload != null && payload.get("thinking") != null
                        ? String.valueOf(payload.get("thinking"))
                        : (payload != null && payload.get("reasoning") != null ? String.valueOf(payload.get("reasoning")) : null);
                if ("reasoning".equalsIgnoreCase(payloadKind) || "thinking".equalsIgnoreCase(payloadKind)) {
                    String thinkingText = !isBlank(payloadThinking) ? payloadThinking : text;
                    if (!isBlank(thinkingText)) {
                        String prevThink = assistant.get("thinking") == null ? "" : String.valueOf(assistant.get("thinking"));
                        assistant.put("thinking", prevThink.isEmpty() ? thinkingText : prevThink + "\n" + thinkingText);
                    }
                } else {
                    if (!isBlank(payloadThinking)) {
                        String prevThink = assistant.get("thinking") == null ? "" : String.valueOf(assistant.get("thinking"));
                        assistant.put("thinking", prevThink.isEmpty() ? payloadThinking : prevThink + "\n" + payloadThinking);
                    }
                    if (!isBlank(text)) {
                        String prev = String.valueOf(assistant.get("text"));
                        assistant.put("text", prev.isEmpty() ? text : prev + "\n" + text);
                    }
                }
            } else if (ev.getType() == SessionEventType.TOOL_CALL) {
                Map<String, Object> assistant = getOrCreateHistoryAssistant(turns, assistantByTurn, turnId, ts);
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> tools = (List<Map<String, Object>>) assistant.get("tools");
                String toolName = payload != null && payload.get("tool") != null ? String.valueOf(payload.get("tool")) : "tool";
                String args = payload != null && payload.get("arguments") != null ? String.valueOf(payload.get("arguments")) : "";
                String callId = payload != null && payload.get("callId") != null ? String.valueOf(payload.get("callId")) : ("call-" + seq);
                Map<String, Object> toolItem = new LinkedHashMap<String, Object>();
                toolItem.put("id", callId);
                toolItem.put("verb", formatToolVerb(toolName));
                toolItem.put("target", extractToolTarget(toolName, args));
                toolItem.put("status", "success");
                toolItem.put("summary", firstNonBlank(ev.getSummary(), "Completed"));
                toolItem.put("durationMs", Integer.valueOf(0));
                toolItem.put("arguments", clipText(args, 2000));
                tools.add(toolItem);
            } else if (ev.getType() == SessionEventType.TOOL_RESULT) {
                Map<String, Object> assistant = getOrCreateHistoryAssistant(turns, assistantByTurn, turnId, ts);
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> tools = (List<Map<String, Object>>) assistant.get("tools");
                String callId = payload != null && payload.get("callId") != null ? String.valueOf(payload.get("callId")) : null;
                String output = payload != null && payload.get("output") != null ? String.valueOf(payload.get("output")) : ev.getSummary();
                boolean failed = payload != null && Boolean.TRUE.equals(payload.get("failed"));
                for (Map<String, Object> toolItem : tools) {
                    if (callId != null && callId.equals(toolItem.get("id"))) {
                        toolItem.put("status", failed ? "error" : "success");
                        toolItem.put("summary", firstNonBlank(ev.getSummary(), failed ? "Failed" : "Done"));
                        if (!isBlank(output)) {
                            toolItem.put("rawOutput", clipText(output, 4000));
                        }
                        break;
                    }
                }
            } else if (ev.getType() == SessionEventType.ERROR) {
                Map<String, Object> assistant = getOrCreateHistoryAssistant(turns, assistantByTurn, turnId, ts);
                assistant.put("error", firstNonBlank(ev.getSummary(), "Error"));
            }
        }
        return turns;
    }

    private Map<String, Object> getOrCreateHistoryAssistant(List<Map<String, Object>> turns,
                                                            Map<String, Map<String, Object>> assistantByTurn,
                                                            String turnId,
                                                            String timestamp) {
        Map<String, Object> existing = assistantByTurn.get(turnId);
        if (existing != null) {
            return existing;
        }
        Map<String, Object> assistant = new LinkedHashMap<String, Object>();
        assistant.put("id", "a-" + turnId);
        assistant.put("role", "assistant");
        assistant.put("timestamp", timestamp);
        assistant.put("text", "");
        assistant.put("tools", new ArrayList<Map<String, Object>>());
        assistant.put("streaming", Boolean.FALSE);
        assistantByTurn.put(turnId, assistant);
        turns.add(assistant);
        return assistant;
    }

    private static String formatEpochHHMM(long epochMs) {
        long ms = epochMs > 0L ? epochMs : System.currentTimeMillis();
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(ms);
        return String.format(Locale.ROOT, "%02d:%02d",
                Integer.valueOf(cal.get(java.util.Calendar.HOUR_OF_DAY)),
                Integer.valueOf(cal.get(java.util.Calendar.MINUTE)));
    }

    private Map<String, Object> handleClearSession() {
        String prevSessionId;
        synchronized (stateLock) {
            prevSessionId = activeSlot.sessionId();
            parkOrCloseActiveSlotLocked();
            activeSlot = new TuiSessionSlot();
            activeSlot.activeRuntimeId = defaultChatRuntimeId;
            activeSlot.activeRuntimeModel = defaultChatRuntimeModel;
            alwaysAllowedTools.clear();
        }
        knowledgeBaseService.resetSessionObservations(prevSessionId); knowledgeSessionBinder.clearSessionState(prevSessionId);
        a2uiBridge.clearPersistedSurfaces();
        Map<String, Object> snapshot = buildSessionSnapshot();
        emitEvent("session.status", snapshot);
        emitSessionsUpdated();
        return snapshot;
    }

    private Map<String, Object> handleSetMode(ObjectNode params) {
        String requested = params == null ? null : trimToNull(CliJson.getString(params, "mode"));
        String normalized;
        Boolean planOverride = null;
        if (MODE_PLAN.equalsIgnoreCase(requested)) {
            // Backward-compatible alias: Plan is an overlay on STANDARD, not a separate preset
            normalized = MODE_STANDARD;
            planOverride = Boolean.TRUE;
        } else if (MODE_MINIMAL.equalsIgnoreCase(requested)) {
            normalized = MODE_MINIMAL;
        } else if (MODE_PTC.equalsIgnoreCase(requested)) {
            normalized = MODE_PTC;
        } else if (MODE_CREATOR.equalsIgnoreCase(requested)) {
            normalized = MODE_CREATOR;
        } else if (MODE_HARNESS.equalsIgnoreCase(requested) || "advanced".equalsIgnoreCase(requested)) {
            normalized = MODE_HARNESS;
        } else if (MODE_BUILD.equalsIgnoreCase(requested) || MODE_STANDARD.equalsIgnoreCase(requested)) {
            normalized = MODE_STANDARD;
        } else {
            throw new IllegalArgumentException("Unsupported mode: " + requested + " (expected standard, harness, ptc, minimal, or creator)");
        }
        synchronized (stateLock) {
            this.activeMode = normalized;
            if (planOverride != null) {
                this.activePlanMode = planOverride.booleanValue();
            }
        }
        if (MODE_HARNESS.equals(normalized) && !isDefaultSandboxWorkspace(workspacePath)) {
            try {
                if (harnessControlPlane.ensureBaselineInitialized()) {
                    emitEvent("harness.updated", Collections.<String, Object>singletonMap("initialized", Boolean.TRUE));
                }
            } catch (RuntimeException ignored) {
            }
        }
        Map<String, Object> snapshot = buildSessionSnapshot();
        emitEvent("session.status", snapshot);
        return snapshot;
    }

    private static boolean isDefaultSandboxWorkspace(Path path) {
        if (path == null) {
            return false;
        }
        String norm = path.toAbsolutePath().normalize().toString().replace('\\', '/').toLowerCase(Locale.ROOT);
        return norm.endsWith("/.ai4j/workspaces/default");
    }

    private Map<String, Object> handleSetPlanMode(ObjectNode params) {
        boolean enabled;
        synchronized (stateLock) {
            if (params != null && params.has("enabled") && !params.get("enabled").isNull()) {
                enabled = params.get("enabled").asBoolean(false);
            } else {
                enabled = !this.activePlanMode;
            }
            this.activePlanMode = enabled;
        }
        Map<String, Object> snapshot = buildSessionSnapshot();
        emitEvent("session.status", snapshot);
        return snapshot;
    }

    private Map<String, Object> handleSetApprovalMode(ObjectNode params) {
        String requested = params == null ? null : trimToNull(CliJson.getString(params, "approvalMode"));
        if (requested == null && params != null) {
            requested = trimToNull(CliJson.getString(params, "mode"));
        }
        ApprovalMode parsed = ApprovalMode.parse(requested);
        synchronized (stateLock) {
            this.configuredApprovalMode = parsed;
        }
        refreshCurrentOptions();
        Map<String, Object> snapshot = buildSessionSnapshot();
        emitEvent("session.status", snapshot);
        return snapshot;
    }

    private Map<String, Object> handleSetReasoning(ObjectNode params) {
        String requested = params == null ? null : trimToNull(CliJson.getString(params, "effort"));
        synchronized (stateLock) {
            String sanitized = RuntimeSettingsStore.sanitizeEffort(requested);
            this.activeReasoningEffort = sanitized;
            String currentModel = currentOptions == null ? null : trimToNull(currentOptions.getModel());
            if (!isBlank(currentModel)) {
                settingsStore.saveStickyEffortForModel(currentModel, this.activeReasoningEffort);
            }
        }
        Map<String, Object> snapshot = buildSessionSnapshot();
        emitEvent("session.status", snapshot);
        return snapshot;
    }

    private Map<String, Object> handleSetRuntime(ObjectNode params) {
        String[] next = AcpChatTurnCoordinator.applySetRuntime(params, activeSlot, stateLock, harnessOrchestrator);
        synchronized (stateLock) { defaultChatRuntimeId = next[0]; defaultChatRuntimeModel = next[1]; }
        Map<String, Object> snapshot = buildSessionSnapshot();
        emitEvent("session.status", snapshot);
        emitHarnessUpdated();
        return snapshot;
    }
    private boolean isExternalAcpSlotLocked(TuiSessionSlot slot) { return AcpChatTurnCoordinator.isExternalAcpSlot(slot, defaultChatRuntimeId, harnessOrchestrator); }
    private Map<String, Object> handlePrompt(ObjectNode params) throws Exception {
        final String trimmedInput = params == null ? null : trimToNull(CliJson.getString(params, "input"));
        final List<Map<String, Object>> attachments = parsePromptAttachments(params);
        if (isBlank(trimmedInput) && attachments.isEmpty()) {
            throw new IllegalArgumentException("input is required");
        }
        final String rawInput = trimmedInput == null ? "" : trimmedInput;
        String behavior = params == null ? "queue" : firstNonBlank(trimToNull(CliJson.getString(params, "behavior")), "queue").toLowerCase(Locale.ROOT);

        String effectiveUserInput = rawInput;
        if (!rawInput.isEmpty()) {
            ExtensionSlashCommandRunner.SlashPreprocessResult pre =
                    ExtensionSlashCommandRunner.preprocessBuiltins(rawInput, extensionSlashHost(activeSlot));
            if (pre.immediateResponse != null) {
                return pre.immediateResponse;
            }
            effectiveUserInput = pre.effectiveUserInput;
        }

        final String extCmdToken = effectiveUserInput.isEmpty()
                ? null : ExtensionSlashCommandRunner.extractActiveExtensionCommandToken(effectiveUserInput, pluginManager);
        if (extCmdToken != null) {
            final TuiSessionSlot cmdSlot;
            synchronized (stateLock) {
                cmdSlot = this.activeSlot;
                if (cmdSlot.busy) {
                    Map<String, Object> queued = enqueuePromptItem(cmdSlot, effectiveUserInput, attachments);
                    emitSlotEvent(cmdSlot, "session.status", buildSessionSnapshotForSlot(cmdSlot));
                    return ExtensionSlashCommandRunner.buildQueuedResponse(queued, cmdSlot.queuedPrompts.size());
                }
                cmdSlot.busy = true;
                cmdSlot.activePromptControl = new HeadlessCodingSessionRuntime.PromptControl();
            }
            launchExtensionCommandTurn(cmdSlot, effectiveUserInput, extCmdToken,
                    ExtensionSlashCommandRunner.extractArguments(effectiveUserInput, extCmdToken));
            return ExtensionSlashCommandRunner.buildAcceptedCommandResponse();
        }

        final TuiSessionSlot slot;
        final String modeForTurn;
        final HeadlessCodingSessionRuntime.PromptControl control;
        final CodeCommandOptions optsForTurn;
        synchronized (stateLock) {
            slot = this.activeSlot;
            if (!isOptionsConfigured(currentOptions) && !isExternalAcpSlotLocked(slot)) {
                throw new IllegalStateException("Model provider is not configured yet. Please configure a provider first.");
            }
            if (slot.busy) {
                if ("steer".equals(behavior)) {
                    slot.pendingSteerNotes.add(effectiveUserInput);
                    Map<String, Object> steered = new LinkedHashMap<String, Object>();
                    steered.put("accepted", Boolean.TRUE);
                    steered.put("steered", Boolean.TRUE);
                    steered.put("input", effectiveUserInput);
                    emitSlotEvent(slot, "session.steered", steered);
                    emitSlotEvent(slot, "trajectory.entry", slot.trajectoryLedger.recordContextEvent(
                            "User-steer",
                            "Mid-turn steer note queued: " + effectiveUserInput,
                            Collections.<String, Object>singletonMap("input", effectiveUserInput)
                    ));
                    emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
                    return steered;
                }
                Map<String, Object> queued = enqueuePromptItem(slot, effectiveUserInput, attachments);
                emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
                return ExtensionSlashCommandRunner.buildQueuedResponse(queued, slot.queuedPrompts.size());
            }
            slot.busy = true;
            slot.activePromptControl = new HeadlessCodingSessionRuntime.PromptControl();
            control = slot.activePromptControl;
            modeForTurn = this.activeMode;
            optsForTurn = this.currentOptions;
        }

        launchPromptTurn(slot, effectiveUserInput, attachments, modeForTurn, control, optsForTurn);
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("accepted", Boolean.TRUE);
        return result;
    }

    private Map<String, Object> enqueuePromptItem(TuiSessionSlot slot, String input, List<Map<String, Object>> attachments) {
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put("id", "q-" + UUID.randomUUID().toString().substring(0, 8));
        item.put("input", input);
        item.put("attachments", attachments == null ? Collections.emptyList() : new ArrayList<Map<String, Object>>(attachments));
        item.put("createdAtMs", Long.valueOf(System.currentTimeMillis()));
        slot.queuedPrompts.add(item);
        return item;
    }

    private Map<String, Object> removeQueuedPromptById(TuiSessionSlot slot, String id) {
        if (slot == null || isBlank(id)) {
            return null;
        }
        for (Map<String, Object> item : slot.queuedPrompts) {
            if (item != null && id.equals(item.get("id"))) {
                if (slot.queuedPrompts.remove(item)) {
                    return item;
                }
            }
        }
        return null;
    }

    private Map<String, Object> handleQueueClear(ObjectNode params) {
        String id = params == null ? null : trimToNull(CliJson.getString(params, "id"));
        TuiSessionSlot slot = activeSlot;
        boolean removed = false;
        if (!isBlank(id)) {
            removed = removeQueuedPromptById(slot, id) != null;
        } else {
            slot.queuedPrompts.clear();
        }
        emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("cleared", Boolean.TRUE);
        if (!isBlank(id)) {
            out.put("id", id);
            out.put("removed", Boolean.valueOf(removed));
        }
        out.put("queuedPrompts", new ArrayList<Map<String, Object>>(slot.queuedPrompts));
        return out;
    }

    private Map<String, Object> handleQueueRemove(ObjectNode params) {
        String id = params == null ? null : trimToNull(CliJson.getString(params, "id"));
        if (isBlank(id)) {
            throw new IllegalArgumentException("id is required");
        }
        TuiSessionSlot slot = activeSlot;
        boolean removed = removeQueuedPromptById(slot, id) != null;
        emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("removed", Boolean.valueOf(removed));
        out.put("id", id);
        out.put("queuedPrompts", new ArrayList<Map<String, Object>>(slot.queuedPrompts));
        return out;
    }

    private Map<String, Object> handleQueueSteer(ObjectNode params) {
        String id = params == null ? null : trimToNull(CliJson.getString(params, "id"));
        if (isBlank(id)) {
            throw new IllegalArgumentException("id is required");
        }
        TuiSessionSlot slot = activeSlot;
        Map<String, Object> item = removeQueuedPromptById(slot, id);
        if (item == null) {
            throw new IllegalArgumentException("Unknown queued prompt id: " + id);
        }
        String input = item.get("input") == null ? "" : String.valueOf(item.get("input"));
        if (!isBlank(input)) {
            slot.pendingSteerNotes.add(input);
        }
        Map<String, Object> steeredEvent = new LinkedHashMap<String, Object>();
        steeredEvent.put("accepted", Boolean.TRUE);
        steeredEvent.put("steered", Boolean.TRUE);
        steeredEvent.put("id", id);
        steeredEvent.put("input", input);
        emitSlotEvent(slot, "session.steered", steeredEvent);
        emitSlotEvent(slot, "trajectory.entry", slot.trajectoryLedger.recordContextEvent(
                "User-steer",
                "Queued prompt steered immediately: " + input,
                Collections.<String, Object>singletonMap("input", input)
        ));
        emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("steered", Boolean.TRUE);
        out.put("id", id);
        out.put("input", input);
        out.put("queuedPrompts", new ArrayList<Map<String, Object>>(slot.queuedPrompts));
        return out;
    }

    private void launchPromptTurn(final TuiSessionSlot slot,
                                  final String rawInput,
                                  final List<Map<String, Object>> attachments,
                                  final String modeForTurn,
                                  final HeadlessCodingSessionRuntime.PromptControl control,
                                  final CodeCommandOptions optsForTurn) {
        final long promptSubmittedAtMs = System.currentTimeMillis();
        final boolean planModeForTurn;
        synchronized (stateLock) {
            planModeForTurn = this.activePlanMode;
        }
        // Keep HTTP thread zero-I/O: emit immediate busy status and offload skill scan,
        // attachment materialization, context deltas, and lock-free agent preparation to promptExecutor.
        emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
        emitSessionsUpdated();

        promptExecutor.submit(() -> {
            turnSlotContext.set(slot);
            try {
                String extTok = ExtensionSlashCommandRunner.extractActiveExtensionCommandToken(rawInput, pluginManager);
                if (extTok != null) {
                    ExtensionSlashCommandRunner.runExtensionCommandTurn(rawInput, extTok, ExtensionSlashCommandRunner.extractArguments(rawInput, extTok), promptSubmittedAtMs, extensionSlashHost(slot));
                } else {
                    runPromptTurnOnSlot(slot, rawInput, attachments, modeForTurn, planModeForTurn, control, optsForTurn, promptSubmittedAtMs);
                }
            } finally { turnSlotContext.remove(); }
        });
    }

    private void launchExtensionCommandTurn(final TuiSessionSlot slot, final String rawInput, final String slashCommand, final String rawArguments) {
        final long submittedAtMs = System.currentTimeMillis();
        emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
        emitSessionsUpdated();
        promptExecutor.submit(() -> {
            turnSlotContext.set(slot);
            try { ExtensionSlashCommandRunner.runExtensionCommandTurn(rawInput, slashCommand, rawArguments, submittedAtMs, extensionSlashHost(slot)); }
            finally { turnSlotContext.remove(); }
        });
    }

    private ExtensionSlashCommandRunner.Host extensionSlashHost(final TuiSessionSlot slot) {
        return new ExtensionSlashCommandRunner.Host() {
            @Override public void setActivePlanMode(boolean enabled) { synchronized (stateLock) { activePlanMode = enabled; } }
            @Override public void emitSessionStatus() { emitEvent("session.status", buildSessionSnapshot()); }
            @Override public void emitSlotEvent(String t, Map<String, Object> d) { TuiBridgeService.this.emitSlotEvent(slot, t, d); }
            @Override public void setActiveTurnId(String tid) { synchronized (stateLock) { slot.activeTurnId = tid; } }
            @Override public String slotSessionId() { return slot.sessionId(); }
            @Override public TrajectoryLedger trajectoryLedger() { return slot.trajectoryLedger; }
            @Override public HarnessControlPlaneService harnessControlPlane() { return harnessControlPlane; }
            @Override public PluginManagerService pluginManager() { return pluginManager; }
            @Override public Path workspacePath() { return workspacePath; }
            @Override public void finishExtensionTurn(boolean drainQueue) {
                synchronized (stateLock) { slot.busy = false; slot.activePromptControl = null; slot.activeTurnId = null; }
                TuiBridgeService.this.emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
                if (drainQueue && !closed.get() && !slot.queuedPrompts.isEmpty()) { drainNextQueuedOnSlot(slot); }
                emitSessionsUpdated();
            }
        };
    }

    private boolean tryLaunchPromptOnIdleSlot(final TuiSessionSlot slot, String input, List<Map<String, Object>> attachments) {
        String nm = null;
        HeadlessCodingSessionRuntime.PromptControl nc = null;
        CodeCommandOptions no = null;
        synchronized (stateLock) {
            if (!slot.busy && (isOptionsConfigured(currentOptions) || isExternalAcpSlotLocked(slot))) {
                slot.busy = true;
                slot.activePromptControl = new HeadlessCodingSessionRuntime.PromptControl();
                nc = slot.activePromptControl;
                nm = activeMode;
                no = currentOptions;
            }
        }
        if (nc != null) {
            launchPromptTurn(slot, input, attachments, nm, nc, no);
            return true;
        }
        return false;
    }

    private boolean drainPendingSteerNotesOnSlot(final TuiSessionSlot slot) {
        if (slot == null || slot.pendingSteerNotes.isEmpty()) { return false; }
        StringBuilder joined = new StringBuilder();
        while (!slot.pendingSteerNotes.isEmpty()) {
            String note = slot.pendingSteerNotes.remove(0);
            if (!isBlank(note)) {
                if (joined.length() > 0) { joined.append("\n"); }
                joined.append(note.trim());
            }
        }
        return joined.length() > 0 && tryLaunchPromptOnIdleSlot(slot, joined.toString(), Collections.<Map<String, Object>>emptyList());
    }

    private boolean drainNextQueuedOnSlot(final TuiSessionSlot slot) {
        Map<String, Object> nextQueued = slot.queuedPrompts.remove(0);
        if (nextQueued == null) { return false; }
        String nextInput = String.valueOf(nextQueued.get("input"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> nextAtts = nextQueued.get("attachments") instanceof List
                ? (List<Map<String, Object>>) nextQueued.get("attachments") : Collections.<Map<String, Object>>emptyList();
        String nextTok = ExtensionSlashCommandRunner.extractActiveExtensionCommandToken(nextInput, pluginManager);
        if (nextTok != null) {
            boolean ok = false;
            synchronized (stateLock) { if (!slot.busy) { slot.busy = true; slot.activePromptControl = new HeadlessCodingSessionRuntime.PromptControl(); ok = true; } }
            if (ok) { launchExtensionCommandTurn(slot, nextInput, nextTok, ExtensionSlashCommandRunner.extractArguments(nextInput, nextTok)); }
            return ok;
        }
        return tryLaunchPromptOnIdleSlot(slot, nextInput, nextAtts);
    }

    private void runPromptTurnOnSlot(final TuiSessionSlot slot,
                                     final String rawInput,
                                     final List<Map<String, Object>> attachments,
                                     final String modeForTurn,
                                     final boolean planModeForTurn,
                                     final HeadlessCodingSessionRuntime.PromptControl control,
                                     final CodeCommandOptions optsForTurn,
                                     final long promptSubmittedAtMs) {
        final String safeRawInput = rawInput == null ? "" : rawInput;
        String expandedInput = safeRawInput;
        if (safeRawInput.startsWith("/")) {
            String firstToken = safeRawInput.split("\\s+")[0];
            String pluginCmdPrompt = pluginManager.resolvePluginSlashCommandPrompt(firstToken);
            if (!isBlank(pluginCmdPrompt)) {
                String rest = safeRawInput.length() > firstToken.length() ? safeRawInput.substring(firstToken.length()).trim() : "";
                expandedInput = rest.isEmpty() ? pluginCmdPrompt : (pluginCmdPrompt + "\n\nUser arguments: " + rest);
            }
        }
        slot.activeTurnImageParts = new ArrayList<Map<String, Object>>(extractVisionImageParts(attachments));
        String attachmentContext = materializeAndFormatAttachments(attachments);
        final int preTurnTrajectorySeq = slot.trajectoryLedger.currentSeq();
        final int turnNumber = slot.trajectoryLedger.nextTurnNumber();
        Map<String, Object> userTrajectory = slot.trajectoryLedger.recordUserInput(turnNumber, null, safeRawInput, attachments);
        emitSlotEvent(slot, "trajectory.entry", userTrajectory);

        // DeepSeek Harness append-only /<skill-name> injection (text is single source of truth across GUI/TUI/IM)
        List<SkillSlashInjector.SkillEntry> discoveredSkillEntries = discoverSkillEntries();
        SkillSlashInjector.InjectionResult skillInjection =
                skillSlashInjector.scanAndBuildInjection(safeRawInput, discoveredSkillEntries);
        if (skillInjection.hasInjections()) {
            for (Path skillRoot : skillInjection.readableRoots) {
                extraReadableRoots.add(skillRoot);
            }
            for (SkillSlashInjector.SkillEntry matchedSkill : skillInjection.matchedSkills) {
                String xml = skillInjection.perSkillXml.get(matchedSkill.name);
                Map<String, Object> rawSkillMeta = new LinkedHashMap<String, Object>();
                rawSkillMeta.put("skill", matchedSkill.name);
                if (matchedSkill.path != null) {
                    rawSkillMeta.put("path", matchedSkill.path);
                }
                if (matchedSkill.directory != null) {
                    rawSkillMeta.put("directory", matchedSkill.directory);
                }
                rawSkillMeta.put("source", matchedSkill.source);
                Map<String, Object> skillCtxEntry = slot.trajectoryLedger.recordContextEvent(
                        matchedSkill.name,
                        xml != null ? xml : ("Injected skill /" + matchedSkill.name),
                        rawSkillMeta
                );
                emitSlotEvent(slot, "trajectory.entry", skillCtxEntry);
                if (xml != null && !xml.isEmpty()) {
                    slot.trajectoryLedger.recordLoadedSkillTokens(estimateTextTokens(xml));
                }
            }
        }

        String externalAcpRuntimeId, externalAcpModel;
        synchronized (stateLock) {
            externalAcpRuntimeId = isExternalAcpSlotLocked(slot) ? firstNonBlank(slot.activeRuntimeId, defaultChatRuntimeId) : null;
            externalAcpModel = firstNonBlank(slot.activeRuntimeModel, defaultChatRuntimeModel);
        }
        if (externalAcpRuntimeId != null) {
            AcpChatTurnCoordinator.executeAcpChatTurn(acpChatHost(), slot, externalAcpRuntimeId, externalAcpModel, rawInput, attachmentContext,
                    skillInjection.hasInjections() ? skillInjection.injectedXml : null, expandedInput, turnNumber, promptSubmittedAtMs);
            return;
        }

        // Seed workspace skills already baked into the static System Prompt so Turn 1 Skill-delta never duplicates them.
        seedBaselineSystemSkillsFromWorkspace(slot);

        // Emit cache-preserving Context-Delta entries instead of mutating the static System Prompt on every turn.
        String memoryExcerpt = null;
        try {
            memoryExcerpt = dualScopeMemoryService.buildSessionContextExcerpt(8000);
        } catch (Exception ignored) {
        }
        String harnessWarmup = null;
        if ("harness".equalsIgnoreCase(modeForTurn) || harnessControlPlane.requiresRemoteCenter()) {
            try {
                harnessWarmup = harnessControlPlane.buildCompactContextWarmup(harnessOrchestrator.listRuntimeInstances());
            } catch (Exception ignored) {
            }
        }
        TrajectoryLedger.PreparedContextDeltas deltas = slot.trajectoryLedger.prepareTurnContextDeltas(
                turnNumber,
                null,
                modeForTurn + (planModeForTurn ? "+plan" : ""),
                pluginManager.listActiveToolNames(),
                discoverAvailableSkills(),
                buildWorkspaceMcpServerList(),
                activeMcpToolMode,
                memoryExcerpt,
                harnessWarmup
        );
        for (Map<String, Object> ctxEntry : deltas.entries) {
            emitSlotEvent(slot, "trajectory.entry", ctxEntry);
        }

        StringBuilder promptBuilder = new StringBuilder();
        if (!isBlank(deltas.modelContextPrefix)) {
            promptBuilder.append(deltas.modelContextPrefix).append("\n");
        }
        String todoContextDelta;
        boolean clearedCompletedTodos;
        synchronized (stateLock) {
            clearedCompletedTodos = SessionTodoSupport.clearCompletedTodosOnNewTurn(slot.activeTodos);
            if (clearedCompletedTodos) { slot.todoTracker.markCompletedClearedForPersistence(); }
            todoContextDelta = slot.todoTracker.consumeContextDelta(slot.activeTodos, modeForTurn);
            slot.todoTracker.beginTurn();
        }
        if (clearedCompletedTodos) { emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot)); }
        if (!isBlank(todoContextDelta)) {
            emitSlotEvent(slot, "trajectory.entry", slot.trajectoryLedger.recordContextEvent("Todo-state", todoContextDelta, Collections.<String, Object>singletonMap("mode", modeForTurn)));
            promptBuilder.append("<context source=\"Todo-state\">\n").append(todoContextDelta).append("\n</context>\n");
        }
        List<String> bgNotices = backgroundJobManager.drainCompletionNotices();
        if (!bgNotices.isEmpty()) {
            promptBuilder.append("<background_job_updates>\n");
            for (String notice : bgNotices) {
                promptBuilder.append("- ").append(notice).append("\n");
            }
            promptBuilder.append("</background_job_updates>\n");
        }
        if (!slot.pendingSteerNotes.isEmpty()) {
            List<String> drained = new ArrayList<String>(slot.pendingSteerNotes);
            slot.pendingSteerNotes.clear();
            promptBuilder.append("<user_steering_notes>\n");
            for (String note : drained) {
                promptBuilder.append("- ").append(note).append("\n");
            }
            promptBuilder.append("</user_steering_notes>\n");
        }
        if (!isBlank(attachmentContext)) {
            promptBuilder.append(attachmentContext).append("\n");
        }
        if (skillInjection.hasInjections() && !isBlank(skillInjection.injectedXml)) {
            promptBuilder.append(skillInjection.injectedXml).append("\n\n");
        }

        ManagedCodingSession sessionForTurn;
        CodingSessionManager managerForTurn;
        try {
            synchronized (stateLock) {
                if (pendingWorkspaceContextRebuild && backgroundSlots.isEmpty() && pendingBackgroundSlots.isEmpty()) {
                    pendingWorkspaceContextRebuild = false;
                    String prevSid = slot.sessionId();
                    resetPreparedRuntimeLocked();
                    if (!isBlank(prevSid) && sessionManager != null) {
                        slot.pendingWorkspaceResumeSessionId = prevSid;
                    }
                }
            }
            CodingCliAgentFactory.PreparedCodingAgent readyAgent = ensurePreparedAgent();
            synchronized (stateLock) {
                if (sessionManager == null) {
                    sessionManager = createSessionManager(currentOptions);
                }
                if (slot.activeSession == null) {
                    String resumeSid = slot.pendingWorkspaceResumeSessionId;
                    slot.pendingWorkspaceResumeSessionId = null;
                    if (!isBlank(resumeSid)) {
                        try {
                            slot.activeSession = sessionManager.resume(readyAgent.getAgent(), readyAgent.getProtocol(), currentOptions, resumeSid);
                        } catch (Exception ignored) {
                            slot.activeSession = sessionManager.create(readyAgent.getAgent(), readyAgent.getProtocol(), currentOptions);
                        }
                    } else {
                        slot.activeSession = sessionManager.create(readyAgent.getAgent(), readyAgent.getProtocol(), currentOptions);
                    }
                }
                String resolvedSid = slot.sessionId();
                if (slot != activeSlot && !isBlank(resolvedSid)) {
                    pendingBackgroundSlots.remove(slot);
                    backgroundSlots.put(resolvedSid, slot);
                }
                sessionForTurn = slot.activeSession;
                managerForTurn = sessionManager;
            }
        } catch (Exception ex) {
            synchronized (stateLock) {
                slot.busy = false;
                slot.activePromptControl = null;
                if (slot != activeSlot && !slot.hasLiveWork()) {
                    String sid = slot.sessionId();
                    if (!isBlank(sid)) { backgroundSlots.remove(sid, slot); }
                    pendingBackgroundSlots.remove(slot);
                    slot.closeManagedSessionQuietly();
                }
            }
            Map<String, Object> err = new LinkedHashMap<String, Object>();
            err.put("message", safeMessage(ex));
            emitSlotEvent(slot, "error", err);
            emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
            emitSessionsUpdated();
            return;
        }
        knowledgeSessionBinder.appendPreRetrievalContext(currentSessionIdForKnowledge(), expandedInput, promptBuilder,
                (evName, payload) -> emitSlotEvent(slot, evName, payload));
        if (!isBlank(expandedInput)) {
            promptBuilder.append(expandedInput);
        } else if (attachments != null && !attachments.isEmpty()) {
            promptBuilder.append(PromptAttachmentSupport.buildAttachmentOnlyModelPrompt(attachments));
        }
        final String effectivePrompt = promptBuilder.toString();
        executeTurn(slot, sessionForTurn, managerForTurn, optsForTurn, safeRawInput, effectivePrompt, attachments, preTurnTrajectorySeq, control, promptSubmittedAtMs);
    }

    private AcpChatTurnCoordinator.Host acpChatHost() {
        return new AcpChatTurnCoordinator.Host() {
            @Override public Object stateLock() { return stateLock; }
            @Override public Path workspacePath() { return workspacePath; }
            @Override public HarnessRuntimeOrchestrator harnessOrchestrator() { return harnessOrchestrator; }
            @Override public boolean isClosed() { return closed.get(); }
            @Override public String formatEpochHHMM(long ms) { return TuiBridgeService.formatEpochHHMM(ms); }
            @Override public String safeMessage(Throwable ex) { return TuiBridgeService.safeMessage(ex); }
            @Override public Map<String, Object> buildSessionSnapshotForSlot(TuiSessionSlot s) { return TuiBridgeService.this.buildSessionSnapshotForSlot(s); }
            @Override public void emitSlotEvent(TuiSessionSlot s, String t, Map<String, Object> p) { TuiBridgeService.this.emitSlotEvent(s, t, p); }
            @Override public void emitSessionsUpdated() { TuiBridgeService.this.emitSessionsUpdated(); }
            @Override public void emitHarnessUpdated() { TuiBridgeService.this.emitHarnessUpdated(); }
            @Override public boolean drainNextQueuedOnSlot(TuiSessionSlot s) { return TuiBridgeService.this.drainNextQueuedOnSlot(s); }
        };
    }
    private void executeTurn(final TuiSessionSlot slot,
                             ManagedCodingSession session,
                             CodingSessionManager manager,
                             CodeCommandOptions opts,
                             String displayInput,
                             String effectivePrompt,
                             final List<Map<String, Object>> turnAttachments,
                             final int preTurnTrajectorySeq,
                             HeadlessCodingSessionRuntime.PromptControl control,
                             final long promptSubmittedAtMs) {
        final long startMs = System.currentTimeMillis();
        final AtomicLong stepStartMs = new AtomicLong(startMs);
        final AtomicLong firstDeltaMs = new AtomicLong(-1L);
        final AtomicLong lastLiveStatusPushMs = new AtomicLong(0L);
        final AtomicInteger lastToolStep = new AtomicInteger(-1);
        final AtomicInteger activeTurnStepCount = new AtomicInteger(0);
        final AtomicBoolean hadToolCallInTurn = new AtomicBoolean(false);
        final String sessionIdForTurn = session == null ? null : session.getSessionId();
        final AtomicBoolean errorEmitted = new AtomicBoolean(false);
        final StringBuilder thinkingBuffer = new StringBuilder();
        final StringBuilder stepThinkingBuffer = new StringBuilder();
        final StringBuilder stepTextBuffer = new StringBuilder();
        final int turnNum = slot.trajectoryLedger.currentTurnNumber();
        final java.util.concurrent.atomic.AtomicReference<Map<String, Object>> pendingTurnCompletedData =
                new java.util.concurrent.atomic.AtomicReference<Map<String, Object>>();
        final java.util.concurrent.atomic.AtomicReference<Object[]> pendingAssistantRecord =
                new java.util.concurrent.atomic.AtomicReference<Object[]>();
        slot.earlyFinishedCallIds.clear();
        final HeadlessUiEventBridge uiBridge = new HeadlessUiEventBridge(uiEventBus);
        HeadlessCodingSessionRuntime runtime = new HeadlessCodingSessionRuntime(opts, manager);
        HeadlessTurnObserver observer = new HeadlessTurnObserver() {
            @Override
            public void onTurnStarted(ManagedCodingSession s, String turnId, String input) {
                slot.activeTurnId = turnId;
                if (slot.todoTracker.consumeCompletedClearedForPersistence()) { SessionTodoSupport.persistTodosSnapshot(manager, s, turnId, Collections.<Map<String, Object>>emptyList(), "new_turn_clear_completed"); }
                slot.currentTurnUndo = new TuiSessionSlot.UndoTurnSnapshot(turnId);
                slot.trajectoryLedger.bindTurnIdForTurnNumber(turnNum, turnId);
                long now = System.currentTimeMillis();
                slot.beginLiveTurn(turnId, displayInput, formatEpochHHMM(now));
                String sid = s == null ? sessionIdForTurn : s.getSessionId();
                if (!isBlank(sid)) {
                    int preTurnMemCount = resolveCodingSessionMemoryCount(s);
                    try {
                        turnCheckpointService.captureBeforeTurnAsync(
                                sid,
                                turnId,
                                displayInput,
                                turnAttachments,
                                preTurnMemCount,
                                preTurnTrajectorySeq
                        );
                    } catch (RuntimeException ignored) {
                    }
                    writeActiveTurnMarker(sid, turnId, displayInput, 0, now);
                }
                long prepMs = promptSubmittedAtMs > 0L ? Math.max(0L, now - promptSubmittedAtMs) : 0L;
                slot.trajectoryLedger.recordPrepDuration(prepMs);
                stepStartMs.set(now);
                firstDeltaMs.set(-1L);
                slot.a2uiFlushedStepText = false;
                slot.onBeforeA2uiSurface = () -> {
                    String preText = stepTextBuffer.toString();
                    if (isBlank(preText)) { return; }
                    stepTextBuffer.setLength(0);
                    slot.a2uiFlushedStepText = true;
                    long flushNow = System.currentTimeMillis();
                    long reqS = stepStartMs.get();
                    long fd0 = firstDeltaMs.get();
                    for (Map<String, Object> pe : slot.trajectoryLedger.recordAssistantStepEntries(turnNum, slot.trajectoryLedger.currentStepNumber() + 1, slot.trajectoryLedger.nextRequestNumber(), turnId, TurnUsageTelemetrySupport.resolveProvider(null, opts), opts == null ? null : opts.getModel(), "", preText, reqS, fd0 > 0L ? Math.max(0L, fd0 - reqS) : -1L, Math.max(0L, flushNow - reqS))) { emitSlotEvent(slot, "trajectory.entry", pe); }
                };
                a2uiBridge.onTurnStarted(turnId);
                uiBridge.onTurnStarted(s, turnId, displayInput);
                Map<String, Object> data = new LinkedHashMap<String, Object>();
                data.put("sessionId", s == null ? null : s.getSessionId());
                data.put("turnId", turnId);
                data.put("input", displayInput);
                if (turnAttachments != null && !turnAttachments.isEmpty()) { data.put("attachments", turnAttachments); }
                data.put("prepMs", Long.valueOf(prepMs));
                data.put("timestamp", Long.valueOf(now));
                emitSlotEvent(slot, "turn.started", data);
                if (s != null && !isBlank(s.getSessionId())) {
                    String titleHint = firstNonBlank(displayInput, PromptAttachmentSupport.resolveAttachmentTitleHint(turnAttachments));
                    scheduleLlmSessionTitle(s.getSessionId(), titleHint, false);
                }
                emitSessionsUpdated();
                emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
            }

            @Override
            public void onReasoningDelta(ManagedCodingSession s, String turnId, Integer step, String delta) {
                if (delta == null || delta.isEmpty()) {
                    return;
                }
                long now = System.currentTimeMillis();
                firstDeltaMs.compareAndSet(-1L, now);
                thinkingBuffer.append(delta);
                stepThinkingBuffer.append(delta);
                slot.appendLiveThinking(delta);
                slot.trajectoryLedger.updateLiveStreamProgress(
                        delta.length(),
                        Math.max(1L, now - firstDeltaMs.get()),
                        Math.max(1L, now - stepStartMs.get())
                );
                uiBridge.onReasoningDelta(s, turnId, step, delta);
                Map<String, Object> data = new LinkedHashMap<String, Object>();
                data.put("turnId", turnId);
                data.put("step", step);
                data.put("delta", delta);
                emitSlotEvent(slot, "thinking.delta", data);
                if (now - lastLiveStatusPushMs.get() >= 1200L) {
                    lastLiveStatusPushMs.set(now);
                    emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
                }
            }

            @Override
            public void onAssistantDelta(ManagedCodingSession s, String turnId, Integer step, String delta) {
                if (delta == null || delta.isEmpty()) {
                    return;
                }
                delta = a2uiBridge.filterAssistantDelta(turnId, delta);
                if (delta.isEmpty()) {
                    return;
                }
                long now = System.currentTimeMillis();
                firstDeltaMs.compareAndSet(-1L, now);
                stepTextBuffer.append(delta);
                slot.appendLiveText(delta);
                slot.trajectoryLedger.updateLiveStreamProgress(
                        delta.length(),
                        Math.max(1L, now - firstDeltaMs.get()),
                        Math.max(1L, now - stepStartMs.get())
                );
                uiBridge.onAssistantDelta(s, turnId, step, delta);
                Map<String, Object> data = new LinkedHashMap<String, Object>();
                data.put("turnId", turnId);
                data.put("step", step);
                data.put("delta", delta);
                emitSlotEvent(slot, "assistant.delta", data);
                if (now - lastLiveStatusPushMs.get() >= 1200L) {
                    lastLiveStatusPushMs.set(now);
                    emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
                }
            }

            @Override
            public void onToolCall(ManagedCodingSession s, String turnId, Integer step, AgentToolCall call) {
                uiBridge.onToolCall(s, turnId, step, call);
                hadToolCallInTurn.set(true);
                int resolvedStep = step != null && step.intValue() > 0 ? step.intValue() : 1;
                if (lastToolStep.getAndSet(resolvedStep) != resolvedStep) {
                    long now = System.currentTimeMillis();
                    long reqStart = stepStartMs.get();
                    long fd = firstDeltaMs.get();
                    long ttft = fd > 0L ? Math.max(0L, fd - reqStart) : -1L;
                    String stepThinking = stepThinkingBuffer.toString();
                    stepThinkingBuffer.setLength(0);
                    String stepText = stepTextBuffer.toString();
                    stepTextBuffer.setLength(0);
                    List<Map<String, Object>> stepEntries = slot.trajectoryLedger.recordAssistantStepEntries(
                            turnNum,
                            resolvedStep,
                            slot.trajectoryLedger.nextRequestNumber(),
                            turnId,
                            TurnUsageTelemetrySupport.resolveProvider(null, opts),
                            opts == null ? null : opts.getModel(),
                            stepThinking,
                            stepText,
                            reqStart,
                            ttft,
                            Math.max(0L, now - reqStart)
                    );
                    for (Map<String, Object> stepEntry : stepEntries) {
                        emitSlotEvent(slot, "trajectory.entry", stepEntry);
                    }
                }
                String callId = call == null ? UUID.randomUUID().toString() : firstNonBlank(call.getCallId(), UUID.randomUUID().toString());
                slot.toolStartTimes.put(callId, Long.valueOf(System.currentTimeMillis()));
                String toolName = call == null ? "tool" : firstNonBlank(call.getName(), "tool");
                slot.todoTracker.recordToolCall(toolName);
                String args = call == null ? null : call.getArguments();
                captureUndoSnapshotBeforeTool(slot, toolName, args);
                int steps = activeTurnStepCount.incrementAndGet();
                String sid = s == null ? sessionIdForTurn : s.getSessionId();
                if (!isBlank(sid)) {
                    writeActiveTurnMarker(sid, turnId, displayInput, steps, startMs);
                }

                String verb = formatToolVerb(toolName);
                String target = extractToolTarget(toolName, args);
                slot.recordLiveToolStart(callId, verb, target, args);
                Map<String, Object> data = new LinkedHashMap<String, Object>();
                data.put("turnId", turnId);
                data.put("step", step);
                data.put("callId", callId);
                data.put("tool", toolName);
                data.put("verb", verb);
                data.put("target", target);
                data.put("arguments", args);
                emitSlotEvent(slot, "tool.started", data);
                emitSlotEvent(slot, "trajectory.entry", slot.trajectoryLedger.recordToolStarted(
                        turnNum, step, turnId, callId, toolName, verb, target, args));
                emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
            }

            @Override
            public void onToolResult(ManagedCodingSession s,
                                     String turnId,
                                     Integer step,
                                     AgentToolCall call,
                                     AgentToolResult result,
                                     boolean failed) {
                uiBridge.onToolResult(s, turnId, step, call, result, failed);
                // Reset next-request clock so post-tool model request measures accurate TTFT
                stepStartMs.set(System.currentTimeMillis());
                firstDeltaMs.set(-1L);
                String callId = call == null ? null : call.getCallId();
                // Skip duplicate emission if RpcAgentFactory already pushed real-time completion
                // while a sibling tool in the same step was still waiting for user approval.
                if (callId != null && slot.earlyFinishedCallIds.remove(callId)) {
                    return;
                }
                emitToolFinishedEvent(slot, turnId, step, call, result == null ? null : result.getOutput(), failed);
            }

            @Override
            public void onTurnCompleted(ManagedCodingSession s, String turnId, String finalOutput, boolean cancelled) {
                TuiA2uiBridge.TurnFinishResult a2uiFinish = a2uiBridge.finishTurn(turnId, finalOutput, cancelled);
                if (!a2uiFinish.trailingProse.isEmpty()) stepTextBuffer.append(a2uiFinish.trailingProse);
                finalOutput = a2uiFinish.cleanFinalOutput;
                uiBridge.onTurnCompleted(s, turnId, finalOutput, cancelled);
                long now = System.currentTimeMillis();
                long durationMs = Math.max(0L, now - startMs);
                long reqStart = stepStartMs.get();
                long reqDurationMs = Math.max(0L, now - reqStart);
                long fd = firstDeltaMs.get();
                long ttft = fd > 0L ? Math.max(0L, fd - reqStart) : -1L;
                int tokens;
                int limit;
                synchronized (stateLock) {
                    int msgTokens = computeContextTokensLocked(slot);
                    limit = resolveActiveContextLimitLocked();
                    TrajectoryLedger.ContextBreakdownInput bdIn = buildContextBreakdownInputLocked(opts, slot, msgTokens);
                    Map<String, Object> snapStats = slot.trajectoryLedger.buildStatsSnapshot(0, limit, bdIn);
                    Object ct = snapStats.get("contextTokens");
                    tokens = ct instanceof Number ? ((Number) ct).intValue() : msgTokens;
                }
                Map<String, Object> data = new LinkedHashMap<String, Object>();
                data.put("turnId", turnId);
                data.put("output", finalOutput);
                data.put("cancelled", Boolean.valueOf(cancelled));
                data.put("durationMs", Long.valueOf(durationMs));
                data.put("contextTokens", Integer.valueOf(tokens));
                data.put("contextLimit", Integer.valueOf(limit));
                data.put("model", opts == null ? null : opts.getModel());
                data.put("provider", opts == null || opts.getProvider() == null ? "openai" : opts.getProvider().getPlatform());
                String stepThinking = stepThinkingBuffer.length() > 0 ? stepThinkingBuffer.toString() : (hadToolCallInTurn.get() ? "" : thinkingBuffer.toString());
                String remainingStepText = stepTextBuffer.toString();
                stepThinkingBuffer.setLength(0);
                stepTextBuffer.setLength(0);
                pendingTurnCompletedData.set(data);
                String ledgerOutput = (slot.a2uiFlushedStepText && !hadToolCallInTurn.get()) ? remainingStepText : finalOutput;
                if (!slot.a2uiFlushedStepText || !isBlank(ledgerOutput) || !isBlank(stepThinking)) {
                    pendingAssistantRecord.set(new Object[]{turnId, stepThinking, ledgerOutput, Long.valueOf(reqStart), Long.valueOf(ttft), Long.valueOf(reqDurationMs), Boolean.valueOf(cancelled), Boolean.valueOf(hadToolCallInTurn.get())});
                }
            }

            @Override
            public void onTurnError(ManagedCodingSession s, String turnId, Integer step, String message) {
                uiBridge.onTurnError(s, turnId, step, message);
                if (errorEmitted.compareAndSet(false, true)) {
                    Map<String, Object> data = new LinkedHashMap<String, Object>();
                    data.put("turnId", turnId);
                    data.put("step", step);
                    data.put("message", message);
                    emitSlotEvent(slot, "error", data);
                    emitSlotEvent(slot, "trajectory.entry", slot.trajectoryLedger.recordError(turnNum, turnId, message));
                }
            }

            @Override
            public void onModelRetry(ManagedCodingSession s,
                                     String turnId,
                                     Integer step,
                                     int attempt,
                                     int maxRetries,
                                     long delayMs,
                                     boolean resetPartial,
                                     String reason) {
                if (resetPartial) {
                    thinkingBuffer.setLength(0);
                    stepThinkingBuffer.setLength(0);
                    stepTextBuffer.setLength(0);
                    firstDeltaMs.set(-1L);
                    stepStartMs.set(System.currentTimeMillis());
                }
                Map<String, Object> data = new LinkedHashMap<String, Object>();
                data.put("turnId", turnId);
                data.put("step", step);
                data.put("attempt", Integer.valueOf(attempt));
                data.put("maxRetries", Integer.valueOf(maxRetries));
                data.put("delayMs", Long.valueOf(Math.max(0L, delayMs)));
                data.put("resetPartial", Boolean.valueOf(resetPartial));
                data.put("reason", reason == null ? "" : reason);
                emitSlotEvent(slot, "turn.retry", data);
                String secLabel = delayMs > 0L
                        ? String.format(Locale.ROOT, "%.1fs", Double.valueOf(delayMs / 1000.0d))
                        : "now";
                emitSlotEvent(slot, "trajectory.entry", slot.trajectoryLedger.recordContextEvent(
                        "Reconnecting",
                        "Model retry " + attempt + "/" + Math.max(attempt, maxRetries)
                                + " (" + secLabel + "): " + (reason == null ? "transient error" : reason),
                        data
                ));
            }

            @Override
            public void onSessionEvent(ManagedCodingSession s, SessionEvent event) {
                uiBridge.onSessionEvent(s, event);
                if (event != null && event.getType() == SessionEventType.COMPACT) {
                    surfaceAutoCompactFromEvent(event);
                }
            }
        };

        HeadlessCodingSessionRuntime.PromptResult promptResult = null;
        Exception turnFailure = null;
        try {
            promptResult = runtime.runPrompt(
                    session, effectivePrompt, displayInput,
                    AttachmentReplayHelper.sanitizeListForPersistence(turnAttachments), control, observer);
            if (session != null && session.getSession() != null) {
                List<CodingSessionCompactResult> remainingAutoCompacts = session.getSession().drainAutoCompactResults();
                if (remainingAutoCompacts != null && !remainingAutoCompacts.isEmpty()) {
                    for (CodingSessionCompactResult autoCompact : remainingAutoCompacts) {
                        surfaceAutoCompactResult(autoCompact);
                    }
                }
            }
            if (!control.isCancelled() && !errorEmitted.get()) {
                harnessAmbientDaemon.getDreamEngine().captureConversationTurn(
                        "user",
                        displayInput,
                        session == null ? null : session.getSessionId(),
                        harnessControlPlane.getActiveTaskId(),
                        false
                );
            }
        } catch (Exception ex) {
            turnFailure = ex;
        } finally {
            boolean wasCancelled = control.isCancelled();
            if (wasCancelled) { Thread.interrupted(); }
            if (!isBlank(sessionIdForTurn)) {
                deleteActiveTurnMarker(sessionIdForTurn);
            }
            TuiSessionSlot.UndoTurnSnapshot completedUndo = slot.currentTurnUndo;
            slot.currentTurnUndo = null;
            String finishedTurnId = slot.activeTurnId;
            slot.activeTurnId = null;
            slot.onBeforeA2uiSurface = null;
            slot.a2uiFlushedStepText = false;
            slot.activeTurnImageParts = Collections.emptyList();
            slot.earlyFinishedCallIds.clear();
            slot.clearLiveTurn();
            List<Map<String, Object>> frozenTodosToPersist = null;
            int finalCtxTokens = 0;
            int finalCtxLimit = 0;
            synchronized (stateLock) {
                if (completedUndo != null && !completedUndo.backups.isEmpty()) {
                    slot.undoStack.add(completedUndo);
                    while (slot.undoStack.size() > 20) {
                        slot.undoStack.remove(0);
                    }
                }
                slot.busy = false;
                slot.activePromptControl = null;
                if (slot.todoTracker.finishTurn(wasCancelled || errorEmitted.get() || turnFailure != null, slot.activeTodos)) { frozenTodosToPersist = SessionTodoSupport.copyTodos(slot.activeTodos); }
                if (wasCancelled && pendingTurnCompletedData.get() == null && !errorEmitted.get()) {
                    finalCtxTokens = computeContextTokensLocked(slot);
                    finalCtxLimit = resolveActiveContextLimitLocked();
                }
            }
            if (frozenTodosToPersist != null) { SessionTodoSupport.persistTodosSnapshot(manager, session, finishedTurnId, frozenTodosToPersist, "interrupt_freeze"); }
            cancelPendingApprovals(slot, "turn_ended");
            cancelPendingQuestions(slot, "");
            if (wasCancelled && pendingTurnCompletedData.get() == null && !errorEmitted.get()) {
                String partialOut = stepTextBuffer.toString();
                String partialThink = stepThinkingBuffer.length() > 0 ? stepThinkingBuffer.toString() : thinkingBuffer.toString();
                pendingTurnCompletedData.set(TurnUsageTelemetrySupport.buildCancelledTurnCompletedData(finishedTurnId, partialOut, startMs, finalCtxTokens, finalCtxLimit, opts));
                if (pendingAssistantRecord.get() == null && (!isBlank(partialOut) || !isBlank(partialThink))) {
                    long reqS = stepStartMs.get();
                    long fd = firstDeltaMs.get();
                    pendingAssistantRecord.set(new Object[]{finishedTurnId == null ? "" : finishedTurnId, partialThink, partialOut, Long.valueOf(reqS), Long.valueOf(fd > 0L ? Math.max(0L, fd - reqS) : -1L), Long.valueOf(Math.max(0L, System.currentTimeMillis() - reqS)), Boolean.TRUE, Boolean.valueOf(hadToolCallInTurn.get())});
                }
            }
            flushPendingTurnCompleted(slot, manager, session, pendingTurnCompletedData, pendingAssistantRecord, promptResult, turnNum, opts);
            if (turnFailure != null && !wasCancelled && errorEmitted.compareAndSet(false, true)) {
                Map<String, Object> err = new LinkedHashMap<String, Object>();
                err.put("message", safeMessage(turnFailure));
                emitSlotEvent(slot, "error", err);
            }
            emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
            boolean followUpStarted = false;
            if (control.isCancelled() || errorEmitted.get()) {
                if (slot == activeSlot) {
                    harnessControlPlane.disarmGoalContinuationOnInterrupt(control.isCancelled() ? "aborted" : "error");
                }
            } else if (!closed.get() && !slot.pendingSteerNotes.isEmpty()) {
                // Mid-turn steer notes execute immediately as the very next turn instead of silently dropping
                followUpStarted = drainPendingSteerNotesOnSlot(slot);
            } else if (!closed.get() && !slot.queuedPrompts.isEmpty()) {
                // Human queued prompt always takes precedence over autonomous Goal Rounds
                followUpStarted = drainNextQueuedOnSlot(slot);
            } else if (!closed.get() && slot == activeSlot) {
                // Goal Round Driver (dsh-goal-round-driver parity): advance active autoContinue goal when idle
                Map<String, Object> goalRound = harnessControlPlane.tryReserveNextGoalRound();
                if (goalRound != null) {
                    String roundPrompt = "<goal_round round=\"" + goalRound.get("round")
                            + "\" maxRounds=\"" + goalRound.get("maxGoalRounds") + "\">\n"
                            + "Goal: " + goalRound.get("title") + "\n"
                            + (goalRound.get("details") != null && !String.valueOf(goalRound.get("details")).trim().isEmpty()
                                    ? "Details: " + goalRound.get("details") + "\n" : "")
                            + "Continue advancing the active goal from current verified workspace state. "
                            + "Call `goal_manage(operation=\"complete\", details=...)` as soon as the goal is fully achieved, "
                            + "or `goal_manage(operation=\"block\", reason=...)` if human input is required.\n"
                            + "</goal_round>";
                    emitSlotEvent(slot, "trajectory.entry", slot.trajectoryLedger.recordContextEvent(
                            "Goal-round",
                            "Autonomous Goal Round " + goalRound.get("round") + "/" + goalRound.get("maxGoalRounds")
                                    + ": " + goalRound.get("title"),
                            goalRound
                    ));
                    followUpStarted = tryLaunchPromptOnIdleSlot(slot, roundPrompt, Collections.<Map<String, Object>>emptyList());
                }
            }
            if (!followUpStarted) {
                synchronized (stateLock) {
                    if (slot != activeSlot && !slot.hasLiveWork()) {
                        String sid = slot.sessionId();
                        if (!isBlank(sid)) {
                            backgroundSlots.remove(sid, slot);
                        }
                        pendingBackgroundSlots.remove(slot);
                        slot.closeManagedSessionQuietly();
                    }
                }
                emitSessionsUpdated();
            }
        }
    }

    private void flushPendingTurnCompleted(TuiSessionSlot slot, CodingSessionManager manager, ManagedCodingSession session, java.util.concurrent.atomic.AtomicReference<Map<String, Object>> pendingTurnCompletedData, java.util.concurrent.atomic.AtomicReference<Object[]> pendingAssistantRecord, HeadlessCodingSessionRuntime.PromptResult promptResult, int turnNum, CodeCommandOptions opts) {
        Map<String, Object> data = pendingTurnCompletedData.getAndSet(null);
        Object[] rec = pendingAssistantRecord.getAndSet(null);
        String provider = TurnUsageTelemetrySupport.resolveProvider(data, opts);
        String modelId = TurnUsageTelemetrySupport.resolveModel(data, opts);
        long turnDurationMs = data != null && data.get("durationMs") instanceof Number ? ((Number) data.get("durationMs")).longValue() : 0L;
        Map<String, Object> usage = null;
        if (data != null || rec != null) {
            boolean cancelledTurn = data != null && Boolean.TRUE.equals(data.get("cancelled"));
            String finalOut = data != null && data.get("output") != null ? String.valueOf(data.get("output")) : (rec != null && rec[2] instanceof String ? (String) rec[2] : null);
            String stepThinking = rec != null && rec[1] instanceof String ? (String) rec[1] : null;
            int ctxTokens = !cancelledTurn && data != null && data.get("contextTokens") instanceof Number ? ((Number) data.get("contextTokens")).intValue() : 0;
            usage = TurnUsageTelemetrySupport.buildPerTurnUsageMap(promptResult, ctxTokens, stepThinking, finalOut);
            long inTok = TurnUsageTelemetrySupport.asLong(usage.get("inputTokens"));
            long outTok = TurnUsageTelemetrySupport.asLong(usage.get("outputTokens"));
            long cacheTok = TurnUsageTelemetrySupport.asLong(usage.get("cacheReadTokens"));
            double estimatedCost = modelsDevRegistry.estimateCostUsd(modelId, inTok, outTok, cacheTok);
            usage.put("estimatedCostUsd", Double.valueOf(estimatedCost));
            if (data != null) {
                data.put("usage", usage);
                if (!cancelledTurn || inTok > 0L || outTok > 0L) {
                    dailyUsageStatsStore.recordTurn(modelId, inTok, outTok, cacheTok, estimatedCost);
                }
            }
        }
        TurnUsageTelemetrySupport.recordPromptResultUsageIfPresent(slot.trajectoryLedger, promptResult, usage);
        if (rec != null) {
            long exactOut = (promptResult != null && promptResult.getOutputTokens() != null && promptResult.getOutputTokens().longValue() > 0L) ? promptResult.getOutputTokens().longValue() : 0L;
            List<Map<String, Object>> completedEntries = slot.trajectoryLedger.recordAssistantCompletedEntries(turnNum, slot.trajectoryLedger.nextRequestNumber(), (String) rec[0], provider, opts == null ? null : opts.getModel(), (String) rec[1], (String) rec[2], ((Long) rec[3]).longValue(), ((Long) rec[4]).longValue(), ((Long) rec[5]).longValue(), turnDurationMs, exactOut, usage, ((Boolean) rec[6]).booleanValue(), ((Boolean) rec[7]).booleanValue());
            for (Map<String, Object> completedEntry : completedEntries) { emitSlotEvent(slot, "trajectory.entry", completedEntry); }
        } else if (data != null && usage != null) {
            Map<String, Object> updated = slot.trajectoryLedger.attachTurnUsage(data.get("turnId") == null ? null : String.valueOf(data.get("turnId")), provider, modelId, turnDurationMs, usage);
            if (updated != null) { emitSlotEvent(slot, "trajectory.entry", updated); }
        }
        if (data != null) {
            TurnUsageTelemetrySupport.persistTurnUsageEvent(manager, session, data.get("turnId") == null ? null : String.valueOf(data.get("turnId")), provider, modelId, turnDurationMs, usage);
            emitSlotEvent(slot, "turn.completed", data);
        }
    }

    static Map<String, Object> buildPerTurnUsageMap(HeadlessCodingSessionRuntime.PromptResult promptResult, int fallbackContextTokens, String stepThinking, String finalOutput) {
        return TurnUsageTelemetrySupport.buildPerTurnUsageMap(promptResult, fallbackContextTokens, stepThinking, finalOutput);
    }

    private void emitToolFinishedEvent(TuiSessionSlot slot,
                                       String turnId,
                                       Integer step,
                                       AgentToolCall call,
                                       String output,
                                       boolean failed) {
        String callId = call == null ? null : call.getCallId();
        Long startedAt = callId == null ? null : slot.toolStartTimes.remove(callId);
        long durationMs = startedAt == null ? 0L : Math.max(0L, System.currentTimeMillis() - startedAt.longValue());
        String toolName = call == null ? "tool" : firstNonBlank(call.getName(), "tool");
        String args = call == null ? null : call.getArguments();

        String safeOutput = secretMaskingService.mask(output);
        ToolResultEnrichment enrichment = enrichToolResult(toolName, args, safeOutput, failed);
        String safeSummary = secretMaskingService.mask(enrichment.summary);
        slot.recordLiveToolFinish(callId, safeSummary, safeOutput, failed, durationMs);

        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("turnId", turnId);
        data.put("step", step);
        data.put("callId", callId);
        data.put("tool", toolName);
        data.put("verb", formatToolVerb(toolName));
        data.put("target", extractToolTarget(toolName, args));
        data.put("summary", safeSummary);
        data.put("failed", Boolean.valueOf(failed));
        data.put("durationMs", Long.valueOf(durationMs));
        if (!isBlank(args)) {
            data.put("arguments", clipText(secretMaskingService.mask(args), 2000));
        }
        if (!isBlank(safeOutput)) {
            data.put("rawOutput", clipText(safeOutput, 4000));
        }
        if (enrichment.diff != null) {
            data.put("diff", enrichment.diff);
        }
        emitSlotEvent(slot, "tool.finished", data);
        slot.trajectoryLedger.recordToolDuration(durationMs);
        if (!failed && TuiHostTools.TOOL_SKILL.equals(toolName) && !isBlank(safeOutput)) {
            slot.trajectoryLedger.recordLoadedSkillTokens(estimateTextTokens(safeOutput));
        }
        Map<String, Object> updatedTrajectory = slot.trajectoryLedger.recordToolFinished(
                callId, safeSummary, safeOutput, failed, durationMs, enrichment.diff);
        if (updatedTrajectory != null) {
            emitSlotEvent(slot, "trajectory.entry", updatedTrajectory);
        }

        if (enrichment.fileChangesUpdated) {
            maybeAutoRegisterArtifactDeliverable(turnId, toolName, args);
        }
        emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
    }

    private Map<String, Object> handlePreviewWorkspaceFile(ObjectNode params) throws IOException {
        String rawPath = params == null ? null : CliJson.getString(params, "path");
        if (isBlank(rawPath)) {
            throw new IllegalArgumentException("path is required");
        }
        Path resolved = resolveRawWorkspaceFile(rawPath);
        if (resolved == null) {
            throw new IllegalArgumentException("File not found or outside allowed workspace: " + rawPath);
        }
        Path normWs = workspacePath.toAbsolutePath().normalize();
        String displayPath = resolved.startsWith(normWs)
                ? normWs.relativize(resolved).toString().replace('\\', '/')
                : resolved.toString();
        return OfficeDocumentPreviewer.preview(resolved, displayPath);
    }

    private Map<String, Object> handleUploadFile(ObjectNode params) throws IOException {
        if (params == null) {
            throw new IllegalArgumentException("upload payload is required");
        }
        String name = CliJson.getString(params, "name");
        String mimeType = CliJson.getString(params, "mimeType");
        String contentBase64 = CliJson.getString(params, "contentBase64");
        return documentParserService.uploadAttachment(name, mimeType, contentBase64);
    }

    private Map<String, Object> handleOpenInApp(ObjectNode params) {
        if (params == null) {
            throw new IllegalArgumentException("open-in-app payload is required");
        }
        String rawPath = CliJson.getString(params, "path");
        String app = CliJson.getString(params, "app");
        Integer line = params.has("line") && params.get("line").isNumber()
                ? Integer.valueOf(params.get("line").asInt(0))
                : null;
        return openInAppService.openInApp(workspacePath, extraReadableRoots, rawPath, app, line);
    }

    private List<SkillSlashInjector.SkillEntry> discoverSkillEntries() {
        List<Map<String, Object>> fallback = new ArrayList<Map<String, Object>>();
        if (pluginManager != null) {
            fallback.addAll(pluginManager.listActiveSkills());
        }
        fallback.addAll(HarnessBuiltinSkills.builtinSkills());
        return skillSlashInjector.discoverSkills(fallback);
    }

    private Map<String, Object> handleListSkills() {
        List<SkillSlashInjector.SkillEntry> entries = discoverSkillEntries();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("skills", skillSlashInjector.toApiList(entries));
        return out;
    }

    private Map<String, Object> handleListMcpPrompts() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("prompts", Collections.<Map<String, Object>>emptyList());
        return out;
    }

    private Map<String, Object> handleListMcpResources() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("resources", Collections.<Map<String, Object>>emptyList());
        return out;
    }

    Path resolveRawWorkspaceFile(String rawPath) {
        return WorkspacePathSupport.resolveRawWorkspaceFile(workspacePath, extraReadableRoots, rawPath);
    }

    private void maybeAutoRegisterArtifactDeliverable(String turnId, String toolName, String args) {
        if (isBlank(toolName) || isBlank(args)) {
            return;
        }
        String lowerTool = toolName.trim().toLowerCase(Locale.ROOT);
        if (!"write".equals(lowerTool) && !"edit".equals(lowerTool) && !"apply_patch".equals(lowerTool)) {
            return;
        }
        ObjectNode obj = CliJson.parseObjectOrNull(args);
        if (obj == null) {
            return;
        }
        String rawPath = firstNonBlank(CliJson.getString(obj, "path"), CliJson.getString(obj, "file"), CliJson.getString(obj, "file_path"));
        if (isBlank(rawPath)) {
            return;
        }
        String ext = TuiHostTools.extractFileExtension(rawPath);
        if (!"pdf".equals(ext) && !"pptx".equals(ext) && !"ppt".equals(ext)
                && !"docx".equals(ext) && !"xlsx".equals(ext) && !"html".equals(ext) && !"htm".equals(ext)
                && !"png".equals(ext) && !"jpg".equals(ext) && !"jpeg".equals(ext)
                && !"webp".equals(ext) && !"svg".equals(ext)) {
            return;
        }
        Path resolved = resolveRawWorkspaceFile(rawPath);
        if (resolved == null) {
            return;
        }
        try {
            Path normWs = workspacePath.toAbsolutePath().normalize();
            String relPath = resolved.startsWith(normWs)
                    ? normWs.relativize(resolved).toString().replace('\\', '/')
                    : resolved.toString();
            Path nameObj = resolved.getFileName();
            String title = nameObj == null ? relPath : nameObj.toString();
            Map<String, Object> deliverable = new LinkedHashMap<String, Object>();
            deliverable.put("id", "auto-" + System.currentTimeMillis() + "-" + Math.abs(relPath.hashCode() % 1000));
            if (!isBlank(turnId)) {
                deliverable.put("turnId", turnId);
            }
            deliverable.put("title", title);
            deliverable.put("path", relPath);
            deliverable.put("kind", TuiHostTools.inferDeliverableKind(null, ext));
            deliverable.put("extension", ext);
            deliverable.put("sizeBytes", Long.valueOf(Files.size(resolved)));
            deliverable.put("summary", "本轮生成的 " + ext.toUpperCase(Locale.ROOT) + " 产物文件");
            deliverable.put("content", "");
            deliverable.put("createdAtMs", Long.valueOf(System.currentTimeMillis()));
            registerDeliverable(deliverable);
        } catch (IOException | RuntimeException ignored) {
        }
    }

    void registerDeliverable(Map<String, Object> deliverable) {
        if (deliverable == null) { return; }
        TuiSessionSlot slot = currentSlot();
        synchronized (stateLock) {
            SessionDeliverableSupport.register(slot.deliverables, deliverable, slot.activeTurnId, slot.sessionId());
        }
        emitSlotEvent(slot, "deliverable.presented", deliverable);
        emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
    }

    private void emitToolPhaseUpdate(TuiSessionSlot slot, String callId, String status, String summary) {
        String turnId = slot == null ? null : slot.activeTurnId;
        if (isBlank(turnId) || isBlank(callId)) { return; }
        slot.recordLiveToolPhase(callId, status, summary);
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("turnId", turnId);
        data.put("callId", callId);
        data.put("status", status);
        data.put("summary", summary);
        emitSlotEvent(slot, "tool.updated", data);
        Map<String, Object> updatedTrajectory = slot.trajectoryLedger.updateToolPhase(callId, status, summary);
        if (updatedTrajectory != null) { emitSlotEvent(slot, "trajectory.entry", updatedTrajectory); }
    }

    private Map<String, Object> handleAbort() {
        TuiSessionSlot slot;
        HeadlessCodingSessionRuntime.PromptControl control;
        AcpChatSessionBridge acpBridge;
        boolean clearedOrphanBusy = false;
        synchronized (stateLock) {
            slot = this.activeSlot;
            control = slot.activePromptControl;
            acpBridge = slot.acpChatBridge;
            if (control == null && (acpBridge == null || !acpBridge.isAlive()) && slot.busy) {
                slot.busy = false;
                slot.activeTurnId = null;
                slot.clearLiveTurn();
                clearedOrphanBusy = true;
            }
        }
        boolean cancelled = clearedOrphanBusy;
        if (control != null) {
            control.cancel();
            cancelled = true;
        }
        if (acpBridge != null && acpBridge.isAlive()) {
            acpBridge.abortCurrentTurn();
            cancelled = true;
        }
        cancelPendingApprovals(slot, "aborted");
        cancelPendingQuestions(slot, "");
        if (clearedOrphanBusy) {
            emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
            emitSessionsUpdated();
        }
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("aborted", Boolean.valueOf(cancelled));
        return result;
    }

    private List<TuiSessionSlot> snapshotAllSlots() {
        List<TuiSessionSlot> slots = new ArrayList<TuiSessionSlot>(1 + backgroundSlots.size() + pendingBackgroundSlots.size());
        slots.add(activeSlot);
        slots.addAll(backgroundSlots.values());
        slots.addAll(pendingBackgroundSlots);
        return slots;
    }

    private Map<String, Object> handleAnswer(ObjectNode params) {
        if (params == null) { throw new IllegalArgumentException("answer payload is required"); }
        String questionId = trimToNull(CliJson.getString(params, "questionId"));
        String answer = CliJson.getString(params, "answer");
        if (answer == null) { answer = ""; }
        TuiSessionSlot ownerSlot = null;
        TuiSessionSlot.PendingQuestion pending = null;
        if (questionId != null) {
            for (TuiSessionSlot candidate : snapshotAllSlots()) {
                pending = candidate.pendingQuestions.remove(questionId);
                if (pending != null) { ownerSlot = candidate; break; }
            }
        }
        if (pending == null) { throw new IllegalArgumentException("Unknown or already answered questionId: " + questionId); }
        pending.future.complete(answer);
        Map<String, Object> resolved = new LinkedHashMap<String, Object>();
        resolved.put("questionId", questionId);
        resolved.put("answer", answer);
        emitSlotEvent(ownerSlot, "question.resolved", resolved);
        emitSessionsUpdated();
        return resolved;
    }

    private Map<String, Object> handleUndo() throws IOException {
        TuiSessionSlot slot;
        TuiSessionSlot.UndoTurnSnapshot target;
        synchronized (stateLock) {
            slot = this.activeSlot;
            if (slot.busy) { throw new IllegalStateException("Cannot undo while a turn is running; abort first."); }
            if (slot.undoStack.isEmpty()) {
                Map<String, Object> empty = new LinkedHashMap<String, Object>();
                empty.put("undone", Boolean.FALSE);
                empty.put("message", "No file changes available to undo in this session.");
                empty.put("restoredFiles", Collections.emptyList());
                return empty;
            }
            target = slot.undoStack.remove(slot.undoStack.size() - 1);
        }

        List<String> restored = new ArrayList<String>();
        for (Map.Entry<String, TuiSessionSlot.FileBackup> entry : target.backups.entrySet()) {
            Path path = workspacePath.resolve(entry.getKey()).normalize();
            if (!path.startsWith(workspacePath)) { continue; }
            TuiSessionSlot.FileBackup backup = entry.getValue();
            if (backup.existed) {
                Path parent = path.getParent();
                if (parent != null) { Files.createDirectories(parent); }
                Files.write(path, backup.bytes);
            } else {
                Files.deleteIfExists(path);
            }
            restored.add(entry.getKey());
            synchronized (stateLock) {
                slot.modifiedFiles.remove(shortenPath(entry.getKey()));
                slot.modifiedFiles.remove(entry.getKey());
            }
        }

        Map<String, Object> snapshot = buildSessionSnapshotForSlot(slot);
        emitSlotEvent(slot, "session.status", snapshot);
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("undone", Boolean.TRUE);
        result.put("turnId", target.turnId);
        result.put("restoredFiles", restored);
        result.put("session", snapshot);
        return result;
    }

    // ---- Dual-Scope Categorized Memory (Wave 2B) ----

    DualScopeMemoryService getDualScopeMemoryService() {
        return dualScopeMemoryService;
    }

    TurnCheckpointService getTurnCheckpointService() {
        return turnCheckpointService;
    }

    private Map<String, Object> handleMemoryList(ObjectNode params) {
        String scope = params == null ? "all" : CliJson.getString(params, "scope");
        String type = params == null ? "all" : CliJson.getString(params, "type");
        return dualScopeMemoryService.listMemories(scope, type);
    }

    private Map<String, Object> handleMemorySave(ObjectNode params) throws IOException {
        String sid;
        synchronized (stateLock) {
            sid = activeSlot.sessionId();
        }
        Map<String, Object> res = dualScopeMemoryService.saveMemory(params, sid);
        cachedMemoryFilesAtMs = 0L;
        emitEvent("memory.updated", res);
        return res;
    }

    private Map<String, Object> handleMemoryDelete(ObjectNode params) throws IOException {
        String id = params == null ? null : CliJson.getString(params, "id");
        String scope = params == null ? "all" : CliJson.getString(params, "scope");
        Map<String, Object> res = dualScopeMemoryService.deleteMemory(id, scope);
        cachedMemoryFilesAtMs = 0L;
        emitEvent("memory.updated", res);
        return res;
    }

    private Map<String, Object> handleMemoryImportClaude(ObjectNode params) throws IOException {
        boolean dryRun = params != null && params.has("dryRun") && params.get("dryRun").asBoolean(false);
        Map<String, Object> res = dualScopeMemoryService.importFromClaudeCode(dryRun);
        if (!dryRun) {
            cachedMemoryFilesAtMs = 0L;
            emitEvent("memory.updated", res);
        }
        return res;
    }

    // ---- Turn Checkpoints / Rewind / Redo / Fork (Wave 2B) ----

    private Map<String, Object> handleSessionCheckpoints(ObjectNode params) {
        String sid = params == null ? null : trimToNull(CliJson.getString(params, "sessionId"));
        if (isBlank(sid)) {
            synchronized (stateLock) { sid = activeSlot.sessionId(); }
        }
        return turnCheckpointService.buildCheckpointsPayload(sid);
    }

    private Map<String, Object> handleSessionRewind(ObjectNode params) throws IOException {
        String targetTurnId = params == null
                ? null
                : firstNonBlank(trimToNull(CliJson.getString(params, "targetTurnId")),
                        trimToNull(CliJson.getString(params, "turnId")));
        String mode = params == null ? TurnCheckpointService.MODE_BOTH : CliJson.getString(params, "mode");
        String sidParam = params == null ? null : trimToNull(CliJson.getString(params, "sessionId"));

        TuiSessionSlot slot;
        ManagedCodingSession managed;
        CodingSessionManager manager;
        String sid;
        synchronized (stateLock) {
            slot = this.activeSlot;
            if (slot.busy) { throw new IllegalStateException("Cannot rewind while a turn is running; abort first."); }
            managed = slot.activeSession;
            manager = sessionManager;
            sid = !isBlank(sidParam) ? sidParam : slot.sessionId();
        }
        if (isBlank(sid)) { throw new IllegalStateException("No active session available to rewind."); }
        Map<String, Object> res = turnCheckpointService.rewind(sid, targetTurnId, mode, managed, manager, slot.trajectoryLedger);
        synchronized (stateLock) {
            @SuppressWarnings("unchecked")
            List<String> restoredFiles = res.get("restoredFiles") instanceof List
                    ? (List<String>) res.get("restoredFiles")
                    : Collections.<String>emptyList();
            for (String f : restoredFiles) {
                slot.modifiedFiles.remove(shortenPath(f));
                slot.modifiedFiles.remove(f);
            }
            SessionDeliverableSupport.pruneForRemainingTurnIds(slot.deliverables, slot.trajectoryLedger.snapshotEntries());
            SessionTodoSupport.syncTodosAfterCheckpointTransition(slot.activeTodos, slot.todoTracker, manager, sid, res, slot.trajectoryLedger.snapshotEntries());
            computeContextTokensLocked(slot);
        }
        a2uiBridge.archiveActiveSurfaces("session_rewound");
        Map<String, Object> snapshot = buildSessionSnapshotForSlot(slot);
        res.put("session", snapshot);
        emitSlotEvent(slot, "session.rewound", res);
        emitSlotEvent(slot, "session.status", snapshot);
        return res;
    }

    private Map<String, Object> handleSessionRedo(ObjectNode params) throws IOException {
        String sidParam = params == null ? null : trimToNull(CliJson.getString(params, "sessionId"));
        TuiSessionSlot slot;
        ManagedCodingSession managed;
        CodingSessionManager manager;
        String sid;
        synchronized (stateLock) {
            slot = this.activeSlot;
            if (slot.busy) { throw new IllegalStateException("Cannot redo while a turn is running; abort first."); }
            managed = slot.activeSession;
            manager = sessionManager;
            sid = !isBlank(sidParam) ? sidParam : slot.sessionId();
        }
        if (isBlank(sid)) { throw new IllegalStateException("No active session available to redo."); }
        Map<String, Object> res = turnCheckpointService.redo(sid, managed, manager, slot.trajectoryLedger);
        synchronized (stateLock) {
            SessionTodoSupport.syncTodosAfterCheckpointTransition(slot.activeTodos, slot.todoTracker, manager, sid, res, slot.trajectoryLedger.snapshotEntries());
            computeContextTokensLocked(slot);
        }
        Map<String, Object> snapshot = buildSessionSnapshotForSlot(slot);
        res.put("session", snapshot);
        emitSlotEvent(slot, "session.redone", res);
        emitSlotEvent(slot, "session.status", snapshot);
        return res;
    }

    private Map<String, Object> handleSessionFork(ObjectNode params) throws Exception {
        String fromTurnId = params == null
                ? null
                : firstNonBlank(trimToNull(CliJson.getString(params, "fromTurnId")),
                        trimToNull(CliJson.getString(params, "turnId")));
        boolean createWorktree = params != null && params.has("createWorktree") && params.get("createWorktree").asBoolean(false);
        String title = params == null ? null : trimToNull(CliJson.getString(params, "title"));
        String sourceSidParam = params == null ? null : trimToNull(CliJson.getString(params, "sessionId"));

        TuiSessionSlot slot;
        ManagedCodingSession managed;
        CodingSessionManager manager;
        CodeCommandOptions opts;
        String sourceSid;
        synchronized (stateLock) {
            slot = this.activeSlot;
            managed = slot.activeSession;
            manager = ensureSessionManager();
            opts = currentOptions;
            sourceSid = !isBlank(sourceSidParam) ? sourceSidParam : slot.sessionId();
        }
        Map<String, Object> res = turnCheckpointService.fork(
                managed, sourceSid, fromTurnId, createWorktree, title,
                manager, sessionMetadataStore, slot.trajectoryLedger, worktreeToolsExecutor, opts);
        a2uiBridge.archiveActiveSurfaces("session_forked");
        Map<String, Object> snapshot = buildSessionSnapshotForSlot(slot);
        res.put("session", snapshot);
        emitSessionsUpdated();
        emitSlotEvent(slot, "session.forked", res);
        return res;
    }

    // ---- Crash-Recovery Active-Turn Marker (Wave 2B) ----

    private Path activeTurnMarkerFile(String sessionId) {
        String safe = sessionId == null ? "default" : sessionId.replaceAll("[^a-zA-Z0-9._-]+", "_");
        return workspacePath.resolve(".ai4j").resolve("sessions").resolve(safe + ".active-turn.json");
    }

    private void writeActiveTurnMarker(String sessionId, String turnId, String userText, int stepCount, long startedAtMs) {
        if (isBlank(sessionId) || isBlank(turnId)) { return; }
        try {
            Path marker = activeTurnMarkerFile(sessionId);
            Path parent = marker.getParent();
            if (parent != null) { Files.createDirectories(parent); }
            long now = System.currentTimeMillis();
            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            payload.put("sessionId", sessionId);
            payload.put("turnId", turnId);
            payload.put("userText", userText == null ? "" : userText);
            payload.put("stepCount", Integer.valueOf(Math.max(0, stepCount)));
            payload.put("startedAtMs", Long.valueOf(startedAtMs > 0L ? startedAtMs : now));
            payload.put("interruptedAtMs", Long.valueOf(now));
            Files.write(marker, CliJson.toPrettyJsonBytes(payload));
        } catch (IOException ignored) {
        }
    }

    private void deleteActiveTurnMarker(String sessionId) {
        if (isBlank(sessionId)) { return; }
        try { Files.deleteIfExists(activeTurnMarkerFile(sessionId)); } catch (IOException ignored) { }
    }

    private Set<String> collectRunningTurnIds() {
        Set<String> ids = new java.util.LinkedHashSet<String>();
        for (TuiSessionSlot slot : snapshotAllSlots()) {
            String tid = slot.activeTurnId;
            if (!isBlank(tid)) { ids.add(tid); }
        }
        return ids;
    }

    private Map<String, Object> resolveInterruptedTurnLocked(TuiSessionSlot slot) {
        String sid = slot == null ? null : slot.sessionId();
        Map<String, Object> live = scanInterruptedTurnMarker(sid);
        return live == null ? null : new LinkedHashMap<String, Object>(live);
    }

    private Map<String, Object> scanInterruptedTurnMarker(String preferredSessionId) {
        Path sessionsDir = workspacePath.resolve(".ai4j").resolve("sessions");
        if (!Files.isDirectory(sessionsDir)) { return null; }
        Set<String> runningTurns = collectRunningTurnIds();
        if (!isBlank(preferredSessionId)) {
            Map<String, Object> parsed = readInterruptedMarkerFile(activeTurnMarkerFile(preferredSessionId), runningTurns);
            if (parsed != null) { return parsed; }
        }
        Map<String, Object> newest = null;
        long newestMs = -1L;
        try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(sessionsDir, "*.active-turn.json")) {
            for (Path candidate : stream) {
                if (!Files.isRegularFile(candidate)) { continue; }
                Map<String, Object> parsed = readInterruptedMarkerFile(candidate, runningTurns);
                if (parsed == null) { continue; }
                long ts = parsed.get("interruptedAtMs") instanceof Number ? ((Number) parsed.get("interruptedAtMs")).longValue() : 0L;
                if (newest == null || ts >= newestMs) { newest = parsed; newestMs = ts; }
            }
        } catch (IOException ignored) {
        }
        return newest;
    }

    private static Map<String, Object> readInterruptedMarkerFile(Path file, Set<String> runningTurnIds) {
        if (file == null || !Files.isRegularFile(file)) { return null; }
        try {
            ObjectNode obj = CliJson.parseObject(Files.readAllBytes(file));
            if (obj == null) { return null; }
            String turnId = trimToNull(CliJson.getString(obj, "turnId"));
            if (turnId == null || (runningTurnIds != null && runningTurnIds.contains(turnId))) { return null; }
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            String sid = trimToNull(CliJson.getString(obj, "sessionId"));
            if (sid != null) { m.put("sessionId", sid); }
            m.put("turnId", turnId);
            String userText = CliJson.getString(obj, "userText");
            m.put("userText", userText == null ? "" : userText);
            m.put("stepCount", Integer.valueOf(obj.has("stepCount") ? obj.get("stepCount").asInt(0) : 0));
            long interruptedAt = obj.has("interruptedAtMs") ? obj.get("interruptedAtMs").asLong(0L) : 0L;
            if (interruptedAt <= 0L) { interruptedAt = Files.getLastModifiedTime(file).toMillis(); }
            m.put("interruptedAtMs", Long.valueOf(interruptedAt));
            return m;
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private Map<String, Object> handleDismissInterrupted(ObjectNode params) {
        String targetSid = params == null ? null : trimToNull(CliJson.getString(params, "sessionId"));
        boolean dismissed = false;
        if (!isBlank(targetSid)) {
            try { dismissed = Files.deleteIfExists(activeTurnMarkerFile(targetSid)); } catch (IOException ignored) { }
        } else {
            Path sessionsDir = workspacePath.resolve(".ai4j").resolve("sessions");
            if (Files.isDirectory(sessionsDir)) {
                Set<String> runningTurns = collectRunningTurnIds();
                try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(sessionsDir, "*.active-turn.json")) {
                    for (Path candidate : stream) {
                        if (!Files.isRegularFile(candidate)) { continue; }
                        Map<String, Object> parsed = readInterruptedMarkerFile(candidate, runningTurns);
                        if (parsed != null && Files.deleteIfExists(candidate)) { dismissed = true; }
                    }
                } catch (IOException ignored) { }
            }
        }
        Map<String, Object> snapshot = buildSessionSnapshot();
        emitEvent("session.status", snapshot);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("dismissed", Boolean.valueOf(dismissed));
        out.put("session", snapshot);
        return out;
    }

    // ---- Session Markdown Export (Wave 2B) ----

    private Map<String, Object> handleSessionExport(ObjectNode params) throws IOException {
        boolean includeTools = params != null && params.has("includeTools") && params.get("includeTools").asBoolean(false);
        String requestedSid = params == null ? null : trimToNull(CliJson.getString(params, "sessionId"));

        TuiSessionSlot slot;
        String activeSid;
        CodeCommandOptions opts;
        synchronized (stateLock) {
            slot = this.activeSlot;
            activeSid = slot.sessionId();
            opts = currentOptions;
        }
        String sid = !isBlank(requestedSid) ? requestedSid : activeSid;
        SessionMetadataStore.SessionMeta meta = isBlank(sid) ? null : sessionMetadataStore.get(sid);
        String title = meta != null && !isBlank(meta.title)
                ? meta.title
                : (isBlank(sid) ? "AI4J Session" : ("Session " + sid));

        List<Map<String, Object>> turns = null;
        if (!isBlank(sid) && (!sid.equals(activeSid) || slot.trajectoryLedger.snapshotEntries().isEmpty())) {
            CodingSessionManager manager = ensureSessionManager();
            List<SessionEvent> events = manager.listEvents(sid, Integer.valueOf(1000), null);
            if (events != null && !events.isEmpty()) { turns = A2uiTrajectorySupport.decorateReplayedTurns(replayEventsToTurns(events), events); }
        }

        String markdown = (turns != null && !turns.isEmpty())
                ? formatReplayedTurnsToMarkdown(title, sid, opts, turns, includeTools)
                : formatTrajectoryEntriesToMarkdown(title, sid, opts, slot.trajectoryLedger.snapshotEntries(), includeTools);

        String dateTag = java.time.LocalDate.now(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
        String safeSlug = title.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9\\u4e00-\\u9fa5_-]+", "-")
                .replaceAll("-+", "-")
                .replaceAll("^-|-$", "");
        if (safeSlug.isEmpty()) { safeSlug = isBlank(sid) ? "session" : sid.replaceAll("[^a-zA-Z0-9_-]+", "-"); }
        if (safeSlug.length() > 48) { safeSlug = safeSlug.substring(0, 48).replaceAll("-+$", ""); }
        String filename = "ai4j-" + safeSlug + "-" + dateTag + ".md";

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("markdown", markdown);
        out.put("filename", filename);
        out.put("sessionId", sid);
        out.put("includeTools", Boolean.valueOf(includeTools));
        return out;
    }

    private String formatTrajectoryEntriesToMarkdown(String title,
                                                     String sessionId,
                                                     CodeCommandOptions opts,
                                                     List<Map<String, Object>> entries,
                                                     boolean includeTools) {
        StringBuilder md = new StringBuilder();
        appendMarkdownExportHeader(md, title, sessionId, opts);
        if (entries == null || entries.isEmpty()) {
            md.append("_No conversation turns recorded yet._\n");
            return md.toString();
        }
        for (Map<String, Object> e : entries) {
            if (e == null) { continue; }
            String kind = e.get("kind") == null ? "" : String.valueOf(e.get("kind"));
            if ("user".equals(kind)) {
                md.append("## User\n\n").append(extractEntryFullText(e)).append("\n\n");
            } else if ("assistant".equals(kind)) {
                String text = extractEntryFullText(e);
                if (!isBlank(text)) { md.append("## Assistant\n\n").append(text).append("\n\n"); }
            } else if (A2uiTrajectorySupport.ENTRY_KIND_A2UI.equals(kind)) {
                String a2uiMd = A2uiTrajectorySupport.formatLedgerEntryToMarkdown(e);
                if (!isBlank(a2uiMd)) { md.append(a2uiMd).append("\n\n"); }
            } else if ("tool".equals(kind) && includeTools) {
                String toolName = e.get("toolName") == null ? "tool" : String.valueOf(e.get("toolName"));
                String status = e.get("status") == null ? "completed" : String.valueOf(e.get("status"));
                md.append("### Tool: `").append(toolName).append("` (").append(status).append(")\n\n");
                Object rawObj = e.get("rawContent");
                String args = null;
                String output = null;
                if (rawObj instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> raw = (Map<String, Object>) rawObj;
                    args = raw.get("arguments") == null ? null : String.valueOf(raw.get("arguments"));
                    output = raw.get("output") == null ? null : String.valueOf(raw.get("output"));
                }
                if (isBlank(output) && e.get("preview") != null) { output = String.valueOf(e.get("preview")); }
                if (!isBlank(args)) { md.append("**Arguments:**\n```json\n").append(args.trim()).append("\n```\n\n"); }
                if (!isBlank(output)) { md.append("**Output:**\n```text\n").append(output.trim()).append("\n```\n\n"); }
            }
        }
        return md.toString();
    }

    private String formatReplayedTurnsToMarkdown(String title, String sessionId, CodeCommandOptions opts, List<Map<String, Object>> turns, boolean includeTools) {
        StringBuilder md = new StringBuilder();
        appendMarkdownExportHeader(md, title, sessionId, opts);
        for (Map<String, Object> turn : turns) {
            if (turn == null) { continue; }
            String role = turn.get("role") == null ? "" : String.valueOf(turn.get("role"));
            String text = turn.get("text") == null ? "" : String.valueOf(turn.get("text"));
            if ("user".equals(role)) {
                md.append("## User\n\n").append(text).append("\n\n");
            } else if ("assistant".equals(role)) {
                A2uiTrajectorySupport.appendAssistantTurnToMarkdown(md, turn);
                if (includeTools && turn.get("tools") instanceof List) {
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> tools = (List<Map<String, Object>>) turn.get("tools");
                    for (Map<String, Object> t : tools) {
                        if (t == null) continue;
                        String verb = t.get("verb") == null ? "Tool" : String.valueOf(t.get("verb"));
                        String target = t.get("target") == null ? "" : String.valueOf(t.get("target"));
                        String status = t.get("status") == null ? "success" : String.valueOf(t.get("status"));
                        md.append("### Tool: `").append(verb).append(target.isEmpty() ? "" : (" " + target)).append("` (").append(status).append(")\n\n");
                        String args = t.get("arguments") == null ? null : String.valueOf(t.get("arguments"));
                        String rawOut = t.get("rawOutput") == null ? (t.get("summary") == null ? null : String.valueOf(t.get("summary"))) : String.valueOf(t.get("rawOutput"));
                        if (!isBlank(args)) { md.append("**Arguments:**\n```json\n").append(args.trim()).append("\n```\n\n"); }
                        if (!isBlank(rawOut)) { md.append("**Output:**\n```text\n").append(rawOut.trim()).append("\n```\n\n"); }
                    }
                }
            }
        }
        return md.toString();
    }

    private void appendMarkdownExportHeader(StringBuilder md, String title, String sessionId, CodeCommandOptions opts) {
        md.append("# ").append(title).append("\n\n");
        md.append("- **Workspace**: `").append(resolveDisplayWorkspaceName()).append("`\n");
        if (!isBlank(sessionId)) {
            md.append("- **Session ID**: `").append(sessionId).append("`\n");
        }
        if (opts != null && !isBlank(opts.getModel())) {
            md.append("- **Model**: `").append(opts.getModel()).append("`\n");
        }
        md.append("- **Exported**: ").append(java.time.Instant.now().toString()).append("\n\n---\n\n");
    }

    private static String extractEntryFullText(Map<String, Object> entry) {
        if (entry == null) {
            return "";
        }
        if (entry.get("blocks") instanceof List) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> blocks = (List<Map<String, Object>>) entry.get("blocks");
            StringBuilder sb = new StringBuilder();
            for (Map<String, Object> b : blocks) {
                if (b != null && "TEXT".equals(b.get("type")) && b.get("text") != null) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(String.valueOf(b.get("text")));
                }
            }
            if (sb.length() > 0) {
                return sb.toString();
            }
        }
        if (entry.get("preview") != null) {
            return String.valueOf(entry.get("preview"));
        }
        return entry.get("summary") == null ? "" : String.valueOf(entry.get("summary"));
    }

    private static int resolveCodingSessionMemoryCount(ManagedCodingSession session) {
        if (session == null || session.getSession() == null) {
            return 0;
        }
        try {
            CodingSessionState st = session.getSession().exportState();
            if (st != null && st.getMemorySnapshot() != null && st.getMemorySnapshot().getItems() != null) {
                return st.getMemorySnapshot().getItems().size();
            }
        } catch (RuntimeException ignored) {
        }
        return 0;
    }

    private Map<String, Object> handleGetTrajectory() {
        TuiSessionSlot slot;
        int limit;
        TrajectoryLedger.ContextBreakdownInput breakdownInput;
        synchronized (stateLock) {
            slot = this.activeSlot;
            int messagesTokens = computeContextTokensLocked(slot);
            limit = resolveActiveContextLimitLocked();
            breakdownInput = buildContextBreakdownInputLocked(currentOptions, slot, messagesTokens);
        }
        return slot.trajectoryLedger.buildTrajectoryPayload(0, limit, breakdownInput);
    }

    private volatile List<Map<String, Object>> cachedSkills = null;
    private volatile long cachedSkillsAtMs = 0L;

    void warmUpAsync() {
        triggerBackgroundModelCatalogWarmup();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(150L);
                    if (closed.get()) {
                        return;
                    }
                    discoverAvailableSkills();
                    boolean shouldPrepare;
                    synchronized (stateLock) {
                        shouldPrepare = !closed.get() && isOptionsConfigured(currentOptions) && preparedAgent == null;
                    }
                    if (shouldPrepare) {
                        ensurePreparedAgent();
                    }
                } catch (Exception ignored) {
                }
            }
        }, "ai4j-ws-warmup");
        t.setDaemon(true);
        t.start();
    }

    private List<Map<String, Object>> discoverAvailableSkills() {
        long now = System.currentTimeMillis();
        List<Map<String, Object>> cached = cachedSkills;
        if (cached != null && (now - cachedSkillsAtMs) < 60000L) {
            return cached;
        }
        List<Map<String, Object>> fresh = new TuiHostTools(workspacePath, pluginManager, null).discoverAllAvailableSkills();
        cachedSkills = fresh;
        cachedSkillsAtMs = now;
        return fresh;
    }

    private void seedBaselineSystemSkillsFromWorkspace(TuiSessionSlot slot) {
        try {
            CodingCliAgentFactory.PreparedCodingAgent agentRef;
            synchronized (stateLock) {
                agentRef = preparedAgent;
            }
            io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext wsCtx = null;
            if (agentRef != null && agentRef.getAgent() != null) {
                wsCtx = agentRef.getAgent().getWorkspaceContext();
            }
            if (wsCtx != null && wsCtx.getAvailableSkills() != null && !wsCtx.getAvailableSkills().isEmpty()) {
                java.util.Set<String> names = new java.util.LinkedHashSet<String>();
                for (io.github.lnyocly.ai4j.coding.skill.CodingSkillDescriptor s : wsCtx.getAvailableSkills()) {
                    if (s != null && !isBlank(s.getName())) {
                        names.add(s.getName().trim());
                    }
                }
                slot.trajectoryLedger.seedBaselineSkills(names);
            }
        } catch (Exception ignored) {
        }
    }

    private List<Map<String, Object>> parsePromptAttachments(ObjectNode params) { return PromptAttachmentSupport.parsePromptAttachments(params); }
    private List<Map<String, Object>> extractVisionImageParts(List<Map<String, Object>> attachments) { return PromptAttachmentSupport.extractVisionImageParts(workspacePath, attachments); }
    private String materializeAndFormatAttachments(List<Map<String, Object>> attachments) { return PromptAttachmentSupport.materializeAndFormatAttachments(workspacePath, attachments); }

    public Map<String, Object> buildPluginsPayload() {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("plugins", pluginManager.listInstalledSnapshots());
        payload.put("marketplace", pluginManager.listMarketplaceCatalog());
        payload.put("commands", pluginManager.listActiveSlashCommands());
        payload.put("slots", pluginManager.listActiveTuiSlots());
        payload.put("guiBundles", pluginManager.listActiveGuiBundles());
        payload.put("pluginsDir", pluginManager.getPluginsDir().toString());
        return payload;
    }

    public void notifyPluginsUpdated() {
        cachedSkills = null;
        cachedSkillsAtMs = 0L;
        Map<String, Object> payload = buildPluginsPayload();
        emitEvent("plugins.updated", payload);
        TuiSessionSlot slot = activeSlot;
        Map<String, Object> ctxEv = slot.trajectoryLedger.recordContextEvent(
                "Plugin-runtime",
                "Cordis plugins updated: active tools=" + pluginManager.listActiveToolNames(),
                Collections.<String, Object>singletonMap("activeTools", pluginManager.listActiveToolNames())
        );
        emitSlotEvent(slot, "trajectory.entry", ctxEv);
        emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
    }

    private Map<String, Object> handleInstallPlugin(ObjectNode params) throws Exception {
        if (params == null) {
            throw new IllegalArgumentException("install payload is required");
        }
        String source = firstNonBlank(trimToNull(CliJson.getString(params, "source")), trimToNull(CliJson.getString(params, "id")));
        if (isBlank(source)) {
            throw new IllegalArgumentException("source (GitHub URL, owner/repo, catalog id, or local path) is required");
        }
        Map<String, Object> plugin = pluginManager.install(source, workspacePath);
        notifyPluginsUpdated();
        Map<String, Object> res = buildPluginsPayload();
        res.put("plugin", plugin);
        return res;
    }

    private Map<String, Object> handleTogglePlugin(ObjectNode params) throws IOException {
        if (params == null) {
            throw new IllegalArgumentException("toggle payload is required");
        }
        String id = trimToNull(CliJson.getString(params, "id"));
        if (isBlank(id)) {
            throw new IllegalArgumentException("plugin id is required");
        }
        JsonNode en = params.get("enabled");
        boolean enabled = en != null && en.asBoolean(false);
        Map<String, Object> plugin = pluginManager.setEnabled(id, enabled);
        notifyPluginsUpdated();
        Map<String, Object> res = buildPluginsPayload();
        res.put("plugin", plugin);
        return res;
    }

    private Map<String, Object> handleReloadPlugins(ObjectNode params) throws IOException {
        String id = params == null ? null : trimToNull(CliJson.getString(params, "id"));
        if (!isBlank(id)) {
            pluginManager.reloadPlugin(id);
        } else {
            pluginManager.reloadAll();
        }
        notifyPluginsUpdated();
        return buildPluginsPayload();
    }

    private Map<String, Object> handleUpdatePlugin(ObjectNode params) throws Exception {
        String id = params == null ? null : trimToNull(CliJson.getString(params, "id"));
        if (isBlank(id)) {
            throw new IllegalArgumentException("plugin id is required");
        }
        Map<String, Object> plugin = pluginManager.updatePlugin(id);
        notifyPluginsUpdated();
        Map<String, Object> res = buildPluginsPayload();
        res.put("plugin", plugin);
        return res;
    }

    private Map<String, Object> handleRemovePlugin(ObjectNode params) throws IOException {
        String id = params == null ? null : trimToNull(CliJson.getString(params, "id"));
        if (isBlank(id)) {
            throw new IllegalArgumentException("plugin id is required");
        }
        pluginManager.removePlugin(id);
        notifyPluginsUpdated();
        return buildPluginsPayload();
    }

    private String askUserQuestion(String callId, String question, List<String> options, boolean allowFreeform) throws Exception {
        TuiSessionSlot slot = currentSlot();
        String questionId = "q-" + UUID.randomUUID().toString().substring(0, 8);
        CompletableFuture<String> future = new CompletableFuture<String>();
        TuiSessionSlot.PendingQuestion pending = new TuiSessionSlot.PendingQuestion(questionId, callId, question, options, allowFreeform, future);
        slot.pendingQuestions.put(questionId, pending);

        emitToolPhaseUpdate(slot, callId, "awaiting_approval", "Awaiting user answer...");

        Map<String, Object> eventData = new LinkedHashMap<String, Object>();
        eventData.put("questionId", questionId);
        if (!isBlank(callId)) { eventData.put("callId", callId); }
        eventData.put("question", question);
        eventData.put("options", options == null ? Collections.emptyList() : new ArrayList<String>(options));
        eventData.put("allowFreeform", Boolean.valueOf(allowFreeform));
        emitSlotEvent(slot, "question.requested", eventData);
        emitSessionsUpdated();

        try {
            String answer = future.get();
            emitToolPhaseUpdate(slot, callId, "running", "Answered · continuing...");
            return answer;
        } finally {
            slot.pendingQuestions.remove(questionId);
            emitSessionsUpdated();
        }
    }

    TuiA2uiBridge getA2uiBridge() { return a2uiBridge; }

    private void handleA2uiSurfaceUpserted(String turnId, io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot snap, io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope env, String callId) {
        TuiSessionSlot slot; CodingSessionManager mgr; String sid; String runId;
        synchronized (stateLock) { slot = activeSlot; mgr = sessionManager; sid = slot.sessionId(); runId = slot.activeSession == null ? null : slot.activeSession.getRunId(); }
        Runnable preFlush = slot.onBeforeA2uiSurface;
        if (preFlush != null) { preFlush.run(); }
        Map<String, Object> entry = slot.trajectoryLedger.recordA2uiSurface(slot.trajectoryLedger.currentTurnNumber(), slot.trajectoryLedger.currentStepNumber() + 1, turnId, snap, env, callId, System.currentTimeMillis());
        if (entry != null) { emitSlotEvent(slot, "trajectory.entry", entry); }
        A2uiTrajectorySupport.persistSurface(mgr, sid, runId, turnId, snap, env, callId);
    }

    private void handleA2uiSurfaceStateChanged(String surfaceId, io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceLifecycleState state, String reason, Map<String, Object> dm) {
        TuiSessionSlot slot; CodingSessionManager mgr; String sid; String runId; String tid;
        synchronized (stateLock) { slot = activeSlot; mgr = sessionManager; sid = slot.sessionId(); runId = slot.activeSession == null ? null : slot.activeSession.getRunId(); tid = slot.activeTurnId; }
        slot.trajectoryLedger.updateA2uiSurfaceState(surfaceId, state, reason, dm);
        A2uiTrajectorySupport.persistSurfaceState(mgr, sid, runId, tid, surfaceId, state, reason, dm);
    }

    private void cancelPendingQuestions(TuiSessionSlot slot, String fallbackAnswer) {
        if (slot == null) { return; }
        if (slot == activeSlot) { a2uiBridge.expirePendingBlockingSurfaces(fallbackAnswer); }
        for (Map.Entry<String, TuiSessionSlot.PendingQuestion> entry : new ArrayList<Map.Entry<String, TuiSessionSlot.PendingQuestion>>(slot.pendingQuestions.entrySet())) {
            TuiSessionSlot.PendingQuestion pending = slot.pendingQuestions.remove(entry.getKey());
            if (pending != null) { pending.future.complete(fallbackAnswer); }
        }
    }

    private void captureUndoSnapshotBeforeTool(TuiSessionSlot slot, String toolName, String args) {
        TuiSessionSlot.UndoTurnSnapshot snap = slot == null ? null : slot.currentTurnUndo;
        if (snap == null || isBlank(toolName) || isBlank(args)) { return; }
        String lower = toolName.trim().toLowerCase(Locale.ROOT);
        if (!"write".equals(lower) && !"edit".equals(lower) && !"apply_patch".equals(lower)) { return; }
        ObjectNode obj = CliJson.parseObjectOrNull(args);
        if (obj == null) { return; }
        List<String> paths = new ArrayList<String>();
        String directPath = firstNonBlank(CliJson.getString(obj, "path"), CliJson.getString(obj, "file"));
        if (!isBlank(directPath)) { paths.add(directPath); }
        String patch = CliJson.getString(obj, "patch");
        if (!isBlank(patch)) {
            for (String line : patch.replace("\r", "").split("\n")) {
                if (line.startsWith("*** Update File: ") || line.startsWith("*** Add File: ") || line.startsWith("*** Delete File: ")) {
                    int colon = line.indexOf(':');
                    if (colon >= 0) {
                        String p = line.substring(colon + 1).trim();
                        if (!p.isEmpty()) { paths.add(p); }
                    }
                }
            }
        }
        for (String rel : paths) {
            try {
                Path resolved = workspacePath.resolve(rel).toAbsolutePath().normalize();
                if (!resolved.startsWith(workspacePath)) { continue; }
                String key = workspacePath.relativize(resolved).toString().replace('\\', '/');
                if (snap.backups.containsKey(key)) { continue; }
                if (Files.isRegularFile(resolved)) {
                    snap.backups.put(key, new TuiSessionSlot.FileBackup(true, Files.readAllBytes(resolved)));
                } else {
                    snap.backups.put(key, new TuiSessionSlot.FileBackup(false, new byte[0]));
                }
                String activeSid;
                synchronized (stateLock) { activeSid = slot.sessionId(); }
                if (!isBlank(activeSid) && !isBlank(snap.turnId)) {
                    turnCheckpointService.recordPreEditBackup(activeSid, snap.turnId, key);
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
    }

    private Map<String, Object> handleApprove(ObjectNode params) {
        if (params == null) { throw new IllegalArgumentException("approval payload is required"); }
        String approvalId = trimToNull(CliJson.getString(params, "approvalId"));
        String decision = firstNonBlank(trimToNull(CliJson.getString(params, "decision")), "reject").toLowerCase(Locale.ROOT);
        TuiSessionSlot ownerSlot = null;
        TuiSessionSlot.PendingApproval pending = null;
        if (approvalId != null) {
            for (TuiSessionSlot candidate : snapshotAllSlots()) {
                pending = candidate.pendingApprovals.remove(approvalId);
                if (pending != null) { ownerSlot = candidate; break; }
            }
        }
        if (pending == null) { throw new IllegalArgumentException("Unknown or already resolved approvalId: " + approvalId); }
        boolean approved = "allow".equals(decision) || "allow_once".equals(decision) || "always".equals(decision) || "allow_always".equals(decision);
        if ("always".equals(decision) || "allow_always".equals(decision)) { alwaysAllowedTools.add(pending.toolName); }
        pending.future.complete(new AcpToolApprovalDecorator.PermissionDecision(approved, decision));

        Map<String, Object> resolvedEvent = new LinkedHashMap<String, Object>();
        resolvedEvent.put("approvalId", approvalId);
        if (!isBlank(pending.callId)) { resolvedEvent.put("callId", pending.callId); }
        resolvedEvent.put("tool", pending.toolName);
        resolvedEvent.put("decision", decision);
        resolvedEvent.put("approved", Boolean.valueOf(approved));
        emitSlotEvent(ownerSlot, "approval.resolved", resolvedEvent);
        emitSessionsUpdated();

        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("approvalId", approvalId);
        result.put("approved", Boolean.valueOf(approved));
        result.put("decision", decision);
        return result;
    }

    private AcpToolApprovalDecorator.PermissionDecision requestToolApproval(String toolName,
                                                                            AgentToolCall call,
                                                                            Map<String, Object> rawInput) throws Exception {
        TuiSessionSlot slot = currentSlot();
        String normalizedTool = firstNonBlank(toolName, call == null ? null : call.getName(), "tool");
        if (alwaysAllowedTools.contains(normalizedTool)) {
            return new AcpToolApprovalDecorator.PermissionDecision(true, "allow_always");
        }
        String approvalId = "apr-" + UUID.randomUUID().toString().substring(0, 8);
        String callId = call == null ? null : call.getCallId();
        String commandText = buildSafeApprovalCommand(normalizedTool, call);
        CompletableFuture<AcpToolApprovalDecorator.PermissionDecision> future =
                new CompletableFuture<AcpToolApprovalDecorator.PermissionDecision>();
        TuiSessionSlot.PendingApproval pending = new TuiSessionSlot.PendingApproval(approvalId, callId, normalizedTool, commandText, future);
        slot.pendingApprovals.put(approvalId, pending);

        emitToolPhaseUpdate(slot, callId, "awaiting_approval", "Awaiting permission approval...");

        Map<String, Object> eventData = new LinkedHashMap<String, Object>();
        eventData.put("approvalId", approvalId);
        if (!isBlank(callId)) { eventData.put("callId", callId); }
        eventData.put("tool", normalizedTool);
        eventData.put("command", commandText);
        eventData.put("rawInput", rawInput);
        emitSlotEvent(slot, "approval.requested", eventData);
        emitSessionsUpdated();

        uiEventBus.publish(CliUiEvent.builder(CliUiEvent.Type.APPROVAL_REQUESTED)
                .title(normalizedTool).text(commandText).payload(eventData).build());

        long approvalWaitStartMs = System.currentTimeMillis();
        try {
            AcpToolApprovalDecorator.PermissionDecision decision = future.get();
            if (decision != null && decision.isApproved()) {
                if (!isBlank(callId)) { slot.toolStartTimes.put(callId, Long.valueOf(System.currentTimeMillis())); }
                emitToolPhaseUpdate(slot, callId, "running", "Approved · executing...");
            }
            return decision;
        } finally {
            slot.trajectoryLedger.recordApprovalWaitDuration(Math.max(0L, System.currentTimeMillis() - approvalWaitStartMs));
            slot.pendingApprovals.remove(approvalId);
            emitSessionsUpdated();
        }
    }

    private void cancelPendingApprovals(TuiSessionSlot slot, String reason) {
        if (slot == null) { return; }
        for (Map.Entry<String, TuiSessionSlot.PendingApproval> entry : new ArrayList<Map.Entry<String, TuiSessionSlot.PendingApproval>>(slot.pendingApprovals.entrySet())) {
            TuiSessionSlot.PendingApproval pending = slot.pendingApprovals.remove(entry.getKey());
            if (pending != null) { pending.future.complete(new AcpToolApprovalDecorator.PermissionDecision(false, reason)); }
        }
    }

    private void refreshCurrentOptions() {
        synchronized (stateLock) {
            CliResolvedProviderConfig resolved = providerConfigManager.resolve(
                    providerOverride,
                    protocolOverride,
                    modelOverride,
                    apiKeyOverride,
                    baseUrlOverride,
                    env,
                    properties
            );
            String storeDir = workspacePath.resolve(".ai4j").resolve("sessions").toString();
            int effectiveContextLimit = resolveActiveContextLimitLocked();
            int effectiveReserveTokens = Math.max(1024, (int) Math.round(effectiveContextLimit * (100 - autoCompactThresholdPercent) / 100.0));
            this.currentOptions = new CodeCommandOptions(
                    false,
                    CliUiMode.TUI,
                    resolved.getProvider(),
                    resolved.getProtocol(),
                    resolved.getModel(),
                    resolved.getApiKey(),
                    resolved.getBaseUrl(),
                    workspacePath.toString(),
                    null,
                    null,
                    null,
                    null,
                    0,
                    null,
                    null,
                    null,
                    Boolean.FALSE,
                    false,
                    null,
                    null,
                    null,
                    storeDir,
                    null,
                    configuredApprovalMode,
                    noSession,
                    true,
                    autoCompactEnabled,
                    effectiveContextLimit,
                    effectiveReserveTokens,
                    20000,
                    8192,
                    verbose
            ).withStream(true);
            syncCompactionOptionsToActiveSessionLocked();
        }
    }

    private void syncCompactionOptionsToActiveSessionLocked() {
        syncCompactionOptionsToSlotLocked(activeSlot);
        for (TuiSessionSlot bg : backgroundSlots.values()) {
            syncCompactionOptionsToSlotLocked(bg);
        }
    }

    private void syncCompactionOptionsToSlotLocked(TuiSessionSlot slot) {
        if (slot == null || slot.activeSession == null || slot.activeSession.getSession() == null) {
            return;
        }
        int effectiveContextLimit = resolveActiveContextLimitLocked();
        int effectiveReserveTokens = Math.max(1024, (int) Math.round(effectiveContextLimit * (100 - autoCompactThresholdPercent) / 100.0));
        slot.activeSession.getSession().updateCompactionOptions(
                autoCompactEnabled,
                effectiveContextLimit,
                effectiveReserveTokens,
                8192
        );
    }

    private CodingSessionManager ensureSessionManager() {
        synchronized (stateLock) {
            if (sessionManager == null) {
                sessionManager = createSessionManager(currentOptions);
            }
            return sessionManager;
        }
    }

    private CodingCliAgentFactory.PreparedCodingAgent ensurePreparedAgent() throws Exception {
        CompletableFuture<CodingCliAgentFactory.PreparedCodingAgent> future;
        boolean isOwner = false;
        CodeCommandOptions optionsSnapshot;
        long gen;
        synchronized (stateLock) {
            if (preparedAgent != null) {
                return preparedAgent;
            }
            if (prepareFuture != null) {
                future = prepareFuture;
                optionsSnapshot = null;
                gen = prepareGeneration;
            } else {
                future = new CompletableFuture<CodingCliAgentFactory.PreparedCodingAgent>();
                prepareFuture = future;
                isOwner = true;
                optionsSnapshot = currentOptions;
                gen = prepareGeneration;
            }
        }
        if (!isOwner) {
            try {
                return future.get();
            } catch (java.util.concurrent.ExecutionException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof Exception) {
                    throw (Exception) cause;
                }
                throw new RuntimeException(cause);
            }
        }
        try {
            CodingCliAgentFactory.PreparedCodingAgent built = buildPreparedAgent(optionsSnapshot);
            boolean stale = false;
            synchronized (stateLock) {
                if (prepareGeneration == gen && !closed.get()) {
                    preparedAgent = built;
                } else {
                    stale = true;
                }
                if (prepareFuture == future) {
                    prepareFuture = null;
                }
            }
            if (stale) {
                closePreparedAgentQuietly(built);
                IllegalStateException superseded = new IllegalStateException("Agent preparation superseded by configuration reset");
                future.completeExceptionally(superseded);
                throw superseded;
            }
            future.complete(built);
            return built;
        } catch (Exception ex) {
            synchronized (stateLock) {
                if (prepareFuture == future) {
                    prepareFuture = null;
                }
            }
            future.completeExceptionally(ex);
            throw ex;
        } catch (Error err) {
            synchronized (stateLock) {
                if (prepareFuture == future) {
                    prepareFuture = null;
                }
            }
            future.completeExceptionally(err);
            throw err;
        }
    }

    private CodingCliAgentFactory.PreparedCodingAgent buildPreparedAgent(CodeCommandOptions optionsSnapshot) throws Exception {
        TuiHostTools hostTools = new TuiHostTools(workspacePath, pluginManager, new TuiHostTools.HostCallbacks() {
                @Override
                public void onTodosUpdated(List<Map<String, Object>> todos) {
                    TuiSessionSlot slot = currentSlot();
                    CodingSessionManager mgr; ManagedCodingSession sess; String tid;
                    synchronized (stateLock) {
                        slot.activeTodos.clear();
                        if (todos != null) { slot.activeTodos.addAll(todos); }
                        mgr = sessionManager; sess = slot.activeSession; tid = slot.activeTurnId;
                    }
                    SessionTodoSupport.persistTodosSnapshot(mgr, sess, tid, todos, TuiHostTools.TOOL_TODO_WRITE);
                    emitSlotEvent(slot, "session.status", buildSessionSnapshotForSlot(slot));
                }

                @Override
                public String askUserQuestion(String callId, String question, List<String> options, boolean allowFreeform) throws Exception {
                    return TuiBridgeService.this.askUserQuestion(callId, question, options, allowFreeform);
                }

                @Override
                public String askUserA2uiForm(String callId, io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope surface, String fallbackQuestion) throws Exception {
                    TuiSessionSlot slot = currentSlot();
                    return a2uiBridge.isEnabled() && slot == activeSlot
                            ? a2uiBridge.askUserA2uiForm(callId, slot.activeTurnId, surface, fallbackQuestion)
                            : TuiBridgeService.this.askUserQuestion(callId, fallbackQuestion, Collections.<String>emptyList(), true);
                }

                @Override
                public boolean requestPluginCreateApproval(String pluginId, String summary, AgentToolCall call) throws Exception {
                    if (configuredApprovalMode == ApprovalMode.AUTO) {
                        return true;
                    }
                    Map<String, Object> raw = new LinkedHashMap<String, Object>();
                    raw.put("pluginId", pluginId);
                    raw.put("summary", summary);
                    AgentToolCall displayCall = AgentToolCall.builder()
                            .callId(call == null ? null : call.getCallId())
                            .name(TuiHostTools.TOOL_PLUGIN_CREATE)
                            .arguments("{\"command\":" + CliJson.toJson(summary) + "}")
                            .build();
                    AcpToolApprovalDecorator.PermissionDecision decision =
                            requestToolApproval(TuiHostTools.TOOL_PLUGIN_CREATE, displayCall, raw);
                    return decision != null && decision.isApproved();
                }

                @Override
                public void onPluginsMutated() {
                    notifyPluginsUpdated();
                }

                @Override
                public PtcCodeRunner.ToolDispatcher ptcToolDispatcher() {
                    return createPtcToolDispatcher();
                }

                @Override
                public BackgroundJobManager backgroundJobManager() {
                    return backgroundJobManager;
                }

                @Override
                public WebToolsExecutor webToolsExecutor() {
                    return webToolsExecutor;
                }

                @Override
                public WorktreeToolsExecutor worktreeToolsExecutor() {
                    return worktreeToolsExecutor;
                }

                @Override
                public HarnessControlPlaneService harnessControlPlane() {
                    return harnessControlPlane;
                }

                @Override
                public HarnessRuntimeOrchestrator harnessOrchestrator() {
                    return harnessOrchestrator;
                }

                @Override
                public TeamTaskBoardService teamTaskBoard() {
                    return teamTaskBoard;
                }

                @Override
                public void onImageRead(Map<String, Object> imagePart) {
                    if (imagePart == null) return;
                    TuiSessionSlot slot = currentSlot();
                    List<Map<String, Object>> next = new ArrayList<Map<String, Object>>(slot.activeTurnImageParts);
                    next.add(imagePart);
                    slot.activeTurnImageParts = next;
                    Map<String, Object> mediaEvent = new LinkedHashMap<String, Object>();
                    if (!isBlank(slot.activeTurnId)) {
                        mediaEvent.put("turnId", slot.activeTurnId);
                    }
                    mediaEvent.put("id", "img-" + System.currentTimeMillis() + "-" + next.size());
                    mediaEvent.put("kind", "image");
                    mediaEvent.put("name", imagePart.get("name") == null ? "image" : String.valueOf(imagePart.get("name")));
                    mediaEvent.put("path", imagePart.get("path") == null ? "" : String.valueOf(imagePart.get("path")));
                    mediaEvent.put("mimeType", imagePart.get("mime_type") == null ? "image/png" : String.valueOf(imagePart.get("mime_type")));
                    if (imagePart.get("sizeBytes") != null) {
                        mediaEvent.put("sizeBytes", imagePart.get("sizeBytes"));
                    }
                    boolean inWs = Boolean.TRUE.equals(imagePart.get("inWorkspace"));
                    if (!inWs && imagePart.get("image_url") != null) {
                        mediaEvent.put("dataUrl", String.valueOf(imagePart.get("image_url")));
                    }
                    emitSlotEvent(slot, "turn.media", mediaEvent);
                }

                @Override
                public void onDeliverablePresented(Map<String, Object> deliverable) {
                    registerDeliverable(deliverable);
                }

                @Override
                public Map<String, Object> onExitPlanMode(String plan, String summary, AgentToolCall call) throws Exception {
                    // Automatically publish the plan as a deliverable so Right DockKit opens it for review
                    Map<String, Object> planCard = new LinkedHashMap<String, Object>();
                    planCard.put("id", "plan-" + System.currentTimeMillis());
                    planCard.put("title", firstNonBlank(summary, "Implementation Plan"));
                    planCard.put("kind", "plan");
                    planCard.put("summary", firstNonBlank(summary, "Submitted plan awaiting approval"));
                    planCard.put("content", plan == null ? "" : plan);
                    planCard.put("createdAtMs", Long.valueOf(System.currentTimeMillis()));
                    onDeliverablePresented(planCard);

                    boolean approved = true;
                    String feedback = "";
                    if (configuredApprovalMode != ApprovalMode.AUTO) {
                        String question = "Plan ready for review: " + firstNonBlank(summary, "Approve and begin execution?")
                                + "\n(Full plan opened in Right Preview Dock)";
                        String ans = TuiBridgeService.this.askUserQuestion(
                                call == null ? null : call.getCallId(),
                                question,
                                Arrays.asList("Approve & Execute", "Keep Planning (Revise)"),
                                true
                        );
                        if (ans != null) {
                            String lower = ans.trim().toLowerCase(Locale.ROOT);
                            if (lower.startsWith("keep") || lower.contains("revise") || lower.contains("reject") || lower.contains("修改") || lower.contains("继续规划")) {
                                approved = false;
                                feedback = ans.trim();
                            } else if (!lower.isEmpty() && !lower.startsWith("approve") && !lower.contains("批准")) {
                                // Freeform feedback -> keep planning with user feedback
                                approved = false;
                                feedback = ans.trim();
                            }
                        }
                    }
                    if (approved) {
                        synchronized (stateLock) {
                            activePlanMode = false;
                        }
                        emitEvent("session.status", buildSessionSnapshot());
                    }
                    Map<String, Object> out = new LinkedHashMap<String, Object>();
                    out.put("approved", Boolean.valueOf(approved));
                    out.put("planMode", Boolean.valueOf(activePlanMode));
                    if (!feedback.isEmpty()) {
                        out.put("feedback", feedback);
                    }
                    out.put("deliverableId", planCard.get("id"));
                    return out;
                }

                @Override
                public String buildParentContextSummary() {
                    TuiSessionSlot slot = currentSlot();
                    Map<String, Object> snap = buildSessionSnapshotForSlot(slot);
                    StringBuilder sb = new StringBuilder();
                    sb.append("Workspace: ").append(snap.get("workspaceName"))
                            .append(" | Preset: ").append(snap.get("mode"))
                            .append(" | PlanMode: ").append(snap.get("planMode")).append("\n");
                    Map<String, Object> goal = harnessControlPlane.getActiveGoal();
                    if (goal != null && !goal.isEmpty() && goal.get("title") != null) {
                        sb.append("Active Goal: ").append(goal.get("title")).append("\n");
                    }
                    if (!slot.activeTodos.isEmpty()) {
                        sb.append("Current Todos: ").append(CliJson.toJson(slot.activeTodos)).append("\n");
                    }
                    return sb.toString();
                }

                @Override
                public Map<String, Object> inspectRuntime(String section) {
                    String sec = section == null ? "all" : section.trim().toLowerCase(Locale.ROOT);
                    Map<String, Object> out = new LinkedHashMap<String, Object>();
                    if ("all".equals(sec) || "mode".equals(sec)) {
                        out.put("mode", activeMode);
                        out.put("planMode", Boolean.valueOf(activePlanMode));
                        out.put("model", currentOptions == null ? null : currentOptions.getModel());
                        out.put("protocol", currentOptions == null || currentOptions.getProtocol() == null ? "chat" : currentOptions.getProtocol().getValue());
                    }
                    if ("all".equals(sec) || "plugins".equals(sec)) {
                        out.put("plugins", pluginManager.listInstalledSnapshots());
                        out.put("guiBundles", pluginManager.listActiveGuiBundles());
                    }
                    if ("all".equals(sec) || "skills".equals(sec)) {
                        out.put("skills", discoverAvailableSkills());
                    }
                    if ("all".equals(sec) || "jobs".equals(sec)) {
                        out.put("jobs", backgroundJobManager.snapshot());
                    }
                    if ("all".equals(sec) || "runtimes".equals(sec)) {
                        out.put("runtimes", harnessOrchestrator.listRuntimeInstances());
                    }
                    if ("all".equals(sec) || "settings".equals(sec)) {
                        out.put("settings", handleGetSettings());
                        out.put("webConfig", webToolsExecutor.describeConfig());
                    }
                    if ("all".equals(sec) || "mcp".equals(sec)) {
                        out.put("mcp", buildMcpGatewaySnapshot());
                    }
                    return out;
                }

                @Override
                public Map<String, Object> listMcpGatewayTools(String server, String query) {
                    CliMcpRuntimeManager mcp = resolveLiveMcpRuntime();
                    Map<String, Object> out = new LinkedHashMap<String, Object>();
                    out.put("mode", activeMcpToolMode);
                    out.put("servers", buildWorkspaceMcpServerList());
                    out.put("tools", mcp == null
                            ? Collections.<Map<String, Object>>emptyList()
                            : mcp.listServerTools(server, query));
                    return out;
                }

                @Override
                public String callMcpGatewayTool(String server, String tool, Object arguments) throws Exception {
                    CliMcpRuntimeManager mcp = resolveLiveMcpRuntime();
                    if (mcp == null) {
                        throw new IllegalStateException("No MCP servers are configured or connected in this workspace");
                    }
                    return mcp.callServerTool(server, tool, arguments);
                }
            });

            CodingCliAgentFactory factory = agentFactorySupplier.create(
                    new AcpToolApprovalDecorator.PermissionGateway() {
                        @Override
                        public AcpToolApprovalDecorator.PermissionDecision requestApproval(String toolName,
                                                                                           AgentToolCall call,
                                                                                           Map<String, Object> rawInput) throws Exception {
                            return requestToolApproval(toolName, call, rawInput);
                        }
                    },
                    new Supplier<String>() {
                        @Override
                        public String get() {
                            if (suppressReasoningForCompaction.get()) {
                                return "off";
                            }
                            synchronized (stateLock) {
                                return activeReasoningEffort;
                            }
                        }
                    },
                    new RpcAgentFactory.ToolLifecycleListener() {
                        @Override
                        public void onToolCompletedEarly(String toolName, AgentToolCall call, String output, boolean failed) {
                            TuiSessionSlot slot = currentSlot();
                            String turnId = slot.activeTurnId;
                            String callId = call == null ? null : call.getCallId();
                            if (!isBlank(turnId) && !isBlank(callId)) {
                                slot.earlyFinishedCallIds.add(callId);
                                emitToolFinishedEvent(slot, turnId, null, call, output, failed);
                            }
                        }
                    },
                    composeToolRegistries(
                            hostTools.createToolRegistry(),
                            harnessControlPlane.getToolRegistry(),
                            harnessOrchestrator.createToolRegistry(),
                            knowledgeSessionBinder.createToolRegistry(this::currentSessionIdForKnowledge)
                    ),
                    composeToolExecutors(
                            hostTools.createToolExecutor(),
                            harnessControlPlane.getToolExecutor(),
                            harnessOrchestrator.createToolExecutor(),
                            knowledgeSessionBinder.createToolExecutor(this::currentSessionIdForKnowledge, this::emitEvent)
                    )
            );
            if (factory instanceof RpcAgentFactory) {
                RpcAgentFactory rpcFactory = (RpcAgentFactory) factory;
                rpcFactory.setModeSupplier(new Supplier<String>() {
                    @Override
                    public String get() {
                        synchronized (stateLock) {
                            return activeMode;
                        }
                    }
                });
                rpcFactory.setPlanModeSupplier(new Supplier<Boolean>() {
                    @Override
                    public Boolean get() {
                        synchronized (stateLock) {
                            return Boolean.valueOf(activePlanMode);
                        }
                    }
                });
                rpcFactory.setApprovalModeSupplier(new Supplier<ApprovalMode>() {
                    @Override
                    public ApprovalMode get() {
                        return configuredApprovalMode;
                    }
                });
                rpcFactory.setWebSearchModeSupplier(new Supplier<String>() {
                    @Override
                    public String get() {
                        return webToolsExecutor.getSearchMode();
                    }
                });
                rpcFactory.setToolResultPruner(toolResultPruner);
                rpcFactory.setBackgroundJobManager(backgroundJobManager);
                rpcFactory.setDocumentParserService(documentParserService);
                rpcFactory.setSecretMaskingService(secretMaskingService);
                rpcFactory.setHostToolsBridge(hostTools);
                rpcFactory.setKnowledgeToolsActiveSupplier(() -> Boolean.valueOf(knowledgeSessionBinder.isToolAutoActive(currentSessionIdForKnowledge())));
                rpcFactory.setHarnessExpandedSupplier(() -> Boolean.valueOf(harnessControlPlane.isProgressiveHarnessExpanded()));
                rpcFactory.setExtraReadableRootsSupplier(new Supplier<java.util.Collection<Path>>() {
                    @Override
                    public java.util.Collection<Path> get() {
                        return extraReadableRoots;
                    }
                });
                rpcFactory.setAttachedFoldersSupplier(new Supplier<List<WorkspaceFolder>>() {
                    @Override
                    public List<WorkspaceFolder> get() {
                        return additionalFolders;
                    }
                });
                rpcFactory.setActiveModelModalitiesSupplier(new Supplier<List<String>>() {
                    @Override
                    public List<String> get() {
                        synchronized (stateLock) {
                            String m = currentOptions == null ? null : trimToNull(currentOptions.getModel());
                            Map<String, Object> cap = lookupModelCatalog(m);
                            if (cap != null && cap.get("inputModalities") instanceof List) {
                                @SuppressWarnings("unchecked")
                                List<String> mods = (List<String>) cap.get("inputModalities");
                                if (!mods.isEmpty()) {
                                    return new ArrayList<String>(mods);
                                }
                            }
                            return Collections.singletonList("text");
                        }
                    }
                });
                rpcFactory.setTurnImagePartsSupplier(new Supplier<List<Map<String, Object>>>() {
                    @Override
                    public List<Map<String, Object>> get() {
                        return currentSlot().activeTurnImageParts;
                    }
                });
                rpcFactory.setRetryPolicySupplier(new Supplier<RpcAgentFactory.RetryPolicy>() {
                    @Override
                    public RpcAgentFactory.RetryPolicy get() {
                        return new RpcAgentFactory.RetryPolicy(
                                settingsStore.getBoolean("agent", "retryEnabled", true),
                                settingsStore.getInt("agent", "maxRetries", 4),
                                settingsStore.getInt("agent", "retryInitialDelayMs", 1000),
                                settingsStore.getInt("agent", "retryMaxDelayMs", 15000),
                                settingsStore.getBoolean("agent", "retryMidStream", true)
                        );
                    }
                });
                rpcFactory.setTeamCollaborationSupplier(() -> Boolean.valueOf(teamTaskBoard.isEnabled()));
                rpcFactory.setMcpToolModeSupplier(() -> activeMcpToolMode);
                rpcFactory.setShellProfileSupplier(() -> settingsStore.getString("shell", "profile", "auto"));
                rpcFactory.setA2uiPromptSupplier(() -> a2uiBridge.isEnabled() ? a2uiBridge.buildStaticExpressPrompt() : null);
                rpcFactory.setOutputStyleSupplier(() -> activeOutputStyle);
                rpcFactory.setHarnessContextSupplier(new Supplier<String>() {
                    @Override
                    public String get() {
                        String harnessWarmup = harnessControlPlane.buildCompactContextWarmup(harnessOrchestrator.listRuntimeInstances());
                        String memoryIndex = dualScopeMemoryService.buildSessionContextExcerpt(8000);
                        if (isBlank(memoryIndex)) {
                            return harnessWarmup;
                        }
                        if (isBlank(harnessWarmup)) {
                            return memoryIndex;
                        }
                        return harnessWarmup + "\n\n" + memoryIndex;
                    }
                });
                rpcFactory.setPromptBudgetListener(new RpcAgentFactory.PromptBudgetListener() {
                    @Override
                    public void onPromptBudgetMeasured(int systemPromptTokens, int toolDefTokens) {
                        currentSlot().trajectoryLedger.recordPromptTokenBreakdown(systemPromptTokens, toolDefTokens);
                    }
                });
            }
            CodingCliAgentFactory.PreparedCodingAgent built = factory.prepare(optionsSnapshot, null, null);
            if (built != null && built.getMcpRuntimeManager() != null) {
                liveMcpRuntimeManager = built.getMcpRuntimeManager();
            }
            return built;
    }

    private PtcCodeRunner.ToolDispatcher createPtcToolDispatcher() {
        return new PtcCodeRunner.ToolDispatcher() {
            @Override
            public List<Map<String, Object>> listAvailableTools() {
                ManagedCodingSession sess;
                synchronized (stateLock) {
                    sess = currentSlot().activeSession;
                }
                List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
                if (sess == null || sess.getSession() == null || sess.getSession().getDelegate() == null
                        || sess.getSession().getDelegate().getContext() == null
                        || sess.getSession().getDelegate().getContext().getToolRegistry() == null) {
                    return out;
                }
                List<Object> tools = sess.getSession().getDelegate().getContext().getToolRegistry().getTools();
                if (tools == null) {
                    return out;
                }
                for (Object item : tools) {
                    if (item instanceof io.github.lnyocly.ai4j.platform.openai.tool.Tool) {
                        io.github.lnyocly.ai4j.platform.openai.tool.Tool.Function fn =
                                ((io.github.lnyocly.ai4j.platform.openai.tool.Tool) item).getFunction();
                        if (fn != null && !isBlank(fn.getName()) && !TuiHostTools.TOOL_RUN_CODE.equals(fn.getName())) {
                            Map<String, Object> m = new LinkedHashMap<String, Object>();
                            m.put("name", fn.getName());
                            m.put("description", fn.getDescription() == null ? "" : fn.getDescription());
                            out.add(m);
                        }
                    }
                }
                return out;
            }

            @Override
            public String invokeTool(String toolName, String argumentsJson) throws Exception {
                if (TuiHostTools.TOOL_RUN_CODE.equals(toolName)) {
                    throw new IllegalArgumentException("Nested run_code invocation is not allowed");
                }
                ManagedCodingSession sess;
                synchronized (stateLock) {
                    sess = currentSlot().activeSession;
                }
                if (sess == null || sess.getSession() == null || sess.getSession().getDelegate() == null
                        || sess.getSession().getDelegate().getContext() == null
                        || sess.getSession().getDelegate().getContext().getToolExecutor() == null) {
                    throw new IllegalStateException("No active coding session tool executor available");
                }
                AgentToolCall call = AgentToolCall.builder()
                        .callId("ptc-" + UUID.randomUUID().toString().substring(0, 8))
                        .name(toolName)
                        .arguments(argumentsJson == null ? "{}" : argumentsJson)
                        .build();
                return sess.getSession().getDelegate().getContext().getToolExecutor().execute(call);
            }
        };
    }

    private CodingSessionManager createSessionManager(CodeCommandOptions options) {
        if (options != null && options.isNoSession()) {
            Path dir = workspacePath.resolve(".ai4j").resolve("memory-sessions");
            return new DefaultCodingSessionManager(
                    new InMemoryCodingSessionStore(dir),
                    new InMemorySessionEventStore()
            );
        }
        Path dir = options == null || isBlank(options.getSessionStoreDir())
                ? workspacePath.resolve(".ai4j").resolve("sessions")
                : Paths.get(options.getSessionStoreDir());
        return new DefaultCodingSessionManager(
                new FileCodingSessionStore(dir),
                new FileSessionEventStore(dir.resolve("events"))
        );
    }

    private void resetPreparedRuntimeLocked() {
        prepareGeneration++;
        prepareFuture = null;
        closeSessionLocked(activeSlot);
        if (preparedAgent != null) {
            closePreparedAgentQuietly(preparedAgent);
            preparedAgent = null;
        }
    }

    private void closePreparedAgentQuietly(CodingCliAgentFactory.PreparedCodingAgent agent) {
        if (agent == null) {
            return;
        }
        CliMcpRuntimeManager mcp = agent.getMcpRuntimeManager();
        if (mcp != null) {
            if (liveMcpRuntimeManager == mcp) {
                liveMcpRuntimeManager = null;
            }
            try {
                mcp.close();
            } catch (Exception ignored) {
            }
        }
    }

    private CliMcpRuntimeManager resolveLiveMcpRuntime() {
        CliMcpRuntimeManager mcp = liveMcpRuntimeManager;
        if (mcp != null) {
            return mcp;
        }
        synchronized (stateLock) {
            if (preparedAgent != null && preparedAgent.getMcpRuntimeManager() != null) {
                return preparedAgent.getMcpRuntimeManager();
            }
        }
        return null;
    }

    public Map<String, Object> buildMcpGatewaySnapshot() {
        Map<String, Object> globalSnap = CliSharedMcpGateway.getGlobal().snapshot();
        Map<String, Map<String, Object>> poolByName = new LinkedHashMap<String, Map<String, Object>>();
        Object rawPoolServers = globalSnap.get("servers");
        if (rawPoolServers instanceof List) {
            for (Object item : (List<?>) rawPoolServers) {
                if (item instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> m = (Map<String, Object>) item;
                    Object n = m.get("name");
                    if (n != null) {
                        poolByName.put(String.valueOf(n), m);
                    }
                }
            }
        }

        CliResolvedMcpConfig resolved = mcpConfigManager.resolve(null);
        CliMcpRuntimeManager live = resolveLiveMcpRuntime();
        Map<String, CliMcpStatusSnapshot> liveByName = new LinkedHashMap<String, CliMcpStatusSnapshot>();
        if (live != null && live.getStatuses() != null) {
            for (CliMcpStatusSnapshot s : live.getStatuses()) {
                if (s != null && !isBlank(s.getServerName())) {
                    liveByName.put(s.getServerName(), s);
                }
            }
        }

        List<Map<String, Object>> workspaceServers = new ArrayList<Map<String, Object>>();
        int wsConnectedCount = 0;
        int wsEnabledCount = 0;
        for (CliResolvedMcpServer srv : resolved.getServers().values()) {
            String name = srv.getName();
            boolean enabled = srv.isWorkspaceEnabled();
            if (enabled) {
                wsEnabledCount++;
            }
            CliMcpStatusSnapshot liveStat = liveByName.get(name);
            Map<String, Object> poolStat = poolByName.get(name);
            boolean connected = enabled && liveStat != null && CliMcpRuntimeManager.STATE_CONNECTED.equals(liveStat.getState());
            if (!connected && enabled && liveStat == null && poolStat != null && Boolean.TRUE.equals(poolStat.get("connected"))) {
                connected = true;
            }
            if (connected) {
                wsConnectedCount++;
            }
            String state;
            if (!enabled) {
                state = CliMcpRuntimeManager.STATE_DISABLED;
            } else if (liveStat != null) {
                state = liveStat.getState();
            } else if (connected) {
                state = CliMcpRuntimeManager.STATE_CONNECTED;
            } else if (poolStat != null && Boolean.TRUE.equals(poolStat.get("circuitOpen"))) {
                state = CliMcpRuntimeManager.STATE_ERROR;
            } else {
                state = "idle";
            }
            int toolCount = liveStat != null
                    ? liveStat.getToolCount()
                    : (poolStat != null && poolStat.get("toolCount") instanceof Number
                    ? ((Number) poolStat.get("toolCount")).intValue() : 0);
            boolean circuitOpen = poolStat != null && Boolean.TRUE.equals(poolStat.get("circuitOpen"));
            long retryAfterMs = (poolStat != null && poolStat.get("retryAfterMs") instanceof Number)
                    ? ((Number) poolStat.get("retryAfterMs")).longValue() : 0L;
            // Always prefer real-time underlying error from CliSharedMcpGateway over stale circuit countdown strings
            String error = (poolStat != null && poolStat.get("lastError") != null && !String.valueOf(poolStat.get("lastError")).trim().isEmpty())
                    ? String.valueOf(poolStat.get("lastError"))
                    : (liveStat != null && !isBlank(liveStat.getErrorSummary()) ? liveStat.getErrorSummary() : null);

            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("name", name);
            row.put("transport", firstNonBlank(srv.getTransportType(), "unknown"));
            row.put("enabled", Boolean.valueOf(enabled));
            row.put("connected", Boolean.valueOf(connected));
            row.put("state", state);
            row.put("toolCount", Integer.valueOf(enabled ? toolCount : 0));
            row.put("circuitOpen", Boolean.valueOf(circuitOpen));
            if (circuitOpen && retryAfterMs > 0L) {
                row.put("retryAfterMs", Long.valueOf(retryAfterMs));
            }
            if (!isBlank(error) && enabled && !connected) {
                row.put("lastError", error);
            }
            CliMcpServerDefinition def = srv.getDefinition();
            if (def != null) {
                if (!isBlank(def.getUrl())) {
                    row.put("url", def.getUrl());
                }
                if (!isBlank(def.getCommand())) {
                    row.put("command", def.getCommand());
                }
                if (def.getArgs() != null && !def.getArgs().isEmpty()) {
                    row.put("args", new ArrayList<String>(def.getArgs()));
                }
            }
            if (connected && live != null) {
                List<Map<String, Object>> tools = live.listServerTools(name, null);
                List<String> toolNames = new ArrayList<String>(tools.size());
                for (Map<String, Object> t : tools) {
                    if (t.get("name") != null) {
                        toolNames.add(String.valueOf(t.get("name")));
                    }
                }
                row.put("tools", toolNames);
            }
            workspaceServers.add(row);
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("toolMode", activeMcpToolMode);
        out.put("cachePreserving", Boolean.valueOf(!"eager".equalsIgnoreCase(activeMcpToolMode)));
        out.put("workspacePath", workspacePath.toString());
        out.put("pooledServers", globalSnap.get("pooledServers"));
        out.put("connectedCount", Integer.valueOf(wsConnectedCount));
        out.put("enabledCount", Integer.valueOf(wsEnabledCount));
        out.put("circuitOpenCount", globalSnap.get("circuitOpenCount"));
        out.put("reuseHits", globalSnap.get("reuseHits"));
        out.put("servers", workspaceServers);
        return out;
    }

    private List<Map<String, Object>> buildWorkspaceMcpServerList() {
        Object raw = buildMcpGatewaySnapshot().get("servers");
        if (raw instanceof List) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> list = (List<Map<String, Object>>) raw;
            return list;
        }
        return Collections.emptyList();
    }

    public Map<String, Object> toggleMcpServer(String serverName, boolean enabled) throws IOException {
        String cleanName = trimToNull(serverName);
        if (isBlank(cleanName)) {
            throw new IllegalArgumentException("server name is required");
        }
        CliWorkspaceConfig wsCfg = mcpConfigManager.loadWorkspaceConfig();
        List<String> current = wsCfg.getEnabledMcpServers() == null
                ? new ArrayList<String>()
                : new ArrayList<String>(wsCfg.getEnabledMcpServers());
        if (enabled) {
            if (!current.contains(cleanName)) {
                current.add(cleanName);
            }
        } else {
            current.remove(cleanName);
        }
        wsCfg.setEnabledMcpServers(current);
        mcpConfigManager.saveWorkspaceConfig(wsCfg);

        // Hot-refresh workspace MCP runtime in-place (reusing CliSharedMcpGateway 0ms pool)
        // WITHOUT closing activeSession or altering top-level tools in gateway mode -> 0 KV cache bust!
        refreshLiveMcpRuntimeInPlace();

        Map<String, Object> snap = buildMcpGatewaySnapshot();
        emitEvent("mcp.updated", snap);
        emitEvent("session.status", buildSessionSnapshot());
        return snap;
    }

    public Map<String, Object> resetAndReconnectMcpGateway() {
        CliSharedMcpGateway.getGlobal().resetCircuitBreakers();
        refreshLiveMcpRuntimeInPlace();
        Map<String, Object> snap = buildMcpGatewaySnapshot();
        emitEvent("mcp.updated", snap);
        emitEvent("session.status", buildSessionSnapshot());
        return snap;
    }

    public Map<String, Object> setMcpToolMode(String mode) {
        String normalized = "eager".equalsIgnoreCase(trimToNull(mode)) ? "eager" : "gateway";
        this.activeMcpToolMode = normalized;
        settingsStore.updateSection("mcp", Collections.<String, Object>singletonMap("toolMode", normalized));
        Map<String, Object> snap = buildMcpGatewaySnapshot();
        emitEvent("mcp.updated", snap);
        emitEvent("session.status", buildSessionSnapshot());
        return snap;
    }

    public Map<String, Object> saveMcpServer(ObjectNode body) throws IOException {
        if (body == null) {
            throw new IllegalArgumentException("MCP server payload is required");
        }
        CliMcpConfig globalCfg = mcpConfigManager.loadGlobalConfig();
        Map<String, CliMcpServerDefinition> serversMap = globalCfg.getMcpServers();
        if (serversMap == null) {
            serversMap = new LinkedHashMap<String, CliMcpServerDefinition>();
            globalCfg.setMcpServers(serversMap);
        }
        List<String> touchedNames = new ArrayList<String>();
        boolean enableInWorkspace = !body.has("enabled") || body.get("enabled").asBoolean(true);

        String rawJsonImport = trimToNull(CliJson.getString(body, "json"));
        if (!isBlank(rawJsonImport)) {
            ObjectNode parsed = CliJson.parseObjectOrNull(rawJsonImport);
            if (parsed == null) {
                throw new IllegalArgumentException("Invalid JSON payload for MCP import");
            }
            ObjectNode rootMap = parsed.has("mcpServers") && parsed.get("mcpServers").isObject()
                    ? (ObjectNode) parsed.get("mcpServers")
                    : parsed;
            java.util.Iterator<Map.Entry<String, JsonNode>> it = rootMap.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> entry = it.next();
                String sName = trimToNull(entry.getKey());
                if (isBlank(sName) || entry.getValue() == null || !entry.getValue().isObject()) {
                    continue;
                }
                CliMcpServerDefinition def = parseMcpServerDefinition((ObjectNode) entry.getValue());
                serversMap.put(sName, def);
                touchedNames.add(sName);
                CliSharedMcpGateway.getGlobal().invalidateServer(sName);
            }
            if (touchedNames.isEmpty()) {
                throw new IllegalArgumentException("No valid MCP server definitions found in JSON");
            }
        } else {
            String sName = trimToNull(CliJson.getString(body, "name"));
            if (isBlank(sName)) {
                throw new IllegalArgumentException("MCP server name is required");
            }
            CliMcpServerDefinition def = parseMcpServerDefinition(body);
            serversMap.put(sName, def);
            touchedNames.add(sName);
            CliSharedMcpGateway.getGlobal().invalidateServer(sName);
        }

        mcpConfigManager.saveGlobalConfig(globalCfg);
        if (enableInWorkspace) {
            CliWorkspaceConfig wsCfg = mcpConfigManager.loadWorkspaceConfig();
            List<String> enabledList = wsCfg.getEnabledMcpServers() == null
                    ? new ArrayList<String>()
                    : new ArrayList<String>(wsCfg.getEnabledMcpServers());
            for (String n : touchedNames) {
                if (!enabledList.contains(n)) {
                    enabledList.add(n);
                }
            }
            wsCfg.setEnabledMcpServers(enabledList);
            mcpConfigManager.saveWorkspaceConfig(wsCfg);
        }
        refreshLiveMcpRuntimeInPlace();
        Map<String, Object> snap = buildMcpGatewaySnapshot();
        emitEvent("mcp.updated", snap);
        emitEvent("session.status", buildSessionSnapshot());
        return snap;
    }

    public Map<String, Object> deleteMcpServer(String serverName) throws IOException {
        String cleanName = trimToNull(serverName);
        if (isBlank(cleanName)) {
            throw new IllegalArgumentException("server name is required");
        }
        CliMcpConfig globalCfg = mcpConfigManager.loadGlobalConfig();
        if (globalCfg.getMcpServers() != null) {
            globalCfg.getMcpServers().remove(cleanName);
            mcpConfigManager.saveGlobalConfig(globalCfg);
        }
        CliWorkspaceConfig wsCfg = mcpConfigManager.loadWorkspaceConfig();
        if (wsCfg.getEnabledMcpServers() != null && wsCfg.getEnabledMcpServers().contains(cleanName)) {
            List<String> next = new ArrayList<String>(wsCfg.getEnabledMcpServers());
            next.remove(cleanName);
            wsCfg.setEnabledMcpServers(next);
            mcpConfigManager.saveWorkspaceConfig(wsCfg);
        }
        CliSharedMcpGateway.getGlobal().invalidateServer(cleanName);
        refreshLiveMcpRuntimeInPlace();
        Map<String, Object> snap = buildMcpGatewaySnapshot();
        emitEvent("mcp.updated", snap);
        emitEvent("session.status", buildSessionSnapshot());
        return snap;
    }

    private static CliMcpServerDefinition parseMcpServerDefinition(ObjectNode node) {
        String type = trimToNull(CliJson.getString(node, "type"));
        if (isBlank(type)) {
            type = trimToNull(CliJson.getString(node, "transport"));
        }
        String url = trimToNull(CliJson.getString(node, "url"));
        String command = trimToNull(CliJson.getString(node, "command"));
        if (isBlank(type)) {
            type = !isBlank(url) ? "streamable_http" : "stdio";
        }
        List<String> args = new ArrayList<String>();
        if (node.has("args")) {
            JsonNode argsNode = node.get("args");
            if (argsNode.isArray()) {
                for (JsonNode item : argsNode) {
                    if (item != null && !item.isNull()) {
                        args.add(item.asText());
                    }
                }
            } else if (argsNode.isTextual() && !argsNode.asText().trim().isEmpty()) {
                for (String tok : argsNode.asText().trim().split("\\s+")) {
                    if (!tok.isEmpty()) {
                        args.add(tok);
                    }
                }
            }
        }
        Map<String, String> envMap = parseStringMapField(node, "env");
        Map<String, String> headersMap = parseStringMapField(node, "headers");
        if ("stdio".equalsIgnoreCase(type)) {
            if (isBlank(command)) {
                throw new IllegalArgumentException("stdio MCP server requires 'command'");
            }
            return CliMcpServerDefinition.builder()
                    .type("stdio")
                    .command(command)
                    .args(args.isEmpty() ? null : args)
                    .env(envMap.isEmpty() ? null : envMap)
                    .build();
        }
        if (isBlank(url)) {
            throw new IllegalArgumentException(type + " MCP server requires 'url'");
        }
        return CliMcpServerDefinition.builder()
                .type(type.toLowerCase(Locale.ROOT))
                .url(url)
                .headers(headersMap.isEmpty() ? null : headersMap)
                .build();
    }

    private static Map<String, String> parseStringMapField(ObjectNode node, String field) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (node == null || !node.has(field) || !node.get(field).isObject()) {
            return out;
        }
        java.util.Iterator<Map.Entry<String, JsonNode>> it = node.get(field).fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            if (e.getKey() != null && !e.getKey().trim().isEmpty() && e.getValue() != null && !e.getValue().isNull()) {
                out.put(e.getKey().trim(), e.getValue().asText());
            }
        }
        return out;
    }

    private void refreshLiveMcpRuntimeInPlace() {
        CliMcpRuntimeManager prev = liveMcpRuntimeManager;
        CliMcpRuntimeManager next = CliMcpRuntimeManager.initialize(workspacePath, null);
        liveMcpRuntimeManager = next;
        if (prev != null && prev != next) {
            // Safe to close: NonOwningSessionProxy keeps pooled CliSharedMcpGateway connections alive!
            try {
                prev.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void closeSessionLocked(TuiSessionSlot slot) {
        if (slot == null) { return; }
        if (slot == activeSlot) {
            a2uiBridge.expirePendingBlockingSurfaces("Session closed");
            a2uiBridge.archiveActiveSurfaces("session_closed");
        }
        slot.closeManagedSessionQuietly();
    }

    private int computeContextTokensLocked(TuiSessionSlot slot) {
        if (slot == null) { return 0; }
        if (slot.activeSession != null && slot.activeSession.getSession() != null) {
            try {
                CodingSessionSnapshot snap = slot.activeSession.getSession().snapshot();
                if (snap != null) {
                    slot.lastContextTokens = Math.max(0, snap.getEstimatedContextTokens());
                }
            } catch (Exception ignored) {
            }
        }
        return slot.lastContextTokens;
    }

    private List<Map<String, Object>> snapshotModifiedFilesLocked(TuiSessionSlot slot) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (slot == null) { return list; }
        for (TuiSessionSlot.FileChangeStats stats : slot.modifiedFiles.values()) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("path", stats.path);
            item.put("added", Integer.valueOf(stats.added));
            item.put("removed", Integer.valueOf(stats.removed));
            list.add(item);
        }
        return list;
    }

    private List<Map<String, Object>> snapshotMcpServersLocked() {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        CliMcpRuntimeManager mcp = liveMcpRuntimeManager != null
                ? liveMcpRuntimeManager
                : (preparedAgent == null ? null : preparedAgent.getMcpRuntimeManager());
        if (mcp == null) {
            return list;
        }
        List<CliMcpStatusSnapshot> statuses = mcp.getStatuses();
        if (statuses == null) {
            return list;
        }
        for (CliMcpStatusSnapshot server : statuses) {
            if (server == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("name", server.getServerName());
            item.put("connected", Boolean.valueOf(CliMcpRuntimeManager.STATE_CONNECTED.equals(server.getState())));
            item.put("enabled", Boolean.valueOf(server.isWorkspaceEnabled()));
            item.put("state", server.getState());
            item.put("toolCount", Integer.valueOf(server.getToolCount()));
            list.add(item);
        }
        return list;
    }

    private List<Map<String, Object>> snapshotTodosLocked(TuiSessionSlot slot) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (slot == null) { return list; }
        for (Map<String, Object> item : slot.activeTodos) {
            list.add(new LinkedHashMap<String, Object>(item));
        }
        return list;
    }

    private List<Map<String, Object>> snapshotPendingQuestions(TuiSessionSlot slot) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (slot == null) { return list; }
        for (TuiSessionSlot.PendingQuestion q : slot.pendingQuestions.values()) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("questionId", q.questionId);
            if (!isBlank(q.callId)) {
                item.put("callId", q.callId);
            }
            item.put("question", q.question);
            item.put("options", new ArrayList<String>(q.options));
            item.put("allowFreeform", Boolean.valueOf(q.allowFreeform));
            list.add(item);
        }
        return list;
    }

    private Map<String, Object> buildPluginsSummary() {
        List<Map<String, Object>> installed = pluginManager.listInstalledSnapshots();
        int activeCount = 0;
        for (Map<String, Object> item : installed) {
            if ("active".equals(item.get("status"))) {
                activeCount++;
            }
        }
        Map<String, Object> summary = new LinkedHashMap<String, Object>();
        summary.put("count", Integer.valueOf(installed.size()));
        summary.put("activeCount", Integer.valueOf(activeCount));
        summary.put("commands", pluginManager.listActiveSlashCommands());
        summary.put("slots", pluginManager.listActiveTuiSlots());
        return summary;
    }

    private List<Map<String, Object>> snapshotPendingApprovals(TuiSessionSlot slot) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (slot == null) { return list; }
        for (TuiSessionSlot.PendingApproval pending : slot.pendingApprovals.values()) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("approvalId", pending.approvalId);
            if (!isBlank(pending.callId)) {
                item.put("callId", pending.callId);
            }
            item.put("tool", pending.toolName);
            item.put("command", pending.command);
            list.add(item);
        }
        return list;
    }

    private ToolResultEnrichment enrichToolResult(String toolName, String args, String output, boolean failed) {
        String normalizedTool = toolName == null ? "" : toolName.trim().toLowerCase(Locale.ROOT);
        ObjectNode outObj = CliJson.parseObjectOrNull(output);
        ObjectNode argObj = CliJson.parseObjectOrNull(args);
        boolean filesUpdated = false;
        Map<String, Object> diffMap = null;
        String summary;

        if (TuiHostTools.TOOL_TODO_WRITE.equals(normalizedTool)) {
            summary = SessionTodoSupport.summarizeTodoOutput(args, output, failed);
        } else if ("apply_patch".equals(normalizedTool) || "edit".equals(normalizedTool) || "write".equals(normalizedTool)) {
            List<String> patchLines = outObj == null
                    ? Collections.<String>emptyList()
                    : PatchSummaryFormatter.summarizePatchResult(outObj, 3);
            if (outObj != null) {
                ArrayNode fileChanges = CliJson.getArray(outObj, "fileChanges");
                if (fileChanges != null) {
                    for (int i = 0; i < fileChanges.size(); i++) {
                        ObjectNode fc = CliJson.getObject(fileChanges, i);
                        if (fc != null) {
                            String path = trimToNull(CliJson.getString(fc, "path"));
                            int added = CliJson.getIntValue(fc, "linesAdded");
                            int removed = CliJson.getIntValue(fc, "linesRemoved");
                            if (!isBlank(path)) {
                                recordModifiedFile(path, added, removed);
                                filesUpdated = true;
                            }
                            if (diffMap == null) {
                                String unifiedDiff = trimToNull(CliJson.getString(fc, "diff"));
                                if (!isBlank(unifiedDiff)) {
                                    diffMap = buildDiffPayload(path, unifiedDiff);
                                }
                            }
                        }
                    }
                } else if ("write".equals(normalizedTool)) {
                    String path = firstNonBlank(
                            CliJson.getString(outObj, "path"),
                            argObj == null ? null : CliJson.getString(argObj, "path")
                    );
                    if (!isBlank(path)) {
                        String content = argObj == null ? null : CliJson.getString(argObj, "content");
                        int lines = content == null ? 1 : content.replace("\r", "").split("\n", -1).length;
                        recordModifiedFile(path, lines, 0);
                        filesUpdated = true;
                    }
                }
            }
            if (!patchLines.isEmpty()) {
                summary = joinStrings(patchLines, "; ");
            } else {
                summary = summarizePlainOutput(output, failed ? "Edit failed" : "Applied changes");
            }
        } else if ("read".equals(normalizedTool)) {
            if (outObj != null) {
                int total = CliJson.getIntValue(outObj, "totalLines");
                int start = CliJson.getIntValue(outObj, "startLine");
                int end = CliJson.getIntValue(outObj, "endLine");
                if (total > 0) {
                    summary = "Read lines " + Math.max(1, start) + "-" + Math.max(1, end) + " of " + total;
                } else {
                    String content = CliJson.getString(outObj, "content");
                    if (content != null) {
                        int lines = content.isEmpty() ? 0 : content.replace("\r", "").split("\n", -1).length;
                        summary = "Read " + lines + " lines (" + content.length() + " chars)";
                    } else {
                        summary = summarizePlainOutput(output, "File read");
                    }
                }
            } else {
                summary = summarizePlainOutput(output, "File read");
            }
        } else if ("bash".equals(normalizedTool)) {
            if (outObj != null) {
                int exitCode = CliJson.getIntValue(outObj, "exitCode");
                String stdout = trimToNull(CliJson.getString(outObj, "stdout"));
                String stderr = trimToNull(CliJson.getString(outObj, "stderr"));
                String snippet = firstLineClip(firstNonBlank(stdout, stderr), 110);
                summary = "exit=" + exitCode + (isBlank(snippet) ? "" : " · " + snippet);
            } else {
                summary = summarizePlainOutput(output, failed ? "Command failed" : "Command completed");
            }
        } else {
            summary = summarizePlainOutput(output, failed ? "Tool failed" : "Done");
        }

        return new ToolResultEnrichment(summary, diffMap, filesUpdated);
    }

    private void recordModifiedFile(String rawPath, int added, int removed) {
        String display = shortenPath(rawPath);
        TuiSessionSlot slot = currentSlot();
        synchronized (stateLock) {
            TuiSessionSlot.FileChangeStats existing = slot.modifiedFiles.get(display);
            if (existing == null) {
                slot.modifiedFiles.put(display, new TuiSessionSlot.FileChangeStats(display, Math.max(0, added), Math.max(0, removed)));
            } else {
                existing.added += Math.max(0, added);
                existing.removed += Math.max(0, removed);
            }
        }
    }

    private Map<String, Object> buildDiffPayload(String file, String patch) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("file", shortenPath(file));
        map.put("filetype", inferFiletype(file));
        map.put("patch", patch);
        return map;
    }

    private String inferFiletype(String file) {
        if (isBlank(file)) {
            return "text";
        }
        String lower = file.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".ts") || lower.endsWith(".tsx")) {
            return "typescript";
        }
        if (lower.endsWith(".js") || lower.endsWith(".jsx") || lower.endsWith(".mjs")) {
            return "javascript";
        }
        if (lower.endsWith(".json")) {
            return "json";
        }
        if (lower.endsWith(".md")) {
            return "markdown";
        }
        if (lower.endsWith(".java")) {
            return "java";
        }
        if (lower.endsWith(".py")) {
            return "python";
        }
        if (lower.endsWith(".xml") || lower.endsWith(".html")) {
            return "html";
        }
        if (lower.endsWith(".yaml") || lower.endsWith(".yml")) {
            return "yaml";
        }
        return "text";
    }

    private String buildSafeApprovalCommand(String toolName, AgentToolCall call) {
        String rawArgs = call == null ? null : call.getArguments();
        ObjectNode obj = CliJson.parseObjectOrNull(rawArgs);
        String raw;
        if (obj != null) {
            String cmd = trimToNull(CliJson.getString(obj, "command"));
            String path = trimToNull(CliJson.getString(obj, "path"));
            String patch = trimToNull(CliJson.getString(obj, "patch"));
            if (!isBlank(cmd)) {
                raw = cmd;
            } else if (!isBlank(patch)) {
                List<String> lines = PatchSummaryFormatter.summarizePatchRequest(patch, 4);
                raw = lines.isEmpty() ? patch : joinStrings(lines, "\n");
            } else if (!isBlank(path)) {
                raw = toolName + " " + path;
            } else {
                raw = rawArgs;
            }
        } else {
            raw = firstNonBlank(rawArgs, toolName);
        }
        return SafeApprovalText.sanitize(raw);
    }

    private String formatToolVerb(String toolName) {
        if (isBlank(toolName)) {
            return "Tool";
        }
        String lower = toolName.trim().toLowerCase(Locale.ROOT);
        if ("read".equals(lower)) {
            return "Read";
        }
        if ("write".equals(lower)) {
            return "Write";
        }
        if ("apply_patch".equals(lower) || "edit".equals(lower)) {
            return "Edit";
        }
        if ("bash".equals(lower)) {
            return "Bash";
        }
        if ("grep".equals(lower) || "search_files".equals(lower) || "rg".equals(lower)
                || "knowledge_grep".equals(lower) || "kb_grep".equals(lower)) {
            return "Grep";
        }
        if ("list_files".equals(lower) || "glob".equals(lower)) {
            return "Glob";
        }
        if (TuiHostTools.TOOL_SKILL.equals(lower)) {
            return "Skill";
        }
        if (TuiHostTools.TOOL_RUN_CODE.equals(lower)) {
            return "RunCode";
        }
        if (TuiHostTools.TOOL_TODO_WRITE.equals(lower)) {
            return "Todo";
        }
        if (TuiHostTools.TOOL_ASK_USER.equals(lower)) {
            return "Ask";
        }
        if (TuiHostTools.TOOL_PLUGIN_CREATE.equals(lower)) {
            return "Plugin";
        }
        if (TuiHostTools.TOOL_PLUGIN_MANAGER.equals(lower)) {
            return "PluginMgr";
        }
        if (TuiHostTools.TOOL_RUNTIME_INSPECT.equals(lower)) {
            return "Inspect";
        }
        if (TuiHostTools.TOOL_JOB_START.equals(lower)) {
            return "JobStart";
        }
        if (TuiHostTools.TOOL_JOB_LIST.equals(lower)) {
            return "JobList";
        }
        if (TuiHostTools.TOOL_JOB_OUTPUT.equals(lower)) {
            return "JobOut";
        }
        if (TuiHostTools.TOOL_JOB_KILL.equals(lower)) {
            return "JobKill";
        }
        if (TuiHostTools.TOOL_WEB_FETCH.equals(lower)) {
            return "WebFetch";
        }
        if (TuiHostTools.TOOL_WEB_SEARCH.equals(lower)) {
            return "WebSearch";
        }
        if (TuiHostTools.TOOL_READ_IMAGE.equals(lower)) {
            return "ReadImg";
        }
        if (TuiHostTools.TOOL_PRESENT.equals(lower)) {
            return "Present";
        }
        if (TuiHostTools.TOOL_ENTER_WORKTREE.equals(lower) || TuiHostTools.TOOL_EXIT_WORKTREE.equals(lower)) {
            return "Worktree";
        }
        if (TuiHostTools.TOOL_EXIT_PLAN_MODE.equals(lower)) {
            return "ExitPlan";
        }
        if (TuiHostTools.TOOL_GOAL_MANAGE.equals(lower)) {
            return "Goal";
        }
        if (TuiHostTools.TOOL_SUBAGENT.equals(lower) || TuiHostTools.TOOL_SUBAGENT_FORK.equals(lower)) {
            return "SubAgent";
        }
        if (TuiHostTools.TOOL_LIST_AGENTS.equals(lower) || TuiHostTools.TOOL_SEND_MESSAGE.equals(lower) || TuiHostTools.TOOL_WAIT_AGENT.equals(lower)) {
            return "Agent";
        }
        if (HarnessToolNames.CONTEXT_GET.equals(lower)) {
            return "HarnessCtx";
        }
        if (HarnessToolNames.TASK_MANAGE.equals(lower)) {
            return "HarnessTask";
        }
        if (HarnessToolNames.FACT_RECORD.equals(lower)) {
            return "HarnessFact";
        }
        if (HarnessToolNames.DECISION_PROPOSE.equals(lower)) {
            return "HarnessDec";
        }
        if (HarnessToolNames.EVIDENCE_RECORD.equals(lower)) {
            return "HarnessEvid";
        }
        if (HarnessToolNames.RELATION_MANAGE.equals(lower)) {
            return "HarnessRel";
        }
        if (HarnessToolNames.CONTROL_REQUEST.equals(lower)) {
            return "HarnessCtrl";
        }
        if (HarnessToolNames.SUBMISSION_REQUEST.equals(lower)) {
            return "HarnessSub";
        }
        if (HarnessRuntimeOrchestrator.TOOL_GOAL_MANAGE.equals(lower)) {
            return "HarnessGoal";
        }
        if (HarnessRuntimeOrchestrator.TOOL_SUBAGENT_RUN.equals(lower)) {
            return "SubAgent";
        }
        if (HarnessRuntimeOrchestrator.TOOL_TEAM_RUN.equals(lower)) {
            return "TeamRun";
        }
        if (HarnessRuntimeOrchestrator.TOOL_DISPATCH_WORKER.equals(lower)) {
            return "Worker";
        }
        if (HarnessRuntimeOrchestrator.TOOL_WORKER_WAIT.equals(lower)) {
            return "WorkerWait";
        }
        if (HarnessRuntimeOrchestrator.TOOL_DISPATCH_REVIEWER.equals(lower)) {
            return "Reviewer";
        }
        return toolName;
    }

    private String extractToolTarget(String toolName, String args) {
        if (TuiHostTools.TOOL_TODO_WRITE.equalsIgnoreCase(toolName)) { return SessionTodoSupport.summarizeTodoArgs(args); }
        ObjectNode obj = CliJson.parseObjectOrNull(args);
        if (obj == null) {
            return firstLineClip(args, 64);
        }
        String candidate = firstNonBlank(
                CliJson.getString(obj, "path"),
                CliJson.getString(obj, "file"),
                CliJson.getString(obj, "command"),
                CliJson.getString(obj, "pattern"),
                CliJson.getString(obj, "query")
        );
        if (!isBlank(candidate)) {
            return firstLineClip(candidate, 72);
        }
        String patch = trimToNull(CliJson.getString(obj, "patch"));
        if (!isBlank(patch)) {
            List<String> lines = PatchSummaryFormatter.summarizePatchRequest(patch, 2);
            if (!lines.isEmpty()) {
                return firstLineClip(joinStrings(lines, ", "), 72);
            }
        }
        return firstLineClip(toolName, 48);
    }

    private List<Map<String, Object>> buildProviderPresets() {
        List<Map<String, Object>> presets = new ArrayList<Map<String, Object>>();
        presets.add(preset("openai", "OpenAI", "chat", "gpt-4.1-mini", "https://api.openai.com/", true));
        presets.add(preset("deepseek", "DeepSeek", "chat", "deepseek-chat", "https://api.deepseek.com/", true));
        presets.add(preset("zhipu", "智谱 GLM (Coding Plan)", "chat", "glm-4.7", "https://open.bigmodel.cn/api/coding/paas/v4/", true));
        presets.add(preset("zhipu", "智谱 GLM (通用 API)", "chat", "glm-4.7", "https://open.bigmodel.cn/api/paas/v4/", true));
        presets.add(preset("anthropic", "Anthropic Claude", "messages", "claude-sonnet-4-20250514", "https://api.anthropic.com/", true));
        presets.add(preset("gemini", "Google Gemini", "gemini", "gemini-2.5-flash", "https://generativelanguage.googleapis.com/", true));
        presets.add(preset("dashscope", "通义千问 (DashScope)", "chat", "qwen-plus", "https://dashscope.aliyuncs.com/compatible-mode/v1/", true));
        presets.add(preset("minimax", "MiniMax", "chat", "MiniMax-M1", "https://api.minimaxi.com/v1/", true));
        presets.add(preset("moonshot", "Kimi (Moonshot)", "chat", "moonshot-v1-auto", "https://api.moonshot.cn/v1/", true));
        presets.add(preset("ollama", "Ollama (Local / No Key)", "chat", "qwen3.5:4b", "http://127.0.0.1:11434/", false));
        presets.add(preset("openai", "OpenAI-Compatible Custom", "chat", "gpt-4o-mini", "http://127.0.0.1:11434/", false));
        return presets;
    }

    private Map<String, Object> preset(String provider,
                                       String label,
                                       String protocol,
                                       String defaultModel,
                                       String defaultBaseUrl,
                                       boolean requiresApiKey) {
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put("provider", provider);
        item.put("label", label);
        item.put("protocol", protocol);
        item.put("defaultModel", defaultModel);
        item.put("defaultBaseUrl", defaultBaseUrl);
        item.put("requiresApiKey", Boolean.valueOf(requiresApiKey));
        return item;
    }

    private PlatformType parsePlatformType(String raw) {
        if (isBlank(raw)) {
            return PlatformType.OPENAI;
        }
        String trimmed = raw.trim();
        for (PlatformType type : PlatformType.values()) {
            if (type.getPlatform().equalsIgnoreCase(trimmed) || type.name().equalsIgnoreCase(trimmed)) {
                return type;
            }
        }
        throw new IllegalArgumentException("Unsupported provider: " + raw);
    }

    public List<BridgeEvent> getEventsAfter(long lastEventId) {
        if (lastEventId <= 0L) {
            return Collections.emptyList();
        }
        List<BridgeEvent> missed = new ArrayList<BridgeEvent>();
        synchronized (recentEvents) {
            for (BridgeEvent ev : recentEvents) {
                if (ev.getId() > lastEventId) {
                    missed.add(ev);
                }
            }
        }
        return missed;
    }

    private void emitSlotEvent(TuiSessionSlot slot, String eventName, Map<String, Object> data) {
        if (closed.get() || slot == null || slot != activeSlot) {
            return;
        }
        String sid = slot.sessionId();
        Map<String, Object> payload = data;
        if (!isBlank(sid) && data != null && !data.containsKey("sessionId")) {
            payload = new LinkedHashMap<String, Object>(data);
            payload.put("sessionId", sid);
        }
        emitEvent(eventName, payload);
    }

    private void emitEvent(String eventName, Map<String, Object> data) {
        if (closed.get()) {
            return;
        }
        long id = eventSeq.incrementAndGet();
        BridgeEvent event = new BridgeEvent(id, eventName, data);
        synchronized (recentEvents) {
            if (recentEvents.size() >= MAX_RECENT_SSE_EVENTS) {
                recentEvents.pollFirst();
            }
            recentEvents.addLast(event);
        }
        for (Consumer<BridgeEvent> listener : eventListeners) {
            try {
                listener.accept(event);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        List<TuiSessionSlot> allSlots = new ArrayList<TuiSessionSlot>();
        synchronized (stateLock) {
            allSlots.add(activeSlot);
            allSlots.addAll(backgroundSlots.values());
            allSlots.addAll(pendingBackgroundSlots);
            backgroundSlots.clear();
            pendingBackgroundSlots.clear();
        }
        for (TuiSessionSlot s : allSlots) {
            cancelPendingApprovals(s, "shutdown");
            cancelPendingQuestions(s, "");
        }
        knowledgeBaseService.close();
        synchronized (stateLock) {
            for (TuiSessionSlot s : allSlots) {
                if (s.activePromptControl != null) {
                    s.activePromptControl.cancel();
                }
                if (s != activeSlot) {
                    s.closeManagedSessionQuietly();
                }
            }
            resetPreparedRuntimeLocked();
        }
        promptExecutor.shutdownNow();
        titleExecutor.shutdownNow();
        if (ownsPluginManager) {
            pluginManager.close();
        }
        backgroundJobManager.close();
        harnessEventThrottle.close();
        harnessOrchestrator.shutdown();
        harnessAmbientDaemon.close();
        harnessControlPlane.close();
    }

    private Map<String, Object> handleHarnessRequest(String method, ObjectNode params) {
        if (method.startsWith("harness.decisions.")) return HarnessDecisionsRoutes.handleRpc(method, params, harnessControlPlane.getDecisionsRuntime());
        if (method.startsWith("harness.a2a.")) return harnessOrchestrator.handleA2aRpc(method, params);
        if (HarnessRuntimePoolRoutes.isPoolRpcMethod(method)) return HarnessRuntimePoolRoutes.handleRpc(method, params, harnessOrchestrator);
        if ("harness.overview".equals(method)) {
            String actorId = params == null ? null : trimToNull(CliJson.getString(params, "actorId"));
            return buildEnrichedHarnessOverview(actorId);
        }
        if ("harness.trace".equals(method)) {
            return MultiWorkspaceInboxAggregator.tracePath(harnessControlPlane, params);
        }
        if ("harness.settings.get".equals(method)) {
            return harnessControlPlane.getCloseoutSettings();
        }
        if ("harness.settings.update".equals(method)) {
            return harnessControlPlane.updateCloseoutSettings(params);
        }
        if ("harness.goal.get".equals(method)) {
            return harnessControlPlane.getActiveGoal();
        }
        if ("harness.goal.manage".equals(method)) {
            return harnessControlPlane.handleGoalTool(params);
        }
        if ("harness.agents.snapshot".equals(method)) {
            return harnessOrchestrator.agentsSnapshot();
        }
        if ("harness.runtime.list".equals(method) || "harness.runtime.detect".equals(method)) {
            boolean forceRefresh = "harness.runtime.detect".equals(method)
                    || (params != null && params.path("refresh").asBoolean(false));
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("acpPresets", harnessOrchestrator.listAcpPresets(forceRefresh));
            out.put("detectedInstallations", harnessOrchestrator.listDetectedInstallations(forceRefresh));
            out.put("runtimes", harnessOrchestrator.listRuntimeInstances());
            out.put("runtimePool", harnessOrchestrator.getRuntimePoolStatus());
            out.put("a2aServer", harnessOrchestrator.getInboundA2aStatus());
            if ("harness.runtime.detect".equals(method)) {
                emitHarnessUpdated();
            }
            return out;
        }
        if ("harness.runtime.create".equals(method)) {
            return harnessOrchestrator.createRuntimeInstance(params);
        }
        if ("harness.runtime.remove".equals(method)) {
            return harnessOrchestrator.removeRuntimeInstance(params);
        }
        if ("harness.runtime.probe".equals(method)) {
            return harnessOrchestrator.probeRuntimeInstance(params);
        }
        if ("harness.runtime.cancel".equals(method) || "harness.worker.cancel".equals(method)) {
            return harnessOrchestrator.cancelWorker(params);
        }
        if ("harness.subagent.run".equals(method)) {
            return harnessOrchestrator.runSubagent(params);
        }
        if ("harness.team.run".equals(method)) {
            return harnessOrchestrator.runTeam(params);
        }
        if ("harness.worker.dispatch".equals(method)) {
            return harnessOrchestrator.dispatchWorker(params);
        }
        if ("harness.worker.wait".equals(method)) {
            return harnessOrchestrator.waitWorkers(params);
        }
        if ("harness.worktree.merge".equals(method)) {
            return harnessOrchestrator.mergeTaskWorktree(params);
        }
        if ("harness.reviewer.dispatch".equals(method)) {
            return harnessOrchestrator.dispatchReviewer(params);
        }
        if ("harness.task.create".equals(method)) {
            Map<String, Object> created = harnessControlPlane.createTask(params);
            SessionTaskRecoverySupport.recordWeakLinkFromTaskResult(sessionMetadataStore, created);
            harnessOrchestrator.getAutoClaimScheduler().triggerNow();
            return created;
        }
        if ("harness.task.start".equals(method)) {
            return harnessControlPlane.startTask(params);
        }
        if ("harness.task.transition".equals(method)) {
            return harnessControlPlane.transitionTask(params);
        }
        if ("harness.task.submit".equals(method)) {
            return harnessControlPlane.submitTask(params);
        }
        if ("harness.task.complete".equals(method)) {
            return harnessControlPlane.completeTask(params);
        }
        if ("harness.delivery.certificate".equals(method)) {
            return harnessControlPlane.deliveryCertificate(params);
        }
        if ("harness.review.submit".equals(method)) {
            return harnessControlPlane.submitExecutionReview(params);
        }
        if ("harness.consent.sign".equals(method)) {
            return harnessControlPlane.signConsent(params);
        }
        if ("harness.escalation.answer".equals(method)) {
            Map<String, Object> answered = harnessControlPlane.answerEscalation(params);
            harnessOrchestrator.getAutoClaimScheduler().triggerNow();
            return answered;
        }
        if ("harness.steer".equals(method)) {
            return harnessControlPlane.steerExecution(params);
        }
        if ("harness.explain".equals(method)) {
            return harnessControlPlane.explain(params);
        }
        if ("harness.task.docs".equals(method)) {
            String taskId = params == null ? null : trimToNull(CliJson.getString(params, "taskId"));
            return harnessControlPlane.readTaskDocs(taskId);
        }
        if ("harness.inspect".equals(method)) {
            String kind = params == null ? null : trimToNull(CliJson.getString(params, "kind"));
            String id = params == null ? null : trimToNull(CliJson.getString(params, "id"));
            return harnessControlPlane.inspectEntity(kind, id);
        }
        if ("harness.work.create".equals(method)) {
            return harnessControlPlane.createWork(params);
        }
        if ("harness.todo.create".equals(method)) {
            return harnessControlPlane.createTodo(params);
        }
        if ("harness.todo.promote".equals(method)) {
            return harnessControlPlane.promoteTodo(params);
        }
        if ("harness.fact.record".equals(method)) {
            return harnessControlPlane.recordFact(params);
        }
        if ("harness.decision.propose".equals(method)) {
            return harnessControlPlane.proposeDecision(params);
        }
        if ("harness.decision.resolve".equals(method)) {
            return harnessControlPlane.resolveDecision(params);
        }
        if ("harness.decision.reckon".equals(method)) {
            return harnessControlPlane.reckonDecision(params);
        }
        if ("harness.blueprint.register".equals(method)) {
            return harnessControlPlane.registerBlueprint(params);
        }
        if ("harness.blueprint.rollback".equals(method)) {
            return harnessControlPlane.rollbackAgentBlueprint(params);
        }
        if ("harness.schedule.create".equals(method)) {
            return harnessControlPlane.createSchedule(params);
        }
        if ("harness.schedule.toggle".equals(method)) {
            return harnessControlPlane.toggleSchedule(params);
        }
        if ("harness.schedule.trigger".equals(method)) {
            return harnessAmbientDaemon.triggerScheduleNow(params);
        }
        if ("harness.ambient.status".equals(method)) {
            return harnessAmbientDaemon.statusSnapshot();
        }
        if ("harness.ambient.update".equals(method)) {
            return harnessAmbientDaemon.updateConfig(params);
        }
        if ("harness.ambient.tick".equals(method)) {
            return harnessAmbientDaemon.runTickNow(true);
        }
        if ("harness.channel.save".equals(method)) {
            return harnessAmbientDaemon.saveChannel(params);
        }
        if ("harness.channel.remove".equals(method)) {
            return harnessAmbientDaemon.removeChannel(params);
        }
        if ("harness.channel.test".equals(method)) {
            return harnessAmbientDaemon.testChannel(params);
        }
        if ("harness.dream.run".equals(method)) {
            return harnessAmbientDaemon.runDreamNow();
        }
        if ("harness.dream.brief".equals(method)) {
            return harnessAmbientDaemon.sendMorningBriefNow();
        }
        if ("harness.dream.proposal.adopt".equals(method)) {
            return harnessAmbientDaemon.adoptDreamProposal(params);
        }
        if ("harness.dream.proposal.dismiss".equals(method)) {
            return harnessAmbientDaemon.dismissDreamProposal(params);
        }
        if ("harness.memory.note".equals(method)) {
            return harnessAmbientDaemon.recordMemoryNote(params);
        }
        if ("harness.proactive.feedback".equals(method)) {
            return harnessAmbientDaemon.recordProactiveFeedback(params);
        }
        if ("harness.squad.start".equals(method)) {
            return harnessControlPlane.startSquadRun(params);
        }
        if ("harness.ledger.rebuild".equals(method)) {
            return harnessControlPlane.rebuildProjection();
        }
        if ("harness.node.list".equals(method)) {
            return Collections.<String, Object>singletonMap("nodes", harnessControlPlane.listAllNodesWithLocal());
        }
        if ("harness.node.add".equals(method)) {
            return harnessControlPlane.addRemoteNode(params);
        }
        if ("harness.node.remove".equals(method)) {
            return harnessControlPlane.removeRemoteNode(params);
        }
        if ("harness.node.probe".equals(method)) {
            return harnessControlPlane.probeRemoteNode(params);
        }
        if ("harness.fleet.join".equals(method)) {
            return harnessControlPlane.fleetJoin(params);
        }
        if ("harness.fleet.unregister".equals(method)) {
            return harnessControlPlane.fleetUnregister(params);
        }
        if ("harness.overlaps.preview".equals(method)) { return harnessControlPlane.previewTaskOverlaps(params); }
        if ("harness.relation.add".equals(method)) { return harnessControlPlane.addTaskRelation(params); }
        throw new IllegalArgumentException("Unsupported harness method: " + method);
    }

    private static AgentToolRegistry composeToolRegistries(final AgentToolRegistry... registries) {
        return new AgentToolRegistry() {
            @Override
            public List<Object> getTools() {
                List<Object> merged = new ArrayList<Object>();
                if (registries != null) {
                    for (AgentToolRegistry reg : registries) {
                        if (reg != null && reg.getTools() != null) {
                            merged.addAll(reg.getTools());
                        }
                    }
                }
                return merged;
            }
        };
    }

    private String currentSessionIdForKnowledge() { synchronized (stateLock) { String sid = currentSlot().sessionId(); return isBlank(sid) ? io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder.DEFAULT_SESSION_KEY : sid; } }
    private List<io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeDistillModels.ConversationTurn> loadLiveSessionTurns(String sessionId) {
        String effSid = trimToNull(sessionId); TuiSessionSlot slot; CodingSessionManager mgr;
        synchronized (stateLock) { slot = effSid != null ? findLiveSlotLocked(effSid) : activeSlot; if (slot == null && (effSid == null || io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder.DEFAULT_SESSION_KEY.equals(effSid))) slot = activeSlot; mgr = sessionManager; }
        List<SessionEvent> events = Collections.emptyList();
        if (mgr != null && !isBlank(effSid)) { try { List<SessionEvent> loaded = mgr.listEvents(effSid, Integer.valueOf(500), null); if (loaded != null) events = loaded; } catch (Exception ex) { events = Collections.emptyList(); } }
        List<Map<String, Object>> liveTurns = slot == null ? Collections.<Map<String, Object>>emptyList() : slot.mergeLiveTurnInto(replayEventsToTurns(events));
        Object memSnap = null; if (slot != null && slot.activeSession != null && slot.activeSession.getSession() != null) { try { CodingSessionState st = slot.activeSession.getSession().exportState(); if (st != null) memSnap = st.getMemorySnapshot(); } catch (RuntimeException ignored) {} }
        return io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeDistillConflictAnalyzer.extractTurnsFromLiveSession(events, liveTurns, memSnap);
    }
    private static ToolExecutor composeToolExecutors(final ToolExecutor hostExecutor, final ToolExecutor harnessExecutor, final ToolExecutor orchestratorExecutor, final ToolExecutor knowledgeExecutor) {
        return new ToolExecutor() {
            @Override
            public String execute(AgentToolCall call) throws Exception {
                if (call != null && io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder.KNOWLEDGE_TOOL_NAMES.contains(call.getName()) && knowledgeExecutor != null) return knowledgeExecutor.execute(call);
                if (call != null && HarnessRuntimeOrchestrator.isOrchestratorTool(call.getName()) && orchestratorExecutor != null) return orchestratorExecutor.execute(call);
                if (call != null && HarnessToolNames.isManagementTool(call.getName()) && harnessExecutor != null) return harnessExecutor.execute(call);
                return hostExecutor == null ? null : hostExecutor.execute(call);
            }
        };
    }

    private static String shortenPath(String rawPath) {
        if (isBlank(rawPath)) {
            return "";
        }
        String normalized = rawPath.trim().replace('\\', '/');
        String[] parts = normalized.split("/");
        if (parts.length <= 2) {
            return normalized;
        }
        return parts[parts.length - 2] + "/" + parts[parts.length - 1];
    }

    private static String summarizePlainOutput(String output, String fallback) {
        if (isBlank(output)) {
            return fallback;
        }
        ObjectNode obj = CliJson.parseObjectOrNull(output);
        if (obj != null) {
            String err = trimToNull(CliJson.getString(obj, "error"));
            if (!isBlank(err)) {
                return firstLineClip(err, 110);
            }
            String msg = firstNonBlank(CliJson.getString(obj, "message"), CliJson.getString(obj, "summary"));
            if (!isBlank(msg)) {
                return firstLineClip(msg, 110);
            }
        }
        return firstLineClip(output, 110);
    }

    private static String firstLineClip(String text, int maxLen) {
        if (isBlank(text)) {
            return "";
        }
        String clean = text.replace("\r", "").trim();
        int nl = clean.indexOf('\n');
        String line = nl >= 0 ? clean.substring(0, nl).trim() : clean;
        if (line.length() <= maxLen) {
            return line;
        }
        return line.substring(0, Math.max(0, maxLen - 3)) + "...";
    }

    private static String joinStrings(List<String> values, String separator) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(separator);
            }
            sb.append(values.get(i));
        }
        return sb.toString();
    }

    private static String safeMessage(Throwable ex) {
        if (ex == null) {
            return "unknown error";
        }
        String msg = ex.getMessage();
        return isBlank(msg) ? ex.getClass().getSimpleName() : msg.trim();
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (!isBlank(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private static String trimToNull(String value) {
        return isBlank(value) ? null : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String clipText(String text, int maxLen) {
        if (text == null) {
            return null;
        }
        if (text.length() <= maxLen) {
            return text;
        }
        return text.substring(0, Math.max(0, maxLen - 14)) + "\n...(truncated)";
    }

    private static final class ToolResultEnrichment {
        final String summary;
        final Map<String, Object> diff;
        final boolean fileChangesUpdated;

        ToolResultEnrichment(String summary, Map<String, Object> diff, boolean fileChangesUpdated) {
            this.summary = summary;
            this.diff = diff;
            this.fileChangesUpdated = fileChangesUpdated;
        }
    }
}
