package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.ambient.heartbeat.HeartbeatTick;
import io.github.lnyocly.ai4j.ambient.heartbeat.SupervisoryAgenda;
import io.github.lnyocly.ai4j.ambient.heartbeat.SystemOneSentinel;
import io.github.lnyocly.ai4j.ambient.memory.TrustLevel;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.ReckonStatus;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.platform.typesafe.systemone.TypeSafeSystemOneService;
import io.github.lnyocly.ai4j.service.ISystemOneService;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneAnswer;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneModelCard;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneRequest;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneResponse;
import okhttp3.OkHttpClient;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Tier-1 proactive workspace sentinel powered by {@link SystemOneSentinel} with
 * 3-tier adaptive fallback ({@link TypeSafeSystemOneService} Jev -> lightweight
 * {@link AgentModelClient} triage -> deterministic rule triage) plus cursor-based
 * workspace/ledger sensors and an attention budget with negative-feedback cooldowns.
 */
final class ProactiveSentinelBridge {

    static final String BACKEND_HARNESS_DECISIONS = "harness-decisions";
    static final String BACKEND_TYPESAFE_SYSTEMONE = "typesafe-systemone";
    static final String BACKEND_LLM_FALLBACK = "llm-fallback";
    static final String BACKEND_DETERMINISTIC = "deterministic-rules";

    private static final long STALE_REVIEW_MS = 30L * 60L * 1000L;
    private static final long SIGNAL_COOLDOWN_MS = 15L * 60L * 1000L;

    private final Path workspacePath;
    private final HarnessControlPlaneService controlPlane;
    private final Supplier<AgentModelClient> modelClientSupplier;
    private final OkHttpClient okHttpClient;

    private final Object lock = new Object();
    private volatile boolean systemOneEnabled = true;
    private volatile String systemOneApiHost = "https://api.typesafe.ai/";
    private volatile String systemOneApiKey = resolveEnvApiKey();
    private volatile String systemOneModel = "jev-latest";
    private volatile boolean allowLlmFallback = true;
    private volatile int dailyAlertBudget = 12;

    private ISystemOneService customServiceForTest;
    private SystemOneSentinel sentinel;
    private String activeBackend = BACKEND_DETERMINISTIC;
    private String activeProviderId;
    private String activeVendor = "deterministic";
    private String activeModel = "deterministic-rule-sentinel";
    private String activeBaseUrl;
    private String observedDecisionsFingerprint;

    // Cursor & attention budget state
    private String lastGitSignature = null;
    private String lastLedgerSignature = null;
    private LocalDate budgetDay = LocalDate.now();
    private int dailyAlertsUsed = 0;
    private final Map<String, Long> signalCooldownUntilMs = new LinkedHashMap<String, Long>();
    private final Map<String, Integer> dismissedCategoryCounts = new LinkedHashMap<String, Integer>();
    private final List<Map<String, Object>> pendingDigestSignals = new ArrayList<Map<String, Object>>();
    private final List<Map<String, Object>> recentAssessments = new ArrayList<Map<String, Object>>();

    ProactiveSentinelBridge(Path workspacePath,
                            HarnessControlPlaneService controlPlane,
                            Supplier<AgentModelClient> modelClientSupplier) {
        this.workspacePath = workspacePath.toAbsolutePath().normalize();
        this.controlPlane = controlPlane;
        this.modelClientSupplier = modelClientSupplier;
        this.okHttpClient = new OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build();
        if (this.controlPlane != null && this.controlPlane.getDecisionsRuntime() != null) {
            this.controlPlane.getDecisionsRuntime().addChangeListener(this::refreshFromHarnessDecisions);
        }
        synchronized (lock) {
            rebuildSentinelLocked();
        }
    }

    void refreshFromHarnessDecisions() {
        synchronized (lock) {
            ensureSentinelCurrentLocked();
        }
    }

    void setCustomServiceForTest(ISystemOneService customService) {
        synchronized (lock) {
            this.customServiceForTest = customService;
            rebuildSentinelLocked();
        }
    }

