package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.ambient.channel.ChannelEndpoint;
import io.github.lnyocly.ai4j.ambient.channel.ChannelGateway;
import io.github.lnyocly.ai4j.ambient.channel.ChannelType;
import io.github.lnyocly.ai4j.ambient.channel.EscalationCallback;
import io.github.lnyocly.ai4j.ambient.channel.EscalationOptionCard;
import io.github.lnyocly.ai4j.ambient.channel.InboundChannelMessage;
import io.github.lnyocly.ai4j.ambient.channel.OutboundChannelMessage;
import io.github.lnyocly.ai4j.ambient.heartbeat.QuietHoursPolicy;
import io.github.lnyocly.ai4j.ambient.heartbeat.SupervisoryAgenda;
import io.github.lnyocly.ai4j.ambient.memory.TrustLevel;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.extension.Disposable;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentRecord;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.ScheduleContext;
import io.github.lnyocly.ai4j.harness.ScheduleHandler;
import io.github.lnyocly.ai4j.harness.ScheduleMode;
import io.github.lnyocly.ai4j.harness.ScheduleRecord;
import io.github.lnyocly.ai4j.harness.ScheduleRunRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.plugin.channel.ChannelAdapterRegistry;
import io.github.lnyocly.ai4j.plugin.channel.ChannelEndpointAdapter;
import io.github.lnyocly.ai4j.plugin.channel.WebhookRequest;
import io.github.lnyocly.ai4j.plugin.channel.WebhookResponse;
import io.github.lnyocly.ai4j.plugin.channel.dingtalk.DingTalkChannelAdapter;
import io.github.lnyocly.ai4j.plugin.channel.dingtalk.DingTalkChannelConfig;
import io.github.lnyocly.ai4j.plugin.channel.feishu.FeishuChannelAdapter;
import io.github.lnyocly.ai4j.plugin.channel.feishu.FeishuChannelConfig;
import io.github.lnyocly.ai4j.plugin.channel.telegram.TelegramChannelAdapter;
import io.github.lnyocly.ai4j.plugin.channel.telegram.TelegramChannelConfig;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 24x7 Unattended Ambient Daemon bridging {@code ai4j-ambient} ({@link QuietHoursPolicy},
 * {@link SupervisoryAgenda}, {@link ChannelGateway}) and {@code ai4j-plugin-channel}
 * (Feishu / DingTalk / Telegram / Generic Webhook) with the Harness control plane and
 * idempotent {@code Schedule(DETECT | REMEDIATE)} runner.
 */
final class HarnessAmbientDaemon implements Closeable {

    private static final int MAX_RECENT_TICKS = 20;
    private static final int DEFAULT_HEARTBEAT_SECONDS = 60;
    private static final long DREAM_AUTO_MIN_INTERVAL_MS = 12L * 60L * 60L * 1000L;

    private final Path workspacePath;
    private final Path configFile;
    private final HarnessControlPlaneService controlPlane;
    private final HarnessRuntimeOrchestrator orchestrator;
    private final Runnable onStateChanged;
    private final ProactiveSentinelBridge proactiveSentinel;
    private final HarnessDreamEngine dreamEngine;
    private final io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService dutyCircuitBreaker;
    private final AtomicLong lastStorageMaintenanceAtMs = new AtomicLong(0L);
    private volatile DoAnythingScheduleRunner doAnythingRunner;

    private final Object lock = new Object();
    private final List<Map<String, Object>> channelConfigs = new CopyOnWriteArrayList<Map<String, Object>>();
    private final Map<String, ChannelEndpoint.ChannelTransport> testTransports =
            new LinkedHashMap<String, ChannelEndpoint.ChannelTransport>();
    private final Set<String> notifiedEntityKeys = Collections.synchronizedSet(new LinkedHashSet<String>());
    private final Deque<Map<String, Object>> recentTicks = new ArrayDeque<Map<String, Object>>();

    private volatile boolean enabled = false;
    private volatile int heartbeatIntervalSeconds = DEFAULT_HEARTBEAT_SECONDS;
    private volatile boolean quietHoursEnabled = true;
    private volatile int quietStartHour = 23;
    private volatile int quietEndHour = 8;
    private volatile String quietZoneId = ZoneId.systemDefault().getId();
    private volatile boolean quietBypassForCritical = true;
    private volatile boolean dreamEnabled = true;
    private volatile int dreamMinEpisodes = 4;
    private volatile boolean morningBriefAutoSend = true;
    private volatile boolean lastTickWasQuiet = false;
    private volatile String lastBriefDeliveredDay = null;

    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicLong tickCount = new AtomicLong(0L);
    private final AtomicLong notifiedCount = new AtomicLong(0L);
    private volatile long lastTickAtEpochMs = 0L;
    private volatile String lastSummary = null;
    private volatile String lastError = null;

    private SupervisoryAgenda supervisoryAgenda;
    private ChannelGateway channelGateway;
    private ChannelAdapterRegistry adapterRegistry;
    private Disposable gatewayBinding;

    private final ScheduledExecutorService scheduler;
    private ScheduledFuture<?> scheduledTask;

    HarnessAmbientDaemon(Path workspacePath,
                         HarnessControlPlaneService controlPlane,
                         HarnessRuntimeOrchestrator orchestrator,
                         Runnable onStateChanged) {
        this(workspacePath,
                Paths.get(System.getProperty("user.home", "."), ".ai4j", "ambient-config.json")
                        .toAbsolutePath().normalize(),
                controlPlane,
                orchestrator,
                null,
                onStateChanged);
    }

    HarnessAmbientDaemon(Path workspacePath,
                         HarnessControlPlaneService controlPlane,
                         HarnessRuntimeOrchestrator orchestrator,
                         Supplier<AgentModelClient> modelClientSupplier,
                         Runnable onStateChanged) {
        this(workspacePath,
                Paths.get(System.getProperty("user.home", "."), ".ai4j", "ambient-config.json")
                        .toAbsolutePath().normalize(),
                controlPlane,
                orchestrator,
                modelClientSupplier,
                onStateChanged);
    }

    HarnessAmbientDaemon(Path workspacePath,
                         Path configFile,
                         HarnessControlPlaneService controlPlane,
                         HarnessRuntimeOrchestrator orchestrator,
                         Runnable onStateChanged) {
        this(workspacePath, configFile, controlPlane, orchestrator, null, onStateChanged);
    }

