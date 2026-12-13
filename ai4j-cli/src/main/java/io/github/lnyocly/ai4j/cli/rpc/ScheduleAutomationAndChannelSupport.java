package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.ambient.channel.CrossChannelEscalationCoordinator;
import io.github.lnyocly.ai4j.ambient.heartbeat.QuietHoursPolicy;
import io.github.lnyocly.ai4j.ambient.schedule.ExecutionOverrideGrant;
import io.github.lnyocly.ai4j.ambient.schedule.NaturalLanguageSchedulePlanner;
import io.github.lnyocly.ai4j.ambient.schedule.SchedulePermissionGuard;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.ScheduleRecord;
import io.github.lnyocly.ai4j.harness.ScheduleRunRecord;
import io.github.lnyocly.ai4j.harness.ScheduleRunStatus;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * W16 CLI support for natural-language schedule planning, side-effect-free dry-run preview,
 * single-use one-shot execution overrides, cross-channel escalation resolution with CAS versioning,
 * deduplicated daily digests, and explicit pause/stop/delete schedule lifecycle actions.
 */
final class ScheduleAutomationAndChannelSupport {

    static final String ROUTE_PROPOSE = "/harness/schedule/propose";
    static final String ROUTE_DRY_RUN = "/harness/schedule/dry-run";
    static final String ROUTE_OVERRIDE_ONCE = "/harness/schedule/override-once";
    static final String ROUTE_RESOLVE_CROSS_CHANNEL = "/harness/escalation/resolve-cross-channel";
    static final String ROUTE_DAILY_DIGEST = "/harness/digest/daily";
    static final String ROUTE_DELETE_OR_PAUSE = "/harness/schedule/delete-or-pause";

    static final String RPC_PROPOSE = "harness.schedule.propose";
    static final String RPC_DRY_RUN = "harness.schedule.dry_run";
    static final String RPC_OVERRIDE_ONCE = "harness.schedule.override_once";
    static final String RPC_RESOLVE_CROSS_CHANNEL = "harness.escalation.resolve_cross_channel";
    static final String RPC_DAILY_DIGEST = "harness.digest.daily";
    static final String RPC_DELETE_OR_PAUSE = "harness.schedule.delete_or_pause";

    static final String ACTION_PAUSE_FUTURE = "PAUSE_FUTURE_TRIGGERS";
    static final String ACTION_STOP_CURRENT = "STOP_CURRENT_RUN";
    static final String ACTION_DELETE_SCHEDULE = "DELETE_SCHEDULE";

    private static final ConcurrentHashMap<String, ScheduleAutomationAndChannelSupport> INSTANCES =
            new ConcurrentHashMap<String, ScheduleAutomationAndChannelSupport>();

    private final NaturalLanguageSchedulePlanner planner = new NaturalLanguageSchedulePlanner();
    private volatile SchedulePermissionGuard permissionGuard = new SchedulePermissionGuard();
    private volatile CrossChannelEscalationCoordinator escalationCoordinator;

    ScheduleAutomationAndChannelSupport() {
        QuietHoursPolicy defaultQuiet = QuietHoursPolicy.ofHours(23, 8, ZoneId.of("Asia/Shanghai"));
        this.escalationCoordinator = new CrossChannelEscalationCoordinator(permissionGuard, defaultQuiet);
    }

    static ScheduleAutomationAndChannelSupport forWorkspace(Path workspacePath) {
        String key = workspacePath == null ? "default" : workspacePath.toAbsolutePath().normalize().toString();
        return getOrCreateByKey(key);
    }

    static ScheduleAutomationAndChannelSupport forOrchestrator(HarnessRuntimeOrchestrator orchestrator) {
        String key = "default";
        if (orchestrator != null && orchestrator.getProjectPolicyStore() != null) {
            Object ws = orchestrator.getProjectPolicyStore().snapshot().get("workspacePath");
            key = (ws != null && !String.valueOf(ws).trim().isEmpty())
                    ? Paths.get(String.valueOf(ws).trim()).toAbsolutePath().normalize().toString()
                    : ("orch-" + System.identityHashCode(orchestrator));
        }
        ScheduleAutomationAndChannelSupport support = getOrCreateByKey(key);
        support.bindOrchestrator(orchestrator);
        return support;
    }