    void applyConfig(JsonNode node) {
        if (node == null || !node.isObject()) {
            return;
        }
        synchronized (lock) {
            if (node.has("enabled") && !node.get("enabled").isNull()) {
                this.systemOneEnabled = node.get("enabled").asBoolean(true);
            }
            String host = trimToNull(node.path("apiHost").asText(null));
            if (host != null) {
                this.systemOneApiHost = host.endsWith("/") ? host : (host + "/");
            }
            if (node.has("apiKey") && !node.get("apiKey").isNull()) {
                String k = trimToNull(node.get("apiKey").asText(null));
                if (k != null && !"***".equals(k)) {
                    this.systemOneApiKey = k;
                } else if (k == null) {
                    this.systemOneApiKey = null;
                }
            }
            String m = trimToNull(node.path("model").asText(null));
            if (m != null) {
                this.systemOneModel = m;
            }
            if (node.has("allowLlmFallback") && !node.get("allowLlmFallback").isNull()) {
                this.allowLlmFallback = node.get("allowLlmFallback").asBoolean(true);
            }
            if (node.has("dailyAlertBudget") && node.get("dailyAlertBudget").isNumber()) {
                this.dailyAlertBudget = Math.max(1, Math.min(100, node.get("dailyAlertBudget").asInt(12)));
            }
            rebuildSentinelLocked();
        }
    }

    void exportConfig(Map<String, Object> target) {
        synchronized (lock) {
            Map<String, Object> sys1 = new LinkedHashMap<String, Object>();
            sys1.put("enabled", Boolean.valueOf(systemOneEnabled));
            sys1.put("apiHost", systemOneApiHost);
            sys1.put("apiKey", systemOneApiKey);
            sys1.put("model", systemOneModel);
            sys1.put("allowLlmFallback", Boolean.valueOf(allowLlmFallback));
            sys1.put("dailyAlertBudget", Integer.valueOf(dailyAlertBudget));
            target.put("systemOne", sys1);
        }
    }

    Map<String, Object> statusSnapshot() {
        synchronized (lock) {
            ensureSentinelCurrentLocked();
            resetDailyBudgetIfNeededLocked(Instant.now());
            SystemOneSentinel.SentinelMetrics metrics = sentinel == null
                    ? SystemOneSentinel.SentinelMetrics.builder().build()
                    : sentinel.getMetrics();
            boolean managedByHarness = BACKEND_HARNESS_DECISIONS.equals(activeBackend);
            Map<String, Object> sys1 = new LinkedHashMap<String, Object>();
            sys1.put("enabled", Boolean.valueOf(systemOneEnabled));
            sys1.put("backend", activeBackend);
            sys1.put("backendUsed", activeBackend);
            sys1.put("providerId", activeProviderId);
            sys1.put("vendor", activeVendor);
            sys1.put("model", activeModel != null ? activeModel : systemOneModel);
            sys1.put("baseUrl", activeBaseUrl != null ? activeBaseUrl : systemOneApiHost);
            sys1.put("apiHost", activeBaseUrl != null ? activeBaseUrl : systemOneApiHost);
            sys1.put("managedByHarnessDecisions", Boolean.valueOf(managedByHarness));
            sys1.put("hasApiKey", Boolean.valueOf(managedByHarness || (systemOneApiKey != null && !systemOneApiKey.isEmpty())));
            sys1.put("allowLlmFallback", Boolean.valueOf(allowLlmFallback));
            sys1.put("dailyAlertBudget", Integer.valueOf(dailyAlertBudget));
            sys1.put("dailyAlertsUsed", Integer.valueOf(dailyAlertsUsed));
            sys1.put("totalTicks", Long.valueOf(metrics.getTotalTicks()));
            sys1.put("zeroCostFilteredCount", Long.valueOf(metrics.getZeroCostFilteredCount()));
            sys1.put("systemOneEvaluatedCount", Long.valueOf(metrics.getSystemOneEvaluatedCount()));
            sys1.put("ignoredCount", Long.valueOf(metrics.getIgnoredCount()));
            sys1.put("digestCount", Long.valueOf(metrics.getDigestCount()));
            sys1.put("wakeupCount", Long.valueOf(metrics.getWakeupCount()));
            sys1.put("escalateCount", Long.valueOf(metrics.getEscalateCount()));
            sys1.put("filterRatio", Double.valueOf(metrics.getFilterRatio()));
            sys1.put("pendingDigestCount", Integer.valueOf(pendingDigestSignals.size()));
            sys1.put("recentAssessments", new ArrayList<Map<String, Object>>(recentAssessments));
            return sys1;
        }
    }

