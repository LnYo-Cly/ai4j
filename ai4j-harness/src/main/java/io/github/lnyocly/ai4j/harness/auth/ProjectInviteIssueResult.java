package io.github.lnyocly.ai4j.harness.auth;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * One-time creation result for a human project invite carrying the single-use plaintext {@code token}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ProjectInviteIssueResult {

    private ProjectInviteRecord invite;
    private String token;
    private String tokenHash;
    private long expiresAtEpochMs;
}
