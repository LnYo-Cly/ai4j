package io.github.lnyocly.ai4j.harness.dispatch;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Tenant-wide stale execution &amp; disconnected-node atomic recovery scan request.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class RecoverStaleRequest {

    @Builder.Default
    private RecoverMode mode = RecoverMode.REQUEUE;
    /** Heartbeat staleness threshold in ms; defaults to 60_000 ms when <= 0. */
    @Builder.Default
    private long staleNodeThresholdMs = 60_000L;
    /** Maximum executions to recover per scan; defaults to 50 when <= 0. */
    @Builder.Default
    private int limit = 50;
    private long nowEpochMs;
    private String reason;
}