    /**
     * Collects delta workspace + Harness ledger signals, routes them through
     * {@link SystemOneSentinel}, enforces negative-feedback & attention budget rules,
     * and returns actionable triage outcomes for the current heartbeat tick.
     */
    EvaluationBatch evaluateWorkspaceSignals(Instant now, boolean manual) {
        Instant ts = now == null ? Instant.now() : now;
        EvaluationBatch batch = new EvaluationBatch();

        List<HeartbeatTick> ticks = collectDeltaTicks(ts);
        SystemOneSentinel currentSentinel;
        String backend;
        String providerId;
        String vendor;
        synchronized (lock) {
            ensureSentinelCurrentLocked();
            resetDailyBudgetIfNeededLocked(ts);
            currentSentinel = this.sentinel;
            backend = this.activeBackend;
            providerId = this.activeProviderId;
            vendor = this.activeVendor;
        }

        for (HeartbeatTick tick : ticks) {
            if (currentSentinel == null) {
                continue;
            }
            SystemOneSentinel.SentinelAssessment assessment = currentSentinel.evaluate(tick);
            SystemOneSentinel.Decision effectiveDecision = applyAttentionAndFeedback(tick, assessment, ts, manual);

            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("tickId", tick.getTickId());
            row.put("source", tick.getSource());
            row.put("summary", tick.getSummary());
            row.put("decision", effectiveDecision.name());
            row.put("rawDecision", assessment.getDecision().name());
            row.put("priority", assessment.getPriority().name());
            row.put("confidence", Double.valueOf(assessment.getConfidence()));
            row.put("urgencyProbability", Double.valueOf(assessment.getUrgencyProbability()));
            row.put("usedSystemOne", Boolean.valueOf(assessment.isUsedSystemOne()));
            row.put("backend", assessment.isUsedSystemOne() ? backend : "zero-cost-filter");
            if (assessment.isUsedSystemOne()) {
                row.put("providerId", providerId);
                row.put("vendor", vendor);
            }
            row.put("reason", assessment.getReason());
            row.put("atEpochMs", Long.valueOf(ts.toEpochMilli()));

            synchronized (lock) {
                if (effectiveDecision != SystemOneSentinel.Decision.IGNORE || tick.getDeltaCount() > 0) {
                    recentAssessments.add(0, row);
                    if (recentAssessments.size() > 15) {
                        recentAssessments.remove(recentAssessments.size() - 1);
                    }
                }
            }

            if (effectiveDecision == SystemOneSentinel.Decision.DIGEST) {
                queueDigestSignal(row);
                batch.digestCount++;
            } else if (effectiveDecision == SystemOneSentinel.Decision.WAKE_MAIN_AGENT) {
                batch.wakeupSignals.add(tick);
                queueDigestSignal(row);
                batch.wakeupCount++;
            } else if (effectiveDecision == SystemOneSentinel.Decision.ESCALATE_OWNER) {
                batch.escalateSignals.add(tick);
                queueDigestSignal(row);
                batch.escalateCount++;
            } else {
                batch.ignoredCount++;
            }
        }
        return batch;
    }

    void recordNegativeFeedback(String sourceCategory, boolean mute) {
        String key = trimToNull(sourceCategory);
        if (key == null) {
            return;
        }
        synchronized (lock) {
            int count = dismissedCategoryCounts.containsKey(key)
                    ? dismissedCategoryCounts.get(key).intValue() : 0;
            dismissedCategoryCounts.put(key, Integer.valueOf(mute ? 99 : (count + 1)));
        }
    }

