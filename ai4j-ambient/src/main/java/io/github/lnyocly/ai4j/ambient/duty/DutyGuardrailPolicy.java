package io.github.lnyocly.ai4j.ambient.duty;

import io.github.lnyocly.ai4j.ambient.heartbeat.QuietHoursPolicy;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Server-side fail-closed guardrail policy for 24/7 autonomous Duty Agent execution (D8).
 *
 * <p>Controls global and per-schedule daily ceilings (runs, tokens, estimated cost USD),
 * consecutive-failure circuit breaking, quiet-hours hard blocking, and a global emergency
 * kill-switch ({@code globalPaused}).</p>
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class DutyGuardrailPolicy {

    public static final int DEFAULT_GLOBAL_MAX_RUNS_PER_DAY = 100;
    public static final long DEFAULT_GLOBAL_MAX_TOKENS_PER_DAY = 2_000_000L;
    public static final double DEFAULT_GLOBAL_MAX_COST_USD_PER_DAY = 10.0d;

    public static final int DEFAULT_SCHEDULE_MAX_RUNS_PER_DAY = 24;
    public static final long DEFAULT_SCHEDULE_MAX_TOKENS_PER_DAY = 500_000L;
    public static final double DEFAULT_SCHEDULE_MAX_COST_USD_PER_DAY = 2.0d;

    public static final int DEFAULT_MAX_CONSECUTIVE_FAILURES = 3;

    @Builder.Default
    private int globalMaxRunsPerDay = DEFAULT_GLOBAL_MAX_RUNS_PER_DAY;

    @Builder.Default
    private long globalMaxTokensPerDay = DEFAULT_GLOBAL_MAX_TOKENS_PER_DAY;

    @Builder.Default
    private double globalMaxCostUsdPerDay = DEFAULT_GLOBAL_MAX_COST_USD_PER_DAY;

    @Builder.Default
    private int defaultScheduleMaxRunsPerDay = DEFAULT_SCHEDULE_MAX_RUNS_PER_DAY;

    @Builder.Default
    private long defaultScheduleMaxTokensPerDay = DEFAULT_SCHEDULE_MAX_TOKENS_PER_DAY;

    @Builder.Default
    private double defaultScheduleMaxCostUsdPerDay = DEFAULT_SCHEDULE_MAX_COST_USD_PER_DAY;

    @Builder.Default
    private int maxConsecutiveFailures = DEFAULT_MAX_CONSECUTIVE_FAILURES;

    @Builder.Default
    private QuietHoursPolicy quietHours = QuietHoursPolicy.disabled();

    @Builder.Default
    private String zoneId = "UTC";

    @Builder.Default
    private boolean globalPaused = false;

    private String globalPauseReason;

    private String globalPausedBy;

    private long globalPausedAtEpochMs;

    @Builder.Default
    private Map<String, ScheduleBudgetLimit> scheduleOverrides = new LinkedHashMap<String, ScheduleBudgetLimit>();

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ScheduleBudgetLimit {
        private Integer maxRunsPerDay;
        private Long maxTokensPerDay;
        private Double maxCostUsdPerDay;
        private Integer maxConsecutiveFailures;
    }

    public static DutyGuardrailPolicy defaults() {
        return DutyGuardrailPolicy.builder().build();
    }

    public int effectiveScheduleMaxRunsPerDay(String scheduleId) {
        ScheduleBudgetLimit ov = overrideFor(scheduleId);
        if (ov != null && ov.getMaxRunsPerDay() != null) {
            return Math.max(0, ov.getMaxRunsPerDay().intValue());
        }
        return Math.max(0, defaultScheduleMaxRunsPerDay);
    }

    public long effectiveScheduleMaxTokensPerDay(String scheduleId) {
        ScheduleBudgetLimit ov = overrideFor(scheduleId);
        if (ov != null && ov.getMaxTokensPerDay() != null) {
            return Math.max(0L, ov.getMaxTokensPerDay().longValue());
        }
        return Math.max(0L, defaultScheduleMaxTokensPerDay);
    }

    public double effectiveScheduleMaxCostUsdPerDay(String scheduleId) {
        ScheduleBudgetLimit ov = overrideFor(scheduleId);
        if (ov != null && ov.getMaxCostUsdPerDay() != null) {
            return Math.max(0.0d, ov.getMaxCostUsdPerDay().doubleValue());
        }
        return Math.max(0.0d, defaultScheduleMaxCostUsdPerDay);
    }

    public int effectiveMaxConsecutiveFailures(String scheduleId) {
        ScheduleBudgetLimit ov = overrideFor(scheduleId);
        if (ov != null && ov.getMaxConsecutiveFailures() != null && ov.getMaxConsecutiveFailures().intValue() > 0) {
            return ov.getMaxConsecutiveFailures().intValue();
        }
        return maxConsecutiveFailures > 0 ? maxConsecutiveFailures : DEFAULT_MAX_CONSECUTIVE_FAILURES;
    }

    public ZoneId resolveZoneId() {
        if (zoneId != null && !zoneId.trim().isEmpty()) {
            try {
                return ZoneId.of(zoneId.trim());
            } catch (RuntimeException ignored) {
                // Fall back to quiet-hours zone or UTC
            }
        }
        if (quietHours != null && quietHours.getZoneId() != null && !quietHours.getZoneId().trim().isEmpty()) {
            try {
                return ZoneId.of(quietHours.getZoneId().trim());
            } catch (RuntimeException ignored) {
                // Fall back to UTC
            }
        }
        return ZoneId.of("UTC");
    }

    public DutyGuardrailPolicy copy() {
        Map<String, ScheduleBudgetLimit> overridesCopy = new LinkedHashMap<String, ScheduleBudgetLimit>();
        if (scheduleOverrides != null) {
            for (Map.Entry<String, ScheduleBudgetLimit> entry : scheduleOverrides.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    overridesCopy.put(entry.getKey(), entry.getValue().toBuilder().build());
                }
            }
        }
        return toBuilder()
                .quietHours(quietHours == null ? QuietHoursPolicy.disabled() : quietHours.toBuilder().build())
                .scheduleOverrides(overridesCopy)
                .build();
    }

    private ScheduleBudgetLimit overrideFor(String scheduleId) {
        if (scheduleId == null || scheduleOverrides == null) {
            return null;
        }
        return scheduleOverrides.get(scheduleId.trim());
    }
}
