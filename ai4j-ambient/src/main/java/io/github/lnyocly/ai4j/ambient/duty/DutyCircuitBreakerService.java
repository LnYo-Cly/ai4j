package io.github.lnyocly.ai4j.ambient.duty;

import io.github.lnyocly.ai4j.ambient.heartbeat.QuietHoursPolicy;
import io.github.lnyocly.ai4j.ambient.schedule.ExecutionOverrideGrant;
import io.github.lnyocly.ai4j.ambient.schedule.SchedulePermissionGuard;
import io.github.lnyocly.ai4j.ambient.support.AmbientSupport;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 24/7 Duty Agent server-side fail-closed hard-stop enforcement service (D8).
 *
 * <p>Evaluates scheduled runs fail-closed before execution against:
 * <ol>
 *   <li>Global one-click emergency kill-switch ({@code GLOBAL_DUTY_PAUSED})</li>
 *   <li>Per-schedule consecutive-failure circuit breaker ({@code PAUSED_CIRCUIT_OPEN})</li>
 *   <li>Quiet-hours hard block ({@code QUIET_HOURS_BLOCKED}, bypassable only by an active human one-shot override)</li>
 *   <li>Per-schedule and global daily budget ceilings (runs/day, tokens/day, cost USD/day -> {@code BUDGET_EXCEEDED})</li>
 * </ol>
 * and maintains structured {@link DutyUsageLedger.DutyBriefingItem} summaries ready for Needs You.</p>
 */
public class DutyCircuitBreakerService {

    public static final String CODE_ALLOWED = "ALLOWED";
    public static final String CODE_GLOBAL_DUTY_PAUSED = "GLOBAL_DUTY_PAUSED";
    public static final String CODE_PAUSED_CIRCUIT_OPEN = "PAUSED_CIRCUIT_OPEN";
    public static final String CODE_QUIET_HOURS_BLOCKED = "QUIET_HOURS_BLOCKED";
    public static final String CODE_BUDGET_EXCEEDED = "BUDGET_EXCEEDED";

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DutyEvaluationResult {
        private boolean allowed;
        private String code;
        private String reason;
        private String scheduleId;
        private String dateKey;
        private boolean quietHoursOverrideApplied;
        private String activeOverrideId;
        private boolean globalPaused;
        private String circuitStatus;
        private int consecutiveFailures;
        private int maxConsecutiveFailures;
        private int currentScheduleRunsToday;
        private int maxScheduleRunsPerDay;
        private long currentScheduleTokensToday;
        private long maxScheduleTokensPerDay;
        private double currentScheduleCostUsdToday;
        private double maxScheduleCostUsdPerDay;
        private int currentGlobalRunsToday;
        private int maxGlobalRunsPerDay;
        private long currentGlobalTokensToday;
        private long maxGlobalTokensPerDay;
        private double currentGlobalCostUsdToday;
        private double maxGlobalCostUsdPerDay;
    }

    public static final class DutyBlockedException extends RuntimeException {
        private final String errorCode;
        private final String scheduleId;
        private final DutyEvaluationResult evaluation;

        public DutyBlockedException(DutyEvaluationResult evaluation) {
            super(evaluation == null ? "Duty execution blocked" : evaluation.getReason());
            this.errorCode = evaluation == null ? CODE_GLOBAL_DUTY_PAUSED : evaluation.getCode();
            this.scheduleId = evaluation == null ? null : evaluation.getScheduleId();
            this.evaluation = evaluation;
        }

        public String getErrorCode() { return errorCode; }
        public String getScheduleId() { return scheduleId; }
        public DutyEvaluationResult getEvaluation() { return evaluation; }
    }

    private final DutyUsageLedger ledger;
    private DutyGuardrailPolicy policy;

    public DutyCircuitBreakerService() { this(DutyGuardrailPolicy.defaults(), new DutyUsageLedger()); }
    public DutyCircuitBreakerService(DutyGuardrailPolicy initialPolicy) { this(initialPolicy, new DutyUsageLedger()); }
    public DutyCircuitBreakerService(DutyGuardrailPolicy initialPolicy, Path stateFile) { this(initialPolicy, new DutyUsageLedger(stateFile)); }

