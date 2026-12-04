package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Cumulative budget consumption and circuit-breaker status persisted on a
 * {@link TaskRecord} or {@link WorkRecord}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class HarnessBudgetUsage {

    private long totalTokens;
    private double totalCostUsd;
    private int totalToolCalls;
    private long totalWallTimeMs;
    private int totalSlices;
    private int failedSlices;
    private int consecutiveFailures;
    private long lastReportedAtEpochMs;

    private boolean circuitBroken;
    private String trippedScope;
    private String trippedDimension;
    private String trippedReason;
    private String escalationId;
    private long trippedAtEpochMs;

    public HarnessBudgetUsage copy() {
        return HarnessJson.copy(this, HarnessBudgetUsage.class);
    }
}
