package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Persistent governance engine for schedule host lifecycle, heartbeat health,
 * missed-run downtime recovery, and atomic lease-fenced host migration (W15 / T25, T26).
 *
 * <p>Strictly separates {@code scheduleEnabledStatus}, {@code hostHealthStatus}, and {@code lastRunStatus}.
 */
public final class ScheduleHostGovernanceService {

    public static final long DEFAULT_UNKNOWN_AFTER_MS = 30_000L;
    public static final long DEFAULT_OFFLINE_AFTER_MS = 90_000L;
    private static final int MAX_RECOVERY_TICKS_PER_PASS = 64;

    public enum ScheduleEnabledStatus { ENABLED, PAUSED }
    public enum HostHealthStatus { ONLINE, UNKNOWN, OFFLINE, UNASSIGNED_HOST }
    public enum MissedRunPolicy { SKIP, CATCH_UP_ONCE, MARK_MISSED }
    public enum LastRunStatus {
        NEVER_RUN, RUNNING, SUCCEEDED, FAILED, STOPPED, MISSED, CATCH_UP_ONCE, MISSED_WRITE_SKIPPED
    }

    public static final class HostAuthorizationException extends RuntimeException {
        private final String code;
        public HostAuthorizationException(String code, String message) { super(message); this.code = code; }
        public String getCode() { return code; }
    }

    public static final class HostConflictException extends RuntimeException {
        private final String code;
        public HostConflictException(String code, String message) { super(message); this.code = code; }
        public String getCode() { return code; }
    }

    public static final class HostRecord {
        public String hostId, displayName, hostKind, locationLabel;
        public boolean authorized, manuallyOffline;
        public long lastHeartbeatAt, unknownAfterMs, offlineAfterMs;

        Map<String, Object> toPersistedMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("hostId", hostId);
            m.put("displayName", displayName);
            m.put("hostKind", hostKind);
            m.put("locationLabel", locationLabel);
            m.put("authorized", Boolean.valueOf(authorized));
            m.put("lastHeartbeatAt", Long.valueOf(lastHeartbeatAt));
            m.put("unknownAfterMs", Long.valueOf(unknownAfterMs));
            m.put("offlineAfterMs", Long.valueOf(offlineAfterMs));
            m.put("manuallyOffline", Boolean.valueOf(manuallyOffline));
            return m;
        }