    public DutyCircuitBreakerService(DutyGuardrailPolicy initialPolicy, DutyUsageLedger ledger) {
        this.ledger = ledger == null ? new DutyUsageLedger() : ledger;
        DutyGuardrailPolicy loaded = this.ledger.getPersistedPolicy();
        if (loaded != null) {
            this.policy = loaded.copy();
        } else {
            this.policy = initialPolicy == null ? DutyGuardrailPolicy.defaults() : initialPolicy.copy();
            this.ledger.setPersistedPolicy(this.policy);
        }
    }

    public DutyUsageLedger getLedger() { return ledger; }
    public synchronized DutyGuardrailPolicy getPolicy() { return policy.copy(); }
    public synchronized boolean isGlobalPaused() { return policy.isGlobalPaused(); }

    public synchronized DutyGuardrailPolicy pauseAll(String actor, String reason, Instant now) {
        Instant ts = now == null ? Instant.now() : now;
        String cleanActor = defaultActor(actor);
        String cleanReason = AmbientSupport.trimToNull(reason);
        if (cleanReason == null) {
            cleanReason = "Emergency kill-switch activated by owner";
        }
        policy.setGlobalPaused(true);
        policy.setGlobalPausedBy(cleanActor);
        policy.setGlobalPauseReason(cleanReason);
        policy.setGlobalPausedAtEpochMs(ts.toEpochMilli());
        ledger.setPersistedPolicy(policy);
        ledger.appendBriefing(DutyUsageLedger.DutyBriefingItem.builder()
                .severity(DutyUsageLedger.BriefingSeverity.CRITICAL)
                .code(CODE_GLOBAL_DUTY_PAUSED)
                .title("Global Duty Pause Activated")
                .summary("All scheduled 24/7 executions paused by " + cleanActor + ": " + cleanReason)
                .requiresHumanAction(true)
                .occurredAtEpochMs(ts.toEpochMilli())
                .build());
        return policy.copy();
    }

    public synchronized DutyGuardrailPolicy resumeAll(String actor, String reason, Instant now) {
        Instant ts = now == null ? Instant.now() : now;
        String cleanActor = defaultActor(actor);
        String cleanReason = AmbientSupport.trimToNull(reason);
        policy.setGlobalPaused(false);
        policy.setGlobalPauseReason(null);
        policy.setGlobalPausedBy(null);
        policy.setGlobalPausedAtEpochMs(0L);
        ledger.setPersistedPolicy(policy);
        ledger.resolveGlobalPauseNeedsYou();
        ledger.appendBriefing(DutyUsageLedger.DutyBriefingItem.builder()
                .severity(DutyUsageLedger.BriefingSeverity.INFO)
                .code("GLOBAL_DUTY_RESUMED")
                .title("Global Duty Resumed")
                .summary("Scheduled 24/7 executions resumed by " + cleanActor
                        + (cleanReason == null ? "" : (": " + cleanReason)))
                .requiresHumanAction(false)
                .occurredAtEpochMs(ts.toEpochMilli())
                .build());
        return policy.copy();
    }

    public synchronized DutyGuardrailPolicy updatePolicy(DutyGuardrailPolicy nextPolicy, String actor, Instant now) {
        if (nextPolicy == null) {
            throw new IllegalArgumentException("DutyGuardrailPolicy is required");
        }
        validatePolicy(nextPolicy);
        Instant ts = now == null ? Instant.now() : now;
        String cleanActor = defaultActor(actor);
        this.policy = nextPolicy.copy();
        ledger.setPersistedPolicy(this.policy);
        ledger.appendBriefing(DutyUsageLedger.DutyBriefingItem.builder()
                .severity(DutyUsageLedger.BriefingSeverity.INFO)
                .code("POLICY_UPDATED")
                .title("Duty Guardrail Policy Updated")
                .summary("Policy updated by " + cleanActor
                        + " (globalRuns=" + policy.getGlobalMaxRunsPerDay()
                        + ", scheduleRuns=" + policy.getDefaultScheduleMaxRunsPerDay()
                        + ", maxConsecutiveFailures=" + policy.getMaxConsecutiveFailures() + ")")
                .requiresHumanAction(false)
                .occurredAtEpochMs(ts.toEpochMilli())
                .build());
        return this.policy.copy();
    }

