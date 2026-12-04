package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Result returned after recording one slice's usage and evaluating dual-layer
 * (Task + Work) budget and consecutive-failure circuit breakers.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class HarnessBudgetReportResult {

    private String taskId;
    private String workId;
    private String executionId;
    private HarnessBudgetUsage taskUsage;
    private HarnessBudgetUsage workUsage;
    private boolean circuitBroken;
    private String trippedScope;
    private String trippedDimension;
    private String currentValue;
    private String limitValue;
    private String reason;
    private TaskRecord task;
    private EscalationRecord escalation;
}
