package io.github.lnyocly.ai4j.ambient.schedule;

import io.github.lnyocly.ai4j.ambient.support.AmbientSupport;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Enforces read-only schedule baselines and atomic single-use {@link ExecutionOverrideGrant} consumption.
 *
 * <p>Consuming a one-shot override for run {@code N} NEVER mutates the schedule's stored baseline,
 * guaranteeing that run {@code N+1} automatically reverts to read-only execution.</p>
 */
public class SchedulePermissionGuard {

    public static final List<String> DEFAULT_READ_ONLY_OPS = Collections.unmodifiableList(
            Arrays.asList("RUN_SPECIFIED_TESTS", "READ_LOGS")
    );
    public static final List<String> DEFAULT_REPAIR_OPS = Collections.unmodifiableList(
            Arrays.asList("APPLY_SINGLE_REPAIR_PATCH", "RESTART_TARGET_SERVICE")
    );

    private final Map<String, ScheduleBaseline> baselines = new LinkedHashMap<String, ScheduleBaseline>();
    private final Map<String, List<ExecutionOverrideGrant>> grantsBySchedule =
            new LinkedHashMap<String, List<ExecutionOverrideGrant>>();

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ScheduleBaseline {
        private String scheduleId;
        @Builder.Default
        private List<String> allowedOperations = new ArrayList<String>(DEFAULT_READ_ONLY_OPS);
        @Builder.Default
        private boolean writeCapable = false;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EffectiveRunPermission {
        private String scheduleId;
        private String runId;
        private boolean writeCapable;
        private boolean overrideConsumed;
        private String consumedOverrideId;
        private String approvedBy;
        private String approvedChannel;
        @Builder.Default
        private List<String> baselineOperations = new ArrayList<String>();
        @Builder.Default
        private List<String> effectiveOperations = new ArrayList<String>();
        private boolean baselineMutated;
    }

    public synchronized ScheduleBaseline registerBaseline(String scheduleId, List<String> allowedOperations, boolean writeCapable) {
        String id = AmbientSupport.requireNonBlank(scheduleId, "scheduleId");
        List<String> ops = (allowedOperations == null || allowedOperations.isEmpty())
                ? new ArrayList<String>(DEFAULT_READ_ONLY_OPS)
                : new ArrayList<String>(new LinkedHashSet<String>(allowedOperations));
        ScheduleBaseline baseline = ScheduleBaseline.builder()
                .scheduleId(id)
                .allowedOperations(ops)
                .writeCapable(writeCapable)
                .build();
        baselines.put(id, baseline);
        return copyBaseline(baseline);
    }

    public synchronized ScheduleBaseline getBaseline(String scheduleId) {
        String id = AmbientSupport.trimToNull(scheduleId);
        ScheduleBaseline baseline = id == null ? null : baselines.get(id);
        if (baseline == null) {
            return ScheduleBaseline.builder()
                    .scheduleId(id == null ? "unknown" : id)
                    .allowedOperations(new ArrayList<String>(DEFAULT_READ_ONLY_OPS))
                    .writeCapable(false)
                    .build();
        }
        return copyBaseline(baseline);
    }

    /**
     * Grants a single-use, run-scoped {@link ExecutionOverrideGrant}. Never mutates the schedule baseline.
     */
    public synchronized ExecutionOverrideGrant grantOneShotOverride(String scheduleId,
                                                                    String targetRunId,
                                                                    List<String> grantedOperations,
                                                                    String approvedBy,
                                                                    String approvedChannel,
                                                                    String reason,
                                                                    long ttlSeconds,
                                                                    long nowEpochMs) {
        String id = AmbientSupport.requireNonBlank(scheduleId, "scheduleId");
        long now = nowEpochMs > 0L ? nowEpochMs : System.currentTimeMillis();
        long expires = ttlSeconds > 0L ? now + ttlSeconds * 1000L : 0L;
        List<String> ops = (grantedOperations == null || grantedOperations.isEmpty())
                ? new ArrayList<String>(DEFAULT_REPAIR_OPS)
                : new ArrayList<String>(new LinkedHashSet<String>(grantedOperations));
        ExecutionOverrideGrant grant = ExecutionOverrideGrant.builder()
                .overrideId("ovr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12))
                .scheduleId(id)
                .targetRunId(AmbientSupport.trimToNull(targetRunId))
                .scope(ExecutionOverrideGrant.SCOPE_ONE_SHOT_FIX)
                .grantedOperations(ops)
                .approvedBy(AmbientSupport.trimToNull(approvedBy) == null ? "owner" : approvedBy.trim())
                .approvedChannel(AmbientSupport.trimToNull(approvedChannel) == null ? "desktop" : approvedChannel.trim())
                .reason(AmbientSupport.trimToNull(reason))
                .createdAtEpochMs(now)
                .expiresAtEpochMs(expires)
                .consumed(false)
                .consumedAtEpochMs(0L)
                .consumedByRunId(null)
                .build();
        List<ExecutionOverrideGrant> list = grantsBySchedule.get(id);
        if (list == null) {
            list = new ArrayList<ExecutionOverrideGrant>();
            grantsBySchedule.put(id, list);
        }
        list.add(grant);
        return copyGrant(grant);
    }

    public EffectiveRunPermission consumeForRun(String scheduleId, String runId) {
        return consumeForRun(scheduleId, runId, System.currentTimeMillis());
    }

    /**
     * Atomically checks and consumes at most one eligible single-use override for {@code (scheduleId, runId)}.
     * Baseline read-only settings are never modified.
     */
    public synchronized EffectiveRunPermission consumeForRun(String scheduleId, String runId, long nowEpochMs) {
        String id = AmbientSupport.requireNonBlank(scheduleId, "scheduleId");
        String safeRunId = AmbientSupport.requireNonBlank(runId, "runId");
        long now = nowEpochMs > 0L ? nowEpochMs : System.currentTimeMillis();

        ScheduleBaseline baseline = getBaseline(id);
        List<ExecutionOverrideGrant> grants = grantsBySchedule.get(id);
        ExecutionOverrideGrant matched = null;
        if (grants != null) {
            // Prefer exact targetRunId match first, then first unconsumed schedule-scoped one-shot grant
            for (ExecutionOverrideGrant candidate : grants) {
                if (candidate.isConsumed() || candidate.isExpiredAt(now)) {
                    continue;
                }
                if (candidate.getTargetRunId() != null && candidate.getTargetRunId().equals(safeRunId)) {
                    matched = candidate;
                    break;
                }
            }
            if (matched == null) {
                for (ExecutionOverrideGrant candidate : grants) {
                    if (candidate.isConsumed() || candidate.isExpiredAt(now)) {
                        continue;
                    }
                    if (candidate.getTargetRunId() == null) {
                        matched = candidate;
                        break;
                    }
                }
            }
        }

        if (matched == null) {
            return EffectiveRunPermission.builder()
                    .scheduleId(id)
                    .runId(safeRunId)
                    .writeCapable(baseline.isWriteCapable())
                    .overrideConsumed(false)
                    .consumedOverrideId(null)
                    .baselineOperations(new ArrayList<String>(baseline.getAllowedOperations()))
                    .effectiveOperations(new ArrayList<String>(baseline.getAllowedOperations()))
                    .baselineMutated(false)
                    .build();
        }

        matched.setConsumed(true);
        matched.setConsumedAtEpochMs(now);
        matched.setConsumedByRunId(safeRunId);

        Set<String> mergedOps = new LinkedHashSet<String>(baseline.getAllowedOperations());
        if (matched.getGrantedOperations() != null) {
            mergedOps.addAll(matched.getGrantedOperations());
        }
        return EffectiveRunPermission.builder()
                .scheduleId(id)
                .runId(safeRunId)
                .writeCapable(true)
                .overrideConsumed(true)
                .consumedOverrideId(matched.getOverrideId())
                .approvedBy(matched.getApprovedBy())
                .approvedChannel(matched.getApprovedChannel())
                .baselineOperations(new ArrayList<String>(baseline.getAllowedOperations()))
                .effectiveOperations(new ArrayList<String>(mergedOps))
                .baselineMutated(false)
                .build();
    }

    public synchronized List<ExecutionOverrideGrant> listOverrides(String scheduleId) {
        String id = AmbientSupport.trimToNull(scheduleId);
        List<ExecutionOverrideGrant> out = new ArrayList<ExecutionOverrideGrant>();
        if (id == null) {
            for (List<ExecutionOverrideGrant> list : grantsBySchedule.values()) {
                for (ExecutionOverrideGrant g : list) {
                    out.add(copyGrant(g));
                }
            }
            return out;
        }
        List<ExecutionOverrideGrant> list = grantsBySchedule.get(id);
        if (list != null) {
            for (ExecutionOverrideGrant g : list) {
                out.add(copyGrant(g));
            }
        }
        return out;
    }

    public synchronized boolean hasAnyGrants() {
        return !grantsBySchedule.isEmpty();
    }

    public synchronized boolean hasPendingOverride(String scheduleId, long nowEpochMs) {
        long now = nowEpochMs > 0L ? nowEpochMs : System.currentTimeMillis();
        List<ExecutionOverrideGrant> list = grantsBySchedule.get(AmbientSupport.trimToNull(scheduleId));
        if (list == null) {
            return false;
        }
        for (ExecutionOverrideGrant g : list) {
            if (!g.isConsumed() && !g.isExpiredAt(now)) {
                return true;
            }
        }
        return false;
    }

    private static ScheduleBaseline copyBaseline(ScheduleBaseline b) {
        return b.toBuilder()
                .allowedOperations(b.getAllowedOperations() == null
                        ? new ArrayList<String>()
                        : new ArrayList<String>(b.getAllowedOperations()))
                .build();
    }

    private static ExecutionOverrideGrant copyGrant(ExecutionOverrideGrant g) {
        return g.toBuilder()
                .grantedOperations(g.getGrantedOperations() == null
                        ? new ArrayList<String>()
                        : new ArrayList<String>(g.getGrantedOperations()))
                .build();
    }
}