    public synchronized void syncQuietHours(QuietHoursPolicy quietHours) {
        if (quietHours == null) {
            return;
        }
        policy.setQuietHours(quietHours.toBuilder().build());
        if (quietHours.getZoneId() != null && !quietHours.getZoneId().trim().isEmpty()) {
            policy.setZoneId(quietHours.getZoneId().trim());
        }
        ledger.setPersistedPolicy(policy);
    }

    public synchronized DutyUsageLedger.ScheduleCircuitState resetCircuit(String scheduleId,
                                                                          String actor,
                                                                          String reason,
                                                                          Instant now) {
        String id = AmbientSupport.requireNonBlank(scheduleId, "scheduleId");
        Instant ts = now == null ? Instant.now() : now;
        String cleanActor = defaultActor(actor);
        String cleanReason = AmbientSupport.trimToNull(reason);

        DutyUsageLedger.ScheduleCircuitState state = ledger.getCircuitState(id);
        state.setStatus(DutyUsageLedger.ScheduleCircuitStatus.HEALTHY);
        state.setConsecutiveFailures(0);
        state.setOpenedAtEpochMs(0L);
        state.setLastResetBy(cleanActor);
        state.setLastResetAtEpochMs(ts.toEpochMilli());
        DutyUsageLedger.ScheduleCircuitState saved = ledger.saveCircuitState(state);
        ledger.resolveNeedsYouForSchedule(id, CODE_PAUSED_CIRCUIT_OPEN);
        ledger.appendBriefing(DutyUsageLedger.DutyBriefingItem.builder()
                .scheduleId(id)
                .scheduleName(saved.getScheduleName())
                .severity(DutyUsageLedger.BriefingSeverity.INFO)
                .code("CIRCUIT_RESET")
                .title("Duty Circuit Reset: " + firstNonBlank(saved.getScheduleName(), id))
                .summary("Circuit reset to HEALTHY by " + cleanActor
                        + (cleanReason == null ? "" : (": " + cleanReason)))
                .requiresHumanAction(false)
                .occurredAtEpochMs(ts.toEpochMilli())
                .build());
        return saved;
    }

    public DutyEvaluationResult evaluateBeforeRun(String scheduleId,
                                                  String scheduleName,
                                                  Instant now,
                                                  SchedulePermissionGuard permissionGuard) {
        Instant ts = now == null ? Instant.now() : now;
        String overrideId = findActiveOverrideId(permissionGuard, scheduleId, ts.toEpochMilli());
        return evaluateBeforeRun(scheduleId, scheduleName, ts, overrideId != null, overrideId);
    }

