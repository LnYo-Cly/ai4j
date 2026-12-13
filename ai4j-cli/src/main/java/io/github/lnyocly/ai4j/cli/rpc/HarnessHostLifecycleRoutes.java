package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Authorized HTTP route handler for {@code /harness/host/**} and {@code /harness/schedules/**} (W15 / T25, T26).
 */
final class HarnessHostLifecycleRoutes {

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

    private final ScheduleHostGovernanceService governance;

    HarnessHostLifecycleRoutes(ScheduleHostGovernanceService governance) {
        if (governance == null) {
            throw new IllegalArgumentException("ScheduleHostGovernanceService is required");
        }
        this.governance = governance;
    }

    static HarnessHostLifecycleRoutes createDefault(Path daemonInfoFile, Path ai4jHome) {
        Path stateDir = (daemonInfoFile != null && daemonInfoFile.getParent() != null)
                ? daemonInfoFile.getParent()
                : ai4jHome;
        return new HarnessHostLifecycleRoutes(new ScheduleHostGovernanceService(stateDir));
    }

    ScheduleHostGovernanceService getGovernance() {
        return governance;
    }

    void bindDutyCircuitBreaker(io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService duty) {
        governance.setDutyCircuitBreaker(duty);
    }

    Response handleHttp(String method, String path, Map<String, String> query, ObjectNode body) {
        return handleHttp(method, path, query, body, null);
    }

    Response handleHttp(String method, String path, Map<String, String> query, ObjectNode body,
                        io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService dutyCircuitBreaker) {
        String m = method == null ? "" : method.trim().toUpperCase(Locale.ROOT);
        Map<String, String> q = query == null ? Collections.<String, String>emptyMap() : query;
        long nowMs = resolveNowMs(q, body);
        try {
            if ("/harness/host/health".equals(path)) {
                if (!"GET".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return new Response(200, "OK", governance.getHostHealthOverview(nowMs));
            }
            if ("/harness/host/quit-impact".equals(path)) {
                if (!"GET".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return new Response(200, "OK", governance.getQuitImpactSummary(nowMs));
            }
            if ("/harness/host/register".equals(path)) {
                if (!"POST".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return handleRegisterHost(body, nowMs);
            }
            if ("/harness/host/heartbeat".equals(path)) {
                if (!"POST".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                String hostId = optStr(body, "hostId");
                ScheduleHostGovernanceService.HostRecord rec = governance.recordHeartbeat(hostId, nowMs);
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("ok", Boolean.TRUE);
                out.put("host", rec.toView(nowMs));
                return new Response(200, "OK", out);
            }
            if ("/harness/host/offline".equals(path)) {
                if (!"POST".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                String hostId = optStr(body, "hostId");
                ScheduleHostGovernanceService.HostRecord rec = governance.markHostOffline(hostId);
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("ok", Boolean.TRUE);
                out.put("host", rec.toView(nowMs));
                return new Response(200, "OK", out);
            }
            if ("/harness/schedules".equals(path)) {
                if ("GET".equals(m)) {
                    Map<String, Object> out = new LinkedHashMap<String, Object>();
                    out.put("ok", Boolean.TRUE);
                    out.put("schedules", governance.listSchedules(nowMs));
                    return new Response(200, "OK", out);
                }
                if ("POST".equals(m)) {
                    return handleUpsertSchedule(body, nowMs);
                }
                return methodNotAllowed(m, path);
            }
            if (path.startsWith("/harness/schedules/")) {
                return handleScheduleSubRoute(m, path.substring("/harness/schedules/".length()), body, nowMs, dutyCircuitBreaker);
            }
            return error(404, "Not Found", "ROUTE_NOT_FOUND", "Unknown host lifecycle route: " + m + " " + path);
        } catch (ScheduleHostGovernanceService.HostAuthorizationException ex) {
            return error(403, "Forbidden", ex.getCode(), ex.getMessage());
        } catch (io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService.DutyBlockedException ex) {
            return error(409, "Conflict", ex.getErrorCode(), ex.getMessage());
        } catch (ScheduleHostGovernanceService.HostConflictException ex) {
            return error(409, "Conflict", ex.getCode(), ex.getMessage());
        } catch (IllegalArgumentException ex) {
            String msg = ex.getMessage() == null ? "Invalid request" : ex.getMessage();
            int status = msg.startsWith("Schedule not found:") || msg.startsWith("Host not found:") ? 404 : 400;
            String text = status == 404 ? "Not Found" : "Bad Request";
            return error(status, text, status == 404 ? "NOT_FOUND" : "INVALID_REQUEST", msg);
        } catch (Exception ex) {
            return error(500, "Internal Server Error", "HOST_LIFECYCLE_ERROR",
                    ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
        }
    }

    private Response handleScheduleSubRoute(String method, String remainder, ObjectNode body, long nowMs,
                                            io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService dutyCircuitBreaker) {
        int slash = remainder.indexOf('/');
        if (slash <= 0 || slash == remainder.length() - 1) {
            return error(404, "Not Found", "ROUTE_NOT_FOUND", "Invalid schedule route: /harness/schedules/" + remainder);
        }
        String scheduleId = remainder.substring(0, slash);
        String action = remainder.substring(slash + 1);

        if ("runs".equals(action)) {
            if (!"GET".equals(method)) {
                return methodNotAllowed(method, "/harness/schedules/" + remainder);
            }
            return new Response(200, "OK", governance.getScheduleRuns(scheduleId, nowMs));
        }
        if ("reconcile".equals(action)) {
            if (!"POST".equals(method)) {
                return methodNotAllowed(method, "/harness/schedules/" + remainder);
            }
            return new Response(200, "OK", governance.reconcileDowntimeRecovery(scheduleId, nowMs, dutyCircuitBreaker));
        }
        if ("migrate".equals(action)) {
            if (!"POST".equals(method)) {
                return methodNotAllowed(method, "/harness/schedules/" + remainder);
            }
            String targetHostId = optStr(body, "targetHostId");
            return new Response(200, "OK", governance.migrateScheduleHost(scheduleId, targetHostId, nowMs));
        }
        if ("pause".equals(action)) {
            if (!"POST".equals(method)) {
                return methodNotAllowed(method, "/harness/schedules/" + remainder);
            }
            return new Response(200, "OK", governance.pauseSchedule(scheduleId, nowMs));
        }
        if ("resume".equals(action)) {
            if (!"POST".equals(method)) {
                return methodNotAllowed(method, "/harness/schedules/" + remainder);
            }
            return new Response(200, "OK", governance.resumeSchedule(scheduleId, nowMs));
        }
        if ("stop-run".equals(action)) {
            if (!"POST".equals(method)) {
                return methodNotAllowed(method, "/harness/schedules/" + remainder);
            }
            return new Response(200, "OK", governance.stopActiveRun(scheduleId, nowMs));
        }
        if ("delete-impact".equals(action)) {
            if (!"GET".equals(method) && !"POST".equals(method)) {
                return methodNotAllowed(method, "/harness/schedules/" + remainder);
            }
            return new Response(200, "OK", governance.getDeleteImpact(scheduleId, nowMs));
        }
        return error(404, "Not Found", "ROUTE_NOT_FOUND", "Unknown schedule action: " + action);
    }

    private Response handleRegisterHost(ObjectNode body, long nowMs) {
        if (body == null) {
            return error(400, "Bad Request", "INVALID_REQUEST", "Request body is required");
        }
        String hostId = optStr(body, "hostId");
        String displayName = optStr(body, "displayName");
        String hostKind = optStr(body, "hostKind");
        boolean authorized = body.path("authorized").asBoolean(true);
        long heartbeatAt = body.path("lastHeartbeatAt").asLong(nowMs);
        long unknownAfterMs = body.path("unknownAfterMs").asLong(ScheduleHostGovernanceService.DEFAULT_UNKNOWN_AFTER_MS);
        long offlineAfterMs = body.path("offlineAfterMs").asLong(ScheduleHostGovernanceService.DEFAULT_OFFLINE_AFTER_MS);
        ScheduleHostGovernanceService.HostRecord rec = governance.registerHost(
                hostId, displayName, hostKind, authorized, heartbeatAt, unknownAfterMs, offlineAfterMs);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("host", rec.toView(nowMs));
        return new Response(200, "OK", out);
    }

    private Response handleUpsertSchedule(ObjectNode body, long nowMs) {
        if (body == null) {
            return error(400, "Bad Request", "INVALID_REQUEST", "Request body is required");
        }
        String scheduleId = optStr(body, "scheduleId");
        String name = optStr(body, "name");
        long intervalMs = body.path("intervalMs").asLong(60_000L);
        String cronExpr = optStr(body, "cronExpr");
        String assignedHostId = optStr(body, "assignedHostId");
        ScheduleHostGovernanceService.MissedRunPolicy policy =
                ScheduleHostGovernanceService.parseMissedRunPolicy(optStr(body, "missedRunPolicy"));
        boolean writeCapable = body.path("writeCapable").asBoolean(false);
        long lastScheduledTickAt = body.path("lastScheduledTickAt").asLong(0L);
        ScheduleHostGovernanceService.ScheduleRecord rec = governance.upsertSchedule(
                scheduleId, name, intervalMs, cronExpr, assignedHostId, policy, writeCapable, lastScheduledTickAt);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("scheduleId", rec.scheduleId);
        out.put("schedules", governance.listSchedules(nowMs));
        return new Response(200, "OK", out);
    }

    private static long resolveNowMs(Map<String, String> query, ObjectNode body) {
        if (body != null && body.has("nowMs") && body.get("nowMs").isNumber()) {
            long v = body.get("nowMs").asLong(0L);
            if (v > 0L) {
                return v;
            }
        }
        String qNow = query.get("nowMs");
        if (qNow != null && !qNow.trim().isEmpty()) {
            try {
                long v = Long.parseLong(qNow.trim());
                if (v > 0L) {
                    return v;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return System.currentTimeMillis();
    }

    private static Response methodNotAllowed(String method, String path) {
        return error(405, "Method Not Allowed", "METHOD_NOT_ALLOWED",
                "Method " + method + " not allowed for " + path);
    }

    private static Response error(int status, String statusText, String code, String message) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.FALSE);
        out.put("code", code);
        out.put("errorCode", code);
        out.put("error", message == null ? statusText : message);
        out.put("message", message == null ? statusText : message);
        return new Response(status, statusText, out);
    }

    private static String optStr(ObjectNode node, String key) {
        if (node == null || !node.has(key) || node.get(key).isNull()) {
            return null;
        }
        String s = CliJson.getString(node, key);
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
