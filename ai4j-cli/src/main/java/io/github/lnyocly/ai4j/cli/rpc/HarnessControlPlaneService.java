package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.cli.CliJson;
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
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.FindingDisposition;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionContext;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessManagementToolExecutor;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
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
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.ScheduleMode;
import io.github.lnyocly.ai4j.harness.ScheduleRecord;
import io.github.lnyocly.ai4j.harness.ScheduleRunRecord;
import io.github.lnyocly.ai4j.harness.ScheduleSpec;
import io.github.lnyocly.ai4j.harness.TenantContext;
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
    private static final List<String> DEFAULT_VERTICALS = Collections.unmodifiableList(Arrays.asList(
            "coding", "research", "ops", "governance", "data", "writing", "general"
    ));

    private final Path workspacePath;
    private final String scopeKey;
    private final Path storeDir;
    private final Path settingsFile;
    private final Path goalFile;
    private final Path remoteNodesFile;
    private final HarnessStore store;
    private final HarnessBlobStore blobStore;
    private final HarnessCommandGateway gateway;
    private final FleetCenterService fleetCenter;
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
        this.scopeKey = this.workspacePath.toString().replace('\\', '/');
        this.sessionIdSupplier = sessionIdSupplier;
        this.actorIdSupplier = actorIdSupplier;
        this.onStateChanged = onStateChanged;

        this.storeDir = this.workspacePath.resolve(".ai4j").resolve("harness");
        this.settingsFile = this.storeDir.resolve("settings.json");
        this.goalFile = this.storeDir.resolve("goal.json");
        loadSettingsAndGoal();

        String harnessId = deriveHarnessId(this.scopeKey);
        this.store = customStore != null
                ? customStore
                : new FileHarnessStore(FileHarnessConfig.builder()
                        .directory(this.storeDir)
                        .harnessId(harnessId)
                        .build());
        this.blobStore = blobStore;
        HarnessContract contract = new HarnessContract() {
            @Override
            public boolean requiresApprovedReview(TaskRecord task, SubmissionRecord submission) {
                return isReviewRequired();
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
                if (actor == null) {
                    return false;
                }
                if (!isConsentRequired()) {
                    return true;
                }
                return HarnessContract.super.mayComplete(actor, submission);
            }
        };
        this.gateway = new HarnessCommandGateway(this.store, contract, HarnessActor.agent("ai4j-agent"));
        if (this.blobStore != null) {
            this.gateway.setBlobStore(this.blobStore);
        }
        this.fleetCenter = new FleetCenterService(this.gateway);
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

    /**
     * Creates a control-plane service backed by {@link JdbcHarnessStore} reusing the caller's
     * {@link DataSource} (e.g. PostgreSQL or H2) and optional {@link HarnessBlobStore}.
     */
    static HarnessControlPlaneService withJdbcStore(Path workspacePath,
                                                    DataSource dataSource,
                                                    String tenantId,
                                                    HarnessBlobStore blobStore,
                                                    Supplier<String> sessionIdSupplier,
                                                    Supplier<String> actorIdSupplier,
                                                    Runnable onStateChanged) {
        if (dataSource == null) {
            throw new IllegalArgumentException("dataSource must not be null");
        }
        Path normalized = workspacePath.toAbsolutePath().normalize();
        String scope = normalized.toString().replace('\\', '/');
        String harnessId = deriveHarnessId(scope);
        String effectiveTenant = TenantContext.normalizeTenantId(
                (tenantId == null || tenantId.trim().isEmpty()) ? TenantContext.DEFAULT_TENANT_ID : tenantId.trim());
        JdbcHarnessStore jdbcStore = JdbcHarnessStore.builder()
                .dataSource(dataSource)
                .tenantId(effectiveTenant)
                .harnessId(harnessId)
                .requireTenantContext(false)
                .autoInitializeSchema(true)
                .build();
        return new HarnessControlPlaneService(
                normalized, sessionIdSupplier, actorIdSupplier, onStateChanged, jdbcStore, blobStore);
    }

    private static String deriveHarnessId(String scopeKey) {
        return "ws-" + Integer.toHexString(scopeKey.toLowerCase(Locale.ROOT).hashCode());
    }

    HarnessStore getStore() {
        return store;
    }

    HarnessBlobStore getBlobStore() {
        return blobStore;
    }

    String getScopeKey() {
        return scopeKey;
    }

    String getActiveTaskId() {
        return activeTaskId;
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
        if (params != null && params.has("review")) {
            this.reviewOverride = params.get("review").isNull() ? null : Boolean.valueOf(params.get("review").asBoolean());
        }
        if (params != null && params.has("consent")) {
            this.consentOverride = params.get("consent").isNull() ? null : Boolean.valueOf(params.get("consent").asBoolean());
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
     * accepted decisions, recent facts, and available external runtimes without needing a cold lookup.
     */
    String buildCompactContextWarmup(List<Map<String, Object>> runtimeInstances) {
        try {
            HarnessState state = gateway.getState();
            StringBuilder sb = new StringBuilder();
            if (activeGoal != null && activeGoal.get("title") != null) {
                sb.append("- Active Goal: ").append(activeGoal.get("title"));
                Object details = activeGoal.get("details");
                if (details != null && !String.valueOf(details).trim().isEmpty()) {
                    sb.append(" (").append(truncateText(String.valueOf(details), 120)).append(")");
                }
                sb.append("\n");
            }
            if (state != null && state.getTasks() != null && !state.getTasks().isEmpty()) {
                int shown = 0;
                for (TaskRecord t : state.getTasks().values()) {
                    if (t == null || t.getStatus() == TaskStatus.DONE || t.getStatus() == TaskStatus.CANCELLED) {
                        continue;
                    }
                    if (shown == 0) {
                        sb.append("- Open Tasks:\n");
                    }
                    sb.append("  * [").append(t.getStatus()).append("] `").append(t.getTaskId()).append("`: ")
                            .append(truncateText(t.getTitle(), 72)).append("\n");
                    if (++shown >= 5) {
                        break;
                    }
                }
            }
            if (state != null && state.getDecisions() != null && !state.getDecisions().isEmpty()) {
                int shown = 0;
                for (DecisionRecord d : state.getDecisions().values()) {
                    if (d == null || d.getStatus() == DecisionStatus.REJECTED) {
                        continue;
                    }
                    if (shown == 0) {
                        sb.append("- Key Decisions:\n");
                    }
                    String dText = d.getQuestion() != null && !d.getQuestion().trim().isEmpty()
                            ? (d.getQuestion() + (d.getChosenOption() != null ? " -> " + d.getChosenOption() : ""))
                            : d.getChosenOption();
                    sb.append("  * [").append(d.getStatus()).append("] ")
                            .append(truncateText(dText, 90)).append("\n");
                    if (++shown >= 3) {
                        break;
                    }
                }
            }
            if (state != null && state.getFacts() != null && !state.getFacts().isEmpty()) {
                int shown = 0;
                for (FactRecord f : state.getFacts().values()) {
                    if (f == null || !f.isValid() || f.getStatement() == null || f.getStatement().trim().isEmpty()) {
                        continue;
                    }
                    if (shown == 0) {
                        sb.append("- Verified Facts:\n");
                    }
                    sb.append("  * ").append(truncateText(f.getStatement(), 90)).append("\n");
                    if (++shown >= 3) {
                        break;
                    }
                }
            }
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

    AgentToolRegistry getToolRegistry() {
        return toolRegistry;
    }

    ToolExecutor getToolExecutor() {
        return new ToolExecutor() {
            @Override
            public String execute(AgentToolCall call) throws Exception {
                if (call == null || !HarnessToolNames.isManagementTool(call.getName())) {
                    return null;
                }
                HarnessExecutionContext ctx = ensureActiveExecutionContext();
                HarnessManagementToolExecutor delegate = new HarnessManagementToolExecutor(ctx);
                String output = delegate.execute(call);
                synchronized (contextLock) {
                    if (ctx.getTaskId() != null) {
                        activeTaskId = ctx.getTaskId();
                    }
                }
                if (HarnessToolNames.SUBMISSION_REQUEST.equals(call.getName())) {
                    finalizeExecutionAfterSubmission(ctx.getExecutionId());
                }
                if (ctx.getTaskId() != null && !HarnessToolNames.CONTEXT_GET.equals(call.getName())) {
                    materializeTaskPackage(ctx.getTaskId(), "Tool " + call.getName() + " updated task state.");
                }
                if (!HarnessToolNames.CONTEXT_GET.equals(call.getName())) {
                    notifyChanged();
                }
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
        ExecutionRecord rec = gateway.getExecution(executionId);
        if (rec != null && (rec.getStatus() == ExecutionStatus.RUNNING || rec.getStatus() == ExecutionStatus.READY)) {
            if (rec.getStatus() == ExecutionStatus.READY) {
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
    }

    // ---- Read / Control Plane Projections ----

    /**
     * Automatically bootstraps an initial baseline governance ledger when a project workspace
     * enters Harness CEO mode for the first time (stateVersion == 0), so the ledger immediately
     * reflects active constraints without waiting for the first task creation.
     */
    synchronized boolean ensureBaselineInitialized() {
        boolean hasAnyDomainRecord = !gateway.listTasks(scopeKey).isEmpty()
                || !gateway.listFactsInScope(scopeKey).isEmpty()
                || !gateway.listDecisionsInScope(scopeKey).isEmpty()
                || !filterWorksInScope(gateway.getState()).isEmpty();
        if (hasAnyDomainRecord) {
            return false;
        }
        String wsLabel = workspacePath.getFileName() != null
                ? workspacePath.getFileName().toString()
                : workspacePath.toString();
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
        String effectiveActor = safeTrim(actorId);
        if (effectiveActor == null) {
            effectiveActor = "owner";
        }
        HarnessState state = gateway.getState();
        SupervisoryAgenda agenda = gateway.projectAgenda(effectiveActor, scopeKey);
        WriterEpochFence fence = gateway.currentWriterEpoch();

        List<TaskRecord> tasks = gateway.listTasks(scopeKey);
        List<ExecutionRecord> executions = filterExecutionsInScope(state);
        List<SubmissionRecord> submissions = filterSubmissionsInScope(state, tasks);
        List<ExecutionReviewRecord> reviews = filterExecutionReviewsInScope(state);
        List<ContentPinnedConsentRecord> consents = filterConsentsInScope(state);
        List<EscalationRecord> escalations = gateway.listEscalations(scopeKey);
        List<FactRecord> facts = gateway.listFactsInScope(scopeKey);
        List<DecisionRecord> decisions = gateway.listDecisionsInScope(scopeKey);
        List<EvidenceRecord> evidence = gateway.listEvidenceInScope(scopeKey);
        List<RelationRecord> relations = gateway.listRelationsInScope(scopeKey);
        List<WorkRecord> works = filterWorksInScope(state);
        List<TodoRecord> todos = filterTodosInScope(state);
        List<AgentBlueprintRecord> blueprints = filterBlueprintsInScope(state);
        List<SquadRunRecord> squadRuns = filterSquadRunsInScope(state);
        List<ScheduleRecord> schedules = filterSchedulesInScope(state);
        List<ScheduleRunRecord> scheduleRuns = filterScheduleRunsInScope(state);
        List<HarnessRule> learnedRules = filterLearnedRulesInScope(state);
        List<FleetNodeRecord> fleetNodes = listFleetNodes(state);
        List<OrphanHandoffExport> orphans = fleetCenter.listOrphanExports(scopeKey);
        List<HarnessEventRecord> rawEvents = gateway.eventsSince(0L, 400);
        if (rawEvents.size() > 400) {
            rawEvents = new ArrayList<HarnessEventRecord>(
                    rawEvents.subList(rawEvents.size() - 400, rawEvents.size()));
        }
        Collections.reverse(rawEvents);
        List<Map<String, Object>> projectedEvents = projectEventsForUi(rawEvents, tasks, executions, submissions, reviews, consents);

        Map<String, Object> workProgress = new LinkedHashMap<String, Object>();
        for (WorkRecord w : works) {
            try {
                WorkProgress wp = gateway.getWorkProgress(w.getWorkId());
                if (wp != null) {
                    workProgress.put(w.getWorkId(), enrichWorkProgress(w, wp, tasks));
                }
            } catch (RuntimeException ignored) {
            }
        }

        List<Map<String, Object>> enrichedTasks = enrichTasksForUi(tasks);
        List<Map<String, Object>> builtinPresets = BuiltinHarnessPresets.listSummaries();
        List<Map<String, Object>> builtinVerticals = buildBuiltinVerticalCatalog();

        int activeTasks = 0;
        int inReviewTasks = 0;
        int doneTasks = 0;
        for (TaskRecord t : tasks) {
            if (t.getStatus() == TaskStatus.ACTIVE || t.getStatus() == TaskStatus.PLANNED) {
                activeTasks++;
            } else if (t.getStatus() == TaskStatus.IN_REVIEW) {
                inReviewTasks++;
            } else if (t.getStatus() == TaskStatus.DONE) {
                doneTasks++;
            }
        }
        int awaitingRulingCount = (agenda == null || agenda.getAwaitingRuling() == null)
                ? 0 : agenda.getAwaitingRuling().size();
        // Also count IN_REVIEW tasks lacking approved consent so UI badge is always accurate
        int pendingConsentCount = 0;
        for (TaskRecord t : tasks) {
            if (t.getStatus() == TaskStatus.IN_REVIEW && t.getSubmissionId() != null) {
                boolean hasApprovedConsent = false;
                for (ContentPinnedConsentRecord c : consents) {
                    if (t.getSubmissionId().equals(c.getSubmissionId()) && c.isApproved()) {
                        hasApprovedConsent = true;
                        break;
                    }
                }
                if (!hasApprovedConsent) {
                    pendingConsentCount++;
                }
            }
        }

        Map<String, Object> stats = new LinkedHashMap<String, Object>();
        stats.put("totalTasks", tasks.size());
        stats.put("activeTasks", activeTasks);
        stats.put("inReviewTasks", inReviewTasks);
        stats.put("doneTasks", doneTasks);
        stats.put("awaitingRuling", Math.max(awaitingRulingCount, pendingConsentCount));
        stats.put("openEscalations", countOpenEscalations(escalations));
        stats.put("facts", facts.size());
        stats.put("decisions", decisions.size());
        stats.put("evidence", evidence.size());
        stats.put("fleetNodes", fleetNodes.size());
        stats.put("remoteConnections", remoteNodes.size() + 1);
        stats.put("blueprints", blueprints.size());
        stats.put("squadRuns", squadRuns.size());
        stats.put("schedules", schedules.size());
        stats.put("learnedRules", learnedRules.size());
        stats.put("presets", builtinPresets.size());
        stats.put("verticals", builtinVerticals.size());
        stats.put("stateVersion", state.getVersion());
        stats.put("writerEpoch", fence == null ? 0L : fence.getEpoch());

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("harnessId", state.getHarnessId());
        out.put("scopeKey", scopeKey);
        out.put("activeTaskId", activeTaskId);
        out.put("activeExecutionId", activeExecutionId);
        out.put("closeoutSettings", getCloseoutSettings());
        out.put("activeGoal", getActiveGoal());
        out.put("verticals", DEFAULT_VERTICALS);
        out.put("verticalCatalog", builtinVerticals);
        out.put("presets", builtinPresets);
        out.put("stats", stats);
        out.put("agenda", toPlainObject(agenda));
        out.put("tasks", enrichedTasks);
        out.put("executions", toPlainObject(executions));
        out.put("submissions", toPlainObject(submissions));
        out.put("executionReviews", toPlainObject(reviews));
        out.put("consents", toPlainObject(consents));
        out.put("escalations", toPlainObject(escalations));
        out.put("facts", toPlainObject(facts));
        out.put("decisions", toPlainObject(decisions));
        out.put("evidence", toPlainObject(evidence));
        out.put("relations", toPlainObject(relations));
        out.put("works", toPlainObject(works));
        out.put("workProgress", workProgress);
        out.put("todos", toPlainObject(todos));
        out.put("agentBlueprints", toPlainObject(blueprints));
        out.put("squadRuns", toPlainObject(squadRuns));
        out.put("schedules", toPlainObject(schedules));
        out.put("scheduleRuns", toPlainObject(scheduleRuns));
        out.put("learnedRules", toPlainObject(learnedRules));
        out.put("fleetNodes", toPlainObject(fleetNodes));
        out.put("orphans", toPlainObject(orphans));
        out.put("remoteNodes", listAllNodesWithLocal());
        out.put("events", projectedEvents);
        return out;
    }

    // ---- Task & Execution Lifecycle ----

    Map<String, Object> createTask(ObjectNode params) {
        String title = requiredString(params, "title");
        String goal = optionalString(params, "goal");
        String plan = optionalString(params, "plan");
        String verticalKind = optionalString(params, "verticalKind");
        if (verticalKind == null) {
            verticalKind = "general";
        }
        String workId = optionalString(params, "workId");
        String targetNodeId = optionalString(params, "targetNodeId");
        String assignedAgentId = optionalString(params, "assignedAgentId");
        List<String> tags = stringList(params, "tags");
        List<String> requiredTags = stringList(params, "requiredTags");
        HarnessActor actor = resolveActor(params, HarnessActor.human("owner"));

        TaskRecord task = gateway.createTask(HarnessTaskSpec.builder()
                .taskId(optionalString(params, "taskId"))
                .scopeKey(scopeKey)
                .title(title)
                .goal(goal == null ? title : goal)
                .plan(plan)
                .workId(workId)
                .verticalKind(verticalKind)
                .targetNodeId(targetNodeId)
                .requiredTags(requiredTags)
                .assignedAgentId(assignedAgentId)
                .tags(tags)
                .build(), actor);

        if (workId != null) {
            try {
                gateway.attachTaskToWork(workId, task.getTaskId(), actor);
            } catch (RuntimeException ignored) {
            }
        }

        ExecutionRecord execution = null;
        if (params != null && params.path("autoStart").asBoolean(false)) {
            execution = startExecutionInternal(task.getTaskId(), targetNodeId, assignedAgentId, actor);
        }

        materializeTaskPackage(task.getTaskId(), execution != null ? "Task created and started." : "Task created.");
        notifyChanged();
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("task", toPlainObject(task));
        if (execution != null) {
            res.put("execution", toPlainObject(execution));
        }
        return res;
    }

    Map<String, Object> startTask(ObjectNode params) {
        String taskId = requiredString(params, "taskId");
        String targetNodeId = optionalString(params, "targetNodeId");
        String workerId = optionalString(params, "workerId");
        HarnessActor actor = resolveActor(params, HarnessActor.human("owner"));
        ExecutionRecord exec = startExecutionInternal(taskId, targetNodeId, workerId, actor);
        materializeTaskPackage(taskId, "Execution started (" + exec.getExecutionId() + ").");
        notifyChanged();
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("execution", toPlainObject(exec));
        res.put("task", toPlainObject(gateway.getTask(taskId)));
        return res;
    }

    private ExecutionRecord startExecutionInternal(String taskId,
                                                   String targetNodeId,
                                                   String workerId,
                                                   HarnessActor actor) {
        String effectiveTargetNode = (targetNodeId == null || targetNodeId.trim().isEmpty()) ? "local" : targetNodeId.trim();
        TaskRecord task = gateway.getTask(taskId);
        String summary = (task != null && task.getGoal() != null && !task.getGoal().trim().isEmpty())
                ? task.getGoal().trim()
                : (task != null && task.getTitle() != null ? task.getTitle() : "Started from Harness Control Plane");
        ExecutionRecord created = gateway.createExecution(HarnessExecutionSpec.builder()
                .scopeKey(scopeKey)
                .taskId(taskId)
                .targetNodeId(effectiveTargetNode)
                .inputSummary(summary)
                .build(), actor);
        // Remote Fleet Edge targets remain READY so the edge daemon can pull & claim via /fleet/executions/pull
        if (!"local".equalsIgnoreCase(effectiveTargetNode)) {
            bindActiveTask(taskId, created.getExecutionId());
            return created;
        }
        String effectiveWorker = workerId == null ? "local-daemon" : workerId;
        ExecutionRecord claimed = gateway.claimExecution(created.getExecutionId(), effectiveWorker, DEFAULT_LEASE_MS);
        bindActiveTask(taskId, claimed.getExecutionId());
        return claimed;
    }

    Map<String, Object> transitionTask(ObjectNode params) {
        String taskId = requiredString(params, "taskId");
        String statusRaw = requiredString(params, "status");
        String reason = optionalString(params, "reason");
        TaskStatus target = TaskStatus.valueOf(statusRaw.trim().toUpperCase(Locale.ROOT));
        TaskRecord updated = gateway.transitionTask(taskId, target, reason, resolveActor(params, HarnessActor.human("owner")));
        materializeTaskPackage(taskId, "Transitioned to " + target.name() + (reason != null ? ": " + reason : "."));
        notifyChanged();
        return Collections.<String, Object>singletonMap("task", toPlainObject(updated));
    }

    Map<String, Object> submitTask(ObjectNode params) {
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
        SubmissionRecord sub = gateway.submitTask(taskId, executionId, HarnessSubmissionSpec.builder()
                .completionClaim(claim)
                .verificationNotes(optionalString(params, "verificationNotes"))
                .deliverables(stringList(params, "deliverables"))
                .evidenceIds(stringList(params, "evidenceIds"))
                .knownGaps(stringList(params, "knownGaps"))
                .residualRisks(stringList(params, "residualRisks"))
                .build(), actor);
        finalizeExecutionAfterSubmission(executionId);
        materializeTaskPackage(taskId, "Submitted for review: " + claim);
        notifyChanged();
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("submission", toPlainObject(sub));
        res.put("task", toPlainObject(gateway.getTask(taskId)));
        return res;
    }

    // ---- Governance: Typed Execution Review, Content-Pinned Consent & Completion ----

    Map<String, Object> submitExecutionReview(ObjectNode params) {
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
                        try {
                            st = FindingDisposition.Status.valueOf(stRaw.toUpperCase(Locale.ROOT));
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                    dispositions.add(FindingDisposition.builder()
                            .findingId(CliJson.getString(n, "findingId"))
                            .status(st)
                            .rationale(CliJson.getString(n, "rationale"))
                            .build());
                }
            }
        } else if (approved) {
            // Auto-cover acknowledged findings if caller explicitly requested approval without explicit disposition list
            List<ExecutionReviewRecord> reviews = gateway.listExecutionReviews(submissionId);
            for (ExecutionReviewRecord r : reviews) {
                if (r.getFindings() != null) {
                    for (ReviewFinding f : r.getFindings()) {
                        if (f != null && f.getFindingId() != null) {
                            dispositions.add(FindingDisposition.builder()
                                    .findingId(f.getFindingId())
                                    .status(FindingDisposition.Status.ACCEPTED_RISK)
                                    .rationale(rationale == null ? "Reviewed and accepted by owner" : rationale)
                                    .build());
                        }
                    }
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
        notifyChanged();
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("task", toPlainObject(completed));
        res.put("deliveryCertificate", buildDeliveryCertificate(taskId, submissionId));
        return res;
    }

    Map<String, Object> deliveryCertificate(ObjectNode params) {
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
        cert.put("task", toPlainObject(task));
        cert.put("submission", toPlainObject(sub));
        cert.put("submissionDigest", sub == null ? null : sub.getSubmissionDigest());
        cert.put("executionReviews", toPlainObject(reviews));
        cert.put("consents", toPlainObject(consents));
        cert.put("evidence", toPlainObject(taskEvidence));
        return cert;
    }

    // ---- Escalation, Steer, Explain ----

    Map<String, Object> answerEscalation(ObjectNode params) {
        String escalationId = requiredString(params, "escalationId");
        String answer = optionalString(params, "answer");
        String selectedOption = optionalString(params, "selectedOption");
        String rationale = optionalString(params, "rationale");
        HarnessActor actor = resolveActor(params, HarnessActor.human("owner"));
        EscalationRecord rec = gateway.answerEscalation(escalationId, answer, selectedOption, rationale, actor);
        notifyChanged();
        return Collections.<String, Object>singletonMap("escalation", toPlainObject(rec));
    }

    Map<String, Object> steerExecution(ObjectNode params) {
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
        String entityRef = requiredString(params, "entityRef");
        BlockerExplanation exp = gateway.explain(entityRef);
        return Collections.<String, Object>singletonMap("explanation", toPlainObject(exp));
    }

    // ---- Works, Todos, Facts, Decisions, Blueprints, Squads, Audit ----

    Map<String, Object> createWork(ObjectNode params) {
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
                        .build(),
                resolveActor(params, HarnessActor.human("owner")));
        materializeTaskPackage(task.getTaskId(), "Promoted from todo " + todoId + ".");
        notifyChanged();
        return Collections.<String, Object>singletonMap("task", toPlainObject(task));
    }

    Map<String, Object> recordFact(ObjectNode params) {
        String statement = requiredString(params, "statement");
        FactRecord fact = gateway.recordFact(HarnessFactSpec.builder()
                .scopeKey(scopeKey)
                .taskId(optionalString(params, "taskId"))
                .statement(statement)
                .source(optionalString(params, "source") == null ? "control-plane" : optionalString(params, "source"))
                .confidence(optionalString(params, "confidence") == null ? "high" : optionalString(params, "confidence"))
                .evidenceIds(stringList(params, "evidenceIds"))
                .build(), resolveActor(params, HarnessActor.human("owner")));
        if (fact.getTaskId() != null) {
            materializeTaskPackage(fact.getTaskId(), null);
        }
        notifyChanged();
        return Collections.<String, Object>singletonMap("fact", toPlainObject(fact));
    }

    Map<String, Object> proposeDecision(ObjectNode params) {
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
        String decisionId = requiredString(params, "decisionId");
        String summary = optionalString(params, "summary");
        boolean autoRevokeRules = params == null || !params.has("autoRevokeRules")
                || params.get("autoRevokeRules").asBoolean(true);
        HarnessActor actor = resolveActor(params, HarnessActor.human("owner"));
        if (actor.isAgent()) {
            // HA invariant: an Agent cannot self-reckon a Decision
            throw new IllegalArgumentException("Decision reckon requires a non-Agent principal (human/owner/system).");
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
        String checkCommand = optionalString(params, "checkCommand");
        if (checkCommand != null) {
            metadata.put("checkCommand", checkCommand);
        }
        String prompt = optionalString(params, "prompt");
        if (prompt != null) {
            metadata.put("prompt", prompt);
        }
        String actionType = optionalString(params, "actionType");
        if (actionType != null) {
            metadata.put("actionType", actionType);
        }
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
        String objective = requiredString(params, "objective");
        String leaderId = optionalString(params, "leaderId");
        if (leaderId == null) {
            leaderId = "lead-architect";
        }
        int budget = params != null && params.has("leaderTurnBudget")
                ? Math.max(1, params.get("leaderTurnBudget").asInt(4)) : 4;
        SquadRunRecord run = gateway.startSquadRun(SquadRunSpec.builder()
                .scopeKey(scopeKey)
                .taskId(optionalString(params, "taskId"))
                .leaderId(leaderId)
                .objective(objective)
                .leaderTurnBudget(budget)
                .memberIds(stringList(params, "memberIds"))
                .build(), resolveActor(params, HarnessActor.human("owner")));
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

    private List<ExecutionRecord> filterExecutionsInScope(HarnessState state) {
        List<ExecutionRecord> list = new ArrayList<ExecutionRecord>();
        for (ExecutionRecord e : state.getExecutions().values()) {
            if (e != null && scopeMatches(e.getScopeKey())) {
                list.add(e);
            }
        }
        Collections.sort(list, new Comparator<ExecutionRecord>() {
            @Override
            public int compare(ExecutionRecord a, ExecutionRecord b) {
                return Long.compare(b.getUpdatedAtEpochMs(), a.getUpdatedAtEpochMs());
            }
        });
        return list;
    }

    private List<SubmissionRecord> filterSubmissionsInScope(HarnessState state, List<TaskRecord> scopeTasks) {
        Map<String, Boolean> taskIds = new LinkedHashMap<String, Boolean>();
        for (TaskRecord t : scopeTasks) {
            taskIds.put(t.getTaskId(), Boolean.TRUE);
        }
        List<SubmissionRecord> list = new ArrayList<SubmissionRecord>();
        for (SubmissionRecord s : state.getSubmissions().values()) {
            if (s != null && taskIds.containsKey(s.getTaskId())) {
                list.add(s);
            }
        }
        Collections.sort(list, new Comparator<SubmissionRecord>() {
            @Override
            public int compare(SubmissionRecord a, SubmissionRecord b) {
                return Long.compare(b.getCreatedAtEpochMs(), a.getCreatedAtEpochMs());
            }
        });
        return list;
    }

    private List<ExecutionReviewRecord> filterExecutionReviewsInScope(HarnessState state) {
        List<ExecutionReviewRecord> list = new ArrayList<ExecutionReviewRecord>();
        for (ExecutionReviewRecord r : state.getExecutionReviews().values()) {
            if (r != null && scopeMatches(r.getScopeKey())) {
                list.add(r);
            }
        }
        Collections.sort(list, new Comparator<ExecutionReviewRecord>() {
            @Override
            public int compare(ExecutionReviewRecord a, ExecutionReviewRecord b) {
                return Long.compare(b.getCreatedAtEpochMs(), a.getCreatedAtEpochMs());
            }
        });
        return list;
    }

    private List<ContentPinnedConsentRecord> filterConsentsInScope(HarnessState state) {
        List<ContentPinnedConsentRecord> list = new ArrayList<ContentPinnedConsentRecord>();
        for (ContentPinnedConsentRecord c : state.getConsents().values()) {
            if (c != null && scopeMatches(c.getScopeKey())) {
                list.add(c);
            }
        }
        Collections.sort(list, new Comparator<ContentPinnedConsentRecord>() {
            @Override
            public int compare(ContentPinnedConsentRecord a, ContentPinnedConsentRecord b) {
                return Long.compare(b.getConsentedAtEpochMs(), a.getConsentedAtEpochMs());
            }
        });
        return list;
    }

    private List<WorkRecord> filterWorksInScope(HarnessState state) {
        List<WorkRecord> list = new ArrayList<WorkRecord>();
        for (WorkRecord w : state.getWorks().values()) {
            if (w != null && scopeMatches(w.getScopeKey())) {
                list.add(w);
            }
        }
        return list;
    }

    private List<TodoRecord> filterTodosInScope(HarnessState state) {
        List<TodoRecord> list = new ArrayList<TodoRecord>();
        for (TodoRecord t : state.getTodos().values()) {
            if (t != null && scopeMatches(t.getScopeKey())) {
                list.add(t);
            }
        }
        return list;
    }

    private List<AgentBlueprintRecord> filterBlueprintsInScope(HarnessState state) {
        List<AgentBlueprintRecord> list = new ArrayList<AgentBlueprintRecord>();
        for (AgentBlueprintRecord b : state.getAgentBlueprints().values()) {
            if (b != null && scopeMatches(b.getScopeKey())) {
                list.add(b);
            }
        }
        return list;
    }

    private List<SquadRunRecord> filterSquadRunsInScope(HarnessState state) {
        List<SquadRunRecord> list = new ArrayList<SquadRunRecord>();
        for (SquadRunRecord s : state.getSquadRuns().values()) {
            if (s != null && scopeMatches(s.getScopeKey())) {
                list.add(s);
            }
        }
        return list;
    }

    private List<ScheduleRecord> filterSchedulesInScope(HarnessState state) {
        List<ScheduleRecord> list = new ArrayList<ScheduleRecord>();
        if (state.getSchedules() != null) {
            for (ScheduleRecord s : state.getSchedules().values()) {
                if (s != null && scopeMatches(s.getScopeKey())) {
                    list.add(s);
                }
            }
        }
        return list;
    }

    private List<ScheduleRunRecord> filterScheduleRunsInScope(HarnessState state) {
        List<ScheduleRunRecord> list = new ArrayList<ScheduleRunRecord>();
        if (state.getScheduleRuns() != null) {
            for (ScheduleRunRecord r : state.getScheduleRuns().values()) {
                if (r != null && scopeMatches(r.getScopeKey())) {
                    list.add(r);
                }
            }
        }
        Collections.sort(list, new Comparator<ScheduleRunRecord>() {
            @Override
            public int compare(ScheduleRunRecord a, ScheduleRunRecord b) {
                return Long.compare(b.getCreatedAtEpochMs(), a.getCreatedAtEpochMs());
            }
        });
        if (list.size() > 60) {
            return new ArrayList<ScheduleRunRecord>(list.subList(0, 60));
        }
        return list;
    }

    private List<HarnessRule> filterLearnedRulesInScope(HarnessState state) {
        List<HarnessRule> list = new ArrayList<HarnessRule>();
        if (state.getLearnedRules() != null) {
            for (HarnessRule r : state.getLearnedRules().values()) {
                if (r != null && scopeMatches(r.getScopeKey())) {
                    list.add(r);
                }
            }
        }
        return list;
    }

    private List<FleetNodeRecord> listFleetNodes(HarnessState state) {
        List<FleetNodeRecord> list = new ArrayList<FleetNodeRecord>();
        for (FleetNodeRecord n : state.getFleetNodes().values()) {
            if (n != null) {
                FleetNodeRecord sanitized = n.copy();
                // Do not expose raw credential tokens in read projections
                sanitized.setCredentialToken(sanitized.getCredentialToken() == null ? null : "***");
                list.add(sanitized);
            }
        }
        return list;
    }

    private static int countOpenEscalations(List<EscalationRecord> list) {
        int count = 0;
        for (EscalationRecord e : list) {
            if (e != null && e.getStatus() != null && "OPEN".equals(e.getStatus().name())) {
                count++;
            }
        }
        return count;
    }

    private boolean scopeMatches(String candidate) {
        return candidate == null || candidate.trim().isEmpty() || scopeKey.equals(candidate);
    }

    private static Object toPlainObject(Object value) {
        if (value == null) {
            return null;
        }
        return HarnessJson.convert(value, Object.class);
    }

    private static HarnessActor resolveActor(ObjectNode params, HarnessActor fallback) {
        String actorRaw = optionalString(params, "actor");
        if (actorRaw == null) {
            return fallback;
        }
        if (actorRaw.startsWith("human:")) {
            return HarnessActor.human(actorRaw.substring("human:".length()));
        }
        if (actorRaw.startsWith("owner:")) {
            return HarnessActor.owner(actorRaw.substring("owner:".length()));
        }
        if (actorRaw.startsWith("agent:")) {
            return HarnessActor.agent(actorRaw.substring("agent:".length()));
        }
        if (actorRaw.startsWith("system:")) {
            return HarnessActor.system(actorRaw.substring("system:".length()));
        }
        return HarnessActor.human(actorRaw);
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

    private static final DateTimeFormatter PROGRESS_TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private Path resolveBuiltinTaskDir(String taskId) {
        String safeId = taskId.replaceAll("[^a-zA-Z0-9._-]", "_");
        return storeDir.resolve("tasks").resolve(safeId).normalize();
    }

    void materializeTaskPackage(String taskId, String progressEntry) {
        if (safeTrim(taskId) == null) {
            return;
        }
        TaskRecord task = gateway.getTaskInScope(taskId, scopeKey);
        if (task == null) {
            return;
        }
        try {
            Path taskDir = resolveBuiltinTaskDir(task.getTaskId());
            if (!taskDir.startsWith(storeDir)) {
                return;
            }
            Files.createDirectories(taskDir);
            Files.createDirectories(taskDir.resolve("artifacts"));

            // 1. task_plan.md
            StringBuilder planMd = new StringBuilder();
            planMd.append("# ").append(task.getTitle() == null ? task.getTaskId() : task.getTitle()).append("\n\n");
            planMd.append("- **Task ID**: `").append(task.getTaskId()).append("`\n");
            planMd.append("- **Status**: `").append(task.getStatus() == null ? "PLANNED" : task.getStatus().name()).append("`\n");
            if (task.getVerticalKind() != null) {
                planMd.append("- **Domain**: `").append(task.getVerticalKind()).append("`\n");
            }
            if (task.getWorkId() != null) {
                planMd.append("- **Workstream**: `").append(task.getWorkId()).append("`\n");
            }
            planMd.append("\n");
            if (task.getGoal() != null && !task.getGoal().trim().isEmpty()) {
                planMd.append("## Goal\n\n").append(task.getGoal().trim()).append("\n\n");
            }
            if (task.getPlan() != null && !task.getPlan().trim().isEmpty()) {
                planMd.append("## Plan\n\n").append(task.getPlan().trim()).append("\n");
            }
            Files.write(taskDir.resolve("task_plan.md"), planMd.toString().getBytes(StandardCharsets.UTF_8));

            // 2. progress.md (append-only log)
            Path progressFile = taskDir.resolve("progress.md");
            if (progressEntry != null && !progressEntry.trim().isEmpty()) {
                String ts = Instant.now().atZone(ZoneId.systemDefault()).format(PROGRESS_TS);
                String header = Files.isRegularFile(progressFile) ? "" : ("# Progress Log\n\n");
                String line = header + "- **" + ts + "** — " + progressEntry.trim() + "\n";
                Files.write(progressFile, line.getBytes(StandardCharsets.UTF_8),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } else if (!Files.isRegularFile(progressFile)) {
                String ts = Instant.ofEpochMilli(Math.max(1L, task.getCreatedAtEpochMs()))
                        .atZone(ZoneId.systemDefault()).format(PROGRESS_TS);
                String initial = "# Progress Log\n\n- **" + ts + "** — Task initialized (`"
                        + (task.getStatus() == null ? "PLANNED" : task.getStatus().name()) + "`).\n";
                Files.write(progressFile, initial.getBytes(StandardCharsets.UTF_8));
            }

            // 3. facts.md
            List<FactRecord> facts = gateway.listFactsInScope(scopeKey);
            StringBuilder factsMd = new StringBuilder();
            for (FactRecord f : facts) {
                if (task.getTaskId().equals(f.getTaskId())) {
                    factsMd.append("- ").append(f.getStatement());
                    if (f.getSource() != null && !f.getSource().trim().isEmpty()) {
                        factsMd.append(" *(source: `").append(f.getSource().trim()).append("`)*");
                    }
                    factsMd.append("\n");
                }
            }
            if (factsMd.length() > 0) {
                Files.write(taskDir.resolve("facts.md"),
                        ("# Verified Facts\n\n" + factsMd.toString()).getBytes(StandardCharsets.UTF_8));
            }

            // 4. review.md & closeout.md when submission exists
            HarnessState state = gateway.getState();
            String subId = task.getSubmissionId();
            SubmissionRecord sub = subId == null ? null : state.getSubmissions().get(subId);
            if (sub != null) {
                List<ExecutionReviewRecord> reviews = gateway.listExecutionReviews(subId);
                List<ContentPinnedConsentRecord> consents = gateway.listConsents(subId);
                if (!reviews.isEmpty() || !consents.isEmpty()) {
                    StringBuilder revMd = new StringBuilder("# Review & Sign-off\n\n");
                    for (ExecutionReviewRecord r : reviews) {
                        revMd.append("## Verdict: `").append(r.getVerdict()).append("`\n\n");
                        if (r.getFindingsSummary() != null) {
                            revMd.append(r.getFindingsSummary()).append("\n\n");
                        }
                        if (r.getRationale() != null && !r.getRationale().equals(r.getFindingsSummary())) {
                            revMd.append("- Rationale: ").append(r.getRationale()).append("\n");
                        }
                        if (r.getFindings() != null && !r.getFindings().isEmpty()) {
                            for (ReviewFinding f : r.getFindings()) {
                                revMd.append("- [").append(f.getSeverity()).append("] ").append(f.getSummary()).append("\n");
                            }
                        }
                        revMd.append("\n");
                    }
                    for (ContentPinnedConsentRecord c : consents) {
                        revMd.append("## Owner Consent: `").append(c.isApproved() ? "APPROVED" : "REJECTED").append("`\n\n");
                        if (c.getRationale() != null) {
                            revMd.append(c.getRationale()).append("\n\n");
                        }
                        if (c.getSubmissionDigest() != null) {
                            revMd.append("- Pinned Digest: `").append(c.getSubmissionDigest()).append("`\n");
                        }
                    }
                    Files.write(taskDir.resolve("review.md"), revMd.toString().getBytes(StandardCharsets.UTF_8));
                }

                StringBuilder closeoutMd = new StringBuilder("# Closeout Summary\n\n");
                closeoutMd.append("- **Status**: `").append(task.getStatus()).append("`\n");
                closeoutMd.append("- **Submission**: `").append(sub.getSubmissionId()).append("`\n");
                if (sub.getSubmissionDigest() != null) {
                    closeoutMd.append("- **Digest**: `").append(sub.getSubmissionDigest()).append("`\n");
                }
                closeoutMd.append("\n## Completion Claim\n\n").append(sub.getCompletionClaim() == null ? "-" : sub.getCompletionClaim()).append("\n\n");
                if (sub.getVerificationNotes() != null && !sub.getVerificationNotes().trim().isEmpty()) {
                    closeoutMd.append("## Verification Notes\n\n").append(sub.getVerificationNotes().trim()).append("\n\n");
                }
                if (sub.getDeliverables() != null && !sub.getDeliverables().isEmpty()) {
                    closeoutMd.append("## Deliverables\n\n");
                    for (String d : sub.getDeliverables()) {
                        closeoutMd.append("- `").append(d).append("`\n");
                    }
                    closeoutMd.append("\n");
                }
                if (sub.getKnownGaps() != null && !sub.getKnownGaps().isEmpty()) {
                    closeoutMd.append("## Known Gaps\n\n");
                    for (String g : sub.getKnownGaps()) {
                        closeoutMd.append("- ").append(g).append("\n");
                    }
                    closeoutMd.append("\n");
                }
                Files.write(taskDir.resolve("closeout.md"), closeoutMd.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> enrichTasksForUi(List<TaskRecord> tasks) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(tasks.size());
        for (TaskRecord t : tasks) {
            Object plain = toPlainObject(t);
            Map<String, Object> item = plain instanceof Map
                    ? new LinkedHashMap<String, Object>((Map<String, Object>) plain)
                    : new LinkedHashMap<String, Object>();
            Path taskDir = resolveBuiltinTaskDir(t.getTaskId());
            if (Files.isDirectory(taskDir)) {
                item.put("packagePath", workspacePath.relativize(taskDir).toString().replace('\\', '/'));
                List<String> artifactNames = listTaskArtifactNames(taskDir);
                if (!artifactNames.isEmpty()) {
                    item.put("artifactNames", artifactNames);
                }
            }
            list.add(item);
        }
        return list;
    }

    private static List<String> listTaskArtifactNames(Path taskDir) {
        List<String> names = new ArrayList<String>();
        try {
            Path artifacts = taskDir.resolve("artifacts");
            if (Files.isDirectory(artifacts)) {
                try (DirectoryStream<Path> ds = Files.newDirectoryStream(artifacts)) {
                    for (Path p : ds) {
                        if (Files.isRegularFile(p) && !p.getFileName().toString().startsWith(".")) {
                            names.add("artifacts/" + p.getFileName().toString());
                        }
                        if (names.size() >= 12) break;
                    }
                }
            }
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(taskDir)) {
                for (Path p : ds) {
                    if (Files.isRegularFile(p)) {
                        String fn = p.getFileName().toString();
                        String lower = fn.toLowerCase(Locale.ROOT);
                        if (!fn.startsWith(".") && (lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".md"))) {
                            names.add(fn);
                        }
                    }
                    if (names.size() >= 16) break;
                }
            }
        } catch (IOException ignored) {
        }
        return names;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> enrichWorkProgress(WorkRecord work, WorkProgress wp, List<TaskRecord> tasks) {
        Object plain = toPlainObject(wp);
        Map<String, Object> m = plain instanceof Map
                ? new LinkedHashMap<String, Object>((Map<String, Object>) plain)
                : new LinkedHashMap<String, Object>();
        int total = wp.getTotalTasks();
        int done = wp.getDoneTasks();
        int active = wp.getActiveTasks();
        int inReview = wp.getInReviewTasks();
        int blocked = wp.getBlockedTasks();
        int cancelled = wp.getCancelledTasks();
        int planned = Math.max(0, total - done - active - inReview - blocked - cancelled);
        m.put("executingTasks", Integer.valueOf(active));
        m.put("pendingTasks", Integer.valueOf(inReview));
        m.put("plannedTasks", Integer.valueOf(planned));
        m.put("completionRatio", Double.valueOf(total > 0 ? ((double) done / (double) total) : 0.0d));
        long lastActivity = work.getUpdatedAtEpochMs();
        for (TaskRecord t : tasks) {
            if (work.getWorkId().equals(t.getWorkId())
                    || (work.getTaskIds() != null && work.getTaskIds().contains(t.getTaskId()))) {
                lastActivity = Math.max(lastActivity, t.getUpdatedAtEpochMs());
            }
        }
        if (lastActivity > 0L) {
            m.put("lastActivityAtEpochMs", Long.valueOf(lastActivity));
        }
        return m;
    }

    private List<Map<String, Object>> projectEventsForUi(List<HarnessEventRecord> events,
                                                         List<TaskRecord> tasks,
                                                         List<ExecutionRecord> executions,
                                                         List<SubmissionRecord> submissions,
                                                         List<ExecutionReviewRecord> reviews,
                                                         List<ContentPinnedConsentRecord> consents) {
        Map<String, String> execToTask = new LinkedHashMap<String, String>();
        for (ExecutionRecord e : executions) {
            if (e != null && e.getExecutionId() != null && e.getTaskId() != null) {
                execToTask.put(e.getExecutionId(), e.getTaskId());
            }
        }
        Map<String, String> subToTask = new LinkedHashMap<String, String>();
        for (SubmissionRecord s : submissions) {
            if (s != null && s.getSubmissionId() != null && s.getTaskId() != null) {
                subToTask.put(s.getSubmissionId(), s.getTaskId());
            }
        }
        Map<String, String> reviewToTask = new LinkedHashMap<String, String>();
        for (ExecutionReviewRecord r : reviews) {
            if (r != null && r.getReviewId() != null && r.getSubmissionId() != null) {
                String tid = subToTask.get(r.getSubmissionId());
                if (tid != null) reviewToTask.put(r.getReviewId(), tid);
            }
        }
        Map<String, String> consentToTask = new LinkedHashMap<String, String>();
        for (ContentPinnedConsentRecord c : consents) {
            if (c != null && c.getConsentId() != null && c.getSubmissionId() != null) {
                String tid = subToTask.get(c.getSubmissionId());
                if (tid != null) consentToTask.put(c.getConsentId(), tid);
            }
        }
        Map<String, Boolean> knownTasks = new LinkedHashMap<String, Boolean>();
        for (TaskRecord t : tasks) {
            if (t != null && t.getTaskId() != null) knownTasks.put(t.getTaskId(), Boolean.TRUE);
        }

        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(events.size());
        for (HarnessEventRecord ev : events) {
            if (ev == null) continue;
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("eventId", ev.getEventId());
            item.put("sequence", Long.valueOf(ev.getSequence()));
            item.put("type", ev.getEventType());
            item.put("eventType", ev.getEventType());
            item.put("timestampEpochMs", Long.valueOf(ev.getTimestampEpochMs()));
            item.put("createdAtEpochMs", Long.valueOf(ev.getTimestampEpochMs()));
            if (ev.getActor() != null && !ev.getActor().trim().isEmpty()) {
                item.put("actor", ev.getActor());
                item.put("actorLabel", ev.getActor());
            }
            String rawEntityId = ev.getEntityId();
            String resolvedTaskId = null;
            if (rawEntityId != null) {
                if (knownTasks.containsKey(rawEntityId)) {
                    resolvedTaskId = rawEntityId;
                } else if (execToTask.containsKey(rawEntityId)) {
                    resolvedTaskId = execToTask.get(rawEntityId);
                } else if (subToTask.containsKey(rawEntityId)) {
                    resolvedTaskId = subToTask.get(rawEntityId);
                } else if (reviewToTask.containsKey(rawEntityId)) {
                    resolvedTaskId = reviewToTask.get(rawEntityId);
                } else if (consentToTask.containsKey(rawEntityId)) {
                    resolvedTaskId = consentToTask.get(rawEntityId);
                }
            }
            if (resolvedTaskId == null && ev.getPayload() != null) {
                Object ptid = ev.getPayload().get("taskId");
                if (ptid != null && !String.valueOf(ptid).trim().isEmpty()) {
                    resolvedTaskId = String.valueOf(ptid).trim();
                } else {
                    Object psid = ev.getPayload().get("submissionId");
                    if (psid != null && subToTask.containsKey(String.valueOf(psid))) {
                        resolvedTaskId = subToTask.get(String.valueOf(psid));
                    }
                }
            }
            if (resolvedTaskId != null) {
                item.put("entityType", "task");
                item.put("entityId", resolvedTaskId);
                item.put("entityRefs", Collections.singletonList("task/" + resolvedTaskId));
            } else {
                item.put("entityType", ev.getEntityType() == null ? "entity" : ev.getEntityType().toLowerCase(Locale.ROOT));
                item.put("entityId", rawEntityId);
            }
            out.add(item);
        }
        return out;
    }

    Map<String, Object> readTaskDocs(String taskId) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("taskId", taskId);
        List<Map<String, Object>> docs = new ArrayList<Map<String, Object>>();
        out.put("docs", docs);
        if (safeTrim(taskId) == null) {
            return out;
        }
        TaskRecord task = gateway.getTaskInScope(taskId, scopeKey);
        if (task == null) {
            return out;
        }
        materializeTaskPackage(task.getTaskId(), null);
        final Path taskDir = resolveBuiltinTaskDir(task.getTaskId());
        if (!Files.isDirectory(taskDir)) {
            return out;
        }
        out.put("packageDir", workspacePath.relativize(taskDir).toString().replace('\\', '/'));

        final List<Path> discovered = new ArrayList<Path>();
        try {
            Files.walkFileTree(taskDir, EnumSet.noneOf(FileVisitOption.class), 6, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(taskDir)) {
                        Path dn = dir.getFileName();
                        if (dn != null && dn.toString().startsWith(".")) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (discovered.size() >= 100) {
                        return FileVisitResult.TERMINATE;
                    }
                    Path fn = file.getFileName();
                    if (fn == null || fn.toString().startsWith(".")) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (isSupportedDocFile(fn.toString())) {
                        discovered.add(file.toAbsolutePath().normalize());
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
        }

        Collections.sort(discovered, new Comparator<Path>() {
            @Override
            public int compare(Path a, Path b) {
                String relA = taskDir.relativize(a).toString().replace('\\', '/');
                String relB = taskDir.relativize(b).toString().replace('\\', '/');
                int rankA = docSortRank(relA);
                int rankB = docSortRank(relB);
                if (rankA != rankB) {
                    return Integer.compare(rankA, rankB);
                }
                return relA.compareToIgnoreCase(relB);
            }
        });

        int maxBytesPerFile = 262144;
        for (Path docFile : discovered) {
            if (!docFile.startsWith(taskDir) || !Files.isRegularFile(docFile)) {
                continue;
            }
            try {
                long totalSize = Files.size(docFile);
                byte[] bytes = readPrefixBytes(docFile, maxBytesPerFile);
                boolean truncated = totalSize > maxBytesPerFile || bytes.length > maxBytesPerFile;
                String content = new String(bytes, 0, Math.min(bytes.length, maxBytesPerFile), StandardCharsets.UTF_8);
                String relInPkg = taskDir.relativize(docFile).toString().replace('\\', '/');
                int slashIdx = relInPkg.lastIndexOf('/');
                String dirPart = slashIdx >= 0 ? relInPkg.substring(0, slashIdx) : "";
                String baseName = slashIdx >= 0 ? relInPkg.substring(slashIdx + 1) : relInPkg;
                Map<String, Object> d = new LinkedHashMap<String, Object>();
                d.put("name", baseName);
                d.put("relativePath", relInPkg);
                d.put("dir", dirPart);
                d.put("kind", detectDocKind(baseName));
                d.put("path", workspacePath.relativize(docFile).toString().replace('\\', '/'));
                d.put("content", content);
                d.put("truncated", Boolean.valueOf(truncated));
                d.put("sizeBytes", Long.valueOf(totalSize));
                docs.add(d);
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    private static boolean isSupportedDocFile(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        return lower.endsWith(".md")
                || lower.endsWith(".markdown")
                || lower.endsWith(".html")
                || lower.endsWith(".htm")
                || lower.endsWith(".json")
                || lower.endsWith(".yaml")
                || lower.endsWith(".yml")
                || lower.endsWith(".txt")
                || lower.endsWith(".log")
                || lower.endsWith(".csv")
                || lower.endsWith(".xml");
    }

    private static String detectDocKind(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "html";
        if (lower.endsWith(".md") || lower.endsWith(".markdown")) return "markdown";
        if (lower.endsWith(".json")) return "json";
        if (lower.endsWith(".yaml") || lower.endsWith(".yml") || lower.endsWith(".xml")) return "code";
        return "text";
    }

    private static int docSortRank(String relPath) {
        String lower = relPath.toLowerCase(Locale.ROOT);
        if (lower.startsWith("artifacts/")) {
            return lower.endsWith(".html") || lower.endsWith(".htm") ? 10 : 12;
        }
        if (lower.startsWith("executions/")) return 20;
        if (lower.contains("/")) return 25;
        if ("closeout.md".equals(lower)) return 30;
        if ("review.md".equals(lower)) return 32;
        if ("task_plan.md".equals(lower)) return 34;
        if ("progress.md".equals(lower)) return 36;
        if ("facts.md".equals(lower)) return 38;
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return 28;
        return 50;
    }

    private static byte[] readPrefixBytes(Path file, int maxBytes) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.min(maxBytes, 4096));
        byte[] buf = new byte[4096];
        int remaining = maxBytes;
        try (InputStream in = Files.newInputStream(file)) {
            while (remaining > 0) {
                int n = in.read(buf, 0, Math.min(buf.length, remaining));
                if (n < 0) break;
                if (n > 0) {
                    baos.write(buf, 0, n);
                    remaining -= n;
                }
            }
        }
        return baos.toByteArray();
    }

    Map<String, Object> inspectEntity(String kind, String id) {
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

    private static List<Map<String, Object>> buildBuiltinVerticalCatalog() {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        for (String v : DEFAULT_VERTICALS) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("id", v);
            item.put("title", v);
            item.put("version", "1.0.0");
            item.put("layer", "builtin");
            item.put("isDefault", Boolean.valueOf("coding".equals(v)));
            item.put("valid", Boolean.TRUE);
            list.add(item);
        }
        return list;
    }

    @Override
    public void close() {
        gateway.close();
    }
}
