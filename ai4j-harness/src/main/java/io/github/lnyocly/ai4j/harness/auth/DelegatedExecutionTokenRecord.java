package io.github.lnyocly.ai4j.harness.auth;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Durable kernel record for a time-bounded, session-bound, closed-set delegated
 * execution token issued by a verified human/owner principal.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class DelegatedExecutionTokenRecord {

    private String tokenId;
    private String scopeKey;
    private String taskId;
    private String executionId;
    private String runtimeSessionId;

    @Builder.Default
    private Set<String> allowedActions = new LinkedHashSet<String>();

    private HarnessActor issuedBy;
    private long issuedAtEpochMs;
    private long expiresAtEpochMs;
    private String idempotencyKey;
    private String rationale;

    private boolean revoked;
    private long revokedAtEpochMs;
    private HarnessActor revokedBy;
    private String revokeReason;

    @Builder.Default
    private long version = 1L;

    public DelegatedExecutionTokenRecord copy() {
        DelegatedExecutionTokenRecord copy = HarnessJson.copy(this, DelegatedExecutionTokenRecord.class);
        if (copy != null && copy.getAllowedActions() == null) {
            copy.setAllowedActions(new LinkedHashSet<String>());
        }
        return copy;
    }

    @JsonIgnore
    public boolean isExpired(long nowEpochMs) {
        return expiresAtEpochMs <= 0L || nowEpochMs >= expiresAtEpochMs;
    }

    @JsonIgnore
    public boolean isActive(long nowEpochMs) {
        return !revoked && !isExpired(nowEpochMs);
    }

    /**
     * Strictly checks membership in the closed {@link #allowedActions} set.
     * Wildcards are never matched.
     */
    @JsonIgnore
    public boolean allowsAction(String action) {
        String normalized = HarnessSupport.trimToNull(action);
        if (normalized == null || allowedActions == null || allowedActions.isEmpty()) {
            return false;
        }
        return allowedActions.contains(normalized);
    }
}
