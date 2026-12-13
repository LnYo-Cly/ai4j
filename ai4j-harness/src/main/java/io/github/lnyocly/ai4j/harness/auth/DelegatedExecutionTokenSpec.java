package io.github.lnyocly.ai4j.harness.auth;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Issuance specification for a {@link DelegatedExecutionTokenRecord}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class DelegatedExecutionTokenSpec {

    private String tokenId;
    private String scopeKey;
    private String taskId;
    private String executionId;
    private String runtimeSessionId;

    @Builder.Default
    private Set<String> allowedActions = new LinkedHashSet<String>();

    /** Absolute expiry timestamp in epoch milliseconds (strictly after issuance time). */
    private long expiresAtEpochMs;

    /** Optional convenience TTL in milliseconds used when {@link #expiresAtEpochMs} is not set. */
    private long ttlMillis;

    private String idempotencyKey;
    private String rationale;
}
