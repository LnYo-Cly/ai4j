package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ActiveKnowledgeContext;
import io.github.lnyocly.ai4j.harness.AgentBlueprintRecord;
import io.github.lnyocly.ai4j.harness.AgentBlueprintSpec;
import io.github.lnyocly.ai4j.harness.BlockerExplanation;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentRecord;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentSpec;
import io.github.lnyocly.ai4j.harness.DecisionClaim;
import io.github.lnyocly.ai4j.harness.DecisionFulfillment;
import io.github.lnyocly.ai4j.harness.DecisionReckonResult;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.EvidenceRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewSpec;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.FindingDisposition;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionContext;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessManagementToolExecutor;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.HarnessToolNames;
import io.github.lnyocly.ai4j.harness.HarnessToolRegistry;
import io.github.lnyocly.ai4j.harness.RelationRecord;
import io.github.lnyocly.ai4j.harness.ReviewFinding;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.SquadRunRecord;
import io.github.lnyocly.ai4j.harness.SquadRunSpec;
import io.github.lnyocly.ai4j.harness.SteerRecord;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.SupervisoryAgenda;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.TodoRecord;
import io.github.lnyocly.ai4j.harness.WorkProgress;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import io.github.lnyocly.ai4j.harness.WriterEpochFence;
import io.github.lnyocly.ai4j.harness.HarnessRule;
import io.github.lnyocly.ai4j.harness.HarnessBlobStore;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.HarnessStateMutation;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.ScheduleMode;
import io.github.lnyocly.ai4j.harness.ScheduleRecord;
import io.github.lnyocly.ai4j.harness.ScheduleRunRecord;
import io.github.lnyocly.ai4j.harness.ScheduleSpec;
import io.github.lnyocly.ai4j.harness.auth.DelegatedExecutionTokenService;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinRequest;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinResponse;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetTopology;
import io.github.lnyocly.ai4j.harness.fleet.OrphanHandoffExport;
import io.github.lnyocly.ai4j.harness.fleet.UnregisterNodeRequest;
import io.github.lnyocly.ai4j.harness.fleet.UnregisterNodeResult;

import javax.sql.DataSource;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * Durable, domain-agnostic, multi-node Harness 2.0 Control Plane service for {@code ai4j-cli},
 * Desktop GUI, and OpenTUI.
 *
 * <p>Wraps the real {@code ai4j-harness} engine ({@link FileHarnessStore},
 * {@link HarnessCommandGateway}, {@link FleetCenterService}, {@link HarnessToolRegistry}, and
 * {@link HarnessManagementToolExecutor}) per workspace under {@code <workspace>/.ai4j/harness/},
 * keeping the workspace's private {@code harness/} HA ledger completely untouched.</p>
 */
final class HarnessControlPlaneService implements Closeable {

    private static final long DEFAULT_LEASE_MS = 30L * 60L * 1000L;
    static final List<String> DEFAULT_VERTICALS = Collections.unmodifiableList(Arrays.asList(
            "coding", "research", "ops", "governance", "data", "writing", "general"
    ));

    private final Path workspacePath;
    private final ProjectIsolationPolicyStore workspacePolicy;
    private volatile CenterBindingRegistryStore centerBindings;
    private volatile RemoteCenterSessionStore remoteCenterSessions;
    private volatile Supplier<List<Map<String, Object>>> localAcpRuntimesSupplier;
    private volatile RemoteCenterToolRouter remoteToolRouter = new RemoteCenterToolRouter();
    private static final String REMOTE_TASK_GUIDANCE = CenterBindingRegistryStore.AUTHORITY_REMOTE_REQUIRED
            + " 当前工作区绑定了远端中心，禁止读写本地个人任务账本。请在 Studio 中登录已绑定的远端中心后重试，"
            + "或前往工作看板新建/查看远端任务。请勿改用本地账本或索取登录凭据。";
    private final String scopeKey;
    private final Path storeDir;
    private final Path settingsFile;
    private final Path goalFile;
    private final Path remoteNodesFile;
    private final LocalSqliteStoreBootstrap.BootstrapResult storageBootstrap;
    private final HarnessStore store;
    private final HarnessBlobStore blobStore;
    private final HarnessCommandGateway gateway;
    private final DelegatedExecutionTokenService delegationService;
    private final FleetCenterService fleetCenter;
    private final HarnessDecisionsRuntimeService decisionsRuntime;
    private final RuntimeDispatchGuard dispatchGuard = new RuntimeDispatchGuard();
    private final HarnessToolRegistry toolRegistry;
    private final Supplier<String> sessionIdSupplier;
    private final Supplier<String> actorIdSupplier;
    private final Runnable onStateChanged;

    private final Object contextLock = new Object();
    private final List<Map<String, Object>> remoteNodes = new CopyOnWriteArrayList<Map<String, Object>>();
    private volatile String activeExecutionId;
    private volatile String activeTaskId;
    private volatile String activeSessionId;

    // Official HA closeout profile (`standard` default: no mandatory human consent; `strict`: mandatory human consent)
    private volatile String closeoutProfile = "standard";
    private volatile Boolean reviewOverride;
    private volatile Boolean consentOverride;
    private volatile boolean autoReviewer = true;
    private volatile Map<String, Object> activeGoal;
    private volatile boolean progressiveHarnessEngaged;
    private volatile java.util.function.Function<EscalationRecord, Map<String, Object>> onEscalationAnswered;
    private volatile java.util.function.Consumer<String> onTaskCompleted;

    HarnessControlPlaneService(Path workspacePath,
                               Supplier<String> sessionIdSupplier,
                               Supplier<String> actorIdSupplier,
                               Runnable onStateChanged) {
        this(workspacePath, sessionIdSupplier, actorIdSupplier, onStateChanged, null, null);
    }

    /**
     * Pluggable-storage constructor allowing callers to inject any {@link HarnessStore}
     * (such as {@link JdbcHarnessStore} backed by PostgreSQL/H2) and optional {@link HarnessBlobStore}
     * while falling back to the legacy local {@link FileHarnessStore} when {@code customStore == null}.
     */
    HarnessControlPlaneService(Path workspacePath,
                               Supplier<String> sessionIdSupplier,
                               Supplier<String> actorIdSupplier,
                               Runnable onStateChanged,
                               HarnessStore customStore,
                               HarnessBlobStore blobStore) {
        this.workspacePath = workspacePath.toAbsolutePath().normalize();
        this.workspacePolicy = new ProjectIsolationPolicyStore(this.workspacePath);
        this.scopeKey = HarnessSupport.normalizeScope(this.workspacePath.toString());
        this.sessionIdSupplier = sessionIdSupplier;
        this.actorIdSupplier = actorIdSupplier;
        this.onStateChanged = onStateChanged;

        this.storeDir = this.workspacePath.resolve(".ai4j").resolve("harness");
        this.settingsFile = this.storeDir.resolve("settings.json");
        this.goalFile = this.storeDir.resolve("goal.json");
        loadSettingsAndGoal();

        this.storageBootstrap = HarnessControlPlaneStoreSupport.resolveBootstrap(this.storeDir, this.scopeKey, customStore);
        this.store = this.storageBootstrap.harnessStore();
        this.blobStore = blobStore;
        HarnessContract contract = new HarnessContract() {
            @Override
            public boolean requiresApprovedReview(TaskRecord task, SubmissionRecord submission) {
                return isReviewRequired();
            }

            @Override
            public boolean requiresIndependentReview(TaskRecord task, SubmissionRecord submission) {
                return isReviewRequired() || isConsentRequired();
            }

            @Override
            public boolean requiresCompletionEvidence(TaskRecord task, SubmissionRecord submission) {
                return false;
            }

            @Override
            public boolean requiresContentPinnedConsent(TaskRecord task, SubmissionRecord submission) {
                return isConsentRequired();
            }

            @Override
            public boolean mayComplete(HarnessActor actor, SubmissionRecord submission) {
                return HarnessContract.super.mayComplete(actor, submission);
            }

            @Override
            public boolean mayPromoteLesson(HarnessActor actor) {
                return actor != null && (actor.isHumanOrOwner()
                        || (actor.isSystem() && "decisions-gate".equals(actor.getId()) && decisionsRuntime != null && decisionsRuntime.isAutoPromoteGateEnabled()));
            }
        };
        this.gateway = new HarnessCommandGateway(this.store, contract, HarnessActor.agent("ai4j-agent"));
        if (this.blobStore != null) {
            this.gateway.setBlobStore(this.blobStore);
        }
        this.delegationService = new DelegatedExecutionTokenService(this.store);
        this.fleetCenter = new FleetCenterService(this.gateway);
        this.decisionsRuntime = new HarnessDecisionsRuntimeService(this);
        this.toolRegistry = new HarnessToolRegistry(null);

        String userHome = System.getProperty("user.home", ".");
        this.remoteNodesFile = Paths.get(userHome, ".ai4j", "fleet-nodes.json").toAbsolutePath().normalize();
        loadRemoteNodes();
        ensureDefaultBlueprintAndLocalNode();
    }

    /** Creates a control-plane service backed by a custom {@link HarnessStore} and optional {@link HarnessBlobStore}. */
    static HarnessControlPlaneService withStore(Path workspacePath,
                                                HarnessStore store,
                                                HarnessBlobStore blobStore,
                                                Supplier<String> sessionIdSupplier,
                                                Supplier<String> actorIdSupplier,
                                                Runnable onStateChanged) {
        if (store == null) {
            throw new IllegalArgumentException("store must not be null");
        }
        return new HarnessControlPlaneService(
                workspacePath, sessionIdSupplier, actorIdSupplier, onStateChanged, store, blobStore);
    }

    static HarnessControlPlaneService withJdbcStore(Path workspacePath,
                                                    DataSource dataSource,
                                                    String tenantId,
                                                    HarnessBlobStore blobStore,
                                                    Supplier<String> sessionIdSupplier,
                                                    Supplier<String> actorIdSupplier,
                                                    Runnable onStateChanged) {
        Path normalized = workspacePath.toAbsolutePath().normalize();
        HarnessStore jdbcStore = HarnessControlPlaneStoreSupport.createJdbcStore(normalized, dataSource, tenantId);
        return new HarnessControlPlaneService(
                normalized, sessionIdSupplier, actorIdSupplier, onStateChanged, jdbcStore, blobStore);
    }

    HarnessStore getStore() {
        return store;
    }

    HarnessBlobStore getBlobStore() {
        return blobStore;
    }

    HarnessDecisionsRuntimeService getDecisionsRuntime() { return decisionsRuntime; }
    DelegatedExecutionTokenService getDelegationService() { return delegationService; }
    RuntimeDispatchGuard getDispatchGuard() { return dispatchGuard; }

    String getScopeKey() {
        return scopeKey;
    }

    Path getWorkspacePath() {
        return workspacePath;
    }

    Path getStoreDir() {
        return storeDir;
    }

    void setCenterBindings(CenterBindingRegistryStore bindings) {
        this.centerBindings = bindings;
    }

    void setRemoteCenterSessions(RemoteCenterSessionStore sessions) {
        this.remoteCenterSessions = sessions;
    }

    void setLocalAcpRuntimesSupplier(Supplier<List<Map<String, Object>>> supplier) {
        this.localAcpRuntimesSupplier = supplier;
    }

    void setRemoteToolRouter(RemoteCenterToolRouter router) {
        if (router != null) this.remoteToolRouter = router;
    }

