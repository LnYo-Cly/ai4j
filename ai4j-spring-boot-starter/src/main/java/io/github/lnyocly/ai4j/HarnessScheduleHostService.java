package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Tenant-isolated center governance service for schedule host health, missed-run recovery,
 * and atomic lease-fenced host migration (W15 / T25, T26).
 */
public class HarnessScheduleHostService {

    public static final long DEFAULT_UNKNOWN_AFTER_MS = 30_000L;
    public static final long DEFAULT_OFFLINE_AFTER_MS = 90_000L;
    private static final int MAX_RECOVERY_TICKS = 64;

    public enum ScheduleEnabledStatus { ENABLED, PAUSED }
    public enum HostHealthStatus { ONLINE, UNKNOWN, OFFLINE, UNASSIGNED_HOST }
    public enum MissedRunPolicy { SKIP, CATCH_UP_ONCE, MARK_MISSED }
    public enum LastRunStatus {
        NEVER_RUN, RUNNING, SUCCEEDED, FAILED, STOPPED,
        MISSED, CATCH_UP_ONCE, MISSED_WRITE_SKIPPED
    }

    public static final class HostEntry {
        public String hostId;
        public String displayName;
        public String hostKind;
        public boolean authorized;
        public long lastHeartbeatAt;
        public long unknownAfterMs;
        public long offlineAfterMs;
        public boolean manuallyOffline;
    }

    public static final class ScheduleEntry {
        public String scheduleId;
        public String name;
        public long intervalMs;
        public String cronExpr;
        public ScheduleEnabledStatus scheduleEnabledStatus;
        public String assignedHostId;
        public long hostLeaseEpoch;
        public long lastScheduledTickAt;
        public MissedRunPolicy missedRunPolicy;
        public boolean writeCapable;
        public LastRunStatus lastRunStatus;
        public String activeRunId;
        public long updatedAt;
    }

    public static final class RunEntry {
        public String runId;
        public String scheduleId;
        public String triggerKey;
        public String hostId;
        public long hostLeaseEpoch;
        public LastRunStatus status;
        public long scheduledAt;
        public long startedAt;
        public long finishedAt;
        public boolean requiresHumanReview;
        public String summary;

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

    private static final class TenantState {
        final Object lock = new Object();
        final Map<String, HostEntry> hosts = new LinkedHashMap<String, HostEntry>();
        final Map<String, ScheduleEntry> schedules = new LinkedHashMap<String, ScheduleEntry>();
        final Map<String, List<RunEntry>> runs = new LinkedHashMap<String, List<RunEntry>>();
        final Map<String, Set<String>> triggerKeys = new LinkedHashMap<String, Set<String>>();
        final Map<String, Set<String>> fencedLeases = new LinkedHashMap<String, Set<String>>();
    }

    private final ConcurrentMap<String, TenantState> tenants = new ConcurrentHashMap<String, TenantState>();

    private TenantState tenantState(String tenantId) {
        String norm = TenantContext.normalizeTenantId(tenantId);
        TenantState existing = tenants.get(norm);
        if (existing != null) {
            return existing;
        }
        TenantState created = new TenantState();
        TenantState raced = tenants.putIfAbsent(norm, created);
        return raced != null ? raced : created;
    }

    public Map<String, Object> registerHost(String tenantId,
                                            String hostId,
                                            String displayName,
                                            String hostKind,
                                            boolean authorized,
                                            long heartbeatAtMs,
                                            long unknownAfterMs,
                                            long offlineAfterMs,
                                            long nowMs) {
        String id = requireNonBlank(hostId, "hostId is required");
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        long hb = heartbeatAtMs > 0L ? heartbeatAtMs : now;
        TenantState st = tenantState(tenantId);
        synchronized (st.lock) {
            HostEntry h = st.hosts.get(id);
            if (h == null) {
                h = new HostEntry();
                h.hostId = id;
                st.hosts.put(id, h);
            }
            h.displayName = firstNonBlank(displayName, id);
            h.hostKind = normalizeHostKind(hostKind);
            h.authorized = authorized;
            h.lastHeartbeatAt = hb;
            h.unknownAfterMs = unknownAfterMs > 0L ? unknownAfterMs : DEFAULT_UNKNOWN_AFTER_MS;
            h.offlineAfterMs = offlineAfterMs > 0L ? offlineAfterMs : DEFAULT_OFFLINE_AFTER_MS;
            h.manuallyOffline = false;
            return buildHostView(h, now);
        }
    }

