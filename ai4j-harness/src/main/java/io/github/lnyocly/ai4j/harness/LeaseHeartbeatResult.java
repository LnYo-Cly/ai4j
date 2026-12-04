package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Lightweight lease heartbeat renewal receipt returned without locking
 * {@code ai4j_harness_heads} or writing to {@code ai4j_harness_events}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class LeaseHeartbeatResult {

    private String leaseId;
    private String executionId;
    private String workerId;
    private long fencingToken;
    private long expiresAtEpochMs;
    private long updatedAtEpochMs;
}