    RemoteCenterToolRouter.BindingContext resolveRemoteBindingContext() {
        CenterBindingRegistryStore registry = centerBindings;
        if (registry != null) {
            CenterBindingRegistryStore.CenterBindingRecord rec = registry.findByWorkspacePath(workspacePath.toString());
            if (rec != null) {
                return new RemoteCenterToolRouter.BindingContext(
                        rec.getCenterId(), rec.getCenterUrl(), rec.getTenantId(), rec.getProjectId());
            }
        }
        ProjectIsolationPolicyStore.RemoteCenterBindingRef binding = workspacePolicy.getRemoteCenterBinding();
        if (binding != null && CenterBindingRegistryStore.AUTHORITY_REMOTE_REQUIRED.equals(binding.getAuthority())) {
            return new RemoteCenterToolRouter.BindingContext(
                    binding.getCenterId(), binding.getCenterUrl(), binding.getTenantId(), binding.getProjectId());
        }
        return null;
    }

    RemoteCenterSessionStore.Session resolveRemoteSessionOrThrow(RemoteCenterToolRouter.BindingContext binding) {
        if (binding == null || binding.centerId == null || binding.projectId == null) {
            throw new IllegalStateException(REMOTE_TASK_GUIDANCE);
        }
        RemoteCenterSessionStore store = remoteCenterSessions;
        RemoteCenterSessionStore.Session session = store == null ? null
                : store.resolveForBinding(binding.centerId, binding.centerUrl, binding.tenantId);
        if (session == null) {
            throw new IllegalStateException(REMOTE_TASK_GUIDANCE);
        }
        return session;
    }

    RemoteCenterToolRouter getRemoteToolRouter() {
        return remoteToolRouter;
    }

    Map<String, Object> executeRemoteDispatch(String kind, ObjectNode params) {
        RemoteCenterToolRouter.BindingContext binding = resolveRemoteBindingContext();
        RemoteCenterSessionStore.Session session = resolveRemoteSessionOrThrow(binding);
        try {
            if ("worker".equals(kind)) return remoteToolRouter.dispatchWorker(params, binding, session);
            if ("reviewer".equals(kind)) return remoteToolRouter.dispatchReviewer(params, binding, session);
            if ("wait".equals(kind)) return remoteToolRouter.waitWorkers(params, binding, session);
            if ("package".equals(kind)) return remoteToolRouter.manageAgentPackage(params, session);
            throw new IllegalArgumentException("Unsupported remote dispatch kind: " + kind);
        } catch (IOException ex) {
            throw new IllegalStateException("Remote Hub " + kind + " failed: " + ex.getMessage(), ex);
        }
    }

    boolean requiresRemoteCenter() {
        // Binding can change while a chat is open. Never use a model-supplied scope or connectivity as authority.
        return resolveRemoteBindingContext() != null;
    }

    void requireLocalTasks() {
        if (requiresRemoteCenter()) throw new IllegalStateException(REMOTE_TASK_GUIDANCE);
    }

    String getActiveTaskId() {
        return requiresRemoteCenter() ? null : activeTaskId;
    }

    String getActiveExecutionId() {
        return requiresRemoteCenter() ? null : activeExecutionId;
    }

    int getRemoteNodeCount() {
        return remoteNodes.size();
    }

    boolean isReviewRequired() {
        return reviewOverride != null ? reviewOverride.booleanValue() : "strict".equals(closeoutProfile);
    }

    boolean isConsentRequired() {
        return consentOverride != null ? consentOverride.booleanValue() : "strict".equals(closeoutProfile);
    }

    boolean isAutoReviewerEnabled() {
        return autoReviewer;
    }

    void notifyExternalStateChanged() {
        notifyChanged();
    }