    public Map<String, Object> upsertSchedule(String tenantId,
                                              String scheduleId,
                                              String name,
                                              long intervalMs,
                                              String cronExpr,
                                              String assignedHostId,
                                              MissedRunPolicy missedRunPolicy,
                                              boolean writeCapable,
                                              long lastScheduledTickAt,
                                              long nowMs) {
        String id = firstNonBlank(scheduleId, "sched_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        TenantState st = tenantState(tenantId);
        synchronized (st.lock) {
            ScheduleEntry s = st.schedules.get(id);
            if (s == null) {
                s = new ScheduleEntry();
                s.scheduleId = id;
                s.scheduleEnabledStatus = ScheduleEnabledStatus.ENABLED;
                s.hostLeaseEpoch = 1L;
                s.lastRunStatus = LastRunStatus.NEVER_RUN;
                st.schedules.put(id, s);
            }
            s.name = firstNonBlank(name, id);
            s.intervalMs = intervalMs > 0L ? intervalMs : 60_000L;
            s.cronExpr = trimToNull(cronExpr);
            s.assignedHostId = trimToNull(assignedHostId);
            s.missedRunPolicy = missedRunPolicy == null ? MissedRunPolicy.MARK_MISSED : missedRunPolicy;
            s.writeCapable = writeCapable;
            s.lastScheduledTickAt = lastScheduledTickAt > 0L ? lastScheduledTickAt : now;
            s.updatedAt = now;
            return buildScheduleView(st, s, now);
        }
    }

    public RunEntry startActiveRun(String tenantId, String scheduleId, String hostId, long leaseEpoch, long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        TenantState st = tenantState(tenantId);
        synchronized (st.lock) {
            ScheduleEntry s = requireSchedule(st, scheduleId);
            if (!canHostExecuteLocked(st, s, hostId, leaseEpoch)) {
                throw new HarnessConflictException("STALE_HOST_LEASE",
                        "Host '" + hostId + "' epoch " + leaseEpoch + " is fenced for schedule " + s.scheduleId);
            }
            RunEntry run = new RunEntry();
            run.runId = "run_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            run.scheduleId = s.scheduleId;
            run.triggerKey = s.scheduleId + ":live:" + now;
            run.hostId = hostId;
            run.hostLeaseEpoch = leaseEpoch;
            run.status = LastRunStatus.RUNNING;
            run.scheduledAt = now;
            run.startedAt = now;
            run.finishedAt = 0L;
            run.requiresHumanReview = false;
            run.summary = "Active run started on " + hostId;
            appendRunLocked(st, run);
            s.activeRunId = run.runId;
            s.lastRunStatus = LastRunStatus.RUNNING;
            s.lastScheduledTickAt = now;
            s.updatedAt = now;
            return run;
        }
    }

    public boolean canHostExecute(String tenantId, String scheduleId, String hostId, long leaseEpoch) {
        TenantState st = tenantState(tenantId);
        synchronized (st.lock) {
            ScheduleEntry s = st.schedules.get(scheduleId);
            return s != null && canHostExecuteLocked(st, s, hostId, leaseEpoch);
        }
    }

    public Map<String, Object> getHostHealth(String tenantId, long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        TenantState st = tenantState(tenantId);
        synchronized (st.lock) {
            List<Map<String, Object>> hostViews = new ArrayList<Map<String, Object>>();
            int online = 0;
            int unknown = 0;
            int offline = 0;
            for (HostEntry h : st.hosts.values()) {
                HostHealthStatus health = evaluateHostHealth(h, now);
                if (health == HostHealthStatus.ONLINE) {
                    online++;
                } else if (health == HostHealthStatus.UNKNOWN) {
                    unknown++;
                } else {
                    offline++;
                }
                hostViews.add(buildHostView(h, now));
            }
            String watchState = online > 0
                    ? ((unknown > 0 || offline > 0) ? "DEGRADED" : "WATCHING")
                    : "NOT_WATCHING";
            List<Map<String, Object>> scheduleViews = new ArrayList<Map<String, Object>>();
            for (ScheduleEntry s : st.schedules.values()) {
                scheduleViews.add(buildScheduleView(st, s, now));
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("tenantId", TenantContext.normalizeTenantId(tenantId));
            out.put("checkedAt", Long.valueOf(now));
            out.put("watchState", watchState);
            out.put("watchLabel", online > 0 ? "值守中" : "未在值守");
            out.put("activeWatchPromised", Boolean.valueOf(online > 0));
            out.put("onlineHostCount", Integer.valueOf(online));
            out.put("unknownHostCount", Integer.valueOf(unknown));
            out.put("offlineHostCount", Integer.valueOf(offline));
            out.put("hosts", hostViews);
            out.put("schedules", scheduleViews);
            return out;
        }
    }

    public Map<String, Object> getScheduleRuns(String tenantId, String scheduleId, long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        TenantState st = tenantState(tenantId);
        synchronized (st.lock) {
            ScheduleEntry s = requireSchedule(st, scheduleId);
            List<RunEntry> list = runListLocked(st, s.scheduleId);
            List<Map<String, Object>> items = new ArrayList<Map<String, Object>>(list.size());
            int missedCount = 0;
            int pendingReview = 0;
            for (RunEntry r : list) {
                items.add(r.toMap());
                if (r.status == LastRunStatus.MISSED || r.status == LastRunStatus.MISSED_WRITE_SKIPPED) {
                    missedCount++;
                }
                if (r.requiresHumanReview) {
                    pendingReview++;
                }
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("tenantId", TenantContext.normalizeTenantId(tenantId));
            out.put("scheduleId", s.scheduleId);
            out.put("schedule", buildScheduleView(st, s, now));
            out.put("count", Integer.valueOf(items.size()));
            out.put("missedCount", Integer.valueOf(missedCount));
            out.put("pendingHumanReviewCount", Integer.valueOf(pendingReview));
            out.put("runs", items);
            return out;
        }
    }

    public Map<String, Object> reconcileDowntime(String tenantId, String scheduleId, long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        TenantState st = tenantState(tenantId);
        synchronized (st.lock) {
            ScheduleEntry s = requireSchedule(st, scheduleId);
            List<Map<String, Object>> recorded = new ArrayList<Map<String, Object>>();
            int missedTickCount = 0;
            boolean catchUpTriggered = false;
            boolean writeReviewRequired = false;

            if (s.scheduleEnabledStatus == ScheduleEnabledStatus.ENABLED
                    && s.lastScheduledTickAt > 0L
                    && s.intervalMs > 0L
                    && now >= s.lastScheduledTickAt + s.intervalMs) {
                List<Long> missedTicks = new ArrayList<Long>();
                long cursor = s.lastScheduledTickAt + s.intervalMs;
                while (cursor <= now && missedTicks.size() < MAX_RECOVERY_TICKS) {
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
                long latestTick = missedTicks.get(missedTicks.size() - 1).longValue();
                if (s.writeCapable) {
                    String key = s.scheduleId + ":missed-write:" + latestTick;
                    if (markTriggerKeyLocked(st, s.scheduleId, key)) {
                        RunEntry rec = makeRun(s, key, LastRunStatus.MISSED_WRITE_SKIPPED, latestTick, now, true,
                                "Write-capable schedule skipped blind catch-up; requires human review");
                        appendRunLocked(st, rec);
                        recorded.add(rec.toMap());
                        s.lastRunStatus = LastRunStatus.MISSED_WRITE_SKIPPED;
                    }
                    writeReviewRequired = true;
                } else if (s.missedRunPolicy == MissedRunPolicy.CATCH_UP_ONCE) {
                    for (int i = 0; i < missedTicks.size() - 1; i++) {
                        long tick = missedTicks.get(i).longValue();
                        String mk = s.scheduleId + ":missed:" + tick;
                        if (markTriggerKeyLocked(st, s.scheduleId, mk)) {
                            RunEntry m = makeRun(s, mk, LastRunStatus.MISSED, tick, now, false,
                                    "Missed during downtime (consolidated)");
                            appendRunLocked(st, m);
                            recorded.add(m.toMap());
                        }
                    }
                    String ck = s.scheduleId + ":catchup:" + latestTick;
                    if (markTriggerKeyLocked(st, s.scheduleId, ck)) {
                        RunEntry cu = makeRun(s, ck, LastRunStatus.CATCH_UP_ONCE, latestTick, now, false,
                                "Read-only catch-up executed once");
                        appendRunLocked(st, cu);
                        recorded.add(cu.toMap());
                        s.lastRunStatus = LastRunStatus.CATCH_UP_ONCE;
                        catchUpTriggered = true;
                    }
                } else {
                    for (Long tickObj : missedTicks) {
                        long tick = tickObj.longValue();
                        String mk = s.scheduleId + ":missed:" + tick;
                        if (markTriggerKeyLocked(st, s.scheduleId, mk)) {
                            RunEntry m = makeRun(s, mk, LastRunStatus.MISSED, tick, now, false,
                                    "Missed during host downtime");
                            appendRunLocked(st, m);
                            recorded.add(m.toMap());
                            s.lastRunStatus = LastRunStatus.MISSED;
                        }
                    }
                }
                s.lastScheduledTickAt = latestTick;
                s.updatedAt = now;
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("scheduleId", s.scheduleId);
            out.put("missedTickCount", Integer.valueOf(missedTickCount));
            out.put("catchUpTriggered", Boolean.valueOf(catchUpTriggered));
            out.put("writeReviewRequired", Boolean.valueOf(writeReviewRequired));
            out.put("recordedRuns", recorded);
            out.put("schedule", buildScheduleView(st, s, now));
            return out;
        }
    }

    public Map<String, Object> migrateSchedule(String tenantId, String scheduleId, String targetHostId, long nowMs) {
        String targetId = requireNonBlank(targetHostId, "targetHostId is required");
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        TenantState st = tenantState(tenantId);
        synchronized (st.lock) {
            ScheduleEntry s = requireSchedule(st, scheduleId);
            HostEntry target = st.hosts.get(targetId);
            if (target == null) {
                throw new HarnessValidationException("HOST_NOT_FOUND", "Target host not found: " + targetId);
            }
            if (!target.authorized) {
                throw new HarnessAuthorizationException("TARGET_HOST_UNAUTHORIZED",
                        "Target host is not authorized: " + targetId);
            }
            HostHealthStatus targetHealth = evaluateHostHealth(target, now);
            if (targetHealth != HostHealthStatus.ONLINE) {
                throw new HarnessConflictException("TARGET_HOST_NOT_ONLINE",
                        "Target host '" + targetId + "' is " + targetHealth.name() + "; migration requires ONLINE host");
            }

            String prevHost = s.assignedHostId;
            long prevEpoch = s.hostLeaseEpoch;
            String drainedRunId = null;

            if (prevHost != null) {
                fenceLeaseLocked(st, s.scheduleId, prevHost, prevEpoch);
            }
            if (s.activeRunId != null) {
                drainedRunId = s.activeRunId;
                stopActiveRunLocked(st, s, now, "Drained before atomic migration to " + targetId);
            }

            s.hostLeaseEpoch = prevEpoch + 1L;
            s.assignedHostId = targetId;
            s.updatedAt = now;

            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("tenantId", TenantContext.normalizeTenantId(tenantId));
            out.put("scheduleId", s.scheduleId);
            out.put("previousHostId", prevHost);
            out.put("targetHostId", targetId);
            out.put("fencedLeaseEpoch", Long.valueOf(prevEpoch));
            out.put("hostLeaseEpoch", Long.valueOf(s.hostLeaseEpoch));
            out.put("drainedActiveRunId", drainedRunId);
            out.put("migratedAt", Long.valueOf(now));
            out.put("schedule", buildScheduleView(st, s, now));
            return out;
        }
    }

    public Map<String, Object> pauseSchedule(String tenantId, String scheduleId, long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        TenantState st = tenantState(tenantId);
        synchronized (st.lock) {
            ScheduleEntry s = requireSchedule(st, scheduleId);
            s.scheduleEnabledStatus = ScheduleEnabledStatus.PAUSED;
            s.updatedAt = now;
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("schedule", buildScheduleView(st, s, now));
            out.put("preservedRunHistoryCount", Integer.valueOf(runListLocked(st, s.scheduleId).size()));
            return out;
        }
    }

    public Map<String, Object> resumeSchedule(String tenantId, String scheduleId, long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        TenantState st = tenantState(tenantId);
        synchronized (st.lock) {
            ScheduleEntry s = requireSchedule(st, scheduleId);
            s.scheduleEnabledStatus = ScheduleEnabledStatus.ENABLED;
            s.lastScheduledTickAt = now;
            s.updatedAt = now;
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("schedule", buildScheduleView(st, s, now));
            return out;
        }
    }

    public Map<String, Object> stopActiveRun(String tenantId, String scheduleId, long nowMs) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        TenantState st = tenantState(tenantId);
        synchronized (st.lock) {
            ScheduleEntry s = requireSchedule(st, scheduleId);
            String stoppedId = s.activeRunId;
            boolean stopped = stopActiveRunLocked(st, s, now, "Stopped by operator");
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("stopped", Boolean.valueOf(stopped));
            out.put("stoppedRunId", stoppedId);
            out.put("schedule", buildScheduleView(st, s, now));
            return out;
        }
    }

    public static HostHealthStatus evaluateHostHealth(HostEntry host, long nowMs) {
        if (host == null) {
            return HostHealthStatus.UNASSIGNED_HOST;
        }
        if (host.manuallyOffline) {
            return HostHealthStatus.OFFLINE;
        }
        long elapsed = Math.max(0L, nowMs - host.lastHeartbeatAt);
        long unknownThreshold = host.unknownAfterMs > 0L ? host.unknownAfterMs : DEFAULT_UNKNOWN_AFTER_MS;
        long offlineThreshold = host.offlineAfterMs > 0L ? host.offlineAfterMs : DEFAULT_OFFLINE_AFTER_MS;
        if (elapsed >= offlineThreshold) {
            return HostHealthStatus.OFFLINE;
        }
        if (elapsed >= unknownThreshold) {
            return HostHealthStatus.UNKNOWN;
        }
        return HostHealthStatus.ONLINE;
    }

    public static MissedRunPolicy parseMissedRunPolicy(String raw) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            return MissedRunPolicy.MARK_MISSED;
        }
        try {
            return MissedRunPolicy.valueOf(trimmed.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new HarnessValidationException("INVALID_MISSED_RUN_POLICY", "Invalid missedRunPolicy: " + raw);
        }
    }

    private boolean canHostExecuteLocked(TenantState st, ScheduleEntry s, String hostId, long epoch) {
        if (s.scheduleEnabledStatus != ScheduleEnabledStatus.ENABLED) {
            return false;
        }
        if (hostId == null || !hostId.equals(s.assignedHostId) || epoch != s.hostLeaseEpoch) {
            return false;
        }
        Set<String> fenced = st.fencedLeases.get(s.scheduleId);
        return fenced == null || !fenced.contains(hostId + "@" + epoch);
    }

    private void fenceLeaseLocked(TenantState st, String scheduleId, String hostId, long epoch) {
        Set<String> set = st.fencedLeases.get(scheduleId);
        if (set == null) {
            set = new HashSet<String>();
            st.fencedLeases.put(scheduleId, set);
        }
        set.add(hostId + "@" + epoch);
    }

    private boolean stopActiveRunLocked(TenantState st, ScheduleEntry s, long nowMs, String reason) {
        if (s.activeRunId == null) {
            return false;
        }
        List<RunEntry> list = runListLocked(st, s.scheduleId);
        for (int i = list.size() - 1; i >= 0; i--) {
            RunEntry r = list.get(i);
            if (s.activeRunId.equals(r.runId)) {
                r.status = LastRunStatus.STOPPED;
                r.finishedAt = nowMs;
                r.summary = reason;
                break;
            }
        }
        s.activeRunId = null;
        s.lastRunStatus = LastRunStatus.STOPPED;
        s.updatedAt = nowMs;
        return true;
    }

    private RunEntry makeRun(ScheduleEntry s, String key, LastRunStatus status,
                             long scheduledAt, long nowMs, boolean review, String summary) {
        RunEntry r = new RunEntry();
        r.runId = "run_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        r.scheduleId = s.scheduleId;
        r.triggerKey = key;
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

    private void appendRunLocked(TenantState st, RunEntry run) {
        runListLocked(st, run.scheduleId).add(run);
        markTriggerKeyLocked(st, run.scheduleId, run.triggerKey);
    }

    private List<RunEntry> runListLocked(TenantState st, String scheduleId) {
        List<RunEntry> list = st.runs.get(scheduleId);
        if (list == null) {
            list = new ArrayList<RunEntry>();
            st.runs.put(scheduleId, list);
        }
        return list;
    }

    private boolean markTriggerKeyLocked(TenantState st, String scheduleId, String key) {
        Set<String> set = st.triggerKeys.get(scheduleId);
        if (set == null) {
            set = new HashSet<String>();
            st.triggerKeys.put(scheduleId, set);
        }
        return set.add(key);
    }

    private Map<String, Object> buildHostView(HostEntry h, long nowMs) {
        HostHealthStatus health = evaluateHostHealth(h, nowMs);
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("hostId", h.hostId);
        m.put("displayName", h.displayName);
        m.put("hostKind", h.hostKind);
        m.put("locationLabel", resolveLocationLabel(h, health));
        m.put("authorized", Boolean.valueOf(h.authorized));
        m.put("hostHealthStatus", health.name());
        m.put("lastHeartbeatAt", Long.valueOf(h.lastHeartbeatAt));
        return m;
    }

    private Map<String, Object> buildScheduleView(TenantState st, ScheduleEntry s, long nowMs) {
        HostEntry host = s.assignedHostId == null ? null : st.hosts.get(s.assignedHostId);
        HostHealthStatus health = s.assignedHostId == null
                ? HostHealthStatus.UNASSIGNED_HOST
                : evaluateHostHealth(host, nowMs);
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("scheduleId", s.scheduleId);
        m.put("name", s.name);
        m.put("intervalMs", Long.valueOf(s.intervalMs));
        m.put("cronExpr", s.cronExpr);
        m.put("scheduleEnabledStatus", s.scheduleEnabledStatus.name());
        m.put("hostHealthStatus", health.name());
        m.put("lastRunStatus", s.lastRunStatus.name());
        m.put("assignedHostId", s.assignedHostId);
        m.put("hostLocationLabel", resolveLocationLabel(host, health));
        m.put("lastHeartbeatAt", host == null ? null : Long.valueOf(host.lastHeartbeatAt));
        m.put("hostLeaseEpoch", Long.valueOf(s.hostLeaseEpoch));
        m.put("lastScheduledTickAt", Long.valueOf(s.lastScheduledTickAt));
        m.put("missedRunPolicy", s.missedRunPolicy.name());
        m.put("writeCapable", Boolean.valueOf(s.writeCapable));
        m.put("activeRunId", s.activeRunId);
        m.put("updatedAt", Long.valueOf(s.updatedAt));
        m.put("runHistoryCount", Integer.valueOf(runListLocked(st, s.scheduleId).size()));
        return m;
    }

    private ScheduleEntry requireSchedule(TenantState st, String scheduleId) {
        String id = requireNonBlank(scheduleId, "scheduleId is required");
        ScheduleEntry s = st.schedules.get(id);
        if (s == null) {
            throw new HarnessValidationException("SCHEDULE_NOT_FOUND", "Schedule not found: " + id);
        }
        return s;
    }

    private static String resolveLocationLabel(HostEntry host, HostHealthStatus health) {
        if (host == null || health == HostHealthStatus.OFFLINE || health == HostHealthStatus.UNASSIGNED_HOST) {
            return "未在值守";
        }
        if ("standalone_local_service".equals(host.hostKind)) {
            return "本机独立服务";
        }
        if ("remote_server".equals(host.hostKind)) {
            return "由" + host.displayName + "运行";
        }
        return "依赖此电脑和应用";
    }

    private static String normalizeHostKind(String raw) {
        String t = trimToNull(raw);
        if (t == null) {
            return "desktop_managed";
        }
        String lower = t.toLowerCase(Locale.ROOT);
        if ("standalone".equals(lower) || "standalone_local_service".equals(lower)) {
            return "standalone_local_service";
        }
        if ("remote".equals(lower) || "remote_server".equals(lower) || "server".equals(lower)) {
            return "remote_server";
        }
        return "desktop_managed";
    }

    private static String requireNonBlank(String value, String message) {
        String t = trimToNull(value);
        if (t == null) {
            throw new HarnessValidationException("INVALID_ARGUMENT", message);
        }
        return t;
    }

    private static String firstNonBlank(String a, String b) {
        String ta = trimToNull(a);
        return ta != null ? ta : trimToNull(b);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }
}