    List<Map<String, Object>> drainPendingDigests() {
        synchronized (lock) {
            List<Map<String, Object>> copy = new ArrayList<Map<String, Object>>(pendingDigestSignals);
            pendingDigestSignals.clear();
            return copy;
        }
    }

    List<Map<String, Object>> peekPendingDigests() {
        synchronized (lock) {
            return new ArrayList<Map<String, Object>>(pendingDigestSignals);
        }
    }

    List<String> listActiveWorktreeBranches() {
        List<String> list = new ArrayList<String>();
        Path wtRoot = workspacePath.resolve(".worktrees");
        if (!Files.isDirectory(wtRoot)) {
            return list;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(wtRoot)) {
            for (Path child : stream) {
                if (Files.isDirectory(child) && child.getFileName() != null) {
                    list.add(child.getFileName().toString());
                }
            }
        } catch (IOException ignored) {
        }
        Collections.sort(list);
        return list;
    }

    private List<HeartbeatTick> collectDeltaTicks(Instant now) {
        List<HeartbeatTick> ticks = new ArrayList<HeartbeatTick>();
        long nowMs = now.toEpochMilli();

        // Sensor 1: Git / Unmerged Worktrees
        List<String> worktrees = listActiveWorktreeBranches();
        String gitDirty = "";
        if (Files.isDirectory(workspacePath.resolve(".git"))) {
            gitDirty = runQuickGitStatus();
        }
        String nextGitSig = worktrees.size() + "|" + String.join(",", worktrees) + "|" + gitDirty.hashCode();
        String prevGitSig;
        synchronized (lock) {
            prevGitSig = lastGitSignature;
            lastGitSignature = nextGitSig;
        }
        boolean gitChanged = prevGitSig != null && !prevGitSig.equals(nextGitSig);
        if (!worktrees.isEmpty() && (prevGitSig == null || gitChanged)) {
            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            payload.put("worktrees", worktrees);
            payload.put("dirtyLines", Integer.valueOf(gitDirty.isEmpty() ? 0 : gitDirty.split("\\r?\\n").length));
            ticks.add(HeartbeatTick.builder()
                    .tickId("tick_git_" + nowMs)
                    .scopeKey(controlPlane.getScopeKey())
                    .source("sensor:worktree")
                    .cursorBefore(prevGitSig)
                    .cursorAfter(nextGitSig)
                    .deltaCount(worktrees.size())
                    .urgentHint(false)
                    .summary(worktrees.size() + " isolated worktree branch(es) awaiting review/merge: "
                            + String.join(", ", worktrees))
                    .trustLevel(TrustLevel.VERIFIED_TOOL)
                    .occurredAtEpochMs(nowMs)
                    .payload(payload)
                    .build());
        } else {
            // Unchanged no-op tick so SystemOneSentinel records 0-cost filter metric cleanly
            ticks.add(HeartbeatTick.builder()
                    .tickId("tick_git_noop_" + nowMs)
                    .scopeKey(controlPlane.getScopeKey())
                    .source("sensor:worktree")
                    .cursorBefore(nextGitSig)
                    .cursorAfter(nextGitSig)
                    .deltaCount(0)
                    .occurredAtEpochMs(nowMs)
                    .build());
        }

        // Sensor 2: Harness Ledger Anomalies (Blocked Tasks, Stale IN_REVIEW, Open Escalations, Unreckoned Decisions)
        HarnessState state = controlPlane.getGateway().getState();
        List<String> blockedIds = new ArrayList<String>();
        List<String> staleReviewIds = new ArrayList<String>();
        int openEscalations = 0;
        int unreckonedAccepted = 0;
        if (state != null) {
            for (TaskRecord t : state.getTasks().values()) {
                if (t == null) continue;
                if (t.getStatus() == TaskStatus.BLOCKED) {
                    blockedIds.add(t.getTaskId());
                } else if (t.getStatus() == TaskStatus.IN_REVIEW
                        && t.getUpdatedAtEpochMs() > 0L
                        && (nowMs - t.getUpdatedAtEpochMs()) >= STALE_REVIEW_MS) {
                    staleReviewIds.add(t.getTaskId());
                }
            }
            for (EscalationRecord e : state.getEscalations().values()) {
                if (e != null && e.getStatus() != null && "OPEN".equals(e.getStatus().name())) {
                    openEscalations++;
                }
            }
            for (DecisionRecord d : state.getDecisions().values()) {
                if (d != null && d.getStatus() == DecisionStatus.ACCEPTED
                        && (d.getReckonStatus() == null || d.getReckonStatus() == ReckonStatus.UNRECKONED)) {
                    unreckonedAccepted++;
                }
            }
        }
        String nextLedgerSig = blockedIds.size() + ":" + staleReviewIds.size()
                + ":" + openEscalations + ":" + unreckonedAccepted;
        String prevLedgerSig;
        synchronized (lock) {
            prevLedgerSig = lastLedgerSignature;
            lastLedgerSignature = nextLedgerSig;
        }
        boolean hasUrgentLedger = !blockedIds.isEmpty() || openEscalations > 0;
        int ledgerDelta = blockedIds.size() + staleReviewIds.size() + openEscalations;
        boolean ledgerChanged = prevLedgerSig == null || !prevLedgerSig.equals(nextLedgerSig);
        if (ledgerDelta > 0 && ledgerChanged) {
            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            payload.put("blockedTasks", blockedIds);
            payload.put("staleInReviewTasks", staleReviewIds);
            payload.put("openEscalations", Integer.valueOf(openEscalations));
            payload.put("unreckonedDecisions", Integer.valueOf(unreckonedAccepted));
            ticks.add(HeartbeatTick.builder()
                    .tickId("tick_ledger_" + nowMs)
                    .scopeKey(controlPlane.getScopeKey())
                    .source("sensor:ledger")
                    .cursorBefore(prevLedgerSig)
                    .cursorAfter(nextLedgerSig)
                    .deltaCount(ledgerDelta)
                    .urgentHint(hasUrgentLedger)
                    .summary("Ledger check: blocked=" + blockedIds.size()
                            + ", openEscalations=" + openEscalations
                            + ", staleInReview=" + staleReviewIds.size()
                            + ", unreckonedDecisions=" + unreckonedAccepted)
                    .trustLevel(TrustLevel.VERIFIED_TOOL)
                    .occurredAtEpochMs(nowMs)
                    .payload(payload)
                    .build());
        } else {
            ticks.add(HeartbeatTick.builder()
                    .tickId("tick_ledger_noop_" + nowMs)
                    .scopeKey(controlPlane.getScopeKey())
                    .source("sensor:ledger")
                    .cursorBefore(nextLedgerSig)
                    .cursorAfter(nextLedgerSig)
                    .deltaCount(0)
                    .occurredAtEpochMs(nowMs)
                    .build());
        }

        return ticks;
    }

