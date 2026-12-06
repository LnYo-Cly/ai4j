package io.github.lnyocly.ai4j.harness.dispatch;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Atomic single-execution recovery request with optional compare-and-swap preconditions.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class RecoverExecutionRequest {

    private String executionId;
    @Builder.Default
    private RecoverMode mode = RecoverMode.REQUEUE;
    private Long expectedVersion;
    private String expectedLeaseId;
    private Long expectedFencingToken;
    private boolean force;
    private long staleNodeThresholdMs;
    private long nowEpochMs;
    /** Target node override used when {@code mode == REASSIGN}. */
    private String targetNodeId;
    /** Optional replacement requiredTags used when {@code mode == REASSIGN} (null preserves current tags). */
    private List<String> requiredTags;
    private String reason;
}
