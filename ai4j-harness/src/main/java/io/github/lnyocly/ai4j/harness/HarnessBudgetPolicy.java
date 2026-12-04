package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Dual-layer (Task or Work) budget and consecutive-failure circuit breaker
 * policy. Any threshold {@code <= 0} is treated as unlimited.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class HarnessBudgetPolicy {

    /** Maximum cumulative tokens (input + output). {@code <= 0} means unlimited. */
    private long maxTokens;

    /** Maximum cumulative USD cost. {@code <= 0.0} means unlimited. */
    private double maxCostUsd;

    /** Maximum cumulative tool invocations. {@code <= 0} means unlimited. */
    private int maxToolCalls;

    /** Maximum cumulative wall-clock execution milliseconds. {@code <= 0} means unlimited. */
    private long maxWallTimeMs;

    /** Maximum consecutive failed slices before circuit breaking. {@code <= 0} means unlimited. */
    private int maxConsecutiveFailures;

    /** Optional target supervisor actor id for auto-created Escalations. */
    private String escalationTargetActorId;

    public boolean hasAnyLimit() {
        return maxTokens > 0L
                || maxCostUsd > 0.0d
                || maxToolCalls > 0
                || maxWallTimeMs > 0L
                || maxConsecutiveFailures > 0;
    }

    public HarnessBudgetPolicy copy() {
        return HarnessJson.copy(this, HarnessBudgetPolicy.class);
    }
}