    private synchronized void bindOrchestrator(HarnessRuntimeOrchestrator orchestrator) {
        HarnessControlPlaneService cp = extractControlPlane(orchestrator);
        Object gw = cp == null ? null : cp.getGateway();
        if (gw == null) return;
        CrossChannelEscalationCoordinator shared = CrossChannelEscalationCoordinator.forGateway(gw);
        if (this.escalationCoordinator != shared) {
            if (shared.getPermissionGuard() != null && !this.permissionGuard.hasAnyGrants()) {
                this.permissionGuard = shared.getPermissionGuard();
            } else {
                shared.bindPermissionGuard(this.permissionGuard);
            }
            if (!shared.getQuietHoursPolicy().isEnabled()) {
                shared.setQuietHoursPolicy(QuietHoursPolicy.ofHours(23, 8, ZoneId.of("Asia/Shanghai")));
            }
            this.escalationCoordinator = shared;
        }
    }

    private static ScheduleAutomationAndChannelSupport getOrCreateByKey(String key) {
        ScheduleAutomationAndChannelSupport existing = INSTANCES.get(key);
        if (existing != null) return existing;
        ScheduleAutomationAndChannelSupport created = new ScheduleAutomationAndChannelSupport();
        ScheduleAutomationAndChannelSupport raced = INSTANCES.putIfAbsent(key, created);
        return raced != null ? raced : created;
    }

    static String mapPostPathToRpc(String path) {
        if (ROUTE_PROPOSE.equals(path)) return RPC_PROPOSE;
        if (ROUTE_DRY_RUN.equals(path)) return RPC_DRY_RUN;
        if (ROUTE_OVERRIDE_ONCE.equals(path)) return RPC_OVERRIDE_ONCE;
        if (ROUTE_RESOLVE_CROSS_CHANNEL.equals(path)) return RPC_RESOLVE_CROSS_CHANNEL;
        if (ROUTE_DAILY_DIGEST.equals(path)) return RPC_DAILY_DIGEST;
        if (ROUTE_DELETE_OR_PAUSE.equals(path)) return RPC_DELETE_OR_PAUSE;
        return null;
    }

    static boolean isSupportedRpc(String method) {
        return RPC_PROPOSE.equals(method)
                || RPC_DRY_RUN.equals(method)
                || RPC_OVERRIDE_ONCE.equals(method)
                || RPC_RESOLVE_CROSS_CHANNEL.equals(method)
                || RPC_DAILY_DIGEST.equals(method)
                || RPC_DELETE_OR_PAUSE.equals(method);
    }

    static Map<String, Object> handleRpc(String method, ObjectNode params, HarnessRuntimeOrchestrator orchestrator) {
        ScheduleAutomationAndChannelSupport support = forOrchestrator(orchestrator);
        if (RPC_PROPOSE.equals(method)) return support.proposeSchedule(params, orchestrator);
        if (RPC_DRY_RUN.equals(method)) return support.dryRunSchedule(params);
        if (RPC_OVERRIDE_ONCE.equals(method)) return support.overrideOnce(params);
        if (RPC_RESOLVE_CROSS_CHANNEL.equals(method)) return support.resolveCrossChannel(params);
        if (RPC_DAILY_DIGEST.equals(method)) return support.dailyDigest(params);
        if (RPC_DELETE_OR_PAUSE.equals(method)) return support.deleteOrPauseSchedule(params, orchestrator);
        throw new IllegalArgumentException("Unsupported schedule/channel RPC method: " + method);
    }

    SchedulePermissionGuard getPermissionGuard() {
        return permissionGuard;
    }

    CrossChannelEscalationCoordinator getEscalationCoordinator() {
        return escalationCoordinator;
    }

    Map<String, Object> proposeSchedule(ObjectNode params, HarnessRuntimeOrchestrator orchestrator) {
        String intent = firstNonBlank(optStr(params, "intent"), optStr(params, "prompt"));
        if (intent == null) throw new IllegalArgumentException("Missing required parameter: intent");
        List<String> availableHosts = resolveAvailableHosts(params, orchestrator);
        NaturalLanguageSchedulePlanner.SchedulePlanProposal proposal = planner.plan(
                NaturalLanguageSchedulePlanner.PlanningRequest.builder()
                        .intent(intent).projectId(optStr(params, "projectId")).timeZone(optStr(params, "timeZone"))
                        .availableHostIds(availableHosts).preferredHostId(optStr(params, "preferredHostId"))
                        .defaultNotifyTargets(stringList(params, "notifyTargets")).maxRunsPerDay(optInt(params, "maxRunsPerDay"))
                        .maxDurationSeconds(optInt(params, "maxDurationSeconds")).maxConcurrency(optInt(params, "maxConcurrency"))
                        .build());
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("proposal", proposalToMap(proposal));
        out.put("a2uiSuggestionCard", proposal.getA2uiSuggestionCard());
        return out;
    }