    private SystemOneSentinel.Decision applyAttentionAndFeedback(HeartbeatTick tick,
                                                                  SystemOneSentinel.SentinelAssessment assessment,
                                                                  Instant now,
                                                                  boolean manual) {
        SystemOneSentinel.Decision decision = assessment.getDecision();
        if (decision == SystemOneSentinel.Decision.IGNORE) {
            return SystemOneSentinel.Decision.IGNORE;
        }
        String category = tick.getSource() == null ? "general" : tick.getSource();
        long nowMs = now.toEpochMilli();
        synchronized (lock) {
            // Adaptive negative feedback: repeatedly ignored/dismissed categories demote
            int dismissed = dismissedCategoryCounts.containsKey(category)
                    ? dismissedCategoryCounts.get(category).intValue() : 0;
            if (dismissed >= 3) {
                return SystemOneSentinel.Decision.IGNORE;
            }
            if (dismissed >= 1 && (decision == SystemOneSentinel.Decision.ESCALATE_OWNER
                    || decision == SystemOneSentinel.Decision.WAKE_MAIN_AGENT)) {
                decision = SystemOneSentinel.Decision.DIGEST;
            }
            if (!manual) {
                Long until = signalCooldownUntilMs.get(category);
                if (until != null && nowMs < until.longValue() && decision != SystemOneSentinel.Decision.DIGEST) {
                    return SystemOneSentinel.Decision.DIGEST;
                }
                if (decision == SystemOneSentinel.Decision.ESCALATE_OWNER) {
                    if (dailyAlertsUsed >= dailyAlertBudget) {
                        return SystemOneSentinel.Decision.DIGEST;
                    }
                    dailyAlertsUsed++;
                    signalCooldownUntilMs.put(category, Long.valueOf(nowMs + SIGNAL_COOLDOWN_MS));
                }
            }
        }
        return decision;
    }