    public synchronized DutyEvaluationResult evaluateBeforeRun(String scheduleId,
                                                               String scheduleName,
                                                               Instant now,
                                                               boolean hasActiveHumanOneShotOverride,
                                                               String activeOverrideId) {
        String id = AmbientSupport.requireNonBlank(scheduleId, "scheduleId");
        String displayName = firstNonBlank(scheduleName, id);
        Instant ts = now == null ? Instant.now() : now;
        String dateKey = dateKeyFor(ts);

        DutyUsageLedger.ScheduleCircuitState circuit = ledger.getCircuitState(id);
        DutyUsageLedger.DailyUsage schedUsage = ledger.getScheduleUsage(dateKey, id);
        DutyUsageLedger.DailyUsage globalUsage = ledger.getGlobalUsage(dateKey);

        int maxSchedRuns = policy.effectiveScheduleMaxRunsPerDay(id);
        long maxSchedTokens = policy.effectiveScheduleMaxTokensPerDay(id);
        double maxSchedCost = policy.effectiveScheduleMaxCostUsdPerDay(id);
        int maxGlobalRuns = Math.max(0, policy.getGlobalMaxRunsPerDay());
        long maxGlobalTokens = Math.max(0L, policy.getGlobalMaxTokensPerDay());
        double maxGlobalCost = Math.max(0.0d, policy.getGlobalMaxCostUsdPerDay());
        int maxConsec = policy.effectiveMaxConsecutiveFailures(id);

        DutyEvaluationResult.DutyEvaluationResultBuilder base = DutyEvaluationResult.builder()
                .scheduleId(id)
                .dateKey(dateKey)
                .globalPaused(policy.isGlobalPaused())
                .circuitStatus(circuit.getStatus().name())
                .consecutiveFailures(circuit.getConsecutiveFailures())
                .maxConsecutiveFailures(maxConsec)
                .currentScheduleRunsToday(schedUsage.getRuns())
                .maxScheduleRunsPerDay(maxSchedRuns)
                .currentScheduleTokensToday(schedUsage.getTokens())
                .maxScheduleTokensPerDay(maxSchedTokens)
                .currentScheduleCostUsdToday(schedUsage.getCostUsd())
                .maxScheduleCostUsdPerDay(maxSchedCost)
                .currentGlobalRunsToday(globalUsage.getRuns())
                .maxGlobalRunsPerDay(maxGlobalRuns)
                .currentGlobalTokensToday(globalUsage.getTokens())
                .maxGlobalTokensPerDay(maxGlobalTokens)
                .currentGlobalCostUsdToday(globalUsage.getCostUsd())
                .maxGlobalCostUsdPerDay(maxGlobalCost);

        // 1. Global emergency kill-switch (cannot be bypassed by any override)
        if (policy.isGlobalPaused()) {
            String msg = "Blocked by global emergency kill-switch"
                    + (AmbientSupport.trimToNull(policy.getGlobalPauseReason()) == null
                    ? "" : (": " + policy.getGlobalPauseReason()));
            return base.allowed(false).code(CODE_GLOBAL_DUTY_PAUSED).reason(msg).build();
        }

        // 2. Per-schedule consecutive-failure circuit breaker
        if (circuit.getStatus() == DutyUsageLedger.ScheduleCircuitStatus.PAUSED_CIRCUIT_OPEN) {
            String msg = "Schedule '" + displayName + "' is PAUSED_CIRCUIT_OPEN after "
                    + circuit.getConsecutiveFailures() + "/" + maxConsec
                    + " consecutive failures; explicit human circuit reset is required";
            return base.allowed(false).code(CODE_PAUSED_CIRCUIT_OPEN).reason(msg).build();
        }

        // 3. Quiet-hours hard block (unless explicit active human one-shot override exists)
        boolean quietOverrideApplied = false;
        QuietHoursPolicy qh = policy.getQuietHours();
        if (qh != null && qh.isQuietAt(ts)) {
            if (hasActiveHumanOneShotOverride) {
                quietOverrideApplied = true;
            } else {
                String msg = "Schedule '" + displayName + "' blocked during quiet hours ("
                        + qh.getStartHour() + ":00-" + qh.getEndHour() + ":00 " + qh.getZoneId()
                        + "); requires an explicit active human one-shot override";
                ledger.appendBriefing(DutyUsageLedger.DutyBriefingItem.builder()
                        .scheduleId(id)
                        .scheduleName(displayName)
                        .severity(DutyUsageLedger.BriefingSeverity.WARNING)
                        .code(CODE_QUIET_HOURS_BLOCKED)
                        .title("Quiet Hours Blocked: " + displayName)
                        .summary(msg)
                        .requiresHumanAction(false)
                        .occurredAtEpochMs(ts.toEpochMilli())
                        .build());
                return base.allowed(false).code(CODE_QUIET_HOURS_BLOCKED).reason(msg).build();
            }
        }

        // 4. Per-schedule and global daily budget ceilings (fail-closed)
        String budgetViolation = checkBudgetViolation(
                displayName, schedUsage, globalUsage,
                maxSchedRuns, maxSchedTokens, maxSchedCost,
                maxGlobalRuns, maxGlobalTokens, maxGlobalCost);
        if (budgetViolation != null) {
            ledger.appendBriefing(DutyUsageLedger.DutyBriefingItem.builder()
                    .scheduleId(id)
                    .scheduleName(displayName)
                    .severity(DutyUsageLedger.BriefingSeverity.CRITICAL)
                    .code(CODE_BUDGET_EXCEEDED)
                    .title("Duty Budget Ceiling Reached: " + displayName)
                    .summary(budgetViolation)
                    .requiresHumanAction(true)
                    .occurredAtEpochMs(ts.toEpochMilli())
                    .build());
            return base.allowed(false).code(CODE_BUDGET_EXCEEDED).reason(budgetViolation).build();
        }

        return base.allowed(true)
                .code(CODE_ALLOWED)
                .reason(quietOverrideApplied ? "Allowed via active human one-shot quiet-hours override" : "Allowed")
                .quietHoursOverrideApplied(quietOverrideApplied)
                .activeOverrideId(quietOverrideApplied ? AmbientSupport.trimToNull(activeOverrideId) : null)
                .build();
    }

