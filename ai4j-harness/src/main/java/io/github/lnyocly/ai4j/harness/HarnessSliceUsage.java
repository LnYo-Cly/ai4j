package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Resource consumption and failure signal reported by an edge worker /
 * {@link AgentHarness} after one bounded execution slice.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class HarnessSliceUsage {

    private long tokens;
    private double costUsd;
    private int toolCalls;
    private long wallTimeMs;
    private boolean failed;
    private String errorSummary;

    public boolean isEmpty() {
        return tokens <= 0L && costUsd <= 0.0d && toolCalls <= 0 && wallTimeMs <= 0L && !failed;
    }

    public HarnessSliceUsage copy() {
        return HarnessJson.copy(this, HarnessSliceUsage.class);
    }
}