    private void queueDigestSignal(Map<String, Object> row) {
        synchronized (lock) {
            pendingDigestSignals.add(row);
            if (pendingDigestSignals.size() > 40) {
                pendingDigestSignals.remove(0);
            }
        }
    }

    private void resetDailyBudgetIfNeededLocked(Instant now) {
        LocalDate today = now.atZone(ZoneId.systemDefault()).toLocalDate();
        if (!today.equals(budgetDay)) {
            budgetDay = today;
            dailyAlertsUsed = 0;
        }
    }

    private void ensureSentinelCurrentLocked() {
        HarnessDecisionsRuntimeService runtime = controlPlane == null ? null : controlPlane.getDecisionsRuntime();
        String fingerprint = runtime == null ? null : runtime.currentSentinelProviderFingerprint();
        if (sentinel == null || (fingerprint != null && !fingerprint.equals(observedDecisionsFingerprint))) {
            rebuildSentinelLocked();
        }
    }

    private void rebuildSentinelLocked() {
        HarnessDecisionsRuntimeService runtime = controlPlane == null ? null : controlPlane.getDecisionsRuntime();
        this.observedDecisionsFingerprint = runtime == null ? null : runtime.currentSentinelProviderFingerprint();
        HarnessDecisionsRuntimeService.ActiveSentinelProvider harnessProvider =
                (customServiceForTest == null && systemOneEnabled && runtime != null)
                        ? runtime.resolveActiveSentinelProvider()
                        : null;

        ISystemOneService service;
        String sentinelModel = systemOneModel;
        if (customServiceForTest != null) {
            service = customServiceForTest;
            this.activeBackend = BACKEND_TYPESAFE_SYSTEMONE;
            this.activeProviderId = null;
            this.activeVendor = "typesafe";
            this.activeModel = systemOneModel;
            this.activeBaseUrl = systemOneApiHost;
        } else if (harnessProvider != null) {
            service = harnessProvider.service;
            this.activeBackend = BACKEND_HARNESS_DECISIONS;
            this.activeProviderId = harnessProvider.providerId;
            this.activeVendor = harnessProvider.vendor == null ? null : harnessProvider.vendor.getCode();
            this.activeModel = harnessProvider.model != null ? harnessProvider.model : systemOneModel;
            this.activeBaseUrl = harnessProvider.baseUrl;
            sentinelModel = this.activeModel;
        } else if (systemOneEnabled && systemOneApiKey != null && !systemOneApiKey.isEmpty()) {
            service = new TypeSafeSystemOneService(
                    okHttpClient,
                    systemOneApiHost,
                    systemOneApiKey,
                    "v1/systemone",
                    "v1/models",
                    systemOneModel);
            this.activeBackend = BACKEND_TYPESAFE_SYSTEMONE;
            this.activeProviderId = null;
            this.activeVendor = "typesafe";
            this.activeModel = systemOneModel;
            this.activeBaseUrl = systemOneApiHost;
        } else if (allowLlmFallback && modelClientSupplier != null && hasLiveModelClientSafe()) {
            service = new LlmFallbackSystemOneService(modelClientSupplier);
            this.activeBackend = BACKEND_LLM_FALLBACK;
            this.activeProviderId = null;
            this.activeVendor = "llm-fallback";
            this.activeModel = "llm-fallback-sentinel";
            this.activeBaseUrl = null;
        } else {
            service = new DeterministicSystemOneService();
            this.activeBackend = BACKEND_DETERMINISTIC;
            this.activeProviderId = null;
            this.activeVendor = "deterministic";
            this.activeModel = "deterministic-rule-sentinel";
            this.activeBaseUrl = null;
        }
        this.sentinel = new SystemOneSentinel(service, sentinelModel, 0.60d, 0.85d);
    }