    Map<String, Object> getCloseoutSettings() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("profile", closeoutProfile);
        out.put("review", Boolean.valueOf(isReviewRequired()));
        out.put("consent", Boolean.valueOf(isConsentRequired()));
        out.put("effectiveReview", Boolean.valueOf(isReviewRequired()));
        out.put("effectiveConsent", Boolean.valueOf(isConsentRequired()));
        out.put("reviewOverride", reviewOverride);
        out.put("consentOverride", consentOverride);
        out.put("autoReviewer", Boolean.valueOf(autoReviewer));
        Map<String, Object> overrides = new LinkedHashMap<String, Object>();
        if (reviewOverride != null) overrides.put("review", reviewOverride);
        if (consentOverride != null) overrides.put("consent", consentOverride);
        out.put("overrides", overrides);
        return out;
    }

    Map<String, Object> updateCloseoutSettings(ObjectNode params) {
        requireLocalTasks();
        DaemonAuthContext.assertHumanOrOwnerIfAuthenticated("harness.settings.update");
        String prof = optionalString(params, "profile");
        if (prof != null) {
            String norm = prof.trim().toLowerCase(Locale.ROOT);
            if (!"standard".equals(norm) && !"strict".equals(norm)) {
                throw new IllegalArgumentException("Unsupported closeout profile: " + prof + " (expected standard or strict)");
            }
            this.closeoutProfile = norm;
            if (params != null && params.path("resetOverrides").asBoolean(true)) {
                this.reviewOverride = null;
                this.consentOverride = null;
            }
        }
        if (params != null && (params.has("review") || params.has("reviewOverride"))) {
            JsonNode reviewNode = params.has("reviewOverride") ? params.get("reviewOverride") : params.get("review");
            this.reviewOverride = reviewNode.isNull() ? null : Boolean.valueOf(reviewNode.asBoolean());
        }
        if (params != null && (params.has("consent") || params.has("consentOverride"))) {
            JsonNode consentNode = params.has("consentOverride") ? params.get("consentOverride") : params.get("consent");
            this.consentOverride = consentNode.isNull() ? null : Boolean.valueOf(consentNode.asBoolean());
        }
        if (params != null && params.has("autoReviewer") && !params.get("autoReviewer").isNull()) {
            this.autoReviewer = params.get("autoReviewer").asBoolean(true);
        }
        saveSettings();
        notifyChanged();
        return getCloseoutSettings();
    }

    Map<String, Object> getActiveGoal() {
        Map<String, Object> g = activeGoal;
        return g == null ? null : new LinkedHashMap<String, Object>(g);
    }

    Map<String, Object> handleGoalTool(ObjectNode params) {
        requireLocalTasks();
        String op = optionalString(params, "operation");
        if (op == null) op = optionalString(params, "action");
        if (op == null) op = optionalString(params, "title") != null ? "set" : "get";
        String lower = op.toLowerCase(Locale.ROOT);
        if ("get".equals(lower)) {
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("goal", getActiveGoal());
            return res;
        }
        if ("clear".equals(lower) || "delete".equals(lower)) {
            this.activeGoal = null;
            saveGoal();
            notifyChanged();
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("cleared", Boolean.TRUE);
            res.put("goal", null);
            return res;
        }
        if ("pause".equals(lower) || "resume".equals(lower) || "complete".equals(lower) || "block".equals(lower) || "configure".equals(lower)) {
            if (this.activeGoal != null) {
                Map<String, Object> updated = new LinkedHashMap<String, Object>(this.activeGoal);
                if ("pause".equals(lower)) {
                    updated.put("status", "paused");
                    updated.put("autoContinue", Boolean.FALSE);
                } else if ("resume".equals(lower)) {
                    updated.put("status", "active");
                    updated.remove("blockerCode");
                    if (params != null && params.has("autoContinue") && !params.get("autoContinue").isNull()) {
                        updated.put("autoContinue", Boolean.valueOf(params.get("autoContinue").asBoolean(true)));
                    }
                } else if ("complete".equals(lower)) {
                    updated.put("status", "completed");
                    updated.put("autoContinue", Boolean.FALSE);
                    String note = optionalString(params, "details");
                    if (note != null) updated.put("completionNote", note);
                } else if ("block".equals(lower)) {
                    updated.put("status", "blocked");
                    updated.put("autoContinue", Boolean.FALSE);
                    String reason = optionalString(params, "reason");
                    if (reason != null) updated.put("blockerCode", reason);
                }
                if (params != null && params.has("autoContinue") && !params.get("autoContinue").isNull()) {
                    updated.put("autoContinue", Boolean.valueOf(params.get("autoContinue").asBoolean(false)));
                }
                if (params != null && params.has("maxGoalRounds") && params.get("maxGoalRounds").isNumber()) {
                    int maxR = Math.max(1, Math.min(20, params.get("maxGoalRounds").asInt(5)));
                    updated.put("maxGoalRounds", Integer.valueOf(maxR));
                }
                long rev = updated.get("revision") instanceof Number ? ((Number) updated.get("revision")).longValue() + 1L : 2L;
                updated.put("revision", Long.valueOf(rev));
                updated.put("updatedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
                this.activeGoal = updated;
                saveGoal();
                notifyChanged();
            }
            return Collections.<String, Object>singletonMap("goal", getActiveGoal());
        }
        // set / update
        String title = requiredString(params, "title");
        String details = optionalString(params, "details");
        boolean autoContinue = params != null && params.has("autoContinue") && params.get("autoContinue").asBoolean(false);
        int maxRounds = params != null && params.has("maxGoalRounds") && params.get("maxGoalRounds").isNumber()
                ? Math.max(1, Math.min(20, params.get("maxGoalRounds").asInt(5)))
                : (this.activeGoal != null && this.activeGoal.get("maxGoalRounds") instanceof Number
                        ? ((Number) this.activeGoal.get("maxGoalRounds")).intValue()
                        : 5);
        long nextRev = this.activeGoal != null && this.activeGoal.get("revision") instanceof Number
                ? ((Number) this.activeGoal.get("revision")).longValue() + 1L : 1L;

        Map<String, Object> goal = new LinkedHashMap<String, Object>();
        goal.put("id", this.activeGoal != null && this.activeGoal.get("id") != null
                ? this.activeGoal.get("id") : ("goal_" + UUID.randomUUID().toString().substring(0, 12)));
        goal.put("title", title);
        goal.put("details", details == null ? "" : details);
        goal.put("status", "active");
        goal.put("autoContinue", Boolean.valueOf(autoContinue));
        goal.put("maxGoalRounds", Integer.valueOf(maxRounds));
        goal.put("roundsStarted", Integer.valueOf(0));
        goal.put("revision", Long.valueOf(nextRev));
        goal.put("updatedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
        this.activeGoal = goal;
        saveGoal();
        notifyChanged();
        return Collections.<String, Object>singletonMap("goal", getActiveGoal());
    }

    synchronized Map<String, Object> tryReserveNextGoalRound() {
        Map<String, Object> g = this.activeGoal;
        if (g == null || !"active".equals(g.get("status")) || !Boolean.TRUE.equals(g.get("autoContinue"))) {
            return null;
        }
        int started = g.get("roundsStarted") instanceof Number ? ((Number) g.get("roundsStarted")).intValue() : 0;
        int maxRounds = g.get("maxGoalRounds") instanceof Number ? ((Number) g.get("maxGoalRounds")).intValue() : 5;
        Map<String, Object> updated = new LinkedHashMap<String, Object>(g);
        if (started >= maxRounds) {
            updated.put("status", "blocked");
            updated.put("autoContinue", Boolean.FALSE);
            updated.put("blockerCode", "round-limit");
            updated.put("updatedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
            this.activeGoal = updated;
            saveGoal();
            notifyChanged();
            return null;
        }
        int nextRound = started + 1;
        updated.put("roundsStarted", Integer.valueOf(nextRound));
        updated.put("updatedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
        this.activeGoal = updated;
        saveGoal();
        notifyChanged();

        Map<String, Object> reservation = new LinkedHashMap<String, Object>();
        reservation.put("goalId", updated.get("id"));
        reservation.put("title", updated.get("title"));
        reservation.put("details", updated.get("details"));
        reservation.put("round", Integer.valueOf(nextRound));
        reservation.put("maxGoalRounds", Integer.valueOf(maxRounds));
        reservation.put("revision", updated.get("revision"));
        return reservation;
    }

    synchronized void disarmGoalContinuationOnInterrupt(String reason) {
        Map<String, Object> g = this.activeGoal;
        if (g == null || !Boolean.TRUE.equals(g.get("autoContinue"))) {
            return;
        }
        Map<String, Object> updated = new LinkedHashMap<String, Object>(g);
        updated.put("autoContinue", Boolean.FALSE);
        if ("aborted".equals(reason)) {
            updated.put("status", "paused");
        }
        updated.put("updatedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
        this.activeGoal = updated;
        saveGoal();
        notifyChanged();
    }

    private void loadSettingsAndGoal() {
        try {
            if (Files.exists(settingsFile)) {
                String raw = new String(Files.readAllBytes(settingsFile), StandardCharsets.UTF_8);
                ObjectNode obj = CliJson.parseObjectOrNull(raw);
                if (obj != null) {
                    String p = safeTrim(CliJson.getString(obj, "profile"));
                    if ("strict".equalsIgnoreCase(p) || "standard".equalsIgnoreCase(p)) {
                        this.closeoutProfile = p.toLowerCase(Locale.ROOT);
                    }
                    if (obj.has("reviewOverride") && !obj.get("reviewOverride").isNull()) {
                        this.reviewOverride = Boolean.valueOf(obj.get("reviewOverride").asBoolean());
                    }
                    if (obj.has("consentOverride") && !obj.get("consentOverride").isNull()) {
                        this.consentOverride = Boolean.valueOf(obj.get("consentOverride").asBoolean());
                    }
                    if (obj.has("autoReviewer") && !obj.get("autoReviewer").isNull()) {
                        this.autoReviewer = obj.get("autoReviewer").asBoolean(true);
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
        try {
            if (Files.exists(goalFile)) {
                String raw = new String(Files.readAllBytes(goalFile), StandardCharsets.UTF_8);
                Map<String, Object> m = HarnessJson.parseMap(raw);
                if (m != null && !m.isEmpty()) {
                    this.activeGoal = new LinkedHashMap<String, Object>(m);
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private void saveSettings() {
        try {
            Files.createDirectories(storeDir);
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("profile", closeoutProfile);
            m.put("reviewOverride", reviewOverride);
            m.put("consentOverride", consentOverride);
            m.put("autoReviewer", autoReviewer);
            Files.write(settingsFile, HarnessJson.toJson(m).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private void saveGoal() {
        try {
            Files.createDirectories(storeDir);
            if (activeGoal == null) {
                Files.deleteIfExists(goalFile);
            } else {
                Files.write(goalFile, HarnessJson.toJson(activeGoal).getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {
        }
    }

    HarnessCommandGateway getGateway() {
        return gateway;
    }

    FleetCenterService getFleetCenter() {
        return fleetCenter;
    }

    /**
     * Builds a compact, bounded (~1200 char max) Harness live context block automatically injected
     * into Harness CEO prompts so the AI starts every turn aware of the active goal, open tasks,
     * active decisions, active facts, and available external runtimes without needing a cold lookup.
     */
    String buildCompactContextWarmup(List<Map<String, Object>> runtimeInstances) {
        RemoteCenterToolRouter.BindingContext remoteBinding = resolveRemoteBindingContext();
        if (remoteBinding != null) {
            RemoteCenterSessionStore store = remoteCenterSessions;
            boolean signedIn = store != null
                    && store.resolveForBinding(remoteBinding.centerId, remoteBinding.centerUrl, remoteBinding.tenantId) != null;
            if (signedIn) {
                return CenterBindingRegistryStore.AUTHORITY_REMOTE_REQUIRED
                        + " 当前工作区已绑定远端中心项目 `" + remoteBinding.projectId + "`（租户 `"
                        + (remoteBinding.tenantId == null ? "default" : remoteBinding.tenantId)
                        + "`）。你作为远端协作中心的**统筹主控**，面对开发、修复、测试、提 PR 或评审需求时："
                        + "（1）先调用 `harness_context_get` 核对远端已有任务、近期执行（`executions`）、在线边缘节点（`nodes`）与已安装身份包（`agentPackages`），禁止写入本地个人账本；"
                        + "使用 harness_fact_record、harness_decision_manage 和 harness_evidence_record 维护项目知识，决策仅可提议和查询。"
                        + "（2）**不要**绕过远端 Hub 在主对话里手工新建本地 worktree 并直接下场修改业务代码或跑依赖安装——应复用/拆分远端任务（`harness_task_manage`），通过 `harness_dispatch_worker` 派发给远端在线节点上已安装的 Worker 身份包（边缘节点会自动创建隔离 worktree、提交分支与 Draft PR），用 `harness_worker_wait` 跟踪完成，提交后通过 `harness_dispatch_reviewer` 派发独立审阅者完成评审与返工闭环；"
                        + "（3）若某个远端执行卡在离线旧节点上（如 409 CONFLICT 或长时间 READY），直接调用 `harness_task_manage(operation=\"recover_execution\", executionId=..., mode=\"REQUEUE\", targetNodeId=<在线节点>)` 或 `operation=\"recover_stale\"`，严禁写临时脚本或调用外部 CLI；"
                        + "（4）仅当 Hub 尚未安装任何 Agent 身份包时，再参考 `localAcpRuntimes` 用一次简短的 `ask_user` 选择题向用户确认引擎与认证方式（严禁让用户手填启动命令/参数/ID/模型或索取明文 API Key），确认后用 `harness_agent_package_manage` 安装。";
            }
            return REMOTE_TASK_GUIDANCE;
        }
        try {
            final StringBuilder sb = new StringBuilder();
            if (activeGoal != null && activeGoal.get("title") != null) {
                sb.append("- Active Goal: ").append(activeGoal.get("title"));
                Object details = activeGoal.get("details");
                if (details != null && !String.valueOf(details).trim().isEmpty()) {
                    sb.append(" (").append(truncateText(String.valueOf(details), 120)).append(")");
                }
                sb.append("\n");
            }
            gateway.incrementalStore().inReadTransaction(ctx -> {
                int shownTasks = 0;
                for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_TASK, null, null)) {
                    TaskRecord t = row == null ? null : row.decode(TaskRecord.class);
                    if (t == null || t.getStatus() == TaskStatus.DONE || t.getStatus() == TaskStatus.CANCELLED) {
                        continue;
                    }
                    if (shownTasks == 0) {
                        sb.append("- Open Tasks:\n");
                    }
                    sb.append("  * [").append(t.getStatus()).append("] `").append(t.getTaskId()).append("`: ")
                            .append(truncateText(t.getTitle(), 72)).append("\n");
                    if (++shownTasks >= 5) {
                        break;
                    }
                }
                int shownDecisions = 0;
                for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_DECISION, null, null)) {
                    DecisionRecord d = row == null ? null : row.decode(DecisionRecord.class);
                    if (!ActiveKnowledgeContext.isActiveDecision(d)) {
                        continue;
                    }
                    if (shownDecisions == 0) {
                        sb.append("- Key Decisions:\n");
                    }
                    String dText = d.getQuestion() != null && !d.getQuestion().trim().isEmpty()
                            ? (d.getQuestion() + (d.getChosenOption() != null ? " -> " + d.getChosenOption() : ""))
                            : d.getChosenOption();
                    sb.append("  * [").append(d.getStatus()).append("] ")
                            .append(truncateText(dText, 90)).append("\n");
                    if (++shownDecisions >= 3) {
                        break;
                    }
                }
                int shownFacts = 0;
                for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_FACT, null, null)) {
                    FactRecord f = row == null ? null : row.decode(FactRecord.class);
                    if (!ActiveKnowledgeContext.isActiveFact(f)
                            || f.getStatement() == null || f.getStatement().trim().isEmpty()) {
                        continue;
                    }
                    if (shownFacts == 0) {
                        sb.append("- Verified Facts:\n");
                    }
                    sb.append("  * ").append(truncateText(f.getStatement(), 90)).append("\n");
                    if (++shownFacts >= 3) {
                        break;
                    }
                }
                return null;
            });
            if (runtimeInstances != null && runtimeInstances.size() > 1) {
                List<String> rtNames = new ArrayList<String>();
                for (Map<String, Object> rt : runtimeInstances) {
                    if (rt != null && rt.get("id") != null && !"sdk-default".equals(rt.get("id"))) {
                        rtNames.add(rt.get("id") + "(" + rt.get("runtimeType") + ")");
                    }
                }
                if (!rtNames.isEmpty()) {
                    sb.append("- External Runtimes: ").append(String.join(", ", rtNames)).append("\n");
                }
            }
            java.nio.file.Path memIndex = workspacePath.resolve(".ai4j").resolve("memory").resolve("MEMORY.md");
            if (java.nio.file.Files.isRegularFile(memIndex)) {
                try {
                    String rawMem = new String(java.nio.file.Files.readAllBytes(memIndex), java.nio.charset.StandardCharsets.UTF_8).trim();
                    if (!rawMem.isEmpty()) {
                        sb.append("- Auto-Memory Index (`.ai4j/memory/MEMORY.md`):\n")
                                .append(truncateText(rawMem, 420)).append("\n");
                    }
                } catch (java.io.IOException ignored) {
                }
            }
            if (sb.length() == 0) {
                return null;
            }
            String body = sb.toString().trim();
            if (body.length() > 1150) {
                body = body.substring(0, 1150) + "...";
            }
            return "[Harness Live Context — Auto-Injected Snapshot]\n" + body;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String truncateText(String s, int max) {
        if (s == null) return "";
        String clean = s.replace('\r', ' ').replace('\n', ' ').trim();
        return clean.length() <= max ? clean : clean.substring(0, max) + "...";
    }

    void setOnEscalationAnswered(java.util.function.Function<EscalationRecord, Map<String, Object>> callback) {
        this.onEscalationAnswered = callback;
    }

    void setOnTaskCompleted(java.util.function.Consumer<String> callback) {
        this.onTaskCompleted = callback;
    }

    void markProgressiveHarnessEngaged() {
        this.progressiveHarnessEngaged = true;
    }

    boolean isProgressiveHarnessExpanded() {
        RemoteCenterToolRouter.BindingContext remoteBinding = resolveRemoteBindingContext();
        if (remoteBinding != null) {
            RemoteCenterSessionStore store = remoteCenterSessions;
            return store != null && store.resolveForBinding(
                    remoteBinding.centerId, remoteBinding.centerUrl, remoteBinding.tenantId) != null;
        }
        if (progressiveHarnessEngaged || activeGoal != null || activeExecutionId != null) {
            return true;
        }
        try {
            List<TaskRecord> tasks = gateway.listTasks(scopeKey);
            for (TaskRecord t : tasks) {
                if (t != null && t.getStatus() != TaskStatus.DONE && t.getStatus() != TaskStatus.CANCELLED) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    AgentToolRegistry getToolRegistry() {
        return () -> requiresRemoteCenter() ? RemoteKnowledgeTools.forHub(toolRegistry.getTools()) : toolRegistry.getTools();
    }

    ToolExecutor getToolExecutor() {
        return new ToolExecutor() {
            @Override
            public String execute(AgentToolCall call) throws Exception {
                if (call == null || !RemoteKnowledgeTools.isManagementTool(call.getName())) {
                    return null;
                }
                RemoteCenterToolRouter.BindingContext remoteBinding = resolveRemoteBindingContext();
                if (remoteBinding != null) {
                    RemoteCenterSessionStore.Session session = resolveRemoteSessionOrThrow(remoteBinding);
                    List<Map<String, Object>> localAcps = localAcpRuntimesSupplier == null ? null : localAcpRuntimesSupplier.get();
                    return remoteToolRouter.executeManagementTool(call, remoteBinding, session, localAcps);
                }
                if (RemoteKnowledgeTools.DECISION_MANAGE.equals(call.getName())) {
                    throw new IllegalStateException("REMOTE_CENTER_REQUIRED: decision management requires a bound Hub");
                }
                progressiveHarnessEngaged = true;
                HarnessExecutionContext ctx = ensureActiveExecutionContext();
                HarnessManagementToolExecutor delegate = new HarnessManagementToolExecutor(ctx);
                String output = delegate.execute(call);
                HarnessPrimarySessionSupport.bindToolCreatedTaskSession(gateway, call, output, ctx);
                synchronized (contextLock) {
                    if (ctx.getTaskId() != null) activeTaskId = ctx.getTaskId();
                }
                if (HarnessToolNames.SUBMISSION_REQUEST.equals(call.getName())) finalizeExecutionAfterSubmission(ctx.getExecutionId());
                if (ctx.getTaskId() != null && !HarnessToolNames.CONTEXT_GET.equals(call.getName())) {
                    materializeTaskPackage(ctx.getTaskId(), "Tool " + call.getName() + " updated task state.");
                }
                if (!HarnessToolNames.CONTEXT_GET.equals(call.getName())) notifyChanged();
                return output;
            }
        };
    }

    /**
     * Ensures there is an active, leased Execution bound to the current chat session so the agent
     * can create tasks, attach facts/evidence/decisions, checkpoint, escalate, and submit cleanly.
     */
    HarnessExecutionContext ensureActiveExecutionContext() {
        synchronized (contextLock) {
            String currentSession = safeTrim(sessionIdSupplier == null ? null : sessionIdSupplier.get());
            String actorId = safeTrim(actorIdSupplier == null ? null : actorIdSupplier.get());
            if (actorId == null) {
                actorId = "ai4j-agent";
            }
            HarnessActor agentActor = HarnessActor.agent(actorId);

            ExecutionRecord existing = activeExecutionId == null ? null : gateway.getExecution(activeExecutionId);
            boolean needNew = existing == null
                    || (existing.getStatus() != ExecutionStatus.READY && existing.getStatus() != ExecutionStatus.RUNNING
                    && existing.getStatus() != ExecutionStatus.WAITING)
                    || (currentSession != null && activeSessionId != null && !currentSession.equals(activeSessionId));

            if (needNew) {
                // Reuse existing active task only if it is not IN_REVIEW/DONE/CANCELLED
                String reusableTaskId = null;
                if (activeTaskId != null) {
                    TaskRecord t = gateway.getTaskInScope(activeTaskId, scopeKey);
                    if (t != null && (t.getStatus() == TaskStatus.PLANNED || t.getStatus() == TaskStatus.ACTIVE)) {
                        reusableTaskId = t.getTaskId();
                    }
                }
                ExecutionRecord created = gateway.createExecution(HarnessExecutionSpec.builder()
                        .scopeKey(scopeKey)
                        .taskId(reusableTaskId)
                        .sessionId(currentSession)
                        .inputSummary("Interactive Harness mode execution")
                        .targetNodeId("local")
                        .build(), agentActor);
                gateway.claimExecution(created.getExecutionId(), "local-daemon:" + actorId, DEFAULT_LEASE_MS);
                activeExecutionId = created.getExecutionId();
                activeTaskId = created.getTaskId();
                activeSessionId = currentSession;
            } else if (existing.getStatus() == ExecutionStatus.READY) {
                gateway.claimExecution(existing.getExecutionId(), "local-daemon:" + actorId, DEFAULT_LEASE_MS);
            }

            return new HarnessExecutionContext(
                    gateway,
                    activeExecutionId,
                    activeTaskId,
                    currentSession,
                    scopeKey,
                    null,
                    agentActor,
                    null
            );
        }
    }

    void bindActiveTask(String taskId, String executionId) {
        synchronized (contextLock) {
            this.activeTaskId = safeTrim(taskId);
            if (safeTrim(executionId) != null) {
                this.activeExecutionId = safeTrim(executionId);
            }
        }
    }

    private void finalizeExecutionAfterSubmission(String executionId) {
        if (executionId == null) {
            return;
        }
        try {
            ExecutionRecord rec = gateway.getExecution(executionId);
            if (rec != null && (rec.getStatus() == ExecutionStatus.RUNNING || rec.getStatus() == ExecutionStatus.READY)) {
                if (rec.getStatus() == ExecutionStatus.READY) {
                    TaskRecord task = rec.getTaskId() == null ? null : gateway.getTask(rec.getTaskId());
                    if (task != null && (TaskStatus.IN_REVIEW.equals(task.getStatus())
                            || TaskStatus.DONE.equals(task.getStatus())
                            || TaskStatus.CANCELLED.equals(task.getStatus()))) {
                        return;
                    }
                    rec = gateway.claimExecution(executionId, "local-daemon", DEFAULT_LEASE_MS);
                }
                gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                        .executionId(executionId)
                        .leaseId(rec.getLeaseId())
                        .fencingToken(rec.getFencingToken())
                        .status(ExecutionStatus.SUCCEEDED)
                        .outputText("Submitted for external human review and content-pinned consent")
                        .build());
                synchronized (contextLock) {
                    if (executionId.equals(activeExecutionId)) {
                        activeExecutionId = null;
                    }
                }
            }
        } finally {
            dispatchGuard.releaseInFlightPin(executionId);
        }
    }

    // ---- Read / Control Plane Projections ----

    /**
     * Automatically bootstraps an initial baseline governance ledger when a project workspace
     * enters Harness CEO mode for the first time (stateVersion == 0), so the ledger immediately
     * reflects active constraints without waiting for the first task creation.
     */
    synchronized boolean ensureBaselineInitialized() {
        if (requiresRemoteCenter()) return false;
        boolean hasAnyDomainRecord = !gateway.listTasks(scopeKey).isEmpty()
                || !gateway.listFactsInScope(scopeKey).isEmpty()
                || !gateway.listDecisionsInScope(scopeKey).isEmpty()
                || !filterWorksInScope(gateway.getState()).isEmpty();
        if (hasAnyDomainRecord) {
            return false;
        }
        Path wsName = workspacePath.getFileName();
        String wsLabel = wsName != null ? wsName.toString() : workspacePath.toString();
        String statement = "Harness 治理基线已启用：项目工作区「" + wsLabel
                + "」，签核策略 " + closeoutProfile
                + "，账本持久化于 .ai4j/harness/";
        gateway.recordFact(
                HarnessFactSpec.builder()
                        .scopeKey(scopeKey)
                        .statement(statement)
                        .source("harness-init")
                        .confidence("HIGH")
                        .build(),
                HarnessActor.human("owner"));
        notifyChanged();
        return true;
    }

    Map<String, Object> overview(String actorId) {
        if (requiresRemoteCenter()) {
            Map<String, Object> remote = new LinkedHashMap<String, Object>();
            remote.put("authority", CenterBindingRegistryStore.AUTHORITY_REMOTE_REQUIRED);
            remote.put("degradedToLocal", false);
            remote.put("message", REMOTE_TASK_GUIDANCE);
            remote.put("tasks", Collections.emptyList());
            return remote;
        }
        return HarnessOverviewAssembler.buildOverview(this, actorId);
    }

    // ---- Task & Execution Lifecycle ----

    Map<String, Object> createTask(ObjectNode params) {
        requireLocalTasks();
        String title = requiredString(params, "title");
        String goal = optionalString(params, "goal");
        String plan = optionalString(params, "plan");
        String verticalKind = optionalString(params, "verticalKind");
        if (verticalKind == null) verticalKind = "general";
        String workId = optionalString(params, "workId");
        String targetNodeId = optionalString(params, "targetNodeId");
        String assignedAgentId = optionalString(params, "assignedAgentId");
        HarnessActor actor = resolveActor(params, HarnessActor.human("owner"));
        Map<String, Object> metadata = HarnessPrimarySessionSupport.buildTaskMetadata(params, sessionIdSupplier, true);

        TaskRecord task = gateway.createTask(HarnessTaskSpec.builder()
                .taskId(optionalString(params, "taskId"))
                .scopeKey(scopeKey)
                .title(title)
                .goal(goal == null ? title : goal)
                .plan(plan)
                .workId(workId)
                .verticalKind(verticalKind)
                .targetNodeId(targetNodeId)
                .requiredTags(stringList(params, "requiredTags"))
                .assignedAgentId(assignedAgentId)
                .tags(stringList(params, "tags"))
                .metadata(metadata)
                .build(), actor);

        if (workId != null) {
            try { gateway.attachTaskToWork(workId, task.getTaskId(), actor); } catch (RuntimeException ignored) { }
        }

        ExecutionRecord execution = null;
        RuntimeDispatchGuard.InFlightPin pin = null;
        if (params != null && params.path("autoStart").asBoolean(false)) {
            String targetModel = optionalString(params, "targetModel");
            if (targetModel == null) targetModel = optionalString(params, "model");
            execution = startExecutionInternal(task.getTaskId(), targetNodeId, assignedAgentId, targetModel, actor);
            pin = dispatchGuard.pinFromParams(execution, params);
        }

        materializeTaskPackage(task.getTaskId(), execution != null ? "Task created and started." : "Task created.");
        notifyChanged();
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("task", HarnessPrimarySessionSupport.toTaskMap(task, execution == null ? null : Collections.singletonList(execution)));
        if (execution != null) res.put("execution", toPlainObject(execution));
        if (pin != null) res.put("inFlightPin", pin.toMap());
        HarnessOverlapBridgeSupport.attachCreateReceiptOverlaps(res, gateway, scopeKey, task, optionalString(params, "parentTaskId"));
        return res;
    }

    Map<String, Object> updateTask(ObjectNode params) {
        requireLocalTasks();
        return HarnessPrimarySessionSupport.updateTask(gateway, params, resolveActor(params, HarnessActor.human("owner")),
                this::notifyChanged, id -> materializeTaskPackage(id, "Task updated."));
    }

    Map<String, Object> matchTasks(ObjectNode params) {
        requireLocalTasks();
        return HarnessTaskMatchSupport.matchTasks(gateway.listTasks(scopeKey), params);
    }
    Map<String, Object> recordEvidence(ObjectNode params) {
        requireLocalTasks();
        Map<String, Object> res = HarnessTaskMatchSupport.recordEvidence(gateway, scopeKey, activeExecutionId, params, resolveActor(params, HarnessActor.agent("ai4j-agent")));
        if (res.get("taskId") instanceof String) materializeTaskPackage((String) res.get("taskId"), "Evidence recorded.");
        notifyChanged();
        return res;
    }
    Map<String, Object> previewTaskOverlaps(ObjectNode params) {
        requireLocalTasks();
        return HarnessOverlapBridgeSupport.previewCreateOverlaps(gateway, scopeKey, params);
    }
    Map<String, Object> addTaskRelation(ObjectNode params) {
        requireLocalTasks();
        return HarnessOverlapBridgeSupport.addTaskRelation(gateway, scopeKey, params, resolveActor(params, HarnessActor.human("owner")), this::notifyChanged);
    }

    Map<String, Object> startTask(ObjectNode params) {
        requireLocalTasks();
        String taskId = requiredString(params, "taskId");
        String targetNodeId = optionalString(params, "targetNodeId");
        String workerId = optionalString(params, "workerId");
        String targetModel = optionalString(params, "targetModel");
        if (targetModel == null) targetModel = optionalString(params, "model");
        HarnessActor actor = resolveActor(params, HarnessActor.human("owner"));
        HarnessPrimarySessionSupport.bindPrimarySessionIfRequested(gateway, taskId, params, actor);
        ExecutionRecord exec = startExecutionInternal(taskId, targetNodeId, workerId, targetModel, actor);
        RuntimeDispatchGuard.InFlightPin pin = dispatchGuard.pinFromParams(exec, params);
        materializeTaskPackage(taskId, "Execution started (" + exec.getExecutionId() + ").");
        notifyChanged();
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("execution", toPlainObject(exec));
        if (pin != null) res.put("inFlightPin", pin.toMap());
        res.put("task", HarnessPrimarySessionSupport.toTaskMap(gateway.getTask(taskId), Collections.singletonList(exec)));
        return res;
    }

    private ExecutionRecord startExecutionInternal(String taskId, String targetNodeId, String workerId, HarnessActor actor) {
        return startExecutionInternal(taskId, targetNodeId, workerId, null, actor);
    }

    private ExecutionRecord startExecutionInternal(String taskId, String targetNodeId, String workerId, String targetModel, HarnessActor actor) {
        String effectiveTargetNode = (targetNodeId == null || targetNodeId.trim().isEmpty()) ? "local" : targetNodeId.trim();
        TaskRecord task = gateway.getTask(taskId);
        String summary = (task != null && task.getGoal() != null && !task.getGoal().trim().isEmpty())
                ? task.getGoal().trim()
                : (task != null && task.getTitle() != null ? task.getTitle() : "Started from Harness Control Plane");
        ExecutionRecord created = gateway.createExecution(HarnessExecutionSpec.builder()
                .scopeKey(scopeKey)
                .taskId(taskId)
                .targetNodeId(effectiveTargetNode)
                .targetModel(targetModel)
                .inputSummary(summary)
                .build(), actor);
        // Remote Fleet Edge targets remain READY so the edge daemon can pull & claim via /fleet/executions/pull
        if (!"local".equalsIgnoreCase(effectiveTargetNode)) {
            bindActiveTask(taskId, created.getExecutionId());
            return created;
        }
        ExecutionRecord claimed = gateway.claimExecution(created.getExecutionId(), workerId == null ? "local-daemon" : workerId, DEFAULT_LEASE_MS);
        bindActiveTask(taskId, claimed.getExecutionId());
        return claimed;
    }

    Map<String, Object> transitionTask(ObjectNode params) {
        requireLocalTasks();
        String taskId = requiredString(params, "taskId");
        String statusRaw = requiredString(params, "status");
        String reason = optionalString(params, "reason");
        TaskStatus target = TaskStatus.valueOf(statusRaw.trim().toUpperCase(Locale.ROOT));
        HarnessActor actor = resolveActor(params, HarnessActor.human("owner"));
        HarnessPrimarySessionSupport.bindPrimarySessionIfRequested(gateway, taskId, params, actor);
        TaskRecord updated = gateway.transitionTask(taskId, target, reason, actor);
        materializeTaskPackage(taskId, "Transitioned to " + target.name() + (reason != null ? ": " + reason : "."));
        if (TaskStatus.CANCELLED.equals(target) && this.onTaskCompleted != null) this.onTaskCompleted.accept(taskId);
        notifyChanged();
        return Collections.<String, Object>singletonMap("task", HarnessPrimarySessionSupport.toTaskMap(updated, null));
    }

    Map<String, Object> submitTask(ObjectNode params) {
        requireLocalTasks();
        String taskId = requiredString(params, "taskId");
        TaskRecord task = gateway.getTask(taskId);
        if (task == null) {
            throw new IllegalArgumentException("Task not found: " + taskId);
        }
        String executionId = optionalString(params, "executionId");
        if (executionId == null) {
            executionId = task.getLastExecutionId();
        }
        if (executionId == null) {
            ExecutionRecord started = startExecutionInternal(taskId, task.getTargetNodeId(), "local-daemon",
                    HarnessActor.agent("ai4j-agent"));
            executionId = started.getExecutionId();
        }
        HarnessActor actor = resolveActor(params, HarnessActor.agent("ai4j-agent"));
        String claim = optionalString(params, "completionClaim");
        if (claim == null) {
            claim = "Work completed and ready for independent human review";
        }
        String commitSha = optionalString(params, "commitSha");
        String treeHash = optionalString(params, "treeHash");
        String diffDigest = optionalString(params, "diffDigest");
        boolean commitFromHead = false;
        if (commitSha == null) {
            commitSha = WorkspaceGitRefHelper.captureGitRef(workspacePath, "HEAD");
            commitFromHead = commitSha != null;
        }
        if (treeHash == null && commitSha != null) {
            treeHash = WorkspaceGitRefHelper.captureGitRef(
                    workspacePath, commitFromHead ? "HEAD^{tree}" : (commitSha + "^{tree}"));
        }
        String leaseId = optionalString(params, "leaseId");
        long fencingToken = (params != null && params.has("fencingToken") && params.get("fencingToken").isNumber())
                ? params.get("fencingToken").asLong(0L) : 0L;
        if (leaseId == null && fencingToken <= 0L) {
            ExecutionRecord preExec = gateway.getExecution(executionId);
            if (preExec != null && preExec.getStatus() == ExecutionStatus.READY
                    && !TaskStatus.IN_REVIEW.equals(task.getStatus())
                    && !TaskStatus.DONE.equals(task.getStatus())
                    && !TaskStatus.CANCELLED.equals(task.getStatus())) {
                gateway.claimExecution(executionId, "local-daemon", DEFAULT_LEASE_MS);
            }
        }
        SubmissionRecord sub = gateway.submitTask(taskId, executionId, HarnessSubmissionSpec.builder()
                .completionClaim(claim)
                .verificationNotes(optionalString(params, "verificationNotes"))
                .commitSha(commitSha)
                .treeHash(treeHash)
                .diffDigest(diffDigest)
                .leaseId(leaseId)
                .fencingToken(fencingToken)
                .deliverables(stringList(params, "deliverables"))
                .evidenceIds(stringList(params, "evidenceIds"))
                .knownGaps(stringList(params, "knownGaps"))
                .residualRisks(stringList(params, "residualRisks"))
                .build(), actor);
        finalizeExecutionAfterSubmission(executionId);
        materializeTaskPackage(taskId, "Submitted for review: " + claim);
        notifyChanged();
        decisionsRuntime.triggerPostSubmissionAsync(sub, actor);
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("submission", toPlainObject(sub));
        res.put("task", HarnessPrimarySessionSupport.toTaskMap(gateway.getTask(taskId), null));
        return res;
    }

    // ---- Governance: Typed Execution Review, Content-Pinned Consent & Completion ----

    Map<String, Object> submitExecutionReview(ObjectNode params) {
        requireLocalTasks();
        DaemonAuthContext.assertHumanOrOwnerIfAuthenticated("harness.review.submit");
        String submissionId = requiredString(params, "submissionId");
        String verdictRaw = requiredString(params, "verdict");
        ReviewVerdict verdict = ReviewVerdict.valueOf(verdictRaw.trim().toUpperCase(Locale.ROOT));
        String rationale = optionalString(params, "rationale");
        String summary = optionalString(params, "findingsSummary");
        String submissionDigest = optionalString(params, "submissionDigest");
        HarnessActor reviewer = resolveActor(params, HarnessActor.human("reviewer"));

        List<ReviewFinding> findings = new ArrayList<ReviewFinding>();
        if (params != null && params.has("findings") && params.get("findings").isArray()) {
            ArrayNode arr = (ArrayNode) params.get("findings");
            for (JsonNode n : arr) {
                if (n.isObject()) {
                    String sevRaw = safeTrim(CliJson.getString(n, "severity"));
                    ReviewFinding.Severity sev = ReviewFinding.Severity.WARN;
                    if (sevRaw != null) {
                        try {
                            sev = ReviewFinding.Severity.valueOf(sevRaw.toUpperCase(Locale.ROOT));
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                    String sum = safeTrim(CliJson.getString(n, "summary"));
                    if (sum == null) {
                        sum = safeTrim(CliJson.getString(n, "message"));
                    }
                    findings.add(ReviewFinding.builder()
                            .findingId(CliJson.getString(n, "findingId"))
                            .severity(sev)
                            .location(CliJson.getString(n, "location"))
                            .summary(sum)
                            .build());
                }
            }
        }

        ExecutionReviewRecord rec = gateway.submitExecutionReview(ExecutionReviewSpec.builder()
                .submissionId(submissionId)
                .submissionDigest(submissionDigest)
                .verdict(verdict)
                .findingsSummary(summary == null ? rationale : summary)
                .rationale(rationale)
                .findings(findings)
                .build(), reviewer);
        SubmissionRecord reviewedSub = gateway.getState().getSubmissions().get(submissionId);
        if (reviewedSub != null && reviewedSub.getTaskId() != null) {
            materializeTaskPackage(reviewedSub.getTaskId(), "Review recorded (" + verdict.name() + ").");
        }
        notifyChanged();
        return Collections.<String, Object>singletonMap("review", toPlainObject(rec));
    }

    Map<String, Object> signConsent(ObjectNode params) {
        requireLocalTasks();
        DaemonAuthContext.assertHumanOrOwnerIfAuthenticated("harness.consent.sign");
        String submissionId = requiredString(params, "submissionId");
        HarnessState state = gateway.getState();
        SubmissionRecord sub = state.getSubmissions().get(submissionId);
        if (sub == null) {
            throw new IllegalArgumentException("Submission not found: " + submissionId);
        }
        String digest = optionalString(params, "submissionDigest");
        if (digest == null) {
            digest = sub.getSubmissionDigest();
        }
        boolean approved = params == null || params.path("approved").asBoolean(true);
        String rationale = optionalString(params, "rationale");
        HarnessActor consenter = resolveActor(params, HarnessActor.human("owner"));

        List<FindingDisposition> dispositions = new ArrayList<FindingDisposition>();
        if (params != null && params.has("dispositions") && params.get("dispositions").isArray()) {
            ArrayNode arr = (ArrayNode) params.get("dispositions");
            for (JsonNode n : arr) {
                if (n.isObject()) {
                    String stRaw = safeTrim(CliJson.getString(n, "status"));
                    if (stRaw == null) {
                        stRaw = safeTrim(CliJson.getString(n, "disposition"));
                    }
                    FindingDisposition.Status st = FindingDisposition.Status.RESOLVED;
                    if (stRaw != null) {
                        st = FindingDisposition.Status.valueOf(stRaw.toUpperCase(Locale.ROOT));
                    }
                    dispositions.add(FindingDisposition.builder()
                            .findingId(CliJson.getString(n, "findingId"))
                            .status(st)
                            .rationale(CliJson.getString(n, "rationale"))
                            .build());
                }
            }
        }

        ContentPinnedConsentRecord consent = gateway.reviewConsent(ContentPinnedConsentSpec.builder()
                .submissionId(submissionId)
                .submissionDigest(digest)
                .approved(approved)
                .rationale(rationale == null ? (approved ? "Approved by human owner" : "Rejected by human owner") : rationale)
                .dispositions(dispositions)
                .build(), consenter);
        if (sub.getTaskId() != null) {
            materializeTaskPackage(sub.getTaskId(), approved ? "Owner consent signed (approved)." : "Owner consent rejected.");
        }
        notifyChanged();
        return Collections.<String, Object>singletonMap("consent", toPlainObject(consent));
    }

    Map<String, Object> completeTask(ObjectNode params) {
        requireLocalTasks();
        DaemonAuthContext.assertHumanOrOwnerIfAuthenticated("harness.task.complete");
        String taskId = requiredString(params, "taskId");
        TaskRecord task = gateway.getTask(taskId);
        if (task == null) {
            throw new IllegalArgumentException("Task not found: " + taskId);
        }
        String submissionId = optionalString(params, "submissionId");
        if (submissionId == null) {
            submissionId = task.getSubmissionId();
        }
        if (submissionId == null) {
            throw new IllegalStateException("Task has no submission to complete: " + taskId);
        }
        HarnessActor actor = resolveActor(params, HarnessActor.human("owner"));
        // Make sure the bound execution is SUCCEEDED if it was still RUNNING
        HarnessState state = gateway.getState();
        SubmissionRecord sub = state.getSubmissions().get(submissionId);
        if (sub != null && sub.getExecutionId() != null) {
            finalizeExecutionAfterSubmission(sub.getExecutionId());
        }
        TaskRecord completed = gateway.completeTask(taskId, submissionId, actor);
        materializeTaskPackage(taskId, "Task completed and closed out.");
        java.util.function.Consumer<String> cleanupHook = this.onTaskCompleted;
        if (cleanupHook != null) {
            cleanupHook.accept(taskId);
        }
        notifyChanged();
        decisionsRuntime.triggerPostCompletionAsync(completed, submissionId, actor);
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("task", HarnessPrimarySessionSupport.toTaskMap(completed, null));
        res.put("deliveryCertificate", buildDeliveryCertificate(taskId, submissionId));
        return res;
    }

    Map<String, Object> deliveryCertificate(ObjectNode params) {
        requireLocalTasks();
        String taskId = requiredString(params, "taskId");
        TaskRecord task = gateway.getTask(taskId);
        if (task == null) {
            throw new IllegalArgumentException("Task not found: " + taskId);
        }
        String submissionId = optionalString(params, "submissionId");
        if (submissionId == null) {
            submissionId = task.getSubmissionId();
        }
        return buildDeliveryCertificate(taskId, submissionId);
    }

    private Map<String, Object> buildDeliveryCertificate(String taskId, String submissionId) {
        HarnessState state = gateway.getState();
        TaskRecord task = state.getTasks().get(taskId);
        SubmissionRecord sub = submissionId == null ? null : state.getSubmissions().get(submissionId);
        List<ExecutionReviewRecord> reviews = submissionId == null
                ? Collections.<ExecutionReviewRecord>emptyList()
                : gateway.listExecutionReviews(submissionId);
        List<ContentPinnedConsentRecord> consents = submissionId == null
                ? Collections.<ContentPinnedConsentRecord>emptyList()
                : gateway.listConsents(submissionId);
        List<EvidenceRecord> taskEvidence = new ArrayList<EvidenceRecord>();
        for (EvidenceRecord e : gateway.listEvidenceInScope(scopeKey)) {
            if (taskId.equals(e.getTaskId())) {
                taskEvidence.add(e);
            }
        }
        Map<String, Object> cert = new LinkedHashMap<String, Object>();
        cert.put("certificateId", "cert_" + taskId + "_" + (submissionId == null ? "none" : submissionId));
        cert.put("issuedAtEpochMs", System.currentTimeMillis());
        cert.put("verified", task != null && task.getStatus() == TaskStatus.DONE);
        cert.put("task", HarnessPrimarySessionSupport.toTaskMap(task, null));
        cert.put("submission", toPlainObject(sub));
        cert.put("submissionDigest", sub == null ? null : sub.getSubmissionDigest());
        cert.put("executionReviews", toPlainObject(reviews));
        cert.put("consents", toPlainObject(consents));
        cert.put("evidence", toPlainObject(taskEvidence));
        return cert;
    }

    // ---- Escalation, Steer, Explain ----

    Map<String, Object> answerEscalation(ObjectNode params) {
        requireLocalTasks();
        String escalationId = requiredString(params, "escalationId");
        String answer = optionalString(params, "answer");
        String selectedOption = optionalString(params, "selectedOption");
        String rationale = optionalString(params, "rationale");
        HarnessActor actor = resolveActor(params, HarnessActor.human("owner"));
        EscalationRecord rec = gateway.answerEscalation(escalationId, answer, selectedOption, rationale, actor);
        notifyChanged();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("escalation", toPlainObject(rec));
        java.util.function.Function<EscalationRecord, Map<String, Object>> wakeHook = this.onEscalationAnswered;
        if (wakeHook != null && rec != null) {
            Map<String, Object> resumed = wakeHook.apply(rec);
            if (resumed != null && !resumed.isEmpty()) {
                out.put("resumedWorker", resumed);
            }
        }
        return out;
    }

    Map<String, Object> steerExecution(ObjectNode params) {
        requireLocalTasks();
        String executionId = requiredString(params, "executionId");
        String instructions = requiredString(params, "instructions");
        ExecutionRecord exec = gateway.getExecution(executionId);
        if (exec == null) {
            throw new IllegalArgumentException("Execution not found: " + executionId);
        }
        long expectedVersion = (params != null && params.has("expectedVersion"))
                ? params.get("expectedVersion").asLong()
                : exec.getVersion();
        String expectedTaskId = optionalString(params, "expectedTaskId");
        if (expectedTaskId == null) {
            expectedTaskId = exec.getTaskId();
        }
        HarnessActor actor = resolveActor(params, HarnessActor.human("owner"));
        SteerRecord steer = gateway.steer(executionId, expectedTaskId, expectedVersion, instructions, actor);
        notifyChanged();
        return Collections.<String, Object>singletonMap("steer", toPlainObject(steer));
    }

    Map<String, Object> explain(ObjectNode params) {
        requireLocalTasks();
        String entityRef = requiredString(params, "entityRef");
        BlockerExplanation exp = gateway.explain(entityRef);
        return Collections.<String, Object>singletonMap("explanation", toPlainObject(exp));
    }

    // ---- Works, Todos, Facts, Decisions, Blueprints, Squads, Audit ----

    Map<String, Object> createWork(ObjectNode params) {
        requireLocalTasks();
        String title = requiredString(params, "title");
        String goal = optionalString(params, "goal");
        String verticalKind = optionalString(params, "verticalKind");
        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        if (verticalKind != null) {
            meta.put("verticalKind", verticalKind);
        }
        WorkRecord work = gateway.createWork(
                optionalString(params, "workId"),
                scopeKey,
                title,
                goal == null ? title : goal,
                meta,
                resolveActor(params, HarnessActor.human("owner")));
        notifyChanged();
        return Collections.<String, Object>singletonMap("work", toPlainObject(work));
    }

    Map<String, Object> createTodo(ObjectNode params) {
        requireLocalTasks();
        String title = requiredString(params, "title");
        String notes = optionalString(params, "notes");
        String verticalKind = optionalString(params, "verticalKind");
        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        if (verticalKind != null) {
            meta.put("verticalKind", verticalKind);
        }
        TodoRecord todo = gateway.createTodo(
                optionalString(params, "todoId"),
                scopeKey,
                title,
                notes,
                meta,
                resolveActor(params, HarnessActor.human("owner")));
        notifyChanged();
        return Collections.<String, Object>singletonMap("todo", toPlainObject(todo));
    }

    Map<String, Object> promoteTodo(ObjectNode params) {
        requireLocalTasks();
        String todoId = requiredString(params, "todoId");
        String verticalKind = optionalString(params, "verticalKind");
        TaskRecord task = gateway.promoteTodoToTask(
                todoId,
                HarnessTaskSpec.builder()
                        .scopeKey(scopeKey)
                        .title(optionalString(params, "title"))
                        .goal(optionalString(params, "goal"))
                        .verticalKind(verticalKind == null ? "general" : verticalKind)
                        .workId(optionalString(params, "workId"))
                        .targetNodeId(optionalString(params, "targetNodeId"))
                        .metadata(HarnessPrimarySessionSupport.buildTaskMetadata(params, sessionIdSupplier, true))
                        .build(),
                resolveActor(params, HarnessActor.human("owner")));
        materializeTaskPackage(task.getTaskId(), "Promoted from todo " + todoId + ".");
        notifyChanged();
        return Collections.<String, Object>singletonMap("task", HarnessPrimarySessionSupport.toTaskMap(task, null));
    }

    Map<String, Object> recordFact(ObjectNode params) {
        requireLocalTasks();
        String statement = requiredString(params, "statement");
        String observedCommit = optionalString(params, "observedCommit");
        if (observedCommit == null) {
            observedCommit = WorkspaceGitRefHelper.captureGitRef(workspacePath, "HEAD");
        }
        FactRecord fact = gateway.recordFact(HarnessFactSpec.builder()
                .scopeKey(scopeKey)
                .taskId(optionalString(params, "taskId"))
                .statement(statement)
                .source(optionalString(params, "source") == null ? "control-plane" : optionalString(params, "source"))
                .confidence(optionalString(params, "confidence") == null ? "high" : optionalString(params, "confidence"))
                .observedCommit(observedCommit)
                .evidenceIds(stringList(params, "evidenceIds"))
                .build(), resolveActor(params, HarnessActor.human("owner")));
        if (fact.getTaskId() != null) {
            materializeTaskPackage(fact.getTaskId(), null);
        }
        notifyChanged();
        return Collections.<String, Object>singletonMap("fact", toPlainObject(fact));
    }

    Map<String, Object> proposeDecision(ObjectNode params) {
        requireLocalTasks();
        String question = requiredString(params, "question");
        String chosenOption = requiredString(params, "chosenOption");
        DecisionRecord decision = gateway.proposeDecision(HarnessDecisionSpec.builder()
                .scopeKey(scopeKey)
                .taskId(optionalString(params, "taskId"))
                .question(question)
                .chosenOption(chosenOption)
                .rationale(optionalString(params, "rationale"))
                .factIds(stringList(params, "factIds"))
                .evidenceIds(stringList(params, "evidenceIds"))
                .build(), resolveActor(params, HarnessActor.human("owner")));
        notifyChanged();
        return Collections.<String, Object>singletonMap("decision", toPlainObject(decision));
    }

    Map<String, Object> resolveDecision(ObjectNode params) {
        requireLocalTasks();
        String decisionId = requiredString(params, "decisionId");
        String statusRaw = requiredString(params, "status");
        DecisionStatus status = DecisionStatus.valueOf(statusRaw.trim().toUpperCase(Locale.ROOT));
        String rationale = optionalString(params, "rationale");
        DecisionRecord decision = gateway.resolveDecision(
                decisionId, status, rationale, resolveActor(params, HarnessActor.human("owner")));
        notifyChanged();
        return Collections.<String, Object>singletonMap("decision", toPlainObject(decision));
    }

    Map<String, Object> reckonDecision(ObjectNode params) {
        requireLocalTasks();
        String decisionId = requiredString(params, "decisionId");
        String summary = optionalString(params, "summary");
        boolean autoRevokeRules = params == null || !params.has("autoRevokeRules")
                || params.get("autoRevokeRules").asBoolean(true);
        HarnessActor actor = resolveActor(params, HarnessActor.owner("owner"));
        if (actor == null || !actor.isPrivilegedSupervisor(true)) {
            throw new io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException(
                    io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED,
                    "Decision reckon requires a human/owner/system principal");
        }
        List<DecisionFulfillment> fulfillments = new ArrayList<DecisionFulfillment>();
        if (params != null && params.has("fulfillments") && params.get("fulfillments").isArray()) {
            for (JsonNode fn : params.get("fulfillments")) {
                if (fn == null || !fn.isObject()) {
                    continue;
                }
                String claimId = safeTrim(fn.path("claimId").asText(null));
                if (claimId == null) {
                    claimId = "overall";
                }
                fulfillments.add(DecisionFulfillment.builder()
                        .claimId(claimId)
                        .satisfied(fn.path("satisfied").asBoolean(true))
                        .evidenceId(safeTrim(fn.path("evidenceId").asText(null)))
                        .notes(safeTrim(fn.path("notes").asText(null)))
                        .observer(actor)
                        .observedAtEpochMs(System.currentTimeMillis())
                        .build());
            }
        } else if (params != null && params.has("satisfied") && !params.get("satisfied").isNull()) {
            boolean satisfied = params.get("satisfied").asBoolean(true);
            String evidenceId = optionalString(params, "evidenceId");
            DecisionRecord existing = gateway.getState().getDecisions().get(decisionId);
            if (existing != null && existing.getClaims() != null && !existing.getClaims().isEmpty()) {
                for (DecisionClaim claim : existing.getClaims()) {
                    if (claim != null && claim.getClaimId() != null) {
                        fulfillments.add(DecisionFulfillment.builder()
                                .claimId(claim.getClaimId())
                                .satisfied(satisfied)
                                .evidenceId(evidenceId)
                                .notes(summary)
                                .observer(actor)
                                .observedAtEpochMs(System.currentTimeMillis())
                                .build());
                    }
                }
            } else {
                fulfillments.add(DecisionFulfillment.builder()
                        .claimId("overall")
                        .satisfied(satisfied)
                        .evidenceId(evidenceId)
                        .notes(summary)
                        .observer(actor)
                        .observedAtEpochMs(System.currentTimeMillis())
                        .build());
            }
        }
        DecisionReckonResult result = gateway.reckonDecision(
                decisionId, fulfillments, autoRevokeRules, summary, actor);
        notifyChanged();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("result", toPlainObject(result));
        out.put("decision", toPlainObject(result == null ? null : result.getDecision()));
        return out;
    }

    Map<String, Object> registerBlueprint(ObjectNode params) {
        requireLocalTasks();
        String name = requiredString(params, "name");
        AgentBlueprintRecord rec = gateway.registerAgentBlueprint(AgentBlueprintSpec.builder()
                .scopeKey(scopeKey)
                .name(name)
                .model(optionalString(params, "model"))
                .description(optionalString(params, "description"))
                .systemPrompt(optionalString(params, "systemPrompt"))
                .allowedTools(stringList(params, "allowedTools"))
                .capabilities(stringList(params, "capabilities"))
                .build(), resolveActor(params, HarnessActor.human("owner")));
        notifyChanged();
        return Collections.<String, Object>singletonMap("blueprint", toPlainObject(rec));
    }

    Map<String, Object> rollbackAgentBlueprint(ObjectNode params) {
        String name = requiredString(params, "name");
        long targetVersion = params != null && params.has("targetVersion")
                ? params.get("targetVersion").asLong(1L) : 1L;
        String reason = optionalString(params, "reason");
        if (reason == null) {
            reason = "Rolled back via Harness control plane";
        }
        AgentBlueprintRecord rec = gateway.rollbackAgentBlueprint(
                name, targetVersion, reason, resolveActor(params, HarnessActor.human("owner")));
        notifyChanged();
        return Collections.<String, Object>singletonMap("blueprint", toPlainObject(rec));
    }

    Map<String, Object> createSchedule(ObjectNode params) {
        requireLocalTasks();
        String name = requiredString(params, "name");
        String modeRaw = optionalString(params, "mode");
        ScheduleMode mode = modeRaw == null
                ? ScheduleMode.DETECT
                : ScheduleMode.valueOf(modeRaw.trim().toUpperCase(Locale.ROOT));
        String cron = optionalString(params, "cronExpression");
        if (cron == null) {
            cron = optionalString(params, "cron");
        }
        if (cron == null) {
            cron = "interval:1800";
        }
        String description = optionalString(params, "description");
        boolean enabled = params == null || !params.has("enabled") || params.get("enabled").asBoolean(true);
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        DoAnythingScheduleRunner.populateScheduleMetadata(params, metadata);
        ScheduleRecord rec = gateway.createSchedule(ScheduleSpec.builder()
                .scheduleId(optionalString(params, "scheduleId"))
                .scopeKey(scopeKey)
                .name(name)
                .mode(mode)
                .cronExpression(cron)
                .description(description)
                .targetNodeId(optionalString(params, "targetNodeId"))
                .enabled(enabled)
                .metadata(metadata)
                .build(), resolveActor(params, HarnessActor.human("owner")));
        notifyChanged();
        return Collections.<String, Object>singletonMap("schedule", toPlainObject(rec));
    }

    Map<String, Object> toggleSchedule(ObjectNode params) {
        requireLocalTasks();
        final String scheduleId = requiredString(params, "scheduleId");
        final boolean enabled = params != null && params.has("enabled") && params.get("enabled").asBoolean(true);
        final ScheduleRecord[] updated = new ScheduleRecord[1];
        store.update(new HarnessStateMutation() {
            @Override
            public HarnessState apply(HarnessState state) {
                ScheduleRecord existing = state.getSchedules().get(scheduleId);
                if (existing == null) {
                    throw new IllegalArgumentException("Schedule not found: " + scheduleId);
                }
                existing.setEnabled(enabled);
                existing.setVersion(Math.max(1L, existing.getVersion()) + 1L);
                updated[0] = existing.copy();
                return state;
            }
        });
        notifyChanged();
        return Collections.<String, Object>singletonMap("schedule", toPlainObject(updated[0]));
    }

    List<ScheduleRecord> listSchedulesInScope() {
        return filterSchedulesInScope(gateway.getState());
    }

    Map<String, Object> startSquadRun(ObjectNode params) {
        requireLocalTasks();
        String objective = requiredString(params, "objective");
        String leaderId = optionalString(params, "leaderId");
        if (leaderId == null) leaderId = "lead-architect";
        int budget = params != null && params.has("leaderTurnBudget")
                ? Math.max(1, params.get("leaderTurnBudget").asInt(4)) : 4;
        String taskId = optionalString(params, "taskId");
        HarnessActor actor = resolveActor(params, HarnessActor.human("owner"));
        HarnessPrimarySessionSupport.bindPrimarySessionIfRequested(gateway, taskId, params, actor);
        SquadRunRecord run = gateway.startSquadRun(SquadRunSpec.builder()
                .scopeKey(scopeKey)
                .taskId(taskId)
                .leaderId(leaderId)
                .objective(objective)
                .leaderTurnBudget(budget)
                .memberIds(stringList(params, "memberIds"))
                .build(), actor);
        notifyChanged();
        return Collections.<String, Object>singletonMap("squadRun", toPlainObject(run));
    }

    Map<String, Object> rebuildProjection() {
        int rebuilt = gateway.rebuildEntitiesFromEvents();
        notifyChanged();
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("rebuiltEntities", rebuilt);
        res.put("writerEpoch", gateway.currentWriterEpoch() == null ? 0L : gateway.currentWriterEpoch().getEpoch());
        return res;
    }

    // ---- Multi-Machine Fleet & Remote Runtime Nodes ----

    Map<String, Object> fleetJoin(ObjectNode params) {
        String nodeId = requiredString(params, "nodeId");
        String displayName = optionalString(params, "displayName");
        String topologyRaw = optionalString(params, "topology");
        FleetTopology topology = topologyRaw == null
                ? FleetTopology.FLEET_EDGE
                : FleetTopology.valueOf(topologyRaw.trim().toUpperCase(Locale.ROOT));
        int maxConcurrent = params != null && params.has("maxConcurrentExecutions")
                ? params.get("maxConcurrentExecutions").asInt(4) : 4;
        List<String> tags = stringList(params, "tags");
        List<String> allowedAgents = stringList(params, "allowedAgents");
        List<String> allowedScopes = stringList(params, "allowedScopeKeys");
        if (allowedScopes.isEmpty()) {
            allowedScopes = Collections.singletonList(scopeKey);
        }
        EdgeJoinResponse resp = fleetCenter.edgeJoin(EdgeJoinRequest.builder()
                .nodeId(nodeId)
                .displayName(displayName == null ? nodeId : displayName)
                .topology(topology)
                .maxConcurrentExecutions(maxConcurrent)
                .tags(tags)
                .allowedAgents(allowedAgents)
                .allowedScopeKeys(allowedScopes)
                .build());
        notifyChanged();
        return Collections.<String, Object>singletonMap("join", toPlainObject(resp));
    }

    Map<String, Object> fleetUnregister(ObjectNode params) {
        String nodeId = requiredString(params, "nodeId");
        boolean force = params != null && params.path("force").asBoolean(false);
        String reason = optionalString(params, "reason");
        UnregisterNodeResult res = fleetCenter.unregisterNode(UnregisterNodeRequest.builder()
                .nodeId(nodeId)
                .force(force)
                .reason(reason == null ? "Operator unregistered node" : reason)
                .build());
        notifyChanged();
        return Collections.<String, Object>singletonMap("unregister", toPlainObject(res));
    }

    List<Map<String, Object>> listAllNodesWithLocal() {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        Map<String, Object> local = new LinkedHashMap<String, Object>();
        local.put("id", "local");
        local.put("name", "本机 Daemon (Local JVM)");
        local.put("baseUrl", "");
        local.put("token", "");
        local.put("isLocal", Boolean.TRUE);
        local.put("status", "online");
        local.put("latencyMs", 0);
        local.put("tags", Arrays.asList("local", "center", "coding", "research", "ops"));
        list.add(local);
        for (Map<String, Object> node : remoteNodes) {
            list.add(new LinkedHashMap<String, Object>(node));
        }
        return list;
    }

    Map<String, Object> addRemoteNode(ObjectNode params) {
        String name = requiredString(params, "name");
        String baseUrl = requiredString(params, "baseUrl").replaceAll("/+$", "");
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            throw new IllegalArgumentException("baseUrl must start with http:// or https://");
        }
        String token = optionalString(params, "token");
        String id = optionalString(params, "id");
        if (id == null) {
            id = "node-" + UUID.randomUUID().toString().substring(0, 8);
        }
        List<String> tags = stringList(params, "tags");
        Map<String, Object> entry = new LinkedHashMap<String, Object>();
        entry.put("id", id);
        entry.put("name", name);
        entry.put("baseUrl", baseUrl);
        entry.put("token", token == null ? "" : token);
        entry.put("isLocal", Boolean.FALSE);
        entry.put("tags", tags);
        entry.put("status", "unknown");
        entry.put("latencyMs", -1);
        entry.put("lastProbeAt", 0L);

        // Replace if id already exists
        removeRemoteNodeById(id);
        remoteNodes.add(entry);
        probeRemoteNodeEntry(entry);
        saveRemoteNodes();
        notifyChanged();
        return Collections.<String, Object>singletonMap("node", new LinkedHashMap<String, Object>(entry));
    }

    Map<String, Object> removeRemoteNode(ObjectNode params) {
        String id = requiredString(params, "id");
        boolean removed = removeRemoteNodeById(id);
        saveRemoteNodes();
        notifyChanged();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("removed", removed);
        return out;
    }

    Map<String, Object> probeRemoteNode(ObjectNode params) {
        String id = requiredString(params, "id");
        if ("local".equals(id)) {
            return Collections.<String, Object>singletonMap("node", listAllNodesWithLocal().get(0));
        }
        for (Map<String, Object> entry : remoteNodes) {
            if (id.equals(entry.get("id"))) {
                probeRemoteNodeEntry(entry);
                saveRemoteNodes();
                notifyChanged();
                return Collections.<String, Object>singletonMap("node", new LinkedHashMap<String, Object>(entry));
            }
        }
        throw new IllegalArgumentException("Remote node not found: " + id);
    }

    private boolean removeRemoteNodeById(String id) {
        for (int i = 0; i < remoteNodes.size(); i++) {
            if (id.equals(remoteNodes.get(i).get("id"))) {
                remoteNodes.remove(i);
                return true;
            }
        }
        return false;
    }

    private void probeRemoteNodeEntry(Map<String, Object> entry) {
        String baseUrl = String.valueOf(entry.get("baseUrl"));
        String token = entry.get("token") == null ? "" : String.valueOf(entry.get("token"));
        long start = System.currentTimeMillis();
        HttpURLConnection conn = null;
        try {
            URL url = new URL(baseUrl + "/health");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(2500);
            if (!token.isEmpty()) {
                conn.setRequestProperty(Ai4jHttpDaemonServer.HEADER_TOKEN, token);
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }
            int code = conn.getResponseCode();
            long elapsed = System.currentTimeMillis() - start;
            entry.put("status", (code >= 200 && code < 300) ? "online" : "error");
            entry.put("httpStatus", code);
            entry.put("latencyMs", elapsed);
            entry.put("lastProbeAt", System.currentTimeMillis());
            entry.put("error", (code >= 200 && code < 300) ? null : ("HTTP " + code));
            drainQuietly(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
        } catch (IOException ex) {
            entry.put("status", "offline");
            entry.put("latencyMs", -1);
            entry.put("lastProbeAt", System.currentTimeMillis());
            entry.put("error", ex.getMessage());
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static void drainQuietly(InputStream in) {
        if (in == null) {
            return;
        }
        byte[] buf = new byte[512];
        try (InputStream stream = in) {
            while (stream.read(buf) >= 0) {
                // drain
            }
        } catch (IOException ignored) {
        }
    }

    private void loadRemoteNodes() {
        remoteNodes.clear();
        if (!Files.exists(remoteNodesFile)) {
            return;
        }
        try {
            String json = new String(Files.readAllBytes(remoteNodesFile), StandardCharsets.UTF_8);
            List<Object> parsed = HarnessJson.parseList(json);
            if (parsed != null) {
                for (Object item : parsed) {
                    if (item instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> m = new LinkedHashMap<String, Object>((Map<String, Object>) item);
                        if (m.get("id") != null && m.get("baseUrl") != null) {
                            remoteNodes.add(m);
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private void saveRemoteNodes() {
        try {
            Path parent = remoteNodesFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(remoteNodesFile, HarnessJson.toJson(remoteNodes).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private void ensureDefaultBlueprintAndLocalNode() {
        try {
            if (gateway.getActiveAgentBlueprint("general-governed-agent") == null) {
                gateway.registerAgentBlueprint(AgentBlueprintSpec.builder()
                        .scopeKey(scopeKey)
                        .name("general-governed-agent")
                        .description("Domain-agnostic Harness 2.0 governed execution identity")
                        .systemPrompt("You are the primary governed worker for this workspace. Execute scoped task plans cleanly, record verified facts/evidence, place readable deliverables under the task package artifacts/ directory, and submit honest completion claims.")
                        .capabilities(Arrays.asList("coding", "research", "ops", "governance", "data"))
                        .allowedTools(HarnessToolNames.all())
                        .build(), HarnessActor.system("bootstrap"));
            }
            if (gateway.getActiveAgentBlueprint("independent-reviewer") == null) {
                gateway.registerAgentBlueprint(AgentBlueprintSpec.builder()
                        .scopeKey(scopeKey)
                        .name("independent-reviewer")
                        .description("Independent objective reviewer for task closeout & regression audits")
                        .systemPrompt("You are an independent reviewer. Verify every completion claim against real code, test output, and deliverables without trusting prior execution assumptions. Record explicit findings and verdict.")
                        .capabilities(Arrays.asList("review", "qa", "governance", "audit"))
                        .allowedTools(HarnessToolNames.all())
                        .build(), HarnessActor.system("bootstrap"));
            }
            if (gateway.getActiveAgentBlueprint("research-analyst") == null) {
                gateway.registerAgentBlueprint(AgentBlueprintSpec.builder()
                        .scopeKey(scopeKey)
                        .name("research-analyst")
                        .description("Non-coding research & synthesis analyst producing comparison matrices and HTML reports")
                        .systemPrompt("You conduct structured research and analysis across code, docs, and data. Record verified Facts with concrete sources and output clean Markdown/HTML reports under the task artifacts/ directory.")
                        .capabilities(Arrays.asList("research", "data", "writing", "analysis"))
                        .allowedTools(HarnessToolNames.all())
                        .build(), HarnessActor.system("bootstrap"));
            }
            HarnessState state = gateway.getState();
            if (state.getFleetNodes() == null || !state.getFleetNodes().containsKey("local")) {
                fleetCenter.edgeJoin(EdgeJoinRequest.builder()
                        .nodeId("local")
                        .displayName("Local JVM Control Center")
                        .topology(FleetTopology.FLEET_CENTER)
                        .maxConcurrentExecutions(8)
                        .tags(Arrays.asList("local", "center", "coding", "research", "ops", "data"))
                        .allowedScopeKeys(Collections.singletonList(scopeKey))
                        .build());
            }
        } catch (RuntimeException ignored) {
        }
    }

    private void notifyChanged() {
        if (onStateChanged != null) {
            try {
                onStateChanged.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    // ---- Scope Filtering & Serialization Helpers ----

    private List<WorkRecord> filterWorksInScope(HarnessState state) {
        List<WorkRecord> list = new ArrayList<WorkRecord>();
        for (WorkRecord w : state.getWorks().values()) { if (w != null && scopeMatches(w.getScopeKey())) list.add(w); }
        return list;
    }

    private List<AgentBlueprintRecord> filterBlueprintsInScope(HarnessState state) {
        List<AgentBlueprintRecord> list = new ArrayList<AgentBlueprintRecord>();
        for (AgentBlueprintRecord b : state.getAgentBlueprints().values()) { if (b != null && scopeMatches(b.getScopeKey())) list.add(b); }
        return list;
    }

    private List<SquadRunRecord> filterSquadRunsInScope(HarnessState state) {
        List<SquadRunRecord> list = new ArrayList<SquadRunRecord>();
        for (SquadRunRecord s : state.getSquadRuns().values()) { if (s != null && scopeMatches(s.getScopeKey())) list.add(s); }
        return list;
    }

    private List<ScheduleRecord> filterSchedulesInScope(HarnessState state) {
        List<ScheduleRecord> list = new ArrayList<ScheduleRecord>();
        if (state.getSchedules() != null) {
            for (ScheduleRecord s : state.getSchedules().values()) { if (s != null && scopeMatches(s.getScopeKey())) list.add(s); }
        }
        return list;
    }

    private boolean scopeMatches(String candidate) {
        String normalized = HarnessSupport.normalizeScope(candidate);
        return normalized == null || scopeKey.equals(normalized);
    }

    private static Object toPlainObject(Object value) {
        if (value == null) {
            return null;
        }
        return HarnessJson.convert(value, Object.class);
    }

    private static HarnessActor resolveActor(ObjectNode params, HarnessActor fallback) {
        return DaemonAuthContext.resolveCurrentActor(fallback);
    }

    private static String requiredString(ObjectNode params, String key) {
        String val = optionalString(params, key);
        if (val == null) {
            throw new IllegalArgumentException("Missing required parameter: " + key);
        }
        return val;
    }

    private static String optionalString(ObjectNode params, String key) {
        if (params == null || !params.has(key)) {
            return null;
        }
        JsonNode node = params.get(key);
        if (node == null || node.isNull()) {
            return null;
        }
        return safeTrim(node.asText());
    }

    private static List<String> stringList(ObjectNode params, String key) {
        if (params == null || !params.has(key)) {
            return new ArrayList<String>();
        }
        JsonNode node = params.get(key);
        List<String> out = new ArrayList<String>();
        if (node != null && node.isArray()) {
            for (JsonNode n : node) {
                String v = safeTrim(n == null ? null : n.asText());
                if (v != null) {
                    out.add(v);
                }
            }
        }
        return out;
    }

    private static String safeTrim(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private Path resolveBuiltinTaskDir(String taskId) {
        String safeId = taskId.replaceAll("[^a-zA-Z0-9._-]", "_");
        return storeDir.resolve("tasks").resolve(safeId).normalize();
    }

    void materializeTaskPackage(String taskId, String progressEntry) {
        if (safeTrim(taskId) == null) {
            return;
        }
        TaskPackageDocManager.materializeTaskPackage(
                storeDir, gateway, scopeKey, resolveBuiltinTaskDir(taskId), taskId, progressEntry);
    }

    List<Map<String, Object>> enrichTasksForUi(List<TaskRecord> tasks) {
        return HarnessOverviewAssembler.enrichTasksForUi(gateway, workspacePath, storeDir, scopeKey, tasks);
    }

    Map<String, Object> readTaskDocs(String taskId) {
        requireLocalTasks();
        Path taskDir = safeTrim(taskId) == null ? null : resolveBuiltinTaskDir(taskId);
        return TaskPackageDocManager.readTaskDocs(storeDir, workspacePath, gateway, scopeKey, taskDir, taskId);
    }

    Map<String, Object> inspectEntity(String kind, String id) {
        requireLocalTasks();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        String normKind = kind == null ? "" : kind.trim().toLowerCase(Locale.ROOT);
        out.put("kind", normKind);
        out.put("id", id);
        if (safeTrim(id) == null) {
            return out;
        }
        if ("preset".equals(normKind)) {
            Map<String, Object> preset = BuiltinHarnessPresets.inspect(id);
            return preset != null ? preset : out;
        }
        HarnessState state = gateway.getState();
        if ("agent".equals(normKind)) {
            for (AgentBlueprintRecord bp : filterBlueprintsInScope(state)) {
                if (id.equals(bp.getName()) || id.equals(bp.getBlueprintId())) {
                    out.put("name", bp.getName());
                    out.put("role", "worker");
                    out.put("instructions", bp.getSystemPrompt());
                    out.put("description", bp.getDescription());
                    out.put("runtimes", bp.getModel() == null ? Collections.emptyList() : Collections.singletonList(bp.getModel()));
                    out.put("skills", bp.getCapabilities() == null ? Collections.emptyList() : bp.getCapabilities());
                    break;
                }
            }
        } else if ("squad".equals(normKind)) {
            for (SquadRunRecord sq : filterSquadRunsInScope(state)) {
                if (id.equals(sq.getSquadRunId())) {
                    out.put("name", sq.getObjective());
                    out.put("leader", sq.getLeaderId());
                    out.put("leaderTurnBudget", Integer.valueOf(sq.getLeaderTurnBudget()));
                    out.put("workers", sq.getMemberIds() == null ? Collections.emptyList() : sq.getMemberIds());
                    out.put("summary", sq.getSynthesisReport());
                    break;
                }
            }
        }
        return out;
    }

    Map<String, Object> storageStatus() { return storageBootstrap.statusSnapshot(); }
    Map<String, Object> runStorageMaintenance() { return storageBootstrap.runMaintenance(); }
    LocalSqliteStoreBootstrap.BootstrapResult getStorageBootstrap() { return storageBootstrap; }

    @Override
    public void close() {
        decisionsRuntime.close();
        gateway.close();
        storageBootstrap.close();
    }
}