        Map<String, Object> toView(long nowMs) {
            HostHealthStatus health = evaluateHostHealth(this, nowMs);
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("hostId", hostId);
            m.put("displayName", displayName);
            m.put("hostKind", hostKind);
            m.put("locationLabel", resolveLocationLabel(this, health));
            m.put("authorized", Boolean.valueOf(authorized));
            m.put("hostHealthStatus", health.name());
            m.put("lastHeartbeatAt", Long.valueOf(lastHeartbeatAt));
            m.put("unknownAfterMs", Long.valueOf(unknownAfterMs));
            m.put("offlineAfterMs", Long.valueOf(offlineAfterMs));
            m.put("manuallyOffline", Boolean.valueOf(manuallyOffline));
            return m;
        }
    }

    public static final class ScheduleRecord {
        public String scheduleId, name, cronExpr, assignedHostId, activeRunId, activeRunHostId;
        public ScheduleEnabledStatus scheduleEnabledStatus;
        public MissedRunPolicy missedRunPolicy;
        public LastRunStatus lastRunStatus;
        public boolean writeCapable;
        public long intervalMs, hostLeaseEpoch, lastScheduledTickAt, activeRunLeaseEpoch, createdAt, updatedAt;
    }

    public static final class ScheduleRunRecord {
        public String runId, scheduleId, triggerKey, hostId, summary;
        public LastRunStatus status;
        public boolean requiresHumanReview;
        public long hostLeaseEpoch, scheduledAt, startedAt, finishedAt;

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("runId", runId);
            m.put("scheduleId", scheduleId);
            m.put("triggerKey", triggerKey);
            m.put("hostId", hostId);
            m.put("hostLeaseEpoch", Long.valueOf(hostLeaseEpoch));
            m.put("status", status.name());
            m.put("scheduledAt", Long.valueOf(scheduledAt));
            m.put("startedAt", Long.valueOf(startedAt));
            m.put("finishedAt", Long.valueOf(finishedAt));
            m.put("requiresHumanReview", Boolean.valueOf(requiresHumanReview));
            m.put("summary", summary);
            return m;
        }
    }

    private final Path stateFile;
    private final Object lock = new Object();
    private final Map<String, HostRecord> hosts = new LinkedHashMap<String, HostRecord>();
    private final Map<String, ScheduleRecord> schedules = new LinkedHashMap<String, ScheduleRecord>();
    private final Map<String, List<ScheduleRunRecord>> runsBySchedule = new LinkedHashMap<String, List<ScheduleRunRecord>>();
    private final Map<String, Set<String>> seenTriggerKeys = new LinkedHashMap<String, Set<String>>();
    private final Map<String, Set<String>> fencedLeases = new LinkedHashMap<String, Set<String>>();
    private volatile io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService dutyCircuitBreaker;
    public void setDutyCircuitBreaker(io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService d) { this.dutyCircuitBreaker = d; }
    public io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService getDutyCircuitBreaker() { return dutyCircuitBreaker; }

    public ScheduleHostGovernanceService(Path stateDir) {
        this.stateFile = stateDir == null
                ? null
                : stateDir.toAbsolutePath().normalize().resolve("schedule-host-governance.json");
        loadPersistedState();
    }

    public HostRecord registerHost(String hostId, String displayName, String hostKind, boolean authorized,
                                   long heartbeatAtMs, long unknownAfterMs, long offlineAfterMs) {
        String id = requireNonBlank(hostId, "hostId is required");
        long now = heartbeatAtMs > 0L ? heartbeatAtMs : System.currentTimeMillis();
        synchronized (lock) {
            HostRecord rec = hosts.get(id);
            if (rec == null) { rec = new HostRecord(); rec.hostId = id; hosts.put(id, rec); }
            rec.displayName = firstNonBlank(displayName, id);
            rec.hostKind = normalizeHostKind(hostKind);
            rec.locationLabel = defaultLocationLabel(rec.hostKind, rec.displayName);
            rec.authorized = authorized;
            rec.lastHeartbeatAt = now;
            rec.unknownAfterMs = unknownAfterMs > 0L ? unknownAfterMs : DEFAULT_UNKNOWN_AFTER_MS;
            rec.offlineAfterMs = offlineAfterMs > 0L ? offlineAfterMs : DEFAULT_OFFLINE_AFTER_MS;
            if (rec.offlineAfterMs < rec.unknownAfterMs) { rec.offlineAfterMs = rec.unknownAfterMs * 2L; }
            rec.manuallyOffline = false;
            persistState();
            return rec;
        }
    }

    public HostRecord recordHeartbeat(String hostId, long heartbeatAtMs) {
        String id = requireNonBlank(hostId, "hostId is required");
        long ts = heartbeatAtMs > 0L ? heartbeatAtMs : System.currentTimeMillis();
        synchronized (lock) {
            HostRecord rec = hosts.get(id);
            if (rec == null) {
                return registerHost(id, id, StandaloneDaemonAuthSupport.MODE_STANDALONE_LOCAL_SERVICE,
                        true, ts, DEFAULT_UNKNOWN_AFTER_MS, DEFAULT_OFFLINE_AFTER_MS);
            }
            rec.lastHeartbeatAt = ts;
            rec.manuallyOffline = false;
            persistState();
            return rec;
        }
    }

    public HostRecord markHostOffline(String hostId) {
        String id = requireNonBlank(hostId, "hostId is required");
        synchronized (lock) {
            HostRecord rec = hosts.get(id);
            if (rec == null) { throw new IllegalArgumentException("Host not found: " + id); }
            rec.manuallyOffline = true;
            persistState();
            return rec;
        }
    }

    public ScheduleRecord upsertSchedule(String scheduleId, String name, long intervalMs, String cronExpr,
                                         String assignedHostId, MissedRunPolicy missedRunPolicy,
                                         boolean writeCapable, long lastScheduledTickAt) {
        String id = firstNonBlank(scheduleId, "sched_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        long now = System.currentTimeMillis();
        synchronized (lock) {
            ScheduleRecord rec = schedules.get(id);
            if (rec == null) {
                rec = new ScheduleRecord();
                rec.scheduleId = id;
                rec.scheduleEnabledStatus = ScheduleEnabledStatus.ENABLED;
                rec.hostLeaseEpoch = 1L;
                rec.lastRunStatus = LastRunStatus.NEVER_RUN;
                rec.createdAt = now;
                schedules.put(id, rec);
            }
            rec.name = firstNonBlank(name, id);
            rec.intervalMs = intervalMs > 0L ? intervalMs : 60_000L;
            rec.cronExpr = trimToNull(cronExpr);
            rec.assignedHostId = trimToNull(assignedHostId);
            rec.missedRunPolicy = missedRunPolicy == null ? MissedRunPolicy.MARK_MISSED : missedRunPolicy;
            rec.writeCapable = writeCapable;
            rec.lastScheduledTickAt = lastScheduledTickAt > 0L ? lastScheduledTickAt
                    : (rec.lastScheduledTickAt > 0L ? rec.lastScheduledTickAt : now);
            rec.updatedAt = now;
            persistState();
            return rec;
        }
    }

    public ScheduleRunRecord startActiveRun(String scheduleId, String hostId, long hostLeaseEpoch, long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        synchronized (lock) {
            ScheduleRecord s = requireSchedule(scheduleId);
            if (!canHostExecuteLocked(s, hostId, hostLeaseEpoch)) {
                throw new HostConflictException("STALE_HOST_LEASE",
                        "Host '" + hostId + "' with lease epoch " + hostLeaseEpoch + " is fenced for schedule " + s.scheduleId);
            }
            if (dutyCircuitBreaker != null) { dutyCircuitBreaker.assertAllowedOrThrow(s.scheduleId, s.name, java.time.Instant.ofEpochMilli(now), false, null); }
            ScheduleRunRecord run = buildRun(s, s.scheduleId + ":live:" + now, LastRunStatus.RUNNING,
                    now, now, false, "Active run started on " + hostId);
            run.finishedAt = 0L;
            appendRunLocked(run);
            s.activeRunId = run.runId;
            s.activeRunHostId = hostId;
            s.activeRunLeaseEpoch = hostLeaseEpoch;
            s.lastRunStatus = LastRunStatus.RUNNING;
            s.lastScheduledTickAt = now;
            s.updatedAt = now;
            persistState();
            return run;
        }
    }

    public boolean canHostExecute(String scheduleId, String hostId, long hostLeaseEpoch) {
        synchronized (lock) {
            ScheduleRecord s = schedules.get(scheduleId);
            return s != null && canHostExecuteLocked(s, hostId, hostLeaseEpoch);
        }
    }

    private boolean canHostExecuteLocked(ScheduleRecord s, String hostId, long hostLeaseEpoch) {
        if (s.scheduleEnabledStatus != ScheduleEnabledStatus.ENABLED
                || hostId == null || !hostId.equals(s.assignedHostId) || hostLeaseEpoch != s.hostLeaseEpoch) {
            return false;
        }
        Set<String> fenced = fencedLeases.get(s.scheduleId);
        return fenced == null || !fenced.contains(hostId + "@" + hostLeaseEpoch);
    }

    public Map<String, Object> reconcileDowntimeRecovery(String scheduleId, long nowMs) { return reconcileDowntimeRecovery(scheduleId, nowMs, null); }

    public Map<String, Object> reconcileDowntimeRecovery(String scheduleId, long nowMs, io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService dutyOverride) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService effectiveDuty = dutyOverride != null ? dutyOverride : this.dutyCircuitBreaker;
        synchronized (lock) {
            ScheduleRecord s = requireSchedule(scheduleId);
            List<Map<String, Object>> newlyRecorded = new ArrayList<Map<String, Object>>();
            int missedTickCount = 0;
            boolean catchUpTriggered = false;
            boolean writeReviewRequired = false;

            if (s.scheduleEnabledStatus == ScheduleEnabledStatus.ENABLED
                    && s.lastScheduledTickAt > 0L && s.intervalMs > 0L && now >= s.lastScheduledTickAt + s.intervalMs) {
                List<Long> missedTicks = new ArrayList<Long>();
                long cursor = s.lastScheduledTickAt + s.intervalMs;
                while (cursor <= now && missedTicks.size() < MAX_RECOVERY_TICKS_PER_PASS) {
                    missedTicks.add(Long.valueOf(cursor));
                    cursor += s.intervalMs;
                }
                if (cursor <= now) {
                    long latestAligned = now - ((now - s.lastScheduledTickAt) % s.intervalMs);
                    if (!missedTicks.contains(Long.valueOf(latestAligned))) {
                        missedTicks.set(missedTicks.size() - 1, Long.valueOf(latestAligned));
                    }
                }
                missedTickCount = missedTicks.size();
                long latestMissedTick = missedTicks.get(missedTicks.size() - 1).longValue();

                if (s.writeCapable) {
                    String key = s.scheduleId + ":missed-write:" + latestMissedTick;
                    if (markTriggerKeyIfAbsentLocked(s.scheduleId, key)) {
                        ScheduleRunRecord rec = buildRun(s, key, LastRunStatus.MISSED_WRITE_SKIPPED, latestMissedTick, now, true,
                                "Write-capable schedule skipped blind replay for " + missedTickCount + " missed tick(s); explicit human review required");
                        appendRunLocked(rec);
                        newlyRecorded.add(rec.toMap());
                        s.lastRunStatus = LastRunStatus.MISSED_WRITE_SKIPPED;
                    }
                    writeReviewRequired = true;
                } else if (s.missedRunPolicy == MissedRunPolicy.CATCH_UP_ONCE) {
                    if (effectiveDuty != null) { effectiveDuty.assertAllowedOrThrow(s.scheduleId, s.name, java.time.Instant.ofEpochMilli(now), false, null); }
                    for (int i = 0; i < missedTicks.size() - 1; i++) {
                        long tick = missedTicks.get(i).longValue();
                        String mk = s.scheduleId + ":missed:" + tick;
                        if (markTriggerKeyIfAbsentLocked(s.scheduleId, mk)) {
                            ScheduleRunRecord missed = buildRun(s, mk, LastRunStatus.MISSED, tick, now, false,
                                    "Missed during host downtime (consolidated into single catch-up)");
                            appendRunLocked(missed);
                            newlyRecorded.add(missed.toMap());
                        }
                    }
                    String catchUpKey = s.scheduleId + ":catchup:" + latestMissedTick;
                    if (markTriggerKeyIfAbsentLocked(s.scheduleId, catchUpKey)) {
                        ScheduleRunRecord catchUp = buildRun(s, catchUpKey, LastRunStatus.CATCH_UP_ONCE, latestMissedTick, now, false,
                                "Read-only catch-up executed once after " + missedTickCount + " missed tick(s)");
                        appendRunLocked(catchUp);
                        newlyRecorded.add(catchUp.toMap());
                        s.lastRunStatus = LastRunStatus.CATCH_UP_ONCE;
                        catchUpTriggered = true;
                    }
                } else {
                    for (Long tickObj : missedTicks) {
                        long tick = tickObj.longValue();
                        String mk = s.scheduleId + ":missed:" + tick;
                        if (markTriggerKeyIfAbsentLocked(s.scheduleId, mk)) {
                            String note = s.missedRunPolicy == MissedRunPolicy.SKIP
                                    ? "Missed during downtime (skipped per SKIP policy)" : "Missed during host downtime";
                            ScheduleRunRecord missed = buildRun(s, mk, LastRunStatus.MISSED, tick, now, false, note);
                            appendRunLocked(missed);
                            newlyRecorded.add(missed.toMap());
                            s.lastRunStatus = LastRunStatus.MISSED;
                        }
                    }
                }
                s.lastScheduledTickAt = latestMissedTick;
                s.updatedAt = now;
                persistState();
            }

            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("scheduleId", s.scheduleId);
            out.put("missedTickCount", Integer.valueOf(missedTickCount));
            out.put("catchUpTriggered", Boolean.valueOf(catchUpTriggered));
            out.put("writeReviewRequired", Boolean.valueOf(writeReviewRequired));
            out.put("recordedRuns", newlyRecorded);
            out.put("schedule", buildScheduleViewLocked(s, now));
            return out;
        }
    }

    public Map<String, Object> migrateScheduleHost(String scheduleId, String targetHostId, long nowMs) {
        String targetId = requireNonBlank(targetHostId, "targetHostId is required");
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        synchronized (lock) {
            ScheduleRecord s = requireSchedule(scheduleId);
            HostRecord target = hosts.get(targetId);
            if (target == null) { throw new IllegalArgumentException("Target host not found: " + targetId); }
            if (!target.authorized) {
                throw new HostAuthorizationException("TARGET_HOST_UNAUTHORIZED", "Target host is not authorized: " + targetId);
            }
            HostHealthStatus targetHealth = evaluateHostHealth(target, now);
            if (targetHealth != HostHealthStatus.ONLINE) {
                throw new HostConflictException("TARGET_HOST_NOT_ONLINE",
                        "Target host '" + targetId + "' is " + targetHealth.name() + "; migration requires ONLINE host");
            }
            String previousHostId = s.assignedHostId;
            long previousEpoch = s.hostLeaseEpoch;
            String drainedActiveRunId = null;

            // Phase 1: Drain active run & fence old lease epoch BEFORE activating target host
            if (previousHostId != null) { fenceLeaseLocked(s.scheduleId, previousHostId, previousEpoch); }
            if (s.activeRunId != null) {
                drainedActiveRunId = s.activeRunId;
                stopActiveRunLocked(s, now, "Drained before atomic migration to " + targetId);
            }
            // Phase 2: Advance epoch and activate target host
            s.hostLeaseEpoch = previousEpoch + 1L;
            s.assignedHostId = targetId;
            s.updatedAt = now;
            persistState();

            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("scheduleId", s.scheduleId);
            out.put("previousHostId", previousHostId);
            out.put("targetHostId", targetId);
            out.put("fencedLeaseEpoch", Long.valueOf(previousEpoch));
            out.put("hostLeaseEpoch", Long.valueOf(s.hostLeaseEpoch));
            out.put("drainedActiveRunId", drainedActiveRunId);
            out.put("migratedAt", Long.valueOf(now));
            out.put("schedule", buildScheduleViewLocked(s, now));
            return out;
        }
    }

    public Map<String, Object> pauseSchedule(String scheduleId, long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        synchronized (lock) {
            ScheduleRecord s = requireSchedule(scheduleId);
            s.scheduleEnabledStatus = ScheduleEnabledStatus.PAUSED;
            s.updatedAt = now;
            persistState();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("schedule", buildScheduleViewLocked(s, now));
            out.put("preservedRunHistoryCount", Integer.valueOf(getRunListLocked(s.scheduleId).size()));
            return out;
        }
    }

    public Map<String, Object> resumeSchedule(String scheduleId, long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        synchronized (lock) {
            ScheduleRecord s = requireSchedule(scheduleId);
            s.scheduleEnabledStatus = ScheduleEnabledStatus.ENABLED;
            s.lastScheduledTickAt = now;
            s.updatedAt = now;
            persistState();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("schedule", buildScheduleViewLocked(s, now));
            return out;
        }
    }

    public Map<String, Object> stopActiveRun(String scheduleId, long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        synchronized (lock) {
            ScheduleRecord s = requireSchedule(scheduleId);
            String stoppedRunId = s.activeRunId;
            boolean stopped = stopActiveRunLocked(s, now, "Stopped by operator");
            persistState();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("stopped", Boolean.valueOf(stopped));
            out.put("stoppedRunId", stoppedRunId);
            out.put("schedule", buildScheduleViewLocked(s, now));
            return out;
        }
    }

    public Map<String, Object> getDeleteImpact(String scheduleId, long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        synchronized (lock) {
            ScheduleRecord s = requireSchedule(scheduleId);
            boolean hasActive = s.activeRunId != null;
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("scheduleId", s.scheduleId);
            out.put("name", s.name);
            out.put("activeRunRunning", Boolean.valueOf(hasActive));
            out.put("activeRunId", s.activeRunId);
            out.put("preservedRunHistoryCount", Integer.valueOf(getRunListLocked(s.scheduleId).size()));
            out.put("assignedHostId", s.assignedHostId);
            out.put("hostHealthStatus", resolveScheduleHostHealthLocked(s, now).name());
            out.put("willStopActiveRun", Boolean.valueOf(hasActive));
            out.put("warningMessage", hasActive
                    ? "Deleting this schedule will terminate its active run and remove future triggers."
                    : "Deleting this schedule removes future triggers; pause instead to retain configuration.");
            return out;
        }
    }

    public Map<String, Object> getHostHealthOverview(long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        synchronized (lock) {
            List<Map<String, Object>> hostViews = new ArrayList<Map<String, Object>>();
            int onlineCount = 0, unknownCount = 0, offlineCount = 0;
            for (HostRecord h : hosts.values()) {
                HostHealthStatus st = evaluateHostHealth(h, now);
                if (st == HostHealthStatus.ONLINE) { onlineCount++; }
                else if (st == HostHealthStatus.UNKNOWN) { unknownCount++; }
                else { offlineCount++; }
                hostViews.add(h.toView(now));
            }
            String watchState = onlineCount > 0
                    ? ((unknownCount > 0 || offlineCount > 0) ? "DEGRADED" : "WATCHING") : "NOT_WATCHING";
            List<Map<String, Object>> scheduleViews = new ArrayList<Map<String, Object>>();
            for (ScheduleRecord s : schedules.values()) { scheduleViews.add(buildScheduleViewLocked(s, now)); }

            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("checkedAt", Long.valueOf(now));
            out.put("watchState", watchState);
            out.put("watchLabel", onlineCount > 0 ? "值守中" : "未在值守");
            out.put("activeWatchPromised", Boolean.valueOf(onlineCount > 0));
            out.put("onlineHostCount", Integer.valueOf(onlineCount));
            out.put("unknownHostCount", Integer.valueOf(unknownCount));
            out.put("offlineHostCount", Integer.valueOf(offlineCount));
            out.put("hosts", hostViews);
            out.put("schedules", scheduleViews);
            return out;
        }
    }

    public List<Map<String, Object>> listSchedules(long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        synchronized (lock) {
            List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
            for (ScheduleRecord s : schedules.values()) { out.add(buildScheduleViewLocked(s, now)); }
            return out;
        }
    }

    public Map<String, Object> getScheduleRuns(String scheduleId, long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        synchronized (lock) {
            ScheduleRecord s = requireSchedule(scheduleId);
            List<ScheduleRunRecord> list = getRunListLocked(s.scheduleId);
            List<Map<String, Object>> runs = new ArrayList<Map<String, Object>>(list.size());
            int missedCount = 0, pendingReviewCount = 0;
            for (ScheduleRunRecord r : list) {
                runs.add(r.toMap());
                if (r.status == LastRunStatus.MISSED || r.status == LastRunStatus.MISSED_WRITE_SKIPPED) { missedCount++; }
                if (r.requiresHumanReview) { pendingReviewCount++; }
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("scheduleId", s.scheduleId);
            out.put("schedule", buildScheduleViewLocked(s, now));
            out.put("count", Integer.valueOf(runs.size()));
            out.put("missedCount", Integer.valueOf(missedCount));
            out.put("pendingHumanReviewCount", Integer.valueOf(pendingReviewCount));
            out.put("runs", runs);
            return out;
        }
    }

    public Map<String, Object> getQuitImpactSummary(long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        synchronized (lock) {
            int activeRuns = 0;
            List<Map<String, Object>> impacted = new ArrayList<Map<String, Object>>();
            for (ScheduleRecord s : schedules.values()) {
                HostRecord host = s.assignedHostId == null ? null : hosts.get(s.assignedHostId);
                boolean desktopHosted = host == null || StandaloneDaemonAuthSupport.MODE_DESKTOP_MANAGED.equals(host.hostKind);
                if (desktopHosted && (s.activeRunId != null || s.scheduleEnabledStatus == ScheduleEnabledStatus.ENABLED)) {
                    if (s.activeRunId != null) { activeRuns++; }
                    Map<String, Object> item = new LinkedHashMap<String, Object>();
                    item.put("id", s.scheduleId);
                    item.put("name", s.name);
                    item.put("activeRun", Boolean.valueOf(s.activeRunId != null));
                    item.put("nextRunAt", s.lastScheduledTickAt > 0L ? Long.valueOf(s.lastScheduledTickAt + s.intervalMs) : null);
                    item.put("hostLocation", host == null ? "desktop_managed" : host.hostKind);
                    impacted.add(item);
                }
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("checkedAt", Long.valueOf(now));
            out.put("activeRunCount", Integer.valueOf(activeRuns));
            out.put("enabledScheduleCount", Integer.valueOf(impacted.size()));
            out.put("impactedSchedules", impacted);
            return out;
        }
    }

    public static HostHealthStatus evaluateHostHealth(HostRecord host, long nowMs) {
        if (host == null) { return HostHealthStatus.UNASSIGNED_HOST; }
        if (host.manuallyOffline) { return HostHealthStatus.OFFLINE; }
        long elapsed = Math.max(0L, nowMs - host.lastHeartbeatAt);
        long unknownThreshold = host.unknownAfterMs > 0L ? host.unknownAfterMs : DEFAULT_UNKNOWN_AFTER_MS;
        long offlineThreshold = host.offlineAfterMs > 0L ? host.offlineAfterMs : DEFAULT_OFFLINE_AFTER_MS;
        if (elapsed >= offlineThreshold) { return HostHealthStatus.OFFLINE; }
        return elapsed >= unknownThreshold ? HostHealthStatus.UNKNOWN : HostHealthStatus.ONLINE;
    }

    public static MissedRunPolicy parseMissedRunPolicy(String raw) {
        String t = trimToNull(raw);
        return t == null ? MissedRunPolicy.MARK_MISSED : MissedRunPolicy.valueOf(t.toUpperCase(Locale.ROOT));
    }

    private HostHealthStatus resolveScheduleHostHealthLocked(ScheduleRecord s, long nowMs) {
        return s.assignedHostId == null ? HostHealthStatus.UNASSIGNED_HOST : evaluateHostHealth(hosts.get(s.assignedHostId), nowMs);
    }

    private Map<String, Object> buildScheduleViewLocked(ScheduleRecord s, long nowMs) {
        HostRecord host = s.assignedHostId == null ? null : hosts.get(s.assignedHostId);
        HostHealthStatus hostHealth = resolveScheduleHostHealthLocked(s, nowMs);
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("scheduleId", s.scheduleId);
        m.put("name", s.name);
        m.put("intervalMs", Long.valueOf(s.intervalMs));
        m.put("cronExpr", s.cronExpr);
        m.put("scheduleEnabledStatus", s.scheduleEnabledStatus.name());
        m.put("hostHealthStatus", hostHealth.name());
        m.put("lastRunStatus", s.lastRunStatus.name());
        m.put("assignedHostId", s.assignedHostId);
        m.put("hostKind", host == null ? null : host.hostKind);
        m.put("hostLocationLabel", resolveLocationLabel(host, hostHealth));
        m.put("lastHeartbeatAt", host == null ? null : Long.valueOf(host.lastHeartbeatAt));
        m.put("hostLeaseEpoch", Long.valueOf(s.hostLeaseEpoch));
        m.put("lastScheduledTickAt", Long.valueOf(s.lastScheduledTickAt));
        m.put("missedRunPolicy", s.missedRunPolicy.name());
        m.put("writeCapable", Boolean.valueOf(s.writeCapable));
        m.put("activeRunId", s.activeRunId);
        m.put("runHistoryCount", Integer.valueOf(getRunListLocked(s.scheduleId).size()));
        m.put("updatedAt", Long.valueOf(s.updatedAt));
        return m;
    }

    private boolean stopActiveRunLocked(ScheduleRecord s, long nowMs, String reason) {
        if (s.activeRunId == null) { return false; }
        List<ScheduleRunRecord> list = getRunListLocked(s.scheduleId);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (s.activeRunId.equals(list.get(i).runId)) {
                list.get(i).status = LastRunStatus.STOPPED;
                list.get(i).finishedAt = nowMs;
                list.get(i).summary = reason;
                break;
            }
        }
        s.activeRunId = null;
        s.activeRunHostId = null;
        s.activeRunLeaseEpoch = 0L;
        s.lastRunStatus = LastRunStatus.STOPPED;
        s.updatedAt = nowMs;
        return true;
    }

    private ScheduleRunRecord buildRun(ScheduleRecord s, String triggerKey, LastRunStatus status,
                                       long scheduledAt, long nowMs, boolean review, String summary) {
        ScheduleRunRecord r = new ScheduleRunRecord();
        r.runId = "run_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        r.scheduleId = s.scheduleId;
        r.triggerKey = triggerKey;
        r.hostId = s.assignedHostId;
        r.hostLeaseEpoch = s.hostLeaseEpoch;
        r.status = status;
        r.scheduledAt = scheduledAt;
        r.startedAt = nowMs;
        r.finishedAt = nowMs;
        r.requiresHumanReview = review;
        r.summary = summary;
        return r;
    }

    private void appendRunLocked(ScheduleRunRecord run) {
        getRunListLocked(run.scheduleId).add(run);
        markTriggerKeyIfAbsentLocked(run.scheduleId, run.triggerKey);
    }

    private List<ScheduleRunRecord> getRunListLocked(String scheduleId) {
        List<ScheduleRunRecord> list = runsBySchedule.get(scheduleId);
        if (list == null) { list = new ArrayList<ScheduleRunRecord>(); runsBySchedule.put(scheduleId, list); }
        return list;
    }

    private boolean markTriggerKeyIfAbsentLocked(String scheduleId, String triggerKey) {
        Set<String> set = seenTriggerKeys.get(scheduleId);
        if (set == null) { set = new HashSet<String>(); seenTriggerKeys.put(scheduleId, set); }
        return set.add(triggerKey);
    }

    private void fenceLeaseLocked(String scheduleId, String hostId, long epoch) {
        Set<String> set = fencedLeases.get(scheduleId);
        if (set == null) { set = new HashSet<String>(); fencedLeases.put(scheduleId, set); }
        set.add(hostId + "@" + epoch);
    }

    private ScheduleRecord requireSchedule(String scheduleId) {
        String id = requireNonBlank(scheduleId, "scheduleId is required");
        ScheduleRecord rec = schedules.get(id);
        if (rec == null) { throw new IllegalArgumentException("Schedule not found: " + id); }
        return rec;
    }

    private static String resolveLocationLabel(HostRecord host, HostHealthStatus health) {
        if (host == null || health == HostHealthStatus.OFFLINE || health == HostHealthStatus.UNASSIGNED_HOST) {
            return "未在值守";
        }
        return firstNonBlank(host.locationLabel, defaultLocationLabel(host.hostKind, host.displayName));
    }

    private static String defaultLocationLabel(String hostKind, String displayName) {
        if (StandaloneDaemonAuthSupport.MODE_STANDALONE_LOCAL_SERVICE.equals(hostKind)) { return "本机独立服务"; }
        if ("remote_server".equals(hostKind)) { return displayName == null ? "由研发服务器运行" : "由" + displayName + "运行"; }
        return "依赖此电脑和应用";
    }

    private static String normalizeHostKind(String raw) {
        String t = trimToNull(raw);
        if (t == null) { return StandaloneDaemonAuthSupport.MODE_DESKTOP_MANAGED; }
        String lower = t.toLowerCase(Locale.ROOT);
        if ("standalone".equals(lower) || StandaloneDaemonAuthSupport.MODE_STANDALONE_LOCAL_SERVICE.equals(lower)) {
            return StandaloneDaemonAuthSupport.MODE_STANDALONE_LOCAL_SERVICE;
        }
        return ("remote".equals(lower) || "remote_server".equals(lower) || "server".equals(lower))
                ? "remote_server" : StandaloneDaemonAuthSupport.MODE_DESKTOP_MANAGED;
    }

    private void persistState() {
        if (stateFile == null) { return; }
        try {
            Map<String, Object> root = new LinkedHashMap<String, Object>();
            List<Map<String, Object>> hostList = new ArrayList<Map<String, Object>>();
            long now = System.currentTimeMillis();
            for (HostRecord h : hosts.values()) { hostList.add(h.toPersistedMap()); }
            List<Map<String, Object>> schedList = new ArrayList<Map<String, Object>>();
            for (ScheduleRecord s : schedules.values()) { schedList.add(buildScheduleViewLocked(s, now)); }
            Map<String, Object> runsMap = new LinkedHashMap<String, Object>();
            for (Map.Entry<String, List<ScheduleRunRecord>> entry : runsBySchedule.entrySet()) {
                List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
                for (ScheduleRunRecord r : entry.getValue()) { list.add(r.toMap()); }
                runsMap.put(entry.getKey(), list);
            }
            root.put("hosts", hostList);
            root.put("schedules", schedList);
            root.put("runsBySchedule", runsMap);
            StandaloneDaemonAuthSupport.writeFileAtomically(stateFile, CliJson.toPrettyJsonBytes(root));
        } catch (IOException ignored) { }
    }

    private void loadPersistedState() {
        if (stateFile == null || !Files.isRegularFile(stateFile)) { return; }
        try {
            ObjectNode root = CliJson.parseObject(Files.readAllBytes(stateFile));
            if (root == null) { return; }
            JsonNode hostsNode = root.get("hosts");
            if (hostsNode != null && hostsNode.isArray()) {
                for (JsonNode item : (ArrayNode) hostsNode) {
                    HostRecord h = new HostRecord();
                    h.hostId = item.path("hostId").asText(null);
                    if (h.hostId == null) { continue; }
                    h.displayName = item.path("displayName").asText(h.hostId);
                    h.hostKind = normalizeHostKind(item.path("hostKind").asText(null));
                    String persistedLoc = trimToNull(item.path("locationLabel").asText(null));
                    h.locationLabel = (persistedLoc == null || "未在值守".equals(persistedLoc))
                            ? defaultLocationLabel(h.hostKind, h.displayName)
                            : persistedLoc;
                    h.authorized = item.path("authorized").asBoolean(true);
                    h.lastHeartbeatAt = item.path("lastHeartbeatAt").asLong(0L);
                    h.unknownAfterMs = item.path("unknownAfterMs").asLong(DEFAULT_UNKNOWN_AFTER_MS);
                    h.offlineAfterMs = item.path("offlineAfterMs").asLong(DEFAULT_OFFLINE_AFTER_MS);
                    h.manuallyOffline = item.path("manuallyOffline").asBoolean(false);
                    hosts.put(h.hostId, h);
                }
            }
            JsonNode schedNode = root.get("schedules");
            if (schedNode != null && schedNode.isArray()) {
                for (JsonNode item : (ArrayNode) schedNode) {
                    ScheduleRecord s = new ScheduleRecord();
                    s.scheduleId = item.path("scheduleId").asText(null);
                    if (s.scheduleId == null) { continue; }
                    s.name = item.path("name").asText(s.scheduleId);
                    s.intervalMs = item.path("intervalMs").asLong(60_000L);
                    s.cronExpr = trimToNull(item.path("cronExpr").asText(null));
                    s.scheduleEnabledStatus = ScheduleEnabledStatus.valueOf(item.path("scheduleEnabledStatus").asText("ENABLED"));
                    s.assignedHostId = trimToNull(item.path("assignedHostId").asText(null));
                    s.hostLeaseEpoch = item.path("hostLeaseEpoch").asLong(1L);
                    s.lastScheduledTickAt = item.path("lastScheduledTickAt").asLong(0L);
                    s.missedRunPolicy = parseMissedRunPolicy(item.path("missedRunPolicy").asText("MARK_MISSED"));
                    s.writeCapable = item.path("writeCapable").asBoolean(false);
                    s.lastRunStatus = LastRunStatus.valueOf(item.path("lastRunStatus").asText("NEVER_RUN"));
                    s.activeRunId = trimToNull(item.path("activeRunId").asText(null));
                    s.updatedAt = item.path("updatedAt").asLong(0L);
                    schedules.put(s.scheduleId, s);
                }
            }
            JsonNode runsNode = root.get("runsBySchedule");
            if (runsNode != null && runsNode.isObject()) {
                Iterator<Map.Entry<String, JsonNode>> it = runsNode.fields();
                while (it.hasNext()) {
                    Map.Entry<String, JsonNode> entry = it.next();
                    if (entry.getValue() == null || !entry.getValue().isArray()) { continue; }
                    for (JsonNode rNode : entry.getValue()) {
                        ScheduleRunRecord r = new ScheduleRunRecord();
                        r.runId = rNode.path("runId").asText("");
                        r.scheduleId = entry.getKey();
                        r.triggerKey = rNode.path("triggerKey").asText(r.runId);
                        r.hostId = trimToNull(rNode.path("hostId").asText(null));
                        r.hostLeaseEpoch = rNode.path("hostLeaseEpoch").asLong(1L);
                        r.status = LastRunStatus.valueOf(rNode.path("status").asText("MISSED"));
                        r.scheduledAt = rNode.path("scheduledAt").asLong(0L);
                        r.startedAt = rNode.path("startedAt").asLong(0L);
                        r.finishedAt = rNode.path("finishedAt").asLong(0L);
                        r.requiresHumanReview = rNode.path("requiresHumanReview").asBoolean(false);
                        r.summary = rNode.path("summary").asText("");
                        appendRunLocked(r);
                    }
                }
            }
        } catch (java.io.IOException | RuntimeException ignored) { }
    }

    private static String requireNonBlank(String value, String message) {
        String trimmed = trimToNull(value);
        if (trimmed == null) { throw new IllegalArgumentException(message); }
        return trimmed;
    }

    private static String firstNonBlank(String a, String b) {
        String ta = trimToNull(a);
        return ta != null ? ta : trimToNull(b);
    }

    private static String trimToNull(String value) {
        if (value == null) { return null; }
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }
}
