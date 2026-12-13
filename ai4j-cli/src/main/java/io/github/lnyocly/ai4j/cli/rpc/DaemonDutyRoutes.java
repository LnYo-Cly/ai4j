package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService;
import io.github.lnyocly.ai4j.ambient.duty.DutyGuardrailPolicy;
import io.github.lnyocly.ai4j.ambient.duty.DutyUsageLedger;
import io.github.lnyocly.ai4j.ambient.heartbeat.QuietHoursPolicy;
import io.github.lnyocly.ai4j.ambient.schedule.SchedulePermissionGuard;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ScheduleContext;
import io.github.lnyocly.ai4j.harness.ScheduleRecord;
import io.github.lnyocly.ai4j.harness.ScheduleRunRecord;
import io.github.lnyocly.ai4j.harness.ScheduleRunStatus;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Owner-only HTTP routes for 24/7 Duty Agent fail-closed guardrails ({@code /harness/duty/*}),
 * read-only embedded SQLite storage health ({@code /harness/storage/status}), and periodic
 * idle SQLite WAL checkpoint + incremental-vacuum coordination for {@link HarnessAmbientDaemon}.
 */
final class DaemonDutyRoutes {

    static final String PATH_DUTY_STATUS = "/harness/duty/status";
    static final String PATH_DUTY_PAUSE_ALL = "/harness/duty/pause-all";
    static final String PATH_DUTY_RESUME_ALL = "/harness/duty/resume-all";
    static final String PATH_DUTY_POLICY = "/harness/duty/policy";
    static final String PATH_DUTY_CIRCUIT_RESET = "/harness/duty/circuit/reset";
    static final String PATH_STORAGE_STATUS = "/harness/storage/status";

    static final long DEFAULT_IDLE_MAINTENANCE_INTERVAL_MS = 15L * 60L * 1000L;

    static final class Response {
        final int status;
        final String statusText;
        final Map<String, Object> payload;

        Response(int status, String statusText, Map<String, Object> payload) {
            this.status = status;
            this.statusText = statusText;
            this.payload = payload;
        }
    }

    private DaemonDutyRoutes() {
    }

    static boolean isDutyPath(String path) {
        return PATH_DUTY_STATUS.equals(path)
                || PATH_DUTY_PAUSE_ALL.equals(path)
                || PATH_DUTY_RESUME_ALL.equals(path)
                || PATH_DUTY_POLICY.equals(path)
                || PATH_DUTY_CIRCUIT_RESET.equals(path);
    }

    static boolean isDutyOrStoragePath(String path) {
        return isDutyPath(path) || PATH_STORAGE_STATUS.equals(path);
    }

    static DutyCircuitBreakerService createDutyService(Path workspacePath) {
        Path stateFile = workspacePath == null
                ? null
                : workspacePath.toAbsolutePath().normalize()
                .resolve(".ai4j").resolve("harness").resolve("duty-ledger.json");
        return new DutyCircuitBreakerService(DutyGuardrailPolicy.defaults(), stateFile);
    }

    static DutyCircuitBreakerService.DutyEvaluationResult evaluateScheduleBeforeRun(
            DutyCircuitBreakerService duty,
            ScheduleRecord sched,
            Instant now,
            Path workspacePath) {
        if (duty == null || sched == null) {
            return null;
        }
        SchedulePermissionGuard permGuard = workspacePath == null
                ? null : ScheduleAutomationAndChannelSupport.forWorkspace(workspacePath).getPermissionGuard();
        return duty.evaluateBeforeRun(sched.getScheduleId(), sched.getName(), now, permGuard);
    }

    static DutyCircuitBreakerService dutyServiceOf(TuiBridgeService service) {
        HarnessAmbientDaemon ambient = service == null ? null : service.getHarnessAmbientDaemon();
        return ambient == null ? null : ambient.getDutyCircuitBreaker();
    }

    static void bindDutyIfUnbound(HarnessHostLifecycleRoutes routes, TuiBridgeService ws) {
        if (routes == null || ws == null) {
            return;
        }
        if (routes.getGovernance().getDutyCircuitBreaker() == null) {
            routes.bindDutyCircuitBreaker(dutyServiceOf(ws));
        }
    }

    static boolean isHostLifecycleOrSchedulePath(String path) {
        return path != null && (path.startsWith("/harness/host/")
                || "/harness/schedules".equals(path)
                || path.startsWith("/harness/schedules/"));
    }

    static HarnessHostLifecycleRoutes.Response handleHostLifecycleHttp(
            HarnessHostLifecycleRoutes routes,
            DaemonAuthContext authCtx,
            String method,
            String path,
            Map<String, String> query,
            ObjectNode body,
            TuiBridgeService service,
            LongSupplier authClock) {
        DaemonDelegationRoutes.enforceRouteAuthorization(
                authCtx,
                method,
                path,
                body,
                authCtx != null && authCtx.isAgentOrWorker() && service != null ? service.getHarnessControlPlane() : null,
                authClock);
        return routes.handleHttp(method, path, query, body, dutyServiceOf(service));
    }

    @FunctionalInterface
    interface ScheduleExecutionCallback {
        ScheduleRunRecord execute(String scheduleId, String tickKey, boolean manual, Instant effectiveNow, boolean[] executed);
    }

    static ScheduleRecord findScheduleById(HarnessControlPlaneService controlPlane, String scheduleId) {
        if (controlPlane == null || scheduleId == null) {
            return null;
        }
        for (ScheduleRecord s : controlPlane.listSchedulesInScope()) {
            if (s != null && scheduleId.equals(s.getScheduleId())) {
                return s;
            }
        }
        return null;
    }

    static Map<String, Object> triggerManualScheduleWithDuty(
            DutyCircuitBreakerService duty,
            HarnessControlPlaneService controlPlane,
            Path workspacePath,
            ObjectNode params,
            Instant now,
            ScheduleExecutionCallback executor,
            Runnable onChanged) {
        String scheduleId = params == null ? null : trimToNull(CliJson.getString(params, "scheduleId"));
        if (scheduleId == null) {
            throw new IllegalArgumentException("scheduleId is required.");
        }
        if (executor == null) {
            throw new IllegalArgumentException("Schedule executor is required.");
        }
        Instant effectiveNow = now == null ? Instant.now() : now;
        String tickKey = params == null ? null : trimToNull(CliJson.getString(params, "tickKey"));
        if (tickKey == null) {
            tickKey = "manual-" + effectiveNow.toEpochMilli() + "-" + UUID.randomUUID().toString().substring(0, 6);
        }
        ScheduleRecord sched = findScheduleById(controlPlane, scheduleId);
        String scheduleName = sched != null && trimToNull(sched.getName()) != null ? sched.getName().trim() : scheduleId;
        if (duty != null) {
            SchedulePermissionGuard permGuard = workspacePath == null
                    ? null : ScheduleAutomationAndChannelSupport.forWorkspace(workspacePath).getPermissionGuard();
            duty.assertAllowedOrThrow(scheduleId, scheduleName, effectiveNow, permGuard);
        }
        boolean[] executed = new boolean[]{false};
        ScheduleRunRecord run;
        try {
            run = executor.execute(scheduleId, tickKey, true, effectiveNow, executed);
        } catch (RuntimeException ex) {
            if (executed[0]) {
                recordScheduleOutcome(duty, scheduleId, scheduleName, null, ex, effectiveNow);
            }
            throw ex;
        }
        if (executed[0]) {
            recordScheduleOutcome(duty, scheduleId, scheduleName, run, null, effectiveNow);
        }
        if (onChanged != null) {
            onChanged.run();
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("run", run);
        return out;
    }

    static boolean runDueScheduleWithDuty(
            DutyCircuitBreakerService duty,
            ScheduleRecord sched,
            String tickKey,
            Instant effectiveNow,
            Path workspacePath,
            ScheduleExecutionCallback executor,
            List<String> notes) {
        if (sched == null || executor == null) {
            return false;
        }
        DutyCircuitBreakerService.DutyEvaluationResult dutyEval =
                evaluateScheduleBeforeRun(duty, sched, effectiveNow, workspacePath);
        if (dutyEval != null && !dutyEval.isAllowed()) {
            if (notes != null) {
                notes.add("Schedule " + sched.getName() + " blocked (" + dutyEval.getCode() + "): " + dutyEval.getReason());
            }
            return false;
        }
        boolean[] executed = new boolean[]{false};
        try {
            ScheduleRunRecord run = executor.execute(sched.getScheduleId(), tickKey, false, effectiveNow, executed);
            if (executed[0]) {
                recordScheduleOutcome(duty, sched, run, null, effectiveNow);
            }
            if (run != null) {
                if (notes != null) {
                    notes.add("Schedule " + sched.getName() + ": " + run.getStatus());
                }
                return true;
            }
            return false;
        } catch (RuntimeException ex) {
            if (executed[0]) {
                recordScheduleOutcome(duty, sched, null, ex, effectiveNow);
            }
            if (notes != null) {
                notes.add("Schedule " + sched.getName() + " skipped/failed: " + ex.getMessage());
            }
            return false;
        }
    }

    static void recordScheduleOutcome(DutyCircuitBreakerService duty,
                                      ScheduleRecord sched,
                                      ScheduleRunRecord run,
                                      Throwable error,
                                      Instant now) {
        if (duty == null || sched == null) {
            return;
        }
        recordScheduleOutcome(duty, sched.getScheduleId(), sched.getName(), run, error, now);
    }

    static void recordScheduleOutcome(DutyCircuitBreakerService duty,
                                      String scheduleId,
                                      String scheduleName,
                                      ScheduleRunRecord run,
                                      Throwable error,
                                      Instant now) {
        String sid = trimToNull(scheduleId);
        if (duty == null || sid == null) {
            return;
        }
        String sname = trimToNull(scheduleName) != null ? scheduleName.trim() : sid;
        Instant effectiveNow = now == null ? Instant.now() : now;
        long tokensUsed = run == null ? 0L : Math.max(0L, run.getTokensUsed());
        double costUsd = run == null || Double.isNaN(run.getCostUsd()) || Double.isInfinite(run.getCostUsd())
                ? 0.0d : Math.max(0.0d, run.getCostUsd());
        if (error != null) {
            String msg = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            duty.recordRunFailure(sid, sname, msg, tokensUsed, costUsd, effectiveNow);
            return;
        }
        if (run != null && run.getStatus() == ScheduleRunStatus.FAILED) {
            duty.recordRunFailure(sid, sname, run.getError(), tokensUsed, costUsd, effectiveNow);
            return;
        }
        duty.recordRunSuccess(sid, sname, tokensUsed, costUsd, effectiveNow);
    }

    static void recordDispatchedWorkerUsage(ScheduleContext context, Map<String, Object> dispatched) {
        if (context == null || dispatched == null || dispatched.isEmpty()) {
            return;
        }
        long tokens = extractPositiveLong(dispatched, "tokensUsed", "totalTokens", "tokens");
        double cost = extractPositiveDouble(dispatched, "costUsd", "estimatedCostUsd", "totalCost");
        if (tokens == 0L || cost == 0.0d) {
            for (String nestedKey : new String[]{"usage", "result", "execution"}) {
                Object nested = dispatched.get(nestedKey);
                if (nested instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> m = (Map<String, Object>) nested;
                    if (tokens == 0L) {
                        tokens = extractPositiveLong(m, "tokensUsed", "totalTokens", "tokens");
                    }
                    if (cost == 0.0d) {
                        cost = extractPositiveDouble(m, "costUsd", "estimatedCostUsd", "totalCost");
                    }
                }
            }
        }
        if (tokens > 0L || cost > 0.0d) {
            context.recordUsage(tokens, cost);
        }
    }

    private static long extractPositiveLong(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            Object raw = map.get(key);
            if (raw instanceof Number) {
                long v = ((Number) raw).longValue();
                if (v > 0L) return v;
            }
        }
        return 0L;
    }

    private static double extractPositiveDouble(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            Object raw = map.get(key);
            if (raw instanceof Number) {
                double v = ((Number) raw).doubleValue();
                if (v > 0.0d && !Double.isNaN(v) && !Double.isInfinite(v)) return v;
            }
        }
        return 0.0d;
    }

    static Map<String, Object> maybeRunIdleStorageMaintenance(HarnessControlPlaneService controlPlane,
                                                              AtomicLong lastMaintenanceAtMs,
                                                              long minIntervalMs,
                                                              boolean force,
                                                              Instant now,
                                                              List<String> notes) {
        if (controlPlane == null) {
            return null;
        }
        long ts = now == null ? System.currentTimeMillis() : now.toEpochMilli();
        long prev = lastMaintenanceAtMs == null ? 0L : lastMaintenanceAtMs.get();
        long interval = minIntervalMs <= 0L ? DEFAULT_IDLE_MAINTENANCE_INTERVAL_MS : minIntervalMs;
        if (!force && prev > 0L && (ts - prev) < interval) {
            return null;
        }
        Map<String, Object> result = controlPlane.runStorageMaintenance();
        if (lastMaintenanceAtMs != null && Boolean.TRUE.equals(result.get("performed"))) {
            lastMaintenanceAtMs.set(ts);
        }
        if (notes != null && Boolean.TRUE.equals(result.get("performed"))) {
            notes.add("SQLite idle checkpointAndVacuum completed");
        }
        return result;
    }

    static Response tryHandleHttp(String method,
                                  String path,
                                  ObjectNode body,
                                  DaemonAuthContext authCtx,
                                  TuiBridgeService service,
                                  LongSupplier clockEpochMs) {
        if (!isDutyOrStoragePath(path)) {
            return null;
        }
        return handleHttp(method, path, body, authCtx, service, clockEpochMs);
    }

    static Response handleHttp(String method,
                               String path,
                               ObjectNode body,
                               DaemonAuthContext authCtx,
                               TuiBridgeService service,
                               LongSupplier clockEpochMs) {
        if (authCtx == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED, "Authentication required");
        }
        String m = method == null ? "" : method.trim().toUpperCase(Locale.ROOT);
        if (PATH_STORAGE_STATUS.equals(path)) {
            if (!"GET".equals(m)) {
                return methodNotAllowed(m, path);
            }
            HarnessControlPlaneService cp = service == null ? null : service.getHarnessControlPlane();
            if (cp == null) {
                return error(503, "Service Unavailable", "CONTROL_PLANE_UNAVAILABLE", "Control plane unavailable");
            }
            return new Response(200, "OK", cp.storageStatus());
        }

        // Strict defense-in-depth OWNER_ONLY gate for all /harness/duty/* routes
        if (!authCtx.isOwner()) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED,
                    "Forbidden: duty control route '" + path + "' requires local owner credential (authenticated as "
                            + authCtx.getActor().resolveKind().wireValue() + ":" + authCtx.getActor().getId() + ")"
            );
        }

        HarnessAmbientDaemon ambient = service == null ? null : service.getHarnessAmbientDaemon();
        DutyCircuitBreakerService duty = ambient == null ? null : ambient.getDutyCircuitBreaker();
        if (duty == null) {
            return error(503, "Service Unavailable", "DUTY_SERVICE_UNAVAILABLE", "Duty circuit breaker service unavailable");
        }

        long nowMs = clockEpochMs == null ? System.currentTimeMillis() : clockEpochMs.getAsLong();
        Instant now = Instant.ofEpochMilli(nowMs);
        String ownerActor = authCtx.getActor().resolveKind().wireValue() + ":" + authCtx.getActor().getId();

        if (PATH_DUTY_STATUS.equals(path)) {
            if (!"GET".equals(m)) {
                return methodNotAllowed(m, path);
            }
            return new Response(200, "OK", duty.statusSnapshot(now));
        }

        if (PATH_DUTY_PAUSE_ALL.equals(path)) {
            if (!"POST".equals(m)) {
                return methodNotAllowed(m, path);
            }
            String reason = optStr(body, "reason");
            duty.pauseAll(ownerActor, reason, now);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("globalPaused", Boolean.TRUE);
            out.put("status", duty.statusSnapshot(now));
            return new Response(200, "OK", out);
        }

        if (PATH_DUTY_RESUME_ALL.equals(path)) {
            if (!"POST".equals(m)) {
                return methodNotAllowed(m, path);
            }
            String reason = optStr(body, "reason");
            duty.resumeAll(ownerActor, reason, now);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("globalPaused", Boolean.FALSE);
            out.put("status", duty.statusSnapshot(now));
            return new Response(200, "OK", out);
        }

        if (PATH_DUTY_POLICY.equals(path)) {
            if (!"POST".equals(m)) {
                return methodNotAllowed(m, path);
            }
            if (body == null) {
                return error(400, "Bad Request", "INVALID_DUTY_POLICY", "JSON policy payload is required");
            }
            DutyGuardrailPolicy merged = mergePolicyUpdate(duty.getPolicy(), body);
            duty.updatePolicy(merged, ownerActor, now);
            Map<String, Object> snap = duty.statusSnapshot(now);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("policy", snap.get("policy"));
            out.put("status", snap);
            return new Response(200, "OK", out);
        }

        if (PATH_DUTY_CIRCUIT_RESET.equals(path)) {
            if (!"POST".equals(m)) {
                return methodNotAllowed(m, path);
            }
            String scheduleId = optStr(body, "scheduleId");
            if (scheduleId == null) {
                return error(400, "Bad Request", "MISSING_SCHEDULE_ID", "scheduleId is required");
            }
            String reason = optStr(body, "reason");
            DutyUsageLedger.ScheduleCircuitState reset = duty.resetCircuit(scheduleId, ownerActor, reason, now);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("scheduleId", reset.getScheduleId());
            out.put("circuitStatus", reset.getStatus().name());
            out.put("consecutiveFailures", Integer.valueOf(reset.getConsecutiveFailures()));
            out.put("status", duty.statusSnapshot(now));
            return new Response(200, "OK", out);
        }

        return error(404, "Not Found", "ROUTE_NOT_FOUND", "Unknown duty route: " + m + " " + path);
    }

    private static DutyGuardrailPolicy mergePolicyUpdate(DutyGuardrailPolicy current, ObjectNode body) {
        DutyGuardrailPolicy next = current == null ? DutyGuardrailPolicy.defaults() : current.copy();
        if (body.has("globalMaxRunsPerDay") && body.get("globalMaxRunsPerDay").isNumber()) {
            next.setGlobalMaxRunsPerDay(body.get("globalMaxRunsPerDay").asInt());
        }
        if (body.has("globalMaxTokensPerDay") && body.get("globalMaxTokensPerDay").isNumber()) {
            next.setGlobalMaxTokensPerDay(body.get("globalMaxTokensPerDay").asLong());
        }
        if (body.has("globalMaxCostUsdPerDay") && body.get("globalMaxCostUsdPerDay").isNumber()) {
            next.setGlobalMaxCostUsdPerDay(body.get("globalMaxCostUsdPerDay").asDouble());
        }
        if (body.has("defaultScheduleMaxRunsPerDay") && body.get("defaultScheduleMaxRunsPerDay").isNumber()) {
            next.setDefaultScheduleMaxRunsPerDay(body.get("defaultScheduleMaxRunsPerDay").asInt());
        }
        if (body.has("defaultScheduleMaxTokensPerDay") && body.get("defaultScheduleMaxTokensPerDay").isNumber()) {
            next.setDefaultScheduleMaxTokensPerDay(body.get("defaultScheduleMaxTokensPerDay").asLong());
        }
        if (body.has("defaultScheduleMaxCostUsdPerDay") && body.get("defaultScheduleMaxCostUsdPerDay").isNumber()) {
            next.setDefaultScheduleMaxCostUsdPerDay(body.get("defaultScheduleMaxCostUsdPerDay").asDouble());
        }
        if (body.has("maxConsecutiveFailures") && body.get("maxConsecutiveFailures").isNumber()) {
            next.setMaxConsecutiveFailures(body.get("maxConsecutiveFailures").asInt());
        }
        String zone = optStr(body, "zoneId");
        if (zone != null) {
            ZoneId.of(zone);
            next.setZoneId(zone);
        }
        JsonNode qhNode = body.get("quietHours");
        if (qhNode != null && qhNode.isObject()) {
            QuietHoursPolicy baseQh = next.getQuietHours() == null
                    ? QuietHoursPolicy.disabled()
                    : next.getQuietHours().toBuilder().build();
            if (qhNode.has("enabled") && !qhNode.get("enabled").isNull()) {
                baseQh.setEnabled(qhNode.get("enabled").asBoolean());
            }
            if (qhNode.has("startHour") && qhNode.get("startHour").isNumber()) {
                baseQh.setStartHour(qhNode.get("startHour").asInt());
            }
            if (qhNode.has("endHour") && qhNode.get("endHour").isNumber()) {
                baseQh.setEndHour(qhNode.get("endHour").asInt());
            }
            String qZone = qhNode.has("zoneId") && !qhNode.get("zoneId").isNull()
                    ? trimToNull(qhNode.get("zoneId").asText()) : null;
            if (qZone != null) {
                ZoneId.of(qZone);
                baseQh.setZoneId(qZone);
            }
            if (qhNode.has("bypassForCritical") && !qhNode.get("bypassForCritical").isNull()) {
                baseQh.setBypassForCritical(qhNode.get("bypassForCritical").asBoolean());
            }
            next.setQuietHours(baseQh);
        }
        JsonNode overridesNode = body.get("scheduleOverrides");
        if (overridesNode != null && overridesNode.isObject()) {
            Map<String, DutyGuardrailPolicy.ScheduleBudgetLimit> overrides = next.getScheduleOverrides();
            if (overrides == null) {
                overrides = new LinkedHashMap<String, DutyGuardrailPolicy.ScheduleBudgetLimit>();
                next.setScheduleOverrides(overrides);
            }
            Iterator<Map.Entry<String, JsonNode>> it = overridesNode.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> entry = it.next();
                String sid = trimToNull(entry.getKey());
                JsonNode ov = entry.getValue();
                if (sid == null) continue;
                if (ov == null || ov.isNull()) {
                    overrides.remove(sid);
                    continue;
                }
                if (ov.isObject()) {
                    DutyGuardrailPolicy.ScheduleBudgetLimit limit = DutyGuardrailPolicy.ScheduleBudgetLimit.builder()
                            .maxRunsPerDay(ov.has("maxRunsPerDay") && ov.get("maxRunsPerDay").isNumber()
                                    ? Integer.valueOf(ov.get("maxRunsPerDay").asInt()) : null)
                            .maxTokensPerDay(ov.has("maxTokensPerDay") && ov.get("maxTokensPerDay").isNumber()
                                    ? Long.valueOf(ov.get("maxTokensPerDay").asLong()) : null)
                            .maxCostUsdPerDay(ov.has("maxCostUsdPerDay") && ov.get("maxCostUsdPerDay").isNumber()
                                    ? Double.valueOf(ov.get("maxCostUsdPerDay").asDouble()) : null)
                            .maxConsecutiveFailures(ov.has("maxConsecutiveFailures") && ov.get("maxConsecutiveFailures").isNumber()
                                    ? Integer.valueOf(ov.get("maxConsecutiveFailures").asInt()) : null)
                            .build();
                    overrides.put(sid, limit);
                }
            }
        }
        return next;
    }

    private static Response methodNotAllowed(String method, String path) {
        return error(405, "Method Not Allowed", "METHOD_NOT_ALLOWED",
                "Method " + method + " not allowed for " + path);
    }

    private static Response error(int status, String statusText, String code, String message) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.FALSE);
        out.put("errorCode", code);
        out.put("error", message == null ? statusText : message);
        return new Response(status, statusText, out);
    }

    private static String optStr(ObjectNode body, String key) {
        if (body == null || !body.has(key) || body.get(key).isNull()) {
            return null;
        }
        return trimToNull(CliJson.getString(body, key));
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
