package io.github.lnyocly.ai4j.ambient.schedule;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Single-use, run-scoped execution override granting temporary write/repair operations
 * for one failed scheduled run without mutating the schedule's read-only baseline.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ExecutionOverrideGrant {

    public static final String SCOPE_ONE_SHOT_FIX = "ONE_SHOT_FIX";

    private String overrideId;
    private String scheduleId;
    /** Optional specific runId; when null/blank, binds to the next single scheduled run. */
    private String targetRunId;
    @Builder.Default
    private String scope = SCOPE_ONE_SHOT_FIX;
    @Builder.Default
    private List<String> grantedOperations = new ArrayList<String>();
    private String approvedBy;
    private String approvedChannel;
    private String reason;
    private long createdAtEpochMs;
    private long expiresAtEpochMs;
    private boolean consumed;
    private long consumedAtEpochMs;
    private String consumedByRunId;

    public boolean isExpiredAt(long nowEpochMs) {
        return expiresAtEpochMs > 0L && nowEpochMs > expiresAtEpochMs;
    }
}