    Map<String, Object> dryRunSchedule(ObjectNode params) {
        String name = firstNonBlank(optStr(params, "name"), optStr(params, "scheduleName"), "schedule-preview");
        String projectId = firstNonBlank(optStr(params, "projectId"), "default-project");
        String timeZone = firstNonBlank(optStr(params, "timeZone"), NaturalLanguageSchedulePlanner.DEFAULT_TIME_ZONE);
        String cron = firstNonBlank(optStr(params, "cronExpression"), optStr(params, "cron"), "0 2 * * *");
        String checkCmd = firstNonBlank(optStr(params, "checkCommand"), optStr(params, "daTarget"), "inspect --readonly");
        String host = firstNonBlank(optStr(params, "assignedHostId"), NaturalLanguageSchedulePlanner.UNASSIGNED_HOST);
        List<String> allowedOps = stringList(params, "allowedOperations");
        boolean writeCapable = params != null && params.path("writeCapable").asBoolean(false);
        Integer reqRuns = optInt(params, "maxRunsPerDay");
        Integer reqDur = optInt(params, "maxDurationSeconds");
        int maxRuns = reqRuns == null ? NaturalLanguageSchedulePlanner.DEFAULT_MAX_RUNS_PER_DAY : reqRuns.intValue();
        int maxDur = reqDur == null ? NaturalLanguageSchedulePlanner.DEFAULT_MAX_DURATION_SECONDS : reqDur.intValue();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("preview", buildDryRunPreview(name, projectId, timeZone, cron, checkCmd, allowedOps, writeCapable, host, maxRuns, maxDur));
        return out;
    }

    Map<String, Object> overrideOnce(ObjectNode params) {
        String scheduleId = optStr(params, "scheduleId");
        if (scheduleId == null) throw new IllegalArgumentException("Missing required parameter: scheduleId");
        String mode = firstNonBlank(optStr(params, "mode"), "grant").toLowerCase(Locale.ROOT);
        if ("consume".equals(mode)) {
            String runId = firstNonBlank(optStr(params, "runId"), "run-once");
            SchedulePermissionGuard.EffectiveRunPermission perm = permissionGuard.consumeForRun(scheduleId, runId);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("permission", permissionToMap(perm));
            out.put("baselineWriteCapable", Boolean.valueOf(permissionGuard.getBaseline(scheduleId).isWriteCapable()));
            return out;
        }
        DaemonAuthContext.assertHumanOrOwnerIfAuthenticated(RPC_OVERRIDE_ONCE);
        DaemonAuthContext authCtx = DaemonAuthContext.current();
        String approvedBy = authCtx != null
                ? authCtx.getActor().resolveKind().wireValue() + ":" + authCtx.getActor().getId()
                : firstNonBlank(optStr(params, "approvedBy"), "owner");
        long ttl = params != null && params.has("ttlSeconds") && params.get("ttlSeconds").isNumber()
                ? params.get("ttlSeconds").asLong(3600L) : 3600L;
        ExecutionOverrideGrant grant = permissionGuard.grantOneShotOverride(
                scheduleId, optStr(params, "targetRunId"), stringList(params, "grantedOperations"),
                approvedBy,
                firstNonBlank(optStr(params, "approvedChannel"), "desktop"),
                firstNonBlank(optStr(params, "reason"), "Single-use repair approval"), ttl, System.currentTimeMillis());
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("override", overrideToMap(grant));
        out.put("baselineMutated", Boolean.FALSE);
        out.put("baselineWriteCapable", Boolean.valueOf(permissionGuard.getBaseline(scheduleId).isWriteCapable()));
        return out;
    }