    private boolean hasLiveModelClientSafe() {
        try {
            return modelClientSupplier != null && modelClientSupplier.get() != null;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private String runQuickGitStatus() {
        try {
            ProcessBuilder pb = new ProcessBuilder(Arrays.asList("git", "status", "--short"));
            pb.directory(workspacePath.toFile());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            InputStream in = p.getInputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (baos.size() < 4096) {
                    baos.write(buf, 0, n);
                }
            }
            if (!p.waitFor(5L, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return "";
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8).trim();
        } catch (Exception ex) {
            return "";
        }
    }

    private static String resolveEnvApiKey() {
        String k = trimToNull(System.getenv("AI4J_SYSTEMONE_API_KEY"));
        if (k != null) {
            return k;
        }
        return trimToNull(System.getenv("TYPESAFE_API_KEY"));
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    static final class EvaluationBatch {
        int ignoredCount;
        int digestCount;
        int wakeupCount;
        int escalateCount;
        final List<HeartbeatTick> wakeupSignals = new ArrayList<HeartbeatTick>();
        final List<HeartbeatTick> escalateSignals = new ArrayList<HeartbeatTick>();
    }

    /**
     * Zero-cost deterministic fallback implementing {@link ISystemOneService}
     * when neither TypeSafe SystemOne nor a live LLM client is configured.
     */
    static final class DeterministicSystemOneService implements ISystemOneService {

        @Override
        public SystemOneResponse evaluate(String baseUrl, String apiKey, SystemOneRequest request) {
            return evaluate(request);
        }

        @Override
        public SystemOneResponse evaluate(SystemOneRequest request) {
            @SuppressWarnings("unchecked")
            Map<String, Object> state = request != null && request.getState() instanceof Map
                    ? (Map<String, Object>) request.getState()
                    : Collections.<String, Object>emptyMap();
            boolean urgentHint = Boolean.TRUE.equals(state.get("urgentHint"));
            String source = state.get("source") == null ? "" : String.valueOf(state.get("source"));
            String summary = state.get("summary") == null ? "" : String.valueOf(state.get("summary")).toLowerCase(Locale.ROOT);
            Object deltaObj = state.get("deltaCount");
            int delta = deltaObj instanceof Number ? ((Number) deltaObj).intValue() : 0;

            String choice = SystemOneSentinel.Decision.IGNORE.name();
            double conf = 0.85d;
            double urgentProb = 0.10d;

            if (urgentHint || summary.contains("failed") || summary.contains("error") || summary.contains("blocked=0") == false && summary.contains("blocked=")) {
                choice = SystemOneSentinel.Decision.WAKE_MAIN_AGENT.name();
                conf = 0.88d;
                urgentProb = 0.72d;
                if (summary.contains("openescalations=0") == false && summary.contains("openescalations=")) {
                    choice = SystemOneSentinel.Decision.ESCALATE_OWNER.name();
                    conf = 0.92d;
                    urgentProb = 0.90d;
                }
            } else if ("sensor:worktree".equals(source) && delta > 0) {
                choice = SystemOneSentinel.Decision.DIGEST.name();
                conf = 0.86d;
                urgentProb = 0.25d;
            } else if (delta > 0) {
                choice = SystemOneSentinel.Decision.DIGEST.name();
                conf = 0.78d;
                urgentProb = 0.20d;
            }

            SystemOneAnswer triageAns = new SystemOneAnswer();
            triageAns.setType("choice");
            triageAns.setChoice(choice);
            triageAns.setConfidence(Double.valueOf(conf));

            SystemOneAnswer urgentAns = new SystemOneAnswer();
            urgentAns.setType("noul");
            urgentAns.setNoul(Double.valueOf(urgentProb));

            Map<String, SystemOneAnswer> answers = new LinkedHashMap<String, SystemOneAnswer>();
            answers.put(SystemOneSentinel.QUESTION_TRIAGE, triageAns);
            answers.put(SystemOneSentinel.QUESTION_URGENT, urgentAns);

            SystemOneResponse resp = new SystemOneResponse();
            resp.setModel("deterministic-rule-sentinel");
            resp.setAnswers(answers);
            return resp;
        }

        @Override
        public List<SystemOneModelCard> listModels() {
            return Collections.emptyList();
        }
    }

    /**
     * Lightweight LLM adapter implementing {@link ISystemOneService} when TypeSafe
     * SystemOne key is absent but an active chat model client is configured.
     */
    static final class LlmFallbackSystemOneService implements ISystemOneService {

        private final Supplier<AgentModelClient> clientSupplier;
        private final DeterministicSystemOneService ruleFallback = new DeterministicSystemOneService();

        LlmFallbackSystemOneService(Supplier<AgentModelClient> clientSupplier) {
            this.clientSupplier = clientSupplier;
        }

        @Override
        public SystemOneResponse evaluate(String baseUrl, String apiKey, SystemOneRequest request) {
            return evaluate(request);
        }

        @Override
        public SystemOneResponse evaluate(SystemOneRequest request) {
            AgentModelClient client = clientSupplier == null ? null : clientSupplier.get();
            if (client == null || request == null) {
                return ruleFallback.evaluate(request);
            }
            try {
                Map<String, Object> msg = new LinkedHashMap<String, Object>();
                msg.put("role", "user");
                msg.put("content", "Evaluate this workspace telemetry state and return STRICT JSON only with keys "
                        + "{\"choice\":\"IGNORE|DIGEST|WAKE_MAIN_AGENT|ESCALATE_OWNER\",\"confidence\":0.0..1.0,\"urgentProbability\":0.0..1.0}:\n"
                        + CliJson.toJson(request.getState()));

                AgentModelResult res = client.create(AgentPrompt.builder()
                        .instructions("You are a concise System-1 triage classifier. Return valid JSON only.")
                        .items(Collections.<Object>singletonList(msg))
                        .temperature(Double.valueOf(0.0d))
                        .maxOutputTokens(Integer.valueOf(120))
                        .stream(Boolean.FALSE)
                        .build());

                String text = res == null ? null : trimToNull(res.getOutputText());
                if (text == null) {
                    return ruleFallback.evaluate(request);
                }
                int start = text.indexOf('{');
                int end = text.lastIndexOf('}');
                if (start < 0 || end <= start) {
                    return ruleFallback.evaluate(request);
                }
                ObjectNode parsed = CliJson.parseObject(text.substring(start, end + 1));
                if (parsed == null) {
                    return ruleFallback.evaluate(request);
                }
                String choice = trimToNull(parsed.path("choice").asText("DIGEST"));
                double conf = Math.max(0.0d, Math.min(1.0d, parsed.path("confidence").asDouble(0.75d)));
                double urg = Math.max(0.0d, Math.min(1.0d, parsed.path("urgentProbability").asDouble(0.25d)));

                SystemOneAnswer triageAns = new SystemOneAnswer();
                triageAns.setType("choice");
                triageAns.setChoice(choice);
                triageAns.setConfidence(Double.valueOf(conf));

                SystemOneAnswer urgentAns = new SystemOneAnswer();
                urgentAns.setType("noul");
                urgentAns.setNoul(Double.valueOf(urg));

                Map<String, SystemOneAnswer> answers = new LinkedHashMap<String, SystemOneAnswer>();
                answers.put(SystemOneSentinel.QUESTION_TRIAGE, triageAns);
                answers.put(SystemOneSentinel.QUESTION_URGENT, urgentAns);

                SystemOneResponse resp = new SystemOneResponse();
                resp.setModel("llm-fallback-sentinel");
                resp.setAnswers(answers);
                return resp;
            } catch (Exception ex) {
                return ruleFallback.evaluate(request);
            }
        }

        @Override
        public List<SystemOneModelCard> listModels() {
            return Collections.emptyList();
        }
    }
}