    HarnessAmbientDaemon(Path workspacePath,
                         Path configFile,
                         HarnessControlPlaneService controlPlane,
                         HarnessRuntimeOrchestrator orchestrator,
                         Supplier<AgentModelClient> modelClientSupplier,
                         Runnable onStateChanged) {
        this.workspacePath = workspacePath.toAbsolutePath().normalize();
        this.configFile = configFile.toAbsolutePath().normalize();
        this.controlPlane = controlPlane;
        this.orchestrator = orchestrator;
        this.onStateChanged = onStateChanged;
        this.proactiveSentinel = new ProactiveSentinelBridge(this.workspacePath, this.controlPlane, modelClientSupplier);
        this.dreamEngine = new HarnessDreamEngine(this.workspacePath, this.controlPlane, modelClientSupplier);
        this.dutyCircuitBreaker = DaemonDutyRoutes.createDutyService(this.workspacePath);
        this.doAnythingRunner = new DoAnythingScheduleRunner(
                this.workspacePath,
                this.controlPlane == null || this.controlPlane.getDecisionsRuntime() == null ? null : this.controlPlane.getDecisionsRuntime().getCredentialStore()
        );
        this.doAnythingRunner.setDutyCircuitBreaker(this.dutyCircuitBreaker);
        this.scheduler = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "ai4j-ambient-heartbeat");
                t.setDaemon(true);
                return t;
            }
        });
        loadConfig();
        rebuildGatewayLocked();
        rescheduleLocked();
    }

    ProactiveSentinelBridge getProactiveSentinel() { return proactiveSentinel; }
    HarnessDreamEngine getDreamEngine() { return dreamEngine; }
    io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService getDutyCircuitBreaker() { return dutyCircuitBreaker; }
    Map<String, Object> runIdleMaintenanceNow() { return DaemonDutyRoutes.maybeRunIdleStorageMaintenance(controlPlane, lastStorageMaintenanceAtMs, 0L, true, Instant.now(), null); }
    void setDoAnythingScheduleRunner(DoAnythingScheduleRunner runner) { if (runner != null) { runner.setDutyCircuitBreaker(this.dutyCircuitBreaker); this.doAnythingRunner = runner; } }

    QuietHoursPolicy currentQuietHoursPolicy() {
        return QuietHoursPolicy.builder()
                .enabled(quietHoursEnabled)
                .startHour(quietStartHour)
                .endHour(quietEndHour)
                .zoneId(quietZoneId == null || quietZoneId.trim().isEmpty()
                        ? ZoneId.systemDefault().getId()
                        : quietZoneId)
                .bypassForCritical(quietBypassForCritical)
                .deferNonCriticalMainWakeup(true)
                .build();
    }

    boolean isQuietAt(Instant instant) {
        return currentQuietHoursPolicy().isQuietAt(instant == null ? Instant.now() : instant);
    }

    void registerTestTransport(String endpointId, ChannelEndpoint.ChannelTransport transport) {
        String id = trimToNull(endpointId);
        if (id == null || transport == null) {
            return;
        }
        synchronized (lock) {
            testTransports.put(id, transport);
            rebuildGatewayLocked();
        }
    }

    Map<String, Object> statusSnapshot() {
        synchronized (lock) {
            Instant now = Instant.now();
            QuietHoursPolicy policy = currentQuietHoursPolicy();
            boolean quietNow = policy.isQuietAt(now);

            Map<String, Object> quiet = new LinkedHashMap<String, Object>();
            quiet.put("enabled", Boolean.valueOf(quietHoursEnabled));
            quiet.put("startHour", Integer.valueOf(quietStartHour));
            quiet.put("endHour", Integer.valueOf(quietEndHour));
            quiet.put("zoneId", policy.getZoneId());
            quiet.put("bypassForCritical", Boolean.valueOf(quietBypassForCritical));
            quiet.put("quietNow", Boolean.valueOf(quietNow));

            List<Map<String, Object>> sanitizedChannels = new ArrayList<Map<String, Object>>();
            int enabledChannels = 0;
            for (Map<String, Object> ch : channelConfigs) {
                Map<String, Object> row = sanitizeChannelForUi(ch);
                if (Boolean.TRUE.equals(row.get("enabled"))) {
                    enabledChannels++;
                }
                sanitizedChannels.add(row);
            }

            List<Map<String, Object>> ticks = new ArrayList<Map<String, Object>>(recentTicks);
            Collections.reverse(ticks);

            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("enabled", Boolean.valueOf(enabled));
            out.put("heartbeatIntervalSeconds", Integer.valueOf(heartbeatIntervalSeconds));
            out.put("quietHours", quiet);
            out.put("quietNow", Boolean.valueOf(quietNow));
            out.put("tickCount", Long.valueOf(tickCount.get()));
            out.put("notifiedCount", Long.valueOf(notifiedCount.get()));
            out.put("lastTickAtEpochMs", Long.valueOf(lastTickAtEpochMs));
            out.put("lastSummary", lastSummary);
            out.put("lastError", lastError);
            out.put("enabledChannelCount", Integer.valueOf(enabledChannels));
            out.put("channels", sanitizedChannels);
            out.put("recentTicks", ticks);
            out.put("dreamEnabled", Boolean.valueOf(dreamEnabled));
            out.put("dreamMinEpisodes", Integer.valueOf(dreamMinEpisodes));
            out.put("morningBriefAutoSend", Boolean.valueOf(morningBriefAutoSend));
            out.put("systemOne", proactiveSentinel.statusSnapshot());
            out.put("dream", dreamEngine.statusSnapshot());
            out.put("duty", dutyCircuitBreaker.statusSnapshot(now));
            return out;
        }
    }

    Map<String, Object> updateConfig(ObjectNode params) {
        synchronized (lock) {
            if (params != null) {
                if (params.has("enabled") && !params.get("enabled").isNull()) {
                    this.enabled = params.get("enabled").asBoolean(false);
                }
                if (params.has("heartbeatIntervalSeconds") && params.get("heartbeatIntervalSeconds").isNumber()) {
                    int sec = params.get("heartbeatIntervalSeconds").asInt(DEFAULT_HEARTBEAT_SECONDS);
                    this.heartbeatIntervalSeconds = Math.max(10, Math.min(3600, sec));
                }
                JsonNode qh = params.get("quietHours");
                if (qh != null && qh.isObject()) {
                    if (qh.has("enabled") && !qh.get("enabled").isNull()) {
                        this.quietHoursEnabled = qh.get("enabled").asBoolean(true);
                    }
                    if (qh.has("startHour") && qh.get("startHour").isNumber()) {
                        this.quietStartHour = normalizeHour(qh.get("startHour").asInt(23));
                    }
                    if (qh.has("endHour") && qh.get("endHour").isNumber()) {
                        this.quietEndHour = normalizeHour(qh.get("endHour").asInt(8));
                    }
                    String zone = trimToNull(qh.path("zoneId").asText(null));
                    if (zone != null) {
                        ZoneId.of(zone); // validate
                        this.quietZoneId = zone;
                    }
                    if (qh.has("bypassForCritical") && !qh.get("bypassForCritical").isNull()) {
                        this.quietBypassForCritical = qh.get("bypassForCritical").asBoolean(true);
                    }
                }
                if (params.has("dreamEnabled") && !params.get("dreamEnabled").isNull()) {
                    this.dreamEnabled = params.get("dreamEnabled").asBoolean(true);
                }
                if (params.has("dreamMinEpisodes") && params.get("dreamMinEpisodes").isNumber()) {
                    this.dreamMinEpisodes = Math.max(1, Math.min(50, params.get("dreamMinEpisodes").asInt(4)));
                }
                if (params.has("morningBriefAutoSend") && !params.get("morningBriefAutoSend").isNull()) {
                    this.morningBriefAutoSend = params.get("morningBriefAutoSend").asBoolean(true);
                }
                if (params.has("systemOne")) {
                    proactiveSentinel.applyConfig(params.get("systemOne"));
                }
            }
            saveConfigLocked();
            rebuildGatewayLocked();
            rescheduleLocked();
        }
        notifyChanged();
        return statusSnapshot();
    }

    Map<String, Object> saveChannel(ObjectNode params) {
        if (params == null) {
            throw new IllegalArgumentException("Channel parameters are required.");
        }
        String type = normalizeChannelType(CliJson.getString(params, "type"));
        String id = trimToNull(CliJson.getString(params, "id"));
        if (id == null) {
            id = type + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 6);
        }
        String displayName = trimToNull(CliJson.getString(params, "displayName"));
        if (displayName == null) {
            displayName = type.substring(0, 1).toUpperCase(Locale.ROOT) + type.substring(1);
        }
        boolean chEnabled = !params.has("enabled") || params.get("enabled").asBoolean(true);

        synchronized (lock) {
            Map<String, Object> existing = findChannelByIdLocked(id);
            Map<String, Object> entry = existing != null
                    ? new LinkedHashMap<String, Object>(existing)
                    : new LinkedHashMap<String, Object>();
            entry.put("id", id);
            entry.put("type", type);
            entry.put("displayName", displayName);
            entry.put("enabled", Boolean.valueOf(chEnabled));

            putOptionalText(entry, params, "webhookUrl", false);
            putOptionalText(entry, params, "webhookSecret", true);
            putOptionalText(entry, params, "appId", false);
            putOptionalText(entry, params, "appKey", false);
            putOptionalText(entry, params, "appSecret", true);
            putOptionalText(entry, params, "robotCode", false);
            putOptionalText(entry, params, "botToken", true);
            putOptionalText(entry, params, "defaultChatId", false);
            putOptionalText(entry, params, "verificationToken", true);
            putOptionalText(entry, params, "webhookSecretToken", true);
            if (params.has("trustedOwnerIds") && params.get("trustedOwnerIds").isArray()) {
                List<String> owners = new ArrayList<String>();
                for (JsonNode n : params.get("trustedOwnerIds")) {
                    String v = trimToNull(n == null ? null : n.asText());
                    if (v != null) {
                        owners.add(v);
                    }
                }
                entry.put("trustedOwnerIds", owners);
            }
            if (params.has("requireSignature") && !params.get("requireSignature").isNull()) {
                entry.put("requireSignature", Boolean.valueOf(params.get("requireSignature").asBoolean(false)));
            }

            if (existing != null) {
                channelConfigs.remove(existing);
            }
            channelConfigs.add(entry);
            saveConfigLocked();
            rebuildGatewayLocked();
        }
        notifyChanged();
        return statusSnapshot();
    }

    Map<String, Object> removeChannel(ObjectNode params) {
        String id = params == null ? null : trimToNull(CliJson.getString(params, "id"));
        if (id == null) {
            throw new IllegalArgumentException("Channel id is required.");
        }
        synchronized (lock) {
            Map<String, Object> existing = findChannelByIdLocked(id);
            if (existing != null) {
                channelConfigs.remove(existing);
                testTransports.remove(id);
                saveConfigLocked();
                rebuildGatewayLocked();
            }
        }
        notifyChanged();
        return statusSnapshot();
    }

    Map<String, Object> testChannel(ObjectNode params) {
        String id = params == null ? null : trimToNull(CliJson.getString(params, "id"));
        if (id == null) {
            throw new IllegalArgumentException("Channel id is required.");
        }
        String text = params == null ? null : trimToNull(CliJson.getString(params, "message"));
        if (text == null) {
            text = "[AI4J Harness 7x24] Test notification from workspace: " + workspacePath.getFileName();
        }
        ChannelGateway gw;
        synchronized (lock) {
            gw = this.channelGateway;
        }
        if (gw == null) {
            throw new IllegalStateException("ChannelGateway is not initialized.");
        }
        ChannelGateway.OutboundDeliveryReceipt receipt = gw.dispatchOutbound(OutboundChannelMessage.builder()
                .targetEndpointId(id)
                .scopeKey(controlPlane.getScopeKey())
                .text(text)
                .build());
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.valueOf(receipt.getDeliveredEndpointIds() != null
                && !receipt.getDeliveredEndpointIds().isEmpty()));
        out.put("messageId", receipt.getMessageId());
        out.put("deliveredEndpointIds", receipt.getDeliveredEndpointIds());
        out.put("skippedEndpointIds", receipt.getSkippedEndpointIds());
        return out;
    }

    WebhookResponse handleChannelWebhook(String endpointId,
                                         String method,
                                         String path,
                                         Map<String, String> headers,
                                         Map<String, String> queryParams,
                                         String rawBody) {
        ChannelAdapterRegistry reg;
        ChannelGateway gw;
        synchronized (lock) {
            reg = this.adapterRegistry;
            gw = this.channelGateway;
        }
        if (reg == null || gw == null) {
            return WebhookResponse.builder()
                    .statusCode(503)
                    .eventKind(WebhookResponse.EventKind.INVALID_REQUEST)
                    .body("{\"error\":\"ambient channel gateway not initialized\"}")
                    .build();
        }
        Optional<ChannelEndpointAdapter> adapterOpt = reg.adapter(endpointId);
        if (!adapterOpt.isPresent()) {
            return WebhookResponse.builder()
                    .statusCode(404)
                    .eventKind(WebhookResponse.EventKind.INVALID_REQUEST)
                    .body("{\"error\":\"unknown channel endpoint: " + escapeJson(endpointId) + "\"}")
                    .build();
        }
        WebhookRequest req = WebhookRequest.builder()
                .method(method == null ? "POST" : method)
                .path(path)
                .headers(headers == null ? new LinkedHashMap<String, String>() : new LinkedHashMap<String, String>(headers))
                .queryParams(queryParams == null ? new LinkedHashMap<String, String>() : new LinkedHashMap<String, String>(queryParams))
                .rawBody(rawBody == null ? "" : rawBody)
                .receivedAtEpochMs(System.currentTimeMillis())
                .build();
        return adapterOpt.get().handleWebhook(req, gw);
    }

    Map<String, Object> triggerScheduleNow(ObjectNode params) { return triggerScheduleAt(params, Instant.now()); }

    Map<String, Object> triggerScheduleAt(ObjectNode params, Instant now) {
        String scheduleId = params == null ? null : trimToNull(CliJson.getString(params, "scheduleId"));
        if (scheduleId == null) { throw new IllegalArgumentException("scheduleId is required."); }
        Instant effectiveNow = now == null ? Instant.now() : now;
        String tickKey = params == null ? null : trimToNull(CliJson.getString(params, "tickKey"));
        if (tickKey == null) { tickKey = "manual-" + effectiveNow.toEpochMilli() + "-" + UUID.randomUUID().toString().substring(0, 6); }
        ScheduleRecord sched = findScheduleById(scheduleId);
        String scheduleName = sched != null && trimToNull(sched.getName()) != null ? sched.getName().trim() : scheduleId;
        dutyCircuitBreaker.assertAllowedOrThrow(scheduleId, scheduleName, effectiveNow, ScheduleAutomationAndChannelSupport.forWorkspace(workspacePath).getPermissionGuard());
        boolean[] executed = new boolean[]{false};
        ScheduleRunRecord run;
        try {
            run = executeSchedule(scheduleId, tickKey, true, effectiveNow, executed);
        } catch (RuntimeException ex) {
            if (executed[0]) { DaemonDutyRoutes.recordScheduleOutcome(dutyCircuitBreaker, scheduleId, scheduleName, null, ex, effectiveNow); }
            throw ex;
        }
        if (executed[0]) { DaemonDutyRoutes.recordScheduleOutcome(dutyCircuitBreaker, scheduleId, scheduleName, run, null, effectiveNow); }
        notifyChanged();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("run", run);
        return out;
    }

    Map<String, Object> runTickNow(boolean manual) {
        return runTickAt(Instant.now(), manual);
    }

    Map<String, Object> runTickAt(Instant now, boolean manual) {
        Instant effectiveNow = now == null ? Instant.now() : now;
        QuietHoursPolicy policy = currentQuietHoursPolicy();
        boolean quietNow = policy.isQuietAt(effectiveNow);
        long startedAt = effectiveNow.toEpochMilli();
        int schedulesTriggered = 0;
        int notificationsSent = 0;
        List<String> notes = new ArrayList<String>();
        String error = null;

        try {
            // 1. SystemOne Tier-1 Proactive Workspace & Ledger Sentinel
            ProactiveSentinelBridge.EvaluationBatch sentinelBatch =
                    proactiveSentinel.evaluateWorkspaceSignals(effectiveNow, manual);
            if (sentinelBatch.wakeupCount > 0) {
                notes.add("Sentinel wakeups=" + sentinelBatch.wakeupCount);
            }
            if (sentinelBatch.escalateCount > 0) {
                notes.add("Sentinel escalate=" + sentinelBatch.escalateCount);
            }

            // 2. Evaluate due schedules
            List<ScheduleRecord> schedules = controlPlane.listSchedulesInScope();
            for (ScheduleRecord sched : schedules) {
                if (sched == null || !sched.isEnabled()) {
                    continue;
                }
                if (!isScheduleDue(sched, effectiveNow)) {
                    continue;
                }
                if (quietNow && !manual && sched.getMode() == ScheduleMode.REMEDIATE) {
                    notes.add("Deferred REMEDIATE schedule during quiet hours: " + sched.getName());
                    continue;
                }
                io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService.DutyEvaluationResult dutyEval =
                        DaemonDutyRoutes.evaluateScheduleBeforeRun(dutyCircuitBreaker, sched, effectiveNow, workspacePath);
                if (dutyEval != null && !dutyEval.isAllowed()) {
                    notes.add("Schedule " + sched.getName() + " blocked (" + dutyEval.getCode() + "): " + dutyEval.getReason());
                    continue;
                }
                String tickKey = computeTickKey(sched, effectiveNow);
                boolean[] executed = new boolean[]{false};
                try {
                    ScheduleRunRecord run = executeSchedule(sched.getScheduleId(), tickKey, false, effectiveNow, executed);
                    if (executed[0]) { DaemonDutyRoutes.recordScheduleOutcome(dutyCircuitBreaker, sched, run, null, effectiveNow); }
                    if (run != null) {
                        schedulesTriggered++;
                        notes.add("Schedule " + sched.getName() + ": " + run.getStatus());
                    }
                } catch (RuntimeException ex) {
                    if (executed[0]) { DaemonDutyRoutes.recordScheduleOutcome(dutyCircuitBreaker, sched, null, ex, effectiveNow); }
                    notes.add("Schedule " + sched.getName() + " skipped/failed: " + ex.getMessage());
                }
            }

            // 3. Watch open Escalations & pending strict Consents -> dispatch IM cards
            boolean allowNotify = !quietNow || policy.isBypassForCritical() || manual;
            if (allowNotify && hasEnabledChannels()) {
                int ledgerSent = dispatchOpenEscalationsAndConsents(effectiveNow);
                notificationsSent += ledgerSent;
                for (io.github.lnyocly.ai4j.ambient.heartbeat.HeartbeatTick escTick : sentinelBatch.escalateSignals) {
                    if (escTick != null && trimToNull(escTick.getSummary()) != null) {
                        // Avoid sending a duplicate text ping when an EscalationOptionCard was just delivered for the same tick
                        if (ledgerSent > 0 && "sensor:ledger".equals(escTick.getSource())) {
                            continue;
                        }
                        sendAlertToChannels("[SystemOne Sentinel] " + escTick.getSummary());
                        notificationsSent++;
                    }
                }
            } else if (quietNow && !policy.isBypassForCritical()) {
                notes.add("Quiet hours active; non-critical channel notifications deferred.");
            }

            // 4. Nighttime Dream consolidation during Quiet Hours + Morning Brief on exit
            if (!manual && quietNow && dreamEnabled
                    && dreamEngine.shouldAutoRunNightDream(effectiveNow, dreamMinEpisodes, DREAM_AUTO_MIN_INTERVAL_MS)) {
                dreamEngine.runDreamCycle(false, effectiveNow, proactiveSentinel);
                notes.add("Nighttime Dream consolidated memories");
            }
            String today = ZonedDateTime.ofInstant(effectiveNow, ZoneId.systemDefault()).toLocalDate().toString();
            if (!manual && lastTickWasQuiet && !quietNow && morningBriefAutoSend
                    && !today.equals(lastBriefDeliveredDay)) {
                sendMorningBriefAt(effectiveNow);
                lastBriefDeliveredDay = today;
                notes.add("Morning Brief delivered");
            }
            lastTickWasQuiet = quietNow;
            DaemonDutyRoutes.maybeRunIdleStorageMaintenance(controlPlane, lastStorageMaintenanceAtMs, DaemonDutyRoutes.DEFAULT_IDLE_MAINTENANCE_INTERVAL_MS, false, effectiveNow, notes);
        } catch (RuntimeException ex) {
            error = ex.getMessage() == null ? ex.toString() : ex.getMessage();
        }

        long count = tickCount.incrementAndGet();
        lastTickAtEpochMs = startedAt;
        lastError = error;
        String summary = error != null
                ? "Tick #" + count + " error: " + error
                : "Tick #" + count + (quietNow ? " [quiet]" : " [active]")
                + " · schedules=" + schedulesTriggered
                + " · alerts=" + notificationsSent
                + (notes.isEmpty() ? "" : " · " + String.join("; ", notes));
        lastSummary = summary;

        Map<String, Object> tickRow = new LinkedHashMap<String, Object>();
        tickRow.put("tickNumber", Long.valueOf(count));
        tickRow.put("atEpochMs", Long.valueOf(startedAt));
        tickRow.put("manual", Boolean.valueOf(manual));
        tickRow.put("quietNow", Boolean.valueOf(quietNow));
        tickRow.put("schedulesTriggered", Integer.valueOf(schedulesTriggered));
        tickRow.put("notificationsSent", Integer.valueOf(notificationsSent));
        tickRow.put("summary", summary);
        if (error != null) {
            tickRow.put("error", error);
        }

        synchronized (lock) {
            while (recentTicks.size() >= MAX_RECENT_TICKS) {
                recentTicks.pollFirst();
            }
            recentTicks.addLast(tickRow);
        }

        if (schedulesTriggered > 0 || notificationsSent > 0 || manual) {
            notifyChanged();
        }
        return tickRow;
    }

    Map<String, Object> runDreamNow() {
        return dreamEngine.runDreamCycle(true, Instant.now(), proactiveSentinel);
    }

    Map<String, Object> sendMorningBriefNow() {
        return sendMorningBriefAt(Instant.now());
    }

    Map<String, Object> sendMorningBriefAt(Instant now) {
        Instant ts = now == null ? Instant.now() : now;
        Map<String, Object> brief = dreamEngine.generateMorningBrief(ts, proactiveSentinel, hasEnabledChannels());
        if (hasEnabledChannels()) {
            sendAlertToChannels(dreamEngine.buildMorningBriefText(brief));
            proactiveSentinel.drainPendingDigests();
        }
        notifyChanged();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("morningBrief", brief);
        out.put("deliveredToChannels", Boolean.valueOf(hasEnabledChannels()));
        return out;
    }

    Map<String, Object> adoptDreamProposal(ObjectNode params) {
        DaemonAuthContext.assertHumanOrOwnerIfAuthenticated("harness.dream.proposal.adopt");
        String proposalId = params == null ? null : CliJson.getString(params, "proposalId");
        return dreamEngine.adoptProposal(proposalId, DaemonAuthContext.resolveCurrentActor(HarnessActor.owner("owner")), params != null && params.path("bypassGate").asBoolean(false));
    }

    Map<String, Object> dismissDreamProposal(ObjectNode params) {
        String proposalId = params == null ? null : CliJson.getString(params, "proposalId");
        return dreamEngine.dismissProposal(proposalId);
    }

    Map<String, Object> recordMemoryNote(ObjectNode params) {
        String statement = params == null ? null : CliJson.getString(params, "statement");
        String subjectKey = params == null ? null : CliJson.getString(params, "subjectKey");
        String taskId = params == null ? null : CliJson.getString(params, "taskId");
        dreamEngine.captureExplicitNote(statement, subjectKey, taskId, DaemonAuthContext.resolveCurrentActor(HarnessActor.owner("owner")));
        notifyChanged();
        return dreamEngine.statusSnapshot();
    }

    Map<String, Object> recordProactiveFeedback(ObjectNode params) {
        String source = params == null ? null : CliJson.getString(params, "source");
        boolean mute = params != null && params.has("mute") && params.get("mute").asBoolean(false);
        proactiveSentinel.recordNegativeFeedback(source, mute);
        notifyChanged();
        return proactiveSentinel.statusSnapshot();
    }

    private ScheduleRecord findScheduleById(String scheduleId) {
        if (controlPlane == null || scheduleId == null) { return null; }
        for (ScheduleRecord s : controlPlane.listSchedulesInScope()) { if (s != null && scheduleId.equals(s.getScheduleId())) { return s; } }
        return null;
    }

    private ScheduleRunRecord executeSchedule(String scheduleId, String tickKey, final boolean manual, final Instant effectiveNow, final boolean[] executed) {
        return controlPlane.getGateway().triggerSchedule(
                scheduleId,
                tickKey,
                "local",
                new ScheduleHandler() {
                    @Override
                    public String run(ScheduleContext context) {
                        if (executed != null && executed.length > 0) { executed[0] = true; }
                        ScheduleRecord sched = context.getSchedule();
                        Map<String, Object> meta = sched == null || sched.getMetadata() == null
                                ? Collections.<String, Object>emptyMap()
                                : sched.getMetadata();
                        String checkCommand = stringVal(meta.get("checkCommand"));
                        String prompt = stringVal(meta.get("prompt"));

                        if (DoAnythingScheduleRunner.isDoAnythingSchedule(meta)) {
                            return doAnythingRunner.runForSchedule(
                                    context, sched, meta, scheduleId, controlPlane.getScopeKey(),
                                    HarnessAmbientDaemon.this::sendAlertToChannels, effectiveNow, true);
                        }

                        if (sched != null && sched.getMode() == ScheduleMode.DETECT) {
                            if (checkCommand != null) {
                                ShellOutcome outcome = runShellCheck(checkCommand);
                                String obs = "Schedule `" + sched.getName() + "` check `" + checkCommand
                                        + "` exited with code " + outcome.exitCode
                                        + (outcome.output.isEmpty() ? "" : ":\n" + truncate(outcome.output, 1200));
                                context.recordFact(HarnessFactSpec.builder()
                                        .scopeKey(controlPlane.getScopeKey())
                                        .statement(obs)
                                        .source("schedule:" + sched.getScheduleId())
                                        .confidence(outcome.exitCode == 0 ? "high" : "verified")
                                        .build());
                                if (outcome.exitCode != 0) {
                                    String alertMsg = "[DETECT Alert] " + sched.getName()
                                            + " failed (exit=" + outcome.exitCode + "): " + truncate(outcome.output, 320);
                                    context.emitAlert(alertMsg);
                                    sendAlertToChannels(alertMsg);
                                }
                                return "DETECT check exit=" + outcome.exitCode;
                            }
                            HarnessState state = controlPlane.getGateway().getState();
                            int openEsc = 0;
                            for (EscalationRecord e : state.getEscalations().values()) {
                                if (e != null && e.getStatus() != null && "OPEN".equals(e.getStatus().name())) {
                                    openEsc++;
                                }
                            }
                            int blockedTasks = 0;
                            int inReviewTasks = 0;
                            for (TaskRecord t : state.getTasks().values()) {
                                if (t == null) continue;
                                if (t.getStatus() == TaskStatus.BLOCKED) blockedTasks++;
                                if (t.getStatus() == TaskStatus.IN_REVIEW) inReviewTasks++;
                            }
                            String healthSummary = "Schedule `" + (sched == null ? scheduleId : sched.getName())
                                    + "` health scan: openEscalations=" + openEsc
                                    + ", blockedTasks=" + blockedTasks
                                    + ", inReviewTasks=" + inReviewTasks;
                            context.recordFact(HarnessFactSpec.builder()
                                    .scopeKey(controlPlane.getScopeKey())
                                    .statement(healthSummary)
                                    .source("schedule:" + scheduleId)
                                    .confidence("high")
                                    .build());
                            if (openEsc > 0 || blockedTasks > 0) {
                                context.emitAlert(healthSummary);
                            }
                            return healthSummary;
                        }

                        // REMEDIATE mode: create a remediation task in the ledger
                        String title = "[Auto] " + (sched == null ? scheduleId : sched.getName());
                        String goal = prompt != null
                                ? prompt
                                : (sched != null && sched.getDescription() != null
                                        ? sched.getDescription()
                                        : "Automated remediation triggered by schedule " + scheduleId);
                        TaskRecord remTask = context.createRemediationTask(HarnessTaskSpec.builder()
                                .scopeKey(controlPlane.getScopeKey())
                                .title(title)
                                .goal(goal)
                                .verticalKind("ops")
                                .tags(Arrays.asList("schedule", "remediate", manual ? "manual" : "auto"))
                                .build());
                        if (orchestrator != null && prompt != null && !manual) {
                            try {
                                ObjectNode dispatchParams = CliJson.newObject();
                                dispatchParams.put("taskId", remTask.getTaskId());
                                dispatchParams.put("prompt", HarnessOverlapBridgeSupport.appendAmbientWakeDigest(controlPlane.getGateway(), controlPlane.getScopeKey(), prompt));
                                dispatchParams.put("worktree", true);
                                dispatchParams.put("async", true);
                                if (checkCommand != null) {
                                    dispatchParams.put("verifyCommand", checkCommand);
                                }
                                orchestrator.dispatchWorker(dispatchParams);
                            } catch (RuntimeException ignored) {
                                // Task stays cleanly queued in the ledger even if no live model client is configured
                            }
                        }
                        return "Created remediation task " + remTask.getTaskId();
                    }
                },
                HarnessActor.system("ambient-scheduler"));
    }

    private int dispatchOpenEscalationsAndConsents(Instant now) {
        int sent = 0;
        ChannelGateway gw;
        synchronized (lock) {
            gw = this.channelGateway;
        }
        if (gw == null) {
            return 0;
        }
        HarnessState state = controlPlane.getGateway().getState();
        // 1. Open Escalations
        for (EscalationRecord esc : controlPlane.getGateway().listEscalations(controlPlane.getScopeKey())) {
            if (esc == null || esc.getStatus() == null || !"OPEN".equals(esc.getStatus().name())) {
                continue;
            }
            String key = "esc:" + esc.getEscalationId();
            if (!notifiedEntityKeys.add(key)) {
                continue;
            }
            try {
                List<EscalationOptionCard.EscalationOption> opts = new ArrayList<EscalationOptionCard.EscalationOption>();
                opts.add(EscalationOptionCard.EscalationOption.builder()
                        .optionId("approve")
                        .label("Approve / Proceed")
                        .description("Approve and unblock this escalation")
                        .recommended(true)
                        .build());
                opts.add(EscalationOptionCard.EscalationOption.builder()
                        .optionId("reject")
                        .label("Reject / Pause")
                        .description("Reject and keep paused for manual review")
                        .recommended(false)
                        .build());
                gw.publishEscalationCard(EscalationOptionCard.builder()
                        .cardId("card_" + esc.getEscalationId())
                        .waitId(esc.getWaitId())
                        .taskId(esc.getTaskId())
                        .executionId(esc.getExecutionId())
                        .scopeKey(controlPlane.getScopeKey())
                        .title("Harness Escalation: " + esc.getEscalationId())
                        .question(esc.getQuestion() == null ? "Action required" : esc.getQuestion())
                        .reason(esc.getReason())
                        .options(opts)
                        .recommendedOptionId("approve")
                        .createdAtEpochMs(now.toEpochMilli())
                        .build());
                notifiedCount.incrementAndGet();
                sent++;
            } catch (RuntimeException ex) {
                notifiedEntityKeys.remove(key);
                lastError = "Channel notify failed for " + esc.getEscalationId() + ": " + ex.getMessage();
            }
        }

        // 2. Strict Mode Pending Consents
        if (controlPlane.isConsentRequired()) {
            List<TaskRecord> tasks = controlPlane.getGateway().listTasks(controlPlane.getScopeKey());
            for (TaskRecord task : tasks) {
                if (task == null || task.getStatus() != TaskStatus.IN_REVIEW || task.getSubmissionId() == null) {
                    continue;
                }
                boolean hasApproved = false;
                for (ContentPinnedConsentRecord c : state.getConsents().values()) {
                    if (c != null && task.getSubmissionId().equals(c.getSubmissionId()) && c.isApproved()) {
                        hasApproved = true;
                        break;
                    }
                }
                if (hasApproved) {
                    continue;
                }
                String key = "consent:" + task.getSubmissionId();
                if (!notifiedEntityKeys.add(key)) {
                    continue;
                }
                try {
                    gw.dispatchOutbound(OutboundChannelMessage.builder()
                            .scopeKey(controlPlane.getScopeKey())
                            .text("[AI4J Harness Consent Needed] Task `" + task.getTitle() + "` ("
                                    + task.getTaskId() + ") is IN_REVIEW and awaiting owner consent for submission "
                                    + task.getSubmissionId() + ".")
                            .build());
                    notifiedCount.incrementAndGet();
                    sent++;
                } catch (RuntimeException ex) {
                    notifiedEntityKeys.remove(key);
                    lastError = "Consent notify failed for " + task.getTaskId() + ": " + ex.getMessage();
                }
            }
        }
        return sent;
    }

    private void sendAlertToChannels(String message) {
        if (!hasEnabledChannels()) {
            return;
        }
        ChannelGateway gw;
        synchronized (lock) {
            gw = this.channelGateway;
        }
        if (gw == null) {
            return;
        }
        try {
            gw.dispatchOutbound(OutboundChannelMessage.builder()
                    .scopeKey(controlPlane.getScopeKey())
                    .text(message)
                    .build());
            notifiedCount.incrementAndGet();
        } catch (RuntimeException ex) {
            lastError = "Alert push failed: " + ex.getMessage();
        }
    }

    private boolean hasEnabledChannels() {
        synchronized (lock) {
            if (!testTransports.isEmpty()) {
                return true;
            }
            for (Map<String, Object> ch : channelConfigs) {
                if (Boolean.TRUE.equals(ch.get("enabled"))) {
                    return true;
                }
            }
            return false;
        }
    }

    private void rebuildGatewayLocked() {
        if (gatewayBinding != null) {
            try {
                gatewayBinding.dispose();
            } catch (RuntimeException ignored) {
            }
            gatewayBinding = null;
        }
        if (adapterRegistry != null) {
            try {
                adapterRegistry.dispose();
            } catch (RuntimeException ignored) {
            }
        }
        if (channelGateway != null) {
            try {
                channelGateway.dispose();
            } catch (RuntimeException ignored) {
            }
        }

        this.supervisoryAgenda = new SupervisoryAgenda();
        this.channelGateway = new ChannelGateway(
                controlPlane.getGateway(),
                this.supervisoryAgenda,
                currentQuietHoursPolicy());
        this.channelGateway.authorizeOwner("owner");

        // Route interactive IM option-card callbacks back into Harness Control Plane
        this.channelGateway.registerCallbackListener(new ChannelGateway.EscalationCallbackListener() {
            @Override
            public void onCallbackApplied(EscalationOptionCard card,
                                          EscalationCallback callback,
                                          ChannelGateway.EscalationCallbackResult result) {
                if (card == null || callback == null) {
                    return;
                }
                String escId = card.getCardId() != null && card.getCardId().startsWith("card_")
                        ? card.getCardId().substring("card_".length())
                        : null;
                if (escId != null) {
                    try {
                        ObjectNode answerParams = CliJson.newObject();
                        answerParams.put("escalationId", escId);
                        answerParams.put("answer", callback.getSelectedOptionId() != null
                                ? callback.getSelectedOptionId()
                                : (callback.getComment() != null ? callback.getComment() : "approved"));
                        try (DaemonAuthContext.Scope ignored = DaemonAuthContext.enter(DaemonAuthContext.owner(callback.getResponderId() == null ? "im" : callback.getResponderId(), "channel"))) { controlPlane.answerEscalation(answerParams); }
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        });

        this.channelGateway.registerInboxHandler(new ChannelGateway.ChannelInboxHandler() {
            @Override
            public void onMessage(InboundChannelMessage message) {
                if (message == null || trimToNull(message.getText()) == null) {
                    return;
                }
                dreamEngine.captureExternalChannelMessage(
                        message.getEndpointId(),
                        message.getSenderId(),
                        message.getText(),
                        message.getResolvedTrustLevel());
                // Only OWNER_DIRECT channel messages may write directly into facts; untrusted inputs remain quarantined in Dream
                if (message.getResolvedTrustLevel() == TrustLevel.OWNER_DIRECT) {
                    try {
                        ObjectNode factParams = CliJson.newObject();
                        factParams.put("statement", "[IM:" + message.getEndpointId() + " "
                                + (message.getSenderId() == null ? "owner" : message.getSenderId())
                                + "] " + message.getText());
                        factParams.put("source", "channel:" + message.getEndpointId());
                        try (DaemonAuthContext.Scope ignored = DaemonAuthContext.enter(DaemonAuthContext.owner(message.getSenderId() == null ? "owner" : message.getSenderId(), "channel"))) { controlPlane.recordFact(factParams); }
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        });

        this.adapterRegistry = new ChannelAdapterRegistry();
        for (Map<String, Object> ch : channelConfigs) {
            if (!Boolean.TRUE.equals(ch.get("enabled"))) {
                continue;
            }
            try {
                ChannelEndpointAdapter adapter = buildAdapter(ch);
                if (adapter != null) {
                    adapterRegistry.register(adapter);
                }
            } catch (RuntimeException ignored) {
            }
        }
        // Register any in-memory test transports (used in JUnit tests)
        for (Map.Entry<String, ChannelEndpoint.ChannelTransport> entry : testTransports.entrySet()) {
            final String epId = entry.getKey();
            final ChannelEndpoint.ChannelTransport transport = entry.getValue();
            channelGateway.registerEndpoint(ChannelEndpoint.builder()
                    .endpointId(epId)
                    .channelType(ChannelType.CUSTOM)
                    .displayName("Test Endpoint " + epId)
                    .defaultTrustLevel(TrustLevel.OWNER_DIRECT)
                    .enabled(true)
                    .transport(transport)
                    .build());
        }
        this.gatewayBinding = adapterRegistry.bindGateway(channelGateway);
    }

    private ChannelEndpointAdapter buildAdapter(Map<String, Object> ch) {
        String id = stringVal(ch.get("id"));
        String type = normalizeChannelType(stringVal(ch.get("type")));
        String displayName = stringVal(ch.get("displayName"));
        if (id == null) {
            return null;
        }
        List<String> owners = extractStringList(ch.get("trustedOwnerIds"));
        boolean requireSig = Boolean.TRUE.equals(ch.get("requireSignature"));

        if ("feishu".equals(type)) {
            FeishuChannelConfig cfg = FeishuChannelConfig.builder()
                    .endpointId(id)
                    .displayName(displayName == null ? "Feishu" : displayName)
                    .webhookUrl(stringVal(ch.get("webhookUrl")))
                    .webhookSecret(stringVal(ch.get("webhookSecret")))
                    .appId(stringVal(ch.get("appId")))
                    .appSecret(stringVal(ch.get("appSecret")))
                    .defaultReceiveId(stringVal(ch.get("defaultChatId")))
                    .verificationToken(stringVal(ch.get("verificationToken")))
                    .trustedOwnerIds(owners)
                    .requireEventSignature(requireSig)
                    .enabled(true)
                    .build();
            return new FeishuChannelAdapter(cfg);
        }
        if ("dingtalk".equals(type)) {
            DingTalkChannelConfig cfg = DingTalkChannelConfig.builder()
                    .endpointId(id)
                    .displayName(displayName == null ? "DingTalk" : displayName)
                    .webhookUrl(stringVal(ch.get("webhookUrl")))
                    .webhookSecret(stringVal(ch.get("webhookSecret")))
                    .appKey(stringVal(ch.get("appKey") != null ? ch.get("appKey") : ch.get("appId")))
                    .appSecret(stringVal(ch.get("appSecret")))
                    .robotCode(stringVal(ch.get("robotCode")))
                    .defaultOpenConversationId(stringVal(ch.get("defaultChatId")))
                    .trustedOwnerIds(owners)
                    .requireWebhookSignature(requireSig)
                    .enabled(true)
                    .build();
            return new DingTalkChannelAdapter(cfg);
        }
        if ("telegram".equals(type)) {
            TelegramChannelConfig cfg = TelegramChannelConfig.builder()
                    .endpointId(id)
                    .displayName(displayName == null ? "Telegram" : displayName)
                    .botToken(stringVal(ch.get("botToken")))
                    .defaultChatId(stringVal(ch.get("defaultChatId")))
                    .webhookSecretToken(stringVal(ch.get("webhookSecretToken") != null
                            ? ch.get("webhookSecretToken")
                            : ch.get("webhookSecret")))
                    .trustedOwnerIds(owners)
                    .enabled(true)
                    .build();
            return new TelegramChannelAdapter(cfg);
        }
        // Generic JSON Webhook adapter
        final String webhookUrl = stringVal(ch.get("webhookUrl"));
        final String finalName = displayName == null ? "Webhook" : displayName;
        final Set<String> ownerSet = new LinkedHashSet<String>(owners);
        return new ChannelEndpointAdapter() {
            @Override
            public String endpointId() {
                return id;
            }

            @Override
            public ChannelType channelType() {
                return ChannelType.CUSTOM;
            }

            @Override
            public ChannelEndpoint toChannelEndpoint() {
                return ChannelEndpoint.builder()
                        .endpointId(id)
                        .channelType(ChannelType.CUSTOM)
                        .displayName(finalName)
                        .defaultTrustLevel(TrustLevel.EXTERNAL_UNTRUSTED)
                        .trustedOwnerIds(ownerSet)
                        .enabled(true)
                        .transport(this)
                        .build();
            }

            @Override
            public void sendMessage(OutboundChannelMessage message) {
                if (webhookUrl == null) {
                    throw new IllegalStateException("webhookUrl is required for webhook endpoint: " + id);
                }
                Map<String, Object> payload = new LinkedHashMap<String, Object>();
                payload.put("event", "harness.message");
                payload.put("endpointId", id);
                payload.put("text", message == null ? "" : message.getText());
                payload.put("scopeKey", message == null ? null : message.getScopeKey());
                postJson(webhookUrl, CliJson.toJson(payload));
            }

            @Override
            public void sendEscalationCard(EscalationOptionCard card) {
                if (webhookUrl == null) {
                    throw new IllegalStateException("webhookUrl is required for webhook endpoint: " + id);
                }
                Map<String, Object> payload = new LinkedHashMap<String, Object>();
                payload.put("event", "harness.escalation");
                payload.put("endpointId", id);
                payload.put("card", card);
                payload.put("text", "[Escalation] " + (card.getTitle() == null ? "" : card.getTitle())
                        + ": " + (card.getQuestion() == null ? "" : card.getQuestion()));
                postJson(webhookUrl, CliJson.toJson(payload));
            }
        };
    }

    private void rescheduleLocked() {
        if (scheduledTask != null) {
            scheduledTask.cancel(false);
            scheduledTask = null;
        }
        if (closed.get() || !enabled) {
            return;
        }
        long periodSec = Math.max(10L, heartbeatIntervalSeconds);
        scheduledTask = scheduler.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                if (!closed.get() && enabled) {
                    runTickNow(false);
                }
            }
        }, periodSec, periodSec, TimeUnit.SECONDS);
    }

    private void loadConfig() {
        if (!Files.isRegularFile(configFile)) {
            return;
        }
        try {
            String raw = new String(Files.readAllBytes(configFile), StandardCharsets.UTF_8);
            ObjectNode root = CliJson.parseObject(raw);
            if (root == null) {
                return;
            }
            this.enabled = root.path("enabled").asBoolean(false);
            int sec = root.path("heartbeatIntervalSeconds").asInt(DEFAULT_HEARTBEAT_SECONDS);
            this.heartbeatIntervalSeconds = Math.max(10, Math.min(3600, sec));
            JsonNode qh = root.get("quietHours");
            if (qh != null && qh.isObject()) {
                this.quietHoursEnabled = qh.path("enabled").asBoolean(true);
                this.quietStartHour = normalizeHour(qh.path("startHour").asInt(23));
                this.quietEndHour = normalizeHour(qh.path("endHour").asInt(8));
                String z = trimToNull(qh.path("zoneId").asText(null));
                if (z != null) {
                    this.quietZoneId = z;
                }
                this.quietBypassForCritical = qh.path("bypassForCritical").asBoolean(true);
            }
            if (root.has("dreamEnabled")) {
                this.dreamEnabled = root.path("dreamEnabled").asBoolean(true);
            }
            if (root.has("dreamMinEpisodes")) {
                this.dreamMinEpisodes = Math.max(1, Math.min(50, root.path("dreamMinEpisodes").asInt(4)));
            }
            if (root.has("morningBriefAutoSend")) {
                this.morningBriefAutoSend = root.path("morningBriefAutoSend").asBoolean(true);
            }
            if (root.has("systemOne")) {
                proactiveSentinel.applyConfig(root.get("systemOne"));
            }
            JsonNode chArr = root.get("channels");
            channelConfigs.clear();
            if (chArr != null && chArr.isArray()) {
                for (JsonNode n : chArr) {
                    if (n != null && n.isObject()) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> m = io.github.lnyocly.ai4j.harness.HarnessJson.convert(n, LinkedHashMap.class);
                        if (m != null && stringVal(m.get("id")) != null) {
                            channelConfigs.add(m);
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private void saveConfigLocked() {
        try {
            Path parent = configFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, Object> root = new LinkedHashMap<String, Object>();
            root.put("enabled", Boolean.valueOf(enabled));
            root.put("heartbeatIntervalSeconds", Integer.valueOf(heartbeatIntervalSeconds));
            Map<String, Object> qh = new LinkedHashMap<String, Object>();
            qh.put("enabled", Boolean.valueOf(quietHoursEnabled));
            qh.put("startHour", Integer.valueOf(quietStartHour));
            qh.put("endHour", Integer.valueOf(quietEndHour));
            qh.put("zoneId", quietZoneId);
            qh.put("bypassForCritical", Boolean.valueOf(quietBypassForCritical));
            root.put("quietHours", qh);
            root.put("dreamEnabled", Boolean.valueOf(dreamEnabled));
            root.put("dreamMinEpisodes", Integer.valueOf(dreamMinEpisodes));
            root.put("morningBriefAutoSend", Boolean.valueOf(morningBriefAutoSend));
            proactiveSentinel.exportConfig(root);
            root.put("channels", new ArrayList<Map<String, Object>>(channelConfigs));
            Files.write(configFile, CliJson.toPrettyJson(root).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private Map<String, Object> findChannelByIdLocked(String id) {
        for (Map<String, Object> ch : channelConfigs) {
            if (id.equals(stringVal(ch.get("id")))) {
                return ch;
            }
        }
        return null;
    }

    private static Map<String, Object> sanitizeChannelForUi(Map<String, Object> ch) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("id", ch.get("id"));
        out.put("type", ch.get("type"));
        out.put("displayName", ch.get("displayName"));
        out.put("enabled", Boolean.valueOf(Boolean.TRUE.equals(ch.get("enabled"))));
        if (stringVal(ch.get("webhookUrl")) != null) {
            out.put("webhookUrl", ch.get("webhookUrl"));
        }
        if (stringVal(ch.get("appId")) != null) {
            out.put("appId", ch.get("appId"));
        }
        if (stringVal(ch.get("appKey")) != null) {
            out.put("appKey", ch.get("appKey"));
        }
        if (stringVal(ch.get("robotCode")) != null) {
            out.put("robotCode", ch.get("robotCode"));
        }
        if (stringVal(ch.get("defaultChatId")) != null) {
            out.put("defaultChatId", ch.get("defaultChatId"));
        }
        boolean hasSecret = stringVal(ch.get("webhookSecret")) != null
                || stringVal(ch.get("appSecret")) != null
                || stringVal(ch.get("botToken")) != null
                || stringVal(ch.get("verificationToken")) != null;
        out.put("hasSecret", Boolean.valueOf(hasSecret));
        out.put("callbackPath", "/channels/" + ch.get("id") + "/webhook");
        return out;
    }

    private static boolean isScheduleDue(ScheduleRecord sched, Instant now) {
        String expr = trimToNull(sched.getCronExpression());
        long lastMs = sched.getLastTriggeredAtEpochMs();
        long nowMs = now.toEpochMilli();
        if (expr == null) {
            return lastMs <= 0L || (nowMs - lastMs) >= 1800_000L;
        }
        String lower = expr.toLowerCase(Locale.ROOT);
        if (lower.startsWith("interval:")) {
            long sec = parsePositiveLong(lower.substring("interval:".length()), 1800L);
            return lastMs <= 0L || (nowMs - lastMs) >= sec * 1000L;
        }
        // Simple 5-field cron matcher: "min hour dom month dow"
        String[] parts = expr.split("\\s+");
        if (parts.length == 5) {
            ZonedDateTime zdt = ZonedDateTime.ofInstant(now, ZoneId.systemDefault());
            boolean match = matchesCronField(parts[0], zdt.getMinute())
                    && matchesCronField(parts[1], zdt.getHour())
                    && matchesCronField(parts[2], zdt.getDayOfMonth())
                    && matchesCronField(parts[3], zdt.getMonthValue());
            if (!match) {
                return false;
            }
            // At most once per minute bucket
            String bucket = computeTickKey(sched, now);
            return !bucket.equals(sched.getLastClaimTickKey());
        }
        return lastMs <= 0L || (nowMs - lastMs) >= 1800_000L;
    }

    private static boolean matchesCronField(String field, int value) {
        if ("*".equals(field)) {
            return true;
        }
        if (field.startsWith("*/")) {
            long step = parsePositiveLong(field.substring(2), 1L);
            return step > 0 && (value % step == 0);
        }
        for (String token : field.split(",")) {
            try {
                if (Integer.parseInt(token.trim()) == value) {
                    return true;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return false;
    }

    private static String computeTickKey(ScheduleRecord sched, Instant now) {
        String expr = trimToNull(sched.getCronExpression());
        if (expr != null && expr.toLowerCase(Locale.ROOT).startsWith("interval:")) {
            long sec = Math.max(10L, parsePositiveLong(expr.substring("interval:".length()), 1800L));
            long bucket = now.getEpochSecond() / sec;
            return "int-" + bucket;
        }
        ZonedDateTime zdt = ZonedDateTime.ofInstant(now, ZoneId.systemDefault());
        return String.format(Locale.ROOT, "%04d%02d%02d-%02d%02d",
                zdt.getYear(), zdt.getMonthValue(), zdt.getDayOfMonth(), zdt.getHour(), zdt.getMinute());
    }

    private ShellOutcome runShellCheck(String command) {
        DoAnythingScheduleRunner.CommandOutcome out =
                DoAnythingScheduleRunner.runWorkspaceShellCommand(workspacePath, command, 60);
        return new ShellOutcome(out.exitCode, out.output);
    }

    private static void postJson(String urlStr, String jsonBody) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            OutputStream os = conn.getOutputStream();
            os.write(bytes);
            os.flush();
            os.close();
            int code = conn.getResponseCode();
            if (code >= 400) {
                throw new IllegalStateException("Webhook HTTP " + code);
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Webhook delivery failed: " + ex.getMessage(), ex);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private void notifyChanged() {
        if (onStateChanged != null && !closed.get()) {
            try {
                onStateChanged.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        synchronized (lock) {
            if (scheduledTask != null) {
                scheduledTask.cancel(true);
                scheduledTask = null;
            }
            if (gatewayBinding != null) {
                try {
                    gatewayBinding.dispose();
                } catch (RuntimeException ignored) {
                }
            }
            if (adapterRegistry != null) {
                try {
                    adapterRegistry.dispose();
                } catch (RuntimeException ignored) {
                }
            }
            if (channelGateway != null) {
                try {
                    channelGateway.dispose();
                } catch (RuntimeException ignored) {
                }
            }
        }
        scheduler.shutdownNow();
    }

    private static void putOptionalText(Map<String, Object> target, ObjectNode params, String key, boolean secret) {
        if (!params.has(key) || params.get(key).isNull()) {
            return;
        }
        String val = trimToNull(params.get(key).asText(null));
        if (val == null) {
            if (!secret) {
                target.remove(key);
            }
            return;
        }
        if (secret && "***".equals(val)) {
            return;
        }
        target.put(key, val);
    }

    private static String normalizeChannelType(String raw) {
        String s = trimToNull(raw);
        if (s == null) {
            return "webhook";
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if ("feishu".equals(lower) || "lark".equals(lower)) return "feishu";
        if ("dingtalk".equals(lower) || "ding".equals(lower)) return "dingtalk";
        if ("telegram".equals(lower) || "tg".equals(lower)) return "telegram";
        return "webhook";
    }

    private static int normalizeHour(int hour) {
        int m = hour % 24;
        return m < 0 ? m + 24 : m;
    }

    private static long parsePositiveLong(String s, long fallback) {
        try {
            long v = Long.parseLong(s.trim());
            return v > 0 ? v : fallback;
        } catch (Exception ex) {
            return fallback;
        }
    }

    private static String stringVal(Object v) {
        if (v == null) {
            return null;
        }
        return trimToNull(String.valueOf(v));
    }

    private static List<String> extractStringList(Object obj) {
        List<String> out = new ArrayList<String>();
        if (obj instanceof List) {
            for (Object item : (List<?>) obj) {
                String s = stringVal(item);
                if (s != null) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    private static String trimToNull(String s) { if (s == null) return null; String t = s.trim(); return t.isEmpty() ? null : t; }
    private static String truncate(String s, int max) { return s == null ? "" : (s.length() <= max ? s : s.substring(0, max) + "..."); }
    private static String escapeJson(String s) { return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\""); }
    private static final class ShellOutcome { final int exitCode; final String output; ShellOutcome(int exitCode, String output) { this.exitCode = exitCode; this.output = output == null ? "" : output; } }
}