    public DutyEvaluationResult assertAllowedOrThrow(String scheduleId,
                                                     String scheduleName,
                                                     Instant now,
                                                     SchedulePermissionGuard permissionGuard) {
        DutyEvaluationResult result = evaluateBeforeRun(scheduleId, scheduleName, now, permissionGuard);
        if (!result.isAllowed()) {
            throw new DutyBlockedException(result);
        }
        return result;
    }

    public DutyEvaluationResult assertAllowedOrThrow(String scheduleId,
                                                     String scheduleName,
                                                     Instant now,
                                                     boolean hasActiveHumanOneShotOverride,
                                                     String activeOverrideId) {
        DutyEvaluationResult result = evaluateBeforeRun(
                scheduleId, scheduleName, now, hasActiveHumanOneShotOverride, activeOverrideId);
        if (!result.isAllowed()) {
            throw new DutyBlockedException(result);
        }
        return result;
    }

    public synchronized DutyUsageLedger.ScheduleCircuitState recordRunSuccess(String scheduleId,
                                                                              String scheduleName,
                                                                              long tokensUsed,
                                                                              double costUsd,
                                                                              Instant now) {
        String id = AmbientSupport.requireNonBlank(scheduleId, "scheduleId");
        String displayName = firstNonBlank(scheduleName, id);
        Instant ts = now == null ? Instant.now() : now;
        ledger.recordUsage(dateKeyFor(ts), id, 1, tokensUsed, costUsd, ts.toEpochMilli());

        DutyUsageLedger.ScheduleCircuitState state = ledger.getCircuitState(id);
        state.setScheduleName(displayName);
        state.setConsecutiveFailures(0);
        state.setTotalSuccesses(state.getTotalSuccesses() + 1L);
        return ledger.saveCircuitState(state);
    }

    public synchronized DutyUsageLedger.ScheduleCircuitState recordRunFailure(String scheduleId,
                                                                              String scheduleName,
                                                                              String failureReason,
                                                                              long tokensUsed,
                                                                              double costUsd,
                                                                              Instant now) {
        String id = AmbientSupport.requireNonBlank(scheduleId, "scheduleId");
        String displayName = firstNonBlank(scheduleName, id);
        Instant ts = now == null ? Instant.now() : now;
        String cleanReason = firstNonBlank(failureReason, "Scheduled execution failed");
        ledger.recordUsage(dateKeyFor(ts), id, 1, tokensUsed, costUsd, ts.toEpochMilli());

        DutyUsageLedger.ScheduleCircuitState state = ledger.getCircuitState(id);
        state.setScheduleName(displayName);
        state.setConsecutiveFailures(state.getConsecutiveFailures() + 1);
        state.setTotalFailures(state.getTotalFailures() + 1L);
        state.setLastFailureReason(cleanReason);
        state.setLastFailureAtEpochMs(ts.toEpochMilli());

        int threshold = policy.effectiveMaxConsecutiveFailures(id);
        if (state.getConsecutiveFailures() >= threshold
                && state.getStatus() != DutyUsageLedger.ScheduleCircuitStatus.PAUSED_CIRCUIT_OPEN) {
            state.setStatus(DutyUsageLedger.ScheduleCircuitStatus.PAUSED_CIRCUIT_OPEN);
            state.setOpenedAtEpochMs(ts.toEpochMilli());
            Map<String, Object> meta = new LinkedHashMap<String, Object>();
            meta.put("consecutiveFailures", Integer.valueOf(state.getConsecutiveFailures()));
            meta.put("maxConsecutiveFailures", Integer.valueOf(threshold));
            meta.put("lastFailureReason", cleanReason);
            ledger.appendBriefing(DutyUsageLedger.DutyBriefingItem.builder()
                    .scheduleId(id)
                    .scheduleName(displayName)
                    .severity(DutyUsageLedger.BriefingSeverity.CRITICAL)
                    .code(CODE_PAUSED_CIRCUIT_OPEN)
                    .title("Circuit Opened: " + displayName)
                    .summary("Schedule '" + displayName + "' tripped to PAUSED_CIRCUIT_OPEN after "
                            + state.getConsecutiveFailures() + " consecutive failures. Last error: " + cleanReason)
                    .requiresHumanAction(true)
                    .occurredAtEpochMs(ts.toEpochMilli())
                    .metadata(meta)
                    .build());
        } else {
            ledger.appendBriefing(DutyUsageLedger.DutyBriefingItem.builder()
                    .scheduleId(id)
                    .scheduleName(displayName)
                    .severity(DutyUsageLedger.BriefingSeverity.WARNING)
                    .code("RUN_FAILED")
                    .title("Duty Run Failed (" + state.getConsecutiveFailures() + "/" + threshold + "): " + displayName)
                    .summary(cleanReason)
                    .requiresHumanAction(false)
                    .occurredAtEpochMs(ts.toEpochMilli())
                    .build());
        }
        return ledger.saveCircuitState(state);
    }

