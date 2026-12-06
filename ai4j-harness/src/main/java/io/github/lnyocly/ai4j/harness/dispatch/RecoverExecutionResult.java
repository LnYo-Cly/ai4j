package io.github.lnyocly.ai4j.harness.dispatch;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Atomic outcome of recovering one disconnected or stale execution.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class RecoverExecutionResult {

    private ExecutionRecord execution;
    private RecoverMode mode;
    private String previousLeaseId;
    private long previousFencingToken;
    private String previousWorkerId;
    private String previousNodeId;
    private String recoveryReason;
    private boolean requeued;
    private boolean markedUnknown;
}