    Map<String, Object> resolveCrossChannel(ObjectNode params) {
        String op = firstNonBlank(optStr(params, "op"), "resolve").toLowerCase(Locale.ROOT);
        if ("list".equals(op)) {
            List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
            for (CrossChannelEscalationCoordinator.EscalationState s : escalationCoordinator.listEscalations()) {
                items.add(escalationToMap(s));
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("escalations", items);
            return out;
        }
        if ("register".equals(op) || "seed".equals(op)) {
            CrossChannelEscalationCoordinator.OverrideScope scope = parseOverrideScope(optStr(params, "overrideScope"));
            CrossChannelEscalationCoordinator.EscalationState reg = escalationCoordinator.registerEscalation(
                    optStr(params, "escalationId"),
                    optStr(params, "title"),
                    optStr(params, "summary"),
                    optStr(params, "scheduleId"),
                    optStr(params, "runId"),
                    scope,
                    stringList(params, "channels")
            );
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("escalation", escalationToMap(reg));
            return out;
        }

        String escalationId = optStr(params, "escalationId");
        if (escalationId == null) {
            throw new IllegalArgumentException("Missing required parameter: escalationId");
        }
        if (escalationCoordinator.getEscalation(escalationId) == null
                && params != null && params.path("autoRegister").asBoolean(false)) {
            escalationCoordinator.registerEscalation(
                    escalationId,
                    optStr(params, "title"),
                    optStr(params, "summary"),
                    optStr(params, "scheduleId"),
                    optStr(params, "runId"),
                    parseOverrideScope(optStr(params, "overrideScope")),
                    stringList(params, "channels")
            );
        }

        DaemonAuthContext.assertHumanOrOwnerIfAuthenticated(RPC_RESOLVE_CROSS_CHANNEL);
        DaemonAuthContext authCtx = DaemonAuthContext.current();
        String actorId = authCtx != null
                ? authCtx.getActor().resolveKind().wireValue() + ":" + authCtx.getActor().getId()
                : firstNonBlank(optStr(params, "actorId"), "owner");
        long expectedVersion = params != null && params.has("expectedVersion")
                ? params.get("expectedVersion").asLong(1L)
                : 1L;
        CrossChannelEscalationCoordinator.ResolutionResult res = escalationCoordinator.resolve(
                CrossChannelEscalationCoordinator.ResolveRequest.builder()
                        .escalationId(escalationId)
                        .expectedVersion(expectedVersion)
                        .action(firstNonBlank(optStr(params, "action"), "approve_once"))
                        .actorId(actorId)
                        .channel(firstNonBlank(optStr(params, "channel"), "desktop"))
                        .overrideScope(parseOverrideScope(optStr(params, "overrideScope")))
                        .grantedOperations(stringList(params, "grantedOperations"))
                        .reason(optStr(params, "reason"))
                        .nowEpochMs(System.currentTimeMillis())
                        .build()
        );

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.valueOf(res.isAccepted()));
        out.put("status", Integer.valueOf(res.getHttpStatus()));
        out.put("errorCode", res.getErrorCode());
        out.put("localizedMessageZh", res.getLocalizedMessageZh());
        out.put("localizedMessageEn", res.getLocalizedMessageEn());
        if (res.getEscalation() != null) {
            out.put("escalation", escalationToMap(res.getEscalation()));
        }
        if (res.getGrantedOverride() != null) {
            out.put("grantedOverride", overrideToMap(res.getGrantedOverride()));
        }
        List<Map<String, Object>> invs = new ArrayList<Map<String, Object>>();
        for (CrossChannelEscalationCoordinator.ChannelInvalidationNotice inv : res.getInvalidations()) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("targetChannel", inv.getTargetChannel());
            m.put("escalationId", inv.getEscalationId());
            m.put("invalidatedVersion", Long.valueOf(inv.getInvalidatedVersion()));
            m.put("authoritativeVersion", Long.valueOf(inv.getAuthoritativeVersion()));
            m.put("resolvedBy", inv.getResolvedBy());
            m.put("resolvedChannel", inv.getResolvedChannel());
            m.put("resolutionAction", inv.getResolutionAction());
            m.put("messageZh", inv.getMessageZh());
            m.put("messageEn", inv.getMessageEn());
            invs.add(m);
        }
        out.put("invalidations", invs);
        return out;
    }

    Map<String, Object> dailyDigest(ObjectNode params) {
        if (params != null && params.has("recordEvent") && params.get("recordEvent").isObject()) {
            JsonNode ev = params.get("recordEvent");
            String catRaw = ev.path("category").asText("ANOMALY").trim().toUpperCase(Locale.ROOT);
            CrossChannelEscalationCoordinator.DigestCategory cat;
            try {
                cat = CrossChannelEscalationCoordinator.DigestCategory.valueOf(catRaw);
            } catch (IllegalArgumentException ex) {
                cat = CrossChannelEscalationCoordinator.DigestCategory.ANOMALY;
            }
            escalationCoordinator.recordDigestEvent(CrossChannelEscalationCoordinator.DigestEvent.builder()
                    .category(cat)
                    .entityId(ev.path("entityId").asText(null))
                    .scheduleId(ev.path("scheduleId").asText(null))
                    .title(ev.path("title").asText(null))
                    .summary(ev.path("summary").asText(null))
                    .deepLink(ev.path("deepLink").asText(null))
                    .critical(ev.path("critical").asBoolean(false))
                    .occurredAtEpochMs(ev.path("occurredAtEpochMs").asLong(System.currentTimeMillis()))
                    .build());
        }
        QuietHoursPolicy overridePolicy = null;
        if (params != null && params.has("quietHours") && params.get("quietHours").isObject()) {
            JsonNode qh = params.get("quietHours");
            overridePolicy = QuietHoursPolicy.builder()
                    .enabled(qh.path("enabled").asBoolean(true))
                    .startHour(qh.path("startHour").asInt(23))
                    .endHour(qh.path("endHour").asInt(8))
                    .zoneId(firstNonBlank(qh.path("zoneId").asText(null), "Asia/Shanghai"))
                    .bypassForCritical(qh.path("bypassForCritical").asBoolean(true))
                    .build();
        }
        Instant now = params != null && params.has("nowEpochMs") && params.get("nowEpochMs").isNumber()
                ? Instant.ofEpochMilli(params.get("nowEpochMs").asLong())
                : Instant.now();
        CrossChannelEscalationCoordinator.DailyDigestReport report = escalationCoordinator.buildDailyDigest(
                optStr(params, "dateKey"),
                optStr(params, "timeZone"),
                overridePolicy,
                now
        );
        List<Map<String, Object>> entries = new ArrayList<Map<String, Object>>();
        for (CrossChannelEscalationCoordinator.DailyDigestEntry e : report.getEntries()) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("dedupeKey", e.getDedupeKey());
            m.put("category", e.getCategory().name());
            m.put("entityId", e.getEntityId());
            m.put("title", e.getTitle());
            m.put("latestSummary", e.getLatestSummary());
            m.put("deepLink", e.getDeepLink());
            m.put("occurrenceCount", Integer.valueOf(e.getOccurrenceCount()));
            m.put("critical", Boolean.valueOf(e.isCritical()));
            m.put("latestOccurredAtEpochMs", Long.valueOf(e.getLatestOccurredAtEpochMs()));
            entries.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("dateKey", report.getDateKey());
        out.put("timeZone", report.getTimeZone());
        out.put("quietNow", Boolean.valueOf(report.isQuietNow()));
        out.put("deferredDuringQuietHours", Boolean.valueOf(report.isDeferredDuringQuietHours()));
        out.put("bypassedForCritical", Boolean.valueOf(report.isBypassedForCritical()));
        out.put("silentRoutinePassCount", Integer.valueOf(report.getSilentRoutinePassCount()));
        out.put("rawEventCount", Integer.valueOf(report.getRawEventCount()));
        out.put("deduplicatedEntryCount", Integer.valueOf(report.getDeduplicatedEntryCount()));
        out.put("entries", entries);
        return out;
    }

    Map<String, Object> deleteOrPauseSchedule(ObjectNode params, HarnessRuntimeOrchestrator orchestrator) {
        return deleteOrPauseSchedule(params, extractControlPlane(orchestrator));
    }

    synchronized Map<String, Object> deleteOrPauseSchedule(ObjectNode params, HarnessControlPlaneService controlPlane) {
        final String scheduleId = optStr(params, "scheduleId");
        if (scheduleId == null) {
            throw new IllegalArgumentException("Missing required parameter: scheduleId");
        }
        final String action = firstNonBlank(optStr(params, "action"), ACTION_PAUSE_FUTURE).toUpperCase(Locale.ROOT);
        if (!ACTION_PAUSE_FUTURE.equals(action) && !ACTION_STOP_CURRENT.equals(action) && !ACTION_DELETE_SCHEDULE.equals(action)) {
            throw new IllegalArgumentException("Unsupported schedule lifecycle action: " + action);
        }
        if (controlPlane == null || controlPlane.getGateway() == null) {
            throw new IllegalStateException("Harness control plane is unavailable to mutate schedule: " + scheduleId);
        }
        final HarnessIncrementalStore incrementalStore = controlPlane.getGateway().incrementalStore();
        final boolean keepHistory = !ACTION_DELETE_SCHEDULE.equals(action)
                || (params != null && params.path("keepHistory").asBoolean(false));
        final boolean[] futureEnabled = new boolean[]{false};
        final int[] cancelledRuns = new int[]{0};
        final boolean[] deleted = new boolean[]{false};
        final long now = System.currentTimeMillis();

        if (ACTION_PAUSE_FUTURE.equals(action)) {
            ObjectNode toggleParams = CliJson.newObject();
            toggleParams.put("scheduleId", scheduleId);
            toggleParams.put("enabled", false);
            controlPlane.toggleSchedule(toggleParams);
            HarnessEntityRecord pausedRow = incrementalStore.getEntity("SCHEDULE", scheduleId);
            ScheduleRecord paused = pausedRow == null || pausedRow.getPayloadJson() == null
                    ? null : HarnessJson.fromJson(pausedRow.getPayloadJson(), ScheduleRecord.class);
            futureEnabled[0] = paused != null && paused.isEnabled();
        } else {
            incrementalStore.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Void>() {
                @Override
                public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                    ScheduleRecord existing = ctx.getEntityAs("SCHEDULE", scheduleId, ScheduleRecord.class);
                    if (existing == null) {
                        throw new IllegalArgumentException("Schedule not found: " + scheduleId);
                    }
                    int cancelled = 0;
                    List<HarnessEntityRecord> runRows = ctx.listEntitiesByRef("SCHEDULE_RUN", scheduleId);
                    for (HarnessEntityRecord row : runRows) {
                        if (row == null || row.getPayloadJson() == null) {
                            continue;
                        }
                        ScheduleRunRecord run = HarnessJson.fromJson(row.getPayloadJson(), ScheduleRunRecord.class);
                        if (run == null || !scheduleId.equals(run.getScheduleId())) {
                            continue;
                        }
                        if (run.getStatus() == ScheduleRunStatus.CLAIMED) {
                            run.setStatus(ScheduleRunStatus.FAILED);
                            run.setError("Stopped by operator");
                            run.setFinishedAtEpochMs(now);
                            cancelled++;
                            if (!ACTION_DELETE_SCHEDULE.equals(action) || keepHistory) {
                                ctx.upsertEntity(HarnessEntityRecord.builder()
                                        .tenantId(ctx.getTenantId())
                                        .harnessId(ctx.getHarnessId())
                                        .entityType("SCHEDULE_RUN")
                                        .entityId(run.getScheduleRunId())
                                        .entityVersion(1L)
                                        .scopeKey(run.getScopeKey())
                                        .taskId(run.getRemediationTaskId())
                                        .executionId(run.getRemediationExecutionId())
                                        .refId(run.getScheduleId())
                                        .status(run.getStatus().name())
                                        .updatedAtEpochMs(Math.max(run.getCreatedAtEpochMs(), run.getFinishedAtEpochMs()))
                                        .payloadJson(HarnessJson.toJson(run))
                                        .build());
                            }
                        }
                        if (ACTION_DELETE_SCHEDULE.equals(action) && !keepHistory) {
                            ctx.deleteEntity("SCHEDULE_RUN", run.getScheduleRunId());
                        }
                    }
                    cancelledRuns[0] = cancelled;
                    if (ACTION_DELETE_SCHEDULE.equals(action)) {
                        ctx.deleteEntity("SCHEDULE", scheduleId);
                        deleted[0] = true;
                        futureEnabled[0] = false;
                    } else {
                        futureEnabled[0] = existing.isEnabled();
                    }
                    return null;
                }
            });
            notifyControlPlaneChanged(controlPlane);
        }

        boolean activeRunCancelled = cancelledRuns[0] > 0;
        String impactZh;
        String impactEn;
        if (ACTION_PAUSE_FUTURE.equals(action)) {
            impactZh = "已暂停未来定时触发，历史运行记录与证据已完整保留。";
            impactEn = "Future triggers paused; historical runs and evidence preserved.";
        } else if (ACTION_STOP_CURRENT.equals(action)) {
            impactZh = activeRunCancelled
                    ? ("已停止当前正在执行的 " + cancelledRuns[0] + " 次运行，后续周期计划保持不变。")
                    : "当前无正在执行的运行实例，后续周期计划保持不变。";
            impactEn = activeRunCancelled
                    ? ("Stopped " + cancelledRuns[0] + " active run(s); future schedule triggers remain unchanged.")
                    : "No active run in progress; future schedule triggers remain unchanged.";
        } else {
            impactZh = "已删除定时计划并取消所有未来触发。";
            impactEn = "Schedule deleted and all future triggers removed.";
        }

        Map<String, Object> record = new LinkedHashMap<String, Object>();
        record.put("scheduleId", scheduleId);
        record.put("action", action);
        record.put("keepHistory", Boolean.valueOf(keepHistory));
        record.put("futureTriggersEnabled", Boolean.valueOf(futureEnabled[0]));
        record.put("activeRunCancelled", Boolean.valueOf(activeRunCancelled));
        record.put("cancelledRunCount", Integer.valueOf(cancelledRuns[0]));
        record.put("deleted", Boolean.valueOf(deleted[0]));
        record.put("impactZh", impactZh);
        record.put("impactEn", impactEn);
        record.put("updatedAtEpochMs", Long.valueOf(now));

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("result", record);
        return out;
    }

    private static HarnessControlPlaneService extractControlPlane(HarnessRuntimeOrchestrator orchestrator) {
        if (orchestrator == null) return null;
        try {
            Field f = HarnessRuntimeOrchestrator.class.getDeclaredField("controlPlane");
            f.setAccessible(true);
            Object val = f.get(orchestrator);
            return val instanceof HarnessControlPlaneService ? (HarnessControlPlaneService) val : null;
        } catch (NoSuchFieldException | IllegalAccessException | SecurityException ignored) {
            return null;
        }
    }

    private static void notifyControlPlaneChanged(HarnessControlPlaneService controlPlane) {
        try {
            Method m = HarnessControlPlaneService.class.getDeclaredMethod("notifyChanged");
            m.setAccessible(true);
            m.invoke(controlPlane);
        } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException | SecurityException ignored) {
            // Optional callback hook when control plane listener is unavailable
        }
    }

    static Map<String, Object> buildDryRunPreview(String name, String projectId, String timeZone, String cron,
                                                  String commandOrTarget, List<String> allowedOps, boolean writeCapable,
                                                  String assignedHostId, int maxRunsPerDay, int maxDurationSeconds) {
        String host = firstNonBlank(assignedHostId, NaturalLanguageSchedulePlanner.UNASSIGNED_HOST);
        boolean hostReady = !NaturalLanguageSchedulePlanner.UNASSIGNED_HOST.equalsIgnoreCase(host);
        List<String> ops = (allowedOps == null || allowedOps.isEmpty())
                ? new ArrayList<String>(SchedulePermissionGuard.DEFAULT_READ_ONLY_OPS)
                : new ArrayList<String>(allowedOps);
        List<String> nextTriggers = NaturalLanguageSchedulePlanner.computeNextTriggerIso(cron, timeZone, Instant.now(), 3);
        List<String> steps = Arrays.asList(
                "[1/4] 校验只读权限边界：" + String.join(", ", ops) + (writeCapable ? "（含写入权限）" : "（禁止写入与修改）"),
                "[2/4] 检查目标宿主状态：" + (hostReady ? ("已分配可用宿主 " + host) : "未分配可用宿主（UNASSIGNED_HOST）"),
                "[3/4] 模拟检查目标：" + firstNonBlank(commandOrTarget, "readonly-health-check") + "（不执行真实命令、不修改工作区）",
                "[4/4] 校验配额与静默策略：每日最多 " + maxRunsPerDay + " 次，单次上限 " + maxDurationSeconds + " 秒；常规通过保持静默"
        );
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("dryRun", Boolean.TRUE);
        out.put("sideEffectsPerformed", Boolean.FALSE);
        out.put("scheduleName", firstNonBlank(name, "schedule-preview"));
        out.put("projectId", firstNonBlank(projectId, "default-project"));
        out.put("timeZone", firstNonBlank(timeZone, NaturalLanguageSchedulePlanner.DEFAULT_TIME_ZONE));
        out.put("cronExpression", firstNonBlank(cron, "0 2 * * *"));
        out.put("readOnlyBoundary", Boolean.valueOf(!writeCapable));
        out.put("writeCapable", Boolean.valueOf(writeCapable));
        out.put("allowedOperations", ops);
        out.put("assignedHostId", host);
        out.put("hostReady", Boolean.valueOf(hostReady));
        out.put("hostWarning", hostReady ? null : "未分配可用宿主，保存后暂不会自动运行");
        out.put("nextTriggers", nextTriggers);
        out.put("simulatedSteps", steps);
        out.put("maxRunsPerDay", Integer.valueOf(maxRunsPerDay));
        out.put("maxDurationSeconds", Integer.valueOf(maxDurationSeconds));
        return out;
    }

    private static List<String> resolveAvailableHosts(ObjectNode params, HarnessRuntimeOrchestrator orchestrator) {
        if (params != null && params.has("availableHostIds") && params.get("availableHostIds").isArray()) {
            return stringList(params, "availableHostIds");
        }
        if (orchestrator == null) {
            return Collections.emptyList();
        }
        List<String> hosts = new ArrayList<String>();
        for (Map<String, Object> rt : orchestrator.listRuntimeInstances()) {
            if (rt == null) continue;
            if ("ready".equalsIgnoreCase(String.valueOf(rt.get("health"))) && !Boolean.FALSE.equals(rt.get("enabled"))) {
                String id = rt.get("id") == null ? null : String.valueOf(rt.get("id")).trim();
                if (id != null && !id.isEmpty()) hosts.add(id);
            }
        }
        return hosts;
    }

    private static Map<String, Object> proposalToMap(NaturalLanguageSchedulePlanner.SchedulePlanProposal p) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("proposalId", p.getProposalId()); m.put("name", p.getName()); m.put("originalIntent", p.getOriginalIntent());
        m.put("projectId", p.getProjectId()); m.put("timeZone", p.getTimeZone()); m.put("cronExpression", p.getCronExpression());
        m.put("cadenceSummary", p.getCadenceSummary()); m.put("firstRunAt", p.getFirstRunAt());
        m.put("firstRunAtEpochMs", Long.valueOf(p.getFirstRunAtEpochMs())); m.put("nextRuns", p.getNextRuns());
        m.put("mode", p.getMode()); m.put("allowedOperations", p.getAllowedOperations());
        m.put("writeCapable", Boolean.valueOf(p.isWriteCapable())); m.put("assignedHostId", p.getAssignedHostId());
        m.put("canRun", Boolean.valueOf(p.isCanRun())); m.put("hostWarning", p.getHostWarning());
        m.put("maxRunsPerDay", Integer.valueOf(p.getMaxRunsPerDay())); m.put("maxDurationSeconds", Integer.valueOf(p.getMaxDurationSeconds()));
        m.put("maxConcurrency", Integer.valueOf(p.getMaxConcurrency())); m.put("notifyTargets", p.getNotifyTargets());
        m.put("stopConditions", p.getStopConditions()); m.put("checkCommand", p.getCheckCommand());
        return m;
    }

    private static Map<String, Object> overrideToMap(ExecutionOverrideGrant g) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("overrideId", g.getOverrideId()); m.put("scheduleId", g.getScheduleId()); m.put("targetRunId", g.getTargetRunId());
        m.put("scope", g.getScope()); m.put("grantedOperations", g.getGrantedOperations()); m.put("approvedBy", g.getApprovedBy());
        m.put("approvedChannel", g.getApprovedChannel()); m.put("reason", g.getReason());
        m.put("createdAtEpochMs", Long.valueOf(g.getCreatedAtEpochMs())); m.put("expiresAtEpochMs", Long.valueOf(g.getExpiresAtEpochMs()));
        m.put("consumed", Boolean.valueOf(g.isConsumed())); m.put("consumedByRunId", g.getConsumedByRunId());
        return m;
    }

    private static Map<String, Object> permissionToMap(SchedulePermissionGuard.EffectiveRunPermission p) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("scheduleId", p.getScheduleId()); m.put("runId", p.getRunId()); m.put("writeCapable", Boolean.valueOf(p.isWriteCapable()));
        m.put("overrideConsumed", Boolean.valueOf(p.isOverrideConsumed())); m.put("consumedOverrideId", p.getConsumedOverrideId());
        m.put("approvedBy", p.getApprovedBy()); m.put("approvedChannel", p.getApprovedChannel());
        m.put("baselineOperations", p.getBaselineOperations()); m.put("effectiveOperations", p.getEffectiveOperations());
        m.put("baselineMutated", Boolean.valueOf(p.isBaselineMutated()));
        return m;
    }

    private static Map<String, Object> escalationToMap(CrossChannelEscalationCoordinator.EscalationState s) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("escalationId", s.getEscalationId()); m.put("version", Long.valueOf(s.getVersion())); m.put("status", s.getStatus().name());
        m.put("title", s.getTitle()); m.put("summary", s.getSummary()); m.put("scheduleId", s.getScheduleId());
        m.put("runId", s.getRunId()); m.put("overrideScope", s.getOverrideScope().name()); m.put("resolvedBy", s.getResolvedBy());
        m.put("resolvedChannel", s.getResolvedChannel()); m.put("resolutionAction", s.getResolutionAction());
        m.put("resolvedAtEpochMs", Long.valueOf(s.getResolvedAtEpochMs())); m.put("createdAtEpochMs", Long.valueOf(s.getCreatedAtEpochMs()));
        m.put("consumedOverrideId", s.getConsumedOverrideId()); m.put("activeChannels", s.getActiveChannels()); m.put("deepLink", s.getDeepLink());
        return m;
    }

    private static CrossChannelEscalationCoordinator.OverrideScope parseOverrideScope(String raw) {
        if (raw == null) return CrossChannelEscalationCoordinator.OverrideScope.STANDARD;
        return "ONE_SHOT_FIX".equalsIgnoreCase(raw.trim())
                ? CrossChannelEscalationCoordinator.OverrideScope.ONE_SHOT_FIX
                : CrossChannelEscalationCoordinator.OverrideScope.STANDARD;
    }

    private static List<String> stringList(ObjectNode params, String key) {
        List<String> out = new ArrayList<String>();
        if (params != null && params.has(key) && params.get(key).isArray()) {
            for (JsonNode n : params.get(key)) {
                String v = n == null || n.isNull() ? null : n.asText("").trim();
                if (v != null && !v.isEmpty()) out.add(v);
            }
        }
        return out;
    }

    private static Integer optInt(ObjectNode params, String key) {
        if (params == null || !params.has(key) || !params.get(key).isNumber()) return null;
        return Integer.valueOf(params.get(key).asInt());
    }

    private static String optStr(ObjectNode params, String key) {
        if (params == null || !params.has(key) || params.get(key).isNull()) return null;
        String v = params.get(key).asText("").trim();
        return v.isEmpty() ? null : v;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return null;
    }
}