    public List<DutyUsageLedger.DutyBriefingItem> getNeedsYouBriefings() {
        return ledger.listBriefings(true);
    }

    public List<DutyUsageLedger.DutyBriefingItem> getAllBriefings() {
        return ledger.listBriefings(false);
    }

    public synchronized Map<String, Object> statusSnapshot(Instant now) {
        Instant ts = now == null ? Instant.now() : now;
        String dateKey = dateKeyFor(ts);
        DutyUsageLedger.DailyUsage globalToday = ledger.getGlobalUsage(dateKey);
        Map<String, DutyUsageLedger.DailyUsage> schedToday = ledger.getAllScheduleUsageForDay(dateKey);
        Map<String, DutyUsageLedger.ScheduleCircuitState> allCircuits = ledger.listCircuitStates();

        Set<String> allScheduleIds = new LinkedHashSet<String>();
        allScheduleIds.addAll(allCircuits.keySet());
        allScheduleIds.addAll(schedToday.keySet());

        List<Map<String, Object>> scheduleRows = new ArrayList<Map<String, Object>>();
        int openCircuitsCount = 0;
        for (String sid : allScheduleIds) {
            DutyUsageLedger.ScheduleCircuitState circuit = allCircuits.containsKey(sid)
                    ? allCircuits.get(sid)
                    : DutyUsageLedger.ScheduleCircuitState.builder().scheduleId(sid).build();
            if (circuit.getStatus() == DutyUsageLedger.ScheduleCircuitStatus.PAUSED_CIRCUIT_OPEN) {
                openCircuitsCount++;
            }
            DutyUsageLedger.DailyUsage u = schedToday.containsKey(sid)
                    ? schedToday.get(sid)
                    : DutyUsageLedger.DailyUsage.builder().dateKey(dateKey).build();
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("scheduleId", sid); row.put("scheduleName", firstNonBlank(circuit.getScheduleName(), sid));
            row.put("circuitStatus", circuit.getStatus().name()); row.put("consecutiveFailures", Integer.valueOf(circuit.getConsecutiveFailures()));
            row.put("maxConsecutiveFailures", Integer.valueOf(policy.effectiveMaxConsecutiveFailures(sid)));
            row.put("totalFailures", Long.valueOf(circuit.getTotalFailures())); row.put("totalSuccesses", Long.valueOf(circuit.getTotalSuccesses()));
            row.put("lastFailureReason", circuit.getLastFailureReason()); row.put("openedAtEpochMs", Long.valueOf(circuit.getOpenedAtEpochMs()));
            row.put("runsToday", Integer.valueOf(u.getRuns())); row.put("maxRunsPerDay", Integer.valueOf(policy.effectiveScheduleMaxRunsPerDay(sid)));
            row.put("tokensToday", Long.valueOf(u.getTokens())); row.put("maxTokensPerDay", Long.valueOf(policy.effectiveScheduleMaxTokensPerDay(sid)));
            row.put("costUsdToday", Double.valueOf(u.getCostUsd())); row.put("maxCostUsdPerDay", Double.valueOf(policy.effectiveScheduleMaxCostUsdPerDay(sid)));
            scheduleRows.add(row);
        }

        QuietHoursPolicy qh = policy.getQuietHours();
        boolean quietNow = qh != null && qh.isQuietAt(ts);
        List<DutyUsageLedger.DutyBriefingItem> needsYou = ledger.listBriefings(true);
        List<DutyUsageLedger.DutyBriefingItem> recent = ledger.listBriefings(false);

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE); out.put("globalPaused", Boolean.valueOf(policy.isGlobalPaused()));
        out.put("globalPauseReason", policy.getGlobalPauseReason()); out.put("globalPausedBy", policy.getGlobalPausedBy());
        out.put("globalPausedAtEpochMs", Long.valueOf(policy.getGlobalPausedAtEpochMs()));
        out.put("quietNow", Boolean.valueOf(quietNow)); out.put("todayDateKey", dateKey); out.put("openCircuitsCount", Integer.valueOf(openCircuitsCount));
        out.put("policy", policyToMap(policy)); out.put("globalUsageToday", usageToMap(globalToday)); out.put("schedules", scheduleRows);
        out.put("needsYouCount", Integer.valueOf(needsYou.size())); out.put("needsYouItems", briefingListToMaps(needsYou)); out.put("recentBriefings", briefingListToMaps(recent));
        return out;
    }

    private String dateKeyFor(Instant instant) {
        ZoneId zone = policy.resolveZoneId();
        return ZonedDateTime.ofInstant(instant, zone).toLocalDate().toString();
    }

    private static String checkBudgetViolation(String displayName,
                                               DutyUsageLedger.DailyUsage schedUsage,
                                               DutyUsageLedger.DailyUsage globalUsage,
                                               int maxSchedRuns,
                                               long maxSchedTokens,
                                               double maxSchedCost,
                                               int maxGlobalRuns,
                                               long maxGlobalTokens,
                                               double maxGlobalCost) {
        if (maxSchedRuns > 0 && schedUsage.getRuns() >= maxSchedRuns) {
            return "Schedule '" + displayName + "' reached daily run ceiling ("
                    + schedUsage.getRuns() + "/" + maxSchedRuns + ")";
        }
        if (maxSchedTokens > 0L && schedUsage.getTokens() >= maxSchedTokens) {
            return "Schedule '" + displayName + "' reached daily token ceiling ("
                    + schedUsage.getTokens() + "/" + maxSchedTokens + ")";
        }
        if (maxSchedCost > 0.0d && schedUsage.getCostUsd() + 1e-9d >= maxSchedCost) {
            return String.format(Locale.ROOT,
                    "Schedule '%s' reached daily cost ceiling ($%.4f/$%.4f)",
                    displayName, schedUsage.getCostUsd(), maxSchedCost);
        }
        if (maxGlobalRuns > 0 && globalUsage.getRuns() >= maxGlobalRuns) {
            return "Global duty daily run ceiling reached ("
                    + globalUsage.getRuns() + "/" + maxGlobalRuns + ")";
        }
        if (maxGlobalTokens > 0L && globalUsage.getTokens() >= maxGlobalTokens) {
            return "Global duty daily token ceiling reached ("
                    + globalUsage.getTokens() + "/" + maxGlobalTokens + ")";
        }
        if (maxGlobalCost > 0.0d && globalUsage.getCostUsd() + 1e-9d >= maxGlobalCost) {
            return String.format(Locale.ROOT,
                    "Global duty daily cost ceiling reached ($%.4f/$%.4f)",
                    globalUsage.getCostUsd(), maxGlobalCost);
        }
        return null;
    }

    private static String findActiveOverrideId(SchedulePermissionGuard guard, String scheduleId, long nowEpochMs) {
        if (guard == null || scheduleId == null || !guard.hasPendingOverride(scheduleId, nowEpochMs)) {
            return null;
        }
        for (ExecutionOverrideGrant grant : guard.listOverrides(scheduleId)) {
            if (grant != null && !grant.isConsumed() && !grant.isExpiredAt(nowEpochMs)) {
                return grant.getOverrideId();
            }
        }
        return null;
    }

    private static void validatePolicy(DutyGuardrailPolicy p) {
        if (p.getGlobalMaxRunsPerDay() < 0 || p.getGlobalMaxTokensPerDay() < 0L || p.getGlobalMaxCostUsdPerDay() < 0.0d
                || p.getDefaultScheduleMaxRunsPerDay() < 0 || p.getDefaultScheduleMaxTokensPerDay() < 0L || p.getDefaultScheduleMaxCostUsdPerDay() < 0.0d) {
            throw new IllegalArgumentException("Duty budget ceilings must be non-negative");
        }
        if (p.getMaxConsecutiveFailures() <= 0) { throw new IllegalArgumentException("maxConsecutiveFailures must be >= 1"); }
    }

    private static Map<String, Object> policyToMap(DutyGuardrailPolicy p) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("globalMaxRunsPerDay", Integer.valueOf(p.getGlobalMaxRunsPerDay())); m.put("globalMaxTokensPerDay", Long.valueOf(p.getGlobalMaxTokensPerDay()));
        m.put("globalMaxCostUsdPerDay", Double.valueOf(p.getGlobalMaxCostUsdPerDay())); m.put("defaultScheduleMaxRunsPerDay", Integer.valueOf(p.getDefaultScheduleMaxRunsPerDay()));
        m.put("defaultScheduleMaxTokensPerDay", Long.valueOf(p.getDefaultScheduleMaxTokensPerDay())); m.put("defaultScheduleMaxCostUsdPerDay", Double.valueOf(p.getDefaultScheduleMaxCostUsdPerDay()));
        m.put("maxConsecutiveFailures", Integer.valueOf(p.getMaxConsecutiveFailures())); m.put("zoneId", p.resolveZoneId().getId()); m.put("globalPaused", Boolean.valueOf(p.isGlobalPaused()));
        if (p.getQuietHours() != null) {
            Map<String, Object> qh = new LinkedHashMap<String, Object>();
            qh.put("enabled", Boolean.valueOf(p.getQuietHours().isEnabled())); qh.put("startHour", Integer.valueOf(p.getQuietHours().getStartHour()));
            qh.put("endHour", Integer.valueOf(p.getQuietHours().getEndHour())); qh.put("zoneId", p.getQuietHours().getZoneId()); qh.put("bypassForCritical", Boolean.valueOf(p.getQuietHours().isBypassForCritical()));
            m.put("quietHours", qh);
        }
        return m;
    }

    private static Map<String, Object> usageToMap(DutyUsageLedger.DailyUsage u) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("dateKey", u.getDateKey()); m.put("runs", Integer.valueOf(u.getRuns()));
        m.put("tokens", Long.valueOf(u.getTokens())); m.put("costUsd", Double.valueOf(u.getCostUsd())); m.put("lastRecordedAtEpochMs", Long.valueOf(u.getLastRecordedAtEpochMs()));
        return m;
    }

    private static List<Map<String, Object>> briefingListToMaps(List<DutyUsageLedger.DutyBriefingItem> items) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(items.size());
        for (DutyUsageLedger.DutyBriefingItem item : items) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("itemId", item.getItemId()); m.put("scheduleId", item.getScheduleId()); m.put("scheduleName", item.getScheduleName());
            m.put("severity", item.getSeverity() == null ? "INFO" : item.getSeverity().name()); m.put("code", item.getCode());
            m.put("title", item.getTitle()); m.put("summary", item.getSummary());
            m.put("requiresHumanAction", Boolean.valueOf(item.isRequiresHumanAction())); m.put("occurredAtEpochMs", Long.valueOf(item.getOccurredAtEpochMs()));
            m.put("metadata", item.getMetadata() == null ? new LinkedHashMap<String, Object>() : new LinkedHashMap<String, Object>(item.getMetadata()));
            out.add(m);
        }
        return out;
    }

    private static String defaultActor(String actor) { String clean = AmbientSupport.trimToNull(actor); return clean == null ? "owner" : clean; }
    private static String firstNonBlank(String a, String b) { String ca = AmbientSupport.trimToNull(a); return ca != null ? ca : AmbientSupport.trimToNull(b); }
}
